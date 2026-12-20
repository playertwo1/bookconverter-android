package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.worker.QueueManager
import io.github.playertwo1.bookconverter.worker.TranslationRunner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class BackupManagerRestoreTest {

    private fun validSqliteBytes(payload: String = "restored-db"): ByteArray =
        "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII) + payload.toByteArray(Charsets.UTF_8)

    private fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun restoreBackupQuiescesWorkersAndWaitsForRunnerLockBeforeClosingDatabase() = runBlocking {
        val rootDir = Files.createTempDirectory("backup_restore_order_test").toFile()
        try {
            val cacheDir = File(rootDir, "cache").apply { mkdirs() }
            val dbDir = File(rootDir, "databases").apply { mkdirs() }
            val liveDbFile = File(dbDir, AppDatabase.NAME).apply { writeBytes(validSqliteBytes("old-db")) }
            val walFile = File(dbDir, "${AppDatabase.NAME}-wal").apply { writeText("old-wal") }
            val shmFile = File(dbDir, "${AppDatabase.NAME}-shm").apply { writeText("old-shm") }
            val liveBooksDir = File(rootDir, "books").apply { mkdirs() }

            val restoredDbBytes = validSqliteBytes("new-db")
            val zipBytes = buildZipBytes(
                mapOf(
                    "manifest.json" to """{"version":1,"dbVersion":7,"createdAt":123}""".toByteArray(),
                    "database/${AppDatabase.NAME}" to restoredDbBytes,
                    "books/book1.epub" to "epub-1".toByteArray(),
                    "books/book2.epub" to "epub-2".toByteArray(),
                ),
            )

            val events = mutableListOf<String>()
            val runnerHoldingLock = CompletableDeferred<Unit>()
            val releaseRunnerLock = CompletableDeferred<Unit>()
            val quiesceStarted = CompletableDeferred<Unit>()

            val activeRunner = async {
                TranslationRunner.lock.withLock {
                    events += "runner:locked"
                    runnerHoldingLock.complete(Unit)
                    releaseRunnerLock.await()
                    events += "runner:unlocking"
                }
            }
            runnerHoldingLock.await()

            val restoreJob = async {
                BackupManager.restoreBackupInternal(
                    openInputStream = { ByteArrayInputStream(zipBytes) },
                    cacheDir = cacheDir,
                    liveDbFile = liveDbFile,
                    liveBooksDir = liveBooksDir,
                    quiesceAndLock = { block ->
                        QueueManager.withQuiescedWorkers(
                            cancelWork = {
                                assertTrue(QueueManager.isQuiesced())
                                events += "quiesce:cancelWork"
                            },
                            stopService = {
                                assertTrue(QueueManager.isQuiesced())
                                events += "quiesce:stopService"
                                quiesceStarted.complete(Unit)
                            },
                            withMaintenanceLock = { inner ->
                                TranslationRunner.withMaintenanceLock {
                                    events += "quiesce:lockAcquired"
                                    inner()
                                }
                            },
                            block = block,
                        )
                    },
                    closeDatabase = {
                        assertTrue("Runner lock must be held during closeDatabase", TranslationRunner.lock.isLocked)
                        assertTrue("QueueManager must be quiesced during closeDatabase", QueueManager.isQuiesced())
                        events += "db:close"
                    },
                    reopenAndReconcile = {
                        assertTrue("Runner lock must be held during reconcile", TranslationRunner.lock.isLocked)
                        assertTrue("QueueManager must be quiesced during reconcile", QueueManager.isQuiesced())
                        events += "db:reopenAndReconcile"
                    },
                )
            }

            quiesceStarted.await()
            yield()

            // While the active runner still holds TranslationRunner.lock, DB close must not have happened yet
            // and new enqueues must be suppressed.
            assertFalse("closeDatabase must wait for TranslationRunner.lock", events.contains("db:close"))
            var enqueueCalls = 0
            QueueManager.enqueueWith(
                startService = { enqueueCalls++ },
                scheduleFallback = { enqueueCalls++ },
            )
            assertEquals("enqueueWith must be suppressed while restore is active", 0, enqueueCalls)

            releaseRunnerLock.complete(Unit)
            activeRunner.await()
            val result = restoreJob.await()

            assertEquals(2, result.restoredBooks)
            assertTrue(result.dbRestored)
            assertEquals(
                listOf(
                    "runner:locked",
                    "quiesce:cancelWork",
                    "quiesce:stopService",
                    "runner:unlocking",
                    "quiesce:lockAcquired",
                    "db:close",
                    "db:reopenAndReconcile",
                ),
                events,
            )

            assertFalse("WAL file must be removed", walFile.exists())
            assertFalse("SHM file must be removed", shmFile.exists())
            assertArrayEquals(restoredDbBytes, liveDbFile.readBytes())
            assertEquals("epub-1", File(liveBooksDir, "book1.epub").readText())
            assertEquals("epub-2", File(liveBooksDir, "book2.epub").readText())

            // Lock and quiesce state must be released after restore completes.
            assertFalse(TranslationRunner.lock.isLocked)
            assertFalse(QueueManager.isQuiesced())
            QueueManager.enqueueWith(
                startService = { enqueueCalls++ },
                scheduleFallback = { enqueueCalls++ },
            )
            assertEquals(1, enqueueCalls)
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun restoreBackupValidationFailureThrowsBeforeQuiesceAndDatabaseClose() = runBlocking {
        val rootDir = Files.createTempDirectory("backup_restore_validation_test").toFile()
        try {
            val cacheDir = File(rootDir, "cache").apply { mkdirs() }
            val dbDir = File(rootDir, "databases").apply { mkdirs() }
            val originalDbBytes = validSqliteBytes("original-live-db")
            val liveDbFile = File(dbDir, AppDatabase.NAME).apply { writeBytes(originalDbBytes) }
            val liveBooksDir = File(rootDir, "books").apply { mkdirs() }

            val invalidCases = listOf(
                "missing db" to buildZipBytes(mapOf("manifest.json" to "{}".toByteArray())),
                "corrupted sqlite header" to buildZipBytes(
                    mapOf("database/${AppDatabase.NAME}" to "not-a-sqlite-file".toByteArray()),
                ),
                "zip slip" to buildZipBytes(
                    mapOf("../escape.txt" to "bad".toByteArray()),
                ),
            )

            for ((label, zipBytes) in invalidCases) {
                var quiesceCalled = false
                var closeCalled = false
                var reconcileCalled = false

                try {
                    BackupManager.restoreBackupInternal(
                        openInputStream = { ByteArrayInputStream(zipBytes) },
                        cacheDir = cacheDir,
                        liveDbFile = liveDbFile,
                        liveBooksDir = liveBooksDir,
                        quiesceAndLock = { block ->
                            quiesceCalled = true
                            block()
                        },
                        closeDatabase = { closeCalled = true },
                        reopenAndReconcile = { reconcileCalled = true },
                    )
                    fail("Expected validation failure for case: $label")
                } catch (_: IOException) {
                    // expected for missing db / invalid header
                } catch (_: SecurityException) {
                    // expected for zip slip
                }

                assertFalse("quiesceAndLock must not run on invalid backup ($label)", quiesceCalled)
                assertFalse("closeDatabase must not run on invalid backup ($label)", closeCalled)
                assertFalse("reopenAndReconcile must not run on invalid backup ($label)", reconcileCalled)
                assertArrayEquals("live DB must remain untouched ($label)", originalDbBytes, liveDbFile.readBytes())
                assertFalse(QueueManager.isQuiesced())
                assertFalse(TranslationRunner.lock.isLocked)
            }
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun restoreBackupReleasesLockAndQuiesceWhenSwapFails() = runBlocking {
        val rootDir = Files.createTempDirectory("backup_restore_failure_test").toFile()
        try {
            val cacheDir = File(rootDir, "cache").apply { mkdirs() }
            val dbDir = File(rootDir, "databases").apply { mkdirs() }
            val originalDbBytes = validSqliteBytes("old-db")
            val liveDbFile = File(dbDir, AppDatabase.NAME).apply { writeBytes(originalDbBytes) }
            val walFile = File(dbDir, "${AppDatabase.NAME}-wal").apply { writeText("old-wal") }
            val shmFile = File(dbDir, "${AppDatabase.NAME}-shm").apply { writeText("old-shm") }
            val journalFile = File(dbDir, "${AppDatabase.NAME}-journal").apply { writeText("old-journal") }
            val liveBooksDir = File(rootDir, "books").apply { mkdirs() }
            val existingBook = File(liveBooksDir, "book1.epub").apply { writeText("original-book-1") }
            val untouchedBook = File(liveBooksDir, "existing.epub").apply { writeText("untouched-book") }

            val zipBytes = buildZipBytes(
                mapOf(
                    "database/${AppDatabase.NAME}" to validSqliteBytes("new-db"),
                    "books/book1.epub" to "new-book-1".toByteArray(),
                    "books/book2.epub" to "new-book-2".toByteArray(),
                ),
            )

            var closeCalls = 0
            try {
                BackupManager.restoreBackupInternal(
                    openInputStream = { ByteArrayInputStream(zipBytes) },
                    cacheDir = cacheDir,
                    liveDbFile = liveDbFile,
                    liveBooksDir = liveBooksDir,
                    quiesceAndLock = { block ->
                        QueueManager.withQuiescedWorkers(
                            cancelWork = {},
                            stopService = {},
                            withMaintenanceLock = { inner -> TranslationRunner.withMaintenanceLock(inner) },
                            block = block,
                        )
                    },
                    closeDatabase = { closeCalls++ },
                    reopenAndReconcile = {
                        // Simulate Room creating sidecar files before throwing during open/reconcile.
                        File(dbDir, "${AppDatabase.NAME}-wal").writeText("failed-new-wal")
                        File(dbDir, "${AppDatabase.NAME}-shm").writeText("failed-new-shm")
                        throw IOException("Simulated reopen failure")
                    },
                )
                fail("Expected IOException from reopenAndReconcile")
            } catch (e: IOException) {
                assertEquals("Simulated reopen failure", e.message)
            }

            assertEquals("closeDatabase must be called before swap and again during rollback", 2, closeCalls)
            assertArrayEquals("liveDbFile must be restored to original bytes", originalDbBytes, liveDbFile.readBytes())
            assertTrue("WAL sidecar must be restored", walFile.exists())
            assertEquals("old-wal", walFile.readText())
            assertTrue("SHM sidecar must be restored", shmFile.exists())
            assertEquals("old-shm", shmFile.readText())
            assertTrue("Journal sidecar must be restored", journalFile.exists())
            assertEquals("old-journal", journalFile.readText())
            assertEquals("original-book-1", existingBook.readText())
            assertEquals("untouched-book", untouchedBook.readText())
            assertFalse("New backup book must not be written when reopen fails", File(liveBooksDir, "book2.epub").exists())
            assertEquals(
                setOf(AppDatabase.NAME, "${AppDatabase.NAME}-wal", "${AppDatabase.NAME}-shm", "${AppDatabase.NAME}-journal"),
                dbDir.listFiles().orEmpty().map { it.name }.toSet(),
            )
            assertTrue(
                "No rollback artifacts should remain next to books dir",
                rootDir.listFiles().orEmpty().none { it.name.contains("rollback") },
            )
            assertFalse("TranslationRunner.lock must be unlocked after error", TranslationRunner.lock.isLocked)
            assertFalse("QueueManager must not remain quiesced after error", QueueManager.isQuiesced())
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun validateDatabaseSchemaRejectsIncompatibleVersionsAndMissingTables() {
        val validTables = setOf("room_master_table", "Book")

        // Versions 1..CURRENT_VERSION with required tables must succeed.
        for (version in 1..AppDatabase.CURRENT_VERSION) {
            BackupManager.validateDatabaseSchema(
                dbVersion = version,
                existingTables = validTables,
            )
        }

        // Higher schema version (newer app release) must fail with update guidance.
        try {
            BackupManager.validateDatabaseSchema(
                dbVersion = AppDatabase.CURRENT_VERSION + 1,
                existingTables = validTables,
            )
            fail("Expected IOException for higher database schema version")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("v${AppDatabase.CURRENT_VERSION + 1}"))
            assertTrue(e.message!!.contains("Atualize o aplicativo"))
        }

        // Version below 1 must fail.
        try {
            BackupManager.validateDatabaseSchema(
                dbVersion = 0,
                existingTables = validTables,
            )
            fail("Expected IOException for database version < 1")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("v0"))
        }

        // Missing Book table must fail.
        try {
            BackupManager.validateDatabaseSchema(
                dbVersion = AppDatabase.CURRENT_VERSION,
                existingTables = setOf("room_master_table"),
            )
            fail("Expected IOException when Book table is missing")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("Book"))
        }

        // Missing room_master_table must fail.
        try {
            BackupManager.validateDatabaseSchema(
                dbVersion = AppDatabase.CURRENT_VERSION,
                existingTables = setOf("Book"),
            )
            fail("Expected IOException when room_master_table is missing")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("room_master_table"))
        }

        // Missing both required tables must fail.
        try {
            BackupManager.validateDatabaseSchema(
                dbVersion = AppDatabase.CURRENT_VERSION,
                existingTables = emptySet(),
            )
            fail("Expected IOException when both required tables are missing")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("Book"))
            assertTrue(e.message!!.contains("room_master_table"))
        }
    }

    @Test
    fun restoreBackupRollsBackDatabaseAndSidecarsWhenDbCopyFails() = runBlocking {
        val rootDir = Files.createTempDirectory("backup_restore_db_copy_fail_test").toFile()
        try {
            val cacheDir = File(rootDir, "cache").apply { mkdirs() }
            val dbDir = File(rootDir, "databases").apply { mkdirs() }
            val originalDbBytes = validSqliteBytes("original-db")
            val liveDbFile = File(dbDir, AppDatabase.NAME).apply { writeBytes(originalDbBytes) }
            val walFile = File(dbDir, "${AppDatabase.NAME}-wal").apply { writeText("original-wal") }
            val shmFile = File(dbDir, "${AppDatabase.NAME}-shm").apply { writeText("original-shm") }
            val journalFile = File(dbDir, "${AppDatabase.NAME}-journal").apply { writeText("original-journal") }
            val liveBooksDir = File(rootDir, "books").apply { mkdirs() }
            val existingBook = File(liveBooksDir, "book1.epub").apply { writeText("original-book") }

            val zipBytes = buildZipBytes(
                mapOf(
                    "database/${AppDatabase.NAME}" to validSqliteBytes("new-db"),
                    "books/book1.epub" to "new-book".toByteArray(),
                ),
            )

            var reconcileCalled = false
            try {
                BackupManager.restoreBackupInternal(
                    openInputStream = { ByteArrayInputStream(zipBytes) },
                    cacheDir = cacheDir,
                    liveDbFile = liveDbFile,
                    liveBooksDir = liveBooksDir,
                    quiesceAndLock = { block -> block() },
                    closeDatabase = {},
                    reopenAndReconcile = { reconcileCalled = true },
                    copyDbFile = { _, dst ->
                        dst.writeBytes(byteArrayOf(1, 2, 3))
                        throw IOException("No space left on device while copying DB")
                    },
                )
                fail("Expected IOException from copyDbFile")
            } catch (e: IOException) {
                assertEquals("No space left on device while copying DB", e.message)
            }

            assertFalse("reopenAndReconcile must not run after DB copy failure", reconcileCalled)
            assertArrayEquals(originalDbBytes, liveDbFile.readBytes())
            assertEquals("original-wal", walFile.readText())
            assertEquals("original-shm", shmFile.readText())
            assertEquals("original-journal", journalFile.readText())
            assertEquals("original-book", existingBook.readText())
            assertEquals(
                setOf(AppDatabase.NAME, "${AppDatabase.NAME}-wal", "${AppDatabase.NAME}-shm", "${AppDatabase.NAME}-journal"),
                dbDir.listFiles().orEmpty().map { it.name }.toSet(),
            )
            assertTrue(
                "No rollback artifacts should remain in rootDir",
                rootDir.listFiles().orEmpty().none { it.name.contains("rollback") },
            )
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun restoreBackupRollsBackDatabaseAndBooksWhenBookCopyFails() = runBlocking {
        val rootDir = Files.createTempDirectory("backup_restore_book_copy_fail_test").toFile()
        try {
            val cacheDir = File(rootDir, "cache").apply { mkdirs() }
            val dbDir = File(rootDir, "databases").apply { mkdirs() }
            val originalDbBytes = validSqliteBytes("original-db")
            val liveDbFile = File(dbDir, AppDatabase.NAME).apply { writeBytes(originalDbBytes) }
            val walFile = File(dbDir, "${AppDatabase.NAME}-wal").apply { writeText("original-wal") }
            val shmFile = File(dbDir, "${AppDatabase.NAME}-shm").apply { writeText("original-shm") }
            val journalFile = File(dbDir, "${AppDatabase.NAME}-journal").apply { writeText("original-journal") }
            val liveBooksDir = File(rootDir, "books").apply { mkdirs() }
            val overwrittenBook = File(liveBooksDir, "book1.epub").apply { writeText("original-book-1") }
            val untouchedBook = File(liveBooksDir, "keep.epub").apply { writeText("keep-me") }

            val zipBytes = buildZipBytes(
                mapOf(
                    "database/${AppDatabase.NAME}" to validSqliteBytes("new-db"),
                    "books/book1.epub" to "new-book-1".toByteArray(),
                    "books/book2.epub" to "new-book-2".toByteArray(),
                    "books/book3.epub" to "new-book-3".toByteArray(),
                ),
            )

            var closeCalls = 0
            var copiedCount = 0
            try {
                BackupManager.restoreBackupInternal(
                    openInputStream = { ByteArrayInputStream(zipBytes) },
                    cacheDir = cacheDir,
                    liveDbFile = liveDbFile,
                    liveBooksDir = liveBooksDir,
                    quiesceAndLock = { block -> block() },
                    closeDatabase = { closeCalls++ },
                    reopenAndReconcile = {
                        // Simulate Room creating WAL/SHM for the restored DB before book copy fails.
                        File(dbDir, "${AppDatabase.NAME}-wal").writeText("restored-wal")
                        File(dbDir, "${AppDatabase.NAME}-shm").writeText("restored-shm")
                    },
                    copyBookFile = { src, dst ->
                        copiedCount++
                        if (copiedCount == 3) {
                            dst.writeText("partial-corrupt-write")
                            throw IOException("Simulated disk full during book copy")
                        }
                        src.copyTo(dst, overwrite = true)
                    },
                )
                fail("Expected IOException from copyBookFile")
            } catch (e: IOException) {
                assertEquals("Simulated disk full during book copy", e.message)
            }

            assertEquals("closeDatabase must be called before swap and again during rollback", 2, closeCalls)
            assertArrayEquals("Database must be rolled back on book copy failure", originalDbBytes, liveDbFile.readBytes())
            assertEquals("original-wal", walFile.readText())
            assertEquals("original-shm", shmFile.readText())
            assertEquals("original-journal", journalFile.readText())
            assertEquals("Overwritten book must be restored to original content", "original-book-1", overwrittenBook.readText())
            assertEquals("Untouched book must remain intact", "keep-me", untouchedBook.readText())
            assertFalse("Newly added book2 must be removed on rollback", File(liveBooksDir, "book2.epub").exists())
            assertFalse("Partially written book3 must be removed on rollback", File(liveBooksDir, "book3.epub").exists())
            assertEquals(
                setOf(AppDatabase.NAME, "${AppDatabase.NAME}-wal", "${AppDatabase.NAME}-shm", "${AppDatabase.NAME}-journal"),
                dbDir.listFiles().orEmpty().map { it.name }.toSet(),
            )
            assertTrue(
                "No rollback directories should remain after failed book restore",
                rootDir.listFiles().orEmpty().none { it.name.contains("rollback") },
            )
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun restoreBackupCleansUpRollbackArtifactsBeforeReleasingLockOnSuccess() = runBlocking {
        val rootDir = Files.createTempDirectory("backup_restore_cleanup_success_test").toFile()
        try {
            val cacheDir = File(rootDir, "cache").apply { mkdirs() }
            val dbDir = File(rootDir, "databases").apply { mkdirs() }
            val liveDbFile = File(dbDir, AppDatabase.NAME).apply { writeBytes(validSqliteBytes("old-db")) }
            File(dbDir, "${AppDatabase.NAME}-wal").writeText("old-wal")
            File(dbDir, "${AppDatabase.NAME}-shm").writeText("old-shm")
            File(dbDir, "${AppDatabase.NAME}-journal").writeText("old-journal")
            val liveBooksDir = File(rootDir, "books").apply { mkdirs() }
            File(liveBooksDir, "book1.epub").writeText("old-book-1")

            val newDbBytes = validSqliteBytes("new-db")
            val zipBytes = buildZipBytes(
                mapOf(
                    "database/${AppDatabase.NAME}" to newDbBytes,
                    "books/book1.epub" to "new-book-1".toByteArray(),
                    "books/book2.epub" to "new-book-2".toByteArray(),
                ),
            )

            var rollbackDirsStillPresentBeforeLockRelease = true
            val result = BackupManager.restoreBackupInternal(
                openInputStream = { ByteArrayInputStream(zipBytes) },
                cacheDir = cacheDir,
                liveDbFile = liveDbFile,
                liveBooksDir = liveBooksDir,
                quiesceAndLock = { block ->
                    val r = block()
                    rollbackDirsStillPresentBeforeLockRelease =
                        dbDir.listFiles().orEmpty().any { it.name.contains("rollback") } ||
                            rootDir.listFiles().orEmpty().any { it.name.contains("rollback") }
                    r
                },
                closeDatabase = {},
                reopenAndReconcile = {},
            )

            assertTrue(result.dbRestored)
            assertEquals(2, result.restoredBooks)
            assertFalse(
                "Rollback staging artifacts must be deleted before releasing the maintenance lock",
                rollbackDirsStillPresentBeforeLockRelease,
            )
            assertArrayEquals(newDbBytes, liveDbFile.readBytes())
            assertEquals(setOf(AppDatabase.NAME), dbDir.listFiles().orEmpty().map { it.name }.toSet())
            assertEquals("new-book-1", File(liveBooksDir, "book1.epub").readText())
            assertEquals("new-book-2", File(liveBooksDir, "book2.epub").readText())
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun restoreBackupIntegrityCheckFailureThrowsBeforeQuiesceAndLeavesLiveDbUntouched() = runBlocking {
        val rootDir = Files.createTempDirectory("backup_restore_integrity_test").toFile()
        try {
            val cacheDir = File(rootDir, "cache").apply { mkdirs() }
            val dbDir = File(rootDir, "databases").apply { mkdirs() }
            val originalDbBytes = validSqliteBytes("original-live-db")
            val liveDbFile = File(dbDir, AppDatabase.NAME).apply { writeBytes(originalDbBytes) }
            val liveBooksDir = File(rootDir, "books").apply { mkdirs() }

            // Valid 16-byte SQLite magic header, but corrupt body that fails integrity check.
            val corruptPayload = validSqliteBytes("torn-pages-corrupt-body")
            val zipBytes = buildZipBytes(
                mapOf("database/${AppDatabase.NAME}" to corruptPayload),
            )

            var validateCalled = false
            var quiesceCalled = false
            var closeCalled = false
            var reconcileCalled = false

            try {
                BackupManager.restoreBackupInternal(
                    openInputStream = { ByteArrayInputStream(zipBytes) },
                    cacheDir = cacheDir,
                    liveDbFile = liveDbFile,
                    liveBooksDir = liveBooksDir,
                    validateDatabase = { extractedFile ->
                        validateCalled = true
                        assertTrue("Extracted DB file must exist during validation", extractedFile.exists())
                        assertArrayEquals(corruptPayload, extractedFile.readBytes())
                        throw IOException("PRAGMA quick_check failed: database disk image is malformed")
                    },
                    quiesceAndLock = { block ->
                        quiesceCalled = true
                        block()
                    },
                    closeDatabase = { closeCalled = true },
                    reopenAndReconcile = { reconcileCalled = true },
                )
                fail("Expected IOException when validateDatabase rejects corrupted SQLite file")
            } catch (e: IOException) {
                assertTrue(e.message!!.contains("PRAGMA quick_check"))
            }

            assertTrue("validateDatabase must be invoked after header check", validateCalled)
            assertFalse("quiesceAndLock must not run when integrity check fails", quiesceCalled)
            assertFalse("closeDatabase must not run when integrity check fails", closeCalled)
            assertFalse("reopenAndReconcile must not run when integrity check fails", reconcileCalled)
            assertArrayEquals("live DB must remain untouched", originalDbBytes, liveDbFile.readBytes())
            assertTrue("Temp restore directory must be cleaned up", cacheDir.listFiles().orEmpty().isEmpty())
            assertFalse(QueueManager.isQuiesced())
            assertFalse(TranslationRunner.lock.isLocked)
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun exportBackupWritesSnapshotAndMetadataAndCleansUpTempFile() = runBlocking {
        val rootDir = Files.createTempDirectory("backup_export_success_test").toFile()
        try {
            val cacheDir = File(rootDir, "cache").apply { mkdirs() }
            val booksDir = File(rootDir, "books").apply { mkdirs() }
            File(booksDir, "sample.epub").writeText("epub-bytes")

            val snapshotBytes = validSqliteBytes("consistent-vacuum-into-snapshot")
            var capturedSnapshotFile: File? = null
            var metadataSnapshotFile: File? = null
            val outBytes = ByteArrayOutputStream()

            val summary = BackupManager.exportBackupInternal(
                cacheDir = cacheDir,
                booksDir = booksDir,
                createSnapshot = { snapshotFile ->
                    assertFalse("VACUUM INTO target must not exist before snapshot", snapshotFile.exists())
                    capturedSnapshotFile = snapshotFile
                    snapshotFile.writeBytes(snapshotBytes)
                },
                readSnapshotMetadata = { snapshotFile ->
                    metadataSnapshotFile = snapshotFile
                    assertEquals(capturedSnapshotFile, snapshotFile)
                    SnapshotMetadata(
                        booksCount = 3,
                        seriesCount = 2,
                        jobsCount = 4,
                        dbVersion = 7,
                        seriesGlossaries = listOf(10L to "Hero = Herói\n"),
                    )
                },
                openOutputStream = { outBytes },
                nowProvider = { 1700000000000L },
            )

            assertEquals(3, summary.booksCount)
            assertEquals(2, summary.seriesCount)
            assertEquals(4, summary.jobsCount)
            assertEquals(outBytes.size().toLong(), summary.sizeBytes)
            assertEquals(capturedSnapshotFile, metadataSnapshotFile)
            assertFalse("Temporary snapshot file must be deleted after export", capturedSnapshotFile!!.exists())
            assertTrue("No temporary files should remain in cacheDir", cacheDir.listFiles().orEmpty().isEmpty())

            val entries = mutableMapOf<String, ByteArray>()
            ZipInputStream(ByteArrayInputStream(outBytes.toByteArray())).use { zipIn ->
                while (true) {
                    val entry = zipIn.nextEntry ?: break
                    entries[entry.name] = zipIn.readBytes()
                    zipIn.closeEntry()
                }
            }

            val manifest = entries["manifest.json"]!!.toString(Charsets.UTF_8)
            assertTrue(manifest.contains("\"dbVersion\": 7"))
            assertTrue(manifest.contains("\"createdAt\": 1700000000000"))
            assertArrayEquals(snapshotBytes, entries["database/${AppDatabase.NAME}"])
            assertEquals("epub-bytes", entries["books/sample.epub"]!!.toString(Charsets.UTF_8))
            assertEquals("Hero = Herói\n", entries["glossaries/series_10.txt"]!!.toString(Charsets.UTF_8))
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun exportBackupPropagatesSnapshotErrorAndDeletesPartialTempFile() = runBlocking {
        val rootDir = Files.createTempDirectory("backup_export_snapshot_err_test").toFile()
        try {
            val cacheDir = File(rootDir, "cache").apply { mkdirs() }
            val booksDir = File(rootDir, "books").apply { mkdirs() }
            var partialSnapshotFile: File? = null
            var metadataCalled = false
            var outputOpened = false

            try {
                BackupManager.exportBackupInternal(
                    cacheDir = cacheDir,
                    booksDir = booksDir,
                    createSnapshot = { snapshotFile ->
                        partialSnapshotFile = snapshotFile
                        snapshotFile.writeBytes(byteArrayOf(1, 2, 3))
                        throw IOException("database or disk is full")
                    },
                    readSnapshotMetadata = {
                        metadataCalled = true
                        SnapshotMetadata(0, 0, 0, 7, emptyList())
                    },
                    openOutputStream = {
                        outputOpened = true
                        ByteArrayOutputStream()
                    },
                )
                fail("Expected IOException from createSnapshot to propagate")
            } catch (e: IOException) {
                assertEquals("database or disk is full", e.message)
            }

            assertFalse("readSnapshotMetadata must not run after snapshot failure", metadataCalled)
            assertFalse("openOutputStream must not be opened after snapshot failure", outputOpened)
            assertFalse("Partial snapshot file must be deleted in finally", partialSnapshotFile!!.exists())
            assertTrue("cacheDir must be empty after cleanup", cacheDir.listFiles().orEmpty().isEmpty())
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun exportBackupPropagatesMetadataErrorAndDeletesTempFile() = runBlocking {
        val rootDir = Files.createTempDirectory("backup_export_metadata_err_test").toFile()
        try {
            val cacheDir = File(rootDir, "cache").apply { mkdirs() }
            val booksDir = File(rootDir, "books").apply { mkdirs() }
            var createdSnapshotFile: File? = null
            var outputOpened = false

            try {
                BackupManager.exportBackupInternal(
                    cacheDir = cacheDir,
                    booksDir = booksDir,
                    createSnapshot = { snapshotFile ->
                        createdSnapshotFile = snapshotFile
                        snapshotFile.writeBytes(validSqliteBytes("snapshot"))
                    },
                    readSnapshotMetadata = {
                        throw IOException("Simulated metadata read failure")
                    },
                    openOutputStream = {
                        outputOpened = true
                        ByteArrayOutputStream()
                    },
                )
                fail("Expected IOException from readSnapshotMetadata to propagate")
            } catch (e: IOException) {
                assertEquals("Simulated metadata read failure", e.message)
            }

            assertFalse("openOutputStream must not be opened after metadata failure", outputOpened)
            assertFalse("Temporary snapshot file must be deleted in finally", createdSnapshotFile!!.exists())
            assertTrue("cacheDir must be empty after cleanup", cacheDir.listFiles().orEmpty().isEmpty())
        } finally {
            rootDir.deleteRecursively()
        }
    }
}

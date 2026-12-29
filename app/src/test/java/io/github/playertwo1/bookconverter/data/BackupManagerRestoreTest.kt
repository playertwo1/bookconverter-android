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

    private fun validSqliteBytes(payload: String = "restored-db"): ByteArray = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII) + payload.toByteArray(Charsets.UTF_8)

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
            val liveDbFile = File(dbDir, AppDatabase.NAME).apply { writeBytes(validSqliteBytes("old-db")) }
            val liveBooksDir = File(rootDir, "books").apply { mkdirs() }

            val zipBytes = buildZipBytes(
                mapOf("database/${AppDatabase.NAME}" to validSqliteBytes("new-db")),
            )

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
                    closeDatabase = {},
                    reopenAndReconcile = { throw IOException("Simulated reopen failure") },
                )
                fail("Expected IOException from reopenAndReconcile")
            } catch (e: IOException) {
                assertEquals("Simulated reopen failure", e.message)
            }

            assertFalse("TranslationRunner.lock must be unlocked after error", TranslationRunner.lock.isLocked)
            assertFalse("QueueManager must not remain quiesced after error", QueueManager.isQuiesced())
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

    @Test
    fun exportBackupRunsSanitizeSnapshotBeforeMetadataAndZipWrite() = runBlocking {
        val rootDir = Files.createTempDirectory("backup_export_sanitize_order_test").toFile()
        try {
            val cacheDir = File(rootDir, "cache").apply { mkdirs() }
            val booksDir = File(rootDir, "books").apply { mkdirs() }
            val events = mutableListOf<String>()
            val outBytes = ByteArrayOutputStream()
            val sanitizedBytes = validSqliteBytes("sanitized-without-cache")

            BackupManager.exportBackupInternal(
                cacheDir = cacheDir,
                booksDir = booksDir,
                createSnapshot = { snapshotFile ->
                    events += "createSnapshot"
                    snapshotFile.writeBytes(validSqliteBytes("raw-with-cache"))
                },
                sanitizeSnapshot = { snapshotFile ->
                    events += "sanitizeSnapshot"
                    assertTrue(snapshotFile.exists())
                    snapshotFile.writeBytes(sanitizedBytes)
                },
                readSnapshotMetadata = { snapshotFile ->
                    events += "readSnapshotMetadata"
                    assertArrayEquals(sanitizedBytes, snapshotFile.readBytes())
                    SnapshotMetadata(1, 0, 1, 10, emptyList())
                },
                openOutputStream = {
                    events += "openOutputStream"
                    outBytes
                },
            )

            assertEquals(
                listOf("createSnapshot", "sanitizeSnapshot", "readSnapshotMetadata", "openOutputStream"),
                events,
            )

            val entries = mutableMapOf<String, ByteArray>()
            ZipInputStream(ByteArrayInputStream(outBytes.toByteArray())).use { zipIn ->
                while (true) {
                    val entry = zipIn.nextEntry ?: break
                    entries[entry.name] = zipIn.readBytes()
                    zipIn.closeEntry()
                }
            }
            assertArrayEquals(sanitizedBytes, entries["database/${AppDatabase.NAME}"])
            assertTrue("cacheDir must be empty after export", cacheDir.listFiles().orEmpty().isEmpty())
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun exportBackupPropagatesSanitizeErrorAndDeletesTempSnapshot() = runBlocking {
        val rootDir = Files.createTempDirectory("backup_export_sanitize_err_test").toFile()
        try {
            val cacheDir = File(rootDir, "cache").apply { mkdirs() }
            val booksDir = File(rootDir, "books").apply { mkdirs() }
            var createdSnapshotFile: File? = null
            var metadataCalled = false
            var outputOpened = false

            try {
                BackupManager.exportBackupInternal(
                    cacheDir = cacheDir,
                    booksDir = booksDir,
                    createSnapshot = { snapshotFile ->
                        createdSnapshotFile = snapshotFile
                        snapshotFile.writeBytes(validSqliteBytes("raw-snapshot"))
                    },
                    sanitizeSnapshot = {
                        throw IOException("VACUUM failed on snapshot")
                    },
                    readSnapshotMetadata = {
                        metadataCalled = true
                        SnapshotMetadata(0, 0, 0, 10, emptyList())
                    },
                    openOutputStream = {
                        outputOpened = true
                        ByteArrayOutputStream()
                    },
                )
                fail("Expected IOException from sanitizeSnapshot to propagate")
            } catch (e: IOException) {
                assertEquals("VACUUM failed on snapshot", e.message)
            }

            assertFalse("readSnapshotMetadata must not run after sanitize failure", metadataCalled)
            assertFalse("openOutputStream must not be opened after sanitize failure", outputOpened)
            assertFalse("Temporary snapshot file must be deleted in finally", createdSnapshotFile!!.exists())
            assertTrue("cacheDir must be empty after cleanup", cacheDir.listFiles().orEmpty().isEmpty())
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun coversSurviveABackupAndRestoreRoundTrip() = runBlocking {
        val root = Files.createTempDirectory("backup_covers_test").toFile()
        try {
            val oldCovers = File(root, "old-covers").apply { mkdirs() }
            File(oldCovers, "sha-1.png").writeBytes(byteArrayOf(1, 2, 3))
            File(oldCovers, "partial.tmp").writeBytes(byteArrayOf(9))
            val zip = ByteArrayOutputStream()
            BackupManager.exportBackupInternal(
                cacheDir = File(root, "cache"),
                booksDir = File(root, "no-books"),
                coversDir = oldCovers,
                createSnapshot = { it.writeBytes(validSqliteBytes()) },
                readSnapshotMetadata = { SnapshotMetadata(0, 0, 0, 14, emptyList()) },
                openOutputStream = { zip },
            )

            val newCovers = File(root, "new-covers")
            BackupManager.restoreBackupInternal(
                openInputStream = { ByteArrayInputStream(zip.toByteArray()) },
                cacheDir = File(root, "cache"),
                liveDbFile = File(root, "db/live.db").apply { parentFile?.mkdirs() },
                liveBooksDir = File(root, "books"),
                liveCoversDir = newCovers,
                quiesceAndLock = { block -> block() },
                closeDatabase = {},
                reopenAndReconcile = {},
            )

            assertEquals(listOf("sha-1.png"), newCovers.listFiles()?.map { it.name })
            assertArrayEquals(byteArrayOf(1, 2, 3), File(newCovers, "sha-1.png").readBytes())
        } finally {
            root.deleteRecursively()
        }
    }
}

package io.github.playertwo1.bookconverter.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.worker.DriveUploadWorker
import io.github.playertwo1.bookconverter.worker.QueueManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class BackupSummary(
    val booksCount: Int,
    val seriesCount: Int,
    val jobsCount: Int,
    val sizeBytes: Long,
)

data class RestoreResult(
    val restoredBooks: Int,
    val dbRestored: Boolean,
)

internal data class SnapshotMetadata(
    val booksCount: Int,
    val seriesCount: Int,
    val jobsCount: Int,
    val dbVersion: Int,
    val seriesGlossaries: List<Pair<Long, String>>,
)

object BackupManager {

    private const val MAX_TOTAL_RESTORE_BYTES = 4L * 1024 * 1024 * 1024 // 4 GB safety limit
    private const val MAX_SINGLE_ENTRY_BYTES = 512L * 1024 * 1024 // 512 MB max single file size

    /**
     * Exports a manual backup of library books, SQLite database, and human-readable series glossaries.
     * Never exports ProviderSettings, API keys, or OAuth tokens.
     */
    suspend fun exportBackup(
        context: Context,
        targetUri: Uri,
    ): BackupSummary = exportBackupInternal(
        cacheDir = context.cacheDir,
        booksDir = File(context.filesDir, "books"),
        coversDir = File(context.filesDir, "covers"),
        createSnapshot = { snapshotFile ->
            val db = AppDatabase.get(context)
            val sDb = db.openHelper.writableDatabase
            sDb.execSQL("VACUUM INTO ?", arrayOf<Any>(snapshotFile.absolutePath))
        },
        sanitizeSnapshot = ::stripTranslationCacheFromSnapshot,
        readSnapshotMetadata = ::readSnapshotMetadataFromFile,
        openOutputStream = {
            context.contentResolver.openOutputStream(targetUri)
                ?: throw IOException("Não foi possível abrir o destino para escrita: $targetUri")
        },
    )

    internal suspend fun exportBackupInternal(
        cacheDir: File,
        booksDir: File,
        createSnapshot: suspend (File) -> Unit,
        readSnapshotMetadata: suspend (File) -> SnapshotMetadata,
        openOutputStream: () -> OutputStream,
        nowProvider: () -> Long = { System.currentTimeMillis() },
        sanitizeSnapshot: suspend (File) -> Unit = {},
        coversDir: File? = null,
    ): BackupSummary = withContext(Dispatchers.IO) {
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            throw IOException("Não foi possível criar diretório temporário de cache: ${cacheDir.absolutePath}")
        }

        val snapshotFile = File(
            cacheDir,
            "backup_snapshot_${nowProvider()}_${UUID.randomUUID().toString().take(8)}.db",
        )
        if (snapshotFile.exists()) {
            snapshotFile.delete()
        }

        try {
            createSnapshot(snapshotFile)

            if (!snapshotFile.exists() || !snapshotFile.isFile) {
                throw IOException("Snapshot do banco de dados não foi criado em ${snapshotFile.absolutePath}")
            }

            sanitizeSnapshot(snapshotFile)

            val metadata = readSnapshotMetadata(snapshotFile)
            val createdAt = nowProvider()

            // Identify local books in app-private filesDir/books
            val bookFiles = if (booksDir.exists() && booksDir.isDirectory) {
                booksDir.listFiles()?.filter { it.isFile } ?: emptyList()
            } else {
                emptyList()
            }

            val targetStream = openOutputStream()

            var totalBytesWritten = 0L
            val countingOut = object : OutputStream() {
                override fun write(b: Int) {
                    targetStream.write(b)
                    totalBytesWritten++
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    targetStream.write(b, off, len)
                    totalBytesWritten += len
                }

                override fun flush() = targetStream.flush()
                override fun close() = targetStream.close()
            }

            ZipOutputStream(countingOut.buffered()).use { zipOut ->
                // 1. manifest.json (never include secrets/tokens)
                val manifestJson = """
                    {
                      "version": 1,
                      "dbVersion": ${metadata.dbVersion},
                      "createdAt": $createdAt
                    }
                """.trimIndent()
                zipOut.putNextEntry(ZipEntry("manifest.json"))
                zipOut.write(manifestJson.toByteArray(Charsets.UTF_8))
                zipOut.closeEntry()

                // 2. database/bookconverter.db
                zipOut.putNextEntry(ZipEntry("database/${AppDatabase.NAME}"))
                snapshotFile.inputStream().buffered().use { inStream ->
                    inStream.copyTo(zipOut)
                }
                zipOut.closeEntry()

                // 3. books/<fileName>
                for (file in bookFiles) {
                    zipOut.putNextEntry(ZipEntry("books/${file.name}"))
                    file.inputStream().buffered().use { inStream ->
                        inStream.copyTo(zipOut)
                    }
                    zipOut.closeEntry()
                }

                // 4. covers/<fileName>, referenced by Book.coverPath
                for (file in coversDir?.listFiles()?.filter { it.isFile && it.extension != "tmp" }.orEmpty()) {
                    zipOut.putNextEntry(ZipEntry("covers/${file.name}"))
                    file.inputStream().buffered().use { it.copyTo(zipOut) }
                    zipOut.closeEntry()
                }

                // 5. glossaries/series_<id>.txt
                for ((seriesId, formattedText) in metadata.seriesGlossaries) {
                    zipOut.putNextEntry(ZipEntry("glossaries/series_$seriesId.txt"))
                    zipOut.write(formattedText.toByteArray(Charsets.UTF_8))
                    zipOut.closeEntry()
                }
            }

            BackupSummary(
                booksCount = metadata.booksCount,
                seriesCount = metadata.seriesCount,
                jobsCount = metadata.jobsCount,
                sizeBytes = totalBytesWritten,
            )
        } finally {
            deleteSqliteFileAndSidecars(snapshotFile)
        }
    }

    internal fun stripTranslationCacheFromSnapshot(snapshotFile: File) {
        SQLiteDatabase.openDatabase(
            snapshotFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        ).use { snapshotDb ->
            snapshotDb.execSQL("DELETE FROM TranslationCacheEntry")
            snapshotDb.execSQL("VACUUM")
        }
    }

    private fun deleteSqliteFileAndSidecars(dbFile: File) {
        dbFile.delete()
        val parent = dbFile.parentFile ?: return
        File(parent, "${dbFile.name}-wal").delete()
        File(parent, "${dbFile.name}-shm").delete()
        File(parent, "${dbFile.name}-journal").delete()
    }

    private fun readSnapshotMetadataFromFile(snapshotFile: File): SnapshotMetadata = SQLiteDatabase.openDatabase(
        snapshotFile.absolutePath,
        null,
        SQLiteDatabase.OPEN_READONLY,
    ).use { snapshotDb ->
        fun countRows(tableName: String): Int = snapshotDb.rawQuery("SELECT COUNT(*) FROM $tableName", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

        val booksCount = countRows("Book")
        val seriesCount = countRows("Series")
        val jobsCount = countRows("TranslationJob")
        val dbVersion = snapshotDb.version

        val seriesGlossaries = mutableListOf<Pair<Long, String>>()
        snapshotDb.rawQuery("SELECT id FROM Series", null).use { seriesCursor ->
            while (seriesCursor.moveToNext()) {
                val seriesId = seriesCursor.getLong(0)
                val terms = mutableListOf<GlossaryTerm>()
                snapshotDb.rawQuery(
                    "SELECT sourceTerm, targetTerm, notes FROM GlossaryEntry WHERE seriesId = ? ORDER BY sourceTerm COLLATE NOCASE ASC",
                    arrayOf(seriesId.toString()),
                ).use { glossaryCursor ->
                    while (glossaryCursor.moveToNext()) {
                        val sourceTerm = glossaryCursor.getString(0)
                        val targetTerm = glossaryCursor.getString(1)
                        val notes = if (glossaryCursor.isNull(2)) null else glossaryCursor.getString(2)
                        terms.add(GlossaryTerm(source = sourceTerm, target = targetTerm, notes = notes))
                    }
                }
                val formatted = Glossary.formatDesktopTxt(terms)
                seriesGlossaries.add(seriesId to formatted)
            }
        }

        SnapshotMetadata(
            booksCount = booksCount,
            seriesCount = seriesCount,
            jobsCount = jobsCount,
            dbVersion = dbVersion,
            seriesGlossaries = seriesGlossaries,
        )
    }

    internal fun validateSqliteIntegrity(dbFile: File) {
        try {
            SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY,
            ).use { db ->
                db.rawQuery("PRAGMA quick_check", null).use { cursor ->
                    if (!cursor.moveToFirst()) {
                        throw IOException("Falha na verificação de integridade do banco de dados: resposta vazia de PRAGMA quick_check")
                    }
                    val results = mutableListOf<String>()
                    do {
                        results.add(cursor.getString(0)?.trim().orEmpty())
                    } while (cursor.moveToNext())
                    if (results.size != 1 || !results[0].equals("ok", ignoreCase = true)) {
                        throw IOException("Arquivo de banco de dados corrompido (PRAGMA quick_check: ${results.joinToString("; ")})")
                    }
                }
            }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(
                "Arquivo de banco de dados corrompido ou ilegível: ${e.message ?: e::class.simpleName}",
                e,
            )
        }
    }

    /**
     * Restores a manual backup from [sourceUri]. Validates Zip-Slip and size limits,
     * checks database validity, SQLite header, and SQLite quick_check integrity, quiesces
     * background translation workers under the exclusive maintenance lock, closes active database,
     * replaces database file and cleans WAL/SHM, restores book files, and reconciles pending chunks.
     */
    suspend fun restoreBackup(
        context: Context,
        sourceUri: Uri,
    ): RestoreResult = restoreBackupInternal(
        openInputStream = {
            context.contentResolver.openInputStream(sourceUri)
                ?: throw IOException("Não foi possível abrir o arquivo de backup: $sourceUri")
        },
        cacheDir = context.cacheDir,
        liveDbFile = context.getDatabasePath(AppDatabase.NAME),
        liveBooksDir = File(context.filesDir, "books"),
        liveCoversDir = File(context.filesDir, "covers"),
        validateDatabase = ::validateSqliteIntegrity,
        quiesceAndLock = { block -> QueueManager.withQuiescedWorkers(context, block) },
        closeDatabase = {
            MetadataEnrichmentCoordinator.reset(context)
            DriveUploadWorker.cancel(context)
            AppDatabase.closeInstance()
        },
        reopenAndReconcile = { now ->
            val newDb = AppDatabase.get(context)
            newDb.translations().reconcileAllInProgress(now)
        },
    )

    internal suspend fun restoreBackupInternal(
        openInputStream: () -> InputStream,
        cacheDir: File,
        liveDbFile: File,
        liveBooksDir: File,
        quiesceAndLock: suspend (suspend () -> RestoreResult) -> RestoreResult,
        closeDatabase: () -> Unit,
        reopenAndReconcile: suspend (Long) -> Unit,
        validateDatabase: (File) -> Unit = {},
        liveCoversDir: File? = null,
    ): RestoreResult = withContext(Dispatchers.IO) {
        val tempDir = File(
            cacheDir,
            "restore_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}",
        )
        if (!tempDir.mkdirs()) {
            throw IOException("Não foi possível criar diretório temporário para restauração: ${tempDir.absolutePath}")
        }

        try {
            extractBackupZip(openInputStream(), tempDir)

            // Verify existence of database/bookconverter.db and SQLite format 3 header
            val extractedDbFile = File(tempDir, "database/${AppDatabase.NAME}")
            if (!extractedDbFile.exists() || !extractedDbFile.isFile) {
                throw IOException("Arquivo de banco de dados não encontrado no backup (esperado: database/${AppDatabase.NAME})")
            }

            requireSqliteHeader(extractedDbFile)

            validateDatabase(extractedDbFile)

            // Validation succeeded: quiesce background workers and hold the maintenance lock across
            // database closure, WAL/SHM cleanup, file copy, reopen, and in-progress reconciliation.
            quiesceAndLock {
                closeDatabase()

                val walFile = File(liveDbFile.parentFile, "${liveDbFile.name}-wal")
                val shmFile = File(liveDbFile.parentFile, "${liveDbFile.name}-shm")

                if (walFile.exists()) {
                    walFile.delete()
                }
                if (shmFile.exists()) {
                    shmFile.delete()
                }

                liveDbFile.parentFile?.mkdirs()
                extractedDbFile.copyTo(liveDbFile, overwrite = true)

                liveBooksDir.mkdirs()
                val restoredBooksCount = copyFilesInto(File(tempDir, "books"), liveBooksDir)
                // Absent in backups made before 1.9.0: books then fall back to the typographic cover.
                if (liveCoversDir != null) copyFilesInto(File(tempDir, "covers"), liveCoversDir)

                // Reopen database and reconcile in-progress chunks
                reopenAndReconcile(System.currentTimeMillis())

                RestoreResult(
                    restoredBooks = restoredBooksCount,
                    dbRestored = true,
                )
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun extractBackupZip(input: InputStream, tempDir: File) {
        var remainingBytes = MAX_TOTAL_RESTORE_BYTES
        ZipInputStream(input.buffered()).use { zipIn ->
            while (true) {
                val entry = zipIn.nextEntry ?: break
                val targetFile = resolveSafeEntry(tempDir, entry.name)
                if (entry.isDirectory) {
                    targetFile.mkdirs()
                } else {
                    targetFile.parentFile?.mkdirs()
                    remainingBytes -= copyEntryWithLimit(zipIn, targetFile, minOf(MAX_SINGLE_ENTRY_BYTES, remainingBytes))
                }
                zipIn.closeEntry()
            }
        }
    }

    /** Anti Zip-Slip validation: rejects "..", leading "/", "\\" and anything resolving outside [tempDir]. */
    private fun resolveSafeEntry(tempDir: File, name: String): File {
        if (name.contains("..") || name.startsWith("/") || name.startsWith("\\") || name.contains("\\")) {
            throw SecurityException("Caminho inseguro detectado no arquivo ZIP (Zip-Slip): $name")
        }
        val targetFile = File(tempDir, name)
        if (!targetFile.canonicalPath.startsWith(tempDir.canonicalPath + File.separator)) {
            throw SecurityException("Caminho fora do diretório temporário permitido (Zip-Slip): $name")
        }
        return targetFile
    }

    private fun copyEntryWithLimit(zipIn: ZipInputStream, targetFile: File, maxBytes: Long): Long {
        var entryBytes = 0L
        targetFile.outputStream().use { out ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val read = zipIn.read(buffer)
                if (read == -1) break
                entryBytes += read
                if (entryBytes > maxBytes) {
                    throw IOException("Limite de tamanho excedido durante descompressão (possível Zip-Bomb)")
                }
                out.write(buffer, 0, read)
            }
        }
        return entryBytes
    }

    private fun requireSqliteHeader(dbFile: File) {
        val magicHeader = ByteArray(16)
        val bytesRead = dbFile.inputStream().use { it.read(magicHeader) }
        val expectedHeader = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        if (bytesRead < 16 || !magicHeader.contentEquals(expectedHeader)) {
            throw IOException("Arquivo de banco de dados corrompido ou com cabeçalho inválido (não é SQLite)")
        }
    }

    /** Copies the files directly inside [from] and returns how many there were. */
    private fun copyFilesInto(from: File, to: File): Int {
        val files = from.listFiles()?.filter { it.isFile }.orEmpty()
        files.forEach { it.copyTo(File(to, it.name), overwrite = true) }
        return files.size
    }
}

// Top-level delegating functions for convenience and flexible imports
suspend fun exportBackup(context: Context, targetUri: Uri): BackupSummary = BackupManager.exportBackup(context, targetUri)

suspend fun restoreBackup(context: Context, sourceUri: Uri): RestoreResult = BackupManager.restoreBackup(context, sourceUri)

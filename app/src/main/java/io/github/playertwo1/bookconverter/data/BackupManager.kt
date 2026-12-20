package io.github.playertwo1.bookconverter.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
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
    private val SQLITE_SIDECAR_SUFFIXES = listOf("-wal", "-shm", "-journal")
    internal val REQUIRED_TABLES = setOf("room_master_table", "Book")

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
        createSnapshot = { snapshotFile ->
            val db = AppDatabase.get(context)
            val sDb = db.openHelper.writableDatabase
            sDb.execSQL("VACUUM INTO ?", arrayOf<Any>(snapshotFile.absolutePath))
        },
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

                // 4. glossaries/series_<id>.txt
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

    private fun sqliteFileAndSidecars(dbFile: File): List<File> {
        val parent = dbFile.parentFile ?: return listOf(dbFile)
        return listOf(dbFile) + SQLITE_SIDECAR_SUFFIXES.map { suffix -> File(parent, "${dbFile.name}$suffix") }
    }

    private fun deleteSqliteFileAndSidecars(dbFile: File) {
        sqliteFileAndSidecars(dbFile).forEach { it.delete() }
    }

    internal fun moveFileSameDir(
        source: File,
        destination: File,
        renameFile: (File, File) -> Boolean = { src, dst -> src.renameTo(dst) },
        copyFile: (File, File) -> Unit = { src, dst -> src.copyTo(dst, overwrite = true) },
        deleteFile: (File) -> Boolean = { it.delete() },
    ) {
        destination.parentFile?.mkdirs()
        if (destination.exists() && !deleteFile(destination)) {
            throw IOException("Não foi possível substituir arquivo temporário: ${destination.absolutePath}")
        }
        if (!renameFile(source, destination)) {
            try {
                copyFile(source, destination)
            } catch (copyError: Throwable) {
                // Clean up any partial/corrupt destination written before the copy failed;
                // never touch source, which remains the intact copy.
                if (destination.exists()) {
                    runCatching { deleteFile(destination) }.onFailure { copyError.addSuppressed(it) }
                }
                throw copyError
            }
            if (!deleteFile(source)) {
                throw IOException("Não foi possível remover arquivo original após cópia: ${source.absolutePath}")
            }
        }
    }

    private fun readSnapshotMetadataFromFile(snapshotFile: File): SnapshotMetadata {
        return SQLiteDatabase.openDatabase(
            snapshotFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY,
        ).use { snapshotDb ->
            fun countRows(tableName: String): Int =
                snapshotDb.rawQuery("SELECT COUNT(*) FROM $tableName", null).use { cursor ->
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
    }

    internal fun validateDatabaseSchema(
        dbVersion: Int,
        existingTables: Set<String>,
        maxSupportedVersion: Int = AppDatabase.CURRENT_VERSION,
    ) {
        if (dbVersion > maxSupportedVersion) {
            throw IOException(
                "Este backup foi criado em uma versão mais recente do aplicativo " +
                    "(banco v$dbVersion; suportado até v$maxSupportedVersion). " +
                    "Atualize o aplicativo antes de restaurar.",
            )
        }
        if (dbVersion < 1) {
            throw IOException(
                "Versão do banco de dados do backup inválida (v$dbVersion). " +
                    "Selecione um backup válido criado por este aplicativo.",
            )
        }
        val missingTables = REQUIRED_TABLES.filterNot { it in existingTables }.sorted()
        if (missingTables.isNotEmpty()) {
            throw IOException(
                "O arquivo de backup não contém as tabelas obrigatórias deste aplicativo " +
                    "(ausentes: ${missingTables.joinToString(", ")}).",
            )
        }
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

                val existingTables = mutableSetOf<String>()
                db.rawQuery(
                    "SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('room_master_table', 'Book')",
                    null,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        cursor.getString(0)?.let { existingTables.add(it) }
                    }
                }

                validateDatabaseSchema(
                    dbVersion = db.version,
                    existingTables = existingTables,
                )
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
        validateDatabase = ::validateSqliteIntegrity,
        quiesceAndLock = { block -> QueueManager.withQuiescedWorkers(context, block) },
        closeDatabase = { AppDatabase.closeInstance() },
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
        copyDbFile: (File, File) -> Unit = { src, dst -> src.copyTo(dst, overwrite = true) },
        copyBookFile: (File, File) -> Unit = { src, dst -> src.copyTo(dst, overwrite = true) },
        moveFile: (File, File) -> Unit = { src, dst -> moveFileSameDir(src, dst) },
    ): RestoreResult = withContext(Dispatchers.IO) {
        val tempDir = File(
            cacheDir,
            "restore_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
        )
        if (!tempDir.mkdirs()) {
            throw IOException("Não foi possível criar diretório temporário para restauração: ${tempDir.absolutePath}")
        }

        try {
            val inStream = openInputStream()

            var totalExtractedBytes = 0L

            ZipInputStream(inStream.buffered()).use { zipIn ->
                val tempCanonical = tempDir.canonicalPath
                while (true) {
                    val entry = zipIn.nextEntry ?: break
                    val name = entry.name

                    // Anti Zip-Slip validation: reject "..", leading "/", or "\\"
                    if (name.contains("..") || name.startsWith("/") || name.startsWith("\\") || name.contains("\\")) {
                        throw SecurityException("Caminho inseguro detectado no arquivo ZIP (Zip-Slip): $name")
                    }

                    val targetFile = File(tempDir, name)
                    val targetCanonical = targetFile.canonicalPath
                    if (!targetCanonical.startsWith(tempCanonical + File.separator)) {
                        throw SecurityException("Caminho fora do diretório temporário permitido (Zip-Slip): $name")
                    }

                    if (entry.isDirectory) {
                        targetFile.mkdirs()
                    } else {
                        targetFile.parentFile?.mkdirs()
                        targetFile.outputStream().use { out ->
                            val buffer = ByteArray(32 * 1024)
                            var entryBytes = 0L
                            while (true) {
                                val read = zipIn.read(buffer)
                                if (read == -1) break
                                entryBytes += read
                                totalExtractedBytes += read
                                if (entryBytes > MAX_SINGLE_ENTRY_BYTES || totalExtractedBytes > MAX_TOTAL_RESTORE_BYTES) {
                                    throw IOException("Limite de tamanho excedido durante descompressão (possível Zip-Bomb)")
                                }
                                out.write(buffer, 0, read)
                            }
                        }
                    }
                    zipIn.closeEntry()
                }
            }

            // Verify existence of database/bookconverter.db and SQLite format 3 header
            val extractedDbFile = File(tempDir, "database/${AppDatabase.NAME}")
            if (!extractedDbFile.exists() || !extractedDbFile.isFile) {
                throw IOException("Arquivo de banco de dados não encontrado no backup (esperado: database/${AppDatabase.NAME})")
            }

            val magicHeader = ByteArray(16)
            val bytesRead = extractedDbFile.inputStream().use { it.read(magicHeader) }
            val expectedHeader = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
            if (bytesRead < 16 || !magicHeader.contentEquals(expectedHeader)) {
                throw IOException("Arquivo de banco de dados corrompido ou com cabeçalho inválido (não é SQLite)")
            }

            validateDatabase(extractedDbFile)

            // Validation succeeded: quiesce background workers and hold the maintenance lock across
            // database closure, sibling rollback staging, file copy, reopen/reconciliation, and
            // book file restoration so any failure rolls back cleanly without corrupting live data.
            quiesceAndLock {
                closeDatabase()

                val rollbackToken = "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
                val dbParentDir = liveDbFile.parentFile
                    ?: throw IOException("Diretório do banco de dados inválido: ${liveDbFile.absolutePath}")
                if (!dbParentDir.exists() && !dbParentDir.mkdirs()) {
                    throw IOException("Não foi possível criar diretório do banco de dados: ${dbParentDir.absolutePath}")
                }

                val dbRollbackDir = File(dbParentDir, ".${liveDbFile.name}_rollback_$rollbackToken")
                if (!dbRollbackDir.mkdirs()) {
                    throw IOException("Não foi possível criar diretório de rollback do banco: ${dbRollbackDir.absolutePath}")
                }

                val backedUpDbFiles = mutableListOf<Pair<File, File>>()
                var dbSwapStarted = false
                val booksParentDir = liveBooksDir.parentFile
                var booksRollbackDir: File? = null
                val overwrittenBooksBackup = mutableListOf<Pair<File, File>>()
                val newlyAddedBooks = mutableListOf<File>()
                val liveBooksDirExisted = liveBooksDir.exists()

                try {
                    // 1. Move existing live DB and its -wal/-shm/-journal sidecars to sibling rollback dir.
                    //    Record each file only after moveFile completes so a mid-copy fallback failure
                    //    never causes rollback to delete the intact live file and replace it with a partial copy.
                    for (existingFile in sqliteFileAndSidecars(liveDbFile)) {
                        if (existingFile.exists()) {
                            val rollbackCopy = File(dbRollbackDir, existingFile.name)
                            moveFile(existingFile, rollbackCopy)
                            backedUpDbFiles += rollbackCopy to existingFile
                        }
                    }

                    // 2. Copy validated extracted DB into liveDbFile and verify reopen/reconcile
                    //    before committing any book file changes.
                    dbSwapStarted = true
                    copyDbFile(extractedDbFile, liveDbFile)
                    reopenAndReconcile(System.currentTimeMillis())

                    // 3. Stage and copy restored books/* into liveBooksDir with sibling rollback.
                    val extractedBooksDir = File(tempDir, "books")
                    liveBooksDir.mkdirs()

                    var restoredBooksCount = 0
                    if (extractedBooksDir.exists() && extractedBooksDir.isDirectory) {
                        val extractedFiles = extractedBooksDir.listFiles()?.filter { it.isFile } ?: emptyList()
                        if (extractedFiles.isNotEmpty()) {
                            val rollbackParent = booksParentDir ?: liveBooksDir
                            val candidateBooksRollbackDir = File(
                                rollbackParent,
                                ".${liveBooksDir.name}_rollback_$rollbackToken",
                            )
                            if (!candidateBooksRollbackDir.mkdirs()) {
                                throw IOException(
                                    "Não foi possível criar diretório de rollback de livros: ${candidateBooksRollbackDir.absolutePath}",
                                )
                            }
                            booksRollbackDir = candidateBooksRollbackDir

                            for (bookFile in extractedFiles) {
                                val destFile = File(liveBooksDir, bookFile.name)
                                if (destFile.exists()) {
                                    val backupBookFile = File(candidateBooksRollbackDir, bookFile.name)
                                    moveFile(destFile, backupBookFile)
                                    overwrittenBooksBackup += backupBookFile to destFile
                                } else {
                                    newlyAddedBooks += destFile
                                }
                                copyBookFile(bookFile, destFile)
                                restoredBooksCount++
                            }
                        }
                    }

                    // 4. Success: delete all rollback staging artifacts before releasing the lock.
                    booksRollbackDir?.deleteRecursively()
                    dbRollbackDir.deleteRecursively()

                    RestoreResult(
                        restoredBooks = restoredBooksCount,
                        dbRestored = true,
                    )
                } catch (t: Throwable) {
                    // Roll back book file changes (if any were started).
                    var allBooksRestored = true
                    for (addedBook in newlyAddedBooks) {
                        runCatching {
                            if (addedBook.exists() && !addedBook.delete()) {
                                throw IOException("Não foi possível remover livro recém-adicionado: ${addedBook.absolutePath}")
                            }
                        }.onFailure {
                            t.addSuppressed(it)
                        }
                    }
                    for ((backupBookFile, originalDestFile) in overwrittenBooksBackup) {
                        runCatching {
                            if (backupBookFile.exists()) {
                                if (originalDestFile.exists() && !originalDestFile.delete()) {
                                    throw IOException(
                                        "Não foi possível remover livro parcialmente restaurado: ${originalDestFile.absolutePath}",
                                    )
                                }
                                moveFile(backupBookFile, originalDestFile)
                            } else {
                                allBooksRestored = false
                                t.addSuppressed(
                                    IOException("Arquivo de rollback de livro ausente: ${backupBookFile.absolutePath}")
                                )
                            }
                        }.onFailure {
                            allBooksRestored = false
                            t.addSuppressed(it)
                        }
                    }
                    if (!liveBooksDirExisted && liveBooksDir.exists() && liveBooksDir.listFiles().isNullOrEmpty()) {
                        runCatching { liveBooksDir.delete() }.onFailure { t.addSuppressed(it) }
                    }
                    if (allBooksRestored) {
                        runCatching { booksRollbackDir?.deleteRecursively() }.onFailure { t.addSuppressed(it) }
                    } else if (booksRollbackDir != null) {
                        t.addSuppressed(
                            IOException("Rollback de livros incompleto; diretório preservado para recuperação: ${booksRollbackDir.absolutePath}")
                        )
                    }

                    // Close any partially opened/failed database instance, remove failed files only
                    // if the DB swap actually started (so un-staged live files are never deleted),
                    // and restore all staged live database files and sidecars from rollback.
                    var allDbRestored = true
                    if (dbSwapStarted) {
                        runCatching { closeDatabase() }.onFailure { t.addSuppressed(it) }
                        runCatching { deleteSqliteFileAndSidecars(liveDbFile) }.onFailure { t.addSuppressed(it) }
                    }
                    for ((rollbackCopy, originalTarget) in backedUpDbFiles) {
                        runCatching {
                            if (rollbackCopy.exists()) {
                                moveFile(rollbackCopy, originalTarget)
                            } else {
                                allDbRestored = false
                                t.addSuppressed(
                                    IOException("Arquivo de rollback do banco ausente: ${rollbackCopy.absolutePath}")
                                )
                            }
                        }.onFailure {
                            allDbRestored = false
                            t.addSuppressed(it)
                        }
                    }
                    if (allDbRestored) {
                        runCatching { dbRollbackDir.deleteRecursively() }.onFailure { t.addSuppressed(it) }
                    } else {
                        t.addSuppressed(
                            IOException("Rollback do banco incompleto; diretório preservado para recuperação: ${dbRollbackDir.absolutePath}")
                        )
                    }

                    throw t
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }
}

// Top-level delegating functions for convenience and flexible imports
suspend fun exportBackup(context: Context, targetUri: Uri): BackupSummary =
    BackupManager.exportBackup(context, targetUri)

suspend fun restoreBackup(context: Context, sourceUri: Uri): RestoreResult =
    BackupManager.restoreBackup(context, sourceUri)

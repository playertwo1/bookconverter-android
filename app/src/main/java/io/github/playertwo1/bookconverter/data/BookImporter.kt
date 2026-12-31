package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.epub.DrmProtected
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubException
import io.github.playertwo1.bookconverter.core.epub.MobiEpubPackager
import io.github.playertwo1.bookconverter.core.epub.MobiSniffer
import io.github.playertwo1.bookconverter.core.epub.TextEpubPackager
import io.github.playertwo1.bookconverter.core.epub.TextInputFormat
import io.github.playertwo1.bookconverter.core.epub.Verification
import io.github.playertwo1.bookconverter.core.metadata.trimToBriefSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale

class ImportResult(
    val book: Book,
    val alreadyInLibrary: Boolean,
    val verification: Verification,
    val linkedSeriesName: String? = null,
)

private const val MAX_FILE_BYTES = 512L * 1024 * 1024
internal const val MAX_COVER_BYTES = 5 * 1024 * 1024
private const val MAX_SUMMARY_CHARS = 400
private const val ENRICHMENT_LOCAL_ONLY = "LOCAL_ONLY"
private const val ENRICHMENT_NEEDS_REVIEW = "NEEDS_REVIEW"
private const val COVER_SOURCE_LOCAL = "LOCAL_EMBEDDED"
private val ALLOWED_COVER_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif")
private val MARKDOWN_EXTENSIONS = setOf("md", "markdown")
private val EBOOK_BINARY_EXTENSIONS = setOf("mobi", "azw3", "azw")

private enum class FileFormat { EPUB, MOBI, TXT, MARKDOWN }

/** Decide by the file's bytes first, then validate UTF-8 text and distinguish Markdown by extension. */
private fun sniff(file: File, sourceName: String): FileFormat {
    val head = file.inputStream().use { it.readNBytes(68) }
    fun at(offset: Int, magic: String) = head.size >= offset + magic.length && String(head, offset, magic.length, Charsets.ISO_8859_1) == magic
    val ext = sourceName.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val rejectionMessage = when {
        at(0, "%PDF") -> "PDF não é suportado: o app lê EPUB, MOBI, AZW3, TXT e Markdown"
        at(60, "BOOKMOBI") || at(0, "PK\u0003\u0004") -> null
        ext == "epub" -> "Não é um EPUB válido: o arquivo não é um ZIP"
        ext in EBOOK_BINARY_EXTENSIONS -> "Arquivo MOBI/AZW3 inválido ou corrompido"
        else -> null
    }
    if (rejectionMessage != null) throw EpubException(rejectionMessage)
    return when {
        at(60, "BOOKMOBI") -> FileFormat.MOBI
        at(0, "PK\u0003\u0004") -> FileFormat.EPUB
        else -> {
            TextEpubPackager.validateUtf8TextFile(file)
            if (ext in MARKDOWN_EXTENSIONS) FileFormat.MARKDOWN else FileFormat.TXT
        }
    }
}

data class MobiConvertedMeta(
    val format: String,
    val title: String?,
    val author: String?,
    val language: String?,
)

internal fun defaultConvertMobi(source: File, targetEpub: File): MobiConvertedMeta {
    val extractDir = File.createTempFile("mobi-extract-", ".tmp", targetEpub.parentFile ?: source.parentFile)
    extractDir.delete()
    extractDir.mkdirs()
    try {
        val res = try {
            NativeMobiBridge.extract(source, extractDir)
        } catch (e: Throwable) {
            if (e is DrmProtected || e is EpubException) throw e
            if (e is UnsatisfiedLinkError || e is NoClassDefFoundError) {
                throw EpubException("Arquivo MOBI/AZW3 inválido ou não suportado neste ambiente")
            }
            throw e
        }
        if (res.status == "DRM") {
            throw DrmProtected("Livro protegido por DRM (Amazon Kindle)")
        }
        if (res.status != "OK") {
            throw EpubException(res.errorMessage ?: "Arquivo MOBI/AZW3 inválido ou corrompido")
        }
        MobiEpubPackager.packageExtractedDir(
            extractedDir = extractDir,
            outputEpub = targetEpub,
            title = res.title,
            author = res.author,
            language = res.language,
        )
        return MobiConvertedMeta(
            format = res.format.ifEmpty { "MOBI" },
            title = res.title,
            author = res.author,
            language = res.language,
        )
    } finally {
        extractDir.deleteRecursively()
    }
}

private val WHITESPACE_RUN = Regex("\\s+")

private fun normalizeAuthor(author: String?): String? = author?.trim()?.replace(WHITESPACE_RUN, " ")?.takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT)

/**
 * Picks an existing series from homonymous candidates only when the author match is unambiguous.
 * Leaves conflicting or ambiguous cases unlinked (null) so the user can choose before translating.
 */
internal suspend fun matchExistingSeriesForAuthor(
    matches: List<Series>,
    cleanAuthor: String?,
    seriesDao: SeriesDao,
    now: Long,
): Series? {
    if (matches.isEmpty()) return null
    val bookAuthorNorm = normalizeAuthor(cleanAuthor)
    if (bookAuthorNorm != null) {
        val exactAuthorMatches = matches.filter { normalizeAuthor(it.author) == bookAuthorNorm }
        if (exactAuthorMatches.size == 1) return exactAuthorMatches.single()
        if (exactAuthorMatches.size > 1) return null
        if (matches.size == 1 && normalizeAuthor(matches.single().author) == null) {
            return matches.single().copy(author = cleanAuthor, updatedAt = now).also { seriesDao.updateSeries(it) }
        }
        return null
    }
    return matches.filter { normalizeAuthor(it.author) == null }.singleOrNull()
}

private suspend fun resolveOrCreateSeries(
    seriesName: String?,
    author: String?,
    seriesDao: SeriesDao?,
    now: Long,
): Series? {
    if (seriesDao == null || seriesName.isNullOrBlank()) return null
    val cleanName = seriesName.trim()
    val cleanAuthor = author?.trim()?.takeIf { it.isNotEmpty() }
    val matches = seriesDao.findAllByNameIgnoreCase(cleanName)
    if (matches.isNotEmpty()) {
        return matchExistingSeriesForAuthor(matches, cleanAuthor, seriesDao, now)
    }
    val created = Series(
        name = cleanName,
        author = cleanAuthor,
        styleNotes = "",
        glossaryVersion = 1,
        createdAt = now,
        updatedAt = now,
    )
    return created.copy(id = seriesDao.insertSeries(created))
}

private data class ExtractedEpubMeta(
    val verification: Verification,
    val title: String?,
    val authors: List<String>,
    val language: String?,
    val description: String?,
    val publisher: String?,
    val publishedDate: String?,
    val series: String?,
    val seriesPosition: String?,
    val hasAmbiguousSeries: Boolean,
    val isbn: String?,
    val coverEntryPath: String?,
    val coverBytes: ByteArray?,
)

private fun readExtractedEpubMeta(epubFile: File): ExtractedEpubMeta = Epub.open(epubFile).use { epub ->
    val verification = epub.verify()
    val coverBytes = if (verification.blocks > 0 && epub.coverEntryPath != null) {
        epub.readCoverBytes(maxBytes = MAX_COVER_BYTES)
    } else {
        null
    }
    ExtractedEpubMeta(
        verification = verification,
        title = epub.title,
        authors = epub.authors,
        language = epub.language,
        description = epub.description,
        publisher = epub.publisher,
        publishedDate = epub.publishedDate,
        series = epub.series,
        seriesPosition = epub.seriesPosition,
        hasAmbiguousSeries = epub.hasAmbiguousSeries,
        isbn = epub.isbn,
        coverEntryPath = epub.coverEntryPath,
        coverBytes = coverBytes,
    )
}

private fun resolveCoverExtension(coverEntryPath: String?, bytes: ByteArray): String {
    val ext = coverEntryPath?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
    if (ext in ALLOWED_COVER_EXTENSIONS) return ext!!
    return when {
        bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() -> "png"
        bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte() -> "jpg"
        bytes.size >= 4 && String(bytes, 0, 4, Charsets.ISO_8859_1) == "GIF8" -> "gif"
        bytes.size >= 12 && String(bytes, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(bytes, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> "webp"
        else -> "img"
    }
}

internal fun saveCoverAtomic(
    coverBytes: ByteArray?,
    coverEntryPath: String?,
    sha: String,
    coversDir: File,
): String? {
    if (coverBytes == null || coverBytes.isEmpty() || coverBytes.size > MAX_COVER_BYTES) return null
    return runCatching {
        if (!coversDir.exists() && !coversDir.mkdirs() && !coversDir.isDirectory) return@runCatching null
        val ext = resolveCoverExtension(coverEntryPath, coverBytes)
        val target = File(coversDir, "$sha.$ext")
        val tmp = File.createTempFile("cover-$sha-", ".tmp", coversDir)
        try {
            tmp.writeBytes(coverBytes)
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                if (!tmp.renameTo(target) && !(target.delete() && tmp.renameTo(target))) {
                    return@runCatching null
                }
            }
            target.absolutePath
        } finally {
            tmp.delete()
        }
    }.getOrNull()
}

private fun defaultCoversDir(booksDir: File): File = File(booksDir.parentFile ?: booksDir, "covers")

@Suppress("LongParameterList")
private suspend fun persistImportedBook(
    meta: ExtractedEpubMeta,
    fallbackTitle: String?,
    fallbackAuthor: String?,
    fallbackLanguage: String?,
    format: String,
    sha: String,
    target: File,
    sourceName: String,
    sizeBytes: Long,
    now: Long,
    dao: BookDao,
    seriesDao: SeriesDao?,
    bookAuthorDao: BookAuthorDao?,
    coversDir: File,
): ImportResult {
    val cleanTitle = fallbackTitle?.trim()?.takeIf { it.isNotEmpty() }
        ?: meta.title?.trim()?.takeIf { it.isNotEmpty() }
    val provisional = cleanTitle == null
    val resolvedTitle = cleanTitle ?: sourceName.substringBeforeLast('.').ifBlank { sourceName }

    val authors = meta.authors.ifEmpty {
        listOfNotNull(fallbackAuthor?.trim()?.takeIf { it.isNotEmpty() })
    }
    val bookAuthor = fallbackAuthor?.trim()?.takeIf { it.isNotEmpty() } ?: authors.firstOrNull()
    val resolvedLanguage = fallbackLanguage?.trim()?.takeIf { it.isNotEmpty() }
        ?: meta.language?.trim()?.takeIf { it.isNotEmpty() }

    val linkedSeries = if (meta.hasAmbiguousSeries) {
        null
    } else {
        resolveOrCreateSeries(meta.series, bookAuthor, seriesDao, now)
    }
    val enrichmentStatus = if (meta.hasAmbiguousSeries) ENRICHMENT_NEEDS_REVIEW else ENRICHMENT_LOCAL_ONLY
    val coverPath = saveCoverAtomic(meta.coverBytes, meta.coverEntryPath, sha, coversDir)
    val summary = meta.description?.let { trimToBriefSummary(it, maxChars = MAX_SUMMARY_CHARS) }

    val book = Book(
        title = resolvedTitle,
        author = bookAuthor,
        language = resolvedLanguage,
        format = format,
        sha256 = sha,
        privatePath = target.absolutePath,
        sourceName = sourceName,
        sizeBytes = sizeBytes,
        importedAt = now,
        seriesId = linkedSeries?.id,
        isbn = meta.isbn,
        publisher = meta.publisher,
        publishedDate = meta.publishedDate,
        summary = summary,
        seriesPosition = if (meta.hasAmbiguousSeries) null else meta.seriesPosition,
        coverPath = coverPath,
        coverSource = if (coverPath != null) COVER_SOURCE_LOCAL else null,
        enrichmentStatus = enrichmentStatus,
        titleIsProvisional = provisional,
    )
    val bookId = dao.insert(book)
    if (bookAuthorDao != null && authors.isNotEmpty()) {
        bookAuthorDao.replaceForBook(
            bookId,
            authors.mapIndexed { idx, displayName ->
                BookAuthor(
                    bookId = bookId,
                    authorOrder = idx,
                    displayName = displayName,
                )
            },
        )
    }
    return ImportResult(
        book = book.copy(id = bookId),
        alreadyInLibrary = false,
        verification = meta.verification,
        linkedSeriesName = linkedSeries?.name,
    )
}

private fun copyStreamWithSha(input: InputStream, tmp: File): Pair<String, Long> {
    val digest = MessageDigest.getInstance("SHA-256")
    var size = 0L
    tmp.outputStream().use { out ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            size += n
            if (size > MAX_FILE_BYTES) throw EpubException("Arquivo grande demais (mais de 512 MB)")
            digest.update(buf, 0, n)
            out.write(buf, 0, n)
        }
    }
    val sha = digest.digest().joinToString("") { "%02x".format(it) }
    return sha to size
}

@Suppress("LongParameterList")
private suspend fun importEpubFile(
    tmp: File,
    sha: String,
    size: Long,
    sourceName: String,
    booksDir: File,
    dao: BookDao,
    now: Long,
    seriesDao: SeriesDao?,
    bookAuthorDao: BookAuthorDao?,
    coversDir: File,
): ImportResult {
    val meta = readExtractedEpubMeta(tmp)
    if (meta.verification.blocks == 0) throw EpubException("Nenhum texto extraível: o livro parece ter só imagens")
    dao.bySha(sha)?.let { return ImportResult(it, alreadyInLibrary = true, meta.verification) }

    val target = File(booksDir, "$sha.epub")
    // A leftover from an import that died before the insert has the same hash, so replacing it is safe.
    if (!tmp.renameTo(target) && !(target.delete() && tmp.renameTo(target))) {
        throw IOException("Não consegui gravar a cópia privada do livro")
    }
    return persistImportedBook(
        meta = meta,
        fallbackTitle = null,
        fallbackAuthor = null,
        fallbackLanguage = null,
        format = "EPUB",
        sha = sha,
        target = target,
        sourceName = sourceName,
        sizeBytes = size,
        now = now,
        dao = dao,
        seriesDao = seriesDao,
        bookAuthorDao = bookAuthorDao,
        coversDir = coversDir,
    )
}

@Suppress("LongParameterList")
private suspend fun importMobiFile(
    tmp: File,
    sha: String,
    size: Long,
    sourceName: String,
    booksDir: File,
    dao: BookDao,
    now: Long,
    mobiToEpub: (source: File, targetEpub: File) -> MobiConvertedMeta,
    seriesDao: SeriesDao?,
    bookAuthorDao: BookAuthorDao?,
    coversDir: File,
): ImportResult {
    val probe = MobiSniffer.probe(tmp)
    if (probe?.isDrm == true) {
        throw DrmProtected("Livro protegido por DRM (Amazon Kindle)")
    }
    dao.bySha(sha)?.let { existing ->
        val verification = Epub.open(File(existing.privatePath)).use { it.verify() }
        return ImportResult(existing, alreadyInLibrary = true, verification)
    }

    val target = File(booksDir, "$sha.epub")
    return runCatching {
        val mobiMeta = mobiToEpub(tmp, target)
        val epubMeta = readExtractedEpubMeta(target)
        if (epubMeta.verification.blocks == 0) {
            throw EpubException("Livro MOBI/AZW3 sem texto extraível")
        }
        persistImportedBook(
            meta = epubMeta,
            fallbackTitle = mobiMeta.title,
            fallbackAuthor = mobiMeta.author,
            fallbackLanguage = mobiMeta.language,
            format = mobiMeta.format.ifBlank { probe?.kind?.name ?: "MOBI" },
            sha = sha,
            target = target,
            sourceName = sourceName,
            sizeBytes = size,
            now = now,
            dao = dao,
            seriesDao = seriesDao,
            bookAuthorDao = bookAuthorDao,
            coversDir = coversDir,
        )
    }.onFailure {
        target.delete()
    }.getOrThrow()
}

@Suppress("LongParameterList")
private suspend fun importTextFile(
    tmp: File,
    sha: String,
    size: Long,
    sourceName: String,
    textFormat: TextInputFormat,
    booksDir: File,
    dao: BookDao,
    now: Long,
    seriesDao: SeriesDao?,
    bookAuthorDao: BookAuthorDao?,
    coversDir: File,
): ImportResult {
    dao.bySha(sha)?.let { existing ->
        val verification = Epub.open(File(existing.privatePath)).use { it.verify() }
        return ImportResult(existing, alreadyInLibrary = true, verification)
    }

    val target = File(booksDir, "$sha.epub")
    val fallbackTitle = sourceName.substringBeforeLast('.').ifBlank { sourceName }
    val persistedFormat = if (textFormat == TextInputFormat.MARKDOWN) "MD" else "TXT"
    return runCatching {
        val packagedMeta = tmp.inputStream().buffered().use { input ->
            TextEpubPackager.write(
                input = input,
                output = target,
                format = textFormat,
                fallbackTitle = fallbackTitle,
            )
        }
        val epubMeta = readExtractedEpubMeta(target)
        if (epubMeta.verification.blocks == 0) {
            throw EpubException("Arquivo de texto sem conteúdo traduzível extraível")
        }
        persistImportedBook(
            meta = epubMeta,
            fallbackTitle = packagedMeta.title,
            fallbackAuthor = packagedMeta.author,
            fallbackLanguage = packagedMeta.language,
            format = persistedFormat,
            sha = sha,
            target = target,
            sourceName = sourceName,
            sizeBytes = size,
            now = now,
            dao = dao,
            seriesDao = seriesDao,
            bookAuthorDao = bookAuthorDao,
            coversDir = coversDir,
        )
    }.onFailure {
        target.delete()
    }.getOrThrow()
}

/**
 * Copies [input] into [booksDir] as `<sha256>.epub` and records it, but only after [Epub.open]
 * accepts it (readable, DRM-free, safe ZIP). Throws [EpubException] with a pt-BR message otherwise.
 * The same file imported twice returns the existing book.
 */
@Suppress("LongParameterList")
suspend fun importEpub(
    input: InputStream,
    sourceName: String,
    booksDir: File,
    dao: BookDao,
    now: Long = System.currentTimeMillis(),
    mobiToEpub: (source: File, targetEpub: File) -> MobiConvertedMeta = ::defaultConvertMobi,
    seriesDao: SeriesDao? = null,
    bookAuthorDao: BookAuthorDao? = null,
    coversDir: File? = null,
): ImportResult = withContext(Dispatchers.IO) {
    booksDir.mkdirs()
    val resolvedCoversDir = coversDir ?: defaultCoversDir(booksDir)
    val tmp = File.createTempFile("import-", ".tmp", booksDir)
    try {
        val (sha, size) = copyStreamWithSha(input, tmp)
        when (sniff(tmp, sourceName)) {
            FileFormat.EPUB -> importEpubFile(tmp, sha, size, sourceName, booksDir, dao, now, seriesDao, bookAuthorDao, resolvedCoversDir)
            FileFormat.MOBI -> importMobiFile(tmp, sha, size, sourceName, booksDir, dao, now, mobiToEpub, seriesDao, bookAuthorDao, resolvedCoversDir)
            FileFormat.TXT -> importTextFile(tmp, sha, size, sourceName, TextInputFormat.TXT, booksDir, dao, now, seriesDao, bookAuthorDao, resolvedCoversDir)
            FileFormat.MARKDOWN -> importTextFile(tmp, sha, size, sourceName, TextInputFormat.MARKDOWN, booksDir, dao, now, seriesDao, bookAuthorDao, resolvedCoversDir)
        }
    } finally {
        tmp.delete() // no-op once renamed
    }
}

@Suppress("LongParameterList")
suspend fun importBook(
    input: InputStream,
    sourceName: String,
    booksDir: File,
    dao: BookDao,
    now: Long = System.currentTimeMillis(),
    mobiToEpub: (source: File, targetEpub: File) -> MobiConvertedMeta = ::defaultConvertMobi,
    seriesDao: SeriesDao? = null,
    bookAuthorDao: BookAuthorDao? = null,
    coversDir: File? = null,
): ImportResult = importEpub(input, sourceName, booksDir, dao, now, mobiToEpub, seriesDao, bookAuthorDao, coversDir)

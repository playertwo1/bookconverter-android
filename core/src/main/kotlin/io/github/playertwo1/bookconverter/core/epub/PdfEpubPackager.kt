package io.github.playertwo1.bookconverter.core.epub

import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Writes a text-first EPUB 3 from page-ordered PDF text without retaining the whole document in RAM. */
object PdfEpubPackager {
    const val MAX_PAGES = 500
    const val MAX_EXTRACTED_BYTES = 20L * 1024 * 1024
    private const val CHAPTER_PAGES = 20

    fun write(
        output: File,
        pageCount: Int,
        title: String,
        language: String?,
        incompletePages: Set<Int> = emptySet(),
        chapterTitles: Map<Int, String> = emptyMap(),
        readPage: (Int) -> String,
    ) {
        require(pageCount in 1..MAX_PAGES) { "PDF deve conter de 1 a $MAX_PAGES páginas" }
        require(title.isNotBlank()) { "Informe um título para o EPUB" }
        require(incompletePages.all { it in 0 until pageCount }) { "Página incompleta fora do documento" }
        require(chapterTitles.keys.all { it in 0 until pageCount }) { "Capítulo fora do documento" }
        require(output.name.endsWith(".epub", ignoreCase = true)) { "O destino precisa terminar em .epub" }

        val cleanChapterTitles = chapterTitles
            .mapValues { (_, label) -> sanitizeXml10(label).trim() }
            .filterValues { it.isNotEmpty() }
            .toSortedMap()
        val chapterCount = (pageCount + CHAPTER_PAGES - 1) / CHAPTER_PAGES
        val id = "urn:uuid:${UUID.randomUUID()}"
        val now = Instant.now().toString().substringBefore('.') + "Z"
        val resolvedLanguage = language?.let { sanitizeXml10(it).trim() }?.takeIf { it.isNotEmpty() } ?: "und"
        val manifest = buildString {
            append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>")
            append("<item id=\"css\" href=\"styles/book.css\" media-type=\"text/css\"/>")
            repeat(pageCount) { index ->
                append("<item id=\"page-").append(index + 1).append("\" href=\"text/page-")
                    .append(index + 1).append(".xhtml\" media-type=\"application/xhtml+xml\"/>")
            }
        }
        val nav = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>Sumário</title><link rel=\"stylesheet\" href=\"styles/book.css\"/></head><body><nav epub:type=\"toc\" id=\"toc\"><h1>Sumário</h1><ol>")
            if (cleanChapterTitles.isNotEmpty()) {
                val firstTitled = cleanChapterTitles.firstKey()
                if (firstTitled > 0) {
                    val rangeLabel = if (firstTitled == 1) "Página 1" else "Páginas 1–$firstTitled"
                    append("<li><a href=\"text/page-1.xhtml\">").append(rangeLabel).append("</a></li>")
                }
                cleanChapterTitles.forEach { (pageIndex, chapterTitle) ->
                    append("<li><a href=\"text/page-").append(pageIndex + 1).append(".xhtml\">")
                        .append(escape(chapterTitle)).append("</a></li>")
                }
            } else {
                repeat(chapterCount) { chapter ->
                    val first = chapter * CHAPTER_PAGES + 1
                    val last = minOf(pageCount, first + CHAPTER_PAGES - 1)
                    val label = if (first == last) "Página $first" else "Páginas $first–$last"
                    append("<li><a href=\"text/page-").append(first).append(".xhtml\">")
                        .append(label).append("</a></li>")
                }
            }
            append("</ol></nav></body></html>")
        }
        val opf = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?><package xmlns=\"http://www.idpf.org/2007/opf\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" version=\"3.0\" unique-identifier=\"book-id\"><metadata><dc:identifier id=\"book-id\">")
            append(escape(id)).append("</dc:identifier><dc:title>").append(escape(title.trim())).append("</dc:title>")
            append("<dc:language>").append(escape(resolvedLanguage)).append("</dc:language>")
            append("<meta property=\"dcterms:modified\">").append(now).append("</meta></metadata><manifest>")
                .append(manifest).append("</manifest><spine>")
            repeat(pageCount) { append("<itemref idref=\"page-").append(it + 1).append("\"/>") }
            append("</spine></package>")
        }

        output.parentFile?.let { parent -> require(parent.exists() || parent.mkdirs()) { "Não foi possível criar a pasta de saída" } }
        var totalBytes = 0L
        var hasText = false
        try {
            ZipOutputStream(FileOutputStream(output)).use { zip ->
                putStored(zip, "mimetype", "application/epub+zip".toByteArray(Charsets.US_ASCII))
                put(zip, "META-INF/container.xml", """<?xml version="1.0" encoding="UTF-8"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
                put(zip, "OEBPS/content.opf", opf.toByteArray(Charsets.UTF_8))
                put(zip, "OEBPS/nav.xhtml", nav.toByteArray(Charsets.UTF_8))
                put(zip, "OEBPS/styles/book.css", "body{font-family:serif;line-height:1.55;margin:5%;}h1{font-size:1.25em;} .missing{font-style:italic;}".toByteArray())
                repeat(pageCount) { index ->
                    val text = readPage(index).trim()
                    val bytes = text.toByteArray(Charsets.UTF_8)
                    totalBytes += bytes.size
                    require(totalBytes <= MAX_EXTRACTED_BYTES) { "Texto extraído ultrapassa 20 MiB" }
                    if (text.isNotEmpty()) hasText = true
                    if (text.isEmpty() && index !in incompletePages) throw EpubException("A página ${index + 1} não tem texto extraível")
                    val pageMarkup = buildString {
                        append("<?xml version=\"1.0\" encoding=\"utf-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>Página ")
                            .append(index + 1).append("</title><link rel=\"stylesheet\" href=\"../styles/book.css\"/></head><body><h1>Página ")
                            .append(index + 1).append("</h1>")
                        if (text.isEmpty()) {
                            append("<p class=\"missing\">[Página sem texto extraível]</p>")
                        } else {
                            text.split(Regex("\\n{2,}")).forEach { paragraph -> append("<p>").append(escape(paragraph.replace('\n', ' '))).append("</p>") }
                        }
                        append("</body></html>")
                    }
                    put(zip, "OEBPS/text/page-${index + 1}.xhtml", pageMarkup.toByteArray(Charsets.UTF_8))
                }
                if (!hasText) throw EpubException("PDF sem texto extraível; nenhum EPUB foi gerado")
            }
        } catch (error: Throwable) {
            output.delete()
            throw error
        }
    }

    private fun put(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun putStored(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = size
            crc = CRC32().apply { update(bytes) }.value
        }
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun escape(value: String): String = sanitizeXml10(value)
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun sanitizeXml10(value: String): String = buildString {
        value.codePoints().forEach { codePoint ->
            if (codePoint == 0x9 ||
                codePoint == 0xA ||
                codePoint == 0xD ||
                codePoint in 0x20..0xD7FF ||
                codePoint in 0xE000..0xFFFD ||
                codePoint in 0x10000..0x10FFFF
            ) {
                appendCodePoint(codePoint)
            }
        }
    }
}

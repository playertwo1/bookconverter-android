package io.github.playertwo1.bookconverter.core

import com.adobe.epubcheck.api.EpubCheck
import com.adobe.epubcheck.util.DefaultReportImpl
import io.github.playertwo1.bookconverter.core.epub.BilingualPlacement
import io.github.playertwo1.bookconverter.core.epub.BilingualStyleConfig
import io.github.playertwo1.bookconverter.core.epub.BilingualStylePreset
import io.github.playertwo1.bookconverter.core.epub.ContentFilterRules
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubExportMode
import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.core.epub.MobiEpubPackager
import io.github.playertwo1.bookconverter.core.epub.PdfEpubPackager
import io.github.playertwo1.bookconverter.core.epub.TextEpubPackager
import io.github.playertwo1.bookconverter.core.epub.TextInputFormat
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** W3C EPUBCheck over the EPUBs the app writes. Test-only dependency: it never ships in the APK. */
class EpubCheckTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun errors(epub: File): Int {
        val report = DefaultReportImpl(epub.name)
        EpubCheck(epub, report).doValidate()
        return report.errorCount + report.fatalErrorCount
    }

    private val chapters = listOf("c1", "c2", "c3")

    private fun chapter(id: String, extra: String = "") = """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>$id</title></head><body><h1 id="$id">Chapter $id</h1><p>Text of $id. <a href="c1.xhtml#c1">start</a></p>$extra</body></html>"""

    /** A small fictitious book: three chapters in a fixed order, with a table of contents pointing at anchors. */
    private fun book(name: String, version: String, extra: String = ""): File {
        val file = tmp.newFile(name)
        val epub3 = version == "3.0"
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(path: String, text: String, stored: Boolean = false) {
                val data = text.toByteArray()
                val entry = ZipEntry(path)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = data.size.toLong()
                    entry.crc = CRC32().apply { update(data) }.value
                }
                zip.putNextEntry(entry)
                zip.write(data)
                zip.closeEntry()
            }
            put("mimetype", "application/epub+zip", stored = true)
            put(
                "META-INF/container.xml",
                """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            )
            val toc = if (epub3) {
                """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>"""
            } else {
                """<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>"""
            }
            val items = chapters.joinToString("") { """<item id="$it" href="$it.xhtml" media-type="application/xhtml+xml"/>""" }
            val refs = chapters.joinToString("") { """<itemref idref="$it"/>""" }
            val modified = if (epub3) """<meta property="dcterms:modified">2026-01-01T00:00:00Z</meta>""" else ""
            put(
                "OEBPS/content.opf",
                """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="$version" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">urn:uuid:00000000-0000-4000-8000-000000000001</dc:identifier><dc:title>Fictitious Book</dc:title><dc:language>en</dc:language>$modified</metadata><manifest>$toc$items</manifest><spine${if (epub3) "" else " toc=\"ncx\""}>$refs</spine></package>""",
            )
            if (epub3) {
                val links = chapters.joinToString("") { """<li><a href="$it.xhtml#$it">Chapter $it</a></li>""" }
                put(
                    "OEBPS/nav.xhtml",
                    """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><ol>$links</ol></nav></body></html>""",
                )
            } else {
                val points = chapters.mapIndexed { i, id ->
                    """<navPoint id="p$id" playOrder="${i + 1}"><navLabel><text>Chapter $id</text></navLabel><content src="$id.xhtml#$id"/></navPoint>"""
                }.joinToString("")
                put(
                    "OEBPS/toc.ncx",
                    """<?xml version="1.0"?><ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><head><meta name="dtb:uid" content="urn:uuid:00000000-0000-4000-8000-000000000001"/></head><docTitle><text>Fictitious Book</text></docTitle><navMap>$points</navMap></ncx>""",
                )
            }
            chapters.forEach { put("OEBPS/$it.xhtml", chapter(it, if (it == "c2") extra else "")) }
        }
        return file
    }

    private fun exportAndAssertOrderAndNavigation(original: File) {
        val output = File(tmp.root, "out-${original.name}")
        val report = EpubExporter.exportPtBr(original, output, mapOf("0:0" to "Capítulo um", "2:0" to "Capítulo três"))
        assertTrue(report.issues.toString(), report.valid)
        assertEquals(0, errors(output))
        Epub.open(output).use { exported ->
            assertEquals(chapters.map { "OEBPS/$it.xhtml" }, exported.spine)
            assertEquals(chapters.map { "OEBPS/$it.xhtml" }, exported.toc.map { it.path })
            assertEquals(chapters, exported.toc.map { it.fragment })
            assertEquals("Capítulo três", exported.blocks().first { it.spineIndex == 2 }.text)
        }
    }

    @Test
    fun exportedEpub3PassesAndKeepsChapterOrderAndNavigation() {
        val original = book("epub3.epub", "3.0")
        assertEquals(0, errors(original))
        exportAndAssertOrderAndNavigation(original)
    }

    @Test
    fun exportedEpub2PassesAndKeepsChapterOrderAndNavigation() {
        val original = book("epub2.epub", "2.0")
        assertEquals(0, errors(original))
        exportAndAssertOrderAndNavigation(original)
    }

    private fun assertBilingualExportValid(original: File, isEpub3: Boolean) {
        assertEquals("Original fixture must be valid before export", 0, errors(original))
        val translations = Epub.open(original).use { src ->
            src.blocks().associate { block ->
                block.id to "Tradução ${block.id}: ${block.text}"
            }
        }
        val output = File(tmp.root, "bilingual-${original.name}")
        val report = EpubExporter.exportPtBr(original, output, translations, mode = EpubExportMode.BILINGUAL)
        assertTrue("Bilingual validation issues: ${report.issues}", report.valid)
        assertEquals("W3C EPUBCheck errors for ${original.name}", 0, errors(output))

        Epub.open(output).use { exported ->
            assertEquals(chapters.map { "OEBPS/$it.xhtml" }, exported.spine)
            assertEquals(chapters.map { "OEBPS/$it.xhtml" }, exported.toc.map { it.path })
            assertEquals(chapters, exported.toc.map { it.fragment })

            val c1Doc = Jsoup.parse(String(exported.readEntry("OEBPS/c1.xhtml")!!, Charsets.UTF_8), "", Parser.xmlParser())
            assertEquals(1, c1Doc.select("#c1").size)
            val c1Heading = c1Doc.selectFirst("h1#c1")!!
            assertEquals("Chapter c1", c1Heading.text())
            val c1HeadingTrans = c1Heading.nextElementSibling()!!
            assertEquals("p", c1HeadingTrans.normalName())
            assertTrue(c1HeadingTrans.hasClass("bc-bilingual-trans"))
            assertFalse("Sibling translation must not copy id", c1HeadingTrans.hasAttr("id"))
            assertEquals("pt-BR", if (isEpub3) c1HeadingTrans.attr("lang") else c1HeadingTrans.attr("xml:lang"))
            assertTrue(c1HeadingTrans.text().startsWith("Tradução 0:0:"))
            assertTrue(
                c1Doc.select("head style[type=text/css]").any {
                    it.text().contains(".bc-bilingual-trans") || it.data().contains(".bc-bilingual-trans")
                },
            )

            val c2Doc = Jsoup.parse(String(exported.readEntry("OEBPS/c2.xhtml")!!, Charsets.UTF_8), "", Parser.xmlParser())
            assertEquals(1, c2Doc.select("#c2").size)
            // Container-bound tags must append translation inline rather than adding invalid sibling tags
            assertTrue(c2Doc.select("ul > p.bc-bilingual-trans, ol > p.bc-bilingual-trans, tr > p.bc-bilingual-trans, dl > p.bc-bilingual-trans, figure > p.bc-bilingual-trans").isEmpty())
            assertTrue(c2Doc.select("li > span.bc-bilingual-trans").isNotEmpty())
            assertTrue(c2Doc.select("th > span.bc-bilingual-trans").isNotEmpty())
            assertTrue(c2Doc.select("td > span.bc-bilingual-trans").isNotEmpty())
            assertTrue(c2Doc.select("dt > span.bc-bilingual-trans").isNotEmpty())
            assertTrue(c2Doc.select("dd > span.bc-bilingual-trans").isNotEmpty())
            if (isEpub3) {
                assertTrue(c2Doc.select("figcaption > span.bc-bilingual-trans").isNotEmpty())
            }
        }
    }

    @Test
    fun bilingualEpub3PassesEpubCheckWithComplexMarkupAndTocAnchors() {
        val complexExtra = """
      <h2 id="sub2">Subsection</h2>
      <div>Bare div prose.</div>
      <blockquote><p>Quoted paragraph.</p></blockquote>
      <ul><li>Bullet one</li><li>Bullet two</li></ul>
      <ol><li>Numbered one</li></ol>
      <dl><dt>Term</dt><dd>Definition</dd></dl>
      <table><tr><th>Header</th></tr><tr><td>Cell value</td></tr></table>
      <figure><figcaption>Figure caption</figcaption></figure>
        """.trimIndent()
        val original = book("bilingual-epub3.epub", "3.0", extra = complexExtra)
        assertBilingualExportValid(original, isEpub3 = true)
    }

    @Test
    fun bilingualEpub2PassesEpubCheckWithComplexMarkupAndTocAnchors() {
        val complexExtra = """
      <h2 id="sub2">Subsection</h2>
      <div>Bare div prose.</div>
      <blockquote><p>Quoted paragraph.</p></blockquote>
      <ul><li>Bullet one</li><li>Bullet two</li></ul>
      <ol><li>Numbered one</li></ol>
      <dl><dt>Term</dt><dd>Definition</dd></dl>
      <table><tr><th>Header</th></tr><tr><td>Cell value</td></tr></table>
        """.trimIndent()
        val original = book("bilingual-epub2.epub", "2.0", extra = complexExtra)
        assertBilingualExportValid(original, isEpub3 = false)
    }

    @Test
    fun exportingRealFixturesBilingualAddsNoValidationErrors() {
        val fixtures = File(System.getProperty("books.dir")).listFiles { f -> f.extension == "epub" }.orEmpty()
        assertTrue("sem livros de teste", fixtures.isNotEmpty())
        for (original in fixtures.sortedBy { it.name }) {
            val sampleTranslations = Epub.open(original).use { src ->
                src.blocks().take(5).associate { it.id to "Tradução: ${it.text}" }
            }
            val output = File(tmp.root, "bilingual-out-${original.name}")
            val report = EpubExporter.exportPtBr(original, output, sampleTranslations, mode = EpubExportMode.BILINGUAL)
            assertTrue("${original.name}: ${report.issues}", report.valid)
            val before = errors(original)
            val after = errors(output)
            println("EPUBCheck bilingual ${original.name}: original=$before exportado=$after")
            assertTrue("${original.name}: original=$before exportado=$after", after <= before)
        }
    }

    @Test
    fun brokenInternalLinkFailsValidation() {
        val broken = book("broken.epub", "3.0", extra = """<p><a href="c3.xhtml#missing">broken</a></p>""")
        assertNotEquals(0, errors(broken))
    }

    @Test
    fun exportingRealFixturesAddsNoValidationErrors() {
        val fixtures = File(System.getProperty("books.dir")).listFiles { f -> f.extension == "epub" }.orEmpty()
        assertTrue("sem livros de teste", fixtures.isNotEmpty())
        for (original in fixtures.sortedBy { it.name }) {
            val output = File(tmp.root, "out-${original.name}")
            val report = EpubExporter.exportPtBr(original, output, emptyMap())
            assertTrue("${original.name}: ${report.issues}", report.valid)
            val before = errors(original)
            val after = errors(output)
            println("EPUBCheck ${original.name}: original=$before exportado=$after")
            assertTrue("${original.name}: original=$before exportado=$after", after <= before)
        }
    }

    @Test
    fun mobiAndPdfPackagersWriteValidEpub() {
        val extracted = tmp.newFolder("mobi")
        val markup = File(extracted, "markup").apply { mkdirs() }
        val resources = File(extracted, "resources").apply { mkdirs() }
        File(markup, "part_0000.html").writeText(
            """<html><head><title>One</title></head><body><h1>One</h1><p>Text.</p><img recindex="1"/></body></html>""",
        )
        File(resources, "res_00000.png").writeBytes(
            java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="),
        )
        File(resources, "flow_00001.css").writeText("body { margin: 1em; }")
        val mobi = File(tmp.root, "mobi.epub")
        MobiEpubPackager.packageExtractedDir(extracted, mobi, "Fictitious MOBI", "Author", "en")

        val pdf = File(tmp.root, "pdf.epub")
        PdfEpubPackager.write(pdf, 3, "Fictitious PDF", "en") { "Page ${it + 1} text." }

        assertEquals("MOBI", 0, errors(mobi))
        assertEquals("PDF", 0, errors(pdf))
    }

    @Test
    fun mobiPackagerWithFlowAndPartAliasesPassesEpubCheck() {
        val extracted = tmp.newFolder("kf8_aliases")
        val markup = File(extracted, "markup").apply { mkdirs() }
        val resources = File(extracted, "resources").apply { mkdirs() }
        val png1x1 = java.util.Base64.getDecoder()
            .decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")

        File(resources, "res_00000.png").writeBytes(png1x1)
        File(resources, "res_00001.png").writeBytes(png1x1)
        File(resources, "flow_00001.css").writeText("""@import "flow00002.css"; body { margin: 1em; }""")
        File(resources, "flow_00002.css").writeText("p { text-indent: 1em; }")
        File(resources, "toc.ncx").writeText(
            """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <navMap>
    <navPoint id="np1" playOrder="1">
      <navLabel><text>Chapter 1</text></navLabel>
      <content src="part00000.html#start"/>
    </navPoint>
    <navPoint id="np2" playOrder="2">
      <navLabel><text>Section 1.2</text></navLabel>
      <content src="part00000.html#middle"/>
    </navPoint>
    <navPoint id="np3" playOrder="3">
      <navLabel><text>Chapter 2</text></navLabel>
      <content src="part00001.html#anchor"/>
    </navPoint>
  </navMap>
</ncx>""",
            Charsets.UTF_8,
        )

        File(markup, "part_0000.html").writeText(
            """<html>
<head>
  <title>Chapter 1</title>
  <link rel="stylesheet" type="text/css" href="flow00001.css"/>
</head>
<body>
  <h1 id="start">Chapter 1</h1>
  <p id="middle">See <a href="part00001.html#anchor">Chapter 2</a>.</p>
  <p><img recindex="2" alt="Illustration"/></p>
</body>
</html>""",
            Charsets.UTF_8,
        )
        File(markup, "part_0001.html").writeText(
            """<html>
<head>
  <title>Chapter 2</title>
  <link rel="stylesheet" type="text/css" href="flow00001.css"/>
</head>
<body>
  <h1 id="anchor">Chapter 2</h1>
  <p>Back to <a href="part00000.html#start">Chapter 1</a>.</p>
</body>
</html>""",
            Charsets.UTF_8,
        )

        val epub = File(tmp.root, "kf8-aliases.epub")
        MobiEpubPackager.packageExtractedDir(extracted, epub, "KF8 Aliases", "Author", "en")

        assertEquals("KF8 aliases EPUBCheck errors", 0, errors(epub))
    }

    @Test
    fun localizedMetadataAndTocPassEpubCheckForEpub2AndEpub3InMonolingualAndBilingualModes() {
        for (version in listOf("3.0", "2.0")) {
            val original = book("localized-$version.epub", version)
            assertEquals("Original $version fixture must be valid", 0, errors(original))

            val translations = mapOf(
                "${Epub.METADATA_SPINE_INDEX}:0" to "Livro Fictício",
                "${Epub.TOC_SPINE_INDEX}:0" to "Capítulo c1 Traduzido",
                "${Epub.TOC_SPINE_INDEX}:1" to "Capítulo c2 Traduzido",
                "${Epub.TOC_SPINE_INDEX}:2" to "Capítulo c3 Traduzido",
                "0:0" to "Capítulo um",
                "2:0" to "Capítulo três",
            )

            val monoOut = File(tmp.root, "localized-mono-$version.epub")
            val monoReport = EpubExporter.exportPtBr(original, monoOut, translations, EpubExportMode.MONOLINGUAL)
            assertTrue("Mono $version validation issues: ${monoReport.issues}", monoReport.valid)
            assertEquals("Mono $version EPUBCheck errors", 0, errors(monoOut))
            Epub.open(monoOut).use { exported ->
                assertEquals("Livro Fictício", exported.title)
                assertEquals("pt-BR", exported.language)
                assertEquals(listOf("Capítulo c1 Traduzido", "Capítulo c2 Traduzido", "Capítulo c3 Traduzido"), exported.toc.map { it.title })
            }

            val biOut = File(tmp.root, "localized-bi-$version.epub")
            val biReport = EpubExporter.exportPtBr(original, biOut, translations, EpubExportMode.BILINGUAL)
            assertTrue("Bilingual $version validation issues: ${biReport.issues}", biReport.valid)
            assertEquals("Bilingual $version EPUBCheck errors", 0, errors(biOut))
            Epub.open(biOut).use { exported ->
                assertEquals("Fictitious Book — Livro Fictício", exported.title)
                assertEquals(listOf("en", "pt-BR"), exported.languages)
                assertEquals(
                    listOf(
                        "Chapter c1 — Capítulo c1 Traduzido",
                        "Chapter c2 — Capítulo c2 Traduzido",
                        "Chapter c3 — Capítulo c3 Traduzido",
                    ),
                    exported.toc.map { it.title },
                )
            }
        }
    }

    @Test
    fun bilingualStylePresetsPlacementColorsAndSanitizedCustomCssPassEpubCheckForEpub2AndEpub3() {
        val extraInlineMarkup = "<ul><li>List item one</li></ul><table><tr><td>Cell one</td></tr></table>"
        val styles = listOf(
            "above-italic-colors" to BilingualStyleConfig(
                placement = BilingualPlacement.ABOVE,
                preset = BilingualStylePreset.ITALIC_SUBTLE,
                originalColorHex = "#1F2937",
                translatedColorHex = "#1D4ED8",
                customCss = "letter-spacing: 0.02em;",
            ),
            "below-card-unsafe-css" to BilingualStyleConfig(
                placement = BilingualPlacement.BELOW,
                preset = BilingualStylePreset.INDENTED_CARD,
                originalColorHex = "#4B5563",
                translatedColorHex = "#047857",
                customCss = "font-style: italic; </style><script>alert(1)</script>; } body { color: red; };",
            ),
            "above-minimal" to BilingualStyleConfig(
                placement = BilingualPlacement.ABOVE,
                preset = BilingualStylePreset.MINIMAL,
            ),
            "right-classic-gap-6" to BilingualStyleConfig(
                placement = BilingualPlacement.RIGHT,
                preset = BilingualStylePreset.CLASSIC_BORDER,
                originalColorHex = "#1F2937",
                translatedColorHex = "#1D4ED8",
                columnGapPercent = 6,
            ),
            "left-card-gap-8" to BilingualStyleConfig(
                placement = BilingualPlacement.LEFT,
                preset = BilingualStylePreset.INDENTED_CARD,
                customCss = "font-style: italic;",
                columnGapPercent = 8,
            ),
        )

        for (version in listOf("3.0", "2.0")) {
            val original = book("styled-$version.epub", version, extra = extraInlineMarkup)
            assertEquals("Original $version fixture must be valid", 0, errors(original))
            val translations = Epub.open(original).use { src ->
                src.blocks().associate { block -> block.id to "Tradução ${block.id}: ${block.text}" }
            }

            for ((tag, style) in styles) {
                val output = File(tmp.root, "styled-$version-$tag.epub")
                val report = EpubExporter.exportPtBr(
                    originalFile = original,
                    outputFile = output,
                    translatedByBlockId = translations,
                    mode = EpubExportMode.BILINGUAL,
                    bilingualStyle = style,
                )
                assertTrue("$version/$tag validation issues: ${report.issues}", report.valid)
                assertEquals("W3C EPUBCheck errors for $version/$tag", 0, errors(output))
            }
        }
    }

    @Test
    fun packagedTxtAndMarkdownEpub3AndExportsPassEpubCheck() {
        val txtOut = File(tmp.root, "sample-txt.epub")
        val txtContent = "\uFEFFChapter One\r\n\r\nFirst paragraph with <escaped> & \"quoted\" text.\r\n\r\nSecond paragraph to trigger partitioning."
        TextEpubPackager.write(
            input = txtContent.byteInputStream(Charsets.UTF_8),
            output = txtOut,
            format = TextInputFormat.TXT,
            fallbackTitle = "Sample TXT Book",
            maxChapterChars = 60,
        )
        assertEquals("W3C EPUBCheck errors for packaged TXT EPUB 3", 0, errors(txtOut))

        val mdOut = File(tmp.root, "sample-md.epub")
        val mdContent = """
            ---
            title: "Markdown Technical Book"
            author: "Grace Hopper"
            language: en
            ---

            # Overview

            Intro paragraph with **bold**, *italic*, `code()`, and [link](https://example.com/docs?a=1&b=2).

            > Quoted note for readers.

            - Unordered item A
            - Unordered item B

            1. Ordered step 1
            2. Ordered step 2

            | Key | Value |
            | --- | --- |
            | Format | EPUB 3 |
            | Code | Untranslated |

            ```python
            def greet(name: str) -> str:
                return f"Hello, {name}!"
            ```

            # Next Section

            Final paragraph with [relative link](local.md) rendered safely.
        """.trimIndent()
        TextEpubPackager.write(
            input = mdContent.byteInputStream(Charsets.UTF_8),
            output = mdOut,
            format = TextInputFormat.MARKDOWN,
            fallbackTitle = "fallback",
        )
        assertEquals("W3C EPUBCheck errors for packaged Markdown EPUB 3", 0, errors(mdOut))

        val translations = Epub.open(mdOut).use { src ->
            src.extractBlocks(ContentFilterRules.DEFAULT).blocks.associate { it.id to "Traduzido: ${it.text}" }
        }
        val monoOut = File(tmp.root, "sample-md-mono.epub")
        val monoReport = EpubExporter.exportPtBr(
            originalFile = mdOut,
            outputFile = monoOut,
            translatedByBlockId = translations,
            mode = EpubExportMode.MONOLINGUAL,
        )
        assertTrue("Monolingual Markdown export issues: ${monoReport.issues}", monoReport.valid)
        assertEquals("W3C EPUBCheck errors for monolingual Markdown export", 0, errors(monoOut))

        val bilingualOut = File(tmp.root, "sample-md-bilingual.epub")
        val bilingualReport = EpubExporter.exportPtBr(
            originalFile = mdOut,
            outputFile = bilingualOut,
            translatedByBlockId = translations,
            mode = EpubExportMode.BILINGUAL,
        )
        assertTrue("Bilingual Markdown export issues: ${bilingualReport.issues}", bilingualReport.valid)
        assertEquals("W3C EPUBCheck errors for bilingual Markdown export", 0, errors(bilingualOut))
    }
}

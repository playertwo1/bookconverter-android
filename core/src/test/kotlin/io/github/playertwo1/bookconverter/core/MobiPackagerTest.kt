package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.MobiEpubPackager
import io.github.playertwo1.bookconverter.core.epub.MobiKind
import io.github.playertwo1.bookconverter.core.epub.MobiSniffer
import io.github.playertwo1.bookconverter.core.epub.Verification
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

class MobiPackagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createSyntheticMobi(version: Int, encryption: Int, record0Offset: Int = 82): ByteArray {
        val size = record0Offset + 40
        val bytes = ByteArray(size)
        "BOOKMOBI".toByteArray(Charsets.US_ASCII).copyInto(bytes, destinationOffset = 60)
        bytes[78] = ((record0Offset shr 24) and 0xFF).toByte()
        bytes[79] = ((record0Offset shr 16) and 0xFF).toByte()
        bytes[80] = ((record0Offset shr 8) and 0xFF).toByte()
        bytes[81] = (record0Offset and 0xFF).toByte()

        bytes[record0Offset + 12] = ((encryption shr 8) and 0xFF).toByte()
        bytes[record0Offset + 13] = (encryption and 0xFF).toByte()

        bytes[record0Offset + 36] = ((version shr 24) and 0xFF).toByte()
        bytes[record0Offset + 37] = ((version shr 16) and 0xFF).toByte()
        bytes[record0Offset + 38] = ((version shr 8) and 0xFF).toByte()
        bytes[record0Offset + 39] = (version and 0xFF).toByte()
        return bytes
    }

    @Test
    fun probeDetectsMobi6NonDrm() {
        val mobiBytes = createSyntheticMobi(version = 6, encryption = 0)
        val file = tempFolder.newFile("test.mobi").apply { writeBytes(mobiBytes) }

        val probe = MobiSniffer.probe(file)
        assertNotNull(probe)
        assertEquals(MobiKind.MOBI, probe!!.kind)
        assertFalse(probe.isDrm)
        assertEquals(6, probe.headerVersion)
        assertEquals(0, probe.encryptionType)

        // ByteArray overload
        val probeBytes = MobiSniffer.probe(mobiBytes)
        assertEquals(probe, probeBytes)
    }

    @Test
    fun probeDetectsAzw3NonDrm() {
        val azw3Bytes = createSyntheticMobi(version = 8, encryption = 0)
        val file = tempFolder.newFile("test.azw3").apply { writeBytes(azw3Bytes) }

        val probe = MobiSniffer.probe(file)
        assertNotNull(probe)
        assertEquals(MobiKind.AZW3, probe!!.kind)
        assertFalse(probe.isDrm)
        assertEquals(8, probe.headerVersion)
        assertEquals(0, probe.encryptionType)
    }

    @Test
    fun probeDetectsDrm() {
        val drmBytes = createSyntheticMobi(version = 6, encryption = 2)
        val file = tempFolder.newFile("drm.mobi").apply { writeBytes(drmBytes) }

        val probe = MobiSniffer.probe(file)
        assertNotNull(probe)
        assertTrue(probe!!.isDrm)
        assertEquals(2, probe.encryptionType)
    }

    @Test
    fun probeDetectsOldMobipocketDrm() {
        val drmBytes = createSyntheticMobi(version = 6, encryption = 1)
        val file = tempFolder.newFile("old_drm.mobi").apply { writeBytes(drmBytes) }

        val probe = MobiSniffer.probe(file)
        assertNotNull(probe)
        assertTrue(probe!!.isDrm)
        assertEquals(1, probe.encryptionType)
    }

    @Test
    fun probeReturnsNullOnNonMobi() {
        val dummy = ByteArray(120) { 0x41 }
        val file = tempFolder.newFile("dummy.txt").apply { writeBytes(dummy) }
        assertNull(MobiSniffer.probe(file))
        assertNull(MobiSniffer.probe(dummy))
    }

    @Test
    fun probeReturnsNullOnTruncatedFile() {
        val truncated = ByteArray(50) { 0x42 }
        val file = tempFolder.newFile("short.bin").apply { writeBytes(truncated) }
        assertNull(MobiSniffer.probe(file))
    }

    @Test
    fun probeReturnsNullOnOutOfBoundsRecord0() {
        val mobiBytes = createSyntheticMobi(version = 6, encryption = 0, record0Offset = 500)
        // Write only 100 bytes, so record 0 at 500 is out of bounds
        val truncatedMobi = mobiBytes.sliceArray(0 until 100)
        val file = tempFolder.newFile("corrupt.mobi").apply { writeBytes(truncatedMobi) }
        assertNull(MobiSniffer.probe(file))
    }

    @Test
    fun packageExtractedDirProducesValidEpubWithHighCoverageAndCleanTOC() {
        val extractedDir = tempFolder.newFolder("extracted")
        val markupDir = File(extractedDir, "markup").apply { mkdirs() }
        val resourcesDir = File(extractedDir, "resources").apply { mkdirs() }

        // Chapter 1: loose text in body + accents + img + p + ending loose text
        val part0 = File(markupDir, "part_0000.html")
        part0.writeText(
            """<!DOCTYPE html>
<html>
<head><title>Primeiro Capítulo</title></head>
<body>
  <h1>Capítulo 1: O Início</h1>
  Texto solto direto no body com acentuação: coração, bênção, ação e história.
  <img src="cover.png" alt="Capa do livro"/>
  <p>Este é um parágrafo perfeitamente estruturado com <b>negrito</b> e <i>itálico</i>.</p>
  Mais texto solto após o parágrafo no corpo do documento para testar cobertura completa.
</body>
</html>""",
            Charsets.UTF_8,
        )

        // Chapter 2: another chapter with loose text and recindex reference
        val part1 = File(markupDir, "part_0001.html")
        part1.writeText(
            """<!DOCTYPE html>
<html>
<body>
  <h2>Capítulo 2: A Continuação</h2>
  <p>Segundo capítulo contendo informações importantes e traduzíveis.</p>
  <img recindex="1" />
  Texto final avulso no capítulo dois.
</body>
</html>""",
            Charsets.UTF_8,
        )

        // Dummy 1x1 PNG resource
        val dummyPng = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(), 0x89.toByte(),
            0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54,
            0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00, 0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(),
            0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
            0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
        )
        val coverFile = File(resourcesDir, "cover.png")
        coverFile.writeBytes(dummyPng)

        // CSS resource
        val styleFile = File(resourcesDir, "style.css")
        styleFile.writeText("body { margin: 1em; font-family: serif; } h1 { color: #1a237e; }")

        val outputEpub = File(tempFolder.root, "book.epub")

        // Package
        MobiEpubPackager.packageExtractedDir(
            extractedDir = extractedDir,
            outputEpub = outputEpub,
            title = "Livro de Teste MOBI",
            author = "Autor de Teste",
            language = "pt-BR",
        )

        assertTrue("outputEpub deve existir", outputEpub.exists())
        assertTrue("outputEpub deve conter dados", outputEpub.length() > 0)

        // Validate ZIP: mimetype must be first and STORED
        ZipInputStream(FileInputStream(outputEpub)).use { zip ->
            val first = zip.nextEntry
            assertNotNull("Primeira entrada do zip não pode ser nula", first)
            assertEquals("mimetype", first!!.name)
            assertEquals(ZipEntry.STORED, first.method)
        }

        // Read with Epub.kt
        val epub = Epub.read(outputEpub.readBytes())
        assertEquals("Livro de Teste MOBI", epub.title)
        assertEquals("Autor de Teste", epub.author)
        assertEquals("pt-BR", epub.language)
        assertEquals(2, epub.spine.size)

        // Verify verification metrics
        val v = epub.verify()
        assertTrue("Deve possuir blocos: ${v.blocks}", v.blocks > 0)
        assertTrue("Cobertura deve ser >= 0.98, atual: ${v.coverage}", v.coverage >= Verification.MIN_COVERAGE)
        assertTrue("Deve possuir entradas de TOC: ${v.tocEntries}", v.tocEntries > 0)
        assertEquals("Não deve ter links quebrados no TOC", 0, v.tocBroken)
        assertTrue("Não deve ter advertências: ${v.warnings}", v.warnings.isEmpty())

        // Verify resources preserved
        assertTrue("cover.png deve estar preservado no EPUB", "OEBPS/resources/cover.png" in epub.entries)
        assertTrue("style.css deve estar preservado no EPUB", "OEBPS/resources/style.css" in epub.entries)

        // Verify rewritten chapter content
        val ch1Bytes = epub.entries["OEBPS/chapters/part_0000.xhtml"]
        assertNotNull("Capítulo 1 deve existir", ch1Bytes)
        val ch1Text = String(ch1Bytes!!, Charsets.UTF_8)
        assertTrue("Referência de imagem deve apontar para ../resources/cover.png", ch1Text.contains("../resources/cover.png"))
        assertTrue("Acentuação deve ser mantida", ch1Text.contains("coração") && ch1Text.contains("bênção"))

        val ch2Bytes = epub.entries["OEBPS/chapters/part_0001.xhtml"]
        assertNotNull("Capítulo 2 deve existir", ch2Bytes)
        val ch2Text = String(ch2Bytes!!, Charsets.UTF_8)
        assertTrue("recindex deve ser resolvido para ../resources/cover.png", ch2Text.contains("../resources/cover.png"))
    }

    @Test
    fun packageExtractedDirWithExistingNcxPreservesNavPoints() {
        val extractedDir = tempFolder.newFolder("extracted_with_ncx")
        val markupDir = File(extractedDir, "markup").apply { mkdirs() }
        val resourcesDir = File(extractedDir, "resources").apply { mkdirs() }

        val part0 = File(markupDir, "part_0000.html")
        part0.writeText("<html><body><h1>Prólogo</h1><p>Texto do prólogo.</p></body></html>")

        val part1 = File(markupDir, "part_0001.html")
        part1.writeText("<html><body><h1>Capítulo Principal</h1><p>Texto do capítulo.</p></body></html>")

        val ncx = File(resourcesDir, "toc.ncx")
        ncx.writeText(
            """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <navMap>
    <navPoint id="p1" playOrder="1">
      <navLabel><text>Introdução ao Livro</text></navLabel>
      <content src="part_0000.html#intro"/>
    </navPoint>
    <navPoint id="p2" playOrder="2">
      <navLabel><text>Capítulo Central</text></navLabel>
      <content src="part_0001.html"/>
    </navPoint>
  </navMap>
</ncx>""",
        )

        val outputEpub = File(tempFolder.root, "ncx_mapped.epub")
        MobiEpubPackager.packageExtractedDir(
            extractedDir = extractedDir,
            outputEpub = outputEpub,
            title = "Livro com NCX",
            author = "Escritor",
            language = "pt",
        )

        val epub = Epub.read(outputEpub.readBytes())
        val v = epub.verify()
        assertEquals(2, v.tocEntries)
        assertEquals(0, v.tocBroken)
        assertEquals("Introdução ao Livro", epub.toc[0].title)
        assertEquals("Capítulo Central", epub.toc[1].title)
    }

    @Test
    fun packageExtractedDirFallsBackToFlatDirectoryIfNoMarkupFolder() {
        val flatDir = tempFolder.newFolder("flat_dir")
        val htmlFile = File(flatDir, "single_part.xhtml")
        htmlFile.writeText("<html><body><h1>Apenas Um Capítulo</h1><p>Conteúdo direto na raiz.</p></body></html>")

        val outputEpub = File(tempFolder.root, "flat.epub")
        MobiEpubPackager.packageExtractedDir(
            extractedDir = flatDir,
            outputEpub = outputEpub,
            title = "Flat Book",
            author = "Author",
            language = "en",
        )

        val epub = Epub.read(outputEpub.readBytes())
        val v = epub.verify()
        assertEquals(1, v.spineDocs)
        assertEquals(1, v.tocEntries)
        assertEquals(0, v.tocBroken)
        assertTrue(v.coverage >= Verification.MIN_COVERAGE)
    }

    @Test
    fun packageExtractedDirMapsResAndResourceAliasesDeduplicatesCssAndPreservesSingleResourceCopy() {
        val extractedDir = tempFolder.newFolder("extracted_canonical")
        val markupDir = File(extractedDir, "markup").apply { mkdirs() }
        val resourcesDir = File(extractedDir, "resources").apply { mkdirs() }

        val img1Bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01, 0x02)
        val img2Bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x03, 0x04)
        val cssBytes = "body { color: #111; }".toByteArray(Charsets.UTF_8)

        // Canonical files + legacy duplicate aliases to verify defensive deduplication as well
        File(resourcesDir, "res_00001.jpg").writeBytes(img1Bytes)
        File(resourcesDir, "resource00001.jpg").writeBytes(img1Bytes)
        File(resourcesDir, "res_00002.png").writeBytes(img2Bytes)
        File(resourcesDir, "res_00003.css").writeBytes(cssBytes)
        File(resourcesDir, "resource00003.css").writeBytes(cssBytes)

        File(markupDir, "part_0000.html").writeText(
            """<!DOCTYPE html>
<html>
<head>
  <title>Canonical Test</title>
  <link rel="stylesheet" type="text/css" href="resource00003.css"/>
</head>
<body>
  <h1>Capítulo 1</h1>
  <p>Texto principal com ilustrações.</p>
  <img src="resource00001.jpg" alt="Alias Image"/>
  <img src="res_00002.png" alt="Canonical Image"/>
  <img recindex="2" alt="Recindex Image"/>
  <svg><image xlink:href="resource00001.jpg"/></svg>
</body>
</html>""",
            Charsets.UTF_8,
        )

        val outputEpub = File(tempFolder.root, "canonical.epub")
        MobiEpubPackager.packageExtractedDir(
            extractedDir = extractedDir,
            outputEpub = outputEpub,
            title = "Canonical MOBI",
            author = "Author",
            language = "pt-BR",
        )

        Epub.open(outputEpub).use { epub ->
            val resourceEntries = epub.entryNames.filter { it.startsWith("OEBPS/resources/") }.sorted()
            assertEquals(
                listOf(
                    "OEBPS/resources/res_00001.jpg",
                    "OEBPS/resources/res_00002.png",
                    "OEBPS/resources/res_00003.css",
                ),
                resourceEntries,
            )

            val opf = String(epub.readEntry("OEBPS/content.opf")!!, Charsets.UTF_8)
            assertTrue(opf.contains("resources/res_00001.jpg"))
            assertTrue(opf.contains("resources/res_00002.png"))
            assertTrue(opf.contains("resources/res_00003.css"))
            assertFalse("Alias duplicado não deve entrar no manifesto OPF", opf.contains("resource00001"))
            assertFalse("CSS duplicado não deve entrar no manifesto OPF", opf.contains("resource00003"))

            val chXml = String(epub.readEntry("OEBPS/chapters/part_0000.xhtml")!!, Charsets.UTF_8)
            val cssLinkCount = Regex("<link[^>]*res_00003\\.css[^>]*>").findAll(chXml).count()
            assertEquals("Cada CSS único deve ser linkado exatamente uma vez", 1, cssLinkCount)
            assertFalse("Referência alias de CSS não deve permanecer", chXml.contains("resource00003.css"))
            assertFalse("Referência alias de imagem não deve permanecer", chXml.contains("resource00001.jpg"))
            assertTrue(chXml.contains("src=\"../resources/res_00001.jpg\""))
            assertTrue(chXml.contains("src=\"../resources/res_00002.png\""))
            assertTrue(Regex("<img[^>]*res_00001\\.jpg[^>]*Recindex Image|<img[^>]*Recindex Image[^>]*res_00001\\.jpg").containsMatchIn(chXml))
            assertTrue(chXml.contains("xlink:href=\"../resources/res_00001.jpg\""))

            assertTrue(epub.readEntry("OEBPS/resources/res_00001.jpg")!!.contentEquals(img1Bytes))
            assertTrue(epub.readEntry("OEBPS/resources/res_00002.png")!!.contentEquals(img2Bytes))
        }
    }

    @Test
    fun recindexIsOneBasedAndResourceReferencesInCssAndLinksFollowTheCanonicalName() {
        val extractedDir = tempFolder.newFolder("extracted_libmobi_refs")
        val markupDir = File(extractedDir, "markup").apply { mkdirs() }
        val resourcesDir = File(extractedDir, "resources").apply { mkdirs() }
        File(resourcesDir, "res_00000.jpg").writeBytes(byteArrayOf(1))
        File(resourcesDir, "res_00001.jpg").writeBytes(byteArrayOf(2))
        File(resourcesDir, "res_00002.otf").writeBytes(byteArrayOf(3))
        File(resourcesDir, "flow_00001.css").writeText(
            "@font-face { src: url(\"resource00002.otf\"); } p { content: 'á'; background: url(resource00001.jpg); }",
        )
        File(markupDir, "part_0000.html").writeText(
            """<html><body><h1>Refs</h1><p><a href="resource00001.jpg">ver</a></p><img recindex="1" alt="primeira"/></body></html>""",
        )

        val outputEpub = File(tempFolder.root, "refs.epub")
        MobiEpubPackager.packageExtractedDir(extractedDir, outputEpub, "Refs", "Author", "pt")

        Epub.open(outputEpub).use { epub ->
            val chapter = String(epub.readEntry("OEBPS/chapters/part_0000.xhtml")!!, Charsets.UTF_8)
            assertTrue(chapter, chapter.contains("href=\"../resources/res_00001.jpg\""))
            assertTrue(chapter, chapter.contains("src=\"../resources/res_00000.jpg\""))
            val css = String(epub.readEntry("OEBPS/resources/flow_00001.css")!!, Charsets.UTF_8)
            assertTrue(css, css.contains("url(\"res_00002.otf\")") && css.contains("url(res_00001.jpg)"))
            assertTrue(css, css.contains("content: 'á'"))
        }
    }

    @Test
    fun packageExtractedDirResolvesPositionalRecindexAccuratelyWithoutDoubling() {
        val extractedDir = tempFolder.newFolder("extracted_recindex")
        val markupDir = File(extractedDir, "markup").apply { mkdirs() }
        val resourcesDir = File(extractedDir, "resources").apply { mkdirs() }

        File(resourcesDir, "img_a.jpg").writeBytes(byteArrayOf(1, 2, 3))
        File(resourcesDir, "img_b.jpg").writeBytes(byteArrayOf(4, 5, 6))
        File(resourcesDir, "img_c.jpg").writeBytes(byteArrayOf(7, 8, 9))

        File(markupDir, "part_0000.html").writeText(
            """<html><body>
        <h1>Galeria</h1>
        <p>Primeira imagem.</p>
        <img recindex="1" alt="A"/>
        <img recindex="2" alt="B"/>
        <img recindex="3" alt="C"/>
      </body></html>""",
            Charsets.UTF_8,
        )

        val outputEpub = File(tempFolder.root, "recindex.epub")
        MobiEpubPackager.packageExtractedDir(
            extractedDir = extractedDir,
            outputEpub = outputEpub,
            title = "Recindex Test",
            author = "Author",
            language = "en",
        )

        Epub.open(outputEpub).use { epub ->
            val chXml = String(epub.readEntry("OEBPS/chapters/part_0000.xhtml")!!, Charsets.UTF_8)
            assertTrue(chXml.contains("alt=\"A\"") && chXml.contains("../resources/img_a.jpg"))
            assertTrue(chXml.contains("alt=\"B\"") && chXml.contains("../resources/img_b.jpg"))
            assertTrue(chXml.contains("alt=\"C\"") && chXml.contains("../resources/img_c.jpg"))
        }
    }

    @Test
    fun packageExtractedDirMapsFlowAndPartAliasesAndMultiAnchorNcx() {
        val extractedDir = tempFolder.newFolder("extracted_flow_part")
        val markupDir = File(extractedDir, "markup").apply { mkdirs() }
        val resourcesDir = File(extractedDir, "resources").apply { mkdirs() }

        val img0Bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00)
        val img1Bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01)
        File(resourcesDir, "res_00000.jpg").writeBytes(img0Bytes)
        File(resourcesDir, "res_00001.jpg").writeBytes(img1Bytes)
        File(resourcesDir, "flow_00001.css").writeText(
            """@import "flow00002.css"; body { background: url(flow00003.svg); color: #222; }""",
            Charsets.UTF_8,
        )
        // Duplicate un-underscored flow alias to verify deduplication prefers flow_00001.css
        File(resourcesDir, "flow00001.css").writeText("body { color: #999; }", Charsets.UTF_8)
        File(resourcesDir, "flow_00002.css").writeText("p { line-height: 1.5; }", Charsets.UTF_8)
        File(resourcesDir, "flow_00003.svg").writeText(
            """<svg xmlns="http://www.w3.org/2000/svg" width="1" height="1"></svg>""",
            Charsets.UTF_8,
        )

        File(resourcesDir, "toc.ncx").writeText(
            """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <navMap>
    <navPoint id="np1" playOrder="1">
      <navLabel><text>Intro</text></navLabel>
      <content src="part00000.html#intro"/>
    </navPoint>
    <navPoint id="np2" playOrder="2">
      <navLabel><text>Subsection</text></navLabel>
      <content src="part00000.html#subsec"/>
    </navPoint>
    <navPoint id="np3" playOrder="3">
      <navLabel><text>Second Chapter</text></navLabel>
      <content src="part00001.html#sec2"/>
    </navPoint>
  </navMap>
</ncx>""",
            Charsets.UTF_8,
        )

        File(markupDir, "part_0000.html").writeText(
            """<!DOCTYPE html>
<html>
<head>
  <title>Chapter 1</title>
  <link rel="stylesheet" type="text/css" href="flow00001.css"/>
</head>
<body>
  <h1 id="intro">Chapter 1</h1>
  <p id="subsec">Jump to <a href="part00001.html#sec2">section 2</a> or <a href="#intro">top</a>.</p>
  <p><a href="https://example.com/part00001.html">external</a> and <a href="mailto:test@example.com">mail</a> and <a href="resource00001.jpg">image</a>.</p>
  <map name="m"><area href="part00001.html#sec2" alt="sec2"/></map>
  <img recindex="2" alt="SecondRes"/>
</body>
</html>""",
            Charsets.UTF_8,
        )

        File(markupDir, "part_0001.html").writeText(
            """<!DOCTYPE html>
<html>
<head>
  <title>Chapter 2</title>
  <link rel="stylesheet" type="text/css" href="flow00001.css"/>
</head>
<body>
  <h2 id="sec2">Chapter 2</h2>
  <p><a href="part00000.html">Back to start</a></p>
</body>
</html>""",
            Charsets.UTF_8,
        )

        val outputEpub = File(tempFolder.root, "flow_part.epub")
        MobiEpubPackager.packageExtractedDir(extractedDir, outputEpub, "Flow & Part", "Author", "en")

        val epubModel = Epub.read(outputEpub.readBytes())
        val verification = epubModel.verify()
        assertEquals(3, verification.tocEntries)
        assertEquals(0, verification.tocBroken)
        assertEquals(
            listOf(
                "OEBPS/chapters/part_0000.xhtml" to "intro",
                "OEBPS/chapters/part_0000.xhtml" to "subsec",
                "OEBPS/chapters/part_0001.xhtml" to "sec2",
            ),
            epubModel.toc.map { it.path to it.fragment },
        )

        Epub.open(outputEpub).use { epub ->
            val resourceEntries = epub.entryNames.filter { it.startsWith("OEBPS/resources/") }.sorted()
            assertEquals(
                listOf(
                    "OEBPS/resources/flow_00001.css",
                    "OEBPS/resources/flow_00002.css",
                    "OEBPS/resources/flow_00003.svg",
                    "OEBPS/resources/res_00000.jpg",
                    "OEBPS/resources/res_00001.jpg",
                ),
                resourceEntries,
            )

            val flow1Css = String(epub.readEntry("OEBPS/resources/flow_00001.css")!!, Charsets.UTF_8)
            assertTrue(flow1Css, flow1Css.contains("""@import "flow_00002.css";"""))
            assertTrue(flow1Css, flow1Css.contains("url(flow_00003.svg)"))
            assertFalse(flow1Css, flow1Css.contains("flow00002.css"))
            assertFalse(flow1Css, flow1Css.contains("flow00003.svg"))

            val ch0 = String(epub.readEntry("OEBPS/chapters/part_0000.xhtml")!!, Charsets.UTF_8)
            val flow1LinkCount = Regex("<link[^>]*flow_00001\\.css[^>]*>").findAll(ch0).count()
            assertEquals("flow_00001.css should be linked once", 1, flow1LinkCount)
            assertFalse("Dangling flow00001.css link must not remain", ch0.contains("flow00001.css"))
            assertTrue(ch0, ch0.contains("""href="part_0001.xhtml#sec2""""))
            assertTrue(ch0, ch0.contains("""<area href="part_0001.xhtml#sec2""""))
            assertTrue(ch0, ch0.contains("""href="#intro""""))
            assertTrue(ch0, ch0.contains("""href="https://example.com/part00001.html""""))
            assertTrue(ch0, ch0.contains("""href="mailto:test@example.com""""))
            assertTrue(ch0, ch0.contains("""href="../resources/res_00001.jpg""""))
            assertTrue("recindex=2 must resolve to res_00001.jpg, not flow_00001.css", ch0.contains("""src="../resources/res_00001.jpg""""))

            val ch1 = String(epub.readEntry("OEBPS/chapters/part_0001.xhtml")!!, Charsets.UTF_8)
            assertTrue(ch1, ch1.contains("""href="part_0000.xhtml""""))

            val ncx = String(epub.readEntry("OEBPS/toc.ncx")!!, Charsets.UTF_8)
            assertTrue(ncx, ncx.contains("""playOrder="1"""") && ncx.contains("""src="chapters/part_0000.xhtml#intro""""))
            assertTrue(ncx, ncx.contains("""playOrder="2"""") && ncx.contains("""src="chapters/part_0000.xhtml#subsec""""))
            assertTrue(ncx, ncx.contains("""playOrder="3"""") && ncx.contains("""src="chapters/part_0001.xhtml#sec2""""))
        }
    }

    @Test
    fun packageExtractedDirMapsNonSequentialPartNumbersByParsedId() {
        val extractedDir = tempFolder.newFolder("extracted_sparse_parts")
        val markupDir = File(extractedDir, "markup").apply { mkdirs() }
        val resourcesDir = File(extractedDir, "resources").apply { mkdirs() }

        File(markupDir, "part_0000.html").writeText(
            """<html><body><h1>Start</h1><p><a href="part00002.html#end">Go to end</a></p></body></html>""",
            Charsets.UTF_8,
        )
        File(markupDir, "part_0002.html").writeText(
            """<html><body><h1 id="end">End</h1><p>Final chapter.</p></body></html>""",
            Charsets.UTF_8,
        )
        File(resourcesDir, "toc.ncx").writeText(
            """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <navMap>
    <navPoint id="np1" playOrder="1">
      <navLabel><text>Start</text></navLabel>
      <content src="part00000.html"/>
    </navPoint>
    <navPoint id="np2" playOrder="2">
      <navLabel><text>Missing</text></navLabel>
      <content src="part00001.html"/>
    </navPoint>
    <navPoint id="np3" playOrder="3">
      <navLabel><text>End</text></navLabel>
      <content src="part00002.html#end"/>
    </navPoint>
  </navMap>
</ncx>""",
            Charsets.UTF_8,
        )

        val outputEpub = File(tempFolder.root, "sparse.epub")
        MobiEpubPackager.packageExtractedDir(extractedDir, outputEpub, "Sparse", "Author", "en")

        Epub.open(outputEpub).use { epub ->
            val ch0 = String(epub.readEntry("OEBPS/chapters/part_0000.xhtml")!!, Charsets.UTF_8)
            assertTrue(ch0, ch0.contains("""href="part_0001.xhtml#end""""))

            val ncx = String(epub.readEntry("OEBPS/toc.ncx")!!, Charsets.UTF_8)
            assertFalse("Unmatched part00001.html must not fall back positionally", ncx.contains("Missing"))
            assertTrue(ncx, ncx.contains("""playOrder="1"""") && ncx.contains("""src="chapters/part_0000.xhtml""""))
            assertTrue(ncx, ncx.contains("""playOrder="2"""") && ncx.contains("""src="chapters/part_0001.xhtml#end""""))
        }
    }

    @Test
    fun packageExtractedDirStoresPrecompressedMediaAndDeflatesMarkupAndCss() {
        val extractedDir = tempFolder.newFolder("extracted_media_compression")
        val markupDir = File(extractedDir, "markup").apply { mkdirs() }
        val resourcesDir = File(extractedDir, "resources").apply { mkdirs() }

        File(markupDir, "part_0000.html").writeText(
            """<html><head><link rel="stylesheet" href="style.css"/></head><body><h1>Chapter 1</h1><p>Illustrated text.</p><img src="cover.jpg"/><img src="figure.png"/></body></html>""",
            Charsets.UTF_8,
        )
        val jpgBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01, 0x02, 0x03, 0xFF.toByte(), 0xD9.toByte())
        val pngBytes = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        )
        val cssBytes = "body { margin: 1em; } p { line-height: 1.5; }".toByteArray(Charsets.UTF_8)

        File(resourcesDir, "cover.jpg").writeBytes(jpgBytes)
        File(resourcesDir, "figure.png").writeBytes(pngBytes)
        File(resourcesDir, "style.css").writeBytes(cssBytes)

        val outputEpub = File(tempFolder.root, "media_compression.epub")
        MobiEpubPackager.packageExtractedDir(extractedDir, outputEpub, "Media Book", "Author", "en")

        ZipInputStream(FileInputStream(outputEpub)).use { zis ->
            val first = zis.nextEntry
            assertNotNull("First ZIP entry must not be null", first)
            assertEquals("mimetype", first!!.name)
            assertEquals(ZipEntry.STORED, first.method)
        }

        ZipFile(outputEpub).use { zip ->
            val jpgEntry = zip.getEntry("OEBPS/resources/cover.jpg")
            assertNotNull("cover.jpg must exist", jpgEntry)
            assertEquals(ZipEntry.STORED, jpgEntry!!.method)
            assertEquals(jpgBytes.size.toLong(), jpgEntry.size)
            assertEquals(CRC32().apply { update(jpgBytes) }.value, jpgEntry.crc)
            assertArrayEquals(jpgBytes, zip.getInputStream(jpgEntry).use { it.readBytes() })

            val pngEntry = zip.getEntry("OEBPS/resources/figure.png")
            assertNotNull("figure.png must exist", pngEntry)
            assertEquals(ZipEntry.STORED, pngEntry!!.method)
            assertEquals(pngBytes.size.toLong(), pngEntry.size)
            assertEquals(CRC32().apply { update(pngBytes) }.value, pngEntry.crc)
            assertArrayEquals(pngBytes, zip.getInputStream(pngEntry).use { it.readBytes() })

            val xhtmlEntry = zip.getEntry("OEBPS/chapters/part_0000.xhtml")
            assertNotNull("part_0000.xhtml must exist", xhtmlEntry)
            assertEquals(ZipEntry.DEFLATED, xhtmlEntry!!.method)

            val cssEntry = zip.getEntry("OEBPS/resources/style.css")
            assertNotNull("style.css must exist", cssEntry)
            assertEquals(ZipEntry.DEFLATED, cssEntry!!.method)
            assertArrayEquals(cssBytes, zip.getInputStream(cssEntry).use { it.readBytes() })
        }
    }
}

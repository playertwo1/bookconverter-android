package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.epub.BilingualPlacement
import io.github.playertwo1.bookconverter.core.epub.BilingualStyleConfig
import io.github.playertwo1.bookconverter.core.epub.BilingualStyleCss
import io.github.playertwo1.bookconverter.core.epub.BilingualStylePreset
import io.github.playertwo1.bookconverter.core.epub.ChunkTranslationInput
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubException
import io.github.playertwo1.bookconverter.core.epub.EpubExportMode
import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.core.translate.chunk
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class EpubExporterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun fileSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            var n: Int
            while (input.read(buf).also { n = it } > 0) {
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun createSyntheticEpub(
        file: File,
        dummyImageBytes: ByteArray,
        cssContent: String,
    ) {
        val opf = """
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                <metadata>
                    <dc:title xmlns:dc="http://purl.org/dc/elements/1.1/">Synthetic Test Book</dc:title>
                    <dc:language xmlns:dc="http://purl.org/dc/elements/1.1/">en</dc:language>
                </metadata>
                <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="css" href="styles/style.css" media-type="text/css"/>
                    <item id="img" href="images/cover.png" media-type="image/png"/>
                    <item id="c1" href="text/c1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2" href="text/c2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c3" href="text/c3.xhtml" media-type="application/xhtml+xml"/>
                </manifest>
                <spine toc="ncx">
                    <itemref idref="c1"/>
                    <itemref idref="c2"/>
                    <itemref idref="c3"/>
                </spine>
            </package>
        """.trimIndent()

        val ncx = """
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/">
                <navMap>
                    <navPoint id="p1"><navLabel><text>Capítulo 1</text></navLabel><content src="text/c1.xhtml"/></navPoint>
                    <navPoint id="p2"><navLabel><text>Capítulo 2</text></navLabel><content src="text/c2.xhtml"/></navPoint>
                    <navPoint id="p3"><navLabel><text>Capítulo 3</text></navLabel><content src="text/c3.xhtml"/></navPoint>
                </navMap>
            </ncx>
        """.trimIndent()

        val c1 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><link rel="stylesheet" href="../styles/style.css"/></head><body><h1>Chapter One</h1><p>It was a dark and stormy night.</p><p>The wind was howling fiercely.</p></body></html>"""
        val c2 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><link rel="stylesheet" href="../styles/style.css"/></head><body><h1>Chapter Two</h1><p>Morning came with bright sunshine.</p></body></html>"""
        val c3 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><link rel="stylesheet" href="../styles/style.css"/></head><body><h1>Chapter Three</h1><p><img src="../images/cover.png" alt="Cover"/>End of sample.</p></body></html>"""

        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            fun put(name: String, bytes: ByteArray, stored: Boolean = false) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                z.putNextEntry(entry)
                z.write(bytes)
                z.closeEntry()
            }

            put("mimetype", "application/epub+zip".toByteArray(), stored = true)
            put("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray())
            put("OEBPS/content.opf", opf.toByteArray())
            put("OEBPS/toc.ncx", ncx.toByteArray())
            put("OEBPS/styles/style.css", cssContent.toByteArray())
            put("OEBPS/images/cover.png", dummyImageBytes)
            put("OEBPS/text/c1.xhtml", c1.toByteArray())
            put("OEBPS/text/c2.xhtml", c2.toByteArray())
            put("OEBPS/text/c3.xhtml", c3.toByteArray())
        }
        file.writeBytes(bos.toByteArray())
    }

    private fun repackEpub(source: File, target: File, transform: (LinkedHashMap<String, ByteArray>) -> Unit) {
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(source.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory) entries[entry.name] = zip.readBytes()
            }
        }
        transform(entries)
        ZipOutputStream(target.outputStream()).use { zip ->
            entries.forEach { (name, bytes) ->
                val entry = ZipEntry(name)
                if (name == "mimetype") {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    @Test
    fun roundTripEncodeAndDecodeBlocks() {
        val originalList = listOf(
            "Primeiro parágrafo de teste com <i>itálico</i>.",
            "Segundo parágrafo com <b>negrito</b>.",
            "Terceiro parágrafo com diálogo: — Olá mundo!",
        )

        val encoded = EpubExporter.encodeEditedBlocks(originalList)
        assertTrue(encoded.contains("⟦1⟧"))
        assertTrue(encoded.contains("⟦2⟧"))
        assertTrue(encoded.contains("⟦3⟧"))

        val decoded = EpubExporter.decodeChunkBlocks(encoded, 3)
        assertNotNull(decoded)
        assertEquals(originalList, decoded)

        // Single block without marker (hand-edited)
        val singleHandEdited = "Parágrafo único editado diretamente sem marcadores."
        val decodedSingle = EpubExporter.decodeChunkBlocks(singleHandEdited, 1)
        assertEquals(listOf(singleHandEdited), decodedSingle)

        // Single block with marker
        val singleWithMarker = "⟦1⟧\nParágrafo único com marcador."
        val decodedSingleMarker = EpubExporter.decodeChunkBlocks(singleWithMarker, 1)
        assertEquals(listOf("Parágrafo único com marcador."), decodedSingleMarker)

        // Empty / null handling
        assertNull(EpubExporter.decodeChunkBlocks(null, 1))
        assertNull(EpubExporter.decodeChunkBlocks("", 1))
        assertNull(EpubExporter.decodeChunkBlocks("    ", 1))
        assertNull(EpubExporter.decodeChunkBlocks("qualquer coisa", 0))
        assertEquals("", EpubExporter.encodeEditedBlocks(emptyList()))
    }

    @Test
    fun buildBlockMapFromChunksConvertsAccurately() {
        val originalFile = tmp.newFile("map_test.epub")
        val dummyImg = byteArrayOf(1, 2, 3)
        val css = "p { color: red; }"
        createSyntheticEpub(originalFile, dummyImg, css)
        val originalBook = Epub.read(originalFile.readBytes())

        val chunks = listOf(
            ChunkTranslationInput(
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 2,
                blockCount = 3,
                translatedText = "⟦1⟧\nCapítulo Um\n\n⟦2⟧\nEra uma noite escura.\n\n⟦3⟧\nO vento uivava.",
            ),
            ChunkTranslationInput(
                spineIndex = 1,
                startBlockIndex = 0,
                endBlockIndex = 0,
                blockCount = 1,
                translatedText = "Capítulo Dois editado",
            ),
            ChunkTranslationInput(
                spineIndex = 1,
                startBlockIndex = 1,
                endBlockIndex = 1,
                blockCount = 1,
                translatedText = null, // Pending chunk
            ),
        )

        val blockMap = EpubExporter.buildBlockMapFromChunks(originalBook, chunks)
        assertEquals(4, blockMap.size)
        assertEquals("Capítulo Um", blockMap["0:0"])
        assertEquals("Era uma noite escura.", blockMap["0:1"])
        assertEquals("O vento uivava.", blockMap["0:2"])
        assertEquals("Capítulo Dois editado", blockMap["1:0"])
        assertNull(blockMap["1:1"]) // untranslated
    }

    @Test
    fun buildBlockMapFromChunksSkipsBlankDecodedBlocks() {
        val originalFile = tmp.newFile("map_partial_test.epub")
        val outputFile = tmp.newFile("map_partial_out.epub")
        createSyntheticEpub(originalFile, byteArrayOf(1, 2, 3), "p { color: red; }")
        val originalBook = Epub.read(originalFile.readBytes())

        val partialChunk = ChunkTranslationInput(
            spineIndex = 0,
            startBlockIndex = 0,
            endBlockIndex = 2,
            blockCount = 3,
            translatedText = EpubExporter.encodeEditedBlocks(listOf("Capítulo Um", "", "   ")),
        )

        val blockMap = EpubExporter.buildBlockMapFromChunks(originalBook, listOf(partialChunk))
        assertEquals(1, blockMap.size)
        assertEquals("Capítulo Um", blockMap["0:0"])
        assertNull(blockMap["0:1"])
        assertNull(blockMap["0:2"])

        val report = EpubExporter.exportPtBrFromChunks(originalFile, outputFile, listOf(partialChunk))
        assertTrue("Exportação deve ser válida: issues=${report.issues}", report.valid)
        assertEquals(1, report.translatedBlocks)
        assertEquals(report.totalBlocks - 1, report.untranslatedBlocks)
    }

    @Test
    fun exportPtBrFullBookPreservesAssetsAndValidatesCleanly() {
        val originalFile = tmp.newFile("original.epub")
        val outputFile = tmp.newFile("exported_ptbr.epub")
        val dummyImageBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val cssContent = "body { margin: 0; } p { line-height: 1.5; }"

        createSyntheticEpub(originalFile, dummyImageBytes, cssContent)
        val sha256Before = fileSha256(originalFile)

        val translations = mapOf(
            "0:0" to "Capítulo Um",
            "0:1" to "Era uma noite escura e tempestuosa.",
            "0:2" to "O vento uivava ferozmente.",
            "1:0" to "Capítulo Dois",
            "1:1" to "A manhã chegou com um sol brilhante.",
            "2:0" to "Capítulo Três",
            "2:1" to "<img src=\"../images/cover.png\" alt=\"Cover\"/>Fim da amostra.",
        )

        val report = EpubExporter.exportPtBr(originalFile, outputFile, translations)

        // 1. Original file must be byte-for-byte untouched
        val sha256After = fileSha256(originalFile)
        assertEquals("originalFile não pode ser alterado durante a exportação", sha256Before, sha256After)

        // 2. Report validation checks
        assertTrue("Exportação deve ser válida: issues=${report.issues}", report.valid)
        assertEquals(3, report.spineCountOriginal)
        assertEquals(3, report.spineCountExported)
        assertEquals(7, report.totalBlocks)
        assertEquals(7, report.translatedBlocks)
        assertEquals(0, report.untranslatedBlocks)
        assertTrue(report.issues.isEmpty())

        // 3. Re-read exported EPUB and verify content & assets
        val exportedBook = Epub.read(outputFile.readBytes())
        assertEquals(3, exportedBook.spine.size)
        val exportedBlocks = exportedBook.blocks()
        assertEquals(7, exportedBlocks.size)

        val expectedTexts = listOf(
            "Capítulo Um",
            "Era uma noite escura e tempestuosa.",
            "O vento uivava ferozmente.",
            "Capítulo Dois",
            "A manhã chegou com um sol brilhante.",
            "Capítulo Três",
            "Fim da amostra.",
        )
        assertEquals(expectedTexts, exportedBlocks.map { it.text })

        // Image and CSS preservation
        assertArrayEquals(dummyImageBytes, exportedBook.entries["OEBPS/images/cover.png"])
        assertEquals(cssContent, String(exportedBook.entries.getValue("OEBPS/styles/style.css"), Charsets.UTF_8))

        // Check mimetype as first STORED entry
        ZipInputStream(ByteArrayInputStream(outputFile.readBytes())).use { zip ->
            val first = zip.nextEntry
            assertNotNull(first)
            assertEquals("mimetype", first!!.name)
            assertEquals(ZipEntry.STORED, first.method)
        }
    }

    @Test
    fun exportPtBrPartialTranslationKeepsOriginalAsFallback() {
        val originalFile = tmp.newFile("partial_orig.epub")
        val outputFile = tmp.newFile("partial_out.epub")
        val dummyImg = byteArrayOf(10, 20, 30)
        val css = "p { font-size: 14px; }"

        createSyntheticEpub(originalFile, dummyImg, css)
        val sha256Before = fileSha256(originalFile)

        // Translate only Chapter 1 (3 blocks)
        val translations = mapOf(
            "0:0" to "Capítulo Um Traduzido",
            "0:1" to "Noite escura e tempestuosa traduzida.",
            "0:2" to "Vento uivava traduzido.",
        )

        val report = EpubExporter.exportPtBr(originalFile, outputFile, translations)

        assertEquals("originalFile SHA-256 deve permanecer inalterado", sha256Before, fileSha256(originalFile))
        assertTrue("Tradução parcial ainda é estruturalmente válida", report.valid)
        assertEquals(3, report.spineCountOriginal)
        assertEquals(3, report.spineCountExported)
        assertEquals(7, report.totalBlocks)
        assertEquals(3, report.translatedBlocks)
        assertEquals(4, report.untranslatedBlocks)
        assertTrue(report.issues.isEmpty())

        val exportedBook = Epub.read(outputFile.readBytes())
        val texts = exportedBook.blocks().map { it.text }

        // Chapter 1 is translated
        assertEquals("Capítulo Um Traduzido", texts[0])
        assertEquals("Noite escura e tempestuosa traduzida.", texts[1])
        assertEquals("Vento uivava traduzido.", texts[2])

        // Chapters 2 and 3 kept original text
        assertEquals("Chapter Two", texts[3])
        assertEquals("Morning came with bright sunshine.", texts[4])
        assertEquals("Chapter Three", texts[5])
        assertEquals("End of sample.", texts[6])
    }

    @Test
    fun exportPtBrRefusesSameFile() {
        val file = tmp.newFile("same.epub")
        createSyntheticEpub(file, byteArrayOf(1), "body{}")

        try {
            EpubExporter.exportPtBr(file, file, emptyMap())
            org.junit.Assert.fail("Deveria recusar originalFile == outputFile")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("não podem ser o mesmo arquivo"))
        }
    }

    @Test
    fun structuralValidationDetectsDiscrepancies() {
        val f1 = tmp.newFile("v1.epub")
        val f2 = tmp.newFile("v2.epub")
        createSyntheticEpub(f1, byteArrayOf(1), "body{}")
        createSyntheticEpub(f2, byteArrayOf(1), "body{}")

        val b1 = Epub.read(f1.readBytes())
        val b2 = Epub.read(f2.readBytes())

        val cleanReport = EpubExporter.validate(b1, b2, translatedBlocks = 7, untranslatedBlocks = 0)
        assertTrue(cleanReport.valid)
        assertTrue(cleanReport.issues.isEmpty())

        // Simulated mutated book with an empty chapter (no blocks)
        val mutatedBytes = b2.rewrite { block ->
            if (block.spineIndex == 1) "" else null // empty chapter 1
        }
        val mutatedBook = Epub.read(mutatedBytes)

        val invalidReport = EpubExporter.validate(b1, mutatedBook)
        assertFalse(invalidReport.valid)
        assertTrue(invalidReport.issues.isNotEmpty())
        assertTrue(invalidReport.issues.any { it.contains("Capítulo 1") || it.contains("contagem") })
    }

    @Test
    fun epub3WithoutUsableNavigationGeneratesNavFromCompleteSpine() {
        val source = tmp.newFile("epub2.epub")
        val original = tmp.newFile("epub3-no-nav.epub")
        val output = tmp.newFile("epub3-export.epub")
        createSyntheticEpub(source, byteArrayOf(1), "body{}")
        repackEpub(source, original) { entries ->
            val opfPath = "OEBPS/content.opf"
            entries[opfPath] = String(entries.getValue(opfPath), Charsets.UTF_8)
                .replace("version=\"2.0\"", "version=\"3.0\"")
                .replace("<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>", "")
                .replace("<spine toc=\"ncx\">", "<spine>")
                .toByteArray()
            entries.remove("OEBPS/toc.ncx")
        }

        val originalBook = Epub.read(original.readBytes())
        assertEquals(3, originalBook.declaredSpine.size)
        assertEquals(listOf("Chapter One", "Chapter Two", "Chapter Three"), originalBook.toc.map { it.title })

        val report = EpubExporter.exportPtBr(original, output, emptyMap())
        assertTrue("Exportação deve corrigir o índice: ${report.issues}", report.valid)
        assertTrue(report.warnings.any { it.contains("gerado a partir da ordem") })
        val exported = Epub.read(output.readBytes())
        assertEquals(3, exported.spine.size)
        assertEquals(3, exported.toc.size)
        assertTrue(String(exported.entries.getValue("OEBPS/content.opf"), Charsets.UTF_8).contains("properties=\"nav\""))
        assertTrue("OEBPS/nav.xhtml" in exported.entries)
    }

    @Test
    fun missingDeclaredSpineFileIsRejectedInsteadOfSilentlyDropped() {
        val source = tmp.newFile("complete.epub")
        val invalid = tmp.newFile("missing-spine-file.epub")
        createSyntheticEpub(source, byteArrayOf(1), "body{}")
        repackEpub(source, invalid) { it.remove("OEBPS/text/c2.xhtml") }

        try {
            Epub.read(invalid.readBytes())
            org.junit.Assert.fail("A spine entry whose file is missing must be rejected")
        } catch (error: EpubException) {
            assertTrue(error.message.orEmpty().contains("Arquivo obrigatório da spine ausente"))
        }
    }

    @Test
    fun epub2WithNcxPreservesFormatHierarchyAndDoesNotMigrateToEpub3() {
        val source = tmp.newFile("epub2-src.epub")
        val original = tmp.newFile("epub2-hier.epub")
        val output = tmp.newFile("epub2-hier-out.epub")
        createSyntheticEpub(source, byteArrayOf(1), "body{}")
        val hierarchicalNcx = """
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/">
                <navMap>
                    <navPoint id="part1" playOrder="1">
                        <navLabel><text>Parte I</text></navLabel>
                        <content src="text/c1.xhtml"/>
                        <navPoint id="ch1" playOrder="2">
                            <navLabel><text>Capítulo 1</text></navLabel>
                            <content src="text/c1.xhtml"/>
                        </navPoint>
                        <navPoint id="ch2" playOrder="3">
                            <navLabel><text>Capítulo 2</text></navLabel>
                            <content src="text/c2.xhtml"/>
                        </navPoint>
                    </navPoint>
                    <navPoint id="ch3" playOrder="4">
                        <navLabel><text>Capítulo 3</text></navLabel>
                        <content src="text/c3.xhtml"/>
                    </navPoint>
                </navMap>
            </ncx>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        repackEpub(source, original) { it["OEBPS/toc.ncx"] = hierarchicalNcx }

        val report = EpubExporter.exportPtBr(original, output, mapOf("0:0" to "Capítulo Um"))
        assertTrue("EPUB 2 com NCX válido deve exportar sem falhas: ${report.issues}", report.valid)
        assertTrue("EPUB 2 válido não deve gerar avisos: ${report.warnings}", report.warnings.isEmpty())

        val exported = Epub.read(output.readBytes())
        assertEquals("2.0", exported.version)
        assertArrayEquals(hierarchicalNcx, exported.entries["OEBPS/toc.ncx"])
        assertFalse("EPUB 2 não deve migrar para nav.xhtml", "OEBPS/nav.xhtml" in exported.entries)
        assertEquals(2, exported.toc.size)
        assertEquals("Parte I", exported.toc[0].title)
        assertEquals(listOf("Capítulo 1", "Capítulo 2"), exported.toc[0].children.map { it.title })
    }

    @Test
    fun epub3WithEmptyNavFallsBackToUsableNcxPreservingHierarchy() {
        val source = tmp.newFile("epub3-ncx-src.epub")
        val original = tmp.newFile("epub3-empty-nav.epub")
        val output = tmp.newFile("epub3-empty-nav-out.epub")
        createSyntheticEpub(source, byteArrayOf(1), "body{}")
        repackEpub(source, original) { entries ->
            entries["OEBPS/content.opf"] = String(entries.getValue("OEBPS/content.opf"), Charsets.UTF_8)
                .replace("version=\"2.0\"", "version=\"3.0\"")
                .replace(
                    "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>",
                    "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/><item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>",
                )
                .toByteArray(Charsets.UTF_8)
            entries["OEBPS/nav.xhtml"] = """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol></ol></nav></body></html>"""
                .toByteArray(Charsets.UTF_8)
            entries["OEBPS/toc.ncx"] = """
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/">
                    <navMap>
                        <navPoint id="p1" playOrder="1">
                            <navLabel><text>Parte Única</text></navLabel>
                            <content src="text/c1.xhtml"/>
                            <navPoint id="p2" playOrder="2">
                                <navLabel><text>Seção 2</text></navLabel>
                                <content src="text/c2.xhtml"/>
                            </navPoint>
                        </navPoint>
                        <navPoint id="p3" playOrder="3">
                            <navLabel><text>Epílogo</text></navLabel>
                            <content src="text/c3.xhtml"/>
                        </navPoint>
                    </navMap>
                </ncx>
            """.trimIndent().toByteArray(Charsets.UTF_8)
        }

        val report = EpubExporter.exportPtBr(original, output, mapOf("0:0" to "Capítulo Um"))
        assertTrue("EPUB 3 com NAV vazio e NCX válido deve exportar: ${report.issues}", report.valid)
        assertTrue(report.warnings.any { it.contains("NAV gerado a partir do NCX") })

        val exported = Epub.read(output.readBytes())
        assertEquals(0, exported.verify().tocBroken)
        assertEquals(listOf("Parte Única", "Epílogo"), exported.toc.map { it.title })
        assertEquals(listOf("Seção 2"), exported.toc[0].children.map { it.title })
    }

    @Test
    fun threeChapterOrderWithImageOnlyAndNonLinearSpineItemPreserved() {
        val original = tmp.newFile("img-only-spine.epub")
        val output = tmp.newFile("img-only-spine-out.epub")
        val imgBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x01, 0x02)
        val opf = """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Image Chapter Book</dc:title>
                    <dc:language>en</dc:language>
                </metadata>
                <manifest>
                    <item id="img" href="images/plate.png" media-type="image/png"/>
                    <item id="c1" href="text/c1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2" href="text/c2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c3" href="text/c3.xhtml" media-type="application/xhtml+xml"/>
                    <item id="colophon" href="text/colophon.xhtml" media-type="application/xhtml+xml"/>
                </manifest>
                <spine>
                    <itemref idref="c1"/>
                    <itemref idref="c2"/>
                    <itemref idref="c3"/>
                    <itemref idref="colophon" linear="no"/>
                </spine>
            </package>
        """.trimIndent()
        val c1 = """<html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Opening</h1><p>First chapter text.</p></body></html>"""
        val c2 = """<html xmlns="http://www.w3.org/1999/xhtml"><body><div><img src="../images/plate.png" alt="Plate"/></div></body></html>"""
        val c3 = """<html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Finale</h1><p>Third chapter text.</p></body></html>"""
        val colophon = """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Colophon note.</p></body></html>"""

        ZipOutputStream(original.outputStream()).use { z ->
            fun put(name: String, bytes: ByteArray, stored: Boolean = false) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                z.putNextEntry(entry)
                z.write(bytes)
                z.closeEntry()
            }
            put("mimetype", "application/epub+zip".toByteArray(), stored = true)
            put("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray())
            put("OEBPS/content.opf", opf.toByteArray())
            put("OEBPS/images/plate.png", imgBytes)
            put("OEBPS/text/c1.xhtml", c1.toByteArray())
            put("OEBPS/text/c2.xhtml", c2.toByteArray())
            put("OEBPS/text/c3.xhtml", c3.toByteArray())
            put("OEBPS/text/colophon.xhtml", colophon.toByteArray())
        }

        val shaBefore = fileSha256(original)
        val report = EpubExporter.exportPtBr(original, output, mapOf("0:1" to "Texto do primeiro capítulo.", "2:1" to "Texto do terceiro capítulo."))
        assertEquals(shaBefore, fileSha256(original))
        assertTrue("Exportação com capítulo só de imagem deve ser válida: ${report.issues}", report.valid)

        val exported = Epub.read(output.readBytes())
        assertEquals(listOf("c1", "c2", "c3", "colophon"), exported.declaredSpine.map { it.idref })
        assertEquals(listOf(true, true, true, false), exported.declaredSpine.map { it.linear })
        assertEquals(listOf("Opening", "Capítulo 2", "Finale", "Capítulo 4"), exported.toc.map { it.title })
        assertArrayEquals(imgBytes, exported.entries["OEBPS/images/plate.png"])
    }

    @Test
    fun missingAnchorIsConservativelyRepairedAndReported() {
        val source = tmp.newFile("anchor-src.epub")
        val original = tmp.newFile("anchor-broken.epub")
        val output = tmp.newFile("anchor-repaired.epub")
        createSyntheticEpub(source, byteArrayOf(1), "body{}")
        repackEpub(source, original) { entries ->
            entries["OEBPS/content.opf"] = String(entries.getValue("OEBPS/content.opf"), Charsets.UTF_8)
                .replace("version=\"2.0\"", "version=\"3.0\"")
                .replace(
                    "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>",
                    "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>",
                )
                .replace("<spine toc=\"ncx\">", "<spine>")
                .toByteArray(Charsets.UTF_8)
            entries.remove("OEBPS/toc.ncx")
            entries["OEBPS/text/c2.xhtml"] = """<html xmlns="http://www.w3.org/1999/xhtml"><body><h1 id="real-anchor">Chapter Two</h1><p>Morning came.</p></body></html>"""
                .toByteArray(Charsets.UTF_8)
            entries["OEBPS/nav.xhtml"] = """
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                <body><nav epub:type="toc"><ol>
                    <li><a href="text/c1.xhtml#missing-anchor">Capítulo 1</a></li>
                    <li><a href="text/c2.xhtml#real-anchor">Capítulo 2</a></li>
                    <li><a href="text/c3.xhtml">Capítulo 3</a></li>
                </ol></nav></body></html>
            """.trimIndent().toByteArray(Charsets.UTF_8)
        }

        val report = EpubExporter.exportPtBr(original, output, emptyMap())
        assertTrue("Reparo conservador de âncora deve manter exportação válida: ${report.issues}", report.valid)
        assertTrue(report.warnings.any { it.contains("sem âncora") })

        val exported = Epub.read(output.readBytes())
        assertTrue("EPUB exportado não deve mais ter avisos de âncora quebrada: ${exported.tocWarnings}", exported.tocWarnings.isEmpty())
        assertNull(exported.toc[0].fragment)
        assertEquals("real-anchor", exported.toc[1].fragment)
    }

    @Test
    fun subfolderChaptersAndHomonymousAnchorsAreResolvedIndependently() {
        val original = tmp.newFile("subfolders.epub")
        val output = tmp.newFile("subfolders-out.epub")
        val opf = """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Subfolders</dc:title>
                    <dc:language>en</dc:language>
                </metadata>
                <manifest>
                    <item id="nav" href="nav/toc.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="p1c1" href="part1/ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="p2c1" href="part2/ch1.xhtml" media-type="application/xhtml+xml"/>
                </manifest>
                <spine>
                    <itemref idref="p1c1"/>
                    <itemref idref="p2c1"/>
                </spine>
            </package>
        """.trimIndent()
        val nav = """
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
            <body><nav epub:type="toc"><ol>
                <li><a href="../part1/ch1.xhtml#sec1">Parte 1</a></li>
                <li><a href="../part2/ch1.xhtml#sec1">Parte 2 (âncora ausente aqui)</a></li>
            </ol></nav></body></html>
        """.trimIndent()
        val p1 = """<html xmlns="http://www.w3.org/1999/xhtml"><body><h1 id="sec1">Part 1</h1><p>Alpha.</p></body></html>"""
        val p2 = """<html xmlns="http://www.w3.org/1999/xhtml"><body><h1 id="sec2">Part 2</h1><p>Beta.</p></body></html>"""

        ZipOutputStream(original.outputStream()).use { z ->
            fun put(name: String, bytes: ByteArray, stored: Boolean = false) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                z.putNextEntry(entry)
                z.write(bytes)
                z.closeEntry()
            }
            put("mimetype", "application/epub+zip".toByteArray(), stored = true)
            put("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray())
            put("OEBPS/content.opf", opf.toByteArray())
            put("OEBPS/nav/toc.xhtml", nav.toByteArray())
            put("OEBPS/part1/ch1.xhtml", p1.toByteArray())
            put("OEBPS/part2/ch1.xhtml", p2.toByteArray())
        }

        val report = EpubExporter.exportPtBr(original, output, emptyMap())
        assertTrue("Exportação em subpastas deve ser válida: ${report.issues}", report.valid)
        assertTrue(report.warnings.any { it.contains("1 link(s) do índice sem âncora") })

        val exported = Epub.read(output.readBytes())
        assertEquals("OEBPS/part1/ch1.xhtml", exported.toc[0].path)
        assertEquals("sec1", exported.toc[0].fragment)
        assertEquals("OEBPS/part2/ch1.xhtml", exported.toc[1].path)
        assertNull("Não deve confundir âncora #sec1 de part1/ch1.xhtml com part2/ch1.xhtml", exported.toc[1].fragment)
    }

    @Test
    fun legitimateDuplicateTargetsPreservedAndGeneratedTocIdsStayUnique() {
        // 1. Legitimate distinct TOC entries pointing to the same target are preserved
        val source = tmp.newFile("dup-src.epub")
        val dupTargetBook = tmp.newFile("dup-targets.epub")
        val dupTargetOut = tmp.newFile("dup-targets-out.epub")
        createSyntheticEpub(source, byteArrayOf(1), "body{}")
        repackEpub(source, dupTargetBook) { entries ->
            entries["OEBPS/content.opf"] = String(entries.getValue("OEBPS/content.opf"), Charsets.UTF_8)
                .replace("version=\"2.0\"", "version=\"3.0\"")
                .replace(
                    "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>",
                    "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>",
                )
                .replace("<spine toc=\"ncx\">", "<spine>")
                .toByteArray(Charsets.UTF_8)
            entries.remove("OEBPS/toc.ncx")
            entries["OEBPS/nav.xhtml"] = """
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                <body><nav epub:type="toc"><ol>
                    <li><a href="text/c1.xhtml">Prefácio</a>
                        <ol><li><a href="text/c1.xhtml">Nota do Autor</a></li></ol>
                    </li>
                    <li><a href="text/c2.xhtml">Capítulo 2</a></li>
                </ol></nav></body></html>
            """.trimIndent().toByteArray(Charsets.UTF_8)
        }
        val dupReport = EpubExporter.exportPtBr(dupTargetBook, dupTargetOut, emptyMap())
        assertTrue(dupReport.valid)
        val dupExported = Epub.read(dupTargetOut.readBytes())
        assertEquals("Prefácio", dupExported.toc[0].title)
        assertEquals("OEBPS/text/c1.xhtml", dupExported.toc[0].path)
        assertEquals(listOf("Nota do Autor"), dupExported.toc[0].children.map { it.title })
        assertEquals(listOf("OEBPS/text/c1.xhtml"), dupExported.toc[0].children.map { it.path })

        // 2. Generated TOC avoids colliding with existing manifest id="generated-toc" and href="nav.xhtml"
        val collidingBook = tmp.newFile("colliding-toc.epub")
        val collidingOut = tmp.newFile("colliding-toc-out.epub")
        repackEpub(source, collidingBook) { entries ->
            entries["OEBPS/content.opf"] = String(entries.getValue("OEBPS/content.opf"), Charsets.UTF_8)
                .replace("version=\"2.0\"", "version=\"3.0\"")
                .replace(
                    "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>",
                    "<item id=\"generated-toc\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\"/>",
                )
                .replace("<spine toc=\"ncx\">", "<spine>")
                .toByteArray(Charsets.UTF_8)
            entries.remove("OEBPS/toc.ncx")
            entries["OEBPS/nav.xhtml"] = """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Existing non-nav file</p></body></html>"""
                .toByteArray(Charsets.UTF_8)
        }
        val colReport = EpubExporter.exportPtBr(collidingBook, collidingOut, emptyMap())
        assertTrue("Geração de NAV sem colisão de ID deve ser válida: ${colReport.issues}", colReport.valid)
        val colExported = Epub.read(collidingOut.readBytes())
        assertTrue("OEBPS/generated-toc-2.xhtml" in colExported.entries)
        val opfText = String(colExported.entries.getValue("OEBPS/content.opf"), Charsets.UTF_8)
        assertTrue(opfText.contains("id=\"generated-toc-2\""))
        assertEquals(3, colExported.toc.size)
    }

    @Test
    fun invalidExportDoesNotPublishOutputFile() {
        val original = tmp.newFile("fail-orig.epub")
        val output = File(tmp.root, "must-not-exist.epub")
        createSyntheticEpub(original, byteArrayOf(1), "body{}")

        // Inject nested block elements to break chapter 1 block count invariant
        val report = EpubExporter.exportPtBr(original, output, mapOf("1:1" to "<p>Parte A</p><p>Parte B</p>"))
        assertFalse("Exportação com contagem de blocos divergente deve falhar", report.valid)
        assertTrue(report.issues.any { it.contains("Capítulo 1") })
        assertFalse("Arquivo de saída não pode ser publicado quando a validação falha", output.exists())
    }

    @Test
    fun exportRealBookEndToEndWithImagesAndCss() {
        val booksDir = File(System.getProperty("books.dir") ?: "core/src/test/resources/books")
        val lemo = File(booksDir, "lemo.epub")
        assertTrue("lemo.epub deve existir em ${booksDir.absolutePath}", lemo.exists())

        val originalSha256 = fileSha256(lemo)
        val originalBook = Epub.read(lemo.readBytes())
        val originalBlocks = originalBook.blocks()
        assertTrue(originalBlocks.isNotEmpty())

        val translations = originalBlocks.associate { it.id to "[PT-BR] " + it.html }
        val outputFile = tmp.newFile("lemo_ptbr.epub")

        val report = EpubExporter.exportPtBr(lemo, outputFile, translations)

        // 1. Original file untouched
        assertEquals(originalSha256, fileSha256(lemo))

        // 2. Report is valid and fully translated
        assertTrue("Report deve ser válido: issues=${report.issues}", report.valid)
        assertEquals(originalBook.spine.size, report.spineCountExported)
        assertEquals(originalBlocks.size, report.totalBlocks)
        assertEquals(originalBlocks.size, report.translatedBlocks)
        assertEquals(0, report.untranslatedBlocks)

        // 3. Exported book preserves assets and has translated blocks
        val exported = Epub.read(outputFile.readBytes())
        assertEquals(originalBook.spine.size, exported.spine.size)
        assertEquals(originalBlocks.size, exported.blocks().size)

        // Non-spine assets (CSS, images, fonts, NCX/NAV) must be byte-for-byte identical; OPF updates dc:language to pt-BR
        assertEquals("pt-BR", exported.language)
        for ((name, bytes) in originalBook.entries) {
            if (name !in originalBook.spine && !name.endsWith(".opf")) {
                assertArrayEquals("Asset $name deve ser preservado byte-a-byte", bytes, exported.entries[name])
            }
        }

        // All blocks must contain "[PT-BR]"
        for (block in exported.blocks()) {
            assertTrue("Bloco ${block.id} deve conter prefixo traduzido: ${block.text}", block.text.startsWith("[PT-BR]"))
        }
    }

    @Test
    fun largeBookIsExportedWithoutLoadingItsMediaIntoMemory() {
        val original = tmp.newFile("big_orig.epub")
        val output = tmp.newFile("big_out.epub")
        val mediaCount = 8
        val mediaBytes = 24L * 1024 * 1024
        val block = ByteArray(1024 * 1024) { (it % 251).toByte() }
        val names = (1..mediaCount).map { "OEBPS/media/m$it.bin" }
        val chapters = (1..3).map { "OEBPS/text/c$it.xhtml" }

        ZipOutputStream(original.outputStream().buffered()).use { z ->
            fun put(name: String, text: String) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
            put("mimetype", "application/epub+zip")
            put("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""")
            val items = (1..3).joinToString("") { """<item id="c$it" href="text/c$it.xhtml" media-type="application/xhtml+xml"/>""" }
            val media = (1..mediaCount).joinToString("") { """<item id="m$it" href="media/m$it.bin" media-type="application/octet-stream"/>""" }
            val refs = (1..3).joinToString("") { """<itemref idref="c$it"/>""" }
            put("OEBPS/content.opf", """<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Big</dc:title></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>$items$media</manifest><spine>$refs</spine></package>""")
            val nav = (1..3).joinToString("") { """<li><a href="text/c$it.xhtml#h$it">Chapter $it</a></li>""" }
            put("OEBPS/nav.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol>$nav</ol></nav></body></html>""")
            chapters.forEachIndexed { i, path ->
                put(path, """<html xmlns="http://www.w3.org/1999/xhtml"><body><h1 id="h${i + 1}">Chapter ${i + 1}</h1><p>Text ${i + 1}. <a href="../media/m1.bin">media</a></p></body></html>""")
            }
            for (name in names) {
                z.putNextEntry(ZipEntry(name))
                repeat((mediaBytes / block.size).toInt()) { z.write(block) }
                z.closeEntry()
            }
        }

        val threads = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val thread = Thread.currentThread().id
        val before = threads.getThreadAllocatedBytes(thread)
        val report = EpubExporter.exportPtBr(original, output, mapOf("1:0" to "Capítulo 2"))
        val allocated = threads.getThreadAllocatedBytes(thread) - before

        assertTrue(report.issues.toString(), report.valid)
        // Holding the media would cost at least 192 MB; a fixed copy buffer costs a small fraction of that.
        assertTrue("alocado: ${allocated / (1024 * 1024)} MB", allocated < 48L * 1024 * 1024)

        Epub.open(output).use { exported ->
            assertEquals(chapters, exported.spine)
            assertEquals(listOf("h1", "h2", "h3"), exported.toc.map { it.fragment })
            assertEquals("Capítulo 2", exported.blocks().first { it.spineIndex == 1 }.text)
            assertTrue(String(exported.readEntry(chapters[0])!!).contains("href=\"../media/m1.bin\""))
        }
        java.util.zip.ZipFile(original).use { a ->
            java.util.zip.ZipFile(output).use { b ->
                for (name in names) {
                    assertEquals(name, a.getEntry(name).crc, b.getEntry(name).crc)
                    assertEquals(name, mediaBytes, b.getEntry(name).size)
                }
            }
        }
    }

    @Test
    fun fileBackedOpenAndStreamingExportPreservesLargeMediaByteForByte() {
        val originalFile = tmp.newFile("large_media_orig.epub")
        val outputFile = tmp.newFile("large_media_out.epub")
        val largeMedia = ByteArray(4 * 1024 * 1024) { i -> ((i * 31) and 0xFF).toByte() }
        val cssContent = "body { font-family: serif; }"

        createSyntheticEpub(originalFile, largeMedia, cssContent)
        val shaBefore = fileSha256(originalFile)

        Epub.open(originalFile).use { book ->
            assertEquals(3, book.spine.size)
            assertTrue(book.hasEntry("OEBPS/images/cover.png"))
            assertTrue("OEBPS/images/cover.png" in book.entryNames)
            assertEquals(7, book.verify().blocks)
        }

        val report = EpubExporter.exportPtBr(
            originalFile = originalFile,
            outputFile = outputFile,
            translatedByBlockId = mapOf(
                "0:0" to "Capítulo Um",
                "0:1" to "Noite escura e tempestuosa.",
            ),
        )

        assertTrue("Exportação streaming deve ser válida: ${report.issues}", report.valid)
        assertEquals(shaBefore, fileSha256(originalFile))

        Epub.open(outputFile).use { exported ->
            assertArrayEquals(largeMedia, exported.readEntry("OEBPS/images/cover.png"))
            assertEquals(cssContent, String(exported.readEntry("OEBPS/styles/style.css")!!, Charsets.UTF_8))
            assertEquals("Capítulo Um", exported.blocks()[0].text)
            assertEquals("Noite escura e tempestuosa.", exported.blocks()[1].text)
        }

        ZipInputStream(outputFile.inputStream()).use { zip ->
            val first = zip.nextEntry
            assertNotNull(first)
            assertEquals("mimetype", first!!.name)
            assertEquals(ZipEntry.STORED, first.method)
        }
    }

    @Test
    fun fileBackedOpenEnforcesZipSlipDrmAndInvalidZipAndClosesHandles() {
        val zipSlipFile = tmp.newFile("zipslip.epub")
        ZipOutputStream(zipSlipFile.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("../evil.xhtml"))
            z.write("bad".toByteArray())
            z.closeEntry()
        }
        try {
            Epub.open(zipSlipFile).use { }
            org.junit.Assert.fail("Zip slip must be rejected")
        } catch (e: EpubException) {
            assertTrue(e.message.orEmpty().contains("Caminho inseguro"))
        }
        assertTrue("Arquivo deve poder ser removido após falha (handle fechado)", zipSlipFile.delete())

        val drmFile = tmp.newFile("drm.epub")
        ZipOutputStream(drmFile.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("META-INF/rights.xml"))
            z.write("<rights/>".toByteArray())
            z.closeEntry()
        }
        try {
            Epub.open(drmFile).use { }
            org.junit.Assert.fail("DRM must be rejected")
        } catch (_: io.github.playertwo1.bookconverter.core.epub.DrmProtected) {
            // expected
        }
        assertTrue("Arquivo DRM deve poder ser removido após falha (handle fechado)", drmFile.delete())

        val notAZip = tmp.newFile("not_a_zip.epub").apply { writeText("plain text, not a zip") }
        try {
            Epub.open(notAZip).use { }
            org.junit.Assert.fail("Non-ZIP must be rejected")
        } catch (_: EpubException) {
            // expected
        }
        assertTrue(notAZip.delete())
    }

    @Test
    fun tocAnchorValidationParsesEachTargetChapterAtMostOncePerPass() {
        val original = tmp.newFile("dense_toc_orig.epub")
        val output = tmp.newFile("dense_toc_out.epub")
        val opf = """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Dense TOC Book</dc:title>
                    <dc:language>en</dc:language>
                </metadata>
                <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="c1" href="text/c1.xhtml" media-type="application/xhtml+xml"/>
                </manifest>
                <spine>
                    <itemref idref="c1"/>
                </spine>
            </package>
        """.trimIndent()
        val sections = (1..10).joinToString("") { "<h2 id=\"s$it\">Section $it</h2><p>Paragraph $it.</p>" }
        val c1 = """<html xmlns="http://www.w3.org/1999/xhtml"><body>$sections</body></html>"""
        val navItems = (1..10).joinToString("") { "<li><a href=\"text/c1.xhtml#s$it\">Sec $it</a></li>" } +
            "<li><a href=\"text/c1.xhtml#missing1\">Missing 1</a></li>" +
            "<li><a href=\"text/c1.xhtml#missing2\">Missing 2</a></li>"
        val nav = """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol>$navItems</ol></nav></body></html>"""

        ZipOutputStream(original.outputStream()).use { z ->
            fun put(name: String, bytes: ByteArray, stored: Boolean = false) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                z.putNextEntry(entry)
                z.write(bytes)
                z.closeEntry()
            }
            put("mimetype", "application/epub+zip".toByteArray(), stored = true)
            put("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray())
            put("OEBPS/content.opf", opf.toByteArray())
            put("OEBPS/nav.xhtml", nav.toByteArray())
            put("OEBPS/text/c1.xhtml", c1.toByteArray())
        }

        val parseCounts = mutableMapOf<String, Int>()
        Epub.anchorParseHook = { path -> parseCounts[path] = (parseCounts[path] ?: 0) + 1 }
        try {
            // 1. Open pass (repairTocAnchors) should parse c1.xhtml exactly once across all 12 TOC fragments
            Epub.open(original).use { book ->
                assertEquals(12, book.toc.size)
                assertEquals(1, parseCounts["OEBPS/text/c1.xhtml"])
            }

            // 2. Export pass: open original (1) only; writeGeneratedToc, openForValidation, and validateAgainstSnapshot reuse Pass 1 anchors
            parseCounts.clear()
            val report = EpubExporter.exportPtBr(original, output, emptyMap())
            assertTrue("Exportação deve ser válida: ${report.issues}", report.valid)
            assertTrue(
                "Exportação deve parsear âncoras de OEBPS/text/c1.xhtml no máximo uma vez (atual=${parseCounts["OEBPS/text/c1.xhtml"]})",
                (parseCounts["OEBPS/text/c1.xhtml"] ?: 0) <= 1,
            )

            // 2b. exportPtBrFromChunks with modified chapter must also parse anchors at most once
            parseCounts.clear()
            val chunkOutput = tmp.newFile("dense_toc_chunks_out.epub")
            val chunkReport = EpubExporter.exportPtBrFromChunks(
                originalFile = original,
                outputFile = chunkOutput,
                chunkTranslations = listOf(
                    ChunkTranslationInput(
                        spineIndex = 0,
                        startBlockIndex = 0,
                        endBlockIndex = 1,
                        blockCount = 2,
                        translatedText = EpubExporter.encodeEditedBlocks(listOf("Seção 1", "Parágrafo 1.")),
                    ),
                ),
            )
            assertTrue("Exportação por chunks deve ser válida: ${chunkReport.issues}", chunkReport.valid)
            assertTrue(
                "exportPtBrFromChunks deve parsear âncoras de OEBPS/text/c1.xhtml no máximo uma vez (atual=${parseCounts["OEBPS/text/c1.xhtml"]})",
                (parseCounts["OEBPS/text/c1.xhtml"] ?: 0) <= 1,
            )

            // 3. Direct validate pass should parse c1.xhtml exactly once for all 10 remaining fragments
            parseCounts.clear()
            Epub.open(original).use { orig ->
                Epub.open(output).use { exp ->
                    parseCounts.clear()
                    val valReport = EpubExporter.validate(orig, exp)
                    assertTrue(valReport.valid)
                    assertEquals(1, parseCounts["OEBPS/text/c1.xhtml"])
                }
            }
        } finally {
            Epub.anchorParseHook = null
        }
    }

    @Test
    fun exportBilingualPartialAndBlankTranslationsPreserveOriginalAndSkipUntranslated() {
        val originalFile = tmp.newFile("bilingual_partial_orig.epub")
        val outputFile = tmp.newFile("bilingual_partial_out.epub")
        createSyntheticEpub(originalFile, byteArrayOf(1, 2, 3), "body { margin: 0; }")
        val shaBefore = fileSha256(originalFile)

        // Translate chapter 0 block 0 and block 1; leave block 2 blank and chapter 1 & 2 untranslated.
        val chunks = listOf(
            ChunkTranslationInput(
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 2,
                blockCount = 3,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Capítulo Um", "Era uma noite escura e tempestuosa.", "   "),
                ),
            ),
        )

        val report = EpubExporter.exportPtBrFromChunks(
            originalFile = originalFile,
            outputFile = outputFile,
            chunkTranslations = chunks,
            mode = EpubExportMode.BILINGUAL,
        )

        assertEquals("Original EPUB must remain untouched", shaBefore, fileSha256(originalFile))
        assertTrue("Bilingual export should validate cleanly: ${report.issues}", report.valid)
        assertEquals(7, report.totalBlocks)
        assertEquals(2, report.translatedBlocks)
        assertEquals(5, report.untranslatedBlocks)

        Epub.open(outputFile).use { exported ->
            // Chapter 0 had 3 original blocks + 2 translated sibling <p> blocks = 5 leaf blocks
            val c1Blocks = exported.blocks().filter { it.spineIndex == 0 }
            assertEquals(5, c1Blocks.size)
            assertEquals("Chapter One", c1Blocks[0].text)
            assertEquals("Capítulo Um", c1Blocks[1].text)
            assertEquals("It was a dark and stormy night.", c1Blocks[2].text)
            assertEquals("Era uma noite escura e tempestuosa.", c1Blocks[3].text)
            assertEquals("The wind was howling fiercely.", c1Blocks[4].text)

            val c1Html = String(exported.readEntry("OEBPS/text/c1.xhtml")!!, Charsets.UTF_8)
            assertTrue("Modified chapter should include bilingual CSS", c1Html.contains(".bc-bilingual-trans"))

            // Unmodified chapter 1 should not have bilingual CSS injected
            val c2Html = String(exported.readEntry("OEBPS/text/c2.xhtml")!!, Charsets.UTF_8)
            assertFalse("Unmodified chapter must keep original bytes without injected CSS", c2Html.contains(".bc-bilingual-trans"))
        }
    }

    @Test
    fun validateCatchesMismatchedBlockCountsForBilingualExport() {
        val originalFile = tmp.newFile("bilingual_val_orig.epub")
        val bilingualFile = tmp.newFile("bilingual_val_out.epub")
        createSyntheticEpub(originalFile, byteArrayOf(1, 2, 3), "body { margin: 0; }")

        val report = EpubExporter.exportPtBr(
            originalFile = originalFile,
            outputFile = bilingualFile,
            translatedByBlockId = mapOf("0:0" to "Capítulo Um", "0:1" to "Noite escura."),
            mode = EpubExportMode.BILINGUAL,
        )
        assertTrue(report.valid)

        Epub.open(originalFile).use { orig ->
            Epub.open(bilingualFile).use { exp ->
                // Expected counts match bilingual output: [5, 2, 2]
                val validReport = EpubExporter.validate(
                    orig,
                    exp,
                    expectedExportedBlockCountsBySpine = intArrayOf(5, 2, 2),
                )
                assertTrue(validReport.issues.toString(), validReport.valid)

                // Wrong expected counts (e.g., monolingual [3, 2, 2]) must fail validation
                val mismatchReport = EpubExporter.validate(orig, exp)
                assertFalse(mismatchReport.valid)
                assertTrue(mismatchReport.issues.any { it.contains("Capítulo 0") || it.contains("Contagem total") })
            }
        }
    }

    @Test
    fun partialChapterExportTranslatesOnlySelectedChaptersAndPreservesUnselectedHtmlBytes() {
        val originalFile = tmp.newFile("partial_chapters_orig.epub")
        val outputFile = tmp.newFile("partial_chapters_out.epub")
        createSyntheticEpub(originalFile, byteArrayOf(1, 2, 3), "p { color: black; }")

        // Only spineIndex 1 (Chapter Two) was selected and translated; spine 0 and 2 were skipped.
        val selectedChunks = listOf(
            ChunkTranslationInput(
                spineIndex = 1,
                startBlockIndex = 0,
                endBlockIndex = 1,
                blockCount = 2,
                translatedText = "⟦1⟧\nCapítulo Dois\n\n⟦2⟧\nA manhã chegou com sol brilhante.",
            ),
        )

        val report = EpubExporter.exportPtBrFromChunks(originalFile, outputFile, selectedChunks)
        assertTrue("Exportação parcial deve ser válida: ${report.issues}", report.valid)
        assertEquals(2, report.translatedBlocks)
        assertTrue(report.untranslatedBlocks > 0)

        Epub.open(originalFile).use { orig ->
            Epub.open(outputFile).use { exp ->
                // Unselected spine chapters 0 and 2 keep their original HTML bytes untouched.
                assertArrayEquals(orig.readEntry("OEBPS/text/c1.xhtml"), exp.readEntry("OEBPS/text/c1.xhtml"))
                assertArrayEquals(orig.readEntry("OEBPS/text/c3.xhtml"), exp.readEntry("OEBPS/text/c3.xhtml"))

                // Selected spine chapter 1 contains translated text.
                val c2Exported = exp.readEntry("OEBPS/text/c2.xhtml")!!.decodeToString()
                assertTrue(c2Exported.contains("Capítulo Dois"))
                assertTrue(c2Exported.contains("A manhã chegou com sol brilhante."))
            }
        }
    }

    private fun createEpub3WithMetadataAndNestedNav(file: File) {
        val opf = """
            <?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:identifier id="uid">urn:uuid:11111111-2222-4333-8444-555555555555</dc:identifier>
                    <dc:title>The Wind &amp; The Sea</dc:title>
                    <dc:creator>Jane Author</dc:creator>
                    <dc:description>A journey across stormy waters.</dc:description>
                    <dc:language>en</dc:language>
                    <meta property="belongs-to-collection" id="c01">Ocean Tales</meta>
                    <meta property="dcterms:modified">2026-01-01T00:00:00Z</meta>
                </metadata>
                <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="c1" href="text/c1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2" href="text/c2.xhtml" media-type="application/xhtml+xml"/>
                </manifest>
                <spine>
                    <itemref idref="c1"/>
                    <itemref idref="c2"/>
                </spine>
            </package>
        """.trimIndent()

        val nav = """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                <head><title>Table of Contents</title></head>
                <body>
                    <nav epub:type="toc" id="toc">
                        <h1>Contents</h1>
                        <ol>
                            <li>
                                <a href="text/c1.xhtml#p1">Part I: Departure</a>
                                <ol>
                                    <li><a href="text/c1.xhtml#s1">Chapter 1: Harbor</a></li>
                                </ol>
                            </li>
                            <li><a href="text/c2.xhtml#p2">Part II: Open Water</a></li>
                        </ol>
                    </nav>
                    <nav epub:type="landmarks">
                        <ol>
                            <li><a epub:type="bodymatter" href="text/c1.xhtml">Start of Content</a></li>
                        </ol>
                    </nav>
                </body>
            </html>
        """.trimIndent()

        val c1 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>C1</title></head><body><h1 id="p1">Part I: Departure</h1><h2 id="s1">Chapter 1: Harbor</h2><p>First paragraph.</p></body></html>"""
        val c2 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>C2</title></head><body><h1 id="p2">Part II: Open Water</h1><p>Second paragraph.</p></body></html>"""

        ZipOutputStream(file.outputStream()).use { z ->
            fun put(name: String, bytes: ByteArray, stored: Boolean = false) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                z.putNextEntry(entry)
                z.write(bytes)
                z.closeEntry()
            }
            put("mimetype", "application/epub+zip".toByteArray(), stored = true)
            put("META-INF/container.xml", """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
            put("OEBPS/content.opf", opf.toByteArray(Charsets.UTF_8))
            put("OEBPS/nav.xhtml", nav.toByteArray(Charsets.UTF_8))
            put("OEBPS/text/c1.xhtml", c1.toByteArray(Charsets.UTF_8))
            put("OEBPS/text/c2.xhtml", c2.toByteArray(Charsets.UTF_8))
        }
    }

    private fun createEpub2WithMetadataAndNestedNcx(file: File) {
        val opf = """
            <?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="uid">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:identifier id="uid">urn:uuid:66666666-7777-4888-8999-000000000000</dc:identifier>
                    <dc:title>Northern Lights</dc:title>
                    <dc:creator>John Writer</dc:creator>
                    <dc:description>A winter tale of courage.</dc:description>
                    <dc:language>en</dc:language>
                </metadata>
                <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="c1" href="text/c1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2" href="text/c2.xhtml" media-type="application/xhtml+xml"/>
                </manifest>
                <spine toc="ncx">
                    <itemref idref="c1"/>
                    <itemref idref="c2"/>
                </spine>
            </package>
        """.trimIndent()

        val ncx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                <head><meta name="dtb:uid" content="urn:uuid:66666666-7777-4888-8999-000000000000"/></head>
                <docTitle><text>Northern Lights</text></docTitle>
                <navMap>
                    <navPoint id="part1" playOrder="1">
                        <navLabel><text>Part I: Snow</text></navLabel>
                        <content src="text/c1.xhtml#p1"/>
                        <navPoint id="ch1" playOrder="2">
                            <navLabel><text>Chapter 1: Dawn</text></navLabel>
                            <content src="text/c1.xhtml#s1"/>
                        </navPoint>
                    </navPoint>
                    <navPoint id="part2" playOrder="3">
                        <navLabel><text>Part II: Thaw</text></navLabel>
                        <content src="text/c2.xhtml#p2"/>
                    </navPoint>
                </navMap>
            </ncx>
        """.trimIndent()

        val c1 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>C1</title></head><body><h1 id="p1">Part I: Snow</h1><h2 id="s1">Chapter 1: Dawn</h2><p>Cold morning.</p></body></html>"""
        val c2 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>C2</title></head><body><h1 id="p2">Part II: Thaw</h1><p>Spring arrives.</p></body></html>"""

        ZipOutputStream(file.outputStream()).use { z ->
            fun put(name: String, bytes: ByteArray, stored: Boolean = false) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                z.putNextEntry(entry)
                z.write(bytes)
                z.closeEntry()
            }
            put("mimetype", "application/epub+zip".toByteArray(), stored = true)
            put("META-INF/container.xml", """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
            put("OEBPS/content.opf", opf.toByteArray(Charsets.UTF_8))
            put("OEBPS/toc.ncx", ncx.toByteArray(Charsets.UTF_8))
            put("OEBPS/text/c1.xhtml", c1.toByteArray(Charsets.UTF_8))
            put("OEBPS/text/c2.xhtml", c2.toByteArray(Charsets.UTF_8))
        }
    }

    @Test
    fun extractsMetadataAndTocBlocksAndBatchesCompactly() {
        val epub3File = tmp.newFile("extract_epub3.epub")
        createEpub3WithMetadataAndNestedNav(epub3File)

        Epub.open(epub3File).use { book ->
            val metaBlocks = book.metadataBlocks()
            assertEquals(listOf("The Wind & The Sea", "A journey across stormy waters."), metaBlocks.map { it.text })
            assertTrue(metaBlocks.all { it.spineIndex == Epub.METADATA_SPINE_INDEX })
            assertEquals(listOf(0, 1), metaBlocks.map { it.index })

            val tocBlocks = book.tocBlocks()
            assertEquals(
                listOf("Part I: Departure", "Chapter 1: Harbor", "Part II: Open Water"),
                tocBlocks.map { it.text },
            )
            assertTrue(tocBlocks.all { it.spineIndex == Epub.TOC_SPINE_INDEX })
            assertEquals(listOf(0, 1, 2), tocBlocks.map { it.index })

            // Compact batching: 1 chunk for metadata + 1 chunk for TOC (never crossing spineIndex).
            val chunks = chunk(book.metadataAndTocBlocks())
            assertEquals(2, chunks.size)
            assertEquals(Epub.METADATA_SPINE_INDEX, chunks[0].blocks.first().spineIndex)
            assertEquals(2, chunks[0].blocks.size)
            assertEquals(Epub.TOC_SPINE_INDEX, chunks[1].blocks.first().spineIndex)
            assertEquals(3, chunks[1].blocks.size)
        }
    }

    @Test
    fun epub3ExportRewritesNavLabelsAndOpfMetadataAndLanguageCleanly() {
        val originalFile = tmp.newFile("epub3_meta_toc_orig.epub")
        val outputFile = tmp.newFile("epub3_meta_toc_out.epub")
        createEpub3WithMetadataAndNestedNav(originalFile)
        val shaBefore = fileSha256(originalFile)

        val chunks = listOf(
            ChunkTranslationInput(
                spineIndex = Epub.METADATA_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 1,
                blockCount = 2,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("O Vento & O Mar", "Uma jornada por águas tempestuosas."),
                ),
            ),
            ChunkTranslationInput(
                spineIndex = Epub.TOC_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 2,
                blockCount = 3,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Parte I: Partida", "Capítulo 1: Porto", "Parte II: Mar Aberto"),
                ),
            ),
            ChunkTranslationInput(
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 2,
                blockCount = 3,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Parte I: Partida", "Capítulo 1: Porto", "Primeiro parágrafo."),
                ),
            ),
        )

        val report = EpubExporter.exportPtBrFromChunks(originalFile, outputFile, chunks)
        assertEquals(shaBefore, fileSha256(originalFile))
        assertTrue("EPUB 3 localizado deve validar sem erros: ${report.issues}", report.valid)
        assertTrue(report.issues.isEmpty())

        Epub.open(outputFile).use { exported ->
            assertEquals("O Vento & O Mar", exported.title)
            assertEquals("Uma jornada por águas tempestuosas.", exported.description)
            assertEquals("pt-BR", exported.language)
            assertEquals(listOf("pt-BR"), exported.languages)
            assertEquals("Jane Author", exported.author)
            assertEquals("Ocean Tales", exported.series)

            assertEquals(listOf("Parte I: Partida", "Parte II: Mar Aberto"), exported.toc.map { it.title })
            assertEquals(listOf("p1", "p2"), exported.toc.map { it.fragment })
            assertEquals(listOf("Capítulo 1: Porto"), exported.toc[0].children.map { it.title })
            assertEquals(listOf("s1"), exported.toc[0].children.map { it.fragment })

            // Landmarks outside primary TOC must stay untouched
            val navHtml = exported.readEntry("OEBPS/nav.xhtml")!!.decodeToString()
            assertTrue(navHtml.contains("Start of Content"))
        }
    }

    @Test
    fun epub2ExportRewritesNcxLabelsInPlacePreservingHierarchyPlayOrderAndOpfMetadata() {
        val originalFile = tmp.newFile("epub2_meta_toc_orig.epub")
        val outputFile = tmp.newFile("epub2_meta_toc_out.epub")
        createEpub2WithMetadataAndNestedNcx(originalFile)
        val shaBefore = fileSha256(originalFile)

        val chunks = listOf(
            ChunkTranslationInput(
                spineIndex = Epub.METADATA_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 1,
                blockCount = 2,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Luzes do Norte", "Um conto de inverno sobre coragem."),
                ),
            ),
            ChunkTranslationInput(
                spineIndex = Epub.TOC_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 2,
                blockCount = 3,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Parte I: Neve", "Capítulo 1: Amanhecer", "Parte II: Degelo"),
                ),
            ),
            ChunkTranslationInput(
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 2,
                blockCount = 3,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Parte I: Neve", "Capítulo 1: Amanhecer", "Manhã fria."),
                ),
            ),
        )

        val report = EpubExporter.exportPtBrFromChunks(originalFile, outputFile, chunks)
        assertEquals(shaBefore, fileSha256(originalFile))
        assertTrue("EPUB 2 localizado deve validar sem erros: ${report.issues}", report.valid)
        assertTrue(report.issues.isEmpty())

        Epub.open(outputFile).use { exported ->
            assertEquals("2.0", exported.version)
            assertEquals("Luzes do Norte", exported.title)
            assertEquals("Um conto de inverno sobre coragem.", exported.description)
            assertEquals("pt-BR", exported.language)
            assertEquals("John Writer", exported.author)

            assertEquals(listOf("Parte I: Neve", "Parte II: Degelo"), exported.toc.map { it.title })
            assertEquals(listOf("p1", "p2"), exported.toc.map { it.fragment })
            assertEquals(listOf("Capítulo 1: Amanhecer"), exported.toc[0].children.map { it.title })
            assertEquals(listOf("s1"), exported.toc[0].children.map { it.fragment })

            val ncxDoc = Jsoup.parse(exported.readEntry("OEBPS/toc.ncx")!!.decodeToString(), "", Parser.xmlParser())
            val navPoints = ncxDoc.allElements.filter { it.tagName().substringAfter(':') == "navPoint" }
            assertEquals(listOf("part1", "ch1", "part2"), navPoints.map { it.attr("id") })
            assertEquals(listOf("1", "2", "3"), navPoints.map { it.attr("playOrder") })
        }
    }

    @Test
    fun bilingualExportFormatsTocLabelsTitleDescriptionAndDeclaresPtBrAlongsideSourceLanguage() {
        val epub3Orig = tmp.newFile("bilingual_meta_epub3.epub")
        val epub3Out = tmp.newFile("bilingual_meta_epub3_out.epub")
        createEpub3WithMetadataAndNestedNav(epub3Orig)

        val epub3Chunks = listOf(
            ChunkTranslationInput(
                spineIndex = Epub.METADATA_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 1,
                blockCount = 2,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("O Vento & O Mar", "Uma jornada por águas tempestuosas."),
                ),
            ),
            ChunkTranslationInput(
                spineIndex = Epub.TOC_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 2,
                blockCount = 3,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Parte I: Partida", "Capítulo 1: Porto", "Parte II: Mar Aberto"),
                ),
            ),
            ChunkTranslationInput(
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 2,
                blockCount = 3,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Parte I: Partida", "Capítulo 1: Porto", "Primeiro parágrafo."),
                ),
            ),
        )

        val report3 = EpubExporter.exportPtBrFromChunks(
            originalFile = epub3Orig,
            outputFile = epub3Out,
            chunkTranslations = epub3Chunks,
            mode = EpubExportMode.BILINGUAL,
        )
        assertTrue("EPUB 3 bilíngue deve validar: ${report3.issues}", report3.valid)

        Epub.open(epub3Out).use { exported ->
            assertEquals("The Wind & The Sea — O Vento & O Mar", exported.title)
            assertEquals(
                "A journey across stormy waters. — Uma jornada por águas tempestuosas.",
                exported.description,
            )
            assertEquals(listOf("en", "pt-BR"), exported.languages)
            assertEquals("Part I: Departure — Parte I: Partida", exported.toc[0].title)
            assertEquals("Chapter 1: Harbor — Capítulo 1: Porto", exported.toc[0].children[0].title)
            assertEquals("Part II: Open Water — Parte II: Mar Aberto", exported.toc[1].title)
            assertEquals("p1", exported.toc[0].fragment)
            assertEquals("s1", exported.toc[0].children[0].fragment)
            assertEquals("p2", exported.toc[1].fragment)
        }

        val epub2Orig = tmp.newFile("bilingual_meta_epub2.epub")
        val epub2Out = tmp.newFile("bilingual_meta_epub2_out.epub")
        createEpub2WithMetadataAndNestedNcx(epub2Orig)

        val epub2Chunks = listOf(
            ChunkTranslationInput(
                spineIndex = Epub.METADATA_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 1,
                blockCount = 2,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Luzes do Norte", "Um conto de inverno sobre coragem."),
                ),
            ),
            ChunkTranslationInput(
                spineIndex = Epub.TOC_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 2,
                blockCount = 3,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Parte I: Neve", "Capítulo 1: Amanhecer", "Parte II: Degelo"),
                ),
            ),
        )

        val report2 = EpubExporter.exportPtBrFromChunks(
            originalFile = epub2Orig,
            outputFile = epub2Out,
            chunkTranslations = epub2Chunks,
            mode = EpubExportMode.BILINGUAL,
        )
        assertTrue("EPUB 2 bilíngue deve validar: ${report2.issues}", report2.valid)

        Epub.open(epub2Out).use { exported ->
            assertEquals("Northern Lights — Luzes do Norte", exported.title)
            assertEquals(listOf("en", "pt-BR"), exported.languages)
            assertEquals("Part I: Snow — Parte I: Neve", exported.toc[0].title)
            assertEquals("Chapter 1: Dawn — Capítulo 1: Amanhecer", exported.toc[0].children[0].title)
            assertEquals("Part II: Thaw — Parte II: Degelo", exported.toc[1].title)
        }
    }

    @Test
    fun legacyJobWithoutMetadataOrTocChunksFallsBackCleanlyAndUpdatesLanguage() {
        val originalFile = tmp.newFile("legacy_job_orig.epub")
        val monoOut = tmp.newFile("legacy_job_mono.epub")
        val biOut = tmp.newFile("legacy_job_bi.epub")
        createEpub3WithMetadataAndNestedNav(originalFile)

        // Legacy job: contains only spine body chunk, no metadata or TOC chunks.
        val legacyChunks = listOf(
            ChunkTranslationInput(
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 2,
                blockCount = 3,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Parte I: Partida", "Capítulo 1: Porto", "Primeiro parágrafo."),
                ),
            ),
        )

        val monoReport = EpubExporter.exportPtBrFromChunks(originalFile, monoOut, legacyChunks, EpubExportMode.MONOLINGUAL)
        assertTrue("Legacy monolingual export must validate: ${monoReport.issues}", monoReport.valid)
        Epub.open(monoOut).use { exported ->
            assertEquals("The Wind & The Sea", exported.title)
            assertEquals("A journey across stormy waters.", exported.description)
            assertEquals("pt-BR", exported.language)
            assertEquals(listOf("pt-BR"), exported.languages)
            assertEquals(listOf("Part I: Departure", "Part II: Open Water"), exported.toc.map { it.title })
            assertEquals(listOf("Chapter 1: Harbor"), exported.toc[0].children.map { it.title })
            assertEquals(listOf("p1", "p2"), exported.toc.map { it.fragment })
        }

        val biReport = EpubExporter.exportPtBrFromChunks(originalFile, biOut, legacyChunks, EpubExportMode.BILINGUAL)
        assertTrue("Legacy bilingual export must validate: ${biReport.issues}", biReport.valid)
        Epub.open(biOut).use { exported ->
            assertEquals("The Wind & The Sea", exported.title)
            assertEquals(listOf("en", "pt-BR"), exported.languages)
            assertEquals(listOf("Part I: Departure", "Part II: Open Water"), exported.toc.map { it.title })
        }
    }

    @Test
    fun partialTocTranslationRewritesTranslatedLabelsAndKeepsUntranslatedOriginals() {
        val originalFile = tmp.newFile("partial_toc_orig.epub")
        val outputFile = tmp.newFile("partial_toc_out.epub")
        createEpub3WithMetadataAndNestedNav(originalFile)

        val partialChunks = listOf(
            ChunkTranslationInput(
                spineIndex = Epub.TOC_SPINE_INDEX,
                startBlockIndex = 0,
                endBlockIndex = 2,
                blockCount = 3,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Parte I: Partida", "   ", "Parte II: Mar Aberto"),
                ),
            ),
        )

        val report = EpubExporter.exportPtBrFromChunks(originalFile, outputFile, partialChunks)
        assertTrue(report.issues.toString(), report.valid)

        Epub.open(outputFile).use { exported ->
            assertEquals("Parte I: Partida", exported.toc[0].title)
            assertEquals("Chapter 1: Harbor", exported.toc[0].children[0].title)
            assertEquals("Parte II: Mar Aberto", exported.toc[1].title)
        }
    }

    private fun createEpub3WithSpineNavAndNcx(file: File, linearNo: Boolean = false) {
        val navItemRef = if (linearNo) """<itemref idref="nav" linear="no"/>""" else """<itemref idref="nav"/>"""
        val opf = """
            <?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:identifier id="uid">urn:uuid:22222222-3333-4444-8555-666666666666</dc:identifier>
                    <dc:title>Spine Nav Book</dc:title>
                    <dc:creator>Author Name</dc:creator>
                    <dc:language>en</dc:language>
                    <meta property="dcterms:modified">2026-01-01T00:00:00Z</meta>
                </metadata>
                <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="c1" href="text/c1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2" href="text/c2.xhtml" media-type="application/xhtml+xml"/>
                </manifest>
                <spine toc="ncx">
                    $navItemRef
                    <itemref idref="c1"/>
                    <itemref idref="c2"/>
                </spine>
            </package>
        """.trimIndent()

        val nav = """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                <head><title>Table of Contents</title></head>
                <body>
                    <nav epub:type="toc" id="toc">
                        <h1>Table of Contents</h1>
                        <p>Publisher navigation note.</p>
                        <ol>
                            <li>
                                <a href="text/c1.xhtml#p1">Part I: Departure</a>
                                <ol>
                                    <li><a href="text/c1.xhtml#s1">Chapter 1: Harbor</a></li>
                                </ol>
                            </li>
                            <li><a href="text/c2.xhtml#p2">Part II: Open Water</a></li>
                        </ol>
                    </nav>
                </body>
            </html>
        """.trimIndent()

        val ncx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                <head><meta name="dtb:uid" content="urn:uuid:22222222-3333-4444-8555-666666666666"/></head>
                <docTitle><text>Spine Nav Book</text></docTitle>
                <navMap>
                    <navPoint id="np-1" playOrder="1">
                        <navLabel><text>Part I: Departure</text></navLabel>
                        <content src="text/c1.xhtml#p1"/>
                        <navPoint id="np-2" playOrder="2">
                            <navLabel><text>Chapter 1: Harbor</text></navLabel>
                            <content src="text/c1.xhtml#s1"/>
                        </navPoint>
                    </navPoint>
                    <navPoint id="np-3" playOrder="3">
                        <navLabel><text>Part II: Open Water</text></navLabel>
                        <content src="text/c2.xhtml#p2"/>
                    </navPoint>
                </navMap>
            </ncx>
        """.trimIndent()

        val c1 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>C1</title></head><body><h1 id="p1">Part I: Departure</h1><h2 id="s1">Chapter 1: Harbor</h2><p>First paragraph.</p></body></html>"""
        val c2 = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>C2</title></head><body><h1 id="p2">Part II: Open Water</h1><p>Second paragraph.</p></body></html>"""

        ZipOutputStream(file.outputStream()).use { z ->
            fun put(name: String, bytes: ByteArray, stored: Boolean = false) {
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                z.putNextEntry(entry)
                z.write(bytes)
                z.closeEntry()
            }
            put("mimetype", "application/epub+zip".toByteArray(), stored = true)
            put("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray())
            put("OEBPS/content.opf", opf.toByteArray())
            put("OEBPS/nav.xhtml", nav.toByteArray())
            put("OEBPS/toc.ncx", ncx.toByteArray())
            put("OEBPS/text/c1.xhtml", c1.toByteArray())
            put("OEBPS/text/c2.xhtml", c2.toByteArray())
        }
    }

    @Test
    fun spineIncludedNavXhtmlExportsCleanlyInBilingualAndMonolingualModes() {
        for (linearNo in listOf(false, true)) {
            val tag = if (linearNo) "linear_no" else "linear"
            val originalFile = tmp.newFile("spine_nav_${tag}_orig.epub")
            val monoOut = tmp.newFile("spine_nav_${tag}_mono.epub")
            val biOut = tmp.newFile("spine_nav_${tag}_bi.epub")
            createEpub3WithSpineNavAndNcx(originalFile, linearNo = linearNo)

            val navSpineBlocks = Epub.open(originalFile).use { orig ->
                orig.blocks().filter { it.spineIndex == 0 }
            }
            // Spine 0 (nav.xhtml) has: h1, p, leaf li (Chapter 1), leaf li (Part II)
            assertEquals(4, navSpineBlocks.size)

            val chunks = listOf(
                ChunkTranslationInput(
                    spineIndex = 0,
                    startBlockIndex = 0,
                    endBlockIndex = 3,
                    blockCount = 4,
                    translatedText = EpubExporter.encodeEditedBlocks(
                        listOf(
                            "Sumário",
                            "Nota de navegação da editora.",
                            """<a href="text/c1.xhtml#s1">Capítulo 1: Porto</a>""",
                            """<a href="text/c2.xhtml#p2">Parte II: Mar Aberto</a>""",
                        ),
                    ),
                ),
                ChunkTranslationInput(
                    spineIndex = Epub.TOC_SPINE_INDEX,
                    startBlockIndex = 0,
                    endBlockIndex = 2,
                    blockCount = 3,
                    translatedText = EpubExporter.encodeEditedBlocks(
                        listOf("Parte I: Partida", "Capítulo 1: Porto", "Parte II: Mar Aberto"),
                    ),
                ),
            )

            // 1. Bilingual mode
            val biReport = EpubExporter.exportPtBrFromChunks(originalFile, biOut, chunks, EpubExportMode.BILINGUAL)
            assertTrue("Bilingual spine nav ($tag) must validate cleanly: ${biReport.issues}", biReport.valid)
            assertTrue("Bilingual output file must be written", biOut.exists() && biOut.length() > 0)

            Epub.open(biOut).use { exported ->
                val navHtml = exported.readEntry("OEBPS/nav.xhtml")!!.decodeToString()
                assertTrue("Bilingual CSS must be preserved in nav.xhtml", navHtml.contains(".bc-bilingual-trans"))
                assertTrue("Bilingual heading translation must be preserved", navHtml.contains("Sumário"))
                assertTrue("Bilingual note translation must be preserved", navHtml.contains("Nota de navegação da editora."))

                // TOC labels are bilingual without duplicate spine-injected <span class="bc-bilingual-trans"> inside <li>
                assertEquals(listOf("Part I: Departure — Parte I: Partida", "Part II: Open Water — Parte II: Mar Aberto"), exported.toc.map { it.title })
                assertEquals(listOf("Chapter 1: Harbor — Capítulo 1: Porto"), exported.toc[0].children.map { it.title })
                val parsedNav = org.jsoup.Jsoup.parse(navHtml, "", org.jsoup.parser.Parser.xmlParser())
                val tocLiSpans = parsedNav.select("nav li > span.bc-bilingual-trans")
                assertTrue("TOC <li> elements must not contain duplicate inline bilingual spans", tocLiSpans.isEmpty())

                // Paired toc.ncx stays synchronized
                val ncxXml = exported.readEntry("OEBPS/toc.ncx")!!.decodeToString()
                assertTrue(ncxXml.contains("Part I: Departure — Parte I: Partida"))
                assertTrue(ncxXml.contains("Chapter 1: Harbor — Capítulo 1: Porto"))
                assertTrue(ncxXml.contains("Part II: Open Water — Parte II: Mar Aberto"))
            }

            // 2. Monolingual mode
            val monoReport = EpubExporter.exportPtBrFromChunks(originalFile, monoOut, chunks, EpubExportMode.MONOLINGUAL)
            assertTrue("Monolingual spine nav ($tag) must validate cleanly: ${monoReport.issues}", monoReport.valid)

            Epub.open(monoOut).use { exported ->
                val navHtml = exported.readEntry("OEBPS/nav.xhtml")!!.decodeToString()
                assertTrue("Monolingual heading translation must be preserved", navHtml.contains("Sumário"))
                assertTrue("Monolingual note translation must be preserved", navHtml.contains("Nota de navegação da editora."))
                assertEquals(listOf("Parte I: Partida", "Parte II: Mar Aberto"), exported.toc.map { it.title })
                assertEquals(listOf("Capítulo 1: Porto"), exported.toc[0].children.map { it.title })

                val ncxXml = exported.readEntry("OEBPS/toc.ncx")!!.decodeToString()
                assertTrue(ncxXml.contains("Parte I: Partida"))
                assertTrue(ncxXml.contains("Capítulo 1: Porto"))
                assertTrue(ncxXml.contains("Parte II: Mar Aberto"))
            }
        }
    }

    @Test
    fun legacyJobWithoutTocChunksPreservesSpineEditsOnNavXhtml() {
        val originalFile = tmp.newFile("legacy_spine_nav_orig.epub")
        val monoOut = tmp.newFile("legacy_spine_nav_mono.epub")
        val biOut = tmp.newFile("legacy_spine_nav_bi.epub")
        createEpub3WithSpineNavAndNcx(originalFile, linearNo = false)

        val legacyChunks = listOf(
            ChunkTranslationInput(
                spineIndex = 0,
                startBlockIndex = 0,
                endBlockIndex = 1,
                blockCount = 2,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Sumário", "Nota da editora."),
                ),
            ),
        )

        val monoReport = EpubExporter.exportPtBrFromChunks(originalFile, monoOut, legacyChunks, EpubExportMode.MONOLINGUAL)
        assertTrue("Legacy monolingual export must validate: ${monoReport.issues}", monoReport.valid)
        Epub.open(monoOut).use { exported ->
            val navHtml = exported.readEntry("OEBPS/nav.xhtml")!!.decodeToString()
            assertTrue(navHtml.contains("Sumário"))
            assertTrue(navHtml.contains("Nota da editora."))
        }

        val biReport = EpubExporter.exportPtBrFromChunks(originalFile, biOut, legacyChunks, EpubExportMode.BILINGUAL)
        assertTrue("Legacy bilingual export must validate: ${biReport.issues}", biReport.valid)
        Epub.open(biOut).use { exported ->
            val navHtml = exported.readEntry("OEBPS/nav.xhtml")!!.decodeToString()
            assertTrue(navHtml.contains("Sumário"))
            assertTrue(navHtml.contains("Nota da editora."))
            assertTrue(navHtml.contains(".bc-bilingual-trans"))
        }
    }

    @Test
    fun bilingualDefaultConfigPreservesLegacyBelowLayoutAndCss() {
        val originalFile = tmp.newFile("bilingual_default_orig.epub")
        val outputFile = tmp.newFile("bilingual_default_out.epub")
        createSyntheticEpub(originalFile, byteArrayOf(1, 2, 3), "p { color: black; }")

        val report = EpubExporter.exportPtBr(
            originalFile = originalFile,
            outputFile = outputFile,
            translatedByBlockId = mapOf(
                "0:0" to "Capítulo Um",
                "0:1" to "Era uma noite escura e tempestuosa.",
            ),
            mode = EpubExportMode.BILINGUAL,
        )
        assertTrue(report.issues.toString(), report.valid)

        Epub.open(outputFile).use { exported ->
            val c1Doc = Jsoup.parse(exported.readEntry("OEBPS/text/c1.xhtml")!!.decodeToString(), "", Parser.xmlParser())
            val h1 = c1Doc.selectFirst("h1")!!
            val next = h1.nextElementSibling()!!
            assertEquals("p", next.normalName())
            assertTrue(next.hasClass("bc-bilingual-trans"))
            assertEquals("Capítulo Um", next.text())
            assertFalse("Default config must not add original helper class", h1.hasClass("bc-bilingual-orig"))

            val styleText = c1Doc.selectFirst("head style[type=text/css]")!!.text()
            assertEquals(
                ".bc-bilingual-trans { color: inherit; opacity: 0.82; } p.bc-bilingual-trans { margin-top: 0.25em; margin-bottom: 0.85em; padding-left: 0.65em; border-left: 2px solid #888888; }",
                styleText,
            )
        }
    }

    @Test
    fun bilingualAbovePlacementOrdersSiblingsAndInlineTagsBeforeOriginal() {
        val originalFile = tmp.newFile("bilingual_above_orig.epub")
        val outputFile = tmp.newFile("bilingual_above_out.epub")
        createSyntheticEpub(originalFile, byteArrayOf(1, 2, 3), "p { color: black; }")
        val withListFile = tmp.newFile("bilingual_above_list.epub")
        repackEpub(originalFile, withListFile) { entries ->
            entries["OEBPS/text/c1.xhtml"] = """
                <html xmlns="http://www.w3.org/1999/xhtml"><head><title>C1</title></head><body>
                <h1>Chapter One</h1>
                <p>It was a dark night.</p>
                <ul><li>First item</li></ul>
                </body></html>
            """.trimIndent().toByteArray()
        }

        val style = BilingualStyleConfig(
            placement = BilingualPlacement.ABOVE,
            preset = BilingualStylePreset.ITALIC_SUBTLE,
            originalColorHex = "#1F2937",
            translatedColorHex = "#1D4ED8",
            customCss = "letter-spacing: 0.02em;",
        )
        val report = EpubExporter.exportPtBr(
            originalFile = withListFile,
            outputFile = outputFile,
            translatedByBlockId = mapOf(
                "0:0" to "Capítulo Um",
                "0:1" to "Era uma noite escura.",
                "0:2" to "Primeiro item",
            ),
            mode = EpubExportMode.BILINGUAL,
            bilingualStyle = style,
        )
        assertTrue(report.issues.toString(), report.valid)

        Epub.open(outputFile).use { exported ->
            val c1Doc = Jsoup.parse(exported.readEntry("OEBPS/text/c1.xhtml")!!.decodeToString(), "", Parser.xmlParser())
            val h1 = c1Doc.selectFirst("h1")!!
            val prevOfH1 = h1.previousElementSibling()!!
            assertEquals("p", prevOfH1.normalName())
            assertTrue(prevOfH1.hasClass("bc-bilingual-trans"))
            assertEquals("Capítulo Um", prevOfH1.text())
            assertTrue(h1.hasClass("bc-bilingual-orig"))

            val pOrig = c1Doc.select("p").first { it.text() == "It was a dark night." }
            val prevOfP = pOrig.previousElementSibling()!!
            assertTrue(prevOfP.hasClass("bc-bilingual-trans"))
            assertEquals("Era uma noite escura.", prevOfP.text())
            assertTrue(pOrig.hasClass("bc-bilingual-orig"))

            // Inline bilingual tag <li> must place translated span + <br/> before original span.
            val li = c1Doc.selectFirst("li")!!
            val liChildren = li.children()
            assertEquals(3, liChildren.size)
            assertEquals("span", liChildren[0].normalName())
            assertTrue(liChildren[0].hasClass("bc-bilingual-trans"))
            assertEquals("Primeiro item", liChildren[0].text())
            assertEquals("br", liChildren[1].normalName())
            assertEquals("span", liChildren[2].normalName())
            assertTrue(liChildren[2].hasClass("bc-bilingual-orig"))
            assertEquals("First item", liChildren[2].text())

            val styles = c1Doc.select("head style[type=text/css]")
            assertEquals(1, styles.size)
            val css = styles[0].text()
            assertTrue(css.contains(".bc-bilingual-orig { color: #1F2937; }"))
            assertTrue(css.contains("color: #1D4ED8;"))
            assertTrue(css.contains("font-style: italic;"))
            assertTrue(css.contains("letter-spacing: 0.02em;"))
            assertTrue(css.contains("margin-top: 0.85em; margin-bottom: 0.25em;"))
        }
    }

    @Test
    fun bilingualCustomCssSanitizesHtmlTagsAndUnsafeConstructsWithoutDuplicatingStyleBlocks() {
        val originalFile = tmp.newFile("bilingual_unsafe_orig.epub")
        val outputFile = tmp.newFile("bilingual_unsafe_out.epub")
        createSyntheticEpub(originalFile, byteArrayOf(1, 2, 3), "p { color: black; }")
        val withExistingStyle = tmp.newFile("bilingual_existing_style.epub")
        repackEpub(originalFile, withExistingStyle) { entries ->
            entries["OEBPS/text/c2.xhtml"] = """
                <html xmlns="http://www.w3.org/1999/xhtml"><head><style type="text/css">.bc-bilingual-trans { color: green; }</style></head><body>
                <h1>Chapter Two</h1><p>Morning came.</p>
                </body></html>
            """.trimIndent().toByteArray()
        }

        val unsafeCss = "font-style: italic; </style><script>alert(1)</script>; } body { font-size: 99px; }; @import url(evil.css); background: url(http://x); letter-spacing: 0.03em;"
        val sanitized = BilingualStyleCss.sanitizeCustomCss(unsafeCss)
        assertEquals("font-style: italic; letter-spacing: 0.03em;", sanitized)
        assertNotNull(BilingualStyleCss.validateCustomCss(unsafeCss))
        assertNull(BilingualStyleCss.validateCustomCss("font-style: italic; letter-spacing: 0.03em;"))

        val report = EpubExporter.exportPtBr(
            originalFile = withExistingStyle,
            outputFile = outputFile,
            translatedByBlockId = mapOf(
                "0:0" to "Capítulo Um",
                "1:0" to "Capítulo Dois",
            ),
            mode = EpubExportMode.BILINGUAL,
            bilingualStyle = BilingualStyleConfig(
                preset = BilingualStylePreset.MINIMAL,
                customCss = unsafeCss,
            ),
        )
        assertTrue(report.issues.toString(), report.valid)

        Epub.open(outputFile).use { exported ->
            val c1Raw = exported.readEntry("OEBPS/text/c1.xhtml")!!.decodeToString()
            assertFalse(c1Raw.contains("<script>"))
            assertFalse(c1Raw.contains("font-size: 99px"))
            assertFalse(c1Raw.contains("@import"))
            val c1Doc = Jsoup.parse(c1Raw, "", Parser.xmlParser())
            assertEquals(1, c1Doc.select("head style[type=text/css]").size)
            val c1Css = c1Doc.selectFirst("head style[type=text/css]")!!.text()
            assertTrue(c1Css.contains("font-style: italic;"))
            assertTrue(c1Css.contains("letter-spacing: 0.03em;"))

            // c2 already had a .bc-bilingual-trans <style> block — must not duplicate it.
            val c2Doc = Jsoup.parse(exported.readEntry("OEBPS/text/c2.xhtml")!!.decodeToString(), "", Parser.xmlParser())
            assertEquals(1, c2Doc.select("head style[type=text/css]").size)
        }
    }

    @Test
    fun singlePassValidationRejectsEmptiedChapterInjectedBlocksAndDetectsRemovedTocAnchor() {
        val original = File(tmp.root, "edge_orig.epub")
        createSyntheticEpub(original, byteArrayOf(1, 2, 3), "body { margin: 0; }")

        // 1. Injected nested block tags (<p>Parte A</p><p>Parte B</p>) fail and never publish outputFile
        val nestedOut = File(tmp.root, "edge_nested_out.epub")
        val nestedReport = EpubExporter.exportPtBrFromChunks(
            original,
            nestedOut,
            listOf(ChunkTranslationInput(0, 0, 0, 1, "<p>Parte A</p><p>Parte B</p>")),
        )
        assertFalse("Injected nested blocks must fail validation", nestedReport.valid)
        assertTrue(nestedReport.issues.any { it.contains("divergiu na contagem de blocos") })
        assertFalse("Invalid export must not publish outputFile", nestedOut.exists())

        // 2. Emptied chapter (all blocks replaced with empty inline markup) fails and never publishes outputFile
        val emptyOut = File(tmp.root, "edge_empty_out.epub")
        val emptyReport = EpubExporter.exportPtBr(
            original,
            emptyOut,
            mapOf("1:0" to "<span>   </span>", "1:1" to "<!-- vazio -->"),
        )
        assertFalse("Emptied chapter must fail validation", emptyReport.valid)
        assertTrue(emptyReport.issues.any { it.contains("ficou inesperadamente vazio após exportação") })
        assertFalse("Emptied-chapter export must not publish outputFile", emptyOut.exists())

        // 3. Translation that drops a TOC-referenced inline anchor id triggers TOC repair identically to Pass 2
        val anchoredOrig = tmp.newFile("edge_removed_anchor_orig.epub")
        val anchoredOut = tmp.newFile("edge_removed_anchor_out.epub")
        repackEpub(original, anchoredOrig) { entries ->
            entries["OEBPS/text/c1.xhtml"] = """<html xmlns="http://www.w3.org/1999/xhtml"><body><p><span id="dropme">Intro text</span></p></body></html>""".toByteArray()
            entries["OEBPS/toc.ncx"] = """
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/">
                    <navMap>
                        <navPoint id="p1"><navLabel><text>Intro</text></navLabel><content src="text/c1.xhtml#dropme"/></navPoint>
                        <navPoint id="p2"><navLabel><text>Capítulo 2</text></navLabel><content src="text/c2.xhtml"/></navPoint>
                        <navPoint id="p3"><navLabel><text>Capítulo 3</text></navLabel><content src="text/c3.xhtml"/></navPoint>
                    </navMap>
                </ncx>
            """.trimIndent().toByteArray()
        }
        val anchorReport = EpubExporter.exportPtBr(anchoredOrig, anchoredOut, mapOf("0:0" to "Texto introdutório"))
        assertTrue("Repaired TOC export should succeed: ${anchorReport.issues}", anchorReport.valid)
        assertTrue(
            "Removing TOC-referenced inline anchor must trigger TOC repair warning: ${anchorReport.warnings}",
            anchorReport.warnings.any { it.contains("Índice") || it.contains("sem âncora") },
        )
    }

    private fun createSideBySideFixture(prefix: String): Pair<File, Map<String, String>> {
        val originalFile = tmp.newFile("${prefix}_orig.epub")
        createSyntheticEpub(originalFile, byteArrayOf(1, 2, 3), "p { color: black; }")
        val sourceFile = tmp.newFile("${prefix}_src.epub")
        repackEpub(originalFile, sourceFile) { entries ->
            entries["OEBPS/text/c1.xhtml"] = """
                <html xmlns="http://www.w3.org/1999/xhtml"><head><title>C1</title></head><body>
                <h1 id="ch1">Chapter One</h1>
                <p id="p1">It was a dark night.</p>
                <ul><li>First item</li></ul>
                <table><tr><td>Cell one</td></tr></table>
                </body></html>
            """.trimIndent().toByteArray()
        }
        val translations = mapOf(
            "0:0" to "Capítulo Um",
            "0:1" to "Era uma noite escura.",
            "0:2" to "Primeiro item",
            "0:3" to "Célula um",
        )
        return sourceFile to translations
    }

    @Test
    fun bilingualSideBySideRightRendersTablesAnchorsGapCssAndInlineFallback() {
        val (sourceFile, translations) = createSideBySideFixture("bilingual_sbs_r")
        val rightOut = tmp.newFile("bilingual_sbs_right.epub")
        val rightReport = EpubExporter.exportPtBr(
            originalFile = sourceFile,
            outputFile = rightOut,
            translatedByBlockId = translations,
            mode = EpubExportMode.BILINGUAL,
            bilingualStyle = BilingualStyleConfig(
                placement = BilingualPlacement.RIGHT,
                preset = BilingualStylePreset.CLASSIC_BORDER,
                originalColorHex = "#1F2937",
                translatedColorHex = "#1D4ED8",
                columnGapPercent = 6,
            ),
        )
        assertTrue(rightReport.issues.toString(), rightReport.valid)

        Epub.open(rightOut).use { exported ->
            val raw = exported.readEntry("OEBPS/text/c1.xhtml")!!.decodeToString()
            assertFalse("Must not use obsolete valign attribute", raw.contains("valign="))
            val doc = Jsoup.parse(raw, "", Parser.xmlParser())

            val tables = doc.select("table.bc-bilingual-table")
            assertEquals("Expected two side-by-side tables (h1 and p)", 2, tables.size)

            val h1Cells = tables[0].select("tr > td")
            assertEquals(3, h1Cells.size)
            assertTrue(h1Cells[0].hasClass("bc-bilingual-col"))
            assertTrue(h1Cells[1].hasClass("bc-bilingual-gap"))
            assertTrue(h1Cells[1].text().isBlank())
            assertTrue(h1Cells[2].hasClass("bc-bilingual-col"))

            val origH1 = h1Cells[0].selectFirst("h1")!!
            assertEquals("ch1", origH1.id())
            assertEquals("Chapter One", origH1.text())
            assertTrue(origH1.hasClass("bc-bilingual-orig"))
            assertEquals("Capítulo Um", h1Cells[2].selectFirst("p.bc-bilingual-trans")!!.text())

            val pCells = tables[1].select("tr > td")
            assertEquals("p1", pCells[0].selectFirst("p")!!.id())
            assertEquals("It was a dark night.", pCells[0].selectFirst("p")!!.text())
            assertEquals("Era uma noite escura.", pCells[2].selectFirst("p.bc-bilingual-trans")!!.text())

            // Inline bilingual tags (li, td) must fall back to <br> + <span class="bc-bilingual-trans"> without nested tables.
            val li = doc.selectFirst("li")!!
            assertTrue("li must not contain nested bilingual table", li.select("table.bc-bilingual-table").isEmpty())
            assertNotNull(li.selectFirst("br"))
            assertEquals("Primeiro item", li.selectFirst("span.bc-bilingual-trans")!!.text())

            val sourceTd = doc.select("table:not(.bc-bilingual-table) td").first()!!
            assertTrue("td must not contain nested bilingual table", sourceTd.select("table.bc-bilingual-table").isEmpty())
            assertNotNull(sourceTd.selectFirst("br"))
            assertEquals("Célula um", sourceTd.selectFirst("span.bc-bilingual-trans")!!.text())

            val css = doc.selectFirst("head style[type=text/css]")!!.text()
            assertTrue(css.contains("p.bc-bilingual-trans { margin-top: 0; margin-bottom: 0;"))
            assertTrue(css.contains(".bc-bilingual-table { width: 100%; table-layout: fixed;"))
            assertTrue(css.contains(".bc-bilingual-col { width: 47%; vertical-align: top;"))
            assertTrue(css.contains(".bc-bilingual-gap { width: 6%;"))
        }
    }

    @Test
    fun bilingualSideBySideLeftPlacesTranslationInLeftColumn() {
        val (sourceFile, translations) = createSideBySideFixture("bilingual_sbs_l")
        val leftOut = tmp.newFile("bilingual_sbs_left.epub")
        val leftReport = EpubExporter.exportPtBr(
            originalFile = sourceFile,
            outputFile = leftOut,
            translatedByBlockId = translations,
            mode = EpubExportMode.BILINGUAL,
            bilingualStyle = BilingualStyleConfig(
                placement = BilingualPlacement.LEFT,
                preset = BilingualStylePreset.MINIMAL,
                columnGapPercent = 4,
            ),
        )
        assertTrue(leftReport.issues.toString(), leftReport.valid)

        Epub.open(leftOut).use { exported ->
            val doc = Jsoup.parse(exported.readEntry("OEBPS/text/c1.xhtml")!!.decodeToString(), "", Parser.xmlParser())
            val tables = doc.select("table.bc-bilingual-table")
            assertEquals(2, tables.size)

            val h1Cells = tables[0].select("tr > td")
            assertEquals("Capítulo Um", h1Cells[0].selectFirst("p.bc-bilingual-trans")!!.text())
            assertTrue(h1Cells[1].hasClass("bc-bilingual-gap"))
            val origH1 = h1Cells[2].selectFirst("h1")!!
            assertEquals("ch1", origH1.id())
            assertEquals("Chapter One", origH1.text())

            val css = doc.selectFirst("head style[type=text/css]")!!.text()
            assertTrue(css.contains(".bc-bilingual-col { width: 48%; vertical-align: top;"))
            assertTrue(css.contains(".bc-bilingual-gap { width: 4%;"))
        }
    }

    @Test
    fun bilingualColumnGapPercentClampsAndFormatsWidthsInCss() {
        val belowCss = BilingualStyleCss.buildCss(
            BilingualStyleConfig(placement = BilingualPlacement.BELOW, columnGapPercent = 8),
        )
        assertFalse("BELOW placement must not emit table CSS", belowCss.contains(".bc-bilingual-table"))

        val lowClamped = BilingualStyleCss.buildCss(
            BilingualStyleConfig(placement = BilingualPlacement.RIGHT, columnGapPercent = -10),
        )
        assertTrue(lowClamped.contains(".bc-bilingual-col { width: 50%;"))
        assertTrue(lowClamped.contains(".bc-bilingual-gap { width: 0%;"))

        val highClamped = BilingualStyleCss.buildCss(
            BilingualStyleConfig(placement = BilingualPlacement.LEFT, columnGapPercent = 99),
        )
        assertTrue(highClamped.contains(".bc-bilingual-col { width: 40%;"))
        assertTrue(highClamped.contains(".bc-bilingual-gap { width: 20%;"))

        val oddGap = BilingualStyleCss.buildCss(
            BilingualStyleConfig(placement = BilingualPlacement.RIGHT, columnGapPercent = 5),
        )
        assertTrue(oddGap.contains(".bc-bilingual-col { width: 47.5%;"))
        assertTrue(oddGap.contains(".bc-bilingual-gap { width: 5%;"))
    }
}

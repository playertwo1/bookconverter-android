package io.github.playertwo1.bookconverter.core

import io.github.playertwo1.bookconverter.core.epub.BilingualPlacement
import io.github.playertwo1.bookconverter.core.epub.BilingualStyleConfig
import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.epub.ChunkTranslationInput
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.EpubExportMode
import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.core.epub.EpubZipCompressionPolicy
import org.jsoup.Jsoup
import org.jsoup.nodes.Comment
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.jsoup.parser.Tag
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class EpubPerformanceAndStreamingExportTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val blockTags = setOf(
        "p", "div", "h1", "h2", "h3", "h4", "h5", "h6",
        "li", "blockquote", "dt", "dd", "figcaption", "td", "th",
    )

    private fun buildSyntheticEpub(
        file: File,
        chapters: List<Pair<String, String>>,
    ): File {
        val manifestItems = chapters.mapIndexed { i, (relPath, _) ->
            """<item id="c$i" href="$relPath" media-type="application/xhtml+xml"/>"""
        }.joinToString("\n")
        val spineRefs = chapters.indices.joinToString("\n") { i ->
            """<itemref idref="c$i"/>"""
        }
        val navItems = chapters.mapIndexed { i, (relPath, _) ->
            """<li><a href="$relPath">Chapter ${i + 1}</a></li>"""
        }.joinToString("\n")

        val opf = """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Synthetic Nested Book</dc:title>
                    <dc:language>en</dc:language>
                </metadata>
                <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    $manifestItems
                </manifest>
                <spine>
                    $spineRefs
                </spine>
            </package>
        """.trimIndent()

        val nav = """
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                <body><nav epub:type="toc"><ol>$navItems</ol></nav></body>
            </html>
        """.trimIndent()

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
            put(
                "META-INF/container.xml",
                """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray(),
            )
            put("OEBPS/content.opf", opf.toByteArray())
            put("OEBPS/nav.xhtml", nav.toByteArray())
            for ((relPath, html) in chapters) {
                put("OEBPS/$relPath", html.toByteArray())
            }
        }
        return file
    }

    private fun nestedChapterHtml(chapterIndex: Int, depth: Int, leafBlocks: Int): String {
        val sb = StringBuilder()
        sb.append("""<html xmlns="http://www.w3.org/1999/xhtml"><body>""")
        sb.append("<h1>Chapter ${chapterIndex + 1}</h1>")
        for (i in 0 until leafBlocks) {
            val wrappers = depth
            for (d in 0 until wrappers) {
                val tag = if (d % 3 == 0) "blockquote" else "div"
                sb.append("<$tag class=\"d$d\">")
            }
            sb.append("<p>Chapter $chapterIndex paragraph $i with <em>inline</em> formatting and sample prose text.</p>")
            for (d in wrappers - 1 downTo 0) {
                val tag = if (d % 3 == 0) "blockquote" else "div"
                sb.append("</$tag>")
            }
        }
        sb.append("</body></html>")
        return sb.toString()
    }

    @Test
    fun exportParsesUnmodifiedChaptersOnceAndModifiedChaptersAtMostTwice() {
        val chapters = (0 until 6).map { i ->
            "text/ch$i.xhtml" to """
                <html xmlns="http://www.w3.org/1999/xhtml"><body>
                    <h1>Chapter $i</h1>
                    <p>First paragraph of chapter $i.</p>
                    <p>Second paragraph of chapter $i.</p>
                </body></html>
            """.trimIndent()
        }
        val original = buildSyntheticEpub(tmp.newFile("parse_budget_orig.epub"), chapters)

        // Modify chapters 1 and 4; leave 0, 2, 3, 5 unmodified.
        val chunks = listOf(
            ChunkTranslationInput(
                spineIndex = 1,
                startBlockIndex = 0,
                endBlockIndex = 2,
                blockCount = 3,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Capítulo 1", "Primeiro parágrafo 1.", "Segundo parágrafo 1."),
                ),
            ),
            ChunkTranslationInput(
                spineIndex = 4,
                startBlockIndex = 1,
                endBlockIndex = 1,
                blockCount = 1,
                translatedText = "Primeiro parágrafo 4.",
            ),
        )
        val mapTranslations = mapOf("1:0" to "Capítulo 1", "4:1" to "Primeiro parágrafo 4.")

        val parseCounts = mutableMapOf<String, Int>()
        Epub.spineParseHook = { path -> parseCounts[path] = (parseCounts[path] ?: 0) + 1 }
        try {
            for (mode in listOf(EpubExportMode.MONOLINGUAL, EpubExportMode.BILINGUAL)) {
                val tag = mode.name.lowercase()

                // 1. exportPtBrFromChunks
                parseCounts.clear()
                val outFromChunks = tmp.newFile("parse_budget_chunks_$tag.epub")
                val chunkReport = EpubExporter.exportPtBrFromChunks(original, outFromChunks, chunks, mode = mode)
                assertTrue("Exportação ($mode) deve ser válida: ${chunkReport.issues}", chunkReport.valid)
                assertEquals(18, chunkReport.totalBlocks)
                assertEquals(4, chunkReport.translatedBlocks)
                assertEquals(14, chunkReport.untranslatedBlocks)
                assertEachChapterParsedOnce(chapters, parseCounts, "exportPtBrFromChunks/$mode")

                // 2. exportPtBr (map overload)
                parseCounts.clear()
                val outFromMap = tmp.newFile("parse_budget_map_$tag.epub")
                val mapReport = EpubExporter.exportPtBr(original, outFromMap, mapTranslations, mode = mode)
                assertTrue("Exportação por mapa ($mode) deve ser válida: ${mapReport.issues}", mapReport.valid)
                assertEachChapterParsedOnce(chapters, parseCounts, "exportPtBr/$mode")
            }
        } finally {
            Epub.spineParseHook = null
        }
    }

    private fun assertEachChapterParsedOnce(
        chapters: List<Pair<String, String>>,
        parseCounts: Map<String, Int>,
        label: String,
    ) {
        for ((relPath, _) in chapters) {
            val fullPath = "OEBPS/$relPath"
            val count = parseCounts[fullPath] ?: 0
            assertEquals("[$label] Chapter $fullPath must be parsed exactly once", 1, count)
        }
    }

    @Test
    fun blocksVerifyAndExportDoNotComputeSha256UnlessExplicitlyRead() {
        val chapters = listOf(
            "text/c0.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Alpha</p><p>Beta</p></body></html>""",
            "text/c1.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><body><div>Gamma</div></body></html>""",
        )
        val original = buildSyntheticEpub(tmp.newFile("lazy_sha_orig.epub"), chapters)
        val output = tmp.newFile("lazy_sha_out.epub")

        var shaCalls = 0
        Epub.sha256Hook = { shaCalls++ }
        try {
            val firstBlocks = Epub.open(original).use { book ->
                val v = book.verify()
                assertEquals(3, v.blocks)
                book.blocks()
            }
            val secondBlocks = Epub.open(original).use { it.blocks() }
            assertEquals(firstBlocks, secondBlocks)
            assertEquals(firstBlocks.hashCode(), secondBlocks.hashCode())

            val report = EpubExporter.exportPtBrFromChunks(
                original,
                output,
                listOf(ChunkTranslationInput(0, 0, 0, 1, "Alfa")),
            )
            assertTrue(report.valid)
            assertEquals("Production blocks/verify/export/equals must not invoke sha256", 0, shaCalls)

            // Explicit access computes once and caches
            val h1 = firstBlocks[0].sha256
            val h2 = firstBlocks[0].sha256
            assertEquals(h1, h2)
            assertEquals("Explicit sha256 read should hash exactly once", 1, shaCalls)

            // 5-arg constructor preserves custom sha256 without invoking Epub.sha256
            val custom = Block(0, 0, "<p>Alpha</p>", "Alpha", "custom-hash")
            assertEquals("custom-hash", custom.sha256)
            assertEquals(1, shaCalls)
            assertNotEquals(firstBlocks[0], custom)

            // copy preserves explicit sha256 when text unchanged, and recomputes lazily when text changes
            val copiedSameText = custom.copy(html = "<p class=\"x\">Alpha</p>")
            assertEquals("custom-hash", copiedSameText.sha256)
            assertEquals(1, shaCalls)

            val copiedNewText = custom.copy(text = "Delta")
            assertEquals(1, shaCalls) // still lazy before reading
            val deltaHash = copiedNewText.sha256
            assertEquals(2, shaCalls)
            assertNotEquals("custom-hash", deltaHash)
        } finally {
            Epub.sha256Hook = null
        }
    }

    @Test
    fun linearDomScanMatchesLegacyLeafSelectionAndDocumentOrder() {
        val trickyHtml = """
            <html xmlns="http://www.w3.org/1999/xhtml">
            <body>
                <div>Direct leaf div text</div>
                <div>Container with empty child <p>   </p> and stray text</div>
                <blockquote>
                    <div>
                        <p>Nested <em>inline</em> paragraph</p>
                        <p>   </p>
                    </div>
                    <div>Second leaf div inside blockquote</div>
                </blockquote>
                <ul>
                    <li>First list item</li>
                    <li><p>Paragraph inside list item</p></li>
                </ul>
                <table>
                    <tr><th>Header cell</th><td>Data cell</td></tr>
                </table>
                <dl><dt>Term</dt><dd>Definition</dd></dl>
                <figure><figcaption>Caption text</figcaption></figure>
                <h2>Heading 2</h2>
            </body>
            </html>
        """.trimIndent()

        val epubFile = buildSyntheticEpub(
            tmp.newFile("dom_parity.epub"),
            listOf("text/ch0.xhtml" to trickyHtml),
        )
        val actualBlocks = Epub.open(epubFile).use { it.blocks() }

        // Legacy reference implementation from before linear traversal
        val doc = Jsoup.parse(trickyHtml, "", Parser.xmlParser())
        val body = doc.allElements.first { it.normalName().substringAfter(':') == "body" }
        val expectedBlocks = body.allElements
            .filter { el ->
                el.normalName() in blockTags &&
                    el.allElements.drop(1).none { it.normalName() in blockTags } &&
                    el.text().isNotBlank()
            }
            .mapIndexed { i, el -> Triple("0:$i", el.html(), el.text()) }

        assertEquals(expectedBlocks.size, actualBlocks.size)
        assertEquals(expectedBlocks, actualBlocks.map { Triple(it.id, it.html, it.text) })
    }

    @Test
    fun exportPtBrFromChunksMatchesBuildBlockMapPlusExportAndDetectsInvalidInjectedBlocks() {
        val chapters = listOf(
            "text/c0.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Title</h1><p>One</p><p>Two</p></body></html>""",
            "text/c1.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Three</p><p>Four</p></body></html>""",
        )
        val original = buildSyntheticEpub(tmp.newFile("parity_orig.epub"), chapters)
        val outSinglePass = tmp.newFile("parity_single.epub")
        val outTwoStep = tmp.newFile("parity_twostep.epub")

        val chunks = listOf(
            // Valid chunk
            ChunkTranslationInput(0, 0, 1, 2, EpubExporter.encodeEditedBlocks(listOf("Título", "Um"))),
            // Overlapping chunk resetting block 0:1 to blank (must fall back to original "One")
            ChunkTranslationInput(0, 1, 1, 1, "   "),
            // Out-of-range block index (ignored)
            ChunkTranslationInput(1, 1, 2, 2, EpubExporter.encodeEditedBlocks(listOf("Quatro", "Fora"))),
            // Invalid spine index (ignored)
            ChunkTranslationInput(99, 0, 0, 1, "Inexistente"),
            // Unparsable chunk (ignored)
            ChunkTranslationInput(1, 0, 1, 2, "sem marcadores"),
        )

        val blockMap = EpubExporter.buildBlockMapFromChunks(original, chunks)
        val twoStepReport = EpubExporter.exportPtBr(original, outTwoStep, blockMap)
        val singlePassReport = EpubExporter.exportPtBrFromChunks(original, outSinglePass, chunks)

        assertEquals(twoStepReport, singlePassReport)
        assertTrue(singlePassReport.valid)
        assertEquals(
            Epub.open(outTwoStep).use { it.blocks().map { b -> b.id to b.text } },
            Epub.open(outSinglePass).use { it.blocks().map { b -> b.id to b.text } },
        )

        // Validation must still reject translated HTML that injects nested BLOCK_TAGS
        val badOut = tmp.newFile("parity_bad.epub")
        val badReport = EpubExporter.exportPtBrFromChunks(
            original,
            badOut,
            listOf(ChunkTranslationInput(0, 1, 1, 1, "<p>Parte A</p><p>Parte B</p>")),
        )
        assertFalse("Injected nested <p> tags must fail validation", badReport.valid)
        assertTrue(badReport.issues.any { it.contains("divergiu na contagem de blocos") })
    }

    @Test
    fun benchmarkNestedMultiChapterImportAndExportSpeedup() {
        // 12 chapters, nesting depth 24, 50 leaf paragraphs per chapter (612 total leaf blocks).
        // 3 chapters modified, 9 unmodified — representative of partial or full nested EPUBs.
        val chapterCount = 12
        val chapters = (0 until chapterCount).map { i ->
            "text/ch$i.xhtml" to nestedChapterHtml(chapterIndex = i, depth = 24, leafBlocks = 50)
        }
        val original = buildSyntheticEpub(tmp.newFile("bench_nested.epub"), chapters)
        val chunks = listOf(0, 4, 8).map { spineIdx ->
            ChunkTranslationInput(
                spineIndex = spineIdx,
                startBlockIndex = 0,
                endBlockIndex = 2,
                blockCount = 3,
                translatedText = EpubExporter.encodeEditedBlocks(
                    listOf("Capítulo ${spineIdx + 1}", "Parágrafo traduzido A.", "Parágrafo traduzido B."),
                ),
            )
        }

        // Legacy quadratic leaf block extraction + eager SHA-256 (pre-optimization reference)
        fun legacyBlocksOf(book: Epub): List<Block> = book.spine.indices.flatMap { spineIdx ->
            val bytes = book.readEntry(book.spine[spineIdx])!!
            val doc = Jsoup.parse(String(bytes, Charsets.UTF_8), "", Parser.xmlParser())
            val body = doc.allElements.firstOrNull { it.normalName().substringAfter(':') == "body" }
                ?: return@flatMap emptyList()
            body.allElements
                .filter { el ->
                    el.normalName() in blockTags &&
                        el.allElements.drop(1).none { it.normalName() in blockTags } &&
                        el.text().isNotBlank()
                }
                .mapIndexed { i, el -> Block(spineIdx, i, el.html(), el.text(), Epub.sha256(el.text())) }
        }

        fun legacyVerify(file: File): Int = Epub.open(file).use { book ->
            var count = 0
            for (spineIdx in book.spine.indices) {
                val bytes = book.readEntry(book.spine[spineIdx])!!
                val doc = Jsoup.parse(String(bytes, Charsets.UTF_8), "", Parser.xmlParser())
                val body = doc.allElements.firstOrNull { it.normalName().substringAfter(':') == "body" }
                body?.text()?.length
                val blocks = body?.allElements?.filter { el ->
                    el.normalName() in blockTags &&
                        el.allElements.drop(1).none { it.normalName() in blockTags } &&
                        el.text().isNotBlank()
                }?.mapIndexed { i, el -> Block(spineIdx, i, el.html(), el.text(), Epub.sha256(el.text())) }
                    .orEmpty()
                count += blocks.size
            }
            count
        }

        fun legacyFourPassExport(origFile: File, outFile: File): Int {
            // Pass 1: buildBlockMapFromChunks (open #1 + legacy blocks)
            val blockMap = Epub.open(origFile).use { book ->
                val validIds = legacyBlocksOf(book).map { it.id }.toSet()
                val map = LinkedHashMap<String, String>()
                for (c in chunks) {
                    val decoded = EpubExporter.decodeChunkBlocks(c.translatedText, c.blockCount) ?: continue
                    for (offset in 0 until c.blockCount) {
                        val id = "${c.spineIndex}:${c.startBlockIndex + offset}"
                        if (id in validIds) map[id] = decoded[offset]
                    }
                }
                map
            }
            // Pass 2 + 3: open #2 + legacy blocks + rewriteToFile
            Epub.open(origFile).use { book ->
                legacyBlocksOf(book)
                book.rewriteToFile(outFile) { b -> blockMap[b.id]?.takeIf { it.isNotBlank() } }
            }
            // Pass 4: open staged + legacy blocks
            return Epub.open(outFile).use { exported -> legacyBlocksOf(exported).size }
        }

        // Warmup JVM JIT
        val warmupOut = tmp.newFile("bench_warmup.epub")
        legacyVerify(original)
        Epub.open(original).use { it.verify() }
        legacyFourPassExport(original, warmupOut)
        assertTrue(EpubExporter.exportPtBrFromChunks(original, warmupOut, chunks).valid)

        // Measure import (verify) and export using median of paired runs to avoid single-run GC/CI jitter
        val runs = 5
        val legacyVerifySamples = LongArray(runs)
        val newVerifySamples = LongArray(runs)
        val legacyExportSamples = LongArray(runs)
        val newExportSamples = LongArray(runs)

        for (r in 0 until runs) {
            val t0 = System.nanoTime()
            val legacyCount = legacyVerify(original)
            legacyVerifySamples[r] = System.nanoTime() - t0

            val t1 = System.nanoTime()
            val newCount = Epub.open(original).use { it.verify().blocks }
            newVerifySamples[r] = System.nanoTime() - t1
            assertEquals(legacyCount, newCount)

            val outLegacy = tmp.newFile("bench_legacy_$r.epub")
            val t2 = System.nanoTime()
            val legacyExportCount = legacyFourPassExport(original, outLegacy)
            legacyExportSamples[r] = System.nanoTime() - t2

            val outNew = tmp.newFile("bench_new_$r.epub")
            val t3 = System.nanoTime()
            val report = EpubExporter.exportPtBrFromChunks(original, outNew, chunks)
            newExportSamples[r] = System.nanoTime() - t3
            assertTrue(report.valid)
            assertEquals(legacyExportCount, report.totalBlocks)
        }

        val verifyBeforeMs = legacyVerifySamples.sorted()[runs / 2] / 1_000_000.0
        val verifyAfterMs = newVerifySamples.sorted()[runs / 2] / 1_000_000.0
        val verifySpeedup = verifyBeforeMs / verifyAfterMs

        val exportBeforeMs = legacyExportSamples.sorted()[runs / 2] / 1_000_000.0
        val exportAfterMs = newExportSamples.sorted()[runs / 2] / 1_000_000.0
        val exportSpeedup = exportBeforeMs / exportAfterMs

        println(
            "BENCHMARK verify (12ch x depth=24 x 50p): before=${"%.1f".format(verifyBeforeMs)}ms, " +
                "after=${"%.1f".format(verifyAfterMs)}ms, speedup=${"%.2f".format(verifySpeedup)}x",
        )
        println(
            "BENCHMARK exportPtBrFromChunks (12ch, 3 modified): before=${"%.1f".format(exportBeforeMs)}ms, " +
                "after=${"%.1f".format(exportAfterMs)}ms, speedup=${"%.2f".format(exportSpeedup)}x",
        )

        assertTrue(
            "Expected verify() speedup > 1.5x (before=${verifyBeforeMs}ms, after=${verifyAfterMs}ms)",
            verifySpeedup > 1.5,
        )
        assertTrue(
            "Expected exportPtBrFromChunks() speedup > 2.0x (before=${exportBeforeMs}ms, after=${exportAfterMs}ms)",
            exportSpeedup > 2.0,
        )
    }

    @Test
    fun bilingualBatchedSiblingInsertionPreservesWhitespaceCommentsAndSpeedsUpLargeChapter() {
        val paragraphCount = 15_000
        val inlineTags = setOf("li", "td", "th", "dt", "dd", "figcaption")

        val chapterHtml = buildString(paragraphCount * 96) {
            append("""<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Large</title></head><body>""")
            append("\n  <!-- chapter start -->\n  ")
            for (i in 0 until paragraphCount) {
                if (i % 500 == 0) {
                    append("<!-- marker $i -->\n  ")
                }
                append("<p>Original paragraph $i with <em>inline</em> text.</p>\n  ")
            }
            append("<section>\n    <!-- nested section -->\n    <p>Nested paragraph A.</p>\n    <p>Nested paragraph B.</p>\n  </section>\n  ")
            append("<ul>\n    <li>Inline list item</li>\n  </ul>\n  ")
            append("<!-- chapter end -->\n</body></html>")
        }

        val original = buildSyntheticEpub(
            tmp.newFile("bilingual_batch_orig.epub"),
            listOf("text/ch0.xhtml" to chapterHtml),
        )

        // Translate most of the 10,000 top-level <p> blocks (leaving every 100th untranslated),
        // plus both nested <p> blocks and the inline <li> block.
        val totalBlocks = paragraphCount + 3
        val translatedByIndex = HashMap<Int, String>(totalBlocks)
        val chunkInputs = ArrayList<ChunkTranslationInput>()
        val chunkSize = 50
        var start = 0
        while (start < totalBlocks) {
            val end = minOf(start + chunkSize - 1, totalBlocks - 1)
            val count = end - start + 1
            val blockTexts = (start..end).map { idx ->
                when {
                    idx < paragraphCount && idx % 100 == 0 -> "   " // intentionally untranslated
                    idx < paragraphCount -> "Parágrafo traduzido $idx com <em>ênfase</em>."
                    idx == paragraphCount -> "Parágrafo aninhado A."
                    idx == paragraphCount + 1 -> "Parágrafo aninhado B."
                    else -> "Item de lista inline."
                }.also { text ->
                    if (text.isNotBlank()) translatedByIndex[idx] = text
                }
            }
            chunkInputs.add(
                ChunkTranslationInput(
                    spineIndex = 0,
                    startBlockIndex = start,
                    endBlockIndex = end,
                    blockCount = count,
                    translatedText = EpubExporter.encodeEditedBlocks(blockTexts),
                ),
            )
            start = end + 1
        }

        // Legacy reference: pre-optimization per-block el.after(sibling) loop on the parsed chapter.
        fun legacyBilingualRewriteBodyHtml(epubFile: File): String {
            val rawHtml = Epub.open(epubFile).use { book ->
                String(book.readEntry("OEBPS/text/ch0.xhtml")!!, Charsets.UTF_8)
            }
            val doc = Jsoup.parse(rawHtml, "", Parser.xmlParser())
            val body = doc.allElements.first { it.normalName().substringAfter(':') == "body" }
            val leaves = body.allElements.filter { el ->
                el.normalName() in blockTags &&
                    el.allElements.drop(1).none { it.normalName() in blockTags } &&
                    el.text().isNotBlank()
            }
            leaves.forEachIndexed { idx, el ->
                val replacement = translatedByIndex[idx] ?: return@forEachIndexed
                if (el.normalName() in inlineTags) {
                    el.appendElement("br")
                    el.appendElement("span")
                        .attr("class", Epub.BILINGUAL_CLASS)
                        .attr("lang", Epub.BILINGUAL_LANG)
                        .html(replacement)
                } else {
                    val sibling = Element(Tag.valueOf("p"), "")
                        .attr("class", Epub.BILINGUAL_CLASS)
                        .attr("lang", Epub.BILINGUAL_LANG)
                    sibling.html(replacement)
                    el.after(sibling)
                }
            }
            doc.outputSettings().prettyPrint(false).syntax(Document.OutputSettings.Syntax.xml).charset(Charsets.UTF_8)
            return body.outerHtml()
        }

        // Warmup & full end-to-end correctness verification via EpubExporter.exportPtBrFromChunks
        val expectedBodyHtml = legacyBilingualRewriteBodyHtml(original)
        val outFile = tmp.newFile("bilingual_batch_out.epub")
        val report = EpubExporter.exportPtBrFromChunks(
            originalFile = original,
            outputFile = outFile,
            chunkTranslations = chunkInputs,
            mode = EpubExportMode.BILINGUAL,
        )

        assertTrue("Bilingual export should validate cleanly: ${report.issues}", report.valid)
        assertEquals(totalBlocks, report.totalBlocks)
        assertEquals(translatedByIndex.size, report.translatedBlocks)
        assertEquals(totalBlocks - translatedByIndex.size, report.untranslatedBlocks)

        val actualChapterHtml = Epub.open(outFile).use { exported ->
            String(exported.readEntry("OEBPS/text/ch0.xhtml")!!, Charsets.UTF_8)
        }
        val actualDoc = Jsoup.parse(actualChapterHtml, "", Parser.xmlParser())
        actualDoc.outputSettings().prettyPrint(false).syntax(Document.OutputSettings.Syntax.xml).charset(Charsets.UTF_8)
        val actualBody = actualDoc.allElements.first { it.normalName().substringAfter(':') == "body" }

        assertEquals(
            "Batched bilingual insertion must produce byte-identical DOM (including whitespace & comments) to el.after()",
            expectedBodyHtml,
            actualBody.outerHtml(),
        )

        // Explicitly confirm comments and whitespace text nodes survived in place
        val bodyComments = actualBody.childNodes().filterIsInstance<Comment>().map { it.data.trim() }
        assertTrue(bodyComments.contains("chapter start"))
        assertTrue(bodyComments.contains("marker 0"))
        assertTrue(bodyComments.contains("marker 5000"))
        assertTrue(bodyComments.contains("marker 9500"))
        assertTrue(bodyComments.contains("chapter end"))
        val whitespaceNodes = actualBody.childNodes().filterIsInstance<TextNode>().filter { it.wholeText.contains("\n") }
        assertTrue("Whitespace text nodes must be preserved", whitespaceNodes.size >= paragraphCount)

        // Benchmark before (legacy el.after rewrite) vs after (batched rewriteToFileWithStats).
        // Run two warmup passes of both implementations so JIT C2 compilation settles before timing.
        repeat(2) { w ->
            assertTrue(legacyBilingualRewriteBodyHtml(original).isNotEmpty())
            val warmupRewriteOut = tmp.newFile("bilingual_batch_warmup_rewrite_$w.epub")
            Epub.open(original).use { book ->
                book.rewriteToFileWithStats(warmupRewriteOut, EpubExportMode.BILINGUAL) { _, idx ->
                    translatedByIndex[idx]
                }
            }
        }

        val runs = 5
        val legacySamples = LongArray(runs)
        val batchedSamples = LongArray(runs)
        for (r in 0 until runs) {
            val t0 = System.nanoTime()
            val refHtml = legacyBilingualRewriteBodyHtml(original)
            legacySamples[r] = System.nanoTime() - t0
            assertTrue(refHtml.isNotEmpty())

            val runOut = tmp.newFile("bilingual_batch_bench_$r.epub")
            val t1 = System.nanoTime()
            val stats = Epub.open(original).use { book ->
                book.rewriteToFileWithStats(runOut, EpubExportMode.BILINGUAL) { _, idx ->
                    translatedByIndex[idx]
                }
            }
            batchedSamples[r] = System.nanoTime() - t1
            assertEquals(translatedByIndex.size, stats.replacedBlocks)
        }

        val beforeMs = legacySamples.sorted()[runs / 2] / 1_000_000.0
        val afterMs = batchedSamples.sorted()[runs / 2] / 1_000_000.0
        val speedup = beforeMs / afterMs

        println(
            "BENCHMARK bilingual sibling insertion ($paragraphCount <p> blocks): " +
                "before=${"%.1f".format(beforeMs)}ms, after=${"%.1f".format(afterMs)}ms, " +
                "speedup=${"%.2f".format(speedup)}x",
        )

        assertTrue(
            "Expected batched bilingual rewrite speedup > 1.25x over legacy el.after() " +
                "(before=${beforeMs}ms, after=${afterMs}ms)",
            speedup > 1.25,
        )
    }

    @Test
    fun bilingualIndividuallyWrappedParagraphsPreserveDomCommentsWhitespaceAndBothPlacements() {
        val wrappedCount = 3_000
        val original = buildSyntheticEpub(
            tmp.newFile("bilingual_wrapped_orig.epub"),
            listOf(
                "text/wrapped.xhtml" to buildWrappedBilingualChapterHtml(wrappedCount),
                "text/inline_only.xhtml" to INLINE_ONLY_CHAPTER_HTML,
                "text/untranslated.xhtml" to UNTRANSLATED_CHAPTER_HTML,
            ),
        )

        val ch0BlockCount = wrappedCount + 4
        val ch0Translated = HashMap<Int, String>(ch0BlockCount)
        val ch0Blocks = (0 until ch0BlockCount).map { idx ->
            when {
                idx < wrappedCount && idx % 200 == 0 -> "   "
                idx < wrappedCount -> "Parágrafo encapsulado $idx com <em>ênfase</em>."
                idx == wrappedCount -> "Parágrafo externo 1."
                idx == wrappedCount + 1 -> "Parágrafo interno."
                idx == wrappedCount + 2 -> "Parágrafo externo 2."
                else -> "Item inline encapsulado."
            }.also { if (it.isNotBlank()) ch0Translated[idx] = it }
        }
        val ch1Translated = mapOf(0 to "Item inline único 1.", 1 to "Item inline único 2.")
        val chunkInputs = listOf(
            ChunkTranslationInput(0, 0, ch0BlockCount - 1, ch0BlockCount, EpubExporter.encodeEditedBlocks(ch0Blocks)),
            ChunkTranslationInput(1, 0, 1, 2, EpubExporter.encodeEditedBlocks(listOf(ch1Translated[0]!!, ch1Translated[1]!!))),
        )

        for (placement in listOf(BilingualPlacement.BELOW, BilingualPlacement.ABOVE)) {
            val outFile = tmp.newFile("bilingual_wrapped_${placement.name.lowercase()}.epub")
            val report = EpubExporter.exportPtBrFromChunks(
                originalFile = original,
                outputFile = outFile,
                chunkTranslations = chunkInputs,
                mode = EpubExportMode.BILINGUAL,
                bilingualStyle = BilingualStyleConfig(placement = placement),
            )
            assertTrue("Export ($placement) should validate cleanly: ${report.issues}", report.valid)
            assertEquals(ch0BlockCount + 4, report.totalBlocks)
            assertEquals(ch0Translated.size + ch1Translated.size, report.translatedBlocks)
            assertWrappedBilingualOutput(original, outFile, ch0Translated, ch1Translated, placement, wrappedCount, blockTags)
        }
    }

    @Test fun compressionPolicyMatchesPrecompressedFormatsAndExcludesTextAndVectors() = verifyCompressionPolicyExtensions()

    @Test fun exportStoresUnmodifiedPrecompressedMediaAndDeflatesTextAndOverrides() = verifyExportStoresPrecompressedMedia(tmp)

    @Test fun benchmarkExportWithTwentyMiBIncompressibleMediaIsSignificantlyFaster() = runTwentyMiBMediaExportBenchmark(tmp)

    @Test
    fun benchmarkFullBookSinglePassDomValidationVsTwoPassReopen() {
        runFullBookSinglePassBenchmark(tmp)
    }
}

private fun verifyCompressionPolicyExtensions() {
    val shouldStore = listOf(
        "OEBPS/images/cover.jpg",
        "OEBPS/images/COVER.JPEG",
        "OEBPS/images/plate.png",
        "OEBPS/images/anim.gif",
        "OEBPS/images/hero.webp",
        "OEBPS/images/photo.avif",
        "OEBPS/fonts/body.woff",
        "OEBPS/fonts/BODY.WOFF2",
        "OEBPS/audio/ch1.mp3",
        "OEBPS/audio/ch2.m4a",
        "OEBPS/audio/ch3.aac",
        "OEBPS/audio/ch4.ogg",
        "OEBPS/audio/ch5.opus",
        "OEBPS/video/clip.mp4",
        "OEBPS/video/clip.webm",
        "OEBPS/audio/lossless.flac",
    )
    for (path in shouldStore) {
        assertTrue("Expected STORED policy for $path", EpubZipCompressionPolicy.shouldStoreUncompressed(path))
    }

    val shouldDeflate = listOf(
        "OEBPS/text/ch0.xhtml",
        "OEBPS/text/ch0.html",
        "META-INF/container.xml",
        "OEBPS/content.opf",
        "OEBPS/toc.ncx",
        "OEBPS/styles/main.css",
        "OEBPS/images/diagram.svg",
        "OEBPS/fonts/serif.ttf",
        "OEBPS/fonts/sans.otf",
        "OEBPS/dir.jpg/readme",
        "OEBPS/images/.jpg",
        "OEBPS/images/trailing.",
    )
    for (path in shouldDeflate) {
        assertFalse("Expected DEFLATED policy for $path", EpubZipCompressionPolicy.shouldStoreUncompressed(path))
    }
}

private fun verifyExportStoresPrecompressedMedia(tmp: TemporaryFolder) {
    val rng = Random(42L)
    val mediaAssets = linkedMapOf(
        "images/cover.jpg" to ByteArray(8_192).also(rng::nextBytes),
        "images/figure.png" to ByteArray(6_144).also(rng::nextBytes),
        "images/banner.webp" to ByteArray(4_096).also(rng::nextBytes),
        "fonts/book.woff2" to ByteArray(4_096).also(rng::nextBytes),
    )
    val cssBytes = "body { margin: 1em; font-family: serif; }".toByteArray(Charsets.UTF_8)
    val storedNoteBytes = "Pre-stored note payload".toByteArray(Charsets.UTF_8)

    val original = buildSyntheticMediaEpub(
        file = tmp.newFile("media_policy_orig.epub"),
        chapters = listOf(
            "text/ch0.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Chapter 1</h1><p>Original text.</p></body></html>""",
            "text/ch1.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Chapter 2</h1><p>Untouched chapter.</p></body></html>""",
        ),
        extraEntries = buildList {
            for ((relPath, bytes) in mediaAssets) {
                add(Triple(relPath, bytes, false))
            }
            add(Triple("styles/main.css", cssBytes, false))
            add(Triple("meta/note.txt", storedNoteBytes, true))
        },
    )

    val outFile = tmp.newFile("media_policy_out.epub")
    val report = EpubExporter.exportPtBrFromChunks(
        originalFile = original,
        outputFile = outFile,
        chunkTranslations = listOf(
            ChunkTranslationInput(0, 0, 1, 2, EpubExporter.encodeEditedBlocks(listOf("Capítulo 1", "Texto traduzido."))),
        ),
    )
    assertTrue("Export should validate cleanly: ${report.issues}", report.valid)
    assertExportedMediaCompression(outFile, mediaAssets, cssBytes, storedNoteBytes)

    val memOutFile = tmp.newFile("media_policy_memory_out.epub")
    Epub.read(original.readBytes()).use { memBook ->
        memBook.rewriteToFileWithStats(memOutFile) { spineIndex, blockIndex ->
            if (spineIndex == 0 && blockIndex == 1) "Texto traduzido em memória." else null
        }
    }
    ZipFile(memOutFile).use { zip ->
        for ((relPath, expectedBytes) in mediaAssets) {
            val entry = zip.getEntry("OEBPS/$relPath")
            assertNotNull("Missing media entry OEBPS/$relPath", entry)
            assertEquals("Memory archive export should store OEBPS/$relPath uncompressed", ZipEntry.STORED, entry!!.method)
            assertArrayEquals(expectedBytes, zip.getInputStream(entry).use { it.readBytes() })
        }
        assertEquals(ZipEntry.DEFLATED, zip.getEntry("OEBPS/text/ch0.xhtml")!!.method)
        assertEquals(ZipEntry.DEFLATED, zip.getEntry("OEBPS/styles/main.css")!!.method)
    }
}

private fun runTwentyMiBMediaExportBenchmark(tmp: TemporaryFolder) {
    val rng = Random(20261225L)
    val oneMiB = 1024 * 1024
    val mediaEntries = buildList {
        repeat(10) { i ->
            add(Triple("images/photo_$i.jpg", ByteArray(oneMiB).also(rng::nextBytes), false))
        }
        repeat(10) { i ->
            add(Triple("images/plate_$i.png", ByteArray(oneMiB).also(rng::nextBytes), false))
        }
    }
    val chapters = (0 until 5).map { i ->
        "text/ch$i.xhtml" to
            """<html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Chapter ${i + 1}</h1><p>Paragraph A of chapter $i.</p><p>Paragraph B of chapter $i.</p></body></html>"""
    }
    val original = buildSyntheticMediaEpub(tmp.newFile("bench_20mib_orig.epub"), chapters, mediaEntries)
    val chunkTranslations = (0 until 5).map { i ->
        ChunkTranslationInput(
            spineIndex = i,
            startBlockIndex = 0,
            endBlockIndex = 2,
            blockCount = 3,
            translatedText = EpubExporter.encodeEditedBlocks(
                listOf("Capítulo ${i + 1}", "Parágrafo A do capítulo $i.", "Parágrafo B do capítulo $i."),
            ),
        )
    }

    // Warmup passes (2) so JIT C2 compilation settles before timing.
    repeat(2) { w ->
        writeDeflatedBaselineEpub(original, tmp.newFile("bench_20mib_warmup_before_$w.epub"))
        val report = EpubExporter.exportPtBrFromChunks(
            originalFile = original,
            outputFile = tmp.newFile("bench_20mib_warmup_after_$w.epub"),
            chunkTranslations = chunkTranslations,
        )
        assertTrue("Warmup export should validate: ${report.issues}", report.valid)
    }

    val runs = 5
    val beforeSamples = LongArray(runs)
    val afterSamples = LongArray(runs)
    for (r in 0 until runs) {
        val beforeOut = tmp.newFile("bench_20mib_before_$r.epub")
        val t0 = System.nanoTime()
        writeDeflatedBaselineEpub(original, beforeOut)
        beforeSamples[r] = System.nanoTime() - t0

        val afterOut = tmp.newFile("bench_20mib_after_$r.epub")
        val t1 = System.nanoTime()
        val report = EpubExporter.exportPtBrFromChunks(
            originalFile = original,
            outputFile = afterOut,
            chunkTranslations = chunkTranslations,
        )
        afterSamples[r] = System.nanoTime() - t1
        assertTrue("Timed export should validate: ${report.issues}", report.valid)
    }

    val beforeMs = beforeSamples.sorted()[runs / 2] / 1_000_000.0
    val afterMs = afterSamples.sorted()[runs / 2] / 1_000_000.0
    val speedup = beforeMs / afterMs

    println(
        "BENCHMARK export 20 MiB incompressible media: " +
            "beforeMs=${"%.1f".format(beforeMs)}, afterMs=${"%.1f".format(afterMs)}, " +
            "speedup=${"%.2f".format(speedup)}x",
    )

    assertTrue(
        "Expected STORED media export speedup > 1.5x over DEFLATED baseline " +
            "(beforeMs=${"%.1f".format(beforeMs)}, afterMs=${"%.1f".format(afterMs)}, speedup=${"%.2f".format(speedup)}x)",
        speedup > 1.5,
    )
}

private fun buildSyntheticMediaEpub(
    file: File,
    chapters: List<Pair<String, String>>,
    extraEntries: List<Triple<String, ByteArray, Boolean>>,
): File {
    val chapterManifest = chapters.mapIndexed { i, (relPath, _) ->
        """<item id="c$i" href="$relPath" media-type="application/xhtml+xml"/>"""
    }
    val extraManifest = extraEntries.mapIndexed { i, (relPath, _, _) ->
        val mediaType = when (relPath.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "woff2" -> "font/woff2"
            "css" -> "text/css"
            else -> "application/octet-stream"
        }
        """<item id="r$i" href="$relPath" media-type="$mediaType"/>"""
    }
    val spineRefs = chapters.indices.joinToString("\n") { i -> """<itemref idref="c$i"/>""" }
    val navItems = chapters.mapIndexed { i, (relPath, _) -> """<li><a href="$relPath">Chapter ${i + 1}</a></li>""" }.joinToString("\n")

    val opf = """
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
            <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>Synthetic Media Book</dc:title>
                <dc:language>en</dc:language>
            </metadata>
            <manifest>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                ${(chapterManifest + extraManifest).joinToString("\n")}
            </manifest>
            <spine>
                $spineRefs
            </spine>
        </package>
    """.trimIndent()

    val nav = """
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
            <body><nav epub:type="toc"><ol>$navItems</ol></nav></body>
        </html>
    """.trimIndent()

    ZipOutputStream(file.outputStream().buffered()).use { z ->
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
        put("mimetype", "application/epub+zip".toByteArray(Charsets.US_ASCII), stored = true)
        put(
            "META-INF/container.xml",
            """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray(),
        )
        put("OEBPS/content.opf", opf.toByteArray())
        put("OEBPS/nav.xhtml", nav.toByteArray())
        for ((relPath, html) in chapters) {
            put("OEBPS/$relPath", html.toByteArray())
        }
        for ((relPath, bytes, stored) in extraEntries) {
            put("OEBPS/$relPath", bytes, stored = stored)
        }
    }
    return file
}

private fun assertExportedMediaCompression(
    outFile: File,
    mediaAssets: Map<String, ByteArray>,
    cssBytes: ByteArray,
    storedNoteBytes: ByteArray,
) {
    ZipInputStream(outFile.inputStream().buffered()).use { zis ->
        val first = zis.nextEntry
        assertNotNull("First ZIP entry must not be null", first)
        assertEquals("mimetype", first!!.name)
        assertEquals(ZipEntry.STORED, first.method)
    }

    ZipFile(outFile).use { zip ->
        for ((relPath, expectedBytes) in mediaAssets) {
            val path = "OEBPS/$relPath"
            val entry = zip.getEntry(path)
            assertNotNull("Missing exported entry $path", entry)
            assertEquals("Expected $path to be ZipEntry.STORED", ZipEntry.STORED, entry!!.method)
            assertEquals(expectedBytes.size.toLong(), entry.size)
            assertEquals(CRC32().apply { update(expectedBytes) }.value, entry.crc)
            assertArrayEquals(expectedBytes, zip.getInputStream(entry).use { it.readBytes() })
        }

        val storedNoteEntry = zip.getEntry("OEBPS/meta/note.txt")!!
        assertEquals("Pre-existing STORED entry should stay STORED", ZipEntry.STORED, storedNoteEntry.method)
        assertArrayEquals(storedNoteBytes, zip.getInputStream(storedNoteEntry).use { it.readBytes() })

        for (deflatedPath in listOf("OEBPS/text/ch0.xhtml", "OEBPS/text/ch1.xhtml", "OEBPS/styles/main.css", "OEBPS/content.opf")) {
            val entry = zip.getEntry(deflatedPath)
            assertNotNull("Missing exported entry $deflatedPath", entry)
            assertEquals("Expected $deflatedPath to be ZipEntry.DEFLATED", ZipEntry.DEFLATED, entry!!.method)
        }
        assertArrayEquals(cssBytes, zip.getInputStream(zip.getEntry("OEBPS/styles/main.css")!!).use { it.readBytes() })
    }
}

private fun writeDeflatedBaselineEpub(source: File, target: File) {
    ZipFile(source).use { zipIn ->
        ZipOutputStream(target.outputStream().buffered()).use { zipOut ->
            writeBaselineMimetype(zipIn, zipOut)
            val entries = zipIn.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory || entry.name == "mimetype") continue
                zipOut.putNextEntry(ZipEntry(entry.name))
                zipIn.getInputStream(entry).use { input -> input.copyTo(zipOut, bufferSize = 64 * 1024) }
                zipOut.closeEntry()
            }
        }
    }
}

private fun writeBaselineMimetype(zipIn: ZipFile, zipOut: ZipOutputStream) {
    val mimetypeEntry = zipIn.getEntry("mimetype") ?: return
    val data = zipIn.getInputStream(mimetypeEntry).use { it.readBytes() }
    val crc = CRC32().apply { update(data) }.value
    val stored = ZipEntry("mimetype").apply {
        method = ZipEntry.STORED
        size = data.size.toLong()
        compressedSize = data.size.toLong()
        this.crc = crc
    }
    zipOut.putNextEntry(stored)
    zipOut.write(data)
    zipOut.closeEntry()
}

private fun runFullBookSinglePassBenchmark(tmp: TemporaryFolder) {
    val chapterCount = 20
    val sectionsPerChapter = 5
    val paragraphsPerSection = 16
    val blocksPerChapter = 1 + sectionsPerChapter * (1 + paragraphsPerSection)
    val original = buildAnchoredSyntheticEpub(
        file = tmp.newFile("bench_full_book_orig.epub"),
        chapterCount = chapterCount,
        sectionsPerChapter = sectionsPerChapter,
        paragraphsPerSection = paragraphsPerSection,
    )
    val chunks = buildFullBookChunks(chapterCount, blocksPerChapter)
    val decodedBySpine = decodeChunksBySpine(chunks)

    for (mode in listOf(EpubExportMode.MONOLINGUAL, EpubExportMode.BILINGUAL)) {
        val tag = mode.name.lowercase()
        assertSinglePassEliminatesPass2Reparses(
            original = original,
            tmp = tmp,
            tag = tag,
            mode = mode,
            chapterCount = chapterCount,
            chunks = chunks,
            decodedBySpine = decodedBySpine,
        )

        repeat(2) { w ->
            val warmBase = tmp.newFile("bench_2pass_warm_${tag}_$w.epub")
            val warmNew = tmp.newFile("bench_1pass_warm_${tag}_$w.epub")
            runTwoPassBaselineExport(original, warmBase, mode, decodedBySpine)
            assertTrue(EpubExporter.exportPtBrFromChunks(original, warmNew, chunks, mode = mode).valid)
        }

        val runs = 5
        val baselineSamples = LongArray(runs)
        val singlePassSamples = LongArray(runs)
        for (r in 0 until runs) {
            val outBase = tmp.newFile("bench_2pass_${tag}_$r.epub")
            val t0 = System.nanoTime()
            val baseTotal = runTwoPassBaselineExport(original, outBase, mode, decodedBySpine)
            baselineSamples[r] = System.nanoTime() - t0

            val outNew = tmp.newFile("bench_1pass_${tag}_$r.epub")
            val t1 = System.nanoTime()
            val report = EpubExporter.exportPtBrFromChunks(original, outNew, chunks, mode = mode)
            singlePassSamples[r] = System.nanoTime() - t1

            assertTrue("Single-pass ($mode) must validate cleanly: ${report.issues}", report.valid)
            assertEquals(baseTotal, report.totalBlocks)
        }

        val beforeMs = baselineSamples.sorted()[runs / 2] / 1_000_000.0
        val afterMs = singlePassSamples.sorted()[runs / 2] / 1_000_000.0
        val speedup = beforeMs / afterMs

        // Keep wall-clock timings as diagnostic output; shared CI runners have ~10-20ms jitter
        // over ~40ms runs, while the deterministic parse-count assertions above guard PR #143.
        println(
            "BENCHMARK full-book export ($mode, ${chapterCount}ch x $blocksPerChapter blocks + TOC fragments): " +
                "before=${"%.1f".format(beforeMs)}ms, after=${"%.1f".format(afterMs)}ms, " +
                "speedup=${"%.2f".format(speedup)}x",
        )
    }
}

private fun assertSinglePassEliminatesPass2Reparses(
    original: File,
    tmp: TemporaryFolder,
    tag: String,
    mode: EpubExportMode,
    chapterCount: Int,
    chunks: List<ChunkTranslationInput>,
    decodedBySpine: Map<Int, Map<Int, String>>,
) {
    var spineParses = 0
    var anchorParses = 0
    Epub.spineParseHook = { spineParses++ }
    Epub.anchorParseHook = { anchorParses++ }
    try {
        val baseOut = tmp.newFile("bench_2pass_contract_$tag.epub")
        val baseTotal = runTwoPassBaselineExport(original, baseOut, mode, decodedBySpine)
        val baselineSpineParses = spineParses
        val baselineAnchorParses = anchorParses

        spineParses = 0
        anchorParses = 0
        val singleOut = tmp.newFile("bench_1pass_contract_$tag.epub")
        val report = EpubExporter.exportPtBrFromChunks(original, singleOut, chunks, mode = mode)
        val singlePassSpineParses = spineParses
        val singlePassAnchorParses = anchorParses

        assertTrue("Single-pass ($mode) must validate cleanly: ${report.issues}", report.valid)
        assertEquals(baseTotal, report.totalBlocks)
        assertEquals(baseTotal, report.translatedBlocks)
        assertEquals(0, report.untranslatedBlocks)
        assertEquals(
            "Two-pass baseline ($mode) should parse every modified chapter twice (rewrite + reopen)",
            chapterCount * 2,
            baselineSpineParses,
        )
        assertEquals(
            "Two-pass baseline ($mode) should parse TOC chapter anchors three times " +
                "(original open + exported reopen + fresh anchorCache validation)",
            chapterCount * 3,
            baselineAnchorParses,
        )
        assertEquals(
            "Single-pass ($mode) must validate mutated DOM in pass 1 and avoid pass-2 spine reparses",
            chapterCount,
            singlePassSpineParses,
        )
        assertEquals(
            "Single-pass ($mode) must reuse pass-1 anchor cache in pass 2 without reparsing chapters",
            chapterCount,
            singlePassAnchorParses,
        )
    } finally {
        Epub.spineParseHook = null
        Epub.anchorParseHook = null
    }
}

private fun buildAnchoredSyntheticEpub(
    file: File,
    chapterCount: Int,
    sectionsPerChapter: Int,
    paragraphsPerSection: Int,
): File {
    val chapters = (0 until chapterCount).map { ch ->
        val html = buildString {
            append("""<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Chapter ${ch + 1}</title></head><body>""")
            append("<h1 id=\"ch$ch\">Chapter ${ch + 1}</h1>")
            for (s in 0 until sectionsPerChapter) {
                append("<h2 id=\"s$s\">Section ${s + 1} of Chapter ${ch + 1}</h2>")
                for (p in 0 until paragraphsPerSection) {
                    append("<p>Chapter $ch section $s paragraph $p with <em>inline</em> prose for realistic XML parsing load.</p>")
                }
            }
            append("</body></html>")
        }
        "text/ch$ch.xhtml" to html
    }
    val manifestItems = chapters.mapIndexed { i, (relPath, _) ->
        """<item id="c$i" href="$relPath" media-type="application/xhtml+xml"/>"""
    }.joinToString("\n")
    val spineRefs = chapters.indices.joinToString("\n") { i -> """<itemref idref="c$i"/>""" }
    val navItems = (0 until chapterCount).joinToString("\n") { ch ->
        val subItems = (0 until sectionsPerChapter).joinToString("") { s ->
            """<li><a href="text/ch$ch.xhtml#s$s">Section ${s + 1}</a></li>"""
        }
        """<li><a href="text/ch$ch.xhtml#ch$ch">Chapter ${ch + 1}</a><ol>$subItems</ol></li>"""
    }
    val opf = """
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
            <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>Full Book Benchmark</dc:title>
                <dc:language>en</dc:language>
            </metadata>
            <manifest>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                $manifestItems
            </manifest>
            <spine>$spineRefs</spine>
        </package>
    """.trimIndent()
    val nav = """
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
            <body><nav epub:type="toc"><ol>$navItems</ol></nav></body>
        </html>
    """.trimIndent()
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
        put(
            "META-INF/container.xml",
            """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""".toByteArray(),
        )
        put("OEBPS/content.opf", opf.toByteArray())
        put("OEBPS/nav.xhtml", nav.toByteArray())
        for ((relPath, html) in chapters) {
            put("OEBPS/$relPath", html.toByteArray())
        }
    }
    return file
}

private fun buildFullBookChunks(chapterCount: Int, blocksPerChapter: Int): List<ChunkTranslationInput> = (0 until chapterCount).map { ch ->
    val translated = (0 until blocksPerChapter).map { idx ->
        "Capítulo ${ch + 1} bloco traduzido $idx com <em>ênfase</em> em português."
    }
    ChunkTranslationInput(
        spineIndex = ch,
        startBlockIndex = 0,
        endBlockIndex = blocksPerChapter - 1,
        blockCount = blocksPerChapter,
        translatedText = EpubExporter.encodeEditedBlocks(translated),
    )
}

private fun decodeChunksBySpine(chunks: List<ChunkTranslationInput>): Map<Int, Map<Int, String>> {
    val decodedBySpine = HashMap<Int, HashMap<Int, String>>()
    for (chunk in chunks) {
        val blocks = EpubExporter.decodeChunkBlocks(chunk.translatedText, chunk.blockCount) ?: continue
        val spineMap = decodedBySpine.getOrPut(chunk.spineIndex) { HashMap() }
        for (offset in 0 until chunk.blockCount) {
            spineMap[chunk.startBlockIndex + offset] = blocks[offset]
        }
    }
    return decodedBySpine
}

/** Reproduces the pre-optimization 0bf30d3 two-pass reopen flow (Epub.open(staged) + countBlocksInSpine + fresh anchorCache). */
private fun runTwoPassBaselineExport(
    originalFile: File,
    outputFile: File,
    mode: EpubExportMode,
    decodedBySpine: Map<Int, Map<Int, String>>,
): Int {
    val stats = Epub.open(originalFile).use { orig ->
        orig.rewriteToFileWithStats(outputFile, mode) { spineIdx, blockIdx ->
            decodedBySpine[spineIdx]?.get(blockIdx)?.takeIf { it.isNotBlank() }
        }
    }
    Epub.open(outputFile).use { exported ->
        fun tocTargets(items: List<io.github.playertwo1.bookconverter.core.epub.TocEntry>): List<io.github.playertwo1.bookconverter.core.epub.TocEntry> = items.flatMap { listOf(it) + tocTargets(it.children) }
        val anchorCache = HashMap<String, Set<String>>()
        for (entry in tocTargets(exported.toc)) {
            assertTrue(exported.hasEntry(entry.path))
            if (entry.fragment != null) {
                assertTrue(exported.hasAnchor(entry.path, entry.fragment!!, anchorCache))
            }
        }
        for (i in exported.spine.indices) {
            val count = if (stats.modifiedSpineIndices[i]) {
                exported.countBlocksInSpine(i)
            } else {
                stats.blockCountsBySpine[i]
            }
            assertEquals(stats.expectedExportedBlockCountsBySpine[i], count)
        }
    }
    return stats.totalBlocks
}

private const val INLINE_ONLY_CHAPTER_HTML = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Inline</title></head><body>
  <!-- inline only -->
  <ul>
    <li>Only inline item 1.</li>
    <li>Only inline item 2.</li>
  </ul>
</body></html>"""

private const val UNTRANSLATED_CHAPTER_HTML = """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Untranslated</title></head><body>
  <!-- untranslated chapter -->
  <div><p>Untranslated paragraph 1.</p></div>
  <div><p>Untranslated paragraph 2.</p></div>
</body></html>"""

private fun buildWrappedBilingualChapterHtml(wrappedCount: Int): String = buildString(wrappedCount * 128) {
    append("""<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Wrapped</title></head><body>""")
    append("\n  <!-- wrapped start -->\n  ")
    for (i in 0 until wrappedCount) {
        append("""<div class="para-wrap">""")
        append("\n    ")
        if (i % 250 == 0) append("<!-- wrap marker $i -->\n    ")
        append("<p>Wrapped paragraph $i with <em>emphasis</em>.</p>\n  </div>\n  ")
    }
    append("""<div class="outer-wrap">""")
    append("\n    <!-- outer before -->\n    <p>Outer paragraph 1.</p>\n    ")
    append("""<div class="inner-wrap">""")
    append("\n      <!-- inner comment -->\n      <p>Inner paragraph.</p>\n    </div>\n    ")
    append("<p>Outer paragraph 2.</p>\n    <!-- outer after -->\n  </div>\n  ")
    append("<ul>\n    <li>Inline wrapped item.</li>\n  </ul>\n  <!-- wrapped end -->\n</body></html>")
}

private fun assertWrappedBilingualOutput(
    original: File,
    outFile: File,
    ch0Translated: Map<Int, String>,
    ch1Translated: Map<Int, String>,
    placement: BilingualPlacement,
    wrappedCount: Int,
    blockTags: Set<String>,
) {
    assertEquals(
        "Wrapped chapter DOM must match legacy insertion for $placement",
        legacyBilingualRewriteBodyHtml(original, "OEBPS/text/wrapped.xhtml", ch0Translated, placement, blockTags),
        readBodyOuterHtml(outFile, "OEBPS/text/wrapped.xhtml"),
    )
    assertEquals(
        "Inline-only chapter DOM must match legacy insertion for $placement",
        legacyBilingualRewriteBodyHtml(original, "OEBPS/text/inline_only.xhtml", ch1Translated, placement, blockTags),
        readBodyOuterHtml(outFile, "OEBPS/text/inline_only.xhtml"),
    )
    assertEquals(
        "Untranslated chapter DOM must remain unchanged for $placement",
        legacyBilingualRewriteBodyHtml(original, "OEBPS/text/untranslated.xhtml", emptyMap(), placement, blockTags),
        readBodyOuterHtml(outFile, "OEBPS/text/untranslated.xhtml"),
    )
    val wrappedBody = Jsoup.parse(readBodyOuterHtml(outFile, "OEBPS/text/wrapped.xhtml"), "", Parser.xmlParser())
        .allElements.first { it.normalName() == "body" }
    val allComments = wrappedBody.allElements.flatMap { it.childNodes() }
        .filterIsInstance<Comment>()
        .map { it.data.trim() }
    for (marker in listOf("wrapped start", "wrap marker 0", "wrap marker 2750", "outer before", "inner comment", "outer after", "wrapped end")) {
        assertTrue("Missing comment marker: $marker", allComments.contains(marker))
    }
    val whitespaceNodes = wrappedBody.allElements.flatMap { it.childNodes() }
        .filterIsInstance<TextNode>()
        .filter { it.wholeText.contains("\n") }
    assertTrue("Whitespace text nodes must be preserved", whitespaceNodes.size >= wrappedCount)
}

private fun legacyBilingualRewriteBodyHtml(
    epubFile: File,
    entryPath: String,
    translatedByIndex: Map<Int, String>,
    placement: BilingualPlacement,
    blockTags: Set<String>,
): String {
    val inlineTags = setOf("li", "td", "th", "dt", "dd", "figcaption")
    val rawHtml = Epub.open(epubFile).use { book -> String(book.readEntry(entryPath)!!, Charsets.UTF_8) }
    val doc = Jsoup.parse(rawHtml, "", Parser.xmlParser())
    val body = doc.allElements.first { it.normalName().substringAfter(':') == "body" }
    val leaves = body.allElements.filter { el ->
        el.normalName() in blockTags &&
            el.allElements.drop(1).none { it.normalName() in blockTags } &&
            el.text().isNotBlank()
    }
    leaves.forEachIndexed { idx, el ->
        val replacement = translatedByIndex[idx] ?: return@forEachIndexed
        if (el.normalName() in inlineTags) {
            applyLegacyInlineBilingual(el, replacement, placement)
        } else {
            val sibling = Element(Tag.valueOf("p"), "")
                .attr("class", Epub.BILINGUAL_CLASS)
                .attr("lang", Epub.BILINGUAL_LANG)
            sibling.html(replacement)
            if (placement == BilingualPlacement.ABOVE) el.before(sibling) else el.after(sibling)
        }
    }
    doc.outputSettings().prettyPrint(false).syntax(Document.OutputSettings.Syntax.xml).charset(Charsets.UTF_8)
    return body.outerHtml()
}

private fun applyLegacyInlineBilingual(el: Element, replacement: String, placement: BilingualPlacement) {
    if (placement == BilingualPlacement.ABOVE) {
        val orig = ArrayList(el.childNodes())
        for (j in orig.lastIndex downTo 0) orig[j].remove()
        el.appendElement("span")
            .attr("class", Epub.BILINGUAL_CLASS)
            .attr("lang", Epub.BILINGUAL_LANG)
            .html(replacement)
        el.appendElement("br")
        orig.forEach { el.appendChild(it) }
    } else {
        el.appendElement("br")
        el.appendElement("span")
            .attr("class", Epub.BILINGUAL_CLASS)
            .attr("lang", Epub.BILINGUAL_LANG)
            .html(replacement)
    }
}

private fun readBodyOuterHtml(epubFile: File, entryPath: String): String {
    val rawHtml = Epub.open(epubFile).use { book -> String(book.readEntry(entryPath)!!, Charsets.UTF_8) }
    val doc = Jsoup.parse(rawHtml, "", Parser.xmlParser())
    doc.outputSettings().prettyPrint(false).syntax(Document.OutputSettings.Syntax.xml).charset(Charsets.UTF_8)
    return doc.allElements.first { it.normalName().substringAfter(':') == "body" }.outerHtml()
}

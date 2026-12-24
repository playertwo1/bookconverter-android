package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.epub.TocEntry
import io.github.playertwo1.bookconverter.data.ChunkStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ReviewExportFilterTest {

    private fun block(
        id: Long,
        globalIndex: Int,
        spineIndex: Int,
        original: String,
        translated: String?,
        status: String = if (translated.isNullOrBlank()) ChunkStatus.PENDING else ChunkStatus.COMPLETED,
    ) = ReviewBlockItem(
        chunkId = id,
        chunkIndex = id.toInt(),
        spineIndex = spineIndex,
        blockInChunkIndex = 0,
        globalIndex = globalIndex,
        originalText = original,
        translatedText = translated,
        status = status,
    )

    private fun sampleBlocks(): List<ReviewBlockItem> = listOf(
        block(1L, 1, 0, "Logen Ninefingers walked across the snow.", "Logen Nove Dedos caminhou pela neve."),
        block(2L, 2, 0, "The fire crackled in the hearth.", null),
        block(3L, 3, 1, "Glokta climbed the stairs slowly.", "Glokta subiu as escadas devagar."),
        block(4L, 4, 1, "Body found floating by the docks.", "   "),
        block(5L, 5, 2, "Jezal dan Luthar practiced with his steel.", "Jezal dan Luthar treinou com sua espada."),
    )

    @Test
    fun resolveChapterTitlesMatchesTocAndFallsBackWhenAbsent() {
        val spine = listOf("text/ch1.xhtml", "text/ch2.xhtml", "text/ch3.xhtml")
        val toc = listOf(
            TocEntry(
                title = "Part I",
                path = "text/ch1.xhtml",
                fragment = "part1",
                children = listOf(
                    TocEntry(title = "The End", path = "text/ch1.xhtml", fragment = null),
                    TocEntry(title = "Subheading", path = "text/ch1.xhtml", fragment = "sec2"),
                ),
            ),
            TocEntry(title = "Questions", path = "text/ch2.xhtml", fragment = "q1"),
        )

        val titles = resolveChapterTitles(spine, toc)

        // Fragmentless entry preferred over fragment entry for ch1
        assertEquals("The End", titles[0])
        // Fragment-only entry still used when no fragmentless entry exists
        assertEquals("Questions", titles[1])
        // Missing TOC entry omitted from map so chapterLabelFor uses Capítulo N fallback
        assertNull(titles[2])
        assertEquals("The End", chapterLabelFor(0, titles))
        assertEquals("Questions", chapterLabelFor(1, titles))
        assertEquals("Capítulo 3", chapterLabelFor(2, titles))
    }

    @Test
    fun resolveChapterTitlesFromFileHandlesRealEpubAndMissingFile() {
        val missingFile = File("/nonexistent/path/missing-book.epub")
        assertTrue(resolveChapterTitlesFromFile(missingFile).isEmpty())
        assertTrue(resolveChapterTitlesFromFile(null).isEmpty())

        val tempEpub = File.createTempFile("review_toc_test_", ".epub")
        try {
            tempEpub.writeBytes(buildMinimalEpubBytes())
            val titles = resolveChapterTitlesFromFile(tempEpub)
            assertEquals("Prólogo", titles[0])
            assertNull(titles[1])
            assertEquals("Prólogo", chapterLabelFor(0, titles))
            assertEquals("Capítulo 2", chapterLabelFor(1, titles))
        } finally {
            tempEpub.delete()
        }
    }

    @Test
    fun buildChapterOptionsOrdersBySpineAndCountsBlocksWithFallbackLabels() {
        val blocks = sampleBlocks()
        val titles = mapOf(0 to "Prólogo", 2 to "O Duelo")

        val options = buildChapterOptions(blocks, titles)

        assertEquals(
            listOf(
                ReviewChapterOption(spineIndex = 0, title = "Prólogo", blockCount = 2),
                ReviewChapterOption(spineIndex = 1, title = "Capítulo 2", blockCount = 2),
                ReviewChapterOption(spineIndex = 2, title = "O Duelo", blockCount = 1),
            ),
            options,
        )
    }

    @Test
    fun filterReviewBlocksCombinesStatusChapterAndCaseInsensitiveKeywordSearch() {
        val blocks = sampleBlocks()

        // Status filters alone
        assertEquals(listOf(1, 2, 3, 4, 5), filterReviewBlocks(blocks, ReviewFilter.TODOS, null, "").map { it.globalIndex })
        assertEquals(listOf(2, 4), filterReviewBlocks(blocks, ReviewFilter.PENDENTES, null, "").map { it.globalIndex })
        assertEquals(listOf(1, 3, 5), filterReviewBlocks(blocks, ReviewFilter.TRADUZIDOS, null, "").map { it.globalIndex })

        // Keyword search matches originalText case-insensitively
        assertEquals(listOf(1), filterReviewBlocks(blocks, ReviewFilter.TODOS, null, "NINEFINGERS").map { it.globalIndex })
        // Keyword search matches translatedText case-insensitively
        assertEquals(listOf(5), filterReviewBlocks(blocks, ReviewFilter.TODOS, null, "espada").map { it.globalIndex })
        // Keyword search matches across both original and translated
        assertEquals(listOf(1, 3), filterReviewBlocks(blocks, ReviewFilter.TODOS, null, "l").filter { it.globalIndex in listOf(1, 3) }.map { it.globalIndex })

        // Chapter filter alone
        assertEquals(listOf(3, 4), filterReviewBlocks(blocks, ReviewFilter.TODOS, 1, "").map { it.globalIndex })

        // Combined: chapter + status
        assertEquals(listOf(4), filterReviewBlocks(blocks, ReviewFilter.PENDENTES, 1, "").map { it.globalIndex })
        assertEquals(listOf(3), filterReviewBlocks(blocks, ReviewFilter.TRADUZIDOS, 1, "").map { it.globalIndex })

        // Combined: chapter + status + keyword
        assertEquals(listOf(4), filterReviewBlocks(blocks, ReviewFilter.PENDENTES, 1, "DOCKS").map { it.globalIndex })
        assertTrue(filterReviewBlocks(blocks, ReviewFilter.TRADUZIDOS, 1, "DOCKS").isEmpty())
    }

    @Test
    fun filterControllerRunsOnBackgroundDispatcherDebouncesPreservesFiltersOnEditAndResets() = runBlocking {
        val callerThread = Thread.currentThread().name
        val workerThreads = CopyOnWriteArrayList<String>()
        val controller = ReviewFilterController(debounceMs = 60L, filterDispatcher = Dispatchers.Default)
        val initialBlocks = sampleBlocks()
        val dataFlow = MutableStateFlow(
            DecodedChunksSnapshot(
                isLoading = false,
                blocks = initialBlocks,
                chapters = buildChapterOptions(initialBlocks, mapOf(0 to "Prólogo")),
                chapterTitlesBySpine = mapOf(0 to "Prólogo"),
                totalBlocksCount = initialBlocks.size,
                translatedBlocksCount = 3,
            ),
        )

        val filteredFlow = controller.filteredSnapshotFlow(dataFlow) {
            workerThreads.add(Thread.currentThread().name)
        }

        // Apply chapter + keyword filter
        controller.setSelectedSpineIndex(0)
        controller.setSearchQuery("neve")

        val matched = withTimeout(2_000L) {
            filteredFlow.first { it.filteredBlocks.map { b -> b.globalIndex } == listOf(1) }
        }
        assertEquals(listOf(1), matched.filteredBlocks.map { it.globalIndex })
        assertTrue(workerThreads.any { it != callerThread })
        assertNotEquals(callerThread, workerThreads.last())

        // Simulate editing block #2 to add a translation containing "neve" while filters stay active
        val editedBlocks = initialBlocks.map { item ->
            if (item.globalIndex == 2) {
                item.copy(translatedText = "O fogo crepitou sob a neve.", status = ChunkStatus.COMPLETED)
            } else {
                item
            }
        }
        dataFlow.value = dataFlow.value.copy(blocks = editedBlocks, translatedBlocksCount = 4)

        val afterEdit = withTimeout(2_000L) {
            filteredFlow.first { it.filteredBlocks.map { b -> b.globalIndex } == listOf(1, 2) }
        }
        assertEquals(0, controller.selectedSpineIndexFlow.value)
        assertEquals("neve", controller.searchQueryFlow.value)
        assertEquals(listOf(1, 2), afterEdit.filteredBlocks.map { it.globalIndex })

        // Reset restores all blocks immediately
        controller.resetFilters()
        val afterReset = withTimeout(2_000L) {
            filteredFlow.first { it.filteredBlocks.size == editedBlocks.size }
        }
        assertEquals("", controller.searchQueryFlow.value)
        assertEquals(ReviewFilter.TODOS, controller.filterFlow.value)
        assertNull(controller.selectedSpineIndexFlow.value)
        assertEquals(editedBlocks.size, afterReset.filteredBlocks.size)
    }

    @Test
    fun fullBookExportUsesUnfilteredBlocksRegardlessOfActiveFilters() {
        val allBlocks = sampleBlocks()
        val filtered = filterReviewBlocks(
            blocks = allBlocks,
            filter = ReviewFilter.TRADUZIDOS,
            selectedSpineIndex = 0,
            searchQuery = "neve",
        )
        assertEquals(1, filtered.size)

        val uiState = ReviewExportUiState(
            isLoading = false,
            blocks = allBlocks,
            filteredBlocks = filtered,
            searchQuery = "neve",
            filter = ReviewFilter.TRADUZIDOS,
            selectedSpineIndex = 0,
            totalBlocksCount = allBlocks.size,
            translatedBlocksCount = 3,
        )

        assertTrue(uiState.hasActiveFilters)
        val exportedText = buildFullBookText(uiState.blocks)
        // Must contain all 5 blocks (translated when available, original fallback when pending)
        assertTrue(exportedText.contains("Logen Nove Dedos caminhou pela neve."))
        assertTrue(exportedText.contains("The fire crackled in the hearth."))
        assertTrue(exportedText.contains("Glokta subiu as escadas devagar."))
        assertTrue(exportedText.contains("Body found floating by the docks."))
        assertTrue(exportedText.contains("Jezal dan Luthar treinou com sua espada."))

        val resetState = uiState.copy(searchQuery = "", filter = ReviewFilter.TODOS, selectedSpineIndex = null)
        assertFalse(resetState.hasActiveFilters)
    }

    private fun buildMinimalEpubBytes(): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            fun add(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            add("mimetype", "application/epub+zip")
            add(
                "META-INF/container.xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent(),
            )
            add(
                "OEBPS/content.opf",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:identifier id="uid">urn:uuid:test-1</dc:identifier>
                    <dc:title>Test Book</dc:title>
                    <dc:language>en</dc:language>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                    <itemref idref="ch2"/>
                  </spine>
                </package>
                """.trimIndent(),
            )
            add(
                "OEBPS/nav.xhtml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <body>
                    <nav epub:type="toc">
                      <ol>
                        <li><a href="ch1.xhtml">Prólogo</a></li>
                      </ol>
                    </nav>
                  </body>
                </html>
                """.trimIndent(),
            )
            add(
                "OEBPS/ch1.xhtml",
                """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Hello world.</p></body></html>""",
            )
            add(
                "OEBPS/ch2.xhtml",
                """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Second chapter.</p></body></html>""",
            )
        }
        return bos.toByteArray()
    }

    @Test
    fun metadataAndTocSentinelSpineIndicesUseReadableLabelsAndAreExcludedFromFullBookText() {
        assertEquals("Metadados", chapterLabelFor(Epub.METADATA_SPINE_INDEX, emptyMap()))
        assertEquals("Sumário", chapterLabelFor(Epub.TOC_SPINE_INDEX, emptyMap()))

        val blocks = listOf(
            block(1L, 1, Epub.METADATA_SPINE_INDEX, "Original Title", "Título Traduzido"),
            block(2L, 2, Epub.TOC_SPINE_INDEX, "Chapter 1", "Capítulo 1"),
            block(3L, 3, 0, "First body paragraph.", "Primeiro parágrafo do corpo."),
        )
        val options = buildChapterOptions(blocks, mapOf(0 to "Prólogo"))
        assertEquals(
            listOf(
                ReviewChapterOption(spineIndex = Epub.METADATA_SPINE_INDEX, title = "Metadados", blockCount = 1),
                ReviewChapterOption(spineIndex = Epub.TOC_SPINE_INDEX, title = "Sumário", blockCount = 1),
                ReviewChapterOption(spineIndex = 0, title = "Prólogo", blockCount = 1),
            ),
            options,
        )
        assertEquals("Primeiro parágrafo do corpo.", buildFullBookText(blocks))
    }
}

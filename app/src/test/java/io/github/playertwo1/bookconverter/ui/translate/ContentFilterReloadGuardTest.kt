package io.github.playertwo1.bookconverter.ui.translate

import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.epub.ContentFilterRules
import io.github.playertwo1.bookconverter.core.epub.ContentFilterStats
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.data.Book
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class ContentFilterReloadGuardTest {

    private fun sampleBook() = Book(
        id = 11L,
        title = "Clean Code",
        author = "Robert C. Martin",
        language = "en",
        format = "EPUB",
        sha256 = "sha-clean",
        privatePath = "/tmp/clean_code.epub",
        sourceName = "clean_code.epub",
        sizeBytes = 4096L,
        importedAt = 1_000L,
    )

    private fun sampleChunks(text: String = "Chapter 1 prose."): List<Chunk> = listOf(
        Chunk(
            listOf(
                Block(
                    spineIndex = 0,
                    index = 0,
                    html = "<p>$text</p>",
                    text = text,
                ),
            ),
        ),
    )

    private fun sampleChapters(chunks: List<Chunk>) = buildTranslationChapters(
        spine = emptyList(),
        toc = emptyList(),
        chunks = chunks,
    )

    private fun readyState(
        book: Book = sampleBook(),
        chunks: List<Chunk> = sampleChunks(),
        rules: ContentFilterRules = ContentFilterRules.DEFAULT,
        stats: ContentFilterStats = ContentFilterStats(totalBlocks = 4, retainedBlocks = 3, excludedBlocks = 1),
    ): NewTranslationState {
        val chapters = sampleChapters(chunks)
        return NewTranslationState(
            book = book,
            chunks = chunks,
            encodedChunks = chunks.map(Prompt::encode),
            chapters = chapters,
            selectedSpineIndices = chapters.mapTo(linkedSetOf()) { it.spineIndex },
            provider = Provider.OPENAI,
            model = "gpt-4.1-mini",
            contentFilterRules = rules,
            contentFilterStats = stats,
        )
    }

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(15L)
        }
        assertTrue("Timed out waiting for condition", predicate())
    }

    @Test
    fun canPreviewCanStartAndStartGuardAreBlockedWhileContentFilterReloads() {
        val base = readyState()
        assertTrue(base.canPreview)
        assertTrue(base.canStart)
        assertTrue(base.canStartTranslationNow())

        val reloading = base.copy(contentFilterReloading = true)
        assertFalse(reloading.canPreview)
        assertFalse(reloading.canStart)
        assertFalse(reloading.canStartTranslationNow())
    }

    @Test
    fun applyRulesIsIgnoredWhileTranslationIsStarting() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val initialRules = ContentFilterRules.DEFAULT
        val state = MutableStateFlow(readyState(rules = initialRules).copy(starting = true))
        val reloadCalls = AtomicInteger(0)
        val previewCancels = AtomicInteger(0)
        val savedDefaults = mutableListOf<ContentFilterRules>()

        try {
            val coordinator = ContentFilterReloadCoordinator(
                scope = scope,
                state = state,
                ioDispatcher = Dispatchers.IO,
                saveDefaultRules = { savedDefaults += it },
                onCancelPreview = { previewCancels.incrementAndGet() },
                reloadAction = { _, _ ->
                    reloadCalls.incrementAndGet()
                    error("reload should not run while starting")
                },
            )

            coordinator.applyRules(
                ContentFilterRules(excludeCodeBlocks = true, excludeFootnotes = true),
                saveAsDefault = true,
            )

            assertEquals(initialRules, state.value.contentFilterRules)
            assertFalse(state.value.contentFilterReloading)
            assertEquals(0, reloadCalls.get())
            assertEquals(0, previewCancels.get())
            assertTrue(savedDefaults.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun isPreviewResponseStaleDetectsFilterRuleChangesAndReloading() {
        val initialRules = ContentFilterRules.DEFAULT
        val updatedRules = ContentFilterRules(excludeCodeBlocks = true, excludeFootnotes = true)
        val base = readyState(rules = initialRules)

        assertFalse(
            isPreviewResponseStale(
                state = base,
                provider = Provider.OPENAI,
                model = "gpt-4.1-mini",
                customInstructions = null,
                filterRules = initialRules,
            ),
        )
        assertTrue(
            isPreviewResponseStale(
                state = base.copy(contentFilterRules = updatedRules),
                provider = Provider.OPENAI,
                model = "gpt-4.1-mini",
                customInstructions = null,
                filterRules = initialRules,
            ),
        )
        assertTrue(
            isPreviewResponseStale(
                state = base.copy(contentFilterReloading = true),
                provider = Provider.OPENAI,
                model = "gpt-4.1-mini",
                customInstructions = null,
                filterRules = initialRules,
            ),
        )
    }

    @Test
    fun applyRulesCancelsPreviewKeepsChunksDuringReloadAndAppliesNewContent() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val initialChunks = sampleChunks("Initial text.")
        val updatedChunks = sampleChunks("Filtered text.")
        val updatedStats = ContentFilterStats(totalBlocks = 4, retainedBlocks = 2, excludedBlocks = 2)
        val state = MutableStateFlow(
            readyState(chunks = initialChunks).copy(
                preview = PreviewState.Running,
                contentFilterError = "Erro anterior",
            ),
        )
        val reloadGate = CompletableDeferred<Unit>()
        val previewCancels = AtomicInteger(0)

        try {
            val coordinator = ContentFilterReloadCoordinator(
                scope = scope,
                state = state,
                ioDispatcher = Dispatchers.IO,
                onCancelPreview = { previewCancels.incrementAndGet() },
                reloadAction = { _, _ ->
                    reloadGate.await()
                    FilteredBookContent(
                        chunks = updatedChunks,
                        encodedChunks = updatedChunks.map(Prompt::encode),
                        chapters = sampleChapters(updatedChunks),
                        stats = updatedStats,
                    )
                },
            )

            val newRules = ContentFilterRules(excludeCodeBlocks = true, excludeFootnotes = true)
            coordinator.applyRules(newRules)

            assertEquals(1, previewCancels.get())
            assertEquals(PreviewState.Idle, state.value.preview)
            assertNull(state.value.contentFilterError)
            assertTrue(state.value.contentFilterReloading)
            assertFalse(state.value.canPreview)
            assertFalse(state.value.canStart)
            assertEquals(initialChunks, state.value.chunks)

            reloadGate.complete(Unit)
            waitUntil { !state.value.contentFilterReloading }

            assertEquals(newRules, state.value.contentFilterRules)
            assertEquals(updatedChunks, state.value.chunks)
            assertEquals(updatedStats, state.value.contentFilterStats)
            assertNull(state.value.contentFilterError)
            assertTrue(state.value.canPreview)
            assertTrue(state.value.canStart)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun singleAndConsecutiveReloadFailuresRevertToLastAppliedRulesAndSetError() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val initialRules = ContentFilterRules.DEFAULT
        val initialChunks = sampleChunks("Original chunks.")
        val initialStats = ContentFilterStats(totalBlocks = 5, retainedBlocks = 4, excludedBlocks = 1)
        val state = MutableStateFlow(
            readyState(
                chunks = initialChunks,
                rules = initialRules,
                stats = initialStats,
            ),
        )
        val savedDefaults = mutableListOf<ContentFilterRules>()
        val attempt = AtomicInteger(0)

        try {
            val coordinator = ContentFilterReloadCoordinator(
                scope = scope,
                state = state,
                ioDispatcher = Dispatchers.IO,
                saveDefaultRules = { savedDefaults += it },
                reloadAction = { _, _ ->
                    val currentAttempt = attempt.incrementAndGet()
                    throw IOException("Falha IO #$currentAttempt")
                },
            )

            val firstAttemptRules = ContentFilterRules(excludeCodeBlocks = true, excludeFootnotes = true)
            coordinator.applyRules(firstAttemptRules, saveAsDefault = true)
            waitUntil { !state.value.contentFilterReloading && state.value.contentFilterError != null }

            assertEquals(listOf(firstAttemptRules), savedDefaults)
            assertEquals(initialRules, state.value.contentFilterRules)
            assertEquals(initialChunks, state.value.chunks)
            assertEquals(initialStats, state.value.contentFilterStats)
            assertTrue(state.value.contentFilterError!!.contains("Falha IO #1"))

            val secondAttemptRules = ContentFilterRules(excludeCodeBlocks = true, excludeTables = true)
            coordinator.applyRules(secondAttemptRules)
            waitUntil { !state.value.contentFilterReloading && state.value.contentFilterError?.contains("Falha IO #2") == true }

            assertEquals(initialRules, state.value.contentFilterRules)
            assertEquals(initialChunks, state.value.chunks)
            assertEquals(initialStats, state.value.contentFilterStats)
            assertNotNull(state.value.contentFilterError)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun rapidEditsThenFailureRevertsToLastAppliedRulesNotCanceledIntermediateRules() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val appliedRules = ContentFilterRules.DEFAULT
        val intermediateRules = ContentFilterRules(excludeCodeBlocks = true, excludeFootnotes = true)
        val failingRules = ContentFilterRules(excludeCodeBlocks = true, excludeTables = true)
        val initialChunks = sampleChunks("Stable chunks.")
        val state = MutableStateFlow(readyState(chunks = initialChunks, rules = appliedRules))
        val firstStarted = CompletableDeferred<Unit>()
        val firstGate = CompletableDeferred<Unit>()

        try {
            val coordinator = ContentFilterReloadCoordinator(
                scope = scope,
                state = state,
                ioDispatcher = Dispatchers.IO,
                reloadAction = { _, rules ->
                    if (rules == intermediateRules) {
                        firstStarted.complete(Unit)
                        firstGate.await()
                        FilteredBookContent(
                            chunks = sampleChunks("Intermediate"),
                            encodedChunks = sampleChunks("Intermediate").map(Prompt::encode),
                            chapters = sampleChapters(sampleChunks("Intermediate")),
                            stats = ContentFilterStats(totalBlocks = 2, retainedBlocks = 1, excludedBlocks = 1),
                        )
                    } else {
                        throw IOException("EPUB corrompido")
                    }
                },
            )

            coordinator.applyRules(intermediateRules)
            firstStarted.await()
            assertEquals(intermediateRules, state.value.contentFilterRules)
            assertTrue(state.value.contentFilterReloading)

            coordinator.applyRules(failingRules)
            waitUntil { !state.value.contentFilterReloading && state.value.contentFilterError != null }

            assertEquals(appliedRules, state.value.contentFilterRules)
            assertEquals(initialChunks, state.value.chunks)
            assertTrue(state.value.contentFilterError!!.contains("EPUB corrompido"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun previewCoordinatorShortCircuitsMatchingCommittedRulesWithoutDiskIo() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val committedRules = ContentFilterRules.DEFAULT
        val committedStats = ContentFilterStats(totalBlocks = 10, retainedBlocks = 8, excludedBlocks = 2, totalChars = 500, retainedChars = 400, excludedChars = 100)
        val state = MutableStateFlow(readyState(rules = committedRules, stats = committedStats))
        val previewCalls = AtomicInteger(0)

        try {
            val coordinator = ContentFilterPreviewCoordinator(
                scope = scope,
                state = state,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 50L,
                previewAction = { _, _ ->
                    previewCalls.incrementAndGet()
                    error("previewAction should not run when draft matches committed rules")
                },
            )

            coordinator.previewDraftRules(committedRules)

            assertEquals(0, previewCalls.get())
            assertEquals(
                ContentFilterPreviewState.Ready(committedRules, committedStats),
                state.value.contentFilterPreview,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun previewCoordinatorDebouncesRapidEditsCancelsStaleJobsAndPreservesCommittedState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val committedRules = ContentFilterRules.DEFAULT
        val initialChunks = sampleChunks("Committed prose.")
        val state = MutableStateFlow(readyState(chunks = initialChunks, rules = committedRules))
        val previewCalls = AtomicInteger(0)
        val finalRules = ContentFilterRules(excludeCodeBlocks = true, excludeTables = true)
        val expectedStats = ContentFilterStats(totalBlocks = 8, retainedBlocks = 5, excludedBlocks = 3, totalChars = 400, retainedChars = 250, excludedChars = 150)

        try {
            val coordinator = ContentFilterPreviewCoordinator(
                scope = scope,
                state = state,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 80L,
                previewAction = { _, rules ->
                    previewCalls.incrementAndGet()
                    assertEquals(finalRules, rules)
                    expectedStats
                },
            )

            coordinator.previewDraftRules(ContentFilterRules(excludeCodeBlocks = true, excludeFootnotes = true))
            assertEquals(ContentFilterPreviewState.Computing, state.value.contentFilterPreview)
            coordinator.previewDraftRules(finalRules)

            waitUntil { state.value.contentFilterPreview is ContentFilterPreviewState.Ready }

            assertEquals(1, previewCalls.get())
            assertEquals(ContentFilterPreviewState.Ready(finalRules, expectedStats), state.value.contentFilterPreview)
            // Committed state must remain untouched during draft preview
            assertEquals(committedRules, state.value.contentFilterRules)
            assertEquals(initialChunks, state.value.chunks)

            coordinator.cancelAndReset()
            assertEquals(ContentFilterPreviewState.Idle, state.value.contentFilterPreview)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun previewCoordinatorReportsErrorWithoutMutatingCommittedState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val committedRules = ContentFilterRules.DEFAULT
        val state = MutableStateFlow(readyState(rules = committedRules))

        try {
            val coordinator = ContentFilterPreviewCoordinator(
                scope = scope,
                state = state,
                ioDispatcher = Dispatchers.IO,
                debounceMs = 10L,
                previewAction = { _, _ -> throw IOException("Falha ao abrir EPUB") },
            )

            coordinator.previewDraftRules(ContentFilterRules(excludeCodeBlocks = true, excludeFootnotes = true))
            waitUntil { state.value.contentFilterPreview is ContentFilterPreviewState.Error }

            val errorState = state.value.contentFilterPreview as ContentFilterPreviewState.Error
            assertTrue(errorState.message.contains("Falha ao abrir EPUB"))
            assertEquals(committedRules, state.value.contentFilterRules)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun applyRulesReconcilesStaleMaxChunkCharsWhenChangedWhileSuspended() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val initialRules = ContentFilterRules.DEFAULT
        val updatedRules = ContentFilterRules(excludeFootnotes = true)
        val state = MutableStateFlow(readyState(rules = initialRules).copy(maxChunkChars = 3_000))
        val reloadStarted = CompletableDeferred<Unit>()
        val reloadGate = CompletableDeferred<Unit>()
        val spineBlocks = (0 until 6).map { blockIndex ->
            val text = "Filtered paragraph ${blockIndex + 1}: " + "c".repeat(360)
            Block(
                spineIndex = 0,
                index = blockIndex,
                html = "<p>$text</p>",
                text = text,
            )
        }
        val rawBlocks = RawBookBlocks(
            spineBlocks = spineBlocks,
            metadataAndTocBlocks = emptyList(),
            spine = listOf("ch1.xhtml"),
            toc = emptyList(),
        )
        var rawBlocksUpdatedCount = 0

        try {
            val coordinator = ContentFilterReloadCoordinator(
                scope = scope,
                state = state,
                ioDispatcher = Dispatchers.IO,
                onRawBlocksUpdated = { rawBlocksUpdatedCount++ },
                reloadAction = { _, _ ->
                    val initialChunked = rechunkRawBookBlocks(rawBlocks, 3_000)
                    reloadStarted.complete(Unit)
                    reloadGate.await()
                    FilteredBookContent(
                        chunks = initialChunked.chunks,
                        encodedChunks = initialChunked.encodedChunks,
                        chapters = initialChunked.chapters,
                        stats = ContentFilterStats(totalBlocks = 6, retainedBlocks = 6, excludedBlocks = 0),
                        metadataAndTocChunks = initialChunked.metadataAndTocChunks,
                        encodedMetadataAndTocChunks = initialChunked.encodedMetadataAndTocChunks,
                        rawBlocks = rawBlocks,
                        chunkedMaxChars = initialChunked.maxChunkChars,
                    )
                },
            )

            coordinator.applyRules(updatedRules)
            reloadStarted.await()

            state.value = state.value.copy(maxChunkChars = 1_000)
            reloadGate.complete(Unit)
            waitUntil { !state.value.contentFilterReloading }

            assertEquals(1, rawBlocksUpdatedCount)
            assertEquals(1_000, state.value.maxChunkChars)
            assertEquals(3, state.value.chunks!!.size)
            assertEquals(listOf(3), state.value.chapters.map { it.chunkCount })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun applyRulesPreservesNullableFilteredBookContentFallbacksWhenRawBlocksIsNull() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val initialRules = ContentFilterRules.DEFAULT
        val updatedRules = ContentFilterRules(excludeTables = true)
        val existingMetaChunks = sampleChunks("Metadata title")
        val existingEncodedMeta = existingMetaChunks.map(Prompt::encode)
        val state = MutableStateFlow(
            readyState(rules = initialRules).copy(
                maxChunkChars = 2_400,
                metadataAndTocChunks = existingMetaChunks,
                encodedMetadataAndTocChunks = existingEncodedMeta,
            ),
        )
        val newChunks = sampleChunks("Filtered prose only.")

        try {
            val coordinator = ContentFilterReloadCoordinator(
                scope = scope,
                state = state,
                ioDispatcher = Dispatchers.IO,
                reloadAction = { _, _ ->
                    FilteredBookContent(
                        chunks = newChunks,
                        encodedChunks = newChunks.map(Prompt::encode),
                        chapters = sampleChapters(newChunks),
                        stats = ContentFilterStats(totalBlocks = 2, retainedBlocks = 1, excludedBlocks = 1),
                        metadataAndTocChunks = null,
                        encodedMetadataAndTocChunks = null,
                        rawBlocks = null,
                        chunkedMaxChars = null,
                    )
                },
            )

            coordinator.applyRules(updatedRules)
            waitUntil { !state.value.contentFilterReloading }

            assertEquals(newChunks, state.value.chunks)
            assertEquals(existingMetaChunks, state.value.metadataAndTocChunks)
            assertEquals(existingEncodedMeta, state.value.encodedMetadataAndTocChunks)
            assertEquals(2_400, state.value.maxChunkChars)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun filterSessionCacheReusesSingleBuildAcrossPreviewsAndReloadThenClears() = runBlocking {
        val buildCount = AtomicInteger(0)
        val book = sampleBook()
        val epubBytes = java.io.ByteArrayOutputStream().also { bos ->
            java.util.zip.ZipOutputStream(bos).use { z ->
                z.putNextEntry(java.util.zip.ZipEntry("META-INF/container.xml"))
                z.write(
                    """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""".toByteArray(),
                )
                z.closeEntry()
                z.putNextEntry(java.util.zip.ZipEntry("content.opf"))
                z.write(
                    """<package xmlns="http://www.idpf.org/2007/opf" version="2.0"><metadata/><manifest><item id="c0" href="c0.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c0"/></spine></package>""".toByteArray(),
                )
                z.closeEntry()
                z.putNextEntry(java.util.zip.ZipEntry("c0.xhtml"))
                z.write("""<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Hello world.</p></body></html>""".toByteArray())
                z.closeEntry()
            }
        }.toByteArray()
        val fakeSession = io.github.playertwo1.bookconverter.core.epub.Epub.read(epubBytes).use { it.buildFilterSession() }
        val cache = EpubFilterSessionCache {
            buildCount.incrementAndGet()
            fakeSession
        }

        val s1 = cache.getOrBuild(book)
        val s2 = cache.getOrBuild(book)
        assertTrue(s1 === s2)
        assertEquals(1, buildCount.get())

        // Changing sha256 invalidates and rebuilds
        cache.getOrBuild(book.copy(sha256 = "sha-other"))
        assertEquals(2, buildCount.get())

        // Clearing forces next access to rebuild
        cache.clear()
        cache.getOrBuild(book)
        assertEquals(3, buildCount.get())
    }
}

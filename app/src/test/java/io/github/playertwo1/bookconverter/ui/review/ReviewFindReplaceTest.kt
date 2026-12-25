package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.core.epub.TextReplaceOptions
import io.github.playertwo1.bookconverter.data.BulkChunkUpdate
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.TranslationChunk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ReviewFindReplaceTest {

    private val sampleBlocks = listOf(
        ReviewBlockItem(
            chunkId = 10L,
            chunkIndex = 0,
            spineIndex = 0,
            blockInChunkIndex = 0,
            globalIndex = 1,
            originalText = "The Emperor spoke.",
            translatedText = """O <em>Imperador</em> falou com <a href="Imperador.xhtml">calma</a>.""",
            status = ChunkStatus.COMPLETED,
        ),
        ReviewBlockItem(
            chunkId = 10L,
            chunkIndex = 0,
            spineIndex = 0,
            blockInChunkIndex = 1,
            globalIndex = 2,
            originalText = "The Emperor smiled.",
            translatedText = null, // Pending / untranslated — must never be touched
            status = ChunkStatus.PENDING,
        ),
        ReviewBlockItem(
            chunkId = 11L,
            chunkIndex = 1,
            spineIndex = 1,
            blockInChunkIndex = 0,
            globalIndex = 3,
            originalText = "Hail the Emperor.",
            translatedText = "Salve o Imperador e o imperadorzinho.",
            status = ChunkStatus.COMPLETED,
        ),
    )

    @Test
    fun previewRespectsScopeSkipsUntranslatedAndPreservesHtmlAttributes() {
        val allBook = computeFindReplacePreview(
            blocks = sampleBlocks,
            findQuery = "Imperador",
            replaceText = "Soberano",
            options = TextReplaceOptions(wholeWord = true, matchCase = false),
            scope = FindReplaceScope.ALL_BOOK,
            selectedSpineIndex = 0,
        )

        assertNull(allBook.patternError)
        assertEquals(2, allBook.totalMatches)
        assertEquals(2, allBook.affectedBlockCount)
        assertTrue(allBook.previewItems[0].updatedHtml.contains("""<em>Soberano</em>"""))
        assertTrue(allBook.previewItems[0].updatedHtml.contains("""href="Imperador.xhtml""""))
        assertEquals("Salve o Soberano e o imperadorzinho.", allBook.previewItems[1].afterSnippet)

        val chapterOnly = computeFindReplacePreview(
            blocks = sampleBlocks,
            findQuery = "Imperador",
            replaceText = "Soberano",
            options = TextReplaceOptions(wholeWord = true, matchCase = false),
            scope = FindReplaceScope.CURRENT_CHAPTER,
            selectedSpineIndex = 0,
        )
        assertEquals(1, chapterOnly.totalMatches)
        assertEquals(1, chapterOnly.affectedBlockCount)
        assertEquals(10L, chapterOnly.previewItems.single().chunkId)
    }

    @Test
    fun buildBulkChunkUpdatesEncodesMultiBlockChunksAndCapturesExactUndoSnapshots() {
        val chunk10 = TranslationChunk(
            id = 10L,
            jobId = 1L,
            chunkIndex = 0,
            spineIndex = 0,
            startBlockIndex = 0,
            endBlockIndex = 1,
            blockCount = 2,
            sourceText = "⟦1⟧\nThe Emperor spoke.\n\n⟦2⟧\nThe Emperor smiled.",
            translatedText = EpubExporter.encodeEditedBlocks(
                listOf("""O <em>Imperador</em> falou.""", "O Imperador sorriu."),
            ),
            status = ChunkStatus.COMPLETED,
            updatedAt = 100L,
        )
        val blocks = listOf(
            ReviewBlockItem(10L, 0, 0, 0, 1, "The Emperor spoke.", """O <em>Imperador</em> falou.""", ChunkStatus.COMPLETED),
            ReviewBlockItem(10L, 0, 0, 1, 2, "The Emperor smiled.", "O Imperador sorriu.", ChunkStatus.COMPLETED),
        )
        val preview = computeFindReplacePreview(
            blocks = blocks,
            findQuery = "Imperador",
            replaceText = "Soberano",
            options = TextReplaceOptions(),
            scope = FindReplaceScope.ALL_BOOK,
            selectedSpineIndex = null,
        )

        val (updates, snapshots) = buildBulkChunkUpdatesForReplace(
            chunksById = mapOf(10L to chunk10),
            previewItems = preview.previewItems,
        )

        assertEquals(1, updates.size)
        assertEquals(1, snapshots.size)

        val decodedAfter = EpubExporter.decodeChunkBlocks(updates.single().translatedText, 2)
        assertNotNull(decodedAfter)
        assertEquals("""O <em>Soberano</em> falou.""", decodedAfter!![0])
        assertEquals("O Soberano sorriu.", decodedAfter[1])

        // Undo snapshot restores exact prior translatedText and status
        assertEquals(chunk10.translatedText, snapshots.single().previousTranslatedText)
        assertEquals(chunk10.status, snapshots.single().previousStatus)
    }

    @Test
    fun invalidRegexReturnsPatternErrorWithZeroMatches() {
        val preview = computeFindReplacePreview(
            blocks = sampleBlocks,
            findQuery = "(unclosed",
            replaceText = "x",
            options = TextReplaceOptions(useRegex = true),
            scope = FindReplaceScope.ALL_BOOK,
            selectedSpineIndex = null,
        )
        assertNotNull(preview.patternError)
        assertEquals(0, preview.totalMatches)
        assertTrue(preview.previewItems.isEmpty())
    }

    @Test
    fun previewCapRetainsAtMost30ItemsWhileFullApplyReplacesAllMatchingBlocks() {
        val totalBlocks = 45
        val blocks = (1..totalBlocks).map { idx ->
            ReviewBlockItem(
                chunkId = idx.toLong(),
                chunkIndex = idx - 1,
                spineIndex = 0,
                blockInChunkIndex = 0,
                globalIndex = idx,
                originalText = "Original $idx",
                translatedText = "O Imperador visitou o salão $idx e o Imperador falou.",
                status = ChunkStatus.COMPLETED,
            )
        }

        val cappedPreview = computeFindReplacePreview(
            blocks = blocks,
            findQuery = "Imperador",
            replaceText = "Soberano",
            options = TextReplaceOptions(),
            scope = FindReplaceScope.ALL_BOOK,
            selectedSpineIndex = null,
            maxPreviewItems = FIND_REPLACE_MAX_PREVIEW_ITEMS,
            includeUpdatedHtml = false,
        )

        assertNull(cappedPreview.patternError)
        assertEquals(totalBlocks * 2, cappedPreview.totalMatches)
        assertEquals(totalBlocks, cappedPreview.affectedBlockCount)
        assertEquals(FIND_REPLACE_MAX_PREVIEW_ITEMS, cappedPreview.previewItems.size)
        assertTrue(cappedPreview.previewItems.all { it.updatedHtml.isEmpty() })

        val fullApply = computeFindReplacePreview(
            blocks = blocks,
            findQuery = "Imperador",
            replaceText = "Soberano",
            options = TextReplaceOptions(),
            scope = FindReplaceScope.ALL_BOOK,
            selectedSpineIndex = null,
            maxPreviewItems = Int.MAX_VALUE,
            includeUpdatedHtml = true,
        )

        assertEquals(totalBlocks * 2, fullApply.totalMatches)
        assertEquals(totalBlocks, fullApply.affectedBlockCount)
        assertEquals(totalBlocks, fullApply.previewItems.size)
        assertTrue(fullApply.previewItems.all { it.updatedHtml.contains("Soberano") && !it.updatedHtml.contains("Imperador") })
    }

    private fun sampleChunk10(): TranslationChunk = TranslationChunk(
        id = 10L,
        jobId = 1L,
        chunkIndex = 0,
        spineIndex = 0,
        startBlockIndex = 0,
        endBlockIndex = 1,
        blockCount = 2,
        sourceText = "⟦1⟧\nThe Emperor spoke.\n\n⟦2⟧\nThe Emperor smiled.",
        translatedText = EpubExporter.encodeEditedBlocks(
            listOf("""O <em>Imperador</em> falou com <a href="Imperador.xhtml">calma</a>.""", ""),
        ),
        status = ChunkStatus.COMPLETED,
        updatedAt = 100L,
    )

    @Test
    fun previewRunsOnBackgroundDispatcherAndWritesRawInputImmediately() = runBlocking {
        val callerThread = Thread.currentThread().name
        val workerThreads = CopyOnWriteArrayList<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val activeJobId = MutableStateFlow<Long?>(1L)
            val controller = ReviewFindReplaceController(
                scope = scope,
                state = state,
                currentJobId = { activeJobId.value },
                emitFeedback = { _, _, _ -> },
                debounceMs = 40L,
                previewDispatcher = Dispatchers.Default,
                ioDispatcher = Dispatchers.IO,
                onPreviewEvaluated = { workerThreads.add(Thread.currentThread().name) },
            )

            controller.open(
                blocks = sampleBlocks,
                selectedSpineIndex = null,
                fallbackSearchQuery = "",
            )
            controller.updateFindQuery("Imperador", sampleBlocks, selectedSpineIndex = null)

            // Raw query is visible immediately without waiting for background preview
            assertEquals("Imperador", state.value.findReplace.findQuery)
            assertTrue(state.value.findReplace.isOpen)

            val computed = withTimeout(2_000L) {
                state.first { it.findReplace.totalMatches == 3 }
            }
            assertEquals(2, computed.findReplace.affectedBlockCount)
            assertTrue(workerThreads.any { it != callerThread })
            assertNotEquals(callerThread, workerThreads.last())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun rapidEditsAreDebouncedAndEmptyQueryClearsPreviewImmediately() = runBlocking {
        val evaluationCount = AtomicInteger(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val activeJobId = MutableStateFlow<Long?>(1L)
            val controller = ReviewFindReplaceController(
                scope = scope,
                state = state,
                currentJobId = { activeJobId.value },
                emitFeedback = { _, _, _ -> },
                debounceMs = 100L,
                previewDispatcher = Dispatchers.Default,
                ioDispatcher = Dispatchers.IO,
                onPreviewEvaluated = { evaluationCount.incrementAndGet() },
            )

            controller.open(sampleBlocks, selectedSpineIndex = null, fallbackSearchQuery = "")
            controller.updateFindQuery("I", sampleBlocks, selectedSpineIndex = null)
            controller.updateFindQuery("Im", sampleBlocks, selectedSpineIndex = null)
            controller.updateFindQuery("Imp", sampleBlocks, selectedSpineIndex = null)
            controller.updateFindQuery("Imperador", sampleBlocks, selectedSpineIndex = null)

            val computed = withTimeout(2_000L) {
                state.first { it.findReplace.totalMatches == 3 }
            }
            assertEquals(1, evaluationCount.get())
            assertEquals(2, computed.findReplace.affectedBlockCount)

            // Clearing query clears preview immediately without waiting for debounce
            controller.updateFindQuery("", sampleBlocks, selectedSpineIndex = null)
            val cleared = state.value.findReplace
            assertEquals("", cleared.findQuery)
            assertEquals(0, cleared.totalMatches)
            assertEquals(0, cleared.affectedBlockCount)
            assertTrue(cleared.previewItems.isEmpty())
            assertNull(cleared.patternError)

            delay(150L)
            assertEquals(1, evaluationCount.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun supersededPreviewIsCancelledCooperativelyAndOnlyLatestResultCommits() = runBlocking {
        val manyBlocks = (1..200).map { idx ->
            ReviewBlockItem(
                chunkId = idx.toLong(),
                chunkIndex = idx,
                spineIndex = 0,
                blockInChunkIndex = 0,
                globalIndex = idx,
                originalText = "Block $idx",
                translatedText = "Imperador e Soberano bloco $idx",
                status = ChunkStatus.COMPLETED,
            )
        }
        val firstPassStarted = CountDownLatch(1)
        val allowFirstPassContinue = CountDownLatch(1)
        val firstPassVisits = AtomicInteger(0)
        val passNumber = AtomicInteger(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val activeJobId = MutableStateFlow<Long?>(1L)
            val controller = ReviewFindReplaceController(
                scope = scope,
                state = state,
                currentJobId = { activeJobId.value },
                emitFeedback = { _, _, _ -> },
                debounceMs = 0L,
                previewDispatcher = Dispatchers.Default,
                ioDispatcher = Dispatchers.IO,
                onPreviewEvaluated = { passNumber.incrementAndGet() },
                onPreviewBlockVisited = {
                    if (passNumber.get() == 1) {
                        val visit = firstPassVisits.incrementAndGet()
                        if (visit == 1) {
                            firstPassStarted.countDown()
                            allowFirstPassContinue.await(2, TimeUnit.SECONDS)
                        }
                    }
                },
            )

            controller.open(manyBlocks, selectedSpineIndex = null, fallbackSearchQuery = "")
            controller.updateFindQuery("Imperador", manyBlocks, selectedSpineIndex = null)
            assertTrue(firstPassStarted.await(2, TimeUnit.SECONDS))

            // Supersede with a new query while the first pass is mid-loop
            controller.updateFindQuery("Soberano bloco 1", manyBlocks, selectedSpineIndex = null)
            allowFirstPassContinue.countDown()

            val finalState = withTimeout(2_000L) {
                state.first {
                    it.findReplace.findQuery == "Soberano bloco 1" &&
                        it.findReplace.totalMatches > 0 &&
                        it.findReplace.totalMatches < manyBlocks.size
                }
            }
            // First pass stopped cooperatively instead of scanning all 200 blocks
            assertTrue(
                "Expected superseded preview to cancel before scanning all blocks, visited=${firstPassVisits.get()}",
                firstPassVisits.get() < manyBlocks.size,
            )
            // "Soberano bloco 1" matches 1, 10..19, 100..199 = 111 blocks
            assertEquals(111, finalState.findReplace.totalMatches)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun applyBeforeDebounceFinishesRecomputesOnBackgroundAndAppliesLatestQuery() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val feedbackDeferred = CompletableDeferred<String>()
        val persistedUpdates = CopyOnWriteArrayList<BulkChunkUpdate>()
        try {
            val state = MutableStateFlow(ReviewActionState())
            val activeJobId = MutableStateFlow<Long?>(1L)
            val controller = ReviewFindReplaceController(
                scope = scope,
                state = state,
                currentJobId = { activeJobId.value },
                emitFeedback = { msg, _, _ -> feedbackDeferred.complete(msg) },
                debounceMs = 10_000L, // Long debounce ensures preview hasn't fired yet
                previewDispatcher = Dispatchers.Default,
                ioDispatcher = Dispatchers.IO,
            )

            controller.open(sampleBlocks, selectedSpineIndex = 0, fallbackSearchQuery = "")
            controller.updateFindQuery("Imperador", sampleBlocks, selectedSpineIndex = 0)
            controller.updateReplaceText("Soberano", sampleBlocks, selectedSpineIndex = 0)
            assertTrue(state.value.findReplace.previewItems.isEmpty())

            val started = controller.apply(
                targetJobId = 1L,
                blocks = sampleBlocks,
                selectedSpineIndex = 0,
                loadChunksById = { mapOf(10L to sampleChunk10()) },
                persistUpdates = { _, updates, _ -> persistedUpdates.addAll(updates) },
            )
            assertTrue(started)

            val afterApply = withTimeout(2_000L) {
                state.first { !it.findReplace.isApplying && it.findReplace.canUndoLastApply }
            }
            val feedback = withTimeout(2_000L) { feedbackDeferred.await() }
            assertFalse(afterApply.findReplace.isOpen)
            assertNotNull(controller.lastUndoCheckpoint)
            assertEquals(1, persistedUpdates.size)
            assertTrue(feedback.contains("1 ocorrência(s)"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun applyBeforeDebounceFinishesRejectsInvalidRegexWithoutTouchingDatabase() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dbCalled = AtomicInteger(0)
        try {
            val state = MutableStateFlow(ReviewActionState())
            val activeJobId = MutableStateFlow<Long?>(1L)
            val controller = ReviewFindReplaceController(
                scope = scope,
                state = state,
                currentJobId = { activeJobId.value },
                emitFeedback = { _, _, _ -> },
                debounceMs = 10_000L,
                previewDispatcher = Dispatchers.Default,
                ioDispatcher = Dispatchers.IO,
            )

            controller.open(sampleBlocks, selectedSpineIndex = null, fallbackSearchQuery = "")
            controller.setUseRegex(true, sampleBlocks, selectedSpineIndex = null)
            controller.updateFindQuery("(unclosed", sampleBlocks, selectedSpineIndex = null)
            assertNull(state.value.findReplace.patternError)

            assertTrue(
                controller.apply(
                    targetJobId = 1L,
                    blocks = sampleBlocks,
                    selectedSpineIndex = null,
                    loadChunksById = {
                        dbCalled.incrementAndGet()
                        emptyMap()
                    },
                    persistUpdates = { _, _, _ -> dbCalled.incrementAndGet() },
                ),
            )

            val afterApply = withTimeout(2_000L) {
                state.first { !it.findReplace.isApplying && it.findReplace.patternError != null }
            }
            assertNotNull(afterApply.findReplace.patternError)
            assertTrue(afterApply.findReplace.previewItems.isEmpty())
            assertEquals(0, dbCalled.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun staleApplyIsSuppressedAfterJobSwitch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val feedbackMessages = CopyOnWriteArrayList<String>()
        val persistStarted = CompletableDeferred<Unit>()
        val persistGate = CompletableDeferred<Unit>()
        val persistFinished = CompletableDeferred<Unit>()
        try {
            val state = MutableStateFlow(ReviewActionState())
            val activeJobId = MutableStateFlow<Long?>(1L)
            val controller = ReviewFindReplaceController(
                scope = scope,
                state = state,
                currentJobId = { activeJobId.value },
                emitFeedback = { msg, _, _ -> feedbackMessages.add(msg) },
                debounceMs = 0L,
                previewDispatcher = Dispatchers.Default,
                ioDispatcher = Dispatchers.IO,
            )

            controller.open(sampleBlocks, selectedSpineIndex = 0, fallbackSearchQuery = "")
            controller.updateFindQuery("Imperador", sampleBlocks, selectedSpineIndex = 0)
            controller.updateReplaceText("Soberano", sampleBlocks, selectedSpineIndex = 0)
            withTimeout(2_000L) { state.first { it.findReplace.totalMatches == 1 } }

            val started = controller.apply(
                targetJobId = 1L,
                blocks = sampleBlocks,
                selectedSpineIndex = 0,
                loadChunksById = { mapOf(10L to sampleChunk10()) },
                persistUpdates = { _, _, _ ->
                    // Simulate an in-flight blocking DB transaction that completes despite cancellation
                    withContext(NonCancellable) {
                        persistStarted.complete(Unit)
                        persistGate.await()
                        persistFinished.complete(Unit)
                    }
                },
            )
            assertTrue(started)
            withTimeout(2_000L) { persistStarted.await() }

            // Switch to job 2 while job 1's apply is inside Dispatchers.IO
            controller.reset()
            activeJobId.value = 2L

            // Allow job 1's IO work to return
            persistGate.complete(Unit)
            withTimeout(2_000L) { persistFinished.await() }
            delay(100L)

            assertNull(controller.lastUndoCheckpoint)
            assertEquals(FindReplaceState(), state.value.findReplace)
            assertTrue(feedbackMessages.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun staleUndoIsSuppressedAfterJobSwitch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val feedbackMessages = CopyOnWriteArrayList<String>()
        val undoStarted = CompletableDeferred<Unit>()
        val undoGate = CompletableDeferred<Unit>()
        val undoFinished = CompletableDeferred<Unit>()
        try {
            val state = MutableStateFlow(ReviewActionState())
            val activeJobId = MutableStateFlow<Long?>(1L)
            val controller = ReviewFindReplaceController(
                scope = scope,
                state = state,
                currentJobId = { activeJobId.value },
                emitFeedback = { msg, _, _ -> feedbackMessages.add(msg) },
                debounceMs = 0L,
                previewDispatcher = Dispatchers.Default,
                ioDispatcher = Dispatchers.IO,
            )

            // First apply on job 1 so lastUndoCheckpoint is populated
            controller.open(sampleBlocks, selectedSpineIndex = 0, fallbackSearchQuery = "")
            controller.updateFindQuery("Imperador", sampleBlocks, selectedSpineIndex = 0)
            controller.updateReplaceText("Soberano", sampleBlocks, selectedSpineIndex = 0)
            withTimeout(2_000L) { state.first { it.findReplace.totalMatches == 1 } }

            assertTrue(
                controller.apply(
                    targetJobId = 1L,
                    blocks = sampleBlocks,
                    selectedSpineIndex = 0,
                    loadChunksById = { mapOf(10L to sampleChunk10()) },
                    persistUpdates = { _, _, _ -> },
                ),
            )
            withTimeout(2_000L) { state.first { !it.findReplace.isApplying && it.findReplace.canUndoLastApply } }
            feedbackMessages.clear()

            // Start undo on job 1 and suspend inside IO
            val undoLaunched = controller.undo(
                currentUiJobId = 1L,
                persistRestore = { _, _, _ ->
                    withContext(NonCancellable) {
                        undoStarted.complete(Unit)
                        undoGate.await()
                        undoFinished.complete(Unit)
                    }
                },
            )
            assertTrue(undoLaunched)
            withTimeout(2_000L) { undoStarted.await() }

            // Switch to job 2 while job 1's undo is inside Dispatchers.IO
            controller.reset()
            activeJobId.value = 2L

            // Allow job 1's undo IO to return
            undoGate.complete(Unit)
            withTimeout(2_000L) { undoFinished.await() }
            delay(100L)

            assertNull(controller.lastUndoCheckpoint)
            assertEquals(FindReplaceState(), state.value.findReplace)
            assertTrue(feedbackMessages.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun invalidateUndoCheckpointClearsStateAndUndoSnackbarAndMakesUndoNoOp(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val actionRunner = ReviewExportActionRunner()
            val controller = ReviewFindReplaceController(
                scope = scope,
                state = actionRunner.state,
                currentJobId = { 1L },
                emitFeedback = { msg, isError, retry -> actionRunner.emitBlockFeedback(msg, isError, retry) },
                debounceMs = 0L,
                previewDispatcher = Dispatchers.Default,
                ioDispatcher = Dispatchers.IO,
            )

            controller.open(sampleBlocks, selectedSpineIndex = 0, fallbackSearchQuery = "")
            controller.updateFindQuery("Imperador", sampleBlocks, selectedSpineIndex = 0)
            controller.updateReplaceText("Soberano", sampleBlocks, selectedSpineIndex = 0)
            withTimeout(2_000L) { actionRunner.state.first { it.findReplace.totalMatches == 1 } }
            assertTrue(
                controller.apply(1L, sampleBlocks, 0, { mapOf(10L to sampleChunk10()) }, { _, _, _ -> }),
            )
            withTimeout(2_000L) {
                actionRunner.state.first {
                    !it.findReplace.isApplying &&
                        it.findReplace.canUndoLastApply &&
                        it.blockFeedback?.retryAction == ReviewBlockRetryAction.UndoFindAndReplace
                }
            }
            assertEquals(ReviewBlockRetryAction.UndoFindAndReplace, actionRunner.state.value.blockFeedback?.retryAction)

            controller.invalidateUndoCheckpoint(expectedJobId = 99L)
            assertNotNull(controller.lastUndoCheckpoint)

            controller.invalidateUndoCheckpoint(expectedJobId = 1L)
            assertNull(controller.lastUndoCheckpoint)
            assertFalse(actionRunner.state.value.findReplace.canUndoLastApply)
            assertNull(actionRunner.state.value.findReplace.lastUndoSummary)
            assertNull(actionRunner.state.value.blockFeedback)

            val restoreCalls = AtomicInteger(0)
            assertFalse(controller.undo(1L) { _, _, _ -> restoreCalls.incrementAndGet() })
            assertEquals(0, restoreCalls.get())
        } finally {
            scope.cancel()
        }
    }
}

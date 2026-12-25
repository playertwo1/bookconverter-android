package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.core.provider.DriveUploadedFile
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.DriveUploadGateway
import io.github.playertwo1.bookconverter.data.TranslationChunk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class ReviewOperationGuardsAndUndoInvalidationTest {

    private inner class ReviewRunnersHarness(
        val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    ) {
        val actionRunner = ReviewExportActionRunner()
        val activeJobId = MutableStateFlow<Long?>(1L)
        val findReplaceController = ReviewFindReplaceController(
            scope = scope,
            state = actionRunner.state,
            currentJobId = { activeJobId.value },
            emitFeedback = { msg, isError, retry -> actionRunner.emitBlockFeedback(msg, isError, retry) },
            debounceMs = 0L,
            previewDispatcher = Dispatchers.Default,
            ioDispatcher = Dispatchers.IO,
        )
        val batchRunner = ReviewBatchRetranslationRunner(scope, actionRunner.state, Dispatchers.Default)
        val singleRunner = ReviewSingleBlockRetranslationRunner(
            scope = scope,
            state = actionRunner.state,
            emitFeedback = { msg, isError, retry, clearKey ->
                actionRunner.emitBlockFeedback(msg, isError, retry, clearKey)
            },
            dispatcher = Dispatchers.Default,
        )
        val editSaveRunner = ReviewBlockEditSaveRunner(
            scope = scope,
            state = actionRunner.state,
            emitFeedback = { msg, isError, retry -> actionRunner.emitBlockFeedback(msg, isError, retry) },
            dispatcher = Dispatchers.Default,
        )
        val driveController = ReviewDriveUploadController(
            scope = scope,
            actionRunner = actionRunner,
            ioDispatcher = Dispatchers.Default,
            createDriveGateway = ::dummyDriveGateway,
        )

        val blocks = listOf(
            ReviewBlockItem(
                chunkId = 10L,
                chunkIndex = 0,
                spineIndex = 0,
                blockInChunkIndex = 0,
                globalIndex = 1,
                originalText = "The Emperor spoke.",
                translatedText = "O Imperador falou.",
                status = ChunkStatus.COMPLETED,
            ),
        )

        fun sampleChunk(): TranslationChunk = TranslationChunk(
            id = 10L,
            jobId = 1L,
            chunkIndex = 0,
            spineIndex = 0,
            startBlockIndex = 0,
            endBlockIndex = 0,
            blockCount = 1,
            sourceText = "⟦1⟧\nThe Emperor spoke.",
            translatedText = EpubExporter.encodeEditedBlocks(listOf("O Imperador falou.")),
            status = ChunkStatus.COMPLETED,
            updatedAt = 100L,
        )

        suspend fun seedUndoCheckpoint() {
            findReplaceController.open(blocks, selectedSpineIndex = 0, fallbackSearchQuery = "")
            findReplaceController.updateFindQuery("Imperador", blocks, selectedSpineIndex = 0)
            findReplaceController.updateReplaceText("Soberano", blocks, selectedSpineIndex = 0)
            withTimeout(2_000L) { actionRunner.state.first { it.findReplace.totalMatches == 1 } }
            assertTrue(
                findReplaceController.apply(
                    targetJobId = 1L,
                    blocks = blocks,
                    selectedSpineIndex = 0,
                    loadChunksById = { mapOf(10L to sampleChunk()) },
                    persistUpdates = { _, _, _ -> },
                ),
            )
            withTimeout(2_000L) {
                actionRunner.state.first { !it.findReplace.isApplying && it.findReplace.canUndoLastApply }
            }
        }

        fun close() {
            scope.cancel()
        }
    }

    private fun dummyDriveGateway(): DriveUploadGateway = object : DriveUploadGateway {
        override val isConnected: Boolean = true
        override val selectedFolderName: String = "Drive"

        override suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, file: File): DriveUploadedFile = DriveUploadedFile(id = "id-1", name = fileName, webViewLink = null)

        override suspend fun uploadToConfiguredFolder(fileName: String, mimeType: String, bytes: ByteArray): DriveUploadedFile = DriveUploadedFile(id = "id-2", name = fileName, webViewLink = null)
    }

    @Test
    fun sharedIsBusyReflectsAllActiveOperationsOnActionAndUiState() {
        assertFalse(ReviewActionState().isBusy)
        assertTrue(ReviewActionState(isExporting = true).isBusy)
        assertTrue(ReviewActionState(batchRetranslate = BatchRetranslateState(isRunning = true)).isBusy)
        assertTrue(ReviewActionState(retranslatingBlockKey = "10:0").isBusy)
        assertTrue(ReviewActionState(findReplace = FindReplaceState(isApplying = true)).isBusy)
        assertTrue(ReviewActionState(isSavingEdit = true).isBusy)

        assertFalse(ReviewExportUiState().isBusy)
        assertTrue(ReviewExportUiState(isExporting = true).isBusy)
        assertTrue(ReviewExportUiState(batchRetranslate = BatchRetranslateState(isRunning = true)).isBusy)
        assertTrue(ReviewExportUiState(retranslatingBlockKey = "10:0").isBusy)
        assertTrue(ReviewExportUiState(findReplace = FindReplaceState(isApplying = true)).isBusy)
        assertTrue(ReviewExportUiState(isSavingEdit = true).isBusy)
    }

    @Test
    fun manualEditSaveInvalidatesUndoCheckpointOnSuccessAndPreservesItOnFailure(): Unit = runBlocking {
        val harness = ReviewRunnersHarness()
        try {
            harness.seedUndoCheckpoint()

            assertTrue(
                harness.editSaveRunner.start(10L, 0, "Novo texto") {
                    throw IOException("Disco cheio")
                },
            )
            withTimeout(2_000L) {
                harness.actionRunner.state.first { !it.isSavingEdit && it.blockFeedback?.isError == true }
            }
            assertNotNull(harness.findReplaceController.lastUndoCheckpoint)
            assertTrue(harness.actionRunner.state.value.findReplace.canUndoLastApply)

            assertTrue(harness.editSaveRunner.start(10L, 0, "Novo texto") { false })
            withTimeout(2_000L) { harness.actionRunner.state.first { !it.isSavingEdit } }
            assertNotNull(harness.findReplaceController.lastUndoCheckpoint)

            val saveStarted = CompletableDeferred<Unit>()
            val releaseSave = CompletableDeferred<Unit>()
            assertTrue(
                harness.editSaveRunner.start(10L, 0, "Texto revisado") {
                    saveStarted.complete(Unit)
                    releaseSave.await()
                    harness.findReplaceController.invalidateUndoCheckpoint(expectedJobId = 1L)
                    true
                },
            )
            withTimeout(2_000L) { saveStarted.await() }
            assertTrue(harness.actionRunner.state.value.isSavingEdit)
            assertTrue(harness.actionRunner.state.value.isBusy)

            releaseSave.complete(Unit)
            val afterSave = withTimeout(2_000L) {
                harness.actionRunner.state.first {
                    !it.isSavingEdit && it.blockFeedback?.message == "Bloco atualizado com sucesso!"
                }
            }
            assertFalse(afterSave.isBusy)
            assertFalse(afterSave.findReplace.canUndoLastApply)
            assertNull(afterSave.findReplace.lastUndoSummary)
            assertNull(harness.findReplaceController.lastUndoCheckpoint)
            assertFalse(harness.findReplaceController.undo(1L) { _, _, _ -> })
        } finally {
            harness.close()
        }
    }

    @Test
    fun singleRetranslationInvalidatesUndoCheckpointOnWriteAndPreservesItOnFailure(): Unit = runBlocking {
        val harness = ReviewRunnersHarness()
        try {
            harness.seedUndoCheckpoint()

            assertTrue(harness.singleRunner.start(10L, 0) { throw IOException("Timeout de rede") })
            withTimeout(2_000L) {
                harness.actionRunner.state.first { it.retranslatingBlockKey == null && it.blockFeedback?.isError == true }
            }
            assertNotNull(harness.findReplaceController.lastUndoCheckpoint)
            assertTrue(harness.actionRunner.state.value.findReplace.canUndoLastApply)

            assertTrue(
                harness.singleRunner.start(10L, 0) {
                    harness.findReplaceController.invalidateUndoCheckpoint(expectedJobId = 1L)
                    true
                },
            )
            withTimeout(2_000L) {
                harness.actionRunner.state.first {
                    it.retranslatingBlockKey == null && it.blockFeedback?.message == "Bloco retraduzido com sucesso!"
                }
            }
            assertNull(harness.findReplaceController.lastUndoCheckpoint)
            assertFalse(harness.actionRunner.state.value.findReplace.canUndoLastApply)
            assertFalse(harness.findReplaceController.undo(1L) { _, _, _ -> })
        } finally {
            harness.close()
        }
    }

    @Test
    fun batchRetranslationInvalidatesUndoCheckpointAndDismissesUndoSnackbarOnWrite(): Unit = runBlocking {
        val harness = ReviewRunnersHarness()
        try {
            harness.seedUndoCheckpoint()

            assertTrue(
                harness.batchRunner.start(
                    targets = listOf(ReviewBlockKey(10L, 0)),
                    precheck = { throw MissingCredentialException("Sem chave") },
                    retranslateSingle = { true },
                ),
            )
            withTimeout(2_000L) {
                harness.actionRunner.state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
            }
            assertNotNull(harness.findReplaceController.lastUndoCheckpoint)
            assertEquals(
                ReviewBlockRetryAction.UndoFindAndReplace,
                harness.actionRunner.state.value.blockFeedback?.retryAction,
            )
            harness.batchRunner.dismissSummary()

            assertTrue(
                harness.batchRunner.start(
                    targets = listOf(ReviewBlockKey(10L, 0)),
                    retranslateSingle = {
                        harness.findReplaceController.invalidateUndoCheckpoint(expectedJobId = 1L)
                        true
                    },
                ),
            )
            withTimeout(2_000L) {
                harness.actionRunner.state.first { !it.batchRetranslate.isRunning && it.batchRetranslate.isFinished }
            }
            assertNull(harness.findReplaceController.lastUndoCheckpoint)
            assertFalse(harness.actionRunner.state.value.findReplace.canUndoLastApply)
            assertNull(harness.actionRunner.state.value.findReplace.lastUndoSummary)
            assertNull(harness.actionRunner.state.value.blockFeedback)
            assertFalse(harness.findReplaceController.undo(1L) { _, _, _ -> })
        } finally {
            harness.close()
        }
    }

    @Test
    fun findReplaceApplyingBlocksBatchSingleEditExportAndDriveUpload(): Unit = runBlocking {
        val harness = ReviewRunnersHarness()
        val persistStarted = CompletableDeferred<Unit>()
        val releasePersist = CompletableDeferred<Unit>()
        try {
            harness.findReplaceController.open(harness.blocks, selectedSpineIndex = 0, fallbackSearchQuery = "")
            harness.findReplaceController.updateFindQuery("Imperador", harness.blocks, selectedSpineIndex = 0)
            harness.findReplaceController.updateReplaceText("Soberano", harness.blocks, selectedSpineIndex = 0)
            withTimeout(2_000L) { harness.actionRunner.state.first { it.findReplace.totalMatches == 1 } }

            assertTrue(
                harness.findReplaceController.apply(
                    targetJobId = 1L,
                    blocks = harness.blocks,
                    selectedSpineIndex = 0,
                    loadChunksById = { mapOf(10L to harness.sampleChunk()) },
                    persistUpdates = { _, _, _ ->
                        persistStarted.complete(Unit)
                        releasePersist.await()
                    },
                ),
            )
            withTimeout(2_000L) { persistStarted.await() }
            assertTrue(harness.actionRunner.state.value.findReplace.isApplying)
            assertTrue(harness.actionRunner.state.value.isBusy)

            assertFalse(harness.batchRunner.start(listOf(ReviewBlockKey(10L, 0))) { true })
            assertFalse(harness.singleRunner.start(10L, 0) { true })
            assertFalse(harness.editSaveRunner.start(10L, 0, "Edit") { true })
            assertNull(harness.actionRunner.runExport(ReviewExportProgressLabels.EXPORT_EPUB, { "err" }) { "ok" })
            assertNull(harness.driveController.uploadToDrive("EPUB") { error("Should not run") })
            assertFalse(harness.findReplaceController.undo(1L) { _, _, _ -> })

            releasePersist.complete(Unit)
            withTimeout(2_000L) {
                harness.actionRunner.state.first { !it.findReplace.isApplying && it.findReplace.canUndoLastApply }
            }
        } finally {
            releasePersist.complete(Unit)
            harness.close()
        }
    }

    @Test
    fun allReviewRunnersEnforceSymmetricBusyGuards(): Unit = runBlocking {
        val harness = ReviewRunnersHarness()
        try {
            harness.seedUndoCheckpoint()
            val base = harness.actionRunner.state.value
            val busyStates = listOf(
                base.copy(isExporting = true),
                base.copy(batchRetranslate = BatchRetranslateState(isRunning = true)),
                base.copy(retranslatingBlockKey = "10:0"),
                base.copy(findReplace = base.findReplace.copy(isApplying = true)),
                base.copy(isSavingEdit = true),
            )

            for (busyState in busyStates) {
                harness.actionRunner.state.value = busyState
                assertTrue(harness.actionRunner.state.value.isBusy)
                assertFalse(harness.batchRunner.start(listOf(ReviewBlockKey(10L, 0))) { true })
                assertFalse(harness.singleRunner.start(10L, 0) { true })
                assertFalse(harness.editSaveRunner.start(10L, 0, "Edit") { true })
                assertNull(harness.actionRunner.runExport(ReviewExportProgressLabels.EXPORT_PDF, { "err" }) { "ok" })
                assertNull(harness.driveController.uploadToDrive("PDF") { error("Should not run") })
                assertFalse(
                    harness.findReplaceController.apply(
                        targetJobId = 1L,
                        blocks = harness.blocks,
                        selectedSpineIndex = 0,
                        loadChunksById = { mapOf(10L to harness.sampleChunk()) },
                        persistUpdates = { _, _, _ -> },
                    ),
                )
                assertFalse(harness.findReplaceController.undo(1L) { _, _, _ -> })
            }
        } finally {
            harness.close()
        }
    }
}

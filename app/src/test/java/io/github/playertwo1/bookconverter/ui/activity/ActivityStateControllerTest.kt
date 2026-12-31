package io.github.playertwo1.bookconverter.ui.activity

import io.github.playertwo1.bookconverter.data.DriveUploadStatus
import io.github.playertwo1.bookconverter.data.DriveUploadTask
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.JobWithBook
import io.github.playertwo1.bookconverter.data.TranslationJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityStateControllerTest {

    private class FakeQueueActions : ActivityQueueActions {
        val calls = mutableListOf<String>()
        var failureToThrow: Throwable? = null
        var driveMutationApplied = true

        private fun maybeThrow() {
            failureToThrow?.let { throw it }
        }

        override suspend fun pauseJob(jobId: Long) {
            calls += "pause:$jobId"
            maybeThrow()
        }

        override suspend fun resumeJob(jobId: Long, clearBudget: Boolean) {
            calls += "resume:$jobId:$clearBudget"
            maybeThrow()
        }

        override suspend fun resumeJobWithBudget(jobId: Long, newBudget: Long) {
            calls += "resumeBudget:$jobId:$newBudget"
            maybeThrow()
        }

        override suspend fun resumeJobWithCostBudget(jobId: Long, newCostBudget: Double) {
            calls += "resumeCostBudget:$jobId:$newCostBudget"
            maybeThrow()
        }

        override fun retryJobNow() {
            calls += "retryNow"
            maybeThrow()
        }

        override suspend fun cancelJob(jobId: Long) {
            calls += "cancel:$jobId"
            maybeThrow()
        }

        override suspend fun deleteJob(jobId: Long) {
            calls += "delete:$jobId"
            maybeThrow()
        }

        override suspend fun retryDriveUpload(taskId: Long): Boolean {
            calls += "retryDrive:$taskId"
            maybeThrow()
            return driveMutationApplied
        }

        override suspend fun dismissDriveUpload(taskId: Long): Boolean {
            calls += "dismissDrive:$taskId"
            maybeThrow()
            return driveMutationApplied
        }

        override suspend fun recreateDriveFolder() {
            calls += "recreateDriveFolder"
            maybeThrow()
        }
    }

    private fun sampleJob(id: Long = 1L, status: String = JobStatus.RUNNING) = JobWithBook(
        job = TranslationJob(
            id = id,
            bookId = id * 10L,
            status = status,
            provider = "OPENAI",
            modelId = "gpt-4.1-mini",
            blockTotal = 50,
            blockDone = 10,
            createdAt = 1_000L,
            updatedAt = 2_000L,
        ),
        bookTitle = "Livro $id",
        bookAuthor = "Autor $id",
    )

    private fun newController(
        jobs: List<JobWithBook> = listOf(sampleJob()),
        actions: FakeQueueActions = FakeQueueActions(),
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    ): Pair<ActivityStateController, CoroutineScope> {
        val controller = ActivityStateController(
            jobsFlow = MutableStateFlow(jobs),
            actions = actions,
            scope = scope,
            started = SharingStarted.Eagerly,
        )
        return controller to scope
    }

    @Test
    fun mutationsEmitSuccessFeedbackAndDismissClearsBanner() = runBlocking {
        val actions = FakeQueueActions()
        val (controller, scope) = newController(actions = actions)
        try {
            assertNull(controller.uiState.value.feedback)

            controller.pauseJob(1L)
            yield()
            assertEquals("Tradução pausada.", controller.uiState.value.feedback?.message)
            assertFalse(controller.uiState.value.feedback?.isError ?: true)

            controller.resumeJob(1L, clearBudget = false)
            yield()
            assertEquals("Tradução retomada e adicionada à fila.", controller.uiState.value.feedback?.message)

            controller.resumeJob(1L, clearBudget = true)
            yield()
            assertEquals("Tradução retomada sem teto de tokens.", controller.uiState.value.feedback?.message)

            controller.resumeJobWithBudget(1L, 120_000L)
            yield()
            assertTrue(controller.uiState.value.feedback?.message?.contains("120") == true)
            assertFalse(controller.uiState.value.feedback?.isError ?: true)

            controller.retryJobNow(isBatchCheck = false)
            yield()
            assertEquals("Nova tentativa iniciada.", controller.uiState.value.feedback?.message)

            controller.retryJobNow(isBatchCheck = true)
            yield()
            assertEquals("Verificação do lote iniciada.", controller.uiState.value.feedback?.message)

            controller.cancelJob(1L)
            yield()
            assertEquals("Tradução cancelada.", controller.uiState.value.feedback?.message)

            controller.deleteJob(1L)
            yield()
            assertEquals("Registro de tradução excluído.", controller.uiState.value.feedback?.message)

            controller.dismissFeedback()
            yield()
            assertNull(controller.uiState.value.feedback)
            assertEquals(1, controller.uiState.value.activeJobs.size)

            assertEquals(
                listOf(
                    "pause:1",
                    "resume:1:false",
                    "resume:1:true",
                    "resumeBudget:1:120000",
                    "retryNow",
                    "retryNow",
                    "cancel:1",
                    "delete:1",
                ),
                actions.calls,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun simulatedMutationExceptionsSurfaceErrorBanner() = runBlocking {
        val actions = FakeQueueActions().apply {
            failureToThrow = IllegalStateException("Banco de dados ocupado")
        }
        val (controller, scope) = newController(actions = actions)
        try {
            controller.pauseJob(1L)
            yield()
            val pauseBanner = controller.uiState.value.feedback
            assertNotNull(pauseBanner)
            assertTrue(pauseBanner?.isError == true)
            assertTrue(pauseBanner?.message?.contains("Banco de dados ocupado") == true)

            controller.resumeJobWithBudget(1L, 90_000L)
            yield()
            val budgetBanner = controller.uiState.value.feedback
            assertTrue(budgetBanner?.isError == true)
            assertTrue(budgetBanner?.message?.contains("Banco de dados ocupado") == true)

            controller.retryJobNow(isBatchCheck = true)
            yield()
            val retryBanner = controller.uiState.value.feedback
            assertTrue(retryBanner?.isError == true)
            assertTrue(retryBanner?.message?.contains("Banco de dados ocupado") == true)

            actions.failureToThrow = RuntimeException("")
            controller.deleteJob(1L)
            yield()
            val fallbackBanner = controller.uiState.value.feedback
            assertTrue(fallbackBanner?.isError == true)
            assertTrue(fallbackBanner?.message?.contains("Tente novamente.") == true)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancellationExceptionIsRethrownAndNotSurfacedAsErrorBanner() = runBlocking {
        val actions = FakeQueueActions().apply {
            failureToThrow = CancellationException("cancelled")
        }
        val (controller, scope) = newController(actions = actions)
        try {
            controller.pauseJob(1L)
            yield()
            assertNull(controller.uiState.value.feedback)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun observesDriveUploadQueueAndRunsDriveRecoveryMutations() = runBlocking {
        val actions = FakeQueueActions()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val driveUploads = MutableStateFlow(
            listOf(
                DriveUploadTask(
                    id = 42L,
                    jobId = 10L,
                    bookId = 100L,
                    bookTitle = "O Problema dos Três Corpos",
                    fileName = "tres-corpos.epub",
                    outputRevisionKey = "rev-1",
                    accountEmail = "user@gmail.com",
                    targetFolderId = "fold-1",
                    targetFolderName = "BookConverter",
                    status = DriveUploadStatus.FAILED_PERMANENT,
                    lastError = "Arquivo original do livro não encontrado no aparelho.",
                    createdAt = 1000L,
                    updatedAt = 2000L,
                ),
            ),
        )
        val completedUploads = MutableStateFlow(
            listOf(
                DriveUploadTask(
                    id = 43L,
                    jobId = 1L,
                    bookId = 10L,
                    bookTitle = "Fundação",
                    fileName = "fundacao.epub",
                    outputRevisionKey = "rev-2",
                    accountEmail = "user@gmail.com",
                    targetFolderId = "fold-1",
                    targetFolderName = "BookConverter",
                    status = DriveUploadStatus.COMPLETED,
                    createdAt = 1000L,
                    updatedAt = 3000L,
                ),
            ),
        )
        val controller = ActivityStateController(
            jobsFlow = MutableStateFlow(emptyList()),
            driveUploadsFlow = driveUploads,
            completedDriveUploadsFlow = completedUploads,
            actions = actions,
            scope = scope,
            started = SharingStarted.Eagerly,
        )
        try {
            val state = controller.uiState.value
            assertFalse(state.isEmpty)
            assertEquals(1, state.driveUploads.size)
            assertEquals("O Problema dos Três Corpos", state.driveUploads.first().bookTitle)
            assertEquals(DriveUploadStatus.FAILED_PERMANENT, state.driveUploads.first().status)
            assertEquals(
                "Arquivo original do livro não encontrado no aparelho.",
                state.driveUploads.first().lastError,
            )
            assertEquals("BookConverter", state.completedDriveFoldersByJobId[1L])

            controller.retryDriveUpload(42L)
            yield()
            assertEquals("Envio reagendado para o Google Drive.", controller.uiState.value.feedback?.message)

            controller.dismissDriveUpload(42L)
            yield()
            assertEquals("Item removido da fila do Google Drive.", controller.uiState.value.feedback?.message)

            controller.recreateDriveFolder()
            yield()
            assertEquals("Pasta BookConverter recriada e envios retomados.", controller.uiState.value.feedback?.message)

            assertEquals(
                listOf("retryDrive:42", "dismissDrive:42", "recreateDriveFolder"),
                actions.calls,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun driveMutationsReportWhenNothingChangedAndFlagUploadsFromAnotherAccount() = runBlocking {
        val actions = FakeQueueActions().apply { driveMutationApplied = false }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val driveUploads = MutableStateFlow(
            listOf(
                DriveUploadTask(
                    id = 42L,
                    jobId = 10L,
                    bookId = 100L,
                    bookTitle = "Duna",
                    fileName = "duna.epub",
                    outputRevisionKey = "rev-1",
                    accountEmail = "user@gmail.com",
                    targetFolderId = "fold-1",
                    targetFolderName = "BookConverter",
                    createdAt = 1000L,
                    updatedAt = 2000L,
                ),
            ),
        )
        var connectedAccount = "user@gmail.com"
        val controller = ActivityStateController(
            jobsFlow = MutableStateFlow(emptyList()),
            driveUploadsFlow = driveUploads,
            connectedDriveAccount = { connectedAccount },
            actions = actions,
            scope = scope,
            started = SharingStarted.Eagerly,
        )
        try {
            assertNull(controller.uiState.value.driveUploads.single().requiredAccountEmail)

            controller.retryDriveUpload(42L)
            yield()
            assertEquals(true, controller.uiState.value.feedback?.isError)
            controller.dismissFeedback()

            controller.dismissDriveUpload(42L)
            yield()
            assertEquals(true, controller.uiState.value.feedback?.isError)

            connectedAccount = "outra@example.com"
            driveUploads.value = driveUploads.value.map { it.copy(updatedAt = 3000L) }
            yield()
            assertEquals("user@gmail.com", controller.uiState.value.driveUploads.single().requiredAccountEmail)
        } finally {
            scope.cancel()
        }
    }
}

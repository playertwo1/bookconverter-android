package io.github.playertwo1.bookconverter.ui.activity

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
}

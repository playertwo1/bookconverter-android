package io.github.playertwo1.bookconverter.ui.activity

import io.github.playertwo1.bookconverter.data.BookTranslationSummary
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.JobStatusBucket
import io.github.playertwo1.bookconverter.data.JobWithBook
import io.github.playertwo1.bookconverter.data.TranslationJob
import io.github.playertwo1.bookconverter.ui.library.BookTranslationStatus
import io.github.playertwo1.bookconverter.ui.library.resolveBookTranslationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

class ActivityJobPartitionTest {

    private fun jobWithBook(
        id: Long,
        status: String,
        createdAt: Long = id * 1_000L,
        updatedAt: Long = id * 1_000L,
        executionMode: String = if (status == JobStatus.WAITING_BATCH) "BATCH" else "SYNC",
    ) = JobWithBook(
        job = TranslationJob(
            id = id,
            bookId = id,
            status = status,
            provider = "OPENAI",
            modelId = "gpt-4.1-mini",
            blockTotal = 120,
            blockDone = 0,
            createdAt = createdAt,
            updatedAt = updatedAt,
            executionMode = executionMode,
            remoteBatchId = if (status == JobStatus.WAITING_BATCH) "batch_$id" else null,
        ),
        bookTitle = "Livro $id",
        bookAuthor = "Autor $id",
    )

    @Test
    fun emptyListProducesEmptyUiState() {
        val state = partitionActivityJobs(emptyList())
        assertTrue(state.isEmpty)
        assertTrue(state.activeJobs.isEmpty())
        assertTrue(state.queuedJobs.isEmpty())
        assertTrue(state.historyJobs.isEmpty())
    }

    @Test
    fun waitingBatchRoutesToActiveJobsAndNeverHistory() {
        val waitingBatch = jobWithBook(id = 1L, status = JobStatus.WAITING_BATCH)
        val completed = jobWithBook(id = 2L, status = JobStatus.COMPLETED)

        val state = partitionActivityJobs(listOf(waitingBatch, completed))

        assertFalse(state.isEmpty)
        assertEquals(listOf(1L), state.activeJobs.map { it.id })
        assertTrue(state.queuedJobs.isEmpty())
        assertEquals(listOf(2L), state.historyJobs.map { it.id })
        assertTrue(state.historyJobs.none { it.status == JobStatus.WAITING_BATCH })
    }

    @Test
    fun everyJobStatusConstantMapsToExpectedBucketAndActivitySection() {
        val declaredStatusConstants = JobStatus::class.java.declaredFields
            .filter { field ->
                Modifier.isStatic(field.modifiers) &&
                    Modifier.isFinal(field.modifiers) &&
                    field.type == String::class.java
            }
            .map { it.get(null) as String }
            .toSet()

        assertEquals(10, declaredStatusConstants.size)
        assertEquals(declaredStatusConstants, JobStatus.ALL)

        val expectedBuckets = mapOf(
            JobStatus.RUNNING to JobStatusBucket.ACTIVE,
            JobStatus.WAITING_BATCH to JobStatusBucket.ACTIVE,
            JobStatus.WAITING_NETWORK to JobStatusBucket.ACTIVE,
            JobStatus.WAITING_RATE_LIMIT to JobStatusBucket.ACTIVE,
            JobStatus.PAUSED to JobStatusBucket.ACTIVE,
            JobStatus.PAUSED_BUDGET to JobStatusBucket.ACTIVE,
            JobStatus.QUEUED to JobStatusBucket.QUEUED,
            JobStatus.COMPLETED to JobStatusBucket.HISTORY,
            JobStatus.FAILED to JobStatusBucket.HISTORY,
            JobStatus.CANCELLED to JobStatusBucket.HISTORY,
        )

        assertEquals(declaredStatusConstants, expectedBuckets.keys)

        expectedBuckets.forEach { (status, expectedBucket) ->
            assertEquals("Unexpected bucket for $status", expectedBucket, JobStatus.bucketOf(status))

            val state = partitionActivityJobs(listOf(jobWithBook(id = 42L, status = status)))
            when (expectedBucket) {
                JobStatusBucket.ACTIVE -> {
                    assertEquals("Expected $status in activeJobs", listOf(42L), state.activeJobs.map { it.id })
                    assertTrue("Expected $status not in queuedJobs", state.queuedJobs.isEmpty())
                    assertTrue("Expected $status not in historyJobs", state.historyJobs.isEmpty())
                }
                JobStatusBucket.QUEUED -> {
                    assertTrue("Expected $status not in activeJobs", state.activeJobs.isEmpty())
                    assertEquals("Expected $status in queuedJobs", listOf(42L), state.queuedJobs.map { it.id })
                    assertTrue("Expected $status not in historyJobs", state.historyJobs.isEmpty())
                }
                JobStatusBucket.HISTORY -> {
                    assertTrue("Expected $status not in activeJobs", state.activeJobs.isEmpty())
                    assertTrue("Expected $status not in queuedJobs", state.queuedJobs.isEmpty())
                    assertEquals("Expected $status in historyJobs", listOf(42L), state.historyJobs.map { it.id })
                }
            }
        }
    }

    @Test
    fun bucketsAreDisjointAndCoverAllStatuses() {
        assertTrue(JobStatus.IN_PROGRESS_STATUSES.intersect(JobStatus.PAUSED_STATUSES).isEmpty())
        assertTrue(JobStatus.ACTIVE_STATUSES.intersect(JobStatus.HISTORY_STATUSES).isEmpty())
        assertFalse(JobStatus.QUEUED in JobStatus.ACTIVE_STATUSES)
        assertFalse(JobStatus.QUEUED in JobStatus.HISTORY_STATUSES)
        assertEquals(
            setOf(
                JobStatus.RUNNING,
                JobStatus.WAITING_BATCH,
                JobStatus.WAITING_NETWORK,
                JobStatus.WAITING_RATE_LIMIT,
                JobStatus.QUEUED,
            ),
            JobStatus.RUNNABLE_STATUSES,
        )
    }

    @Test
    fun activePreservesOrderQueuedSortsCreatedAscHistorySortsUpdatedDesc() {
        val jobs = listOf(
            jobWithBook(id = 1L, status = JobStatus.RUNNING, createdAt = 500L, updatedAt = 500L),
            jobWithBook(id = 2L, status = JobStatus.WAITING_BATCH, createdAt = 400L, updatedAt = 400L),
            jobWithBook(id = 3L, status = JobStatus.PAUSED, createdAt = 300L, updatedAt = 300L),
            jobWithBook(id = 4L, status = JobStatus.QUEUED, createdAt = 900L, updatedAt = 900L),
            jobWithBook(id = 5L, status = JobStatus.QUEUED, createdAt = 200L, updatedAt = 200L),
            jobWithBook(id = 6L, status = JobStatus.COMPLETED, createdAt = 100L, updatedAt = 100L),
            jobWithBook(id = 7L, status = JobStatus.CANCELLED, createdAt = 150L, updatedAt = 800L),
            jobWithBook(id = 8L, status = JobStatus.FAILED, createdAt = 120L, updatedAt = 400L),
        )

        val state = partitionActivityJobs(jobs)

        assertEquals(listOf(1L, 2L, 3L), state.activeJobs.map { it.id })
        assertEquals(listOf(5L, 4L), state.queuedJobs.map { it.id })
        assertEquals(listOf(7L, 8L, 6L), state.historyJobs.map { it.id })
    }

    @Test
    fun libraryStatusResolutionAlignsWithSharedPolicyAcrossAllTenStatuses() {
        val expectedLibraryStatuses = mapOf(
            JobStatus.RUNNING to BookTranslationStatus.InProgress(1L, 25),
            JobStatus.WAITING_BATCH to BookTranslationStatus.InProgress(1L, 25),
            JobStatus.WAITING_NETWORK to BookTranslationStatus.InProgress(1L, 25),
            JobStatus.WAITING_RATE_LIMIT to BookTranslationStatus.InProgress(1L, 25),
            JobStatus.QUEUED to BookTranslationStatus.Queued(1L),
            JobStatus.PAUSED to BookTranslationStatus.Paused(1L, 25),
            JobStatus.PAUSED_BUDGET to BookTranslationStatus.Paused(1L, 25),
            JobStatus.COMPLETED to BookTranslationStatus.Translated(1L),
            JobStatus.FAILED to BookTranslationStatus.Failed(1L, 25),
            JobStatus.CANCELLED to BookTranslationStatus.Cancelled(1L, 25),
        )

        assertEquals(JobStatus.ALL, expectedLibraryStatuses.keys)

        expectedLibraryStatuses.forEach { (status, expected) ->
            val (resolved, _) = resolveBookTranslationStatus(
                listOf(
                    BookTranslationSummary(
                        jobId = 1L,
                        bookId = 1L,
                        status = status,
                        blockDone = 25,
                        blockTotal = 100,
                        updatedAt = 1_000L,
                    ),
                ),
            )
            assertEquals("Unexpected Library status for $status", expected, resolved)
        }
    }
}

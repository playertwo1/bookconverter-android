package io.github.playertwo1.bookconverter.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class JobStatusBucket {
    ACTIVE,
    QUEUED,
    HISTORY,
}

object JobStatus {
    const val QUEUED = "QUEUED"
    const val RUNNING = "RUNNING"
    const val PAUSED = "PAUSED"
    const val WAITING_BATCH = "WAITING_BATCH"
    const val WAITING_NETWORK = "WAITING_NETWORK"
    const val WAITING_RATE_LIMIT = "WAITING_RATE_LIMIT"
    const val PAUSED_BUDGET = "PAUSED_BUDGET"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
    const val CANCELLED = "CANCELLED"

    val IN_PROGRESS_STATUSES: Set<String> = setOf(
        RUNNING,
        WAITING_BATCH,
        WAITING_NETWORK,
        WAITING_RATE_LIMIT,
    )

    val PAUSED_STATUSES: Set<String> = setOf(
        PAUSED,
        PAUSED_BUDGET,
    )

    val ACTIVE_STATUSES: Set<String> = IN_PROGRESS_STATUSES + PAUSED_STATUSES

    val RUNNABLE_STATUSES: Set<String> = IN_PROGRESS_STATUSES + QUEUED

    val HISTORY_STATUSES: Set<String> = setOf(
        COMPLETED,
        FAILED,
        CANCELLED,
    )

    val ALL: Set<String> = ACTIVE_STATUSES + QUEUED + HISTORY_STATUSES

    fun bucketOf(status: String): JobStatusBucket = when (status) {
        in ACTIVE_STATUSES -> JobStatusBucket.ACTIVE
        QUEUED -> JobStatusBucket.QUEUED
        in HISTORY_STATUSES -> JobStatusBucket.HISTORY
        else -> JobStatusBucket.HISTORY
    }
}

@Entity(
    tableName = "TranslationJob",
    foreignKeys = [
        ForeignKey(
            entity = Book::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("bookId"),
        Index("status"),
    ],
)
data class TranslationJob(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: Long,
    val status: String,
    val provider: String,
    val modelId: String,
    val effort: String? = null,
    val tokenBudget: Long? = null,
    val blockTotal: Int,
    val blockDone: Int = 0,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val failureReason: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val seriesId: Long? = null,
    val glossaryVersion: Int? = null,
    val glossarySnapshot: String? = null,
    val styleNotesSnapshot: String? = null,
    val customInstructionsSnapshot: String? = null,
    @ColumnInfo(defaultValue = "'SYNC'")
    val executionMode: String = "SYNC",
    val remoteBatchId: String? = null,
    @ColumnInfo(defaultValue = "0")
    val useSlidingWindowContext: Boolean = false,
    @ColumnInfo(defaultValue = "3")
    val slidingWindowParagraphLimit: Int = 3,
    val moneyBudget: Double? = null,
    val budgetCurrency: String? = null,
    val inputPricePerMillion: Double? = null,
    val outputPricePerMillion: Double? = null,
    val temperature: Double? = null,
    val topP: Double? = null,
)

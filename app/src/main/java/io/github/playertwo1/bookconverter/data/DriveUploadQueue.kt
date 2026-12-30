package io.github.playertwo1.bookconverter.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

object DriveUploadStatus {
    const val PENDING = "PENDING"
    const val UPLOADING = "UPLOADING"
    const val NEEDS_RECONNECT = "NEEDS_RECONNECT"
    const val FOLDER_INACCESSIBLE = "FOLDER_INACCESSIBLE"
    const val COMPLETED = "COMPLETED"
    const val FAILED_RETRYABLE = "FAILED_RETRYABLE"
    const val FAILED_PERMANENT = "FAILED_PERMANENT"
    const val CANCELLED = "CANCELLED"
}

@Entity(
    tableName = "DriveUploadTask",
    foreignKeys = [
        ForeignKey(
            entity = TranslationJob::class,
            parentColumns = ["id"],
            childColumns = ["jobId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["accountEmail", "jobId", "outputRevisionKey"], unique = true),
        Index(value = ["jobId"]),
        Index(value = ["status"]),
    ],
)
data class DriveUploadTask(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val jobId: Long,
    val bookId: Long,
    val bookTitle: String,
    val fileName: String,
    val outputRevisionKey: String,
    val accountEmail: String,
    val targetFolderId: String,
    val targetFolderName: String,
    val remoteFileId: String? = null,
    val status: String = DriveUploadStatus.PENDING,
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

@Dao
interface DriveUploadDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(task: DriveUploadTask): Long

    @Query("SELECT * FROM DriveUploadTask ORDER BY createdAt DESC, id DESC")
    fun observeAll(): Flow<List<DriveUploadTask>>

    @Query(
        "SELECT * FROM DriveUploadTask WHERE status IN ('PENDING', 'UPLOADING', 'NEEDS_RECONNECT', 'FOLDER_INACCESSIBLE', 'FAILED_RETRYABLE', 'FAILED_PERMANENT') " +
            "ORDER BY createdAt ASC, id ASC",
    )
    fun observePendingTasks(): Flow<List<DriveUploadTask>>

    @Query(
        "SELECT * FROM DriveUploadTask WHERE accountEmail = :accountEmail AND status = 'PENDING' " +
            "ORDER BY createdAt ASC, id ASC",
    )
    suspend fun pendingForAccount(accountEmail: String): List<DriveUploadTask>

    @Query(
        "SELECT * FROM DriveUploadTask WHERE status IN ('PENDING', 'UPLOADING') ORDER BY createdAt ASC, id ASC",
    )
    suspend fun activeTasks(): List<DriveUploadTask>

    @Query("SELECT * FROM DriveUploadTask WHERE id = :id")
    suspend fun byId(id: Long): DriveUploadTask?

    @Query(
        "UPDATE DriveUploadTask SET status = :status, attemptCount = :attemptCount, lastError = :lastError, updatedAt = :updatedAt WHERE id = :id",
    )
    suspend fun markStatus(
        id: Long,
        status: String,
        attemptCount: Int,
        lastError: String?,
        updatedAt: Long,
    ): Int

    @Query(
        "UPDATE DriveUploadTask SET status = 'COMPLETED', remoteFileId = :remoteFileId, lastError = NULL, updatedAt = :updatedAt WHERE id = :id",
    )
    suspend fun markCompleted(id: Long, remoteFileId: String?, updatedAt: Long): Int

    @Query("UPDATE DriveUploadTask SET status = 'PENDING', updatedAt = :updatedAt WHERE status = 'UPLOADING'")
    suspend fun resetStaleUploading(updatedAt: Long): Int

    @Query(
        "UPDATE DriveUploadTask SET status = 'CANCELLED', updatedAt = :updatedAt " +
            "WHERE accountEmail = :accountEmail AND status IN ('PENDING', 'UPLOADING', 'NEEDS_RECONNECT', 'FOLDER_INACCESSIBLE', 'FAILED_RETRYABLE')",
    )
    suspend fun cancelPendingForAccount(accountEmail: String, updatedAt: Long): Int

    @Query(
        "UPDATE DriveUploadTask SET targetFolderId = :folderId, targetFolderName = :folderName, " +
            "status = CASE WHEN status = 'FOLDER_INACCESSIBLE' THEN 'PENDING' ELSE status END, " +
            "lastError = CASE WHEN status = 'FOLDER_INACCESSIBLE' THEN NULL ELSE lastError END, " +
            "updatedAt = :updatedAt " +
            "WHERE accountEmail = :accountEmail AND status IN ('PENDING', 'FOLDER_INACCESSIBLE', 'FAILED_RETRYABLE')",
    )
    suspend fun updateFolderForAccount(
        accountEmail: String,
        folderId: String,
        folderName: String,
        updatedAt: Long,
    ): Int

    @Query(
        "UPDATE DriveUploadTask SET status = 'PENDING', attemptCount = 0, lastError = NULL, updatedAt = :updatedAt " +
            "WHERE accountEmail = :accountEmail AND status IN ('NEEDS_RECONNECT', 'FAILED_RETRYABLE')",
    )
    suspend fun requeueRecoverableForAccount(accountEmail: String, updatedAt: Long): Int

    @Query(
        "UPDATE DriveUploadTask SET status = 'PENDING', attemptCount = 0, lastError = NULL, updatedAt = :updatedAt " +
            "WHERE id = :id AND status IN ('FAILED_RETRYABLE', 'FAILED_PERMANENT', 'NEEDS_RECONNECT', 'FOLDER_INACCESSIBLE')",
    )
    suspend fun retryTask(id: Long, updatedAt: Long): Int

    @Query(
        "UPDATE DriveUploadTask SET status = 'CANCELLED', updatedAt = :updatedAt " +
            "WHERE id = :id AND status IN ('PENDING', 'NEEDS_RECONNECT', 'FOLDER_INACCESSIBLE', 'FAILED_RETRYABLE', 'FAILED_PERMANENT')",
    )
    suspend fun dismissTask(id: Long, updatedAt: Long): Int
}

fun DriveUploadDao.observeCompletedTasks(): Flow<List<DriveUploadTask>> = observeAll().map { tasks ->
    tasks.filter { it.status == DriveUploadStatus.COMPLETED }
        .sortedWith(compareByDescending<DriveUploadTask> { it.updatedAt }.thenByDescending { it.id })
}

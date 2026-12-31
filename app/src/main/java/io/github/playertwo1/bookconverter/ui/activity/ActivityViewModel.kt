package io.github.playertwo1.bookconverter.ui.activity

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.translate.DEFAULT_PRICING_CURRENCY
import io.github.playertwo1.bookconverter.core.translate.formatMoney
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.DriveUploadCoordinator
import io.github.playertwo1.bookconverter.data.DriveUploadStatus
import io.github.playertwo1.bookconverter.data.DriveUploadTask
import io.github.playertwo1.bookconverter.data.GoogleDriveSettings
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.JobStatusBucket
import io.github.playertwo1.bookconverter.data.JobWithBook
import io.github.playertwo1.bookconverter.ui.count
import io.github.playertwo1.bookconverter.worker.QueueManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ActivityFeedbackBanner(
    val message: String,
    val isError: Boolean = false,
)

data class DriveUploadItemUi(
    val id: Long,
    val jobId: Long,
    val bookId: Long,
    val bookTitle: String,
    val fileName: String,
    val targetFolderName: String,
    val status: String,
    val lastError: String?,
    val updatedAt: Long,
    /** Set when the task belongs to an account other than the connected one, so it cannot progress. */
    val requiredAccountEmail: String? = null,
)

data class ActivityUiState(
    val activeJobs: List<JobWithBook> = emptyList(),
    val queuedJobs: List<JobWithBook> = emptyList(),
    val historyJobs: List<JobWithBook> = emptyList(),
    val driveUploads: List<DriveUploadItemUi> = emptyList(),
    val completedDriveFoldersByJobId: Map<Long, String> = emptyMap(),
    val isEmpty: Boolean = true,
    val feedback: ActivityFeedbackBanner? = null,
)

fun partitionActivityJobs(jobs: List<JobWithBook>): ActivityUiState {
    val active = mutableListOf<JobWithBook>()
    val queued = mutableListOf<JobWithBook>()
    val history = mutableListOf<JobWithBook>()

    for (job in jobs) {
        when (JobStatus.bucketOf(job.status)) {
            JobStatusBucket.ACTIVE -> active.add(job)
            JobStatusBucket.QUEUED -> queued.add(job)
            JobStatusBucket.HISTORY -> history.add(job)
        }
    }

    queued.sortBy { it.createdAt }
    history.sortByDescending { it.updatedAt }

    return ActivityUiState(
        activeJobs = active,
        queuedJobs = queued,
        historyJobs = history,
        isEmpty = jobs.isEmpty(),
    )
}

internal fun DriveUploadTask.toDriveUploadItemUi(connectedAccountEmail: String?): DriveUploadItemUi = DriveUploadItemUi(
    id = id,
    jobId = jobId,
    bookId = bookId,
    bookTitle = bookTitle,
    fileName = fileName,
    targetFolderName = targetFolderName,
    status = status,
    lastError = lastError,
    updatedAt = updatedAt,
    requiredAccountEmail = accountEmail.takeIf { it != connectedAccountEmail },
)

private const val DRIVE_ITEM_CHANGED_MESSAGE = "O envio já começou ou não está mais na fila."

internal interface ActivityQueueActions {
    suspend fun pauseJob(jobId: Long)
    suspend fun resumeJob(jobId: Long, clearBudget: Boolean)
    suspend fun resumeJobWithBudget(jobId: Long, newBudget: Long)
    suspend fun resumeJobWithCostBudget(jobId: Long, newCostBudget: Double) = Unit
    fun retryJobNow()
    suspend fun cancelJob(jobId: Long)
    suspend fun deleteJob(jobId: Long)
    suspend fun retryDriveUpload(taskId: Long): Boolean = false
    suspend fun dismissDriveUpload(taskId: Long): Boolean = false
    suspend fun recreateDriveFolder() = Unit
}

internal class ActivityStateController(
    jobsFlow: Flow<List<JobWithBook>>,
    driveUploadsFlow: Flow<List<DriveUploadTask>> = flowOf(emptyList()),
    completedDriveUploadsFlow: Flow<List<DriveUploadTask>> = flowOf(emptyList()),
    private val connectedDriveAccount: () -> String? = { null },
    private val actions: ActivityQueueActions,
    private val scope: CoroutineScope,
    started: SharingStarted = SharingStarted.WhileSubscribed(5000),
) {
    private val feedbackFlow = MutableStateFlow<ActivityFeedbackBanner?>(null)

    val uiState: StateFlow<ActivityUiState> = combine(
        jobsFlow,
        driveUploadsFlow,
        completedDriveUploadsFlow,
        feedbackFlow,
    ) { jobs, driveTasks, completedTasks, feedback ->
        val connectedAccount = connectedDriveAccount()
        val uploadItems = driveTasks.map { it.toDriveUploadItemUi(connectedAccount) }
        val completedFolders = buildMap {
            for (task in completedTasks) {
                putIfAbsent(task.jobId, task.targetFolderName)
            }
        }
        val partitioned = partitionActivityJobs(jobs)
        partitioned.copy(
            driveUploads = uploadItems,
            completedDriveFoldersByJobId = completedFolders,
            isEmpty = jobs.isEmpty() && uploadItems.isEmpty(),
            feedback = feedback,
        )
    }.stateIn(
        scope = scope,
        started = started,
        initialValue = ActivityUiState(),
    )

    fun dismissFeedback() {
        feedbackFlow.value = null
    }

    fun pauseJob(jobId: Long) {
        runMutation(
            successMessage = "Tradução pausada.",
            errorPrefix = "Não foi possível pausar a tradução:",
        ) {
            actions.pauseJob(jobId)
        }
    }

    fun resumeJob(jobId: Long, clearBudget: Boolean = false) {
        val successMessage = if (clearBudget) {
            "Tradução retomada sem teto de tokens."
        } else {
            "Tradução retomada e adicionada à fila."
        }
        runMutation(
            successMessage = successMessage,
            errorPrefix = "Não foi possível retomar a tradução:",
        ) {
            actions.resumeJob(jobId, clearBudget)
        }
    }

    fun resumeJobWithBudget(jobId: Long, newBudget: Long) {
        runMutation(
            successMessage = "Teto atualizado para ${count(newBudget)} tokens e tradução retomada.",
            errorPrefix = "Não foi possível atualizar o teto:",
        ) {
            actions.resumeJobWithBudget(jobId, newBudget)
        }
    }

    fun resumeJobWithCostBudget(
        jobId: Long,
        newCostBudget: Double,
        currency: String = DEFAULT_PRICING_CURRENCY,
    ) {
        runMutation(
            successMessage = "Teto atualizado para ${formatMoney(newCostBudget, currency)} e tradução retomada.",
            errorPrefix = "Não foi possível atualizar o teto:",
        ) {
            actions.resumeJobWithCostBudget(jobId, newCostBudget)
        }
    }

    fun retryJobNow(isBatchCheck: Boolean = false) {
        val successMessage = if (isBatchCheck) {
            "Verificação do lote iniciada."
        } else {
            "Nova tentativa iniciada."
        }
        val errorPrefix = if (isBatchCheck) {
            "Não foi possível verificar o lote:"
        } else {
            "Não foi possível tentar novamente:"
        }
        runMutation(
            successMessage = successMessage,
            errorPrefix = errorPrefix,
        ) {
            actions.retryJobNow()
        }
    }

    fun cancelJob(jobId: Long) {
        runMutation(
            successMessage = "Tradução cancelada.",
            errorPrefix = "Não foi possível cancelar a tradução:",
        ) {
            actions.cancelJob(jobId)
        }
    }

    fun deleteJob(jobId: Long) {
        runMutation(
            successMessage = "Registro de tradução excluído.",
            errorPrefix = "Não foi possível excluir o registro:",
        ) {
            actions.deleteJob(jobId)
        }
    }

    fun retryDriveUpload(taskId: Long) {
        runMutation(
            successMessage = "Envio reagendado para o Google Drive.",
            errorPrefix = "Não foi possível reagendar o envio:",
        ) {
            check(actions.retryDriveUpload(taskId)) { DRIVE_ITEM_CHANGED_MESSAGE }
        }
    }

    fun dismissDriveUpload(taskId: Long) {
        runMutation(
            successMessage = "Item removido da fila do Google Drive.",
            errorPrefix = "Não foi possível dispensar o envio:",
        ) {
            check(actions.dismissDriveUpload(taskId)) { DRIVE_ITEM_CHANGED_MESSAGE }
        }
    }

    fun recreateDriveFolder() {
        runMutation(
            successMessage = "Pasta BookConverter recriada e envios retomados.",
            errorPrefix = "Não foi possível recriar a pasta:",
        ) {
            actions.recreateDriveFolder()
        }
    }

    private fun runMutation(
        successMessage: String,
        errorPrefix: String,
        block: suspend () -> Unit,
    ) {
        scope.launch {
            runCatching { block() }
                .onSuccess {
                    feedbackFlow.value = ActivityFeedbackBanner(message = successMessage, isError = false)
                }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    val detail = e.message?.takeIf { it.isNotBlank() } ?: "Tente novamente."
                    feedbackFlow.value = ActivityFeedbackBanner(
                        message = "$errorPrefix $detail",
                        isError = true,
                    )
                }
        }
    }
}

class ActivityViewModel(app: Application) : AndroidViewModel(app) {
    private val db = AppDatabase.get(app)
    private val dao = db.translations()
    private val driveUploadsDao = db.driveUploads()
    private val driveSettings = GoogleDriveSettings(app)
    private val driveUploadCoordinator = DriveUploadCoordinator(app, db, driveSettings)
    private val controller = ActivityStateController(
        jobsFlow = dao.observeAllJobsWithBook(),
        driveUploadsFlow = driveUploadsDao.observePendingTasks(),
        completedDriveUploadsFlow = driveUploadsDao.observeAll().map { tasks ->
            tasks.filter { it.status == DriveUploadStatus.COMPLETED }
        },
        connectedDriveAccount = { driveSettings.accountEmail.takeIf { driveSettings.isConnected } },
        actions = object : ActivityQueueActions {
            override suspend fun pauseJob(jobId: Long) {
                QueueManager.pauseJob(getApplication(), jobId)
            }

            override suspend fun resumeJob(jobId: Long, clearBudget: Boolean) {
                QueueManager.resumeJob(getApplication(), jobId, clearBudget)
            }

            override suspend fun resumeJobWithBudget(jobId: Long, newBudget: Long) {
                QueueManager.resumeJobWithBudget(getApplication(), jobId, newBudget)
            }

            override suspend fun resumeJobWithCostBudget(jobId: Long, newCostBudget: Double) {
                QueueManager.resumeJobWithCostBudget(getApplication(), jobId, newCostBudget)
            }

            override fun retryJobNow() {
                QueueManager.enqueue(getApplication())
            }

            override suspend fun cancelJob(jobId: Long) {
                QueueManager.cancelJob(getApplication(), jobId)
            }

            override suspend fun deleteJob(jobId: Long) {
                QueueManager.deleteJob(getApplication(), jobId)
            }

            override suspend fun retryDriveUpload(taskId: Long): Boolean = driveUploadCoordinator.retryTask(taskId)

            override suspend fun dismissDriveUpload(taskId: Long): Boolean = driveUploadCoordinator.dismissTask(taskId)

            override suspend fun recreateDriveFolder() {
                driveUploadCoordinator.recreateFolderAndResume()
            }
        },
        scope = viewModelScope,
    )

    val uiState: StateFlow<ActivityUiState> = controller.uiState

    fun dismissFeedback() = controller.dismissFeedback()

    fun pauseJob(jobId: Long) = controller.pauseJob(jobId)

    fun resumeJob(jobId: Long, clearBudget: Boolean = false) = controller.resumeJob(jobId, clearBudget)

    fun resumeJobWithBudget(jobId: Long, newBudget: Long) = controller.resumeJobWithBudget(jobId, newBudget)

    fun resumeJobWithCostBudget(
        jobId: Long,
        newCostBudget: Double,
        currency: String = DEFAULT_PRICING_CURRENCY,
    ) = controller.resumeJobWithCostBudget(jobId, newCostBudget, currency)

    fun retryJobNow(isBatchCheck: Boolean = false) = controller.retryJobNow(isBatchCheck)

    fun cancelJob(jobId: Long) = controller.cancelJob(jobId)

    fun deleteJob(jobId: Long) = controller.deleteJob(jobId)

    fun retryDriveUpload(taskId: Long) = controller.retryDriveUpload(taskId)

    fun dismissDriveUpload(taskId: Long) = controller.dismissDriveUpload(taskId)

    fun recreateDriveFolder() = controller.recreateDriveFolder()
}

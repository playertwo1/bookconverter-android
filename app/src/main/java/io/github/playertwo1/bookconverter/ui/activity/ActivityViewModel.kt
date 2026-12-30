package io.github.playertwo1.bookconverter.ui.activity

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.core.translate.ModelPricing
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.DriveUploadCoordinator
import io.github.playertwo1.bookconverter.data.DriveUploadTask
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.JobStatusBucket
import io.github.playertwo1.bookconverter.data.JobWithBook
import io.github.playertwo1.bookconverter.data.observeCompletedTasks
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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ActivityFeedbackBanner(
    val message: String,
    val isError: Boolean = false,
)

data class ActivityUiState(
    val activeJobs: List<JobWithBook> = emptyList(),
    val queuedJobs: List<JobWithBook> = emptyList(),
    val historyJobs: List<JobWithBook> = emptyList(),
    val driveUploads: List<DriveUploadTask> = emptyList(),
    val completedDriveJobIds: Set<Long> = emptySet(),
    val isEmpty: Boolean = true,
    val feedback: ActivityFeedbackBanner? = null,
)

fun partitionActivityJobs(
    jobs: List<JobWithBook>,
    driveUploads: List<DriveUploadTask> = emptyList(),
    completedDriveJobIds: Set<Long> = emptySet(),
): ActivityUiState {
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
        driveUploads = driveUploads,
        completedDriveJobIds = completedDriveJobIds,
        isEmpty = jobs.isEmpty() && driveUploads.isEmpty(),
    )
}

internal interface ActivityQueueActions {
    suspend fun pauseJob(jobId: Long)
    suspend fun resumeJob(jobId: Long, clearBudget: Boolean)
    suspend fun resumeJobWithBudget(jobId: Long, newBudget: Long)
    suspend fun resumeJobWithMoneyBudget(jobId: Long, newMoneyBudget: Double) {}
    fun retryJobNow()
    suspend fun cancelJob(jobId: Long)
    suspend fun deleteJob(jobId: Long)
    suspend fun retryDriveUpload(taskId: Long) {}
    suspend fun dismissDriveUpload(taskId: Long) {}
}

internal class ActivityStateController(
    jobsFlow: Flow<List<JobWithBook>>,
    private val actions: ActivityQueueActions,
    private val scope: CoroutineScope,
    driveUploadsFlow: Flow<List<DriveUploadTask>> = flowOf(emptyList()),
    completedDriveTasksFlow: Flow<List<DriveUploadTask>> = flowOf(emptyList()),
    started: SharingStarted = SharingStarted.WhileSubscribed(5000),
) {
    private val feedbackFlow = MutableStateFlow<ActivityFeedbackBanner?>(null)

    val uiState: StateFlow<ActivityUiState> = combine(
        jobsFlow,
        driveUploadsFlow,
        completedDriveTasksFlow,
        feedbackFlow,
    ) { jobs, driveUploads, completedDriveTasks, feedback ->
        partitionActivityJobs(
            jobs = jobs,
            driveUploads = driveUploads,
            completedDriveJobIds = completedDriveTasks.mapTo(linkedSetOf()) { it.jobId },
        ).copy(feedback = feedback)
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
            "Tradução retomada sem teto."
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

    fun resumeJobWithMoneyBudget(jobId: Long, newMoneyBudget: Double, currency: String) {
        val formatted = ModelPricing.formatMoney(newMoneyBudget, currency)
        runMutation(
            successMessage = "Teto atualizado para $formatted e tradução retomada.",
            errorPrefix = "Não foi possível atualizar o teto:",
        ) {
            actions.resumeJobWithMoneyBudget(jobId, newMoneyBudget)
        }
    }

    fun retryDriveUpload(taskId: Long) {
        runMutation(
            successMessage = "Envio ao Google Drive reagendado.",
            errorPrefix = "Não foi possível reagendar o envio:",
        ) {
            actions.retryDriveUpload(taskId)
        }
    }

    fun dismissDriveUpload(taskId: Long) {
        runMutation(
            successMessage = "Envio ao Google Drive dispensado.",
            errorPrefix = "Não foi possível dispensar o envio:",
        ) {
            actions.dismissDriveUpload(taskId)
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
    private val driveDao = db.driveUploads()
    private val controller = ActivityStateController(
        jobsFlow = dao.observeAllJobsWithBook(),
        driveUploadsFlow = driveDao.observePendingTasks(),
        completedDriveTasksFlow = driveDao.observeCompletedTasks(),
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

            override suspend fun resumeJobWithMoneyBudget(jobId: Long, newMoneyBudget: Double) {
                QueueManager.resumeJobWithMoneyBudget(getApplication(), jobId, newMoneyBudget)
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

            override suspend fun retryDriveUpload(taskId: Long) {
                DriveUploadCoordinator(getApplication()).retryTask(taskId)
            }

            override suspend fun dismissDriveUpload(taskId: Long) {
                DriveUploadCoordinator(getApplication()).dismissTask(taskId)
            }
        },
        scope = viewModelScope,
    )

    val uiState: StateFlow<ActivityUiState> = controller.uiState

    fun dismissFeedback() = controller.dismissFeedback()

    fun pauseJob(jobId: Long) = controller.pauseJob(jobId)

    fun resumeJob(jobId: Long, clearBudget: Boolean = false) = controller.resumeJob(jobId, clearBudget)

    fun resumeJobWithBudget(jobId: Long, newBudget: Long) = controller.resumeJobWithBudget(jobId, newBudget)

    fun resumeJobWithMoneyBudget(jobId: Long, newMoneyBudget: Double, currency: String) = controller.resumeJobWithMoneyBudget(jobId, newMoneyBudget, currency)

    fun retryDriveUpload(taskId: Long) = controller.retryDriveUpload(taskId)

    fun dismissDriveUpload(taskId: Long) = controller.dismissDriveUpload(taskId)

    fun retryJobNow(isBatchCheck: Boolean = false) = controller.retryJobNow(isBatchCheck)

    fun cancelJob(jobId: Long) = controller.cancelJob(jobId)

    fun deleteJob(jobId: Long) = controller.deleteJob(jobId)
}

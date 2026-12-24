package io.github.playertwo1.bookconverter.ui.activity

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.playertwo1.bookconverter.data.AppDatabase
import io.github.playertwo1.bookconverter.data.JobStatus
import io.github.playertwo1.bookconverter.data.JobStatusBucket
import io.github.playertwo1.bookconverter.data.JobWithBook
import io.github.playertwo1.bookconverter.worker.QueueManager
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ActivityUiState(
    val activeJobs: List<JobWithBook> = emptyList(),
    val queuedJobs: List<JobWithBook> = emptyList(),
    val historyJobs: List<JobWithBook> = emptyList(),
    val isEmpty: Boolean = true,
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

class ActivityViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = AppDatabase.get(app).translations()

    val uiState: StateFlow<ActivityUiState> = dao.observeAllJobsWithBook()
        .map(::partitionActivityJobs)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = ActivityUiState(),
        )

    fun pauseJob(jobId: Long) {
        viewModelScope.launch {
            QueueManager.pauseJob(getApplication(), jobId)
        }
    }

    fun resumeJob(jobId: Long, clearBudget: Boolean = false) {
        viewModelScope.launch {
            QueueManager.resumeJob(getApplication(), jobId, clearBudget)
        }
    }

    fun cancelJob(jobId: Long) {
        viewModelScope.launch {
            QueueManager.cancelJob(getApplication(), jobId)
        }
    }

    fun deleteJob(jobId: Long) {
        viewModelScope.launch {
            QueueManager.deleteJob(getApplication(), jobId)
        }
    }
}

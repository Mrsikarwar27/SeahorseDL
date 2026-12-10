package com.seahorsedl.app.ui.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.seahorsedl.app.data.db.DownloadTaskEntity
import com.seahorsedl.app.data.model.DownloadStatus
import com.seahorsedl.app.data.model.ProgressSnapshot
import com.seahorsedl.app.data.repository.DownloadRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class TaskUiItem(
    val task: DownloadTaskEntity,
    val snapshot: ProgressSnapshot?
)

data class TasksUiState(
    val loading: Boolean = true,
    val items: List<TaskUiItem> = emptyList()
) {
    val hasFailed: Boolean
        get() = items.any { it.task.status == DownloadStatus.FAILED }

    val isEmpty: Boolean
        get() = !loading && items.isEmpty()
}

@HiltViewModel
class TasksViewModel @Inject constructor(
    private val repository: DownloadRepository
) : ViewModel() {

    val uiState: StateFlow<TasksUiState> = combine(
        repository.tasks,
        repository.progress
    ) { tasks, progress ->
        val ordered = tasks.sortedWith(
            compareBy(
                {
                    when (it.status) {
                        DownloadStatus.DOWNLOADING -> 0
                        DownloadStatus.QUEUED -> 1
                        DownloadStatus.PAUSED -> 2
                        DownloadStatus.FAILED -> 3
                        else -> 4
                    }
                },
                { it.createdAt }
            )
        )
        TasksUiState(
            loading = false,
            items = ordered.map { TaskUiItem(it, progress[it.id]) }
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = TasksUiState()
    )

    fun pause(taskId: String) = repository.pause(taskId)

    fun resume(taskId: String) = repository.resume(taskId)

    fun cancel(taskId: String) = repository.cancel(taskId)

    fun retry(taskId: String) = repository.retry(taskId)

    fun retryAllFailed() = repository.retryAllFailed()
}

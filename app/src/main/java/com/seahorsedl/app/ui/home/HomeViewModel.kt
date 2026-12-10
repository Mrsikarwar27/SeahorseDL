package com.seahorsedl.app.ui.home

import android.content.Context
import android.os.Environment
import android.os.StatFs
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.seahorsedl.app.data.db.DownloadTaskEntity
import com.seahorsedl.app.data.db.HistoryEntity
import com.seahorsedl.app.data.model.DownloadStatus
import com.seahorsedl.app.data.model.DownloadSwitches
import com.seahorsedl.app.data.model.ProgressSnapshot
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.model.VideoInfo
import com.seahorsedl.app.data.repository.DownloadRepository
import com.seahorsedl.app.data.repository.HistoryRepository
import com.seahorsedl.app.engine.ErrorMapper
import com.seahorsedl.app.engine.UrlValidator
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import javax.inject.Inject

data class HomeUiState(
    val url: String = "",
    val urlError: String? = null,
    val isAnalyzing: Boolean = false,
    val sheetInfo: VideoInfo? = null,
    val defaultPreset: QualityPreset = QualityPreset.VIDEO_720,
    val platform: UrlValidator.Platform = UrlValidator.Platform.YOUTUBE,
    val errorMessage: String? = null,
    val navigateToPlaylist: String? = null,
    val queuedCount: Int? = null,
    val isLoadingHome: Boolean = true,
    val downloadsToday: Int = 0,
    val totalSavedBytes: Long = 0L,
    val storageFreeBytes: Long = 0L,
    val storageTotalBytes: Long = 0L,
    val recent: List<HistoryEntity> = emptyList(),
    val activeTask: DownloadTaskEntity? = null,
    val activeProgress: ProgressSnapshot? = null,
    val latestCompleted: HistoryEntity? = null
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: DownloadRepository,
    private val historyRepository: HistoryRepository,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val preset = repository.defaultPreset()
            _uiState.update { it.copy(defaultPreset = preset) }
        }

        viewModelScope.launch {
            combine(repository.tasks, repository.progress) { tasks, progress ->
                val active = tasks.firstOrNull { it.status == DownloadStatus.DOWNLOADING }
                    ?: tasks.firstOrNull { it.status == DownloadStatus.QUEUED }
                active to active?.let { progress[it.id] }
            }.collect { (task, snapshot) ->
                _uiState.update {
                    it.copy(
                        isLoadingHome = false,
                        activeTask = task,
                        activeProgress = snapshot
                    )
                }
            }
        }

        viewModelScope.launch {
            historyRepository.history.collect { history ->
                val todayStart = startOfToday()
                val downloadsToday = history.count { it.completedAt >= todayStart }
                val totalSaved = history.sumOf { it.sizeBytes }
                _uiState.update {
                    it.copy(
                        isLoadingHome = false,
                        downloadsToday = downloadsToday,
                        totalSavedBytes = totalSaved,
                        recent = history.take(RECENT_LIMIT),
                        latestCompleted = history.firstOrNull()
                    )
                }
                refreshStorage()
            }
        }
    }

    fun onUrlChange(value: String) {
        val detected = (UrlValidator.validate(value) as? UrlValidator.Result.Valid)?.platform
        _uiState.update {
            it.copy(
                url = value,
                urlError = null,
                platform = detected ?: it.platform
            )
        }
    }

    fun onSharedUrl(value: String) {
        onUrlChange(value)
    }

    fun onPlatformSelected(platform: UrlValidator.Platform) {
        _uiState.update { it.copy(platform = platform) }
    }

    fun selectDefaultPreset(preset: QualityPreset) {
        _uiState.update { it.copy(defaultPreset = preset) }
        viewModelScope.launch { repository.setDefaultPreset(preset) }
    }

    fun analyze() {
        val state = _uiState.value
        if (state.isAnalyzing) return

        when (val validation = UrlValidator.validate(state.url)) {
            is UrlValidator.Result.Invalid -> {
                _uiState.update { it.copy(urlError = validation.message) }
            }

            is UrlValidator.Result.Valid -> {
                _uiState.update {
                    it.copy(
                        url = validation.normalizedUrl,
                        urlError = null,
                        platform = validation.platform,
                        isAnalyzing = true,
                        errorMessage = null
                    )
                }
                viewModelScope.launch {
                    val result = repository.fetchInfo(validation.normalizedUrl)
                    result.fold(
                        onSuccess = { info ->
                            if (info.isPlaylist) {
                                _uiState.update {
                                    it.copy(isAnalyzing = false, navigateToPlaylist = info.url)
                                }
                            } else {
                                _uiState.update {
                                    it.copy(isAnalyzing = false, sheetInfo = info)
                                }
                            }
                        },
                        onFailure = { throwable ->
                            _uiState.update {
                                it.copy(
                                    isAnalyzing = false,
                                    errorMessage = ErrorMapper.toUserMessage(throwable.message)
                                )
                            }
                        }
                    )
                }
            }
        }
    }

    fun dismissSheet() {
        _uiState.update { it.copy(sheetInfo = null) }
    }

    fun download(preset: QualityPreset, switches: DownloadSwitches) {
        val info = _uiState.value.sheetInfo ?: return
        viewModelScope.launch {
            runCatching { repository.enqueueSingle(info, preset, switches) }
                .onSuccess { count ->
                    _uiState.update { it.copy(sheetInfo = null, queuedCount = count) }
                }
                .onFailure { throwable ->
                    _uiState.update {
                        it.copy(
                            sheetInfo = null,
                            errorMessage = ErrorMapper.toUserMessage(throwable.message)
                        )
                    }
                }
        }
    }

    fun pauseTask(taskId: String) = repository.pause(taskId)

    fun cancelTask(taskId: String) = repository.cancel(taskId)

    fun showMessage(message: String) {
        _uiState.update { it.copy(errorMessage = message) }
    }

    fun consumeError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun consumePlaylistNavigation() {
        _uiState.update { it.copy(navigateToPlaylist = null) }
    }

    fun consumeQueued() {
        _uiState.update { it.copy(queuedCount = null) }
    }

    private suspend fun refreshStorage() {
        val storage = withContext(Dispatchers.IO) {
            runCatching {
                val stat = StatFs(Environment.getDataDirectory().path)
                stat.availableBytes to stat.totalBytes
            }.getOrNull()
        } ?: return
        _uiState.update {
            it.copy(
                storageFreeBytes = storage.first,
                storageTotalBytes = storage.second
            )
        }
    }

    private fun startOfToday(): Long {
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return calendar.timeInMillis
    }

    private companion object {
        const val RECENT_LIMIT = 5
    }
}

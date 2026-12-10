package com.seahorsedl.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.seahorsedl.app.data.db.DownloadTaskEntity
import com.seahorsedl.app.data.db.HistoryEntity
import com.seahorsedl.app.data.model.DownloadStatus
import com.seahorsedl.app.data.model.ProgressSnapshot
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.model.VideoInfo
import com.seahorsedl.app.data.repository.DownloadRepository
import com.seahorsedl.app.data.repository.HistoryRepository
import com.seahorsedl.app.engine.ErrorMapper
import com.seahorsedl.app.engine.UrlValidator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class HomeUiState(
    val url: String = "",
    val urlError: String? = null,
    val isAnalyzing: Boolean = false,
    val sheetInfo: VideoInfo? = null,
    val lastPreset: QualityPreset = QualityPreset.VIDEO_720,
    val errorMessage: String? = null,
    val navigateToPlaylist: String? = null,
    val downloadStarted: Boolean = false,
    val isLoadingHome: Boolean = true,
    val activeTasks: List<DownloadTaskEntity> = emptyList(),
    val progress: Map<String, ProgressSnapshot> = emptyMap(),
    val recent: List<HistoryEntity> = emptyList()
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: DownloadRepository,
    private val historyRepository: HistoryRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private var autoFetchJob: Job? = null
    private var lastAutoFetchedUrl: String? = null
    private var requestSeq = 0

    init {
        viewModelScope.launch {
            val preset = repository.lastPreset()
            _uiState.update { it.copy(lastPreset = preset) }
        }

        viewModelScope.launch {
            combine(repository.tasks, repository.progress) { tasks, progress ->
                val active = tasks.filter {
                    it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED
                }
                active to progress
            }.collect { (tasks, progress) ->
                _uiState.update {
                    it.copy(
                        isLoadingHome = false,
                        activeTasks = tasks,
                        progress = progress
                    )
                }
            }
        }

        viewModelScope.launch {
            historyRepository.history.collect { history ->
                _uiState.update {
                    it.copy(
                        isLoadingHome = false,
                        recent = history.take(RECENT_LIMIT)
                    )
                }
            }
        }
    }

    /**
     * A valid link is fetched automatically: prefetch starts as soon as the URL looks
     * valid, then the prepared metadata opens the download sheet with no extra tap.
     */
    fun onUrlChange(value: String) {
        val validation = UrlValidator.validate(value)
        _uiState.update { it.copy(url = value, urlError = null) }

        autoFetchJob?.cancel()
        val seq = ++requestSeq
        if (validation is UrlValidator.Result.Valid) {
            if (validation.normalizedUrl != lastAutoFetchedUrl) {
                autoFetchJob = viewModelScope.launch {
                    delay(AUTO_FETCH_DEBOUNCE_MILLIS)
                    if (seq != requestSeq) return@launch
                    fetchAndOpen(validation, isAuto = true, seq = seq)
                }
            }
        } else {
            _uiState.update { it.copy(isAnalyzing = false) }
        }
    }

    fun onSharedUrl(value: String) {
        onUrlChange(value)
    }

    /** Paste always fetches immediately, even for a URL that was analysed before. */
    fun onPaste(value: String) {
        val firstUrl = UrlValidator.firstUrl(value) ?: value
        onUrlChange(firstUrl)
        if (UrlValidator.validate(firstUrl) is UrlValidator.Result.Valid) {
            analyze()
        }
    }

    /** Manual action for the Download button / keyboard Go. Always re-opens the sheet. */
    fun analyze() {
        when (val validation = UrlValidator.validate(_uiState.value.url)) {
            is UrlValidator.Result.Invalid -> {
                _uiState.update { it.copy(urlError = validation.message) }
            }

            is UrlValidator.Result.Valid -> {
                autoFetchJob?.cancel()
                val seq = ++requestSeq
                lastAutoFetchedUrl = validation.normalizedUrl
                _uiState.update { it.copy(url = validation.normalizedUrl) }
                viewModelScope.launch {
                    fetchAndOpen(validation, isAuto = false, seq = seq)
                }
            }
        }
    }

    private suspend fun fetchAndOpen(
        validation: UrlValidator.Result.Valid,
        isAuto: Boolean,
        seq: Int
    ) {
        lastAutoFetchedUrl = validation.normalizedUrl
        if (seq != requestSeq) return
        _uiState.update { it.copy(isAnalyzing = true, errorMessage = null) }

        val result = repository.fetchInfo(validation.normalizedUrl)
        if (seq != requestSeq) return
        result.fold(
            onSuccess = { info ->
                if (info.isPlaylist) {
                    _uiState.update {
                        it.copy(isAnalyzing = false, navigateToPlaylist = validation.normalizedUrl)
                    }
                } else {
                    _uiState.update {
                        it.copy(isAnalyzing = false, sheetInfo = info)
                    }
                }
            },
            onFailure = { throwable ->
                if (!isAuto) {
                    _uiState.update {
                        it.copy(
                            isAnalyzing = false,
                            errorMessage = ErrorMapper.toUserMessage(throwable.message)
                        )
                    }
                } else {
                    _uiState.update { it.copy(isAnalyzing = false) }
                }
            }
        )
    }

    fun dismissSheet() {
        _uiState.update { it.copy(sheetInfo = null) }
    }

    fun download(preset: QualityPreset) {
        val info = _uiState.value.sheetInfo ?: return
        viewModelScope.launch {
            runCatching { repository.enqueueSingle(info, preset) }
                .onSuccess {
                    runCatching { repository.setLastPreset(preset) }
                    _uiState.update {
                        it.copy(
                            sheetInfo = null,
                            lastPreset = preset,
                            downloadStarted = true
                        )
                    }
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

    fun showMessage(message: String) {
        _uiState.update { it.copy(errorMessage = message) }
    }

    fun consumeError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun consumePlaylistNavigation() {
        _uiState.update { it.copy(navigateToPlaylist = null) }
    }

    fun consumeDownloadStarted() {
        _uiState.update { it.copy(downloadStarted = false) }
    }

    private companion object {
        const val RECENT_LIMIT = 3
        const val AUTO_FETCH_DEBOUNCE_MILLIS = 350L
    }
}

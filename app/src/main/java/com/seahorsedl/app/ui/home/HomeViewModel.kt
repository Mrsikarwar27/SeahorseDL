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
                fetchAndOpen(validation, isAuto = false, seq = seq)
            }
        }
    }

    private fun fetchAndOpen(
        validation: UrlValidator.Result.Valid,
        isAuto: Boolean,
        seq: Int
    ) {
        val url = validation.normalizedUrl
        lastAutoFetchedUrl = url
        if (seq != requestSeq) return

        // 1. Check if we already have fully cached VideoInfo (with sizes)
        val cached = repository.getCachedInfo(url)
        if (cached != null && !cached.isPlaylist) {
            _uiState.update {
                it.copy(
                    isAnalyzing = false,
                    sheetInfo = cached,
                    errorMessage = null
                )
            }
            return
        }

        // 2. Build initial lightweight VideoInfo for instant sheet presentation (< 300ms)
        val platform = validation.platform
        val initialTitle = when (platform) {
            UrlValidator.Platform.YOUTUBE -> "YouTube Video"
            UrlValidator.Platform.INSTAGRAM -> "Instagram Reel"
        }
        val initialThumb = if (platform == UrlValidator.Platform.YOUTUBE) {
            com.seahorsedl.app.engine.LightweightMetadataFetcher.extractYouTubeThumbnail(url)
        } else null

        val initialInfo = VideoInfo(
            url = url,
            id = com.seahorsedl.app.engine.LightweightMetadataFetcher.extractYouTubeId(url) ?: "",
            title = initialTitle,
            channel = null,
            thumbnailUrl = initialThumb,
            durationSeconds = null,
            isPlaylist = false,
            entries = emptyList(),
            sizes = emptyMap()
        )

        // 3. Open sheet immediately
        _uiState.update {
            it.copy(
                isAnalyzing = false,
                sheetInfo = initialInfo,
                errorMessage = null
            )
        }

        // 4. Lightweight HTTP fetch for YouTube (oEmbed) to update title & thumbnail without yt-dlp
        if (platform == UrlValidator.Platform.YOUTUBE) {
            viewModelScope.launch {
                val oembed = com.seahorsedl.app.engine.LightweightMetadataFetcher.fetchYouTubeOEmbed(url)
                if (seq == requestSeq && oembed != null) {
                    _uiState.update { state ->
                        val current = state.sheetInfo
                        if (current != null && current.url == url) {
                            val updated = current.copy(
                                title = oembed.title.ifBlank { current.title },
                                channel = oembed.authorName ?: current.channel,
                                thumbnailUrl = oembed.thumbnailUrl ?: current.thumbnailUrl
                            )
                            state.copy(sheetInfo = updated)
                        } else {
                            state
                        }
                    }
                }
            }
        }

        // 5. Background yt-dlp fetch for full sizes and playlist detection
        viewModelScope.launch {
            val result = repository.fetchInfo(url)
            if (seq != requestSeq) return@launch
            result.fold(
                onSuccess = { fullInfo ->
                    if (fullInfo.isPlaylist) {
                        _uiState.update {
                            it.copy(
                                sheetInfo = null,
                                navigateToPlaylist = url
                            )
                        }
                    } else {
                        _uiState.update { state ->
                            val current = state.sheetInfo
                            if (current != null && current.url == url) {
                                val mergedTitle = if (fullInfo.title.isNotBlank() &&
                                    fullInfo.title != "YouTube Video" &&
                                    fullInfo.title != "Instagram Reel"
                                ) fullInfo.title else current.title

                                val mergedInfo = current.copy(
                                    id = fullInfo.id.ifBlank { current.id },
                                    title = mergedTitle,
                                    channel = fullInfo.channel ?: current.channel,
                                    thumbnailUrl = fullInfo.thumbnailUrl ?: current.thumbnailUrl,
                                    durationSeconds = fullInfo.durationSeconds ?: current.durationSeconds,
                                    sizes = fullInfo.sizes
                                )
                                state.copy(sheetInfo = mergedInfo)
                            } else {
                                state
                            }
                        }
                    }
                },
                onFailure = { throwable ->
                    if (!isAuto && _uiState.value.sheetInfo == null) {
                        _uiState.update {
                            it.copy(
                                errorMessage = ErrorMapper.toUserMessage(throwable.message)
                            )
                        }
                    }
                }
            )
        }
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

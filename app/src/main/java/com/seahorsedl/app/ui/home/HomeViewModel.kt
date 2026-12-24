package com.seahorsedl.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.seahorsedl.app.data.db.DownloadTaskEntity
import com.seahorsedl.app.data.db.HistoryEntity
import com.seahorsedl.app.data.model.DownloadStatus
import com.seahorsedl.app.data.model.MediaSlide
import com.seahorsedl.app.data.model.DownloadProgress
import com.seahorsedl.app.data.model.PostType
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.model.VideoInfo
import com.seahorsedl.app.data.repository.DownloadRepository
import com.seahorsedl.app.data.repository.HistoryRepository
import com.seahorsedl.app.engine.ErrorMapper
import com.seahorsedl.app.engine.LightweightMetadataFetcher
import com.seahorsedl.app.engine.SeahorseTrace
import com.seahorsedl.app.engine.SheetPreview
import com.seahorsedl.app.engine.SheetUiState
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
    val pendingUrl: String? = null,
    val urlError: String? = null,
    val isAnalyzing: Boolean = false,
    val sheetInfo: VideoInfo? = null,
    val lastPreset: QualityPreset = QualityPreset.VIDEO_720,
    val errorMessage: String? = null,
    val canRetry: Boolean = false,
    val navigateToPlaylist: String? = null,
    val downloadStarted: Boolean = false,
    val isLoadingHome: Boolean = true,
    val activeTasks: List<DownloadTaskEntity> = emptyList(),
    val progress: Map<String, DownloadProgress> = emptyMap(),
    val recent: List<HistoryEntity> = emptyList(),
    val sheetState: SheetUiState? = null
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
    private var startingDownload = false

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

    /** A typed or pasted URL opens the fixed quality sheet after a short debounce. */
    fun onUrlChange(value: String) {
        val validation = UrlValidator.validate(value)
        _uiState.update { it.copy(url = value, urlError = null, canRetry = false) }

        when (validation) {
            is UrlValidator.Result.Valid -> {
                if (validation.normalizedUrl != lastAutoFetchedUrl) {
                    autoFetchJob?.cancel()
                    autoFetchJob = null
                    val seq = ++requestSeq
                    openForValidation(validation, seq)
                }
            }

            is UrlValidator.Result.Invalid -> {
                autoFetchJob?.cancel()
                autoFetchJob = null
                requestSeq++
                _uiState.update { it.copy(isAnalyzing = false, sheetInfo = null, sheetState = null) }
            }
        }
    }

    /**
     * One entry point for shared links and pasted links. It opens the quality sheet
     * at once and never starts a download by itself.
     */
    fun onLinkReceived(rawText: String?) {
        val text = rawText?.trim().orEmpty()
        if (text.isBlank()) return
        val url = UrlValidator.firstUrl(text) ?: text
        SeahorseTrace.reset()
        SeahorseTrace.mark("url_detected")
        autoFetchJob?.cancel()
        autoFetchJob = null
        val seq = ++requestSeq
        _uiState.update {
            it.copy(
                url = url,
                pendingUrl = url,
                urlError = null,
                canRetry = false
            )
        }
        when (val validation = UrlValidator.validate(url)) {
            is UrlValidator.Result.Invalid -> {
                _uiState.update {
                    it.copy(
                        urlError = validation.message,
                        isAnalyzing = false,
                        sheetInfo = null,
                        sheetState = null
                    )
                }
            }

            is UrlValidator.Result.Valid -> {
                _uiState.update {
                    it.copy(url = validation.normalizedUrl, pendingUrl = validation.normalizedUrl)
                }
                openForValidation(validation, seq)
            }
        }
    }

    /** Manual action for the Download button / keyboard Go. */
    fun analyze() {
        when (val validation = UrlValidator.validate(_uiState.value.url)) {
            is UrlValidator.Result.Invalid -> {
                _uiState.update { it.copy(urlError = validation.message) }
            }

            is UrlValidator.Result.Valid -> {
                autoFetchJob?.cancel()
                autoFetchJob = null
                val seq = ++requestSeq
                _uiState.update { it.copy(url = validation.normalizedUrl) }
                openForValidation(validation, seq)
            }
        }
    }

    private fun openForValidation(validation: UrlValidator.Result.Valid, seq: Int) {
        val url = validation.normalizedUrl
        if (seq != requestSeq) return
        lastAutoFetchedUrl = url
        if (validation.platform == UrlValidator.Platform.YOUTUBE) {
            // Extraction starts in the background immediately; the sheet does not wait.
            runCatching { repository.prefetchNative(url) }
        }
        if (validation.platform == UrlValidator.Platform.INSTAGRAM && isInstagramPostUrl(url)) {
            // Instagram photo and carousel posts keep the existing slide grid flow.
            extractPhotoThenOpen(url, seq)
        } else {
            openQualitySheet(url, validation.platform, seq)
        }
    }

    /** Opens the sheet at once with no yt-dlp extraction before it appears. */
    private fun openQualitySheet(
        url: String,
        platform: UrlValidator.Platform,
        seq: Int
    ) {
        val cached = runCatching { repository.getCachedInfo(url) }.getOrNull()
        val host = hostOf(url)
        val initialTitle = cached?.title?.takeIf { it.isNotBlank() }
            ?: host.ifBlank { "Video" }
        val initialThumb = cached?.thumbnailUrl
            ?: if (platform == UrlValidator.Platform.YOUTUBE) {
                LightweightMetadataFetcher.extractYouTubeThumbnail(url)
            } else null
        val preview = SheetPreview(
            url = url,
            title = initialTitle,
            thumbnailUrl = initialThumb,
            channel = cached?.channel,
            durationSeconds = cached?.durationSeconds,
            host = host
        )
        _uiState.update {
            it.copy(
                isAnalyzing = false,
                sheetInfo = null,
                sheetState = SheetUiState(url, preview),
                errorMessage = null,
                canRetry = false
            )
        }

        // Fast title from oEmbed. It never blocks the sheet.
        if (platform == UrlValidator.Platform.YOUTUBE && cached?.title.isNullOrBlank()) {
            viewModelScope.launch {
                val oembed = LightweightMetadataFetcher.fetchYouTubeOEmbed(url)
                if (seq == requestSeq && oembed != null) {
                    _uiState.update { state ->
                        val sheet = state.sheetState
                        if (sheet != null && sheet.url == url) {
                            state.copy(
                                sheetState = sheet.copy(
                                    preview = sheet.preview.copy(
                                        title = oembed.title.ifBlank { sheet.preview.title },
                                        channel = oembed.authorName ?: sheet.preview.channel,
                                        thumbnailUrl = sheet.preview.thumbnailUrl ?: oembed.thumbnailUrl
                                    )
                                )
                            )
                        } else {
                            state
                        }
                    }
                }
            }
        }
    }

    /** Photo/carousel posts need their slide list before the photo grid can open. */
    private fun extractPhotoThenOpen(url: String, seq: Int) {
        _uiState.update {
            it.copy(
                isAnalyzing = true,
                sheetInfo = null,
                sheetState = null,
                errorMessage = null,
                canRetry = false
            )
        }
        autoFetchJob?.cancel()
        autoFetchJob = viewModelScope.launch {
            val result = try {
                repository.fetchInfo(url)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                Result.failure(t)
            }
            if (seq != requestSeq) return@launch
            result.fold(
                onSuccess = { info ->
                    when {
                        info.isPhotoPost -> _uiState.update {
                            it.copy(
                                isAnalyzing = false,
                                sheetInfo = info,
                                sheetState = null
                            )
                        }

                        info.isPlaylist -> _uiState.update {
                            it.copy(
                                isAnalyzing = false,
                                sheetInfo = null,
                                sheetState = null,
                                navigateToPlaylist = url
                            )
                        }

                        else -> {
                            val preview = SheetPreview(
                                url = url,
                                title = info.title.ifBlank { hostOf(url) },
                                thumbnailUrl = info.thumbnailUrl,
                                channel = info.channel,
                                durationSeconds = info.durationSeconds,
                                host = hostOf(url)
                            )
                            _uiState.update {
                                it.copy(
                                    isAnalyzing = false,
                                    sheetInfo = null,
                                    sheetState = SheetUiState(url, preview)
                                )
                            }
                        }
                    }
                },
                onFailure = { error ->
                    if (seq == requestSeq) {
                        val failure = ErrorMapper.classify(error.message, isInstagram = true)
                        _uiState.update {
                            it.copy(
                                isAnalyzing = false,
                                sheetInfo = null,
                                sheetState = null,
                                errorMessage = failure.message,
                                canRetry = failure.retryable
                            )
                        }
                    }
                }
            )
        }
    }

    fun dismissSheet() {
        autoFetchJob?.cancel()
        autoFetchJob = null
        requestSeq++
        _uiState.update {
            it.copy(
                sheetInfo = null,
                sheetState = null,
                pendingUrl = null,
                isAnalyzing = false
            )
        }
    }

    /** The user picked a quality. Extraction and download run in the download job. */
    fun downloadFromSheet(preset: QualityPreset) {
        val sheet = _uiState.value.sheetState ?: return
        val preview = sheet.preview
        val info = VideoInfo(
            url = sheet.url,
            id = LightweightMetadataFetcher.extractYouTubeId(sheet.url) ?: "",
            title = preview.title.ifBlank { preview.host.ifBlank { "Video" } },
            channel = preview.channel,
            thumbnailUrl = preview.thumbnailUrl,
            durationSeconds = preview.durationSeconds,
            isPlaylist = false,
            entries = emptyList(),
            sizes = emptyMap(),
            availableHeights = emptySet(),
            postType = PostType.VIDEO
        )
        startDownload(info, preset)
    }

    private fun startDownload(info: VideoInfo, preset: QualityPreset) {
        if (startingDownload) return
        startingDownload = true
        SeahorseTrace.mark("download_tapped", preset.key)
        viewModelScope.launch {
            runCatching { repository.enqueueSingle(info, preset) }
                .onSuccess {
                    runCatching { repository.setLastPreset(preset) }
                    startingDownload = false
                    _uiState.update {
                        it.copy(
                            sheetInfo = null,
                            sheetState = null,
                            pendingUrl = null,
                            lastPreset = preset,
                            downloadStarted = true
                        )
                    }
                }
                .onFailure { throwable ->
                    startingDownload = false
                    _uiState.update {
                        it.copy(
                            sheetInfo = null,
                            sheetState = null,
                            errorMessage = ErrorMapper.toUserMessage(throwable.message),
                            canRetry = true
                        )
                    }
                }
        }
    }

    private fun hostOf(url: String): String = runCatching {
        java.net.URI(url).host?.removePrefix("www.") ?: ""
    }.getOrDefault("")

    private fun isInstagramPostUrl(url: String): Boolean =
        Regex("""(?:instagram\.com|instagr\.am)/(?:p|tv|share)/""").containsMatchIn(url)

    fun downloadSlides(slides: List<MediaSlide>) {
        val info = _uiState.value.sheetInfo ?: return
        if (slides.isEmpty()) return
        viewModelScope.launch {
            val preset = _uiState.value.lastPreset
            runCatching { repository.enqueueSlides(info, slides, preset) }
                .onSuccess { count ->
                    if (count <= 0) {
                        _uiState.update {
                            it.copy(
                                sheetInfo = null,
                                sheetState = null,
                                errorMessage = "Couldn't prepare these photos. Please try again.",
                                canRetry = true
                            )
                        }
                        return@onSuccess
                    }
                    _uiState.update {
                        it.copy(
                            sheetInfo = null,
                            sheetState = null,
                            pendingUrl = null,
                            downloadStarted = true,
                            errorMessage = null,
                            canRetry = false
                        )
                    }
                }
                .onFailure { throwable ->
                    _uiState.update {
                        it.copy(
                            sheetInfo = null,
                            errorMessage = ErrorMapper.toUserMessage(throwable.message),
                            canRetry = true
                        )
                    }
                }
        }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(errorMessage = message, canRetry = false) }
    }

    fun consumeError() {
        _uiState.update { it.copy(errorMessage = null, canRetry = false) }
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

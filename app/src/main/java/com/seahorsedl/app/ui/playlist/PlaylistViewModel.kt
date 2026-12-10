package com.seahorsedl.app.ui.playlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.seahorsedl.app.data.model.DownloadSwitches
import com.seahorsedl.app.data.model.PlaylistEntry
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.repository.DownloadRepository
import com.seahorsedl.app.data.repository.HistoryRepository
import com.seahorsedl.app.engine.ErrorMapper
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PlaylistItemUi(
    val entry: PlaylistEntry,
    val downloaded: Boolean
)

data class PlaylistUiState(
    val loading: Boolean = true,
    val errorMessage: String? = null,
    val title: String = "",
    val items: List<PlaylistItemUi> = emptyList(),
    val selected: Set<String> = emptySet(),
    val preset: QualityPreset = QualityPreset.VIDEO_720,
    val isDownloading: Boolean = false,
    val enqueuedCount: Int? = null
) {
    val selectableItems: List<PlaylistItemUi>
        get() = items.filter { !it.downloaded }

    val selectedItems: List<PlaylistItemUi>
        get() = selectableItems.filter { it.entry.url in selected }

    val selectedCount: Int
        get() = selectedItems.size

    val allSelected: Boolean
        get() = selectableItems.isNotEmpty() && selectableItems.all { it.entry.url in selected }
}

@HiltViewModel
class PlaylistViewModel @Inject constructor(
    private val repository: DownloadRepository,
    private val historyRepository: HistoryRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(PlaylistUiState())
    val uiState: StateFlow<PlaylistUiState> = _uiState.asStateFlow()

    private var loadedUrl: String? = null
    private var downloadedUrls: Set<String> = emptySet()

    init {
        viewModelScope.launch {
            historyRepository.downloadedUrls.collect { urls ->
                downloadedUrls = urls.toSet()
                _uiState.update { state ->
                    state.copy(
                        items = state.items.map { it.copy(downloaded = it.entry.url in downloadedUrls) },
                        selected = state.selected - downloadedUrls
                    )
                }
            }
        }
    }

    fun load(url: String, force: Boolean = false) {
        if (!force && loadedUrl == url) return
        loadedUrl = url
        viewModelScope.launch {
            _uiState.update {
                it.copy(loading = true, errorMessage = null)
            }
            val defaultPreset = repository.defaultPreset()
            repository.fetchInfo(url).fold(
                onSuccess = { info ->
                    val entries = if (info.isPlaylist) {
                        info.entries
                    } else {
                        listOf(
                            PlaylistEntry(
                                url = info.url,
                                id = info.id,
                                title = info.title,
                                thumbnailUrl = info.thumbnailUrl,
                                durationSeconds = info.durationSeconds,
                                sizes = info.sizes
                            )
                        )
                    }
                    _uiState.update { state ->
                        state.copy(
                            loading = false,
                            errorMessage = null,
                            title = info.title.ifBlank { "Playlist" },
                            preset = defaultPreset,
                            items = entries.map {
                                PlaylistItemUi(it, it.url in downloadedUrls)
                            },
                            selected = entries
                                .filter { it.url !in downloadedUrls }
                                .map { it.url }
                                .toSet()
                        )
                    }
                },
                onFailure = { throwable ->
                    _uiState.update {
                        it.copy(
                            loading = false,
                            errorMessage = ErrorMapper.toUserMessage(throwable.message)
                        )
                    }
                }
            )
        }
    }

    fun retryLoad() {
        loadedUrl?.let { load(it, force = true) }
    }

    fun toggle(url: String) {
        _uiState.update { state ->
            if (state.items.firstOrNull { it.entry.url == url }?.downloaded == true) return@update state
            val selected = if (url in state.selected) state.selected - url else state.selected + url
            state.copy(selected = selected)
        }
    }

    fun toggleSelectAll() {
        _uiState.update { state ->
            val selected = if (state.allSelected) {
                emptySet()
            } else {
                state.selectableItems.map { it.entry.url }.toSet()
            }
            state.copy(selected = selected)
        }
    }

    fun selectNone() {
        _uiState.update { it.copy(selected = emptySet()) }
    }

    fun setPreset(preset: QualityPreset) {
        _uiState.update { it.copy(preset = preset) }
    }

    fun download() {
        val state = _uiState.value
        val targets = state.selectedItems
        if (targets.isEmpty() || state.isDownloading) return
        viewModelScope.launch {
            _uiState.update { it.copy(isDownloading = true) }
            val count = repository.enqueuePlaylist(
                entries = targets.map { it.entry },
                preset = state.preset,
                switches = DownloadSwitches.None
            )
            _uiState.update { it.copy(isDownloading = false, enqueuedCount = count) }
        }
    }

    fun consumeEnqueued() {
        _uiState.update { it.copy(enqueuedCount = null) }
    }
}

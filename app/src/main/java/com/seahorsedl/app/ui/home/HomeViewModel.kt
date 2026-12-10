package com.seahorsedl.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.seahorsedl.app.data.model.DownloadSwitches
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.model.VideoInfo
import com.seahorsedl.app.data.repository.DownloadRepository
import com.seahorsedl.app.engine.ErrorMapper
import com.seahorsedl.app.engine.UrlValidator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class HomeUiState(
    val url: String = "",
    val urlError: String? = null,
    val isAnalyzing: Boolean = false,
    val sheetInfo: VideoInfo? = null,
    val defaultPreset: QualityPreset = QualityPreset.VIDEO_720,
    val errorMessage: String? = null,
    val navigateToPlaylist: String? = null,
    val queuedCount: Int? = null
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: DownloadRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val preset = repository.defaultPreset()
            _uiState.update { it.copy(defaultPreset = preset) }
        }
    }

    fun onUrlChange(value: String) {
        _uiState.update { it.copy(url = value, urlError = null) }
    }

    fun onSharedUrl(value: String) {
        _uiState.update { it.copy(url = value, urlError = null) }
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

    fun consumeError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun consumePlaylistNavigation() {
        _uiState.update { it.copy(navigateToPlaylist = null) }
    }

    fun consumeQueued() {
        _uiState.update { it.copy(queuedCount = null) }
    }
}

package com.seahorsedl.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.seahorsedl.app.data.datastore.AppSettings
import com.seahorsedl.app.data.datastore.SettingsRepository
import com.seahorsedl.app.data.datastore.ThemeMode
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.engine.YtDlpEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val engineVersion: String? = null,
    val isUpdatingEngine: Boolean = false,
    val message: String? = null
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val engine: YtDlpEngine
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { it.copy(settings = settings) }
            }
        }
        viewModelScope.launch {
            val version = engine.getVersion()
            _uiState.update { it.copy(engineVersion = version) }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDynamicColor(enabled) }
    }

    fun setDownloadFolder(uri: String?) {
        viewModelScope.launch { settingsRepository.setDownloadFolder(uri) }
    }

    fun setDefaultPreset(preset: QualityPreset) {
        viewModelScope.launch { settingsRepository.setDefaultPreset(preset) }
    }

    fun updateEngine() {
        if (_uiState.value.isUpdatingEngine) return
        _uiState.update { it.copy(isUpdatingEngine = true, message = null) }
        viewModelScope.launch {
            val result = engine.updateEngine()
            settingsRepository.setLastEngineUpdateCheck(System.currentTimeMillis())
            result.fold(
                onSuccess = { version ->
                    _uiState.update {
                        it.copy(
                            isUpdatingEngine = false,
                            engineVersion = version,
                            message = "Engine updated to $version"
                        )
                    }
                },
                onFailure = {
                    _uiState.update {
                        it.copy(
                            isUpdatingEngine = false,
                            message = "Couldn't update the engine. Check your connection."
                        )
                    }
                }
            )
        }
    }

    fun refreshVersion() {
        viewModelScope.launch {
            val version = engine.getVersion()
            _uiState.update { it.copy(engineVersion = version) }
        }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(message = null) }
    }
}

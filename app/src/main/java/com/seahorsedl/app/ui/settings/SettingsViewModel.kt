package com.seahorsedl.app.ui.settings

import android.os.Environment
import android.os.StatFs
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.seahorsedl.app.data.datastore.AppSettings
import com.seahorsedl.app.data.datastore.EngineChannel
import com.seahorsedl.app.data.datastore.SettingsRepository
import com.seahorsedl.app.data.datastore.ThemeMode
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.repository.UpdateRepository
import com.seahorsedl.app.engine.YtDlpEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val engineVersion: String? = null,
    val appVersionName: String = "",
    val appVersionCode: Long = 0L,
    val availableUpdateVersion: String? = null,
    val isCheckingUpdate: Boolean = false,
    val updateCheckToast: String? = null,
    val isUpdatingEngine: Boolean = false,
    val storageFreeBytes: Long = 0L,
    val storageTotalBytes: Long = 0L,
    val message: String? = null
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val updateRepository: UpdateRepository,
    private val engine: YtDlpEngine
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        SettingsUiState(
            appVersionName = updateRepository.installedVersionName(),
            appVersionCode = updateRepository.installedVersionCode()
        )
    )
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
        viewModelScope.launch {
            updateRepository.updateState.collect { shared ->
                _uiState.update {
                    it.copy(
                        appVersionName = shared.installedVersionName,
                        appVersionCode = shared.installedVersionCode,
                        availableUpdateVersion = shared.availableUpdate?.versionName,
                        isCheckingUpdate = shared.checking
                    )
                }
            }
        }
        refreshStorage()
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setDownloadFolder(uri: String?) {
        viewModelScope.launch { settingsRepository.setDownloadFolder(uri) }
    }

    fun setDefaultPreset(preset: QualityPreset) {
        viewModelScope.launch { settingsRepository.setDefaultPreset(preset) }
    }

    fun setEngineChannel(channel: EngineChannel) {
        viewModelScope.launch { settingsRepository.setEngineChannel(channel) }
    }

    fun refreshStorage() {
        viewModelScope.launch {
            val storage = withContext(Dispatchers.IO) {
                runCatching {
                    val stat = StatFs(Environment.getDataDirectory().path)
                    stat.availableBytes to stat.totalBytes
                }.getOrNull()
            } ?: return@launch
            _uiState.update {
                it.copy(
                    storageFreeBytes = storage.first,
                    storageTotalBytes = storage.second
                )
            }
        }
    }

    fun updateEngine() {
        if (_uiState.value.isUpdatingEngine) return
        if (engine.isBusy()) {
            _uiState.update {
                it.copy(message = "Finish or pause downloads before updating the engine.")
            }
            return
        }
        _uiState.update { it.copy(isUpdatingEngine = true, message = null) }
        viewModelScope.launch {
            val settings = settingsRepository.current()
            val result = engine.updateEngine(settings.engineChannel)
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

    fun checkForUpdates() {
        if (_uiState.value.isCheckingUpdate) return
        viewModelScope.launch {
            updateRepository.checkForUpdateNow().fold(
                onSuccess = { info ->
                    if (info == null) {
                        _uiState.update {
                            it.copy(updateCheckToast = "You're on the latest version")
                        }
                    }
                },
                onFailure = {
                    _uiState.update {
                        it.copy(
                            updateCheckToast = "Couldn't check for updates. Check your connection."
                        )
                    }
                }
            )
        }
    }

    fun consumeUpdateCheckToast() {
        _uiState.update { it.copy(updateCheckToast = null) }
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

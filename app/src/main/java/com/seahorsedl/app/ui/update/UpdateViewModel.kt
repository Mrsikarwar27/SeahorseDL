package com.seahorsedl.app.ui.update

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.seahorsedl.app.data.repository.ApkDownloadProgress
import com.seahorsedl.app.data.repository.AppUpdateInfo
import com.seahorsedl.app.data.repository.UpdateRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

data class AppUpdateUiState(
    val installedVersionName: String = "",
    val checking: Boolean = false,
    val info: AppUpdateInfo? = null,
    val downloading: Boolean = false,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val apkFile: File? = null,
    val message: String? = null,
    val installBlocked: Boolean = false
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) {
            (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
}

@HiltViewModel
class UpdateViewModel @Inject constructor(
    private val updateRepository: UpdateRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        AppUpdateUiState(installedVersionName = updateRepository.installedVersionName())
    )
    val uiState: StateFlow<AppUpdateUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            updateRepository.updateState.collect { shared ->
                _uiState.update { state ->
                    val show = if (shared.popupVisible) shared.availableUpdate else null
                    when {
                        show == null -> state.copy(
                            installedVersionName = shared.installedVersionName,
                            info = null,
                            apkFile = null,
                            installBlocked = false
                        )
                        state.info?.versionName == show.versionName -> state.copy(
                            installedVersionName = shared.installedVersionName
                        )
                        else -> state.copy(
                            installedVersionName = shared.installedVersionName,
                            info = show,
                            apkFile = null,
                            downloading = false,
                            downloadedBytes = 0L,
                            totalBytes = show.apkSizeBytes,
                            message = null,
                            installBlocked = false
                        )
                    }
                }
            }
        }
        maybeCheckForUpdate()
    }

    private fun maybeCheckForUpdate() {
        viewModelScope.launch {
            updateRepository.checkForUpdate()
        }
    }

    fun checkForUpdate() {
        if (_uiState.value.checking || _uiState.value.downloading) return
        maybeCheckForUpdate()
    }

    fun dismiss() {
        val info = _uiState.value.info
        _uiState.update { it.copy(info = null, apkFile = null, installBlocked = false) }
        if (info != null) {
            viewModelScope.launch { updateRepository.snoozeVersion(info.versionName) }
        }
    }

    fun downloadUpdate() {
        val info = _uiState.value.info ?: return
        if (_uiState.value.downloading) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    downloading = true,
                    downloadedBytes = 0L,
                    totalBytes = info.apkSizeBytes,
                    message = null
                )
            }
            updateRepository.downloadApk(info) { progress: ApkDownloadProgress ->
                _uiState.update {
                    it.copy(
                        downloadedBytes = progress.downloadedBytes,
                        totalBytes = progress.totalBytes
                    )
                }
            }.onSuccess { apk ->
                // Snooze this version right away so a cancelled install cannot
                // bring the popup back on the next launch, and suppress it for
                // the rest of this session.
                runCatching { updateRepository.snoozeVersion(info.versionName) }
                _uiState.update {
                    it.copy(downloading = false, apkFile = apk, installBlocked = false)
                }
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        downloading = false,
                        message = error.message ?: "Update download failed.",
                        apkFile = null
                    )
                }
            }
        }
    }

    fun canInstallPackages(): Boolean = updateRepository.canInstallPackages()

    fun unknownSourcesSettingsIntent(): Intent = updateRepository.unknownSourcesSettingsIntent()

    fun installIntent(apk: File): Intent = updateRepository.installIntent(apk)

    fun onInstallPermissionDenied() {
        _uiState.update {
            it.copy(
                installBlocked = true,
                message = "Allow SeahorseDL to install unknown apps, then tap Install again."
            )
        }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(message = null) }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(message = message) }
    }
}

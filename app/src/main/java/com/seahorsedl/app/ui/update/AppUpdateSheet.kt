package com.seahorsedl.app.ui.update

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seahorsedl.app.data.model.formatBytes
import com.seahorsedl.app.ui.theme.BottomSheetShape

/**
 * Material 3 update card. The APK is downloaded by the app itself, then handed to
 * the system package installer. "Install unknown apps" is requested only when the
 * user actually taps Install, with a one-line explanation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppUpdateSheet(viewModel: UpdateViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var hidden by rememberSaveable { mutableStateOf(false) }
    var launching by rememberSaveable { mutableStateOf(false) }
    var showInstallPermissionExplanation by rememberSaveable { mutableStateOf(false) }

    val settingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        val apk = state.apkFile
        if (apk != null && viewModel.canInstallPackages()) {
            runCatching { context.startActivity(viewModel.installIntent(apk)) }
                .onFailure { viewModel.showMessage("Unable to open the installer.") }
        } else {
            viewModel.onInstallPermissionDenied()
        }
    }

    // Once the APK is ready, open the installer automatically when Android already
    // allows this app to install packages. Otherwise the user gets the explanation.
    LaunchedEffect(state.apkFile, state.installBlocked) {
        val apk = state.apkFile ?: return@LaunchedEffect
        if (state.installBlocked || launching) return@LaunchedEffect
        if (viewModel.canInstallPackages()) {
            launching = true
            runCatching { context.startActivity(viewModel.installIntent(apk)) }
                .onSuccess {
                    hidden = true
                    viewModel.dismiss()
                }
                .onFailure { viewModel.showMessage("Unable to open the installer.") }
            launching = false
        } else {
            showInstallPermissionExplanation = true
        }
    }

    val info = state.info

    // A new update request from Settings must open the sheet again.
    LaunchedEffect(info?.versionName) {
        if (info != null) hidden = false
    }

    if (info == null || hidden) return

    ModalBottomSheet(
        onDismissRequest = {
            hidden = true
            viewModel.dismiss()
        },
        sheetState = sheetState,
        shape = BottomSheetShape,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Update available",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "SeahorseDL ${info.versionName} is ready. You are on ${state.installedVersionName}.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (info.releaseNotes.isNotBlank()) {
                Text(
                    text = info.releaseNotes,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp)
                        .verticalScroll(rememberScrollState())
                )
            }

            state.message?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (state.downloading) {
                Text(
                    text = buildString {
                        append("${(state.progressFraction * 100f).toInt()}%")
                        append(" · ")
                        append(formatBytes(state.downloadedBytes))
                        if (state.totalBytes > 0L) {
                            append(" / ")
                            append(formatBytes(state.totalBytes))
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LinearProgressIndicator(
                    progress = { state.progressFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextButton(
                    onClick = {
                        hidden = true
                        viewModel.dismiss()
                    }
                ) {
                    Text("Later")
                }
                Button(
                    onClick = {
                        viewModel.consumeMessage()
                        when {
                            state.apkFile != null -> {
                                val apk = state.apkFile ?: return@Button
                                if (viewModel.canInstallPackages()) {
                                    runCatching { context.startActivity(viewModel.installIntent(apk)) }
                                        .onSuccess {
                                            hidden = true
                                            viewModel.dismiss()
                                        }
                                        .onFailure { viewModel.showMessage("Unable to open the installer.") }
                                } else {
                                    showInstallPermissionExplanation = true
                                }
                            }
                            else -> viewModel.downloadUpdate()
                        }
                    },
                    enabled = !state.downloading,
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                ) {
                    Text(
                        when {
                            state.downloading -> "Downloading…"
                            state.apkFile != null -> "Install"
                            else -> "Update"
                        }
                    )
                }
            }
        }
    }

    if (showInstallPermissionExplanation) {
        AlertDialog(
            onDismissRequest = { showInstallPermissionExplanation = false },
            title = { Text("Allow installs") },
            text = {
                Text(
                    "Android needs your permission to install the update. " +
                        "Allow SeahorseDL to install unknown apps, then tap Install again."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showInstallPermissionExplanation = false
                        settingsLauncher.launch(viewModel.unknownSourcesSettingsIntent())
                    }
                ) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = { showInstallPermissionExplanation = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

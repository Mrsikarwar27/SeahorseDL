package com.seahorsedl.app.ui.home

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import com.seahorsedl.app.ui.components.AppIcons
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Button
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seahorsedl.app.data.db.DownloadTaskEntity
import com.seahorsedl.app.data.db.HistoryEntity
import com.seahorsedl.app.data.model.DownloadStatus
import com.seahorsedl.app.data.model.DownloadProgress
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.model.formatBytes
import com.seahorsedl.app.data.model.progressSummary
import com.seahorsedl.app.engine.UrlValidator
import com.seahorsedl.app.ui.components.SeahorseLogo
import com.seahorsedl.app.ui.components.ThumbnailImage
import com.seahorsedl.app.ui.sheet.QualitySheet
import com.seahorsedl.app.ui.sheet.PhotoSheet
import java.io.File

@Composable
fun HomeScreen(
    sharedUrl: String?,
    onSharedUrlConsumed: () -> Unit,
    onOpenTasks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    viewModel: HomeViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(sharedUrl) {
        if (!sharedUrl.isNullOrBlank()) {
            viewModel.onLinkReceived(sharedUrl)
            onSharedUrlConsumed()
        }
    }

    // A supported URL already sitting on the clipboard is picked up automatically.
    LaunchedEffect(Unit) {
        if (!sharedUrl.isNullOrBlank()) return@LaunchedEffect
        if (viewModel.uiState.value.url.isNotBlank()) return@LaunchedEffect
        val firstUrl = UrlValidator.firstUrl(clipboard.getText()?.text)
        if (firstUrl != null) viewModel.onLinkReceived(firstUrl)
    }

    LaunchedEffect(state.errorMessage) {
        val message = state.errorMessage
        if (message != null) {
            val retryable = state.canRetry
            // Keep the key stable while the snackbar is suspended; consuming first
            // changes the key to null and cancels the snackbar before it appears.
            val result = snackbarHostState.showSnackbar(
                message = message,
                actionLabel = if (retryable) "Retry" else null,
                withDismissAction = retryable
            )
            viewModel.consumeError()
            if (result == SnackbarResult.ActionPerformed) {
                viewModel.analyze()
            }
        }
    }

    LaunchedEffect(state.downloadStarted) {
        if (state.downloadStarted) {
            snackbarHostState.showSnackbar("Download started")
            viewModel.consumeDownloadStarted()
        }
    }

    LaunchedEffect(state.navigateToPlaylist) {
        val url = state.navigateToPlaylist
        if (url != null) {
            onOpenPlaylist(url)
            viewModel.consumePlaylistNavigation()
        }
    }

    val showEmpty = !state.isLoadingHome &&
        state.activeTasks.isEmpty() &&
        state.recent.isEmpty()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            HomeTopBar(
                onOpenTasks = onOpenTasks,
                onOpenHistory = onOpenHistory,
                onOpenSettings = onOpenSettings
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            LinkInputSection(
                state = state,
                onUrlChange = viewModel::onUrlChange,
                onPaste = { pasted ->
                    viewModel.onLinkReceived(pasted)
                },
                onAnalyze = viewModel::analyze
            )

            if (state.isAnalyzing && state.sheetState == null && state.sheetInfo == null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Loading Instagram photos…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            if (state.activeTasks.isNotEmpty()) {
                ActiveDownloadsSection(
                    tasks = state.activeTasks,
                    progress = state.progress
                )
            }

            if (state.recent.isNotEmpty()) {
                RecentSection(
                    recent = state.recent,
                    onOpen = { item ->
                        openHistoryItem(context, item, viewModel::showMessage)
                    }
                )
            }

            if (showEmpty) {
                HomeEmptyState()
            }
        }
    }

    val sheetState = state.sheetState
    if (sheetState != null) {
        QualitySheet(
            state = sheetState,
            initialPreset = state.lastPreset,
            onDownload = viewModel::downloadFromSheet,
            onDismiss = viewModel::dismissSheet
        )
    } else {
        state.sheetInfo?.takeIf { it.isPhotoPost }?.let { info ->
            PhotoSheet(
                info = info,
                onDismiss = viewModel::dismissSheet,
                onDownload = viewModel::downloadSlides
            )
        }
    }
}

@Composable
private fun HomeTopBar(
    onOpenTasks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.statusBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SeahorseLogo(
                    size = 28.dp,
                    tint = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "SeahorseDL",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                    softWrap = false,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 10.dp)
                )
                IconButton(onClick = onOpenTasks) {
                    Icon(
                        imageVector = AppIcons.Download,
                        contentDescription = "Tasks",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onOpenHistory) {
                    Icon(
                        imageVector = AppIcons.History,
                        contentDescription = "History",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "Settings",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun LinkInputSection(
    state: HomeUiState,
    onUrlChange: (String) -> Unit,
    onPaste: (String) -> Unit,
    onAnalyze: () -> Unit
) {
    val clipboard = LocalClipboardManager.current

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextField(
            value = state.url,
            onValueChange = onUrlChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Paste YouTube or Instagram link") },
            trailingIcon = {
                IconButton(
                    onClick = {
                        val pasted = clipboard.getText()?.text
                        if (!pasted.isNullOrBlank()) onPaste(pasted)
                    }
                ) {
                    Icon(
                        imageVector = AppIcons.ContentPaste,
                        contentDescription = "Paste link"
                    )
                }
            },
            isError = state.urlError != null,
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            textStyle = MaterialTheme.typography.bodyLarge,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Go
            ),
            keyboardActions = KeyboardActions(onGo = { onAnalyze() }),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                disabledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                errorContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                errorIndicatorColor = Color.Transparent,
                cursorColor = MaterialTheme.colorScheme.onSurface,
                focusedTextColor = MaterialTheme.colorScheme.onSurface,
                unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                focusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                unfocusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                focusedTrailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                unfocusedTrailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
        )

        val urlError = state.urlError
        if (urlError != null) {
            Text(
                text = urlError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }

        Button(
            onClick = onAnalyze,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            enabled = !state.isAnalyzing && state.url.isNotBlank()
        ) {
            if (state.isAnalyzing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
            } else {
                Text("Download")
            }
        }
    }
}

@Composable
private fun ActiveDownloadsSection(
    tasks: List<DownloadTaskEntity>,
    progress: Map<String, DownloadProgress>
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Downloading",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        tasks.forEach { task ->
            ActiveDownloadCard(
                task = task,
                snapshot = progress[task.id]
            )
        }
    }
}

@Composable
private fun ActiveDownloadCard(
    task: DownloadTaskEntity,
    snapshot: DownloadProgress?
) {
    val progress = snapshot ?: DownloadProgress(
        percent = task.progress,
        totalBytes = if (task.isPhoto) null else task.sizeBytes,
        totalApproximate = !task.isPhoto && task.sizeApproximate,
        preparing = task.status == DownloadStatus.DOWNLOADING && task.progress <= 0f
    )
    val fraction = progress.percent.coerceIn(0f, 1f)
    val queued = task.status == DownloadStatus.QUEUED

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ThumbnailImage(
                    url = task.thumbnailUrl,
                    contentDescription = task.title,
                    modifier = Modifier
                        .width(96.dp)
                        .height(54.dp),
                    cornerRadius = 8.dp
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = task.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (queued) {
                            "Queued · ${QualityPreset.fromKey(task.presetKey).shortLabel}"
                        } else {
                            "${QualityPreset.fromKey(task.presetKey).shortLabel} · ${progressSummary(progress)}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (queued || progress.indeterminate) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                )
            } else {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                )
            }
        }
    }
}

@Composable
private fun RecentSection(
    recent: List<HistoryEntity>,
    onOpen: (HistoryEntity) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "Recent",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 4.dp)
        )
        recent.forEach { item ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onOpen(item) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ThumbnailImage(
                    url = item.thumbnailUrl,
                    contentDescription = item.title,
                    modifier = Modifier
                        .width(88.dp)
                        .height(50.dp),
                    cornerRadius = 8.dp
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${QualityPreset.fromKey(item.presetKey).shortLabel} · ${formatBytes(item.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeEmptyState() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SeahorseLogo(
            size = 40.dp,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = "Paste a link to start",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun openHistoryItem(context: Context, item: HistoryEntity, onError: (String) -> Unit) {
    val uri = contentUriFor(context, item)
    if (uri == null) {
        onError("This file is no longer available.")
        return
    }
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, item.mimeType)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        onError("No app can open this file.")
    } catch (t: Throwable) {
        onError("No app can open this file.")
    }
}

private fun contentUriFor(context: Context, item: HistoryEntity): Uri? {
    item.contentUri?.let { uri ->
        return runCatching { Uri.parse(uri) }.getOrNull()
    }
    val path = item.filePath ?: return null
    val file = File(path)
    if (!file.exists()) return null
    return runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull()
}

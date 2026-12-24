package com.seahorsedl.app.ui.history

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import com.seahorsedl.app.ui.components.AppIcons
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seahorsedl.app.data.db.HistoryEntity
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.model.formatBytes
import com.seahorsedl.app.data.model.formatDate
import com.seahorsedl.app.ui.components.EmptyState
import com.seahorsedl.app.ui.components.SeahorseTopBar
import com.seahorsedl.app.ui.components.ThumbnailImage
import java.io.File

@Composable
fun HistoryScreen(
    onBack: () -> Unit,
    viewModel: HistoryViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.message) {
        val message = state.message
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            viewModel.consumeMessage()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            if (state.isSelectionMode) {
                SeahorseTopBar(
                    title = "${state.selection.size} selected",
                    onBack = viewModel::clearSelection,
                    actions = {
                        IconButton(onClick = { shareSelected(context, viewModel.selectedItems(), viewModel::showMessage) }) {
                            Icon(Icons.Rounded.Share, contentDescription = "Share")
                        }
                        IconButton(onClick = viewModel::deleteSelected) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Delete")
                        }
                    }
                )
            } else {
                SeahorseTopBar(title = "History", onBack = onBack)
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            OutlinedTextField(
                value = state.query,
                onValueChange = viewModel::setQuery,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text("Search downloads") },
                leadingIcon = {
                    Icon(Icons.Rounded.Search, contentDescription = null)
                },
                trailingIcon = {
                    if (state.query.isNotBlank()) {
                        IconButton(onClick = { viewModel.setQuery("") }) {
                            Icon(Icons.Rounded.Clear, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = MaterialTheme.shapes.small
            )

            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HistoryFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = state.filter == filter,
                        onClick = { viewModel.setFilter(filter) },
                        label = { Text(filter.label) }
                    )
                }
            }

            if (state.items.isEmpty()) {
                EmptyState(
                    icon = AppIcons.History,
                    title = if (state.allItems.isEmpty()) "Nothing here yet" else "No matches",
                    message = if (state.allItems.isEmpty()) {
                        "Completed downloads are kept here so you can open or share them later."
                    } else {
                        "Try a different search or filter."
                    }
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(items = state.items, key = { it.id }) { item ->
                        HistoryRow(
                            item = item,
                            selected = item.id in state.selection,
                            selectionMode = state.isSelectionMode,
                            onClick = {
                                if (state.isSelectionMode) {
                                    viewModel.toggleSelection(item.id)
                                } else {
                                    openItem(context, item) { message ->
                                        viewModel.showMessage(message)
                                    }
                                }
                            },
                            onLongClick = {
                                viewModel.clearSelection()
                                viewModel.toggleSelection(item.id)
                            }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryRow(
    item: HistoryEntity,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val preset = QualityPreset.fromKey(item.presetKey)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer
                else MaterialTheme.colorScheme.surface
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ThumbnailImage(
            url = item.thumbnailUrl,
            contentDescription = item.title,
            modifier = Modifier
                .width(88.dp)
                .height(52.dp),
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
                text = buildString {
                    append("${preset.title} · ${formatBytes(item.sizeBytes)}")
                    if (item.width != null && item.height != null) {
                        append(" · ${item.width}×${item.height}")
                    }
                    item.sourceLabel?.takeIf { it.isNotBlank() }?.let {
                        append(" · $it")
                    }
                    append(" · ${formatDate(item.completedAt)}")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (selectionMode) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                modifier = Modifier.width(12.dp).height(12.dp)
            ) {}
        }
    }
}

private fun openItem(context: Context, item: HistoryEntity, onError: (String) -> Unit) {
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

private fun shareSelected(
    context: Context,
    items: List<HistoryEntity>,
    onError: (String) -> Unit
) {
    if (items.isEmpty()) return
    val uris = items.mapNotNull { contentUriFor(context, it) }
    if (uris.isEmpty()) {
        onError("These files are no longer available.")
        return
    }
    val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        type = "*/*"
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(Intent.createChooser(intent, "Share downloads"))
    } catch (t: Throwable) {
        onError("No app can share this file.")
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

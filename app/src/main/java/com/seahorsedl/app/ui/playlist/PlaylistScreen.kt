package com.seahorsedl.app.ui.playlist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.model.formatBytes
import com.seahorsedl.app.data.model.formatCount
import com.seahorsedl.app.data.model.formatDuration
import com.seahorsedl.app.data.model.formatSizeEstimate
import com.seahorsedl.app.ui.components.EmptyState
import com.seahorsedl.app.ui.components.SeahorseTopBar
import com.seahorsedl.app.ui.components.ThumbnailImage

@Composable
fun PlaylistScreen(
    url: String,
    onBack: () -> Unit,
    onOpenTasks: () -> Unit,
    viewModel: PlaylistViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(url) {
        viewModel.load(url)
    }

    LaunchedEffect(state.enqueuedCount) {
        if (state.enqueuedCount != null) {
            viewModel.consumeEnqueued()
            onOpenTasks()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            SeahorseTopBar(title = "Playlist", onBack = onBack)
        },
        bottomBar = {
            if (!state.loading && state.errorMessage == null && state.items.isNotEmpty()) {
                PlaylistBottomBar(
                    state = state,
                    onDownload = viewModel::download
                )
            }
        }
    ) { innerPadding ->
        when {
            state.loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "Reading playlist…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            state.errorMessage != null -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    EmptyState(
                        icon = Icons.Rounded.ErrorOutline,
                        title = "Couldn't load this playlist",
                        message = state.errorMessage ?: "Something went wrong. Please try again."
                    )
                    TextButton(
                        onClick = viewModel::retryLoad,
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    ) {
                        Text("Try again")
                    }
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    item {
                        PlaylistHeader(
                            state = state,
                            onToggleAll = viewModel::toggleSelectAll,
                            onSelectNone = viewModel::selectNone
                        )
                    }
                    item {
                        PresetSelector(
                            selected = state.preset,
                            onSelect = viewModel::setPreset
                        )
                    }
                    items(items = state.items, key = { it.entry.url }) { item ->
                        PlaylistRow(
                            item = item,
                            selected = item.entry.url in state.selected,
                            preset = state.preset,
                            onToggle = { viewModel.toggle(item.entry.url) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistHeader(
    state: PlaylistUiState,
    onToggleAll: () -> Unit,
    onSelectNone: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = state.title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = formatCount(state.items.size, "video"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = onToggleAll) {
                Text(if (state.allSelected) "Select none" else "Select all")
            }
            if (state.selected.isNotEmpty()) {
                TextButton(onClick = onSelectNone) {
                    Text("Clear")
                }
            }
        }
    }
}

@Composable
private fun PresetSelector(
    selected: QualityPreset,
    onSelect: (QualityPreset) -> Unit
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(items = QualityPreset.entries, key = { it.key }) { preset ->
            FilterChip(
                selected = preset == selected,
                onClick = { onSelect(preset) },
                label = { Text(preset.shortLabel) }
            )
        }
    }
}

@Composable
private fun PlaylistRow(
    item: PlaylistItemUi,
    selected: Boolean,
    preset: QualityPreset,
    onToggle: () -> Unit
) {
    val entry = item.entry
    val size = entry.sizeFor(preset)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !item.downloaded, onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Checkbox(
            checked = selected,
            onCheckedChange = { onToggle() },
            enabled = !item.downloaded
        )
        ThumbnailImage(
            url = entry.thumbnailUrl,
            contentDescription = entry.title,
            modifier = Modifier
                .width(72.dp)
                .height(44.dp),
            cornerRadius = 8.dp
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (item.downloaded) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${formatDuration(entry.durationSeconds)} · ${formatSizeEstimate(size)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (item.downloaded) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = "Downloaded",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun PlaylistBottomBar(
    state: PlaylistUiState,
    onDownload: () -> Unit
) {
    val sizes = state.selectedItems.map { it.entry.sizeFor(state.preset) }
    val totalKnown = sizes.mapNotNull { it.bytes }.sum()
    val approximate = sizes.any { it.approximate || !it.isKnown }
    val sizeText = if (totalKnown <= 0L) {
        "Size unknown"
    } else {
        "${formatBytes(totalKnown).let { if (approximate) "~$it" else it }} total"
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 3.dp,
        shadowElevation = 8.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${state.selectedCount} selected",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = sizeText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Button(
                onClick = onDownload,
                enabled = state.selectedCount > 0 && !state.isDownloading,
                modifier = Modifier.height(48.dp)
            ) {
                if (state.isDownloading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Text("Download")
                }
            }
        }
    }
}

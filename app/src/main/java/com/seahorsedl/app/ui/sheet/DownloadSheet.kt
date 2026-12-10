package com.seahorsedl.app.ui.sheet

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.seahorsedl.app.data.model.DownloadSwitches
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.model.SizeEstimate
import com.seahorsedl.app.data.model.VideoInfo
import com.seahorsedl.app.data.model.formatDuration
import com.seahorsedl.app.data.model.formatSizeEstimate
import com.seahorsedl.app.ui.components.SettingRow
import com.seahorsedl.app.ui.components.ThumbnailImage
import com.seahorsedl.app.ui.theme.BottomSheetShape

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadSheet(
    info: VideoInfo,
    defaultPreset: QualityPreset,
    onDismiss: () -> Unit,
    onDownload: (QualityPreset, DownloadSwitches) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var preset by rememberSaveable { mutableStateOf(defaultPreset) }
    var switches by remember { mutableStateOf(DownloadSwitches()) }

    val selectedSize: SizeEstimate = info.sizes[preset] ?: SizeEstimate.Unknown

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = BottomSheetShape,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(12.dp))
            ) {
                ThumbnailImage(
                    url = info.thumbnailUrl,
                    contentDescription = info.title,
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 12.dp
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = formatDuration(info.durationSeconds),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = info.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val channel = info.channel
                if (!channel.isNullOrBlank()) {
                    Text(
                        text = channel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                text = "Quality",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Column {
                QualityPreset.entries.forEach { option ->
                    PresetRow(
                        preset = option,
                        size = info.sizes[option] ?: SizeEstimate.Unknown,
                        selected = preset == option,
                        onSelect = { preset = option }
                    )
                }
            }

            Text(
                text = "Options",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Column {
                SettingRow(
                    title = "Remove sponsor segments",
                    supporting = "Skips sponsor, self-promo and interaction sections",
                    onClick = {
                        switches = switches.copy(
                            removeSponsorSegments = !switches.removeSponsorSegments
                        )
                    },
                    trailing = {
                        Switch(
                            checked = switches.removeSponsorSegments,
                            onCheckedChange = { checked ->
                                switches = switches.copy(removeSponsorSegments = checked)
                            }
                        )
                    }
                )
                SettingRow(
                    title = "Embed subtitles",
                    supporting = "English and Hindi subtitles when available",
                    onClick = {
                        switches = switches.copy(embedSubtitles = !switches.embedSubtitles)
                    },
                    trailing = {
                        Switch(
                            checked = switches.embedSubtitles,
                            onCheckedChange = { checked ->
                                switches = switches.copy(embedSubtitles = checked)
                            }
                        )
                    }
                )
                SettingRow(
                    title = "Save audio info",
                    supporting = "Embeds metadata and cover art",
                    onClick = {
                        switches = switches.copy(saveAudioInfo = !switches.saveAudioInfo)
                    },
                    trailing = {
                        Switch(
                            checked = switches.saveAudioInfo,
                            onCheckedChange = { checked ->
                                switches = switches.copy(saveAudioInfo = checked)
                            }
                        )
                    }
                )
                SettingRow(
                    title = "Fast multi-connection",
                    supporting = "Uses aria2c with 8 connections per download",
                    onClick = {
                        switches = switches.copy(fastConnections = !switches.fastConnections)
                    },
                    trailing = {
                        Switch(
                            checked = switches.fastConnections,
                            onCheckedChange = { checked ->
                                switches = switches.copy(fastConnections = checked)
                            }
                        )
                    }
                )
            }

            Button(
                onClick = { onDownload(preset, switches) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                Text(
                    text = if (selectedSize.isKnown) {
                        "Download · ${formatSizeEstimate(selectedSize)}"
                    } else {
                        "Download"
                    }
                )
            }
        }
    }
}

@Composable
private fun PresetRow(
    preset: QualityPreset,
    size: SizeEstimate,
    selected: Boolean,
    onSelect: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                onClick = onSelect,
                role = Role.RadioButton
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp)
        ) {
            Text(
                text = preset.title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = formatSizeEstimate(size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

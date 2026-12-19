package com.seahorsedl.app.ui.sheet

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.seahorsedl.app.data.model.QualityPreset
import com.seahorsedl.app.data.model.formatDuration
import com.seahorsedl.app.engine.SeahorseTrace
import com.seahorsedl.app.engine.SheetUiState
import com.seahorsedl.app.ui.components.ThumbnailImage
import com.seahorsedl.app.ui.theme.BottomSheetShape

private val QUALITY_OPTIONS = listOf(
    QualityPreset.VIDEO_MAX,
    QualityPreset.VIDEO_2160,
    QualityPreset.VIDEO_1440,
    QualityPreset.VIDEO_1080,
    QualityPreset.VIDEO_720,
    QualityPreset.VIDEO_480,
    QualityPreset.VIDEO_360,
    QualityPreset.AUDIO_M4A,
    QualityPreset.AUDIO_MP3
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QualitySheet(
    state: SheetUiState,
    initialPreset: QualityPreset,
    onDownload: (QualityPreset) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LaunchedEffect(Unit) { SeahorseTrace.mark("sheet_visible") }

    val initial = rememberSaveable(state.url, initialPreset) {
        if (initialPreset in QUALITY_OPTIONS) initialPreset else QualityPreset.VIDEO_720
    }
    var selected by rememberSaveable(state.url, initial) { mutableStateOf(initial) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = BottomSheetShape,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(12.dp))
            ) {
                ThumbnailImage(
                    url = state.preview.thumbnailUrl,
                    contentDescription = state.preview.title,
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 12.dp
                )
                val duration = state.preview.durationSeconds
                if (duration != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = formatDuration(duration),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = state.preview.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = state.preview.channel?.takeIf { it.isNotBlank() }
                    ?: state.preview.host
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.heightIn(max = 340.dp)
            ) {
                items(QUALITY_OPTIONS, key = { it.key }) { option ->
                    QualityRow(
                        label = labelFor(option),
                        selected = selected == option,
                        onSelect = { selected = option }
                    )
                }
            }

            Button(
                onClick = { onDownload(selected) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                Text("Download")
            }
        }
    }
}

@Composable
private fun QualityRow(
    label: String,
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
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = 12.dp)
        )
    }
}

private fun labelFor(preset: QualityPreset): String = when (preset) {
    QualityPreset.VIDEO_MAX -> "Maximum"
    QualityPreset.VIDEO_2160 -> "4K"
    QualityPreset.VIDEO_1440 -> "1440p"
    QualityPreset.VIDEO_1080 -> "1080p"
    QualityPreset.VIDEO_720 -> "720p"
    QualityPreset.VIDEO_480 -> "480p"
    QualityPreset.VIDEO_360 -> "360p"
    QualityPreset.AUDIO_M4A -> "Audio M4A"
    QualityPreset.AUDIO_MP3 -> "Audio MP3"
    else -> preset.shortLabel
}

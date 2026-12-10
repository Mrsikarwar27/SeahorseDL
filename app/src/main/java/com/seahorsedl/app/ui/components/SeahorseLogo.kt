package com.seahorsedl.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.seahorsedl.app.R

/**
 * Brand mark: a gradient squircle containing a stylised "S" wave with a head dot.
 */
@Composable
fun SeahorseLogo(
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
    showWordmark: Boolean = false
) {
    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary

    val mark: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(size * 0.28f))
                .background(
                    Brush.linearGradient(
                        colors = listOf(primary, tertiary)
                    )
                )
        ) {
            Canvas(modifier = Modifier.size(size)) {
                val w = this.size.width
                val h = this.size.height
                val stroke = Stroke(width = w * 0.11f, cap = StrokeCap.Round)
                val path = Path().apply {
                    moveTo(w * 0.70f, h * 0.34f)
                    cubicTo(
                        w * 0.58f, h * 0.18f,
                        w * 0.34f, h * 0.20f,
                        w * 0.34f, h * 0.36f
                    )
                    cubicTo(
                        w * 0.34f, h * 0.52f,
                        w * 0.68f, h * 0.50f,
                        w * 0.68f, h * 0.66f
                    )
                    cubicTo(
                        w * 0.68f, h * 0.82f,
                        w * 0.44f, h * 0.84f,
                        w * 0.32f, h * 0.72f
                    )
                }
                drawPath(path = path, color = Color.White, style = stroke)
                drawCircle(
                    color = Color.White,
                    radius = w * 0.045f,
                    center = Offset(w * 0.70f, h * 0.34f)
                )
            }
        }
    }

    if (!showWordmark) {
        Box(modifier = modifier) { mark() }
        return
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        mark()
        Column(modifier = Modifier.padding(end = 4.dp)) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.app_tagline),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

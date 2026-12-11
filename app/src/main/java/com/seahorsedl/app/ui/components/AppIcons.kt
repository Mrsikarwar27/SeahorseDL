package com.seahorsedl.app.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

object AppIcons {
    val ChevronRight: ImageVector by lazy {
        ImageVector.Builder(
            name = "Rounded.ChevronRight",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(9.71f, 18.29f)
                lineTo(15.59f, 12.41f)
                curveTo(15.98f, 12.02f, 15.98f, 11.39f, 15.59f, 11.0f)
                lineTo(9.71f, 5.12f)
                curveTo(9.08f, 4.49f, 8.0f, 4.93f, 8.0f, 5.82f)
                lineTo(8.0f, 17.59f)
                curveTo(8.0f, 18.48f, 9.08f, 18.92f, 9.71f, 18.29f)
                close()
            }
        }.build()
    }

    val Download: ImageVector by lazy {
        ImageVector.Builder(
            name = "Rounded.Download",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(19f, 18f)
                curveTo(19.55f, 18f, 20f, 18.45f, 20f, 19f)
                curveTo(20f, 19.55f, 19.55f, 20f, 19f, 20f)
                lineTo(5f, 20f)
                curveTo(4.45f, 20f, 4f, 19.55f, 4f, 19f)
                curveTo(4f, 18.45f, 4.45f, 18f, 5f, 18f)
                lineTo(19f, 18f)
                close()
                moveTo(12.71f, 14.29f)
                curveTo(12.32f, 14.68f, 11.69f, 14.68f, 11.3f, 14.29f)
                lineTo(7.71f, 10.7f)
                curveTo(7.08f, 10.07f, 7.52f, 9f, 8.41f, 9f)
                lineTo(11f, 9f)
                lineTo(11f, 4f)
                curveTo(11f, 3.45f, 11.45f, 3f, 12f, 3f)
                curveTo(12.55f, 3f, 13f, 3.45f, 13f, 4f)
                lineTo(13f, 9f)
                lineTo(15.59f, 9f)
                curveTo(16.48f, 9f, 16.92f, 10.07f, 16.29f, 10.7f)
                lineTo(12.71f, 14.29f)
                close()
            }
        }.build()
    }

    val History: ImageVector by lazy {
        ImageVector.Builder(
            name = "Rounded.History",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(13f, 3f)
                curveTo(8.03f, 3f, 4f, 7.03f, 4f, 12f)
                lineTo(4f, 10f)
                curveTo(4f, 9.45f, 3.55f, 9f, 3f, 9f)
                curveTo(2.45f, 9f, 2f, 9.45f, 2f, 10f)
                lineTo(2f, 13f)
                curveTo(2f, 13.55f, 2.45f, 14f, 3f, 14f)
                lineTo(6f, 14f)
                curveTo(6.55f, 14f, 7f, 13.55f, 7f, 13f)
                curveTo(7f, 12.45f, 6.55f, 12f, 6f, 12f)
                lineTo(5.82f, 12f)
                curveTo(6.67f, 8.52f, 9.77f, 5.92f, 13.5f, 6.0f)
                curveTo(17.37f, 6.09f, 20.5f, 9.29f, 20.5f, 13.16f)
                curveTo(20.5f, 17.21f, 17.21f, 20.5f, 13.16f, 20.5f)
                curveTo(9.65f, 20.5f, 6.72f, 18.04f, 6.03f, 14.78f)
                curveTo(5.91f, 14.24f, 5.43f, 13.89f, 4.88f, 14.0f)
                curveTo(4.3f, 14.12f, 3.93f, 14.67f, 4.07f, 15.25f)
                curveTo(4.97f, 19.34f, 8.62f, 22.5f, 13f, 22.5f)
                curveTo(18.25f, 22.5f, 22.5f, 18.25f, 22.5f, 13f)
                curveTo(22.5f, 7.75f, 18.25f, 3f, 13f, 3f)
                close()
                moveTo(12.5f, 7f)
                curveTo(11.95f, 7f, 11.5f, 7.45f, 11.5f, 8f)
                lineTo(11.5f, 12.5f)
                curveTo(11.5f, 12.8f, 11.64f, 13.08f, 11.88f, 13.25f)
                lineTo(15.25f, 15.77f)
                curveTo(15.7f, 16.1f, 16.32f, 16.01f, 16.65f, 15.56f)
                curveTo(16.98f, 15.11f, 16.89f, 14.49f, 16.44f, 14.16f)
                lineTo(13f, 11.58f)
                lineTo(13f, 8f)
                curveTo(13f, 7.45f, 12.55f, 7f, 12.5f, 7f)
                close()
            }
        }.build()
    }

    val ContentPaste: ImageVector by lazy {
        ImageVector.Builder(
            name = "Rounded.ContentPaste",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(19f, 2f)
                lineTo(14.82f, 2f)
                curveTo(14.4f, 0.84f, 13.3f, 0f, 12f, 0f)
                curveTo(10.7f, 0f, 9.6f, 0.84f, 9.18f, 2f)
                lineTo(5f, 2f)
                curveTo(3.9f, 2f, 3f, 2.9f, 3f, 4f)
                lineTo(3f, 20f)
                curveTo(3f, 21.1f, 3.9f, 22f, 5f, 22f)
                lineTo(19f, 22f)
                curveTo(20.1f, 22f, 21f, 21.1f, 21f, 20f)
                lineTo(21f, 4f)
                curveTo(21f, 2.9f, 20.1f, 2f, 19f, 2f)
                close()
                moveTo(12f, 2f)
                curveTo(12.55f, 2f, 13f, 2.45f, 13f, 3f)
                curveTo(13f, 3.55f, 12.55f, 4f, 12f, 4f)
                curveTo(11.45f, 4f, 11f, 3.55f, 11f, 3f)
                curveTo(11f, 2.45f, 11.45f, 2f, 12f, 2f)
                close()
                moveTo(19f, 20f)
                lineTo(5f, 20f)
                lineTo(5f, 4f)
                lineTo(7f, 4f)
                lineTo(7f, 6f)
                lineTo(17f, 6f)
                lineTo(17f, 4f)
                lineTo(19f, 4f)
                lineTo(19f, 20f)
                close()
            }
        }.build()
    }

    val Movie: ImageVector by lazy {
        ImageVector.Builder(
            name = "Rounded.Movie",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(18f, 4f)
                lineTo(20f, 8f)
                lineTo(17f, 8f)
                lineTo(15f, 4f)
                lineTo(13f, 4f)
                lineTo(15f, 8f)
                lineTo(12f, 8f)
                lineTo(10f, 4f)
                lineTo(8f, 4f)
                lineTo(10f, 8f)
                lineTo(7f, 8f)
                lineTo(5f, 4f)
                lineTo(4f, 4f)
                curveTo(2.9f, 4f, 2.01f, 4.9f, 2.01f, 6f)
                lineTo(2f, 18f)
                curveTo(2f, 19.1f, 2.9f, 20f, 4f, 20f)
                lineTo(20f, 20f)
                curveTo(21.1f, 20f, 22f, 19.1f, 22f, 18f)
                lineTo(22f, 4f)
                lineTo(18f, 4f)
                close()
            }
        }.build()
    }

    val ErrorOutline: ImageVector by lazy {
        ImageVector.Builder(
            name = "Rounded.ErrorOutline",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(11f, 15f)
                lineTo(13f, 15f)
                lineTo(13f, 17f)
                lineTo(11f, 17f)
                close()
                moveTo(11f, 7f)
                lineTo(13f, 7f)
                lineTo(13f, 13f)
                lineTo(11f, 13f)
                close()
                moveTo(11.99f, 2f)
                curveTo(6.47f, 2f, 2f, 6.48f, 2f, 12f)
                curveTo(2f, 17.52f, 6.47f, 22f, 11.99f, 22f)
                curveTo(17.52f, 22f, 22f, 17.52f, 22f, 12f)
                curveTo(22f, 6.48f, 17.52f, 2f, 11.99f, 2f)
                close()
                moveTo(12f, 20f)
                curveTo(7.58f, 20f, 4f, 16.42f, 4f, 12f)
                curveTo(4f, 7.58f, 7.58f, 4f, 12f, 4f)
                curveTo(16.42f, 4f, 20f, 7.58f, 20f, 12f)
                curveTo(20f, 16.42f, 16.42f, 20f, 12f, 20f)
                close()
            }
        }.build()
    }

    val PlaylistPlay: ImageVector by lazy {
        ImageVector.Builder(
            name = "Rounded.PlaylistPlay",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(4f, 10f)
                lineTo(14f, 10f)
                curveTo(14.55f, 10f, 15f, 9.55f, 15f, 9f)
                curveTo(15f, 8.45f, 14.55f, 8f, 14f, 8f)
                lineTo(4f, 8f)
                curveTo(3.45f, 8f, 3f, 8.45f, 3f, 9f)
                curveTo(3f, 9.55f, 3.45f, 10f, 4f, 10f)
                close()
                moveTo(4f, 6f)
                lineTo(19f, 6f)
                curveTo(19.55f, 6f, 20f, 5.55f, 20f, 5f)
                curveTo(20f, 4.45f, 19.55f, 4f, 19f, 4f)
                lineTo(4f, 4f)
                curveTo(3.45f, 4f, 3f, 4.45f, 3f, 5f)
                curveTo(3f, 5.55f, 3.45f, 6f, 4f, 6f)
                close()
                moveTo(4f, 14f)
                lineTo(10f, 14f)
                curveTo(10.55f, 14f, 11f, 13.55f, 11f, 13f)
                curveTo(11f, 12.45f, 10.55f, 12f, 10f, 12f)
                lineTo(4f, 12f)
                curveTo(3.45f, 12f, 3f, 12.45f, 3f, 13f)
                curveTo(3f, 13.55f, 3.45f, 14f, 4f, 14f)
                close()
                moveTo(14f, 13f)
                lineTo(14f, 19f)
                lineTo(19f, 16f)
                lineTo(14f, 13f)
                close()
            }
        }.build()
    }
}

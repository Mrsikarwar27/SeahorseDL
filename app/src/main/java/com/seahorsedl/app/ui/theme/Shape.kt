package com.seahorsedl.app.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Cards: 12dp, bottom sheets: 28dp top corners, buttons + chips: fully rounded.
 */
val SeahorseShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = CircleShape,
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

val BottomSheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
val CardShape = RoundedCornerShape(12.dp)

package com.seahorsedl.app.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Flat, tonal surfaces: cards and fields use 16dp corners, sheets use 28dp top
 * corners. No shadows anywhere.
 */
val SeahorseShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = CircleShape,
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

val BottomSheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
val CardShape = RoundedCornerShape(16.dp)

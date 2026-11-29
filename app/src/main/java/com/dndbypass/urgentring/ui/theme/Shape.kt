package com.dndbypass.urgentring.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

val UrShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),  // text fields, snackbar
    small = RoundedCornerShape(8.dp),       // chips
    medium = RoundedCornerShape(16.dp),     // cards (M3 Card uses medium)
    large = RoundedCornerShape(16.dp),      // FAB
    extraLarge = RoundedCornerShape(28.dp), // dialogs, sheets, hero cards
)

/** `.li-icon` tile behind list-row icons. */
val IconTileShape = RoundedCornerShape(12.dp)

/** `.hm-tile` quick-action tiles on Home. */
val HomeTileShape = RoundedCornerShape(14.dp)

/** Large art tile in empty states. */
val EmptyArtShape = RoundedCornerShape(32.dp)

val PillShape = CircleShape

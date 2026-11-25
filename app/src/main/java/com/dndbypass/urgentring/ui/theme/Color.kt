package com.dndbypass.urgentring.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Brand palette generated from seed #D9574A (Material "TonalSpot"), matching
// design/redesign-mockups/tokens.css. Every role is passed explicitly so no M3
// baseline (purple) colour can leak in.

internal val LightColors = lightColorScheme(
    primary = Color(0xFF904A42),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDAD5),
    onPrimaryContainer = Color(0xFF73342C),
    inversePrimary = Color(0xFFFFB4AA),
    secondary = Color(0xFF775652),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFDAD5),
    onSecondaryContainer = Color(0xFF5D3F3B),
    tertiary = Color(0xFF715C2E),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFDDFA6),
    onTertiaryContainer = Color(0xFF574419),
    background = Color(0xFFFFF8F7),
    onBackground = Color(0xFF231918),
    surface = Color(0xFFFFF8F7),
    onSurface = Color(0xFF231918),
    surfaceVariant = Color(0xFFF5DDDA),
    onSurfaceVariant = Color(0xFF534341),
    surfaceTint = Color(0xFF904A42),
    inverseSurface = Color(0xFF392E2C),
    inverseOnSurface = Color(0xFFFFEDEA),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF93000A),
    outline = Color(0xFF857370),
    outlineVariant = Color(0xFFD8C2BE),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFF8F7),
    surfaceContainer = Color(0xFFFCEAE7),
    surfaceContainerHigh = Color(0xFFF7E4E2),
    surfaceContainerHighest = Color(0xFFF1DEDC),
    surfaceContainerLow = Color(0xFFFFF0EE),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFE8D6D4),
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFFFFB4AA),
    onPrimary = Color(0xFF561E18),
    primaryContainer = Color(0xFF73342C),
    onPrimaryContainer = Color(0xFFFFDAD5),
    inversePrimary = Color(0xFF904A42),
    secondary = Color(0xFFE7BDB7),
    onSecondary = Color(0xFF442926),
    secondaryContainer = Color(0xFF5D3F3B),
    onSecondaryContainer = Color(0xFFFFDAD5),
    tertiary = Color(0xFFDFC38C),
    onTertiary = Color(0xFF3F2E04),
    tertiaryContainer = Color(0xFF574419),
    onTertiaryContainer = Color(0xFFFDDFA6),
    background = Color(0xFF1A1110),
    onBackground = Color(0xFFF1DEDC),
    surface = Color(0xFF1A1110),
    onSurface = Color(0xFFF1DEDC),
    surfaceVariant = Color(0xFF534341),
    onSurfaceVariant = Color(0xFFD8C2BE),
    surfaceTint = Color(0xFFFFB4AA),
    inverseSurface = Color(0xFFF1DEDC),
    inverseOnSurface = Color(0xFF392E2C),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFFA08C8A),
    outlineVariant = Color(0xFF534341),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF423735),
    surfaceContainer = Color(0xFF271D1C),
    surfaceContainerHigh = Color(0xFF322826),
    surfaceContainerHighest = Color(0xFF3D3231),
    surfaceContainerLow = Color(0xFF231918),
    surfaceContainerLowest = Color(0xFF140C0B),
    surfaceDim = Color(0xFF1A1110),
)

/** Icon / Play-art gradient only; not used for UI surfaces. */
val BrandGradientStart = Color(0xFFE06F69)
val BrandGradientEnd = Color(0xFF9D3C36)

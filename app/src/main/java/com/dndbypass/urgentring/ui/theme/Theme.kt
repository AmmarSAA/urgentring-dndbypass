package com.dndbypass.urgentring.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** Colours outside the M3 scheme. Answer is green (owner decision). */
@Immutable
data class ExtendedColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    /** Urgent-alert background wash: errorContainer at 72% over surface. */
    val alertWashTop: Color,
    /** Urgent-alert background wash: errorContainer at 30% over surface. */
    val alertWashMid: Color,
)

internal val LightExtended = ExtendedColors(
    success = Color(0xFF2E6C30),
    onSuccess = Color(0xFFFFFFFF),
    successContainer = Color(0xFFB1F2A9),
    onSuccessContainer = Color(0xFF0F5216),
    alertWashTop = Color(0xFFFFE2DF),
    alertWashMid = Color(0xFFFFEFED),
)

internal val DarkExtended = ExtendedColors(
    success = Color(0xFF96D68F),
    onSuccess = Color(0xFF00390A),
    successContainer = Color(0xFF15511A),
    onSuccessContainer = Color(0xFFB1F2A9),
    alertWashTop = Color(0xFF71050C),
    alertWashMid = Color(0xFF3E0C0E),
)

val LocalExtendedColors = staticCompositionLocalOf { LightExtended }

/**
 * App theme. Brand colours by default; [dynamicColor] (Android 12+ wallpaper colours) is
 * off because it would break the brand and the urgent-alert wash. No settings toggle.
 */
@Composable
fun UrgentRingTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    val extended = if (darkTheme) DarkExtended else LightExtended
    CompositionLocalProvider(LocalExtendedColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = UrTypography,
            shapes = UrShapes,
            content = content,
        )
    }
}

/** Accessor mirroring `MaterialTheme.colorScheme`: `UrgentRingTheme.extendedColors.success`. */
object UrgentRingTheme {
    val extendedColors: ExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalExtendedColors.current
}

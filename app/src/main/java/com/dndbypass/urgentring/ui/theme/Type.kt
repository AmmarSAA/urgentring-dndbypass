package com.dndbypass.urgentring.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// System Roboto (FontFamily.Default) with the M3 type scale from m3.css. No bundled
// or downloadable font: no new dependency, no added size.

private fun style(size: Int, line: Int, tracking: Float = 0f, weight: FontWeight = FontWeight.W400) =
    TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = line.sp,
        letterSpacing = tracking.sp,
    )

val UrTypography = Typography(
    displayLarge = style(57, 64, -0.25f),
    displayMedium = style(45, 52),
    displaySmall = style(36, 44),
    headlineLarge = style(32, 40),
    headlineMedium = style(28, 36),
    headlineSmall = style(24, 32),
    titleLarge = style(22, 28),
    titleMedium = style(16, 24, 0.15f, FontWeight.W500),
    titleSmall = style(14, 20, 0.1f, FontWeight.W500),
    bodyLarge = style(16, 24, 0.5f),
    bodyMedium = style(14, 20, 0.25f),
    bodySmall = style(12, 16, 0.4f),
    labelLarge = style(14, 20, 0.1f, FontWeight.W500),
    labelMedium = style(12, 16, 0.5f, FontWeight.W500),
    labelSmall = style(11, 16, 0.5f, FontWeight.W500),
)

/** Monospace family for debug-log lines and pairing codes (mockups use Roboto Mono). */
val UrMono: FontFamily = FontFamily.Monospace

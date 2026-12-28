package com.homeintelligence.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object HiColors {
    val Background = Color(0xFF0B0F14)
    val Surface = Color(0xFF131A22)
    val SurfaceHigh = Color(0xFF1B2430)
    val Outline = Color(0xFF2A3644)
    val Accent = Color(0xFF4FD1C5)
    val AccentDim = Color(0xFF1F6E67)
    val Text = Color(0xFFE8EEF4)
    val TextMuted = Color(0xFF8C9BAB)
    val Ok = Color(0xFF52D48A)
    val Warn = Color(0xFFF5B748)
    val Error = Color(0xFFF26D6D)
    val Info = Color(0xFF6EA8FE)
}

private val scheme = darkColorScheme(
    primary = HiColors.Accent,
    onPrimary = Color(0xFF00201D),
    primaryContainer = HiColors.AccentDim,
    onPrimaryContainer = HiColors.Text,
    secondary = HiColors.Info,
    background = HiColors.Background,
    onBackground = HiColors.Text,
    surface = HiColors.Surface,
    onSurface = HiColors.Text,
    surfaceVariant = HiColors.SurfaceHigh,
    onSurfaceVariant = HiColors.TextMuted,
    surfaceContainer = HiColors.Surface,
    surfaceContainerHigh = HiColors.SurfaceHigh,
    surfaceContainerHighest = HiColors.SurfaceHigh,
    outline = HiColors.Outline,
    outlineVariant = HiColors.Outline,
    error = HiColors.Error,
)

private val typography = Typography(
    headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.6.sp),
)

@Composable
fun HomeIntelligenceTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}

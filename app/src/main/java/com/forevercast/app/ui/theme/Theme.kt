package com.forevercast.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val ObsidianBg = Color(0xFF0A0D12)
val CardSurface = Color(0xFF121821)
val ElevatedSurface = Color(0xFF1A2330)
val BorderSubtle = Color(0xFF243041)
val AccentCyan = Color(0xFF00D4E6)
val AccentCyanContainer = Color(0xFF00363D)
val StatusGreen = Color(0xFF22C55E)
val StatusAmber = Color(0xFFF59E0B)
val StatusRed = Color(0xFFEF4444)
val TextPrimary = Color(0xFFF1F5F9)
val TextSecondary = Color(0xFF94A3B8)

private val ForeverDarkColorScheme = darkColorScheme(
    primary = AccentCyan,
    onPrimary = Color(0xFF002026),
    primaryContainer = AccentCyanContainer,
    onPrimaryContainer = Color(0xFF9EEFFF),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF001E2B),
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = CardSurface,
    onSurface = TextPrimary,
    surfaceVariant = ElevatedSurface,
    onSurfaceVariant = TextSecondary,
    outline = BorderSubtle,
    error = StatusRed,
    onError = Color.White
)

private val AppTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp,
        color = TextPrimary
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        color = TextPrimary
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        color = TextPrimary
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Normal,
        color = TextSecondary
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Normal,
        color = TextSecondary
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = TextPrimary
    )
)

@Composable
fun ForeverCastTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ForeverDarkColorScheme,
        typography = AppTypography,
        content = content
    )
}

package com.videocompressor.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

enum class ThemeMode(val label: String) {
    System("Auto"), Light("Light"), Dark("Dark");

    fun next(): ThemeMode = entries[(ordinal + 1) % entries.size]
}

private val LightColors = lightColorScheme(
    primary = Color(0xFF8B5A2B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDCBE),
    onPrimaryContainer = Color(0xFF2D1600),
    secondary = Color(0xFF6F5B40),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF9DFBB),
    onSecondaryContainer = Color(0xFF261A04),
    tertiary = Color(0xFF4F6B3A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD1EFB6),
    onTertiaryContainer = Color(0xFF0B2000),
    background = Color(0xFFFFF8F4),
    onBackground = Color(0xFF211A14),
    surface = Color(0xFFFFF8F4),
    onSurface = Color(0xFF211A14),
    surfaceVariant = Color(0xFFF2DFD0),
    onSurfaceVariant = Color(0xFF51443A),
    outline = Color(0xFF84746A),
    error = Color(0xFFBA1A1A),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFFB86B),
    onPrimary = Color(0xFF4A2800),
    primaryContainer = Color(0xFF6A3C10),
    onPrimaryContainer = Color(0xFFFFDCBE),
    secondary = Color(0xFFDDC4A0),
    onSecondary = Color(0xFF3E2E16),
    secondaryContainer = Color(0xFF56442B),
    onSecondaryContainer = Color(0xFFF9DFBB),
    tertiary = Color(0xFFB5D39C),
    onTertiary = Color(0xFF223620),
    tertiaryContainer = Color(0xFF384D25),
    onTertiaryContainer = Color(0xFFD1EFB6),
    background = Color(0xFF1D1610),
    onBackground = Color(0xFFECE0D8),
    surface = Color(0xFF1D1610),
    onSurface = Color(0xFFECE0D8),
    surfaceVariant = Color(0xFF50443A),
    onSurfaceVariant = Color(0xFFD5C3B7),
    outline = Color(0xFF9E8E82),
    error = Color(0xFFFFB4AB),
)

@Composable
fun VideoCompressorTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, content = content)
}

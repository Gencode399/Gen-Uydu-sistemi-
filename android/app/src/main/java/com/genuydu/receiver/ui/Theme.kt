package com.genuydu.receiver.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val GenUyduColors = darkColorScheme(
    primary = Color(0xFF4FC3F7),
    onPrimary = Color(0xFF06222E),
    secondary = Color(0xFFFFB300),
    onSecondary = Color(0xFF2A1D00),
    background = Color(0xFF070D18),
    onBackground = Color(0xFFE8EEF7),
    surface = Color(0xFF0E1830),
    onSurface = Color(0xFFE8EEF7),
    surfaceVariant = Color(0xFF16233F),
    onSurfaceVariant = Color(0xFFA9BCD6),
    error = Color(0xFFFF6B6B)
)

/** Yayin alicisi tarzi koyu tema: gece izlemede goz yormaz, TV'de de okunaklidir. */
@Composable
fun GenUyduTheme(content: @Composable () -> Unit) {
    // Uygulama her zaman koyu temadir (sistem temasi ne olursa olsun).
    val unused = isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = GenUyduColors,
        content = content
    )
}

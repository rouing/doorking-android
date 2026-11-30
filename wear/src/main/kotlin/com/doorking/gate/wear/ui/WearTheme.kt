package com.doorking.gate.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme

private val DoorkingWearColorScheme = ColorScheme(
    primary = Color(0xFF96CCFF),
    primaryDim = Color(0xFF5FA8EA),
    primaryContainer = Color(0xFF004A76),
    onPrimary = Color(0xFF003353),
    onPrimaryContainer = Color(0xFFCEE5FF),
    secondary = Color(0xFFB9C8DA),
    secondaryDim = Color(0xFF8E9FB2),
    secondaryContainer = Color(0xFF3A4857),
    onSecondary = Color(0xFF233240),
    onSecondaryContainer = Color(0xFFD5E4F7),
    tertiary = Color(0xFF7CE2A0),
    tertiaryDim = Color(0xFF55BD7B),
    tertiaryContainer = Color(0xFF0E532B),
    onTertiary = Color(0xFF00391B),
    onTertiaryContainer = Color(0xFFC8F5D6),
    surfaceContainerLow = Color(0xFF14181F),
    surfaceContainer = Color(0xFF1C212A),
    surfaceContainerHigh = Color(0xFF262C37),
    onSurface = Color(0xFFE6EBF2),
    onSurfaceVariant = Color(0xFFAAB4C2),
    outline = Color(0xFF6B7482),
    outlineVariant = Color(0xFF373F4C),
    background = Color(0xFF000000),
    onBackground = Color(0xFFE6EBF2),
    error = Color(0xFFFFB4AB),
    errorDim = Color(0xFFDB8D84),
    errorContainer = Color(0xFF93000A),
    onError = Color(0xFF690005),
    onErrorContainer = Color(0xFFFFDAD6),
)

@Composable
fun WearDoorkingTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DoorkingWearColorScheme,
        content = content,
    )
}

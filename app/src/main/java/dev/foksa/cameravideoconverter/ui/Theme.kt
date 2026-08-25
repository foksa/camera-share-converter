package dev.foksa.cameravideoconverter.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF0B7285),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC5F6FA),
    onPrimaryContainer = Color(0xFF063A42),
    secondary = Color(0xFF3D5A80),
    background = Color(0xFFF5F8FA),
    surface = Color.White,
    error = Color(0xFFBA1A1A),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF66D9E8),
    onPrimary = Color(0xFF00363D),
    primaryContainer = Color(0xFF075B68),
    secondary = Color(0xFFAFC6E9),
    background = Color(0xFF0B1720),
    surface = Color(0xFF12232E),
)

@Composable
fun CameraShareTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}


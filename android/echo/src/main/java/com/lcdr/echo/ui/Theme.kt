package com.lcdr.echo.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Teal = Color(0xFF7FD1C7)

@Composable
fun EchoTheme(content: @Composable () -> Unit) {
    val dark = darkColorScheme(
        primary = Teal,
        onPrimary = Color(0xFF00201C),
        background = Color(0xFF10131A),
        surface = Color(0xFF10131A),
        surfaceContainer = Color(0xFF1A1E27),
        surfaceContainerHigh = Color(0xFF242936),
    )
    val light = lightColorScheme(primary = Color(0xFF006A60))
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, content = content)
}

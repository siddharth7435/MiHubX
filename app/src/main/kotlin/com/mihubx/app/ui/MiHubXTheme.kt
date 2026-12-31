package com.mihubx.app.ui

import androidx.compose.runtime.Composable
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

private val MiHubColors = darkColorScheme(
    primary = androidx.compose.ui.graphics.Color(0xFFC89B5D),
    onPrimary = androidx.compose.ui.graphics.Color(0xFF14120F),
    secondary = androidx.compose.ui.graphics.Color(0xFF9EABB8),
    background = androidx.compose.ui.graphics.Color(0xFF090B10),
    surface = androidx.compose.ui.graphics.Color(0xFF12161E),
    onSurface = androidx.compose.ui.graphics.Color(0xFFF2EEE7),
)

@Composable
fun MiHubXTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = MiHubColors, content = content)
}

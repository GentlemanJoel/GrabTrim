package com.gentlemanjoel.xapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object Slate {
    val Bg = Color(0xFF262B30)
    val Bg2 = Color(0xFF1A1D20)
    val Accent = Color(0xFF4A90D9)
    val Text = Color(0xFFE4EAF0)
    val Muted = Color(0xFF8FA3B8)
    val Panel = Color(0xFF3A434C)
}

@Composable
fun GrabTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Slate.Accent,
            onPrimary = Slate.Text,
            background = Slate.Bg,
            onBackground = Slate.Text,
            surface = Slate.Panel,
            onSurface = Slate.Text,
            surfaceVariant = Slate.Bg2,
            onSurfaceVariant = Slate.Muted,
            outline = Slate.Muted,
            secondaryContainer = Slate.Panel,
            onSecondaryContainer = Slate.Text
        ),
        content = content
    )
}

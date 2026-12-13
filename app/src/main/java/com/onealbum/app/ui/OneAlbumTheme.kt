package com.onealbum.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import android.os.Build

private val Light = lightColorScheme(
    primary = Color(0xFF356859),
    secondary = Color(0xFF4F8A8B),
    tertiary = Color(0xFFF6D55C),
    surface = Color(0xFFFFFBFE)
)
private val Dark = darkColorScheme(
    primary = Color(0xFFA3D2CA),
    secondary = Color(0xFF8CCACB),
    tertiary = Color(0xFFF6D55C)
)

@Composable
fun OneAlbumTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = colors, content = content)
}

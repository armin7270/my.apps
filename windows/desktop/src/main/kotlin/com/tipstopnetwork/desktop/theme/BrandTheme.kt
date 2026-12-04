package com.tipstopnetwork.desktop.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Brand palette mirrored from the Android app
 * (ui/theme/UacTheme.kt → TipsTopBrandColors, "HidiFay clean, brand blue").
 */
object BrandColors {
    val Blue = Color(0xFF2196F3)        // brand blue, primary accent
    val Cyan = Color(0xFF22D3EE)        // connecting / gradient accent
    val Navy = Color(0xFF0A1633)        // deep navy background (dark theme)
    val NavySurface = Color(0xFF101E42) // card surface on navy
    val TextOnDark = Color(0xFFF1F5F9)
    val TextMuted = Color(0xFF9FB3C8)
    val GlassFill = Color(0x1AFFFFFF)   // translucent glass fill for the connect button
    val Success = Color(0xFF34D399)
    val Error = Color(0xFFF87171)

    val LightBackground = Color(0xFFF4F7FC)
    val LightSurface = Color(0xFFFFFFFF)
    val TextOnLight = Color(0xFF0A1633)
}

private val DarkScheme = darkColorScheme(
    primary = BrandColors.Blue,
    secondary = BrandColors.Cyan,
    background = BrandColors.Navy,
    surface = BrandColors.NavySurface,
    onBackground = BrandColors.TextOnDark,
    onSurface = BrandColors.TextOnDark,
)

private val LightScheme = lightColorScheme(
    primary = BrandColors.Blue,
    secondary = BrandColors.Cyan,
    background = BrandColors.LightBackground,
    surface = BrandColors.LightSurface,
    onBackground = BrandColors.TextOnLight,
    onSurface = BrandColors.TextOnLight,
)

/**
 * Single source of truth for the theme: [darkTheme] is a plain state value
 * held in Main, so flipping it recomposes the whole UI — the desktop fix for
 * the Android bug where the dark/light switch did not take effect.
 */
@Composable
fun TipsTopTheme(darkTheme: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkScheme else LightScheme,
        content = content,
    )
}

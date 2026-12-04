package com.bikefit.ai.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = NeonGreen,
    onPrimary = OnDarkPrimary,
    primaryContainer = NeonGreenDark,
    onPrimaryContainer = OnDarkPrimary,
    secondary = NeonGreenDark,
    onSecondary = OnDarkPrimary,
    tertiary = NeonGreen,
    background = GraphiteBackground,
    onBackground = OnDarkSurface,
    surface = GraphiteSurface,
    onSurface = OnDarkSurface,
    surfaceVariant = GraphiteSurfaceVariant,
    onSurfaceVariant = OnDarkMuted,
    error = Color(0xFFFF5252),
    onError = Color(0xFFFFFFFF)
)

private val LightColorScheme = lightColorScheme(
    primary = NeonGreenDark,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFB9F6D0),
    onPrimaryContainer = Color(0xFF00210F),
    secondary = NeonGreenDark,
    background = LightBackground,
    onBackground = Color(0xFF121619),
    surface = LightSurface,
    onSurface = Color(0xFF121619),
    surfaceVariant = Color(0xFFE4EBE7),
    error = Color(0xFFC62828)
)

@Composable
fun AI_BikeFit_Theme(
    darkTheme: Boolean = true,
    // Фирменная палитра важнее системных dynamic color.
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}

package com.nikonremote.app.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color

/**
 * Screens paint their own dark backgrounds (0xFF0D0F12 page, 0xFF14171C bars, 0xFF181C22 cards).
 * Those must be registered in the color scheme, otherwise contentColorFor() falls back to
 * LocalContentColor's default (black) and unstyled text becomes black-on-black.
 */
private val AppColors = darkColorScheme(
    primary = Color(0xFF7DD3FC),
    onPrimary = Color(0xFF00293D),
    primaryContainer = Color(0xFF0C4A6E),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = Color(0xFFB6C2D2),
    onSecondary = Color(0xFF1B2430),
    secondaryContainer = Color(0xFF243447),
    onSecondaryContainer = Color(0xFFDCEBFA),
    background = Color(0xFF0D0F12),
    onBackground = Color(0xFFE8ECF1),
    surface = Color(0xFF14171C),
    onSurface = Color(0xFFE8ECF1),
    surfaceVariant = Color(0xFF232830),
    onSurfaceVariant = Color(0xFFB4BECB),
    surfaceContainerLowest = Color(0xFF0D0F12),
    surfaceContainerLow = Color(0xFF14171C),
    surfaceContainer = Color(0xFF181C22),
    surfaceContainerHigh = Color(0xFF1F242B),
    surfaceContainerHighest = Color(0xFF282E36),
    outline = Color(0xFF6B7684),
    outlineVariant = Color(0xFF2B313B),
    error = Color(0xFFFF8A8C),
    onError = Color(0xFF3A0A0C),
)

@Composable
fun NikonRemoteTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AppColors) {
        // Fallback for any container color not in the scheme (custom buttons, tinted cards).
        CompositionLocalProvider(LocalContentColor provides AppColors.onSurface, content = content)
    }
}

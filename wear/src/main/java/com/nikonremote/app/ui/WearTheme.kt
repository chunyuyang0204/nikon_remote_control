package com.nikonremote.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import java.util.Locale

object NikonWearColors {
    val Background = Color(0xFF000000)
    val Surface = Color(0xFF16191F)
    val SurfaceAlt = Color(0xFF222730)
    val NikonGold = Color(0xFFF5B800)
    val NikonGoldDark = Color(0xFF3D2E00)
    val ConnectedGreen = Color(0xFF22C55E)
    val DangerRed = Color(0xFFEF4444)
    val WarningAmber = Color(0xFFF59E0B)
    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFF94A3B8)
    val Track = Color(0xFF2B313B)
}

private val NikonWearColorScheme = ColorScheme(
    primary = NikonWearColors.NikonGold,
    onPrimary = Color(0xFF1A1400),
    primaryContainer = NikonWearColors.NikonGoldDark,
    onPrimaryContainer = NikonWearColors.NikonGold,
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF001E2B),
    secondaryContainer = Color(0xFF1E293B),
    onSecondaryContainer = Color(0xFFE0F2FE),
    background = NikonWearColors.Background,
    onBackground = NikonWearColors.TextPrimary,
    surfaceContainerLow = NikonWearColors.Surface,
    surfaceContainer = NikonWearColors.Surface,
    surfaceContainerHigh = NikonWearColors.SurfaceAlt,
    onSurface = NikonWearColors.TextPrimary,
    onSurfaceVariant = NikonWearColors.TextSecondary,
    error = NikonWearColors.DangerRed,
    onError = Color.White,
)

@Composable
fun NikonWearTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NikonWearColorScheme,
        content = content,
    )
}

fun formatDuration(totalSec: Int): String {
    val safe = totalSec.coerceAtLeast(0)
    val h = safe / 3600
    val m = (safe % 3600) / 60
    val s = safe % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

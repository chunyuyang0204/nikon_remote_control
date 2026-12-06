package com.nikonremote.app.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Design tokens shared by every screen. Text colors are chosen to stay above 4.5:1 on [Surface]. */
object Palette {
    val Background = Color(0xFF0B0D10)
    val Surface = Color(0xFF13161B)
    val SurfaceRaised = Color(0xFF1A1E24)
    val SurfaceSunken = Color(0xFF0F1114)
    val Hairline = Color(0xFF262B33)
    val HairlineStrong = Color(0xFF353C46)

    val TextPrimary = Color(0xFFEEF1F5)
    val TextSecondary = Color(0xFFA9B2BF)
    val TextTertiary = Color(0xFF808A98)

    val Accent = Color(0xFFFFB547)
    val AccentSoft = Color(0x29FFB547)
    val OnAccent = Color(0xFF241A00)
    val Danger = Color(0xFFFF5A5F)
    val DangerSoft = Color(0x29FF5A5F)
    val Success = Color(0xFF4ADE80)
    val Info = Color(0xFF7DD3FC)
}

/** Tabular figures keep shutter / ISO / timers from jittering as digits change. */
const val TABULAR = "tnum"

private val AppColors = darkColorScheme(
    primary = Palette.Accent,
    onPrimary = Palette.OnAccent,
    primaryContainer = Color(0xFF3A2C10),
    onPrimaryContainer = Color(0xFFFFDDA8),
    secondary = Color(0xFFC9B48F),
    onSecondary = Color(0xFF2A2216),
    secondaryContainer = Color(0xFF33291A),
    onSecondaryContainer = Color(0xFFFFD596),
    tertiary = Palette.Info,
    onTertiary = Color(0xFF00293D),
    background = Palette.Background,
    onBackground = Palette.TextPrimary,
    surface = Palette.Surface,
    onSurface = Palette.TextPrimary,
    surfaceVariant = Palette.SurfaceRaised,
    onSurfaceVariant = Palette.TextSecondary,
    surfaceContainerLowest = Palette.Background,
    surfaceContainerLow = Palette.SurfaceSunken,
    surfaceContainer = Palette.Surface,
    surfaceContainerHigh = Palette.SurfaceRaised,
    surfaceContainerHighest = Color(0xFF232830),
    outline = Color(0xFF5C6573),
    outlineVariant = Palette.Hairline,
    error = Palette.Danger,
    onError = Color(0xFF3A0A0C),
    // Legacy screens still paint these literal backgrounds; registering them keeps contentColorFor() light.
    surfaceBright = Color(0xFF181C22),
    surfaceDim = Color(0xFF0D0F12),
    surfaceTint = Palette.Accent,
)

private val base = Typography()
private val AppTypography = base.copy(
    displaySmall = base.displaySmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelSmall = base.labelSmall.copy(letterSpacing = 0.3.sp),
)

/** Big numeric readouts (exposure values, timers). */
val NumericLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = TABULAR, letterSpacing = (-0.3).sp)
val NumericSmall = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = TABULAR)

@Composable
fun NikonRemoteTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AppColors, typography = AppTypography) {
        // Fallback for any container color not in the scheme (custom buttons, tinted cards).
        CompositionLocalProvider(LocalContentColor provides AppColors.onSurface, content = content)
    }
}

/** Plain text style with tabular figures, for Text() calls that only need aligned digits. */
val TabularStyle = TextStyle(fontFeatureSettings = TABULAR)

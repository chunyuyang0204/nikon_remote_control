package com.nikonremote.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Page title used by every tab: large title, one-line context underneath, optional trailing slot. */
@Composable
fun ScreenHeader(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val compact = isLandscapeLayout()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(start = 20.dp, end = 12.dp, top = if (compact) 6.dp else 14.dp, bottom = if (compact) 4.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                color = Palette.TextPrimary,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, content = trailing)
    }
}

/** The standard content card: hairline border on a raised surface, optional title row. */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    title: String? = null,
    caption: String? = null,
    trailing: @Composable RowScope.() -> Unit = {},
    contentPadding: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Palette.Surface)
            .border(1.dp, Palette.Hairline, RoundedCornerShape(18.dp))
            .padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (title != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Palette.TextPrimary)
                    if (caption != null) {
                        Text(caption, style = MaterialTheme.typography.bodySmall, color = Palette.TextSecondary)
                    }
                }
                trailing()
            }
        }
        content()
    }
}

/** Small uppercase-style section label used above groups of controls. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = Palette.TextTertiary,
        letterSpacing = 0.6.sp,
        modifier = modifier,
    )
}

/** A dot that breathes while something is in flight (pending write, live task). */
@Composable
fun PulsingDot(color: Color, modifier: Modifier = Modifier, size: Dp = 7.dp) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val halo by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Restart),
        label = "halo",
    )
    Box(
        modifier = modifier
            .size(size * 2.2f)
            .drawBehind {
                val r = this.size.minDimension / 2f
                drawCircle(color.copy(alpha = 0.35f * (1f - halo)), radius = r * (0.45f + 0.55f * halo))
                drawCircle(color, radius = size.toPx() / 2f)
            },
    )
}

/** Compact status chip: optional leading dot or icon, short text. */
@Composable
fun StatusPill(
    text: String,
    color: Color = Palette.TextSecondary,
    background: Color = Palette.SurfaceRaised,
    icon: ImageVector? = null,
    dot: Boolean = false,
    pulsing: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .height(26.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(background)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            pulsing -> { PulsingDot(color, size = 6.dp); Spacer(Modifier.width(2.dp)) }
            dot -> { Box(Modifier.size(6.dp).background(color, CircleShape)); Spacer(Modifier.width(6.dp)) }
            icon != null -> { Icon(icon, null, tint = color, modifier = Modifier.size(14.dp)); Spacer(Modifier.width(5.dp)) }
        }
        Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium, style = TabularStyle, maxLines = 1)
    }
}

/** Value stepper for discrete presets: − value + with the value centered. */
@Composable
fun PresetStepper(
    label: String,
    value: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Palette.SurfaceRaised),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepperKey("−", enabled && canDecrease, onDecrease)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontSize = 11.sp, color = Palette.TextTertiary)
            Text(value, style = NumericSmall, fontSize = 15.sp, color = if (enabled) Palette.TextPrimary else Palette.TextTertiary)
        }
        StepperKey("+", enabled && canIncrease, onIncrease)
    }
}

@Composable
private fun StepperKey(symbol: String, enabled: Boolean, onClick: () -> Unit) {
    val tint by animateColorAsState(if (enabled) Palette.TextPrimary else Palette.HairlineStrong, label = "stepperTint")
    Box(
        modifier = Modifier
            .size(48.dp)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(symbol, fontSize = 20.sp, color = tint)
    }
}

val PanelShape = RoundedCornerShape(18.dp)
val PanelBorder = androidx.compose.foundation.BorderStroke(1.dp, Palette.Hairline)

@Composable
fun panelCardColors() = androidx.compose.material3.CardDefaults.cardColors(containerColor = Palette.Surface)

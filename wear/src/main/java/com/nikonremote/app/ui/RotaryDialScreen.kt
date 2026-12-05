package com.nikonremote.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ProgressIndicatorDefaults
import androidx.wear.compose.material3.Text
import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.PropertyState

@Composable
fun RotaryDialScreen(
    propertyId: CameraPropertyId,
    property: PropertyState?,
    isOptimistic: Boolean,
    onRotaryPixels: (Float) -> Unit,
    onStep: (Int) -> Unit,
    onSwitchProperty: (CameraPropertyId) -> Unit,
    onClose: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    BackHandler(onBack = onClose)

    LaunchedEffect(propertyId) {
        focusRequester.requestFocus()
    }

    val options = property?.options.orEmpty()
    val currentIdx = options.indexOfFirst { it.rawValue == property?.currentRawValue }
    val progress = if (options.size > 1 && currentIdx >= 0) {
        currentIdx.toFloat() / (options.size - 1).toFloat()
    } else {
        0f
    }
    val prevLabel = if (currentIdx > 0) options[currentIdx - 1].label else ""
    val nextLabel = if (currentIdx >= 0 && currentIdx + 1 < options.size) options[currentIdx + 1].label else ""
    val writable = property?.isWritable == true && options.isNotEmpty()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(NikonWearColors.Background)
            .onRotaryScrollEvent { event ->
                onRotaryPixels(event.verticalScrollPixels)
                true
            }
            .focusRequester(focusRequester)
            .focusable(),
        contentAlignment = Alignment.Center,
    ) {
        // Outer bezel progress indicator
        CircularProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .fillMaxSize()
                .padding(4.dp),
            strokeWidth = 4.dp,
            colors = ProgressIndicatorDefaults.colors(
                indicatorColor = if (writable) NikonWearColors.NikonGold else NikonWearColors.WarningAmber,
                trackColor = NikonWearColors.Track,
            ),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 6.dp),
            ) {
                Text(
                    text = propertyTitle(propertyId),
                    style = MaterialTheme.typography.labelLarge,
                    color = NikonWearColors.TextSecondary,
                )
                if (isOptimistic) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(NikonWearColors.NikonGold),
                    )
                }
            }

            // Center stepper + current value
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = prevLabel,
                    fontSize = 11.sp,
                    color = NikonWearColors.TextSecondary.copy(alpha = 0.65f),
                    maxLines = 1,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StepCircleButton("－", enabled = writable) { onStep(-1) }
                    Text(
                        text = property?.currentLabel ?: "--",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            !writable -> NikonWearColors.WarningAmber
                            isOptimistic -> NikonWearColors.NikonGold
                            else -> NikonWearColors.TextPrimary
                        },
                        maxLines = 1,
                    )
                    StepCircleButton("＋", enabled = writable) { onStep(1) }
                }
                Text(
                    text = nextLabel,
                    fontSize = 11.sp,
                    color = NikonWearColors.TextSecondary.copy(alpha = 0.65f),
                    maxLines = 1,
                )
            }

            // Hint or quick property switcher + close button
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(bottom = 2.dp),
            ) {
                if (!writable && !property?.readOnlyReason.isNullOrBlank()) {
                    Text(
                        text = property?.readOnlyReason.orEmpty(),
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        color = NikonWearColors.WarningAmber,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    QuickTab("F", propertyId == CameraPropertyId.F_NUMBER) { onSwitchProperty(CameraPropertyId.F_NUMBER) }
                    QuickTab("S", propertyId == CameraPropertyId.SHUTTER_SPEED) { onSwitchProperty(CameraPropertyId.SHUTTER_SPEED) }
                    QuickTab("ISO", propertyId == CameraPropertyId.ISO) { onSwitchProperty(CameraPropertyId.ISO) }
                    QuickTab("EV", propertyId == CameraPropertyId.EV_BIAS) { onSwitchProperty(CameraPropertyId.EV_BIAS) }
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(NikonWearColors.SurfaceAlt)
                            .clickable(onClick = onClose),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "关闭",
                            tint = NikonWearColors.TextPrimary,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StepCircleButton(
    symbol: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(if (enabled) NikonWearColors.SurfaceAlt else NikonWearColors.Surface)
            .border(1.dp, NikonWearColors.Track, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = symbol,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = if (enabled) NikonWearColors.TextPrimary else NikonWearColors.TextSecondary,
        )
    }
}

@Composable
private fun QuickTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Text(
        text = label,
        fontSize = 10.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        color = if (selected) Color(0xFF1A1400) else NikonWearColors.TextSecondary,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) NikonWearColors.NikonGold else NikonWearColors.Surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 4.dp),
    )
}

private fun propertyTitle(id: CameraPropertyId): String = when (id) {
    CameraPropertyId.F_NUMBER -> "光圈 (转动表冠)"
    CameraPropertyId.SHUTTER_SPEED -> "快门 (转动表冠)"
    CameraPropertyId.ISO -> "ISO (转动表冠)"
    CameraPropertyId.EV_BIAS -> "曝光补偿 (转动表冠)"
}

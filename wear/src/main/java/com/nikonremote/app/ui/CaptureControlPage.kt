package com.nikonremote.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.UsbOff
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.nikonremote.app.wear.WearUiState
import com.nikonremote.shared.model.CameraConnectionState
import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.PropertyState

@Composable
fun CaptureControlPage(
    state: WearUiState,
    onTriggerShutter: () -> Unit,
    onTriggerAf: () -> Unit,
    onToggleAfWithShutter: () -> Unit,
    onOpenDial: (CameraPropertyId) -> Unit,
    onRequestSync: () -> Unit,
) {
    ScreenScaffold { contentPadding ->
        if (!state.phoneReachable || state.cameraState.connectionState != CameraConnectionState.CONNECTED) {
            DisconnectedWatchView(
                state = state,
                contentPadding = contentPadding,
                onRequestSync = onRequestSync,
            )
            return@ScreenScaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top camera status header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier.padding(top = 12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(NikonWearColors.ConnectedGreen),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = state.cameraState.model.ifBlank { "Nikon Z" },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = state.cameraState.exposureMode.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = NikonWearColors.NikonGold,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(NikonWearColors.NikonGoldDark, RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
                state.cameraState.batteryPercent?.let { bat ->
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "$bat%",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (bat <= 20) NikonWearColors.DangerRed else NikonWearColors.TextSecondary,
                    )
                }
            }

            // Center shutter & AF controls
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // AF-on-shutter toggle pill
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(
                            if (state.afWithShutter) NikonWearColors.SurfaceAlt else NikonWearColors.Surface,
                        )
                        .border(
                            width = 1.dp,
                            color = if (state.afWithShutter) NikonWearColors.NikonGold else NikonWearColors.Track,
                            shape = CircleShape,
                        )
                        .clickable(onClick = onToggleAfWithShutter),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (state.afWithShutter) "AF+" else "MF",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (state.afWithShutter) NikonWearColors.NikonGold else NikonWearColors.TextSecondary,
                    )
                }

                // Main Shutter Button
                val shutterEnabled = !state.busyShutter && !state.hasActiveLongTask
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(
                            if (shutterEnabled) NikonWearColors.NikonGold else NikonWearColors.SurfaceAlt,
                        )
                        .border(3.dp, Color(0xFF475569), CircleShape)
                        .clickable(enabled = shutterEnabled, onClick = onTriggerShutter),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.CameraAlt,
                        contentDescription = "快门",
                        tint = if (shutterEnabled) Color(0xFF1A1400) else NikonWearColors.TextSecondary,
                        modifier = Modifier.size(30.dp),
                    )
                }

                // Standalone AF Drive button
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(NikonWearColors.SurfaceAlt)
                        .border(1.dp, NikonWearColors.Track, CircleShape)
                        .clickable(enabled = !state.busyAf && !state.hasActiveLongTask, onClick = onTriggerAf),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.CenterFocusStrong,
                        contentDescription = "对焦",
                        tint = NikonWearColors.TextPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Bottom 2x2 Exposure Pills (tap to enter RotaryDialScreen)
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp, start = 8.dp, end = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ExposurePill(
                        shortName = "F",
                        prop = state.effectiveProperties[CameraPropertyId.F_NUMBER],
                        isOptimistic = CameraPropertyId.F_NUMBER in state.optimisticProperties,
                        onClick = { onOpenDial(CameraPropertyId.F_NUMBER) },
                        modifier = Modifier.weight(1f),
                    )
                    ExposurePill(
                        shortName = "S",
                        prop = state.effectiveProperties[CameraPropertyId.SHUTTER_SPEED],
                        isOptimistic = CameraPropertyId.SHUTTER_SPEED in state.optimisticProperties,
                        onClick = { onOpenDial(CameraPropertyId.SHUTTER_SPEED) },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ExposurePill(
                        shortName = "ISO",
                        prop = state.effectiveProperties[CameraPropertyId.ISO],
                        isOptimistic = CameraPropertyId.ISO in state.optimisticProperties,
                        onClick = { onOpenDial(CameraPropertyId.ISO) },
                        modifier = Modifier.weight(1f),
                    )
                    ExposurePill(
                        shortName = "EV",
                        prop = state.effectiveProperties[CameraPropertyId.EV_BIAS],
                        isOptimistic = CameraPropertyId.EV_BIAS in state.optimisticProperties,
                        onClick = { onOpenDial(CameraPropertyId.EV_BIAS) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ExposurePill(
    shortName: String,
    prop: PropertyState?,
    isOptimistic: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val writable = prop?.isWritable == true && prop.options.isNotEmpty()
    val rawLabel = prop?.currentLabel?.replace("ISO ", "")?.replace(" EV", "") ?: "--"
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(NikonWearColors.Surface)
            .border(
                width = 1.dp,
                color = if (isOptimistic) NikonWearColors.NikonGold else NikonWearColors.Track,
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = shortName,
            fontSize = 10.sp,
            color = if (writable) NikonWearColors.TextSecondary else NikonWearColors.WarningAmber,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = rawLabel,
            fontSize = 11.sp,
            color = if (isOptimistic) NikonWearColors.NikonGold else NikonWearColors.TextPrimary,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DisconnectedWatchView(
    state: WearUiState,
    contentPadding: PaddingValues,
    onRequestSync: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .padding(horizontal = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = if (!state.phoneReachable) Icons.Default.LinkOff else Icons.Default.UsbOff,
            contentDescription = null,
            tint = if (!state.phoneReachable) NikonWearColors.DangerRed else NikonWearColors.WarningAmber,
            modifier = Modifier.size(28.dp),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = when {
                !state.phoneReachable -> "未连接到 Pixel 手机"
                state.cameraState.connectionState == CameraConnectionState.PERMISSION_REQUIRED -> "请在手机端授权 USB"
                state.cameraState.connectionState == CameraConnectionState.CONNECTING -> "相机握手中..."
                else -> "手机未连接尼康相机"
            },
            style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.Center,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (!state.phoneReachable) {
                "请确认手表蓝牙已连接手机"
            } else {
                state.cameraState.statusMessage.ifBlank { "请用 USB-C 线连接 Z5/Zf/Z8" }
            },
            style = MaterialTheme.typography.bodySmall,
            color = NikonWearColors.TextSecondary,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(10.dp))
        FilledTonalButton(
            onClick = onRequestSync,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("重新同步", fontSize = 12.sp)
        }
    }
}

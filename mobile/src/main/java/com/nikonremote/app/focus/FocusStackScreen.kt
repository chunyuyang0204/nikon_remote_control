package com.nikonremote.app.focus

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nikonremote.app.ProbeUiState
import com.nikonremote.app.ui.AdaptivePanes
import com.nikonremote.app.ui.Palette
import com.nikonremote.app.ui.PanelBorder
import com.nikonremote.app.ui.PanelShape
import com.nikonremote.app.ui.ScreenHeader
import com.nikonremote.app.ui.panelCardColors
import androidx.compose.foundation.layout.WindowInsets
import com.nikonremote.ptp.FocusDriveDirection
import com.nikonremote.shared.model.CameraConnectionState
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FocusStackScreen(
    cameraState: ProbeUiState,
    focusState: FocusStackUiState,
    onConnectPreferred: () -> Unit,
    onSelectViewport: (FocusViewportMode) -> Unit,
    onToggleLiveView: () -> Unit,
    onJogFocus: (FocusDriveDirection, Int) -> Unit,
    onResetSteps: () -> Unit,
    onMarkPointA: () -> Unit,
    onMarkPointB: () -> Unit,
    onSelectRangeMode: (FocusRangeMode) -> Unit,
    onSelectStepDirection: (FocusDriveDirection) -> Unit,
    onSetStepSize: (Int) -> Unit,
    onSetFrameCount: (Int) -> Unit,
    onSetSettleDelayMs: (Long) -> Unit,
    onSetAlignEnabled: (Boolean) -> Unit,
    onSetBacklashCompensation: (Boolean) -> Unit,
    onSetDownloadRawDuringSweep: (Boolean) -> Unit,
    onStartStacking: () -> Unit,
    onStopStacking: () -> Unit,
    onSavePreviewJpeg: () -> Unit,
    onRunFullResRefine: () -> Unit,
) {
    val isConnected = cameraState.connectionState == CameraConnectionState.CONNECTED
    val isBusy = focusState.isRunning || focusState.isRefiningFullRes
    val plan = focusState.computedPlan

    Scaffold(
        topBar = {
            ScreenHeader(
                title = "景深合成",
                subtitle = if (isConnected) {
                                "${cameraState.profile.displayName.substringBefore(" (")} · 挡位 ${cameraState.exposureMode.label} · 相对焦点 ${focusState.currentRelativeSteps} 步"
                            } else {
                                "未连接相机 · 请通过 USB-C 连接尼康 Z 机身"
                            },
            )
        },
        containerColor = Palette.Background,
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        AdaptivePanes(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            primary = {
                if (!isConnected) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF2B1C1C)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "请先连接相机后再进行遥控调焦与合成",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFFFCCCC),
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Button(onClick = onConnectPreferred) {
                                    Text("一键连接")
                                }
                            }
                        }
                    }
                }

                // 1. Viewport Card (LiveView / Real-time Fused / Depth Heatmap)
                item {
                    Card(colors = panelCardColors(), border = PanelBorder, shape = PanelShape,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                FocusViewportMode.entries.forEachIndexed { index, mode ->
                                    SegmentedButton(
                                        selected = focusState.viewportMode == mode,
                                        onClick = { onSelectViewport(mode) },
                                        shape = SegmentedButtonDefaults.itemShape(
                                            index = index,
                                            count = FocusViewportMode.entries.size,
                                        ),
                                    ) {
                                        Text(mode.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }

                            val activeBitmap = when (focusState.viewportMode) {
                                FocusViewportMode.LIVE_VIEW -> focusState.liveViewBitmap
                                FocusViewportMode.FUSED_PREVIEW -> focusState.fusedPreviewBitmap
                                FocusViewportMode.DEPTH_MAP -> focusState.depthMapBitmap
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(3f / 2f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF0A0C0E))
                                    .border(1.dp, Color(0xFF2B323D), RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (activeBitmap != null) {
                                    Image(
                                        bitmap = activeBitmap.asImageBitmap(),
                                        contentDescription = focusState.viewportMode.label,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    Text(
                                        text = when (focusState.viewportMode) {
                                            FocusViewportMode.LIVE_VIEW -> "点击下方“开启 LiveView”查看相机实时取景"
                                            FocusViewportMode.FUSED_PREVIEW -> "开始拍摄后，每张新图将在此实时叠加变清晰"
                                            FocusViewportMode.DEPTH_MAP -> "热力图颜色表示各区域取自第几张（红近→蓝远）"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFF8C96A5),
                                        modifier = Modifier.padding(16.dp),
                                    )
                                }

                                val overlayBadge = when {
                                    focusState.isRefiningFullRes ->
                                        "精合成 ${focusState.refineProgressCurrent}/${focusState.refineProgressTotal}"
                                    focusState.isRunning ->
                                        "已拍 ${focusState.capturedCount}/${focusState.targetTotalFrames} · 已融合 ${focusState.fusedCount}"
                                    focusState.viewportMode == FocusViewportMode.LIVE_VIEW && focusState.liveViewStreaming ->
                                        String.format(Locale.US, "LiveView %.1f fps", focusState.liveViewFps)
                                    focusState.fusedCount > 0 ->
                                        "已融合 ${focusState.fusedCount} 帧"
                                    else -> null
                                }
                                if (overlayBadge != null) {
                                    Text(
                                        text = overlayBadge,
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(8.dp)
                                            .background(Color(0xAA000000), RoundedCornerShape(4.dp))
                                            .padding(horizontal = 6.dp, vertical = 3.dp),
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                FilledTonalButton(
                                    onClick = onToggleLiveView,
                                    enabled = isConnected && !isBusy,
                                ) {
                                    Text(if (focusState.liveViewStreaming) "停止 LiveView" else "开启 LiveView")
                                }
                                Text(
                                    text = "当前位置: ${focusState.currentRelativeSteps} 步",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color(0xFFAEC6FF),
                                )
                            }
                        }
                    }
                }

                // 2. Manual Focus Jog Card (0x9204 verification & A/B positioning)
                item {
                    Card(colors = panelCardColors(), border = PanelBorder, shape = PanelShape,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "遥控微调对焦 (0x9204 MfDrive)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                OutlinedButton(
                                    onClick = onResetSteps,
                                    enabled = !isBusy,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text("坐标归零", fontSize = 12.sp)
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                val jogButtons = listOf(
                                    Triple("<<<", FocusDriveDirection.INFINITY_TO_CLOSEST, 2000),
                                    Triple("<<", FocusDriveDirection.INFINITY_TO_CLOSEST, 500),
                                    Triple("<", FocusDriveDirection.INFINITY_TO_CLOSEST, 100),
                                    Triple(">", FocusDriveDirection.CLOSEST_TO_INFINITY, 100),
                                    Triple(">>", FocusDriveDirection.CLOSEST_TO_INFINITY, 500),
                                    Triple(">>>", FocusDriveDirection.CLOSEST_TO_INFINITY, 2000),
                                )
                                jogButtons.forEach { (label, dir, steps) ->
                                    FilledTonalButton(
                                        onClick = { onJogFocus(dir, steps) },
                                        enabled = isConnected && !isBusy,
                                        modifier = Modifier.weight(1f),
                                        contentPadding = PaddingValues(vertical = 8.dp, horizontal = 2.dp),
                                    ) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(label, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                            Text("$steps", fontSize = 9.sp, color = Color(0xFFAEB8C4))
                                        }
                                    }
                                }
                            }
                            Text(
                                text = "左拉近 (∞→近) / 右推远 (近→∞) · 需带马达 AF 镜头",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

            },
            secondary = {
                // 3. Range & Sweep Parameters Card
                item {
                    Card(colors = panelCardColors(), border = PanelBorder, shape = PanelShape,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "步进范围与合成策略",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = focusState.rangeMode == FocusRangeMode.AB_RANGE,
                                    onClick = { if (!isBusy) onSelectRangeMode(FocusRangeMode.AB_RANGE) },
                                    label = { Text("A/B 起止点模式") },
                                )
                                FilterChip(
                                    selected = focusState.rangeMode == FocusRangeMode.STEP_COUNT,
                                    onClick = { if (!isBusy) onSelectRangeMode(FocusRangeMode.STEP_COUNT) },
                                    label = { Text("起点 + 步长 + 张数") },
                                )
                            }

                            if (focusState.rangeMode == FocusRangeMode.AB_RANGE) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = onMarkPointA,
                                        enabled = !isBusy,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(
                                            text = focusState.pointASteps?.let { "重设起点 A ($it)" } ?: "设为起点 A",
                                            maxLines = 1,
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = onMarkPointB,
                                        enabled = !isBusy,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(
                                            text = focusState.pointBSteps?.let { "重设终点 B ($it)" } ?: "设为终点 B",
                                            maxLines = 1,
                                        )
                                    }
                                }
                            } else {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FocusDriveDirection.entries.forEach { dir ->
                                        FilterChip(
                                            selected = focusState.stepDirection == dir,
                                            onClick = { if (!isBusy) onSelectStepDirection(dir) },
                                            label = { Text(dir.label) },
                                        )
                                    }
                                }
                                Text(
                                    text = "每张步进步长: ${focusState.stepSize}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(50, 150, 300, 600, 1200).forEach { preset ->
                                        FilterChip(
                                            selected = focusState.stepSize == preset,
                                            onClick = { if (!isBusy) onSetStepSize(preset) },
                                            label = { Text("$preset") },
                                        )
                                    }
                                }
                            }

                            // Frame count stepper & presets
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("拍摄张数: ${focusState.frameCount}", style = MaterialTheme.typography.bodySmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    OutlinedButton(
                                        onClick = { onSetFrameCount(focusState.frameCount - 1) },
                                        enabled = !isBusy && focusState.frameCount > 2,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                    ) { Text("-") }
                                    OutlinedButton(
                                        onClick = { onSetFrameCount(focusState.frameCount + 1) },
                                        enabled = !isBusy && focusState.frameCount < 100,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                    ) { Text("+") }
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(5, 10, 15, 25, 40).forEach { cnt ->
                                    FilterChip(
                                        selected = focusState.frameCount == cnt,
                                        onClick = { if (!isBusy) onSetFrameCount(cnt) },
                                        label = { Text("${cnt}张") },
                                    )
                                }
                            }

                            // Settle delay
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("步进后等待稳像: ${focusState.settleDelayMs}ms", style = MaterialTheme.typography.bodySmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    listOf(0L, 200L, 500L).forEach { ms ->
                                        FilterChip(
                                            selected = focusState.settleDelayMs == ms,
                                            onClick = { if (!isBusy) onSetSettleDelayMs(ms) },
                                            label = { Text("${ms}ms", fontSize = 11.sp) },
                                        )
                                    }
                                }
                            }

                            HorizontalDivider(color = Color(0xFF28303B))

                            SwitchRow(
                                label = "呼吸效应自动对齐 (缩放 + 平移配准)",
                                checked = focusState.alignEnabled,
                                enabled = !isBusy,
                                onCheckedChange = onSetAlignEnabled,
                            )
                            if (focusState.rangeMode == FocusRangeMode.AB_RANGE) {
                                SwitchRow(
                                    label = "回程消隙补偿 (返回 A 点时过冲 200 步再拉齐)",
                                    checked = focusState.backlashCompensation,
                                    enabled = !isBusy,
                                    onCheckedChange = onSetBacklashCompensation,
                                )
                            }
                            SwitchRow(
                                label = "拍摄时同步拉取 NEF 原图（否则精合成时再拉）",
                                checked = focusState.downloadRawDuringSweep,
                                enabled = !isBusy,
                                onCheckedChange = onSetDownloadRawDuringSweep,
                            )

                            val summaryLine = if (plan.isValid) {
                                buildString {
                                    append("计划：${plan.direction.label} · 每步 ${plan.stepPerShot} · 共 ${plan.totalFrames} 张")
                                    if (plan.preMoveSteps > 0) {
                                        append("（先归位 A ${plan.preMoveSteps} 步）")
                                    }
                                    if (plan.warning != null) {
                                        append("\n注意：${plan.warning}")
                                    }
                                }
                            } else {
                                plan.error.orEmpty()
                            }
                            Text(
                                text = summaryLine,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (plan.isValid) Color(0xFF8BE2A6) else Color(0xFFFFB4A9),
                            )
                        }
                    }
                }

                // 4. Execution & Export Card
                item {
                    Card(colors = panelCardColors(), border = PanelBorder, shape = PanelShape,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (focusState.isRunning) {
                                val total = focusState.targetTotalFrames.coerceAtLeast(1)
                                LinearProgressIndicator(
                                    progress = { focusState.fusedCount.toFloat() / total.toFloat() },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Button(
                                    onClick = onStopStacking,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("停止拍摄（已拍 ${focusState.capturedCount}/$total）")
                                }
                            } else if (focusState.isRefiningFullRes) {
                                val total = focusState.refineProgressTotal.coerceAtLeast(1)
                                LinearProgressIndicator(
                                    progress = { focusState.refineProgressCurrent.toFloat() / total.toFloat() },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    text = "全分辨率精合成中 ${focusState.refineProgressCurrent}/$total...",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            } else {
                                Button(
                                    onClick = onStartStacking,
                                    enabled = isConnected && plan.isValid,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("开始步进拍摄并实时合成")
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onSavePreviewJpeg,
                                    enabled = !isBusy && focusState.fusedPreviewBitmap != null,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("保存预览 JPEG", maxLines = 1, fontSize = 12.sp)
                                }
                                FilledTonalButton(
                                    onClick = onRunFullResRefine,
                                    enabled = !isBusy && focusState.canRefineFullRes,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("全分辨率精合成", maxLines = 1, fontSize = 12.sp)
                                }
                            }

                            Text(
                                text = focusState.statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFD5DCE6),
                            )
                            if (focusState.lastExportPath != null) {
                                Text(
                                    text = "导出文件: ${focusState.lastExportPath}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color(0xFF9DD9A8),
                                )
                            }
                        }
                    }
                }

                // 5. Per-frame alignment & sharpness telemetry
                if (focusState.frameLogs.isNotEmpty()) {
                    item {
                        Text(
                            text = "逐帧对齐与融合明细 (${focusState.frameLogs.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    items(focusState.frameLogs.reversed()) { entry ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF14181E)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "#${entry.frameIndex} ${entry.filename}",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color.White,
                                )
                                Text(
                                    text = if (entry.accepted) {
                                        String.format(
                                            Locale.US,
                                            "s=%.3f (%.1f,%.1f) 清晰占比=%.0f%% · %dms",
                                            entry.scale,
                                            entry.tx,
                                            entry.ty,
                                            entry.wonRatio * 100f,
                                            entry.elapsedMs,
                                        )
                                    } else {
                                        entry.message
                                    },
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (entry.accepted) Color(0xFFA8D8B9) else Color(0xFFFFB4A9),
                                )
                            }
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}

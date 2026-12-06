package com.nikonremote.app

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import com.nikonremote.app.host.formatElapsedSeconds
import com.nikonremote.ptp.PtpConstants
import com.nikonremote.shared.model.CameraConnectionState
import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.PropertyState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProbeScreen(
    state: ProbeUiState,
    onRefreshUsb: () -> Unit,
    onConnectPreferred: () -> Unit,
    onConnectDevice: (String) -> Unit,
    onDisconnect: () -> Unit,
    onRefreshState: () -> Unit,
    onStepProperty: (CameraPropertyId, Int) -> Unit,
    onTriggerAf: () -> Unit,
    onCapture: (Boolean) -> Unit,
    onToggleAutoThumb: (Boolean) -> Unit,
    onStartBulb: () -> Unit,
    onStopBulb: () -> Unit,
    onStopInterval: () -> Unit,
    onSyncWatch: () -> Unit,
    onSetAppMode: (Int) -> Unit,
    onSetLiveView: (Boolean) -> Unit,
    onStartMovie: () -> Unit,
    onStopMovie: () -> Unit,
    onSetHostMode: (Boolean) -> Unit,
    onPollEvents: () -> Unit,
    onExportReport: () -> Unit,
    onClearLogs: () -> Unit,
) {
    val isConnected = state.connectionState == CameraConnectionState.CONNECTED

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Nikon Z PTP 协议探针",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = if (isConnected) {
                                "${state.profile.displayName} · 电量 ${state.batteryPercent?.let { "$it%" } ?: "--"} · 挡位 ${state.exposureMode.label}"
                            } else {
                                "Stage 0 · Z5 / Zf / Z8 USB Host 诊断台"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onRefreshUsb) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新 USB")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF14171C),
                    titleContentColor = Color.White,
                ),
            )
        },
        containerColor = Color(0xFF0D0F12),
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (state.busyAction) {
                item {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            // 1. USB & Camera Connection Card
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF181C22)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (isConnected) Icons.Default.CameraAlt else Icons.Default.Usb,
                                    contentDescription = null,
                                    tint = if (isConnected) Color(0xFF4ADE80) else Color(0xFFFBBF24),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = when (state.connectionState) {
                                        CameraConnectionState.CONNECTED -> "已连接: ${state.model} (SN ${state.serialNumber})"
                                        CameraConnectionState.CONNECTING -> "正在握手 PTP 会话..."
                                        CameraConnectionState.PERMISSION_REQUIRED -> "等待 USB 授权..."
                                        CameraConnectionState.ERROR -> "连接异常"
                                        CameraConnectionState.DISCONNECTED -> "未连接相机"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            if (isConnected) {
                                OutlinedButton(onClick = onDisconnect, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                                    Text("断开")
                                }
                            } else {
                                Button(onClick = onConnectPreferred, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                                    Text("授权并连接")
                                }
                            }
                        }

                        Text(
                            text = state.statusBanner,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCBD5E1),
                        )

                        if (!isConnected && state.usbDevices.isNotEmpty()) {
                            HorizontalDivider(color = Color(0xFF2B313B))
                            Text(
                                text = "检测到的 USB 设备 (${state.usbDevices.size}):",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF94A3B8),
                            )
                            state.usbDevices.forEach { dev ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "${dev.displayName} [${PtpConstants.formatHex16(dev.vendorId)}:${PtpConstants.formatHex16(dev.productId)}]",
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    FilledTonalButton(
                                        onClick = { onConnectDevice(dev.deviceName) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                    ) {
                                        Text(if (dev.hasPermission) "连接" else "授权")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 1.5 Pixel Watch & Hosted Tasks Card
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF181C22)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val watchOnline = state.connectedWatches.isNotEmpty()
                                Icon(
                                    imageVector = Icons.Default.Watch,
                                    contentDescription = null,
                                    tint = if (watchOnline) Color(0xFF38BDF8) else Color(0xFF8B97A8),
                                )
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = "Pixel Watch 手表遥控与托管任务",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = if (watchOnline) {
                                            "在线节点: ${state.connectedWatches.joinToString { it.displayName }}"
                                        } else {
                                            "未检测到已连接的手表节点（请确认同签名且已蓝牙配对）"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF94A3B8),
                                    )
                                }
                            }
                            FilledTonalButton(
                                onClick = onSyncWatch,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            ) {
                                Text("同步手表")
                            }
                        }

                        if (state.bulbActive || state.intervalActive || state.movieRecording) {
                            HorizontalDivider(color = Color(0xFF2B313B))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (state.bulbActive) {
                                    val targetLabel = state.bulbTargetSeconds?.let { " / ${formatElapsedSeconds(it)}" } ?: ""
                                    Button(
                                        onClick = onStopBulb,
                                        enabled = !state.bulbUsesNativeShutter,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                                    ) {
                                        Text(
                                            if (state.bulbUsesNativeShutter) {
                                                "原生定时 ${formatElapsedSeconds(state.bulbElapsedSec)}$targetLabel"
                                            } else {
                                                "停止 B 门 (${formatElapsedSeconds(state.bulbElapsedSec)}$targetLabel)"
                                            },
                                        )
                                    }
                                }
                                if (state.intervalActive) {
                                    val totalStr = if (state.intervalTotalShots > 0) "${state.intervalTotalShots}" else "∞"
                                    Button(
                                        onClick = onStopInterval,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                                    ) {
                                        Text(
                                            if (state.intervalReconnecting) {
                                                "停止间隔摄影（相机重连中，已拍 ${state.intervalCompletedShots}/$totalStr）"
                                            } else {
                                                "停止间隔摄影 (${state.intervalCompletedShots}/$totalStr)"
                                            },
                                        )
                                    }
                                }
                                if (state.movieRecording) {
                                    Button(
                                        onClick = onStopMovie,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                                    ) {
                                        Text("停止录像")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. Exposure Parameter Panel
            if (isConnected) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF181C22)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "核心曝光参数 (实机读写)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "AppMode=${state.applicationMode ?: "--"} · LV=${state.liveViewSelector ?: "--"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF94A3B8),
                                )
                            }

                            ExposureRow("光圈 F", state.properties[CameraPropertyId.F_NUMBER], pending = CameraPropertyId.F_NUMBER in state.pendingProperties) { delta ->
                                onStepProperty(CameraPropertyId.F_NUMBER, delta)
                            }
                            ExposureRow("快门 S", state.properties[CameraPropertyId.SHUTTER_SPEED], pending = CameraPropertyId.SHUTTER_SPEED in state.pendingProperties) { delta ->
                                onStepProperty(CameraPropertyId.SHUTTER_SPEED, delta)
                            }
                            ExposureRow("感光度 ISO", state.properties[CameraPropertyId.ISO], pending = CameraPropertyId.ISO in state.pendingProperties) { delta ->
                                onStepProperty(CameraPropertyId.ISO, delta)
                            }
                            ExposureRow("曝光补偿 EV", state.properties[CameraPropertyId.EV_BIAS], pending = CameraPropertyId.EV_BIAS in state.pendingProperties) { delta ->
                                onStepProperty(CameraPropertyId.EV_BIAS, delta)
                            }
                        }
                    }
                }

                // 3. Stage-0 Probe Actions
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF181C22)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("阶段 0 探针实测操作", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("拍后拉缩略图", style = MaterialTheme.typography.labelSmall)
                                    Spacer(Modifier.width(6.dp))
                                    Switch(checked = state.autoFetchThumb, onCheckedChange = onToggleAutoThumb)
                                }
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = onExportReport,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
                                ) {
                                    Text("导出协议画像")
                                }
                                FilledTonalButton(onClick = onRefreshState) { Text("刷新状态") }
                                FilledTonalButton(onClick = onPollEvents) { Text("轮询事件") }
                                FilledTonalButton(onClick = onTriggerAf) { Text("AF 对焦") }
                                Button(onClick = { onCapture(false) }) { Text("拍照(无AF)") }
                                Button(onClick = { onCapture(true) }) { Text("拍照(带AF)") }
                            }

                            HorizontalDivider(color = Color(0xFF2B313B))
                            Text("B 门与控制权测试", style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (!state.bulbActive) {
                                    Button(
                                        onClick = onStartBulb,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEA580C)),
                                    ) { Text("B 门开启") }
                                } else {
                                    Button(
                                        onClick = onStopBulb,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                                    ) { Text("停止 B 门 (${state.bulbElapsedSec}s)") }
                                }
                                FilledTonalButton(onClick = { onSetHostMode(true) }) { Text("Host模式(1)") }
                                FilledTonalButton(onClick = { onSetHostMode(false) }) { Text("机身模式(0)") }
                            }

                            HorizontalDivider(color = Color(0xFF2B313B))
                            Text("录像前置与启停测试 (Z5/Zf/Z8 实机摸底)", style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                FilledTonalButton(onClick = { onSetAppMode(1) }) { Text("AppMode=1") }
                                FilledTonalButton(onClick = { onSetAppMode(0) }) { Text("AppMode=0") }
                                FilledTonalButton(onClick = { onSetLiveView(true) }) { Text("开 LiveView") }
                                FilledTonalButton(onClick = { onSetLiveView(false) }) { Text("关 LiveView") }
                                if (!state.movieRecording) {
                                    Button(
                                        onClick = onStartMovie,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB91C1C)),
                                    ) { Text("开始录像") }
                                } else {
                                    Button(
                                        onClick = onStopMovie,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                                    ) { Text("停止录像") }
                                }
                            }
                        }
                    }
                }
            }

            // 4. Thumbnail Preview Card
            if (state.lastThumbBitmap != null) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF181C22)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Image(
                                bitmap = state.lastThumbBitmap.asImageBitmap(),
                                contentDescription = "Latest Thumbnail",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(84.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .border(1.dp, Color(0xFF334155), RoundedCornerShape(8.dp)),
                            )
                            Column {
                                Text("最新缩略图回传 (0x100A)", style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = state.lastThumbMeta,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF94A3B8),
                                )
                            }
                        }
                    }
                }
            }

            // 5. Protocol Log Console Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "PTP 协议日志 (${state.logs.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = Color(0xFFCBD5E1),
                    )
                    OutlinedButton(
                        onClick = onClearLogs,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    ) {
                        Text("清空")
                    }
                }
            }

            if (state.logs.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF111419), RoundedCornerShape(8.dp))
                            .padding(14.dp),
                    ) {
                        Text(
                            text = "暂无协议日志。连接相机后将实时记录每个 PTP 指令、响应码和耗时。",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF8B97A8),
                        )
                    }
                }
            } else {
                items(state.logs.asReversed()) { line ->
                    val isErr = line.contains("[ERR/")
                    Text(
                        text = line,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = if (isErr) Color(0xFFF87171) else Color(0xFFA7F3D0),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF111419), RoundedCornerShape(4.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ExposureRow(
    title: String,
    prop: PropertyState?,
    pending: Boolean,
    onStep: (Int) -> Unit,
) {
    val label = prop?.currentLabel ?: "--"
    val writable = prop?.isWritable == true && !prop.options.isEmpty()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF111419), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8))
                    if (pending) {
                        Spacer(Modifier.width(6.dp))
                        Box(Modifier.size(6.dp).background(Color(0xFF38BDF8), RoundedCornerShape(3.dp)))
                        Spacer(Modifier.width(4.dp))
                        Text("等待相机确认", style = MaterialTheme.typography.labelSmall, color = Color(0xFF38BDF8))
                    }
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (writable) Color.White else Color(0xFF8B97A8),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(
                    onClick = { onStep(-1) },
                    enabled = writable,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                ) { Text("－") }
                FilledTonalButton(
                    onClick = { onStep(1) },
                    enabled = writable,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                ) { Text("＋") }
            }
        }
        if (prop != null && !prop.isWritable && !prop.readOnlyReason.isNullOrBlank()) {
            Text(
                text = "只读: ${prop.readOnlyReason}",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFFBBF24),
            )
        } else if (prop != null && prop.options.isNotEmpty()) {
            Text(
                text = "枚举档位: ${prop.options.size} 项",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF8B97A8),
            )
        }
    }
}

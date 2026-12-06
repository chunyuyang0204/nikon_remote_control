package com.nikonremote.app.device

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nikonremote.app.ProbeUiState
import com.nikonremote.app.ui.AdaptivePanes
import com.nikonremote.app.ui.Palette
import com.nikonremote.app.ui.Panel
import com.nikonremote.app.ui.ScreenHeader
import com.nikonremote.app.ui.SectionLabel
import com.nikonremote.app.ui.StatusPill
import com.nikonremote.app.ui.TABULAR
import com.nikonremote.app.ui.TabularStyle
import com.nikonremote.shared.model.CameraConnectionState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DeviceActions(
    val onRefreshState: () -> Unit,
    val onDisconnect: () -> Unit,
    val onToggleAutoThumb: (Boolean) -> Unit,
    val onSetHostMode: (Boolean) -> Unit,
    val onSyncWatch: () -> Unit,
    val onSetAppMode: (Int) -> Unit,
    val onSetLiveView: (Boolean) -> Unit,
    val onPollEvents: () -> Unit,
    val onExportReport: () -> Unit,
    val onClearLogs: () -> Unit,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceScreen(state: ProbeUiState, actions: DeviceActions) {
    val connected = state.connectionState == CameraConnectionState.CONNECTED
    var diagnosticsOpen by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(title = "设备", subtitle = if (connected) "${state.model} · SN ${state.serialNumber}" else "未连接相机")
        AdaptivePanes(
            modifier = Modifier.fillMaxSize(),
            primaryWeight = 1f,
            primary = {
                item {
                    Panel(title = "相机") {
                        InfoRow("机型", if (connected) state.profile.displayName.ifBlank { state.model } else "—")
                        InfoRow("挡位", if (connected) state.exposureMode.label else "—")
                        InfoRow("电量", state.batteryPercent?.let { "$it%" } ?: "—")
                        InfoRow("状态", state.statusBanner, multiline = true)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            FilledTonalButton(onClick = actions.onRefreshState, enabled = connected, modifier = Modifier.weight(1f)) {
                                Text("刷新状态")
                            }
                            OutlinedButton(onClick = actions.onDisconnect, enabled = connected, modifier = Modifier.weight(1f)) {
                                Text("断开相机", color = if (connected) Palette.Danger else Palette.TextTertiary)
                            }
                        }
                    }
                }
                item {
                    Panel(title = "控制") {
                        ToggleRow("拍后回传缩略图", "每次拍摄后把小图传回手机和手表", state.autoFetchThumb, true, actions.onToggleAutoThumb)
                        HorizontalDivider(color = Palette.Hairline)
                        ToggleRow("Host 控制", "由手机接管拍摄（机身按键暂时无效）", state.hostModeActive, connected, actions.onSetHostMode)
                    }
                }
                item {
                    val online = state.connectedWatches.isNotEmpty()
                    Panel(
                        title = "Pixel Watch",
                        caption = if (online) state.connectedWatches.joinToString { it.displayName } else "未检测到已配对的手表",
                        trailing = {
                            Icon(Icons.Default.Watch, null, tint = if (online) Palette.Success else Palette.TextTertiary)
                        },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                state.lastWatchSyncMs?.let {
                                    "上次同步 " + SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(it))
                                } ?: "尚未同步",
                                color = Palette.TextSecondary,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f),
                            )
                            FilledTonalButton(onClick = actions.onSyncWatch, enabled = online) { Text("立即同步") }
                        }
                    }
                }
            },
            secondary = {
                item {
                    val rotation by animateFloatAsState(if (diagnosticsOpen) 180f else 0f, label = "chevron")
                    Panel {
                        Row(
                            Modifier.fillMaxWidth().clickable { diagnosticsOpen = !diagnosticsOpen },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("协议诊断台", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Palette.TextPrimary)
                                Text("开发与排障用的底层操作和 PTP 日志", fontSize = 12.sp, color = Palette.TextSecondary)
                            }
                            StatusPill("${state.logs.size}")
                            Spacer(Modifier.width(6.dp))
                            Icon(Icons.Default.ExpandMore, null, tint = Palette.TextSecondary, modifier = Modifier.rotate(rotation))
                        }
                        AnimatedVisibility(
                            visible = diagnosticsOpen,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut(),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                SectionLabel("会话", Modifier.padding(top = 6.dp))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton(onClick = actions.onPollEvents, enabled = connected) { Text("轮询事件") }
                                    FilledTonalButton(onClick = actions.onExportReport, enabled = connected) { Text("导出协议画像") }
                                }
                                SectionLabel("应用模式 / LiveView")
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { actions.onSetAppMode(1) }, enabled = connected) { Text("AppMode 1") }
                                    OutlinedButton(onClick = { actions.onSetAppMode(0) }, enabled = connected) { Text("AppMode 0") }
                                    OutlinedButton(onClick = { actions.onSetLiveView(true) }, enabled = connected) { Text("开 LV") }
                                    OutlinedButton(onClick = { actions.onSetLiveView(false) }, enabled = connected) { Text("关 LV") }
                                }
                                Text(
                                    "AppMode=${state.applicationMode ?: "--"} · LV=${state.liveViewSelector ?: "--"}" +
                                        (state.lastReportPath?.let { "\n上次导出：$it" } ?: ""),
                                    fontSize = 12.sp,
                                    color = Palette.TextTertiary,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }
                if (diagnosticsOpen) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
                            SectionLabel("PTP 日志（最新在上）", Modifier.weight(1f))
                            TextButton(onClick = actions.onClearLogs, enabled = state.logs.isNotEmpty()) { Text("清空") }
                        }
                    }
                    if (state.logs.isEmpty()) {
                        item { Text("暂无日志", color = Palette.TextTertiary, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp)) }
                    }
                    items(state.logs.asReversed().take(300)) { line ->
                        LogLine(line)
                    }
                }
            },
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String, multiline: Boolean = false) {
    Row(verticalAlignment = if (multiline) Alignment.Top else Alignment.CenterVertically) {
        Text(label, color = Palette.TextTertiary, fontSize = 13.sp, modifier = Modifier.width(56.dp))
        Text(
            value,
            color = Palette.TextPrimary,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            style = TabularStyle,
            maxLines = if (multiline) 4 else 1,
        )
    }
}

@Composable
private fun ToggleRow(title: String, caption: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (enabled) Palette.TextPrimary else Palette.TextTertiary, fontSize = 15.sp)
            Text(caption, color = Palette.TextSecondary, fontSize = 12.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun LogLine(line: String) {
    val isErr = line.contains("[ERR/")
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Palette.SurfaceSunken)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Box(
            Modifier
                .width(2.dp)
                .height(14.dp)
                .background(if (isErr) Palette.Danger else Palette.Success.copy(alpha = 0.6f)),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            line,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = if (isErr) Color(0xFFFF9A9D) else Palette.TextSecondary,
        )
    }
}

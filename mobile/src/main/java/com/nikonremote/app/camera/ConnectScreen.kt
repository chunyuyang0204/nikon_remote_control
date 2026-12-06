package com.nikonremote.app.camera

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nikonremote.app.ProbeUiState
import com.nikonremote.app.ui.Palette
import com.nikonremote.app.ui.ScreenHeader
import com.nikonremote.app.ui.isLandscapeLayout
import com.nikonremote.shared.model.CameraConnectionState

@Composable
fun ConnectScreen(
    state: ProbeUiState,
    onConnectPreferred: () -> Unit,
    onConnectDevice: (String) -> Unit,
    onRefreshUsb: () -> Unit,
) {
    val connecting = state.connectionState == CameraConnectionState.CONNECTING
    val nikon = state.usbDevices.filter { it.isNikon }
    val landscape = isLandscapeLayout()

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(title = "连接相机", subtitle = "USB-C 直连尼康 Z 系列") {
            IconButton(onClick = onRefreshUsb) { Icon(Icons.Default.Refresh, "重新检测", tint = Palette.TextSecondary) }
        }
        val body: @Composable (Modifier) -> Unit = { m ->
            Column(m, horizontalAlignment = Alignment.CenterHorizontally) {
                SearchBeacon(active = nikon.isEmpty() || connecting, connecting = connecting)
                Spacer(Modifier.height(18.dp))
                AnimatedContent(
                    targetState = when {
                        connecting -> "正在建立 PTP 会话…"
                        state.connectionState == CameraConnectionState.PERMISSION_REQUIRED -> "请在系统弹窗中允许访问相机"
                        state.connectionState == CameraConnectionState.ERROR -> "连接失败，请重试"
                        nikon.isNotEmpty() -> "已检测到 ${nikon.first().displayName}"
                        else -> "等待相机接入"
                    },
                    transitionSpec = { fadeIn(tween(250)).togetherWith(fadeOut(tween(150))) },
                    label = "connectTitle",
                ) { Text(it, style = MaterialTheme.typography.titleLarge, color = Palette.TextPrimary, textAlign = TextAlign.Center) }
                Spacer(Modifier.height(6.dp))
                Text(
                    state.statusBanner,
                    color = Palette.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 360.dp).padding(horizontal = 24.dp),
                )
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = onConnectPreferred,
                    enabled = !connecting,
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Accent, contentColor = Palette.OnAccent),
                    modifier = Modifier.widthIn(min = 220.dp).height(52.dp),
                ) {
                    Text(if (nikon.any { it.hasPermission }) "连接相机" else "授权并连接", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        val side: @Composable (Modifier) -> Unit = { m ->
            Column(m, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.usbDevices.isNotEmpty()) {
                    state.usbDevices.forEach { dev ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(Palette.Surface)
                                .border(1.dp, if (dev.isNikon) Palette.Accent.copy(alpha = 0.4f) else Palette.Hairline, RoundedCornerShape(16.dp))
                                .clickable(enabled = !connecting) { onConnectDevice(dev.deviceName) }
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (dev.isNikon) Icons.Default.CameraAlt else Icons.Default.Usb,
                                null,
                                tint = if (dev.isNikon) Palette.Accent else Palette.TextTertiary,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(dev.displayName, color = Palette.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    if (dev.hasPermission) "已授权 · 点按连接" else "需要 USB 授权",
                                    color = Palette.TextSecondary,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
                Checklist()
            }
        }
        if (landscape) {
            Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                body(Modifier.weight(1f))
                side(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 12.dp))
            }
        } else {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(28.dp),
            ) {
                body(Modifier.fillMaxWidth().padding(top = 12.dp))
                side(Modifier.fillMaxWidth())
            }
        }
    }
}

/** USB glyph with rings radiating outwards while waiting; rings speed up while connecting. */
@Composable
private fun SearchBeacon(active: Boolean, connecting: Boolean) {
    val transition = rememberInfiniteTransition(label = "beacon")
    val phase by transition.animateFloat(
        0f,
        1f,
        infiniteRepeatable(tween(if (connecting) 1200 else 2400, easing = LinearEasing)),
        label = "phase",
    )
    Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
        if (active) {
            Canvas(Modifier.fillMaxSize()) {
                val maxR = size.minDimension / 2f
                repeat(3) { i ->
                    val p = (phase + i / 3f) % 1f
                    drawCircle(
                        color = Palette.Accent.copy(alpha = 0.32f * (1f - p)),
                        radius = maxR * (0.36f + 0.64f * p),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()),
                    )
                }
            }
        }
        Box(
            Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(Palette.SurfaceRaised)
                .border(1.dp, Palette.Accent.copy(alpha = 0.6f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.Usb, null, tint = Palette.Accent, modifier = Modifier.size(28.dp))
        }
    }
}

@Composable
private fun Checklist() {
    val steps = listOf(
        "用支持数据传输的 USB-C 线连接相机与手机",
        "相机菜单 › USB 供电：关闭",
        "相机菜单 › USB 连接方式：MTP/PTP",
        "首次连接时在系统弹窗中勾选「默认使用」，以后插线自动连上",
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Palette.Surface)
            .border(1.dp, Palette.Hairline, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("连接前检查", color = Palette.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        steps.forEachIndexed { i, s ->
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    Modifier.size(20.dp).clip(CircleShape).background(Palette.SurfaceRaised),
                    contentAlignment = Alignment.Center,
                ) { Text("${i + 1}", fontSize = 11.sp, color = Palette.Accent, fontWeight = FontWeight.SemiBold) }
                Spacer(Modifier.width(10.dp))
                Text(s, color = Palette.TextSecondary, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }
    }
}

package com.nikonremote.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.nikonremote.app.wear.WearUiState

private val BULB_PRESETS: List<Pair<Int?, String>> = listOf(
    null to "手动",
    30 to "30s",
    60 to "1m",
    120 to "2m",
    300 to "5m",
    600 to "10m",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BulbAndMoviePage(
    state: WearUiState,
    onSelectBulbPreset: (Int?) -> Unit,
    onStartBulb: () -> Unit,
    onStopBulb: () -> Unit,
    onStartMovie: () -> Unit,
    onStopMovie: () -> Unit,
    onToggleHostMode: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    val connected = state.isCameraConnected
    val maxNative = state.capabilities?.maxNativeShutterSec ?: 30

    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Text(
                    text = "B 门与录像",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            }

            // Bulb Section
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(NikonWearColors.Surface)
                        .padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (state.cameraState.bulbActive) {
                        val targetLabel = state.cameraState.bulbTargetSeconds?.let { " / ${formatDuration(it)}" } ?: ""
                        Text(
                            text = if (state.cameraState.bulbUsesNativeShutter) "机身原生定时曝光" else "B 门长曝光中",
                            fontSize = 11.sp,
                            color = NikonWearColors.NikonGold,
                        )
                        Text(
                            text = "${formatDuration(state.bulbElapsedSec)}$targetLabel",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = NikonWearColors.TextPrimary,
                        )
                        Button(
                            onClick = onStopBulb,
                            enabled = !state.cameraState.bulbUsesNativeShutter,
                            colors = ButtonDefaults.buttonColors(containerColor = NikonWearColors.DangerRed),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (state.cameraState.bulbUsesNativeShutter) "等待快门自动结束" else "关闭快门")
                        }
                    } else {
                        Text(
                            text = "B 门 / 长曝光目标时长",
                            fontSize = 11.sp,
                            color = NikonWearColors.TextSecondary,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            BULB_PRESETS.forEach { (sec, label) ->
                                val selected = state.selectedBulbPresetSec == sec
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) NikonWearColors.NikonGold else NikonWearColors.SurfaceAlt)
                                        .clickable { onSelectBulbPreset(sec) }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (selected) Color(0xFF1A1400) else NikonWearColors.TextPrimary,
                                    )
                                }
                            }
                        }
                        val preset = state.selectedBulbPresetSec
                        if (preset != null && preset <= maxNative && maxNative > 30) {
                            Text(
                                text = "将优先使用机身原生 ${preset}s 快门",
                                fontSize = 10.sp,
                                color = NikonWearColors.ConnectedGreen,
                                textAlign = TextAlign.Center,
                            )
                        }
                        Button(
                            onClick = onStartBulb,
                            enabled = connected && !state.hasActiveLongTask,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("开启长曝光")
                        }
                    }
                }
            }

            // Movie Section
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(NikonWearColors.Surface)
                        .padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (state.cameraState.movieRecording) {
                        Text(
                            text = "● REC ${formatDuration(state.movieElapsedSec)}",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = NikonWearColors.DangerRed,
                        )
                        Button(
                            onClick = onStopMovie,
                            colors = ButtonDefaults.buttonColors(containerColor = NikonWearColors.DangerRed),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("停止录像")
                        }
                    } else {
                        Text(
                            text = "视频录制 (需机身拨至视频档)",
                            fontSize = 11.sp,
                            color = NikonWearColors.TextSecondary,
                            textAlign = TextAlign.Center,
                        )
                        FilledTonalButton(
                            onClick = onStartMovie,
                            enabled = connected && !state.hasActiveLongTask && (state.capabilities?.supportsMovie != false),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("开始录像")
                        }
                    }
                }
            }

            // Host Mode Toggle
            item {
                FilledTonalButton(
                    onClick = onToggleHostMode,
                    enabled = connected,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = if (state.cameraState.hostModeActive) "控制权: 主机模式 (点击释放)" else "控制权: 机身模式 (点击接管)",
                        fontSize = 11.sp,
                    )
                }
            }
        }
    }
}

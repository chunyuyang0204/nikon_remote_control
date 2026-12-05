package com.nikonremote.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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

private val INTERVAL_OPTIONS = listOf(2, 3, 5, 10, 15, 30, 60)
private val SHOT_OPTIONS = listOf(10, 30, 50, 100, 200, 0)
private val DELAY_OPTIONS = listOf(0, 3, 5, 10)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IntervalPage(
    state: WearUiState,
    onSelectIntervalSec: (Int) -> Unit,
    onSelectTotalShots: (Int) -> Unit,
    onSelectDelaySec: (Int) -> Unit,
    onToggleIntervalAf: () -> Unit,
    onStartInterval: () -> Unit,
    onStopInterval: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    val connected = state.isCameraConnected
    val camState = state.cameraState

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
                    text = "间隔摄影 (手机托管)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            }

            if (camState.intervalActive) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(NikonWearColors.Surface)
                            .padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val totalText = if (camState.intervalTotalShots > 0) "${camState.intervalTotalShots}" else "∞"
                        Text(
                            text = "已拍摄",
                            fontSize = 11.sp,
                            color = NikonWearColors.TextSecondary,
                        )
                        Text(
                            text = "${camState.intervalCompletedShots} / $totalText",
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            color = NikonWearColors.NikonGold,
                        )
                        Text(
                            text = "间隔 ${camState.intervalSeconds}s · 下张倒计时 ${state.intervalNextCountdownSec}s",
                            fontSize = 11.sp,
                            color = NikonWearColors.ConnectedGreen,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "手机后台持续运行，手表息屏不中断",
                            fontSize = 10.sp,
                            color = NikonWearColors.TextSecondary,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(2.dp))
                        Button(
                            onClick = onStopInterval,
                            colors = ButtonDefaults.buttonColors(containerColor = NikonWearColors.DangerRed),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("停止间隔摄影")
                        }
                    }
                }
            } else {
                item {
                    ChipSelectorCard(
                        title = "间隔时间",
                        options = INTERVAL_OPTIONS.map { it to "${it}s" },
                        selected = state.intervalConfigSec,
                        onSelect = onSelectIntervalSec,
                    )
                }

                item {
                    ChipSelectorCard(
                        title = "总张数",
                        options = SHOT_OPTIONS.map { it to if (it == 0) "无限" else "${it}张" },
                        selected = state.intervalConfigTotalShots,
                        onSelect = onSelectTotalShots,
                    )
                }

                item {
                    ChipSelectorCard(
                        title = "起拍延迟",
                        options = DELAY_OPTIONS.map { it to if (it == 0) "立即" else "${it}s" },
                        selected = state.intervalConfigDelaySec,
                        onSelect = onSelectDelaySec,
                    )
                }

                item {
                    FilledTonalButton(
                        onClick = onToggleIntervalAf,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = if (state.intervalConfigAf) "每张拍前 AF: 开启" else "每张拍前 AF: 关闭",
                            fontSize = 11.sp,
                        )
                    }
                }

                item {
                    Button(
                        onClick = onStartInterval,
                        enabled = connected && !state.hasActiveLongTask,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("开始间隔拍摄")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipSelectorCard(
    title: String,
    options: List<Pair<Int, String>>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(NikonWearColors.Surface)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(title, fontSize = 11.sp, color = NikonWearColors.TextSecondary)
            Text(
                text = options.firstOrNull { it.first == selected }?.second ?: selected.toString(),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = NikonWearColors.NikonGold,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            options.forEach { (value, label) ->
                val isSelected = value == selected
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSelected) NikonWearColors.NikonGold else NikonWearColors.SurfaceAlt)
                        .clickable { onSelect(value) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isSelected) Color(0xFF1A1400) else NikonWearColors.TextPrimary,
                    )
                }
            }
        }
    }
}

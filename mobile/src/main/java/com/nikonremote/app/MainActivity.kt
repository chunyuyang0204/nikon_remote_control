package com.nikonremote.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.nikonremote.app.astro.AstroStackScreen
import com.nikonremote.app.focus.FocusStackScreen
import com.nikonremote.app.focus.FocusStackUiState
import com.nikonremote.app.host.formatElapsedSeconds
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    private val viewModel: ProbeViewModel by viewModels()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        viewModel.handleIncomingUsbIntent(intent)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val state by viewModel.uiState.collectAsState()
                val focusState by viewModel.focusUiState.collectAsState()
                val astroState by viewModel.astroUiState.collectAsState()
                var selectedTab by rememberSaveable { mutableIntStateOf(TAB_CAMERA) }
                var showDisconnectConfirm by remember { mutableStateOf(false) }

                val task = runningTask(state, focusState)
                var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(task != null) {
                    while (task != null) {
                        nowMs = System.currentTimeMillis()
                        delay(1000L)
                    }
                }

                if (showDisconnectConfirm) {
                    DisconnectConfirmDialog(
                        state = state,
                        focusState = focusState,
                        onConfirm = {
                            showDisconnectConfirm = false
                            viewModel.disconnect(userInitiated = true)
                        },
                        onDismiss = { showDisconnectConfirm = false },
                    )
                }

                Scaffold(
                    topBar = {
                        if (task != null && task.tab != selectedTab) {
                            TaskCapsule(task = task, nowMs = nowMs, onClick = { selectedTab = task.tab })
                        }
                    },
                    bottomBar = {
                        NavigationBar(containerColor = Color(0xFF14171C)) {
                            NavigationBarItem(
                                selected = selectedTab == TAB_CAMERA,
                                onClick = { selectedTab = TAB_CAMERA },
                                icon = { Icon(Icons.Default.CameraAlt, contentDescription = "相机控制") },
                                label = { Text("相机控制") },
                            )
                            NavigationBarItem(
                                selected = selectedTab == TAB_FOCUS,
                                onClick = { selectedTab = TAB_FOCUS },
                                icon = { Icon(Icons.Default.Layers, contentDescription = "景深合成") },
                                label = { Text("景深合成") },
                            )
                            NavigationBarItem(
                                selected = selectedTab == TAB_ASTRO,
                                onClick = { selectedTab = TAB_ASTRO },
                                icon = { Icon(Icons.Default.AutoAwesome, contentDescription = "星空叠加") },
                                label = { Text("星空叠加") },
                            )
                        }
                    },
                    containerColor = Color(0xFF0D0F12),
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(
                                top = innerPadding.calculateTopPadding(),
                                bottom = innerPadding.calculateBottomPadding(),
                            )
                            .consumeWindowInsets(innerPadding),
                    ) {
                        if (selectedTab == TAB_CAMERA) {
                            ProbeScreen(
                                state = state,
                                onRefreshUsb = viewModel::refreshUsbDevices,
                                onConnectPreferred = viewModel::connectPreferredDevice,
                                onConnectDevice = viewModel::requestOrConnect,
                                onDisconnect = { showDisconnectConfirm = true },
                                onRefreshState = viewModel::refreshState,
                                onStepProperty = viewModel::stepProperty,
                                onTriggerAf = viewModel::triggerAf,
                                onCapture = viewModel::capturePhoto,
                                onToggleAutoThumb = viewModel::toggleAutoFetchThumb,
                                onStartBulb = { viewModel.startBulb(null) },
                                onStopBulb = viewModel::stopBulb,
                                onStopInterval = viewModel::stopInterval,
                                onSyncWatch = viewModel::syncToWatchNow,
                                onSetAppMode = viewModel::setAppMode,
                                onSetLiveView = viewModel::setLiveView,
                                onStartMovie = viewModel::startMovie,
                                onStopMovie = viewModel::stopMovie,
                                onSetHostMode = viewModel::setHostMode,
                                onPollEvents = viewModel::pollEventsOnce,
                                onExportReport = viewModel::exportDiagnosticReport,
                                onClearLogs = viewModel::clearLogs,
                            )
                        } else if (selectedTab == TAB_ASTRO) {
                            AstroStackScreen(
                                cameraState = state,
                                astroState = astroState,
                                onStartLiveInterval = { sec, total -> viewModel.startInterval(sec, total, astroLive = true) },
                                onStopInterval = viewModel::stopInterval,
                                onImportFromCamera = viewModel::importAstroFromCamera,
                                onImportFiles = viewModel::importAstroFiles,
                                onSetDemosaicMode = viewModel::setAstroDemosaicMode,
                                onSetFrameAccepted = viewModel::setAstroFrameAccepted,
                                onExport = viewModel::exportAstroStack,
                                onReset = viewModel::resetAstroStack,
                            )
                        } else {
                            FocusStackScreen(
                                cameraState = state,
                                focusState = focusState,
                                onConnectPreferred = viewModel::connectPreferredDevice,
                                onSelectViewport = viewModel::setFocusViewportMode,
                                onToggleLiveView = viewModel::toggleFocusLiveView,
                                onJogFocus = viewModel::jogFocus,
                                onResetSteps = viewModel::resetFocusSteps,
                                onMarkPointA = viewModel::markFocusPointA,
                                onMarkPointB = viewModel::markFocusPointB,
                                onSelectRangeMode = viewModel::setFocusRangeMode,
                                onSelectStepDirection = viewModel::setFocusStepDirection,
                                onSetStepSize = viewModel::setFocusStepSize,
                                onSetFrameCount = viewModel::setFocusFrameCount,
                                onSetSettleDelayMs = viewModel::setFocusSettleDelayMs,
                                onSetAlignEnabled = viewModel::setFocusAlignEnabled,
                                onSetBacklashCompensation = viewModel::setFocusBacklashCompensation,
                                onSetDownloadRawDuringSweep = viewModel::setFocusDownloadRawDuringSweep,
                                onStartStacking = viewModel::startFocusStacking,
                                onStopStacking = viewModel::stopFocusStacking,
                                onSavePreviewJpeg = viewModel::saveFocusPreviewJpeg,
                                onRunFullResRefine = viewModel::runFocusFullResRefine,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshUsbDevices()
        viewModel.refreshConnectedWatches()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.handleIncomingUsbIntent(intent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

private const val TAB_CAMERA = 0
private const val TAB_FOCUS = 1
private const val TAB_ASTRO = 2

/** The one long-running camera task, if any (they are mutually exclusive), and the tab that owns it. */
private data class RunningTask(
    val tab: Int,
    val color: Color,
    val label: (nowMs: Long) -> String,
)

private fun runningTask(state: ProbeUiState, focus: FocusStackUiState): RunningTask? {
    val red = Color(0xFFFF4D4F)
    val amber = Color(0xFFFFB547)
    return when {
        state.bulbActive -> RunningTask(TAB_CAMERA, red) {
            val target = state.bulbTargetSeconds?.let { " / ${formatElapsedSeconds(it)}" } ?: ""
            "B 门 ${formatElapsedSeconds(state.bulbElapsedSec)}$target"
        }
        state.intervalActive -> RunningTask(if (state.intervalAstroLive) TAB_ASTRO else TAB_CAMERA, amber) {
            val total = if (state.intervalTotalShots > 0) "${state.intervalTotalShots}" else "∞"
            val name = if (state.intervalAstroLive) "边拍边叠" else "间隔"
            if (state.intervalReconnecting) {
                "$name · 重连中"
            } else {
                "$name ${state.intervalCompletedShots}/$total"
            }
        }
        state.movieRecording -> RunningTask(TAB_CAMERA, red) { now ->
            val start = state.movieStartEpochMs ?: now
            "录像 ${formatElapsedSeconds(((now - start) / 1000L).toInt())}"
        }
        focus.isRunning -> RunningTask(TAB_FOCUS, amber) {
            "景深合成 ${focus.capturedCount}/${focus.targetTotalFrames}"
        }
        focus.isRefiningFullRes -> RunningTask(TAB_FOCUS, amber) {
            "精合成 ${focus.refineProgressCurrent}/${focus.refineProgressTotal}"
        }
        else -> null
    }
}

@Composable
private fun TaskCapsule(task: RunningTask, nowMs: Long, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF0D0F12))
            .statusBarsPadding()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        Row(
            modifier = Modifier
                .background(task.color.copy(alpha = 0.16f), RoundedCornerShape(16.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).background(task.color, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(
                text = task.label(nowMs),
                color = task.color,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
            )
            Spacer(Modifier.width(8.dp))
            Text("点按返回", color = Color(0xFF8A93A0), fontSize = 12.sp)
        }
    }
}

@Composable
private fun DisconnectConfirmDialog(
    state: ProbeUiState,
    focusState: FocusStackUiState,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val consequence = when {
        state.bulbActive && !state.bulbUsesNativeShutter ->
            "B 门正在曝光（${formatElapsedSeconds(state.bulbElapsedSec)}）。断开后手机无法再关门，快门会一直开着，需要在相机上手动结束。"
        state.bulbActive ->
            "原生定时曝光进行中，相机会按时自行结束，但这张照片不会回传缩略图。"
        state.intervalActive ->
            "间隔摄影会停止（已拍 ${state.intervalCompletedShots} 张，已拍的照片保留在存储卡上）。"
        state.movieRecording ->
            "相机仍在录像，断开后手机无法停止录像，需要在相机上手动结束。"
        focusState.isRunning ->
            "景深合成会中止，已拍 ${focusState.capturedCount} 张会保留。"
        else -> null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (consequence != null) "任务进行中，确定断开？" else "断开相机？") },
        text = { Text(consequence ?: "断开后需要重新授权连接才能继续遥控。") },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("断开", color = if (consequence != null) Color(0xFFFF6B6D) else Color.Unspecified)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

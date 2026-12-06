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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.filled.Tune
import com.nikonremote.app.camera.CameraActions
import com.nikonremote.app.camera.CameraScreen
import com.nikonremote.app.camera.ConnectScreen
import com.nikonremote.app.device.DeviceActions
import com.nikonremote.app.device.DeviceScreen
import com.nikonremote.app.ui.Palette
import com.nikonremote.shared.model.CameraConnectionState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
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
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.nikonremote.app.ui.NikonRemoteTheme
import com.nikonremote.app.ui.isLandscapeLayout
import androidx.compose.ui.graphics.vector.ImageVector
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
        // Rotation recreates the activity; only act on the launch intent once.
        if (savedInstanceState == null) {
            requestNotificationPermissionIfNeeded()
            viewModel.handleIncomingUsbIntent(intent)
        }

        setContent {
            NikonRemoteTheme {
                val state by viewModel.uiState.collectAsState()
                val focusState by viewModel.focusUiState.collectAsState()
                val astroState by viewModel.astroUiState.collectAsState()
                var selectedTab by rememberSaveable { mutableIntStateOf(TAB_CAMERA) }
                var showDisconnectConfirm by remember { mutableStateOf(false) }
                val landscape = isLandscapeLayout()
                val cameraActions = remember {
                    CameraActions(
                        onSetProperty = viewModel::setProperty,
                        onTriggerAf = viewModel::triggerAf,
                        onCapture = viewModel::capturePhoto,
                        onStartBulb = viewModel::startBulb,
                        onStopBulb = viewModel::stopBulb,
                        onStartInterval = { sec, total -> viewModel.startInterval(sec, total, astroLive = false) },
                        onStopInterval = viewModel::stopInterval,
                        onStartMovie = viewModel::startMovie,
                        onStopMovie = viewModel::stopMovie,
                        onToggleAutoThumb = viewModel::toggleAutoFetchThumb,
                    )
                }
                val deviceActions = remember {
                    DeviceActions(
                        onRefreshState = viewModel::refreshState,
                        onDisconnect = { showDisconnectConfirm = true },
                        onToggleAutoThumb = viewModel::toggleAutoFetchThumb,
                        onSetHostMode = viewModel::setHostMode,
                        onSyncWatch = viewModel::syncToWatchNow,
                        onSetAppMode = viewModel::setAppMode,
                        onSetLiveView = viewModel::setLiveView,
                        onPollEvents = viewModel::pollEventsOnce,
                        onExportReport = viewModel::exportDiagnosticReport,
                        onClearLogs = viewModel::clearLogs,
                    )
                }

                val task = runningTask(state, focusState)
                // Keeps the capsule's content alive while it animates out.
                var lastTask by remember { mutableStateOf(task) }
                if (task != null) lastTask = task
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
                        AnimatedVisibility(
                            visible = !landscape && task != null && task.tab != selectedTab,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut(),
                        ) {
                            lastTask?.let { TaskCapsule(task = it, nowMs = nowMs, onClick = { selectedTab = it.tab }) }
                        }
                    },
                    bottomBar = {
                        if (!landscape) {
                            NavigationBar(containerColor = Palette.Surface, tonalElevation = 0.dp) {
                                APP_TABS.forEach { tab ->
                                    NavigationBarItem(
                                        selected = selectedTab == tab.id,
                                        onClick = { selectedTab = tab.id },
                                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                                        label = { Text(tab.label) },
                                    )
                                }
                            }
                        }
                    },
                    containerColor = Palette.Background,
                    // Landscape puts the camera cutout on a side edge; keep content clear of it.
                    contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .consumeWindowInsets(innerPadding),
                    ) {
                        if (landscape) {
                            AppNavigationRail(
                                selectedTab = selectedTab,
                                onSelect = { selectedTab = it },
                                task = task?.takeIf { it.tab != selectedTab },
                                nowMs = nowMs,
                            )
                        }
                        AnimatedContent(
                            targetState = selectedTab,
                            transitionSpec = {
                                // Fade-through with a slight lift, the direction following the tab order.
                                val forward = targetState > initialState
                                (fadeIn(tween(240, delayMillis = 60)) + slideInHorizontally(tween(300)) { if (forward) it / 12 else -it / 12 })
                                    .togetherWith(fadeOut(tween(120)))
                            },
                            label = "tabs",
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        ) { tab ->
                            when (tab) {
                                TAB_CAMERA -> if (state.connectionState == CameraConnectionState.CONNECTED) {
                                    CameraScreen(state = state, actions = cameraActions)
                                } else {
                                    ConnectScreen(
                                        state = state,
                                        onConnectPreferred = viewModel::connectPreferredDevice,
                                        onConnectDevice = viewModel::requestOrConnect,
                                        onRefreshUsb = viewModel::refreshUsbDevices,
                                    )
                                }
                                TAB_ASTRO -> AstroStackScreen(
                                    cameraState = state,
                                    astroState = astroState,
                                    onStartLiveInterval = { sec, total -> viewModel.startInterval(sec, total, astroLive = true) },
                                    onStopInterval = viewModel::stopInterval,
                                    onImportFromCamera = viewModel::importAstroFromCamera,
                                    onImportFiles = viewModel::importAstroFiles,
                                    onSetStackMode = viewModel::setAstroStackMode,
                                    onSetAlignmentMode = viewModel::setAstroAlignmentMode,
                                    onSetBlendMode = viewModel::setAstroBlendMode,
                                    onSetDemosaicMode = viewModel::setAstroDemosaicMode,
                                    onSetFrameAccepted = viewModel::setAstroFrameAccepted,
                                    onExport = viewModel::exportAstroStack,
                                    onReset = viewModel::resetAstroStack,
                                )
                                TAB_DEVICE -> DeviceScreen(state = state, actions = deviceActions)
                                else -> FocusStackScreen(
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
private const val TAB_DEVICE = 3

private data class AppTab(val id: Int, val label: String, val icon: ImageVector)

private val APP_TABS = listOf(
    AppTab(TAB_CAMERA, "拍摄", Icons.Default.CameraAlt),
    AppTab(TAB_FOCUS, "景深合成", Icons.Default.Layers),
    AppTab(TAB_ASTRO, "星空叠加", Icons.Default.AutoAwesome),
    AppTab(TAB_DEVICE, "设备", Icons.Default.Tune),
)

/** The one long-running camera task, if any (they are mutually exclusive), and the tab that owns it. */
private data class RunningTask(
    val tab: Int,
    val color: Color,
    val name: String,
    val progress: (nowMs: Long) -> String,
) {
    fun label(nowMs: Long): String = "$name ${progress(nowMs)}"
}

private fun runningTask(state: ProbeUiState, focus: FocusStackUiState): RunningTask? {
    val red = Palette.Danger
    val amber = Palette.Accent
    return when {
        state.bulbActive -> RunningTask(TAB_CAMERA, red, "B 门") {
            val target = state.bulbTargetSeconds?.let { " / ${formatElapsedSeconds(it)}" } ?: ""
            "${formatElapsedSeconds(state.bulbElapsedSec)}$target"
        }
        state.intervalActive -> RunningTask(
            tab = if (state.intervalAstroLive) TAB_ASTRO else TAB_CAMERA,
            color = amber,
            name = if (state.intervalAstroLive) "边拍边叠" else "间隔",
        ) {
            val total = if (state.intervalTotalShots > 0) "${state.intervalTotalShots}" else "∞"
            if (state.intervalReconnecting) "重连中" else "${state.intervalCompletedShots}/$total"
        }
        state.movieRecording -> RunningTask(TAB_CAMERA, red, "录像") { now ->
            val start = state.movieStartEpochMs ?: now
            formatElapsedSeconds(((now - start) / 1000L).toInt())
        }
        focus.isRunning -> RunningTask(TAB_FOCUS, amber, "景深合成") {
            "${focus.capturedCount}/${focus.targetTotalFrames}"
        }
        focus.isRefiningFullRes -> RunningTask(TAB_FOCUS, amber, "精合成") {
            "${focus.refineProgressCurrent}/${focus.refineProgressTotal}"
        }
        else -> null
    }
}

@Composable
private fun TaskCapsule(task: RunningTask, nowMs: Long, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Palette.Background)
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
            Text("点按返回", color = Palette.TextSecondary, fontSize = 12.sp)
        }
    }
}

@Composable
private fun AppNavigationRail(
    selectedTab: Int,
    onSelect: (Int) -> Unit,
    task: RunningTask?,
    nowMs: Long,
) {
    NavigationRail(
        containerColor = Palette.Surface,
        modifier = Modifier.fillMaxHeight(),
        header = {
            if (task != null) {
                // Same role as the portrait capsule, stacked to fit the 80dp rail.
                Column(
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .width(68.dp)
                        .background(task.color.copy(alpha = 0.16f), RoundedCornerShape(12.dp))
                        .clickable { onSelect(task.tab) }
                        .padding(vertical = 8.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(6.dp).background(task.color, CircleShape))
                        Spacer(Modifier.width(4.dp))
                        Text(task.name, color = task.color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                    Text(
                        text = task.progress(nowMs),
                        color = task.color,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                    )
                }
            }
        },
    ) {
        Spacer(Modifier.weight(1f))
        APP_TABS.forEach { tab ->
            NavigationRailItem(
                selected = selectedTab == tab.id,
                onClick = { onSelect(tab.id) },
                icon = { Icon(tab.icon, contentDescription = tab.label) },
                label = { Text(tab.label) },
            )
        }
        Spacer(Modifier.weight(1f))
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
                Text("断开", color = Palette.Danger)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

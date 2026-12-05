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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import com.nikonremote.app.focus.FocusStackScreen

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
                var selectedTab by rememberSaveable { mutableIntStateOf(0) }

                Scaffold(
                    bottomBar = {
                        NavigationBar(containerColor = Color(0xFF14171C)) {
                            NavigationBarItem(
                                selected = selectedTab == 0,
                                onClick = { selectedTab = 0 },
                                icon = { Icon(Icons.Default.CameraAlt, contentDescription = "相机控制") },
                                label = { Text("相机控制") },
                            )
                            NavigationBarItem(
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 },
                                icon = { Icon(Icons.Default.Layers, contentDescription = "景深合成") },
                                label = { Text("景深合成") },
                            )
                        }
                    },
                    containerColor = Color(0xFF0D0F12),
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = innerPadding.calculateBottomPadding()),
                    ) {
                        if (selectedTab == 0) {
                            ProbeScreen(
                                state = state,
                                onRefreshUsb = viewModel::refreshUsbDevices,
                                onConnectPreferred = viewModel::connectPreferredDevice,
                                onConnectDevice = viewModel::requestOrConnect,
                                onDisconnect = { viewModel.disconnect(userInitiated = true) },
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

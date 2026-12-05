package com.nikonremote.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

class MainActivity : ComponentActivity() {

    private val viewModel: ProbeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.handleIncomingUsbIntent(intent)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val state by viewModel.uiState.collectAsState()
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
                    onStartBulb = viewModel::startBulb,
                    onStopBulb = viewModel::stopBulb,
                    onSetAppMode = viewModel::setAppMode,
                    onSetLiveView = viewModel::setLiveView,
                    onStartMovie = viewModel::startMovie,
                    onStopMovie = viewModel::stopMovie,
                    onSetHostMode = viewModel::setHostMode,
                    onPollEvents = viewModel::pollEventsOnce,
                    onExportReport = viewModel::exportDiagnosticReport,
                    onClearLogs = viewModel::clearLogs,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.handleIncomingUsbIntent(intent)
    }
}

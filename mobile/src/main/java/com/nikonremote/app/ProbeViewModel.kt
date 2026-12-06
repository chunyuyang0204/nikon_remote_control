package com.nikonremote.app

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import com.nikonremote.app.astro.AstroUiState
import com.nikonremote.app.focus.FocusRangeMode
import com.nikonremote.app.focus.FocusStackUiState
import com.nikonremote.app.focus.FocusViewportMode
import com.nikonremote.app.host.CameraHostManager
import com.nikonremote.app.wear.ConnectedWatchNode
import com.nikonremote.astro.AlignmentMode
import com.nikonremote.astro.BlendMode
import com.nikonremote.astro.DemosaicMode
import com.nikonremote.astro.StackMode
import com.nikonremote.ptp.FocusDriveDirection
import com.nikonremote.ptp.NikonQuirkProfile
import com.nikonremote.shared.model.CameraConnectionState
import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.ExposureMode
import com.nikonremote.shared.model.PropertyState
import kotlinx.coroutines.flow.StateFlow

data class UsbDeviceSummary(
    val deviceName: String,
    val displayName: String,
    val vendorId: Int,
    val productId: Int,
    val hasPermission: Boolean,
    val isNikon: Boolean,
)

data class ProbeUiState(
    val connectionState: CameraConnectionState = CameraConnectionState.DISCONNECTED,
    val usbDevices: List<UsbDeviceSummary> = emptyList(),
    val model: String = "",
    val serialNumber: String = "",
    val profile: NikonQuirkProfile = NikonQuirkProfile.GenericZ,
    val batteryPercent: Int? = null,
    val exposureMode: ExposureMode = ExposureMode.UNKNOWN,
    val properties: Map<CameraPropertyId, PropertyState> = emptyMap(),
    /** Properties changed optimistically in the UI and not yet confirmed by the camera. */
    val pendingProperties: Set<CameraPropertyId> = emptySet(),
    val applicationMode: Int? = null,
    val liveViewSelector: Int? = null,
    val hostModeActive: Boolean = false,
    val autoFetchThumb: Boolean = true,
    val lastThumbBitmap: Bitmap? = null,
    val lastThumbMeta: String = "",
    val bulbActive: Boolean = false,
    val bulbElapsedSec: Int = 0,
    val bulbStartEpochMs: Long? = null,
    val bulbTargetSeconds: Int? = null,
    val bulbUsesNativeShutter: Boolean = false,
    val movieRecording: Boolean = false,
    val movieStartEpochMs: Long? = null,
    val intervalActive: Boolean = false,
    val intervalCompletedShots: Int = 0,
    val intervalTotalShots: Int = 0,
    val intervalSeconds: Int = 0,
    val intervalNextShotEpochMs: Long? = null,
    val intervalReconnecting: Boolean = false,
    val intervalReconnectDeadlineMs: Long? = null,
    val intervalAstroLive: Boolean = false,
    val connectedWatches: List<ConnectedWatchNode> = emptyList(),
    val lastWatchSyncMs: Long? = null,
    val busyAction: Boolean = false,
    val lastReportPath: String? = null,
    val statusBanner: String = "请用 USB-C 数据线连接尼康 Z5 / Zf / Z8（确认机身已关闭 USB 供电且设为 MTP/PTP）。",
    val logs: List<String> = emptyList(),
)

class ProbeViewModel(application: Application) : AndroidViewModel(application) {

    private val hostManager = CameraHostManager.getInstance(application)
    val uiState: StateFlow<ProbeUiState> = hostManager.uiState
    val focusUiState: StateFlow<FocusStackUiState> = hostManager.focusController.uiState
    val astroUiState: StateFlow<AstroUiState> = hostManager.astroController.uiState

    fun refreshUsbDevices() = hostManager.refreshUsbDevices()

    fun refreshConnectedWatches() = hostManager.refreshConnectedWatches()

    fun syncToWatchNow() = hostManager.syncToWatchNow()

    fun handleIncomingUsbIntent(intent: Intent?) = hostManager.handleIncomingUsbIntent(intent)

    fun connectPreferredDevice() = hostManager.connectPreferredDevice()

    fun requestOrConnect(deviceName: String) = hostManager.requestOrConnect(deviceName)

    fun disconnect(userInitiated: Boolean = true) = hostManager.disconnect(userInitiated)

    fun refreshState() = hostManager.refreshState()

    fun stepProperty(propertyId: CameraPropertyId, delta: Int) = hostManager.stepProperty(propertyId, delta)

    fun setProperty(propertyId: CameraPropertyId, rawValue: Long) = hostManager.setPropertyDebounced(propertyId, rawValue)

    fun triggerAf() = hostManager.triggerAf()

    fun capturePhoto(withAf: Boolean) = hostManager.capturePhoto(withAf)

    fun toggleAutoFetchThumb(enabled: Boolean) = hostManager.toggleAutoFetchThumb(enabled)

    fun startBulb(targetSeconds: Int? = null) = hostManager.startBulb(targetSeconds)

    fun stopBulb() = hostManager.stopBulb()

    fun stopInterval() = hostManager.stopInterval()

    fun startInterval(intervalSeconds: Int, totalShots: Int, astroLive: Boolean) =
        hostManager.startInterval(intervalSeconds = intervalSeconds, totalShots = totalShots, astroLive = astroLive)

    fun setAppMode(mode: Int) = hostManager.setAppMode(mode)

    fun setLiveView(enable: Boolean) = hostManager.setLiveView(enable)

    fun startMovie() = hostManager.startMovie()

    fun stopMovie() = hostManager.stopMovie()

    fun setHostMode(enabled: Boolean) = hostManager.setHostMode(enabled)

    fun pollEventsOnce() = hostManager.pollEventsOnce()

    fun exportDiagnosticReport() = hostManager.exportDiagnosticReport()

    fun clearLogs() = hostManager.clearLogs()

    // Focus Stacking controls
    fun setFocusViewportMode(mode: FocusViewportMode) = hostManager.focusController.setViewportMode(mode)
    fun toggleFocusLiveView() = hostManager.focusController.toggleLiveViewStream()
    fun jogFocus(direction: FocusDriveDirection, steps: Int) = hostManager.focusController.jogFocus(direction, steps)
    fun resetFocusSteps() = hostManager.focusController.resetRelativeSteps()
    fun markFocusPointA() = hostManager.focusController.markPointA()
    fun markFocusPointB() = hostManager.focusController.markPointB()
    fun setFocusRangeMode(mode: FocusRangeMode) = hostManager.focusController.setRangeMode(mode)
    fun setFocusStepDirection(direction: FocusDriveDirection) = hostManager.focusController.setStepDirection(direction)
    fun setFocusStepSize(steps: Int) = hostManager.focusController.setStepSize(steps)
    fun setFocusFrameCount(count: Int) = hostManager.focusController.setFrameCount(count)
    fun setFocusSettleDelayMs(delayMs: Long) = hostManager.focusController.setSettleDelayMs(delayMs)
    fun setFocusAlignEnabled(enabled: Boolean) = hostManager.focusController.setAlignEnabled(enabled)
    fun setFocusBacklashCompensation(enabled: Boolean) = hostManager.focusController.setBacklashCompensation(enabled)
    fun setFocusDownloadRawDuringSweep(enabled: Boolean) = hostManager.focusController.setDownloadRawDuringSweep(enabled)
    fun startFocusStacking() = hostManager.focusController.startFocusStacking()
    fun stopFocusStacking() = hostManager.focusController.stopFocusStacking()
    fun saveFocusPreviewJpeg() = hostManager.focusController.savePreviewJpeg()
    fun runFocusFullResRefine() = hostManager.focusController.runFullResolutionRefine()

    // Astro stacking controls
    fun setAstroStackMode(mode: StackMode) = hostManager.astroController.setStackMode(mode)
    fun setAstroAlignmentMode(mode: AlignmentMode) = hostManager.astroController.setAlignmentMode(mode)
    fun setAstroBlendMode(mode: BlendMode) = hostManager.astroController.setBlendMode(mode)
    fun setAstroDemosaicMode(mode: DemosaicMode) = hostManager.astroController.setDemosaicMode(mode)
    fun importAstroFromCamera(count: Int) = hostManager.astroController.importRecentFromCamera(count)
    fun importAstroFiles(uris: List<Uri>) = hostManager.astroController.importFiles(uris)
    fun setAstroFrameAccepted(frameIndex: Int, accepted: Boolean) = hostManager.astroController.setFrameAccepted(frameIndex, accepted)
    fun exportAstroStack() = hostManager.astroController.export()
    fun resetAstroStack() = hostManager.astroController.resetSession()
}

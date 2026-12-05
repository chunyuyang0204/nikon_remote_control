package com.nikonremote.app.wear

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nikonremote.shared.model.CameraCapabilities
import com.nikonremote.shared.model.CameraConnectionState
import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.CameraStateSnapshot
import com.nikonremote.shared.model.PropertyState
import com.nikonremote.shared.model.RemoteCommand
import com.nikonremote.shared.model.ThumbMetadata
import com.nikonremote.shared.model.mergeWithCapabilities
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

enum class HapticEvent {
    STEP_TICK,
    SHUTTER_CONFIRM,
    ERROR_REVERT,
}

data class WearBanner(
    val text: String,
    val isError: Boolean,
)

data class WearUiState(
    val phoneReachable: Boolean = false,
    val phoneNodeName: String? = null,
    val capabilities: CameraCapabilities? = null,
    val cameraState: CameraStateSnapshot = CameraStateSnapshot(),
    val effectiveProperties: Map<CameraPropertyId, PropertyState> = emptyMap(),
    val optimisticProperties: Set<CameraPropertyId> = emptySet(),
    val activeDialProperty: CameraPropertyId? = null,
    val afWithShutter: Boolean = true,
    val selectedBulbPresetSec: Int? = null,
    val bulbElapsedSec: Int = 0,
    val movieElapsedSec: Int = 0,
    val intervalNextCountdownSec: Int = 0,
    val intervalConfigSec: Int = 5,
    val intervalConfigTotalShots: Int = 30,
    val intervalConfigDelaySec: Int = 0,
    val intervalConfigAf: Boolean = false,
    val thumbBitmap: Bitmap? = null,
    val thumbMeta: ThumbMetadata? = null,
    val busyShutter: Boolean = false,
    val busyAf: Boolean = false,
    val banner: WearBanner? = null,
) {
    val isCameraConnected: Boolean
        get() = phoneReachable && cameraState.connectionState == CameraConnectionState.CONNECTED

    val hasActiveLongTask: Boolean
        get() = cameraState.bulbActive || cameraState.movieRecording || cameraState.intervalActive
}

class WearRemoteViewModel(application: Application) : AndroidViewModel(application) {

    private val syncClient = WearSyncClient(application)
    private val seqGen = AtomicLong(System.currentTimeMillis())

    private val _haptics = MutableSharedFlow<HapticEvent>(extraBufferCapacity = 16)
    val haptics: SharedFlow<HapticEvent> = _haptics.asSharedFlow()

    private val _localState = MutableStateFlow(LocalUiPrefs())
    private val _uiState = MutableStateFlow(WearUiState())
    val uiState: StateFlow<WearUiState> = _uiState.asStateFlow()

    private var bannerJob: Job? = null
    private var lastPhoneReachable = false

    private val rotaryController = RotaryPropertyController(
        scope = viewModelScope,
        nextSeq = { seqGen.incrementAndGet() },
        onSendSetProperty = { seq, propertyId, rawValue ->
            val sent = syncClient.sendCommand(RemoteCommand.SetProperty(seq, propertyId, rawValue))
            if (!sent) {
                showBanner("手机未连接，无法设置参数", isError = true)
            }
        },
        onStepHaptic = { _haptics.tryEmit(HapticEvent.STEP_TICK) },
        onRevertHaptic = { _haptics.tryEmit(HapticEvent.ERROR_REVERT) },
        onReadOnlyRejected = { hint ->
            _haptics.tryEmit(HapticEvent.ERROR_REVERT)
            showBanner(hint, isError = true)
        },
    )

    private data class LocalUiPrefs(
        val activeDialProperty: CameraPropertyId? = null,
        val afWithShutter: Boolean = true,
        val selectedBulbPresetSec: Int? = null,
        val intervalConfigSec: Int = 5,
        val intervalConfigTotalShots: Int = 30,
        val intervalConfigDelaySec: Int = 0,
        val intervalConfigAf: Boolean = false,
        val busyShutter: Boolean = false,
        val busyAf: Boolean = false,
        val banner: WearBanner? = null,
        val tickNowMs: Long = System.currentTimeMillis(),
    )

    init {
        viewModelScope.launch {
            syncClient.acks.collect { ack ->
                rotaryController.onAck(ack)
                _localState.update { it.copy(busyShutter = false, busyAf = false) }
                if (!ack.success && ack.message.isNotBlank()) {
                    _haptics.tryEmit(HapticEvent.ERROR_REVERT)
                    showBanner(ack.message, isError = true)
                } else if (ack.success && ack.message.isNotBlank() && ack.message != "已同步") {
                    showBanner(ack.message, isError = false)
                }
            }
        }

        viewModelScope.launch {
            combine(
                syncClient.snapshot,
                rotaryController.overrides,
                _localState,
            ) { syncSnap, overrides, local ->
                val mergedState = syncSnap.cameraState.mergeWithCapabilities(syncSnap.capabilities)
                rotaryController.onAuthoritativeState(mergedState)

                val effectiveProps = LinkedHashMap<CameraPropertyId, PropertyState>()
                for (id in CameraPropertyId.entries) {
                    val base = mergedState.propertyValues[id]
                    val ov = overrides[id]
                    if (base != null && ov != null) {
                        effectiveProps[id] = base.copy(
                            currentRawValue = ov.targetRawValue,
                            currentLabel = ov.targetLabel,
                        )
                    } else if (base != null) {
                        effectiveProps[id] = base
                    }
                }

                val now = local.tickNowMs
                val bulbElapsed = if (mergedState.bulbActive && mergedState.bulbStartEpochMs != null) {
                    ((now - mergedState.bulbStartEpochMs!!) / 1000L).toInt().coerceAtLeast(0)
                } else {
                    0
                }
                val movieElapsed = if (mergedState.movieRecording && mergedState.movieStartEpochMs != null) {
                    ((now - mergedState.movieStartEpochMs!!) / 1000L).toInt().coerceAtLeast(0)
                } else {
                    0
                }
                val intervalCountdown = if (mergedState.intervalActive && mergedState.intervalNextShotEpochMs != null) {
                    (((mergedState.intervalNextShotEpochMs!! - now) + 500L) / 1000L).toInt().coerceAtLeast(0)
                } else {
                    0
                }

                WearUiState(
                    phoneReachable = syncSnap.phoneReachable,
                    phoneNodeName = syncSnap.phoneNodeName,
                    capabilities = syncSnap.capabilities,
                    cameraState = mergedState,
                    effectiveProperties = effectiveProps,
                    optimisticProperties = overrides.keys,
                    activeDialProperty = local.activeDialProperty,
                    afWithShutter = local.afWithShutter,
                    selectedBulbPresetSec = local.selectedBulbPresetSec,
                    bulbElapsedSec = bulbElapsed,
                    movieElapsedSec = movieElapsed,
                    intervalNextCountdownSec = intervalCountdown,
                    intervalConfigSec = local.intervalConfigSec,
                    intervalConfigTotalShots = local.intervalConfigTotalShots,
                    intervalConfigDelaySec = local.intervalConfigDelaySec,
                    intervalConfigAf = local.intervalConfigAf,
                    thumbBitmap = syncSnap.thumbBitmap,
                    thumbMeta = syncSnap.thumbMeta,
                    busyShutter = local.busyShutter,
                    busyAf = local.busyAf,
                    banner = local.banner,
                )
            }.collect { ui ->
                _uiState.value = ui
                if (ui.phoneReachable && !lastPhoneReachable) {
                    requestSync()
                }
                lastPhoneReachable = ui.phoneReachable
            }
        }

        // Local 1s clock ticker for authoritative Bulb / Movie / Interval countdowns without spamming DataLayer
        viewModelScope.launch {
            while (isActive) {
                delay(1000L)
                val s = _uiState.value
                if (s.hasActiveLongTask) {
                    _localState.update { it.copy(tickNowMs = System.currentTimeMillis()) }
                }
            }
        }
    }

    fun startSync() {
        syncClient.start()
        requestSync()
    }

    fun stopSync() {
        syncClient.stop()
    }

    fun requestSync() {
        viewModelScope.launch {
            syncClient.refreshPhoneReachability()
            syncClient.sendCommand(RemoteCommand.RequestSync(seqGen.incrementAndGet()))
        }
    }

    fun openDial(propertyId: CameraPropertyId) {
        _localState.update { it.copy(activeDialProperty = propertyId) }
    }

    fun closeDial() {
        _localState.update { it.copy(activeDialProperty = null) }
    }

    fun onDialRotaryPixels(deltaPx: Float) {
        val propId = _localState.value.activeDialProperty ?: return
        val prop = _uiState.value.cameraState.propertyValues[propId] ?: return
        rotaryController.onRotaryPixels(prop, deltaPx)
    }

    fun stepActiveProperty(steps: Int) {
        val propId = _localState.value.activeDialProperty ?: return
        val prop = _uiState.value.cameraState.propertyValues[propId] ?: return
        rotaryController.step(prop, steps)
    }

    fun toggleAfWithShutter() {
        _localState.update { it.copy(afWithShutter = !it.afWithShutter) }
    }

    fun triggerShutter() {
        val withAf = _localState.value.afWithShutter
        _haptics.tryEmit(HapticEvent.SHUTTER_CONFIRM)
        _localState.update { it.copy(busyShutter = true) }
        sendSimpleCommand(RemoteCommand.Shutter(seqGen.incrementAndGet(), withAf = withAf)) {
            _localState.update { it.copy(busyShutter = false) }
        }
    }

    fun triggerAutoFocus() {
        _haptics.tryEmit(HapticEvent.STEP_TICK)
        _localState.update { it.copy(busyAf = true) }
        sendSimpleCommand(RemoteCommand.AutoFocus(seqGen.incrementAndGet())) {
            _localState.update { it.copy(busyAf = false) }
        }
    }

    fun selectBulbPreset(seconds: Int?) {
        _localState.update { it.copy(selectedBulbPresetSec = seconds) }
    }

    fun startBulb() {
        _haptics.tryEmit(HapticEvent.SHUTTER_CONFIRM)
        val target = _localState.value.selectedBulbPresetSec
        sendSimpleCommand(RemoteCommand.StartBulb(seqGen.incrementAndGet(), targetSeconds = target))
    }

    fun stopBulb() {
        _haptics.tryEmit(HapticEvent.SHUTTER_CONFIRM)
        sendSimpleCommand(RemoteCommand.StopBulb(seqGen.incrementAndGet()))
    }

    fun startMovie() {
        _haptics.tryEmit(HapticEvent.SHUTTER_CONFIRM)
        sendSimpleCommand(RemoteCommand.StartMovie(seqGen.incrementAndGet()))
    }

    fun stopMovie() {
        _haptics.tryEmit(HapticEvent.SHUTTER_CONFIRM)
        sendSimpleCommand(RemoteCommand.StopMovie(seqGen.incrementAndGet()))
    }

    fun setIntervalSeconds(seconds: Int) {
        _localState.update { it.copy(intervalConfigSec = seconds.coerceIn(1, 3600)) }
    }

    fun setIntervalTotalShots(shots: Int) {
        _localState.update { it.copy(intervalConfigTotalShots = shots.coerceAtLeast(0)) }
    }

    fun setIntervalDelaySeconds(seconds: Int) {
        _localState.update { it.copy(intervalConfigDelaySec = seconds.coerceIn(0, 60)) }
    }

    fun toggleIntervalAf() {
        _localState.update { it.copy(intervalConfigAf = !it.intervalConfigAf) }
    }

    fun startInterval() {
        val local = _localState.value
        _haptics.tryEmit(HapticEvent.SHUTTER_CONFIRM)
        sendSimpleCommand(
            RemoteCommand.StartInterval(
                seq = seqGen.incrementAndGet(),
                intervalSeconds = local.intervalConfigSec,
                totalShots = local.intervalConfigTotalShots,
                delaySeconds = local.intervalConfigDelaySec,
                afBeforeShot = local.intervalConfigAf,
            ),
        )
    }

    fun stopInterval() {
        _haptics.tryEmit(HapticEvent.SHUTTER_CONFIRM)
        sendSimpleCommand(RemoteCommand.StopInterval(seqGen.incrementAndGet()))
    }

    fun toggleHostMode() {
        val target = !_uiState.value.cameraState.hostModeActive
        _haptics.tryEmit(HapticEvent.STEP_TICK)
        sendSimpleCommand(RemoteCommand.SetHostMode(seqGen.incrementAndGet(), enabled = target))
    }

    private fun sendSimpleCommand(command: RemoteCommand, onFailedSend: () -> Unit = {}) {
        viewModelScope.launch {
            val sent = syncClient.sendCommand(command)
            if (!sent) {
                onFailedSend()
                _haptics.tryEmit(HapticEvent.ERROR_REVERT)
                showBanner("未连接到手机宿主", isError = true)
            }
        }
    }

    private fun showBanner(text: String, isError: Boolean) {
        bannerJob?.cancel()
        _localState.update { it.copy(banner = WearBanner(text = text, isError = isError)) }
        bannerJob = viewModelScope.launch {
            delay(3200L)
            _localState.update { it.copy(banner = null) }
        }
    }

    override fun onCleared() {
        syncClient.close()
        super.onCleared()
    }
}

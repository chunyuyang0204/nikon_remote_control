package com.nikonremote.app.host

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.nikonremote.app.ProbeUiState
import com.nikonremote.app.UsbDeviceSummary
import com.nikonremote.app.astro.AstroStackController
import com.nikonremote.app.focus.FocusStackController
import com.nikonremote.app.wear.ConnectedWatchNode
import com.nikonremote.app.wear.WearDataPublisher
import com.nikonremote.ptp.NikonFormatters
import com.nikonremote.ptp.NikonQuirkProfile
import com.nikonremote.ptp.NikonZDriver
import com.nikonremote.ptp.PtpConstants
import com.nikonremote.ptp.PtpLogEntry
import com.nikonremote.ptp.PtpSession
import com.nikonremote.ptp.UsbPtpTransport
import com.nikonremote.shared.model.CameraCapabilities
import com.nikonremote.shared.model.CameraConnectionState
import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.CameraStateSnapshot
import com.nikonremote.shared.model.CommandAck
import com.nikonremote.shared.model.ExposureMode
import com.nikonremote.shared.model.PropertyState
import com.nikonremote.shared.model.RemoteCommand
import com.nikonremote.shared.model.ThumbMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

class CameraHostManager private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val wearPublisher = WearDataPublisher(appContext)

    private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val driverActionMutex = Mutex()
    private val connectMutex = Mutex()
    private val stateSyncMutex = Mutex()

    private val _uiState = MutableStateFlow(ProbeUiState())
    val uiState: StateFlow<ProbeUiState> = _uiState.asStateFlow()

    private var driver: NikonZDriver? = null
    private var eventPollingJob: Job? = null
    private var bulbJob: Job? = null
    private var intervalJob: Job? = null
    private var movieTimerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var bulbChangedShutterRaw: Long? = null
    private var bulbUsesNativeFlag = false
    private var movieChangedAppModeFrom: Int? = null
    private var movieStartedLiveView = false

    private var lastCapabilities: CameraCapabilities? = null
    private var lastThumbBytes: ByteArray? = null
    private var lastThumbMeta: ThumbMetadata? = null

    val focusController: FocusStackController = FocusStackController(
        appContext = appContext,
        hostScope = hostScope,
        currentDriver = { driver },
        withDriverLock = { block ->
            val d = driver
            if (d == null) {
                false
            } else {
                driverActionMutex.withLock {
                    block(d)
                }
                true
            }
        },
        isCameraBusy = {
            val s = _uiState.value
            s.bulbActive || s.movieRecording || s.intervalActive
        },
        onSweepStateChanged = { active ->
            updateWakeLockState(if (active) true else null)
        },
        appendLog = { tag, msg, isError ->
            appendLog(tag, msg, isError)
        },
    )

    val astroController: AstroStackController = AstroStackController(
        appContext = appContext,
        hostScope = hostScope,
        withDriverLock = { block ->
            val d = driver
            if (d == null) {
                false
            } else {
                driverActionMutex.withLock {
                    block(d)
                }
                true
            }
        },
        isCameraBusy = {
            val s = _uiState.value
            s.bulbActive || s.movieRecording || s.intervalActive || focusController.isHoldingCamera()
        },
        appendLog = { tag, msg, isError ->
            appendLog(tag, msg, isError)
        },
    )

    // Debounced property writes: the latest pending job per property, plus the last camera-confirmed
    // value so a rejected write can roll back even if the camera can't be re-read.
    private val propertyWriteJobs = HashMap<CameraPropertyId, Job>()
    private val confirmedPropertyBeforeEdit = HashMap<CameraPropertyId, PropertyState>()

    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            val device = intent.parcelableUsbDevice()
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            refreshUsbDevices()
            if (granted && device != null) {
                appendLog("USB", "Permission granted for ${device.productName ?: device.deviceName}")
                connectDevice(device)
            } else {
                appendLog("USB", "Permission denied for USB device", isError = true)
                _uiState.update {
                    it.copy(
                        connectionState = CameraConnectionState.PERMISSION_REQUIRED,
                        statusBanner = "未获得 USB 权限，请重新点击授权。",
                    )
                }
                scheduleStatePublish()
            }
        }
    }

    private val attachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = intent.parcelableUsbDevice()
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    appendLog("USB", "Attached: ${device?.productName ?: device?.deviceName}")
                    refreshUsbDevices()
                    if (device != null && device.vendorId == PtpConstants.NIKON_USB_VENDOR_ID) {
                        requestOrConnect(device)
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    appendLog("USB", "Detached: ${device?.productName ?: device?.deviceName}", isError = true)
                    refreshUsbDevices()
                    if (driver != null) {
                        disconnect(userInitiated = false)
                    }
                }
            }
        }
    }

    init {
        ContextCompat.registerReceiver(
            appContext,
            permissionReceiver,
            IntentFilter(ACTION_USB_PERMISSION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ContextCompat.registerReceiver(
            appContext,
            attachReceiver,
            IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            },
            ContextCompat.RECEIVER_EXPORTED,
        )
        refreshUsbDevices()
        refreshConnectedWatches()
    }

    fun refreshUsbDevices() {
        val list = usbManager.deviceList.values.map { dev ->
            UsbDeviceSummary(
                deviceName = dev.deviceName,
                displayName = dev.productName ?: "USB Device",
                vendorId = dev.vendorId,
                productId = dev.productId,
                hasPermission = usbManager.hasPermission(dev),
                isNikon = dev.vendorId == PtpConstants.NIKON_USB_VENDOR_ID,
            )
        }.sortedByDescending { it.isNikon }
        _uiState.update { it.copy(usbDevices = list) }
    }

    fun refreshConnectedWatches() {
        hostScope.launch {
            val watches = wearPublisher.queryConnectedWatches()
            _uiState.update { it.copy(connectedWatches = watches) }
        }
    }

    fun handleIncomingUsbIntent(intent: Intent?) {
        refreshUsbDevices()
        val dev = intent?.parcelableUsbDevice() ?: return
        if (dev.vendorId == PtpConstants.NIKON_USB_VENDOR_ID && driver == null) {
            requestOrConnect(dev)
        }
    }

    fun connectPreferredDevice() {
        refreshUsbDevices()
        val devices = usbManager.deviceList.values
        val target = devices.firstOrNull { it.vendorId == PtpConstants.NIKON_USB_VENDOR_ID }
            ?: devices.firstOrNull()
        if (target == null) {
            appendLog("USB", "No USB device found", isError = true)
            _uiState.update { it.copy(statusBanner = "未检测到 USB 设备，请检查数据线与相机电源。") }
            return
        }
        requestOrConnect(target)
    }

    fun requestOrConnect(deviceName: String) {
        val dev = usbManager.deviceList[deviceName]
        if (dev != null) requestOrConnect(dev) else refreshUsbDevices()
    }

    private fun requestOrConnect(device: UsbDevice) {
        if (usbManager.hasPermission(device)) {
            connectDevice(device)
        } else {
            appendLog("USB", "Requesting USB permission for ${device.productName ?: device.deviceName}...")
            _uiState.update { it.copy(connectionState = CameraConnectionState.PERMISSION_REQUIRED) }
            scheduleStatePublish()
            val explicit = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
            val pi = PendingIntent.getBroadcast(
                appContext,
                0,
                explicit,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            usbManager.requestPermission(device, pi)
        }
    }

    fun connectDevice(device: UsbDevice) {
        hostScope.launch {
            connectDeviceSuspend(device)
        }
    }

    suspend fun ensureConnectedIfPermitted(): Boolean {
        if (driver != null && _uiState.value.connectionState == CameraConnectionState.CONNECTED) {
            return true
        }
        refreshUsbDevices()
        val target = usbManager.deviceList.values.firstOrNull {
            it.vendorId == PtpConstants.NIKON_USB_VENDOR_ID && usbManager.hasPermission(it)
        } ?: return false
        return connectDeviceSuspend(target)
    }

    private suspend fun connectDeviceSuspend(device: UsbDevice): Boolean = connectMutex.withLock {
        if (driver != null && _uiState.value.connectionState == CameraConnectionState.CONNECTED) {
            return@withLock true
        }
        disconnectInternal(keepInterval = true)
        _uiState.update {
            it.copy(
                connectionState = CameraConnectionState.CONNECTING,
                busyAction = true,
                statusBanner = "正在建立 PTP 会话与探测能力...",
            )
        }
        CameraHostService.start(appContext)
        try {
            val transport = UsbPtpTransport.open(usbManager, device)
            val session = PtpSession(transport) { entry ->
                appendLogEntry(entry)
            }
            val newDriver = NikonZDriver(session)
            driver = newDriver

            val snap = newDriver.openAndInspect()
            val exposure = newDriver.readCoreExposureState()

            val capabilities = CameraCapabilities(
                model = snap.deviceInfo.model,
                serialNumber = snap.deviceInfo.serialNumber,
                profileId = snap.quirkProfile.id,
                maxNativeShutterSec = snap.quirkProfile.maxNativeShutterSec,
                supportsBulb = true,
                supportsMovie = snap.deviceInfo.supportsOperation(PtpConstants.OpCode.NIKON_START_MOVIE_REC_IN_CARD),
                properties = exposure.properties,
            )
            lastCapabilities = capabilities

            _uiState.update {
                it.copy(
                    connectionState = CameraConnectionState.CONNECTED,
                    model = snap.deviceInfo.model,
                    serialNumber = snap.deviceInfo.serialNumber,
                    profile = snap.quirkProfile,
                    batteryPercent = exposure.batteryPercent,
                    exposureMode = exposure.exposureMode,
                    properties = exposure.properties,
                    pendingProperties = emptySet(),
                    applicationMode = exposure.applicationMode,
                    liveViewSelector = exposure.liveViewSelector,
                    busyAction = false,
                    statusBanner = snap.quirkProfile.usbPowerWarning,
                )
            }

            wearPublisher.publishCapabilities(capabilities)
            publishStateToWatch()
            startEventPolling()
            refreshConnectedWatches()
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Connect failed", t)
            appendLog("Error", "Connect failed: ${t.message}", isError = true)
            disconnectInternal(keepInterval = true)
            if (!_uiState.value.intervalActive) {
                CameraHostService.stop(appContext)
            }
            _uiState.update {
                it.copy(
                    connectionState = CameraConnectionState.ERROR,
                    busyAction = false,
                    statusBanner = "连接失败: ${t.message}",
                )
            }
            publishStateToWatch()
            false
        }
    }

    fun disconnect(userInitiated: Boolean = true) {
        hostScope.launch {
            disconnectSuspend(userInitiated)
        }
    }

    private suspend fun disconnectSuspend(userInitiated: Boolean) {
        connectMutex.withLock {
            // An unplanned drop keeps the interval job alive: it waits for the camera to come back
            // (see awaitIntervalReconnect) instead of losing the whole sequence.
            val keepInterval = !userInitiated && _uiState.value.intervalActive
            disconnectInternal(keepInterval = keepInterval)
            if (keepInterval) {
                _uiState.update {
                    it.copy(
                        connectionState = CameraConnectionState.DISCONNECTED,
                        properties = emptyMap(),
                        pendingProperties = emptySet(),
                        busyAction = false,
                        statusBanner = "USB 连接已断开，间隔摄影暂停，正在等待相机重新连接…",
                    )
                }
                publishStateToWatch()
                return@withLock
            }
            CameraHostService.stop(appContext)
            _uiState.update {
                it.copy(
                    connectionState = CameraConnectionState.DISCONNECTED,
                    model = "",
                    serialNumber = "",
                    batteryPercent = null,
                    exposureMode = ExposureMode.UNKNOWN,
                    properties = emptyMap(),
                    pendingProperties = emptySet(),
                    applicationMode = null,
                    liveViewSelector = null,
                    hostModeActive = false,
                    bulbActive = false,
                    bulbElapsedSec = 0,
                    bulbStartEpochMs = null,
                    bulbTargetSeconds = null,
                    bulbUsesNativeShutter = false,
                    movieRecording = false,
                    movieStartEpochMs = null,
                    intervalActive = false,
                    intervalCompletedShots = 0,
                    intervalTotalShots = 0,
                    intervalSeconds = 0,
                    intervalNextShotEpochMs = null,
                    intervalReconnecting = false,
                    intervalReconnectDeadlineMs = null,
                    intervalAstroLive = false,
                    busyAction = false,
                    statusBanner = if (userInitiated) "已断开相机连接。" else "USB 连接已断开（可能线缆松动或供电冲突）。",
                )
            }
            lastCapabilities = null
            publishStateToWatch()
        }
    }

    private suspend fun disconnectInternal(keepInterval: Boolean) {
        focusController.onCameraDisconnected()
        eventPollingJob?.cancel()
        eventPollingJob = null
        bulbJob?.cancel()
        bulbJob = null
        if (!keepInterval) {
            intervalJob?.cancel()
            intervalJob = null
        }
        synchronized(propertyWriteJobs) {
            propertyWriteJobs.values.forEach { it.cancel() }
            propertyWriteJobs.clear()
            confirmedPropertyBeforeEdit.clear()
        }
        movieTimerJob?.cancel()
        movieTimerJob = null
        bulbChangedShutterRaw = null
        bulbUsesNativeFlag = false
        movieChangedAppModeFrom = null
        movieStartedLiveView = false
        if (!keepInterval) {
            releaseWakeLock()
        }
        val d = driver
        driver = null
        try {
            d?.close()
        } catch (_: Throwable) {
        }
    }

    fun syncToWatchNow() {
        hostScope.launch {
            ensureConnectedIfPermitted()
            val watches = wearPublisher.queryConnectedWatches()
            _uiState.update { it.copy(connectedWatches = watches) }
            lastCapabilities?.let { wearPublisher.publishCapabilities(it) }
            publishStateToWatch()
            val thumb = lastThumbBytes
            val meta = lastThumbMeta
            if (thumb != null && meta != null) {
                wearPublisher.publishThumbnail(thumb, meta)
            }
            appendLog("WearSync", "Synced state to watch (${watches.size} node(s))")
        }
    }

    fun refreshState() {
        hostScope.launch { refreshStateInternal() }
    }

    private suspend fun refreshStateInternal(): CommandOutcome = runDriverActionSuspend("刷新状态") { d ->
        val exposure = d.readCoreExposureState()
        val updatedCaps = lastCapabilities?.copy(properties = exposure.properties)
        if (updatedCaps != null) {
            lastCapabilities = updatedCaps
            wearPublisher.publishCapabilities(updatedCaps)
        }
        _uiState.update {
            it.copy(
                batteryPercent = exposure.batteryPercent,
                exposureMode = exposure.exposureMode,
                properties = it.withPendingKept(exposure.properties),
                applicationMode = exposure.applicationMode,
                liveViewSelector = exposure.liveViewSelector,
            )
        }
        publishStateToWatch()
        CommandOutcome(true, "已刷新相机状态", PtpConstants.ResponseCode.OK)
    }

    /**
     * Steps a property by [delta] enum positions. The UI moves immediately; the camera write is
     * debounced so a burst of steps sends only the final value.
     */
    fun stepProperty(propertyId: CameraPropertyId, delta: Int) {
        val prop = _uiState.value.properties[propertyId] ?: return
        if (prop.options.isEmpty()) {
            appendLog("Prop", "${propertyId.name} has no enum options to step", isError = true)
            return
        }
        val currentIdx = prop.options.indexOfFirst { it.rawValue == prop.currentRawValue }
        val targetIdx = if (currentIdx < 0) 0 else (currentIdx + delta).coerceIn(0, prop.options.lastIndex)
        setPropertyDebounced(propertyId, prop.options[targetIdx].rawValue)
    }

    fun setPropertyDebounced(propertyId: CameraPropertyId, rawValue: Long) {
        val prop = _uiState.value.properties[propertyId] ?: return
        val option = prop.options.firstOrNull { it.rawValue == rawValue } ?: return
        if (!prop.isWritable) return

        synchronized(propertyWriteJobs) {
            if (propertyId !in confirmedPropertyBeforeEdit) {
                confirmedPropertyBeforeEdit[propertyId] = prop
            }
            propertyWriteJobs.remove(propertyId)?.cancel()
        }
        _uiState.update { s ->
            val current = s.properties[propertyId] ?: return@update s
            s.copy(
                properties = s.properties + (propertyId to current.copy(currentRawValue = rawValue, currentLabel = option.label)),
                pendingProperties = s.pendingProperties + propertyId,
            )
        }

        val job = hostScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            delay(PROPERTY_WRITE_DEBOUNCE_MS)
            // Once the write starts it must finish: cancelling mid-transaction would desync the PTP session.
            val outcome = withContext(NonCancellable) { setPropertyValueSuspend(propertyId, rawValue) }
            val thisJob = coroutineContext[Job]
            val before = synchronized(propertyWriteJobs) {
                if (propertyWriteJobs[propertyId] !== thisJob) return@launch
                propertyWriteJobs.remove(propertyId)
                confirmedPropertyBeforeEdit.remove(propertyId)
            }
            _uiState.update { s ->
                val shown = s.properties[propertyId]
                val rollback = !outcome.success && before != null && shown?.currentRawValue == rawValue
                s.copy(
                    properties = if (rollback) s.properties + (propertyId to before!!) else s.properties,
                    pendingProperties = s.pendingProperties - propertyId,
                )
            }
            publishStateToWatch()
        }
        synchronized(propertyWriteJobs) {
            propertyWriteJobs[propertyId] = job
        }
        job.start()
    }

    /**
     * Applies a value read back from the camera after writing [writtenRaw], unless the user has
     * already stepped further and a newer debounced write is pending.
     */
    private fun ProbeUiState.withCameraValue(
        propertyId: CameraPropertyId,
        writtenRaw: Long,
        fromCamera: PropertyState,
    ): Map<CameraPropertyId, PropertyState> {
        val supersededByNewerEdit = propertyId in pendingProperties &&
            properties[propertyId]?.currentRawValue != writtenRaw
        return if (supersededByNewerEdit) properties else properties + (propertyId to fromCamera)
    }

    /** Keeps optimistic values for properties whose debounced write hasn't landed yet. */
    private fun ProbeUiState.withPendingKept(fresh: Map<CameraPropertyId, PropertyState>): Map<CameraPropertyId, PropertyState> {
        if (pendingProperties.isEmpty()) return fresh
        val kept = pendingProperties.mapNotNull { id -> properties[id]?.let { id to it } }
        return fresh + kept
    }

    private suspend fun setPropertyValueSuspend(propertyId: CameraPropertyId, rawValue: Long): CommandOutcome =
        runDriverActionSuspend("修改 ${propertyId.name}") { d ->
            val currentState = _uiState.value
            val targetLabel = currentState.properties[propertyId]?.options
                ?.firstOrNull { it.rawValue == rawValue }
                ?.label
                ?: rawValue.toString()

            val resp = d.setPropertyWithRetry(propertyId, rawValue)
            if (!resp.isOk) {
                val hint = if (resp.code == PtpConstants.ResponseCode.ACCESS_DENIED ||
                    resp.code == PtpConstants.ResponseCode.INVALID_DEVICE_PROP_VALUE
                ) {
                    currentState.profile.readOnlyHint(propertyId)
                } else {
                    PtpConstants.ResponseCode.nameOf(resp.code)
                }
                val msg = "设置 ${propertyDisplayName(propertyId)}($targetLabel) 失败: $hint"
                _uiState.update { it.copy(statusBanner = msg) }
                d.refreshProperty(propertyId)?.let { refreshed ->
                    _uiState.update { s -> s.copy(properties = s.withCameraValue(propertyId, rawValue, refreshed)) }
                }
                publishStateToWatch()
                CommandOutcome(false, msg, resp.code)
            } else {
                val refreshed = d.refreshProperty(propertyId)
                if (refreshed != null) {
                    _uiState.update { state ->
                        state.copy(
                            properties = state.withCameraValue(propertyId, rawValue, refreshed),
                            statusBanner = "${propertyDisplayName(propertyId)} 已设为 ${refreshed.currentLabel}",
                        )
                    }
                    lastCapabilities = lastCapabilities?.let { caps ->
                        caps.copy(properties = caps.properties + (propertyId to refreshed))
                    }
                }
                publishStateToWatch()
                CommandOutcome(true, "${propertyDisplayName(propertyId)} -> ${refreshed?.currentLabel ?: targetLabel}", resp.code)
            }
        }

    fun triggerAf() {
        hostScope.launch { triggerAfSuspend() }
    }

    private suspend fun triggerAfSuspend(): CommandOutcome = runDriverActionSuspend("AF 对焦") { d ->
        val resp = d.afDrive()
        val msg = if (resp.isOk) {
            "对焦完成"
        } else {
            "对焦失败: ${PtpConstants.ResponseCode.nameOf(resp.code)}"
        }
        _uiState.update { it.copy(statusBanner = msg) }
        publishStateToWatch()
        CommandOutcome(resp.isOk, msg, resp.code)
    }

    fun capturePhoto(withAf: Boolean) {
        hostScope.launch { capturePhotoSuspend(withAf) }
    }

    private suspend fun capturePhotoSuspend(withAf: Boolean): CommandOutcome {
        val state = _uiState.value
        if (state.bulbActive || state.intervalActive || state.movieRecording) {
            return CommandOutcome(false, "当前正在执行长任务，请先停止后再拍照")
        }
        return runDriverActionSuspend(if (withAf) "拍照(带AF)" else "拍照(无AF)") { d ->
            val result = d.captureToCard(withAf = withAf, fetchObjectHandle = _uiState.value.autoFetchThumb)
            val codeName = PtpConstants.ResponseCode.nameOf(result.response.code)
            val handle = result.objectHandle
            if (result.response.isOk && handle != null && _uiState.value.autoFetchThumb) {
                fetchAndPublishThumbnail(d, handle, "拍照完成")
                CommandOutcome(true, "拍摄完成 ($codeName)", result.response.code)
            } else if (result.response.isOk) {
                val msg = "拍照完成 ($codeName)"
                _uiState.update { it.copy(statusBanner = msg) }
                publishStateToWatch()
                CommandOutcome(true, msg, result.response.code)
            } else {
                val msg = if (result.response.code == PtpConstants.ResponseCode.NIKON_OUT_OF_FOCUS) {
                    "未能合焦，快门未释放"
                } else {
                    "拍照失败: $codeName (${PtpConstants.formatHex16(result.response.code)})"
                }
                _uiState.update { it.copy(statusBanner = msg) }
                publishStateToWatch()
                CommandOutcome(false, msg, result.response.code)
            }
        }
    }

    fun toggleAutoFetchThumb(enabled: Boolean) {
        _uiState.update { it.copy(autoFetchThumb = enabled) }
    }

    fun startBulb(targetSeconds: Int? = null) {
        hostScope.launch { startBulbSuspend(targetSeconds) }
    }

    private suspend fun startBulbSuspend(targetSeconds: Int?): CommandOutcome {
        val d = driver ?: return CommandOutcome(false, "未连接相机")
        val state = _uiState.value
        if (state.bulbActive) return CommandOutcome(false, "B 门已在进行中")
        if (state.intervalActive) return CommandOutcome(false, "请先停止间隔摄影")
        if (state.movieRecording) return CommandOutcome(false, "请先停止录像")

        val shutterProp = state.properties[CameraPropertyId.SHUTTER_SPEED]
        val plan = chooseBulbPlan(
            targetSeconds = targetSeconds,
            maxNativeShutterSec = state.profile.maxNativeShutterSec,
            shutterProp = shutterProp,
        )

        return when (plan) {
            is BulbPlan.NativeTimedShutter -> startNativeTimedExposure(d, plan, shutterProp)
            is BulbPlan.PtpBulb -> startPtpBulbExposure(d, plan.targetSeconds, shutterProp)
        }
    }

    private suspend fun startNativeTimedExposure(
        d: NikonZDriver,
        plan: BulbPlan.NativeTimedShutter,
        shutterProp: PropertyState?,
    ): CommandOutcome = driverActionMutex.withLock {
        val origRaw = shutterProp?.currentRawValue
        val setResp = d.setPropertyWithRetry(CameraPropertyId.SHUTTER_SPEED, plan.rawValue)
        if (!setResp.isOk) {
            val msg = "设置扩展快门 ${plan.targetSeconds}s 失败: ${PtpConstants.ResponseCode.nameOf(setResp.code)}"
            _uiState.update { it.copy(statusBanner = msg) }
            return@withLock CommandOutcome(false, msg, setResp.code)
        }
        bulbChangedShutterRaw = if (origRaw != null && origRaw != plan.rawValue) origRaw else null
        bulbUsesNativeFlag = true
        val startMs = System.currentTimeMillis()
        updateWakeLockState(active = true)

        _uiState.update {
            it.copy(
                bulbActive = true,
                bulbElapsedSec = 0,
                bulbStartEpochMs = startMs,
                bulbTargetSeconds = plan.targetSeconds,
                bulbUsesNativeShutter = true,
                statusBanner = "已使用机身原生定时快门 (${plan.targetSeconds}s) 曝光中...",
            )
        }
        publishStateToWatch()

        bulbJob?.cancel()
        bulbJob = hostScope.launch {
            val ticker = launch {
                while (isActive) {
                    delay(1000L)
                    val elapsed = ((System.currentTimeMillis() - startMs) / 1000L).toInt().coerceAtLeast(0)
                    _uiState.update { it.copy(bulbElapsedSec = elapsed) }
                }
            }
            try {
                val cap = d.captureToCard(withAf = false, fetchObjectHandle = _uiState.value.autoFetchThumb)
                val capHandle = cap.objectHandle
                if (cap.response.isOk && capHandle != null && _uiState.value.autoFetchThumb) {
                    fetchAndPublishThumbnail(d, capHandle, "长曝光完成 (${plan.targetSeconds}s)")
                } else {
                    _uiState.update {
                        it.copy(
                            statusBanner = if (cap.response.isOk) {
                                "原生定时曝光完成 (${plan.targetSeconds}s)"
                            } else {
                                "曝光结束异常: ${PtpConstants.ResponseCode.nameOf(cap.response.code)}"
                            },
                        )
                    }
                }
            } catch (t: Throwable) {
                appendLog("Bulb", "Native timed exposure error: ${t.message}", isError = true)
            } finally {
                ticker.cancel()
                restoreBulbShutterIfNeeded(d)
                refreshExposureOnly(d)
                bulbUsesNativeFlag = false
                _uiState.update {
                    it.copy(
                        bulbActive = false,
                        bulbElapsedSec = 0,
                        bulbStartEpochMs = null,
                        bulbTargetSeconds = null,
                        bulbUsesNativeShutter = false,
                    )
                }
                updateWakeLockState()
                publishStateToWatch()
            }
        }
        CommandOutcome(true, "已启动机身原生 ${plan.targetSeconds}s 曝光", PtpConstants.ResponseCode.OK)
    }

    private suspend fun startPtpBulbExposure(
        d: NikonZDriver,
        targetSeconds: Int?,
        shutterProp: PropertyState?,
    ): CommandOutcome = driverActionMutex.withLock {
        val currentState = _uiState.value
        if (currentState.exposureMode != ExposureMode.M) {
            val msg = "开启 B 门失败：请先将相机转至 M 档"
            _uiState.update { it.copy(statusBanner = msg) }
            publishStateToWatch()
            return@withLock CommandOutcome(false, msg, PtpConstants.ResponseCode.NIKON_INVALID_STATUS)
        }

        val origRaw = shutterProp?.currentRawValue
        if (origRaw != NikonFormatters.NIKON_SHUTTER_BULB) {
            val hasBulb = shutterProp?.options?.any { (it.rawValue and 0xFFFFFFFFL) == NikonFormatters.NIKON_SHUTTER_BULB } == true
            if (!hasBulb) {
                val msg = if (currentState.profile.hasMechanicalExposureDials) {
                    "开启 B 门失败：${currentState.profile.readOnlyHint(CameraPropertyId.SHUTTER_SPEED)}"
                } else {
                    "开启 B 门失败：当前快门不可设或未在 M 档"
                }
                _uiState.update { it.copy(statusBanner = msg) }
                publishStateToWatch()
                return@withLock CommandOutcome(false, msg, PtpConstants.ResponseCode.ACCESS_DENIED)
            }
            val setResp = d.setPropertyWithRetry(CameraPropertyId.SHUTTER_SPEED, NikonFormatters.NIKON_SHUTTER_BULB)
            if (!setResp.isOk) {
                val msg = "切换快门至 Bulb 失败: ${PtpConstants.ResponseCode.nameOf(setResp.code)}"
                _uiState.update { it.copy(statusBanner = msg) }
                publishStateToWatch()
                return@withLock CommandOutcome(false, msg, setResp.code)
            }
            bulbChangedShutterRaw = origRaw
        } else {
            bulbChangedShutterRaw = null
        }

        val resp = d.startBulb()
        if (!resp.isOk) {
            restoreBulbShutterIfNeeded(d)
            val msg = "开启 B 门失败: ${PtpConstants.ResponseCode.nameOf(resp.code)} (请确认相机为 M 档 Bulb)"
            _uiState.update { it.copy(statusBanner = msg) }
            publishStateToWatch()
            return@withLock CommandOutcome(false, msg, resp.code)
        }

        bulbUsesNativeFlag = false
        val startMs = System.currentTimeMillis()
        updateWakeLockState(active = true)
        _uiState.update {
            it.copy(
                bulbActive = true,
                bulbElapsedSec = 0,
                bulbStartEpochMs = startMs,
                bulbTargetSeconds = targetSeconds,
                bulbUsesNativeShutter = false,
                statusBanner = targetSeconds?.let { t -> "B 门已开启（目标 ${t}s，手机主计时）" } ?: "B 门已开启！请点击停止 B 门关闭快门。",
            )
        }
        publishStateToWatch()

        bulbJob?.cancel()
        bulbJob = hostScope.launch {
            while (isActive) {
                delay(1000L)
                val elapsed = ((System.currentTimeMillis() - startMs) / 1000L).toInt().coerceAtLeast(0)
                _uiState.update { it.copy(bulbElapsedSec = elapsed) }
                if (targetSeconds != null && elapsed >= targetSeconds) {
                    stopBulbSuspend()
                    break
                }
            }
        }
        CommandOutcome(true, targetSeconds?.let { "B 门已启动 (${it}s)" } ?: "B 门已启动", resp.code)
    }

    fun stopBulb() {
        hostScope.launch { stopBulbSuspend() }
    }

    private suspend fun stopBulbSuspend(): CommandOutcome {
        val d = driver ?: return CommandOutcome(false, "未连接相机")
        if (!_uiState.value.bulbActive) {
            return CommandOutcome(true, "B 门当前未开启", PtpConstants.ResponseCode.OK)
        }
        if (bulbUsesNativeFlag) {
            return CommandOutcome(false, "当前为机身原生定时快门曝光，请等待曝光自然结束或切机身停止")
        }

        bulbJob?.cancel()
        bulbJob = null
        return driverActionMutex.withLock {
            _uiState.update { it.copy(busyAction = true) }
            try {
                val resp = d.stopBulb()
                var thumbFetched = false
                if (resp.isOk && _uiState.value.autoFetchThumb) {
                    val handle = pollObjectAddedHandle(d)
                    if (handle != null) {
                        fetchAndPublishThumbnail(d, handle, "B 门曝光完成")
                        thumbFetched = true
                    }
                }
                restoreBulbShutterIfNeeded(d)
                refreshExposureOnly(d)
                _uiState.update {
                    it.copy(
                        bulbActive = false,
                        bulbElapsedSec = 0,
                        bulbStartEpochMs = null,
                        bulbTargetSeconds = null,
                        bulbUsesNativeShutter = false,
                        statusBanner = if (thumbFetched) {
                            "B 门已结束并回传缩略图"
                        } else {
                            "停止 B 门结果: ${PtpConstants.ResponseCode.nameOf(resp.code)}"
                        },
                    )
                }
                updateWakeLockState()
                publishStateToWatch()
                CommandOutcome(resp.isOk, "B 门已停止 (${PtpConstants.ResponseCode.nameOf(resp.code)})", resp.code)
            } finally {
                _uiState.update { it.copy(busyAction = false) }
            }
        }
    }

    private suspend fun restoreBulbShutterIfNeeded(d: NikonZDriver) {
        val restoreRaw = bulbChangedShutterRaw ?: return
        bulbChangedShutterRaw = null
        try {
            d.setPropertyWithRetry(CameraPropertyId.SHUTTER_SPEED, restoreRaw)
        } catch (t: Throwable) {
            appendLog("Bulb", "Failed to restore shutter: ${t.message}", isError = true)
        }
    }

    fun setAppMode(mode: Int) {
        hostScope.launch {
            runDriverActionSuspend("AppMode=$mode") { d ->
                val resp = d.setApplicationMode(mode)
                val exposure = d.readCoreExposureState()
                _uiState.update {
                    it.copy(
                        applicationMode = exposure.applicationMode,
                        statusBanner = "设置 0xD1F0 AppMode=$mode -> ${PtpConstants.ResponseCode.nameOf(resp.code)}",
                    )
                }
                publishStateToWatch()
                CommandOutcome(resp.isOk, "AppMode=$mode -> ${PtpConstants.ResponseCode.nameOf(resp.code)}", resp.code)
            }
        }
    }

    fun setLiveView(enable: Boolean) {
        hostScope.launch {
            runDriverActionSuspend(if (enable) "开启 LiveView" else "关闭 LiveView") { d ->
                val resp = if (enable) d.startLiveView() else d.endLiveView()
                val msg = "${if (enable) "Start" else "End"}LiveView -> ${PtpConstants.ResponseCode.nameOf(resp.code)}"
                _uiState.update { it.copy(statusBanner = msg) }
                CommandOutcome(resp.isOk, msg, resp.code)
            }
        }
    }

    fun startMovie() {
        hostScope.launch { startMovieSuspend() }
    }

    private suspend fun startMovieSuspend(): CommandOutcome {
        val state = _uiState.value
        if (state.movieRecording) return CommandOutcome(false, "正在录像中")
        if (state.bulbActive || state.intervalActive) return CommandOutcome(false, "请先停止当前长曝光或间隔摄影")

        return runDriverActionSuspend("开始录像") { d ->
            movieChangedAppModeFrom = null
            movieStartedLiveView = false
            var resp = d.startMovieRec()
            if (!resp.isOk) {
                val origApp = _uiState.value.applicationMode
                if (origApp != 1) {
                    val rApp = d.setApplicationMode(1)
                    if (rApp.isOk) movieChangedAppModeFrom = origApp
                }
                val rLv = d.startLiveView()
                if (rLv.isOk) movieStartedLiveView = true
                resp = d.startMovieRec()
            }

            if (resp.isOk) {
                val now = System.currentTimeMillis()
                updateWakeLockState(active = true)
                _uiState.update {
                    it.copy(
                        movieRecording = true,
                        movieStartEpochMs = now,
                        statusBanner = "录像进行中 (0x920A)",
                    )
                }
                publishStateToWatch()
                CommandOutcome(true, "录像已开始", resp.code)
            } else {
                cleanupMovieState(d)
                val hint = if (resp.code == PtpConstants.ResponseCode.NIKON_INVALID_STATUS ||
                    resp.code == PtpConstants.ResponseCode.ACCESS_DENIED
                ) {
                    "开始录像失败：请确认相机照片/视频拨杆已拨至视频模式"
                } else {
                    "开始录像失败: ${PtpConstants.ResponseCode.nameOf(resp.code)} (${PtpConstants.formatHex16(resp.code)})"
                }
                _uiState.update { it.copy(statusBanner = hint) }
                publishStateToWatch()
                CommandOutcome(false, hint, resp.code)
            }
        }
    }

    fun stopMovie() {
        hostScope.launch { stopMovieSuspend() }
    }

    private suspend fun stopMovieSuspend(): CommandOutcome = runDriverActionSuspend("停止录像") { d ->
        val resp = d.stopMovieRec()
        cleanupMovieState(d)
        _uiState.update {
            it.copy(
                movieRecording = false,
                movieStartEpochMs = null,
                statusBanner = "停止录像结果: ${PtpConstants.ResponseCode.nameOf(resp.code)}",
            )
        }
        updateWakeLockState()
        publishStateToWatch()
        CommandOutcome(resp.isOk, "录像已停止 (${PtpConstants.ResponseCode.nameOf(resp.code)})", resp.code)
    }

    private suspend fun cleanupMovieState(d: NikonZDriver) {
        if (movieStartedLiveView) {
            movieStartedLiveView = false
            try {
                d.endLiveView()
            } catch (_: Throwable) {
            }
        }
        val prevApp = movieChangedAppModeFrom
        if (prevApp != null) {
            movieChangedAppModeFrom = null
            try {
                d.setApplicationMode(prevApp)
            } catch (_: Throwable) {
            }
        }
    }

    fun startInterval(
        intervalSeconds: Int,
        totalShots: Int,
        delaySeconds: Int = 0,
        afBeforeShot: Boolean = false,
        astroLive: Boolean = false,
    ) {
        hostScope.launch { startIntervalSuspend(intervalSeconds, totalShots, delaySeconds, afBeforeShot, astroLive) }
    }

    private suspend fun startIntervalSuspend(
        intervalSeconds: Int,
        totalShots: Int,
        delaySeconds: Int,
        afBeforeShot: Boolean,
        astroLive: Boolean = false,
    ): CommandOutcome {
        if (driver == null) return CommandOutcome(false, "未连接相机")
        val state = _uiState.value
        if (state.intervalActive) return CommandOutcome(false, "间隔摄影已在运行中")
        if (state.bulbActive || state.movieRecording) return CommandOutcome(false, "请先停止当前 B 门或录像")
        if (focusController.isFocusStackRunning()) return CommandOutcome(false, "请先停止景深合成")

        val safeIntervalSec = intervalSeconds.coerceAtLeast(1)
        val safeTotal = totalShots.coerceAtLeast(0)
        val safeDelay = delaySeconds.coerceAtLeast(0)
        val totalLabel = if (safeTotal == 0) "∞" else "$safeTotal"

        if (astroLive) {
            astroController.beginLiveSession()
        }

        intervalJob?.cancel()
        updateWakeLockState(active = true)
        val firstShotEpoch = System.currentTimeMillis() + safeDelay * 1000L
        _uiState.update {
            it.copy(
                intervalActive = true,
                intervalCompletedShots = 0,
                intervalTotalShots = safeTotal,
                intervalSeconds = safeIntervalSec,
                intervalNextShotEpochMs = firstShotEpoch,
                intervalReconnecting = false,
                intervalReconnectDeadlineMs = null,
                intervalAstroLive = astroLive,
                statusBanner = "间隔摄影托管启动: 每 ${safeIntervalSec}s 一张，共 ${if (safeTotal == 0) "无限" else "$safeTotal"} 张" +
                    if (astroLive) "，边拍边叠加" else "",
            )
        }
        publishStateToWatch()

        intervalJob = hostScope.launch {
            var completed = 0
            var endReason: String? = null
            try {
                if (safeDelay > 0) {
                    delay(safeDelay * 1000L)
                }
                while (isActive && (safeTotal == 0 || completed < safeTotal)) {
                    val d = currentConnectedDriver() ?: awaitIntervalReconnect()
                    if (d == null) {
                        endReason = "相机 ${INTERVAL_RECONNECT_WINDOW_MS / 1000} 秒内未重新连接，间隔摄影已结束（已拍 $completed 张）"
                        break
                    }

                    val shotStart = System.currentTimeMillis()
                    val shotLabel = "间隔拍摄 ${completed + 1}/$totalLabel"
                    val response = try {
                        driverActionMutex.withLock { captureIntervalShot(d, shotLabel, afBeforeShot, astroLive) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IOException) {
                        // The cable dropped mid-shot. Treat it like a detach and retake this frame after reconnecting.
                        appendLog("Interval", "Connection lost during shot: ${e.message}", isError = true)
                        disconnectSuspend(userInitiated = false)
                        continue
                    }

                    if (!response.isOk) {
                        appendLog("Interval", "Shot failed: ${PtpConstants.ResponseCode.nameOf(response.code)}", isError = true)
                        _uiState.update {
                            it.copy(statusBanner = "间隔拍摄第 ${completed + 1} 张失败: ${PtpConstants.ResponseCode.nameOf(response.code)}")
                        }
                        if (response.code == PtpConstants.ResponseCode.STORE_FULL) {
                            endReason = "存储卡已满，间隔摄影已结束（已拍 $completed 张）"
                            break
                        }
                    } else {
                        completed++
                    }

                    val hasMore = safeTotal == 0 || completed < safeTotal
                    val nextEpoch = if (hasMore) shotStart + safeIntervalSec * 1000L else null
                    _uiState.update {
                        it.copy(
                            intervalCompletedShots = completed,
                            intervalNextShotEpochMs = nextEpoch,
                        )
                    }
                    publishStateToWatch()

                    if (!hasMore) break
                    val remainingMs = max(200L, (nextEpoch ?: 0L) - System.currentTimeMillis())
                    delay(remainingMs)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                appendLog("Interval", "Interval stopped with error: ${t.message}", isError = true)
            } finally {
                val reason = endReason
                val stillConnected = _uiState.value.connectionState == CameraConnectionState.CONNECTED
                _uiState.update {
                    it.copy(
                        intervalActive = false,
                        intervalNextShotEpochMs = null,
                        intervalReconnecting = false,
                        intervalReconnectDeadlineMs = null,
                        intervalAstroLive = false,
                        statusBanner = reason ?: "间隔摄影已结束（共拍摄 $completed 张）",
                    )
                }
                if (astroLive) {
                    astroController.endLiveSession()
                }
                updateWakeLockState()
                if (!stillConnected) {
                    CameraHostService.stop(appContext)
                }
                withContext(NonCancellable) { publishStateToWatch() }
            }
        }
        return CommandOutcome(true, "已启动手机托管间隔摄影", PtpConstants.ResponseCode.OK)
    }

    /** Takes one interval frame. Caller holds [driverActionMutex]. */
    private suspend fun captureIntervalShot(
        d: NikonZDriver,
        label: String,
        afBeforeShot: Boolean,
        astroLive: Boolean,
    ): com.nikonremote.ptp.PtpResponse {
        val autoThumb = _uiState.value.autoFetchThumb
        if (!astroLive) {
            val cap = d.captureToCard(withAf = afBeforeShot, fetchObjectHandle = autoThumb)
            val handle = cap.objectHandle
            if (cap.response.isOk && handle != null && autoThumb) {
                fetchAndPublishThumbnail(d, handle, label)
            }
            return cap.response
        }

        // Live stacking needs the NEF itself, so collect every object the shot produced (RAW+JPEG gives two).
        val cap = d.captureToCardCollectingHandles(withAf = afBeforeShot)
        if (!cap.response.isOk) return cap.response
        val raw = cap.objects.firstOrNull { it.isRaw }
        val thumbSource = cap.objects.firstOrNull { it.isJpeg } ?: raw ?: cap.objects.firstOrNull()
        if (autoThumb && thumbSource != null) {
            fetchAndPublishThumbnail(d, thumbSource.handle, label)
        }
        if (raw == null) {
            astroController.reportLiveFrameSkipped("未找到 NEF 原图：请把相机画质设为 RAW 或 RAW+JPEG")
            return cap.response
        }
        val dest = astroController.nextLiveFrameFile(raw.filename)
        val dl = d.downloadObjectToFile(raw.handle, dest, timeoutMs = 60_000)
        if (dl.response.isOk && dest.exists() && dest.length() > 0L) {
            astroController.enqueueFrame(dest)
        } else {
            dest.delete()
            astroController.reportLiveFrameSkipped("NEF 下载失败: ${PtpConstants.ResponseCode.nameOf(dl.response.code)}")
        }
        return cap.response
    }

    private fun currentConnectedDriver(): NikonZDriver? =
        driver?.takeIf { _uiState.value.connectionState == CameraConnectionState.CONNECTED }

    /**
     * Pauses the interval sequence while the camera is gone and keeps retrying for
     * [INTERVAL_RECONNECT_WINDOW_MS]. Returns the new driver, or null when the window runs out.
     */
    private suspend fun awaitIntervalReconnect(): NikonZDriver? {
        val deadline = System.currentTimeMillis() + INTERVAL_RECONNECT_WINDOW_MS
        appendLog("Interval", "Waiting up to ${INTERVAL_RECONNECT_WINDOW_MS / 1000}s for camera to reconnect", isError = true)
        _uiState.update {
            it.copy(
                intervalReconnecting = true,
                intervalReconnectDeadlineMs = deadline,
                intervalNextShotEpochMs = null,
                statusBanner = "相机连接中断，正在尝试重连…（${INTERVAL_RECONNECT_WINDOW_MS / 1000} 秒内恢复将自动继续）",
            )
        }
        updateWakeLockState(active = true)
        publishStateToWatch()
        try {
            while (System.currentTimeMillis() < deadline) {
                currentConnectedDriver()?.let { return it }
                try {
                    ensureConnectedIfPermitted()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    appendLog("Interval", "Reconnect attempt failed: ${t.message}", isError = true)
                }
                currentConnectedDriver()?.let { return it }
                delay(INTERVAL_RECONNECT_POLL_MS)
            }
            return currentConnectedDriver()
        } finally {
            val resumed = currentConnectedDriver() != null
            _uiState.update {
                it.copy(
                    intervalReconnecting = false,
                    intervalReconnectDeadlineMs = null,
                    statusBanner = if (resumed) "相机已重新连接，间隔摄影继续" else it.statusBanner,
                )
            }
            if (resumed) appendLog("Interval", "Camera reconnected, resuming interval")
        }
    }

    fun stopInterval() {
        hostScope.launch { stopIntervalSuspend() }
    }

    private suspend fun stopIntervalSuspend(): CommandOutcome {
        val wasActive = _uiState.value.intervalActive
        intervalJob?.cancel()
        intervalJob = null
        val completed = _uiState.value.intervalCompletedShots
        _uiState.update {
            it.copy(
                intervalActive = false,
                intervalNextShotEpochMs = null,
                intervalReconnecting = false,
                intervalReconnectDeadlineMs = null,
                intervalAstroLive = false,
                statusBanner = if (wasActive) "已停止间隔摄影（已拍 $completed 张）" else "当前未运行间隔摄影",
            )
        }
        updateWakeLockState()
        publishStateToWatch()
        return CommandOutcome(true, "已停止间隔摄影", PtpConstants.ResponseCode.OK)
    }

    fun setHostMode(enabled: Boolean) {
        hostScope.launch { setHostModeSuspend(enabled) }
    }

    private suspend fun setHostModeSuspend(enabled: Boolean): CommandOutcome =
        runDriverActionSuspend(if (enabled) "主机接管(1)" else "释放机身(0)") { d ->
            val resp = d.setHostMode(enabled)
            if (resp.isOk) {
                _uiState.update {
                    it.copy(
                        hostModeActive = enabled,
                        statusBanner = if (enabled) "已切入 Host Mode (机身按键可能锁定)" else "已切回 Camera Mode (机身按键释放)",
                    )
                }
                publishStateToWatch()
                CommandOutcome(true, if (enabled) "已切入主机模式" else "已切回机身模式", resp.code)
            } else {
                val msg = "切换控制模式失败: ${PtpConstants.ResponseCode.nameOf(resp.code)}"
                _uiState.update { it.copy(statusBanner = msg) }
                CommandOutcome(false, msg, resp.code)
            }
        }

    fun pollEventsOnce() {
        hostScope.launch {
            runDriverActionSuspend("轮询事件") { d ->
                val events = d.pollEvents(quietLog = false)
                val summary = if (events.isEmpty()) {
                    "无待处理事件"
                } else {
                    events.joinToString("; ") {
                        "${PtpConstants.EventCode.nameOf(it.code)}(${PtpConstants.formatHex32(it.param)})"
                    }
                }
                appendLog("EventPoll", summary)
                _uiState.update { it.copy(statusBanner = "事件轮询: $summary") }
                CommandOutcome(true, summary, PtpConstants.ResponseCode.OK)
            }
        }
    }

    fun exportDiagnosticReport() {
        hostScope.launch {
            runDriverActionSuspend("导出协议画像") { d ->
                val report = d.buildDiagnosticReport()
                val fullText = buildString {
                    append(report)
                    appendLine()
                    appendLine("--- Recent Session Logs ---")
                    _uiState.value.logs.forEach { appendLine(it) }
                }
                val safeModel = (_uiState.value.model.ifBlank { "unknown" }).replace(Regex("[^A-Za-z0-9_-]"), "_")
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val outDir = appContext.getExternalFilesDir(null) ?: appContext.filesDir
                val outFile = File(outDir, "probe_${safeModel}_$stamp.txt")
                outFile.writeText(fullText)
                appendLog("Export", "Saved report (${fullText.length} chars) -> ${outFile.absolutePath}")
                _uiState.update {
                    it.copy(
                        lastReportPath = outFile.absolutePath,
                        statusBanner = "协议画像已导出到:\n${outFile.absolutePath}",
                    )
                }
                CommandOutcome(true, "已导出报告", PtpConstants.ResponseCode.OK)
            }
        }
    }

    fun clearLogs() {
        _uiState.update { it.copy(logs = emptyList()) }
    }

    suspend fun handleRemoteCommand(cmd: RemoteCommand): CommandAck {
        appendLog("WearCmd", "Recv ${cmd::class.simpleName} (seq=${cmd.seq})")
        if (cmd is RemoteCommand.RequestSync) {
            ensureConnectedIfPermitted()
            val watches = wearPublisher.queryConnectedWatches()
            _uiState.update { it.copy(connectedWatches = watches) }
            lastCapabilities?.let { wearPublisher.publishCapabilities(it) }
            publishStateToWatch()
            val thumb = lastThumbBytes
            val meta = lastThumbMeta
            if (thumb != null && meta != null) {
                wearPublisher.publishThumbnail(thumb, meta)
            }
            return CommandAck(seq = cmd.seq, success = true, message = "已同步")
        }

        if (driver == null && !ensureConnectedIfPermitted()) {
            publishStateToWatch()
            return CommandAck(seq = cmd.seq, success = false, message = "手机未连接相机（请先插线并授权 USB）")
        }

        val outcome = when (cmd) {
            is RemoteCommand.Shutter -> capturePhotoSuspend(cmd.withAf)
            is RemoteCommand.AutoFocus -> triggerAfSuspend()
            is RemoteCommand.SetProperty -> setPropertyValueSuspend(cmd.propertyId, cmd.rawValue)
            is RemoteCommand.StartBulb -> startBulbSuspend(cmd.targetSeconds)
            is RemoteCommand.StopBulb -> stopBulbSuspend()
            is RemoteCommand.StartMovie -> startMovieSuspend()
            is RemoteCommand.StopMovie -> stopMovieSuspend()
            is RemoteCommand.StartInterval -> startIntervalSuspend(
                intervalSeconds = cmd.intervalSeconds,
                totalShots = cmd.totalShots,
                delaySeconds = cmd.delaySeconds,
                afBeforeShot = cmd.afBeforeShot,
            )
            is RemoteCommand.StopInterval -> stopIntervalSuspend()
            is RemoteCommand.SetHostMode -> setHostModeSuspend(cmd.enabled)
            is RemoteCommand.RequestSync -> CommandOutcome(true, "已同步")
        }
        return CommandAck(
            seq = cmd.seq,
            success = outcome.success,
            message = outcome.message,
            ptpResponseCode = outcome.ptpResponseCode,
        )
    }

    private fun startEventPolling() {
        eventPollingJob?.cancel()
        eventPollingJob = hostScope.launch {
            while (isActive) {
                delay(EVENT_POLL_INTERVAL_MS)
                val d = driver ?: break
                val s = _uiState.value
                if (s.connectionState != CameraConnectionState.CONNECTED ||
                    s.busyAction || s.bulbActive || s.movieRecording || s.intervalActive ||
                    focusController.isHoldingCamera()
                ) {
                    continue
                }
                val acquired = driverActionMutex.tryLock()
                if (!acquired) continue
                try {
                    val events = d.pollEvents(quietLog = true)
                    if (events.isEmpty()) continue

                    val propChanged = events.any { it.code == PtpConstants.EventCode.DEVICE_PROP_CHANGED }
                    val added = events.lastOrNull { it.code == PtpConstants.EventCode.OBJECT_ADDED }

                    if (propChanged) {
                        refreshExposureOnly(d)
                    }
                    if (added != null && _uiState.value.autoFetchThumb) {
                        fetchAndPublishThumbnail(d, added.param, "相机端拍摄回传")
                    } else if (propChanged) {
                        publishStateToWatch()
                    }
                } catch (t: Throwable) {
                    appendLog("Poll", "Event poll error: ${t.message}", isError = true)
                    if (t is java.io.IOException) {
                        hostScope.launch { disconnectSuspend(userInitiated = false) }
                        break
                    }
                } finally {
                    driverActionMutex.unlock()
                }
            }
        }
    }

    private suspend fun refreshExposureOnly(d: NikonZDriver) {
        val exposure = d.readCoreExposureState()
        val updatedCaps = lastCapabilities?.copy(properties = exposure.properties)
        if (updatedCaps != null) {
            lastCapabilities = updatedCaps
            wearPublisher.publishCapabilities(updatedCaps)
        }
        _uiState.update {
            it.copy(
                batteryPercent = exposure.batteryPercent,
                exposureMode = exposure.exposureMode,
                properties = it.withPendingKept(exposure.properties),
                applicationMode = exposure.applicationMode,
                liveViewSelector = exposure.liveViewSelector,
            )
        }
    }

    private suspend fun pollObjectAddedHandle(d: NikonZDriver): Long? {
        for (i in 0 until 20) {
            val events = d.pollEvents(quietLog = true)
            val added = events.firstOrNull { it.code == PtpConstants.EventCode.OBJECT_ADDED }
            if (added != null) return added.param
            delay(120L)
        }
        return null
    }

    private suspend fun fetchAndPublishThumbnail(d: NikonZDriver, handle: Long, prefix: String) {
        val bytes = d.getThumb(handle)
        if (bytes != null && bytes.isNotEmpty()) {
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            val props = _uiState.value.properties
            val fLabel = props[CameraPropertyId.F_NUMBER]?.currentLabel ?: ""
            val sLabel = props[CameraPropertyId.SHUTTER_SPEED]?.currentLabel ?: ""
            val isoLabel = props[CameraPropertyId.ISO]?.currentLabel ?: ""
            val summary = listOf(fLabel, sLabel, isoLabel).filter { it.isNotBlank() && it != "--" }.joinToString(" · ")
            val meta = ThumbMetadata(
                summary = summary,
                capturedAtMs = System.currentTimeMillis(),
                width = bmp?.width ?: 0,
                height = bmp?.height ?: 0,
                shutterLabel = sLabel,
                fNumberLabel = fLabel,
                isoLabel = isoLabel,
            )
            lastThumbBytes = bytes
            lastThumbMeta = meta
            _uiState.update {
                it.copy(
                    lastThumbBitmap = bmp,
                    lastThumbMeta = "Handle=${PtpConstants.formatHex32(handle)} · ${bytes.size / 1024}KB (${bmp?.width}x${bmp?.height})",
                    statusBanner = "$prefix，已回传缩略图。",
                )
            }
            wearPublisher.publishThumbnail(bytes, meta)
            publishStateToWatch()
        } else {
            _uiState.update {
                it.copy(statusBanner = "$prefix，Handle=${PtpConstants.formatHex32(handle)}，但未获取到缩略图。")
            }
            publishStateToWatch()
        }
    }

    private suspend fun runDriverActionSuspend(
        label: String,
        block: suspend (NikonZDriver) -> CommandOutcome,
    ): CommandOutcome {
        val d = driver
        if (d == null) {
            appendLog("Action", "Cannot run '$label': camera not connected", isError = true)
            return CommandOutcome(false, "未连接相机")
        }
        return driverActionMutex.withLock {
            _uiState.update { it.copy(busyAction = true) }
            try {
                block(d)
            } catch (t: Throwable) {
                Log.e(TAG, "Action '$label' failed", t)
                appendLog("Error", "$label failed: ${t.message}", isError = true)
                val msg = "$label 异常: ${t.message}"
                _uiState.update { it.copy(statusBanner = msg) }
                if (t is java.io.IOException) {
                    hostScope.launch { disconnectSuspend(userInitiated = false) }
                }
                CommandOutcome(false, msg)
            } finally {
                _uiState.update { it.copy(busyAction = false) }
            }
        }
    }

    private fun scheduleStatePublish() {
        hostScope.launch { publishStateToWatch() }
    }

    private suspend fun publishStateToWatch() {
        stateSyncMutex.withLock {
            val snapshot = buildCameraStateSnapshot()
            wearPublisher.publishState(snapshot)
            _uiState.update { it.copy(lastWatchSyncMs = snapshot.updatedAtMs) }
        }
    }

    fun buildCameraStateSnapshot(): CameraStateSnapshot {
        val s = _uiState.value
        return CameraStateSnapshot(
            connectionState = s.connectionState,
            model = s.model,
            batteryPercent = s.batteryPercent,
            exposureMode = s.exposureMode,
            hostModeActive = s.hostModeActive,
            bulbActive = s.bulbActive,
            bulbStartEpochMs = s.bulbStartEpochMs,
            bulbTargetSeconds = s.bulbTargetSeconds,
            bulbUsesNativeShutter = s.bulbUsesNativeShutter,
            movieRecording = s.movieRecording,
            movieStartEpochMs = s.movieStartEpochMs,
            intervalActive = s.intervalActive,
            intervalCompletedShots = s.intervalCompletedShots,
            intervalTotalShots = s.intervalTotalShots,
            intervalSeconds = s.intervalSeconds,
            intervalNextShotEpochMs = s.intervalNextShotEpochMs,
            propertyValues = s.properties,
            statusMessage = s.statusBanner,
            updatedAtMs = System.currentTimeMillis(),
        )
    }

    private fun updateWakeLockState(active: Boolean? = null) {
        val s = _uiState.value
        val shouldHold = active ?: (s.bulbActive || s.intervalActive || s.movieRecording || focusController.isFocusStackRunning())
        if (shouldHold) {
            val wl = wakeLock ?: powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "NikonRemote:LongTask",
            ).apply {
                setReferenceCounted(false)
                wakeLock = this
            }
            if (!wl.isHeld) {
                wl.acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        } else {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        val wl = wakeLock ?: return
        try {
            if (wl.isHeld) wl.release()
        } catch (_: Throwable) {
        }
    }

    private fun appendLogEntry(entry: PtpLogEntry) {
        appendLog(entry.tag, entry.message, entry.isError)
    }

    private fun appendLog(tag: String, message: String, isError: Boolean = false) {
        val ts = timeFormat.format(Date())
        val prefix = if (isError) "ERR" else "INF"
        val line = "$ts [$prefix/$tag] $message"
        if (isError) Log.w(TAG, line) else Log.d(TAG, line)
        _uiState.update { state ->
            val updated = (state.logs + line).takeLast(MAX_LOG_LINES)
            state.copy(logs = updated)
        }
    }

    private fun propertyDisplayName(id: CameraPropertyId): String = when (id) {
        CameraPropertyId.F_NUMBER -> "光圈"
        CameraPropertyId.SHUTTER_SPEED -> "快门"
        CameraPropertyId.ISO -> "ISO"
        CameraPropertyId.EV_BIAS -> "EV"
    }

    private fun Intent.parcelableUsbDevice(): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    private data class CommandOutcome(
        val success: Boolean,
        val message: String,
        val ptpResponseCode: Int? = null,
    )

    companion object {
        private const val TAG = "CameraHostManager"
        private const val ACTION_USB_PERMISSION = "com.nikonremote.app.USB_PERMISSION"
        private const val MAX_LOG_LINES = 200
        private const val EVENT_POLL_INTERVAL_MS = 2000L
        private const val WAKE_LOCK_TIMEOUT_MS = 4 * 60 * 60 * 1000L
        private const val PROPERTY_WRITE_DEBOUNCE_MS = 300L
        private const val INTERVAL_RECONNECT_WINDOW_MS = 30_000L
        private const val INTERVAL_RECONNECT_POLL_MS = 1_000L

        @Volatile
        private var instance: CameraHostManager? = null

        fun getInstance(context: Context): CameraHostManager =
            instance ?: synchronized(this) {
                instance ?: CameraHostManager(context.applicationContext).also { instance = it }
            }
    }
}

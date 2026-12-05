package com.nikonremote.app

import android.app.Application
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
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nikonremote.ptp.NikonQuirkProfile
import com.nikonremote.ptp.NikonZDriver
import com.nikonremote.ptp.PtpConstants
import com.nikonremote.ptp.PtpLogEntry
import com.nikonremote.ptp.PtpSession
import com.nikonremote.ptp.UsbPtpTransport
import com.nikonremote.shared.model.CameraConnectionState
import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.ExposureMode
import com.nikonremote.shared.model.PropertyState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    val applicationMode: Int? = null,
    val liveViewSelector: Int? = null,
    val hostModeActive: Boolean = false,
    val autoFetchThumb: Boolean = true,
    val lastThumbBitmap: Bitmap? = null,
    val lastThumbMeta: String = "",
    val bulbActive: Boolean = false,
    val bulbElapsedSec: Int = 0,
    val movieRecording: Boolean = false,
    val busyAction: Boolean = false,
    val lastReportPath: String? = null,
    val statusBanner: String = "请用 USB-C 数据线连接尼康 Z5 / Zf / Z8（确认机身已关闭 USB 供电且设为 MTP/PTP）。",
    val logs: List<String> = emptyList(),
)

class ProbeViewModel(application: Application) : AndroidViewModel(application) {

    private val usbManager = application.getSystemService(Context.USB_SERVICE) as UsbManager
    private val _uiState = MutableStateFlow(ProbeUiState())
    val uiState: StateFlow<ProbeUiState> = _uiState.asStateFlow()

    private var driver: NikonZDriver? = null
    private var logJob: Job? = null
    private var bulbTimerJob: Job? = null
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
        val ctx = getApplication<Application>()
        ContextCompat.registerReceiver(
            ctx,
            permissionReceiver,
            IntentFilter(ACTION_USB_PERMISSION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ContextCompat.registerReceiver(
            ctx,
            attachReceiver,
            IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            },
            ContextCompat.RECEIVER_EXPORTED,
        )
        refreshUsbDevices()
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
            val explicit = Intent(ACTION_USB_PERMISSION).setPackage(getApplication<Application>().packageName)
            val pi = PendingIntent.getBroadcast(
                getApplication(),
                0,
                explicit,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            usbManager.requestPermission(device, pi)
        }
    }

    private fun connectDevice(device: UsbDevice) {
        if (_uiState.value.connectionState == CameraConnectionState.CONNECTING) return
        viewModelScope.launch {
            disconnectInternal()
            _uiState.update {
                it.copy(
                    connectionState = CameraConnectionState.CONNECTING,
                    busyAction = true,
                    statusBanner = "正在建立 PTP 会话与探测能力...",
                )
            }
            try {
                val transport = UsbPtpTransport.open(usbManager, device)
                val session = PtpSession(transport) { entry ->
                    appendLogEntry(entry)
                }
                val newDriver = NikonZDriver(session)
                driver = newDriver

                val snap = newDriver.openAndInspect()
                val exposure = newDriver.readCoreExposureState()

                _uiState.update {
                    it.copy(
                        connectionState = CameraConnectionState.CONNECTED,
                        model = snap.deviceInfo.model,
                        serialNumber = snap.deviceInfo.serialNumber,
                        profile = snap.quirkProfile,
                        batteryPercent = exposure.batteryPercent,
                        exposureMode = exposure.exposureMode,
                        properties = exposure.properties,
                        applicationMode = exposure.applicationMode,
                        liveViewSelector = exposure.liveViewSelector,
                        busyAction = false,
                        statusBanner = snap.quirkProfile.usbPowerWarning,
                    )
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Connect failed", t)
                appendLog("Error", "Connect failed: ${t.message}", isError = true)
                disconnectInternal()
                _uiState.update {
                    it.copy(
                        connectionState = CameraConnectionState.ERROR,
                        busyAction = false,
                        statusBanner = "连接失败: ${t.message}",
                    )
                }
            }
        }
    }

    fun disconnect(userInitiated: Boolean = true) {
        viewModelScope.launch {
            disconnectInternal()
            _uiState.update {
                it.copy(
                    connectionState = CameraConnectionState.DISCONNECTED,
                    model = "",
                    serialNumber = "",
                    batteryPercent = null,
                    exposureMode = ExposureMode.UNKNOWN,
                    properties = emptyMap(),
                    applicationMode = null,
                    liveViewSelector = null,
                    hostModeActive = false,
                    bulbActive = false,
                    bulbElapsedSec = 0,
                    movieRecording = false,
                    busyAction = false,
                    statusBanner = if (userInitiated) "已断开相机连接。" else "USB 连接已断开（可能线缆松动或供电冲突）。",
                )
            }
        }
    }

    private suspend fun disconnectInternal() {
        bulbTimerJob?.cancel()
        bulbTimerJob = null
        logJob?.cancel()
        logJob = null
        val d = driver
        driver = null
        try {
            d?.close()
        } catch (_: Throwable) {
        }
    }

    fun refreshState() = runDriverAction("刷新状态") { d ->
        val exposure = d.readCoreExposureState()
        _uiState.update {
            it.copy(
                batteryPercent = exposure.batteryPercent,
                exposureMode = exposure.exposureMode,
                properties = exposure.properties,
                applicationMode = exposure.applicationMode,
                liveViewSelector = exposure.liveViewSelector,
            )
        }
    }

    fun stepProperty(propertyId: CameraPropertyId, delta: Int) = runDriverAction("修改 ${propertyId.name}") { d ->
        val prop = _uiState.value.properties[propertyId] ?: return@runDriverAction
        if (prop.options.isEmpty()) {
            appendLog("Prop", "${propertyId.name} has no enum options to step", isError = true)
            return@runDriverAction
        }
        val currentIdx = prop.options.indexOfFirst { it.rawValue == prop.currentRawValue }
        val targetIdx = if (currentIdx < 0) 0 else (currentIdx + delta).coerceIn(0, prop.options.lastIndex)
        val target = prop.options[targetIdx]
        val resp = d.setProperty(propertyId, target.rawValue)
        if (!resp.isOk) {
            val hint = if (resp.code == PtpConstants.ResponseCode.ACCESS_DENIED) {
                " (${_uiState.value.profile.readOnlyHint(propertyId)})"
            } else {
                ""
            }
            _uiState.update {
                it.copy(statusBanner = "设置 ${propertyId.name}=${target.label} 失败: ${PtpConstants.ResponseCode.nameOf(resp.code)}$hint")
            }
        } else {
            val refreshed = d.refreshProperty(propertyId)
            if (refreshed != null) {
                _uiState.update { state ->
                    state.copy(properties = state.properties + (propertyId to refreshed))
                }
            }
        }
    }

    fun triggerAf() = runDriverAction("AF 对焦") { d ->
        val resp = d.afDrive()
        _uiState.update {
            it.copy(statusBanner = "AF 对焦结果: ${PtpConstants.ResponseCode.nameOf(resp.code)} (${PtpConstants.formatHex16(resp.code)})")
        }
    }

    fun capturePhoto(withAf: Boolean) = runDriverAction(if (withAf) "拍照(带AF)" else "拍照(无AF)") { d ->
        val result = d.captureToCard(withAf = withAf, fetchObjectHandle = _uiState.value.autoFetchThumb)
        val codeName = PtpConstants.ResponseCode.nameOf(result.response.code)
        val handle = result.objectHandle
        if (result.response.isOk && handle != null && _uiState.value.autoFetchThumb) {
            val bytes = d.getThumb(handle)
            if (bytes != null && bytes.isNotEmpty()) {
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                _uiState.update {
                    it.copy(
                        lastThumbBitmap = bmp,
                        lastThumbMeta = "Handle=${PtpConstants.formatHex32(handle)} · ${bytes.size / 1024}KB (${bmp?.width}x${bmp?.height})",
                        statusBanner = "拍照完成 ($codeName)，已回传缩略图。",
                    )
                }
            } else {
                _uiState.update {
                    it.copy(statusBanner = "拍照完成 ($codeName)，Handle=${PtpConstants.formatHex32(handle)}，但未获取到缩略图。")
                }
            }
        } else {
            _uiState.update {
                it.copy(statusBanner = "拍照结果: $codeName (${PtpConstants.formatHex16(result.response.code)})")
            }
        }
    }

    fun toggleAutoFetchThumb(enabled: Boolean) {
        _uiState.update { it.copy(autoFetchThumb = enabled) }
    }

    fun startBulb() = runDriverAction("开启 B 门") { d ->
        val resp = d.startBulb()
        if (resp.isOk) {
            bulbTimerJob?.cancel()
            _uiState.update {
                it.copy(bulbActive = true, bulbElapsedSec = 0, statusBanner = "B 门已开启！请点击停止 B 门关闭快门。")
            }
            bulbTimerJob = viewModelScope.launch {
                while (isActive) {
                    delay(1000L)
                    _uiState.update { it.copy(bulbElapsedSec = it.bulbElapsedSec + 1) }
                }
            }
        } else {
            _uiState.update {
                it.copy(statusBanner = "开启 B 门失败: ${PtpConstants.ResponseCode.nameOf(resp.code)} (请确认相机在 M 档且快门为 Bulb)")
            }
        }
    }

    fun stopBulb() = runDriverAction("停止 B 门") { d ->
        bulbTimerJob?.cancel()
        bulbTimerJob = null
        val resp = d.stopBulb()
        _uiState.update {
            it.copy(
                bulbActive = false,
                statusBanner = "停止 B 门结果: ${PtpConstants.ResponseCode.nameOf(resp.code)}",
            )
        }
    }

    fun setAppMode(mode: Int) = runDriverAction("AppMode=$mode") { d ->
        val resp = d.setApplicationMode(mode)
        val exposure = d.readCoreExposureState()
        _uiState.update {
            it.copy(
                applicationMode = exposure.applicationMode,
                statusBanner = "设置 0xD1F0 AppMode=$mode -> ${PtpConstants.ResponseCode.nameOf(resp.code)}",
            )
        }
    }

    fun setLiveView(enable: Boolean) = runDriverAction(if (enable) "开启 LiveView" else "关闭 LiveView") { d ->
        val resp = if (enable) d.startLiveView() else d.endLiveView()
        _uiState.update {
            it.copy(statusBanner = "${if (enable) "Start" else "End"}LiveView -> ${PtpConstants.ResponseCode.nameOf(resp.code)}")
        }
    }

    fun startMovie() = runDriverAction("开始录像") { d ->
        val resp = d.startMovieRec()
        if (resp.isOk) {
            _uiState.update { it.copy(movieRecording = true, statusBanner = "录像已开始 (0x920A)") }
        } else {
            _uiState.update {
                it.copy(statusBanner = "开始录像失败: ${PtpConstants.ResponseCode.nameOf(resp.code)} (${PtpConstants.formatHex16(resp.code)})")
            }
        }
    }

    fun stopMovie() = runDriverAction("停止录像") { d ->
        val resp = d.stopMovieRec()
        _uiState.update {
            it.copy(
                movieRecording = false,
                statusBanner = "停止录像结果: ${PtpConstants.ResponseCode.nameOf(resp.code)}",
            )
        }
    }

    fun setHostMode(enabled: Boolean) = runDriverAction(if (enabled) "主机接管(1)" else "释放机身(0)") { d ->
        val resp = d.setHostMode(enabled)
        if (resp.isOk) {
            _uiState.update {
                it.copy(
                    hostModeActive = enabled,
                    statusBanner = if (enabled) "已切入 Host Mode (机身按键可能锁定)" else "已切回 Camera Mode (机身按键释放)",
                )
            }
        } else {
            _uiState.update {
                it.copy(statusBanner = "切换控制模式失败: ${PtpConstants.ResponseCode.nameOf(resp.code)}")
            }
        }
    }

    fun pollEventsOnce() = runDriverAction("轮询事件") { d ->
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
    }

    fun exportDiagnosticReport() = runDriverAction("导出协议画像") { d ->
        val report = d.buildDiagnosticReport()
        val fullText = buildString {
            append(report)
            appendLine()
            appendLine("--- Recent Session Logs ---")
            _uiState.value.logs.forEach { appendLine(it) }
        }
        val safeModel = (_uiState.value.model.ifBlank { "unknown" }).replace(Regex("[^A-Za-z0-9_-]"), "_")
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outDir = getApplication<Application>().getExternalFilesDir(null)
            ?: getApplication<Application>().filesDir
        val outFile = File(outDir, "probe_${safeModel}_$stamp.txt")
        outFile.writeText(fullText)
        appendLog("Export", "Saved report (${fullText.length} chars) -> ${outFile.absolutePath}")
        _uiState.update {
            it.copy(
                lastReportPath = outFile.absolutePath,
                statusBanner = "协议画像已导出到:\n${outFile.absolutePath}",
            )
        }
    }

    fun clearLogs() {
        _uiState.update { it.copy(logs = emptyList()) }
    }

    private fun runDriverAction(label: String, block: suspend (NikonZDriver) -> Unit) {
        val d = driver
        if (d == null) {
            appendLog("Action", "Cannot run '$label': camera not connected", isError = true)
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(busyAction = true) }
            try {
                block(d)
            } catch (t: Throwable) {
                Log.e(TAG, "Action '$label' failed", t)
                appendLog("Error", "$label failed: ${t.message}", isError = true)
                _uiState.update { it.copy(statusBanner = "$label 异常: ${t.message}") }
            } finally {
                _uiState.update { it.copy(busyAction = false) }
            }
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

    override fun onCleared() {
        val ctx = getApplication<Application>()
        try {
            ctx.unregisterReceiver(permissionReceiver)
        } catch (_: Throwable) {
        }
        try {
            ctx.unregisterReceiver(attachReceiver)
        } catch (_: Throwable) {
        }
        super.onCleared()
    }

    private fun Intent.parcelableUsbDevice(): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    companion object {
        private const val TAG = "NikonProbe"
        private const val ACTION_USB_PERMISSION = "com.nikonremote.app.USB_PERMISSION"
        private const val MAX_LOG_LINES = 200
    }
}

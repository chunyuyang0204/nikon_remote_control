package com.nikonremote.ptp

import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.ExposureMode
import com.nikonremote.shared.model.PropertyOption
import com.nikonremote.shared.model.PropertyState
import kotlinx.coroutines.delay
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

data class NikonSessionSnapshot(
    val deviceInfo: PtpDeviceInfo,
    val vendorPropCodes: IntArray,
    val allPropCodes: IntArray,
    val quirkProfile: NikonQuirkProfile,
)

data class CaptureResult(
    val response: PtpResponse,
    val objectHandle: Long? = null,
)

enum class FocusDriveDirection(val ptpParam: Long, val label: String) {
    INFINITY_TO_CLOSEST(1L, "拉近 (∞→近)"),
    CLOSEST_TO_INFINITY(2L, "推远 (近→∞)"),
}

data class LiveViewFrame(
    val jpegBytes: ByteArray,
    val headerSize: Int,
)

data class CapturedObject(
    val handle: Long,
    val info: PtpObjectInfo?,
) {
    val filename: String get() = info?.filename.orEmpty()
    val isJpeg: Boolean
        get() = info?.objectFormat == PtpConstants.ObjectFormat.EXIF_JPEG ||
            filename.endsWith(".jpg", ignoreCase = true) ||
            filename.endsWith(".jpeg", ignoreCase = true)
    val isRaw: Boolean
        get() = filename.endsWith(".nef", ignoreCase = true) ||
            filename.endsWith(".nrw", ignoreCase = true) ||
            filename.endsWith(".dng", ignoreCase = true) ||
            (!isJpeg && info?.objectFormat == PtpConstants.ObjectFormat.UNDEFINED)
}

data class MultiCaptureResult(
    val response: PtpResponse,
    val objects: List<CapturedObject> = emptyList(),
)

data class DownloadObjectResult(
    val response: PtpStreamedResponse,
    val file: File,
    val bytesWritten: Long,
    val elapsedMs: Long,
)

data class CoreExposureSnapshot(
    val exposureMode: ExposureMode,
    val batteryPercent: Int?,
    val properties: Map<CameraPropertyId, PropertyState>,
    val applicationMode: Int?,
    val liveViewSelector: Int?,
)

class NikonZDriver(
    val session: PtpSession,
) {
    var snapshot: NikonSessionSnapshot? = null
        private set

    private val propDescCache = LinkedHashMap<Int, PtpDevicePropDesc>()
    private var supportsNikonShutterSpeed: Boolean = false

    suspend fun openAndInspect(): NikonSessionSnapshot {
        val openResp = session.execute(PtpConstants.OpCode.OPEN_SESSION, longArrayOf(1L))
        if (!openResp.isOk && openResp.code != PtpConstants.ResponseCode.SESSION_ALREADY_OPEN) {
            throw IOException(
                "OpenSession failed: ${PtpConstants.ResponseCode.nameOf(openResp.code)} " +
                    "(${PtpConstants.formatHex16(openResp.code)})",
            )
        }

        val infoResp = session.execute(PtpConstants.OpCode.GET_DEVICE_INFO)
        if (!infoResp.isOk || infoResp.data == null) {
            throw IOException("GetDeviceInfo failed: ${PtpConstants.ResponseCode.nameOf(infoResp.code)}")
        }
        val deviceInfo = PtpDeviceInfo.parse(infoResp.data)

        val vendorProps = if (deviceInfo.supportsOperation(PtpConstants.OpCode.NIKON_GET_VENDOR_PROP_CODES)) {
            val vResp = session.execute(PtpConstants.OpCode.NIKON_GET_VENDOR_PROP_CODES)
            if (vResp.isOk && vResp.data != null) {
                PtpReader(vResp.data).readUint16Array()
            } else {
                IntArray(0)
            }
        } else {
            IntArray(0)
        }

        val merged = (deviceInfo.devicePropertiesSupported.toList() + vendorProps.toList())
            .distinct()
            .sorted()
            .toIntArray()

        supportsNikonShutterSpeed = merged.contains(PtpConstants.PropCode.NIKON_SHUTTER_SPEED) ||
            (getDevicePropDesc(PtpConstants.PropCode.NIKON_SHUTTER_SPEED) != null)

        val profile = NikonQuirkProfile.matchModel(deviceInfo.model)
        val snap = NikonSessionSnapshot(
            deviceInfo = deviceInfo,
            vendorPropCodes = vendorProps,
            allPropCodes = merged,
            quirkProfile = profile,
        )
        snapshot = snap
        session.emitLog(
            "Driver",
            "Connected ${deviceInfo.manufacturer} ${deviceInfo.model} (FW=${deviceInfo.deviceVersion}, " +
                "profile=${profile.id}, ops=${deviceInfo.operationsSupported.size}, " +
                "stdProps=${deviceInfo.devicePropertiesSupported.size}, vendorProps=${vendorProps.size})",
        )
        return snap
    }

    suspend fun getDevicePropDesc(propCode: Int, cacheResult: Boolean = true): PtpDevicePropDesc? {
        val resp = session.execute(PtpConstants.OpCode.GET_DEVICE_PROP_DESC, longArrayOf(propCode.toLong()))
        if (!resp.isOk || resp.data == null) {
            return null
        }
        val desc = PtpDevicePropDesc.parse(resp.data)
        if (cacheResult) {
            propDescCache[propCode] = desc
        }
        return desc
    }

    suspend fun setDevicePropValue(
        propCode: Int,
        dataType: Int,
        rawValue: Long,
        refreshCache: Boolean = false,
    ): PtpResponse {
        val writer = PtpWriter(16)
        writer.writeValue(dataType, rawValue)
        val resp = session.execute(
            opCode = PtpConstants.OpCode.SET_DEVICE_PROP_VALUE,
            params = longArrayOf(propCode.toLong()),
            dataOut = writer.toByteArray(),
        )
        if (resp.isOk && refreshCache) {
            getDevicePropDesc(propCode)
        }
        return resp
    }

    suspend fun refreshProperty(propertyId: CameraPropertyId): PropertyState? {
        val profile = snapshot?.quirkProfile ?: NikonQuirkProfile.GenericZ
        val code = resolvePropCodeFor(propertyId) ?: return null
        val desc = getDevicePropDesc(code) ?: return null
        return toPropertyState(propertyId, desc, profile)
    }

    suspend fun setProperty(propertyId: CameraPropertyId, rawValue: Long): PtpResponse {
        val propCode = resolvePropCodeFor(propertyId)
            ?: throw IOException("No supported PTP property code for $propertyId")
        val desc = propDescCache[propCode] ?: getDevicePropDesc(propCode)
            ?: throw IOException("Property ${PtpConstants.formatHex16(propCode)} descriptor unavailable")
        return setDevicePropValue(propCode, desc.dataType, rawValue)
    }

    suspend fun setPropertyWithRetry(
        propertyId: CameraPropertyId,
        rawValue: Long,
        maxAttempts: Int = 10,
        delayMs: Long = 150L,
    ): PtpResponse {
        var resp = setProperty(propertyId, rawValue)
        var attempts = 1
        while (
            (resp.code == PtpConstants.ResponseCode.DEVICE_BUSY ||
                resp.code == PtpConstants.ResponseCode.NIKON_CAPTURE_BUSY) &&
            attempts < maxAttempts
        ) {
            delay(delayMs)
            resp = setProperty(propertyId, rawValue)
            attempts++
        }
        return resp
    }

    suspend fun readCoreExposureState(): CoreExposureSnapshot {
        val profile = snapshot?.quirkProfile ?: NikonQuirkProfile.GenericZ

        val modeDesc = getDevicePropDesc(PtpConstants.PropCode.EXPOSURE_PROGRAM_MODE)
        val exposureMode = (modeDesc?.currentValue as? PtpPropValue.Numeric)
            ?.let { NikonFormatters.formatExposureMode(it.value) }
            ?: ExposureMode.UNKNOWN

        val batteryDesc = getDevicePropDesc(PtpConstants.PropCode.BATTERY_LEVEL)
        val battery = (batteryDesc?.currentValue as? PtpPropValue.Numeric)?.value?.toInt()

        val appModeDesc = getDevicePropDesc(PtpConstants.PropCode.NIKON_APPLICATION_MODE)
        val appMode = (appModeDesc?.currentValue as? PtpPropValue.Numeric)?.value?.toInt()

        val lvSelectorDesc = getDevicePropDesc(PtpConstants.PropCode.NIKON_LIVE_VIEW_SELECTOR)
        val lvSelector = (lvSelectorDesc?.currentValue as? PtpPropValue.Numeric)?.value?.toInt()

        val props = LinkedHashMap<CameraPropertyId, PropertyState>()
        for (propId in CameraPropertyId.entries) {
            val code = resolvePropCodeFor(propId)
            val desc = if (code != null) getDevicePropDesc(code) else null
            props[propId] = if (desc == null) {
                PropertyState(
                    propertyId = propId,
                    currentRawValue = null,
                    currentLabel = "--",
                    isWritable = false,
                    readOnlyReason = "相机未暴露该属性",
                )
            } else {
                toPropertyState(propId, desc, profile)
            }
        }

        return CoreExposureSnapshot(
            exposureMode = exposureMode,
            batteryPercent = battery,
            properties = props,
            applicationMode = appMode,
            liveViewSelector = lvSelector,
        )
    }

    suspend fun pollEvents(quietLog: Boolean = true): List<PtpEvent> {
        val resp = session.execute(PtpConstants.OpCode.NIKON_GET_EVENT, quietLog = quietLog)
        if (!resp.isOk || resp.data == null) return emptyList()
        return PtpEvent.parseNikonEvents(resp.data)
    }

    suspend fun waitDeviceReady(maxAttempts: Int = 40, delayMs: Long = 100L): PtpResponse {
        var lastResp = session.execute(PtpConstants.OpCode.NIKON_DEVICE_READY, quietLog = true)
        var attempts = 1
        while (
            (lastResp.code == PtpConstants.ResponseCode.DEVICE_BUSY ||
                lastResp.code == PtpConstants.ResponseCode.NIKON_CAPTURE_BUSY) &&
            attempts < maxAttempts
        ) {
            delay(delayMs)
            lastResp = session.execute(PtpConstants.OpCode.NIKON_DEVICE_READY, quietLog = true)
            attempts++
        }
        return lastResp
    }

    suspend fun afDrive(): PtpResponse {
        val resp = session.execute(PtpConstants.OpCode.NIKON_AF_DRIVE)
        if (resp.isOk) {
            waitDeviceReady()
        }
        return resp
    }

    suspend fun captureToCard(withAf: Boolean, fetchObjectHandle: Boolean = true): CaptureResult {
        val afParam = if (withAf) 0xFFFFFFFEL else 0xFFFFFFFFL
        val resp = session.execute(
            opCode = PtpConstants.OpCode.NIKON_INITIATE_CAPTURE_REC_IN_MEDIA,
            params = longArrayOf(afParam, 0L),
            timeoutMs = 10_000,
        )
        if (!resp.isOk) {
            return CaptureResult(resp, null)
        }
        waitDeviceReady(maxAttempts = 80, delayMs = 100L)

        var objectHandle: Long? = null
        if (fetchObjectHandle) {
            for (i in 0 until 20) {
                val events = pollEvents(quietLog = true)
                val added = events.firstOrNull { it.code == PtpConstants.EventCode.OBJECT_ADDED }
                if (added != null) {
                    objectHandle = added.param
                    session.emitLog("Event", "ObjectAdded handle=${PtpConstants.formatHex32(added.param)}")
                    break
                }
                delay(120L)
            }
        }
        return CaptureResult(resp, objectHandle)
    }

    suspend fun getThumb(objectHandle: Long): ByteArray? {
        val resp = session.execute(
            opCode = PtpConstants.OpCode.GET_THUMB,
            params = longArrayOf(objectHandle),
            timeoutMs = 10_000,
        )
        return if (resp.isOk) resp.data else null
    }

    suspend fun getStorageIds(): LongArray {
        val resp = session.execute(PtpConstants.OpCode.GET_STORAGE_IDS, timeoutMs = 5000)
        if (!resp.isOk || resp.data == null) return longArrayOf()
        return PtpReader(resp.data).readUint32Array()
    }

    suspend fun getObjectHandles(storageId: Long = 0xFFFFFFFFL): LongArray {
        val resp = session.execute(
            opCode = PtpConstants.OpCode.GET_OBJECT_HANDLES,
            params = longArrayOf(storageId, 0L, 0L),
            timeoutMs = 10_000,
        )
        if (!resp.isOk || resp.data == null) return longArrayOf()
        return PtpReader(resp.data).readUint32Array()
    }

    suspend fun getObjectInfo(objectHandle: Long): PtpObjectInfo? {
        val resp = session.execute(
            opCode = PtpConstants.OpCode.GET_OBJECT_INFO,
            params = longArrayOf(objectHandle),
            timeoutMs = 5000,
            quietLog = true,
        )
        if (!resp.isOk || resp.data == null) return null
        return PtpObjectInfo.parse(resp.data)
    }

    suspend fun downloadObjectToFile(
        objectHandle: Long,
        destFile: File,
        timeoutMs: Int = 30_000,
    ): DownloadObjectResult {
        destFile.parentFile?.mkdirs()
        val t0 = System.currentTimeMillis()
        val resp = BufferedOutputStream(FileOutputStream(destFile), 64 * 1024).use { out ->
            session.executeToStream(
                opCode = PtpConstants.OpCode.GET_OBJECT,
                params = longArrayOf(objectHandle),
                output = out,
                timeoutMs = timeoutMs,
            )
        }
        val elapsed = System.currentTimeMillis() - t0
        return DownloadObjectResult(
            response = resp,
            file = destFile,
            bytesWritten = resp.streamedBytes,
            elapsedMs = elapsed,
        )
    }

    suspend fun startBulb(): PtpResponse {
        return session.execute(
            opCode = PtpConstants.OpCode.NIKON_INITIATE_CAPTURE_REC_IN_MEDIA,
            params = longArrayOf(0xFFFFFFFFL, 0L),
            timeoutMs = 10_000,
        )
    }

    suspend fun stopBulb(): PtpResponse {
        val resp = session.execute(
            opCode = PtpConstants.OpCode.NIKON_TERMINATE_CAPTURE,
            params = longArrayOf(0L, 0L),
            timeoutMs = 10_000,
        )
        if (resp.isOk) {
            waitDeviceReady(maxAttempts = 60, delayMs = 100L)
        }
        return resp
    }

    suspend fun startLiveView(): PtpResponse {
        val resp = session.execute(PtpConstants.OpCode.NIKON_START_LIVE_VIEW)
        if (resp.isOk) waitDeviceReady()
        return resp
    }

    suspend fun endLiveView(): PtpResponse =
        session.execute(PtpConstants.OpCode.NIKON_END_LIVE_VIEW)

    suspend fun mfDrive(
        direction: FocusDriveDirection,
        steps: Int,
        waitReady: Boolean = true,
    ): PtpResponse {
        val clamped = steps.coerceIn(1, 32767)
        val resp = session.execute(
            opCode = PtpConstants.OpCode.NIKON_MF_DRIVE,
            params = longArrayOf(direction.ptpParam, clamped.toLong()),
            timeoutMs = 10_000,
        )
        if (!resp.isOk || !waitReady) {
            return resp
        }
        return waitDeviceReady(maxAttempts = 60, delayMs = 80L)
    }

    suspend fun mfDriveWithAutoLiveView(
        direction: FocusDriveDirection,
        steps: Int,
    ): PtpResponse {
        val first = mfDrive(direction, steps)
        if (first.isOk) return first
        if (first.code == PtpConstants.ResponseCode.NIKON_INVALID_STATUS ||
            first.code == PtpConstants.ResponseCode.ACCESS_DENIED ||
            first.code == PtpConstants.ResponseCode.GENERAL_ERROR
        ) {
            val lv = startLiveView()
            if (lv.isOk) {
                delay(150L)
                return mfDrive(direction, steps)
            }
        }
        return first
    }

    suspend fun getLiveViewImage(): LiveViewFrame? {
        val resp = session.execute(
            opCode = PtpConstants.OpCode.NIKON_GET_LIVE_VIEW_IMG,
            timeoutMs = 5_000,
            quietLog = true,
        )
        val data = resp.data
        if (!resp.isOk || data == null || data.size < 4) return null
        val soiIndex = findJpegSoiOffset(data) ?: return null
        return LiveViewFrame(
            jpegBytes = data.copyOfRange(soiIndex, data.size),
            headerSize = soiIndex,
        )
    }

    suspend fun captureToCardCollectingHandles(
        withAf: Boolean = false,
        settleAfterFirstMs: Long = 350L,
        maxWaitMs: Long = 4_000L,
    ): MultiCaptureResult {
        val afParam = if (withAf) 0xFFFFFFFEL else 0xFFFFFFFFL
        val resp = session.execute(
            opCode = PtpConstants.OpCode.NIKON_INITIATE_CAPTURE_REC_IN_MEDIA,
            params = longArrayOf(afParam, 0L),
            timeoutMs = 10_000,
        )
        if (!resp.isOk) {
            return MultiCaptureResult(resp)
        }
        waitDeviceReady(maxAttempts = 80, delayMs = 100L)

        val handles = LinkedHashSet<Long>()
        val startMs = System.currentTimeMillis()
        var firstFoundAtMs: Long? = null
        while (System.currentTimeMillis() - startMs < maxWaitMs) {
            val events = pollEvents(quietLog = true)
            for (evt in events) {
                if (evt.code == PtpConstants.EventCode.OBJECT_ADDED) {
                    if (handles.add(evt.param) && firstFoundAtMs == null) {
                        firstFoundAtMs = System.currentTimeMillis()
                    }
                }
            }
            if (handles.size >= 2) {
                break
            }
            val firstAt = firstFoundAtMs
            if (firstAt != null && System.currentTimeMillis() - firstAt >= settleAfterFirstMs) {
                break
            }
            delay(100L)
        }

        val objects = handles.map { h ->
            CapturedObject(handle = h, info = getObjectInfo(h))
        }
        return MultiCaptureResult(resp, objects)
    }

    private fun findJpegSoiOffset(data: ByteArray): Int? {
        for (i in 0 until data.size - 2) {
            if ((data[i].toInt() and 0xFF) == 0xFF &&
                (data[i + 1].toInt() and 0xFF) == 0xD8 &&
                (data[i + 2].toInt() and 0xFF) == 0xFF
            ) {
                return i
            }
        }
        for (i in 0 until data.size - 1) {
            if ((data[i].toInt() and 0xFF) == 0xFF &&
                (data[i + 1].toInt() and 0xFF) == 0xD8
            ) {
                return i
            }
        }
        return null
    }

    suspend fun setApplicationMode(mode: Int): PtpResponse =
        setDevicePropValue(PtpConstants.PropCode.NIKON_APPLICATION_MODE, PtpConstants.DataType.UINT8, mode.toLong())

    suspend fun startMovieRec(): PtpResponse =
        session.execute(PtpConstants.OpCode.NIKON_START_MOVIE_REC_IN_CARD)

    suspend fun stopMovieRec(): PtpResponse {
        val resp = session.execute(PtpConstants.OpCode.NIKON_END_MOVIE_REC_IN_CARD)
        if (resp.isOk) waitDeviceReady()
        return resp
    }

    suspend fun setExposureMode(mode: ExposureMode): PtpResponse {
        val rawValue = when (mode) {
            ExposureMode.M -> 0x0001L
            ExposureMode.P -> 0x0002L
            ExposureMode.A -> 0x0003L
            ExposureMode.S -> 0x0004L
            else -> throw IllegalArgumentException("Unsupported target ExposureMode: $mode")
        }
        val propCode = PtpConstants.PropCode.EXPOSURE_PROGRAM_MODE
        val desc = propDescCache[propCode] ?: getDevicePropDesc(propCode)
            ?: throw IOException("ExposureProgramMode (0x500E) descriptor unavailable")
        val resp = setDevicePropValue(propCode, desc.dataType, rawValue, refreshCache = true)
        if (resp.isOk) {
            propDescCache.remove(PtpConstants.PropCode.F_NUMBER)
            propDescCache.remove(PtpConstants.PropCode.NIKON_SHUTTER_SPEED)
            propDescCache.remove(PtpConstants.PropCode.EXPOSURE_TIME)
            propDescCache.remove(PtpConstants.PropCode.EXPOSURE_INDEX_ISO)
            propDescCache.remove(PtpConstants.PropCode.EXPOSURE_BIAS_COMPENSATION)
        }
        return resp
    }

    suspend fun setHostMode(enabled: Boolean): PtpResponse {
        val modeParam = if (enabled) 1L else 0L
        return session.execute(PtpConstants.OpCode.NIKON_CHANGE_CAMERA_MODE, longArrayOf(modeParam))
    }

    suspend fun buildDiagnosticReport(): String {
        val snap = snapshot ?: openAndInspect()
        val info = snap.deviceInfo
        val sb = StringBuilder()
        sb.appendLine("=== Nikon Z PTP Diagnostic Report ===")
        sb.appendLine("Manufacturer : ${info.manufacturer}")
        sb.appendLine("Model        : ${info.model}")
        sb.appendLine("Version      : ${info.deviceVersion}")
        sb.appendLine("Serial       : ${info.serialNumber}")
        sb.appendLine("MatchedProf  : ${snap.quirkProfile.id} (${snap.quirkProfile.displayName})")
        sb.appendLine("VendorExt    : ${info.vendorExtensionDesc} (id=${PtpConstants.formatHex32(info.vendorExtensionId)})")
        sb.appendLine()
        sb.appendLine("--- Supported Operations (${info.operationsSupported.size}) ---")
        info.operationsSupported.forEach { op ->
            sb.appendLine("  ${PtpConstants.formatHex16(op)}  ${PtpConstants.OpCode.nameOf(op)}")
        }
        sb.appendLine()
        sb.appendLine("--- Standard Properties (${info.devicePropertiesSupported.size}) ---")
        info.devicePropertiesSupported.forEach { prop ->
            sb.appendLine("  ${PtpConstants.formatHex16(prop)}  ${PtpConstants.PropCode.nameOf(prop)}")
        }
        sb.appendLine()
        sb.appendLine("--- 0x90CA Vendor Properties (${snap.vendorPropCodes.size}) ---")
        snap.vendorPropCodes.forEach { prop ->
            sb.appendLine("  ${PtpConstants.formatHex16(prop)}  ${PtpConstants.PropCode.nameOf(prop)}")
        }
        sb.appendLine()
        sb.appendLine("--- Key Property Descriptors ---")
        val dynamicLiveViewAndSystemProps = snap.allPropCodes.filter {
            it in 0xD1A0..0xD1AF || it in 0xD1F0..0xD1FF
        }
        val keyProps = (
            listOf(
                PtpConstants.PropCode.BATTERY_LEVEL,
                PtpConstants.PropCode.WHITE_BALANCE,
                PtpConstants.PropCode.F_NUMBER,
                PtpConstants.PropCode.EXPOSURE_TIME,
                PtpConstants.PropCode.EXPOSURE_PROGRAM_MODE,
                PtpConstants.PropCode.EXPOSURE_INDEX_ISO,
                PtpConstants.PropCode.EXPOSURE_BIAS_COMPENSATION,
                PtpConstants.PropCode.AUTO_ISO,
                PtpConstants.PropCode.NIKON_SHUTTER_SPEED,
                PtpConstants.PropCode.NIKON_MOVIE_F_NUMBER,
                PtpConstants.PropCode.NIKON_MOVIE_ISO,
                PtpConstants.PropCode.NIKON_LIVE_VIEW_SELECTOR,
                PtpConstants.PropCode.NIKON_MOVIE_SHUTTER_SPEED,
                PtpConstants.PropCode.NIKON_APPLICATION_MODE,
                PtpConstants.PropCode.NIKON_RECORDING_MEDIA,
            ) + dynamicLiveViewAndSystemProps
        ).distinct()
        for (prop in keyProps) {
            val desc = try {
                getDevicePropDesc(prop, cacheResult = true)
            } catch (t: Throwable) {
                sb.appendLine("  ${PtpConstants.formatHex16(prop)} (${PtpConstants.PropCode.nameOf(prop)}): <parse error: ${t.message}>")
                continue
            }
            if (desc == null) {
                sb.appendLine("  ${PtpConstants.formatHex16(prop)} (${PtpConstants.PropCode.nameOf(prop)}): <unavailable>")
            } else {
                val curFormatted = NikonFormatters.formatPropValue(prop, desc.currentValue)
                val rawStr = when (val v = desc.currentValue) {
                    is PtpPropValue.Numeric -> "${v.value} (${PtpConstants.formatHex32(v.value)})"
                    is PtpPropValue.Text -> "\"${v.value}\""
                }
                val formDesc = when (val f = desc.form) {
                    is PtpPropForm.None -> "None"
                    is PtpPropForm.Range -> "Range(min=${f.min}, max=${f.max}, step=${f.step})"
                    is PtpPropForm.Enum -> {
                        val preview = f.values.joinToString(", ") { NikonFormatters.formatPropValue(prop, it) }
                        "Enum(${f.values.size}): [$preview]"
                    }
                }
                sb.appendLine(
                    "  ${PtpConstants.formatHex16(prop)} (${PtpConstants.PropCode.nameOf(prop)}): " +
                        "type=${PtpConstants.formatHex16(desc.dataType)} " +
                        "rw=${if (desc.isWritable) "RW" else "RO"} " +
                        "cur=$curFormatted [raw=$rawStr] " +
                        "form=$formDesc",
                )
            }
        }
        return sb.toString()
    }

    suspend fun close() {
        try {
            if (snapshot != null) {
                session.execute(PtpConstants.OpCode.CLOSE_SESSION, timeoutMs = 1500)
            }
        } catch (_: Throwable) {
        } finally {
            session.close()
        }
    }

    private fun resolvePropCodeFor(propertyId: CameraPropertyId): Int? {
        val snap = snapshot
        return when (propertyId) {
            CameraPropertyId.F_NUMBER -> PtpConstants.PropCode.F_NUMBER
            CameraPropertyId.SHUTTER_SPEED -> {
                if (snapshot == null || supportsNikonShutterSpeed) {
                    PtpConstants.PropCode.NIKON_SHUTTER_SPEED
                } else {
                    PtpConstants.PropCode.EXPOSURE_TIME
                }
            }
            CameraPropertyId.ISO -> PtpConstants.PropCode.EXPOSURE_INDEX_ISO
            CameraPropertyId.EV_BIAS -> PtpConstants.PropCode.EXPOSURE_BIAS_COMPENSATION
        }
    }

    private fun toPropertyState(
        propertyId: CameraPropertyId,
        desc: PtpDevicePropDesc,
        profile: NikonQuirkProfile,
    ): PropertyState {
        val currentNumeric = (desc.currentValue as? PtpPropValue.Numeric)?.value
        val currentLabel = NikonFormatters.formatPropValue(desc.propertyCode, desc.currentValue)
        val options = when (val form = desc.form) {
            is PtpPropForm.Enum -> form.values.mapNotNull { value ->
                (value as? PtpPropValue.Numeric)?.let {
                    PropertyOption(
                        rawValue = it.value,
                        label = NikonFormatters.formatPropValue(desc.propertyCode, it),
                    )
                }
            }
            else -> emptyList()
        }
        return PropertyState(
            propertyId = propertyId,
            currentRawValue = currentNumeric,
            currentLabel = currentLabel,
            isWritable = desc.isWritable,
            readOnlyReason = if (desc.isWritable) null else profile.readOnlyHint(propertyId),
            options = options,
        )
    }
}

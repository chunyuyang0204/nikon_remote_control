package com.nikonremote.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.usb.UsbManager
import android.os.Debug
import android.util.Log
import com.nikonremote.astro.AstroStackerSession
import com.nikonremote.astro.DemosaicMode
import com.nikonremote.astro.StackConfig
import com.nikonremote.ptp.NikonFormatters
import com.nikonremote.ptp.NikonZDriver
import com.nikonremote.ptp.PtpConstants
import com.nikonremote.ptp.PtpPropValue
import com.nikonremote.ptp.PtpSession
import com.nikonremote.ptp.UsbPtpTransport
import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.ExposureMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

class DebugProbeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val cmd = intent.getStringExtra("cmd") ?: "dump"
        val forceCapture = intent.getBooleanExtra("capture", false)
        val pending = goAsync()
        val appContext = context.applicationContext

        scope.launch {
            val outLines = mutableListOf<String>()
            fun log(msg: String) {
                Log.i(TAG, msg)
                outLines.add(msg)
            }

            try {
                mutex.withLock {
                    log("=== DebugProbe cmd=$cmd ===")
                    val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
                    val devices = usbManager.deviceList.values
                    val device = devices.firstOrNull { it.vendorId == PtpConstants.NIKON_USB_VENDOR_ID }
                        ?: devices.firstOrNull()

                    if (device == null) {
                        log("ERROR: No USB device attached")
                        writeOut(appContext, cmd, outLines)
                        return@withLock
                    }
                    val hasPerm = usbManager.hasPermission(device)
                    log("USB device=${device.productName} vid=${PtpConstants.formatHex16(device.vendorId)} pid=${PtpConstants.formatHex16(device.productId)} hasPermission=$hasPerm")
                    if (!hasPerm) {
                        log("ERROR: Missing USB permission")
                        writeOut(appContext, cmd, outLines)
                        return@withLock
                    }

                    val transport = UsbPtpTransport.open(usbManager, device)
                    val session = PtpSession(transport) { entry ->
                        log("[${if (entry.isError) "ERR" else "INF"}/${entry.tag}] ${entry.message}")
                    }
                    val driver = NikonZDriver(session)
                    try {
                        val snap = driver.openAndInspect()
                        log("Model=${snap.deviceInfo.model}, FW=${snap.deviceInfo.deviceVersion}, Profile=${snap.quirkProfile.id}")

                        when (cmd) {
                            "dump" -> runDump(appContext, driver, ::log)
                            "exposure" -> runExposure(driver, ::log)
                            "host_mode" -> runHostMode(driver, ::log)
                            "af" -> runAf(driver, ::log)
                            "capture" -> runCapture(appContext, driver, ::log)
                            "bulb" -> runBulb(driver, ::log)
                            "movie_probe" -> runMovieProbe(driver, snap.allPropCodes, ::log)
                            "astro_probe" -> runAstroProbe(appContext, driver, forceCapture, ::log) { writeOut(appContext, cmd, outLines) }
                            else -> log("ERROR: Unknown cmd '$cmd'")
                        }
                        log("=== DONE cmd=$cmd ===")
                    } finally {
                        driver.close()
                    }
                    writeOut(appContext, cmd, outLines)
                }
            } catch (t: Throwable) {
                log("FATAL: ${t.javaClass.simpleName}: ${t.message}")
                Log.e(TAG, "DebugProbe failed", t)
                writeOut(appContext, cmd, outLines)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun runDump(context: Context, driver: NikonZDriver, log: (String) -> Unit) {
        val report = driver.buildDiagnosticReport()
        val rawModel = driver.snapshot?.deviceInfo?.model ?: "unknown"
        val safeModel = rawModel.trim().replace(Regex("[^A-Za-z0-9_-]+"), "_")
        val outDir = context.getExternalFilesDir(null) ?: context.filesDir
        val file = File(outDir, "probe_${safeModel}_report.txt")
        file.writeText(report)
        log("Saved full diagnostic report (${report.length} chars) -> ${file.absolutePath}")
    }

    private suspend fun runExposure(driver: NikonZDriver, log: (String) -> Unit) {
        val state = driver.readCoreExposureState()
        log("Mode=${state.exposureMode}, Battery=${state.batteryPercent}%, AppMode=${state.applicationMode}, LV=${state.liveViewSelector}")
        state.properties.forEach { (id, prop) ->
            log("  $id: val=${prop.currentLabel} (raw=${prop.currentRawValue}), writable=${prop.isWritable}, options=${prop.options.size}, hint=${prop.readOnlyReason}")
        }

        val targetProp = listOf(
            CameraPropertyId.ISO,
            CameraPropertyId.F_NUMBER,
            CameraPropertyId.SHUTTER_SPEED,
            CameraPropertyId.EV_BIAS,
        ).firstNotNullOfOrNull { id ->
            state.properties[id]?.takeIf { it.isWritable && it.options.size >= 2 && it.currentRawValue != null }
        }

        if (targetProp == null) {
            log("No writable property with >=2 options to round-trip test")
            return
        }

        val curIdx = targetProp.options.indexOfFirst { it.rawValue == targetProp.currentRawValue }
        val nextIdx = if (curIdx + 1 < targetProp.options.size) curIdx + 1 else curIdx - 1
        val origOpt = targetProp.options[curIdx]
        val nextOpt = targetProp.options[nextIdx]

        val t0 = System.currentTimeMillis()
        val setResp = driver.setProperty(targetProp.propertyId, nextOpt.rawValue)
        val refreshed = if (setResp.isOk) driver.refreshProperty(targetProp.propertyId) else null
        val elapsed = System.currentTimeMillis() - t0
        log("Step ${targetProp.propertyId} ${origOpt.label} -> ${nextOpt.label}: resp=${PtpConstants.ResponseCode.nameOf(setResp.code)}, refreshed=${refreshed?.currentLabel}, elapsed=${elapsed}ms")

        val restoreResp = driver.setProperty(targetProp.propertyId, origOpt.rawValue)
        val restored = if (restoreResp.isOk) driver.refreshProperty(targetProp.propertyId) else null
        log("Restore ${targetProp.propertyId} -> ${origOpt.label}: resp=${PtpConstants.ResponseCode.nameOf(restoreResp.code)}, current=${restored?.currentLabel}")
    }

    private suspend fun runHostMode(driver: NikonZDriver, log: (String) -> Unit) {
        val r1 = driver.setHostMode(true)
        log("ChangeCameraMode(1/Host) -> ${PtpConstants.ResponseCode.nameOf(r1.code)} (${PtpConstants.formatHex16(r1.code)})")
        val batHost = driver.getDevicePropDesc(PtpConstants.PropCode.BATTERY_LEVEL)
        val modeHost = driver.getDevicePropDesc(PtpConstants.PropCode.EXPOSURE_PROGRAM_MODE)
        log(
            "In HostMode: Battery=${batHost?.currentValue}, " +
                "0x500E(ExposureMode)=${modeHost?.currentValue} rw=${modeHost?.isWritable}",
        )

        val r0 = driver.setHostMode(false)
        log("ChangeCameraMode(0/Camera) -> ${PtpConstants.ResponseCode.nameOf(r0.code)} (${PtpConstants.formatHex16(r0.code)})")
        val batCam = driver.getDevicePropDesc(PtpConstants.PropCode.BATTERY_LEVEL)
        val modeCam = driver.getDevicePropDesc(PtpConstants.PropCode.EXPOSURE_PROGRAM_MODE)
        log(
            "In CameraMode: Battery=${batCam?.currentValue}, " +
                "0x500E(ExposureMode)=${modeCam?.currentValue} rw=${modeCam?.isWritable}",
        )
    }

    private suspend fun runAf(driver: NikonZDriver, log: (String) -> Unit) {
        val resp = driver.afDrive()
        log("AfDrive(0x90C1) -> ${PtpConstants.ResponseCode.nameOf(resp.code)} (${PtpConstants.formatHex16(resp.code)})")
    }

    private suspend fun runCapture(context: Context, driver: NikonZDriver, log: (String) -> Unit) {
        val t0 = System.currentTimeMillis()
        val res = driver.captureToCard(withAf = false, fetchObjectHandle = true)
        val capMs = System.currentTimeMillis() - t0
        log("CaptureToCard(withAf=false) -> ${PtpConstants.ResponseCode.nameOf(res.response.code)} (${PtpConstants.formatHex16(res.response.code)}), handle=${res.objectHandle?.let { PtpConstants.formatHex32(it) }}, elapsed=${capMs}ms")

        val handle = res.objectHandle
        if (res.response.isOk && handle != null) {
            val tThumb = System.currentTimeMillis()
            val bytes = driver.getThumb(handle)
            val thumbMs = System.currentTimeMillis() - tThumb
            if (bytes != null && bytes.isNotEmpty()) {
                val isJpeg = bytes.size >= 2 && (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xD8
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                val outDir = context.getExternalFilesDir(null) ?: context.filesDir
                val thumbFile = File(outDir, "debug_thumb.jpg")
                thumbFile.writeBytes(bytes)
                log("GetThumb(0x100A) -> ${bytes.size}B, isJpeg=$isJpeg, decoded=${bmp?.width}x${bmp?.height}, elapsed=${thumbMs}ms, file=${thumbFile.absolutePath}")
            } else {
                log("GetThumb(0x100A) returned null/empty")
            }
        }
    }

    private suspend fun runBulb(driver: NikonZDriver, log: (String) -> Unit) {
        var state = driver.readCoreExposureState()
        var shutterProp = state.properties[CameraPropertyId.SHUTTER_SPEED]
        log("Bulb pre-check: mode=${state.exposureMode}, shutter=${shutterProp?.currentLabel} (raw=${shutterProp?.currentRawValue?.let { PtpConstants.formatHex32(it) }})")

        var origMode: ExposureMode? = null
        try {
            if (state.exposureMode != ExposureMode.M) {
                val modeDesc = driver.getDevicePropDesc(PtpConstants.PropCode.EXPOSURE_PROGRAM_MODE)
                if (modeDesc?.isWritable == true) {
                    origMode = state.exposureMode
                    val switchResp = driver.setExposureMode(ExposureMode.M)
                    log("Remote switch ${state.exposureMode} -> M: ${PtpConstants.ResponseCode.nameOf(switchResp.code)} (${PtpConstants.formatHex16(switchResp.code)})")
                    if (!switchResp.isOk) return
                    state = driver.readCoreExposureState()
                    shutterProp = state.properties[CameraPropertyId.SHUTTER_SPEED]
                    val tail = shutterProp?.options?.takeLast(12)?.joinToString(", ") { it.label } ?: ""
                    log("M-mode shutter options (${shutterProp?.options?.size ?: 0}): tail=[$tail]")
                } else {
                    log("SKIP Bulb: camera is in ${state.exposureMode} and 0x500E is read-only")
                    return
                }
            }

            val origRaw = shutterProp?.currentRawValue
            val hasBulbOption = shutterProp?.options?.any { it.rawValue == NikonFormatters.NIKON_SHUTTER_BULB } == true
            if (!hasBulbOption) {
                log("SKIP Bulb: 0xFFFFFFFF not present in 0xD100 options (count=${shutterProp?.options?.size})")
                return
            }

            var changedShutter = false
            try {
                if (origRaw != NikonFormatters.NIKON_SHUTTER_BULB) {
                    val setBulb = driver.setProperty(CameraPropertyId.SHUTTER_SPEED, NikonFormatters.NIKON_SHUTTER_BULB)
                    log("Set shutter=Bulb -> ${PtpConstants.ResponseCode.nameOf(setBulb.code)}")
                    if (!setBulb.isOk) return
                    changedShutter = true
                }

                val startResp = driver.startBulb()
                log("StartBulb(0x9207) -> ${PtpConstants.ResponseCode.nameOf(startResp.code)} (${PtpConstants.formatHex16(startResp.code)})")
                if (startResp.isOk) {
                    try {
                        delay(1500L)
                    } finally {
                        val stopResp = driver.stopBulb()
                        log("StopBulb(0x920C) -> ${PtpConstants.ResponseCode.nameOf(stopResp.code)} (${PtpConstants.formatHex16(stopResp.code)})")
                    }
                    var bulbHandle: Long? = null
                    for (i in 0 until 20) {
                        val events = driver.pollEvents(quietLog = true)
                        val added = events.firstOrNull { it.code == PtpConstants.EventCode.OBJECT_ADDED }
                        if (added != null) {
                            bulbHandle = added.param
                            break
                        }
                        delay(120L)
                    }
                    if (bulbHandle != null) {
                        val thumb = driver.getThumb(bulbHandle)
                        log("Bulb ObjectAdded=${PtpConstants.formatHex32(bulbHandle)}, thumbBytes=${thumb?.size ?: 0}")
                    } else {
                        log("Bulb ObjectAdded not observed within poll window")
                    }
                }
            } finally {
                if (changedShutter && origRaw != null) {
                    val restore = driver.setPropertyWithRetry(CameraPropertyId.SHUTTER_SPEED, origRaw)
                    log("Restored shutter=${NikonFormatters.formatNikonShutterSpeed(origRaw)} -> ${PtpConstants.ResponseCode.nameOf(restore.code)}")
                }
            }
        } finally {
            if (origMode != null && origMode != ExposureMode.UNKNOWN && origMode != ExposureMode.AUTO) {
                val restoreMode = driver.setExposureMode(origMode)
                log("Restored ExposureMode -> $origMode: ${PtpConstants.ResponseCode.nameOf(restoreMode.code)}")
            }
        }
    }

    private suspend fun runMovieProbe(driver: NikonZDriver, allPropCodes: IntArray, log: (String) -> Unit) {
        val interesting = allPropCodes.filter { it in 0xD1A0..0xD1AF || it in 0xD1F0..0xD1FF }
        log("D1A0..D1AF & D1F0..D1FF supported (${interesting.size}): ${interesting.joinToString { PtpConstants.formatHex16(it) }}")
        for (code in interesting) {
            try {
                val desc = driver.getDevicePropDesc(code, cacheResult = false)
                val v = desc?.currentValue
                val valStr = when (v) {
                    is PtpPropValue.Numeric -> "${v.value} (${PtpConstants.formatHex32(v.value)})"
                    is PtpPropValue.Text -> "\"${v.value}\""
                    null -> "<null>"
                }
                log("  ${PtpConstants.formatHex16(code)} (${PtpConstants.PropCode.nameOf(code)}): rw=${desc?.isWritable}, cur=$valStr")
            } catch (t: Throwable) {
                log("  ${PtpConstants.formatHex16(code)}: parseErr=${t.message}")
            }
        }

        val origAppMode = (driver.getDevicePropDesc(PtpConstants.PropCode.NIKON_APPLICATION_MODE)?.currentValue as? PtpPropValue.Numeric)?.value?.toInt()
        val rDirect = driver.startMovieRec()
        log("Direct StartMovieRec(0x920A) -> ${PtpConstants.ResponseCode.nameOf(rDirect.code)} (${PtpConstants.formatHex16(rDirect.code)})")
        if (rDirect.isOk) {
            delay(1500L)
            val rStop = driver.stopMovieRec()
            log("EndMovieRec(0x920B) -> ${PtpConstants.ResponseCode.nameOf(rStop.code)} (${PtpConstants.formatHex16(rStop.code)})")
            return
        }

        var appModeChanged = false
        var lvStarted = false
        try {
            if (origAppMode != 1) {
                val rApp = driver.setApplicationMode(1)
                log("Set AppMode(0xD1F0)=1 -> ${PtpConstants.ResponseCode.nameOf(rApp.code)} (${PtpConstants.formatHex16(rApp.code)})")
                if (rApp.isOk) appModeChanged = true
            }
            val rLv = driver.startLiveView()
            log("StartLiveView(0x9201) -> ${PtpConstants.ResponseCode.nameOf(rLv.code)} (${PtpConstants.formatHex16(rLv.code)})")
            if (rLv.isOk) lvStarted = true

            val rAfter = driver.startMovieRec()
            log("StartMovieRec(0x920A) after AppMode+LV -> ${PtpConstants.ResponseCode.nameOf(rAfter.code)} (${PtpConstants.formatHex16(rAfter.code)})")
            if (rAfter.isOk) {
                delay(1500L)
                val rStop = driver.stopMovieRec()
                log("EndMovieRec(0x920B) -> ${PtpConstants.ResponseCode.nameOf(rStop.code)} (${PtpConstants.formatHex16(rStop.code)})")
            }
        } finally {
            if (lvStarted) {
                val rEndLv = driver.endLiveView()
                log("Cleanup EndLiveView(0x9202) -> ${PtpConstants.ResponseCode.nameOf(rEndLv.code)}")
            }
            if (appModeChanged && origAppMode != null) {
                val rRestoreApp = driver.setApplicationMode(origAppMode)
                log("Cleanup Restore AppMode=$origAppMode -> ${PtpConstants.ResponseCode.nameOf(rRestoreApp.code)}")
            }
        }
    }

    private suspend fun runAstroProbe(
        context: Context,
        driver: NikonZDriver,
        forceCapture: Boolean,
        log: (String) -> Unit,
        flush: () -> Unit,
    ) {
        log("LibRaw version=${AstroStackerSession.libRawVersion()}")
        val state = driver.readCoreExposureState()
        log(
            "Exposure: mode=${state.exposureMode}, battery=${state.batteryPercent}%, " +
                "shutter=${state.properties[CameraPropertyId.SHUTTER_SPEED]?.currentLabel}, " +
                "f=${state.properties[CameraPropertyId.F_NUMBER]?.currentLabel}, " +
                "iso=${state.properties[CameraPropertyId.ISO]?.currentLabel}",
        )
        val storageIds = driver.getStorageIds()
        log("StorageIDs(${storageIds.size})=${storageIds.joinToString { PtpConstants.formatHex32(it) }}")
        flush()

        var targetHandle: Long? = null
        var targetName = ""
        if (!forceCapture) {
            val handles = driver.getObjectHandles()
            log("ObjectHandles total=${handles.size}")
            val recent = handles.takeLast(20).reversed()
            for ((idx, h) in recent.withIndex()) {
                val info = driver.getObjectInfo(h) ?: continue
                if (idx < 6 || info.isNef) {
                    log(
                        "  Obj[${PtpConstants.formatHex32(h)}] ${info.filename} " +
                            "fmt=${PtpConstants.formatHex16(info.objectFormat)} " +
                            "size=${info.compressedSize}B ${info.imagePixWidth}x${info.imagePixHeight} isNef=${info.isNef}",
                    )
                }
                if (info.isNef && targetHandle == null) {
                    targetHandle = h
                    targetName = info.filename
                }
            }
        }

        if (targetHandle == null) {
            log("No existing NEF selected (forceCapture=$forceCapture); triggering test capture...")
            flush()
            val cap = driver.captureToCard(withAf = false, fetchObjectHandle = true)
            log(
                "CaptureToCard -> ${PtpConstants.ResponseCode.nameOf(cap.response.code)}, " +
                    "eventHandle=${cap.objectHandle?.let { PtpConstants.formatHex32(it) }}",
            )
            if (!cap.response.isOk) return

            val handlesAfter = driver.getObjectHandles()
            for (h in handlesAfter.takeLast(4).reversed()) {
                val info = driver.getObjectInfo(h) ?: continue
                log("  PostCapture Obj[${PtpConstants.formatHex32(h)}] ${info.filename} fmt=${PtpConstants.formatHex16(info.objectFormat)} size=${info.compressedSize}B isNef=${info.isNef}")
                if (info.isNef && targetHandle == null) {
                    targetHandle = h
                    targetName = info.filename
                }
            }
            val capHandle = cap.objectHandle
            if (targetHandle == null && capHandle != null) {
                targetHandle = capHandle
                targetName = driver.getObjectInfo(capHandle)?.filename ?: "captured.bin"
            }
        }

        val chosenHandle = targetHandle
        if (chosenHandle == null) {
            log("ERROR: Could not locate any object handle on Z5")
            return
        }

        val outDir = context.getExternalFilesDir(null) ?: context.filesDir
        val nefFile = File(outDir, "debug_z5.nef")
        val dl = driver.downloadObjectToFile(chosenHandle, nefFile, timeoutMs = 45_000)
        val mb = dl.bytesWritten / (1024.0 * 1024.0)
        val mbps = mb / (dl.elapsedMs.coerceAtLeast(1L) / 1000.0)
        log(
            "GetObject(${PtpConstants.formatHex32(chosenHandle)} $targetName) -> " +
                "${PtpConstants.ResponseCode.nameOf(dl.response.code)}, " +
                "${"%.2f".format(mb)} MB in ${dl.elapsedMs}ms (${"%.1f".format(mbps)} MB/s)",
        )
        flush()

        if (!dl.response.isOk || !nefFile.exists() || nefFile.length() == 0L) {
            log("ERROR: Download failed or empty file")
            return
        }

        val inspect = AstroStackerSession.inspectRawFile(nefFile.absolutePath)
        log(
            "LibRaw inspect: ok=${inspect.success}, ${inspect.width}x${inspect.height}, " +
                "bayer=${inspect.bayerPattern}, white=${inspect.whiteLevel}, " +
                "iso=${inspect.iso}, shutter=${inspect.shutterSec}s, " +
                "model='${inspect.cameraModel}', decodeMs=${inspect.decodeMs}ms, err='${inspect.error}'",
        )
        flush()
        if (!inspect.success) return

        benchmarkStackMode(
            mode = DemosaicMode.SUPERPIXEL_BIN2,
            nefFile = nefFile,
            outDir = outDir,
            savePreviewJpeg = false,
            log = log,
            flush = flush,
        )
        benchmarkStackMode(
            mode = DemosaicMode.MALVAR_MHC,
            nefFile = nefFile,
            outDir = outDir,
            savePreviewJpeg = true,
            log = log,
            flush = flush,
        )
    }

    private suspend fun benchmarkStackMode(
        mode: DemosaicMode,
        nefFile: File,
        outDir: File,
        savePreviewJpeg: Boolean,
        log: (String) -> Unit,
        flush: () -> Unit,
    ) {
        val label = mode.name
        val nativeBeforeMb = Debug.getNativeHeapAllocatedSize() / (1024.0 * 1024.0)
        // Strict astro detection first
        AstroStackerSession(StackConfig(demosaicMode = mode)).use { strictSession ->
            val t0 = System.currentTimeMillis()
            val res = strictSession.addLightFile(nefFile.absolutePath)
            val addMs = System.currentTimeMillis() - t0
            log(
                "[$label strict] addLight=${addMs}ms accepted=${res.accepted} " +
                    "stars=${res.starCount} fwhm=${"%.2f".format(res.medianFwhm)} " +
                    "ecc=${"%.2f".format(res.medianEccentricity)} msg='${res.message}'",
            )
            if (res.accepted) {
                runPreviewAndExport(strictSession, label, outDir, savePreviewJpeg, nativeBeforeMb, log)
                flush()
                return
            }
        }

        // Permissive reference pass if frame has <8 stars (e.g. indoor test shot)
        AstroStackerSession(
            StackConfig(
                demosaicMode = mode,
                minStars = 0,
                maxFwhm = 99.0f,
                maxEccentricity = 1.0f,
            ),
        ).use { session ->
            val t0 = System.currentTimeMillis()
            val res = session.addLightFile(nefFile.absolutePath)
            val addMs = System.currentTimeMillis() - t0
            log("[$label bench] addLight=${addMs}ms accepted=${res.accepted} stars=${res.starCount}")
            if (res.accepted) {
                runPreviewAndExport(session, label, outDir, savePreviewJpeg, nativeBeforeMb, log)
            }
        }
        flush()
    }

    private suspend fun runPreviewAndExport(
        session: AstroStackerSession,
        label: String,
        outDir: File,
        savePreviewJpeg: Boolean,
        nativeBeforeMb: Double,
        log: (String) -> Unit,
    ) {
        val tPrev = System.currentTimeMillis()
        val bmp = session.renderLivePreview(maxEdge = 1600)
        val prevMs = System.currentTimeMillis() - tPrev
        if (bmp != null && savePreviewJpeg) {
            val jpg = File(outDir, "debug_preview_mhc.jpg")
            jpg.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            log("[$label] preview=${bmp.width}x${bmp.height} in ${prevMs}ms -> ${jpg.absolutePath} (${jpg.length() / 1024}KB)")
        } else {
            log("[$label] preview=${bmp?.width}x${bmp?.height} in ${prevMs}ms")
        }
        bmp?.recycle()

        val fitsFile = File(outDir, "debug_${label.lowercase()}.fits")
        val tiffFile = if (savePreviewJpeg) File(outDir, "debug_${label.lowercase()}.tif") else null
        val tExp = System.currentTimeMillis()
        val summary = session.finalizeAndExport(
            outFitsPath = fitsFile.absolutePath,
            outTiffPath = tiffFile?.absolutePath ?: "",
            stretchTiff = true,
        )
        val expMs = System.currentTimeMillis() - tExp
        val nativePeakMb = Debug.getNativeHeapAllocatedSize() / (1024.0 * 1024.0)
        log(
            "[$label] export=${expMs}ms ok=${summary.success} out=${summary.width}x${summary.height} " +
                "fits=${fitsFile.length() / (1024 * 1024)}MB " +
                "tiff=${(tiffFile?.length() ?: 0L) / (1024 * 1024)}MB " +
                "nativeHeap=${"%.1f".format(nativeBeforeMb)}->${"%.1f".format(nativePeakMb)}MB",
        )
        fitsFile.delete()
        tiffFile?.delete()
    }

    private fun writeOut(context: Context, cmd: String, lines: List<String>) {
        val outDir = context.getExternalFilesDir(null) ?: context.filesDir
        File(outDir, "debug_$cmd.txt").writeText(lines.joinToString("\n") + "\n")
    }

    companion object {
        private const val TAG = "NikonDebugProbe"
        private const val ACTION = "com.nikonremote.app.DEBUG_PROBE"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val mutex = Mutex()
    }
}

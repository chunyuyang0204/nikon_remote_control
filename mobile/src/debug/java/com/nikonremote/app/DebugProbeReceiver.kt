package com.nikonremote.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.hardware.usb.UsbManager
import android.util.Log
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
        val outDir = context.getExternalFilesDir(null) ?: context.filesDir
        val file = File(outDir, "probe_z5_report.txt")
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
        log("Battery in HostMode: ${batHost?.currentValue}")

        val r0 = driver.setHostMode(false)
        log("ChangeCameraMode(0/Camera) -> ${PtpConstants.ResponseCode.nameOf(r0.code)} (${PtpConstants.formatHex16(r0.code)})")
        val batCam = driver.getDevicePropDesc(PtpConstants.PropCode.BATTERY_LEVEL)
        log("Battery in CameraMode: ${batCam?.currentValue}")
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
        val state = driver.readCoreExposureState()
        val shutterProp = state.properties[CameraPropertyId.SHUTTER_SPEED]
        log("Bulb pre-check: mode=${state.exposureMode}, shutter=${shutterProp?.currentLabel} (raw=${shutterProp?.currentRawValue?.let { PtpConstants.formatHex32(it) }})")
        if (state.exposureMode != ExposureMode.M) {
            log("SKIP Bulb: camera is in ${state.exposureMode}, must be in M mode")
            return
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
            }
        } finally {
            if (changedShutter && origRaw != null) {
                val restore = driver.setProperty(CameraPropertyId.SHUTTER_SPEED, origRaw)
                log("Restored shutter=${NikonFormatters.formatNikonShutterSpeed(origRaw)} -> ${PtpConstants.ResponseCode.nameOf(restore.code)}")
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

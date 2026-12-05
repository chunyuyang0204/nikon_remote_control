package com.nikonremote.app.focus

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import android.provider.MediaStore
import com.nikonremote.focus.FocusStackConfig
import com.nikonremote.focus.FocusStackerSession
import com.nikonremote.focus.FocusViewMode
import com.nikonremote.ptp.FocusDriveDirection
import com.nikonremote.ptp.NikonZDriver
import com.nikonremote.ptp.PtpConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class FocusStackController(
    private val appContext: Context,
    private val hostScope: CoroutineScope,
    private val currentDriver: () -> NikonZDriver?,
    private val withDriverLock: suspend (suspend (NikonZDriver) -> Unit) -> Boolean,
    private val isCameraBusy: () -> Boolean,
    private val onSweepStateChanged: (Boolean) -> Unit,
    private val appendLog: (tag: String, msg: String, isError: Boolean) -> Unit,
) {
    private val _uiState = MutableStateFlow(FocusStackUiState())
    val uiState: StateFlow<FocusStackUiState> = _uiState.asStateFlow()

    private var liveViewJob: Job? = null
    private var sweepJob: Job? = null
    private var refineJob: Job? = null

    private val capturedRecords = mutableListOf<CapturedFrameRecord>()
    private var activeSessionDir: File? = null
    private var activePreviewSession: FocusStackerSession? = null

    private data class PreviewWorkItem(
        val index: Int,
        val filename: String,
        val jpegFile: File?,
        val rawFile: File?,
    )

    fun isHoldingCamera(): Boolean =
        _uiState.value.isRunning || _uiState.value.liveViewStreaming

    fun isFocusStackRunning(): Boolean =
        _uiState.value.isRunning || _uiState.value.isRefiningFullRes

    fun setViewportMode(mode: FocusViewportMode) {
        _uiState.update { it.copy(viewportMode = mode) }
    }

    fun setRangeMode(mode: FocusRangeMode) {
        _uiState.update { it.copy(rangeMode = mode) }
    }

    fun setStepDirection(direction: FocusDriveDirection) {
        _uiState.update { it.copy(stepDirection = direction) }
    }

    fun setStepSize(steps: Int) {
        _uiState.update { it.copy(stepSize = steps.coerceIn(1, 32767)) }
    }

    fun setFrameCount(count: Int) {
        _uiState.update { it.copy(frameCount = count.coerceIn(2, 100)) }
    }

    fun setSettleDelayMs(delayMs: Long) {
        _uiState.update { it.copy(settleDelayMs = delayMs.coerceIn(0L, 5000L)) }
    }

    fun setAlignEnabled(enabled: Boolean) {
        _uiState.update { it.copy(alignEnabled = enabled) }
    }

    fun setBacklashCompensation(enabled: Boolean) {
        _uiState.update { it.copy(backlashCompensation = enabled) }
    }

    fun setDownloadRawDuringSweep(enabled: Boolean) {
        _uiState.update { it.copy(downloadRawDuringSweep = enabled) }
    }

    fun resetRelativeSteps() {
        _uiState.update {
            it.copy(
                currentRelativeSteps = 0,
                pointASteps = null,
                pointBSteps = null,
                statusMessage = "已将当前焦点位置归零，A/B 标记已重置。",
            )
        }
    }

    fun markPointA() {
        val pos = _uiState.value.currentRelativeSteps
        _uiState.update {
            it.copy(
                pointASteps = pos,
                statusMessage = "已将起点 A 设为相对位置 $pos 步。",
            )
        }
    }

    fun markPointB() {
        val pos = _uiState.value.currentRelativeSteps
        _uiState.update {
            it.copy(
                pointBSteps = pos,
                statusMessage = "已将终点 B 设为相对位置 $pos 步。",
            )
        }
    }

    fun toggleLiveViewStream() {
        if (_uiState.value.liveViewStreaming) {
            stopLiveViewStream(endCameraLiveView = true)
        } else {
            startLiveViewStream()
        }
    }

    fun startLiveViewStream() {
        if (_uiState.value.isRunning) return
        if (currentDriver() == null) {
            _uiState.update { it.copy(statusMessage = "未连接相机，无法开启实时取景") }
            return
        }
        liveViewJob?.cancel()
        liveViewJob = hostScope.launch {
            var startedOk = false
            val locked = withDriverLock { d ->
                val resp = d.startLiveView()
                startedOk = resp.isOk || resp.code == PtpConstants.ResponseCode.DEVICE_BUSY
                if (!startedOk) {
                    val msg = "开启 LiveView 失败: ${PtpConstants.ResponseCode.nameOf(resp.code)}"
                    appendLog("FocusLV", msg, true)
                    _uiState.update { it.copy(statusMessage = msg) }
                }
            }
            if (!locked || !startedOk) {
                _uiState.update { it.copy(liveViewStreaming = false) }
                return@launch
            }

            _uiState.update {
                it.copy(
                    liveViewStreaming = true,
                    viewportMode = FocusViewportMode.LIVE_VIEW,
                    statusMessage = "LiveView 实时取景中，可微调焦点并标记 A / B 点。",
                )
            }

            var frameCountWindow = 0
            var windowStartMs = System.currentTimeMillis()
            while (isActive && _uiState.value.liveViewStreaming && !_uiState.value.isRunning) {
                var jpegBytes: ByteArray? = null
                withDriverLock { d ->
                    jpegBytes = d.getLiveViewImage()?.jpegBytes
                }
                val bytes = jpegBytes
                if (bytes != null && bytes.isNotEmpty()) {
                    val bmp = withContext(Dispatchers.Default) {
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                    if (bmp != null) {
                        frameCountWindow++
                        val now = System.currentTimeMillis()
                        val elapsed = now - windowStartMs
                        val fps = if (elapsed >= 800L) {
                            val v = (frameCountWindow * 1000f) / elapsed.toFloat()
                            frameCountWindow = 0
                            windowStartMs = now
                            v
                        } else {
                            _uiState.value.liveViewFps
                        }
                        _uiState.update {
                            it.copy(
                                liveViewBitmap = bmp,
                                liveViewFps = fps,
                            )
                        }
                    }
                }
                delay(85L)
            }
        }
    }

    fun stopLiveViewStream(endCameraLiveView: Boolean = false) {
        liveViewJob?.cancel()
        liveViewJob = null
        _uiState.update { it.copy(liveViewStreaming = false, liveViewFps = 0f) }
        if (endCameraLiveView) {
            hostScope.launch {
                withDriverLock { d ->
                    d.endLiveView()
                }
            }
        }
    }

    fun jogFocus(direction: FocusDriveDirection, steps: Int) {
        if (_uiState.value.isRunning || _uiState.value.isRefiningFullRes) return
        val clamped = steps.coerceIn(1, 32767)
        hostScope.launch {
            val ran = withDriverLock { d ->
                val resp = d.mfDriveWithAutoLiveView(direction, clamped)
                if (resp.isOk) {
                    val delta = if (direction == FocusDriveDirection.CLOSEST_TO_INFINITY) clamped else -clamped
                    val newPos = _uiState.value.currentRelativeSteps + delta
                    appendLog("FocusJog", "${direction.label} $clamped 步 -> 相对位置 $newPos", false)
                    _uiState.update {
                        it.copy(
                            currentRelativeSteps = newPos,
                            statusMessage = "微调 ${direction.label} $clamped 步成功（当前相对位置 $newPos）",
                        )
                    }
                } else {
                    val hint = when (resp.code) {
                        PtpConstants.ResponseCode.ACCESS_DENIED,
                        PtpConstants.ResponseCode.NIKON_INVALID_STATUS ->
                            "镜头未开启电子对焦或相机未就绪 (${PtpConstants.ResponseCode.nameOf(resp.code)})"
                        else ->
                            "调焦失败: ${PtpConstants.ResponseCode.nameOf(resp.code)} (${PtpConstants.formatHex16(resp.code)})"
                    }
                    appendLog("FocusJog", hint, true)
                    _uiState.update { it.copy(statusMessage = hint) }
                }
            }
            if (!ran) {
                _uiState.update { it.copy(statusMessage = "未连接相机") }
            }
        }
    }

    fun startFocusStacking() {
        val state = _uiState.value
        if (state.isRunning || state.isRefiningFullRes) return
        if (isCameraBusy()) {
            _uiState.update { it.copy(statusMessage = "相机正在执行其他长任务（B门/录像/延时），请先停止") }
            return
        }
        if (currentDriver() == null) {
            _uiState.update { it.copy(statusMessage = "未连接相机，请先连接尼康 Z 相机") }
            return
        }

        val plan = state.computedPlan
        if (!plan.isValid) {
            _uiState.update { it.copy(statusMessage = plan.error ?: "参数无效") }
            return
        }

        stopLiveViewStream(endCameraLiveView = false)
        capturedRecords.clear()
        activePreviewSession?.close()
        activePreviewSession = null

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val baseDir = appContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: appContext.filesDir
        val sessionDir = File(baseDir, "focus_stacks/session_$stamp").apply { mkdirs() }
        activeSessionDir = sessionDir

        val previewSession = FocusStackerSession(
            FocusStackConfig(
                alignEnabled = state.alignEnabled,
                pyramidLevels = 5,
                maxThreads = 0,
            ),
        )
        activePreviewSession = previewSession

        _uiState.update {
            it.copy(
                viewportMode = FocusViewportMode.FUSED_PREVIEW,
                isRunning = true,
                capturedCount = 0,
                fusedCount = 0,
                targetTotalFrames = plan.totalFrames,
                fusedPreviewBitmap = null,
                depthMapBitmap = null,
                frameLogs = emptyList(),
                capturedRecordsCount = 0,
                canRefineFullRes = false,
                lastExportPath = null,
                statusMessage = plan.warning ?: "启动景深步进拍摄（共 ${plan.totalFrames} 张，每步 ${plan.stepPerShot}）...",
            )
        }
        onSweepStateChanged(true)

        sweepJob = hostScope.launch {
            val previewChannel = Channel<PreviewWorkItem>(Channel.UNLIMITED)
            val consumerJob = launch(Dispatchers.Default) {
                for (item in previewChannel) {
                    fusePreviewItem(previewSession, item, state.previewMaxEdge)
                }
            }

            try {
                withDriverLock { d ->
                    val lv = d.startLiveView()
                    if (!lv.isOk && lv.code != PtpConstants.ResponseCode.DEVICE_BUSY) {
                        appendLog("FocusSweep", "StartLiveView returned ${PtpConstants.ResponseCode.nameOf(lv.code)}", true)
                    }

                    // Pre-move to Point A when using A/B mode
                    if (plan.preMoveDirection != null && plan.preMoveSteps > 0) {
                        _uiState.update { it.copy(statusMessage = "正在回到起点 A（${plan.preMoveSteps} 步）...") }
                        if (!driveMultiSteps(d, plan.preMoveDirection, plan.preMoveSteps)) {
                            throw IllegalStateException("回到起点 A 失败，已中止拍摄")
                        }
                    }
                    if (plan.backlashOvershootSteps > 0 && plan.preMoveDirection != null) {
                        driveMultiSteps(d, plan.preMoveDirection, plan.backlashOvershootSteps)
                        delay(80L)
                        driveMultiSteps(d, plan.direction, plan.backlashReturnSteps)
                    }

                    for (idx in 0 until plan.totalFrames) {
                        if (!isActive) break
                        if (state.settleDelayMs > 0L) {
                            delay(state.settleDelayMs)
                        }

                        _uiState.update {
                            it.copy(statusMessage = "正在拍摄第 ${idx + 1} / ${plan.totalFrames} 张...")
                        }
                        val cap = d.captureToCardCollectingHandles(withAf = false)
                        if (!cap.response.isOk) {
                            val errMsg = "第 ${idx + 1} 张拍摄失败: ${PtpConstants.ResponseCode.nameOf(cap.response.code)}"
                            appendLog("FocusSweep", errMsg, true)
                            _uiState.update { it.copy(statusMessage = errMsg) }
                            break
                        }

                        val jpegObj = cap.objects.firstOrNull { it.isJpeg }
                        val rawObj = cap.objects.firstOrNull { it.isRaw }
                        val fallbackObj = if (jpegObj == null && rawObj == null) cap.objects.firstOrNull() else null

                        var jpegFile: File? = null
                        var rawFile: File? = null

                        val primaryJpeg = jpegObj ?: fallbackObj
                        if (primaryJpeg != null && (jpegObj != null || !primaryJpeg.isRaw)) {
                            val name = primaryJpeg.filename.ifBlank { "focus_%03d.JPG".format(Locale.US, idx + 1) }
                            val dest = File(sessionDir, name)
                            val dl = d.downloadObjectToFile(primaryJpeg.handle, dest, timeoutMs = 20_000)
                            if (dl.response.isOk && dest.exists() && dest.length() > 0L) {
                                jpegFile = dest
                            }
                        }

                        if (rawObj != null && (jpegFile == null || state.downloadRawDuringSweep)) {
                            val rawName = rawObj.filename.ifBlank { "focus_%03d.NEF".format(Locale.US, idx + 1) }
                            val destRaw = File(sessionDir, rawName)
                            val dlRaw = d.downloadObjectToFile(rawObj.handle, destRaw, timeoutMs = 45_000)
                            if (dlRaw.response.isOk && destRaw.exists() && destRaw.length() > 0L) {
                                rawFile = destRaw
                            }
                        }

                        val record = CapturedFrameRecord(
                            index = idx,
                            jpegFile = jpegFile,
                            rawFile = rawFile,
                            rawHandle = rawObj?.handle,
                            jpegHandle = primaryJpeg?.handle,
                        )
                        capturedRecords.add(record)

                        val displayName = jpegFile?.name ?: rawFile?.name ?: "frame_${idx + 1}"
                        _uiState.update {
                            it.copy(
                                capturedCount = capturedRecords.size,
                                capturedRecordsCount = capturedRecords.size,
                            )
                        }

                        if (jpegFile != null || rawFile != null) {
                            previewChannel.send(
                                PreviewWorkItem(
                                    index = idx,
                                    filename = displayName,
                                    jpegFile = jpegFile,
                                    rawFile = rawFile,
                                ),
                            )
                        } else {
                            appendLog("FocusSweep", "第 ${idx + 1} 张未收到 ObjectAdded 文件句柄", true)
                        }

                        if (idx < plan.totalFrames - 1 && isActive) {
                            val moveResp = d.mfDriveWithAutoLiveView(plan.direction, plan.stepPerShot)
                            if (!moveResp.isOk) {
                                val msg = "步进对焦遇到边界或拒绝 (${PtpConstants.ResponseCode.nameOf(moveResp.code)})，提前完成前 ${idx + 1} 张融合"
                                appendLog("FocusSweep", msg, true)
                                _uiState.update { it.copy(statusMessage = msg) }
                                break
                            }
                            val delta = if (plan.direction == FocusDriveDirection.CLOSEST_TO_INFINITY) {
                                plan.stepPerShot
                            } else {
                                -plan.stepPerShot
                            }
                            _uiState.update { it.copy(currentRelativeSteps = it.currentRelativeSteps + delta) }
                        }
                    }
                }
            } catch (_: CancellationException) {
                appendLog("FocusSweep", "用户停止景深拍摄", false)
            } catch (t: Throwable) {
                appendLog("FocusSweep", "拍摄流程异常: ${t.message}", true)
                _uiState.update { it.copy(statusMessage = "景深拍摄异常: ${t.message}") }
            } finally {
                previewChannel.close()
                consumerJob.join()
                val canRefine = capturedRecords.any { it.jpegFile != null || it.rawFile != null || it.rawHandle != null }
                val fused = _uiState.value.fusedCount
                val captured = capturedRecords.size
                _uiState.update {
                    it.copy(
                        isRunning = false,
                        canRefineFullRes = canRefine && captured >= 2,
                        statusMessage = if (fused >= 1) {
                            "实时景深合成完成：已拍 $captured 张，已融合 $fused 张。可直接保存预览图或运行全分辨率精合成。"
                        } else {
                            "拍摄结束（共 $captured 张，未完成融合）。"
                        },
                    )
                }
                onSweepStateChanged(false)
            }
        }
    }

    fun stopFocusStacking() {
        sweepJob?.cancel()
        _uiState.update { it.copy(statusMessage = "正在停止拍摄并完成已入队图像融合...") }
    }

    fun savePreviewJpeg() {
        val bmp = _uiState.value.fusedPreviewBitmap ?: run {
            _uiState.update { it.copy(statusMessage = "当前没有可保存的融合预览图") }
            return
        }
        hostScope.launch(Dispatchers.IO) {
            val savedPath = writeBitmapToGalleryJpeg(bmp, prefix = "FocusStack_Preview")
            _uiState.update {
                if (savedPath != null) {
                    it.copy(
                        lastExportPath = savedPath,
                        statusMessage = "已保存融合预览图到相册：$savedPath",
                    )
                } else {
                    it.copy(statusMessage = "保存预览图失败，请检查存储权限")
                }
            }
        }
    }

    fun runFullResolutionRefine() {
        val state = _uiState.value
        if (state.isRunning || state.isRefiningFullRes) return
        if (capturedRecords.size < 2) {
            _uiState.update { it.copy(statusMessage = "至少需要 2 张已拍摄帧才能执行全分辨率精合成") }
            return
        }

        val sessionDir = activeSessionDir ?: (appContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: appContext.filesDir)
        val recordsSnapshot = capturedRecords.toList()

        _uiState.update {
            it.copy(
                isRefiningFullRes = true,
                viewportMode = FocusViewportMode.FUSED_PREVIEW,
                refineProgressCurrent = 0,
                refineProgressTotal = recordsSnapshot.size,
                statusMessage = "正在准备全分辨率精合成（共 ${recordsSnapshot.size} 张）...",
            )
        }
        onSweepStateChanged(true)

        refineJob = hostScope.launch {
            var fullSession: FocusStackerSession? = null
            try {
                // 1. Download any deferred RAW files if camera is connected
                val resolvedRecords = recordsSnapshot.mapIndexed { idx, rec ->
                    if (rec.rawFile == null && rec.rawHandle != null && currentDriver() != null) {
                        _uiState.update {
                            it.copy(statusMessage = "正在从相机拉取全尺寸 RAW (${idx + 1}/${recordsSnapshot.size})...")
                        }
                        var downloadedRaw: File? = null
                        withDriverLock { d ->
                            val outFile = File(sessionDir, "raw_%03d.NEF".format(Locale.US, idx + 1))
                            val dl = d.downloadObjectToFile(rec.rawHandle, outFile, timeoutMs = 60_000)
                            if (dl.response.isOk && outFile.exists() && outFile.length() > 0L) {
                                downloadedRaw = outFile
                            }
                        }
                        rec.copy(rawFile = downloadedRaw)
                    } else {
                        rec
                    }
                }

                // 2. Sequential full-resolution ingestion (bounded RAM: one frame decoded at a time)
                val align = _uiState.value.alignEnabled
                fullSession = FocusStackerSession(FocusStackConfig(alignEnabled = align, pyramidLevels = 6))
                var acceptedCount = 0

                for ((idx, rec) in resolvedRecords.withIndex()) {
                    if (!isActive) break
                    _uiState.update {
                        it.copy(
                            refineProgressCurrent = idx + 1,
                            statusMessage = "全分辨率精合成第 ${idx + 1}/${resolvedRecords.size} 张...",
                        )
                    }
                    val result = when {
                        rec.rawFile != null && rec.rawFile.exists() -> {
                            fullSession.addRawFile(rec.rawFile.absolutePath, maxEdge = 0)
                        }
                        rec.jpegFile != null && rec.jpegFile.exists() -> {
                            val bmp = decodeFullBitmapArgb8888(rec.jpegFile)
                            if (bmp != null) {
                                try {
                                    fullSession.addBitmap(bmp, rec.jpegFile.name)
                                } finally {
                                    bmp.recycle()
                                }
                            } else {
                                null
                            }
                        }
                        else -> null
                    }
                    if (result != null && result.accepted) {
                        acceptedCount++
                    } else if (result != null) {
                        appendLog("FocusRefine", "Frame ${idx + 1} skipped: ${result.message}", true)
                    }
                }

                if (acceptedCount < 1) {
                    _uiState.update { it.copy(statusMessage = "全分辨率精合成失败：没有可处理的有效帧") }
                    return@launch
                }

                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val outTiffFile = File(sessionDir, "FocusStack_16bit_$stamp.tif")
                val summary = fullSession.exportTiff16(outTiffFile.absolutePath)

                val previewBmp = fullSession.renderPreview(maxEdge = 1600, viewMode = FocusViewMode.FUSED)
                val depthBmp = fullSession.renderPreview(maxEdge = 1200, viewMode = FocusViewMode.DEPTH_MAP)

                val fullBmp = fullSession.renderPreview(maxEdge = 0, viewMode = FocusViewMode.FUSED)
                val galleryPath = if (fullBmp != null) {
                    try {
                        writeBitmapToGalleryJpeg(fullBmp, prefix = "FocusStack_FullRes")
                    } finally {
                        fullBmp.recycle()
                    }
                } else {
                    null
                }

                _uiState.update {
                    it.copy(
                        fusedPreviewBitmap = previewBmp ?: it.fusedPreviewBitmap,
                        depthMapBitmap = depthBmp ?: it.depthMapBitmap,
                        lastExportPath = galleryPath ?: outTiffFile.absolutePath,
                        statusMessage = if (summary.success) {
                            "全分辨率精合成完成（${summary.width}x${summary.height}）！16-bit TIFF：${outTiffFile.name}" +
                                (galleryPath?.let { p -> "\n相册 JPEG：$p" } ?: "")
                        } else {
                            "TIFF 导出失败: ${summary.message}"
                        },
                    )
                }
            } catch (oom: OutOfMemoryError) {
                appendLog("FocusRefine", "全分辨率合成内存不足: ${oom.message}", true)
                _uiState.update { it.copy(statusMessage = "全分辨率合成内存不足，建议先关闭其他应用或直接使用预览融合图") }
            } catch (t: Throwable) {
                appendLog("FocusRefine", "全分辨率精合成失败: ${t.message}", true)
                _uiState.update { it.copy(statusMessage = "全分辨率精合成失败: ${t.message}") }
            } finally {
                fullSession?.close()
                _uiState.update { it.copy(isRefiningFullRes = false) }
                onSweepStateChanged(false)
            }
        }
    }

    fun onCameraDisconnected() {
        stopLiveViewStream(endCameraLiveView = false)
        if (_uiState.value.isRunning) {
            stopFocusStacking()
        }
    }

    private suspend fun driveMultiSteps(
        driver: NikonZDriver,
        direction: FocusDriveDirection,
        totalSteps: Int,
    ): Boolean {
        var remaining = totalSteps
        while (remaining > 0) {
            val chunk = min(remaining, 32767)
            val resp = driver.mfDriveWithAutoLiveView(direction, chunk)
            if (!resp.isOk) {
                appendLog("FocusMove", "步进移动 $chunk 步失败: ${PtpConstants.ResponseCode.nameOf(resp.code)}", true)
                return false
            }
            val delta = if (direction == FocusDriveDirection.CLOSEST_TO_INFINITY) chunk else -chunk
            _uiState.update { it.copy(currentRelativeSteps = it.currentRelativeSteps + delta) }
            remaining -= chunk
        }
        return true
    }

    private suspend fun fusePreviewItem(
        session: FocusStackerSession,
        item: PreviewWorkItem,
        maxEdge: Int,
    ) {
        val bmp = when {
            item.jpegFile != null && item.jpegFile.exists() ->
                decodeSampledBitmap(item.jpegFile, maxEdge)
            item.rawFile != null && item.rawFile.exists() -> {
                val thumbJpeg = FocusStackerSession.extractRawPreviewJpeg(item.rawFile.absolutePath)
                if (thumbJpeg != null && thumbJpeg.isNotEmpty()) {
                    decodeSampledBitmapBytes(thumbJpeg, maxEdge)
                } else {
                    null
                }
            }
            else -> null
        }

        if (bmp == null) {
            appendLog("FocusFuse", "无法解码 ${item.filename} 用于预览融合", true)
            return
        }

        val res = try {
            session.addBitmap(bmp, item.filename)
        } finally {
            bmp.recycle()
        }

        val fusedBmp = if (res.accepted) session.renderPreview(maxEdge, FocusViewMode.FUSED) else null
        val depthBmp = if (res.accepted) session.renderPreview(min(maxEdge, 960), FocusViewMode.DEPTH_MAP) else null

        val logEntry = FocusFrameLogItem(
            frameIndex = item.index + 1,
            filename = item.filename,
            scale = res.scale,
            tx = res.tx,
            ty = res.ty,
            wonRatio = res.wonPixelRatio,
            elapsedMs = res.elapsedMs,
            accepted = res.accepted,
            message = res.message,
        )

        _uiState.update { cur ->
            val newFusedCount = if (res.accepted) cur.fusedCount + 1 else cur.fusedCount
            cur.copy(
                fusedCount = newFusedCount,
                fusedPreviewBitmap = fusedBmp ?: cur.fusedPreviewBitmap,
                depthMapBitmap = depthBmp ?: cur.depthMapBitmap,
                frameLogs = (cur.frameLogs + logEntry).takeLast(120),
                statusMessage = if (res.accepted) {
                    "已实时融合 $newFusedCount/${cur.targetTotalFrames} 张 (${item.filename} · ${res.elapsedMs}ms)"
                } else {
                    "第 ${item.index + 1} 帧融合失败: ${res.message}"
                },
            )
        }
    }

    private fun decodeSampledBitmap(file: File, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val longEdge = max(bounds.outWidth, bounds.outHeight)
        if (longEdge <= 0) return null
        var sample = 1
        while (longEdge / (sample * 2) >= maxEdge) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        return scaleDownToMaxEdge(raw, maxEdge)
    }

    private fun decodeSampledBitmapBytes(bytes: ByteArray, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val longEdge = max(bounds.outWidth, bounds.outHeight)
        if (longEdge <= 0) return null
        var sample = 1
        while (longEdge / (sample * 2) >= maxEdge) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        return scaleDownToMaxEdge(raw, maxEdge)
    }

    private fun scaleDownToMaxEdge(bmp: Bitmap, maxEdge: Int): Bitmap {
        val longEdge = max(bmp.width, bmp.height)
        if (maxEdge <= 0 || longEdge <= maxEdge) {
            return bmp
        }
        val ratio = maxEdge.toDouble() / longEdge.toDouble()
        val w = max(1, (bmp.width * ratio).toInt())
        val h = max(1, (bmp.height * ratio).toInt())
        val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
        if (scaled !== bmp) {
            bmp.recycle()
        }
        return scaled
    }

    private fun decodeFullBitmapArgb8888(file: File): Bitmap? {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private fun writeBitmapToGalleryJpeg(bitmap: Bitmap, prefix: String): String? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val filename = "${prefix}_$stamp.jpg"
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/NikonFocusStack")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            val jpegBytes = ByteArrayOutputStream().use { baos ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 96, baos)
                baos.toByteArray()
            }
            resolver.openOutputStream(uri)?.use { out ->
                out.write(jpegBytes)
            } ?: return null
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Pictures/NikonFocusStack/$filename"
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            appendLog("FocusExport", "MediaStore write failed: ${t.message}", true)
            null
        }
    }
}

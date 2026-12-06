package com.nikonremote.app.astro

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.nikonremote.astro.AlignmentMode
import com.nikonremote.astro.AstroStackerSession
import com.nikonremote.astro.BlendMode
import com.nikonremote.astro.DemosaicMode
import com.nikonremote.astro.FrameResult
import com.nikonremote.astro.StackConfig
import com.nikonremote.astro.StackMode
import com.nikonremote.ptp.NikonZDriver
import com.nikonremote.ptp.PtpConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

data class AstroFrameItem(
    val index: Int,
    val name: String,
    val accepted: Boolean,
    val manuallyOverridden: Boolean,
    val starCount: Int,
    val fwhm: Float,
    val eccentricity: Float,
    val rmsPx: Float,
    val alignmentScore: Float,
    val registered: Boolean,
    val message: String,
)

data class AstroUiState(
    val stackMode: StackMode = StackMode.ASTRO,
    val alignmentMode: AlignmentMode = AlignmentMode.AUTO,
    val blendMode: BlendMode = BlendMode.SIGMA_CLIP,
    val demosaicMode: DemosaicMode = DemosaicMode.MALVAR_MHC,
    val hasSession: Boolean = false,
    val liveActive: Boolean = false,
    val frames: List<AstroFrameItem> = emptyList(),
    val previewBitmap: Bitmap? = null,
    val processingName: String? = null,
    val queuedCount: Int = 0,
    val importing: Boolean = false,
    val importProgress: String? = null,
    val exporting: Boolean = false,
    val lastExportSummary: String? = null,
    val maxFwhm: Float = StackConfig().maxFwhm,
    val statusMessage: String = "选择星空或普通模式：可从间隔摄影边拍边叠，或导入 NEF 原图开始叠加。",
) {
    val acceptedCount: Int get() = frames.count { it.accepted }
    val rejectedCount: Int get() = frames.size - acceptedCount
    val medianStars: Int?
        get() {
            val stars = frames.filter { it.accepted }.map { it.starCount }.sorted()
            return if (stars.isEmpty()) null else stars[stars.size / 2]
        }
    val medianAlignmentScore: Float?
        get() {
            val scores = frames.filter { it.accepted }.map { it.alignmentScore }.sorted()
            return if (scores.isEmpty()) null else scores[scores.size / 2]
        }
    val busy: Boolean get() = importing || exporting || processingName != null || queuedCount > 0
}

/**
 * Drives the native deep-sky stacker from the phone UI. Frames arrive from three places: the
 * interval loop (live NEF downloads), the camera card, or files picked from the phone, and are
 * processed one at a time on a single worker so the preview updates after every frame.
 */
class AstroStackController(
    private val appContext: Context,
    private val hostScope: CoroutineScope,
    private val withDriverLock: suspend (suspend (NikonZDriver) -> Unit) -> Boolean,
    private val isCameraBusy: () -> Boolean,
    private val appendLog: (tag: String, msg: String, isError: Boolean) -> Unit,
) {
    private val _uiState = MutableStateFlow(AstroUiState())
    val uiState: StateFlow<AstroUiState> = _uiState.asStateFlow()

    private data class WorkItem(val file: File, val generation: Int)

    private val queue = Channel<WorkItem>(Channel.UNLIMITED)
    private val queued = AtomicInteger(0)
    private val sessionLock = Mutex()
    private var session: AstroStackerSession? = null

    // Bumped on reset so frames queued for an old session are dropped instead of leaking into the new one.
    @Volatile
    private var generation = 0

    @Volatile
    private var sessionDir: File? = null

    init {
        hostScope.launch(Dispatchers.Default) {
            for (item in queue) {
                queued.decrementAndGet()
                if (item.generation != generation) continue
                processFrame(item.file)
            }
        }
    }

    fun setStackMode(mode: StackMode) {
        if (_uiState.value.frames.isNotEmpty() || _uiState.value.busy) {
            _uiState.update { it.copy(statusMessage = "已有叠加帧，开始新叠加后才能切换叠加模式") }
            return
        }
        val defaultBlend = if (mode == StackMode.NORMAL) BlendMode.MEAN else BlendMode.SIGMA_CLIP
        _uiState.update {
            it.copy(
                stackMode = mode,
                alignmentMode = AlignmentMode.AUTO,
                blendMode = defaultBlend,
            )
        }
    }

    fun setAlignmentMode(mode: AlignmentMode) {
        if (_uiState.value.frames.isNotEmpty() || _uiState.value.busy) {
            _uiState.update { it.copy(statusMessage = "已有叠加帧，开始新叠加后才能更换对齐方式") }
            return
        }
        _uiState.update { it.copy(alignmentMode = mode) }
    }

    fun setBlendMode(mode: BlendMode) {
        if (_uiState.value.frames.isNotEmpty() || _uiState.value.busy) {
            _uiState.update { it.copy(statusMessage = "已有叠加帧，开始新叠加后才能更换融合方式") }
            return
        }
        _uiState.update { it.copy(blendMode = mode) }
    }

    fun setDemosaicMode(mode: DemosaicMode) {
        if (_uiState.value.frames.isNotEmpty() || _uiState.value.busy) {
            _uiState.update { it.copy(statusMessage = "已有叠加帧，开始新叠加后才能更换解马赛克方式") }
            return
        }
        _uiState.update { it.copy(demosaicMode = mode) }
    }

    /** Starts a fresh stack for an interval run that feeds frames live. */
    fun beginLiveSession() {
        resetSession()
        _uiState.update {
            it.copy(liveActive = true, statusMessage = "边拍边叠已开启：每拍完一张会自动下载 NEF 并叠加")
        }
    }

    fun endLiveSession() {
        _uiState.update {
            it.copy(
                liveActive = false,
                statusMessage = if (it.frames.isEmpty()) "间隔摄影已结束，没有可叠加的帧" else "间隔摄影已结束，可以导出叠加结果",
            )
        }
    }

    fun resetSession() {
        generation++
        hostScope.launch(Dispatchers.Default) {
            sessionLock.withLock {
                session?.close()
                session = null
            }
        }
        sessionDir = null
        _uiState.update {
            AstroUiState(
                stackMode = it.stackMode,
                alignmentMode = it.alignmentMode,
                blendMode = it.blendMode,
                demosaicMode = it.demosaicMode,
                statusMessage = "已开始新的叠加",
            )
        }
    }

    /** Where the interval loop should download the next live NEF. */
    fun nextLiveFrameFile(cameraFilename: String): File {
        val dir = ensureSessionDir()
        val base = cameraFilename.ifBlank { "frame.NEF" }
        var candidate = File(dir, base)
        var n = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base.substringBeforeLast('.')}_$n.${base.substringAfterLast('.', "NEF")}")
            n++
        }
        return candidate
    }

    fun enqueueFrame(file: File) {
        queued.incrementAndGet()
        _uiState.update { it.copy(queuedCount = queued.get()) }
        queue.trySend(WorkItem(file, generation))
    }

    fun reportLiveFrameSkipped(reason: String) {
        appendLog("Astro", "Live frame skipped: $reason", true)
        _uiState.update { it.copy(statusMessage = reason) }
    }

    /** Downloads the newest [count] NEF files from the camera card and stacks them oldest first. */
    fun importRecentFromCamera(count: Int) {
        if (isCameraBusy()) {
            _uiState.update { it.copy(statusMessage = "相机正在执行其他任务，请稍后再从存储卡导入") }
            return
        }
        if (_uiState.value.importing) return
        _uiState.update { it.copy(importing = true, importProgress = "正在读取存储卡目录…") }
        hostScope.launch(Dispatchers.IO) {
            var imported = 0
            try {
                val connected = withDriverLock { d ->
                    val handles = d.getObjectHandles()
                    val picked = ArrayList<Pair<Long, String>>()
                    val scanLimit = count * 3 + 10
                    for (h in handles.reversed().take(scanLimit)) {
                        val info = d.getObjectInfo(h) ?: continue
                        if (info.isNef) picked.add(h to info.filename)
                        if (picked.size >= count) break
                    }
                    if (picked.isEmpty()) {
                        _uiState.update { it.copy(statusMessage = "存储卡上最近的照片里没有找到 NEF 原图") }
                        return@withDriverLock
                    }
                    val ordered = picked.asReversed()
                    for ((i, entry) in ordered.withIndex()) {
                        val (handle, name) = entry
                        _uiState.update { it.copy(importProgress = "正在下载 ${i + 1}/${ordered.size} · $name") }
                        val dest = nextLiveFrameFile(name)
                        val dl = d.downloadObjectToFile(handle, dest, timeoutMs = 60_000)
                        if (dl.response.isOk && dest.length() > 0L) {
                            enqueueFrame(dest)
                            imported++
                        } else {
                            dest.delete()
                            appendLog("Astro", "Download $name failed: ${PtpConstants.ResponseCode.nameOf(dl.response.code)}", true)
                        }
                    }
                }
                if (!connected) {
                    _uiState.update { it.copy(statusMessage = "未连接相机，无法从存储卡导入") }
                } else if (imported > 0) {
                    _uiState.update { it.copy(statusMessage = "已从存储卡导入 $imported 张 NEF，正在叠加") }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                appendLog("Astro", "Import from camera failed: ${t.message}", true)
                _uiState.update { it.copy(statusMessage = "从存储卡导入失败：${t.message}") }
            } finally {
                _uiState.update { it.copy(importing = false, importProgress = null) }
            }
        }
    }

    /** Copies NEF files picked with the system file picker into the session and stacks them in name order. */
    fun importFiles(uris: List<Uri>) {
        if (uris.isEmpty() || _uiState.value.importing) return
        _uiState.update { it.copy(importing = true, importProgress = "正在复制文件…") }
        hostScope.launch(Dispatchers.IO) {
            var imported = 0
            try {
                val named = uris.map { it to displayName(it) }.sortedBy { it.second }
                for ((i, entry) in named.withIndex()) {
                    val (uri, name) = entry
                    _uiState.update { it.copy(importProgress = "正在复制 ${i + 1}/${named.size} · $name") }
                    val dest = nextLiveFrameFile(name)
                    val ok = appContext.contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { out -> input.copyTo(out) }
                        true
                    } ?: false
                    if (ok && dest.length() > 0L) {
                        enqueueFrame(dest)
                        imported++
                    } else {
                        dest.delete()
                    }
                }
                _uiState.update { it.copy(statusMessage = "已导入 $imported 个文件，正在叠加") }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                appendLog("Astro", "Import files failed: ${t.message}", true)
                _uiState.update { it.copy(statusMessage = "导入文件失败：${t.message}") }
            } finally {
                _uiState.update { it.copy(importing = false, importProgress = null) }
            }
        }
    }

    /** Lets the user override the automatic accept/reject decision for one frame. */
    fun setFrameAccepted(frameIndex: Int, accepted: Boolean) {
        hostScope.launch(Dispatchers.Default) {
            val ok = sessionLock.withLock { session?.setFrameAccepted(frameIndex, accepted) ?: false }
            if (!ok) {
                _uiState.update { it.copy(statusMessage = "无法修改第 ${frameIndex + 1} 帧（可能未完成配准）") }
                return@launch
            }
            _uiState.update { s ->
                s.copy(
                    frames = s.frames.map {
                        if (it.index == frameIndex) it.copy(accepted = accepted, manuallyOverridden = true) else it
                    },
                    statusMessage = if (accepted) "已恢复第 ${frameIndex + 1} 帧" else "已剔除第 ${frameIndex + 1} 帧",
                )
            }
            refreshPreview()
        }
    }

    fun export() {
        val state = _uiState.value
        if (state.exporting) return
        if (state.acceptedCount == 0) {
            _uiState.update { it.copy(statusMessage = "还没有被采用的帧，无法导出") }
            return
        }
        val exportHint = when (state.blendMode) {
            BlendMode.MEAN -> "正在导出均值降噪结果…"
            BlendMode.MAXIMUM -> "正在导出最大值合成结果…"
            BlendMode.SIGMA_CLIP -> "正在做全分辨率 σ-clipping 叠加并导出…"
        }
        _uiState.update { it.copy(exporting = true, statusMessage = exportHint) }
        hostScope.launch(Dispatchers.Default) {
            try {
                val dir = ensureSessionDir()
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val isNormal = state.stackMode == StackMode.NORMAL
                val fits = if (isNormal) null else File(dir, "AstroStack_$stamp.fits")
                val tiff = File(dir, if (isNormal) "NormalStack_$stamp.tif" else "AstroStack_$stamp.tif")
                val summary = sessionLock.withLock {
                    val s = session ?: return@withLock null
                    s.finalizeAndExport(
                        outFitsPath = fits?.absolutePath ?: "",
                        outTiffPath = tiff.absolutePath,
                        stretchTiff = true,
                    )
                }
                if (summary == null || !summary.success) {
                    _uiState.update { it.copy(statusMessage = "导出失败：${summary?.message ?: "没有叠加会话"}") }
                    return@launch
                }
                val publishedFits = fits?.let { publishToDownloads(it, "application/fits") }
                val publishedTiff = publishToDownloads(tiff, "image/tiff")
                val where = listOfNotNull(publishedFits, publishedTiff).joinToString("、").ifBlank { dir.absolutePath }
                _uiState.update {
                    it.copy(
                        lastExportSummary = "${summary.acceptedFrames}/${summary.totalFrames} 帧 · ${summary.width}×${summary.height}",
                        statusMessage = "已导出到 $where",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                appendLog("Astro", "Export failed: ${t.message}", true)
                _uiState.update { it.copy(statusMessage = "导出失败：${t.message}") }
            } finally {
                _uiState.update { it.copy(exporting = false) }
            }
        }
    }

    private suspend fun processFrame(file: File) {
        _uiState.update { it.copy(processingName = file.name, queuedCount = queued.get()) }
        val myGeneration = generation
        val snap = _uiState.value
        val result: FrameResult? = try {
            sessionLock.withLock {
                if (myGeneration != generation) return@withLock null
                val s = session ?: AstroStackerSession(
                    StackConfig(
                        demosaicMode = snap.demosaicMode,
                        stackMode = snap.stackMode,
                        alignmentMode = snap.alignmentMode,
                        blendMode = snap.blendMode,
                    ),
                ).also {
                    session = it
                }
                s.addLightFile(file.absolutePath)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            appendLog("Astro", "addLightFile(${file.name}) failed: ${t.message}", true)
            _uiState.update { it.copy(processingName = null, statusMessage = "${file.name} 解码失败：${t.message}") }
            return
        }
        if (result == null || myGeneration != generation) {
            _uiState.update { it.copy(processingName = null) }
            return
        }
        val item = AstroFrameItem(
            index = result.frameIndex,
            name = file.name,
            accepted = result.accepted,
            manuallyOverridden = false,
            starCount = result.starCount,
            fwhm = result.medianFwhm,
            eccentricity = result.medianEccentricity,
            rmsPx = result.rmsErrorPx,
            alignmentScore = result.alignmentScore,
            registered = result.registrationSuccess,
            message = result.message,
        )
        _uiState.update { s ->
            val okStatus = if (s.stackMode == StackMode.NORMAL) {
                if (s.alignmentMode == AlignmentMode.NONE) {
                    "${file.name} 已叠加（免对齐）"
                } else {
                    "${file.name} 已叠加 · 相关度 ${String.format(Locale.US, "%.3f", result.alignmentScore)}"
                }
            } else {
                "${file.name} 已叠加 · ${result.starCount} 颗星"
            }
            s.copy(
                hasSession = true,
                frames = s.frames + item,
                processingName = null,
                queuedCount = queued.get(),
                statusMessage = if (result.accepted) {
                    okStatus
                } else {
                    "${file.name} 已剔除 · ${result.message.ifBlank { "质量不达标" }}"
                },
            )
        }
        if (result.accepted) refreshPreview()
    }

    private suspend fun refreshPreview() {
        val bmp = try {
            sessionLock.withLock { session?.renderLivePreview(maxEdge = PREVIEW_MAX_EDGE) }
        } catch (t: Throwable) {
            appendLog("Astro", "Preview render failed: ${t.message}", true)
            null
        }
        if (bmp != null) {
            _uiState.update { it.copy(previewBitmap = bmp) }
        }
    }

    private fun ensureSessionDir(): File {
        sessionDir?.let { return it }
        synchronized(this) {
            sessionDir?.let { return it }
            val root = appContext.getExternalFilesDir("astro") ?: File(appContext.filesDir, "astro")
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val dir = File(root, "session_$stamp").apply { mkdirs() }
            sessionDir = dir
            return dir
        }
    }

    private fun displayName(uri: Uri): String {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val name = c.getString(0)
                if (!name.isNullOrBlank()) return name
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "frame.NEF"
    }

    /** Copies an export into Download/NikonAstroStack so it is reachable outside the app. */
    private fun publishToDownloads(file: File, mime: String): String? {
        if (!file.exists()) return null
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$EXPORT_FOLDER")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: return null
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Download/$EXPORT_FOLDER/${file.name}"
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            appendLog("Astro", "Publish ${file.name} failed: ${t.message}", true)
            null
        }
    }

    companion object {
        private const val PREVIEW_MAX_EDGE = 1600
        private const val EXPORT_FOLDER = "NikonAstroStack"
    }
}

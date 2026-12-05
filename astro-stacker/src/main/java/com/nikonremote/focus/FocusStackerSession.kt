package com.nikonremote.focus

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.math.max
import kotlin.math.roundToInt

class FocusStackerSession(
    config: FocusStackConfig = FocusStackConfig(),
) : AutoCloseable {

    private val mutex = Mutex()
    private var handle: Long = FocusStackerNative.nativeCreateSession(
        alignEnabled = config.alignEnabled,
        pyramidLevels = config.pyramidLevels,
        maxThreads = config.maxThreads,
    )

    suspend fun addBitmap(bitmap: Bitmap, frameId: String): FocusFrameResult = mutex.withLock {
        withContext(Dispatchers.Default) {
            ensureOpen()
            val argb = if (bitmap.config == Bitmap.Config.ARGB_8888) {
                bitmap
            } else {
                bitmap.copy(Bitmap.Config.ARGB_8888, false)
            }
            try {
                val jsonStr = FocusStackerNative.nativeAddBitmap(handle, argb, frameId)
                json.decodeFromString(FocusFrameResult.serializer(), jsonStr)
            } finally {
                if (argb !== bitmap) {
                    argb.recycle()
                }
            }
        }
    }

    suspend fun addRawFile(rawPath: String, maxEdge: Int = 0): FocusFrameResult = mutex.withLock {
        withContext(Dispatchers.Default) {
            ensureOpen()
            val jsonStr = FocusStackerNative.nativeAddRawFile(handle, rawPath, maxEdge)
            json.decodeFromString(FocusFrameResult.serializer(), jsonStr)
        }
    }

    suspend fun renderPreview(
        maxEdge: Int = 1600,
        viewMode: FocusViewMode = FocusViewMode.FUSED,
    ): Bitmap? = mutex.withLock {
        withContext(Dispatchers.Default) {
            ensureOpen()
            val dims = FocusStackerNative.nativeGetRefDimensions(handle)
            if (dims.size < 2 || dims[0] <= 0 || dims[1] <= 0) {
                return@withContext null
            }
            val refW = dims[0]
            val refH = dims[1]
            val longEdge = max(refW, refH)
            val (outW, outH) = if (maxEdge <= 0 || longEdge <= maxEdge) {
                refW to refH
            } else {
                val scale = maxEdge.toDouble() / longEdge.toDouble()
                max(1, (refW * scale).roundToInt()) to max(1, (refH * scale).roundToInt())
            }
            val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val ok = FocusStackerNative.nativeRenderPreviewBitmap(
                handle = handle,
                maxEdge = maxEdge,
                viewMode = viewMode.nativeValue,
                outBitmap = bmp,
            )
            if (ok) {
                bmp
            } else {
                bmp.recycle()
                null
            }
        }
    }

    suspend fun exportTiff16(outTiffPath: String): FocusStackSummary = mutex.withLock {
        withContext(Dispatchers.IO) {
            ensureOpen()
            val jsonStr = FocusStackerNative.nativeExportTiff16(handle, outTiffPath)
            json.decodeFromString(FocusStackSummary.serializer(), jsonStr)
        }
    }

    override fun close() {
        val h = handle
        if (h != 0L) {
            handle = 0L
            FocusStackerNative.nativeDestroySession(h)
        }
    }

    private fun ensureOpen() {
        check(handle != 0L) { "FocusStackerSession is already closed" }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        suspend fun extractRawPreviewJpeg(rawPath: String): ByteArray? = withContext(Dispatchers.IO) {
            FocusStackerNative.nativeExtractRawPreviewJpeg(rawPath)
        }
    }
}

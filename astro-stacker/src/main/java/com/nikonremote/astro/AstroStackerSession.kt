package com.nikonremote.astro

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.math.max
import kotlin.math.roundToInt

class AstroStackerSession(
    config: StackConfig = StackConfig(),
) : AutoCloseable {

    private val mutex = Mutex()
    private var handle: Long = AstroStackerNative.nativeCreateSession(
        demosaicMode = config.demosaicMode.nativeValue,
        stackMode = config.stackMode.nativeValue,
        alignmentMode = config.alignmentMode.nativeValue,
        blendMode = config.blendMode.nativeValue,
        kappaSigma = config.kappaSigma,
        minStars = config.minStars,
        maxFwhm = config.maxFwhm,
        maxEccentricity = config.maxEccentricity,
        maxRmsPx = config.maxRmsPx,
        maxThreads = config.maxThreads,
        applyWhiteBalance = config.applyWhiteBalance,
        minImageCorr = config.minImageCorr,
    )

    suspend fun loadCalibration(
        masterDarkFitsPath: String? = null,
        masterFlatFitsPath: String? = null,
        masterBiasFitsPath: String? = null,
    ): Result<Unit> = mutex.withLock {
        withContext(Dispatchers.IO) {
            ensureOpen()
            val err = AstroStackerNative.nativeLoadCalibration(
                handle = handle,
                darkFitsPath = masterDarkFitsPath,
                flatFitsPath = masterFlatFitsPath,
                biasFitsPath = masterBiasFitsPath,
            )
            if (err == null) Result.success(Unit) else Result.failure(IllegalStateException(err))
        }
    }

    suspend fun addLightFile(rawFilePath: String): FrameResult = mutex.withLock {
        withContext(Dispatchers.Default) {
            ensureOpen()
            val jsonStr = AstroStackerNative.nativeAddLightFile(handle, rawFilePath)
            json.decodeFromString(FrameResult.serializer(), jsonStr)
        }
    }

    suspend fun setFrameAccepted(frameIndex: Int, accepted: Boolean): Boolean = mutex.withLock {
        ensureOpen()
        AstroStackerNative.nativeSetFrameAccepted(handle, frameIndex, accepted)
    }

    suspend fun renderLivePreview(maxEdge: Int = 1600): Bitmap? = mutex.withLock {
        withContext(Dispatchers.Default) {
            ensureOpen()
            val dims = AstroStackerNative.nativeGetRefDimensions(handle)
            if (dims.size < 2 || dims[0] <= 0 || dims[1] <= 0) {
                return@withContext null
            }
            val refW = dims[0]
            val refH = dims[1]
            val longEdge = max(refW, refH)
            val (outW, outH) = if (longEdge <= maxEdge) {
                refW to refH
            } else {
                val scale = maxEdge.toDouble() / longEdge.toDouble()
                max(1, (refW * scale).roundToInt()) to max(1, (refH * scale).roundToInt())
            }
            val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val ok = AstroStackerNative.nativeRenderPreviewBitmap(handle, maxEdge, bmp)
            if (ok) bmp else {
                bmp.recycle()
                null
            }
        }
    }

    suspend fun finalizeAndExport(
        outFitsPath: String,
        outTiffPath: String = "",
        stretchTiff: Boolean = false,
    ): StackSummary = mutex.withLock {
        withContext(Dispatchers.Default) {
            ensureOpen()
            val jsonStr = AstroStackerNative.nativeFinalizeAndExport(
                handle = handle,
                outFitsPath = outFitsPath,
                outTiffPath = outTiffPath,
                stretchTiff = stretchTiff,
            )
            json.decodeFromString(StackSummary.serializer(), jsonStr)
        }
    }

    override fun close() {
        val h = handle
        if (h != 0L) {
            handle = 0L
            AstroStackerNative.nativeDestroySession(h)
        }
    }

    private fun ensureOpen() {
        check(handle != 0L) { "AstroStackerSession is already closed" }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun libRawVersion(): String = AstroStackerNative.nativeLibRawVersion()

        suspend fun inspectRawFile(rawPath: String): RawInspectResult = withContext(Dispatchers.Default) {
            val jsonStr = AstroStackerNative.nativeInspectRawFile(rawPath)
            json.decodeFromString(RawInspectResult.serializer(), jsonStr)
        }

        suspend fun buildMasterBias(
            rawPaths: List<String>,
            outFitsPath: String,
            kappaSigma: Float = 2.5f,
        ): Result<Unit> = withContext(Dispatchers.Default) {
            val err = AstroStackerNative.nativeBuildMasterBias(
                paths = rawPaths.toTypedArray(),
                outFitsPath = outFitsPath,
                kappaSigma = kappaSigma,
            )
            if (err == null) Result.success(Unit) else Result.failure(IllegalStateException(err))
        }

        suspend fun buildMasterDark(
            rawPaths: List<String>,
            outFitsPath: String,
            kappaSigma: Float = 2.5f,
        ): Result<Unit> = withContext(Dispatchers.Default) {
            val err = AstroStackerNative.nativeBuildMasterDark(
                paths = rawPaths.toTypedArray(),
                outFitsPath = outFitsPath,
                kappaSigma = kappaSigma,
            )
            if (err == null) Result.success(Unit) else Result.failure(IllegalStateException(err))
        }

        suspend fun buildMasterFlat(
            rawPaths: List<String>,
            outFitsPath: String,
            masterBiasFitsPath: String? = null,
            kappaSigma: Float = 2.5f,
        ): Result<Unit> = withContext(Dispatchers.Default) {
            val err = AstroStackerNative.nativeBuildMasterFlat(
                paths = rawPaths.toTypedArray(),
                masterBiasFitsPath = masterBiasFitsPath,
                outFitsPath = outFitsPath,
                kappaSigma = kappaSigma,
            )
            if (err == null) Result.success(Unit) else Result.failure(IllegalStateException(err))
        }
    }
}

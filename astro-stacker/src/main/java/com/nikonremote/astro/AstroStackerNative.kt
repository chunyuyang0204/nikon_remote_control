package com.nikonremote.astro

import android.graphics.Bitmap

internal object AstroStackerNative {
    init {
        System.loadLibrary("astro_stacker")
    }

    external fun nativeLibRawVersion(): String

    external fun nativeInspectRawFile(path: String): String

    external fun nativeBuildMasterBias(
        paths: Array<String>,
        outFitsPath: String,
        kappaSigma: Float,
    ): String?

    external fun nativeBuildMasterDark(
        paths: Array<String>,
        outFitsPath: String,
        kappaSigma: Float,
    ): String?

    external fun nativeBuildMasterFlat(
        paths: Array<String>,
        masterBiasFitsPath: String?,
        outFitsPath: String,
        kappaSigma: Float,
    ): String?

    external fun nativeCreateSession(
        demosaicMode: Int,
        stackMode: Int,
        alignmentMode: Int,
        blendMode: Int,
        kappaSigma: Float,
        minStars: Int,
        maxFwhm: Float,
        maxEccentricity: Float,
        maxRmsPx: Float,
        maxThreads: Int,
        applyWhiteBalance: Boolean,
        minImageCorr: Float,
    ): Long

    external fun nativeLoadCalibration(
        handle: Long,
        darkFitsPath: String?,
        flatFitsPath: String?,
        biasFitsPath: String?,
    ): String?

    external fun nativeAddLightFile(
        handle: Long,
        nefPath: String,
    ): String

    external fun nativeSetFrameAccepted(
        handle: Long,
        frameIndex: Int,
        accepted: Boolean,
    ): Boolean

    external fun nativeGetRefDimensions(
        handle: Long,
    ): IntArray

    external fun nativeRenderPreviewBitmap(
        handle: Long,
        maxEdge: Int,
        bitmap: Bitmap,
    ): Boolean

    external fun nativeFinalizeAndExport(
        handle: Long,
        outFitsPath: String,
        outTiffPath: String,
        stretchTiff: Boolean,
    ): String

    external fun nativeDestroySession(handle: Long)
}

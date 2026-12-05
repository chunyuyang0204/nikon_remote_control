package com.nikonremote.focus

import android.graphics.Bitmap

internal object FocusStackerNative {
    init {
        System.loadLibrary("astro_stacker")
    }

    external fun nativeCreateSession(
        alignEnabled: Boolean,
        pyramidLevels: Int,
        maxThreads: Int,
    ): Long

    external fun nativeDestroySession(handle: Long)

    external fun nativeAddBitmap(
        handle: Long,
        bitmap: Bitmap,
        frameId: String,
    ): String

    external fun nativeAddRawFile(
        handle: Long,
        rawPath: String,
        maxEdge: Int,
    ): String

    external fun nativeExtractRawPreviewJpeg(rawPath: String): ByteArray?

    external fun nativeGetRefDimensions(handle: Long): IntArray

    external fun nativeRenderPreviewBitmap(
        handle: Long,
        maxEdge: Int,
        viewMode: Int,
        outBitmap: Bitmap,
    ): Boolean

    external fun nativeExportTiff16(
        handle: Long,
        outTiffPath: String,
    ): String
}

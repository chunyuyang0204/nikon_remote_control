package com.nikonremote.focus

import kotlinx.serialization.Serializable

enum class FocusViewMode(val nativeValue: Int) {
    FUSED(0),
    DEPTH_MAP(1),
}

@Serializable
data class FocusStackConfig(
    val alignEnabled: Boolean = true,
    val pyramidLevels: Int = 5,
    val maxThreads: Int = 0,
)

@Serializable
data class FocusFrameResult(
    val frameIndex: Int = -1,
    val frameId: String = "",
    val accepted: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    val meanSharpness: Float = 0f,
    val wonPixelRatio: Float = 0f,
    val scale: Double = 1.0,
    val tx: Double = 0.0,
    val ty: Double = 0.0,
    val ncc: Double = 0.0,
    val alignSuccess: Boolean = true,
    val elapsedMs: Long = 0L,
    val message: String = "",
)

@Serializable
data class FocusStackSummary(
    val totalFrames: Int = 0,
    val acceptedFrames: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val outTiffPath: String = "",
    val success: Boolean = false,
    val message: String = "",
)

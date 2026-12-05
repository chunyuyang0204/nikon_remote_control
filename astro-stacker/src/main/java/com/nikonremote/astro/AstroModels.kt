package com.nikonremote.astro

import kotlinx.serialization.Serializable

@Serializable
enum class DemosaicMode(val nativeValue: Int) {
    MALVAR_MHC(0),
    SUPERPIXEL_BIN2(1),
}

@Serializable
data class StackConfig(
    val demosaicMode: DemosaicMode = DemosaicMode.MALVAR_MHC,
    val kappaSigma: Float = 2.5f,
    val minStars: Int = 8,
    val maxFwhm: Float = 12.0f,
    val maxEccentricity: Float = 0.75f,
    val maxRmsPx: Float = 2.0f,
    val maxThreads: Int = 0,
)

@Serializable
data class FrameResult(
    val frameIndex: Int,
    val frameId: String,
    val accepted: Boolean,
    val starCount: Int,
    val medianFwhm: Float,
    val medianEccentricity: Float,
    val bgMedian: List<Float>,
    val registrationSuccess: Boolean,
    val inlierCount: Int,
    val rmsErrorPx: Float,
    val message: String,
)

@Serializable
data class StackSummary(
    val totalFrames: Int,
    val acceptedFrames: Int,
    val rejectedFrames: Int,
    val width: Int,
    val height: Int,
    val outFitsPath: String,
    val outTiffPath: String,
    val success: Boolean,
    val message: String,
)

@Serializable
data class RawInspectResult(
    val success: Boolean,
    val width: Int,
    val height: Int,
    val bayerPattern: String,
    val whiteLevel: Float,
    val iso: Float,
    val shutterSec: Float,
    val cameraModel: String,
    val decodeMs: Long,
    val error: String,
)

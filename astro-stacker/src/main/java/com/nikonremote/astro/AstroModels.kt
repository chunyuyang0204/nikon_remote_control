package com.nikonremote.astro

import kotlinx.serialization.Serializable

@Serializable
enum class DemosaicMode(val nativeValue: Int) {
    MALVAR_MHC(0),
    SUPERPIXEL_BIN2(1),
}

@Serializable
enum class StackMode(val nativeValue: Int) {
    ASTRO(0),
    NORMAL(1),
}

@Serializable
enum class AlignmentMode(val nativeValue: Int) {
    AUTO(0),
    NONE(1),
    STAR_AFFINE(2),
    IMAGE_PYRAMID(3),
}

@Serializable
enum class BlendMode(val nativeValue: Int) {
    SIGMA_CLIP(0),
    MEAN(1),
    MAXIMUM(2),
}

@Serializable
data class StackConfig(
    val demosaicMode: DemosaicMode = DemosaicMode.MALVAR_MHC,
    val stackMode: StackMode = StackMode.ASTRO,
    val alignmentMode: AlignmentMode = AlignmentMode.AUTO,
    val blendMode: BlendMode = BlendMode.SIGMA_CLIP,
    val kappaSigma: Float = 2.5f,
    val minStars: Int = 8,
    val maxFwhm: Float = 12.0f,
    val maxEccentricity: Float = 0.75f,
    val maxRmsPx: Float = 2.0f,
    val maxThreads: Int = 0,
    val applyWhiteBalance: Boolean = false,
    val minImageCorr: Float = 0.50f,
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
    val alignmentScore: Float = 0.0f,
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

package com.nikonremote.app.focus

import android.graphics.Bitmap
import com.nikonremote.ptp.FocusDriveDirection
import java.io.File

enum class FocusViewportMode(val label: String) {
    LIVE_VIEW("实时取景"),
    FUSED_PREVIEW("实时融合"),
    DEPTH_MAP("焦点热力图"),
}

data class FocusFrameLogItem(
    val frameIndex: Int,
    val filename: String,
    val scale: Double,
    val tx: Double,
    val ty: Double,
    val wonRatio: Float,
    val elapsedMs: Long,
    val accepted: Boolean,
    val message: String,
)

data class CapturedFrameRecord(
    val index: Int,
    val jpegFile: File?,
    val rawFile: File?,
    val rawHandle: Long?,
    val jpegHandle: Long?,
)

data class FocusStackUiState(
    val viewportMode: FocusViewportMode = FocusViewportMode.LIVE_VIEW,
    val liveViewStreaming: Boolean = false,
    val liveViewFps: Float = 0f,
    val liveViewBitmap: Bitmap? = null,
    val fusedPreviewBitmap: Bitmap? = null,
    val depthMapBitmap: Bitmap? = null,
    val currentRelativeSteps: Int = 0,
    val pointASteps: Int? = null,
    val pointBSteps: Int? = null,
    val rangeMode: FocusRangeMode = FocusRangeMode.AB_RANGE,
    val stepDirection: FocusDriveDirection = FocusDriveDirection.CLOSEST_TO_INFINITY,
    val stepSize: Int = 150,
    val frameCount: Int = 10,
    val settleDelayMs: Long = 200L,
    val alignEnabled: Boolean = true,
    val backlashCompensation: Boolean = true,
    val downloadRawDuringSweep: Boolean = false,
    val previewMaxEdge: Int = 1600,
    val isRunning: Boolean = false,
    val isRefiningFullRes: Boolean = false,
    val capturedCount: Int = 0,
    val fusedCount: Int = 0,
    val targetTotalFrames: Int = 0,
    val refineProgressCurrent: Int = 0,
    val refineProgressTotal: Int = 0,
    val statusMessage: String = "连接相机后可开启 LiveView 并测试遥控微调对焦 (0x9204)。",
    val lastExportPath: String? = null,
    val frameLogs: List<FocusFrameLogItem> = emptyList(),
    val capturedRecordsCount: Int = 0,
    val canRefineFullRes: Boolean = false,
) {
    val computedPlan: FocusSweepPlan
        get() = FocusStackPlanner.computePlan(
            rangeMode = rangeMode,
            currentRelativeSteps = currentRelativeSteps,
            pointASteps = pointASteps,
            pointBSteps = pointBSteps,
            stepDirection = stepDirection,
            stepSize = stepSize,
            frameCount = frameCount,
            backlashCompensation = backlashCompensation,
        )
}

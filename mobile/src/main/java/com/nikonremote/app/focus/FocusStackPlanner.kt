package com.nikonremote.app.focus

import com.nikonremote.ptp.FocusDriveDirection
import kotlin.math.abs

enum class FocusRangeMode {
    AB_RANGE,
    STEP_COUNT,
}

data class FocusSweepPlan(
    val direction: FocusDriveDirection,
    val stepPerShot: Int,
    val totalFrames: Int,
    val preMoveDirection: FocusDriveDirection? = null,
    val preMoveSteps: Int = 0,
    val backlashOvershootSteps: Int = 0,
    val backlashReturnSteps: Int = 0,
    val warning: String? = null,
    val error: String? = null,
) {
    val isValid: Boolean get() = error == null
}

object FocusStackPlanner {

    private const val BACKLASH_STEPS = 200
    private const val MAX_PTP_STEP = 32767
    private const val MIN_FRAMES = 2
    private const val MAX_FRAMES = 100

    fun computePlan(
        rangeMode: FocusRangeMode,
        currentRelativeSteps: Int,
        pointASteps: Int?,
        pointBSteps: Int?,
        stepDirection: FocusDriveDirection,
        stepSize: Int,
        frameCount: Int,
        backlashCompensation: Boolean,
    ): FocusSweepPlan {
        val requestedFrames = frameCount.coerceIn(MIN_FRAMES, MAX_FRAMES)

        if (rangeMode == FocusRangeMode.STEP_COUNT) {
            val safeStep = stepSize.coerceIn(1, MAX_PTP_STEP)
            return FocusSweepPlan(
                direction = stepDirection,
                stepPerShot = safeStep,
                totalFrames = requestedFrames,
            )
        }

        if (pointASteps == null || pointBSteps == null) {
            return FocusSweepPlan(
                direction = stepDirection,
                stepPerShot = stepSize.coerceIn(1, MAX_PTP_STEP),
                totalFrames = requestedFrames,
                error = "请先在 LiveView 下微调对焦并分别设定起点 A 和终点 B",
            )
        }
        if (pointASteps == pointBSteps) {
            return FocusSweepPlan(
                direction = stepDirection,
                stepPerShot = 1,
                totalFrames = requestedFrames,
                error = "起点 A 与终点 B 位置相同，请至少拉开对焦距离",
            )
        }

        val totalDelta = pointBSteps - pointASteps
        val span = abs(totalDelta)
        val sweepDirection = if (totalDelta > 0) {
            FocusDriveDirection.CLOSEST_TO_INFINITY
        } else {
            FocusDriveDirection.INFINITY_TO_CLOSEST
        }

        val effectiveFrames: Int
        val warning: String?
        if (span < requestedFrames - 1) {
            effectiveFrames = (span + 1).coerceAtLeast(MIN_FRAMES)
            warning = "A/B 跨度仅 $span 步，已自动调整为 $effectiveFrames 张（每步 1 步）"
        } else {
            effectiveFrames = requestedFrames
            warning = null
        }

        val stepPerShot = (span / (effectiveFrames - 1)).coerceIn(1, MAX_PTP_STEP)
        val preDelta = pointASteps - currentRelativeSteps
        val preMoveDirection = when {
            preDelta > 0 -> FocusDriveDirection.CLOSEST_TO_INFINITY
            preDelta < 0 -> FocusDriveDirection.INFINITY_TO_CLOSEST
            else -> null
        }
        val preMoveSteps = abs(preDelta)

        val needBacklash = backlashCompensation &&
            preMoveDirection != null &&
            preMoveDirection != sweepDirection

        return FocusSweepPlan(
            direction = sweepDirection,
            stepPerShot = stepPerShot,
            totalFrames = effectiveFrames,
            preMoveDirection = preMoveDirection,
            preMoveSteps = preMoveSteps,
            backlashOvershootSteps = if (needBacklash) BACKLASH_STEPS else 0,
            backlashReturnSteps = if (needBacklash) BACKLASH_STEPS else 0,
            warning = warning,
        )
    }
}

package com.nikonremote.app.host

import com.nikonremote.shared.model.PropertyState
import java.util.Locale

sealed interface BulbPlan {
    data class NativeTimedShutter(val rawValue: Long, val targetSeconds: Int) : BulbPlan
    data class PtpBulb(val targetSeconds: Int?) : BulbPlan
}

/**
 * Chooses native timed shutter on bodies with extended shutter speeds (e.g. Zf/Z8 up to 900s)
 * when the exact duration exists in the camera's writable shutter options; otherwise falls back to PTP Bulb.
 */
fun chooseBulbPlan(
    targetSeconds: Int?,
    maxNativeShutterSec: Int,
    shutterProp: PropertyState?,
): BulbPlan {
    if (targetSeconds != null && targetSeconds in 1..maxNativeShutterSec && shutterProp?.isWritable == true) {
        val expectedRaw = (targetSeconds.toLong() shl 16) or 1L
        if (shutterProp.options.any { (it.rawValue and 0xFFFFFFFFL) == expectedRaw }) {
            return BulbPlan.NativeTimedShutter(expectedRaw, targetSeconds)
        }
    }
    return BulbPlan.PtpBulb(targetSeconds)
}

fun formatElapsedSeconds(totalSec: Int): String {
    val safe = totalSec.coerceAtLeast(0)
    val hours = safe / 3600
    val minutes = (safe % 3600) / 60
    val seconds = safe % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

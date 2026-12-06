package com.nikonremote.app.camera

import com.nikonremote.shared.model.CameraPropertyId

/** Photographer-style short labels: 1/250, 30", f/5.6, 800, +0.7. */
fun shortExposureLabel(id: CameraPropertyId, label: String): String = when (id) {
    CameraPropertyId.SHUTTER_SPEED -> when {
        label == "Bulb" -> "B"
        label == "Time" -> "T"
        label.startsWith("1/") -> label.removeSuffix("s")
        label.endsWith("s") -> label.removeSuffix("s") + "\""
        else -> label
    }
    CameraPropertyId.F_NUMBER -> label
    CameraPropertyId.ISO -> label.removePrefix("ISO ").trim()
    CameraPropertyId.EV_BIAS -> label.removeSuffix(" EV").let { if (it == "0.0") "±0" else it }
}

/** Shutter duration in seconds from a camera label ("1/250s", "30s", "1.3s"); null for Bulb/Time/unknown. */
fun shutterSeconds(label: String): Double? = when {
    label.startsWith("1/") -> label.removePrefix("1/").removeSuffix("s").toDoubleOrNull()?.let { 1.0 / it }
    label.endsWith("s") -> label.removeSuffix("s").toDoubleOrNull()
    else -> null
}

fun formatClock(totalSeconds: Int): String {
    val s = totalSeconds.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val r = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, r) else "%02d:%02d".format(m, r)
}

fun formatDurationWords(totalSeconds: Int): String {
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    return when {
        h > 0 && m > 0 -> "$h 小时 $m 分"
        h > 0 -> "$h 小时"
        totalSeconds < 60 -> "$totalSeconds 秒"
        else -> "$m 分钟"
    }
}

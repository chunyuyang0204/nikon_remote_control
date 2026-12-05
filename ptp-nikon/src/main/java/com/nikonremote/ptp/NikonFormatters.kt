package com.nikonremote.ptp

import com.nikonremote.shared.model.ExposureMode
import java.util.Locale
import kotlin.math.abs

object NikonFormatters {
    const val NIKON_SHUTTER_BULB = 0xFFFFFFFFL
    const val NIKON_SHUTTER_TIME = 0xFFFFFFFDL
    const val NIKON_SHUTTER_X200 = 0xFFFFFFFCL

    fun formatFNumber(raw: Long): String {
        val value = raw / 100.0
        return if (raw % 100L == 0L) {
            "f/${raw / 100}"
        } else {
            "f/${String.format(Locale.US, "%.1f", value)}"
        }
    }

    fun formatNikonShutterSpeed(raw: Long): String {
        val masked = raw and 0xFFFFFFFFL
        return when (masked) {
            NIKON_SHUTTER_BULB -> "Bulb"
            NIKON_SHUTTER_TIME -> "Time"
            NIKON_SHUTTER_X200 -> "X200"
            else -> {
                val numerator = (masked ushr 16) and 0xFFFFL
                val denominator = masked and 0xFFFFL
                when {
                    denominator == 0L -> PtpConstants.formatHex32(masked)
                    numerator == 0L -> "0s"
                    numerator == 1L && denominator > 1L -> "1/${denominator}s"
                    denominator == 1L -> "${numerator}s"
                    else -> {
                        val seconds = numerator.toDouble() / denominator.toDouble()
                        if (seconds >= 1.0) {
                            String.format(Locale.US, "%.1fs", seconds).replace(".0s", "s")
                        } else {
                            val recip = denominator.toDouble() / numerator.toDouble()
                            if (abs(recip - recip.toInt()) < 0.05) {
                                "1/${recip.toInt()}s"
                            } else {
                                String.format(Locale.US, "%.1fs", seconds)
                            }
                        }
                    }
                }
            }
        }
    }

    fun formatStandardExposureTime(raw: Long): String {
        val masked = raw and 0xFFFFFFFFL
        if (masked == NIKON_SHUTTER_BULB) return "Bulb"
        if (masked == 0L) return "--"
        // Standard PTP 0x500D is expressed in 0.0001 seconds (100 us)
        val seconds = masked / 10_000.0
        return if (seconds >= 1.0) {
            String.format(Locale.US, "%.1fs", seconds).replace(".0s", "s")
        } else {
            val denom = (1.0 / seconds).toInt().coerceAtLeast(1)
            "1/${denom}s"
        }
    }

    fun formatIso(raw: Long): String = "ISO $raw"

    fun formatEvBias(raw: Long): String {
        val ev = raw / 1000.0
        val sign = when {
            raw > 0L -> "+"
            raw < 0L -> "-"
            else -> ""
        }
        val rounded = String.format(Locale.US, "%.1f", abs(ev))
        return "${sign}${rounded} EV"
    }

    fun formatExposureMode(raw: Long): ExposureMode = when (raw.toInt()) {
        0x0001 -> ExposureMode.M
        0x0002 -> ExposureMode.P
        0x0003 -> ExposureMode.A
        0x0004 -> ExposureMode.S
        0x8010, 0x0000 -> ExposureMode.AUTO
        else -> ExposureMode.UNKNOWN
    }

    fun formatPropValue(propCode: Int, value: PtpPropValue): String = when (value) {
        is PtpPropValue.Text -> value.value
        is PtpPropValue.Numeric -> when (propCode) {
            PtpConstants.PropCode.F_NUMBER,
            PtpConstants.PropCode.NIKON_MOVIE_F_NUMBER -> formatFNumber(value.value)
            PtpConstants.PropCode.NIKON_SHUTTER_SPEED,
            PtpConstants.PropCode.NIKON_MOVIE_SHUTTER_SPEED -> formatNikonShutterSpeed(value.value)
            PtpConstants.PropCode.EXPOSURE_TIME -> formatStandardExposureTime(value.value)
            PtpConstants.PropCode.EXPOSURE_INDEX_ISO,
            PtpConstants.PropCode.NIKON_MOVIE_ISO -> formatIso(value.value)
            PtpConstants.PropCode.EXPOSURE_BIAS_COMPENSATION -> formatEvBias(value.value)
            PtpConstants.PropCode.EXPOSURE_PROGRAM_MODE -> formatExposureMode(value.value).label
            PtpConstants.PropCode.BATTERY_LEVEL -> "${value.value}%"
            else -> value.value.toString()
        }
    }
}

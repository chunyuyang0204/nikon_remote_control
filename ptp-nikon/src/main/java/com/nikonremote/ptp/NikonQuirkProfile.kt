package com.nikonremote.ptp

import com.nikonremote.shared.model.CameraPropertyId

enum class NikonZGeneration {
    EXPEED_6,
    EXPEED_7,
    UNKNOWN,
}

data class NikonQuirkProfile(
    val id: String,
    val displayName: String,
    val generation: NikonZGeneration,
    val maxNativeShutterSec: Int,
    val hasDualUsbC: Boolean,
    val hasMechanicalExposureDials: Boolean,
    val usbPowerWarning: String,
) {
    fun readOnlyHint(propertyId: CameraPropertyId): String {
        if (hasMechanicalExposureDials) {
            return when (propertyId) {
                CameraPropertyId.ISO -> "Zf 请将机顶 ISO 拨盘拨至 C 档"
                CameraPropertyId.SHUTTER_SPEED -> "Zf 请将快门拨盘拨至 1/3 STEP"
                CameraPropertyId.EV_BIAS -> "Zf 请将曝光补偿拨盘拨至 C 档"
                CameraPropertyId.F_NUMBER -> "请切至 M / A 档以调节光圈"
            }
        }
        return when (propertyId) {
            CameraPropertyId.F_NUMBER -> "当前曝光模式不支持调节光圈"
            CameraPropertyId.SHUTTER_SPEED -> "当前曝光模式不支持调节快门"
            CameraPropertyId.ISO -> "ISO 当前为只读（请检查自动 ISO 或模式）"
            CameraPropertyId.EV_BIAS -> "M 档或当前模式下不支持调节 EV 补偿"
        }
    }

    companion object {
        val Z5 = NikonQuirkProfile(
            id = "nikon_z5",
            displayName = "Nikon Z5 (EXPEED 6)",
            generation = NikonZGeneration.EXPEED_6,
            maxNativeShutterSec = 30,
            hasDualUsbC = false,
            hasMechanicalExposureDials = false,
            usbPowerWarning = "Z5 务必在相机 [设定菜单 -> USB 供电] 中选择关闭(OFF)，避免与手机供电冲突断连。",
        )

        val Zf = NikonQuirkProfile(
            id = "nikon_zf",
            displayName = "Nikon Zf (EXPEED 7)",
            generation = NikonZGeneration.EXPEED_7,
            maxNativeShutterSec = 900,
            hasDualUsbC = false,
            hasMechanicalExposureDials = true,
            usbPowerWarning = "Zf 需关闭 [USB 供电]，且远程调参需将机顶 ISO/EV 拨盘设为 C、快门拨盘设为 1/3 STEP。",
        )

        val Z8 = NikonQuirkProfile(
            id = "nikon_z8",
            displayName = "Nikon Z8 (EXPEED 7)",
            generation = NikonZGeneration.EXPEED_7,
            maxNativeShutterSec = 900,
            hasDualUsbC = true,
            hasMechanicalExposureDials = false,
            usbPowerWarning = "Z8 请用上方 USB 数据口连手机；下方 USB-PD 口可独立供电。长曝光 <=900s 建议优先用机身扩展快门。",
        )

        val GenericZ = NikonQuirkProfile(
            id = "nikon_z_generic",
            displayName = "Nikon Z (通用)",
            generation = NikonZGeneration.UNKNOWN,
            maxNativeShutterSec = 30,
            hasDualUsbC = false,
            hasMechanicalExposureDials = false,
            usbPowerWarning = "请确认相机 USB 模式为 MTP/PTP，且关闭机身 USB 供电。",
        )

        private val Z5_REGEX = Regex("(?i)(?:nikon\\s*)?z\\s*5(?![0-9])")
        private val ZF_REGEX = Regex("(?i)(?:nikon\\s*)?z\\s*f(?![a-z0-9])")
        private val Z8_REGEX = Regex("(?i)(?:nikon\\s*)?z\\s*8(?![0-9])")

        fun matchModel(model: String): NikonQuirkProfile = when {
            Z8_REGEX.containsMatchIn(model) -> Z8
            ZF_REGEX.containsMatchIn(model) -> Zf
            Z5_REGEX.containsMatchIn(model) -> Z5
            else -> GenericZ
        }
    }
}

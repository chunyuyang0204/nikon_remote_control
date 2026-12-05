package com.nikonremote.shared.model

import kotlinx.serialization.Serializable

@Serializable
enum class CameraConnectionState {
    DISCONNECTED,
    PERMISSION_REQUIRED,
    CONNECTING,
    CONNECTED,
    ERROR,
}

@Serializable
enum class ExposureMode(val label: String) {
    M("M"),
    A("A"),
    S("S"),
    P("P"),
    AUTO("AUTO"),
    UNKNOWN("?"),
}

@Serializable
enum class CameraPropertyId {
    F_NUMBER,
    SHUTTER_SPEED,
    ISO,
    EV_BIAS,
}

@Serializable
data class PropertyOption(
    val rawValue: Long,
    val label: String,
)

@Serializable
data class PropertyState(
    val propertyId: CameraPropertyId,
    val currentRawValue: Long? = null,
    val currentLabel: String = "--",
    val isWritable: Boolean = false,
    val readOnlyReason: String? = null,
    val options: List<PropertyOption> = emptyList(),
)

@Serializable
data class CameraCapabilities(
    val model: String,
    val serialNumber: String = "",
    val profileId: String = "generic",
    val maxNativeShutterSec: Int = 30,
    val supportsBulb: Boolean = true,
    val supportsMovie: Boolean = true,
    val properties: Map<CameraPropertyId, PropertyState> = emptyMap(),
)

@Serializable
data class CameraStateSnapshot(
    val connectionState: CameraConnectionState = CameraConnectionState.DISCONNECTED,
    val model: String = "",
    val batteryPercent: Int? = null,
    val exposureMode: ExposureMode = ExposureMode.UNKNOWN,
    val hostModeActive: Boolean = false,
    val bulbActive: Boolean = false,
    val bulbStartEpochMs: Long? = null,
    val bulbTargetSeconds: Int? = null,
    val movieRecording: Boolean = false,
    val movieStartEpochMs: Long? = null,
    val intervalActive: Boolean = false,
    val intervalCompletedShots: Int = 0,
    val intervalTotalShots: Int = 0,
    val propertyValues: Map<CameraPropertyId, PropertyState> = emptyMap(),
    val statusMessage: String = "",
    val updatedAtMs: Long = 0L,
)

@Serializable
sealed interface RemoteCommand {
    val seq: Long

    @Serializable
    data class Shutter(
        override val seq: Long,
        val withAf: Boolean = true,
    ) : RemoteCommand

    @Serializable
    data class AutoFocus(
        override val seq: Long,
    ) : RemoteCommand

    @Serializable
    data class SetProperty(
        override val seq: Long,
        val propertyId: CameraPropertyId,
        val rawValue: Long,
    ) : RemoteCommand

    @Serializable
    data class StartBulb(
        override val seq: Long,
        val targetSeconds: Int? = null,
    ) : RemoteCommand

    @Serializable
    data class StopBulb(
        override val seq: Long,
    ) : RemoteCommand

    @Serializable
    data class StartMovie(
        override val seq: Long,
    ) : RemoteCommand

    @Serializable
    data class StopMovie(
        override val seq: Long,
    ) : RemoteCommand

    @Serializable
    data class StartInterval(
        override val seq: Long,
        val intervalSeconds: Int,
        val totalShots: Int,
        val delaySeconds: Int = 0,
        val afBeforeShot: Boolean = false,
    ) : RemoteCommand

    @Serializable
    data class StopInterval(
        override val seq: Long,
    ) : RemoteCommand

    @Serializable
    data class SetHostMode(
        override val seq: Long,
        val enabled: Boolean,
    ) : RemoteCommand
}

@Serializable
data class CommandAck(
    val seq: Long,
    val success: Boolean,
    val message: String = "",
    val ptpResponseCode: Int? = null,
)

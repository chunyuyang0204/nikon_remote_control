package com.nikonremote.shared.protocol

import com.nikonremote.shared.model.CameraCapabilities
import com.nikonremote.shared.model.CameraStateSnapshot
import com.nikonremote.shared.model.CommandAck
import com.nikonremote.shared.model.RemoteCommand
import com.nikonremote.shared.model.ThumbMetadata
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json

object DataLayerCodec {

    @OptIn(ExperimentalSerializationApi::class)
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun pathFor(command: RemoteCommand): String = when (command) {
        is RemoteCommand.Shutter -> DataLayerPaths.PATH_CMD_SHUTTER
        is RemoteCommand.AutoFocus -> DataLayerPaths.PATH_CMD_AF
        is RemoteCommand.SetProperty -> DataLayerPaths.PATH_CMD_PROP_SET
        is RemoteCommand.StartBulb -> DataLayerPaths.PATH_CMD_BULB_START
        is RemoteCommand.StopBulb -> DataLayerPaths.PATH_CMD_BULB_STOP
        is RemoteCommand.StartMovie -> DataLayerPaths.PATH_CMD_MOVIE_START
        is RemoteCommand.StopMovie -> DataLayerPaths.PATH_CMD_MOVIE_STOP
        is RemoteCommand.StartInterval -> DataLayerPaths.PATH_CMD_INTERVAL_START
        is RemoteCommand.StopInterval -> DataLayerPaths.PATH_CMD_INTERVAL_STOP
        is RemoteCommand.SetHostMode -> DataLayerPaths.PATH_CMD_HOST_MODE
        is RemoteCommand.RequestSync -> DataLayerPaths.PATH_CMD_SYNC
    }

    fun encodeCommand(command: RemoteCommand): ByteArray {
        val text = when (command) {
            is RemoteCommand.Shutter -> json.encodeToString(RemoteCommand.Shutter.serializer(), command)
            is RemoteCommand.AutoFocus -> json.encodeToString(RemoteCommand.AutoFocus.serializer(), command)
            is RemoteCommand.SetProperty -> json.encodeToString(RemoteCommand.SetProperty.serializer(), command)
            is RemoteCommand.StartBulb -> json.encodeToString(RemoteCommand.StartBulb.serializer(), command)
            is RemoteCommand.StopBulb -> json.encodeToString(RemoteCommand.StopBulb.serializer(), command)
            is RemoteCommand.StartMovie -> json.encodeToString(RemoteCommand.StartMovie.serializer(), command)
            is RemoteCommand.StopMovie -> json.encodeToString(RemoteCommand.StopMovie.serializer(), command)
            is RemoteCommand.StartInterval -> json.encodeToString(RemoteCommand.StartInterval.serializer(), command)
            is RemoteCommand.StopInterval -> json.encodeToString(RemoteCommand.StopInterval.serializer(), command)
            is RemoteCommand.SetHostMode -> json.encodeToString(RemoteCommand.SetHostMode.serializer(), command)
            is RemoteCommand.RequestSync -> json.encodeToString(RemoteCommand.RequestSync.serializer(), command)
        }
        return text.encodeToByteArray()
    }

    fun decodeCommand(path: String, bytes: ByteArray): RemoteCommand {
        val text = bytes.decodeToString()
        return when (path) {
            DataLayerPaths.PATH_CMD_SHUTTER -> json.decodeFromString(RemoteCommand.Shutter.serializer(), text)
            DataLayerPaths.PATH_CMD_AF -> json.decodeFromString(RemoteCommand.AutoFocus.serializer(), text)
            DataLayerPaths.PATH_CMD_PROP_SET -> json.decodeFromString(RemoteCommand.SetProperty.serializer(), text)
            DataLayerPaths.PATH_CMD_BULB_START -> json.decodeFromString(RemoteCommand.StartBulb.serializer(), text)
            DataLayerPaths.PATH_CMD_BULB_STOP -> json.decodeFromString(RemoteCommand.StopBulb.serializer(), text)
            DataLayerPaths.PATH_CMD_MOVIE_START -> json.decodeFromString(RemoteCommand.StartMovie.serializer(), text)
            DataLayerPaths.PATH_CMD_MOVIE_STOP -> json.decodeFromString(RemoteCommand.StopMovie.serializer(), text)
            DataLayerPaths.PATH_CMD_INTERVAL_START -> json.decodeFromString(RemoteCommand.StartInterval.serializer(), text)
            DataLayerPaths.PATH_CMD_INTERVAL_STOP -> json.decodeFromString(RemoteCommand.StopInterval.serializer(), text)
            DataLayerPaths.PATH_CMD_HOST_MODE -> json.decodeFromString(RemoteCommand.SetHostMode.serializer(), text)
            DataLayerPaths.PATH_CMD_SYNC -> json.decodeFromString(RemoteCommand.RequestSync.serializer(), text)
            else -> throw IllegalArgumentException("Unsupported command path: $path")
        }
    }

    fun encodeState(snapshot: CameraStateSnapshot): String =
        json.encodeToString(CameraStateSnapshot.serializer(), snapshot)

    fun decodeState(payload: String): CameraStateSnapshot =
        json.decodeFromString(CameraStateSnapshot.serializer(), payload)

    fun encodeCapabilities(capabilities: CameraCapabilities): String =
        json.encodeToString(CameraCapabilities.serializer(), capabilities)

    fun decodeCapabilities(payload: String): CameraCapabilities =
        json.decodeFromString(CameraCapabilities.serializer(), payload)

    fun encodeAck(ack: CommandAck): ByteArray =
        json.encodeToString(CommandAck.serializer(), ack).encodeToByteArray()

    fun decodeAck(bytes: ByteArray): CommandAck =
        json.decodeFromString(CommandAck.serializer(), bytes.decodeToString())

    fun encodeThumbMeta(meta: ThumbMetadata): String =
        json.encodeToString(ThumbMetadata.serializer(), meta)

    fun decodeThumbMeta(payload: String): ThumbMetadata =
        json.decodeFromString(ThumbMetadata.serializer(), payload)
}

package com.nikonremote.shared.protocol

import com.nikonremote.shared.model.CameraCapabilities
import com.nikonremote.shared.model.CameraConnectionState
import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.CameraStateSnapshot
import com.nikonremote.shared.model.CommandAck
import com.nikonremote.shared.model.ExposureMode
import com.nikonremote.shared.model.PropertyOption
import com.nikonremote.shared.model.PropertyState
import com.nikonremote.shared.model.RemoteCommand
import com.nikonremote.shared.model.ThumbMetadata
import com.nikonremote.shared.model.mergeWithCapabilities
import com.nikonremote.shared.model.toLightweightForDataLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DataLayerCodecTest {

    @Test
    fun `all 11 RemoteCommand variants round-trip through DataLayerCodec`() {
        val commands = listOf(
            RemoteCommand.Shutter(seq = 1L, withAf = false),
            RemoteCommand.AutoFocus(seq = 2L),
            RemoteCommand.SetProperty(seq = 3L, propertyId = CameraPropertyId.SHUTTER_SPEED, rawValue = 0x000103E8L),
            RemoteCommand.StartBulb(seq = 4L, targetSeconds = 120),
            RemoteCommand.StopBulb(seq = 5L),
            RemoteCommand.StartMovie(seq = 6L),
            RemoteCommand.StopMovie(seq = 7L),
            RemoteCommand.StartInterval(seq = 8L, intervalSeconds = 10, totalShots = 50, delaySeconds = 3, afBeforeShot = true),
            RemoteCommand.StopInterval(seq = 9L),
            RemoteCommand.SetHostMode(seq = 10L, enabled = true),
            RemoteCommand.RequestSync(seq = 11L),
        )

        for (cmd in commands) {
            val path = DataLayerCodec.pathFor(cmd)
            val bytes = DataLayerCodec.encodeCommand(cmd)
            val decoded = DataLayerCodec.decodeCommand(path, bytes)
            assertEquals(cmd, decoded)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decodeCommand throws on unknown path`() {
        DataLayerCodec.decodeCommand("/cmd/unknown", "{}".encodeToByteArray())
    }

    @Test
    fun `CommandAck, CameraCapabilities, CameraStateSnapshot, and ThumbMetadata round-trip`() {
        val ack = CommandAck(seq = 42L, success = false, message = "Zf 请将快门拨盘拨至 1/3 STEP", ptpResponseCode = 0x200F)
        assertEquals(ack, DataLayerCodec.decodeAck(DataLayerCodec.encodeAck(ack)))

        val thumb = ThumbMetadata(
            summary = "f/2.8 · 1/125s · ISO 400",
            capturedAtMs = 1700000000000L,
            width = 320,
            height = 213,
            shutterLabel = "1/125s",
            fNumberLabel = "f/2.8",
            isoLabel = "ISO 400",
        )
        assertEquals(thumb, DataLayerCodec.decodeThumbMeta(DataLayerCodec.encodeThumbMeta(thumb)))

        val caps = CameraCapabilities(
            model = "Z 5",
            serialNumber = "08047108",
            profileId = "nikon_z5",
            maxNativeShutterSec = 30,
            properties = mapOf(
                CameraPropertyId.ISO to PropertyState(
                    propertyId = CameraPropertyId.ISO,
                    currentRawValue = 100L,
                    currentLabel = "ISO 100",
                    isWritable = true,
                    options = listOf(PropertyOption(100L, "ISO 100"), PropertyOption(200L, "ISO 200")),
                ),
            ),
        )
        assertEquals(caps, DataLayerCodec.decodeCapabilities(DataLayerCodec.encodeCapabilities(caps)))

        val state = CameraStateSnapshot(
            connectionState = CameraConnectionState.CONNECTED,
            model = "Z 5",
            batteryPercent = 82,
            exposureMode = ExposureMode.M,
            intervalActive = true,
            intervalCompletedShots = 5,
            intervalTotalShots = 30,
            intervalSeconds = 10,
            intervalNextShotEpochMs = 1700000010000L,
            bulbUsesNativeShutter = true,
            propertyValues = caps.properties,
            statusMessage = "已连接",
            updatedAtMs = 1700000000000L,
        )
        assertEquals(state, DataLayerCodec.decodeState(DataLayerCodec.encodeState(state)))
    }

    @Test
    fun `toLightweightForDataLayer strips options and mergeWithCapabilities restores them`() {
        val fullOptions = (1..60).map { PropertyOption(it.toLong(), "1/${it}s") }
        val caps = CameraCapabilities(
            model = "Z 8",
            maxNativeShutterSec = 900,
            properties = mapOf(
                CameraPropertyId.SHUTTER_SPEED to PropertyState(
                    propertyId = CameraPropertyId.SHUTTER_SPEED,
                    currentRawValue = 10L,
                    currentLabel = "1/10s",
                    isWritable = true,
                    options = fullOptions,
                ),
                CameraPropertyId.F_NUMBER to PropertyState(
                    propertyId = CameraPropertyId.F_NUMBER,
                    currentRawValue = 280L,
                    currentLabel = "f/2.8",
                    isWritable = true,
                    options = listOf(PropertyOption(280L, "f/2.8"), PropertyOption(400L, "f/4")),
                ),
            ),
        )

        val liveSnapshot = CameraStateSnapshot(
            connectionState = CameraConnectionState.CONNECTED,
            model = "Z 8",
            propertyValues = mapOf(
                CameraPropertyId.SHUTTER_SPEED to PropertyState(
                    propertyId = CameraPropertyId.SHUTTER_SPEED,
                    currentRawValue = 25L,
                    currentLabel = "1/25s",
                    isWritable = true,
                    options = fullOptions,
                ),
            ),
        )

        val compact = liveSnapshot.toLightweightForDataLayer()
        assertTrue(compact.propertyValues[CameraPropertyId.SHUTTER_SPEED]!!.options.isEmpty())
        val encodedBytes = DataLayerCodec.encodeState(compact).encodeToByteArray().size
        assertTrue("Expected compact state < 600B, got $encodedBytes", encodedBytes < 600)

        val merged = compact.mergeWithCapabilities(caps)
        val mergedShutter = merged.propertyValues[CameraPropertyId.SHUTTER_SPEED]!!
        assertEquals(25L, mergedShutter.currentRawValue)
        assertEquals("1/25s", mergedShutter.currentLabel)
        assertEquals(60, mergedShutter.options.size)
        assertEquals(2, merged.propertyValues[CameraPropertyId.F_NUMBER]!!.options.size)
    }
}

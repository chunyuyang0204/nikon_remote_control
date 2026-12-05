package com.nikonremote.ptp

import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.ExposureMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.ArrayDeque

class PtpCodecAndDriverTest {

    @Test
    fun `PtpReader and PtpWriter round-trip strings, signed values, and arrays`() {
        val writer = PtpWriter()
        writer.writeUint16(0x90CA)
        writer.writeUint32(0xFFFFFFFFL)
        writer.writeValue(PtpConstants.DataType.INT16, -333L)
        writer.writePtpString("Nikon Z f")
        writer.writeUint32(2L)
        writer.writeUint16(0xD100)
        writer.writeUint16(0xD1F0)

        val reader = PtpReader(writer.toByteArray())
        assertEquals(0x90CA, reader.readUint16())
        assertEquals(0xFFFFFFFFL, reader.readUint32())
        val evVal = reader.readValue(PtpConstants.DataType.INT16) as PtpPropValue.Numeric
        assertEquals(-333L, evVal.value)
        assertEquals("Nikon Z f", reader.readPtpString())
        assertArrayEquals(intArrayOf(0xD100, 0xD1F0), reader.readUint16Array())
        assertEquals(0, reader.remaining())
    }

    @Test
    fun `NikonFormatters handles F-number, Nikon shutter sentinels, fractions, and EV`() {
        assertEquals("f/2.8", NikonFormatters.formatFNumber(280L))
        assertEquals("f/8", NikonFormatters.formatFNumber(800L))
        assertEquals("Bulb", NikonFormatters.formatNikonShutterSpeed(0xFFFFFFFFL))
        assertEquals("X200", NikonFormatters.formatNikonShutterSpeed(0xFFFFFFFEL))
        assertEquals("Time", NikonFormatters.formatNikonShutterSpeed(0xFFFFFFFDL))
        assertEquals("1/1000s", NikonFormatters.formatNikonShutterSpeed(0x000103E8L))
        assertEquals("30s", NikonFormatters.formatNikonShutterSpeed(0x001E0001L))
        assertEquals("1.3s", NikonFormatters.formatNikonShutterSpeed(0x000D000AL))
        assertEquals("-0.3 EV", NikonFormatters.formatEvBias(-333L))
        assertEquals("+1.0 EV", NikonFormatters.formatEvBias(1000L))
        assertEquals("0.0 EV", NikonFormatters.formatEvBias(0L))
    }

    @Test
    fun `NikonQuirkProfile matches Z5 Zf Z8 accurately without confusing Z50`() {
        assertEquals(NikonQuirkProfile.Z5, NikonQuirkProfile.matchModel("Z 5"))
        assertEquals(NikonQuirkProfile.Z5, NikonQuirkProfile.matchModel("Nikon Z5"))
        assertEquals(NikonQuirkProfile.Zf, NikonQuirkProfile.matchModel("Z f"))
        assertEquals(NikonQuirkProfile.Z8, NikonQuirkProfile.matchModel("Z 8"))
        assertEquals(NikonQuirkProfile.GenericZ, NikonQuirkProfile.matchModel("Z 50"))
    }

    @Test
    fun `PtpDevicePropDesc parses enum and range descriptors`() {
        val w = PtpWriter()
        w.writeUint16(PtpConstants.PropCode.NIKON_SHUTTER_SPEED)
        w.writeUint16(PtpConstants.DataType.UINT32)
        w.writeUint8(0x01)
        w.writeUint32(0x0001007DL) // 1/125s
        w.writeUint32(0xFFFFFFFFL) // Bulb
        w.writeUint8(0x02) // Enum
        w.writeUint16(2)
        w.writeUint32(0x0001007DL)
        w.writeUint32(0xFFFFFFFFL)

        val desc = PtpDevicePropDesc.parse(w.toByteArray())
        assertTrue(desc.isWritable)
        assertEquals(0xFFFFFFFFL, (desc.currentValue as PtpPropValue.Numeric).value)
        val enumForm = desc.form as PtpPropForm.Enum
        assertEquals(2, enumForm.values.size)
    }

    @Test
    fun `NikonZDriver openAndInspect merges 0x90CA vendor props and handles DeviceBusy + ObjectAdded`() = runTest {
        val transport = FakePtpTransport()
        val driver = NikonZDriver(PtpSession(transport))

        // 1. OpenSession response
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 0)

        // 2. GetDeviceInfo data + response
        transport.enqueueData(PtpConstants.OpCode.GET_DEVICE_INFO, txId = 1, payload = buildFakeDeviceInfo("Z f"))
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 1)

        // 3. GetVendorPropCodes (0x90CA) data + response
        val vendorWriter = PtpWriter().apply {
            writeUint32(2L)
            writeUint16(PtpConstants.PropCode.NIKON_SHUTTER_SPEED)
            writeUint16(PtpConstants.PropCode.NIKON_APPLICATION_MODE)
        }
        transport.enqueueData(PtpConstants.OpCode.NIKON_GET_VENDOR_PROP_CODES, txId = 2, payload = vendorWriter.toByteArray())
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 2)

        val snap = driver.openAndInspect()
        assertEquals(NikonQuirkProfile.Zf, snap.quirkProfile)
        assertTrue(snap.allPropCodes.contains(PtpConstants.PropCode.NIKON_SHUTTER_SPEED))
        assertTrue(snap.allPropCodes.contains(PtpConstants.PropCode.F_NUMBER))

        // 4. Test captureToCard + DeviceBusy/0xA200 retry + ObjectAdded event
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 3)
        transport.enqueueResponse(PtpConstants.ResponseCode.NIKON_CAPTURE_BUSY, txId = 4)
        transport.enqueueResponse(PtpConstants.ResponseCode.DEVICE_BUSY, txId = 5)
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 6)
        val evtWriter = PtpWriter().apply {
            writeUint16(1)
            writeUint16(PtpConstants.EventCode.OBJECT_ADDED)
            writeUint32(0x10001234L)
        }
        transport.enqueueData(PtpConstants.OpCode.NIKON_GET_EVENT, txId = 7, payload = evtWriter.toByteArray())
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 7)

        val capture = driver.captureToCard(withAf = false, fetchObjectHandle = true)
        assertTrue(capture.response.isOk)
        assertEquals(0x10001234L, capture.objectHandle)

        // 5. Read-only hint on Zf ISO dial
        val roHint = snap.quirkProfile.readOnlyHint(CameraPropertyId.ISO)
        assertTrue(roHint.contains("C"))
        assertFalse(NikonFormatters.formatExposureMode(0x0001L) != ExposureMode.M)

        // 6. Test PtpObjectInfo.parse & streaming downloadObjectToFile
        val infoWriter = PtpWriter().apply {
            writeUint32(0x00010001L) // storageId
            writeUint16(0x3000)      // objectFormat (NEF)
            writeUint16(0)           // protectionStatus
            writeUint32(4096L)       // compressedSize
            writeUint16(0x3801)      // thumbFormat
            writeUint32(1024L)       // thumbCompressedSize
            writeUint32(160L)        // thumbPixWidth
            writeUint32(120L)        // thumbPixHeight
            writeUint32(6016L)       // imagePixWidth
            writeUint32(4016L)       // imagePixHeight
            writeUint32(14L)         // imageBitDepth
            writeUint32(0L)          // parentObject
            writeUint16(0)           // associationType
            writeUint32(0L)          // associationDesc
            writeUint32(1L)          // sequenceNumber
            writePtpString("DSC_0001.NEF")
            writePtpString("20261205T001000")
        }
        transport.enqueueData(PtpConstants.OpCode.GET_OBJECT_INFO, txId = 7, payload = infoWriter.toByteArray())
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 7)

        val objInfo = driver.getObjectInfo(0x10001234L)!!
        assertTrue(objInfo.isNef)
        assertEquals("DSC_0001.NEF", objInfo.filename)
        assertEquals(6016L, objInfo.imagePixWidth)
        assertEquals(4016L, objInfo.imagePixHeight)

        val fakeNefBytes = ByteArray(128 * 1024) { (it % 251).toByte() }
        transport.enqueueData(PtpConstants.OpCode.GET_OBJECT, txId = 8, payload = fakeNefBytes)
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 8)
        val tmpDir = Files.createTempDirectory("ptp_stream_test").toFile()
        try {
            val destFile = File(tmpDir, "test_pull.nef")
            val dl = driver.downloadObjectToFile(0x10001234L, destFile)
            assertTrue(dl.response.isOk)
            assertEquals(fakeNefBytes.size.toLong(), dl.bytesWritten)
            assertArrayEquals(fakeNefBytes, destFile.readBytes())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `NikonZDriver probes 0xD100 directly when 0x90CA is absent and supports setExposureMode`() = runTest {
        val transport = FakePtpTransport()
        val driver = NikonZDriver(PtpSession(transport))

        // 1. OpenSession
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 0)
        // 2. GetDeviceInfo WITHOUT 0x90CA (like Nikon Z8)
        transport.enqueueData(
            PtpConstants.OpCode.GET_DEVICE_INFO,
            txId = 1,
            payload = buildFakeDeviceInfo("Z 8", includeVendorPropOpcode = false),
        )
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 1)
        // 3. Direct probe of 0xD100 during openAndInspect
        val shutterDesc = PtpWriter().apply {
            writeUint16(PtpConstants.PropCode.NIKON_SHUTTER_SPEED)
            writeUint16(PtpConstants.DataType.UINT32)
            writeUint8(0x01)
            writeUint32(0x0001007DL)
            writeUint32(0xFFFFFFFFL)
            writeUint8(0x02)
            writeUint16(2)
            writeUint32(0x0001007DL)
            writeUint32(0xFFFFFFFFL)
        }
        transport.enqueueData(PtpConstants.OpCode.GET_DEVICE_PROP_DESC, txId = 2, payload = shutterDesc.toByteArray())
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 2)

        val snap = driver.openAndInspect()
        assertEquals(NikonQuirkProfile.Z8, snap.quirkProfile)

        // 4. setExposureMode(M) -> fetches 0x500E desc, writes 0x0001, refreshes 0x500E desc
        fun modeDescPayload(cur: Int): ByteArray = PtpWriter().apply {
            writeUint16(PtpConstants.PropCode.EXPOSURE_PROGRAM_MODE)
            writeUint16(PtpConstants.DataType.UINT16)
            writeUint8(0x01)
            writeUint16(0x0002)
            writeUint16(cur)
            writeUint8(0x02)
            writeUint16(2)
            writeUint16(0x0001)
            writeUint16(0x0002)
        }.toByteArray()

        transport.enqueueData(PtpConstants.OpCode.GET_DEVICE_PROP_DESC, txId = 3, payload = modeDescPayload(0x0002))
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 3)
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 4)
        transport.enqueueData(PtpConstants.OpCode.GET_DEVICE_PROP_DESC, txId = 5, payload = modeDescPayload(0x0001))
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 5)

        val modeResp = driver.setExposureMode(ExposureMode.M)
        assertTrue(modeResp.isOk)

        // Verify setExposureMode cleared stale 0xD100 cache, so setProperty refreshes 0xD100 and writes 0xFFFFFFFF
        transport.enqueueData(PtpConstants.OpCode.GET_DEVICE_PROP_DESC, txId = 6, payload = shutterDesc.toByteArray())
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 6)
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 7)
        val setShutterResp = driver.setProperty(CameraPropertyId.SHUTTER_SPEED, NikonFormatters.NIKON_SHUTTER_BULB)
        assertTrue(setShutterResp.isOk)
    }

    @Test
    fun `mfDrive encodes direction and clamped steps, and auto-starts LiveView on 0xA004`() = runTest {
        val transport = FakePtpTransport()
        val driver = NikonZDriver(PtpSession(transport))

        // 1. Direct mfDrive(INFINITY_TO_CLOSEST, 50000 -> clamped 32767) + DeviceReady
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 0)
        transport.enqueueResponse(PtpConstants.ResponseCode.DEVICE_BUSY, txId = 1)
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 2)
        val okResp = driver.mfDrive(FocusDriveDirection.INFINITY_TO_CLOSEST, 50_000)
        assertTrue(okResp.isOk)

        val cmdParams = readCommandParams(transport.sentContainers[0])
        assertEquals(1L, cmdParams[0])
        assertEquals(32767L, cmdParams[1])

        // 2. mfDriveWithAutoLiveView recovers from 0xA004 -> StartLiveView -> DeviceReady -> MfDrive -> DeviceReady
        transport.enqueueResponse(PtpConstants.ResponseCode.NIKON_INVALID_STATUS, txId = 3)
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 4) // StartLiveView
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 5) // DeviceReady
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 6) // MfDrive retry
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 7) // DeviceReady

        val autoResp = driver.mfDriveWithAutoLiveView(FocusDriveDirection.CLOSEST_TO_INFINITY, 250)
        assertTrue(autoResp.isOk)
        val retryParams = readCommandParams(transport.sentContainers[6])
        assertEquals(2L, retryParams[0])
        assertEquals(250L, retryParams[1])
    }

    @Test
    fun `getLiveViewImage strips 384-byte binary header with decoy FF D8 00`() = runTest {
        val transport = FakePtpTransport()
        val driver = NikonZDriver(PtpSession(transport))

        val header = ByteArray(384) { 0x11 }
        header[20] = 0xFF.toByte()
        header[21] = 0xD8.toByte()
        header[22] = 0x00.toByte()
        val jpegPayload = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0xFF.toByte(), 0xD9.toByte(),
        )
        transport.enqueueData(PtpConstants.OpCode.NIKON_GET_LIVE_VIEW_IMG, txId = 0, payload = header + jpegPayload)
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 0)

        val frame = driver.getLiveViewImage()!!
        assertEquals(384, frame.headerSize)
        assertArrayEquals(jpegPayload, frame.jpegBytes)
    }

    @Test
    fun `captureToCardCollectingHandles collects both JPEG and NEF objects`() = runTest {
        val transport = FakePtpTransport()
        val driver = NikonZDriver(PtpSession(transport))

        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 0) // InitiateCaptureRecInMedia
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 1) // DeviceReady

        val evtWriter = PtpWriter().apply {
            writeUint16(2)
            writeUint16(PtpConstants.EventCode.OBJECT_ADDED)
            writeUint32(0x10000001L)
            writeUint16(PtpConstants.EventCode.OBJECT_ADDED)
            writeUint32(0x10000002L)
        }
        transport.enqueueData(PtpConstants.OpCode.NIKON_GET_EVENT, txId = 2, payload = evtWriter.toByteArray())
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 2)

        fun buildObjInfo(format: Int, name: String): ByteArray = PtpWriter().apply {
            writeUint32(0x00010001L)
            writeUint16(format)
            writeUint16(0)
            writeUint32(4096L)
            writeUint16(0x3801)
            writeUint32(1024L)
            writeUint32(160L)
            writeUint32(120L)
            writeUint32(6016L)
            writeUint32(4016L)
            writeUint32(8L)
            writeUint32(0L)
            writeUint16(0)
            writeUint32(0L)
            writeUint32(1L)
            writePtpString(name)
            writePtpString("20261205T001000")
        }.toByteArray()

        transport.enqueueData(
            PtpConstants.OpCode.GET_OBJECT_INFO,
            txId = 3,
            payload = buildObjInfo(PtpConstants.ObjectFormat.EXIF_JPEG, "DSC_0001.JPG"),
        )
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 3)
        transport.enqueueData(
            PtpConstants.OpCode.GET_OBJECT_INFO,
            txId = 4,
            payload = buildObjInfo(PtpConstants.ObjectFormat.UNDEFINED, "DSC_0001.NEF"),
        )
        transport.enqueueResponse(PtpConstants.ResponseCode.OK, txId = 4)

        val res = driver.captureToCardCollectingHandles(withAf = false)
        assertTrue(res.response.isOk)
        assertEquals(2, res.objects.size)
        assertTrue(res.objects[0].isJpeg)
        assertFalse(res.objects[0].isRaw)
        assertEquals("DSC_0001.JPG", res.objects[0].filename)
        assertTrue(res.objects[1].isRaw)
        assertFalse(res.objects[1].isJpeg)
        assertEquals("DSC_0001.NEF", res.objects[1].filename)
    }

    private fun readCommandParams(container: ByteArray): LongArray {
        val r = PtpReader(container)
        r.readUint32() // len
        r.readUint16() // type
        r.readUint16() // code
        r.readUint32() // txId
        val count = r.remaining() / 4
        return LongArray(count) { r.readUint32() }
    }

    private fun buildFakeDeviceInfo(model: String, includeVendorPropOpcode: Boolean = true): ByteArray {
        val w = PtpWriter()
        w.writeUint16(100) // standardVersion
        w.writeUint32(0x0000000AL) // vendorExtensionId
        w.writeUint16(100)
        w.writePtpString("Nikon")
        w.writeUint16(0)
        // operationsSupported
        val ops = buildList {
            add(PtpConstants.OpCode.GET_DEVICE_INFO)
            add(PtpConstants.OpCode.OPEN_SESSION)
            if (includeVendorPropOpcode) {
                add(PtpConstants.OpCode.NIKON_GET_VENDOR_PROP_CODES)
            }
            add(PtpConstants.OpCode.NIKON_INITIATE_CAPTURE_REC_IN_MEDIA)
            add(PtpConstants.OpCode.NIKON_DEVICE_READY)
            add(PtpConstants.OpCode.NIKON_GET_EVENT)
        }.toIntArray()
        w.writeUint32(ops.size.toLong())
        ops.forEach { w.writeUint16(it) }
        // eventsSupported
        w.writeUint32(0L)
        // devicePropertiesSupported
        w.writeUint32(2L)
        w.writeUint16(PtpConstants.PropCode.F_NUMBER)
        w.writeUint16(PtpConstants.PropCode.EXPOSURE_INDEX_ISO)
        // captureFormats & imageFormats
        w.writeUint32(0L)
        w.writeUint32(0L)
        w.writePtpString("Nikon Corporation")
        w.writePtpString(model)
        w.writePtpString("V1.20")
        w.writePtpString("1234567")
        return w.toByteArray()
    }

    private class FakePtpTransport : PtpTransport {
        override val description: String = "FakePTP"
        val sentContainers = mutableListOf<ByteArray>()
        private val incoming = ArrayDeque<ByteArray>()

        fun enqueueData(opCode: Int, txId: Int, payload: ByteArray) {
            incoming.addLast(
                PtpWriter.buildContainer(
                    type = PtpConstants.ContainerType.DATA,
                    code = opCode,
                    transactionId = txId,
                    payload = payload,
                ),
            )
        }

        fun enqueueResponse(code: Int, txId: Int, params: LongArray = longArrayOf()) {
            incoming.addLast(
                PtpWriter.buildContainer(
                    type = PtpConstants.ContainerType.RESPONSE,
                    code = code,
                    transactionId = txId,
                    params = params,
                ),
            )
        }

        override fun sendContainer(bytes: ByteArray, timeoutMs: Int) {
            sentContainers.add(bytes)
        }

        override fun receiveContainer(timeoutMs: Int): ByteArray {
            return incoming.removeFirst()
        }

        override fun close() {}
    }
}

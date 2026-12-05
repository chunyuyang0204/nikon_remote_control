package com.nikonremote.ptp

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

class UsbPtpTransport private constructor(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val bulkOut: UsbEndpoint,
    private val bulkIn: UsbEndpoint,
    override val description: String,
) : PtpTransport {

    private val closed = AtomicBoolean(false)

    override fun sendContainer(bytes: ByteArray, timeoutMs: Int) {
        check(!closed.get()) { "USB PTP transport is closed" }
        var offset = 0
        while (offset < bytes.size) {
            val chunkLen = minOf(MAX_BULK_CHUNK, bytes.size - offset)
            val chunk = if (offset == 0 && chunkLen == bytes.size) {
                bytes
            } else {
                bytes.copyOfRange(offset, offset + chunkLen)
            }
            val written = connection.bulkTransfer(bulkOut, chunk, chunk.size, timeoutMs)
            if (written <= 0) {
                throw IOException("USB bulk OUT failed: written=$written, offset=$offset/${bytes.size}")
            }
            offset += written
        }
    }

    override fun receiveContainer(timeoutMs: Int): ByteArray {
        check(!closed.get()) { "USB PTP transport is closed" }
        val firstBuf = ByteArray(READ_CHUNK_SIZE)
        var firstRead = 0
        var emptyRetries = 0
        while (firstRead == 0) {
            val n = connection.bulkTransfer(bulkIn, firstBuf, firstBuf.size, timeoutMs)
            if (n < 0) {
                throw IOException("USB bulk IN failed: code=$n (timeout=${timeoutMs}ms)")
            }
            if (n == 0) {
                emptyRetries++
                if (emptyRetries > 3) {
                    throw IOException("USB bulk IN returned 0 bytes repeatedly")
                }
            } else {
                firstRead = n
            }
        }
        if (firstRead < 12) {
            throw IOException("Truncated PTP container header: $firstRead bytes")
        }

        val totalLength = (firstBuf[0].toInt() and 0xFF) or
            ((firstBuf[1].toInt() and 0xFF) shl 8) or
            ((firstBuf[2].toInt() and 0xFF) shl 16) or
            ((firstBuf[3].toInt() and 0xFF) shl 24)

        if (totalLength < 12 || totalLength > MAX_CONTAINER_SIZE) {
            throw IOException("Invalid PTP container length: $totalLength")
        }

        val full = ByteArray(totalLength)
        val initialCopy = minOf(firstRead, totalLength)
        System.arraycopy(firstBuf, 0, full, 0, initialCopy)
        var received = initialCopy

        val tailBuf = ByteArray(READ_CHUNK_SIZE)
        while (received < totalLength) {
            val remaining = totalLength - received
            val toRead = minOf(tailBuf.size, remaining)
            val n = connection.bulkTransfer(bulkIn, tailBuf, toRead, timeoutMs)
            if (n <= 0) {
                throw IOException("USB bulk IN failed mid-container: n=$n, received=$received/$totalLength")
            }
            System.arraycopy(tailBuf, 0, full, received, n)
            received += n
        }
        return full
    }

    override fun receiveContainerTo(output: OutputStream, timeoutMs: Int): PtpStreamedContainer {
        check(!closed.get()) { "USB PTP transport is closed" }
        val firstBuf = ByteArray(READ_CHUNK_SIZE)
        var firstRead = 0
        var emptyRetries = 0
        while (firstRead == 0) {
            val n = connection.bulkTransfer(bulkIn, firstBuf, firstBuf.size, timeoutMs)
            if (n < 0) {
                throw IOException("USB bulk IN failed: code=$n (timeout=${timeoutMs}ms)")
            }
            if (n == 0) {
                emptyRetries++
                if (emptyRetries > 3) {
                    throw IOException("USB bulk IN returned 0 bytes repeatedly")
                }
            } else {
                firstRead = n
            }
        }
        if (firstRead < 12) {
            throw IOException("Truncated PTP container header: $firstRead bytes")
        }

        val totalLength = (firstBuf[0].toLong() and 0xFFL) or
            ((firstBuf[1].toLong() and 0xFFL) shl 8) or
            ((firstBuf[2].toLong() and 0xFFL) shl 16) or
            ((firstBuf[3].toLong() and 0xFFL) shl 24)
        val type = (firstBuf[4].toInt() and 0xFF) or ((firstBuf[5].toInt() and 0xFF) shl 8)
        val code = (firstBuf[6].toInt() and 0xFF) or ((firstBuf[7].toInt() and 0xFF) shl 8)
        val txId = (firstBuf[8].toInt() and 0xFF) or
            ((firstBuf[9].toInt() and 0xFF) shl 8) or
            ((firstBuf[10].toInt() and 0xFF) shl 16) or
            ((firstBuf[11].toInt() and 0xFF) shl 24)

        if (totalLength < 12L || totalLength > MAX_STREAM_CONTAINER_SIZE) {
            throw IOException("Invalid streamed PTP container length: $totalLength")
        }

        val initialTotal = minOf(firstRead.toLong(), totalLength).toInt()
        var received = initialTotal.toLong()

        if (type != PtpConstants.ContainerType.DATA) {
            val full = ByteArray(totalLength.toInt())
            System.arraycopy(firstBuf, 0, full, 0, initialTotal)
            val tailBuf = ByteArray(READ_CHUNK_SIZE)
            while (received < totalLength) {
                val toRead = minOf(tailBuf.size.toLong(), totalLength - received).toInt()
                val n = connection.bulkTransfer(bulkIn, tailBuf, toRead, timeoutMs)
                if (n <= 0) {
                    throw IOException("USB bulk IN failed mid-container: n=$n, received=$received/$totalLength")
                }
                System.arraycopy(tailBuf, 0, full, received.toInt(), n)
                received += n
            }
            return PtpStreamedContainer(
                type = type,
                code = code,
                transactionId = txId,
                payloadBytes = if (full.size > 12) full.copyOfRange(12, full.size) else ByteArray(0),
            )
        }

        val firstPayloadLen = initialTotal - 12
        if (firstPayloadLen > 0) {
            output.write(firstBuf, 12, firstPayloadLen)
        }
        val chunkBuf = ByteArray(READ_CHUNK_SIZE)
        var midEmptyRetries = 0
        while (received < totalLength) {
            val toRead = minOf(chunkBuf.size.toLong(), totalLength - received).toInt()
            val n = connection.bulkTransfer(bulkIn, chunkBuf, toRead, timeoutMs)
            if (n < 0) {
                throw IOException("USB bulk IN failed mid-stream: n=$n, received=$received/$totalLength")
            }
            if (n == 0) {
                midEmptyRetries++
                if (midEmptyRetries > 3) {
                    throw IOException("USB bulk IN returned 0 bytes mid-stream: received=$received/$totalLength")
                }
                continue
            }
            midEmptyRetries = 0
            output.write(chunkBuf, 0, n)
            received += n
        }
        output.flush()
        return PtpStreamedContainer(
            type = type,
            code = code,
            transactionId = txId,
            streamedByteCount = totalLength - 12L,
        )
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            try {
                connection.releaseInterface(usbInterface)
            } catch (_: Throwable) {
            }
            try {
                connection.close()
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        private const val MAX_BULK_CHUNK = 16 * 1024
        private const val READ_CHUNK_SIZE = 16 * 1024
        private const val MAX_CONTAINER_SIZE = 32 * 1024 * 1024
        private const val MAX_STREAM_CONTAINER_SIZE = 512L * 1024L * 1024L

        fun open(usbManager: UsbManager, device: UsbDevice): UsbPtpTransport {
            val selected = selectPtpInterface(device)
                ?: throw IOException("No PTP Still Imaging or Bulk IN/OUT interface found on ${device.deviceName}")
            val (iface, bulkIn, bulkOut) = selected
            val connection = usbManager.openDevice(device)
                ?: throw IOException("UsbManager.openDevice returned null (missing permission?)")
            if (!connection.claimInterface(iface, true)) {
                connection.close()
                throw IOException("Failed to claim USB interface ${iface.id}")
            }
            val label = buildString {
                append(device.productName ?: device.deviceName)
                append(" (VID=")
                append(PtpConstants.formatHex16(device.vendorId))
                append(", PID=")
                append(PtpConstants.formatHex16(device.productId))
                append(")")
            }
            return UsbPtpTransport(connection, iface, bulkOut, bulkIn, label)
        }

        private fun selectPtpInterface(device: UsbDevice): Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? {
            var fallback: Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? = null
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                var bulkIn: UsbEndpoint? = null
                var bulkOut: UsbEndpoint? = null
                for (e in 0 until iface.endpointCount) {
                    val ep = iface.getEndpoint(e)
                    if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                        if (ep.direction == UsbConstants.USB_DIR_IN && bulkIn == null) {
                            bulkIn = ep
                        } else if (ep.direction == UsbConstants.USB_DIR_OUT && bulkOut == null) {
                            bulkOut = ep
                        }
                    }
                }
                if (bulkIn != null && bulkOut != null) {
                    val candidate = Triple(iface, bulkIn, bulkOut)
                    if (iface.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE) {
                        return candidate
                    }
                    if (fallback == null) {
                        fallback = candidate
                    }
                }
            }
            return fallback
        }
    }
}

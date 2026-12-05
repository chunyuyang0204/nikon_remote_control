package com.nikonremote.ptp

import java.io.OutputStream

data class PtpStreamedContainer(
    val type: Int,
    val code: Int,
    val transactionId: Int,
    val payloadBytes: ByteArray = ByteArray(0),
    val streamedByteCount: Long = 0L,
)

interface PtpTransport {
    val description: String

    @Throws(Exception::class)
    fun sendContainer(bytes: ByteArray, timeoutMs: Int = 5000)

    @Throws(Exception::class)
    fun receiveContainer(timeoutMs: Int = 5000): ByteArray

    @Throws(Exception::class)
    fun receiveContainerTo(output: OutputStream, timeoutMs: Int = 30_000): PtpStreamedContainer {
        val raw = receiveContainer(timeoutMs)
        val r = PtpReader(raw)
        r.readUint32()
        val type = r.readUint16()
        val code = r.readUint16()
        val txId = r.readInt32()
        val payloadLen = (raw.size - 12).coerceAtLeast(0)
        return if (type == PtpConstants.ContainerType.DATA) {
            if (payloadLen > 0) {
                output.write(raw, 12, payloadLen)
                output.flush()
            }
            PtpStreamedContainer(
                type = type,
                code = code,
                transactionId = txId,
                streamedByteCount = payloadLen.toLong(),
            )
        } else {
            PtpStreamedContainer(
                type = type,
                code = code,
                transactionId = txId,
                payloadBytes = if (payloadLen > 0) raw.copyOfRange(12, raw.size) else ByteArray(0),
            )
        }
    }

    fun close()
}

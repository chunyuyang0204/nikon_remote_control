package com.nikonremote.ptp

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PtpReader(private val bytes: ByteArray, offset: Int = 0) {
    private var pos = offset

    fun position(): Int = pos
    fun remaining(): Int = (bytes.size - pos).coerceAtLeast(0)

    fun readInt8(): Int {
        ensureRemaining(1)
        return bytes[pos++].toInt()
    }

    fun readUint8(): Int {
        ensureRemaining(1)
        return bytes[pos++].toInt() and 0xFF
    }

    fun readInt16(): Int {
        ensureRemaining(2)
        val b0 = bytes[pos++].toInt() and 0xFF
        val b1 = bytes[pos++].toInt() shl 8
        return (b1 or b0).toShort().toInt()
    }

    fun readUint16(): Int {
        ensureRemaining(2)
        val b0 = bytes[pos++].toInt() and 0xFF
        val b1 = bytes[pos++].toInt() and 0xFF
        return b0 or (b1 shl 8)
    }

    fun readInt32(): Int {
        ensureRemaining(4)
        val b0 = bytes[pos++].toInt() and 0xFF
        val b1 = bytes[pos++].toInt() and 0xFF
        val b2 = bytes[pos++].toInt() and 0xFF
        val b3 = bytes[pos++].toInt() and 0xFF
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    fun readUint32(): Long = readInt32().toLong() and 0xFFFFFFFFL

    fun readInt64(): Long {
        ensureRemaining(8)
        var res = 0L
        for (i in 0 until 8) {
            res = res or ((bytes[pos++].toLong() and 0xFFL) shl (i * 8))
        }
        return res
    }

    fun readBytes(length: Int): ByteArray {
        ensureRemaining(length)
        val out = bytes.copyOfRange(pos, pos + length)
        pos += length
        return out
    }

    fun readPtpString(): String {
        val charCount = readUint8()
        if (charCount == 0) return ""
        val sb = StringBuilder(charCount)
        for (i in 0 until charCount) {
            val ch = readUint16().toChar()
            if (i < charCount - 1 || ch != '\u0000') {
                if (ch != '\u0000') sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun readUint16Array(): IntArray {
        val count = readUint32().toInt()
        require(count in 0..65535) { "Unreasonable uint16 array count: $count" }
        return IntArray(count) { readUint16() }
    }

    fun readUint32Array(): LongArray {
        val count = readUint32().toInt()
        require(count in 0..65535) { "Unreasonable uint32 array count: $count" }
        return LongArray(count) { readUint32() }
    }

    fun readValue(dataType: Int): PtpPropValue {
        return when (dataType) {
            PtpConstants.DataType.INT8 -> PtpPropValue.Numeric(readInt8().toLong(), dataType)
            PtpConstants.DataType.UINT8 -> PtpPropValue.Numeric(readUint8().toLong(), dataType)
            PtpConstants.DataType.INT16 -> PtpPropValue.Numeric(readInt16().toLong(), dataType)
            PtpConstants.DataType.UINT16 -> PtpPropValue.Numeric(readUint16().toLong(), dataType)
            PtpConstants.DataType.INT32 -> PtpPropValue.Numeric(readInt32().toLong(), dataType)
            PtpConstants.DataType.UINT32 -> PtpPropValue.Numeric(readUint32(), dataType)
            PtpConstants.DataType.INT64,
            PtpConstants.DataType.UINT64 -> PtpPropValue.Numeric(readInt64(), dataType)
            PtpConstants.DataType.STRING -> PtpPropValue.Text(readPtpString(), dataType)
            else -> throw IllegalArgumentException("Unsupported PTP dataType: ${PtpConstants.formatHex16(dataType)}")
        }
    }

    private fun ensureRemaining(needed: Int) {
        if (remaining() < needed) {
            throw IndexOutOfBoundsException(
                "PTP buffer underflow: needed=$needed, remaining=${remaining()}, pos=$pos, total=${bytes.size}",
            )
        }
    }
}

class PtpWriter(initialCapacity: Int = 64) {
    private val stream = ByteArrayOutputStream(initialCapacity)

    fun writeUint8(value: Int) {
        stream.write(value and 0xFF)
    }

    fun writeUint16(value: Int) {
        stream.write(value and 0xFF)
        stream.write((value ushr 8) and 0xFF)
    }

    fun writeUint32(value: Long) {
        stream.write((value and 0xFFL).toInt())
        stream.write(((value ushr 8) and 0xFFL).toInt())
        stream.write(((value ushr 16) and 0xFFL).toInt())
        stream.write(((value ushr 24) and 0xFFL).toInt())
    }

    fun writeInt64(value: Long) {
        for (i in 0 until 8) {
            stream.write(((value ushr (i * 8)) and 0xFFL).toInt())
        }
    }

    fun writeBytes(data: ByteArray) {
        stream.write(data)
    }

    fun writePtpString(value: String) {
        if (value.isEmpty()) {
            writeUint8(0)
            return
        }
        val chars = value.toCharArray()
        val totalUnits = (chars.size + 1).coerceAtMost(255)
        writeUint8(totalUnits)
        for (i in 0 until totalUnits - 1) {
            writeUint16(chars[i].code)
        }
        writeUint16(0)
    }

    fun writeValue(dataType: Int, rawValue: Long) {
        when (dataType) {
            PtpConstants.DataType.INT8,
            PtpConstants.DataType.UINT8 -> writeUint8(rawValue.toInt())
            PtpConstants.DataType.INT16,
            PtpConstants.DataType.UINT16 -> writeUint16(rawValue.toInt())
            PtpConstants.DataType.INT32,
            PtpConstants.DataType.UINT32 -> writeUint32(rawValue)
            PtpConstants.DataType.INT64,
            PtpConstants.DataType.UINT64 -> writeInt64(rawValue)
            else -> throw IllegalArgumentException("Unsupported numeric PTP dataType: ${PtpConstants.formatHex16(dataType)}")
        }
    }

    fun toByteArray(): ByteArray = stream.toByteArray()

    companion object {
        fun buildContainer(
            type: Int,
            code: Int,
            transactionId: Int,
            params: LongArray = longArrayOf(),
            payload: ByteArray? = null,
        ): ByteArray {
            val payloadSize = payload?.size ?: (params.size * 4)
            val totalLength = 12 + payloadSize
            val buf = ByteBuffer.allocate(totalLength).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(totalLength)
            buf.putShort(type.toShort())
            buf.putShort(code.toShort())
            buf.putInt(transactionId)
            if (payload != null) {
                buf.put(payload)
            } else {
                for (p in params) {
                    buf.putInt(p.toInt())
                }
            }
            return buf.array()
        }
    }
}

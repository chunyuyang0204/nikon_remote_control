package com.nikonremote.ptp

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class PtpSession(
    private val transport: PtpTransport,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val logHook: ((PtpLogEntry) -> Unit)? = null,
) {
    private val mutex = Mutex()
    private val txCounter = AtomicInteger(0)

    private val _logs = MutableSharedFlow<PtpLogEntry>(replay = 0, extraBufferCapacity = 256)
    val logs: SharedFlow<PtpLogEntry> = _logs.asSharedFlow()

    fun resetTransactionCounter() {
        txCounter.set(0)
    }

    suspend fun execute(
        opCode: Int,
        params: LongArray = longArrayOf(),
        dataOut: ByteArray? = null,
        timeoutMs: Int = 5000,
        quietLog: Boolean = false,
    ): PtpResponse = mutex.withLock {
        withContext(dispatcher) {
            val startMs = System.currentTimeMillis()
            val txId = if (opCode == PtpConstants.OpCode.OPEN_SESSION) {
                txCounter.set(0)
                0
            } else {
                txCounter.incrementAndGet()
            }

            val cmdPacket = PtpWriter.buildContainer(
                type = PtpConstants.ContainerType.COMMAND,
                code = opCode,
                transactionId = txId,
                params = params,
            )
            transport.sendContainer(cmdPacket, timeoutMs)

            if (dataOut != null) {
                val dataPacket = PtpWriter.buildContainer(
                    type = PtpConstants.ContainerType.DATA,
                    code = opCode,
                    transactionId = txId,
                    payload = dataOut,
                )
                transport.sendContainer(dataPacket, timeoutMs)
            }

            var dataPayload: ByteArray? = null
            var container = transport.receiveContainer(timeoutMs)
            var parsed = parseContainer(container)

            if (parsed.type == PtpConstants.ContainerType.DATA) {
                dataPayload = parsed.payload
                container = transport.receiveContainer(timeoutMs)
                parsed = parseContainer(container)
            }

            if (parsed.type != PtpConstants.ContainerType.RESPONSE) {
                throw IOException(
                    "Unexpected PTP container type=${PtpConstants.formatHex16(parsed.type)} " +
                        "for ${PtpConstants.OpCode.nameOf(opCode)}",
                )
            }

            val respParams = decodeResponseParams(parsed.payload)
            val response = PtpResponse(
                code = parsed.code,
                transactionId = parsed.transactionId,
                params = respParams,
                data = dataPayload,
            )

            val elapsed = System.currentTimeMillis() - startMs
            val isErr = !response.isOk &&
                response.code != PtpConstants.ResponseCode.SESSION_ALREADY_OPEN &&
                response.code != PtpConstants.ResponseCode.DEVICE_BUSY
            if (!quietLog || isErr) {
                val paramDesc = if (params.isEmpty()) "" else params.joinToString(",", "(", ")") {
                    PtpConstants.formatHex32(it)
                }
                val msg = "${PtpConstants.OpCode.nameOf(opCode)}[${PtpConstants.formatHex16(opCode)}]$paramDesc " +
                    "-> ${PtpConstants.ResponseCode.nameOf(response.code)}[${PtpConstants.formatHex16(response.code)}] " +
                    "data=${dataPayload?.size ?: 0}B (${elapsed}ms)"
                emitLog("PTP", msg, isError = isErr)
            }

            response
        }
    }

    fun emitLog(tag: String, message: String, isError: Boolean = false) {
        val entry = PtpLogEntry(System.currentTimeMillis(), tag, message, isError)
        _logs.tryEmit(entry)
        logHook?.invoke(entry)
    }

    fun close() {
        transport.close()
    }

    private data class RawContainer(
        val type: Int,
        val code: Int,
        val transactionId: Int,
        val payload: ByteArray,
    )

    private fun parseContainer(bytes: ByteArray): RawContainer {
        val r = PtpReader(bytes)
        r.readUint32() // length already verified by transport
        val type = r.readUint16()
        val code = r.readUint16()
        val txId = r.readInt32()
        val payload = if (r.remaining() > 0) r.readBytes(r.remaining()) else ByteArray(0)
        return RawContainer(type, code, txId, payload)
    }

    private fun decodeResponseParams(payload: ByteArray): LongArray {
        val count = payload.size / 4
        if (count == 0) return longArrayOf()
        val r = PtpReader(payload)
        return LongArray(count) { r.readUint32() }
    }
}

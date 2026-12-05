package com.nikonremote.ptp

interface PtpTransport {
    val description: String

    @Throws(Exception::class)
    fun sendContainer(bytes: ByteArray, timeoutMs: Int = 5000)

    @Throws(Exception::class)
    fun receiveContainer(timeoutMs: Int = 5000): ByteArray

    fun close()
}

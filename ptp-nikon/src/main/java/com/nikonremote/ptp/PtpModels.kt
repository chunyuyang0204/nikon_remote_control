package com.nikonremote.ptp

sealed interface PtpPropValue {
    val dataType: Int

    data class Numeric(
        val value: Long,
        override val dataType: Int,
    ) : PtpPropValue

    data class Text(
        val value: String,
        override val dataType: Int = PtpConstants.DataType.STRING,
    ) : PtpPropValue
}

data class PtpResponse(
    val code: Int,
    val transactionId: Int,
    val params: LongArray,
    val data: ByteArray?,
) {
    val isOk: Boolean get() = code == PtpConstants.ResponseCode.OK
}

data class PtpDeviceInfo(
    val standardVersion: Int,
    val vendorExtensionId: Long,
    val vendorExtensionVersion: Int,
    val vendorExtensionDesc: String,
    val functionalMode: Int,
    val operationsSupported: IntArray,
    val eventsSupported: IntArray,
    val devicePropertiesSupported: IntArray,
    val captureFormats: IntArray,
    val imageFormats: IntArray,
    val manufacturer: String,
    val model: String,
    val deviceVersion: String,
    val serialNumber: String,
) {
    fun supportsOperation(opCode: Int): Boolean = operationsSupported.contains(opCode)
    fun supportsProperty(propCode: Int): Boolean = devicePropertiesSupported.contains(propCode)

    companion object {
        fun parse(bytes: ByteArray): PtpDeviceInfo {
            val r = PtpReader(bytes)
            val standardVersion = r.readUint16()
            val vendorExtensionId = r.readUint32()
            val vendorExtensionVersion = r.readUint16()
            val vendorExtensionDesc = r.readPtpString()
            val functionalMode = r.readUint16()
            val operations = r.readUint16Array()
            val events = r.readUint16Array()
            val deviceProps = r.readUint16Array()
            val captureFormats = r.readUint16Array()
            val imageFormats = r.readUint16Array()
            val manufacturer = r.readPtpString()
            val model = r.readPtpString()
            val deviceVersion = r.readPtpString()
            val serialNumber = r.readPtpString()
            return PtpDeviceInfo(
                standardVersion = standardVersion,
                vendorExtensionId = vendorExtensionId,
                vendorExtensionVersion = vendorExtensionVersion,
                vendorExtensionDesc = vendorExtensionDesc,
                functionalMode = functionalMode,
                operationsSupported = operations,
                eventsSupported = events,
                devicePropertiesSupported = deviceProps,
                captureFormats = captureFormats,
                imageFormats = imageFormats,
                manufacturer = manufacturer,
                model = model,
                deviceVersion = deviceVersion,
                serialNumber = serialNumber,
            )
        }
    }
}

sealed interface PtpPropForm {
    data object None : PtpPropForm

    data class Range(
        val min: PtpPropValue,
        val max: PtpPropValue,
        val step: PtpPropValue,
    ) : PtpPropForm

    data class Enum(
        val values: List<PtpPropValue>,
    ) : PtpPropForm
}

data class PtpDevicePropDesc(
    val propertyCode: Int,
    val dataType: Int,
    val getSet: Int,
    val factoryDefault: PtpPropValue,
    val currentValue: PtpPropValue,
    val formFlag: Int,
    val form: PtpPropForm,
) {
    val isWritable: Boolean get() = getSet == 0x01

    companion object {
        fun parse(bytes: ByteArray): PtpDevicePropDesc {
            val r = PtpReader(bytes)
            val propCode = r.readUint16()
            val dataType = r.readUint16()
            val getSet = r.readUint8()
            val factoryDefault = r.readValue(dataType)
            val currentValue = r.readValue(dataType)
            val formFlag = if (r.remaining() > 0) r.readUint8() else 0
            val form = when (formFlag) {
                0x01 -> {
                    val min = r.readValue(dataType)
                    val max = r.readValue(dataType)
                    val step = r.readValue(dataType)
                    PtpPropForm.Range(min, max, step)
                }
                0x02 -> {
                    val count = r.readUint16()
                    val values = List(count) { r.readValue(dataType) }
                    PtpPropForm.Enum(values)
                }
                else -> PtpPropForm.None
            }
            return PtpDevicePropDesc(
                propertyCode = propCode,
                dataType = dataType,
                getSet = getSet,
                factoryDefault = factoryDefault,
                currentValue = currentValue,
                formFlag = formFlag,
                form = form,
            )
        }
    }
}

data class PtpEvent(
    val code: Int,
    val param: Long,
) {
    companion object {
        fun parseNikonEvents(bytes: ByteArray): List<PtpEvent> {
            if (bytes.size < 2) return emptyList()
            val r = PtpReader(bytes)
            val count = r.readUint16()
            val events = ArrayList<PtpEvent>(count.coerceAtMost(64))
            for (i in 0 until count) {
                if (r.remaining() < 6) break
                val code = r.readUint16()
                val param = r.readUint32()
                events.add(PtpEvent(code, param))
            }
            return events
        }
    }
}

data class PtpObjectInfo(
    val storageId: Long,
    val objectFormat: Int,
    val protectionStatus: Int,
    val compressedSize: Long,
    val thumbFormat: Int,
    val thumbCompressedSize: Long,
    val imagePixWidth: Long,
    val imagePixHeight: Long,
    val filename: String,
    val captureDate: String,
) {
    val isNef: Boolean
        get() = filename.endsWith(".NEF", ignoreCase = true) || objectFormat == 0x3000

    companion object {
        fun parse(bytes: ByteArray): PtpObjectInfo {
            val r = PtpReader(bytes)
            val storageId = r.readUint32()
            val objectFormat = r.readUint16()
            val protectionStatus = r.readUint16()
            val compressedSize = r.readUint32()
            val thumbFormat = r.readUint16()
            val thumbCompressedSize = r.readUint32()
            r.readUint32() // thumbPixWidth
            r.readUint32() // thumbPixHeight
            val imagePixWidth = r.readUint32()
            val imagePixHeight = r.readUint32()
            r.readUint32() // imageBitDepth
            r.readUint32() // parentObject
            r.readUint16() // associationType
            r.readUint32() // associationDesc
            r.readUint32() // sequenceNumber
            val filename = if (r.remaining() > 0) r.readPtpString() else ""
            val captureDate = if (r.remaining() > 0) r.readPtpString() else ""
            return PtpObjectInfo(
                storageId = storageId,
                objectFormat = objectFormat,
                protectionStatus = protectionStatus,
                compressedSize = compressedSize,
                thumbFormat = thumbFormat,
                thumbCompressedSize = thumbCompressedSize,
                imagePixWidth = imagePixWidth,
                imagePixHeight = imagePixHeight,
                filename = filename,
                captureDate = captureDate,
            )
        }
    }
}

data class PtpLogEntry(
    val timestampMs: Long,
    val tag: String,
    val message: String,
    val isError: Boolean = false,
)

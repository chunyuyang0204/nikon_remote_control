package com.nikonremote.ptp

object PtpConstants {
    const val NIKON_USB_VENDOR_ID = 0x04B0 // 1200

    object ContainerType {
        const val COMMAND = 0x0001
        const val DATA = 0x0002
        const val RESPONSE = 0x0003
        const val EVENT = 0x0004
    }

    object OpCode {
        const val GET_DEVICE_INFO = 0x1001
        const val OPEN_SESSION = 0x1002
        const val CLOSE_SESSION = 0x1003
        const val GET_STORAGE_IDS = 0x1004
        const val GET_OBJECT_HANDLES = 0x1007
        const val GET_OBJECT_INFO = 0x1008
        const val GET_OBJECT = 0x1009
        const val GET_THUMB = 0x100A
        const val INITIATE_CAPTURE = 0x100E
        const val GET_DEVICE_PROP_DESC = 0x1014
        const val GET_DEVICE_PROP_VALUE = 0x1015
        const val SET_DEVICE_PROP_VALUE = 0x1016
        const val GET_PARTIAL_OBJECT = 0x101B

        // Nikon vendor extensions
        const val NIKON_CAPTURE = 0x90C0
        const val NIKON_AF_DRIVE = 0x90C1
        const val NIKON_CHANGE_CAMERA_MODE = 0x90C2
        const val NIKON_GET_EVENT = 0x90C7
        const val NIKON_DEVICE_READY = 0x90C8
        const val NIKON_GET_VENDOR_PROP_CODES = 0x90CA
        const val NIKON_START_LIVE_VIEW = 0x9201
        const val NIKON_END_LIVE_VIEW = 0x9202
        const val NIKON_GET_LIVE_VIEW_IMG = 0x9203
        const val NIKON_MF_DRIVE = 0x9204
        const val NIKON_CHANGE_AF_AREA = 0x9205
        const val NIKON_AF_DRIVE_CANCEL = 0x9206
        const val NIKON_INITIATE_CAPTURE_REC_IN_MEDIA = 0x9207
        const val NIKON_START_MOVIE_REC_IN_CARD = 0x920A
        const val NIKON_END_MOVIE_REC_IN_CARD = 0x920B
        const val NIKON_TERMINATE_CAPTURE = 0x920C

        fun nameOf(code: Int): String = when (code) {
            GET_DEVICE_INFO -> "GetDeviceInfo"
            OPEN_SESSION -> "OpenSession"
            CLOSE_SESSION -> "CloseSession"
            GET_STORAGE_IDS -> "GetStorageIDs"
            GET_OBJECT_HANDLES -> "GetObjectHandles"
            GET_OBJECT_INFO -> "GetObjectInfo"
            GET_OBJECT -> "GetObject"
            GET_THUMB -> "GetThumb"
            INITIATE_CAPTURE -> "InitiateCapture"
            GET_DEVICE_PROP_DESC -> "GetDevicePropDesc"
            GET_DEVICE_PROP_VALUE -> "GetDevicePropValue"
            SET_DEVICE_PROP_VALUE -> "SetDevicePropValue"
            GET_PARTIAL_OBJECT -> "GetPartialObject"
            NIKON_CAPTURE -> "Nikon_Capture"
            NIKON_AF_DRIVE -> "Nikon_AfDrive"
            NIKON_CHANGE_CAMERA_MODE -> "Nikon_ChangeCameraMode"
            NIKON_GET_EVENT -> "Nikon_GetEvent"
            NIKON_DEVICE_READY -> "Nikon_DeviceReady"
            NIKON_GET_VENDOR_PROP_CODES -> "Nikon_GetVendorPropCodes"
            NIKON_START_LIVE_VIEW -> "Nikon_StartLiveView"
            NIKON_END_LIVE_VIEW -> "Nikon_EndLiveView"
            NIKON_GET_LIVE_VIEW_IMG -> "Nikon_GetLiveViewImg"
            NIKON_MF_DRIVE -> "Nikon_MfDrive"
            NIKON_CHANGE_AF_AREA -> "Nikon_ChangeAfArea"
            NIKON_AF_DRIVE_CANCEL -> "Nikon_AfDriveCancel"
            NIKON_INITIATE_CAPTURE_REC_IN_MEDIA -> "Nikon_InitiateCaptureRecInMedia"
            NIKON_START_MOVIE_REC_IN_CARD -> "Nikon_StartMovieRecInCard"
            NIKON_END_MOVIE_REC_IN_CARD -> "Nikon_EndMovieRecInCard"
            NIKON_TERMINATE_CAPTURE -> "Nikon_TerminateCapture"
            else -> "Op_${formatHex16(code)}"
        }
    }

    object ResponseCode {
        const val OK = 0x2001
        const val GENERAL_ERROR = 0x2002
        const val SESSION_NOT_OPEN = 0x2003
        const val INVALID_TRANSACTION_ID = 0x2004
        const val OPERATION_NOT_SUPPORTED = 0x2005
        const val PARAMETER_NOT_SUPPORTED = 0x2006
        const val INCOMPLETE_TRANSFER = 0x2007
        const val INVALID_STORAGE_ID = 0x2008
        const val INVALID_OBJECT_HANDLE = 0x2009
        const val DEVICE_PROP_NOT_SUPPORTED = 0x200A
        const val INVALID_OBJECT_FORMAT_CODE = 0x200B
        const val STORE_FULL = 0x200C
        const val OBJECT_WRITE_PROTECTED = 0x200D
        const val STORE_READ_ONLY = 0x200E
        const val ACCESS_DENIED = 0x200F
        const val NO_THUMBNAIL_PRESENT = 0x2010
        const val DEVICE_BUSY = 0x2019
        const val INVALID_DEVICE_PROP_FORMAT = 0x201B
        const val INVALID_DEVICE_PROP_VALUE = 0x201C
        const val INVALID_PARAMETER = 0x201D
        const val SESSION_ALREADY_OPEN = 0x201E

        // Nikon vendor response codes
        const val NIKON_HARDWARE_ERROR = 0xA001
        const val NIKON_OUT_OF_FOCUS = 0xA002
        const val NIKON_CHANGE_CAMERA_MODE_FAILED = 0xA003
        const val NIKON_INVALID_STATUS = 0xA004
        const val NIKON_CAPTURE_BUSY = 0xA200

        fun nameOf(code: Int): String = when (code) {
            OK -> "OK"
            GENERAL_ERROR -> "GeneralError"
            SESSION_NOT_OPEN -> "SessionNotOpen"
            INVALID_TRANSACTION_ID -> "InvalidTransactionID"
            OPERATION_NOT_SUPPORTED -> "OperationNotSupported"
            PARAMETER_NOT_SUPPORTED -> "ParameterNotSupported"
            INCOMPLETE_TRANSFER -> "IncompleteTransfer"
            INVALID_STORAGE_ID -> "InvalidStorageID"
            INVALID_OBJECT_HANDLE -> "InvalidObjectHandle"
            DEVICE_PROP_NOT_SUPPORTED -> "DevicePropNotSupported"
            INVALID_OBJECT_FORMAT_CODE -> "InvalidObjectFormatCode"
            STORE_FULL -> "StoreFull"
            OBJECT_WRITE_PROTECTED -> "ObjectWriteProtected"
            STORE_READ_ONLY -> "StoreReadOnly"
            ACCESS_DENIED -> "AccessDenied"
            NO_THUMBNAIL_PRESENT -> "NoThumbnailPresent"
            DEVICE_BUSY -> "DeviceBusy"
            INVALID_DEVICE_PROP_FORMAT -> "InvalidDevicePropFormat"
            INVALID_DEVICE_PROP_VALUE -> "InvalidDevicePropValue"
            INVALID_PARAMETER -> "InvalidParameter"
            SESSION_ALREADY_OPEN -> "SessionAlreadyOpen"
            NIKON_HARDWARE_ERROR -> "Nikon_HardwareError"
            NIKON_OUT_OF_FOCUS -> "Nikon_OutOfFocus"
            NIKON_CHANGE_CAMERA_MODE_FAILED -> "Nikon_ChangeCameraModeFailed"
            NIKON_INVALID_STATUS -> "Nikon_InvalidStatus"
            NIKON_CAPTURE_BUSY -> "Nikon_CaptureBusy"
            else -> "Resp_${formatHex16(code)}"
        }
    }

    object EventCode {
        const val OBJECT_ADDED = 0x4002
        const val DEVICE_PROP_CHANGED = 0x4006
        const val CAPTURE_COMPLETE = 0x400D
        const val NIKON_OBJECT_ADDED_IN_SDRAM = 0xC101
        const val NIKON_CAPTURE_COMPLETE_REC_IN_MEDIA = 0xC102

        fun nameOf(code: Int): String = when (code) {
            OBJECT_ADDED -> "ObjectAdded"
            DEVICE_PROP_CHANGED -> "DevicePropChanged"
            CAPTURE_COMPLETE -> "CaptureComplete"
            NIKON_OBJECT_ADDED_IN_SDRAM -> "Nikon_ObjectAddedInSdram"
            NIKON_CAPTURE_COMPLETE_REC_IN_MEDIA -> "Nikon_CaptureCompleteRecInMedia"
            else -> "Event_${formatHex16(code)}"
        }
    }

    object PropCode {
        const val BATTERY_LEVEL = 0x5001
        const val WHITE_BALANCE = 0x5005
        const val F_NUMBER = 0x5007
        const val EXPOSURE_TIME = 0x500D
        const val EXPOSURE_PROGRAM_MODE = 0x500E
        const val EXPOSURE_INDEX_ISO = 0x500F
        const val EXPOSURE_BIAS_COMPENSATION = 0x5010
        const val AUTO_ISO = 0xD054
        const val NIKON_SHUTTER_SPEED = 0xD100
        const val NIKON_MOVIE_F_NUMBER = 0xD1A2
        const val NIKON_MOVIE_ISO = 0xD1A4
        const val NIKON_LIVE_VIEW_SELECTOR = 0xD1A6
        const val NIKON_MOVIE_SHUTTER_SPEED = 0xD1A8
        const val NIKON_APPLICATION_MODE = 0xD1F0
        const val NIKON_RECORDING_MEDIA = 0xD1F1

        fun nameOf(code: Int): String = when (code) {
            BATTERY_LEVEL -> "BatteryLevel"
            WHITE_BALANCE -> "WhiteBalance"
            F_NUMBER -> "FNumber"
            EXPOSURE_TIME -> "ExposureTime"
            EXPOSURE_PROGRAM_MODE -> "ExposureProgramMode"
            EXPOSURE_INDEX_ISO -> "ISO"
            EXPOSURE_BIAS_COMPENSATION -> "ExposureBias"
            AUTO_ISO -> "AutoISO"
            NIKON_SHUTTER_SPEED -> "Nikon_ShutterSpeed"
            NIKON_MOVIE_F_NUMBER -> "Nikon_MovieFNumber"
            NIKON_MOVIE_ISO -> "Nikon_MovieISO"
            NIKON_LIVE_VIEW_SELECTOR -> "Nikon_LiveViewSelector"
            NIKON_MOVIE_SHUTTER_SPEED -> "Nikon_MovieShutterSpeed"
            NIKON_APPLICATION_MODE -> "Nikon_ApplicationMode"
            NIKON_RECORDING_MEDIA -> "Nikon_RecordingMedia"
            else -> "Prop_${formatHex16(code)}"
        }
    }

    object ObjectFormat {
        const val UNDEFINED = 0x3000
        const val EXIF_JPEG = 0x3801
        const val TIFF_EP = 0x3808
        const val DNG = 0x3811
    }

    object DataType {
        const val UNDEF = 0x0000
        const val INT8 = 0x0001
        const val UINT8 = 0x0002
        const val INT16 = 0x0003
        const val UINT16 = 0x0004
        const val INT32 = 0x0005
        const val UINT32 = 0x0006
        const val INT64 = 0x0007
        const val UINT64 = 0x0008
        const val STRING = 0xFFFF
    }

    fun formatHex16(value: Int): String =
        "0x" + (value and 0xFFFF).toString(16).uppercase().padStart(4, '0')

    fun formatHex32(value: Long): String =
        "0x" + (value and 0xFFFFFFFFL).toString(16).uppercase().padStart(8, '0')
}

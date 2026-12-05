package com.nikonremote.shared.protocol

object DataLayerPaths {
    const val CAPABILITY_PHONE_HOST = "nikon_camera_host"
    const val CAPABILITY_WATCH_CONTROLLER = "nikon_watch_controller"

    const val PATH_CAPABILITIES = "/camera/capabilities"
    const val PATH_STATE = "/camera/state"
    const val PATH_THUMB = "/camera/thumb"

    const val PATH_CMD_SHUTTER = "/cmd/shutter"
    const val PATH_CMD_AF = "/cmd/af"
    const val PATH_CMD_PROP_SET = "/cmd/prop/set"
    const val PATH_CMD_BULB_START = "/cmd/bulb/start"
    const val PATH_CMD_BULB_STOP = "/cmd/bulb/stop"
    const val PATH_CMD_MOVIE_START = "/cmd/movie/start"
    const val PATH_CMD_MOVIE_STOP = "/cmd/movie/stop"
    const val PATH_CMD_INTERVAL_START = "/cmd/interval/start"
    const val PATH_CMD_INTERVAL_STOP = "/cmd/interval/stop"
    const val PATH_CMD_HOST_MODE = "/cmd/host_mode"
    const val PATH_CMD_SYNC = "/cmd/sync"
    const val PATH_CMD_ACK = "/cmd/ack"

    const val ASSET_THUMB_IMAGE = "thumb_image"
    const val KEY_THUMB_META = "thumb_meta"
    const val KEY_PAYLOAD_JSON = "payload_json"
    const val KEY_UPDATED_AT = "updated_at"
}

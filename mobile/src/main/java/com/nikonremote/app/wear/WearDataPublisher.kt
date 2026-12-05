package com.nikonremote.app.wear

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.nikonremote.shared.model.CameraCapabilities
import com.nikonremote.shared.model.CameraStateSnapshot
import com.nikonremote.shared.model.CommandAck
import com.nikonremote.shared.model.ThumbMetadata
import com.nikonremote.shared.model.toLightweightForDataLayer
import com.nikonremote.shared.protocol.DataLayerCodec
import com.nikonremote.shared.protocol.DataLayerPaths
import kotlinx.coroutines.tasks.await
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

data class ConnectedWatchNode(
    val id: String,
    val displayName: String,
    val isNearby: Boolean,
)

class WearDataPublisher(context: Context) {

    private val appContext = context.applicationContext
    private val dataClient = Wearable.getDataClient(appContext)
    private val messageClient = Wearable.getMessageClient(appContext)
    private val nodeClient = Wearable.getNodeClient(appContext)

    suspend fun publishCapabilities(capabilities: CameraCapabilities) {
        try {
            val payload = DataLayerCodec.encodeCapabilities(capabilities)
            val request = PutDataMapRequest.create(DataLayerPaths.PATH_CAPABILITIES).apply {
                dataMap.putString(DataLayerPaths.KEY_PAYLOAD_JSON, payload)
                dataMap.putLong(DataLayerPaths.KEY_UPDATED_AT, System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()
            dataClient.putDataItem(request).await()
        } catch (t: Throwable) {
            Log.w(TAG, "publishCapabilities skipped: ${t.message}")
        }
    }

    suspend fun publishState(snapshot: CameraStateSnapshot) {
        try {
            val compact = snapshot.toLightweightForDataLayer()
            val payload = DataLayerCodec.encodeState(compact)
            val request = PutDataMapRequest.create(DataLayerPaths.PATH_STATE).apply {
                dataMap.putString(DataLayerPaths.KEY_PAYLOAD_JSON, payload)
                dataMap.putLong(DataLayerPaths.KEY_UPDATED_AT, snapshot.updatedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis())
            }.asPutDataRequest().setUrgent()
            dataClient.putDataItem(request).await()
        } catch (t: Throwable) {
            Log.w(TAG, "publishState skipped: ${t.message}")
        }
    }

    suspend fun publishThumbnail(rawJpegBytes: ByteArray, meta: ThumbMetadata) {
        try {
            val prepared = scaleThumbnailForWatch(rawJpegBytes)
            val finalMeta = if (prepared.width > 0 && prepared.height > 0) {
                meta.copy(width = prepared.width, height = prepared.height)
            } else {
                meta
            }
            val asset = Asset.createFromBytes(prepared.jpegBytes)
            val request = PutDataMapRequest.create(DataLayerPaths.PATH_THUMB).apply {
                dataMap.putAsset(DataLayerPaths.ASSET_THUMB_IMAGE, asset)
                dataMap.putString(DataLayerPaths.KEY_THUMB_META, DataLayerCodec.encodeThumbMeta(finalMeta))
                dataMap.putLong(DataLayerPaths.KEY_UPDATED_AT, finalMeta.capturedAtMs)
            }.asPutDataRequest().setUrgent()
            dataClient.putDataItem(request).await()
        } catch (t: Throwable) {
            Log.w(TAG, "publishThumbnail skipped: ${t.message}")
        }
    }

    suspend fun sendAck(nodeId: String, ack: CommandAck) {
        try {
            val bytes = DataLayerCodec.encodeAck(ack)
            messageClient.sendMessage(nodeId, DataLayerPaths.PATH_CMD_ACK, bytes).await()
        } catch (t: Throwable) {
            Log.w(TAG, "sendAck to $nodeId failed: ${t.message}")
        }
    }

    suspend fun queryConnectedWatches(): List<ConnectedWatchNode> = try {
        nodeClient.connectedNodes.await().map { node ->
            ConnectedWatchNode(
                id = node.id,
                displayName = node.displayName,
                isNearby = node.isNearby,
            )
        }
    } catch (t: Throwable) {
        Log.w(TAG, "queryConnectedWatches skipped: ${t.message}")
        emptyList()
    }

    private data class ScaledThumb(
        val jpegBytes: ByteArray,
        val width: Int,
        val height: Int,
    )

    private fun scaleThumbnailForWatch(rawBytes: ByteArray): ScaledThumb {
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            ?: return ScaledThumb(rawBytes, 0, 0)
        val maxEdge = max(decoded.width, decoded.height)
        val scaled = if (maxEdge > MAX_THUMB_EDGE_PX && maxEdge > 0) {
            val ratio = MAX_THUMB_EDGE_PX.toFloat() / maxEdge.toFloat()
            val targetW = (decoded.width * ratio).roundToInt().coerceAtLeast(1)
            val targetH = (decoded.height * ratio).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }
        return try {
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 75, baos)
            var out = baos.toByteArray()
            if (out.size > TARGET_MAX_BYTES) {
                baos.reset()
                scaled.compress(Bitmap.CompressFormat.JPEG, 58, baos)
                out = baos.toByteArray()
            }
            ScaledThumb(out, scaled.width, scaled.height)
        } finally {
            scaled.recycle()
        }
    }

    companion object {
        private const val TAG = "WearDataPublisher"
        private const val MAX_THUMB_EDGE_PX = 320
        private const val TARGET_MAX_BYTES = 28 * 1024
    }
}

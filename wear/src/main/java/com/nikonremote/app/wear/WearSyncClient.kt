package com.nikonremote.app.wear

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.nikonremote.shared.model.CameraCapabilities
import com.nikonremote.shared.model.CameraStateSnapshot
import com.nikonremote.shared.model.CommandAck
import com.nikonremote.shared.model.RemoteCommand
import com.nikonremote.shared.model.ThumbMetadata
import com.nikonremote.shared.protocol.DataLayerCodec
import com.nikonremote.shared.protocol.DataLayerPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

data class WearSyncSnapshot(
    val phoneReachable: Boolean = false,
    val phoneNodeId: String? = null,
    val phoneNodeName: String? = null,
    val capabilities: CameraCapabilities? = null,
    val cameraState: CameraStateSnapshot = CameraStateSnapshot(),
    val thumbBitmap: Bitmap? = null,
    val thumbMeta: ThumbMetadata? = null,
    val lastThumbTimestampMs: Long = 0L,
)

class WearSyncClient(context: Context) {

    private val appContext = context.applicationContext
    private val dataClient = Wearable.getDataClient(appContext)
    private val messageClient = Wearable.getMessageClient(appContext)
    private val capabilityClient = Wearable.getCapabilityClient(appContext)
    private val nodeClient = Wearable.getNodeClient(appContext)

    private val clientScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _snapshot = MutableStateFlow(WearSyncSnapshot())
    val snapshot: StateFlow<WearSyncSnapshot> = _snapshot.asStateFlow()

    private val _acks = MutableSharedFlow<CommandAck>(extraBufferCapacity = 16)
    val acks: SharedFlow<CommandAck> = _acks.asSharedFlow()

    private var started = false

    private val dataListener = DataClient.OnDataChangedListener { events: DataEventBuffer ->
        val items = mutableListOf<DataItem>()
        try {
            for (event in events) {
                if (event.type == DataEvent.TYPE_CHANGED) {
                    event.dataItem.freeze()?.let { items.add(it) }
                }
            }
        } finally {
            events.release()
        }
        if (items.isNotEmpty()) {
            clientScope.launch {
                for (item in items) {
                    processDataItem(item)
                }
            }
        }
    }

    private val messageListener = MessageClient.OnMessageReceivedListener { event: MessageEvent ->
        if (event.path == DataLayerPaths.PATH_CMD_ACK) {
            try {
                val ack = DataLayerCodec.decodeAck(event.data)
                _acks.tryEmit(ack)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to decode CommandAck: ${t.message}")
            }
        }
    }

    private val capabilityListener = CapabilityClient.OnCapabilityChangedListener { info: CapabilityInfo ->
        updateFromNodes(info.nodes.toList())
    }

    fun start() {
        if (started) return
        started = true
        dataClient.addListener(dataListener)
        messageClient.addListener(messageListener)
        capabilityClient.addListener(capabilityListener, DataLayerPaths.CAPABILITY_PHONE_HOST)
        refreshInitialData()
    }

    fun stop() {
        if (!started) return
        started = false
        dataClient.removeListener(dataListener)
        messageClient.removeListener(messageListener)
        capabilityClient.removeListener(capabilityListener)
    }

    fun close() {
        stop()
        clientScope.cancel()
    }

    fun refreshPhoneReachability() {
        clientScope.launch {
            refreshPhoneNodeInternal()
        }
    }

    suspend fun sendCommand(command: RemoteCommand): Boolean {
        val nodeId = _snapshot.value.phoneNodeId ?: refreshPhoneNodeInternal()
        if (nodeId == null) {
            return false
        }
        return try {
            val path = DataLayerCodec.pathFor(command)
            val payload = DataLayerCodec.encodeCommand(command)
            messageClient.sendMessage(nodeId, path, payload).await()
            true
        } catch (t: Throwable) {
            Log.w(TAG, "sendCommand failed: ${t.message}")
            refreshPhoneNodeInternal()
            false
        }
    }

    private fun refreshInitialData() {
        clientScope.launch {
            refreshPhoneNodeInternal()
            try {
                val buffer = dataClient.dataItems.await()
                val items = mutableListOf<DataItem>()
                try {
                    for (item in buffer) {
                        item.freeze()?.let { items.add(it) }
                    }
                } finally {
                    buffer.release()
                }
                for (item in items) {
                    processDataItem(item)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to read initial dataItems: ${t.message}")
            }
        }
    }

    private suspend fun refreshPhoneNodeInternal(): String? {
        return try {
            val capInfo = capabilityClient
                .getCapability(DataLayerPaths.CAPABILITY_PHONE_HOST, CapabilityClient.FILTER_REACHABLE)
                .await()
            val capNodes = capInfo.nodes.toList()
            val nodes = if (capNodes.isNotEmpty()) {
                capNodes
            } else {
                nodeClient.connectedNodes.await()
            }
            updateFromNodes(nodes)
            pickBestNode(nodes)?.id
        } catch (t: Throwable) {
            Log.w(TAG, "refreshPhoneNode failed: ${t.message}")
            try {
                val nodes = nodeClient.connectedNodes.await()
                updateFromNodes(nodes)
                pickBestNode(nodes)?.id
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun updateFromNodes(nodes: List<Node>) {
        val best = pickBestNode(nodes)
        _snapshot.update {
            it.copy(
                phoneReachable = best != null,
                phoneNodeId = best?.id,
                phoneNodeName = best?.displayName,
            )
        }
    }

    private fun pickBestNode(nodes: List<Node>): Node? =
        nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()

    private suspend fun processDataItem(item: DataItem) {
        val path = item.uri.path ?: return
        try {
            val dataMap = DataMapItem.fromDataItem(item).dataMap
            when (path) {
                DataLayerPaths.PATH_CAPABILITIES -> {
                    val json = dataMap.getString(DataLayerPaths.KEY_PAYLOAD_JSON) ?: return
                    val caps = DataLayerCodec.decodeCapabilities(json)
                    _snapshot.update { it.copy(capabilities = caps) }
                }
                DataLayerPaths.PATH_STATE -> {
                    val json = dataMap.getString(DataLayerPaths.KEY_PAYLOAD_JSON) ?: return
                    val state = DataLayerCodec.decodeState(json)
                    _snapshot.update { it.copy(cameraState = state) }
                }
                DataLayerPaths.PATH_THUMB -> {
                    val updatedAt = dataMap.getLong(DataLayerPaths.KEY_UPDATED_AT, 0L)
                    if (updatedAt > 0L && updatedAt == _snapshot.value.lastThumbTimestampMs) {
                        return
                    }
                    val metaJson = dataMap.getString(DataLayerPaths.KEY_THUMB_META)
                    val meta = metaJson?.let { DataLayerCodec.decodeThumbMeta(it) }
                    val asset = dataMap.getAsset(DataLayerPaths.ASSET_THUMB_IMAGE) ?: return
                    val bmp = loadBitmapFromAsset(asset) ?: return
                    _snapshot.update {
                        it.copy(
                            thumbBitmap = bmp,
                            thumbMeta = meta,
                            lastThumbTimestampMs = if (updatedAt > 0L) updatedAt else System.currentTimeMillis(),
                        )
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Error processing DataItem $path: ${t.message}")
        }
    }

    private suspend fun loadBitmapFromAsset(asset: Asset): Bitmap? {
        return try {
            val fdResponse = dataClient.getFdForAsset(asset).await()
            try {
                fdResponse.inputStream.use { input ->
                    BitmapFactory.decodeStream(input)
                }
            } finally {
                fdResponse.release()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "loadBitmapFromAsset failed: ${t.message}")
            null
        }
    }

    companion object {
        private const val TAG = "WearSyncClient"
    }
}

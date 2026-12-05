package com.nikonremote.app.wear

import android.util.Log
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import com.nikonremote.app.host.CameraHostManager
import com.nikonremote.shared.model.CommandAck
import com.nikonremote.shared.protocol.DataLayerCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class WearBridgeService : WearableListenerService() {

    private val bridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onMessageReceived(messageEvent: MessageEvent) {
        val path = messageEvent.path
        if (!path.startsWith("/cmd/")) {
            super.onMessageReceived(messageEvent)
            return
        }

        val sourceNodeId = messageEvent.sourceNodeId
        val payload = messageEvent.data
        val hostManager = CameraHostManager.getInstance(applicationContext)
        val publisher = WearDataPublisher(applicationContext)

        bridgeScope.launch {
            hostManager.refreshConnectedWatches()
            val ack = try {
                val command = DataLayerCodec.decodeCommand(path, payload)
                hostManager.handleRemoteCommand(command)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to handle command on $path: ${t.message}")
                CommandAck(
                    seq = 0L,
                    success = false,
                    message = "指令解析失败: ${t.message}",
                )
            }
            publisher.sendAck(sourceNodeId, ack)
        }
    }

    override fun onCapabilityChanged(capabilityInfo: CapabilityInfo) {
        super.onCapabilityChanged(capabilityInfo)
        CameraHostManager.getInstance(applicationContext).refreshConnectedWatches()
    }

    override fun onDestroy() {
        bridgeScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "WearBridgeService"
    }
}

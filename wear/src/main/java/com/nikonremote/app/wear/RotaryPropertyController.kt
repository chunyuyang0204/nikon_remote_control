package com.nikonremote.app.wear

import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.CameraStateSnapshot
import com.nikonremote.shared.model.CommandAck
import com.nikonremote.shared.model.PropertyState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class OptimisticPropertyOverride(
    val propertyId: CameraPropertyId,
    val targetRawValue: Long,
    val targetLabel: String,
    val pendingSeq: Long? = null,
)

class RotaryPropertyController(
    private val scope: CoroutineScope,
    private val nextSeq: () -> Long,
    private val onSendSetProperty: suspend (seq: Long, propertyId: CameraPropertyId, rawValue: Long) -> Unit,
    private val onStepHaptic: () -> Unit,
    private val onRevertHaptic: () -> Unit,
    private val onReadOnlyRejected: (String) -> Unit,
    private val debounceMs: Long = 120L,
    private val ackTimeoutMs: Long = 4000L,
    private val detentPx: Float = 48f,
) {
    private val _overrides = MutableStateFlow<Map<CameraPropertyId, OptimisticPropertyOverride>>(emptyMap())
    val overrides: StateFlow<Map<CameraPropertyId, OptimisticPropertyOverride>> = _overrides.asStateFlow()

    private val pixelAccumulators = mutableMapOf<CameraPropertyId, Float>()
    private val debounceJobs = mutableMapOf<CameraPropertyId, Job>()
    private val timeoutJobs = mutableMapOf<CameraPropertyId, Job>()

    fun onRotaryPixels(property: PropertyState, deltaPx: Float) {
        if (deltaPx == 0f) return
        val acc = (pixelAccumulators[property.propertyId] ?: 0f) + deltaPx
        val steps = (acc / detentPx).toInt()
        pixelAccumulators[property.propertyId] = acc - (steps * detentPx)
        if (steps != 0) {
            step(property, steps)
        }
    }

    fun step(property: PropertyState, steps: Int) {
        if (steps == 0) return
        if (!property.isWritable || property.options.isEmpty()) {
            onReadOnlyRejected(property.readOnlyReason ?: "当前参数为只读状态")
            return
        }

        val propId = property.propertyId
        val activeOverride = _overrides.value[propId]
        val baseRaw = activeOverride?.targetRawValue ?: property.currentRawValue
        val currentIdx = property.options.indexOfFirst { it.rawValue == baseRaw }
        val startIdx = if (currentIdx >= 0) currentIdx else 0
        val targetIdx = (startIdx + steps).coerceIn(0, property.options.lastIndex)
        if (targetIdx == startIdx && activeOverride == null && property.currentRawValue != null) {
            return
        }

        val targetOption = property.options[targetIdx]
        if (activeOverride?.targetRawValue == targetOption.rawValue) {
            return
        }

        onStepHaptic()
        _overrides.update { map ->
            map + (propId to OptimisticPropertyOverride(
                propertyId = propId,
                targetRawValue = targetOption.rawValue,
                targetLabel = targetOption.label,
                pendingSeq = null,
            ))
        }

        debounceJobs[propId]?.cancel()
        timeoutJobs[propId]?.cancel()
        debounceJobs[propId] = scope.launch {
            delay(debounceMs)
            val seq = nextSeq()
            _overrides.update { map ->
                val cur = map[propId] ?: return@update map
                map + (propId to cur.copy(pendingSeq = seq))
            }
            timeoutJobs[propId] = scope.launch {
                delay(ackTimeoutMs)
                val stillPending = _overrides.value[propId]?.pendingSeq == seq
                if (stillPending) {
                    clearOverride(propId)
                    onRevertHaptic()
                }
            }
            onSendSetProperty(seq, propId, targetOption.rawValue)
        }
    }

    fun onAck(ack: CommandAck) {
        val entry = _overrides.value.entries.firstOrNull { it.value.pendingSeq == ack.seq } ?: return
        val propId = entry.key
        timeoutJobs[propId]?.cancel()
        timeoutJobs.remove(propId)
        if (!ack.success) {
            clearOverride(propId)
            onRevertHaptic()
        } else {
            // Keep optimistic UI for a short grace window while /camera/state propagates
            timeoutJobs[propId] = scope.launch {
                delay(1500L)
                if (_overrides.value[propId]?.pendingSeq == ack.seq) {
                    clearOverride(propId)
                }
            }
        }
    }

    fun onAuthoritativeState(state: CameraStateSnapshot) {
        val currentOverrides = _overrides.value
        if (currentOverrides.isEmpty()) return
        for ((propId, ov) in currentOverrides) {
            if (ov.pendingSeq != null) {
                val authRaw = state.propertyValues[propId]?.currentRawValue
                if (authRaw == ov.targetRawValue) {
                    clearOverride(propId)
                }
            }
        }
    }

    fun reset(propertyId: CameraPropertyId? = null) {
        if (propertyId == null) {
            debounceJobs.values.forEach { it.cancel() }
            timeoutJobs.values.forEach { it.cancel() }
            debounceJobs.clear()
            timeoutJobs.clear()
            pixelAccumulators.clear()
            _overrides.value = emptyMap()
        } else {
            clearOverride(propertyId)
            pixelAccumulators.remove(propertyId)
        }
    }

    private fun clearOverride(propId: CameraPropertyId) {
        debounceJobs[propId]?.cancel()
        debounceJobs.remove(propId)
        timeoutJobs[propId]?.cancel()
        timeoutJobs.remove(propId)
        _overrides.update { it - propId }
    }
}

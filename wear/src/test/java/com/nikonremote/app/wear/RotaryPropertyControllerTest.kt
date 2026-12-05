package com.nikonremote.app.wear

import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.CameraStateSnapshot
import com.nikonremote.shared.model.CommandAck
import com.nikonremote.shared.model.PropertyOption
import com.nikonremote.shared.model.PropertyState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RotaryPropertyControllerTest {

    private fun isoProperty(current: Long = 100L, writable: Boolean = true): PropertyState = PropertyState(
        propertyId = CameraPropertyId.ISO,
        currentRawValue = current,
        currentLabel = "ISO $current",
        isWritable = writable,
        readOnlyReason = if (writable) null else "Zf 请将机顶 ISO 拨盘拨至 C 档",
        options = listOf(
            PropertyOption(100L, "ISO 100"),
            PropertyOption(200L, "ISO 200"),
            PropertyOption(400L, "ISO 400"),
            PropertyOption(800L, "ISO 800"),
            PropertyOption(1600L, "ISO 1600"),
        ),
    )

    private fun createController(
        testScope: TestScope,
        sent: MutableList<Triple<Long, CameraPropertyId, Long>>,
        stepHaptics: IntArray,
        revertHaptics: IntArray,
        rejected: MutableList<String>,
    ): RotaryPropertyController {
        var seqCounter = 0L
        return RotaryPropertyController(
            scope = testScope.backgroundScope,
            nextSeq = { ++seqCounter },
            onSendSetProperty = { seq, prop, raw -> sent.add(Triple(seq, prop, raw)) },
            onStepHaptic = { stepHaptics[0]++ },
            onRevertHaptic = { revertHaptics[0]++ },
            onReadOnlyRejected = { rejected.add(it) },
            debounceMs = 120L,
            ackTimeoutMs = 4000L,
            detentPx = 48f,
        )
    }

    @Test
    fun `rapid rotary steps update optimistically immediately and coalesce into one command after 120ms`() =
        runTest(StandardTestDispatcher()) {
            val sent = mutableListOf<Triple<Long, CameraPropertyId, Long>>()
            val stepHaptics = intArrayOf(0)
            val revertHaptics = intArrayOf(0)
            val rejected = mutableListOf<String>()
            val controller = createController(this, sent, stepHaptics, revertHaptics, rejected)
            val prop = isoProperty(100L)

            // Accumulate partial pixels below detent threshold -> no step yet
            controller.onRotaryPixels(prop, 24f)
            assertTrue(controller.overrides.value.isEmpty())
            assertEquals(0, stepHaptics[0])

            // Cross threshold -> step +1 (ISO 200)
            controller.onRotaryPixels(prop, 30f)
            assertEquals(200L, controller.overrides.value[CameraPropertyId.ISO]?.targetRawValue)
            assertEquals(1, stepHaptics[0])

            // Rapidly turn 2 more detents before 120ms expires -> ISO 800
            advanceTimeBy(40L)
            controller.onRotaryPixels(prop, 96f)
            assertEquals(800L, controller.overrides.value[CameraPropertyId.ISO]?.targetRawValue)
            assertEquals(2, stepHaptics[0])
            assertTrue(sent.isEmpty())

            // Before 120ms from last event -> still not sent
            advanceTimeBy(100L)
            runCurrent()
            assertTrue(sent.isEmpty())

            // Past 120ms -> single coalesced command sent with ISO 800
            advanceTimeBy(25L)
            runCurrent()
            assertEquals(1, sent.size)
            assertEquals(Triple(1L, CameraPropertyId.ISO, 800L), sent[0])

            // Authoritative state arrives matching target -> clears override cleanly
            controller.onAuthoritativeState(
                CameraStateSnapshot(
                    propertyValues = mapOf(CameraPropertyId.ISO to isoProperty(800L)),
                ),
            )
            assertNull(controller.overrides.value[CameraPropertyId.ISO])
        }

    @Test
    fun `negative ACK immediately reverts optimistic override and triggers revert haptic`() =
        runTest(StandardTestDispatcher()) {
            val sent = mutableListOf<Triple<Long, CameraPropertyId, Long>>()
            val stepHaptics = intArrayOf(0)
            val revertHaptics = intArrayOf(0)
            val rejected = mutableListOf<String>()
            val controller = createController(this, sent, stepHaptics, revertHaptics, rejected)

            controller.step(isoProperty(100L), 1)
            advanceTimeBy(125L)
            runCurrent()
            assertEquals(1, sent.size)

            controller.onAck(CommandAck(seq = 1L, success = false, message = "AccessDenied"))
            assertNull(controller.overrides.value[CameraPropertyId.ISO])
            assertEquals(1, revertHaptics[0])
        }

    @Test
    fun `ACK timeout reverts optimistic override and triggers revert haptic`() =
        runTest(StandardTestDispatcher()) {
            val sent = mutableListOf<Triple<Long, CameraPropertyId, Long>>()
            val stepHaptics = intArrayOf(0)
            val revertHaptics = intArrayOf(0)
            val rejected = mutableListOf<String>()
            val controller = createController(this, sent, stepHaptics, revertHaptics, rejected)

            controller.step(isoProperty(100L), 2)
            advanceTimeBy(125L)
            runCurrent()
            assertEquals(400L, controller.overrides.value[CameraPropertyId.ISO]?.targetRawValue)

            advanceTimeBy(4005L)
            runCurrent()
            assertNull(controller.overrides.value[CameraPropertyId.ISO])
            assertEquals(1, revertHaptics[0])
        }

    @Test
    fun `read-only property reports hint without sending command`() =
        runTest(StandardTestDispatcher()) {
            val sent = mutableListOf<Triple<Long, CameraPropertyId, Long>>()
            val stepHaptics = intArrayOf(0)
            val revertHaptics = intArrayOf(0)
            val rejected = mutableListOf<String>()
            val controller = createController(this, sent, stepHaptics, revertHaptics, rejected)

            controller.step(isoProperty(100L, writable = false), 1)
            advanceTimeBy(200L)
            runCurrent()
            assertTrue(sent.isEmpty())
            assertEquals(0, stepHaptics[0])
            assertEquals(listOf("Zf 请将机顶 ISO 拨盘拨至 C 档"), rejected)
        }
}

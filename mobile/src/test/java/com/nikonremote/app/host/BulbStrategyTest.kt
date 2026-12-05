package com.nikonremote.app.host

import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.PropertyOption
import com.nikonremote.shared.model.PropertyState
import org.junit.Assert.assertEquals
import org.junit.Test

class BulbStrategyTest {

    private fun shutterWithExtended(): PropertyState = PropertyState(
        propertyId = CameraPropertyId.SHUTTER_SPEED,
        currentRawValue = 0x0001007DL,
        currentLabel = "1/125s",
        isWritable = true,
        options = listOf(
            PropertyOption(0x001E0001L, "30s"),
            PropertyOption(0x003C0001L, "60s"),
            PropertyOption(0x012C0001L, "300s"),
            PropertyOption(0x03840001L, "900s"),
            PropertyOption(0xFFFFFFFFL, "Bulb"),
        ),
    )

    @Test
    fun `Zf and Z8 use native timed shutter when target matches extended shutter option`() {
        val plan = chooseBulbPlan(
            targetSeconds = 120,
            maxNativeShutterSec = 900,
            shutterProp = shutterWithExtended().copy(
                options = shutterWithExtended().options + PropertyOption(0x00780001L, "120s"),
            ),
        )
        assertEquals(BulbPlan.NativeTimedShutter(0x00780001L, 120), plan)
    }

    @Test
    fun `Z5 falls back to PTP Bulb above 30s`() {
        val plan = chooseBulbPlan(
            targetSeconds = 120,
            maxNativeShutterSec = 30,
            shutterProp = shutterWithExtended(),
        )
        assertEquals(BulbPlan.PtpBulb(120), plan)
    }

    @Test
    fun `manual bulb without target always uses PTP Bulb`() {
        val plan = chooseBulbPlan(
            targetSeconds = null,
            maxNativeShutterSec = 900,
            shutterProp = shutterWithExtended(),
        )
        assertEquals(BulbPlan.PtpBulb(null), plan)
    }

    @Test
    fun `read-only shutter falls back to PTP Bulb`() {
        val plan = chooseBulbPlan(
            targetSeconds = 60,
            maxNativeShutterSec = 900,
            shutterProp = shutterWithExtended().copy(isWritable = false),
        )
        assertEquals(BulbPlan.PtpBulb(60), plan)
    }

    @Test
    fun `formatElapsedSeconds formats minutes and hours`() {
        assertEquals("00:05", formatElapsedSeconds(5))
        assertEquals("02:05", formatElapsedSeconds(125))
        assertEquals("1:01:05", formatElapsedSeconds(3665))
    }
}

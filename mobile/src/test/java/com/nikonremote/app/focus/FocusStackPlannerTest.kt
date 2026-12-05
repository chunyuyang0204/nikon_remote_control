package com.nikonremote.app.focus

import com.nikonremote.ptp.FocusDriveDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusStackPlannerTest {

    @Test
    fun `STEP_COUNT mode clamps step size and frame count cleanly`() {
        val plan = FocusStackPlanner.computePlan(
            rangeMode = FocusRangeMode.STEP_COUNT,
            currentRelativeSteps = 0,
            pointASteps = null,
            pointBSteps = null,
            stepDirection = FocusDriveDirection.INFINITY_TO_CLOSEST,
            stepSize = 150,
            frameCount = 12,
            backlashCompensation = true,
        )
        assertTrue(plan.isValid)
        assertEquals(FocusDriveDirection.INFINITY_TO_CLOSEST, plan.direction)
        assertEquals(150, plan.stepPerShot)
        assertEquals(12, plan.totalFrames)
        assertNull(plan.preMoveDirection)
        assertEquals(0, plan.preMoveSteps)
    }

    @Test
    fun `AB_RANGE requires both A and B and distinct positions`() {
        val missing = FocusStackPlanner.computePlan(
            rangeMode = FocusRangeMode.AB_RANGE,
            currentRelativeSteps = 0,
            pointASteps = 100,
            pointBSteps = null,
            stepDirection = FocusDriveDirection.CLOSEST_TO_INFINITY,
            stepSize = 150,
            frameCount = 10,
            backlashCompensation = true,
        )
        assertFalse(missing.isValid)

        val identical = FocusStackPlanner.computePlan(
            rangeMode = FocusRangeMode.AB_RANGE,
            currentRelativeSteps = 500,
            pointASteps = 500,
            pointBSteps = 500,
            stepDirection = FocusDriveDirection.CLOSEST_TO_INFINITY,
            stepSize = 150,
            frameCount = 10,
            backlashCompensation = true,
        )
        assertFalse(identical.isValid)
    }

    @Test
    fun `AB_RANGE computes equal steps, pre-move to A, and backlash compensation when reversing`() {
        // A=100, B=1000 => sweep CLOSEST_TO_INFINITY (+), 10 frames => 900 / 9 = 100 steps/shot.
        // Currently at B=1000, so pre-move to A goes INFINITY_TO_CLOSEST (-) by 900 steps -> reversal => backlash enabled!
        val plan = FocusStackPlanner.computePlan(
            rangeMode = FocusRangeMode.AB_RANGE,
            currentRelativeSteps = 1000,
            pointASteps = 100,
            pointBSteps = 1000,
            stepDirection = FocusDriveDirection.INFINITY_TO_CLOSEST,
            stepSize = 150,
            frameCount = 10,
            backlashCompensation = true,
        )
        assertTrue(plan.isValid)
        assertEquals(FocusDriveDirection.CLOSEST_TO_INFINITY, plan.direction)
        assertEquals(100, plan.stepPerShot)
        assertEquals(10, plan.totalFrames)
        assertEquals(FocusDriveDirection.INFINITY_TO_CLOSEST, plan.preMoveDirection)
        assertEquals(900, plan.preMoveSteps)
        assertEquals(200, plan.backlashOvershootSteps)
        assertEquals(200, plan.backlashReturnSteps)
    }

    @Test
    fun `AB_RANGE reduces frame count with warning if span is smaller than requested intervals`() {
        val plan = FocusStackPlanner.computePlan(
            rangeMode = FocusRangeMode.AB_RANGE,
            currentRelativeSteps = 100,
            pointASteps = 100,
            pointBSteps = 104,
            stepDirection = FocusDriveDirection.CLOSEST_TO_INFINITY,
            stepSize = 150,
            frameCount = 10,
            backlashCompensation = false,
        )
        assertTrue(plan.isValid)
        assertEquals(5, plan.totalFrames)
        assertEquals(1, plan.stepPerShot)
        assertTrue(plan.warning != null)
    }
}

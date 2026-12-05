package com.nikonremote.focus

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusModelsTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `FocusStackConfig defaults are sensible for real-time stacking`() {
        val cfg = FocusStackConfig()
        assertTrue(cfg.alignEnabled)
        assertEquals(5, cfg.pyramidLevels)
        assertEquals(0, cfg.maxThreads)
    }

    @Test
    fun `FocusFrameResult and FocusStackSummary decode JNI JSON payloads`() {
        val frameJson = """
            {
              "frameIndex": 2,
              "frameId": "DSC_0003.JPG",
              "accepted": true,
              "width": 1600,
              "height": 1067,
              "meanSharpness": 0.0421,
              "wonPixelRatio": 0.3125,
              "scale": 1.0124,
              "tx": -2.5,
              "ty": 1.25,
              "ncc": 0.985,
              "alignSuccess": true,
              "elapsedMs": 42,
              "message": "Aligned and fused"
            }
        """.trimIndent()
        val frame = json.decodeFromString(FocusFrameResult.serializer(), frameJson)
        assertEquals(2, frame.frameIndex)
        assertEquals("DSC_0003.JPG", frame.frameId)
        assertTrue(frame.accepted)
        assertEquals(1.0124, frame.scale, 1e-6)
        assertEquals(0.3125f, frame.wonPixelRatio, 1e-6f)

        val sumJson = """
            {
              "totalFrames": 10,
              "acceptedFrames": 10,
              "width": 6000,
              "height": 4000,
              "outTiffPath": "/tmp/out.tif",
              "success": false,
              "message": "Disk full"
            }
        """.trimIndent()
        val summary = json.decodeFromString(FocusStackSummary.serializer(), sumJson)
        assertEquals(10, summary.acceptedFrames)
        assertFalse(summary.success)
        assertEquals("Disk full", summary.message)
    }
}

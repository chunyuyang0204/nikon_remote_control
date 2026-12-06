package com.nikonremote.astro

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AstroModelsTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `StackConfig round trips cleanly`() {
        val cfg = StackConfig(
            demosaicMode = DemosaicMode.SUPERPIXEL_BIN2,
            stackMode = StackMode.NORMAL,
            alignmentMode = AlignmentMode.IMAGE_PYRAMID,
            blendMode = BlendMode.MEAN,
            kappaSigma = 2.8f,
            minStars = 12,
            maxFwhm = 9.5f,
            maxEccentricity = 0.65f,
            maxRmsPx = 1.5f,
            maxThreads = 4,
            applyWhiteBalance = true,
            minImageCorr = 0.65f,
        )
        val encoded = json.encodeToString(StackConfig.serializer(), cfg)
        val decoded = json.decodeFromString(StackConfig.serializer(), encoded)
        assertEquals(cfg, decoded)
    }

    @Test
    fun `FrameResult decodes native JSON payload`() {
        val payload = """
            {
              "frameIndex": 3,
              "frameId": "DSC_0004.NEF",
              "accepted": true,
              "starCount": 42,
              "medianFwhm": 3.1250,
              "medianEccentricity": 0.2100,
              "bgMedian": [12.5000, 14.2500, 11.7500],
              "registrationSuccess": true,
              "inlierCount": 38,
              "rmsErrorPx": 0.1840,
              "message": "Frame stacked"
            }
        """.trimIndent()
        val parsed = json.decodeFromString(FrameResult.serializer(), payload)
        assertEquals(3, parsed.frameIndex)
        assertEquals("DSC_0004.NEF", parsed.frameId)
        assertTrue(parsed.accepted)
        assertEquals(42, parsed.starCount)
        assertEquals(3, parsed.bgMedian.size)
        assertEquals(38, parsed.inlierCount)
    }

    @Test
    fun `StackSummary decodes native JSON payload`() {
        val payload = """
            {
              "totalFrames": 20,
              "acceptedFrames": 18,
              "rejectedFrames": 2,
              "width": 6016,
              "height": 4016,
              "outFitsPath": "/data/local/tmp/out.fits",
              "outTiffPath": "/data/local/tmp/out.tif",
              "success": true,
              "message": "Stacked and exported successfully"
            }
        """.trimIndent()
        val parsed = json.decodeFromString(StackSummary.serializer(), payload)
        assertEquals(20, parsed.totalFrames)
        assertEquals(18, parsed.acceptedFrames)
        assertEquals(2, parsed.rejectedFrames)
        assertEquals(6016, parsed.width)
        assertEquals(4016, parsed.height)
        assertTrue(parsed.success)
    }
}

package com.nikonremote.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.nikonremote.app.ProbeUiState
import com.nikonremote.app.camera.CameraActions
import com.nikonremote.app.camera.CameraScreen
import com.nikonremote.app.camera.ConnectScreen
import com.nikonremote.app.device.DeviceActions
import com.nikonremote.app.device.DeviceScreen
import com.nikonremote.ptp.NikonQuirkProfile
import com.nikonremote.shared.model.CameraConnectionState
import com.nikonremote.shared.model.CameraPropertyId
import com.nikonremote.shared.model.ExposureMode
import com.nikonremote.shared.model.PropertyOption
import com.nikonremote.shared.model.PropertyState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders key screens with fake camera state to PNGs under build/screenshots, for eyeballing
 * layout and contrast without a camera attached. Not an assertion test.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ScreenshotRender {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun options(vararg labels: String) = labels.mapIndexed { i, l -> PropertyOption(i.toLong(), l) }

    private fun prop(id: CameraPropertyId, opts: List<PropertyOption>, current: Int, writable: Boolean = true, reason: String? = null) =
        PropertyState(id, opts[current].rawValue, opts[current].label, writable, reason, opts)

    private val connected = ProbeUiState(
        connectionState = CameraConnectionState.CONNECTED,
        model = "Z f",
        serialNumber = "6012345",
        profile = NikonQuirkProfile.Zf,
        batteryPercent = 82,
        exposureMode = ExposureMode.M,
        properties = mapOf(
            CameraPropertyId.SHUTTER_SPEED to prop(
                CameraPropertyId.SHUTTER_SPEED,
                options("1/4000s", "1/2000s", "1/1000s", "1/500s", "1/250s", "1/125s", "1/60s", "1/30s", "1/15s", "1/8s", "1/4s", "1/2s", "1s", "2s", "4s", "8s", "15s", "30s", "Bulb"),
                4,
            ),
            CameraPropertyId.F_NUMBER to prop(CameraPropertyId.F_NUMBER, options("f/2.8", "f/4.0", "f/5.6", "f/8.0", "f/11", "f/16"), 3),
            CameraPropertyId.ISO to prop(
                CameraPropertyId.ISO,
                options("ISO 64", "ISO 100", "ISO 200", "ISO 400", "ISO 800", "ISO 1600"),
                1,
                writable = false,
                reason = "Zf 请将机顶 ISO 拨盘拨至 C 档",
            ),
            CameraPropertyId.EV_BIAS to prop(CameraPropertyId.EV_BIAS, options("-1.0 EV", "-0.7 EV", "-0.3 EV", "0.0 EV", "+0.3 EV", "+0.7 EV"), 3),
        ),
        pendingProperties = setOf(CameraPropertyId.F_NUMBER),
        statusBanner = "已连接 Nikon Zf，读取 4 项可写参数",
    )

    private val cameraActions = CameraActions({ _, _ -> }, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {})
    private val deviceActions = DeviceActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {})

    private fun shoot(name: String, content: @Composable () -> Unit) {
        // Infinite animations (pulses, beacons) never go idle; drive the clock by hand.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            NikonRemoteTheme {
                Box(Modifier.fillMaxSize().background(Palette.Background)) { content() }
            }
        }
        compose.mainClock.advanceTimeBy(1500)
        val root = compose.activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle { root.draw(android.graphics.Canvas(bmp)) }
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    @Config(qualifiers = "w412dp-h892dp-xhdpi")
    fun cameraPortrait() = shoot("camera_portrait") { CameraScreen(connected, cameraActions) }

    @Test
    @Config(qualifiers = "w892dp-h412dp-land-xhdpi")
    fun cameraLandscape() = shoot("camera_landscape") { CameraScreen(connected, cameraActions) }

    @Test
    @Config(qualifiers = "w412dp-h892dp-xhdpi")
    fun cameraBulbRunning() = shoot("camera_bulb_running") {
        CameraScreen(
            connected.copy(bulbActive = true, bulbElapsedSec = 134, bulbTargetSeconds = 240, pendingProperties = emptySet()),
            cameraActions,
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h892dp-xhdpi")
    fun connectPortrait() = shoot("connect_portrait") {
        ConnectScreen(ProbeUiState(), {}, {}, {})
    }

    @Test
    @Config(qualifiers = "w412dp-h892dp-xhdpi")
    fun focusPortrait() = shoot("focus_portrait") {
        com.nikonremote.app.focus.FocusStackScreen(
            connected, com.nikonremote.app.focus.FocusStackUiState(),
            {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h892dp-xhdpi")
    fun astroPortrait() = shoot("astro_portrait") {
        com.nikonremote.app.astro.AstroStackScreen(
            connected, com.nikonremote.app.astro.AstroUiState(),
            { _, _ -> }, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {},
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h892dp-xhdpi")
    fun devicePortrait() = shoot("device_portrait") { DeviceScreen(connected, deviceActions) }
}

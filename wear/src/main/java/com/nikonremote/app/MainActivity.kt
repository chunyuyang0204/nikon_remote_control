package com.nikonremote.app

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.nikonremote.app.ui.NikonWearTheme
import com.nikonremote.app.ui.WearRemoteApp
import com.nikonremote.app.wear.HapticEvent
import com.nikonremote.app.wear.WearRemoteViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: WearRemoteViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            val state by viewModel.uiState.collectAsState()

            LaunchedEffect(state.hasActiveLongTask) {
                if (state.hasActiveLongTask) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            LaunchedEffect(Unit) {
                viewModel.haptics.collect { event ->
                    performHaptic(event)
                }
            }

            NikonWearTheme {
                WearRemoteApp(
                    state = state,
                    viewModel = viewModel,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.startSync()
    }

    override fun onStop() {
        viewModel.stopSync()
        super.onStop()
    }

    private fun performHaptic(event: HapticEvent) {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val manager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            manager.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        if (!vibrator.hasVibrator()) return

        val effect = when (event) {
            HapticEvent.STEP_TICK -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
            HapticEvent.SHUTTER_CONFIRM -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
            HapticEvent.ERROR_REVERT -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK)
        }
        vibrator.vibrate(effect)
    }
}

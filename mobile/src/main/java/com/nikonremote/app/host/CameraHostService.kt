package com.nikonremote.app.host

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.nikonremote.app.MainActivity
import com.nikonremote.app.ProbeUiState
import com.nikonremote.shared.model.CameraConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class CameraHostService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var notificationManager: NotificationManager
    private lateinit var hostManager: CameraHostManager
    private var inForeground = false

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NotificationManager::class.java)
        hostManager = CameraHostManager.getInstance(applicationContext)
        ensureChannel()

        serviceScope.launch {
            hostManager.uiState.collect { state ->
                if (inForeground) {
                    notificationManager.notify(NOTIFICATION_ID, buildNotification(state))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_BULB -> {
                hostManager.stopBulb()
                return START_NOT_STICKY
            }
            ACTION_STOP_INTERVAL -> {
                hostManager.stopInterval()
                return START_NOT_STICKY
            }
            ACTION_STOP_MOVIE -> {
                hostManager.stopMovie()
                return START_NOT_STICKY
            }
            ACTION_DISCONNECT -> {
                hostManager.disconnect(userInitiated = true)
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP_SERVICE -> {
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
        }

        promoteToForeground(hostManager.uiState.value)
        return START_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        inForeground = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground(state: ProbeUiState) {
        val notification = buildNotification(state)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            inForeground = true
        } catch (se: SecurityException) {
            Log.w(TAG, "Cannot start connectedDevice foreground service: ${se.message}")
            inForeground = false
            stopSelf()
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground failed: ${t.message}")
            inForeground = false
            stopSelf()
        }
    }

    private fun stopForegroundCompat() {
        inForeground = false
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun ensureChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Nikon 相机连接与手表网关",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "保持尼康 Z 相机 USB 连接、长曝光、间隔摄影与手表控制通道稳定运行"
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(state: ProbeUiState): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = when {
            state.bulbActive -> {
                val target = state.bulbTargetSeconds?.let { " / ${formatElapsedSeconds(it)}" } ?: ""
                "B 门长曝光进行中 · ${formatElapsedSeconds(state.bulbElapsedSec)}$target"
            }
            state.intervalReconnecting -> "间隔摄影暂停 · 相机连接中断，正在重连…"
            state.intervalActive -> {
                val totalStr = if (state.intervalTotalShots > 0) "${state.intervalTotalShots}" else "∞"
                "间隔摄影托管中 · ${state.intervalCompletedShots}/$totalStr 张"
            }
            state.movieRecording -> "视频录制进行中"
            state.connectionState == CameraConnectionState.CONNECTED -> {
                val modelLabel = state.model.ifBlank { state.profile.displayName }
                val bat = state.batteryPercent?.let { " · 电量 $it%" } ?: ""
                "已连接 $modelLabel$bat"
            }
            state.connectionState == CameraConnectionState.CONNECTING -> "正在连接 Nikon 相机..."
            else -> "Nikon 相机网关待机中"
        }

        val watchSummary = if (state.connectedWatches.isEmpty()) {
            "手表未连接"
        } else {
            "手表已连接: ${state.connectedWatches.joinToString { it.displayName }}"
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle(title)
            .setContentText("$watchSummary · ${state.exposureMode.label} 档")
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)

        if (state.bulbActive) {
            builder.addAction(
                android.R.drawable.ic_media_pause,
                "紧急停止 B 门",
                actionPendingIntent(ACTION_STOP_BULB, 1),
            )
        }
        if (state.intervalActive) {
            builder.addAction(
                android.R.drawable.ic_media_pause,
                "停止间隔摄影",
                actionPendingIntent(ACTION_STOP_INTERVAL, 2),
            )
        }
        if (state.movieRecording) {
            builder.addAction(
                android.R.drawable.ic_media_pause,
                "停止录像",
                actionPendingIntent(ACTION_STOP_MOVIE, 3),
            )
        }
        // Disconnecting mid-task would throw away the running exposure/sequence; that path goes through
        // the in-app confirmation dialog instead of a one-tap notification action.
        val longTaskRunning = state.bulbActive || state.intervalActive || state.movieRecording
        if (!longTaskRunning) {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "断开相机",
                actionPendingIntent(ACTION_DISCONNECT, 4),
            )
        }

        return builder.build()
    }

    private fun actionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, CameraHostService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val TAG = "CameraHostService"
        private const val CHANNEL_ID = "nikon_camera_host"
        private const val NOTIFICATION_ID = 1001

        private const val ACTION_START = "com.nikonremote.app.action.START_HOST"
        private const val ACTION_STOP_SERVICE = "com.nikonremote.app.action.STOP_HOST"
        private const val ACTION_STOP_BULB = "com.nikonremote.app.action.STOP_BULB"
        private const val ACTION_STOP_INTERVAL = "com.nikonremote.app.action.STOP_INTERVAL"
        private const val ACTION_STOP_MOVIE = "com.nikonremote.app.action.STOP_MOVIE"
        private const val ACTION_DISCONNECT = "com.nikonremote.app.action.DISCONNECT"

        fun start(context: Context) {
            val intent = Intent(context, CameraHostService::class.java).setAction(ACTION_START)
            try {
                context.startForegroundService(intent)
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to start foreground service: ${t.message}")
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, CameraHostService::class.java))
            } catch (_: Throwable) {
            }
        }
    }
}

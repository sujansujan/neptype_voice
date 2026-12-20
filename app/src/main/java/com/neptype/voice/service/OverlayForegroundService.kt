package com.neptype.voice.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.neptype.voice.MainActivity
import com.neptype.voice.R
import com.neptype.voice.intent.OverlayIntents
import com.neptype.voice.overlay.FloatingOverlayController
import com.neptype.voice.overlay.OverlayCoordinator

/**
 * Dual-purpose foreground service:
 * 1. Guards microphone capture & on-device inference on Android 14+ when recording from the Accessibility overlay.
 * 2. Provides a standalone TYPE_APPLICATION_OVERLAY fallback when invoked via App Intent
 *    without AccessibilityService enabled.
 */
class OverlayForegroundService : Service() {

    private var fallbackController: FloatingOverlayController? = null
    private var showingFallbackOverlay = false
    private var micGuardActive = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_MIC_GUARD -> {
                micGuardActive = true
                promoteToForeground("Listening & transcribing offline…")
            }

            ACTION_STOP_MIC_GUARD -> {
                micGuardActive = false
                if (!showingFallbackOverlay) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    promoteToForeground("Floating voice overlay active")
                }
            }

            ACTION_SHOW_FALLBACK_OVERLAY -> {
                showingFallbackOverlay = true
                promoteToForeground("Floating voice overlay active")
                ensureFallbackController().show(showDismissButton = true)
            }

            ACTION_HIDE_FALLBACK_OVERLAY -> {
                showingFallbackOverlay = false
                fallbackController?.hide()
                if (!micGuardActive) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        fallbackController?.destroy()
        fallbackController = null
        showingFallbackOverlay = false
        micGuardActive = false
        super.onDestroy()
    }

    private fun ensureFallbackController(): FloatingOverlayController {
        fallbackController?.let { return it }
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return FloatingOverlayController(
            context = this,
            accessibilityService = null,
            windowType = overlayType,
            onDismissRequested = {
                OverlayCoordinator.hideOverlayManually(this)
            }
        ).also { fallbackController = it }
    }

    private fun promoteToForeground(contentText: String) {
        ensureNotificationChannel()
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val hideIntent = PendingIntent.getBroadcast(
            this,
            1,
            Intent(OverlayIntents.ACTION_HIDE_OVERLAY).setPackage(packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("NepType Voice")
            .setContentText(contentText)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openAppIntent)
            .addAction(0, "Hide", hideIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java) ?: return
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "NepType Voice Overlay",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Active while NepType Voice is recording or displaying the floating overlay"
                    setShowBadge(false)
                }
                mgr.createNotificationChannel(channel)
            }
        }
    }

    companion object {
        const val ACTION_START_MIC_GUARD = "com.neptype.voice.internal.START_MIC_GUARD"
        const val ACTION_STOP_MIC_GUARD = "com.neptype.voice.internal.STOP_MIC_GUARD"
        const val ACTION_SHOW_FALLBACK_OVERLAY = "com.neptype.voice.internal.SHOW_FALLBACK"
        const val ACTION_HIDE_FALLBACK_OVERLAY = "com.neptype.voice.internal.HIDE_FALLBACK"

        private const val CHANNEL_ID = "neptype_voice_overlay_channel"
        private const val NOTIFICATION_ID = 4401
    }
}

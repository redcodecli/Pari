package com.pari.assistant.service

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
import androidx.core.app.NotificationCompat
import com.pari.assistant.MainActivity
import com.pari.assistant.R
import com.pari.assistant.core.gemini.LiveSessionClient
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Keeps the Gemini Live microphone session alive when the user switches apps.
 *
 * Bug #5 fix: uses START_NOT_STICKY so Android 12+ never crashes restarting a background FGS mic service.
 * Bug #8 fix: also stops ScreenCaptureService when the user taps Stop.
 */
@AndroidEntryPoint
class PariForegroundService : Service() {

    @Inject
    lateinit var liveSessionClient: LiveSessionClient

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            liveSessionClient.stopSession()
            ScreenCaptureService.stop(this)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.fg_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.fg_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, PariForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_pari)
            .setContentTitle(getString(R.string.fg_listening_title))
            .setContentText(getString(R.string.fg_listening_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, getString(R.string.fg_stop_action), stopPending)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "pari_voice_session"
        private const val NOTIFICATION_ID = 4201
        const val ACTION_STOP = "com.pari.assistant.action.STOP_VOICE"

        fun start(context: Context) {
            runCatching {
                val intent = Intent(context, PariForegroundService::class.java)
                context.startForegroundService(intent)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, PariForegroundService::class.java))
            }
        }
    }
}

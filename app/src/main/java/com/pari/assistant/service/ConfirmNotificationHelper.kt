package com.pari.assistant.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.pari.assistant.MainActivity
import com.pari.assistant.R
import com.pari.assistant.core.gemini.LiveSessionClient
import com.pari.assistant.core.gemini.PendingConfirmation
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Bug #16 fix: posts actionable Haan/Nahi confirmation notifications so users can confirm
 * risky actions (WhatsApp, SMS, call, Pay/Send taps) even when Pari is in the background!
 */
object ConfirmNotificationHelper {
    const val CHANNEL_ID = "pari_confirm_actions"
    const val ACTION_CONFIRM = "com.pari.assistant.action.CONFIRM_TOOL"
    const val ACTION_REJECT = "com.pari.assistant.action.REJECT_TOOL"
    const val EXTRA_CALL_ID = "call_id"
    private const val NOTIFICATION_ID_BASE = 4500

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.confirm_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.confirm_channel_desc)
        }
        nm.createNotificationChannel(channel)
    }

    fun showConfirmNotification(context: Context, item: PendingConfirmation) {
        ensureChannel(context)
        val notifId = NOTIFICATION_ID_BASE + (item.callId.hashCode() and 0xFF)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openPending = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val yesIntent = Intent(context, ConfirmNotificationReceiver::class.java).apply {
            action = ACTION_CONFIRM
            putExtra(EXTRA_CALL_ID, item.callId)
        }
        val yesPending = PendingIntent.getBroadcast(
            context,
            notifId * 2,
            yesIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val noIntent = Intent(context, ConfirmNotificationReceiver::class.java).apply {
            action = ACTION_REJECT
            putExtra(EXTRA_CALL_ID, item.callId)
        }
        val noPending = PendingIntent.getBroadcast(
            context,
            notifId * 2 + 1,
            noIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_pari)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(item.promptText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(item.promptText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .addAction(0, context.getString(R.string.confirm_yes), yesPending)
            .addAction(0, context.getString(R.string.confirm_no), noPending)
            .build()

        val nm = context.getSystemService(NotificationManager::class.java)
        runCatching { nm.notify(notifId, notification) }
    }

    fun cancel(context: Context, callId: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val notifId = NOTIFICATION_ID_BASE + (callId.hashCode() and 0xFF)
        nm.cancel(notifId)
    }

    fun postTapToOpenNotification(context: Context, title: String, targetIntent: Intent) {
        ensureChannel(context)
        val notifId = 4800 + (title.hashCode() and 0xFF)
        val pending = PendingIntent.getActivity(
            context,
            notifId,
            targetIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_pari)
            .setContentTitle(title)
            .setContentText(context.getString(R.string.tap_to_open_hint))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        val nm = context.getSystemService(NotificationManager::class.java)
        runCatching { nm.notify(notifId, notification) }
    }
}

@AndroidEntryPoint
class ConfirmNotificationReceiver : BroadcastReceiver() {

    @Inject
    lateinit var liveSessionClient: LiveSessionClient

    override fun onReceive(context: Context, intent: Intent) {
        val callId = intent.getStringExtra(ConfirmNotificationHelper.EXTRA_CALL_ID) ?: return
        ConfirmNotificationHelper.cancel(context, callId)
        when (intent.action) {
            ConfirmNotificationHelper.ACTION_CONFIRM -> liveSessionClient.confirmPendingTool(callId)
            ConfirmNotificationHelper.ACTION_REJECT -> liveSessionClient.rejectPendingTool(callId)
        }
    }
}

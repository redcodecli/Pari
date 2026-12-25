package com.pari.assistant.service

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.CopyOnWriteArrayList

data class IncomingMessageEntry(
    val packageName: String,
    val sender: String,
    val text: String,
    val timestampMs: Long,
    val replyAction: Notification.Action?,
)

/**
 * Reads & replies to WhatsApp notifications via RemoteInput.
 * Strictly ignores OTP, banking, UPI, and password-like notifications (Constraint C5).
 */
class PariNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (instance === this) {
            instance = null
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notif = sbn ?: return
        val pkg = notif.packageName ?: return
        if (pkg !in WHATSAPP_PACKAGES) return

        val extras = notif.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            ?: return

        if (title.isEmpty() || text.isEmpty()) return
        // Hard privacy gate: never cache OTPs or financial alerts
        if (isSensitiveOtpOrBank(title, text)) return

        val replyAction = notif.notification.actions?.firstOrNull { action ->
            action.remoteInputs?.isNotEmpty() == true
        }

        recentMessages.add(
            0,
            IncomingMessageEntry(
                packageName = pkg,
                sender = title,
                text = text,
                timestampMs = notif.postTime,
                replyAction = replyAction,
            ),
        )
        while (recentMessages.size > MAX_CACHED_MESSAGES) {
            recentMessages.removeAt(recentMessages.lastIndex)
        }
    }

    companion object {
        private const val MAX_CACHED_MESSAGES = 40
        private val WHATSAPP_PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")
        private val SENSITIVE_KEYWORDS = listOf(
            "otp", "one time password", "one-time password", "verification code",
            "cvv", "atm pin", "upi pin", "netbanking", "debited", "credited", "a/c",
            "bank alert", "transaction password", "mpin",
        )

        @Volatile
        var instance: PariNotificationListenerService? = null
            private set

        private val recentMessages = CopyOnWriteArrayList<IncomingMessageEntry>()

        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners",
            ) ?: return false
            val target = ComponentName(context, PariNotificationListenerService::class.java).flattenToString()
            return flat.contains(target)
        }

        fun getUnreadForContact(contactQuery: String?): List<IncomingMessageEntry> {
            val q = contactQuery?.trim()?.lowercase().orEmpty()
            return if (q.isEmpty()) {
                recentMessages.take(8)
            } else {
                recentMessages.filter { it.sender.lowercase().contains(q) }.take(8)
            }
        }

        fun replyViaRemoteInput(context: Context, contactQuery: String, message: String): Boolean {
            val q = contactQuery.trim().lowercase()
            val entry = recentMessages.firstOrNull {
                it.sender.lowercase().contains(q) && it.replyAction != null
            } ?: return false
            val action = entry.replyAction ?: return false
            val remoteInputs = action.remoteInputs ?: return false
            val intent = Intent()
            val bundle = Bundle()
            for (input in remoteInputs) {
                bundle.putCharSequence(input.resultKey, message)
            }
            RemoteInput.addResultsToIntent(remoteInputs, intent, bundle)
            return runCatching {
                action.actionIntent.send(context, 0, intent)
                true
            }.recoverCatching { ex ->
                if (ex is PendingIntent.CanceledException) false else throw ex
            }.getOrDefault(false)
        }

        private fun isSensitiveOtpOrBank(title: String, text: String): Boolean {
            val combined = "$title $text".lowercase()
            return SENSITIVE_KEYWORDS.any { combined.contains(it) }
        }
    }
}

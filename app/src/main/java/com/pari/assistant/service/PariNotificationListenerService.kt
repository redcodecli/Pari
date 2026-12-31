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
import com.pari.assistant.core.security.SensitiveTextFilter
import java.util.concurrent.CopyOnWriteArrayList

data class IncomingMessageEntry(
    val packageName: String,
    val sender: String,
    val text: String,
    val timestampMs: Long,
    val replyAction: Notification.Action?,
)

sealed class ReplyResult {
    data class Sent(val sender: String) : ReplyResult()
    data object NotFound : ReplyResult()
    data class Ambiguous(val candidates: List<String>) : ReplyResult()
}

/**
 * Reads & replies to WhatsApp notifications via RemoteInput.
 *
 * Bug #19 fix: exact normalized sender match first; if multiple distinct senders match
 *              a partial query, returns ReplyResult.Ambiguous so Pari asks the user instead
 *              of replying to the wrong person!
 * Bug #20 fix: uses SensitiveTextFilter (catches OTP digits before OR after keyword, EN + HI).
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
        if (SensitiveTextFilter.isSensitiveText("$title $text")) return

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
                val exact = recentMessages.filter { it.sender.trim().lowercase() == q }
                if (exact.isNotEmpty()) exact.take(8)
                else recentMessages.filter { it.sender.lowercase().contains(q) }.take(8)
            }
        }

        fun replyViaRemoteInputStrict(
            context: Context,
            contactQuery: String,
            message: String,
        ): ReplyResult {
            val q = contactQuery.trim().lowercase()
            val replyable = recentMessages.filter { it.replyAction != null }

            // 1) Prefer exact match
            val exact = replyable.firstOrNull { it.sender.trim().lowercase() == q }
            val chosen = if (exact != null) {
                exact
            } else {
                // 2) Otherwise require an unambiguous single distinct sender
                val distinctMatches = replyable
                    .filter { it.sender.lowercase().contains(q) }
                    .distinctBy { it.sender.trim().lowercase() }
                when (distinctMatches.size) {
                    0 -> return ReplyResult.NotFound
                    1 -> distinctMatches.first()
                    else -> return ReplyResult.Ambiguous(distinctMatches.map { it.sender })
                }
            }

            val action = chosen.replyAction ?: return ReplyResult.NotFound
            val remoteInputs = action.remoteInputs ?: return ReplyResult.NotFound
            val intent = Intent()
            val bundle = Bundle()
            for (input in remoteInputs) {
                bundle.putCharSequence(input.resultKey, message)
            }
            RemoteInput.addResultsToIntent(remoteInputs, intent, bundle)
            val sent = runCatching {
                action.actionIntent.send(context, 0, intent)
                true
            }.recoverCatching { ex ->
                if (ex is PendingIntent.CanceledException) false else throw ex
            }.getOrDefault(false)
            return if (sent) ReplyResult.Sent(chosen.sender) else ReplyResult.NotFound
        }
    }
}

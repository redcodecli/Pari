package com.pari.assistant.phonecontrol

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.pari.assistant.core.permissions.PariPermissionId
import com.pari.assistant.service.PariAccessibilityService
import com.pari.assistant.service.PariNotificationListenerService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

data class ContactMatch(val name: String, val phone: String)

@Singleton
class CommAndCalendarTools @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun searchContacts(nameQuery: String): JsonObject {
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) {
            return permissionDenied(PariPermissionId.CONTACTS.code, "Contacts permission required.")
        }
        val matches = findContacts(nameQuery)
        if (matches.isEmpty()) return err("No contact found for '$nameQuery'")
        return buildJsonObject {
            put("status", "ok")
            put("contacts", buildJsonArray {
                matches.take(5).forEach { c ->
                    add(buildJsonObject {
                        put("name", c.name)
                        put("phone", c.phone)
                    })
                }
            })
        }
    }

    fun makeCall(contactOrNumber: String): JsonObject {
        if (!hasPermission(Manifest.permission.CALL_PHONE)) {
            return permissionDenied(PariPermissionId.PHONE.code, "Phone permission required to call.")
        }
        val number = resolveNumber(contactOrNumber)
            ?: return err("Could not find phone number for '$contactOrNumber'")
        val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(number)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ok("Calling $contactOrNumber")
        }.getOrElse { err("Could not place call") }
    }

    @Suppress("DEPRECATION")
    fun sendSms(contactOrNumber: String, message: String): JsonObject {
        val number = resolveNumber(contactOrNumber)
            ?: return err("Could not find phone number for '$contactOrNumber'")
        if (hasPermission(Manifest.permission.SEND_SMS)) {
            return runCatching {
                val smsManager = context.getSystemService(SmsManager::class.java)
                    ?: SmsManager.getDefault()
                val parts = smsManager.divideMessage(message)
                smsManager.sendMultipartTextMessage(number, null, parts, null, null)
                ok("SMS sent to $contactOrNumber")
            }.getOrElse { err("SMS failed to send") }
        }
        // Fallback opens Messages app pre-filled without silently sending
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number)}")).apply {
            putExtra("sms_body", message)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ok("Opened SMS composer for $contactOrNumber (grant SMS permission for direct send)")
        }.getOrElse { err("SMS app unavailable") }
    }

    suspend fun sendWhatsApp(contact: String, message: String): JsonObject {
        // 1) Try fast direct reply via NotificationListener RemoteInput if there's a recent notification
        if (PariNotificationListenerService.isEnabled(context) &&
            PariNotificationListenerService.replyViaRemoteInput(context, contact, message)
        ) {
            return ok("Replied to $contact on WhatsApp")
        }

        // 2) Fallback: resolve contact -> wa.me deep link -> Accessibility taps Send
        val rawNumber = resolveNumber(contact)
            ?: return err("Could not find phone number for '$contact'")
        val digitsOnly = normalizeWhatsAppDigits(rawNumber)
        val url = "https://wa.me/$digitsOnly?text=${Uri.encode(message)}"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val opened = runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (!opened) return err("WhatsApp is not installed")

        val a11y = PariAccessibilityService.instance
        return if (a11y != null) {
            val sent = a11y.tryTapWhatsAppSend()
            if (sent) ok("WhatsApp message sent to $contact")
            else ok("Opened WhatsApp chat for $contact. Tap Send to finish.")
        } else {
            ok("Opened WhatsApp chat for $contact. Enable Accessibility for auto-send.")
        }
    }

    fun readWhatsApp(contact: String?): JsonObject {
        if (!PariNotificationListenerService.isEnabled(context)) {
            return permissionDenied(
                PariPermissionId.NOTIFICATION_LISTENER.code,
                "Notification access is required to read WhatsApp messages.",
            )
        }
        val entries = PariNotificationListenerService.getUnreadForContact(contact)
        if (entries.isEmpty()) return ok("No recent unread WhatsApp messages")
        return buildJsonObject {
            put("status", "ok")
            put("messages", buildJsonArray {
                entries.forEach { entry ->
                    add(buildJsonObject {
                        put("sender", entry.sender)
                        put("text", entry.text)
                    })
                }
            })
        }
    }

    fun createCalendarEvent(title: String, startIsoOrText: String): JsonObject {
        val startMs = parseStartTimeMs(startIsoOrText)
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title.trim())
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startMs + 60L * 60L * 1000L)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ok("Opened calendar event '$title'")
        }.getOrElse { err("Calendar app unavailable") }
    }

    fun resolveNumber(contactOrNumber: String): String? {
        val clean = contactOrNumber.trim()
        val looksLikeNumber = clean.count { it.isDigit() } >= 6 &&
            clean.all { it.isDigit() || it in "+- ()" }
        if (looksLikeNumber) return clean
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) return null
        return findContacts(clean).firstOrNull()?.phone
    }

    @SuppressLint("Range")
    private fun findContacts(query: String): List<ContactMatch> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val results = mutableListOf<ContactMatch>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
        val args = arrayOf("%$q%")
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            selection,
            args,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
        )?.use { cursor ->
            while (cursor.moveToNext() && results.size < 8) {
                val name = cursor.getString(0).orEmpty()
                val phone = cursor.getString(1).orEmpty()
                if (phone.isNotBlank()) results.add(ContactMatch(name, phone))
            }
        }
        return results
    }

    private fun normalizeWhatsAppDigits(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        // Default 10-digit Indian mobile numbers to +91 for wa.me links
        return if (digits.length == 10) "91$digits" else digits
    }

    private fun parseStartTimeMs(raw: String): Long {
        val trimmed = raw.trim()
        runCatching { return Instant.parse(trimmed).toEpochMilli() }
        runCatching {
            val ldt = LocalDateTime.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
            return ldt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        return System.currentTimeMillis() + 60L * 60L * 1000L
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

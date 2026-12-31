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
import com.pari.assistant.service.ReplyResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

data class ContactMatch(val name: String, val phone: String)

/**
 * Bug #19 fix: strict exact match + ambiguity reporting for WhatsApp replies and contacts.
 * Bug #23 fix: strict Calendar time parsing with OffsetDateTime / ZonedDateTime / Instant /
 *              LocalDateTime / LocalDate; returns an explicit error instead of silently guessing +1h!
 */
@Singleton
class CommAndCalendarTools @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appLauncher: AppLauncher,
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
        val resolved = resolveNumberStrict(contactOrNumber)
        if (resolved is NumberResolution.Ambiguous) {
            return buildJsonObject {
                put("status", "ambiguous")
                put("message", "Multiple contacts match '$contactOrNumber': ${resolved.names.joinToString(", ")}. Please ask which one.")
            }
        }
        val number = (resolved as? NumberResolution.Found)?.number
            ?: return err("Could not find phone number for '$contactOrNumber'")
        val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(number)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return appLauncher.launchSafely(intent, "Calling $contactOrNumber", "Call $contactOrNumber")
    }

    @Suppress("DEPRECATION")
    fun sendSms(contactOrNumber: String, message: String): JsonObject {
        val resolved = resolveNumberStrict(contactOrNumber)
        if (resolved is NumberResolution.Ambiguous) {
            return buildJsonObject {
                put("status", "ambiguous")
                put("message", "Multiple contacts match '$contactOrNumber': ${resolved.names.joinToString(", ")}. Please ask which one.")
            }
        }
        val number = (resolved as? NumberResolution.Found)?.number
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
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number)}")).apply {
            putExtra("sms_body", message)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return appLauncher.launchSafely(
            intent,
            "Opened SMS composer for $contactOrNumber (grant SMS permission for direct send)",
            "SMS to $contactOrNumber",
        )
    }

    suspend fun sendWhatsApp(contact: String, message: String): JsonObject {
        // 1) Try strict exact/unambiguous reply via NotificationListener RemoteInput
        if (PariNotificationListenerService.isEnabled(context)) {
            when (val reply = PariNotificationListenerService.replyViaRemoteInputStrict(context, contact, message)) {
                is ReplyResult.Sent -> return ok("Replied to ${reply.sender} on WhatsApp")
                is ReplyResult.Ambiguous -> return buildJsonObject {
                    put("status", "ambiguous")
                    put(
                        "message",
                        "Multiple WhatsApp chats match '$contact': ${reply.candidates.joinToString(", ")}. " +
                            "Please ask the user which one.",
                    )
                }
                ReplyResult.NotFound -> Unit
            }
        }

        // 2) Fallback: resolve contact strictly -> wa.me deep link -> Accessibility taps Send
        val resolved = resolveNumberStrict(contact)
        if (resolved is NumberResolution.Ambiguous) {
            return buildJsonObject {
                put("status", "ambiguous")
                put("message", "Multiple contacts match '$contact': ${resolved.names.joinToString(", ")}. Please ask which one.")
            }
        }
        val rawNumber = (resolved as? NumberResolution.Found)?.number
            ?: return err("Could not find phone number for '$contact'")
        val digitsOnly = normalizeWhatsAppDigits(rawNumber)
        val url = "https://wa.me/$digitsOnly?text=${Uri.encode(message)}"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launchRes = appLauncher.launchSafely(intent, "Opened WhatsApp chat for $contact", "WhatsApp $contact")
        val launchStatus = launchRes["status"]?.toString()?.trim('"')
        if (launchStatus != "ok") return launchRes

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
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return err("Event title is empty")
        val startMs = parseStartTimeMsStrict(startIsoOrText)
            ?: return err(
                "Could not parse event start time '$startIsoOrText'. " +
                    "Use ISO-8601 format like 2026-12-31T18:30:00+05:30 or 2026-12-31T18:30:00.",
            )
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, cleanTitle)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startMs + 60L * 60L * 1000L)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return appLauncher.launchSafely(intent, "Opened calendar event '$cleanTitle'", cleanTitle)
    }

    private sealed class NumberResolution {
        data class Found(val number: String) : NumberResolution()
        data class Ambiguous(val names: List<String>) : NumberResolution()
        data object Missing : NumberResolution()
    }

    private fun resolveNumberStrict(contactOrNumber: String): NumberResolution {
        val clean = contactOrNumber.trim()
        val looksLikeNumber = clean.count { it.isDigit() } >= 6 &&
            clean.all { it.isDigit() || it in "+- ()" }
        if (looksLikeNumber) return NumberResolution.Found(clean)
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) return NumberResolution.Missing

        val matches = findContacts(clean)
        if (matches.isEmpty()) return NumberResolution.Missing
        val exact = matches.firstOrNull { it.name.trim().equals(clean, ignoreCase = true) }
        if (exact != null) return NumberResolution.Found(exact.phone)
        val distinct = matches.distinctBy { it.name.trim().lowercase() }
        return if (distinct.size == 1) NumberResolution.Found(distinct.first().phone)
        else NumberResolution.Ambiguous(distinct.take(5).map { it.name })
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
            while (cursor.moveToNext() && results.size < 12) {
                val name = cursor.getString(0).orEmpty()
                val phone = cursor.getString(1).orEmpty()
                if (phone.isNotBlank()) results.add(ContactMatch(name, phone))
            }
        }
        return results
    }

    private fun normalizeWhatsAppDigits(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return if (digits.length == 10) "91$digits" else digits
    }

    private fun parseStartTimeMsStrict(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        runCatching { return Instant.parse(trimmed).toEpochMilli() }
        runCatching { return ZonedDateTime.parse(trimmed, DateTimeFormatter.ISO_ZONED_DATE_TIME).toInstant().toEpochMilli() }
        runCatching { return OffsetDateTime.parse(trimmed, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli() }
        runCatching {
            return LocalDateTime.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        runCatching {
            return LocalDateTime.parse(trimmed, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        runCatching {
            return LocalDate.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE)
                .atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        return null
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

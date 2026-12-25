package com.pari.assistant.core.permissions

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.pari.assistant.service.PariAccessibilityService
import com.pari.assistant.service.PariNotificationListenerService

enum class PariPermissionId(
    val code: String,
    val titleRes: String,
) {
    MICROPHONE("RECORD_AUDIO", "Microphone"),
    POST_NOTIFICATIONS("POST_NOTIFICATIONS", "Post Notifications"),
    OVERLAY("SYSTEM_ALERT_WINDOW", "Overlay"),
    ACCESSIBILITY("ACCESSIBILITY", "Accessibility"),
    NOTIFICATION_LISTENER("NOTIFICATION_LISTENER", "Notification access"),
    CONTACTS("READ_CONTACTS", "Contacts"),
    PHONE("CALL_PHONE", "Phone"),
    SMS("SEND_SMS", "SMS"),
    CALENDAR("CALENDAR", "Calendar"),
    ALARM("SET_ALARM", "Alarm"),
    CAMERA("CAMERA", "Camera"),
    WRITE_SETTINGS("WRITE_SETTINGS", "Modify System Settings"),
    DND("DND_ACCESS", "Do Not Disturb Access"),
    SCREEN_CAPTURE("SCREEN_CAPTURE", "Screen capture"),
    BATTERY("BATTERY_OPT", "Battery optimisation"),
    LOCATION("LOCATION", "Location");

    companion object {
        fun fromCode(code: String): PariPermissionId? = entries.firstOrNull { it.code == code }
    }
}

data class PermissionStatusItem(
    val id: PariPermissionId,
    val isGranted: Boolean,
    val isSpecialAccess: Boolean,
)

object PermissionHelper {

    fun isGranted(context: Context, id: PariPermissionId): Boolean = when (id) {
        PariPermissionId.MICROPHONE -> hasRuntime(context, android.Manifest.permission.RECORD_AUDIO)
        PariPermissionId.POST_NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasRuntime(context, android.Manifest.permission.POST_NOTIFICATIONS)
        } else true
        PariPermissionId.OVERLAY -> Settings.canDrawOverlays(context)
        PariPermissionId.ACCESSIBILITY -> PariAccessibilityService.isEnabledInSettings(context)
        PariPermissionId.NOTIFICATION_LISTENER -> PariNotificationListenerService.isEnabled(context)
        PariPermissionId.CONTACTS -> hasRuntime(context, android.Manifest.permission.READ_CONTACTS)
        PariPermissionId.PHONE -> hasRuntime(context, android.Manifest.permission.CALL_PHONE)
        PariPermissionId.SMS -> hasRuntime(context, android.Manifest.permission.SEND_SMS)
        PariPermissionId.CALENDAR -> hasRuntime(context, android.Manifest.permission.READ_CALENDAR) &&
            hasRuntime(context, android.Manifest.permission.WRITE_CALENDAR)
        // SET_ALARM is a normal permission auto-granted at install time
        PariPermissionId.ALARM -> true
        PariPermissionId.CAMERA -> hasRuntime(context, android.Manifest.permission.CAMERA)
        PariPermissionId.WRITE_SETTINGS -> Settings.System.canWrite(context)
        PariPermissionId.DND -> {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            nm.isNotificationPolicyAccessGranted
        }
        // MediaProjection consent is per-session on Android 14+
        PariPermissionId.SCREEN_CAPTURE -> false
        PariPermissionId.BATTERY -> {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(context.packageName)
        }
        PariPermissionId.LOCATION -> hasRuntime(context, android.Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    fun getAllStatuses(context: Context): List<PermissionStatusItem> = listOf(
        PariPermissionId.MICROPHONE,
        PariPermissionId.OVERLAY,
        PariPermissionId.ACCESSIBILITY,
        PariPermissionId.NOTIFICATION_LISTENER,
        PariPermissionId.CONTACTS,
        PariPermissionId.PHONE,
        PariPermissionId.SMS,
        PariPermissionId.CALENDAR,
        PariPermissionId.ALARM,
        PariPermissionId.CAMERA,
        PariPermissionId.WRITE_SETTINGS,
        PariPermissionId.DND,
        PariPermissionId.SCREEN_CAPTURE,
        PariPermissionId.BATTERY,
        PariPermissionId.POST_NOTIFICATIONS,
    ).map { id ->
        val special = id in setOf(
            PariPermissionId.OVERLAY,
            PariPermissionId.ACCESSIBILITY,
            PariPermissionId.NOTIFICATION_LISTENER,
            PariPermissionId.WRITE_SETTINGS,
            PariPermissionId.DND,
            PariPermissionId.BATTERY,
            PariPermissionId.SCREEN_CAPTURE,
        )
        PermissionStatusItem(id, isGranted(context, id), special)
    }

    fun runtimePermissionsFor(id: PariPermissionId): Array<String> = when (id) {
        PariPermissionId.MICROPHONE -> arrayOf(android.Manifest.permission.RECORD_AUDIO)
        PariPermissionId.POST_NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(android.Manifest.permission.POST_NOTIFICATIONS)
        } else emptyArray()
        PariPermissionId.CONTACTS -> arrayOf(android.Manifest.permission.READ_CONTACTS)
        PariPermissionId.PHONE -> arrayOf(android.Manifest.permission.CALL_PHONE)
        PariPermissionId.SMS -> arrayOf(android.Manifest.permission.SEND_SMS)
        PariPermissionId.CALENDAR -> arrayOf(
            android.Manifest.permission.READ_CALENDAR,
            android.Manifest.permission.WRITE_CALENDAR,
        )
        PariPermissionId.CAMERA -> arrayOf(android.Manifest.permission.CAMERA)
        PariPermissionId.LOCATION -> arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        else -> emptyArray()
    }

    fun deepLinkIntent(context: Context, id: PariPermissionId): Intent {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val intent = when (id) {
            PariPermissionId.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)
            PariPermissionId.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            PariPermissionId.NOTIFICATION_LISTENER -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            PariPermissionId.WRITE_SETTINGS -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkgUri)
            PariPermissionId.DND -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            PariPermissionId.BATTERY -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri)
            else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
        }
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun hasRuntime(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

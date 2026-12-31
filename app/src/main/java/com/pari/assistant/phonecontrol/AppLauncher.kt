package com.pari.assistant.phonecontrol

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.pari.assistant.core.lifecycle.AppVisibilityTracker
import com.pari.assistant.service.ConfirmNotificationHelper
import com.pari.assistant.service.PariAccessibilityService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bug #7 fix: Android 10+ blocks background Activity launches unless Pari is foreground,
 * has Accessibility enabled, or has Overlay permission. Check first and fall back honestly
 * to a tap-to-open notification instead of falsely returning "ok".
 */
@Singleton
class AppLauncher @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun launchSafely(intent: Intent, successMessage: String, notifTitle: String): JsonObject {
        val canStartDirectly = AppVisibilityTracker.currentlyForeground ||
            Settings.canDrawOverlays(context) ||
            PariAccessibilityService.isEnabledInSettings(context)

        if (!canStartDirectly) {
            ConfirmNotificationHelper.postTapToOpenNotification(context, notifTitle, intent)
            return buildJsonObject {
                put("status", "needs_tap")
                put(
                    "message",
                    "Android blocks background app launches without Overlay or Accessibility. " +
                        "Posted a notification — tap it to open $notifTitle.",
                )
            }
        }
        return runCatching {
            context.startActivity(intent)
            ok(successMessage)
        }.getOrElse {
            ConfirmNotificationHelper.postTapToOpenNotification(context, notifTitle, intent)
            buildJsonObject {
                put("status", "needs_tap")
                put("message", "Could not open directly — posted a notification to tap for $notifTitle.")
            }
        }
    }

    fun openApp(appName: String): JsonObject {
        val query = appName.trim().lowercase()
        if (query.isEmpty()) return err("App name is empty")
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = pm.queryIntentActivities(mainIntent, 0)

        val exact = activities.firstOrNull {
            it.loadLabel(pm).toString().lowercase() == query
        }
        val partial = exact ?: activities.firstOrNull {
            it.loadLabel(pm).toString().lowercase().contains(query) ||
                it.activityInfo.packageName.lowercase().contains(query)
        }
        if (partial == null) {
            return err("Could not find installed app matching '$appName'")
        }
        val label = partial.loadLabel(pm).toString()
        val pkg = partial.activityInfo.packageName
        val launch = pm.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return err("App '$appName' cannot be launched")
        return launchSafely(launch, "Opened $label", label)
    }

    fun openUrl(rawUrl: String): JsonObject {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return err("URL is empty")
        val normalized = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalized)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return launchSafely(intent, "Opened $normalized", "Open link")
    }

    fun searchWeb(query: String): JsonObject {
        val q = query.trim()
        if (q.isEmpty()) return err("Search query is empty")
        val searchIntent = Intent(Intent.ACTION_WEB_SEARCH).apply {
            putExtra(android.app.SearchManager.QUERY, q)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val fallback = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=${Uri.encode(q)}"),
        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

        val target = if (searchIntent.resolveActivity(context.packageManager) != null) searchIntent else fallback
        return launchSafely(target, "Searching Google for $q", "Search: $q")
    }

    fun navigateTo(place: String): JsonObject {
        val q = place.trim()
        if (q.isEmpty()) return err("Destination is empty")
        val navIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("google.navigation:q=${Uri.encode(q)}"),
        ).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val fallback = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("geo:0,0?q=${Uri.encode(q)}"),
        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

        val target = if (navIntent.resolveActivity(context.packageManager) != null) navIntent else fallback
        return launchSafely(target, "Starting navigation to $q", "Maps: $q")
    }

    fun openSettingsPanel(panel: String): JsonObject {
        val action = when (panel.lowercase().trim()) {
            "wifi", "wi-fi" -> Settings.Panel.ACTION_WIFI
            "internet", "mobile", "data" -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display", "brightness" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "volume" -> Settings.Panel.ACTION_VOLUME
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return launchSafely(intent, "Opened $panel settings", "$panel settings")
    }
}

internal fun ok(message: String): JsonObject = buildJsonObject {
    put("status", "ok")
    put("message", message)
}

internal fun err(message: String): JsonObject = buildJsonObject {
    put("status", "error")
    put("message", message)
}

internal fun permissionDenied(permissionCode: String, message: String): JsonObject = buildJsonObject {
    put("status", "permission_denied")
    put("permission", permissionCode)
    put("message", message)
}

package com.pari.assistant.phonecontrol

import android.content.Context
import com.pari.assistant.core.gemini.MissingPermissionBanner
import com.pari.assistant.core.gemini.PendingConfirmation
import com.pari.assistant.core.gemini.ServerFunctionCall
import com.pari.assistant.core.lifecycle.AppVisibilityTracker
import com.pari.assistant.core.permissions.PariPermissionId
import com.pari.assistant.core.security.SensitiveTextFilter
import com.pari.assistant.core.settings.SettingsRepository
import com.pari.assistant.service.ConfirmNotificationHelper
import com.pari.assistant.service.PariAccessibilityService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

sealed class ToolDispatchResult {
    data class Immediate(val callId: String, val name: String, val response: JsonObject) : ToolDispatchResult()
    data class AwaitingConfirmation(val pending: PendingConfirmation) : ToolDispatchResult()
}

data class ExecutedConfirmation(
    val callId: String,
    val toolName: String,
    val response: JsonObject,
)

/**
 * Routes Gemini Live tool calls to real Kotlin phone control classes.
 *
 * Fixes included:
 *  - Bug #15: Risky tap targets (Send/Pay/Buy/Delete/Confirm/etc.) and sensitive type_text fields require confirm
 *  - Bug #16: Shows actionable Haan/Nahi notification when Pari is in the background
 *  - Bug #17: Maintains a FIFO queue of pending confirmations (never overwrites!) and returns real
 *             toolResponse to Gemini only after user confirms or rejects
 *  - Bug #18: Supports cancelling pending confirmations on toolCallCancellation
 */
@Singleton
class ToolRouter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appLauncher: AppLauncher,
    private val alarmTimerTool: AlarmTimerTool,
    private val systemControlTools: SystemControlTools,
    private val youTubeAndMediaTool: YouTubeAndMediaTool,
    private val commAndCalendarTools: CommAndCalendarTools,
    private val contextAndMemoryTools: ContextAndMemoryTools,
    private val accessibilityAndScreenTools: AccessibilityAndScreenTools,
    private val settingsRepository: SettingsRepository,
    private val json: Json,
) {
    private val queueLock = Any()
    private val confirmationQueue = ArrayDeque<PendingConfirmation>()

    private val _pendingConfirmation = MutableStateFlow<PendingConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingConfirmation?> = _pendingConfirmation.asStateFlow()

    private val _missingPermission = MutableStateFlow<MissingPermissionBanner?>(null)
    val missingPermission: StateFlow<MissingPermissionBanner?> = _missingPermission.asStateFlow()

    fun dismissPermissionBanner() {
        _missingPermission.value = null
    }

    suspend fun handleCall(call: ServerFunctionCall): ToolDispatchResult {
        val confirmRequired = settingsRepository.settingsFlow.first().confirmBeforeActions
        if (confirmRequired) {
            val riskyPrompt = evaluateConfirmationPrompt(call.name, call.args)
            if (riskyPrompt != null) {
                val pending = PendingConfirmation(
                    callId = call.id,
                    toolName = call.name,
                    promptText = riskyPrompt,
                    argsJson = call.args.toString(),
                )
                enqueueConfirmation(pending)
                if (!AppVisibilityTracker.currentlyForeground) {
                    ConfirmNotificationHelper.showConfirmNotification(context, pending)
                }
                return ToolDispatchResult.AwaitingConfirmation(pending)
            }
        }
        return ToolDispatchResult.Immediate(
            callId = call.id,
            name = call.name,
            response = executeDirect(call.name, call.args),
        )
    }

    suspend fun confirm(callId: String? = null): ExecutedConfirmation? {
        val pending = popConfirmation(callId) ?: return null
        ConfirmNotificationHelper.cancel(context, pending.callId)
        val args = runCatching { json.parseToJsonElement(pending.argsJson).jsonObject }
            .getOrDefault(JsonObject(emptyMap()))
        val res = executeDirect(pending.toolName, args)
        return ExecutedConfirmation(pending.callId, pending.toolName, res)
    }

    fun reject(callId: String? = null): ExecutedConfirmation? {
        val pending = popConfirmation(callId) ?: return null
        ConfirmNotificationHelper.cancel(context, pending.callId)
        return ExecutedConfirmation(
            callId = pending.callId,
            toolName = pending.toolName,
            response = err("User declined this action."),
        )
    }

    fun cancelPendingByIds(ids: Set<String>) {
        if (ids.isEmpty()) return
        synchronized(queueLock) {
            val iter = confirmationQueue.iterator()
            while (iter.hasNext()) {
                val item = iter.next()
                if (item.callId in ids) {
                    ConfirmNotificationHelper.cancel(context, item.callId)
                    iter.remove()
                }
            }
            _pendingConfirmation.value = confirmationQueue.firstOrNull()
        }
    }

    fun clearAllPending() {
        synchronized(queueLock) {
            confirmationQueue.forEach { ConfirmNotificationHelper.cancel(context, it.callId) }
            confirmationQueue.clear()
            _pendingConfirmation.value = null
        }
    }

    suspend fun recentFactsForPersona(): List<String> =
        contextAndMemoryTools.recentFactsForPersona()

    private fun enqueueConfirmation(pending: PendingConfirmation) {
        synchronized(queueLock) {
            confirmationQueue.addLast(pending)
            _pendingConfirmation.value = confirmationQueue.firstOrNull()
        }
    }

    private fun popConfirmation(callId: String?): PendingConfirmation? {
        synchronized(queueLock) {
            val item = if (callId.isNullOrEmpty()) {
                confirmationQueue.removeFirstOrNull()
            } else {
                val found = confirmationQueue.firstOrNull { it.callId == callId }
                if (found != null) confirmationQueue.remove(found)
                found
            }
            _pendingConfirmation.value = confirmationQueue.firstOrNull()
            return item
        }
    }

    private fun evaluateConfirmationPrompt(name: String, args: JsonObject): String? {
        return when (name) {
            "send_whatsapp" -> "WhatsApp bhej doon ${args.str("contact")} ko: \"${args.str("message")}\"?"
            "send_sms" -> "SMS bhej doon ${args.str("contact")} ko: \"${args.str("message")}\"?"
            "make_call" -> "${args.str("contact")} ko call laga doon?"
            "take_screenshot" -> "Screenshot le loon?"
            "tap" -> {
                val a11y = PariAccessibilityService.instance ?: return null
                val (sx, sy) = accessibilityAndScreenTools.scaleToScreenPixels(
                    args.float("x"),
                    args.float("y"),
                    args.bool("normalized", false),
                )
                val label = a11y.describeNodeAt(sx, sy) ?: return null
                if (SensitiveTextFilter.isRiskyActionLabel(label) || SensitiveTextFilter.isSensitiveText(label)) {
                    "\"$label\" button daba doon?"
                } else {
                    null
                }
            }
            "type_text" -> {
                val a11y = PariAccessibilityService.instance ?: return null
                val text = args.str("text")
                if (a11y.isFocusedFieldSensitive() || SensitiveTextFilter.isSensitiveText(text)) {
                    "Sensitive field mein text type kar doon?"
                } else {
                    null
                }
            }
            else -> null
        }
    }

    private suspend fun executeDirect(name: String, args: JsonObject): JsonObject {
        val result = when (name) {
            "open_app" -> appLauncher.openApp(args.str("appName"))
            "open_url" -> appLauncher.openUrl(args.str("url"))
            "search_web" -> appLauncher.searchWeb(args.str("query"))
            "play_youtube" -> youTubeAndMediaTool.playYouTube(args.str("query"))
            "youtube_control" -> youTubeAndMediaTool.mediaControl(args.str("action"))
            "send_whatsapp" -> commAndCalendarTools.sendWhatsApp(args.str("contact"), args.str("message"))
            "read_whatsapp" -> commAndCalendarTools.readWhatsApp(args.str("contact").ifBlank { null })
            "send_sms" -> commAndCalendarTools.sendSms(args.str("contact"), args.str("message"))
            "make_call" -> commAndCalendarTools.makeCall(args.str("contact"))
            "set_alarm" -> alarmTimerTool.setAlarm(args.str("time"), args.str("label"))
            "set_timer" -> alarmTimerTool.setTimer(args.int("seconds", 60), args.str("label"))
            "set_volume" -> systemControlTools.setVolume(args.int("level", 50))
            "mute" -> systemControlTools.mute(args.bool("muted", true))
            "set_brightness" -> systemControlTools.setBrightness(args.int("percent", 50))
            "toggle_flashlight" -> systemControlTools.toggleFlashlight(args.bool("on", true))
            "toggle_wifi" -> systemControlTools.toggleWifiPanel()
            "toggle_bluetooth" -> systemControlTools.toggleBluetoothPanel()
            "toggle_dnd" -> systemControlTools.toggleDnd(args.bool("on", true))
            "take_screenshot" -> accessibilityAndScreenTools.takeScreenshot()
            "read_screen" -> accessibilityAndScreenTools.readScreen()
            "tap" -> accessibilityAndScreenTools.tap(
                args.float("x"),
                args.float("y"),
                args.bool("normalized", false),
            )
            "type_text" -> accessibilityAndScreenTools.typeText(args.str("text"))
            "scroll" -> accessibilityAndScreenTools.scroll(args.str("direction", "down"))
            "press_back" -> accessibilityAndScreenTools.pressBack()
            "press_home" -> accessibilityAndScreenTools.pressHome()
            "press_recents" -> accessibilityAndScreenTools.pressRecents()
            "get_location" -> contextAndMemoryTools.getLocation()
            "get_weather" -> contextAndMemoryTools.getWeather(args.str("city"))
            "create_calendar_event" -> commAndCalendarTools.createCalendarEvent(args.str("title"), args.str("start"))
            "search_contacts" -> commAndCalendarTools.searchContacts(args.str("name"))
            "navigate_to" -> appLauncher.navigateTo(args.str("place"))
            "clipboard_read" -> systemControlTools.clipboardRead()
            "clipboard_write" -> systemControlTools.clipboardWrite(args.str("text"))
            "open_settings" -> appLauncher.openSettingsPanel(args.str("panel"))
            "remember" -> contextAndMemoryTools.rememberFact(args.str("fact"))
            "recall" -> contextAndMemoryTools.recall(args.str("query"))
            else -> err("Unknown tool '$name'")
        }

        val status = result["status"]?.jsonPrimitive?.content
        if (status == "permission_denied") {
            val code = result["permission"]?.jsonPrimitive?.content.orEmpty()
            val label = PariPermissionId.fromCode(code)?.titleRes ?: code
            _missingPermission.value = MissingPermissionBanner(code, label)
        }
        return result
    }

    private fun JsonObject.str(key: String, default: String = ""): String =
        this[key]?.jsonPrimitive?.content ?: default

    private fun JsonObject.int(key: String, default: Int = 0): Int =
        this[key]?.jsonPrimitive?.intOrNull ?: default

    private fun JsonObject.float(key: String, default: Float = 0f): Float =
        this[key]?.jsonPrimitive?.floatOrNull ?: default

    private fun JsonObject.bool(key: String, default: Boolean = false): Boolean =
        this[key]?.jsonPrimitive?.booleanOrNull ?: default
}

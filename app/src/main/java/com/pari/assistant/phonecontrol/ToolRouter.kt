package com.pari.assistant.phonecontrol

import com.pari.assistant.core.gemini.MissingPermissionBanner
import com.pari.assistant.core.gemini.PendingConfirmation
import com.pari.assistant.core.gemini.ServerFunctionCall
import com.pari.assistant.core.permissions.PariPermissionId
import com.pari.assistant.core.settings.SettingsRepository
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

/**
 * Routes Gemini Live tool calls to real Kotlin phone control classes.
 * Enforces explicit Haan/Nahi confirmation for calls, WhatsApp, SMS, and screenshots
 * whenever the user has "Confirm before sending messages/calls" enabled (default ON).
 */
@Singleton
class ToolRouter @Inject constructor(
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
    private val _pendingConfirmation = MutableStateFlow<PendingConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingConfirmation?> = _pendingConfirmation.asStateFlow()

    private val _missingPermission = MutableStateFlow<MissingPermissionBanner?>(null)
    val missingPermission: StateFlow<MissingPermissionBanner?> = _missingPermission.asStateFlow()

    fun dismissPermissionBanner() {
        _missingPermission.value = null
    }

    fun dismissConfirmation() {
        _pendingConfirmation.value = null
    }

    suspend fun handleCall(call: ServerFunctionCall): JsonObject {
        val confirmRequired = settingsRepository.settingsFlow.first().confirmBeforeActions
        if (confirmRequired && call.name in CONFIRM_GATED_TOOLS) {
            val prompt = buildConfirmPrompt(call.name, call.args)
            _pendingConfirmation.value = PendingConfirmation(
                callId = call.id,
                toolName = call.name,
                promptText = prompt,
                argsJson = call.args.toString(),
            )
            return needsConfirmation(call.name, prompt)
        }
        return executeDirect(call.name, call.args)
    }

    suspend fun confirmPending(): JsonObject? {
        val pending = _pendingConfirmation.value ?: return null
        _pendingConfirmation.value = null
        val args = runCatching { json.parseToJsonElement(pending.argsJson).jsonObject }
            .getOrDefault(JsonObject(emptyMap()))
        return executeDirect(pending.toolName, args)
    }

    suspend fun recentFactsForPersona(): List<String> =
        contextAndMemoryTools.recentFactsForPersona()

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
            "tap" -> accessibilityAndScreenTools.tap(args.float("x"), args.float("y"))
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

        // If any tool returned permission_denied, surface a one-tap Enable banner on HomeScreen
        val status = result["status"]?.jsonPrimitive?.content
        if (status == "permission_denied") {
            val code = result["permission"]?.jsonPrimitive?.content.orEmpty()
            val label = PariPermissionId.fromCode(code)?.titleRes ?: code
            _missingPermission.value = MissingPermissionBanner(code, label)
        }
        return result
    }

    private fun buildConfirmPrompt(name: String, args: JsonObject): String = when (name) {
        "send_whatsapp" -> "WhatsApp bhej doon ${args.str("contact")} ko: \"${args.str("message")}\"?"
        "send_sms" -> "SMS bhej doon ${args.str("contact")} ko: \"${args.str("message")}\"?"
        "make_call" -> "${args.str("contact")} ko call laga doon?"
        "take_screenshot" -> "Screenshot le loon?"
        else -> "Ye action kar doon?"
    }

    private fun JsonObject.str(key: String, default: String = ""): String =
        this[key]?.jsonPrimitive?.content ?: default

    private fun JsonObject.int(key: String, default: Int = 0): Int =
        this[key]?.jsonPrimitive?.intOrNull ?: default

    private fun JsonObject.float(key: String, default: Float = 0f): Float =
        this[key]?.jsonPrimitive?.floatOrNull ?: default

    private fun JsonObject.bool(key: String, default: Boolean = false): Boolean =
        this[key]?.jsonPrimitive?.booleanOrNull ?: default

    companion object {
        private val CONFIRM_GATED_TOOLS = setOf(
            "send_whatsapp",
            "send_sms",
            "make_call",
            "take_screenshot",
        )
    }
}

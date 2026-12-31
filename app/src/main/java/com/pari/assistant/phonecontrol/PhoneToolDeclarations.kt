package com.pari.assistant.phonecontrol

import com.pari.assistant.core.gemini.FunctionDeclaration
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Full Gemini Live functionDeclaration schema for every phone control tool (§6).
 */
object PhoneToolDeclarations {

    val ALL: List<FunctionDeclaration> = listOf(
        fn("open_app", "Open an installed Android app by spoken name.",
            props("appName" to str("Display name or package hint of the app")), listOf("appName")),
        fn("open_url", "Open a website URL in the browser.",
            props("url" to str("HTTP or HTTPS URL")), listOf("url")),
        fn("search_web", "Search Google for a query.",
            props("query" to str("Search query")), listOf("query")),
        fn("play_youtube", "Search and play a video or song on YouTube.",
            props("query" to str("Song or video title")), listOf("query")),
        fn("youtube_control", "Control active media/YouTube playback.",
            props("action" to str("play, pause, toggle, next, previous, stop, volume_up, or volume_down")), listOf("action")),
        fn("send_whatsapp", "Send a WhatsApp message to a contact (app confirms if enabled).",
            props("contact" to str("Contact name or phone number"), "message" to str("Message text")),
            listOf("contact", "message")),
        fn("read_whatsapp", "Read latest unread WhatsApp messages from notifications.",
            props("contact" to str("Optional contact name filter")), emptyList()),
        fn("send_sms", "Send an SMS message to a contact (app confirms if enabled).",
            props("contact" to str("Contact name or phone number"), "message" to str("SMS text")),
            listOf("contact", "message")),
        fn("make_call", "Place a phone call to a contact (app confirms if enabled).",
            props("contact" to str("Contact name or phone number")), listOf("contact")),
        fn("set_alarm", "Set an alarm on the Clock app.",
            props("time" to str("Time such as '07:30' or '7:30 am'"), "label" to str("Optional alarm label")),
            listOf("time")),
        fn("set_timer", "Start a countdown timer.",
            props("seconds" to int("Duration in seconds"), "label" to str("Optional timer label")),
            listOf("seconds")),
        fn("set_volume", "Set media volume percentage (0-100).",
            props("level" to int("Volume percentage 0..100")), listOf("level")),
        fn("mute", "Mute or unmute media volume.",
            props("muted" to bool("True to mute, false to unmute")), emptyList()),
        fn("set_brightness", "Set screen brightness percentage (5-100).",
            props("percent" to int("Brightness percentage 5..100")), listOf("percent")),
        fn("toggle_flashlight", "Turn device torch/flashlight on or off.",
            props("on" to bool("True for on, false for off")), listOf("on")),
        fn("toggle_wifi", "Open the Wi-Fi system panel so the user can toggle Wi-Fi.",
            props("on" to bool("Desired state")), emptyList()),
        fn("toggle_bluetooth", "Open Bluetooth settings so the user can toggle Bluetooth.",
            props("on" to bool("Desired state")), emptyList()),
        fn("toggle_dnd", "Turn Do Not Disturb mode on or off.",
            props("on" to bool("True for on, false for off")), listOf("on")),
        fn("take_screenshot", "Capture a screenshot to Pictures/Pari (requires screen capture consent).",
            emptyProps(), emptyList()),
        fn("read_screen", "Read visible text from the current screen using Accessibility.",
            emptyProps(), emptyList()),
        fn("tap", "Tap screen coordinates using Accessibility. Pass coordinates from the latest screenshot frame, or set normalized=true for 0..1000 coordinates.",
            props(
                "x" to num("X coordinate"),
                "y" to num("Y coordinate"),
                "normalized" to bool("Optional: true if x/y are in 0..1000 normalized range"),
            ), listOf("x", "y")),
        fn("type_text", "Type text into the focused input field using Accessibility.",
            props("text" to str("Text to type")), listOf("text")),
        fn("scroll", "Scroll screen up, down, left, or right using Accessibility.",
            props("direction" to str("up, down, left, or right")), listOf("direction")),
        fn("press_back", "Press the system Back button.", emptyProps(), emptyList()),
        fn("press_home", "Go to the Android Home screen.", emptyProps(), emptyList()),
        fn("press_recents", "Open Recent apps switcher.", emptyProps(), emptyList()),
        fn("get_location", "Get current approximate device location.", emptyProps(), emptyList()),
        fn("get_weather", "Get current weather for a city.",
            props("city" to str("City name")), listOf("city")),
        fn("create_calendar_event", "Create a calendar event.",
            props("title" to str("Event title"), "start" to str("ISO-8601 date-time string")),
            listOf("title")),
        fn("search_contacts", "Look up a contact phone number by name.",
            props("name" to str("Contact name")), listOf("name")),
        fn("navigate_to", "Start Google Maps navigation to a place.",
            props("place" to str("Destination name or address")), listOf("place")),
        fn("clipboard_read", "Read current clipboard text (sensitive numeric codes hidden).",
            emptyProps(), emptyList()),
        fn("clipboard_write", "Copy text to the clipboard.",
            props("text" to str("Text to copy")), listOf("text")),
        fn("open_settings", "Open an Android settings screen.",
            props("panel" to str("wifi, internet, bluetooth, display, sound, battery, apps, location, or accessibility")),
            listOf("panel")),
        fn("remember", "Save a personal fact or preference into long-term local memory.",
            props("fact" to str("Short fact to remember")), listOf("fact")),
        fn("recall", "Recall saved facts from local memory.",
            props("query" to str("Search query or empty string for recent facts")), emptyList()),
    )

    private fun fn(
        name: String,
        description: String,
        properties: JsonObject,
        required: List<String>,
    ): FunctionDeclaration = FunctionDeclaration(
        name = name,
        description = description,
        parameters = buildJsonObject {
            put("type", "object")
            put("properties", properties)
            if (required.isNotEmpty()) {
                put("required", buildJsonArray { required.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
            }
        },
    )

    private fun emptyProps(): JsonObject = JsonObject(emptyMap())

    private fun props(vararg entries: Pair<String, JsonObject>): JsonObject = buildJsonObject {
        entries.forEach { (k, v) -> put(k, v) }
    }

    private fun str(desc: String) = buildJsonObject {
        put("type", "string")
        put("description", desc)
    }

    private fun int(desc: String) = buildJsonObject {
        put("type", "integer")
        put("description", desc)
    }

    private fun num(desc: String) = buildJsonObject {
        put("type", "number")
        put("description", desc)
    }

    private fun bool(desc: String) = buildJsonObject {
        put("type", "boolean")
        put("description", desc)
    }
}

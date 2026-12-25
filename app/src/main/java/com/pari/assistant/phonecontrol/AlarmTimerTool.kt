package com.pari.assistant.phonecontrol

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AlarmTimerTool @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    /**
     * Accepts "HH:mm" (24h) or "7:30 am"/"7:30 pm".
     */
    fun setAlarm(time: String, label: String): JsonObject {
        val parsed = parseTime(time) ?: return err("Could not understand alarm time '$time'. Use HH:mm or 7:30 am.")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, parsed.first)
            putExtra(AlarmClock.EXTRA_MINUTES, parsed.second)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ok("Alarm set for %02d:%02d".format(parsed.first, parsed.second))
        }.getOrElse { err("Clock app unavailable") }
    }

    fun setTimer(seconds: Int, label: String): JsonObject {
        if (seconds <= 0) return err("Timer duration must be positive seconds")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ok("Timer started for $seconds seconds")
        }.getOrElse { err("Clock app unavailable") }
    }

    private fun parseTime(raw: String): Pair<Int, Int>? {
        val clean = raw.trim().lowercase()
        val match = Regex("""^(\d{1,2})(?::(\d{2}))?\s*(am|pm)?$""").matchEntire(clean) ?: return null
        var hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        val mer = match.groupValues[3]
        if (minute !in 0..59) return null
        if (mer == "pm" && hour in 1..11) hour += 12
        if (mer == "am" && hour == 12) hour = 0
        if (hour !in 0..23) return null
        return hour to minute
    }
}

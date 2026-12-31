package com.pari.assistant.phonecontrol

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.view.KeyEvent
import com.pari.assistant.service.PariAccessibilityService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class YouTubeAndMediaTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appLauncher: AppLauncher,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    suspend fun playYouTube(query: String): JsonObject {
        val q = query.trim()
        if (q.isEmpty()) return err("YouTube query is empty")
        val appUri = Uri.parse("vnd.youtube://results?search_query=${Uri.encode(q)}")
        val webUri = Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(q)}")
        val appIntent = Intent(Intent.ACTION_VIEW, appUri).apply {
            setPackage("com.google.android.youtube")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val fallback = Intent(Intent.ACTION_VIEW, webUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val target = if (appIntent.resolveActivity(context.packageManager) != null) appIntent else fallback
        val launchRes = appLauncher.launchSafely(target, "Opened YouTube search for $q", "YouTube: $q")
        val launchStatus = launchRes["status"]?.toString()?.trim('"')
        if (launchStatus != "ok") return launchRes

        val a11y = PariAccessibilityService.instance
        return if (a11y != null) {
            val clicked = a11y.tryTapFirstYouTubeResult()
            if (clicked) ok("Playing $q on YouTube") else ok("Opened YouTube search for $q")
        } else {
            ok("Opened YouTube search for $q. Enable Accessibility to auto-play first result.")
        }
    }

    fun mediaControl(action: String): JsonObject {
        val normalized = action.trim().lowercase()
        val keyCode = when (normalized) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "toggle", "play_pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next", "skip" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev", "back" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            "volume_up" -> {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                return ok("Volume increased")
            }
            "volume_down" -> {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                return ok("Volume decreased")
            }
            else -> return err("Unknown media action '$action'")
        }
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return ok("Media action '$normalized' sent")
    }
}

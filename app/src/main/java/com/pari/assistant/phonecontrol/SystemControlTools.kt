package com.pari.assistant.phonecontrol

import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.provider.Settings
import com.pari.assistant.core.permissions.PariPermissionId
import com.pari.assistant.core.security.SensitiveTextFilter
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SystemControlTools @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val clipboardManager =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    fun setVolume(levelPercent: Int): JsonObject {
        val clamped = levelPercent.coerceIn(0, 100)
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val target = ((clamped / 100f) * max).toInt().coerceIn(0, max)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
        return ok("Media volume set to $clamped%")
    }

    fun mute(enableMute: Boolean = true): JsonObject {
        val flag = if (enableMute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, flag, AudioManager.FLAG_SHOW_UI)
        return ok(if (enableMute) "Media muted" else "Media unmuted")
    }

    fun setBrightness(percent: Int): JsonObject {
        if (!Settings.System.canWrite(context)) {
            return permissionDenied(
                PariPermissionId.WRITE_SETTINGS.code,
                "Modify System Settings permission is needed to change brightness.",
            )
        }
        val clamped = percent.coerceIn(5, 100)
        val value = (clamped * 255 / 100).coerceIn(1, 255)
        Settings.System.putInt(
            context.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
        )
        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
        return ok("Brightness set to $clamped%")
    }

    fun toggleFlashlight(on: Boolean): JsonObject {
        val torchId = runCatching {
            cameraManager.cameraIdList.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull() ?: return err("No flashlight available on this device")

        return runCatching {
            cameraManager.setTorchMode(torchId, on)
            ok(if (on) "Flashlight turned on" else "Flashlight turned off")
        }.getOrElse {
            err("Could not toggle flashlight")
        }
    }

    // Android 10+ forbids silent Wi-Fi/Bluetooth toggling — opens the official system panel honestly.
    fun toggleWifiPanel(): JsonObject {
        val intent = Intent(Settings.Panel.ACTION_WIFI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            ok("Android requires manual tap to toggle Wi-Fi — opened Wi-Fi panel.")
        }.getOrElse { err("Could not open Wi-Fi panel") }
    }

    fun toggleBluetoothPanel(): JsonObject {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            ok("Android requires manual tap to toggle Bluetooth — opened Bluetooth settings.")
        }.getOrElse { err("Could not open Bluetooth settings") }
    }

    fun toggleDnd(on: Boolean): JsonObject {
        if (!notificationManager.isNotificationPolicyAccessGranted) {
            return permissionDenied(
                PariPermissionId.DND.code,
                "Do Not Disturb access is needed to toggle DND.",
            )
        }
        val filter = if (on) {
            NotificationManager.INTERRUPTION_FILTER_PRIORITY
        } else {
            NotificationManager.INTERRUPTION_FILTER_ALL
        }
        notificationManager.setInterruptionFilter(filter)
        return ok(if (on) "Do Not Disturb enabled" else "Do Not Disturb disabled")
    }

    fun clipboardRead(): JsonObject {
        val clip = clipboardManager.primaryClip ?: return ok("Clipboard is empty")
        val text = clip.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        if (text.isBlank()) return ok("Clipboard is empty")
        val safe = if (SensitiveTextFilter.isSensitiveText(text) || SensitiveTextFilter.isShortNumericCode(text)) {
            "[Hidden sensitive OTP/code]"
        } else {
            SensitiveTextFilter.redactOtpSequences(text.take(500))
        }
        return buildJsonObject {
            put("status", "ok")
            put("text", safe)
        }
    }

    fun clipboardWrite(text: String): JsonObject {
        val clip = ClipData.newPlainText("Pari", text)
        clipboardManager.setPrimaryClip(clip)
        return ok("Copied to clipboard")
    }
}

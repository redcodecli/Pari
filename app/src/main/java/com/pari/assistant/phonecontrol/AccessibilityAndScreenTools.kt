package com.pari.assistant.phonecontrol

import android.content.Context
import android.content.res.Resources
import com.pari.assistant.core.permissions.PariPermissionId
import com.pari.assistant.service.PariAccessibilityService
import com.pari.assistant.service.ScreenCaptureService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bug #4 fix: scales model tap(x, y) coordinates from the last captured frame resolution
 * (or 0..1000 normalized range when normalized=true) onto actual physical screen pixels.
 * Bug #20 fix: refuses screenshot capture on OTP/password/banking screens.
 */
@Singleton
class AccessibilityAndScreenTools @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private fun requireA11y(): PariAccessibilityService? = PariAccessibilityService.instance

    fun scaleToScreenPixels(x: Float, y: Float, normalized: Boolean = false): Pair<Float, Float> {
        val dm = Resources.getSystem().displayMetrics
        val screenW = dm.widthPixels.toFloat().coerceAtLeast(1f)
        val screenH = dm.heightPixels.toFloat().coerceAtLeast(1f)
        if (normalized) {
            return (x.coerceIn(0f, 1000f) / 1000f * screenW) to (y.coerceIn(0f, 1000f) / 1000f * screenH)
        }
        val frameW = ScreenCaptureService.lastSentFrameWidth.toFloat()
        val frameH = ScreenCaptureService.lastSentFrameHeight.toFloat()
        if (frameW > 0f && frameH > 0f && (frameW != screenW || frameH != screenH) && x <= frameW && y <= frameH) {
            return (x * screenW / frameW) to (y * screenH / frameH)
        }
        return x.coerceIn(0f, screenW) to y.coerceIn(0f, screenH)
    }

    fun tap(x: Float, y: Float, normalized: Boolean = false): JsonObject {
        val svc = requireA11y() ?: return a11yDenied()
        val (sx, sy) = scaleToScreenPixels(x, y, normalized)
        return if (svc.performTap(sx, sy)) ok("Tapped at (${sx.toInt()}, ${sy.toInt()})")
        else err("Tap gesture failed")
    }

    fun typeText(text: String): JsonObject {
        val svc = requireA11y() ?: return a11yDenied()
        return if (svc.performTypeText(text)) ok("Typed text")
        else err("No editable field focused")
    }

    fun scroll(direction: String): JsonObject {
        val svc = requireA11y() ?: return a11yDenied()
        return if (svc.performScroll(direction)) ok("Scrolled $direction")
        else err("Scroll gesture failed")
    }

    fun pressBack(): JsonObject {
        val svc = requireA11y() ?: return a11yDenied()
        return if (svc.pressBack()) ok("Pressed Back") else err("Back action failed")
    }

    fun pressHome(): JsonObject {
        val svc = requireA11y() ?: return a11yDenied()
        return if (svc.pressHome()) ok("Went Home") else err("Home action failed")
    }

    fun pressRecents(): JsonObject {
        val svc = requireA11y() ?: return a11yDenied()
        return if (svc.pressRecents()) ok("Opened Recents") else err("Recents action failed")
    }

    fun readScreen(): JsonObject {
        val svc = requireA11y() ?: return a11yDenied()
        val text = svc.readScreenText()
        return buildJsonObject {
            put("status", "ok")
            put("screen_text", text.ifBlank { "(No readable text on screen)" })
        }
    }

    suspend fun takeScreenshot(): JsonObject {
        if (ScreenCaptureService.activeProjection == null) {
            return permissionDenied(
                PariPermissionId.SCREEN_CAPTURE.code,
                "Open Scan → Screen to grant screen capture consent for this session.",
            )
        }
        if (PariAccessibilityService.instance?.isCurrentScreenSensitive() == true) {
            return err("Blocked screenshot for privacy — OTP, password, or banking screen detected.")
        }
        val uri = ScreenCaptureService.saveScreenshotToPictures(context)
            ?: return err("Screenshot capture failed")
        return buildJsonObject {
            put("status", "ok")
            put("uri", uri)
            put("message", "Screenshot saved to Pictures/Pari")
        }
    }

    private fun a11yDenied(): JsonObject = permissionDenied(
        PariPermissionId.ACCESSIBILITY.code,
        "Accessibility service is required for on-screen phone control.",
    )
}

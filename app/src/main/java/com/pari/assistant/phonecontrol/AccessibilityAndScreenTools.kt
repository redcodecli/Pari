package com.pari.assistant.phonecontrol

import android.content.Context
import com.pari.assistant.core.permissions.PariPermissionId
import com.pari.assistant.service.PariAccessibilityService
import com.pari.assistant.service.ScreenCaptureService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AccessibilityAndScreenTools @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private fun requireA11y(): PariAccessibilityService? = PariAccessibilityService.instance

    fun tap(x: Float, y: Float): JsonObject {
        val svc = requireA11y() ?: return a11yDenied()
        return if (svc.performTap(x, y)) ok("Tapped at (${x.toInt()}, ${y.toInt()})")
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

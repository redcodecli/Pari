package com.pari.assistant.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.pari.assistant.core.security.SensitiveTextFilter
import kotlinx.coroutines.delay

/**
 * Accessibility bridge providing real non-root phone control:
 * tap, type, scroll, back, home, recents, read_screen,
 * WhatsApp Send auto-tap, and YouTube first-result auto-tap (EN + HI + view IDs).
 *
 * Includes:
 *  - Bug #15: describeNodeAt(x, y) & isFocusedNodeSensitiveOrRisky() so risky buttons/fields require confirm
 *  - Bug #20: isCurrentScreenSensitive() blocks screenshots on OTP/password/banking screens
 *  - Bug #24: Hindi + English labels + view IDs for YouTube auto-play
 */
class PariAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand reads only; zero passive logging or scraping.
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
    }

    fun performTap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 65L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun performScroll(direction: String): Boolean {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val cy = dm.heightPixels / 2f
        val dist = dm.heightPixels * 0.28f
        val (sx, sy, ex, ey) = when (direction.lowercase()) {
            "down" -> listOf(cx, cy + dist, cx, cy - dist)
            "up" -> listOf(cx, cy - dist, cx, cy + dist)
            "left" -> listOf(cx - dm.widthPixels * 0.3f, cy, cx + dm.widthPixels * 0.3f, cy)
            "right" -> listOf(cx + dm.widthPixels * 0.3f, cy, cx - dm.widthPixels * 0.3f, cy)
            else -> listOf(cx, cy + dist, cx, cy - dist)
        }
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 280L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    fun performTypeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFirstEditable(root)
            ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun pressBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun pressHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun pressRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    fun readScreenText(maxChars: Int = 2200): String {
        val sb = StringBuilder()
        val windowList = windows
        if (windowList.isNullOrEmpty()) {
            rootInActiveWindow?.let { collectText(it, sb, maxChars) }
        } else {
            for (win in windowList) {
                val root = win.root ?: continue
                collectText(root, sb, maxChars)
                if (sb.length >= maxChars) break
            }
        }
        val result = sb.toString().trim()
        return SensitiveTextFilter.redactOtpSequences(result)
    }

    /**
     * Bug #20 fix: detects whether the active screen contains password fields,
     * payment/UPI prompts, or OTP codes so screen capture refuses to send/save it.
     */
    fun isCurrentScreenSensitive(): Boolean {
        val root = rootInActiveWindow ?: return false
        if (hasPasswordOrSensitiveNode(root, 0)) return true
        val sb = StringBuilder()
        collectText(root, sb, 1400)
        return SensitiveTextFilter.isSensitiveText(sb.toString())
    }

    /**
     * Bug #15 fix: returns label of the deepest clickable node containing (x, y)
     * so ToolRouter can require Haan/Nahi confirmation on Send/Pay/Buy/Delete buttons.
     */
    fun describeNodeAt(x: Float, y: Float): String? {
        val root = rootInActiveWindow ?: return null
        val xi = x.toInt()
        val yi = y.toInt()
        val bounds = Rect()
        var bestLabel: String? = null
        var bestArea = Int.MAX_VALUE
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            node.getBoundsInScreen(bounds)
            if (bounds.contains(xi, yi)) {
                val area = bounds.width() * bounds.height()
                val label = sequenceOf(
                    node.text?.toString(),
                    node.contentDescription?.toString(),
                    node.viewIdResourceName?.substringAfterLast('/'),
                ).firstOrNull { !it.isNullOrBlank() }?.trim()
                if (!label.isNullOrEmpty() && area in 1 until bestArea && (node.isClickable || area < 180_000)) {
                    bestArea = area
                    bestLabel = label
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
            }
        }
        return bestLabel
    }

    fun isFocusedFieldSensitive(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (focused.isPassword) return true
        val hint = "${focused.hintText ?: ""} ${focused.contentDescription ?: ""} ${focused.viewIdResourceName ?: ""}"
        return SensitiveTextFilter.isSensitiveText(hint) || SensitiveTextFilter.isRiskyActionLabel(hint)
    }

    suspend fun tryTapWhatsAppSend(timeoutMs: Long = 3_500L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val root = rootInActiveWindow
            if (root != null) {
                val pkg = root.packageName?.toString().orEmpty()
                if (pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b") {
                    val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send")
                    val target = byId.firstOrNull { it.isClickable && it.isEnabled }
                        ?: findByContentDescOrText(root, listOf("Send", "भेजें"))
                    if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true
                    }
                }
            }
            delay(250L)
        }
        return false
    }

    /**
     * Bug #24 fix: supports YouTube view IDs AND both English + Hindi labels.
     */
    suspend fun tryTapFirstYouTubeResult(timeoutMs: Long = 4_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val root = rootInActiveWindow
            if (root != null && root.packageName?.toString() == "com.google.android.youtube") {
                val node = findFirstPlayableYouTubeVideo(root)
                if (node != null && clickNodeOrParent(node)) {
                    return true
                }
            }
            delay(300L)
        }
        return false
    }

    private fun findFirstPlayableYouTubeVideo(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        // 1) Try known YouTube result view IDs first
        for (viewId in YOUTUBE_RESULT_VIEW_IDS) {
            val matches = root.findAccessibilityNodeInfosByViewId(viewId)
            val candidate = matches.firstOrNull { it.isVisibleToUser }
            if (candidate != null) return candidate
        }
        // 2) Fallback to English + Hindi video metadata labels
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val desc = node.contentDescription?.toString().orEmpty()
            val lower = desc.lowercase()
            val isVideoCandidate = desc.length > 16 && YOUTUBE_TIME_AND_VIEW_TOKENS.any { lower.contains(it) }
            if (isVideoCandidate) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun hasPasswordOrSensitiveNode(node: AccessibilityNodeInfo, depth: Int): Boolean {
        if (depth > 18) return false
        if (node.isPassword) return true
        val id = node.viewIdResourceName?.lowercase().orEmpty()
        if (id.contains("otp") || id.contains("pin") || id.contains("cvv") || id.contains("password")) {
            return true
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (hasPasswordOrSensitiveNode(child, depth + 1)) return true
        }
        return false
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur.isClickable) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun findByContentDescOrText(
        root: AccessibilityNodeInfo,
        labels: List<String>,
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val desc = node.contentDescription?.toString().orEmpty()
            val txt = node.text?.toString().orEmpty()
            if (node.isClickable && labels.any { desc.equals(it, true) || txt.equals(it, true) }) {
                return node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun findFirstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (root.isEditable) return root
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val found = findFirstEditable(child)
            if (found != null) return found
        }
        return null
    }

    private fun collectText(node: AccessibilityNodeInfo, sb: StringBuilder, maxChars: Int) {
        if (sb.length >= maxChars) return
        if (node.isPassword) return
        val txt = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()
        if (!txt.isNullOrEmpty()) {
            sb.append(txt).append('\n')
        } else if (!desc.isNullOrEmpty() && desc.length <= 120) {
            sb.append(desc).append('\n')
        }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { collectText(it, sb, maxChars) }
            if (sb.length >= maxChars) return
        }
    }

    companion object {
        @Volatile
        var instance: PariAccessibilityService? = null
            private set

        private val YOUTUBE_RESULT_VIEW_IDS = listOf(
            "com.google.android.youtube:id/video_info_view",
            "com.google.android.youtube:id/title",
        )

        private val YOUTUBE_TIME_AND_VIEW_TOKENS = listOf(
            "minute", "second", "hour", "views", "ago", "play video",
            "मिनट", "सेकंड", "घंटे", "व्यू", "पहले", "वीडियो चलाएं",
        )

        fun isEnabledInSettings(context: Context): Boolean {
            if (instance != null) return true
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val expected = ComponentName(context, PariAccessibilityService::class.java)
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabledServices)
            while (splitter.hasNext()) {
                val component = ComponentName.unflattenFromString(splitter.next())
                if (component == expected) return true
            }
            return false
        }
    }
}

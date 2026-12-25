package com.pari.assistant.core.gemini

/**
 * Single source of truth state machine for HomeScreen, AvatarView, MicDock, and ChatSheet.
 */
enum class LiveSessionState {
    IDLE,
    CONNECTING,
    LISTENING,
    THINKING,
    SPEAKING,
    ERROR,
    OFFLINE,
}

sealed class KeyValidationState {
    data object NotSet : KeyValidationState()
    data object Testing : KeyValidationState()
    data object Valid : KeyValidationState()
    data class Invalid(val reason: String) : KeyValidationState()
}

data class PendingConfirmation(
    val callId: String,
    val toolName: String,
    val promptText: String,
    val argsJson: String,
)

data class MissingPermissionBanner(
    val permissionCode: String,
    val displayName: String,
)

/**
 * Exponential backoff policy: 0.5s -> 1s -> 2s -> 4s (max 3 retries).
 */
class ReconnectPolicy(
    private val maxAttempts: Int = 3,
    private val delaysMs: List<Long> = listOf(500L, 1_000L, 2_000L, 4_000L),
) {
    private var attempts = 0

    fun nextDelayMs(): Long? {
        if (attempts >= maxAttempts) return null
        val delay = delaysMs[attempts.coerceAtMost(delaysMs.lastIndex)]
        attempts++
        return delay
    }

    fun reset() {
        attempts = 0
    }
}

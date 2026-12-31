package com.pari.assistant.core.security

/**
 * Shared OTP / banking / password detector used by:
 *  - PariNotificationListenerService (notifications)
 *  - PariAccessibilityService (screen reads + blocking capture on sensitive screens)
 *  - SystemControlTools.clipboardRead()
 *
 * Bug #20 fix: matches numeric codes BOTH before AND after sensitive keywords
 * (e.g. "123456 is your OTP" AND "OTP: 123456", English + Hindi).
 */
object SensitiveTextFilter {

    private val SENSITIVE_KEYWORDS = listOf(
        "otp", "one time password", "one-time password", "verification code",
        "security code", "passcode", "cvv", "atm pin", "upi pin", "netbanking",
        "debited", "credited", "a/c", "bank alert", "transaction password", "mpin",
        "ओटीपी", "पासवर्ड", "पिन", "यूपीआई", "वेरिफिकेशन कोड",
    )

    // Code BEFORE keyword ("123456 is your OTP", "482910 आपका ओटीपी है")
    private val CODE_BEFORE_KEYWORD = Regex(
        """(?i)\b\d{4,8}\b[^\n]{0,36}\b(?:otp|one[- ]time password|verification code|security code|passcode|pin|cvv|mpin|code|ओटीपी|पासवर्ड|पिन|कोड)\b""",
    )

    // Keyword BEFORE code ("Your OTP is 123456", "OTP: 482910")
    private val KEYWORD_BEFORE_CODE = Regex(
        """(?i)\b(?:otp|one[- ]time password|verification code|security code|passcode|pin|cvv|mpin|ओटीपी|पासवर्ड|पिन)\b[^\n]{0,36}\b\d{4,8}\b""",
    )

    fun isSensitiveText(text: String): Boolean {
        if (text.isBlank()) return false
        val lower = text.lowercase()
        if (CODE_BEFORE_KEYWORD.containsMatchIn(text) || KEYWORD_BEFORE_CODE.containsMatchIn(text)) {
            return true
        }
        return SENSITIVE_KEYWORDS.any { lower.contains(it) }
    }

    fun redactOtpSequences(text: String): String {
        var out = CODE_BEFORE_KEYWORD.replace(text, "[REDACTED_SENSITIVE]")
        out = KEYWORD_BEFORE_CODE.replace(out, "[REDACTED_SENSITIVE]")
        return out
    }

    fun isShortNumericCode(text: String): Boolean {
        val trimmed = text.trim()
        return trimmed.length <= 24 && Regex("""\b\d{4,8}\b""").containsMatchIn(trimmed)
    }

    // Risky UI button/field words requiring explicit confirmation before tap/type (Bug #15)
    private val RISKY_ACTION_KEYWORDS = listOf(
        "send", "pay", "payment", "buy", "purchase", "order", "place order",
        "transfer", "proceed", "checkout", "confirm", "submit", "delete",
        "remove", "uninstall", "erase", "reset", "call", "dial", "approve",
        "authorize", "upi", "भेजें", "भुगतान", "पे", "खरीदें", "ऑर्डर",
        "ट्रांसफर", "हटाएं", "मिटाएं", "कॉल", "पुष्टि",
    )

    fun isRiskyActionLabel(label: String): Boolean {
        val lower = label.trim().lowercase()
        if (lower.isEmpty()) return false
        return RISKY_ACTION_KEYWORDS.any { kw ->
            lower == kw || Regex("""\b${Regex.escape(kw)}\b""").containsMatchIn(lower)
        }
    }
}

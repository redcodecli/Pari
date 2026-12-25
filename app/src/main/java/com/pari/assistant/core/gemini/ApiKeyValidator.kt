package com.pari.assistant.core.gemini

import com.pari.assistant.core.config.PariConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Validates a user's Gemini API key strictly against generativelanguage.googleapis.com.
 * Uses x-goog-api-key header so the key never appears in URLs or logs.
 */
@Singleton
class ApiKeyValidator @Inject constructor(
    private val okHttpClient: OkHttpClient,
) {
    suspend fun validate(rawKey: String): KeyValidationState = withContext(Dispatchers.IO) {
        val key = rawKey.trim()
        if (key.length < 16) {
            return@withContext KeyValidationState.Invalid("Key is too short")
        }
        val request = Request.Builder()
            .url("${PariConstants.MODELS_REST_BASE}?pageSize=1")
            .addHeader("x-goog-api-key", key)
            .get()
            .build()
        return@withContext runCatching {
            okHttpClient.newCall(request).execute().use { response ->
                when (response.code) {
                    in 200..299 -> KeyValidationState.Valid
                    400, 401, 403 -> KeyValidationState.Invalid("Invalid API key (${response.code})")
                    else -> KeyValidationState.Invalid("Server error (${response.code})")
                }
            }
        }.getOrElse {
            KeyValidationState.Invalid("Network unreachable")
        }
    }
}

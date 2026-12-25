package com.pari.assistant.core.config

/**
 * Single source of truth for Gemini Live API configuration.
 * Switch DEFAULT_LIVE_MODEL here to upgrade to gemini-3.8-live or gemini-4-live.
 */
object PariConstants {
    const val DEFAULT_LIVE_MODEL = "gemini-live-1"
    const val LIVE_MODEL_RESOURCE = "models/$DEFAULT_LIVE_MODEL"

    const val GEMINI_HOST = "generativelanguage.googleapis.com"
    const val LIVE_WS_ENDPOINT =
        "wss://$GEMINI_HOST/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val MODELS_REST_BASE = "https://$GEMINI_HOST/v1beta/models"

    // Audio contract (C3): raw 16-bit little-endian PCM mono
    const val INPUT_SAMPLE_RATE = 16_000
    const val OUTPUT_SAMPLE_RATE = 24_000
    const val AUDIO_CHUNK_MS = 60 // ~50-100 ms frames for low latency
    const val INPUT_CHUNK_BYTES = (INPUT_SAMPLE_RATE * 2 * AUDIO_CHUNK_MS) / 1000 // 1920 bytes

    // Session hygiene: silently renew before hitting context window limits
    const val MAX_SESSION_DURATION_MS = 15L * 60L * 1000L
    const val KEEPALIVE_INTERVAL_SECONDS = 20L
}

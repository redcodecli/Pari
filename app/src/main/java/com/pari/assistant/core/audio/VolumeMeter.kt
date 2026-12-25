package com.pari.assistant.core.audio

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Computes normalized RMS loudness (0f..1f) from raw 16-bit little-endian PCM buffers.
 * Zero per-call allocations for 60 fps UI / lip-sync loops.
 */
object VolumeMeter {
    fun computeRmsNormalized(pcm16Le: ByteArray, length: Int = pcm16Le.size): Float {
        val usable = length - (length % 2)
        if (usable <= 0) return 0f
        var sumSquares = 0.0
        val sampleCount = usable / 2
        var i = 0
        while (i < usable) {
            val lo = pcm16Le[i].toInt() and 0xFF
            val hi = pcm16Le[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort()
            val norm = sample / 32768.0
            sumSquares += norm * norm
            i += 2
        }
        val rms = sqrt(sumSquares / sampleCount)
        if (rms < 0.0005) return 0f
        // Map roughly -48 dBFS .. -6 dBFS onto 0..1 for responsive lip-sync and mic halo
        val db = 20.0 * log10(rms)
        return ((db + 48.0) / 42.0).toFloat().coerceIn(0f, 1f)
    }
}

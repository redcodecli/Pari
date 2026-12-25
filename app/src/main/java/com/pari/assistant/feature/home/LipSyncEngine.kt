package com.pari.assistant.feature.home

import com.pari.assistant.core.audio.VolumeMeter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

enum class Viseme {
    CLOSED,
    SMALL,
    MEDIUM,
    WIDE,    // A
    ROUNDED, // O
    SMILE,   // E
}

data class MouthFrame(
    val viseme: Viseme = Viseme.CLOSED,
    val openness: Float = 0f,
    val energy: Float = 0f,
)

/**
 * Low-latency lip-sync engine driven directly by Gemini's 24 kHz PCM output stream.
 * Applies fast attack / slow release envelope so the mouth tracks speech smoothly at 60 Hz
 * without flickering, and snaps closed within 1 frame on barge-in (interrupted).
 */
@Singleton
class LipSyncEngine @Inject constructor() {

    private val _mouthFrame = MutableStateFlow(MouthFrame())
    val mouthFrame: StateFlow<MouthFrame> = _mouthFrame.asStateFlow()

    @Volatile
    private var envelope = 0f

    @Volatile
    private var tick = 0

    @Volatile
    private var lastUpdateMs = 0L

    fun onPcmChunk(pcm24kLe: ByteArray) {
        val raw = VolumeMeter.computeRmsNormalized(pcm24kLe)
        val delta = raw - envelope
        // Fast attack (0.65) for plosives, softer release (0.28) for natural jaw closure
        val coeff = if (delta > 0f) 0.65f else 0.28f
        envelope = (envelope + delta * coeff).coerceIn(0f, 1f)
        tick++
        lastUpdateMs = System.currentTimeMillis()

        val viseme = when {
            envelope < 0.08f -> Viseme.CLOSED
            envelope < 0.24f -> if (tick % 3 == 0) Viseme.SMILE else Viseme.SMALL
            envelope < 0.48f -> if (tick % 4 == 0) Viseme.ROUNDED else Viseme.MEDIUM
            envelope < 0.72f -> if (tick % 5 == 0) Viseme.ROUNDED else Viseme.WIDE
            else -> Viseme.WIDE
        }
        _mouthFrame.value = MouthFrame(
            viseme = viseme,
            openness = envelope,
            energy = raw,
        )
    }

    /**
     * Called at ~60 Hz by AvatarAnimator to decay cleanly between chunks or on pause.
     */
    fun stepDecay(nowMs: Long) {
        val silenceMs = nowMs - lastUpdateMs
        if (silenceMs > 90L && envelope > 0.005f) {
            envelope *= 0.72f
            if (envelope < 0.05f) {
                snapClosed()
            } else {
                val v = if (abs(envelope) < 0.22f) Viseme.SMALL else Viseme.MEDIUM
                _mouthFrame.value = MouthFrame(v, envelope, envelope)
            }
        }
    }

    /**
     * Immediately snaps mouth shut on barge-in (serverContent.interrupted) or turn end.
     */
    fun snapClosed() {
        envelope = 0f
        _mouthFrame.value = MouthFrame(Viseme.CLOSED, 0f, 0f)
    }
}

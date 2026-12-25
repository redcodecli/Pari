package com.pari.assistant.core.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.pari.assistant.core.config.PariConstants
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plays raw 16-bit little-endian PCM at 24 kHz mono (Constraint C3).
 * Supports instant flush() for low-latency server-side barge-in.
 */
@Singleton
class AudioTrackSink @Inject constructor() {

    private val lock = Any()
    private var audioTrack: AudioTrack? = null

    @Volatile
    private var muted: Boolean = false

    fun setMuted(isMuted: Boolean) {
        muted = isMuted
        if (isMuted) {
            flush()
        }
    }

    fun start() {
        synchronized(lock) {
            if (audioTrack != null) return
            val sampleRate = PariConstants.OUTPUT_SAMPLE_RATE
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(sampleRate / 5 * 2) // ~200 ms headroom

            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            val track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()

            runCatching { track.play() }
            audioTrack = track
        }
    }

    fun write(pcm24kLe: ByteArray) {
        if (muted || pcm24kLe.isEmpty()) return
        synchronized(lock) {
            val track = audioTrack ?: run {
                start()
                audioTrack
            } ?: return
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                runCatching { track.play() }
            }
            var offset = 0
            while (offset < pcm24kLe.size) {
                val written = track.write(pcm24kLe, offset, pcm24kLe.size - offset, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                offset += written
            }
        }
    }

    /**
     * Instantly cancels queued audio on barge-in (serverContent.interrupted).
     */
    fun flush() {
        synchronized(lock) {
            val track = audioTrack ?: return
            runCatching {
                track.pause()
                track.flush()
                track.play()
            }
        }
    }

    fun release() {
        synchronized(lock) {
            val track = audioTrack ?: return
            runCatching {
                track.pause()
                track.flush()
                track.stop()
                track.release()
            }
            audioTrack = null
        }
    }
}

package com.pari.assistant.core.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.pari.assistant.core.config.PariConstants
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plays raw 16-bit little-endian PCM at 24 kHz mono (Constraint C3).
 *
 * Bug #11 fix: enqueue() is non-blocking; playback drains on a dedicated IO coroutine so
 *              the OkHttp WebSocket callback thread never stalls and barge-in is instant.
 * Bug #12 fix: acquires AudioFocusRequest (AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) so music
 *              ducks/pauses cleanly while Pari speaks, and abandons focus on stop/release.
 */
@Singleton
class AudioTrackSink @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val generation = AtomicInteger(0)

    private data class AudioChunk(val gen: Int, val bytes: ByteArray)

    private val queue = Channel<AudioChunk>(capacity = Channel.UNLIMITED)

    private var audioTrack: AudioTrack? = null
    private var focusRequest: AudioFocusRequest? = null

    @Volatile
    private var hasFocus = false

    @Volatile
    private var muted: Boolean = false

    private val speechAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasFocus = false
                flushInternal(abandonFocus = false)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
            }
        }
    }

    init {
        scope.launch {
            for (chunk in queue) {
                if (muted || chunk.gen != generation.get()) continue
                writeBlocking(chunk.gen, chunk.bytes)
            }
        }
    }

    fun setMuted(isMuted: Boolean) {
        muted = isMuted
        if (isMuted) {
            flush()
        }
    }

    fun start() {
        requestAudioFocus()
        synchronized(lock) {
            if (audioTrack != null) return
            val sampleRate = PariConstants.OUTPUT_SAMPLE_RATE
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(sampleRate / 5 * 2)

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            val track = AudioTrack.Builder()
                .setAudioAttributes(speechAttributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()

            runCatching { track.play() }
            audioTrack = track
        }
    }

    /**
     * Non-blocking enqueue called straight from the WebSocket callback thread.
     */
    fun write(pcm24kLe: ByteArray) {
        if (muted || pcm24kLe.isEmpty()) return
        if (!hasFocus) requestAudioFocus()
        queue.trySend(AudioChunk(generation.get(), pcm24kLe))
    }

    /**
     * Instantly cancels queued audio on barge-in (serverContent.interrupted).
     */
    fun flush() {
        flushInternal(abandonFocus = false)
    }

    fun abandonFocus() {
        val req = focusRequest ?: return
        runCatching { audioManager.abandonAudioFocusRequest(req) }
        hasFocus = false
    }

    fun release() {
        flushInternal(abandonFocus = true)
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

    private fun flushInternal(abandonFocus: Boolean) {
        generation.incrementAndGet()
        while (queue.tryReceive().isSuccess) {
            // Drain all stale queued audio frames immediately
        }
        synchronized(lock) {
            val track = audioTrack
            if (track != null) {
                runCatching {
                    track.pause()
                    track.flush()
                    track.play()
                }
            }
        }
        if (abandonFocus) {
            abandonFocus()
        }
    }

    private fun writeBlocking(expectedGen: Int, pcm24kLe: ByteArray) {
        synchronized(lock) {
            if (expectedGen != generation.get() || muted) return
            val track = audioTrack ?: run {
                start()
                audioTrack
            } ?: return
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                runCatching { track.play() }
            }
            var offset = 0
            while (offset < pcm24kLe.size && expectedGen == generation.get() && !muted) {
                val sliceSize = (pcm24kLe.size - offset).coerceAtMost(4096)
                val written = track.write(
                    pcm24kLe,
                    offset,
                    sliceSize,
                    AudioTrack.WRITE_BLOCKING,
                )
                if (written <= 0) break
                offset += written
            }
        }
    }

    private fun requestAudioFocus() {
        if (hasFocus) return
        val req = focusRequest ?: AudioFocusRequest.Builder(
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
        )
            .setAudioAttributes(speechAttributes)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
            .also { focusRequest = it }

        val res = runCatching { audioManager.requestAudioFocus(req) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        hasFocus = res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }
}

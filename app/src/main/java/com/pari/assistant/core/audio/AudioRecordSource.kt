package com.pari.assistant.core.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import com.pari.assistant.core.config.PariConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Captures raw 16-bit little-endian PCM at 16 kHz mono (Constraint C3).
 * Enables hardware AEC and NoiseSuppressor when available so barge-in works cleanly.
 */
@Singleton
class AudioRecordSource @Inject constructor() {

    @SuppressLint("MissingPermission")
    suspend fun streamPcm(
        onChunk: (pcm: ByteArray, length: Int, rmsLevel: Float) -> Unit,
        onError: (String) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val sampleRate = PariConstants.INPUT_SAMPLE_RATE
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            onError("Microphone buffer init failed")
            return@withContext
        }
        val bufferSize = maxOf(minBuf * 2, PariConstants.INPUT_CHUNK_BYTES * 2)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            )
        } catch (e: SecurityException) {
            onError("Microphone permission denied")
            return@withContext
        } catch (e: IllegalArgumentException) {
            onError("Microphone format unsupported")
            return@withContext
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            onError("Unable to start microphone")
            return@withContext
        }

        val sessionId = recorder.audioSessionId
        val aec = if (AcousticEchoCanceler.isAvailable()) {
            runCatching { AcousticEchoCanceler.create(sessionId)?.apply { enabled = true } }.getOrNull()
        } else null
        val ns = if (NoiseSuppressor.isAvailable()) {
            runCatching { NoiseSuppressor.create(sessionId)?.apply { enabled = true } }.getOrNull()
        } else null

        val chunkBuffer = ByteArray(PariConstants.INPUT_CHUNK_BYTES)
        try {
            recorder.startRecording()
            while (isActive) {
                val read = recorder.read(chunkBuffer, 0, chunkBuffer.size, AudioRecord.READ_BLOCKING)
                if (read > 0) {
                    val level = VolumeMeter.computeRmsNormalized(chunkBuffer, read)
                    onChunk(chunkBuffer, read, level)
                } else if (read == AudioRecord.ERROR_INVALID_OPERATION || read == AudioRecord.ERROR_BAD_VALUE) {
                    onError("Microphone stream interrupted")
                    break
                }
            }
        } catch (_: SecurityException) {
            onError("Microphone permission revoked")
        } finally {
            runCatching { recorder.stop() }
            runCatching { aec?.release() }
            runCatching { ns?.release() }
            runCatching { recorder.release() }
        }
    }
}

package com.pari.assistant.core.audio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bug #28 fix: real on-device "Hey Pari" wake-word listener backed by Android SpeechRecognizer.
 * Runs only while explicitly enabled in Settings and while the Gemini Live mic loop is idle.
 * Note: Android SpeechRecognizer may emit a short system chime on some OEMs and consumes battery.
 */
@Singleton
class WakeWordDetector @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var onWakeCallback: (() -> Unit)? = null

    @Volatile
    private var running = false

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val wakePhrases = listOf(
        "hey pari", "hi pari", "hello pari", "ok pari", "okay pari",
        "हे परी", "हाय परी", "ओके परी", "सुनो परी", "pari",
    )

    fun start(onWake: () -> Unit) {
        if (running) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) return
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) return@post
            onWakeCallback = onWake
            running = true
            _isListening.value = true
            ensureRecognizer()
            beginListenCycle()
        }
    }

    fun stop() {
        running = false
        _isListening.value = false
        onWakeCallback = null
        mainHandler.post {
            runCatching {
                recognizer?.stopListening()
                recognizer?.cancel()
                recognizer?.destroy()
            }
            recognizer = null
        }
    }

    private fun ensureRecognizer() {
        if (recognizer != null) return
        recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onError(error: Int) {
                    if (running) {
                        mainHandler.postDelayed({ beginListenCycle() }, 900L)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    checkMatches(partialResults)
                }

                override fun onResults(results: Bundle?) {
                    if (!checkMatches(results) && running) {
                        mainHandler.postDelayed({ beginListenCycle() }, 400L)
                    }
                }
            })
        }
    }

    private fun checkMatches(bundle: Bundle?): Boolean {
        val matches = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return false
        val detected = matches.any { heard ->
            val norm = heard.trim().lowercase()
            wakePhrases.any { phrase -> norm.contains(phrase) }
        }
        if (detected) {
            val cb = onWakeCallback
            stop()
            cb?.invoke()
            return true
        }
        return false
    }

    private fun beginListenCycle() {
        if (!running) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
        runCatching { recognizer?.startListening(intent) }
    }
}

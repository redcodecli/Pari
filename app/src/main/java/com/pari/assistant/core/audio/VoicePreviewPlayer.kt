package com.pari.assistant.core.audio

import android.util.Base64
import com.pari.assistant.core.config.PariConstants
import com.pari.assistant.core.gemini.ClientContentFrame
import com.pari.assistant.core.gemini.ClientContentPayload
import com.pari.assistant.core.gemini.ClientPart
import com.pari.assistant.core.gemini.ClientSetupFrame
import com.pari.assistant.core.gemini.ClientTurn
import com.pari.assistant.core.gemini.GenerationConfig
import com.pari.assistant.core.gemini.PariPersona
import com.pari.assistant.core.gemini.PrebuiltVoiceConfig
import com.pari.assistant.core.gemini.ServerFrame
import com.pari.assistant.core.gemini.SetupPayload
import com.pari.assistant.core.gemini.SpeechConfig
import com.pari.assistant.core.gemini.SystemInstructionPayload
import com.pari.assistant.core.gemini.TextPart
import com.pari.assistant.core.gemini.VoiceConfig
import com.pari.assistant.core.security.ApiKeyStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plays a short ~2 second live voice sample via Gemini Live API when the user taps a voice chip in Settings.
 *
 * Bug #26 fix: handles binary WebSocket frames (onMessage(WebSocket, ByteString)).
 * Bug #27 fix: guards stale socket callbacks, cancels timeout cleanly, and invokes onFinished exactly once
 *              so SettingsViewModel waits for preview completion before reconnecting the live session.
 */
@Singleton
class VoicePreviewPlayer @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val apiKeyStore: ApiKeyStore,
    private val audioTrackSink: AudioTrackSink,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var previewSocket: WebSocket? = null
    private var timeoutJob: Job? = null
    private var activeFinishedCallback: (() -> Unit)? = null

    fun playSample(voiceName: String, onFinished: () -> Unit = {}) {
        stop(invokeCallback = true)
        val doneFlag = AtomicBoolean(false)
        val finishOnce: () -> Unit = {
            if (doneFlag.compareAndSet(false, true)) {
                timeoutJob?.cancel()
                timeoutJob = null
                activeFinishedCallback = null
                previewSocket?.close(1000, "preview complete")
                previewSocket = null
                onFinished()
            }
        }
        activeFinishedCallback = finishOnce

        scope.launch {
            val apiKey = apiKeyStore.getKey()
            if (apiKey.isNullOrBlank()) {
                finishOnce()
                return@launch
            }
            audioTrackSink.start()
            val request = Request.Builder()
                .url(PariConstants.LIVE_WS_ENDPOINT)
                .addHeader("x-goog-api-key", apiKey)
                .build()

            val socket = okHttpClient.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (webSocket !== previewSocket) return
                    val setup = ClientSetupFrame(
                        setup = SetupPayload(
                            model = PariConstants.LIVE_MODEL_RESOURCE,
                            generationConfig = GenerationConfig(
                                responseModalities = listOf("AUDIO"),
                                speechConfig = SpeechConfig(
                                    voiceConfig = VoiceConfig(
                                        prebuiltVoiceConfig = PrebuiltVoiceConfig(voiceName),
                                    ),
                                ),
                            ),
                            systemInstruction = SystemInstructionPayload(
                                parts = listOf(TextPart(PariPersona.BASE_INSTRUCTION)),
                            ),
                        ),
                    )
                    webSocket.send(json.encodeToString(setup))
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (webSocket !== previewSocket) return
                    handleMessage(webSocket, text, finishOnce)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (webSocket !== previewSocket) return
                    handleMessage(webSocket, bytes.utf8(), finishOnce)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (webSocket !== previewSocket) return
                    finishOnce()
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (webSocket !== previewSocket) return
                    finishOnce()
                }
            })
            previewSocket = socket

            timeoutJob = scope.launch {
                delay(4_500L)
                if (previewSocket === socket) {
                    finishOnce()
                }
            }
        }
    }

    private fun handleMessage(webSocket: WebSocket, rawJson: String, finishOnce: () -> Unit) {
        val frame = runCatching { json.decodeFromString<ServerFrame>(rawJson) }.getOrNull() ?: return
        if (frame.setupComplete != null) {
            val prompt = ClientContentFrame(
                clientContent = ClientContentPayload(
                    turns = listOf(
                        ClientTurn(
                            role = "user",
                            parts = listOf(
                                ClientPart(text = "Say only: Namaste, main Pari hoon! Aaj kya help karoon?"),
                            ),
                        ),
                    ),
                    turnComplete = true,
                ),
            )
            webSocket.send(json.encodeToString(prompt))
        }
        frame.serverContent?.modelTurn?.parts?.forEach { part ->
            val blob = part.inlineData ?: return@forEach
            if (blob.mimeType.startsWith("audio/pcm")) {
                val pcm = runCatching { Base64.decode(blob.data, Base64.DEFAULT) }.getOrNull()
                if (pcm != null && pcm.isNotEmpty()) {
                    audioTrackSink.write(pcm)
                }
            }
        }
        if (frame.serverContent?.turnComplete == true) {
            finishOnce()
        }
    }

    fun stop(invokeCallback: Boolean = false) {
        timeoutJob?.cancel()
        timeoutJob = null
        val sock = previewSocket
        previewSocket = null
        sock?.close(1000, "stopped")
        val cb = activeFinishedCallback
        activeFinishedCallback = null
        if (invokeCallback) {
            cb?.invoke()
        }
    }
}

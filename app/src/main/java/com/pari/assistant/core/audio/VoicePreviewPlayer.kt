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
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plays a short ~2 second live voice sample via Gemini Live API when the user taps a voice chip in Settings.
 */
@Singleton
class VoicePreviewPlayer @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val apiKeyStore: ApiKeyStore,
    private val audioTrackSink: AudioTrackSink,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var previewSocket: WebSocket? = null

    fun playSample(voiceName: String, onFinished: () -> Unit = {}) {
        stop()
        scope.launch {
            val apiKey = apiKeyStore.getKey() ?: run {
                onFinished()
                return@launch
            }
            audioTrackSink.start()
            val request = Request.Builder()
                .url(PariConstants.LIVE_WS_ENDPOINT)
                .addHeader("x-goog-api-key", apiKey)
                .build()

            val socket = okHttpClient.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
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
                    val frame = runCatching { json.decodeFromString<ServerFrame>(text) }.getOrNull() ?: return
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
                        val b64 = part.inlineData?.data ?: return@forEach
                        if (part.inlineData.mimeType.startsWith("audio/pcm")) {
                            val pcm = Base64.decode(b64, Base64.DEFAULT)
                            audioTrackSink.write(pcm)
                        }
                    }
                    if (frame.serverContent?.turnComplete == true) {
                        webSocket.close(1000, "preview complete")
                        onFinished()
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    onFinished()
                }
            })
            previewSocket = socket
            delay(3_200L)
            if (previewSocket === socket) {
                stop()
                onFinished()
            }
        }
    }

    fun stop() {
        previewSocket?.close(1000, "stopped")
        previewSocket = null
    }
}

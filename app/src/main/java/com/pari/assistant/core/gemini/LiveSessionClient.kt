package com.pari.assistant.core.gemini

import android.util.Base64
import com.pari.assistant.core.audio.AudioRecordSource
import com.pari.assistant.core.audio.AudioTrackSink
import com.pari.assistant.core.config.PariConstants
import com.pari.assistant.core.network.NetworkMonitor
import com.pari.assistant.core.security.ApiKeyStore
import com.pari.assistant.core.settings.SettingsRepository
import com.pari.assistant.feature.chat.MessageSender
import com.pari.assistant.feature.chat.TranscriptStore
import com.pari.assistant.feature.home.LipSyncEngine
import com.pari.assistant.phonecontrol.PhoneToolDeclarations
import com.pari.assistant.phonecontrol.ToolRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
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
 * Full-duplex Gemini Live API WebSocket client (BidiGenerateContent).
 * Handles:
 *  - Setup handshake with selected voice, persona, memories, and phone control tools
 *  - 16 kHz PCM16LE mic streaming -> realtimeInput.audio
 *  - 24 kHz PCM16LE output -> AudioTrack + LipSyncEngine in the same callback
 *  - Barge-in (interrupted -> instant AudioTrack flush + mouth snap closed)
 *  - Automatic reconnect with exponential backoff (0.5s -> 1s -> 2s -> 4s, max 3 tries)
 *  - Silent session refresh at 15 min so the context window never overflows
 *  - Safe header-first API key delivery (x-goog-api-key) with query fallback on handshake rejection
 */
@Singleton
class LiveSessionClient @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val apiKeyStore: ApiKeyStore,
    private val settingsRepository: SettingsRepository,
    private val networkMonitor: NetworkMonitor,
    private val audioRecordSource: AudioRecordSource,
    private val audioTrackSink: AudioTrackSink,
    private val lipSyncEngine: LipSyncEngine,
    private val transcriptStore: TranscriptStore,
    private val toolRouter: ToolRouter,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(
        if (networkMonitor.checkCurrentlyOnline()) LiveSessionState.IDLE else LiveSessionState.OFFLINE,
    )
    val state: StateFlow<LiveSessionState> = _state.asStateFlow()

    private val _inputVolume = MutableStateFlow(0f)
    val inputVolume: StateFlow<Float> = _inputVolume.asStateFlow()

    private val _statusHint = MutableStateFlow<String?>(null)
    val statusHint: StateFlow<String?> = _statusHint.asStateFlow()

    private val _sessionSeconds = MutableStateFlow(0L)
    val sessionSeconds: StateFlow<Long> = _sessionSeconds.asStateFlow()

    private val reconnectPolicy = ReconnectPolicy()

    private var webSocket: WebSocket? = null
    private var micJob: Job? = null
    private var timerJob: Job? = null
    private var refreshJob: Job? = null
    private var reconnectJob: Job? = null

    @Volatile
    private var userRequestedStop = true

    @Volatile
    private var setupComplete = false

    @Volatile
    private var usedQueryFallback = false

    init {
        // React smoothly to connectivity drops / restoration
        scope.launch {
            networkMonitor.isOnline.collect { online ->
                if (!online) {
                    if (!userRequestedStop) {
                        closeSocketOnly()
                        lipSyncEngine.snapClosed()
                        audioTrackSink.flush()
                    }
                    _state.value = LiveSessionState.OFFLINE
                    _statusHint.value = "Offline — network check karo"
                } else if (_state.value == LiveSessionState.OFFLINE) {
                    if (!userRequestedStop) {
                        _statusHint.value = "Network aa gaya — reconnect kar rahi hoon…"
                        connectInternal(useQueryFallback = false)
                    } else {
                        _state.value = LiveSessionState.IDLE
                        _statusHint.value = null
                    }
                }
            }
        }
        // Keep speaker mute flag aligned with "Speak replies aloud" setting
        scope.launch {
            settingsRepository.settingsFlow.collect { s ->
                audioTrackSink.setMuted(!s.speakRepliesAloud)
            }
        }
    }

    fun startSession() {
        if (_state.value == LiveSessionState.CONNECTING ||
            _state.value == LiveSessionState.LISTENING ||
            _state.value == LiveSessionState.SPEAKING ||
            _state.value == LiveSessionState.THINKING
        ) {
            return
        }
        userRequestedStop = false
        reconnectPolicy.reset()
        usedQueryFallback = false
        _statusHint.value = null
        connectInternal(useQueryFallback = false)
    }

    fun stopSession() {
        userRequestedStop = true
        setupComplete = false
        reconnectJob?.cancel()
        micJob?.cancel()
        timerJob?.cancel()
        refreshJob?.cancel()
        _inputVolume.value = 0f
        _sessionSeconds.value = 0L
        _statusHint.value = null
        lipSyncEngine.snapClosed()
        audioTrackSink.flush()
        closeSocketOnly()
        _state.value = if (networkMonitor.checkCurrentlyOnline()) {
            LiveSessionState.IDLE
        } else {
            LiveSessionState.OFFLINE
        }
    }

    fun toggleSession() {
        if (userRequestedStop || _state.value == LiveSessionState.IDLE ||
            _state.value == LiveSessionState.ERROR || _state.value == LiveSessionState.OFFLINE
        ) {
            startSession()
        } else {
            stopSession()
        }
    }

    /**
     * Reconnect seamlessly when the user picks a new voice while a session is active.
     */
    fun reconnectForVoiceChange() {
        if (userRequestedStop) return
        closeSocketOnly()
        connectInternal(useQueryFallback = usedQueryFallback)
    }

    fun sendTextMessage(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        transcriptStore.addComplete(MessageSender.USER, clean)
        if (!setupComplete || webSocket == null) {
            startSession()
            scope.launch {
                repeat(40) {
                    if (setupComplete && webSocket != null) {
                        sendClientTextFrame(clean)
                        return@launch
                    }
                    delay(150L)
                }
            }
            return
        }
        sendClientTextFrame(clean)
    }

    fun sendImageFrame(jpegBytes: ByteArray, promptText: String? = null, isLiveVideoFrame: Boolean = false) {
        val socket = webSocket ?: run {
            startSession()
            return
        }
        if (!setupComplete) return
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val blob = InlineBlob(mimeType = "image/jpeg", data = b64)
        if (isLiveVideoFrame) {
            val frame = RealtimeInputFrame(realtimeInput = RealtimeInputPayload(video = blob))
            socket.send(json.encodeToString(frame))
        } else {
            val parts = buildList {
                add(ClientPart(inlineData = blob))
                add(ClientPart(text = promptText ?: "Dekho is image mein kya hai aur zaroorat ho toh madad karo."))
            }
            val frame = ClientContentFrame(
                clientContent = ClientContentPayload(
                    turns = listOf(ClientTurn(role = "user", parts = parts)),
                    turnComplete = true,
                ),
            )
            _state.value = LiveSessionState.THINKING
            socket.send(json.encodeToString(frame))
        }
    }

    fun confirmPendingTool() {
        scope.launch {
            val result = toolRouter.confirmPending() ?: return@launch
            val msg = result["message"]?.toString()?.trim('"') ?: "Done"
            transcriptStore.addComplete(MessageSender.SYSTEM, msg)
        }
    }

    fun rejectPendingTool() {
        toolRouter.dismissConfirmation()
        transcriptStore.addComplete(MessageSender.SYSTEM, "Action cancelled.")
    }

    private fun connectInternal(useQueryFallback: Boolean) {
        scope.launch {
            if (!networkMonitor.checkCurrentlyOnline()) {
                _state.value = LiveSessionState.OFFLINE
                _statusHint.value = "Offline — network check karo"
                return@launch
            }
            val apiKey = apiKeyStore.getKey()
            if (apiKey.isNullOrBlank()) {
                userRequestedStop = true
                _state.value = LiveSessionState.ERROR
                _statusHint.value = "Settings mein Gemini API key daalo"
                return@launch
            }

            _state.value = LiveSessionState.CONNECTING
            setupComplete = false
            audioTrackSink.start()

            val url = if (useQueryFallback) {
                "${PariConstants.LIVE_WS_ENDPOINT}?key=$apiKey"
            } else {
                PariConstants.LIVE_WS_ENDPOINT
            }
            val reqBuilder = Request.Builder().url(url)
            if (!useQueryFallback) {
                reqBuilder.addHeader("x-goog-api-key", apiKey)
            }

            val settings = settingsRepository.settingsFlow.first()
            val facts = toolRouter.recentFactsForPersona()
            val personaText = PariPersona.build(settings.language.code, facts)

            val socket = okHttpClient.newWebSocket(
                reqBuilder.build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        val setup = ClientSetupFrame(
                            setup = SetupPayload(
                                model = PariConstants.LIVE_MODEL_RESOURCE,
                                generationConfig = GenerationConfig(
                                    responseModalities = listOf("AUDIO"),
                                    speechConfig = SpeechConfig(
                                        voiceConfig = VoiceConfig(
                                            prebuiltVoiceConfig = PrebuiltVoiceConfig(settings.voiceName),
                                        ),
                                    ),
                                ),
                                systemInstruction = SystemInstructionPayload(
                                    parts = listOf(TextPart(personaText)),
                                ),
                                inputAudioTranscription = EmptyConfig(),
                                outputAudioTranscription = EmptyConfig(),
                                tools = listOf(ToolBundle(functionDeclarations = PhoneToolDeclarations.ALL)),
                            ),
                        )
                        webSocket.send(json.encodeToString(setup))
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        handleServerMessage(webSocket, text)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        if (userRequestedStop) return
                        // One automatic fallback to query param if handshake header was rejected
                        if (!useQueryFallback && (response?.code == 401 || response?.code == 403)) {
                            usedQueryFallback = true
                            connectInternal(useQueryFallback = true)
                            return
                        }
                        scheduleReconnect()
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        if (!userRequestedStop && code != 1000) {
                            scheduleReconnect()
                        }
                    }
                },
            )
            webSocket = socket
        }
    }

    private fun handleServerMessage(socket: WebSocket, rawJson: String) {
        val frame = runCatching { json.decodeFromString<ServerFrame>(rawJson) }.getOrNull() ?: return

        if (frame.setupComplete != null) {
            setupComplete = true
            reconnectPolicy.reset()
            _statusHint.value = null
            _state.value = LiveSessionState.LISTENING
            startMicLoop(socket)
            startSessionTimer()
            scheduleSessionRefresh()
        }

        frame.goAway?.let {
            if (!userRequestedStop) {
                _statusHint.value = "Session refresh ho raha hai…"
                closeSocketOnly()
                connectInternal(useQueryFallback = usedQueryFallback)
            }
            return
        }

        frame.serverContent?.let { content ->
            if (content.interrupted == true) {
                // Barge-in: flush speaker queue and shut mouth immediately
                audioTrackSink.flush()
                lipSyncEngine.snapClosed()
                transcriptStore.finishTurn()
                _state.value = LiveSessionState.LISTENING
            }

            content.inputTranscription?.text?.let { userChunk ->
                transcriptStore.appendStreaming(MessageSender.USER, userChunk)
                if (_state.value == LiveSessionState.LISTENING) {
                    _state.value = LiveSessionState.THINKING
                }
            }

            content.outputTranscription?.text?.let { pariChunk ->
                transcriptStore.appendStreaming(MessageSender.PARI, pariChunk)
            }

            content.modelTurn?.parts?.forEach { part ->
                val blob = part.inlineData ?: return@forEach
                if (blob.mimeType.startsWith("audio/pcm")) {
                    val pcm = runCatching { Base64.decode(blob.data, Base64.DEFAULT) }.getOrNull()
                    if (pcm != null && pcm.isNotEmpty()) {
                        if (_state.value != LiveSessionState.SPEAKING) {
                            _state.value = LiveSessionState.SPEAKING
                        }
                        // Same callback drives speaker playback + lip-sync engine (<=100 ms lag)
                        lipSyncEngine.onPcmChunk(pcm)
                        audioTrackSink.write(pcm)
                    }
                }
            }

            if (content.turnComplete == true) {
                transcriptStore.finishTurn()
                lipSyncEngine.snapClosed()
                if (!userRequestedStop) {
                    _state.value = LiveSessionState.LISTENING
                }
            }
        }

        frame.toolCall?.functionCalls?.takeIf { it.isNotEmpty() }?.let { calls ->
            scope.launch {
                _state.value = LiveSessionState.THINKING
                val responses = calls.map { call ->
                    val res = toolRouter.handleCall(call)
                    FunctionResponseItem(
                        id = call.id,
                        name = call.name,
                        response = res,
                    )
                }
                val reply = ToolResponseFrame(
                    toolResponse = ToolResponsePayload(functionResponses = responses),
                )
                socket.send(json.encodeToString(reply))
            }
        }
    }

    private fun startMicLoop(socket: WebSocket) {
        micJob?.cancel()
        micJob = scope.launch {
            audioRecordSource.streamPcm(
                onChunk = { pcm, len, level ->
                    _inputVolume.value = level
                    if (!setupComplete || userRequestedStop) return@streamPcm
                    val slice = if (len == pcm.size) pcm else pcm.copyOf(len)
                    val b64 = Base64.encodeToString(slice, Base64.NO_WRAP)
                    val frame = RealtimeInputFrame(
                        realtimeInput = RealtimeInputPayload(
                            audio = InlineBlob(
                                mimeType = "audio/pcm;rate=${PariConstants.INPUT_SAMPLE_RATE}",
                                data = b64,
                            ),
                        ),
                    )
                    socket.send(json.encodeToString(frame))
                },
                onError = { msg ->
                    _statusHint.value = msg
                    _state.value = LiveSessionState.ERROR
                },
            )
        }
    }

    private fun startSessionTimer() {
        timerJob?.cancel()
        _sessionSeconds.value = 0L
        timerJob = scope.launch {
            while (isActive && !userRequestedStop) {
                delay(1_000L)
                _sessionSeconds.value += 1L
            }
        }
    }

    private fun scheduleSessionRefresh() {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            delay(PariConstants.MAX_SESSION_DURATION_MS)
            if (!userRequestedStop) {
                closeSocketOnly()
                connectInternal(useQueryFallback = usedQueryFallback)
            }
        }
    }

    private fun scheduleReconnect() {
        if (userRequestedStop) return
        val delayMs = reconnectPolicy.nextDelayMs()
        if (delayMs == null) {
            _state.value = if (networkMonitor.checkCurrentlyOnline()) {
                LiveSessionState.ERROR
            } else {
                LiveSessionState.OFFLINE
            }
            _statusHint.value = "Connect nahi ho paayi — Retry dabao"
            return
        }
        _statusHint.value = "Network issue — reconnect kar rahi hoon…"
        _state.value = LiveSessionState.CONNECTING
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delayMs)
            if (!userRequestedStop) {
                connectInternal(useQueryFallback = usedQueryFallback)
            }
        }
    }

    private fun sendClientTextFrame(text: String) {
        val socket = webSocket ?: return
        val frame = ClientContentFrame(
            clientContent = ClientContentPayload(
                turns = listOf(
                    ClientTurn(role = "user", parts = listOf(ClientPart(text = text))),
                ),
                turnComplete = true,
            ),
        )
        _state.value = LiveSessionState.THINKING
        socket.send(json.encodeToString(frame))
    }

    private fun closeSocketOnly() {
        setupComplete = false
        micJob?.cancel()
        webSocket?.close(1000, "closed")
        webSocket = null
    }
}

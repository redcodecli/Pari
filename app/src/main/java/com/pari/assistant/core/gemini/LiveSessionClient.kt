package com.pari.assistant.core.gemini

import android.content.Context
import android.util.Base64
import com.pari.assistant.core.audio.AudioRecordSource
import com.pari.assistant.core.audio.AudioTrackSink
import com.pari.assistant.core.audio.WakeWordDetector
import com.pari.assistant.core.config.PariConstants
import com.pari.assistant.core.network.NetworkMonitor
import com.pari.assistant.core.security.ApiKeyStore
import com.pari.assistant.core.settings.SettingsRepository
import com.pari.assistant.feature.chat.MessageSender
import com.pari.assistant.feature.chat.TranscriptStore
import com.pari.assistant.feature.home.LipSyncEngine
import com.pari.assistant.phonecontrol.PhoneToolDeclarations
import com.pari.assistant.phonecontrol.ToolDispatchResult
import com.pari.assistant.phonecontrol.ToolRouter
import com.pari.assistant.service.PariForegroundService
import com.pari.assistant.service.ScreenCaptureService
import dagger.hilt.android.qualifiers.ApplicationContext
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
import okio.ByteString
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject
import javax.inject.Singleton

enum class SendFrameStatus {
    SENT,
    QUEUED,
    FAILED,
}

/**
 * Full-duplex Gemini Live API WebSocket client (BidiGenerateContent).
 *
 * Fixes integrated:
 *  - #1: Parses binary WebSocket frames (onMessage(WebSocket, ByteString))
 *  - #2: Sends contextWindowCompression + sessionResumption handle & saves newHandle
 *  - #6: Stops foreground mic + screen capture services cleanly on terminal ERROR
 *  - #8: Stops ScreenCaptureService when session stops
 *  - #11: Non-blocking AudioTrackSink queue (never blocks OkHttp callback thread)
 *  - #13: Guards every WebSocket callback with (webSocket !== this.webSocket) and cancels micJob on reconnect
 *  - #14: Queues images/text sent before setupComplete and returns SendFrameStatus honestly
 *  - #17: Sends toolResponse to Gemini after user taps Haan/Nahi on queued confirmations
 *  - #18: Handles toolCallCancellation by cancelling running tool jobs & pending confirmations
 *  - #21: Sends API key ONLY in x-goog-api-key header (removed URL query fallback)
 *  - #25: Push-to-talk release pauses mic and sends audioStreamEnd=true without closing socket
 *  - #29: Text-only sessions do NOT start microphone recording
 */
@Singleton
class LiveSessionClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val apiKeyStore: ApiKeyStore,
    private val settingsRepository: SettingsRepository,
    private val networkMonitor: NetworkMonitor,
    private val audioRecordSource: AudioRecordSource,
    private val audioTrackSink: AudioTrackSink,
    private val wakeWordDetector: WakeWordDetector,
    private val lipSyncEngine: LipSyncEngine,
    private val transcriptStore: TranscriptStore,
    private val toolRouter: ToolRouter,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private data class QueuedImage(
        val jpegBytes: ByteArray,
        val promptText: String?,
        val isLiveVideoFrame: Boolean,
    )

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
    private val pendingImages = ConcurrentLinkedQueue<QueuedImage>()
    private val pendingTexts = ConcurrentLinkedQueue<String>()
    private val activeToolJobs = ConcurrentHashMap<String, Job>()

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var resumptionHandle: String? = null

    @Volatile
    private var userRequestedStop = true

    @Volatile
    private var setupComplete = false

    @Volatile
    private var micDesired = false

    private var micJob: Job? = null
    private var timerJob: Job? = null
    private var refreshJob: Job? = null
    private var reconnectJob: Job? = null

    init {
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
                        connectInternal(withMic = micDesired, reuseHandle = true)
                    } else {
                        _state.value = LiveSessionState.IDLE
                        _statusHint.value = null
                    }
                }
            }
        }
        scope.launch {
            settingsRepository.settingsFlow.collect { s ->
                audioTrackSink.setMuted(!s.speakRepliesAloud)
                if (!s.wakeWordEnabled) {
                    wakeWordDetector.stop()
                } else if (userRequestedStop && _state.value == LiveSessionState.IDLE) {
                    startWakeWordIfIdle()
                }
            }
        }
    }

    fun startSession(withMic: Boolean = true) {
        wakeWordDetector.stop()
        micDesired = withMic
        if (setupComplete && webSocket != null) {
            if (withMic && micJob?.isActive != true) {
                webSocket?.let { startMicLoop(it) }
                _state.value = LiveSessionState.LISTENING
            }
            return
        }
        if (_state.value == LiveSessionState.CONNECTING) {
            return
        }
        userRequestedStop = false
        reconnectPolicy.reset()
        _statusHint.value = null
        connectInternal(withMic = withMic, reuseHandle = true)
    }

    /**
     * Bug #25 fix: On push-to-talk release, stop ONLY mic recording and send
     * realtimeInput.audioStreamEnd=true so the socket stays open for Pari's reply!
     */
    fun endPushToTalkStream() {
        micDesired = false
        micJob?.cancel()
        micJob = null
        _inputVolume.value = 0f
        val socket = webSocket
        if (socket != null && setupComplete) {
            val endFrame = RealtimeInputFrame(
                realtimeInput = RealtimeInputPayload(audioStreamEnd = true),
            )
            socket.send(json.encodeToString(endFrame))
            if (_state.value == LiveSessionState.LISTENING) {
                _state.value = LiveSessionState.THINKING
            }
        }
    }

    fun stopSession(keepResumptionHandle: Boolean = false) {
        userRequestedStop = true
        micDesired = false
        setupComplete = false
        if (!keepResumptionHandle) {
            resumptionHandle = null
        }
        reconnectJob?.cancel()
        micJob?.cancel()
        timerJob?.cancel()
        refreshJob?.cancel()
        activeToolJobs.values.forEach { it.cancel() }
        activeToolJobs.clear()
        toolRouter.clearAllPending()
        pendingImages.clear()
        pendingTexts.clear()
        _inputVolume.value = 0f
        _sessionSeconds.value = 0L
        _statusHint.value = null
        lipSyncEngine.snapClosed()
        audioTrackSink.flush()
        audioTrackSink.abandonFocus()
        closeSocketOnly()
        PariForegroundService.stop(context)
        ScreenCaptureService.stop(context)
        _state.value = if (networkMonitor.checkCurrentlyOnline()) {
            LiveSessionState.IDLE
        } else {
            LiveSessionState.OFFLINE
        }
        startWakeWordIfIdle()
    }

    fun reconnectForVoiceChange() {
        if (userRequestedStop) return
        // Voice config requires a fresh setup without reusing old resumption handle
        resumptionHandle = null
        closeSocketOnly()
        connectInternal(withMic = micDesired, reuseHandle = false)
    }

    /**
     * Bug #29 fix: typed messages start a text-only WebSocket session without opening the microphone.
     */
    fun sendTextMessage(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        transcriptStore.addComplete(MessageSender.USER, clean)
        val socket = webSocket
        if (setupComplete && socket != null) {
            sendClientTextFrame(socket, clean)
            return
        }
        pendingTexts.add(clean)
        if (_state.value != LiveSessionState.CONNECTING) {
            startSession(withMic = false)
        }
    }

    /**
     * Bug #14 fix: returns SENT / QUEUED / FAILED honestly instead of silently dropping frames.
     */
    fun sendImageFrame(
        jpegBytes: ByteArray,
        promptText: String? = null,
        isLiveVideoFrame: Boolean = false,
    ): SendFrameStatus {
        val socket = webSocket
        if (socket == null || !setupComplete) {
            if (!isLiveVideoFrame) {
                pendingImages.add(QueuedImage(jpegBytes, promptText, false))
                if (_state.value != LiveSessionState.CONNECTING) {
                    startSession(withMic = false)
                }
                return SendFrameStatus.QUEUED
            }
            return SendFrameStatus.FAILED
        }
        return if (transmitImage(socket, jpegBytes, promptText, isLiveVideoFrame)) {
            SendFrameStatus.SENT
        } else {
            SendFrameStatus.FAILED
        }
    }

    fun confirmPendingTool(callId: String? = null) {
        scope.launch {
            val executed = toolRouter.confirm(callId) ?: return@launch
            val msg = executed.response["message"]?.toString()?.trim('"') ?: "Done"
            transcriptStore.addComplete(MessageSender.SYSTEM, msg)
            sendToolResponse(executed.callId, executed.toolName, executed.response)
        }
    }

    fun rejectPendingTool(callId: String? = null) {
        val executed = toolRouter.reject(callId) ?: return
        transcriptStore.addComplete(MessageSender.SYSTEM, "Action cancelled.")
        sendToolResponse(executed.callId, executed.toolName, executed.response)
    }

    private fun connectInternal(withMic: Boolean, reuseHandle: Boolean) {
        scope.launch {
            if (!networkMonitor.checkCurrentlyOnline()) {
                failTerminally(LiveSessionState.OFFLINE, "Offline — network check karo")
                return@launch
            }
            val apiKey = apiKeyStore.getKey()
            if (apiKey.isNullOrBlank()) {
                failTerminally(LiveSessionState.ERROR, "Settings mein Gemini API key daalo")
                return@launch
            }

            closeSocketOnly()
            _state.value = LiveSessionState.CONNECTING
            setupComplete = false
            audioTrackSink.start()

            // Bug #21 fix: API key is sent STRICTLY in x-goog-api-key header, NEVER in URL query params!
            val req = Request.Builder()
                .url(PariConstants.LIVE_WS_ENDPOINT)
                .addHeader("x-goog-api-key", apiKey)
                .build()

            val settings = settingsRepository.settingsFlow.first()
            val facts = toolRouter.recentFactsForPersona()
            val personaText = PariPersona.build(settings.language.code, facts)
            val handleToUse = if (reuseHandle) resumptionHandle else null

            val socket = okHttpClient.newWebSocket(
                req,
                object : WebSocketListener() {
                    override fun onOpen(ws: WebSocket, response: Response) {
                        if (ws !== webSocket) return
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
                                contextWindowCompression = ContextWindowCompressionConfig(
                                    slidingWindow = SlidingWindowConfig(),
                                ),
                                sessionResumption = SessionResumptionConfig(handle = handleToUse),
                                tools = listOf(ToolBundle(functionDeclarations = PhoneToolDeclarations.ALL)),
                            ),
                        )
                        ws.send(json.encodeToString(setup))
                    }

                    override fun onMessage(ws: WebSocket, text: String) {
                        if (ws !== webSocket) return
                        handleServerMessage(ws, text)
                    }

                    // Bug #1 fix: Gemini Live delivers server messages as binary WebSocket frames!
                    override fun onMessage(ws: WebSocket, bytes: ByteString) {
                        if (ws !== webSocket) return
                        handleServerMessage(ws, bytes.utf8())
                    }

                    override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                        if (ws !== webSocket) return
                        if (userRequestedStop) return
                        if (response?.code == 401 || response?.code == 403) {
                            failTerminally(LiveSessionState.ERROR, "Invalid API key — Settings check karo")
                            return
                        }
                        scheduleReconnect()
                    }

                    override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                        if (ws !== webSocket) return
                        if (!userRequestedStop && code != 1000) {
                            scheduleReconnect()
                        }
                    }
                },
            )
            webSocket = socket
            micDesired = withMic
        }
    }

    private fun handleServerMessage(socket: WebSocket, rawJson: String) {
        val frame = runCatching { json.decodeFromString<ServerFrame>(rawJson) }.getOrNull() ?: return

        // Bug #2: track session resumption handle for seamless long sessions
        frame.sessionResumptionUpdate?.let { upd ->
            if (upd.resumable == true && !upd.newHandle.isNullOrBlank()) {
                resumptionHandle = upd.newHandle
            }
        }

        if (frame.setupComplete != null) {
            setupComplete = true
            reconnectPolicy.reset()
            _statusHint.value = null
            _state.value = if (micDesired) LiveSessionState.LISTENING else LiveSessionState.THINKING
            if (micDesired) {
                startMicLoop(socket)
            }
            flushPendingQueues(socket)
            startSessionTimer()
            scheduleSessionRefresh()
        }

        // Bug #18: cancel in-flight or pending confirmation tool calls requested by server
        frame.toolCallCancellation?.ids?.takeIf { it.isNotEmpty() }?.let { ids ->
            val idSet = ids.toSet()
            ids.forEach { id -> activeToolJobs.remove(id)?.cancel() }
            toolRouter.cancelPendingByIds(idSet)
        }

        frame.goAway?.let {
            if (!userRequestedStop) {
                _statusHint.value = "Session resume ho raha hai…"
                closeSocketOnly()
                connectInternal(withMic = micDesired, reuseHandle = true)
            }
            return
        }

        frame.serverContent?.let { content ->
            if (content.interrupted == true) {
                audioTrackSink.flush()
                lipSyncEngine.snapClosed()
                transcriptStore.finishTurn()
                _state.value = if (micDesired) LiveSessionState.LISTENING else LiveSessionState.IDLE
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
                        lipSyncEngine.onPcmChunk(pcm)
                        // Non-blocking enqueue (Bug #11)
                        audioTrackSink.write(pcm)
                    }
                }
            }

            if (content.turnComplete == true) {
                transcriptStore.finishTurn()
                lipSyncEngine.snapClosed()
                if (!userRequestedStop) {
                    _state.value = if (micDesired) LiveSessionState.LISTENING else LiveSessionState.IDLE
                }
            }
        }

        frame.toolCall?.functionCalls?.takeIf { it.isNotEmpty() }?.let { calls ->
            _state.value = LiveSessionState.THINKING
            calls.forEach { call ->
                val job = scope.launch {
                    val dispatch = toolRouter.handleCall(call)
                    activeToolJobs.remove(call.id)
                    if (dispatch is ToolDispatchResult.Immediate) {
                        sendToolResponse(dispatch.callId, dispatch.name, dispatch.response)
                    }
                    // ToolDispatchResult.AwaitingConfirmation waits until confirmPendingTool / rejectPendingTool
                }
                activeToolJobs[call.id] = job
            }
        }
    }

    private fun flushPendingQueues(socket: WebSocket) {
        while (true) {
            val txt = pendingTexts.poll() ?: break
            sendClientTextFrame(socket, txt)
        }
        while (true) {
            val img = pendingImages.poll() ?: break
            transmitImage(socket, img.jpegBytes, img.promptText, img.isLiveVideoFrame)
        }
    }

    private fun transmitImage(
        socket: WebSocket,
        jpegBytes: ByteArray,
        promptText: String?,
        isLiveVideoFrame: Boolean,
    ): Boolean {
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val blob = InlineBlob(mimeType = "image/jpeg", data = b64)
        return if (isLiveVideoFrame) {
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

    private fun sendToolResponse(
        callId: String,
        toolName: String,
        response: kotlinx.serialization.json.JsonObject,
    ) {
        val socket = webSocket ?: return
        if (!setupComplete) return
        val reply = ToolResponseFrame(
            toolResponse = ToolResponsePayload(
                functionResponses = listOf(
                    FunctionResponseItem(id = callId, name = toolName, response = response),
                ),
            ),
        )
        socket.send(json.encodeToString(reply))
    }

    private fun startMicLoop(socket: WebSocket) {
        micJob?.cancel()
        micJob = scope.launch {
            audioRecordSource.streamPcm(
                onChunk = { pcm, len, level ->
                    if (socket !== webSocket) return@streamPcm
                    _inputVolume.value = level
                    if (!setupComplete || userRequestedStop || !micDesired) return@streamPcm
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
                    failTerminally(LiveSessionState.ERROR, msg)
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
                connectInternal(withMic = micDesired, reuseHandle = true)
            }
        }
    }

    private fun scheduleReconnect() {
        if (userRequestedStop) return
        closeSocketOnly()
        val delayMs = reconnectPolicy.nextDelayMs()
        if (delayMs == null) {
            val targetState = if (networkMonitor.checkCurrentlyOnline()) {
                LiveSessionState.ERROR
            } else {
                LiveSessionState.OFFLINE
            }
            failTerminally(targetState, "Connect nahi ho paayi — Retry dabao")
            return
        }
        _statusHint.value = "Network issue — reconnect kar rahi hoon…"
        _state.value = LiveSessionState.CONNECTING
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delayMs)
            if (!userRequestedStop) {
                connectInternal(withMic = micDesired, reuseHandle = true)
            }
        }
    }

    /**
     * Bug #6 & #8 fix: cleanly closes socket, stops foreground mic & screen capture services
     * on terminal errors so the user never sees a stuck "listening" notification.
     */
    private fun failTerminally(finalState: LiveSessionState, message: String) {
        userRequestedStop = true
        micDesired = false
        setupComplete = false
        reconnectJob?.cancel()
        micJob?.cancel()
        timerJob?.cancel()
        refreshJob?.cancel()
        _inputVolume.value = 0f
        _sessionSeconds.value = 0L
        lipSyncEngine.snapClosed()
        audioTrackSink.flush()
        audioTrackSink.abandonFocus()
        closeSocketOnly()
        PariForegroundService.stop(context)
        ScreenCaptureService.stop(context)
        _statusHint.value = message
        _state.value = finalState
    }

    private fun sendClientTextFrame(socket: WebSocket, text: String) {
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
        micJob = null
        timerJob?.cancel()
        refreshJob?.cancel()
        val old = webSocket
        webSocket = null
        old?.close(1000, "closed")
    }

    private fun startWakeWordIfIdle() {
        scope.launch {
            val enabled = settingsRepository.settingsFlow.first().wakeWordEnabled
            if (enabled && userRequestedStop && networkMonitor.checkCurrentlyOnline()) {
                wakeWordDetector.start {
                    PariForegroundService.start(context)
                    startSession(withMic = true)
                }
            }
        }
    }
}

package com.pari.assistant.feature.home

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pari.assistant.core.gemini.LiveSessionClient
import com.pari.assistant.core.gemini.LiveSessionState
import com.pari.assistant.core.gemini.MissingPermissionBanner
import com.pari.assistant.core.gemini.PendingConfirmation
import com.pari.assistant.core.gemini.SendFrameStatus
import com.pari.assistant.core.permissions.PariPermissionId
import com.pari.assistant.core.permissions.PermissionHelper
import com.pari.assistant.core.security.ApiKeyStore
import com.pari.assistant.core.settings.SettingsRepository
import com.pari.assistant.core.settings.UserSettings
import com.pari.assistant.feature.chat.ChatMessage
import com.pari.assistant.feature.chat.TranscriptStore
import com.pari.assistant.phonecontrol.ToolRouter
import com.pari.assistant.service.PariForegroundService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val liveSessionClient: LiveSessionClient,
    private val lipSyncEngine: LipSyncEngine,
    private val settingsRepository: SettingsRepository,
    private val apiKeyStore: ApiKeyStore,
    private val transcriptStore: TranscriptStore,
    private val toolRouter: ToolRouter,
) : ViewModel() {

    val sessionState: StateFlow<LiveSessionState> = liveSessionClient.state
    val inputVolume: StateFlow<Float> = liveSessionClient.inputVolume
    val statusHint: StateFlow<String?> = liveSessionClient.statusHint
    val sessionSeconds: StateFlow<Long> = liveSessionClient.sessionSeconds
    val mouthFrame: StateFlow<MouthFrame> = lipSyncEngine.mouthFrame
    val messages: StateFlow<List<ChatMessage>> = transcriptStore.messages
    val pendingConfirmation: StateFlow<PendingConfirmation?> = toolRouter.pendingConfirmation
    val missingPermission: StateFlow<MissingPermissionBanner?> = toolRouter.missingPermission
    val hasApiKey: StateFlow<Boolean> = apiKeyStore.hasKey

    val settings: StateFlow<UserSettings> = settingsRepository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = UserSettings(),
    )

    private val _tapReactionActive = MutableStateFlow(false)
    val tapReactionActive: StateFlow<Boolean> = _tapReactionActive.asStateFlow()

    private var pushToTalkHeld = false

    init {
        // 60 Hz lip-sync decay ticker so mouth closes smoothly right after audio chunks stop
        viewModelScope.launch {
            while (isActive) {
                lipSyncEngine.stepDecay(System.currentTimeMillis())
                delay(16L)
            }
        }
    }

    fun toggleMic() {
        val cur = sessionState.value
        val active = cur == LiveSessionState.CONNECTING ||
            cur == LiveSessionState.LISTENING ||
            cur == LiveSessionState.THINKING ||
            cur == LiveSessionState.SPEAKING
        if (active) {
            liveSessionClient.stopSession()
        } else {
            PariForegroundService.start(context)
            liveSessionClient.startSession(withMic = true)
        }
    }

    fun startPushToTalk() {
        pushToTalkHeld = true
        PariForegroundService.start(context)
        liveSessionClient.startSession(withMic = true)
    }

    /**
     * Bug #25 fix: releasing PTT pauses ONLY the mic and sends audioStreamEnd=true,
     * keeping the WebSocket open so Pari can speak her answer!
     */
    fun endPushToTalk() {
        if (pushToTalkHeld) {
            pushToTalkHeld = false
            liveSessionClient.endPushToTalkStream()
        }
    }

    fun retryConnection() {
        PariForegroundService.start(context)
        liveSessionClient.startSession(withMic = true)
    }

    fun onAvatarTap() {
        viewModelScope.launch {
            _tapReactionActive.value = true
            delay(1_400L)
            _tapReactionActive.value = false
        }
    }

    fun sendTextMessage(text: String) {
        liveSessionClient.sendTextMessage(text)
    }

    fun regenerateLast() {
        val last = transcriptStore.lastUserMessage() ?: return
        liveSessionClient.sendTextMessage(last)
    }

    fun clearChat() {
        transcriptStore.clear()
    }

    fun sendScanFrame(
        jpegBytes: ByteArray,
        prompt: String? = null,
        isLiveFrame: Boolean = false,
    ): SendFrameStatus = liveSessionClient.sendImageFrame(jpegBytes, prompt, isLiveFrame)

    fun confirmAction() {
        liveSessionClient.confirmPendingTool()
    }

    fun rejectAction() {
        liveSessionClient.rejectPendingTool()
    }

    fun dismissPermissionBanner() {
        toolRouter.dismissPermissionBanner()
    }

    fun openPermissionDeepLink(code: String) {
        val id = PariPermissionId.fromCode(code) ?: return
        context.startActivity(PermissionHelper.deepLinkIntent(context, id))
        toolRouter.dismissPermissionBanner()
    }
}

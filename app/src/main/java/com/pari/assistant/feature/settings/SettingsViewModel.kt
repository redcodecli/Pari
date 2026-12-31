package com.pari.assistant.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pari.assistant.core.audio.VoicePreviewPlayer
import com.pari.assistant.core.gemini.ApiKeyValidator
import com.pari.assistant.core.gemini.KeyValidationState
import com.pari.assistant.core.gemini.LiveSessionClient
import com.pari.assistant.core.permissions.PermissionHelper
import com.pari.assistant.core.permissions.PermissionStatusItem
import com.pari.assistant.core.security.ApiKeyStore
import com.pari.assistant.core.settings.AppLanguage
import com.pari.assistant.core.settings.AvatarCharacter
import com.pari.assistant.core.settings.SettingsRepository
import com.pari.assistant.core.settings.UserSettings
import com.pari.assistant.service.OverlayBubbleService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val apiKeyStore: ApiKeyStore,
    private val apiKeyValidator: ApiKeyValidator,
    private val settingsRepository: SettingsRepository,
    private val voicePreviewPlayer: VoicePreviewPlayer,
    private val liveSessionClient: LiveSessionClient,
) : ViewModel() {

    val settings: StateFlow<UserSettings> = settingsRepository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = UserSettings(),
    )

    private val _apiKeyDraft = MutableStateFlow("")
    val apiKeyDraft: StateFlow<String> = _apiKeyDraft.asStateFlow()

    private val _keyValidation = MutableStateFlow<KeyValidationState>(KeyValidationState.NotSet)
    val keyValidation: StateFlow<KeyValidationState> = _keyValidation.asStateFlow()

    private val _previewingVoice = MutableStateFlow<String?>(null)
    val previewingVoice: StateFlow<String?> = _previewingVoice.asStateFlow()

    private val _permissions = MutableStateFlow(PermissionHelper.getAllStatuses(context))
    val permissions: StateFlow<List<PermissionStatusItem>> = _permissions.asStateFlow()

    init {
        viewModelScope.launch {
            val saved = apiKeyStore.getKey()
            if (!saved.isNullOrBlank()) {
                _apiKeyDraft.value = saved
                _keyValidation.value = KeyValidationState.Valid
            }
        }
    }

    fun refreshPermissions() {
        _permissions.value = PermissionHelper.getAllStatuses(context)
    }

    fun onApiKeyInput(value: String) {
        _apiKeyDraft.value = value
        _keyValidation.value = if (value.isBlank()) KeyValidationState.NotSet else _keyValidation.value
    }

    fun saveApiKey() {
        viewModelScope.launch {
            apiKeyStore.saveKey(_apiKeyDraft.value)
            if (_apiKeyDraft.value.isBlank()) {
                _keyValidation.value = KeyValidationState.NotSet
            }
        }
    }

    fun clearApiKey() {
        viewModelScope.launch {
            apiKeyStore.clearKey()
            _apiKeyDraft.value = ""
            _keyValidation.value = KeyValidationState.NotSet
        }
    }

    fun testApiKey() {
        val candidate = _apiKeyDraft.value.trim()
        if (candidate.isEmpty()) {
            _keyValidation.value = KeyValidationState.NotSet
            return
        }
        viewModelScope.launch {
            _keyValidation.value = KeyValidationState.Testing
            val result = apiKeyValidator.validate(candidate)
            _keyValidation.value = result
            if (result is KeyValidationState.Valid) {
                apiKeyStore.saveKey(candidate)
            }
        }
    }

    /**
     * Bug #27 fix: play the 2s voice sample FIRST and reconnect the active live session
     * only AFTER preview playback finishes so the two audio streams never overlap!
     */
    fun selectVoice(voiceName: String) {
        viewModelScope.launch {
            settingsRepository.setVoice(voiceName)
            _previewingVoice.value = voiceName
            voicePreviewPlayer.playSample(voiceName) {
                _previewingVoice.value = null
                liveSessionClient.reconnectForVoiceChange()
            }
        }
    }

    fun selectAvatar(character: AvatarCharacter) {
        viewModelScope.launch {
            // Independent from voice, API key, and chat history
            settingsRepository.setAvatar(character)
        }
    }

    fun setConfirmActions(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setConfirmBeforeActions(enabled) }
    }

    fun setWakeWord(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setWakeWordEnabled(enabled) }
    }

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch {
            settingsRepository.setLanguage(language)
            liveSessionClient.reconnectForVoiceChange()
        }
    }

    fun setSpeakReplies(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setSpeakRepliesAloud(enabled) }
    }

    fun setFloatingBubble(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setFloatingBubbleEnabled(enabled)
            if (enabled) OverlayBubbleService.start(context) else OverlayBubbleService.stop(context)
        }
    }

    fun completeOnboarding() {
        viewModelScope.launch { settingsRepository.setOnboardingCompleted(true) }
    }

    override fun onCleared() {
        voicePreviewPlayer.stop()
        super.onCleared()
    }
}

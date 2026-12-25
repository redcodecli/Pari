package com.pari.assistant.core.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.pariDataStore: DataStore<Preferences> by preferencesDataStore(name = "pari_settings")

enum class AppLanguage(val code: String, val label: String) {
    AUTO("auto", "Auto (Hinglish)"),
    HINDI("hi", "हिन्दी"),
    ENGLISH("en", "English");

    companion object {
        fun fromCode(code: String?): AppLanguage = entries.firstOrNull { it.code == code } ?: AUTO
    }
}

enum class AvatarCharacter(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val accentHex: Long,
) {
    SAKURA("sakura", "Pari Sakura", "Warm & playful", 0xFFFF7BC5),
    MIDNIGHT("midnight", "Pari Midnight", "Calm & dreamy", 0xFFA56BFF),
    NEON("neon", "Pari Neon", "Bright & cyber", 0xFF54F0D0),
    CLASSIC("classic", "Pari Classic", "Sweet & loyal", 0xFFD47BFF);

    companion object {
        fun fromId(id: String?): AvatarCharacter = entries.firstOrNull { it.id == id } ?: SAKURA
    }
}

data class PariVoice(
    val name: String,
    val style: String,
)

/**
 * Full catalog of 30 prebuilt Gemini Live voices.
 * Independent from AvatarCharacter selection.
 */
object GeminiVoices {
    val ALL: List<PariVoice> = listOf(
        PariVoice("Aoede", "Breezy"),
        PariVoice("Zephyr", "Bright"),
        PariVoice("Kore", "Firm"),
        PariVoice("Puck", "Upbeat"),
        PariVoice("Leda", "Youthful"),
        PariVoice("Charon", "Informative"),
        PariVoice("Fenrir", "Excitable"),
        PariVoice("Orus", "Firm"),
        PariVoice("Callirrhoe", "Easy-going"),
        PariVoice("Autonoe", "Bright"),
        PariVoice("Enceladus", "Breathy"),
        PariVoice("Iapetus", "Clear"),
        PariVoice("Umbriel", "Easy-going"),
        PariVoice("Algieba", "Smooth"),
        PariVoice("Despina", "Smooth"),
        PariVoice("Erinome", "Clear"),
        PariVoice("Algenib", "Gravelly"),
        PariVoice("Rasalgethi", "Informative"),
        PariVoice("Laomedeia", "Upbeat"),
        PariVoice("Achernar", "Soft"),
        PariVoice("Alnilam", "Firm"),
        PariVoice("Schedar", "Even"),
        PariVoice("Gacrux", "Mature"),
        PariVoice("Pulcherrima", "Forward"),
        PariVoice("Achird", "Friendly"),
        PariVoice("Zubenelgenubi", "Casual"),
        PariVoice("Vindemiatrix", "Gentle"),
        PariVoice("Sadachbia", "Lively"),
        PariVoice("Sadaltager", "Knowledgeable"),
        PariVoice("Sulafat", "Warm"),
    )

    const val DEFAULT_VOICE = "Aoede"
}

data class UserSettings(
    val voiceName: String = GeminiVoices.DEFAULT_VOICE,
    val avatarCharacter: AvatarCharacter = AvatarCharacter.SAKURA,
    val confirmBeforeActions: Boolean = true,
    val wakeWordEnabled: Boolean = false,
    val language: AppLanguage = AppLanguage.AUTO,
    val speakRepliesAloud: Boolean = true,
    val floatingBubbleEnabled: Boolean = false,
    val onboardingCompleted: Boolean = false,
)

@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private object Keys {
        val VOICE_NAME = stringPreferencesKey("voice_name")
        val AVATAR_ID = stringPreferencesKey("avatar_character_id")
        val CONFIRM_ACTIONS = booleanPreferencesKey("confirm_before_actions")
        val WAKE_WORD = booleanPreferencesKey("wake_word_enabled")
        val LANGUAGE = stringPreferencesKey("app_language")
        val SPEAK_REPLIES = booleanPreferencesKey("speak_replies_aloud")
        val FLOATING_BUBBLE = booleanPreferencesKey("floating_bubble_enabled")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_completed")
    }

    val settingsFlow: Flow<UserSettings> = context.pariDataStore.data.map { prefs ->
        UserSettings(
            voiceName = prefs[Keys.VOICE_NAME] ?: GeminiVoices.DEFAULT_VOICE,
            avatarCharacter = AvatarCharacter.fromId(prefs[Keys.AVATAR_ID]),
            confirmBeforeActions = prefs[Keys.CONFIRM_ACTIONS] ?: true,
            wakeWordEnabled = prefs[Keys.WAKE_WORD] ?: false,
            language = AppLanguage.fromCode(prefs[Keys.LANGUAGE]),
            speakRepliesAloud = prefs[Keys.SPEAK_REPLIES] ?: true,
            floatingBubbleEnabled = prefs[Keys.FLOATING_BUBBLE] ?: false,
            onboardingCompleted = prefs[Keys.ONBOARDING_DONE] ?: false,
        )
    }

    suspend fun setVoice(voiceName: String) {
        context.pariDataStore.edit { it[Keys.VOICE_NAME] = voiceName }
    }

    suspend fun setAvatar(character: AvatarCharacter) {
        context.pariDataStore.edit { it[Keys.AVATAR_ID] = character.id }
    }

    suspend fun setConfirmBeforeActions(enabled: Boolean) {
        context.pariDataStore.edit { it[Keys.CONFIRM_ACTIONS] = enabled }
    }

    suspend fun setWakeWordEnabled(enabled: Boolean) {
        context.pariDataStore.edit { it[Keys.WAKE_WORD] = enabled }
    }

    suspend fun setLanguage(language: AppLanguage) {
        context.pariDataStore.edit { it[Keys.LANGUAGE] = language.code }
    }

    suspend fun setSpeakRepliesAloud(enabled: Boolean) {
        context.pariDataStore.edit { it[Keys.SPEAK_REPLIES] = enabled }
    }

    suspend fun setFloatingBubbleEnabled(enabled: Boolean) {
        context.pariDataStore.edit { it[Keys.FLOATING_BUBBLE] = enabled }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.pariDataStore.edit { it[Keys.ONBOARDING_DONE] = completed }
    }
}

package com.pari.assistant.feature.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class MessageSender {
    USER,
    PARI,
    SYSTEM,
}

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val sender: MessageSender,
    val text: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val isStreaming: Boolean = false,
)

/**
 * Live transcript store shared between Gemini Live API, HomeScreen, and ChatSheet.
 */
@Singleton
class TranscriptStore @Inject constructor() {

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    fun appendStreaming(sender: MessageSender, chunk: String) {
        val clean = chunk.trim()
        if (clean.isEmpty()) return
        _messages.update { list ->
            val last = list.lastOrNull()
            if (last != null && last.sender == sender && last.isStreaming) {
                val spacer = if (last.text.endsWith(" ") || clean.startsWith(" ")) "" else " "
                list.dropLast(1) + last.copy(text = (last.text + spacer + clean).trim())
            } else {
                list + ChatMessage(sender = sender, text = clean, isStreaming = true)
            }
        }
    }

    fun addComplete(sender: MessageSender, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        _messages.update { list ->
            val closed = list.map { if (it.isStreaming) it.copy(isStreaming = false) else it }
            closed + ChatMessage(sender = sender, text = clean, isStreaming = false)
        }
    }

    fun finishTurn() {
        _messages.update { list ->
            list.map { if (it.isStreaming) it.copy(isStreaming = false) else it }
        }
    }

    fun lastUserMessage(): String? =
        _messages.value.lastOrNull { it.sender == MessageSender.USER }?.text

    fun clear() {
        _messages.value = emptyList()
    }
}

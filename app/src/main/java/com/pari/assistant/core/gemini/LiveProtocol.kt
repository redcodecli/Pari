package com.pari.assistant.core.gemini

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Typed kotlinx.serialization wire models for Gemini Live API (BidiGenerateContent).
 * Includes contextWindowCompression, sessionResumption, audioStreamEnd, and toolCallCancellation.
 */
@Serializable
data class ClientSetupFrame(
    val setup: SetupPayload,
)

@Serializable
data class SetupPayload(
    val model: String,
    val generationConfig: GenerationConfig,
    val systemInstruction: SystemInstructionPayload,
    val inputAudioTranscription: EmptyConfig = EmptyConfig(),
    val outputAudioTranscription: EmptyConfig = EmptyConfig(),
    val contextWindowCompression: ContextWindowCompressionConfig = ContextWindowCompressionConfig(),
    val sessionResumption: SessionResumptionConfig = SessionResumptionConfig(),
    val tools: List<ToolBundle> = emptyList(),
)

@Serializable
data class ContextWindowCompressionConfig(
    val slidingWindow: SlidingWindowConfig = SlidingWindowConfig(),
)

@Serializable
data class SlidingWindowConfig(
    val targetTokens: Long? = null,
)

@Serializable
data class SessionResumptionConfig(
    val handle: String? = null,
)

@Serializable
data class EmptyConfig(
    val dummy: String? = null,
)

@Serializable
data class GenerationConfig(
    val responseModalities: List<String> = listOf("AUDIO"),
    val speechConfig: SpeechConfig,
)

@Serializable
data class SpeechConfig(
    val voiceConfig: VoiceConfig,
)

@Serializable
data class VoiceConfig(
    val prebuiltVoiceConfig: PrebuiltVoiceConfig,
)

@Serializable
data class PrebuiltVoiceConfig(
    val voiceName: String,
)

@Serializable
data class SystemInstructionPayload(
    val parts: List<TextPart>,
)

@Serializable
data class TextPart(
    val text: String,
)

@Serializable
data class ToolBundle(
    val functionDeclarations: List<FunctionDeclaration>,
)

@Serializable
data class FunctionDeclaration(
    val name: String,
    val description: String,
    val parameters: JsonObject,
)

// Client realtime input
@Serializable
data class RealtimeInputFrame(
    val realtimeInput: RealtimeInputPayload,
)

@Serializable
data class RealtimeInputPayload(
    val audio: InlineBlob? = null,
    val video: InlineBlob? = null,
    val text: String? = null,
    val audioStreamEnd: Boolean? = null,
)

@Serializable
data class InlineBlob(
    val mimeType: String,
    val data: String,
)

// Client content (for typed messages / image attachments)
@Serializable
data class ClientContentFrame(
    val clientContent: ClientContentPayload,
)

@Serializable
data class ClientContentPayload(
    val turns: List<ClientTurn>,
    val turnComplete: Boolean = true,
)

@Serializable
data class ClientTurn(
    val role: String = "user",
    val parts: List<ClientPart>,
)

@Serializable
data class ClientPart(
    val text: String? = null,
    val inlineData: InlineBlob? = null,
)

// Tool response
@Serializable
data class ToolResponseFrame(
    val toolResponse: ToolResponsePayload,
)

@Serializable
data class ToolResponsePayload(
    val functionResponses: List<FunctionResponseItem>,
)

@Serializable
data class FunctionResponseItem(
    val id: String,
    val name: String,
    val response: JsonObject,
)

// Server messages
@Serializable
data class ServerFrame(
    val setupComplete: JsonObject? = null,
    val serverContent: ServerContentPayload? = null,
    val toolCall: ServerToolCallPayload? = null,
    val toolCallCancellation: ServerToolCallCancellationPayload? = null,
    val sessionResumptionUpdate: SessionResumptionUpdatePayload? = null,
    val goAway: GoAwayPayload? = null,
)

@Serializable
data class ServerContentPayload(
    val modelTurn: ModelTurnPayload? = null,
    val turnComplete: Boolean? = null,
    val interrupted: Boolean? = null,
    val inputTranscription: TranscriptionPayload? = null,
    val outputTranscription: TranscriptionPayload? = null,
)

@Serializable
data class ModelTurnPayload(
    val parts: List<ModelPart> = emptyList(),
)

@Serializable
data class ModelPart(
    val text: String? = null,
    val inlineData: InlineBlob? = null,
)

@Serializable
data class TranscriptionPayload(
    val text: String? = null,
    val languageCode: String? = null,
)

@Serializable
data class ServerToolCallPayload(
    val functionCalls: List<ServerFunctionCall> = emptyList(),
)

@Serializable
data class ServerFunctionCall(
    val id: String = "",
    val name: String,
    val args: JsonObject = JsonObject(emptyMap()),
)

@Serializable
data class ServerToolCallCancellationPayload(
    val ids: List<String> = emptyList(),
)

@Serializable
data class SessionResumptionUpdatePayload(
    val newHandle: String? = null,
    val resumable: Boolean? = null,
)

@Serializable
data class GoAwayPayload(
    val timeLeft: String? = null,
)

@Serializable
data class ApiKeyCheckResponse(
    val models: List<JsonElement> = emptyList(),
)

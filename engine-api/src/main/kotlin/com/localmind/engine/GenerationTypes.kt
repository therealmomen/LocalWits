package com.localmind.engine

import java.io.File

data class PromptMessage(
    val role: Role,
    val content: String,
    val thinking: String = "",
    /** Images (JPEG, PNG) and sound (WAV, MP3, FLAC), for models with these [Senses]. They come before the text. */
    val media: List<File> = emptyList(),
    /** What the model asked for in this message of its own. The results follow in messages with the role [Role.TOOL]. */
    val toolCalls: List<ToolCall> = emptyList(),
    /** For [Role.TOOL]: the call that [content] is the result of. */
    val resultOf: ToolCall? = null,
) {
    enum class Role { SYSTEM, USER, ASSISTANT, TOOL }
}

/** Something the model can ask the app to do. */
data class ToolSpec(
    val name: String,
    val description: String,
    /** A JSON schema of the type "object". */
    val parameters: String,
)

/** [arguments] is a JSON object, as the model wrote it. */
data class ToolCall(val id: String, val name: String, val arguments: String)

data class GenerationRequest(
    val messages: List<PromptMessage>,
    val sampling: Sampling = Sampling(),
    /** One of [LoadedModel.thinkingLevels]; null leaves it to the model. */
    val thinking: ThinkingLevel? = null,
    /** 0 means no limit but the context. */
    val maxTokens: Int = 0,
    val stop: List<String> = emptyList(),
    val tools: List<ToolSpec> = emptyList(),
    /** Whether the reply has to be a call of one of the [tools]. */
    val mustCallTool: Boolean = false,
    /** Whether it may call any. The [tools] stay in the prompt, so that it does not have to be read again. Not every engine can forbid it. */
    val mayCallTool: Boolean = true,
    /** The most tokens for thinking, where a level of [thinking] would allow more; 0 leaves it to the level. */
    val thoughtTokens: Int = 0,
)

data class Sampling(
    val temperature: Float = 0.8f,
    val topK: Int = 40,
    val topP: Float = 0.95f,
    val minP: Float = 0.05f,
    val repeatPenalty: Float = 1f,
    val frequencyPenalty: Float = 0f,
    val presencePenalty: Float = 0f,
    /** Keeps the surprise in the text steady, in place of top-k, top-p and min-p. 0 is off, 1 and 2 are its versions. */
    val mirostat: Int = 0,
    /** How much surprise [mirostat] aims for. */
    val mirostatTau: Float = 5f,
    /** How quickly [mirostat] corrects itself. */
    val mirostatEta: Float = 0.1f,
    /** Null picks a new seed for every reply. */
    val seed: Long? = null,
)

enum class StopReason {
    /** The model finished its reply. */
    END,

    /** The reply reached [GenerationRequest.maxTokens]. */
    LENGTH,
    CONTEXT_FULL,
    USER,
}

data class GenerationUpdate(
    val content: String,
    val thinking: String,
    val stats: GenerationStats,
    /** Null while the model is still writing. */
    val stopReason: StopReason? = null,
    /** Complete only together with [stopReason]. */
    val toolCalls: List<ToolCall> = emptyList(),
)

data class GenerationStats(
    val promptTokens: Int = 0,
    /** Prompt tokens that were still in the context and did not have to be processed again. */
    val cachedTokens: Int = 0,
    /** Prompt tokens processed for this reply, so far. */
    val processedTokens: Int = 0,
    val promptMillis: Long = 0,
    val replyTokens: Int = 0,
    val replyMillis: Long = 0,
    /** From the request until the first token of the reply. */
    val firstTokenMillis: Long = 0,
    val contextUsed: Int = 0,
    /** Oldest messages that were left out because the conversation has outgrown the context. */
    val droppedMessages: Int = 0,
    /** Tokens of the reply that were guessed right, see [LoadConfig.guessAhead]. */
    val guessedTokens: Int = 0,
    /** Set when a service has written the reply. */
    val remote: RemoteStats? = null,
) {
    val promptTokensPerSecond: Float get() = perSecond(processedTokens, promptMillis)

    /** The first token belongs to the prompt's time, so it does not count here. */
    val replyTokensPerSecond: Float get() = perSecond(replyTokens - 1, replyMillis)

    private fun perSecond(tokens: Int, millis: Long) = if (tokens > 0 && millis > 0) tokens * 1000f / millis else 0f
}

/** What there is to know about a reply of a service. */
data class RemoteStats(
    val service: String,
    /** The company that ran the model, when the service passes requests on. */
    val servedBy: String? = null,
    val thinkingTokens: Int = 0,
    /** In US dollars; null when neither the service nor its price list tells. */
    val cost: Double? = null,
    /** Whether [cost] was worked out from the prices. */
    val costIsEstimate: Boolean = false,
    /** Spent on waiting because the key had reached its limit or the service was busy. */
    val waitedMillis: Long = 0,
    /** Set while such a pause lasts. */
    val pauseSeconds: Long = 0,
    val requestsLeft: Long? = null,
    val requestsLimit: Long? = null,
    val tokensLeft: Long? = null,
    val tokensLimit: Long? = null,
)

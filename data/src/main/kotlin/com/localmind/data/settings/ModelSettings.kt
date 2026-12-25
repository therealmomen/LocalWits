package com.localmind.data.settings

import com.localmind.engine.FlashAttention
import com.localmind.engine.LoadMode
import com.localmind.engine.Processor
import com.localmind.engine.RopeScaling
import com.localmind.engine.ThinkingLevel
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Whether a model gets the tools of the user. */
enum class ToolUse {
    OFF,

    /** The model decides when to use them. */
    AUTO,

    /** Every reply has to begin with a tool. */
    FORCE;

    companion object {
        /** What applies while nothing is set. */
        val DEFAULT = AUTO
    }
}

/**
 * How a model is run. Null means "not set here": a chat then follows its model, a model the settings for all models, and those
 * follow what the makers of the model recommend, or else the defaults of the app.
 */
@Serializable
data class ModelSettings(
    val systemPrompt: String? = null,
    val thinkingLevel: ThinkingLevel? = null,
    val temperature: Float? = null,
    val topK: Int? = null,
    val topP: Float? = null,
    val minP: Float? = null,
    val repeatPenalty: Float? = null,
    val frequencyPenalty: Float? = null,
    val presencePenalty: Float? = null,
    val seed: Long? = null,
    /** 0 means no limit. */
    val maxTokens: Int? = null,
    /** The reply ends before any of these. */
    val stop: List<String>? = null,
    val toolUse: ToolUse? = null,
    val mirostat: Int? = null,
    val mirostatTau: Float? = null,
    val mirostatEta: Float? = null,
    // These take effect when the model is loaded.
    val processor: Processor? = null,
    val contextSize: Int? = null,
    val batchSize: Int? = null,
    val threads: Int? = null,
    val batchThreads: Int? = null,
    val compressContext: Boolean? = null,
    val guessAhead: Boolean? = null,
    val flashAttention: FlashAttention? = null,
    val loadMode: LoadMode? = null,
    val ropeScaling: RopeScaling? = null,
    val ropeFactor: Float? = null,
    val ropeBase: Float? = null,
) {
    /** These settings, with the gaps filled from [fallback]. */
    fun over(fallback: ModelSettings) = ModelSettings(
        systemPrompt = systemPrompt ?: fallback.systemPrompt,
        thinkingLevel = thinkingLevel ?: fallback.thinkingLevel,
        temperature = temperature ?: fallback.temperature,
        topK = topK ?: fallback.topK,
        topP = topP ?: fallback.topP,
        minP = minP ?: fallback.minP,
        repeatPenalty = repeatPenalty ?: fallback.repeatPenalty,
        frequencyPenalty = frequencyPenalty ?: fallback.frequencyPenalty,
        presencePenalty = presencePenalty ?: fallback.presencePenalty,
        seed = seed ?: fallback.seed,
        maxTokens = maxTokens ?: fallback.maxTokens,
        stop = stop ?: fallback.stop,
        toolUse = toolUse ?: fallback.toolUse,
        mirostat = mirostat ?: fallback.mirostat,
        mirostatTau = mirostatTau ?: fallback.mirostatTau,
        mirostatEta = mirostatEta ?: fallback.mirostatEta,
        processor = processor ?: fallback.processor,
        contextSize = contextSize ?: fallback.contextSize,
        batchSize = batchSize ?: fallback.batchSize,
        threads = threads ?: fallback.threads,
        batchThreads = batchThreads ?: fallback.batchThreads,
        compressContext = compressContext ?: fallback.compressContext,
        guessAhead = guessAhead ?: fallback.guessAhead,
        flashAttention = flashAttention ?: fallback.flashAttention,
        loadMode = loadMode ?: fallback.loadMode,
        ropeScaling = ropeScaling ?: fallback.ropeScaling,
        ropeFactor = ropeFactor ?: fallback.ropeFactor,
        ropeBase = ropeBase ?: fallback.ropeBase,
    )

    fun toJson(): String = json.encodeToString(this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Unreadable settings count as none. */
        fun fromJson(text: String?): ModelSettings = try {
            if (text.isNullOrEmpty()) ModelSettings() else json.decodeFromString(text)
        } catch (_: SerializationException) {
            ModelSettings()
        }
    }
}

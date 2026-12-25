package com.localmind.engine

import java.io.File

data class ModelMetadata(
    val name: String,
    val architecture: String,
    val quantization: String,
    val parameters: Long,
    /** The longest context the model was trained for; 0 when unknown. */
    val contextLength: Int,
    /** Memory the context takes per token; 0 when unknown. */
    val contextBytesPerToken: Long,
    val hasChatTemplate: Boolean,
    val supportsTools: Boolean,
    /** Like [LoadedModel.thinkingLevels]; null when the file does not tell. */
    val thinkingLevels: List<ThinkingLevel>?,
    /** What the file itself can take in, without a projector. */
    val senses: Senses = Senses(),
)

/** What a model takes in besides text. */
data class Senses(val vision: Boolean = false, val audio: Boolean = false)

/** Where a model runs. */
enum class Processor {
    /** The graphics processor if the engine and the model can use it, or else the CPU. */
    AUTO,
    GPU,
    CPU,
}

/** A faster way to compute attention. */
enum class FlashAttention { AUTO, ON, OFF }

/** How a model file gets into memory. */
enum class LoadMode {
    AUTO,

    /** Android reads parts of the file when they are needed, and may drop them again. */
    MAPPED,

    /** The whole file is read at the start. */
    COPIED,

    /** Like [MAPPED], but Android is asked to keep everything in memory. */
    LOCKED,
}

/** Stretches a context beyond what the model was trained for. */
enum class RopeScaling {
    /** What the model file says. */
    MODEL,
    NONE,
    LINEAR,
    YARN,
}

data class LoadConfig(
    val processor: Processor = Processor.AUTO,
    val contextSize: Int = 4096,
    val batchSize: Int = 512,
    /** Threads for writing; 0 lets the engine choose. */
    val threads: Int = 0,
    /** Threads for reading the prompt, images and sound; 0 lets the engine choose. */
    val batchThreads: Int = 0,
    /** Stores the context in 8 instead of 16 bits. It halves its memory, and was up to 30% faster on a phone. */
    val compressContext: Boolean = true,
    /** Whether words that stand in the chat already are guessed and checked several at once. It changes the speed, not the answers.
     * Off, because it was 6% slower on a laptop with a small model, and is not measured on a phone yet. */
    val guessAhead: Boolean = false,
    val flashAttention: FlashAttention = FlashAttention.AUTO,
    val loadMode: LoadMode = LoadMode.AUTO,
    val ropeScaling: RopeScaling = RopeScaling.MODEL,
    /** How many times longer the context gets with [ropeScaling]; 0 takes what [contextSize] needs. */
    val ropeFactor: Float = 0f,
    /** 0 takes the value of the model. */
    val ropeBase: Float = 0f,
    /** The vision or audio part, for models that have it in a file of its own. */
    val projector: File? = null,
)

/** Sampling values the makers of a model recommend; null where they say nothing. */
data class RecommendedSampling(
    val temperature: Float? = null,
    val topK: Int? = null,
    val topP: Float? = null,
    val minP: Float? = null,
    val repeatPenalty: Float? = null,
)

data class LoadedModel(
    val description: String,
    val contextSize: Int,
    val threads: Int,
    /** What the model can be asked for; empty when it does not think. Without [ThinkingLevel.OFF], it always does. */
    val thinkingLevels: List<ThinkingLevel>,
    /** For the statistics, for example "CPU". */
    val backend: String,
    val loadMillis: Long,
    /** Set when the graphics processor was tried and did not work. */
    val gpuFailed: Boolean = false,
    val senses: Senses = Senses(),
    val recommended: RecommendedSampling = RecommendedSampling(),
)

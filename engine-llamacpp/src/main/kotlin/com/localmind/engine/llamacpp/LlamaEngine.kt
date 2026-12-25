package com.localmind.engine.llamacpp

import android.content.Context
import com.localmind.engine.Engine
import com.localmind.engine.EngineException
import com.localmind.engine.EngineOption
import com.localmind.engine.GenerationRequest
import com.localmind.engine.GenerationStats
import com.localmind.engine.GenerationUpdate
import com.localmind.engine.LoadConfig
import com.localmind.engine.LoadedModel
import com.localmind.engine.ModelMetadata
import com.localmind.engine.Processor
import com.localmind.engine.PromptMessage
import com.localmind.engine.RecommendedSampling
import com.localmind.engine.Senses
import com.localmind.engine.ThinkingLevel
import com.localmind.engine.Smoothness
import com.localmind.engine.StopReason
import com.localmind.engine.ToolCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.Executors

/** Runs GGUF models with llama.cpp. */
class LlamaEngine(context: Context) : Engine {
    override val extensions = setOf("gguf")
    override val options = EngineOption.entries.toSet() - EngineOption.PROCESSOR

    private val libraryDir = context.applicationInfo.nativeLibraryDir

    // llama.cpp contexts are not thread-safe: everything but stop() runs here, one call after the other.
    private val dispatcher = Executors.newSingleThreadExecutor { Thread(it, "llama") }.asCoroutineDispatcher()
    private val native: LlamaNative by lazy { LlamaNative.prepare(libraryDir) }

    private val lock = Any()
    private var handle = 0L // guarded by lock for stop(); only the engine thread changes it

    override suspend fun readMetadata(file: File): ModelMetadata = withContext(dispatcher) {
        val info = json.decodeFromString<NativeMetadata>(native.readMetadata(file.path.encodeToByteArray()).decodeToString())
        if (info.type == "mmproj") throw EngineException("This is the vision or audio part of another model. Add it in the settings of that model.")
        ModelMetadata(
            name = info.name,
            architecture = info.architecture,
            quantization = info.quantization,
            parameters = info.parameters,
            contextLength = info.contextLength.toInt(),
            contextBytesPerToken = info.layers * info.kvWidth * KEY_AND_VALUE_BYTES,
            hasChatTemplate = info.chatTemplate,
            supportsTools = info.toolCalling,
            thinkingLevels = info.thinking?.map(::thinkingLevel),
        )
    }

    override suspend fun readProjector(file: File): Senses = withContext(dispatcher) {
        val senses = json.decodeFromString<NativeSenses>(native.readProjector(file.path.encodeToByteArray()).decodeToString())
        Senses(senses.vision, senses.audio)
    }

    override suspend fun load(file: File, config: LoadConfig, onProgress: (Float) -> Unit): LoadedModel {
        stop()
        return withContext(dispatcher) {
            release()
            val job = coroutineContext.job
            val started = System.nanoTime()
            val threads = if (config.threads > 0) config.threads else defaultThreads(readMaxFrequencies())
            val nativeConfig = NativeConfig(
                contextSize = config.contextSize,
                batchSize = config.batchSize,
                threads = threads,
                batchThreads = if (config.batchThreads > 0) config.batchThreads else threads,
                compressContext = config.compressContext,
                guessAhead = config.guessAhead,
                projector = config.projector?.path.orEmpty(),
                flashAttention = config.flashAttention.name,
                loadMode = config.loadMode.name,
                gpu = config.processor == Processor.GPU,
                ropeScaling = config.ropeScaling.name,
                ropeFactor = config.ropeFactor,
                ropeBase = config.ropeBase,
            )
            native.setNice(if (Smoothness.wanted) 10 else 0)
            val loaded = try {
                native.load(
                    file.path.encodeToByteArray(), json.encodeToString(nativeConfig).encodeToByteArray(),
                    object : LlamaNative.LoadCallback {
                        override fun onProgress(progress: Float): Boolean {
                            onProgress(progress)
                            return job.isActive
                        }
                    },
                )
            } catch (e: EngineException) {
                ensureActive() // a cancelled load also ends in an error
                throw e
            }
            synchronized(lock) { handle = loaded }
            if (!job.isActive) release()
            ensureActive()

            val info = json.decodeFromString<NativeInfo>(native.info(loaded).decodeToString())
            LoadedModel(
                description = info.description,
                contextSize = info.contextSize,
                threads = info.threads,
                thinkingLevels = info.thinking.map(::thinkingLevel),
                backend = info.backend,
                loadMillis = (System.nanoTime() - started) / 1_000_000,
                senses = Senses(info.vision, info.audio),
                recommended = RecommendedSampling(
                    temperature = info.temperature,
                    topK = info.topK?.toInt(),
                    topP = info.topP,
                    minP = info.minP,
                    repeatPenalty = info.repeatPenalty,
                ),
            )
        }
    }

    override fun generate(request: GenerationRequest): Flow<GenerationUpdate> = callbackFlow {
        var written = false // guarded by lock
        val job = launch(dispatcher) {
            val current = handle
            if (current == 0L) throw EngineException("No model is loaded")
            native.setStopped(current, false)
            ensureActive()

            var last = GenerationUpdate("", "", GenerationStats())
            val reason = native.generate(
                current,
                json.encodeToString(NativeRequest(request)).encodeToByteArray(),
                object : LlamaNative.GenerateCallback {
                    override fun onUpdate(content: ByteArray, thinking: ByteArray, toolCalls: ByteArray, stats: LongArray) {
                        last = GenerationUpdate(
                            content.decodeToString(), thinking.decodeToString(), stats.toStats(),
                            toolCalls = if (toolCalls.isEmpty()) emptyList() else json.decodeFromString<List<NativeCall>>(toolCalls.decodeToString()).map { it.toCall() },
                        )
                        trySend(last)
                    }
                },
            )
            synchronized(lock) { written = true }
            trySend(last.copy(stopReason = StopReason.entries[reason]))
            channel.close()
        }
        job.invokeOnCompletion { error -> if (error != null && error !is CancellationException) close(error) }
        // The native call does not notice a cancelled coroutine. It has to be told, and it is still running then.
        // After its end, a stop would hit whatever the model writes next.
        awaitClose { synchronized(lock) { if (!written && !job.isCompleted) stop() } }
    }.conflate()

    /** It keeps what it has read, up to where the next request differs. So a stand-in for the question and one token do. */
    override suspend fun readAhead(request: GenerationRequest) {
        if (handle == 0L) return
        val question = PromptMessage(PromptMessage.Role.USER, "…")
        try {
            generate(request.copy(messages = request.messages + question, maxTokens = 1)).collect {}
        } catch (_: EngineException) { // the question itself will tell what is wrong
        }
    }

    // Both wait while the model writes, because it must not be unloaded meanwhile.
    override suspend fun countTokens(text: String): Int? = withContext(dispatcher) {
        if (handle == 0L) null else native.countText(handle, text.encodeToByteArray())
    }

    override suspend fun countTokens(media: File): Int? = withContext(dispatcher) {
        if (handle == 0L) null else native.countMedia(handle, media.path.encodeToByteArray()).takeIf { it >= 0 }
    }

    override fun stop() = synchronized(lock) {
        if (handle != 0L) native.setStopped(handle, true)
    }

    override suspend fun unload() {
        stop()
        withContext(dispatcher) { release() }
    }

    private fun release() {
        val old = synchronized(lock) { handle.also { handle = 0L } }
        if (old != 0L) native.free(old)
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }

        /** One 16-bit key and one 16-bit value. */
        const val KEY_AND_VALUE_BYTES = 4L
    }
}

private fun LongArray.toStats() = GenerationStats(
    promptTokens = this[0].toInt(),
    cachedTokens = this[1].toInt(),
    processedTokens = this[2].toInt(),
    promptMillis = this[3] / 1000,
    replyTokens = this[4].toInt(),
    replyMillis = this[5] / 1000,
    firstTokenMillis = this[6] / 1000,
    contextUsed = this[7].toInt(),
    droppedMessages = this[8].toInt(),
    guessedTokens = this[9].toInt(),
)

private fun thinkingLevel(name: String) = ThinkingLevel.valueOf(name.uppercase())

@Serializable
private class NativeMetadata(
    val architecture: String,
    val name: String,
    val type: String,
    val quantization: String,
    val parameters: Long,
    val contextLength: Long,
    val layers: Long,
    val kvWidth: Long,
    val chatTemplate: Boolean,
    val toolCalling: Boolean,
    val thinking: List<String>?,
)

@Serializable
private class NativeInfo(
    val description: String,
    val backend: String,
    val contextSize: Int,
    val threads: Int,
    val thinking: List<String>,
    val vision: Boolean,
    val audio: Boolean,
    val temperature: Float?,
    val topK: Float?,
    val topP: Float?,
    val minP: Float?,
    val repeatPenalty: Float?,
)

@Serializable
private class NativeSenses(val vision: Boolean, val audio: Boolean)

@Serializable
private class NativeConfig(
    val contextSize: Int,
    val batchSize: Int,
    val threads: Int,
    val batchThreads: Int,
    val compressContext: Boolean,
    val guessAhead: Boolean,
    val projector: String,
    val flashAttention: String,
    val loadMode: String,
    val gpu: Boolean,
    val ropeScaling: String,
    val ropeFactor: Float,
    val ropeBase: Float,
)

@Serializable
private class NativeCall(val id: String, val name: String, val arguments: String) {
    constructor(call: ToolCall) : this(call.id, call.name, call.arguments)

    fun toCall() = ToolCall(id, name, arguments)
}

@Serializable
private class NativeTool(val name: String, val description: String, val parameters: String)

@Serializable
private class NativeMessage(
    val role: String,
    val content: String,
    val thinking: String,
    val media: List<String>,
    val toolCalls: List<NativeCall>,
    val toolName: String,
    val toolCallId: String,
) {
    constructor(message: PromptMessage) : this(
        role = message.role.name.lowercase(),
        content = message.content,
        thinking = message.thinking,
        media = message.media.map(File::getPath),
        toolCalls = message.toolCalls.map(::NativeCall),
        toolName = message.resultOf?.name.orEmpty(),
        toolCallId = message.resultOf?.id.orEmpty(),
    )
}

@Serializable
private class NativeRequest(
    val messages: List<NativeMessage>,
    val thinking: String,
    val thoughtTokens: Int,
    val maxTokens: Int,
    val stop: List<String>,
    val tools: List<NativeTool>,
    val mustCallTool: Boolean,
    val mayCallTool: Boolean,
    val temperature: Float,
    val topK: Int,
    val topP: Float,
    val minP: Float,
    val repeatPenalty: Float,
    val frequencyPenalty: Float,
    val presencePenalty: Float,
    val mirostat: Int,
    val mirostatTau: Float,
    val mirostatEta: Float,
    val seed: Long,
) {
    constructor(request: GenerationRequest) : this(
        messages = request.messages.map(::NativeMessage),
        thinking = request.thinking?.name?.lowercase().orEmpty(),
        thoughtTokens = request.thoughtTokens,
        maxTokens = request.maxTokens,
        stop = request.stop,
        tools = request.tools.map { NativeTool(it.name, it.description, it.parameters) },
        mustCallTool = request.mustCallTool,
        mayCallTool = request.mayCallTool,
        temperature = request.sampling.temperature,
        topK = request.sampling.topK,
        topP = request.sampling.topP,
        minP = request.sampling.minP,
        repeatPenalty = request.sampling.repeatPenalty,
        frequencyPenalty = request.sampling.frequencyPenalty,
        presencePenalty = request.sampling.presencePenalty,
        mirostat = request.sampling.mirostat,
        mirostatTau = request.sampling.mirostatTau,
        mirostatEta = request.sampling.mirostatEta,
        seed = request.sampling.seed ?: -1,
    )
}

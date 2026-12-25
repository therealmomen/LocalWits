package com.localmind.engine.litert

import android.content.Context
import android.os.PowerManager
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Channel
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.RepetitionPenaltyConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingMode
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.ToolChoice
import com.google.ai.edge.litertlm.tool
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
import com.localmind.engine.Sampling
import com.localmind.engine.Senses
import com.localmind.engine.Smoothness
import com.localmind.engine.StopReason
import com.localmind.engine.ThinkingLevel
import com.localmind.engine.ToolCall
import com.localmind.engine.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Timer
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.concurrent.schedule
import kotlin.random.Random
import com.google.ai.edge.litertlm.Engine as NativeEngine
import com.google.ai.edge.litertlm.ToolCall as NativeToolCall

/** Runs .litertlm models with LiteRT-LM, on the graphics processor where possible. */
@OptIn(ExperimentalApi::class)
class LiteRtEngine(context: Context) : Engine {
    override val extensions = setOf("litertlm")
    override val options = setOf(EngineOption.PROCESSOR)

    /** Prepared shaders and weights. They make every load after the first much faster. */
    // The programs in the older folders were built without the parts of GpuShare. LiteRT-LM makes them anew.
    private val cache = File(context.noBackupFilesDir, "litert-3").also {
        for (old in listOf("litert", "litert-2")) File(context.noBackupFilesDir, old).deleteRecursively()
    }

    /** Exists while the graphics processor is being set up. Finding it later means that the app has died from this. */
    private val attempt = File(cache, "gpu-attempt")

    private val power = context.getSystemService(PowerManager::class.java)
    private val dispatcher = Executors.newSingleThreadExecutor { Thread(it, "litert") }.asCoroutineDispatcher()

    // Only the engine thread changes these.
    private var engine: NativeEngine? = null
    private var contextSize = 0
    private var header: ModelHeader? = null

    /** Where it says what the work of the model costs on the graphics processor; null on the CPU. */
    private var costs: File? = null
    private var history = History(emptyList())
    private var settings: ConversationSettings? = null

    @Volatile
    private var conversation: Conversation? = null

    @Volatile
    private var stopped = false

    override suspend fun readMetadata(file: File): ModelMetadata = withContext(Dispatchers.IO) {
        val header = usable(file)
        ModelMetadata(
            name = "",
            architecture = "LiteRT",
            quantization = "",
            parameters = 0,
            contextLength = header.contextLength,
            contextBytesPerToken = 0,
            hasChatTemplate = true,
            supportsTools = header.supportsTools,
            thinkingLevels = header.thinkingLevels,
            senses = header.senses,
        )
    }

    override suspend fun readProjector(file: File): Senses =
        throw EngineException("Models of this kind have their vision and audio parts built in")

    override suspend fun load(file: File, config: LoadConfig, onProgress: (Float) -> Unit): LoadedModel {
        stop()
        return withContext(dispatcher) {
            release()
            cache.mkdirs()
            NativeEngine.setNativeMinLogSeverity(LogSeverity.WARNING)
            // Only measures; this is where the token counts come from.
            ExperimentalFlags.enableBenchmark = true
            val started = System.nanoTime()

            val info = usable(file)
            header = info
            val size = if (info.contextLength > 0) minOf(config.contextSize, info.contextLength) else config.contextSize
            val crashed = failedAttempts(file) >= 2 // once may have been bad luck
            val threads = if (config.threads > 0) config.threads else DEFAULT_THREADS
            val measured = File(cache, "${file.name}.speeds")
            val known = Speeds.read(measured, file.length())
            val tryGpu = when (config.processor) {
                Processor.CPU -> false
                Processor.GPU -> true
                Processor.AUTO -> !crashed && known?.cpuIsBetter != true
            }

            var gpuFailed = crashed && config.processor == Processor.AUTO
            var onGpu = tryGpu && try {
                attempt.writeText("${failedAttempts(file) + 1} ${file.name}")
                GpuShare.share(inPieces = true) // the queues that are made now have to be able to do it, also when it is switched on later
                val learned = File(cache, "${file.name}.costs")
                GpuShare.begin(learned)
                engine = start(file, Backend.GPU(), size, info)
                costs = learned
                true
            } catch (e: Exception) {
                if (config.processor == Processor.GPU) {
                    throw EngineException("The model does not run on the graphics processor: ${e.message}")
                }
                Log.w(TAG, "No GPU for ${file.name}", e)
                gpuFailed = true
                false
            } finally {
                attempt.delete()
            }
            if (onGpu && config.processor == Processor.AUTO && known == null) {
                try {
                    onGpu = !cpuIsBetter(file, measured, size, info, threads)
                } catch (e: CancellationException) {
                    release()
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "The GPU does not start again for ${file.name}", e)
                    release()
                    gpuFailed = true
                    onGpu = false
                }
            }
            if (!onGpu && engine == null) {
                ensureActive()
                engine = try {
                    start(file, Backend.CPU(threads), size, info)
                } catch (e: Exception) {
                    throw EngineException(e.message ?: "The model could not be loaded")
                }
            }
            contextSize = size
            try {
                ensureActive()
            } catch (e: CancellationException) {
                release()
                throw e
            }
            LoadedModel(
                description = file.name,
                contextSize = size,
                threads = if (onGpu) 0 else threads,
                thinkingLevels = info.thinkingLevels,
                backend = if (onGpu) "GPU" else "CPU",
                loadMillis = (System.nanoTime() - started) / 1_000_000,
                gpuFailed = gpuFailed,
                senses = info.senses,
                recommended = info.recommended,
            )
        }
    }

    /**
     * Some files are many times slower than others on the same graphics processor, and some of these processors are slow with all. So the
     * first load of a model measures this for a few seconds. Leaves the engine that is better.
     */
    private suspend fun cpuIsBetter(file: File, measured: File, size: Int, info: ModelHeader, threads: Int): Boolean {
        share()
        measure(checkNotNull(engine), LONGEST_MEASURING) // the first time, it is still learning what the work costs
        currentCoroutineContext().ensureActive()
        val started = System.nanoTime()
        val gpu = measure(checkNotNull(engine), LONGEST_MEASURING) ?: Speed(1.0, 0.1)
        val gpuMillis = (System.nanoTime() - started) / 1_000_000
        costs?.let(GpuShare::save)
        currentCoroutineContext().ensureActive()
        if (gpu.isGood) {
            Speeds(gpu, null).write(measured, file.length())
            return false
        }

        val before = cache.list().orEmpty().toSet()
        release()
        var cpu: Speed? = null
        try {
            engine = start(file, Backend.CPU(threads), size, info)
            cpu = measure(checkNotNull(engine), gpuMillis) // what takes longer has lost
        } catch (e: Exception) {
            Log.w(TAG, "No CPU for ${file.name}", e)
        }
        currentCoroutineContext().ensureActive()
        val speeds = Speeds(gpu, cpu)
        speeds.write(measured, file.length())
        Log.i(TAG, "${file.name}: $speeds")
        if (speeds.cpuIsBetter) return true
        release()
        prepared(file).filter { it.name !in before && it != measured }.forEach { it.delete() } // only the CPU needs these
        GpuShare.begin(File(cache, "${file.name}.costs"))
        engine = start(file, Backend.GPU(), size, info)
        costs = File(cache, "${file.name}.costs")
        return false
    }

    /** Null when it takes longer than [longestMillis]. */
    private fun measure(native: NativeEngine, longestMillis: Long): Speed? {
        val config = ConversationConfig(samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 1), maxOutputToken = 12)
        native.createConversation(config).use { conversation ->
            val timer = Timer("measuring", true)
            var late = false
            timer.schedule(longestMillis) {
                late = true
                try {
                    conversation.cancelProcess()
                } catch (_: IllegalStateException) {
                    // It has just been closed.
                }
            }
            try {
                conversation.sendMessage(Message.user(MEASURED_TEXT))
                val info = conversation.getBenchmarkInfo()
                val speed = Speed(info.lastPrefillTokensPerSecond, info.lastDecodeTokensPerSecond)
                return speed.takeIf { !late && it.read > 0 && it.write > 0 }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Not measured, late $late: ${e.message}")
                return null
            } finally {
                timer.cancel()
            }
        }
    }

    /** Nobody notices a slow screen that is off. */
    private fun share() = GpuShare.share(inPieces = Smoothness.wanted && power.isInteractive)

    private fun failedAttempts(file: File): Int {
        if (!attempt.exists()) return 0
        val (count, name) = attempt.readText().split(' ', limit = 2).takeIf { it.size == 2 } ?: return 0
        return if (name == file.name) count.toIntOrNull() ?: 0 else 0
    }

    private fun start(file: File, backend: Backend, size: Int, info: ModelHeader): NativeEngine {
        // Speculative decoding pays off on the graphics processor only.
        val drafts = GpuShare.drafts && info.hasDrafter && backend is Backend.GPU
        val native = NativeEngine(
            EngineConfig(
                modelPath = file.path,
                backend = backend,
                visionBackend = if (info.senses.vision) backend else null,
                audioBackend = if (info.senses.audio) Backend.CPU() else null,
                maxNumTokens = size,
                cacheDir = cache.path,
                speculativeDecodingConfig = SpeculativeDecodingConfig(
                    if (drafts) SpeculativeDecodingMode.ADAPTIVE else SpeculativeDecodingMode.OFF,
                ),
            ),
        )
        try {
            native.initialize()
            // The first conversation takes seconds to set up. Better here than before the first reply.
            native.createConversation().close()
        } catch (e: Exception) {
            native.close()
            throw e
        }
        return native
    }

    override fun generate(request: GenerationRequest): Flow<GenerationUpdate> = callbackFlow {
        val end = Any()
        var written = false
        val job = launch(dispatcher) {
            stopped = false
            ensureActive()
            reply(request)
            synchronized(end) { written = true }
            channel.close()
        }
        job.invokeOnCompletion { error -> if (error != null && error !is CancellationException) close(error) }
        // After its end, a stop would hit whatever the model writes next.
        awaitClose { synchronized(end) { if (!written && !job.isCompleted) stop() } }
    }.conflate()

    override suspend fun readAhead(request: GenerationRequest) = withContext(dispatcher) {
        val native = engine ?: return@withContext
        val wanted = ConversationSettings(request.sampling, request.thinking, request.maxTokens, request.tools, request.thoughtTokens)
        if (conversation != null && wanted == settings && history.isSame(request.messages)) return@withContext
        // Too long to be read whole. The reply decides what to leave out.
        if (request.messages.sumOf(::estimateTokens) > contextSize / 2) return@withContext
        closeConversation()
        share()
        try {
            conversation = create(native, request.messages, wanted, readNow = true)
            settings = wanted
            history = History(request.messages)
        } catch (e: Exception) {
            Log.w(TAG, "Nothing was read ahead", e)
            closeConversation()
        }
    }

    private suspend fun ProducerScope<GenerationUpdate>.reply(request: GenerationRequest) {
        val native = engine ?: throw EngineException("No model is loaded")
        val started = System.nanoTime()
        val toolTokens = request.tools.sumOf { it.name.length + it.description.length + it.parameters.length } / 3
        val room = contextSize - minOf(512, contextSize / 4) - toolTokens
        val wanted = ConversationSettings(request.sampling, request.thinking, request.maxTokens, request.tools, request.thoughtTokens)

        var messages = request.messages
        while (true) {
            val current = conversation
            val next = if (current != null && wanted == settings) history.nextIn(messages) else null
            val cached = if (next != null) checkNotNull(current).getTokenCount() else 0
            val goesOn = next != null && cached + next.sumOf(::estimateTokens) <= room + toolTokens // the tools are among those in the context
            if (!goesOn) {
                messages = fit(messages, room)
                closeConversation()
                conversation = create(native, messages.dropLast(lastTurn(messages).size), wanted)
                settings = wanted
            }
            val writer = ReplyWriter(
                started,
                cached = if (goesOn) cached else 0,
                newTokens = if (next != null && goesOn) next.sumOf(::estimateTokens) else messages.sumOf(::estimateTokens) + toolTokens,
                dropped = request.messages.size - messages.size,
            )
            try {
                write(checkNotNull(conversation), messages, request, writer)
                return
            } catch (e: CancellationException) {
                conversation?.let(writer::finish)
                closeConversation() // nobody knows how much of the reply it holds
                if (!stopped) throw e
                send(writer.update(StopReason.USER))
                return
            } catch (e: Exception) {
                closeConversation()
                if (stopped) {
                    send(writer.update(StopReason.USER))
                    return
                }
                val call = callInError(e.message.orEmpty())
                if (call != null && writer.calls.isEmpty()) {
                    writer.append(call)
                    send(writer.update(StopReason.END))
                    return
                }
                // Status 8 is "resource exhausted". This version has no better way to tell.
                val full = e.message.orEmpty().let { "Status Code: 8" in it || it.contains("exceed", ignoreCase = true) }
                val fewer = if (full && writer.isEmpty) withoutOldest(messages) else null
                messages = fewer ?: throw EngineException(e.message ?: "The model stopped working")
            }
        }
    }

    private suspend fun ProducerScope<GenerationUpdate>.write(
        conversation: Conversation, messages: List<PromptMessage>, request: GenerationRequest, writer: ReplyWriter,
    ) {
        send(writer.update())
        share()
        var lookedAt = System.nanoTime()
        val sampling = request.sampling
        val penalties = RepetitionPenaltyConfig(sampling.repeatPenalty.coerceAtLeast(1f), sampling.presencePenalty, sampling.frequencyPenalty)
            .takeIf { sampling.repeatPenalty > 1f || sampling.presencePenalty != 0f || sampling.frequencyPenalty != 0f }
        var reason = StopReason.END
        var cut = false
        conversation.sendMessageStream(
            lastTurn(messages).toNative().single(),
            repetitionPenaltyConfig = penalties,
            toolChoice = if (request.mustCallTool && request.tools.isNotEmpty()) ToolChoice.Required else null,
        ).collect { message ->
            if (cut) return@collect
            if (System.nanoTime() - lookedAt > 1_000_000_000) {
                share()
                lookedAt = System.nanoTime()
            }
            message.finishReason?.let { if (it == "max_tokens") reason = StopReason.CONTEXT_FULL }
            writer.add(message)
            if (request.stop.any { it.isNotEmpty() && it in writer.content }) {
                writer.cutAt(request.stop)
                cut = true
                conversation.cancelProcess()
            }
            send(writer.update())
        }
        writer.finish(conversation)
        costs?.let(GpuShare::save)
        if (request.maxTokens > 0 && writer.replyTokens >= request.maxTokens) reason = StopReason.LENGTH
        history = History(messages + PromptMessage(PromptMessage.Role.ASSISTANT, writer.content, toolCalls = writer.calls))
        send(writer.update(reason))
    }

    private fun create(native: NativeEngine, earlier: List<PromptMessage>, settings: ConversationSettings, readNow: Boolean = false): Conversation {
        val sampling = settings.sampling
        return native.createConversation(
            ConversationConfig(
                initialMessages = earlier.toNative(),
                tools = settings.tools.map { tool(DescribedTool(it)) },
                automaticToolCalling = false, // the app asks the user first
                prefillPrefaceOnInit = readNow,
                samplerConfig = SamplerConfig(
                    topK = if (sampling.topK > 0) sampling.topK else ALL_TOKENS,
                    topP = sampling.topP.toDouble(),
                    temperature = sampling.temperature.toDouble(),
                    seed = sampling.seed?.toInt() ?: Random.nextInt(1, Int.MAX_VALUE),
                ),
                channels = header?.undeclaredThoughts?.let { (open, close) -> listOf(Channel("thought", open, close)) },
                maxOutputToken = settings.maxTokens.takeIf { it > 0 },
                thinkingConfig = settings.thinking?.let { ThinkingConfig(it != ThinkingLevel.OFF, budget(it, contextSize, settings.thoughtTokens)) },
                extraContext = settings.thinking?.let { mapOf("enable_thinking" to (it != ThinkingLevel.OFF)) }.orEmpty(),
            ),
        )
    }

    override fun stop() {
        stopped = true
        try {
            conversation?.cancelProcess()
        } catch (_: IllegalStateException) {
            // It has just been closed.
        }
    }

    override suspend fun unload() {
        stop()
        withContext(dispatcher) { release() }
    }

    override suspend fun forget(file: File) = withContext(dispatcher) {
        prepared(file).forEach { it.delete() }
    }

    override fun preparedBytes(file: File): Long = prepared(file).sumOf { it.length() }

    /** LiteRT-LM starts the names of its files with the name of the model, followed by a dot or an underscore. */
    private fun prepared(file: File): List<File> =
        cache.listFiles().orEmpty().filter { it.name.startsWith(file.name + ".") || it.name.startsWith(file.name + "_") }

    private fun closeConversation() {
        val old = conversation
        conversation = null
        settings = null
        history = History(emptyList())
        old?.close()
    }

    private fun release() {
        closeConversation()
        engine?.close()
        engine = null
        costs = null
    }

    private fun usable(file: File): ModelHeader {
        val header = ModelHeader.read(file)
        if (header.needsAiChip) throw EngineException("This file was made for the AI chip of one processor. Choose the plain version of the model.")
        if (header.madeForBrowsers) throw EngineException("This file was made for web browsers. Choose the plain version of the model.")
        if (!header.writesText) throw EngineException("This model does not write text, so it cannot chat")
        return header
    }

    /** What a conversation cannot change once it exists. */
    private data class ConversationSettings(val sampling: Sampling, val thinking: ThinkingLevel?, val maxTokens: Int, val tools: List<ToolSpec>, val thoughtTokens: Int)

    private companion object {
        const val TAG = "LiteRtEngine"
        const val DEFAULT_THREADS = 4
        const val LONGEST_MEASURING = 20_000L
        val MEASURED_TEXT = "A river begins in the mountains, runs through a valley with small towns, and ends in the sea. ".repeat(5) + "Tell me more about it."

        /** LiteRT-LM has no "all"; beyond this many, a token is never likely. */
        const val ALL_TOKENS = 1000
    }
}

/**
 * The engine gives up when a model leaves out the quotation marks in the call of a tool, as in "set_timer{minutes:10,label:tea}", but its
 * error has the whole call. The app is less strict, so it gets the call as text.
 */
internal fun callInError(message: String): String? =
    if ("parse tool calls" !in message) null
    else Regex("<\\|tool_call>.*<tool_call\\|>", RegexOption.DOT_MATCHES_ALL).find(message)?.value
        ?: Regex("code block: (call:[^\\n]*\\})").find(message)?.let { "<|tool_call>${it.groupValues[1]}<tool_call|>" }

/** Collects the pieces of a reply. */
@OptIn(ExperimentalApi::class)
private class ReplyWriter(
    private val started: Long,
    private val cached: Int,
    /** A guess; the engine only tells afterwards. */
    private val newTokens: Int,
    dropped: Int,
) {
    private val text = StringBuilder()
    private val thoughts = StringBuilder()
    var calls = emptyList<ToolCall>()
        private set
    private var firstToken = 0L
    private var lastToken = 0L
    private var stats = GenerationStats(
        promptTokens = cached + newTokens, cachedTokens = cached, contextUsed = cached + newTokens, droppedMessages = dropped,
    )
    var replyTokens = 0
        private set

    val content get() = text.toString()
    val isEmpty get() = text.isEmpty() && thoughts.isEmpty() && calls.isEmpty()

    fun add(message: Message) {
        val piece = message.contents.toString()
        val thought = message.channels.values.joinToString("")
        calls = calls + message.toolCalls.map { ToolCall("call_${UUID.randomUUID()}", it.name, JSONObject(readable(it.arguments)).toString()) }
        if (piece.isEmpty() && thought.isEmpty() && message.toolCalls.isEmpty()) return
        text.append(piece)
        thoughts.append(thought)
        lastToken = System.nanoTime()
        if (firstToken == 0L) firstToken = lastToken
        replyTokens++
        val firstMillis = (firstToken - started) / 1_000_000
        stats = stats.copy(
            replyTokens = replyTokens,
            replyMillis = (lastToken - firstToken) / 1_000_000,
            firstTokenMillis = firstMillis,
            contextUsed = cached + newTokens + replyTokens,
        )
    }

    fun append(piece: String) {
        text.append(piece)
    }

    fun cutAt(stops: List<String>) {
        stops.filter { it.isNotEmpty() }.map { text.indexOf(it) }.filter { it >= 0 }.minOrNull()?.let(text::setLength)
    }

    /** Takes over what the engine has measured. */
    fun finish(conversation: Conversation) {
        val measured = try {
            conversation.getBenchmarkInfo()
        } catch (_: RuntimeException) {
            return // there is nothing to measure when it was stopped too early
        }
        replyTokens = maxOf(replyTokens, measured.lastDecodeTokenCount)
        val processed = measured.lastPrefillTokenCount
        stats = stats.copy(
            promptTokens = cached + processed,
            processedTokens = processed,
            promptMillis = if (measured.lastPrefillTokensPerSecond > 0) (processed / measured.lastPrefillTokensPerSecond * 1000).toLong() else 0,
            replyTokens = replyTokens,
            contextUsed = conversation.getTokenCount(),
        )
    }

    fun update(reason: StopReason? = null) = GenerationUpdate(content, thoughts.toString(), stats, reason, calls)
}

/** Only tells the model about a tool. LiteRT-LM never runs it. */
private class DescribedTool(private val spec: ToolSpec) : OpenApiTool {
    override fun getToolDescriptionJsonString(): String =
        JSONObject().put("name", spec.name).put("description", spec.description).put("parameters", JSONObject(spec.parameters)).toString()

    override fun execute(paramsJsonString: String): String = error("The app runs the tools")
}

/** LiteRT-LM takes the results of several calls in one message. */
private fun List<PromptMessage>.toNative(): List<Message> {
    val messages = mutableListOf<Message>()
    var rest = this
    while (rest.isNotEmpty()) {
        val results = rest.takeWhile { it.role == PromptMessage.Role.TOOL }
        if (results.isEmpty()) {
            messages += rest.first().toNative()
            rest = rest.drop(1)
        } else {
            messages += Message.tool(Contents.of(results.map { Content.ToolResponse(it.resultOf?.name.orEmpty(), it.content) }))
            rest = rest.drop(results.size)
        }
    }
    return messages
}

private fun PromptMessage.toNative(): Message = when (role) {
    PromptMessage.Role.SYSTEM -> Message.system(content)
    PromptMessage.Role.ASSISTANT -> if (toolCalls.isEmpty()) Message.model(content) else Message.model(
        if (content.isEmpty()) Contents.of(emptyList()) else Contents.of(content),
        toolCalls.map { NativeToolCall(it.name, JSONObject(it.arguments).toMap()) },
        emptyMap(),
    )
    PromptMessage.Role.TOOL -> Message.tool(Contents.of(Content.ToolResponse(resultOf?.name.orEmpty(), content)))
    PromptMessage.Role.USER -> Message.user(
        Contents.of(
            media.map { file ->
                if (file.extension.lowercase() in SOUND) Content.AudioFile(file.path) else Content.ImageFile(file.path)
            } + Content.Text(content),
        ),
    )
}

/** The numbers of a tool call come in a class of Gson. JSONObject does not know it, and would write null instead of them. */
internal fun readable(arguments: Map<String, Any?>): Map<String, Any?> = arguments.mapValues { readable(it.value) }

private fun readable(value: Any?): Any? = when (value) {
    is Map<*, *> -> value.entries.associate { it.key.toString() to readable(it.value) }
    is List<*> -> value.map(::readable)
    is Int, is Long, is Double -> value
    is Number -> value.toString().let { it.toLongOrNull() ?: it.toDouble() }
    else -> value
}

private fun JSONObject.toMap(): Map<String, Any?> = keys().asSequence().associateWith { plain(get(it)) }

private fun plain(value: Any?): Any? = when (value) {
    is JSONObject -> value.toMap()
    is JSONArray -> List(value.length()) { plain(value.get(it)) }
    JSONObject.NULL -> null
    else -> value
}

private val SOUND = setOf("wav", "mp3", "flac")

/** The most tokens for thinking, with room left for the answer; -1 for no limit. */
internal fun budget(level: ThinkingLevel, contextSize: Int, most: Int = 0): Int {
    val tokens = when (level) {
        ThinkingLevel.OFF -> return 0
        ThinkingLevel.MINIMAL -> 100
        ThinkingLevel.LOW -> 400
        ThinkingLevel.MEDIUM -> 1000
        ThinkingLevel.HIGH -> 2500
        ThinkingLevel.MAX -> if (most == 0) return -1 else most
    }
    return minOf(if (most == 0) tokens else minOf(tokens, most), contextSize / 2)
}

package com.localmind.app.remote

import kotlinx.serialization.json.doubleOrNull
import com.localmind.engine.RemoteStats
import com.localmind.engine.GenerationRequest
import com.localmind.engine.GenerationStats
import com.localmind.engine.GenerationUpdate
import com.localmind.engine.PromptMessage
import com.localmind.engine.StopReason
import com.localmind.engine.ToolCall
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.util.Base64

// The JSON of OpenAI's chat API, as most servers understand it.

/** [plain] leaves out everything that is not necessary. */
internal fun requestBody(model: String, request: GenerationRequest, plain: Boolean, dialect: Dialect = Dialect(), read: (File) -> ByteArray = File::readBytes, stream: Boolean = true): JsonObject = buildJsonObject {
    put("model", model)
    put("messages", JsonArray(request.messages.map { message(it, dialect, read) }))
    put("stream", stream)
    if (!plain) {
        if (stream) putJsonObject("stream_options") { put("include_usage", true) }
        put("temperature", request.sampling.temperature)
        put("top_p", request.sampling.topP)
        if (request.sampling.frequencyPenalty != 0f) put("frequency_penalty", request.sampling.frequencyPenalty)
        if (request.sampling.presencePenalty != 0f) put("presence_penalty", request.sampling.presencePenalty)
        request.sampling.seed?.let { put("seed", it) }
    }
    // The newest models of OpenAI only know the second name.
    if (request.maxTokens > 0) put(if (plain) "max_completion_tokens" else "max_tokens", request.maxTokens)
    if (request.stop.isNotEmpty()) put("stop", JsonArray(request.stop.take(4).map(::JsonPrimitive)))
    if (request.tools.isNotEmpty()) {
        putJsonArray("tools") {
            for (tool in request.tools) {
                add(
                    buildJsonObject {
                        put("type", "function")
                        putJsonObject("function") {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("parameters", Json.parseToJsonElement(tool.parameters))
                        }
                    },
                )
            }
        }
        put("tool_choice", if (request.mustCallTool && !plain) "required" else "auto")
    }
}

/** What some services want to have back that others do not know. */
internal class Dialect(
    /** DeepSeek and Moonshot want the thoughts that led to a call. */
    val thoughts: Boolean = false,
    /** What came with a call beside the usual, by its id. Gemini signs its calls and refuses them without. */
    val extras: (String) -> JsonElement? = { null },
)

private fun message(message: PromptMessage, dialect: Dialect, read: (File) -> ByteArray): JsonObject = buildJsonObject {
    put("role", message.role.name.lowercase())
    message.resultOf?.let { put("tool_call_id", it.id) }
    val images = message.media.filter { it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") }
    if (images.isEmpty()) {
        put("content", message.content)
    } else {
        putJsonArray("content") {
            for (image in images) add(imagePart(image, read))
            add(buildJsonObject {
                put("type", "text")
                put("text", message.content)
            })
        }
    }
    if (message.toolCalls.isNotEmpty()) {
        put("tool_calls", toolCalls(message.toolCalls, indexed = false, dialect.extras))
        if (dialect.thoughts) put("reasoning_content", message.thinking)
    }
}

private fun imagePart(file: File, read: (File) -> ByteArray): JsonObject = buildJsonObject {
    val type = if (file.extension.lowercase() == "jpg") "jpeg" else file.extension.lowercase()
    put("type", "image_url")
    putJsonObject("image_url") { put("url", "data:image/$type;base64," + Base64.getEncoder().encodeToString(read(file))) }
}

internal fun toolCalls(calls: List<ToolCall>, indexed: Boolean, extras: (String) -> JsonElement? = { null }): JsonArray = buildJsonArray {
    calls.forEachIndexed { index, call ->
        add(
            buildJsonObject {
                if (indexed) put("index", index)
                put("id", call.id.ifEmpty { "call_$index" })
                put("type", "function")
                putJsonObject("function") {
                    put("name", call.name)
                    put("arguments", call.arguments)
                }
                extras(call.id)?.let { put("extra_content", it) }
            },
        )
    }
}

/** Puts a reply together from its pieces, or takes a whole one. */
internal class RemoteReply(private val model: RemoteModel? = null) {
    private class Call(var id: String = "", var name: String = "", val arguments: StringBuilder = StringBuilder(), var extra: JsonElement? = null)

    private val content = StringBuilder()
    private val thinking = StringBuilder()
    private val calls = sortedMapOf<Int, Call>()
    private val started = System.nanoTime()
    private var firstToken = 0L
    private var pieces = 0
    private var promptTokens = 0
    private var replyTokens = 0
    private var cachedTokens = 0
    private var thinkingTokens = 0
    private var cost: Double? = null
    private var servedBy: String? = null
    private var limits: (String) -> Long? = { null }

    /** See [RemoteStats]. */
    var waitedMillis = 0L
    var pauseSeconds = 0L

    /** Every service has its own names for what is left of the limits of a key. */
    fun readLimits(header: (String) -> String?) {
        val found = buildMap {
            for ((what, names) in LIMITS) names.firstNotNullOfOrNull { header(it)?.trim()?.toDoubleOrNull()?.toLong() }?.let { put(what, it) }
        }
        limits = found::get
    }

    var stopReason = StopReason.END
        private set

    val isEmpty get() = pieces == 0

    fun add(json: JsonObject) {
        (json["usage"] as? JsonObject)?.let {
            promptTokens = it.int("prompt_tokens") ?: promptTokens
            replyTokens = it.int("completion_tokens") ?: replyTokens
            // The second name is that of DeepSeek.
            cachedTokens = (it["prompt_tokens_details"] as? JsonObject)?.int("cached_tokens") ?: it.int("prompt_cache_hit_tokens") ?: cachedTokens
            thinkingTokens = (it["completion_tokens_details"] as? JsonObject)?.int("reasoning_tokens") ?: thinkingTokens
            cost = (it["cost"] as? JsonPrimitive)?.doubleOrNull ?: cost
        }
        json.text("provider")?.let { servedBy = it }
        val choice = (json["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return
        if (choice.text("finish_reason") == "length") stopReason = StopReason.LENGTH
        val delta = (choice["delta"] ?: choice["message"]) as? JsonObject ?: return
        val text = delta.text("content").orEmpty()
        val thought = delta.text("reasoning_content") ?: delta.text("reasoning").orEmpty()
        content.append(text)
        thinking.append(thought)
        (delta["tool_calls"] as? JsonArray)?.forEachIndexed { position, element ->
            val part = element as? JsonObject ?: return@forEachIndexed
            val call = calls.getOrPut(part.int("index") ?: position, ::Call)
            part.text("id")?.let { call.id = it }
            part["extra_content"]?.let { call.extra = it }
            val function = part["function"] as? JsonObject ?: return@forEachIndexed
            function.text("name")?.let { call.name = it }
            when (val arguments = function["arguments"]) {
                is JsonPrimitive -> call.arguments.append(arguments.contentOrNull.orEmpty())
                is JsonObject -> call.arguments.append(arguments.toString())
                else -> Unit
            }
        }
        if (text.isNotEmpty() || thought.isNotEmpty() || calls.isNotEmpty()) {
            pieces++
            if (firstToken == 0L) firstToken = System.nanoTime()
        }
    }

    /** See [Dialect.extras]. */
    fun extras(): Map<String, JsonElement> = calls.values.mapNotNull { call -> call.extra?.let { call.id to it } }.toMap()

    fun update(reason: StopReason?): GenerationUpdate {
        var text = content.toString()
        var thoughts = thinking.toString()
        // Some servers leave the thoughts in the text.
        if (text.trimStart().startsWith("<think>")) {
            thoughts += text.substringAfter("<think>").substringBefore("</think>")
            text = text.substringAfter("</think>", "").trimStart()
        }
        val now = System.nanoTime()
        val waited = ((if (firstToken == 0L) now else firstToken) - started) / 1_000_000
        val tokens = if (replyTokens > 0) replyTokens else pieces // servers send about one token at a time
        val stats = GenerationStats(
            promptTokens = promptTokens, cachedTokens = cachedTokens, processedTokens = promptTokens - cachedTokens, promptMillis = waited, replyTokens = tokens,
            replyMillis = if (firstToken == 0L) 0 else (now - firstToken) / 1_000_000, firstTokenMillis = waited, contextUsed = promptTokens + tokens,
            remote = model?.let {
                val estimate = if (it.promptPrice != null && it.replyPrice != null && promptTokens > 0) promptTokens * it.promptPrice + tokens * it.replyPrice else null
                RemoteStats(
                    it.service, servedBy, thinkingTokens, cost ?: estimate, cost == null && estimate != null && estimate > 0, waitedMillis, pauseSeconds,
                    limits("requestsLeft"), limits("requestsLimit"), limits("tokensLeft"), limits("tokensLimit"),
                )
            },
        )
        val finished = if (reason == null) emptyList() else calls.values.filter { it.name.isNotEmpty() }.mapIndexed { i, call ->
            ToolCall(call.id.ifEmpty { "call_$i" }, call.name, call.arguments.toString().ifBlank { "{}" })
        }
        return GenerationUpdate(text, thoughts, stats, reason, finished)
    }
}

private val LIMITS = mapOf(
    "requestsLeft" to listOf("x-ratelimit-remaining-requests", "x-ratelimit-remaining-requests-day", "anthropic-ratelimit-requests-remaining", "x-ratelimit-remaining"),
    "requestsLimit" to listOf("x-ratelimit-limit-requests", "x-ratelimit-limit-requests-day", "anthropic-ratelimit-requests-limit", "x-ratelimit-limit"),
    "tokensLeft" to listOf("x-ratelimit-remaining-tokens", "x-ratelimit-remaining-tokens-minute", "anthropic-ratelimit-tokens-remaining"),
    "tokensLimit" to listOf("x-ratelimit-limit-tokens", "x-ratelimit-limit-tokens-minute", "anthropic-ratelimit-tokens-limit"),
)

internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
internal fun JsonElement?.asList(): List<JsonElement> = (this as? JsonArray).orEmpty()

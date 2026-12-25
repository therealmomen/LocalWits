package com.localmind.app.server

import com.localmind.app.remote.asList
import com.localmind.app.remote.int
import com.localmind.app.remote.text
import com.localmind.app.remote.toolCalls
import com.localmind.engine.GenerationRequest
import com.localmind.engine.GenerationUpdate
import com.localmind.engine.PromptMessage
import com.localmind.engine.Sampling
import com.localmind.engine.StopReason
import com.localmind.engine.ToolCall
import com.localmind.engine.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.util.Base64

internal fun errorJson(message: String): String =
    buildJsonObject { putJsonObject("error") { put("message", message); put("type", "invalid_request_error") } }.toString()

/** Turns a request of the chat API into one for an engine. Pictures are stored with [newFile]. Throws [BadRequest]. */
internal fun readChat(json: JsonObject, defaults: GenerationRequest, newFile: (extension: String) -> File): GenerationRequest {
    val calls = mutableMapOf<String, ToolCall>()
    val messages = json["messages"].asList().map { element ->
        val message = element as? JsonObject ?: throw BadRequest(400, "messages has to be a list of objects")
        val role = when (val name = message.text("role")) {
            "system", "developer" -> PromptMessage.Role.SYSTEM
            "user" -> PromptMessage.Role.USER
            "assistant" -> PromptMessage.Role.ASSISTANT
            "tool" -> PromptMessage.Role.TOOL
            else -> throw BadRequest(400, "The role $name is not known")
        }
        val media = mutableListOf<File>()
        val content = when (val value = message["content"]) {
            is JsonArray -> value.filterIsInstance<JsonObject>().mapNotNull { part ->
                when (part.text("type")) {
                    "text" -> part.text("text")
                    "image_url" -> null.also { media += picture((part["image_url"] as? JsonObject)?.text("url").orEmpty(), newFile) }
                    else -> throw BadRequest(400, "Parts of the type ${part.text("type")} are not supported")
                }
            }.joinToString("\n")
            is JsonPrimitive -> value.contentOrNull.orEmpty()
            else -> ""
        }
        val own = message["tool_calls"].asList().filterIsInstance<JsonObject>().map { call ->
            val function = call["function"] as? JsonObject ?: throw BadRequest(400, "A tool call has no function")
            ToolCall(call.text("id").orEmpty(), function.text("name").orEmpty(), function.text("arguments") ?: "{}").also { calls[it.id] = it }
        }
        PromptMessage(
            role, content, message.text("reasoning_content").orEmpty(), media, own,
            resultOf = if (role != PromptMessage.Role.TOOL) null else {
                calls[message.text("tool_call_id").orEmpty()] ?: throw BadRequest(400, "tool_call_id does not belong to a call")
            },
        )
    }
    if (messages.none { it.role != PromptMessage.Role.SYSTEM }) throw BadRequest(400, "There is no message to answer")

    val choice = json["tool_choice"]
    val wanted = ((choice as? JsonObject)?.get("function") as? JsonObject)?.text("name")
    val tools = if ((choice as? JsonPrimitive)?.contentOrNull == "none") emptyList() else json["tools"].asList().mapNotNull { (it as? JsonObject)?.get("function") as? JsonObject }
        .map { ToolSpec(it.text("name").orEmpty(), it.text("description").orEmpty(), (it["parameters"] ?: JsonObject(emptyMap())).toString()) }
        .filter { wanted == null || it.name == wanted }
    val base = defaults.sampling
    fun number(key: String) = (json[key] as? JsonPrimitive)?.floatOrNull
    return defaults.copy(
        messages = messages,
        sampling = Sampling(
            temperature = number("temperature") ?: base.temperature, topK = json.int("top_k") ?: base.topK, topP = number("top_p") ?: base.topP,
            minP = number("min_p") ?: base.minP, repeatPenalty = number("repeat_penalty") ?: base.repeatPenalty,
            frequencyPenalty = number("frequency_penalty") ?: base.frequencyPenalty, presencePenalty = number("presence_penalty") ?: base.presencePenalty,
            mirostat = base.mirostat, mirostatTau = base.mirostatTau, mirostatEta = base.mirostatEta,
            seed = (json["seed"] as? JsonPrimitive)?.longOrNull ?: base.seed,
        ),
        maxTokens = json.int("max_completion_tokens") ?: json.int("max_tokens") ?: defaults.maxTokens,
        stop = when (val stop = json["stop"]) {
            is JsonArray -> stop.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonPrimitive -> listOfNotNull(stop.contentOrNull)
            else -> defaults.stop
        },
        tools = tools,
        mustCallTool = tools.isNotEmpty() && (wanted != null || (choice as? JsonPrimitive)?.contentOrNull == "required"),
    )
}

private fun picture(url: String, newFile: (String) -> File): File {
    val match = Regex("^data:image/(png|jpe?g|webp);base64,").find(url) ?: throw BadRequest(400, "Pictures have to be data URLs with PNG or JPEG in base64")
    return try {
        newFile(match.groupValues[1].replace("jpeg", "jpg")).apply { writeBytes(Base64.getMimeDecoder().decode(url.substring(match.range.last + 1))) }
    } catch (_: IllegalArgumentException) {
        throw BadRequest(400, "The base64 of a picture is damaged")
    }
}

/** The pieces of a reply, for clients that want it while it is being written. */
internal class ChatStream(private val id: String, private val model: String, private val created: Long) {
    private var content = ""
    private var thinking = ""

    private fun piece(finish: String? = null, delta: JsonObject) = buildJsonObject {
        put("id", id)
        put("object", "chat.completion.chunk")
        put("created", created)
        put("model", model)
        putJsonArray("choices") {
            add(buildJsonObject {
                put("index", 0)
                put("delta", delta)
                put("finish_reason", JsonPrimitive(finish))
            })
        }
    }.toString()

    fun begin() = piece(delta = buildJsonObject { put("role", "assistant"); put("content", "") })

    /** What is new since the last update. Null when there is nothing. */
    fun next(update: GenerationUpdate): String? {
        // What was sent cannot be taken back, so a text that changed counts only from its new length on.
        val newText = update.content.drop(content.length)
        val newThought = update.thinking.drop(thinking.length)
        if (newText.isEmpty() && newThought.isEmpty()) return null
        if (newText.isNotEmpty()) content = update.content
        if (newThought.isNotEmpty()) thinking = update.thinking
        return piece(delta = buildJsonObject {
            if (newThought.isNotEmpty()) put("reasoning_content", newThought)
            if (newText.isNotEmpty()) put("content", newText)
        })
    }

    fun end(update: GenerationUpdate) = piece(finishReason(update), buildJsonObject { if (update.toolCalls.isNotEmpty()) put("tool_calls", toolCalls(update.toolCalls, indexed = true)) })

    fun usage(update: GenerationUpdate) = buildJsonObject {
        put("id", id)
        put("object", "chat.completion.chunk")
        put("created", created)
        put("model", model)
        putJsonArray("choices") {}
        put("usage", usageOf(update))
    }.toString()

    fun whole(update: GenerationUpdate) = buildJsonObject {
        put("id", id)
        put("object", "chat.completion")
        put("created", created)
        put("model", model)
        putJsonArray("choices") {
            add(buildJsonObject {
                put("index", 0)
                putJsonObject("message") {
                    put("role", "assistant")
                    put("content", update.content)
                    if (update.thinking.isNotEmpty()) put("reasoning_content", update.thinking)
                    if (update.toolCalls.isNotEmpty()) put("tool_calls", toolCalls(update.toolCalls, indexed = false))
                }
                put("finish_reason", finishReason(update))
            })
        }
        put("usage", usageOf(update))
    }.toString()

    private fun finishReason(update: GenerationUpdate) = when {
        update.toolCalls.isNotEmpty() -> "tool_calls"
        update.stopReason == StopReason.LENGTH || update.stopReason == StopReason.CONTEXT_FULL -> "length"
        else -> "stop"
    }

    private fun usageOf(update: GenerationUpdate) = buildJsonObject {
        put("prompt_tokens", update.stats.promptTokens)
        put("completion_tokens", update.stats.replyTokens)
        put("total_tokens", update.stats.promptTokens + update.stats.replyTokens)
    }
}

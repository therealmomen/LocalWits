package com.localmind.app.agent

import com.localmind.data.chat.AgentStep
import com.localmind.engine.PromptMessage
import com.localmind.engine.ToolSpec
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// Descriptions of tools can be longer than the whole context of a small model. Here they are made to fit.

/** How much of a tool the model gets to see. */
private enum class Detail(val description: Int, val argument: Int) {
    FULL(1_000, Int.MAX_VALUE),
    SHORT(300, 100),
    BRIEF(120, 0),

    /** Without the arguments that can be left out. */
    REQUIRED(120, 0),
}

/**
 * What the model is told about [tools] in at most [room] characters. Everything is shortened first; only when that is not
 * enough, tools are left out, those last that [conversation] is about.
 */
internal fun fitTools(tools: Map<String, AgentTool>, conversation: String, room: Int): List<ToolSpec> {
    val words = Regex("[\\p{L}\\p{N}]{4,}").findAll(conversation.lowercase()).map { it.value }.toSet()
    val importance = tools.mapValues { (name, tool) -> importance(name, tool, conversation, words) }

    var specs = emptyMap<String, ToolSpec>()
    for (detail in Detail.entries) {
        specs = tools.mapValues { (name, tool) -> tool.spec.copy(name = name).with(detail) }
        if (specs.values.sumOf(::size) <= room) return specs.values.toList()
    }
    var left = room
    val kept = specs.keys.sortedByDescending { importance.getValue(it) }.filter { name ->
        val size = size(specs.getValue(name))
        (size <= left).also { if (it) left -= size }
    }.toSet()
    // In their own order, so that the engine can use the context again.
    return specs.filterKeys { it in kept }.values.toList()
}

private fun importance(name: String, tool: AgentTool, conversation: String, words: Set<String>): Int {
    val server = tool.title.substringBefore(": ", "")
    val named = conversation.contains(name, ignoreCase = true) || server.isNotEmpty() && conversation.contains(server, ignoreCase = true)
    val about = "$name ${tool.title} ${tool.spec.description}".lowercase()
    // The user has added the servers, so their tools matter more than those that come with the app.
    // In a project, nothing works without these.
    return (if (tool.key.startsWith("code/")) 5_000 else 0) + (if (named) 1_000 else 0) + (if ('/' in tool.key) 3 else 0) + 2 * words.count { it in about }
}

private fun size(spec: ToolSpec) = spec.name.length + spec.description.length + spec.parameters.length

private fun ToolSpec.with(detail: Detail): ToolSpec {
    if (detail == Detail.FULL) return copy(description = shortText(description, detail.description))
    val schema = try {
        Json.parseToJsonElement(parameters) as? JsonObject
    } catch (_: SerializationException) {
        null
    } ?: return copy(description = shortText(description, detail.description))
    return copy(description = shortText(description, detail.description), parameters = shorter(schema, detail, top = true).toString())
}

private val schemaExtras = setOf("\$schema", "title", "default", "examples", "additionalProperties", "format")

private fun shorter(schema: JsonObject, detail: Detail, top: Boolean): JsonObject {
    val required = (schema["required"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    return JsonObject(
        buildMap {
            for ((key, value) in schema) {
                when {
                    key in schemaExtras -> Unit
                    key == "description" -> if (!top && detail.argument > 0) put(key, JsonPrimitive(shortText((value as? JsonPrimitive)?.contentOrNull.orEmpty(), detail.argument)))
                    // These names are arguments, not words of the schema.
                    key == "properties" && value is JsonObject -> put(
                        key, JsonObject(value.filterKeys { detail != Detail.REQUIRED || it in required }.mapValues { nested(it.value, detail) }),
                    )
                    else -> put(key, nested(value, detail))
                }
            }
        },
    )
}

private fun nested(value: JsonElement, detail: Detail): JsonElement = when (value) {
    is JsonObject -> shorter(value, detail, top = false)
    is JsonArray -> JsonArray(value.map { nested(it, detail) })
    else -> value
}

private fun shortText(text: String, limit: Int): String {
    if (text.length <= limit) return text
    // A whole sentence says more than half of the next one.
    val sentence = text.take(limit).lastIndexOf(". ")
    return if (sentence >= limit / 3) text.take(sentence + 1) else text.take(limit - 1).trimEnd() + "…"
}

/** The rounds with at most [room] characters of results in all. The newest matter most; of the others a start remains. */
internal fun List<AgentStep>.withRoom(room: Int): List<AgentStep> {
    var left = room
    return asReversed().map { step ->
        step.copy(
            calls = step.calls.asReversed().map { call ->
                val result = if (call.result.length <= left) call.result else call.result.take(left.coerceAtLeast(LEAST_RESULT)) + "\n[…]"
                left = (left - result.length).coerceAtLeast(0)
                call.copy(result = result)
            }.asReversed(),
        )
    }.asReversed()
}

private const val LEAST_RESULT = 150

/** Explains [tools] to a model whose template has no place for them. [callsInText] reads its answer. */
internal fun toolsAsText(tools: List<ToolSpec>, mustCallTool: Boolean): String = buildString {
    append("To use a tool, write nothing but one JSON object like this, and then stop:\n")
    append("""{"name": "name_of_the_tool", "arguments": {"argument": "value"}}""")
    append("\nYou get the result in the next message. Then answer the user in plain words.")
    if (mustCallTool) append(" Begin your reply with a tool.")
    append("\nThe tools:")
    for (tool in tools) append("\n- ${tool.name}: ${tool.description} Arguments: ${tool.parameters}")
}

/** The same messages without calls and results of tools, for a template that does not know them. */
internal fun List<PromptMessage>.withoutToolRoles(): List<PromptMessage> {
    val messages = mutableListOf<PromptMessage>()
    for (message in this) {
        when {
            message.role == PromptMessage.Role.TOOL -> {
                val text = "Result of ${message.resultOf?.name}:\n${message.content}"
                val last = messages.lastOrNull()
                // Templates want user and model to take turns.
                if (last?.role == PromptMessage.Role.USER) {
                    messages[messages.lastIndex] = last.copy(content = last.content + "\n\n" + text)
                } else {
                    messages += PromptMessage(PromptMessage.Role.USER, text)
                }
            }
            message.toolCalls.isNotEmpty() -> messages += message.copy(
                content = (listOf(message.content) + message.toolCalls.map { """{"name": "${it.name}", "arguments": ${it.arguments}}""" })
                    .filter { it.isNotBlank() }.joinToString("\n"),
                toolCalls = emptyList(),
            )
            else -> messages += message
        }
    }
    return messages
}

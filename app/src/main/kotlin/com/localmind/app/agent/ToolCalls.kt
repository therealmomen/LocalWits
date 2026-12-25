package com.localmind.app.agent

import com.localmind.engine.ToolCall
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.util.UUID

// Small models make small mistakes. What they clearly meant is repaired here; everything else goes back to them as an error.

@OptIn(ExperimentalSerializationApi::class)
private val lenient = Json {
    isLenient = true
    allowTrailingComma = true
    allowComments = true
}

/** Reads a JSON object that may have text around it, trailing commas, single quotes or missing brackets at its end. */
internal fun readObject(text: String): JsonObject? {
    val start = text.indexOf('{')
    if (start < 0) return if (text.isBlank()) JsonObject(emptyMap()) else null
    val body = closed(text.substring(start))
    // Read as they are, single quotes would become a part of the names.
    val attempts = if ('"' in body) listOf(body, body.replace('\'', '"')) else listOf(body.replace('\'', '"'))
    for (attempt in attempts) {
        val json = try {
            lenient.parseToJsonElement(attempt)
        } catch (_: SerializationException) {
            continue
        }
        if (json is JsonObject) return json
    }
    return null
}

/** The text up to the end of its first object, with brackets added that are missing at the end. */
private fun closed(text: String): String {
    val open = ArrayDeque<Char>()
    var inText = false
    var escaped = false
    text.forEachIndexed { i, c ->
        when {
            escaped -> escaped = false
            inText -> if (c == '\\') escaped = true else if (c == '"') inText = false
            c == '"' -> inText = true
            c == '{' -> open += '}'
            c == '[' -> open += ']'
            c == '}' || c == ']' -> {
                if (open.lastOrNull() == c) open.removeLast()
                if (open.isEmpty()) return text.substring(0, i + 1)
            }
        }
    }
    return text + (if (inText) "\"" else "") + open.reversed().joinToString("")
}

/** The tool that a model means, although it may have written its name a little differently. Never a guess between two. */
internal fun <T> findTool(name: String, tools: Map<String, T>): T? {
    tools[name]?.let { return it }
    fun simple(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    val wanted = simple(name.substringAfterLast('.').substringAfterLast(':'))
    return tools.entries.filter { simple(it.key) == wanted }.singleOrNull()?.value
}

/** Finds tool calls that a model wrote as plain text. Only calls of tools that exist count. */
internal fun callsInText(text: String, tools: Set<String>): List<ToolCall> {
    val calls = GEMMA_CALL.findAll(text).mapNotNull { mark ->
        val tool = findTool(mark.groupValues[1], tools.associateWith { it }) ?: return@mapNotNull null
        // Its texts stand between marks of their own, and may have quotation marks in them.
        val body = text.substring(mark.range.last).split(GEMMA_QUOTE).withIndex().joinToString("") { (i, part) -> if (i % 2 == 0) quoteBareTexts(part) else JsonPrimitive(part).toString() }
        ToolCall("call_${UUID.randomUUID()}", tool, readObject(body)?.toString() ?: return@mapNotNull null)
    }.toMutableList()
    if (calls.isNotEmpty()) return calls
    var from = 0
    while (true) {
        val start = text.indexOf('{', from).takeIf { it >= 0 } ?: break
        val part = closed(text.substring(start))
        from = start + part.length.coerceAtLeast(1)
        val json = readObject(part) ?: continue
        val function = json["function"] as? JsonObject
        val name = json.name("name") ?: json.name("tool") ?: json.name("function") ?: function?.name("name") ?: continue
        val tool = findTool(name, tools.associateWith { it }) ?: continue
        val arguments = sequenceOf("arguments", "parameters", "args", "input").firstNotNullOfOrNull { json[it] ?: function?.get(it) }
        calls += ToolCall("call_${UUID.randomUUID()}", tool, argumentText(arguments))
    }
    return calls
}

/** How Gemma 4 writes a call: `<|tool_call>call:add{a:1,b:<|"|>two<|"|>}<tool_call|>`. Some servers hand it over like this. */
private val GEMMA_CALL = Regex("(?:<\\|tool_call>\\s*|^\\s*)call:([\\w.-]+)\\s*\\{")
/** Sometimes it leaves out its marks around a text: `{minutes:10,label:buy milk, eggs}`. */
private fun quoteBareTexts(part: String) = BARE_TEXT.replace(part) { match ->
    val (before, value) = match.destructured
    if (value in setOf("true", "false", "null") || value.toDoubleOrNull() != null) match.value else before + JsonPrimitive(value)
}

private val BARE_TEXT = Regex("(:\\s*)([^\\s\"{}\\[\\],][^{}\\[\\]\"]*?)\\s*(?=,\\s*[A-Za-z_]\\w*\\s*:|\\})")
private const val GEMMA_QUOTE = "<|\"|>"

private fun JsonObject.name(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun argumentText(arguments: JsonElement?): String = when (arguments) {
    null, JsonNull -> "{}"
    is JsonPrimitive -> arguments.content // some models put the object into a string
    else -> arguments.toString()
}

/** Turns what the model wrote into what the schema asks for, or throws a [ToolException] that tells the model what to change. */
internal fun argumentsFor(schemaText: String, written: String): JsonObject {
    val schema = lenient.parseToJsonElement(schemaText) as? JsonObject ?: JsonObject(emptyMap())
    var arguments = readObject(written) ?: throw ToolException("The arguments are not valid JSON. Write them as a JSON object.")
    val properties = schema["properties"] as? JsonObject ?: JsonObject(emptyMap())
    val required = (schema["required"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    // {"arguments": {"seconds": 5}} instead of {"seconds": 5}
    val wrapped = arguments.entries.singleOrNull()?.takeIf { it.key !in properties && it.key.lowercase() in WRAPPERS }?.value
    (wrapped as? JsonObject ?: (wrapped as? JsonPrimitive)?.contentOrNull?.takeIf { '{' in it }?.let(::readObject))?.let { arguments = it }

    // A single value under another name can only be meant for the only argument there is.
    val only = required.singleOrNull()
    if (only != null && only !in arguments && arguments.size == 1 && properties.size == 1) {
        arguments = JsonObject(mapOf(only to arguments.values.first()))
    }
    val fitting = buildMap {
        for ((name, value) in arguments) {
            val property = properties[name] as? JsonObject
            if (value is JsonNull && name !in required) continue
            put(name, if (property == null) value else fit(name, value, property))
        }
    }
    val missing = required.filter { it !in fitting }
    if (missing.isNotEmpty()) throw ToolException("Missing arguments: ${missing.joinToString()}. ${signature(properties, required)}")
    return JsonObject(fitting)
}

private val WRAPPERS = setOf("arguments", "parameters", "args", "input", "params", "properties")

/** So that the next try can be a right one. */
private fun signature(properties: JsonObject, required: List<String>): String = "The tool takes: " + properties.entries.joinToString("; ") { (name, schema) ->
    val (type, description) = listOf("type", "description").map { ((schema as? JsonObject)?.get(it) as? JsonPrimitive)?.contentOrNull.orEmpty() }
    listOf(type, if (name in required) "" else "optional", description.take(80)).filter { it.isNotEmpty() }.joinToString(", ", "$name (", ")")
}

private fun fit(name: String, value: JsonElement, schema: JsonObject): JsonElement {
    val types = when (val type = schema["type"]) {
        is JsonPrimitive -> listOf(type.content)
        is JsonArray -> type.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        else -> emptyList()
    }
    val text = (value as? JsonPrimitive)?.contentOrNull
    val fitted = when {
        types.isEmpty() || value is JsonNull && "null" in types -> value
        "string" in types && value is JsonPrimitive -> JsonPrimitive(text)
        "integer" in types && text?.trim()?.toDoubleOrNull()?.let { it % 1.0 == 0.0 } == true -> JsonPrimitive(text.trim().toDouble().toLong())
        "number" in types && text?.trim()?.toDoubleOrNull() != null -> JsonPrimitive(text.trim().toDouble())
        "boolean" in types && text?.trim()?.lowercase() in listOf("true", "false") -> JsonPrimitive(text?.trim().equals("true", ignoreCase = true))
        "array" in types && value is JsonArray -> value
        "object" in types && value is JsonObject -> value
        "object" in types && text != null -> readObject(text)
        "array" in types && text != null -> parsedArray(text) ?: JsonArray(listOf(value))
        "array" in types -> JsonArray(listOf(value))
        "string" in types -> JsonPrimitive(value.toString())
        else -> null
    } ?: throw ToolException("The argument \"$name\" has to be of the type ${types.joinToString(" or ")}")

    val choices = (schema["enum"] as? JsonArray)?.filterIsInstance<JsonPrimitive>()
    if (choices.isNullOrEmpty() || fitted !is JsonPrimitive || fitted.booleanOrNull != null) return fitted
    return choices.find { it.content == fitted.content }
        ?: choices.singleOrNull { it.content.equals(fitted.content, ignoreCase = true) }
        ?: throw ToolException("The argument \"$name\" has to be one of: ${choices.joinToString { it.content }}")
}

private fun parsedArray(text: String): JsonArray? = try {
    if (text.trim().startsWith("[")) lenient.parseToJsonElement(text) as? JsonArray else null
} catch (_: SerializationException) {
    null
}

/** Shortens a long result, and tells the model that something is missing. */
internal fun shortened(text: String, limit: Int): String {
    if (text.length <= limit) return text
    val end = if (text[limit - 1].isHighSurrogate()) limit - 1 else limit
    return text.substring(0, end) + "\n[Cut off here: ${text.length - end} more characters]"
}

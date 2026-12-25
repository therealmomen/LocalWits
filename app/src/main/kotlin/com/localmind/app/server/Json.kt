package com.localmind.app.server

import com.localmind.engine.ToolCall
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
import kotlinx.serialization.json.putJsonObject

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

internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
internal fun JsonElement?.asList(): List<JsonElement> = (this as? JsonArray).orEmpty()

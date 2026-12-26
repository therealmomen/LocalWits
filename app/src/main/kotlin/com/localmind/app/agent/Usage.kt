package com.localmind.app.agent

import com.localmind.data.chat.ToolRecord
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal fun tavilyCredits(answer: JsonElement): String {
    fun of(part: String, used: String, limit: String): String? {
        val count = (answer[part][used] as? JsonPrimitive)?.contentOrNull?.takeIf { it != "null" } ?: return null
        val most = (answer[part][limit] as? JsonPrimitive)?.contentOrNull?.takeIf { it != "null" }
        return count + if (most == null) "" else " of $most"
    }
    val lines = listOfNotNull(
        of("account", "plan_usage", "plan_limit")?.let { "Plan: $it credits used" },
        of("key", "usage", "limit")?.let { "This key: $it" },
    )
    return if (lines.isEmpty()) "Tavily told no numbers" else "Tavily\n" + lines.joinToString("\n")
}

private val ENGINE = Regex("\\[Searched with (.+), \\d+ KB of internet]\\s*$")

/** How often each tool was called in a chat; searches are told apart by who answered. */
internal fun chatUsage(calls: List<ToolRecord>): String {
    if (calls.isEmpty()) return "No tools were used in this chat."
    val counted = calls.groupingBy { call ->
        ENGINE.find(call.result)?.let { "${call.title} (${it.groupValues[1]})" } ?: call.title
    }.eachCount()
    return "In this chat\n" + counted.entries.sortedByDescending { it.value }.joinToString("\n") { "${it.key}: ${it.value}" }
}

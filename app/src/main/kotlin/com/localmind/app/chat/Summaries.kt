package com.localmind.app.chat

import com.localmind.data.chat.Message
import com.localmind.data.chat.Role

// When a chat gets too long for the context, the engines leave out its oldest messages. So before that happens, the model
// summarizes them. The messages stay as they are for the user; only the model sees the summary in their place.

/**
 * How many of the first messages the summary has to replace, so that the rest fits well again; 0 when there is still room.
 * [tokens] and [isUser] are of the messages in their order, [fixed] is what instructions and tools take.
 */
internal fun messagesToSummarize(tokens: List<Int>, isUser: List<Boolean>, fixed: Int, contextSize: Int): Int {
    if (fixed + tokens.sum() <= contextSize * FULL_AT) return 0
    var left = contextSize * KEEP - fixed
    var first = tokens.size
    while (first > 0 && tokens[first - 1] <= left) left -= tokens[--first]
    // The rest begins with a message of the user, or models get confused. The last question always stays.
    while (first < tokens.size && !isUser[first]) first++
    return minOf(first, isUser.lastIndexOf(true).coerceAtLeast(0))
}

/** What the model reads for a summary, in parts of at most [room] tokens. */
internal fun transcript(messages: List<Message>, room: Int): List<String> {
    val parts = mutableListOf<StringBuilder>()
    var left = 0
    for (message in messages) {
        val files = if (message.attachments.isEmpty()) "" else " [with ${message.attachments.joinToString { it.name }}]"
        val tools = message.steps.flatMap { it.calls }.joinToString("") { "\n[${it.title}: ${it.result.take(300)}]" }
        if (message.content.isBlank() && tools.isEmpty()) continue
        var text = (if (message.role == Role.USER) "User$files: " else "Assistant: ") + message.content + tools
        // One long message must not push out all the others.
        while (estimateTokens(text) > room / 2) text = text.take(text.length * 3 / 4) + "…"
        val size = estimateTokens(text)
        if (size > left) {
            parts += StringBuilder()
            left = room
        }
        parts.last().append(text).append("\n\n")
        left -= size
    }
    return parts.map { it.toString().trim() }
}

internal const val SUMMARIZER = "You keep the memory of a long conversation. Write a summary that lets the conversation go on without its older messages. " +
    "Keep what the user wants and likes, decisions, facts, names, numbers, dates, addresses, results and what is still open. Leave out greetings and what is settled. " +
    "Write short sentences in the language of the user, and nothing but the summary."

/** Of the context; the reply and results of tools need the rest. */
private const val FULL_AT = 0.7
private const val KEEP = 0.4

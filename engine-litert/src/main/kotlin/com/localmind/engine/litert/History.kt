package com.localmind.engine.litert

import com.localmind.engine.PromptMessage

/** What a conversation holds, to find out whether a request goes on with it. */
internal data class History(val messages: List<PromptMessage>) {

    /** What is new when [request] is this conversation and one turn more; otherwise null. */
    fun nextIn(request: List<PromptMessage>): List<PromptMessage>? {
        val turn = lastTurn(request)
        if (request.size != messages.size + turn.size || turn.first().role == PromptMessage.Role.ASSISTANT) return null
        return turn.takeIf { messages.indices.all { i -> same(messages[i], request[i]) } }
    }

    /** Whether [request] has nothing more and nothing else. */
    fun isSame(request: List<PromptMessage>) = request.size == messages.size && messages.indices.all { i -> same(messages[i], request[i]) }

    // The app stores replies without the space around them, and thoughts do not matter for what comes next.
    private fun same(a: PromptMessage, b: PromptMessage) =
        a.role == b.role && sameText(a, b) && a.media == b.media &&
            a.toolCalls.map { it.name } == b.toolCalls.map { it.name }

    /** Facts from the memory stand in brackets behind the last question only. Having read them before is no reason to read all again. */
    private fun sameText(a: PromptMessage, b: PromptMessage) = a.content.trim() == b.content.trim() ||
        a.role == PromptMessage.Role.USER && a.content.endsWith(")") && a.content.startsWith(b.content + "\n\n(")
}

/** A message of the user, or the results of all tools that the model has called at once. */
internal fun lastTurn(messages: List<PromptMessage>): List<PromptMessage> =
    messages.takeLastWhile { it.role == PromptMessage.Role.TOOL }.ifEmpty { messages.takeLast(1) }

/**
 * Leaves out the oldest messages until the rest takes at most [room] tokens. The system message and the last message
 * always stay, and what follows the system message is always a message of the user.
 */
internal fun fit(messages: List<PromptMessage>, room: Int): List<PromptMessage> {
    var rest = messages
    while (rest.sumOf(::estimateTokens) > room) rest = withoutOldest(rest) ?: break
    return rest
}

/** Null when nothing can be left out. */
internal fun withoutOldest(messages: List<PromptMessage>): List<PromptMessage>? {
    val system = messages.takeWhile { it.role == PromptMessage.Role.SYSTEM }
    val rest = messages.drop(system.size)
    val next = rest.drop(1).indexOfFirst { it.role == PromptMessage.Role.USER }
    return if (next < 0) null else system + rest.drop(next + 1)
}

/**
 * LiteRT-LM cannot count tokens in advance. English has about four letters per token and other scripts fewer, so
 * this counts bytes, which guesses high.
 */
internal fun estimateTokens(message: PromptMessage): Int =
    (message.content.encodeToByteArray().size + message.toolCalls.sumOf { it.name.length + it.arguments.length }) / 3 + message.media.size * TOKENS_PER_FILE + TOKENS_PER_MESSAGE

private const val TOKENS_PER_FILE = 280
private const val TOKENS_PER_MESSAGE = 8

package com.localmind.data.chat

/** A message on screen, and its place among the versions of itself. */
data class ThreadMessage(val message: Message, val versionIds: List<Long>) {
    val version: Int get() = versionIds.indexOf(message.id)
}

/** The messages from the start of the conversation down to [leafId]. */
fun threadTo(leafId: Long?, messages: List<Message>): List<ThreadMessage> {
    val byId = messages.associateBy { it.id }
    val versions = messages.groupBy({ it.parentId }, { it.id })
    return generateSequence(byId[leafId]) { byId[it.parentId] }
        .map { ThreadMessage(it, versions.getValue(it.parentId)) }
        .toList()
        .asReversed()
}

/** The end of the newest thread that goes through [messageId]. */
fun newestLeafBelow(messageId: Long, messages: List<Message>): Long {
    val children = messages.groupBy({ it.parentId }, { it.id })
    return generateSequence(messageId) { children[it]?.max() }.last()
}

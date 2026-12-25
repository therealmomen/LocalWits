package com.localmind.app.chat

import com.localmind.data.chat.Message
import com.localmind.data.chat.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SummariesTest {
    private fun turns(count: Int) = List(count) { it % 2 == 0 }
    private fun message(role: Role, text: String) = Message(id = 1, conversationId = 1, role = role, content = text, createdAt = 0)

    @Test
    fun `a chat that fits is left alone`() = assertEquals(0, messagesToSummarize(List(9) { 100 }, turns(9), 1_000, 4_096))

    @Test
    fun `the older messages go, and the rest begins with the user`() {
        val tokens = List(21) { 200 }
        val first = messagesToSummarize(tokens, turns(21), 1_000, 4_096)
        assertTrue("$first", first in 14..18)
        assertEquals("a question comes first", 0, first % 2)
        assertTrue(1_000 + tokens.drop(first).sum() < 4_096 * 0.4)
    }

    @Test
    fun `the last question always stays`() {
        assertEquals(2, messagesToSummarize(listOf(500, 3_000, 3_000), turns(3), 500, 4_096))
        assertEquals("nothing older is there", 0, messagesToSummarize(listOf(9_000), turns(1), 500, 4_096))
        assertEquals(4, messagesToSummarize(listOf(900, 900, 900, 900, 50), turns(5), 5_000, 4_096))
    }

    @Test
    fun `long messages are cut for the summary, and nobody is left out`() {
        val parts = transcript(listOf(message(Role.USER, "word ".repeat(5_000)), message(Role.ASSISTANT, "My answer is 42."), message(Role.USER, "")), 500)
        val all = parts.joinToString("\n")
        assertTrue("User: word" in all && "Assistant: My answer is 42." in all && "…" in all)
        assertTrue(parts.all { estimateTokens(it) <= 520 })
    }
}

package com.localmind.engine.litert

import com.localmind.engine.PromptMessage
import com.localmind.engine.PromptMessage.Role
import com.localmind.engine.ToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryTest {
    private val system = PromptMessage(Role.SYSTEM, "Be brief.")
    private val question = PromptMessage(Role.USER, "Hi")
    private val answer = PromptMessage(Role.ASSISTANT, "Hello!")
    private val next = PromptMessage(Role.USER, "How are you?")

    @Test
    fun `a conversation goes on with one more message`() {
        val history = History(listOf(system, question, answer.copy(content = "Hello! \n")))
        assertEquals(listOf(next), history.nextIn(listOf(system, question, answer.copy(thinking = "Hm"), next)))
        assertNull("changed", history.nextIn(listOf(system, question.copy(content = "Hey"), answer, next)))
        assertNull("regenerated", history.nextIn(listOf(system, question)))
        assertNull("other instructions", history.nextIn(listOf(question, answer, next)))
    }

    @Test
    fun `facts behind an older question do not matter`() {
        val history = History(listOf(system, question.copy(content = "Hi\n\n(The user likes tea.)"), answer))
        assertEquals(listOf(next), history.nextIn(listOf(system, question, answer, next)))
        assertNull(history.nextIn(listOf(system, question.copy(content = "H"), answer, next)))
    }

    @Test
    fun `what was read ahead is not read again`() {
        val history = History(listOf(system, question, answer))
        assertEquals(true, history.isSame(listOf(system, question, answer)))
        assertEquals(false, history.isSame(listOf(system, question)))
        assertEquals(listOf(next), history.nextIn(listOf(system, question, answer, next)))
        assertEquals(listOf(question), History(listOf(system)).nextIn(listOf(system, question)))
    }

    @Test
    fun `a conversation goes on with the results of tools`() {
        val calls = listOf(ToolCall("1", "clock", "{}"), ToolCall("2", "weather", "{}"))
        val asking = PromptMessage(Role.ASSISTANT, "", toolCalls = calls)
        val results = calls.map { PromptMessage(Role.TOOL, "result", resultOf = it) }
        val history = History(listOf(question, asking))
        assertEquals(results, history.nextIn(listOf(question, asking) + results))
        assertNull("another call", history.nextIn(listOf(question, asking.copy(toolCalls = calls.take(1))) + results))
        assertNull("an answer is not a turn", history.nextIn(listOf(question, asking, answer)))
    }

    @Test
    fun `the oldest messages make room and the user always comes first`() {
        val long = "word ".repeat(100)
        val messages = listOf(system, question.copy(content = long), answer.copy(content = long), question.copy(content = long), answer, next)
        assertEquals(messages, fit(messages, 10_000))
        assertEquals(listOf(system) + messages.drop(3), fit(messages, 300))
        assertEquals(listOf(system, next), fit(messages, 40))
        assertEquals("the last message stays", listOf(system, next), fit(messages, 1))
    }
}

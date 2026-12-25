package com.localmind.app.chat

import com.localmind.app.ui.chat.Command
import com.localmind.app.ui.chat.Suggestion
import com.localmind.app.ui.chat.commandIn
import com.localmind.app.ui.chat.suggestionsFor
import com.localmind.engine.EngineException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubAgentsTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `every agent gets its task and one failure does not stop the others`() = runBlocking {
        val seen = mutableListOf<List<SubAgent>>()
        val tool = subAgentsTool("Sub-agents", 2_000, { seen += it }) { number, task, _ -> if (number == 2) throw EngineException("no memory") else "$task: ok" }
        val text = tool.run(json("""{"tasks":["Tea","Coffee","Milk"]}""")).text
        assertTrue(text, "Tea: ok" in text && "Failed: no memory" in text && "Milk: ok" in text)
        assertEquals(listOf(SubAgent.State.DONE, SubAgent.State.FAILED, SubAgent.State.DONE), seen.last().map { it.state })
    }

    @Test
    fun `tasks can be written in several ways`() {
        assertEquals(listOf("Tea", "Coffee"), tasksIn(json("""{"tasks":["1. Tea\n2. Coffee"]}""")))
        assertEquals(listOf("Tea"), tasksIn(json("""{"tasks":[{"task":"Tea"}]}""")))
        assertEquals(5, tasksIn(json("""{"tasks":["1a","2a","3a","4a","5a","6a","7a"]}""")).size)
    }

    @Test
    fun `a slash offers commands and skills`() {
        val all = Command.entries.map { Suggestion(it.word, "", it) } + Suggestion("make-a-map", "", null)
        assertEquals(all, suggestionsFor("/", all))
        assertEquals(listOf("model", "compact", "make-a-map").toSet(), suggestionsFor("/m", all).map { it.word }.toSet() intersect setOf("model", "compact", "make-a-map"))
        assertEquals("model", suggestionsFor("/mo", all).first().word)
        assertTrue(suggestionsFor("/btw what", all).isEmpty())
        assertEquals("what is it?", commandIn("/BTW what is it?", all)?.second)
        assertNull(commandIn("/etc/hosts is a file", all))
    }
}

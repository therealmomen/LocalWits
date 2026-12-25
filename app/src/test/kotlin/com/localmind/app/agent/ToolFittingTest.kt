package com.localmind.app.agent

import com.localmind.data.chat.AgentStep
import com.localmind.data.chat.ToolRecord
import com.localmind.engine.PromptMessage
import com.localmind.engine.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolFittingTest {
    private class Remote(name: String, server: String, description: String, schema: String) : AgentTool {
        override val key = "id/$name"
        override val title = "$server: $name"
        override val spec = ToolSpec(name, description, schema)
        override suspend fun run(arguments: JsonObject) = ToolOutput("")
    }

    private fun schema(options: Int) = """{"type":"object","properties":{"query":{"type":"string","title":"Query","description":"${"What to look for. ".repeat(20)}"},""" +
        (1..options).joinToString(",") { """"option$it":{"type":"string","default":"x","description":"${"Long words. ".repeat(20)}"}""" } + """},"required":["query"]}"""

    private val own = (1..14).map { BuiltInTool("own_$it", "Own $it", "Does something with number $it.", parameters(Triple("text", "string", "A text"))) { "" } }
    private val remote = listOf("tavily_search", "tavily_extract", "tavily_crawl", "tavily_map", "tavily_research")
        .map { Remote(it, "Tavily", "Looks at the web. ".repeat(50), schema(12)) }
    private val all = named(own + remote)

    private fun size(specs: List<ToolSpec>) = specs.sumOf { it.name.length + it.description.length + it.parameters.length }

    @Test
    fun `nothing changes when there is room`() {
        assertEquals(own.map { it.spec }, fitTools(named(own), "", 100_000))
    }

    @Test
    fun `large servers fit a small context with all of their tools`() {
        val specs = fitTools(all, "Hello", 4_096)
        assertTrue("${size(specs)}", size(specs) <= 4_096)
        assertTrue(specs.map { it.name }.containsAll(remote.map { it.spec.name }))
        assertTrue("arguments stay", specs.filter { it.name.startsWith("tavily") }.all { "\"query\"" in it.parameters && "\"required\":[\"query\"]" in it.parameters })
        specs.forEach { Json.parseToJsonElement(it.parameters) }
    }

    @Test
    fun `what the user names is the last to go`() {
        val specs = fitTools(all, "Search using tavily_search about displays", 400)
        assertTrue(size(specs) <= 400)
        assertTrue("tavily_search" in specs.map { it.name })
        assertTrue("own_7" in fitTools(all, "use own_7", 200).map { it.name })
    }

    @Test
    fun `an argument may be called like a word of the schema`() {
        val tool = Remote("t", "S", "", """{"type":"object","title":"T","properties":{"title":{"type":"string","description":"${"d".repeat(500)}"}},"required":["title"]}""")
        assertEquals("""{"type":"object","properties":{"title":{"type":"string"}},"required":["title"]}""", fitTools(named(listOf(tool)), "", 90).single().parameters)
    }

    @Test
    fun `old results make room for new ones`() {
        fun step(text: String) = AgentStep("", "", listOf(ToolRecord("1", "t", "T", "{}", ToolRecord.State.DONE, text)))
        val steps = listOf(step("a".repeat(3_000)), step("b".repeat(3_000))).withRoom(3_200)
        assertEquals("b".repeat(3_000), steps[1].calls.single().result)
        assertTrue(steps[0].calls.single().result.length < 220)
    }

    @Test
    fun `models without a place for tools get them as text`() {
        val text = toolsAsText(listOf(own[0].spec), mustCallTool = false)
        assertTrue(text, "own_1" in text)
        val steps = listOf(AgentStep("Let me see.", "", listOf(ToolRecord("1", "own_1", "Own", """{"text":"a"}""", ToolRecord.State.DONE, "yes"), ToolRecord("2", "own_2", "Own", "{}", ToolRecord.State.DONE, "no"))))
        val messages = (listOf(PromptMessage(PromptMessage.Role.USER, "Hi")) + steps.toPrompt()).withoutToolRoles()
        assertEquals(listOf(PromptMessage.Role.USER, PromptMessage.Role.ASSISTANT, PromptMessage.Role.USER), messages.map { it.role })
        assertEquals(listOf("own_1", "own_2"), callsInText(messages[1].content, setOf("own_1", "own_2")).map { it.name })
        assertTrue("yes" in messages[2].content && "no" in messages[2].content)
        assertFalse(messages.any { it.toolCalls.isNotEmpty() })
    }
}

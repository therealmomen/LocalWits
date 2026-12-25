package com.localmind.app.agent

import com.localmind.data.chat.AgentStep
import com.localmind.data.chat.ToolRecord
import com.localmind.engine.ToolSpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolChoiceTest {
    private val own = listOf(
        "get_time", "calculate", "get_phone_status", "web_search", "read_web_page", "list_apps", "open_app", "open_link", "set_alarm", "set_timer", "copy_text",
        "remember", "forget", "search_my_data", "start_goal", "fix_localwits", "load_skill", "run_js", "run_intent", "run_agents", "run_shell", "tap_screen",
    ).map { BuiltInTool(it, it, "Does $it.") { "" } }

    private class Remote(name: String, server: String, override val stepsBack: Boolean = false) : AgentTool {
        override val key = "id/$name"
        override val title = "$server: $name"
        override val spec = ToolSpec(name, "Does $name", NO_PARAMETERS)
        override suspend fun run(arguments: JsonObject) = ToolOutput("")
    }

    private fun shown(text: String, more: List<AgentTool> = emptyList(), used: Set<String> = emptySet()) = ToolChoice(named(own + more), text, 8_000, used).specs().map { it.name }

    @Test
    fun `the tools fit the request`() {
        for ((text, tool) in listOf(
            "Wake me at 7:30 tomorrow" to "set_alarm", "I need to be up by 6 am" to "set_alarm", "Set a timer for 10 minutes" to "set_timer", "Open the calculator app" to "open_app",
            "How full is my battery?" to "get_phone_status", "Remember that I like tea" to "remember", "What did I write about the trip?" to "search_my_data",
            "Every morning, tell me the news" to "start_goal", "Write an email to my boss" to "run_intent", "Copy that" to "copy_text", "Tap the button on the screen" to "tap_screen",
            "اضبط منبه الساعة ٦ الصبح" to "set_alarm", "افتح الحاسبة" to "open_app", "كم نسبة البطارية؟" to "get_phone_status", "تذكر أني نباتي" to "remember", "أرسل رسالة إلى أحمد" to "run_intent",
        )) {
            val names = shown(text)
            assertTrue("$text: $names", tool in names)
            assertTrue("$text: ${names.size}", names.size <= 14)
            assertTrue(MORE_TOOLS in names)
        }
        assertFalse("set_alarm" in shown("What is the capital of Australia?"))
    }

    @Test
    fun `spoken questions have the same few tools`() = runBlocking {
        fun spoken(text: String) = ToolChoice(named(own + Remote("notes", "Notion")), text, 8_000, spoken = true)
        val before = spoken("").specs()
        assertEquals(listOf("get_time", "web_search", MORE_TOOLS), before.map { it.name })
        for (text in listOf("What is the capital of France?", "Tell me a short story about my cat", "Wie geht es dir?", "ما هي عاصمة فرنسا؟")) assertEquals(text, before, spoken(text).specs())
        assertTrue("set_timer" in spoken("Set a timer for ten minutes").specs().map { it.name })
        assertTrue("remember" in spoken("Remember that I like tea").specs().map { it.name })
        val choice = spoken("Hello")
        choice.tools.getValue(MORE_TOOLS).run(kotlinx.serialization.json.buildJsonObject { put("names", kotlinx.serialization.json.JsonPrimitive("set an alarm")) })
        assertTrue("set_alarm" in choice.specs().map { it.name })
    }

    @Test
    fun `what is read before a talk stays small`() {
        // Some 4 letters are a token. The conversation needs the room.
        val length = (com.localmind.app.chat.LIVE_TALK + FACTS).length
        assertTrue("$length", length < 650)
    }

    @Test
    fun `an answer after failed searches says that it is not checked`() {
        fun search(state: ToolRecord.State) = AgentStep("", "", listOf(ToolRecord("1", AppTools.WEB_SEARCH, "", "{}", state)))
        val failed = search(ToolRecord.State.FAILED)
        val done = search(ToolRecord.State.DONE)
        assertTrue(withDoubt("Germany won.", listOf(failed)).endsWith("so it may be wrong."))
        assertTrue(withDoubt("Germany won.", listOf(search(ToolRecord.State.DENIED))).endsWith("so it may be wrong."))
        assertTrue(withDoubt("فازت ألمانيا.", listOf(failed)).endsWith("خاطئًا."))
        assertEquals("Paris.", withDoubt("Paris.", listOf(failed, done)))
        assertEquals("Hello.", withDoubt("Hello.", emptyList()))
        assertEquals("", withDoubt("", listOf(failed)))
    }

    @Test
    fun `in other languages nothing is left out`() {
        assertEquals(own.size, shown("Stell bitte einen Wecker auf sieben Uhr morgen früh").size)
    }

    @Test
    fun `tools only become more within a chat`() {
        val first = shown("How full is my battery?")
        assertTrue(shown("How full is my battery?\nSet an alarm for 6").containsAll(first))
        assertTrue("copy_text" in shown("Hello, how are you?", used = setOf("copy_text")))
    }

    @Test
    fun `the model can ask for more, and call what it was not told about`() = runBlocking {
        val choice = ToolChoice(named(own), "What is the capital of Australia?", 8_000)
        assertFalse("copy_text" in choice.specs().map { it.name })
        assertTrue("set_alarm" in choice.tools)
        choice.tools.getValue(MORE_TOOLS).run(checkNotNull(readObject("""{"names":"copy_text"}""")))
        assertTrue("copy_text" in choice.specs().map { it.name })
        choice.called("load_skill")
        assertTrue("run_js" in choice.specs().map { it.name })
    }

    @Test
    fun `tools of the user's servers are there, but only one web search`() {
        val notes = Remote("add_note", "Notes")
        val tavily = listOf(Remote("tavily_search", "Tavily", stepsBack = true), Remote("tavily_research", "Tavily", stepsBack = true))
        val names = shown("What is the price of the phone?", tavily + notes)
        assertTrue("add_note" in names)
        assertFalse(names.any { "tavily" in it })
        assertTrue("tavily_search" in shown("Search with Tavily for the price", tavily))
        assertEquals(listOf("tavily_research"), shown("Do deep research about the price", tavily).filter { "tavily" in it })
        val many = (1..30).map { Remote("thing_$it", "Things") } + Remote("play_music", "Player")
        assertTrue(shown("Please play some music for me", many).let { "play_music" in it && "thing_3" !in it })
    }

    @Test
    fun `the state of this phone is no answer about another one`() {
        val status = "get_phone_status"
        val all = named(own + if (own.any { it.spec.name == status }) emptyList() else listOf(BuiltInTool(status, status, "") { "" }))
        fun has(text: String) = status in fitting(all, text)
        assertTrue(has("How full is my battery?"))
        assertTrue(has("How much storage is left?"))
        assertTrue(has("Is the battery of my Redmi hot?"))
        assertFalse(has("How large is the battery of the Galaxy S26?"))
    }

    @Test
    fun `everything is shown when the user wants it`() {
        val choice = ToolChoice(named(own), "Hello", 8_000, choose = false)
        assertNull(choice.tools[MORE_TOOLS])
        assertEquals(own.size, choice.specs().size)
    }
}

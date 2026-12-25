package com.localmind.app.agent

import com.localmind.data.chat.AgentStep
import com.localmind.data.chat.ToolRecord.State
import com.localmind.engine.GenerationStats
import com.localmind.engine.GenerationUpdate
import com.localmind.engine.PromptMessage
import com.localmind.engine.StopReason
import com.localmind.engine.ToolCall
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunTest {
    private var steps = emptyList<AgentStep>()
    private val offered = mutableListOf<Int>()
    private val asked = mutableListOf<String>()
    private lateinit var run: AgentRun

    private val add = BuiltInTool("add", "Add", "", parameters(Triple("a", "integer", ""), Triple("b", "integer", "")), harmless = true) {
        "${checkNotNull(it.number("a")) + checkNotNull(it.number("b"))}"
    }
    private val wipe = BuiltInTool("wipe", "Wipe", "") { "wiped" }
    private var alarms = 0
    private val alarm = BuiltInTool("set_alarm", "Set an alarm", "", harmless = true, once = true) { "Alarm ${++alarms}" }
    private val wait = BuiltInTool("wait", "Wait", "", harmless = true) { run.stop(); awaitCancellation() }

    private val skill = BuiltInTool("load_skill", "Load a skill", "", parameters(Triple("skill", "string", "")), harmless = true) { throw ToolException("There is no skill") }

    private fun says(text: String, vararg calls: Pair<String, String>, reason: StopReason = StopReason.END) =
        GenerationUpdate(text, "", GenerationStats(), reason, calls.mapIndexed { i, (name, arguments) -> ToolCall("$text$i", name, arguments) })

    /** Plays a model that gives these replies, one after the other. */
    private fun play(vararg replies: GenerationUpdate, maxSteps: Int = 0, allow: Boolean = false): GenerationUpdate = runBlocking {
        val left = ArrayDeque(replies.toList())
        run = AgentRun(
            listOf(add, wipe, wait, alarm, skill).associateBy { it.spec.name }, maxSteps, mustUseTool = false, resultLimit = 1_000,
            mayRunAtOnce = { tool, _ -> tool.harmless },
            approve = { record, _ -> asked += record.name; allow },
            generate = { _, specs, _ -> offered += specs.size; left.removeFirst() },
            onSteps = { steps = it },
        )
        run.run()
    }

    @Test
    fun `calls tools until there is an answer`() {
        val answer = play(says("Let me add.", "add" to """{"a":1,"b":2}""", "ADD" to """{"a":"3","b":4}"""), says("3 and 7"))
        assertEquals("3 and 7", answer.content)
        assertEquals(listOf("3", "7"), steps.single().calls.map { it.result })
        assertEquals("the real name is kept", listOf("add", "add"), steps.single().calls.map { it.name })
        val prompt = steps.toPrompt()
        assertEquals(listOf(PromptMessage.Role.ASSISTANT, PromptMessage.Role.TOOL, PromptMessage.Role.TOOL), prompt.map { it.role })
        assertEquals(prompt[0].toolCalls[1], prompt[2].resultOf)
    }

    @Test
    fun `mistakes come back as errors that help`() {
        play(says("", "subtract" to "{}", "add" to """{"a":1}"""), says("Sorry"), says("It did not work"))
        val (unknown, incomplete) = steps.single().calls
        assertEquals(State.FAILED, unknown.state)
        assertTrue(unknown.result, "add, wipe" in unknown.result)
        assertTrue(incomplete.result, "b" in incomplete.result)
    }

    @Test
    fun `a tool that is loaded like a skill is pointed out`() {
        play(says("", "load_skill" to """{"skill":"add"}""", "load_skill" to """{"skill":"poetry"}""", "load_skill" to "{}"), says("Sorry"), says("It did not work"))
        val (tool, unknown, empty) = steps.single().calls
        assertTrue(tool.result, "Call add directly" in tool.result)
        assertTrue(unknown.result, "There is no skill" in unknown.result)
        assertEquals(State.FAILED, empty.state)
    }

    @Test
    fun `the user decides about tools that are not harmless`() {
        play(says("", "wipe" to "{}"), says("Fine"))
        assertEquals(State.DENIED, steps.single().calls.single().state)
        play(says("", "wipe" to "{}"), says("Fine"), allow = true)
        assertEquals("wiped", steps.single().calls.single().result)
        assertEquals(listOf("wipe", "wipe"), asked)
    }

    @Test
    fun `the last round has no tools`() {
        play(says("a", "add" to """{"a":1,"b":1}"""), says("b", "add" to """{"a":2,"b":1}"""), says("Done", "add" to "{}"), maxSteps = 2)
        assertEquals(listOf(5, 5, 0), offered)
        assertEquals(2, steps.size)
    }

    @Test
    fun `the same call does not go on forever`() {
        val again = "add" to """{"a":1,"b":1}"""
        play(says("a", again), says("b", again), says("c", again), says("Done"))
        assertEquals(listOf(State.DONE, State.DONE, State.FAILED), steps.map { it.calls.single().state })
    }

    @Test
    fun `does not claim what it has not done`() {
        val answer = play(says("I've set an alarm for 7:00."), says("", "set_alarm" to "{}"), says("Your alarm is set."))
        assertEquals("Your alarm is set.", answer.content)
        assertEquals("only the tools for it were offered", 1, offered[1])
        assertEquals(1, alarms)
        assertEquals("a birthday wish is no claim", "I have written a wish: Happy birthday!", play(says("I have written a wish: Happy birthday!")).content)
    }

    @Test
    fun `looks before it says that it cannot`() {
        val tools = listOf("web_search", SEARCH_MY_DATA, "set_alarm", "add_event", "find_contact").map { BuiltInTool(it, it, "") { "" } }.associateBy { it.spec.name }
        fun missed(answer: String) = missedTools(answer, tools.values.map { it.spec }, tools).map { it.name }
        val reading = listOf("web_search", SEARCH_MY_DATA, "find_contact")
        assertEquals(reading, missed("I do not have access to your past conversations, so I don't know which restaurant you mean."))
        assertEquals(reading, missed("I can search your data for that. What words should I use?"))
        assertEquals(reading, missed("ليس لدي إمكانية الوصول إلى هذه المعلومات."))
        assertEquals(reading, missed("I need to find Sara's phone number first. Can you tell me any contact information you have for her?"))
        assertEquals(listOf("set_alarm"), missed("The alarm has been set for 7:30."))
        assertEquals(listOf("add_event"), missed("What is the exact date for tomorrow? Also, I need a title."))
        assertEquals(emptyList<String>(), missed("Canberra is the capital of Australia."))
        assertEquals(emptyList<String>(), missed("To undo a commit, use git reset. You can check the log before."))
    }

    @Test
    fun `knows the language by its letters`() {
        assertEquals("Arabic", languageOf("ما هو سعر iPhone اليوم؟"))
        assertEquals(null, languageOf("What does مرحبا mean in English?"))
        assertEquals("Russian", languageOf("Какая погода?"))
        assertEquals(null, languageOf("42"))
    }

    @Test
    fun `does not give up after the first error, but only once`() {
        val answer = play(says("", "add" to "{}"), says("Sorry, I can't."), says("", "add" to """{"a":1,"b":2}"""), says("3"))
        assertEquals("3", answer.content)
        assertEquals("No way", play(says("", "add" to "{}"), says("Sorry."), says("", "add" to "{}"), says("No way")).content)
    }

    @Test
    fun `what is only announced is done`() {
        val answer = play(says("", "add" to """{"a":1,"b":2}"""), says("The sum is 3. I will now set the alarm."), says("", "set_alarm" to "{}"), says("The alarm is set."))
        assertEquals("The alarm is set.", answer.content)
        assertEquals(1, alarms)
        assertEquals("only once", "I'll now add them.", play(says("", "add" to """{"a":1,"b":2}"""), says("I'll add them."), says("I'll now add them.")).content)
    }

    @Test
    fun `an alarm is not set twice`() {
        play(says("", "set_alarm" to "{}"), says("", "set_alarm" to "{}"), says("Done"))
        assertEquals(1, alarms)
        assertEquals(listOf(State.DONE, State.DONE), steps.map { it.calls.single().state })
        assertTrue("already done" in steps[1].calls.single().result)
    }

    @Test
    fun `the user always hears what came out of it`() {
        assertEquals("The alarm is set.", play(says("", "set_alarm" to "{}"), says(""), says("The alarm is set.")).content)
        assertFalse("the note is not kept", "not done yet" in steps.single().calls.single().result)
        assertEquals("Set an alarm: Alarm 2", play(says("", "set_alarm" to "{}"), says(""), says("")).content)
        assertEquals("without tools, nothing changes", "", play(says("")).content)
    }

    @Test
    fun `calls written as text count, and incomplete ones do not`() {
        val answer = play(says("I will add.\n<tool_call>\n{\"name\":\"add\",\"arguments\":{\"a\":2,\"b\":2}}\n</tool_call>"), says("4"))
        assertEquals("4", answer.content)
        assertEquals("I will add.", steps.single().content)
        steps = emptyList()
        play(says("", "add" to """{"a":2,"b":""", reason = StopReason.LENGTH))
        assertTrue(steps.isEmpty())
    }

    @Test
    fun `stopping ends a running tool and the reply`() {
        val answer = play(says("", "wait" to "{}", "add" to """{"a":2,"b":2}"""))
        assertEquals(StopReason.USER, answer.stopReason)
        assertEquals(listOf(State.FAILED, State.WAITING), steps.single().calls.map { it.state })
    }
}

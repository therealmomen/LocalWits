package com.localmind.app.goal

import com.localmind.app.agent.memoryText
import com.localmind.data.memory.Memory
import com.localmind.data.agent.Goal
import com.localmind.data.agent.GoalState
import com.localmind.data.agent.GoalStep
import com.localmind.data.chat.ToolRecord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoalRunTest {
    private val saved = mutableListOf<Goal>()
    private val tasks = mutableListOf<String>()
    private lateinit var run: GoalRun

    private fun work(thoughts: List<String>, outcomes: List<StepOutcome>, goal: Goal = Goal(objective = "Tea", nextRunAt = 0, createdAt = 0)): Goal = runBlocking {
        val think = ArrayDeque(thoughts)
        val act = ArrayDeque(outcomes)
        run = GoalRun(goal, { _, _ -> think.removeFirst() }, { _, task, _, _ -> tasks += task; act.removeFirst() }, { saved += it }, "- t: a tool", "Now.", 1_000)
        run.run().also { assertTrue("everything was used", think.isEmpty() && act.isEmpty()) }
    }

    @Test
    fun `plans, works and reports`() {
        val goal = work(
            listOf("""Sure! ```json {"steps": ["Find tea", {"step": "Compare"}]} ```""", """{"reached": true, "report": "Green tea", "news": true}"""),
            listOf(StepOutcome("Three teas", listOf("Search")), StepOutcome("Green is best")),
        )
        assertEquals(GoalState.DONE to "Green tea", goal.state to goal.report)
        assertEquals(listOf("Find tea", "Compare"), goal.steps.map { it.text })
        assertEquals(listOf("Search"), goal.steps[0].tools)
        assertTrue("later steps know the results", "Three teas" in tasks[1])
        assertEquals("nothing gets lost in between", GoalStep.State.DONE, saved.first { it.steps.any { step -> step.result == "Three teas" } }.steps[0].state)
    }

    @Test
    fun `finds another way after a failure`() {
        val goal = work(
            listOf("1. Ask the shop\n2. Write it down", """{"steps":["Look it up"]}""", """{"reached": true, "report": "Found"}"""),
            listOf(StepOutcome("FAILED: closed"), StepOutcome("It is 5")),
        )
        assertEquals(listOf("Ask the shop" to GoalStep.State.FAILED, "Look it up" to GoalStep.State.DONE), goal.steps.map { it.text to it.state })
        assertEquals("closed", goal.steps[0].result)
        assertEquals(GoalState.DONE, goal.state)
    }

    @Test
    fun `a polite excuse or only broken tools are failures too`() {
        val goal = work(
            listOf("1. Ask", """{"steps":["Look"]}""", """{"steps":["Try"]}""", """{"reached": true, "report": "Found"}"""),
            listOf(StepOutcome("I'm sorry, but I cannot open the shop."), StepOutcome("All done!", toolsFailed = true), StepOutcome("It is 5")),
        )
        assertEquals(listOf(GoalStep.State.FAILED, GoalStep.State.FAILED, GoalStep.State.DONE), goal.steps.map { it.state })
    }

    @Test
    fun `knows what it did before the app was closed`() = runBlocking {
        val alarm = ToolRecord("1", "set_alarm", arguments = """{"hour":7}""", state = ToolRecord.State.DONE, result = "Alarm set")
        val saved = mutableListOf<Goal>()
        // The app ends in the middle of the step, after its first tool.
        runCatching {
            GoalRun(Goal(objective = "Wake", nextRunAt = 0, createdAt = 0), { _, _ -> "1. Set the alarm" }, { _, _, _, save -> save(listOf(alarm)); error("closed") }, { saved += it }, "", "", 1_000).run()
        }
        var known = emptyList<ToolRecord>()
        var task = ""
        val goal = GoalRun(saved.last(), { _, _ -> """{"reached": true, "report": "Set"}""" }, { _, text, done, _ -> known = done; task = text; StepOutcome("Set") }, { saved += it }, "", "", 1_000).run()
        assertEquals(listOf(alarm), known)
        assertTrue(task, "already done" in task && "Alarm set" in task)
        assertTrue("a finished step keeps only its result", goal.steps.single().calls.isEmpty())
    }

    @Test
    fun `does not try forever`() {
        val goal = work(List(4) { """{"steps":["Try"]}""" } + """{"reached": false, "report": "Impossible", "steps": ["Try"]}""", List(4) { StepOutcome("") })
        assertEquals(GoalState.FAILED to "Impossible", goal.state to goal.report)
    }

    @Test
    fun `waits for the user and goes on where it was`() {
        val asking = work(listOf("""{"steps":["Look","Order"]}"""), listOf(StepOutcome("Two kinds"), StepOutcome("", question = "Which?")))
        assertEquals(GoalState.NEEDS_USER to "Which?", asking.state to asking.question)
        val goal = work(listOf("""{"reached": true, "report": "Ordered"}"""), listOf(StepOutcome("Done")), asking.copy(notes = "- Which? → green"))
        assertTrue("green" in tasks.last() && "Order" in tasks.last())
        assertEquals("Ordered", goal.report)
    }

    @Test
    fun `is quiet when a repeated goal has no news`() {
        work(listOf("{}", """{"reached": true, "report": "Same", "news": false}"""), listOf(StepOutcome("Same")), Goal(objective = "Tea", report = "Same", nextRunAt = 0, createdAt = 0))
        assertFalse(run.hasNews)
    }

    @Test
    fun `the model knows whether it sees everything that is remembered`() {
        assertEquals("What you remember about the user:\n- Likes tea\n- Lives in Cairo", memoryText(Memory.Known(listOf("Likes tea", "Lives in Cairo"), always = true)))
        assertTrue("search_my_data" in memoryText(Memory.Known(listOf("Likes tea"), always = false)))
        assertEquals("", memoryText(Memory.Known(emptyList(), always = false)))
    }
}

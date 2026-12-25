package com.localmind.app.goal

import com.localmind.app.agent.readObject
import com.localmind.data.agent.Goal
import com.localmind.data.agent.GoalState
import com.localmind.data.agent.GoalStep
import com.localmind.data.chat.ToolRecord
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** What the model did in a step. With a [question], it cannot go on without the user. */
class StepOutcome(val text: String, val tools: List<String> = emptyList(), val question: String? = null, /** Whether every tool that it tried has failed. */ val toolsFailed: Boolean = false)

/**
 * Works on a goal: makes a plan, carries out its steps, changes the plan when a step fails, and checks the result.
 * Small models lose the thread in long conversations. So the app keeps the thread, and the model sees only what the current
 * step needs. Every change is given to [save], so that the work can go on after an interruption.
 */
class GoalRun(
    private var goal: Goal,
    /** Has the model write without tools: instructions and task. */
    private val think: suspend (String, String) -> String,
    /** Has the model carry out a step with tools: instructions, task, what it did in this step before an interruption, and how to save more of that. */
    private val act: suspend (String, String, List<ToolRecord>, suspend (List<ToolRecord>) -> Unit) -> StepOutcome,
    private val save: suspend (Goal) -> Unit,
    /** Names and purposes of the tools, for the plan. */
    private val tools: String,
    /** The date, and what is known about the user. */
    private val background: String,
    /** The most characters of earlier results that the model sees. */
    private val room: Int,
) {
    /** Whether a repeated goal has brought something new. */
    var hasNews = true
        private set

    suspend fun run(): Goal {
        change { it.copy(state = GoalState.RUNNING, question = null) }
        if (goal.steps.isEmpty()) {
            val steps = goal.plan?.lines()?.filter { it.isNotBlank() } ?: stepsIn(think(PLANNER, "$background\n\nThe tools:\n$tools\n\n${about()}\n\nWrite the plan.")).ifEmpty { listOf(goal.objective) }
            change { it.copy(steps = steps.map(::GoalStep)) }
        }
        var changes = 0
        while (true) {
            val index = goal.steps.indexOfFirst { it.state == GoalStep.State.PENDING }
            if (index < 0) {
                if (review(mayGoOn = changes++ < MAX_CHANGES && goal.steps.size < MAX_STEPS)) return goal
                continue
            }
            val step = goal.steps[index]
            val outcome = act(WORKER, "$background\n\n${about()}\n\n${results()}Your step now (${index + 1} of ${goal.steps.size}): ${step.text}${resumed(step)}", step.calls) { calls ->
                set(index, goal.steps[index].copy(calls = calls))
            }
            if (outcome.question != null) {
                change { it.copy(state = GoalState.NEEDS_USER, question = outcome.question) }
                return goal
            }
            val failed = outcome.toolsFailed || outcome.text.isBlank() || FAILED.containsMatchIn(outcome.text) || GIVEN_UP.containsMatchIn(outcome.text.trim())
            val result = outcome.text.replace(FAILED, "").trim().ifEmpty { "No result" }.take(MAX_RESULT)
            set(index, step.copy(state = if (failed) GoalStep.State.FAILED else GoalStep.State.DONE, result = result, tools = outcome.tools, calls = emptyList()))
            if (failed) replan(mayChange = changes++ < MAX_CHANGES)
        }
    }

    /** Finds another way after a failure. */
    private suspend fun replan(mayChange: Boolean) {
        val done = goal.steps.filter { it.state != GoalStep.State.PENDING }
        val next = if (!mayChange) emptyList() else {
            stepsIn(think(PLANNER, "$background\n\nThe tools:\n$tools\n\n${about()}\n\n${results()}The last step failed. Write a plan with other steps for what is still missing."))
        }
        change { it.copy(steps = done + next.take(MAX_STEPS - done.size.coerceAtMost(MAX_STEPS)).map(::GoalStep)) }
    }

    /** Returns true when the work is over. */
    private suspend fun review(mayGoOn: Boolean): Boolean {
        val before = goal.report
        val last = if (before == null) "" else "The report of the last time:\n${before.take(room / 3)}\n\n"
        val text = think(REVIEWER, "$background\n\n${about()}\n\n${results()}$last" + "Check the work.")
        val answer = readObject(text)?.takeIf { it.isNotEmpty() }
        val more = answer?.let(::stepsOf).orEmpty()
        if (mayGoOn && answer?.flag("reached") == false && more.isNotEmpty()) {
            change { it.copy(steps = it.steps + more.take(MAX_STEPS - it.steps.size).map(::GoalStep)) }
            return false
        }
        val useful = goal.steps.lastOrNull { it.state == GoalStep.State.DONE }
        val report = answer?.word("report")?.ifBlank { null } ?: text.takeIf { answer == null && it.isNotBlank() }
            ?: useful?.result ?: goal.steps.last().result
        hasNews = before == null || answer?.flag("news") != false
        change { it.copy(state = if (useful == null || answer?.flag("reached") == false) GoalState.FAILED else GoalState.DONE, report = report.trim(), runs = it.runs + 1) }
        return true
    }

    private fun resumed(step: GoalStep) = if (step.calls.isEmpty()) "" else {
        "\nYou were interrupted in this step. This is already done, so go on after it:\n" + step.calls.joinToString("\n") { "- ${it.name} ${it.arguments.take(200)} → ${it.result.take(400)}" }
    }

    private fun about() = "The goal of the user: ${goal.objective}" + if (goal.notes.isBlank()) "" else "\nWhat the user has added:\n${goal.notes}"

    private fun results(): String {
        val done = goal.steps.filter { it.state != GoalStep.State.PENDING }
        if (done.isEmpty()) return ""
        // The newest results matter most.
        var left = room
        val shown = done.asReversed().map { step ->
            val part = step.result.take((left / 2).coerceAtLeast(120))
            left -= part.length
            "- ${step.text} → ${if (step.state == GoalStep.State.FAILED) "failed: " else ""}$part"
        }
        return "Done so far:\n${shown.asReversed().joinToString("\n")}\n\n"
    }

    private suspend fun set(index: Int, step: GoalStep) = change { it.copy(steps = it.steps.mapIndexed { i, old -> if (i == index) step else old }) }

    private suspend fun change(change: (Goal) -> Goal) {
        goal = change(goal)
        save(goal)
    }

    private companion object {
        const val MAX_CHANGES = 3
        const val MAX_STEPS = 20
        const val MAX_RESULT = 4_000
        val FAILED = Regex("^\\W*FAILED\\b\\W*")

        /** How small models say it, whatever they were asked to write. */
        val GIVEN_UP = Regex("^(i'm sorry|i am sorry|sorry|unfortunately|i (was|am) (unable|not able)|i (can't|can’t|cannot|could not|couldn't|couldn’t)\\b|عذر|آسف|للأسف|لا أستطيع|لم أتمكن)", RegexOption.IGNORE_CASE)

        const val PLANNER = "You plan the work of an assistant on an Android phone that reaches goals for its user by itself. " +
            "Write the fewest steps that reach the goal, 1 to 6. Each is one clear task that the assistant can do with its tools or by writing. " +
            "Do not plan steps for the user. Answer with nothing but JSON: {\"steps\": [\"first step\", \"second step\"]}"

        const val WORKER = "You are an assistant on an Android phone that works on a goal of its user by itself. The user is not watching. " +
            "Do only your step, now, with your tools. Do not describe what you would do. " +
            "Then write what came out of it, with all facts that later steps need. " +
            "Call ask_user only when you cannot go on without the user. " +
            "If the step is impossible, answer with FAILED: and the reason. Never invent a result."

        const val REVIEWER = "You check whether an assistant has reached the goal of its user. Judge only by the results that you see. " +
            "Answer with nothing but JSON. If the goal is reached: {\"reached\": true, \"report\": \"what the user wants to know, complete and in the user's language\", \"news\": true}. " +
            "Set news to false when nothing important has changed since the report of the last time. " +
            "If something is missing that the assistant can still do: {\"reached\": false, \"report\": \"what is missing\", \"steps\": [\"next step\"]}"
    }
}

/** The steps of a plan, also when the model wrote a list instead of JSON. */
internal fun stepsIn(text: String): List<String> {
    if ('{' in text) readObject(text)?.let(::stepsOf)?.takeIf { it.isNotEmpty() }?.let { return it }
    return Regex("(?m)^\\s*(?:\\d+[.)]|[-*•])\\s+(.+)$").findAll(text).map { it.groupValues[1].replace("**", "").trim() }.filter { it.isNotEmpty() }.take(MOST_STEPS).toList()
}

private const val MOST_STEPS = 6

private fun stepsOf(json: JsonObject): List<String> = (json["steps"] as? JsonArray).orEmpty().mapNotNull { step ->
    when (step) {
        is JsonPrimitive -> step.contentOrNull
        is JsonObject -> sequenceOf("step", "text", "task", "description", "title").firstNotNullOfOrNull { step.word(it) }
        else -> null
    }?.trim()?.ifEmpty { null }
}.take(MOST_STEPS)

private fun JsonObject.word(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

/** Markdown for places that show plain text only. */
internal fun String.withoutMarks(): String = replace(Regex("\\*\\*|__|`|(?m)^#+\\s+"), "")

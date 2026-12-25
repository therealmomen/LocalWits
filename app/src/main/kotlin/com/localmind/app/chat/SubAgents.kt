package com.localmind.app.chat

import com.localmind.app.problems.Problems
import com.localmind.app.agent.AgentTool
import com.localmind.app.agent.BuiltInTool
import com.localmind.app.agent.ToolException
import com.localmind.data.chat.AgentStep
import com.localmind.engine.EngineException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One of several helpers of a reply, each with a task and an empty context of its own. */
data class SubAgent(val task: String, val state: State = State.WAITING, val steps: List<AgentStep> = emptyList(), val text: String = "") {
    enum class State { WAITING, WORKING, DONE, FAILED }
}

const val RUN_AGENTS = "run_agents"

/**
 * The tool that hands tasks to sub-agents. There is one model, so they take turns; what they gain is an empty context each,
 * so that the texts one has to read do not get in the way of the others or of the chat.
 */
internal fun subAgentsTool(
    title: String,
    /** The most characters that the model sees of all results together. */
    resultLimit: Int,
    show: (List<SubAgent>) -> Unit,
    work: suspend (number: Int, task: String, change: (List<AgentStep>, String) -> Unit) -> String,
): AgentTool = BuiltInTool(
    RUN_AGENTS, title,
    "Split a large task into independent parts and give each to a sub-agent with the same tools. You get all their results. " +
        "Use it only when there are several parts that need research or work of their own.",
    """{"type":"object","properties":{"tasks":{"type":"array","items":{"type":"string"},"description":"2 to $MAX_AGENTS tasks. Each has to be complete, because a sub-agent does not see this chat."}},"required":["tasks"]}""",
    timeoutMillis = AGENTS_TIMEOUT_MILLIS,
) { arguments ->
    val tasks = tasksIn(arguments)
    if (tasks.isEmpty()) throw ToolException("There are no tasks")
    val agents = tasks.map { SubAgent(it) }.toMutableList()
    fun set(index: Int, agent: SubAgent) {
        agents[index] = agent
        show(agents.toList())
    }
    for ((index, task) in tasks.withIndex()) {
        set(index, agents[index].copy(state = SubAgent.State.WORKING))
        try {
            val result = work(index + 1, task) { steps, text -> set(index, agents[index].copy(steps = steps, text = text)) }
            set(index, agents[index].copy(state = if (result.isBlank()) SubAgent.State.FAILED else SubAgent.State.DONE, text = result.ifBlank { "No result" }))
        } catch (e: EngineException) {
            // The others may still succeed.
            Problems.add("Sub-agent", e.message.orEmpty(), e)
            set(index, agents[index].copy(state = SubAgent.State.FAILED, text = e.message.orEmpty()))
        }
    }
    val room = (resultLimit / agents.size - 100).coerceAtLeast(200)
    agents.withIndex().joinToString("\n\n") { (index, agent) ->
        "## ${index + 1}. ${agent.task.take(80)}\n" + (if (agent.state == SubAgent.State.FAILED) "Failed: " else "") + agent.text.take(room)
    }
}

internal fun tasksIn(arguments: JsonObject): List<String> = (arguments["tasks"] as? JsonArray).orEmpty().mapNotNull { task ->
    when (task) {
        is JsonPrimitive -> task.contentOrNull
        is JsonObject -> task.values.filterIsInstance<JsonPrimitive>().mapNotNull { it.contentOrNull }.joinToString(": ")
        else -> null
    }?.trim()?.ifEmpty { null }
}.let { tasks ->
    // Small models tend to write the whole list as one text.
    tasks.singleOrNull()?.lines()?.map { it.replace(Regex("^\\s*(?:\\d+[.)]|[-*•])\\s*"), "").trim() }?.filter { it.isNotEmpty() } ?: tasks
}.distinct().take(MAX_AGENTS)

internal const val AGENT_INSTRUCTIONS = "You are a sub-agent. You get one task and work on it alone, with your tools. " +
    "Nobody can answer questions. When you are done, write the result: complete, short, and with the facts and sources that you found. " +
    "Never invent a result. If the task is impossible, say why."

private const val MAX_AGENTS = 5
private const val AGENTS_TIMEOUT_MILLIS = 3 * 3_600_000L

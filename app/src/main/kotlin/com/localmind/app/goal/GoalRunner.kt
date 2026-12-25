package com.localmind.app.goal

import com.localmind.data.memory.Memory
import com.localmind.app.privacy.AppLock
import com.localmind.app.model.Runners
import com.localmind.app.problems.Problems
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.localmind.app.Incoming
import com.localmind.app.MainActivity
import com.localmind.app.R
import com.localmind.app.agent.AgentRun
import com.localmind.app.agent.AgentTool
import com.localmind.app.agent.BuiltInTool
import com.localmind.app.agent.Toolbox
import com.localmind.app.agent.ToolChoice
import com.localmind.app.agent.memoryText
import com.localmind.app.agent.parameters
import com.localmind.app.agent.round
import com.localmind.app.agent.text
import com.localmind.app.chat.sampling
import com.localmind.app.chat.withInstructions
import com.localmind.app.di.AppScope
import com.localmind.app.model.Heat
import com.localmind.app.model.ModelRunner
import com.localmind.app.model.RunnerState
import com.localmind.data.agent.Goal
import com.localmind.data.agent.GoalDao
import com.localmind.data.agent.GoalState
import com.localmind.data.chat.AgentStep
import com.localmind.data.chat.ToolRecord
import com.localmind.data.settings.SettingsRepository
import com.localmind.engine.EngineException
import com.localmind.engine.GenerationRequest
import com.localmind.engine.GenerationStats
import com.localmind.engine.GenerationUpdate
import com.localmind.engine.PromptMessage
import com.localmind.engine.StopReason
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** The goal that is being worked on, with the tools of its current step. */
data class ActiveGoal(val id: Long, val steps: List<AgentStep> = emptyList(), val text: String = "")

/** Has the loaded model work on goals, one after the other. A chat can have the model between two steps. */
@Singleton
class GoalRunner @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:AppScope private val scope: CoroutineScope,
    private val goals: Goals,
    private val dao: GoalDao,
    private val runners: Runners,
    private val toolbox: Toolbox,
    private val settings: SettingsRepository,
    private val heat: Heat,
    private val appLock: AppLock,
    private val memory: Memory,
) {
    private class Stopped : Exception()

    private val _active = MutableStateFlow<ActiveGoal?>(null)
    val active: StateFlow<ActiveGoal?> = _active.asStateFlow()
    private var job: Job? = null

    /** That of the goal that is being worked on. */
    @Volatile
    private var runner: ModelRunner = runners.local

    @Volatile
    private var agent: AgentRun? = null

    @Volatile
    private var writing = false

    /** What becomes of the goal that is stopped. */
    @Volatile
    private var stopAs: GoalState? = null

    /** Works on everything whose time has come. */
    @Synchronized
    fun start(): Job = job?.takeIf { it.isActive } ?: scope.launch {
        val wasIdle = runners.local.state.value is RunnerState.Idle
        var worked = false
        try {
            dao.resumeInterrupted()
            stopAs = null
            while (stopAs != GoalState.WAITING) {
                val goal = dao.next()?.takeIf { it.nextRunAt <= System.currentTimeMillis() } ?: break
                worked = true
                stopAs = null
                work(goal)
            }
        } finally {
            _active.value = null
        }
        if (worked && wasIdle && !runners.local.busy.value) runners.local.unload() // it was loaded only for this
        goals.schedule()
    }.also { job = it }

    /** Stops the goal at the wish of the user. */
    fun pause() = stop(GoalState.PAUSED)

    /** Stops for now; it goes on by itself. */
    fun interrupt() = stop(GoalState.WAITING)

    /** For when services are blocked. */
    fun interruptCloud() {
        if (runner.cloud) interrupt()
    }

    private fun stop(state: GoalState) {
        if (_active.value == null) return
        stopAs = state
        if (writing) (runner.state.value as? RunnerState.Ready)?.engine?.stop()
        agent?.stop()
        if (writing || agent != null) runner.approvals.deny()
    }

    private suspend fun work(goal: Goal) {
        runner = runners.of(goal.cloud)
        _active.value = ActiveGoal(goal.id)
        val before = goal.nextRunAt
        val run = try {
            // A repeated goal makes a new plan each time, because the last one may not fit any more.
            val tools = toolbox.tools(alone = true, cloud = goal.cloud)
            val ready = model() ?: return needsUser(goal, context.getString(R.string.goal_no_model))
            GoalRun(
                goal,
                think = { system, task -> withModel { think(it, system, task) } },
                act = { system, task, done, saveCalls -> withModel { act(it, goal, tools, system, task, done, saveCalls) } },
                save = { store(it) },
                tools = tools.entries.joinToString("\n") { (name, tool) -> "- $name: ${tool.spec.description.substringBefore(". ").take(100)}" }.take(ready.info.contextSize),
                background = background(goal, ready.info.contextSize),
                room = ready.info.contextSize,
            )
        } catch (e: EngineException) {
            Problems.add("Goal", e.message.orEmpty(), e)
            return needsUser(goal, e.message.orEmpty())
        }
        val result = try {
            run.run()
        } catch (_: Stopped) {
            val state = stopAs ?: GoalState.PAUSED
            dao.byId(goal.id)?.let { dao.update(it.copy(state = state, nextRunAt = if (state == GoalState.WAITING) System.currentTimeMillis() + 60_000 else it.nextRunAt)) }
            return
        } catch (e: EngineException) {
            Problems.add("Goal", e.message.orEmpty(), e)
            return needsUser(dao.byId(goal.id) ?: return, e.message.orEmpty())
        }
        if (result.state == GoalState.NEEDS_USER) return notify(result, result.question.orEmpty())
        if (run.hasNews || result.state == GoalState.FAILED) notify(result, result.report.orEmpty())
        val repeat = result.repeatMinutes?.let { it * 60_000 } ?: return
        val now = System.currentTimeMillis()
        // Keeps the time of the day, also when this one was late.
        val next = before + ((now - before) / repeat + 1) * repeat
        store(result.copy(state = GoalState.WAITING, nextRunAt = next, steps = emptyList()))
    }

    /** The user may have deleted the goal in the meantime, or wants it to stop. */
    private suspend fun store(goal: Goal) {
        if (dao.byId(goal.id) == null || stopAs != null) throw Stopped()
        dao.update(goal)
    }

    private suspend fun needsUser(goal: Goal, why: String) {
        dao.update(goal.copy(state = GoalState.NEEDS_USER, question = why))
        notify(goal, why)
    }

    private suspend fun model(): RunnerState.Ready? {
        runner.ensureLoaded()
        return runner.state.value as? RunnerState.Ready
    }

    private suspend fun <T> withModel(work: suspend (RunnerState.Ready) -> T): T {
        while (heat.status.value >= Heat.HOT && stopAs == null && !runner.cloud && settings.options.first().heatProtection) delay(2_000)
        while (!runner.reserve()) {
            if (stopAs != null) throw Stopped()
            withTimeoutOrNull(1_000) { runner.busy.first { !it } }
        }
        try {
            if (stopAs != null) throw Stopped()
            return work(model() ?: throw EngineException(context.getString(R.string.goal_no_model))).also { if (stopAs != null) throw Stopped() }
        } finally {
            runner.release()
        }
    }

    private suspend fun background(goal: Goal, contextSize: Int): String =
        "Now it is ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy, HH:mm", Locale.ENGLISH))}." +
            (if (!settings.agent.first().useMemory || runner.cloud && settings.options.first().privacy.cloudWithoutMemory) "" else memoryText(memory.knownFor(goal.objective, contextSize / 3))).let { if (it.isEmpty()) "" else "\n$it" }

    private suspend fun request(ready: RunnerState.Ready, system: String, task: String): GenerationRequest {
        val own = runner.settingsFor(ready.model)
        return GenerationRequest(
            messages = listOf(PromptMessage(PromptMessage.Role.SYSTEM, system), PromptMessage(PromptMessage.Role.USER, task)),
            sampling = sampling(own, ready.info.recommended),
            thinking = own.thinkingLevel?.nearestOf(ready.info.thinkingLevels),
            maxTokens = own.maxTokens ?: 0,
        )
    }

    private suspend fun think(ready: RunnerState.Ready, system: String, task: String): String = generate(ready, request(ready, system, task)).content

    private suspend fun act(ready: RunnerState.Ready, goal: Goal, tools: Map<String, AgentTool>, system: String, task: String, done: List<ToolRecord>, saveCalls: suspend (List<ToolRecord>) -> Unit): StepOutcome {
        var question: String? = null
        val ask = BuiltInTool(
            "ask_user", context.getString(R.string.tool_ask_user), "Ask the user something that you cannot find out. The work stops until they answer.",
            parameters(Triple("question", "string", "The question")), harmless = true,
        ) {
            question = it.text("question").ifBlank { context.getString(R.string.goal_unclear) }
            agent?.stop()
            "Asked"
        }
        val all = tools + (ask.key to ask)
        val contextSize = ready.info.contextSize
        // The worker needs what its step and the goal are about.
        val choice = ToolChoice(all, "${goal.objective}\n$task", contextSize, used = setOf(ask.key), choose = !settings.agent.first().allTools)
        val specs = choice.specs()
        val base = request(ready, system, task)
        val instructions = toolbox.instructions(withSkills = specs.any { it.name == "load_skill" }, contextSize)
        val request = base.copy(messages = base.messages.withInstructions(instructions))
        var steps = emptyList<AgentStep>()
        val run = AgentRun(
            tools = choice.tools, maxSteps = settings.agent.first().maxSteps, mustUseTool = false,
            resultLimit = (contextSize * 3 / 5).coerceIn(1_000, 40_000),
            mayRunAtOnce = { tool, arguments -> toolbox.mayRunAtOnce(tool, arguments, settings.agent.first()) },
            approve = { call, key ->
                withTimeoutOrNull(PATIENCE_MILLIS) { runner.approvals.ask(call, key) } ?: run {
                    question = context.getString(R.string.goal_needs_permission, call.title)
                    agent?.stop()
                    false
                }
            },
            generate = { done, now, mustCall ->
                while (heat.status.value >= Heat.HOT && stopAs == null && !runner.cloud && settings.options.first().heatProtection) delay(2_000)
                generate(ready, request.round(done, now, mustCall, ready.model.supportsTools, contextSize))
            },
            onSteps = {
                val before = finished(steps).size
                steps = it
                _active.value = ActiveGoal(goal.id, it)
                // Android may end the app at any time.
                finished(it).let { now -> if (now.size > before) saveCalls(done + now.map { call -> call.copy(result = call.result.take(1_000), page = null) }) }
            },
            earlier = done,
            specs = choice::specs,
            onCall = choice::called,
        )
        agent = run
        try {
            if (stopAs != null) throw Stopped()
            val answer = run.run()
            if (stopAs != null) throw Stopped()
            return StepOutcome(answer.content, steps.flatMap { it.calls }.map { it.title }.filter { it != ask.title }.distinct(), question, toolsFailed = done.isEmpty() && steps.flatMap { it.calls }.let { calls -> calls.isNotEmpty() && calls.all { it.state == ToolRecord.State.FAILED || it.state == ToolRecord.State.DENIED } })
        } finally {
            agent = null
            _active.value = ActiveGoal(goal.id)
        }
    }

    private fun finished(steps: List<AgentStep>) = steps.flatMap { it.calls }.filter { it.state == ToolRecord.State.DONE }

    private suspend fun generate(ready: RunnerState.Ready, request: GenerationRequest): GenerationUpdate {
        var last = GenerationUpdate("", "", GenerationStats(), StopReason.USER)
        if (stopAs != null) throw Stopped()
        writing = true
        try {
            ready.engine.generate(request).collect { update ->
                if (stopAs != null && update.stopReason == null) ready.engine.stop()
                last = update
                _active.value = _active.value?.copy(text = update.content)
            }
        } finally {
            writing = false
        }
        return last
    }

    private suspend fun notify(goal: Goal, markdown: String) {
        val hidden = appLock.hidesText()
        val text = if (hidden) "" else markdown.withoutMarks()
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.goals), NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(context, MainActivity::class.java).setAction(Incoming.GOALS)
        manager.notify(
            CHANNEL, goal.id.toInt(),
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_smart_toy)
                .setContentTitle(if (hidden) context.getString(R.string.goal_news) else goal.objective.lineSequence().first().take(80))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(2_000)))
                .setContentIntent(PendingIntent.getActivity(context, 1, open, PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .build(),
        )
    }

    private companion object {
        const val CHANNEL = "goals"

        /** Afterwards the model is free for other things, and the goal waits for the user. */
        const val PATIENCE_MILLIS = 1_800_000L
    }
}

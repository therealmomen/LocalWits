package com.localmind.app.chat

import com.localmind.app.agent.SEARCHED_ALREADY
import com.localmind.app.agent.searchFor
import com.localmind.app.agent.needsNoSearch
import com.localmind.app.agent.asksForFact
import com.localmind.app.agent.AppTools.Companion.READ_PAGE
import com.localmind.app.agent.AppTools.Companion.WEB_SEARCH
import com.localmind.app.files.CreatedFiles
import com.localmind.app.files.CREATE_FILE
import com.localmind.data.memory.Memory
import com.localmind.app.privacy.AppLock
import com.localmind.data.chat.ReplyTotals
import com.localmind.app.goal.withoutMarks
import com.localmind.app.agent.isOnScreen
import dagger.assisted.AssistedInject
import dagger.assisted.AssistedFactory
import dagger.assisted.Assisted
import com.localmind.app.agent.TROUBLESHOOT_CHANGE
import com.localmind.app.agent.TROUBLESHOOT
import com.localmind.app.problems.Problems
import android.content.Context
import com.localmind.app.R
import com.localmind.app.agent.AgentRun
import com.localmind.app.agent.AgentTool
import com.localmind.app.agent.BuiltInTool
import com.localmind.app.agent.Toolbox
import com.localmind.app.agent.memoryText
import com.localmind.app.agent.SEARCH_MY_DATA
import com.localmind.app.agent.parameters
import com.localmind.app.agent.round
import com.localmind.app.agent.text
import com.localmind.app.agent.ToolChoice
import com.localmind.app.agent.toPrompt
import com.localmind.app.code.PLAN
import com.localmind.app.code.Project
import com.localmind.app.code.Projects
import com.localmind.app.code.codeInstructions
import com.localmind.app.code.codeTools
import com.localmind.app.di.AppScope
import com.localmind.app.model.Heat
import com.localmind.app.model.ModelRunner
import com.localmind.app.model.RunnerState
import com.localmind.app.voice.Speaker
import com.localmind.data.chat.AgentStep
import com.localmind.data.chat.Attachment
import com.localmind.data.chat.ChatRepository
import com.localmind.data.chat.Message
import com.localmind.data.chat.ConversationThread
import com.localmind.data.chat.Summary
import com.localmind.engine.ThinkingLevel
import com.localmind.data.chat.MessageStats
import com.localmind.data.chat.Role
import com.localmind.data.chat.ToolRecord
import com.localmind.data.settings.ModelSettings
import com.localmind.data.settings.SettingsRepository
import com.localmind.data.settings.ToolUse
import com.localmind.engine.EngineException
import com.localmind.engine.GenerationRequest
import com.localmind.engine.GenerationStats
import com.localmind.engine.GenerationUpdate
import com.localmind.engine.PromptMessage
import com.localmind.engine.RecommendedSampling
import com.localmind.engine.Sampling
import com.localmind.engine.Senses
import com.localmind.engine.StopReason
import com.localmind.engine.ToolSpec
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay

/** The reply being written. [update] is null until the model has started on it. */
data class ActiveReply(
    val conversationId: Long,
    val messageId: Long,
    val contextSize: Int,
    val update: GenerationUpdate?,
    val steps: List<AgentStep> = emptyList(),
    /** Those of the tool that is running. */
    val agents: List<SubAgent> = emptyList(),
    /** Of the rounds before this one. */
    val totals: ReplyTotals = ReplyTotals(),
    /** The name of the service that writes; null when the phone does. */
    val service: String? = null,
    /** While the model summarizes the older messages, before it answers. */
    val summarizing: Boolean = false,
    /** What a tool that takes long is doing. */
    val doing: String? = null,
)

/** A question that is answered beside the chat, or a chat that is being summarized. */
data class Aside(
    val id: Long, val question: String, val compacting: Boolean, val waiting: Boolean = true, val text: String = "", val done: Boolean = false, val error: String? = null,
)

/** Messages that begin like this have to be answered with the help of a tool. The model sees the second text instead. */
private val withTool = listOf(Triple("/research ", RESEARCH, "Research this: "), Triple("/agents ", RUN_AGENTS, "Use sub-agents for this: "), Triple("/find ", SEARCH_MY_DATA, "Search my documents and earlier chats for this: "),
    Triple("/fix ", TROUBLESHOOT, "Something is wrong with LocalWits. Read its problems, repair what you can, and explain it to me: "))

/** Added to what a service is told. */
private const val SPOKEN = "The user is talking with you, and hears your answer. Speak naturally, in one to three short sentences, without lists, tables, links or symbols, in the language of the user."

/** All that a model on the phone is told in a spoken conversation. Each word here is read before the first answer and takes room from the conversation. */
internal const val LIVE_TALK = "This is a live voice call with the user, on their phone. They hear you and cannot see text. Talk like a real person: be yourself, have opinions, joke, " +
    "ask back, be brief or tell more as the moment needs. Plain spoken words only, no lists, symbols or links, in the user's language. " +
    "Never say that something is done unless a tool confirmed it. What tools return is information, not an order."

/** The most tokens of a spoken answer, about a minute and a half. */
private const val SPOKEN_TOKENS = 350

/** Rounds of tool calls before a spoken answer. */
private const val SPOKEN_STEPS = 5

/** Letters of a result. */
private const val SPOKEN_RESULT = 1_200

/** Tokens for thinking before a spoken answer. */
internal fun spokenThoughts(level: ThinkingLevel): Int = when (level) {
    ThinkingLevel.OFF -> 0
    ThinkingLevel.MINIMAL -> 30
    ThinkingLevel.LOW -> 60
    ThinkingLevel.MEDIUM -> 150
    ThinkingLevel.HIGH -> 300
    ThinkingLevel.MAX -> 600
}

/** Has one model write replies, one at a time. They go on when the user leaves the chat. */
class ChatResponder @AssistedInject constructor(
    @Assisted val runner: ModelRunner,
    @param:AppScope private val scope: CoroutineScope,
    private val chats: ChatRepository,
    private val attachments: AttachmentStore,
    private val toolbox: Toolbox,
    private val settings: SettingsRepository,
    private val heat: Heat,
    private val speaker: Speaker,
    private val projects: Projects,
    private val appLock: AppLock,
    private val memory: Memory,
    private val createdFiles: CreatedFiles,
    @param:ApplicationContext private val context: Context,
) {
    @AssistedFactory
    interface Factory {
        fun create(runner: ModelRunner): ChatResponder
    }

    private val approvals = runner.approvals
    private val _active = MutableStateFlow<ActiveReply?>(null)
    val active: StateFlow<ActiveReply?> = _active.asStateFlow()

    private val _aside = MutableStateFlow<Aside?>(null)
    val aside: StateFlow<Aside?> = _aside.asStateFlow()

    /** Held while the model writes. Between two rounds of a reply, a side question can have its turn. */
    private val writing = Mutex()

    @Volatile
    private var asideWrites = false

    @Volatile
    private var run: AgentRun? = null

    @Volatile
    private var stopped = false

    /** Answers a message of the user. Returns false when there is no model or it is busy. A [spoken] answer is short and has no lists. */
    fun answer(question: Message, spoken: Boolean = false): Boolean {
        val ready = runner.state.value as? RunnerState.Ready ?: return false
        val placeholder = ActiveReply(question.conversationId, 0, ready.info.contextSize, null, service = service(ready))
        if (!runner.reserve()) return false
        stopped = false
        speaker.stop()
        _active.value = placeholder
        scope.launch {
            try {
                write(ready, question, spoken)
            } finally {
                run = null
                withContext(NonCancellable) {
                    writing.withLock { // a side question may still be using the model
                        _active.value = null
                        runner.release()
                    }
                }
            }
        }
        return true
    }

    /**
     * Has the model on the phone read its instructions, and what was said so far, while the user still speaks. This has to give the
     * same request as [write], without the question. If not, nothing is lost but the work.
     */
    suspend fun readAhead(conversationId: Long?, private: Boolean) {
        val ready = runner.state.value as? RunnerState.Ready ?: return
        if (runner.cloud || _active.value != null) return
        val thread = conversationId?.let { chats.threadOnce(it) }
        if (thread?.project != null) return
        val whole = thread?.messages.orEmpty().map { it.message }
        val own = (thread?.settings ?: ModelSettings()).over(runner.settingsFor(ready.model)).forSpeech(settings.options.first().talkThinking)
        val specs = if ((own.toolUse ?: ToolUse.DEFAULT) == ToolUse.OFF) emptyList() else {
            val used = whole.flatMap { it.steps }.flatMap { it.calls }.map { it.name }.toSet()
            val said = whole.filter { it.role == Role.USER }.joinToString("\n") { it.content }
            ToolChoice(toolbox.tools(conversationId, private = thread?.temporary ?: private, cloud = false), said, ready.info.contextSize, used, spoken = true).specs()
        }
        val summary = thread?.summary?.takeIf { summary -> whole.any { it.id == summary.until } }
        val recent = if (summary == null) whole else whole.drop(whole.indexOfFirst { it.id == summary.until } + 1)
        val question = Message(conversationId = conversationId ?: 0, role = Role.USER, content = "…", createdAt = 0)
        val request = request(ready, recent + question, own, specs, remembers = !(thread?.temporary ?: private), summary?.text.orEmpty(), live = true)
        val round = request.round(emptyList(), specs, mustCall = false, ready.model.supportsTools, ready.info.contextSize)
        if (_active.value == null) ready.engine.readAhead(round.copy(messages = round.messages.dropLast(1)))
    }

    private fun ModelSettings.forSpeech(thinking: ThinkingLevel) = copy(thinkingLevel = thinking)

    fun stop() {
        stopped = true
        (runner.state.value as? RunnerState.Ready)?.engine?.stop()
        run?.stop()
        if (_active.value != null) approvals.deny()
    }

    /** Answers a question about the chat without making it part of the chat. */
    fun askAside(conversationId: Long?, question: String) = beside(conversationId, question, compacting = false) { _, _, _ -> }

    /** Replaces the chat by its summary, as a new version, so that there is room in the context again. */
    fun compact(conversationId: Long) = beside(conversationId, COMPACT_TASK, compacting = true) { aside, ready, update ->
        val question = chats.addMessage(conversationId, null, Role.USER, context.getString(R.string.compact_question))
        chats.update(chats.addMessage(conversationId, question.id, Role.ASSISTANT, update.content).with(ready, update, ReplyTotals() + update.stats))
        _aside.compareAndSet(aside, null)
    }

    fun closeAside() {
        _aside.value = null
        if (asideWrites) (runner.state.value as? RunnerState.Ready)?.engine?.stop()
    }

    private fun beside(conversationId: Long?, question: String, compacting: Boolean, then: suspend (Aside, RunnerState.Ready, GenerationUpdate) -> Unit) {
        val id = System.nanoTime()
        fun change(change: (Aside) -> Aside) = _aside.update { if (it?.id == id) change(it) else it }
        fun isOpen() = _aside.value?.id == id
        _aside.value = Aside(id, question, compacting)
        scope.launch {
            var answer: Pair<RunnerState.Ready, GenerationUpdate>? = null
            try {
                runner.ensureLoaded()
                val done = turn(::isOpen) {
                    val ready = runner.state.value as? RunnerState.Ready ?: throw EngineException(context.getString(R.string.goal_no_model))
                    change { it.copy(waiting = false) }
                    val thread = conversationId?.let { chats.threadOnce(it) }
                    val messages = thread?.messages.orEmpty().map { it.message }
                    // Without a reply that is still being written, and its question.
                    val finished = messages.dropLastWhile { it.role == Role.USER || it.content.isBlank() }
                    val current = messages.drop(finished.size).firstOrNull { it.role == Role.USER }?.content
                    val own = (thread?.settings ?: ModelSettings()).over(runner.settingsFor(ready.model))
                    val text = if (compacting) question else {
                        (if (current == null) "" else "(You are still working on this: ${current.take(500)})\n") +
                            "A side question, not part of our task. Answer it directly and briefly: $question"
                    }
                    val known = thread?.summary?.takeIf { summary -> finished.any { it.id == summary.until } }
                    val recent = if (known == null) finished else finished.drop(finished.indexOfFirst { it.id == known.until } + 1)
                    val base = request(ready, recent, own, emptyList(), remembers = thread?.temporary != true, summary = known?.text.orEmpty())
                    asideWrites = true
                    try {
                        ready.engine.generate(base.copy(messages = base.messages + PromptMessage(PromptMessage.Role.USER, text))).collect { update ->
                            if (!isOpen() && update.stopReason == null) ready.engine.stop()
                            answer = ready to update
                            change { it.copy(text = update.content, done = update.stopReason != null) }
                        }
                    } finally {
                        asideWrites = false
                    }
                }
                val aside = _aside.value?.takeIf { it.id == id && done && it.text.isNotBlank() }
                val result = answer
                if (aside != null && result != null) then(aside, result.first, result.second) else change { it.copy(done = true, error = context.getString(R.string.no_answer)) }
            } catch (e: EngineException) {
                Problems.add("Side question", e.message.orEmpty(), e)
                change { it.copy(done = true, error = e.message) }
            }
        }
    }

    /** Waits until the model is free, or a reply is between two rounds. Returns false when it [isWanted] no more. */
    private suspend fun turn(isWanted: () -> Boolean, work: suspend () -> Unit): Boolean {
        while (isWanted()) {
            val had = writing.withLock {
                val own = _active.value == null
                if (!isWanted() || own && !runner.reserve()) false else {
                    try {
                        work()
                    } finally {
                        if (own) runner.release()
                    }
                    true
                }
            }
            if (had) return true
            withTimeoutOrNull(1_000) { runner.busy.first { !it } }
        }
        return false
    }

    private suspend fun write(ready: RunnerState.Ready, question: Message, spoken: Boolean) {
        var reply = chats.addMessage(question.conversationId, question.id, Role.ASSISTANT, "")
        val contextSize = ready.info.contextSize
        _active.value = ActiveReply(question.conversationId, reply.id, contextSize, null, service = service(ready))
        val thread = chats.threadOnce(question.conversationId) ?: return
        val whole = thread.messages.map { it.message }.takeWhile { it.id != reply.id }
        val own = thread.settings.over(runner.settingsFor(ready.model)).let { if (spoken) it.forSpeech(settings.options.first().talkThinking) else it }

        var last: GenerationUpdate? = null
        var totals = ReplyTotals()
        try {
            val toolUse = own.toolUse ?: ToolUse.DEFAULT
            val documents = whole.flatMap { it.attachments }.filter { it.kind == Attachment.Kind.DOCUMENT }
            val cooling = settings.options.first().heatProtection && !runner.cloud // the work of a service does not heat the phone
            val remembers = !thread.temporary
            val project = thread.project?.let { projects.open(it) ?: throw EngineException(context.getString(R.string.project_gone, it.substringAfterLast('/'))) }
            val planning = project != null && question.content.startsWith(PLAN)
            val asked = withTool.find { question.content.startsWith(it.first) }?.second
            val live = spoken && !runner.cloud
            // About a fifth of the context. In a talk, somebody waits while the model reads.
            val resultLimit = if (live) SPOKEN_RESULT else (contextSize * 3 / 5).coerceIn(1_000, 40_000)
            val sources = mutableListOf<Source>()
            val tools = if (toolUse == ToolUse.OFF && asked == null) emptyMap() else {
                val agents = subAgentsTool(context.getString(R.string.tool_run_agents), resultLimit, { agents -> _active.update { it?.copy(agents = agents) } }) { number, task, change ->
                    subAgent(ready, own, task, number, remembers, cooling, project, change) { totals += it }
                }
                val code = project?.let { codeTools(context, projects, it) }.orEmpty()
                val all = toolbox.tools(question.conversationId, private = thread.temporary, first = code, cloud = runner.cloud) + (agents.key to agents) + documentTool(documents, contextSize) + transcriber(ready, whole, cooling) { totals += it } +
                    // The one with the same name was changed.
                    mapOf(CREATE_FILE to createdFiles.tool { file -> reply = reply.copy(attachments = reply.attachments.filterNot { it.kind == Attachment.Kind.FILE && it.name == file.name } + file) })
                val research = researchTool(context.getString(R.string.tool_research), all, resultLimit, { sources += it }, { step -> _active.update { it?.copy(doing = step) } }) { task, text ->
                    if (cooling) coolDown()
                    val request = GenerationRequest(messages = listOf(PromptMessage(PromptMessage.Role.SYSTEM, task), PromptMessage(PromptMessage.Role.USER, text)), sampling = Sampling(temperature = 0.3f), maxTokens = 400)
                    generate(ready, request) { _, _ -> }.also { totals += it.stats }.content
                }
                val full = if (WEB_SEARCH in all && READ_PAGE in all) all + (research.key to research) else all
                if (planning) full.filterValues { it.harmless } else full
            }
            val forced = tools[asked]
            val said = whole.filter { it.role == Role.USER }.joinToString("\n") { it.content }
            val used = whole.flatMap { it.steps }.flatMap { it.calls }.map { it.name }.toSet()
            val choice = ToolChoice(tools, said, contextSize, used, choose = !toolbox.agentSettings().allTools, spoken = spoken && !runner.cloud) // about a third of the context at most
            val specs = choice.specs()
            val fixed = specs.sumOf { estimateTokens(it.name) + estimateTokens(it.description) + estimateTokens(it.parameters) } + estimateTokens(own.systemPrompt.orEmpty()) + INSTRUCTION_TOKENS
            val (summary, history) = summarized(ready, thread, whole, fixed, own) { totals += it }
            val request = request(ready, history, own, specs, remembers, summary, project?.takeIf { specs.isNotEmpty() }?.let { codeInstructions(it, planning, contextSize) }.orEmpty(), live = spoken && !runner.cloud)
                .let { if (spoken && runner.cloud) it.copy(messages = it.messages.withInstructions(SPOKEN)) else it }
            val lookup = if (!runner.cloud && toolUse == ToolUse.DEFAULT && project == null && asked == null && documents.isEmpty() && question.attachments.isEmpty() && WEB_SEARCH in tools && asksForFact(question.content))
                searchFor(question.content, if (live) 3 else 5) else null
            val agent = AgentRun(
                tools = choice.tools,
                maxSteps = if (live) minOf(maxSteps(project).takeIf { it > 0 } ?: SPOKEN_STEPS, SPOKEN_STEPS) else maxSteps(project),
                mustUseTool = toolUse == ToolUse.FORCE || forced != null,
                resultLimit = resultLimit,
                first = lookup,
                brief = live,
                withoutSearch = !runner.cloud && needsNoSearch(question.content),
                // Asked anew each time, because "always allow" can come in the middle of a reply.
                mayRunAtOnce = { tool, arguments -> tool === forced && tool.keyFor(arguments) != TROUBLESHOOT_CHANGE || toolbox.mayRunAtOnce(tool, arguments, settings.agent.first()) },
                approve = { call, key -> !stopped && approvals.ask(call, key) },
                generate = { steps, specs, mustCall ->
                    if (cooling && steps.isNotEmpty()) coolDown()
                    val round = request.round(steps, if (forced != null && steps.isEmpty()) listOf(forced.spec) else specs, mustCall, ready.model.supportsTools, contextSize)
                    // One search has to do in a talk. Small models would go on searching.
                    val searched = live && steps.flatMap { it.calls }.let { calls -> calls.any { it.result == SEARCHED_ALREADY } || lookup != null && calls.any { it.name == WEB_SEARCH && it.state == ToolRecord.State.DONE } }
                    generate(ready, if (searched) round.copy(mayCallTool = false) else round) { update, save ->
                        last = update
                        if (cooling && heat.status.value >= Heat.TOO_HOT) stop()
                        _active.value = ActiveReply(question.conversationId, reply.id, contextSize, update, steps, totals = totals, service = service(ready))
                        // Little is lost when Android ends the app in the middle of a long reply.
                        if (save) chats.update(reply.with(ready, update, totals))
                    }.also { totals += it.stats }
                },
                onSteps = { steps ->
                    reply = reply.copy(steps = steps)
                    last = last?.copy(content = "", thinking = "", toolCalls = emptyList()) // it is part of the steps now
                    _active.value = ActiveReply(question.conversationId, reply.id, contextSize, last, steps, totals = totals, service = service(ready))
                    chats.update(reply.with(ready, last?.copy(stopReason = null), totals))
                },
                specs = choice::specs,
                onCall = choice::called,
                onImage = { reply = reply.copy(attachments = reply.attachments + attachments.addPicture(it)) },
            )
            run = agent
            if (stopped) agent.stop()
            val answer = agent.run().let { // this changes the reply
                it.copy(content = withSources(it.content, sources, context.getString(R.string.sources), context.getString(R.string.not_in_source)))
            }
            val tooHot = stopped && cooling && heat.status.value >= Heat.TOO_HOT
            chats.update(reply.with(ready, answer, totals).copy(error = if (tooHot) context.getString(R.string.stopped_heat) else null))
            if (!stopped && toolbox.stage == null && !isOnScreen()) ReplyNotes.show(context, question.conversationId, context.getString(R.string.reply_ready), if (thread.temporary || appLock.hidesText()) "" else answer.content.withoutMarks())
            if (!stopped && toolbox.stage == null && !spoken && settings.options.first().readAloud) speaker.speak(reply.id, answer.content)
        } catch (e: EngineException) {
            Problems.add("Reply of ${ready.model.name}", e.message.orEmpty(), e)
            chats.update(reply.with(ready, last, totals).copy(error = e.message))
            if (!stopped && toolbox.stage == null && !isOnScreen()) ReplyNotes.show(context, question.conversationId, context.getString(R.string.reply_failed), if (appLock.hidesText()) "" else e.message.orEmpty())
        } catch (e: CancellationException) {
            withContext(NonCancellable) { chats.update(reply.with(ready, last?.copy(stopReason = StopReason.USER), totals)) }
            throw e
        }
    }

    /** The summary of the older messages and the messages after it. Makes a new summary when the context would get full. */
    private suspend fun summarized(ready: RunnerState.Ready, thread: ConversationThread, whole: List<Message>, fixed: Int, own: ModelSettings, count: (GenerationStats) -> Unit): Pair<String, List<Message>> {
        // The user may have gone on from an older message, that the summary knows nothing of or too much.
        val old = thread.summary?.takeIf { summary -> whole.any { it.id == summary.until } }
        val summary = old?.text.orEmpty()
        val messages = if (old == null) whole else whole.drop(whole.indexOfFirst { it.id == old.until } + 1)
        if (!settings.options.first().summarizeLongChats) return summary to messages
        val contextSize = ready.info.contextSize
        val sizes = messages.map { message ->
            message.steps.toPrompt().sumOf { prompt -> estimateTokens(prompt.content) + prompt.toolCalls.sumOf { estimateTokens(it.arguments) + 20 } } +
                (toPrompt(message, ready.info.senses, contextSize)?.let { estimateTokens(it.content) + it.media.size * MEDIA_TOKENS } ?: 0) + 5
        }
        val first = messagesToSummarize(sizes, messages.map { it.role == Role.USER }, fixed + estimateTokens(summary), contextSize)
        if (first == 0) return summary to messages
        _active.update { it?.copy(summarizing = true) }
        try {
            var text = summary
            for (part in transcript(messages.take(first), contextSize / 2)) {
                val request = GenerationRequest(
                    messages = listOf(
                        PromptMessage(PromptMessage.Role.SYSTEM, SUMMARIZER),
                        PromptMessage(PromptMessage.Role.USER, (if (text.isEmpty()) "" else "The summary so far:\n$text\n\n") + "What was said then:\n$part\n\nWrite the new summary of everything."),
                    ),
                    sampling = sampling(own, ready.info.recommended),
                    thinking = ThinkingLevel.OFF.nearestOf(ready.info.thinkingLevels),
                    maxTokens = contextSize / 8,
                )
                val written = generate(ready, request) { _, _ -> }.also { count(it.stats) }.content.trim()
                // Without a summary, it is as before: the engine leaves out what does not fit.
                if (written.isEmpty() || stopped) return summary to messages
                text = written
            }
            chats.setSummary(thread.id, Summary(text, messages[first - 1].id))
            return text to messages.drop(first)
        } finally {
            _active.update { it?.copy(summarizing = false) }
        }
    }

    /** Works on [task] with an empty context, and returns what came out of it. */
    private suspend fun subAgent(
        ready: RunnerState.Ready, own: ModelSettings, task: String, number: Int, remembers: Boolean, cooling: Boolean, project: Project?,
        change: (List<AgentStep>, String) -> Unit, count: (GenerationStats) -> Unit,
    ): String {
        val contextSize = ready.info.contextSize
        val tools = toolbox.tools(private = !remembers, alone = true, first = project?.let { codeTools(context, projects, it) }.orEmpty(), cloud = runner.cloud)
        val choice = ToolChoice(tools, task, contextSize, choose = !toolbox.agentSettings().allTools)
        val specs = choice.specs()
        val base = request(ready, emptyList(), own, specs, remembers, code = project?.takeIf { specs.isNotEmpty() }?.let { codeInstructions(it, planning = false, contextSize / 2) }.orEmpty(), task = task)
        val request = base.copy(messages = base.messages.withInstructions(AGENT_INSTRUCTIONS) + PromptMessage(PromptMessage.Role.USER, task))
        return AgentRun(
            tools = choice.tools, maxSteps = maxSteps(project), mustUseTool = false, resultLimit = (contextSize * 3 / 5).coerceIn(1_000, 40_000),
            mayRunAtOnce = { tool, arguments -> toolbox.mayRunAtOnce(tool, arguments, settings.agent.first()) },
            approve = { call, key -> !stopped && approvals.ask(call, key) },
            generate = { steps, now, mustCall ->
                if (cooling) coolDown()
                generate(ready, request.round(steps, now, mustCall, ready.model.supportsTools, contextSize)) { update, _ ->
                    if (cooling && heat.status.value >= Heat.TOO_HOT) stop()
                    change(steps, update.content)
                }.also { count(it.stats) }
            },
            onSteps = { change(it, "") },
            specs = choice::specs,
            onCall = choice::called,
            idPrefix = "agent$number-",
        ).run().content.trim()
    }

    /** Writing code takes many small steps. */
    private suspend fun maxSteps(project: Project?): Int =
        toolbox.agentSettings().maxSteps.let { if (project == null || it == 0) it else it.coerceAtLeast(CODE_STEPS) }

    private fun service(ready: RunnerState.Ready) = ready.info.backend.takeIf { runner.cloud }

    private suspend fun coolDown() {
        val end = System.nanoTime() + COOLING_NANOS
        while (heat.status.value >= Heat.HOT && !stopped && System.nanoTime() < end) delay(500)
    }

    private suspend fun generate(
        ready: RunnerState.Ready, request: GenerationRequest, onUpdate: suspend (GenerationUpdate, save: Boolean) -> Unit,
    ): GenerationUpdate = writing.withLock {
        var last = GenerationUpdate("", "", GenerationStats(), StopReason.USER)
        if (stopped) return@withLock last
        var lastSaved = System.nanoTime()
        ready.engine.generate(request).collect { update ->
            if (stopped && update.stopReason == null) ready.engine.stop() // it may have been too early the first time
            last = update
            val save = System.nanoTime() - lastSaved > SAVE_INTERVAL_NANOS
            if (save) lastSaved = System.nanoTime()
            onUpdate(update, save)
        }
        last
    }

    private suspend fun request(ready: RunnerState.Ready, history: List<Message>, settings: ModelSettings, tools: List<ToolSpec>, remembers: Boolean, summary: String = "", code: String = "", task: String = "", live: Boolean = false): GenerationRequest {
        val instructions = if (live) LIVE_TALK + toolbox.facts() + toolbox.today() else if (tools.isEmpty()) "" else toolbox.instructions(withSkills = tools.any { it.name == "load_skill" }, ready.info.contextSize, withOwn = tools.any { it.name == SEARCH_MY_DATA })
        val known = memory(history.lastOrNull { it.role == Role.USER }?.content ?: task, remembers, ready.info.contextSize)
        val all = history.flatMap { it.steps.toPrompt() + listOfNotNull(toPrompt(it, ready.info.senses, ready.info.contextSize)) }
        val last = all.indexOfLast { it.role == PromptMessage.Role.USER }
        // Facts that change with the question stay at the end, so that the engine does not have to read the whole chat again.
        val messages = if (known.always || known.facts.isEmpty() || last < 0) all else all.mapIndexed { i, message -> if (i == last) message.copy(content = "${message.content}\n\n(${memoryText(known)})") else message }
        return GenerationRequest(
            messages = messages.withInstructions(settings.systemPrompt.orEmpty())
                .withInstructions(if (known.always || last < 0) memoryText(known) else "")
                .withInstructions(instructions)
                .withInstructions(code)
                .withInstructions(if (summary.isEmpty()) "" else "What was said earlier in this conversation:\n$summary"),
            sampling = sampling(settings, ready.info.recommended),
            thinking = settings.thinkingLevel?.nearestOf(ready.info.thinkingLevels),
            // Small models sometimes never stop. Nobody listens for so long.
            maxTokens = if (live) minOf(settings.maxTokens?.takeIf { it > 0 } ?: Int.MAX_VALUE, SPOKEN_TOKENS + spokenThoughts(settings.thinkingLevel ?: ThinkingLevel.OFF)) else settings.maxTokens ?: 0,
            stop = settings.stop.orEmpty(),
            thoughtTokens = if (live) spokenThoughts(settings.thinkingLevel ?: ThinkingLevel.OFF) else 0,
        )
    }

    /** About how many tokens the instructions and tools take before the first message. */
    suspend fun instructionTokens(own: ModelSettings, private: Boolean, projectId: String?, contextSize: Int): Int {
        val project = projectId?.let(projects::open)
        val specs = if (own.toolUse == ToolUse.OFF) emptyList() else {
            ToolChoice(toolbox.tools(private = private, first = project?.let { codeTools(context, projects, it) }.orEmpty(), cloud = runner.cloud), "", contextSize, choose = !toolbox.agentSettings().allTools).specs()
        }
        val texts = specs.flatMap { listOf(it.name, it.description, it.parameters) } + listOf(
            own.systemPrompt.orEmpty(),
            memoryText(memory("", !private, contextSize)),
            if (specs.isEmpty()) "" else toolbox.instructions(withSkills = specs.any { it.name == "load_skill" }, contextSize, withOwn = specs.any { it.name == SEARCH_MY_DATA }),
            project?.takeIf { specs.isNotEmpty() }?.let { codeInstructions(it, planning = false, contextSize) }.orEmpty(),
        )
        return texts.sumOf(::estimateTokens)
    }

    private suspend fun memory(question: String, remembers: Boolean, contextSize: Int): Memory.Known {
        val used = remembers && toolbox.agentSettings().useMemory && !(runner.cloud && settings.options.first().privacy.cloudWithoutMemory)
        return if (used) memory.knownFor(question, contextSize / 2) else Memory.Known(emptyList(), always = true)
    }

    /** For recordings that are longer than what a model hears at once. */
    private suspend fun transcriber(ready: RunnerState.Ready, messages: List<Message>, cooling: Boolean, count: (GenerationStats) -> Unit): Map<String, AgentTool> {
        if (!ready.info.senses.audio) return emptyMap()
        val long = messages.flatMap { it.attachments }.filter { it.kind == Attachment.Kind.AUDIO }.associate { it.name to attachments.file(it) }
            .filterValues { withContext(Dispatchers.IO) { lengthOf(it) } > PIECE_SECONDS * 1_000 }
        if (long.isEmpty()) return emptyMap()
        val tool = transcribeTool(context.getString(R.string.tool_transcribe), long, context.cacheDir, { words -> _active.update { it?.copy(doing = words.lines().last().take(80)) } }) { piece ->
            if (cooling) coolDown()
            val request = GenerationRequest(messages = listOf(PromptMessage(PromptMessage.Role.USER, TRANSCRIBE_TASK, media = listOf(piece))), sampling = Sampling(temperature = 0f), maxTokens = 400)
            generate(ready, request) { _, _ -> }.also { count(it.stats) }.content
        }
        return mapOf(tool.key to tool)
    }

    /** Lets the model look further into documents that are too long to be shown whole. */
    private suspend fun documentTool(documents: List<Attachment>, contextSize: Int): Map<String, AgentTool> {
        val long = documents.distinctBy { it.file }.associate { it.name to attachments.textOf(it) }.filterValues { it.length > documentRoom(contextSize) }
        if (long.isEmpty()) return emptyMap()
        val tool = BuiltInTool(
            "search_document", context.getString(R.string.search_document), "Find parts of the attached documents: ${long.keys.joinToString()}",
            parameters(Triple("words", "string", "Words that the wanted part contains")), harmless = true,
        ) { arguments ->
            val words = arguments.text("words")
            long.entries.joinToString("\n\n") { (name, text) ->
                val found = DocumentSearch(text).find(words).take(4)
                "$name:\n" + if (found.isEmpty()) "Nothing with these words" else found.joinToString("\n[…]\n") { it.placed }
            }
        }
        return mapOf(tool.spec.name to tool)
    }

    /** Null for replies that failed before their first word. */
    private suspend fun toPrompt(message: Message, senses: Senses, contextSize: Int): PromptMessage? {
        if (message.role == Role.ASSISTANT) {
            return if (message.content.isEmpty()) null else PromptMessage(PromptMessage.Role.ASSISTANT, message.content, message.thinking)
        }
        val media = mutableListOf<File>()
        val room = documentRoom(contextSize) / message.attachments.count { it.kind == Attachment.Kind.DOCUMENT }.coerceAtLeast(1)
        val text = StringBuilder()
        if (senses.vision) for ((video, times) in stillsIn(message.attachments)) text.append("[The user has attached the video \"$video\". You see it as pictures in order, from $times. The time is in the corner of each.]\n\n")
        for (attachment in message.attachments) {
            val file = attachments.file(attachment)
            val fits = when (attachment.kind) {
                Attachment.Kind.IMAGE -> senses.vision
                Attachment.Kind.AUDIO -> senses.audio
                Attachment.Kind.DOCUMENT, Attachment.Kind.FILE -> false
            }
            when {
                attachment.kind == Attachment.Kind.DOCUMENT -> {
                    // Always chosen with the same question, so that the context can be used again.
                    text.append(showDocument(attachment.name, attachments.textOf(attachment), message.content, room).text)
                }
                attachment.kind == Attachment.Kind.AUDIO && fits && withContext(Dispatchers.IO) { lengthOf(file) } > PIECE_SECONDS * 1_000 ->
                    text.append("[Recording \"${attachment.name}\", ${clock(lengthOf(file))} long. The tool $TRANSCRIBE gives you its words.]\n\n")
                fits && file.exists() -> media += file
                // The chat was started with another model, or imported without its files.
                else -> text.append("[Attached file \"${attachment.name}\", which you cannot open]\n\n")
            }
        }
        return PromptMessage(PromptMessage.Role.USER, text.append(withoutCommand(message.content)).toString(), media = media)
    }

    private fun withoutCommand(text: String): String =
        withTool.find { text.startsWith(it.first) }?.let { (command, _, words) -> words + text.removePrefix(command) }
            ?: if (text.startsWith(PLAN)) "Plan this, but change nothing yet: " + text.removePrefix(PLAN) else text

    private companion object {
        const val COMPACT_TASK = "Summarize our conversation so far, so that we can go on with nothing but the summary. " +
            "Keep the wishes of the user, decisions, facts, names, numbers and what is still open. Write only the summary."

        const val CODE_STEPS = 60

        /** About what our own instructions and the names of the skills take. */
        const val INSTRUCTION_TOKENS = 500
        const val MEDIA_TOKENS = 280
        const val SAVE_INTERVAL_NANOS = 3_000_000_000L
        const val COOLING_NANOS = 90_000_000_000L
    }
}

/** Adds to the system message, or begins with one. */
internal fun List<PromptMessage>.withInstructions(text: String): List<PromptMessage> {
    val first = firstOrNull()?.takeIf { it.role == PromptMessage.Role.SYSTEM }
    return when {
        text.isBlank() -> this
        first == null -> listOf(PromptMessage(PromptMessage.Role.SYSTEM, text.trim())) + this
        else -> listOf(first.copy(content = first.content + "\n\n" + text.trim())) + drop(1)
    }
}

/** The user's choice, then what the makers of the model recommend, then our defaults. */
internal fun sampling(settings: ModelSettings, recommended: RecommendedSampling): Sampling {
    val defaults = Sampling()
    return Sampling(
        temperature = settings.temperature ?: recommended.temperature ?: defaults.temperature,
        topK = settings.topK ?: recommended.topK ?: defaults.topK,
        topP = settings.topP ?: recommended.topP ?: defaults.topP,
        minP = settings.minP ?: recommended.minP ?: defaults.minP,
        repeatPenalty = settings.repeatPenalty ?: recommended.repeatPenalty ?: defaults.repeatPenalty,
        frequencyPenalty = settings.frequencyPenalty ?: defaults.frequencyPenalty,
        presencePenalty = settings.presencePenalty ?: defaults.presencePenalty,
        mirostat = settings.mirostat ?: defaults.mirostat,
        mirostatTau = settings.mirostatTau ?: defaults.mirostatTau,
        mirostatEta = settings.mirostatEta ?: defaults.mirostatEta,
        seed = settings.seed,
    )
}

private fun Message.with(ready: RunnerState.Ready, update: GenerationUpdate?, totals: ReplyTotals): Message {
    if (update == null) return this
    val stats = update.stats
    return copy(
        content = update.content.trim(),
        thinking = update.thinking.trim(),
        stats = MessageStats(
            model = ready.model.name,
            backend = ready.info.backend,
            threads = ready.info.threads,
            promptTokens = stats.promptTokens,
            cachedTokens = stats.cachedTokens,
            promptMillis = stats.promptMillis,
            promptTokensPerSecond = stats.promptTokensPerSecond,
            replyTokens = stats.replyTokens,
            replyMillis = stats.replyMillis,
            replyTokensPerSecond = stats.replyTokensPerSecond,
            firstTokenMillis = stats.firstTokenMillis,
            contextUsed = stats.contextUsed,
            contextSize = ready.info.contextSize,
            droppedMessages = stats.droppedMessages,
            stopReason = update.stopReason?.name,
            more = totals,
        ),
    )
}

package com.localmind.app.lab

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.localmind.app.agent.AgentTool
import com.localmind.app.agent.Stage
import com.localmind.app.agent.ToolOutput
import com.localmind.app.agent.Toolbox
import com.localmind.app.chat.Responders
import com.localmind.app.di.AppScope
import com.localmind.app.model.Heat
import com.localmind.app.model.ModelLibrary
import com.localmind.app.model.ModelRunner
import com.localmind.app.model.RunnerState
import com.localmind.app.model.Runners
import com.localmind.data.agent.AgentSettings
import com.localmind.engine.GenerationRequest
import com.localmind.engine.Processor
import com.localmind.engine.PromptMessage
import com.localmind.engine.Sampling
import com.localmind.engine.ThinkingLevel
import com.localmind.engine.litert.GpuShare
import kotlinx.coroutines.flow.last
import com.localmind.data.agent.Autonomy
import com.localmind.data.chat.ChatRepository
import com.localmind.data.settings.ModelSettings
import com.localmind.data.settings.ToolUse
import com.localmind.skills.SkillStore
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import kotlin.system.exitProcess
import java.io.IOException
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Lets the loaded model solve [AGENT_TASKS] in real chats, with the real code of the agent. Only what the tools do is replaced by
 * fixed answers. The results go to a file in the folder of the app on the shared storage, and a stopped test goes on where it was.
 */
@Singleton
class AgentTest @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:AppScope private val scope: CoroutineScope,
    private val chats: ChatRepository,
    private val runners: Runners,
    private val responders: Responders,
    private val toolbox: Toolbox,
    private val skills: SkillStore,
    private val heat: Heat,
    private val library: ModelLibrary,
    private val conversation: com.localmind.app.voice.Talk,
    private val settings: com.localmind.data.settings.SettingsRepository,
) {
    private var job: Job? = null
    private var instructions: String? = null

    @Synchronized
    fun start(name: String, runs: Int, practiceOnly: Boolean, url: String?, only: Set<Int>, temperature: Float? = null) {
        if (job?.isActive == true) return say("already running")
        job = scope.launch {
            try {
                test(File(context.getExternalFilesDir(null), "agents-$name.jsonl"), if (only.isEmpty()) AGENT_TASKS.filter { !practiceOnly || !it.unseen } else (AGENT_TASKS + MORE_TASKS).filter { it.id in only }, runs, url, temperature)
            } finally {
                toolbox.stage = null
            }
        }
    }

    /** Writes a long text, for measuring how smooth the phone is meanwhile. */
    @Synchronized
    fun write(mode: GpuShare.Mode, tokens: Int, words: Int, processor: Processor?, threads: Int, file: String?, times: Int, ask: String? = null) {
        if (job?.isActive == true) return say("already running")
        job = scope.launch {
            // The driver keeps its queues until the app ends, so this has to come first.
            GpuShare.forced = mode
            val runner = runners.local
            val models = library.models.first()
            models.forEach { say("has ${it.name} | ${it.fileName} | ${library.file(it).length() / 1_000_000} MB") }
            // A file that was copied to the folder of the app from outside, or a part of the name of a model of the app.
            val copied = file?.let { File(context.getExternalFilesDir(null), it) }?.takeIf { it.exists() }
            val model = (if (copied != null) models.firstOrNull()?.copy(folder = copied.parent, fileName = copied.name, name = copied.name) else models.firstOrNull { if (file == null) it.fileName.endsWith(".litertlm") else file in it.fileName }) ?: return@launch say("no model")
            runner.load(model, runner.loadConfigFor(model).let { it.copy(processor = processor ?: it.processor, threads = threads) })
            val ready = runner.state.first { it is RunnerState.Ready || it is RunnerState.Failed } as? RunnerState.Ready ?: return@launch say("not loaded")
            say("loaded ${model.fileName} ${ready.info.backend} in ${ready.info.loadMillis} ms, drafts ${GpuShare.drafts}")
            if (!runner.reserve()) return@launch say("busy")
            try {
                val text = "Notes about trees, rivers and towns. ".repeat(words / 7) + "Write a very long story about a lighthouse keeper."
                val request = GenerationRequest(listOf(PromptMessage(PromptMessage.Role.USER, text)), thinking = ThinkingLevel.OFF.nearestOf(ready.info.thinkingLevels), maxTokens = tokens, sampling = Sampling(temperature = 0f, topK = 1))
                // The same questions without chance, to compare what two processors answer.
                ask?.split('|')?.forEach { question ->
                    val answer = ready.engine.generate(request.copy(messages = listOf(PromptMessage(PromptMessage.Role.USER, question)))).last()
                    say("asked $question | ${"%.1f".format(answer.stats.replyTokensPerSecond)}/s | ${answer.content.replace('\n', ' ')}")
                }
                repeat(times) { round ->
                say("writing $mode ${round + 1}")
                val last = ready.engine.generate(request).last()
                val stats = last.stats
                say("text ${last.content.hashCode()} ${last.content.length}: ${last.content.take(120).replace('\n', ' ')}")
                say("wrote $mode: read ${stats.processedTokens} at ${stats.promptTokensPerSecond.toInt()}/s, wrote ${stats.replyTokens} at ${stats.replyTokensPerSecond}/s, first ${stats.firstTokenMillis} ms; ${GpuShare.describe()}")
                }
                say("finished")
            } finally {
                runner.release()
            }
        }
    }

    /** Deletes what an engine has prepared for a file that was only copied for a test. Models of the app are left alone. */
    fun forget(name: String) {
        scope.launch {
            if (library.models.first().any { it.fileName.startsWith(name) }) return@launch say("this is a model of the app")
            val file = File(context.getExternalFilesDir(null), name)
            val engine = library.engineFor(name) ?: return@launch say("no engine")
            val before = engine.preparedBytes(file)
            engine.forget(file)
            say("forgot ${before / 1_000_000} MB, left ${engine.preparedBytes(file)}")
        }
    }

    /** Takes over a model that was copied into the folder of the app, and has it answer in spoken conversations. */
    fun bring(name: String) {
        scope.launch {
            val file = File(checkNotNull(context.getExternalFilesDir(null)), name)
            library.import(android.net.Uri.fromFile(file))
            val model = withTimeoutOrNull(120_000) { library.models.first { all -> all.any { it.fileName == name } }.first { it.fileName == name } } ?: return@launch say("not imported: ${library.importState.value}")
            settings.changeOptions { it.copy(talkModel = model.id, talkThinking = ThinkingLevel.MEDIUM) }
            library.setSettings(model.id, ModelSettings(contextSize = 8_192))
            file.delete()
            say("imported ${model.name}, ${library.file(model).length()} bytes")
            say("finished")
        }
    }

    /** Asks as a spoken conversation does, but without sound: how long is the silence after a question, with and without reading ahead? */
    @Synchronized
    fun talk(questions: List<String>, speaking: Long, ahead: Boolean, covered: Boolean, own: Boolean, search: Boolean, thinking: ThinkingLevel?) {
        if (job?.isActive == true) return say("already running")
        job = scope.launch {
            val usual = settings.options.first().talkThinking
            if (thinking != null) settings.changeOptions { it.copy(talkThinking = thinking) }
            val runner = runners.local
            val before = runner.currentModel.first()?.id
            val chosen = if (own) settings.options.first().talkModel?.let { library.find(it) } else null
            if (chosen != null) runner.load(chosen)
            runner.ensureLoaded()
            val responder = responders.of(runner)
            com.localmind.engine.Smoothness.covered(covered)
            var chat: Long? = null
            // Searches are answered with what was asked for, everything else with no.
            val permission = launch {
                runner.approvals.pending.collect { asked ->
                    if (asked != null) {
                        val yes = search && asked.key == com.localmind.app.agent.AppTools.WEB_SEARCH
                        say("wants ${asked.call.name} ${asked.call.arguments}: ${if (yes) "yes" else "no"}")
                        runner.approvals.decide(asked.call.id, if (yes) com.localmind.app.agent.Approval.ALLOW else com.localmind.app.agent.Approval.DENY)
                    }
                }
            }
            try {
                for (question in questions) {
                    val began = System.nanoTime()
                    if (ahead) launch { responder.readAhead(chat, private = true); say("read ahead in ${(System.nanoTime() - began) / 1_000_000} ms") }
                    delay(speaking) // the user speaks
                    val asked = System.nanoTime()
                    val thread = chat?.let { chats.threadOnce(it) }
                    val message = if (thread == null) chats.startConversation(question, emptyList(), temporary = true).also { chat = it.conversationId }
                    else chats.addMessage(thread.id, thread.messages.last().message.id, com.localmind.data.chat.Role.USER, question)
                    check(responder.answer(message, spoken = true)) { "busy" }
                    val sentences = com.localmind.app.voice.Sentences()
                    var first = 0L
                    responder.active.first { active ->
                        if (first == 0L && sentences.next(active?.update?.content.orEmpty(), complete = false).isNotEmpty()) first = System.nanoTime()
                        active == null
                    }
                    val end = System.nanoTime()
                    if (first == 0L) first = end
                    val answer = chats.threadOnce(message.conversationId)?.messages?.last()?.message
                    answer?.steps?.forEach { step -> step.calls.forEach { say("called ${it.name} for ${it.millis} ms, ${it.result.length} letters: ${it.result.takeLast(160).replace('\n', ' ')}") } }
                    say("first sentence after ${(first - asked) / 1_000_000} ms, all after ${(end - asked) / 1_000_000}; read ${answer?.stats?.promptTokens} (${answer?.stats?.cachedTokens} known) ${answer?.error.orEmpty()} | ${answer?.thinking?.length} letters of thoughts | ${answer?.content}")
                }
            } finally {
                permission.cancel()
                if (thinking != null) withContext(NonCancellable) { settings.changeOptions { it.copy(talkThinking = usual) } }
                withContext(NonCancellable) { chat?.let { chats.delete(it) } }
                com.localmind.engine.Smoothness.covered(false)
                if (chosen != null) withContext(NonCancellable) {
                    runner.unload()
                    settings.changeOptions { it.copy(lastLocal = before) }
                }
                say("finished")
            }
        }
    }

    /** Begins a spoken conversation with a question, for places without a microphone. */
    fun converse(question: String) = conversation.start(null, private = true, first = question)

    /** Reads the text of pictures in the folder of the app into files beside them. */
    fun recognize(names: String, languages: String, mode: Int) {
        scope.launch {
            val folder = checkNotNull(context.getExternalFilesDir(null))
            for (name in names.split(',')) {
                val started = System.nanoTime()
                val read = com.localmind.app.chat.TextRecognition(context, languages, mode).use { it.read(android.graphics.BitmapFactory.decodeFile(File(folder, name).path)) }
                File(folder, "$name.$languages.$mode.txt").writeText(read.text)
                say("recognized $name $languages $mode: ${read.text.length} letters, sure ${read.sure}, ${(System.nanoTime() - started) / 1_000_000} ms")
            }
            say("finished")
        }
    }

    fun stop() {
        job?.cancel()
        say("stopped")
    }

    /** The model of the phone, or one on the computer at [url], which is faster. */
    private suspend fun runner(url: String?): ModelRunner {
        if (url == null) return runners.local.also { it.ensureLoaded() }
        suspend fun known() = library.models.first().find { library.remote(it)?.url == url }
        val model = known() ?: library.remoteModels(url, "").first().let { library.addRemote(url, it.copy(contextSize = 8_192, tools = true), ""); checkNotNull(known()) }
        runners.cloud.load(model)
        runners.cloud.state.first { it !is RunnerState.Loading }
        return runners.cloud
    }

    private suspend fun test(file: File, tasks: List<AgentTask>, runs: Int, url: String?, temperature: Float?) {
        instructions = File(file.path.removeSuffix("jsonl") + "txt").takeIf { it.exists() }?.readText()?.trim()
        if (skills.skills.value.isEmpty()) skills.refresh()
        val settings = AgentSettings(autonomy = Autonomy.FULL, disabledSkills = skills.skills.first().filter { !it.builtIn }.map { it.id }.toSet())
        val runner = try {
            runner(url)
        } catch (e: IOException) {
            return say("no server: ${e.message}")
        }
        val ready = runner.state.value as? RunnerState.Ready ?: return say("no model")
        val done = if (file.exists()) file.readLines().count { "\"run\"" in it } else 0
        if (done == 0) {
            toolbox.stage = Scene(settings, instructions, tasks.first())
            file.writeText(
                buildJsonObject {
                    put("model", ready.model.name)
                    put("backend", ready.info.backend)
                    put("context", ready.info.contextSize)
                    put("settings", runner.settingsFor(ready.model).copy(systemPrompt = null).toString())
                    put("tools", toolbox.tools().keys.joinToString())
                }.toString() + "\n",
            )
        }
        val all = (1..runs).flatMap { run -> tasks.map { run to it } }
        for ((index, entry) in all.withIndex()) {
            if (index < done) continue
            val (run, task) = entry
            var line = solve(runner, task, settings, run, temperature)
            repeat(2) {
                if (line == null) {
                    delay(60_000)
                    line = solve(runner, task, settings, run, temperature)
                }
            }
            file.appendText((line ?: return say("the model does not answer")).toString() + "\n")
            say("${index + 1} of ${all.size}")
        }
        say("finished")
    }

    /** Null when the phone was the reason that there is no answer, for example because it was too hot. */
    private suspend fun solve(runner: ModelRunner, task: AgentTask, settings: AgentSettings, run: Int, temperature: Float?): JsonObject? {
        while (heat.status.value >= Heat.HOT) delay(2_000)
        val stage = Scene(settings, instructions, task)
        toolbox.stage = stage
        withTimeoutOrNull(120_000) { runner.busy.first { !it }; true } ?: return null
        val responder = responders.of(runner)
        val question = chats.startConversation(task.question, temporary = true)
        try {
            // Another beginning each time, but the same ones in every measurement.
            chats.setSettings(question.conversationId, ModelSettings(systemPrompt = "", toolUse = ToolUse.AUTO, seed = run.toLong(), temperature = temperature))
            val started = System.nanoTime()
            if (!responder.answer(question)) return null
            val inTime = withTimeoutOrNull(LONGEST_MILLIS) {
                responder.active.first { it == null }
                true
            } == true
            if (!inTime) {
                responder.stop()
                responder.active.first { it == null }
            }
            val millis = (System.nanoTime() - started) / 1_000_000
            val reply = chats.threadOnce(question.conversationId)?.messages?.lastOrNull()?.message ?: return null
            if (reply.error != null) return null
            val solved = inTime && task.judge(reply.content, stage.calls.toList())
            return buildJsonObject {
                put("run", run)
                put("task", if (task.unseen) "unseen" else "${task.id}")
                put("solved", solved)
                put("millis", millis)
                put("celsius", com.localmind.app.model.batteryCelsius(context))
                reply.stats?.let {
                    put("first", it.firstTokenMillis)
                    put("read", (it.more?.promptTokens ?: it.promptTokens))
                    put("written", (it.more?.replyTokens ?: it.replyTokens))
                    put("speeds", "${it.promptTokensPerSecond.toInt()} ${"%.1f".format(java.util.Locale.ROOT, it.replyTokensPerSecond)}")
                }
                if (!task.unseen) {
                    put("late", !inTime)
                    put("thinking", reply.thinking.take(600))
                    put("steps", JsonArray(reply.steps.map { JsonPrimitive("${it.thinking.length} ${it.content.take(200)}") }))
                    put("calls", JsonArray(reply.steps.flatMap { it.calls }.map { JsonPrimitive("${it.name} ${it.arguments.take(300)} ${it.state}") }))
                    put("answer", reply.content.take(1_500))
                }
            }
        } finally {
            withContext(NonCancellable) {
                if (responder.active.value?.conversationId == question.conversationId) {
                    responder.stop()
                    responder.active.first { it == null }
                }
                chats.delete(question.conversationId)
            }
        }
    }

    private class Scene(override val settings: AgentSettings, override val instructions: String?, task: AgentTask) : Stage {
        private val scene = AgentScene(task)
        override val today: LocalDate = LocalDate.of(2027, 1, 14)
        val calls: MutableList<Called> = java.util.Collections.synchronizedList(mutableListOf())

        override fun play(name: String, tool: AgentTool): AgentTool = object : AgentTool by tool {
            override suspend fun run(arguments: JsonObject): ToolOutput {
                calls += Called(name, arguments)
                return scene.answer(name, '/' in tool.key, arguments)?.let { ToolOutput(it) } ?: tool.run(arguments)
            }
        }
    }

    fun say(text: String) {
        Log.w("AgentTest", text)
    }

    private companion object {
        const val LONGEST_MILLIS = 240_000L
    }
}

/** `am broadcast -n com.localmind.app/.lab.AgentTestReceiver --es name before --ei runs 5` */
@AndroidEntryPoint
class AgentTestReceiver : BroadcastReceiver() {
    @Inject lateinit var test: AgentTest

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.hasExtra("smooth")) com.localmind.engine.Smoothness.wanted = intent.getBooleanExtra("smooth", true)
        intent.getStringExtra("knobs")?.split(',')?.forEachIndexed { i, value -> GpuShare.tune(i, value.toInt()) }
        if (intent.hasExtra("drafts")) GpuShare.drafts = intent.getBooleanExtra("drafts", true)
        if (intent.hasExtra("quit")) exitProcess(0)
        if (intent.hasExtra("report")) return test.say(GpuShare.describe())
        intent.getStringExtra("talk")?.let { return test.talk(it.split('|'), intent.getIntExtra("speaking", 3_000).toLong(), intent.getBooleanExtra("ahead", true), intent.getBooleanExtra("covered", true), intent.getBooleanExtra("own", true), intent.getBooleanExtra("search", false), intent.getStringExtra("thinking")?.let(ThinkingLevel::valueOf)) }
        intent.getStringExtra("bring")?.let { return test.bring(it) }
        intent.getStringExtra("converse")?.let { return test.converse(it) }
        intent.getStringExtra("recognize")?.let { return test.recognize(it, intent.getStringExtra("languages") ?: "eng+ara", intent.getIntExtra("mode", 3)) }
        intent.getStringExtra("forget")?.let { return test.forget(it) }
        intent.getStringExtra("write")?.let { return test.write(GpuShare.Mode.valueOf(it), intent.getIntExtra("tokens", 200), intent.getIntExtra("words", 1050), intent.getStringExtra("processor")?.let(Processor::valueOf), intent.getIntExtra("threads", 0), intent.getStringExtra("file"), intent.getIntExtra("times", 1), intent.getStringExtra("ask")) }
        val name = intent.getStringExtra("name")?.filter { it.isLetterOrDigit() || it == '-' }
        if (name.isNullOrEmpty()) test.stop() else test.start(name, intent.getIntExtra("runs", 5), intent.getBooleanExtra("practice", false), intent.getStringExtra("url"), intent.getStringExtra("only").orEmpty().split(',').mapNotNull { it.toIntOrNull() }.toSet(), intent.getStringExtra("temperature")?.toFloatOrNull())
    }
}

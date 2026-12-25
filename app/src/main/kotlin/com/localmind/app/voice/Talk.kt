package com.localmind.app.voice

import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.update
import com.localmind.data.chat.ToolRecord
import com.localmind.app.chat.ActiveReply
import com.localmind.app.agent.AppTools
import com.localmind.app.remote.isRemote
import com.localmind.data.chat.Attachment
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import com.localmind.app.R
import com.localmind.app.agent.Approval
import com.localmind.app.agent.isLookingUp
import com.localmind.app.chat.Responders
import com.localmind.app.di.AppScope
import com.localmind.app.model.ModelLibrary
import com.localmind.app.model.ModelRunner
import com.localmind.app.model.RunnerState
import com.localmind.app.model.Runners
import com.localmind.app.privacy.seemsSecret
import com.localmind.data.chat.ChatRepository
import com.localmind.data.chat.Message
import com.localmind.data.chat.Role
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** What a spoken conversation is doing. */
sealed interface TalkState {
    data object Off : TalkState
    /** [heard] so far. */
    data class Listening(val heard: String = "") : TalkState
    /** [detail] is what it searches for, or the tool that it uses. */
    data class Thinking(val question: String, val doing: Doing = Doing.STARTING, val detail: String = "") : TalkState
    data class Speaking(val sentence: String) : TalkState
    /** A tool waits for the user's yes; [aloud] when saying it is enough. */
    data class Asking(val tool: String, val aloud: Boolean) : TalkState
    /** Goes on when the user wants it to. */
    data class Paused(val reason: String? = null) : TalkState
}

/** What keeps the user waiting. */
enum class Doing { STARTING, READING, THINKING, SEARCHING, READING_PAGE, USING_TOOL, READING_RESULT, WRITING }

/** What the model is doing at the moment, and with what. */
internal fun doing(active: ActiveReply): Pair<Doing, String> {
    val running = active.steps.lastOrNull()?.calls?.firstOrNull { it.state == ToolRecord.State.RUNNING }
    if (running != null) {
        fun argument(name: String) = runCatching { (Json.parseToJsonElement(running.arguments) as JsonObject)[name]?.jsonPrimitive?.content }.getOrNull().orEmpty()
        return when (running.name) {
            AppTools.WEB_SEARCH -> Doing.SEARCHING to argument("query")
            AppTools.READ_PAGE -> Doing.READING_PAGE to argument("url").substringAfter("://").substringBefore('/')
            else -> Doing.USING_TOOL to running.title
        }
    }
    val update = active.update
    return when {
        !update?.content.isNullOrBlank() -> Doing.WRITING
        !update?.thinking.isNullOrBlank() -> Doing.THINKING
        active.steps.isNotEmpty() -> Doing.READING_RESULT
        else -> Doing.READING
    } to ""
}

/**
 * A spoken conversation. It listens until the user makes a pause, and reads each sentence of the reply as soon as it is written.
 * The user can interrupt with a tap, or by speaking when they have switched that on.
 */
@Singleton
class Talk @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:AppScope private val scope: CoroutineScope,
    private val chats: ChatRepository,
    private val responders: Responders,
    private val runners: Runners,
    private val settings: SettingsRepository,
    private val voice: TalkVoice,
    private val library: ModelLibrary,
) {
    /** How loud the user is, from 0 to 1. */
    val level: StateFlow<Float> get() = ear.level

    /** Goes up with each word of the phone. */
    val words: StateFlow<Int> get() = voice.words

    private val _state = MutableStateFlow<TalkState>(TalkState.Off)
    val state: StateFlow<TalkState> = _state.asStateFlow()

    /** Milliseconds from the end of the user's sentence, as the recogniser reports it, to the first word of the reply. */
    private val _delay = MutableStateFlow<Long?>(null)
    val delay: StateFlow<Long?> = _delay.asStateFlow()

    private val _chatId = MutableStateFlow<Long?>(null)
    val chatId: StateFlow<Long?> = _chatId.asStateFlow()

    private var private = false

    /** They go with the first question. */
    private var files = emptyList<Attachment>()
    private var job: Job? = null
    private var error: String? = null
    private var hearing: CompletableDeferred<String?>? = null
    private val ear = SpeechInput(context) {
        error = it
        hearing?.complete(null)
    }
    private val audio = context.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS) pause() }
        .build()

    /** In the chat [id], or in a new one that is kept from the memory when it is [private]. It answers [first], or listens. */
    fun start(id: Long?, private: Boolean = false, files: List<Attachment> = emptyList(), first: String? = null) {
        _chatId.value = id
        this.private = private
        _delay.value = null
        this.files = files
        go(first)
    }

    /** The next conversation is a new one. */
    fun forget() {
        _chatId.value = null
    }

    private fun go(first: String? = null) {
        val before = job
        job = scope.launch(Dispatchers.Main.immediate) {
            before?.cancelAndJoin()
            audio.requestAudioFocus(focus)
            // It can load while the user speaks.
            launch { warmUp() }
            launch { voice.prepare(language()) }
            var next = first
            try {
                while (true) {
                    val question = next ?: listen() ?: break
                    next = reply(question)
                }
            } catch (e: TalkFailure) {
                error = e.message
            }
            quiet()
            _state.value = TalkState.Paused(error)
            error = null
        }
    }

    private val _runner = MutableStateFlow(runners.local)

    /** The one that answers. The user is asked about some of its tools. */
    val runner: StateFlow<ModelRunner> = _runner.asStateFlow()

    /** The model of the chats, while another one answers here. */
    private var before: Long? = null

    /** Loads the model for conversations, if the user has chosen one, or else that of the chat. */
    private suspend fun ready(): ModelRunner = loading.withLock {
        val chosen = settings.options.first().talkModel?.let { library.find(it) }?.takeIf { !it.isRemote }
        val runner = if (chosen == null) runners.now() else runners.local
        _runner.value = runner
        if (chosen != null && !runners.isLoaded(chosen)) {
            val last = runner.currentModel.first()?.id
            runner.busy.first { !it } // not in the middle of an answer to a chat
            if (before == null) before = last
            runner.load(chosen)
        }
        runner.ensureLoaded()
        runner
    }

    private val loading = Mutex()

    /** All that the model has to read before the question, it reads while the user speaks. */
    private suspend fun warmUp() {
        val runner = ready()
        runner.busy.first { !it }
        responders.of(runner).readAhead(_chatId.value, private)
    }

    /** The chats get their own model back. It loads with the next message. */
    private fun giveBack() {
        val id = before ?: return
        before = null
        scope.launch {
            runners.local.busy.first { !it }
            runners.local.unload()
            settings.changeOptions { it.copy(lastLocal = id) }
        }
    }

    /** Ends the reply, or the pause, and listens. */
    fun interrupt() {
        if (_state.value == TalkState.Off) return
        responders.writing(_chatId.value)?.stop()
        go()
    }

    /** What was heard so far is the whole question. */
    fun finishSentence() = ear.finish()

    fun pause() {
        if (_state.value != TalkState.Off) leave(TalkState.Paused())
    }

    fun stop() {
        leave(TalkState.Off)
        giveBack()
    }

    private fun leave(state: TalkState) {
        job?.cancel()
        job = null
        responders.writing(_chatId.value)?.takeIf { _state.value.let { it is TalkState.Thinking || it is TalkState.Speaking || it is TalkState.Asking } }?.stop()
        quiet()
        _state.value = state
    }

    private fun quiet() {
        ear.stop()
        voice.stop()
        audio.abandonAudioFocusRequest(focus)
    }

    private suspend fun language(): Locale {
        val tag = settings.options.first().talkLanguage
        return if (tag.isEmpty()) Locale.getDefault() else Locale.forLanguageTag(tag)
    }

    /** One sentence of the user, or null when nothing came. */
    private suspend fun hear(onText: (String) -> Unit): String? = coroutineScope {
        val result = CompletableDeferred<String?>()
        hearing = result
        val watching = launch { ear.text.collect { if (!it.isNullOrBlank()) onText(it) } }
        try {
            ear.start(settings.options.first().onlineSpeech, language()) { result.complete(it) }
            result.await()
        } finally {
            watching.cancel()
            ear.stop()
        }
    }

    private suspend fun listen(): String? {
        repeat(TRIES) {
            error = null
            _state.value = TalkState.Listening()
            hear { _state.value = TalkState.Listening(it) }?.let { return it }
            // Silence is no reason to stop at once, but a missing language is.
            if (error != context.getString(R.string.speech_nothing)) return null
        }
        error = null
        return null
    }

    /** Speaks the answer to [question], and returns what the user has said into it. */
    private suspend fun reply(question: String): String? = coroutineScope {
        val asked = SystemClock.elapsedRealtime()
        _state.value = TalkState.Thinking(question)
        val runner = ready()
        if (runner.cloud && settings.options.first().privacy.warnOfSecrets && seemsSecret(question)) {
            throw TalkFailure(context.getString(R.string.talk_secret))
        }
        voice.prepare(language())?.let { throw TalkFailure(it) }
        if (runner.state.value !is RunnerState.Ready) throw TalkFailure((runner.state.value as? RunnerState.Failed)?.message ?: context.getString(R.string.goal_no_model))
        val message = add(question)
        val responder = responders.of(runner)
        withTimeoutOrNull(BUSY_MILLIS) { runner.busy.first { !it } } // it may just be ending an answer that was interrupted
        if (!responder.answer(message, spoken = true)) throw TalkFailure(context.getString(R.string.model_busy))

        val interruption = CompletableDeferred<Unit>()
        val saying = launch {
            voice.sentence.collect { sentence ->
                if (sentence == null || interruption.isCompleted || runner.approvals.pending.value != null) return@collect
                if (_state.value is TalkState.Thinking) _delay.value = SystemClock.elapsedRealtime() - asked
                _state.value = TalkState.Speaking(sentence)
            }
        }
        val speaking = async {
            val sentences = Sentences()
            responder.active.takeWhile { it?.conversationId == message.conversationId }.collect { active ->
                if (active != null) {
                    val (doing, detail) = doing(active)
                    _state.update { if (it is TalkState.Thinking) it.copy(doing = doing, detail = detail) else it }
                }
                sentences.next(active?.update?.content.orEmpty(), complete = false).forEach(voice::say)
            }
            val answer = chats.threadOnce(message.conversationId)?.messages?.lastOrNull()?.message
            if (answer?.role == Role.ASSISTANT) sentences.next(answer.content, complete = true).forEach(voice::say)
            voice.awaitSilence()
            if (!interruption.isCompleted) answer?.error?.let { throw TalkFailure(it) }
        }
        val asking = launch {
            runner.approvals.pending.collectLatest { pending ->
                if (pending == null) {
                    if (_state.value is TalkState.Asking) _state.value = TalkState.Thinking(question, Doing.READING_RESULT)
                    return@collectLatest
                }
                // A call or a message is too much for a word that may have been misheard.
                val aloud = isLookingUp(pending.key) && !settings.options.first().talkOver
                _state.value = TalkState.Asking(pending.call.title, aloud)
                val arabic = language().language == "ar"
                voice.say(if (arabic) (if (aloud) ASK_ARABIC else ASK_TAP_ARABIC) else context.getString(if (aloud) R.string.talk_ask else R.string.talk_ask_tap, pending.call.title))
                voice.awaitSilence()
                if (!aloud) return@collectLatest
                repeat(TRIES) {
                    when (isYes(hear {} ?: return@repeat)) {
                        true -> return@collectLatest runner.approvals.decide(pending.call.id, Approval.ALLOW)
                        false -> return@collectLatest runner.approvals.decide(pending.call.id, Approval.DENY)
                        null -> Unit
                    }
                }
            }
        }
        val interrupting = async {
            if (!settings.options.first().talkOver) awaitForever()
            while (true) {
                val heard = hear { text ->
                    // The microphone hears the phone too. Its own words are no interruption.
                    if (!interruption.isCompleted && runner.approvals.pending.value == null && !isEcho(text, voice.recent)) {
                        interruption.complete(Unit)
                        voice.stop()
                        responder.stop()
                        _state.value = TalkState.Listening(text)
                    } else if (interruption.isCompleted) _state.value = TalkState.Listening(text)
                }
                if (interruption.isCompleted) return@async heard
                if (error != null && error != context.getString(R.string.speech_nothing)) awaitForever()
            }
            @Suppress("UNREACHABLE_CODE") null
        }
        val said = select<String?> {
            interrupting.onAwait { it }
            speaking.onAwait { if (interruption.isCompleted) interrupting.await() else null }
        }
        asking.cancel()
        saying.cancel()
        speaking.cancel()
        interrupting.cancel()
        responder.active.first { it?.conversationId != message.conversationId } // the next question has to wait for the end of this one
        said ?: listen()
    }

    private suspend fun awaitForever(): Nothing = CompletableDeferred<Nothing>().await()

    private suspend fun add(question: String): Message {
        val taken = files.also { files = emptyList() }
        val thread = _chatId.value?.let { chats.threadOnce(it) } ?: return chats.startConversation(question, taken, temporary = private).also { _chatId.value = it.conversationId }
        return chats.addMessage(thread.id, thread.messages.lastOrNull()?.message?.id, Role.USER, question, taken)
    }

    private companion object {
        const val TRIES = 2
        const val BUSY_MILLIS = 10_000L
        const val ASK_ARABIC = "أحتاج إلى إذنك. هل أتابع؟ نعم أم لا؟"
        const val ASK_TAP_ARABIC = "أحتاج إلى إذنك. اضغط على الشاشة من فضلك."
    }
}

/** Ends the conversation for now, and tells the user why. */
private class TalkFailure(message: String) : Exception(message)

/** Takes complete sentences out of a text that is still growing, so that they can be spoken at once. */
internal class Sentences {
    private var taken = ""

    /** The new ones in [text]. When it is [complete], the rest counts as a sentence too. */
    fun next(text: String, complete: Boolean): List<String> {
        // After a tool, the model begins a new text. At the end, the whole answer comes once more.
        if (!text.startsWith(taken)) taken = ""
        val rest = text.substring(taken.length)
        val code = Regex("```").findAll(text.substring(0, taken.length)).count() % 2 == 1
        val end = if (complete) rest.length else if (code || "```" in rest) {
            // Nobody wants to hear code, so its block has to be complete before it can be left out.
            Regex("```").findAll(rest).toList().let { marks -> if (marks.size % 2 == 0 && !code) lastEnd(rest, marks.last().range.last + 1) else lastEnd(rest.take(marks.lastOrNull()?.range?.first ?: 0), 0) }
        } else lastEnd(rest, 0)
        if (end <= 0) return emptyList()
        taken = text.substring(0, taken.length + end)
        return ENDS.split(spokenText(rest.take(end))).map { it.trim() }.filter { sentence -> sentence.any { it.isLetterOrDigit() } }
    }

    private fun lastEnd(text: String, least: Int): Int {
        val end = ENDS.findAll(text).lastOrNull()?.range?.last?.plus(1) ?: 0
        return if (end >= least) end else 0
    }

    private companion object {
        /** Not after a number such as "3. " or a short form such as "Dr. ". */
        val ENDS = Regex("(?<=[.!?؟。…:])(?<!\\b\\d{1,3}\\.)(?<!\\b(?:Mr|Dr|Ms|St|vs|No|etc)\\.)(?<!\\b(?:Mrs|e\\.g|i\\.e)\\.)\\s+|\\n+")
    }
}

/** Any no counts, whatever else was said. A yes has to be short and clear; otherwise null. */
internal fun isYes(heard: String): Boolean? {
    val words = Regex("[\\p{L}']+").findAll(heard.lowercase(Locale.ROOT)).map { it.value }.toList()
    return if (words.any { it in NO }) false else if (words.size <= 6 && words.any { it in YES }) true else null
}

private val YES = setOf("yes", "yeah", "yep", "yup", "sure", "ok", "okay", "allow", "نعم", "ايوه", "أيوه", "ايوة", "أيوة", "اه", "آه", "أكيد", "اكيد", "موافق", "تمام")
private val NO = setOf("no", "nope", "don't", "dont", "not", "never", "stop", "cancel", "deny", "لا", "لأ", "توقف", "بلاش", "مش")

/** Whether [heard] is only what the phone itself has just [spoken]. */
internal fun isEcho(heard: String, spoken: String): Boolean {
    fun words(text: String) = Regex("[\\p{L}\\p{N}]+").findAll(text.lowercase(Locale.ROOT)).map { it.value }.toList()
    val said = words(heard)
    if (said.size < 2) return said.singleOrNull() !in STOP_WORDS
    val own = words(spoken).toSet()
    return said.count { it in own } * 10 >= said.size * 6
}

/** One word that surely is an interruption. */
private val STOP_WORDS = setOf("stop", "wait", "halt", "توقف", "قف", "استنى", "انتظر")

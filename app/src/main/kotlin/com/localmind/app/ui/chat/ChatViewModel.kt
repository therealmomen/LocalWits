package com.localmind.app.ui.chat

import com.localmind.app.remote.isRemote
import com.localmind.app.model.strongerModel
import com.localmind.app.model.seemsTooHard
import com.localmind.app.model.largestFittingModel
import com.localmind.app.chat.ScannedException
import com.localmind.app.voice.Talk
import com.localmind.data.memory.Memory
import kotlinx.coroutines.flow.distinctUntilChanged
import com.localmind.data.settings.Privacy
import com.localmind.app.privacy.seemsSecret
import com.localmind.app.privacy.OldChats
import com.localmind.app.model.Runners
import com.localmind.app.search.SearchModel
import com.localmind.app.search.SearchModelState
import com.localmind.app.chat.Responders
import com.localmind.app.problems.Problems
import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.RequiresPermission
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.localmind.app.Incoming
import com.localmind.app.R
import com.localmind.app.Shared
import com.localmind.app.chat.ActiveReply
import com.localmind.app.code.PLAN
import com.localmind.app.code.Projects
import com.localmind.app.chat.Aside
import com.localmind.app.goal.Goals
import com.localmind.skills.SkillStore
import com.localmind.app.agent.Approval
import com.localmind.app.agent.PendingApproval
import com.localmind.app.chat.AttachmentException
import com.localmind.app.chat.AttachmentStore
import com.localmind.app.chat.DraftTokens
import com.localmind.app.chat.Reader
import com.localmind.app.chat.contextAfter
import com.localmind.app.chat.contextSizeOf
import com.localmind.app.chat.countFiles
import com.localmind.app.chat.recordAudio
import com.localmind.app.model.Heat
import com.localmind.app.model.ModelLibrary
import com.localmind.app.model.RunnerState
import com.localmind.app.voice.Speaker
import com.localmind.app.voice.SpeechInput
import com.localmind.data.chat.Attachment
import com.localmind.data.chat.ChatRepository
import com.localmind.data.chat.ConversationSummary
import com.localmind.data.chat.ConversationThread
import com.localmind.data.chat.InvalidExportException
import com.localmind.data.chat.Message
import com.localmind.data.chat.Role
import com.localmind.data.chat.ThreadMessage
import com.localmind.data.model.InstalledModel
import com.localmind.data.settings.ModelSettings
import com.localmind.data.settings.SettingsRepository
import com.localmind.engine.Senses
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Asked before something goes to a service. */
class CloudQuestion(val continues: Boolean, val secret: Boolean, val go: () -> Unit, val back: () -> Unit)

data class History(val query: String, val conversations: List<ConversationSummary>)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ChatViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val chats: ChatRepository,
    private val responders: Responders,
    private val goals: Goals,
    private val projects: Projects,
    private val skills: SkillStore,
    private val attachments: AttachmentStore,
    private val library: ModelLibrary,
    private val settings: SettingsRepository,
    private val runners: Runners,
    private val savedState: SavedStateHandle,
    private val speaker: Speaker,
    private val incoming: Incoming,
    private val oldChats: OldChats,
    private val searchModel: SearchModel,
    private val memory: Memory,
    val talk: Talk,
    heat: Heat,
) : ViewModel() {
    private val openId: StateFlow<Long?> = savedState.getStateFlow(OPEN_ID, null)
    private val sending = Mutex()
    private val _notices = Channel<String>(Channel.BUFFERED)

    /** Short texts to show once. */
    val notices: Flow<String> = _notices.receiveAsFlow()

    val query: StateFlow<String> = savedState.getStateFlow(QUERY, "")

    /** Null until the first read finishes. */
    val history: StateFlow<History?> = query
        .flatMapLatest { query -> chats.conversations(query).map { History(query, it) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The conversation on screen; null for a new chat that has no messages yet. */
    val open: StateFlow<ConversationThread?> = openId
        .flatMapLatest { id -> if (id == null) flowOf(null) else chats.thread(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The side of the app that answers new messages. */
    private val runner get() = runners.current.value
    private val responder get() = responders.of(runner)

    /** Whether the next message goes to a service. */
    val online: StateFlow<Boolean> = runners.current.map { it.cloud }.stateIn(viewModelScope, SharingStarted.Eagerly, runners.current.value.cloud)
    val runnerState: StateFlow<RunnerState> = runners.current.flatMapLatest { it.state }.stateIn(viewModelScope, SharingStarted.Eagerly, runner.state.value)
    val busy: StateFlow<Boolean> = runners.current.flatMapLatest { it.busy }.stateIn(viewModelScope, SharingStarted.Eagerly, runner.busy.value)

    /** The one that concerns the chat on the screen: the one that writes in it, or else the one that would answer. */
    private val concerned = combine(openId, runners.current, responders.active) { id, runner, _ -> responders.writing(id) ?: responders.of(runner) }

    val activeReply: StateFlow<ActiveReply?> = concerned.flatMapLatest { it.active }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val approval: StateFlow<PendingApproval?> = concerned.flatMapLatest { it.runner.approvals.pending }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val aside: StateFlow<Aside?> = runners.current.flatMapLatest { responders.of(it).aside }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Whether the new chat will be a private one. */
    val private: StateFlow<Boolean> = savedState.getStateFlow(PRIVATE, false)

    private val privacy: StateFlow<Privacy> = settings.options.map { it.privacy }.stateIn(viewModelScope, SharingStarted.Eagerly, Privacy())

    /** Whether the user can make the new chat, which began as a private one by itself, a normal one. */
    val canBeNormal: StateFlow<Boolean> = combine(open, private, privacy) { chat, private, privacy -> chat == null && private && privacy.startPrivate }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun makeNormal() {
        savedState[PRIVATE] = false
    }

    private val _cloudQuestion = MutableStateFlow<CloudQuestion?>(null)
    val cloudQuestion: StateFlow<CloudQuestion?> = _cloudQuestion.asStateFlow()

    /** By chat, the last message that has gone to a service or may go there. */
    private val cleared = mutableMapOf<Long, Long>()

    fun answerCloud(go: Boolean) {
        val question = _cloudQuestion.value ?: return
        _cloudQuestion.value = null
        if (go) question.go() else question.back()
    }

    /**
     * Does [go], after the questions that the user wants to be asked before something goes to a service: [text], [files] and
     * what no service has seen of the chat yet, up to the message [upTo] or its end.
     */
    private fun beforeCloud(chatId: Long?, upTo: Long?, text: String, files: List<Attachment> = emptyList(), back: () -> Unit = {}, go: () -> Unit) {
        val wanted = privacy.value
        if (!wanted.askBeforeCloud && !wanted.warnOfSecrets) return go()
        viewModelScope.launch {
            if (!runners.now().cloud) return@launch go()
            val messages = chatId?.let { chats.threadOnce(it) }?.messages.orEmpty().map { it.message }
            val seen = messages.indexOfLast { it.stats?.more?.service != null || it.id == cleared[chatId] }
            val end = if (upTo == null) messages.size else messages.indexOfFirst { it.id == upTo } + 1
            val unseen = messages.take(end).drop(seen + 1).filter { it.content.isNotBlank() || it.attachments.isNotEmpty() }
            val texts = listOf(text) + unseen.map { it.content } +
                (files + unseen.flatMap { it.attachments }).filter { it.kind == Attachment.Kind.DOCUMENT }.map { attachments.textOf(it) }
            val secret = wanted.warnOfSecrets && withContext(Dispatchers.Default) { texts.any(::seemsSecret) }
            val continues = wanted.askBeforeCloud && unseen.isNotEmpty()
            if (secret || continues) _cloudQuestion.value = CloudQuestion(continues, secret, go, back) else go()
        }
    }

    /** The project of a chat that has no messages yet. */
    private val newProject: StateFlow<String?> = savedState.getStateFlow(PROJECT, null)

    /** The project of the chat on the screen. */
    val project: StateFlow<String?> = combine(open, newProject) { chat, new -> if (chat == null) new else chat.project }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Whether the projects are on the screen. */
    val showsProjects: StateFlow<Boolean> = savedState.getStateFlow(SHOWS_PROJECTS, false)

    fun showProjects(visible: Boolean) {
        savedState[SHOWS_PROJECTS] = visible
    }

    /** The file that the canvas shows, empty for the one that was changed; null while it is closed. */
    val canvas: StateFlow<String?> = savedState.getStateFlow(CANVAS, null)

    fun openCanvas(file: String?) {
        savedState[CANVAS] = file.orEmpty()
    }

    fun closeCanvas() {
        savedState[CANVAS] = null
    }

    fun setProject(id: String?) {
        val chat = open.value
        if (chat == null) savedState[PROJECT] = id else viewModelScope.launch { chats.setProject(chat.id, id) }
    }

    /** A chat that was chosen in a notification. */
    val openedOutside: StateFlow<Long?> = incoming.openChat

    suspend fun takeOpened(): Long? {
        val id = incoming.openChat.value
        incoming.openChat.value = null
        return id?.takeIf { chats.threadOnce(it) != null }
    }

    /** Takes back what the last reply did to the files. */
    fun undo() {
        val current = project.value?.let(projects::open) ?: return showProjects(true)
        if (responders.all.any { it.active.value != null }) {
            _notices.trySend(context.getString(R.string.compact_later))
            return
        }
        viewModelScope.launch { _notices.send(context.getString(if (projects.undo(current)) R.string.undone else R.string.nothing_to_undo)) }
    }

    /** What can follow a "/". */
    val suggestions: StateFlow<List<Suggestion>> = combine(skills.skills, settings.agent) { all, agent ->
        val commands = Command.entries.map { Suggestion(it.word, context.getString(it.description), it) }
        commands + all.filter { skill -> skill.id !in agent.disabledSkills && commands.none { it.word == skill.id } }.map { Suggestion(it.id, it.description, null) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun closeAside() = responder.closeAside()

    /** Does what was chosen after a "/", as far as it concerns the chat. */
    fun run(suggestion: Suggestion, text: String) {
        when (suggestion.command) {
            Command.BTW -> beforeCloud(openId.value, null, text, back = { _newText.value = "/${suggestion.word} $text" }) { responder.askAside(openId.value, text) }
            Command.FIX -> send("/fix " + text.ifEmpty { context.getString(R.string.fix_default) })
            Command.AGENTS, Command.RESEARCH -> send("/${suggestion.word} $text")
            Command.FIND -> viewModelScope.launch {
                if (settings.options.first().search.any) send("/${suggestion.word} $text") else _notices.send(context.getString(R.string.search_all_off))
            }
            Command.ENGINE -> viewModelScope.launch { switchSearch(text) }
            Command.CODE -> showProjects(true)
            Command.PLAN -> if (project.value == null) showProjects(true) else send(PLAN + text)
            Command.INIT -> if (project.value == null) showProjects(true) else send(INIT_TASK)
            Command.UNDO -> undo()
            Command.GOAL -> beforeCloud(null, null, text, back = { _newText.value = "/${suggestion.word} $text" }) {
                viewModelScope.launch {
                    goals.add(text, null)
                    _notices.send(context.getString(R.string.goal_started))
                }
            }
            Command.REMEMBER -> viewModelScope.launch {
                memory.remember(text)
                _notices.send(context.getString(R.string.remembered))
            }
            Command.COMPACT -> {
                val chat = open.value
                if (chat == null || chat.messages.size < 2) _notices.trySend(context.getString(R.string.nothing_to_compact))
                else if (responders.writing(chat.id) != null) _notices.trySend(context.getString(R.string.compact_later))
                else beforeCloud(chat.id, null, "") { responder.compact(chat.id) }
            }
            Command.RETRY -> open.value?.messages?.lastOrNull()?.message?.let { if (it.role == Role.USER) answer(it) else regenerate(it) }
            Command.NEW -> open(null)
            Command.PRIVATE -> {
                open(null)
                savedState[PRIVATE] = true
            }
            null if skills.skills.value.any { it.id == suggestion.word && it.isWorkflow } -> beforeCloud(null, null, text, back = { _newText.value = "/${suggestion.word} $text" }) {
                viewModelScope.launch {
                    goals.add(skills.skills.value.first { it.id == suggestion.word }, text)
                    _notices.send(context.getString(R.string.goal_started))
                }
            }
            null -> send("Use the skill \"${suggestion.word}\"" + if (text.isEmpty()) "" else ": $text")
            Command.MODEL, Command.SETTINGS, Command.EXPORT -> Unit // the screen does these
        }
    }

    /** Switches the ways to search that are named in [text], and tells which are on now. */
    private suspend fun switchSearch(text: String) {
        settings.changeOptions { it.copy(search = it.search.switched(text)) }
        val now = settings.options.first().search
        val on = listOfNotNull(R.string.search_words.takeIf { now.words }, R.string.search_spelling.takeIf { now.spelling }, R.string.search_meaning.takeIf { now.meaning })
        val names = on.joinToString { context.getString(it) }
        _notices.send(
            when {
                on.isEmpty() -> context.getString(R.string.search_all_off)
                now.meaning && searchModel.state.value !is SearchModelState.Ready -> context.getString(R.string.engine_needs_model, names)
                else -> context.getString(R.string.engine_now, names)
            },
        )
    }

    fun pin(id: Long, pinned: Boolean) = viewModelScope.launch { chats.pin(id, pinned) }

    val heatStatus: StateFlow<Int> = heat.status

    /** The message that is being read aloud. */
    val speaking: StateFlow<Long?> = speaker.speaking
    private val speech = SpeechInput(context) { _notices.trySend(it) }

    /** What was understood so far; null while nobody speaks. */
    val listening: StateFlow<String?> = speech.text

    /** Text for the field at the bottom, from speech or from another app. */
    private val _newText = MutableStateFlow<String?>(null)
    val newText: StateFlow<String?> = _newText.asStateFlow()
    val shared: StateFlow<Shared?> = incoming.shared

    fun readAloud(message: Message) = if (speaker.speaking.value == message.id) speaker.stop() else speaker.speak(message.id, message.content)

    fun listen() {
        speaker.stop()
        viewModelScope.launch { speech.start(settings.options.first().onlineSpeech) { _newText.value = it } }
    }

    fun finishListening() = speech.finish()

    fun startTalk() {
        speech.stop()
        speaker.stop()
        val id = openId.value
        beforeCloud(id, null, "") { talk.start(id, private.value) }
    }

    /** What was said is an ordinary chat. */
    fun endTalk() {
        talk.stop()
        talk.chatId.value?.let { savedState[OPEN_ID] = it }
    }

    fun newTextTaken() {
        _newText.value = null
    }

    /** Puts what another app shared into a new chat. Returns whether the user wants to speak. */
    fun takeShared(): Boolean {
        val shared = incoming.take() ?: return false
        open(null)
        if (shared.text.isNotBlank()) _newText.value = shared.text
        for (file in shared.files) {
            val type = context.contentResolver.getType(file) ?: shared.type
            val kind = when {
                type.startsWith("image/") -> Attachment.Kind.IMAGE
                type.startsWith("audio/") -> Attachment.Kind.AUDIO
                else -> Attachment.Kind.DOCUMENT
            }
            attach(kind, listOf(file))
        }
        return shared.listen
    }

    override fun onCleared() {
        oldChats.onScreen = null
        speech.stop()
    }

    fun decide(callId: String, answer: Approval) = (responders.writing(openId.value) ?: responder).runner.approvals.decide(callId, answer)

    /** The loaded model, or else the one that loads by itself when a message is sent. */
    val currentModel: StateFlow<InstalledModel?> =
        runners.currentModel.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        viewModelScope.launch { openId.collect { oldChats.onScreen = it } }
        viewModelScope.launch {
            var before = false
            settings.options.map { it.privacy.startPrivate }.distinctUntilChanged().collect { starts ->
                if (openId.value == null && (starts || before)) savedState[PRIVATE] = starts
                before = starts
            }
        }
    }

    private val _drafts = MutableStateFlow<List<Attachment>>(emptyList())

    /** Files that go with the next message. */
    val drafts: StateFlow<List<Attachment>> = _drafts.asStateFlow()

    /** The model that would get the next message, loaded or not. */
    private val reader: Flow<Reader?> = runners.currentModel.distinctUntilChanged().flatMapLatest { model ->
        if (model == null) return@flatMapLatest flowOf(null)
        val runner = runners.of(model)
        val ready = runner.state.map { state -> (state as? RunnerState.Ready)?.takeIf { it.model.id == model.id } }.distinctUntilChanged()
        combine(ready, settings.modelSettings) { loaded, all ->
            val remote = withContext(Dispatchers.IO) { library.remote(model) }
            Reader(
                name = remote?.model ?: model.name,
                contextSize = loaded?.info?.contextSize ?: remote?.contextSize ?: contextSizeOf(ModelSettings.fromJson(model.settings).over(all), model.contextLength),
                senses = loaded?.info?.senses ?: Senses(remote?.sees ?: model.sees, model.hears),
                engine = loaded?.engine, cloud = runner.cloud, price = remote?.promptPrice,
            )
        }
    }

    /** What the instructions, the tools and the chat take of the context. */
    private class Before(val chat: Int, val fixed: Int)

    private val before: Flow<Before> = combine(
        reader, combine(currentModel, settings.modelSettings, ::Pair), combine(open, private, newProject, ::Triple).distinctUntilChanged(), settings.agent,
    ) { reader, (model, all), (chat, private, project), _ ->
        if (reader == null) return@combine Before(0, 0)
        val shared = ModelSettings.fromJson(model?.settings).over(all)
        val fixed = responders.of(if (reader.cloud) runners.cloud else runners.local)
            .instructionTokens(chat?.settings?.over(shared) ?: shared, chat?.temporary ?: private, if (chat == null) project else chat.project, reader.contextSize)
        Before(maxOf(fixed, contextAfter(chat?.messages.orEmpty().map { it.message })), fixed)
    }

    /** What the files of the next message take of the context; null without files or a model. */
    val draftTokens: StateFlow<DraftTokens?> = _drafts.flatMapLatest { files ->
        if (files.isEmpty()) return@flatMapLatest flowOf(null)
        // While the model writes it cannot count, so it does so afterwards.
        val counts = combine(reader, busy, ::Pair).mapLatest { (reader, _) -> reader?.let { it to countFiles(files, it, attachments) } }
        combine(counts, before) { counted, before ->
            counted?.let { (reader, files) -> DraftTokens(files, reader.contextSize, before.chat, before.fixed, reader.price, reader.cloud) }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _preparing = MutableStateFlow(0)

    /** How many files are still being read. */
    val preparing: StateFlow<Int> = _preparing.asStateFlow()

    private val _recordingSince = MutableStateFlow<Long?>(null)

    /** When the running voice recording started, on the clock of [SystemClock.elapsedRealtime]. */
    val recordingSince: StateFlow<Long?> = _recordingSince.asStateFlow()
    private var recordingJob: Job? = null

    fun newPhoto(): Uri = attachments.newPhoto()

    fun attach(kind: Attachment.Kind, uris: List<Uri>) {
        for (uri in uris) {
            prepare {
                when (kind) {
                    Attachment.Kind.IMAGE -> if (sees() != false) listOf(attachments.addImage(uri)) else {
                        listOf(attachments.addTextOfImage(uri)).also { _notices.send(context.getString(R.string.picture_as_text)) }
                    }
                    Attachment.Kind.AUDIO -> listOf(attachments.addAudio(uri))
                    Attachment.Kind.DOCUMENT, Attachment.Kind.FILE -> try {
                        listOf(attachments.addDocument(uri))
                    } catch (e: ScannedException) {
                        // Without a text, only a model that can see is of use.
                        val ready = runner.state.value as? RunnerState.Ready
                        if (ready?.info?.senses?.vision != true) throw e
                        attachments.addScan(uri).also { _notices.send(context.getString(R.string.scan_as_pictures, it.size)) }
                    }
                }
            }
        }
    }

    /** Whether the model takes pictures; null when there is none yet. */
    private fun sees(): Boolean? = (runner.state.value as? RunnerState.Ready)?.info?.senses?.vision ?: currentModel.value?.sees

    /** As pictures and sound, as far as the model can take them in. */
    fun attachVideo(uri: Uri) = prepare {
        val senses = (runner.state.value as? RunnerState.Ready)?.info?.senses
        val model = currentModel.value
        attachments.addVideo(uri, senses?.vision ?: model?.sees ?: false, senses?.audio ?: model?.hears ?: false)
    }

    fun detach(attachment: Attachment) = _drafts.update { it - attachment }

    suspend fun thumbnail(attachment: Attachment, size: Int): Bitmap? = attachments.thumbnail(attachment, size)

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun startRecording() {
        if (recordingJob?.isActive == true) return
        val file = File(context.cacheDir, "recording.wav")
        recordingJob = viewModelScope.launch {
            _recordingSince.value = SystemClock.elapsedRealtime()
            try {
                recordAudio(file)
            } catch (_: IOException) {
                _notices.send(context.getString(R.string.recording_failed))
                file.delete()
            } finally {
                _recordingSince.value = null
            }
        }
    }

    /** Ends the recording and adds it to the message, or throws it away. */
    fun stopRecording(keep: Boolean) {
        val job = recordingJob ?: return
        val file = File(context.cacheDir, "recording.wav")
        prepare {
            job.cancelAndJoin()
            if (keep && file.exists()) listOf(attachments.addRecording(file)) else emptyList<Attachment>().also { file.delete() }
        }
    }

    private fun prepare(work: suspend () -> List<Attachment>) {
        _preparing.update { it + 1 }
        viewModelScope.launch {
            try {
                val added = work()
                _drafts.update { it + added }
                if (added.any { attachments.isUnsure(it) }) _notices.send(context.getString(R.string.arabic_unsure))
            } catch (e: AttachmentException) {
                Problems.add("Attachment", e.message.orEmpty(), e)
                _notices.send(e.message.orEmpty())
            } finally {
                _preparing.update { it - 1 }
            }
        }
    }

    fun search(text: String) {
        savedState[QUERY] = text
    }

    /** Opens a conversation, or a new chat when [id] is null. */
    /** Waits for the chat that was opened, so that the one before it is not seen in its place. */
    suspend fun opened(id: Long?) {
        withTimeoutOrNull(1_000) { open.first { it?.id == id } }
    }

    fun open(id: Long?) {
        open.value?.takeIf { it.temporary && it.id != id }?.let { chat ->
            responders.writing(chat.id)?.stop()
            viewModelScope.launch { chats.delete(chat.id) }
        }
        savedState[PRIVATE] = id == null && privacy.value.startPrivate
        // A new chat goes on in the same project.
        savedState[PROJECT] = if (id == null) project.value else null
        savedState[OPEN_ID] = id
    }

    fun send(text: String) {
        val content = text.trim()
        val files = _drafts.value
        if (content.isEmpty() && files.isEmpty()) return
        _drafts.value = emptyList()
        val target = openId.value
        fun back() {
            _newText.value = content.ifEmpty { null }
            _drafts.update { files + it }
        }
        beforeCloud(target, null, content, files, ::back) { send(content, files, target) }
    }

    private fun send(content: String, files: List<Attachment>, target: Long?) {
        viewModelScope.launch {
            // One at a time, so that two quick messages in a new chat do not start two conversations.
            sending.withLock {
                val id = (target ?: openId.value)?.takeIf { chats.threadOnce(it) != null } // a private chat may be gone
                val message = if (id == null) {
                    chats.startConversation(content, files, temporary = private.value, project = newProject.value).also { savedState[OPEN_ID] = it.conversationId }
                } else {
                    val last = chats.threadOnce(id)?.messages?.lastOrNull()?.message
                    chats.addMessage(id, last?.id, Role.USER, content, files)
                }
                val responder = responders.of(runners.now())
                if (responder.runner.cloud) cleared[message.conversationId] = message.id
                responder.runner.ensureLoaded()
                // The other side may still be writing in this chat.
                if (responders.writing(message.conversationId) == null && !responder.answer(message) && responder.runner.busy.value && responder.active.value == null) {
                    _notices.send(context.getString(R.string.model_busy))
                }
            }
        }
    }

    fun stop() = (responders.writing(openId.value) ?: responder).stop()

    /** A better model for the last reply, when that looks as if the question was too hard. */
    val stronger: StateFlow<InstalledModel?> = combine(open, library.models, runners.currentModel, settings.options) { chat, models, current, options ->
        val last = chat?.messages?.lastOrNull()?.takeIf { it.message.role == Role.ASSISTANT }
        if (last == null || !seemsTooHard(last.message, last.versionIds.size)) null
        else strongerModel(current, models, largestFittingModel(context), online = !options.privacy.localOnly && !chat.temporary)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Has [model] answer the question above [reply]. Before anything goes online, this always asks. */
    fun answerWith(model: InstalledModel, reply: Message) {
        val question = open.value?.messages?.find { it.message.id == reply.parentId }?.message ?: return
        val go = {
            viewModelScope.launch {
                runners.use(model)
                val responder = responders.of(runners.of(model))
                if (model.isRemote) cleared[question.conversationId] = question.id
                if (responders.writing(question.conversationId) == null) responder.answer(question)
            }
            Unit
        }
        if (!model.isRemote) return go()
        viewModelScope.launch {
            val texts = chats.threadOnce(question.conversationId)?.messages.orEmpty().map { it.message.content }
            _cloudQuestion.value = CloudQuestion(true, withContext(Dispatchers.Default) { texts.any(::seemsSecret) }, go) {}
        }
    }

    /** Has the model answer the question above [reply] once more, as a new version. */
    fun regenerate(reply: Message) {
        val question = open.value?.messages?.find { it.message.id == reply.parentId }?.message ?: return
        beforeCloud(question.conversationId, question.id, "") {
            if (runner.cloud) cleared[question.conversationId] = question.id
            if (responders.writing(question.conversationId) == null) responder.answer(question)
        }
    }

    /** Answers a message that has no reply yet. */
    fun answer(question: Message) = beforeCloud(question.conversationId, question.id, "") {
        viewModelScope.launch {
            val responder = responders.of(runners.now())
            if (responder.runner.cloud) cleared[question.conversationId] = question.id
            responder.runner.ensureLoaded()
            if (responders.writing(question.conversationId) == null) responder.answer(question)
        }
    }

    /** Adds a changed version of a message of the user, and has it answered. */
    fun edit(message: Message, text: String) {
        val content = text.trim()
        if (content.isEmpty()) return
        // Without a parent there is nothing before it that could go to a service.
        beforeCloud(message.conversationId.takeIf { message.parentId != null }, message.parentId, content, message.attachments) { change(message, content) }
    }

    private fun change(message: Message, content: String) {
        viewModelScope.launch {
            val changed = chats.addMessage(message.conversationId, message.parentId, Role.USER, content, message.attachments)
            val responder = responders.of(runners.now())
            if (responder.runner.cloud) cleared[changed.conversationId] = changed.id
            responder.runner.ensureLoaded()
            if (responders.writing(changed.conversationId) == null) responder.answer(changed)
        }
    }

    fun showVersion(message: ThreadMessage, offset: Int) {
        val id = message.versionIds.getOrNull(message.version + offset) ?: return
        viewModelScope.launch { chats.showVersion(message.message.conversationId, id) }
    }

    fun branch(message: Message) {
        viewModelScope.launch {
            open(chats.branch(message.conversationId, message.id))
            _notices.send(context.getString(R.string.branched))
        }
    }

    fun rename(id: Long, title: String) {
        val name = title.trim()
        if (name.isNotEmpty()) viewModelScope.launch { chats.rename(id, name) }
    }

    fun delete(id: Long) {
        responders.writing(id)?.stop()
        if (openId.value == id) open(null)
        viewModelScope.launch { chats.delete(id) }
    }

    /** What is remembered now, so that a card can offer to take its fact back. */
    val rememberedTexts: StateFlow<Set<String>> = memory.facts.map { facts -> facts.map { it.text }.toSet() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    fun undoRemember(fact: String) {
        viewModelScope.launch {
            memory.undo(fact)
            _notices.send(context.getString(R.string.memory_undone))
        }
    }

    /** Writes one chat, or all of them when [id] is null, to a file. */
    fun export(id: Long?, target: Uri) {
        viewModelScope.launch {
            val text = chats.export(id)
            val done = withContext(Dispatchers.IO) {
                try {
                    context.contentResolver.openOutputStream(target, "wt")?.use { it.write(text.encodeToByteArray()) } != null
                } catch (_: IOException) {
                    false
                }
            }
            _notices.send(context.getString(if (done) R.string.exported else R.string.export_failed))
        }
    }

    fun import(source: Uri) {
        viewModelScope.launch {
            val notice = try {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(source)?.use { it.readBytes().decodeToString() }
                }
                val count = chats.import(text.orEmpty())
                context.resources.getQuantityString(R.plurals.imported, count, count)
            } catch (_: InvalidExportException) {
                context.getString(R.string.import_invalid)
            } catch (_: IOException) {
                context.getString(R.string.import_invalid)
            }
            _notices.send(notice)
        }
    }

    private companion object {
        const val OPEN_ID = "open_id"
        const val PRIVATE = "private"
        const val PROJECT = "project"
        const val CANVAS = "canvas"
        const val SHOWS_PROJECTS = "shows_projects"
        const val INIT_TASK = "Look through this project. Then write a file AGENTS.md in its folder that tells a coding agent in at most 40 lines: " +
            "what the project is, how it is built up, how to run or test it, and which rules its code follows. If there is one already, improve it."
        const val QUERY = "query"
    }
}

package com.localmind.app.ui.assist

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.localmind.app.R
import com.localmind.app.agent.PendingApproval
import com.localmind.app.assist.ScreenContext
import com.localmind.app.assist.ScreenText
import com.localmind.app.chat.AttachmentException
import com.localmind.app.chat.AttachmentStore
import com.localmind.app.chat.Responders
import com.localmind.app.model.RunnerState
import com.localmind.app.model.Runners
import com.localmind.app.privacy.seemsSecret
import com.localmind.app.ui.chat.MarkdownText
import com.localmind.app.ui.chat.Steps
import com.localmind.app.voice.Talk
import com.localmind.app.voice.TalkState
import com.localmind.data.chat.Attachment
import com.localmind.data.chat.ChatRepository
import com.localmind.data.chat.Message
import com.localmind.data.chat.Role
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What the window shows: the last [question] and the [answer] so far. */
class Assisting(val question: String = "", val answer: Message? = null, val live: String? = null, val working: Boolean = false)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AssistViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val chats: ChatRepository,
    private val responders: Responders,
    private val runners: Runners,
    private val settings: SettingsRepository,
    private val attachments: AttachmentStore,
    private val screens: ScreenContext,
    val talk: Talk,
) : ViewModel() {
    private val chat = MutableStateFlow<Long?>(null)
    val chatId: StateFlow<Long?> = combine(chat, talk.chatId) { own, talked -> own ?: talked }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val screen: StateFlow<ScreenText?> = screens.screen
    val withScreen = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val loading = MutableStateFlow(false)

    val showing: StateFlow<Assisting> = chatId.flatMapLatest { id ->
        if (id == null) flowOf(Assisting()) else combine(chats.thread(id), responders.active) { thread, active ->
            val messages = thread?.messages.orEmpty().map { it.message }
            val question = messages.lastOrNull { it.role == Role.USER }?.content.orEmpty()
            val live = active.find { it.conversationId == id }
            Assisting(question, messages.lastOrNull()?.takeIf { it.role == Role.ASSISTANT }?.let { if (live == null) it else it.copy(steps = live.steps) }, live?.update?.content, live != null)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Assisting())

    val approval: StateFlow<PendingApproval?> = runners.current.flatMapLatest { it.approvals.pending }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        // The conversation of the last time is over.
        talk.stop()
        talk.forget()
        // It can load while the user speaks or types.
        viewModelScope.launch { runners.now().ensureLoaded() }
    }

    fun decide(call: String, answer: com.localmind.app.agent.Approval) = runners.current.value.approvals.decide(call, answer)

    fun listen() {
        error.value = null
        viewModelScope.launch { talk.start(chatId.value, files = screenFile()) }
    }

    fun ask(text: String) {
        if (text.isBlank()) return
        talk.stop()
        error.value = null
        viewModelScope.launch {
            val runner = runners.now()
            if (runner.cloud && settings.options.first().privacy.warnOfSecrets && seemsSecret(text)) return@launch error.emit(context.getString(R.string.talk_secret))
            loading.value = true
            runner.ensureLoaded()
            loading.value = false
            if (runner.state.value !is RunnerState.Ready) return@launch error.emit(context.getString(R.string.goal_no_model))
            val files = screenFile()
            val thread = chatId.value?.let { chats.threadOnce(it) }
            val message = if (thread == null) chats.startConversation(text, files) else chats.addMessage(thread.id, thread.messages.lastOrNull()?.message?.id, Role.USER, text, files)
            chat.value = message.conversationId
            if (!responders.of(runner).answer(message)) error.value = context.getString(R.string.model_busy)
        }
    }

    /** A routine begins at once, because the user has said what they want when they made it. */
    fun run(id: String) {
        viewModelScope.launch {
            val routine = settings.agent.first().routines.find { it.id == id } ?: return@launch error.emit(context.getString(R.string.routine_gone))
            ask(routine.task)
        }
    }

    /** The text of the other app becomes a document in the chat, so that the user can see later what the model got. */
    private suspend fun screenFile(): List<Attachment> {
        val screen = screen.value.takeIf { withScreen.value } ?: return emptyList()
        withScreen.value = false
        return try {
            listOf(attachments.addText(context.getString(R.string.screen_of, screen.app), screen.text))
        } catch (e: AttachmentException) {
            error.value = e.message
            emptyList()
        }
    }

    fun stop() {
        talk.stop()
        responders.writing(chatId.value)?.stop()
    }

    /** The user is gone: nothing listens any more, but an answer is finished and comes as a notification. */
    fun leave() {
        if (talk.state.value !is TalkState.Off) talk.stop()
        screens.set(null)
    }
}

@Composable
fun AssistSheet(viewModel: AssistViewModel, onListen: () -> Unit, onOpenApp: (Long?) -> Unit, onClose: () -> Unit) {
    val showing by viewModel.showing.collectAsStateWithLifecycle()
    val talking by viewModel.talk.state.collectAsStateWithLifecycle()
    val approval by viewModel.approval.collectAsStateWithLifecycle()
    val screen by viewModel.screen.collectAsStateWithLifecycle()
    val withScreen by viewModel.withScreen.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val chat by viewModel.chatId.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    val heard = (talking as? TalkState.Listening)?.heard

    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = stringResource(R.string.close), onClick = onClose),
        Alignment.BottomCenter,
    ) {
        Surface(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null) {}, // a tap beside the text does not close it
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), color = colors.surfaceContainerLow,
        ) {
            Column(Modifier.imePadding().navigationBarsPadding().padding(16.dp), Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.app_name), Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = { onOpenApp(chat) }) { Icon(painterResource(R.drawable.ic_open_in_new), stringResource(R.string.open_in_app)) }
                    IconButton(onClick = onClose) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close)) }
                }
                val scroll = rememberScrollState()
                LaunchedEffect(showing.live, scroll.maxValue) { if (showing.working) scroll.scrollTo(scroll.maxValue) }
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(scroll).padding(horizontal = 8.dp), Arrangement.spacedBy(8.dp)) {
                    if (showing.question.isNotEmpty()) Text(showing.question, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    showing.answer?.let { answer ->
                        Steps(answer.steps, showing.working, approval?.call?.id, viewModel::decide)
                        MarkdownText(showing.live ?: answer.content)
                        answer.error?.let { Text(it, color = colors.error) }
                    }
                    (error ?: (talking as? TalkState.Paused)?.reason)?.let { Text(it, color = colors.error) }
                }
                screen?.let {
                    FilterChip(withScreen, { viewModel.withScreen.value = !withScreen }, label = { Text(stringResource(R.string.use_screen, it.app)) })
                }
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    fun send() {
                        viewModel.ask(text)
                        text = ""
                    }
                    val touches = remember { MutableInteractionSource() }
                    val said by rememberUpdatedState(heard)
                    LaunchedEffect(touches) {
                        // Who taps the field wants to type.
                        touches.interactions.collect { touch ->
                            if (touch is PressInteraction.Press) said?.let { text = it; viewModel.talk.stop() }
                        }
                    }
                    OutlinedTextField(
                        heard ?: text, { text = it }, Modifier.weight(1f), readOnly = heard != null, maxLines = 4, shape = RoundedCornerShape(28.dp),
                        placeholder = { Text(stringResource(if (heard != null) R.string.talk_listening else R.string.assist_hint)) },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }), interactionSource = touches,
                    )
                    val busy = showing.working || talking is TalkState.Thinking || talking is TalkState.Speaking
                    when {
                        loading -> CircularProgressIndicator(Modifier.size(32.dp))
                        busy -> FilledIconButton(onClick = viewModel::stop, Modifier.size(56.dp)) { Icon(painterResource(R.drawable.ic_stop), stringResource(R.string.stop)) }
                        heard != null -> FilledIconButton(onClick = viewModel.talk::finishSentence, Modifier.size(56.dp)) { Icon(painterResource(R.drawable.ic_check_circle), stringResource(R.string.finish_speaking)) }
                        text.isBlank() -> FilledIconButton(onClick = onListen, Modifier.size(56.dp)) { Icon(painterResource(R.drawable.ic_mic), stringResource(R.string.speak)) }
                        else -> FilledIconButton(onClick = ::send, Modifier.size(56.dp)) { Icon(painterResource(R.drawable.ic_arrow_upward), stringResource(R.string.send)) }
                    }
                }
            }
        }
    }
}

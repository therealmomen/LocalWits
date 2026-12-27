package com.localmind.app.ui.chat

import androidx.compose.material3.InputChip
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.chat.ActiveReply
import com.localmind.app.model.Heat
import com.localmind.app.model.RunnerState
import com.localmind.app.ui.code.CodeCanvas
import com.localmind.app.ui.code.ProjectSheet
import com.localmind.app.ui.code.ProjectViewModel
import com.localmind.app.ui.components.ErrorText
import com.localmind.data.chat.ConversationThread
import com.localmind.data.chat.Message
import com.localmind.data.chat.MessageStats
import com.localmind.data.chat.Role
import com.localmind.data.chat.ToolRecord
import kotlinx.coroutines.withTimeoutOrNull

internal val ContentWidth = 720.dp

/** [conversation] is null for a new chat. [onBack] is null when the history is visible next to the conversation. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConversationPane(
    conversation: ConversationThread?,
    runnerState: RunnerState,
    activeReply: ActiveReply?,
    viewModel: ChatViewModel,
    actions: ConversationActions,
    onBack: (() -> Unit)?,
    onChooseModel: () -> Unit,
    onModelSettings: (Long?) -> Unit,
) {
    val active = activeReply?.takeIf { it.conversationId == conversation?.id }
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val approval by viewModel.approval.collectAsStateWithLifecycle()
    val speaking by viewModel.speaking.collectAsStateWithLifecycle()
    val remembered by viewModel.rememberedTexts.collectAsStateWithLifecycle()
    val undoMemory = remember(remembered) { MemoryUndo(remembered, viewModel::undoRemember) }
    val heat by viewModel.heatStatus.collectAsStateWithLifecycle()
    val canAnswer = runnerState is RunnerState.Ready && !busy && active == null
    val private by viewModel.private.collectAsStateWithLifecycle()
    val canBeNormal by viewModel.canBeNormal.collectAsStateWithLifecycle()
    val aside by viewModel.aside.collectAsStateWithLifecycle()
    val model by viewModel.currentModel.collectAsStateWithLifecycle()
    val stronger by viewModel.stronger.collectAsStateWithLifecycle()
    val project by viewModel.project.collectAsStateWithLifecycle()
    val showsProjects by viewModel.showsProjects.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Message?>(null) }
    var statsOf by remember { mutableStateOf<MessageStats?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        conversation?.title ?: stringResource(if (private) R.string.private_chat else R.string.new_chat),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                        }
                    }
                },
                actions = {
                    conversation?.takeIf { !it.temporary }?.let { ConversationMenu(ConversationRef(it.id, it.title, it.pinned), actions) }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val messages = conversation?.messages.orEmpty()
            val listState = rememberLazyListState()
            FollowEnd(listState, conversation?.id, messages.lastOrNull()?.message?.id, active != null)
            LazyColumn(
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                state = listState,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                items(messages, key = { it.message.id }) { item ->
                    val message = item.message
                    CompositionLocalProvider(LocalMemoryUndo provides undoMemory) { MessageItem(
                        item = item,
                        activeReply = active?.takeIf { it.messageId == message.id },
                        canAnswer = canAnswer,
                        asking = approval?.call?.id,
                        onDecide = viewModel::decide,
                        onVersion = { viewModel.showVersion(item, it) },
                        onRegenerate = { viewModel.regenerate(message) },
                        onEdit = { editing = message },
                        onBranch = { viewModel.branch(message) },
                        onStats = { statsOf = message.stats },
                        loadThumbnail = viewModel::thumbnail,
                        speaking = speaking == message.id,
                        onReadAloud = { viewModel.readAloud(message) },
                    ) }
                    conversation?.summary?.takeIf { it.until == message.id }?.let { SummaryMark(it.text) }
                }
                stronger?.takeIf { active == null }?.let { better ->
                    item {
                        TextButton(onClick = { messages.lastOrNull()?.let { viewModel.answerWith(better, it.message) } }) {
                            Text(stringResource(R.string.try_stronger_model, better.name))
                        }
                    }
                }
                // For example a message sent before a model was loaded.
                val last = messages.lastOrNull()?.message
                if (last?.role == Role.USER && active == null) {
                    item {
                        TextButton(onClick = { viewModel.answer(last) }, enabled = runnerState !is RunnerState.Loading) {
                            Text(stringResource(R.string.answer_now))
                        }
                    }
                }
            }
            if (heat >= Heat.HOT) {
                Text(stringResource(R.string.phone_hot), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (conversation?.temporary ?: private) {
                Row(Modifier.widthIn(max = ContentWidth).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.private_body), Modifier.weight(1f, fill = false).padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                    )
                    if (canBeNormal) TextButton(onClick = viewModel::makeNormal) { Text(stringResource(R.string.make_normal)) }
                }
            }
            active?.let { LiveStats(it) }
            project?.let {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProjectChip(it, Modifier.weight(1f, fill = false)) { viewModel.showProjects(true) }
                    AssistChip(onClick = { viewModel.openCanvas(null) }, label = { Text(stringResource(R.string.canvas_open)) }, leadingIcon = { Icon(painterResource(R.drawable.ic_description), null, Modifier.size(18.dp)) })
                }
            }
            (runnerState as? RunnerState.Failed)?.let { ErrorText(it.message, Modifier.widthIn(max = ContentWidth).padding(horizontal = 16.dp)) }
            ModelBar(runnerState, model?.name, onChooseModel)
            Composer(
                conversationId = conversation?.id,
                writing = activeReply != null,
                viewModel = viewModel,
                onModelSettings = onModelSettings,
                onRun = { suggestion, text ->
                    when (suggestion.command) {
                        Command.MODEL -> onChooseModel()
                        Command.SETTINGS -> onModelSettings(model?.id)
                        Command.EXPORT -> conversation?.let { actions.export(ConversationRef(it.id, it.title)) }
                        else -> viewModel.run(suggestion, text)
                    }
                },
            )
        }
    }

    editing?.let { message ->
        EditDialog(
            text = message.content,
            onDismiss = { editing = null },
            onConfirm = {
                viewModel.edit(message, it)
                editing = null
            },
        )
    }
    if (showsProjects) ProjectSheet(project, viewModel::setProject, viewModel::openCanvas, viewModel::undo, onDismiss = { viewModel.showProjects(false) })
    val canvas by viewModel.canvas.collectAsStateWithLifecycle()
    canvas?.let { file ->
        val projects: ProjectViewModel = hiltViewModel()
        val current = remember(project) { project?.let(projects::open) }
        if (current == null) viewModel.closeCanvas() else {
            CodeCanvas(
                current, file.ifEmpty { null }, version = active?.steps?.sumOf { step -> step.calls.count { it.state == ToolRecord.State.DONE } } ?: -1, writing = active != null, projects,
                onAsk = {
                    viewModel.closeCanvas()
                    viewModel.showProjects(false)
                    viewModel.send(it)
                },
                onDismiss = viewModel::closeCanvas,
            )
        }
    }
    aside?.let { AsideSheet(it, viewModel::closeAside) }
    statsOf?.let { StatsSheet(it, onDismiss = { statsOf = null }) }
}

/** Tells that the chat writes code, and where. */
@Composable
private fun ProjectChip(id: String, modifier: Modifier, onClick: () -> Unit) = AssistChip(
    onClick = onClick, modifier = modifier, label = { Text(stringResource(R.string.code_in, id.substringAfterLast('/')), maxLines = 1, overflow = TextOverflow.Ellipsis) },
    leadingIcon = { Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(18.dp)) },
)

/** Keeps the end of the conversation in view while the model writes, until the user scrolls away from it. */
@Composable
private fun FollowEnd(state: LazyListState, conversationId: Long?, lastMessageId: Long?, writing: Boolean) {
    var following by remember(conversationId) { mutableStateOf(true) }
    val dragged by state.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged, state.isScrollInProgress) {
        if (dragged) following = false else if (!state.isScrollInProgress && !state.canScrollForward) following = true
    }
    LaunchedEffect(conversationId, lastMessageId) { following = true }
    LaunchedEffect(conversationId, lastMessageId, writing, following) {
        if (!following) return@LaunchedEffect
        val follow = suspend {
            snapshotFlow { state.canScrollForward to state.layoutInfo.visibleItemsInfo.lastOrNull()?.size }.collect { (more, _) ->
                if (more) state.scrollToItem(state.layoutInfo.totalItemsCount - 1, Int.MAX_VALUE / 2)
            }
        }
        // Formatted text and buttons appear a moment after the message itself.
        if (writing) follow() else withTimeoutOrNull(1_000) { follow() }
    }
}

/** Tells who answers. [next] is the name of a model that loads by itself with the next message. */
@Composable
internal fun ModelBar(state: RunnerState, next: String? = null, onClick: () -> Unit) {
    TextButton(onClick = onClick, Modifier.widthIn(max = ContentWidth)) {
        Icon(painterResource(R.drawable.ic_smartphone), null, Modifier.size(18.dp))
        Text(
            when (state) {
                RunnerState.Idle -> next ?: stringResource(R.string.choose_model)
                is RunnerState.Loading -> stringResource(R.string.loading_percent, state.model.name, (state.progress * 100).toInt())
                is RunnerState.Ready -> state.model.name
                is RunnerState.Failed -> stringResource(R.string.load_failed, state.model.name)
            },
            Modifier.padding(start = 8.dp),
            color = if (state is RunnerState.Failed) MaterialTheme.colorScheme.error else Color.Unspecified,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.size(18.dp))
    }
}

/** Starts listening, after asking for the microphone if necessary. */
@Composable
internal fun rememberListen(viewModel: ChatViewModel, start: () -> Unit = viewModel::listen): () -> Unit {
    val context = LocalContext.current
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) start() }
    return {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            start()
        } else {
            microphone.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}

@Composable
private fun Composer(conversationId: Long?, writing: Boolean, viewModel: ChatViewModel, onModelSettings: (Long?) -> Unit, onRun: (Suggestion, String) -> Unit) {
    var field by rememberSaveable(conversationId, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val draft = field.text
    fun setDraft(text: String) {
        field = TextFieldValue(text, TextRange(text.length))
    }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    fun choose(suggestion: Suggestion, text: String) {
        if (suggestion.takesText && text.isEmpty() && suggestion.command != null) {
            setDraft("/${suggestion.word} ")
            return
        }
        onRun(suggestion, text)
        setDraft("")
    }
    fun send() {
        val command = commandIn(draft.trim(), suggestions)
        if (command != null) {
            choose(command.first, command.second)
        } else {
            viewModel.send(draft)
            setDraft("")
        }
    }
    var adding by rememberSaveable { mutableStateOf(false) }
    val files by viewModel.drafts.collectAsStateWithLifecycle()
    val preparing by viewModel.preparing.collectAsStateWithLifecycle()
    val recordingSince by viewModel.recordingSince.collectAsStateWithLifecycle()

    val newText by viewModel.newText.collectAsStateWithLifecycle()
    val heard by viewModel.listening.collectAsStateWithLifecycle()
    LaunchedEffect(newText) {
        newText?.let {
            setDraft(if (draft.isBlank()) it else "$draft $it")
            viewModel.newTextTaken()
        }
    }
    val listen = rememberListen(viewModel)
    val startTalk = rememberListen(viewModel, viewModel::startTalk)

    val tokens by viewModel.draftTokens.collectAsStateWithLifecycle()
    val searchNext by viewModel.searchNext.collectAsStateWithLifecycle()
    if (searchNext) {
        InputChip(
            selected = true,
            onClick = { viewModel.searchNext(false) },
            label = { Text(stringResource(R.string.search_the_web)) },
            modifier = Modifier.padding(horizontal = 16.dp),
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), null, Modifier.size(18.dp)) },
        )
    }
    DraftAttachments(files, preparing, tokens, viewModel::thumbnail, viewModel::detach)
    AttachMenu(adding, { adding = false }, viewModel, onModelSettings) {
        setDraft(it + draft.takeIf { text -> !text.startsWith("/") }.orEmpty())
        focus.requestFocus()
        keyboard?.show()
    }
    recordingSince?.let {
        RecordingBar(it, onDiscard = { viewModel.stopRecording(keep = false) }, onDone = { viewModel.stopRecording(keep = true) })
        return
    }
    CommandList(suggestionsFor(draft, suggestions)) {
        if (it.takesText) setDraft("/${it.word} ") else choose(it, "")
    }
    Row(
        Modifier
            .widthIn(max = ContentWidth)
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        FilledTonalIconButton(onClick = { adding = true }, Modifier.size(56.dp)) {
            Icon(painterResource(R.drawable.ic_add), stringResource(R.string.add_to_message))
        }
        TextField(
            value = heard?.let { TextFieldValue(if (draft.isBlank()) it else "$draft $it") } ?: field,
            readOnly = heard != null,
            onValueChange = { field = it },
            modifier = Modifier.weight(1f).focusRequester(focus),
            placeholder = { Text(stringResource(if (heard == null) R.string.message_hint else R.string.listening)) },
            trailingIcon = if (draft.isNotBlank() || heard != null || writing) null else {
                { IconButton(onClick = startTalk) { Icon(painterResource(R.drawable.ic_graphic_eq), stringResource(R.string.talk_start)) } }
            },
            maxLines = 6,
            shape = RoundedCornerShape(28.dp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )
        // A side question does not have to wait for the end of a reply.
        if (writing && !draft.startsWith("/${Command.BTW.word} ")) {
            FilledIconButton(onClick = viewModel::stop, Modifier.size(56.dp)) {
                Icon(painterResource(R.drawable.ic_stop), stringResource(R.string.stop))
            }
        } else if (heard != null) {
            FilledIconButton(onClick = viewModel::finishListening, Modifier.size(56.dp)) {
                Icon(painterResource(R.drawable.ic_stop), stringResource(R.string.finish_speaking))
            }
        } else if (draft.isBlank() && files.isEmpty() && preparing == 0) {
            FilledIconButton(onClick = listen, Modifier.size(56.dp)) { Icon(painterResource(R.drawable.ic_mic), stringResource(R.string.speak)) }
        } else {
            FilledIconButton(
                onClick = ::send,
                modifier = Modifier.size(56.dp),
                enabled = preparing == 0 && (draft.isNotBlank() || files.isNotEmpty()),
            ) {
                Icon(painterResource(R.drawable.ic_arrow_upward), stringResource(R.string.send))
            }
        }
    }
}

/** Below the messages that the model knows only from a summary. */
@Composable
private fun SummaryMark(text: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.widthIn(max = ContentWidth).fillMaxWidth().padding(top = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton(onClick = { open = !open }) { Text(stringResource(if (open) R.string.summary_hide else R.string.summary_show)) }
        if (open) Text(text, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

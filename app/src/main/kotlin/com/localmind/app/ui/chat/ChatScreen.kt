package com.localmind.app.ui.chat

import com.localmind.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.layout.PaneAdaptedValue
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldPaneScope
import androidx.compose.material3.adaptive.navigation.NavigableListDetailPaneScaffold
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.ui.components.LocalDockSpace
import com.localmind.app.ui.models.ModelSheet
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** What menus and dialogs need to know about a conversation. */
data class ConversationRef(val id: Long, val title: String, val pinned: Boolean = false)

/** What the menu of a conversation can do. */
class ConversationActions(
    val rename: (ConversationRef) -> Unit,
    val delete: (ConversationRef) -> Unit,
    val export: (ConversationRef) -> Unit,
    val settings: (ConversationRef) -> Unit,
    val pin: (ConversationRef) -> Unit,
)

/**
 * History and conversation: side by side on wide screens, one at a time on phones.
 * [onFillScreen] reports whether the conversation has the screen to itself.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun ChatScreen(onFillScreen: (Boolean) -> Unit, onManageModels: () -> Unit, onModelSettings: (Long?) -> Unit, onChatSettings: (Long) -> Unit, viewModel: ChatViewModel = hiltViewModel()) {
    val navigator = rememberListDetailPaneScaffoldNavigator<Nothing>()
    val scope = rememberCoroutineScope()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val conversation by viewModel.open.collectAsStateWithLifecycle()
    val runnerState by viewModel.runnerState.collectAsStateWithLifecycle()
    val activeReply by viewModel.activeReply.collectAsStateWithLifecycle()

    val listVisible = navigator.scaffoldValue[ListDetailPaneScaffoldRole.List] != PaneAdaptedValue.Hidden
    LaunchedEffect(listVisible) { onFillScreen(!listVisible) }

    var renaming by remember { mutableStateOf<ConversationRef?>(null) }
    var deleting by remember { mutableStateOf<ConversationRef?>(null) }
    var choosingModel by rememberSaveable { mutableStateOf(false) }

    // 0 stands for all chats. Kept here because the file picker may outlive this screen.
    var exportId by rememberSaveable { mutableStateOf(0L) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) viewModel.export(exportId.takeIf { it != 0L }, uri)
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.import(uri)
    }
    val actions = ConversationActions(
        rename = { renaming = it },
        delete = { deleting = it },
        settings = { onChatSettings(it.id) },
        pin = { viewModel.pin(it.id, !it.pinned) },
        export = {
            exportId = it.id
            exporter.launch(it.title.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().ifEmpty { "chat" } + ".json")
        },
    )

    val snackbars = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) { viewModel.notices.collect { snackbars.showSnackbar(it) } }
    val usage by viewModel.usage.collectAsStateWithLifecycle()
    usage?.let { text ->
        AlertDialog(
            onDismissRequest = viewModel::closeUsage,
            title = { Text(stringResource(R.string.usage_title)) },
            text = { Text(text) },
            confirmButton = { TextButton(viewModel::closeUsage) { Text(stringResource(android.R.string.ok)) } },
        )
    }

    fun show(id: Long?) {
        viewModel.open(id)
        scope.launch {
            viewModel.opened(id)
            navigator.navigateTo(ListDetailPaneScaffoldRole.Detail)
        }
    }

    LaunchedEffect(viewModel) { viewModel.openedOutside.filterNotNull().collect { show(viewModel.takeOpened() ?: return@collect) } }

    val listen by rememberUpdatedState(rememberListen(viewModel))
    LaunchedEffect(viewModel) {
        viewModel.shared.filterNotNull().collect {
            val wantsToSpeak = viewModel.takeShared()
            navigator.navigateTo(ListDetailPaneScaffoldRole.Detail)
            if (wantsToSpeak) listen()
        }
    }

    Box(Modifier.fillMaxSize()) {
        NavigableListDetailPaneScaffold(
            navigator = navigator,
            listPane = {
                FocusSafePane {
                    HistoryPane(
                        query = query,
                        history = history,
                        // On a phone the list is never next to the open conversation, so nothing is highlighted.
                        selectedId = conversation?.id.takeIf {
                            navigator.scaffoldValue[ListDetailPaneScaffoldRole.Detail] != PaneAdaptedValue.Hidden
                        },
                        onSearch = viewModel::search,
                        onOpen = ::show,
                        actions = actions,
                        onExportAll = {
                            exportId = 0L
                            exporter.launch("localwits-chats.json")
                        },
                        onImport = { importer.launch(arrayOf("application/json", "application/octet-stream", "text/*")) },
                    )
                }
            },
            detailPane = {
                FocusSafePane {
                    TalkScreen(viewModel.talk, onClose = viewModel::endTalk)
                    ConversationPane(
                        conversation = conversation,
                        runnerState = runnerState,
                        activeReply = activeReply,
                        viewModel = viewModel,
                        actions = actions,
                        onBack = if (listVisible) null else ({ scope.launch { navigator.navigateBack() } }),
                        onChooseModel = { choosingModel = true },
                        onModelSettings = onModelSettings,
                    )
                }
            },
        )
        SnackbarHost(
            snackbars,
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
                .padding(bottom = 80.dp + if (listVisible) LocalDockSpace.current else 0.dp),
        )
    }

    if (choosingModel) {
        ModelSheet(
            onDismiss = { choosingModel = false },
            onManage = {
                choosingModel = false
                onManageModels()
            },
            onSettings = {
                choosingModel = false
                onModelSettings(it)
            },
        )
    }
    renaming?.let { target ->
        RenameDialog(
            title = target.title,
            onDismiss = { renaming = null },
            onConfirm = {
                viewModel.rename(target.id, it)
                renaming = null
            },
        )
    }
    deleting?.let { target ->
        DeleteDialog(
            title = target.title,
            onDismiss = { deleting = null },
            onConfirm = {
                deleting = null
                viewModel.delete(target.id)
                if (!listVisible) scope.launch { navigator.navigateBack() }
            },
        )
    }
}

/**
 * The scaffold moves focus to the pane it shows. Without a target of its own the pane would pass that on to its
 * first text field, and the keyboard would open by itself.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
private fun ThreePaneScaffoldPaneScope.FocusSafePane(content: @Composable () -> Unit) {
    AnimatedPane { Box(Modifier.focusTarget()) { content() } }
}

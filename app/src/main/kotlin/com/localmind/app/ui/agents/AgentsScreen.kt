package com.localmind.app.ui.agents

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.ui.settings.SwitchItem
import com.localmind.app.agent.AgentTool
import com.localmind.app.agent.AppTools
import com.localmind.app.agent.ServerState
import com.localmind.app.agent.ShizukuState
import com.localmind.app.agent.WebSearch
import com.localmind.app.ui.components.ChoiceCard
import com.localmind.app.ui.components.ErrorText
import com.localmind.app.ui.components.LargeTitleScaffold
import com.localmind.app.ui.components.ToolUsePicker
import com.localmind.app.ui.components.cardItemColors
import com.localmind.app.ui.settings.SectionTitle
import com.localmind.app.ui.settings.SwitchItem
import com.localmind.data.agent.AgentSettings
import com.localmind.data.agent.Autonomy
import com.localmind.data.agent.McpServer

private val stepChoices = listOf(3, 5, 10, 20, 50, 0)

@Composable
fun AgentsScreen(viewModel: AgentsViewModel = hiltViewModel()) {
    val agent = viewModel.agent.collectAsStateWithLifecycle().value ?: return
    val toolUse by viewModel.toolUse.collectAsStateWithLifecycle()
    val shizuku by viewModel.shizuku.collectAsStateWithLifecycle()
    val states by viewModel.serverStates.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    var openServer by rememberSaveable { mutableStateOf<String?>(null) }
    var askingKey by rememberSaveable { mutableStateOf(false) }
    // The user may come back from Shizuku.
    LifecycleResumeEffect(Unit) {
        viewModel.refreshShizuku()
        onPauseOrDispose { }
    }

    LargeTitleScaffold(stringResource(R.string.tab_agents)) { padding ->
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            GoalsSection(viewModel)
            AssistantSection(agent)
            MemorySection(agent, viewModel)
            LibrarySection(viewModel)
            SearchSection(agent, viewModel) { askingKey = true }

            SectionTitle(R.string.tool_use)
            ToolUsePicker(toolUse, supported = null, viewModel::setToolUse, 0, 4)
            ChoiceCard(
                stringResource(R.string.autonomy), stringResource(agent.autonomy.body), Autonomy.entries, agent.autonomy,
                onSelect = { choice -> viewModel.change { it.copy(autonomy = choice) } }, label = { stringResource(it.label) }, 1, 4,
            )
            ChoiceCard(
                stringResource(R.string.max_steps), stringResource(R.string.max_steps_body), stepChoices, agent.maxSteps,
                onSelect = { choice -> viewModel.change { it.copy(maxSteps = choice) } },
                label = { if (it == 0) stringResource(R.string.no_limit) else it.toString() }, 2, 4,
            )
            SwitchItem(R.string.all_tools, R.string.all_tools_body, 3, 4, agent.allTools) { on -> viewModel.change { it.copy(allTools = on) } }
            if (agent.autonomy == Autonomy.FULL && agent.shizuku) Warning(R.string.autonomy_warning)

            SectionTitle(R.string.servers)
            val count = agent.servers.size + 1
            agent.servers.forEachIndexed { index, server -> ServerItem(server, states[server.id], index, count, viewModel) { openServer = server.id } }
            SegmentedListItem(
                onClick = { adding = true },
                shapes = ListItemDefaults.segmentedShapes(count - 1, count),
                colors = cardItemColors(),
                leadingContent = { Icon(painterResource(R.drawable.ic_add), null) },
                supportingContent = { Text(stringResource(R.string.add_server_body)) },
            ) { Text(stringResource(R.string.add_server)) }

            Skills(agent, viewModel)

            SectionTitle(R.string.app_tools)
            viewModel.appTools.forEachIndexed { index, tool ->
                ToolItem(tool, agent, index, viewModel.appTools.size, viewModel, onSources = { askingKey = true }.takeIf { tool.key == AppTools.WEB_SEARCH })
            }

            SectionTitle(R.string.phone_control)
            Shizuku(agent, shizuku, viewModel)
        }
    }

    if (adding) ServerDialog(null, emptyMap(), { adding = false }) { name, url, headers -> viewModel.save(null, name, url, headers) }
    agent.servers.find { it.id == openServer }?.let { ServerSheet(it, agent, states[it.id], viewModel) { openServer = null } }
    if (askingKey) SearchKeyDialog(viewModel) { askingKey = false }
}

@Composable
private fun Warning(@StringRes text: Int) {
    Surface(Modifier.padding(top = 8.dp), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.errorContainer) {
        Row(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_error), null)
            Text(stringResource(text), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** A switch for the tool, and whether it runs without questions. */
@Composable
private fun ToolItem(tool: AgentTool, agent: AgentSettings, index: Int, count: Int, viewModel: AgentsViewModel, onSources: (() -> Unit)? = null) = ToolRow(
    title = tool.title,
    description = tool.spec.description,
    enabled = tool.key !in agent.disabledTools,
    always = tool.key in agent.alwaysAllowed,
    canAllow = agent.autonomy == Autonomy.CHOSEN && !tool.harmless,
    onEnable = { on -> viewModel.change { it.copy(disabledTools = if (on) it.disabledTools - tool.key else it.disabledTools + tool.key) } },
    onAlways = { on -> viewModel.change { it.copy(alwaysAllowed = if (on) it.alwaysAllowed + tool.key else it.alwaysAllowed - tool.key) } },
    index, count, onSources,
)

@Composable
private fun ToolRow(
    title: String, description: String, enabled: Boolean, always: Boolean, canAllow: Boolean,
    onEnable: (Boolean) -> Unit, onAlways: (Boolean) -> Unit, index: Int, count: Int, onSources: (() -> Unit)? = null,
) {
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = cardItemColors(),
        supportingContent = {
            Column {
                Text(description, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (enabled && canAllow) {
                    TextButton(onClick = { onAlways(!always) }) {
                        Text(stringResource(if (always) R.string.runs_without_asking else R.string.asks_first))
                    }
                }
                if (enabled && onSources != null) TextButton(onSources) { Text(stringResource(R.string.search_keys)) }
            }
        },
        trailingContent = { Switch(enabled, onEnable, Modifier.semantics { contentDescription = title }) },
    ) { Text(title) }
}

@Composable
private fun Shizuku(agent: AgentSettings, state: ShizukuState, viewModel: AgentsViewModel) {
    val links = LocalUriHandler.current
    val count = if (agent.shizuku) viewModel.phoneTools.size + 1 else 1
    SwitchItem(
        stringResource(R.string.shizuku), stringResource(R.string.shizuku_body), 0, count, agent.shizuku,
    ) { on ->
        viewModel.change { it.copy(shizuku = on) }
        if (on) viewModel.askShizuku()
    }
    if (!agent.shizuku) return
    val (text, button) = when (state) {
        ShizukuState.NOT_INSTALLED -> R.string.shizuku_missing to R.string.shizuku_get
        ShizukuState.NOT_RUNNING -> R.string.shizuku_stopped to R.string.shizuku_open
        ShizukuState.NO_PERMISSION -> R.string.shizuku_refused to R.string.shizuku_ask
        ShizukuState.READY -> R.string.shizuku_ready to null
    }
    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(text), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (button != null) {
            TextButton(
                onClick = {
                    when (state) {
                        ShizukuState.NOT_INSTALLED -> links.openUri("https://shizuku.rikka.app/download/")
                        ShizukuState.NOT_RUNNING -> if (!viewModel.openShizuku()) links.openUri("https://shizuku.rikka.app/guide/setup/")
                        else -> viewModel.askShizuku()
                    }
                },
            ) { Text(stringResource(button)) }
        }
    }
    viewModel.phoneTools.forEachIndexed { index, tool -> ToolItem(tool, agent, index + 1, count, viewModel) }
}

@Composable
private fun ServerItem(server: McpServer, state: ServerState?, index: Int, count: Int, viewModel: AgentsViewModel, onOpen: () -> Unit) {
    SegmentedListItem(
        onClick = onOpen,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = cardItemColors(),
        supportingContent = { ServerLine(server, state) { viewModel.signIn(server) } },
        trailingContent = {
            Switch(server.enabled, { on -> viewModel.change { all -> all.withServer(server.id) { it.copy(enabled = on) } } }, Modifier.semantics { contentDescription = server.name })
        },
    ) { Text(server.name) }
}

@Composable
private fun ServerLine(server: McpServer, state: ServerState?, onSignIn: () -> Unit) {
    if (state is ServerState.Failed) {
        ErrorText(state.message)
    } else if (state is ServerState.NeedsSignIn) {
        Button(onClick = onSignIn, Modifier.padding(top = 4.dp)) { Text(stringResource(R.string.server_sign_in)) }
    } else if (state is ServerState.SigningIn) {
        // Tapping again starts over, for those who have closed the browser.
        TextButton(onClick = onSignIn) { Text(stringResource(R.string.server_signing_in)) }
    } else {
        Text(
            if (state is ServerState.Connecting) stringResource(R.string.server_connecting)
            else pluralStringResource(R.plurals.tools_count, server.tools.size, server.tools.size),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServerSheet(server: McpServer, agent: AgentSettings, state: ServerState?, viewModel: AgentsViewModel, onDismiss: () -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            Row(Modifier.padding(start = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(server.name, style = MaterialTheme.typography.headlineSmall)
                    ServerLine(server, state) { viewModel.signIn(server) }
                }
                IconButton(onClick = { viewModel.refresh(server) }, enabled = state !is ServerState.Connecting) {
                    Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.server_refresh))
                }
                IconButton(onClick = { editing = true }) { Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.edit_server)) }
                IconButton(onClick = { deleting = true }) { Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete_server)) }
            }
            server.tools.forEachIndexed { index, tool ->
                val key = server.keyOf(tool.name)
                ToolRow(
                    tool.title, tool.description, enabled = tool.name !in server.disabledTools, always = key in agent.alwaysAllowed,
                    canAllow = agent.autonomy == Autonomy.CHOSEN,
                    onEnable = { on ->
                        viewModel.change { all ->
                            all.withServer(server.id) { it.copy(disabledTools = if (on) it.disabledTools - tool.name else it.disabledTools + tool.name) }
                        }
                    },
                    onAlways = { on -> viewModel.change { it.copy(alwaysAllowed = if (on) it.alwaysAllowed + key else it.alwaysAllowed - key) } },
                    index, server.tools.size,
                )
            }
        }
    }
    if (editing) ServerDialog(server, viewModel.headersOf(server), { editing = false }) { name, url, headers -> viewModel.save(server, name, url, headers) }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.delete_server)) },
            text = { Text(stringResource(R.string.delete_server_body, server.name)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.remove(server)
                    onDismiss()
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Tells where the web search looks, and takes keys for better results. */
@Composable
private fun SearchKeyDialog(viewModel: AgentsViewModel, onDismiss: () -> Unit) {
    val stored by viewModel.keys.collectAsStateWithLifecycle()
    // Not saveable, so that they are written nowhere.
    var tavily by remember { mutableStateOf("") }
    var brave by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.search_keys)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.search_keys_body))
                SearchKey("Tavily", "https://app.tavily.com/home", WebSearch.TAVILY_KEY in stored, tavily, { tavily = it }) { viewModel.setSearchKey(WebSearch.TAVILY_KEY, null) }
                SearchKey("Brave Search", "https://api-dashboard.search.brave.com/app/keys", WebSearch.BRAVE_KEY in stored, brave, { brave = it }) { viewModel.setSearchKey(WebSearch.BRAVE_KEY, null) }
                Text(stringResource(R.string.brave_terms), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (tavily.isNotEmpty()) viewModel.setSearchKey(WebSearch.TAVILY_KEY, tavily)
                    if (brave.isNotEmpty()) viewModel.setSearchKey(WebSearch.BRAVE_KEY, brave)
                    onDismiss()
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun SearchKey(name: String, page: String, stored: Boolean, key: String, onChange: (String) -> Unit, onRemove: () -> Unit) {
    val links = LocalUriHandler.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (stored) TextButton(onRemove) { Text(stringResource(R.string.remove_key)) } else TextButton({ links.openUri(page) }) { Text(stringResource(R.string.get_key)) }
    }
    if (stored) Text(stringResource(R.string.key_stored)) else SecretField(R.string.server_key, key) { onChange(it.trim()) }
}

private val Autonomy.label: Int
    @StringRes get() = when (this) {
        Autonomy.ASK -> R.string.autonomy_ask
        Autonomy.CHOSEN -> R.string.autonomy_chosen
        Autonomy.FULL -> R.string.autonomy_full
    }

private val Autonomy.body: Int
    @StringRes get() = when (this) {
        Autonomy.ASK -> R.string.autonomy_ask_body
        Autonomy.CHOSEN -> R.string.autonomy_chosen_body
        Autonomy.FULL -> R.string.autonomy_full_body
    }

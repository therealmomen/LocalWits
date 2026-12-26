package com.localmind.app.ui.agents

import androidx.compose.ui.Alignment
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.layout.Row
import com.localmind.data.agent.OwnSource
import com.localmind.app.agent.HEALTH
import com.localmind.app.agent.SPORTS
import com.localmind.app.agent.RATES
import com.localmind.app.agent.NEWS
import com.localmind.app.agent.PRICES
import com.localmind.app.agent.WEATHER
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Dialog
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.agent.AppTools
import com.localmind.app.agent.WebSearch
import com.localmind.app.agent.WebSource
import com.localmind.app.ui.components.ChoiceCard
import com.localmind.app.ui.components.cardItemColors
import com.localmind.app.ui.settings.SectionTitle
import com.localmind.app.ui.settings.SwitchItem
import com.localmind.data.agent.AgentSettings

/** The search engine in the app: what it asks, its keys, and a field to try it without a model. */
@Composable
internal fun SearchSection(agent: AgentSettings, viewModel: AgentsViewModel, onKeys: () -> Unit) {
    val keys by viewModel.keys.collectAsStateWithLifecycle()
    val trial by viewModel.trial.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    val on = AppTools.WEB_SEARCH !in agent.disabledTools
    val count = if (!on) 1 else if (agent.searchWith == "builtin") 5 else 4

    SectionTitle(R.string.search_engine)
    SwitchItem(R.string.search_engine_use, R.string.search_engine_use_body, 0, count, on) { use ->
        viewModel.change { it.copy(disabledTools = if (use) it.disabledTools - AppTools.WEB_SEARCH else it.disabledTools + AppTools.WEB_SEARCH) }
    }
    if (!on) return
    ChoiceCard(
        stringResource(R.string.search_with), stringResource(R.string.search_with_body), searchers.keys.toList(), agent.searchWith,
        onSelect = { choice -> viewModel.change { it.copy(searchWith = choice) } }, label = { stringResource(searchers.getValue(it)) }, 1, count,
    )
    var showsSources by rememberSaveable { mutableStateOf(false) }
    if (agent.searchWith == "builtin") {
        SegmentedListItem(
            onClick = { showsSources = true },
            shapes = ListItemDefaults.segmentedShapes(2, count),
            colors = cardItemColors(),
            supportingContent = { Text(stringResource(R.string.builtin_sources_body)) },
            trailingContent = {
                FilledTonalIconButton({ showsSources = true }) { Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.builtin_sources)) }
            },
        ) { Text(stringResource(R.string.builtin_sources)) }
    }
    if (showsSources) SourcesPage(agent, viewModel) { showsSources = false }
    SegmentedListItem(
        onClick = onKeys,
        shapes = ListItemDefaults.segmentedShapes(count - 2, count),
        colors = cardItemColors(),
        supportingContent = { Text(if (WebSearch.TAVILY_KEY !in keys && WebSearch.BRAVE_KEY !in keys) stringResource(R.string.search_keys_none) else stringResource(R.string.search_keys_some)) },
    ) { Text(stringResource(R.string.search_keys)) }
    Surface(shape = ListItemDefaults.segmentedShapes(count - 1, count).shape, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp)) {
            OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.search_try)) }, supportingText = { Text(stringResource(R.string.search_try_body)) },
                trailingIcon = {
                    if (trial is Trial.Running) CircularProgressIndicator(Modifier.padding(12.dp))
                    else IconButton({ viewModel.trySearch(query) }, enabled = query.isNotBlank()) { Icon(painterResource(R.drawable.ic_search), stringResource(R.string.search_try)) }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { viewModel.trySearch(query) }),
            )
            (trial as? Trial.Done)?.let { SelectionContainer { Text(it.text, style = MaterialTheme.typography.bodyMedium) } }
        }
    }
}

/** Everything the built-in search can ask, on a page of its own. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SourcesPage(agent: AgentSettings, viewModel: AgentsViewModel, onClose: () -> Unit) {
    val rows = WebSource.entries.map { Triple(it.name, it.title, it.body) } +
        Triple(WEATHER, stringResource(R.string.source_weather_title), R.string.source_weather) +
        Triple(PRICES, stringResource(R.string.source_prices_title), R.string.source_prices) +
        Triple(NEWS, stringResource(R.string.source_news_title), R.string.source_news) +
        Triple(RATES, stringResource(R.string.source_rates_title), R.string.source_rates) +
        Triple(SPORTS, stringResource(R.string.source_sports_title), R.string.source_sports) +
        Triple(HEALTH, stringResource(R.string.source_health_title), R.string.source_health)
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.builtin_sources)) },
                    navigationIcon = { IconButton(onClose) { Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back)) } },
                )
            },
        ) { padding ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(padding).padding(16.dp), Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                rows.forEachIndexed { index, (name, title, body) ->
                    SwitchItem(title, stringResource(body), index, rows.size, name !in agent.searchWithout) { use ->
                        viewModel.change { it.copy(searchWithout = if (use) it.searchWithout - name else it.searchWithout + name) }
                    }
                }
                OwnSources(agent, viewModel)
                SwitchItem(R.string.search_reads, R.string.search_reads_body, 0, 1, agent.searchReadsPage) { use -> viewModel.change { it.copy(searchReadsPage = use) } }
            }
        }
    }
}

/** The user's own sources, with a way to add one. */
@Composable
private fun OwnSources(agent: AgentSettings, viewModel: AgentsViewModel) {
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    Text(stringResource(R.string.own_sources), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.own_sources_body), style = MaterialTheme.typography.bodySmall)
    agent.ownSources.forEach { source ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(source.name)
                Text(source.url, style = MaterialTheme.typography.bodySmall)
            }
            TextButton({ viewModel.change { it.copy(ownSources = it.ownSources - source) } }) { Text(stringResource(R.string.own_source_remove)) }
        }
    }
    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.own_source_name)) }, singleLine = true)
    OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.own_source_url)) }, singleLine = true)
    FilledTonalButton(
        onClick = {
            val added = OwnSource(name.trim(), url.trim())
            viewModel.change { it.copy(ownSources = it.ownSources.filter { old -> old.name != added.name } + added) }
            name = ""
            url = ""
        },
        enabled = name.isNotBlank() && url.trim().startsWith("https://"),
        modifier = Modifier.padding(bottom = 16.dp),
    ) { Text(stringResource(R.string.own_source_add)) }
}

private val searchers = linkedMapOf(
    "" to R.string.search_auto, "builtin" to R.string.search_builtin, "tavily" to R.string.search_tavily,
    "brave" to R.string.search_brave, "you" to R.string.search_you, "server" to R.string.search_server,
)

private val WebSource.body: Int
    get() = when (this) {
        WebSource.MWMBL -> R.string.source_mwmbl
        WebSource.WIKIPEDIA -> R.string.source_wikipedia
        WebSource.GITHUB -> R.string.source_github
        WebSource.HACKER_NEWS -> R.string.source_hn
        WebSource.STACK_OVERFLOW -> R.string.source_so
        WebSource.BOOKS -> R.string.source_books
        WebSource.CROSSREF -> R.string.source_crossref
        WebSource.PREPRINTS -> R.string.source_preprints
        WebSource.QUESTIONS -> R.string.source_questions
        WebSource.PLACES -> R.string.source_places
        WebSource.DICTIONARY -> R.string.source_dictionary
    }

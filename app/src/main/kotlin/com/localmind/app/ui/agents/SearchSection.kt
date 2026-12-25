package com.localmind.app.ui.agents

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
    val count = if (on) WebSource.entries.size + 5 else 1

    SectionTitle(R.string.search_engine)
    SwitchItem(R.string.search_engine_use, R.string.search_engine_use_body, 0, count, on) { use ->
        viewModel.change { it.copy(disabledTools = if (use) it.disabledTools - AppTools.WEB_SEARCH else it.disabledTools + AppTools.WEB_SEARCH) }
    }
    if (!on) return
    WebSource.entries.forEachIndexed { index, source ->
        SwitchItem(source.title, stringResource(source.body), index + 1, count, source.name !in agent.searchWithout) { use ->
            viewModel.change { it.copy(searchWithout = if (use) it.searchWithout - source.name else it.searchWithout + source.name) }
        }
    }
    SwitchItem(R.string.you_search, R.string.you_search_body, count - 4, count, agent.youSearch) { use -> viewModel.change { it.copy(youSearch = use) } }
    SwitchItem(R.string.search_reads, R.string.search_reads_body, count - 3, count, agent.searchReadsPage) { use -> viewModel.change { it.copy(searchReadsPage = use) } }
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

private val WebSource.body: Int
    get() = when (this) {
        WebSource.MWMBL -> R.string.source_mwmbl
        WebSource.WIKIPEDIA -> R.string.source_wikipedia
        WebSource.GITHUB -> R.string.source_github
    }

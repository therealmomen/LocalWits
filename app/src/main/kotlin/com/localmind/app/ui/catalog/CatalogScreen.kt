package com.localmind.app.ui.catalog

import android.icu.text.CompactDecimalFormat
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.model.formatBytes
import com.localmind.app.ui.components.EmptyState
import com.localmind.app.ui.components.cardItemColors
import com.localmind.data.hub.Family
import com.localmind.data.hub.HubFilter
import com.localmind.data.hub.HubSort
import com.localmind.data.hub.ModelFormat
import com.localmind.data.hub.ParameterRange
import java.util.Locale

/** Finds models on Hugging Face and downloads them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatalogScreen(onBack: () -> Unit, viewModel: CatalogViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val starters by viewModel.starters.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val installed by viewModel.installed.collectAsStateWithLifecycle()
    val downloading by viewModel.downloading.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()

    val nearEnd by remember {
        derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.let { it.index >= list.layoutInfo.totalItemsCount - 5 } == true }
    }
    val rows = state.rows
    LaunchedEffect(nearEnd, rows?.size) { if (nearEnd) viewModel.loadMore() }
    // Models come in out of order. The list stays at its top until the user scrolls.
    var scrolled by rememberSaveable(filter) { mutableStateOf(false) }
    val dragged by list.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged) { if (dragged) scrolled = true }
    LaunchedEffect(filter, rows?.firstOrNull()?.model?.id) { if (!scrolled) list.scrollToItem(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.find_models)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back)) }
                },
                actions = {
                    IconButton(onClick = viewModel::refresh) { Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.refresh_list)) }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            SearchField(filter.query) { viewModel.setFilter(viewModel.filter.value.copy(query = it)) }
            FilterChips(filter, state.licences, viewModel::setFilter)
            error?.let { ErrorLine(it, viewModel::refresh) }
            when {
                rows == null -> if (error == null) Loading(Modifier.fillMaxSize())
                rows.isEmpty() && !state.more -> EmptyState(
                    R.drawable.ic_search, stringResource(R.string.no_matches_title), stringResource(R.string.no_matches_body),
                )
                else -> LazyColumn(
                    state = list,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                ) {
                    val shownStarters = if (filter == HubFilter()) starters else emptyList()
                    if (shownStarters.isNotEmpty()) {
                        item(key = "starters") { ListTitle(stringResource(R.string.starters)) }
                        itemsIndexed(shownStarters, key = { _, row -> "starter ${row.model.id}" }) { index, row ->
                            ModelRow(row, index, shownStarters.size, downloadState(row, installed, downloading.keys)) { open = row.model.id }
                        }
                        item(key = "all") { ListTitle(stringResource(R.string.all_catalog_models)) }
                    }
                    itemsIndexed(rows, key = { _, row -> row.model.id }) { index, row ->
                        ModelRow(row, index, rows.size, downloadState(row, installed, downloading.keys)) { open = row.model.id }
                    }
                    if (state.more && error == null) item(key = "more") { Loading(Modifier.fillMaxWidth()) }
                }
            }
        }
    }

    open?.let { id ->
        val row = (rows.orEmpty() + starters).find { it.model.id == id }
        if (row != null) CatalogSheet(row, viewModel, onDismiss = { open = null })
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit) {
    // The field keeps its own text, so that typing does not wait for the list.
    var text by rememberSaveable { mutableStateOf(query) }
    TextField(
        value = text,
        onValueChange = {
            text = it
            onChange(it.trim())
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        placeholder = { Text(stringResource(R.string.search_models)) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
        trailingIcon = {
            if (text.isNotEmpty()) {
                IconButton(onClick = {
                    text = ""
                    onChange("")
                }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear)) }
            }
        },
        singleLine = true,
        shape = MaterialTheme.shapes.extraLarge,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun FilterChips(filter: HubFilter, licences: List<String>, onChange: (HubFilter) -> Unit) {
    val context = LocalContext.current
    Row(
        Modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ChoiceChip(ModelFormat.entries, filter.format, { onChange(HubFilter(format = it, query = filter.query, sort = filter.sort)) }, selected = true) {
            stringResource(if (it == ModelFormat.GGUF) R.string.format_gguf else R.string.format_litert)
        }
        ChoiceChip(
            HubSort.entries, filter.sort, { onChange(filter.copy(sort = it)) }, selected = false, icon = R.drawable.ic_swap_vert,
        ) { stringResource(it.label) }
        Toggle(R.string.filter_fits, filter.fits) { onChange(filter.copy(fits = it)) }
        Toggle(R.string.filter_uncensored, filter.uncensored) { onChange(filter.copy(uncensored = it)) }
        if (filter.format == ModelFormat.LITERT) Toggle(R.string.filter_gpu, filter.gpu) { onChange(filter.copy(gpu = it)) }
        Toggle(R.string.filter_thinks, filter.thinks) { onChange(filter.copy(thinks = it)) }
        Toggle(R.string.sees_images, filter.sees) { onChange(filter.copy(sees = it)) }
        if (filter.format == ModelFormat.LITERT) Toggle(R.string.hears_audio, filter.hears) { onChange(filter.copy(hears = it)) }
        Toggle(R.string.filter_tools, filter.usesTools) { onChange(filter.copy(usesTools = it)) }
        if (filter.format == ModelFormat.LITERT) Toggle(R.string.speculative_decoding, filter.speculativeDecoding) { onChange(filter.copy(speculativeDecoding = it)) }
        Toggle(R.string.filter_no_login, filter.noLogin) { onChange(filter.copy(noLogin = it)) }
        ChoiceChip(listOf(null) + SIZES, filter.maxBytes, { onChange(filter.copy(maxBytes = it)) }) {
            if (it == null) stringResource(R.string.any_size) else stringResource(R.string.up_to, formatBytes(context, it))
        }
        ChoiceChip(listOf(null) + ParameterRange.entries, filter.parameters, { onChange(filter.copy(parameters = it)) }) {
            when (it) {
                null -> stringResource(R.string.any_parameters)
                ParameterRange.TINY -> stringResource(R.string.parameters_below, "1B")
                ParameterRange.SMALL -> stringResource(R.string.parameters_range, "1–3B")
                ParameterRange.MIDDLE -> stringResource(R.string.parameters_range, "3–8B")
                ParameterRange.LARGE -> stringResource(R.string.parameters_from, "8B")
            }
        }
        ChoiceChip(listOf(null) + CONTEXTS, filter.minContext, { onChange(filter.copy(minContext = it)) }) {
            if (it == null) stringResource(R.string.any_context) else stringResource(R.string.context_from, "${it / 1024}K")
        }
        ChoiceChip(listOf(null) + BITS, filter.bits, { onChange(filter.copy(bits = it)) }) {
            if (it == null) stringResource(R.string.any_quantization) else stringResource(R.string.quantization_bits, it)
        }
        ChoiceChip(listOf(null) + Family.entries, filter.family, { onChange(filter.copy(family = it)) }) {
            it?.label ?: stringResource(R.string.any_family)
        }
        ChoiceChip(listOf(null) + licences, filter.licence, { onChange(filter.copy(licence = it)) }) {
            it ?: stringResource(R.string.any_licence)
        }
    }
}

@Composable
private fun Toggle(label: Int, on: Boolean, onChange: (Boolean) -> Unit) =
    FilterChip(selected = on, onClick = { onChange(!on) }, label = { Text(stringResource(label)) })

/** A chip that opens a menu. */
@Composable
internal fun <T> ChoiceChip(
    choices: List<T>, current: T, onChoose: (T) -> Unit, selected: Boolean = current != choices.first(), icon: Int? = null,
    label: @Composable (T) -> String,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selected,
            onClick = { expanded = true },
            label = { Text(label(current)) },
            leadingIcon = icon?.let { { Icon(painterResource(it), null) } },
            trailingIcon = { Icon(painterResource(R.drawable.ic_expand_more), null) },
        )
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            for (choice in choices) {
                DropdownMenuItem(
                    text = { Text(label(choice)) },
                    onClick = {
                        expanded = false
                        onChoose(choice)
                    },
                )
            }
        }
    }
}

private enum class RowState { NONE, DOWNLOADING, INSTALLED }

private fun downloadState(row: CatalogRow, installed: Set<String>, downloading: Set<String>): RowState {
    val prefix = "${row.model.id}/"
    return when {
        downloading.any { it.startsWith(prefix) } -> RowState.DOWNLOADING
        installed.any { it.startsWith(prefix) } -> RowState.INSTALLED
        else -> RowState.NONE
    }
}

@Composable
private fun ModelRow(row: CatalogRow, index: Int, count: Int, state: RowState, onClick: () -> Unit) {
    val context = LocalContext.current
    val model = row.model
    SegmentedListItem(
        onClick = onClick,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = cardItemColors(),
        supportingContent = {
            Column {
                val sizes = row.details.files.map { it.sizeBytes }
                val size = when (sizes.size) {
                    0 -> null
                    1 -> formatBytes(context, sizes.first())
                    else -> stringResource(R.string.size_range, formatBytes(context, sizes.first()), formatBytes(context, sizes.last()))
                }
                Text(
                    listOfNotNull(model.author, size, pluralStringResource(R.plurals.downloads, model.downloads.toInt(), shortNumber(model.downloads)))
                        .joinToString(" · "),
                )
                val abilities = abilities(row)
                if (abilities.isNotEmpty()) Text(abilities.joinToString(" · "), color = MaterialTheme.colorScheme.primary)
            }
        },
        trailingContent = when {
            state == RowState.INSTALLED -> ({ Icon(painterResource(R.drawable.ic_check_circle), stringResource(R.string.on_this_phone), tint = MaterialTheme.colorScheme.primary) })
            state == RowState.DOWNLOADING -> ({ Icon(painterResource(R.drawable.ic_download), stringResource(R.string.downloading), tint = MaterialTheme.colorScheme.primary) })
            model.needsLogin -> ({ Icon(painterResource(R.drawable.ic_lock), stringResource(R.string.needs_login)) })
            else -> null
        },
    ) { Text(model.name) }
}

/** For example 2.1M. */
internal fun shortNumber(number: Long): String =
    CompactDecimalFormat.getInstance(Locale.getDefault(), CompactDecimalFormat.CompactStyle.SHORT).format(number)

@Composable
internal fun abilities(row: CatalogRow): List<String> {
    val facts = row.details.facts
    return listOfNotNull(
        R.string.filter_uncensored.takeIf { row.model.uncensored },
        R.string.filter_thinks.takeIf { facts?.thinks == true },
        R.string.sees_images.takeIf { facts?.sees == true },
        R.string.hears_audio.takeIf { facts?.hears == true },
        R.string.filter_tools.takeIf { facts?.usesTools == true },
        R.string.speculative_decoding.takeIf { facts?.speculativeDecoding == true },
    ).map { stringResource(it) }
}

@Composable
private fun ListTitle(text: String) = Text(
    text,
    Modifier.padding(start = 8.dp, top = 12.dp, bottom = 6.dp),
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
)

@Composable
private fun Loading(modifier: Modifier) =
    Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }

@Composable
private fun ErrorLine(error: CatalogError, onRetry: () -> Unit) {
    Row(Modifier.padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(if (error == CatalogError.OFFLINE) R.string.catalog_offline else R.string.catalog_busy),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        TextButton(onClick = onRetry) { Text(stringResource(R.string.try_again)) }
    }
}

private val HubSort.label: Int
    get() = when (this) {
        HubSort.DOWNLOADS -> R.string.sort_downloads
        HubSort.LIKES -> R.string.sort_likes
        HubSort.UPDATED -> R.string.sort_updated
    }

private val SIZES = listOf(500_000_000L, 1_000_000_000L, 2_000_000_000L, 3_000_000_000L, 5_000_000_000L)
private val CONTEXTS = listOf(4, 8, 32, 128).map { it * 1024 }
private val BITS = listOf(2, 3, 4, 5, 6, 8, 16)

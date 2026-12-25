package com.localmind.app.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.localmind.app.R
import com.localmind.app.model.formatBytes
import com.localmind.app.search.SearchModel
import com.localmind.app.search.SearchModelState
import com.localmind.app.ui.components.cardItemColors
import com.localmind.data.settings.SearchOptions
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SearchViewModel @Inject constructor(private val settings: SettingsRepository, private val model: SearchModel) : ViewModel() {
    val options: StateFlow<SearchOptions?> = settings.options.map { it.search }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val state: StateFlow<SearchModelState> = model.state

    fun change(change: (SearchOptions) -> SearchOptions) {
        viewModelScope.launch { settings.changeOptions { it.copy(search = change(it.search)) } }
    }

    fun download() = model.download()
    fun pause() = model.pause()
    fun import(uri: Uri) = model.import(uri)
    fun delete() = model.delete()
}

/** The ways to search the documents and old chats on the phone, each with a switch. */
@Composable
internal fun SearchSection(viewModel: SearchViewModel = hiltViewModel()) {
    val options = viewModel.options.collectAsStateWithLifecycle().value ?: return
    val state by viewModel.state.collectAsStateWithLifecycle()
    val showsModel = options.meaning || state !is SearchModelState.Missing
    val count = if (showsModel) 4 else 3

    SectionTitle(R.string.device_search)
    SwitchItem(R.string.search_words, R.string.search_words_body, 0, count, options.words) { on -> viewModel.change { it.copy(words = on) } }
    SwitchItem(R.string.search_spelling, R.string.search_spelling_body, 1, count, options.spelling) { on -> viewModel.change { it.copy(spelling = on) } }
    SwitchItem(R.string.search_meaning, R.string.search_meaning_body, 2, count, options.meaning) { on -> viewModel.change { it.copy(meaning = on) } }
    if (showsModel) ModelCard(state, options.meaning, viewModel)
    Text(
        stringResource(if (options.any) R.string.search_together else R.string.search_all_off), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        color = if (options.any) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun ModelCard(state: SearchModelState, on: Boolean, viewModel: SearchViewModel) {
    val context = LocalContext.current
    val size = formatBytes(context, SearchModel.BYTES)
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::import) }
    Surface(Modifier.fillMaxWidth(), shape = ListItemDefaults.segmentedShapes(3, 4).shape, color = cardItemColors().containerColor) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.search_model), style = MaterialTheme.typography.bodyLarge)
            val text = when (state) {
                is SearchModelState.Missing -> stringResource(R.string.search_model_missing, size)
                is SearchModelState.Downloading -> stringResource(R.string.search_model_arriving, formatBytes(context, state.bytes), size)
                SearchModelState.Checking -> stringResource(R.string.search_model_checking)
                is SearchModelState.Ready -> if (on) stringResource(R.string.search_model_ready, state.done, state.total) else stringResource(R.string.search_model_unused, size)
            }
            Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            (state as? SearchModelState.Missing)?.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            when (state) {
                is SearchModelState.Downloading -> LinearProgressIndicator({ state.bytes.toFloat() / SearchModel.BYTES }, Modifier.fillMaxWidth())
                SearchModelState.Checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
                is SearchModelState.Ready -> if (on && state.done < state.total) LinearProgressIndicator({ state.done.toFloat() / state.total }, Modifier.fillMaxWidth())
                is SearchModelState.Missing -> Unit
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (state) {
                    is SearchModelState.Missing -> {
                        val missing = formatBytes(context, SearchModel.BYTES - state.arrived)
                        TextButton(viewModel::download) { Text(stringResource(if (state.arrived > 0) R.string.search_model_go_on else R.string.search_model_download, missing)) }
                        TextButton({ choose.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.search_model_choose)) }
                    }
                    is SearchModelState.Downloading -> TextButton(viewModel::pause) { Text(stringResource(R.string.pause)) }
                    SearchModelState.Checking -> Unit
                    is SearchModelState.Ready -> TextButton(viewModel::delete) { Text(stringResource(R.string.search_model_delete)) }
                }
            }
        }
    }
}

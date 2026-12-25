package com.localmind.app.ui.models

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.localmind.app.R
import com.localmind.data.model.InstalledModel

/** So many models on the phone can be seen without a search. */
private const val FEW = 8

internal fun isSearchable(models: List<InstalledModel>) = models.size > FEW

internal class ModelFilter(val search: MutableState<String>)

@Composable
internal fun rememberModelFilter() = ModelFilter(rememberSaveable { mutableStateOf("") })

/** The models whose names have all words of [search]. */
internal fun List<InstalledModel>.matching(search: String): List<InstalledModel> {
    val words = search.lowercase().split(' ').filter { it.isNotEmpty() }
    return filter { model -> words.all { it in model.name.lowercase() } }
}

/** All models with their search. [onFind] looks for models to download. */
internal fun LazyListScope.modelList(
    models: List<InstalledModel>, filter: ModelFilter, onFind: (() -> Unit)?, item: @Composable (InstalledModel, index: Int, count: Int) -> Unit,
) {
    val searchable = isSearchable(models)
    val search = if (searchable) filter.search.value else ""
    if (searchable) item(key = "search") { SearchField(filter.search) }
    val shown = models.matching(search)
    if (onFind != null) item(key = "find") {
        Row(Modifier.fillMaxWidth(), Arrangement.End) { TextButton(onFind) { Text(stringResource(R.string.find_models)) } }
    }
    itemsIndexed(shown, key = { _, model -> model.id }) { index, model -> item(model, index, shown.size) }
    if (models.isEmpty()) item(key = "no phone") { Hint(R.string.no_models_body) }
    else if (shown.isEmpty()) item(key = "none") { Hint(R.string.no_model_matches) }
}

@Composable
private fun SearchField(search: MutableState<String>) = OutlinedTextField(
    search.value, { search.value = it }, Modifier.fillMaxWidth().padding(bottom = 4.dp), placeholder = { Text(stringResource(R.string.search_models)) }, singleLine = true, shape = CircleShape,
    leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
    trailingIcon = if (search.value.isEmpty()) null else {
        { IconButton(onClick = { search.value = "" }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_search)) } }
    },
)

@Composable
private fun Hint(@StringRes text: Int) =
    Text(stringResource(text), Modifier.padding(horizontal = 8.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

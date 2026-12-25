package com.localmind.app.ui.models

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.localmind.app.R
import com.localmind.app.remote.Provider
import com.localmind.app.remote.RemoteModel
import com.localmind.app.remote.isRemote
import com.localmind.app.ui.components.LaneIcon
import com.localmind.app.ui.theme.laneColor
import com.localmind.data.model.InstalledModel
import java.net.URI

/** So many models on the phone can be seen without a search. */
private const val FEW = 8

/** The models of one service. [url] tells services apart, also two servers on the same computer. */
internal data class ModelGroup(val url: String, val label: String, val models: List<InstalledModel>)

/** In place of the address of a service. */
internal const val PHONE = "phone"

/** The phone, then the services in the order of [Provider], then the servers of the user. */
internal fun groupsOf(models: List<InstalledModel>, remotes: Map<Long, RemoteModel>): List<ModelGroup> {
    val (ofServices, onPhone) = models.partition { it.isRemote }
    return listOfNotNull(ModelGroup(PHONE, "", onPhone).takeIf { onPhone.isNotEmpty() }) + servicesOf(ofServices, remotes)
}

private fun servicesOf(models: List<InstalledModel>, remotes: Map<Long, RemoteModel>): List<ModelGroup> {
    val groups = models.groupBy { remotes[it.id]?.url.orEmpty() }
    val names = groups.mapValues { (_, models) -> remotes[models.first().id]?.service.orEmpty() }
    return groups.map { (url, models) ->
        val name = names.getValue(url)
        val shared = names.values.count { it == name } > 1
        ModelGroup(url, if (shared) runCatching { URI(url).authority }.getOrNull() ?: url else name, models)
    }.sortedWith(compareBy({ group -> Provider.entries.indexOfFirst { it.url == group.url }.let { if (it < 0) Int.MAX_VALUE else it } }, { it.label }))
}

/** What fits both the search, by the names of model and service, and the chosen service. An empty [url] stands for all. */
internal fun List<ModelGroup>.matching(search: String, url: String, remotes: Map<Long, RemoteModel>): List<ModelGroup> {
    val words = search.lowercase().split(' ').filter { it.isNotEmpty() }
    return filter { url.isEmpty() || it.url == url }.mapNotNull { group ->
        val service = "${group.label} ${Provider.entries.find { it.url == group.url }?.words.orEmpty()}"
        val models = group.models.filter { model ->
            val about = "$service ${model.name} ${remotes[model.id]?.model.orEmpty()}".lowercase()
            words.all { it in about }
        }
        if (models.isEmpty()) null else group.copy(models = models)
    }
}

internal fun isSearchable(models: List<InstalledModel>) = models.size > FEW || models.any { it.isRemote }

internal class ModelFilter(val search: MutableState<String>, val url: MutableState<String>)

@Composable
internal fun rememberModelFilter() = ModelFilter(rememberSaveable { mutableStateOf("") }, rememberSaveable { mutableStateOf("") })

/**
 * All models with their search: first those on the phone, then those of services below the names of these. [onFind] looks for
 * models to download, and [onAdd] connects a service, or an unknown one for an empty address.
 */
internal fun LazyListScope.modelList(
    models: List<InstalledModel>, remotes: Map<Long, RemoteModel>, localOnly: Boolean, filter: ModelFilter, onFind: (() -> Unit)?, onAdd: (String) -> Unit,
    item: @Composable (InstalledModel, index: Int, count: Int) -> Unit,
) {
    val searchable = isSearchable(models)
    val search = if (searchable) filter.search.value else ""
    if (searchable) item(key = "search") { SearchField(filter.search) }
    val groups = groupsOf(models, remotes)
    val url = filter.url.value.takeIf { chosen -> groups.any { it.url == chosen } }.orEmpty() // its last model may be gone
    if (groups.size > 1) item(key = "services") { ServiceChips(groups, url) { filter.url.value = it } }
    val shown = groups.matching(search, url, remotes)
    val everything = search.isBlank() && url.isEmpty()

    val phone = shown.find { it.url == PHONE }?.models.orEmpty()
    if (everything || phone.isNotEmpty()) item(key = "phone") { LaneHeading(online = false, stringResource(R.string.find_models), onFind) }
    itemsIndexed(phone, key = { _, model -> model.id }) { index, model -> item(model, index, phone.size) }
    if (everything && phone.isEmpty()) item(key = "no phone") { Hint(R.string.no_models_body) }

    val services = shown.filter { it.url != PHONE }
    if (!localOnly && (everything || services.isNotEmpty())) item(key = "online") { LaneHeading(online = true, stringResource(R.string.connect)) { onAdd("") } }
    for (group in services) {
        item(key = "service ${group.url}") { ServiceHeading(group, onAdd) }
        itemsIndexed(group.models, key = { _, model -> model.id }) { index, model -> item(model, index, group.models.size) }
    }
    if (!localOnly && everything && services.isEmpty()) item(key = "no services") { Hint(R.string.no_services_body) }
    if (!everything && shown.isEmpty()) item(key = "none") { Hint(R.string.no_model_matches) }
}

/** "On this phone" or "Online", with what adds more of them. */
@Composable
private fun LaneHeading(online: Boolean, action: String, onAction: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 8.dp, top = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        LaneIcon(online, Modifier.size(20.dp).clearAndSetSemantics {})
        Text(
            stringResource(if (online) R.string.online else R.string.on_this_phone), Modifier.weight(1f).semantics { heading() },
            color = laneColor(online), style = MaterialTheme.typography.titleMedium,
        )
        if (onAction != null) TextButton(onAction) { Text(action) }
    }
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
private fun ServiceChips(groups: List<ModelGroup>, chosen: String, onChoose: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(chosen.isEmpty(), { onChoose("") }, { Text(stringResource(R.string.all_services)) })
        for (group in groups) {
            FilterChip(group.url == chosen && chosen.isNotEmpty(), { onChoose(if (group.url == chosen) "" else group.url) }, { Text(nameOf(group)) })
        }
    }
}

@Composable
private fun ServiceHeading(group: ModelGroup, onAdd: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            nameOf(group), Modifier.weight(1f).semantics { heading() }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleSmall,
        )
        if (group.url.isNotEmpty()) {
            val description = stringResource(R.string.add_models_of, group.label)
            TextButton(onClick = { onAdd(group.url) }, Modifier.semantics { contentDescription = description }) { Text(stringResource(R.string.add_models)) }
        }
    }
}

/** The description of a model can be damaged. */
@Composable
private fun nameOf(group: ModelGroup) = group.label.ifEmpty { stringResource(if (group.url == PHONE) R.string.on_this_phone else R.string.on_a_server) }

@Composable
private fun Hint(@StringRes text: Int) =
    Text(stringResource(text), Modifier.padding(horizontal = 8.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

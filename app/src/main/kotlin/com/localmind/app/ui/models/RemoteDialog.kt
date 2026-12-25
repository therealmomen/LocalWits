package com.localmind.app.ui.models

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.localmind.app.R
import com.localmind.app.remote.Provider
import com.localmind.app.remote.RemoteInfo
import com.localmind.app.remote.apiAddress
import com.localmind.app.ui.agents.SecretField
import com.localmind.app.ui.agents.addressOf
import com.localmind.app.ui.agents.isNearby
import com.localmind.app.ui.catalog.shortNumber
import com.localmind.app.ui.components.ErrorText
import kotlinx.coroutines.launch
import java.io.IOException

/** Adds models of a service or of another computer, at first the one at [startUrl]. */
@Composable
internal fun RemoteDialog(onDismiss: () -> Unit, viewModel: ModelsViewModel, startUrl: String? = null) {
    // Null is a server of the user.
    var provider by rememberSaveable { mutableStateOf(if (startUrl == null) Provider.OPENROUTER else Provider.entries.find { it.url == startUrl }) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf(startUrl?.takeIf { provider == null }.orEmpty()) }
    var key by remember { mutableStateOf("") } // not saveable, so that it is written nowhere
    var typed by rememberSaveable { mutableStateOf("") }
    var context by rememberSaveable { mutableStateOf("") }
    var sees by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<List<RemoteInfo>?>(null) }
    var chosen by remember { mutableStateOf(emptySet<RemoteInfo>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    val url = provider?.url ?: apiAddress(address)
    val hasKey = remember(url) { url != null && viewModel.hasRemoteKey(url) }

    fun reset() {
        found = null
        error = null
        chosen = emptySet()
    }

    fun ask() {
        reset()
        asking = true
        scope.launch {
            try {
                found = viewModel.remoteModels(checkNotNull(url), key.trim())
            } catch (e: IOException) {
                error = e.message
            }
            asking = false
        }
    }
    // Android 17 keeps apps away from the devices in the Wi-Fi until the user allows it.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ask() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_remote)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.add_remote_body))
                FilterChip(
                    selected = true, onClick = { choosing = true }, label = { Text(provider?.label ?: stringResource(R.string.own_server)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) }, trailingIcon = { Icon(painterResource(R.drawable.ic_expand_more), null) },
                )
                if (provider == null) {
                    OutlinedTextField(
                        address, { address = it }, label = { Text(stringResource(R.string.server_address)) }, placeholder = { Text("http://192.168.1.5:11434") },
                        supportingText = if (addressOf(address)?.scheme != "http") null else {
                            { Text(stringResource(R.string.server_unsafe)) }
                        },
                        isError = address.isNotBlank() && url == null, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                }
                SecretField(if (provider == null) R.string.server_key_optional else R.string.api_key, key) { key = it }
                if (hasKey && key.isEmpty()) Text(stringResource(R.string.key_is_stored), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= 37 && isNearby(addressOf(url.orEmpty())?.host.orEmpty())) permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) else ask()
                        },
                        enabled = url != null && !asking,
                    ) { Text(stringResource(R.string.remote_find)) }
                    provider?.let { TextButton(onClick = { links.openUri(it.keyPage) }) { Text(stringResource(R.string.get_key)) } }
                }
                if (asking) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { ErrorText(it) }
                found?.let { models ->
                    if (models.isEmpty()) Text(stringResource(R.string.remote_none)) else {
                        OutlinedTextField(search, { search = it }, label = { Text(stringResource(R.string.search_models)) }, singleLine = true)
                        val words = search.lowercase().split(' ').filter { it.isNotEmpty() }
                        val shown = models.filter { model -> words.all { it in model.id.lowercase() || it == "free" && model.free } }
                        LazyColumn(Modifier.heightIn(max = 280.dp)) {
                            items(shown) { model ->
                                ModelChoice(model, model in chosen) { on -> chosen = if (on) chosen + model else chosen - model }
                            }
                        }
                    }
                }
                OutlinedTextField(typed, { typed = it }, label = { Text(stringResource(R.string.remote_model)) }, singleLine = true)
                if (typed.isNotBlank()) {
                    OutlinedTextField(
                        context, { context = it.filter(Char::isDigit).take(7) }, label = { Text(stringResource(R.string.remote_context)) }, placeholder = { Text("32768") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.remote_sees), Modifier.weight(1f))
                        Switch(sees, { sees = it })
                    }
                }
            }
        },
        confirmButton = {
            val own = typed.trim().ifEmpty { null }?.let { RemoteInfo(it, context.toIntOrNull()?.coerceAtLeast(512), sees) }
            val all = chosen.toList() + listOfNotNull(own)
            TextButton(
                onClick = {
                    viewModel.addRemote(checkNotNull(url), all, key.trim())
                    onDismiss()
                },
                enabled = url != null && all.isNotEmpty(),
            ) { Text(if (all.size > 1) stringResource(R.string.add_count, all.size) else stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
    if (choosing) {
        ProviderDialog(provider, { viewModel.hasRemoteKey(it.url) }, onDismiss = { choosing = false }) {
            if (it != provider) {
                provider = it
                key = ""
                reset()
            }
            choosing = false
        }
    }
}

/** All services, with a search. A server of the user is always there to choose. */
@Composable
private fun ProviderDialog(current: Provider?, hasKey: (Provider) -> Boolean, onDismiss: () -> Unit, onChoose: (Provider?) -> Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    val shown = Provider.entries.filter { it.matches(search.trim()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.choose_service)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    search, { search = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.search_services)) }, singleLine = true,
                    leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
                )
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    item { ProviderRow(stringResource(R.string.own_server), stringResource(R.string.own_server_body), current == null) { onChoose(null) } }
                    items(shown) { service ->
                        ProviderRow(service.label, if (hasKey(service)) stringResource(R.string.key_stored_short) else null, service == current) { onChoose(service) }
                    }
                }
                if (shown.isEmpty()) Text(stringResource(R.string.service_not_listed), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ProviderRow(name: String, note: String?, chosen: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp)) {
        Text(name, style = MaterialTheme.typography.bodyLarge, color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        if (note != null) Text(note, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ModelChoice(model: RemoteInfo, chosen: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(chosen, onValueChange = onChange, role = Role.Checkbox)
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(chosen, onCheckedChange = null)
        Column {
            Text(model.id, style = MaterialTheme.typography.bodyMedium)
            val facts = listOfNotNull(
                if (model.free) stringResource(R.string.free) else null,
                model.contextSize?.let { stringResource(R.string.context_tokens, shortNumber(it.toLong())) },
                if (model.sees) stringResource(R.string.sees_images) else null,
                if (model.tools) null else stringResource(R.string.no_tools),
            )
            if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

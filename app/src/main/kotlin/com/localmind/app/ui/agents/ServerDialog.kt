package com.localmind.app.ui.agents

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.localmind.app.R
import com.localmind.data.agent.McpServer
import java.net.URI
import java.net.URISyntaxException

private class Preset(val name: String, val url: String, val keyPage: String)

private val presets = listOf(
    Preset("Tavily", "https://mcp.tavily.com/mcp/", "https://app.tavily.com/home"),
    Preset("You.com", "https://api.you.com/mcp", "https://you.com/platform"),
)

private const val BEARER = "Bearer "

/** Adds an MCP server, or changes [server]. */
@Composable
internal fun ServerDialog(server: McpServer?, headers: Map<String, String>, onDismiss: () -> Unit, onSave: (String, String, Map<String, String>) -> Unit) {
    var name by rememberSaveable { mutableStateOf(server?.name.orEmpty()) }
    var url by rememberSaveable { mutableStateOf(server?.url.orEmpty()) }
    // Keys are not saveable, so that they are written nowhere.
    var key by remember { mutableStateOf(headers["Authorization"].orEmpty().removePrefix(BEARER)) }
    var more by remember { mutableStateOf(headers.filterKeys { it != "Authorization" }.entries.joinToString("\n") { "${it.key}: ${it.value}" }) }
    var keyPage by rememberSaveable { mutableStateOf<String?>(null) }
    val links = LocalUriHandler.current
    val address = addressOf(url)
    val extra = more.lines().filter { it.isNotBlank() }
    val extraFine = extra.all { Regex("[A-Za-z0-9-]+\\s*:.+").matches(it.trim()) }
    val unsafe = address?.scheme == "http"

    val save = {
        val all = buildMap {
            if (key.isNotBlank()) put("Authorization", if (' ' in key.trim()) key.trim() else BEARER + key.trim())
            extra.forEach { put(it.substringBefore(':').trim(), it.substringAfter(':').trim()) }
        }
        onSave(name.trim().ifEmpty { address?.host.orEmpty() }, url.trim(), all)
        onDismiss()
    }
    // Android 17 keeps apps away from the devices in the Wi-Fi until the user allows it.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { save() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (server == null) R.string.add_server else R.string.edit_server)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (server == null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (preset in presets) {
                            SuggestionChip(
                                onClick = {
                                    name = preset.name
                                    url = preset.url
                                    keyPage = preset.keyPage
                                },
                                label = { Text(preset.name) },
                            )
                        }
                    }
                }
                keyPage?.let { TextButton(onClick = { links.openUri(it) }) { Text(stringResource(R.string.get_key)) } }
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.server_name)) }, singleLine = true)
                OutlinedTextField(
                    url, { url = it },
                    label = { Text(stringResource(R.string.server_address)) },
                    placeholder = { Text("https://example.com/mcp") },
                    isError = url.isNotBlank() && address == null,
                    supportingText = if (!unsafe) null else {
                        { Text(stringResource(R.string.server_unsafe), color = MaterialTheme.colorScheme.tertiary) }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                SecretField(R.string.server_key_optional, key) { key = it }
                OutlinedTextField(
                    more, { more = it },
                    label = { Text(stringResource(R.string.server_headers)) },
                    placeholder = { Text("X-Api-Key: …") },
                    isError = !extraFine,
                    maxLines = 4,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (Build.VERSION.SDK_INT >= 37 && address != null && isNearby(address.host)) {
                        permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                    } else {
                        save()
                    }
                },
                enabled = address != null && extraFine,
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun SecretField(@StringRes label: Int, value: String, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange,
    label = { Text(stringResource(label)) },
    singleLine = true,
    visualTransformation = PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
)

/** Null for anything but a complete http or https address. */
internal fun addressOf(text: String): URI? = try {
    URI(text.trim()).takeIf { it.scheme in setOf("http", "https") && !it.host.isNullOrEmpty() }
} catch (_: URISyntaxException) {
    null
}

/** Whether an address belongs to a device in the same network. */
internal fun isNearby(host: String): Boolean =
    host.endsWith(".local") || '.' !in host || Regex("""(10|192\.168|172\.(1[6-9]|2\d|3[01])|169\.254)\..*""").matches(host)

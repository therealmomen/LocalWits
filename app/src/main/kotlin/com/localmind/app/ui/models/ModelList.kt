package com.localmind.app.ui.models

import com.localmind.app.ui.catalog.shortNumber
import com.localmind.app.remote.isRemote
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.localmind.app.R
import com.localmind.app.remote.RemoteModel
import com.localmind.app.model.MemoryWarning
import com.localmind.app.model.RunnerState
import com.localmind.app.model.formatBytes
import com.localmind.app.ui.components.cardItemColors
import com.localmind.data.model.InstalledModel
import kotlinx.coroutines.launch
import java.util.Locale

/** One model of the list: a tap loads it, or unloads it when it is loaded. */
@Composable
internal fun ModelItem(
    model: InstalledModel,
    state: RunnerState,
    index: Int,
    count: Int,
    onLoad: () -> Unit,
    onUnload: () -> Unit,
    onSettings: () -> Unit,
    onDelete: (() -> Unit)?,
    /** It is the one that answers, once it is loaded. */
    chosen: Boolean = true,
    preparedBytes: Long = 0,
    remote: RemoteModel? = null,
) {
    val loading = state is RunnerState.Loading && state.model.id == model.id
    val ready = state is RunnerState.Ready && state.model.id == model.id
    val context = LocalContext.current
    SegmentedListItem(
        selected = ready && chosen,
        onClick = if (chosen && (loading || ready)) onUnload else onLoad,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = cardItemColors(),
        supportingContent = {
            Column {
                Text(
                    if (model.isRemote) remoteFacts(remote) else listOf(model.architecture, parameterCount(model.parameters), model.quantization, formatBytes(context, model.sizeBytes + model.projectorBytes))
                        .filter { it.isNotEmpty() }
                        .joinToString(" · "),
                )
                if (preparedBytes > 0) Text(stringResource(R.string.prepared_bytes, formatBytes(context, preparedBytes)))
                val senses = listOfNotNull(
                    stringResource(R.string.sees_images).takeIf { model.sees },
                    stringResource(R.string.hears_audio).takeIf { model.hears },
                )
                if (senses.isNotEmpty()) Text(senses.joinToString(" · "))
                when {
                    loading -> {
                        val bar = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                        // LiteRT-LM does not tell how far it is.
                        if (state.progress > 0) LinearProgressIndicator(progress = { state.progress }, modifier = bar) else LinearProgressIndicator(bar)
                        if (model.fileName.endsWith(".litertlm") && preparedBytes == 0L) Text(stringResource(R.string.first_load))
                    }
                    ready -> if (!model.isRemote) Text(stringResource(R.string.loaded_details, processorText(state.info.backend, state.info.threads), state.info.contextSize) +
                        if (state.info.gpuFailed) ". " + stringResource(R.string.gpu_failed) else "")
                    state is RunnerState.Failed && state.model.id == model.id ->
                        Text(state.message, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        trailingContent = {
            Row {
                if (loading || ready && !model.isRemote) {
                    TextButton(onClick = onUnload) { Text(stringResource(if (loading) R.string.cancel else R.string.unload)) }
                }
                IconButton(onClick = onSettings) {
                    Icon(painterResource(R.drawable.ic_tune), stringResource(R.string.model_settings))
                }
                if (onDelete != null) {
                    IconButton(onClick = onDelete) {
                        Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete_model))
                    }
                }
            }
        },
    ) { Text(model.name) }
}

/**
 * Loads models after asking what has to be asked: whether to go on when memory is short, and once whether the app may
 * show the notification that goes with a loaded model.
 */
@Composable
internal fun rememberModelLoader(viewModel: ModelsViewModel, onLoading: () -> Unit = {}): (InstalledModel) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var warning by remember { mutableStateOf<MemoryWarning?>(null) }
    // The model runs either way; without the permission there is only no notification.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onLoading() }

    fun load(model: InstalledModel) {
        viewModel.load(model)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            onLoading()
        }
    }

    warning?.let {
        MemoryWarningDialog(it, onDismiss = { warning = null }) {
            warning = null
            load(it.model)
        }
    }
    return { model ->
        scope.launch {
            val short = viewModel.memoryWarning(model)
            if (short != null) warning = short else load(model)
        }
    }
}

@Composable
internal fun MemoryWarningDialog(warning: MemoryWarning, onDismiss: () -> Unit, onLoad: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_memory), null) },
        title = { Text(stringResource(R.string.memory_warning)) },
        text = {
            Text(
                stringResource(
                    R.string.memory_warning_body, warning.model.name, formatBytes(context, warning.needed), formatBytes(context, warning.free),
                ),
            )
        },
        confirmButton = { TextButton(onClick = onLoad) { Text(stringResource(R.string.load_anyway)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** For example "GPU" or "CPU, 4 threads". */
@Composable
internal fun processorText(backend: String, threads: Int): String =
    if (threads > 0) stringResource(R.string.backend_value, backend, threads) else backend

/** The context and the price. The service stands above the model. */
@Composable
private fun remoteFacts(remote: RemoteModel?): String {
    if (remote == null) return stringResource(R.string.on_a_server)
    val (prompt, reply) = remote.promptPrice to remote.replyPrice
    return listOfNotNull(
        stringResource(R.string.context_tokens, shortNumber(remote.contextSize.toLong())),
        if (prompt == null || reply == null) null else if (prompt == 0.0 && reply == 0.0) stringResource(R.string.free) else stringResource(R.string.price_per_million, dollars(prompt * 1e6), dollars(reply * 1e6)),
    ).joinToString(" · ")
}

/** Small amounts keep the digits that matter. */
internal fun dollars(amount: Double): String =
    "$" + String.format(Locale.US, if (amount == 0.0 || amount >= 0.1) "%.2f" else if (amount >= 0.001) "%.4f" else "%.6f", amount)

private fun parameterCount(count: Long): String = when {
    count >= 1_000_000_000 -> String.format(Locale.getDefault(), "%.1fB", count / 1e9)
    count > 0 -> "${count / 1_000_000}M"
    else -> ""
}

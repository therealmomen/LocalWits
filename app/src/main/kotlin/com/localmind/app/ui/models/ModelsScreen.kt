package com.localmind.app.ui.models

import java.text.NumberFormat
import androidx.compose.ui.platform.LocalContext
import com.localmind.app.model.formatBytes
import com.localmind.app.model.PhoneAdvice
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.model.ImportState
import com.localmind.app.remote.isRemote
import com.localmind.app.ui.catalog.DownloadCard
import com.localmind.app.ui.components.LargeTitleScaffold
import com.localmind.app.ui.components.withoutBottom
import com.localmind.data.model.InstalledModel

/** In plain words, which model to take for what. */
@Composable
private fun PhoneAdviceText(advice: PhoneAdvice) {
    val context = LocalContext.current
    val lines = listOfNotNull(
        stringResource(R.string.advice_size, formatBytes(context, advice.largestFile)),
        advice.strong?.let { strong ->
            if (strong.id == advice.quick?.id) null else stringResource(R.string.advice_two, advice.quick?.name.orEmpty(), strong.name)
        },
        advice.strong?.let { stringResource(R.string.advice_context, it.name, NumberFormat.getIntegerInstance().format(advice.contextSize)) },
    )
    Text(lines.joinToString(" "), Modifier.padding(start = 8.dp, end = 8.dp, bottom = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun ModelsScreen(onSettings: (Long) -> Unit, onFind: () -> Unit, viewModel: ModelsViewModel = hiltViewModel()) {
    val localOnly by viewModel.localOnly.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val phoneState by viewModel.phoneState.collectAsStateWithLifecycle()
    val serviceState by viewModel.serviceState.collectAsStateWithLifecycle()
    val asksService by viewModel.asksService.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val wifiOnly by viewModel.wifiOnly.collectAsStateWithLifecycle()
    val prepared by viewModel.preparedBytes.collectAsStateWithLifecycle()
    val remotes by viewModel.remotes.collectAsStateWithLifecycle()
    var showsUsage by rememberSaveable { mutableStateOf(false) }
    val load = rememberModelLoader(viewModel)
    var deleting by remember { mutableStateOf<InstalledModel?>(null) }
    var addingRemote by rememberSaveable { mutableStateOf<String?>(null) } // the address to begin with, which may be empty
    val filter = rememberModelFilter()
    if (showsUsage) UsageSheet(onDismiss = { showsUsage = false })
    addingRemote?.let { RemoteDialog({ addingRemote = null }, viewModel, it.ifEmpty { null }) }
    // Android knows no file type for models, so the picker has to show everything.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.import(uri)
    }

    LargeTitleScaffold(
        title = stringResource(R.string.tab_models),
        actions = {
            IconButton(onClick = { showsUsage = true }) { Icon(painterResource(R.drawable.ic_bar_chart), stringResource(R.string.usage)) }
            IconButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = importState !is ImportState.Copying) {
                Icon(painterResource(R.drawable.ic_file_open), stringResource(R.string.import_model))
            }
        },
    ) { padding ->
        val bottom = padding.calculateBottomPadding()
        Column(Modifier.fillMaxSize().padding(padding.withoutBottom())) {
            (importState as? ImportState.Copying)?.let { ImportCard(it, viewModel::cancelImport) }
            for (download in downloads) {
                val id = download.download.id
                DownloadCard(
                    download, wifiOnly,
                    onPause = { viewModel.pauseDownload(id) },
                    onResume = { viewModel.resumeDownload(id) },
                    onCancel = { viewModel.cancelDownload(id) },
                )
            }
            val installed = models
            if (installed != null && remotes != null) LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottom + 24.dp),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                if (installed.any { !it.isRemote }) item { PhoneAdviceText(viewModel.adviceFor(installed)) }
                modelList(installed, remotes.orEmpty(), localOnly, filter, onFind, onAdd = { addingRemote = it }) { model, index, count ->
                    ModelItem(
                        model, if (model.isRemote) serviceState else phoneState, index, count, chosen = model.isRemote == asksService, preparedBytes = prepared[model.id] ?: 0, remote = remotes?.get(model.id),
                        onLoad = { load(model) },
                        onUnload = { viewModel.unload(model) },
                        onSettings = { onSettings(model.id) },
                        onDelete = { deleting = model },
                    )
                }
            }
        }
    }

    (importState as? ImportState.Failed)?.let {
        AlertDialog(
            onDismissRequest = viewModel::dismissImportError,
            icon = { Icon(painterResource(R.drawable.ic_error), null) },
            title = { Text(stringResource(R.string.import_failed_title)) },
            text = { Text(it.message) },
            confirmButton = { TextButton(onClick = viewModel::dismissImportError) { Text(stringResource(R.string.ok)) } },
        )
    }
    deleting?.let { model ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            icon = { Icon(painterResource(R.drawable.ic_delete), null) },
            title = { Text(stringResource(R.string.delete_model_question)) },
            text = { Text(stringResource(if (model.isRemote) R.string.delete_remote_body else R.string.delete_model_body, model.name)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(model)
                    deleting = null
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
internal fun ImportCard(state: ImportState.Copying, onCancel: () -> Unit) {
    Surface(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(Modifier.padding(start = 20.dp, top = 12.dp, bottom = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.importing, state.name), style = MaterialTheme.typography.labelLarge)
                val progress = state.progress
                if (progress == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
            }
            TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
        }
    }
}

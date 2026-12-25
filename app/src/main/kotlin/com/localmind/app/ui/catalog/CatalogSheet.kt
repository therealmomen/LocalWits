package com.localmind.app.ui.catalog

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.model.formatBytes
import com.localmind.app.ui.components.cardItemColors
import com.localmind.app.ui.settings.SwitchItem
import com.localmind.data.hub.HuggingFace
import com.localmind.data.model.Download

/** What is known about a model, and its files to choose from. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CatalogSheet(row: CatalogRow, viewModel: CatalogViewModel, onDismiss: () -> Unit) {
    val downloading by viewModel.downloading.collectAsStateWithLifecycle()
    val installed by viewModel.installed.collectAsStateWithLifecycle()
    val wifiOnly by viewModel.wifiOnly.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val model = row.model
    // Downloads work without the permission, only without the notification that shows how far they are.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    val loggedIn by viewModel.loggedIn.collectAsStateWithLifecycle()
    // Half precision is what the makers of vision parts recommend, and the phone gains nothing from the others.
    val projector = row.details.projectors.let { all -> all.find { "f16" in it.path.lowercase() && "bf16" !in it.path.lowercase() } ?: all.firstOrNull() }
    var withProjector by rememberSaveable { mutableStateOf(true) }

    LaunchedEffect(model) { viewModel.open(model) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(model.name, style = MaterialTheme.typography.headlineSmall)
                Text(
                    listOfNotNull(
                        model.author, model.licence, model.updated.take(10).ifEmpty { null },
                        pluralStringResource(R.plurals.likes, model.likes.toInt(), shortNumber(model.likes)),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val abilities = abilities(row)
                if (abilities.isNotEmpty()) Text(abilities.joinToString(" · "), color = MaterialTheme.colorScheme.primary)
                if (row.details.facts?.runsOnGpu == false) Text(stringResource(R.string.cpu_only), style = MaterialTheme.typography.bodyMedium)
                if (row.details.facts?.speculativeDecoding == true) Text(stringResource(R.string.speculative_decoding_note), style = MaterialTheme.typography.bodyMedium)
                if (model.uncensored) Text(stringResource(R.string.uncensored_note), style = MaterialTheme.typography.bodyMedium)
                if (model.needsLogin) Text(stringResource(if (loggedIn) R.string.terms_note else R.string.login_note), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { links.openUri("${HuggingFace.HOST}/${model.id}") }) {
                    Icon(painterResource(R.drawable.ic_open_in_new), null, Modifier.padding(end = 8.dp))
                    Text(stringResource(R.string.open_page))
                }
            }

            if (projector != null) {
                SwitchItem(
                    stringResource(R.string.with_projector), stringResource(R.string.with_projector_body, formatBytes(context, projector.sizeBytes)), 0, 1,
                    checked = withProjector, onChange = { withProjector = it },
                )
            }
            val files = row.details.files
            if (files.isNotEmpty()) TechnicalDetails(row, projector?.takeIf { withProjector }?.sizeBytes ?: 0, viewModel)
            files.forEachIndexed { index, file ->
                val source = Download.source(model.id, file.path)
                val progress = downloading[source]
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = ListItemDefaults.segmentedShapes(index, files.size).shape,
                    color = cardItemColors().containerColor,
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(file.path, style = MaterialTheme.typography.bodyLarge)
                        val fits = file.sizeBytes <= viewModel.largestFitting
                        Text(
                            "${formatBytes(context, file.sizeBytes)} · ${stringResource(if (fits) R.string.fits_memory else R.string.too_big)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (fits) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        )
                        when {
                            progress != null -> DownloadControls(
                                progress, wifiOnly,
                                onPause = { viewModel.pause(progress.download.id) },
                                onResume = { viewModel.resume(progress.download.id) },
                                onCancel = { viewModel.cancel(progress.download.id) },
                            )
                            source in installed -> Text(stringResource(R.string.on_this_phone), color = MaterialTheme.colorScheme.primary)
                            else -> Button(
                                onClick = {
                                    viewModel.download(model, file, projector.takeIf { withProjector })
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                },
                                enabled = !model.needsLogin || loggedIn,
                                modifier = Modifier.align(Alignment.End),
                            ) { Text(stringResource(R.string.download)) }
                        }
                    }
                }
            }
            if (files.isEmpty()) Text(stringResource(R.string.no_files), Modifier.padding(8.dp))
            Column(Modifier.padding(top = 12.dp)) {
                SwitchItem(R.string.wifi_only, R.string.wifi_only_body, 0, 1, checked = wifiOnly, onChange = viewModel::setWifiOnly)
            }
        }
    }
}

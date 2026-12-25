package com.localmind.app.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.remote.isRemote

/** Chooses the model for the chat. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSheet(onDismiss: () -> Unit, onManage: () -> Unit, onSettings: (Long) -> Unit, viewModel: ModelsViewModel = hiltViewModel()) {
    val models by viewModel.models.collectAsStateWithLifecycle()
    val phoneState by viewModel.phoneState.collectAsStateWithLifecycle()
    val serviceState by viewModel.serviceState.collectAsStateWithLifecycle()
    val asksService by viewModel.asksService.collectAsStateWithLifecycle()
    val localOnly by viewModel.localOnly.collectAsStateWithLifecycle()
    val remotes by viewModel.remotes.collectAsStateWithLifecycle()
    val load = rememberModelLoader(viewModel, onLoading = onDismiss)

    var adding by rememberSaveable { mutableStateOf<String?>(null) }
    val filter = rememberModelFilter()

    // With a search, the sheet keeps its height while there are fewer and fewer results, and stays above the keyboard.
    val searchable = isSearchable(models.orEmpty())
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(
            if (searchable) Modifier.fillMaxHeight().imePadding() else Modifier,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            item {
                Text(
                    stringResource(R.string.choose_model),
                    Modifier.padding(start = 8.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.headlineSmall,
                )
            }
            if (remotes != null) {
                modelList(models.orEmpty(), remotes.orEmpty(), localOnly, filter, onFind = null, onAdd = { adding = it }) { model, index, count ->
                    ModelItem(
                        model, if (model.isRemote) serviceState else phoneState, index, count, onLoad = { load(model) }, onUnload = { viewModel.unload(model) },
                        onSettings = { onSettings(model.id) }, onDelete = null, chosen = model.isRemote == asksService, remote = remotes?.get(model.id),
                    )
                }
            }
            item {
                Button(
                    onClick = onManage,
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                ) { Text(stringResource(R.string.manage_models)) }
            }
        }
    }
    adding?.let { RemoteDialog({ adding = null }, viewModel, it.ifEmpty { null }) }
}

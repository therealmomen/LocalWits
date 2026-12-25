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

/** Chooses the model for the chat. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSheet(onDismiss: () -> Unit, onManage: () -> Unit, onSettings: (Long) -> Unit, viewModel: ModelsViewModel = hiltViewModel()) {
    val models by viewModel.models.collectAsStateWithLifecycle()
    val phoneState by viewModel.phoneState.collectAsStateWithLifecycle()
    val load = rememberModelLoader(viewModel, onLoading = onDismiss)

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
            run {
                modelList(models.orEmpty(), filter, onFind = null) { model, index, count ->
                    ModelItem(
                        model, phoneState, index, count, onLoad = { load(model) }, onUnload = { viewModel.unload(model) },
                        onSettings = { onSettings(model.id) }, onDelete = null,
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
}

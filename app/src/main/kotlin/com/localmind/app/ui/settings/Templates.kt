package com.localmind.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.localmind.app.R
import com.localmind.app.ui.components.cardItemColors
import com.localmind.data.settings.PromptTemplate
import com.localmind.data.settings.SettingsRepository
import com.localmind.data.settings.ToolUse
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TemplatesViewModel @Inject constructor(private val settings: SettingsRepository) : ViewModel() {
    val templates: StateFlow<List<PromptTemplate>> =
        settings.templates.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** A template with the same name is replaced. */
    fun keep(template: PromptTemplate) = change { all -> all.filter { it.name != template.name } + template }

    fun delete(template: PromptTemplate) = change { it - template }

    private fun change(change: (List<PromptTemplate>) -> List<PromptTemplate>) {
        viewModelScope.launch { settings.setTemplates(change(settings.templates.first())) }
    }
}

private val builtIn = listOf(
    R.string.template_short to R.string.template_short_text,
    R.string.template_programmer to R.string.template_programmer_text,
    R.string.template_teacher to R.string.template_teacher_text,
    R.string.template_translator to R.string.template_translator_text,
    R.string.template_editor to R.string.template_editor_text,
    R.string.template_summary to R.string.template_summary_text,
    R.string.template_honest to R.string.template_honest_text,
)

/** Opens a library of system instructions. [current] is the text that can be added to it. A template may also say how to use tools. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TemplateButton(current: String, viewModel: TemplatesViewModel = hiltViewModel(), onPick: (String, ToolUse?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(stringResource(R.string.templates)) }
    if (!open) return
    val own by viewModel.templates.collectAsStateWithLifecycle()
    val pick = { text: String ->
        open = false
        onPick(text, null)
    }
    val toolText = stringResource(R.string.template_tools_text)
    ModalBottomSheet(onDismissRequest = { open = false }) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            Text(stringResource(R.string.templates), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.headlineSmall)
            if (own.isNotEmpty()) SectionTitle(R.string.own_templates)
            own.forEachIndexed { index, template ->
                TemplateItem(template.name, template.text, index, own.size, pick) { viewModel.delete(template) }
            }
            SectionTitle(R.string.built_in_templates)
            // This one also makes the model begin with a tool.
            TemplateItem(
                stringResource(R.string.template_tools), toolText, 0, builtIn.size + 1,
                onPick = {
                    open = false
                    onPick(it, ToolUse.FORCE)
                },
                onDelete = null,
            )
            builtIn.forEachIndexed { index, (name, text) ->
                TemplateItem(stringResource(name), stringResource(text), index + 1, builtIn.size + 1, pick, onDelete = null)
            }
            if (current.isNotBlank()) {
                SectionTitle(R.string.keep_as_template)
                var name by rememberSaveable { mutableStateOf("") }
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.template_name)) }, singleLine = true)
                Button(
                    onClick = {
                        viewModel.keep(PromptTemplate(name.trim(), current))
                        name = ""
                    },
                    enabled = name.isNotBlank(),
                ) { Text(stringResource(R.string.save)) }
            }
        }
    }
}

@Composable
private fun TemplateItem(name: String, text: String, index: Int, count: Int, onPick: (String) -> Unit, onDelete: (() -> Unit)?) {
    SegmentedListItem(
        onClick = { onPick(text) },
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = cardItemColors(),
        supportingContent = { Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        trailingContent = {
            if (onDelete != null) {
                IconButton(onClick = onDelete) { Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete_template)) }
            }
        },
    ) { Text(name) }
}

package com.localmind.app.ui.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.catalog.TechnicalFacts
import com.localmind.app.model.formatBytes
import com.localmind.app.model.loadConfig
import com.localmind.app.model.memoryNeeded
import com.localmind.app.ui.chat.CopyButton
import com.localmind.app.ui.components.cardItemColors
import com.localmind.data.hub.HubFile
import com.localmind.data.hub.HuggingFace
import com.localmind.data.hub.ModelFormat
import com.localmind.data.model.Download
import com.localmind.data.settings.ModelSettings
import java.io.IOException
import java.text.NumberFormat

/** Opens with a tap; only then the beginning of the file is read, some kilobytes. */
@Composable
internal fun TechnicalDetails(row: CatalogRow, projectorBytes: Long, viewModel: CatalogViewModel) {
    var open by rememberSaveable(row.model.id) { mutableStateOf(false) }
    Surface(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        shape = MaterialTheme.shapes.large, color = cardItemColors().containerColor,
    ) {
        Column {
            Surface(onClick = { open = !open }, color = cardItemColors().containerColor) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.technical_details), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.technical_details_body), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.rotate(if (open) 180f else 0f))
                }
            }
            if (open) Facts(row, projectorBytes, viewModel)
        }
    }
}

@Composable
private fun Facts(row: CatalogRow, projectorBytes: Long, viewModel: CatalogViewModel) {
    val context = LocalContext.current
    val installedModels by viewModel.installedModels.collectAsStateWithLifecycle()
    val common by viewModel.commonSettings.collectAsStateWithLifecycle()
    val benchmarks by viewModel.benchmarks.collectAsStateWithLifecycle()
    val model = row.model
    val files = row.details.files
    var path by rememberSaveable(model.id) { mutableStateOf<String?>(null) }
    val file = files.find { it.path == path } ?: files.find { Download.source(model.id, it.path) in installedModels } ?: files.first()
    val installed = installedModels[Download.source(model.id, file.path)]
    var facts by remember(model, file.path) { mutableStateOf<TechnicalFacts?>(null) }
    var state by remember(model, file.path) { mutableStateOf(Reading.RUNNING) }
    var template by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(model, file.path) {
        state = try {
            facts = viewModel.technicalFacts(model, file)
            if (facts == null) Reading.FAILED else Reading.DONE
        } catch (_: IOException) {
            Reading.FAILED
        }
    }

    Column(Modifier.padding(start = 16.dp, end = 4.dp, bottom = 12.dp)) {
        val notStated = stringResource(R.string.not_stated)
        val numbers = remember { NumberFormat.getIntegerInstance() }
        val contextLength = listOfNotNull(model.contextLength, facts?.contextLength, installed?.contextLength).firstOrNull { it > 0 } ?: 0

        Fact(R.string.architecture, model.architecture ?: facts?.architecture ?: model.family?.label ?: notStated)
        Fact(
            R.string.parameters,
            model.parameters?.let { count ->
                val short = shortNumber(count)
                if (!model.parametersFromPage) stringResource(R.string.parameters_from_name, short) else short
            } ?: notStated,
        )
        Fact(R.string.context_length, if (contextLength > 0) stringResource(R.string.context_tokens, numbers.format(contextLength)) else notStated)
        Fact(R.string.base_model, model.baseModels.joinToString("\n").ifEmpty { notStated })
        Fact(R.string.repo_id, model.id, copy = true)
        Fact(R.string.commit, model.sha, copy = true)

        if (files.size > 1) {
            ChoiceChip(files, file, { chosen: HubFile -> path = chosen.path }, selected = true) { it.path.substringAfterLast('/') }
        } else {
            Fact(R.string.chosen_file, file.path)
        }
        Fact(R.string.quantization, installed?.quantization?.ifEmpty { null } ?: file.quantization ?: notStated)

        val config = loadConfig(ModelSettings.fromJson(installed?.settings).over(common), null)
        val perToken = facts?.contextBytesPerToken ?: installed?.contextBytesPerToken ?: 0
        val needed = if (installed != null) memoryNeeded(installed.copy(contextBytesPerToken = perToken), config)
        else memoryNeeded(file.sizeBytes + projectorBytes, contextLength, perToken, config)
        Fact(
            R.string.memory_at,
            when {
                perToken > 0 -> stringResource(R.string.memory_at_value, formatBytes(context, needed), numbers.format(config.contextSize))
                model.format == ModelFormat.LITERT -> stringResource(R.string.memory_without_context, formatBytes(context, needed))
                else -> stringResource(R.string.memory_context_unknown, formatBytes(context, needed))
            },
        )
        installed?.let { benchmarks[it.id] }?.let { result ->
            Fact(
                R.string.your_speed,
                stringResource(R.string.your_speed_value, "%.1f".format(result.replySpeed), "%.0f".format(result.promptSpeed), result.backend),
            )
        }
        Fact(R.string.file_link, HuggingFace.fileUrl(model.id, model.sha, file.path), copy = true)
        file.sha256?.let { Fact(R.string.sha256, it, copy = true) }

        val text = model.chatTemplate ?: facts?.chatTemplate
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Fact(
                    R.string.chat_template,
                    when {
                        !text.isNullOrEmpty() -> formatBytes(context, text.length.toLong())
                        state == Reading.DONE -> stringResource(R.string.no_template)
                        else -> notStated
                    },
                )
            }
            if (!text.isNullOrEmpty()) TextButton(onClick = { template = true }) { Text(stringResource(R.string.view_template)) }
        }
        when (state) {
            Reading.RUNNING -> CircularProgressIndicator(Modifier.padding(8.dp))
            Reading.FAILED -> Text(stringResource(R.string.facts_unreadable), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            Reading.DONE -> Unit
        }
        if (template && !text.isNullOrEmpty()) TemplateDialog(text) { template = false }
    }
}

private enum class Reading { RUNNING, DONE, FAILED }

@Composable
private fun Fact(label: Int, value: String, copy: Boolean = false) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier
                .weight(1f)
                .padding(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium, fontFamily = if (copy) FontFamily.Monospace else null)
        }
        if (copy) CopyButton(value)
    }
}

@Composable
private fun TemplateDialog(text: String, onClose: () -> Unit) {
    val lines = remember(text) { text.lines() }
    AlertDialog(
        onDismissRequest = onClose,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.chat_template), Modifier.weight(1f))
                CopyButton(text)
            }
        },
        text = {
            SelectionContainer {
                LazyColumn(Modifier.heightIn(max = 480.dp)) {
                    items(lines) { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}

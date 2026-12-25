package com.localmind.app.ui.chat

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.localmind.app.R
import com.localmind.app.chat.AttachmentStore
import com.localmind.app.files.CreatedFiles
import com.localmind.app.files.FileType
import com.localmind.app.files.sheetsOf
import com.localmind.data.chat.Attachment
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

@HiltViewModel
class CreatedFileViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val files: CreatedFiles,
    private val attachments: AttachmentStore,
) : ViewModel() {
    val source = MutableStateFlow<String?>(null)
    val notice = MutableStateFlow<String?>(null)

    fun open(file: Attachment) {
        source.value = null
        notice.value = null
        viewModelScope.launch { source.value = attachments.textOf(file) }
    }

    fun change(file: Attachment, text: String) {
        viewModelScope.launch {
            attachments.changeText(file, text)
            source.value = text
        }
    }

    fun save(file: Attachment, to: Uri) = making {
        files.save(file, to)
        notice.value = context.getString(R.string.exported)
    }

    fun give(file: Attachment, share: Boolean, start: (Intent) -> Unit) = making {
        val uri = files.uriOf(file)
        val type = FileType.of(file.name)?.mime ?: "text/plain"
        val intent = if (share) Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri) else Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
        start(Intent.createChooser(intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), file.name))
    }

    private fun making(work: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                work()
            } catch (_: IOException) {
                notice.value = context.getString(R.string.export_failed)
            } catch (_: ActivityNotFoundException) {
                notice.value = context.getString(R.string.no_app_for_file)
            }
        }
    }
}

/** Below a reply: a file that the model has made. */
@Composable
internal fun CreatedFileCard(file: Attachment) {
    var open by rememberSaveable(file.file) { mutableStateOf(false) }
    Surface(onClick = { open = true }, Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_description), null)
            Column(Modifier.weight(1f)) {
                Text(file.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.created_file_body), style = MaterialTheme.typography.bodySmall)
            }
            Icon(painterResource(R.drawable.ic_chevron_right), null)
        }
    }
    if (open) CreatedFileSheet(file) { open = false }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun CreatedFileSheet(file: Attachment, viewModel: CreatedFileViewModel = hiltViewModel(key = file.file), onClose: () -> Unit) {
    val source by viewModel.source.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val type = FileType.of(file.name) ?: FileType.TEXT
    var editing by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf("") }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(type.mime)) { if (it != null) viewModel.save(file, it) }
    LaunchedEffect(file.file) { viewModel.open(file) }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp), Arrangement.spacedBy(12.dp)) {
            Text(file.name, style = MaterialTheme.typography.titleLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (editing) {
                    FilledTonalButton(onClick = {
                        viewModel.change(file, draft)
                        editing = false
                    }, enabled = draft.isNotBlank()) { Text(stringResource(R.string.save)) }
                    TextButton(onClick = { editing = false }) { Text(stringResource(R.string.cancel)) }
                } else {
                    FilledTonalButton(onClick = { viewModel.give(file, share = false, context::startActivity) }) { Text(stringResource(R.string.open_file)) }
                    FilledTonalButton(onClick = { viewModel.give(file, share = true, context::startActivity) }) { Text(stringResource(R.string.share)) }
                    FilledTonalButton(onClick = { saver.launch(file.name) }) { Text(stringResource(R.string.save_as)) }
                    TextButton(onClick = {
                        draft = source.orEmpty()
                        editing = true
                    }, enabled = source != null) { Text(stringResource(R.string.edit)) }
                }
            }
            notice?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                val text = source ?: return@Column
                if (editing) OutlinedTextField(draft, { draft = it }, Modifier.fillMaxWidth(), textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = if (type.isTable) FontFamily.Monospace else null))
                else when {
                    type.isTable -> MarkdownText(tablesOf(text))
                    type == FileType.TEXT || type == FileType.HTML -> SelectionContainer { Text(text) }
                    else -> MarkdownText(text)
                }
            }
        }
    }
}

private const val MOST_ROWS = 200

/** A spreadsheet as Markdown, for looking at it. */
private fun tablesOf(source: String): String = sheetsOf(source).joinToString("\n\n") { (name, rows) ->
    val columns = rows.maxOf { it.size }
    fun line(row: List<String>) = "| " + (0 until columns).joinToString(" | ") { row.getOrNull(it).orEmpty().replace("|", "\\|").ifEmpty { " " } } + " |"
    (if (name.isEmpty()) "" else "**$name**\n\n") + (listOf(line(rows.first()), "|" + " --- |".repeat(columns)) + rows.drop(1).take(MOST_ROWS).map(::line)).joinToString("\n") + if (rows.size > MOST_ROWS + 1) "\n\n…" else ""
}

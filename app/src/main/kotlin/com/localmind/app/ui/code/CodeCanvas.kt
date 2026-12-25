package com.localmind.app.ui.code

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.agent.ToolException
import com.localmind.app.code.DiffLine
import com.localmind.app.code.FileChange
import com.localmind.app.code.Highlight
import com.localmind.app.code.Project
import com.localmind.app.code.ProjectWebClient
import com.localmind.app.code.Token
import com.localmind.app.code.diff
import com.localmind.app.code.highlight
import com.localmind.app.ui.chat.CopyButton
import com.localmind.app.ui.components.ErrorText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class View(val label: Int) { CODE(R.string.canvas_code), CHANGES(R.string.canvas_changes), PREVIEW(R.string.canvas_preview) }

private class Shown(val text: String, val lines: List<AnnotatedString>)

/**
 * Shows the code of a project: the files, what the model has changed, and what pages look like. Comments on lines go to
 * the model with [onAsk]. [version] changes when the model has worked on the files.
 */
@Composable
internal fun CodeCanvas(project: Project, first: String?, version: Any, writing: Boolean, viewModel: ProjectViewModel, onAsk: (String) -> Unit, onDismiss: () -> Unit) {
    val files by viewModel.files.collectAsStateWithLifecycle()
    val changes by viewModel.changes.collectAsStateWithLifecycle()
    val problem by viewModel.error.collectAsStateWithLifecycle()
    var chosen by rememberSaveable { mutableStateOf(first) }
    var view by rememberSaveable { mutableStateOf(if (first == null) View.CHANGES else View.CODE) }
    var draft by rememberSaveable { mutableStateOf<String?>(null) }
    var leaving by remember { mutableStateOf(false) }
    var revision by remember { mutableStateOf(0) }
    LaunchedEffect(version, revision) { viewModel.refresh(project.id) }

    val changed = changes.orEmpty().map { it.path }
    val path = chosen ?: changed.firstOrNull() ?: files?.firstOrNull { it.path.endsWith(".html") }?.path ?: files?.firstOrNull()?.path
    val change = changes?.find { it.path == path }
    var shown by remember(path) { mutableStateOf<Shown?>(null) }
    var error by remember(path) { mutableStateOf<String?>(null) }
    val colors = tokenColors()
    LaunchedEffect(path, version, revision, files, colors) {
        if (path == null) return@LaunchedEffect
        try {
            val text = viewModel.read(project, path)
            if (text != shown?.text) shown = withContext(Dispatchers.Default) { Shown(text, coloured(text, path.substringAfterLast('.', ""), colors)) }
            error = null
        } catch (e: ToolException) {
            error = e.message
        }
    }
    val dirty = draft != null && draft != shown?.text

    FullScreen(
        project.name, onDismiss = { if (dirty) leaving = true else onDismiss() },
        actions = {
            val text = shown?.text
            if (view == View.CODE && text != null && path != null) {
                val edited = draft
                if (edited == null) {
                    CopyButton(text)
                    TextButton(onClick = { draft = text }, enabled = !writing) { Text(stringResource(R.string.canvas_edit)) }
                } else {
                    TextButton(onClick = { draft = null }) { Text(stringResource(R.string.cancel)) }
                    TextButton(onClick = {
                        viewModel.save(project, path, edited) { revision++ }
                        draft = null
                    }, enabled = dirty) { Text(stringResource(R.string.save)) }
                }
            }
        },
    ) {
        problem?.let { ErrorText(it, Modifier.padding(horizontal = 16.dp)) }
        if (path == null) {
            Text(stringResource(R.string.project_empty), Modifier.padding(16.dp))
            return@FullScreen
        }
        PathRow(project.files.root.path + "/" + path, Modifier.padding(start = 16.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            FileMenu(path, changed, files.orEmpty().map { it.path }, enabled = draft == null) {
                chosen = it
                if (view == View.PREVIEW && !ProjectWebClient.canRun(it)) view = View.CODE
            }
            for (choice in View.entries) {
                if (choice == View.PREVIEW && !ProjectWebClient.canRun(path)) continue
                FilterChip(view == choice, { view = choice }, { Text(stringResource(choice.label)) }, enabled = draft == null)
            }
        }
        HorizontalDivider(Modifier.padding(top = 4.dp))
        val edited = draft
        when {
            view == View.PREVIEW -> key(path, version, revision) { ProjectPage(project, ProjectWebClient.address(project, path), Modifier.fillMaxSize()) }
            view == View.CHANGES -> Changes(changes, change, writing, onRestore = { viewModel.restore(project, it) { revision++ } }, onAsk = { from, to, text -> onAsk(comment(path, from, to, shown?.text, text)) })
            edited != null -> BasicTextField(
                edited, { draft = it },
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(16.dp),
                textStyle = codeStyle().copy(color = MaterialTheme.colorScheme.onSurface), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            )
            error != null -> ErrorText(error.orEmpty(), Modifier.padding(16.dp))
            else -> shown?.let { file ->
                key(path) { Lines(file.lines.mapIndexed { i, line -> CodeLine(i + 1, line, "", Color.Transparent) }, writing) { from, to, text -> onAsk(comment(path, from, to, file.text, text)) } }
            }
        }
    }
    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text(stringResource(R.string.canvas_discard)) },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.canvas_discard_yes)) } },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** What the model gets to read when the user comments on lines. */
internal fun comment(path: String, from: Int, to: Int, text: String?, words: String): String {
    val place = if (from == to) "line $from" else "lines $from to $to"
    val lines = text?.lines().orEmpty().drop(from - 1).take(minOf(to - from + 1, 40))
    return "In `$path`, $place:\n```\n${lines.joinToString("\n")}\n```\n${words.trim()}"
}

/** The whole path of a file or folder, to copy it. */
@Composable
internal fun PathRow(path: String, modifier: Modifier = Modifier) = Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    // The end tells the most.
    Text(path, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.StartEllipsis)
    CopyButton(path)
}

@Composable
private fun FileMenu(path: String, changed: List<String>, all: List<String>, enabled: Boolean, onChoose: (String) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    AssistChip(
        onClick = { open = true }, enabled = enabled, label = { Text(path.substringAfterLast('/') + if (path in changed) " •" else "") },
        trailingIcon = { Icon(painterResource(R.drawable.ic_expand_more), stringResource(R.string.canvas_files)) },
    )
    DropdownMenu(open, { open = false }) {
        // A menu builds all of its rows, so a large project has to go through the list of the project.
        for (file in (changed + (all - changed.toSet())).take(200)) {
            DropdownMenuItem({ Text(file + if (file in changed) " •" else "", fontFamily = FontFamily.Monospace) }, onClick = {
                open = false
                onChoose(file)
            })
        }
    }
}

@Composable
private fun Changes(all: List<FileChange>?, change: FileChange?, writing: Boolean, onRestore: (FileChange) -> Unit, onAsk: (Int, Int, String) -> Unit) {
    if (all == null) return
    if (change == null) {
        Text(stringResource(if (all.isEmpty()) R.string.canvas_no_changes else R.string.canvas_file_unchanged), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    var lines by remember(change) { mutableStateOf<List<DiffLine>?>(null) }
    LaunchedEffect(change) { lines = withContext(Dispatchers.Default) { diff(change.before.orEmpty(), change.after.orEmpty()) } }
    val found = lines ?: return
    val colors = MaterialTheme.colorScheme
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        val count = "+${found.count { it.kind == DiffLine.Kind.ADDED }}  −${found.count { it.kind == DiffLine.Kind.REMOVED }}"
        val what = if (change.before == null) stringResource(R.string.canvas_new_file) else if (change.after == null) stringResource(R.string.canvas_deleted_file) else null
        Text(listOfNotNull(count, what).joinToString("  ·  "), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        TextButton(onClick = { onRestore(change) }, enabled = !writing) { Text(stringResource(R.string.canvas_restore)) }
    }
    Lines(
        found.map { line ->
            when (line.kind) {
                DiffLine.Kind.SAME -> CodeLine(line.new, AnnotatedString(line.text), " ", Color.Transparent)
                DiffLine.Kind.ADDED -> CodeLine(line.new, AnnotatedString(line.text), "+", ADDED)
                DiffLine.Kind.REMOVED -> CodeLine(null, AnnotatedString(line.text), "−", colors.error.copy(alpha = 0.18f))
                DiffLine.Kind.GAP -> CodeLine(null, AnnotatedString("⋯"), " ", colors.surfaceContainer)
            }
        },
        writing, onAsk,
    )
}

/** Green in the light and in the dark. */
private val ADDED = Color(0x3338A852)

private class CodeLine(val number: Int?, val text: AnnotatedString, val sign: String, val background: Color)

/** Lines with their numbers. One or more of them can be chosen for a comment. */
@Composable
private fun Lines(lines: List<CodeLine>, writing: Boolean, onAsk: (Int, Int, String) -> Unit) {
    var from by rememberSaveable { mutableStateOf<Int?>(null) }
    var to by rememberSaveable { mutableStateOf<Int?>(null) }
    val colors = MaterialTheme.colorScheme
    val style = codeStyle()
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            itemsIndexed(lines) { _, line ->
                val number = line.number
                val (start, end) = from to to
                val selected = number != null && start != null && end != null && number in start..end
                Row(
                    Modifier.fillMaxWidth().background(if (selected) colors.secondaryContainer else line.background).clickable(enabled = number != null) {
                        if (number == null) return@clickable
                        // The first tap chooses a line, the next one all up to there, and one inside gives up the choice.
                        if (start == null || end == null) {
                            from = number
                            to = number
                        } else if (number in start..end) {
                            from = null
                            to = null
                        } else {
                            from = minOf(start, number)
                            to = maxOf(end, number)
                        }
                    },
                ) {
                    Text(number?.toString().orEmpty(), Modifier.width(44.dp).padding(end = 6.dp), style = style, color = colors.outline, textAlign = TextAlign.End)
                    if (line.sign.isNotEmpty()) Text(line.sign, Modifier.width(14.dp), style = style)
                    // Long lines are broken, because scrolling sideways line by line is no fun on a phone.
                    Text(line.text, Modifier.weight(1f).padding(end = 8.dp), style = style)
                }
            }
        }
        val (start, end) = from to to
        if (start != null && end != null) {
            Surface(color = colors.surfaceContainerHigh) {
                var words by rememberSaveable { mutableStateOf("") }
                Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        words, { words = it }, Modifier.weight(1f), maxLines = 4,
                        label = { Text(if (start == end) stringResource(R.string.canvas_comment_line, start) else stringResource(R.string.canvas_comment_lines, start, end)) },
                    )
                    IconButton(onClick = { onAsk(start, end, words) }, enabled = words.isNotBlank() && !writing) {
                        Icon(painterResource(R.drawable.ic_arrow_upward), stringResource(R.string.canvas_send))
                    }
                }
            }
        }
    }
}

@Composable
private fun codeStyle(): TextStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)

@Composable
private fun tokenColors(): Map<Token, Color> {
    val colors = MaterialTheme.colorScheme
    return remember(colors) { mapOf(Token.COMMENT to colors.outline, Token.STRING to colors.tertiary, Token.NUMBER to colors.error, Token.KEYWORD to colors.primary, Token.TAG to colors.primary) }
}

private fun coloured(text: String, extension: String, colors: Map<Token, Color>): List<AnnotatedString> {
    val marks: List<Highlight> = if (text.length > MAX_COLOURED) emptyList() else highlight(text, extension)
    var next = 0
    var start = 0
    return text.split('\n').map { line ->
        val end = start + line.length
        val result = buildAnnotatedString {
            append(line.removeSuffix("\r"))
            var at = next
            while (at < marks.size && marks[at].start < end) {
                val mark = marks[at]
                val left = (mark.start - start).coerceAtLeast(0)
                val right = (mark.end - start).coerceAtMost(length)
                if (left < right) addStyle(SpanStyle(color = colors.getValue(mark.token)), left, right)
                // A long comment goes on in the next line.
                if (mark.end > end) break
                at++
            }
            next = at
        }
        start = end + 1
        result
    }
}

private const val MAX_COLOURED = 300_000

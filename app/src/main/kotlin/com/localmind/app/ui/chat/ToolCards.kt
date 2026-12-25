package com.localmind.app.ui.chat

import com.localmind.data.memory.asFact
import com.localmind.app.agent.REMEMBER
import androidx.compose.material3.TextButton
import androidx.compose.runtime.compositionLocalOf
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.localmind.app.R
import com.localmind.app.agent.Approval
import com.localmind.data.chat.AgentStep
import com.localmind.data.chat.ToolRecord
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What is remembered now, and how to take a fact back. */
class MemoryUndo(val remembered: Set<String>, val undo: (String) -> Unit)

val LocalMemoryUndo = compositionLocalOf<MemoryUndo?> { null }

/** Whoever sees that something was remembered can take it back right there. */
@Composable
private fun RememberedLine(call: ToolRecord) {
    val memory = LocalMemoryUndo.current ?: return
    if (call.name != REMEMBER || call.state != ToolRecord.State.DONE) return
    val fact = remember(call.arguments) { argument(call, "fact")?.let(::asFact) }?.takeIf { it in memory.remembered } ?: return
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(fact, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { memory.undo(fact) }) { Text(stringResource(R.string.undo)) }
    }
}

/** The rounds of a reply before its answer. [active] is set while the reply is being written, [asking] is the call that waits for the user. */
@Composable
internal fun Steps(steps: List<AgentStep>, active: Boolean, asking: String?, onDecide: (String, Approval) -> Unit) {
    for (step in steps) {
        if (step.thinking.isNotBlank()) Thinking(step.thinking, live = false)
        if (step.content.isNotBlank()) MarkdownText(step.content)
        for (call in step.calls) {
            ToolCard(call, active, asking == call.id) { onDecide(call.id, it) }
            // A page that was run several times shows what it is like now, so once is enough.
            call.page?.takeIf { page -> steps.last { step -> step.calls.any { it.page == page } }.calls.last { it.page == page } === call }?.let { SkillPage(it) }
        }
    }
}

@Composable
private fun ToolCard(call: ToolRecord, active: Boolean, asking: Boolean, onDecide: (Approval) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        shape = MaterialTheme.shapes.large,
        color = if (asking) colors.secondaryContainer else colors.surfaceContainer,
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    active && call.state == ToolRecord.State.RUNNING -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    call.state == ToolRecord.State.DONE -> Icon(painterResource(R.drawable.ic_check_circle), null, Modifier.size(20.dp), tint = colors.primary)
                    call.state == ToolRecord.State.FAILED -> Icon(painterResource(R.drawable.ic_error), null, Modifier.size(20.dp), tint = colors.error)
                    else -> Icon(painterResource(R.drawable.ic_smart_toy), null, Modifier.size(20.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(call.title, style = MaterialTheme.typography.labelLarge)
                    subjectOf(call)?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    Text(
                        stringResource(stateOf(call, active, asking), decimal(call.millis / 1000f)),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    )
                }
                Icon(
                    painterResource(R.drawable.ic_expand_more),
                    stringResource(if (expanded) R.string.collapse else R.string.expand),
                    Modifier.rotate(if (expanded) 180f else 0f),
                )
            }
            RememberedLine(call)
            // Whoever is asked has to see what for.
            AnimatedVisibility(expanded || asking) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val arguments = readable(call.arguments)
                    val change = remember(call.arguments) { changeOf(call) }
                    if (change != null) Change(change, if (asking) Int.MAX_VALUE else MAX_LINES) else if (arguments.isNotEmpty()) Detail(R.string.tool_input, arguments, if (asking) Int.MAX_VALUE else MAX_LINES)
                    if (call.result.isNotEmpty()) Row(verticalAlignment = Alignment.Bottom) {
                        Column(Modifier.weight(1f)) { Detail(R.string.tool_output, call.result, MAX_LINES) }
                        CopyButton(call.result)
                    }
                    if (asking) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onDecide(Approval.ALLOW) }) { Text(stringResource(R.string.allow_once)) }
                            FilledTonalButton(onClick = { onDecide(Approval.ALWAYS) }) { Text(stringResource(R.string.allow_always)) }
                            OutlinedButton(onClick = { onDecide(Approval.DENY) }) { Text(stringResource(R.string.deny)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Detail(@StringRes title: Int, text: String, maxLines: Int) {
    Text(stringResource(title), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    SelectionContainer {
        Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

private fun stateOf(call: ToolRecord, active: Boolean, asking: Boolean): Int = when (call.state) {
    ToolRecord.State.DONE -> R.string.tool_done
    ToolRecord.State.FAILED -> R.string.tool_failed
    ToolRecord.State.DENIED -> R.string.tool_denied
    ToolRecord.State.RUNNING -> if (active) R.string.tool_running else R.string.tool_unfinished
    ToolRecord.State.WAITING -> if (asking) R.string.tool_asking else if (active) R.string.tool_waiting else R.string.tool_unfinished
}

private fun argument(call: ToolRecord, name: String): String? = try {
    ((Json.parseToJsonElement(call.arguments) as? JsonObject)?.get(name) as? JsonPrimitive)?.content
} catch (_: SerializationException) {
    null
}

/** What a tool for code works on. */
private fun subjectOf(call: ToolRecord): String? = when (call.name) {
    "read_file", "edit_file", "write_file", "run_code" -> argument(call, "path")
    "search_files" -> argument(call, "pattern")
    "run_command" -> argument(call, "command")
    else -> null
}

/** The lines that go and those that come, or null when this is no change of a file. */
private fun changeOf(call: ToolRecord): List<Pair<Boolean, String>>? {
    val old = if (call.name == "edit_file") argument(call, "old_text") ?: return null else if (call.name == "write_file") "" else return null
    val new = argument(call, if (call.name == "edit_file") "new_text" else "content") ?: return null
    return lineChanges(old, new)
}

/** Leaves out the lines that are the same at the beginning and the end. False stands for lines that go. */
internal fun lineChanges(old: String, new: String): List<Pair<Boolean, String>> {
    val before = if (old.isEmpty()) emptyList() else old.lines()
    val after = if (new.isEmpty()) emptyList() else new.lines()
    val start = before.zip(after).takeWhile { (a, b) -> a == b }.size
    val end = before.drop(start).asReversed().zip(after.drop(start).asReversed()).takeWhile { (a, b) -> a == b }.size
    return before.subList(start, before.size - end).map { false to it } + after.subList(start, after.size - end).map { true to it }
}

@Composable
private fun Change(lines: List<Pair<Boolean, String>>, maxLines: Int) {
    val colors = MaterialTheme.colorScheme
    val text = buildAnnotatedString {
        for ((added, line) in lines.take(maxLines)) {
            withStyle(SpanStyle(color = if (added) colors.primary else colors.error)) { append((if (added) "+ " else "− ") + line + "\n") }
        }
        if (lines.size > maxLines) append("…")
    }
    SelectionContainer { Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
}

/** One line for each argument, or the text as the model wrote it. */
private fun readable(arguments: String): String = try {
    (Json.parseToJsonElement(arguments) as? JsonObject)?.entries
        ?.joinToString("\n") { (name, value) -> "$name: ${(value as? JsonPrimitive)?.content ?: value}" } ?: arguments
} catch (_: SerializationException) {
    arguments
}

private const val MAX_LINES = 40

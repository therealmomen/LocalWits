package com.localmind.app.ui.chat

import com.localmind.app.ui.components.ErrorText
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.localmind.app.R
import com.localmind.app.agent.Approval
import com.localmind.app.chat.Aside
import com.localmind.app.chat.SubAgent

/** What the user can do by writing "/" and a word. */
enum class Command(val word: String, @StringRes val description: Int, val takesText: Boolean = false) {
    BTW("btw", R.string.command_btw, takesText = true),
    RESEARCH("research", R.string.command_research, takesText = true),
    AGENTS("agents", R.string.command_agents, takesText = true),
    GOAL("goal", R.string.command_goal, takesText = true),
    FIND("find", R.string.command_find, takesText = true),
    ENGINE("engine", R.string.command_engine, takesText = true),
    CODE("code", R.string.command_code),
    PLAN("plan", R.string.command_plan, takesText = true),
    INIT("init", R.string.command_init),
    UNDO("undo", R.string.command_undo),
    REMEMBER("remember", R.string.command_remember, takesText = true),
    FIX("fix", R.string.command_fix),
    COMPACT("compact", R.string.command_compact),
    RETRY("retry", R.string.command_retry),
    NEW("new", R.string.command_new),
    PRIVATE("private", R.string.command_private),
    MODEL("model", R.string.command_model),
    SETTINGS("settings", R.string.command_settings),
    EXPORT("export", R.string.command_export),
    USAGE("usage", R.string.command_usage),
}

/** Something to choose after "/": a command, or a skill when [command] is null. */
data class Suggestion(val word: String, val description: String, val command: Command?) {
    val takesText get() = command?.takesText ?: true
}

/** What fits the word that is being written; empty when it is none. */
internal fun suggestionsFor(draft: String, all: List<Suggestion>): List<Suggestion> {
    if (!draft.startsWith("/") || draft.any { it.isWhitespace() }) return emptyList()
    val typed = draft.drop(1).lowercase()
    val (start, others) = all.filter { typed in it.word.lowercase() }.partition { it.word.startsWith(typed, ignoreCase = true) }
    return start + others
}

/** The command or skill of a message with what comes after it, or null for an ordinary message. */
internal fun commandIn(text: String, all: List<Suggestion>): Pair<Suggestion, String>? {
    if (!text.startsWith("/")) return null
    val word = text.drop(1).takeWhile { !it.isWhitespace() }
    val found = all.find { it.word.equals(word, ignoreCase = true) } ?: return null
    return found to text.drop(1 + word.length).trim()
}

@Composable
internal fun CommandList(suggestions: List<Suggestion>, onChoose: (Suggestion) -> Unit) {
    if (suggestions.isEmpty()) return
    Surface(
        Modifier.widthIn(max = ContentWidth).fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        LazyColumn(Modifier.heightIn(max = 260.dp)) {
            items(suggestions, key = { it.word }) { suggestion ->
                Row(
                    Modifier.fillMaxWidth().clickable { onChoose(suggestion) }.padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("/${suggestion.word}", color = MaterialTheme.colorScheme.primary, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        suggestion.description, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** The answer to a side question, which does not become part of the chat. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AsideSheet(aside: Aside, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(if (aside.compacting) R.string.compacting else R.string.aside_title), style = MaterialTheme.typography.titleLarge)
            if (!aside.compacting) Text(aside.question, style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(if (aside.compacting) R.string.compacting_body else R.string.aside_body),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (aside.text.isNotBlank()) MarkdownText(aside.text)
            aside.error?.let { ErrorText(it) }
            if (!aside.done) {
                CircularProgressIndicator()
                if (aside.waiting) Text(stringResource(R.string.aside_waiting), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** What each sub-agent does at the moment. */
@Composable
internal fun SubAgents(agents: List<SubAgent>, asking: String?, onDecide: (String, Approval) -> Unit) {
    agents.forEachIndexed { index, agent ->
        Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val state = when (agent.state) {
                    SubAgent.State.WAITING -> R.string.agent_waiting
                    SubAgent.State.WORKING -> R.string.agent_working
                    SubAgent.State.DONE -> R.string.agent_done
                    SubAgent.State.FAILED -> R.string.agent_failed
                }
                Text(stringResource(R.string.agent_number, index + 1, stringResource(state)), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(agent.task, maxLines = 3, overflow = TextOverflow.Ellipsis)
                val working = agent.state == SubAgent.State.WORKING
                if (working) Steps(agent.steps, active = true, asking = asking, onDecide = onDecide)
                if (agent.text.isNotBlank()) {
                    Text(agent.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 6, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

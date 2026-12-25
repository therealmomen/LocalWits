package com.localmind.app.ui.agents

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import com.localmind.data.memory.Fact
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.goal.ActiveGoal
import com.localmind.app.goal.withoutMarks
import com.localmind.app.ui.chat.MarkdownText
import com.localmind.app.ui.chat.Steps
import com.localmind.app.ui.components.cardItemColors
import com.localmind.app.ui.settings.SectionTitle
import com.localmind.app.ui.settings.SwitchItem
import com.localmind.data.agent.AgentSettings
import com.localmind.data.agent.Goal
import com.localmind.data.agent.GoalState
import com.localmind.data.agent.GoalStep

private val repeatChoices = listOf(null to R.string.repeat_once, 60L to R.string.repeat_hourly, 1_440L to R.string.repeat_daily, 10_080L to R.string.repeat_weekly)

/** What the model works on by itself. */
@Composable
internal fun GoalsSection(viewModel: AgentsViewModel) {
    val goals by viewModel.goals.collectAsStateWithLifecycle()
    val active by viewModel.activeGoal.collectAsStateWithLifecycle()
    var adding by rememberSaveable { mutableStateOf(false) }
    var openGoal by rememberSaveable { mutableStateOf<Long?>(null) }

    SectionTitle(R.string.goals)
    SegmentedListItem(
        onClick = { adding = true },
        shapes = ListItemDefaults.segmentedShapes(0, goals.size + 1),
        colors = cardItemColors(),
        leadingContent = { Icon(painterResource(R.drawable.ic_add), null) },
        supportingContent = { Text(stringResource(R.string.add_goal_body)) },
    ) { Text(stringResource(R.string.add_goal)) }
    goals.forEachIndexed { index, goal ->
        SegmentedListItem(
            onClick = { openGoal = goal.id },
            shapes = ListItemDefaults.segmentedShapes(index + 1, goals.size + 1),
            colors = cardItemColors(),
            leadingContent = { GoalIcon(goal) },
            supportingContent = {
                Column {
                    Text(stateText(goal), color = if (goal.state == GoalState.NEEDS_USER) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    goal.report?.let { Text(it.withoutMarks(), maxLines = 2, overflow = TextOverflow.Ellipsis) }
                }
            },
        ) { Text(goal.objective, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    }
    if (goals.any { it.state == GoalState.WAITING || it.state == GoalState.RUNNING }) BatteryHint()

    if (adding) NewGoalDialog({ adding = false }, viewModel::addGoal)
    goals.find { it.id == openGoal }?.let { goal -> GoalSheet(goal, active?.takeIf { it.id == goal.id }, viewModel) { openGoal = null } }
}

@Composable
private fun GoalIcon(goal: Goal) = when (goal.state) {
    GoalState.RUNNING -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
    GoalState.DONE -> Icon(painterResource(R.drawable.ic_check_circle), null, tint = MaterialTheme.colorScheme.primary)
    GoalState.NEEDS_USER, GoalState.FAILED -> Icon(painterResource(R.drawable.ic_error), null, tint = MaterialTheme.colorScheme.error)
    GoalState.PAUSED -> Icon(painterResource(R.drawable.ic_pause), null)
    GoalState.WAITING -> Icon(painterResource(R.drawable.ic_smart_toy), null)
}

@Composable
private fun stateText(goal: Goal): String = when (goal.state) {
    GoalState.WAITING -> if (goal.nextRunAt <= System.currentTimeMillis()) stringResource(R.string.goal_waiting) else {
        stringResource(R.string.goal_next, DateUtils.formatDateTime(LocalContext.current, goal.nextRunAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL))
    }
    GoalState.RUNNING -> {
        val step = goal.steps.indexOfFirst { it.state == GoalStep.State.PENDING }
        if (goal.steps.isEmpty()) stringResource(R.string.goal_planning) else if (step < 0) stringResource(R.string.goal_checking)
        else stringResource(R.string.goal_running, step + 1, goal.steps.size)
    }
    GoalState.NEEDS_USER -> stringResource(R.string.goal_needs_you)
    GoalState.PAUSED -> stringResource(R.string.goal_paused)
    GoalState.DONE -> stringResource(R.string.goal_done)
    GoalState.FAILED -> stringResource(R.string.goal_failed)
}

/** Without this exception, Android lets a goal begin in the background, but only for minutes at a time. */
@SuppressLint("BatteryLife") // the user has asked for work in the background
@Composable
private fun BatteryHint() {
    val context = LocalContext.current
    fun isLimited(context: Context) = !context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    var limited by remember { mutableStateOf(isLimited(context)) }
    LifecycleResumeEffect(Unit) {
        limited = isLimited(context)
        onPauseOrDispose { }
    }
    if (!limited) return
    Row(Modifier.padding(start = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.goal_battery), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = {
            try {
                context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri()))
            } catch (_: ActivityNotFoundException) {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
            }
        }) { Text(stringResource(R.string.goal_battery_allow)) }
    }
}

@Composable
private fun NewGoalDialog(onDismiss: () -> Unit, onAdd: (String, Long?) -> Unit) {
    var objective by rememberSaveable { mutableStateOf("") }
    var repeat by rememberSaveable { mutableStateOf<Long?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_goal)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    objective, { objective = it }, Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.goal_hint)) }, minLines = 3, maxLines = 6,
                )
                Text(stringResource(R.string.goal_repeat), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((minutes, label) in repeatChoices) FilterChip(repeat == minutes, { repeat = minutes }, { Text(stringResource(label)) })
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onAdd(objective, repeat)
                    onDismiss()
                },
                enabled = objective.isNotBlank(),
            ) { Text(stringResource(R.string.goal_start)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GoalSheet(goal: Goal, active: ActiveGoal?, viewModel: AgentsViewModel, onDismiss: () -> Unit) {
    val approval by viewModel.approval.collectAsStateWithLifecycle()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(goal.objective, style = MaterialTheme.typography.titleLarge)
            Text(stateText(goal), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)

            if (goal.state == GoalState.NEEDS_USER) {
                var answer by rememberSaveable(goal.question) { mutableStateOf("") }
                Text(goal.question.orEmpty())
                OutlinedTextField(answer, { answer = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.goal_answer)) }, maxLines = 5)
                Button(onClick = { if (answer.isBlank()) viewModel.runGoal(goal) else viewModel.answerGoal(goal, answer) }) { Text(stringResource(R.string.goal_answer_send)) }
            }
            goal.report?.let {
                Text(stringResource(if (goal.state == GoalState.DONE || goal.state == GoalState.FAILED) R.string.goal_report else R.string.goal_last_report), style = MaterialTheme.typography.titleSmall)
                MarkdownText(it)
            }
            if (goal.steps.isNotEmpty()) Text(stringResource(R.string.goal_plan), style = MaterialTheme.typography.titleSmall)
            val current = goal.steps.indexOfFirst { it.state == GoalStep.State.PENDING }
            goal.steps.forEachIndexed { index, step ->
                StepLine(step, index + 1)
                if (index == current && active != null) {
                    Steps(active.steps, active = true, asking = approval?.call?.id, onDecide = viewModel::decide)
                    if (active.text.isNotBlank()) Text(active.text, style = MaterialTheme.typography.bodySmall, maxLines = 6, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                when (goal.state) {
                    GoalState.RUNNING, GoalState.WAITING -> TextButton(onClick = { viewModel.pauseGoal(goal) }) { Text(stringResource(R.string.goal_pause)) }
                    GoalState.PAUSED -> Button(onClick = { viewModel.runGoal(goal) }) { Text(stringResource(R.string.goal_resume)) }
                    GoalState.DONE, GoalState.FAILED -> Button(onClick = { viewModel.runGoal(goal) }) { Text(stringResource(R.string.goal_again)) }
                    GoalState.NEEDS_USER -> Unit
                }
                TextButton(onClick = {
                    viewModel.deleteGoal(goal)
                    onDismiss()
                }) { Text(stringResource(R.string.delete)) }
            }
        }
    }
}

@Composable
private fun StepLine(step: GoalStep, number: Int) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    when (step.state) {
        GoalStep.State.DONE -> Icon(painterResource(R.drawable.ic_check_circle), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        GoalStep.State.FAILED -> Icon(painterResource(R.drawable.ic_error), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
        GoalStep.State.PENDING -> Text("$number.", Modifier.size(20.dp))
    }
    Column(Modifier.weight(1f)) {
        Text(step.text)
        if (step.tools.isNotEmpty()) Text(step.tools.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        if (step.result.isNotEmpty()) {
            SelectionContainer {
                Text(step.result, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 8, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** What the model knows about the user. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MemorySection(agent: AgentSettings, viewModel: AgentsViewModel) {
    var open by rememberSaveable { mutableStateOf(false) }
    val facts by viewModel.facts.collectAsStateWithLifecycle()
    val count = if (agent.useMemory) 3 else 1
    SectionTitle(R.string.memory)
    SwitchItem(R.string.use_memory, R.string.use_memory_body, 0, count, agent.useMemory) { on -> viewModel.change { it.copy(useMemory = on) } }
    if (!agent.useMemory) return
    SwitchItem(R.string.ask_to_remember, R.string.ask_to_remember_body, 1, count, agent.askToRemember) { on -> viewModel.change { it.copy(askToRemember = on) } }
    SegmentedListItem(
        onClick = { open = true },
        shapes = ListItemDefaults.segmentedShapes(2, count),
        colors = cardItemColors(),
        supportingContent = { Text(pluralStringResource(R.plurals.memory_count, facts.size, facts.size)) },
    ) { Text(stringResource(R.string.memory_show)) }
    if (open) MemorySheet(facts, viewModel) { open = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MemorySheet(facts: List<Fact>, viewModel: AgentsViewModel, onClose: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf<Long?>(null) }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(stringResource(R.string.memory), style = MaterialTheme.typography.headlineSmall)
                // One field for both: what is typed filters the list, and the button adds it.
                OutlinedTextField(
                    text, { text = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), label = { Text(stringResource(R.string.memory_search_or_add)) }, maxLines = 3,
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                viewModel.remember(text)
                                text = ""
                            },
                            enabled = text.isNotBlank(),
                        ) { Icon(painterResource(R.drawable.ic_add), stringResource(R.string.add_memory)) }
                    },
                )
            }
            val wanted = text.trim().split(' ').filter { it.isNotEmpty() }
            items(facts.filter { fact -> wanted.all { fact.text.contains(it, ignoreCase = true) } }, key = { it.id }) { fact ->
                if (editing == fact.id) {
                    var new by rememberSaveable { mutableStateOf(fact.text) }
                    OutlinedTextField(
                        new, { new = it }, Modifier.fillMaxWidth(),
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    viewModel.editFact(fact, new)
                                    editing = null
                                },
                                enabled = new.isNotBlank(),
                            ) { Icon(painterResource(R.drawable.ic_check_circle), stringResource(R.string.save)) }
                        },
                    )
                } else Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable(onClickLabel = stringResource(R.string.edit)) { editing = fact.id }.padding(vertical = 8.dp)) {
                        Text(fact.text)
                        fact.earlier.firstOrNull()?.let { Text(stringResource(R.string.memory_before, it), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                    }
                    IconButton(onClick = { viewModel.deleteFact(fact) }) { Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete)) }
                }
            }
        }
    }
}

/** Documents that every chat and goal can search. */
@Composable
internal fun LibrarySection(viewModel: AgentsViewModel) {
    val files by viewModel.files.collectAsStateWithLifecycle()
    val reading by viewModel.reading.collectAsStateWithLifecycle()
    val error by viewModel.libraryError.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) viewModel.addFiles(it) }
    SectionTitle(R.string.library)
    SegmentedListItem(
        onClick = { picker.launch(arrayOf("*/*")) },
        shapes = ListItemDefaults.segmentedShapes(0, files.size + 1),
        colors = cardItemColors(),
        leadingContent = { if (reading > 0) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) else Icon(painterResource(R.drawable.ic_add), null) },
        supportingContent = { Text(error ?: stringResource(R.string.library_body), color = if (error == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error) },
    ) { Text(stringResource(R.string.library_add)) }
    files.forEachIndexed { index, file ->
        SegmentedListItem(
            onClick = {},
            shapes = ListItemDefaults.segmentedShapes(index + 1, files.size + 1),
            colors = cardItemColors(),
            leadingContent = { Icon(painterResource(R.drawable.ic_description), null) },
            supportingContent = { Text(((file.length + 1_799) / 1_800).let { pluralStringResource(R.plurals.library_pages, it, it) }) },
            trailingContent = { IconButton(onClick = { viewModel.deleteFile(file) }) { Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete)) } },
        ) { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

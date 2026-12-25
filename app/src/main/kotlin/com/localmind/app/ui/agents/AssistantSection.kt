package com.localmind.app.ui.agents

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon as SystemIcon
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.localmind.app.R
import com.localmind.app.agent.Personal
import com.localmind.app.assist.AssistActivity
import com.localmind.app.assist.Reminders
import com.localmind.app.ui.components.cardItemColors
import com.localmind.app.ui.settings.SectionTitle
import com.localmind.app.ui.settings.SwitchItem
import com.localmind.data.agent.AgentSettings
import com.localmind.data.agent.Reminder
import com.localmind.data.agent.Routine
import com.localmind.data.settings.AppOptions
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class AssistantViewModel @Inject constructor(private val settings: SettingsRepository, private val reminders: Reminders) : ViewModel() {
    val options: StateFlow<AppOptions?> = settings.options.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val waiting: StateFlow<List<Reminder>> = reminders.all.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun isExact() = reminders.isExact()

    fun readScreen(on: Boolean) {
        viewModelScope.launch { settings.changeOptions { it.copy(readScreen = on) } }
    }

    fun change(change: (AgentSettings) -> AgentSettings) {
        viewModelScope.launch { settings.changeAgent(change) }
    }

    /** The user may have allowed exact times just now. */
    fun refresh() {
        viewModelScope.launch { reminders.scheduleAll() }
    }

    fun cancel(reminder: Reminder) {
        viewModelScope.launch { reminders.delete(reminder.id) }
    }
}

/** What makes the app an assistant of the phone: its place in Android, what it may use, and routines. */
@Composable
internal fun AssistantSection(agent: AgentSettings, viewModel: AssistantViewModel = hiltViewModel()) {
    val options = viewModel.options.collectAsStateWithLifecycle().value ?: return
    val waiting by viewModel.waiting.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var look by remember { mutableIntStateOf(0) } // changes when the user may have changed something in Android
    LifecycleResumeEffect(Unit) {
        look++
        viewModel.refresh()
        onPauseOrDispose { }
    }
    val isAssistant = remember(look) { context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT) }
    val exact = remember(look) { viewModel.isExact() }
    var asked by rememberSaveable { mutableStateOf<Personal?>(null) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val area = asked
        asked = null
        look++
        if (area?.isAllowed(context) == true) viewModel.change { it.copy(personal = it.personal + area.name) }
    }

    SectionTitle(R.string.assistant)
    SegmentedListItem(
        onClick = { open(context, Settings.ACTION_VOICE_INPUT_SETTINGS) }, shapes = ListItemDefaults.segmentedShapes(0, 2), colors = cardItemColors(),
        supportingContent = { Text(stringResource(if (isAssistant) R.string.assistant_is else R.string.assistant_body)) },
        trailingContent = { Icon(painterResource(if (isAssistant) R.drawable.ic_check_circle else R.drawable.ic_open_in_new), null) },
    ) { Text(stringResource(R.string.assistant_default)) }
    SwitchItem(R.string.read_screen, R.string.read_screen_body, 1, 2, options.readScreen, viewModel::readScreen)

    SectionTitle(R.string.personal)
    val rows = Personal.entries.size + (if (exact) 0 else 1) + waiting.size
    var row = 0
    for (area in Personal.entries) {
        val allowed = remember(look, area) { area.isAllowed(context) }
        SwitchItem(area.title, area.body, row++, rows, area.name in agent.personal && allowed) { on ->
            when {
                !on -> viewModel.change { it.copy(personal = it.personal - area.name) }
                allowed -> viewModel.change { it.copy(personal = it.personal + area.name) }
                else -> {
                    asked = area
                    permissions.launch(area.permissions.toTypedArray())
                }
            }
        }
        if (area != Personal.REMINDERS) continue
        if (!exact) SegmentedListItem(
            onClick = { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) open(context, Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null)) },
            shapes = ListItemDefaults.segmentedShapes(row++, rows), colors = cardItemColors(), supportingContent = { Text(stringResource(R.string.exact_reminders_body)) },
            trailingContent = { Icon(painterResource(R.drawable.ic_open_in_new), null) },
        ) { Text(stringResource(R.string.exact_reminders)) }
        for (reminder in waiting) SegmentedListItem(
            onClick = {}, shapes = ListItemDefaults.segmentedShapes(row++, rows), colors = cardItemColors(),
            supportingContent = { Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(reminder.at))) },
            trailingContent = { IconButton(onClick = { viewModel.cancel(reminder) }) { Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete)) } },
        ) { Text(reminder.text) }
    }

    Routines(agent.routines, viewModel)
}

@Composable
private fun Routines(routines: List<Routine>, viewModel: AssistantViewModel) {
    val context = LocalContext.current
    var editing by rememberSaveable { mutableStateOf<String?>(null) } // an id, or "" for a new one
    SectionTitle(R.string.routines)
    routines.forEachIndexed { index, routine ->
        SegmentedListItem(
            onClick = { editing = routine.id }, shapes = ListItemDefaults.segmentedShapes(index, routines.size + 1), colors = cardItemColors(),
            supportingContent = { Text(routine.task, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            trailingContent = {
                Row {
                    IconButton(onClick = { context.startActivity(AssistActivity.intent(context, AssistActivity.RUN, routine.id)) }) { Icon(painterResource(R.drawable.ic_play_arrow), stringResource(R.string.routine_run)) }
                    IconButton(onClick = { pin(context, routine) }) { Icon(painterResource(R.drawable.ic_push_pin), stringResource(R.string.routine_pin)) }
                }
            },
        ) { Text(routine.name) }
    }
    SegmentedListItem(
        onClick = { editing = "" }, shapes = ListItemDefaults.segmentedShapes(routines.size, routines.size + 1), colors = cardItemColors(),
        leadingContent = { Icon(painterResource(R.drawable.ic_add), null) }, supportingContent = { Text(stringResource(R.string.routines_body)) },
    ) { Text(stringResource(R.string.routine_add)) }

    editing?.let { id ->
        val known = routines.find { it.id == id }
        var name by rememberSaveable(id) { mutableStateOf(known?.name.orEmpty()) }
        var task by rememberSaveable(id) { mutableStateOf(known?.task.orEmpty()) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(stringResource(R.string.routine)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.routine_name)) }, singleLine = true)
                    OutlinedTextField(task, { task = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.routine_task)) }, minLines = 3, maxLines = 8)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val new = Routine(known?.id ?: UUID.randomUUID().toString(), name.trim(), task.trim())
                        viewModel.change { all -> all.copy(routines = if (known == null) all.routines + new else all.routines.map { if (it.id == new.id) new else it }) }
                        editing = null
                    },
                    enabled = name.isNotBlank() && task.isNotBlank(),
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                val gone = stringResource(R.string.routine_gone)
                if (known != null) TextButton(onClick = {
                    viewModel.change { all -> all.copy(routines = all.routines.filter { it.id != known.id }) }
                    context.getSystemService(ShortcutManager::class.java).disableShortcuts(listOf(known.id), gone)
                    editing = null
                }) { Text(stringResource(R.string.delete)) }
                TextButton(onClick = { editing = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/** Asks the home screen for an icon that starts the routine. */
private fun pin(context: Context, routine: Routine) {
    val manager = context.getSystemService(ShortcutManager::class.java)
    if (!manager.isRequestPinShortcutSupported) return
    val shortcut = ShortcutInfo.Builder(context, routine.id).setShortLabel(routine.name).setIcon(SystemIcon.createWithResource(context, R.drawable.ic_shortcut_chat))
        .setIntent(AssistActivity.intent(context, AssistActivity.RUN, routine.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).build()
    manager.enableShortcuts(listOf(routine.id))
    manager.requestPinShortcut(shortcut, null)
}

private fun open(context: Context, action: String, data: Uri? = null) {
    try {
        context.startActivity(Intent(action, data))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

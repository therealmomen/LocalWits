package com.localmind.app.ui.problems

import android.content.ClipData
import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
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
import com.localmind.app.agent.TROUBLESHOOT
import com.localmind.app.agent.TROUBLESHOOT_CHANGE
import com.localmind.app.problems.Diagnostics
import com.localmind.app.problems.Problem
import com.localmind.app.problems.Problems
import com.localmind.app.ui.chat.CopyButton
import com.localmind.app.ui.components.ChoiceCard
import com.localmind.app.ui.settings.SectionTitle
import com.localmind.data.agent.AgentSettings
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Whether models may do something to the app. */
internal enum class Permission(val label: Int) { NEVER(R.string.permission_never), ASK(R.string.permission_ask), ALWAYS(R.string.permission_always) }

internal fun AgentSettings.permissionFor(key: String) = when (key) {
    in disabledTools -> Permission.NEVER
    in alwaysAllowed -> Permission.ALWAYS
    else -> Permission.ASK
}

internal fun AgentSettings.with(key: String, permission: Permission) = copy(
    disabledTools = if (permission == Permission.NEVER) disabledTools + key else disabledTools - key,
    alwaysAllowed = if (permission == Permission.ALWAYS) alwaysAllowed + key else alwaysAllowed - key,
)

@HiltViewModel
class ProblemsViewModel @Inject constructor(private val diagnostics: Diagnostics, private val settings: SettingsRepository) : ViewModel() {
    val agent: StateFlow<AgentSettings> = settings.agent.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AgentSettings())

    suspend fun report() = diagnostics.report()

    internal fun permit(key: String, permission: Permission) {
        viewModelScope.launch { settings.changeAgent { it.with(key, permission) } }
    }
}

/** Everything that went wrong, to copy or share, and whether models may look at it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProblemsScreen(onBack: () -> Unit, viewModel: ProblemsViewModel = hiltViewModel()) {
    val problems by Problems.all.collectAsStateWithLifecycle()
    val agent by viewModel.agent.collectAsStateWithLifecycle()
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.problems)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back)) } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            Text(stringResource(R.string.problems_intro), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("LocalWits", viewModel.report()))) }
                }) { Text(stringResource(R.string.copy_report)) }
                FilledTonalButton(onClick = {
                    scope.launch {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, viewModel.report())
                        context.startActivity(Intent.createChooser(send, null))
                    }
                }) { Text(stringResource(R.string.share_report)) }
                if (problems.isNotEmpty()) OutlinedButton(onClick = Problems::clear) { Text(stringResource(R.string.clear_problems)) }
            }

            SectionTitle(R.string.self_repair)
            for ((index, item) in listOf(
                Triple(TROUBLESHOOT, R.string.self_repair_read, R.string.self_repair_read_body),
                Triple(TROUBLESHOOT_CHANGE, R.string.self_repair_change, R.string.self_repair_change_body),
            ).withIndex()) {
                val (key, title, body) = item
                ChoiceCard(
                    stringResource(title), stringResource(body), Permission.entries, agent.permissionFor(key),
                    onSelect = { viewModel.permit(key, it) }, label = { stringResource(it.label) }, index, 2,
                )
            }

            SectionTitle(R.string.errors)
            if (problems.isEmpty()) Text(stringResource(R.string.no_problems), Modifier.padding(16.dp))
            for (problem in problems) ProblemCard(problem)
        }
    }
}

/** An error in a few words; the rest opens with a tap. */
@Composable
private fun ProblemCard(problem: Problem) {
    var open by rememberSaveable(problem.time) { mutableStateOf(false) }
    Surface(onClick = { open = !open }, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp)) {
            Column(Modifier.weight(1f).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(problem.area + if (problem.times > 1) " ×${problem.times}" else "", style = MaterialTheme.typography.titleSmall)
                Text(DateUtils.getRelativeTimeSpanString(problem.time).toString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SelectionContainer {
                    Column {
                        Text(problem.message, style = MaterialTheme.typography.bodyMedium, maxLines = if (open) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
                        if (open && problem.details.isNotEmpty()) Text(problem.details, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
            }
            CopyButton(problem.asText())
        }
    }
}

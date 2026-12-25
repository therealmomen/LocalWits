package com.localmind.app.ui.lab

import com.localmind.app.model.Runners
import com.localmind.app.ui.components.ErrorText
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.localmind.app.R
import com.localmind.app.lab.BenchmarkPlan
import com.localmind.app.lab.BenchmarkRunner
import com.localmind.app.lab.BenchmarkState
import com.localmind.app.lab.Compare
import com.localmind.app.model.MemoryWarning
import com.localmind.app.model.ModelLibrary
import com.localmind.app.model.RunnerState
import com.localmind.app.model.formatBytes
import com.localmind.app.ui.chat.decimal
import com.localmind.app.ui.components.ChoiceCard
import com.localmind.app.ui.models.MemoryWarningDialog
import com.localmind.app.ui.models.processorText
import com.localmind.app.ui.settings.SectionTitle
import com.localmind.data.model.Benchmark
import com.localmind.data.model.BenchmarkDao
import com.localmind.data.model.InstalledModel
import com.localmind.data.settings.ModelSettings
import com.localmind.engine.EngineOption
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class BenchmarkViewModel @Inject constructor(
    private val benchmarks: BenchmarkRunner,
    private val runners: Runners,
    private val library: ModelLibrary,
    private val dao: BenchmarkDao,
) : ViewModel() {
    private val chosen = MutableStateFlow<Long?>(null)
    private val _plan = MutableStateFlow(BenchmarkPlan())
    private val _warning = MutableStateFlow<MemoryWarning?>(null)

    val plan: StateFlow<BenchmarkPlan> = _plan.asStateFlow()
    val warning: StateFlow<MemoryWarning?> = _warning.asStateFlow()
    val state: StateFlow<BenchmarkState> = benchmarks.state
    val models: StateFlow<List<InstalledModel>> = library.models.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val model: StateFlow<InstalledModel?> = combine(library.models, chosen, runners.currentModel) { models, chosen, current ->
        models.find { it.id == chosen } ?: current ?: models.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Results that were measured together stay together, the newest first. */
    val results: StateFlow<List<Benchmark>> = dao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun choose(model: InstalledModel) {
        chosen.value = model.id
        // The other engine has other things to compare.
        if (_plan.value.compare !in comparisons(model)) _plan.update { it.copy(compare = Compare.NOTHING) }
    }

    fun comparisons(model: InstalledModel): List<Compare> {
        val options = library.engineFor(model.fileName)?.options.orEmpty()
        return listOfNotNull(
            Compare.NOTHING,
            Compare.CORES.takeIf { EngineOption.BATCH_THREADS in options },
            Compare.PROCESSOR.takeIf { EngineOption.PROCESSOR in options },
        )
    }

    fun change(change: (BenchmarkPlan) -> BenchmarkPlan) = _plan.update(change)

    fun start(anyway: Boolean = false) {
        val model = model.value ?: return
        _warning.value = null
        viewModelScope.launch {
            val runner = runners.of(model)
            val loaded = (runner.state.value as? RunnerState.Ready)?.model?.id == model.id
            val short = if (anyway || loaded) null else runner.memoryWarning(model)
            if (short != null) _warning.value = short else benchmarks.start(model, _plan.value)
        }
    }

    fun dismissWarning() {
        _warning.value = null
    }

    fun stop() = benchmarks.stop()

    fun delete(startedAt: Long) {
        viewModelScope.launch { dao.delete(startedAt) }
    }

    /** Writes the fastest numbers of cores into the settings of the model. */
    fun use(modelId: Long, threads: Int, batchThreads: Int) {
        viewModelScope.launch {
            val model = library.find(modelId) ?: return@launch
            library.setSettings(modelId, ModelSettings.fromJson(model.settings).copy(threads = threads, batchThreads = batchThreads))
            val runner = runners.of(model)
            val ready = runner.state.value as? RunnerState.Ready
            if (ready?.model?.id == modelId && !runner.busy.value) runner.load(ready.model)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BenchmarkScreen(onBack: () -> Unit, viewModel: BenchmarkViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val model by viewModel.model.collectAsStateWithLifecycle()
    val plan by viewModel.plan.collectAsStateWithLifecycle()
    val warning by viewModel.warning.collectAsStateWithLifecycle()
    val results by viewModel.results.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()
    // The progress shows at the top, in place of the choices.
    LaunchedEffect(state is BenchmarkState.Running) { if (state is BenchmarkState.Running) scroll.scrollTo(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.benchmark)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back)) }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            val running = state as? BenchmarkState.Running
            if (running != null) {
                Progress(running, viewModel::stop)
            } else {
                (state as? BenchmarkState.Failed)?.let { ErrorText(it.message, Modifier.padding(horizontal = 16.dp)) }
                val current = model
                ChoiceCard(
                    stringResource(R.string.stat_model), if (models.isEmpty()) stringResource(R.string.no_models_body) else current?.name.orEmpty(),
                    models, current, onSelect = { it?.let(viewModel::choose) }, label = { it?.name.orEmpty() }, 0, 5,
                )
                ChoiceCard(
                    stringResource(R.string.benchmark_prompt), stringResource(R.string.benchmark_prompt_body), listOf(128, 512, 1024, 2048), plan.promptTokens,
                    onSelect = { n -> viewModel.change { it.copy(promptTokens = n) } }, label = { it.toString() }, 1, 5,
                )
                ChoiceCard(
                    stringResource(R.string.benchmark_reply), stringResource(R.string.benchmark_reply_body), listOf(64, 128, 256), plan.replyTokens,
                    onSelect = { n -> viewModel.change { it.copy(replyTokens = n) } }, label = { it.toString() }, 2, 5,
                )
                ChoiceCard(
                    stringResource(R.string.benchmark_runs), stringResource(R.string.benchmark_runs_body), listOf(1, 3, 5), plan.runs,
                    onSelect = { n -> viewModel.change { it.copy(runs = n) } }, label = { it.toString() }, 3, 5,
                )
                ChoiceCard(
                    stringResource(R.string.benchmark_compare), stringResource(R.string.benchmark_compare_body),
                    current?.let(viewModel::comparisons) ?: listOf(Compare.NOTHING), plan.compare,
                    onSelect = { choice -> viewModel.change { it.copy(compare = choice) } },
                    label = {
                        stringResource(
                            when (it) {
                                Compare.NOTHING -> R.string.compare_nothing
                                Compare.CORES -> R.string.compare_cores
                                Compare.PROCESSOR -> R.string.compare_processor
                            },
                        )
                    }, 4, 5,
                )
                Button(
                    onClick = { viewModel.start() }, enabled = current != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                ) { Text(stringResource(R.string.start)) }
            }
            if (results.isNotEmpty()) SectionTitle(R.string.results)
            results.groupBy { it.startedAt }.forEach { (startedAt, group) ->
                ResultGroup(group, onDelete = { viewModel.delete(startedAt) }, onUse = viewModel::use)
            }
        }
    }
    warning?.let { MemoryWarningDialog(it, viewModel::dismissWarning) { viewModel.start(anyway = true) } }
}

@Composable
private fun Progress(state: BenchmarkState.Running, onStop: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(state.model, style = MaterialTheme.typography.titleMedium)
            if (state.setups > 1) Text(stringResource(R.string.benchmark_setup_of, state.setup, state.setups))
            Text(
                when (state.run) {
                    null -> stringResource(R.string.benchmark_loading)
                    0 -> stringResource(R.string.benchmark_warming_up)
                    else -> stringResource(R.string.benchmark_run_of, state.run, state.runs)
                },
            )
            // Loading and warming up count as one step.
            val steps = state.setups * (state.runs + 1)
            val done = (state.setup - 1) * (state.runs + 1) + (state.run ?: 0)
            LinearProgressIndicator(progress = { done.toFloat() / steps }, modifier = Modifier.fillMaxWidth())
            TextButton(onClick = onStop) { Text(stringResource(R.string.stop)) }
        }
    }
}

@Composable
private fun ResultGroup(group: List<Benchmark>, onDelete: () -> Unit, onUse: (Long, Int, Int) -> Unit) {
    val context = LocalContext.current
    val first = group.first()
    Surface(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(start = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(first.model, style = MaterialTheme.typography.titleMedium)
                    Text(
                        DateUtils.formatDateTime(context, first.startedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDelete) { Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete_results)) }
            }
            for (result in group) {
                Column(Modifier.padding(end = 16.dp)) {
                    Text(processorText(result.backend, result.threads), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.benchmark_speeds, decimal(result.promptSpeed), decimal(result.replySpeed)))
                    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
                    if (result.runs > 1) {
                        Text(
                            stringResource(R.string.benchmark_range, decimal(result.slowestReply), decimal(result.fastestReply)),
                            style = MaterialTheme.typography.bodySmall, color = quiet,
                        )
                    }
                    Text(
                        stringResource(
                            R.string.benchmark_details, result.promptTokens, result.replyTokens, decimal(result.firstTokenMillis / 1000f),
                            decimal(result.loadMillis / 1000f), formatBytes(context, result.memoryBytes),
                            decimal(result.celsiusBefore), decimal(result.celsiusAfter),
                        ),
                        style = MaterialTheme.typography.bodySmall, color = quiet,
                    )
                }
            }
            // The GPU has no number of cores to choose.
            if (group.all { it.threads > 0 } && group.map { it.threads }.distinct().size > 1) {
                val writing = group.maxBy { it.replySpeed }.threads
                val reading = group.maxBy { it.promptSpeed }.threads
                Row(Modifier.padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.benchmark_best, writing, reading), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { onUse(first.modelId, writing, reading) }) { Text(stringResource(R.string.use_these)) }
                }
            }
        }
    }
}

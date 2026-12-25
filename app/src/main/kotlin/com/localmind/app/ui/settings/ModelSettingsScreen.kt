package com.localmind.app.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.model.ImportState
import com.localmind.app.model.formatBytes
import com.localmind.app.model.loadConfig
import com.localmind.app.ui.components.ChoiceCard
import com.localmind.app.ui.components.ThinkingPicker
import com.localmind.app.ui.components.cardItemColors
import com.localmind.app.ui.models.ImportCard
import com.localmind.data.model.InstalledModel
import com.localmind.app.ui.components.ToolUsePicker
import com.localmind.data.settings.ModelSettings
import com.localmind.data.settings.ToolUse
import com.localmind.engine.EngineOption
import com.localmind.engine.FlashAttention
import com.localmind.engine.LoadMode
import com.localmind.engine.Processor
import com.localmind.engine.RopeScaling
import com.localmind.engine.Sampling
import com.localmind.engine.ThinkingLevel

/** A number the user can set, or leave to the app. */
private class NumberSetting(
    @param:StringRes val title: Int,
    @param:StringRes val body: Int,
    val range: ClosedRange<Double>,
    val whole: Boolean,
    val own: (ModelSettings) -> Number?,
    val effective: (ModelSettingsState) -> Number?,
    val change: ModelSettings.(Double?) -> ModelSettings,
    /** What to show in place of a number, for example "no limit". */
    @param:StringRes val absent: Int = R.string.automatic,
    /** Null when every engine knows this setting. */
    val option: EngineOption? = null,
    /** Values outside of this are allowed, but come with [warning]. */
    val usual: ClosedRange<Double> = range,
    @param:StringRes val warning: Int = R.string.warning_nonsense,
    val visible: (ModelSettingsState) -> Boolean = { true },
)

private val replySettings = listOf(
    NumberSetting(R.string.temperature, R.string.temperature_body, 0.0..10.0, false, { it.temperature }, { it.set.temperature ?: it.known?.temperature }, { copy(temperature = it?.toFloat()) }, usual = 0.0..1.5),
    NumberSetting(R.string.top_k, R.string.top_k_body, 0.0..100_000.0, true, { it.topK }, { it.set.topK ?: it.known?.topK }, { copy(topK = it?.toInt()) }),
    NumberSetting(R.string.top_p, R.string.top_p_body, 0.0..1.0, false, { it.topP }, { it.set.topP ?: it.known?.topP }, { copy(topP = it?.toFloat()) }),
    NumberSetting(R.string.min_p, R.string.min_p_body, 0.0..1.0, false, { it.minP }, { it.set.minP ?: it.known?.minP }, { copy(minP = it?.toFloat()) }, option = EngineOption.MIN_P),
    NumberSetting(R.string.repeat_penalty, R.string.repeat_penalty_body, 0.1..3.0, false, { it.repeatPenalty }, { it.set.repeatPenalty ?: it.known?.repeatPenalty }, { copy(repeatPenalty = it?.toFloat()) }, usual = 0.95..1.3),
    NumberSetting(R.string.frequency_penalty, R.string.frequency_penalty_body, -2.0..2.0, false, { it.frequencyPenalty }, { it.set.frequencyPenalty ?: it.known?.frequencyPenalty }, { copy(frequencyPenalty = it?.toFloat()) }, usual = -0.5..1.5),
    NumberSetting(R.string.presence_penalty, R.string.presence_penalty_body, -2.0..2.0, false, { it.presencePenalty }, { it.set.presencePenalty ?: it.known?.presencePenalty }, { copy(presencePenalty = it?.toFloat()) }, usual = -0.5..1.5),
    NumberSetting(R.string.max_tokens, R.string.max_tokens_body, 0.0..1_000_000.0, true, { it.maxTokens }, { it.set.maxTokens?.takeIf { n -> n > 0 } }, { copy(maxTokens = it?.toInt()) }, R.string.no_limit),
    NumberSetting(R.string.seed, R.string.seed_body, 0.0..4_294_967_294.0, true, { it.seed }, { it.set.seed }, { copy(seed = it?.toLong()) }, R.string.random),
)

private val loadSettings = listOf(
    NumberSetting(R.string.context_size, R.string.context_size_body, 512.0..1_048_576.0, true, { it.contextSize }, { it.load.contextSize }, { copy(contextSize = it?.toInt()) }, usual = 512.0..32_768.0, warning = R.string.warning_memory),
    NumberSetting(R.string.threads, R.string.threads_body, 1.0..16.0, true, { it.threads }, { (it.load.threads.takeIf { n -> n > 0 } ?: it.loaded?.threads?.takeIf { n -> n > 0 }) }, { copy(threads = it?.toInt()) }, usual = 1.0..Runtime.getRuntime().availableProcessors().toDouble(), warning = R.string.warning_cores),
    NumberSetting(R.string.batch_threads, R.string.batch_threads_body, 1.0..16.0, true, { it.batchThreads }, { it.load.batchThreads.takeIf { n -> n > 0 } }, { copy(batchThreads = it?.toInt()) }, option = EngineOption.BATCH_THREADS, usual = 1.0..Runtime.getRuntime().availableProcessors().toDouble(), warning = R.string.warning_cores),
    NumberSetting(R.string.batch_size, R.string.batch_size_body, 32.0..4096.0, true, { it.batchSize }, { it.load.batchSize }, { copy(batchSize = it?.toInt()) }, option = EngineOption.BATCH_SIZE, usual = 32.0..2048.0, warning = R.string.warning_memory),
)

private val mirostatSettings = listOf(
    NumberSetting(R.string.mirostat_tau, R.string.mirostat_tau_body, 0.0..20.0, false, { it.mirostatTau }, { it.set.mirostatTau ?: Sampling().mirostatTau }, { copy(mirostatTau = it?.toFloat()) }, usual = 1.0..10.0),
    NumberSetting(R.string.mirostat_eta, R.string.mirostat_eta_body, 0.0..1.0, false, { it.mirostatEta }, { it.set.mirostatEta ?: Sampling().mirostatEta }, { copy(mirostatEta = it?.toFloat()) }, usual = 0.01..0.5),
)

private val ropeSettings = listOf(
    NumberSetting(R.string.rope_factor, R.string.rope_factor_body, 1.0..64.0, false, { it.ropeFactor }, { it.set.ropeFactor }, { copy(ropeFactor = it?.toFloat()) }, usual = 1.0..4.0, visible = { it.load.ropeScaling in setOf(RopeScaling.LINEAR, RopeScaling.YARN) }),
    NumberSetting(R.string.rope_base, R.string.rope_base_body, 1.0..100_000_000.0, false, { it.ropeBase }, { it.set.ropeBase }, { copy(ropeBase = it?.toFloat()) }, visible = { it.load.ropeScaling != RopeScaling.MODEL }),
)

/** Settings for all models, for a single one that may differ from them, or for a chat that may differ from its model. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSettingsScreen(onBack: () -> Unit, viewModel: ModelSettingsViewModel = hiltViewModel()) {
    val state = viewModel.state.collectAsStateWithLifecycle().value
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    var renaming by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<NumberSetting?>(null) }
    var editingStop by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (state?.scope) {
                            null -> ""
                            SettingsScope.ALL_MODELS -> stringResource(R.string.all_models)
                            SettingsScope.MODEL -> state.model?.name.orEmpty()
                            SettingsScope.CHAT -> stringResource(R.string.chat_settings)
                        },
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back)) }
                },
                actions = {
                    if (state?.scope == SettingsScope.MODEL) {
                        IconButton(onClick = { renaming = true }) { Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.rename)) }
                    }
                    TextButton(
                        onClick = { viewModel.change { ModelSettings() } },
                        enabled = state != null && state.own != ModelSettings(),
                    ) { Text(stringResource(R.string.reset)) }
                },
            )
        },
    ) { padding ->
        if (state == null) return@Scaffold
        Column(
            Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .fillMaxSize()
                .imePadding(),
        ) {
            if (state.needsReload) ReloadBar(viewModel::reload)
            (importState as? ImportState.Copying)?.let { ImportCard(it, viewModel::cancelImport) }
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                SectionTitle(R.string.instructions)
                Instructions(state, viewModel::change)

                SectionTitle(R.string.replies)
                ItemGroup(replyItems(state, viewModel::change, onStop = { editingStop = true }) { editing = it })
                if (state.scope == SettingsScope.CHAT) return@Column // the rest belongs to the model

                SectionTitle(R.string.performance)
                ItemGroup(loadItems(state, viewModel::change) { editing = it })

                if (state.model != null && EngineOption.PROJECTOR in state.options) {
                    SectionTitle(R.string.images_and_sound)
                    Projector(state, viewModel)
                }
                state.model?.let { AboutFile(it) }
            }
        }
    }

    if (renaming && state?.model != null) {
        var name by rememberSaveable { mutableStateOf(state.model.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.rename_model)) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.rename(name.trim())
                        renaming = false
                    },
                    enabled = name.isNotBlank(),
                ) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (editingStop && state != null) {
        StopDialog(
            state.set.stop.orEmpty(),
            onDismiss = { editingStop = false },
            onConfirm = { list ->
                viewModel.change { it.copy(stop = list) }
                editingStop = false
            },
        )
    }
    editing?.let { setting ->
        if (state != null) {
            NumberDialog(
                setting, state,
                onDismiss = { editing = null },
                onConfirm = { number ->
                    viewModel.change { setting.change(it, number) }
                    editing = null
                },
            )
        }
    }
    (importState as? ImportState.Failed)?.let {
        AlertDialog(
            onDismissRequest = viewModel::dismissImportError,
            icon = { Icon(painterResource(R.drawable.ic_error), null) },
            title = { Text(stringResource(R.string.import_failed_title)) },
            text = { Text(it.message) },
            confirmButton = { TextButton(onClick = viewModel::dismissImportError) { Text(stringResource(R.string.ok)) } },
        )
    }
}

private typealias GroupItem = @Composable (index: Int, count: Int) -> Unit

@Composable
private fun ItemGroup(items: List<GroupItem>) = items.forEachIndexed { index, item -> item(index, items.size) }

private typealias Change = ((ModelSettings) -> ModelSettings) -> Unit

/** What to store for a choice: nothing when it is what applies anyway. */
private fun <T> T.unless(applies: T): T? = takeIf { it != applies }

private fun numbers(settings: List<NumberSetting>, state: ModelSettingsState, onEdit: (NumberSetting) -> Unit): List<GroupItem> =
    settings.filter { (it.option == null || it.option in state.options) && it.visible(state) }
        .map { setting -> { index, count -> NumberItem(setting, state, index, count) { onEdit(setting) } } }

private fun replyItems(state: ModelSettingsState, change: Change, onStop: () -> Unit, onEdit: (NumberSetting) -> Unit): List<GroupItem> = buildList {
    add { index, count ->
        val onSelect = { level: ThinkingLevel? -> change { it.copy(thinkingLevel = level) } }
        if (state.model == null) {
            ThinkingPicker(ThinkingLevel.entries, state.set.thinkingLevel, onSelect, index, count, R.string.thinking_all_models)
        } else {
            ThinkingPicker(state.model.thinkingLevels, state.set.thinkingLevel, onSelect, index, count)
        }
    }
    add { index, count ->
        ToolUsePicker(
            state.set.toolUse ?: ToolUse.DEFAULT, state.model?.supportsTools,
            onSelect = { choice -> change { it.copy(toolUse = choice.unless(state.fallback.toolUse ?: ToolUse.DEFAULT)) } }, index, count,
        )
    }
    addAll(numbers(replySettings, state, onEdit))
    add { index, count ->
        SegmentedListItem(
            onClick = onStop,
            shapes = ListItemDefaults.segmentedShapes(index, count),
            colors = cardItemColors(),
            supportingContent = { Text(stringResource(R.string.stop_strings_body)) },
            trailingContent = {
                Text(
                    state.set.stop.orEmpty().size.takeIf { it > 0 }?.toString() ?: stringResource(R.string.none),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (state.own.stop != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        ) { Text(stringResource(R.string.stop_strings)) }
    }
    if (EngineOption.MIROSTAT in state.options) {
        val version = state.set.mirostat ?: 0
        add { index, count ->
            ChoiceCard(
                stringResource(R.string.mirostat), stringResource(R.string.mirostat_body), listOf(0, 1, 2), version,
                onSelect = { choice -> change { it.copy(mirostat = choice.unless(state.fallback.mirostat ?: 0)) } },
                label = { if (it == 0) stringResource(R.string.off) else it.toString() }, index, count,
            )
        }
        if (version > 0) addAll(numbers(mirostatSettings, state, onEdit))
    }
}

private fun loadItems(state: ModelSettingsState, change: Change, onEdit: (NumberSetting) -> Unit): List<GroupItem> = buildList {
    val inherited = loadConfig(state.fallback, null)
    if (EngineOption.PROCESSOR in state.options) add { index, count ->
        ChoiceCard(
            stringResource(R.string.processor),
            stringResource(if (state.loaded?.gpuFailed == true) R.string.gpu_failed else if (state.model == null) R.string.processor_all_models else R.string.processor_body),
            Processor.entries, state.load.processor,
            onSelect = { choice -> change { it.copy(processor = choice.unless(inherited.processor)) } },
            label = { stringResource(it.label) }, index, count,
        )
    }
    addAll(numbers(loadSettings, state, onEdit))
    if (EngineOption.COMPRESS_CONTEXT in state.options) add { index, count ->
        SwitchItem(
            R.string.compress_context, R.string.compress_context_body, index, count,
            checked = state.load.compressContext,
            onChange = { on -> change { it.copy(compressContext = on) } },
        )
    }
    if (EngineOption.GUESS_AHEAD in state.options) add { index, count ->
        SwitchItem(
            R.string.guess_ahead, R.string.guess_ahead_body, index, count,
            checked = state.load.guessAhead,
            onChange = { on -> change { it.copy(guessAhead = on) } },
        )
    }
    if (EngineOption.FLASH_ATTENTION in state.options) add { index, count ->
        ChoiceCard(
            stringResource(R.string.flash_attention), stringResource(R.string.flash_attention_body), FlashAttention.entries, state.load.flashAttention,
            onSelect = { choice -> change { it.copy(flashAttention = choice.unless(inherited.flashAttention)) } },
            label = { stringResource(it.label) }, index, count,
        )
    }
    if (EngineOption.LOAD_MODE in state.options) add { index, count ->
        ChoiceCard(
            stringResource(R.string.load_mode), stringResource(state.load.loadMode.body), LoadMode.entries, state.load.loadMode,
            onSelect = { choice -> change { it.copy(loadMode = choice.unless(inherited.loadMode)) } },
            label = { stringResource(it.label) }, index, count,
        )
    }
    if (EngineOption.ROPE in state.options) {
        add { index, count ->
            ChoiceCard(
                stringResource(R.string.rope_scaling), stringResource(R.string.rope_scaling_body), RopeScaling.entries, state.load.ropeScaling,
                onSelect = { choice -> change { it.copy(ropeScaling = choice.unless(inherited.ropeScaling)) } },
                label = { stringResource(it.label) }, index, count,
            )
        }
        addAll(numbers(ropeSettings, state, onEdit))
    }
}

/** One text per line; `\n` stands for a line break. */
@Composable
private fun StopDialog(current: List<String>, onDismiss: () -> Unit, onConfirm: (List<String>?) -> Unit) {
    var text by rememberSaveable { mutableStateOf(current.joinToString("\n") { it.replace("\n", "\\n") }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.stop_strings)) },
        text = {
            OutlinedTextField(
                text, { text = it }, minLines = 3, maxLines = 8,
                supportingText = { Text(stringResource(R.string.stop_strings_hint)) },
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text.lines().filter { it.isNotEmpty() }.map { it.replace("\\n", "\n") }.ifEmpty { null }) }) {
                Text(stringResource(R.string.ok))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ReloadBar(onReload: () -> Unit) {
    Surface(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(Modifier.padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.needs_reload), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onReload) { Text(stringResource(R.string.reload)) }
        }
    }
}

@Composable
private fun Instructions(state: ModelSettingsState, change: ((ModelSettings) -> ModelSettings) -> Unit) {
    val isModel = state.scope != SettingsScope.ALL_MODELS
    val own = state.own.systemPrompt
    if (isModel) {
        SwitchItem(
            R.string.own_instructions,
            if (state.scope == SettingsScope.CHAT) R.string.own_instructions_chat else R.string.own_instructions_body, 0, 1,
            checked = own != null,
            onChange = { on -> change { it.copy(systemPrompt = if (on) state.fallback.systemPrompt.orEmpty() else null) } },
        )
    }
    if (!isModel || own != null) {
        // The field keeps its own text: a stored value that comes back late must not undo what was typed since.
        var text by rememberSaveable(own == null) { mutableStateOf(own.orEmpty()) }
        OutlinedTextField(
            value = text,
            onValueChange = { typed ->
                text = typed
                change { it.copy(systemPrompt = if (isModel) typed else typed.ifEmpty { null }) }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            label = { Text(stringResource(R.string.instructions)) },
            placeholder = { Text(stringResource(R.string.instructions_hint)) },
            minLines = 3,
            maxLines = 12,
        )
        TemplateButton(text) { picked, toolUse ->
            text = picked
            change { it.copy(systemPrompt = picked, toolUse = toolUse ?: it.toolUse) }
        }
    }
}

@Composable
private fun NumberItem(setting: NumberSetting, state: ModelSettingsState, index: Int, count: Int, onClick: () -> Unit) {
    val value = setting.effective(state)
    SegmentedListItem(
        onClick = onClick,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = cardItemColors(),
        supportingContent = { Text(stringResource(setting.body)) },
        trailingContent = {
            Text(
                value?.let(::plain) ?: stringResource(setting.absent),
                style = MaterialTheme.typography.labelLarge,
                // Set on this page, not inherited.
                color = if (setting.own(state.own) != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    ) { Text(stringResource(setting.title)) }
}

@Composable
private fun NumberDialog(setting: NumberSetting, state: ModelSettingsState, onDismiss: () -> Unit, onConfirm: (Double?) -> Unit) {
    // The old number is selected, so that typing replaces it.
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        val old = setting.effective(state)?.let(::plain).orEmpty()
        mutableStateOf(TextFieldValue(old, TextRange(0, old.length)))
    }
    val text = field.text
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val number = text.trim().replace(',', '.').toDoubleOrNull()
        ?.takeIf { it in setting.range && (!setting.whole || it % 1.0 == 0.0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(setting.title)) },
        text = {
            OutlinedTextField(
                value = field,
                onValueChange = { field = it },
                modifier = Modifier.focusRequester(focus),
                singleLine = true,
                isError = text.isNotBlank() && number == null,
                supportingText = {
                    val trained = state.model?.contextLength ?: 0
                    val warning = when {
                        number == null -> null
                        setting.title == R.string.context_size && trained > 0 && number > trained &&
                            state.load.ropeScaling !in setOf(RopeScaling.LINEAR, RopeScaling.YARN) ->
                            stringResource(R.string.warning_trained, trained)
                        number !in setting.usual -> stringResource(setting.warning)
                        else -> null
                    }
                    Column {
                        Text(stringResource(R.string.allowed_range, plain(setting.range.start), plain(setting.range.endInclusive)))
                        if (warning != null) Text(warning, color = MaterialTheme.colorScheme.tertiary)
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = if (setting.whole) KeyboardType.Number else KeyboardType.Decimal),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(number) }, enabled = number != null) { Text(stringResource(R.string.ok)) } },
        dismissButton = {
            Row {
                TextButton(onClick = { onConfirm(null) }) { Text(stringResource(R.string.automatic)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

@Composable
private fun AboutFile(model: InstalledModel) {
    val context = LocalContext.current
    SectionTitle(R.string.about_file)
    val lines = listOfNotNull(
        R.string.file_name to model.fileName,
        R.string.file_size to formatBytes(context, model.sizeBytes),
        (R.string.file_architecture to model.architecture).takeIf { model.architecture.isNotEmpty() },
        (R.string.file_quantization to model.quantization).takeIf { model.quantization.isNotEmpty() },
        (R.string.file_context to stringResource(R.string.tokens_count, model.contextLength)).takeIf { model.contextLength > 0 },
        (R.string.file_source to model.source.orEmpty()).takeIf { model.source != null },
        R.string.file_place to stringResource(if (model.folder == null) R.string.place_app else R.string.place_card),
    )
    lines.forEachIndexed { index, (title, value) ->
        SegmentedListItem(
            shapes = ListItemDefaults.segmentedShapes(index, lines.size),
            colors = cardItemColors(),
            supportingContent = { Text(value) },
        ) { Text(stringResource(title)) }
    }
}

private val Processor.label: Int
    @StringRes get() = when (this) {
        Processor.AUTO -> R.string.automatic
        Processor.GPU -> R.string.processor_gpu
        Processor.CPU -> R.string.processor_cpu
    }

private val FlashAttention.label: Int
    @StringRes get() = when (this) {
        FlashAttention.AUTO -> R.string.automatic
        FlashAttention.ON -> R.string.on
        FlashAttention.OFF -> R.string.off
    }

private val LoadMode.label: Int
    @StringRes get() = when (this) {
        LoadMode.AUTO -> R.string.automatic
        LoadMode.MAPPED -> R.string.load_mapped
        LoadMode.COPIED -> R.string.load_copied
        LoadMode.LOCKED -> R.string.load_locked
    }

private val LoadMode.body: Int
    @StringRes get() = when (this) {
        LoadMode.AUTO -> R.string.load_auto_body
        LoadMode.MAPPED -> R.string.load_mapped_body
        LoadMode.COPIED -> R.string.load_copied_body
        LoadMode.LOCKED -> R.string.load_locked_body
    }

private val RopeScaling.label: Int
    @StringRes get() = when (this) {
        RopeScaling.MODEL -> R.string.automatic
        RopeScaling.NONE -> R.string.off
        RopeScaling.LINEAR -> R.string.rope_linear
        RopeScaling.YARN -> R.string.rope_yarn
    }

/** Without a trailing ".0", and without the noise that 32-bit numbers have when they are shown in full. */
private fun plain(number: Number): String =
    if (number.toDouble() % 1.0 == 0.0) number.toLong().toString() else number.toString()

@Composable
private fun Projector(state: ModelSettingsState, viewModel: ModelSettingsViewModel) {
    val model = checkNotNull(state.model)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.addProjector(uri)
    }
    val context = LocalContext.current
    val senses = listOfNotNull(
        stringResource(R.string.sees_images).takeIf { model.sees },
        stringResource(R.string.hears_audio).takeIf { model.hears },
    )
    SegmentedListItem(
        onClick = { picker.launch(arrayOf("*/*")) },
        shapes = ListItemDefaults.segmentedShapes(0, 1),
        colors = cardItemColors(),
        supportingContent = {
            Text(
                if (model.projectorFile == null) {
                    stringResource(R.string.add_projector_body)
                } else {
                    (senses + formatBytes(context, model.projectorBytes)).joinToString(" · ")
                },
            )
        },
        trailingContent = {
            if (model.projectorFile != null) {
                TextButton(onClick = viewModel::removeProjector) { Text(stringResource(R.string.remove)) }
            }
        },
    ) { Text(stringResource(if (model.projectorFile == null) R.string.add_projector else R.string.projector)) }
}

package com.localmind.app.ui.lab

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localmind.app.R
import com.localmind.app.ui.chat.CopyButton
import com.localmind.app.ui.chat.MarkdownText
import com.localmind.app.ui.chat.ModelBar
import com.localmind.app.ui.chat.decimal
import com.localmind.app.ui.components.ThinkingPicker
import com.localmind.app.ui.models.ModelSheet
import com.localmind.app.ui.settings.SectionTitle
import com.localmind.app.ui.settings.SwitchItem
import com.localmind.app.ui.settings.TemplateButton
import com.localmind.data.settings.ModelSettings
import com.localmind.engine.EngineOption
import kotlin.math.roundToInt

/** Tries one prompt with different settings. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PromptLabScreen(
    onBack: () -> Unit, onManageModels: () -> Unit, onModelSettings: (Long?) -> Unit, viewModel: PromptLabViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val runnerState by viewModel.runnerState.collectAsStateWithLifecycle()
    val running by viewModel.running.collectAsStateWithLifecycle()
    val results by viewModel.results.collectAsStateWithLifecycle()
    var choosingModel by rememberSaveable { mutableStateOf(false) }
    var prompt by rememberSaveable { mutableStateOf("") }
    // Null as long as the instructions of the model apply.
    var instructions by rememberSaveable { mutableStateOf<String?>(null) }
    val focus = LocalFocusManager.current
    val snackbars = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) { viewModel.notices.collect { snackbars.showSnackbar(it) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.prompt_lab)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back)) }
                },
                actions = {
                    TextButton(
                        onClick = {
                            viewModel.change { ModelSettings() }
                            instructions = null
                        },
                        enabled = state.changed || instructions != null,
                    ) { Text(stringResource(R.string.reset)) }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbars) },
    ) { padding ->
        LazyColumn(
            Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .fillMaxSize()
                .imePadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "input") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModelBar(runnerState, online = viewModel.online) { choosingModel = true }
                    val shown = instructions ?: state.settings.systemPrompt.orEmpty()
                    OutlinedTextField(
                        shown, { instructions = it }, Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.instructions)) }, maxLines = 6,
                    )
                    TemplateButton(shown) { text, _ -> instructions = text }
                    OutlinedTextField(
                        prompt, { prompt = it }, Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.prompt)) }, minLines = 3, maxLines = 10,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (running) {
                            Button(onClick = viewModel::stop) { Text(stringResource(R.string.stop)) }
                        } else {
                            Button(
                                onClick = {
                                    focus.clearFocus() // closes the keyboard, which would cover the reply
                                    viewModel.run(prompt, instructions)
                                },
                                enabled = prompt.isNotBlank(),
                            ) { Text(stringResource(R.string.run)) }
                        }
                        TextButton(
                            onClick = {
                                viewModel.keep(instructions)
                                instructions = null
                            },
                            enabled = state.model != null && (state.changed || instructions != null),
                        ) { Text(stringResource(R.string.keep_for_model)) }
                    }
                }
            }
            if (results.isNotEmpty()) item(key = "results") { SectionTitle(R.string.results) }
            items(results, key = { it.id }) { ResultCard(it) }
            item(key = "settings") {
                Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                    SectionTitle(R.string.replies)
                    Sliders(state, viewModel::change)
                }
            }
        }
    }
    if (choosingModel) {
        ModelSheet(
            onDismiss = { choosingModel = false },
            onManage = {
                choosingModel = false
                onManageModels()
            },
            onSettings = {
                choosingModel = false
                onModelSettings(it)
            },
        )
    }
}

@Composable
private fun Sliders(state: LabState, change: ((ModelSettings) -> ModelSettings) -> Unit) {
    val sampling = state.sampling
    ThinkingPicker(state.model?.thinkingLevels, state.settings.thinkingLevel, { level -> change { it.copy(thinkingLevel = level) } }, 0, 2)
    SwitchItem(R.string.same_seed, R.string.same_seed_body, 1, 2, sampling.seed != null) { on -> change { it.copy(seed = if (on) TEST_SEED else null) } }
    SliderItem(R.string.temperature, sampling.temperature, 0f..2f) { value -> change { it.copy(temperature = value) } }
    SliderItem(R.string.top_k, sampling.topK.toFloat(), 0f..200f, whole = true) { value -> change { it.copy(topK = value.roundToInt()) } }
    SliderItem(R.string.top_p, sampling.topP, 0f..1f) { value -> change { it.copy(topP = value) } }
    if (EngineOption.MIN_P in state.options) SliderItem(R.string.min_p, sampling.minP, 0f..1f) { value -> change { it.copy(minP = value) } }
    SliderItem(R.string.repeat_penalty, sampling.repeatPenalty, 0.8f..2f) { value -> change { it.copy(repeatPenalty = value) } }
    SliderItem(R.string.frequency_penalty, sampling.frequencyPenalty, -2f..2f) { value -> change { it.copy(frequencyPenalty = value) } }
    SliderItem(R.string.presence_penalty, sampling.presencePenalty, -2f..2f) { value -> change { it.copy(presencePenalty = value) } }
    val most = state.settings.maxTokens ?: 0
    SliderItem(
        R.string.max_tokens, most.toFloat(), 0f..2048f, whole = true,
        text = if (most == 0) stringResource(R.string.no_limit) else most.toString(),
    ) { value -> change { it.copy(maxTokens = (value / 32).roundToInt() * 32) } }
}

/** Values from the settings may lie outside of [range]; the slider then rests at its end. */
@Composable
private fun SliderItem(
    title: Int, value: Float, range: ClosedFloatingPointRange<Float>, whole: Boolean = false,
    text: String = if (whole) value.roundToInt().toString() else twoDigits(value), onChange: (Float) -> Unit,
) {
    val name = stringResource(title)
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value.coerceIn(range),
            onValueChange = { onChange(if (whole) it else (it * 100).roundToInt() / 100f) },
            modifier = Modifier.semantics { contentDescription = name },
            valueRange = range,
        )
    }
}

@Composable
private fun ResultCard(result: LabResult) {
    val update = result.update
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${result.id}. ${result.model}", style = MaterialTheme.typography.titleSmall)
                    val s = result.sampling
                    Text(
                        stringResource(R.string.lab_values, twoDigits(s.temperature), s.topK, twoDigits(s.topP), twoDigits(s.repeatPenalty)),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                CopyButton(update?.content.orEmpty())
            }
            if (!update?.thinking.isNullOrBlank()) {
                Text(update.thinking.trim(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!update?.content.isNullOrBlank()) MarkdownText(update.content.trim())
            result.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            update?.stats?.takeIf { it.replyTokens > 0 }?.let {
                Text(
                    stringResource(R.string.speed_and_tokens, decimal(it.replyTokensPerSecond), it.replyTokens),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun twoDigits(value: Float): String = String.format(java.util.Locale.getDefault(), "%.2f", value)

private const val TEST_SEED = 42L

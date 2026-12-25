package com.localmind.app.ui.lab

import com.localmind.app.model.Runners
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.localmind.app.R
import com.localmind.app.chat.sampling
import com.localmind.app.model.ModelLibrary
import com.localmind.app.model.RunnerState
import com.localmind.data.model.InstalledModel
import com.localmind.data.settings.ModelSettings
import com.localmind.data.settings.SettingsRepository
import com.localmind.engine.EngineException
import com.localmind.engine.EngineOption
import com.localmind.engine.GenerationRequest
import com.localmind.engine.GenerationUpdate
import com.localmind.engine.PromptMessage
import com.localmind.engine.RecommendedSampling
import com.localmind.engine.Sampling
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** One reply, with what led to it. [update] is null until the model has started. */
data class LabResult(val id: Int, val model: String, val sampling: Sampling, val update: GenerationUpdate?, val error: String? = null)

data class LabState(
    val model: InstalledModel? = null,
    /** What the sliders show. */
    val sampling: Sampling = Sampling(),
    /** All settings together: those of the sliders, and those of the model where the sliders were not touched. */
    val settings: ModelSettings = ModelSettings(),
    val changed: Boolean = false,
    val options: Set<EngineOption> = emptySet(),
)

@HiltViewModel
class PromptLabViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    runners: Runners,
    private val library: ModelLibrary,
    settings: SettingsRepository,
) : ViewModel() {
    private val changes = MutableStateFlow(ModelSettings())
    private val _results = MutableStateFlow<List<LabResult>>(emptyList())
    private val _running = MutableStateFlow(false)
    private val runner = runners.current.value
    val online = runner.cloud
    private val _notices = Channel<String>(Channel.BUFFERED)

    val notices: Flow<String> = _notices.receiveAsFlow()
    val runnerState: StateFlow<RunnerState> = runner.state
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** The newest first. */
    val results: StateFlow<List<LabResult>> = _results.asStateFlow()

    private val stateFlow = combine(runner.currentModel, settings.modelSettings, runner.state, changes) { model, all, running, changes ->
        val effective = changes.over(ModelSettings.fromJson(model?.settings).over(all))
        val recommended = (running as? RunnerState.Ready)?.info?.recommended ?: RecommendedSampling()
        LabState(
            model, sampling(effective, recommended), effective, changes != ModelSettings(),
            model?.let { library.engineFor(it.fileName)?.options }.orEmpty(),
        )
    }
    val state: StateFlow<LabState> = stateFlow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LabState())

    fun change(change: (ModelSettings) -> ModelSettings) = changes.update(change)

    /** [instructions] is null when those of the model apply. */
    fun run(prompt: String, instructions: String?) {
        if (_running.value) return
        _running.value = true
        viewModelScope.launch {
            try {
                runner.ensureLoaded()
                val ready = runner.state.value as? RunnerState.Ready
                when {
                    ready == null -> _notices.send(context.getString(R.string.lab_no_model))
                    !runner.reserve() -> _notices.send(context.getString(R.string.model_busy))
                    else -> try {
                        write(ready, prompt, instructions)
                    } finally {
                        runner.release()
                    }
                }
            } finally {
                _running.value = false
            }
        }
    }

    private suspend fun write(ready: RunnerState.Ready, prompt: String, instructions: String?) {
        // Loading may just have brought new recommendations, so ask again.
        val current = stateFlow.first()
        val system = (instructions ?: current.settings.systemPrompt).orEmpty().trim()
        val request = GenerationRequest(
            messages = listOfNotNull(
                PromptMessage(PromptMessage.Role.SYSTEM, system).takeIf { system.isNotEmpty() },
                PromptMessage(PromptMessage.Role.USER, prompt),
            ),
            sampling = current.sampling,
            thinking = current.settings.thinkingLevel?.nearestOf(ready.info.thinkingLevels),
            maxTokens = current.settings.maxTokens ?: 0,
            stop = current.settings.stop.orEmpty(),
        )
        val result = LabResult((_results.value.firstOrNull()?.id ?: 0) + 1, ready.model.name, current.sampling, null)
        _results.update { (listOf(result) + it).take(MAX_RESULTS) }
        fun replace(new: LabResult) = _results.update { all -> all.map { if (it.id == new.id) new else it } }
        var last = result
        try {
            ready.engine.generate(request).collect { update ->
                last = result.copy(update = update)
                replace(last)
            }
        } catch (e: EngineException) {
            replace(last.copy(error = e.message))
        }
    }

    fun stop() {
        if (_running.value) (runner.state.value as? RunnerState.Ready)?.engine?.stop()
    }

    /** Makes the changed values those of the model. */
    fun keep(instructions: String?) {
        viewModelScope.launch {
            val model = runner.currentModel.first() ?: return@launch
            val own = ModelSettings.fromJson(library.find(model.id)?.settings)
            // The fixed seed is only there for comparing.
            library.setSettings(model.id, changes.value.copy(seed = null, systemPrompt = instructions).over(own))
            changes.update { ModelSettings(seed = it.seed) }
            _notices.send(context.getString(R.string.kept_for_model, model.name))
        }
    }

    private companion object {
        const val MAX_RESULTS = 20
    }
}

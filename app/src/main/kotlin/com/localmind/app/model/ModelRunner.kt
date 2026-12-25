package com.localmind.app.model

import com.localmind.data.model.UsageDao
import com.localmind.data.settings.AppOptions
import com.localmind.app.remote.isRemote
import com.localmind.app.agent.Approvals
import com.localmind.app.problems.Problems
import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import com.localmind.data.model.InstalledModel
import com.localmind.data.settings.BatteryMode
import com.localmind.data.settings.ModelSettings
import com.localmind.data.settings.SettingsRepository
import com.localmind.engine.Engine
import com.localmind.engine.EngineException
import com.localmind.engine.LoadConfig
import com.localmind.engine.LoadedModel
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface RunnerState {
    data object Idle : RunnerState
    data class Loading(val model: InstalledModel, val progress: Float) : RunnerState
    data class Ready(val model: InstalledModel, val info: LoadedModel, val engine: Engine, val config: LoadConfig) : RunnerState
    data class Failed(val model: InstalledModel, val message: String) : RunnerState
}

/** A model that will probably not fit into the free memory. */
data class MemoryWarning(val model: InstalledModel, val needed: Long, val free: Long)

/** Keeps the loaded model of one side of the app, see [Runners]. While there is work or a model in the memory, [ModelService] keeps the app alive. */
class ModelRunner(
    private val context: Context,
    private val scope: CoroutineScope,
    private val library: ModelLibrary,
    private val settings: SettingsRepository,
    private val usage: UsageDao,
    /** Whether this side has the models of services. */
    val cloud: Boolean,
) {
    val approvals = Approvals(scope, settings)

    private val _state = MutableStateFlow<RunnerState>(RunnerState.Idle)
    private var job: Job? = null
    private var engineInUse: Engine? = null // only touched by the current job

    val state: StateFlow<RunnerState> = _state.asStateFlow()

    private val _busy = MutableStateFlow(false)

    /** Whether something has the model write: a chat, the Prompt Lab or the benchmark. */
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** Reserves the model, which can write only one text at a time. Whoever gets true has to [release] it. */
    fun reserve(): Boolean = _busy.compareAndSet(expect = false, update = true).also { if (it) ModelService.start(context) }

    fun release() {
        _busy.value = false
    }

    /** The loaded model, or else the one that [ensureLoaded] would load. */
    val currentModel: Flow<InstalledModel?> = combine(state, library.models, settings.lastModelId, settings.options) { state, models, last, options ->
        val id = when (state) {
            is RunnerState.Loading -> state.model.id
            is RunnerState.Ready -> state.model.id
            else -> return@combine lastUsed(models, last, options)
        }
        models.find { it.id == id }
    }

    /** Older versions kept only one for both sides. */
    private fun lastUsed(models: List<InstalledModel>, last: Long?, options: AppOptions): InstalledModel? {
        val own = models.filter { it.isRemote == cloud }
        return own.find { it.id == if (cloud) options.lastCloud else options.lastLocal } ?: own.find { it.id == last } ?: own.singleOrNull()
    }

    /** Whether loading this model may end badly; null when it should fit. */
    suspend fun memoryWarning(model: InstalledModel): MemoryWarning? {
        // The current model makes room for the new one.
        val freed = (state.value as? RunnerState.Ready)?.let { memoryNeeded(it.model, it.config) } ?: 0
        val needed = memoryNeeded(model, loadConfigFor(model))
        val free = memoryInfo(context).availMem + freed
        return if (needed > free) MemoryWarning(model, needed, free) else null
    }

    /** The model's own settings, on top of those for all models. */
    suspend fun settingsFor(model: InstalledModel): ModelSettings =
        ModelSettings.fromJson(library.find(model.id)?.settings).over(settings.modelSettings.first())

    suspend fun loadConfigFor(model: InstalledModel): LoadConfig {
        val current = library.find(model.id) ?: model
        val config = loadConfig(settingsFor(model), library.projector(current))
        // Two cores need clearly less power, and the slower ones of a phone would not help anyway.
        return if (config.threads == 0 && savesBattery()) config.copy(threads = BATTERY_THREADS, batchThreads = BATTERY_THREADS) else config
    }

    private suspend fun savesBattery(): Boolean = when (settings.options.first().batteryMode) {
        BatteryMode.ON -> true
        BatteryMode.OFF -> false
        BatteryMode.AUTO -> {
            val battery = context.getSystemService(BatteryManager::class.java)
            context.getSystemService(PowerManager::class.java).isPowerSaveMode ||
                !battery.isCharging && battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 1..15
        }
    }

    /** Loads a model in place of the current one. [special] is for trying out another configuration than that of the settings. */
    fun load(model: InstalledModel, special: LoadConfig? = null) = replaceJob(RunnerState.Loading(model, 0f)) {
        val engine = checkNotNull(library.engineFor(model.fileName))
        engineInUse = engine
        try {
            val config = special ?: loadConfigFor(model)
            val info = engine.load(library.file(model), config) { progress ->
                // The state has moved on when this load is being cancelled.
                _state.update { if (it is RunnerState.Loading && it.model.id == model.id) it.copy(progress = progress) else it }
            }
            _state.value = RunnerState.Ready(model, info, CountingEngine(engine) { stats -> scope.launch { usage.add(usageOf(model.name, stats)) } }, config)
            settings.changeOptions { if (cloud) it.copy(lastCloud = model.id) else it.copy(lastLocal = model.id) }
            library.setThinkingLevels(model.id, info.thinkingLevels)
        } catch (e: EngineException) {
            Problems.add("Loading ${model.name}", e.message.orEmpty(), e)
            _state.value = RunnerState.Failed(model, e.message.orEmpty())
        }
    }

    /** Waits for a model that is being loaded. Without one, loads the last used model if there is memory for it. */
    suspend fun ensureLoaded() {
        if (state.value is RunnerState.Idle) {
            val model = lastUsed(library.models.first(), settings.lastModelId.first(), settings.options.first()) ?: return
            if (memoryNeeded(model, loadConfigFor(model)) > memoryInfo(context).availMem) return
            load(model)
        }
        state.first { it !is RunnerState.Loading }
    }

    /** Frees the memory of the model, or stops loading it. */
    fun unload() = replaceJob(RunnerState.Idle) { _state.value = RunnerState.Idle }

    private companion object {
        const val BATTERY_THREADS = 2
    }

    @Synchronized
    private fun replaceJob(state: RunnerState, work: suspend () -> Unit) {
        val previous = job
        _state.value = state
        if (state is RunnerState.Loading && !cloud) ModelService.start(context)
        job = scope.launch {
            previous?.cancelAndJoin()
            engineInUse?.unload()
            engineInUse = null
            work()
        }
    }
}

/** What of the settings matters for loading a model. */
fun loadConfig(settings: ModelSettings, projector: File?): LoadConfig {
    val defaults = LoadConfig()
    return LoadConfig(
        processor = settings.processor ?: defaults.processor,
        contextSize = settings.contextSize ?: defaults.contextSize,
        batchSize = settings.batchSize ?: defaults.batchSize,
        threads = settings.threads ?: defaults.threads,
        batchThreads = settings.batchThreads ?: defaults.batchThreads,
        compressContext = settings.compressContext ?: defaults.compressContext,
        guessAhead = settings.guessAhead ?: defaults.guessAhead,
        projector = projector,
        flashAttention = settings.flashAttention ?: defaults.flashAttention,
        loadMode = settings.loadMode ?: defaults.loadMode,
        ropeScaling = settings.ropeScaling ?: defaults.ropeScaling,
        ropeFactor = settings.ropeFactor ?: defaults.ropeFactor,
        ropeBase = settings.ropeBase ?: defaults.ropeBase,
    )
}

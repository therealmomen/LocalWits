package com.localmind.app.ui.settings

import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import com.localmind.app.model.Runners
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.localmind.app.chat.sampling
import com.localmind.app.di.AppScope
import com.localmind.app.model.ImportState
import com.localmind.app.model.ModelLibrary
import com.localmind.app.model.ModelRunner
import com.localmind.app.model.RunnerState
import com.localmind.app.model.loadConfig
import com.localmind.app.ui.ModelSettingsRoute
import com.localmind.data.chat.ChatRepository
import com.localmind.data.model.InstalledModel
import com.localmind.data.settings.ModelSettings
import com.localmind.data.settings.SettingsRepository
import com.localmind.engine.EngineOption
import com.localmind.engine.LoadConfig
import com.localmind.engine.LoadedModel
import com.localmind.engine.Sampling
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

enum class SettingsScope { ALL_MODELS, MODEL, CHAT }

data class ModelSettingsState(
    val scope: SettingsScope,
    /** For a chat, the model that would answer in it. Null for all models, and for a chat while there is no model. */
    val model: InstalledModel?,
    /** What is set on this page. */
    val own: ModelSettings,
    /** What applies where this page says nothing. */
    val fallback: ModelSettings,
    /** What this page and the fallback say together. */
    val set: ModelSettings,
    /** What applies in the end; null while it is not known, because the model may bring values of its own. */
    val known: Sampling?,
    val load: LoadConfig,
    /** Set while the model of this page is loaded. */
    val loaded: LoadedModel?,
    /** What the engine of the model can be told; everything on the page for all models. */
    val options: Set<EngineOption>,
    /** Whether the loaded model still runs with older settings. */
    val needsReload: Boolean,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ModelSettingsViewModel @Inject constructor(
    savedState: SavedStateHandle,
    @param:AppScope private val scope: CoroutineScope,
    private val settings: SettingsRepository,
    private val library: ModelLibrary,
    private val runners: Runners,
    private val chats: ChatRepository,
) : ViewModel() {
    private val modelId = savedState.toRoute<ModelSettingsRoute>().modelId
    private val chatId = savedState.toRoute<ModelSettingsRoute>().chatId
    private val level = if (chatId != null) SettingsScope.CHAT else if (modelId != null) SettingsScope.MODEL else SettingsScope.ALL_MODELS
    private val model: Flow<InstalledModel?> = when {
        chatId != null -> runners.currentModel
        modelId != null -> library.observe(modelId)
        else -> flowOf(null)
    }
    /** Of the model, or that of the home screen on the page for all models. */
    private val runner: Flow<ModelRunner> = combine(model, runners.current) { model, current -> model?.let(runners::of) ?: current }.distinctUntilChanged()
    private val chat = if (chatId == null) flowOf(null) else chats.thread(chatId).map { it?.settings }.distinctUntilChanged()

    // Shown at once; storing takes a moment, and must not be cut off when the page closes.
    private val edited = MutableStateFlow<ModelSettings?>(null)
    private val saving = Mutex()

    /** Null until everything has been read, and after the model was deleted. */
    val state: StateFlow<ModelSettingsState?> =
        combine(model, chat, settings.modelSettings, runner.flatMapLatest { it.state }, edited) { model, chat, all, running, edited ->
            if (level == SettingsScope.MODEL && model == null || level == SettingsScope.CHAT && chat == null) return@combine null
            val ofModel = ModelSettings.fromJson(model?.settings)
            val own = edited ?: when (level) {
                SettingsScope.ALL_MODELS -> all
                SettingsScope.MODEL -> ofModel
                SettingsScope.CHAT -> chat!!
            }
            val fallback = when (level) {
                SettingsScope.ALL_MODELS -> ModelSettings()
                SettingsScope.MODEL -> all
                SettingsScope.CHAT -> ofModel.over(all)
            }
            val effective = own.over(fallback)
            val ready = running as? RunnerState.Ready
            val loaded = ready?.takeIf { it.model.id == model?.id }
            // On the page for all models, compare with what the loaded model gets out of it.
            val wanted = ready?.let {
                val current = if (loaded != null) effective else ModelSettings.fromJson(it.model.settings).over(own)
                loadConfig(current, if (loaded != null) library.projector(model!!) else it.config.projector)
            }
            ModelSettingsState(
                scope = level,
                model = model,
                own = own,
                fallback = fallback,
                set = effective,
                known = loaded?.let { sampling(effective, it.info.recommended) },
                load = loadConfig(effective, null),
                loaded = loaded?.info,
                options = model?.let { library.engineFor(it.fileName)?.options } ?: EngineOption.entries.toSet(),
                needsReload = level != SettingsScope.CHAT && (loaded != null || modelId == null) && ready != null && wanted != ready.config,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        if (modelId != null) scope.launch { library.findThinkingLevels(modelId) }
    }

    val importState: StateFlow<ImportState> = library.importState

    fun change(change: (ModelSettings) -> ModelSettings) {
        val changed = change(state.value?.own ?: return)
        edited.value = changed
        scope.launch {
            saving.withLock {
                val newest = edited.value ?: changed
                when {
                    chatId != null -> chats.setSettings(chatId, newest)
                    modelId != null -> library.setSettings(modelId, newest)
                    else -> settings.setModelSettings(newest)
                }
            }
        }
    }

    fun rename(name: String) {
        if (modelId != null) scope.launch { library.rename(modelId, name) }
    }

    fun addProjector(uri: Uri) {
        viewModelScope.launch { model.first()?.let { library.importProjector(it, uri) } }
    }

    fun removeProjector() {
        scope.launch {
            val current = model.first() ?: return@launch
            // The loaded model still reads from the file.
            val runner = runners.of(current)
            if ((runner.state.value as? RunnerState.Ready)?.model?.id == current.id) runner.unload()
            library.removeProjector(current)
        }
    }

    fun cancelImport() = library.cancelImport()

    fun dismissImportError() = library.dismissImportError()

    fun reload() {
        scope.launch {
            saving.withLock { } // the last change has to be stored first
            val runner = runner.first()
            (runner.state.value as? RunnerState.Ready)?.let { runner.load(it.model) }
        }
    }
}

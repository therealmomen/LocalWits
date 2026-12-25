package com.localmind.app.ui.models

import dagger.hilt.android.qualifiers.ApplicationContext
import android.content.Context
import com.localmind.app.model.memoryInfo
import com.localmind.app.model.largestFittingModel
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.localmind.app.download.DownloadProgress
import com.localmind.app.download.Downloads
import com.localmind.app.model.ImportState
import com.localmind.app.model.MemoryWarning
import com.localmind.app.model.ModelLibrary
import com.localmind.app.model.RunnerState
import com.localmind.app.model.Runners
import com.localmind.data.model.InstalledModel
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ModelsViewModel @Inject constructor(
    private val library: ModelLibrary,
    private val runners: Runners,
    private val downloading: Downloads,
    settings: SettingsRepository,
    @param:ApplicationContext private val context: Context,
) : ViewModel() {
    fun adviceFor(models: List<InstalledModel>) = com.localmind.app.model.adviceFor(models, largestFittingModel(context), memoryInfo(context).totalMem)

    val downloads: StateFlow<List<DownloadProgress>> =
        downloading.all.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val wifiOnly: StateFlow<Boolean> = settings.downloadOnWifiOnly.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** Null until the first read finishes. */
    val models: StateFlow<List<InstalledModel>?> =
        library.models.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    /** By the id of the model; it changes when a model has been loaded for the first time. */
    val preparedBytes: StateFlow<Map<Long, Long>> =
        combine(library.models, runners.local.state.distinctUntilChangedBy { it::class }) { models, _ -> models.associate { it.id to library.preparedBytes(it) } }
            .flowOn(Dispatchers.IO)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    val importState: StateFlow<ImportState> = library.importState
    val phoneState: StateFlow<RunnerState> = runners.local.state
    fun pauseDownload(id: Long) = downloading.pause(id)

    fun resumeDownload(id: Long) = downloading.resume(id)

    fun cancelDownload(id: Long) = downloading.cancel(id)

    fun import(uri: Uri) = library.import(uri)

    fun cancelImport() = library.cancelImport()

    fun dismissImportError() = library.dismissImportError()

    suspend fun memoryWarning(model: InstalledModel): MemoryWarning? = if (runners.isLoaded(model)) null else runners.local.memoryWarning(model)

    fun load(model: InstalledModel) {
        viewModelScope.launch { runners.use(model) }
    }

    fun unload(model: InstalledModel) = runners.local.unload()

    fun delete(model: InstalledModel) {
        if (runners.isLoaded(model)) unload(model)
        viewModelScope.launch { library.delete(model) }
    }
}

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
import com.localmind.app.remote.RemoteInfo
import com.localmind.app.remote.RemoteModel
import com.localmind.app.remote.isRemote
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

    /** With "Local only" there are no services. */
    val localOnly: StateFlow<Boolean> = settings.options.map { it.privacy.localOnly }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Null until the first read finishes. */
    val models: StateFlow<List<InstalledModel>?> =
        combine(library.models, localOnly) { models, localOnly -> models.filter { !localOnly || !it.isRemote } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    /** By the id of the model; it changes when a model has been loaded for the first time. */
    val preparedBytes: StateFlow<Map<Long, Long>> =
        combine(library.models, runners.local.state.distinctUntilChangedBy { it::class }) { models, _ -> models.associate { it.id to library.preparedBytes(it) } }
            .flowOn(Dispatchers.IO)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    /** What is known about the models of services, by their ids. */
    val remotes: StateFlow<Map<Long, RemoteModel>?> = library.models.map { all -> all.mapNotNull { model -> library.remote(model)?.let { model.id to it } }.toMap() }
        .onEach { library.shareKeys(it.values) }
        .flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val importState: StateFlow<ImportState> = library.importState
    val phoneState: StateFlow<RunnerState> = runners.local.state
    val serviceState: StateFlow<RunnerState> = runners.cloud.state

    /** Whether the model that answers belongs to a service. */
    val asksService: StateFlow<Boolean> = runners.current.map { it.cloud }.stateIn(viewModelScope, SharingStarted.Eagerly, runners.current.value.cloud)

    fun pauseDownload(id: Long) = downloading.pause(id)

    fun resumeDownload(id: Long) = downloading.resume(id)

    fun cancelDownload(id: Long) = downloading.cancel(id)

    fun import(uri: Uri) = library.import(uri)

    fun addRemote(url: String, models: List<RemoteInfo>, key: String) {
        viewModelScope.launch { models.forEach { library.addRemote(url, it, key) } }
    }

    fun hasRemoteKey(url: String) = library.hasRemoteKey(url)

    suspend fun remoteModels(url: String, key: String) = library.remoteModels(url, key)

    fun cancelImport() = library.cancelImport()

    fun dismissImportError() = library.dismissImportError()

    suspend fun memoryWarning(model: InstalledModel): MemoryWarning? = if (runners.isLoaded(model)) null else runners.of(model).memoryWarning(model)

    fun load(model: InstalledModel) {
        viewModelScope.launch { runners.use(model) }
    }

    fun unload(model: InstalledModel) = runners.of(model).unload()

    fun delete(model: InstalledModel) {
        if (runners.isLoaded(model)) unload(model)
        viewModelScope.launch { library.delete(model) }
    }
}

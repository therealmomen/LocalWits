package com.localmind.app.ui.catalog

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.localmind.app.catalog.ModelCatalog
import com.localmind.app.catalog.TechnicalFacts
import com.localmind.app.download.DownloadProgress
import com.localmind.app.download.Downloads
import com.localmind.app.model.ModelLibrary
import com.localmind.app.model.largestFittingModel
import com.localmind.app.problems.Problems
import com.localmind.data.hub.HubAccount
import com.localmind.data.hub.HubDetails
import com.localmind.data.hub.HubException
import com.localmind.data.hub.HubFile
import com.localmind.data.hub.HubFilter
import com.localmind.data.hub.HubModel
import com.localmind.data.hub.HuggingFace
import com.localmind.data.hub.ModelFormat
import com.localmind.data.model.Benchmark
import com.localmind.data.model.BenchmarkDao
import com.localmind.data.model.InstalledModel
import com.localmind.data.settings.ModelSettings
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

data class CatalogRow(val model: HubModel, val details: HubDetails)

enum class CatalogError { OFFLINE, BUSY }

data class CatalogState(
    /** Null until the list has arrived. */
    val rows: List<CatalogRow>? = null,
    /** Whether there may be more matches further down. */
    val more: Boolean = false,
    val licences: List<String> = emptyList(),
)

@HiltViewModel
class CatalogViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val catalog: ModelCatalog,
    private val downloads: Downloads,
    private val settings: SettingsRepository,
    private val hub: HuggingFace,
    private val account: HubAccount,
    library: ModelLibrary,
    benchmarks: BenchmarkDao,
) : ViewModel() {
    val largestFitting = largestFittingModel(context)

    private val _filter = MutableStateFlow(HubFilter())
    private val _error = MutableStateFlow<CatalogError?>(null)
    private val wanted = MutableStateFlow(PAGE)
    private val attempt = MutableStateFlow(0)

    val filter: StateFlow<HubFilter> = _filter.asStateFlow()
    val error: StateFlow<CatalogError?> = _error.asStateFlow()

    /** What was found on Hugging Face for a filter. LiteRT models need no search, their list is here already. */
    private val found = MutableStateFlow<GgufResults?>(null)

    val loggedIn: StateFlow<Boolean> = account.user.map { it != null }
        .stateIn(viewModelScope, SharingStarted.Eagerly, account.user.value != null)

    private val candidates = combine(catalog.models, _filter, found) { models, filter, found ->
        if (filter.format == ModelFormat.LITERT) models?.let(filter::candidates) else found?.takeIf { it.filter == filter.search }?.models?.filter(filter::mayAccept)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val state: StateFlow<CatalogState> = combine(candidates, catalog.details, _filter, catalog.models, found) { candidates, details, filter, models, found ->
        if (candidates == null) return@combine CatalogState()
        // Only as far as every model is known, so that nothing is squeezed in above what is on the screen.
        val known = candidates.takeWhile { catalog.key(it) in details }
        CatalogState(
            rows = known.map { CatalogRow(it, details.getValue(catalog.key(it))) }.filter { filter.accepts(it.details, largestFitting, it.model) },
            more = known.size < candidates.size || (filter.format == ModelFormat.GGUF && found?.searches?.isNotEmpty() == true),
            licences = models.orEmpty().mapNotNull { it.licence }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key },
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CatalogState())

    /** Models that were tried on a real phone, for a start. */
    val starters: StateFlow<List<CatalogRow>> = combine(catalog.models, catalog.details) { models, details ->
        STARTERS.mapNotNull { id -> models?.find { it.id == id }?.let { model -> details[catalog.key(model)]?.let { CatalogRow(model, it) } } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** By [com.localmind.data.model.Download.source]. */
    val downloading: StateFlow<Map<String, DownloadProgress>> = downloads.all
        .map { all -> all.associateBy { it.download.source } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** By their source. */
    val installedModels: StateFlow<Map<String, InstalledModel>> = library.models
        .map { models -> models.filter { it.source != null }.associateBy { it.source!! } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** The settings for models that have none of their own. */
    val commonSettings: StateFlow<ModelSettings> = settings.modelSettings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ModelSettings())

    /** The newest result of each model. */
    val benchmarks: StateFlow<Map<Long, Benchmark>> = benchmarks.observeAll()
        .map { all -> all.groupBy { it.modelId }.mapValues { (_, results) -> results.maxBy { it.startedAt } } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val installed: StateFlow<Set<String>> = library.models
        .map { models -> models.mapNotNullTo(HashSet()) { it.source } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val wifiOnly: StateFlow<Boolean> = settings.downloadOnWifiOnly.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    init {
        viewModelScope.launch { load { catalog.refresh() } }
        viewModelScope.launch {
            combine(catalog.models, _filter, wanted, attempt, account.user) { models, filter, wanted, _, _ -> Triple(models, filter, wanted) }
                .collectLatest { (models, filter, wanted) ->
                    if (filter.format == ModelFormat.GGUF) {
                        delay(TYPING_MILLIS) // no search for every letter
                        load { searchGguf(filter, wanted) }
                    } else if (models != null) {
                        load { lookCloser(filter, filter.candidates(models), wanted) }
                    }
                }
        }
    }

    fun setFilter(filter: HubFilter) {
        wanted.value = PAGE
        _filter.value = filter
    }

    /** The end of the list has come into sight. */
    fun loadMore() {
        val shown = state.value.rows?.size ?: return
        wanted.update { maxOf(it, shown + PAGE) }
    }

    fun refresh() {
        viewModelScope.launch {
            load { catalog.refresh(force = true) }
            attempt.update { it + 1 }
        }
    }

    /** The user looks at this model. */
    fun open(model: HubModel) {
        viewModelScope.launch { load { catalog.checkFiles(model) } }
    }

    /** Throws an [IOException] when the file cannot be read. */
    suspend fun technicalFacts(model: HubModel, file: HubFile): TechnicalFacts? = catalog.technicalFacts(model, file)

    fun download(model: HubModel, file: HubFile, projector: HubFile?) = downloads.start(model, file, projector)

    fun pause(id: Long) = downloads.pause(id)

    fun resume(id: Long) = downloads.resume(id)

    fun cancel(id: Long) = downloads.cancel(id)

    fun setWifiOnly(enabled: Boolean) = downloads.setWifiOnly(enabled)

    /** Looks at one model after the other, until [wanted] of them match. */
    private suspend fun lookCloser(filter: HubFilter, candidates: List<HubModel>, wanted: Int): Int {
        var matches = 0
        try {
            if (filter == HubFilter()) lookAt(candidates.filter { it.id in STARTERS })
            for (group in candidates.chunked(AT_ONCE)) {
                lookAt(group, filter.minContext != null)
                val details = catalog.details.value
                matches += group.count { model -> details[catalog.key(model)]?.let { filter.accepts(it, largestFitting, model) } == true }
                if (matches >= wanted) break
            }
        } finally {
            viewModelScope.launch { catalog.saveDetails() }
        }
        return matches
    }

    /** Asks for one page after the other, until [wanted] models match. */
    private suspend fun searchGguf(filter: HubFilter, wanted: Int) {
        var results = found.value?.takeIf { it.filter == filter.search } ?: GgufResults(
            filter.search, emptyList(),
            // Hugging Face finds only models with all words, so each word for the same thing is a search of its own.
            if (filter.uncensored) listOf(Search("uncensored"), Search("abliterated"), Search("heretic")) else listOf(Search(null)),
        )
        for (page in 0..MAX_PAGES) {
            if (lookCloser(filter, results.models.filter(filter::mayAccept), wanted) >= wanted || results.searches.isEmpty() || page == MAX_PAGES) break
            val pages = results.searches.map { it to hub.searchGguf(filter, it.word, it.next) }
            val known = results.models.mapTo(HashSet()) { it.id }
            // Only the order comes from here; what does not chat is left out.
            val order = HubFilter(ModelFormat.GGUF, sort = filter.sort)
            val new = order.candidates(pages.flatMap { it.second.models }.distinctBy { it.id }.filter { it.id !in known })
            results = GgufResults(filter.search, results.models + new, pages.mapNotNull { (search, page) -> page.next?.let { search.copy(next = it) } })
            found.value = results
        }
    }

    private data class Search(val word: String?, val next: String? = null)

    /** [searches] can still bring more. */
    private data class GgufResults(val filter: HubFilter, val models: List<HubModel>, val searches: List<Search>)

    private suspend fun lookAt(models: List<HubModel>, withContext: Boolean = false) = coroutineScope {
        models.map { async { catalog.loadDetails(it, withContext) } }.awaitAll()
    }

    private suspend fun load(work: suspend () -> Unit) {
        try {
            work()
            _error.value = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: HubException) {
            currentCoroutineContext().ensureActive()
            Problems.add("Catalog", e.message.orEmpty(), e)
            _error.value = CatalogError.BUSY
        } catch (e: IOException) {
            // Another choice breaks off a running search. That is no problem of the network.
            currentCoroutineContext().ensureActive()
            Problems.add("Catalog", e.message ?: e.javaClass.simpleName, e)
            _error.value = CatalogError.OFFLINE
        }
    }

    private companion object {
        const val PAGE = 15
        const val TYPING_MILLIS = 700L
        const val MAX_PAGES = 5
        const val AT_ONCE = 6
        val STARTERS = listOf("litert-community/gemma-4-E2B-it-litert-lm", "litert-community/Qwen3-0.6B")
    }
}

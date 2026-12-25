package com.localmind.app.search

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import com.localmind.app.R
import com.localmind.app.di.AppScope
import com.localmind.app.download.CannotResumeException
import com.localmind.app.download.Fetcher
import com.localmind.app.download.PartFile
import com.localmind.app.download.sha256
import com.localmind.app.model.Heat
import com.localmind.app.model.ModelLibrary
import com.localmind.app.model.Runners
import com.localmind.app.model.formatBytes
import com.localmind.app.problems.Problems
import com.localmind.data.hub.HuggingFace
import com.localmind.data.search.MeaningSearch
import com.localmind.data.search.SearchDao
import com.localmind.data.search.TextRef
import com.localmind.data.search.pieces
import com.localmind.data.settings.SettingsRepository
import com.localmind.engine.EngineException
import com.localmind.engine.llamacpp.LlamaEmbedder
import com.localmind.vectors.VectorException
import com.localmind.vectors.VectorIndex
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** What the user sees of the search by meaning. */
sealed interface SearchModelState {
    /** [arrived] bytes are here from an earlier attempt. */
    data class Missing(val arrived: Long = 0, val error: String? = null) : SearchModelState
    data class Downloading(val bytes: Long) : SearchModelState
    data object Checking : SearchModelState
    /** [done] of [total] texts can be found. */
    data class Ready(val done: Int = 0, val total: Int = 0) : SearchModelState
}

/**
 * Finds texts by their meaning: a small model turns each into a vector, and sqlite-vec finds the nearest ones. New texts
 * are read only while no model writes and the phone is cool, so that nothing gets slower.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class SearchModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:AppScope private val scope: CoroutineScope,
    private val settings: SettingsRepository,
    private val dao: SearchDao,
    private val hub: HuggingFace,
    private val runners: Runners,
    private val heat: Heat,
) : MeaningSearch {
    private val folder = File(context.noBackupFilesDir, "search")
    private val file = File(folder, "model.gguf")
    private val part = File(folder, "download/model.gguf")
    private val indexFile = File(folder, "vectors.db")

    private val embedder = LlamaEmbedder(context)
    private var index: VectorIndex? = null // guarded by using
    private val using = Mutex()
    private var download: Job? = null
    private var unloading: Job? = null

    private val _state = MutableStateFlow<SearchModelState>(SearchModelState.Missing())
    val state: StateFlow<SearchModelState> = _state.asStateFlow()

    /** Keeps the index up to date for as long as the app lives. */
    fun start() {
        scope.launch(Dispatchers.IO) {
            showFile()
            val ready = state.map { it is SearchModelState.Ready }.distinctUntilChanged()
            combine(settings.options.map { it.search.meaning }.distinctUntilChanged(), ready, ::Pair).collectLatest { (wanted, ready) ->
                // Without this, the vectors of chats that are deleted later would stay.
                if (!wanted) return@collectLatest clear()
                if (ready) dao.observeChanges().collectLatest {
                    delay(PAUSE_MILLIS)
                    update()
                }
            }
        }
    }

    private fun showFile(error: String? = null) {
        _state.value = if (file.exists()) SearchModelState.Ready() else SearchModelState.Missing(PartFile.arrived(part), error)
    }

    private suspend fun update() {
        try {
            val texts = (dao.passageSizes().map { source(TextRef.Kind.PASSAGE, it.id) to it.length } + dao.messageSizes().map { source(TextRef.Kind.MESSAGE, it.id) to it.length })
                .filter { it.second >= LEAST_CHARS }.toMap()
            val known = index { it.sources() }
            index { index -> (known.keys - texts.keys).forEach { index.replace(it, 0, emptyList()) } }
            val missing = texts.filter { (source, length) -> known[source] != length }
            var done = texts.size - missing.size
            _state.value = SearchModelState.Ready(done, texts.size)
            for ((source, length) in missing) {
                waitForQuiet()
                val text = (if (source.kind == TextRef.Kind.PASSAGE.ordinal) dao.passageText(source.id) else dao.messageText(source.id)) ?: continue
                val vectors = pieces(text).map { embed(it) }
                index { it.replace(source, length, vectors) }
                _state.value = SearchModelState.Ready(++done, texts.size)
            }
        } catch (e: EngineException) {
            Problems.add("Search by meaning", e.message.orEmpty(), e)
        } catch (e: VectorException) {
            Problems.add("Search by meaning", e.message.orEmpty(), e)
        }
    }

    private suspend fun waitForQuiet() {
        while (runners.all.any { it.busy.value } || heat.status.value >= Heat.HOT) delay(1_000)
    }

    override suspend fun find(question: String, count: Int): List<MeaningSearch.Near> {
        if (state.value !is SearchModelState.Ready || question.isBlank()) return emptyList()
        return try {
            val wanted = embed(question)
            val near = index { it.nearest(wanted, count) }
            val best = near.firstOrNull()?.similarity ?: 0f
            near.filter { it.similarity >= maxOf(LEAST_SIMILARITY, best - MOST_BELOW_BEST) }
                .map { MeaningSearch.Near(TextRef(TextRef.Kind.entries[it.source.kind], it.source.id), it.piece) }
        } catch (e: EngineException) {
            Problems.add("Search by meaning", e.message.orEmpty(), e)
            emptyList()
        } catch (e: VectorException) {
            Problems.add("Search by meaning", e.message.orEmpty(), e)
            emptyList()
        }
    }

    override suspend fun vector(text: String): FloatArray? {
        if (state.value !is SearchModelState.Ready || text.isBlank() || !settings.options.first().search.meaning) return null
        return try {
            embed(text)
        } catch (e: EngineException) {
            Problems.add("Search by meaning", e.message.orEmpty(), e)
            null
        }
    }

    /** The model stays in the memory for a moment, because the next text or question is often near. */
    private suspend fun embed(text: String): FloatArray = using.withLock {
        embedder.load(file)
        unloading?.cancel()
        unloading = scope.launch {
            delay(UNLOAD_AFTER_MILLIS)
            using.withLock { embedder.unload() }
        }
        checkNotNull(embedder.embed(text))
    }

    private suspend fun <T> index(work: (VectorIndex) -> T): T = withContext(Dispatchers.IO) {
        using.withLock { work(index ?: VectorIndex(indexFile, SIZE).also { index = it }) }
    }

    private suspend fun clear() = using.withLock {
        index?.close()
        index = null
        VectorIndex.delete(indexFile)
        embedder.unload()
    }

    fun download() {
        if (download?.isActive == true) return
        _state.value = SearchModelState.Downloading(PartFile.arrived(part))
        download = scope.launch(Dispatchers.IO) {
            var error: String? = null
            try {
                fetch()
            } catch (e: CannotResumeException) {
                PartFile.delete(part)
                error = e.message
            } catch (e: IOException) {
                error = e.message
            } finally {
                showFile(error)
            }
            error?.let { Problems.add("Download of the search model", it) }
        }
    }

    /** What has arrived is kept. */
    fun pause() {
        download?.cancel()
    }

    private suspend fun fetch() {
        val metered = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
        if (metered && settings.downloadOnWifiOnly.first()) throw IOException(context.getString(R.string.search_model_wifi))
        part.parentFile?.mkdirs()
        val missing = BYTES - PartFile.arrived(part)
        if (missing + ModelLibrary.SPARE_BYTES > folder.usableSpace) throw IOException(context.getString(R.string.import_no_space, formatBytes(context, missing)))
        val source = hub.file(REPO, REVISION, PATH)
        val connections = settings.options.first().downloadConnections.coerceIn(1, 8)
        if (missing > 0) coroutineScope {
            PartFile.open(part, BYTES).use { target ->
                val reporter = launch {
                    while (true) {
                        _state.value = SearchModelState.Downloading(target.bytes)
                        delay(500)
                    }
                }
                try {
                    Fetcher(target, connections, source::open).run()
                } finally {
                    reporter.cancel()
                }
                target.finish()
            }
        }
        _state.value = SearchModelState.Checking
        if (sha256(part) != SHA256) {
            PartFile.delete(part)
            throw IOException(context.getString(R.string.download_damaged))
        }
        take(part)
    }

    /** Takes a copy of the model that the user has as a file, for example from a computer. */
    fun import(uri: Uri) {
        if (download?.isActive == true) return
        _state.value = SearchModelState.Checking
        download = scope.launch(Dispatchers.IO) {
            var error: String? = null
            val copy = File(folder, "import.gguf")
            try {
                folder.mkdirs()
                context.contentResolver.openInputStream(uri)?.use { input -> copy.outputStream().use { input.copyTo(it) } }
                // Vectors of another model would not fit to these.
                if (copy.length() != BYTES || sha256(copy) != SHA256) throw IOException(context.getString(R.string.search_model_wrong, PATH))
                take(copy)
            } catch (e: IOException) {
                error = e.message
            } catch (e: SecurityException) {
                error = e.message
            } finally {
                copy.delete()
                showFile(error)
            }
        }
    }

    private fun take(from: File) {
        if (!from.renameTo(file)) throw IOException(context.getString(R.string.download_damaged))
        part.parentFile?.deleteRecursively()
    }

    /** Frees the storage. */
    fun delete() {
        scope.launch(Dispatchers.IO) {
            download?.cancel()
            download?.join()
            settings.changeOptions { it.copy(search = it.search.copy(meaning = false)) }
            clear()
            file.delete()
            part.parentFile?.deleteRecursively()
            showFile()
        }
    }

    private fun source(kind: TextRef.Kind, id: Long) = VectorIndex.Source(kind.ordinal, id)

    companion object {
        /** IBM's Granite Embedding 107M Multilingual (Apache 2.0), for 12 languages, with Arabic and English among them. */
        private const val REPO = "bartowski/granite-embedding-107m-multilingual-GGUF"
        private const val REVISION = "52fed1c818636b7cb8c4e4e3ae73189efeb78081"
        const val PATH = "granite-embedding-107m-multilingual-Q8_0.gguf"
        private const val SHA256 = "15691dfe830257f569a1e3521977351d16eac18e48e414908dc98ed9b8455e07"
        const val BYTES = 121_020_096L

        /** Numbers in a vector of this model. */
        private const val SIZE = 384

        /** Measured with this model: what answers a question is above 0.57, and other texts are mostly below that. */
        private const val LEAST_SIMILARITY = 0.55f
        private const val MOST_BELOW_BEST = 0.08f

        /** To this model, a text of one or two words is similar to everything. */
        private const val LEAST_CHARS = 25
        private const val PAUSE_MILLIS = 3_000L
        private const val UNLOAD_AFTER_MILLIS = 60_000L
    }
}

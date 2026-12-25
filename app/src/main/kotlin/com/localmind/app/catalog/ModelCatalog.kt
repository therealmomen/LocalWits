package com.localmind.app.catalog

import android.content.Context
import com.localmind.data.hub.FileFacts
import com.localmind.data.hub.GgufHead
import com.localmind.data.hub.HubAccount
import com.localmind.data.hub.HubDetails
import com.localmind.data.hub.HubException
import com.localmind.data.hub.HubFile
import com.localmind.data.hub.HubModel
import com.localmind.data.hub.HuggingFace
import com.localmind.data.hub.ModelFormat
import com.localmind.engine.litert.ModelHeader
import com.localmind.engine.litert.NotAModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class TechnicalFacts(
    val architecture: String?,
    /** 0 when the file does not say. */
    val contextLength: Int,
    /** 0 when the file does not say. */
    val contextBytesPerToken: Long,
    val chatTemplate: String?,
)

/** The models on Hugging Face that LiteRT-LM runs. What was read once is kept, so the list also opens offline. */
@Singleton
class ModelCatalog @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val hub: HuggingFace,
    private val account: HubAccount,
) {
    private val listFile = File(context.cacheDir, "catalog-models.json")
    private val detailsFile = File(context.cacheDir, "catalog-details.json")
    private val saving = Mutex()
    private val refreshing = Mutex()
    private val technical = ConcurrentHashMap<String, TechnicalFacts>()
    private val _models = MutableStateFlow<List<HubModel>?>(null)
    private val _details = MutableStateFlow<Map<String, HubDetails>>(emptyMap())

    /** Null until the first list has arrived. */
    val models: StateFlow<List<HubModel>?> = _models.asStateFlow()

    /** By [key]. */
    val details: StateFlow<Map<String, HubDetails>> = _details.asStateFlow()

    fun key(model: HubModel) = "${model.id}@${model.sha}"

    /** Reads the list again when it is old, or when [force] is set. Throws an [IOException] when that fails. */
    suspend fun refresh(force: Boolean = false) = withContext(Dispatchers.IO) {
        refreshing.withLock {
            if (_models.value == null) {
                // An older version may have kept files that are now known to be no models.
                _details.value = stored<Map<String, HubDetails>>(detailsFile).orEmpty().mapValues { (_, details) ->
                    if (details.gguf) details.copy(files = details.files.filter { HuggingFace.isGguf(it.path) }) else details
                }
                _models.value = stored<List<HubModel>>(listFile)
            }
            val fresh = System.currentTimeMillis() - listFile.lastModified() < MAX_AGE
            if (_models.value != null && fresh && !force) return@withLock
            val models = hub.models()
            _models.value = models
            // What belongs to older versions of the models is of no use any more.
            val current = models.mapTo(HashSet(), ::key)
            _details.update { all -> all.filter { (key, details) -> key in current || (details.gguf && all.size < MAX_DETAILS) } }
            store(listFile, models)
        }
    }

    /** Looks at the files of a model. Throws an [IOException] when that fails. */
    suspend fun loadDetails(model: HubModel, withContext: Boolean = false) {
        val known = _details.value[key(model)]
        if (known != null) {
            // Older versions did not keep the length of the context. Only that is read again, and only when it matters.
            if (!withContext || known.gguf || known.facts?.chats != true || known.facts?.contextLength != null) return
            val facts = known.files.firstOrNull()?.let { facts(model, it.path) } ?: return
            _details.update { it + (key(model) to known.copy(facts = facts)) }
            return
        }
        val details = try {
            val found = hub.files(model)
            if (model.format == ModelFormat.GGUF) {
                found.copy(facts = model.facts?.copy(sees = found.projectors.isNotEmpty()), gguf = true)
            } else {
                found.copy(facts = found.files.firstOrNull()?.let { facts(model, it.path) })
            }
        } catch (e: HubException) {
            if (e.status !in GONE) throw e
            HubDetails(emptyList())
        }
        _details.update { it + (key(model) to details) }
    }

    /** With another account, other files can be read. */
    fun accountChanged() = _details.update { all -> all.filterValues { it.facts != null } }

    /** Looks at the other files too, and leaves out those that do not run here. Throws an [IOException] when that fails. */
    suspend fun checkFiles(model: HubModel) {
        val details = _details.value[key(model)] ?: return
        if (details.complete) return
        val usable = if (details.facts == null || details.files.size == 1) details.files else coroutineScope {
            details.files.map { file -> async { file.takeIf { facts(model, file.path)?.chats != false } } }.awaitAll().filterNotNull()
        }
        _details.update { it + (key(model) to details.copy(files = usable, complete = true)) }
        saveDetails()
    }

    suspend fun saveDetails() = withContext(Dispatchers.IO) { saving.withLock { store(detailsFile, _details.value) } }

    private suspend fun facts(model: HubModel, path: String): FileFacts? {
        if (model.needsLogin && account.token == null) return null
        val header = try {
            readHeader(model.id, model.sha, path)
        } catch (_: NotAModel) {
            return FileFacts(chats = false)
        } catch (e: HubException) {
            if (e.status in GONE) return null else throw e
        }
        return FileFacts(
            chats = header.writesText && !header.needsAiChip && !header.madeForBrowsers,
            sees = header.senses.vision,
            hears = header.senses.audio,
            thinks = header.thinkingLevels.isNotEmpty(),
            usesTools = header.supportsTools,
            runsOnGpu = !header.cpuOnly,
            speculativeDecoding = header.hasDrafter,
            contextLength = header.contextLength,
        )
    }

    /** What the beginning of a file tells, some kilobytes. Null when it says nothing. Throws an [IOException] when it cannot be read. */
    suspend fun technicalFacts(model: HubModel, file: HubFile): TechnicalFacts? {
        // The files of a GGUF model differ only in how they are compressed.
        val key = if (model.format == ModelFormat.GGUF) key(model) else "${key(model)}/${file.path}"
        technical[key]?.let { return it }
        val facts = if (model.format == ModelFormat.GGUF) {
            GgufHead.parse(hub.head(model.id, model.sha, file.path, GgufHead.BYTES))
                ?.let { TechnicalFacts(it.architecture, it.contextLength, it.contextBytesPerToken, model.chatTemplate) }
        } else {
            try {
                readHeader(model.id, model.sha, file.path).let { TechnicalFacts(it.architecture, it.contextLength, 0, it.template) }
            } catch (_: NotAModel) {
                null
            }
        }
        return facts?.also { technical[key] = it }
    }

    /** Reads what a file says about itself, without downloading all of it. */
    suspend fun readHeader(repo: String, revision: String, path: String): ModelHeader {
        var bytes = hub.head(repo, revision, path, ModelHeader.USUAL_BYTES)
        while (true) {
            var wanted = 0
            try {
                return ModelHeader.parse(path) { size ->
                    if (size > bytes.size) {
                        wanted = size
                        throw EOFException()
                    }
                    bytes.copyOf(size)
                }
            } catch (e: NotAModel) {
                if (wanted == 0) throw e
            }
            val more = hub.head(repo, revision, path, wanted)
            if (more.size < wanted) throw NotAModel()
            bytes = more
        }
    }

    private inline fun <reified T> stored(file: File): T? = try {
        json.decodeFromString<T>(file.readText())
    } catch (_: IOException) {
        null
    } catch (_: SerializationException) {
        null
    }

    private inline fun <reified T> store(file: File, value: T) {
        val part = File(file.path + ".part")
        try {
            part.writeText(json.encodeToString(value))
            part.renameTo(file)
        } catch (_: IOException) {
            part.delete() // It is only a cache.
        }
    }

    private companion object {
        const val MAX_DETAILS = 3000
        const val MAX_AGE = 12 * 60 * 60 * 1000L
        val json = Json { ignoreUnknownKeys = true }

        /** No access, or no such file. Asking again would not help. */
        val GONE = setOf(401, 403, 404, 410, 451)
    }
}

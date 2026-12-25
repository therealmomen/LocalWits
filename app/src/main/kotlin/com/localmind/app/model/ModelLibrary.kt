package com.localmind.app.model

import com.localmind.app.privacy.LOCAL_ONLY
import com.localmind.app.remote.isRemote
import com.localmind.app.problems.Problems
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import com.localmind.app.R
import com.localmind.app.di.AppScope
import com.localmind.app.remote.RemoteEngine
import com.localmind.app.remote.RemoteInfo
import com.localmind.app.remote.RemoteModel
import com.localmind.data.SecretStore
import com.localmind.data.model.Download
import com.localmind.data.model.InstalledModel
import com.localmind.data.model.ModelDao
import com.localmind.data.settings.ModelSettings
import com.localmind.data.settings.SettingsRepository
import com.localmind.engine.Engine
import com.localmind.engine.EngineException
import com.localmind.engine.ModelMetadata
import com.localmind.engine.ThinkingLevel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ImportState {
    data object Idle : ImportState

    /** [progress] is null when the size of the file is not known. */
    data class Copying(val name: String, val progress: Float?) : ImportState
    data class Failed(val message: String) : ImportState
}

/** [path] is null for the storage inside the app. */
data class StoragePlace(val path: String?, val freeBytes: Long)

/** The model files in the app's storage. */
@Singleton
class ModelLibrary @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:AppScope private val scope: CoroutineScope,
    private val dao: ModelDao,
    private val engines: List<@JvmSuppressWildcards Engine>,
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
) {
    private val ownFolder = File(context.filesDir, "models")
    private val _importState = MutableStateFlow<ImportState>(ImportState.Idle)
    private var importJob: Job? = null

    val models: Flow<List<InstalledModel>> = dao.observeAll()
    val importState: StateFlow<ImportState> = _importState.asStateFlow()

    fun file(model: InstalledModel) = File(folderOf(model), model.fileName)

    fun projector(model: InstalledModel): File? = model.projectorFile?.let { File(folderOf(model), it) }

    /** The description of a model of a service. */
    fun remote(model: InstalledModel): RemoteModel? = if (model.isRemote) RemoteModel.read(file(model)) else null

    /** What the engine has stored for this model besides the file itself. */
    fun preparedBytes(model: InstalledModel): Long = engineFor(model.fileName)?.preparedBytes(file(model)) ?: 0

    private fun folderOf(model: InstalledModel): File = model.folder?.let(::File) ?: ownFolder

    /** The storage inside the app, and memory cards that are in the phone. */
    fun places(): List<StoragePlace> = buildList {
        add(StoragePlace(null, context.filesDir.usableSpace))
        for (dir in context.getExternalFilesDirs(null)) {
            if (dir != null && Environment.isExternalStorageRemovable(dir)) add(StoragePlace(File(dir, "models").path, dir.usableSpace))
        }
    }

    /** Where new models go: the chosen place, or the storage inside the app while the card is not there. */
    private suspend fun newFolder(): String? = settings.modelFolder.first()?.takeIf { chosen -> places().any { it.path == chosen } }

    suspend fun rename(id: Long, name: String) = dao.setName(id, name)

    fun observe(id: Long): Flow<InstalledModel?> = dao.observe(id)

    suspend fun find(id: Long): InstalledModel? = dao.byId(id)

    suspend fun setSettings(id: Long, settings: ModelSettings) =
        dao.setSettings(id, settings.takeIf { it != ModelSettings() }?.toJson())

    suspend fun setThinkingLevels(id: Long, levels: List<ThinkingLevel>) = dao.setThinkingLevels(id, levels)

    /** Finds out how much a model can think, if it was imported before the app looked for that. */
    suspend fun findThinkingLevels(id: Long) {
        val model = dao.byId(id)?.takeIf { it.thinkingLevels == null } ?: return
        try {
            engineFor(model.fileName)?.readMetadata(file(model))?.thinkingLevels?.let { dao.setThinkingLevels(id, it) }
        } catch (_: EngineException) {
            // Loading the model will show what is wrong with it.
        }
    }

    fun engineFor(fileName: String): Engine? {
        val extension = fileName.substringAfterLast('.', "").lowercase()
        return engines.find { extension in it.extensions }
    }

    /** Copies a model the user picked into the app's storage. */
    fun import(uri: Uri) = startImport { addModel(uri) }

    /** Adds a model on another computer. */
    suspend fun addRemote(url: String, model: RemoteInfo, key: String) = withContext(Dispatchers.IO) {
        val (sees, contextSize) = model.sees to (model.contextSize ?: DEFAULT_REMOTE_CONTEXT)
        val remote = RemoteModel(UUID.randomUUID().toString(), url, model.id, contextSize, sees, model.tools, RemoteModel.sharedKey(url), model.promptPrice, model.replyPrice)
        if (key.isNotEmpty()) secrets[remote.secret] = key // or else the one that is there already
        val file = unusedFile(ownFolder.apply { mkdirs() }, "${model.id.replace('/', '_').replace(':', '_')}.${RemoteModel.EXTENSION}")
        file.writeText(remote.toJson())
        dao.insert(
            InstalledModel(
                name = model.id.substringAfterLast('/'), fileName = file.name, sizeBytes = file.length(), architecture = "remote", quantization = "", parameters = 0,
                contextLength = contextSize, contextBytesPerToken = 0, hasChatTemplate = true, supportsTools = model.tools, sees = sees,
                thinkingLevels = emptyList(), addedAt = System.currentTimeMillis(),
            ),
        )
    }

    /** Models of older versions have a key of their own. With this, more models of the same service can use it. */
    fun shareKeys(models: Collection<RemoteModel>) {
        for (model in models.filter { it.sharedKey == null && !hasRemoteKey(it.url) }) secrets[model.secret]?.let { secrets[RemoteModel.sharedKey(model.url)] = it }
    }

    fun hasRemoteKey(url: String) = RemoteModel.sharedKey(url) in secrets.names.value

    /** The models of a server. Without a [key], the stored one is used. Throws an [IOException]. */
    suspend fun remoteModels(url: String, key: String): List<RemoteInfo> {
        if (settings.options.first().privacy.localOnly) throw IOException(LOCAL_ONLY)
        return RemoteEngine.models(url, key.ifEmpty { secrets[RemoteModel.sharedKey(url)] })
    }

    /** Copies the vision or audio part of [model] into the app's storage. */
    fun importProjector(model: InstalledModel, uri: Uri) = startImport { addProjector(model, uri) }

    suspend fun removeProjector(model: InstalledModel) = withContext(Dispatchers.IO) {
        projector(model)?.delete()
        dao.update(checkNotNull(dao.byId(model.id)).copy(projectorFile = null, projectorBytes = 0, sees = false, hears = false))
    }

    private fun startImport(work: suspend () -> Unit) {
        if (importJob?.isActive == true) return
        importJob = scope.launch(Dispatchers.IO) {
            _importState.value = try {
                work()
                ImportState.Idle
            } catch (e: EngineException) {
                Problems.add("Import", e.message.orEmpty(), e)
                ImportState.Failed(e.message.orEmpty())
            } catch (e: IOException) {
                Problems.add("Import", e.message.orEmpty(), e)
                ImportState.Failed(context.getString(R.string.import_failed, e.localizedMessage.orEmpty()))
            } catch (e: SecurityException) {
                Problems.add("Import", e.message.orEmpty(), e)
                ImportState.Failed(context.getString(R.string.import_failed, e.localizedMessage.orEmpty()))
            }
        }.also { job ->
            job.invokeOnCompletion { if (job.isCancelled) _importState.value = ImportState.Idle }
        }
    }

    fun cancelImport() {
        importJob?.cancel()
    }

    fun dismissImportError() {
        _importState.update { if (it is ImportState.Failed) ImportState.Idle else it }
    }

    suspend fun delete(model: InstalledModel) = withContext(Dispatchers.IO) {
        engineFor(model.fileName)?.forget(file(model))
        file(model).delete()
        projector(model)?.delete()
        dao.delete(model.id)
    }

    private suspend fun addModel(uri: Uri) = withCopy(uri) { name, part ->
        insert(part, name, engineOf(name).readMetadata(part), modelName = null, source = null)
    }

    /** Takes over a file that was downloaded into the app's storage. */
    suspend fun addDownload(part: File, download: Download): Long = withContext(Dispatchers.IO) {
        val name = download.path.substringAfterLast('/')
        insert(part, name, engineOf(name).readMetadata(part), download.name, download.source)
    }

    suspend fun addDownloadedProjector(part: File, download: Download) = withContext(Dispatchers.IO) {
        val model = dao.byId(checkNotNull(download.modelId)) ?: return@withContext // deleted in the meantime
        attachProjector(model, part, download.path.substringAfterLast('/'))
    }

    private suspend fun insert(part: File, name: String, metadata: ModelMetadata, modelName: String?, source: String?): Long {
        val folder = newFolder()
        val file = moveIntoPlace(part, folder?.let(::File) ?: ownFolder, name)
        return dao.insert(
            InstalledModel(
                name = modelName ?: metadata.name.ifBlank { name.substringBeforeLast('.') },
                fileName = file.name,
                sizeBytes = file.length(),
                architecture = metadata.architecture,
                quantization = metadata.quantization,
                parameters = metadata.parameters,
                contextLength = metadata.contextLength,
                contextBytesPerToken = metadata.contextBytesPerToken,
                hasChatTemplate = metadata.hasChatTemplate,
                supportsTools = metadata.supportsTools,
                thinkingLevels = metadata.thinkingLevels,
                sees = metadata.senses.vision,
                hears = metadata.senses.audio,
                source = source,
                folder = folder,
                addedAt = System.currentTimeMillis(),
            ),
        )
    }

    private suspend fun addProjector(model: InstalledModel, uri: Uri) = withCopy(uri) { name, part ->
        attachProjector(model, part, name)
    }

    private suspend fun attachProjector(model: InstalledModel, part: File, name: String) {
        val senses = engineOf(model.fileName).readProjector(part)
        val file = moveIntoPlace(part, folderOf(model), name)
        val current = dao.byId(model.id)
        if (current == null) { // deleted in the meantime
            file.delete()
            return
        }
        projector(current)?.delete()
        dao.update(
            current.copy(projectorFile = file.name, projectorBytes = file.length(), sees = senses.vision, hears = senses.audio),
        )
    }

    private fun engineOf(name: String): Engine =
        engineFor(name) ?: throw EngineException(context.getString(R.string.import_unsupported, name))

    /** Copies the file to a temporary place and hands it to [use]. */
    private suspend fun withCopy(uri: Uri, use: suspend (name: String, part: File) -> Unit) {
        val (name, size) = describe(uri)
        engineOf(name)
        ownFolder.mkdirs()
        if (size != null && size + SPARE_BYTES > ownFolder.usableSpace) {
            throw EngineException(context.getString(R.string.import_no_space, formatBytes(context, size)))
        }
        val part = File(ownFolder, "import.part")
        try {
            _importState.value = ImportState.Copying(name, size?.let { 0f })
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException(name)
            input.use { source ->
                part.outputStream().use { target ->
                    val buffer = ByteArray(1 shl 20)
                    var copied = 0L
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        currentCoroutineContext().ensureActive()
                        target.write(buffer, 0, count)
                        copied += count
                        if (size != null && size > 0) _importState.value = ImportState.Copying(name, copied.toFloat() / size)
                    }
                }
            }
            use(name, part)
        } finally {
            part.delete()
        }
    }

    private fun moveIntoPlace(part: File, folder: File, name: String): File {
        folder.mkdirs()
        val file = unusedFile(folder, name)
        if (part.renameTo(file)) return file
        // A memory card is another file system, so the file has to be copied.
        if (part.length() + SPARE_BYTES > folder.usableSpace) {
            throw EngineException(context.getString(R.string.import_no_space, formatBytes(context, part.length())))
        }
        try {
            part.copyTo(file)
        } catch (e: IOException) {
            file.delete()
            throw e
        }
        part.delete()
        return file
    }

    private fun describe(uri: Uri): Pair<String, Long?> {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(cursor::getString)
                val size = cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cursor.isNull(it) }?.let(cursor::getLong)
                if (name != null) return name to size
            }
        }
        return uri.lastPathSegment.orEmpty().substringAfterLast('/') to null
    }

    private fun unusedFile(folder: File, name: String): File {
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(120)
        val base = safe.substringBeforeLast('.')
        val extension = safe.substringAfterLast('.')
        return generateSequence(1) { it + 1 }
            .map { File(folder, if (it == 1) safe else "$base-$it.$extension") }
            .first { !it.exists() }
    }

    companion object {
        const val DEFAULT_REMOTE_CONTEXT = 32_768
        /** Keep this much storage free for the rest of the phone. */
        const val SPARE_BYTES = 500_000_000L
    }
}

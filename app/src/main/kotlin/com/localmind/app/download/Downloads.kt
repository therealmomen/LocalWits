package com.localmind.app.download

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.localmind.app.di.AppScope
import com.localmind.data.hub.HubFile
import com.localmind.data.hub.HubModel
import com.localmind.data.model.Download
import com.localmind.data.model.DownloadDao
import com.localmind.data.model.DownloadState
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class DownloadProgress(val download: Download, val bytes: Long, val bytesPerSecond: Long) {
    val fraction: Float get() = if (download.sizeBytes > 0) (bytes.toFloat() / download.sizeBytes).coerceIn(0f, 1f) else 0f
}

/** Models on their way to the phone. [DownloadWorker] does the work, also while the app is closed. */
@Singleton
class Downloads @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:AppScope private val scope: CoroutineScope,
    private val dao: DownloadDao,
    private val settings: SettingsRepository,
) {
    internal data class Speed(val bytes: Long, val bytesPerSecond: Long)

    private val running = MutableStateFlow<Map<Long, Speed>>(emptyMap())
    private val locks = ConcurrentHashMap<Long, Mutex>()

    val all: Flow<List<DownloadProgress>> = combine(dao.observeAll(), running) { downloads, running ->
        downloads.map { download ->
            val speed = running[download.id]
            DownloadProgress(download, speed?.bytes ?: PartFile.arrived(partFile(download)), speed?.bytesPerSecond ?: 0)
        }
    }.flowOn(Dispatchers.IO)

    fun start(model: HubModel, file: HubFile, projector: HubFile? = null) {
        scope.launch {
            val id = dao.insert(
                Download(
                    repo = model.id,
                    revision = model.sha,
                    path = file.path,
                    name = model.name,
                    sizeBytes = file.sizeBytes,
                    sha256 = file.sha256,
                    addedAt = System.currentTimeMillis(),
                    projector = projector?.let { Json.encodeToString(it) },
                ),
            )
            if (id >= 0) enqueue(id)
        }
    }

    /** Fetches the vision or audio part of a model that has just arrived. */
    internal suspend fun startProjector(main: Download, modelId: Long) {
        val file = main.projector?.let { Json.decodeFromString<HubFile>(it) } ?: return
        val id = dao.insert(
            main.copy(
                id = 0, path = file.path, sizeBytes = file.sizeBytes, sha256 = file.sha256, state = DownloadState.WAITING,
                error = null, addedAt = System.currentTimeMillis(), projector = null, modelId = modelId,
            ),
        )
        if (id >= 0) enqueue(id)
    }

    fun pause(id: Long) {
        scope.launch {
            dao.setState(id, DownloadState.PAUSED)
            WorkManager.getInstance(context).cancelUniqueWork(workName(id))
        }
    }

    /** Goes on where the download was paused, or tries again after an error. */
    fun resume(id: Long) {
        scope.launch {
            dao.setState(id, DownloadState.WAITING)
            enqueue(id)
        }
    }

    fun cancel(id: Long) {
        scope.launch(Dispatchers.IO) {
            val download = dao.byId(id) ?: return@launch
            dao.delete(id)
            WorkManager.getInstance(context).cancelUniqueWork(workName(id))
            exclusively(id) { partFile(download).parentFile?.deleteRecursively() }
        }
    }

    /** Applies a changed choice of networks to the downloads that are not finished. */
    fun setWifiOnly(enabled: Boolean) {
        scope.launch {
            settings.setDownloadOnWifiOnly(enabled)
            dao.observeAll().first()
                .filter { it.state != DownloadState.PAUSED && it.state != DownloadState.FAILED }
                .forEach { enqueue(it.id) }
        }
    }

    internal fun partFile(download: Download) =
        File(context.filesDir, "downloads/${download.id}/${download.path.substringAfterLast('/')}")

    internal fun report(id: Long, speed: Speed?) = running.update { if (speed == null) it - id else it + (id to speed) }

    /** Work that was cancelled may still be writing when its successor starts. */
    internal suspend fun <T> exclusively(id: Long, work: suspend () -> T): T {
        val lock = locks.getOrPut(id) { Mutex() }
        lock.lock()
        try {
            return work()
        } finally {
            lock.unlock()
        }
    }

    private suspend fun enqueue(id: Long) {
        val network = if (settings.downloadOnWifiOnly.first()) NetworkType.UNMETERED else NetworkType.CONNECTED
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.ID to id))
            .setConstraints(Constraints(requiredNetworkType = network))
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(id), ExistingWorkPolicy.REPLACE, request)
    }

    private fun workName(id: Long) = "download-$id"
}

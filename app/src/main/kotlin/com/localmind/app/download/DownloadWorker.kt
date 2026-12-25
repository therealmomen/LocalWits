package com.localmind.app.download

import com.localmind.app.problems.Problems
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.localmind.app.MainActivity
import com.localmind.app.R
import com.localmind.app.catalog.ModelCatalog
import com.localmind.app.model.ModelLibrary
import com.localmind.app.model.formatBytes
import com.localmind.data.hub.HubException
import com.localmind.data.hub.HuggingFace
import com.localmind.data.model.Download
import com.localmind.data.model.DownloadDao
import com.localmind.data.model.DownloadState
import com.localmind.data.settings.SettingsRepository
import com.localmind.engine.EngineException
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Downloads one model, checks it, and hands it to the library. It goes on where an earlier attempt has ended. */
class DownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Parts {
        fun downloads(): Downloads
        fun dao(): DownloadDao
        fun hub(): HuggingFace
        fun catalog(): ModelCatalog
        fun library(): ModelLibrary
        fun settings(): SettingsRepository
    }

    private val parts = EntryPointAccessors.fromApplication(context, Parts::class.java)
    private val downloads = parts.downloads()
    private val dao = parts.dao()
    private val id = inputData.getLong(ID, -1)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        downloads.exclusively(id) {
            val download = dao.byId(id)?.takeIf { it.state != DownloadState.PAUSED } ?: return@exclusively Result.success()
            try {
                goToForeground(download, 0f)
                run(download)
                Result.success()
            } catch (e: CancellationException) {
                // Paused, or Android has stopped the work, for example because the network is gone.
                withContext(NonCancellable) { dao.report(id, DownloadState.WAITING) }
                throw e
            } catch (e: EngineException) {
                fail(download, e.message.orEmpty())
            } catch (e: HubException) {
                when (e.status) {
                    401, 403 -> fail(download, string(R.string.download_needs_login))
                    404 -> fail(download, string(R.string.download_gone))
                    else -> tryLater(download, e)
                }
            } catch (_: CannotResumeException) {
                fail(download, string(R.string.download_cannot_resume)) // starting over is for the user to decide
            } catch (e: IOException) {
                tryLater(download, e)
            } finally {
                downloads.report(id, null)
            }
        }
    }

    private suspend fun run(download: Download) {
        val part = downloads.partFile(download)
        part.parentFile?.mkdirs()
        if (part.length() > download.sizeBytes) PartFile.delete(part)
        val arrived = PartFile.arrived(part)
        val missing = download.sizeBytes - arrived
        // Loading it for the first time stores a second, prepared copy of most of the model.
        val prepared = if (isLiteRt(download)) download.sizeBytes * 8 / 10 else 0
        if (missing + prepared + ModelLibrary.SPARE_BYTES > part.parentFile!!.usableSpace) {
            throw EngineException(string(R.string.import_no_space, formatBytes(applicationContext, missing)))
        }
        if (arrived == 0L && isLiteRt(download)) {
            // Better now than after some gigabytes.
            val header = parts.catalog().readHeader(download.repo, download.revision, download.path)
            if (!header.writesText || header.needsAiChip || header.madeForBrowsers) throw EngineException(string(R.string.download_cannot_run))
        }
        if (missing > 0) {
            dao.report(id, DownloadState.RUNNING)
            fetch(download, part)
        }
        dao.report(id, DownloadState.CHECKING)
        if (PartFile.arrived(part) != download.sizeBytes) throw IOException("The file is incomplete")
        if (download.sha256 != null && sha256(part) != download.sha256) {
            PartFile.delete(part)
            throw EngineException(string(R.string.download_damaged))
        }
        currentCoroutineContext().ensureActive()
        // From here on the file belongs to the library, and there is no way back.
        withContext(NonCancellable) {
            val library = parts.library()
            if (download.modelId != null) {
                library.addDownloadedProjector(part, download)
            } else {
                downloads.startProjector(download, library.addDownload(part, download))
            }
            dao.delete(id)
            part.parentFile?.deleteRecursively()
        }
    }

    private fun isLiteRt(download: Download) = download.path.endsWith(".litertlm", ignoreCase = true)

    private suspend fun fetch(download: Download, target: File) = coroutineScope {
        val source = parts.hub().file(download.repo, download.revision, download.path)
        val connections = parts.settings().options.first().downloadConnections.coerceIn(1, 8)
        PartFile.open(target, download.sizeBytes).use { part ->
            val reporter = launch { report(download, part) }
            try {
                Fetcher(part, connections, source::open).run()
            } finally {
                reporter.cancel()
            }
            part.finish()
        }
    }

    private suspend fun report(download: Download, part: PartFile) {
        var before = part.bytes
        var time = System.nanoTime()
        var speed = 0L
        var seconds = 0
        while (true) {
            delay(1_000)
            val now = System.nanoTime()
            val bytes = part.bytes
            val current = (bytes - before) * 1_000_000_000 / (now - time)
            speed = if (speed == 0L) current else (speed * 3 + current) / 4
            before = bytes
            time = now
            downloads.report(id, Downloads.Speed(bytes, speed))
            if (++seconds % 2 == 0) goToForeground(download, bytes.toFloat() / download.sizeBytes)
        }
    }

    private suspend fun fail(download: Download, message: String): Result {
        Problems.add("Download of ${download.name}", message)
        dao.report(download.id, DownloadState.FAILED, message)
        return Result.failure()
    }

    private suspend fun tryLater(download: Download, error: IOException): Result {
        currentCoroutineContext().ensureActive()
        Problems.add("Download of ${download.name}", error.message.orEmpty(), error)
        Log.w(TAG, "Attempt $runAttemptCount for ${download.source}", error)
        if (runAttemptCount >= MAX_ATTEMPTS) return fail(download, string(R.string.download_failed, error.localizedMessage.orEmpty()))
        dao.report(download.id, DownloadState.WAITING)
        return Result.retry()
    }

    private suspend fun goToForeground(download: Download, fraction: Float) {
        val context = applicationContext
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, string(R.string.channel_downloads), NotificationManager.IMPORTANCE_LOW),
        )
        val openApp = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val pause = PendingIntent.getBroadcast(
            context, download.id.toInt(),
            Intent(context, DownloadActionReceiver::class.java).putExtra(ID, download.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(download.name)
            .setContentText("${(fraction * 100).toInt()}% · ${formatBytes(context, download.sizeBytes)}")
            .setProgress(1000, (fraction * 1000).toInt(), false)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, string(R.string.pause), pause)
            .build()
        try {
            setForeground(ForegroundInfo(NOTIFICATION_ID + download.id.toInt(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
        } catch (e: IllegalStateException) {
            // Android does not allow this when the work starts again in the background. It then runs in shorter pieces.
            Log.i(TAG, "Not in the foreground: ${e.message}")
        }
    }

    private fun string(id: Int, vararg values: Any) = applicationContext.getString(id, *values)

    companion object {
        const val ID = "id"
        private const val TAG = "DownloadWorker"
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 1000
        private const val MAX_ATTEMPTS = 20
    }
}

/** The button in the notification. */
class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        EntryPointAccessors.fromApplication(context, DownloadWorker.Parts::class.java).downloads().pause(intent.getLongExtra(DownloadWorker.ID, -1))
    }
}

internal suspend fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(1 shl 20)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            currentCoroutineContext().ensureActive()
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

package com.localmind.app.model

import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import com.localmind.app.privacy.AppLock
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.localmind.app.MainActivity
import com.localmind.app.R
import com.localmind.app.agent.Approval
import com.localmind.app.agent.PendingApproval
import com.localmind.app.Incoming
import com.localmind.app.chat.Responders
import com.localmind.app.goal.GoalRunner
import com.localmind.app.server.ApiServer
import com.localmind.app.server.ServerStatus
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Keeps the app running in the background while a model is loaded or writes. */
@AndroidEntryPoint
class ModelService : Service() {
    @Inject lateinit var runners: Runners
    @Inject lateinit var incoming: Incoming
    @Inject lateinit var responders: Responders
    @Inject lateinit var server: ApiServer
    @Inject lateinit var goals: GoalRunner
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var appLock: AppLock

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val awake by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocalWits:writing") }
    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_model), NotificationManager.IMPORTANCE_LOW),
        )
        show(notification())
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(APPROVAL_CHANNEL, getString(R.string.channel_approval), NotificationManager.IMPORTANCE_HIGH))
        for ((index, runner) in runners.all.withIndex()) scope.launch {
            // Nobody sees the question in the chat while the app is in the background. It comes back when the user leaves without an answer.
            combine(runner.approvals.pending, incoming.onScreen, appLock.locked, settings.options.map { it.privacy.hideNotificationText }.distinctUntilChanged()) { waiting, seen, locked, hidden ->
                if (waiting == null || seen) null else question(waiting, index, locked != false, hidden)
            }.collect { question ->
                if (question == null) manager.cancel(APPROVAL_ID + index) else manager.notify(APPROVAL_ID + index, question)
            }
        }
        scope.launch {
            combine(runners.local.state, runners.cloud.state, runners.local.busy, runners.cloud.busy, server.status) { local, _, localWrites, cloudWrites, _ ->
                val writing = localWrites || cloudWrites
                if (writing) stayAwake() else if (awake.isHeld) awake.release()
                // A model of a service takes no memory, so it needs nothing while it does not write.
                writing || local is RunnerState.Loading || local is RunnerState.Ready || server.status.value is ServerStatus.On
            }.collectLatest { needed ->
                show(notification())
                if (!needed) {
                    delay(1_000) // the next step of a goal may follow at once
                    stopSelf(lastStartId) // not if it was started again in the meantime
                }
            }
        }
        scope.launch {
            val runner = runners.local
            combine(runner.state, runner.busy, server.status, settings.options) { state, writing, status, options ->
                options.unloadAfterMinutes.takeIf { it > 0 && state is RunnerState.Ready && !writing && status !is ServerStatus.On }
            }.collectLatest { minutes ->
                if (minutes != null) {
                    delay(minutes * 60_000L)
                    runner.unload()
                }
            }
        }
    }

    /** Without this, the processor sleeps soon after the screen goes dark, in the middle of a reply. */
    private fun stayAwake() {
        if (!awake.isHeld) awake.acquire(LONGEST_WORK_MILLIS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        show(notification())
        when (intent?.action) {
            ACTION_UNLOAD -> {
                server.stop()
                runners.local.unload()
            }
            ACTION_STOP -> {
                responders.all.forEach { it.stop() }
                goals.pause()
            }
            ACTION_ALLOW, ACTION_DENY -> if (!appLock.isLocked()) {
                val approvals = runners.all[intent.getIntExtra(SIDE, 0).coerceIn(0, 1)].approvals
                // The question may be another one by now.
                approvals.pending.value?.takeIf { it.number == intent.getLongExtra(NUMBER, 0) }
                    ?.let { approvals.decide(it.call.id, if (intent.action == ACTION_ALLOW) Approval.ALLOW else Approval.DENY) }
            }
        }
        return START_NOT_STICKY // without the process, the model is gone too
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        if (awake.isHeld) awake.release()
        runners.all.indices.forEach { getSystemService(NotificationManager::class.java).cancel(APPROVAL_ID + it) }
        super.onDestroy()
    }

    private fun show(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun notification(): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_deployed_code)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        val local = runners.local.state.value
        val lines = runners.all.mapNotNull { runner ->
            val state = runner.state.value
            when {
                state is RunnerState.Loading && !runner.cloud -> state.model.name to getString(R.string.loading_model)
                state is RunnerState.Ready && runner.busy.value -> state.model.name to getString(R.string.model_writing)
                state is RunnerState.Ready && !runner.cloud -> state.model.name to getString(R.string.model_loaded)
                else -> null
            }
        }
        if (lines.isEmpty()) builder.setContentTitle(getString(R.string.app_name)) else {
            builder.setContentTitle(lines.joinToString(" + ") { it.first }).setContentText(lines.map { it.second }.distinct().joinToString(" · "))
        }
        if (lines.size == 2) builder.setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n") { "${it.first}: ${it.second}" }))
        if (local is RunnerState.Loading) builder.setProgress(0, 0, true)
        if (server.status.value is ServerStatus.On) builder.setSubText(getString(R.string.server_running_short))
        if (runners.all.any { it.busy.value }) builder.addAction(0, getString(R.string.stop), action(ACTION_STOP))
        if (local is RunnerState.Loading || local is RunnerState.Ready || server.status.value is ServerStatus.On) builder.addAction(0, getString(R.string.unload), action(ACTION_UNLOAD))
        return builder.build()
    }

    private fun question(waiting: PendingApproval, side: Int, locked: Boolean, hidden: Boolean): Notification {
        val details = if (locked || hidden) "" else waiting.call.arguments
        val builder = NotificationCompat.Builder(this, APPROVAL_CHANNEL)
            .setSmallIcon(R.drawable.ic_smart_toy)
            .setContentTitle(if (locked) getString(R.string.approval_waiting) else getString(R.string.approval_named, waiting.call.title))
            .setContentText(details.take(MAX_DETAILS))
            .setStyle(NotificationCompat.BigTextStyle().bigText(details.take(MAX_DETAILS)))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
        fun answer(name: String, label: Int): NotificationCompat.Action {
            val intent = Intent(this, ModelService::class.java).setAction(name).putExtra(NUMBER, waiting.number).putExtra(SIDE, side)
            val pending = PendingIntent.getService(this, name.hashCode() + side, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return NotificationCompat.Action.Builder(0, getString(label), pending).setAuthenticationRequired(true).build()
        }
        // Nobody should allow what they have not seen whole.
        if (locked) return builder.build()
        if (!hidden && details.length <= MAX_DETAILS) builder.addAction(answer(ACTION_ALLOW, R.string.allow_once))
        return builder.addAction(answer(ACTION_DENY, R.string.deny)).build()
    }

    private fun action(name: String): PendingIntent = PendingIntent.getService(
        this, name.hashCode(), Intent(this, ModelService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val CHANNEL = "model"
        private const val APPROVAL_CHANNEL = "approval"
        private const val NOTIFICATION_ID = 1
        private const val APPROVAL_ID = 2 // and 3 for the other side
        private const val ACTION_UNLOAD = "unload"
        private const val ACTION_STOP = "stop"
        private const val ACTION_ALLOW = "allow"
        private const val ACTION_DENY = "deny"
        private const val NUMBER = "number"
        private const val SIDE = "side"
        private const val MAX_DETAILS = 400
        private const val LONGEST_WORK_MILLIS = 6 * 60 * 60 * 1_000L

        /** Whether it keeps the app alive. */
        @Volatile
        var running = false
            private set

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, ModelService::class.java))
            } catch (e: IllegalStateException) {
                // Android forbids this when a goal begins in the background, unless the user has lifted the battery limits.
                Log.i("ModelService", "Not allowed now: ${e.message}")
            }
        }
    }
}

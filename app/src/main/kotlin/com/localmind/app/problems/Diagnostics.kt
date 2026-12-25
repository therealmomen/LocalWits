package com.localmind.app.problems

import com.localmind.app.model.Runners
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.Process
import android.os.StatFs
import com.localmind.app.BuildConfig
import com.localmind.app.agent.McpServers
import com.localmind.app.agent.ServerState
import com.localmind.app.agent.ShizukuShell
import com.localmind.app.model.Heat
import com.localmind.app.model.ModelRunner
import com.localmind.app.model.RunnerState
import com.localmind.app.model.batteryCelsius
import com.localmind.app.model.memoryInfo
import com.localmind.data.settings.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Describes the state of the app and its problems as plain text, for the user, a helper or a model. */
@Singleton
class Diagnostics @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val runners: Runners,
    private val settings: SettingsRepository,
    private val servers: McpServers,
    private val shell: ShizukuShell,
    private val heat: Heat,
) {
    /** What matters most comes first, for models that see only the beginning. It contains no chats and no keys. */
    suspend fun report(withLog: Boolean = true): String = withContext(Dispatchers.IO) {
        val problems = Problems.all.value
        withoutSecrets(
            buildString {
                appendLine("LocalWits ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE}), ${timeText(System.currentTimeMillis())}")
                phone()
                runners.all.forEach { model(it) }
                appendLine("App options: ${settings.options.first().toJson()}")
                tools()
                appendLine("\n== Problems, the newest first ==")
                if (problems.isEmpty()) appendLine("None")
                problems.take(if (withLog) 40 else 10).forEach { appendLine(if (withLog) it.asText() else it.copy(details = it.details.lines().take(3).joinToString("\n")).asText()) }
                ends()
                if (withLog) {
                    appendLine("\n== Log ==")
                    appendLine(log())
                }
            },
        ).trim()
    }

    private fun StringBuilder.phone() {
        val memory = memoryInfo(context)
        val storage = StatFs(context.filesDir.path)
        val battery = context.getSystemService(BatteryManager::class.java)
        appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT}), ${Build.SOC_MODEL}, ${Build.SUPPORTED_ABIS.firstOrNull()}")
        appendLine("Memory: ${gb(memory.availMem)} free of ${gb(memory.totalMem)}${if (memory.lowMemory) ", low" else ""}. Storage: ${gb(storage.availableBytes)} free")
        appendLine("Battery: ${battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%, ${batteryCelsius(context)} °C, heat level ${heat.status.value}")
    }

    private suspend fun StringBuilder.model(runner: ModelRunner) {
        val model = runner.currentModel.first()
        appendLine("\n== Model ${if (runner.cloud) "of a service" else "on the phone"} ==")
        appendLine(
            when (val state = runner.state.value) {
                RunnerState.Idle -> "None loaded. Last used: ${model?.name ?: "none"}"
                is RunnerState.Loading -> "Loading ${state.model.name}"
                is RunnerState.Failed -> "Loading ${state.model.name} failed: ${state.message}"
                is RunnerState.Ready -> "${state.model.name}, ${gb(state.model.sizeBytes)}, runs on ${state.info.backend}, ${state.info.threads} threads, context ${state.info.contextSize}" +
                    if (state.info.gpuFailed) ". The GPU could not be used" else ""
            },
        )
        // The instructions are the user's own words.
        if (model != null) appendLine("Its settings: ${runner.settingsFor(model).copy(systemPrompt = null).toJson()}")
    }

    private suspend fun StringBuilder.tools() {
        val agent = settings.agent.first()
        val states = servers.states.value
        appendLine("\n== Tools ==")
        appendLine("Freedom: ${agent.autonomy}, steps: ${agent.maxSteps}, off: ${agent.disabledTools.joinToString().ifEmpty { "none" }}, Shizuku: ${if (agent.shizuku) shell.state.value else "off"}")
        for (server in agent.servers) {
            val state = when (val now = states[server.id]) {
                null -> "not asked yet"
                ServerState.Connected -> "connected"
                is ServerState.Failed -> "failed: ${now.message}"
                is ServerState.NeedsSignIn -> "needs a sign-in"
                else -> "connecting"
            }
            appendLine("Server ${server.name}: ${if (server.enabled) state else "off"}, ${server.tools.size} tools")
        }
    }

    /** Android knows about ends that the app itself cannot notice, such as crashes in native code or too little memory. */
    private fun StringBuilder.ends() {
        val ends = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 8).filter { it.reason in badEnds }
        if (ends.isEmpty()) return
        appendLine("\n== When Android ended the app ==")
        for (end in ends) {
            appendLine("${timeText(end.timestamp)} ${badEnds[end.reason]}, status ${end.status}, used ${gb(end.rss * 1024)}. ${end.description.orEmpty()}")
        }
    }

    /** An app can read its own part of the system log. */
    private fun log(): String = try {
        val process = ProcessBuilder("logcat", "-d", "-t", "250", "--uid", Process.myUid().toString(), "*:W").redirectErrorStream(true).start()
        val text = process.inputStream.bufferedReader().use { it.readText() }
        if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroy()
        text.takeLast(30_000).trim().ifEmpty { "Empty" }
    } catch (e: IOException) {
        "Not available: ${e.message}"
    }

    private fun gb(bytes: Long) = "%.1f GB".format(Locale.ROOT, bytes / 1e9)

    private companion object {
        val badEnds = mapOf(
            ApplicationExitInfo.REASON_CRASH to "crash", ApplicationExitInfo.REASON_CRASH_NATIVE to "crash in native code",
            ApplicationExitInfo.REASON_ANR to "did not respond", ApplicationExitInfo.REASON_LOW_MEMORY to "too little memory",
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE to "used too much", ApplicationExitInfo.REASON_SIGNALED to "ended by a signal",
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE to "could not start",
        )
    }
}

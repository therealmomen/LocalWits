package com.localmind.app.agent

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runInterruptible
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

enum class ShizukuState { NOT_INSTALLED, NOT_RUNNING, NO_PERMISSION, READY }

/** What the model is told when Shizuku cannot be used. */
internal fun shizukuErrorMessage(state: ShizukuState): String = when (state) {
    ShizukuState.NOT_INSTALLED -> "Shizuku is not installed. Tell the user. Do not retry this tool."
    ShizukuState.NOT_RUNNING -> "Shizuku is not running. Tell the user to open the Shizuku app and start the service, then ask again. Do not retry this tool."
    ShizukuState.NO_PERMISSION -> "Shizuku is running, but LocalWits has no permission. Tell the user to allow LocalWits in Shizuku. Do not retry this tool."
    ShizukuState.READY -> "Shizuku is running but could not run the command. Tell the user; do not retry immediately."
}

/** Runs shell commands with the rights of ADB, through the app Shizuku. */
@Singleton
class ShizukuShell @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val _state = MutableStateFlow(ShizukuState.NOT_RUNNING)
    val state: StateFlow<ShizukuState> = _state.asStateFlow()

    init {
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener {
            refresh()
        }
        Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
        refresh()
    }

    fun refresh() {
        _state.value = try {
            when {
                !installed() -> ShizukuState.NOT_INSTALLED
                !Shizuku.pingBinder() -> ShizukuState.NOT_RUNNING
                Shizuku.isPreV11() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ShizukuState.NO_PERMISSION
                else -> ShizukuState.READY
            }
        } catch (_: RuntimeException) {
            // A dying Shizuku binder (IllegalStateException, or a wrapped RemoteException) reads as not running.
            ShizukuState.NOT_RUNNING
        }
    }

    private fun installed(): Boolean = try {
        context.packageManager.getPackageInfo(PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** Shizuku asks the user. */
    fun requestPermission() {
        refresh()
        if (state.value != ShizukuState.NO_PERMISSION || Shizuku.isPreV11()) return
        try {
            Shizuku.requestPermission(1)
        } catch (_: RuntimeException) {
            refresh()
        }
    }

    /** True when the Shizuku app was opened. */
    fun openApp(): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(PACKAGE) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    /** Returns the output of a command, and its exit code when that is not 0. Throws [ToolException]. */
    suspend fun run(command: String, timeoutSeconds: Int = 30): String {
        refresh()
        if (state.value != ShizukuState.READY) throw ToolException(shizukuErrorMessage(state.value))
        val (code, text) = try {
            runInterruptible(Dispatchers.IO) { start(command).let { process -> collect(process, timeoutSeconds) { process.waitForTimeout(timeoutSeconds.toLong(), TimeUnit.SECONDS) } } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            refresh()
            throw ToolException(shizukuErrorMessage(state.value))
        }
        val output = text.trimEnd()
        return when (code) {
            0 -> output.ifEmpty { "Done, without any output" }
            TIMED_OUT -> throw ToolException("The command took longer than $timeoutSeconds seconds and was ended. Output: $output")
            else -> throw ToolException("Exit code $code: $output")
        }
    }

    /**
     * Shizuku's direct way to start a command, which it has made private. Its other way, a service in a process of its own,
     * crashes inside Android on HyperOS before the service is made.
     */
    @SuppressLint("RestrictedApi")
    private fun start(command: String): ShizukuRemoteProcess {
        val method = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        method.isAccessible = true
        return method.invoke(null, arrayOf("sh", "-c", "exec 2>&1\n$command"), null, null) as ShizukuRemoteProcess
    }

    companion object {
        const val PACKAGE = "moe.shizuku.privileged.api"
    }
}

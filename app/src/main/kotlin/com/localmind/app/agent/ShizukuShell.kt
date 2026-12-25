package com.localmind.app.agent

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.RemoteException
import com.localmind.app.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku
import javax.inject.Inject
import javax.inject.Singleton

enum class ShizukuState { NOT_INSTALLED, NOT_RUNNING, NO_PERMISSION, READY }

/** Runs shell commands with the rights of ADB, through the app Shizuku. */
@Singleton
class ShizukuShell @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val _state = MutableStateFlow(ShizukuState.NOT_RUNNING)
    private val binding = Mutex()

    @Volatile
    private var service: IShellService? = null
    private var arriving = CompletableDeferred<IShellService>()

    val state: StateFlow<ShizukuState> = _state.asStateFlow()

    private val arguments = Shizuku.UserServiceArgs(ComponentName(context, ShellService::class.java))
        .daemon(false).processNameSuffix("shell").debuggable(BuildConfig.DEBUG).version(BuildConfig.VERSION_CODE)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
            val connected = binder?.takeIf { it.pingBinder() }?.let(IShellService.Stub::asInterface) ?: return
            service = connected
            arriving.complete(connected)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
        }
    }

    init {
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener {
            service = null
            refresh()
        }
        Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
        refresh()
    }

    fun refresh() {
        _state.value = when {
            !installed() -> ShizukuState.NOT_INSTALLED
            !Shizuku.pingBinder() -> ShizukuState.NOT_RUNNING
            Shizuku.isPreV11() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ShizukuState.NO_PERMISSION
            else -> ShizukuState.READY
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
        if (state.value == ShizukuState.NO_PERMISSION && !Shizuku.isPreV11()) Shizuku.requestPermission(1)
    }

    /** Returns the output of a command, and its exit code when that is not 0. Throws [ToolException]. */
    suspend fun run(command: String, timeoutSeconds: Int = 30): String {
        val answer = try {
            val shell = connected()
            runInterruptible(Dispatchers.IO) { shell.run(command, timeoutSeconds) }
        } catch (_: RemoteException) {
            service = null
            throw ToolException("Shizuku has stopped")
        }
        val code = answer.substringBefore('\n').toIntOrNull() ?: 0
        val output = answer.substringAfter('\n').trimEnd()
        return when (code) {
            0 -> output.ifEmpty { "Done, without any output" }
            ShellService.TIMED_OUT -> throw ToolException("The command took longer than $timeoutSeconds seconds and was ended. Output: $output")
            else -> throw ToolException("Exit code $code: $output")
        }
    }

    private suspend fun connected(): IShellService = binding.withLock {
        service?.takeIf { it.asBinder().pingBinder() }?.let { return it }
        refresh()
        if (state.value != ShizukuState.READY) throw ToolException("Shizuku is not running, or does not allow LocalWits to use it")
        arriving = CompletableDeferred()
        Shizuku.bindUserService(arguments, connection)
        try {
            withTimeout(15_000) { arriving.await() }
        } catch (_: TimeoutCancellationException) {
            throw ToolException("Shizuku did not start the service")
        }
    }

    companion object {
        const val PACKAGE = "moe.shizuku.privileged.api"
    }
}

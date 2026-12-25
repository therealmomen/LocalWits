package com.localmind.app.agent

import androidx.annotation.Keep
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** Started by Shizuku in a process with the rights of ADB. It has no context and knows nothing of the app. */
@Keep
class ShellService : IShellService.Stub() {

    override fun destroy() = exitProcess(0)

    override fun run(command: String, timeoutSeconds: Int): String {
        val (code, text) = runProcess(command, null, timeoutSeconds)
        return "$code\n$text"
    }

    companion object {
        const val TIMED_OUT = -1000
    }
}

/** Android hands over at most about 1 MB at a time. */
private const val MAX_OUTPUT = 200_000

/** Runs a command and returns its exit code, or [ShellService.TIMED_OUT], and what it wrote. Interrupting ends it. */
internal fun runProcess(command: String, folder: File?, timeoutSeconds: Int): Pair<Int, String> {
    val process = ProcessBuilder("sh", "-c", command).directory(folder).redirectErrorStream(true).start()
    process.outputStream.close()
    val output = StringBuilder()
    val reader = thread {
        try {
            process.inputStream.reader().use { stream ->
                val buffer = CharArray(8_192)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    // The rest is read too, or the command would wait forever.
                    synchronized(output) { if (output.length < MAX_OUTPUT) output.appendRange(buffer, 0, count) }
                }
            }
        } catch (_: java.io.IOException) {
            // The process was ended.
        }
    }
    var finished = false
    try {
        finished = process.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS)
    } finally {
        if (!finished) process.destroyForcibly()
    }
    reader.join(1_000)
    val text = synchronized(output) { output.toString().take(MAX_OUTPUT) }
    return (if (finished) process.exitValue() else ShellService.TIMED_OUT) to text
}

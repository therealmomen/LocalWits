package com.localmind.app.agent

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The exit code of a command that was ended because it took too long. */
internal const val TIMED_OUT = -1000

/** Android hands over at most about 1 MB at a time. */
private const val MAX_OUTPUT = 200_000

/** Runs a command and returns its exit code, or [TIMED_OUT], and what it wrote. Interrupting ends it. */
internal fun runProcess(command: String, folder: File?, timeoutSeconds: Int): Pair<Int, String> {
    val process = ProcessBuilder("sh", "-c", command).directory(folder).redirectErrorStream(true).start()
    return collect(process, timeoutSeconds) { process.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS) }
}

/** The exit code and output of a started [process]; [await] is true when it has ended in time. */
internal fun collect(process: Process, timeoutSeconds: Int, await: () -> Boolean): Pair<Int, String> {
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
        finished = await()
    } finally {
        if (!finished) process.destroy()
    }
    reader.join(1_000)
    val text = synchronized(output) { output.toString().take(MAX_OUTPUT) }
    return (if (finished) process.exitValue() else TIMED_OUT) to text
}

package com.localmind.app.chat

import com.localmind.app.agent.AgentTool
import com.localmind.app.agent.BuiltInTool
import com.localmind.app.agent.ToolException
import com.localmind.app.agent.parameters
import com.localmind.app.agent.text
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

const val TRANSCRIBE = "transcribe"

/** Models such as Gemma hear 30 seconds at a time. */
internal const val PIECE_SECONDS = 28
private const val HEADER = 44
private const val TRANSCRIBE_TIMEOUT_MILLIS = 3_600_000L
internal const val TRANSCRIBE_TASK = "Write down exactly what is said in this recording, in its own language. Write only the words. If nobody speaks, write: (no speech)"

private fun rateOf(header: ByteArray) = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(24)

/** How long one of our own WAV files is, in milliseconds. */
internal fun lengthOf(recording: File): Long = try {
    RandomAccessFile(recording, "r").use { file ->
        val header = ByteArray(HEADER).also(file::readFully)
        (file.length() - HEADER) / 2 * 1_000 / rateOf(header).coerceAtLeast(1)
    }
} catch (_: IOException) {
    0
}

/** Cuts a recording into pieces that a model can hear, where it is quietest, so that no word is cut in two. Gives each with its beginning. */
internal suspend fun cutRecording(recording: File, piece: File, onPiece: suspend (startMillis: Long) -> Unit) {
    RandomAccessFile(recording, "r").use { file ->
        val rate = rateOf(ByteArray(HEADER).also(file::readFully))
        if (rate <= 0) throw IOException("Not a recording")
        val total = (file.length() - HEADER) / 2
        var start = 0L
        while (start < total) {
            val count = minOf(total - start, PIECE_SECONDS.toLong() * rate).toInt()
            val bytes = ByteArray(count * 2)
            file.seek(HEADER + start * 2)
            file.readFully(bytes)
            val samples = ShortArray(count).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
            val end = if (start + count >= total) count else quietest(samples, rate)
            WavWriter(piece, rate).use { it.write(samples, end) }
            onPiece(start * 1_000 / rate)
            start += end
        }
    }
}

/** The middle of the quietest fifth of a second in the last third. */
internal fun quietest(samples: ShortArray, rate: Int): Int {
    val window = (rate / 5).coerceAtLeast(1)
    return (samples.size * 2 / 3..samples.size - window step (window / 2).coerceAtLeast(1))
        .minByOrNull { from -> (from until from + window).sumOf { abs(samples[it].toInt()).toLong() } }?.let { it + window / 2 } ?: samples.size
}

/** Lets a model that hears write down recordings of any length, piece by piece. */
internal fun transcribeTool(title: String, recordings: Map<String, File>, folder: File, onProgress: (String) -> Unit, hear: suspend (File) -> String): AgentTool = BuiltInTool(
    TRANSCRIBE, title, "Get all words of an attached recording, with their times: ${recordings.keys.joinToString()}",
    parameters(Triple("name", "string", "Name of the recording")), harmless = true, timeoutMillis = TRANSCRIBE_TIMEOUT_MILLIS,
) { arguments ->
    val name = arguments.text("name")
    val recording = recordings[name] ?: recordings.values.singleOrNull() ?: throw ToolException("There is no such recording. There are: ${recordings.keys.joinToString()}")
    val piece = File.createTempFile("piece", ".wav", folder)
    try {
        val lines = mutableListOf<String>()
        cutRecording(recording, piece) { start ->
            lines += "[${clock(start)}] ${hear(piece).trim().ifEmpty { "(nothing understood)" }}"
            onProgress(lines.joinToString("\n"))
        }
        lines.joinToString("\n")
    } catch (e: IOException) {
        throw ToolException("The recording cannot be read: ${e.message}")
    } finally {
        piece.delete()
    }
}

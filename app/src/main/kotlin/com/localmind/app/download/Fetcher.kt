package com.localmind.app.download

import com.localmind.data.hub.HubException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap

/** The server only sends whole files, and a part of this one is here already. */
internal class CannotResumeException : IOException("The server cannot go on where the download stopped")

/**
 * Fetches the missing pieces of a file over several connections. Each asks for exactly the bytes of its piece, so that
 * nothing arrives twice. When the server wants fewer connections, the others take over; one always remains.
 */
internal class Fetcher(
    private val part: PartFile,
    private val connections: Int,
    /** Opens the file for the bytes from the first to the last, both included. Throws a [HubException] when refused. */
    private val open: (Long, Long) -> HttpURLConnection,
) {
    private val waiting = ArrayDeque(part.pieces.filterNot { it.isComplete }) // guarded by itself
    private var active = 0 // guarded by waiting
    private val live: MutableSet<HttpURLConnection> = ConcurrentHashMap.newKeySet()

    /** Whether the server can send parts of a file. The other connections wait for the first one to find out. */
    private val sendsParts = CompletableDeferred<Boolean>()

    /** How many connections were in use at most. */
    @Volatile
    var used = 0
        private set

    suspend fun run() = withContext(Dispatchers.IO) {
        if (waiting.isEmpty()) return@withContext
        coroutineScope {
            // A read that waits for the network does not notice that it was cancelled.
            val guard = launch {
                try {
                    awaitCancellation()
                } finally {
                    live.forEach { it.disconnect() }
                }
            }
            coroutineScope {
                active = 1
                launch { work() }
                if (connections > 1 && sendsParts.await()) {
                    repeat(minOf(connections, synchronized(waiting) { waiting.size } + 1) - 1) {
                        synchronized(waiting) { if (active > 0) active++ else return@coroutineScope }
                        launch { work() }
                    }
                }
            }
            guard.cancel()
        }
    }

    private suspend fun work() {
        synchronized(waiting) { used = maxOf(used, active) }
        var failures = 0
        while (true) {
            val piece = synchronized(waiting) {
                waiting.removeFirstOrNull().also { if (it == null) active-- }
            } ?: break
            try {
                fetch(piece)
                failures = 0
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (e is CannotResumeException) throw e
                failures++
                val refused = e is HubException
                if ((refused || failures > RETRIES) && leave(piece)) return
                // This is the last connection, or it was only a hiccup.
                if (failures > RETRIES || (refused && (e as HubException).status !in BUSY)) {
                    sendsParts.complete(false)
                    throw e
                }
                synchronized(waiting) { waiting.addFirst(piece) }
                delay(1_000L * failures)
            }
        }
        sendsParts.complete(false) // when there was nothing left for others
    }

    /** Leaves the rest of the work to the others. Returns false when there are none. */
    private fun leave(piece: PartFile.Piece): Boolean = synchronized(waiting) {
        if (active < 2) return false
        active--
        waiting.addFirst(piece)
    }.let { true }

    private suspend fun fetch(piece: PartFile.Piece) {
        val connection = open(piece.next, piece.end - 1)
        live += connection
        var clean = false
        try {
            when (connection.responseCode) {
                206 -> {
                    val range = connection.getHeaderField("Content-Range").orEmpty()
                    if (!range.startsWith("bytes ${piece.next}-") || !range.endsWith("/${part.size}")) throw IOException("The server sent another part than it was asked for: $range")
                    sendsParts.complete(true)
                    connection.inputStream.use { input ->
                        fill(piece, input)
                        clean = input.read() < 0 // the connection can be used again
                    }
                }
                // The whole file is on its way. That is fine at the very beginning, when it can be taken as it comes.
                200 -> {
                    if (part.bytes > 0) throw CannotResumeException()
                    synchronized(waiting) { waiting.clear() }
                    connection.inputStream.use { input -> part.pieces.forEach { fill(it, input) } }
                }
                else -> throw HubException(connection.responseCode)
            }
        } finally {
            live -= connection
            if (!clean) connection.disconnect()
        }
    }

    private suspend fun fill(piece: PartFile.Piece, input: InputStream) {
        val buffer = ByteArray(1 shl 17)
        while (!piece.isComplete) {
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), piece.end - piece.next).toInt())
            if (count < 0) throw IOException("The connection ended too early")
            part.write(piece, buffer, count)
            currentCoroutineContext().ensureActive()
        }
    }

    private companion object {
        const val RETRIES = 2

        /** The server may think otherwise in a moment. */
        val BUSY = setOf(408, 425, 429, 500, 502, 503, 504)
    }
}

package com.localmind.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One event of a `text/event-stream`. */
data class SseEvent(val type: String, val data: String)

/** Reads events until the stream ends. */
fun InputStream.sseEvents(): Sequence<SseEvent> = sequence {
    val reader: BufferedReader = bufferedReader()
    var type = "message"
    val data = mutableListOf<String>()
    while (true) {
        val line = reader.readLine() ?: break
        when {
            line.isEmpty() -> {
                if (data.isNotEmpty()) yield(SseEvent(type, data.joinToString("\n")))
                type = "message"
                data.clear()
            }
            line.startsWith(":") -> Unit // keeps the connection alive
            line.startsWith("event:") -> type = line.substring(6).trim()
            line.startsWith("data:") -> data += line.substring(5).removePrefix(" ")
        }
    }
    if (data.isNotEmpty()) yield(SseEvent(type, data.joinToString("\n")))
}

/** The first bytes of a stream; InputStream.readNBytes needs Android 13. */
fun InputStream.readStart(limit: Int): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(16_384)
    while (result.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - result.size()))
        if (count < 0) break
        result.write(buffer, 0, count)
    }
    return result.toByteArray()
}

/** An answer other than 2xx. [body] is its beginning. */
class HttpException(val status: Int, val body: String, val location: String? = null, val challenge: String? = null, val retryAfter: String? = null) : IOException("HTTP $status${if (body.isBlank()) "" else ": ${body.trim().take(300)}"}")

fun open(url: String, method: String, headers: Map<String, String>, readTimeoutMillis: Int): HttpURLConnection {
    val connection = try {
        URI(url).toURL().openConnection() as? HttpURLConnection
    } catch (e: Exception) {
        throw IOException("This is not a valid address: $url", e)
    } ?: throw IOException("Only http and https addresses work")
    connection.requestMethod = method
    connection.connectTimeout = 15_000
    connection.readTimeout = readTimeoutMillis
    headers.forEach(connection::setRequestProperty)
    return connection
}

/** Sends [body] and hands the open answer to [read]. Cancelling the caller breaks the connection. */
suspend fun <T> HttpURLConnection.exchange(body: ByteArray?, read: (HttpURLConnection) -> T): T = suspendCancellableCoroutine { waiting ->
    waiting.invokeOnCancellation { Dispatchers.IO.asExecutor().execute(::disconnect) }
    Dispatchers.IO.asExecutor().execute {
        val result = runCatching {
            if (body != null) {
                doOutput = true
                setFixedLengthStreamingMode(body.size)
                outputStream.use { it.write(body) }
            }
            val status = responseCode
            if (status !in 200..299) {
                val text = errorStream?.use { stream -> stream.readStart(4_000).decodeToString() }.orEmpty()
                throw HttpException(status, text, getHeaderField("Location"), getHeaderField("WWW-Authenticate"), getHeaderField("Retry-After"))
            }
            read(this)
        }
        if (waiting.isActive) result.fold(waiting::resume, waiting::resumeWithException)
    }
}

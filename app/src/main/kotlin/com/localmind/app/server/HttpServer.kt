package com.localmind.app.server

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

class HttpRequest(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray)

/** Writes one answer. */
class HttpResponse(socket: Socket) {
    private val out = socket.getOutputStream().buffered()
    var begun = false
        private set

    fun send(status: Int, type: String, body: String) {
        val bytes = body.encodeToByteArray()
        begin(status, type, bytes.size)
        out.write(bytes)
        out.flush()
    }

    /** Without a [length], the answer ends with the connection. */
    fun begin(status: Int, type: String, length: Int? = null) {
        begun = true
        val head = buildString {
            append("HTTP/1.1 $status ${reasons[status] ?: "Status"}\r\n")
            append("Content-Type: $type\r\n")
            if (length != null) append("Content-Length: $length\r\n")
            append("Cache-Control: no-store\r\nConnection: close\r\n")
            // Pages in a browser may use the server too; without the key they get nothing.
            append("Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: *\r\nAccess-Control-Allow-Methods: GET, POST, OPTIONS\r\n\r\n")
        }
        out.write(head.encodeToByteArray())
        out.flush()
    }

    /** Throws [IOException] when the other side is gone. */
    fun event(data: String) {
        out.write("data: $data\n\n".encodeToByteArray())
        out.flush()
    }

    private companion object {
        val reasons = mapOf(
            200 to "OK", 204 to "No Content", 400 to "Bad Request", 401 to "Unauthorized", 404 to "Not Found", 405 to "Method Not Allowed",
            411 to "Length Required", 413 to "Content Too Large", 429 to "Too Many Requests", 500 to "Internal Server Error", 503 to "Service Unavailable",
        )
    }
}

internal class BadRequest(val status: Int, message: String) : IOException(message)

/** A small web server: one request for each connection. */
class HttpServer(port: Int, inNetwork: Boolean, private val handle: suspend (HttpRequest, HttpResponse) -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slots = Semaphore(8)
    private val socket = ServerSocket()

    /** The real one, also when 0 was asked for. */
    val port: Int get() = socket.localPort

    init {
        socket.reuseAddress = true
        // Not "localhost", which may be the IPv6 address alone.
        val address = if (inNetwork) InetSocketAddress(port) else InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port)
        try {
            socket.bind(address)
        } catch (e: IOException) {
            socket.close()
            throw e
        }
        scope.launch {
            while (true) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    break // closed
                }
                launch { slots.withPermit { serve(client) } }
            }
        }
    }

    private suspend fun serve(client: Socket) = client.use {
        try {
            it.soTimeout = 30_000
            val response = HttpResponse(it)
            try {
                readRequest(BufferedInputStream(it.getInputStream()))?.let { request -> handle(request, response) }
            } catch (e: BadRequest) {
                if (!response.begun) response.send(e.status, "application/json", errorJson(e.message.orEmpty()))
            }
        } catch (_: IOException) {
            // The other side is gone.
        }
    }

    fun close() {
        socket.close()
        scope.cancel()
    }
}

internal const val MAX_BODY = 64_000_000

/** Null when the connection was closed without a request. */
internal fun readRequest(input: InputStream): HttpRequest? {
    val first = input.line() ?: return null
    val parts = first.split(' ')
    if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) throw BadRequest(400, "This is not an HTTP request")
    val headers = mutableMapOf<String, String>()
    while (true) {
        val line = input.line() ?: throw BadRequest(400, "The request is not complete")
        if (line.isEmpty()) break
        if (headers.size >= 100) throw BadRequest(400, "Too many headers")
        headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':', "").trim()
    }
    if ("transfer-encoding" in headers) throw BadRequest(411, "Send a Content-Length")
    val length = headers["content-length"]?.let { it.toLongOrNull() ?: throw BadRequest(400, "Content-Length is not a number") } ?: 0
    if (length < 0 || length > MAX_BODY) throw BadRequest(413, "The request is too large")
    val body = ByteArray(length.toInt())
    var read = 0
    while (read < body.size) {
        val count = input.read(body, read, body.size - read)
        if (count < 0) throw BadRequest(400, "The request is not complete")
        read += count
    }
    return HttpRequest(parts[0], parts[1].substringBefore('?'), headers, body)
}

private fun InputStream.line(): String? {
    val bytes = java.io.ByteArrayOutputStream()
    while (true) {
        when (val byte = read()) {
            -1 -> return if (bytes.size() == 0) null else bytes.toString("UTF-8")
            '\n'.code -> return bytes.toString("UTF-8").removeSuffix("\r")
            else -> bytes.write(byte)
        }
        if (bytes.size() > 16_000) throw BadRequest(400, "A line is too long")
    }
}

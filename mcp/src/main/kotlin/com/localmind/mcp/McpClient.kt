package com.localmind.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** The message is meant for the user. */
open class McpException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The user has to sign in first. [challenge] is what the server said about how. */
class McpSignInException(val challenge: String?, cause: Throwable) : McpException("The server wants you to sign in", cause)

/** Tokens from a sign-in of the user. */
interface TokenSource {
    /** Null when the user is not signed in. */
    suspend fun token(): String?

    /** Replaces a token that the server refuses. Returns null when that is not possible. */
    suspend fun renew(refused: String): String?
}

data class McpTool(
    val name: String,
    val title: String,
    val description: String,
    /** A JSON schema. */
    val inputSchema: JsonObject,
    /** What the server claims; it does not have to be true. */
    val readOnly: Boolean,
)

data class McpResult(val text: String, val isError: Boolean)

/**
 * A connection to one MCP server over Streamable HTTP, or over the older HTTP with SSE when the server knows only that.
 * Connects by itself with the first call, and again when the server has forgotten the session.
 */
class McpClient(
    private val url: String,
    private val headers: Map<String, String>,
    private val clientVersion: String,
    private val timeoutMillis: Long = 60_000,
    private val tokens: TokenSource? = null,
) {
    private val ids = AtomicLong()
    private val connecting = Mutex()
    private var transport: Transport? = null

    /** Changes when the server sends its clients to another address. */
    @Volatile
    private var address = url

    @Volatile
    private var token: String? = null

    /** The name that the server gives itself. */
    var serverName: String = ""
        private set

    suspend fun listTools(): List<McpTool> {
        val tools = mutableListOf<McpTool>()
        var cursor: String? = null
        do {
            val page = request("tools/list", buildJsonObject { cursor?.let { put("cursor", it) } })
            (page["tools"] as? JsonArray)?.mapNotNullTo(tools) { toolFrom(it) }
            cursor = page.text("nextCursor")
        } while (cursor != null && tools.size < MAX_TOOLS)
        return tools
    }

    suspend fun callTool(name: String, arguments: JsonObject): McpResult {
        val result = request("tools/call", buildJsonObject {
            put("name", name)
            put("arguments", arguments)
        })
        return McpResult(textOf(result), (result["isError"] as? JsonPrimitive)?.booleanOrNull == true)
    }

    suspend fun close() {
        val old = connecting.withLock { transport.also { transport = null } }
        try {
            old?.close()
        } catch (_: IOException) {
            // Many servers do not let clients end a session.
        }
    }

    private suspend fun request(method: String, params: JsonObject): JsonObject {
        val before = tokens?.token()
        token = before
        return try {
            attempt(method, params)
        } catch (e: McpSignInException) {
            token = before?.let { tokens?.renew(it) } ?: throw e
            attempt(method, params)
        }
    }

    private suspend fun attempt(method: String, params: JsonObject): JsonObject {
        val used = connected()
        return try {
            used.call(method, params)
        } catch (e: HttpException) {
            // 404 means that the session has ended. Some servers say 400 instead.
            if (e.status !in listOf(400, 404) || !used.hasSession) throw explain(e)
            forget(used)
            try {
                connected().call(method, params)
            } catch (again: IOException) {
                throw explain(again)
            }
        } catch (e: IOException) {
            forget(used)
            throw explain(e)
        }
    }

    private suspend fun forget(used: Transport) = connecting.withLock {
        if (transport === used) transport = null
        used.drop()
    }

    private suspend fun connected(): Transport = connecting.withLock {
        transport ?: try {
            connect()
        } catch (e: IOException) {
            throw explain(e)
        }.also { transport = it }
    }

    private suspend fun connect(): Transport {
        try {
            return connectHere()
        } catch (e: HttpException) {
            // Many people know only the name of the server, and most servers are at this path.
            if (e.status !in NOT_HERE || URI(url).path.orEmpty().trim('/').isNotEmpty()) throw e
            address = URI(url).resolve("/mcp").toString()
            try {
                return connectHere()
            } catch (again: HttpException) {
                if (again.status in listOf(401, 403)) throw again
                address = url
                throw e
            }
        }
    }

    private suspend fun connectHere(): Transport {
        val modern = StreamableHttp()
        try {
            modern.initialize()
            return modern
        } catch (e: HttpException) {
            if (e.status !in NOT_HERE) throw e
            val older = HttpWithSse()
            try {
                older.initialize()
                return older
            } catch (alsoFailed: IOException) {
                older.drop()
                throw e // says more about what is wrong
            } catch (cancelled: CancellationException) {
                older.drop()
                throw cancelled
            }
        }
    }

    private suspend fun Transport.initialize() {
        val result = call("initialize", buildJsonObject {
            put("protocolVersion", PROTOCOL_VERSION)
            putJsonObject("capabilities") {}
            putJsonObject("clientInfo") {
                put("name", "LocalWits")
                put("version", clientVersion)
            }
        })
        version = result.text("protocolVersion") ?: PROTOCOL_VERSION
        val info = result["serverInfo"] as? JsonObject
        serverName = info?.text("title") ?: info?.text("name").orEmpty()
        send(message("notifications/initialized", null, null))
    }

    private suspend fun Transport.call(method: String, params: JsonObject): JsonObject {
        val id = ids.incrementAndGet()
        val answer = try {
            withTimeout(timeoutMillis) { ask(id, message(method, id, params)) }
        } catch (_: TimeoutCancellationException) {
            throw McpException("The server did not answer in time")
        }
        (answer["error"] as? JsonObject)?.let { throw McpException(it.text("message") ?: "The server reported an error") }
        return answer["result"] as? JsonObject ?: throw McpException("The server sent an answer without a result")
    }

    private fun message(method: String, id: Long?, params: JsonObject?) = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id)
        put("method", method)
        if (params != null) put("params", params)
    }

    private fun explain(e: IOException): IOException = when {
        e is McpException -> e
        e is HttpException && e.status == 401 && headers.keys.none { it.equals("Authorization", ignoreCase = true) } -> McpSignInException(e.challenge, e)
        e is HttpException && e.status in listOf(401, 403) -> McpException("The server refuses access (${e.status}). Check the key.", e)
        else -> McpException(e.message ?: "The server cannot be reached", e)
    }

    /** What to answer when the server itself asks for something; null when it does not. */
    private fun answerTo(request: JsonObject): JsonObject? {
        val method = request.text("method") ?: return null
        val id = request["id"] ?: return null
        return buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            if (method == "ping") putJsonObject("result") {} else putJsonObject("error") {
                put("code", -32601)
                put("message", "This client does not support $method")
            }
        }
    }

    private abstract inner class Transport {
        var version: String? = null
        open val hasSession: Boolean get() = false

        /** Sends a request and waits for the answer with its [id]. */
        abstract suspend fun ask(id: Long, message: JsonObject): JsonObject
        abstract suspend fun send(message: JsonObject)

        /** Says goodbye to the server. */
        open suspend fun close() = drop()

        /** Frees everything without talking to the server. */
        open fun drop() = Unit

        protected fun allHeaders(accept: String) = buildMap {
            token?.let { put("Authorization", "Bearer $it") }
            putAll(headers)
            put("Accept", accept)
            put("User-Agent", "LocalWits")
            version?.let { put("MCP-Protocol-Version", it) }
        }
    }

    private inner class StreamableHttp : Transport() {
        @Volatile
        private var session: String? = null
        override val hasSession get() = session != null

        private fun connection(method: String): HttpURLConnection {
            val connection = open(address, method, allHeaders("application/json, text/event-stream"), timeoutMillis.toInt())
            connection.instanceFollowRedirects = false // it would forget the message
            connection.setRequestProperty("Content-Type", "application/json")
            session?.let { connection.setRequestProperty("Mcp-Session-Id", it) }
            return connection
        }

        private suspend fun <T> post(message: JsonObject, read: (HttpURLConnection) -> T): T {
            repeat(MAX_REDIRECTS) {
                try {
                    return connection("POST").exchange(message.toString().encodeToByteArray(), read)
                } catch (e: HttpException) {
                    if (e.status !in listOf(301, 302, 307, 308) || e.location == null) throw e
                    val old = URI(address)
                    val new = old.resolve(e.location)
                    // The keys must not go to another server, nor without encryption.
                    if (new.host != old.host || new.scheme != old.scheme && new.scheme != "https") {
                        throw McpException("The server has moved to $new. Enter that address if you trust it.")
                    }
                    address = new.toString()
                }
            }
            throw McpException("The server sends its clients in circles")
        }

        override suspend fun ask(id: Long, message: JsonObject): JsonObject {
            val questions = mutableListOf<JsonObject>()
            val answer = post(message) { http ->
                http.getHeaderField("Mcp-Session-Id")?.let { session = it }
                http.inputStream.use { stream ->
                    if (http.contentType.orEmpty().startsWith("text/event-stream")) {
                        stream.sseEvents().flatMap { messagesIn(it.data) }.firstOrNull { it.answers(id) || !questions.addQuestion(it) }
                    } else {
                        messagesIn(stream.readBytes().decodeToString()).firstOrNull { it.answers(id) }
                    }
                }
            }
            questions.mapNotNull(::answerTo).forEach { send(it) }
            return answer ?: throw McpException("The server closed the connection without an answer")
        }

        /** Always true, so that the search for the answer goes on. */
        private fun MutableList<JsonObject>.addQuestion(message: JsonObject): Boolean {
            if (message["method"] != null && message["id"] != null) add(message)
            return true
        }

        override suspend fun send(message: JsonObject) = post(message) { it.disconnect() }

        override suspend fun close() {
            if (session != null) withTimeout(5_000) { connection("DELETE").exchange(null) { it.disconnect() } }
        }
    }

    /** The transport of 2024-11-05: answers arrive in one stream that stays open. */
    private inner class HttpWithSse : Transport() {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val endpoint = CompletableDeferred<String>()
        private val waiting = ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>()
        private val stream: Job = scope.launch {
            val end = try {
                open(address, "GET", allHeaders("text/event-stream"), 0).exchange(null) { http ->
                    if (!http.contentType.orEmpty().startsWith("text/event-stream")) throw McpException("This address is not an MCP server")
                    http.inputStream.use { it.sseEvents().forEach(::receive) }
                }
                McpException("The server has closed the connection")
            } catch (e: IOException) {
                e
            }
            endpoint.completeExceptionally(end)
            waiting.values.forEach { it.completeExceptionally(end) }
        }

        private fun receive(event: SseEvent) {
            if (event.type == "endpoint") {
                val target = URI(address).resolve(event.data.trim())
                // The keys must not go to another server.
                if (target.host == URI(url).host && target.scheme == URI(url).scheme) endpoint.complete(target.toString())
                else endpoint.completeExceptionally(McpException("The server points to another server"))
                return
            }
            for (message in messagesIn(event.data)) {
                val id = (message["id"] as? JsonPrimitive)?.longOrNull
                if (message["method"] == null) id?.let(waiting::remove)?.complete(message)
                else answerTo(message)?.let { scope.launch { try { send(it) } catch (_: IOException) { } } }
            }
        }

        override suspend fun ask(id: Long, message: JsonObject): JsonObject {
            val answer = CompletableDeferred<JsonObject>()
            waiting[id] = answer
            try {
                send(message)
                if (stream.isCompleted) throw McpException("The server has closed the connection")
                return answer.await()
            } finally {
                waiting.remove(id)
            }
        }

        override suspend fun send(message: JsonObject) {
            val target = withTimeout(20_000) { endpoint.await() }
            open(target, "POST", allHeaders("application/json, text/event-stream") + ("Content-Type" to "application/json"), timeoutMillis.toInt())
                .exchange(message.toString().encodeToByteArray()) { it.disconnect() }
        }

        override fun drop() = scope.cancel()
    }

    private companion object {
        const val PROTOCOL_VERSION = "2025-06-18"
        const val MAX_TOOLS = 500
        const val MAX_REDIRECTS = 5

        /** What servers answer that do not know this way to connect. */
        val NOT_HERE = listOf(400, 404, 405, 406, 415, 422)
    }
}

private fun JsonObject.answers(id: Long) = this["method"] == null && (this["id"] as? JsonPrimitive)?.contentOrNull == id.toString()

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** One message or, in older versions, a list of them. Anything else is ignored. */
private fun messagesIn(text: String): List<JsonObject> = try {
    if (text.isBlank()) emptyList() else when (val json = Json.parseToJsonElement(text)) {
        is JsonObject -> listOf(json)
        is JsonArray -> json.filterIsInstance<JsonObject>()
        else -> emptyList()
    }
} catch (_: SerializationException) {
    emptyList()
}

private fun toolFrom(json: JsonElement): McpTool? {
    val tool = json as? JsonObject ?: return null
    val name = tool.text("name") ?: return null
    val hints = tool["annotations"] as? JsonObject
    return McpTool(
        name = name,
        title = tool.text("title") ?: hints?.text("title") ?: name,
        description = tool.text("description").orEmpty(),
        inputSchema = tool["inputSchema"] as? JsonObject ?: JsonObject(mapOf("type" to JsonPrimitive("object"))),
        readOnly = (hints?.get("readOnlyHint") as? JsonPrimitive)?.booleanOrNull == true,
    )
}

private fun textOf(result: JsonObject): String {
    val parts = (result["content"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { part ->
        when (val type = part.text("type")) {
            "text" -> part.text("text")
            "resource" -> (part["resource"] as? JsonObject)?.let { it.text("text") ?: "[File ${it.text("uri").orEmpty()}]" }
            "resource_link" -> "[Link ${part.text("uri").orEmpty()} ${part.text("name").orEmpty()}]"
            null -> null
            else -> "[$type, which cannot be shown here]"
        }
    }
    if (parts.any { it.isNotBlank() }) return parts.joinToString("\n")
    val structured = result["structuredContent"]
    return if (structured == null || structured is JsonNull) "" else structured.toString()
}

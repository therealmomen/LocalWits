package com.localmind.mcp

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

private class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String) {
    val json by lazy { if (body.isEmpty()) JsonObject(emptyMap()) else Json.parseToJsonElement(body).jsonObject }
    val rpc get() = json["method"]?.jsonPrimitive?.content
    val id get() = json["id"]
}

/** Speaks just enough HTTP. */
private class TinyServer(private val answer: (Request, OutputStream) -> Unit) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val requests = LinkedBlockingQueue<Request>()
    val url = "http://127.0.0.1:${socket.localPort}/mcp"

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: IOException) { break }
                thread(isDaemon = true) {
                    client.use {
                        val input = it.getInputStream()
                        fun line(): String {
                            val text = StringBuilder()
                            while (true) {
                                val c = input.read()
                                if (c < 0 || c == '\n'.code) return text.toString().trimEnd('\r')
                                text.append(c.toChar())
                            }
                        }
                        val (method, path) = line().split(' ')
                        val headers = generateSequence { line().ifEmpty { null } }.associate { h -> h.substringBefore(':').lowercase() to h.substringAfter(':').trim() }
                        val body = input.readNBytes(headers["content-length"]?.toInt() ?: 0).decodeToString()
                        val request = Request(method, path, headers, body)
                        requests += request
                        try { answer(request, it.getOutputStream()) } catch (_: IOException) { }
                    }
                }
            }
        }
    }

    override fun close() = socket.close()
}

private fun OutputStream.reply(status: Int, type: String = "application/json", body: String = "", extra: String = "") {
    write("HTTP/1.1 $status X\r\nContent-Type: $type\r\nContent-Length: ${body.encodeToByteArray().size}\r\n${extra}Connection: close\r\n\r\n$body".encodeToByteArray())
    flush()
}

private fun result(request: Request, result: String) = """{"jsonrpc":"2.0","id":${request.id},"result":$result}"""

private const val INIT = """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"tiny"}}"""

class McpClientTest {
    private var server: TinyServer? = null

    private fun serve(answer: (Request, OutputStream) -> Unit) = TinyServer(answer).also { server = it }

    @After
    fun close() { server?.close() }

    private fun client(url: String) = McpClient(url, mapOf("Authorization" to "Bearer key"), "1", timeoutMillis = 5_000)

    @Test
    fun `lists all pages of tools and calls one through an event stream`() = runBlocking {
        val server = serve { r, out ->
            when (r.rpc) {
                "initialize" -> out.reply(200, body = result(r, INIT), extra = "Mcp-Session-Id: abc\r\n")
                "tools/list" -> if ("cursor" !in r.body) {
                    out.reply(200, body = result(r, """{"tools":[{"name":"a","description":"A","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}}],"nextCursor":"2"}"""))
                } else out.reply(200, body = result(r, """{"tools":[{"name":"b","title":"Bee"},{"nameless":1}]}"""))
                "tools/call" -> out.reply(
                    200, "text/event-stream; charset=utf-8",
                    ": hello\n\nevent: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\n" +
                        "data: {\"jsonrpc\":\"2.0\",\"id\":${r.id},\"method\":\"ping\"}\n\n" +
                        "data: ${result(r, """{"content":[{"type":"text","text":"sunny ☀"},{"type":"image","data":""}]}""")}\n\n",
                )
                else -> out.reply(202)
            }
        }
        val client = client(server.url)
        val tools = client.listTools()
        assertEquals(listOf("a", "b"), tools.map { it.name })
        assertEquals("Bee", tools[1].title)
        assertTrue(tools[0].readOnly && !tools[1].readOnly)
        assertEquals("tiny", client.serverName)

        val answer = client.callTool("a", buildJsonObject { put("city", "Cairo") })
        assertEquals("sunny ☀\n[image, which cannot be shown here]", answer.text)
        client.close()

        val seen = server.requests.toList()
        assertEquals("only the first request opens a session", 1, seen.count { it.rpc == "initialize" })
        assertTrue(seen.all { it.headers["authorization"] == "Bearer key" })
        val later = seen.filter { it.method == "POST" && it.rpc != "initialize" }
        assertTrue(later.all { it.headers["mcp-session-id"] == "abc" && it.headers["mcp-protocol-version"] == "2025-06-18" })
        assertTrue("answers the ping", seen.any { it.method == "POST" && it.rpc == null && "result" in it.json })
        assertEquals("DELETE", seen.last().method)
    }

    @Test
    fun `starts a new session when the server has forgotten the old one`() = runBlocking {
        var sessions = 0
        val server = serve { r, out ->
            when (r.rpc) {
                "initialize" -> out.reply(200, body = result(r, INIT), extra = "Mcp-Session-Id: s${++sessions}\r\n")
                "tools/list" -> if (r.headers["mcp-session-id"] == "s1") out.reply(404) else out.reply(200, body = result(r, """{"tools":[{"name":"a"}]}"""))
                else -> out.reply(202)
            }
        }
        assertEquals(1, client(server.url).listTools().size)
        assertEquals(2, sessions)
    }

    @Test
    fun `falls back to the older transport`() = runBlocking {
        val events = LinkedBlockingQueue<String>()
        val server = serve { r, out ->
            if (r.method == "GET") {
                out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\nevent: endpoint\ndata: /messages?s=1\n\n".encodeToByteArray())
                out.flush()
                while (true) {
                    out.write("data: ${events.take()}\n\n".encodeToByteArray())
                    out.flush()
                }
            } else if (r.path == "/mcp") out.reply(405) else {
                out.reply(202)
                when (r.rpc) {
                    "initialize" -> events += result(r, INIT.replace("2025-06-18", "2024-11-05"))
                    "tools/call" -> events += result(r, """{"content":[],"structuredContent":{"x":1},"isError":true}""")
                }
            }
        }
        val answer = withTimeout(5_000) { client(server.url).callTool("a", JsonObject(emptyMap())) }
        assertEquals(McpResult("""{"x":1}""", isError = true), answer)
    }

    @Test
    fun `errors say what is wrong`() = runBlocking {
        val refusing = serve { _, out -> out.reply(401, body = "no") }
        try {
            client(refusing.url).listTools()
            fail()
        } catch (e: McpException) {
            assertTrue(e.message, "refuses access" in e.message.orEmpty())
        }
        try {
            McpClient(refusing.url, emptyMap(), "1").listTools()
            fail()
        } catch (_: McpSignInException) {
            // Without a key, signing in may help.
        }
        refusing.close()
        val failing = serve { r, out ->
            if (r.rpc == "initialize") out.reply(200, body = result(r, INIT))
            else out.reply(200, body = """{"jsonrpc":"2.0","id":${r.id ?: JsonPrimitive(0)},"error":{"code":-32602,"message":"Unknown tool"}}""")
        }
        try {
            client(failing.url).callTool("x", JsonObject(emptyMap()))
            fail()
        } catch (e: McpException) {
            assertEquals("Unknown tool", e.message)
        }
    }

    @Test
    fun `follows redirects and finds the usual path`() = runBlocking {
        val server = serve { r, out ->
            when {
                r.path == "/mcp" -> out.reply(307, extra = "Location: /mcp/\r\n")
                r.path != "/mcp/" -> out.reply(404)
                r.rpc == "initialize" -> out.reply(200, body = result(r, INIT))
                r.id == null -> out.reply(202)
                else -> out.reply(200, body = result(r, """{"tools":[{"name":"a"}]}"""))
            }
        }
        assertEquals(listOf("a"), client(server.url).listTools().map { it.name })
        assertEquals("only the name of the server", listOf("a"), client(server.url.removeSuffix("/mcp")).listTools().map { it.name })
        assertTrue(server.requests.filter { it.path == "/mcp/" }.all { it.method == "POST" && it.headers["authorization"] == "Bearer key" })
    }

    @Test
    fun `keys do not follow a redirect to another server`() = runBlocking {
        val server = serve { _, out -> out.reply(307, extra = "Location: http://localhost:1/mcp\r\n") }
        try {
            client(server.url).listTools()
            fail()
        } catch (e: McpException) {
            assertTrue(e.message, "has moved" in e.message.orEmpty())
        }
    }

    @Test
    fun `signs in through the browser and renews the token`() = runBlocking {
        var valid = "one"
        lateinit var base: String
        val server = serve { r, out ->
            val form = r.body.split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
            when (r.path.substringBefore('?')) {
                "/.well-known/oauth-protected-resource/mcp" -> out.reply(200, body = """{"resource":"$base/mcp","authorization_servers":["$base"],"scopes_supported":["read"]}""")
                "/.well-known/oauth-authorization-server" -> out.reply(200, body = """{"issuer":"$base","authorization_endpoint":"$base/a","token_endpoint":"$base/t","registration_endpoint":"$base/r"}""")
                "/r" -> out.reply(201, body = """{"client_id":"me"}""")
                "/t" -> when (form["grant_type"]) {
                    "authorization_code" -> out.reply(if (form["code"] == "c" && form["code_verifier"]!!.length >= 43) 200 else 400, body = """{"access_token":"one","refresh_token":"r1","expires_in":3600}""")
                    else -> { valid = "two"; out.reply(if (form["refresh_token"] == "r1") 200 else 400, body = """{"access_token":"two"}""") }
                }
                else -> when {
                    r.headers["authorization"] != "Bearer $valid" -> out.reply(401, extra = "WWW-Authenticate: Bearer resource_metadata=\"$base/.well-known/oauth-protected-resource/mcp\"\r\n")
                    r.rpc == "initialize" -> out.reply(200, body = result(r, INIT))
                    r.id == null -> out.reply(202)
                    else -> out.reply(200, body = result(r, """{"tools":[{"name":"a"}]}"""))
                }
            }
        }
        base = server.url.removeSuffix("/mcp")
        val oauth = OAuth("Test", "test://back")
        var login: SignIn? = null
        val client = McpClient(server.url, emptyMap(), "1", 5_000, object : TokenSource {
            override suspend fun token() = login?.accessToken
            override suspend fun renew(refused: String) = login?.let { oauth.renew(it) }?.also { login = it }?.accessToken
        })
        val challenge = try { client.listTools(); "" } catch (e: McpSignInException) { e.challenge }
        val attempt = oauth.begin(server.url, challenge)
        val query = java.net.URI(attempt.address).query.split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
        assertEquals(listOf("me", "S256", "read", server.url), listOf("client_id", "code_challenge_method", "scope", "resource").map { query[it] })
        thread {
            fun visit(address: String) = runCatching { java.net.URI(address).toURL().readText() }
            visit("${query["redirect_uri"]}?code=bad&state=wrong") // somebody else
            visit("${query["redirect_uri"]}?code=c&state=${query["state"]}")
        }
        login = SignIn.fromJson(withTimeout(10_000) { attempt.finish() }.toJson())
        assertEquals("one", login?.accessToken)
        assertEquals(listOf("a"), client.listTools().map { it.name })

        valid = "none" // the server forgets the token
        assertEquals(listOf("a"), client.listTools().map { it.name })
        assertEquals("two" to "r1", login?.accessToken to login?.refreshToken)
    }
}

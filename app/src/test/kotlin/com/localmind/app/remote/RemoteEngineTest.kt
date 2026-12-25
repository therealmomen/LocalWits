package com.localmind.app.remote

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.localmind.app.server.BadRequest
import com.localmind.app.server.ChatStream
import com.localmind.app.server.HttpRequest
import com.localmind.app.server.HttpServer
import com.localmind.app.server.readChat
import com.localmind.data.SecretStore
import com.localmind.engine.EngineException
import com.localmind.engine.GenerationRequest
import com.localmind.engine.GenerationStats
import com.localmind.engine.GenerationUpdate
import com.localmind.engine.LoadConfig
import com.localmind.engine.PromptMessage
import com.localmind.engine.PromptMessage.Role
import com.localmind.engine.StopReason
import com.localmind.engine.ToolCall
import com.localmind.engine.ToolSpec
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** The app as a client of its own server: what one side writes, the other has to understand. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RemoteEngineTest {
    private val engine = RemoteEngine(SecretStore(ApplicationProvider.getApplicationContext()))
    private var server: HttpServer? = null
    private var asked: GenerationRequest? = null
    private val weather = ToolSpec("get_weather", "Weather", """{"type":"object","properties":{"city":{"type":"string"}}}""")

    @After
    fun close() {
        server?.close()
    }

    private fun serve(handle: suspend (HttpRequest, com.localmind.app.server.HttpResponse) -> Unit) = runBlocking {
        server = HttpServer(0, inNetwork = false, handle)
        val file = File.createTempFile("model", ".remote").apply { writeText(RemoteModel("1", "http://127.0.0.1:${server!!.port}/v1", "test").toJson()) }
        engine.load(file, LoadConfig()) {}
    }

    /** A server whose model gives these updates. */
    private fun play(vararg updates: GenerationUpdate, stream: Boolean = true) = serve { request, response ->
        if (request.path.endsWith("/models")) return@serve response.send(200, "application/json", """{"data":[{"id":"b"},{"id":"a"}]}""")
        asked = readChat(Json.parseToJsonElement(request.body.decodeToString()).jsonObject, GenerationRequest(emptyList())) { File.createTempFile("picture", ".$it") }
        val format = ChatStream("1", "test", 0)
        if (!stream) return@serve response.send(200, "application/json", format.whole(updates.last()))
        response.begin(200, "text/event-stream")
        response.event(format.begin())
        updates.forEach { update -> format.next(update)?.let(response::event) }
        response.event(format.end(updates.last()))
        response.event(format.usage(updates.last()))
        response.event("[DONE]")
    }

    private fun update(content: String, thinking: String = "", reason: StopReason? = null, calls: List<ToolCall> = emptyList()) =
        GenerationUpdate(content, thinking, GenerationStats(promptTokens = 12, replyTokens = 5), reason, calls)

    private fun ask(request: GenerationRequest) = runBlocking { withTimeout(20_000) { engine.generate(request).last() } }

    @Test
    fun `a conversation survives the way there and back`() {
        play(update("", "Hm"), update("Hel", "Hm"), update("Hello 🐪", "Hm", StopReason.END))
        val picture = File.createTempFile("pic", ".png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val call = ToolCall("7", "get_weather", """{"city":"Cairo"}""")
        val reply = ask(
            GenerationRequest(
                listOf(
                    PromptMessage(Role.SYSTEM, "Be brief"), PromptMessage(Role.USER, "Look", media = listOf(picture)),
                    PromptMessage(Role.ASSISTANT, "", toolCalls = listOf(call)), PromptMessage(Role.TOOL, "31", resultOf = call),
                ),
                maxTokens = 50, stop = listOf("x"), tools = listOf(weather), mustCallTool = true,
            ),
        )
        assertEquals("Hello 🐪", reply.content)
        assertEquals("Hm", reply.thinking)
        assertEquals(StopReason.END, reply.stopReason)
        assertEquals(12, reply.stats.promptTokens)
        assertEquals(5, reply.stats.replyTokens)
        val got = asked!!
        assertEquals(listOf(Role.SYSTEM, Role.USER, Role.ASSISTANT, Role.TOOL), got.messages.map { it.role })
        assertArrayEquals(byteArrayOf(1, 2, 3), got.messages[1].media.single().readBytes())
        assertEquals(call, got.messages[3].resultOf)
        assertEquals(listOf("get_weather"), got.tools.map { it.name })
        assertTrue(got.mustCallTool)
        assertEquals(50, got.maxTokens)
        assertEquals(listOf("x"), got.stop)
    }

    @Test
    fun `tool calls arrive, streamed or not`() {
        val calls = listOf(ToolCall("a", "get_weather", """{"city":"Cairo"}"""), ToolCall("b", "get_weather", "{}"))
        for (stream in listOf(true, false)) {
            server?.close()
            play(update("", reason = StopReason.END, calls = calls), stream = stream)
            assertEquals(calls, ask(GenerationRequest(listOf(PromptMessage(Role.USER, "Weather?")))).toolCalls)
        }
    }

    @Test
    fun `a call that is lost while streaming is asked for as a whole`() {
        val streams = mutableListOf<Boolean>()
        serve { request, response ->
            if (request.path.endsWith("/models")) return@serve response.send(200, "application/json", """{"data":[]}""")
            val stream = Json.parseToJsonElement(request.body.decodeToString()).jsonObject.getValue("stream").toString() == "true"
            streams += stream
            val format = ChatStream("1", "test", 0)
            if (!stream) return@serve response.send(200, "application/json", format.whole(update("", reason = StopReason.END, calls = listOf(ToolCall("a", "get_weather", "{}")))))
            response.begin(200, "text/event-stream")
            response.event(format.begin())
            response.event(format.end(update("", reason = StopReason.END)))
            response.event("[DONE]")
        }
        assertEquals("get_weather", ask(GenerationRequest(listOf(PromptMessage(Role.USER, "Weather?")), tools = listOf(weather))).toolCalls.single().name)
        assertEquals(listOf(true, false), streams)
        streams.clear()
        ask(GenerationRequest(listOf(PromptMessage(Role.USER, "Weather?"))))
        assertEquals("without tools, an empty reply is one", listOf(true), streams)
    }

    @Test
    fun `thoughts within the text are told apart`() {
        play(update("<think>Hm</think>\n\nYes", reason = StopReason.LENGTH))
        val reply = ask(GenerationRequest(listOf(PromptMessage(Role.USER, "?"))))
        assertEquals("Yes", reply.content)
        assertEquals("Hm", reply.thinking)
        assertEquals(StopReason.LENGTH, reply.stopReason)
    }

    @Test
    fun `settings that a server refuses are left out`() {
        val bodies = mutableListOf<String>()
        serve { request, response ->
            if (request.method == "GET") return@serve response.send(404, "text/plain", "")
            bodies += request.body.decodeToString()
            if ("temperature" in bodies.last()) throw BadRequest(400, "no temperature")
            response.send(200, "application/json", """{"choices":[{"message":{"content":"ok"}}]}""")
        }
        assertEquals("ok", ask(GenerationRequest(listOf(PromptMessage(Role.USER, "?")))).content)
        assertEquals(2, bodies.size)
    }

    @Test
    fun `errors are shown and stopping keeps the text`() {
        serve { request, response -> if (request.method == "GET") response.send(200, "application/json", "{}") else throw BadRequest(418, "Too busy") }
        val error = assertThrows(EngineException::class.java) { ask(GenerationRequest(listOf(PromptMessage(Role.USER, "?")))) }
        assertTrue(error.message, "Too busy" in error.message.orEmpty())
        server?.close()

        serve { request, response ->
            if (request.method == "GET") return@serve response.send(200, "application/json", "{}")
            response.begin(200, "text/event-stream")
            try {
                repeat(400) {
                    response.event("""{"choices":[{"delta":{"content":"a"}}]}""")
                    Thread.sleep(25)
                }
            } catch (_: IOException) {
                // stopped
            }
        }
        runBlocking {
            withTimeout(8_000) {
                val updates = engine.generate(GenerationRequest(listOf(PromptMessage(Role.USER, "?"))))
                var last: GenerationUpdate? = null
                updates.collect {
                    last = it
                    if (it.content.length > 3) engine.stop()
                }
                assertEquals(StopReason.USER, last!!.stopReason)
                assertTrue(last!!.content.startsWith("aaaa"))
            }
        }
    }

    @Test
    fun `models are listed`() = runBlocking {
        play(update("", reason = StopReason.END))
        assertEquals(listOf("a", "b"), RemoteEngine.models("http://127.0.0.1:${server!!.port}/v1", null).map { it.id })
    }

    @Test
    fun `addresses are completed`() {
        assertEquals("http://192.168.1.5:11434/v1", apiAddress(" http://192.168.1.5:11434/ "))
        assertEquals("https://api.x.com/v1", apiAddress("https://api.x.com/v1/chat/completions"))
        assertEquals("https://x.com/openai/v2", apiAddress("https://x.com/openai/v2"))
        assertNull(apiAddress("192.168.1.5"))
    }

    private fun httpError(status: Int, retryAfter: String?) = com.localmind.mcp.HttpException(status, "", retryAfter = retryAfter)

    @Test
    fun `waits when a free key has reached its limit, but not for hours`() {
        assertEquals(7L, RemoteEngine.pauseAfter(httpError(429, "6.2"), 0))
        assertEquals(listOf(2L, 4L, 8L), (0..2).map { RemoteEngine.pauseAfter(httpError(503, null), it) })
        assertNull("a day", RemoteEngine.pauseAfter(httpError(429, "86400"), 0))
        assertNull("too often", RemoteEngine.pauseAfter(httpError(429, "1"), 5))
        assertNull("a wrong key", RemoteEngine.pauseAfter(httpError(401, "1"), 0))
    }

    @Test
    fun `a busy server gets the question once more`() {
        var tries = 0
        serve { request, response ->
            if (request.path.endsWith("/models")) return@serve response.send(200, "application/json", """{"data":[]}""")
            if (tries++ == 0) response.send(503, "application/json", "{}")
            else response.send(200, "application/json", """{"choices":[{"message":{"content":"Hi"},"finish_reason":"stop"}]}""")
        }
        assertEquals("Hi", ask(GenerationRequest(listOf(PromptMessage(Role.USER, "Hello")))).content)
        assertEquals(2, tries)
    }

    @Test
    fun `gives back what Gemini and DeepSeek want to see again`() {
        val reply = RemoteReply()
        reply.add(Json.parseToJsonElement("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","extra_content":{"google":{"thought_signature":"S"}},"function":{"name":"f","arguments":"{}"}}]}}]}""").jsonObject)
        val extras = reply.extras()
        val request = GenerationRequest(listOf(PromptMessage(Role.ASSISTANT, "", "because", toolCalls = listOf(ToolCall("c1", "f", "{}")))))
        val text = requestBody("m", request, false, Dialect(thoughts = true, extras = { extras[it] })).toString()
        assertTrue(text, """"extra_content":{"google":{"thought_signature":"S"}}""" in text && """"reasoning_content":"because"""" in text)
        assertTrue("extra_content" !in requestBody("m", request, false).toString())
    }

    @Test
    fun `reads what services tell about their models`() {
        fun info(text: String) = remoteInfo(Json.parseToJsonElement(text).jsonObject)
        assertEquals(
            RemoteInfo("a/b:free", 131072, sees = true, tools = true, free = true, promptPrice = 0.0, replyPrice = 0.0),
            info("""{"id":"a/b:free","context_length":131072,"architecture":{"input_modalities":["text","image"]},"supported_parameters":["tools"],"pricing":{"prompt":"0","completion":"0"}}"""),
        )
        assertEquals(RemoteInfo("groq", 8192), info("""{"id":"groq","context_window":8192}"""))
        assertEquals(RemoteInfo("hf", 9000), info("""{"id":"hf","providers":[{"context_length":null},{"context_length":9000}]}"""))
        assertEquals(RemoteInfo("x", tools = false, promptPrice = 0.1, replyPrice = 0.0), info("""{"id":"x","supported_parameters":["temperature"],"pricing":{"prompt":"0.1","completion":"0"}}"""))
        val llama = """{"models":[{"name":"g.gguf","capabilities":["completion","multimodal"]}],"data":[{"id":"g.gguf","meta":{"n_ctx":4096,"n_ctx_train":131072}}]}"""
        assertEquals(listOf(RemoteInfo("g.gguf", 4096, sees = true)), modelsIn(Json.parseToJsonElement(llama).jsonObject).map { remoteInfo(it.jsonObject) })
    }

    @Test
    fun `models of one service share a key until the last one is gone`() = runBlocking {
        val secrets = SecretStore(ApplicationProvider.getApplicationContext())
        val folder = File.createTempFile("models", "").apply { delete(); mkdirs() }
        val key = RemoteModel.sharedKey("https://x/v1")
        val (a, b) = listOf("a", "b").map { File(folder, "$it.remote").apply { writeText(RemoteModel(it.toString(), "https://x/v1", "m", sharedKey = key).toJson()) } }
        fun secretOf(file: File) = RemoteModel.read(file)?.secret
        assertEquals(key, secretOf(a))
        assertEquals(secretOf(a), secretOf(b))
        assertEquals("remote:old", RemoteModel("old", "https://x/v1", "m").secret)
        assertNull(secrets[key])
    }

    @Test
    fun `services are found by any of their names`() {
        fun found(search: String) = Provider.entries.filter { it.matches(search) }
        assertEquals(listOf(Provider.NVIDIA), found("nim"))
        assertEquals(listOf(Provider.ANTHROPIC), found("Claude"))
        assertEquals(listOf(Provider.OPENROUTER), found("open rou"))
        assertEquals(Provider.entries.toList(), found(""))
    }

    @Test
    fun `counts tokens, money and what is left of the limits`() {
        fun stats(usage: String, model: RemoteModel, headers: Map<String, String> = emptyMap()) = RemoteReply(model).run {
            readLimits(headers::get)
            add(Json.parseToJsonElement("""{"provider":"Host","choices":[{"delta":{"content":"Hi"}}],"usage":$usage}""").jsonObject)
            update(StopReason.END).stats
        }
        val priced = RemoteModel("1", "https://openrouter.ai/api/v1", "m", promptPrice = 1e-6, replyPrice = 2e-6)
        val told = stats(
            """{"prompt_tokens":100,"completion_tokens":50,"cost":0.5,"prompt_tokens_details":{"cached_tokens":40},"completion_tokens_details":{"reasoning_tokens":30}}""",
            priced, mapOf("x-ratelimit-remaining-requests" to "14", "x-ratelimit-limit-requests" to "15"),
        )
        assertEquals(40, told.cachedTokens)
        assertEquals(com.localmind.engine.RemoteStats("OpenRouter", "Host", 30, 0.5, requestsLeft = 14, requestsLimit = 15), told.remote)
        val worked = stats("""{"prompt_tokens":100,"completion_tokens":50}""", priced).remote!!
        assertEquals(2e-4, worked.cost!!, 1e-9)
        assertTrue(worked.costIsEstimate)
        assertNull(stats("""{"prompt_tokens":100,"completion_tokens":50}""", RemoteModel("1", "http://pc:1/v1", "m")).remote!!.cost)

        val totals = com.localmind.data.chat.ReplyTotals() + told + stats("""{"prompt_tokens":1,"completion_tokens":1,"cost":0.25}""", priced)
        assertEquals(listOf(2L, 101L, 51L, 30L), listOf(totals.rounds.toLong(), totals.promptTokens, totals.replyTokens, totals.thinkingTokens))
        assertEquals(0.75, totals.cost!!, 1e-9)
        assertEquals("the limit was told only once", 14L, totals.requestsLeft)
    }
}

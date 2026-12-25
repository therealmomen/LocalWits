package com.localmind.app.remote

import com.localmind.app.privacy.withoutMetadata
import com.localmind.app.privacy.LOCAL_ONLY
import com.localmind.data.settings.Privacy
import com.localmind.data.SecretStore
import com.localmind.engine.Engine
import com.localmind.engine.EngineException
import com.localmind.engine.EngineOption
import com.localmind.engine.GenerationRequest
import com.localmind.engine.GenerationUpdate
import com.localmind.engine.LoadConfig
import com.localmind.engine.LoadedModel
import com.localmind.engine.ModelMetadata
import com.localmind.engine.Senses
import com.localmind.engine.StopReason
import com.localmind.mcp.HttpException
import com.localmind.mcp.exchange
import com.localmind.mcp.open
import com.localmind.mcp.sseEvents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

/** What a service says instead of a reply. */
private class ServiceError(message: String) : IOException(message)

/** Uses models over the network, from any server that speaks the language of OpenAI's chat API. */
class RemoteEngine(private val secrets: SecretStore, private val privacy: suspend () -> Privacy = { Privacy() }) : Engine {
    override val extensions = setOf(RemoteModel.EXTENSION)
    override val options = emptySet<EngineOption>()

    @Volatile
    private var loaded: RemoteModel? = null

    @Volatile
    private var stopped = false

    @Volatile
    private var connection: HttpURLConnection? = null

    /** See [Dialect.extras]. Of the calls since the app was started. */
    private val extras = ConcurrentHashMap<String, JsonElement>()

    private fun read(file: File) = RemoteModel.read(file) ?: throw EngineException("The description of this model is damaged")

    override suspend fun readMetadata(file: File): ModelMetadata = read(file).let {
        ModelMetadata(
            name = it.model, architecture = "remote", quantization = "", parameters = 0, contextLength = it.contextSize, contextBytesPerToken = 0,
            hasChatTemplate = true, supportsTools = it.tools, thinkingLevels = emptyList(), senses = Senses(vision = it.sees),
        )
    }

    override suspend fun readProjector(file: File): Senses = throw EngineException("Models on a server do not need this file")

    override suspend fun load(file: File, config: LoadConfig, onProgress: (Float) -> Unit): LoadedModel {
        checkAllowed()
        val started = System.nanoTime()
        val model = read(file)
        // The lists of the large services are long, and a wrong key shows with the first message anyway.
        if (Provider.entries.none { it.url == model.url }) try {
            models(model.url, secrets[model.secret])
        } catch (e: HttpException) {
            // Some servers have no list. Only a wrong key is sure to be a problem.
            if (e.status in listOf(401, 403)) throw EngineException("The server does not accept the key")
        } catch (e: IOException) {
            throw EngineException("The server cannot be reached: ${e.message}")
        }
        loaded = model
        return LoadedModel(
            description = model.model, contextSize = model.contextSize, threads = 0, thinkingLevels = emptyList(), backend = model.service,
            loadMillis = (System.nanoTime() - started) / 1_000_000, senses = Senses(vision = model.sees),
        )
    }

    private suspend fun checkAllowed() {
        if (privacy().localOnly) throw EngineException(LOCAL_ONLY)
    }

    override fun generate(request: GenerationRequest): Flow<GenerationUpdate> = channelFlow {
        val model = checkNotNull(loaded) { "no model" }
        stopped = false
        checkAllowed()
        val image: (File) -> ByteArray = if (privacy().cleanPhotos) ::withoutMetadata else File::readBytes
        val reply = RemoteReply(model)
        val dialect = Dialect(
            thoughts = model.url in listOf(Provider.DEEPSEEK.url, Provider.MOONSHOT.url),
            extras = { id -> extras[id] ?: extras[id.replace(AGENT_PREFIX, "")] ?: UNSIGNED.takeIf { model.url == Provider.GEMINI.url } },
        )

        suspend fun ask(plain: Boolean, stream: Boolean = true) {
            val body = requestBody(model.model, request, plain, dialect, image, stream).toString().encodeToByteArray()
            val http = open("${model.url}/chat/completions", "POST", headers(model.url, secrets[model.secret]) + ("Content-Type" to "application/json"), READ_TIMEOUT_MILLIS)
            connection = http
            http.exchange(body) { answer ->
                reply.readLimits(answer::getHeaderField)
                if ("event-stream" !in answer.contentType.orEmpty()) {
                    reply.add(parse(answer.inputStream.use { it.readBytes().decodeToString() }))
                    return@exchange
                }
                answer.inputStream.use { stream ->
                    for (event in stream.sseEvents()) {
                        if (event.data == "[DONE]" || stopped) break
                        reply.add(parse(event.data))
                        trySend(reply.update(null))
                    }
                }
            }
        }

        try {
            var plain = false
            var waits = 0
            var breaks = 0
            while (true) {
                try {
                    ask(plain)
                    // Some versions of llama.cpp lose the call of a tool while streaming, and end without a word. The whole reply has it.
                    // Not with the large services, where the user would pay twice.
                    if (reply.isEmpty && !stopped && request.tools.isNotEmpty() && Provider.entries.none { it.url == model.url }) ask(plain, stream = false)
                    break
                } catch (e: HttpException) {
                    val pause = pauseAfter(e, waits)
                    when {
                        stopped -> throw e
                        // Some models refuse settings such as the temperature.
                        e.status in listOf(400, 422) && !plain -> plain = true
                        // Free keys allow only so many questions a minute. The error comes before the first word.
                        pause != null -> {
                            waits++
                            val end = System.nanoTime() + pause * 1_000_000_000L
                            while (System.nanoTime() < end && !stopped) {
                                reply.pauseSeconds = (end - System.nanoTime()) / 1_000_000_000L + 1
                                trySend(reply.update(null))
                                delay(200)
                            }
                            reply.waitedMillis += pause * 1_000
                            reply.pauseSeconds = 0
                            if (stopped) throw e
                        }
                        else -> throw e
                    }
                } catch (e: IOException) {
                    // Phones change between Wi-Fi and the mobile network. Nothing is lost before the first word.
                    if (stopped || !reply.isEmpty || e is ServiceError || breaks++ >= 2) throw e
                    delay(2_000)
                }
            }
        } catch (e: HttpException) {
            if (!stopped) throw EngineException(explained(e))
        } catch (e: IOException) {
            if (!stopped) throw EngineException("The connection to the server broke: ${e.message}")
        } finally {
            connection = null
        }
        extras += reply.extras()
        send(reply.update(if (stopped) StopReason.USER else reply.stopReason))
    }.buffer(Channel.CONFLATED).flowOn(Dispatchers.IO) // every update holds the whole reply

    private fun parse(text: String): JsonObject {
        val json = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: throw IOException("this is not an answer of a chat API")
        when (val error = json["error"]) {
            null -> Unit
            is JsonObject -> throw ServiceError((error["message"] as? JsonPrimitive)?.contentOrNull ?: error.toString())
            is JsonPrimitive -> error.contentOrNull?.let { throw ServiceError(it) }
            else -> throw ServiceError(error.toString())
        }
        return json
    }

    override fun stop() {
        stopped = true
        val open = connection ?: return
        Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext) { open.disconnect() }
    }

    override suspend fun unload() {
        loaded = null
    }

    override suspend fun forget(file: File) {
        val secret = RemoteModel.read(file)?.secret ?: return
        val others = file.parentFile?.listFiles { other -> other != file && other.extension == RemoteModel.EXTENSION }.orEmpty()
        if (others.none { RemoteModel.read(it)?.secret == secret }) secrets[secret] = null
    }

    companion object {
        private const val READ_TIMEOUT_MILLIS = 300_000 // a server may have to load the model first

        private const val MAX_WAITS = 4
        private const val MAX_WAIT_SECONDS = 60L
        private val AGENT_PREFIX = Regex("^agent\\d+-")

        /** For calls that Gemini has not signed, because another model made them or the app was restarted since. */
        private val UNSIGNED = Json.parseToJsonElement("""{"google":{"thought_signature":"skip_thought_signature_validator"}}""")

        private fun headers(url: String, key: String?) = when {
            key.isNullOrEmpty() -> emptyMap()
            // Its list of models knows only this way.
            url == Provider.ANTHROPIC.url -> mapOf("Authorization" to "Bearer $key", "x-api-key" to key, "anthropic-version" to "2023-06-01")
            else -> mapOf("Authorization" to "Bearer $key")
        }

        /** Seconds to wait before the next try, or null when there is no use in it. */
        internal fun pauseAfter(e: HttpException, waits: Int): Long? {
            if (e.status !in listOf(429, 500, 502, 503, 504, 529) || waits >= MAX_WAITS) return null
            val asked = e.retryAfter?.trim()?.toDoubleOrNull()?.let { ceil(it).toLong().coerceAtLeast(1) }
            return if (asked != null) asked.takeIf { it <= MAX_WAIT_SECONDS } else 2L shl waits
        }

        private fun explained(e: HttpException): String = when (e.status) {
            401, 403 -> "The server does not accept the key, or the key may not use this model. (${e.message})"
            402 -> "The account has no credit left. (${e.message})"
            404 -> "The server does not know this model any more. (${e.message})"
            413 -> "The chat is too long for this model or key. Use /compact, or begin a new chat. (${e.message})"
            429 -> "The key has reached its limit. Try again later, or use another model. (${e.message})"
            else -> "The server answered with ${e.message}"
        }

        /** Asks a server which models it has. Throws [IOException]. */
        suspend fun models(url: String, key: String?): List<RemoteInfo> {
            val text = open("$url/models", "GET", headers(url, key), 20_000).exchange(null) { it.inputStream.use { stream -> stream.readBytes().decodeToString() } }
            val json = try {
                // Together sends the list alone.
                Json.parseToJsonElement(text).let { it as? JsonArray ?: (it as? JsonObject)?.let(::modelsIn) }
            } catch (_: SerializationException) {
                null
            } ?: throw IOException("this address does not belong to a chat API")
            return json.mapNotNull { (it as? JsonObject)?.let(::remoteInfo) }.sortedBy { it.id.lowercase() }
        }
    }
}

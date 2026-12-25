package com.localmind.app.server

import kotlinx.serialization.json.contentOrNull
import com.localmind.app.model.Runners
import com.localmind.app.problems.Problems
import android.content.Context
import android.net.ConnectivityManager
import android.os.PowerManager
import android.util.Log
import com.localmind.app.chat.sampling
import com.localmind.app.di.AppScope
import com.localmind.app.model.ModelService
import com.localmind.app.model.RunnerState
import com.localmind.app.remote.text
import com.localmind.data.SecretStore
import com.localmind.data.settings.SettingsRepository
import com.localmind.engine.EngineException
import com.localmind.engine.GenerationRequest
import com.localmind.engine.GenerationUpdate
import com.localmind.engine.StopReason
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ServerStatus {
    data object Off : ServerStatus
    data class On(val address: String) : ServerStatus
    data class Failed(val message: String) : ServerStatus
}

/** Lets other apps and computers use the loaded model through OpenAI's chat API. */
@Singleton
class ApiServer @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:AppScope private val scope: CoroutineScope,
    private val runners: Runners,
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
) {
    private val _status = MutableStateFlow<ServerStatus>(ServerStatus.Off)
    private var server: HttpServer? = null

    // Without it, the processor sleeps soon after the screen goes dark.
    private val awake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocalWits:server")

    val status: StateFlow<ServerStatus> = _status.asStateFlow()

    /** Whoever has it may use the model. Made at the first use. */
    val key: String
        get() = secrets[KEY] ?: newKey()

    fun newKey(): String {
        val bytes = ByteArray(24).also(SecureRandom()::nextBytes)
        return ("lw-" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)).also { secrets[KEY] = it }
    }

    fun start() {
        scope.launch {
            val options = settings.options.first()
            synchronized(this@ApiServer) {
                if (server != null) return@launch
                key // there has to be one before the first request
                _status.value = try {
                    server = HttpServer(options.serverPort, options.serverInNetwork, ::handle)
                    awake.acquire(24 * 60 * 60 * 1000L)
                    ModelService.start(context)
                    ServerStatus.On("http://${if (options.serverInNetwork) networkAddress() ?: "127.0.0.1" else "127.0.0.1"}:${options.serverPort}/v1")
                } catch (e: IOException) {
                    Problems.add("Server of this phone", e.message.orEmpty(), e)
                    ServerStatus.Failed(e.message.orEmpty())
                }
            }
            runners.now().ensureLoaded()
        }
    }

    fun stop() = synchronized(this) {
        server?.close()
        server = null
        if (awake.isHeld) awake.release()
        _status.value = ServerStatus.Off
    }

    /** The address of the phone in the Wi-Fi. */
    private fun networkAddress(): String? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        return connectivity.getLinkProperties(connectivity.activeNetwork)?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address }?.hostAddress
    }

    private suspend fun handle(request: HttpRequest, response: HttpResponse) {
        if (request.method == "OPTIONS") return response.begin(204, "text/plain", 0)
        val given = request.headers["authorization"].orEmpty().removePrefix("Bearer ").trim()
        if (!MessageDigest.isEqual(given.encodeToByteArray(), key.encodeToByteArray())) throw BadRequest(401, "The key is missing or wrong")
        when (request.path.trimEnd('/').removePrefix("/v1")) {
            "/models" -> response.send(200, JSON, models())
            "/chat/completions" -> if (request.method == "POST") chat(request, response) else throw BadRequest(405, "Use POST")
            else -> throw BadRequest(404, "There is only /v1/models and /v1/chat/completions")
        }
    }

    private fun models(): String = buildJsonObject {
        put("object", "list")
        putJsonArray("data") {
            for (ready in runners.all.mapNotNull { it.state.value as? RunnerState.Ready }) {
                add(buildJsonObject {
                    put("id", ready.model.name)
                    put("object", "model")
                    put("owned_by", "localwits")
                    put("context_length", ready.info.contextSize)
                })
            }
        }
    }.toString()

    private suspend fun chat(request: HttpRequest, response: HttpResponse) {
        val json = try {
            Json.parseToJsonElement(request.body.decodeToString()) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: throw BadRequest(400, "The body is not a JSON object")

        val wanted = (json["model"] as? JsonPrimitive)?.contentOrNull
        val runner = runners.all.find { (it.state.value as? RunnerState.Ready)?.model?.name == wanted } ?: runners.now()
        val files = mutableListOf<File>()
        // The chat of the user or another client may be using the model.
        withTimeoutOrNull(WAIT_MILLIS) {
            while (!runner.reserve()) runner.busy.first { !it }
        } ?: throw BadRequest(429, "The model is busy")
        try {
            val ready = runner.state.value as? RunnerState.Ready ?: throw BadRequest(503, "No model is loaded in LocalWits")
            val own = runner.settingsFor(ready.model)
            val defaults = GenerationRequest(
                emptyList(), sampling(own, ready.info.recommended), own.thinkingLevel?.nearestOf(ready.info.thinkingLevels), own.maxTokens ?: 0, own.stop.orEmpty(),
            )
            val chat = readChat(json, defaults) { extension -> File.createTempFile("server", ".$extension", context.cacheDir).also(files::add) }
            if (files.isNotEmpty() && !ready.info.senses.vision) throw BadRequest(400, "This model cannot see pictures")
            val stream = ChatStream("chatcmpl-${UUID.randomUUID()}", ready.model.name, System.currentTimeMillis() / 1000)
            val replies = ready.engine.generate(chat)

            if ((json["stream"] as? JsonPrimitive)?.booleanOrNull != true) {
                return response.send(200, JSON, stream.whole(replies.last()))
            }
            // The first update shows whether the engine accepts the request at all.
            var last: GenerationUpdate? = null
            replies.onEach { update ->
                if (!response.begun) {
                    response.begin(200, "text/event-stream")
                    response.event(stream.begin())
                }
                last = update
                stream.next(update)?.let(response::event)
            }.last()
            val end = last ?: GenerationUpdate("", "", com.localmind.engine.GenerationStats(), StopReason.END)
            response.event(stream.end(end))
            if (((json["stream_options"] as? JsonObject)?.get("include_usage") as? JsonPrimitive)?.booleanOrNull == true) response.event(stream.usage(end))
            response.event("[DONE]")
        } catch (e: EngineException) {
            if (response.begun) response.event(errorJson(e.message.orEmpty())) else throw BadRequest(500, e.message.orEmpty())
        } catch (e: IOException) {
            if (e !is BadRequest) Log.i("ApiServer", "client gone: ${e.message}")
            throw e
        } finally {
            files.forEach { it.delete() }
            runner.release()
        }
    }

    private companion object {
        const val JSON = "application/json"
        const val KEY = "server"
        const val WAIT_MILLIS = 120_000L
    }
}

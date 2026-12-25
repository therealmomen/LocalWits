package com.localmind.app.agent

import com.localmind.app.privacy.isOnThisPhone
import com.localmind.app.privacy.LOCAL_ONLY
import com.localmind.app.problems.Problems
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import com.localmind.app.BuildConfig
import com.localmind.app.di.AppScope
import com.localmind.data.SecretStore
import com.localmind.data.agent.KnownTool
import com.localmind.data.agent.McpServer
import com.localmind.data.settings.SettingsRepository
import com.localmind.engine.ToolSpec
import com.localmind.mcp.McpClient
import com.localmind.mcp.McpException
import com.localmind.mcp.McpSignInException
import com.localmind.mcp.OAuth
import com.localmind.mcp.SignIn
import com.localmind.mcp.TokenSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** How the last contact with a server went. */
sealed interface ServerState {
    data object Connecting : ServerState
    data object Connected : ServerState
    data class Failed(val message: String) : ServerState

    /** [challenge] is what the server said about how to sign in. */
    data class NeedsSignIn(val challenge: String?) : ServerState

    /** The user is in the browser. */
    data object SigningIn : ServerState
}

/** The MCP servers of the user, and the open connections to them. */
@Singleton
class McpServers @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:AppScope private val scope: CoroutineScope,
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
) {
    private val oauth = OAuth("LocalWits", backLink = "localwits://back")
    private var signingIn: Job? = null
    private val renewing = Mutex()
    private val clients = mutableMapOf<String, McpClient>() // guarded by itself
    private val failures = ConcurrentHashMap<String, Long>() // when, in nanoseconds
    private val _states = MutableStateFlow<Map<String, ServerState>>(emptyMap())

    val states: StateFlow<Map<String, ServerState>> = _states.asStateFlow()

    fun headersOf(server: McpServer): Map<String, String> =
        secrets[server.secret]?.let { Json.decodeFromString<Map<String, String>>(it) }.orEmpty()

    fun add(name: String, url: String, headers: Map<String, String>) {
        val server = McpServer(UUID.randomUUID().toString().take(8), name, url)
        scope.launch {
            storeHeaders(server, headers)
            settings.changeAgent { it.copy(servers = it.servers + server) }
            refresh(server)
        }
    }

    fun change(server: McpServer, name: String, url: String, headers: Map<String, String>) {
        scope.launch {
            disconnect(server.id)
            if (url != server.url) secrets[server.login] = null // it must not go to another server
            storeHeaders(server, headers)
            settings.changeAgent { all -> all.withServer(server.id) { it.copy(name = name, url = url) } }
            refresh(server.copy(name = name, url = url))
        }
    }

    private fun storeHeaders(server: McpServer, headers: Map<String, String>) {
        secrets[server.secret] = if (headers.isEmpty()) null else Json.encodeToString(headers)
    }

    fun remove(server: McpServer) {
        scope.launch {
            settings.changeAgent { all ->
                all.copy(
                    servers = all.servers.filter { it.id != server.id },
                    alwaysAllowed = all.alwaysAllowed.filterNot { it.startsWith("${server.id}/") }.toSet(),
                )
            }
            secrets[server.secret] = null
            secrets[server.login] = null
            _states.update { it - server.id }
            disconnect(server.id)
        }
    }

    private suspend fun disconnect(id: String) {
        synchronized(clients) { clients.remove(id) }?.close()
    }

    /** Asks a server which tools it has. */
    suspend fun refresh(server: McpServer) {
        if (isBlocked(server)) {
            disconnect(server.id)
            _states.update { it + (server.id to ServerState.Failed(LOCAL_ONLY)) }
            return
        }
        _states.update { it + (server.id to ServerState.Connecting) }
        val state = try {
            val tools = client(server).listTools().map { KnownTool(it.name, it.title, it.description, it.inputSchema.toString()) }
            settings.changeAgent { all -> all.withServer(server.id) { it.copy(tools = tools) } }
            failures.remove(server.id)
            ServerState.Connected
        } catch (e: McpSignInException) {
            failures[server.id] = System.nanoTime()
            ServerState.NeedsSignIn(e.challenge)
        } catch (e: IOException) {
            failures[server.id] = System.nanoTime()
            Problems.add("Server ${server.name}", e.message.orEmpty(), e)
            ServerState.Failed(e.message.orEmpty())
        }
        _states.update { it + (server.id to state) }
    }

    /** "Local only" leaves the servers that run on this phone. */
    private suspend fun isBlocked(server: McpServer) = settings.options.first().privacy.localOnly && !isOnThisPhone(server.url)

    /** Forgets the keys that open connections still know. */
    suspend fun disconnectAll() = synchronized(clients) { clients.keys.toList() }.forEach { disconnect(it) }

    /** Begins anew with all servers. */
    suspend fun reconnect() {
        for (server in settings.agent.first().servers.filter { it.enabled }) {
            disconnect(server.id)
            refresh(server)
        }
    }

    /** Lets the user sign in through the browser. */
    fun signIn(server: McpServer) {
        val challenge = (states.value[server.id] as? ServerState.NeedsSignIn)?.challenge
        signingIn?.cancel()
        signingIn = scope.launch {
            if (isBlocked(server)) return@launch refresh(server)
            _states.update { it + (server.id to ServerState.SigningIn) }
            try {
                oauth.begin(server.url, challenge).use { attempt ->
                    context.startActivity(Intent(Intent.ACTION_VIEW, attempt.address.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    secrets[server.login] = attempt.finish().toJson()
                }
                disconnect(server.id)
                refresh(server)
            } catch (e: IOException) {
                Problems.add("Sign-in at ${server.name}", e.message.orEmpty(), e)
                _states.update { it + (server.id to ServerState.Failed(e.message.orEmpty())) }
            } catch (_: ActivityNotFoundException) {
                _states.update { it + (server.id to ServerState.Failed("There is no browser to sign in with")) }
            } catch (e: CancellationException) {
                _states.update { it + (server.id to ServerState.NeedsSignIn(challenge)) }
                throw e
            }
        }
    }

    /** The token from the sign-in, renewed in time. */
    private inner class Login(private val server: McpServer) : TokenSource {
        private fun stored() = secrets[server.login]?.let(SignIn::fromJson)

        override suspend fun token(): String? {
            val current = stored() ?: return null
            val old = current.expiresAt?.let { it - System.currentTimeMillis() < 30_000 } == true
            return if (old) renew(current.accessToken) ?: current.accessToken else current.accessToken
        }

        override suspend fun renew(refused: String): String? = renewing.withLock {
            val current = stored() ?: return null
            if (current.accessToken != refused) return current.accessToken // another call was faster
            val new = oauth.renew(current) ?: return null
            secrets[server.login] = new.toJson()
            new.accessToken
        }
    }

    /** The tools of all servers that are switched on. Servers whose tools are not known yet are asked now, but not at every message. */
    suspend fun tools(): List<AgentTool> {
        settings.agent.first().servers.filter { it.enabled && it.tools.isEmpty() && failures[it.id].let { failed -> failed == null || System.nanoTime() - failed > RETRY_NANOS } }.forEach { refresh(it) }
        // Servers may have got other tools since the last time. That can wait for the next message.
        settings.agent.first().servers.filter { it.enabled && it.id !in states.value }.forEach { scope.launch { refresh(it) } }
        return settings.agent.first().servers.filter { it.enabled && !isBlocked(it) }.flatMap { server ->
            server.tools.filter { it.name !in server.disabledTools }.map { McpServerTool(server, it) }
        }
    }

    /** Searches with a search service that the user has added, whatever its tool is called. Null when there is none. */
    suspend fun search(query: String, count: Int): Pair<String, String>? {
        val server = settings.agent.first().servers.find { it.enabled && !isBlocked(it) && isSearchService(it) && searchTool(it) != null } ?: return null
        val tool = checkNotNull(searchTool(server))
        val schema = readObject(tool.schema)?.get("properties") as? JsonObject
        val arguments = buildJsonObject {
            put("query", query)
            listOf("max_results", "num_results", "numResults", "count", "limit").find { schema?.containsKey(it) == true }?.let { put(it, count) }
        }
        return server.name to McpServerTool(server, tool).run(arguments).text
    }

    private fun searchTool(server: McpServer): KnownTool? =
        server.tools.filter { it.name !in server.disabledTools && readObject(it.schema)?.get("properties").let { all -> all is JsonObject && "query" in all } }
            .let { tools -> tools.find { it.name.lowercase().endsWith("search") } ?: tools.find { "search" in it.name.lowercase() && "research" !in it.name.lowercase() } }

    private fun client(server: McpServer): McpClient = synchronized(clients) {
        clients.getOrPut(server.id) { McpClient(server.url, headersOf(server), BuildConfig.VERSION_NAME, tokens = Login(server)) }
    }

    private inner class McpServerTool(private val server: McpServer, private val tool: KnownTool) : AgentTool {
        override val key = server.keyOf(tool.name)
        override val title = "${server.name}: ${tool.title}"
        override val stepsBack = isSearchService(server)
        override val spec = ToolSpec(
            name = tool.name.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64),
            // Some servers write pages; that would fill the context of a small model.
            description = tool.description.take(MAX_DESCRIPTION),
            parameters = tool.schema,
        )

        override suspend fun run(arguments: JsonObject): ToolOutput {
            if (isBlocked(server)) throw ToolException(LOCAL_ONLY)
            val result = try {
                client(server).callTool(tool.name, arguments)
            } catch (e: McpSignInException) {
                _states.update { it + (server.id to ServerState.NeedsSignIn(e.challenge)) }
                throw ToolException("The user has to sign in to ${server.name} on the Agents page first")
            } catch (e: McpException) {
                throw ToolException(e.message.orEmpty())
            }
            if (result.isError) throw ToolException(result.text.ifBlank { "The tool failed without saying why" })
            return ToolOutput(result.text.ifBlank { "Done, without any output" })
        }
    }

    private fun isSearchService(server: McpServer): Boolean {
        val host = server.url.toUri().host ?: return false
        return SEARCH_SERVICES.any { host == it || host.endsWith(".$it") }
    }

    private companion object {
        /** What they are for, the app's own web search does with their help. */
        val SEARCH_SERVICES = listOf("tavily.com", "exa.ai", "brave.com", "you.com", "linkup.so", "perplexity.ai")
        const val MAX_DESCRIPTION = 1_000
        const val RETRY_NANOS = 60_000_000_000L
    }
}

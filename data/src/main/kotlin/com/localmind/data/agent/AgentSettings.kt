package com.localmind.data.agent

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** How far the model may go on its own. */
enum class Autonomy {
    /** The user approves every call. */
    ASK,

    /** Tools in [AgentSettings.alwaysAllowed] run at once, the user approves the others. */
    CHOSEN,

    /** Everything runs without questions. */
    FULL,
}

/** A tool as it was when the server was asked last. */
@Serializable
data class KnownTool(
    val name: String,
    val title: String = name,
    val description: String = "",
    /** A JSON schema. */
    val schema: String = """{"type":"object"}""",
)

/** An MCP server of the user. Its headers, which hold the keys, are in the [com.localmind.data.SecretStore]. */
@Serializable
data class McpServer(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val tools: List<KnownTool> = emptyList(),
    val disabledTools: Set<String> = emptySet(),
) {
    /** The name of its entry in the [com.localmind.data.SecretStore]. */
    val secret get() = "mcp:$id"

    /** The same for what a sign-in through the browser has brought. */
    val login get() = "mcp-login:$id"

    /** Identifies one of its tools among all tools of the app. */
    fun keyOf(tool: String) = "$id/$tool"
}

/** A task with a name, that the user starts from the home screen without a chat. */
@Serializable
data class Routine(val id: String, val name: String, val task: String)

/** A search source the user added. [url] may hold {q}, where the question goes. */
@Serializable
data class OwnSource(val name: String, val url: String)

@Serializable
data class AgentSettings(
    val autonomy: Autonomy = Autonomy.CHOSEN,
    /** Rounds of tool calls in one reply; 0 means no limit. */
    val maxSteps: Int = 10,
    /** Keys of tools that are part of the app. */
    val disabledTools: Set<String> = emptySet(),
    /** Keys of tools; those of servers are from [McpServer.keyOf]. */
    val alwaysAllowed: Set<String> = emptySet(),
    val servers: List<McpServer> = emptyList(),
    /** Whether the model gets tools that control the phone. */
    val shizuku: Boolean = false,
    /** Ids of skills. */
    val disabledSkills: Set<String> = emptySet(),
    /** Facts about the user from versions before 0.14, until they are in the database. */
    val memory: List<String> = emptyList(),
    val useMemory: Boolean = true,
    /** Whether the user is asked before a model remembers or forgets something. */
    val askToRemember: Boolean = false,
    /** Who searches the web: "builtin", "tavily", "brave", "you", "server", or empty for the best that is set up. */
    val searchWith: String = "",
    /** Names of the free sources that the search does not ask. */
    val searchWithout: Set<String> = emptySet(),
    /** Whether the search reads the page that fits best, and not only the excerpts. */
    val searchReadsPage: Boolean = true,
    val ownSources: List<OwnSource> = emptyList(),
    /** What the model may use of the user's own things: names of areas such as CALENDAR. Android has to allow each one too. */
    val personal: Set<String> = setOf("REMINDERS"),
    val routines: List<Routine> = emptyList(),
    /** Tells the model about all tools at once, instead of those that fit. */
    val allTools: Boolean = false,
    /** Always written. Where it is missing, "Allow" still counted as "Always allow" for the web, so the user is asked again. */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val webAskedAnew: Boolean = true,
) {
    fun mayRunAtOnce(key: String) = autonomy == Autonomy.FULL || (autonomy == Autonomy.CHOSEN && key in alwaysAllowed)

    fun withServer(id: String, change: (McpServer) -> McpServer) =
        copy(servers = servers.map { if (it.id == id) change(it) else it })

    fun toJson(): String = json.encodeToString(this)

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

        /** Unreadable settings count as none. */
        fun fromJson(text: String?): AgentSettings = try {
            if (text.isNullOrEmpty()) AgentSettings()
            else json.decodeFromString<AgentSettings>(text).let { if ("\"webAskedAnew\"" in text) it else it.copy(alwaysAllowed = it.alwaysAllowed - "web_search" - "read_web_page") }
        } catch (_: SerializationException) {
            AgentSettings()
        }
    }
}

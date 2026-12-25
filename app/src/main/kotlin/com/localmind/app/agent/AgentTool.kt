package com.localmind.app.agent

import com.localmind.data.chat.ToolPage
import com.localmind.engine.ToolSpec
import kotlinx.serialization.json.JsonObject

/** What went wrong, told to the model and shown to the user. */
class ToolException(message: String) : Exception(message)

/** What a tool gives back: [text] for the model, a picture in base64 and a page for the user. */
class ToolOutput(val text: String, val image: String? = null, val page: ToolPage? = null)

/** Something the model can do. */
interface AgentTool {
    /** Identifies the tool in the settings. */
    val key: String
    val spec: ToolSpec

    /** For the user. */
    val title: String

    /** Whether it only reads something that is not private. Such tools run without questions unless the user wants them all. */
    val harmless: Boolean get() = false

    /** Whether doing it a second time with the same arguments would be a mistake, such as a second alarm. */
    val once: Boolean get() = false

    /** Whether the user wants to be asked each time, however free the model is otherwise. */
    val alwaysAsk: Boolean get() = false

    /** Whether the app has a better tool for the same, so that this one is only for users who name it. */
    val stepsBack: Boolean get() = false

    /** How long it may take. */
    val timeoutMillis: Long get() = TOOL_TIMEOUT_MILLIS

    /** What "always allow" stands for. It may be less than the whole tool. */
    fun keyFor(arguments: JsonObject): String = key

    /** The arguments have the types that [spec] asks for. Throws [ToolException]. */
    suspend fun run(arguments: JsonObject): ToolOutput
}

/** A tool that is part of the app. */
class BuiltInTool(
    name: String,
    override val title: String,
    description: String,
    parameters: String = NO_PARAMETERS,
    override val harmless: Boolean = false,
    override val once: Boolean = false,
    override val timeoutMillis: Long = TOOL_TIMEOUT_MILLIS,
    override val alwaysAsk: Boolean = false,
    private val action: suspend (JsonObject) -> String,
) : AgentTool {
    override val key = name
    override val spec = ToolSpec(name, description, parameters)

    override suspend fun run(arguments: JsonObject) = ToolOutput(action(arguments))
}

/** The shell has a limit of its own, of at most 300 seconds. */
private const val TOOL_TIMEOUT_MILLIS = 320_000L

const val NO_PARAMETERS = """{"type":"object","properties":{}}"""

/** A JSON schema: each entry is name, type and description; names that end in "?" are optional. */
fun parameters(vararg entries: Triple<String, String, String>): String = buildString {
    append("""{"type":"object","properties":{""")
    entries.joinTo(this) { (name, type, description) ->
        """"${name.removeSuffix("?")}":{"type":"$type","description":"${description.replace("\"", "\\\"")}"}"""
    }
    append("""},"required":[""")
    entries.filterNot { it.first.endsWith("?") }.joinTo(this) { "\"${it.first}\"" }
    append("]}")
}

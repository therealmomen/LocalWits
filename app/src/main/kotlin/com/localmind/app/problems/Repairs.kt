package com.localmind.app.problems

import com.localmind.app.model.Runners
import com.localmind.app.agent.McpServers
import com.localmind.app.agent.ToolException
import com.localmind.app.di.AppScope
import com.localmind.app.model.ModelLibrary
import com.localmind.data.settings.AppOptions
import com.localmind.data.settings.ModelSettings
import com.localmind.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import javax.inject.Inject
import javax.inject.Singleton

/** The few settings that a model may change. Permissions, keys, servers and instructions are not among them. */
internal sealed interface Allowed {
    class Whole(val range: LongRange) : Allowed
    class Decimal(val range: ClosedFloatingPointRange<Double>) : Allowed
    class Word(vararg val words: String) : Allowed

    /** The value as it is stored, or null when it is not allowed. */
    fun read(value: String): JsonPrimitive? = when (this) {
        is Whole -> value.toDoubleOrNull()?.takeIf { it % 1.0 == 0.0 }?.toLong()?.takeIf { it in range }?.let(::JsonPrimitive)
        is Decimal -> value.toDoubleOrNull()?.takeIf { it in range }?.let(::JsonPrimitive)
        is Word -> words.find { it.equals(value, ignoreCase = true) }?.let { if (it == "true" || it == "false") JsonPrimitive(it == "true") else JsonPrimitive(it) }
    }

    fun describe(): String = when (this) {
        is Whole -> "${range.first} to ${range.last}"
        is Decimal -> "${range.start} to ${range.endInclusive}"
        is Word -> words.joinToString(", ")
    }
}

/** These take effect when the model is loaded again. */
internal val loadSettings = mapOf(
    "contextSize" to Allowed.Whole(512L..131_072L), "processor" to Allowed.Word("AUTO", "GPU", "CPU"), "threads" to Allowed.Whole(0L..16L),
    "batchSize" to Allowed.Whole(32L..4_096L), "flashAttention" to Allowed.Word("AUTO", "ON", "OFF"), "compressContext" to Allowed.Word("true", "false"), "guessAhead" to Allowed.Word("true", "false"),
)
internal val replySettings = mapOf(
    "temperature" to Allowed.Decimal(0.0..10.0), "topK" to Allowed.Whole(0L..1_000L), "topP" to Allowed.Decimal(0.0..1.0), "minP" to Allowed.Decimal(0.0..1.0),
    "repeatPenalty" to Allowed.Decimal(0.5..2.0), "maxTokens" to Allowed.Whole(0L..131_072L),
    "thinkingLevel" to Allowed.Word("OFF", "MINIMAL", "LOW", "MEDIUM", "HIGH", "MAX"),
)
internal val optionSettings = mapOf(
    "batteryMode" to Allowed.Word("AUTO", "ON", "OFF"), "unloadAfterMinutes" to Allowed.Whole(0L..1_440L), "readAloud" to Allowed.Word("true", "false"),
    "smoothScreen" to Allowed.Word("true", "false"),
)

/** [json] with another value for [name]; "default" removes it. Throws [ToolException] for what is not allowed. */
internal fun changed(json: String, name: String, value: String, allowed: Allowed): String {
    val old: Map<String, JsonElement> = Json.parseToJsonElement(json).jsonObject
    if (value.equals("default", ignoreCase = true)) return JsonObject(old - name).toString()
    val new = allowed.read(value.trim()) ?: throw ToolException("\"$value\" is not possible for $name. It can be default or ${allowed.describe()}")
    return JsonObject(old + (name to new)).toString()
}

/** What a model may do to repair the app that it runs in. */
@Singleton
class Repairs @Inject constructor(
    private val settings: SettingsRepository,
    private val library: ModelLibrary,
    private val runners: Runners,
    private val servers: McpServers,
    @param:AppScope private val scope: CoroutineScope,
) {
    suspend fun set(name: String, value: String): String {
        val known = loadSettings + replySettings + optionSettings
        val key = known.keys.find { it.equals(name.replace("_", "").trim(), ignoreCase = true) }
            ?: throw ToolException("There is no setting \"$name\" that you may change. These are possible: " + known.entries.joinToString("; ") { (key, allowed) -> "$key (${allowed.describe()})" })
        if (key in optionSettings) {
            val before = settings.options.first().toJson()
            val after = changed(before, key, value, optionSettings.getValue(key))
            settings.changeOptions { AppOptions.fromJson(changed(it.toJson(), key, value, optionSettings.getValue(key))) }
            return "$key was ${valueIn(before, key)} and is now ${valueIn(after, key)}"
        }
        val runner = runners.now()
        val model = runner.currentModel.first() ?: throw ToolException("There is no model")
        val before = ModelSettings.fromJson(library.find(model.id)?.settings).toJson()
        val after = changed(before, key, value, known.getValue(key))
        library.setSettings(model.id, ModelSettings.fromJson(after))
        return "$key of ${model.name} was ${valueIn(before, key)} and is now ${valueIn(after, key)}." + if (key in loadSettings) " It takes effect after reload_model." else ""
    }

    private fun valueIn(json: String, key: String) = Json.parseToJsonElement(json).jsonObject[key]?.toString()?.trim('"')?.takeIf { it != "null" } ?: "default"

    /** The model cannot be exchanged while it writes, so this happens after its reply. */
    suspend fun reloadModel(): String {
        val runner = runners.now()
        val model = runner.currentModel.first() ?: throw ToolException("There is no model")
        runner.memoryWarning(model)?.let { throw ToolException("With these settings the model needs about ${it.needed / 1_000_000} MB, but only ${it.free / 1_000_000} MB are free. Choose a smaller contextSize.") }
        scope.launch {
            runner.busy.first { !it }
            library.find(model.id)?.let { runner.load(it) }
        }
        return "${model.name} will be loaded again right after your answer. Finish your answer now."
    }

    suspend fun reconnectServers(): String {
        servers.reconnect()
        return "Tried again. Read the problems once more to see the state of each server."
    }
}

package com.localmind.data.chat

import androidx.room.TypeConverter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A round within a reply: what the model wrote, and the tools it called before it went on. */
@Serializable
data class AgentStep(val content: String = "", val thinking: String = "", val calls: List<ToolRecord> = emptyList())

/** A page of a skill. [ratio] is its width divided by its height. */
@Serializable
data class ToolPage(val skill: String, val url: String, val ratio: Float)

/** One call of a tool. */
@Serializable
data class ToolRecord(
    val id: String,
    /** As the model knows it. */
    val name: String,
    /** For the user. */
    val title: String = name,
    /** A JSON object. */
    val arguments: String = "{}",
    val state: State = State.WAITING,
    val result: String = "",
    val millis: Long = 0,
    /** What the tool shows to the user. */
    val page: ToolPage? = null,
) {
    enum class State {
        /** For the user to approve it, or for its turn. */
        WAITING,
        RUNNING,
        DONE,
        FAILED,
        DENIED,
    }
}

internal class AgentStepConverter {
    @TypeConverter
    fun toText(steps: List<AgentStep>): String = Json.encodeToString(steps)

    @TypeConverter
    fun fromText(text: String): List<AgentStep> = json.decodeFromString(text)

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}

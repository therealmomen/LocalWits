package com.localmind.data.settings

import com.localmind.engine.ThinkingLevel
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class BatteryMode {
    /** While Android saves power, or the battery is low. */
    AUTO,
    ON,
    OFF,
}

/** Everything here is off until the user wants it, except the question before a chat leaves the phone. */
@Serializable
data class Privacy(
    /** Opens the app only with a fingerprint, a face or the lock of the phone. */
    val appLock: Boolean = false,
    /** How long the app stays open in the background; 0 locks at once, [AT_RESTART] only when the app starts anew. */
    val lockAfterMinutes: Int = 0,
    /** Blocks services, web tools and MCP servers that are not on this phone. */
    val localOnly: Boolean = false,
    /** Asks before a chat with messages that no service has seen goes to one. */
    val askBeforeCloud: Boolean = true,
    /** Keeps the memory, documents and earlier chats from services. */
    val cloudWithoutMemory: Boolean = false,
    val warnOfSecrets: Boolean = false,
    val cleanPhotos: Boolean = false,
    val hideScreen: Boolean = false,
    val hideNotificationText: Boolean = false,
    val quietKeyboard: Boolean = false,
    val startPrivate: Boolean = false,
    /** Deletes chats that have not changed for so long; 0 keeps them. */
    val deleteChatsAfterDays: Int = 0,
) {
    companion object {
        const val AT_RESTART = -1
    }
}

/** What searches the documents and old chats on the phone. Several together find more; without any, models cannot search. */
@Serializable
data class SearchOptions(
    /** By words, with the index of SQLite. */
    val words: Boolean = true,
    /** Also words with other or wrong letters. */
    val spelling: Boolean = false,
    /** By meaning, with sqlite-vec and a small model that has to be downloaded. */
    val meaning: Boolean = false,
) {
    val any: Boolean get() = words || spelling || meaning

    /** Switches what [text] names, for example "meaning", "words off", "spelling on", "all" or "off". */
    fun switched(text: String): SearchOptions {
        val said = text.lowercase().split(Regex("[^a-z]+")).toSet()
        val to = if ("off" in said) false else if ("on" in said) true else null
        fun new(now: Boolean, vararg names: String) = if (names.any { it in said }) to ?: !now else now
        val named = said.any { it in setOf("word", "words", "fts", "spelling", "typos", "meaning", "vec", "vector", "vectors") }
        if (!named) return when {
            to == false -> SearchOptions(words = false)
            to == true || "all" in said -> SearchOptions(words = true, spelling = true, meaning = true)
            else -> this
        }
        return SearchOptions(new(words, "word", "words", "fts"), new(spelling, "spelling", "typos"), new(meaning, "meaning", "vec", "vector", "vectors"))
    }
}

/** How the app behaves, apart from the models themselves. */
@Serializable
data class AppOptions(
    /** Reads every new reply aloud. */
    val readAloud: Boolean = false,
    /** Allows speech recognition that may send the sound to its maker. */
    val onlineSpeech: Boolean = false,
    /** Of spoken conversations, such as "ar"; empty means that of the phone. */
    val talkLanguage: String = "",
    /** The model on the phone that answers in spoken conversations; null means the one of the chat. */
    val talkModel: Long? = null,
    /** Thoughts are silence in a conversation, so the levels are much shorter there than in chats. */
    val talkThinking: ThinkingLevel = ThinkingLevel.OFF,
    /** Whether the assistant offers to read the app that it was opened over. */
    val readScreen: Boolean = false,
    /** Whether speaking interrupts the phone. Without headphones it may hear itself. */
    val talkOver: Boolean = false,
    val batteryMode: BatteryMode = BatteryMode.AUTO,
    /** Models leave enough of the processors to the screen and other apps. */
    val smoothScreen: Boolean = true,
    /** Unloads a model that has not been used for so long; 0 never does. */
    val unloadAfterMinutes: Int = 5,
    /** Stops the model before the phone gets too hot. */
    val heatProtection: Boolean = true,
    /** Summarizes the older messages of a chat before the context is full. */
    val summarizeLongChats: Boolean = true,
    /** How many parts of a file are fetched at the same time, 1 to 8. */
    val downloadConnections: Int = 4,
    /** Folders outside of the app that models may write code in. */
    val projectFolders: Set<String> = emptySet(),
    /** Whether the chosen model belongs to a service. */
    val cloud: Boolean = false,
    /** The models that were used last on each side, by their ids. */
    val lastLocal: Long? = null,
    val lastCloud: Long? = null,
    val privacy: Privacy = Privacy(),
    val search: SearchOptions = SearchOptions(),
    val serverPort: Int = 8080,
    /** Whether other devices can reach the server. */
    val serverInNetwork: Boolean = false,
) {
    /** Whether a service answers now. */
    val asksService: Boolean get() = cloud && !privacy.localOnly

    fun toJson(): String = json.encodeToString(this)

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

        fun fromJson(text: String?): AppOptions = try {
            if (text.isNullOrEmpty()) AppOptions() else json.decodeFromString(text)
        } catch (_: SerializationException) {
            AppOptions()
        }
    }
}

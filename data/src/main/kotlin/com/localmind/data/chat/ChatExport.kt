package com.localmind.data.chat

import kotlinx.serialization.SerializationException
import com.localmind.data.settings.ModelSettings
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class InvalidExportException : Exception()

/** The file format of exported chats. */
@Serializable
internal class ChatExport(val conversations: List<ExportedConversation>, val format: String = FORMAT, val version: Int = VERSION) {

    fun toJson(): String = json.encodeToString(this)

    companion object {
        // The name the app had at first. Changing it would make older exports unreadable.
        private const val FORMAT = "localmind-chats"
        private const val VERSION = 1
        private val json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

        fun fromJson(text: String): ChatExport {
            val export = try {
                json.decodeFromString<ChatExport>(text)
            } catch (_: SerializationException) {
                throw InvalidExportException()
            } catch (_: IllegalArgumentException) {
                throw InvalidExportException()
            }
            if (export.format != FORMAT || export.version > VERSION) throw InvalidExportException()
            return export
        }
    }
}

@Serializable
internal class ExportedConversation(
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val shownMessage: Long? = null,
    val messages: List<ExportedMessage>,
    val settings: ModelSettings? = null,
) {
    constructor(conversation: Conversation, messages: List<Message>) : this(
        title = conversation.title,
        createdAt = conversation.createdAt,
        updatedAt = conversation.updatedAt,
        shownMessage = conversation.leafId,
        messages = messages.map(::ExportedMessage),
        settings = conversation.settings?.let(ModelSettings::fromJson),
    )

    fun toEntities(): Pair<Conversation, List<Message>> {
        val seen = mutableSetOf<Long>()
        for (message in messages) {
            // Parents come first. This also rules out circles.
            if (message.parent != null && message.parent !in seen) throw InvalidExportException()
            if (!seen.add(message.id)) throw InvalidExportException()
        }
        if (shownMessage != null && shownMessage !in seen) throw InvalidExportException()
        val conversation = Conversation(title = title, createdAt = createdAt, updatedAt = updatedAt, leafId = shownMessage, settings = settings?.toJson())
        return conversation to messages.map { it.toEntity() }
    }
}

@Serializable
internal class ExportedMessage(
    val id: Long,
    val parent: Long? = null,
    val role: Role,
    val content: String,
    val thinking: String = "",
    val createdAt: Long,
    val stats: MessageStats? = null,
    val error: String? = null,
    /** Names only: the files themselves are not part of an export. */
    val attachments: List<String> = emptyList(),
    val steps: List<AgentStep> = emptyList(),
) {
    constructor(m: Message) : this(m.id, m.parentId, m.role, m.content, m.thinking, m.createdAt, m.stats, m.error, m.attachments.map { it.name }, m.steps)

    fun toEntity() = Message(
        id = id,
        conversationId = 0,
        parentId = parent,
        role = role,
        content = content,
        thinking = thinking,
        createdAt = createdAt,
        stats = stats,
        error = error,
        steps = steps,
    )
}

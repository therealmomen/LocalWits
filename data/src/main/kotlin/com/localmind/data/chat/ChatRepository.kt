package com.localmind.data.chat

import com.localmind.data.settings.ModelSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

data class ConversationThread(val id: Long, val title: String, val messages: List<ThreadMessage>, val settings: ModelSettings = ModelSettings(), val pinned: Boolean = false, val temporary: Boolean = false, val project: String? = null, val summary: Summary? = null)

/** What the model sees in place of the messages up to the one with the id [until]. */
data class Summary(val text: String, val until: Long)

@Singleton
class ChatRepository @Inject constructor(private val dao: ChatDao) {

    fun conversations(query: String = ""): Flow<List<ConversationSummary>> =
        dao.observeSummaries("%${escapeLike(query.trim())}%")

    /** The version of the conversation on screen, or null when it does not exist. */
    fun thread(id: Long): Flow<ConversationThread?> =
        combine(dao.observeConversation(id), dao.observeMessages(id)) { conversation, messages ->
            conversation?.let { ConversationThread(id, it.title, threadTo(it.leafId, messages), ModelSettings.fromJson(it.settings), it.pinned, it.temporary, it.project, summaryOf(it)) }
        }

    private fun summaryOf(conversation: Conversation): Summary? = conversation.summary?.let { text -> conversation.summaryUntil?.let { Summary(text, it) } }

    suspend fun setSummary(id: Long, summary: Summary?) = dao.setSummary(id, summary?.text, summary?.until)

    /** Creates a conversation titled after its first message and returns that message. */
    suspend fun startConversation(firstMessage: String, attachments: List<Attachment> = emptyList(), temporary: Boolean = false, project: String? = null): Message {
        val now = System.currentTimeMillis()
        val title = titleFrom(firstMessage.ifBlank { attachments.firstOrNull()?.name.orEmpty() })
        return dao.startConversation(Conversation(title = title, createdAt = now, updatedAt = now, temporary = temporary, project = project), firstMessage, attachments)
    }

    /** Adds a message below [parentId]. When the parent already has an answer, this becomes a new version of it. */
    suspend fun addMessage(
        conversationId: Long,
        parentId: Long?,
        role: Role,
        content: String,
        attachments: List<Attachment> = emptyList(),
    ): Message {
        val message = Message(
            conversationId = conversationId,
            parentId = parentId,
            role = role,
            content = content,
            createdAt = System.currentTimeMillis(),
            attachments = attachments,
        )
        return message.copy(id = dao.append(message))
    }

    suspend fun update(message: Message) = dao.updateMessage(message)

    /** Shows another version of a message, with the newest messages below it. */
    suspend fun showVersion(conversationId: Long, messageId: Long) =
        dao.setLeaf(conversationId, newestLeafBelow(messageId, dao.messages(conversationId)))

    /** Copies the conversation up to [messageId] into a new one and returns its id. */
    suspend fun branch(conversationId: Long, messageId: Long): Long {
        val conversation = checkNotNull(dao.conversation(conversationId))
        val messages = threadTo(messageId, dao.messages(conversationId)).map { it.message }
        val now = System.currentTimeMillis()
        return dao.insertThread(conversation.copy(createdAt = now, updatedAt = now, leafId = messageId, summary = null, summaryUntil = null), messages) // the copies have other ids
    }

    /** Names of the attachment files that some message still needs. */
    suspend fun attachmentFiles(): Set<String> =
        dao.allAttachments().flatMap(AttachmentConverter()::fromText).mapTo(mutableSetOf()) { it.file }

    suspend fun rename(id: Long, title: String) = dao.rename(id, title)

    /** Settings for this chat alone. */
    suspend fun setSettings(id: Long, settings: ModelSettings) =
        dao.setSettings(id, settings.takeIf { it != ModelSettings() }?.toJson())

    suspend fun pin(id: Long, pinned: Boolean) = dao.pin(id, pinned)

    /** Has the chat write code in a project; null ends that. */
    suspend fun setProject(id: Long, project: String?) = dao.setProject(id, project)

    /** Removes private chats that were left behind when the app ended. */
    suspend fun deletePrivate() = dao.deletePrivate()

    suspend fun delete(id: Long) = dao.delete(id)

    /** Also the pinned ones. */
    suspend fun deleteAll() = dao.deleteAll()

    /** How many chats have not changed since [before]. Pinned ones do not count, nor those in [except]. */
    suspend fun countOld(before: Long, except: Collection<Long> = emptyList()): Int = dao.countOld(before, except.toList())

    suspend fun deleteOld(before: Long, except: Collection<Long> = emptyList()) = dao.deleteOld(before, except.toList())

    /** One conversation, or all of them when [id] is null, as JSON. */
    suspend fun export(id: Long? = null): String {
        val conversations = if (id == null) dao.allConversations() else listOfNotNull(dao.conversation(id))
        return ChatExport(conversations.map { ExportedConversation(it, dao.messages(it.id)) }).toJson()
    }

    /** Adds the conversations of an export and returns how many there were. Throws [InvalidExportException]. */
    suspend fun import(text: String): Int {
        val conversations = ChatExport.fromJson(text).conversations.map { it.toEntities() }
        conversations.forEach { (conversation, messages) -> dao.insertThread(conversation, messages) }
        return conversations.size
    }

    suspend fun threadOnce(id: Long): ConversationThread? = thread(id).first()
}

private const val MAX_TITLE_LENGTH = 60

internal fun titleFrom(message: String): String {
    val line = message.trim().lineSequence().first().trim()
    if (line.length <= MAX_TITLE_LENGTH) return line
    val cut = line.take(MAX_TITLE_LENGTH)
    // Prefer a word boundary, unless that would throw away most of the title.
    val space = cut.lastIndexOf(' ')
    return (if (space > MAX_TITLE_LENGTH / 2) cut.take(space) else cut).trimEnd() + "…"
}

internal fun escapeLike(text: String): String =
    text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

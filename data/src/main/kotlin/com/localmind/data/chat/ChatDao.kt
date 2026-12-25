package com.localmind.data.chat

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {
    /** [pattern] is a LIKE pattern with `\` as its escape character. It is matched against titles and messages. */
    @Query(
        """
        SELECT c.id, c.title, c.updatedAt, c.pinned, m.content AS lastMessage,
            COALESCE((SELECT r.stats_more LIKE '%"service":"%' FROM messages r
                WHERE r.conversationId = c.id AND r.stats_model IS NOT NULL ORDER BY r.id DESC LIMIT 1), 0) AS online
        FROM conversations c LEFT JOIN messages m ON m.id = c.leafId
        WHERE c.temporary = 0 AND (c.title LIKE :pattern ESCAPE '\'
            OR EXISTS (SELECT 1 FROM messages WHERE conversationId = c.id AND content LIKE :pattern ESCAPE '\'))
        ORDER BY c.pinned DESC, c.updatedAt DESC, c.id DESC
        """,
    )
    fun observeSummaries(pattern: String): Flow<List<ConversationSummary>>

    @Query("SELECT * FROM conversations WHERE id = :id")
    fun observeConversation(id: Long): Flow<Conversation?>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY id")
    fun observeMessages(conversationId: Long): Flow<List<Message>>

    @Query("SELECT * FROM conversations WHERE temporary = 0 ORDER BY id")
    suspend fun allConversations(): List<Conversation>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun conversation(id: Long): Conversation?

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY id")
    suspend fun messages(conversationId: Long): List<Message>

    @Query("SELECT attachments FROM messages WHERE attachments != '[]'")
    suspend fun allAttachments(): List<String>

    @Insert
    suspend fun insertConversation(conversation: Conversation): Long

    @Insert
    suspend fun insertMessage(message: Message): Long

    @Update
    suspend fun updateMessage(message: Message)

    @Query("UPDATE conversations SET leafId = :leafId WHERE id = :id")
    suspend fun setLeaf(id: Long, leafId: Long?)

    @Query("UPDATE conversations SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touch(id: Long, updatedAt: Long)

    @Query("UPDATE conversations SET title = :title WHERE id = :id")
    suspend fun rename(id: Long, title: String)

    @Query("UPDATE conversations SET settings = :settings WHERE id = :id")
    suspend fun setSettings(id: Long, settings: String?)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE conversations SET pinned = :pinned WHERE id = :id")
    suspend fun pin(id: Long, pinned: Boolean)

    @Query("UPDATE conversations SET summary = :summary, summaryUntil = :until WHERE id = :id")
    suspend fun setSummary(id: Long, summary: String?, until: Long?)

    @Query("UPDATE conversations SET project = :project WHERE id = :id")
    suspend fun setProject(id: Long, project: String?)

    @Query("DELETE FROM conversations WHERE temporary = 1")
    suspend fun deletePrivate()

    @Query("DELETE FROM conversations")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM conversations WHERE $OLD")
    suspend fun countOld(before: Long, except: List<Long>): Int

    @Query("DELETE FROM conversations WHERE $OLD")
    suspend fun deleteOld(before: Long, except: List<Long>)

    /** Adds a message below its parent and shows it. */
    @Transaction
    suspend fun append(message: Message): Long {
        val id = insertMessage(message)
        setLeaf(message.conversationId, id)
        touch(message.conversationId, message.createdAt)
        return id
    }

    @Transaction
    suspend fun startConversation(conversation: Conversation, content: String, attachments: List<Attachment>): Message {
        val id = insertConversation(conversation)
        val message = Message(
            conversationId = id,
            role = Role.USER,
            content = content,
            createdAt = conversation.createdAt,
            attachments = attachments,
        )
        return message.copy(id = append(message))
    }

    /** Stores a conversation from elsewhere, whose messages refer to each other with ids of their own. */
    @Transaction
    suspend fun insertThread(conversation: Conversation, messages: List<Message>): Long {
        val conversationId = insertConversation(conversation.copy(id = 0, leafId = null))
        val newIds = mutableMapOf<Long, Long>()
        for (message in messages) {
            newIds[message.id] = insertMessage(
                message.copy(id = 0, conversationId = conversationId, parentId = message.parentId?.let(newIds::getValue)),
            )
        }
        setLeaf(conversationId, conversation.leafId?.let(newIds::getValue))
        return conversationId
    }
}

private const val OLD = "pinned = 0 AND temporary = 0 AND updatedAt < :before AND id NOT IN (:except)"

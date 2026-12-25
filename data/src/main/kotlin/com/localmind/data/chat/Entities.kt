package com.localmind.data.chat

import kotlinx.serialization.json.Json
import androidx.room.TypeConverter
import com.localmind.engine.GenerationStats
import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

enum class Role { USER, ASSISTANT }

@Entity(tableName = "conversations", indices = [Index("updatedAt")])
data class Conversation(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    /** The last message of the version on screen. The messages above it are its ancestors. */
    val leafId: Long? = null,
    /** [com.localmind.data.settings.ModelSettings] of this chat alone, as JSON. */
    val settings: String? = null,
    val pinned: Boolean = false,
    /** A private chat: it is in no list, and is deleted when the user leaves it. */
    val temporary: Boolean = false,
    /** The project that this chat writes code in. */
    val project: String? = null,
    /** What the model sees in place of the messages up to [summaryUntil]. */
    val summary: String? = null,
    val summaryUntil: Long? = null,
)

/**
 * Messages form a tree: a regenerated reply or an edited message is a sibling of the old one, with the same
 * [parentId].
 */
@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = Conversation::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("conversationId")],
)
data class Message(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val parentId: Long? = null,
    val role: Role,
    val content: String,
    @ColumnInfo(defaultValue = "") val thinking: String = "",
    val createdAt: Long,
    @Embedded(prefix = "stats_") val stats: MessageStats? = null,
    /** Why the model could not write this reply, or could not finish it. */
    val error: String? = null,
    @ColumnInfo(defaultValue = "[]") val attachments: List<Attachment> = emptyList(),
    /** The rounds with tools that came before [content]. */
    @ColumnInfo(defaultValue = "[]") val steps: List<AgentStep> = emptyList(),
)

/** How a reply was made. */
@Serializable
data class MessageStats(
    val model: String,
    val backend: String,
    val threads: Int,
    val promptTokens: Int,
    val cachedTokens: Int,
    val promptMillis: Long,
    val promptTokensPerSecond: Float,
    val replyTokens: Int,
    val replyMillis: Long,
    val replyTokensPerSecond: Float,
    val firstTokenMillis: Long,
    val contextUsed: Int,
    val contextSize: Int,
    val droppedMessages: Int,
    /** Name of the engine's stop reason; null when the reply was cut off by the app closing. */
    val stopReason: String?,
    /** Of all rounds of the reply; the other numbers are those of the last one. Null in replies of older versions. */
    val more: ReplyTotals? = null,
)

/** What a whole reply took, with its tools and sub-agents. The last part is only known for services. */
@Serializable
data class ReplyTotals(
    val rounds: Int = 0,
    val promptTokens: Long = 0,
    val cachedTokens: Long = 0,
    val replyTokens: Long = 0,
    val thinkingTokens: Long = 0,
    val service: String? = null,
    val servedBy: String? = null,
    /** In US dollars. */
    val cost: Double? = null,
    val costIsEstimate: Boolean = false,
    val waitedMillis: Long = 0,
    val requestsLeft: Long? = null,
    val requestsLimit: Long? = null,
    val tokensLeft: Long? = null,
    val tokensLimit: Long? = null,
    /** Written faster because they were guessed right. */
    val guessedTokens: Long = 0,
) {
    operator fun plus(stats: GenerationStats): ReplyTotals {
        val remote = stats.remote
        return ReplyTotals(
            rounds + 1, promptTokens + stats.promptTokens, cachedTokens + stats.cachedTokens, replyTokens + stats.replyTokens, thinkingTokens + (remote?.thinkingTokens ?: 0),
            remote?.service ?: service, remote?.servedBy ?: servedBy, remote?.cost?.plus(cost ?: 0.0) ?: cost, costIsEstimate || remote?.costIsEstimate == true,
            waitedMillis + (remote?.waitedMillis ?: 0), remote?.requestsLeft ?: requestsLeft, remote?.requestsLimit ?: requestsLimit, remote?.tokensLeft ?: tokensLeft, remote?.tokensLimit ?: tokensLimit, guessedTokens + stats.guessedTokens,
        )
    }
}

internal class ReplyTotalsConverter {
    @TypeConverter
    fun toText(totals: ReplyTotals?): String? = totals?.let { Json.encodeToString(it) }

    @TypeConverter
    fun fromText(text: String?): ReplyTotals? = text?.let { json.decodeFromString(it) }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}

/** A row of the chat history: the conversation and the newest message on screen. */
data class ConversationSummary(
    val id: Long,
    val title: String,
    val updatedAt: Long,
    val lastMessage: String?,
    val pinned: Boolean = false,
    /** The last reply came from a service. */
    val online: Boolean = false,
)

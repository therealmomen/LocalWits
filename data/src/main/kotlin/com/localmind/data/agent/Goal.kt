package com.localmind.data.agent

import com.localmind.data.chat.ToolRecord
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.TypeConverter
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

enum class GoalState {
    /** Begins, or goes on, at [Goal.nextRunAt]. */
    WAITING,
    RUNNING,

    /** The user has to answer [Goal.question]. */
    NEEDS_USER,
    PAUSED,
    DONE,
    FAILED,
}

@Serializable
data class GoalStep(
    val text: String,
    val state: State = State.PENDING,
    /** What came out of it, for the steps after it and for the user. */
    val result: String = "",
    /** Titles of the tools that were used. */
    val tools: List<String> = emptyList(),
    /** What was done so far, while the step is not finished. After an interruption it must not be done again. */
    val calls: List<ToolRecord> = emptyList(),
) {
    enum class State { PENDING, DONE, FAILED }
}

/** Something that the model works on by itself, over many steps and maybe again and again. */
@Entity(tableName = "goals")
data class Goal(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val objective: String,
    val state: GoalState = GoalState.WAITING,
    /** Empty until there is a plan. */
    val steps: List<GoalStep> = emptyList(),
    /** What the user has answered to questions. */
    val notes: String = "",
    val question: String? = null,
    /** The result of the last time. */
    val report: String? = null,
    /** Null for once. */
    val repeatMinutes: Long? = null,
    val nextRunAt: Long,
    val createdAt: Long,
    /** How often it was finished. */
    val runs: Int = 0,
    /** Whether the model of a service works on it, as when it was added. */
    @ColumnInfo(defaultValue = "0") val cloud: Boolean = false,
    /** The steps of a workflow, one per line; null when the model plans by itself. */
    val plan: String? = null,
)

@Dao
interface GoalDao {
    @Query("SELECT * FROM goals ORDER BY id DESC")
    fun observeAll(): Flow<List<Goal>>

    @Query("SELECT * FROM goals WHERE id = :id")
    suspend fun byId(id: Long): Goal?

    /** The goal that waits for its turn the longest. */
    @Query("SELECT * FROM goals WHERE state = 'WAITING' ORDER BY nextRunAt, id LIMIT 1")
    suspend fun next(): Goal?

    @Insert
    suspend fun insert(goal: Goal): Long

    @Update
    suspend fun update(goal: Goal)

    /** For work that ended together with the app. */
    @Query("UPDATE goals SET state = 'WAITING' WHERE state = 'RUNNING'")
    suspend fun resumeInterrupted()

    @Query("DELETE FROM goals WHERE id = :id")
    suspend fun delete(id: Long)
}

class GoalStepConverter {
    @TypeConverter
    fun toText(steps: List<GoalStep>): String = json.encodeToString(steps)

    @TypeConverter
    fun fromText(text: String): List<GoalStep> = try {
        json.decodeFromString(text)
    } catch (_: SerializationException) {
        emptyList()
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}

package com.localmind.data.agent

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Something that the user wants to be told [at] a time, in milliseconds since 1970. */
@Entity(tableName = "reminders")
class Reminder(@PrimaryKey(autoGenerate = true) val id: Long = 0, val text: String, val at: Long)

@Dao
interface ReminderDao {
    @Query("SELECT * FROM reminders ORDER BY at")
    fun observeAll(): Flow<List<Reminder>>

    @Query("SELECT * FROM reminders ORDER BY at")
    suspend fun all(): List<Reminder>

    @Query("SELECT * FROM reminders WHERE id = :id")
    suspend fun byId(id: Long): Reminder?

    @Insert
    suspend fun insert(reminder: Reminder): Long

    @Query("DELETE FROM reminders WHERE id = :id")
    suspend fun delete(id: Long)
}

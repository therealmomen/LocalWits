package com.localmind.data.memory

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Something lasting about the user, in one sentence. */
@Entity(tableName = "facts")
class Fact(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val createdAt: Long,
    val updatedAt: Long,
    /** What it said before, the newest first and one in each line. So a replaced fact is never lost. */
    @ColumnInfo(defaultValue = "") val previous: String = "",
    /** The meaning of [text], when the search model has read it. */
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val vector: ByteArray? = null,
) {
    val earlier: List<String> get() = previous.lines().filter { it.isNotEmpty() }
}

@Dao
interface FactDao {
    @Query("SELECT * FROM facts ORDER BY updatedAt DESC, id DESC")
    fun observeAll(): Flow<List<Fact>>

    @Query("SELECT * FROM facts ORDER BY updatedAt DESC, id DESC")
    suspend fun all(): List<Fact>

    @Query("SELECT * FROM facts WHERE id = :id")
    suspend fun byId(id: Long): Fact?

    @Insert
    suspend fun insert(fact: Fact): Long

    @Query("UPDATE facts SET text = :text, previous = :previous, updatedAt = :now, vector = NULL WHERE id = :id")
    suspend fun change(id: Long, text: String, previous: String, now: Long)

    @Query("UPDATE facts SET vector = :vector WHERE id = :id AND text = :text")
    suspend fun setVector(id: Long, text: String, vector: ByteArray)

    @Query("DELETE FROM facts WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM facts")
    suspend fun deleteAll()
}

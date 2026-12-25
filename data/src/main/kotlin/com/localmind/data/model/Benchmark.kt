package com.localmind.data.model

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** How fast a model was with one set of settings. Speeds are the average of all runs, in tokens per second. */
@Entity(tableName = "benchmarks")
data class Benchmark(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** The same for results that were measured together, to compare them. */
    val startedAt: Long,
    val modelId: Long,
    val model: String,
    val backend: String,
    val threads: Int,
    val runs: Int,
    val promptTokens: Int,
    val replyTokens: Int,
    val promptSpeed: Float,
    val replySpeed: Float,
    val slowestReply: Float,
    val fastestReply: Float,
    val firstTokenMillis: Long,
    val loadMillis: Long,
    val memoryBytes: Long,
    val celsiusBefore: Float,
    val celsiusAfter: Float,
)

@Dao
interface BenchmarkDao {
    @Query("SELECT * FROM benchmarks ORDER BY startedAt DESC, id")
    fun observeAll(): Flow<List<Benchmark>>

    @Insert
    suspend fun insert(benchmark: Benchmark)

    @Query("DELETE FROM benchmarks WHERE startedAt = :startedAt")
    suspend fun delete(startedAt: Long)
}

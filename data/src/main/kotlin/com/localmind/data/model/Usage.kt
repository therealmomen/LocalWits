package com.localmind.data.model

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** What one model did on one day. It contains nothing of what was written. */
@Entity(tableName = "usage", primaryKeys = ["day", "service", "model"])
data class Usage(
    /** Days since 1970, by the clock of the phone. */
    val day: Long,
    /** Empty for models on the phone. */
    val service: String,
    val model: String,
    val requests: Long = 0,
    val promptTokens: Long = 0,
    val cachedTokens: Long = 0,
    val replyTokens: Long = 0,
    val thinkingTokens: Long = 0,
    /** Only the time of writing, for the average speed. */
    val replyMillis: Long = 0,
    val promptMillis: Long = 0,
    /** In US dollars; null when it was never told. */
    val cost: Double? = null,
)

@Dao
interface UsageDao {
    @Query("SELECT * FROM usage WHERE day >= :since ORDER BY day DESC")
    fun observe(since: Long): Flow<List<Usage>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun begin(usage: Usage): Long

    @Query(
        "UPDATE usage SET requests = requests + :requests, promptTokens = promptTokens + :promptTokens, cachedTokens = cachedTokens + :cachedTokens, " +
            "replyTokens = replyTokens + :replyTokens, thinkingTokens = thinkingTokens + :thinkingTokens, replyMillis = replyMillis + :replyMillis, " +
            "promptMillis = promptMillis + :promptMillis, cost = CASE WHEN :cost IS NULL THEN cost ELSE COALESCE(cost, 0) + :cost END " +
            "WHERE day = :day AND service = :service AND model = :model",
    )
    suspend fun addTo(
        day: Long, service: String, model: String, requests: Long, promptTokens: Long, cachedTokens: Long, replyTokens: Long, thinkingTokens: Long,
        replyMillis: Long, promptMillis: Long, cost: Double?,
    )

    @Transaction
    suspend fun add(usage: Usage) {
        if (begin(usage) != -1L) return
        with(usage) { addTo(day, service, model, requests, promptTokens, cachedTokens, replyTokens, thinkingTokens, replyMillis, promptMillis, cost) }
    }

    @Query("DELETE FROM usage")
    suspend fun clear()
}

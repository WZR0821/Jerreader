package com.jerreader.android.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AIUsageDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDailyIfMissing(row: AIUsageDailyEntity)

    @Query(
        "UPDATE ai_usage_daily SET requests = requests + 1, failures = failures + :failure, " +
            "estimatedRequests = estimatedRequests + :estimated, inputTokens = inputTokens + :input, " +
            "cachedInputTokens = cachedInputTokens + :cached, outputTokens = outputTokens + :output, " +
            "reasoningTokens = reasoningTokens + :reasoning, providerName = :providerName " +
            "WHERE day = :day AND providerId = :providerId AND model = :model AND feature = :feature"
    )
    suspend fun addToDaily(
        day: String,
        providerId: String,
        model: String,
        feature: String,
        providerName: String,
        failure: Int,
        estimated: Int,
        input: Long,
        cached: Long,
        output: Long,
        reasoning: Long
    )

    @Insert
    suspend fun insertEvent(event: AIUsageEventEntity)

    @Query("DELETE FROM ai_usage_events WHERE timeMillis < :before")
    suspend fun pruneEvents(before: Long): Int

    @Query("SELECT * FROM ai_usage_daily WHERE day >= :fromDay")
    fun observeDaily(fromDay: String): Flow<List<AIUsageDailyEntity>>

    @Query("SELECT * FROM ai_usage_daily WHERE day >= :fromDay")
    suspend fun daily(fromDay: String): List<AIUsageDailyEntity>

    @Query("SELECT * FROM ai_usage_events WHERE timeMillis >= :fromMillis ORDER BY timeMillis DESC, id DESC LIMIT :limit")
    fun observeEvents(fromMillis: Long, limit: Int): Flow<List<AIUsageEventEntity>>

    @Query("SELECT * FROM ai_usage_events ORDER BY timeMillis DESC, id DESC")
    suspend fun allEvents(): List<AIUsageEventEntity>

    @Query("DELETE FROM ai_usage_daily")
    suspend fun clearDaily()

    @Query("DELETE FROM ai_usage_events")
    suspend fun clearEvents()
}

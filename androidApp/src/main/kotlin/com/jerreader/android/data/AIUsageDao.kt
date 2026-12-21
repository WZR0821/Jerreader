package com.jerreader.android.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

private const val ACCOUNTED_DAYS =
    "SELECT d.*, x.adjustment, x.tools, x.unknownTokens, x.conflicts, x.cancelled, x.responses, x.answers, x.measured " +
        "FROM ai_usage_daily d LEFT JOIN ai_usage_day_extra x USING (day, providerId, model, feature) WHERE d.day >= :fromDay"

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
    suspend fun insertEvent(event: AIUsageEventEntity): Long

    @Insert
    suspend fun insertExtra(extra: AIUsageEventExtra)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveExtra(extra: AIUsageDayExtra)

    @Query("SELECT * FROM ai_usage_day_extra WHERE day = :day AND providerId = :provider AND model = :model AND feature = :feature")
    suspend fun dayExtra(day: String, provider: String, model: String, feature: String): AIUsageDayExtra?

    @Query(ACCOUNTED_DAYS)
    fun observeAccountedDays(fromDay: String): Flow<List<AIUsageDayView>>

    @Query(ACCOUNTED_DAYS)
    suspend fun accountedDays(fromDay: String): List<AIUsageDayView>

    @Query(
        "SELECT e.*, x.* FROM ai_usage_events e LEFT JOIN ai_usage_event_extra x ON e.id = x.eventId " +
            "WHERE e.timeMillis >= :fromMillis ORDER BY e.timeMillis DESC, e.id DESC LIMIT :limit"
    )
    fun observeAccountedEvents(fromMillis: Long, limit: Int): Flow<List<AIUsageEventView>>

    @Query("DELETE FROM ai_usage_event_extra WHERE eventId IN (SELECT id FROM ai_usage_events WHERE timeMillis < :before)")
    suspend fun pruneExtra(before: Long)

    @Query("DELETE FROM ai_usage_day_extra")
    suspend fun clearDayExtra()

    @Query("DELETE FROM ai_usage_event_extra")
    suspend fun clearEventExtra()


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

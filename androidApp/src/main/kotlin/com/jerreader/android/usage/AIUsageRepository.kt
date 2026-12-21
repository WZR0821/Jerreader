package com.jerreader.android.usage

import androidx.room.withTransaction
import com.jerreader.android.data.AIUsageCounters
import com.jerreader.android.data.AIUsageDayExtra
import com.jerreader.android.data.AIUsageEventExtra
import com.jerreader.android.data.AIUsageDailyEntity
import com.jerreader.android.data.AIUsageDao
import com.jerreader.android.data.AIUsageEventEntity
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.shared.ai.AIDailyLimitPolicy
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * The AI 用量 records in Room (2.9.0): a daily total for each provider entry,
 * model and feature, kept for good, and one line per request, kept 30 days.
 * Neither is part of a backup. [record] returns at once; the write runs on a
 * single background thread, in the order the records came, and a failed
 * write is dropped.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AIUsageRepository(
    private val database: JerreaderDatabase,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
) : AIUsageSink {
    private val dao: AIUsageDao get() = database.aiUsageDao()

    override fun record(record: AIUsageRecord) {
        scope.launch { runCatching { write(record) } }
    }

    /** Writes one record: the event, and the day's total it adds to. */
    suspend fun write(record: AIUsageRecord) {
        val day = LocalDate.ofInstant(Instant.ofEpochMilli(record.timeMillis), zone()).toString()
        val usage = record.usage
        val input = usage.inputTokens?.toLong() ?: 0L
        val output = usage.outputTokens?.toLong() ?: 0L
        val cached = usage.cachedInputTokens?.toLong()
        val reasoning = usage.reasoningTokens?.toLong()
        val target = record.target
        database.withTransaction {
            val eventId = dao.insertEvent(
                AIUsageEventEntity(
                    timeMillis = record.timeMillis,
                    day = day,
                    providerId = target.providerId,
                    providerName = target.providerName,
                    model = target.model,
                    feature = record.feature.id,
                    inputTokens = input,
                    cachedInputTokens = cached,
                    outputTokens = output,
                    reasoningTokens = reasoning,
                    estimated = record.estimated,
                    success = record.success
                )
            )
            val total = usage.providerTotalTokens?.toLong()
            val counts = AIUsageCounters.request(
                input, output, total, usage.toolInputTokens?.toLong() ?: 0L,
                record.cancelled, record.transportSucceeded, record.contentReceived
            )
            dao.insertExtra(AIUsageEventExtra(eventId, total, counts))
            val previous = dao.dayExtra(day, target.providerId, target.model, record.feature.id)
            dao.saveExtra(
                AIUsageDayExtra(
                    day, target.providerId, target.model, record.feature.id,
                    (previous?.counts ?: AIUsageCounters()) + counts
                )
            )
            dao.insertDailyIfMissing(
                AIUsageDailyEntity(day, target.providerId, target.providerName, target.model, record.feature.id, 0, 0, 0, 0, 0, 0, 0)
            )
            dao.addToDaily(
                day = day,
                providerId = target.providerId,
                model = target.model,
                feature = record.feature.id,
                providerName = target.providerName,
                failure = if (record.success) 0 else 1,
                estimated = if (record.estimated) 1 else 0,
                input = input,
                cached = cached ?: 0L,
                output = output,
                reasoning = reasoning ?: 0L
            )
        }
    }

    /**
     * Use exactly the total displayed for this local day. Keep the previous
     * feature policy and the original input + output sum for historical rows.
     */
    suspend fun tokensOn(day: LocalDate = today()): Long {
        val key = day.toString()
        return dao.accountedDays(key)
            .filter { it.row.day == key && it.row.feature in AIDailyLimitPolicy.countedFeatureIds }
            .sumOf {
                AIDailyLimitPolicy.countedTokens(it.row.inputTokens, it.row.outputTokens) +
                    (it.counts?.adjustment ?: 0L)
            }
    }

    /** Removes the lines older than 30 days; the daily totals stay. Called as the app starts. */
    suspend fun pruneOldEvents(nowMillis: Long = System.currentTimeMillis()): Int =
        database.withTransaction {
            val before = nowMillis - EVENT_RETENTION_MILLIS
            dao.pruneExtra(before)
            dao.pruneEvents(before)
        }

    fun accountedDays(fromDay: String) = dao.observeAccountedDays(fromDay)
    fun accountedEvents(fromMillis: Long) = dao.observeAccountedEvents(fromMillis, EVENT_LIST_LIMIT)

    fun observeDaily(fromDay: String): Flow<List<AIUsageDailyEntity>> = dao.observeDaily(fromDay)

    suspend fun daily(fromDay: String): List<AIUsageDailyEntity> = dao.daily(fromDay)

    /** The latest requests since [fromMillis], newest first. */
    fun observeEvents(fromMillis: Long, limit: Int = EVENT_LIST_LIMIT): Flow<List<AIUsageEventEntity>> =
        dao.observeEvents(fromMillis, limit)

    suspend fun events(): List<AIUsageEventEntity> = dao.allEvents()

    /** 清空用量记录: the daily totals and the lines. */
    suspend fun clear() {
        database.withTransaction {
            dao.clearDayExtra()
            dao.clearEventExtra()
            dao.clearDaily()
            dao.clearEvents()
        }
    }

    /** The local start of [day], the first moment a range beginning that day covers. */
    fun startOfDayMillis(day: String): Long =
        if (day.isEmpty()) 0L else LocalDate.parse(day).atStartOfDay(zone()).toInstant().toEpochMilli()

    fun today(): LocalDate = LocalDate.now(zone())

    companion object {
        const val EVENT_RETENTION_DAYS = 30L
        const val EVENT_RETENTION_MILLIS = EVENT_RETENTION_DAYS * 24L * 60L * 60L * 1000L
        const val EVENT_LIST_LIMIT = 50
    }
}

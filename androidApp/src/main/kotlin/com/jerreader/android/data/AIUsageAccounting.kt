package com.jerreader.android.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey

// Room 14. Old rows have no supplement. A signed adjustment keeps their
// original input and output counters usable without rewriting history.
data class AIUsageCounters(
    val adjustment: Long = 0,
    val tools: Long = 0,
    val unknownTokens: Long = 0,
    val conflicts: Long = 0,
    val cancelled: Long = 0,
    val responses: Long = 0,
    val answers: Long = 0,
    val measured: Long = 0
) {
    operator fun plus(other: AIUsageCounters) = AIUsageCounters(
        adjustment + other.adjustment, tools + other.tools, unknownTokens + other.unknownTokens,
        conflicts + other.conflicts, cancelled + other.cancelled, responses + other.responses,
        answers + other.answers, measured + other.measured
    )

    companion object {
        fun request(
            input: Long, output: Long, total: Long?, tools: Long,
            cancelled: Boolean, response: Boolean, content: Boolean
        ): AIUsageCounters {
            val known = input + output + tools
            val delta = (total ?: known) - known
            return AIUsageCounters(
                tools + delta, tools, maxOf(0L, delta), if (delta < 0) 1 else 0,
                if (cancelled) 1 else 0, if (response) 1 else 0, if (content) 1 else 0, 1
            )
        }
    }
}

@Entity(tableName = "ai_usage_event_extra")
data class AIUsageEventExtra(
    @PrimaryKey val eventId: Long,
    val providerTotalTokens: Long?,
    @Embedded val counts: AIUsageCounters
)

@Entity(tableName = "ai_usage_day_extra", primaryKeys = ["day", "providerId", "model", "feature"])
data class AIUsageDayExtra(
    val day: String, val providerId: String, val model: String, val feature: String,
    @Embedded val counts: AIUsageCounters
)

data class AIUsageDayView(@Embedded val row: AIUsageDailyEntity, @Embedded val counts: AIUsageCounters?)
data class AIUsageEventView(@Embedded val row: AIUsageEventEntity, @Embedded val extra: AIUsageEventExtra?)

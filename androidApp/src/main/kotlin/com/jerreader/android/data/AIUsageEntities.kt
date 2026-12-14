package com.jerreader.android.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * AI 用量 (2.9.0), one row a day for each provider entry, model and feature.
 * Kept for good; never part of a backup. [day] is the local date, `yyyy-MM-dd`,
 * so a plain string comparison orders days. Tokens add up with null counting as 0.
 */
@Entity(tableName = "ai_usage_daily", primaryKeys = ["day", "providerId", "model", "feature"])
data class AIUsageDailyEntity(
    val day: String,
    val providerId: String,
    /** The name last shown for the provider, so a deleted provider still reads. */
    val providerName: String,
    val model: String,
    val feature: String,
    val requests: Long,
    val failures: Long,
    val estimatedRequests: Long,
    val inputTokens: Long,
    val cachedInputTokens: Long,
    val outputTokens: Long,
    val reasoningTokens: Long
)

/** One request, kept for 30 days and removed when the app starts. */
@Entity(tableName = "ai_usage_events", indices = [Index(value = ["timeMillis"])])
data class AIUsageEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timeMillis: Long,
    val day: String,
    val providerId: String,
    val providerName: String,
    val model: String,
    val feature: String,
    val inputTokens: Long,
    val cachedInputTokens: Long?,
    val outputTokens: Long,
    val reasoningTokens: Long?,
    val estimated: Boolean,
    val success: Boolean
)

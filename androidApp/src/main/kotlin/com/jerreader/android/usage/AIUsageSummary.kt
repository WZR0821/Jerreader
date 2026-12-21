package com.jerreader.android.usage

import com.jerreader.android.data.AIUsageDailyEntity
import com.jerreader.android.data.AIUsageCounters
import com.jerreader.android.data.AIUsageEventExtra
import com.jerreader.android.data.AIUsageEventEntity
import com.jerreader.shared.translation.AIFeature
import com.jerreader.shared.translation.AIUsageNumberFormat
import java.time.LocalDate

/** The time ranges of the 用量 page. */
enum class AIUsageRange(val title: String, val days: Int?) {
    TODAY("今天", 1),
    WEEK("7 天", 7),
    MONTH("30 天", 30),
    ALL("全部", null);

    /** The first local day (`yyyy-MM-dd`) the range covers, or the empty string for all of it. */
    fun fromDay(today: LocalDate): String = days?.let { today.minusDays((it - 1).toLong()).toString() }.orEmpty()
}

/** What the provider section and the top card show, by their own days. */
object AIUsagePeriods {
    fun today(today: LocalDate): String = today.toString()
    fun lastSevenDays(today: LocalDate): String = today.minusDays(6).toString()

    /** The first of the month: 本月. */
    fun thisMonth(today: LocalDate): String = today.withDayOfMonth(1).toString()
}

/** Requests and tokens added up. [inputTokens] counts cached ones, [outputTokens] reasoning ones. */
data class AIUsageTotals(
    val requests: Long = 0,
    val failures: Long = 0,
    val estimatedRequests: Long = 0,
    val inputTokens: Long = 0,
    val cachedInputTokens: Long = 0,
    val outputTokens: Long = 0,
    val reasoningTokens: Long = 0,
    val counts: AIUsageCounters = AIUsageCounters()
) {
    val totalTokens: Long get() = inputTokens + outputTokens + counts.adjustment

    operator fun plus(other: AIUsageTotals) = AIUsageTotals(
        requests + other.requests,
        failures + other.failures,
        estimatedRequests + other.estimatedRequests,
        inputTokens + other.inputTokens,
        cachedInputTokens + other.cachedInputTokens,
        outputTokens + other.outputTokens,
        reasoningTokens + other.reasoningTokens,
        counts + other.counts
    )

    /**
     * “12 次请求 · 输入 1.2 万 · 输出 3400”, with 缓存命中 and 思考 when they
     * have a number and 含估算 when any request was estimated.
     */
    val line: String
        get() {
            if (requests == 0L) return "没有请求"
            val parts = mutableListOf("$requests 次请求")
            parts += "输入 ${AIUsageNumberFormat.tokens(inputTokens)}"
            parts += "输出 ${AIUsageNumberFormat.tokens(outputTokens)}"
            if (cachedInputTokens > 0) parts += "缓存命中 ${AIUsageNumberFormat.tokens(cachedInputTokens)}"
            if (reasoningTokens > 0) parts += "思考 ${AIUsageNumberFormat.tokens(reasoningTokens)}"
            if (counts.measured > 0) parts += "调用成功 ${requests - failures}"
            if (failures > 0) parts += "失败 $failures"
            parts += counts.descriptions()
            if (estimatedRequests > 0) parts += "含估算"
            return parts.joinToString(" · ")
        }
}

private fun AIUsageCounters.descriptions(): List<String> = buildList {
    if (measured == 0L) return@buildList
    add("传输成功 $responses/$measured")
    add("有正文 $answers/$measured")
    if (tools > 0) add("工具输入 $tools")
    if (unknownTokens > 0) add("未归类 $unknownTokens")
    if (conflicts > 0) add("总量冲突 $conflicts")
    if (cancelled > 0) add("其中取消 $cancelled")
}

/** A group of the 用量 page: [title] is what its row is called, [detail] the second line, if any. */
data class AIUsageGroup(val key: String, val title: String, val detail: String?, val totals: AIUsageTotals)

object AIUsageSummary {
    /**
     * A line as drawn: it breaks only between its parts, so “缓存命中 4000”
     * never ends one line and starts the next. A word joiner (U+2060) goes
     * between the characters of each part; its spaces and the one before each
     * “·” become no-break spaces. TalkBack and the tests read the plain line
     * (iOS: `AIUsageNaming.drawn`).
     */
    fun drawn(line: String): String =
        line.split(" · ").joinToString("\u00A0· ") { part ->
            part.map { if (it == ' ') "\u00A0" else it.toString() }.joinToString("\u2060")
        }

    private fun AIUsageDailyEntity.totals(extra: AIUsageCounters?) = AIUsageTotals(
        requests, failures, estimatedRequests, inputTokens, cachedInputTokens, outputTokens, reasoningTokens,
        extra ?: AIUsageCounters()
    )

    fun total(
        rows: List<AIUsageDailyEntity>,
        extras: Map<AIUsageDailyEntity, AIUsageCounters?> = emptyMap()
    ): AIUsageTotals =
        rows.fold(AIUsageTotals()) { sum, row -> sum + row.totals(extras[row]) }

    /** The rows of one provider entry. */
    fun forProvider(rows: List<AIUsageDailyEntity>, providerId: String): List<AIUsageDailyEntity> =
        rows.filter { it.providerId == providerId }

    /** By provider and model, the busiest first. */
    fun byModel(
        rows: List<AIUsageDailyEntity>,
        extras: Map<AIUsageDailyEntity, AIUsageCounters?> = emptyMap()
    ): List<AIUsageGroup> =
        rows.groupBy { it.providerId to it.model }.map { (key, group) ->
            AIUsageGroup(
                key = key.first + "\u001F" + key.second,
                title = key.second,
                // The name last used for it; a provider removed since still reads.
                detail = group.maxByOrNull { it.day }?.providerName,
                totals = total(group, extras)
            )
        }.sortedWith(compareByDescending<AIUsageGroup> { it.totals.totalTokens }.thenBy { it.key })

    /** By feature, in the fixture's order, only those with requests. */
    fun byFeature(
        rows: List<AIUsageDailyEntity>,
        extras: Map<AIUsageDailyEntity, AIUsageCounters?> = emptyMap()
    ): List<AIUsageGroup> {
        val grouped = rows.groupBy { AIFeature.fromId(it.feature) }
        return AIFeature.entries.mapNotNull { feature ->
            grouped[feature]?.let { AIUsageGroup(feature.id, feature.title, null, total(it, extras)) }
        }
    }

    /** One line of 最近明细: “输入 120 · 输出 30”, with 估 and 失败 when they apply. */
    fun eventTokens(event: AIUsageEventEntity, extra: AIUsageEventExtra? = null): String {
        val parts = mutableListOf("输入 ${AIUsageNumberFormat.tokens(event.inputTokens)}")
        parts += "输出 ${AIUsageNumberFormat.tokens(event.outputTokens)}"
        event.cachedInputTokens?.takeIf { it > 0 }?.let { parts += "缓存命中 ${AIUsageNumberFormat.tokens(it)}" }
        event.reasoningTokens?.takeIf { it > 0 }?.let { parts += "思考 ${AIUsageNumberFormat.tokens(it)}" }
        extra?.providerTotalTokens?.let { parts += "服务商总量 $it" }
        extra?.counts?.let { parts += it.descriptions() }
        return parts.joinToString(" · ")
    }
}

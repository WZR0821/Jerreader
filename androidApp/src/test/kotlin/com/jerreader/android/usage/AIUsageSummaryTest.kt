package com.jerreader.android.usage

import com.jerreader.android.data.AIUsageDailyEntity
import com.jerreader.android.data.AIUsageCounters
import com.jerreader.android.data.AIUsageEventEntity
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.9.0 AI 用量: how the daily rows add up and read on the pages. */
class AIUsageSummaryTest {
    @Test fun totalsKeepReportedCountsWithoutOffsettingUnknownTokens() {
        val first = AIUsageCounters.request(0, 0, 87, 0, true, true, false)
        val second = AIUsageCounters.request(9, 8, 15, 4, false, true, true)
        val today = row("2026-12-08", requests = 2, failures = 1, input = 9, output = 8)
        val extras = mapOf(today to first + second)
        val totals = AIUsageSummary.total(listOf(today), extras)
        assertEquals(102L, totals.totalTokens)
        assertEquals(87L, totals.counts.unknownTokens)
        assertEquals(1L, totals.counts.conflicts)
        assertEquals(4L, totals.counts.tools)
        assertEquals(1L, totals.counts.cancelled)
        assertEquals(totals, AIUsageSummary.byModel(listOf(today), extras).single().totals)
        assertEquals(totals, AIUsageSummary.byFeature(listOf(today), extras).single().totals)
    }

    private fun row(
        day: String,
        provider: String = "deepSeek",
        model: String = "deepseek-flash",
        feature: String = "translate",
        requests: Long = 1,
        failures: Long = 0,
        estimated: Long = 0,
        input: Long = 100,
        cached: Long = 0,
        output: Long = 20,
        reasoning: Long = 0
    ) = AIUsageDailyEntity(day, provider, provider.uppercase(), model, feature, requests, failures, estimated, input, cached, output, reasoning)

    @Test fun rangesStartOnTheRightDay() {
        val today = LocalDate.of(2026, 12, 8)
        assertEquals("2026-12-08", AIUsageRange.TODAY.fromDay(today))
        assertEquals("2026-12-02", AIUsageRange.WEEK.fromDay(today))
        assertEquals("2026-11-09", AIUsageRange.MONTH.fromDay(today))
        assertEquals("", AIUsageRange.ALL.fromDay(today))
        assertEquals("2026-12-01", AIUsagePeriods.thisMonth(today))
        assertEquals("2026-12-02", AIUsagePeriods.lastSevenDays(today))
    }

    @Test fun totalsAddUpAndTheLineReadsInOrder() {
        val rows = listOf(
            row("2026-12-08", requests = 3, failures = 1, estimated = 2, input = 12_000, cached = 8_000, output = 3_400, reasoning = 500),
            row("2026-12-07", requests = 1, input = 300, output = 100)
        )
        val total = AIUsageSummary.total(rows)
        assertEquals(4, total.requests)
        assertEquals(12_300, total.inputTokens)
        assertEquals(3_500, total.outputTokens)
        assertEquals(15_800, total.totalTokens)
        assertEquals("4 次请求 · 输入 1.2 万 · 输出 3500 · 缓存命中 8000 · 思考 500 · 失败 1 · 含估算", total.line)
        assertEquals("没有请求", AIUsageTotals().line)
        // Nothing cached, nothing thought, nothing estimated: the line leaves those out.
        assertEquals("1 次请求 · 输入 100 · 输出 20", AIUsageSummary.total(listOf(row("2026-12-08"))).line)
    }

    @Test fun groupsComeBusiestFirstAndFeaturesInTheFixturesOrder() {
        val rows = listOf(
            row("2026-12-08", model = "small", input = 10, output = 5, feature = "explain"),
            row("2026-12-08", model = "big", input = 1_000, output = 500, feature = "translate"),
            row("2026-12-07", model = "big", input = 1_000, output = 500, feature = "vision"),
            row("2026-12-07", model = "big", input = 5, output = 5, feature = "from-a-later-version")
        )
        assertEquals(listOf("big", "small"), AIUsageSummary.byModel(rows).map { it.title })
        assertEquals("DEEPSEEK", AIUsageSummary.byModel(rows).first().detail)
        // 翻译, 讲解, 看图识字, then 其他 for an id nobody knows.
        assertEquals(listOf("翻译", "讲解", "看图识字", "其他"), AIUsageSummary.byFeature(rows).map { it.title })
    }

    @Test fun oneProvidersRowsAreKeptApart() {
        val rows = listOf(row("2026-12-08", provider = "deepSeek"), row("2026-12-08", provider = "openAI"))
        assertEquals(1, AIUsageSummary.forProvider(rows, "openAI").size)
        assertTrue(AIUsageSummary.forProvider(rows, "kimi").isEmpty())
    }

    @Test fun aDrawnLineBreaksOnlyAfterADot() {
        val line = "1 次请求 · 输入 1.2 万 · 缓存命中 4000"
        val drawn = AIUsageSummary.drawn(line)
        assertEquals(line, drawn.replace("\u2060", "").replace('\u00A0', ' '))
        assertEquals("the two spaces left follow a ·", 3, drawn.split(" ").size)
        assertTrue(drawn.contains("缓\u2060存\u2060命\u2060中\u2060\u00A0\u20604"))
        assertTrue(drawn.contains("\u00A0· 缓"))
    }

    @Test fun anEventsTokensShowCachedAndThinkingOnlyWhenTheyHaveANumber() {
        fun event(cached: Long?, reasoning: Long?) = AIUsageEventEntity(
            id = 1, timeMillis = 0, day = "2026-12-08", providerId = "p", providerName = "P", model = "m", feature = "translate",
            inputTokens = 120, cachedInputTokens = cached, outputTokens = 30, reasoningTokens = reasoning, estimated = false, success = true
        )
        assertEquals("输入 120 · 输出 30", AIUsageSummary.eventTokens(event(null, null)))
        assertEquals("输入 120 · 输出 30", AIUsageSummary.eventTokens(event(0, 0)))
        assertEquals("输入 120 · 输出 30 · 缓存命中 64 · 思考 10", AIUsageSummary.eventTokens(event(64, 10)))
    }
}

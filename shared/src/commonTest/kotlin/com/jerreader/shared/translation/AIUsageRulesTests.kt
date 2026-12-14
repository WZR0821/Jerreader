package com.jerreader.shared.translation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AIUsageRulesTests {
    @Test
    fun numbersBelowTenThousandStayAsTheyAre() {
        assertEquals("0", AIUsageNumberFormat.tokens(0))
        assertEquals("9999", AIUsageNumberFormat.tokens(9_999))
    }

    @Test
    fun tenThousandAndMoreReadInWan() {
        assertEquals("1 万", AIUsageNumberFormat.tokens(10_000))
        assertEquals("1.2 万", AIUsageNumberFormat.tokens(12_345))
        assertEquals("34 万", AIUsageNumberFormat.tokens(340_000))
        assertEquals("12.3 万", AIUsageNumberFormat.tokens(123_456))
        assertEquals("9995 万", AIUsageNumberFormat.tokens(99_950_000))
        // Half rounds up; a count that rounds to 10 万 keeps its decimal-free form.
        assertEquals("1.3 万", AIUsageNumberFormat.tokens(12_500))
        assertEquals("10 万", AIUsageNumberFormat.tokens(99_999))
    }

    @Test
    fun aHundredMillionAndMoreReadInYi() {
        assertEquals("1 亿", AIUsageNumberFormat.tokens(100_000_000))
        assertEquals("1.3 亿", AIUsageNumberFormat.tokens(130_000_000))
        // Rounding up to 10000 万 reads as 1 亿, never as 10000 万.
        assertEquals("1 亿", AIUsageNumberFormat.tokens(99_999_999))
        assertEquals("12.3 亿", AIUsageNumberFormat.tokens(1_234_567_890))
    }

    @Test
    fun aSideTheProviderDidNotReportIsEstimatedAndMarked() {
        val reported = AIUsageRules.complete(AIUsage(10, 5, 4, 2), "ignored", "ignored")
        assertEquals(AIUsage(10, 5, 4, 2), reported.usage)
        assertFalse(reported.estimated)

        val silent = AIUsageRules.complete(null, "abc", "今日は良い天気です。")
        assertEquals(AIUsage(1, 10), silent.usage)
        assertTrue(silent.estimated)

        // Only the output is missing: the input stays as reported.
        val partial = AIUsageRules.complete(AIUsage(inputTokens = 7, cachedInputTokens = 3), "abc", "abc")
        assertEquals(AIUsage(7, 1, 3, null), partial.usage)
        assertTrue(partial.estimated)
    }

    @Test
    fun theEstimateIgnoresSpacesAndCountsAstralScalarsOnce() {
        assertEquals(0, AIUsageEstimator.tokens(" \n\t"))
        // Four emoji are four scalars of one unit each, not eight.
        assertEquals(1, AIUsageEstimator.tokens("😀😀😀😀"))
    }

    @Test
    fun theBalanceLineFollowsTheFirstFilledCurrency() {
        val entries = listOf(
            DeepSeekBalanceEntry("CNY", "0.00", "0.00", "0.00"),
            DeepSeekBalanceEntry("XYZ", "5.50", "0.00", "5.50")
        )
        assertEquals("XYZ 5.50", DeepSeekBalanceRules.summarize(true, entries)?.display)
        assertEquals("¥0.00", DeepSeekBalanceRules.summarize(false, entries.take(1))?.display)
        assertEquals("余额不足", DeepSeekBalanceRules.summarize(false, entries)?.note)
        assertNull(DeepSeekBalanceRules.summarize(true, emptyList()))
    }

    @Test
    fun theBalanceIsAskedOnlyOfDeepSeekOverHttps() {
        assertNull(DeepSeekBalanceRules.url("http://api.deepseek.com/v1"))
        assertNull(DeepSeekBalanceRules.url("https://api.deepseek.com.evil.test/v1"))
        assertNull(DeepSeekBalanceRules.url("https://user@api.deepseek.com/v1"))
        assertEquals("https://api.deepseek.com/user/balance", DeepSeekBalanceRules.url("HTTPS://API.DEEPSEEK.COM:443/v1?x=1"))
        assertNull(DeepSeekBalanceRules.url(""))
    }
}

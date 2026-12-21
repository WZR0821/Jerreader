package com.jerreader.shared.translation

/*
 * AI 用量计数 (2.9.0) 的两端共用规则：一次回答用了多少 token、拿不到时怎么估、
 * 哪些功能可以记、DeepSeek 余额怎么显示。规则写在 shared/parity/ai_usage.json，
 * iOS 的 Swift 版和这里逐条对拍。
 */

/** The features an AI request is counted under; ids and titles are the fixture's `features`. */
enum class AIFeature(val id: String, val title: String) {
    TRANSLATE("translate", "翻译"),
    EXPLAIN("explain", "讲解"),
    ACTION("action", "直译与追问"),
    PAGE_TRANSLATE("pageTranslate", "整页翻译"),
    VISION("vision", "看图识字"),
    ORGANIZE("organize", "整理"),
    QUIZ("quiz", "出题"),
    QUIZ_EXPLAIN("quizExplain", "讲题"),
    GRADING("grading", "分级"),
    PHOTO_ASSIST("photoAssist", "拍照辅助"),
    TEST("test", "测试连接"),
    OTHER("other", "其他");

    companion object {
        /** An id as stored; one nobody knows (a later version's) counts as 其他. */
        fun fromId(id: String?): AIFeature = entries.firstOrNull { it.id == id } ?: OTHER
    }
}

/** What an answer cost with every side filled in, and whether any side was estimated. */
data class AIUsageCompletion(val usage: AIUsage, val estimated: Boolean)

object AIUsageRules {
    /**
     * Both sides of a request. What the provider said is kept; a side it did
     * not report is estimated from its text, and then the record is estimated
     * (`估`). Cached and reasoning tokens are never estimated.
     */
    fun complete(reported: AIUsage?, inputText: String, outputText: String): AIUsageCompletion {
        val input = reported?.inputTokens
        val output = reported?.outputTokens
        val estimate = reported?.providerTotalTokens == null
        return AIUsageCompletion(
            AIUsage(
                inputTokens = input ?: if (estimate) AIUsageEstimator.tokens(inputText) else 0,
                outputTokens = output ?: if (estimate) AIUsageEstimator.tokens(outputText) else 0,
                cachedInputTokens = reported?.cachedInputTokens,
                reasoningTokens = reported?.reasoningTokens,
                providerTotalTokens = reported?.providerTotalTokens,
                toolInputTokens = reported?.toolInputTokens
            ),
            estimated = estimate && (input == null || output == null)
        )
    }
}

/** The estimate for text that came back without a usage count (fixture `estimate`). */
object AIUsageEstimator {
    /**
     * Quarter units over the Unicode scalars: 4 for kana, kanji, hangul and
     * full-width forms, 0 for whitespace, 1 for anything else;
     * tokens = (units + 3) / 4.
     */
    fun tokens(text: String): Int {
        var units = 0L
        var index = 0
        while (index < text.length) {
            val first = text[index]
            var scalar = first.code
            index++
            if (first.isHighSurrogate() && index < text.length && text[index].isLowSurrogate()) {
                scalar = 0x10000 + ((first.code - 0xD800) shl 10) + (text[index].code - 0xDC00)
                index++
            }
            units += when {
                isWide(scalar) -> 4
                isWhiteSpace(scalar) -> 0
                else -> 1
            }
        }
        return ((units + 3) / 4).toInt()
    }

    private fun isWide(scalar: Int): Boolean =
        scalar in 0x3000..0x303F || scalar in 0x3040..0x309F || scalar in 0x30A0..0x30FF ||
            scalar in 0x3400..0x4DBF || scalar in 0x4E00..0x9FFF || scalar in 0xAC00..0xD7AF ||
            scalar in 0xFF00..0xFFEF

    /** Unicode White_Space; U+3000 is counted as wide first, as the ranges are listed first. */
    private fun isWhiteSpace(scalar: Int): Boolean =
        scalar in 0x09..0x0D || scalar == 0x20 || scalar == 0x85 || scalar == 0xA0 || scalar == 0x1680 ||
            scalar in 0x2000..0x200A || scalar == 0x2028 || scalar == 0x2029 || scalar == 0x202F ||
            scalar == 0x205F || scalar == 0x3000
}

/** Which chat-completions providers are asked for usage in a stream (fixture `streamOptions`). */
object AIStreamOptionsPolicy {
    private val providers = setOf("openAI", "deepSeek", "qwen", "doubao", "kimi", "gemini")

    /** [providerRaw] is the provider kind's raw value, as in the saved settings. */
    fun sendsIncludeUsage(providerRaw: String): Boolean = providerRaw in providers
}

/** 数字格式: below 一万 as it is, then “1.2 万”, from 一亿 “1.3 亿”; a trailing “.0” is dropped. */
object AIUsageNumberFormat {
    fun tokens(count: Long): String {
        val value = if (count < 0) 0L else count
        if (value < 10_000L) return value.toString()
        if (value < 100_000_000L) {
            val tenths = (value + 500L) / 1_000L
            if (tenths < 100_000L) return oneDecimal(tenths) + " 万"
        }
        val tenths = (value + 5_000_000L) / 10_000_000L
        return oneDecimal(tenths) + " 亿"
    }

    private fun oneDecimal(tenths: Long): String =
        if (tenths % 10L == 0L) (tenths / 10L).toString() else "${tenths / 10L}.${tenths % 10L}"
}

/** One currency of a DeepSeek balance; amounts stay decimal strings. */
data class DeepSeekBalanceEntry(val currency: String, val total: String, val granted: String, val toppedUp: String)

data class DeepSeekBalance(
    val available: Boolean,
    val entries: List<DeepSeekBalanceEntry>,
    /** The line shown, such as “¥110.00”. */
    val display: String,
    /** “余额不足” when the account says it is not available. */
    val note: String?
)

/** DeepSeek's balance (fixture `balance`); only api.deepseek.com is asked. */
object DeepSeekBalanceRules {
    const val HOST = "api.deepseek.com"
    const val INSUFFICIENT_NOTE = "余额不足"

    /**
     * `https://api.deepseek.com/user/balance` for a base URL on that host
     * whatever its path, else null. Only https counts, so the key never goes
     * out in the clear; only scheme and host are kept.
     */
    fun url(baseURL: String): String? {
        val text = baseURL.trim()
        val schemeEnd = text.indexOf("://")
        if (schemeEnd <= 0) return null
        if (!text.substring(0, schemeEnd).equals("https", ignoreCase = true)) return null
        val authority = text.substring(schemeEnd + 3).takeWhile { it != '/' && it != '?' && it != '#' }
        if ('@' in authority) return null
        val host = authority.substringBefore(':').lowercase()
        return if (host == HOST) "https://$HOST/user/balance" else null
    }

    /** The line shown: the first currency with something in it, else the first. Null with no entries. */
    fun summarize(available: Boolean, entries: List<DeepSeekBalanceEntry>): DeepSeekBalance? {
        val shown = entries.firstOrNull { (it.total.trim().toDoubleOrNull() ?: 0.0) > 0.0 } ?: entries.firstOrNull()
            ?: return null
        val symbol = when (shown.currency.uppercase()) {
            "CNY" -> "¥"
            "USD" -> "$"
            else -> shown.currency + " "
        }
        return DeepSeekBalance(
            available = available,
            entries = entries,
            display = symbol + shown.total,
            note = if (available) null else INSUFFICIENT_NOTE
        )
    }
}

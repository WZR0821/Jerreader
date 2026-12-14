package com.jerreader.shared.ai

/**
 * 点词自动跟出本句义 (2.10.0 R3 第一组补齐): the rules and the prompt, word for word the iOS `SenseFollowRules`
 * (Core/Services/LearningUIRules.swift). The call itself is one plain-text request (feature `explain`, an automatic
 * trigger, so the day's cap holds it) made by the reader's word window about a second after its answer shows.
 */
object SenseFollowRules {
    const val SYSTEM = "用一句中文说明这个词在这句话里的意思，不超过20个字，不要解释语法，只回答意思。"
    const val MAX_OUTPUT_TOKENS = 60

    /** The delay between the card's answer and the call. */
    const val DELAY_MS = 1000L

    fun user(word: String, sentence: String): String = "词：$word\n句：$sentence"

    /** After about one second, when the reader's 主动度 is not 安静, the day's cap is not reached and AI can be called. */
    fun shouldFollow(proactivity: LearningProactivity, aiConfigured: Boolean, tokensToday: Long, cap: Long): Boolean =
        proactivity != LearningProactivity.Quiet && aiConfigured && !(cap > 0 && tokensToday >= cap)

    /** The same word in the same sentence is not asked twice (white space in the sentence does not count). */
    fun cacheKey(word: String, sentence: String): String = word + "\u001F" + sentence.filterNot { it.isWhitespace() }

    private val QUOTES = charArrayOf(' ', '\t', '"', '“', '”', '「', '」')

    /** One line, no quotes, at most 40 characters; null when the answer is empty. */
    fun clean(raw: String): String? {
        val line = raw.split('\n', '\r', ' ', ' ', '\u0085').firstOrNull { it.isNotEmpty() } ?: ""
        val trimmed = line.trim(*QUOTES)
        if (trimmed.isEmpty()) return null
        return if (trimmed.length > 40) trimmed.take(40) else trimmed
    }
}

/** 词卡: 上次的意思和原句, 中日同形异义, 本句里 (iOS `WordCardRules`). */
object WordCardRules {
    const val HOMOGRAPH_LABEL = "中日同形异义"

    /** 上次 row: only for a word that is being learned (in 词句本, not known or ignored) and was met in another sentence before. */
    fun isPreviousOffered(isFavorite: Boolean, status: String, hasOtherEncounter: Boolean): Boolean {
        if (!hasOtherEncounter || status == "ignored" || status == "known") return false
        return isFavorite || status == "learning" || status == "familiar"
    }

    /**
     * `上次：意思 · 原句` (the meaning cut at 16 characters, the sentence at 20, an ellipsis after each cut); either
     * half alone when the other is empty; null when both are.
     */
    fun previousLine(meaning: String?, sentence: String?): String? {
        fun clip(raw: String?, limit: Int): String {
            val text = (raw ?: "").split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
            return if (text.length > limit) text.take(limit) + "…" else text
        }
        val parts = listOf(clip(meaning, 16), clip(sentence, 20)).filter { it.isNotEmpty() }
        return if (parts.isEmpty()) null else "上次：" + parts.joinToString(" · ")
    }

    /** 本句义 row: `本句里：…`. */
    fun senseLine(sense: String): String = "本句里：$sense"
}

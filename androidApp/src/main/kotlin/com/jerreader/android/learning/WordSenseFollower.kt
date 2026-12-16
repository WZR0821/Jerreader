package com.jerreader.android.learning

import com.jerreader.android.translation.StructuredAIPort
import com.jerreader.android.translation.StructuredModelChoice
import com.jerreader.shared.ai.AITrigger
import com.jerreader.shared.ai.LearningProactivity
import com.jerreader.shared.ai.SenseFollowRules
import com.jerreader.shared.translation.AIFeature

/**
 * 点词自动跟出本句义 (2.10.0 R3 第一组补齐), the iOS `WordSenseFollower`: the reader's word window asks it about a second
 * after the card shows its answer. One plain-text call (feature `explain`, an automatic trigger, so the day's cap holds
 * it) through the learning model; nothing is sent in 安静, past the cap, or with no AI. A failed or empty answer shows
 * nothing. The caller keeps the answer by word and sentence ([SenseFollowRules.cacheKey]).
 */
class WordSenseFollower(
    private val port: StructuredAIPort,
    private val proactivity: () -> LearningProactivity,
    private val dailyLimit: () -> Long?,
    private val aiConfigured: () -> Boolean,
    private val tokensToday: suspend () -> Long,
    val permission: () -> Long?
) {
    /** The cleaned one-line meaning in this sentence, or null when nothing was sent or nothing usable came back. */
    suspend fun follow(word: String, sentence: String, expected: Long? = null): String? {
        val revision = permission() ?: return null
        if (expected != null && revision != expected) return null
        val cap = dailyLimit() ?: 0L
        val used = if (cap > 0) tokensToday() else 0L
        if (!SenseFollowRules.shouldFollow(proactivity(), aiConfigured(), used, cap)) return null
        if (permission() != revision) return null
        val raw = port.runText(
            feature = AIFeature.EXPLAIN,
            system = SenseFollowRules.SYSTEM,
            user = SenseFollowRules.user(word, sentence),
            maxOutputTokens = SenseFollowRules.MAX_OUTPUT_TOKENS,
            trigger = AITrigger.Automatic,
            model = StructuredModelChoice.Learning,
            temperature = 0.2 // as iOS (LearningItemActions)
        ) ?: return null
        return if (permission() == revision) SenseFollowRules.clean(raw) else null
    }
}

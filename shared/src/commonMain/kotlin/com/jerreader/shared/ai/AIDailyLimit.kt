package com.jerreader.shared.ai

/**
 * 每日用量上限 (2.10.0 R3 地基, PLAN_3.0.0 第 4 节第 9 条): a token limit per local day, counted over the five
 * learning features' usage of the day (notes/R3-schema.md 第 15 节; not 翻译). An automatic task stops at the limit;
 * a manual action never does, but the reader is told. Pure rules; the host reads the day's tokens from its usage store.
 */
enum class AITrigger {
    /** A background task (整理, 备题) nobody asked for just now. */
    Automatic,

    /** The reader asked for it with a tap. */
    Manual
}

enum class AIDailyLimitDecision {
    /** Go ahead; nothing to say. */
    Allowed,

    /** Automatic task at or over the limit: do not send. */
    StopAutomatic,

    /** Manual action at or over the limit: send, and tell the reader the day's limit is used up. */
    AllowedWithNotice
}

object AIDailyLimitPolicy {
    /** A limit of 0 or less (or none) means no limit. */
    fun decide(limitTokens: Long?, usedTokensToday: Long, trigger: AITrigger): AIDailyLimitDecision {
        if (limitTokens == null || limitTokens <= 0L) return AIDailyLimitDecision.Allowed
        if (usedTokensToday < limitTokens) return AIDailyLimitDecision.Allowed
        return when (trigger) {
            AITrigger.Automatic -> AIDailyLimitDecision.StopAutomatic
            AITrigger.Manual -> AIDailyLimitDecision.AllowedWithNotice
        }
    }

    /**
     * The usage feature ids that count toward the limit: every feature (主持 12-10 17:5x 改, R3-plan.md; notes/R3-schema.md
     * 第 15 节 only counted the five learning ones). 翻译 and 点词对照 count too.
     */
    val countedFeatureIds: Set<String> = com.jerreader.shared.translation.AIFeature.entries.map { it.id }.toSet()

    /**
     * 点词对照 (batch 3) asks this before a request: at or over the limit it does not send and the reader gets the
     * dictionary fallback instead. Other manual features still send and only show a notice ([decide] with Manual).
     */
    fun tapWordAlignmentAllowed(limitTokens: Long?, usedTokensToday: Long): Boolean =
        decide(limitTokens, usedTokensToday, AITrigger.Automatic) != AIDailyLimitDecision.StopAutomatic

    /** The tokens a record counts toward the limit: input plus output (cache and reasoning are parts of those). */
    fun countedTokens(inputTokens: Long, outputTokens: Long): Long = inputTokens + outputTokens
}

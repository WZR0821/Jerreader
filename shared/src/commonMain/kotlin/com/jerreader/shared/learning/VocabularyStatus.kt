package com.jerreader.shared.learning

/** 2.7.0 word status (docs/SPEC_2.7.0.md 2.2). Computed from the review state, never stored. */
enum class VocabularyStatus(val storageId: String, val title: String) {
    NEW("new", "新词"),
    LEARNING("learning", "学习中"),
    FAMILIAR("familiar", "熟悉"),
    KNOWN("known", "已掌握"),
    IGNORED("ignored", "已忽略");

    companion object {
        fun fromStorageId(id: String): VocabularyStatus? = entries.firstOrNull { it.storageId == id }
    }
}

object VocabularyStatusRules {
    fun of(state: WordReviewState): VocabularyStatus = when {
        state.mark == MARK_IGNORED -> VocabularyStatus.IGNORED
        state.mark == MARK_KNOWN -> VocabularyStatus.KNOWN
        state.answers.isEmpty() && state.lastScheduledAt == null -> VocabularyStatus.NEW
        state.step.coerceIn(0, 5) >= 4 -> VocabularyStatus.KNOWN
        state.step.coerceIn(0, 5) >= 2 -> VocabularyStatus.FAMILIAR
        else -> VocabularyStatus.LEARNING
    }

    /** A never-answered item is NEW and never due; it enters review only through the daily allowance. */
    fun isDue(state: WordReviewState, nowMs: Long): Boolean =
        (state.answers.isNotEmpty() || state.lastScheduledAt != null) && !state.paused && !marked(state) && state.dueAt <= nowMs

    fun isNew(state: WordReviewState): Boolean = state.answers.isEmpty() && state.lastScheduledAt == null && !state.paused && !marked(state)

    private fun marked(state: WordReviewState) = state.mark == MARK_KNOWN || state.mark == MARK_IGNORED

    /**
     * 再查反馈 (spec 7.1.4): a notebook word looked up again, for the first time on a later local day,
     * goes one step down and is due now; a known mark is cleared, an ignored word and a new word stay.
     * [dayOf] maps a time to its local calendar day (any monotonic day number). Returns the new state and
     * whether it changed.
     */
    fun relookup(
        state: WordReviewState,
        previousLookupAtMs: Long?,
        nowMs: Long,
        dayOf: (Long) -> Long
    ): Pair<WordReviewState, Boolean> {
        if (state.answers.isEmpty() || state.mark == MARK_IGNORED) return state to false
        if (previousLookupAtMs != null && dayOf(previousLookupAtMs) >= dayOf(nowMs)) return state to false
        val next = state.copy(
            step = (state.step.coerceIn(0, 5) - 1).coerceAtLeast(0),
            dueAt = nowMs,
            mark = if (state.mark == MARK_KNOWN) null else state.mark
        )
        return next to true
    }
}

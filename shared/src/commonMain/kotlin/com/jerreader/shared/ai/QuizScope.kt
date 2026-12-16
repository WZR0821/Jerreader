package com.jerreader.shared.ai

/**
 * 一键出题的范围 (2.10.0 R3 界面批): the keys are the same on both platforms (host decision 12-10): `scope.source` =
 * all | book | recent7 | favorites, `scope.bookId`, `scope.kinds` (word, grammar), `scope.levels` (N5..N1, exam tags),
 * `scope.states` (new, learning, due). A task payload without `scope` is today's recommendation.
 */
data class QuizScope(
    val source: String = SOURCE_ALL,
    val bookId: String? = null,
    val kinds: List<String> = emptyList(),
    val levels: List<String> = emptyList(),
    val states: List<String> = emptyList(),
    val recent: Boolean = false,
    val language: String? = null,
    val questionType: String? = null
) {
    /** Nothing narrowed: today's recommendation. */
    val isRecommendation: Boolean get() = source == SOURCE_ALL && bookId == null && !recent && language == null && questionType == null && kinds.isEmpty() && levels.isEmpty() && states.isEmpty()

    /** What one item is, for the filter. [state] is new (never answered), learning, relearning or review. */
    data class Facts(
        val kind: String,
        val level: String?,
        val bookIds: Set<String>,
        val lastSeenMs: Long,
        val isFavorite: Boolean,
        val state: String,
        val dueAtMs: Long?
    )

    fun admits(facts: Facts, nowMs: Long): Boolean {
        if (bookId != null && (bookId.isBlank() || bookId !in facts.bookIds)) return false
        if (kinds.isNotEmpty() && facts.kind !in kinds) return false
        if (levels.isNotEmpty() && (facts.level == null || facts.level !in levels)) return false
        when (source) {
            SOURCE_BOOK -> if (bookId == null) return false
            SOURCE_RECENT7 -> if (facts.lastSeenMs < nowMs - 7L * DAY_MS) return false
            SOURCE_FAVORITES -> if (!facts.isFavorite) return false
        }
        if (states.isNotEmpty()) {
            val due = facts.state != "new" && (facts.dueAtMs?.let { it <= nowMs } ?: false)
            val matches = states.any { wanted ->
                when (wanted) {
                    "new" -> facts.state == "new"
                    "due" -> due
                    "learning" -> facts.state == "learning" || facts.state == "relearning"
                    else -> facts.state == wanted
                }
            }
            if (!matches) return false
        }
        return true
    }

    companion object {
        const val SOURCE_ALL = "all"
        const val SOURCE_BOOK = "book"
        const val SOURCE_RECENT7 = "recent7"
        const val SOURCE_FAVORITES = "favorites"
        private const val DAY_MS = 86_400_000L
    }
}

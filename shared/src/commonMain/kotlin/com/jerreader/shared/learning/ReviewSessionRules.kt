package com.jerreader.shared.learning

enum class ReviewItemKind { WORD, SENTENCE, GRAMMAR }

/** One word or saved sentence the review session may pick (2.7.0 spec 7.1.10). */
data class ReviewCandidate(
    val id: String,
    val kind: ReviewItemKind,
    val bookId: String?,
    val answers: Int,
    val dueAt: Long,
    val createdAt: Long,
    val mark: String? = null,
    val paused: Boolean = false
) {
    private val state get() = WordReviewState(
        dueAt = dueAt, paused = paused, mark = mark,
        answers = List(answers) { ReviewAnswer(0, true) }
    )
    fun isDue(now: Long) = VocabularyStatusRules.isDue(state, now)
    val isNew get() = VocabularyStatusRules.isNew(state)
}

data class ReviewLimits(
    val words: Int = 10,
    val newWords: Int = 10,
    val sentences: Int = 5,
    val newSentences: Int = 5
)

/** How many words and sentences got their first answer today. */
data class IntroducedToday(val words: Int = 0, val sentences: Int = 0)

/** `word_status.json` `newAllowance` and `session`. */
object ReviewSessionRules {
    fun newAllowance(limit: Int, introducedToday: Int): Int = maxOf(0, limit - introducedToday)

    /**
     * Due items first (dueAt, id), then new ones (createdAt descending, id descending) up to the day's
     * allowance, capped per kind; then grouped by book in [bookOrder] (unknown books last, in one group),
     * words before sentences inside a group, the selection order kept.
     */
    fun build(
        candidates: List<ReviewCandidate>,
        limits: ReviewLimits,
        introducedToday: IntroducedToday,
        bookOrder: List<String>,
        nowMs: Long
    ): List<ReviewCandidate> {
        fun select(kind: ReviewItemKind, total: Int, newLimit: Int, introduced: Int): List<ReviewCandidate> {
            val ofKind = candidates.filter { it.kind == kind }
            val due = ofKind.filter { it.isDue(nowMs) }.sortedWith(compareBy<ReviewCandidate> { it.dueAt }.thenBy { it.id })
            val fresh = ofKind.filter { it.isNew }
                .sortedWith(compareByDescending<ReviewCandidate> { it.createdAt }.thenByDescending { it.id })
                .take(newAllowance(newLimit, introduced))
            return (due + fresh).take(total.coerceAtLeast(0))
        }
        val words = select(ReviewItemKind.WORD, limits.words, limits.newWords, introducedToday.words)
        val sentences = select(ReviewItemKind.SENTENCE, limits.sentences, limits.newSentences, introducedToday.sentences)
        fun group(item: ReviewCandidate): Int = (item.bookId?.let { bookOrder.indexOf(it) } ?: -1).let { if (it < 0) bookOrder.size else it }
        return (words + sentences).withIndex()
            .sortedWith(compareBy<IndexedValue<ReviewCandidate>>({ group(it.value) }, { it.value.kind.ordinal }, { it.index }))
            .map { it.value }
    }
}

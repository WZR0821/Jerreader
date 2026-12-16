package com.jerreader.shared.learning

enum class ReviewGrade(val title: String) { UNKNOWN("不认识"), FUZZY("模糊"), KNOWN("认识") }
data class ReviewAnswer(val at: Long, val known: Boolean, val bookId: String? = null, val reviewGrade: String? = null, val quizAnswerId: String? = null, val eventId: String? = null)
data class WordReviewState(
    val step: Int = 0,
    val dueAt: Long = 0,
    val paused: Boolean = false,
    val answers: List<ReviewAnswer> = emptyList(),
    /** 2.7.0 manual mark: [MARK_KNOWN], [MARK_IGNORED] or null (no mark). Other values count as no mark. */
    val mark: String? = null,
    val lastScheduledAt: Long? = null,
    val priorAnswers: List<ReviewAnswer> = emptyList()
) {
    val history get() = priorAnswers + answers
    fun resetSchedule() = WordReviewState(paused = paused, mark = mark, priorAnswers = history.takeLast(1000))

    /** Answered at least once, not paused, no known/ignored mark, `dueAt <= now` (parity fixture `word_status.json` `due`). */
    fun isDue(now: Long): Boolean = VocabularyStatusRules.isDue(this, now)

    /** Never answered, not paused, no known/ignored mark: waits for the daily new allowance (2.7.0 spec 7.1). */
    val isNew: Boolean get() = VocabularyStatusRules.isNew(this)


    fun grade(grade: ReviewGrade, now: Long, bookId: String? = null): WordReviewState {
        val days = listOf(1, 3, 7, 14, 30, 60)
        val current = step.coerceIn(days.indices)
        val delay = when (grade) {
            ReviewGrade.KNOWN -> days[current] * 86_400_000L
            ReviewGrade.FUZZY -> 86_400_000L
            ReviewGrade.UNKNOWN -> 600_000L
        }
        val next = when (grade) {
            ReviewGrade.KNOWN -> (current + 1).coerceAtMost(days.lastIndex)
            ReviewGrade.FUZZY -> (current - 1).coerceAtLeast(0)
            ReviewGrade.UNKNOWN -> 0
        }
        return copy(step = next, dueAt = now + delay,
            answers = (answers + ReviewAnswer(now, grade == ReviewGrade.KNOWN, bookId)).takeLast(1000))
    }
}

const val MARK_KNOWN = "known"
const val MARK_IGNORED = "ignored"

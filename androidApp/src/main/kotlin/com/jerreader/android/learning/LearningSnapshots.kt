package com.jerreader.android.learning

import com.jerreader.shared.learning.WordReviewState
import java.time.LocalDate
import java.time.ZoneId

/** Decode once per data revision, rather than from every sorting comparison or frame. */
data class WordReviewSnapshot(
    val states: Map<String, WordReviewState>,
    val orderedKeys: List<String>
) {
    /** Answered before and due: a never-answered word is new, not due (2.7.0); the review group adds new words by its daily allowance. */
    fun dueKeys(now: Long) = orderedKeys.filter { key -> states.getValue(key).isDue(now) }

    companion object {
        fun create(inputs: List<Pair<String, String?>>, checkpoint: () -> Unit = {},
            decode: (String?) -> WordReviewState = WordReviewCodec::decode): WordReviewSnapshot {
            val states = inputs.associate { (key, raw) -> checkpoint(); key to decode(raw) }
            return WordReviewSnapshot(states, inputs.map { it.first }.sortedBy { states.getValue(it).dueAt })
        }
    }
}

data class ReadingGrowthSnapshot(
    val rows: List<Pair<String, ReadingDay>>,
    val seconds: Double,
    val queries: Int,
    val answerCount: Int,
    val knownAnswers: Int,
    val repetitions: Int = 0, val correctCount: Int = 0, val objectiveCount: Int = 0, val learningStreak: Int = 0,
    val oldestWeek: Int = 0
) {
    data class Attempt(val at: Long, val correct: Boolean?, val bookId: String?)
    val readingDays = rows.count { it.second.seconds > 0 }
    val maxSeconds = rows.maxOfOrNull { it.second.seconds }?.coerceAtLeast(1.0) ?: 1.0

    companion object {
        fun create(activities: List<String?>, reviews: List<String?>, start: LocalDate,
            selectedBook: String?, zone: ZoneId, attempts: List<Attempt> = emptyList(), today: LocalDate = LocalDate.now(zone), checkpoint: () -> Unit = {}): ReadingGrowthSnapshot {
            val dates = (0L..6L).map { start.plusDays(it).toString() }
            val days = dates.associateWith { ReadingDay() }.toMutableMap()
            var earliest = today
            activities.forEach { raw ->
                checkpoint()
                val activity = ReadingActivity.decode(raw)
                activity.days.asSequence().filter { it.value.seconds > 0 || it.value.queries > 0 }
                    .minOfOrNull { it.key }?.let { day ->
                        runCatching { LocalDate.parse(day) }.getOrNull()?.let { earliest = minOf(earliest, it) }
                    }
                dates.forEach { key ->
                    activity.days[key]?.let { day ->
                        val existing = days.getValue(key)
                        days[key] = ReadingDay(existing.seconds + day.seconds, existing.queries + day.queries)
                    }
                }
            }
            val from = start.atStartOfDay(zone).toInstant().toEpochMilli()
            val until = start.plusDays(7).atStartOfDay(zone).toInstant().toEpochMilli()
            var count = 0
            var known = 0
            var repeats = 0
            val active = mutableSetOf<LocalDate>()
            fun date(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
            reviews.forEach { raw ->
                checkpoint()
                val answers = WordReviewCodec.decode(raw).history.filter {
                    it.quizAnswerId == null && (selectedBook == null || it.bookId == selectedBook)
                }.sortedBy { it.at }
                answers.forEach { active.add(date(it.at)) }
                val week = answers.filter { it.at in from until until }
                val first = com.jerreader.shared.learning.LearningSessionRules.firstRatings(week.map { date(it.at).toString() })
                count += first.size
                repeats += week.size - first.size
                known += first.count { week[it].known }
            }
            val eligible = attempts.filter { selectedBook == null || it.bookId == selectedBook }
            eligible.forEach { active.add(date(it.at)) }
            val graded = eligible.filter { it.at in from until until }.mapNotNull { it.correct }
            var streak = 0
            while (today.minusDays(streak.toLong()) in active) streak++
            val rows = dates.map { it to days.getValue(it) }
            earliest = minOf(earliest, active.minOrNull() ?: earliest)
            val monday = java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)
            val oldest = java.time.temporal.ChronoUnit.WEEKS.between(earliest.with(monday), today.with(monday)).toInt()
            return ReadingGrowthSnapshot(rows, rows.sumOf { it.second.seconds }, rows.sumOf { it.second.queries },
                count, known, repeats, graded.count { it }, graded.size, streak, oldest)
        }
    }
}

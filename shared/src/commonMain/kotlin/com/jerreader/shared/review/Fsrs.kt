package com.jerreader.shared.review

import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * FSRS-6 scheduler (port of py-fsrs v6.3.4 `fsrs/scheduler.py`, MIT licence, (c) Open Spaced Repetition).
 * Default parameters, no optimisation, no fuzz. Pure functions on [FsrsCard]; time is epoch milliseconds
 * (any free clock works, only differences matter). Only the Kotlin standard library is used.
 *
 * Rating numbers follow py-fsrs: 1 Again, 2 Hard, 3 Good, 4 Easy. The app maps 不认识=Again, 模糊=Hard,
 * 认识=Good ([ReviewGrade]); Easy is never produced by the app but is implemented for the library's own vectors.
 */
enum class FsrsState { Learning, Review, Relearning }

enum class ReviewGrade(val rating: Int) {
    /** 不认识 */ Unknown(1),
    /** 模糊 */ Fuzzy(2),
    /** 认识 */ Known(3);
}

/**
 * One card. [stability] and [difficulty] are null until the first review. [step] is the index in the current
 * learning/relearning steps, null in the review state. [lastReviewMs] is null for a card never reviewed.
 */
data class FsrsCard(
    val state: FsrsState,
    val step: Int?,
    val stability: Double?,
    val difficulty: Double?,
    val dueMs: Long,
    val lastReviewMs: Long?,
)

object Fsrs {
    const val MINUTE_MS: Long = 60_000L
    const val DAY_MS: Long = 86_400_000L

    /** py-fsrs DEFAULT_PARAMETERS (FSRS-6, 21 values). */
    val DEFAULT_PARAMETERS: List<Double> = listOf(
        0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796,
        1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542,
    )

    const val STABILITY_MIN: Double = 0.001

    fun newCard(nowMs: Long): FsrsCard =
        FsrsCard(FsrsState.Learning, 0, null, null, nowMs, null)
}

/**
 * [learningStepsMs] / [relearningStepsMs]: the app uses one 10-minute step for both (R3-P decision);
 * py-fsrs defaults are 1 and 10 minutes / 10 minutes. Interval rounding is half up (floor(x + 0.5)).
 */
class FsrsScheduler(
    private val learningStepsMs: List<Long> = listOf(10 * Fsrs.MINUTE_MS),
    private val relearningStepsMs: List<Long> = listOf(10 * Fsrs.MINUTE_MS),
    private val desiredRetention: Double = 0.9,
    private val maximumIntervalDays: Int = 36500,
    parameters: List<Double> = Fsrs.DEFAULT_PARAMETERS,
) {
    private val w: DoubleArray = parameters.toDoubleArray().also { require(it.size == 21) { "FSRS-6 needs 21 parameters" } }
    private val decay: Double = -w[20]
    private val factor: Double = 0.9.pow(1.0 / decay) - 1.0

    // ---- formulas ----------------------------------------------------------------------------------------------

    fun retrievability(stability: Double, elapsedDays: Long): Double =
        (1.0 + factor * max(0L, elapsedDays).toDouble() / stability).pow(decay)

    /** Retrievability of [card] at [nowMs]; 0.0 for a card never reviewed. */
    fun retrievability(card: FsrsCard, nowMs: Long): Double {
        val s = card.stability ?: return 0.0
        val last = card.lastReviewMs ?: return 0.0
        return retrievability(s, elapsedWholeDays(last, nowMs))
    }

    fun initialStability(rating: Int): Double = max(w[rating - 1], Fsrs.STABILITY_MIN)

    fun initialDifficulty(rating: Int, clamp: Boolean = true): Double {
        val d = w[4] - exp(w[5] * (rating - 1)) + 1.0
        return if (clamp) min(max(d, 1.0), 10.0) else d
    }

    /** Interval in whole days for [stability] at the desired retention (rounded half up, 1..maximumIntervalDays). */
    fun nextIntervalDays(stability: Double, retention: Double = desiredRetention): Int {
        val x = (stability / factor) * (retention.pow(1.0 / decay) - 1.0)
        val r = floor(x + 0.5)
        return min(max(r, 1.0), maximumIntervalDays.toDouble()).toInt()
    }

    private fun shortTermStability(s: Double, rating: Int): Double {
        var inc = exp(w[17] * (rating - 3 + w[18])) * s.pow(-w[19])
        if (rating >= 2) inc = max(inc, 1.0)
        return max(s * inc, Fsrs.STABILITY_MIN)
    }

    private fun nextDifficulty(d: Double, rating: Int): Double {
        val arg1 = initialDifficulty(4, clamp = false)
        val delta = -(w[6] * (rating - 3))
        val arg2 = d + (10.0 - d) * delta / 9.0
        val nd = w[7] * arg1 + (1.0 - w[7]) * arg2
        return min(max(nd, 1.0), 10.0)
    }

    private fun nextStability(d: Double, s: Double, r: Double, rating: Int): Double {
        val ns = if (rating == 1) {
            val longTerm = w[11] * d.pow(-w[12]) * ((s + 1.0).pow(w[13]) - 1.0) * exp((1.0 - r) * w[14])
            val shortTerm = s / exp(w[17] * w[18])
            min(longTerm, shortTerm)
        } else {
            val hardPenalty = if (rating == 2) w[15] else 1.0
            val easyBonus = if (rating == 4) w[16] else 1.0
            s * (1.0 + exp(w[8]) * (11.0 - d) * s.pow(-w[9]) * (exp((1.0 - r) * w[10]) - 1.0) * hardPenalty * easyBonus)
        }
        return max(ns, Fsrs.STABILITY_MIN)
    }

    private fun elapsedWholeDays(lastMs: Long, nowMs: Long): Long = floorDiv(nowMs - lastMs, Fsrs.DAY_MS)

    private fun floorDiv(a: Long, b: Long): Long {
        var q = a / b
        if ((a % b != 0L) && ((a < 0) != (b < 0))) q -= 1
        return q
    }

    // ---- one review --------------------------------------------------------------------------------------------

    fun review(card: FsrsCard, grade: ReviewGrade, nowMs: Long): FsrsCard = review(card, grade.rating, nowMs)

    /** Review [card] with [rating] (1..4) at [nowMs]. Returns the updated card (due, last review, state ...). */
    fun review(card: FsrsCard, rating: Int, nowMs: Long): FsrsCard {
        require(rating in 1..4) { "rating must be 1..4" }
        val days: Long? = card.lastReviewMs?.let { elapsedWholeDays(it, nowMs) }
        var state = card.state
        var step: Int? = card.step
        var stability = card.stability
        var difficulty = card.difficulty

        fun updateStabilityAndDifficulty() {
            val s = stability
            val d = difficulty
            if (s == null || d == null) {
                stability = initialStability(rating)
                difficulty = initialDifficulty(rating)
            } else if (days != null && days < 1) {
                stability = shortTermStability(s, rating)
                difficulty = nextDifficulty(d, rating)
            } else {
                val r = retrievability(s, days ?: 0L)
                stability = nextStability(d, s, r, rating)
                difficulty = nextDifficulty(d, rating)
            }
        }

        fun toReview(): Long {
            state = FsrsState.Review
            step = null
            return nextIntervalDays(stability!!).toLong() * Fsrs.DAY_MS
        }

        fun stepsInterval(steps: List<Long>): Long {
            val cur = step ?: 0
            if (steps.isEmpty() || (cur >= steps.size && rating >= 2)) return toReview()
            return when (rating) {
                1 -> { step = 0; steps[0] }
                2 -> when {
                    cur == 0 && steps.size == 1 -> steps[0] * 3 / 2
                    cur == 0 -> (steps[0] + steps[1]) / 2
                    else -> steps[cur]
                }
                3 -> if (cur + 1 == steps.size) toReview() else { step = cur + 1; steps[cur + 1] }
                else -> toReview()
            }
        }

        val intervalMs: Long = when (state) {
            FsrsState.Learning -> {
                updateStabilityAndDifficulty()
                stepsInterval(learningStepsMs)
            }
            FsrsState.Review -> {
                val s = stability!!
                val d = difficulty!!
                stability = if (days != null && days < 1) {
                    shortTermStability(s, rating)
                } else {
                    nextStability(d, s, retrievability(s, days ?: 0L), rating)
                }
                difficulty = nextDifficulty(d, rating)
                if (rating == 1 && relearningStepsMs.isNotEmpty()) {
                    state = FsrsState.Relearning
                    step = 0
                    relearningStepsMs[0]
                } else {
                    nextIntervalDays(stability).toLong() * Fsrs.DAY_MS
                }
            }
            FsrsState.Relearning -> {
                updateStabilityAndDifficulty()
                stepsInterval(relearningStepsMs)
            }
        }
        return FsrsCard(state, step, stability, difficulty, nowMs + intervalMs, nowMs)
    }
}

/**
 * Old ladder record (iOS `WordReviewState`: step 0...5, dueAt, answers; Android counterpart) -> FSRS card,
 * without rescheduling (R3-P decision, fixture `fsrs.json` `legacy`).
 */
object LegacyReviewConverter {
    /** Old ladder days for step 0...5 (`WordReviewState.grade`). */
    val LADDER_DAYS: List<Int> = listOf(1, 3, 7, 14, 30, 60)

    /** Initial difficulty of rating Hard (2) under the default parameters. */
    val INITIAL_DIFFICULTY: Double = FsrsScheduler().initialDifficulty(2)

    /**
     * @param answerCount number of answers the old record has; 0 = a new word, returns null (the first answer
     *   starts a new card with [Fsrs.newCard]).
     * @param lastAnswerMs time of the latest answer; if null (should not happen) null is returned.
     * @param dueMs the old due time; kept unchanged. If null, last answer + ladder days is used.
     */
    fun convert(step: Int, answerCount: Int, lastAnswerMs: Long?, dueMs: Long?): FsrsCard? {
        if (answerCount <= 0 || lastAnswerMs == null) return null
        val clamped = min(max(step, 0), LADDER_DAYS.size - 1)
        val days = LADDER_DAYS[clamped]
        return FsrsCard(
            state = FsrsState.Review,
            step = null,
            stability = days.toDouble(),
            difficulty = INITIAL_DIFFICULTY,
            dueMs = dueMs ?: (lastAnswerMs + days * Fsrs.DAY_MS),
            lastReviewMs = lastAnswerMs,
        )
    }
}

/** Freeze each choice on reveal and use that interval from the instant of the answer. */
class ReviewForecast(val original: FsrsCard?, private val point: Long) {
    private val choices = FsrsScheduler().let { scheduler ->
        ReviewGrade.entries.associateWith { scheduler.review(original ?: Fsrs.newCard(point), it, point) }
    }

    fun answer(grade: ReviewGrade, now: Long): FsrsCard {
        val card = choices.getValue(grade)
        return card.copy(dueMs = now + (card.dueMs - point), lastReviewMs = now)
    }

    fun label(grade: ReviewGrade): String = intervalLabel((choices.getValue(grade).dueMs - point) / 60_000L)

    companion object {
        fun intervalLabel(minutes: Long): String = when {
            minutes >= 43200 && minutes % 43200 == 0L -> "${minutes / 43200} 个月后"
            minutes >= 1440 && minutes % 1440 == 0L -> "${minutes / 1440} 天后"
            minutes >= 60 && minutes % 60 == 0L -> "${minutes / 60} 小时后"
            else -> "$minutes 分钟后"
        }
    }
}

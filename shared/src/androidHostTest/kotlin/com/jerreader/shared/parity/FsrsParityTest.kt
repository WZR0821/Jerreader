package com.jerreader.shared.parity

import com.jerreader.shared.review.Fsrs
import com.jerreader.shared.review.ReviewForecast
import com.jerreader.shared.review.FsrsCard
import com.jerreader.shared.review.FsrsScheduler
import com.jerreader.shared.review.FsrsState
import com.jerreader.shared.review.LegacyReviewConverter
import com.jerreader.shared.review.ReviewGrade
import org.json.JSONObject
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FsrsParityTest {
    private val doc = Fixtures.load("fsrs.json")
    private val tol = doc.getJSONObject("algorithm").getDouble("tolerance")

    private fun ms(minutes: Double): Long {
        val v = minutes * Fsrs.MINUTE_MS
        assertEquals(v, Math.rint(v), "fixture time must be whole milliseconds")
        return v.toLong()
    }

    private fun assertClose(expected: Double, actual: Double?, what: String) {
        assertNotNull(actual, what)
        assertTrue(abs(expected - actual) <= tol, "$what: expected $expected got $actual")
    }

    private fun stateName(s: FsrsState) = when (s) { FsrsState.Learning -> "learning"; FsrsState.Review -> "review"; FsrsState.Relearning -> "relearning" }

    private fun checkRow(exp: JSONObject, card: FsrsCard, atMs: Long, what: String) {
        assertEquals(exp.getString("state"), stateName(card.state), "$what state")
        assertEquals(exp.intOrNull("step"), card.step, "$what step")
        assertClose(exp.getDouble("stability"), card.stability, "$what stability")
        assertClose(exp.getDouble("difficulty"), card.difficulty, "$what difficulty")
        assertEquals(ms(exp.getDouble("dueAtMinutes")), card.dueMs, "$what due")
        assertEquals(ms(exp.getDouble("intervalMinutes")), card.dueMs - atMs, "$what interval")
        assertEquals(atMs, card.lastReviewMs, "$what lastReview")
    }

    private fun gradeOf(v: Any): Int = when (v) {
        is Int -> v
        is String -> ReviewGrade.valueOf(v.replaceFirstChar { it.uppercase() }).rating
        else -> error("grade $v")
    }

    private fun runReviews(sched: FsrsScheduler, start: FsrsCard, reviews: List<JSONObject>, expected: List<JSONObject>, name: String): FsrsCard {
        assertEquals(reviews.size, expected.size, name)
        var card = start
        for ((i, r) in reviews.withIndex()) {
            val at = ms(r.getDouble("atMinutes"))
            card = sched.review(card, gradeOf(r.get("grade")), at)
            checkRow(expected[i], card, at, "$name #$i")
        }
        return card
    }

    @Test
    fun formulaVectors() {
        val f = doc.getJSONObject("formulas")
        val s = FsrsScheduler()
        for (v in f.getJSONArray("retrievability").objects())
            assertClose(v.getDouble("expected"), s.retrievability(v.getDouble("stability"), v.getLong("elapsedDays")), "retrievability $v")
        for (v in f.getJSONArray("intervalDays").objects())
            assertEquals(v.getInt("expected"), s.nextIntervalDays(v.getDouble("stability"), v.getDouble("retention")), "interval $v")
        for (v in f.getJSONArray("initial").objects()) {
            val r = v.getInt("rating")
            assertClose(v.getDouble("stability"), s.initialStability(r), "init S $r")
            assertClose(v.getDouble("difficulty"), s.initialDifficulty(r), "init D $r")
        }
    }

    @Test
    fun parametersMatchFixture() {
        val p = doc.getJSONObject("algorithm").getJSONArray("parameters")
        assertEquals(21, p.length())
        for (i in 0 until 21) assertEquals(p.getDouble(i), Fsrs.DEFAULT_PARAMETERS[i], "w[$i]")
    }

    @Test
    fun preparedChoiceRetainsTheDisplayedInterval() {
        val cases = doc.getJSONObject("preview")
        val scheduler = FsrsScheduler()
        val blank = ReviewForecast(null, 123L)
        for (grade in ReviewGrade.entries) {
            assertEquals(cases.getJSONObject("new").getString(grade.name.lowercase()), blank.label(grade))
            assertEquals(scheduler.review(Fsrs.newCard(124L), grade, 124L), blank.answer(grade, 124L))
        }
        for (unit in cases.getJSONArray("units").objects()) {
            assertEquals(unit.getString("label"), ReviewForecast.intervalLabel(unit.getLong("minutes")))
        }
        for (case in doc.getJSONObject("app").getJSONArray("cases").objects()) {
            var card = Fsrs.newCard(ms(case.getDouble("startMinutes")))
            for (row in case.getJSONArray("reviews").objects()) {
                val at = ms(row.getDouble("atMinutes"))
                val forecast = ReviewForecast(card, at)
                for (grade in ReviewGrade.entries) {
                    val expected = scheduler.review(card, grade, at)
                    assertEquals(expected, forecast.answer(grade, at))
                    val late = at + ms(1441.0)
                    assertEquals(expected.dueMs - at, forecast.answer(grade, late).dueMs - late)
                }
                card = scheduler.review(card, gradeOf(row.get("grade")), at)
            }
        }
    }

    @Test
    fun officialVectors() {
        val o = doc.getJSONObject("official")
        val steps = o.getJSONObject("steps")
        val sched = FsrsScheduler(
            learningStepsMs = steps.getJSONArray("learningMinutes").let { a -> (0 until a.length()).map { ms(a.getDouble(it)) } },
            relearningStepsMs = steps.getJSONArray("relearningMinutes").let { a -> (0 until a.length()).map { ms(a.getDouble(it)) } },
        )
        for (v in o.getJSONArray("vectors").objects()) {
            val name = v.getString("name")
            val start = ms(v.getDouble("startMinutes"))
            val final = runReviews(sched, Fsrs.newCard(start), v.getJSONArray("reviews").objects(), v.getJSONArray("expected").objects(), name)
            v.optJSONObject("officialExpectedFinal")?.let {
                // the library's own test uses its own tolerance (1e-4), written in the vector
                val t = it.getDouble("tolerance")
                assertTrue(abs(it.getDouble("stability") - final.stability!!) <= t, "$name official S ${final.stability}")
                assertTrue(abs(it.getDouble("difficulty") - final.difficulty!!) <= t, "$name official D ${final.difficulty}")
            }
        }
    }

    @Test
    fun officialIntervalDays() {
        // test_review_card: whole-day intervals of the library's own test.
        val v = doc.getJSONObject("official").getJSONArray("vectors").getJSONObject(0)
        val exp = v.getJSONArray("officialExpectedIntervalDays")
        val rows = v.getJSONArray("expected").objects()
        for (i in rows.indices) assertEquals(exp.getLong(i), (ms(rows[i].getDouble("intervalMinutes")) / Fsrs.DAY_MS), "interval day $i")
    }

    @Test
    fun appSequences() {
        val app = doc.getJSONObject("app")
        val steps = app.getJSONObject("steps")
        val sched = FsrsScheduler(
            learningStepsMs = steps.getJSONArray("learningMinutes").let { a -> (0 until a.length()).map { ms(a.getDouble(it)) } },
            relearningStepsMs = steps.getJSONArray("relearningMinutes").let { a -> (0 until a.length()).map { ms(a.getDouble(it)) } },
        )
        // the scheduler defaults are the app mode
        val dflt = FsrsScheduler()
        for (c in app.getJSONArray("cases").objects()) {
            val name = c.getString("name")
            val start = Fsrs.newCard(ms(c.getDouble("startMinutes")))
            val reviews = c.getJSONArray("reviews").objects()
            val expected = c.getJSONArray("expected").objects()
            runReviews(sched, start, reviews, expected, name)
            runReviews(dflt, start, reviews, expected, "$name (defaults)")
        }
    }

    @Test
    fun legacyConversion() {
        val legacy = doc.getJSONObject("legacy")
        val ladder = legacy.getJSONArray("ladderDays")
        assertEquals((0 until ladder.length()).map { ladder.getInt(it) }, LegacyReviewConverter.LADDER_DAYS)
        assertClose(legacy.getDouble("initialDifficulty"), LegacyReviewConverter.INITIAL_DIFFICULTY, "initial difficulty")
        val sched = FsrsScheduler()
        for (c in legacy.getJSONArray("cases").objects()) {
            val name = c.getString("name")
            val inp = c.getJSONObject("input")
            val converted = LegacyReviewConverter.convert(
                step = inp.getInt("step"),
                answerCount = inp.getInt("answerCount"),
                lastAnswerMs = if (inp.isNull("lastAnswerAtMinutes")) null else ms(inp.getDouble("lastAnswerAtMinutes")),
                dueMs = if (inp.isNull("dueAtMinutes")) null else ms(inp.getDouble("dueAtMinutes")),
            )
            val start: FsrsCard
            if (c.isNull("expectedConverted")) {
                assertNull(converted, "$name converted")
                start = Fsrs.newCard(ms(c.getJSONArray("reviews").getJSONObject(0).getDouble("atMinutes")))
            } else {
                val e = c.getJSONObject("expectedConverted")
                assertNotNull(converted, "$name converted")
                assertEquals(e.getString("state"), stateName(converted.state), name)
                assertEquals(e.intOrNull("step"), converted.step, name)
                assertClose(e.getDouble("stability"), converted.stability, "$name S")
                assertClose(e.getDouble("difficulty"), converted.difficulty, "$name D")
                assertEquals(ms(e.getDouble("lastReviewAtMinutes")), converted.lastReviewMs, "$name last")
                assertEquals(ms(e.getDouble("dueAtMinutes")), converted.dueMs, "$name due")
                start = converted
            }
            runReviews(sched, start, c.getJSONArray("reviews").objects(), c.getJSONArray("expected").objects(), name)
        }
    }
}

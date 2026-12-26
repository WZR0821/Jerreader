package com.jerreader.android.learning

import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.shared.learning.ReviewAnswer
import com.jerreader.shared.learning.ReviewGrade
import com.jerreader.shared.learning.WordReviewState
import com.jerreader.shared.review.Fsrs
import com.jerreader.shared.review.ReviewForecast
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 复习调度换成 FSRS: the first answer, the old record's conversion, and the one-time migration that can run again. */
class FsrsReviewTest {
    private val ai = FakeLearningAIDao()
    private val learning = FakeLearningDao()
    private val day = Fsrs.DAY_MS
    private val t0 = 1_800_000_000_000L
    private val service = FsrsReviewService(ai, clock = { t0 })

    private fun word(key: String, review: WordReviewState?) = WordLookupEntity(
        key, key, key, null, "ja", null, "d", null, null, null, null, null, null, null, "p", 1, 0, 0, true, true,
        review?.let(WordReviewCodec::encode)
    ).also { learning.words[key] = it }

    @Test fun forecastPersistsTheDisplayedDelayForEveryGrade() = runBlocking<Unit> {
        val forecast = ReviewForecast(null, t0)
        val stamp = t0 + day + 1234
        ReviewGrade.entries.forEach { grade ->
            val expected = forecast.label(grade.rating())
            val key = grade.name
            assertNull(ai.fsrs["word|$key"])
            val answer = service.grade("word", key, WordReviewState(), grade, stamp, null, forecast)
            val due = ai.fsrs.getValue("word|$key").dueAtEpochMillis
            assertEquals(answer.dueAt, due)
            assertEquals(forecast.answer(grade.rating(), t0).dueMs - t0, due - stamp)
            assertEquals(expected, ReviewForecast.intervalLabel((due - stamp) / Fsrs.MINUTE_MS))
        }
    }

    @Test fun aNewWordsFirstAnswersFollowTheLearningSteps() = runBlocking<Unit> {
        val first = service.grade("word", "w", WordReviewState(), ReviewGrade.UNKNOWN, t0, null)
        assertEquals(t0 + 10 * Fsrs.MINUTE_MS, first.dueAt)
        assertEquals(1, first.answers.size)
        val row = ai.fsrs["word|w"]!!
        assertEquals("learning", row.state); assertEquals(1, row.reps); assertEquals(1, row.lapses); assertFalse(row.migratedFromLegacy)
        // 认识 on a new word with one 10-minute step graduates it to review with a whole-day interval.
        val known = service.grade("word", "w2", WordReviewState(), ReviewGrade.KNOWN, t0, null)
        assertTrue(known.dueAt > t0 + day - 1)
        assertEquals("review", ai.fsrs["word|w2"]!!.state)
        assertEquals(0L, (known.dueAt - t0) % day)
    }

    @Test fun anOldRecordIsConvertedWithoutRescheduling() = runBlocking<Unit> {
        // Answered 3 days ago, on the 14-day step (3), due in 11 days.
        val legacy = WordReviewState(step = 3, dueAt = t0 + 11 * day, answers = listOf(ReviewAnswer(t0 - 3 * day, true)))
        val next = service.grade("word", "old", legacy, ReviewGrade.KNOWN, t0, null)
        val row = ai.fsrs["word|old"]!!
        assertTrue(row.migratedFromLegacy)
        assertEquals("review", row.state)
        assertEquals(2, row.reps)
        assertNotNull(row.stability); assertTrue(row.stability!! > 14.0) // answering right at 3 of 14 days still grows it
        assertEquals(row.dueAtEpochMillis, next.dueAt)
        assertEquals(2, next.answers.size) // the record keeps the answer as before
    }

    @Test fun aSecondAnswerUsesTheStoredStateAndAResetStartsAgain() = runBlocking<Unit> {
        val a = service.grade("word", "w", WordReviewState(), ReviewGrade.KNOWN, t0, null)
        val stateAfterFirst = WordReviewState(step = 1, dueAt = a.dueAt, answers = a.answers)
        val b = service.grade("word", "w", stateAfterFirst, ReviewGrade.KNOWN, a.dueAt, null)
        assertEquals(2, ai.fsrs["word|w"]!!.reps)
        assertTrue(b.dueAt > a.dueAt + day)
        // The reader reset the word (no answers): it is a new card again.
        service.grade("word", "w", WordReviewState(), ReviewGrade.UNKNOWN, a.dueAt, null)
        assertEquals(1, ai.fsrs["word|w"]!!.reps)
    }

    @Test fun forgettingAReviewCardRelearnsItAndCountsALapse() = runBlocking<Unit> {
        val legacy = WordReviewState(step = 4, dueAt = t0, answers = listOf(ReviewAnswer(t0 - 30 * day, true)))
        val next = service.grade("sentence", "s", legacy, ReviewGrade.UNKNOWN, t0, null)
        val row = ai.fsrs["sentence|s"]!!
        assertEquals("relearning", row.state); assertEquals(1, row.lapses)
        assertEquals(t0 + 10 * Fsrs.MINUTE_MS, next.dueAt)
    }

    @Test fun theMigrationConvertsAnsweredRecordsOnceAndLeavesTheOldJsonAlone() = runBlocking<Unit> {
        val answered = WordReviewState(step = 2, dueAt = t0 + 5 * day, answers = listOf(ReviewAnswer(t0 - 2 * day, true), ReviewAnswer(t0 - 9 * day, false)))
        word("a", answered); word("new", null); word("blank", WordReviewState())
        learning.favorites["f"] = TranslationFavoriteEntity(
            "f", "原", "译", "ja", "zh-Hans", "p", null, null, null, 0, 0, reviewJson = WordReviewCodec.encode(answered)
        )
        val migration = LegacyReviewMigration(learning.dao, ai, clock = { t0 })
        assertEquals(2, migration.run())
        val row = ai.fsrs["word|a"]!!
        assertEquals(7.0, row.stability!!, 1e-9); assertEquals(t0 + 5 * day, row.dueAtEpochMillis)
        assertEquals(2, row.reps); assertEquals(1, row.lapses); assertTrue(row.migratedFromLegacy)
        assertNotNull(ai.fsrs["sentence|f"]); assertNull(ai.fsrs["word|new"]); assertNull(ai.fsrs["word|blank"])
        assertEquals(WordReviewCodec.encode(answered), learning.words["a"]!!.reviewJson)
        // Running it again changes nothing, even after a later answer moved a state on.
        ai.fsrs["word|a"] = row.copy(reps = 9)
        assertEquals(0, migration.run())
        assertEquals(9, ai.fsrs["word|a"]!!.reps)
    }
}

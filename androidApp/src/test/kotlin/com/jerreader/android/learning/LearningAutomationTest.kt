package com.jerreader.android.learning

import com.jerreader.android.data.LearningItemEntity
import com.jerreader.android.data.ReadSentenceEntity
import com.jerreader.android.data.QuizSetEntity
import com.jerreader.android.translation.AIDailyUsageSource
import com.jerreader.shared.ai.AITrigger
import com.jerreader.shared.ai.LearningAISettings
import com.jerreader.shared.ai.LearningProactivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZoneOffset

/** 主动度三档 and the daily-limit gate over the queue. */
class LearningAutomationTest {
    private val ai = FakeLearningAIDao()
    private val noon = java.time.LocalDate.of(2026, 12, 10).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private var settings = LearningAISettings(sentencesConsent = true)
    private var used = 0L
    private var lastDay: String? = null
    private var kicks = 0
    private var ids = 0
    private val queue = LearningTaskQueue(
        LearningTaskStore(ai), { settings }, AIDailyUsageSource { used }, onUnmeteredNetwork = { true },
        clock = { noon }, newId = { "t${++ids}" }
    )
    private val automation = LearningAutomation(
        ai, queue, { settings }, { lastDay }, { lastDay = it }, clock = { noon }, zone = { ZoneId.of("UTC") }, onQueued = { kicks++ }
    )

    private fun sentence(n: Int, first: Long) = ReadSentenceEntity(
        "id$n", "key$n", "b", null, "book", "card", "s$n", "t", "ja", "zh-Hans", "p", null, null, null, null, first, first, 1, false, null
    ).also { ai.sentences[it.id] = it }

    private fun accepted(n: Int) = LearningItemEntity(
        "i$n", "word|ja|w$n", "word", "ja", "w$n", "w$n", null, "m", null, null, false, false, "accepted", null, null, 1, 0, n.toLong()
    ).also { ai.items[it.id] = it }

    @Test fun theFirstOpenOfTheDayOrganisesYesterdaysSentencesOnce() = runBlocking<Unit> {
        sentence(1, noon - 86_400_000L)
        val first = automation.onLearningPageOpened()
        assertEquals(listOf("organize"), first.map { it.kindId })
        assertEquals(AITrigger.Automatic, first.single().trigger)
        assertEquals("2026-12-10", lastDay)
        assertEquals(1, kicks)
        assertTrue(automation.onLearningPageOpened().isEmpty()) // not twice the same day
    }

    @Test fun todaysSentencesWaitForTomorrowAndNothingWaitingMeansNothingQueued() = runBlocking<Unit> {
        assertTrue(automation.onLearningPageOpened().isEmpty())
        sentence(1, noon - 1_000L)
        assertTrue(automation.onLearningPageOpened().isEmpty())
        assertEquals(0, kicks)
    }

    @Test fun aQuietReaderOrOneWhoNeverAgreedGetsNothingByItself() = runBlocking<Unit> {
        sentence(1, noon - 86_400_000L)
        settings = settings.copy(proactivity = LearningProactivity.Quiet)
        assertTrue(automation.onLearningPageOpened().isEmpty())
        settings = settings.copy(proactivity = LearningProactivity.Active, sentencesConsent = false)
        assertTrue(automation.onLearningPageOpened().isEmpty())
        assertTrue(ai.tasks.isEmpty())
    }

    @Test fun aQuizSetIsPreparedWhenThereIsMaterialAndNoneOpenToday() = runBlocking<Unit> {
        (1..3).forEach(::accepted)
        assertTrue(automation.onLearningPageOpened().isEmpty())
        settings = settings.copy(autoQuiz = true, savesHistory = false)
        assertTrue(automation.onLearningPageOpened().isEmpty())
        settings = settings.copy(savesHistory = true, queuePaused = true)
        assertTrue(automation.onLearningPageOpened().isEmpty())
        settings = settings.copy(queuePaused = false)
        assertEquals(listOf("quiz_prepare"), automation.onLearningPageOpened().map { it.kindId })
        ai.quizSets["q"] = QuizSetEntity("q", noon, "{}", "ready", 5, true, null, null, null)
        lastDay = null
        assertTrue(automation.onLearningPageOpened().isEmpty())
    }

    @Test fun reenteringAfterAnUnknownAutomaticResultDoesNotResend() = runBlocking<Unit> {
        settings = settings.copy(autoQuiz = true, savesHistory = true)
        var attempts = 0
        queue.register("quiz_prepare") { attempts++; LearningTaskOutcome.failed("unknown") }
        assertEquals(1, automation.onLearningPageOpened().size)
        queue.drain()
        repeat(3) {
            assertTrue(automation.onLearningPageOpened().isEmpty())
            queue.drain()
        }
        assertEquals(1, attempts)
    }

    @Test fun tapsQueueManualTasksThatTheLimitDoesNotStop() = runBlocking<Unit> {
        settings = settings.copy(dailyTokenCap = 100)
        used = 500
        val organize = automation.organizeNow("b")
        assertEquals(AITrigger.Manual, organize.trigger)
        val payload = org.json.JSONObject(organize.payload)
        assertEquals(3, payload.length())
        assertEquals("b", payload.getString("bookId"))
        assertEquals(OrganizeTaskHandler.DEFAULT_MAX_BATCHES, payload.getInt("maxBatches"))
        assertEquals(Long.MAX_VALUE, payload.getLong("beforeMs"))
        automation.gradeWaiting(AITrigger.Automatic)
        queue.register("organize") { LearningTaskOutcome.Success }
        queue.register("grade") { LearningTaskOutcome.Success }
        // The manual task starts at the limit; the automatic one is held.
        assertTrue(queue.runNext())
        assertEquals(false, queue.runNext())
        assertEquals(com.jerreader.shared.ai.AIQueueBlock.DailyLimit, queue.blockReason())
    }

    @Test fun aTaskThatCannotBeCuredStopsAfterOneTry() = runBlocking<Unit> {
        queue.register("organize") { LearningTaskOutcome.failedForGood("noConsent") }
        queue.register("grade") { LearningTaskOutcome.failed("degraded:notJSON") }
        automation.organizeNow()
        queue.enqueue("grade", "g", "{}", AITrigger.Manual)
        queue.runNext(); queue.runNext()
        val organise = ai.tasks.values.first { it.kind == "organize" }
        assertEquals("failed", organise.state); assertEquals(1, organise.attempts)
        val grade = ai.tasks.values.first { it.kind == "grade" }
        assertEquals("failed", grade.state)
        assertEquals(1, grade.attempts)
        assertEquals(false, queue.runNext())
    }
}

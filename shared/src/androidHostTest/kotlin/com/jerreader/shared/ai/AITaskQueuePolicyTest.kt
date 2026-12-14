package com.jerreader.shared.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 2.10.0 daily limit and task queue rules (notes/R3-schema.md 第 9、11、15 节). */
class AITaskQueuePolicyTest {
    private fun task(
        id: String, trigger: AITrigger = AITrigger.Automatic, status: AITaskStatus = AITaskStatus.Queued,
        attempts: Int = 0, created: Long = 0, updated: Long = 0
    ) = AITask(id, "organize", "organize|$id", trigger, "{}", status, attempts, created, updated, lastError = null)

    private fun conditions(
        now: Long = 1_000_000, paused: Boolean = false, wifiOnly: Boolean = true, unmetered: Boolean = true,
        daily: AIDailyLimitDecision = AIDailyLimitDecision.Allowed
    ) = AIQueueConditions(now, paused, wifiOnly, unmetered, daily)

    @Test fun theLimitOnlyStopsAutomaticTasks() {
        assertEquals(AIDailyLimitDecision.Allowed, AIDailyLimitPolicy.decide(null, 999_999, AITrigger.Automatic))
        assertEquals(AIDailyLimitDecision.Allowed, AIDailyLimitPolicy.decide(0, 999_999, AITrigger.Automatic))
        assertEquals(AIDailyLimitDecision.Allowed, AIDailyLimitPolicy.decide(1_000, 999, AITrigger.Automatic))
        assertEquals(AIDailyLimitDecision.StopAutomatic, AIDailyLimitPolicy.decide(1_000, 1_000, AITrigger.Automatic))
        assertEquals(AIDailyLimitDecision.AllowedWithNotice, AIDailyLimitPolicy.decide(1_000, 1_000, AITrigger.Manual))
        assertEquals(AIDailyLimitDecision.Allowed, AIDailyLimitPolicy.decide(1_000, 10, AITrigger.Manual))
        // 12-10 主持改：每日上限计当天全部功能，不只五个学习功能。
        assertEquals(com.jerreader.shared.translation.AIFeature.entries.map { it.id }.toSet(), AIDailyLimitPolicy.countedFeatureIds)
        assertTrue("translate" in AIDailyLimitPolicy.countedFeatureIds && "organize" in AIDailyLimitPolicy.countedFeatureIds)
        assertTrue(AIDailyLimitPolicy.tapWordAlignmentAllowed(1_000, 999))
        assertFalse(AIDailyLimitPolicy.tapWordAlignmentAllowed(1_000, 1_000))
        assertTrue(AIDailyLimitPolicy.tapWordAlignmentAllowed(null, 5_000_000))
        assertEquals(15L, AIDailyLimitPolicy.countedTokens(10, 5))
    }

    @Test fun theOldestEligibleTaskGoesFirstAndOnlyOneRuns() {
        val tasks = listOf(task("b", created = 2), task("a", created = 1), task("c", created = 3))
        assertEquals("a", AITaskQueuePolicy.next(tasks, conditions())?.id)
        assertNull(AITaskQueuePolicy.next(tasks + task("r", status = AITaskStatus.Running), conditions()))
        assertEquals(AIQueueBlock.Busy, AITaskQueuePolicy.blocked(tasks + task("r", status = AITaskStatus.Running), conditions()))
    }

    @Test fun theGatesRunInTheDocumentedOrder() {
        val auto = listOf(task("a"))
        val manual = listOf(task("m", AITrigger.Manual))
        // Pause holds everything, manual too.
        assertNull(AITaskQueuePolicy.next(manual, conditions(paused = true)))
        assertEquals(AIQueueBlock.Paused, AITaskQueuePolicy.blocked(manual, conditions(paused = true)))
        // 仅 Wi-Fi and the limit hold automatic tasks only.
        assertNull(AITaskQueuePolicy.next(auto, conditions(unmetered = false)))
        assertEquals(AIQueueBlock.NeedsUnmeteredNetwork, AITaskQueuePolicy.blocked(auto, conditions(unmetered = false)))
        assertEquals("m", AITaskQueuePolicy.next(manual, conditions(unmetered = false))?.id)
        assertNull(AITaskQueuePolicy.next(auto, conditions(daily = AIDailyLimitDecision.StopAutomatic)))
        assertEquals(AIQueueBlock.DailyLimit, AITaskQueuePolicy.blocked(auto, conditions(daily = AIDailyLimitDecision.StopAutomatic)))
        assertEquals("m", AITaskQueuePolicy.next(manual, conditions(daily = AIDailyLimitDecision.StopAutomatic))?.id)
        assertEquals("a", AITaskQueuePolicy.next(auto, conditions(wifiOnly = false, unmetered = false))?.id)
        // Nothing waiting: nothing blocks.
        assertNull(AITaskQueuePolicy.blocked(emptyList(), conditions(paused = true)))
    }

    @Test fun aFailedFirstTryWaitsAndTheSecondFailureIsFinal() {
        val first = AITaskQueuePolicy.started(task("a"), nowMs = 100)
        assertEquals(1, first.attempts)
        assertEquals(AITaskStatus.Running, first.status)
        val failed = AITaskQueuePolicy.finished(first, success = false, error = "http 500", nowMs = 200)
        assertEquals(AITaskStatus.Queued, failed.status)
        assertEquals("http 500", failed.lastError)
        // Not before the delay.
        assertNull(AITaskQueuePolicy.next(listOf(failed), conditions(now = 200 + AITaskQueuePolicy.RETRY_DELAY_MS - 1)))
        assertEquals("a", AITaskQueuePolicy.next(listOf(failed), conditions(now = 200 + AITaskQueuePolicy.RETRY_DELAY_MS))?.id)
        val second = AITaskQueuePolicy.started(failed, nowMs = 70_000)
        assertEquals(2, second.attempts)
        val final = AITaskQueuePolicy.finished(second, success = false, error = "http 500", nowMs = 70_100)
        assertEquals(AITaskStatus.Failed, final.status)
        assertEquals(70_100L, final.finishedAtMs)
        assertEquals(AITaskStatus.Succeeded, AITaskQueuePolicy.finished(second, true, null, 70_100).status)
    }

    @Test fun startUpPutsInterruptedTasksBackAndEndsOnesThatKeepKillingTheProcess() {
        val running = task("a", status = AITaskStatus.Running, attempts = 1)
        val back = AITaskQueuePolicy.recovered(running, nowMs = 500)
        assertEquals(AITaskStatus.Queued, back.status)
        assertEquals(1, back.attempts)
        assertEquals("a", AITaskQueuePolicy.next(listOf(back), conditions(now = 500))?.id)
        assertEquals(AITaskStatus.Failed, AITaskQueuePolicy.recovered(task("b", status = AITaskStatus.Running, attempts = 2), 500).status)
        assertEquals(AITaskStatus.Queued, AITaskQueuePolicy.recovered(task("c"), 500).status)
    }

    @Test fun cancelAndRetryByTheReader() {
        assertEquals(AITaskStatus.Cancelled, AITaskQueuePolicy.cancelled(task("a"), 5).status)
        assertEquals(AITaskStatus.Succeeded, AITaskQueuePolicy.cancelled(task("a", status = AITaskStatus.Succeeded), 5).status)
        val failed = task("a", status = AITaskStatus.Failed, attempts = 2)
        val again = AITaskQueuePolicy.retriedByReader(failed, 9)
        assertEquals(AITaskStatus.Queued, again.status)
        assertEquals(0, again.attempts)
        assertNull(again.lastError)
        assertTrue(AITaskQueuePolicy.next(listOf(again), conditions(now = 9)) != null)
        assertFalse(AITaskQueuePolicy.retriedByReader(task("b"), 9).attempts > 0)
    }

    @Test fun idsAreTheStoredWords() {
        assertEquals(listOf("queued", "running", "succeeded", "failed", "cancelled"), AITaskStatus.entries.map { it.id })
        assertEquals(listOf("organize", "quiz_prepare", "grade"), AITaskKind.entries.map { it.id })
        assertEquals(AITaskStatus.Failed, AITaskStatus.fromId("from-the-future"))
        assertNull(AITaskKind.fromId("from-the-future"))
        assertEquals(listOf("quiet", "normal", "active"), LearningProactivity.entries.map { it.id })
        assertEquals(LearningProactivity.Normal, LearningProactivity.fromId(null))
        val defaults = LearningAISettings()
        assertEquals(200_000L, defaults.dailyLimitOrNull)
        assertNull(LearningAISettings(dailyTokenCap = 0).dailyLimitOrNull)
        assertFalse(defaults.hasOwnModel)
    }
}

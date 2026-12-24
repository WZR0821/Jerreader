package com.jerreader.android.learning

import com.jerreader.shared.ai.AIQueueBlock
import com.jerreader.shared.ai.AITaskStatus
import com.jerreader.shared.ai.AITrigger
import com.jerreader.shared.ai.LearningAISettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.10.0 后台任务队列 with the Room store over an in-memory DAO: one at a time, one more try, pause, 仅 Wi-Fi, the daily limit. */
class LearningTaskQueueTest {
    private val dao = FakeLearningAIDao()
    private var now = 1_000_000L
    private var settings = LearningAISettings(wifiOnly = true, dailyTokenCap = 0L)
    private var unmetered = true
    private var used = 0L
    private var ids = 0
    private val queue = LearningTaskQueue(
        store = LearningTaskStore(dao),
        settings = { settings },
        dailyUsage = { used },
        onUnmeteredNetwork = { unmetered },
        clock = { now },
        newId = { "t${++ids}" }
    )

    private suspend fun status(id: String) = LearningTaskStore(dao).find(id)!!.status

    @Test fun reopeningAManualActionKeepsTheQueuedOrRunningJob() = runBlocking<Unit> {
        for (kind in listOf("organize", "quiz_prepare")) {
            val key = "$kind|same-selection"
            val original = queue.enqueue(kind, key)
            assertEquals(original.id, queue.enqueue(kind, key).id)
            var calls = 0
            queue.register(kind) {
                calls++
                val running = queue.enqueue(kind, key)
                assertEquals(original.id, running.id)
                assertEquals(AITaskStatus.Running, running.status)
                LearningTaskOutcome.Success
            }
            queue.drain()
            assertEquals(AITaskStatus.Succeeded, status(original.id))
            assertEquals(1, calls)
        }
    }

    @Test fun aTaskRunsOnceAndSucceeds() = runBlocking<Unit> {
        val seen = mutableListOf<String>()
        queue.register("organize") { task -> seen += task.payload; LearningTaskOutcome.Success }
        val task = queue.enqueue("organize", "organize|2026-12-10", """{"day":"2026-12-10"}""", AITrigger.Automatic)
        assertTrue(queue.runNext())
        assertEquals(listOf("""{"day":"2026-12-10"}"""), seen)
        assertEquals(AITaskStatus.Succeeded, status(task.id))
        assertEquals(1, LearningTaskStore(dao).find(task.id)!!.attempts)
        assertFalse(queue.runNext())
    }

    @Test fun theSameThingIsNotQueuedTwiceWhileItWaitsButIsAgainAfterItEnded() = runBlocking<Unit> {
        queue.register("organize") { LearningTaskOutcome.Success }
        val first = queue.enqueue("organize", "organize|d1")
        assertEquals(first.id, queue.enqueue("organize", "organize|d1").id)
        assertEquals(1, dao.tasks.size)
        queue.drain()
        assertEquals(AITaskStatus.Succeeded, status(first.id))
        val again = queue.enqueue("organize", "organize|d1", trigger = AITrigger.Manual)
        assertEquals(first.id, again.id)
        assertEquals(AITaskStatus.Queued, status(first.id))
        assertEquals(0, LearningTaskStore(dao).find(first.id)!!.attempts)
    }

    @Test fun aFailedTaskWaitsForExplicitRetry() = runBlocking<Unit> {
        var calls = 0
        queue.register("organize") { calls++; LearningTaskOutcome.failed("http 500") }
        val task = queue.enqueue("organize", "organize|d1", trigger = AITrigger.Automatic)
        assertTrue(queue.runNext())
        assertEquals(AITaskStatus.Failed, status(task.id))
        assertEquals("http 500", LearningTaskStore(dao).find(task.id)!!.lastError)
        now += 3_600_000L
        assertFalse(queue.runNext())
        assertEquals(1, calls)
        // The reader's 再试 starts it over.
        queue.retry(task.id)
        assertEquals(AITaskStatus.Queued, status(task.id))
        assertTrue(queue.runNext())
        assertEquals(2, calls)
    }

    @Test fun aHandlerThatThrowsFailsTheAttemptWithoutContent() = runBlocking<Unit> {
        queue.register("organize") { error("secret sentence") }
        val task = queue.enqueue("organize", "organize|d1")
        queue.runNext()
        val saved = LearningTaskStore(dao).find(task.id)!!
        assertEquals("exception:IllegalStateException", saved.lastError)
    }

    @Test fun aPausedQueueRunsNothing() = runBlocking<Unit> {
        queue.register("organize") { LearningTaskOutcome.Success }
        queue.enqueue("organize", "organize|d1", trigger = AITrigger.Manual)
        settings = settings.copy(queuePaused = true)
        assertFalse(queue.runNext())
        assertEquals(AIQueueBlock.Paused, queue.blockReason())
        settings = settings.copy(queuePaused = false)
        assertNull(queue.blockReason())
        assertTrue(queue.runNext())
    }

    @Test fun wifiOnlyHoldsAutomaticTasksOnAMeteredNetworkButNotManualOnes() = runBlocking<Unit> {
        queue.register("organize") { LearningTaskOutcome.Success }
        queue.register("quiz_prepare") { LearningTaskOutcome.Success }
        val auto = queue.enqueue("organize", "organize|d1", trigger = AITrigger.Automatic)
        unmetered = false
        assertFalse(queue.runNext())
        assertEquals(AIQueueBlock.NeedsUnmeteredNetwork, queue.blockReason())
        val manual = queue.enqueue("quiz_prepare", "quiz|today", trigger = AITrigger.Manual)
        assertTrue(queue.runNext())
        assertEquals(AITaskStatus.Succeeded, status(manual.id))
        assertEquals(AITaskStatus.Queued, status(auto.id))
        unmetered = true
        assertTrue(queue.runNext())
        assertEquals(AITaskStatus.Succeeded, status(auto.id))
        // With 仅 Wi-Fi off the network does not matter.
        settings = settings.copy(wifiOnly = false)
        unmetered = false
        queue.enqueue("organize", "organize|d2", trigger = AITrigger.Automatic)
        assertTrue(queue.runNext())
    }

    @Test fun theDailyLimitStopsAutomaticTasksOnlyAndNeverFailsThem() = runBlocking<Unit> {
        queue.register("organize") { LearningTaskOutcome.Success }
        settings = settings.copy(dailyTokenCap = 1_000L)
        used = 1_000L
        val auto = queue.enqueue("organize", "organize|d1", trigger = AITrigger.Automatic)
        assertFalse(queue.runNext())
        assertEquals(AIQueueBlock.DailyLimit, queue.blockReason())
        assertEquals(AITaskStatus.Queued, status(auto.id))
        assertEquals(0, LearningTaskStore(dao).find(auto.id)!!.attempts)
        val manual = queue.enqueue("organize", "organize|manual", trigger = AITrigger.Manual)
        assertTrue(queue.runNext())
        assertEquals(AITaskStatus.Succeeded, status(manual.id))
        // Next day: the count starts again.
        used = 0L
        assertTrue(queue.runNext())
        assertEquals(AITaskStatus.Succeeded, status(auto.id))
    }

    @Test fun aKindNobodyHandlesStaysQueuedAndDoesNotBlockOthers() = runBlocking<Unit> {
        queue.register("organize") { LearningTaskOutcome.Success }
        val unknown = queue.enqueue("from_the_future", "future|1")
        val known = queue.enqueue("organize", "organize|d1")
        assertTrue(queue.runNext())
        assertEquals(AITaskStatus.Succeeded, status(known.id))
        assertEquals(AITaskStatus.Queued, status(unknown.id))
    }

    @Test fun unknownResultDoesNotSendAgain() = runBlocking<Unit> {
        var calls = 0
        queue.register("organize") { calls++; LearningTaskOutcome.Success }
        val task = queue.enqueue("organize", "organize|d1")
        val store = LearningTaskStore(dao)
        store.save(store.find(task.id)!!.copy(status = AITaskStatus.Running, attempts = 1))
        assertFalse(queue.runNext())
        queue.recoverInterrupted()
        assertEquals(AITaskStatus.Failed, status(task.id))
        assertEquals(1, store.find(task.id)!!.attempts)
        assertFalse(queue.runNext())
        assertEquals(0, calls)
    }

    @Test fun aCancelledTaskIsNotRun() = runBlocking<Unit> {
        queue.register("organize") { LearningTaskOutcome.Success }
        val task = queue.enqueue("organize", "organize|d1")
        queue.cancel(task.id)
        assertEquals(AITaskStatus.Cancelled, status(task.id))
        assertFalse(queue.runNext())
    }

    @Test fun aTaskCancelledWhileRunningStaysCancelled() = runBlocking<Unit> {
        lateinit var id: String
        queue.register("organize") { queue.cancel(id); LearningTaskOutcome.Success }
        id = queue.enqueue("organize", "organize|d1").id
        queue.runNext()
        assertEquals(AITaskStatus.Cancelled, status(id))
    }
}

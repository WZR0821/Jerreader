package com.jerreader.android.learning

import com.jerreader.android.data.LearningAIDao
import com.jerreader.android.data.LearningTaskEntity
import com.jerreader.android.translation.AIDailyUsageSource
import com.jerreader.android.translation.LearningAISettingsSource
import com.jerreader.shared.ai.AIDailyLimitPolicy
import com.jerreader.shared.ai.AIQueueBlock
import com.jerreader.shared.ai.AIQueueConditions
import com.jerreader.shared.ai.AITask
import com.jerreader.shared.ai.AITaskQueuePolicy
import com.jerreader.shared.ai.AITaskStatus
import com.jerreader.shared.ai.AITrigger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** What a task's handler says when it ends. [error] is a category and a status code, never content. */
data class LearningTaskOutcome(val success: Boolean, val error: String? = null, val retry: Boolean = false) {
    companion object {
        val Success = LearningTaskOutcome(true)
        fun failed(error: String) = LearningTaskOutcome(false, error)

        /** A failure another try cannot cure (no consent, no model, the quota is used up): the task stops as failed. */
        fun failedForGood(error: String) = LearningTaskOutcome(false, error, retry = false)
    }
}

/** Where the queue's tasks are kept; Room in the app ([LearningTaskStore]), memory in tests. */
interface LearningTaskStorage {
    suspend fun all(): List<AITask>
    suspend fun find(id: String): AITask?
    suspend fun findByDedupeKey(key: String): AITask?

    /** Inserts a new task; false when one with this dedupe key is there already. */
    suspend fun insert(task: AITask): Boolean
    suspend fun save(task: AITask)
    suspend fun pruneFinished(before: Long): Int
}

/** 后台任务队列 stored in Room (`learning_tasks`, 2.10.0 R3 地基); the rules are [AITaskQueuePolicy]. */
class LearningTaskStore(private val dao: LearningAIDao) : LearningTaskStorage {
    override suspend fun all(): List<AITask> = dao.allTasks().map(::task)

    override suspend fun find(id: String): AITask? = dao.task(id)?.let(::task)

    override suspend fun findByDedupeKey(key: String): AITask? = dao.taskByDedupeKey(key)?.let(::task)

    override suspend fun insert(task: AITask): Boolean = dao.insertTaskIgnoringExisting(entity(task)) >= 0L

    override suspend fun save(task: AITask) { dao.updateTask(entity(task)) }

    override suspend fun pruneFinished(before: Long): Int = dao.pruneFinishedTasks(before)

    companion object {
        fun task(row: LearningTaskEntity): AITask = AITask(
            id = row.id,
            kindId = row.kind,
            dedupeKey = row.dedupeKey,
            trigger = if (row.auto) AITrigger.Automatic else AITrigger.Manual,
            payload = row.payloadJson,
            status = AITaskStatus.fromId(row.state),
            attempts = row.attempts,
            createdAtMs = row.createdAtEpochMillis,
            updatedAtMs = row.updatedAtEpochMillis,
            startedAtMs = row.startedAtEpochMillis,
            finishedAtMs = row.finishedAtEpochMillis,
            lastError = row.lastError
        )

        fun entity(task: AITask): LearningTaskEntity = LearningTaskEntity(
            id = task.id,
            kind = task.kindId,
            dedupeKey = task.dedupeKey,
            payloadJson = task.payload,
            auto = task.trigger == AITrigger.Automatic,
            state = task.status.id,
            attempts = task.attempts,
            lastError = task.lastError,
            createdAtEpochMillis = task.createdAtMs,
            updatedAtEpochMillis = task.updatedAtMs,
            startedAtEpochMillis = task.startedAtMs,
            finishedAtEpochMillis = task.finishedAtMs
        )
    }
}

/**
 * Runs the queue one task at a time. Handlers are registered per task kind by the features (batch 2); a task of
 * a kind nobody handles stays queued. [onUnmeteredNetwork] is read when a task is picked (仅 Wi-Fi). Tests pass
 * a fixed clock, network and usage.
 */
class LearningTaskQueue(
    private val store: LearningTaskStorage,
    private val settings: LearningAISettingsSource,
    private val dailyUsage: AIDailyUsageSource,
    private val onUnmeteredNetwork: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString().lowercase() }
) {
    private val handlers = mutableMapOf<String, suspend (AITask) -> LearningTaskOutcome>()
    private val running = Mutex()

    fun register(kindId: String, handler: suspend (AITask) -> LearningTaskOutcome) {
        handlers[kindId] = handler
    }

    /**
     * Puts a task in the queue. The same [dedupeKey] is not queued twice: while one is waiting or running it is
     * returned as it is; one that ended is queued again from the start (a manual 整理 after the day's run).
     */
    suspend fun enqueue(kindId: String, dedupeKey: String, payload: String = "{}", trigger: AITrigger = AITrigger.Manual): AITask {
        val now = clock()
        val permissions = settings as? LearningAISettingsStore
        val content = if (trigger == AITrigger.Automatic && permissions != null)
            org.json.JSONObject(payload).put("permissionRevision", permissions.permissionRevision).toString() else payload
        store.findByDedupeKey(dedupeKey)?.let { existing ->
            if (trigger == AITrigger.Automatic && existing.trigger == trigger && kindId != com.jerreader.shared.ai.AITaskKind.Grading.id) return existing
            if (existing.status == AITaskStatus.Queued || existing.status == AITaskStatus.Running) return existing
            val again = existing.copy(
                kindId = kindId, trigger = trigger, payload = content, status = AITaskStatus.Queued, attempts = 0,
                updatedAtMs = now, startedAtMs = null, finishedAtMs = null, lastError = null
            )
            store.save(again)
            return again
        }
        val task = AITask(
            id = newId(), kindId = kindId, dedupeKey = dedupeKey, trigger = trigger, payload = content,
            status = AITaskStatus.Queued, attempts = 0, createdAtMs = now, updatedAtMs = now, lastError = null
        )
        store.insert(task)
        return task
    }

    /** At start-up: an interrupted request has an unknown result and cannot be replayed. */
    suspend fun recoverInterrupted() {
        val now = clock()
        store.all().filter { it.status == AITaskStatus.Running || (it.status == AITaskStatus.Queued && it.attempts > 0) }.forEach { store.save(AITaskQueuePolicy.recovered(it, now)) }
    }

    suspend fun cancel(id: String) {
        val task = store.find(id) ?: return
        store.save(AITaskQueuePolicy.cancelled(task, clock()))
    }

    suspend fun retry(id: String) {
        val task = store.find(id) ?: return
        store.save(AITaskQueuePolicy.retriedByReader(task, clock()))
    }

    /** Why nothing may start now although something waits; null when the next task may start or nothing waits. */
    suspend fun blockReason(): AIQueueBlock? = AITaskQueuePolicy.blocked(store.all(), conditions())

    /**
     * Starts the next task that may and waits for it; false when none could start. One task at a time: a second
     * caller waits for the first.
     */
    suspend fun runNext(): Boolean = running.withLock {
        val tasks = store.all()
        val conditions = conditions()
        val next = AITaskQueuePolicy.next(tasks.filter { handlers.containsKey(it.kindId) }, conditions) ?: return@withLock false
        if (next.trigger == AITrigger.Automatic && settings is LearningAISettingsStore &&
            (org.json.JSONObject(next.payload).optLong("permissionRevision", -1L) != settings.permissionRevision ||
                !settings.allowsAutomatic(next.kindId == "quiz_prepare"))) {
            store.save(AITaskQueuePolicy.cancelled(next, clock()))
            return@withLock true
        }
        val started = AITaskQueuePolicy.started(next, clock())
        store.save(started)
        val outcome = try {
            if (next.trigger == AITrigger.Automatic && settings is LearningAISettingsStore) {
                val rev = org.json.JSONObject(next.payload).getLong("permissionRevision")
                val permission = LearningPermission(rev)
                kotlinx.coroutines.withContext(permission) {
                    handlers.getValue(next.kindId)(started).also { result ->
                        if (result.success) permission.committed.forEach { release -> release() }
                    }
                }
            } else handlers.getValue(next.kindId)(started)
        } catch (error: CancellationException) {
            // A request may already have reached the provider.
            store.save(AITaskQueuePolicy.recovered(started, clock()))
            throw error
        } catch (error: Exception) {
            LearningTaskOutcome.failed("exception:" + error.javaClass.simpleName)
        }
        // A task the reader cancelled while it ran stays cancelled.
        val current = store.find(started.id) ?: return@withLock true
        if (current.status == AITaskStatus.Running) {
            store.save(AITaskQueuePolicy.finished(current, outcome.success, outcome.error, clock()))
        }
        true
    }

    /** Runs until nothing may start. */
    suspend fun drain() {
        while (runNext()) { /* one task at a time */ }
    }

    private suspend fun conditions(): AIQueueConditions {
        val current = settings.current()
        val limit = current.dailyLimitOrNull
        val used = if (limit == null) 0L else dailyUsage.tokensToday()
        return AIQueueConditions(
            nowMs = clock(),
            paused = current.queuePaused,
            wifiOnly = current.wifiOnly,
            onUnmeteredNetwork = onUnmeteredNetwork(),
            dailyDecisionForAutomatic = AIDailyLimitPolicy.decide(limit, used, AITrigger.Automatic)
        )
    }
}

internal class LearningPermission(val revision: Long) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    val committed = mutableListOf<suspend () -> Unit>()
    companion object Key : kotlin.coroutines.CoroutineContext.Key<LearningPermission>
}

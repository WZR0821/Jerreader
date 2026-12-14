package com.jerreader.shared.ai

/**
 * 后台任务队列 (2.10.0 R3 地基): 整理 and 备题 wait in a queue and run one at a time. A task that fails is
 * tried once more, then stays failed; the reader can pause the queue; with 仅 Wi-Fi on, automatic tasks wait
 * for an unmetered network; an automatic task stops for the day at the 每日用量上限 ([AIDailyLimitPolicy]).
 * Manual tasks (the reader tapped 整理) ignore 仅 Wi-Fi and the limit (the limit only tells). Pure rules over a
 * snapshot; the host stores the tasks and runs them. Times are epoch milliseconds.
 */
enum class AITaskStatus(val id: String) {
    Queued("queued"),
    Running("running"),
    Succeeded("succeeded"),
    Failed("failed"),
    Cancelled("cancelled");

    companion object {
        fun fromId(id: String?): AITaskStatus = entries.firstOrNull { it.id == id } ?: Failed
    }
}

/** What a task does; an id nobody knows (a later version's) is kept as it is by the store, and never run. */
enum class AITaskKind(val id: String) {
    /** 整理: sentences -> words and grammar points. */
    Organize("organize"),

    /** 备题: a quiz set made ahead of time. */
    PrepareQuiz("quiz_prepare"),

    /** 分级: an AI estimate of a grammar point's level. */
    Grading("grade");

    companion object {
        fun fromId(id: String?): AITaskKind? = entries.firstOrNull { it.id == id }
    }
}

data class AITask(
    val id: String,
    val kindId: String,
    /** The same thing is not queued twice (`organize|2026-12-09`); unique in the store. */
    val dedupeKey: String,
    val trigger: AITrigger,
    /** What the task works on, as JSON text its handler reads; the queue never looks inside. */
    val payload: String,
    val status: AITaskStatus,
    /** How many times it has started. */
    val attempts: Int,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val startedAtMs: Long? = null,
    val finishedAtMs: Long? = null,
    /** The reason the last attempt failed, shown on the task. */
    val lastError: String?
)

/** Why nothing runs although tasks are waiting. */
enum class AIQueueBlock { Paused, NeedsUnmeteredNetwork, DailyLimit, Busy }

data class AIQueueConditions(
    val nowMs: Long,
    val paused: Boolean,
    val wifiOnly: Boolean,
    val onUnmeteredNetwork: Boolean,
    /** The decision for an automatic task today (see [AIDailyLimitPolicy.decide]). */
    val dailyDecisionForAutomatic: AIDailyLimitDecision
)

object AITaskQueuePolicy {
    /** The first try and one more. */
    const val MAX_ATTEMPTS = 2

    /** The pause before the second try. */
    const val RETRY_DELAY_MS = 60_000L

    /** When a waiting task may start: at once, or [RETRY_DELAY_MS] after its failed first try (the table has no column for it). */
    fun readyAtMs(task: AITask): Long = if (task.attempts >= 1) task.updatedAtMs + RETRY_DELAY_MS else 0L

    /** Why a waiting task may not start now, or null when the next one may. A paused queue holds manual tasks too. */
    fun blocked(tasks: List<AITask>, conditions: AIQueueConditions): AIQueueBlock? {
        if (tasks.any { it.status == AITaskStatus.Running }) return AIQueueBlock.Busy
        val waiting = tasks.filter { it.status == AITaskStatus.Queued && readyAtMs(it) <= conditions.nowMs }
        if (waiting.isEmpty()) return null
        if (conditions.paused) return AIQueueBlock.Paused
        return if (waiting.any { eligible(it, conditions) }) null else reasonAllWaitingBlocked(waiting, conditions)
    }

    /** The task to start now: the oldest eligible one; null when nothing may start. */
    fun next(tasks: List<AITask>, conditions: AIQueueConditions): AITask? {
        if (conditions.paused) return null
        if (tasks.any { it.status == AITaskStatus.Running }) return null
        return tasks
            .filter { it.status == AITaskStatus.Queued && readyAtMs(it) <= conditions.nowMs && eligible(it, conditions) }
            .minWithOrNull(compareBy<AITask> { it.createdAtMs }.thenBy { it.id })
    }

    private fun eligible(task: AITask, conditions: AIQueueConditions): Boolean {
        if (task.trigger == AITrigger.Manual) return true
        if (conditions.wifiOnly && !conditions.onUnmeteredNetwork) return false
        return conditions.dailyDecisionForAutomatic != AIDailyLimitDecision.StopAutomatic
    }

    private fun reasonAllWaitingBlocked(waiting: List<AITask>, conditions: AIQueueConditions): AIQueueBlock =
        if (conditions.wifiOnly && !conditions.onUnmeteredNetwork) AIQueueBlock.NeedsUnmeteredNetwork else AIQueueBlock.DailyLimit

    fun started(task: AITask, nowMs: Long): AITask =
        task.copy(status = AITaskStatus.Running, attempts = task.attempts + 1, updatedAtMs = nowMs, startedAtMs = nowMs)

    /** After an attempt: done, or put back for the one more try, or failed for good. */
    fun finished(task: AITask, success: Boolean, error: String?, nowMs: Long): AITask = when {
        success -> task.copy(status = AITaskStatus.Succeeded, updatedAtMs = nowMs, finishedAtMs = nowMs, lastError = null)
        task.attempts < MAX_ATTEMPTS -> task.copy(
            status = AITaskStatus.Queued, updatedAtMs = nowMs, lastError = error
        )
        else -> task.copy(status = AITaskStatus.Failed, updatedAtMs = nowMs, finishedAtMs = nowMs, lastError = error)
    }

    /**
     * A task left Running by a process that was killed goes back to Queued at start-up (R3-schema 第 9 节),
     * its attempt count kept, so a task that keeps killing the process still stops after two starts.
     */
    fun recovered(task: AITask, nowMs: Long): AITask =
        if (task.status != AITaskStatus.Running) task
        else if (task.attempts >= MAX_ATTEMPTS) task.copy(status = AITaskStatus.Failed, updatedAtMs = nowMs, finishedAtMs = nowMs, lastError = "interrupted")
        else task.copy(status = AITaskStatus.Queued, updatedAtMs = nowMs - RETRY_DELAY_MS) // ready at once: readyAtMs adds the delay back

    /** The reader's 再试 on a failed task: back in the queue with a fresh count. */
    fun retriedByReader(task: AITask, nowMs: Long): AITask =
        if (task.status != AITaskStatus.Failed) task
        else task.copy(status = AITaskStatus.Queued, attempts = 0, updatedAtMs = nowMs, finishedAtMs = null, lastError = null)

    /** 取消: a task that has not finished stops waiting. */
    fun cancelled(task: AITask, nowMs: Long): AITask =
        if (task.status == AITaskStatus.Queued || task.status == AITaskStatus.Running) {
            task.copy(status = AITaskStatus.Cancelled, updatedAtMs = nowMs, finishedAtMs = nowMs)
        } else task
}

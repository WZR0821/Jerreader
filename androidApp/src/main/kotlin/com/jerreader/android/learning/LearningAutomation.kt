package com.jerreader.android.learning

import com.jerreader.android.data.LearningAIDao
import com.jerreader.android.translation.LearningAISettingsSource
import com.jerreader.shared.ai.AITask
import com.jerreader.shared.ai.AITaskKind
import com.jerreader.shared.ai.AITrigger
import com.jerreader.shared.ai.LearningProactivityRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/**
 * 主动度三档 over the queue (PLAN_3.0.0 第 3 节地基, R3-plan.md): the calls the learning screens make (batch 2 UI, in the
 * main checkout). 安静: nothing by itself, only the reader's taps ([organizeNow], [prepareQuizNow]). 适中 and 积极: the first
 * time the learning page opens each day, the sentences read before today are organised (and a quiz set is prepared when
 * material is there); 积极 also adds the results without asking (done in [OrganizeTaskHandler] by the status it gives).
 * Nothing is queued when nothing waits, so nothing is sent for nothing. Every task goes through the queue's gates
 * (暂停, 仅 Wi-Fi, 每日上限).
 */
class LearningAutomation(
    private val dao: LearningAIDao,
    private val queue: LearningTaskQueue,
    private val settings: LearningAISettingsSource,
    private val lastAutoDay: () -> String?,
    private val setLastAutoDay: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val onQueued: () -> Unit = {}
) {
    private fun today(): LocalDate = java.time.Instant.ofEpochMilli(clock()).atZone(zone()).toLocalDate()

    private fun startOfToday(): Long = today().atStartOfDay(zone()).toInstant().toEpochMilli()

    /** The learning page opened: queue the day's automatic tasks the settings allow. Returns what was queued. */
    suspend fun onLearningPageOpened(): List<AITask> {
        val current = settings.current()
        val day = today().toString()
        val before = startOfToday()
        val waiting = dao.unorganizedSentenceCount(null, before)
        val queued = ArrayList<AITask>()
        if (current.savesHistory && !current.queuePaused && LearningProactivityRules.shouldAutoOrganize(current.proactivity, current.sentencesConsent, lastAutoDay(), day, waiting)) {
            queued += queue.enqueue(
                AITaskKind.Organize.id, "organize|$day", JSONObject().put("beforeMs", before).toString(), AITrigger.Automatic
            )
            setLastAutoDay(day)
        }
        if (current.autoQuiz && current.savesHistory && !current.queuePaused && LearningProactivityRules.shouldAutoPrepareQuiz(current.proactivity, current.sentencesConsent) &&
            dao.openPreparedSetCount(0L) == 0 && dao.taskByDedupeKey("quiz_prepare|$day") == null
        ) {
            queued += queue.enqueue(
                AITaskKind.PrepareQuiz.id, "quiz_prepare|$day",
                JSONObject().put("count", QuizPrepareTaskHandler.DEFAULT_COUNT).put("prepared", true).toString(), AITrigger.Automatic
            )
        }
        if (queued.isNotEmpty()) onQueued()
        return queued
    }

    /** 整理 by tap (any mode): the sentences waiting, all the way to now; sent at once, not held by 仅 Wi-Fi or the limit. */
    suspend fun organizeNow(bookId: String? = null, batches: Int = OrganizeTaskHandler.DEFAULT_MAX_BATCHES, before: Long = Long.MAX_VALUE,
                            confirmed: List<String>? = null): AITask {
        val payload = JSONObject().put("maxBatches", batches).put("beforeMs", before).apply {
            bookId?.let { put("bookId", it) }
            confirmed?.let { put("confirmed", org.json.JSONArray(it)) }
        }.toString()
        return queue.enqueue(AITaskKind.Organize.id, "organize|manual", payload, AITrigger.Manual).also { onQueued() }
    }

    /** 出题 by tap: a set of [count] questions from the accepted items. */
    suspend fun prepareQuizNow(count: Int = QuizPrepareTaskHandler.DEFAULT_COUNT): AITask =
        queue.enqueue(
            AITaskKind.PrepareQuiz.id, "quiz_prepare|manual",
            JSONObject().put("count", count).put("prepared", false).toString(), AITrigger.Manual
        ).also { onQueued() }

    /** 出题 by tap with a range (一键出题): payload keys `scope.source`, `bookId`, `kinds`, `levels`, `states`; no scope = today's recommendation. */
    suspend fun prepareQuizNow(count: Int, scope: com.jerreader.shared.ai.QuizScope?, digest: String? = null): AITask =
        queue.enqueue(AITaskKind.PrepareQuiz.id, "quiz_prepare|manual", QuizScopeJson.payload(count, scope, digest), AITrigger.Manual).also { onQueued() }

    /** Queues 分级 for the grammar points still without a level; the task itself finds them. */
    suspend fun gradeWaiting(trigger: AITrigger) {
        queue.enqueue(AITaskKind.Grading.id, "grade|waiting", "{}", trigger)
        onQueued()
    }
}

/** Runs the queue in the background after something was queued; one drain at a time (the queue's lock does that). */
class LearningTaskRunner(
    private val queue: LearningTaskQueue,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    fun kick() {
        scope.launch { runCatching { queue.drain() } }
    }
}

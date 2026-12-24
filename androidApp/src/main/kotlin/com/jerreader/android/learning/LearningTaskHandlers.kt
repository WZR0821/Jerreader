package com.jerreader.android.learning

import androidx.room.withTransaction
import com.jerreader.android.data.GrammarLevelCacheEntity
import com.jerreader.android.data.LearningAIDao
import com.jerreader.android.data.LearningItemEntity
import com.jerreader.android.data.LearningItemSourceEntity
import com.jerreader.android.data.QuizQuestionEntity
import com.jerreader.android.data.QuizSetEntity
import com.jerreader.android.translation.LearningAISettingsSource
import com.jerreader.android.translation.StructuredAIPort
import com.jerreader.android.translation.StructuredAIRequest
import com.jerreader.android.translation.StructuredAIResponse
import com.jerreader.android.translation.StructuredStop
import com.jerreader.shared.ai.AITask
import com.jerreader.shared.ai.AITaskKind
import com.jerreader.shared.ai.GradingPrompt
import com.jerreader.shared.ai.GradingValidator
import com.jerreader.shared.ai.LearningProactivityRules
import com.jerreader.shared.ai.OrganizePrompt
import com.jerreader.shared.ai.OrganizeValidator
import com.jerreader.shared.ai.AuthoredQuizValidator
import com.jerreader.shared.ai.QuizAudit
import com.jerreader.shared.ai.QuizAuthor
import com.jerreader.shared.ai.QuizAuthorPrompt
import com.jerreader.shared.ai.QuizDraft
import com.jerreader.shared.ai.QuizPrompt
import com.jerreader.shared.ai.QuizSeed
import com.jerreader.shared.ai.QuizValidator
import com.jerreader.shared.ai.StructuredOutcome
import com.jerreader.shared.translation.AIFeature
import com.jerreader.shared.translation.TranslationFailure
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

private fun newId() = UUID.randomUUID().toString().lowercase()

/** The outcome of a call that gave no usable answer; only a category and a status, never content. */
internal fun <T> StructuredAIResponse<T>.failureOutcome(): LearningTaskOutcome? {
    when (stopped) {
        StructuredStop.DailyLimit -> return LearningTaskOutcome.failedForGood("dailyLimit")
        StructuredStop.NotConfigured -> return LearningTaskOutcome.failedForGood("notConfigured")
        null -> Unit
    }
    val parsed = result
    if (parsed != null && parsed.outcome == StructuredOutcome.Parsed) return null
    val error = failure
    val quota = error is TranslationFailure.ProviderRejected &&
        listOf("quota", "limit", "insufficient", "额度", "余额", "用完").any { (error.message ?: "").lowercase(Locale.ROOT).contains(it) }
    if (quota) return LearningTaskOutcome.failedForGood("quota")
    return LearningTaskOutcome.failed("degraded:" + (parsed?.degradedReason?.code ?: "requestFailed"))
}

/** 整理 (organize): unorganised read sentences, 20 a request, become words and grammar points, checked against the sentence before they are kept. */
class OrganizeTaskHandler(
    private val dao: LearningAIDao,
    private val ai: StructuredAIPort,
    private val settings: LearningAISettingsSource,
    private val lexicon: LearningLexicon,
    /** Called when new grammar points are waiting for a level (the host queues 分级). */
    private val needsGrading: suspend (com.jerreader.shared.ai.AITrigger) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val bookExists: suspend (String) -> Boolean = { true }
) {
    /** Payload: `{"bookId":..?, "beforeMs":..?, "maxBatches":..?}`; all optional. */
    suspend fun handle(task: AITask): LearningTaskOutcome {
        val current = settings.current()
        fun permitted() = settings.current().let {
            task.trigger == com.jerreader.shared.ai.AITrigger.Manual || (it.sentencesConsent && it.savesHistory &&
                it.proactivity != com.jerreader.shared.ai.LearningProactivity.Quiet && !it.queuePaused)
        }
        if (!permitted()) return LearningTaskOutcome.failedForGood("noConsent")
        val payload = runCatching { JSONObject(task.payload) }.getOrDefault(JSONObject())
        val bookId = payload.optString("bookId").takeIf { it.isNotEmpty() }
        val before = payload.optLong("beforeMs", Long.MAX_VALUE)
        val maxBatches = payload.optInt("maxBatches", DEFAULT_MAX_BATCHES).coerceIn(1, 20)
        val selected = payload.optJSONArray("confirmed")?.let { keys ->
            (0 until keys.length()).map { keys.getString(it) }.distinct()
        }
        if (selected != null && selected.isEmpty()) return LearningTaskOutcome.failedForGood("materialsChanged")
        var batches = 0
        var sent = 0
        var grammarWaiting = false
        while (batches < maxBatches) {
            if (bookId != null && !bookExists(bookId)) return LearningTaskOutcome.failedForGood("materialsChanged")
            val rows = if (selected == null) dao.unorganizedSentences(bookId, before, OrganizePrompt.SENTENCES_PER_REQUEST)
            else {
                val keys = selected.drop(batches * OrganizePrompt.SENTENCES_PER_REQUEST).take(OrganizePrompt.SENTENCES_PER_REQUEST)
                if (keys.isEmpty()) break
                val matches = dao.sentencesByKeys(keys).associateBy { it.sentenceKey }
                keys.map { key ->
                    matches[key]?.takeIf {
                        it.organizedAtEpochMillis == null && it.origin != "page" && it.providerIdentifier != "demo" &&
                            it.firstReadAtEpochMillis < before && (bookId == null || it.bookId == bookId)
                    } ?: return LearningTaskOutcome.failedForGood("materialsChanged")
                }
            }
            if (rows.isEmpty()) break
            val askable = rows.filter { it.sourceText.length <= OrganizePrompt.MAX_SENTENCE_CHARS && it.sourceText.any(Char::isLetter) }
            val skipped = rows.filter { it !in askable }.map { it.sentenceKey }
            if (selected != null && skipped.isNotEmpty()) return LearningTaskOutcome.failedForGood("materialsChanged")
            if (skipped.isNotEmpty()) dao.markSentencesOrganized(skipped, clock())
            if (askable.isEmpty()) continue
            if (!permitted()) return LearningTaskOutcome.failedForGood("noConsent")
            val texts = askable.map { it.sourceText }
            val response = ai.run(
                StructuredAIRequest(
                    feature = AIFeature.ORGANIZE, system = OrganizePrompt.SYSTEM, user = OrganizePrompt.user(texts),
                    validator = OrganizeValidator(texts), trigger = task.trigger, maxOutputTokens = OrganizePrompt.MAX_OUTPUT_TOKENS
                )
            )
            response.failureOutcome()?.let { failed ->
                // The limit reached part way: what was done stays done, the rest waits for the next run.
                if (failed.error == "dailyLimit" && sent > 0) return finish(grammarWaiting, task) else return failed
            }
            if (!permitted() || (selected != null && dao.task(task.id)?.state == "cancelled"))
                return LearningTaskOutcome.failedForGood("noConsent")
            val now = clock()
            for (item in response.result!!.items.orEmpty()) {
                if (store(item, askable[item.sentence], current.proactivity, now)) grammarWaiting = grammarWaiting || item.kind == "grammar"
            }
            dao.markSentencesOrganized(askable.map { it.sentenceKey }, now)
            batches++
            sent++
        }
        return finish(grammarWaiting, task)
    }

    private suspend fun finish(grammarWaiting: Boolean, task: AITask): LearningTaskOutcome {
        if (grammarWaiting && task.trigger == com.jerreader.shared.ai.AITrigger.Automatic) needsGrading(task.trigger)
        return LearningTaskOutcome.Success
    }

    /** Saves one item and its source; true when it is a grammar point still without a level. */
    private suspend fun store(
        item: com.jerreader.shared.ai.OrganizeItem,
        sentence: com.jerreader.android.data.ReadSentenceEntity,
        proactivity: com.jerreader.shared.ai.LearningProactivity,
        now: Long
    ): Boolean {
        val language = sentence.sourceLanguage
        val key = LearningItemKeys.itemKey(item.kind, language, item.canonical)
        val existing = dao.itemByKey(key)
        if (existing?.status == "dismissed") return false
        var needsLevel = false
        val row = existing ?: run {
            val canonical = LearningItemKeys.canonical(language, item.canonical)
            val info = if (item.kind == "word") lexicon.wordInfo(language, canonical) else WordDictionaryInfo(false, null)
            val cached = if (item.kind == "grammar") dao.grammarLevel(LearningItemKeys.grammarKey(language, canonical)) else null
            val level = info.level ?: cached?.level
            val source = when { info.level != null -> "list"; cached != null -> cached.source; else -> null }
            needsLevel = item.kind == "grammar" && cached == null && language == "ja"
            LearningItemEntity(
                id = newId(), itemKey = key, kind = item.kind, language = language, canonical = canonical, surface = item.fragment,
                reading = item.reading, meaning = item.meaning, level = level, levelSource = source,
                dictConfirmed = info.confirmed, isHomograph = item.homograph,
                status = LearningProactivityRules.newItemStatus(proactivity), lookupKey = null, grammarNoteIdsJson = null,
                sourceCount = 0, createdAtEpochMillis = now, updatedAtEpochMillis = now
            ).also { dao.insertItemIgnoringExisting(it) }
        }
        val added = dao.insertItemSourceIgnoringExisting(
            LearningItemSourceEntity(newId(), row.itemKey, sentence.sentenceKey, item.fragment, item.meaning, now)
        )
        if (added >= 0L) dao.updateItem(row.copy(sourceCount = row.sourceCount + 1, updatedAtEpochMillis = now))
        return needsLevel
    }

    companion object { const val DEFAULT_MAX_BATCHES = 5 }
}

/** 分级 (grading): grammar points without a level get an AI estimate, each point once; a point the reader set (`user`) is never touched. */
class GradingTaskHandler(
    private val dao: LearningAIDao,
    private val ai: StructuredAIPort,
    private val clock: () -> Long = System::currentTimeMillis
) {
    suspend fun handle(task: AITask): LearningTaskOutcome {
        // Points whose level is already cached take it from there, without a request.
        val pending = dao.allItems().filter { !it.itemKey.startsWith("demo|") && it.kind == "grammar" && it.language == "ja" && it.level == null && it.status != "dismissed" }
        val toAsk = LinkedHashMap<String, MutableList<LearningItemEntity>>()
        for (item in pending) {
            val key = LearningItemKeys.grammarKey(item.language, item.canonical)
            val cached = dao.grammarLevel(key)
            if (cached != null) dao.updateItem(item.copy(level = cached.level, levelSource = cached.source, updatedAtEpochMillis = clock()))
            else toAsk.getOrPut(key) { mutableListOf() }.add(item)
        }
        val keys = toAsk.keys.toList().take(GradingPrompt.MAX_PER_REQUEST)
        if (keys.isEmpty()) return LearningTaskOutcome.Success
        val labels = keys.map { toAsk.getValue(it).first().canonical }
        val response = ai.run(
            StructuredAIRequest(
                feature = AIFeature.GRADING, system = GradingPrompt.SYSTEM, user = GradingPrompt.user(labels),
                validator = GradingValidator(keys.size), trigger = task.trigger, maxOutputTokens = GradingPrompt.MAX_OUTPUT_TOKENS
            )
        )
        response.failureOutcome()?.let { return it }
        val now = clock()
        for (graded in response.result!!.items.orEmpty()) {
            val key = keys[graded.index]
            dao.upsertGrammarLevel(GrammarLevelCacheEntity(key, graded.level, "ai", null, now))
            toAsk.getValue(key).forEach { dao.updateItem(it.copy(level = graded.level, levelSource = "ai", updatedAtEpochMillis = now)) }
        }
        return LearningTaskOutcome.Success
    }
}

/** 备题 (quiz_prepare): picks accepted words and grammar points, one question each, and asks the model for the parts a local rule cannot make. */
class QuizPrepareTaskHandler(
    private val dao: LearningAIDao,
    private val ai: StructuredAIPort,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: kotlin.random.Random = kotlin.random.Random.Default,
    private val sourceRows: suspend (com.jerreader.shared.ai.QuizScope, Long, Boolean) -> List<QuizSeed>,
    private val database: com.jerreader.android.data.JerreaderDatabase? = null
) {
    /** Payload: `{"count":10, "prepared":true, "scope":{source,bookId,kinds,levels,states}}` (no scope: today's recommendation). */
    suspend fun handle(task: AITask): LearningTaskOutcome {
        val payload = runCatching { JSONObject(task.payload) }.getOrDefault(JSONObject())
        val count = payload.optInt("count", DEFAULT_COUNT).coerceIn(MIN_QUESTIONS, 30)
        val prepared = payload.optBoolean("prepared", true)
        val scope = QuizScopeJson.parse(payload)?.takeIf { !it.isRecommendation }
        val seeds = sourceRows(scope ?: com.jerreader.shared.ai.QuizScope(), clock(), task.trigger == com.jerreader.shared.ai.AITrigger.Automatic)
        val materials = QuizAuthor.plan(seeds, count, scope?.questionType)
        if (payload.has("digest") && payload.optString("digest") != quizDigest(materials))
            return LearningTaskOutcome.failedForGood("materialsChanged")
        if (materials.isEmpty()) return LearningTaskOutcome.failedForGood("notEnoughMaterial")
        val legacy = scope?.questionType in QuizAuthor.legacy
        val candidates = mutableListOf<QuizDraft>()
        for (batch in materials.chunked(20)) {
            if (dao.task(task.id)?.state == "cancelled") return LearningTaskOutcome.failedForGood("cancelled")
            val rows = batch.mapIndexed { index, m -> m.copy(index = index) }
            val response = ai.run(
                StructuredAIRequest(
                    feature = AIFeature.QUIZ, trigger = task.trigger,
                    system = if (legacy) QuizPrompt.SYSTEM else QuizAuthor.system(rows),
                    user = if (legacy) QuizPrompt.user(rows) else QuizAuthor.user(rows),
                    validator = if (legacy) QuizValidator(rows, random) else AuthoredQuizValidator(rows, random),
                    maxOutputTokens = if (legacy) QuizPrompt.MAX_OUTPUT_TOKENS else 4096
                )
            )
            val failure = response.failureOutcome()
            if (failure != null) {
                if (candidates.isEmpty()) return failure
                break
            }
            candidates += response.result?.items.orEmpty()
        }
        val checked = if (!legacy && candidates.isNotEmpty()) {
            if (dao.task(task.id)?.state == "cancelled") return LearningTaskOutcome.failedForGood("cancelled")
            val audit = QuizAudit(candidates)
            val reply = ai.run(StructuredAIRequest(feature = AIFeature.QUIZ, trigger = task.trigger,
                system = QuizAuthorPrompt.AUDIT, user = audit.user, validator = audit, maxOutputTokens = 1600))
            reply.result?.takeIf { it.outcome == StructuredOutcome.Parsed }?.items ?: candidates
        } else candidates
        val removed = dao.removedQuestionHashes().toSet()
        val drafts = checked.distinctBy { it.questionHash }.filter { it.questionHash !in removed }.take(count)
        if (drafts.isEmpty()) return LearningTaskOutcome.failedForGood("noQuestions")
        val now = clock()
        val setId = newId()
        suspend fun commit() {
            check(dao.task(task.id)?.state != "cancelled") { "cancelled" }
            check(dao.insertQuizSetsIgnoringExisting(
                listOf(
                    QuizSetEntity(
                        id = setId, createdAtEpochMillis = now, scopeJson = scopeJson(count, scope),
                        status = "ready", questionCount = drafts.size, prepared = prepared, providerId = null, model = null, finishedAtEpochMillis = null
                    )
                )
            ).single() >= 0L)
            check(dao.insertQuizQuestionsIgnoringExisting(
                drafts.mapIndexed { position, draft ->
                    QuizQuestionEntity(
                        id = newId(), setId = setId, position = position, type = draft.material.type, itemKey = draft.material.itemKey,
                        sentenceKey = draft.material.sentenceKey, payloadJson = draft.payloadJson, questionHash = draft.questionHash,
                        status = "pending", createdAtEpochMillis = now
                    )
                }
            ).all { it >= 0L })
            database?.sessionDao()?.save(com.jerreader.android.data.LearningLink("quiz:" + task.id, setId))
        }
        if (database != null) database.withTransaction { commit() } else commit()
        return LearningTaskOutcome.Success
    }

    /** The scope as stored on the set: the scope's keys plus the count (an old row had `count` and `source:auto`). */
    private fun scopeJson(count: Int, scope: com.jerreader.shared.ai.QuizScope?): String =
        (scope?.let(QuizScopeJson::toJson) ?: JSONObject().put("source", "auto")).put("count", count).toString()

    companion object { const val DEFAULT_COUNT = 10; const val MIN_QUESTIONS = 1 }
}

/** Registers the three kinds on the queue. */
fun registerLearningTasks(queue: LearningTaskQueue, organize: OrganizeTaskHandler, grading: GradingTaskHandler, quiz: QuizPrepareTaskHandler) {
    queue.register(AITaskKind.Organize.id, organize::handle)
    queue.register(AITaskKind.Grading.id, grading::handle)
    queue.register(AITaskKind.PrepareQuiz.id, quiz::handle)
}

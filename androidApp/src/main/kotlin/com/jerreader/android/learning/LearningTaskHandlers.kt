package com.jerreader.android.learning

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
import com.jerreader.shared.ai.QuizPlanner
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
    private val clock: () -> Long = System::currentTimeMillis
) {
    /** Payload: `{"bookId":..?, "beforeMs":..?, "maxBatches":..?}`; all optional. */
    suspend fun handle(task: AITask): LearningTaskOutcome {
        val current = settings.current()
        if (!current.sentencesConsent) return LearningTaskOutcome.failedForGood("noConsent")
        val payload = runCatching { JSONObject(task.payload) }.getOrDefault(JSONObject())
        val bookId = payload.optString("bookId").takeIf { it.isNotEmpty() }
        val before = payload.optLong("beforeMs", Long.MAX_VALUE)
        val maxBatches = payload.optInt("maxBatches", DEFAULT_MAX_BATCHES).coerceIn(1, 20)
        var batches = 0
        var sent = 0
        var grammarWaiting = false
        while (batches < maxBatches) {
            val rows = dao.unorganizedSentences(bookId, before, OrganizePrompt.SENTENCES_PER_REQUEST)
            if (rows.isEmpty()) break
            val askable = rows.filter { it.sourceText.length <= OrganizePrompt.MAX_SENTENCE_CHARS && it.sourceText.any(Char::isLetter) }
            val skipped = rows.filter { it !in askable }.map { it.sentenceKey }
            if (skipped.isNotEmpty()) dao.markSentencesOrganized(skipped, clock())
            if (askable.isEmpty()) continue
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
        if (grammarWaiting) needsGrading(task.trigger)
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
        val pending = dao.allItems().filter { it.kind == "grammar" && it.language == "ja" && it.level == null && it.status != "dismissed" }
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
    /** The notebook words that are favorites, for the 只看收藏 scope (the host passes the learning records'). */
    private val favoriteLookupKeys: suspend () -> Set<String> = { emptySet() }
) {
    /** Payload: `{"count":10, "prepared":true, "scope":{source,bookId,kinds,levels,states}}` (no scope: today's recommendation). */
    suspend fun handle(task: AITask): LearningTaskOutcome {
        val payload = runCatching { JSONObject(task.payload) }.getOrDefault(JSONObject())
        val count = payload.optInt("count", DEFAULT_COUNT).coerceIn(MIN_QUESTIONS, 30)
        val prepared = payload.optBoolean("prepared", true)
        val scope = QuizScopeJson.parse(payload)?.takeIf { !it.isRecommendation }
        val seeds = seeds(count * 2, scope, clock())
        val materials = QuizPlanner.plan(seeds, count)
        if (materials.size < MIN_QUESTIONS) return LearningTaskOutcome.failedForGood("notEnoughMaterial")
        val response = ai.run(
            StructuredAIRequest(
                feature = AIFeature.QUIZ, system = QuizPrompt.SYSTEM, user = QuizPrompt.user(materials),
                validator = QuizValidator(materials, random), trigger = task.trigger, maxOutputTokens = QuizPrompt.MAX_OUTPUT_TOKENS
            )
        )
        response.failureOutcome()?.let { return it }
        val removed = dao.removedQuestionHashes().toSet()
        val drafts = response.result!!.items.orEmpty().distinctBy { it.questionHash }.filter { it.questionHash !in removed }
        if (drafts.isEmpty()) return LearningTaskOutcome.failed("noQuestions")
        val now = clock()
        val setId = newId()
        dao.insertQuizSetsIgnoringExisting(
            listOf(
                QuizSetEntity(
                    id = setId, createdAtEpochMillis = now, scopeJson = scopeJson(count, scope),
                    status = "ready", questionCount = drafts.size, prepared = prepared, providerId = null, model = null, finishedAtEpochMillis = null
                )
            )
        )
        dao.insertQuizQuestionsIgnoringExisting(
            drafts.mapIndexed { position, draft ->
                QuizQuestionEntity(
                    id = newId(), setId = setId, position = position, type = draft.material.type, itemKey = draft.material.itemKey,
                    sentenceKey = draft.material.sentenceKey, payloadJson = draft.payloadJson, questionHash = draft.questionHash,
                    status = "pending", createdAtEpochMillis = now
                )
            }
        )
        return LearningTaskOutcome.Success
    }

    /** The scope as stored on the set: the scope's keys plus the count (an old row had `count` and `source:auto`). */
    private fun scopeJson(count: Int, scope: com.jerreader.shared.ai.QuizScope?): String =
        (scope?.let(QuizScopeJson::toJson) ?: JSONObject().put("source", "auto")).put("count", count).toString()

    private suspend fun seeds(limit: Int, scope: com.jerreader.shared.ai.QuizScope?, now: Long): List<QuizSeed> {
        val favorites = if (scope?.source == com.jerreader.shared.ai.QuizScope.SOURCE_FAVORITES) favoriteLookupKeys() else emptySet()
        val out = ArrayList<QuizSeed>()
        for (item in dao.itemsByStatus("accepted")) {
            if (out.size >= limit) break
            val sources = dao.sourcesOf(item.itemKey)
            if (sources.isEmpty()) continue
            val byKey = dao.sentencesByKeys(sources.map { it.sentenceKey }).associateBy { it.sentenceKey }
            val sentences = sources.mapNotNull { src -> byKey[src.sentenceKey]?.let { src.sentenceKey to it.sourceText } }
            if (sentences.isEmpty()) continue
            if (scope != null) {
                val fsrsKey = if (item.kind == "word") item.lookupKey?.let { FsrsRows.key(FsrsRows.WORD, it) } else FsrsRows.key(QuizRepository.GRAMMAR_KIND, item.itemKey)
                val fsrs = fsrsKey?.let { dao.fsrsState(it) }
                val facts = com.jerreader.shared.ai.QuizScope.Facts(
                    kind = item.kind, level = item.level, bookIds = byKey.values.mapNotNull { it.bookId }.toSet(),
                    lastSeenMs = byKey.values.maxOfOrNull { it.lastReadAtEpochMillis } ?: item.updatedAtEpochMillis,
                    isFavorite = if (item.kind == "word") item.lookupKey in favorites else true,
                    state = fsrs?.state ?: "new", dueAtMs = fsrs?.dueAtEpochMillis
                )
                if (!scope.admits(facts, now)) continue
            }
            out.add(QuizSeed(item.itemKey, item.kind, item.language, sources.first().fragment, item.reading, item.meaning, sentences))
        }
        return out
    }

    companion object { const val DEFAULT_COUNT = 10; const val MIN_QUESTIONS = 3 }
}

/** Registers the three kinds on the queue. */
fun registerLearningTasks(queue: LearningTaskQueue, organize: OrganizeTaskHandler, grading: GradingTaskHandler, quiz: QuizPrepareTaskHandler) {
    queue.register(AITaskKind.Organize.id, organize::handle)
    queue.register(AITaskKind.Grading.id, grading::handle)
    queue.register(AITaskKind.PrepareQuiz.id, quiz::handle)
}

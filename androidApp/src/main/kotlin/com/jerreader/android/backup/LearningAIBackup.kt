package com.jerreader.android.backup

import com.jerreader.android.data.FsrsStateEntity
import com.jerreader.android.data.GrammarLevelCacheEntity
import com.jerreader.android.data.LearningAIDao
import com.jerreader.android.data.LearningItemEntity
import com.jerreader.android.data.LearningItemSourceEntity
import com.jerreader.android.data.QuizAnswerEntity
import com.jerreader.android.data.QuizQuestionEntity
import com.jerreader.android.data.QuizSetEntity
import com.jerreader.android.data.ReadSentenceEntity
import com.jerreader.shared.learning.ReadSentenceRules
import org.json.JSONArray
import org.json.JSONObject

/**
 * The learning-AI tables in a backup (2.10.0 R3 地基, notes/R3-schema.md 第 12 节): eight optional arrays in the
 * learning scope, named as on iOS, each element keyed by the column names with times in milliseconds. A backup
 * made before this version has none of them and restores as empty. Restoring merges by the unique keys: what is
 * here is never overwritten or deleted, `seenCount` takes the larger, the first time the earlier and the last
 * time the later. The task queue is temporary and not part of a backup.
 */
object LearningAIBackup {
    const val READ_SENTENCES = "readSentences"
    const val LEARNING_ITEMS = "learningItems"
    const val LEARNING_ITEM_SOURCES = "learningItemSources"
    const val GRAMMAR_LEVELS = "grammarLevels"
    const val QUIZ_SETS = "quizSets"
    const val QUIZ_QUESTIONS = "quizQuestions"
    const val QUIZ_ANSWERS = "quizAnswers"
    const val FSRS_STATES = "fsrsStates"

    val ARRAY_KEYS = listOf(
        READ_SENTENCES, LEARNING_ITEMS, LEARNING_ITEM_SOURCES, GRAMMAR_LEVELS,
        QUIZ_SETS, QUIZ_QUESTIONS, QUIZ_ANSWERS, FSRS_STATES
    )

    /** What a restore put in, for the result. */
    data class Restored(val sentences: Int = 0, val items: Int = 0, val others: Int = 0)

    /** Adds the eight arrays to the learning payload [target]. */
    suspend fun putInto(target: JSONObject, dao: LearningAIDao): JSONObject = target
        .put(READ_SENTENCES, JSONArray(dao.allSentences().map(::sentenceJson)))
        .put(LEARNING_ITEMS, JSONArray(dao.allItems().map(::itemJson)))
        .put(LEARNING_ITEM_SOURCES, JSONArray(dao.allItemSources().map(::sourceJson)))
        .put(GRAMMAR_LEVELS, JSONArray(dao.allGrammarLevels().map(::grammarLevelJson)))
        .put(QUIZ_SETS, JSONArray(dao.allQuizSets().map(::quizSetJson)))
        .put(QUIZ_QUESTIONS, JSONArray(dao.allQuizQuestions().map(::questionJson)))
        .put(QUIZ_ANSWERS, JSONArray(dao.allQuizAnswers().map(::answerJson)))
        .put(FSRS_STATES, JSONArray(dao.allFsrsStates().map(::fsrsJson)))

    /**
     * Merges the arrays of [payload] into the tables. [mapBook] is the id a book of the archive has here (a copy
     * of the same file keeps its own id); a sentence's key is worked out again for it, and the rows that name the
     * old key (item sources, questions) follow. A row that cannot be read is skipped.
     */
    suspend fun restore(payload: JSONObject, dao: LearningAIDao, mapBook: (String?) -> String?): Restored {
        // Sentences first: their keys may change with the book id.
        val keyMap = HashMap<String, String>()
        var sentences = 0
        for (row in payload.objects(READ_SENTENCES).mapNotNull { runCatching { sentence(it) }.getOrNull() }) {
            val bookId = mapBook(row.bookId)
            val precise = com.jerreader.android.learning.locatedSentenceKey(bookId, row.pageIndex, row.sourceText, row.sourceLanguage, row.targetLanguage, row.locatorJson, row.regionJson)
            val legacy = ReadSentenceRules.key(bookId, row.pageIndex, row.sourceText)
            val oldArchive = row.sentenceKey == ReadSentenceRules.key(row.bookId, row.pageIndex, row.sourceText)
            // Older backups named the same sentence without its location. Preserve its links
            // where possible, but never merge a second chapter/region into that row.
            val local = if (precise == legacy) null else dao.sentenceByKey(legacy)
            val key = when {
                precise == legacy || dao.sentenceByKey(precise) != null -> precise
                local != null -> if (local.sourceLanguage == row.sourceLanguage && local.targetLanguage == row.targetLanguage &&
                    local.locatorJson == row.locatorJson && local.regionJson == row.regionJson) legacy else precise
                oldArchive -> legacy
                else -> precise
            }
            keyMap[row.sentenceKey] = key
            val incoming = row.copy(bookId = bookId, sentenceKey = key)
            if (dao.insertSentenceIgnoringExisting(incoming) >= 0L) {
                sentences++
            } else {
                dao.sentenceByKey(key)?.let { here ->
                    dao.updateSentences(listOf(merged(here, incoming)))
                }
            }
        }
        fun mappedSentence(key: String) = keyMap[key] ?: key
        val items = dao.insertItemsIgnoringExisting(
            payload.objects(LEARNING_ITEMS).mapNotNull { runCatching { item(it) }.getOrNull() }
        ).count { it >= 0L }
        var others = 0
        others += dao.insertItemSourcesIgnoringExisting(
            payload.objects(LEARNING_ITEM_SOURCES).mapNotNull { runCatching { source(it) }.getOrNull() }
                .map { it.copy(sentenceKey = mappedSentence(it.sentenceKey)) }
        ).count { it >= 0L }
        others += dao.insertGrammarLevelsIgnoringExisting(
            payload.objects(GRAMMAR_LEVELS).mapNotNull { runCatching { grammarLevel(it) }.getOrNull() }
        ).count { it >= 0L }
        others += dao.insertQuizSetsIgnoringExisting(
            payload.objects(QUIZ_SETS).mapNotNull { runCatching { quizSet(it) }.getOrNull() }
        ).count { it >= 0L }
        others += dao.insertQuizQuestionsIgnoringExisting(
            payload.objects(QUIZ_QUESTIONS).mapNotNull { runCatching { question(it) }.getOrNull() }
                .map { q -> q.copy(sentenceKey = q.sentenceKey?.let(::mappedSentence)) }
        ).count { it >= 0L }
        others += dao.insertQuizAnswersIgnoringExisting(
            payload.objects(QUIZ_ANSWERS).mapNotNull { runCatching { answer(it) }.getOrNull() }
        ).count { it >= 0L }
        others += dao.insertFsrsStatesIgnoringExisting(
            payload.objects(FSRS_STATES).mapNotNull { runCatching { fsrs(it) }.getOrNull() }.map { row ->
                if (row.itemKind != "direct") row else {
                    val key = mappedSentence(row.itemKey)
                    row.copy(stateKey = "direct|$key", itemKey = key)
                }
            }
        ).count { it >= 0L }
        return Restored(sentences, items, others)
    }

    /** The row kept for a sentence that is here already and in the archive: the larger count, the widest times. */
    internal fun merged(here: ReadSentenceEntity, incoming: ReadSentenceEntity): ReadSentenceEntity = here.copy(
        seenCount = maxOf(here.seenCount, incoming.seenCount),
        firstReadAtEpochMillis = minOf(here.firstReadAtEpochMillis, incoming.firstReadAtEpochMillis),
        lastReadAtEpochMillis = maxOf(here.lastReadAtEpochMillis, incoming.lastReadAtEpochMillis)
    )

    private fun JSONObject.objects(name: String): List<JSONObject> {
        val array = optJSONArray(name) ?: return emptyList()
        return (0 until array.length()).mapNotNull(array::optJSONObject)
    }

    private fun JSONObject.str(name: String): String? = if (isNull(name) || !has(name)) null else optString(name)
    private fun JSONObject.lng(name: String): Long? = if (isNull(name) || !has(name)) null else optLong(name)
    private fun JSONObject.int(name: String): Int? = if (isNull(name) || !has(name)) null else optInt(name)
    private fun JSONObject.dbl(name: String): Double? = if (isNull(name) || !has(name)) null else optDouble(name)

    private fun JSONObject.putOpt0(name: String, value: Any?): JSONObject = put(name, value ?: JSONObject.NULL)

    // read_sentences

    internal fun sentenceJson(r: ReadSentenceEntity): JSONObject = JSONObject()
        .put("id", r.id).put("sentenceKey", r.sentenceKey).putOpt0("bookId", r.bookId).putOpt0("bookTitle", r.bookTitle)
        .put("sourceKind", r.sourceKind).put("origin", r.origin).put("sourceText", r.sourceText)
        .put("translatedText", r.translatedText).put("sourceLanguage", r.sourceLanguage)
        .put("targetLanguage", r.targetLanguage).put("providerIdentifier", r.providerIdentifier)
        .putOpt0("locatorJson", r.locatorJson).putOpt0("pageIndex", r.pageIndex).putOpt0("regionJson", r.regionJson)
        .putOpt0("cropFileName", r.cropFileName).put("firstReadAtEpochMillis", r.firstReadAtEpochMillis)
        .put("lastReadAtEpochMillis", r.lastReadAtEpochMillis).put("seenCount", r.seenCount)
        .put("unknownOrigin", r.unknownOrigin).putOpt0("organizedAtEpochMillis", r.organizedAtEpochMillis)

    internal fun sentence(j: JSONObject) = ReadSentenceEntity(
        id = j.getString("id"), sentenceKey = j.getString("sentenceKey"), bookId = j.str("bookId"), bookTitle = j.str("bookTitle"),
        sourceKind = j.optString("sourceKind", "book"), origin = j.optString("origin", "card"),
        sourceText = j.getString("sourceText"), translatedText = j.optString("translatedText", ""),
        sourceLanguage = j.optString("sourceLanguage", ""), targetLanguage = j.optString("targetLanguage", ""),
        providerIdentifier = j.optString("providerIdentifier", ""), locatorJson = j.str("locatorJson"),
        pageIndex = j.int("pageIndex"), regionJson = j.str("regionJson"), cropFileName = j.str("cropFileName"),
        firstReadAtEpochMillis = j.optLong("firstReadAtEpochMillis", 0L), lastReadAtEpochMillis = j.optLong("lastReadAtEpochMillis", 0L),
        seenCount = j.optInt("seenCount", 1), unknownOrigin = j.optBoolean("unknownOrigin", false),
        organizedAtEpochMillis = j.lng("organizedAtEpochMillis")
    )

    // learning_items

    internal fun itemJson(r: LearningItemEntity): JSONObject = JSONObject()
        .put("id", r.id).put("itemKey", r.itemKey).put("kind", r.kind).put("language", r.language)
        .put("canonical", r.canonical).put("surface", r.surface).putOpt0("reading", r.reading).put("meaning", r.meaning)
        .putOpt0("level", r.level).putOpt0("levelSource", r.levelSource).put("dictConfirmed", r.dictConfirmed)
        .put("isHomograph", r.isHomograph).put("status", r.status).putOpt0("lookupKey", r.lookupKey)
        .putOpt0("grammarNoteIdsJson", r.grammarNoteIdsJson).put("sourceCount", r.sourceCount)
        .put("createdAtEpochMillis", r.createdAtEpochMillis).put("updatedAtEpochMillis", r.updatedAtEpochMillis)

    internal fun item(j: JSONObject) = LearningItemEntity(
        id = j.getString("id"), itemKey = j.getString("itemKey"), kind = j.getString("kind"), language = j.optString("language", ""),
        canonical = j.optString("canonical", ""), surface = j.optString("surface", ""), reading = j.str("reading"),
        meaning = j.optString("meaning", ""), level = j.str("level"), levelSource = j.str("levelSource"),
        dictConfirmed = j.optBoolean("dictConfirmed", false), isHomograph = j.optBoolean("isHomograph", false),
        status = j.optString("status", "suggested"), lookupKey = j.str("lookupKey"), grammarNoteIdsJson = j.str("grammarNoteIdsJson"),
        sourceCount = j.optInt("sourceCount", 0), createdAtEpochMillis = j.optLong("createdAtEpochMillis", 0L),
        updatedAtEpochMillis = j.optLong("updatedAtEpochMillis", 0L)
    )

    // learning_item_sources

    internal fun sourceJson(r: LearningItemSourceEntity): JSONObject = JSONObject()
        .put("id", r.id).put("itemKey", r.itemKey).put("sentenceKey", r.sentenceKey).put("fragment", r.fragment)
        .put("senseNote", r.senseNote).put("createdAtEpochMillis", r.createdAtEpochMillis)

    internal fun source(j: JSONObject) = LearningItemSourceEntity(
        id = j.getString("id"), itemKey = j.getString("itemKey"), sentenceKey = j.getString("sentenceKey"),
        fragment = j.optString("fragment", ""), senseNote = j.optString("senseNote", ""),
        createdAtEpochMillis = j.optLong("createdAtEpochMillis", 0L)
    )

    // grammar_level_cache

    internal fun grammarLevelJson(r: GrammarLevelCacheEntity): JSONObject = JSONObject()
        .put("grammarKey", r.grammarKey).put("level", r.level).put("source", r.source).putOpt0("model", r.model)
        .put("estimatedAtEpochMillis", r.estimatedAtEpochMillis)

    internal fun grammarLevel(j: JSONObject) = GrammarLevelCacheEntity(
        grammarKey = j.getString("grammarKey"), level = j.getString("level"), source = j.optString("source", "ai"),
        model = j.str("model"), estimatedAtEpochMillis = j.optLong("estimatedAtEpochMillis", 0L)
    )

    // quiz_sets / quiz_questions / quiz_answers

    internal fun quizSetJson(r: QuizSetEntity): JSONObject = JSONObject()
        .put("id", r.id).put("createdAtEpochMillis", r.createdAtEpochMillis).put("scopeJson", r.scopeJson)
        .put("status", r.status).put("questionCount", r.questionCount).put("prepared", r.prepared)
        .putOpt0("providerId", r.providerId).putOpt0("model", r.model).putOpt0("finishedAtEpochMillis", r.finishedAtEpochMillis)

    internal fun quizSet(j: JSONObject) = QuizSetEntity(
        id = j.getString("id"), createdAtEpochMillis = j.optLong("createdAtEpochMillis", 0L), scopeJson = j.optString("scopeJson", "{}"),
        status = j.optString("status", "done"), questionCount = j.optInt("questionCount", 0), prepared = j.optBoolean("prepared", false),
        providerId = j.str("providerId"), model = j.str("model"), finishedAtEpochMillis = j.lng("finishedAtEpochMillis")
    )

    internal fun questionJson(r: QuizQuestionEntity): JSONObject = JSONObject()
        .put("id", r.id).put("setId", r.setId).put("position", r.position).put("type", r.type)
        .putOpt0("itemKey", r.itemKey).putOpt0("sentenceKey", r.sentenceKey).put("payloadJson", r.payloadJson)
        .put("questionHash", r.questionHash).put("status", r.status).put("createdAtEpochMillis", r.createdAtEpochMillis)

    internal fun question(j: JSONObject) = QuizQuestionEntity(
        id = j.getString("id"), setId = j.getString("setId"), position = j.optInt("position", 0), type = j.getString("type"),
        itemKey = j.str("itemKey"), sentenceKey = j.str("sentenceKey"), payloadJson = j.optString("payloadJson", "{}"),
        questionHash = j.optString("questionHash", ""), status = j.optString("status", "pending"),
        createdAtEpochMillis = j.optLong("createdAtEpochMillis", 0L)
    )

    internal fun answerJson(r: QuizAnswerEntity): JSONObject = JSONObject()
        .put("id", r.id).put("questionId", r.questionId).put("setId", r.setId).put("answeredAtEpochMillis", r.answeredAtEpochMillis)
        .put("correct", r.correct).put("usedHint", r.usedHint).put("grade", r.grade).putOpt0("chosenJson", r.chosenJson)
        .putOpt0("elapsedMs", r.elapsedMs).putOpt0("explanationText", r.explanationText).putOpt0("explanationNote", r.explanationNote)

    internal fun answer(j: JSONObject) = QuizAnswerEntity(
        id = j.getString("id"), questionId = j.getString("questionId"), setId = j.getString("setId"),
        answeredAtEpochMillis = j.optLong("answeredAtEpochMillis", 0L), correct = j.optBoolean("correct", false),
        usedHint = j.optBoolean("usedHint", false), grade = j.optString("grade", "unknown"), chosenJson = j.str("chosenJson"),
        elapsedMs = j.int("elapsedMs"), explanationText = j.str("explanationText"), explanationNote = j.str("explanationNote")
    )

    // fsrs_states

    internal fun fsrsJson(r: FsrsStateEntity): JSONObject = JSONObject()
        .put("stateKey", r.stateKey).put("itemKind", r.itemKind).put("itemKey", r.itemKey).put("state", r.state)
        .putOpt0("step", r.step).putOpt0("stability", r.stability).putOpt0("difficulty", r.difficulty)
        .put("dueAtEpochMillis", r.dueAtEpochMillis).putOpt0("lastReviewAtEpochMillis", r.lastReviewAtEpochMillis)
        .put("reps", r.reps).put("lapses", r.lapses).put("migratedFromLegacy", r.migratedFromLegacy)
        .put("updatedAtEpochMillis", r.updatedAtEpochMillis)

    internal fun fsrs(j: JSONObject) = FsrsStateEntity(
        stateKey = j.getString("stateKey"), itemKind = j.getString("itemKind"), itemKey = j.getString("itemKey"),
        state = j.optString("state", "learning"), step = j.int("step"), stability = j.dbl("stability"), difficulty = j.dbl("difficulty"),
        dueAtEpochMillis = j.optLong("dueAtEpochMillis", 0L), lastReviewAtEpochMillis = j.lng("lastReviewAtEpochMillis"),
        reps = j.optInt("reps", 0), lapses = j.optInt("lapses", 0), migratedFromLegacy = j.optBoolean("migratedFromLegacy", false),
        updatedAtEpochMillis = j.optLong("updatedAtEpochMillis", 0L)
    )
}

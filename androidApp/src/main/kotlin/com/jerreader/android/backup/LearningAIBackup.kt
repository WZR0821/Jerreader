package com.jerreader.android.backup

import com.jerreader.shared.ai.QuizTextGate
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.LearningLink
import com.jerreader.android.data.PersonalCardNote
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.android.learning.WordReviewCodec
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

    /**
     * Called inside the archive transaction. Keep stable favorite identities (and thereby notes,
     * answer references and FSRS keys). Encounter and sentence keys, by contrast, include a book id.
     */
    suspend fun reconnectBooks(db: JerreaderDatabase, moved: Map<String, String>) {
        val dao = db.learningDao()
        val ai = db.learningAiDao()
        val links = db.sessionDao()
        fun map(id: String?) = moved[id] ?: id
        fun review(raw: String?) = WordReviewCodec.restored(null, raw, ::map).first
        for (word in dao.allWords()) {
            val next = word.copy(sourceBookId = map(word.sourceBookId), reviewJson = review(word.reviewJson))
            if (next != word) dao.upsertWord(next)
        }
        for (favorite in dao.allTranslationFavorites()) {
            val next = favorite.copy(bookId = map(favorite.bookId), reviewJson = review(favorite.reviewJson))
            if (next != favorite) dao.upsertTranslationFavorite(next)
        }
        for ((old, target) in moved) {
            links.moveGrammarBook(old, target)
            for (place in dao.encountersOfBook(old)) {
                val key = com.jerreader.shared.learning.WordEncounterRules.key(place.lookupKey, target, place.pageIndex, place.sentence)
                if (dao.encounterByKey(key) == null) dao.upsertEncounter(place.copy(bookId = target, encounterKey = key))
            }
        }
        for (line in ai.allSentences()) {
            val target = moved[line.bookId] ?: continue
            val old = line.sentenceKey
            val key = if (old == ReadSentenceRules.key(line.bookId, line.pageIndex, line.sourceText))
                ReadSentenceRules.key(target, line.pageIndex, line.sourceText)
            else com.jerreader.android.learning.locatedSentenceKey(target, line.pageIndex, line.sourceText,
                line.sourceLanguage, line.targetLanguage, line.locatorJson, line.regionJson)
            if (ai.sentenceByKey(key) != null) continue
            ai.updateSentences(listOf(line.copy(bookId = target, sentenceKey = key)))
            links.moveItemSentence(old, key)
            links.moveQuizSentence(old, key)
            links.moveDirectSentence(old, key)
            links.moveLinkedSentence(old, key)
            links.value("legacy:$old")?.let {
                links.save(LearningLink("legacy:$key", it))
                links.remove("legacy:$old")
            }
        }
        for (link in links.scheduleLinks()) {
            if (link.key.startsWith("pausedWord:") || link.key.startsWith("paused:")) {
                val value = review(link.value)
                if (value != null && value != link.value) links.save(link.copy(value = value))
            } else if (link.key.startsWith("resume:")) {
                val id = link.key.removePrefix("resume:").substringBefore(':')
                val target = moved[id] ?: continue
                val key = "resume:$target:" + link.key.substringAfterLast(':')
                if (links.reserve(link.copy(key = key)) >= 0) links.remove(link.key)
            }
        }
    }

    suspend fun putInto(target: JSONObject, dao: LearningAIDao, database: JerreaderDatabase? = null): JSONObject {
        val sets = dao.allQuizSets()
        val demo = sets.filter { it.scopeJson == com.jerreader.android.learning.DemoLearningSeed.DEMO_SCOPE_JSON }
            .mapTo(hashSetOf()) { it.id }
        val sentences = dao.allSentences()
        val excluded = sentences.filter { it.providerIdentifier == "demo" && it.bookId == null }
            .mapTo(hashSetOf()) { it.sentenceKey }
        if (database != null) {
            val notes = database.sessionDao().cardNotes().mapNotNull { PersonalCardNote.read(it)?.json() }
            if (notes.isNotEmpty()) target.put("cardNotes", JSONArray(notes))
            val links = database.sessionDao().scheduleLinks().associate { it.key to it.value }
            val included = sentences.mapTo(hashSetOf()) { it.sentenceKey } - excluded
            val rows = JSONArray()
            val liveWords = if (links.keys.any { it.startsWith("pausedWord:") })
                database.learningDao().allWords().mapTo(hashSetOf()) { it.lookupKey } else emptySet()
            for ((key, card) in links) {
                if (key.startsWith("pausedWord:")) {
                    val word = key.removePrefix("pausedWord:")
                    if (word.isNotEmpty() && !word.startsWith("demo|") && word !in liveWords) {
                        rows.put(JSONObject().put("card", word).put("word", true).put("pausedReview", card))
                    }
                    continue
                }
                if (key.startsWith("legacy:") && key.removePrefix("legacy:") in included) {
                    rows.put(JSONObject().put("card", card).put("independentSource", key.removePrefix("legacy:")))
                } else if (key.startsWith("resume:")) {
                    val paused = links["paused:$card"] ?: continue
                    val alias = key.removePrefix("resume:")
                    rows.put(JSONObject().put("card", card).put("pausedReview", paused)
                        .put("bookId", alias.substringBeforeLast(":"))
                        .put("fingerprint", alias.substringAfterLast(":"))
                        .putOpt0("returning", links["returning:$card"]))
                }
            }
            if (rows.length() > 0) target.put("scheduleLinks", rows)
        }
        return target
            .put(READ_SENTENCES, JSONArray(sentences.filterNot { it.sentenceKey in excluded }.map(::sentenceJson)))
            .put(LEARNING_ITEMS, JSONArray(dao.allItems().filterNot { it.itemKey.startsWith("demo|") }.map(::itemJson)))
            .put(LEARNING_ITEM_SOURCES, JSONArray(dao.allItemSources().filterNot {
                it.sentenceKey in excluded || it.itemKey.startsWith("demo|")
            }.map(::sourceJson)))
            .put(GRAMMAR_LEVELS, JSONArray(dao.allGrammarLevels().map(::grammarLevelJson)))
            .put(QUIZ_SETS, JSONArray(sets.filterNot { it.id in demo }.map(::quizSetJson)))
            .put(QUIZ_QUESTIONS, JSONArray(dao.allQuizQuestions().filterNot { it.setId in demo }.map(::questionJson)))
            .put(QUIZ_ANSWERS, JSONArray(dao.allQuizAnswers().filterNot { it.setId in demo }.map(::answerJson)))
            .put(FSRS_STATES, JSONArray(dao.allFsrsStates().filterNot { it.itemKey.startsWith("demo|") }.map(::fsrsJson)))
    }

    /**
     * Merges the arrays of [payload] into the tables. [mapBook] is the id a book of the archive has here (a copy
     * of the same file keeps its own id); a sentence's key is worked out again for it, and the rows that name the
     * old key (item sources, questions) follow. A row that cannot be read is skipped.
     */
    suspend fun restore(payload: JSONObject, dao: LearningAIDao, favorites: Map<String, String> = emptyMap(),
                        preferredStates: Set<String> = emptySet(), protectedStates: Set<String> = emptySet(),
                        database: JerreaderDatabase? = null,
                        mapBook: (String?) -> String?): Restored {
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
        val restoredSets = payload.objects(QUIZ_SETS).mapNotNull { runCatching { quizSet(it) }.getOrNull() }.map { set ->
                val fields = runCatching { JSONObject(set.scopeJson) }.getOrNull()
                if (fields == null || fields.isNull("bookId")) set
                else set.copy(scopeJson = fields.put("bookId", mapBook(fields.getString("bookId")) ?: "").toString())
            }
        val setIds = dao.insertQuizSetsIgnoringExisting(restoredSets)
        others += setIds.count { it >= 0L }
        if (database != null) for ((set, id) in restoredSets.zip(setIds)) {
            if (id < 0L) continue
            val parent = runCatching { JSONObject(set.scopeJson).getString("retryOf") }.getOrNull() ?: continue
            if (runCatching { java.util.UUID.fromString(parent) }.isSuccess) {
                database.sessionDao().save(LearningLink("quizRetry:" + set.id, parent))
            }
        }
        val restoredQuestions = payload.objects(QUIZ_QUESTIONS).mapNotNull { runCatching { question(it) }.getOrNull() }
                .map { q ->
                    fun replace(key: String, prefix: String): String? = if (key.startsWith(prefix))
                        favorites[key.removePrefix(prefix)]?.let { prefix + it } else null
                    q.copy(itemKey = q.itemKey?.let { replace(it, "sentence|") ?: it },
                        sentenceKey = q.sentenceKey?.let { replace(it, "favorite:") ?: mappedSentence(it) })
                }
        val inserted = dao.insertQuizQuestionsIgnoringExisting(restoredQuestions)
        others += inserted.count { it >= 0L }
        if (database != null) for ((q, id) in restoredQuestions.zip(inserted)) {
            if (id < 0L || q.status != "removed") continue
            val data = com.jerreader.shared.ai.StrictJson.parse(q.payloadJson) as? com.jerreader.shared.ai.JsonValue.Obj ?: continue
            if (data["reported"] != com.jerreader.shared.ai.JsonValue.bool(true)) continue
            val source = QuizTextGate.original(data) ?: continue
            database.sessionDao().save(LearningLink(QuizTextGate.blockedKey(source), "1"))
        }
        others += dao.insertQuizAnswersIgnoringExisting(
            payload.objects(QUIZ_ANSWERS).mapNotNull { runCatching { answer(it) }.getOrNull() }
        ).count { it >= 0L }
        val cardKeys = favorites.toMutableMap()
        val keep = protectedStates.toMutableSet()
        val replace = preferredStates.toMutableSet()
        if (database != null && payload.has("scheduleLinks")) {
            val links = database.sessionDao()
            val active = database.learningDao().allTranslationFavorites()
            val live = active.mapTo(hashSetOf()) { it.favoriteKey }
            val byOrigin = active.associate {
                LearningRecordRepository.resumeKey(it.sourceText, it.sourceLanguage, it.bookId, it.pageIndex) to it.favoriteKey
            }
            val rows = payload.objects("scheduleLinks")
            for (link in rows) {
                val card = link.str("card")?.takeUnless { it.startsWith("demo|") } ?: continue
                if (link.optBoolean("word")) {
                    val incoming = link.str("pausedReview") ?: continue
                    if (card.isEmpty()) continue
                    val key = "pausedWord:$card"
                    val word = database.learningDao().word(card)
                    val local = word?.reviewJson ?: links.value(key)
                    val (merged, newer) = WordReviewCodec.restored(local, incoming, mapBook)
                    if (merged == null) continue
                    if (newer) replace.add("word|$card") else keep.add("word|$card")
                    if (word != null) database.learningDao().updateWordReview(card, merged)
                    else links.save(LearningLink(key, merged))
                    continue
                }
                val digest = link.str("fingerprint")?.takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: continue
                val review = link.str("pausedReview") ?: continue
                val old = link.str("bookId")?.ifEmpty { null }
                val alias = "resume:" + mapBook(old).orEmpty() + ":" + digest
                val key = byOrigin[alias] ?: links.value(alias) ?: card
                cardKeys[card] = key
                if (key in live || links.value("paused:$key") != null) {
                    keep.add("sentence|$key")
                    continue
                }
                val restored = WordReviewCodec.restored(null, review, mapBook).first ?: continue
                links.save(LearningLink(alias, key))
                links.save(LearningLink("paused:$key", restored))
                link.str("returning")?.let { keyMap[it] }?.let { links.save(LearningLink("returning:$key", it)) }
            }
            for (link in rows) {
                if (link.optBoolean("word")) continue
                val source = link.str("independentSource")?.let { keyMap[it] } ?: continue
                val card = cardKeys[link.str("card") ?: continue] ?: continue
                links.reserve(LearningLink("legacy:$source", card))
            }
        }
        if (database != null) {
            for (value in payload.objects("cardNotes")) {
                val note = PersonalCardNote.decode(value) ?: continue
                val mapped = if (note.word) note else note.copy(card = cardKeys[note.card] ?: note.card)
                if (mapped.card.isBlank() || mapped.card.startsWith("demo|")) continue
                // Never overwrite a local edit or explicit removal.
                if (database.sessionDao().reserve(LearningLink(mapped.key, mapped.json().toString())) >= 0L) others++
            }
        }
        val schedules = payload.objects(FSRS_STATES).mapNotNull { runCatching { fsrs(it) }.getOrNull() }.map { row ->
                if (row.itemKind == "sentence") {
                    val key = cardKeys[row.itemKey] ?: row.itemKey
                    row.copy(stateKey = "sentence|$key", itemKey = key)
                } else if (row.itemKind != "direct" && row.itemKind != "archivedDirect") row else {
                    val key = mappedSentence(row.itemKey)
                    row.copy(stateKey = row.itemKind + "|" + key, itemKey = key)
                }
            }.filterNot { it.stateKey in keep }
        others += dao.insertFsrsStatesIgnoringExisting(schedules).count { it >= 0L }
        schedules.filter { it.stateKey in replace }.forEach { dao.upsertFsrsState(it) }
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

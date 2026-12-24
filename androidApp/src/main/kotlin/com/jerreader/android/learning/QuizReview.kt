package com.jerreader.android.learning

import androidx.room.withTransaction
import com.jerreader.android.lexical.BundledDictionaryStore
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.QuizQuestionEntity
import com.jerreader.android.data.ReadSentenceEntity
import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.shared.ai.JsonValue
import com.jerreader.shared.ai.QuizTextGate
import com.jerreader.shared.ai.QuizTypes
import com.jerreader.shared.ai.StrictJson
import com.jerreader.shared.learning.LearningLoop

internal data class QuizReviewCandidate(
    val question: QuizQuestionEntity, val correct: Boolean, val hint: Boolean, val kind: String, val focus: String,
    val source: String, val translation: String, val meaning: String, val language: String,
    val origin: ReadSentenceEntity?, val favorite: TranslationFavoriteEntity?, val word: WordLookupEntity?,
    val entry: WordExplanation? = null
) {
    val id get() = question.id
    val label get() = if (kind == "w" || kind == "g") focus else source
    val original get() = word?.takeIf { it.isFavorite }
    val preview get() = (original?.lemma ?: original?.surfaceForm ?: entry?.lemma)?.let { "收这个词：$it" } ?: "收这句：$source"
}

internal class QuizReviewUndo(private val db: JerreaderDatabase, private val actions: List<suspend () -> Unit>) {
    private val start = android.os.SystemClock.elapsedRealtime()
    suspend fun undo() = db.withTransaction {
        if (LearningLoop.undoable(android.os.SystemClock.elapsedRealtime() - start))
            for (action in actions.asReversed()) action()
    }
}

internal class QuizReview(private val db: JerreaderDatabase, private val dictionary: BundledDictionaryStore) {
    private val ai = db.learningAiDao()
    private val store = db.learningDao()

    suspend fun candidates(id: String): List<QuizReviewCandidate> = db.withTransaction {
        val answers = ai.quizAnswersOfSet(id).distinctBy { it.questionId }.associateBy { it.questionId }
        ai.quizQuestionsOfSet(id).filter { it.status != "removed" }.mapNotNull { q ->
            val answer = answers[q.id]?.takeIf { !it.correct || it.usedHint } ?: return@mapNotNull null
            val payload = StrictJson.parse(q.payloadJson) as? JsonValue.Obj ?: return@mapNotNull null
            val source = QuizTextGate.original(payload) ?: return@mapNotNull null
            val origin = q.sentenceKey?.let { ai.sentenceByKey(it) }
            val favorite = q.itemKey?.takeIf { it.startsWith("sentence|") }?.let { store.translationFavorite(it.removePrefix("sentence|")) }
            val word = q.itemKey?.takeIf { it.startsWith("word|") }?.let { store.word(it.removePrefix("word|")) }
            val focus = payload.string("focus") ?: word?.surfaceForm.orEmpty()
            val kind = payload.string("kind") ?: if (q.type == QuizTypes.WORD_MEANING && focus.isNotBlank()) "w" else "m"
            val language = payload.string("language") ?: origin?.sourceLanguage ?: favorite?.sourceLanguage ?: word?.language ?:
                if (source.all { !it.isLetter() || it.code < 128 }) "en" else "ja"
            val meaning = (QuizQuestionView.parse(q.type, q.payloadJson) as? QuizQuestionView.Choice)?.correctText.orEmpty()
            val translation = favorite?.translatedText ?: origin?.translatedText ?: payload.string("translation") ?:
                if (kind == "m" && q.type == QuizTypes.WORD_MEANING) meaning else payload.string("y").orEmpty()
            QuizReviewCandidate(q, answer.correct, answer.usedHint, kind, focus, source, translation, meaning,
                language, origin, favorite, word)
        }
    }.map { row ->
        // Dictionary installation and queries must not hold a Room transaction.
        if (row.original != null || LearningLoop.target(row.correct, row.hint, true, row.kind) != "word") return@map row
        val hit = when (row.language) {
            "ja" -> dictionary.lookupJapanese(row.focus, row.source)
            "en" -> dictionary.lookupEnglish(row.focus, row.source)
            else -> null
        }
        val lemma = hit?.lemma
        if (hit == null || lemma.isNullOrBlank() || hit.definitions.isEmpty()) row
        else row.copy(entry = hit.copy(surfaceForm = lemma))
    }

    /** Do not call the grade path. Both schedule stores retain their last review and interval. */
    suspend fun add(rows: List<QuizReviewCandidate>, now: Long = System.currentTimeMillis()): QuizReviewUndo = db.withTransaction {
        val actions = mutableListOf<suspend () -> Unit>()
        val changed = mutableSetOf<String>()
        suspend fun advance(json: String?, kind: String, key: String): String {
            val old = WordReviewCodec.decode(json)
            val fsrs = ai.fsrsState(FsrsRows.key(kind, key))
            if (fsrs != null && fsrs.dueAtEpochMillis > now) {
                val written = fsrs.copy(dueAtEpochMillis = now)
                ai.upsertFsrsState(written)
                actions.add { if (ai.fsrsState(written.stateKey) == written) ai.upsertFsrsState(fsrs) }
            }
            return WordReviewCodec.encode(old.copy(
                dueAt = if (old.dueAt <= 0) now else minOf(old.dueAt, now),
                lastScheduledAt = if (old.answers.isEmpty() && old.lastScheduledAt == null) now else old.lastScheduledAt,
                paused = false, mark = null))
        }
        for (row in rows) {
            val book = row.origin?.bookId ?: row.favorite?.bookId ?: row.word?.sourceBookId
            val title = row.origin?.bookTitle ?: row.favorite?.bookTitle ?: row.word?.sourceBookTitle
            val hit = row.entry
            val original = row.original
            if (original != null || hit != null) {
                val key = original?.lookupKey ?: LearningRecordRepository.wordKey(checkNotNull(hit))
                if (!changed.add("word|$key")) continue
                val existing = store.word(key)
                val word = existing ?: checkNotNull(hit).let { definition ->
                    WordLookupEntity(
                        lookupKey = key, surfaceForm = definition.surfaceForm, lemma = definition.lemma, reading = definition.reading, language = row.language,
                        partOfSpeech = definition.partOfSpeech, definitionsText = definition.definitions.joinToString(LearningRecordRepository.DEFINITION_SEPARATOR),
                        inflectionNote = definition.inflectionNote, usageNote = definition.usageNote, aiAnalysis = null,
                        aiProviderIdentifier = null, sentenceContext = row.source, sourceBookId = book, sourceBookTitle = title,
                        providerIdentifier = definition.providerIdentifier, lookupCount = 0, createdAtEpochMillis = now, lastLookedUpAtEpochMillis = now,
                        isFavorite = true, isInHistory = false)
                }
                val saved = word.copy(isFavorite = true, reviewJson = advance(word.reviewJson, FsrsRows.WORD, key))
                store.upsertWord(saved)
                val encounter = if (existing == null && book != null) {
                    val page = row.origin?.pageIndex ?: row.favorite?.pageIndex
                    val encounterKey = com.jerreader.shared.learning.WordEncounterRules.key(key, book, page, row.source)
                    com.jerreader.android.data.WordEncounterEntity(
                        java.util.UUID.randomUUID().toString(), encounterKey, key, book, title,
                        row.origin?.sourceKind ?: row.favorite?.sourceKind ?: "book", false, row.source, row.translation,
                        row.origin?.locatorJson ?: row.favorite?.locatorJson, page, row.origin?.regionJson ?: row.favorite?.regionJson,
                        null, now, now, 1, row.focus
                    ).also { store.upsertEncounter(it) }
                } else null
                actions.add {
                    if (store.word(key) == saved) {
                        if (existing == null) {
                            if (encounter == null || store.encounterByKey(encounter.encounterKey) == encounter) {
                                if (encounter != null) store.deleteEncounter(encounter.id)
                                check(db.sessionDao().undoQuizWord(key) == 1) { "Quiz word was not removed" }
                            }
                        } else store.upsertWord(existing)
                    }
                }
            } else {
                val page = row.origin?.pageIndex ?: row.favorite?.pageIndex
                val existing = row.favorite?.let { store.translationFavorite(it.favoriteKey) } ?:
                    db.sessionDao().matchingQuizSentences(row.source, row.language).firstOrNull {
                        it.bookId == book && (row.source.length > 8 || it.pageIndex == page)
                    }
                val key = existing?.favoriteKey ?: LearningRecordRepository.cardKey(row.source, row.language, book, page)
                if (!changed.add("sentence|$key")) continue
                val favorite = existing ?: TranslationFavoriteEntity(
                    favoriteKey = key, sourceText = row.source, translatedText = row.translation, sourceLanguage = row.language,
                    targetLanguage = "zh-Hans", providerIdentifier = "quiz", bookId = book, bookTitle = title,
                    locatorJson = row.origin?.locatorJson, createdAtEpochMillis = now, updatedAtEpochMillis = now,
                    sourceKind = row.origin?.sourceKind ?: if (page == null) "book" else "comic",
                    pageIndex = page, regionJson = row.origin?.regionJson)
                val saved = favorite.copy(reviewJson = advance(favorite.reviewJson, FsrsRows.SENTENCE, key))
                store.upsertTranslationFavorite(saved)
                actions.add {
                    if (store.translationFavorite(key) == saved) {
                        if (existing == null) store.deleteTranslationFavorite(key) else store.upsertTranslationFavorite(existing)
                    }
                }
            }
        }
        QuizReviewUndo(db, actions)
    }
}

package com.jerreader.android.learning

import com.jerreader.shared.ai.QuizTextGate
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.shared.ai.QuizScope
import com.jerreader.shared.ai.QuizSeed
import com.jerreader.shared.learning.LearningSessionRules
import java.time.Instant
import java.time.ZoneId

/** The same query drives the preview and the worker. No implicit fallback between sources. */
class QuizSources(private val database: JerreaderDatabase) {
    suspend fun seeds(scope: QuizScope, now: Long, automatic: Boolean = false): List<QuizSeed> {
        val ai = database.learningAiDao()
        val store = database.learningDao()
        val blocked = database.sessionDao().blockedSources().toSet()
        val book = scope.bookId
        if (scope.source == QuizScope.SOURCE_BOOK && book == null) return emptyList()
        if (book != null && (book.isBlank() || database.bookDao().findById(book) == null)) return emptyList()
        val zone = ZoneId.systemDefault()
        val start = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
        val rows = ai.allSentences().filter { it.providerIdentifier != "demo" }
        val byText = rows.groupBy { it.sourceText }
        val schedules = ai.allFsrsStates().associateBy { it.stateKey }
        val items = ai.allItems()
        val tags = items.filter { it.kind == "word" }.associateBy { it.lookupKey }
        val out = linkedMapOf<String, QuizSeed>()
        fun add(id: String, kind: String, language: String, raw: String, focus: String, translated: String,
                origin: String?, at: Long, sentenceKey: String, reading: String? = null, level: String? = null) {
            val text = QuizTextGate.line(raw)
            val fragment = QuizTextGate.line(focus)
            val meaning = QuizTextGate.line(translated)
            if (!LearningSessionRules.admits(book, origin, false) || !QuizTextGate.admits(text, meaning, language, kind != "sentence") ||
                QuizTextGate.blockedKey(text) in blocked ||
                fragment.isBlank() || !text.contains(fragment)) return
            if (scope.language != null && language != scope.language) return
            if ((scope.recent || scope.source == QuizScope.SOURCE_RECENT7) && at !in start..now) return
            val state = schedules[id]
            val facts = QuizScope.Facts(kind, level, setOfNotNull(origin), at, scope.source == QuizScope.SOURCE_FAVORITES,
                state?.takeIf { it.reps > 0 }?.state ?: "new", state?.dueAtEpochMillis)
            if (!scope.admits(facts, now)) return
            val previous = out[id]
            if (previous != null) {
                if (previous.fragment == fragment && previous.sentences.none { it.second == text })
                    out[id] = previous.copy(sentences = previous.sentences + (sentenceKey to text))
                return
            }
            out[id] = QuizSeed(id, kind, language, fragment, reading, meaning, listOf(sentenceKey to text))
        }

        val favorites = store.allTranslationFavorites().filter { it.providerIdentifier != "demo" }
        if (scope.source == QuizScope.SOURCE_FAVORITES) {
            val grammar = items.filter { it.kind == "grammar" && it.status == "accepted" && !it.itemKey.startsWith("demo|") }
                .associateBy { it.itemKey }
            val examples = ai.allItemSources().filter { it.itemKey in grammar }.groupBy { it.sentenceKey }
            for (row in favorites.sortedByDescending { it.updatedAtEpochMillis }) {
                val origin = byText[row.sourceText]?.firstOrNull {
                    it.bookId == row.bookId && it.sourceLanguage == row.sourceLanguage && it.pageIndex == row.pageIndex
                }
                val id = "sentence|" + row.favoriteKey
                // The example is the actual favorite. A grammar question uses this same card and source.
                if (origin != null && (scope.questionType == "grammar_choice" || scope.questionType == null)) {
                    for (source in examples[origin.sentenceKey].orEmpty()) {
                        val point = grammar.getValue(source.itemKey)
                        if (point.language != row.sourceLanguage || point.meaning.isBlank()) continue
                        add(id, "grammar", point.language, row.sourceText, source.fragment, row.translatedText,
                            row.bookId, row.updatedAtEpochMillis, origin.sentenceKey, level = point.level)
                        if (id in out) break
                    }
                }
                if (id in out) continue
                add("sentence|" + row.favoriteKey, "sentence", row.sourceLanguage, row.sourceText, row.sourceText,
                    row.translatedText, row.bookId, row.updatedAtEpochMillis, origin?.sentenceKey ?: "favorite:" + row.favoriteKey)
            }
            val encounters = store.allEncounters().groupBy { it.lookupKey }
            for (word in store.allWords().filter { it.isFavorite && it.providerIdentifier != "demo" }.sortedByDescending { it.lastLookedUpAtEpochMillis }) {
                val term = word.surfaceForm
                val meaning = word.definitionsText.substringBefore(LearningRecordRepository.DEFINITION_SEPARATOR)
                val places = encounters[word.lookupKey].orEmpty()
                for (place in places) {
                    val surface = place.surface ?: term
                    val sentence = place.sentence?.takeIf { it.contains(surface) } ?: surface
                    add("word|" + word.lookupKey, "word", word.language, sentence, surface, place.translation?.takeIf { it.isNotBlank() } ?: meaning, place.bookId,
                        place.lastSeenAtEpochMillis, "encounter:" + place.id, word.reading?.takeIf { surface == (word.lemma ?: term) },
                        tags[word.lookupKey]?.level)
                }
                if (places.isEmpty()) add("word|" + word.lookupKey, "word", word.language,
                    word.sentenceContext?.takeIf { it.contains(term) } ?: term, term, meaning, word.sourceBookId,
                    word.lastLookedUpAtEpochMillis, "lookup:" + word.lookupKey, word.reading?.takeIf { term == (word.lemma ?: term) },
                    tags[word.lookupKey]?.level)
            }
        } else {
            val saved = favorites.associateBy { LearningRecordRepository.cardKey(it.sourceText, it.sourceLanguage, it.bookId, it.pageIndex) }
            for (cache in database.sessionDao().translations()) {
                val text = cache.normalizedSourceText
                val lang = languageTag(cache.sourceLanguage)
                val matches = byText[text].orEmpty().filter {
                    it.sourceLanguage == lang && it.targetLanguage == languageTag(cache.targetLanguage) &&
                        it.translatedText == cache.translatedText && it.providerIdentifier == cache.providerIdentifier
                }
                val origins = matches.filter { !it.unknownOrigin && it.origin == "card" && it.bookId != null }
                if (origins.isEmpty() && (automatic || matches.any { it.origin == "page" })) continue
                for (row in (if (origins.isEmpty()) listOf(null) else origins)) {
                    if (!LearningSessionRules.admits(book, row?.bookId, row?.origin == "page")) continue
                    val key = LearningRecordRepository.cardKey(text, lang, row?.bookId, row?.pageIndex)
                    add("sentence|" + (saved[key]?.favoriteKey ?: key), "sentence", lang, text, text, cache.translatedText,
                        row?.bookId, row?.lastReadAtEpochMillis ?: cache.lastAccessedAtEpochMillis,
                        row?.sentenceKey ?: "cache:" + cache.cacheKey)
                }
            }
        }
        return out.values.toList()
    }
}

internal fun quizDigest(rows: List<com.jerreader.shared.ai.QuizMaterial>): String =
    java.security.MessageDigest.getInstance("SHA-256")
        .digest(rows.toString().toByteArray()).joinToString("") { "%02x".format(it) }

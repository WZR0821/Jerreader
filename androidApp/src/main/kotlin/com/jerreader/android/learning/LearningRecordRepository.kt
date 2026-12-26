package com.jerreader.android.learning

import androidx.room.withTransaction
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.LearningLink
import com.jerreader.android.data.LearningDao
import com.jerreader.android.data.SOURCE_BOOK
import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.shared.learning.EncounterStamp
import com.jerreader.shared.learning.IntroducedToday
import com.jerreader.shared.learning.ReviewCandidate
import com.jerreader.shared.learning.ReviewItemKind
import com.jerreader.shared.learning.ReviewLimits
import com.jerreader.shared.learning.ReviewSessionRules
import com.jerreader.shared.learning.ReviewGrade
import com.jerreader.shared.learning.VocabularyStatusRules
import com.jerreader.shared.learning.WordEncounterRules
import com.jerreader.shared.learning.WordReviewState
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.shared.translation.TranslationResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import java.security.MessageDigest

/**
 * 保存到语法知识库 makes a new draft, with a new id, each time it is tapped, so
 * saving the same explanation twice used to leave two identical notes. A draft
 * that is not in the notebook yet takes the place of the note it repeats.
 */
internal fun grammarNoteToSave(
    note: com.jerreader.android.data.GrammarNoteEntity,
    existing: List<com.jerreader.android.data.GrammarNoteEntity>
): com.jerreader.android.data.GrammarNoteEntity {
    if (existing.any { it.id == note.id }) return note
    val same = existing.firstOrNull {
        it.title == note.title && it.sentence == note.sentence && it.explanation == note.explanation
    } ?: return note
    return note.copy(id = same.id)
}

/**
 * Where a word was met (2.7.0 spec 2.1). [sentence] is the book's sentence or
 * the comic bubble's text; [translation] is what the card showed.
 */
data class EncounterInput(
    val bookId: String?,
    val bookTitle: String?,
    val sentence: String?,
    val translation: String? = null,
    val locatorJson: String? = null,
    val sourceKind: String = SOURCE_BOOK,
    val isSoundEffect: Boolean = false,
    /** The word as written in [sentence]; the selected text when nothing better is known. */
    val surface: String? = null,
    val pageIndex: Int? = null,
    val regionJson: String? = null,
    val cropFileName: String? = null,
    /**
     * Makes the crop when the place has none yet; called at most once, only for a
     * new encounter or one without a crop, and a failure only costs the crop
     * (2.7.0 spec 2.4). Runs on the caller's dispatcher: do the heavy work off it.
     */
    val cropMaker: (suspend () -> String?)? = null
)

/** 在 X 本书里见过 Y 次, and the encounter a row or review card shows. */
data class EncounterSummary(val books: Int, val seen: Int, val best: WordEncounterEntity?) {
    companion object {
        fun of(encounters: List<WordEncounterEntity>, bookId: String? = null): EncounterSummary {
            val best = WordEncounterRules.best(encounters.map(::stamp), bookId)
            return EncounterSummary(
                books = encounters.mapNotNull { it.bookId }.distinct().size,
                seen = encounters.sumOf { it.seenCount },
                best = best?.let { id -> encounters.first { it.id == id.id } }
            )
        }

        internal fun stamp(e: WordEncounterEntity) =
            EncounterStamp(e.id, e.bookId, e.firstSeenAtEpochMillis, e.lastSeenAtEpochMillis)
    }
}

class LearningRecordRepository(
    private val dao: LearningDao,
    private val now: () -> Long = System::currentTimeMillis,
    private val media: LearningMediaStore? = null,
    /** 2.10.0: when set, the next due time of an answer comes from FSRS ([FsrsReviewService]); null keeps the old ladder (tests). */
    private val fsrs: FsrsReviewService? = null,
    /** The time zone days are counted in for 再查反馈 and 今天已新学 (tests pin it). */
    private val database: JerreaderDatabase? = null,
    private val zone: () -> java.time.ZoneId = { java.time.ZoneId.systemDefault() }
) {
    fun observeGrammarNotes() = dao.observeGrammarNotes()
    suspend fun saveGrammarNote(note: com.jerreader.android.data.GrammarNoteEntity) {
        require(note.title.isNotBlank() && note.sentence.isNotBlank() && note.explanation.isNotBlank())
        dao.upsertGrammarNote(grammarNoteToSave(note, dao.allGrammarNotes()))
    }
    suspend fun deleteGrammarNote(id: String) = dao.deleteGrammarNote(id)

    fun observeWords(): Flow<List<WordLookupEntity>> = dao.observeWords()

    /** Every word met in a book, as the confusion map and AI lens read it. */
    suspend fun readingErrorSignals(): List<com.jerreader.shared.learning.ReadingErrorSignal> =
        ReadingErrorSignals.from(dao.allWords())
    fun observeTranslationFavorites(): Flow<List<TranslationFavoriteEntity>> =
        dao.observeTranslationFavorites()

    suspend fun recordLookup(
        explanation: WordExplanation,
        sourceBookId: String? = null,
        sourceBookTitle: String? = null,
        favorite: Boolean = false,
        /**
         * `false` saves the entry without counting one more lookup: the count
         * and 上次 stay as they were (2.1.0 §8, see [sheetLookupCounts]). A
         * word not recorded before still starts at one.
         */
        counted: Boolean = true,
        /** Where it was met (2.7.0); written after the record, `null` writes none. */
        encounter: EncounterInput? = null
    ): WordLookupEntity = writeLookup(explanation, sourceBookId, sourceBookTitle, favorite, counted, encounter).record

    /**
     * [recordLookup] that also says whether the lookup put a notebook word
     * back into today's review (2.7.0 spec 7.1.4), for the lookup sheet's
     * hint line to add 已排进今天的复习.
     */
    suspend fun recordLookupWithFeedback(
        explanation: WordExplanation,
        sourceBookId: String? = null,
        sourceBookTitle: String? = null,
        favorite: Boolean = false,
        counted: Boolean = true,
        encounter: EncounterInput? = null
    ): RecordedLookup {
        val written = writeLookup(explanation, sourceBookId, sourceBookTitle, favorite, counted, encounter)
        return RecordedLookup(written.record, written.relookupApplied, written.wasKnown, written.countHint)
    }

    /** What [recordLookupWithFeedback] wrote, and whether 再查反馈 applied. */
    data class RecordedLookup(val record: WordLookupEntity, val relookupApplied: Boolean, val wasKnown: Boolean = false, val countHint: String? = null)

    /** What [recordLookup] wrote, and whether the lookup also put a notebook word back into review (spec 7.1.4). */
    private data class LookupWrite(val record: WordLookupEntity, val relookupApplied: Boolean, val wasKnown: Boolean, val countHint: String?)

    internal suspend fun demoFavorite(explanation: WordExplanation, itemId: String): String =
        writeLookup(explanation.copy(providerIdentifier = "demo"), null, DemoLearningData.BOOK_TITLE,
            favorite = true, counted = false, encounter = null, demoId = itemId).record.lookupKey

    private suspend fun writeLookup(
        explanation: WordExplanation,
        sourceBookId: String?,
        sourceBookTitle: String?,
        favorite: Boolean,
        counted: Boolean,
        encounter: EncounterInput?, demoId: String? = null
    ): LookupWrite {
        val key = demoId?.let { "demo|$it" } ?: wordKey(explanation)
        val timestamp = now()
        val existing = dao.word(key)
        val kept = existing?.takeIf { !counted }
        // 再查反馈: a notebook word met again, the first time on a later day, steps down and is due now.
        val relookup = if (counted && existing != null && existing.isFavorite) {
            val zoneId = zone()
            com.jerreader.shared.learning.VocabularyStatusRules.relookup(
                WordReviewCodec.decode(existing.reviewJson),
                existing.lastLookedUpAtEpochMillis, timestamp
            ) { ms -> java.time.Instant.ofEpochMilli(ms).atZone(zoneId).toLocalDate().toEpochDay() }
        } else null
        val sameContext = existing != null && existing.surfaceForm == explanation.surfaceForm &&
            existing.sentenceContext == explanation.sentenceContext && existing.sourceBookId == sourceBookId &&
            existing.definitionsText == explanation.definitions.joinToString(DEFINITION_SEPARATOR) &&
            existing.reading == explanation.reading && existing.partOfSpeech == explanation.partOfSpeech
        val record = WordLookupEntity(
            lookupKey = key,
            surfaceForm = explanation.surfaceForm,
            lemma = explanation.lemma,
            reading = explanation.reading,
            language = explanation.language.tag,
            partOfSpeech = explanation.partOfSpeech,
            definitionsText = explanation.definitions.joinToString(DEFINITION_SEPARATOR),
            inflectionNote = explanation.inflectionNote,
            usageNote = explanation.usageNote,
            aiAnalysis = existing?.aiAnalysis.takeIf { sameContext },
            aiProviderIdentifier = existing?.aiProviderIdentifier.takeIf { sameContext },
            sentenceContext = explanation.sentenceContext,
            sourceBookId = sourceBookId,
            sourceBookTitle = sourceBookTitle,
            providerIdentifier = explanation.providerIdentifier,
            lookupCount = kept?.lookupCount ?: ((existing?.lookupCount ?: 0) + 1),
            createdAtEpochMillis = existing?.createdAtEpochMillis ?: timestamp,
            lastLookedUpAtEpochMillis = kept?.lastLookedUpAtEpochMillis ?: timestamp,
            isFavorite = favorite || existing?.isFavorite == true,
            isInHistory = true,
            reviewJson = relookup?.takeIf { it.second }?.first?.let(WordReviewCodec::encode) ?: existing?.reviewJson
                ?: database?.sessionDao()?.value("pausedWord:$key")
        )
        dao.upsertWord(record)
        if (encounter != null) recordEncounter(key, encounter)
        // 第 N 次查 · 上次 …, only for a counted lookup: an uncounted one has no earlier date left to show.
        val countHint = if (counted) com.jerreader.shared.learning.LookupHintPolicy.hint(
            record.lookupCount, existing?.lastLookedUpAtEpochMillis?.let { calendarDay(it) }, calendarDay(timestamp)
        ) else null
        return LookupWrite(record, relookup?.second == true, WordReviewCodec.decode(existing?.reviewJson).mark == "known", countHint)
    }

    /**
     * One more meeting of the word [lookupKey] (2.7.0 spec 2.1): the same
     * place only bumps the time and the count and fills what was empty; a new
     * place is added, and the oldest beyond 30 are dropped with their crops.
     */
    suspend fun recordEncounter(lookupKey: String, input: EncounterInput): WordEncounterEntity {
        val timestamp = now()
        val encounterKey = WordEncounterRules.key(lookupKey, input.bookId, input.pageIndex, input.sentence)
        val existing = dao.encounterByKey(encounterKey)
        val madeCrop = if (input.cropFileName == null && existing?.cropFileName == null) {
            try {
                input.cropMaker?.invoke()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                android.util.Log.w("Jerreader", "A comic crop could not be saved", e)
                null
            }
        } else null
        val cropName = input.cropFileName ?: madeCrop
        if (existing != null) {
            val updated = existing.copy(
                bookTitle = input.bookTitle ?: existing.bookTitle,
                translation = existing.translation ?: input.translation,
                surface = existing.surface ?: input.surface,
                locatorJson = existing.locatorJson ?: input.locatorJson,
                regionJson = existing.regionJson ?: input.regionJson,
                cropFileName = existing.cropFileName ?: cropName,
                isSoundEffect = existing.isSoundEffect || input.isSoundEffect,
                lastSeenAtEpochMillis = timestamp,
                seenCount = existing.seenCount + 1
            )
            dao.upsertEncounter(updated)
            // The crop that was just made is not needed when the place already had one.
            if (cropName != null && cropName != updated.cropFileName) releaseCrops(listOf(cropName))
            return updated
        }
        val created = WordEncounterEntity(
            id = java.util.UUID.randomUUID().toString(),
            encounterKey = encounterKey,
            lookupKey = lookupKey,
            bookId = input.bookId,
            bookTitle = input.bookTitle,
            sourceKind = input.sourceKind,
            isSoundEffect = input.isSoundEffect,
            surface = input.surface?.takeIf { it.isNotBlank() },
            sentence = input.sentence?.takeIf { it.isNotBlank() },
            translation = input.translation?.takeIf { it.isNotBlank() },
            locatorJson = input.locatorJson,
            pageIndex = input.pageIndex,
            regionJson = input.regionJson,
            cropFileName = cropName,
            firstSeenAtEpochMillis = timestamp,
            lastSeenAtEpochMillis = timestamp,
            seenCount = 1
        )
        dao.upsertEncounter(created)
        val all = dao.encounters(lookupKey)
        val dropped = WordEncounterRules.pruned(all.map { EncounterSummary.stamp(it) })
        if (dropped.isNotEmpty()) {
            val gone = all.filter { it.id in dropped }
            dao.deleteEncounters(dropped)
            releaseCrops(gone.map { it.cropFileName })
        }
        return created
    }

    /** Every place the word was met, the most recent first (at most 30). */
    suspend fun encounters(lookupKey: String): List<WordEncounterEntity> = dao.encounters(lookupKey)

    fun observeEncounters(): Flow<List<WordEncounterEntity>> = dao.observeEncounters()

    suspend fun encounterSummary(lookupKey: String, bookId: String? = null): EncounterSummary =
        EncounterSummary.of(dao.encounters(lookupKey), bookId)

    /** The file of a stored crop, or null when the name is empty or the file is gone. */
    fun cropFile(name: String?): java.io.File? = media?.file(name)?.takeIf { it.isFile }

    /** The words in the notebook that belong to [bookId] (an encounter there, or the old source book). */
    suspend fun wordsBelongingToBook(bookId: String, favoritesOnly: Boolean = true): List<WordLookupEntity> =
        dao.wordsBelongingToBook(bookId).filter { !favoritesOnly || it.isFavorite }

    /** Notebook words that are due now (answered before, `dueAt` passed), optionally only those belonging to [bookId]. */
    suspend fun dueWordCount(bookId: String? = null, nowMillis: Long = now()): Int {
        val words = if (bookId == null) dao.allWords().filter { it.isFavorite && !it.lookupKey.startsWith("demo|") } else wordsBelongingToBook(bookId)
        return words.count { WordReviewCodec.decode(it.reviewJson).isDue(nowMillis) }
    }

    /** Saved translations that are due now (answered before), optionally of one book. */
    suspend fun dueFavoriteCount(bookId: String? = null, nowMillis: Long = now()): Int =
        dao.allTranslationFavorites().count {
            (bookId == null || it.bookId == bookId) && WordReviewCodec.decode(it.reviewJson).isDue(nowMillis)
        }

    /**
     * Words and sentences that got their first answer today (local date): what the daily new allowance
     * is spent on, worked out from the review records and stored nowhere else (spec 7.1.3).
     */
    internal suspend fun suspendedReviews(): List<LearningLink> =
        database?.sessionDao()?.suspendedReviews()?.first().orEmpty()

    suspend fun introducedToday(nowMillis: Long = now()): IntroducedToday {
        val zoneId = zone()
        val today = java.time.Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
        fun introduced(json: String?) = WordReviewCodec.decode(json).history.firstOrNull()?.at
            ?.let { java.time.Instant.ofEpochMilli(it).atZone(zoneId).toLocalDate() == today } == true
        val retired = suspendedReviews().filter { introduced(it.value) }
        return IntroducedToday(
            words = dao.allWords().count { !it.lookupKey.startsWith("demo|") && introduced(it.reviewJson) } +
                retired.count { it.key.startsWith("pausedWord:") },
            sentences = dao.allTranslationFavorites().count { introduced(it.reviewJson) } +
                retired.count { it.key.startsWith("paused:") }
        )
    }

    /**
     * Every notebook word and saved sentence as a review candidate (spec 7.1.10): a word belongs to the
     * book of its most recent encounter, or its old `sourceBookId` when it has none. With [bookId] only
     * that book's items are listed (a word belonging to it by any encounter counts as its own).
     */
    suspend fun reviewCandidates(bookId: String? = null): List<ReviewCandidate> {
        val encountersByWord = dao.allEncounters().groupBy { it.lookupKey }
        val words = dao.allWords().filter { it.isFavorite && !it.lookupKey.startsWith("demo|") }.mapNotNull { word ->
            val encounters = encountersByWord[word.lookupKey].orEmpty()
            if (bookId != null && !WordEncounterRules.belongs(bookId, word.sourceBookId, encounters.map { it.bookId })) return@mapNotNull null
            val state = WordReviewCodec.decode(word.reviewJson)
            val home = bookId ?: EncounterSummary.of(encounters).best?.bookId ?: word.sourceBookId
            ReviewCandidate(word.lookupKey, ReviewItemKind.WORD, home,
                if (state.lastScheduledAt != null) maxOf(1, state.answers.size) else state.answers.size, state.dueAt,
                word.createdAtEpochMillis, state.mark, state.paused)
        }
        val sentences = dao.allTranslationFavorites().filter { bookId == null || it.bookId == bookId }.map { favorite ->
            val state = WordReviewCodec.decode(favorite.reviewJson)
            // The planner tests zero vs nonzero. An old independent schedule has no invented rating.
            val reviewed = state.answers.isNotEmpty() || state.lastScheduledAt != null
            ReviewCandidate(favorite.favoriteKey, ReviewItemKind.SENTENCE, favorite.bookId, if (reviewed) maxOf(1, state.answers.size) else 0,
                state.dueAt, favorite.createdAtEpochMillis, state.mark, state.paused)
        }
        return words + sentences
    }

    /**
     * The next review group (spec 7.1.10): due items first, then new ones within today's allowance, words
     * at most 10 and sentences 5, grouped by book in [bookOrder] (the book read most recently first).
     */
    suspend fun reviewSession(
        bookId: String? = null,
        bookOrder: List<String> = emptyList(),
        nowMillis: Long = now(),
        limits: ReviewLimits = ReviewLimits()
    ): List<ReviewCandidate> =
        ReviewSessionRules.build(reviewCandidates(bookId), limits, introducedToday(nowMillis), bookOrder, nowMillis)

    /** The numbers behind 今天's ring and 到期 X · 新 Y, for all books or one. */
    data class ReviewCounts(
        val dueWords: Int,
        val dueSentences: Int,
        /** New words and sentences still open to today's allowance. */
        val newWords: Int,
        val newSentences: Int,
        val introducedToday: IntroducedToday
    ) {
        val due get() = dueWords + dueSentences
        val new get() = newWords + newSentences
    }

    suspend fun reviewCounts(
        bookId: String? = null,
        nowMillis: Long = now(),
        limits: ReviewLimits = ReviewLimits()
    ): ReviewCounts {
        val candidates = reviewCandidates(bookId)
        val introduced = introducedToday(nowMillis)
        fun count(kind: ReviewItemKind, newLimit: Int, introducedCount: Int): Pair<Int, Int> {
            val ofKind = candidates.filter { it.kind == kind }
            return ofKind.count { it.isDue(nowMillis) } to
                minOf(ofKind.count { it.isNew }, ReviewSessionRules.newAllowance(newLimit, introducedCount))
        }
        val (dueWords, newWords) = count(ReviewItemKind.WORD, limits.newWords, introduced.words)
        val (dueSentences, newSentences) = count(ReviewItemKind.SENTENCE, limits.newSentences, introduced.sentences)
        return ReviewCounts(dueWords, dueSentences, newWords, newSentences, introduced)
    }

    /** The encounter a review card of [lookupKey] shows (spec 7.1.8), rotating with the number of answers. */
    suspend fun reviewEncounter(lookupKey: String, answers: Int, bookId: String? = null): WordEncounterEntity? {
        val all = dao.encounters(lookupKey)
        val pick = WordEncounterRules.rotate(all.map { EncounterSummary.stamp(it) }, bookId, answers) ?: return null
        return all.first { it.id == pick.id }
    }

    /** 左滑删除 one place (spec 7.1.9); its crop goes with it when no other record uses it. */
    suspend fun deleteEncounter(id: String) {
        val crop = dao.encounterById(id)?.cropFileName
        dao.deleteEncounter(id)
        releaseCrops(listOf(crop))
    }

    /**
     * Gives the encounter of [input] its crop at the moment the word is collected (spec 7.1.6): a place
     * that exists and has none gets [EncounterInput.cropMaker]'s picture; a place not recorded yet is
     * recorded with it.
     */
    suspend fun collectEncounterCrop(lookupKey: String, input: EncounterInput) {
        val key = WordEncounterRules.key(lookupKey, input.bookId, input.pageIndex, input.sentence)
        val existing = dao.encounterByKey(key)
        if (existing == null) {
            recordEncounter(lookupKey, input)
            return
        }
        if (existing.cropFileName != null) return
        val made = try {
            input.cropMaker?.invoke()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            android.util.Log.w("Jerreader", "A comic crop could not be saved", e)
            null
        } ?: return
        dao.upsertEncounter(existing.copy(cropFileName = made))
    }

    /**
     * One-time fill of the encounters from the words recorded before 2.7.0 (spec 7.1.2): each word with a
     * sentence gets one encounter of its old source book. [isComic] tells whether a book id is a comic
     * (a book that is gone counts as a book). Places that already exist are skipped.
     */
    suspend fun backfillEncountersFromWords(isComic: suspend (String) -> Boolean) {
        val comics = HashMap<String, Boolean>()
        val rows = dao.allWords().filter { !it.sentenceContext.isNullOrBlank() }.map { word ->
            val bookId = word.sourceBookId
            val comic = bookId != null && comics.getOrPut(bookId) { runCatching { isComic(bookId) }.getOrDefault(false) }
            WordEncounterEntity(
                id = java.util.UUID.randomUUID().toString(),
                encounterKey = WordEncounterRules.key(word.lookupKey, bookId, null, word.sentenceContext),
                lookupKey = word.lookupKey,
                bookId = bookId,
                bookTitle = word.sourceBookTitle,
                sourceKind = if (comic) com.jerreader.android.data.SOURCE_COMIC else SOURCE_BOOK,
                isSoundEffect = false,
                sentence = word.sentenceContext?.takeIf { it.isNotBlank() },
                translation = null,
                locatorJson = null,
                pageIndex = null,
                regionJson = null,
                cropFileName = null,
                firstSeenAtEpochMillis = word.createdAtEpochMillis,
                lastSeenAtEpochMillis = word.lastLookedUpAtEpochMillis,
                seenCount = 1,
                surface = word.surfaceForm
            )
        }
        if (rows.isNotEmpty()) dao.insertEncountersIgnoringExisting(rows)
    }

    /** Notebook words of [bookId] plus saved translations of it: the 词句 M of 今天's reading rows. */
    suspend fun bookLearningTotal(bookId: String): Int =
        wordsBelongingToBook(bookId).size + dao.allTranslationFavorites().count { it.bookId == bookId }

    /** Grades a saved translation (FSRS when [fsrs] is set, else the 1/3/7/14/30/60 day ladder); null if it no longer exists. */
    suspend fun gradeFavorite(key: String, grade: ReviewGrade, nowMillis: Long = now(),
                              expected: TranslationFavoriteEntity? = null, forecast: com.jerreader.shared.review.ReviewForecast? = null): WordReviewState? = atomic {
        val favorite = dao.translationFavorite(key) ?: return@atomic null
        if (expected != null && favorite.reviewJson != expected.reviewJson) return@atomic null
        val state = WordReviewCodec.decode(favorite.reviewJson)
        if (forecast != null && forecast.original != fsrs?.startingCard(FsrsRows.SENTENCE, key, state)) return@atomic null
        val next = fsrs?.grade(FsrsRows.SENTENCE, key, state, grade, nowMillis, favorite.bookId, forecast) ?: state.grade(grade, nowMillis, favorite.bookId)
        dao.updateFavoriteReview(key, WordReviewCodec.encode(next))
        next
    }

    /** Grades a notebook word the same way; null if it no longer exists. */
    suspend fun gradeWord(key: String, grade: ReviewGrade, nowMillis: Long = now(), bookId: String? = null,
                          expected: WordLookupEntity? = null, forecast: com.jerreader.shared.review.ReviewForecast? = null): WordReviewState? = atomic {
        val word = dao.word(key)?.takeIf { it.isFavorite } ?: return@atomic null
        if (expected != null && word.reviewJson != expected.reviewJson) return@atomic null
        val state = WordReviewCodec.decode(word.reviewJson)
        if (forecast != null && forecast.original != fsrs?.startingCard(FsrsRows.WORD, key, state)) return@atomic null
        val next = fsrs?.grade(FsrsRows.WORD, key, state, grade, nowMillis, bookId, forecast) ?: state.grade(grade, nowMillis, bookId)
        saveReview(key, next)
        next
    }

    suspend fun saveFavoriteReview(key: String, state: WordReviewState) {
        dao.updateFavoriteReview(key, WordReviewCodec.encode(state))
    }

    /** 标为已掌握 ([com.jerreader.shared.learning.MARK_KNOWN]) or 忽略这个词 (`MARK_IGNORED`); only notebook words keep a state. */
    suspend fun setMark(key: String, mark: String) {
        val word = dao.word(key) ?: return
        saveReview(key, WordReviewCodec.decode(word.reviewJson).copy(mark = mark))
    }

    /** 恢复自动. */
    suspend fun clearMark(key: String) {
        val word = dao.word(key) ?: return
        saveReview(key, WordReviewCodec.decode(word.reviewJson).copy(mark = null))
    }

    /** Deletes the crops no record names any more. */
    private suspend fun releaseCrops(names: Collection<String?>) {
        val store = media ?: return
        names.filterNotNull().distinct().forEach { name ->
            if (dao.encounterCropReferences(name) == 0 && dao.favoriteCropReferences(name) == 0) store.delete(name)
        }
    }

    /** Words that left the notebook and the history take their encounters and crops with them. */
    private suspend fun purgeOrphanEncounters() {
        val orphans = dao.orphanEncounters()
        if (orphans.isEmpty()) return
        dao.deleteEncounters(orphans.map { it.id })
        releaseCrops(orphans.map { it.cropFileName })
    }

    suspend fun setWordFavorite(key: String, favorite: Boolean) {
        setContextualFavorite(key, favorite)
    }

    /**
     * The stored record of a word, read before [recordLookup] overwrites its
     * 上次 time, for 第 N 次查 · 上次 … (2.1.0 §8).
     */
    suspend fun lookupRecord(key: String): WordLookupEntity? = dao.word(key)

    /** One counted lookup of a word, with what a card shows of it (2.1.0 §8). */
    data class CountedLookup(
        val key: String,
        val count: Int,
        /** 第 N 次查 · 上次 …, or null for a first lookup. */
        val hint: String?,
        val isFavorite: Boolean,
        /** The lookup put a notebook word back into today's review (7.1.4): the card adds 已排进今天的复习. */
        val relookupApplied: Boolean = false
    )

    /**
     * Records one lookup of [explanation] and works out 第 N 次查 · 上次 …
     * (2.1.0 §8), as the reader's and the comic reader's cards both show it.
     * 上次 is read before the record is written, which replaces it.
     */
    suspend fun recordCountedLookup(
        explanation: WordExplanation,
        sourceBookId: String?,
        sourceBookTitle: String?,
        favorite: Boolean = false,
        encounter: EncounterInput? = null
    ): CountedLookup {
        val key = wordKey(explanation)
        val previous = lookupRecord(key)
        val written = writeLookup(explanation, sourceBookId, sourceBookTitle, favorite, counted = true, encounter = encounter)
        val recorded = written.record
        val hint = com.jerreader.shared.learning.LookupHintPolicy.hint(
            lookupCount = recorded.lookupCount,
            previousLookup = previous?.lastLookedUpAtEpochMillis?.let { calendarDay(it) },
            today = calendarDay(now())
        )
        return CountedLookup(
            key = key,
            count = recorded.lookupCount,
            hint = listOfNotNull(hint?.let { statusHint(it, recorded) }, when {
                written.relookupApplied && written.wasKnown -> com.jerreader.shared.learning.LearningLoop.relookup(true, true)
                written.relookupApplied -> "已排进今天的复习"
                else -> null
            }).joinToString(" · ").ifEmpty { null },
            isFavorite = recorded.isFavorite,
            relookupApplied = written.relookupApplied
        )
    }

    /**
     * [hint] of a card that was not in the notebook when it was written, with the
     * word's status now that 加入生词本 put it there (2.7.0 spec 1.2, as iOS `refreshHintAfterCollecting`).
     */
    suspend fun hintWithStatus(key: String, hint: String): String {
        val word = dao.word(key)?.takeIf { it.isFavorite } ?: return hint
        val title = VocabularyStatusRules.of(WordReviewCodec.decode(word.reviewJson)).title
        // A hint written for a word already in the notebook has its status.
        return if (hint.split(" · ").contains(title)) hint else statusHint(hint, word)
    }

    /** `第 3 次查 · 上次 昨天 · 学习中`: the status is appended only for a word in the notebook (2.7.0 spec 1.2). */
    private fun statusHint(hint: String, word: WordLookupEntity): String =
        if (!word.isFavorite) hint
        else "$hint · ${VocabularyStatusRules.of(WordReviewCodec.decode(word.reviewJson)).title}"


    suspend fun setContextualFavorite(key: String, favorite: Boolean): Boolean = atomic {
        val old = dao.word(key)
        if (!favorite && old?.reviewJson != null) {
            database?.sessionDao()?.save(LearningLink("pausedWord:$key", old.reviewJson))
        }
        val changed = dao.setWordFavorite(key, favorite) == 1
        dao.removeOrphanedWords()
        purgeOrphanEncounters()
        changed
    }

    suspend fun resetSchedule(key: String) = atomic {
        val word = checkNotNull(lookupRecord(key))
        val db = checkNotNull(database)
        db.learningAiDao().forgetReviewState(FsrsRows.key(FsrsRows.WORD, key))
        saveReview(key, WordReviewCodec.decode(word.reviewJson).resetSchedule())
    }

    suspend fun saveReview(key: String, state: com.jerreader.shared.learning.WordReviewState) {
        dao.updateWordReview(key, WordReviewCodec.encode(state))
    }

    suspend fun updateWordAnalysis(key: String, analysis: String, provider: String) {
        dao.updateWordAnalysis(key, analysis, provider)
    }

    suspend fun updateContextualAnalysis(snapshot: WordLookupEntity, result: com.jerreader.shared.translation.ContextExplanationResult): Boolean =
        dao.updateContextualWordAnalysis(snapshot.lookupKey, snapshot.surfaceForm, snapshot.sentenceContext,
            snapshot.sourceBookId, snapshot.lastLookedUpAtEpochMillis, snapshot.definitionsText, snapshot.reading, snapshot.partOfSpeech,
            result.explanation, result.providerIdentifier) == 1

    suspend fun removeFromHistory(key: String) {
        dao.removeWordFromHistory(key)
        dao.removeOrphanedWords()
        purgeOrphanEncounters()
    }

    suspend fun clearHistory() {
        dao.retainFavoritesOnlyInHistoryClear()
        dao.deleteUnfavoritedWords()
        purgeOrphanEncounters()
    }

    private suspend fun <T> atomic(block: suspend () -> T): T =
        if (database == null) block() else database.withTransaction { block() }

    private suspend fun findSaved(text: String, language: String, book: String?, page: Int?): TranslationFavoriteEntity? {
        val key = cardKey(text, language, book, page)
        return dao.translationFavorite(key) ?: dao.allTranslationFavorites().firstOrNull {
            it.bookId == book && it.sourceLanguage == language && it.sourceText.trim() == text.trim() &&
                (text.trim().length > 8 || it.pageIndex == page)
        }
    }

    suspend fun saveTranslationFavorite(
        sourceText: String,
        result: TranslationResult,
        bookId: String? = null,
        bookTitle: String? = null,
        locatorJson: String? = null,
        sourceKind: String = SOURCE_BOOK,
        pageIndex: Int? = null,
        regionJson: String? = null,
        cropFileName: String? = null
    ): String = atomic {
        val existing = findSaved(sourceText, result.sourceLanguage.tag, bookId, pageIndex)
        val canonical = cardKey(sourceText, result.sourceLanguage.tag, bookId, pageIndex)
        val resume = resumeKey(sourceText, result.sourceLanguage.tag, bookId, pageIndex)
        val key = existing?.favoriteKey ?: database?.sessionDao()?.value(resume) ?: canonical
        val saved = database?.sessionDao()?.value("paused:$key")
        val timestamp = now()
        dao.upsertTranslationFavorite(
            TranslationFavoriteEntity(
                favoriteKey = key,
                sourceText = sourceText,
                translatedText = result.translatedText,
                sourceLanguage = result.sourceLanguage.tag,
                targetLanguage = result.targetLanguage.tag,
                providerIdentifier = result.providerIdentifier,
                bookId = bookId,
                bookTitle = bookTitle,
                locatorJson = existing?.locatorJson ?: locatorJson,
                createdAtEpochMillis = existing?.createdAtEpochMillis ?: timestamp,
                updatedAtEpochMillis = timestamp,
                practiceJson = existing?.practiceJson,
                reviewJson = existing?.reviewJson ?: saved,
                sourceKind = existing?.sourceKind ?: sourceKind,
                pageIndex = existing?.pageIndex ?: pageIndex,
                regionJson = existing?.regionJson ?: regionJson,
                cropFileName = existing?.cropFileName ?: cropFileName
            )
        )
        // A saved translation that already had a crop does not need the new one.
        if (cropFileName != null && existing?.cropFileName != null && existing.cropFileName != cropFileName) {
            releaseCrops(listOf(cropFileName))
        }
        if (database != null && existing == null) reconcileIndependent(database, key)
        if (saved != null) database.sessionDao().remove("paused:$key")
        key
    }

    suspend fun savePractice(key: String, json: String) { dao.updatePractice(key, json) }

    suspend fun isTranslationFavorited(sourceText: String, result: TranslationResult, bookId: String? = null, page: Int? = null) =
        findSaved(sourceText, result.sourceLanguage.tag, bookId, page) != null

    suspend fun deleteTranslationFavorite(sourceText: String, result: TranslationResult, bookId: String? = null, page: Int? = null) {
        val key = findSaved(sourceText, result.sourceLanguage.tag, bookId, page)?.favoriteKey ?: return
        deleteTranslationFavorite(key)
    }

    suspend fun deleteTranslationFavorite(key: String) {
        val crop = atomic {
            val old = dao.translationFavorite(key)
            old?.reviewJson?.let { database?.sessionDao()?.save(LearningLink("paused:$key", it)) }
            if (old != null && database != null) {
                returnIndependent(database, key)
                val resume = resumeKey(old.sourceText, old.sourceLanguage, old.bookId, old.pageIndex)
                database.sessionDao().save(LearningLink(resume, key))
            }
            dao.deleteTranslationFavorite(key)
            old?.cropFileName
        }
        releaseCrops(listOf(crop))
    }

    companion object {
        const val DEFINITION_SEPARATOR = "\u001F"

        /**
         * The sentence of [context] that holds [word] (its first occurrence): the line a card's
         * word is kept with (2.7.0 spec 1.2); null when there is no context or the word is not in it.
         */
        fun sentenceAround(word: String, context: String?, language: com.jerreader.shared.domain.LanguageCode?): String? {
            if (context.isNullOrBlank() || word.isBlank()) return null
            val at = context.indexOf(word).takeIf { it >= 0 } ?: return null
            val range = com.jerreader.shared.translation.ReaderSentenceSegmenter.sentenceRange(context, at, language)
                ?: return null
            return context.substring(range.first, minOf(range.last + 1, context.length)).trim().takeIf { it.isNotEmpty() }
        }

        fun wordKey(explanation: WordExplanation): String =
            "${explanation.language.tag}|${(explanation.lemma ?: explanation.surfaceForm).trim().lowercase()}"

        /**
         * Whether the lookup sheet's record of [explanation] counts as a lookup
         * (2.1.0 §8). [cardCountedKey] is the word a one-word translation card
         * already counted, when 查词 on that card opened the sheet: the same
         * word is then not counted a second time. Any other record counts.
         */
        fun sheetLookupCounts(explanation: WordExplanation, cardCountedKey: String?): Boolean =
            cardCountedKey == null || wordKey(explanation) != cardCountedKey

        /** The local calendar day of [millis], as 上次 compares days. */
        fun calendarDay(millis: Long): com.jerreader.shared.learning.CalendarDay {
            val calendar = java.util.Calendar.getInstance().apply { timeInMillis = millis }
            return com.jerreader.shared.learning.CalendarDay(
                year = calendar.get(java.util.Calendar.YEAR),
                month = calendar.get(java.util.Calendar.MONTH) + 1,
                day = calendar.get(java.util.Calendar.DAY_OF_MONTH)
            )
        }

        // Keep the book id separate from the hash. Cancelled source text is not needed on restore.
        fun resumeKey(source: String, language: String, book: String?, page: Int?): String =
            "resume:" + book.orEmpty() + ":" + cardKey(source, language, null, page)

        fun cardKey(source: String, language: String, book: String?, page: Int?): String {
            val text = java.text.Normalizer.normalize(source.trim(), java.text.Normalizer.Form.NFC)
            val place = if (text.length <= 8) page else null
            return translationKey(text, language, "sentence:$book:$place")
        }

        fun translationKey(source: String, translated: String, target: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("$source\u001F$translated\u001F$target".encodeToByteArray())
            return digest.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        }
    }
}

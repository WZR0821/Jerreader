package com.jerreader.android.ui

import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.android.learning.WordReviewCodec
import com.jerreader.shared.domain.BookFormat
import com.jerreader.shared.learning.VocabularyStatus
import com.jerreader.shared.learning.VocabularyStatusRules
import com.jerreader.shared.library.LibraryBook
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

// 2.7.0 学习页「今天」背后的数据整理，是 iOS LearningOverview.swift 今天部分的对应实现。
// 纯规则（可单测）在前，读仓库的构造器在后；这个文件不碰 Compose。

/**
 * What 今天's review card says (SPEC §7.2): the ring is reviewed ÷ (reviewed + due + new still
 * allowed today), the small line 到期 X · 新 Y, and one button that is greyed out at 0.
 */
data class LearningTodaySummary(
    val reviewed: Int = 0,
    val due: Int = 0,
    val new: Int = 0,
    /** The cards of the next review group (`reviewSession`), what the button counts. */
    val sessionCount: Int = 0,
    val relearning: Int = 0
) {
    val total: Int get() = com.jerreader.shared.learning.LearningSessionRules.total(reviewed, due, new, relearning)

    val fraction: Float get() = if (total > 0) minOf(reviewed.toFloat() / total, 1f) else 0f

    val hasWork: Boolean get() = sessionCount > 0

    val buttonTitle: String get() = if (hasWork) "开始复习 · $sessionCount" else "今天的做完了"

    val detail: String get() = "到期 $due · 新 $new"

    companion object {
        fun of(counts: LearningRecordRepository.ReviewCounts, reviewedToday: Int, sessionCount: Int) =
            LearningTodaySummary(reviewedToday, counts.due, counts.new, sessionCount)
    }
}

/** 最近收下 (SPEC §7.2). */
object LearningRecentRules {
    /** "查过多次、还没收": looked up at two or more different places in the last 7 days. */
    const val REPEATED_WINDOW_DAYS = 7
    const val REPEATED_MINIMUM_PLACES = 2

    data class Sighting(val lookupKey: String, val lastSeenAtMillis: Long)

    /**
     * The keys met at [REPEATED_MINIMUM_PLACES] or more places (one sighting per place) in the
     * window, the most places first, then by key.
     */
    fun repeatedKeys(
        sightings: List<Sighting>,
        nowMillis: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): List<String> {
        val from = Instant.ofEpochMilli(nowMillis).atZone(zone).minusDays(REPEATED_WINDOW_DAYS.toLong())
            .toInstant().toEpochMilli()
        val counts = LinkedHashMap<String, Int>()
        for (sighting in sightings) {
            if (sighting.lastSeenAtMillis >= from && sighting.lastSeenAtMillis <= nowMillis + 60_000L) {
                counts[sighting.lookupKey] = (counts[sighting.lookupKey] ?: 0) + 1
            }
        }
        return counts.entries
            .filter { it.value >= REPEATED_MINIMUM_PLACES }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key }
    }

    data class Candidate(
        val id: String,
        /** When the word came into the notebook, as far as it is known: the later of its first and its last lookup. */
        val stampMillis: Long,
        val isNew: Boolean
    )

    /**
     * The words collected after the last review: never answered, stamped after [lastReviewAtMillis]
     * (null: every new word), the latest first.
     */
    fun newlyCollected(candidates: List<Candidate>, lastReviewAtMillis: Long?): List<Candidate> =
        candidates
            .filter { it.isNew && it.stampMillis > (lastReviewAtMillis ?: Long.MIN_VALUE) }
            .sortedWith(compareByDescending<Candidate> { it.stampMillis }.thenByDescending { it.id })
}

data class LearningWordTag(val lookupKey: String, val text: String)

/** One row of 在读. [due] is 待复习 N, [total] is 词句 M, [canPractice]: 练这本 has a card to show. */
data class ReadingBookRow(
    val book: LibraryBook,
    val due: Int,
    val total: Int,
    val canPractice: Boolean
) {
    val isComic: Boolean get() = book.sourceFormat.equals(BookFormat.COMIC_SOURCE_FORMAT, ignoreCase = true)

    /** The reading progress as the whole percent shown after the title. */
    val progressPercent: Int get() = (book.lastReadProgress * 100).roundToInt().coerceIn(0, 100)

    /** `待复习 N · 词句 M` */
    val summaryLine: String get() = "待复习 $due · 词句 $total"
}

data class LearningOverview(
    val firstCard: String = "",
    val firstBook: String = "",
    val summary: LearningTodaySummary = LearningTodaySummary(),
    val books: List<ReadingBookRow> = emptyList(),
    /** 新收 N: words and saved sentences collected since the last review. */
    val newlyCollectedCount: Int = 0,
    val newTags: List<LearningWordTag> = emptyList(),
    val repeatedCount: Int = 0,
    val repeatedTags: List<LearningWordTag> = emptyList(),
    val notebookWordCount: Int = 0,
    val notebookSentenceCount: Int = 0,
    val knownWordCount: Int = 0,
    /** Nothing collected at all: 今天 shows its guide card. */
    val isEmpty: Boolean = true
) {
    /** 词句本 N: the notebook's words and saved sentences together. */
    val notebookTotal: Int get() = notebookWordCount + notebookSentenceCount
}

object LearningOverviewBuilder {
    const val MAX_BOOKS = 3
    const val MAX_TAGS = 6

    /**
     * Reads the counts, the next review group and the books' numbers from [repository], and the rest
     * from the snapshots the screen already holds ([words] is every lookup record, history included).
     * It reads the database and decodes every review state: call it off the main thread.
     */
    suspend fun build(
        repository: LearningRecordRepository,
        books: List<LibraryBook>,
        words: List<WordLookupEntity>,
        sentences: List<TranslationFavoriteEntity>,
        encounters: List<WordEncounterEntity>,
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): LearningOverview {
        // The book read last comes first in a review group; books never opened come after.
        val bookOrder = books.sortedByDescending { it.lastOpenedAtEpochMillis ?: Long.MIN_VALUE }.map { it.id }
        val counts = repository.reviewCounts(nowMillis = nowMillis)
        val session = repository.reviewSession(null, bookOrder, nowMillis)
        val rows = books
            .filter { it.lastOpenedAtEpochMillis != null }
            .sortedByDescending { it.lastOpenedAtEpochMillis }
            .take(MAX_BOOKS)
            .map { book ->
                ReadingBookRow(
                    book = book,
                    due = repository.dueWordCount(book.id, nowMillis) + repository.dueFavoriteCount(book.id, nowMillis),
                    total = repository.bookLearningTotal(book.id),
                    canPractice = repository.reviewSession(book.id, bookOrder, nowMillis).isNotEmpty()
                )
            }
        val first = session.firstOrNull()
        val word = words.firstOrNull { it.lookupKey == first?.id }
        val sentence = sentences.firstOrNull { it.favoriteKey == first?.id }
        return assemble(words, sentences, encounters, rows, counts, session.size, nowMillis, zone,
            repository.suspendedReviews().map { it.value }).copy(
            firstCard = word?.surfaceForm ?: sentence?.sourceText.orEmpty(),
            firstBook = word?.sourceBookTitle ?: sentence?.bookTitle.orEmpty()
        )
    }

    /** The pure part: everything except what [LearningRecordRepository] answers. */
    fun assemble(
        words: List<WordLookupEntity>,
        sentences: List<TranslationFavoriteEntity>,
        encounters: List<WordEncounterEntity>,
        books: List<ReadingBookRow>,
        counts: LearningRecordRepository.ReviewCounts,
        sessionCount: Int,
        nowMillis: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        retired: List<String> = emptyList()
    ): LearningOverview {
        val favorites = words.filter { it.isFavorite && !it.lookupKey.startsWith("demo|") }
        val wordStates = favorites.associate { it.lookupKey to WordReviewCodec.decode(it.reviewJson) }
        val sentenceStates = sentences.map { WordReviewCodec.decode(it.reviewJson) }

        val startOfDay = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
            .atStartOfDay(zone).toInstant().toEpochMilli()
        // Answers are appended in time order, so the last one is the latest.
        val inactive = words.filter { !it.isFavorite && !it.lookupKey.startsWith("demo|") }.map { it.reviewJson } + retired
        val lastAnswers = (wordStates.values + sentenceStates + inactive.map(WordReviewCodec::decode)).mapNotNull { it.history.lastOrNull()?.at }
        val reviewedToday = lastAnswers.count { it >= startOfDay }
        val summary = LearningTodaySummary.of(counts, reviewedToday, sessionCount).copy(
            relearning = (wordStates.values + sentenceStates).count {
                it.isDue(nowMillis) && (it.history.lastOrNull()?.at ?: Long.MIN_VALUE) >= startOfDay
            })

        val known = favorites.count { VocabularyStatusRules.of(wordStates.getValue(it.lookupKey)) == VocabularyStatus.KNOWN }

        // 最近收下
        val lastReviewAt = lastAnswers.maxOrNull()
        val candidates = favorites.map {
            LearningRecentRules.Candidate(
                id = it.lookupKey,
                stampMillis = maxOf(it.createdAtEpochMillis, it.lastLookedUpAtEpochMillis),
                // iOS: never answered and still in the review queue (not paused, known or ignored).
                isNew = wordStates.getValue(it.lookupKey).let { state -> state.isNew && reviewStateInQueue(state) }
            )
        }
        val collected = LearningRecentRules.newlyCollected(candidates, lastReviewAt)
        val freshSentences = sentences.count { it.createdAtEpochMillis > (lastReviewAt ?: Long.MIN_VALUE) }
        val byKey = favorites.associateBy { it.lookupKey }
        val newTags = collected.take(MAX_TAGS).mapNotNull { candidate ->
            byKey[candidate.id]?.let { LearningWordTag(it.lookupKey, it.surfaceForm) }
        }

        val notCollected = words.filter { !it.isFavorite }.associateBy { it.lookupKey }
        val repeated = LearningRecentRules.repeatedKeys(
            encounters.filter { it.lookupKey in notCollected }
                .map { LearningRecentRules.Sighting(it.lookupKey, it.lastSeenAtEpochMillis) },
            nowMillis, zone
        )
        val repeatedTags = repeated.take(MAX_TAGS).mapNotNull { key ->
            notCollected[key]?.let { LearningWordTag(it.lookupKey, it.surfaceForm) }
        }

        return LearningOverview(
            summary = summary,
            books = books,
            newlyCollectedCount = collected.size + freshSentences,
            newTags = newTags,
            repeatedCount = repeated.size,
            repeatedTags = repeatedTags,
            notebookWordCount = favorites.size,
            notebookSentenceCount = sentences.size,
            knownWordCount = known,
            isEmpty = favorites.isEmpty() && sentences.isEmpty()
        )
    }
}

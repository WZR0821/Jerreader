package com.jerreader.android.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.android.learning.FakeLearningDao
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.android.learning.WordReviewCodec
import com.jerreader.shared.learning.IntroducedToday
import com.jerreader.shared.learning.ReviewAnswer
import com.jerreader.shared.learning.WordReviewState
import com.jerreader.shared.library.LibraryBook
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 2.7.0 学习页 › 今天: the rules behind the screen (iOS `LearningOverviewTests`), then the builder against
 * an in-memory DAO.
 */
class LearningOverviewTest {
    private val day = 86_400_000L
    // 2027-01-15 08:00 UTC: an hour ago is still today, a day ago is not.
    private val now = 1_800_000_000_000L
    private val utc = ZoneId.of("UTC")
    private val store = FakeLearningDao()
    private lateinit var repository: LearningRecordRepository

    @Before fun setUp() {
        repository = LearningRecordRepository(store.dao, now = { now }, zone = { utc })
    }

    // MARK: 今天的数字

    @Test fun summaryRingIsReviewedOverReviewedPlusDuePlusNew() {
        val counts = LearningRecordRepository.ReviewCounts(
            dueWords = 2, dueSentences = 1, newWords = 3, newSentences = 1, introducedToday = IntroducedToday()
        )
        val summary = LearningTodaySummary.of(counts, reviewedToday = 3, sessionCount = 5)
        assertEquals(3, summary.reviewed)
        assertEquals(3, summary.due)
        assertEquals(4, summary.new)
        assertEquals(10, summary.total)
        assertEquals(0.3f, summary.fraction, 0.0001f)
        assertEquals("到期 3 · 新 4", summary.detail)
        assertEquals("开始复习 · 5", summary.buttonTitle)
        assertTrue(summary.hasWork)
    }

    @Test fun summaryAtZeroSaysTheDayIsDoneAndTheRingIsEmptyWithoutWork() {
        val empty = LearningTodaySummary()
        assertEquals(0f, empty.fraction, 0f)
        assertFalse(empty.hasWork)
        assertEquals("今天的做完了", empty.buttonTitle)
        val done = LearningTodaySummary(reviewed = 4)
        assertEquals(1f, done.fraction, 0.0001f)
        assertEquals("今天的做完了", done.buttonTitle)
        assertEquals("到期 0 · 新 0", done.detail)
    }

    @Test fun repeatedLookupsNeedTwoPlacesInTheLastWeek() {
        val sightings = listOf(
            LearningRecentRules.Sighting("ja|a", now - 1 * day),
            LearningRecentRules.Sighting("ja|a", now - 3 * day),
            LearningRecentRules.Sighting("ja|b", now - 1 * day),
            LearningRecentRules.Sighting("ja|b", now - 9 * day),
            LearningRecentRules.Sighting("ja|c", now - 2 * day),
            LearningRecentRules.Sighting("ja|c", now - 3 * day),
            LearningRecentRules.Sighting("ja|c", now - 4 * day)
        )
        assertEquals(listOf("ja|c", "ja|a"), LearningRecentRules.repeatedKeys(sightings, now, utc))
    }

    @Test fun newlyCollectedAreTheNeverAnsweredOnesAfterTheLastReview() {
        val fresh = LearningRecentRules.Candidate("fresh", now - 3_600_000L, isNew = true)
        val older = LearningRecentRules.Candidate("older", now - 3 * day, isNew = true)
        val answered = LearningRecentRules.Candidate("answered", now, isNew = false)
        val lastReview = now - day
        assertEquals(
            listOf("fresh"),
            LearningRecentRules.newlyCollected(listOf(older, answered, fresh), lastReview).map { it.id }
        )
        assertEquals(
            listOf("fresh", "older"),
            LearningRecentRules.newlyCollected(listOf(older, answered, fresh), null).map { it.id }
        )
    }

    // MARK: 构造器

    private fun book(id: String, title: String, opened: Long?, comic: Boolean = false, progress: Double = 0.0) = LibraryBook(
        id = id, title = title, author = null, language = "ja", publicationFileName = "$id.epub", coverFileName = null,
        fingerprint = "fp-$id", fileSize = 1, publicationLastModified = 0, importedAtEpochMillis = 0,
        lastOpenedAtEpochMillis = opened, locatorJson = null, preferencesJson = null,
        sourceFormat = if (comic) "comic" else "epub", lastReadProgress = progress
    )

    private fun word(
        surface: String, review: WordReviewState? = null, book: String? = null, favorite: Boolean = true,
        createdAt: Long = now - 10 * day
    ) = WordLookupEntity(
        lookupKey = "ja|$surface", surfaceForm = surface, lemma = null, reading = null, language = "ja",
        partOfSpeech = null, definitionsText = "意味", inflectionNote = null, usageNote = null, aiAnalysis = null,
        aiProviderIdentifier = null, sentenceContext = null, sourceBookId = book, sourceBookTitle = book?.let { "书" },
        providerIdentifier = "mock", lookupCount = 1, createdAtEpochMillis = createdAt,
        lastLookedUpAtEpochMillis = createdAt, isFavorite = favorite, isInHistory = true,
        reviewJson = review?.let(WordReviewCodec::encode)
    )

    private fun meet(word: WordLookupEntity, book: String, sentence: String, at: Long) = WordEncounterEntity(
        id = "${word.lookupKey}@$book@$sentence", encounterKey = "${word.lookupKey}@$book@$sentence",
        lookupKey = word.lookupKey, bookId = book, bookTitle = "书", sourceKind = "book", isSoundEffect = false,
        sentence = sentence, translation = null, locatorJson = "{}", pageIndex = null, regionJson = null,
        cropFileName = null, firstSeenAtEpochMillis = at, lastSeenAtEpochMillis = at, seenCount = 1,
        surface = word.surfaceForm
    )

    private fun sentence(key: String, book: String?, review: WordReviewState? = null, createdAt: Long = now - 60_000L) =
        TranslationFavoriteEntity(
            favoriteKey = key, sourceText = "文。", translatedText = "句。", sourceLanguage = "ja",
            targetLanguage = "zh-Hans", providerIdentifier = "mock", bookId = book, bookTitle = book?.let { "书" },
            locatorJson = null, createdAtEpochMillis = createdAt, updatedAtEpochMillis = createdAt,
            reviewJson = review?.let(WordReviewCodec::encode)
        )

    private fun put(vararg words: WordLookupEntity) = words.forEach { store.words[it.lookupKey] = it }

    private fun overview(books: List<LibraryBook>) = runBlocking {
        LearningOverviewBuilder.build(
            repository, books, store.words.values.toList(), store.favorites.values.toList(),
            store.encounters.values.toList(), now, utc
        )
    }

    @Test fun overviewCountsDueAndNewAndListsTheBooksBeingRead() {
        val eat = word(
            "食べる", book = "b1",
            review = WordReviewState(step = 1, dueAt = now - day, answers = listOf(ReviewAnswer(now - 2 * day, true)))
        )
        val hesitate = word("躊躇う", book = "b1")
        val heartbeat = word("ドキドキ", book = "b2")
        put(eat, hesitate, heartbeat)
        listOf(
            meet(eat, "b1", "毎朝、ご飯を食べる。", now - 2 * day),
            meet(hesitate, "b1", "躊躇わず走った。", now - 3_600_000L),
            meet(heartbeat, "b2", "ドキドキ", now - 7_200_000L)
        ).forEach { store.encounters[it.id] = it }
        store.favorites["k"] = sentence("k", "b1")
        val shelf = listOf(
            book("b3", "没打开过", null),
            book("b2", "漫", now - 3_600_000L, comic = true, progress = 0.15),
            book("b1", "本", now - 60_000L, progress = 0.42)
        )

        val result = overview(shelf)
        assertFalse(result.isEmpty)
        assertEquals(1, result.summary.due)
        assertEquals(3, result.summary.new)
        assertEquals(4, result.summary.sessionCount)
        assertEquals("开始复习 · 4", result.summary.buttonTitle)
        assertEquals(0, result.summary.reviewed)
        assertEquals(listOf("本", "漫"), result.books.map { it.book.title })
        assertEquals(1, result.books[0].due)
        assertEquals(3, result.books[0].total)
        assertEquals("待复习 1 · 词句 3", result.books[0].summaryLine)
        assertTrue(result.books[0].canPractice)
        assertFalse(result.books[0].isComic)
        assertEquals(42, result.books[0].progressPercent)
        assertEquals(0, result.books[1].due)
        assertEquals(1, result.books[1].total)
        assertTrue(result.books[1].isComic)
        assertEquals(3, result.notebookWordCount)
        assertEquals(1, result.notebookSentenceCount)
        assertEquals(4, result.notebookTotal)
        // Looked up long ago and never reviewed, and the review of two days ago was before the sentence.
        assertEquals(1, result.newlyCollectedCount)
        assertTrue(result.newTags.isEmpty())
    }

    @Test fun emptyStoreShowsTheGuide() {
        val result = overview(emptyList())
        assertTrue(result.isEmpty)
        assertEquals(0, result.summary.sessionCount)
        assertFalse(result.summary.hasWork)
        assertEquals("今天的做完了", result.summary.buttonTitle)
    }

    @Test fun aBookWithNothingDueOrNewCannotBePracticed() {
        val answered = word(
            "静か", book = "b1",
            review = WordReviewState(step = 2, dueAt = now + 5 * day, answers = listOf(ReviewAnswer(now - 3_600_000L, true)))
        )
        put(answered)
        meet(answered, "b1", "静かな夜だった。", now - 4 * day).let { store.encounters[it.id] = it }
        val result = overview(listOf(book("b1", "本", now - 60_000L)))
        val row = result.books.single()
        assertEquals(0, row.due)
        assertEquals(1, row.total)
        assertFalse(row.canPractice)
        assertEquals(0, result.summary.sessionCount)
        // The one answer was given an hour ago, today: the ring is full.
        assertEquals(1, result.summary.reviewed)
        assertEquals(1f, result.summary.fraction, 0.0001f)
    }

    @Test fun onlyAnswersOfTodayCountAsReviewedToday() {
        val today = word("今日", review = WordReviewState(step = 1, dueAt = now + day, answers = listOf(ReviewAnswer(now - 3_600_000L, true))))
        val yesterday = word("昨日", review = WordReviewState(step = 1, dueAt = now + day, answers = listOf(ReviewAnswer(now - day, true))))
        put(today, yesterday)
        store.favorites["k"] = sentence("k", null, WordReviewState(step = 1, dueAt = now + day, answers = listOf(ReviewAnswer(now - 60_000L, false))))
        assertEquals(2, overview(emptyList()).summary.reviewed)
    }

    @Test fun repeatedLookupsOfAWordNotCollectedAreOffered() {
        val vague = word("曖昧", book = "b1", favorite = false)
        put(vague)
        listOf(
            meet(vague, "b1", "曖昧な返事。", now - 2 * day),
            meet(vague, "b1", "曖昧な態度。", now - 3_600_000L)
        ).forEach { store.encounters[it.id] = it }
        val result = overview(listOf(book("b1", "本", now - 60_000L)))
        assertEquals(1, result.repeatedCount)
        assertEquals(listOf("曖昧"), result.repeatedTags.map { it.text })
        assertTrue("a word that is not collected is not in the notebook", result.isEmpty)
        put(vague.copy(isFavorite = true))
        assertEquals(0, overview(emptyList()).repeatedCount)
    }

    @Test fun newlyCollectedWordsAreListedLatestFirst() {
        val old = word("古い", createdAt = now - 5 * day)
        val fresh = word("新しい", createdAt = now - 3_600_000L)
        val latest = word("最近", createdAt = now - 60_000L)
        val answered = word("答え", review = WordReviewState(step = 1, dueAt = now + day, answers = listOf(ReviewAnswer(now - 2 * day, true))), createdAt = now - 6 * day)
        put(old, fresh, latest, answered)
        val result = overview(emptyList())
        // The last review was two days ago: 古い came before it, the other two after.
        assertEquals(2, result.newlyCollectedCount)
        assertEquals(listOf("最近", "新しい"), result.newTags.map { it.text })
    }

    // MARK: 共用的小件

    @Test fun seenLineSaysHowManyBooksAndTimes() {
        assertEquals("在 2 本书里见过 5 次", learningSeenLine(bookCount = 2, seenTotal = 5))
        assertEquals("在 1 本书里见过 1 次", learningSeenLine(bookCount = 0, seenTotal = 1))
        assertNull(learningSeenLine(bookCount = 0, seenTotal = 0))
    }

    @Test fun theWordIsTintedWhereItWasWrittenOrBoldWhereItIsFound() {
        val tinted = learningHighlighted("躊躇わず走り出した。", "躊躇わ", "躊躇う")
        assertEquals(1, tinted.spanStyles.size)
        assertEquals(0, tinted.spanStyles[0].start)
        assertEquals(3, tinted.spanStyles[0].end)
        assertNotEquals(Color.Unspecified, tinted.spanStyles[0].item.background)
        assertNull(tinted.spanStyles[0].item.fontWeight)

        val bold = learningHighlighted("毎朝、ご飯を食べる。", null, "食べる")
        assertEquals(1, bold.spanStyles.size)
        assertEquals(6, bold.spanStyles[0].start)
        assertEquals(9, bold.spanStyles[0].end)
        assertEquals(FontWeight.Bold, bold.spanStyles[0].item.fontWeight)
        assertEquals(Color.Unspecified, bold.spanStyles[0].item.background)

        // A surface the sentence does not hold falls back to the word itself.
        val fallback = learningHighlighted("毎朝、ご飯を食べる。", "食べた", "食べる")
        assertEquals(listOf(6), fallback.spanStyles.map { it.start })

        val plain = learningHighlighted("猫がいる。", null, "犬")
        assertTrue(plain.spanStyles.isEmpty())
        assertEquals("猫がいる。", plain.text)
    }

    @Test fun theBarKeepsItsFourStatesInOrder() {
        assertEquals(
            listOf("新词", "学习中", "熟悉", "已掌握"),
            learningStatusBarOrder.map { it.title }
        )
    }
}

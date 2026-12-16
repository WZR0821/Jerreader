package com.jerreader.android.ui

import com.jerreader.android.data.SOURCE_BOOK
import com.jerreader.android.data.SOURCE_COMIC
import com.jerreader.android.data.TranslationFavoriteEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.shared.learning.MARK_IGNORED
import com.jerreader.shared.learning.MARK_KNOWN
import com.jerreader.shared.learning.ReviewGrade
import com.jerreader.shared.learning.ReviewLimits
import com.jerreader.shared.learning.VocabularyStatus
import com.jerreader.shared.learning.WordReviewState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/** The rules behind 复习 (2.7.0 spec 7.2): the modes' limits, the tally and the finished page, which card opens where. */
class LearningReviewSessionLogicTest {
    @Test fun eachModeLimitsTheGroupToItsKind() {
        assertEquals(ReviewLimits(), ReviewMode.MIXED.limits)
        assertEquals(0, ReviewMode.WORDS.limits.sentences)
        assertEquals(0, ReviewMode.WORDS.limits.newSentences)
        assertEquals(10, ReviewMode.WORDS.limits.words)
        assertEquals(0, ReviewMode.SENTENCES.limits.words)
        assertEquals(0, ReviewMode.SENTENCES.limits.newWords)
        assertEquals(10, ReviewMode.SENTENCES.limits.sentences)
        assertEquals(5, ReviewMode.SENTENCES.limits.newSentences)
        assertEquals("词语复习", ReviewMode.WORDS.title)
        assertEquals("句子与台词复习", ReviewMode.SENTENCES.title)
    }

    @Test fun theTallyCountsEachGrade() {
        var tally = ReviewTally()
        tally = tally.add(ReviewGrade.KNOWN).add(ReviewGrade.KNOWN).add(ReviewGrade.FUZZY).add(ReviewGrade.UNKNOWN)
        assertEquals(ReviewTally(unknown = 1, fuzzy = 1, known = 2), tally)
        assertEquals("本组 4 张 · 认识 2 · 模糊 1 · 不认识 1", reviewResultLine(4, tally))
        assertEquals("今天的做完了", reviewResultLine(0, ReviewTally()))
    }

    @Test fun continueReadingPicksTheBookWithMostCardsThatIsStillOnTheShelf() {
        val shelf = setOf("b1", "b2")
        assertEquals("b2", reviewContinueBookId(mapOf("b1" to 2, "b2" to 5, "gone" to 9), shelf))
        assertEquals("a tie goes to the smaller id", "b1", reviewContinueBookId(mapOf("b2" to 3, "b1" to 3), shelf))
        assertNull(reviewContinueBookId(mapOf("gone" to 4), shelf))
        assertNull(reviewContinueBookId(emptyMap(), shelf))
    }

    @Test fun aMarkedOrPausedItemLeavesTheQueue() {
        assertTrue(reviewStateInQueue(WordReviewState()))
        assertFalse(reviewStateInQueue(WordReviewState(paused = true)))
        assertFalse(reviewStateInQueue(WordReviewState(mark = MARK_KNOWN)))
        assertFalse(reviewStateInQueue(WordReviewState(mark = MARK_IGNORED)))
        assertTrue(reviewStateInQueue(WordReviewState(mark = "other")))
    }

    private fun word() = WordLookupEntity(
        lookupKey = "ja|a", surfaceForm = "a", lemma = null, reading = null, language = "ja", partOfSpeech = null,
        definitionsText = "x", inflectionNote = null, usageNote = null, aiAnalysis = null, aiProviderIdentifier = null,
        sentenceContext = null, sourceBookId = null, sourceBookTitle = null, providerIdentifier = "t", lookupCount = 1,
        createdAtEpochMillis = 0, lastLookedUpAtEpochMillis = 0, isFavorite = true, isInHistory = true
    )

    private fun encounter(bookId: String?, locator: String?, page: Int? = null, region: String? = null) = WordEncounterEntity(
        id = "e", encounterKey = "k", lookupKey = "ja|a", bookId = bookId, bookTitle = "书", sourceKind = SOURCE_BOOK,
        isSoundEffect = false, sentence = "s", translation = null, locatorJson = locator, pageIndex = page,
        regionJson = region, cropFileName = null, firstSeenAtEpochMillis = 0, lastSeenAtEpochMillis = 0, seenCount = 1
    )

    @Test fun aWordCardOpensItsEncountersPlaceOnlyWhenTheBookIsOnTheShelf() {
        val shelf = setOf("b1")
        fun card(encounter: WordEncounterEntity?) =
            ReviewCard("ja|a", ReviewSubject.Word(word()), encounter, VocabularyStatus.NEW, encounter?.bookId)
        assertEquals(
            ReviewOpenTarget("b1", "{}", "{\"x\":0.1}", 2),
            reviewOpenTarget(card(encounter("b1", "{}", 2, "{\"x\":0.1}")), shelf)
        )
        assertNull("a word with no encounter has nowhere to go", reviewOpenTarget(card(null), shelf))
        assertNull("no saved place", reviewOpenTarget(card(encounter("b1", null)), shelf))
        assertNull("the book is gone", reviewOpenTarget(card(encounter("b2", "{}")), shelf))
        assertNull(reviewOpenTarget(card(encounter(null, "{}")), shelf))
    }

    @Test fun aSentenceCardOpensAComicPageWithItsRegion() {
        val favorite = TranslationFavoriteEntity(
            favoriteKey = "f", sourceText = "台词", translatedText = "译", sourceLanguage = "ja", targetLanguage = "zh-Hans",
            providerIdentifier = "t", bookId = "c1", bookTitle = "漫", locatorJson = "{\"page\":2}", createdAtEpochMillis = 0,
            updatedAtEpochMillis = 0, sourceKind = SOURCE_COMIC, pageIndex = 2, regionJson = "{\"x\":0.1,\"y\":0.2,\"w\":0.3,\"h\":0.4}",
            cropFileName = "c.jpg"
        )
        val card = ReviewCard("f", ReviewSubject.Sentence(favorite), null, VocabularyStatus.NEW, "c1")
        val target = reviewOpenTarget(card, setOf("c1"))
        assertEquals(ReviewOpenTarget("c1", "{\"page\":2}", "{\"x\":0.1,\"y\":0.2,\"w\":0.3,\"h\":0.4}", 2), target)
        val stale = card.copy(subject = ReviewSubject.Sentence(favorite.copy(locatorJson = "{\"page\":27}")))
        val source = requireNotNull(reviewOpenTarget(stale, setOf("c1")))
        assertEquals("{\"page\":2}", learningComicLocator(source.locatorJson, source.page))
        assertEquals(target?.regionJson, source.regionJson)
        assertNull(reviewOpenTarget(card, emptySet()))
    }
}

package com.jerreader.android.learning

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.ReviewGrade
import com.jerreader.shared.learning.WordReviewState
import com.jerreader.shared.lexical.WordExplanation
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.7.0: what the lookup sheet and the card's hint learn from 再查反馈 and from collecting the word. */
class LookupFeedbackTest {
    private val day = 86_400_000L
    private val start = 1_780_000_000_000L
    private var clock = start
    private val store = FakeLearningDao()
    private val repository = LearningRecordRepository(store.dao, { clock }, null) { ZoneId.of("UTC") }

    private fun word() =
        WordExplanation("食べる", "食べる", "たべる", LanguageCode.JAPANESE, "动词", listOf("吃"),
            sentenceContext = "パンを食べる。", providerIdentifier = "mock-offline")

    @Test fun theSheetsRecordSaysWhenALaterDaysLookupPutTheWordBackIntoReview() = runBlocking {
        val key = LearningRecordRepository.wordKey(word())
        repository.recordLookup(word(), favorite = true)
        val state = WordReviewState().grade(ReviewGrade.KNOWN, start).grade(ReviewGrade.KNOWN, start)
        store.words[key] = store.words.getValue(key).copy(reviewJson = WordReviewCodec.encode(state))
        // The same day: nothing changes.
        assertFalse(repository.recordLookupWithFeedback(word()).relookupApplied)
        clock += 2 * day
        val later = repository.recordLookupWithFeedback(word())
        assertTrue(later.relookupApplied)
        assertEquals(key, later.record.lookupKey)
        assertEquals(clock, WordReviewCodec.decode(store.words.getValue(key).reviewJson).dueAt)
        // Not counted (the card counted this word already): no feedback.
        clock += 2 * day
        assertFalse(repository.recordLookupWithFeedback(word(), counted = false).relookupApplied)
    }

    @Test fun aWordNotInTheNotebookNeverGetsTheFeedback() = runBlocking {
        repository.recordLookup(word())
        clock += 2 * day
        assertFalse(repository.recordLookupWithFeedback(word()).relookupApplied)
    }

    @Test fun theHintTakesTheStatusOnceTheWordIsCollected() = runBlocking {
        val key = LearningRecordRepository.wordKey(word())
        repository.recordLookup(word())
        clock += day
        val hint = repository.recordCountedLookup(word(), "b1", "书").hint!!
        assertFalse(hint.contains("新词"))
        // 加入生词本 on the card only stars the record; the hint follows.
        repository.setWordFavorite(key, true)
        assertEquals("$hint · 新词", repository.hintWithStatus(key, hint))
        // Asked again, or for a hint that has its status already, it is not added twice.
        assertEquals("$hint · 新词", repository.hintWithStatus(key, "$hint · 新词"))
        // A word that is not there keeps its hint.
        assertEquals(hint, repository.hintWithStatus("ja|nobody", hint))
    }
}

package com.jerreader.android.reader

import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.data.WordLookupEntity
import com.jerreader.android.learning.LearningRecordRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 上次：意思 · 原句 on the word window (2.10.0 R3 第一组补齐). */
class WordWindowExtrasTest {
    private val separator = LearningRecordRepository.DEFINITION_SEPARATOR

    private fun record(favorite: Boolean, reviewJson: String? = null) = WordLookupEntity(
        lookupKey = "ja|散歩", surfaceForm = "散歩", lemma = "散歩", reading = "さんぽ", language = "ja", partOfSpeech = null,
        definitionsText = "散步" + separator + "闲逛", inflectionNote = null, usageNote = null, aiAnalysis = null, aiProviderIdentifier = null,
        sentenceContext = null, sourceBookId = null, sourceBookTitle = null, providerIdentifier = "mock", lookupCount = 2,
        createdAtEpochMillis = 1, lastLookedUpAtEpochMillis = 2, isFavorite = favorite, isInHistory = true, reviewJson = reviewJson
    )

    private fun encounter(key: String, sentence: String?, seen: Long) = WordEncounterEntity(
        id = "id-$key", encounterKey = key, lookupKey = "ja|散歩", bookId = "b", bookTitle = "书", sourceKind = "book", isSoundEffect = false,
        sentence = sentence, translation = null, locatorJson = null, pageIndex = null, regionJson = null, cropFileName = null,
        firstSeenAtEpochMillis = seen, lastSeenAtEpochMillis = seen, seenCount = 1
    )

    @Test fun theNewestOtherSentenceIsPickedAndTheOneHereSkipped() {
        val encounters = listOf(encounter("a", "朝 早く、散歩。", 10), encounter("b", "公園を散歩した。", 30), encounter("c", "ここで  散歩した。", 20))
        assertEquals("公園を散歩した。", WordWindowExtras.otherSentence(encounters, "朝の散歩。"))
        // The newest is the sentence here: the next newest is shown, with its white space made single.
        assertEquals("ここで 散歩した。", WordWindowExtras.otherSentence(encounters, "公園を散歩した。"))
        assertNull(WordWindowExtras.otherSentence(listOf(encounter("a", "同じ  文。", 1)), "同じ 文。"))
        assertNull(WordWindowExtras.otherSentence(listOf(encounter("a", null, 1), encounter("b", "  ", 2)), "x"))
    }

    @Test fun aFavoriteWordGetsMeaningAndSentence() {
        val line = WordWindowExtras.previousLine(record(true), listOf(encounter("b", "公園を散歩した。", 30)), "朝の散歩。")
        assertEquals("上次：散步 · 公園を散歩した。", line)
    }

    @Test fun aWordNotBeingLearnedGetsNoRow() {
        val other = listOf(encounter("b", "公園を散歩した。", 30))
        assertNull(WordWindowExtras.previousLine(record(false), other, "朝の散歩。"))
        // A known mark takes the row away.
        assertNull(WordWindowExtras.previousLine(record(true, """{"mark":"known"}"""), other, "朝の散歩。"))
        // No other place, no row.
        assertNull(WordWindowExtras.previousLine(record(true), listOf(encounter("a", "朝の散歩。", 5)), "朝の散歩。"))
    }

    @Test fun theFirstMeaningIsTheRecordsFirst() {
        assertEquals("散步", WordWindowExtras.firstMeaning(record(true)))
    }
}

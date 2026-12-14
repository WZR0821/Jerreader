package com.jerreader.shared.ui

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.LemmaConfidence
import com.jerreader.shared.lexical.WordAnalysis
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.shared.lexical.WordSelectionSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 2.10.0: the word window's content, phases and the one-lookup-per-window rule, the same cases as
 * iOS `ReaderWindowInteractionTests` (词卡 and 词卡只用本地词典).
 */
class ReaderWordWindowModelTest {
    private fun analysis(surface: String, lemma: String? = null, language: LanguageCode = LanguageCode.JAPANESE) =
        WordAnalysis(
            surfaceForm = surface, normalizedForm = surface, lemma = lemma, lemmaCandidates = emptyList(),
            language = language, confidence = LemmaConfidence.EXACT, rangeStart = 0, rangeEndExclusive = surface.length,
            source = WordSelectionSource.SHORT_TAP
        )

    private fun explanation(
        surface: String,
        lemma: String? = null,
        reading: String? = null,
        pos: String? = null,
        definitions: List<String>,
        language: LanguageCode = LanguageCode.JAPANESE
    ) = WordExplanation(
        surfaceForm = surface, lemma = lemma, reading = reading, language = language,
        partOfSpeech = pos, definitions = definitions, providerIdentifier = "test"
    )

    @Test
    fun aJapaneseWordIsGivenInItsDictionaryForm() {
        val content = ReaderWordWindowContent.of(
            analysis("食べました", lemma = "食べる"),
            explanation("食べました", lemma = "食べる", reading = "たべる", pos = "动词", definitions = listOf("吃"))
        )
        assertEquals("食べる", content.headword)
        assertEquals("たべる", content.reading)
        assertEquals("动词", content.partOfSpeech)
    }

    @Test
    fun aJapaneseWordFallsBackToTheAnalysisLemmaThenTheSurface() {
        val viaAnalysis = ReaderWordWindowContent.of(analysis("食べた", lemma = "食べる"), explanation("食べた", definitions = listOf("吃")))
        assertEquals("食べる", viaAnalysis.headword)
        val plain = ReaderWordWindowContent.of(analysis("猫"), explanation("猫", definitions = listOf("猫")))
        assertEquals("猫", plain.headword)
    }

    @Test
    fun anEnglishWordKeepsTheFormItWasWritten() {
        val content = ReaderWordWindowContent.of(
            analysis("went", lemma = "go", language = LanguageCode.ENGLISH),
            explanation("went", lemma = "go", reading = "/went/", definitions = listOf("vi. 去"), language = LanguageCode.ENGLISH)
        )
        assertEquals("went", content.headword)
    }

    @Test
    fun aReadingThatIsTheWordItselfIsNotShown() {
        val same = ReaderWordWindowContent.of(analysis("ねこ"), explanation("ねこ", reading = "ねこ", definitions = listOf("猫")))
        assertNull(same.reading)
        val blank = ReaderWordWindowContent.of(analysis("猫"), explanation("猫", reading = "  ", pos = " ", definitions = listOf("猫")))
        assertNull(blank.reading)
        assertNull(blank.partOfSpeech)
    }

    @Test
    fun theCardGivesTheFirstTwoDifferentMeaningsOnOneLineEach() {
        val meanings = ReaderWordWindowContent.coreMeanings(
            explanation("x", definitions = listOf("", "吃\n进食", "吃 进食", "吃", "喝"))
        )
        // "吃\n进食" and "吃 进食" are the same line, so the second meaning is "吃", not a repeat.
        assertEquals(listOf("吃 进食", "吃"), meanings)
    }

    @Test
    fun oneMeaningIsAsItIsAndTwoAreNumbered() {
        val one = ReaderWordWindowContent("w", null, null, listOf("吃"))
        assertEquals("吃", one.meaningsText)
        val two = ReaderWordWindowContent("w", null, null, listOf("吃", "喝"))
        assertEquals("1. 吃\n2. 喝", two.meaningsText)
        assertEquals("", ReaderWordWindowContent("w", null, null, emptyList()).meaningsText)
    }

    @Test
    fun aLongMeaningIsCutWithAnEllipsis() {
        val long = "字".repeat(100)
        val cut = ReaderWordWindowContent.coreMeanings(explanation("x", definitions = listOf(long))).single()
        assertEquals(ReaderWordWindowContent.MEANING_LIMIT + 1, cut.length)
        assertTrue(cut.endsWith("…"))
        val exact = "字".repeat(ReaderWordWindowContent.MEANING_LIMIT)
        assertEquals(exact, ReaderWordWindowContent.coreMeanings(explanation("x", definitions = listOf(exact))).single())
    }

    @Test
    fun theStatesAreLoadedNotFoundOrLoading() {
        val word = analysis("猫")
        assertEquals(ReaderWordWindowPhase.LOADING, ReaderWordWindowPhase.of(WordLookupCardState.Loading(word)))
        assertEquals(
            ReaderWordWindowPhase.LOADED,
            ReaderWordWindowPhase.of(WordLookupCardState.Success(word, explanation("猫", definitions = listOf("猫"))))
        )
        // An answer with no meaning in it is as good as none.
        assertEquals(
            ReaderWordWindowPhase.NOT_FOUND,
            ReaderWordWindowPhase.of(WordLookupCardState.Success(word, explanation("猫", definitions = listOf(" ", ""))))
        )
        assertEquals(
            ReaderWordWindowPhase.NOT_FOUND,
            ReaderWordWindowPhase.of(WordLookupCardState.Failure(word, ReaderWordWindowText.NOT_FOUND))
        )
    }

    @Test
    fun theNotFoundMessageIsTheOneBothEndsSay() {
        assertEquals("本地词典里没有这个词", ReaderWordWindowText.NOT_FOUND)
    }

    @Test
    fun aWindowCountsItsLookupOnceWhateverHowManyTimesItIsAnnounced() {
        val ledger = ReaderWordWindowLedger()
        assertTrue(ledger.claimLookup(ReaderWordWindowPhase.LOADED, windowId = 1))
        assertFalse(ledger.claimLookup(ReaderWordWindowPhase.LOADED, windowId = 1))
        assertFalse(ledger.claimLookup(ReaderWordWindowPhase.LOADED, windowId = 1))
        assertTrue(ledger.hasCounted(1))
        // The next window is its own.
        assertTrue(ledger.claimLookup(ReaderWordWindowPhase.LOADED, windowId = 2))
        assertFalse(ledger.hasCounted(1))
        assertTrue(ledger.hasCounted(2))
    }

    @Test
    fun aWordTheLocalDictionaryDoesNotHaveCountsNothing() {
        val ledger = ReaderWordWindowLedger()
        assertFalse(ledger.claimLookup(ReaderWordWindowPhase.NOT_FOUND, windowId = 1))
        assertFalse(ledger.claimLookup(ReaderWordWindowPhase.LOADING, windowId = 1))
        assertFalse(ledger.hasCounted(1))
        // 详细 then opens the sheet, which counts it: the window had counted nothing to hand over.
        assertTrue(ledger.claimLookup(ReaderWordWindowPhase.LOADED, windowId = 1))
    }

    /** 2.10.0 R2 (R1-窗口-4): the fixed action row is 44 high and is there once the dictionary has answered, found or not. */
    @Test
    fun theFixedActionRowIsOfferedOnceTheDictionaryHasAnswered() {
        assertEquals(44, ReaderWordWindowFooter.HEIGHT_DP)
        assertFalse(ReaderWordWindowFooter.isOffered(ReaderWordWindowPhase.LOADING))
        assertTrue(ReaderWordWindowFooter.isOffered(ReaderWordWindowPhase.LOADED))
        assertTrue(ReaderWordWindowFooter.isOffered(ReaderWordWindowPhase.NOT_FOUND))
    }
}

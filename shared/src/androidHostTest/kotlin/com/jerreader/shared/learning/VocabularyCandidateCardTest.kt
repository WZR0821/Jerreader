package com.jerreader.shared.learning

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.ui.isSingleWord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 2.2.2 §6.5, Android only: the language a card's text is judged in before
 * the shared rule (shared/parity/word_eligibility.json) runs. iOS detects the
 * language of each text; an Android request carries the book's language, so
 * the script corrects it.
 */
class VocabularyCandidateCardTest {
    @Test
    fun theScriptCorrectsTheBooksLanguage() {
        // An English word in a Japanese book, a Japanese word in a Chinese one.
        assertEquals(LanguageCode.ENGLISH, VocabularyCandidatePolicy.judgedLanguage("Hello", LanguageCode.JAPANESE))
        assertEquals(LanguageCode.JAPANESE, VocabularyCandidatePolicy.judgedLanguage("食べました", LanguageCode.CHINESE_SIMPLIFIED))
        assertEquals(LanguageCode.JAPANESE, VocabularyCandidatePolicy.judgedLanguage("ドキドキ", LanguageCode.ENGLISH))
        // Kanji alone keep a Chinese card's language, and are Japanese otherwise.
        assertEquals(LanguageCode.CHINESE_SIMPLIFIED, VocabularyCandidatePolicy.judgedLanguage("结构", LanguageCode.CHINESE_SIMPLIFIED))
        assertEquals(LanguageCode.JAPANESE, VocabularyCandidatePolicy.judgedLanguage("〆切", LanguageCode.ENGLISH))
        assertEquals(LanguageCode.JAPANESE, VocabularyCandidatePolicy.judgedLanguage("人々", null))
        // An ideographic space around a Latin word does not make it Japanese.
        assertEquals(LanguageCode.ENGLISH, VocabularyCandidatePolicy.judgedLanguage("　apple　", null))
    }

    @Test
    fun theCardsCheckFollowsTheSharedRule() {
        assertTrue("reader's".isSingleWord())
        assertTrue("café".isSingleWord(LanguageCode.ENGLISH))
        assertTrue("Hello".isSingleWord(LanguageCode.JAPANESE))
        assertTrue("食べました".isSingleWord(LanguageCode.JAPANESE))
        assertTrue("结构".isSingleWord(LanguageCode.CHINESE_SIMPLIFIED))
        assertTrue("ラーメン".isSingleWord())
        // The 2.2.2 review: Android took 「・・」 inside katakana; iOS did not.
        assertFalse("ドキ・・ドキ".isSingleWord(LanguageCode.JAPANESE))
        assertFalse("・・".isSingleWord())
        assertFalse("ー".isSingleWord(LanguageCode.JAPANESE))
        assertFalse("日本の医療を背負っていくのは君達です".isSingleWord(LanguageCode.JAPANESE))
        assertFalse("This is a sentence.".isSingleWord(LanguageCode.ENGLISH))
        assertFalse("これは文です。".isSingleWord())
        // The term saved is the normalized text.
        assertEquals("がき", VocabularyCandidatePolicy.term("がき", LanguageCode.JAPANESE))
    }
}

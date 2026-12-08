package com.jerreader.shared.ui

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 2.8.0: which paragraphs are justified between characters and broken
 * greedily. The rule is shared with iOS: at least one CJK character and no
 * more Latin words than CJK characters.
 */
class CardParagraphTextTests {

    @Test
    fun aParagraphWithMoreCjkCharactersThanLatinWordsIsMostlyCjk() {
        assertTrue(isMostlyCjkText("DeepSeek 翻译的中文"))
        assertTrue(isMostlyCjkText("日本語の文章に English が少し混ざる。"))
        assertTrue(isMostlyCjkText("她回家了。"))
        assertTrue(isMostlyCjkText("食べました"))
        assertTrue(isMostlyCjkText("한국어 문장"))
        assertTrue(isMostlyCjkText("第3回、100円。"))
        // Half-width katakana and an ideograph from a supplementary plane.
        assertTrue(isMostlyCjkText("ｱｲｳ"))
        assertTrue(isMostlyCjkText("𠮷野家"))
    }

    @Test
    fun aParagraphOfLatinWordsIsNot() {
        assertFalse(isMostlyCjkText("The word 猫 means cat."))
        assertFalse(isMostlyCjkText("She went home."))
        assertFalse(isMostlyCjkText("Quick brown fox"))
        assertFalse(isMostlyCjkText("Une phrase en français, avec des accents."))
    }

    @Test
    fun withNoCjkCharacterItIsNotWhateverItHolds() {
        assertFalse(isMostlyCjkText(""))
        assertFalse(isMostlyCjkText("2026 · 123"))
        assertFalse(isMostlyCjkText("  …  "))
        assertFalse(isMostlyCjkText("!?"))
    }

    @Test
    fun aCjkCharacterEndsALatinWord() {
        // Three words (a, b, c), three characters: mostly CJK; a fourth word is one too many.
        assertTrue(isMostlyCjkText("a猫b猫c猫"))
        assertFalse(isMostlyCjkText("a b c d 猫猫猫"))
        // Digits and punctuation end a word and are not one.
        assertTrue(isMostlyCjkText("猫 1 2 3, 4 ! a"))
    }
}

package com.jerreader.shared.learning

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.ReaderTranslationContext
import com.jerreader.shared.translation.textCharacterCount

/**
 * Whether the text of a card is one word that 加入生词本 (and a one-word
 * card's lookup count) may take, and the term it is saved under (2.2.2 §6.5).
 *
 * Mirrors iOS `ReaderVocabularyCandidate.term` in
 * Jerreader/Features/Learning/ReadingProgressHints.swift; both run
 * shared/parity/word_eligibility.json. The characters are named by code point
 * instead of by regex script classes, so the two platforms agree whatever
 * Unicode version their regex engines carry.
 *
 * - The text is normalized first (line breaks, runs of white space, trimmed,
 *   NFC), so a decomposed accent or a combining dakuten counts as the letter
 *   it composes into, and the saved term is that normalized text.
 * - English: letters (and their combining marks), joined by single `'`, `’`
 *   or `-` inside the word; at most [MAXIMUM_CHARACTERS] characters.
 * - Japanese: kanji, kana, ー, 々, 〆, the iteration marks ゝゞヽヾ, the combining
 *   (semi-)voiced marks after a letter; at least one kanji or kana letter, so
 *   「ー」「々」 alone are not words; no punctuation such as 「・」; at most
 *   [MAXIMUM_CJK_CHARACTERS] characters.
 * - Simplified Chinese: hanzi (with 々 and 〇); at most [MAXIMUM_CJK_CHARACTERS].
 * - Kanji may carry an ideographic variation selector. Half-width katakana,
 *   the spacing voiced marks ゛゜ and the Kangxi radicals are not taken.
 */
object VocabularyCandidatePolicy {
    const val MAXIMUM_CHARACTERS = 48
    const val MAXIMUM_CJK_CHARACTERS = 8

    /** The normalized term, or null when [text] is not one word of [language] (or there is no language). */
    fun term(text: String, language: LanguageCode?): String? {
        if (language == null) return null
        val value = ReaderTranslationContext.normalizedText(text)
        if (value.isEmpty()) return null
        val count = textCharacterCount(value)
        if (count > MAXIMUM_CHARACTERS) return null
        val scalars = codePoints(value)
        val accepted = when (language) {
            LanguageCode.ENGLISH -> isLetterWord(scalars)
            LanguageCode.JAPANESE -> count <= MAXIMUM_CJK_CHARACTERS && isJapaneseWord(scalars)
            LanguageCode.CHINESE_SIMPLIFIED -> count <= MAXIMUM_CJK_CHARACTERS && isChineseWord(scalars)
        }
        return if (accepted) value else null
    }

    /**
     * The language an Android card's text is judged in (iOS detects the
     * language of each text, `ReaderLanguageDetector`, before
     * `ReaderVocabularyCandidate.term`; an Android request carries the book's
     * language instead). The card's own [cardLanguage] holds unless the
     * script says otherwise: Latin text is English (an English word in a
     * Japanese book), text with kana is Japanese (a Japanese word in a Chinese
     * book), and kanji alone keep a Japanese or Chinese card's language and are
     * Japanese otherwise.
     */
    fun judgedLanguage(text: String, cardLanguage: LanguageCode?): LanguageCode {
        val scalars = codePoints(ReaderTranslationContext.normalizedText(text))
        return when {
            scalars.any { isKanaScript(it) } -> LanguageCode.JAPANESE
            scalars.none { isCjkScript(it) } -> LanguageCode.ENGLISH
            cardLanguage == LanguageCode.CHINESE_SIMPLIFIED -> LanguageCode.CHINESE_SIMPLIFIED
            else -> LanguageCode.JAPANESE
        }
    }

    private fun isKanaScript(scalar: Int): Boolean =
        scalar in 0x3041..0x30FF || // Hiragana, katakana, their marks, ・ and ー
            scalar in 0x31F0..0x31FF ||
            scalar in 0xFF66..0xFF9F // Half-width katakana

    private fun isCjkScript(scalar: Int): Boolean =
        isIdeograph(scalar) ||
            scalar in 0x2E80..0x2FDF || // CJK and Kangxi radicals
            scalar in 0x3001..0x303F // CJK punctuation, 々, 〆, 〇 (not the ideographic space)

    private fun isLetterWord(scalars: IntArray): Boolean {
        if (scalars.isEmpty() || !isLetter(scalars.first())) return false
        var afterJoiner = false
        for (scalar in scalars) {
            when {
                isLetter(scalar) || isMark(scalar) -> afterJoiner = false
                scalar in WORD_JOINERS -> {
                    if (afterJoiner) return false
                    afterJoiner = true
                }
                else -> return false
            }
        }
        return !afterJoiner
    }

    private fun isJapaneseWord(scalars: IntArray): Boolean {
        var hasLetter = false
        scalars.forEachIndexed { index, scalar ->
            when {
                isIdeograph(scalar) || isKanaLetter(scalar) || scalar == CLOSING_MARK || scalar == IDEOGRAPHIC_ZERO ->
                    hasLetter = true
                scalar == ITERATION_MARK || scalar == PROLONGED_SOUND_MARK || scalar in KANA_ITERATION_MARKS -> Unit
                index > 0 && (scalar in COMBINING_KANA_MARKS || isVariationSelector(scalar)) -> Unit
                else -> return false
            }
        }
        return hasLetter
    }

    private fun isChineseWord(scalars: IntArray): Boolean {
        var hasLetter = false
        scalars.forEachIndexed { index, scalar ->
            when {
                isIdeograph(scalar) || scalar == IDEOGRAPHIC_ZERO -> hasLetter = true
                scalar == ITERATION_MARK -> Unit
                index > 0 && isVariationSelector(scalar) -> Unit
                else -> return false
            }
        }
        return hasLetter
    }

    /** A letter of the Basic Multilingual Plane (Lu, Ll, Lt, Lm, Lo). */
    private fun isLetter(scalar: Int): Boolean = scalar <= 0xFFFF && scalar.toChar().isLetter()

    /** A combining mark of the Basic Multilingual Plane (Mn, Mc, Me). */
    private fun isMark(scalar: Int): Boolean {
        if (scalar > 0xFFFF) return false
        val category = scalar.toChar().category
        return category == CharCategory.NON_SPACING_MARK ||
            category == CharCategory.COMBINING_SPACING_MARK ||
            category == CharCategory.ENCLOSING_MARK
    }

    private fun isIdeograph(scalar: Int): Boolean =
        scalar in 0x3400..0x4DBF || // Extension A
            scalar in 0x4E00..0x9FFF || // Unified Ideographs
            scalar in 0xF900..0xFAFF || // Compatibility Ideographs
            scalar in 0x20000..0x2FA1F || // Extensions B–F, I and the compatibility supplement
            scalar in 0x30000..0x323AF // Extensions G and H

    private fun isKanaLetter(scalar: Int): Boolean =
        scalar in 0x3041..0x3096 || // Hiragana
            scalar == 0x309F || // ゟ
            scalar in 0x30A1..0x30FA || // Katakana, ヵ and ヶ among them
            scalar == 0x30FF || // ヿ
            scalar in 0x31F0..0x31FF // Small katakana for Ainu

    private fun isVariationSelector(scalar: Int): Boolean =
        scalar in 0xFE00..0xFE0F || scalar in 0xE0100..0xE01EF

    private fun codePoints(text: String): IntArray {
        val result = ArrayList<Int>(text.length)
        var index = 0
        while (index < text.length) {
            val high = text[index]
            if (high.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) {
                result += ((high.code - 0xD800) shl 10) + (text[index + 1].code - 0xDC00) + 0x10000
                index += 2
            } else {
                result += high.code
                index += 1
            }
        }
        return result.toIntArray()
    }

    private val WORD_JOINERS = setOf('\''.code, '’'.code, '-'.code)
    private val KANA_ITERATION_MARKS = setOf(0x309D, 0x309E, 0x30FD, 0x30FE)
    private val COMBINING_KANA_MARKS = setOf(0x3099, 0x309A)
    private const val ITERATION_MARK = 0x3005 // 々
    private const val CLOSING_MARK = 0x3006 // 〆
    private const val IDEOGRAPHIC_ZERO = 0x3007 // 〇
    private const val PROLONGED_SOUND_MARK = 0x30FC // ー
}

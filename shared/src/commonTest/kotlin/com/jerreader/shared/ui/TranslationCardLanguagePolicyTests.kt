package com.jerreader.shared.ui

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.TranslationSourceChoice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 2.9.0 SPEC 3: the 语言 row of the card's 原文 section. Its lists are the
 * translation settings' own (nothing is added), its words are the SPEC's, and
 * what it offers for 本书都用这个源语言 follows the pick.
 */
class TranslationCardLanguagePolicyTests {
    private val policy = TranslationCardLanguagePolicy

    private fun languages(
        choice: LanguageCode? = null,
        detected: LanguageCode? = null,
        target: LanguageCode = LanguageCode.CHINESE_SIMPLIFIED,
        bookSource: LanguageCode? = null,
        forBook: ((LanguageCode) -> Unit)? = null
    ) = TranslationCardLanguages(
        sourceChoice = choice,
        detectedSource = detected,
        target = target,
        bookSourceLanguage = bookSource,
        onUseSourceForBook = forBook,
        onChange = {}
    )

    @Test
    fun theSourceListIsTheSettingsOwnWithAutomaticFirst() {
        // 原文语言 in the translation settings is TranslationSourceChoice, in this order.
        assertEquals(TranslationSourceChoice.entries.map { it.language }, policy.sourceChoices)
        assertNull(policy.sourceChoices.first())
        assertEquals(
            listOf(null, LanguageCode.JAPANESE, LanguageCode.ENGLISH, LanguageCode.CHINESE_SIMPLIFIED),
            policy.sourceChoices
        )
    }

    @Test
    fun theTargetListIsTheSettingsOwn() {
        // 目标语言 in the settings lists every LanguageCode, in declaration order.
        assertEquals(LanguageCode.entries.toList(), policy.targetChoices)
        assertEquals(3, policy.targetChoices.size)
    }

    @Test
    fun everyLanguageHasTheNameTheCaptionAlreadyUses() {
        assertEquals("日语", policy.name(LanguageCode.JAPANESE))
        assertEquals("英语", policy.name(LanguageCode.ENGLISH))
        assertEquals("简体中文", policy.name(LanguageCode.CHINESE_SIMPLIFIED))
        assertEquals(LanguageCode.entries.size, LanguageCode.entries.map(policy::name).toSet().size)
    }

    @Test
    fun automaticShowsWhatItFoundAndAPickedLanguageShowsItself() {
        assertEquals("自动（日语）", policy.sourceTitle(null, LanguageCode.JAPANESE))
        assertEquals("自动（简体中文）", policy.sourceTitle(null, LanguageCode.CHINESE_SIMPLIFIED))
        assertEquals("自动", policy.sourceTitle(null, null))
        // A picked language ignores what 自动 found.
        assertEquals("英语", policy.sourceTitle(LanguageCode.ENGLISH, LanguageCode.JAPANESE))
        // In the menu 自动 is plain: the value above it is where the result shows.
        assertEquals("自动", policy.sourceOptionTitle(null))
        assertEquals("日语", policy.sourceOptionTitle(LanguageCode.JAPANESE))
    }

    @Test
    fun theRowsWordsAreTheSpecs() {
        assertEquals("语言", policy.ROW_TITLE)
        assertEquals("本书都用这个源语言", policy.USE_FOR_BOOK)
    }

    @Test
    fun onlyADifferentPairIsAChange() {
        val ja = TranslationLanguagePair(LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED)
        assertFalse(policy.isChange(ja, ja.copy()))
        assertTrue(policy.isChange(ja, ja.copy(target = LanguageCode.ENGLISH)))
        assertTrue(policy.isChange(ja, ja.copy(source = null)))
        assertTrue(policy.isChange(ja, ja.copy(source = LanguageCode.ENGLISH)))
    }

    @Test
    fun theCardKnowsItsPairAndWhatItReadsIn() {
        val picked = languages(choice = LanguageCode.ENGLISH, detected = LanguageCode.JAPANESE)
        assertEquals(LanguageCode.ENGLISH, picked.effectiveSource)
        assertEquals(TranslationLanguagePair(LanguageCode.ENGLISH, LanguageCode.CHINESE_SIMPLIFIED), picked.pair)
        val automatic = languages(choice = null, detected = LanguageCode.JAPANESE)
        assertEquals(LanguageCode.JAPANESE, automatic.effectiveSource)
        assertNull(automatic.pair.source)
        assertNull(languages().effectiveSource)
    }

    @Test
    fun theCardReceivesTheLanguageTheBlockWasRecognisedIn() {
        // The data flow 「已是中文」 will use: the card carries it, the row does not show it yet.
        val card = TranslationCardLanguages(
            sourceChoice = null,
            detectedSource = LanguageCode.CHINESE_SIMPLIFIED,
            target = LanguageCode.CHINESE_SIMPLIFIED,
            recognisedSource = LanguageCode.CHINESE_SIMPLIFIED,
            onChange = {}
        )
        assertEquals(LanguageCode.CHINESE_SIMPLIFIED, card.recognisedSource)
        assertNull(languages().recognisedSource)
        assertTrue(policy.isSameLanguage(card))
    }

    @Test
    fun theSameLanguageOnBothSidesIsRecognised() {
        assertTrue(policy.isSameLanguage(languages(choice = LanguageCode.ENGLISH, target = LanguageCode.ENGLISH)))
        assertTrue(policy.isSameLanguage(languages(detected = LanguageCode.JAPANESE, target = LanguageCode.JAPANESE)))
        assertFalse(policy.isSameLanguage(languages(choice = LanguageCode.JAPANESE)))
        assertFalse(policy.isSameLanguage(languages(target = LanguageCode.JAPANESE)))
    }

    @Test
    fun forTheBookIsOnlyOfferedToAComicCardOnceALanguageIsPicked() {
        val noop: (LanguageCode) -> Unit = {}
        // A book's card has no such button, picked or not.
        assertFalse(policy.offersBookSource(languages(choice = LanguageCode.JAPANESE)))
        // A comic's with 自动: nothing in particular to write.
        assertFalse(policy.offersBookSource(languages(choice = null, detected = LanguageCode.JAPANESE, forBook = noop)))
        assertTrue(policy.offersBookSource(languages(choice = LanguageCode.JAPANESE, forBook = noop)))
    }

    @Test
    fun forTheBookIsDoneWhenTheBookAlreadyReadsInThePickedLanguage() {
        val noop: (LanguageCode) -> Unit = {}
        assertTrue(
            policy.bookAlreadyUses(languages(choice = LanguageCode.JAPANESE, bookSource = LanguageCode.JAPANESE, forBook = noop))
        )
        assertFalse(
            policy.bookAlreadyUses(languages(choice = LanguageCode.ENGLISH, bookSource = LanguageCode.JAPANESE, forBook = noop))
        )
        assertFalse(policy.bookAlreadyUses(languages(choice = null, bookSource = LanguageCode.JAPANESE, forBook = noop)))
        assertFalse(policy.bookAlreadyUses(languages(choice = LanguageCode.JAPANESE, bookSource = null, forBook = noop)))
    }
}

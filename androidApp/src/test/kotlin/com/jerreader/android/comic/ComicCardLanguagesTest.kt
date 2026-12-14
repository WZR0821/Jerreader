package com.jerreader.android.comic

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.ui.TranslationCardState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.9.0 SPEC 3 on a comic's card: a new source language reads the block
 * again only where the text is the recognizer's own, the box it is read in
 * stays on the page, a book's language tag maps to the languages the app
 * translates from, and the card carries the language its block was judged in.
 */
class ComicCardLanguagesTest {
    private fun block(
        text: String = "あの……",
        bounds: ComicUnitRect = ComicUnitRect(0.2, 0.2, 0.3, 0.4),
        textBounds: ComicUnitRect = ComicUnitRect(0.25, 0.25, 0.2, 0.3),
        language: MangaTextLanguage = MangaTextLanguage.JAPANESE
    ) = MangaReadBlock(
        text = text,
        isEnclosed = true,
        isManual = false,
        isSoundEffect = false,
        bounds = bounds,
        textBounds = textBounds,
        isVertical = true,
        language = language
    )

    @Test
    fun aNewSourceLanguageReadsTheBlockAgainOnlyWhereTheTextIsTheRecognizersOwn() {
        fun reads(
            changed: Boolean = true,
            located: Boolean = true,
            revised: Boolean = false,
            typed: Boolean = false,
            text: String = "あの"
        ) = ComicCardLanguages.readsAgain(changed, located, revised, typed, text)
        assertTrue(reads())
        // Only the target changed: the same reading is translated into it.
        assertFalse(reads(changed = false))
        // A 手输 with no place, a 原文修订 and what the reader typed are the reader's own text.
        assertFalse(reads(located = false))
        assertFalse(reads(revised = true))
        assertFalse(reads(typed = true))
        assertFalse(reads(text = ""))
    }

    @Test
    fun theBlockIsReadAgainInItsTextBoxAndABitWiderStayingOnThePage() {
        val rect = ComicCardLanguages.readAgainRect(block())
        // 0.2 × 0.3 text box grown 6% of its size each side.
        assertEquals(0.25 - 0.2 * 0.06, rect.x, 1e-9)
        assertEquals(0.25 - 0.3 * 0.06, rect.y, 1e-9)
        assertEquals(0.2 * 1.12, rect.width, 1e-9)
        assertEquals(0.3 * 1.12, rect.height, 1e-9)
        // It contains the text box whole.
        val box = ComicUnitRect(0.25, 0.25, 0.2, 0.3)
        assertTrue(rect.x <= box.x && rect.y <= box.y)
        assertTrue(rect.x + rect.width >= box.x + box.width && rect.y + rect.height >= box.y + box.height)
    }

    @Test
    fun aBoxAtThePageEdgeIsClippedToThePage() {
        val rect = ComicCardLanguages.readAgainRect(block(textBounds = ComicUnitRect(0.0, 0.9, 0.3, 0.1)))
        assertEquals(0.0, rect.x, 1e-9)
        assertTrue(rect.y > 0.89 && rect.y < 0.9)
        assertEquals(1.0, rect.y + rect.height, 1e-9)
        assertTrue(rect.x + rect.width <= 1.0)
    }

    @Test
    fun aTextBoxThatIsNotAPlaceFallsBackToTheBalloon() {
        val broken = ComicUnitRect(Double.NaN, 0.0, 0.0, 0.0)
        val rect = ComicCardLanguages.readAgainRect(block(textBounds = broken))
        assertEquals(0.2 - 0.3 * 0.06, rect.x, 1e-9)
        assertEquals(0.2 - 0.4 * 0.06, rect.y, 1e-9)
        assertTrue(rect.width > 0.3 && rect.height > 0.4)
    }

    @Test
    fun aBooksTagIsTheLanguageItTranslatesFrom() {
        assertEquals(LanguageCode.JAPANESE, ComicCardLanguages.languageOfTag("ja"))
        assertEquals(LanguageCode.JAPANESE, ComicCardLanguages.languageOfTag(" ja-JP "))
        assertEquals(LanguageCode.ENGLISH, ComicCardLanguages.languageOfTag("en-US"))
        assertEquals(LanguageCode.CHINESE_SIMPLIFIED, ComicCardLanguages.languageOfTag("zh-Hans"))
        assertEquals(LanguageCode.CHINESE_SIMPLIFIED, ComicCardLanguages.languageOfTag("ZH"))
        // The tag the card writes for a picked language reads back as that language.
        for (language in LanguageCode.entries) {
            assertEquals(language, ComicCardLanguages.languageOfTag(language.tag))
        }
        assertNull(ComicCardLanguages.languageOfTag(null))
        assertNull(ComicCardLanguages.languageOfTag(""))
        assertNull(ComicCardLanguages.languageOfTag("ko"))
    }

    @Test
    fun theCardCarriesTheLanguageItsBlockWasJudgedIn() {
        fun card(language: MangaTextLanguage) = ComicCardState(
            id = 1,
            page = 0,
            block = block(language = language),
            context = null,
            sourceLanguage = LanguageCode.JAPANESE,
            translationState = TranslationCardState.Loading("あの……")
        )
        assertEquals(LanguageCode.JAPANESE, card(MangaTextLanguage.JAPANESE).recognisedLanguage)
        assertEquals(LanguageCode.CHINESE_SIMPLIFIED, card(MangaTextLanguage.CHINESE).recognisedLanguage)
        assertEquals(LanguageCode.ENGLISH, card(MangaTextLanguage.ENGLISH).recognisedLanguage)
        // A card nobody changed follows the settings: no pick of its own, no change recorded.
        val fresh = card(MangaTextLanguage.JAPANESE)
        assertNull(fresh.sourceChoice)
        assertNull(fresh.targetLanguage)
        assertFalse(fresh.languagesChanged)
    }

    @Test
    fun changingTheBooksLanguageKeepsTheDirectionItTurnsIn() {
        // A comic with no direction of its own, tagged Japanese, turns right to left.
        val before = ComicBookState()
        val effective = before.direction("ja")
        assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, effective)
        // Without the pin, the language alone would flip it once the tag says Chinese.
        assertEquals(ComicReadingDirection.LEFT_TO_RIGHT, before.direction("zh"))

        val pinned = ComicCardLanguages.directionToPin(before, effective)
        assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, pinned)
        val after = before.applying(ComicStateEdit.SetDirectionOverride(pinned))
        assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, after.direction("zh"))
        assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, after.direction("en"))
    }

    @Test
    fun aBookThatAlreadyHasADirectionOfItsOwnIsLeftAlone() {
        val chosen = ComicBookState(directionOverride = ComicReadingDirection.LEFT_TO_RIGHT)
        assertNull(ComicCardLanguages.directionToPin(chosen, ComicReadingDirection.LEFT_TO_RIGHT))
        // A declared direction is not the reader's own choice: it is written down too, whatever the language.
        val declared = ComicBookState(detectedDirection = ComicReadingDirection.RIGHT_TO_LEFT)
        assertEquals(
            ComicReadingDirection.RIGHT_TO_LEFT,
            ComicCardLanguages.directionToPin(declared, ComicReadingDirection.RIGHT_TO_LEFT)
        )
        // A strip comic opened as 竖向条漫 stays one.
        assertEquals(
            ComicReadingDirection.WEBTOON,
            ComicCardLanguages.directionToPin(ComicBookState(), ComicReadingDirection.WEBTOON)
        )
    }
}

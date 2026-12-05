package com.jerreader.shared.ui

import androidx.compose.ui.unit.dp
import com.jerreader.shared.domain.LanguageCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 2.6.0: a comic card's 原文 section and 修订 in it. What 修订 shows for the
 * room the card has follows iOS `ReaderComicSourceEditorPlan` number for
 * number, and the words around the field are the ones both platforms use.
 */
class TranslationCardSourceTests {

    private val line = 22.dp

    private fun plan(height: Int, picture: Boolean = true, vertical: Boolean = false) =
        TranslationSourceEditorPlan.make(height.dp, line, hasPicture = picture, isVertical = vertical)

    @Test
    fun revisionGivesUpThePictureThenTheSecondLineThenTheCard() {
        assertEquals(TranslationSourceEditorPlan(56.dp, false, 2, 2), plan(264))
        assertEquals(TranslationSourceEditorPlan(80.dp, false, 2, 2), plan(288, vertical = true), "a vertical block's taller strip")
        assertEquals(56.dp, plan(287, vertical = true)?.pictureHeight, "no room for the tall strip: the short one")
        // No room for the strip: 查看原图 under the field.
        assertEquals(null, plan(263)?.pictureHeight)
        assertEquals(true, plan(263)?.showsPictureLink)
        assertEquals(TranslationSourceEditorPlan(null, true, 2, 2), plan(228))
        // No room for the link either.
        assertEquals(false, plan(227)?.showsPictureLink)
        assertEquals(TranslationSourceEditorPlan(null, false, 2, 2), plan(200))
        assertEquals(TranslationSourceEditorPlan.smallest, plan(199))
        assertEquals(TranslationSourceEditorPlan.smallest, plan(178))
        assertNull(plan(177), "less than a one-line field: the dialog")
    }

    @Test
    fun withoutAPictureThereIsNoStripNorLink() {
        assertEquals(TranslationSourceEditorPlan(null, false, 2, 5), plan(600, picture = false))
        assertEquals(TranslationSourceEditorPlan(null, false, 2, 2), plan(210, picture = false))
        assertEquals(false, plan(264, picture = false)?.showsPictureLink)
        assertNull(plan(177, picture = false))
    }

    @Test
    fun theFieldGrowsALineForEachLineOfRoomUpToFive() {
        assertEquals(3, plan(264 + 22)?.maxLines)
        assertEquals(4, plan(264 + 44)?.maxLines)
        assertEquals(5, plan(264 + 66)?.maxLines)
        assertEquals(5, plan(2_000)?.maxLines)
        assertEquals(2, plan(264 + 21)?.minLines)
    }

    @Test
    fun aCardOfAnyHeightGetsTheWholeEditor() {
        val unbounded = TranslationSourceEditorPlan.make(null, line, hasPicture = true, isVertical = true)
        assertEquals(TranslationSourceEditorPlan(80.dp, false, 2, 5), unbounded)
    }

    @Test
    fun theThresholdsAreIosOnes() {
        assertEquals(264.dp, TranslationSourceEditorPlan.WITH_PICTURE)
        assertEquals(288.dp, TranslationSourceEditorPlan.WITH_TALL_PICTURE)
        assertEquals(228.dp, TranslationSourceEditorPlan.TWO_LINES_WITH_LINK)
        assertEquals(200.dp, TranslationSourceEditorPlan.TWO_LINES)
        assertEquals(178.dp, TranslationSourceEditorPlan.ONE_LINE)
    }

    private fun editor(
        draft: String,
        original: String = "こんにちわ",
        remembers: Boolean = true,
        manual: Boolean = false,
        partial: Boolean = false
    ) = TranslationSourceEditorState(
        draft = draft,
        original = original,
        remembers = remembers,
        isManualEntry = manual,
        isPartial = partial,
        onChange = {},
        onCommit = {},
        onCancel = {}
    )

    @Test
    fun reTranslateWaitsForANewText() {
        assertFalse(editor("こんにちわ").canCommit)
        assertFalse(editor(" こんにちわ ").canCommit)
        assertFalse(editor("   ").canCommit)
        assertTrue(editor("こんにちは").canCommit)
        assertTrue(editor("ドン", original = "", manual = true).canCommit)
    }

    @Test
    fun theWordsAroundTheFieldSayWhatBecomesOfIt() {
        val revision = editor("こんにちは")
        assertEquals("原文修订", revision.title)
        assertEquals("重新翻译", revision.commitTitle)
        assertEquals("改好的原文会记在这本书里，下次点到这里直接用。", revision.note)
        assertEquals(
            "只读到部分，把缺的字补上。改好的原文会记在这本书里，下次点到这里直接用。",
            editor("こんにちは", partial = true).note
        )

        val typed = editor("", original = "", manual = true)
        assertEquals("输入原文", typed.title)
        assertEquals("翻译", typed.commitTitle)
        assertEquals("输入的原文会记在这本书里，下次点到这里直接用。", typed.note)
        assertEquals(
            "只翻译这次输入的文字，不会记在这本书里。",
            editor("", original = "", manual = true, remembers = false).note
        )
    }

    @Test
    fun theHeaderOffersOriginalOnlyForAReadingAndFuriganaOnlyForJapanese() {
        assertFalse(TranslationCardSource(text = " ", language = LanguageCode.JAPANESE).hasReading)
        val japanese = TranslationCardSource(
            text = "こんにちは",
            language = LanguageCode.JAPANESE,
            onToggleFurigana = {},
            furigana = {}
        )
        assertTrue(japanese.hasReading)
        assertTrue(japanese.offersFurigana)
        val english = TranslationCardSource(text = "BANG", language = LanguageCode.ENGLISH, onToggleFurigana = {}, furigana = {})
        assertFalse(english.offersFurigana)
        assertFalse(
            TranslationCardSource(text = "こんにちは", language = LanguageCode.JAPANESE, onToggleFurigana = {}).offersFurigana,
            "no way to draw it, no 注音"
        )
    }
}

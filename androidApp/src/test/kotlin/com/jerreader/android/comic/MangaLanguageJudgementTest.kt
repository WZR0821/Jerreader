package com.jerreader.android.comic

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.manga.MangaLanguageJudgement
import com.jerreader.shared.manga.MangaPixelRect
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.manga.MangaTextPolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.9.0: the judgement of a block's own language and what follows from it.
 *
 * Android has no recogniser a test can stand in for (ML Kit and a Bitmap sit
 * in [MangaPageTextReader]), so the rule of the reading loop is tested where
 * it lives, in [MangaLanguageRereader], with a counted stand-in for the
 * second reading; the scenarios are those of iOS `scripts/test_manga_reader.swift`
 * 「语言改判」 (and its 短气泡). Then 已是中文: which blocks it is, and that
 * 整页翻译 neither sends nor wipes them.
 */
class MangaLanguageJudgementTest {
    /** One block's loop over its crops: each first reading is offered, the second one counted. */
    private class Counted(private val again: String?) {
        var reads = 0
            private set

        suspend fun read(): String? {
            reads += 1
            return again
        }
    }

    private fun rereading(
        book: MangaTextLanguage,
        first: String,
        again: String?,
        shortBalloon: Boolean = false
    ): Triple<MangaLanguageRereader.Rereading?, Int, Int> = runBlocking {
        val rereader = MangaLanguageRereader(book, isShortBalloon = { shortBalloon })
        val counted = Counted(again)
        val result = rereader.rereading(first) { counted.read() }
        Triple(result, counted.reads, rereader.rereads)
    }

    // MARK: Reading again in Chinese

    @Test
    fun aJapaneseBookBalloonReadAsKanjiIsReadAgainAndJudgedChineseWhenThatIsClear() {
        val (result, reads, rereads) = rereading(MangaTextLanguage.JAPANESE, first = "清向", again = "说什么呢")
        assertNotNull(result)
        assertEquals("说什么呢", result!!.text)
        assertEquals(MangaTextLanguage.CHINESE, result.language)
        assertEquals(MangaLanguageJudgement.SCRIPT, result.judgement)
        assertEquals(1, reads)
        assertEquals(1, rereads)
    }

    @Test
    fun aBookWithoutALanguageTagJudgesTheSame() {
        // An untagged book is read with the Japanese rules (rulesLanguage is JAPANESE for it).
        val (result, reads, _) = rereading(MangaTextLanguage.fromBookLanguage(null), first = "说什么呢", again = "说什么呢")
        assertEquals(MangaTextLanguage.CHINESE, result?.language)
        assertEquals(MangaLanguageJudgement.SCRIPT, result?.judgement)
        assertEquals(1, reads)
    }

    @Test
    fun aJapaneseBlockWithOneSimplifiedFormStaysJapanese() {
        // Live Text and ML Kit both read 単 as 单: 1 simplified-only of 5 Han is not clearly Chinese.
        val (result, reads, _) = rereading(MangaTextLanguage.JAPANESE, first = "血小板単位", again = "血小板单位")
        assertNull(result)
        assertEquals(1, reads)
    }

    @Test
    fun kanaLeadingReadingsAreNotReadAgain() {
        val (result, reads, rereads) = rereading(MangaTextLanguage.JAPANESE, first = "すごいね", again = "すごいね")
        assertNull(result)
        assertEquals(0, reads)
        assertEquals(0, rereads)
    }

    @Test
    fun aFaceReadAsOneHanCharacterIsReadAgainOnceAndNeverJudgedChinese() {
        val rereader = MangaLanguageRereader(MangaTextLanguage.JAPANESE, isShortBalloon = { false })
        var reads = 0
        runBlocking {
            // First crop 「台」, read again 「台吧」: two Han characters, not clearly Chinese.
            assertNull(rereader.rereading("台") { reads += 1; "台吧" })
            // The next crops of the same block are not read again, whatever they read.
            assertNull(rereader.rereading("台") { reads += 1; "说什么呢" })
            assertNull(rereader.rereading("台吧") { reads += 1; "说什么呢" })
        }
        assertEquals(1, reads)
        assertEquals(1, rereader.rereads)
    }

    @Test
    fun aChineseBookNeedsNoSecondReadingForKana() {
        // The Japanese model reads a Chinese book already, so the first reading is the Japanese one:
        // kana lead → Japanese (MangaPageTextReader.languageOf, kanaInChineseBook), nothing re-read.
        assertEquals(MangaTextLanguage.JAPANESE, MangaTextPolicy.scriptLanguage("あのねえ"))
        val (result, reads, _) = rereading(MangaTextLanguage.CHINESE, first = "あのねえ", again = "あのねえ")
        assertNull(result)
        assertEquals(0, reads)
    }

    @Test
    fun aPickedLanguageIsReadInThatLanguageAndNotJudgedAgain() {
        val rereader = MangaLanguageRereader(MangaTextLanguage.JAPANESE, enabled = false, isShortBalloon = { false })
        var reads = 0
        val result = runBlocking { rereader.rereading("清向") { reads += 1; "说什么呢" } }
        assertNull(result)
        assertEquals(0, reads)
    }

    @Test
    fun oneLetterAndAnEllipsisIsChineseOnlyInAShortBalloon() {
        var asked = 0
        val rereaderShort = MangaLanguageRereader(MangaTextLanguage.JAPANESE, isShortBalloon = { asked += 1; true })
        val short = runBlocking { rereaderShort.rereading("呃…") { "呃…" } }
        assertEquals(MangaTextLanguage.CHINESE, short?.language)
        assertEquals(1, asked)

        val rereaderOpen = MangaLanguageRereader(MangaTextLanguage.JAPANESE, isShortBalloon = { false })
        assertNull(runBlocking { rereaderOpen.rereading("呃…") { "呃…" } })
        // The balloon's shape is looked at only when a second reading was made.
        var neverAsked = true
        val rereaderKana = MangaLanguageRereader(MangaTextLanguage.JAPANESE, isShortBalloon = { neverAsked = false; true })
        runBlocking { rereaderKana.rereading("あ…") { "あ…" } }
        assertTrue(neverAsked)
    }

    // MARK: A block's own judgement of what 整页翻译 believes

    private fun read(
        text: String,
        language: MangaTextLanguage = MangaTextLanguage.JAPANESE,
        short: Boolean = false,
        judgement: MangaLanguageJudgement = MangaLanguageJudgement.BOOK
    ) = MangaReadBlock(
        text = text,
        isEnclosed = true,
        isManual = false,
        isSoundEffect = false,
        bounds = ComicUnitRect(0.0, 0.0, 0.1, 0.1),
        textBounds = ComicUnitRect(0.0, 0.0, 0.1, 0.1),
        isVertical = true,
        language = language,
        isShortBalloon = short,
        languageJudgement = judgement
    )

    @Test
    fun aShortBalloonBelievesOneLetterAndMarksAndAnotherBlockDoesNot() {
        val short = read("あ…", short = true)
        assertTrue(short.isShortBalloon)
        assertTrue(short.isPlausiblePageText)
        assertTrue(ComicPageTranslationPolicy.isCandidate(short, isFurniture = false, corrected = null))

        // The same reading over three lines of a page (not a short balloon) is not believed.
        val long = read("あ…", short = false)
        assertFalse(long.isPlausiblePageText)
        assertFalse(ComicPageTranslationPolicy.isCandidate(long, isFurniture = false, corrected = null))
    }

    @Test
    fun aBlockIsJudgedInItsOwnLanguage() {
        val chinese = read("说什么呢", MangaTextLanguage.CHINESE, judgement = MangaLanguageJudgement.SCRIPT)
        assertEquals(MangaTextLanguage.CHINESE, chinese.resolvedLanguage)
        assertTrue(chinese.isPlausiblePageText)
        // One Han character is no page text in Chinese, a short balloon aside.
        assertFalse(read("台", MangaTextLanguage.CHINESE).isPlausiblePageText)
        assertTrue(read("呃…", MangaTextLanguage.CHINESE, short = true).isPlausiblePageText)
    }

    // MARK: 已是中文

    @Test
    fun aBlockJudgedChineseIsAlreadyChineseForASimplifiedChineseTargetOnly() {
        val zh = LanguageCode.CHINESE_SIMPLIFIED
        assertTrue(ComicPageTranslationPolicy.isAlreadyChinese(MangaTextLanguage.CHINESE, zh))
        assertFalse(ComicPageTranslationPolicy.isAlreadyChinese(MangaTextLanguage.JAPANESE, zh))
        assertFalse(ComicPageTranslationPolicy.isAlreadyChinese(MangaTextLanguage.ENGLISH, zh))
        assertFalse(ComicPageTranslationPolicy.isAlreadyChinese(MangaTextLanguage.CHINESE, LanguageCode.JAPANESE))
        assertFalse(ComicPageTranslationPolicy.isAlreadyChinese(MangaTextLanguage.CHINESE, LanguageCode.ENGLISH))
        // By language code too (what the card holds once the reader picked a source).
        assertTrue(ComicPageTranslationPolicy.isAlreadyChinese(LanguageCode.CHINESE_SIMPLIFIED, zh))
        assertFalse(ComicPageTranslationPolicy.isAlreadyChinese(LanguageCode.JAPANESE, zh))
        assertEquals("已是中文", ComicPageTranslationPolicy.ALREADY_CHINESE)
    }

    @Test
    fun theCardOfAChineseBlockHoldsTheReadingItselfFromNoService() {
        val result = ComicCardLanguages.alreadyChineseResult("说什么呢")
        assertEquals("说什么呢", result.translatedText)
        assertEquals(LanguageCode.CHINESE_SIMPLIFIED, result.sourceLanguage)
        assertEquals(LanguageCode.CHINESE_SIMPLIFIED, result.targetLanguage)
        assertTrue(ComicCardLanguages.isAlreadyChinese(result))
        assertFalse(result.answerSource!!.isAIModel)
        assertTrue(result.answerSource!!.modelName.isEmpty())
        assertNull(result.usage)
    }

    // MARK: 整页翻译 skips them

    private fun scanBlock(minX: Int, read: MangaReadBlock) = ComicPageScanBlock(
        bounds = ComicUnitRect(minX / 1000.0, 0.1, 0.2, 0.2),
        pixelBounds = MangaPixelRect(minX, 100, minX + 199, 299),
        block = read
    )

    @Test
    fun aPageSendsAndWipesOnlyTheBlocksNotAlreadyInTheTarget() {
        val japanese = scanBlock(600, read("おはよう"))
        val chinese = scanBlock(100, read("说什么呢", MangaTextLanguage.CHINESE, judgement = MangaLanguageJudgement.SCRIPT))
        val scan = ComicPageScan(1, "fp", 1000, 1000, listOf(japanese, chinese))
        val items = ComicPageTranslationPolicy.items(
            scan,
            rightToLeft = true,
            isNotText = { false },
            correction = { _, _ -> null }
        )
        // Both are read and numbered; the Chinese one is judged Chinese.
        assertEquals(listOf("おはよう", "说什么呢"), items.map { it.text })
        assertEquals(listOf(LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED), items.map { it.language })

        val zh = LanguageCode.CHINESE_SIMPLIFIED
        // Into Chinese only the Japanese block is sent.
        assertEquals(listOf("おはよう"), ComicPageTranslationPolicy.pending(items, emptySet(), zh).map { it.text })
        assertEquals(LanguageCode.JAPANESE, ComicPageTranslationPolicy.sourceLanguage(null, items, zh))
        // Into Japanese it is the other way round.
        assertEquals(listOf("说什么呢"), ComicPageTranslationPolicy.pending(items, emptySet(), LanguageCode.JAPANESE).map { it.text })

        // Only the block that is sent has its text wiped and re-set; the Chinese one keeps the picture as it is.
        fun wants(block: ComicPageScanBlock, target: LanguageCode?) = ComicPageTranslationPolicy.wantsErase(
            block = block.block,
            isFurniture = false,
            corrected = null,
            language = block.block!!.language.translationLanguage,
            target = target
        )
        assertTrue(wants(japanese, zh))
        assertFalse(wants(chinese, zh))
        assertTrue(wants(chinese, LanguageCode.JAPANESE))
        assertTrue(wants(chinese, null))
        assertTrue(ComicPageTranslationPolicy.isAlreadyInTarget(LanguageCode.CHINESE_SIMPLIFIED, zh))
        assertFalse(ComicPageTranslationPolicy.isAlreadyInTarget(LanguageCode.JAPANESE, zh))
    }

    @Test
    fun aPageOfOnlyChineseBlocksHasNothingToSendIntoChinese() {
        val chinese = scanBlock(100, read("说什么呢", MangaTextLanguage.CHINESE, judgement = MangaLanguageJudgement.SCRIPT))
        val scan = ComicPageScan(1, "fp", 1000, 1000, listOf(chinese))
        val items = ComicPageTranslationPolicy.items(scan, rightToLeft = true, isNotText = { false }, correction = { _, _ -> null })
        val zh = LanguageCode.CHINESE_SIMPLIFIED
        assertTrue(ComicPageTranslationPolicy.pending(items, emptySet(), zh).isEmpty())
        assertNull(ComicPageTranslationPolicy.sourceLanguage(null, items, zh))
    }
}

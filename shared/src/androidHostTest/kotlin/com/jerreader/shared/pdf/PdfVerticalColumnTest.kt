package com.jerreader.shared.pdf

import com.jerreader.shared.manga.MangaGrayImage
import com.jerreader.shared.manga.MangaPageAnalysis
import com.jerreader.shared.manga.MangaPixelRect
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.pdf.PdfVerticalColumnReading.Decision
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * 2.7.0 SPEC 3.2 on the JVM (nothing here is a recognizer): the decision,
 * the column geometry on synthetic pages of black squares standing in
 * glyphs, the choice between readings of a column and the whole page read
 * with a fake recognizer.
 */
class PdfVerticalColumnTest {
    private val columnTexts = listOf(
        "あいうえおかきくけこ", "さしすせそたちつてと", "なにぬねのはひふへほ",
        "まみむめもやゆよらり", "るれろわをんがぎぐげ", "ござじずぜぞだぢづで"
    )

    /** [columns] columns of [rows] squares, right to left on a white page; skew > 0 leans the columns so x grows with y. */
    private fun syntheticPage(
        columns: Int = 6,
        rows: Int = 10,
        skewDegrees: Double = 0.0,
        horizontal: Boolean = false,
        width: Int = 360,
        height: Int = 360
    ): MangaGrayImage {
        val image = MangaGrayImage(width, height, 255)
        val slope = tan(skewDegrees * kotlin.math.PI / 180)
        for (c in 0 until columns) {
            for (r in 0 until rows) {
                var left = 300 - 44 * c
                var top = 40 + 22 * r
                if (horizontal) {
                    // The same squares turned into rows.
                    left = 40 + 22 * r
                    top = 40 + 44 * c
                }
                left += ((top + 8 - height / 2) * slope).roundToInt()
                for (y in top until top + 16) {
                    for (x in left until left + 16) image[y * width + x] = 0
                }
            }
        }
        return image
    }

    private fun tallLine(text: String, x: Double): PdfOcrLine = PdfOcrLine(text, x, 0.1, 0.03, 0.5)

    @Test
    fun languagesThatMayBeSetVerticallyAreJapaneseChineseAndUnset() {
        assertEquals(MangaTextLanguage.JAPANESE, PdfVerticalColumnReading.textLanguage(null))
        assertEquals(MangaTextLanguage.JAPANESE, PdfVerticalColumnReading.textLanguage(""))
        assertEquals(MangaTextLanguage.JAPANESE, PdfVerticalColumnReading.textLanguage("ja"))
        assertEquals(MangaTextLanguage.CHINESE, PdfVerticalColumnReading.textLanguage("zh-Hans"))
        assertNull(PdfVerticalColumnReading.textLanguage("en"))
    }

    @Test
    fun mostCharactersInVerticalLinesIsAVerticalPage() {
        val lines = (0 until 6).map { tallLine("電車が止まったのは", 0.8 - 0.1 * it) }
        assertEquals(Decision.VERTICAL_LINES, PdfVerticalColumnReading.verticalDecision(lines))
        // Wide short lines are a horizontal page.
        val rows = (0 until 6).map { PdfOcrLine("電車が止まったのは、トンネル", 0.1, 0.1 + 0.1 * it, 0.8, 0.03) }
        assertEquals(Decision.HORIZONTAL, PdfVerticalColumnReading.verticalDecision(rows))
        // Fewer than six vertical characters are not enough.
        assertEquals(Decision.HORIZONTAL, PdfVerticalColumnReading.verticalDecision(listOf(tallLine("電車", 0.5))))
    }

    @Test
    fun littleJapaneseSendsAPageToItsGeometryAndAFullPageDoesNot() {
        assertTrue(PdfVerticalColumnReading.mayBeVerticalScan(emptyList()))
        val few = listOf(PdfOcrLine("電車が止まった", 0.1, 0.1, 0.8, 0.03))
        assertTrue(PdfVerticalColumnReading.mayBeVerticalScan(few))
        // 100 Japanese characters: Vision/ML Kit read the page, nothing more to look at.
        val many = listOf(PdfOcrLine("電".repeat(100), 0.1, 0.1, 0.8, 0.03))
        assertFalse(PdfVerticalColumnReading.mayBeVerticalScan(many))
        // Plenty of Japanese among much junk: less than half of the characters.
        val noisy = listOf(PdfOcrLine("電".repeat(100) + "x".repeat(150), 0.1, 0.1, 0.8, 0.03))
        assertTrue(PdfVerticalColumnReading.mayBeVerticalScan(noisy))
        // English text with no Japanese is an English page (not in iOS).
        val english = listOf(PdfOcrLine("The quick brown fox jumps over the lazy dog ".repeat(10), 0.1, 0.1, 0.8, 0.03))
        assertFalse(PdfVerticalColumnReading.mayBeVerticalScan(english))
        // Latin text in a book with a few Japanese words is still looked at.
        val mixed = listOf(PdfOcrLine("The quick brown fox ".repeat(30) + "電車", 0.1, 0.1, 0.8, 0.03))
        assertTrue(PdfVerticalColumnReading.mayBeVerticalScan(mixed))
    }

    @Test
    fun theClosestReadingInLengthWinsAndOneWithin12PercentStopsTheSearch() {
        val choice = PdfVerticalColumnReading.ColumnChoice(10)
        assertFalse(choice.offer("あいうえおかきくけこさし", "restacked")) // 12 for 10: 20 %
        assertEquals("restacked", choice.best?.second)
        assertFalse(choice.offer("あいうえおかきくけこさしすせ", "box")) // 14: worse
        assertEquals("restacked", choice.best?.second)
        assertTrue(choice.offer("あいうえおかきくけこさ", "box")) // 11: 10 %
        assertEquals("box", choice.best?.second)
        // Equally close: the earlier one stays.
        val tie = PdfVerticalColumnReading.ColumnChoice(10)
        assertFalse(tie.offer("あいうえおかき", "restacked")) // 7: 30 %
        assertFalse(tie.offer("あいうえおかきくけこさしす", "box")) // 13: 30 %
        assertEquals("restacked", tie.best?.second)
    }

    @Test
    fun aSparsePageIsNotTurnedBlackByTheContrastStretch() {
        val image = MangaGrayImage(300, 300, 255)
        for (y in 100 until 110) for (x in 100 until 110) image[y * 300 + x] = 0
        // 100 ink pixels of 90 000: well under 1 %.
        assertSame(image, PdfVerticalColumnGeometry.stretched(image))
        // A page with ink is stretched from its ink to its paper.
        val grey = MangaGrayImage(100, 100, 200)
        for (y in 0 until 50) for (x in 0 until 100) grey[y * 100 + x] = 60
        val stretched = PdfVerticalColumnGeometry.stretched(grey)
        assertEquals(0, stretched[0])
        assertEquals(255, stretched[99 * 100])
    }

    @Test
    fun columnsAreFoundRightToLeftWithBoxesOnThePage() {
        val layout = assertNotNull(PdfVerticalColumnGeometry.layout(syntheticPage()))
        assertTrue(layout.isVertical)
        assertEquals(6, layout.columns.size)
        assertEquals(16.0, layout.glyphSize, 0.5)
        // The rightmost column first: squares 300..315 of a 360 px page.
        val first = layout.columns.first()
        assertEquals(300, first.rect.minX)
        assertEquals(315, first.rect.maxX)
        assertEquals(300.0 / 360, first.box.left, 1e-6)
        assertEquals(16.0 / 360, first.box.width, 1e-6)
        assertEquals(40.0 / 360, first.box.top, 1e-6)
        assertEquals((9 * 22 + 16).toDouble() / 360, first.box.height, 1e-6)
        val lefts = layout.columns.map { it.box.left }
        assertEquals(lefts.sortedDescending(), lefts)
        for (column in layout.columns) assertEquals(10, column.location.glyphIDs.size)
    }

    @Test
    fun aColumnEmptyForMoreThanTwoAndAHalfGlyphsIsCutInTwo() {
        val page = syntheticPage(columns = 5, rows = 10)
        // Clear rows 4..6 of the first column: a gap of 3 rows (about 60 px, 3.75 glyphs).
        val columnLeft = 300
        for (y in 40 + 22 * 4 until 40 + 22 * 7) {
            for (x in columnLeft until columnLeft + 16) page[y * 360 + x] = 255
        }
        val layout = assertNotNull(PdfVerticalColumnGeometry.layout(page))
        // Five columns, the first of them in two tiers.
        assertEquals(6, layout.columns.size)
        assertEquals(layout.columns[0].rect.minX, layout.columns[1].rect.minX)
        assertTrue(layout.columns[0].rect.minY < layout.columns[1].rect.minY)
    }

    @Test
    fun aLeaningPageIsStraightenedBeforeItsColumnsAreCut() {
        val layout = assertNotNull(PdfVerticalColumnGeometry.layout(syntheticPage(skewDegrees = 1.5)))
        assertTrue(layout.skewDegrees in 0.3..2.5, "skew ${layout.skewDegrees}")
        assertTrue(layout.isVertical)
        assertEquals(6, layout.columns.size)
    }

    @Test
    fun rowsOfGlyphsAreNotVertical() {
        val layout = assertNotNull(PdfVerticalColumnGeometry.layout(syntheticPage(horizontal = true)))
        assertFalse(layout.isVertical)
        assertTrue(layout.columns.isEmpty())
    }

    @Test
    fun aColumnBoxKeepsItsSizeWhenThePageIsTurnedBack() {
        val rect = MangaPixelRect(minX = 100, minY = 200, maxX = 131, maxY = 399)
        val straight = PdfVerticalColumnGeometry.pageBox(rect, 1000, 2000, 0.0)
        assertEquals(0.1, straight.left, 1e-9)
        assertEquals(0.1, straight.top, 1e-9)
        assertEquals(0.032, straight.width, 1e-9)
        assertEquals(0.1, straight.height, 1e-9)
        val turned = PdfVerticalColumnGeometry.pageBox(rect, 1000, 2000, 1.5)
        // Size kept: no widening by the turn.
        assertEquals(straight.width, turned.width, 1e-9)
        assertEquals(straight.height, turned.height, 1e-9)
        // The centre moves with the turn, by a few glyphs at most.
        assertTrue(abs(turned.left - straight.left) < 0.03)
    }

    @Test
    fun aVerticalPageGivesOneLinePerColumnInReadingOrder() = runBlocking {
        var next = 0
        val recognizer = PdfColumnRecognizer { _, _, restacked ->
            if (restacked) columnTexts[next++] else null
        }
        val page = PdfVerticalColumnReading.read(syntheticPage(), emptyList(), "ja", recognizer, { true })
        assertEquals(Decision.VERTICAL_GEOMETRY, page.decision)
        assertEquals(6, page.columnCount)
        assertEquals(columnTexts, page.lines.map { it.text })
        assertEquals(List(6) { "restacked" }, page.tries)
        // Right to left, one box per column.
        val lefts = page.lines.map { it.left }
        assertEquals(lefts.sortedDescending(), lefts)
    }

    @Test
    fun aHorizontalOrEnglishPageKeepsTheRecognizersLines() = runBlocking {
        val recognizer = PdfColumnRecognizer { _, _, _ -> error("must not read a column") }
        val japanese = listOf(PdfOcrLine("電".repeat(120), 0.1, 0.1, 0.8, 0.03))
        val kept = PdfVerticalColumnReading.read(syntheticPage(), japanese, "ja", recognizer, { true })
        assertEquals(Decision.HORIZONTAL, kept.decision)
        assertSame(japanese, kept.lines)
        // An English book is never read by columns, whatever its ink looks like.
        val english = PdfVerticalColumnReading.read(syntheticPage(), emptyList(), "en", recognizer, { true })
        assertEquals(Decision.HORIZONTAL, english.decision)
        // Rows of glyphs on a page with no recognized text: the geometry says horizontal.
        val rows = PdfVerticalColumnReading.read(syntheticPage(horizontal = true), emptyList(), null, recognizer, { true })
        assertEquals(Decision.HORIZONTAL, rows.decision)
        assertTrue(rows.lines.isEmpty())
    }

    @Test
    fun aPageWhoseColumnsReadNothingKeepsTheRecognizersLines() = runBlocking {
        val recognizer = PdfColumnRecognizer { _, _, _ -> null }
        val recognized = listOf(PdfOcrLine("a", 0.1, 0.1, 0.1, 0.1))
        val page = PdfVerticalColumnReading.read(syntheticPage(), recognized, "ja", recognizer, { true })
        assertEquals(Decision.HORIZONTAL, page.decision)
        assertSame(recognized, page.lines)
    }

    @Test
    fun theColumnsStopWhenTheCallerIsCancelled() = runBlocking {
        var calls = 0
        lateinit var job: Job
        val recognizer = PdfColumnRecognizer { _, _, restacked ->
            if (!restacked) return@PdfColumnRecognizer null
            calls += 1
            if (calls == 2) job.cancel()
            columnTexts[calls - 1]
        }
        var finished = false
        job = launch {
            PdfVerticalColumnReading.read(syntheticPage(), emptyList(), "ja", recognizer, { true })
            finished = true
        }
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(finished)
        assertEquals(2, calls)
    }

    @Test
    fun theAnalysisOfASyntheticPageSeesItsSquaresAsGlyphs() {
        // The page the other tests stand on: 60 glyph-sized blobs.
        val analysis = MangaPageAnalysis(syntheticPage())
        val candidates = assertNotNull(PdfVerticalColumnGeometry.glyphCandidates(analysis))
        assertEquals(60, candidates.large.size)
        assertEquals(16.0, candidates.size, 0.5)
        assertTrue(PdfVerticalColumnGeometry.isColumnar(analysis, candidates.large, candidates.size))
    }
}

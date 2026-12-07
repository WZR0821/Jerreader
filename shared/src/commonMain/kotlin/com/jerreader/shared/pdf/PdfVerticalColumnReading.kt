package com.jerreader.shared.pdf

import com.jerreader.shared.manga.MangaCellShape
import com.jerreader.shared.manga.MangaGrayImage
import com.jerreader.shared.manga.MangaTextCrops
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.manga.MangaTextPolicy
import com.jerreader.shared.manga.MangaUnicode
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Reads one crop of a column and returns its text in reading order (null: nothing read). */
fun interface PdfColumnRecognizer {
    /**
     * [restacked]: the crop is the column re-laid as one horizontal line
     * (`MangaTextCrops.restackedVertical`); otherwise it is the column's
     * rectangle of the page as printed, standing upright.
     */
    suspend fun transcript(crop: MangaGrayImage, factor: Double, restacked: Boolean): String?
}

/** What a vertical page came to: one [PdfOcrLine] per column, right to left. */
class PdfVerticalColumnPage(
    val decision: PdfVerticalColumnReading.Decision,
    /** The lines to hand to [PdfOcrTextSelector]; the recognizer's own when [decision] is horizontal. */
    val lines: List<PdfOcrLine>,
    /** Which crop each column was read from (for the evaluation log). */
    val tries: List<String>,
    val columnCount: Int
)

/**
 * 2.7.0 SPEC 3.2: vertical Japanese on a scanned PDF page, read the way
 * comic text is read. Kotlin port of the decision and per-column reading of
 * iOS `PDFVerticalColumnReader`; the geometry half is
 * [PdfVerticalColumnGeometry]. Pure apart from the [PdfColumnRecognizer] it
 * is given, so a fake one tests it on the JVM.
 *
 * The page's whole-page recognition (ML Kit here, Vision on iOS) decides:
 * vertical lines hold most of the recognized characters, or it read little
 * Japanese while the page's ink stands in columns. Such a page is read again
 * column by column; a horizontal page keeps its lines unchanged.
 */
object PdfVerticalColumnReading {
    enum class Decision {
        /** The recognizer's lines kept: a horizontal page, or nothing to read. */
        HORIZONTAL,

        /** Most recognized characters sit in vertical lines. */
        VERTICAL_LINES,

        /** Little Japanese was read, but the ink stands in columns. */
        VERTICAL_GEOMETRY
    }

    /** Crops tried on a column, in order ([readColumn]). */
    val columnAttempts = listOf(RESTACKED, BOX)
    const val RESTACKED = "restacked"
    const val BOX = "box"

    /** A reading within this share of the column's character cells is taken at once. */
    const val ACCEPTED_LENGTH_ERROR = 0.12

    // region deciding

    /**
     * Japanese and Chinese books (and books with no language) can be set
     * vertically; null for anything else (an English book is not).
     */
    fun textLanguage(languageTag: String?): MangaTextLanguage? {
        val tag = languageTag?.lowercase()
        if (tag.isNullOrEmpty()) return MangaTextLanguage.JAPANESE
        if (tag.startsWith("ja")) return MangaTextLanguage.JAPANESE
        if (tag.startsWith("zh")) return MangaTextLanguage.CHINESE
        return null
    }

    /** Vertical lines hold most of the recognized characters ([PdfOcrTextSelector.verticalCharacterShare]). */
    fun verticalDecision(recognized: List<PdfOcrLine>): Decision {
        val (vertical, total) = PdfOcrTextSelector.verticalCharacterShare(recognized)
        return if (vertical >= 6 && vertical * 2 > total) Decision.VERTICAL_LINES else Decision.HORIZONTAL
    }

    /** The recognizer found little Japanese on the page: the page geometry decides. */
    fun mayBeVerticalScan(recognized: List<PdfOcrLine>): Boolean {
        var japanese = 0
        var total = 0
        var latin = 0
        for (line in recognized) {
            for (character in MangaUnicode.characters(line.text)) {
                if (MangaUnicode.isWhitespace(character)) continue
                total += 1
                if (MangaTextPolicy.isKana(character) || MangaTextPolicy.isHan(character)) {
                    japanese += 1
                } else if (character.length == 1 && (character[0] in 'a'..'z' || character[0] in 'A'..'Z')) {
                    latin += 1
                }
            }
        }
        // Not in iOS: a page with no Japanese and a lot of Latin text is an
        // English page, and the page geometry (a pass over every pixel) is
        // not run on it.
        if (japanese == 0 && latin >= LATIN_ONLY_LETTERS) return false
        return japanese < 80 || japanese * 2 < total
    }

    /** Letters of Latin text, with no Japanese at all, that make a page English without a look at its ink. */
    const val LATIN_ONLY_LETTERS = 300

    /** The decision from the recognized lines alone; [Decision.HORIZONTAL] with [mayBeVerticalScan] still open. */
    fun shouldAnalyzePage(decision: Decision, recognized: List<PdfOcrLine>): Boolean =
        decision != Decision.HORIZONTAL || mayBeVerticalScan(recognized)

    // endregion

    // region page

    /**
     * Reads [page] column by column when it is vertical. [recognized] are the
     * whole-page recognizer's lines (top-left unit boxes); [languageTag] the
     * reader's or the book's language. The result's lines replace
     * [recognized] for the selector; a horizontal page, or one in which no
     * column could be read, comes back with [recognized] itself. Cancelling
     * the caller stops it between columns.
     */
    suspend fun read(
        page: MangaGrayImage,
        recognized: List<PdfOcrLine>,
        languageTag: String?,
        recognizer: PdfColumnRecognizer,
        encodable: (String) -> Boolean,
        attempts: List<String> = columnAttempts
    ): PdfVerticalColumnPage {
        val unchanged = PdfVerticalColumnPage(Decision.HORIZONTAL, recognized, emptyList(), 0)
        val language = textLanguage(languageTag) ?: return unchanged
        val decision = verticalDecision(recognized)
        if (!shouldAnalyzePage(decision, recognized)) return unchanged
        currentCoroutineContext().ensureActive()
        val layout = PdfVerticalColumnGeometry.layout(page) ?: return unchanged
        currentCoroutineContext().ensureActive()
        if (!layout.isVertical || layout.columns.isEmpty()) return unchanged
        val lines = ArrayList<PdfOcrLine>()
        val tries = ArrayList<String>()
        for (column in layout.columns) {
            // A column at a time: a page with many columns stops here soon
            // after its reader leaves it.
            currentCoroutineContext().ensureActive()
            val reading = readColumn(column, layout, language, recognizer, encodable, attempts)
            tries.add(reading.used)
            if (reading.text.isEmpty()) continue
            lines.add(
                PdfOcrLine(
                    text = reading.text,
                    left = column.box.left,
                    top = column.box.top,
                    width = column.box.width,
                    height = column.box.height
                )
            )
        }
        if (lines.isEmpty()) return unchanged
        return PdfVerticalColumnPage(
            decision = if (decision == Decision.HORIZONTAL) Decision.VERTICAL_GEOMETRY else decision,
            lines = lines,
            tries = tries,
            columnCount = layout.columns.size
        )
    }

    // endregion

    // region column

    class ColumnReading(val text: String, val used: String)

    /**
     * The column read: its crop is tried as printed and re-laid as one line
     * (in the order of [attempts]) until a reading's length is within 12 % of
     * the column's character cells; otherwise the reading closest in length
     * wins. Each reading is tidied and its misread marks put back by the
     * shapes of the cells, but only the strokes (a long-vowel mark, a dash):
     * book type is not comic lettering, and a full stop drawn as a ring that
     * the ink threshold breaks in two would be taken for dots and turned
     * into an ellipsis.
     *
     * The crop is the column's rectangle of the page as printed, not
     * `MangaTextCrops.glyphsOnly`: the evaluation found that glyphsOnly loses
     * the thin strokes (一, 二) and many full stops, and a column without its
     * full stop runs sentences together.
     */
    suspend fun readColumn(
        column: PdfVerticalColumnGeometry.Column,
        layout: PdfVerticalColumnGeometry.Layout,
        language: MangaTextLanguage,
        recognizer: PdfColumnRecognizer,
        encodable: (String) -> Boolean,
        attempts: List<String> = columnAttempts
    ): ColumnReading {
        val analysis = layout.analysis
        val location = column.location
        val cells = MangaTextCrops.verticalCells(analysis, location)
        val shapes = cells.map { cell ->
            when (cell.shape) {
                MangaCellShape.DOTS, MangaCellShape.COLON, MangaCellShape.DOT -> MangaCellShape.GLYPH
                else -> cell.shape
            }
        }
        val choice = ColumnChoice(max(cells.size, 1))
        val factor = MangaTextCrops.readingFactor(layout.glyphSize)
        for (name in attempts) {
            currentCoroutineContext().ensureActive()
            val restacked = name == RESTACKED
            val crop = when (name) {
                RESTACKED -> MangaTextCrops.restackedVertical(analysis, location)
                BOX -> MangaTextCrops.box(analysis, column.rect, 24)
                else -> null
            } ?: continue
            val raw = recognizer.transcript(crop, factor, restacked).orEmpty()
            val text = cleaned(raw, language, shapes)
            if (!MangaTextPolicy.isPlausible(text, false, language, encodable)) continue
            if (choice.offer(text, name)) break
        }
        return choice.best?.let { ColumnReading(it.first, it.second) } ?: ColumnReading("", "none")
    }

    /** A reading tidied, then its misread strokes put back by the shapes of its cells and the characters around them. */
    fun cleaned(raw: String, language: MangaTextLanguage, shapes: List<MangaCellShape>): String {
        val text = MangaTextPolicy.tidy(raw, language)
        return MangaTextPolicy.repaired(
            text,
            shapes,
            vertical = language.supportsVerticalText,
            language = language
        )
    }

    /**
     * Which reading of a column to keep: the first within
     * [ACCEPTED_LENGTH_ERROR] of the [expected] character cells, otherwise
     * the closest in length (the earlier of two equally close).
     */
    class ColumnChoice(private val expected: Int) {
        /** The text and the name of the crop it came from. */
        var best: Pair<String, String>? = null
            private set
        private var bestScore = Double.MAX_VALUE

        /** Offers a reading; true when it is close enough to stop trying. */
        fun offer(text: String, name: String): Boolean {
            val count = MangaUnicode.characters(text).count { !MangaUnicode.isWhitespace(it) }
            val score = abs(count - expected).toDouble() / expected.toDouble()
            if (best == null || score < bestScore) {
                best = text to name
                bestScore = score
            }
            return score <= ACCEPTED_LENGTH_ERROR
        }
    }

    // endregion
}

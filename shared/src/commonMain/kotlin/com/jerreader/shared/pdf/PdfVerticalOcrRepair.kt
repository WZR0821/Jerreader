package com.jerreader.shared.pdf

import com.jerreader.shared.manga.MangaUnicode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * One character a page recognizer read: its text and box in page pixels
 * (top-left origin) and the recognizer's confidence, 0 to 1 (ML Kit's
 * `Text.Symbol`).
 */
data class PdfOcrSymbol(
    val text: String,
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
    val confidence: Double
)

/**
 * One line a page recognizer read (ML Kit's `Text.Line`): text, box in page
 * pixels (top-left origin), [angle] in degrees as ML Kit gives it (about 0
 * for horizontal text, about 90 for a column of vertical text, 90 less the
 * page's skew), and its [symbols] in the order read (empty when the
 * recognizer gave none).
 */
data class PdfOcrRecognizedLine(
    val text: String,
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
    val angle: Double,
    val symbols: List<PdfOcrSymbol>
)

/**
 * 2.7.0 SPEC 3.2 on Android: a vertical scanned page rebuilt from what the
 * whole-page recognizer read, character by character, with the geometry
 * the comic reader works by. ML Kit reads vertical Japanese by itself, but
 * hands it over in pieces the selector cannot use as they are: furigana as
 * lines or characters of their own, beside or inside the column they
 * annotate; a column cut in two lines; stray marks after a column's last
 * character. Reading the page again column by column
 * ([PdfVerticalColumnReading], iOS's way) was slower by 10 to 25 times and
 * read worse than ML Kit's own pass on the emulator evaluation.
 *
 * Here every character of a vertical line is put back where it stands on
 * the page: the skew is the angle of the lines, the glyph size ([Result.em])
 * the width of the full-size characters; the full-size characters gather
 * into columns along the skew (a gap of 2.5 glyphs or more down a column
 * starts a tier); a narrow character 0.45 to 1.2 glyphs right of its column
 * is ruby and is dropped, as is a "column" of such characters beside a
 * column; a mark read after a column's last character with next to no
 * confidence (ML Kit's habit) is dropped; a 1 before a kanji is 一. Each
 * column becomes one [PdfOcrLine] (its text top to bottom, its box one glyph
 * wide round the column's axis), right to left: what [PdfOcrTextSelector]
 * reads a vertical page from. Lines that are not vertical stay as read.
 *
 * Pure, no Android types; the thresholds were tuned offline on the 2.7.0
 * evaluation pages read by ML Kit on the emulator
 * (`pdf-eval-android`, notes `android-vertical-v2.md`).
 */
object PdfVerticalOcrRepair {
    class Result(
        /** Columns in reading order (right to left, a column's tiers top to bottom), then the lines that are not vertical. */
        val lines: List<PdfOcrLine>,
        val columnCount: Int,
        val rubyDropped: Int,
        val strayDropped: Int,
        val skewDegrees: Double,
        /** The glyph size in page pixels (the width ML Kit gives a full-size character). */
        val em: Double
    )

    /** Fewer characters in vertical lines than this: nothing to rebuild. */
    const val MINIMUM_SYMBOLS = 12

    /**
     * The page's columns rebuilt from [lines] (page pixels of a
     * [pageWidth] x [pageHeight] bitmap), or null when there is nothing to
     * rebuild: no vertical lines, too few characters, or a vertical line
     * without its characters (the caller keeps the recognizer's lines).
     */
    fun repair(lines: List<PdfOcrRecognizedLine>, pageWidth: Int, pageHeight: Int): Result? {
        if (pageWidth <= 0 || pageHeight <= 0) return null
        val width = pageWidth.toDouble()
        val height = pageHeight.toDouble()
        val verticalLines = ArrayList<Int>()
        val otherLines = ArrayList<Int>()
        for ((index, line) in lines.withIndex()) {
            if (isVertical(line)) verticalLines.add(index) else otherLines.add(index)
        }
        if (verticalLines.isEmpty()) return null
        if (verticalLines.any { index -> lines[index].symbols.none { it.text.isNotBlank() } }) return null
        val symbols = ArrayList<Glyph>()
        for (index in verticalLines) {
            val line = lines[index]
            for (symbol in line.symbols) {
                if (symbol.text.isBlank() || !(symbol.right > symbol.left) || !(symbol.bottom > symbol.top)) continue
                symbols.add(Glyph(symbol, index, line.angle))
            }
        }
        if (symbols.size < MINIMUM_SYMBOLS) return null

        val skew = skewDegrees(symbols)
        val slope = tan(skew * PI / 180)
        val widths = symbols.map { it.width }
        val p75 = percentile(widths, 0.75)
        val em = median(widths.filter { it >= 0.7 * p75 })
        if (!(em > 0)) return null
        for (glyph in symbols) glyph.u = glyph.x - (glyph.y - height / 2) * slope

        val columns = columns(symbols, em)
        if (columns.isEmpty()) return null
        var ruby = 0
        var stray = 0
        for (glyph in symbols) {
            var best: Column? = null
            var bestDistance = 0.0
            for (column in columns) {
                if (glyph.y < column.top - 1.5 * em || glyph.y > column.bottom + 1.5 * em) continue
                val distance = glyph.u - column.axis
                if (best == null || abs(distance) < abs(bestDistance)) {
                    best = column
                    bestDistance = distance
                }
            }
            val nearest = best
            when {
                nearest == null -> stray += 1
                bestDistance >= -0.5 * em && bestDistance <= 0.45 * em -> nearest.members.add(glyph)
                bestDistance > 0 && bestDistance <= 1.2 * em && glyph.width < 0.8 * em -> ruby += 1
                else -> stray += 1
            }
        }

        val built = ArrayList<Pair<PdfOcrLine, Double>>()
        for (column in columns) {
            val members = trimmed(deduplicated(column.members, em))
            if (members.isEmpty()) continue
            val text = repairedOne(members.joinToString("") { it.symbol.text })
            val top = members.minOf { it.symbol.top }
            val bottom = members.maxOf { it.symbol.bottom }
            val centerX = column.axis + ((top + bottom) / 2 - height / 2) * slope
            val line = PdfOcrLine(
                text = text,
                left = (centerX - em / 2) / width,
                top = top / height,
                width = em / width,
                height = (bottom - top) / height
            )
            built.add(line to centerX)
        }
        if (built.isEmpty()) return null
        val ordered = insertionSorted(built) { lhs, rhs ->
            if (abs(lhs.second - rhs.second) > 0.6 * em) lhs.second > rhs.second else lhs.first.top < rhs.first.top
        }.map { it.first }
        val others = otherLines.mapNotNull { index ->
            val line = lines[index]
            if (line.text.isBlank() || !(line.right > line.left) || !(line.bottom > line.top)) return@mapNotNull null
            PdfOcrLine(
                text = line.text,
                left = line.left / width,
                top = line.top / height,
                width = (line.right - line.left) / width,
                height = (line.bottom - line.top) / height
            )
        }
        return Result(
            lines = ordered + others,
            columnCount = ordered.size,
            rubyDropped = ruby,
            strayDropped = stray,
            skewDegrees = skew,
            em = em
        )
    }

    // region geometry

    private class Glyph(val symbol: PdfOcrSymbol, val line: Int, val angle: Double) {
        val x: Double get() = (symbol.left + symbol.right) / 2
        val y: Double get() = (symbol.top + symbol.bottom) / 2
        val width: Double get() = symbol.right - symbol.left

        /** The position across the columns, the skew taken out. */
        var u = 0.0
    }

    private class Column(val axis: Double, val top: Double, val bottom: Double, val width: Double) {
        val members = ArrayList<Glyph>()
    }

    /** ML Kit gives a column of vertical text an angle near 90 (or -90); 0 for a line read across. */
    private fun isVertical(line: PdfOcrRecognizedLine): Boolean =
        abs(line.angle - 90) <= 15 || abs(line.angle + 90) <= 15

    /** The skew: 90 less the angle of the vertical lines of five characters or more, the median by characters. */
    private fun skewDegrees(symbols: List<Glyph>): Double {
        val byLine = LinkedHashMap<Int, MutableList<Glyph>>()
        for (glyph in symbols) byLine.getOrPut(glyph.line) { ArrayList() }.add(glyph)
        val angles = ArrayList<Double>()
        for (glyphs in byLine.values) {
            if (glyphs.size < 5) continue
            val angle = glyphs[0].angle
            val skew = if (angle > 0) 90 - angle else -90 - angle
            repeat(glyphs.size) { angles.add(skew) }
        }
        if (angles.isEmpty()) return 0.0
        return median(angles).coerceIn(-5.0, 5.0)
    }

    /**
     * The columns: the full-size characters (0.6 glyph wide or more) in
     * order across the page, a gap over 0.45 glyph starting the next
     * column; a gap over 2.5 glyphs down a column starts a tier; a column of
     * narrow characters 0.45 to 1.2 glyphs right of another is ruby.
     */
    private fun columns(symbols: List<Glyph>, em: Double): List<Column> {
        val wide = symbols.filter { it.width >= 0.6 * em }.sortedBy { it.u }
        val clusters = ArrayList<MutableList<Glyph>>()
        for (glyph in wide) {
            val last = clusters.lastOrNull()
            if (last != null && glyph.u - last.last().u <= 0.45 * em) last.add(glyph) else clusters.add(arrayListOf(glyph))
        }
        val groups = ArrayList<List<Glyph>>()
        for (cluster in clusters) {
            val down = cluster.sortedBy { it.y }
            var tier = arrayListOf(down[0])
            var tierBottom = down[0].symbol.bottom
            for (glyph in down.drop(1)) {
                if (glyph.symbol.top - tierBottom > 2.5 * em) {
                    groups.add(tier)
                    tier = arrayListOf(glyph)
                    tierBottom = glyph.symbol.bottom
                } else {
                    tier.add(glyph)
                    tierBottom = max(tierBottom, glyph.symbol.bottom)
                }
            }
            groups.add(tier)
        }
        val columns = groups.map { group ->
            Column(
                axis = median(group.map { it.u }),
                top = group.minOf { it.symbol.top },
                bottom = group.maxOf { it.symbol.bottom },
                width = median(group.map { it.width })
            )
        }
        fun beside(column: Column, other: Column): Boolean {
            val distance = column.axis - other.axis
            return distance > 0.45 * em && distance < 1.2 * em && column.top < other.bottom && other.top < column.bottom
        }
        val narrow = columns.filter { it.width < 0.62 * em }
        val ruby = narrow.filter { column -> columns.any { other -> other !== column && other !in narrow && beside(column, other) } }
        return columns.filter { column -> ruby.none { it === column } }
    }

    // endregion

    // region text

    /** Two characters on one cell from two of the recognizer's lines: the more confident stays. */
    private fun deduplicated(members: List<Glyph>, em: Double): List<Glyph> {
        val result = ArrayList<Glyph>()
        for (glyph in members.sortedBy { it.y }) {
            val last = result.lastOrNull()
            if (last != null && abs(glyph.y - last.y) < 0.25 * em && glyph.line != last.line) {
                if (glyph.symbol.confidence > last.symbol.confidence) result[result.size - 1] = glyph
                continue
            }
            result.add(glyph)
        }
        return result
    }

    private val trailingMarks = setOf("、", "。", ",", ".", "・", "·", "'", "\"", "`")

    /** Marks ML Kit reads after a column's last character with next to no confidence (under 0.075) are not on the page. */
    private fun trimmed(members: List<Glyph>): List<Glyph> {
        var end = members.size
        while (end > 0 && members[end - 1].symbol.text in trailingMarks && members[end - 1].symbol.confidence < 0.075) end -= 1
        return members.subList(0, end)
    }

    /** A 1 before a kanji, not after a digit or a Latin letter, is the kanji 一 (一人, 一枚). */
    internal fun repairedOne(text: String): String {
        val characters = MangaUnicode.characters(text).toMutableList()
        for (index in characters.indices) {
            if (characters[index] != "1" && characters[index] != "１") continue
            val after = characters.getOrNull(index + 1) ?: continue
            val before = characters.getOrNull(index - 1)
            if (!isHan(after)) continue
            if (before != null && before.length == 1 && (before[0] in '0'..'9' || before[0] in 'a'..'z' || before[0] in 'A'..'Z')) continue
            characters[index] = "一"
        }
        return characters.joinToString("")
    }

    private fun isHan(character: String): Boolean = character == "々" || character == "〆" ||
        MangaUnicode.codePoints(character).any { it in 0x4E00..0x9FFF || it in 0x3400..0x4DBF }

    // endregion

    // region numbers

    /** The median; the mean of the middle two for an even count. */
    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2
    }

    /** The value at [fraction] of the sorted values, rounded to the nearest index. */
    private fun percentile(values: List<Double>, fraction: Double): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val index = (fraction * (sorted.size - 1) + 0.5).toInt().coerceIn(0, sorted.size - 1)
        return sorted[index]
    }

    /** A stable insertion sort: [before] need not be a strict weak ordering. */
    private fun <T> insertionSorted(items: List<T>, before: (T, T) -> Boolean): List<T> {
        val result = ArrayList<T>(items.size)
        for (item in items) {
            var position = result.size
            while (position > 0 && before(item, result[position - 1])) position--
            result.add(position, item)
        }
        return result
    }

    // endregion
}

package com.jerreader.shared.pdf

import com.jerreader.shared.manga.MangaBlob
import com.jerreader.shared.manga.MangaGlyphLayout
import com.jerreader.shared.manga.MangaGrayImage
import com.jerreader.shared.manga.MangaPageAnalysis
import com.jerreader.shared.manga.MangaPixelRect
import com.jerreader.shared.manga.MangaTextLocation
import com.jerreader.shared.manga.MangaTextLocator
import com.jerreader.shared.manga.MangaTextSource
import com.jerreader.shared.manga.swiftRounded
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * 2.7.0 SPEC 3.2, the page geometry of a vertical scanned PDF page: the page
 * straightened and its glyphs gathered into columns with the comic page
 * geometry ([MangaTextLocator.analyzeGlyphs], which marks the furigana and
 * keeps them out). Kotlin port of the geometry half of iOS
 * `PDFVerticalColumnReader` (`PDFVerticalColumnReader.swift`), step by step;
 * the 2.7.0 Mac evaluation (`pdf-eval/RESULTS.md`) tuned every number here.
 * Pure: no Android types, so it runs on the JVM.
 *
 * Differences from iOS, all on purpose: the column boxes are [PdfOcrBox]es
 * with a top-left origin (what [PdfOcrLine] takes) instead of Vision's lower
 * left; ids are `Int` blob indices; the sort of the columns is an insertion
 * sort (the comparison is not a strict weak ordering, which the JVM's TimSort
 * rejects); and [stretched] leaves a page alone when it has no ink to
 * stretch to (see there).
 */
object PdfVerticalColumnGeometry {
    /** One column (or one tier of a column) of a page. */
    class Column(
        val location: MangaTextLocation,
        /** On the straightened page, in pixels of [Layout.analysis]. */
        val rect: MangaPixelRect,
        /** On the page as given, unit coordinates with a top-left origin. */
        val box: PdfOcrBox
    )

    class Layout(
        /** The straightened page. */
        val analysis: MangaPageAnalysis,
        val glyphSize: Double,
        val skewDegrees: Double,
        /** The ink reads in columns. */
        val isVertical: Boolean,
        /** Right to left, then top to bottom. */
        val columns: List<Column>
    )

    class GlyphCandidates(
        val size: Double,
        /** Everything that may be text, furigana and marks included. */
        val all: List<Int>,
        /** Glyph-sized blobs. */
        val large: List<Int>
    )

    /** The page straightened and its glyphs gathered into columns; null when the page has no usable ink. */
    fun layout(page: MangaGrayImage): Layout? {
        val gray = stretched(page)
        val first = MangaPageAnalysis(gray)
        val firstGlyphs = glyphCandidates(first) ?: return null
        val skew = skewDegrees(first, firstGlyphs.large, firstGlyphs.size)
        var analysis = first
        var glyphs = firstGlyphs
        if (abs(skew) >= 0.15) {
            val straightened = rotated(gray, skew, first.paperWhite)
            val second = MangaPageAnalysis(straightened)
            val secondGlyphs = glyphCandidates(second) ?: return null
            analysis = second
            glyphs = secondGlyphs
        }
        val size = glyphs.size
        if (!isColumnar(analysis, glyphs.large, size)) {
            return Layout(analysis, size, skew, isVertical = false, columns = emptyList())
        }
        var ids = glyphs.all
        var pageLayout = MangaTextLocator.analyzeGlyphs(
            analysis, ids, detectsFurigana = true, forcesVertical = true
        )
        // Dense furigana run together into tall blobs that pass for glyphs
        // and stand as columns of their own; such a column is taken out
        // (its narrow blobs left out of the page) and the page judged again.
        val rubyRuns = furiganaRuns(analysis, ids, pageLayout.lineCenters, pageLayout.glyphSize)
        if (rubyRuns.isNotEmpty()) {
            ids = ids.filter { it !in rubyRuns }
            pageLayout = MangaTextLocator.analyzeGlyphs(
                analysis, ids, detectsFurigana = true, forcesVertical = true
            )
        }
        if (pageLayout.lineCenters.isEmpty() || pageLayout.glyphSize < 6) return null
        val pageRect = analysis.bounds(ids) ?: return null
        val pageLocation = MangaTextLocation(
            source = MangaTextSource.FREE_TEXT,
            bounds = pageRect,
            textBounds = pageRect,
            layout = pageLayout,
            inkIDs = ids,
            region = null,
            isInverted = false
        )
        val lines = MangaTextLocator.textLines(analysis, pageLocation)
        val columns = ArrayList<Column>()
        for (line in lines) {
            for (segment in tiers(line.glyphIDs, analysis, pageLayout.glyphSize)) {
                val rect = analysis.bounds(segment) ?: continue
                val layout = MangaGlyphLayout(
                    glyphSize = pageLayout.glyphSize,
                    isVertical = true,
                    lineCenters = listOf((rect.minX + rect.maxX).toDouble() / 2)
                )
                val location = MangaTextLocation(
                    source = MangaTextSource.FREE_TEXT,
                    bounds = rect,
                    textBounds = rect,
                    layout = layout,
                    inkIDs = segment,
                    region = null,
                    isInverted = false
                )
                columns.add(Column(location, rect, pageBox(rect, analysis.width, analysis.height, skew)))
            }
        }
        val glyphSize = pageLayout.glyphSize
        val ordered = insertionSorted(columns) { lhs, rhs ->
            val lhsX = (lhs.rect.minX + lhs.rect.maxX).toDouble() / 2
            val rhsX = (rhs.rect.minX + rhs.rect.maxX).toDouble() / 2
            if (abs(lhsX - rhsX) > 0.6 * glyphSize) lhsX > rhsX else lhs.rect.minY < rhs.rect.minY
        }
        return Layout(analysis, glyphSize, skew, isVertical = true, columns = ordered)
    }

    /**
     * The page's contrast stretched from its darkest ink (the 1st
     * percentile) to its paper (the median, less a margin): a light scan of
     * thin type otherwise breaks every stroke at the comic ink threshold and
     * the glyphs fall apart into specks.
     *
     * Not in iOS: a page with under 1 % ink has the 1st percentile on its
     * paper, and the formula then turns everything black; such a page (ink
     * and paper within 24 grey levels of each other) is returned as it is.
     */
    fun stretched(gray: MangaGrayImage): MangaGrayImage {
        val histogram = IntArray(256)
        for (value in gray.pixels) histogram[value.toInt() and 0xFF] += 1
        fun percentile(fraction: Double): Int {
            val target = (gray.pixels.size.toDouble() * fraction).toInt()
            var seen = 0
            for (value in 0 until 256) {
                seen += histogram[value]
                if (seen > target) return value
            }
            return 255
        }
        val ink = percentile(0.01)
        val paper = percentile(0.5)
        if (paper - ink < 24) return gray
        val span = max(paper - 24 - ink, 40)
        val table = ByteArray(256)
        for (value in 0 until 256) {
            table[value] = ((value - ink) * 255 / span).coerceIn(0, 255).toByte()
        }
        val out = ByteArray(gray.pixels.size)
        for (index in out.indices) out[index] = table[gray.pixels[index].toInt() and 0xFF]
        return MangaGrayImage(gray.width, gray.height, out)
    }

    /**
     * The ink that may be text: not touching the page edge, not a drawing or
     * a rule, not a speck; and the glyph size (`analyzeGlyphs`' rule).
     */
    fun glyphCandidates(analysis: MangaPageAnalysis): GlyphCandidates? {
        val blobs = analysis.inkBlobs
        val maximum = max(analysis.width, analysis.height).toDouble() * 0.06
        val sized = ArrayList<Pair<Int, MangaBlob>>()
        for ((index, blob) in blobs.withIndex()) {
            if (blob.area >= 4 && !blob.touchesBorder && blob.dimension <= maximum) sized.add(index to blob)
        }
        if (sized.size < 12) return null
        val dimensions = sized.map { it.second.dimension }.sortedDescending()
        // `analyzeGlyphs`' rule (the sixth largest), but never below the size
        // of the blobs that hold the first 30 % of the ink: on a page set
        // with furigana throughout, ruby kana and the pieces of split kanji
        // outnumber whole glyphs and pull the sixth down to ruby size.
        var size = dimensions[min(dimensions.size - 1, dimensions.size / 6)]
        val byDimension = sized.sortedByDescending { it.second.dimension }
        var totalInk = 0L
        for ((_, blob) in byDimension) totalInk += blob.area
        var inked = 0L
        for ((_, blob) in byDimension) {
            inked += blob.area
            if (inked.toDouble() >= 0.3 * totalInk.toDouble()) {
                size = max(size, blob.dimension)
                break
            }
        }
        if (size < 8) return null
        val all = sized.filter { it.second.dimension <= 2.5 * size && it.second.dimension >= 0.08 * size }.map { it.first }
        val large = sized.filter { it.second.dimension >= 0.7 * size && it.second.dimension <= 2.5 * size }.map { it.first }
        if (large.size < 8) return null
        return GlyphCandidates(size, all, large)
    }

    /**
     * The angle (degrees) the columns lean by: the one under which the glyph
     * centres stack into the sharpest columns. Positive when the columns'
     * tops lean left, that is when x grows with y.
     */
    fun skewDegrees(analysis: MangaPageAnalysis, ids: List<Int>, size: Double): Double {
        val bin = max(size * 0.25, 2.0)
        val xs = DoubleArray(ids.size) { analysis.inkBlobs[ids[it]].centerX }
        val ys = DoubleArray(ids.size) { analysis.inkBlobs[ids[it]].centerY }
        var best = 0.0
        var bestScore = -1.0
        var angle = -3.0
        while (angle <= 3.0001) {
            val slope = tan(angle * PI / 180)
            val counts = HashMap<Int, Int>()
            for (index in xs.indices) {
                val key = floor((xs[index] - ys[index] * slope) / bin).toInt()
                counts[key] = (counts[key] ?: 0) + 1
            }
            var score = 0.0
            for (count in counts.values) score += (count * count).toDouble()
            if (score > bestScore + 1e-9 || (abs(score - bestScore) <= 1e-9 && abs(angle) < abs(best))) {
                bestScore = score
                best = angle
            }
            angle += 0.1
        }
        return swiftRounded(best * 10) / 10
    }

    /** The page turned so a column leaning by [degrees] stands upright; what comes in from outside is paper. */
    fun rotated(gray: MangaGrayImage, degrees: Double, fill: Int): MangaGrayImage {
        val width = gray.width
        val height = gray.height
        val radians = degrees * PI / 180
        val cosine = cos(radians)
        val sine = sin(radians)
        val centerX = width.toDouble() / 2
        val centerY = height.toDouble() / 2
        val source = gray.pixels
        val out = ByteArray(width * height) { fill.toByte() }
        for (y in 0 until height) {
            val dy = y.toDouble() - centerY
            for (x in 0 until width) {
                val dx = x.toDouble() - centerX
                val sx = centerX + dx * cosine + dy * sine
                val sy = centerY - dx * sine + dy * cosine
                val x0 = floor(sx).toInt()
                val y0 = floor(sy).toInt()
                if (x0 < 0 || y0 < 0 || x0 + 1 >= width || y0 + 1 >= height) continue
                val fx = sx - x0
                val fy = sy - y0
                val p00 = (source[y0 * width + x0].toInt() and 0xFF).toDouble()
                val p10 = (source[y0 * width + x0 + 1].toInt() and 0xFF).toDouble()
                val p01 = (source[(y0 + 1) * width + x0].toInt() and 0xFF).toDouble()
                val p11 = (source[(y0 + 1) * width + x0 + 1].toInt() and 0xFF).toDouble()
                val top = p00 + (p10 - p00) * fx
                val bottom = p01 + (p11 - p01) * fx
                out[y * width + x] = swiftRounded(top + (bottom - top) * fy).coerceIn(0.0, 255.0).toInt().toByte()
            }
        }
        return MangaGrayImage(width, height, out)
    }

    /**
     * A rectangle of the straightened page as a box on the page as given
     * (unit coordinates, top-left origin): its centre turned back with the
     * page, its size kept. (The box around the turned rectangle would be a
     * glyph wider at 1.5 degrees and reach into the next column.)
     */
    fun pageBox(rect: MangaPixelRect, width: Int, height: Int, skew: Double): PdfOcrBox {
        val pageWidth = width.toDouble()
        val pageHeight = height.toDouble()
        val radians = skew * PI / 180
        val dx = (rect.minX + rect.maxX + 1).toDouble() / 2 - pageWidth / 2
        val dy = (rect.minY + rect.maxY + 1).toDouble() / 2 - pageHeight / 2
        val centerX = pageWidth / 2 + dx * cos(radians) + dy * sin(radians)
        val centerY = pageHeight / 2 - dx * sin(radians) + dy * cos(radians)
        val boxWidth = rect.width.toDouble()
        val boxHeight = rect.height.toDouble()
        val minX = max(centerX - boxWidth / 2, 0.0)
        val maxX = min(centerX + boxWidth / 2, pageWidth)
        val minY = max(centerY - boxHeight / 2, 0.0)
        val maxY = min(centerY + boxHeight / 2, pageHeight)
        return PdfOcrBox(
            left = minX / pageWidth,
            top = minY / pageHeight,
            width = max(maxX - minX, 1.0) / pageWidth,
            height = max(maxY - minY, 1.0) / pageHeight
        )
    }

    /**
     * Whether the glyphs stand in columns: most have a close neighbour above
     * or below them and far fewer one beside them (centres at least 0.75
     * glyph apart, so the halves of one kanji never vote).
     */
    fun isColumnar(analysis: MangaPageAnalysis, ids: List<Int>, size: Double): Boolean {
        val blobs = ids.map { analysis.inkBlobs[it] }
        if (blobs.size < 8) return false
        // A grid of cells one glyph wide, so neighbours are found nearby only.
        val cell = max(size, 4.0)
        val grid = HashMap<Long, MutableList<Int>>()
        fun key(x: Int, y: Int): Long = x.toLong() * 100_003L + y.toLong()
        for ((index, blob) in blobs.withIndex()) {
            grid.getOrPut(key((blob.centerX / cell).toInt(), (blob.centerY / cell).toInt())) { ArrayList() }.add(index)
        }
        var vertical = 0
        var horizontal = 0
        for ((index, a) in blobs.withIndex()) {
            val gx = (a.centerX / cell).toInt()
            val gy = (a.centerY / cell).toInt()
            var hasVertical = false
            var hasHorizontal = false
            for (nx in gx - 2..gx + 2) {
                for (ny in gy - 2..gy + 2) {
                    val neighbours = grid[key(nx, ny)] ?: continue
                    for (other in neighbours) {
                        if (other == index) continue
                        val b = blobs[other]
                        val (dx, dy) = a.gaps(b)
                        val centerDX = abs(a.centerX - b.centerX)
                        val centerDY = abs(a.centerY - b.centerY)
                        if (centerDX <= 0.45 * size && centerDY >= 0.75 * size && dy.toDouble() <= 0.45 * size) {
                            hasVertical = true
                        }
                        if (centerDY <= 0.45 * size && centerDX >= 0.75 * size && dx.toDouble() <= 0.45 * size) {
                            hasHorizontal = true
                        }
                    }
                }
            }
            if (hasVertical) vertical += 1
            if (hasHorizontal) horizontal += 1
        }
        return vertical.toDouble() >= 0.4 * blobs.size.toDouble() && vertical >= 2 * horizontal
    }

    /**
     * The blobs of "columns" that are furigana run together: a column whose
     * glyph-sized blobs are mostly narrow (under 0.62 glyph wide) and that
     * stands 0.45-1.2 glyph right of another column.
     */
    fun furiganaRuns(analysis: MangaPageAnalysis, ids: List<Int>, centers: List<Double>, size: Double): Set<Int> {
        if (centers.size < 2 || size <= 0) return emptySet()
        val runs = HashSet<Int>()
        for (center in centers) {
            if (centers.none { center - it > 0.45 * size && center - it < 1.2 * size }) continue
            val members = ids.filter {
                val blob = analysis.inkBlobs[it]
                abs(blob.centerX - center) <= 0.35 * size && blob.dimension >= 0.7 * size
            }
            if (members.isEmpty()) continue
            val narrow = members.count { analysis.inkBlobs[it].width.toDouble() < 0.62 * size }
            if (narrow.toDouble() < 0.6 * members.size.toDouble()) continue
            for (id in ids) {
                val blob = analysis.inkBlobs[id]
                if (abs(blob.centerX - center) <= 0.35 * size && blob.width.toDouble() < 0.62 * size) {
                    runs.add(id)
                }
            }
        }
        return runs
    }

    /**
     * A column cut where it is empty for more than two and a half glyphs:
     * the tiers of a page set in two bands, a running head or a folio.
     */
    fun tiers(ids: List<Int>, analysis: MangaPageAnalysis, size: Double): List<List<Int>> {
        val sorted = ids.sortedBy { analysis.inkBlobs[it].minY }
        val result = ArrayList<List<Int>>()
        var current = ArrayList<Int>()
        var bottom = Int.MIN_VALUE
        for (id in sorted) {
            val blob = analysis.inkBlobs[id]
            if (current.isNotEmpty() && (blob.minY - bottom).toDouble() > 2.5 * size) {
                result.add(current)
                current = ArrayList()
                bottom = Int.MIN_VALUE
            }
            current.add(id)
            bottom = max(bottom, blob.maxY)
        }
        if (current.isNotEmpty()) result.add(current)
        // A tier of a few specks is not text.
        return result.filter { tier -> tier.any { analysis.inkBlobs[it].dimension >= 0.5 * size } }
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
}

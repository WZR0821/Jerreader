package com.jerreader.shared.manga

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// 截图成册（2.6.0）的两端共用规则：把一批漫画截图排序、裁掉界面边框、去重、挑出全黑图，
// 条漫模式下找出相邻截图的重叠、把整条重新切页。这里只有纯计算，不依赖 Android Bitmap；
// 像素先压成一份 `ScreenshotSignature`（每行 128 段的均值和起伏、每列 128 段的均值和起伏），
// 之后的规则都只看这份摘要，一批几十张截图也不用同时留着整张像素。
//
// iOS 的逐条同规则移植在 `Jerreader/Data/Services/ScreenshotComicRules.swift`；两端用同一份
// `shared/parity/screenshot_comic.json` 核对（安卓 `ScreenshotComicParityTest`，iOS 主机测试
// `screenshot-comic`），改规则先改用例。全部是整数运算（只有重叠打分用 Double，两端运算顺序相同），
// 两端逐位一致。
//
// 阈值的依据（2.6.0 用 Pepper&Carrot、Garo、Black Jack 真实页面合成的截图实测，
// 脚本和结果留在仓库外的工作目录）写在各常量旁边。
//
// 思路参考：感知哈希用的是公开的 dHash 做法（Neal Krawetz 的 "Kind of Like That"），
// 条漫按空白横带切页是常见做法；没有拷贝任何 GPL 项目的代码。

/** One picked picture's sort keys (rule 1). */
data class ScreenshotSortItem(
    val fileName: String,
    /** When the picture was taken (ms since 1970), if the picker gave it. */
    val captureTimeMillis: Long?,
    /** Its place in the user's selection, 0 first. */
    val selectionIndex: Int
)

/** A rectangle of whole pixels, half-open: x0 until x1, y0 until y1. */
data class ScreenshotBox(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
    val width: Int get() = max(0, x1 - x0)
    val height: Int get() = max(0, y1 - y0)
    val isEmpty: Boolean get() = x1 <= x0 || y1 <= y0

    /** The smallest box holding both. */
    fun union(other: ScreenshotBox): ScreenshotBox =
        ScreenshotBox(min(x0, other.x0), min(y0, other.y0), max(x1, other.x1), max(y1, other.y1))

    companion object {
        fun full(width: Int, height: Int): ScreenshotBox = ScreenshotBox(0, 0, width, height)
    }
}

/**
 * What the rules keep of one picture, made once from its pixels
 * (`ScreenshotComicRules.signature`). Luma is (77 R + 150 G + 29 B + 128) >> 8.
 *
 * - Rows: every pixel row split into `bins` (at most 128) runs of columns,
 *   bin b holding columns b * width / bins until (b + 1) * width / bins; for
 *   each run the rounded mean luma and the spread (brightest minus darkest).
 * - Columns: every pixel column split into `bands` (at most 128) runs of rows
 *   the same way, mean and spread of each.
 * - `pixelHash`: FNV-1a 64 over the R, G, B bytes of every pixel, row-major.
 * - A 32 × 32 (or smaller) grid of mean luma over the whole picture.
 */
class ScreenshotSignature internal constructor(
    val width: Int,
    val height: Int,
    val bins: Int,
    /** height × bins, row-major; read as `toInt() and 0xFF`. Do not modify. */
    val rowMean: ByteArray,
    val rowSpread: ByteArray,
    val bands: Int,
    /** bands × width, band-major. */
    val columnMean: ByteArray,
    val columnSpread: ByteArray,
    val pixelHash: Long,
    val thumbWidth: Int,
    val thumbHeight: Int,
    val thumb: IntArray
) {
    /** First column of bin [b] (b may be `bins`, giving the width). */
    fun binStart(b: Int): Int = b * width / bins

    /** First row of band [k] (k may be `bands`, giving the height). */
    fun bandStart(k: Int): Int = k * height / bands

    internal fun mean(y: Int, b: Int): Int = rowMean[y * bins + b].toInt() and 0xFF
    internal fun spread(y: Int, b: Int): Int = rowSpread[y * bins + b].toInt() and 0xFF
    internal fun columnMeanAt(x: Int, k: Int): Int = columnMean[k * width + x].toInt() and 0xFF
    internal fun columnSpreadAt(x: Int, k: Int): Int = columnSpread[k * width + x].toInt() and 0xFF
}

/** Rule 4: a picture with nothing on it. */
enum class ScreenshotBlankKind(val raw: String) {
    NONE("none"),
    /** All but a few specks black (an app that blocks screenshots). */
    BLACK("black"),
    /** All one other colour. */
    SOLID("solid")
}

/** Rule 2 (b): rows of interface the same in a batch of same-size screenshots. */
data class ScreenshotBands(val top: Int, val bottom: Int) {
    val isEmpty: Boolean get() = top == 0 && bottom == 0

    companion object {
        val NONE = ScreenshotBands(0, 0)
    }
}

/**
 * The interface bands found for one screenshot size. A batch returns them so
 * the comic can keep them: a later batch of only one or two screenshots of the
 * same size (or the same shape, scaled) is cropped the same way.
 */
data class ScreenshotSizeBands(val width: Int, val height: Int, val bands: ScreenshotBands)

/**
 * Rule 3: a picture's perceptual fingerprint over its crop box: a 64-bit
 * row-wise dHash, a 64-bit column-wise dHash and a 32 × 32 (or smaller) grid
 * of mean luma. Book pages already in a comic get theirs from their whole
 * picture (`fingerprint(signature(page), ScreenshotBox.full(...))`).
 */
class ScreenshotFingerprint(
    val horizontal: Long,
    val vertical: Long,
    val thumbWidth: Int,
    val thumbHeight: Int,
    val thumb: IntArray
)

enum class ScreenshotDuplicate(val raw: String) {
    NONE("none"),
    /** Close enough that the user should decide. */
    SIMILAR("similar"),
    /** The same picture (at most the status bar differs): skipped. */
    IDENTICAL("identical")
}

/** What the batch rules found for one picture, in the order given. */
class ScreenshotBatchItem(
    val blank: ScreenshotBlankKind,
    /** This picture's own crop (rule 2 a + b). The whole picture when blank. */
    val box: ScreenshotBox,
    /** The crop for every picture of this size: the union of their own boxes. */
    val unifiedBox: ScreenshotBox,
    val fingerprint: ScreenshotFingerprint,
    val duplicate: ScreenshotDuplicate,
    /** The earlier picture of this batch it repeats, or -1. */
    val duplicateOf: Int,
    /** The existing page it repeats (index into `existing`), or -1. */
    val duplicateOfExisting: Int,
    /**
     * Rows at the top of `unifiedBox` repeating the bottom of the previous
     * kept picture (rule 5); 0 for the first, a blank or an identical one.
     */
    val overlap: Int
) {
    /** Blank and identical pictures do not go into the book. */
    val kept: Boolean get() = blank == ScreenshotBlankKind.NONE && duplicate != ScreenshotDuplicate.IDENTICAL
}

class ScreenshotBatch(
    val items: List<ScreenshotBatchItem>,
    /** Rule 7: whether to offer the vertical-scroll layout first. */
    val suggestWebtoon: Boolean,
    /** Bands found for each size with at least 3 distinct pictures (keep them with the comic). */
    val bands: List<ScreenshotSizeBands>
)

/** Rows [box.y0, box.y1) and columns [box.x0, box.x1) of picture [picture]. */
data class ScreenshotPiece(val picture: Int, val box: ScreenshotBox)

/** One new comic page: its pieces drawn top to bottom at their own width. */
class ScreenshotPage(val pieces: List<ScreenshotPiece>) {
    val height: Int get() = pieces.sumOf { it.box.height }
}

class ScreenshotWebtoonPlan(
    /** Rows cut from the top of each picture's box as repeats of the one before. */
    val overlaps: List<Int>,
    val pages: List<ScreenshotPage>
)

object ScreenshotComicRules {
    // Signature

    const val ROW_BINS = 128
    const val COLUMN_BANDS = 128
    const val THUMB_SIZE = 32

    // Rule 2 (a): solid bars. A bin of a JPEG black/white bar has a mean within
    // ±3 and a spread under 25 in the test screenshots; a 1-pixel antialiased
    // line moves a ~9-pixel bin's mean by 15+ and its spread by 60+.
    const val SOLID_TOLERANCE = 12
    const val SOLID_SPREAD = 40
    /**
     * Plain rows (columns) are cut run after run: a row more than 16 levels
     * from the one before starts a new run (status-bar background → border line
     * → letterbox → the page's own margin), while a run drifting more than
     * SOLID_TOLERANCE from its first row (a sky gradient) stops the crop.
     */
    const val SOLID_STEP = 16
    /** A crop leaving less than this many pixels either way is not made. */
    const val MIN_CROPPED_SIDE = 16

    // Rule 2 (b): interface bands. A row is the same in a picture when at most
    // a quarter of its bins differ by more than 20 from the batch's median (the
    // clock, battery, notification icons and page number of a status or tool
    // bar move 4–17 % of the bins) and at most 40 % differ by more than 6:
    // interface is drawn the same to the pixel (JPEG too: same blocks, same
    // bytes), while scanner background or paper that merely looks alike
    // differs a little everywhere. A row is interface when at least 80 % of
    // the pictures (and 3) agree.
    const val STABLE_MIN_PICTURES = 3
    const val STABLE_SAMPLE = 24
    const val STABLE_TOLERANCE = 20
    const val STABLE_FRACTION_PERCENT = 25
    const val STABLE_FINE_TOLERANCE = 6
    const val STABLE_FINE_PERCENT = 40
    const val STABLE_AGREE_PERCENT = 80
    /** Bands deeper than this share of the height are not trusted. */
    const val STABLE_MAX_PERCENT = 45
    /** How far back from the content a stable edge (a frame line) is given back. */
    const val STABLE_PULLBACK_PERCENT = 2
    /**
     * A picture whose own rows differ from the batch next to its content
     * (a taller page, a banner) keeps them; differing rows up to this far
     * apart (per cent of the height) count as one.
     */
    const val STABLE_GAP_PERCENT = 2
    /** Shapes within 0.5 % (width × height cross products) count as the same screen, scaled. */
    const val SAME_SHAPE_PER_MILLE = 5

    // Rule 3: duplicates.
    /** Rows in the top and bottom 8 % may differ in identical screenshots (status bar, home bar). */
    const val EDGE_ZONE_PERCENT = 8
    const val NEAR_PIXEL_TOLERANCE = 16
    /** At most 1 bin in 5000 outside the edge zones differs by more than NEAR_PIXEL_TOLERANCE. */
    const val NEAR_DIFFER_PER_TEN_THOUSAND = 2
    /** And the mean difference there is at most 1.0 (×10: 10). */
    const val NEAR_MEAN_TENTHS = 10
    /** Whole-picture thumbnails this close (mean ×10) are compared row by row. */
    const val NEAR_PREFILTER_TENTHS = 40
    /** Fingerprints: identical when no cell differs by more than 8 and the mean is ≤ 1.5. */
    const val IDENTICAL_THUMB_MAX = 8
    const val IDENTICAL_THUMB_MEAN_TENTHS = 15
    /** Similar when at most 20 of 128 hash bits differ and the thumbnails' mean difference is ≤ 10. */
    const val SIMILAR_HASH_BITS = 20
    const val SIMILAR_THUMB_MEAN_TENTHS = 100

    // Rule 4: blank pictures.
    const val BLANK_TOLERANCE = 24
    const val BLANK_SPREAD = 48
    /** Off-colour bins allowed between 8 % and 92 % of the height, per ten thousand. */
    const val BLANK_MIDDLE_PER_TEN_THOUSAND = 10
    /** And in the whole picture (the status bar), per cent. */
    const val BLANK_ALL_PERCENT = 4
    /** Below this median luma a blank picture is black. */
    const val BLANK_BLACK_LUMA = 48

    // Rule 5: overlap.
    const val OVERLAP_CELLS = 64
    const val OVERLAP_MIN_ROWS = 12
    /** Rows with content (in either picture) the matched overlap needs. */
    const val OVERLAP_MIN_INFORMATIVE = 12
    /** A row has content when its cells span 12 levels or two bins have a spread of 64. */
    const val INFORMATIVE_RANGE = 12
    const val INFORMATIVE_SPREAD = 64
    /** Mean cell difference (0 … 255) over the content rows of an accepted overlap. */
    const val OVERLAP_MAX_SCORE = 6.0
    const val OVERLAP_CANDIDATES = 6
    const val OVERLAP_REFINE_ROWS = 3
    /** Another good match further than this from the best makes the overlap ambiguous: 0. */
    const val OVERLAP_AMBIGUITY_ROWS = 8
    /**
     * A true match is a sharp minimum: shifted by 8 rows the score must reach
     * at least twice the match plus 1. Two unrelated textures (scanner
     * background, screentone) score alike at every shift.
     */
    const val OVERLAP_SHARPNESS_SHIFT = 8
    const val OVERLAP_SHARPNESS_RATIO = 2.0
    const val OVERLAP_SHARPNESS_MARGIN = 1.0

    // Rule 6: pages of a vertical strip (heights in per cent of the width).
    const val PAGE_MIN_PERCENT = 100
    const val PAGE_MAX_PERCENT = 250
    const val PAGE_TARGET_PERCENT = 160
    /** A blank band at least this tall (per cent of the width, and 8 rows) is a scene gap. */
    const val GAP_GOOD_PERCENT = 3
    const val GAP_MIN_ROWS = 2
    const val COST_SHORT_GAP = 300L
    const val COST_INK = 1000L
    const val COST_PAGE = 100L

    // Rule 7.
    /** Cropped pictures this tall (median height / width, per cent) are a vertical comic. */
    const val WEBTOON_ASPECT_PERCENT = 180
    /** Taller than any phone screen (21:9 is 233 %): a long picture, not a screenshot. */
    const val WEBTOON_LONG_PERCENT = 240

    // ---- Rule 1: order ----

    /**
     * The order to put [items] in, as indices into [items]: by capture time,
     * then the date and time in the file name, then the numbers in the file
     * name (natural order), then the selection order. A key is used only when
     * every item has it, so the order is the same whatever the sort.
     */
    fun sortOrder(items: List<ScreenshotSortItem>): List<Int> {
        if (items.isEmpty()) return emptyList()
        val useCapture = items.all { it.captureTimeMillis != null }
        val nameTimes = items.map { filenameTime(it.fileName) }
        val useNameTime = nameTimes.all { it != null }
        val useNameNumber = items.all { hasDigit(it.fileName) }
        return items.indices.sortedWith { i, j ->
            var c = 0
            if (useCapture) c = items[i].captureTimeMillis!!.compareTo(items[j].captureTimeMillis!!)
            if (c == 0 && useNameTime) c = nameTimes[i]!!.compareTo(nameTimes[j]!!)
            if (c == 0 && useNameNumber) c = naturalCompare(items[i].fileName, items[j].fileName)
            if (c == 0) c = items[i].selectionIndex.compareTo(items[j].selectionIndex)
            if (c == 0) c = i.compareTo(j)
            c
        }
    }

    private const val SPACE = "[   ]"

    // yyyy[sep]MM[sep]dd, then an optional T / _ / - / space / " at ", an
    // optional 上午/下午/午前/午後, HH mm ss with optional separators, optional
    // milliseconds, an optional AM/PM. The same pattern runs in ICU on iOS.
    private val nameTimePattern = Regex(
        "(?<![0-9])((?:19|20)[0-9]{2})([-_.]?)(0[1-9]|1[0-2])\\2(0[1-9]|[12][0-9]|3[01])" +
            "(?:[-_T ]|${SPACE}at$SPACE)?$SPACE*(上午|下午|午前|午後)?$SPACE*" +
            "([01]?[0-9]|2[0-3])[-_.:]?([0-5][0-9])[-_.:]?([0-5][0-9])(?:[-_.]?([0-9]{3}))?(?![0-9])" +
            "(?:$SPACE*([AaPp][Mm]))?"
    )

    /**
     * The date and time in a file name as yyyyMMddHHmmssSSS (a number that
     * sorts like the time), or null: Screenshot_20261205-101010.png,
     * Screenshot 2026-12-05 at 10.10.10.png, IMG_20261205_101010.jpg,
     * 截屏2026-12-05 下午3.04.05.png, Screen Shot 2026-12-05 at 1.02.03 PM.png.
     */
    fun filenameTime(name: String): Long? {
        val match = nameTimePattern.find(name) ?: return null
        val g = match.groupValues
        val year = g[1].toLong()
        val month = g[3].toLong()
        val day = g[4].toLong()
        var hour = g[6].toLong()
        val minute = g[7].toLong()
        val second = g[8].toLong()
        val millis = if (g[9].isEmpty()) 0L else g[9].toLong()
        val marker = g[5].ifEmpty { g[10].uppercase() }
        if (hour <= 12) {
            if ((marker == "下午" || marker == "午後" || marker == "PM") && hour < 12) hour += 12
            if ((marker == "上午" || marker == "午前" || marker == "AM") && hour == 12L) hour = 0
        }
        return ((((year * 100 + month) * 100 + day) * 100 + hour) * 100 + minute) * 100_000 + second * 1000 + millis
    }

    /**
     * Natural order: runs of digits (ASCII or full-width) compare by value,
     * other characters by Unicode scalar with A–Z folded to a–z, digits before
     * other characters. Returns -1, 0 or 1.
     */
    fun naturalCompare(a: String, b: String): Int {
        val x = scalars(a)
        val y = scalars(b)
        var i = 0
        var j = 0
        while (i < x.size && j < y.size) {
            val dx = digitValue(x[i]) >= 0
            val dy = digitValue(y[j]) >= 0
            if (dx && dy) {
                var ie = i
                while (ie < x.size && digitValue(x[ie]) >= 0) ie++
                var je = j
                while (je < y.size && digitValue(y[je]) >= 0) je++
                var si = i
                while (si < ie - 1 && digitValue(x[si]) == 0) si++
                var sj = j
                while (sj < je - 1 && digitValue(y[sj]) == 0) sj++
                val lx = ie - si
                val ly = je - sj
                if (lx != ly) return if (lx < ly) -1 else 1
                for (k in 0 until lx) {
                    val vx = digitValue(x[si + k])
                    val vy = digitValue(y[sj + k])
                    if (vx != vy) return if (vx < vy) -1 else 1
                }
                i = ie
                j = je
            } else if (dx != dy) {
                return if (dx) -1 else 1
            } else {
                val cx = fold(x[i])
                val cy = fold(y[j])
                if (cx != cy) return if (cx < cy) -1 else 1
                i++
                j++
            }
        }
        val rx = x.size - i
        val ry = y.size - j
        return if (rx == ry) 0 else if (rx < ry) -1 else 1
    }

    private fun hasDigit(name: String): Boolean = scalars(name).any { digitValue(it) >= 0 }

    private fun digitValue(scalar: Int): Int = when (scalar) {
        in 0x30..0x39 -> scalar - 0x30
        in 0xFF10..0xFF19 -> scalar - 0xFF10
        else -> -1
    }

    private fun fold(scalar: Int): Int = if (scalar in 0x41..0x5A) scalar + 32 else scalar

    private fun scalars(text: String): IntArray {
        val out = IntArray(text.length)
        var count = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                out[count++] = ((c.code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00) + 0x10000
                i += 2
            } else {
                out[count++] = c.code
                i += 1
            }
        }
        return out.copyOf(count)
    }

    // ---- Signature ----

    /** [rgba]: width * height * 4 bytes, R G B A, row-major, top row first. */
    fun signature(width: Int, height: Int, rgba: ByteArray): ScreenshotSignature {
        require(width > 0 && height > 0 && rgba.size == width * height * 4) {
            "signature needs width * height * 4 bytes (${width}x$height, ${rgba.size} given)"
        }
        return build(width, height) { y, rgb ->
            var i = y * width * 4
            for (x in 0 until width) {
                rgb[x] = ((rgba[i].toInt() and 0xFF) shl 16) or ((rgba[i + 1].toInt() and 0xFF) shl 8) or
                    (rgba[i + 2].toInt() and 0xFF)
                i += 4
            }
        }
    }

    /** [argb]: Android `Bitmap.getPixels` order, width * height ints. */
    fun signatureArgb(width: Int, height: Int, argb: IntArray): ScreenshotSignature {
        require(width > 0 && height > 0 && argb.size == width * height) {
            "signatureArgb needs width * height pixels (${width}x$height, ${argb.size} given)"
        }
        return build(width, height) { y, rgb ->
            val base = y * width
            for (x in 0 until width) rgb[x] = argb[base + x] and 0xFFFFFF
        }
    }

    private const val FNV64_OFFSET = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
    private const val FNV64_PRIME = 0x100000001b3L

    private inline fun build(width: Int, height: Int, fillRow: (Int, IntArray) -> Unit): ScreenshotSignature {
        val bins = min(width, ROW_BINS)
        val bands = min(height, COLUMN_BANDS)
        val binOf = IntArray(width)
        for (b in 0 until bins) {
            for (x in b * width / bins until (b + 1) * width / bins) binOf[x] = b
        }
        val binCount = IntArray(bins)
        for (x in 0 until width) binCount[binOf[x]] += 1
        val rowMean = ByteArray(height * bins)
        val rowSpread = ByteArray(height * bins)
        val columnMean = ByteArray(width * bands)
        val columnSpread = ByteArray(width * bands)
        val rgb = IntArray(width)
        val sum = IntArray(bins)
        val lo = IntArray(bins)
        val hi = IntArray(bins)
        val columnSum = IntArray(width)
        val columnLo = IntArray(width) { 255 }
        val columnHi = IntArray(width)
        var hash = FNV64_OFFSET
        var band = 0
        var bandFrom = 0
        var bandEnd = height / bands
        for (y in 0 until height) {
            fillRow(y, rgb)
            for (b in 0 until bins) {
                sum[b] = 0
                lo[b] = 255
                hi[b] = 0
            }
            for (x in 0 until width) {
                val p = rgb[x]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val bl = p and 0xFF
                hash = (hash xor r.toLong()) * FNV64_PRIME
                hash = (hash xor g.toLong()) * FNV64_PRIME
                hash = (hash xor bl.toLong()) * FNV64_PRIME
                val v = (77 * r + 150 * g + 29 * bl + 128) shr 8
                val b = binOf[x]
                sum[b] += v
                if (v < lo[b]) lo[b] = v
                if (v > hi[b]) hi[b] = v
                columnSum[x] += v
                if (v < columnLo[x]) columnLo[x] = v
                if (v > columnHi[x]) columnHi[x] = v
            }
            val base = y * bins
            for (b in 0 until bins) {
                val n = binCount[b]
                rowMean[base + b] = ((sum[b] + n / 2) / n).toByte()
                rowSpread[base + b] = (hi[b] - lo[b]).toByte()
            }
            if (y + 1 == bandEnd) {
                val n = bandEnd - bandFrom
                val cb = band * width
                for (x in 0 until width) {
                    columnMean[cb + x] = ((columnSum[x] + n / 2) / n).toByte()
                    columnSpread[cb + x] = (columnHi[x] - columnLo[x]).toByte()
                    columnSum[x] = 0
                    columnLo[x] = 255
                    columnHi[x] = 0
                }
                band += 1
                bandFrom = bandEnd
                bandEnd = (band + 1) * height / bands
            }
        }
        val partial = ScreenshotSignature(
            width, height, bins, rowMean, rowSpread, bands, columnMean, columnSpread, hash, 0, 0, IntArray(0)
        )
        val tw = min(THUMB_SIZE, width)
        val th = min(THUMB_SIZE, height)
        val thumb = grid(partial, ScreenshotBox.full(width, height), tw, th) ?: IntArray(tw * th)
        return ScreenshotSignature(
            width, height, bins, rowMean, rowSpread, bands, columnMean, columnSpread, hash, tw, th, thumb
        )
    }

    // ---- Shared helpers ----

    /** Bins lying wholly inside columns [x0, x1); the bins touching them if none does. */
    private fun binsInside(sig: ScreenshotSignature, x0: Int, x1: Int): IntArray {
        var b0 = 0
        while (b0 < sig.bins && sig.binStart(b0) < x0) b0++
        var b1 = sig.bins
        while (b1 > b0 && sig.binStart(b1) > x1) b1--
        if (b1 > b0) return intArrayOf(b0, b1)
        var t0 = 0
        while (t0 + 1 < sig.bins && sig.binStart(t0 + 1) <= x0) t0++
        var t1 = t0 + 1
        while (t1 < sig.bins && sig.binStart(t1) < x1) t1++
        return intArrayOf(t0, t1)
    }

    /** Bands lying wholly inside rows [y0, y1) (may be empty). */
    private fun bandsInside(sig: ScreenshotSignature, y0: Int, y1: Int): IntArray {
        var k0 = 0
        while (k0 < sig.bands && sig.bandStart(k0) < y0) k0++
        var k1 = sig.bands
        while (k1 > k0 && sig.bandStart(k1) > y1) k1--
        return intArrayOf(k0, max(k0, k1))
    }

    /** The lower median of [values] (sorted in place). */
    private fun median(values: IntArray, count: Int): Int {
        values.sort(0, count)
        return values[(count - 1) / 2]
    }

    private fun rowMedian(sig: ScreenshotSignature, y: Int, b0: Int, b1: Int, scratch: IntArray): Int {
        for (b in b0 until b1) scratch[b - b0] = sig.mean(y, b)
        return median(scratch, b1 - b0)
    }

    /** Every bin of row [y] within SOLID_TOLERANCE of [color] and calm. */
    private fun rowSolid(sig: ScreenshotSignature, y: Int, b0: Int, b1: Int, color: Int): Boolean {
        for (b in b0 until b1) {
            if (abs(sig.mean(y, b) - color) > SOLID_TOLERANCE || sig.spread(y, b) > SOLID_SPREAD) return false
        }
        return true
    }

    private fun columnSolid(sig: ScreenshotSignature, x: Int, k0: Int, k1: Int, color: Int): Boolean {
        for (k in k0 until k1) {
            if (abs(sig.columnMeanAt(x, k) - color) > SOLID_TOLERANCE || sig.columnSpreadAt(x, k) > SOLID_SPREAD) return false
        }
        return true
    }

    /**
     * Mean luma over a grid of cells covering [box]: cells split the box's
     * pixels evenly, and a bin counts by the columns it shares with a cell, so
     * the same picture at another width (a page already in the comic, a
     * scaled copy) gives nearly the same grid. Null when the box has fewer
     * pixels than cells.
     */
    private fun grid(sig: ScreenshotSignature, box: ScreenshotBox, cols: Int, rows: Int): IntArray? {
        val nw = box.width
        val nh = box.height
        if (cols < 1 || rows < 1 || nw < cols || nh < rows) return null
        val out = IntArray(cols * rows)
        val first = IntArray(cols)
        val weights = arrayOfNulls<IntArray>(cols)
        for (cx in 0 until cols) {
            val ca = box.x0 + cx * nw / cols
            val cb = box.x0 + (cx + 1) * nw / cols
            var b = 0
            while (b + 1 < sig.bins && sig.binStart(b + 1) <= ca) b++
            var e = b
            while (e < sig.bins && sig.binStart(e) < cb) e++
            first[cx] = b
            weights[cx] = IntArray(e - b) { k -> max(0, min(sig.binStart(b + k + 1), cb) - max(sig.binStart(b + k), ca)) }
        }
        for (cy in 0 until rows) {
            val ya = box.y0 + cy * nh / rows
            val yb = box.y0 + (cy + 1) * nh / rows
            for (cx in 0 until cols) {
                val w = weights[cx]!!
                val b0 = first[cx]
                var sum = 0L
                var span = 0L
                for (k in w.indices) span += w[k]
                for (y in ya until yb) {
                    for (k in w.indices) sum += sig.mean(y, b0 + k).toLong() * w[k]
                }
                val count = (yb - ya).toLong() * span
                out[cy * cols + cx] = ((sum + count / 2) / count).toInt()
            }
        }
        return out
    }

    // ---- Rule 4: blank ----

    fun blankKind(sig: ScreenshotSignature): ScreenshotBlankKind {
        val histogram = IntArray(256)
        val total = sig.height * sig.bins
        for (i in 0 until total) histogram[sig.rowMean[i].toInt() and 0xFF] += 1
        var level = 0
        var seen = 0
        while (level < 255) {
            seen += histogram[level]
            if (seen * 2 >= total) break
            level += 1
        }
        val edge = sig.height * EDGE_ZONE_PERCENT / 100
        var offMiddle = 0
        var middle = 0
        var offAll = 0
        for (y in 0 until sig.height) {
            val inMiddle = y >= edge && y < sig.height - edge
            for (b in 0 until sig.bins) {
                val off = abs(sig.mean(y, b) - level) > BLANK_TOLERANCE || sig.spread(y, b) > BLANK_SPREAD
                if (off) offAll += 1
                if (inMiddle) {
                    middle += 1
                    if (off) offMiddle += 1
                }
            }
        }
        val blank = offMiddle.toLong() * 10_000 <= middle.toLong() * BLANK_MIDDLE_PER_TEN_THOUSAND &&
            offAll.toLong() * 100 <= total.toLong() * BLANK_ALL_PERCENT
        if (!blank) return ScreenshotBlankKind.NONE
        return if (level < BLANK_BLACK_LUMA) ScreenshotBlankKind.BLACK else ScreenshotBlankKind.SOLID
    }

    // ---- Rule 2: crops ----

    /**
     * Rule 2 (a): [within] less the solid bars on its four sides (black,
     * white or any one colour, JPEG noise allowed), top and bottom first, then
     * the sides, twice. Returns [within] when the bars would leave less than
     * MIN_CROPPED_SIDE pixels.
     */
    fun solidCrop(sig: ScreenshotSignature, within: ScreenshotBox): ScreenshotBox {
        if (within.isEmpty) return within
        var box = within
        repeat(2) {
            box = cropRows(sig, box)
            box = cropColumns(sig, box)
        }
        if (box.width < MIN_CROPPED_SIDE || box.height < MIN_CROPPED_SIDE) return within
        return box
    }

    /**
     * Walks [count] lines from an edge while each is plain (SOLID_STEP rules);
     * [lineMedian] gives a line's median, [solid] whether it is plain in a colour.
     * Returns how many lines were plain.
     */
    private inline fun plainRun(count: Int, lineMedian: (Int) -> Int, solid: (Int, Int) -> Boolean): Int {
        var run = 0
        var color = -1
        var previous = -1
        while (run < count) {
            val m = lineMedian(run)
            if (!solid(run, m)) break
            if (color < 0 || abs(m - previous) > SOLID_STEP) {
                color = m
            } else if (abs(m - color) > SOLID_TOLERANCE) {
                break
            }
            previous = m
            run++
        }
        return run
    }

    private fun cropRows(sig: ScreenshotSignature, box: ScreenshotBox): ScreenshotBox {
        val range = binsInside(sig, box.x0, box.x1)
        val b0 = range[0]
        val b1 = range[1]
        if (b1 <= b0) return box
        val scratch = IntArray(b1 - b0)
        val height = box.height
        val top = plainRun(height, { rowMedian(sig, box.y0 + it, b0, b1, scratch) }) { i, m -> rowSolid(sig, box.y0 + i, b0, b1, m) }
        if (top >= height) return box
        val bottom = plainRun(height - top, { rowMedian(sig, box.y1 - 1 - it, b0, b1, scratch) }) { i, m ->
            rowSolid(sig, box.y1 - 1 - i, b0, b1, m)
        }
        return ScreenshotBox(box.x0, box.y0 + top, box.x1, box.y1 - bottom)
    }

    private fun cropColumns(sig: ScreenshotSignature, box: ScreenshotBox): ScreenshotBox {
        val range = bandsInside(sig, box.y0, box.y1)
        val k0 = range[0]
        val k1 = range[1]
        if (k1 <= k0) return box
        val scratch = IntArray(k1 - k0)
        fun columnMedian(x: Int): Int {
            for (k in k0 until k1) scratch[k - k0] = sig.columnMeanAt(x, k)
            return median(scratch, k1 - k0)
        }
        val width = box.width
        val left = plainRun(width, { columnMedian(box.x0 + it) }) { i, m -> columnSolid(sig, box.x0 + i, k0, k1, m) }
        if (left >= width) return box
        val right = plainRun(width - left, { columnMedian(box.x1 - 1 - it) }) { i, m -> columnSolid(sig, box.x1 - 1 - i, k0, k1, m) }
        return ScreenshotBox(box.x0 + left, box.y0, box.x1 - right, box.y1)
    }

    /**
     * Rule 2 (b): the rows at the top and bottom that are the same in a
     * batch of same-size screenshots (status bar, a reader's tool bars), the
     * clock and other small changes allowed. Only runs from the edges inwards.
     * Plain rows (one colour) between the bars and the content are left to
     * `solidCrop`, which stops where the colour changes (a black letterbox
     * around a white page); a stable line right against the content (a page's
     * frame) is given back when a plain row separates it from the bars. NONE
     * for fewer than 3 pictures or a band deeper than STABLE_MAX_PERCENT.
     */
    fun stableBands(group: List<ScreenshotSignature>): ScreenshotBands = scanBands(group).bands

    /** The group's bands and each picture's (smaller where its own content reaches into them). */
    private class BandScan(val bands: ScreenshotBands, val perPicture: List<ScreenshotBands>)

    private fun scanBands(group: List<ScreenshotSignature>): BandScan {
        val none = BandScan(ScreenshotBands.NONE, List(group.size) { ScreenshotBands.NONE })
        if (group.size < STABLE_MIN_PICTURES) return none
        val first = group[0]
        for (sig in group) {
            if (sig.width != first.width || sig.height != first.height) return none
        }
        val sample = if (group.size <= STABLE_SAMPLE) group else List(STABLE_SAMPLE) { group[it * group.size / STABLE_SAMPLE] }
        val n = sample.size
        val bins = first.bins
        val height = first.height
        val limit = height * STABLE_MAX_PERCENT / 100
        val walk = max(2, height * STABLE_PULLBACK_PERCENT / 100)
        val gap = max(2, height * STABLE_GAP_PERCENT / 100)
        val scratch = IntArray(max(n, bins))
        // Per row: the batch's median mean (bins values) then median spread (bins values).
        val medians = HashMap<Int, IntArray>()
        fun mediansOf(y: Int): IntArray = medians.getOrPut(y) {
            val row = IntArray(2 * bins)
            for (b in 0 until bins) {
                for (k in 0 until n) scratch[k] = sample[k].mean(y, b)
                row[b] = median(scratch, n)
                for (k in 0 until n) scratch[k] = sample[k].spread(y, b)
                row[bins + b] = median(scratch, n)
            }
            row
        }
        fun agrees(sig: ScreenshotSignature, y: Int): Boolean {
            val m = mediansOf(y)
            var big = 0
            var fine = 0
            for (b in 0 until bins) {
                val d = abs(sig.mean(y, b) - m[b])
                if (d > STABLE_TOLERANCE) big++
                if (d > STABLE_FINE_TOLERANCE) fine++
            }
            return big * 100 <= bins * STABLE_FRACTION_PERCENT && fine * 100 <= bins * STABLE_FINE_PERCENT
        }
        fun stable(y: Int): Boolean {
            var agree = 0
            for (sig in sample) if (agrees(sig, y)) agree++
            return agree >= STABLE_MIN_PICTURES && agree * 100 >= n * STABLE_AGREE_PERCENT
        }
        // Plain: the median row is one colour and so is the row of most pictures
        // (a slider knob that moves is in every picture but not in the median).
        fun plain(y: Int): Boolean {
            val m = mediansOf(y)
            for (b in 0 until bins) scratch[b] = m[b]
            val color = median(scratch, bins)
            for (b in 0 until bins) {
                if (abs(m[b] - color) > SOLID_TOLERANCE || m[bins + b] > SOLID_SPREAD) return false
            }
            var own = 0
            for (sig in sample) {
                if (rowSolid(sig, y, 0, bins, rowMedian(sig, y, 0, bins, scratch))) own++
            }
            return own * 100 >= n * STABLE_AGREE_PERCENT
        }

        var top = 0
        while (top <= limit && top < height && stable(top)) top++
        if (top > limit) {
            top = 0
        } else if (top > 0) {
            var k = top
            while (k > 0 && top - k < walk && !plain(k - 1)) k--
            if (!(k > 0 && plain(k - 1))) k = top
            while (k > 0 && plain(k - 1)) k--
            top = k
        }

        var bottomRows = 0
        while (bottomRows <= limit && bottomRows < height && stable(height - 1 - bottomRows)) bottomRows++
        if (bottomRows > limit) {
            bottomRows = 0
        } else if (bottomRows > 0) {
            val edge = height - bottomRows
            var k = edge
            while (k < height && k - edge < walk && !plain(k)) k++
            if (!(k < height && plain(k))) k = edge
            while (k < height && plain(k)) k++
            bottomRows = height - k
        }
        if (top + bottomRows >= height - MIN_CROPPED_SIDE) return none
        val bands = ScreenshotBands(top, bottomRows)
        val perPicture = group.map { sig ->
            var start = top
            var y = top - 1
            while (y >= 0) {
                if (!agrees(sig, y)) start = y else if (start - y > gap) break
                y--
            }
            var end = height - bottomRows
            y = end
            while (y < height) {
                if (!agrees(sig, y)) end = y + 1 else if (y + 1 - end > gap) break
                y++
            }
            ScreenshotBands(start, height - end)
        }
        return BandScan(bands, perPicture)
    }

    /** One picture's crop: the batch's bands (if any) cut, then its solid bars. */
    fun cropBox(sig: ScreenshotSignature, bands: ScreenshotBands): ScreenshotBox =
        solidCrop(sig, ScreenshotBox(0, bands.top, sig.width, sig.height - bands.bottom))

    // ---- Rule 3: duplicates ----

    fun fingerprint(sig: ScreenshotSignature, box: ScreenshotBox): ScreenshotFingerprint {
        val wide = grid(sig, box, 9, 8)
        val tall = grid(sig, box, 8, 9)
        var horizontal = 0L
        var vertical = 0L
        if (wide != null && tall != null) {
            for (r in 0 until 8) {
                for (c in 0 until 8) {
                    val bit = 1L shl (r * 8 + c)
                    if (wide[r * 9 + c] < wide[r * 9 + c + 1]) horizontal = horizontal or bit
                    if (tall[r * 8 + c] < tall[(r + 1) * 8 + c]) vertical = vertical or bit
                }
            }
        }
        val tw = max(1, min(THUMB_SIZE, box.width))
        val th = max(1, min(THUMB_SIZE, box.height))
        val thumb = grid(sig, box, tw, th) ?: IntArray(tw * th)
        return ScreenshotFingerprint(horizontal, vertical, tw, th, thumb)
    }

    /** Differing bits of the two 64-bit hashes, 0 … 128. */
    fun hashDistance(a: ScreenshotFingerprint, b: ScreenshotFingerprint): Int =
        (a.horizontal xor b.horizontal).countOneBits() + (a.vertical xor b.vertical).countOneBits()

    fun compareFingerprints(a: ScreenshotFingerprint, b: ScreenshotFingerprint): ScreenshotDuplicate {
        val distance = hashDistance(a, b)
        if (a.thumbWidth == b.thumbWidth && a.thumbHeight == b.thumbHeight) {
            val count = a.thumb.size
            var sum = 0L
            var most = 0
            for (i in 0 until count) {
                val d = abs(a.thumb[i] - b.thumb[i])
                sum += d
                if (d > most) most = d
            }
            if (most <= IDENTICAL_THUMB_MAX && sum * 10 <= count.toLong() * IDENTICAL_THUMB_MEAN_TENTHS) {
                return ScreenshotDuplicate.IDENTICAL
            }
            if (distance <= SIMILAR_HASH_BITS && sum * 10 <= count.toLong() * SIMILAR_THUMB_MEAN_TENTHS) {
                return ScreenshotDuplicate.SIMILAR
            }
            return ScreenshotDuplicate.NONE
        }
        return if (distance <= SIMILAR_HASH_BITS) ScreenshotDuplicate.SIMILAR else ScreenshotDuplicate.NONE
    }

    /**
     * Two same-size screenshots that differ only in the top and bottom
     * EDGE_ZONE_PERCENT of rows (clock, notifications) or by JPEG noise.
     */
    fun nearIdentical(a: ScreenshotSignature, b: ScreenshotSignature): Boolean {
        if (a.width != b.width || a.height != b.height) return false
        if (a.pixelHash == b.pixelHash) return true
        val edge = a.height * EDGE_ZONE_PERCENT / 100
        var count = 0L
        var differ = 0L
        var sum = 0L
        for (y in edge until a.height - edge) {
            for (bin in 0 until a.bins) {
                val d = abs(a.mean(y, bin) - b.mean(y, bin))
                sum += d
                if (d > NEAR_PIXEL_TOLERANCE) differ++
                count++
            }
        }
        if (count == 0L) return false
        return differ * 10_000 <= count * NEAR_DIFFER_PER_TEN_THOUSAND && sum * 10 <= count * NEAR_MEAN_TENTHS
    }

    private fun thumbsClose(a: ScreenshotSignature, b: ScreenshotSignature): Boolean {
        if (a.thumbWidth != b.thumbWidth || a.thumbHeight != b.thumbHeight) return false
        var sum = 0L
        for (i in a.thumb.indices) sum += abs(a.thumb[i] - b.thumb[i])
        return sum * 10 <= a.thumb.size.toLong() * NEAR_PREFILTER_TENTHS
    }

    /** Same screen shape within SAME_SHAPE_PER_MILLE. */
    private fun sameShape(w1: Int, h1: Int, w2: Int, h2: Int): Boolean {
        val a = w1.toLong() * h2
        val b = w2.toLong() * h1
        return abs(a - b) * 1000 <= max(a, b) * SAME_SHAPE_PER_MILLE
    }

    /** [bands] of a [fromHeight]-tall screen on one [toHeight] tall (rounded). */
    private fun scaleBands(bands: ScreenshotBands, fromHeight: Int, toHeight: Int): ScreenshotBands {
        if (fromHeight == toHeight) return bands
        return ScreenshotBands(
            ((bands.top.toLong() * toHeight + fromHeight / 2) / fromHeight).toInt(),
            ((bands.bottom.toLong() * toHeight + fromHeight / 2) / fromHeight).toInt()
        )
    }

    /**
     * Rules 2–5 and 7 over one batch, [pictures] in the order they will go in
     * (after `sortOrder`). [existing]: fingerprints of the pages already in the
     * comic the batch is added to. [knownBands]: the bands the comic kept from
     * earlier batches (`ScreenshotBatch.bands`); a size with fewer than 3
     * distinct pictures uses them, or the bands of a same-shape size scaled.
     */
    fun analyzeBatch(
        pictures: List<ScreenshotSignature>,
        existing: List<ScreenshotFingerprint> = emptyList(),
        knownBands: List<ScreenshotSizeBands> = emptyList()
    ): ScreenshotBatch {
        val n = pictures.size
        val blank = pictures.map { blankKind(it) }
        // Pass 1: the same picture (pixels, or all but the status bar).
        val sameAs = IntArray(n) { -1 }
        for (i in 0 until n) {
            if (blank[i] != ScreenshotBlankKind.NONE) continue
            for (j in 0 until i) {
                if (blank[j] != ScreenshotBlankKind.NONE || sameAs[j] >= 0) continue
                val a = pictures[i]
                val b = pictures[j]
                if (a.width != b.width || a.height != b.height) continue
                if (a.pixelHash == b.pixelHash || (thumbsClose(a, b) && nearIdentical(a, b))) {
                    sameAs[i] = j
                    break
                }
            }
        }
        // Interface bands per picture size, from the distinct pictures of that size.
        val sizes = ArrayList<Long>()
        val members = ArrayList<ArrayList<Int>>()
        for (i in 0 until n) {
            if (blank[i] != ScreenshotBlankKind.NONE || sameAs[i] >= 0) continue
            val key = pictures[i].width.toLong() * 1_000_000_000L + pictures[i].height
            var g = sizes.indexOf(key)
            if (g < 0) {
                sizes.add(key)
                members.add(ArrayList())
                g = sizes.size - 1
            }
            members[g].add(i)
        }
        val scans = members.map { list -> scanBands(list.map { pictures[it] }) }
        val found = ArrayList<ScreenshotSizeBands>()
        for (g in members.indices) {
            if (members[g].size >= STABLE_MIN_PICTURES) {
                val sig = pictures[members[g][0]]
                found.add(ScreenshotSizeBands(sig.width, sig.height, scans[g].bands))
            }
        }
        // Sizes with too few pictures: the comic's bands for that size, else a same-shape size's, scaled.
        val pictureBands = Array(n) { ScreenshotBands.NONE }
        for (g in members.indices) {
            val list = members[g]
            if (list.size >= STABLE_MIN_PICTURES) {
                for (k in list.indices) pictureBands[list[k]] = scans[g].perPicture[k]
                continue
            }
            val w = pictures[list[0]].width
            val h = pictures[list[0]].height
            val exact = knownBands.firstOrNull { it.width == w && it.height == h && !it.bands.isEmpty }
            val shaped = exact ?: (found + knownBands).firstOrNull { !it.bands.isEmpty && sameShape(it.width, it.height, w, h) }
            val bands = if (shaped == null) ScreenshotBands.NONE else scaleBands(shaped.bands, shaped.height, h)
            for (i in list) pictureBands[i] = bands
        }
        for (i in 0 until n) if (sameAs[i] >= 0) pictureBands[i] = pictureBands[sameAs[i]]
        fun groupOf(i: Int): Int = sizes.indexOf(pictures[i].width.toLong() * 1_000_000_000L + pictures[i].height)
        val boxes = Array(n) { i ->
            val sig = pictures[i]
            if (blank[i] != ScreenshotBlankKind.NONE) ScreenshotBox.full(sig.width, sig.height) else cropBox(sig, pictureBands[i])
        }
        val unifiedOfGroup = members.map { list ->
            var u = boxes[list[0]]
            for (i in list) u = u.union(boxes[i])
            u
        }
        val unified = Array(n) { i ->
            val g = if (blank[i] == ScreenshotBlankKind.NONE) groupOf(i) else -1
            if (g >= 0) unifiedOfGroup[g] else boxes[i]
        }
        val prints = List(n) { fingerprint(pictures[it], boxes[it]) }
        // Pass 2: fingerprints, within the batch and against the existing pages.
        val duplicate = Array(n) { ScreenshotDuplicate.NONE }
        val duplicateOf = IntArray(n) { -1 }
        val duplicateOfExisting = IntArray(n) { -1 }
        for (i in 0 until n) {
            if (blank[i] != ScreenshotBlankKind.NONE) continue
            if (sameAs[i] >= 0) {
                duplicate[i] = ScreenshotDuplicate.IDENTICAL
                duplicateOf[i] = sameAs[i]
                continue
            }
            var similar = -1
            var similarDistance = Int.MAX_VALUE
            var identical = -1
            for (j in 0 until i) {
                if (blank[j] != ScreenshotBlankKind.NONE || duplicate[j] == ScreenshotDuplicate.IDENTICAL) continue
                when (compareFingerprints(prints[i], prints[j])) {
                    ScreenshotDuplicate.IDENTICAL -> {
                        identical = j
                    }
                    ScreenshotDuplicate.SIMILAR -> {
                        val d = hashDistance(prints[i], prints[j])
                        if (d < similarDistance) {
                            similarDistance = d
                            similar = j
                        }
                    }
                    ScreenshotDuplicate.NONE -> {}
                }
                if (identical >= 0) break
            }
            if (identical >= 0) {
                duplicate[i] = ScreenshotDuplicate.IDENTICAL
                duplicateOf[i] = identical
                continue
            }
            var similarExisting = -1
            var similarExistingDistance = Int.MAX_VALUE
            var identicalExisting = -1
            // Both original-size pages (2.11+) and previously auto-trimmed pages
            // can be in the same book. Compare each representation to the stored page.
            val full = ScreenshotBox.full(pictures[i].width, pictures[i].height)
            val untrimmed = if (existing.isNotEmpty() && boxes[i] != full) fingerprint(pictures[i], full) else prints[i]
            for (k in existing.indices) {
                val old = compareFingerprints(prints[i], existing[k])
                val original = if (untrimmed === prints[i]) old else compareFingerprints(untrimmed, existing[k])
                val match = when {
                    original == ScreenshotDuplicate.IDENTICAL || old == ScreenshotDuplicate.IDENTICAL -> ScreenshotDuplicate.IDENTICAL
                    original == ScreenshotDuplicate.SIMILAR || old == ScreenshotDuplicate.SIMILAR -> ScreenshotDuplicate.SIMILAR
                    else -> ScreenshotDuplicate.NONE
                }
                when (match) {
                    ScreenshotDuplicate.IDENTICAL -> identicalExisting = k
                    ScreenshotDuplicate.SIMILAR -> {
                        val d = minOf(hashDistance(prints[i], existing[k]), hashDistance(untrimmed, existing[k]))
                        if (d < similarExistingDistance) {
                            similarExistingDistance = d
                            similarExisting = k
                        }
                    }
                    ScreenshotDuplicate.NONE -> {}
                }
                if (identicalExisting >= 0) break
            }
            when {
                identicalExisting >= 0 -> {
                    duplicate[i] = ScreenshotDuplicate.IDENTICAL
                    duplicateOfExisting[i] = identicalExisting
                }
                similar >= 0 -> {
                    duplicate[i] = ScreenshotDuplicate.SIMILAR
                    duplicateOf[i] = similar
                }
                similarExisting >= 0 -> {
                    duplicate[i] = ScreenshotDuplicate.SIMILAR
                    duplicateOfExisting[i] = similarExisting
                }
            }
        }
        // Overlaps between consecutive kept pictures, over the unified boxes.
        val overlaps = IntArray(n)
        val keptShapes = ArrayList<ScreenshotBox>()
        val keptOverlaps = ArrayList<Int>()
        var previous = -1
        for (i in 0 until n) {
            if (blank[i] != ScreenshotBlankKind.NONE || duplicate[i] == ScreenshotDuplicate.IDENTICAL) continue
            if (previous >= 0) overlaps[i] = overlap(pictures[previous], unified[previous], pictures[i], unified[i])
            // Rule 7 measures the unified boxes. One whose bars were not found (one or
            // two screenshots) still holds the status bar and letterbox, so it only
            // counts when it is longer than any screen (a long picture saved whole).
            val u = unified[i]
            val trusted = !pictureBands[i].isEmpty || u.height.toLong() * 100 > u.width.toLong() * WEBTOON_LONG_PERCENT
            keptShapes.add(if (trusted) u else ScreenshotBox(0, 0, 0, 0))
            keptOverlaps.add(overlaps[i])
            previous = i
        }
        val items = List(n) { i ->
            ScreenshotBatchItem(
                blank[i], boxes[i], unified[i], prints[i], duplicate[i], duplicateOf[i], duplicateOfExisting[i], overlaps[i]
            )
        }
        return ScreenshotBatch(items, suggestWebtoon(keptShapes, keptOverlaps), found)
    }

    // ---- 拍照导入（2.10.0）：照片模式的批规则 ----

    /**
     * 拍照导入（2.10.0 R5）的批规则：[pictures] 是已经矫正好的整页图片，顺序就是它们进书的顺序
     * （不再排序）。和 [analyzeBatch] 不同的地方（iOS `analyzePhotoBatch` 同规则）：
     * - 不找状态栏、不裁纯色边：每张的 `box` 和 `unifiedBox` 都是整张图；`bands` 为空。
     * - 不做条漫的重叠检测：`overlap` 全为 0，`suggestWebtoon` 为 false。
     * - 重复页只标不丢：和本批更早一页、或和已有页相像（含完全相同）的，只标 [ScreenshotDuplicate.SIMILAR]，
     *   所以没有 IDENTICAL；`duplicateOf` / `duplicateOfExisting` 只留较近的那个（一样近留本批的）。
     * - 全黑、纯色的照片照常报 `blank`（只是标出来，是否收入由确认页决定）；它们不参与比对。
     * [existing]：要加入的漫画里已有页面的指纹（整页）。
     */
    fun analyzePhotoBatch(
        pictures: List<ScreenshotSignature>,
        existing: List<ScreenshotFingerprint> = emptyList()
    ): ScreenshotBatch {
        val n = pictures.size
        val blank = pictures.map { blankKind(it) }
        val boxes = pictures.map { ScreenshotBox.full(it.width, it.height) }
        val prints = List(n) { fingerprint(pictures[it], boxes[it]) }
        val items = ArrayList<ScreenshotBatchItem>(n)
        for (i in 0 until n) {
            var duplicate = ScreenshotDuplicate.NONE
            var duplicateOf = -1
            var duplicateOfExisting = -1
            if (blank[i] == ScreenshotBlankKind.NONE) {
                var best = Int.MAX_VALUE
                for (j in 0 until i) {
                    if (blank[j] != ScreenshotBlankKind.NONE) continue
                    if (compareFingerprints(prints[i], prints[j]) == ScreenshotDuplicate.NONE) continue
                    val d = hashDistance(prints[i], prints[j])
                    if (d < best) {
                        best = d
                        duplicateOf = j
                    }
                }
                var bestExisting = Int.MAX_VALUE
                for (k in existing.indices) {
                    if (compareFingerprints(prints[i], existing[k]) == ScreenshotDuplicate.NONE) continue
                    val d = hashDistance(prints[i], existing[k])
                    if (d < bestExisting) {
                        bestExisting = d
                        duplicateOfExisting = k
                    }
                }
                if (duplicateOf >= 0 || duplicateOfExisting >= 0) {
                    duplicate = ScreenshotDuplicate.SIMILAR
                    // The nearer of the two stays; the other is left out.
                    if (best <= bestExisting) duplicateOfExisting = -1 else duplicateOf = -1
                }
            }
            items.add(
                ScreenshotBatchItem(blank[i], boxes[i], boxes[i], prints[i], duplicate, duplicateOf, duplicateOfExisting, 0)
            )
        }
        return ScreenshotBatch(items, false, emptyList())
    }

    // ---- Rule 5: overlap ----

    /** Per-row cell means over a box's columns and whether each row has content. */
    private class RowCells(val rows: Int, val cells: Int, val values: IntArray, val informative: BooleanArray)

    private fun rowCells(sig: ScreenshotSignature, box: ScreenshotBox, cells: Int): RowCells {
        val range = binsInside(sig, box.x0, box.x1)
        val b0 = range[0]
        val b1 = range[1]
        val xs = sig.binStart(b0)
        val xe = sig.binStart(b1)
        val span = xe - xs
        // Each cell: the bins it overlaps and by how many columns.
        val cellFrom = IntArray(cells)
        val cellLength = IntArray(cells)
        val weights = Array(cells) { IntArray(0) }
        for (c in 0 until cells) {
            val ca = xs + c * span / cells
            val cb = xs + (c + 1) * span / cells
            var first = b0
            while (first < b1 && sig.binStart(first + 1) <= ca) first++
            var last = first
            while (last < b1 && sig.binStart(last) < cb) last++
            cellFrom[c] = first
            cellLength[c] = cb - ca
            weights[c] = IntArray(last - first) { k ->
                val b = first + k
                max(0, min(sig.binStart(b + 1), cb) - max(sig.binStart(b), ca))
            }
        }
        val rows = box.height
        val values = IntArray(rows * cells)
        val informative = BooleanArray(rows)
        for (r in 0 until rows) {
            val y = box.y0 + r
            var lo = 255
            var hi = 0
            for (c in 0 until cells) {
                var sum = 0
                val w = weights[c]
                for (k in w.indices) sum += sig.mean(y, cellFrom[c] + k) * w[k]
                val length = cellLength[c]
                val v = (sum + length / 2) / length
                values[r * cells + c] = v
                if (v < lo) lo = v
                if (v > hi) hi = v
            }
            var busy = 0
            for (b in b0 until b1) if (sig.spread(y, b) >= INFORMATIVE_SPREAD) busy++
            informative[r] = hi - lo >= INFORMATIVE_RANGE || busy >= 2
        }
        return RowCells(rows, cells, values, informative)
    }

    /** Rows grouped by 4 starting at [phase], cells grouped by 4; a group has content if any row has. */
    private fun coarse(source: RowCells, phase: Int): RowCells {
        val rows = max(0, (source.rows - phase) / 4)
        val cells = (source.cells + 3) / 4
        val values = IntArray(rows * cells)
        val informative = BooleanArray(rows)
        for (j in 0 until rows) {
            val r0 = phase + 4 * j
            var any = false
            for (r in r0 until r0 + 4) if (source.informative[r]) any = true
            informative[j] = any
            for (cc in 0 until cells) {
                var sum = 0
                var count = 0
                for (r in r0 until r0 + 4) {
                    for (c in 4 * cc until min(source.cells, 4 * cc + 4)) {
                        sum += source.values[r * source.cells + c]
                        count++
                    }
                }
                values[j * cells + cc] = (sum + count / 2) / count
            }
        }
        return RowCells(rows, cells, values, informative)
    }

    private class Scored(val overlap: Int, val score: Double, val rows: Int)

    /**
     * Rule 5: how many rows at the top of [boxB] in [b] repeat the bottom of
     * [boxA] in [a] (scrolling screenshots), or 0 when there is no reliable
     * match. Only rows with content (in either picture) are compared, so a
     * plain background cannot match by itself; JPEG noise is allowed; a second
     * good match elsewhere makes the answer 0. The boxes must be as wide
     * (within 1 %); may return the whole height of [boxB].
     */
    fun overlap(a: ScreenshotSignature, boxA: ScreenshotBox, b: ScreenshotSignature, boxB: ScreenshotBox): Int =
        overlapDetail(a, boxA, b, boxB).overlap

    /** What `overlap` decided: the rows, the best match's score and the sharpness check's score (−1 if none). */
    internal class OverlapDetail(val overlap: Int, val best: Int, val score: Double, val shifted: Double, val reason: String)

    internal fun overlapDetail(a: ScreenshotSignature, boxA: ScreenshotBox, b: ScreenshotSignature, boxB: ScreenshotBox): OverlapDetail {
        fun none(reason: String) = OverlapDetail(0, 0, -1.0, -1.0, reason)
        if (boxA.isEmpty || boxB.isEmpty) return none("empty box")
        if (abs(boxA.width - boxB.width) * 100 > max(boxA.width, boxB.width)) return none("widths differ")
        val rangeA = binsInside(a, boxA.x0, boxA.x1)
        val rangeB = binsInside(b, boxB.x0, boxB.x1)
        val cells = min(OVERLAP_CELLS, min(rangeA[1] - rangeA[0], rangeB[1] - rangeB[0]))
        if (cells < 1) return none("no columns")
        val ha = boxA.height
        val hb = boxB.height
        val most = min(ha, hb)
        if (most < OVERLAP_MIN_ROWS) return none("too short")
        val fa = rowCells(a, boxA, cells)
        val fb = rowCells(b, boxB, cells)
        val coarseA = Array(4) { coarse(fa, it) }
        val coarseB = coarse(fb, 0)
        val kc = coarseB.cells

        val rough = ArrayList<Scored>()
        for (o in OVERLAP_MIN_ROWS..most) {
            val s = ha - o
            val ca = coarseA[s % 4]
            val ja = s / 4
            val m = o / 4
            var total = 0L
            var rows = 0
            for (j in 0 until m) {
                if (!ca.informative[ja + j] && !coarseB.informative[j]) continue
                rows++
                val pa = (ja + j) * kc
                val pb = j * kc
                for (c in 0 until kc) total += abs(ca.values[pa + c] - coarseB.values[pb + c])
            }
            if (rows >= 3) rough.add(Scored(o, total.toDouble() / (rows * kc).toDouble(), rows))
        }
        if (rough.isEmpty()) return none("no content rows")
        val ranked = rough.sortedWith { p, q ->
            when {
                p.score < q.score -> -1
                p.score > q.score -> 1
                else -> q.overlap.compareTo(p.overlap)
            }
        }

        val evaluated = HashMap<Int, Scored>()
        fun full(o: Int): Scored = evaluated.getOrPut(o) {
            val s = ha - o
            var total = 0L
            var rows = 0
            for (i in 0 until o) {
                if (!fa.informative[s + i] && !fb.informative[i]) continue
                rows++
                val pa = (s + i) * cells
                val pb = i * cells
                for (c in 0 until cells) total += abs(fa.values[pa + c] - fb.values[pb + c])
            }
            val score = if (rows > 0) total.toDouble() / (rows * cells).toDouble() else Double.MAX_VALUE
            Scored(o, score, rows)
        }
        for (candidate in ranked.take(OVERLAP_CANDIDATES)) {
            for (o in max(OVERLAP_MIN_ROWS, candidate.overlap - OVERLAP_REFINE_ROWS)..min(most, candidate.overlap + OVERLAP_REFINE_ROWS)) {
                full(o)
            }
        }
        var best: Scored? = null
        for (o in evaluated.keys.sorted()) {
            val e = evaluated.getValue(o)
            if (e.rows < OVERLAP_MIN_INFORMATIVE) continue
            val current = best
            if (current == null || e.score < current.score || (e.score == current.score && e.overlap > current.overlap)) best = e
        }
        val chosen = best ?: return none("too few content rows")
        if (chosen.score > OVERLAP_MAX_SCORE) return OverlapDetail(0, chosen.overlap, chosen.score, -1.0, "score")
        for (e in evaluated.values.toList()) {
            if (e.rows >= OVERLAP_MIN_INFORMATIVE && e.score <= OVERLAP_MAX_SCORE &&
                abs(e.overlap - chosen.overlap) > OVERLAP_AMBIGUITY_ROWS
            ) {
                return OverlapDetail(0, chosen.overlap, chosen.score, -1.0, "ambiguous")
            }
        }
        var shifted = -1.0
        for (o in intArrayOf(chosen.overlap - OVERLAP_SHARPNESS_SHIFT, chosen.overlap + OVERLAP_SHARPNESS_SHIFT)) {
            if (o < OVERLAP_MIN_ROWS || o > most) continue
            val e = full(o)
            if (e.rows == 0) continue
            if (shifted < 0 || e.score < shifted) shifted = e.score
        }
        if (shifted >= 0 && shifted < chosen.score * OVERLAP_SHARPNESS_RATIO + OVERLAP_SHARPNESS_MARGIN) {
            return OverlapDetail(0, chosen.overlap, chosen.score, shifted, "not sharp")
        }
        return OverlapDetail(chosen.overlap, chosen.overlap, chosen.score, shifted, "ok")
    }

    // ---- Rule 6: pages of a vertical strip ----

    /**
     * Rule 6: cuts [pieces] (drawn one under the other, all as wide as the
     * first) into pages between PAGE_MIN_PERCENT and PAGE_MAX_PERCENT of the
     * width tall (the last may be shorter). Cuts go in the middle of blank
     * bands (rows of one colour) where it can, a tall band preferred, else at
     * the row with the least ink; among those, pages near PAGE_TARGET_PERCENT.
     */
    fun slicePages(pictures: List<ScreenshotSignature>, pieces: List<ScreenshotPiece>): List<ScreenshotPage> {
        val strip = pieces.filter { !it.box.isEmpty }
        if (strip.isEmpty()) return emptyList()
        val width = strip[0].box.width
        val total = strip.sumOf { it.box.height }
        val minHeight = max(1, width * PAGE_MIN_PERCENT / 100)
        val maxHeight = max(minHeight, width * PAGE_MAX_PERCENT / 100)
        val target = width * PAGE_TARGET_PERCENT / 100
        if (total <= maxHeight) return listOf(ScreenshotPage(strip))

        val blank = BooleanArray(total)
        val ink = IntArray(total)
        var row = 0
        for (piece in strip) {
            val sig = pictures[piece.picture]
            val range = binsInside(sig, piece.box.x0, piece.box.x1)
            val b0 = range[0]
            val b1 = range[1]
            val nb = b1 - b0
            val scratch = IntArray(nb)
            for (y in piece.box.y0 until piece.box.y1) {
                val med = rowMedian(sig, y, b0, b1, scratch)
                var calm = true
                var sum = 0L
                for (b in b0 until b1) {
                    val d = abs(sig.mean(y, b) - med)
                    val s = sig.spread(y, b)
                    if (d > SOLID_TOLERANCE || s > SOLID_SPREAD) calm = false
                    sum += d + s / 2
                }
                blank[row] = calm
                ink[row] = (sum * 1000 / (nb.toLong() * 255)).toInt()
                row++
            }
        }

        val cost = LongArray(total + 1) { -1L }
        fun offer(position: Int, value: Long) {
            if (position <= 0 || position >= total) return
            if (cost[position] < 0 || value < cost[position]) cost[position] = value
        }
        val gapGood = max(8, width * GAP_GOOD_PERCENT / 100)
        var y = 0
        while (y < total) {
            if (!blank[y]) {
                y++
                continue
            }
            var end = y
            while (end < total && blank[end]) end++
            val length = end - y
            if (length >= GAP_MIN_ROWS) {
                val value = if (length >= gapGood) 0L else COST_SHORT_GAP
                offer(y + length / 2, value)
                if (length > width / 2) {
                    val step = max(1, width / 4)
                    var p = y + width / 8
                    while (p < end - width / 8) {
                        offer(p, value)
                        p += step
                    }
                }
            }
            y = end
        }
        val block = max(1, width / 4)
        var start = 0
        while (start < total) {
            val stop = min(total, start + block)
            var bestRow = -1
            for (r in start until stop) {
                if (blank[r]) continue
                if (bestRow < 0 || ink[r] < ink[bestRow]) bestRow = r
            }
            if (bestRow >= 0) offer(bestRow, COST_INK + ink[bestRow])
            start = stop
        }

        val positions = ArrayList<Int>()
        positions.add(0)
        for (p in 1 until total) if (cost[p] >= 0) positions.add(p)
        positions.add(total)
        val last = positions.size - 1
        val inf = Long.MAX_VALUE / 4
        val best = LongArray(positions.size) { inf }
        val from = IntArray(positions.size) { -1 }
        best[0] = 0
        for (j in 1..last) {
            var i = j - 1
            while (i >= 0) {
                val h = positions[j] - positions[i]
                if (h > maxHeight) break
                if ((h >= minHeight || j == last) && best[i] < inf) {
                    var penalty = abs(h - target).toLong() * 100 / width
                    if (h < minHeight) penalty += 2000 + (minHeight - h).toLong() * 1000 / width
                    val value = best[i] + COST_PAGE + penalty + if (j == last) 0L else cost[positions[j]]
                    if (value < best[j]) {
                        best[j] = value
                        from[j] = i
                    }
                }
                i--
            }
        }
        val cuts = ArrayList<Int>()
        if (best[last] >= inf) {
            var p = target
            while (p < total) {
                cuts.add(p)
                p += max(1, target)
            }
        } else {
            var k = from[last]
            while (k > 0) {
                cuts.add(positions[k])
                k = from[k]
            }
            cuts.reverse()
        }
        val bounds = ArrayList<Int>()
        bounds.add(0)
        bounds.addAll(cuts)
        bounds.add(total)
        val pages = ArrayList<ScreenshotPage>()
        for (p in 0 until bounds.size - 1) pages.add(ScreenshotPage(piecesBetween(strip, bounds[p], bounds[p + 1])))
        return pages
    }

    private fun piecesBetween(strip: List<ScreenshotPiece>, top: Int, bottom: Int): List<ScreenshotPiece> {
        val out = ArrayList<ScreenshotPiece>()
        var at = 0
        for (piece in strip) {
            val h = piece.box.height
            val a = max(top, at)
            val b = min(bottom, at + h)
            if (b > a) {
                out.add(ScreenshotPiece(piece.picture, ScreenshotBox(piece.box.x0, piece.box.y0 + a - at, piece.box.x1, piece.box.y0 + b - at)))
            }
            at += h
        }
        return out
    }

    /**
     * Rules 5 and 6 for the vertical layout: [pictures] in reading order with
     * their crop [boxes] (use the unified boxes), each picture's repeat of the
     * one before cut off, consecutive pictures of the same crop width joined
     * into one strip and cut into pages. [previous] / [previousBox]: the last
     * page already in the comic when adding to it, compared with the first
     * picture; old pages are not cut again.
     */
    fun planWebtoon(
        pictures: List<ScreenshotSignature>,
        boxes: List<ScreenshotBox>,
        previous: ScreenshotSignature? = null,
        previousBox: ScreenshotBox? = null
    ): ScreenshotWebtoonPlan {
        val n = pictures.size
        val overlaps = IntArray(n)
        for (i in 0 until n) {
            val (sig, box) = if (i == 0) Pair(previous, previousBox) else Pair(pictures[i - 1], boxes[i - 1])
            if (sig != null && box != null) overlaps[i] = overlap(sig, box, pictures[i], boxes[i])
        }
        val pages = ArrayList<ScreenshotPage>()
        val strip = ArrayList<ScreenshotPiece>()
        for (i in 0 until n) {
            val box = boxes[i]
            if (overlaps[i] >= box.height) continue
            val piece = ScreenshotPiece(i, ScreenshotBox(box.x0, box.y0 + overlaps[i], box.x1, box.y1))
            if (strip.isNotEmpty() && strip[0].box.width != piece.box.width) {
                pages.addAll(slicePages(pictures, strip))
                strip.clear()
            }
            strip.add(piece)
        }
        if (strip.isNotEmpty()) pages.addAll(slicePages(pictures, strip))
        return ScreenshotWebtoonPlan(overlaps.toList(), pages)
    }

    // ---- Rule 7 ----

    /**
     * Whether a batch looks like a vertical comic: most consecutive pictures
     * overlap, or the cropped pictures are tall (median height ≥ 1.8 × width).
     * [boxes] and [overlaps]: the kept pictures', in order; empty boxes are not
     * measured (`analyzeBatch` empties the ones whose bars were not found).
     */
    fun suggestWebtoon(boxes: List<ScreenshotBox>, overlaps: List<Int>): Boolean {
        val n = boxes.size
        if (n == 0) return false
        if (n >= 2) {
            var with = 0
            for (i in 1 until n) if (i < overlaps.size && overlaps[i] > 0) with++
            if (with > 0 && with * 2 >= n - 1) return true
        }
        val aspects = boxes.filter { !it.isEmpty }.map { it.height * 100 / it.width }.sorted()
        if (aspects.isEmpty()) return false
        return aspects[(aspects.size - 1) / 2] >= WEBTOON_ASPECT_PERCENT
    }

    /** Whether an existing comic (CBZ …) opens as a vertical comic: most pages taller than 2.5 × their width. */
    fun defaultToWebtoon(pageSizes: List<Pair<Int, Int>>): Boolean {
        if (pageSizes.isEmpty()) return false
        val tall = pageSizes.count { (w, h) -> w > 0 && h.toLong() * 10 > w.toLong() * 25 }
        return tall * 2 > pageSizes.size
    }
}

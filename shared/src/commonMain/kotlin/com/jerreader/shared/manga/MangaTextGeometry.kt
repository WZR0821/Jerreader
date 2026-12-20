package com.jerreader.shared.manga

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.truncate

// 漫画识字的几何部分（2.2.0）：点一下之后，先在本机找出这块字的范围，抠成一张
// 干净的小图、抹掉注音，再交给识字引擎。这里只有纯计算，是 iOS
// `Jerreader/Features/Reader/MangaTextGeometry.swift` 的逐行移植；两端用同一份
// `shared/parity/manga_text.json` 核对（安卓 `MangaTextParityTest`，iOS 主机测试
// `manga-text`），改规则先改用例。
//
// 阈值按 1500 像素宽的页面定，别的宽度按比例缩放（`scale`）。
//
// Swift 的 Int32 标签在这里是 Int；`[UInt8]` 像素是 ByteArray（读出来要 `and 0xFF`，
// 用 `image[index]` 即可）；`Set<Int32>` 是 `Set<Int>`。

/** Swift's `Double.rounded()`: to nearest, ties away from zero (Kotlin's `round` is half-even). */
internal fun swiftRounded(value: Double): Double {
    val whole = truncate(value)
    val fraction = value - whole
    return when {
        fraction >= 0.5 -> whole + 1.0
        fraction <= -0.5 -> whole - 1.0
        else -> whole
    }
}

/** A growable stack of ints for the flood fills. */
private class MangaIntStack(capacity: Int) {
    private var items = IntArray(max(capacity, 16))
    var size = 0
        private set

    fun push(value: Int) {
        if (size == items.size) items = items.copyOf(items.size * 2)
        items[size] = value
        size += 1
    }

    fun pop(): Int {
        size -= 1
        return items[size]
    }
}

/** An 8-bit grey page, row-major, 0 black … 255 white. [pixels] holds the unsigned values as bytes. */
class MangaGrayImage(val width: Int, val height: Int, val pixels: ByteArray) {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height) {
            "MangaGrayImage needs width * height pixels (${width}x$height, ${pixels.size} given)"
        }
    }

    /** A page of one grey (Swift `init(width:height:fill:)`); sizes below 1 become 1. */
    constructor(width: Int, height: Int, fill: Int) : this(
        max(width, 1),
        max(height, 1),
        ByteArray(max(width, 1) * max(height, 1)) { fill.toByte() }
    )

    /** The grey at a row-major index, 0 … 255. */
    operator fun get(index: Int): Int = pixels[index].toInt() and 0xFF

    operator fun set(index: Int, value: Int) {
        pixels[index] = value.toByte()
    }

    fun inverted(): MangaGrayImage = MangaGrayImage(
        width,
        height,
        ByteArray(pixels.size) { (255 - (pixels[it].toInt() and 0xFF)).toByte() }
    )

    /** The mean grey of `rect` clipped to the image; 255 for an empty rect. */
    fun meanValue(rect: MangaPixelRect): Int {
        val clipped = rect.clipped(width, height) ?: return 255
        var sum = 0L
        for (y in clipped.minY..clipped.maxY) {
            val row = y * width
            for (x in clipped.minX..clipped.maxX) {
                sum += pixels[row + x].toInt() and 0xFF
            }
        }
        return (sum / max(clipped.width * clipped.height, 1)).toInt()
    }

    override fun equals(other: Any?): Boolean =
        other is MangaGrayImage && other.width == width && other.height == height &&
            other.pixels.contentEquals(pixels)

    override fun hashCode(): Int = (width * 31 + height) * 31 + pixels.contentHashCode()

    override fun toString(): String = "MangaGrayImage(${width}x$height)"
}

/** An inclusive pixel rectangle. */
data class MangaPixelRect(val minX: Int, val minY: Int, val maxX: Int, val maxY: Int) {
    val width: Int get() = maxX - minX + 1
    val height: Int get() = maxY - minY + 1
    val area: Int get() = max(width, 0) * max(height, 0)
    val centerX: Double get() = (minX + maxX).toDouble() / 2
    val centerY: Double get() = (minY + maxY).toDouble() / 2

    fun union(other: MangaPixelRect): MangaPixelRect = MangaPixelRect(
        minX = min(minX, other.minX), minY = min(minY, other.minY),
        maxX = max(maxX, other.maxX), maxY = max(maxY, other.maxY)
    )

    fun expanded(amount: Int): MangaPixelRect =
        MangaPixelRect(minX = minX - amount, minY = minY - amount, maxX = maxX + amount, maxY = maxY + amount)

    fun contains(x: Int, y: Int): Boolean = x >= minX && x <= maxX && y >= minY && y <= maxY

    fun intersects(other: MangaPixelRect): Boolean =
        minX <= other.maxX && other.minX <= maxX && minY <= other.maxY && other.minY <= maxY

    /** The share of the smaller rect covered by both. */
    fun overlapShare(other: MangaPixelRect): Double {
        val ix = min(maxX, other.maxX) - max(minX, other.minX) + 1
        val iy = min(maxY, other.maxY) - max(minY, other.minY) + 1
        if (ix <= 0 || iy <= 0) return 0.0
        return (ix * iy).toDouble() / max(min(area, other.area), 1).toDouble()
    }

    fun clipped(width: Int, height: Int): MangaPixelRect? {
        val rect = MangaPixelRect(
            minX = max(minX, 0), minY = max(minY, 0),
            maxX = min(maxX, width - 1), maxY = min(maxY, height - 1)
        )
        return if (rect.maxX >= rect.minX && rect.maxY >= rect.minY) rect else null
    }

    companion object {
        /** Swift `init(x:y:width:height:)`. */
        fun of(x: Int, y: Int, width: Int, height: Int): MangaPixelRect =
            MangaPixelRect(minX = x, minY = y, maxX = x + width - 1, maxY = y + height - 1)
    }
}

/** One connected component: a white area or an ink blob. */
data class MangaBlob(
    val area: Int = 0,
    val minX: Int = Int.MAX_VALUE,
    val minY: Int = Int.MAX_VALUE,
    val maxX: Int = -1,
    val maxY: Int = -1,
    val touchesBorder: Boolean = false
) {
    val width: Int get() = maxX - minX + 1
    val height: Int get() = maxY - minY + 1
    val dimension: Double get() = max(width, height).toDouble()
    val fill: Double get() = area.toDouble() / max(width * height, 1).toDouble()
    val aspect: Double get() = max(width, height).toDouble() / max(min(width, height), 1).toDouble()
    val centerX: Double get() = (minX + maxX).toDouble() / 2
    val centerY: Double get() = (minY + maxY).toDouble() / 2
    val rect: MangaPixelRect get() = MangaPixelRect(minX = minX, minY = minY, maxX = maxX, maxY = maxY)

    /** The gap between two boxes along each axis (dx, dy), 0 when they overlap. */
    fun gaps(other: MangaBlob): Pair<Int, Int> = Pair(
        max(0, max(minX - other.maxX, other.minX - maxX)),
        max(0, max(minY - other.maxY, other.minY - maxY))
    )
}

object MangaTextRules {
    /** The page width the thresholds were tuned on. */
    const val REFERENCE_WIDTH = 1500.0
    const val WHITE_THRESHOLD = 200
    const val INK_THRESHOLD = 160
    /** Pages whose 90th-percentile brightness sits below this adapt white/ink thresholds to paper tone. */
    const val PAPER_WHITE_AUTO_THRESHOLD = 238
    const val PAPER_WHITE_AUTO_MIN = 150
    /** Stricter local threshold used to isolate unbordered white balloons on bright colour art. */
    const val BRIGHT_BALLOON_THRESHOLD = 244
    /** Local window half-size for normalising coloured/shaded caption boxes (e.g. orange captions). */
    const val COLORED_BOX_WINDOW_HALF = 360.0
    const val COLORED_BOX_SAMPLE_HALF = 90.0
    const val COLORED_BOX_MIN_CONTRAST = 55
    /** Caps preventing free-text clustering from running away across panel art or whole pages. */
    const val FREE_TEXT_MAX_WIDTH_SHARE = 0.55
    const val FREE_TEXT_MAX_HEIGHT_SHARE = 0.55
    const val FREE_TEXT_MAX_AREA_SHARE = 0.22
    /** Free text (2.2.3), as iOS: widest gap across lines before the direction is known, and along a line after. */
    const val FREE_TEXT_LINE_GAP = 0.8
    const val FREE_TEXT_WORD_GAP = 1.5
    /** Paper share around a seed that makes it text on paper; a neighbour then needs the second; background run in glyphs. */
    const val FREE_TEXT_PAPER_SEED_SHARE = 0.75
    const val FREE_TEXT_PAPER_NEIGHBOUR_SHARE = 0.5
    const val FREE_TEXT_BACKGROUND_RUN = 0.25
    /** Free-text blobs smaller than this, in glyphs, join only within half a glyph of another. */
    const val FREE_TEXT_SMALLEST_BRIDGE = 0.45
    /** A tap whose surroundings average darker than this reads the page inverted. */
    const val DARK_MEAN = 110
    const val TAP_WINDOW_HALF = 20.0
    /** Outer window sampled to tell dark backgrounds from thick black strokes on white. */
    const val DARK_OUTER_WINDOW_HALF = 55.0
    const val DARK_OUTER_BRIGHT_THRESHOLD = 185
    const val DARK_OUTER_BRIGHT_MEAN = 145
    const val DARK_OUTER_BRIGHT_SHARE = 0.35
    const val MINIMUM_BALLOON_AREA = 900.0
    const val MAXIMUM_BALLOON_PAGE_SHARE = 0.25
    const val MAXIMUM_NESTED_WHITE_SHARE = 0.15
    const val MAXIMUM_LARGEST_INK_SHARE = 0.25
    const val MINIMUM_INK_RATIO = 0.008
    const val MINIMUM_BALLOON_SOLIDITY = 0.58
    const val MINIMUM_LARGE_BALLOON_SOLIDITY = 0.66
    const val LARGE_BALLOON_PAGE_SHARE = 0.01
    const val MINIMUM_BALLOON_GLYPH_SIZE = 13.5
    const val MINIMUM_SINGLE_GLYPH_SIZE = 24.0
    const val CLOSE_WINDOW_HALF = 420.0
    const val WINDOW_CROP_HALF = 165.0
    /** Glyphs read best at about this height in pixels. */
    const val READING_GLYPH_HEIGHT = 44.0
    /** 2.2.3: a block of at most this many lines is read line by line when every crop read too little. */
    const val MAXIMUM_LINES_READ_ONE_BY_ONE = 8
    /** A tapped block read below this completeness is shown as read in part. */
    const val PARTIAL_TAP_READING = 0.4
    /** 2.2.3: texts of one enclosed area farther apart than this, in glyphs across their lines, are separate balloons. */
    const val SUB_BALLOON_GAP = 1.5
    /** 2.2.3 selection: Latin letters of one line farther apart than this share of the median letter height are separate words. */
    const val SELECTION_WORD_GAP = 0.35

    // 2.6.0 whole-page text detection (Swift `MangaTextRules` extension).
    /** A free-text seed is a glyph-like blob at least this share of the page width on its long side, and at most [PAGE_SEED_MAX_SHARE]. */
    const val PAGE_SEED_MIN_SHARE = 0.009
    const val PAGE_SEED_MAX_SHARE = 0.07
    /** A free-text block's glyph size is at least this share of the page width. */
    const val PAGE_MIN_GLYPH_SHARE = 0.0095
    /** A free-text block covers at most this share of the page. */
    const val PAGE_MAX_BLOCK_AREA_SHARE = 0.12
    const val PAGE_BALLOON_MINIMUM_CELLS = 1
    /** In `textLikeness`, foreign ink counts only when its blob is drawing: longer than this many glyphs, or not glyph-like. */
    const val LIKENESS_DRAWING_SIZE = 2.0
    const val TRIM_FOREIGN_INK = 0.5
    /** A cell wider across its line than this many glyphs is drawing to `trimmedLines`. */
    const val TRIM_LARGE_CELL_ACROSS = 1.3
    const val PAGE_BALLOON_TEXT_INK_SHARE = 0.5
    const val PAGE_PANEL_AREA_RATIO = 4.0
    const val PAGE_PANEL_DRAWING_SIZE = 2.5
    const val PAGE_LINE_MERGE_SIZE_RATIO = 1.35
    const val PAGE_LINE_MERGE_OVERLAP = 0.5
    const val PAGE_LINE_MERGE_GAP = 1.25
    const val PAGE_LINE_MERGE_ALONG_GAP = 1.6
    const val PAGE_DARK_BOX_MINIMUM_CELLS = 2
    const val PAGE_FREE_TEXT_MINIMUM_CELLS = 3
    const val PAGE_FREE_TEXT_MAXIMUM_FOREIGN_INK = 0.2
    const val PAGE_FREE_TEXT_MINIMUM_PAPER = 0.7
    /**
     * 2.9.0 (`MangaTextLocator.glyphSize`, as iOS): a blob longer than this
     * many times its width is a line, and a line longer than
     * [GLYPH_LINE_LENGTH] times the glyphs' own size does not set the glyph
     * size. The glyphs' own size comes from the blobs that are not lines and
     * at least [GLYPH_SHAPE_FLOOR] of the longest of them, and counts only
     * when it is at least [GLYPH_BASE_FLOOR] of the longest blob. A two-em
     * dash is about twice the glyphs (2.2 to 2.4 times in the samples); a
     * stroke of a drawing next to a balloon's outline a glyph and a quarter
     * long is not.
     */
    const val GLYPH_LINE_ASPECT = 4.0
    const val GLYPH_LINE_LENGTH = 1.5
    const val GLYPH_SHAPE_FLOOR = 0.3
    const val GLYPH_BASE_FLOOR = 0.25
    /** More lines than this in a block are drawing (hatching, speed lines), not the dashes of a line of text: then every blob sets the size. */
    const val GLYPH_LINE_MAXIMUM_COUNT = 2
    /** A line longer than this many glyphs is a panel edge or a drawn line, not a dash (a four-em dash is four): then every blob sets the size. */
    const val GLYPH_LINE_MAXIMUM_LENGTH = 5.0
    /** A dash is centred within this many glyphs of a glyph or dot of its line, across the line. */
    const val GLYPH_LINE_OFFSET = 0.5
    /** 2.9.0 (`MangaTextLocator.isShortBalloon`): a white balloon whose text is one line at most this many glyphs across and along. */
    const val SHORT_BALLOON_ACROSS = 1.6
    const val SHORT_BALLOON_ALONG = 6.5
    /** Blobs this share of the page width long or longer outline the live area. */
    const val LIVE_AREA_BLOB_SHARE = 0.3
    /** Margin furniture is set smaller than this share of the body's glyphs. */
    const val MARGIN_GLYPH_RATIO = 0.9
    /** …and lies wholly within this share of the page from one of its edges. */
    const val MARGIN_BAND_SHARE = 0.12
    const val MINIMUM_ANALYSIS_WIDTH = 1_000
    const val MAXIMUM_ANALYSIS_PIXELS = 12_000_000

    /**
     * The size a page of `width`×`height` is analysed at (2.6.0): scaled by
     * min(1, maximumSide / long side); raised so the width is at least
     * min(width, [MINIMUM_ANALYSIS_WIDTH]); lowered so width×height stays within
     * [MAXIMUM_ANALYSIS_PIXELS]; never enlarged. Each side rounded, at least 1.
     */
    fun analysisSize(width: Int, height: Int, maximumSide: Int): Pair<Int, Int> {
        val w = max(width, 1).toDouble()
        val h = max(height, 1).toDouble()
        var factor = min(1.0, maximumSide.toDouble() / max(w, h))
        val narrowest = min(w, MINIMUM_ANALYSIS_WIDTH.toDouble())
        if (w * factor < narrowest) factor = narrowest / w
        if (w * h * factor * factor > MAXIMUM_ANALYSIS_PIXELS.toDouble()) {
            factor = sqrt(MAXIMUM_ANALYSIS_PIXELS.toDouble() / (w * h))
        }
        factor = min(factor, 1.0)
        return Pair(max(swiftRounded(w * factor).toInt(), 1), max(swiftRounded(h * factor).toInt(), 1))
    }
}

object MangaComponentLabeling {
    /**
     * Labels the `true` pixels of `mask`; label 0 is background and
     * `blobs[0]` is an empty placeholder so a label indexes its blob.
     * Returns (labels, blobs).
     */
    fun label(
        mask: BooleanArray,
        width: Int,
        height: Int,
        eightConnected: Boolean
    ): Pair<IntArray, List<MangaBlob>> {
        val count = width * height
        val labels = IntArray(count)
        val blobs = ArrayList<MangaBlob>()
        blobs.add(MangaBlob())
        val stack = MangaIntStack(4096)
        for (start in 0 until count) {
            if (!mask[start] || labels[start] != 0) continue
            val id = blobs.size
            var area = 0
            var minX = Int.MAX_VALUE
            var minY = Int.MAX_VALUE
            var maxX = -1
            var maxY = -1
            var touchesBorder = false
            labels[start] = id
            stack.push(start)
            while (stack.size > 0) {
                val index = stack.pop()
                val x = index % width
                val y = index / width
                area += 1
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                if (x == 0 || y == 0 || x == width - 1 || y == height - 1) {
                    touchesBorder = true
                }
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= height) continue
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        if (!eightConnected && dx != 0 && dy != 0) continue
                        val nx = x + dx
                        if (nx < 0 || nx >= width) continue
                        val neighbour = ny * width + nx
                        if (mask[neighbour] && labels[neighbour] == 0) {
                            labels[neighbour] = id
                            stack.push(neighbour)
                        }
                    }
                }
            }
            blobs.add(MangaBlob(area, minX, minY, maxX, maxY, touchesBorder))
        }
        return Pair(labels, blobs)
    }
}

/**
 * One page, labelled once: the white areas (balloon candidates, 4-connected
 * so a balloon does not leak through a diagonal gap in its outline) and the
 * ink blobs (glyph candidates, 8-connected).
 */
class MangaPageAnalysis(
    val image: MangaGrayImage,
    pageWidth: Int? = null,
    pageHeight: Int? = null
) {
    val pageWidth: Int = pageWidth ?: image.width
    val pageHeight: Int = pageHeight ?: image.height
    val scale: Double = this.pageWidth.toDouble() / MangaTextRules.REFERENCE_WIDTH
    val paperWhite: Int
    val whiteThreshold: Int
    val inkThreshold: Int
    val whiteLabels: IntArray
    val whiteBlobs: List<MangaBlob>
    val inkLabels: IntArray
    val inkBlobs: List<MangaBlob>

    init {
        val count = image.width * image.height
        val pixels = image.pixels
        val histogram = IntArray(256)
        for (index in 0 until count) {
            histogram[pixels[index].toInt() and 0xFF] += 1
        }
        val target90 = (count.toDouble() * 0.90).toInt()
        var acc = 0
        var p90 = 255
        if (count > 0) {
            for (value in 0 until 256) {
                acc += histogram[value]
                if (acc >= target90) {
                    p90 = value
                    break
                }
            }
        }
        paperWhite = p90
        if (p90 >= MangaTextRules.PAPER_WHITE_AUTO_MIN && p90 < MangaTextRules.PAPER_WHITE_AUTO_THRESHOLD) {
            val w = min(MangaTextRules.WHITE_THRESHOLD, max(145, p90 - 20))
            val k = min(w - 16, max(MangaTextRules.INK_THRESHOLD, p90 - 36))
            whiteThreshold = w
            inkThreshold = k
        } else {
            whiteThreshold = MangaTextRules.WHITE_THRESHOLD
            inkThreshold = MangaTextRules.INK_THRESHOLD
        }

        val white = BooleanArray(count)
        val ink = BooleanArray(count)
        for (index in 0 until count) {
            val value = pixels[index].toInt() and 0xFF
            white[index] = value >= whiteThreshold
            ink[index] = value < inkThreshold
        }
        val whiteResult = MangaComponentLabeling.label(white, image.width, image.height, eightConnected = false)
        whiteLabels = whiteResult.first
        whiteBlobs = whiteResult.second
        val inkResult = MangaComponentLabeling.label(ink, image.width, image.height, eightConnected = true)
        inkLabels = inkResult.first
        inkBlobs = inkResult.second
    }

    /**
     * Gently stretches low-contrast gray/yellowed scans to white paper + dark ink for OCR,
     * while leaving bright digital pages untouched.
     */
    fun normalizedPixelByte(raw: Byte): Byte {
        if (paperWhite < MangaTextRules.PAPER_WHITE_AUTO_MIN || paperWhite >= MangaTextRules.PAPER_WHITE_AUTO_THRESHOLD) {
            return raw
        }
        val high = max(paperWhite - 6, 140)
        val low = max(0, inkThreshold - 115)
        val span = max(high - low, 40)
        val v = raw.toInt() and 0xFF
        if (v >= high) return 255.toByte()
        if (v <= low) return 0.toByte()
        return swiftRounded(((v - low).toDouble() / span.toDouble()) * 255.0).toInt().toByte()
    }

    val width: Int get() = image.width
    val height: Int get() = image.height

    fun scaled(value: Double): Int = swiftRounded(value * scale).toInt()

    /** The bounding box of some ink blobs. */
    fun bounds(ids: List<Int>): MangaPixelRect? {
        if (ids.isEmpty()) return null
        var rect = inkBlobs[ids[0]].rect
        for (position in 1 until ids.size) {
            rect = rect.union(inkBlobs[ids[position]].rect)
        }
        return rect
    }
}

/** A white area plus everything it encloses: a balloon or caption box. */
class MangaEnclosedRegion(
    val label: Int,
    val bounds: MangaPixelRect,
    /** `bounds.width * bounds.height`, true inside the outline. */
    val enclosed: BooleanArray,
    val whiteArea: Int,
    val enclosedArea: Int,
    val nestedWhite: Int,
    val inkArea: Int,
    val inkIDs: List<Int>
) {
    val inkRatio: Double
        get() = inkArea.toDouble() / max(whiteArea + enclosedArea, 1).toDouble()

    /**
     * White that belongs to something else inside (another balloon, a
     * face); the counters of glyphs stay tiny.
     */
    val nestedShare: Double
        get() = nestedWhite.toDouble() / max(whiteArea, 1).toDouble()

    override fun equals(other: Any?): Boolean =
        other is MangaEnclosedRegion && other.label == label && other.bounds == bounds &&
            other.whiteArea == whiteArea && other.enclosedArea == enclosedArea &&
            other.nestedWhite == nestedWhite && other.inkArea == inkArea && other.inkIDs == inkIDs &&
            other.enclosed.contentEquals(enclosed)

    override fun hashCode(): Int {
        var result = label
        result = 31 * result + bounds.hashCode()
        result = 31 * result + whiteArea
        result = 31 * result + enclosedArea
        result = 31 * result + inkIDs.hashCode()
        return result
    }

    override fun toString(): String =
        "MangaEnclosedRegion(label=$label, bounds=$bounds, inkIDs=${inkIDs.size})"
}

/** Glyph size, writing direction and the furigana of one block of text. */
data class MangaGlyphLayout(
    val glyphSize: Double = 0.0,
    val isVertical: Boolean = true,
    /** Column centres (x) for vertical text, row centres (y) for horizontal. */
    val lineCenters: List<Double> = emptyList(),
    val furiganaIDs: Set<Int> = emptySet()
) {
    val lineCount: Int get() = lineCenters.size
}

enum class MangaTextSource(val rawValue: String) {
    /** Inside a balloon or caption box. */
    ENCLOSED("enclosed"),
    /** No box around it: lettering, sound effects, a handwritten aside. */
    FREE_TEXT("freeText"),
    /** A rectangle the reader dragged. */
    MANUAL("manual");

    companion object {
        fun fromRawValue(rawValue: String): MangaTextSource? = entries.firstOrNull { it.rawValue == rawValue }
    }
}

data class MangaTextLocation(
    val source: MangaTextSource,
    /** The block in page pixels: the balloon for enclosed text, the glyphs otherwise. */
    val bounds: MangaPixelRect,
    /** The glyphs themselves, furigana left out. */
    val textBounds: MangaPixelRect,
    val layout: MangaGlyphLayout,
    /** Every ink blob of the block, furigana included. */
    val inkIDs: List<Int>,
    val region: MangaEnclosedRegion?,
    /** Located on the inverted page (white lettering on black). */
    val isInverted: Boolean,
    /**
     * Free text the page's detection found on paper (2.6.0, `pageTextBlocks`):
     * an open balloon or a caption more than lettering, so it is judged like a
     * balloon's text (never a sound effect).
     */
    val foundOnPage: Boolean = false
) {
    /** The ink that is text, furigana left out. */
    val glyphIDs: List<Int>
        get() = inkIDs.filter { it !in layout.furiganaIDs }
}

/**
 * One line of a block (a column for vertical text) in page pixels: what is
 * highlighted, and later what a selection handle snaps to (2.2.3, as iOS).
 */
data class MangaTextLine(
    /** The line's glyphs, furigana left out. */
    val rect: MangaPixelRect,
    val glyphIDs: List<Int>
)

/**
 * What one character cell of a vertical column is shaped like (2.5.0 §2).
 * It decides whether the cell is turned when the column is re-laid as one
 * line, and which misreadings of it `MangaTextPolicy.repairedByShapes`
 * puts back. Swift `MangaCellShape`; [rawValue] is the name
 * `shared/parity/manga_text.json` uses.
 */
enum class MangaCellShape(val rawValue: String) {
    /** A character, or anything not told apart below. */
    GLYPH("glyph"),
    /**
     * Small dots down the column's axis (a vertical ellipsis ︙), or three
     * or more side by side (an ellipsis set without its vertical form).
     */
    DOTS("dots"),
    /** Two small dots side by side: a colon turned for vertical text. */
    COLON("colon"),
    /** One small solid dot on the axis with room above and below: a middle dot (・). */
    DOT("dot"),
    /** One straight tall stroke on the axis, alone in its rows: a long vowel (ー) or a dash (―). */
    BAR("bar"),
    /** A bar at least two characters long: a two-em dash (――). */
    DASH("dash"),
    /** One tall stroke on the axis that sways left and right: a wave dash (〜). */
    WAVE("wave");

    companion object {
        fun fromRawValue(rawValue: String): MangaCellShape? = entries.firstOrNull { it.rawValue == rawValue }
    }
}

/** One character cell of a vertical column, top to bottom (2.5.0). */
data class MangaGlyphCell(
    val ids: List<Int>,
    val rect: MangaPixelRect,
    val shape: MangaCellShape,
    /** Turned a quarter in a restacked line, so it reads as its horizontal form. */
    val rotates: Boolean
)

sealed class MangaLocateOutcome {
    data class Text(val location: MangaTextLocation) : MangaLocateOutcome()

    /** Nothing that looks like text under the finger, and why (Swift `.nothing`). */
    data class NothingFound(val reason: String) : MangaLocateOutcome()
}

/**
 * A locally contrast-stretched crop centred on a coloured/shaded caption box,
 * allowing normal white-background geometry and OCR to read non-white captions.
 */
class MangaLocalAnalysis(
    val analysis: MangaPageAnalysis,
    val offsetX: Int,
    val offsetY: Int,
    val tapX: Int,
    val tapY: Int
)

object MangaTextLocator {
    /**
     * Whether the surroundings of a tap are dark, so the page is read inverted.
     * A second, wider sample rejects taps that landed squarely on a thick black
     * stroke drawn on white paper.
     */
    fun isDark(image: MangaGrayImage, x: Int, y: Int): Boolean {
        val scale = image.width.toDouble() / MangaTextRules.REFERENCE_WIDTH
        val half = max(swiftRounded(MangaTextRules.TAP_WINDOW_HALF * scale).toInt(), 6)
        val rect = MangaPixelRect(minX = x - half, minY = y - half, maxX = x + half, maxY = y + half)
        if (image.meanValue(rect) >= MangaTextRules.DARK_MEAN) return false
        val outerHalf = max(swiftRounded(MangaTextRules.DARK_OUTER_WINDOW_HALF * scale).toInt(), 18)
        val outerRect = MangaPixelRect(
            minX = x - outerHalf, minY = y - outerHalf,
            maxX = x + outerHalf, maxY = y + outerHalf
        )
        val clipped = outerRect.clipped(image.width, image.height) ?: return true
        var sum = 0L
        var bright = 0
        for (oy in clipped.minY..clipped.maxY) {
            val row = oy * image.width
            for (ox in clipped.minX..clipped.maxX) {
                val value = image[row + ox]
                sum += value
                if (value >= MangaTextRules.DARK_OUTER_BRIGHT_THRESHOLD) bright += 1
            }
        }
        val count = max(clipped.width * clipped.height, 1)
        val outerMean = (sum / count).toInt()
        val brightShare = bright.toDouble() / count.toDouble()
        if (outerMean >= MangaTextRules.DARK_OUTER_BRIGHT_MEAN ||
            brightShare >= MangaTextRules.DARK_OUTER_BRIGHT_SHARE
        ) {
            return false
        }
        return true
    }

    /**
     * What is under a tap at page pixel (x, y) of `analysis`.
     * @param detectsFurigana false for books without ruby (Chinese, English).
     * @param allowsVertical false for horizontal-only languages (English).
     */
    fun locate(
        analysis: MangaPageAnalysis,
        x: Int,
        y: Int,
        isInverted: Boolean = false,
        detectsFurigana: Boolean = true,
        allowsVertical: Boolean = true
    ): MangaLocateOutcome {
        if (x < 0 || y < 0 || x >= analysis.width || y >= analysis.height) {
            return MangaLocateOutcome.NothingFound("点在页面外")
        }
        val half = max(analysis.scaled(MangaTextRules.TAP_WINDOW_HALF), 6)
        val counts = HashMap<Int, Int>()
        for (wy in max(0, y - half)..min(analysis.height - 1, y + half)) {
            val row = wy * analysis.width
            for (wx in max(0, x - half)..min(analysis.width - 1, x + half)) {
                val label = analysis.whiteLabels[row + wx]
                if (label != 0) counts[label] = (counts[label] ?: 0) + 1
            }
        }
        var reason = "手指下没有白底"
        // The majority label; ties go to the smaller label so both platforms agree.
        var majority = 0
        var majorityCount = 0
        for ((label, count) in counts) {
            if (count > majorityCount || (count == majorityCount && label < majority)) {
                majority = label
                majorityCount = count
            }
        }
        if (majorityCount > 0) {
            when (val verdict = balloonVerdict(analysis, majority)) {
                is BalloonVerdict.Accepted -> {
                    return MangaLocateOutcome.Text(
                        subBlock(
                            analysis,
                            makeEnclosedLocation(analysis, verdict.region, isInverted, detectsFurigana, allowsVertical),
                            x, y
                        )
                    )
                }
                is BalloonVerdict.Rejected -> {
                    reason = verdict.reason
                    if (reason == "白底连到页边" || reason == "白底太大") {
                        val closed = closedBalloonRegion(analysis, x, y)
                        if (closed != null) {
                            return MangaLocateOutcome.Text(
                                subBlock(
                                    analysis,
                                    makeEnclosedLocation(analysis, closed, isInverted, detectsFurigana, allowsVertical),
                                    x, y
                                )
                            )
                        }
                        // Colour comics often draw pure-white balloons without black outlines against bright skies;
                        // retrying local closure at a stricter white threshold cleanly seals them.
                        if (analysis.paperWhite >= 245) {
                            val sampleRect = MangaPixelRect(minX = x - half, minY = y - half, maxX = x + half, maxY = y + half)
                            if (analysis.image.meanValue(sampleRect) >= 225) {
                                val brightClosed = closedBalloonRegion(
                                    analysis, x, y, threshold = MangaTextRules.BRIGHT_BALLOON_THRESHOLD
                                )
                                if (brightClosed != null) {
                                    return MangaLocateOutcome.Text(
                                        subBlock(
                                            analysis,
                                            makeEnclosedLocation(
                                                analysis, brightClosed, isInverted, detectsFurigana, allowsVertical
                                            ),
                                            x, y
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        val cluster = freeTextCluster(analysis, x, y, allowsVertical)
        val bounds = if (cluster.isEmpty()) null else analysis.bounds(cluster)
        if (bounds != null) {
            // Free text has no ruby worth wiping: what sits beside a sound
            // effect is more lettering, not a reading.
            val layout = analyzeGlyphs(
                analysis, cluster, detectsFurigana = false, allowsVertical = allowsVertical
            ).copy(furiganaIDs = emptySet())
            return MangaLocateOutcome.Text(
                MangaTextLocation(
                    source = MangaTextSource.FREE_TEXT,
                    bounds = bounds,
                    textBounds = bounds,
                    layout = layout,
                    inkIDs = cluster,
                    region = null,
                    isInverted = isInverted
                )
            )
        }
        return MangaLocateOutcome.NothingFound(reason)
    }

    private fun makeEnclosedLocation(
        analysis: MangaPageAnalysis,
        region: MangaEnclosedRegion,
        isInverted: Boolean,
        detectsFurigana: Boolean,
        allowsVertical: Boolean
    ): MangaTextLocation {
        val layout = analyzeGlyphs(analysis, region.inkIDs, detectsFurigana, allowsVertical)
        val glyphs = region.inkIDs.filter { it !in layout.furiganaIDs }
        return MangaTextLocation(
            source = MangaTextSource.ENCLOSED,
            bounds = region.bounds,
            textBounds = analysis.bounds(glyphs) ?: region.bounds,
            layout = layout,
            inkIDs = region.inkIDs,
            region = region,
            isInverted = isInverted
        )
    }

    /**
     * The separate texts of one enclosed area (2.2.3, as iOS `subBlocks`):
     * balloons drawn joined at a neck share one white area, but their texts
     * stand apart by more than `SUB_BALLOON_GAP` glyphs across the lines (and
     * twice the usual gap between glyphs along a line). One location per
     * text, in reading order; the area itself when it holds one text.
     */
    fun subBlocks(analysis: MangaPageAnalysis, location: MangaTextLocation): List<MangaTextLocation> {
        val region = location.region ?: return listOf(location)
        if (location.layout.glyphSize < 1) return listOf(location)
        val lines = textLines(analysis, location)
        if (lines.size < 2) return listOf(location)
        val size = location.layout.glyphSize
        val vertical = location.layout.isVertical
        val charGaps = ArrayList<Int>()
        for (line in lines) {
            val blobs = line.glyphIDs.map { analysis.inkBlobs[it] }
                .sortedWith(compareBy { if (vertical) it.minY else it.minX })
            for (index in 1 until max(blobs.size, 1)) {
                val gap = if (vertical) blobs[index].minY - blobs[index - 1].maxY - 1 else blobs[index].minX - blobs[index - 1].maxX - 1
                if (gap > 0) charGaps.add(gap)
            }
        }
        val typicalGap = if (charGaps.isEmpty()) 0 else charGaps.sorted()[charGaps.size / 2]
        val splitGap = max(MangaTextRules.SUB_BALLOON_GAP * size, 2.0 * typicalGap.toDouble())
        val groups = ArrayList<ArrayList<MangaTextLine>>()
        groups.add(arrayListOf(lines[0]))
        for (index in 1 until lines.size) {
            val previous = lines[index - 1].rect
            val line = lines[index].rect
            // Columns run right to left, rows top to bottom.
            val gap = if (vertical) previous.minX - line.maxX - 1 else line.minY - previous.maxY - 1
            if (gap.toDouble() > splitGap) {
                groups.add(arrayListOf(lines[index]))
            } else {
                groups[groups.size - 1].add(lines[index])
            }
        }
        if (groups.size < 2) return listOf(location)
        val margin = swiftRounded(0.6 * size).toInt()
        return groups.mapNotNull { group ->
            val glyphs = group.flatMap { it.glyphIDs }
            val textRect = analysis.bounds(glyphs) ?: return@mapNotNull null
            val bounds = textRect.expanded(margin).clipped(analysis.width, analysis.height) ?: return@mapNotNull null
            val clipped = MangaPixelRect(
                minX = max(bounds.minX, region.bounds.minX),
                minY = max(bounds.minY, region.bounds.minY),
                maxX = min(bounds.maxX, region.bounds.maxX),
                maxY = min(bounds.maxY, region.bounds.maxY)
            )
            // Its own furigana: small blobs of the area beside its lines.
            val reach = textRect.expanded(swiftRounded(1.2 * size).toInt())
            val furigana = location.layout.furiganaIDs.filter { id ->
                val blob = analysis.inkBlobs[id]
                reach.contains(blob.centerX.toInt(), blob.centerY.toInt())
            }
            val ids = (glyphs.toSet() + furigana).sorted()
            val centers = group.map { if (vertical) it.rect.centerX else it.rect.centerY }
            val layout = location.layout.copy(
                lineCenters = location.layout.lineCenters.filter { center ->
                    centers.any { abs(it - center) <= 1.0 * size }
                },
                furiganaIDs = furigana.toSet()
            )
            MangaTextLocation(
                source = MangaTextSource.ENCLOSED,
                bounds = clipped,
                textBounds = textRect,
                layout = layout,
                inkIDs = ids,
                region = cropRegion(region, clipped, ids),
                isInverted = location.isInverted
            )
        }
    }

    /** The sub-balloon a tap at (x, y) belongs to: the one whose area holds it, else the nearest text. */
    fun subBlock(analysis: MangaPageAnalysis, location: MangaTextLocation, x: Int, y: Int): MangaTextLocation {
        val parts = subBlocks(analysis, location)
        if (parts.size < 2) return location
        parts.firstOrNull { it.bounds.contains(x, y) }?.let { return it }
        fun distance(rect: MangaPixelRect): Int =
            max(0, max(rect.minX - x, x - rect.maxX)) + max(0, max(rect.minY - y, y - rect.maxY))
        return parts.minWithOrNull(compareBy { distance(it.textBounds) }) ?: location
    }

    /** The part of an enclosed area inside `rect`, keeping only `inkIDs`. */
    private fun cropRegion(region: MangaEnclosedRegion, rect: MangaPixelRect, inkIDs: List<Int>): MangaEnclosedRegion {
        val width = rect.width
        val enclosed = BooleanArray(width * rect.height)
        for (py in 0 until rect.height) {
            for (px in 0 until width) {
                val sx = rect.minX + px - region.bounds.minX
                val sy = rect.minY + py - region.bounds.minY
                if (sx >= 0 && sy >= 0 && sx < region.bounds.width && sy < region.bounds.height) {
                    enclosed[py * width + px] = region.enclosed[sy * region.bounds.width + sx]
                }
            }
        }
        return MangaEnclosedRegion(
            label = region.label,
            bounds = rect,
            enclosed = enclosed,
            whiteArea = region.whiteArea,
            enclosedArea = region.enclosedArea,
            nestedWhite = region.nestedWhite,
            inkArea = region.inkArea,
            inkIDs = inkIDs
        )
    }

    /** The ink inside a rectangle the reader dragged. */
    fun manualSelection(
        analysis: MangaPageAnalysis,
        rect: MangaPixelRect,
        isInverted: Boolean = false,
        detectsFurigana: Boolean = true,
        allowsVertical: Boolean = true
    ): MangaTextLocation? {
        val clipped = rect.clipped(analysis.width, analysis.height) ?: return null
        if (clipped.width < 4 || clipped.height < 4) return null
        val pageWidth = analysis.width.toDouble()
        val ids = ArrayList<Int>()
        for (index in 1 until analysis.inkBlobs.size) {
            val blob = analysis.inkBlobs[index]
            if (blob.area < 2 || !(blob.dimension <= 0.35 * pageWidth) ||
                !clipped.contains(blob.centerX.toInt(), blob.centerY.toInt())
            ) continue
            ids.add(index)
        }
        if (ids.isEmpty()) return null
        val layout = analyzeGlyphs(analysis, ids, detectsFurigana, allowsVertical)
        val glyphs = ids.filter { it !in layout.furiganaIDs }
        return MangaTextLocation(
            source = MangaTextSource.MANUAL,
            bounds = clipped,
            textBounds = analysis.bounds(glyphs) ?: clipped,
            layout = layout,
            inkIDs = ids,
            region = null,
            isInverted = isInverted
        )
    }

    /** Every balloon and caption box on the page that holds ink, in label order. */
    fun enclosedRegions(
        analysis: MangaPageAnalysis,
        detectsFurigana: Boolean = true,
        allowsVertical: Boolean = true
    ): List<MangaTextLocation> {
        val found = ArrayList<MangaTextLocation>()
        for (index in 1 until analysis.whiteBlobs.size) {
            val verdict = balloonVerdict(analysis, index)
            if (verdict !is BalloonVerdict.Accepted) continue
            found.addAll(
                subBlocks(
                    analysis,
                    makeEnclosedLocation(
                        analysis, verdict.region, isInverted = false,
                        detectsFurigana = detectsFurigana, allowsVertical = allowsVertical
                    )
                )
            )
        }
        return found
    }

    sealed class BalloonVerdict {
        data class Accepted(val region: MangaEnclosedRegion) : BalloonVerdict()
        data class Rejected(val reason: String) : BalloonVerdict()
    }

    /** Whether a white area is a balloon or caption box with text in it. */
    fun balloonVerdict(analysis: MangaPageAnalysis, label: Int): BalloonVerdict {
        val blob = analysis.whiteBlobs[label]
        val pageArea = (analysis.pageWidth * analysis.pageHeight).toDouble()
        if (blob.touchesBorder) return BalloonVerdict.Rejected("白底连到页边")
        if (blob.area.toDouble() < MangaTextRules.MINIMUM_BALLOON_AREA * analysis.scale * analysis.scale) {
            return BalloonVerdict.Rejected("白底太小")
        }
        if (blob.area.toDouble() > MangaTextRules.MAXIMUM_BALLOON_PAGE_SHARE * pageArea) {
            return BalloonVerdict.Rejected("白底太大")
        }
        val region = buildRegion(analysis, label)
        return validateRegion(analysis, region, blob.area)
    }

    private fun validateRegion(
        analysis: MangaPageAnalysis,
        region: MangaEnclosedRegion,
        blobArea: Int
    ): BalloonVerdict {
        val pageArea = (analysis.pageWidth * analysis.pageHeight).toDouble()
        if (blobArea.toDouble() < MangaTextRules.MINIMUM_BALLOON_AREA * analysis.scale * analysis.scale) {
            return BalloonVerdict.Rejected("白底太小")
        }
        if (blobArea.toDouble() > MangaTextRules.MAXIMUM_BALLOON_PAGE_SHARE * pageArea) {
            return BalloonVerdict.Rejected("白底太大")
        }
        val largest = region.inkIDs.maxOfOrNull {
            (analysis.inkBlobs[it].width * analysis.inkBlobs[it].height).toDouble()
        } ?: 0.0
        if (region.nestedShare > MangaTextRules.MAXIMUM_NESTED_WHITE_SHARE ||
            largest / max(region.bounds.area, 1).toDouble() > MangaTextRules.MAXIMUM_LARGEST_INK_SHARE
        ) {
            return BalloonVerdict.Rejected("白底里还套着别的图形，是背景")
        }
        if (region.inkRatio < MangaTextRules.MINIMUM_INK_RATIO) {
            return BalloonVerdict.Rejected("白底里没有墨迹")
        }
        val solidity = (region.whiteArea + region.enclosedArea).toDouble() / max(region.bounds.area, 1).toDouble()
        if (solidity < MangaTextRules.MINIMUM_BALLOON_SOLIDITY ||
            (blobArea.toDouble() > MangaTextRules.LARGE_BALLOON_PAGE_SHARE * pageArea &&
                solidity < MangaTextRules.MINIMUM_LARGE_BALLOON_SOLIDITY)
        ) {
            return BalloonVerdict.Rejected("白底形状过于不规则，是背景")
        }
        val sized = region.inkIDs.map { analysis.inkBlobs[it] }.filter { it.area >= 4 }
        if (sized.isEmpty()) {
            return BalloonVerdict.Rejected("白底里没有成块文字")
        }
        if (sized.size == 1) {
            val only = sized[0]
            val minSingle = max(MangaTextRules.MINIMUM_SINGLE_GLYPH_SIZE * analysis.scale, 10.0)
            val isSolidDot = only.fill >= 0.85 && only.aspect <= 1.5
            if (only.dimension < minSingle || only.aspect > 5.5 || isSolidDot) {
                return BalloonVerdict.Rejected("白底里没有成块文字")
            }
        }
        val dimensions = sized.map { it.dimension }.sortedDescending()
        val glyphSize = dimensions[min(dimensions.size - 1, dimensions.size / 6)]
        if (glyphSize < max(MangaTextRules.MINIMUM_BALLOON_GLYPH_SIZE * analysis.scale, 6.0)) {
            return BalloonVerdict.Rejected("白底里墨迹太细小，是背景")
        }
        val normalCount = sized.count { it.aspect <= 5.5 }
        val longLineCount = sized.count { it.aspect > 6.5 }
        if (normalCount == 0 || longLineCount * 2 > sized.size) {
            return BalloonVerdict.Rejected("白底里主要是线条，是背景")
        }
        return BalloonVerdict.Accepted(region)
    }

    /**
     * Builds a locally contrast-stretched analysis window when a tap lands on a
     * coloured or shaded caption box (brighter than dark black, darker than page white)
     * that holds crisp dark lettering (e.g. orange/yellow narration boxes in colour comics).
     */
    fun coloredBoxAnalysis(
        image: MangaGrayImage,
        x: Int,
        y: Int,
        whiteThreshold: Int
    ): MangaLocalAnalysis? {
        if (x < 0 || y < 0 || x >= image.width || y >= image.height) return null
        val scale = image.width.toDouble() / MangaTextRules.REFERENCE_WIDTH
        val tapHalf = max(swiftRounded(MangaTextRules.TAP_WINDOW_HALF * scale).toInt(), 6)
        val tapRect = MangaPixelRect(minX = x - tapHalf, minY = y - tapHalf, maxX = x + tapHalf, maxY = y + tapHalf)
        val clippedTap = tapRect.clipped(image.width, image.height) ?: return null
        val tapHist = IntArray(256)
        var tapCount = 0
        for (oy in clippedTap.minY..clippedTap.maxY) {
            val row = oy * image.width
            for (ox in clippedTap.minX..clippedTap.maxX) {
                tapHist[image[row + ox]] += 1
                tapCount += 1
            }
        }
        if (tapCount <= 0) return null
        val coreP85 = percentile(tapHist, tapCount, 0.85)
        if (coreP85 < MangaTextRules.DARK_MEAN || coreP85 >= whiteThreshold) return null

        val sampleHalf = max(swiftRounded(MangaTextRules.COLORED_BOX_SAMPLE_HALF * scale).toInt(), 36)
        val sampleRect = MangaPixelRect(
            minX = x - sampleHalf, minY = y - sampleHalf, maxX = x + sampleHalf, maxY = y + sampleHalf
        )
        val clippedSample = sampleRect.clipped(image.width, image.height) ?: return null
        val sampleHist = IntArray(256)
        var sampleCount = 0
        for (oy in clippedSample.minY..clippedSample.maxY) {
            val row = oy * image.width
            for (ox in clippedSample.minX..clippedSample.maxX) {
                sampleHist[image[row + ox]] += 1
                sampleCount += 1
            }
        }
        if (sampleCount <= 0) return null
        val boxInk = percentile(sampleHist, sampleCount, 0.08)
        val boxBg = min(coreP85, percentile(sampleHist, sampleCount, 0.85))
        if (boxBg - boxInk < MangaTextRules.COLORED_BOX_MIN_CONTRAST) return null

        val half = max(swiftRounded(MangaTextRules.COLORED_BOX_WINDOW_HALF * scale).toInt(), 100)
        val wx0 = max(x - half, 0)
        val wy0 = max(y - half, 0)
        val wx1 = min(x + half, image.width - 1)
        val wy1 = min(y + half, image.height - 1)
        val w = wx1 - wx0 + 1
        val h = wy1 - wy0 + 1
        if (w < 24 || h < 24) return null

        val low = max(0, boxInk - 8)
        val high = min(255, max(low + 50, boxBg - 8))
        val span = (high - low).toDouble()
        val stretched = MangaGrayImage(width = w, height = h, fill = 255)
        for (ly in 0 until h) {
            val srcRow = (wy0 + ly) * image.width + wx0
            val dstRow = ly * w
            for (lx in 0 until w) {
                val v = image[srcRow + lx]
                stretched.pixels[dstRow + lx] = when {
                    v >= high -> 255.toByte()
                    v <= low -> 0.toByte()
                    else -> swiftRounded(((v - low).toDouble() / span) * 255.0).toInt().toByte()
                }
            }
        }
        return MangaLocalAnalysis(
            analysis = MangaPageAnalysis(stretched, pageWidth = image.width, pageHeight = image.height),
            offsetX = wx0,
            offsetY = wy0,
            tapX = x - wx0,
            tapY = y - wy0
        )
    }

    /**
     * A dragged rectangle over a coloured or shaded box (2.2.3, as iOS): the
     * rectangle and a small margin locally stretched to white paper and dark
     * ink. Its own colour is its commonest shade, its ink the darkest 2 per
     * cent. Null when its background is already page white or there is too
     * little contrast. `tapX`/`tapY` is the rectangle's centre.
     */
    fun manualLocalAnalysis(image: MangaGrayImage, rect: MangaPixelRect, whiteThreshold: Int): MangaLocalAnalysis? {
        val clipped = rect.clipped(image.width, image.height) ?: return null
        if (clipped.width < 8 || clipped.height < 8) return null
        val histogram = IntArray(256)
        var count = 0
        for (py in clipped.minY..clipped.maxY) {
            val row = py * image.width
            for (px in clipped.minX..clipped.maxX) {
                histogram[image[row + px]] += 1
                count += 1
            }
        }
        val bins = IntArray(32)
        for (value in 0 until 256) bins[value / 8] += histogram[value]
        var modal = 0
        for (bin in 1 until 32) if (bins[bin] > bins[modal]) modal = bin
        var weighted = 0
        for (value in modal * 8 until modal * 8 + 8) weighted += value * histogram[value]
        val background = if (bins[modal] == 0) 255 else weighted / bins[modal]
        val ink = percentile(histogram, count, 0.02)
        if (background >= whiteThreshold || background < MangaTextRules.DARK_MEAN ||
            background - ink < MangaTextRules.COLORED_BOX_MIN_CONTRAST
        ) return null
        val scale = image.width.toDouble() / MangaTextRules.REFERENCE_WIDTH
        val margin = max(swiftRounded(8 * scale).toInt(), 4)
        val window = clipped.expanded(margin).clipped(image.width, image.height) ?: return null
        val low = max(0, ink - 8)
        val high = min(255, max(low + 50, background - 8))
        val span = (high - low).toDouble()
        val stretched = MangaGrayImage(window.width, window.height, fill = 255)
        for (ly in 0 until window.height) {
            val sourceRow = (window.minY + ly) * image.width + window.minX
            val targetRow = ly * window.width
            for (lx in 0 until window.width) {
                val value = image[sourceRow + lx]
                stretched[targetRow + lx] = when {
                    value >= high -> 255
                    value <= low -> 0
                    else -> swiftRounded(((value - low).toDouble() / span) * 255.0).toInt()
                }
            }
        }
        return MangaLocalAnalysis(
            analysis = MangaPageAnalysis(stretched, pageWidth = image.width, pageHeight = image.height),
            offsetX = window.minX,
            offsetY = window.minY,
            tapX = clipped.centerX.toInt() - window.minX,
            tapY = clipped.centerY.toInt() - window.minY
        )
    }

    /** A dragged rectangle read on a locally stretched copy, with where that copy sits on the page. */
    class ManualTarget(
        val location: MangaTextLocation,
        val analysis: MangaPageAnalysis,
        val offsetX: Int,
        val offsetY: Int
    )

    /**
     * The ink inside a dragged rectangle on a page that is not dark there:
     * over a coloured caption read on a locally stretched copy, otherwise on
     * the page itself (2.2.3, as iOS).
     */
    fun manualTarget(
        analysis: MangaPageAnalysis,
        rect: MangaPixelRect,
        detectsFurigana: Boolean = true,
        allowsVertical: Boolean = true
    ): ManualTarget? {
        val local = manualLocalAnalysis(analysis.image, rect, analysis.whiteThreshold)
        if (local != null) {
            val location = manualSelection(
                local.analysis,
                MangaPixelRect(
                    minX = rect.minX - local.offsetX,
                    minY = rect.minY - local.offsetY,
                    maxX = rect.maxX - local.offsetX,
                    maxY = rect.maxY - local.offsetY
                ),
                detectsFurigana = detectsFurigana,
                allowsVertical = allowsVertical
            )
            if (location != null) return ManualTarget(location, local.analysis, local.offsetX, local.offsetY)
        }
        val location = manualSelection(
            analysis, rect, detectsFurigana = detectsFurigana, allowsVertical = allowsVertical
        ) ?: return null
        return ManualTarget(location, analysis, 0, 0)
    }

    /**
     * About how many characters a block's lines hold (2.2.3, as iOS): vertical
     * and CJK lines one per glyph along the line, Latin lines one per three
     * quarters of their height across.
     */
    fun expectedCharacters(lines: List<MangaTextLine>, layout: MangaGlyphLayout, latin: Boolean): Int {
        var total = 0.0
        for (line in lines) {
            val rect = line.rect
            total += if (latin) {
                max(1.0, rect.width.toDouble() / max(0.75 * rect.height.toDouble(), 1.0))
            } else {
                val along = if (layout.isVertical) rect.height else rect.width
                max(1.0, along.toDouble() / max(layout.glyphSize, 1.0))
            }
        }
        return swiftRounded(total).toInt()
    }

    /**
     * What a long press selects and a handle snaps to (2.2.3 §7, as iOS), in
     * reading order: words for Latin text in rows, lines (columns for
     * vertical text) otherwise. Character-level pieces are not offered.
     */
    fun selectionSegments(
        analysis: MangaPageAnalysis,
        location: MangaTextLocation,
        latin: Boolean
    ): List<MangaTextLine> {
        val lines = textLines(analysis, location)
        if (!latin || location.layout.isVertical) return lines
        val segments = ArrayList<MangaTextLine>()
        for (line in lines) {
            val blobs = line.glyphIDs
                .map { it to analysis.inkBlobs[it] }
                .sortedWith(compareBy<Pair<Int, MangaBlob>>({ it.second.minX }, { it.first }))
            val heights = blobs.map { it.second.height }.sorted()
            if (heights.isEmpty()) continue
            val letterHeight = heights[heights.size / 2].toDouble()
            val gap = MangaTextRules.SELECTION_WORD_GAP * letterHeight
            var word = ArrayList<Int>()
            var right = Int.MIN_VALUE
            for ((id, blob) in blobs) {
                if (word.isNotEmpty() && (blob.minX - right - 1).toDouble() > gap) {
                    analysis.bounds(word)?.let { segments += MangaTextLine(it, word.sorted()) }
                    word = ArrayList()
                    right = Int.MIN_VALUE
                }
                word += id
                right = max(right, blob.maxX)
            }
            analysis.bounds(word)?.let { segments += MangaTextLine(it, word.sorted()) }
        }
        return segments
    }

    /**
     * The segment under a point: one whose box holds it, else the nearest
     * within [reach] pixels; null when none is that close.
     */
    fun segmentIndex(segments: List<MangaTextLine>, x: Int, y: Int, reach: Double): Int? {
        var best: Int? = null
        var bestDistance = Double.POSITIVE_INFINITY
        for ((index, segment) in segments.withIndex()) {
            val rect = segment.rect
            val dx = max(0, max(rect.minX - x, x - rect.maxX)).toDouble()
            val dy = max(0, max(rect.minY - y, y - rect.maxY)).toDouble()
            val distance = sqrt(dx * dx + dy * dy)
            if (distance < bestDistance) {
                bestDistance = distance
                best = index
            }
        }
        return if (bestDistance <= reach) best else null
    }

    /**
     * The lines of a located block in reading order (2.2.3, as iOS): columns
     * right to left for vertical text, rows top to bottom for horizontal.
     * A glyph within a glyph size of the nearest line centre belongs to that
     * line. One further off joins it only when it is at most two glyph sizes
     * from the centre and lies along the line within the span of its near
     * glyphs, half a glyph size either way: a mark set beside a column (a
     * vertical ！？) belongs to it (2.5.0), while a stray speck further off
     * or past the line's ends is left out and does not stretch the line's
     * box (2.5.0 review).
     */
    fun textLines(analysis: MangaPageAnalysis, location: MangaTextLocation): List<MangaTextLine> {
        val layout = location.layout
        val glyphs = location.glyphIDs.filter { analysis.inkBlobs[it].area >= 2 }
        if (glyphs.isEmpty()) return emptyList()
        val centers = if (layout.isVertical) layout.lineCenters.sortedDescending() else layout.lineCenters.sorted()
        if (centers.isEmpty()) {
            val rect = analysis.bounds(glyphs) ?: return emptyList()
            return listOf(MangaTextLine(rect, glyphs))
        }
        // Without a glyph size every glyph goes to its nearest line.
        val size = if (layout.glyphSize > 0) layout.glyphSize else Double.POSITIVE_INFINITY
        val members = List(centers.size) { ArrayList<Int>() }
        // Glyphs more than a glyph size off the nearest centre: (id, line, distance).
        val far = ArrayList<Triple<Int, Int, Double>>()
        for (id in glyphs) {
            val blob = analysis.inkBlobs[id]
            val position = if (layout.isVertical) blob.centerX else blob.centerY
            var best = 0
            var bestDistance = Double.POSITIVE_INFINITY
            for ((index, center) in centers.withIndex()) {
                val distance = abs(position - center)
                if (distance < bestDistance) {
                    bestDistance = distance
                    best = index
                }
            }
            if (bestDistance <= size) {
                members[best].add(id)
            } else {
                far.add(Triple(id, best, bestDistance))
            }
        }
        // The span of each line along its direction, from its near glyphs.
        val spans = members.map { ids ->
            val rect = analysis.bounds(ids) ?: return@map null
            if (layout.isVertical) Pair(rect.minY, rect.maxY) else Pair(rect.minX, rect.maxX)
        }
        for ((id, line, distance) in far) {
            if (distance > 2 * size) continue
            val span = spans[line] ?: continue
            val blob = analysis.inkBlobs[id]
            val low = (if (layout.isVertical) blob.minY else blob.minX).toDouble()
            val high = (if (layout.isVertical) blob.maxY else blob.maxX).toDouble()
            if (low >= span.first - 0.5 * size && high <= span.second + 0.5 * size) {
                members[line].add(id)
            }
        }
        return members.mapNotNull { ids ->
            val rect = analysis.bounds(ids) ?: return@mapNotNull null
            MangaTextLine(rect, ids.sorted())
        }
    }

    private fun percentile(histogram: IntArray, count: Int, fraction: Double): Int {
        val target = (count.toDouble() * fraction).toInt()
        var acc = 0
        for (value in 0 until 256) {
            acc += histogram[value]
            if (acc >= target) return value
        }
        return 255
    }

    /**
     * Tries to seal a small 1–6 px break in a balloon's outline locally around
     * a tap so slightly open balloons stay intact without affecting page scan.
     */
    fun closedBalloonRegion(
        analysis: MangaPageAnalysis,
        x: Int,
        y: Int,
        threshold: Int? = null
    ): MangaEnclosedRegion? {
        val whiteThreshold = threshold ?: analysis.whiteThreshold
        val half = max(analysis.scaled(MangaTextRules.CLOSE_WINDOW_HALF), 120)
        val wx0 = max(x - half, 0)
        val wy0 = max(y - half, 0)
        val wx1 = min(x + half, analysis.width - 1)
        val wy1 = min(y + half, analysis.height - 1)
        val w = wx1 - wx0 + 1
        val h = wy1 - wy0 + 1
        if (w < 12 || h < 12) return null

        val pageWidth = analysis.width
        val barrier = BooleanArray(w * h)
        for (ly in 0 until h) {
            val pageRow = (wy0 + ly) * pageWidth + wx0
            val localRow = ly * w
            for (lx in 0 until w) {
                barrier[localRow + lx] = analysis.image[pageRow + lx] < whiteThreshold
            }
        }

        val r1 = max(analysis.scaled(2.5), 2)
        val r2 = max(analysis.scaled(4.0), 3)
        val radii = if (r1 == r2) intArrayOf(r1) else intArrayOf(r1, r2)
        val tx = x - wx0
        val ty = y - wy0
        val search = max(analysis.scaled(MangaTextRules.TAP_WINDOW_HALF), 6)

        for (radius in radii) {
            // Separable box dilation of `barrier` by `radius` in O(w * h).
            val horiz = BooleanArray(w * h)
            val rowPrefix = IntArray(w + 1)
            for (ly in 0 until h) {
                val row = ly * w
                rowPrefix[0] = 0
                for (lx in 0 until w) {
                    rowPrefix[lx + 1] = rowPrefix[lx] + if (barrier[row + lx]) 1 else 0
                }
                for (lx in 0 until w) {
                    val a = max(0, lx - radius)
                    val b = min(w, lx + radius + 1)
                    horiz[row + lx] = rowPrefix[b] > rowPrefix[a]
                }
            }
            val closed = BooleanArray(w * h)
            val colPrefix = IntArray(h + 1)
            for (lx in 0 until w) {
                colPrefix[0] = 0
                for (ly in 0 until h) {
                    colPrefix[ly + 1] = colPrefix[ly] + if (horiz[ly * w + lx]) 1 else 0
                }
                for (ly in 0 until h) {
                    val a = max(0, ly - radius)
                    val b = min(h, ly + radius + 1)
                    closed[ly * w + lx] = colPrefix[b] > colPrefix[a]
                }
            }

            var seedX = -1
            var seedY = -1
            if (!closed[ty * w + tx]) {
                seedX = tx
                seedY = ty
            } else {
                var bestDist = Int.MAX_VALUE
                val sy0 = max(0, ty - search)
                val sy1 = min(h - 1, ty + search)
                val sx0 = max(0, tx - search)
                val sx1 = min(w - 1, tx + search)
                for (ly in sy0..sy1) {
                    val dy = ly - ty
                    for (lx in sx0..sx1) {
                        if (closed[ly * w + lx]) continue
                        val dx = lx - tx
                        val d2 = dx * dx + dy * dy
                        if (d2 < bestDist) {
                            bestDist = d2
                            seedX = lx
                            seedY = ly
                        }
                    }
                }
            }
            if (seedX < 0) continue

            // 4-connected flood inside `!closed`.
            val dist = IntArray(w * h) { -1 }
            var queue = IntArray(4096)
            var tail = 0
            fun enqueue(value: Int) {
                if (tail == queue.size) queue = queue.copyOf(queue.size * 2)
                queue[tail] = value
                tail += 1
            }
            val startIdx = seedY * w + seedX
            dist[startIdx] = 0
            enqueue(startIdx)
            var head = 0
            var touchesWindow = false
            while (head < tail) {
                val idx = queue[head]
                head += 1
                val lx = idx % w
                val ly = idx / w
                if (lx == 0 || ly == 0 || lx == w - 1 || ly == h - 1) {
                    touchesWindow = true
                    break
                }
                val n1 = idx - 1
                if (!closed[n1] && dist[n1] < 0) { dist[n1] = 0; enqueue(n1) }
                val n2 = idx + 1
                if (!closed[n2] && dist[n2] < 0) { dist[n2] = 0; enqueue(n2) }
                val n3 = idx - w
                if (!closed[n3] && dist[n3] < 0) { dist[n3] = 0; enqueue(n3) }
                val n4 = idx + w
                if (!closed[n4] && dist[n4] < 0) { dist[n4] = 0; enqueue(n4) }
            }
            if (touchesWindow || tail == 0) continue

            // Expand `core` up to `radius` steps strictly through original white pixels
            // so the original balloon wall is restored without ever jumping over ink strokes.
            head = 0
            while (head < tail) {
                val idx = queue[head]
                head += 1
                val d = dist[idx]
                if (d >= radius) continue
                val lx = idx % w
                val ly = idx / w
                val nextD = d + 1
                if (lx > 0) {
                    val n = idx - 1
                    if (dist[n] < 0 && !barrier[n]) { dist[n] = nextD; enqueue(n) }
                }
                if (lx < w - 1) {
                    val n = idx + 1
                    if (dist[n] < 0 && !barrier[n]) { dist[n] = nextD; enqueue(n) }
                }
                if (ly > 0) {
                    val n = idx - w
                    if (dist[n] < 0 && !barrier[n]) { dist[n] = nextD; enqueue(n) }
                }
                if (ly < h - 1) {
                    val n = idx + w
                    if (dist[n] < 0 && !barrier[n]) { dist[n] = nextD; enqueue(n) }
                }
            }

            var minX = Int.MAX_VALUE
            var minY = Int.MAX_VALUE
            var maxX = -1
            var maxY = -1
            var whiteArea = 0
            for (i in 0 until tail) {
                val idx = queue[i]
                val px = wx0 + idx % w
                val py = wy0 + idx / w
                whiteArea += 1
                if (px < minX) minX = px
                if (px > maxX) maxX = px
                if (py < minY) minY = py
                if (py > maxY) maxY = py
            }
            if (whiteArea == 0 || minX == 0 || minY == 0 || maxX == analysis.width - 1 || maxY == analysis.height - 1) {
                continue
            }

            val rx0 = max(minX - 1, 0)
            val ry0 = max(minY - 1, 0)
            val rx1 = min(maxX + 1, analysis.width - 1)
            val ry1 = min(maxY + 1, analysis.height - 1)
            val region = buildRegionFromBounds(
                analysis, label = -1, whiteArea = whiteArea,
                x0 = rx0, y0 = ry0, x1 = rx1, y1 = ry1
            ) { px, py ->
                val lx = px - wx0
                val ly = py - wy0
                lx >= 0 && lx < w && ly >= 0 && ly < h && dist[ly * w + lx] >= 0
            }
            val verdict = validateRegion(analysis, region, whiteArea)
            if (verdict is BalloonVerdict.Accepted) {
                return verdict.region
            }
        }
        return null
    }

    /** The white area `label` and everything its outline encloses. */
    fun buildRegion(analysis: MangaPageAnalysis, label: Int): MangaEnclosedRegion {
        val blob = analysis.whiteBlobs[label]
        val x0 = max(blob.minX - 1, 0)
        val y0 = max(blob.minY - 1, 0)
        val x1 = min(blob.maxX + 1, analysis.width - 1)
        val y1 = min(blob.maxY + 1, analysis.height - 1)
        val pageWidth = analysis.width
        return buildRegionFromBounds(
            analysis, label = label, whiteArea = blob.area,
            x0 = x0, y0 = y0, x1 = x1, y1 = y1
        ) { px, py ->
            analysis.whiteLabels[py * pageWidth + px] == label
        }
    }

    private fun buildRegionFromBounds(
        analysis: MangaPageAnalysis,
        label: Int,
        whiteArea: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        isWhite: (Int, Int) -> Boolean
    ): MangaEnclosedRegion {
        val pageWidth = analysis.width
        val width = x1 - x0 + 1
        val height = y1 - y0 + 1
        // 0 enclosed, 1 the white area itself, 2 outside.
        val state = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (isWhite(x0 + x, y0 + y)) {
                    state[y * width + x] = 1
                }
            }
        }
        val stack = MangaIntStack(2 * (width + height))
        fun push(index: Int) {
            if (state[index] == 0) {
                state[index] = 2
                stack.push(index)
            }
        }
        for (x in 0 until width) {
            push(x)
            push((height - 1) * width + x)
        }
        for (y in 0 until height) {
            push(y * width)
            push(y * width + width - 1)
        }
        while (stack.size > 0) {
            val index = stack.pop()
            val x = index % width
            val y = index / width
            if (x > 0) push(index - 1)
            if (x < width - 1) push(index + 1)
            if (y > 0) push(index - width)
            if (y < height - 1) push(index + width)
        }
        val enclosed = BooleanArray(width * height)
        var enclosedArea = 0
        var nestedWhite = 0
        var inkArea = 0
        val ids = HashSet<Int>()
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (state[y * width + x] != 0) continue
                enclosed[y * width + x] = true
                enclosedArea += 1
                val pageIndex = (y0 + y) * pageWidth + x0 + x
                if (analysis.image[pageIndex] >= analysis.whiteThreshold) {
                    nestedWhite += 1
                }
                val id = analysis.inkLabels[pageIndex]
                if (id != 0) {
                    ids.add(id)
                    inkArea += 1
                }
            }
        }
        return MangaEnclosedRegion(
            label = label,
            bounds = MangaPixelRect(minX = x0, minY = y0, maxX = x1, maxY = y1),
            enclosed = enclosed,
            whiteArea = whiteArea,
            enclosedArea = enclosedArea,
            nestedWhite = nestedWhite,
            inkArea = inkArea,
            inkIDs = ids.sorted()
        )
    }

    /** Sorted values grouped where neighbours are more than `gap` apart. */
    fun clusterGroups(values: List<Double>, gap: Double): List<List<Double>> {
        val groups = ArrayList<List<Double>>()
        var current = ArrayList<Double>()
        for (value in values.sorted()) {
            if (current.isNotEmpty() && value - current[current.size - 1] > gap) {
                groups.add(current)
                current = ArrayList()
            }
            current.add(value)
        }
        if (current.isNotEmpty()) {
            groups.add(current)
        }
        return groups
    }

    /** Sorted values grouped where neighbours are more than `gap` apart; the group means. */
    fun clusterMeans(values: List<Double>, gap: Double): List<Double> =
        clusterGroups(values, gap).map { group ->
            var sum = 0.0
            for (value in group) sum += value
            sum / group.size.toDouble()
        }

    /**
     * The glyph size of a block's blobs (those of area 4 or more): the
     * dimension a sixth of the way down from the longest (2.2.0).
     * 2.9.0 (as iOS `glyphSize(of:)`): a line (aspect over
     * [MangaTextRules.GLYPH_LINE_ASPECT]) longer than
     * [MangaTextRules.GLYPH_LINE_LENGTH] times the glyphs' own size is left
     * out, as a two-em dash (あの――) or a rule is no glyph and made a
     * two-kana balloon's glyphs look half their size. The glyphs' own size is
     * the same sixth taken over the blobs that are not lines and at least
     * [MangaTextRules.GLYPH_SHAPE_FLOOR] of the longest of those (an
     * ellipsis's dots do not set it). When there are none, or their size is
     * under [MangaTextRules.GLYPH_BASE_FLOOR] of the longest blob (!! is two
     * strokes and two dots), every blob counts, as before; so does a block
     * with more than [MangaTextRules.GLYPH_LINE_MAXIMUM_COUNT] such lines
     * (hatching, not a dash), with one longer than
     * [MangaTextRules.GLYPH_LINE_MAXIMUM_LENGTH] times the glyphs' size, or
     * with one that does not run on from a glyph or dot of its line (centred
     * within [MangaTextRules.GLYPH_LINE_OFFSET] of the glyphs' size across, at
     * most that size away along: a panel or door edge beside a small balloon
     * is neither), and a block without one keeps its size.
     */
    fun glyphSize(blobs: List<MangaBlob>): Double {
        fun sixth(values: List<Double>): Double {
            val sorted = values.sortedDescending()
            return sorted[min(sorted.size - 1, sorted.size / 6)]
        }
        val all = blobs.map { it.dimension }
        val shapes = blobs.filter { it.aspect <= MangaTextRules.GLYPH_LINE_ASPECT }
        val longestShape = shapes.maxOfOrNull { it.dimension }
        val longest = all.maxOrNull()
        if (longestShape == null || longest == null) return sixth(all)
        val base = sixth(
            shapes.filter { it.dimension >= MangaTextRules.GLYPH_SHAPE_FLOOR * longestShape }.map { it.dimension }
        )
        if (base < MangaTextRules.GLYPH_BASE_FLOOR * longest) return sixth(all)
        fun isLine(blob: MangaBlob): Boolean =
            blob.aspect > MangaTextRules.GLYPH_LINE_ASPECT && blob.dimension > MangaTextRules.GLYPH_LINE_LENGTH * base
        val lines = blobs.filter { isLine(it) }
        val others = blobs.filter { !isLine(it) }
        // A dash runs on from a glyph or a dot of its own line: centred on it
        // across, at most a glyph from it along.
        fun continuesText(line: MangaBlob): Boolean {
            val vertical = line.height >= line.width
            return others.any { blob ->
                val gap = blob.gaps(line)
                if (vertical) {
                    abs(blob.centerX - line.centerX) <= MangaTextRules.GLYPH_LINE_OFFSET * base &&
                        gap.second.toDouble() <= base
                } else {
                    abs(blob.centerY - line.centerY) <= MangaTextRules.GLYPH_LINE_OFFSET * base &&
                        gap.first.toDouble() <= base
                }
            }
        }
        if (lines.isEmpty() || lines.size > MangaTextRules.GLYPH_LINE_MAXIMUM_COUNT ||
            !lines.all { it.dimension <= MangaTextRules.GLYPH_LINE_MAXIMUM_LENGTH * base && continuesText(it) }
        ) {
            return sixth(all)
        }
        return sixth(others.map { it.dimension })
    }

    /**
     * Whether a block is a white balloon holding one short line of text
     * (2.9.0, as iOS `isShortBalloon`), where a reading of one letter and
     * marks (あ…, え！？) is believed ([MangaTextPolicy.isShortUtterance]):
     * found as a closed balloon (source enclosed, not on the inverted page,
     * not page free text), with a glyph size, one line by [textLines], that
     * line at most [MangaTextRules.SHORT_BALLOON_ACROSS] glyphs across and
     * [MangaTextRules.SHORT_BALLOON_ALONG] along. A face or a drawing a white
     * area holds is seldom one glyph-wide line.
     */
    fun isShortBalloon(analysis: MangaPageAnalysis, location: MangaTextLocation): Boolean {
        if (location.source != MangaTextSource.ENCLOSED || location.isInverted || location.foundOnPage ||
            location.layout.glyphSize < 1
        ) {
            return false
        }
        val lines = textLines(analysis, location)
        val line = lines.singleOrNull() ?: return false
        val size = location.layout.glyphSize
        val vertical = location.layout.isVertical
        val across = (if (vertical) line.rect.width else line.rect.height).toDouble()
        val along = (if (vertical) line.rect.height else line.rect.width).toDouble()
        return across <= MangaTextRules.SHORT_BALLOON_ACROSS * size && along <= MangaTextRules.SHORT_BALLOON_ALONG * size
    }

    /**
     * Glyph size, writing direction, and which blobs are furigana: small blobs
     * just outside a column (to its right) or a row (above it), while small
     * parts of real glyphs stay inside it.
     */
    fun analyzeGlyphs(
        analysis: MangaPageAnalysis,
        ids: List<Int>,
        detectsFurigana: Boolean,
        allowsVertical: Boolean = true,
        forcesVertical: Boolean = false
    ): MangaGlyphLayout {
        val all = ids.map { Pair(it, analysis.inkBlobs[it]) }
        val sized = all.filter { it.second.area >= 4 }
        if (sized.isEmpty()) return MangaGlyphLayout()
        val size = glyphSize(sized.map { it.second })
        val large = sized.filter { it.second.dimension >= 0.7 * size }
        val colGroups = clusterGroups(large.map { it.second.centerX }, gap = 0.6 * size)
        val rowGroups = clusterGroups(large.map { it.second.centerY }, gap = 0.6 * size)
        var columns = colGroups.map { group ->
            var sum = 0.0; for (v in group) sum += v; sum / group.size.toDouble()
        }
        var rows = rowGroups.map { group ->
            var sum = 0.0; for (v in group) sum += v; sum / group.size.toDouble()
        }
        val maxColSpread = colGroups.maxOfOrNull { (it.lastOrNull() ?: 0.0) - (it.firstOrNull() ?: 0.0) } ?: 0.0
        val maxRowSpread = rowGroups.maxOfOrNull { (it.lastOrNull() ?: 0.0) - (it.firstOrNull() ?: 0.0) } ?: 0.0
        val isVertical: Boolean = if (!allowsVertical) {
            false
        } else if (forcesVertical || large.size <= 1) {
            // 2.7.0 (as iOS): a scanned PDF page already judged vertical as a
            // whole (PdfVerticalColumnReader) takes its columns and furigana
            // by the rules below without judging the direction again.
            true
        } else {
            val minX = large.minOf { it.second.minX }
            val maxX = large.maxOf { it.second.maxX }
            val minY = large.minOf { it.second.minY }
            val maxY = large.maxOf { it.second.maxY }
            val boxW = max(maxX - minX + 1, 1).toDouble()
            val boxH = max(maxY - minY + 1, 1).toDouble()
            val colsClean = maxColSpread <= 1.35 * size
            val rowsClean = maxRowSpread <= 1.35 * size
            if (rowsClean && !colsClean && rowGroups.size >= 2 && boxW >= boxH * 0.85) {
                false
            } else if (colsClean && !rowsClean && colGroups.size >= 2 && boxH >= boxW * 0.85) {
                true
            } else {
                var horizontalScore = 0
                var verticalScore = 0
                for (i in large.indices) {
                    val a = large[i].second
                    var hasH = false
                    var hasV = false
                    for (j in large.indices) {
                        if (i == j) continue
                        val b = large[j].second
                        val (dx, dy) = a.gaps(b)
                        val centerDX = abs(a.centerX - b.centerX)
                        val centerDY = abs(a.centerY - b.centerY)
                        if (!hasH && centerDY <= 0.45 * size && centerDX >= 0.75 * size && dx.toDouble() <= 0.65 * size) {
                            hasH = true
                        }
                        if (!hasV && centerDX <= 0.45 * size && centerDY >= 0.75 * size && dy.toDouble() <= 0.65 * size) {
                            hasV = true
                        }
                        if (hasH && hasV) break
                    }
                    if (hasH) horizontalScore += 1
                    if (hasV) verticalScore += 1
                }
                when {
                    horizontalScore >= 2 && horizontalScore * 4 > verticalScore * 5 -> false
                    verticalScore >= 2 && verticalScore * 4 > horizontalScore * 5 -> true
                    boxH >= boxW * 1.4 && large.size >= 4 -> true
                    boxW >= boxH * 1.4 && large.size >= 4 -> false
                    else -> columns.size <= rows.size
                }
            }
        }
        if (isVertical) {
            if (maxColSpread > 1.35 * size) {
                val fullGlyphXs = large
                    .filter { it.second.width.toDouble() >= 0.45 * size }
                    .map { it.second.centerX }
                val refined = clusterMeans(if (fullGlyphXs.isEmpty()) large.map { it.second.centerX } else fullGlyphXs, gap = 0.42 * size)
                if (refined.size > columns.size) {
                    columns = refined
                }
            }
        } else {
            if (maxRowSpread > 1.35 * size) {
                val fullGlyphYs = large
                    .filter { it.second.height.toDouble() >= 0.45 * size }
                    .map { it.second.centerY }
                val refined = clusterMeans(if (fullGlyphYs.isEmpty()) large.map { it.second.centerY } else fullGlyphYs, gap = 0.42 * size)
                if (refined.size > rows.size) {
                    rows = refined
                }
            }
        }
        val lineCenters = if (isVertical) columns else rows
        if (!detectsFurigana) {
            return MangaGlyphLayout(glyphSize = size, isVertical = isVertical, lineCenters = lineCenters)
        }
        val furigana = LinkedHashSet<Int>()
        for ((id, blob) in all) {
            if (!(blob.dimension < 0.7 * size)) continue
            if (isVertical) {
                val center = blob.centerX
                if (columns.any { abs(center - it) <= 0.56 * size }) continue
                if (columns.any { center - it > 0.56 * size && center - it <= 1.1 * size }) {
                    furigana.add(id)
                }
            } else {
                val center = blob.centerY
                if (rows.any { abs(center - it) <= 0.56 * size }) continue
                if (rows.any { it - center > 0.56 * size && it - center <= 1.1 * size }) {
                    furigana.add(id)
                }
            }
        }
        return MangaGlyphLayout(
            glyphSize = size,
            isVertical = isVertical,
            lineCenters = lineCenters,
            furiganaIDs = furigana
        )
    }

    /** Which way a free-text cluster may also join across a wide gap (Swift `WideAxis`). */
    private enum class WideAxis { NONE, HORIZONTAL, VERTICAL, BOTH }

    /**
     * Text with no balloon around it: start from the glyph-sized blobs under
     * the finger and keep adding neighbours of similar size. Outlines, long
     * lines and screentone dots stay out. Returns the ids sorted.
     *
     * 2.2.3, as iOS: two passes. The first joins only close neighbours, a gap
     * of up to 0.8 glyph across or along a line; the second, once the
     * cluster's direction is known, also joins up to 1.5 glyphs along the
     * line (a full-width space) but still only 0.8 across it. When the glyphs
     * under the finger sit on plain paper, a neighbour must sit on paper too,
     * and a run of drawn or coloured background between two glyphs is a
     * barrier. Horizontal-only text (English) is measured by its height.
     */
    fun freeTextCluster(analysis: MangaPageAnalysis, x: Int, y: Int, allowsVertical: Boolean = true): List<Int> {
        val tapX = x
        val tapY = y
        val pageWidth = analysis.pageWidth.toDouble()
        val pageHeight = analysis.pageHeight.toDouble()
        val seedRadius = (0.045 * pageWidth).toInt()
        val reach = (0.45 * pageWidth).toInt()
        val maxClusterWidth = swiftRounded(MangaTextRules.FREE_TEXT_MAX_WIDTH_SHARE * pageWidth).toInt()
        val maxClusterHeight = swiftRounded(MangaTextRules.FREE_TEXT_MAX_HEIGHT_SHARE * pageHeight).toInt()
        val maxClusterArea = MangaTextRules.FREE_TEXT_MAX_AREA_SHARE * pageWidth * pageHeight
        val near = ArrayList<Pair<Int, MangaBlob>>()
        for (index in 1 until analysis.inkBlobs.size) {
            val blob = analysis.inkBlobs[index]
            if (blob.area < 4 || blob.dimension > 0.2 * pageWidth) continue
            if (blob.maxX < tapX - reach || blob.minX > tapX + reach ||
                blob.maxY < tapY - reach || blob.minY > tapY + reach
            ) continue
            near.add(Pair(index, blob))
        }

        fun glyphLike(blob: MangaBlob): Boolean =
            blob.fill >= 0.1 && blob.aspect <= 6 &&
                !(blob.fill >= 0.88 && blob.aspect <= 2.5 &&
                    min(blob.width, blob.height).toDouble() >= 0.007 * pageWidth)

        fun extent(blob: MangaBlob): Double = if (allowsVertical) blob.dimension else blob.height.toDouble()

        fun distance(blob: MangaBlob): Int =
            max(0, max(max(blob.minX - tapX, tapX - blob.maxX), max(blob.minY - tapY, tapY - blob.maxY)))

        var seeds: List<Pair<Int, MangaBlob>> = near.filter {
            glyphLike(it.second) && distance(it.second) <= max((0.012 * pageWidth).toInt(), 6)
        }
        if (seeds.isEmpty()) {
            seeds = near.filter { glyphLike(it.second) && distance(it.second) <= seedRadius }
                .sortedWith(compareBy<Pair<Int, MangaBlob>>({ distance(it.second) }, { it.first }))
                .take(3)
        }
        if (seeds.isEmpty()) return emptyList()
        val size = seeds.maxOf { extent(it.second) }
        if (!(size >= 6)) return emptyList()

        val ringCache = HashMap<Int, Double>()
        fun paperAround(id: Int, blob: MangaBlob): Double {
            ringCache[id]?.let { return it }
            val r = max(2, (0.2 * size).toInt())
            val x0 = max(blob.minX - r, 0)
            val x1 = min(blob.maxX + r, analysis.width - 1)
            val y0 = max(blob.minY - r, 0)
            val y1 = min(blob.maxY + r, analysis.height - 1)
            var paper = 0
            var total = 0
            for (py in y0..y1) {
                val row = py * analysis.width
                for (px in x0..x1) {
                    if (px >= blob.minX && px <= blob.maxX && py >= blob.minY && py <= blob.maxY) continue
                    val value = analysis.image[row + px]
                    if (value < analysis.inkThreshold) continue
                    total += 1
                    if (value >= analysis.whiteThreshold) paper += 1
                }
            }
            val share = if (total == 0) 1.0 else paper.toDouble() / total.toDouble()
            ringCache[id] = share
            return share
        }
        val onPaper = (seeds.maxOfOrNull { paperAround(it.first, it.second) } ?: 0.0) >=
            MangaTextRules.FREE_TEXT_PAPER_SEED_SHARE

        fun hasBarrierBetween(aID: Int, a: MangaBlob, bID: Int, b: MangaBlob): Boolean {
            val x0 = a.centerX
            val y0 = a.centerY
            val x1 = b.centerX
            val y1 = b.centerY
            val steps = max(swiftRounded(abs(x1 - x0)).toInt(), swiftRounded(abs(y1 - y0)).toInt())
            if (steps <= 1) return false
            val maxX = analysis.width - 1
            val maxY = analysis.height - 1
            val lineBarrierDim = max(2.2 * size, 0.08 * pageWidth)
            val backgroundRunLimit = max(3, (MangaTextRules.FREE_TEXT_BACKGROUND_RUN * size).toInt())
            var run = 0
            for (step in 1 until steps) {
                val t = step.toDouble() / steps.toDouble()
                val sx = min(max(swiftRounded(x0 + (x1 - x0) * t).toInt(), 0), maxX)
                val sy = min(max(swiftRounded(y0 + (y1 - y0) * t).toInt(), 0), maxY)
                val index = sy * analysis.width + sx
                val id = analysis.inkLabels[index]
                if (id == aID || id == bID) {
                    run = 0
                    continue
                }
                if (id != 0) {
                    val obstacle = analysis.inkBlobs[id]
                    if (obstacle.dimension > 0.2 * pageWidth) {
                        return true
                    }
                    if (obstacle.dimension > lineBarrierDim && !glyphLike(obstacle)) {
                        return true
                    }
                }
                if (!onPaper) continue
                if (analysis.image[index] >= analysis.whiteThreshold) {
                    run = 0
                    continue
                }
                if (id != 0) {
                    val obstacle = analysis.inkBlobs[id]
                    if (glyphLike(obstacle) && extent(obstacle) <= 1.7 * size) {
                        run = 0
                        continue
                    }
                }
                run += 1
                if (run >= backgroundRunLimit) {
                    return true
                }
            }
            return false
        }

        fun joins(aID: Int, a: MangaBlob, bID: Int, b: MangaBlob, wide: WideAxis): Boolean {
            val (dx, dy) = a.gaps(b)
            if (max(dx, dy).toDouble() <= 0.35 * size) return true
            if (max(dx, dy).toDouble() <= 0.5 * size) return !hasBarrierBetween(aID, a, bID, b)
            // Parts of a glyph (a radical, a dakuten) and punctuation join
            // only next to one; a wider gap is crossed by glyphs alone.
            val smallest = MangaTextRules.FREE_TEXT_SMALLEST_BRIDGE * size
            if (extent(a) < smallest || extent(b) < smallest) return false
            val close = MangaTextRules.FREE_TEXT_LINE_GAP
            val along = MangaTextRules.FREE_TEXT_WORD_GAP
            if (abs(a.centerX - b.centerX) <= 0.55 * size) {
                val limit = if (wide == WideAxis.VERTICAL || wide == WideAxis.BOTH) along else close
                if (dy.toDouble() <= limit * size && !hasBarrierBetween(aID, a, bID, b)) return true
            }
            if (abs(a.centerY - b.centerY) <= 0.55 * size) {
                val limit = if (wide == WideAxis.HORIZONTAL || wide == WideAxis.BOTH) along else close
                if (dx.toDouble() <= limit * size && !hasBarrierBetween(aID, a, bID, b)) return true
            }
            return false
        }

        val cluster = ArrayList(seeds.filter { extent(it.second) >= 0.2 * size })
        if (cluster.isEmpty()) return emptyList()
        var clusterMinX = cluster.minOf { it.second.minX }
        var clusterMinY = cluster.minOf { it.second.minY }
        var clusterMaxX = cluster.maxOf { it.second.maxX }
        var clusterMaxY = cluster.maxOf { it.second.maxY }
        val members = HashSet<Int>()
        for (member in cluster) members.add(member.first)
        val rest = ArrayList(
            near.filter { candidate ->
                glyphLike(candidate.second) && extent(candidate.second) >= 0.2 * size &&
                    extent(candidate.second) <= 1.7 * size && candidate.first !in members &&
                    (!onPaper || paperAround(candidate.first, candidate.second) >=
                        MangaTextRules.FREE_TEXT_PAPER_NEIGHBOUR_SHARE)
            }.sortedWith(compareBy<Pair<Int, MangaBlob>>({ distance(it.second) }, { it.first }))
        )

        fun grow(wide: WideAxis) {
            var changed = true
            var rounds = 0
            while (changed && rounds < 40) {
                changed = false
                rounds += 1
                var index = 0
                while (index < rest.size) {
                    val candidate = rest[index]
                    val candMinX = min(clusterMinX, candidate.second.minX)
                    val candMinY = min(clusterMinY, candidate.second.minY)
                    val candMaxX = max(clusterMaxX, candidate.second.maxX)
                    val candMaxY = max(clusterMaxY, candidate.second.maxY)
                    val candW = candMaxX - candMinX + 1
                    val candH = candMaxY - candMinY + 1
                    if (candW <= maxClusterWidth &&
                        candH <= maxClusterHeight &&
                        (candW * candH).toDouble() <= maxClusterArea &&
                        cluster.any { joins(it.first, it.second, candidate.first, candidate.second, wide) }
                    ) {
                        val joined = rest.removeAt(index)
                        cluster.add(joined)
                        members.add(joined.first)
                        clusterMinX = candMinX
                        clusterMinY = candMinY
                        clusterMaxX = candMaxX
                        clusterMaxY = candMaxY
                        changed = true
                    } else {
                        index += 1
                    }
                }
            }
        }
        grow(WideAxis.NONE)
        // The direction the first pass found decides which way a full-width
        // space may be crossed; one glyph alone does not tell.
        val large = cluster.filter { extent(it.second) >= 0.7 * size }
        val wide = when {
            !allowsVertical -> WideAxis.HORIZONTAL
            large.size >= 2 -> if (analyzeGlyphs(
                    analysis, cluster.map { it.first }, detectsFurigana = false, allowsVertical = true
                ).isVertical
            ) WideAxis.VERTICAL else WideAxis.HORIZONTAL
            else -> WideAxis.BOTH
        }
        grow(wide)
        if (cluster.isEmpty()) return emptyList()
        // Punctuation, long-vowel bars and dots that lie inside the block.
        val margin = (0.15 * size).toInt()
        val box = MangaPixelRect(
            minX = cluster.minOf { it.second.minX } - margin,
            minY = cluster.minOf { it.second.minY } - margin,
            maxX = cluster.maxOf { it.second.maxX } + margin,
            maxY = cluster.maxOf { it.second.maxY } + margin
        )
        // 2.2.3: only next to a member or to punctuation already taken (the
        // dots of an ellipsis), so the glyphs of another block that merely
        // fall inside the box stay out.
        val extras = ArrayList<Pair<Int, MangaBlob>>()
        val pending = ArrayList(
            near.filter { candidate ->
                box.contains(candidate.second.centerX.toInt(), candidate.second.centerY.toInt()) &&
                    extent(candidate.second) <= 1.0 * size && candidate.first !in members
            }
        )
        var added = true
        while (added) {
            added = false
            var index = 0
            while (index < pending.size) {
                val candidate = pending[index]
                val adjacent = (cluster + extras).any { member ->
                    val (dx, dy) = member.second.gaps(candidate.second)
                    max(dx, dy).toDouble() <= 0.5 * size
                }
                if (adjacent) {
                    extras.add(pending.removeAt(index))
                    added = true
                } else {
                    index += 1
                }
            }
        }
        // More than that is screentone, not punctuation.
        if (extras.size <= cluster.size * 4) {
            cluster.addAll(extras)
        }
        return cluster.map { it.first }.sorted()
    }

    // MARK: - Whole-page text detection (2.6.0), Swift `MangaTextLocator` extension

    /**
     * Every block of text on a white page by geometry alone (2.6.0): the
     * balloons and caption boxes ([enclosedRegions]), then the text with no
     * closed box round it that sits on paper ([pageFreeTextClusters]).
     */
    fun pageTextBlocks(
        analysis: MangaPageAnalysis,
        detectsFurigana: Boolean = true,
        allowsVertical: Boolean = true
    ): List<MangaTextLocation> {
        val blocks = ArrayList<MangaTextLocation>()
        val balloons = enclosedRegions(analysis, detectsFurigana, allowsVertical)
        // A balloon's ink is never free text outside it, even when the balloon is not kept.
        val claimed = HashSet<Int>()
        for (balloon in balloons) claimed.addAll(balloon.inkIDs)
        fun textLike(location: MangaTextLocation): Boolean {
            val likeness = textLikeness(analysis, location.glyphIDs, location.layout)
            return likeness.goodCells >= MangaTextRules.PAGE_FREE_TEXT_MINIMUM_CELLS &&
                likeness.foreignInk <= MangaTextRules.PAGE_FREE_TEXT_MAXIMUM_FOREIGN_INK &&
                likeness.paper >= MangaTextRules.PAGE_FREE_TEXT_MINIMUM_PAPER
        }
        // A cluster that is not text-like may be a caption grown into a drawing
        // beside it: its text lines alone may be.
        fun kept(cluster: List<Int>): MangaTextLocation? {
            val location = freeTextLocation(analysis, cluster, detectsFurigana, allowsVertical)
            if (textLike(location)) return location
            val trimmed = trimmedLines(analysis, location, detectsFurigana, allowsVertical) ?: return null
            if (!textLike(trimmed)) return null
            return trimmed
        }
        val inside = pageFreeTextClusters(analysis, emptySet(), allowsVertical, restrictedTo = claimed)
            .mapNotNull { kept(it) }
        val usedInside = HashSet<Int>()
        val free = ArrayList<MangaTextLocation>()
        for (balloon in balloons) {
            val own = balloon.inkIDs.toHashSet()
            val held = inside.indices.filter { index ->
                index !in usedInside &&
                    inside[index].inkIDs.count { it in own } * 2 >= inside[index].inkIDs.size
            }
            var balloonInk = 0
            for (id in balloon.glyphIDs) balloonInk += analysis.inkBlobs[id].area
            var textInk = 0
            for (index in held) {
                for (id in inside[index].glyphIDs) if (id in own) textInk += analysis.inkBlobs[id].area
            }
            var heldArea = 0
            val heldIDs = HashSet<Int>()
            var heldGlyph = 0.0
            for (index in held) {
                heldArea += inside[index].textBounds.area
                heldIDs.addAll(inside[index].inkIDs)
                heldGlyph = max(heldGlyph, inside[index].layout.glyphSize)
            }
            // Drawing beside the text: a stroke of the balloon's own longer than
            // `pagePanelDrawingSize` glyphs that no cluster took.
            val drawn = balloon.glyphIDs.any { id ->
                id !in heldIDs &&
                    analysis.inkBlobs[id].dimension > MangaTextRules.PAGE_PANEL_DRAWING_SIZE * heldGlyph
            }
            if (held.isNotEmpty() && drawn &&
                textInk.toDouble() < MangaTextRules.PAGE_BALLOON_TEXT_INK_SHARE * balloonInk.toDouble() &&
                balloon.bounds.area.toDouble() >= MangaTextRules.PAGE_PANEL_AREA_RATIO * heldArea.toDouble()
            ) {
                // Mostly drawing: its captions, not the whole area.
                for (index in held) free.add(inside[index])
                usedInside.addAll(held)
            } else if (textLikeness(analysis, balloon.glyphIDs, balloon.layout).goodCells >=
                MangaTextRules.PAGE_BALLOON_MINIMUM_CELLS
            ) {
                blocks.add(balloon)
                usedInside.addAll(held)
            } else if (held.isNotEmpty()) {
                for (index in held) free.add(inside[index])
                usedInside.addAll(held)
            }
        }
        for (cluster in pageFreeTextClusters(analysis, claimed, allowsVertical)) {
            val location = kept(cluster)
            if (location != null) free.add(location)
        }
        val captions = mergedLines(analysis, free, detectsFurigana, allowsVertical)
        return blocks + captions.flatMap { splitCaptions(analysis, it, detectsFurigana, allowsVertical) }
    }

    // A full-width space is valid inside a phrase. Separate neighbouring
    // captions only if a clear gutter runs through multiple rows of both.
    private fun splitCaptions(
        analysis: MangaPageAnalysis, block: MangaTextLocation, detectsFurigana: Boolean, allowsVertical: Boolean
    ): List<MangaTextLocation> {
        val em = block.layout.glyphSize
        if (block.layout.isVertical || block.layout.lineCount < 2 || em <= 0 || block.textBounds.width < 5 * em)
            return listOf(block)
        val ink = block.inkIDs.map { analysis.inkBlobs[it] }.sortedBy { it.minX }
        var end = ink.firstOrNull()?.maxX ?: return listOf(block)
        var best = 0
        val lines = textLines(analysis, block)
        var cut = 0
        for (blob in ink) {
            val gap = blob.minX - end - 1
            if (gap >= em && gap > best && end - block.textBounds.minX + 1 >= em * 1.8 &&
                block.textBounds.maxX - blob.minX + 1 >= em * 1.8 &&
                lines.count { it.rect.minX <= end - em && it.rect.maxX >= blob.minX + em } >= 2
            ) {
                best = gap
                cut = blob.minX
            }
            end = max(end, blob.maxX)
        }
        if (best == 0) return listOf(block)
        val (left, right) = block.inkIDs.partition { analysis.inkBlobs[it].minX < cut }
        val halves = listOf(left, right).map { freeTextLocation(analysis, it, detectsFurigana, allowsVertical) }
        if (halves.any { it.layout.isVertical || it.layout.lineCount < 2 }) return listOf(block)
        return halves
    }

    /**
     * A free-text cluster without its lines that are not text (2.6.0): a
     * cluster grown from a caption can take in a run of drawing beside it.
     * A line ([textLines]) stays when, measured alone with the cluster's
     * layout ([textLikeness]), at least one of its cells is about a glyph
     * square, those cells are at least twice the cells wider than
     * `trimLargeCellAcross` glyphs, and at most `trimForeignInk` of the ink in
     * its box is drawing. [pageTextBlocks] trims only a cluster that is not
     * text-like as it is. Null when no line stays; a cluster of one line, or
     * whose lines all stay, comes back as it was.
     */
    fun trimmedLines(
        analysis: MangaPageAnalysis,
        location: MangaTextLocation,
        detectsFurigana: Boolean,
        allowsVertical: Boolean
    ): MangaTextLocation? {
        val lines = textLines(analysis, location)
        if (lines.size < 2) return location
        val kept = lines.filter { line ->
            val likeness = textLikeness(analysis, line.glyphIDs, location.layout)
            likeness.goodCells >= 1 && likeness.largeCells * 2 <= likeness.goodCells &&
                likeness.foreignInk <= MangaTextRules.TRIM_FOREIGN_INK
        }
        if (kept.size >= lines.size) return location
        if (kept.isEmpty()) return null
        val glyphs = kept.flatMap { it.glyphIDs }
        val box = analysis.bounds(glyphs) ?: return null
        val reach = box.expanded(swiftRounded(location.layout.glyphSize).toInt())
        val furigana = location.layout.furiganaIDs.filter { id ->
            val blob = analysis.inkBlobs[id]
            reach.contains(blob.centerX.toInt(), blob.centerY.toInt())
        }
        // Small marks of the kept lines left out of `textLines` (specks under area 2).
        val ids = glyphs.toHashSet().apply { addAll(furigana) }.sorted()
        return freeTextLocation(analysis, ids, detectsFurigana, allowsVertical)
    }

    /**
     * Free-text blocks that are lines of one caption, joined (2.6.0). Two
     * blocks are joined, repeatedly and in order, when both run the same way,
     * their glyph sizes are within `pageLineMergeSizeRatio` of each other, they
     * overlap along their lines by at least `pageLineMergeOverlap` of the
     * shorter one (side by side, gap at most `pageLineMergeGap` of the larger
     * glyph size) or sit end to end on one line (`pageLineMergeAlongGap`), and
     * nothing drawn larger than two glyphs crosses the gap.
     */
    fun mergedLines(
        analysis: MangaPageAnalysis,
        blocks: List<MangaTextLocation>,
        detectsFurigana: Boolean,
        allowsVertical: Boolean
    ): List<MangaTextLocation> {
        val groups = ArrayList<List<Int>>(blocks.map { it.inkIDs })
        val layouts = ArrayList<MangaGlyphLayout>(blocks.map { it.layout })
        val boxes = ArrayList<MangaPixelRect>(blocks.map { it.textBounds })
        fun barrier(gap: MangaPixelRect, members: Set<Int>, size: Double): Boolean {
            val clipped = gap.clipped(analysis.width, analysis.height) ?: return false
            for (y in clipped.minY..clipped.maxY) {
                val row = y * analysis.width
                for (x in clipped.minX..clipped.maxX) {
                    val id = analysis.inkLabels[row + x]
                    if (id != 0 && id !in members && analysis.inkBlobs[id].dimension > 2 * size) return true
                }
            }
            return false
        }
        var merged = true
        while (merged) {
            merged = false
            outer@ for (i in groups.indices) {
                for (j in groups.indices) {
                    if (j <= i) continue
                    val a = layouts[i]
                    val b = layouts[j]
                    if (a.isVertical != b.isVertical || !(a.glyphSize >= 1) || !(b.glyphSize >= 1) ||
                        !(max(a.glyphSize, b.glyphSize) <= MangaTextRules.PAGE_LINE_MERGE_SIZE_RATIO * min(a.glyphSize, b.glyphSize))
                    ) continue
                    val size = max(a.glyphSize, b.glyphSize)
                    val ra = boxes[i]
                    val rb = boxes[j]
                    val vertical = a.isVertical
                    // Along the lines (y for columns) and across them.
                    val alongLow = if (vertical) max(ra.minY, rb.minY) else max(ra.minX, rb.minX)
                    val alongHigh = if (vertical) min(ra.maxY, rb.maxY) else min(ra.maxX, rb.maxX)
                    val shorter = if (vertical) min(ra.height, rb.height) else min(ra.width, rb.width)
                    val acrossLow = if (vertical) max(ra.minX, rb.minX) else max(ra.minY, rb.minY)
                    val acrossHigh = if (vertical) min(ra.maxX, rb.maxX) else min(ra.maxY, rb.maxY)
                    val narrower = if (vertical) min(ra.width, rb.width) else min(ra.height, rb.height)
                    val between: MangaPixelRect
                    val gap: Int
                    if ((alongHigh - alongLow + 1).toDouble() >= MangaTextRules.PAGE_LINE_MERGE_OVERLAP * shorter.toDouble()) {
                        // Side by side: neighbouring lines (or boxes that overlap, gap < 0).
                        gap = acrossLow - acrossHigh - 1
                        if (!(gap.toDouble() <= MangaTextRules.PAGE_LINE_MERGE_GAP * size)) continue
                        between = if (vertical) {
                            MangaPixelRect(minX = acrossHigh + 1, minY = alongLow, maxX = acrossLow - 1, maxY = alongHigh)
                        } else {
                            MangaPixelRect(minX = alongLow, minY = acrossHigh + 1, maxX = alongHigh, maxY = acrossLow - 1)
                        }
                    } else if ((acrossHigh - acrossLow + 1).toDouble() >= MangaTextRules.PAGE_LINE_MERGE_OVERLAP * narrower.toDouble()) {
                        // End to end: one line broken by a wider space.
                        gap = alongLow - alongHigh - 1
                        if (!(gap.toDouble() <= MangaTextRules.PAGE_LINE_MERGE_ALONG_GAP * size)) continue
                        between = if (vertical) {
                            MangaPixelRect(minX = acrossLow, minY = alongHigh + 1, maxX = acrossHigh, maxY = alongLow - 1)
                        } else {
                            MangaPixelRect(minX = alongHigh + 1, minY = acrossLow, maxX = alongLow - 1, maxY = acrossHigh)
                        }
                    } else {
                        continue
                    }
                    val members = HashSet<Int>(groups[i]).apply { addAll(groups[j]) }
                    if (gap > 0 && barrier(between, members, size)) continue
                    val ids = members.sorted()
                    val location = freeTextLocation(analysis, ids, detectsFurigana, allowsVertical)
                    groups[i] = ids
                    layouts[i] = location.layout
                    boxes[i] = location.textBounds
                    groups.removeAt(j)
                    layouts.removeAt(j)
                    boxes.removeAt(j)
                    merged = true
                    break@outer
                }
            }
        }
        return groups.map { freeTextLocation(analysis, it, detectsFurigana, allowsVertical) }
    }

    /**
     * The black caption boxes of a page (2.6.0): the balloons of its inverted
     * analysis whose text has at least `pageDarkBoxMinimumCells` cells about a
     * glyph square ([textLikeness]).
     */
    fun pageDarkBlocks(
        inverted: MangaPageAnalysis,
        detectsFurigana: Boolean = true,
        allowsVertical: Boolean = true
    ): List<MangaTextLocation> =
        enclosedRegions(inverted, detectsFurigana, allowsVertical).filter {
            textLikeness(inverted, it.glyphIDs, it.layout).goodCells >= MangaTextRules.PAGE_DARK_BOX_MINIMUM_CELLS
        }

    /**
     * A located free-text block (2.6.0). Unlike a tap's free text it keeps its
     * furigana apart, and carries a box round its ink as its region (label -1,
     * all of it inside) so the page can wipe it.
     */
    fun freeTextLocation(
        analysis: MangaPageAnalysis,
        ids: List<Int>,
        detectsFurigana: Boolean,
        allowsVertical: Boolean,
        isInverted: Boolean = false
    ): MangaTextLocation {
        val layout = analyzeGlyphs(analysis, ids, detectsFurigana, allowsVertical)
        val all = analysis.bounds(ids) ?: MangaPixelRect.of(0, 0, 1, 1)
        val glyphs = ids.filter { it !in layout.furiganaIDs }
        val margin = max(2, swiftRounded(0.25 * layout.glyphSize).toInt())
        val box = all.expanded(margin).clipped(analysis.width, analysis.height) ?: all
        var inkArea = 0
        for (id in ids) inkArea += analysis.inkBlobs[id].area
        val region = MangaEnclosedRegion(
            label = -1,
            bounds = box,
            enclosed = BooleanArray(box.width * box.height) { true },
            whiteArea = box.area,
            enclosedArea = 0,
            nestedWhite = 0,
            inkArea = inkArea,
            inkIDs = ids
        )
        return MangaTextLocation(
            source = MangaTextSource.FREE_TEXT,
            bounds = all,
            textBounds = analysis.bounds(glyphs) ?: all,
            layout = layout,
            inkIDs = ids,
            region = region,
            isInverted = isInverted,
            foundOnPage = true
        )
    }

    /**
     * Text with no closed box round it, found page-wide (2.6.0): each
     * glyph-like blob on paper not yet taken is grown as a tap there would grow
     * it (`freeTextCluster`'s two passes, the same joins and barriers), and the
     * cluster kept when it looks like lines of glyphs ([isPageTextCluster]).
     * Blobs in [claimed] (balloons) are left out; with [restrictedTo] only
     * those blobs are candidates. Clusters as sorted ids, in the order their
     * seeds come (label order).
     */
    fun pageFreeTextClusters(
        analysis: MangaPageAnalysis,
        claimed: Set<Int>,
        allowsVertical: Boolean,
        restrictedTo: Set<Int>? = null
    ): List<List<Int>> {
        val pageWidth = analysis.pageWidth.toDouble()
        val pageHeight = analysis.pageHeight.toDouble()
        val blobs = analysis.inkBlobs
        val count = blobs.size
        if (count <= 1) return emptyList()
        val maxClusterWidth = swiftRounded(MangaTextRules.FREE_TEXT_MAX_WIDTH_SHARE * pageWidth).toInt()
        val maxClusterHeight = swiftRounded(MangaTextRules.FREE_TEXT_MAX_HEIGHT_SHARE * pageHeight).toInt()
        val maxClusterArea = MangaTextRules.FREE_TEXT_MAX_AREA_SHARE * pageWidth * pageHeight
        // Candidates: what a tap's `near` takes (area >= 4, at most 0.2 page
        // wide), not in a balloon.
        val candidate = BooleanArray(count)
        for (index in 1 until count) {
            val blob = blobs[index]
            if (blob.area < 4 || blob.dimension > 0.2 * pageWidth || index in claimed) continue
            if (restrictedTo != null && index !in restrictedTo) continue
            candidate[index] = true
        }
        // A grid of candidate ids by the cells their boxes cover.
        val cell = max(16, (0.03 * pageWidth).toInt())
        val gridWidth = (analysis.width + cell - 1) / cell
        val gridHeight = (analysis.height + cell - 1) / cell
        val grid = Array(gridWidth * gridHeight) { ArrayList<Int>() }
        for (index in 1 until count) {
            if (!candidate[index]) continue
            val blob = blobs[index]
            for (gy in (blob.minY / cell)..min(blob.maxY / cell, gridHeight - 1)) {
                for (gx in (blob.minX / cell)..min(blob.maxX / cell, gridWidth - 1)) {
                    grid[gy * gridWidth + gx].add(index)
                }
            }
        }
        val stamp = IntArray(count)
        var stampValue = 0
        /** Candidate ids whose boxes meet `rect`, ascending. */
        fun query(rect: MangaPixelRect): List<Int> {
            stampValue += 1
            val found = ArrayList<Int>()
            val gx0 = max(rect.minX / cell, 0)
            val gx1 = min(max(rect.maxX, 0) / cell, gridWidth - 1)
            val gy0 = max(rect.minY / cell, 0)
            val gy1 = min(max(rect.maxY, 0) / cell, gridHeight - 1)
            if (gx0 > gx1 || gy0 > gy1) return emptyList()
            for (gy in gy0..gy1) {
                for (gx in gx0..gx1) {
                    for (id in grid[gy * gridWidth + gx]) {
                        if (stamp[id] == stampValue) continue
                        stamp[id] = stampValue
                        if (blobs[id].rect.intersects(rect)) found.add(id)
                    }
                }
            }
            found.sort()
            return found
        }
        fun glyphLike(blob: MangaBlob): Boolean =
            blob.fill >= 0.1 && blob.aspect <= 6 &&
                !(blob.fill >= 0.88 && blob.aspect <= 2.5 &&
                    min(blob.width, blob.height).toDouble() >= 0.007 * pageWidth)
        fun extent(blob: MangaBlob): Double = if (allowsVertical) blob.dimension else blob.height.toDouble()
        // The share of paper round a blob within `r` of its box (as a tap's
        // `paperAround`), cached by blob and radius.
        val paperCache = HashMap<Long, Double>()
        fun paperAround(id: Int, r: Int): Double {
            val key = (id.toLong() shl 12) or min(r, 4095).toLong()
            paperCache[key]?.let { return it }
            val blob = blobs[id]
            val x0 = max(blob.minX - r, 0)
            val x1 = min(blob.maxX + r, analysis.width - 1)
            val y0 = max(blob.minY - r, 0)
            val y1 = min(blob.maxY + r, analysis.height - 1)
            var paper = 0
            var total = 0
            for (y in y0..y1) {
                val row = y * analysis.width
                for (x in x0..x1) {
                    if (x >= blob.minX && x <= blob.maxX && y >= blob.minY && y <= blob.maxY) continue
                    val value = analysis.image[row + x]
                    if (value < analysis.inkThreshold) continue
                    total += 1
                    if (value >= analysis.whiteThreshold) paper += 1
                }
            }
            val share = if (total == 0) 1.0 else paper.toDouble() / total.toDouble()
            paperCache[key] = share
            return share
        }
        val assigned = BooleanArray(count)
        val clusters = ArrayList<List<Int>>()
        val seedMin = MangaTextRules.PAGE_SEED_MIN_SHARE * pageWidth
        val seedMax = MangaTextRules.PAGE_SEED_MAX_SHARE * pageWidth
        val seedReach = max((0.012 * pageWidth).toInt(), 6)
        // 2.6.0 r5: two passes. In the first a cluster that is not text spends
        // all its members (as a tap would leave them). The second seeds again
        // only from those members, for lettering a drawing grew into; there a
        // cluster that is not text spends only its seeds.
        val spent = BooleanArray(count)
        for (pass in 0 until 2) {
            if (pass == 1) {
                for (index in 1 until count) if (spent[index]) assigned[index] = false
            }
            for (seedIndex in 1 until count) {
                if (!(candidate[seedIndex] && !assigned[seedIndex] && (pass == 0 || spent[seedIndex]))) continue
                val seedBlob = blobs[seedIndex]
                val seedExtent = extent(seedBlob)
                if (!(seedExtent >= seedMin) || !(seedExtent <= seedMax) || !glyphLike(seedBlob) ||
                    !(paperAround(seedIndex, max(2, (0.2 * seedExtent).toInt())) >= MangaTextRules.FREE_TEXT_PAPER_SEED_SHARE)
                ) continue
                // As a tap at the seed's centre: the glyph-like blobs within 1.2% of the page width of it.
                val tapX = seedBlob.centerX.toInt()
                val tapY = seedBlob.centerY.toInt()
                fun distance(blob: MangaBlob): Int =
                    max(0, max(max(blob.minX - tapX, tapX - blob.maxX), max(blob.minY - tapY, tapY - blob.maxY)))
                val seeds = query(MangaPixelRect(tapX - seedReach, tapY - seedReach, tapX + seedReach, tapY + seedReach))
                    .filter { !assigned[it] && glyphLike(blobs[it]) && distance(blobs[it]) <= seedReach }
                val size = seeds.maxOfOrNull { extent(blobs[it]) } ?: continue
                if (!(size >= 6)) continue
                val radius = max(2, (0.2 * size).toInt())
                val onPaper = (seeds.maxOfOrNull { paperAround(it, radius) } ?: 0.0) >=
                    MangaTextRules.FREE_TEXT_PAPER_SEED_SHARE
                fun eligible(id: Int): Boolean {
                    val blob = blobs[id]
                    return !assigned[id] && glyphLike(blob) && extent(blob) >= 0.2 * size && extent(blob) <= 1.7 * size &&
                        (!onPaper || paperAround(id, radius) >= MangaTextRules.FREE_TEXT_PAPER_NEIGHBOUR_SHARE)
                }
                fun hasBarrierBetween(aID: Int, a: MangaBlob, bID: Int, b: MangaBlob): Boolean {
                    val x0 = a.centerX
                    val y0 = a.centerY
                    val x1 = b.centerX
                    val y1 = b.centerY
                    val steps = max(swiftRounded(abs(x1 - x0)).toInt(), swiftRounded(abs(y1 - y0)).toInt())
                    if (steps <= 1) return false
                    val maxX = analysis.width - 1
                    val maxY = analysis.height - 1
                    val lineBarrierDim = max(2.2 * size, 0.08 * pageWidth)
                    val backgroundRunLimit = max(3, (MangaTextRules.FREE_TEXT_BACKGROUND_RUN * size).toInt())
                    var run = 0
                    for (step in 1 until steps) {
                        val t = step.toDouble() / steps.toDouble()
                        val sx = min(max(swiftRounded(x0 + (x1 - x0) * t).toInt(), 0), maxX)
                        val sy = min(max(swiftRounded(y0 + (y1 - y0) * t).toInt(), 0), maxY)
                        val index = sy * analysis.width + sx
                        val id = analysis.inkLabels[index]
                        if (id == aID || id == bID) {
                            run = 0
                            continue
                        }
                        if (id != 0) {
                            val obstacle = blobs[id]
                            if (obstacle.dimension > 0.2 * pageWidth) return true
                            if (obstacle.dimension > lineBarrierDim && !glyphLike(obstacle)) return true
                        }
                        if (!onPaper) continue
                        if (analysis.image[index] >= analysis.whiteThreshold) {
                            run = 0
                            continue
                        }
                        if (id != 0) {
                            val obstacle = blobs[id]
                            if (glyphLike(obstacle) && extent(obstacle) <= 1.7 * size) {
                                run = 0
                                continue
                            }
                        }
                        run += 1
                        if (run >= backgroundRunLimit) return true
                    }
                    return false
                }
                fun joins(aID: Int, bID: Int, wide: WideAxis): Boolean {
                    val a = blobs[aID]
                    val b = blobs[bID]
                    val (dx, dy) = a.gaps(b)
                    if (max(dx, dy).toDouble() <= 0.35 * size) return true
                    if (max(dx, dy).toDouble() <= 0.5 * size) return !hasBarrierBetween(aID, a, bID, b)
                    val smallest = MangaTextRules.FREE_TEXT_SMALLEST_BRIDGE * size
                    if (extent(a) < smallest || extent(b) < smallest) return false
                    val close = MangaTextRules.FREE_TEXT_LINE_GAP
                    val along = MangaTextRules.FREE_TEXT_WORD_GAP
                    if (abs(a.centerX - b.centerX) <= 0.55 * size) {
                        val limit = if (wide == WideAxis.VERTICAL || wide == WideAxis.BOTH) along else close
                        if (dy.toDouble() <= limit * size && !hasBarrierBetween(aID, a, bID, b)) return true
                    }
                    if (abs(a.centerY - b.centerY) <= 0.55 * size) {
                        val limit = if (wide == WideAxis.HORIZONTAL || wide == WideAxis.BOTH) along else close
                        if (dx.toDouble() <= limit * size && !hasBarrierBetween(aID, a, bID, b)) return true
                    }
                    return false
                }
                val cluster = ArrayList(seeds.filter { extent(blobs[it]) >= 0.2 * size })
                if (cluster.isEmpty()) continue
                val members = HashSet<Int>(cluster)
                var box = analysis.bounds(cluster)!!
                val reach = swiftRounded(1.6 * size).toInt() + 1
                fun grow(wide: WideAxis) {
                    val queue = ArrayList(cluster)
                    var head = 0
                    while (head < queue.size) {
                        val member = queue[head]
                        head += 1
                        for (id in query(blobs[member].rect.expanded(reach))) {
                            if (id in members || !eligible(id)) continue
                            val grown = box.union(blobs[id].rect)
                            if (!(grown.width <= maxClusterWidth && grown.height <= maxClusterHeight &&
                                    grown.area.toDouble() <= maxClusterArea && joins(member, id, wide))
                            ) continue
                            members.add(id)
                            cluster.add(id)
                            queue.add(id)
                            box = grown
                        }
                    }
                }
                grow(WideAxis.NONE)
                val large = cluster.filter { extent(blobs[it]) >= 0.7 * size }
                val wide = when {
                    !allowsVertical -> WideAxis.HORIZONTAL
                    large.size >= 2 ->
                        if (analyzeGlyphs(analysis, cluster, detectsFurigana = false, allowsVertical = true).isVertical) {
                            WideAxis.VERTICAL
                        } else {
                            WideAxis.HORIZONTAL
                        }
                    else -> WideAxis.BOTH
                }
                grow(wide)
                // Punctuation, bars and dots inside the block next to a member.
                val margin = (0.15 * size).toInt()
                val inside = box.expanded(margin)
                val pending = ArrayList(query(inside).filter { id ->
                    val blob = blobs[id]
                    id !in members && !assigned[id] &&
                        inside.contains(blob.centerX.toInt(), blob.centerY.toInt()) && extent(blob) <= 1.0 * size
                })
                val extras = ArrayList<Int>()
                var added = true
                while (added) {
                    added = false
                    var index = 0
                    while (index < pending.size) {
                        val blob = blobs[pending[index]]
                        val adjacent = (cluster + extras).any { member ->
                            val (dx, dy) = blobs[member].gaps(blob)
                            max(dx, dy).toDouble() <= 0.5 * size
                        }
                        if (adjacent) {
                            extras.add(pending.removeAt(index))
                            added = true
                        } else {
                            index += 1
                        }
                    }
                }
                if (extras.size <= cluster.size * 4) cluster.addAll(extras)
                if (onPaper && isPageTextCluster(analysis, cluster, size, allowsVertical)) {
                    for (id in cluster) assigned[id] = true
                    clusters.add(cluster.sorted())
                } else if (pass == 0) {
                    for (id in cluster) {
                        assigned[id] = true
                        spent[id] = true
                    }
                } else {
                    // Not text again: only its seeds are spent.
                    for (id in seeds) assigned[id] = true
                }
            }
        }
        return clusters
    }

    /**
     * Whether a page-wide free-text cluster looks like a block of text (2.6.0):
     * glyphs at least `pageMinGlyphShare` of the page wide, two of them
     * glyph-sized or more, at least one and a half glyphs along its lines, at
     * most `pageMaxBlockAreaShare` of the page.
     */
    fun isPageTextCluster(
        analysis: MangaPageAnalysis,
        ids: List<Int>,
        size: Double,
        allowsVertical: Boolean
    ): Boolean {
        val pageWidth = analysis.pageWidth.toDouble()
        if (!(size >= MangaTextRules.PAGE_MIN_GLYPH_SHARE * pageWidth)) return false
        val box = analysis.bounds(ids) ?: return false
        if (!(box.area.toDouble() <= MangaTextRules.PAGE_MAX_BLOCK_AREA_SHARE * pageWidth * analysis.pageHeight.toDouble())) {
            return false
        }
        val blobs = ids.map { analysis.inkBlobs[it] }
        val extent = { blob: MangaBlob -> if (allowsVertical) blob.dimension else blob.height.toDouble() }
        val large = blobs.filter { extent(it) >= 0.7 * size }
        if (large.size < 2) return false
        val layout = analyzeGlyphs(analysis, ids, detectsFurigana = false, allowsVertical = allowsVertical)
        val along = if (layout.isVertical) box.height.toDouble() else box.width.toDouble()
        return along >= 1.5 * size
    }

    /**
     * The likeness measures of a cluster ([MangaTextLikeness]), its glyph size
     * and lines taken from [layout].
     */
    fun textLikeness(analysis: MangaPageAnalysis, ids: List<Int>, layout: MangaGlyphLayout): MangaTextLikeness {
        val result = MangaTextLikeness()
        val box = analysis.bounds(ids) ?: return result
        val members = ids.toHashSet()
        val drawingCache = HashMap<Int, Boolean>()
        /** A blob more than `likenessDrawingSize` glyphs long, or not glyph-like. */
        fun drawing(id: Int): Boolean {
            drawingCache[id]?.let { return it }
            val blob = analysis.inkBlobs[id]
            val verdict = blob.dimension > MangaTextRules.LIKENESS_DRAWING_SIZE * max(layout.glyphSize, 1.0) ||
                blob.fill < 0.1 || blob.aspect > 6
            drawingCache[id] = verdict
            return verdict
        }
        var ink = 0
        var foreign = 0
        var other = 0
        var paper = 0
        for (y in box.minY..box.maxY) {
            val row = y * analysis.width
            for (x in box.minX..box.maxX) {
                val label = analysis.inkLabels[row + x]
                if (label != 0) {
                    ink += 1
                    if (label !in members) {
                        other += 1
                        // Drawing, not lettering of another size.
                        if (drawing(label)) foreign += 1
                    }
                } else {
                    other += 1
                    if (analysis.image[row + x] >= analysis.whiteThreshold) paper += 1
                }
            }
        }
        result.foreignInk = if (ink == 0) 1.0 else foreign.toDouble() / ink.toDouble()
        result.paper = if (other == 0) 1.0 else paper.toDouble() / other.toDouble()
        val size = layout.glyphSize
        if (!(size >= 1)) return result
        val location = MangaTextLocation(
            source = MangaTextSource.FREE_TEXT, bounds = box, textBounds = box, layout = layout,
            inkIDs = ids, region = null, isInverted = false
        )
        for (line in textLines(analysis, location)) {
            // (low, high, crossLow, crossHigh) along and across the line.
            val spans = line.glyphIDs.map { id ->
                val blob = analysis.inkBlobs[id]
                if (layout.isVertical) intArrayOf(blob.minY, blob.maxY, blob.minX, blob.maxX)
                else intArrayOf(blob.minX, blob.maxX, blob.minY, blob.maxY)
            }.sortedWith(Comparator { p, q -> if (p[0] != q[0]) p[0].compareTo(q[0]) else p[1].compareTo(q[1]) })
            var cell: IntArray? = null
            fun close() {
                val done = cell ?: return
                result.cells += 1
                val along = (done[1] - done[0] + 1).toDouble()
                val across = (done[3] - done[2] + 1).toDouble()
                if (along >= 0.5 * size && along <= 1.3 * size && across >= 0.4 * size && across <= 1.3 * size) {
                    result.goodCells += 1
                }
                if (across > MangaTextRules.TRIM_LARGE_CELL_ACROSS * size) {
                    result.largeCells += 1
                }
            }
            for (span in spans) {
                val current = cell
                if (current != null && span[0] <= current[1]) {
                    current[1] = max(current[1], span[1])
                    current[2] = min(current[2], span[2])
                    current[3] = max(current[3], span[3])
                } else {
                    close()
                    cell = span.copyOf()
                }
            }
            close()
        }
        return result
    }

    // MARK: - Page margins (2.6.0)

    /**
     * The part of the page the drawing takes (2.6.0): the box round every ink
     * blob at least `liveAreaBlobShare` of the page width long that does not
     * touch the page's edge. The whole page when there is none.
     */
    fun liveArea(analysis: MangaPageAnalysis): MangaPixelRect {
        val floor = MangaTextRules.LIVE_AREA_BLOB_SHARE * analysis.pageWidth.toDouble()
        var box: MangaPixelRect? = null
        for (index in 1 until analysis.inkBlobs.size) {
            val blob = analysis.inkBlobs[index]
            if (blob.dimension >= floor && !blob.touchesBorder) {
                box = box?.union(blob.rect) ?: blob.rect
            }
        }
        return box ?: MangaPixelRect.of(0, 0, analysis.width, analysis.height)
    }

    /**
     * The page blocks that are margin furniture (2.6.0): a note, a running head
     * or a page number set in the margin. A block is one when its glyph box lies
     * wholly outside the live area ([liveArea]) and wholly within
     * `marginBandShare` of an edge of the page, and its glyphs are smaller than
     * `marginGlyphRatio` of the page's body text (the median glyph size of its
     * blocks with at least `pageFreeTextMinimumCells` cells about a glyph
     * square; two such blocks at least, else nothing is furniture).
     */
    fun marginFurniture(analysis: MangaPageAnalysis, blocks: List<MangaTextLocation>): List<Boolean> {
        val live = liveArea(analysis)
        val sizes = ArrayList<Double>()
        for (block in blocks) {
            if (textLikeness(analysis, block.glyphIDs, block.layout).goodCells >= MangaTextRules.PAGE_FREE_TEXT_MINIMUM_CELLS) {
                sizes.add(block.layout.glyphSize)
            }
        }
        if (sizes.size < 2) return blocks.map { false }
        sizes.sort()
        val typical = if (sizes.size % 2 == 1) sizes[sizes.size / 2] else (sizes[sizes.size / 2 - 1] + sizes[sizes.size / 2]) / 2
        return blocks.map { block ->
            val text = block.textBounds
            val outside = text.maxX < live.minX || text.minX > live.maxX || text.maxY < live.minY || text.minY > live.maxY
            // Within the band along an edge of the page.
            val bandX = MangaTextRules.MARGIN_BAND_SHARE * analysis.width.toDouble()
            val bandY = MangaTextRules.MARGIN_BAND_SHARE * analysis.height.toDouble()
            val inBand = text.maxX.toDouble() <= bandX || text.minX.toDouble() >= analysis.width.toDouble() - bandX ||
                text.maxY.toDouble() <= bandY || text.minY.toDouble() >= analysis.height.toDouble() - bandY
            outside && inBand && block.layout.glyphSize < MangaTextRules.MARGIN_GLYPH_RATIO * typical
        }
    }
}

/** How much a page-wide free-text cluster looks like lines of glyphs (2.6.0). */
class MangaTextLikeness {
    /** Of the ink inside the glyph box, the share that belongs to blobs not in the cluster that are drawing. */
    var foreignInk = 0.0
    /** Of the box's pixels that are not the cluster's ink, the share at paper white. */
    var paper = 0.0
    /** Character cells along the lines (blobs overlapping along a line). */
    var cells = 0
    /** Cells about a glyph long and a glyph wide. */
    var goodCells = 0
    /** Cells wider across their line than `trimLargeCellAcross` glyphs (2.6.0 r5). */
    var largeCells = 0
}

/** The pictures handed to the recogniser: the block on a clean white card. */
object MangaTextCrops {
    /**
     * A balloon's own content on white, furigana wiped with a small rim
     * for their soft edges.
     */
    fun enclosed(
        analysis: MangaPageAnalysis,
        location: MangaTextLocation,
        wipesFurigana: Boolean = true,
        padding: Int = 24
    ): MangaGrayImage? {
        val region = location.region ?: return null
        val bounds = region.bounds
        val out = MangaGrayImage(width = bounds.width + padding * 2, height = bounds.height + padding * 2, fill = 255)
        val source = analysis.image.pixels
        for (y in 0 until bounds.height) {
            for (x in 0 until bounds.width) {
                if (!region.enclosed[y * bounds.width + x]) continue
                out.pixels[(y + padding) * out.width + x + padding] =
                    analysis.normalizedPixelByte(source[(bounds.minY + y) * analysis.width + bounds.minX + x])
            }
        }
        val furigana = location.layout.furiganaIDs
        if (wipesFurigana && furigana.isNotEmpty()) {
            val rim = rimWidth(analysis)
            for (y in 0 until bounds.height) {
                for (x in 0 until bounds.width) {
                    if (analysis.inkLabels[(bounds.minY + y) * analysis.width + bounds.minX + x] !in furigana) continue
                    for (dy in -rim..rim) {
                        for (dx in -rim..rim) {
                            val ox = x + dx + padding
                            val oy = y + dy + padding
                            if (ox >= 0 && oy >= 0 && ox < out.width && oy < out.height) {
                                out[oy * out.width + ox] = 255
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    /** Two pixels at full size, one on a small page. */
    fun rimWidth(analysis: MangaPageAnalysis): Int = if (analysis.scale >= 0.8) 2 else 1

    /** Only the chosen blobs, with a 2 px rim, on white. */
    fun glyphsOnly(
        analysis: MangaPageAnalysis,
        ids: List<Int>,
        padding: Int = 28
    ): MangaGrayImage? {
        val box = analysis.bounds(ids)?.expanded(2)?.clipped(analysis.width, analysis.height) ?: return null
        val set = ids.toHashSet()
        val width = box.width
        val height = box.height
        val keep = BooleanArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (analysis.inkLabels[(box.minY + y) * analysis.width + box.minX + x] !in set) continue
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val ox = x + dx
                        val oy = y + dy
                        if (ox >= 0 && oy >= 0 && ox < width && oy < height) {
                            keep[oy * width + ox] = true
                        }
                    }
                }
            }
        }
        val out = MangaGrayImage(width = width + padding * 2, height = height + padding * 2, fill = 255)
        val source = analysis.image.pixels
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (!keep[y * width + x]) continue
                out.pixels[(y + padding) * out.width + x + padding] =
                    analysis.normalizedPixelByte(source[(box.minY + y) * analysis.width + box.minX + x])
            }
        }
        return out
    }

    /** A plain rectangle of the page, background included, with white padding. */
    fun box(image: MangaGrayImage, rect: MangaPixelRect, padding: Int): MangaGrayImage? {
        val clipped = rect.clipped(image.width, image.height) ?: return null
        val out = MangaGrayImage(
            width = clipped.width + padding * 2,
            height = clipped.height + padding * 2,
            fill = 255
        )
        for (y in clipped.minY..clipped.maxY) {
            val source = y * image.width
            val target = (y - clipped.minY + padding) * out.width + padding
            for (x in clipped.minX..clipped.maxX) {
                out.pixels[target + x - clipped.minX] = image.pixels[source + x]
            }
        }
        return out
    }

    /** A plain rectangle of the page with low-contrast scan normalisation applied. */
    fun box(analysis: MangaPageAnalysis, rect: MangaPixelRect, padding: Int): MangaGrayImage? {
        val clipped = rect.clipped(analysis.width, analysis.height) ?: return null
        val out = MangaGrayImage(
            width = clipped.width + padding * 2,
            height = clipped.height + padding * 2,
            fill = 255
        )
        for (y in clipped.minY..clipped.maxY) {
            val source = y * analysis.width
            val target = (y - clipped.minY + padding) * out.width + padding
            for (x in clipped.minX..clipped.maxX) {
                out.pixels[target + x - clipped.minX] = analysis.normalizedPixelByte(analysis.image.pixels[source + x])
            }
        }
        return out
    }

    /** The square around a tap, inverted when it is dark. */
    fun window(image: MangaGrayImage, x: Int, y: Int, half: Int): MangaGrayImage? {
        val crop = box(
            image,
            rect = MangaPixelRect(minX = x - half, minY = y - half, maxX = x + half, maxY = y + half),
            padding = 0
        ) ?: return null
        var sum = 0L
        for (byte in crop.pixels) sum += byte.toInt() and 0xFF
        val mean = (sum / max(crop.pixels.size, 1)).toInt()
        return if (mean < MangaTextRules.DARK_MEAN) crop.inverted() else crop
    }

    /**
     * How much to resize a crop so its glyphs are about 44 px tall: tiny
     * print and huge lettering both read worse. 1 when already close.
     */
    fun readingFactor(glyphSize: Double): Double {
        if (!(glyphSize > 0 && (glyphSize < 36 || glyphSize > 64))) return 1.0
        return min(4.0, max(0.25, MangaTextRules.READING_GLYPH_HEIGHT / max(glyphSize, 6.0)))
    }

    /**
     * Vertical text laid out as one horizontal line, for recognisers that
     * only read horizontal text (Vision's fallback on iOS, ML Kit on
     * Android): columns right to left, each cut into character cells top to
     * bottom ([verticalCells]), the cells placed left to right. A long-vowel
     * bar, a wave dash, a column of dots or a turned colon is turned a
     * quarter so it reads as its horizontal form.
     */
    fun restackedVertical(
        analysis: MangaPageAnalysis,
        location: MangaTextLocation
    ): MangaGrayImage? {
        val cells = verticalCells(analysis, location)
        if (cells.isEmpty()) return null
        val size = location.layout.glyphSize
        val padding = (0.6 * size).toInt()
        val spacing = max((0.12 * size).toInt(), 2)
        var totalWidth = padding
        var maxDrawnHeight = 0
        for (cell in cells) {
            totalWidth += (if (cell.rotates) cell.rect.height else cell.rect.width) + spacing
            maxDrawnHeight = max(maxDrawnHeight, if (cell.rotates) cell.rect.width else cell.rect.height)
        }
        totalWidth += padding
        val lineHeight = max((1.3 * size).toInt(), maxDrawnHeight) + padding * 2
        val out = MangaGrayImage(width = totalWidth, height = lineHeight, fill = 255)
        var cursor = padding
        val middle = lineHeight / 2
        val baseline = min(lineHeight - padding, middle + (0.45 * size).toInt())
        for (cell in cells) {
            val rect = cell.rect
            val ids = cell.ids.toHashSet()
            val drawnWidth = if (cell.rotates) rect.height else rect.width
            val drawnHeight = if (cell.rotates) rect.width else rect.height
            // Marks (dots, a middle dot) sit on the middle like their
            // horizontal forms; only a small character sits on the baseline.
            val isSmallKana = cell.shape == MangaCellShape.GLYPH &&
                !cell.rotates &&
                drawnHeight.toDouble() <= 0.68 * size &&
                drawnWidth.toDouble() <= 0.78 * size &&
                drawnWidth.toDouble() <= drawnHeight.toDouble() * 1.75
            val top = if (isSmallKana) max(padding, baseline - drawnHeight) else middle - drawnHeight / 2
            for (y in 0 until rect.height) {
                for (x in 0 until rect.width) {
                    val pageIndex = (rect.minY + y) * analysis.width + rect.minX + x
                    if (analysis.inkLabels[pageIndex] !in ids) continue
                    // A quarter turn counter-clockwise: (x, y) → (y, width - 1 - x).
                    val ox = if (cell.rotates) cursor + y else cursor + x
                    val oy = if (cell.rotates) top + (rect.width - 1 - x) else top + y
                    if (ox >= 0 && oy >= 0 && ox < out.width && oy < out.height) {
                        out.pixels[oy * out.width + ox] = analysis.normalizedPixelByte(analysis.image.pixels[pageIndex])
                    }
                }
            }
            cursor += drawnWidth + spacing
        }
        return out
    }

    /**
     * The character cells of vertical text in reading order (2.5.0 §2):
     * columns right to left, each cut top to bottom, furigana left out.
     * Marks are found first and kept whole: dots down the column's axis
     * (about three to a cell, ︙), dots side by side (a turned colon, or an
     * ellipsis set without its vertical form), a lone middle dot, and one
     * tall stroke alone in its rows (a long vowel or dash, or a wave dash);
     * nothing else joins them and they join nothing, so a long vowel no
     * longer takes the dot of the ン after it and an ellipsis is no longer
     * cut two and one. The other blobs are cut as before: a blob joins the
     * cell above when it overlaps or nearly touches it, or completes a
     * short one (the strokes of 二). Empty for horizontal text.
     */
    fun verticalCells(analysis: MangaPageAnalysis, location: MangaTextLocation): List<MangaGlyphCell> {
        val layout = location.layout
        if (!layout.isVertical || !(layout.glyphSize >= 6) || layout.lineCenters.isEmpty()) return emptyList()
        val size = layout.glyphSize
        val glyphs = location.glyphIDs.map { Pair(it, analysis.inkBlobs[it]) }.filter { it.second.area >= 2 }
        if (glyphs.isEmpty()) return emptyList()
        // Right to left, as a Japanese page is read.
        val columns = layout.lineCenters.sortedDescending()
        val byColumn = List(columns.size) { ArrayList<Pair<Int, MangaBlob>>() }
        for (glyph in glyphs) {
            var best = 0
            var bestDistance = Double.POSITIVE_INFINITY
            for ((index, center) in columns.withIndex()) {
                val distance = abs(glyph.second.centerX - center)
                if (distance < bestDistance) {
                    bestDistance = distance
                    best = index
                }
            }
            if (bestDistance <= 1.0 * size) {
                byColumn[best].add(glyph)
            }
        }
        val cells = ArrayList<MangaGlyphCell>()
        for ((columnIndex, column) in byColumn.withIndex()) {
            if (column.isEmpty()) continue
            val sorted = column.sortedWith(compareBy<Pair<Int, MangaBlob>>({ it.second.minY }, { it.first }))
            val marks = columnMarks(analysis, sorted, columns[columnIndex], size)
            var current = ArrayList<Pair<Int, MangaBlob>>()
            var top = 0
            var bottom = 0
            fun flush() {
                if (current.isEmpty()) return
                cells.add(plainCell(current, size))
                current = ArrayList()
            }
            var index = 0
            while (index < sorted.size) {
                val mark = marks[index]
                if (mark != null) {
                    flush()
                    val members = sorted.subList(index, index + mark.first)
                    cells.addAll(markCells(members, mark.second))
                    index += mark.first
                    continue
                }
                val glyph = sorted[index]
                index += 1
                if (current.isEmpty()) {
                    current = arrayListOf(glyph)
                    top = glyph.second.minY
                    bottom = glyph.second.maxY
                    continue
                }
                val mergedHeight = (max(bottom, glyph.second.maxY) - top + 1).toDouble()
                val gap = (glyph.second.minY - bottom - 1).toDouble()
                val cellHeight = (bottom - top + 1).toDouble()
                val overlapping = gap <= 0.12 * size && mergedHeight <= 1.25 * size
                // Strokes of 二 or 三 sit apart but stay within one glyph.
                val unfinished = cellHeight < 0.6 * size && gap <= 0.45 * size && mergedHeight <= 1.1 * size
                if (overlapping || unfinished) {
                    current.add(glyph)
                    bottom = max(bottom, glyph.second.maxY)
                } else {
                    flush()
                    current = arrayListOf(glyph)
                    top = glyph.second.minY
                    bottom = glyph.second.maxY
                }
            }
            flush()
        }
        // A bar two characters long is a two-em dash (――): measured against
        // the cells that are characters, as the glyph size of a short
        // balloon can be the dash itself.
        val heights = cells.filter { it.shape == MangaCellShape.GLYPH && it.rect.height.toDouble() >= 0.3 * size }
            .map { it.rect.height }.sorted()
        val character = if (heights.isEmpty()) size else heights[heights.size / 2].toDouble()
        val typed = cells.map { cell ->
            if (cell.shape != MangaCellShape.BAR || !(cell.rect.height.toDouble() >= 1.6 * character)) {
                cell
            } else {
                MangaGlyphCell(ids = cell.ids, rect = cell.rect, shape = MangaCellShape.DASH, rotates = true)
            }
        }
        // Two hairline bars end to end are a two-em dash set as two ― (――).
        // A long vowel is several times thicker in the fonts measured
        // (height 4–11 widths against 17–40 for ― at 40 px), so ーー stays
        // two bars; at small print the two cannot be told apart and stay too.
        fun isHairline(rect: MangaPixelRect): Boolean =
            rect.height.toDouble() >= 0.9 * size && rect.height.toDouble() >= 14 * rect.width.toDouble()
        val joined = ArrayList<MangaGlyphCell>()
        for (cell in typed) {
            val last = joined.lastOrNull()
            if (cell.shape == MangaCellShape.BAR && last != null && last.shape == MangaCellShape.BAR &&
                isHairline(last.rect) && isHairline(cell.rect) &&
                cell.rect.minY > last.rect.maxY && (cell.rect.minY - last.rect.maxY - 1).toDouble() <= 0.35 * size &&
                abs(cell.rect.centerX - last.rect.centerX) <= 0.15 * size
            ) {
                joined[joined.size - 1] = MangaGlyphCell(
                    ids = last.ids + cell.ids, rect = last.rect.union(cell.rect), shape = MangaCellShape.DASH, rotates = true
                )
            } else {
                joined.add(cell)
            }
        }
        return joined
    }

    /** A cell cut the old way; turned as before ([rotatesInHorizontalLine]). */
    private fun plainCell(members: List<Pair<Int, MangaBlob>>, size: Double): MangaGlyphCell {
        var rect = members[0].second.rect
        for (position in 1 until members.size) rect = rect.union(members[position].second.rect)
        val rotates = rotatesInHorizontalLine(members.map { it.second }, size)
        val shape = when {
            !rotates -> MangaCellShape.GLYPH
            members.size == 1 -> MangaCellShape.BAR
            else -> MangaCellShape.DOTS
        }
        return MangaGlyphCell(ids = members.map { it.first }, rect = rect, shape = shape, rotates = rotates)
    }

    /**
     * The cells of one mark: a run of dots down the axis is cut into cells
     * of about three dots (one ellipsis each); any other mark is one cell.
     */
    private fun markCells(members: List<Pair<Int, MangaBlob>>, shape: MangaCellShape): List<MangaGlyphCell> {
        fun cell(part: List<Pair<Int, MangaBlob>>, rotates: Boolean): MangaGlyphCell {
            var rect = part[0].second.rect
            for (position in 1 until part.size) rect = rect.union(part[position].second.rect)
            return MangaGlyphCell(ids = part.map { it.first }, rect = rect, shape = shape, rotates = rotates)
        }
        return when {
            shape == MangaCellShape.DOTS && members.size >= 2 && members[0].second.maxY < members[1].second.minY -> {
                // Down the axis: turned. Groups of three; four stays one, five is
                // two and three, and so on.
                val groups = max(1, (members.size + 1) / 3)
                (0 until groups).map { group ->
                    cell(members.subList(group * members.size / groups, (group + 1) * members.size / groups), true)
                }
            }
            // Side by side, or one middle dot: already as they read across.
            shape == MangaCellShape.DOTS || shape == MangaCellShape.DOT -> listOf(cell(members, false))
            shape == MangaCellShape.GLYPH -> listOf(cell(members, false))
            // COLON, BAR, DASH, WAVE.
            else -> listOf(cell(members, true))
        }
    }

    /**
     * The marks of one column, keyed by the index of their first blob in
     * [sorted] (top to bottom): how many blobs from there belong to the
     * mark (first) and what it is (second). Members are always consecutive
     * in [sorted].
     */
    private fun columnMarks(
        analysis: MangaPageAnalysis,
        sorted: List<Pair<Int, MangaBlob>>,
        axis: Double,
        size: Double
    ): Map<Int, Pair<Int, MangaCellShape>> {
        val count = sorted.size
        // A small, compact, solid blob: one dot of an ellipsis or colon.
        fun isDot(blob: MangaBlob): Boolean =
            blob.dimension <= 0.3 * size && blob.aspect <= 2.0 && blob.fill >= 0.4
        // The dot of ！ (or of !! set side by side): a stroke ends just above it.
        fun isUnderStroke(position: Int): Boolean {
            val dot = sorted[position].second
            for (other in 0 until count) {
                if (other == position) continue
                val stroke = sorted[other].second
                val gap = dot.minY - stroke.maxY - 1
                if (gap >= 0 && gap.toDouble() <= 0.35 * size &&
                    stroke.height.toDouble() >= 0.4 * size && stroke.height >= 2 * stroke.width &&
                    abs(stroke.centerX - dot.centerX) <= 0.15 * size
                ) {
                    return true
                }
            }
            return false
        }
        // The dot of ？ (or of ！？ ？？ set side by side): a part of a character
        // no wider than half a glyph and at least a third of one tall ends just
        // above it, over it (2.5.0 review).
        fun isUnderNarrowMark(position: Int): Boolean {
            val dot = sorted[position].second
            for (other in 0 until count) {
                if (other == position) continue
                val mark = sorted[other].second
                val gap = dot.minY - mark.maxY - 1
                if (gap >= 0 && gap.toDouble() <= 0.3 * size &&
                    mark.height.toDouble() >= 0.3 * size && mark.width.toDouble() <= 0.6 * size &&
                    dot.centerX >= mark.minX.toDouble() - 0.1 * size && dot.centerX <= mark.maxX.toDouble() + 0.1 * size
                ) {
                    return true
                }
            }
            return false
        }
        // No other blob of the column reaches more than a tenth of a glyph
        // into the rows of sorted[first until end].
        fun isAlone(first: Int, end: Int): Boolean {
            var top = Int.MAX_VALUE
            var bottom = Int.MIN_VALUE
            for (index in first until end) {
                top = min(top, sorted[index].second.minY)
                bottom = max(bottom, sorted[index].second.maxY)
            }
            for (index in 0 until count) {
                if (index >= first && index < end) continue
                val blob = sorted[index].second
                val overlap = min(bottom, blob.maxY) - max(top, blob.minY) + 1
                if (overlap.toDouble() > 0.1 * size) return false
            }
            return true
        }
        val marks = HashMap<Int, Pair<Int, MangaCellShape>>()
        var index = 0
        while (index < count) {
            val blob = sorted[index].second
            // Dots down the axis, each below the last: a vertical ellipsis.
            if (isDot(blob) && abs(blob.centerX - axis) <= 0.25 * size) {
                var end = index + 1
                while (end < count) {
                    val previous = sorted[end - 1].second
                    val next = sorted[end].second
                    val gap = next.minY - previous.maxY - 1
                    if (!(isDot(next) && abs(next.centerX - axis) <= 0.25 * size &&
                            gap >= 1 && gap.toDouble() <= 0.7 * size &&
                            abs(next.centerX - previous.centerX) <= 0.15 * size &&
                            max(next.dimension, previous.dimension) <= 2 * min(next.dimension, previous.dimension))
                    ) break
                    end += 1
                }
                if (end - index >= 2 && isAlone(index, end)) {
                    marks[index] = Pair(end - index, MangaCellShape.DOTS)
                    index = end
                    continue
                }
            }
            // Dots side by side on one row: two are a turned colon, three
            // or more an ellipsis without its vertical form.
            if (isDot(blob) && abs(blob.centerX - axis) <= 0.6 * size) {
                var end = index + 1
                while (end < count) {
                    val next = sorted[end].second
                    if (!(isDot(next) && abs(next.centerY - blob.centerY) <= 0.15 * size &&
                            abs(next.centerX - axis) <= 0.6 * size)
                    ) break
                    end += 1
                }
                if (end - index >= 2) {
                    val xs = sorted.subList(index, end).map { it.second.centerX }.sorted()
                    var apart = true
                    for (position in 1 until xs.size) {
                        if (xs[position] - xs[position - 1] < 0.15 * size) apart = false
                    }
                    // Not the dots of !! set side by side, nor of ？？ or ！？
                    // (each dot right under the rest of its mark).
                    val underStrokes = (index until end).any { isUnderStroke(it) } ||
                        (index until end).all { isUnderNarrowMark(it) }
                    if (apart && !underStrokes && xs[xs.size - 1] - xs[0] <= 1.0 * size && isAlone(index, end)) {
                        marks[index] = Pair(end - index, if (end - index == 2) MangaCellShape.COLON else MangaCellShape.DOTS)
                        index = end
                        continue
                    }
                }
            }
            // A middle dot: one solid round dot on the axis with a quarter
            // glyph of room above and below (the top stroke of う is not).
            if (isDot(blob) && blob.fill >= 0.6 && blob.aspect <= 1.5 && abs(blob.centerX - axis) <= 0.15 * size) {
                var above = Int.MIN_VALUE
                for (previous in 0 until index) {
                    above = max(above, sorted[previous].second.maxY)
                }
                val roomAbove = index == 0 || (blob.minY - above - 1).toDouble() >= 0.25 * size
                val roomBelow = index + 1 >= count ||
                    (sorted[index + 1].second.minY - blob.maxY - 1).toDouble() >= 0.25 * size
                if (roomAbove && roomBelow && !isUnderStroke(index) && isAlone(index, index + 1)) {
                    marks[index] = Pair(1, MangaCellShape.DOT)
                    index += 1
                    continue
                }
            }
            // One tall stroke on the axis alone in its rows: a bar when it
            // is straight, a wave dash when it sways twice. Not the stroke of
            // ！ (a dot right below it) nor a digit 1 (shorter than a glyph).
            if (blob.height.toDouble() >= 0.75 * size && abs(blob.centerX - axis) <= 0.3 * size &&
                isAlone(index, index + 1)
            ) {
                var exclamation = false
                if (index + 1 < count) {
                    val next = sorted[index + 1].second
                    val gap = next.minY - blob.maxY - 1
                    exclamation = isDot(next) && gap.toDouble() <= 0.35 * size &&
                        abs(next.centerX - blob.centerX) <= 0.15 * size
                }
                if (!exclamation) {
                    val ratio = blob.height.toDouble() / max(blob.width, 1).toDouble()
                    val turns = strokeTurns(analysis, sorted[index].first, blob, max(1.5, 0.06 * size))
                    if (rotatesInHorizontalLine(listOf(blob), size) ||
                        (blob.height.toDouble() >= 0.9 * size && ratio >= 3.0 && blob.fill >= 0.4 && turns <= 1)
                    ) {
                        marks[index] = Pair(1, MangaCellShape.BAR)
                    } else if (ratio >= 2.7 && blob.fill <= 0.65 && turns >= 2) {
                        marks[index] = Pair(1, MangaCellShape.WAVE)
                    }
                }
            }
            index += 1
        }
        return marks
    }

    /**
     * How many times a stroke's horizontal middle turns back on its way
     * down, counting only moves of at least [hysteresis] pixels: 0 for a
     * straight bar, 2 for a wave dash (〜) set vertically.
     */
    fun strokeTurns(analysis: MangaPageAnalysis, id: Int, blob: MangaBlob, hysteresis: Double): Int {
        val middles = ArrayList<Double>()
        for (y in blob.minY..blob.maxY) {
            var low = Int.MAX_VALUE
            var high = Int.MIN_VALUE
            val row = y * analysis.width
            for (x in blob.minX..blob.maxX) {
                if (analysis.inkLabels[row + x] != id) continue
                if (x < low) low = x
                if (x > high) high = x
            }
            if (high >= low) middles.add((low + high).toDouble() / 2)
        }
        if (middles.isEmpty()) return 0
        val first = middles[0]
        var trend = 0
        var turns = 0
        var extreme = first
        var highest = first
        var lowest = first
        for (position in 1 until middles.size) {
            val middle = middles[position]
            if (trend == 0) {
                highest = max(highest, middle)
                lowest = min(lowest, middle)
                if (middle - lowest >= hysteresis) {
                    trend = 1
                    extreme = middle
                } else if (highest - middle >= hysteresis) {
                    trend = -1
                    extreme = middle
                }
            } else if (trend == 1) {
                if (middle > extreme) {
                    extreme = middle
                } else if (extreme - middle >= hysteresis) {
                    trend = -1
                    extreme = middle
                    turns += 1
                }
            } else {
                if (middle < extreme) {
                    extreme = middle
                } else if (middle - extreme >= hysteresis) {
                    trend = 1
                    extreme = middle
                    turns += 1
                }
            }
        }
        return turns
    }

    /**
     * A vertical long-vowel bar (one solid tall stroke) or a column of
     * equal dots (a vertical ellipsis): their horizontal forms are turned.
     */
    fun rotatesInHorizontalLine(blobs: List<MangaBlob>, size: Double): Boolean {
        if (blobs.size == 1) {
            val bar = blobs[0]
            return bar.height >= (0.75 * size).toInt() && bar.height.toDouble() >= 4.2 * bar.width.toDouble() &&
                bar.fill >= 0.6
        }
        if (blobs.size < 2) return false
        val small = blobs.all { it.dimension <= 0.3 * size }
        val xs = blobs.map { it.centerX }
        val aligned = (xs.maxOf { it } - xs.minOf { it }) <= 0.2 * size
        return small && aligned
    }
}

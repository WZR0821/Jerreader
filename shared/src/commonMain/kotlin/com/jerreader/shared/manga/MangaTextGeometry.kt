package com.jerreader.shared.manga

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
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
class MangaPageAnalysis(val image: MangaGrayImage) {
    val scale: Double = image.width.toDouble() / MangaTextRules.REFERENCE_WIDTH
    val whiteLabels: IntArray
    val whiteBlobs: List<MangaBlob>
    val inkLabels: IntArray
    val inkBlobs: List<MangaBlob>

    init {
        val count = image.width * image.height
        val white = BooleanArray(count)
        val ink = BooleanArray(count)
        val pixels = image.pixels
        for (index in 0 until count) {
            val value = pixels[index].toInt() and 0xFF
            white[index] = value >= MangaTextRules.WHITE_THRESHOLD
            ink[index] = value < MangaTextRules.INK_THRESHOLD
        }
        val whiteResult = MangaComponentLabeling.label(white, image.width, image.height, eightConnected = false)
        whiteLabels = whiteResult.first
        whiteBlobs = whiteResult.second
        val inkResult = MangaComponentLabeling.label(ink, image.width, image.height, eightConnected = true)
        inkLabels = inkResult.first
        inkBlobs = inkResult.second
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
    val isInverted: Boolean
) {
    /** The ink that is text, furigana left out. */
    val glyphIDs: List<Int>
        get() = inkIDs.filter { it !in layout.furiganaIDs }
}

sealed class MangaLocateOutcome {
    data class Text(val location: MangaTextLocation) : MangaLocateOutcome()

    /** Nothing that looks like text under the finger, and why (Swift `.nothing`). */
    data class NothingFound(val reason: String) : MangaLocateOutcome()
}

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
                        makeEnclosedLocation(
                            analysis, verdict.region, isInverted, detectsFurigana, allowsVertical
                        )
                    )
                }
                is BalloonVerdict.Rejected -> {
                    reason = verdict.reason
                    if (reason == "白底连到页边" || reason == "白底太大") {
                        val closed = closedBalloonRegion(analysis, x, y)
                        if (closed != null) {
                            return MangaLocateOutcome.Text(
                                makeEnclosedLocation(
                                    analysis, closed, isInverted, detectsFurigana, allowsVertical
                                )
                            )
                        }
                    }
                }
            }
        }
        val cluster = freeTextCluster(analysis, x, y)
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
            found.add(
                makeEnclosedLocation(
                    analysis, verdict.region, isInverted = false,
                    detectsFurigana = detectsFurigana, allowsVertical = allowsVertical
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
        val pageArea = (analysis.width * analysis.height).toDouble()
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
        val pageArea = (analysis.width * analysis.height).toDouble()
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
     * Tries to seal a small 1–6 px break in a balloon's outline locally around
     * a tap so slightly open balloons stay intact without affecting page scan.
     */
    fun closedBalloonRegion(analysis: MangaPageAnalysis, x: Int, y: Int): MangaEnclosedRegion? {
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
                barrier[localRow + lx] = analysis.image[pageRow + lx] < MangaTextRules.WHITE_THRESHOLD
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
                if (analysis.image[pageIndex] >= MangaTextRules.WHITE_THRESHOLD) {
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

    /** Sorted values grouped where neighbours are more than `gap` apart; the group means. */
    fun clusterMeans(values: List<Double>, gap: Double): List<Double> {
        val means = ArrayList<Double>()
        val current = ArrayList<Double>()
        fun mean(): Double {
            var sum = 0.0
            for (value in current) sum += value
            return sum / current.size.toDouble()
        }
        for (value in values.sorted()) {
            if (current.isNotEmpty() && value - current[current.size - 1] > gap) {
                means.add(mean())
                current.clear()
            }
            current.add(value)
        }
        if (current.isNotEmpty()) {
            means.add(mean())
        }
        return means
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
        allowsVertical: Boolean = true
    ): MangaGlyphLayout {
        val all = ids.map { Pair(it, analysis.inkBlobs[it]) }
        val sized = all.filter { it.second.area >= 4 }
        if (sized.isEmpty()) return MangaGlyphLayout()
        val dimensions = sized.map { it.second.dimension }.sortedDescending()
        val size = dimensions[min(dimensions.size - 1, dimensions.size / 6)]
        val large = sized.filter { it.second.dimension >= 0.7 * size }
        val columns = clusterMeans(large.map { it.second.centerX }, gap = 0.6 * size)
        val rows = clusterMeans(large.map { it.second.centerY }, gap = 0.6 * size)
        val isVertical = allowsVertical && columns.size <= rows.size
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

    /**
     * Text with no balloon around it: start from the glyph-sized blobs under
     * the finger and keep adding neighbours of similar size. Outlines, long
     * lines and screentone dots stay out. Returns the ids sorted.
     */
    fun freeTextCluster(analysis: MangaPageAnalysis, x: Int, y: Int): List<Int> {
        val tapX = x
        val tapY = y
        val pageWidth = analysis.width.toDouble()
        val seedRadius = (0.045 * pageWidth).toInt()
        val reach = (0.45 * pageWidth).toInt()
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

        fun hasBarrierBetween(a: MangaBlob, b: MangaBlob): Boolean {
            val x0 = a.centerX
            val y0 = a.centerY
            val x1 = b.centerX
            val y1 = b.centerY
            val steps = max(swiftRounded(abs(x1 - x0)).toInt(), swiftRounded(abs(y1 - y0)).toInt())
            if (steps <= 1) return false
            val maxX = analysis.width - 1
            val maxY = analysis.height - 1
            for (step in 1 until steps) {
                val t = step.toDouble() / steps.toDouble()
                val sx = min(max(swiftRounded(x0 + (x1 - x0) * t).toInt(), 0), maxX)
                val sy = min(max(swiftRounded(y0 + (y1 - y0) * t).toInt(), 0), maxY)
                val id = analysis.inkLabels[sy * analysis.width + sx]
                if (id != 0 && analysis.inkBlobs[id].dimension > 0.2 * pageWidth) {
                    return true
                }
            }
            return false
        }

        fun joins(a: MangaBlob, b: MangaBlob, size: Double): Boolean {
            val (dx, dy) = a.gaps(b)
            if (max(dx, dy).toDouble() <= 0.5 * size) return true
            if (abs(a.centerX - b.centerX) <= 0.55 * size) {
                if (dy.toDouble() <= size) return true
                if (dy.toDouble() <= 1.5 * size && !hasBarrierBetween(a, b)) return true
            }
            if (abs(a.centerY - b.centerY) <= 0.55 * size) {
                if (dx.toDouble() <= size) return true
                if (dx.toDouble() <= 1.5 * size && !hasBarrierBetween(a, b)) return true
            }
            return false
        }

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
        val size = seeds.maxOf { it.second.dimension }
        if (!(size >= 6)) return emptyList()
        val cluster = ArrayList(seeds.filter { it.second.dimension >= 0.2 * size })
        val members = HashSet<Int>()
        for (member in cluster) members.add(member.first)
        val rest = ArrayList(
            near.filter { candidate ->
                glyphLike(candidate.second) && candidate.second.dimension >= 0.2 * size &&
                    candidate.second.dimension <= 1.7 * size && candidate.first !in members
            }
        )
        var changed = true
        var rounds = 0
        while (changed && rounds < 40) {
            changed = false
            rounds += 1
            var index = 0
            while (index < rest.size) {
                val candidate = rest[index]
                if (cluster.any { joins(it.second, candidate.second, size) }) {
                    val joined = rest.removeAt(index)
                    cluster.add(joined)
                    members.add(joined.first)
                    changed = true
                } else {
                    index += 1
                }
            }
        }
        if (cluster.isEmpty()) return emptyList()
        // Punctuation, long-vowel bars and dots that lie inside the block.
        val margin = (0.15 * size).toInt()
        val box = MangaPixelRect(
            minX = cluster.minOf { it.second.minX } - margin,
            minY = cluster.minOf { it.second.minY } - margin,
            maxX = cluster.maxOf { it.second.maxX } + margin,
            maxY = cluster.maxOf { it.second.maxY } + margin
        )
        val extras = near.filter { candidate ->
            box.contains(candidate.second.centerX.toInt(), candidate.second.centerY.toInt()) &&
                candidate.second.dimension <= 1.7 * size && candidate.first !in members
        }
        // More than that is screentone, not punctuation.
        if (extras.size <= cluster.size * 4) {
            cluster.addAll(extras)
        }
        return cluster.map { it.first }.sorted()
    }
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
                    source[(bounds.minY + y) * analysis.width + bounds.minX + x]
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
                    source[(box.minY + y) * analysis.width + box.minX + x]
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

    private class Placed(val ids: Set<Int>, val rect: MangaPixelRect, val rotates: Boolean)

    /**
     * Vertical text laid out as one horizontal line, for recognisers that
     * only read horizontal text (Vision's fallback on iOS, ML Kit on
     * Android): columns right to left, each cut into character cells top to
     * bottom, the cells placed left to right. A long-vowel bar or a column
     * of dots is turned a quarter so it reads as its horizontal form.
     */
    fun restackedVertical(
        analysis: MangaPageAnalysis,
        location: MangaTextLocation
    ): MangaGrayImage? {
        val layout = location.layout
        if (!layout.isVertical || !(layout.glyphSize >= 6) || layout.lineCenters.isEmpty()) return null
        val size = layout.glyphSize
        val glyphs = location.glyphIDs.map { Pair(it, analysis.inkBlobs[it]) }.filter { it.second.area >= 2 }
        if (glyphs.isEmpty()) return null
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
        val cells = ArrayList<List<Pair<Int, MangaBlob>>>()
        for (column in byColumn) {
            if (column.isEmpty()) continue
            val sorted = column.sortedWith(compareBy<Pair<Int, MangaBlob>>({ it.second.minY }, { it.first }))
            var current = ArrayList<Pair<Int, MangaBlob>>()
            var top = 0
            var bottom = 0
            for (glyph in sorted) {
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
                    cells.add(current)
                    current = arrayListOf(glyph)
                    top = glyph.second.minY
                    bottom = glyph.second.maxY
                }
            }
            if (current.isNotEmpty()) cells.add(current)
        }
        if (cells.isEmpty()) return null

        val padding = (0.6 * size).toInt()
        val spacing = max((0.12 * size).toInt(), 2)
        val placed = ArrayList<Placed>()
        var totalWidth = padding
        var maxDrawnHeight = 0
        for (cell in cells) {
            var rect = cell[0].second.rect
            for (position in 1 until cell.size) rect = rect.union(cell[position].second.rect)
            val rotates = rotatesInHorizontalLine(cell.map { it.second }, size)
            placed.add(Placed(ids = cell.map { it.first }.toHashSet(), rect = rect, rotates = rotates))
            totalWidth += (if (rotates) rect.height else rect.width) + spacing
            maxDrawnHeight = max(maxDrawnHeight, if (rotates) rect.width else rect.height)
        }
        totalWidth += padding
        val lineHeight = max((1.3 * size).toInt(), maxDrawnHeight) + padding * 2
        val out = MangaGrayImage(width = totalWidth, height = lineHeight, fill = 255)
        var cursor = padding
        val middle = lineHeight / 2
        val baseline = min(lineHeight - padding, middle + (0.45 * size).toInt())
        for (cell in placed) {
            val rect = cell.rect
            val drawnWidth = if (cell.rotates) rect.height else rect.width
            val drawnHeight = if (cell.rotates) rect.width else rect.height
            val isSmallKana = !cell.rotates &&
                drawnHeight.toDouble() <= 0.68 * size &&
                drawnWidth.toDouble() <= 0.78 * size &&
                drawnWidth.toDouble() <= drawnHeight.toDouble() * 1.75
            val top = if (isSmallKana) max(padding, baseline - drawnHeight) else middle - drawnHeight / 2
            for (y in 0 until rect.height) {
                for (x in 0 until rect.width) {
                    val pageIndex = (rect.minY + y) * analysis.width + rect.minX + x
                    if (analysis.inkLabels[pageIndex] !in cell.ids) continue
                    // A quarter turn counter-clockwise: (x, y) → (y, width - 1 - x).
                    val ox = if (cell.rotates) cursor + y else cursor + x
                    val oy = if (cell.rotates) top + (rect.width - 1 - x) else top + y
                    if (ox >= 0 && oy >= 0 && ox < out.width && oy < out.height) {
                        out.pixels[oy * out.width + ox] = analysis.image.pixels[pageIndex]
                    }
                }
            }
            cursor += drawnWidth + spacing
        }
        return out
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

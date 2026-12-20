package com.jerreader.shared.manga

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

// 漫画整页翻译的擦字部分（2.5.0）：把气泡和说明框里的原文从页面上抹掉、补上底色，
// 译文再由 `MangaPageTypesetter` 排在原位置。这里只有纯计算，是 iOS
// `Jerreader/Features/Reader/MangaPageEraser.swift` 的逐行移植；两端用同一份
// `shared/parity/manga_erase.json` 核对（安卓 `MangaPageRenderParityTest`，iOS 主机测试
// `manga-page-render`），改规则先改用例。
//
// 补底的分层办法（纯色 → 带颗粒的纯色 → 推拉填充）来自读屏的 `ImageTextEraser`（同一作者，
// MIT）。全部是整数运算，两端逐字节一致。
//
// Swift 的 `[UInt8]` 掩码和像素在这里是 ByteArray（读出来要 `and 0xFF`），Int32 标签是
// IntArray，`[Bool]` 是 BooleanArray，`Set<Int32>` 是 `Set<Int>`。

/**
 * An RGBA8 picture (or a part of one), row-major, top row first, four bytes a
 * pixel. Pages are opaque: alpha is read as 255 whatever it holds.
 */
class MangaRGBAImage(val width: Int, val height: Int, val pixels: ByteArray) {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height * 4) {
            "MangaRGBAImage needs width * height * 4 bytes (${width}x$height, ${pixels.size} given)"
        }
    }
}

/** A rectangle of whole pixels, half-open: x0 until x1, y0 until y1. */
data class MangaEraseSpan(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
    val width: Int get() = max(0, x1 - x0)
    val height: Int get() = max(0, y1 - y0)
    val isEmpty: Boolean get() = x1 <= x0 || y1 <= y0

    companion object {
        val EMPTY = MangaEraseSpan(0, 0, 0, 0)
    }
}

/** A colour, 0 … 255 a channel. */
data class MangaEraseColor(val red: Int, val green: Int, val blue: Int) {
    // Match iOS for replacement lettering. Erasing keeps the raw samples.
    fun forTranslation(paper: MangaEraseColor): MangaEraseColor {
        val base = paper.luminance() + 0.05
        val endpoint = if (base * base >= 0.0525) 0 else 255
        for (step in 0..8) {
            fun blend(value: Int) = (value * (8 - step) + endpoint * step + 4) / 8
            val candidate = MangaEraseColor(blend(red), blend(green), blend(blue))
            val ink = candidate.luminance() + 0.05
            if (max(base, ink) >= 5 * min(base, ink)) return candidate
        }
        return MangaEraseColor(endpoint, endpoint, endpoint)
    }

    private fun luminance(): Double {
        fun linear(value: Int): Double {
            val x = value / 255.0
            return if (x <= 0.04045) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue)
    }
}

/** What erasing one block of text gave. */
class MangaEraseResult(
    val width: Int,
    val height: Int,
    /**
     * Premultiplied RGBA8, the size of the input: opaque over the erased
     * strokes, fading over a few pixels around them, transparent elsewhere.
     */
    val patch: ByteArray,
    /**
     * The smallest span holding every patch pixel that is not transparent;
     * [MangaEraseSpan.EMPTY] when nothing was erased. Overlays keep only this part.
     */
    val bounds: MangaEraseSpan,
    /** The colour the text sat on, the median of the inside around it. */
    val background: MangaEraseColor,
    /** The source text's colour, for the translation drawn over the patch. */
    val ink: MangaEraseColor,
    val fill: Fill,
    val issues: List<Issue>,
    /** Opaque patch pixels. */
    val erasedPixels: Int,
    /** How far the ink was grown, in pixels. */
    val growRadius: Int,
    /** The counts the issues were judged on, for the log. */
    val measures: Measures
) {
    /** How the background under the text was rebuilt. */
    enum class Fill(val raw: String) {
        /** No ink: nothing was erased. */
        NONE("none"),

        /** One colour (a white balloon, a black caption box): its median. */
        FLAT("flat"),

        /** One colour with paper grain or JPEG noise: the median plus the grain around it, carried in by push–pull. */
        GRAIN("grain"),

        /** A screen tone, a gradient or a picture: push–pull from the pixels around. */
        BLENDED("blended")
    }

    /** Why a block may not have come out clean; the reader marks such blocks. */
    enum class Issue(val raw: String) {
        /** Ink lies outside the balloon's inside, where nothing is erased. */
        OUTSIDE("outside"),

        /** Much of the grown ink ran past the inside: text pressed against the outline. */
        CLIPPED("clipped"),

        /**
         * Something dark reaches in from the outline right next to the text:
         * most often a glyph drawn touching the outline, which belongs to the
         * outline and stays.
         */
        OUTLINE("outline"),

        /** Clear ink-coloured pixels are left just past the erased strokes. */
        RESIDUAL("residual"),

        /**
         * The block is larger than [MangaPageEraser.PUSH_PULL_PIXEL_LIMIT]: its
         * background was not rebuilt but filled with one colour (2.5.0 review).
         */
        OVERSIZED("oversized")
    }

    data class Measures(
        /** Stroke pixels given. */
        var ink: Int = 0,
        /** Of those, outside the inside. */
        var outside: Int = 0,
        /** Grown stroke pixels, and how many of them the inside cut off. */
        var grown: Int = 0,
        var clipped: Int = 0,
        /** Dark pixels reaching in from the outline next to the text. */
        var intruding: Int = 0,
        /** Ink-coloured pixels left just past the erased area. */
        var residual: Int = 0
    )

    val clean: Boolean get() = issues.isEmpty()
}

/** A growable list of ints (pixel indices), unboxed. */
private class EraseIntList(capacity: Int) {
    var items = IntArray(max(capacity, 16))
        private set
    var size = 0
        private set

    fun add(value: Int) {
        if (size == items.size) items = items.copyOf(items.size * 2)
        items[size] = value
        size += 1
    }

    fun clear() {
        size = 0
    }

    fun isEmpty(): Boolean = size == 0
}

object MangaPageEraser {
    /** Fixed-point weight of a fully known pixel in push–pull. */
    private const val WEIGHT_SCALE = 256

    /**
     * The most pixels a block's background is rebuilt over with push–pull,
     * which holds several width × height × 3 arrays (hundreds of MB for a large
     * screen-toned area). A larger block is filled with its background colour
     * and marked [MangaEraseResult.Issue.OVERSIZED] (2.5.0 review).
     */
    const val PUSH_PULL_PIXEL_LIMIT = 1_500_000

    /** Swift's `rounded()` for the non-negative values used here (ties up), written out so both ends agree. */
    fun roundHalfUp(value: Double): Int = floor(value + 0.5).toInt()

    /**
     * How far the strokes are grown before erasing: about 0.08 of a glyph
     * for the antialiased edge, plus the display-to-analysis resolution ratio
     * (the mask was read on the coarser analysis grid), plus one.
     */
    fun growRadius(glyphSize: Double, resolutionRatio: Double): Int =
        max(1, roundHalfUp(0.08 * max(glyphSize, 0.0))) + roundHalfUp(max(resolutionRatio, 0.0)) + 1

    // Masks from the page analysis

    /** 1 where [labels] (a page [labelsWidth] wide) holds one of [ids], over [span]. */
    fun labelMask(labels: IntArray, labelsWidth: Int, span: MangaEraseSpan, ids: Set<Int>): ByteArray {
        val mask = ByteArray(span.width * span.height)
        val labelsHeight = if (labelsWidth > 0) labels.size / labelsWidth else 0
        for (y in 0 until span.height) {
            val py = span.y0 + y
            if (py < 0 || py >= labelsHeight) continue
            for (x in 0 until span.width) {
                val px = span.x0 + x
                if (px < 0 || px >= labelsWidth) continue
                if (labels[py * labelsWidth + px] in ids) mask[y * span.width + x] = 1
            }
        }
        return mask
    }

    /**
     * The inside of a balloon over [span]: its white area ([whiteLabel] in
     * [whiteLabels]) and everything that area encloses ([enclosed], laid over
     * [enclosedSpan], as `MangaEnclosedRegion` holds it). The outline is not inside.
     */
    fun interiorMask(
        whiteLabels: IntArray,
        labelsWidth: Int,
        span: MangaEraseSpan,
        whiteLabel: Int,
        enclosed: BooleanArray,
        enclosedSpan: MangaEraseSpan
    ): ByteArray {
        val mask = ByteArray(span.width * span.height)
        val labelsHeight = if (labelsWidth > 0) whiteLabels.size / labelsWidth else 0
        for (y in 0 until span.height) {
            val py = span.y0 + y
            if (py < 0 || py >= labelsHeight) continue
            for (x in 0 until span.width) {
                val px = span.x0 + x
                if (px < 0 || px >= labelsWidth) continue
                var inside = whiteLabels[py * labelsWidth + px] == whiteLabel
                if (!inside && px >= enclosedSpan.x0 && px < enclosedSpan.x1 && py >= enclosedSpan.y0 && py < enclosedSpan.y1) {
                    inside = enclosed[(py - enclosedSpan.y0) * enclosedSpan.width + px - enclosedSpan.x0]
                }
                if (inside) mask[y * span.width + x] = 1
            }
        }
        return mask
    }

    /**
     * Nearest-neighbour resampling by unit coordinates: [mask] covers [source]
     * of a page [sourceWidth] x [sourceHeight] big (the analysis grid); the
     * result covers [target] of the same page drawn [targetWidth] x
     * [targetHeight] big (the display grid). Each target pixel reads the
     * source pixel under its centre; outside [source] reads 0.
     */
    fun resample(
        mask: ByteArray,
        source: MangaEraseSpan,
        sourceWidth: Int,
        sourceHeight: Int,
        target: MangaEraseSpan,
        targetWidth: Int,
        targetHeight: Int
    ): ByteArray {
        val tw = target.width
        val out = ByteArray(tw * target.height)
        if (targetWidth <= 0 || targetHeight <= 0 || source.isEmpty) return out
        val columns = IntArray(tw) { -1 }
        for (tx in 0 until tw) {
            val sx = ((2 * (target.x0 + tx) + 1) * sourceWidth) / (2 * targetWidth)
            if (sx >= source.x0 && sx < source.x1) columns[tx] = sx - source.x0
        }
        for (ty in 0 until target.height) {
            val sy = ((2 * (target.y0 + ty) + 1) * sourceHeight) / (2 * targetHeight)
            if (sy < source.y0 || sy >= source.y1) continue
            val row = (sy - source.y0) * source.width
            for (tx in 0 until tw) {
                if (columns[tx] < 0) continue
                out[ty * tw + tx] = mask[row + columns[tx]]
            }
        }
        return out
    }

    /** A square maximum filter of [radius], done as two passes. */
    fun dilate(mask: ByteArray, width: Int, height: Int, radius: Int): ByteArray {
        if (radius <= 0 || width <= 0 || height <= 0) return mask
        val across = ByteArray(mask.size)
        for (y in 0 until height) {
            val row = y * width
            var last = -radius - 1
            for (x in 0 until width) {
                if (mask[row + x].toInt() == 1) last = x
                if (x - last <= radius) across[row + x] = 1
            }
            last = width + radius + 1
            for (x in width - 1 downTo 0) {
                if (mask[row + x].toInt() == 1) last = x
                if (last - x <= radius) across[row + x] = 1
            }
        }
        val out = ByteArray(mask.size)
        for (x in 0 until width) {
            var last = -radius - 1
            for (y in 0 until height) {
                if (across[y * width + x].toInt() == 1) last = y
                if (y - last <= radius) out[y * width + x] = 1
            }
            last = height + radius + 1
            for (y in height - 1 downTo 0) {
                if (across[y * width + x].toInt() == 1) last = y
                if (last - y <= radius) out[y * width + x] = 1
            }
        }
        return out
    }

    /**
     * A square minimum filter: pixels past the edge count as set, so a mask
     * running off the picture is not worn away there.
     */
    fun erode(mask: ByteArray, width: Int, height: Int, radius: Int): ByteArray {
        if (radius <= 0) return mask
        val inverted = ByteArray(mask.size) { (1 - mask[it]).toByte() }
        val grown = dilate(inverted, width, height, radius)
        return ByteArray(grown.size) { (1 - grown[it]).toByte() }
    }

    /**
     * Morphological closing (grow, then shrink back) with a square of
     * [radius]: fills notches and gaps narrower than about twice the radius.
     * Past the edge counts as unset, so a mask touching the edge is not
     * closed along it.
     */
    fun close(mask: ByteArray, width: Int, height: Int, radius: Int): ByteArray {
        if (radius <= 0 || width <= 0 || height <= 0) return mask
        val pad = radius + 1
        val pw = width + 2 * pad
        val ph = height + 2 * pad
        val padded = ByteArray(pw * ph)
        for (y in 0 until height) {
            for (x in 0 until width) padded[(y + pad) * pw + x + pad] = mask[y * width + x]
        }
        val closed = erode(dilate(padded, pw, ph, radius), pw, ph, radius)
        val out = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) out[y * width + x] = closed[(y + pad) * pw + x + pad]
        }
        return out
    }

    // Erasing

    /**
     * Erases one block of text.
     * @param image the block's part of the page at display resolution.
     * @param ink 1 for every stroke pixel to erase, furigana included, on the
     *   same grid ([labelMask] then [resample]). Grown here.
     * @param interior 1 inside the balloon or caption box ([interiorMask] then
     *   [resample]); null for text with no box round it. Nothing outside it
     *   is touched, so the outline stays.
     * @param glyphSize the source glyph size in display pixels.
     * @param resolutionRatio display pixels per analysis pixel.
     */
    fun erase(
        image: MangaRGBAImage,
        ink: ByteArray,
        interior: ByteArray?,
        glyphSize: Double,
        resolutionRatio: Double = 1.0,
        /** The most pixels rebuilt with push–pull ([PUSH_PULL_PIXEL_LIMIT]; tests pass a small one). */
        pixelLimit: Int = PUSH_PULL_PIXEL_LIMIT
    ): MangaEraseResult {
        val w = image.width
        val h = image.height
        val n = w * h
        require(ink.size == n && (interior?.size ?: n) == n) { "masks must be width * height" }
        val px = image.pixels
        val glyph = max(glyphSize, 1.0)
        val grow = growRadius(glyph, resolutionRatio)

        // Where the patch may draw. Masks resampled from the analysis grid can
        // be a pixel off at the outline, so they keep one pixel clear of it.
        val inside: ByteArray = if (interior != null) {
            val resampled = abs(resolutionRatio - 1) >= 0.001
            if (resampled) erode(interior, w, h, 1) else interior
        } else {
            ByteArray(n) { 1 }
        }

        var inkCount = 0
        var inkOutside = 0
        for (i in 0 until n) {
            if (ink[i].toInt() != 1) continue
            inkCount += 1
            if (inside[i].toInt() == 0) inkOutside += 1
        }
        val grown = dilate(ink, w, h, grow)
        val mask = ByteArray(n)
        var grownCount = 0
        var maskCount = 0
        for (i in 0 until n) {
            if (grown[i].toInt() != 1) continue
            grownCount += 1
            if (inside[i].toInt() == 1) {
                mask[i] = 1
                maskCount += 1
            }
        }

        // The background: the median of the inside around the strokes, within
        // about a glyph of them; the whole inside when that is too little.
        val ring = dilate(mask, w, h, max(3, roundHalfUp(glyph)))
        val samples = EraseIntList(min(n, 65_536))
        for (i in 0 until n) {
            if (ring[i].toInt() == 1 && mask[i].toInt() == 0 && inside[i].toInt() == 1) samples.add(i)
        }
        if (samples.size < 8) {
            samples.clear()
            for (i in 0 until n) {
                if (mask[i].toInt() == 0 && inside[i].toInt() == 1) samples.add(i)
            }
        }
        val background = if (samples.isEmpty()) {
            MangaEraseColor(255, 255, 255)
        } else {
            median(px, samples.items, samples.size)
        }

        fun distance(i: Int, c: MangaEraseColor): Int {
            val r = (px[i * 4].toInt() and 0xFF) - c.red
            val g = (px[i * 4 + 1].toInt() and 0xFF) - c.green
            val b = (px[i * 4 + 2].toInt() and 0xFF) - c.blue
            return r * r + g * g + b * b
        }

        // The ink colour: the median of the stroke pixels at least half as far
        // from the background as the farthest (the cores, not the soft edges).
        var farthest = 0
        for (i in 0 until n) {
            if (ink[i].toInt() == 1 && inside[i].toInt() == 1) farthest = max(farthest, distance(i, background))
        }
        val cores = EraseIntList(64)
        if (farthest > 0) {
            for (i in 0 until n) {
                if (ink[i].toInt() == 1 && inside[i].toInt() == 1 && distance(i, background) * 4 >= farthest) cores.add(i)
            }
        }
        val inkColor = if (!cores.isEmpty()) {
            median(px, cores.items, cores.size)
        } else {
            val luma = background.red * 299 + background.green * 587 + background.blue * 114
            if (luma >= 127_500) MangaEraseColor(0, 0, 0) else MangaEraseColor(255, 255, 255)
        }

        if (inkCount <= 0 || maskCount <= 0) {
            val issues = ArrayList<MangaEraseResult.Issue>()
            if (inkCount > 0) issues.add(MangaEraseResult.Issue.OUTSIDE)
            val measures = MangaEraseResult.Measures(
                ink = inkCount,
                outside = inkOutside,
                grown = grownCount,
                clipped = grownCount - maskCount
            )
            return MangaEraseResult(
                width = w, height = h, patch = ByteArray(n * 4), bounds = MangaEraseSpan.EMPTY,
                background = background, ink = inkColor, fill = MangaEraseResult.Fill.NONE, issues = issues,
                erasedPixels = 0, growRadius = grow, measures = measures
            )
        }

        val dr = inkColor.red - background.red
        val dg = inkColor.green - background.green
        val db = inkColor.blue - background.blue
        val contrast = sqrt((dr * dr + dg * dg + db * db).toDouble())
        // A clear stroke pixel is at least this far (squared) from the background.
        val clearAway = max(26.0, contrast * 0.2)
        val limit = (clearAway * clearAway).toInt()

        // One colour round the text when nearly every sample is within 16 of
        // the median (Koharu's first layer, as in 读屏). The grain is how far
        // the samples like the background stray from it: a few dark pixels
        // (the outline, a stray stroke) are not grain.
        var near = 0
        var grainSum = 0L
        var likeSamples = 0
        for (k in 0 until samples.size) {
            val i = samples.items[k]
            val r = abs((px[i * 4].toInt() and 0xFF) - background.red)
            val g = abs((px[i * 4 + 1].toInt() and 0xFF) - background.green)
            val b = abs((px[i * 4 + 2].toInt() and 0xFF) - background.blue)
            if (r <= 16 && g <= 16 && b <= 16) near += 1
            if (r * r + g * g + b * b <= 48 * 48) {
                likeSamples += 1
                grainSum += (r + g + b).toLong()
            }
        }
        val flat = !samples.isEmpty() && near.toLong() * 100 >= samples.size.toLong() * 97
        // The pixels right next to the erased strokes.
        var edge = 0
        var edgeOff = 0L
        var edgeLike = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                if (mask[i].toInt() != 0 || inside[i].toInt() != 1) continue
                val touching = (x > 0 && mask[i - 1].toInt() == 1) || (x + 1 < w && mask[i + 1].toInt() == 1) ||
                    (y > 0 && mask[i - w].toInt() == 1) || (y + 1 < h && mask[i + w].toInt() == 1)
                if (!touching) continue
                edge += 1
                val r = abs((px[i * 4].toInt() and 0xFF) - background.red)
                val g = abs((px[i * 4 + 1].toInt() and 0xFF) - background.green)
                val b = abs((px[i * 4 + 2].toInt() and 0xFF) - background.blue)
                edgeOff += (r + g + b).toLong()
                if (r * r + g * g + b * b <= 48 * 48) edgeLike += 1
            }
        }
        val grain = !samples.isEmpty() &&
            (grainSum * 2 > likeSamples.toLong() * 15 || (edge >= 16 && edgeOff > edge.toLong() * 24))

        val fill: MangaEraseResult.Fill
        var filled = IntArray(0)
        var smooth = IntArray(0)
        val oversized = !(flat && !grain) && n > pixelLimit
        if ((flat && !grain) || oversized) {
            fill = MangaEraseResult.Fill.FLAT
        } else {
            val unknown = ByteArray(n)
            for (i in 0 until n) {
                if (mask[i].toInt() == 1 || inside[i].toInt() == 0) unknown[i] = 1
            }
            if (flat) {
                fill = MangaEraseResult.Fill.GRAIN
                val pulled = pushPull(px, w, h, unknown, base = background, background = background, selective = true)
                filled = pulled.first
                smooth = pulled.second
            } else {
                fill = MangaEraseResult.Fill.BLENDED
                val selective = if (edge >= 16) edgeLike * 2 >= edge else likeSamples * 2 >= samples.size
                val pulled = pushPull(px, w, h, unknown, base = null, background = background, selective = selective)
                filled = pulled.first
                smooth = pulled.second
            }
        }

        val patch = ByteArray(n * 4)
        var erased = 0
        for (i in 0 until n) {
            if (mask[i].toInt() != 1) continue
            if (fill == MangaEraseResult.Fill.FLAT) {
                patch[i * 4] = background.red.toByte()
                patch[i * 4 + 1] = background.green.toByte()
                patch[i * 4 + 2] = background.blue.toByte()
            } else {
                patch[i * 4] = filled[i * 3].toByte()
                patch[i * 4 + 1] = filled[i * 3 + 1].toByte()
                patch[i * 4 + 2] = filled[i * 3 + 2].toByte()
            }
            patch[i * 4 + 3] = 255.toByte()
            erased += 1
        }

        // A soft edge: faint pixels just past the strokes (leftover
        // antialiasing, JPEG ringing) are drawn part of the way towards the
        // rebuilt background, less with every pixel out. Clear detail (a
        // screen-tone dot, the outline's own edge) is left alone.
        val feather = if (fill == MangaEraseResult.Fill.FLAT) 2 else max(2, min(3, grow / 2))
        val reached = mask.copyOf()
        for (step in 1..feather) {
            val next = dilate(mask, w, h, step)
            val alpha = (765 * (feather + 1 - step) + 2 * (feather + 1)) / (4 * (feather + 1))
            for (i in 0 until n) {
                if (next[i].toInt() != 1 || reached[i].toInt() != 0) continue
                reached[i] = 1
                if (inside[i].toInt() != 1) continue
                val model = if (fill == MangaEraseResult.Fill.FLAT) {
                    background
                } else {
                    MangaEraseColor(smooth[i * 3], smooth[i * 3 + 1], smooth[i * 3 + 2])
                }
                if (distance(i, model) >= limit) continue
                patch[i * 4] = (model.red * alpha / 255).toByte()
                patch[i * 4 + 1] = (model.green * alpha / 255).toByte()
                patch[i * 4 + 2] = (model.blue * alpha / 255).toByte()
                patch[i * 4 + 3] = alpha.toByte()
            }
        }

        // Whether it came out clean

        val issues = ArrayList<MangaEraseResult.Issue>()
        val measures = MangaEraseResult.Measures(
            ink = inkCount,
            outside = inkOutside,
            grown = grownCount,
            clipped = grownCount - maskCount
        )
        if (inkOutside > max(2, inkCount * 3 / 100)) issues.add(MangaEraseResult.Issue.OUTSIDE)
        if (interior != null && (grownCount - maskCount).toLong() * 100 > grownCount.toLong() * 35) {
            issues.add(MangaEraseResult.Issue.CLIPPED)
        }
        if (interior != null) {
            // Dark pixels in notches of the inside right by the text: the
            // outline closed over a glyph-sized gap reaches them.
            val reach = max(2, roundHalfUp(0.6 * glyph))
            val closed = close(interior, w, h, reach)
            val around = dilate(ink, w, h, max(2, roundHalfUp(glyph)))
            var intruding = 0
            for (i in 0 until n) {
                if (closed[i].toInt() == 1 && interior[i].toInt() == 0 && around[i].toInt() == 1 &&
                    distance(i, background) >= limit
                ) {
                    intruding += 1
                }
            }
            measures.intruding = intruding
            if (intruding > max(8, inkCount * 15 / 100)) issues.add(MangaEraseResult.Issue.OUTLINE)
        }
        if (fill != MangaEraseResult.Fill.BLENDED) {
            // Ink-coloured pixels left just past the erased area.
            val past = dilate(mask, w, h, feather + 1)
            var left = 0
            for (i in 0 until n) {
                if (past[i].toInt() == 1 && mask[i].toInt() == 0 && inside[i].toInt() == 1 && patch[i * 4 + 3].toInt() == 0 &&
                    distance(i, background) >= limit
                ) {
                    left += 1
                }
            }
            measures.residual = left
            if (left > max(4, inkCount * 3 / 100)) issues.add(MangaEraseResult.Issue.RESIDUAL)
        }
        if (oversized) issues.add(MangaEraseResult.Issue.OVERSIZED)

        var bx0 = w
        var by0 = h
        var bx1 = 0
        var by1 = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (patch[(y * w + x) * 4 + 3].toInt() == 0) continue
                bx0 = min(bx0, x)
                by0 = min(by0, y)
                bx1 = max(bx1, x + 1)
                by1 = max(by1, y + 1)
            }
        }
        var bounds = MangaEraseSpan(bx0, by0, bx1, by1)
        if (bounds.isEmpty) bounds = MangaEraseSpan.EMPTY
        return MangaEraseResult(
            width = w, height = h, patch = patch, bounds = bounds, background = background, ink = inkColor,
            fill = fill, issues = issues, erasedPixels = erased, growRadius = grow, measures = measures
        )
    }

    /**
     * The per-channel median of some pixels (the first [count] of [indices]):
     * the value at index count / 2 of each channel sorted, read off a histogram.
     */
    fun median(px: ByteArray, indices: IntArray, count: Int = indices.size): MangaEraseColor {
        val histograms = IntArray(768)
        for (k in 0 until count) {
            val i = indices[k]
            histograms[px[i * 4].toInt() and 0xFF] += 1
            histograms[256 + (px[i * 4 + 1].toInt() and 0xFF)] += 1
            histograms[512 + (px[i * 4 + 2].toInt() and 0xFF)] += 1
        }
        fun channel(c: Int): Int {
            var seen = 0
            for (v in 0 until 256) {
                seen += histograms[c * 256 + v]
                if (seen > count / 2) return v
            }
            return 255
        }
        return MangaEraseColor(channel(0), channel(1), channel(2))
    }

    /** Division rounded to nearest, ties away from zero, for any sign. */
    fun divideRounded(value: Int, divisor: Int): Int =
        if (value >= 0) (value + divisor / 2) / divisor else -((-value + divisor / 2) / divisor)

    /**
     * Push–pull (Gortler et al., 1996) in whole numbers: the known pixels
     * are averaged into a pyramid and pulled back down into the unknown
     * ones, a soft continuation with no visible edge. Weights are fixed
     * point ([WEIGHT_SCALE] is a fully known pixel), colours are kept times
     * the weight. With a [base] (a flat colour with grain) only the
     * difference from it is carried.
     * @param unknown 1 where the colour is rebuilt, or must not be read (past
     *   the balloon's outline).
     * @param selective known pixels unlike the background (or, with a base,
     *   far from it) count only where nothing else is near.
     * @return RGB for every pixel, three ints each: filled (known pixels as
     *   they were, unknown ones rebuilt) and smooth (the background alone,
     *   what the soft edge blends to).
     */
    fun pushPull(
        px: ByteArray,
        w0: Int,
        h0: Int,
        unknown: ByteArray,
        base: MangaEraseColor?,
        background: MangaEraseColor,
        selective: Boolean
    ): Pair<IntArray, IntArray> {
        val full = WEIGHT_SCALE
        val b0 = base?.red ?: 0
        val b1 = base?.green ?: 0
        val b2 = base?.blue ?: 0
        val widths = ArrayList<Int>().apply { add(w0) }
        val heights = ArrayList<Int>().apply { add(h0) }
        val colors = ArrayList<IntArray>()
        val weights = ArrayList<IntArray>()
        val color = IntArray(w0 * h0 * 3)
        val weight = IntArray(w0 * h0)
        for (i in 0 until w0 * h0) {
            if (unknown[i].toInt() != 0) continue
            var r = px[i * 4].toInt() and 0xFF
            var g = px[i * 4 + 1].toInt() and 0xFF
            var b = px[i * 4 + 2].toInt() and 0xFF
            val like: Boolean
            if (base != null) {
                r -= b0
                g -= b1
                b -= b2
                like = r * r + g * g + b * b <= 48 * 48
            } else {
                val dr = r - background.red
                val dg = g - background.green
                val db = b - background.blue
                like = dr * dr + dg * dg + db * db <= 48 * 48
            }
            val counted = if (!selective || like) full else 1
            weight[i] = counted
            color[i * 3] = r * counted
            color[i * 3 + 1] = g * counted
            color[i * 3 + 2] = b * counted
        }
        colors.add(color)
        weights.add(weight)
        // Pull: average down until one pixel is left.
        while (widths[widths.size - 1] > 1 || heights[heights.size - 1] > 1) {
            val fw = widths[widths.size - 1]
            val fh = heights[heights.size - 1]
            val cw = (fw + 1) / 2
            val ch = (fh + 1) / 2
            val fine = colors[colors.size - 1]
            val fineWeight = weights[weights.size - 1]
            val coarse = IntArray(cw * ch * 3)
            val coarseWeight = IntArray(cw * ch)
            for (y in 0 until ch) {
                for (x in 0 until cw) {
                    var r = 0
                    var g = 0
                    var b = 0
                    var total = 0
                    for (dy in 0 until 2) {
                        if (y * 2 + dy >= fh) continue
                        for (dx in 0 until 2) {
                            if (x * 2 + dx >= fw) continue
                            val i = (y * 2 + dy) * fw + x * 2 + dx
                            r += fine[i * 3]
                            g += fine[i * 3 + 1]
                            b += fine[i * 3 + 2]
                            total += fineWeight[i]
                        }
                    }
                    if (total <= 0) continue
                    val kept = min(full, total)
                    val i = y * cw + x
                    coarse[i * 3] = r * kept / total
                    coarse[i * 3 + 1] = g * kept / total
                    coarse[i * 3 + 2] = b * kept / total
                    coarseWeight[i] = kept
                }
            }
            colors.add(coarse)
            weights.add(coarseWeight)
            widths.add(cw)
            heights.add(ch)
        }
        // The top: a window with nothing known takes the background colour
        // (with a base, the base itself).
        val top = colors.size - 1
        if (weights[top][0] < full) {
            val missing = full - weights[top][0]
            if (base == null) {
                colors[top][0] += missing * background.red
                colors[top][1] += missing * background.green
                colors[top][2] += missing * background.blue
            }
            weights[top][0] = full
        }
        // Push: fill each level from the one above, bilinearly, the offsets in
        // quarters of a coarse pixel. Level 0 also keeps what came from above
        // for every pixel: the smooth background.
        val smoothValues = IntArray(w0 * h0 * 3)
        // (first, second, quarters towards second) for fine coordinate v.
        val mapped = IntArray(3)
        fun place(v: Int, coarseCount: Int) {
            val k = v / 2
            if (v % 2 == 0) {
                if (k == 0) {
                    mapped[0] = 0; mapped[1] = 0; mapped[2] = 0
                } else {
                    mapped[0] = k - 1; mapped[1] = min(coarseCount - 1, k); mapped[2] = 3
                }
            } else if (k >= coarseCount - 1) {
                mapped[0] = coarseCount - 1; mapped[1] = coarseCount - 1; mapped[2] = 0
            } else {
                mapped[0] = k; mapped[1] = k + 1; mapped[2] = 1
            }
        }
        if (top > 0) {
            for (level in top - 1 downTo 0) {
                val fw = widths[level]
                val fh = heights[level]
                val cw = widths[level + 1]
                val ch = heights[level + 1]
                val coarse = colors[level + 1]
                val levelColors = colors[level]
                val levelWeights = weights[level]
                for (y in 0 until fh) {
                    place(y, ch)
                    val y0 = mapped[0]
                    val y1 = mapped[1]
                    val ty = mapped[2]
                    for (x in 0 until fw) {
                        val i = y * fw + x
                        val wv = levelWeights[i]
                        if (!(wv < full || level == 0)) continue
                        place(x, cw)
                        val x0 = mapped[0]
                        val x1 = mapped[1]
                        val tx = mapped[2]
                        for (c in 0 until 3) {
                            val a = coarse[(y0 * cw + x0) * 3 + c] * (4 - tx) + coarse[(y0 * cw + x1) * 3 + c] * tx
                            val b = coarse[(y1 * cw + x0) * 3 + c] * (4 - tx) + coarse[(y1 * cw + x1) * 3 + c] * tx
                            val above = divideRounded(a * (4 - ty) + b * ty, 16)
                            if (level == 0) smoothValues[i * 3 + c] = above
                            if (wv < full) levelColors[i * 3 + c] += divideRounded((full - wv) * above, full)
                        }
                        levelWeights[i] = full
                    }
                }
            }
        } else {
            for (c in 0 until 3) smoothValues[c] = colors[0][c]
        }
        val filled = IntArray(w0 * h0 * 3)
        val smooth = IntArray(w0 * h0 * 3)
        val offsets = intArrayOf(b0, b1, b2)
        val level0 = colors[0]
        for (i in 0 until w0 * h0) {
            for (c in 0 until 3) {
                smooth[i * 3 + c] = max(0, min(255, divideRounded(smoothValues[i * 3 + c], full) + offsets[c]))
                filled[i * 3 + c] = if (unknown[i].toInt() == 0) {
                    px[i * 4 + c].toInt() and 0xFF
                } else {
                    max(0, min(255, divideRounded(level0[i * 3 + c], full) + offsets[c]))
                }
            }
        }
        return Pair(filled, smooth)
    }
}

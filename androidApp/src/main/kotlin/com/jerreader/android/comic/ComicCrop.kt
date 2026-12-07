package com.jerreader.android.comic

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import org.json.JSONObject

/**
 * The picture a word, a saved line or a sound effect keeps of where it was met
 * (2.7.0 spec 2.4): the text block's box, 15% wider on every side and kept
 * inside the page, cut from the original page (never the erased one), its long
 * side at most 640 px, JPEG quality 80.
 */
internal object ComicCrop {
    const val MARGIN = 0.15
    const val MAXIMUM_SIDE = 640
    const val JPEG_QUALITY = 80

    /** Pixel box of a crop inside a page, `right` and `bottom` exclusive. */
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
    }

    /** The crop box for [bounds] (unit coordinates, top-left origin) on a page of the given pixel size, or null when it would be a sliver. */
    fun box(bounds: ComicUnitRect, pageWidth: Int, pageHeight: Int): Box? {
        if (pageWidth <= 0 || pageHeight <= 0) return null
        val padX = bounds.width * MARGIN
        val padY = bounds.height * MARGIN
        val left = ((bounds.x - padX).coerceIn(0.0, 1.0) * pageWidth).toInt()
        val top = ((bounds.y - padY).coerceIn(0.0, 1.0) * pageHeight).toInt()
        val right = ((bounds.x + bounds.width + padX).coerceIn(0.0, 1.0) * pageWidth).toInt().coerceAtMost(pageWidth)
        val bottom = ((bounds.y + bounds.height + padY).coerceIn(0.0, 1.0) * pageHeight).toInt().coerceAtMost(pageHeight)
        if (right - left < 2 || bottom - top < 2) return null
        return Box(left, top, right, bottom)
    }

    /** The size a [width] x [height] crop is stored at: unchanged, or its long side brought to [MAXIMUM_SIDE]. */
    fun storedSize(width: Int, height: Int): Pair<Int, Int> {
        val side = maxOf(width, height)
        if (side <= MAXIMUM_SIDE) return width to height
        val factor = MAXIMUM_SIDE.toDouble() / side
        return maxOf((width * factor).toInt(), 1) to maxOf((height * factor).toInt(), 1)
    }

    /** `{"x":0.12,"y":0.30,"w":0.10,"h":0.25}`, relative to the whole page, top-left origin. */
    fun regionJson(bounds: ComicUnitRect): String = JSONObject()
        .put("x", bounds.x).put("y", bounds.y).put("w", bounds.width).put("h", bounds.height)
        .toString()

    /** The region a [regionJson] names, or null when it is not one. */
    fun region(json: String?): ComicUnitRect? = runCatching {
        val o = JSONObject(json ?: return null)
        ComicUnitRect(o.getDouble("x"), o.getDouble("y"), o.getDouble("w"), o.getDouble("h"))
    }.getOrNull()

    /** The JPEG of [bounds] cut from [page]; null if the box is a sliver. Call off the main thread. */
    fun jpeg(page: Bitmap, bounds: ComicUnitRect): ByteArray? {
        val box = box(bounds, page.width, page.height) ?: return null
        val cut = Bitmap.createBitmap(page, box.left, box.top, box.width, box.height)
        val (width, height) = storedSize(cut.width, cut.height)
        val scaled = if (width == cut.width && height == cut.height) cut else Bitmap.createScaledBitmap(cut, width, height, true)
        return try {
            ByteArrayOutputStream().use { output ->
                scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
                output.toByteArray()
            }
        } finally {
            if (scaled !== cut) scaled.recycle()
            if (cut !== page) cut.recycle()
        }
    }
}

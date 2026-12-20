package com.jerreader.android.comic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.icu.text.BreakIterator
import android.icu.util.ULocale
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.manga.MangaEraseColor
import com.jerreader.shared.manga.MangaEraseSpan
import com.jerreader.shared.manga.MangaPageEraser
import com.jerreader.shared.manga.MangaPageTypesetter
import com.jerreader.shared.manga.MangaRGBAImage
import com.jerreader.shared.manga.MangaTypesetGlyph
import com.jerreader.shared.manga.MangaTypesetRect
import com.jerreader.shared.manga.MangaTypesetRequest
import com.jerreader.shared.manga.MangaTypesetResult
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * One translated block of a page (2.5.0): its text erased and the translation
 * set in its place, as a small picture laid over the page where [unit] says.
 * The page picture itself is never changed.
 */
internal class ComicPageTranslationTile(
    /** The block's [ComicPageBlockKey]. */
    val key: String,
    val image: ImageBitmap,
    /** Where it lies on the page, unit coordinates. */
    val unit: ComicUnitRect,
    /** Whether the text came off cleanly (none pressed against the outline, nothing left behind). */
    val clean: Boolean,
    /**
     * Where the translation's own glyphs lie on the page, unit coordinates;
     * the card's highlight goes round it in 译文. Null when nothing was set.
     */
    val textUnit: ComicUnitRect? = null
)

/**
 * Draws [ComicPageTranslationTile]s, as the iOS probe
 * (kept outside the repository) and iOS reader do: the masks
 * taken when the page was read are resampled onto the page picture, the text
 * is erased by the shared [MangaPageEraser], the translation laid out by the
 * shared [MangaPageTypesetter] with this font's real widths, and drawn
 * glyph by glyph with simplified Chinese forms. Vertical punctuation uses the
 * presentation form the typesetter chose when the font has it, otherwise the
 * typesetter's fallback (turned, or moved up and right).
 */
internal object ComicPageTranslationRenderer {
    /** The ideographic em box sits 0.88 em above the baseline and 0.12 below: its middle is 0.38 em above. */
    private const val EM_BOX_MIDDLE = 0.38f

    fun render(
        page: Bitmap,
        scan: ComicPageScan,
        erase: ComicEraseSnapshot,
        key: String,
        text: String,
        target: LanguageCode
    ): ComicPageTranslationTile? {
        val displayWidth = page.width
        val displayHeight = page.height
        val analysisWidth = scan.analysisWidth
        val analysisHeight = scan.analysisHeight
        if (displayWidth <= 0 || displayHeight <= 0 || analysisWidth <= 0 || analysisHeight <= 0) return null
        val span = erase.span
        // The same part of the page picture, its far edges rounded out.
        val region = MangaEraseSpan(
            x0 = (span.x0.toLong() * displayWidth / analysisWidth).toInt(),
            y0 = (span.y0.toLong() * displayHeight / analysisHeight).toInt(),
            x1 = min(displayWidth.toLong(), (span.x1.toLong() * displayWidth + analysisWidth - 1) / analysisWidth).toInt(),
            y1 = min(displayHeight.toLong(), (span.y1.toLong() * displayHeight + analysisHeight - 1) / analysisHeight).toInt()
        )
        if (region.isEmpty) return null
        val width = region.width
        val height = region.height
        val ink = MangaPageEraser.resample(
            erase.ink, span, analysisWidth, analysisHeight, region, displayWidth, displayHeight
        )
        val interior = MangaPageEraser.resample(
            erase.interior, span, analysisWidth, analysisHeight, region, displayWidth, displayHeight
        )
        val argb = IntArray(width * height)
        page.getPixels(argb, 0, width, region.x0, region.y0, width, height)
        val rgba = ByteArray(width * height * 4)
        for (index in argb.indices) {
            val color = argb[index]
            val at = index * 4
            rgba[at] = (color shr 16 and 0xFF).toByte()
            rgba[at + 1] = (color shr 8 and 0xFF).toByte()
            rgba[at + 2] = (color and 0xFF).toByte()
            rgba[at + 3] = 0xFF.toByte()
        }
        val ratio = displayWidth.toDouble() / analysisWidth
        val glyph = erase.em * ratio
        val erased = MangaPageEraser.erase(
            MangaRGBAImage(width, height, rgba),
            ink = ink,
            interior = interior,
            glyphSize = glyph,
            resolutionRatio = ratio
        )

        val vertical = erase.isVertical
        val samples = max(8, min(96, (if (vertical) width else height) / 3))
        val profile = MangaPageTypesetter.profile(
            interior,
            width,
            height,
            vertical,
            samples,
            originX = region.x0.toDouble(),
            originY = region.y0.toDouble()
        )
        val source = erase.textBounds
        val request = MangaTypesetRequest(
            text = text,
            vertical = vertical,
            frame = MangaTypesetRect(region.x0.toDouble(), region.y0.toDouble(), width.toDouble(), height.toDouble()),
            profile = profile,
            sourceGlyphSize = glyph,
            preferredBreaks = wordStarts(text, target),
            sourceBounds = MangaTypesetRect(
                source.minX * ratio,
                source.minY * ratio,
                source.width * ratio,
                source.height * ratio
            )
        )
        val measuring = textPaint(target).apply { textSize = MEASURE_SIZE }
        val result = MangaPageTypesetter.layout(request) { piece -> measuring.measureText(piece) / MEASURE_SIZE.toDouble() }

        val tile = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        // The patch is premultiplied RGBA, the bitmap's own layout.
        val patch = if (erased.clean) erased.patch else solidInterior(erased.patch, interior, erased.background)
        tile.copyPixelsFromBuffer(ByteBuffer.wrap(patch))
        val canvas = Canvas(tile)
        canvas.translate(-region.x0.toFloat(), -region.y0.toFloat())
        val lettering = erased.ink.forTranslation(erased.background)
        val paint = textPaint(target).apply { color = Color.rgb(lettering.red, lettering.green, lettering.blue) }
        drawResult(canvas, result, paint)
        val textBox = textBounds(result, paint)
        return ComicPageTranslationTile(
            key = key,
            image = tile.asImageBitmap(),
            unit = ComicUnitRect(
                region.x0.toDouble() / displayWidth,
                region.y0.toDouble() / displayHeight,
                width.toDouble() / displayWidth,
                height.toDouble() / displayHeight
            ),
            clean = erased.clean,
            textUnit = textBox?.let { bounds ->
                ComicUnitRect(
                    bounds.left.toDouble() / displayWidth,
                    bounds.top.toDouble() / displayHeight,
                    bounds.width().toDouble() / displayWidth,
                    bounds.height().toDouble() / displayHeight
                )
            }
        )
    }

    /**
     * The box [drawResult] sets the translation in, page pixels: each glyph's
     * em box (a row or turned word squeezed to its room, as drawn); null when
     * nothing is set.
     */
    private fun textBounds(result: MangaTypesetResult, paint: Paint): RectF? {
        val size = result.fontSize.toFloat()
        if (size <= 0f || result.glyphs.isEmpty()) return null
        paint.textSize = size
        val half = size / 2f
        val bounds = RectF()
        for (glyph in result.glyphs) {
            val measured = if (glyph.text.isEmpty()) 0f else paint.measureText(glyph.text)
            // Half the glyph's box across and down.
            val (halfWidth, halfHeight) = when (glyph.kind) {
                MangaTypesetGlyph.Kind.UPRIGHT -> half to half
                MangaTypesetGlyph.Kind.TATE_CHU_YOKO -> min(measured, size * 0.98f) / 2f to half
                MangaTypesetGlyph.Kind.ROTATED -> half to min(measured, glyph.room.toFloat()) / 2f
                MangaTypesetGlyph.Kind.LINE -> min(measured, glyph.room.toFloat()) / 2f to half
            }
            val x = glyph.x.toFloat()
            val y = glyph.y.toFloat()
            bounds.union(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight)
        }
        return bounds.takeUnless { it.isEmpty }
    }

    private const val MEASURE_SIZE = 100f

    /**
     * A block whose text did not come off cleanly (pressed against the
     * outline, something left behind): the whole inside of its balloon is
     * filled with the colour the text sat on, opaque, and the translation set
     * on that (2.5.0, as iOS). The outline, outside the inside, stays the
     * page's own. [patch] is premultiplied RGBA; opaque pixels need no
     * premultiplying.
     */
    private fun solidInterior(patch: ByteArray, interior: ByteArray, background: MangaEraseColor): ByteArray {
        val filled = patch.copyOf()
        val red = background.red.coerceIn(0, 255).toByte()
        val green = background.green.coerceIn(0, 255).toByte()
        val blue = background.blue.coerceIn(0, 255).toByte()
        val count = minOf(interior.size, filled.size / 4)
        for (index in 0 until count) {
            if (interior[index].toInt() == 0) continue
            val at = index * 4
            filled[at] = red
            filled[at + 1] = green
            filled[at + 2] = blue
            filled[at + 3] = 0xFF.toByte()
        }
        return filled
    }

    /** Simplified Chinese forms for a Chinese translation (the default), Japanese ones for Japanese. */
    private fun textLocale(target: LanguageCode): Locale =
        if (target == LanguageCode.JAPANESE) Locale.JAPANESE else Locale.SIMPLIFIED_CHINESE

    private fun textPaint(target: LanguageCode) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textLocale = textLocale(target)
    }

    /**
     * Where the translation's words start, in code points (the typesetter
     * counts characters as Unicode scalars, as iOS): ICU's word boundaries.
     */
    fun wordStarts(text: String, target: LanguageCode): Set<Int> {
        if (text.isEmpty()) return emptySet()
        val locale = when (target) {
            LanguageCode.JAPANESE -> ULocale.JAPANESE
            LanguageCode.ENGLISH -> ULocale.ENGLISH
            else -> ULocale.SIMPLIFIED_CHINESE
        }
        val iterator = BreakIterator.getWordInstance(locale)
        iterator.setText(text)
        val starts = HashSet<Int>()
        var boundary = iterator.first()
        while (boundary != BreakIterator.DONE) {
            starts += text.codePointCount(0, boundary)
            boundary = iterator.next()
        }
        return starts
    }

    private fun drawResult(canvas: Canvas, result: MangaTypesetResult, paint: Paint) {
        val size = result.fontSize.toFloat()
        if (size <= 0f) return
        paint.textSize = size
        for (glyph in result.glyphs) {
            val x = glyph.x.toFloat()
            val y = glyph.y.toFloat()
            when (glyph.kind) {
                MangaTypesetGlyph.Kind.UPRIGHT -> {
                    if (glyph.text == glyph.original || paint.hasGlyph(glyph.text)) {
                        draw(canvas, paint, glyph.text, size, x, y)
                    } else {
                        when (glyph.fallback) {
                            MangaTypesetGlyph.Fallback.ROTATE ->
                                draw(canvas, paint, glyph.original, size, x, y, rotated = true)
                            MangaTypesetGlyph.Fallback.SHIFT_UP_RIGHT ->
                                draw(canvas, paint, glyph.original, size, x + 0.5f * size, y - 0.5f * size)
                            MangaTypesetGlyph.Fallback.UPRIGHT, MangaTypesetGlyph.Fallback.NONE ->
                                draw(canvas, paint, glyph.original, size, x, y)
                        }
                    }
                }
                MangaTypesetGlyph.Kind.TATE_CHU_YOKO -> draw(canvas, paint, glyph.text, size, x, y, room = size * 0.98f)
                MangaTypesetGlyph.Kind.ROTATED ->
                    draw(canvas, paint, glyph.text, size, x, y, rotated = true, room = glyph.room.toFloat())
                MangaTypesetGlyph.Kind.LINE -> draw(canvas, paint, glyph.text, size, x, y, room = glyph.room.toFloat())
            }
        }
    }

    /**
     * Draws [text] with its em box centred on ([x], [y]), turned a quarter
     * clockwise when [rotated], squeezed along its own line to [room] when
     * the font sets it wider.
     */
    private fun draw(
        canvas: Canvas,
        paint: Paint,
        text: String,
        size: Float,
        x: Float,
        y: Float,
        rotated: Boolean = false,
        room: Float? = null
    ) {
        if (text.isEmpty()) return
        val width = paint.measureText(text)
        val squeeze = if (room != null && width > room && width > 0f) room / width else 1f
        canvas.save()
        canvas.translate(x, y)
        if (rotated) canvas.rotate(90f)
        if (squeeze != 1f) canvas.scale(squeeze, 1f)
        canvas.drawText(text, -width / 2f, EM_BOX_MIDDLE * size, paint)
        canvas.restore()
    }
}

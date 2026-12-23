package com.jerreader.shared.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.text.vertical.VerticalTextLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

private data class PlateKey(
    val id: String, val title: String, val art: SpineArt, val width: Int, val height: Int,
    val density: Float, val theme: StoreTheme, val dark: Boolean
)

private val plates = object : LruCache<PlateKey, Bitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: PlateKey, value: Bitmap) = value.allocationByteCount
}

@Composable
internal actual fun SpinePlate(slot: ShelfSlot, column: HomeColumnContent) {
    val d = LocalDensity.current.density
    val palette = jerreaderPalette
    val spec = PlateKey(slot.book.id, slot.book.title, slot.art, max(1, (slot.width * d).roundToInt()),
        max(1, (slot.height * d).roundToInt()), d, palette.store.theme, palette.isDark)
    key(spec) {
        val hit = remember { plates.get(spec) }
        val image by produceState(hit) {
            if (hit == null) value = withContext(Dispatchers.Default) {
                plates.get(spec) ?: spec.render().also { plates.put(spec, it) }
            }
        }
        val shape = Modifier.fillMaxSize().clip(RoundedCornerShape(JerreaderRadius.spine))
        val result = image
        if (result == null) Spacer(shape.background(androidx.compose.ui.graphics.Color(slot.art.base or Color.BLACK)))
        else Image(remember(result) { result.asImageBitmap() }, null, shape, contentScale = ContentScale.FillBounds)
    }
}

private fun PlateKey.render(): Bitmap {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val d = density
    val w = width.toFloat()
    val h = height.toFloat()
    val finish = art.pages % 3
    canvas.drawColor(art.base or Color.BLACK)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.shader = LinearGradient(0f, 0f, w, 0f, intArrayOf(0x61000000,
        if (finish == 2) 0x47ffffff else 0x1cffffff, 0, 0, 0x59000000),
        floatArrayOf(0f, .13f, .27f, .73f, 1f), Shader.TileMode.CLAMP)
    canvas.drawRect(0f, 0f, w, h, paint)
    paint.shader = null
    if (finish != 2) {
        paint.color = 0x14ffffff
        paint.strokeWidth = .45f * d
        var y = 0f
        while (y < h) {
            canvas.drawLine(0f, y, w, y + if (finish == 0) 0f else 3 * d, paint)
            y += if (finish == 0) 2 * d else 4 * d
        }
    }
    paint.color = art.band or Color.BLACK
    for ((up, thick) in listOf(20 to 2, 16 to 6, 8 to 1)) {
        canvas.drawRect(0f, h - up * d, w, h - (up - thick) * d, paint)
    }
    if (title.isBlank()) return bitmap
    val latin = title.none { it.code >= 0x2e80 }
    val size = (if (w < 20 * d) 10f else 11.5f) * d
    val space = max(10 * d, h - 45 * d)
    val count = title.codePointCount(0, title.length)
    val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = art.ink or Color.BLACK
        textLocale = Locale.JAPANESE
        typeface = Typeface.SERIF
        textSize = (space / (count * if (latin) .58f else 1f)).coerceIn(size * .8f, size)
    }
    canvas.translate(0f, 15 * d)
    if (latin) {
        canvas.translate(w / 2, 0f)
        canvas.rotate(90f)
        val line = TextUtils.ellipsize(title, text, space, TextUtils.TruncateAt.END).toString()
        canvas.drawText(line, 0f, -(text.ascent() + text.descent()) / 2, text)
    } else {
        val n = max(1, (space / text.textSize).toInt())
        val line = if (count <= n) title else title.substring(0, title.offsetByCodePoints(0, n - 1)) + "…"
        val layout = VerticalTextLayout(line, 0, line.length, text, space)
        if (layout.lineCount > 0) layout.draw(canvas, (w + layout.getLineWidth(0)) / 2, 0f, 0, 1)
    }
    return bitmap
}

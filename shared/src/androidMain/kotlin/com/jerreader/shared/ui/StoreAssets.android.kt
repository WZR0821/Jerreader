package com.jerreader.shared.ui

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

private data class SceneRequest(val name: String, val size: IntSize, val veil: List<Int>)

/** Pages share this result with their pinned header. Only the visible theme
 * needs a decoded source. The veil is composited once off the UI thread. */
private object SceneCache {
    private var source: Pair<Pair<String, Int>, Bitmap>? = null
    private var composite: Pair<SceneRequest, ImageBitmap>? = null
    private var desk: Pair<SceneRequest, ImageBitmap>? = null

    @Synchronized
    fun load(assets: AssetManager, request: SceneRequest, isDesk: Boolean): ImageBitmap {
        val cached = if (isDesk) desk else composite
        if (cached?.first == request) return cached.second
        val (name, size, veil) = request
        val width = size.width
        val height = size.height
        val key = name to max(width, height)
        val image = source?.takeIf { !isDesk && it.first == key }?.second
            ?: decode(assets, "Storefront/$name.jpg", key.second).also { if (!isDesk) source = key to it }
        if (veil.isEmpty()) {
            val result = image.asImageBitmap()
            if (isDesk) desk = request to result
            return result
        }
        val scale = max(width.toFloat() / image.width, height.toFloat() / image.height)
        val x = ((width - image.width * scale) / 2).roundToInt()
        val y = ((height - image.height * scale) / 2).roundToInt()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawBitmap(image, null, Rect(x, y, width - x, height - y), Paint(Paint.FILTER_BITMAP_FLAG))
        val paint = Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, height.toFloat(), veil.first(), veil.last(), Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        return bitmap.asImageBitmap().also { composite = request to it }
    }

    private val thumbnails = mutableMapOf<String, ImageBitmap>()

    @Synchronized
    fun thumbnail(assets: AssetManager, name: String): ImageBitmap = thumbnails.getOrPut(name) {
        decode(assets, "Storefront/$name.jpg", 288).asImageBitmap()
    }

    private fun decode(assets: AssetManager, path: String, limit: Int): Bitmap {
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(assets, path)) { decoder, info, _ ->
                val size = info.size
                val factor = minOf(1f, limit.toFloat() / max(size.width, size.height))
                decoder.setTargetSize(max(1, (size.width * factor).roundToInt()), max(1, (size.height * factor).roundToInt()))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        assets.open(path).use { BitmapFactory.decodeStream(it, null, opts) }
        opts.inJustDecodeBounds = false
        while (max(opts.outWidth, opts.outHeight) / max(1, opts.inSampleSize) > limit) {
            opts.inSampleSize = max(1, opts.inSampleSize) * 2
        }
        return assets.open(path).use { BitmapFactory.decodeStream(it, null, opts) } ?: throw IOException(path)
    }
}

@Composable
fun StoreThumbnail(choice: JerreaderAccent, modifier: androidx.compose.ui.Modifier) {
    val assets = LocalContext.current.assets
    val dark = jerreaderPalette.isDark
    val p = StoreTokens.palette(choice.storefront, dark)
    val name = p.asset + "_scene_phone_" + if (dark) "dark" else "light"
    val thumb by produceState<ImageBitmap?>(null, name) {
        value = withContext(Dispatchers.IO) { SceneCache.thumbnail(assets, name) }
    }
    thumb?.let {
        androidx.compose.foundation.Image(it, null, modifier, contentScale = androidx.compose.ui.layout.ContentScale.Crop)
    }
}

@Composable
internal actual fun storeImage(p: StorePalette, dark: Boolean, desk: Boolean, home: Boolean): ImageBitmap? {
    val assets = LocalContext.current.assets
    val size = LocalWindowInfo.current.containerSize
    val device = if (with(androidx.compose.ui.platform.LocalDensity.current) { size.width.toDp().value >= 600 }) "tablet" else "phone"
    val name = listOf(p.asset, if (desk) "desk" else "scene", device, if (dark) "dark" else "light").joinToString("_")
    val request = SceneRequest(name, size, if (home || desk) emptyList() else p.veil.map { it.toArgb() })
    val state by produceState<Pair<SceneRequest, ImageBitmap>?>(null, request) {
        if (size.width > 0 && size.height > 0) {
            value = try {
                request to withContext(Dispatchers.IO) { SceneCache.load(assets, request, desk) }
            } catch (_: IOException) { null }
        }
    }
    return state?.takeIf { it.first == request }?.second
}

private object Tiles {
    private val images = mutableMapOf<String, ImageBitmap>()
    @Synchronized
    fun tile(assets: AssetManager, name: String) = images.getOrPut(name) {
        assets.open("Storefront/$name.png").use { requireNotNull(BitmapFactory.decodeStream(it)).asImageBitmap() }
    }
}

@Composable
internal actual fun storeTile(name: String): ImageBitmap? {
    if (name.isEmpty()) return null
    val assets = LocalContext.current.assets
    val tile by produceState<ImageBitmap?>(null, name) {
        value = withContext(Dispatchers.IO) { Tiles.tile(assets, name) }
    }
    return tile
}

@Composable
internal actual fun storeGlyphs(theme: String): Map<String, String> {
    val assets = LocalContext.current.assets
    val fonts = remember(assets) {
        JSONObject(assets.open("Storefront/titles.json").bufferedReader().use { it.readText() }).getJSONObject("themes")
    }
    return remember(fonts, theme) {
        val glyphs = fonts.getJSONObject(theme).getJSONObject("glyphs")
        glyphs.keys().asSequence().associateWith { glyphs.getJSONObject(it).getString("d") }
    }
}

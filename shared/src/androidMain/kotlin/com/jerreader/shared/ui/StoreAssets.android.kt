package com.jerreader.shared.ui

import androidx.compose.foundation.background
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import androidx.compose.runtime.key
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

private data class SceneRequest(val name: String, val size: IntSize, val veil: List<Int>, val desk: Boolean) {
    val sourceKey = name to max(size.width, size.height)
}

/** Publish the key and its image together. Only background decoders take the lock. */
internal class StoreAssetSlot<K : Any, V : Any> {
    @Volatile private var current: Pair<K, V>? = null

    fun peek(key: K): V? = current?.takeIf { it.first == key }?.second

    @Synchronized
    fun load(key: K, decode: () -> V): V = peek(key) ?: decode().also { current = key to it }
}

/** A hit needs neither a placeholder nor a coroutine. Keep the result for this
 * composition even if a different window later replaces the shared cache entry. */
@Composable
private fun <T : Any> storeAsset(request: Any, peek: () -> T?, load: () -> T): T? = key(request) {
    remember { peek() } ?: produceState<T?>(null) {
        value = try {
            withContext(Dispatchers.IO) { load() }
        } catch (_: IOException) { null }
    }.value
}

/** Pages share this result with their pinned header. Only the visible theme
 * needs a decoded source. The veil is composited once off the UI thread. */
private object SceneCache {
    private class Scene(val bitmap: Bitmap) {
        val image = bitmap.asImageBitmap()
    }
    private val source = StoreAssetSlot<Pair<String, Int>, Scene>()
    private val composite = StoreAssetSlot<SceneRequest, ImageBitmap>()
    private val desk = StoreAssetSlot<SceneRequest, ImageBitmap>()

    fun peek(request: SceneRequest): ImageBitmap? = when {
        request.desk -> desk.peek(request)
        request.veil.isEmpty() -> source.peek(request.sourceKey)?.image
        else -> composite.peek(request)
    }

    fun load(assets: AssetManager, request: SceneRequest): ImageBitmap {
        val path = "Storefront/${request.name}.jpg"
        val limit = request.sourceKey.second
        if (request.desk) return desk.load(request) { decode(assets, path, limit).asImageBitmap() }
        fun scene() = source.load(request.sourceKey) { Scene(decode(assets, path, limit)) }
        if (request.veil.isEmpty()) return scene().image
        return composite.load(request) { compose(scene().bitmap, request.size, request.veil) }
    }

    private fun compose(image: Bitmap, size: IntSize, veil: List<Int>): ImageBitmap {
        val width = size.width
        val height = size.height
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
        return bitmap.asImageBitmap()
    }

    private val thumbnails = ConcurrentHashMap<String, ImageBitmap>()

    fun cachedThumbnail(name: String) = thumbnails[name]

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
    if (p.plain) {
        // Match iOS: leave the top corner clear for the selection checkmark.
        androidx.compose.foundation.Canvas(modifier.background(p.canvas)) {
            val w = size.width / 78f
            val h = size.height / 125f
            fun tile(x: Int, y: Int, width: Int, height: Int, color: androidx.compose.ui.graphics.Color,
                     radius: Float = 1.5f) {
                drawRoundRect(color, Offset(x * w, y * h), Size(width * w, height * h),
                    CornerRadius(radius * minOf(w, h)))
            }
            tile(6, 25, 66, 31, p.homePaper, 4f)
            tile(10, 29, 16, 23, p.accent)
            tile(30, 31, 31, 3, p.text)
            tile(30, 38, 22, 2, p.secondaryText)
            tile(30, 47, 35, 2, p.separator)
            tile(30, 47, 15, 2, p.accent)
            val inks = listOf(p.gold, p.success, p.accent, p.danger)
            repeat(2) { row ->
                val top = 61 + row * 31
                tile(6, top, 15, 2, p.text)
                repeat(4) { index ->
                    tile(6 + index * 17, top + 5, 14, 21, inks[(index + row * 2) % 4])
                }
            }
        }
        return
    }
    val name = p.asset + "_scene_phone_" + if (dark) "dark" else "light"
    val thumb = storeAsset(name, { SceneCache.cachedThumbnail(name) }) {
        SceneCache.thumbnail(assets, name)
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
    if (size.width <= 0 || size.height <= 0) return null
    val request = SceneRequest(name, size, if (home || desk) emptyList() else p.veil.map { it.toArgb() }, desk)
    return storeAsset(request, { SceneCache.peek(request) }) { SceneCache.load(assets, request) }
}

private object Tiles {
    private val images = ConcurrentHashMap<String, ImageBitmap>()
    fun peek(name: String) = images[name]

    @Synchronized
    fun tile(assets: AssetManager, name: String) = images.getOrPut(name) {
        assets.open("Storefront/$name.png").use { requireNotNull(BitmapFactory.decodeStream(it)).asImageBitmap() }
    }
}

@Composable
internal actual fun storeTile(name: String): ImageBitmap? {
    if (name.isEmpty()) return null
    val assets = LocalContext.current.assets
    return storeAsset(name, { Tiles.peek(name) }) { Tiles.tile(assets, name) }
}

private val signs = StoreAssetSlot<Unit, Map<String, Map<String, String>>>()

@Composable
internal actual fun storeGlyphs(theme: String): Map<String, String>? {
    val assets = LocalContext.current.assets
    val fonts = storeAsset(Unit, { signs.peek(Unit) }) {
        signs.load(Unit) {
            try {
                val themes = JSONObject(assets.open("Storefront/titles.json").bufferedReader().use { it.readText() })
                    .getJSONObject("themes")
                themes.keys().asSequence().associateWith { name ->
                    val glyphs = themes.getJSONObject(name).getJSONObject("glyphs")
                    glyphs.keys().asSequence().associateWith { glyphs.getJSONObject(it).getString("d") }
                }
            } catch (_: IOException) {
                emptyMap()
            } catch (_: org.json.JSONException) {
                emptyMap()
            }
        }
    }
    return fonts?.let { it[theme].orEmpty() }
}

/** Warm the two slots used by the next theme before taking the old shot. */
suspend fun prewarmStore(assets: AssetManager, choice: JerreaderAccent, dark: Boolean, size: IntSize, tablet: Boolean) {
    if (size.width < 1 || size.height < 1) return
    val next = StoreTokens.palette(choice.storefront, dark)
    // 原生 ships no artwork.
    if (next.plain) return
    withContext(Dispatchers.IO) {
        for (desk in listOf(false, true)) {
            val name = listOf(next.asset, if (desk) "desk" else "scene", if (tablet) "tablet" else "phone",
                if (dark) "dark" else "light").joinToString("_")
            SceneCache.load(assets, SceneRequest(name, size, if (desk) emptyList() else next.veil.map { it.toArgb() }, desk))
        }
    }
}

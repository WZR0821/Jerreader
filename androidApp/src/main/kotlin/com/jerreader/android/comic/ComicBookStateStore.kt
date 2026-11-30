package com.jerreader.android.comic

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Which way a comic's pages turn (2.2.0), as iOS `ComicReadingDirection`. */
enum class ComicReadingDirection(val storageValue: String, val title: String) {
    RIGHT_TO_LEFT("comic-rtl", "从右往左（日漫）"),
    LEFT_TO_RIGHT("comic-ltr", "从左往右");

    companion object {
        fun fromStorage(value: String?): ComicReadingDirection? = entries.firstOrNull { it.storageValue == value }

        /** Right to left for Japanese and for comics of unknown language. */
        fun fallback(language: String?): ComicReadingDirection {
            val tag = language?.lowercase().orEmpty()
            return if (tag.isEmpty() || tag.startsWith("ja")) RIGHT_TO_LEFT else LEFT_TO_RIGHT
        }

        /**
         * What the file says first (`<Manga>` of a CBZ, the page progression
         * of a MOBI/AZW3): true is right to left, false left to right; only
         * when it says nothing does the language decide, as on iOS.
         */
        fun resolved(rightToLeft: Boolean?, language: String?): ComicReadingDirection = when (rightToLeft) {
            true -> RIGHT_TO_LEFT
            false -> LEFT_TO_RIGHT
            null -> fallback(language)
        }
    }
}

/** A rectangle in unit coordinates of a page (0…1, origin top-left). */
data class ComicUnitRect(val x: Double, val y: Double, val width: Double, val height: Double) {
    fun contains(pointX: Double, pointY: Double): Boolean =
        pointX >= x && pointX <= x + width && pointY >= y && pointY <= y + height

    /** The same block found twice: intersection-over-union >= 0.5 avoids swallowing nested boxes. */
    fun matches(other: ComicUnitRect): Boolean {
        val left = maxOf(x, other.x)
        val top = maxOf(y, other.y)
        val right = minOf(x + width, other.x + other.width)
        val bottom = minOf(y + height, other.y + other.height)
        if (right <= left || bottom <= top) return false
        val inter = (right - left) * (bottom - top)
        val union = width * height + other.width * other.height - inter
        if (union <= 0) return false
        return inter / union >= 0.5
    }

    fun toJson(): JSONObject = JSONObject().put("x", x).put("y", y).put("width", width).put("height", height)

    companion object {
        fun fromJson(json: JSONObject) = ComicUnitRect(
            json.getDouble("x"), json.getDouble("y"), json.getDouble("width"), json.getDouble("height")
        )
    }
}

/**
 * What the reader taught Jerreader about one comic: the direction the file
 * declared and the one they chose, the boxes that are not text, and corrected
 * readings. In the app's own files, never in the book; iOS keeps the same
 * fields (the declared direction there lives on the book's record).
 */
data class ComicBookState(
    val detectedDirection: ComicReadingDirection? = null,
    val directionOverride: ComicReadingDirection? = null,
    val notText: Map<Int, List<ComicUnitRect>> = emptyMap(),
    val corrections: Map<Int, List<Pair<ComicUnitRect, String>>> = emptyMap()
) {
    val hasLearnedChanges: Boolean
        get() = notText.values.any { it.isNotEmpty() } || corrections.values.any { it.isNotEmpty() }
    fun isNotText(page: Int, bounds: ComicUnitRect): Boolean =
        notText[page].orEmpty().any { it.matches(bounds) }

    fun correction(page: Int, bounds: ComicUnitRect): String? =
        corrections[page].orEmpty().lastOrNull { it.first.matches(bounds) }?.second

    fun direction(language: String?): ComicReadingDirection =
        directionOverride ?: detectedDirection ?: ComicReadingDirection.fallback(language)

    fun toJson(): JSONObject {
        val json = JSONObject()
        detectedDirection?.let { json.put("detectedDirection", it.storageValue) }
        directionOverride?.let { json.put("directionOverride", it.storageValue) }
        json.put("notText", JSONObject().apply {
            notText.forEach { (page, rects) -> put(page.toString(), JSONArray(rects.map { it.toJson() })) }
        })
        json.put("corrections", JSONObject().apply {
            corrections.forEach { (page, items) ->
                put(page.toString(), JSONArray(items.map { (rect, text) -> JSONObject().put("bounds", rect.toJson()).put("text", text) }))
            }
        })
        return json
    }

    companion object {
        fun fromJson(json: JSONObject): ComicBookState {
            val notText = mutableMapOf<Int, List<ComicUnitRect>>()
            json.optJSONObject("notText")?.let { pages ->
                pages.keys().forEach { key ->
                    val array = pages.getJSONArray(key)
                    notText[key.toInt()] = List(array.length()) { ComicUnitRect.fromJson(array.getJSONObject(it)) }
                }
            }
            val corrections = mutableMapOf<Int, List<Pair<ComicUnitRect, String>>>()
            json.optJSONObject("corrections")?.let { pages ->
                pages.keys().forEach { key ->
                    val array = pages.getJSONArray(key)
                    corrections[key.toInt()] = List(array.length()) {
                        val item = array.getJSONObject(it)
                        ComicUnitRect.fromJson(item.getJSONObject("bounds")) to item.getString("text")
                    }
                }
            }
            return ComicBookState(
                detectedDirection = ComicReadingDirection.fromStorage(json.optString("detectedDirection", "")),
                directionOverride = ComicReadingDirection.fromStorage(json.optString("directionOverride", "")),
                notText = notText,
                corrections = corrections
            )
        }
    }
}

class ComicBookStateStore(context: Context, root: File = context.filesDir) {
    private val directory = File(root, "comic-state")
    private val cache = mutableMapOf<String, ComicBookState>()

    @Synchronized
    fun state(bookId: String): ComicBookState = cache.getOrPut(bookId) {
        val file = file(bookId)
        runCatching { ComicBookState.fromJson(JSONObject(file.readText())) }.getOrNull() ?: ComicBookState()
    }

    @Synchronized
    fun update(bookId: String, change: (ComicBookState) -> ComicBookState) {
        val updated = change(state(bookId))
        cache[bookId] = updated
        runCatching {
            directory.mkdirs()
            val target = file(bookId)
            val temporary = File(directory, "${target.name}.part")
            temporary.writeText(updated.toJson().toString())
            check(temporary.renameTo(target))
        }
    }

    @Synchronized
    fun remove(bookId: String) {
        cache.remove(bookId)
        file(bookId).delete()
    }

    private fun file(bookId: String) = File(directory, "${bookId.lowercase()}.json")
}

/** App-wide comic switches, the same keys and defaults as iOS `ComicReaderDefaults`. */
class ComicReaderDefaults(context: Context) {
    private val preferences = context.getSharedPreferences("jerreader.comic", Context.MODE_PRIVATE)

    var prescansBalloons: Boolean
        get() = preferences.getBoolean(PRESCAN_KEY, true)
        set(value) = preferences.edit().putBoolean(PRESCAN_KEY, value).apply()

    var showsBalloonMarkers: Boolean
        get() = preferences.getBoolean(MARKERS_KEY, false)
        set(value) = preferences.edit().putBoolean(MARKERS_KEY, value).apply()

    companion object {
        const val PRESCAN_KEY = "reader.comic.prescanBalloons"
        const val MARKERS_KEY = "reader.comic.showBalloonMarkers"
    }
}

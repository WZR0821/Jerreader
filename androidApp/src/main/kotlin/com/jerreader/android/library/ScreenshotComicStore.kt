package com.jerreader.android.library

import android.content.Context
import com.jerreader.shared.manga.ScreenshotBands
import com.jerreader.shared.manga.ScreenshotFingerprint
import com.jerreader.shared.manga.ScreenshotSizeBands
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where a comic's pages came from (2.10.0): screenshots (截图成册, 2.6.0) or
 * photographed pages (拍照导入). Kept in the record as `source`; a record
 * written before 2.10.0 has none and is a screenshot comic.
 */
enum class ScreenshotComicSource(val raw: String) {
    SCREENSHOT("screenshot"),
    PHOTO("photo");

    companion object {
        /** Empty or unknown reads as screenshot. */
        fun fromRaw(raw: String?): ScreenshotComicSource = entries.firstOrNull { it.raw == raw } ?: SCREENSHOT
    }
}

/**
 * One page of a screenshot comic as the 截图成册 rules remember it (2.6.0):
 * the SHA-256 of its picture in the library CBZ (which page it is) and its
 * perceptual fingerprint (what a later batch is compared with).
 */
class ScreenshotComicPage(val sha256: String, val fingerprint: ScreenshotFingerprint)

/**
 * What a screenshot comic keeps beside its CBZ (2.6.0), in the app's own
 * files, never in the book: the interface bands found per screenshot size
 * (`ScreenshotBatch.bands`, handed back as `knownBands` when pictures are
 * added) and every page's fingerprint (`existing`). Its being there is what
 * makes the book a 截图漫画 on the shelf.
 */
data class ScreenshotComicRecord(
    val bands: List<ScreenshotSizeBands>,
    val pages: List<ScreenshotComicPage>,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    /** 2.10.0 (record version 2); earlier records are screenshot comics. */
    val source: ScreenshotComicSource = ScreenshotComicSource.SCREENSHOT
) {
    /**
     * The fingerprints of the comic's pages as they are now ([pageSha256s],
     * in order), each page found by its picture (and which time that picture
     * comes); null when any page is not one this record knows (a copy made
     * elsewhere), so the caller measures the pages again.
     */
    fun fingerprints(pageSha256s: List<String>): List<ScreenshotFingerprint>? {
        val byPicture = mutableMapOf<String, MutableList<ScreenshotFingerprint>>()
        pages.forEach { byPicture.getOrPut(it.sha256) { mutableListOf() } += it.fingerprint }
        val seen = mutableMapOf<String, Int>()
        return pageSha256s.map { sha ->
            val occurrence = seen[sha] ?: 0
            seen[sha] = occurrence + 1
            byPicture[sha]?.getOrNull(occurrence) ?: return null
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("version", VERSION)
        .put("source", source.raw)
        .put("createdAtMillis", createdAtMillis)
        .put("updatedAtMillis", updatedAtMillis)
        .put("bands", JSONArray(bands.map { size ->
            JSONObject()
                .put("width", size.width)
                .put("height", size.height)
                .put("top", size.bands.top)
                .put("bottom", size.bands.bottom)
        }))
        .put("pages", JSONArray(pages.map { page ->
            JSONObject()
                .put("sha256", page.sha256)
                .put("horizontal", page.fingerprint.horizontal.toULong().toString(16))
                .put("vertical", page.fingerprint.vertical.toULong().toString(16))
                .put("thumbWidth", page.fingerprint.thumbWidth)
                .put("thumbHeight", page.fingerprint.thumbHeight)
                .put("thumb", hex(page.fingerprint.thumb))
        }))

    companion object {
        const val VERSION = 2

        /** Throws on anything that is not a record of this or an older version. */
        fun fromJson(json: JSONObject): ScreenshotComicRecord {
            require(json.optInt("version", 0) in 1..VERSION) { "Unknown screenshot comic record version" }
            val bandArray = json.optJSONArray("bands") ?: JSONArray()
            val bands = List(bandArray.length()) { index ->
                val item = bandArray.getJSONObject(index)
                ScreenshotSizeBands(
                    item.getInt("width"),
                    item.getInt("height"),
                    ScreenshotBands(item.getInt("top"), item.getInt("bottom"))
                )
            }
            val pageArray = json.getJSONArray("pages")
            val pages = List(pageArray.length()) { index ->
                val item = pageArray.getJSONObject(index)
                val width = item.getInt("thumbWidth")
                val height = item.getInt("thumbHeight")
                val thumb = unhex(item.getString("thumb"))
                require(width > 0 && height > 0 && thumb.size == width * height) { "Bad fingerprint thumbnail" }
                ScreenshotComicPage(
                    sha256 = item.getString("sha256"),
                    fingerprint = ScreenshotFingerprint(
                        horizontal = item.getString("horizontal").toULong(16).toLong(),
                        vertical = item.getString("vertical").toULong(16).toLong(),
                        thumbWidth = width,
                        thumbHeight = height,
                        thumb = thumb
                    )
                )
            }
            return ScreenshotComicRecord(
                bands = bands,
                pages = pages,
                createdAtMillis = json.optLong("createdAtMillis", 0L),
                updatedAtMillis = json.optLong("updatedAtMillis", 0L),
                source = ScreenshotComicSource.fromRaw(json.optString("source", "").takeIf { it.isNotEmpty() })
            )
        }

        /**
         * [earlier] with [found] laid over it: a size measured again in a
         * later batch takes its new bands, other sizes stay.
         */
        fun mergeBands(earlier: List<ScreenshotSizeBands>, found: List<ScreenshotSizeBands>): List<ScreenshotSizeBands> {
            val result = earlier.filter { old -> found.none { it.width == old.width && it.height == old.height } }
            return result + found
        }

        private const val DIGITS = "0123456789abcdef"

        /** Mean luma values (0…255) as two hex digits each. */
        internal fun hex(values: IntArray): String = buildString(values.size * 2) {
            values.forEach { raw ->
                val value = raw.coerceIn(0, 255)
                append(DIGITS[value shr 4])
                append(DIGITS[value and 0xF])
            }
        }

        internal fun unhex(text: String): IntArray {
            require(text.length % 2 == 0) { "Odd hex length" }
            return IntArray(text.length / 2) { index ->
                val high = DIGITS.indexOf(text[2 * index].lowercaseChar())
                val low = DIGITS.indexOf(text[2 * index + 1].lowercaseChar())
                require(high >= 0 && low >= 0) { "Not hex" }
                high * 16 + low
            }
        }
    }
}

/**
 * The screenshot comics' records (2.6.0): one JSON file per book under
 * `filesDir/screenshot-comics/`, written beside its place and renamed over
 * it. [ids] are the books that have one, for the shelf's 截图 mark and the
 * list of comics pictures can be added to.
 */
class ScreenshotComicStore(root: File) {
    constructor(context: Context) : this(context.filesDir)

    private val directory = File(root, "screenshot-comics")
    private val sourcesState = MutableStateFlow(scan())
    private val idsState = MutableStateFlow(sourcesState.value.keys.toSet())

    /** The books that are screenshot comics (or 拍照 ones), lower case. */
    val ids: StateFlow<Set<String>> = idsState.asStateFlow()

    /** Each of those books and where its pages came from (for the shelf's 截图 / 拍照 mark). */
    val sources: StateFlow<Map<String, ScreenshotComicSource>> = sourcesState.asStateFlow()

    private fun publish(sources: Map<String, ScreenshotComicSource>) {
        sourcesState.value = sources
        idsState.value = sources.keys.toSet()
    }

    fun isScreenshotComic(bookId: String): Boolean = bookId.lowercase() in idsState.value

    /** The book's record; null when it has none or it cannot be read. */
    @Synchronized
    fun record(bookId: String): ScreenshotComicRecord? {
        val file = file(bookId)
        if (!file.isFile) return null
        return runCatching { ScreenshotComicRecord.fromJson(JSONObject(file.readText(Charsets.UTF_8))) }.getOrNull()
    }

    /** Saves [record] for the book; false when it could not be written (the old one, if any, stays). */
    @Synchronized
    fun save(bookId: String, record: ScreenshotComicRecord): Boolean {
        val target = file(bookId)
        val temporary = File(directory, "${target.name}.part")
        val saved = runCatching {
            if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) error("No directory")
            FileOutputStream(temporary).use { output ->
                output.write(record.toJson().toString().toByteArray(Charsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
            check(temporary.renameTo(target)) { "Rename failed" }
        }.isSuccess
        if (!saved) {
            temporary.delete()
            return false
        }
        publish(sourcesState.value + (bookId.lowercase() to record.source))
        return true
    }

    /** Forgets the book (deleted from the shelf, or its import undone). */
    @Synchronized
    fun remove(bookId: String) {
        file(bookId).delete()
        File(directory, "${file(bookId).name}.part").delete()
        publish(sourcesState.value - bookId.lowercase())
    }

    /** The books with a record; the source is read from the file's `"source"` key (no record version 1 has one). */
    private fun scan(): Map<String, ScreenshotComicSource> = directory.listFiles()
        ?.filter { it.isFile && it.name.endsWith(".json") }
        ?.associate { file ->
            val photo = runCatching { file.readText(Charsets.UTF_8).contains("\"source\":\"photo\"") }.getOrDefault(false)
            file.name.removeSuffix(".json") to if (photo) ScreenshotComicSource.PHOTO else ScreenshotComicSource.SCREENSHOT
        }
        .orEmpty()

    /** Where the book's pages came from; null when it is not one of these comics. */
    fun source(bookId: String): ScreenshotComicSource? = sourcesState.value[bookId.lowercase()]

    private fun file(bookId: String) = File(directory, "${bookId.lowercase()}.json")
}

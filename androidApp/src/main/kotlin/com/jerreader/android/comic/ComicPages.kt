package com.jerreader.android.comic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.jerreader.shared.library.LibraryNaturalOrder
import java.io.Closeable
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Where a comic's pages come from (2.2.0); both only read the library copy. */
interface ComicPageSource : Closeable {
    val pageCount: Int
    suspend fun bitmap(index: Int, maxSide: Int = DISPLAY_SIDE): Bitmap?

    /**
     * The page's size in pixels as stored, read without decoding the picture
     * (2.6.0: 竖向条漫 lays pages out at the screen's width before they load,
     * and a comic of long strips opens as one). Null when it cannot be read.
     */
    suspend fun pageSize(index: Int): Pair<Int, Int>? = null

    /** The direction the file itself declares (a CBZ's `<Manga>`); null when it says nothing. */
    val declaredRightToLeft: Boolean? get() = null

    companion object {
        /** As iOS `ComicImageDecoding.displayPixelSide`. */
        const val DISPLAY_SIDE = 2_400

        fun open(file: File): ComicPageSource =
            if (file.name.endsWith(".pdf", ignoreCase = true)) PdfComicPageSource(file) else CbzComicPageSource(file)
    }
}

/** The page images of a CBZ, in the order of their names, as Readium reads them on iOS. */
object ComicArchive {
    private val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "tif", "tiff", "heic", "heif", "avif")

    /** Natural path order so `page_2.jpg` precedes `page_10.jpg`, matching Readium on iOS. */
    private val naturalPathComparator = Comparator<String> { a, b ->
        val aParts = a.split('/')
        val bParts = b.split('/')
        val limit = minOf(aParts.size, bParts.size)
        for (i in 0 until limit) {
            val cmp = LibraryNaturalOrder.comparePathComponent(aParts[i], bParts[i])
            if (cmp != 0) return@Comparator cmp
        }
        val lenCmp = aParts.size.compareTo(bParts.size)
        if (lenCmp != 0) lenCmp else a.compareTo(b)
    }

    /**
     * Opens a CBZ wherever one is read. Entry names are UTF-8 unless the
     * archive was made on a Japanese Windows, whose names are Shift_JIS
     * (code page 932); those fail as UTF-8, while opening or while listing,
     * and are read as MS932 instead. Names flagged as UTF-8 stay UTF-8.
     */
    fun open(file: File): ZipFile {
        val utf8 = try {
            ZipFile(file)
        } catch (error: ZipException) {
            null
        } catch (error: IllegalArgumentException) {
            null
        }
        if (utf8 != null) {
            try {
                // Android decodes the names while listing them.
                utf8.entries().asSequence().forEach { it.name }
                return utf8
            } catch (error: IllegalArgumentException) {
                utf8.close()
            } catch (error: ZipException) {
                utf8.close()
            }
        }
        return ZipFile(file, japaneseNames)
    }

    // MS932 is Shift_JIS as Windows writes it; plain Shift_JIS if a runtime lacks the name.
    private val japaneseNames: Charset by lazy {
        runCatching { Charset.forName("MS932") }.getOrElse { Charset.forName("Shift_JIS") }
    }

    fun pageEntries(zip: ZipFile): List<String> = zip.entries().asSequence()
        .filter { !it.isDirectory }
        .map { it.name }
        .filter { name ->
            val last = name.substringAfterLast('/')
            !last.startsWith(".") && !name.startsWith("__MACOSX/") &&
                name.substringAfterLast('.', "").lowercase() in imageExtensions
        }
        .sortedWith(naturalPathComparator)
        .toList()

    /** Title, writer, language and direction from ComicInfo.xml, when there is one. */
    data class Info(val title: String?, val writer: String?, val language: String?, val rightToLeft: Boolean?)

    fun info(zip: ZipFile): Info {
        val entry = zip.entries().asSequence().firstOrNull {
            !it.isDirectory && it.name.substringAfterLast('/').equals("ComicInfo.xml", ignoreCase = true)
        } ?: return Info(null, null, null, null)
        val xml = zip.getInputStream(entry).use { it.readBytes() }.decodeToString()
        fun tag(name: String): String? = Regex("<$name>([^<]*)</$name>", RegexOption.IGNORE_CASE)
            .find(xml)?.groupValues?.get(1)?.let(::unescape)?.trim()?.takeIf(String::isNotEmpty)
        val manga = tag("Manga")
        return Info(
            title = tag("Title"),
            writer = tag("Writer"),
            language = tag("LanguageISO"),
            // As iOS `ComicInfoXML.parseExplicitDirection`.
            rightToLeft = when {
                manga == null -> null
                manga.equals("YesAndRightToLeft", ignoreCase = true) -> true
                manga.equals("Yes", ignoreCase = true) -> true
                manga.equals("No", ignoreCase = true) -> false
                else -> null
            }
        )
    }

    /**
     * The ComicInfo.xml iOS writes (`ComicInfoXML.make`). [notes] (2.6.0)
     * goes into `<Notes>`: a screenshot comic says what it is there, with an
     * ID of its own so two made from the same pictures are not one file.
     * A vertical comic (竖向条漫) is `<Manga>No</Manga>`.
     */
    fun infoXml(
        title: String,
        author: String?,
        language: String?,
        direction: ComicReadingDirection,
        pageCount: Int,
        notes: String? = null
    ): String {
        val lines = mutableListOf(
            """<?xml version="1.0" encoding="utf-8"?>""",
            """<ComicInfo xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:xsd="http://www.w3.org/2001/XMLSchema">""",
            "  <Title>${escape(title)}</Title>"
        )
        if (!author.isNullOrEmpty()) lines += "  <Writer>${escape(author)}</Writer>"
        if (!notes.isNullOrEmpty()) lines += "  <Notes>${escape(notes)}</Notes>"
        if (!language.isNullOrEmpty()) lines += "  <LanguageISO>${escape(language)}</LanguageISO>"
        lines += "  <PageCount>$pageCount</PageCount>"
        lines += "  <Manga>${if (direction == ComicReadingDirection.RIGHT_TO_LEFT) "YesAndRightToLeft" else "No"}</Manga>"
        lines += "</ComicInfo>"
        return lines.joinToString("\n") + "\n"
    }

    private fun escape(value: String) = value.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;")

    private fun unescape(value: String) = value.replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    /**
     * Decodes at most [maxSide] pixels on the long side, never more than twice
     * too large. 2.6.0: a long strip (a page of a vertical comic, 2.5 times as
     * tall as wide or more) is sized by its width instead ([decodedSize]), so
     * an 800 × 12000 page is not shrunk to 160 pixels across. A cover
     * ([stripsByWidth] false) keeps the long-side rule.
     */
    fun decode(bytes: ByteArray, maxSide: Int, stripsByWidth: Boolean = true): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val longSide = maxOf(bounds.outWidth, bounds.outHeight)
        if (!stripsByWidth || longSide.toDouble() < minOf(bounds.outWidth, bounds.outHeight) * STRIP_ASPECT) {
            return decodeByLongSide(bytes, longSide, maxSide)
        }
        val (targetWidth, targetHeight) = decodedSize(bounds.outWidth, bounds.outHeight, maxSide)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetWidth && bounds.outHeight / (sample * 2) >= targetHeight) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        ) ?: return null
        if (decoded.width <= targetWidth && decoded.height <= targetHeight) return decoded
        val scaled = Bitmap.createScaledBitmap(decoded, targetWidth, targetHeight, true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    /** A page that is not a strip, exactly as before 2.6.0 (its size is what kept translations go by). */
    private fun decodeByLongSide(bytes: ByteArray, longSide: Int, maxSide: Int): Bitmap? {
        var sample = 1
        while (longSide / (sample * 2) >= maxSide) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        ) ?: return null
        val side = maxOf(decoded.width, decoded.height)
        if (side <= maxSide) return decoded
        val scale = maxSide.toFloat() / side
        val scaled = Bitmap.createScaledBitmap(
            decoded,
            maxOf((decoded.width * scale).toInt(), 1),
            maxOf((decoded.height * scale).toInt(), 1),
            true
        )
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    /** A page this many times as tall (or wide) as it is across is a strip (2.6.0). */
    const val STRIP_ASPECT = 2.5

    /** The most pixels a strip is decoded with: two display pages' worth, about 46 MB. */
    const val STRIP_PIXEL_BUDGET = 2L * ComicPageSource.DISPLAY_SIDE * ComicPageSource.DISPLAY_SIDE

    /** Longer than this a strip is scaled down, so the GPU can still draw it in one texture. */
    const val STRIP_MAX_SIDE = 15_000

    /**
     * The size a page of [width] × [height] pixels is shown and read at: at
     * most [maxSide] on the long side; a strip at most [maxSide] across,
     * within [STRIP_PIXEL_BUDGET] and [STRIP_MAX_SIDE]. Never larger than
     * stored, at least 1 × 1, the shape kept.
     */
    fun decodedSize(width: Int, height: Int, maxSide: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 1 to 1
        val long = maxOf(width, height)
        val short = minOf(width, height)
        var scale = if (long.toDouble() >= short * STRIP_ASPECT) {
            var strip = minOf(1.0, maxSide.toDouble() / short)
            val pixels = width.toDouble() * height * strip * strip
            if (pixels > STRIP_PIXEL_BUDGET) strip *= kotlin.math.sqrt(STRIP_PIXEL_BUDGET / pixels)
            minOf(strip, STRIP_MAX_SIDE.toDouble() / long)
        } else {
            minOf(1.0, maxSide.toDouble() / long)
        }
        if (scale >= 1.0) return width to height
        scale = maxOf(scale, 0.0)
        return maxOf((width * scale).toInt(), 1) to maxOf((height * scale).toInt(), 1)
    }

    /**
     * The pixel size a PDF page of [width] × [height] points is drawn at: the
     * long side at [maxSide] (a page is vector, so it may grow), a strip its
     * short side at [maxSide] within the strip limits (2.6.0).
     */
    fun renderSize(width: Int, height: Int, maxSide: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 1 to 1
        val long = maxOf(width, height)
        val short = minOf(width, height)
        if (long.toDouble() < short * STRIP_ASPECT) {
            // In Float as before 2.6.0, so a page keeps its very size (and the
            // fingerprint its kept translations go by).
            val scale = maxSide.toFloat() / long
            return maxOf((width * scale).toInt(), 1) to maxOf((height * scale).toInt(), 1)
        }
        var strip = maxSide.toDouble() / short
        val pixels = width.toDouble() * height * strip * strip
        if (pixels > STRIP_PIXEL_BUDGET) strip *= kotlin.math.sqrt(STRIP_PIXEL_BUDGET / pixels)
        strip = minOf(strip, STRIP_MAX_SIDE.toDouble() / long)
        return maxOf((width * strip).toInt(), 1) to maxOf((height * strip).toInt(), 1)
    }

    /** The stored size of an image, read from its header only; null when it is not one. */
    fun imageSize(stream: java.io.InputStream): Pair<Int, Int>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeStream(stream, null, bounds)
        return if (bounds.outWidth > 0 && bounds.outHeight > 0) bounds.outWidth to bounds.outHeight else null
    }
}

class CbzComicPageSource(file: File) : ComicPageSource {
    private val zip = ComicArchive.open(file)
    private val entries = ComicArchive.pageEntries(zip)
    private val lock = Mutex()

    override val pageCount: Int get() = entries.size

    override val declaredRightToLeft: Boolean?
        get() = runCatching { ComicArchive.info(zip).rightToLeft }.getOrNull()

    override suspend fun bitmap(index: Int, maxSide: Int): Bitmap? = withContext(Dispatchers.IO) {
        val name = entries.getOrNull(index) ?: return@withContext null
        val bytes = lock.withLock {
            runCatching { zip.getInputStream(zip.getEntry(name)).use { it.readBytes() } }.getOrNull()
        } ?: return@withContext null
        ComicArchive.decode(bytes, maxSide)
    }

    override suspend fun pageSize(index: Int): Pair<Int, Int>? = withContext(Dispatchers.IO) {
        val name = entries.getOrNull(index) ?: return@withContext null
        lock.withLock {
            runCatching {
                zip.getInputStream(zip.getEntry(name)).use { ComicArchive.imageSize(it.buffered()) }
            }.getOrNull()
        }
    }

    override fun close() = zip.close()
}

/** A PDF read as a comic: each page drawn as a picture on white. */
class PdfComicPageSource(file: File) : ComicPageSource {
    private val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(descriptor)
    // PdfRenderer keeps one page open at a time.
    private val lock = Mutex()

    override val pageCount: Int get() = renderer.pageCount

    override suspend fun bitmap(index: Int, maxSide: Int): Bitmap? = withContext(Dispatchers.IO) {
        if (index !in 0 until pageCount) return@withContext null
        lock.withLock {
            runCatching {
                renderer.openPage(index).use { page ->
                    // The long side at maxSide; a long strip by its width (2.6.0).
                    val (renderWidth, renderHeight) = ComicArchive.renderSize(page.width, page.height, maxSide)
                    val bitmap = Bitmap.createBitmap(renderWidth, renderHeight, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            }.getOrNull()
        }
    }

    override suspend fun pageSize(index: Int): Pair<Int, Int>? = withContext(Dispatchers.IO) {
        if (index !in 0 until pageCount) return@withContext null
        lock.withLock {
            runCatching { renderer.openPage(index).use { page -> page.width to page.height } }.getOrNull()
        }
    }

    override fun close() {
        renderer.close()
        descriptor.close()
    }
}

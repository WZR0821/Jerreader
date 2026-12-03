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
            val cmp = LibraryNaturalOrder.compare(aParts[i], bParts[i])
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

    /** The ComicInfo.xml iOS writes (`ComicInfoXML.make`). */
    fun infoXml(title: String, author: String?, language: String?, direction: ComicReadingDirection, pageCount: Int): String {
        val lines = mutableListOf(
            """<?xml version="1.0" encoding="utf-8"?>""",
            """<ComicInfo xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:xsd="http://www.w3.org/2001/XMLSchema">""",
            "  <Title>${escape(title)}</Title>"
        )
        if (!author.isNullOrEmpty()) lines += "  <Writer>${escape(author)}</Writer>"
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

    /** Decodes at most [maxSide] pixels on the long side, never more than twice too large. */
    fun decode(bytes: ByteArray, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val longSide = maxOf(bounds.outWidth, bounds.outHeight)
        if (longSide <= 0) return null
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
                    val side = maxOf(page.width, page.height).coerceAtLeast(1)
                    val scale = maxSide.toFloat() / side
                    val bitmap = Bitmap.createBitmap(
                        maxOf((page.width * scale).toInt(), 1),
                        maxOf((page.height * scale).toInt(), 1),
                        Bitmap.Config.ARGB_8888
                    )
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            }.getOrNull()
        }
    }

    override fun close() {
        renderer.close()
        descriptor.close()
    }
}

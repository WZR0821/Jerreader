package com.jerreader.android.library

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import android.util.LruCache
import com.jerreader.shared.library.LibraryBook
import com.jerreader.shared.ui.SpineArt
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Only the derived color and thickness are persisted, in the disposable app cache. */
object SpineCache {
    private val locks = Array(4) { Mutex() }
    private val ready = LruCache<String, SpineArt>(1024)
    private val imageTypes = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp", "heic")
    private val chapters = setOf("xhtml", "html", "htm")

    suspend fun load(book: LibraryBook, store: ImmutablePublicationStore, cache: File): SpineArt =
        withContext(Dispatchers.IO) {
            val id = book.fingerprint + '\u0000' + book.coverFileName.orEmpty()
            ready.get(id)?.let { return@withContext it }
            locks[id.hashCode() and 3].withLock {
                ready.get(id)?.let { return@withLock it }
                val key = MessageDigest.getInstance("SHA-256").digest(id.encodeToByteArray())
                    .joinToString("") { "%02x".format(it) }
                val file = AtomicFile(File(File(cache, "spines-v1"), key))
                val stored = runCatching {
                    DataInputStream(file.openRead()).use {
                        SpineArt(it.readInt(), it.readInt(), it.readInt(), it.readInt())
                    }
                }.getOrNull()?.takeIf { it.pages > 0 && SpineArt.contrast(it.base, it.ink) >= 4.5 }
                if (stored != null) return@withLock stored.also { ready.put(id, it) }
                val count = runCatching { pages(store.resolvePublication(book.publicationFileName)) }.getOrNull()
                val pixels = try {
                    book.coverFileName?.let { BookCoverCache.load(store.resolveCover(it)) }?.let(::sample)
                } catch (ex: CancellationException) {
                    throw ex
                } catch (_: Exception) { null }
                val result = SpineArt.from(book.fingerprint, pixels ?: intArrayOf(), count ?: 200)
                // A transient image or publication read failure is not a cached color.
                if (count != null && (book.coverFileName == null || pixels != null)) {
                    ready.put(id, result)
                    runCatching {
                        val stream = file.startWrite()
                        try {
                            val out = DataOutputStream(stream)
                            out.writeInt(result.base)
                            out.writeInt(result.band)
                            out.writeInt(result.ink)
                            out.writeInt(result.pages)
                            out.flush()
                            file.finishWrite(stream)
                        } catch (ex: Exception) {
                            file.failWrite(stream)
                            throw ex
                        }
                    }
                }
                result
            }
        }

    internal fun pages(file: File): Int {
        val ext = file.extension.lowercase()
        if (ext == "pdf") {
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { it.pageCount.coerceAtLeast(1) }
            }
        }
        return ZipFile(file).use { zip ->
            val entries = zip.entries().asSequence().filterNot { it.isDirectory }
            if (ext == "cbz" || ext == "zip") {
                entries.count { it.name.substringAfterLast('.').lowercase() in imageTypes }.coerceAtLeast(1)
            } else {
                val bytes = entries.filter { it.name.substringAfterLast('.').lowercase() in chapters }
                    .fold(0L) { acc, entry -> acc + entry.size.coerceIn(0L, Long.MAX_VALUE - acc) }
                SpineArt.epubPages(bytes)
            }
        }
    }

    private fun sample(cover: Bitmap): IntArray {
        val tiny = Bitmap.createBitmap(24, 36, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(tiny)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(cover, null, Rect(0, 0, 24, 36), Paint(Paint.FILTER_BITMAP_FLAG))
        val pixels = IntArray(24 * 36)
        tiny.getPixels(pixels, 0, 24, 0, 0, 24, 36)
        tiny.recycle()
        return pixels
    }
}

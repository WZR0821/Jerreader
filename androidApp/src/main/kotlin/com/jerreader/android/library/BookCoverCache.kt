package com.jerreader.android.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

/** Decoded thumbnails are shared across visible rows and screen revisits. */
object BookCoverCache {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    /** Up to three covers decode at once (2.10.0; one global lock made a full shelf load them in a queue). */
    private val permits = Semaphore(3)
    private val inFlight = HashMap<String, CompletableDeferred<Bitmap?>>()
    private val lock = Any()

    suspend fun load(file: File): Bitmap? = withContext(Dispatchers.IO) {
        if (!file.isFile) return@withContext null
        val key = "${file.absolutePath}:${file.lastModified()}:${file.length()}"
        cache.get(key)?.let { return@withContext it }
        // The same cover asked for twice at once is decoded once; the second asker waits for it.
        var owner = false
        val pending = synchronized(lock) {
            inFlight[key] ?: CompletableDeferred<Bitmap?>().also { inFlight[key] = it; owner = true }
        }
        if (!owner) return@withContext pending.await()
        var bitmap: Bitmap? = null
        try {
            bitmap = permits.withPermit { cache.get(key) ?: decode(file)?.also { cache.put(key, it) } }
            bitmap
        } finally {
            synchronized(lock) { inFlight.remove(key) }
            pending.complete(bitmap)
        }
    }

    private fun decode(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
            inSampleSize = coverSampleSize(bounds.outWidth, bounds.outHeight)
        })
    }

    fun clear() = cache.evictAll()
}

internal fun coverSampleSize(width: Int, height: Int, maximum: Int = 768): Int {
    require(maximum > 0)
    var sample = 1
    while ((maxOf(width, height).toLong() + sample - 1) / sample > maximum && sample <= Int.MAX_VALUE / 2) sample *= 2
    return sample
}

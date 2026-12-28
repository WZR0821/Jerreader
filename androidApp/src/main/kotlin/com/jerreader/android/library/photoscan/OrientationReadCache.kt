package com.jerreader.android.library.photoscan

import com.jerreader.shared.scan.Plane
import com.jerreader.shared.scan.TextObservation
import com.jerreader.shared.scan.clampByte
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Owned by one scan session, whose gate serializes reads. Keep only the fingerprint and
 * successful line counts, never the photo, OCR text, page layout or orientation decision.
 * The fallback direction can change as later photos vote.
 */
internal class OrientationReadCache {
    private data class Input(val width: Int, val height: Int, val digest: ByteBuffer)

    // A page can require both a direct and a restacked read in each of two directions.
    private val recent = object : LinkedHashMap<Input, List<TextObservation>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Input, List<TextObservation>>): Boolean =
            size > 8
    }

    suspend fun read(page: Plane, recognize: suspend (ByteArray) -> List<TextObservation>): List<TextObservation> {
        currentCoroutineContext().ensureActive()
        val gray = ByteArray(page.data.size) { clampByte(page.data[it]).toByte() }
        val key = Input(page.width, page.height, ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(gray)))
        recent[key]?.let { return it }
        // Successful no-text reads are useful. Exceptions and cancellations must reach the caller.
        val observations = recognize(gray).toList()
        currentCoroutineContext().ensureActive()
        recent[key] = observations
        return observations
    }

    fun clear() = recent.clear()
}

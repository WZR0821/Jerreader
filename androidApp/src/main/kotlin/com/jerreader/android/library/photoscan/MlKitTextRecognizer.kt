package com.jerreader.android.library.photoscan

import android.graphics.Bitmap
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer as MlKitClient
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.jerreader.shared.scan.Plane
import com.jerreader.shared.scan.PhotoScanRules
import com.jerreader.shared.scan.TextObservation
import com.jerreader.shared.scan.TextRecognizer
import com.jerreader.shared.scan.clampByte
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.cos
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * The scan core's [TextRecognizer] on ML Kit's Japanese text recognition (2.10.0 R5). The core only uses it to tell
 * which way a page is up: each line gives its kana and kanji counts and which way its text runs across the image
 * (dirX > 0: left to right, upright; dirX < 0: upside down). The direction comes from the line's corner points
 * (top-left → top-right), or from its angle when the corners are missing.
 *
 * In a direct page read ML Kit can also find a vertical column. Its
 * near-zero horizontal component must not cancel a clearly oriented
 * horizontal line from the restacked pass for the same text.
 */
internal class MlKitTextRecognizer : TextRecognizer, AutoCloseable {
    private val client: MlKitClient by lazy {
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }

    override suspend fun read(page: Plane): List<TextObservation> {
        val bitmap = grayBitmap(page)
        try {
            val text = client.process(InputImage.fromBitmap(bitmap, 0)).await()
            return observations(text)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            return emptyList()
        } finally {
            bitmap.recycle()
        }
    }

    private fun observations(text: Text): List<TextObservation> = text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
        val (kana, kanji) = PhotoScanRules.countKanaKanji(line.text)
        if (kana + kanji == 0) return@mapNotNull null
        TextObservation(kana, kanji, direction(line, kana + kanji))
    }

    private fun direction(line: Text.Line, characters: Int): Double {
        val corners = line.cornerPoints
        if (corners != null && corners.size >= 2) {
            val dx = (corners[1].x - corners[0].x).toDouble()
            val dy = (corners[1].y - corners[0].y).toDouble()
            if (dx != 0.0 || dy != 0.0) return horizontalEvidence(dx, dy, characters)
        }
        val component = cos(Math.toRadians(line.angle.toDouble()))
        return if (abs(component) >= 0.5) component else 0.0
    }

    private fun grayBitmap(page: Plane): Bitmap {
        val n = page.width * page.height
        val px = IntArray(n)
        for (i in 0 until n) {
            val v = clampByte(page.data[i])
            px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(px, 0, page.width, 0, 0, page.width, page.height)
        return bitmap
    }

    override fun close() {
        runCatching { client.close() }
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
        addOnSuccessListener { result -> if (continuation.isActive) continuation.resume(result) }
        addOnFailureListener { error -> if (continuation.isActive) continuation.resumeWithException(error) }
        addOnCanceledListener { continuation.cancel() }
    }
}

/** A few pixels of horizontal drift in a vertical line do not determine its direction. */
internal fun horizontalEvidence(dx: Double, dy: Double, characters: Int): Double {
    if (abs(dx) < characters || abs(dx) < 0.5 * kotlin.math.hypot(dx, dy)) return 0.0
    return dx
}

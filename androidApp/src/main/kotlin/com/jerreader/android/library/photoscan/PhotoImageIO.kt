package com.jerreader.android.library.photoscan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.exifinterface.media.ExifInterface
import com.jerreader.shared.scan.PhotoScanRules
import com.jerreader.shared.scan.RGBImage
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** What the scan needs to know about a picked photo before it is processed. */
internal class PhotoMeta(val captureTime: Long?, val focal35: Double?)

/**
 * Image reading and writing for the photo scan (2.10.0 R5): the long side is cut to 3200 before the core sees a
 * photo, EXIF orientation is applied (ImageDecoder does it on API 28+, the BitmapFactory path does it by hand
 * on 24–27), and there is no colour management beyond asking for sRGB.
 */
internal object PhotoImageIO {
    /** Decodes [file] upright with the long side at most [maxLong]; null when the file cannot be read. */
    fun decode(file: File, maxLong: Int = PhotoScanRules.MAX_PHOTO_LONG): Bitmap? = try {
        decodeOrThrowOom(file, maxLong)
    } catch (_: OutOfMemoryError) {
        null
    }

    /** As [decode], but an [OutOfMemoryError] is not swallowed (the scan tries again at a smaller size; see [PhotoScanMemory]). */
    fun decodeOrThrowOom(file: File, maxLong: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 28) decodeWithImageDecoder(file, maxLong) else decodeWithFactory(file, maxLong)
    } catch (_: Exception) {
        null
    }

    @RequiresApi(28)
    private fun decodeWithImageDecoder(file: File, maxLong: Int): Bitmap {
        val source = ImageDecoder.createSource(file)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            // ImageInfo.size is already the size after the EXIF turn, and setTargetSize takes the same frame.
            val w = info.size.width
            val h = info.size.height
            val long = max(w, h)
            if (long > maxLong) {
                val s = maxLong.toDouble() / long.toDouble()
                decoder.setTargetSize(max(1, (w * s).roundToInt()), max(1, (h * s).roundToInt()))
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
    }

    private fun decodeWithFactory(file: File, maxLong: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val long = max(bounds.outWidth, bounds.outHeight)
        // The largest power-of-two step that keeps the long side at or above the target, then a scale by area.
        var sample = 1
        while (long / (sample * 2) >= maxLong) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bitmap = BitmapFactory.decodeFile(file.path, options) ?: return null
        val got = max(bitmap.width, bitmap.height)
        if (got > maxLong) {
            val s = maxLong.toDouble() / got.toDouble()
            val scaled = Bitmap.createScaledBitmap(
                bitmap, max(1, (bitmap.width * s).roundToInt()), max(1, (bitmap.height * s).roundToInt()), true
            )
            if (scaled !== bitmap) bitmap.recycle()
            bitmap = scaled
        }
        val matrix = exifMatrix(exifOrientation(file))
        if (matrix == null) return bitmap
        val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (turned !== bitmap) bitmap.recycle()
        return turned
    }

    private fun exifOrientation(file: File): Int = try {
        ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (_: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    private fun exifMatrix(orientation: Int): Matrix? {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            else -> return null
        }
        return m
    }

    /** Capture time (DateTimeOriginal, else DateTime) and the 35 mm equivalent focal length. */
    fun readMeta(file: File): PhotoMeta = try {
        val exif = ExifInterface(file.path)
        val time = PhotoScanRules.parseExifTime(
            exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL), exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL)
        ) ?: PhotoScanRules.parseExifTime(
            exif.getAttribute(ExifInterface.TAG_DATETIME), exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME)
        )
        val focal = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
        PhotoMeta(time, if (focal > 0) focal.toDouble() else null)
    } catch (_: Exception) {
        PhotoMeta(null, null)
    }

    fun toImage(bitmap: Bitmap): RGBImage {
        val w = bitmap.width
        val h = bitmap.height
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        return RGBImage.fromArgbInts(px, w, h)
    }

    /** Writes a processed page as PNG (lossless: the page is compressed to JPEG only once, when the comic is written). */
    fun writePng(image: RGBImage, file: File) {
        val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.setPixels(image.toArgbInts(), 0, image.width, 0, 0, image.width, image.height)
            file.parentFile?.mkdirs()
            BufferedOutputStream(FileOutputStream(file)).use {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) {
                    throw java.io.IOException("Could not write the corrected page")
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    /** Turns a decoded bitmap by [quarters] clockwise quarter turns; returns the same bitmap for 0. */
    fun rotated(bitmap: Bitmap, quarters: Int): Bitmap {
        val q = ((quarters % 4) + 4) % 4
        if (q == 0) return bitmap
        val m = Matrix().apply { postRotate(90f * q) }
        val out = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
        if (out !== bitmap) bitmap.recycle()
        return out
    }

    /** A page PNG turned a quarter clockwise, written to [dest]; returns the new size (width, height) or null on failure. */
    fun rotatePng(source: File, dest: File): Pair<Int, Int>? {
        val bitmap = try {
            BitmapFactory.decodeFile(source.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
        } catch (_: OutOfMemoryError) {
            null
        } ?: return null
        val turned = rotated(bitmap, 1)
        return try {
            BufferedOutputStream(FileOutputStream(dest)).use { turned.compress(Bitmap.CompressFormat.PNG, 100, it) }
            Pair(turned.width, turned.height)
        } catch (_: Exception) {
            dest.delete()
            null
        } finally {
            turned.recycle()
        }
    }

    /** The upright photo, at most [maxLong] on the long side, as a JPEG (the picture sent for a cloud box suggestion). */
    fun uprightJpeg(file: File, quarters: Int, maxLong: Int, quality: Int = 85): Triple<ByteArray, Int, Int>? {
        val decoded = decode(file, maxLong) ?: return null
        val turned = rotated(decoded, quarters)
        return try {
            val out = ByteArrayOutputStream()
            turned.compress(Bitmap.CompressFormat.JPEG, quality, out)
            Triple(out.toByteArray(), turned.width, turned.height)
        } finally {
            turned.recycle()
        }
    }
}

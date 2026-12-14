package com.jerreader.android.library.photoscan

import com.jerreader.shared.scan.PhotoScanRules
import com.jerreader.shared.scan.ScanOptions
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * How large a photo is made on this phone (2.10.0 R5). The core keeps about eleven Float planes of the work image
 * alive while it looks for the page box (`FeatureMaps`, about 75 bytes a pixel), plus the photo's own three planes
 * (12 bytes a pixel) and the output page, and an Android app's Java heap is only 192–512 MB (the emulator's is 192):
 * 1600 x 1200 work images ran out of memory on the very first photo and every picture was reported as unreadable.
 *
 * So the long side the photo is decoded to (and with it the core's work size and output size) follows the heap the
 * process was given: the full 3200 / 1600 / 3000 of [PhotoScanRules] and [ScanOptions] when the heap is large, less
 * when it is not. A photo's own size is kept in the batch ([com.jerreader.shared.scan.PhotoScanPhoto.width]), and
 * later decodes of it (scan, scan again) follow that size, so a photo and its box always share one coordinate frame.
 */
internal object PhotoScanMemory {
    /** The smallest long side tried before a photo is given up as unreadable. */
    const val MIN_LONG = 960

    /** About this share of the heap is what the page search of one photo may hold (the rest: the app, the cards, the page being written). */
    private const val HEAP_SHARE = 0.4

    /** Bytes of work-image planes the box search holds per work pixel, and of the photo's planes per pixel. */
    private const val SEARCH_BYTES_PER_WORK_PIXEL = 75.0 + 12.0
    private const val PHOTO_BYTES_PER_PIXEL = 12.0

    /** The long side to decode a new photo to for a heap of [maxMemory] bytes. */
    fun decodeLong(maxMemory: Long = Runtime.getRuntime().maxMemory()): Int {
        // Work long side W, photo long side 2W, both 4:3: 0.75 * (87 W^2 + 12 (2W)^2) bytes.
        val perW2 = 0.75 * (SEARCH_BYTES_PER_WORK_PIXEL + PHOTO_BYTES_PER_PIXEL * 4.0)
        val work = sqrt(HEAP_SHARE * maxMemory.toDouble() / perW2)
        val long = (2.0 * work).toInt() / 80 * 80
        return min(PhotoScanRules.MAX_PHOTO_LONG, max(1280, long))
    }

    /** The next size to try after an out-of-memory at [long]; null when it is already the smallest. */
    fun smaller(long: Int): Int? = if (long <= MIN_LONG) null else max(MIN_LONG, long * 3 / 4 / 8 * 8)

    /** The core's work size for a photo of long side [long] (1600 for the full 3200). */
    fun workFor(long: Int): Int = (long / 2).coerceIn(480, 1600)

    /** [options] sized for a photo of long side [long]: work, orientation picture and output page never exceed the photo. */
    fun fit(options: ScanOptions, long: Int): ScanOptions = options.apply {
        workLong = min(workLong, workFor(long))
        orientationLong = min(orientationLong, max(workLong, 960))
        maxOutputLong = min(maxOutputLong, max(long, 1280))
    }

    fun alternateLong(width: Int, height: Int, current: Int, heap: Long = Runtime.getRuntime().maxMemory()): Int {
        val pixels = width.toDouble() * height
        val scale = minOf(1.0, 1600.0 / max(width, height).coerceAtLeast(1))
        val bytes = pixels * (PHOTO_BYTES_PER_PIXEL + SEARCH_BYTES_PER_WORK_PIXEL * scale * scale)
        return if (current < 1600 && bytes <= HEAP_SHARE * heap) 1600 else current * 19 / 20
    }
}

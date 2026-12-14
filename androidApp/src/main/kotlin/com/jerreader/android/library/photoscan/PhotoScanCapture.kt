package com.jerreader.android.library.photoscan

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID

/**
 * 拍照扫描's two entrances to the system (2.10.0 R5, design §0): the camera app, asked for one picture at a time
 * through `ActivityResultContracts.TakePicture` and a FileProvider address in the cache (the app declares no
 * CAMERA permission: the camera app has its own).
 */
object PhotoScanCapture {
    /** Where a picture the camera app writes goes; emptied by [clearStale] and after each one is taken. */
    private const val CAPTURE_DIRECTORY = "photo-scan-capture"

    /** A phone without a camera (an emulator with none) does not offer 拍照. */
    fun hasCamera(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    /** A new empty picture file and the address the camera app writes it through. */
    fun newTarget(context: Context): Pair<File, Uri> {
        val directory = File(context.cacheDir, CAPTURE_DIRECTORY).apply { mkdirs() }
        val file = File(directory, "capture-${UUID.randomUUID()}.jpg")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return file to uri
    }

    /** Pictures left by a camera run that never came back (the app was ended meanwhile). */
    fun clearStale(context: Context) {
        runCatching { File(context.cacheDir, CAPTURE_DIRECTORY).deleteRecursively() }
    }
}

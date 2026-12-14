package com.jerreader.android.library.photoscan

import android.content.Context
import com.jerreader.android.AppGraph
import com.jerreader.shared.scan.Pt

/**
 * A new 拍照扫描 batch wired to the app's settings (2.10.0 R5): 本机模型展平 is read before each photo is made
 * (`photoScan.localModelFlatten`), and 云端看图辅助 is asked only when it is on (`photoScan.cloudAssist`) and a
 * picture-reading model is configured; with either missing nothing is sent. Pages are cut in two with the right page
 * first, as Japanese comics read.
 */
fun newPhotoScanSession(context: Context, graph: AppGraph): PhotoScanSession {
    // Folders of batches nobody holds any more go before a new batch opens (the view model makes a session only
    // when it holds none, so this never takes a live batch's pictures). iOS: PhotoScanSession.purgeStaleBatches.
    PhotoScanSession.cleanupLeftovers(context)
    val settings = graph.appSettings
    return PhotoScanSession(
        context = context,
        localModelFlatten = { settings.preferences.value.photoScanLocalModelFlatten },
        rightToLeft = true,
        cloudAssist = {
            if (!settings.preferences.value.photoScanCloudAssist) {
                null
            } else {
                PhotoCloudAssistService.configuration(graph.translationSettings)?.let { configuration ->
                    cloudAssistOf(PhotoCloudAssistService(configuration))
                }
            }
        }
    )
}

/**
 * The session asks with a small JPEG and wants corners as fractions of it; the service answers in whatever
 * coordinates the image says its pixels map to, so the mapping here is "pixels to fractions" and what comes back
 * is already checked (clockwise and convex as the model gave it, at least 10 % of the picture, at most 2 % outside).
 */
internal fun cloudAssistOf(service: PhotoCloudAssistService): PhotoScanCloudAssist =
    PhotoScanCloudAssist { jpeg, width, height ->
        val image = PhotoCloudAssistImage(jpeg, width, height) { p -> Pt(p.x / width, p.y / height) }
        service.suggest(image)?.corners
    }

package com.jerreader.android.library

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Test

/** Keep every input in this long, real-photo run. The separate review test
 * deliberately removes a page to verify deletion and the remaining order. */
class PhotoBatchBookTest {
    @Test
    fun editAndPublishAll31PhotosAndReopenOnPageTwo() {
        val path = checkNotNull(InstrumentationRegistry.getArguments().getString("jerreaderPhotoDir"))
        val folder = File(path)
        check(folder.listFiles().orEmpty().count { it.isFile && it.extension.lowercase() == "jpg" } == 31)
        PhotoScanFlowTest().runFlow(folder, generate = true, keepEveryPage = true)
    }
}

package com.jerreader.android.reader

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.library.PublicationIntegrity
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.readium.r2.shared.ExperimentalReadiumApi

/** Local fixtures staged by the validation wrapper, never bundled with the app. */
@OptIn(ExperimentalReadiumApi::class)
class ReaderOutlineRecoveryTest {
    @Test
    fun normalAndMissingOutlinesResolveToTheExpectedLocalChapters() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue("Requires staged outline fixtures",
            InstrumentationRegistry.getArguments().getString("jerreaderPhotoDir") == "/data/local/tmp/jerreader-photos")
        val context = instrumentation.targetContext
        val readium = ReadiumEnvironment(context)
        for ((id, count) in listOf(3 to 8, 4 to 5, 5 to 14)) {
            val source = File.createTempFile("outline-", ".epub", context.cacheDir)
            try {
                val fd = instrumentation.uiAutomation.executeShellCommand(
                    "cat /data/local/tmp/jerreader-photos/books/$id.epub"
                )
                ParcelFileDescriptor.AutoCloseInputStream(fd).use { stream ->
                    source.outputStream().use { stream.copyTo(it) }
                }
                check(source.length() > 0) { "Missing fixture $id" }
                val snapshot = PublicationIntegrity.capture(source)
                val asset = checkNotNull(readium.assetRetriever.retrieve(source).getOrNull())
                val book = checkNotNull(readium.publicationOpener.open(asset, allowUserInteraction = false).getOrNull())
                try {
                    val outline = EpubOutline.resolve(source, book.tableOfContents, book.readingOrder)
                    assertEquals("book $id", count, outline.size)
                    val addresses = book.readingOrder.map { it.url().toString().substringBefore('#') }
                    for (link in outline) {
                        check(link.url().toString().substringBefore('#') in addresses)
                        check(!link.title.isNullOrBlank())
                    }
                } finally {
                    book.close()
                }
                check(PublicationIntegrity.isUnchanged(snapshot))
            } finally {
                source.delete()
            }
        }
    }
}

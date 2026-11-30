package com.jerreader.android.comic

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicArchiveAndStateTest {
    @Test
    fun pageEntriesUseNaturalPathSegmentOrderAndSkipHiddenFiles() {
        val temp = File.createTempFile("comic-natural-sort", ".cbz")
        try {
            FileOutputStream(temp).use { out ->
                ZipOutputStream(out).use { zip ->
                    listOf(
                        "vol1/page_10.jpg",
                        "vol1/page_2.jpg",
                        "vol1/page_1.jpg",
                        "__MACOSX/vol1/._page_1.jpg",
                        "vol1/.DS_Store",
                        "vol2/page_1.png",
                        "vol10/page_1.png",
                        "nested/ComicInfo.xml"
                    ).forEach { name ->
                        zip.putNextEntry(ZipEntry(name))
                        if (name.endsWith("ComicInfo.xml")) {
                            val xml = ComicArchive.infoXml(
                                title = "Natural Comic",
                                author = "Author",
                                language = "en",
                                direction = ComicReadingDirection.LEFT_TO_RIGHT,
                                pageCount = 5
                            )
                            zip.write(xml.toByteArray())
                        } else {
                            zip.write(byteArrayOf(1, 2, 3))
                        }
                        zip.closeEntry()
                    }
                }
            }

            ZipFile(temp).use { zip ->
                val entries = ComicArchive.pageEntries(zip)
                assertEquals(
                    listOf(
                        "vol1/page_1.jpg",
                        "vol1/page_2.jpg",
                        "vol1/page_10.jpg",
                        "vol2/page_1.png",
                        "vol10/page_1.png"
                    ),
                    entries
                )
                val info = ComicArchive.info(zip)
                assertEquals("Natural Comic", info.title)
                assertEquals("Author", info.writer)
                assertEquals("en", info.language)
                assertEquals(false, info.rightToLeft)
            }
        } finally {
            temp.delete()
        }
    }

    @Test
    fun unitRectMatchesByIouAndRejectsWideManualBoxAroundSmallBalloon() {
        val balloon = ComicUnitRect(0.20, 0.30, 0.15, 0.20)
        val jittered = ComicUnitRect(0.205, 0.305, 0.148, 0.198)
        val wideBox = ComicUnitRect(0.05, 0.10, 0.60, 0.60)
        assertTrue(balloon.matches(jittered))
        assertFalse(balloon.matches(wideBox))
    }

    @Test
    fun bookStateTracksLearnedChanges() {
        val empty = ComicBookState()
        assertFalse(empty.hasLearnedChanges)
        val withNotText = empty.copy(notText = mapOf(0 to listOf(ComicUnitRect(0.1, 0.1, 0.2, 0.2))))
        assertTrue(withNotText.hasLearnedChanges)
    }
}

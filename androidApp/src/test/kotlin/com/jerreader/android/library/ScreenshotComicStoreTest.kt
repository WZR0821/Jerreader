package com.jerreader.android.library

import com.jerreader.shared.manga.ScreenshotBands
import com.jerreader.shared.manga.ScreenshotFingerprint
import com.jerreader.shared.manga.ScreenshotSizeBands
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 成册记录第 2 版 (2.10.0): `source` says 截图 or 拍照; a record written before
 * (version 1, no `source`) reads as a screenshot comic. iOS keeps the same
 * rule in `ScreenshotComicRecord` (version 2).
 */
class ScreenshotComicStoreTest {
    private lateinit var root: File

    @Before
    fun makeRoot() {
        root = Files.createTempDirectory("screenshot-comics").toFile()
    }

    @After
    fun removeRoot() {
        root.deleteRecursively()
    }

    private fun record(source: ScreenshotComicSource? = null): ScreenshotComicRecord {
        val page = ScreenshotComicPage("ab12", ScreenshotFingerprint(0x1234L, -2L, 2, 2, intArrayOf(0, 64, 128, 255)))
        val bands = listOf(ScreenshotSizeBands(1080, 2400, ScreenshotBands(96, 48)))
        return if (source == null) {
            ScreenshotComicRecord(bands, listOf(page), 10L, 20L)
        } else {
            ScreenshotComicRecord(bands, listOf(page), 10L, 20L, source)
        }
    }

    @Test
    fun theRecordIsVersionTwoAndKeepsItsSource() {
        assertEquals(2, ScreenshotComicRecord.VERSION)
        val photo = record(ScreenshotComicSource.PHOTO)
        val json = photo.toJson()
        assertEquals(2, json.getInt("version"))
        assertEquals("photo", json.getString("source"))
        val back = ScreenshotComicRecord.fromJson(JSONObject(json.toString()))
        assertEquals(ScreenshotComicSource.PHOTO, back.source)
        assertEquals(photo.pages.single().sha256, back.pages.single().sha256)
        assertEquals(listOf(0, 64, 128, 255), back.pages.single().fingerprint.thumb.toList())
        assertEquals(photo.bands, back.bands)
    }

    @Test
    fun aRecordWithoutASourceIsAScreenshotComic() {
        val old = record().toJson().apply {
            put("version", 1)
            remove("source")
        }
        val back = ScreenshotComicRecord.fromJson(old)
        assertEquals(ScreenshotComicSource.SCREENSHOT, back.source)
        assertEquals("screenshot", record().toJson().getString("source"))
    }

    @Test
    fun aNewerVersionIsRefused() {
        val future = record().toJson().put("version", 3)
        val refused = runCatching { ScreenshotComicRecord.fromJson(future) }.isFailure
        assertTrue(refused)
    }

    @Test
    fun unknownSourcesReadAsScreenshot() {
        assertEquals(ScreenshotComicSource.SCREENSHOT, ScreenshotComicSource.fromRaw(null))
        assertEquals(ScreenshotComicSource.SCREENSHOT, ScreenshotComicSource.fromRaw("scan"))
        assertEquals(ScreenshotComicSource.PHOTO, ScreenshotComicSource.fromRaw("photo"))
    }

    @Test
    fun theStoreTellsWhereEachComicCameFrom() {
        val store = ScreenshotComicStore(root)
        assertTrue(store.ids.value.isEmpty())
        assertTrue(store.save("BOOK-A", record(ScreenshotComicSource.PHOTO)))
        assertTrue(store.save("book-b", record(ScreenshotComicSource.SCREENSHOT)))
        assertEquals(setOf("book-a", "book-b"), store.ids.value)
        assertEquals(ScreenshotComicSource.PHOTO, store.source("book-a"))
        assertEquals(ScreenshotComicSource.SCREENSHOT, store.source("BOOK-B"))
        assertNull(store.source("book-c"))
        assertTrue(store.isScreenshotComic("Book-A"))

        // A fresh store (the next launch) reads the sources back from the files.
        val reopened = ScreenshotComicStore(root)
        assertEquals(mapOf("book-a" to ScreenshotComicSource.PHOTO, "book-b" to ScreenshotComicSource.SCREENSHOT), reopened.sources.value)
        assertEquals(ScreenshotComicSource.PHOTO, reopened.record("book-a")?.source)

        store.remove("book-a")
        assertFalse(store.isScreenshotComic("book-a"))
        assertNull(store.source("book-a"))
        assertNotNull(store.record("book-b"))
    }
}

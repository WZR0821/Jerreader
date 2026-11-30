package com.jerreader.android.library

import com.jerreader.shared.domain.BookFormat
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class PublicationIntegrityTest {
    @Test fun readOnlySessionKeepsBytesAndModificationTimeUnchanged() {
        val directory = Files.createTempDirectory("jerreader-integrity-").toFile()
        val publication = File(directory, "fixture.epub")
        try {
            publication.writeBytes("immutable-publication".encodeToByteArray())
            publication.setLastModified(1_700_000_000_000)
            val snapshot = PublicationIntegrity.capture(publication)
            publication.inputStream().use { it.readBytes() }
            assertTrue(PublicationIntegrity.isUnchanged(snapshot))
        } finally { directory.deleteRecursively() }
    }

    @Test fun detectsModificationTimeChangeWithIdenticalContent() {
        val directory = Files.createTempDirectory("jerreader-integrity-").toFile()
        val publication = File(directory, "fixture.epub")
        try {
            publication.writeText("unchanged bytes")
            publication.setLastModified(1_700_000_000_000)
            val snapshot = PublicationIntegrity.capture(publication)
            assertTrue(publication.setLastModified(1_700_000_010_000))
            assertFalse(PublicationIntegrity.isUnchanged(snapshot))
        } finally { directory.deleteRecursively() }
    }

    @Test fun streamedCopyMatchesIndependentHashAndDoesNotChangeMtimeWhenVerified() {
        val directory = Files.createTempDirectory("publication-test").toFile()
        try {
            val bytes = ByteArray(256 * 1024 + 7) { (it % 251).toByte() }
            val destination = File(directory, "book.epub")
            val snapshot = bytes.inputStream().use { PublicationIntegrity.copyAndCapture(it, destination) }
            val independentHash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
            assertEquals(independentHash, snapshot.sha256)
            assertEquals(bytes.size.toLong(), snapshot.byteCount)
            repeat(3) { assertTrue(PublicationIntegrity.isUnchanged(snapshot)) }
            assertEquals(snapshot.lastModified, destination.lastModified())
            assertArrayEquals(bytes, destination.readBytes())
        } finally { directory.deleteRecursively() }
    }
    @Test fun copyOverTheLimitStopsEarlyAndLeavesNothingBehind() {
        val directory = Files.createTempDirectory("publication-test").toFile()
        try {
            val bytes = ByteArray(1024 * 1024) { (it % 251).toByte() }
            val destination = File(directory, "comic.cbz.part")
            var consumed = 0L
            val counting = object : java.io.FilterInputStream(bytes.inputStream()) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    super.read(buffer, offset, length).also { if (it > 0) consumed += it }
            }
            assertThrows(LibraryImportException.FileTooLarge::class.java) {
                counting.use { PublicationIntegrity.copyAndCapture(it, destination, maximumBytes = 200L * 1024) }
            }
            assertFalse(destination.exists())
            // Stopped at the first read past the limit, not after reading the whole source.
            assertTrue(consumed < bytes.size)
        } finally { directory.deleteRecursively() }
    }

    @Test fun copyAtTheLimitIsKept() {
        val directory = Files.createTempDirectory("publication-test").toFile()
        try {
            val bytes = ByteArray(200 * 1024) { (it % 13).toByte() }
            val destination = File(directory, "book.epub.part")
            val snapshot = bytes.inputStream().use {
                PublicationIntegrity.copyAndCapture(it, destination, maximumBytes = bytes.size.toLong())
            }
            assertEquals(bytes.size.toLong(), snapshot.byteCount)
            assertArrayEquals(bytes, destination.readBytes())
        } finally { directory.deleteRecursively() }
    }

    /** iOS `EPUBImportService.validateFileSize` and its `BookImportError.fileTooLarge` text. */
    @Test fun importLimitsMatchIOS() {
        val megabyte = 1024L * 1024L
        assertEquals(20 * megabyte, ImportSizeLimits.maximumBytes(BookFormat.TXT, asComic = false))
        assertEquals(100 * megabyte, ImportSizeLimits.maximumBytes(BookFormat.DOCX, asComic = false))
        assertEquals(300 * megabyte, ImportSizeLimits.maximumBytes(BookFormat.EPUB, asComic = false))
        assertEquals(300 * megabyte, ImportSizeLimits.maximumBytes(BookFormat.PDF, asComic = false))
        assertEquals(600 * megabyte, ImportSizeLimits.maximumBytes(BookFormat.EPUB, asComic = true))
        assertEquals(600 * megabyte, ImportSizeLimits.maximumBytes(BookFormat.PDF, asComic = true))
        for (format in listOf(
            BookFormat.AZW3,
            BookFormat.MOBI,
            BookFormat.CBZ
        )) {
            assertEquals(600 * megabyte, ImportSizeLimits.maximumBytes(format, asComic = false))
        }
        // An EPUB may turn out to be pictures, so it is copied under the comics' limit.
        assertEquals(600 * megabyte, ImportSizeLimits.copyLimit(BookFormat.EPUB, asComic = false))
        assertEquals(300 * megabyte, ImportSizeLimits.copyLimit(BookFormat.PDF, asComic = false))
        assertEquals(
            "文件过大。当前上限为 TXT 20 MB、DOCX 100 MB、EPUB/PDF 300 MB、漫画 600 MB。",
            LibraryImportException.FileTooLarge.message
        )
    }

    @Test fun detectsSameLengthTamperEvenIfModificationTimeRestored() {
        val directory = Files.createTempDirectory("publication-test").toFile()
        try {
            val file = File(directory, "book.epub").apply { writeText("original") }
            val snapshot = PublicationIntegrity.capture(file)
            file.writeText("tampered"); file.setLastModified(snapshot.lastModified)
            assertFalse(PublicationIntegrity.isUnchanged(snapshot))
        } finally { directory.deleteRecursively() }
    }
}

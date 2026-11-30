package com.jerreader.shared.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BookFormatTest {
    @Test
    fun resolvesSupportedExtensionsCaseInsensitively() {
        assertEquals(BookFormat.EPUB, BookFormat.fromFileName("日文竖排.EPUB"))
        assertEquals(BookFormat.PDF, BookFormat.fromFileName("sample.pdf"))
        assertEquals(BookFormat.DOCX, BookFormat.fromFileName("notes.Docx"))
        assertEquals(BookFormat.TXT, BookFormat.fromFileName("plain.txt"))
    }

    /** 2.2.0: AZW3, MOBI and CBZ come in as comics; EPUB and PDF only when chosen. */
    @Test
    fun resolvesComicFiles() {
        assertEquals(BookFormat.AZW3, BookFormat.fromFileName("漫画.AZW3"))
        assertEquals(BookFormat.MOBI, BookFormat.fromFileName("volume.mobi"))
        assertEquals(BookFormat.CBZ, BookFormat.fromFileName("chapter.cbz"))
        assertTrue(BookFormat.AZW3.isComicFile && BookFormat.MOBI.isComicFile && BookFormat.CBZ.isComicFile)
        assertFalse(BookFormat.EPUB.isComicFile || BookFormat.PDF.isComicFile)
    }

    @Test
    fun rejectsUnsupportedOrExtensionlessFiles() {
        assertNull(BookFormat.fromFileName("old.doc"))
        assertNull(BookFormat.fromFileName("comic.cbr"))
        assertNull(BookFormat.fromFileName("README"))
    }
}

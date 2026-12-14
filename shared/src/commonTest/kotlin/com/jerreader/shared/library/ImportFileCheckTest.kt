package com.jerreader.shared.library

import com.jerreader.shared.ui.IMPORT_MIME_BINARY
import com.jerreader.shared.ui.IMPORT_MIME_ZIP
import com.jerreader.shared.ui.IMPORT_MIME_ZIP_WINDOWS
import com.jerreader.shared.ui.mimeTypes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 2.10.0 §2.5: the picker's MIME groups (each format's own types, plain
 * binary data, and ZIP for the formats that are ZIP files) and the check of
 * a picked file's first bytes against its name.
 */
class ImportFileCheckTest {
    // MARK: MIME groups

    @Test
    fun everyFormatListsItsOwnTypesAndPlainBinary() {
        val official = mapOf(
            LibraryImportChoice.EPUB to listOf("application/epub+zip"),
            LibraryImportChoice.PDF to listOf("application/pdf"),
            LibraryImportChoice.WORD to listOf("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            LibraryImportChoice.TXT to listOf("text/plain"),
            LibraryImportChoice.AZW3 to listOf("application/vnd.amazon.mobi8-ebook"),
            LibraryImportChoice.MOBI to listOf("application/x-mobipocket-ebook"),
            LibraryImportChoice.CBZ to listOf("application/vnd.comicbook+zip", "application/x-cbz")
        )
        for ((choice, types) in official) {
            for (shelf in LibraryShelfKind.entries) {
                val listed = choice.mimeTypes(shelf)
                types.forEach { assertTrue(it in listed, "$choice lists $it") }
                assertTrue(IMPORT_MIME_BINARY in listed, "$choice lists plain binary data")
            }
        }
    }

    @Test
    fun theZipFormatsAlsoListBothZipTypesAndTheOthersDoNot() {
        val zipFormats = setOf(LibraryImportChoice.EPUB, LibraryImportChoice.WORD, LibraryImportChoice.CBZ)
        for (choice in official()) {
            val listed = choice.mimeTypes(LibraryShelfKind.COMICS)
            if (choice in zipFormats) {
                assertTrue(IMPORT_MIME_ZIP in listed, "$choice lists application/zip")
                assertTrue(IMPORT_MIME_ZIP_WINDOWS in listed, "$choice lists application/x-zip-compressed")
            } else {
                assertFalse(IMPORT_MIME_ZIP in listed, "$choice does not list application/zip")
            }
        }
    }

    @Test
    fun allUnionsEveryFormatOfTheSectionWithoutRepeats() {
        for (shelf in LibraryShelfKind.entries) {
            val all = LibraryImportChoice.ALL.mimeTypes(shelf)
            assertEquals(all.distinct(), all)
            LibraryShelfPolicy.importChoices(shelf).filter { it.isInAll }.forEach { choice ->
                assertTrue(all.containsAll(choice.mimeTypes(shelf)), "${shelf.storageValue} 全部 holds $choice")
            }
        }
        assertEquals(listOf("image/*"), LibraryImportChoice.SCREENSHOTS.mimeTypes(LibraryShelfKind.COMICS))
    }

    private fun official() = listOf(
        LibraryImportChoice.EPUB, LibraryImportChoice.PDF, LibraryImportChoice.WORD, LibraryImportChoice.TXT,
        LibraryImportChoice.AZW3, LibraryImportChoice.MOBI, LibraryImportChoice.CBZ
    )

    // MARK: Each format, right and wrong

    @Test
    fun epubIsAZipWithAMimetypeEntry() {
        assertTrue(ImportFileCheck.matches("epub", zip("mimetype", "application/epub+zip")))
        assertTrue(ImportFileCheck.matches("EPUB", zip("mimetype", "application/epub+zip")))
        // The mimetype entry is not first in some books; the container file or the type string still say EPUB.
        assertTrue(ImportFileCheck.matches("epub", zip("META-INF/container.xml", "<container/>")))
        assertTrue(ImportFileCheck.matches("epub", zip("OEBPS/a.xhtml", "x") + zip("mimetype", "application/epub+zip")))
        // A DOCX, a CBZ, a PDF and plain text named .epub.
        assertFalse(ImportFileCheck.matches("epub", docx()))
        assertFalse(ImportFileCheck.matches("epub", zip("001.png", "png")))
        assertFalse(ImportFileCheck.matches("epub", pdf()))
        assertFalse(ImportFileCheck.matches("epub", "hello".encodeToByteArray()))
        assertFalse(ImportFileCheck.matches("epub", ByteArray(0)))
    }

    @Test
    fun docxIsAZipWithWordParts() {
        assertTrue(ImportFileCheck.matches("docx", docx()))
        assertFalse(ImportFileCheck.matches("docx", zip("mimetype", "application/epub+zip")))
        assertFalse(ImportFileCheck.matches("docx", zip("[Content_Types].xml", "x") + zip("xl/workbook.xml", "x")))
        assertFalse(ImportFileCheck.matches("docx", pdf()))
        assertFalse(ImportFileCheck.matches("docx", "text".encodeToByteArray()))
    }

    @Test
    fun cbzIsAZip() {
        assertTrue(ImportFileCheck.matches("cbz", zip("001.jpg", "jpeg")))
        assertFalse(ImportFileCheck.matches("cbz", pdf()))
        assertFalse(ImportFileCheck.matches("cbz", "Rar!".encodeToByteArray() + ByteArray(40)))
        assertFalse(ImportFileCheck.matches("cbz", ByteArray(0)))
        // An empty archive has no first entry.
        assertFalse(ImportFileCheck.matches("cbz", byteArrayOf(0x50, 0x4B, 0x05, 0x06) + ByteArray(18)))
    }

    @Test
    fun pdfStartsWithItsMarker() {
        assertTrue(ImportFileCheck.matches("pdf", pdf()))
        assertTrue(ImportFileCheck.matches("pdf", "\n\n  ".encodeToByteArray() + pdf()))
        assertFalse(ImportFileCheck.matches("pdf", "just text".encodeToByteArray()))
        assertFalse(ImportFileCheck.matches("pdf", zip("mimetype", "application/epub+zip")))
        assertFalse(ImportFileCheck.matches("pdf", ByteArray(2000) { 'a'.code.toByte() } + pdf()))
        assertFalse(ImportFileCheck.matches("pdf", ByteArray(0)))
    }

    @Test
    fun azw3AndMobiHaveBookmobiAtOffset60() {
        for (extension in listOf("azw3", "mobi")) {
            assertTrue(ImportFileCheck.matches(extension, palmDatabase("BOOKMOBI")))
            assertFalse(ImportFileCheck.matches(extension, palmDatabase("TEXtREAd")), "$extension: a PalmDoc")
            assertFalse(ImportFileCheck.matches(extension, pdf() + ByteArray(100)))
            assertFalse(ImportFileCheck.matches(extension, "BOOKMOBI".encodeToByteArray()), "$extension: marker at the wrong place")
            assertFalse(ImportFileCheck.matches(extension, ByteArray(10)))
        }
    }

    @Test
    fun txtIsTextInAnyOfTheCommonEncodings() {
        assertTrue(ImportFileCheck.matches("txt", "第一段。\n\nSecond paragraph.".encodeToByteArray()))
        assertTrue(ImportFileCheck.matches("txt", ByteArray(0)))
        assertTrue(ImportFileCheck.matches("TXT", "plain".encodeToByteArray()))
        // UTF-8 cut in the middle of a character, as a head of the file's start can be.
        assertTrue(ImportFileCheck.matches("txt", "字".repeat(100).encodeToByteArray().copyOf(299)))
        // UTF-8 with a mark, UTF-16 with either mark (they hold NUL bytes).
        assertTrue(ImportFileCheck.matches("txt", byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "a".encodeToByteArray()))
        assertTrue(ImportFileCheck.matches("txt", byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x61, 0x00, 0x62, 0x00)))
        assertTrue(ImportFileCheck.matches("txt", byteArrayOf(0xFE.toByte(), 0xFF.toByte(), 0x00, 0x61)))
        // GB18030 ("你好，世界") and Shift_JIS ("こんにちは") are not UTF-8 but are all printable bytes.
        assertTrue(ImportFileCheck.matches("txt", bytes(0xC4, 0xE3, 0xBA, 0xC3, 0xA3, 0xAC, 0xCA, 0xC0, 0xBD, 0xE7)))
        assertTrue(ImportFileCheck.matches("txt", bytes(0x82, 0xB1, 0x82, 0xF1, 0x82, 0xC9, 0x82, 0xBF, 0x82, 0xCD)))
        // A PDF, a ZIP, a picture and arbitrary binary data named .txt.
        assertFalse(ImportFileCheck.matches("txt", pdf()))
        assertFalse(ImportFileCheck.matches("txt", zip("mimetype", "application/epub+zip")))
        assertFalse(ImportFileCheck.matches("txt", bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(40) { 7 }))
        assertFalse(ImportFileCheck.matches("txt", bytes(0xFF, 0xD8, 0xFF, 0xE0) + "JFIF".encodeToByteArray()))
        assertFalse(ImportFileCheck.matches("txt", "text\u0000more".encodeToByteArray()))
        assertFalse(ImportFileCheck.matches("txt", ByteArray(200) { (it % 31).toByte() }))
        assertFalse(ImportFileCheck.matches("txt", palmDatabase("BOOKMOBI")))
    }

    @Test
    fun otherExtensionsAreNotChecked() {
        assertFalse(ImportFileCheck.knows("doc"))
        assertFalse(ImportFileCheck.knows(""))
        assertFalse(ImportFileCheck.matches("rtf", "text".encodeToByteArray()))
        assertNull(ImportFileCheck.mismatchMessage("jpg"))
        assertTrue(listOf("epub", "pdf", "docx", "txt", "azw3", "mobi", "cbz").all(ImportFileCheck::knows))
    }

    @Test
    fun theMessageNamesTheFormatAsTheImportSheetDoes() {
        assertEquals("这不是 EPUB 文件，请重新选择。", ImportFileCheck.mismatchMessage("epub"))
        assertEquals("这不是 TXT 文件，请重新选择。", ImportFileCheck.mismatchMessage("TXT"))
        assertEquals("这不是 AZW3 文件，请重新选择。", ImportFileCheck.mismatchMessage(".azw3"))
        // Same wording as the name check's message for one format.
        assertEquals(
            LibraryShelfPolicy.wrongFileMessage(LibraryImportChoice.CBZ, LibraryShelfKind.COMICS),
            ImportFileCheck.mismatchMessage("cbz")
        )
    }

    // MARK: Bytes

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun pdf() = "%PDF-1.7\n1 0 obj\n<<>>\nendobj\n".encodeToByteArray()

    private fun docx() = zip("[Content_Types].xml", "<Types/>") + zip("word/document.xml", "<w:document/>")

    private fun palmDatabase(marker: String): ByteArray {
        val file = ByteArray(80)
        marker.encodeToByteArray().copyInto(file, 60)
        return file
    }

    /** A ZIP's first local file header and the entry's (stored) bytes, enough for the first-bytes check. */
    private fun zip(name: String, content: String): ByteArray {
        val nameBytes = name.encodeToByteArray()
        val data = content.encodeToByteArray()
        val header = ByteArray(30)
        header[0] = 0x50; header[1] = 0x4B; header[2] = 0x03; header[3] = 0x04
        header[4] = 20
        header[18] = data.size.toByte(); header[22] = data.size.toByte()
        header[26] = nameBytes.size.toByte()
        return header + nameBytes + data
    }
}

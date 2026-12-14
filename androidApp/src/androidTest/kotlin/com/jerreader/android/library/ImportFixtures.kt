package com.jerreader.android.library

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import com.jerreader.android.library.ImportFixtureRegistry.Sample
import com.jerreader.android.library.ImportFixtureRegistry.TreeEntry
import com.jerreader.android.test.createSyntheticEpub
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 2.10.0 §2.5: one sample of every format the library imports, served by
 * [ImportFixtureProvider] under types the system picker would grey out
 * (plain binary data, ZIP), and files whose name says one thing and whose
 * bytes another, and hands them to the provider in the app ([install]).
 */
object ImportFixtures {
    const val AUTHORITY = ImportFixtureRegistry.AUTHORITY
    const val BINARY = ImportFixtureRegistry.BINARY
    const val ZIP = ImportFixtureRegistry.ZIP
    const val TREE_ROOT = ImportFixtureRegistry.TREE_ROOT

    private val cache = HashMap<String, ByteArray>()
    private fun cached(key: String, build: () -> ByteArray): () -> ByteArray = {
        synchronized(cache) { cache.getOrPut(key, build) }
    }

    /** What each of these is imported as: the format and whether it ends up a comic. */
    val good: List<Sample> = listOf(
        Sample("样本.epub", BINARY, cached("epub") { epub("fixture-a") }),
        Sample("新书.epub", ZIP, cached("epub2") { epub("fixture-b") }),
        Sample("样本.pdf", BINARY, cached("pdf") { pdf() }),
        Sample("样本.docx", ZIP, cached("docx") { docx() }),
        Sample("样本.txt", BINARY, cached("txt") { "第一段。\n\nSecond paragraph.".encodeToByteArray() }),
        Sample("样本.cbz", ZIP, cached("cbz") { cbz() }),
        Sample("样本.azw3", BINARY, cached("azw3") { mobiComic() }),
        Sample("样本.mobi", BINARY, cached("mobi") { mobiComic(title = "Second Volume") })
    )

    /** Named as one format, made of another. */
    val wrong: List<Sample> = listOf(
        Sample("冒充.epub", ZIP, cached("fake-epub") { docx() }),
        Sample("冒充.txt", BINARY, cached("fake-txt") { pdf() }),
        Sample("冒充.pdf", BINARY, cached("fake-pdf") { "这不是 PDF，只是一段文字。".encodeToByteArray() }),
        Sample("冒充.docx", ZIP, cached("fake-docx") { epub("fixture-c") }),
        Sample("冒充.mobi", BINARY, cached("fake-mobi") { "这不是 MOBI。".encodeToByteArray() }),
        Sample("冒充.cbz", BINARY, cached("fake-cbz") { pdf() })
    )

    fun sample(name: String): Sample? = (good + wrong).firstOrNull { it.name == name }

    // MARK: A folder tree, as a document provider shows it

    /**
     * The tree by modified time (newest first): 样本.azw3 (7000) > 冒充.epub (6000) > 样本.pdf (5000) >
     * 样本.cbz (4000) > 新书.epub (3000) > 样本.docx (2000) > 样本.txt (1000); the picture and the hidden
     * folder's book (8000, 9000) are never listed.
     */
    private fun entry(path: String, modified: Long, sampleName: String) =
        TreeEntry(path, modified, checkNotNull(good.firstOrNull { it.name == sampleName } ?: wrong.firstOrNull { it.name == sampleName }).bytes)

    val tree: List<TreeEntry> = listOf(
        TreeEntry("root/近期", 0),
        entry("root/近期/新书.epub", 3_000, "新书.epub"),
        TreeEntry("root/近期/子目录", 0),
        entry("root/近期/子目录/样本.pdf", 5_000, "样本.pdf"),
        entry("root/样本.txt", 1_000, "样本.txt"),
        entry("root/样本.docx", 2_000, "样本.docx"),
        TreeEntry("root/相册", 0),
        TreeEntry("root/相册/封面.jpg", 9_000) { jpeg(0xFF3366) },
        TreeEntry("root/漫画", 0),
        entry("root/漫画/样本.cbz", 4_000, "样本.cbz"),
        entry("root/漫画/样本.azw3", 7_000, "样本.azw3"),
        entry("root/冒充.epub", 6_000, "冒充.epub"),
        TreeEntry("root/.隐藏", 0),
        entry("root/.隐藏/藏起来的.epub", 8_000, "新书.epub")
    )

    /** Hands the provider (in the app, debug builds) these files; every test starts with it. */
    fun install() {
        ImportFixtureRegistry.samples = good + wrong
        ImportFixtureRegistry.tree = tree
    }

    // MARK: Builders

    private fun epub(identifier: String): ByteArray {
        val file = File.createTempFile("fixture", ".epub")
        try {
            createSyntheticEpub(file, identifier = identifier)
            return file.readBytes()
        } finally {
            file.delete()
        }
    }

    private fun pdf(): ByteArray {
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
            page.canvas.drawText("Jerreader import fixture", 48f, 72f, Paint().apply { textSize = 18f })
            document.finishPage(page)
            val output = ByteArrayOutputStream()
            document.writeTo(output)
            return output.toByteArray()
        } finally {
            document.close()
        }
    }

    private fun docx(): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("[Content_Types].xml"))
            zip.write("""<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>""".encodeToByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(
                """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                      <w:body><w:p><w:r><w:t>这是 DOCX 导入样本。</w:t></w:r></w:p></w:body>
                    </w:document>
                """.trimIndent().encodeToByteArray()
            )
            zip.closeEntry()
        }
        return output.toByteArray()
    }

    private fun cbz(): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            listOf(0xCC3333, 0x33CC33, 0x3333CC).forEachIndexed { index, color ->
                zip.putNextEntry(ZipEntry("%03d.png".format(index + 1)))
                zip.write(picture(color, Bitmap.CompressFormat.PNG))
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun jpeg(color: Int): ByteArray = picture(color, Bitmap.CompressFormat.JPEG)

    private fun picture(rgb: Int, format: Bitmap.CompressFormat): ByteArray {
        val bitmap = Bitmap.createBitmap(160, 240, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(Color.rgb((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF))
            drawText("Jerreader", 20f, 120f, Paint().apply { textSize = 24f; color = Color.WHITE })
        }
        val output = ByteArrayOutputStream()
        check(bitmap.compress(format, 90, output))
        bitmap.recycle()
        return output.toByteArray()
    }

    /**
     * A MOBI comic as shared MobiByteSourceTest builds it (fixed layout, two
     * pages that are real pictures), under the name AZW3 or MOBI alike.
     */
    private fun mobiComic(title: String = "First Volume"): ByteArray {
        val text = "<html><body><img recindex=\"00001\"/><img recindex=\"00002\"/></body></html>".encodeToByteArray()
        val records = listOf(
            mobiRecordZero(text.size, title), text,
            picture(0xCC3333, Bitmap.CompressFormat.JPEG), picture(0x3333CC, Bitmap.CompressFormat.PNG)
        )
        val header = ByteArray(78)
        "synthetic".encodeToByteArray().copyInto(header, 0)
        "BOOKMOBI".encodeToByteArray().copyInto(header, 60)
        putU16(header, 76, records.size)
        val listing = ByteArray(records.size * 8)
        var offset = 78 + listing.size + 2
        records.forEachIndexed { index, record ->
            putU32(listing, index * 8, offset.toLong())
            putU16(listing, index * 8 + 6, index)
            offset += record.size
        }
        var file = header + listing + ByteArray(2)
        for (record in records) file += record
        return file
    }

    private fun mobiRecordZero(textLength: Int, title: String): ByteArray {
        val headerLength = 0xE8
        val exth = exth(listOf(122 to "true", 503 to title, 524 to "ja", 527 to "rtl"))
        val name = "Fallback Name".encodeToByteArray()
        val mobi = ByteArray(headerLength)
        "MOBI".encodeToByteArray().copyInto(mobi, 0)
        putU32(mobi, 4, headerLength.toLong())
        putU32(mobi, 8, 2)
        putU32(mobi, 0x1C - 16, 65_001)
        putU32(mobi, 0x24 - 16, 6)
        putU32(mobi, 0x54 - 16, (16 + headerLength + exth.size).toLong())
        putU32(mobi, 0x58 - 16, name.size.toLong())
        putU32(mobi, 0x6C - 16, 2)
        putU32(mobi, 0x80 - 16, 0x40)
        putU32(mobi, 0xA8 - 16, 0xFFFF_FFFFL)
        putU32(mobi, 0xAC - 16, 0)
        val palmDoc = ByteArray(16)
        putU16(palmDoc, 0, 1)
        putU32(palmDoc, 4, textLength.toLong())
        putU16(palmDoc, 8, 1)
        putU16(palmDoc, 10, 4_096)
        return palmDoc + mobi + exth + name + ByteArray(2)
    }

    private fun exth(entries: List<Pair<Int, String>>): ByteArray {
        var body = ByteArray(0)
        for ((type, value) in entries) {
            val bytes = value.encodeToByteArray()
            val entry = ByteArray(8)
            putU32(entry, 0, type.toLong())
            putU32(entry, 4, (bytes.size + 8).toLong())
            body += entry + bytes
        }
        val head = ByteArray(12)
        "EXTH".encodeToByteArray().copyInto(head, 0)
        putU32(head, 4, (body.size + 12).toLong())
        putU32(head, 8, entries.size.toLong())
        val block = head + body
        return block + ByteArray((4 - block.size % 4) % 4)
    }

    private fun putU16(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value shr 8).toByte()
        target[offset + 1] = value.toByte()
    }

    private fun putU32(target: ByteArray, offset: Int, value: Long) {
        target[offset] = (value shr 24).toInt().toByte()
        target[offset + 1] = (value shr 16).toInt().toByte()
        target[offset + 2] = (value shr 8).toInt().toByte()
        target[offset + 3] = value.toInt().toByte()
    }
}

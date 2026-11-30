package com.jerreader.shared.manga

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The random-access entry points of [MobiComicExtractor] read the same comic
 * as the whole-file ones (which shared/parity/mobi_comic.json checks), while
 * reading only the structure and a few bytes of each image until a page's
 * image is asked for.
 */
class MobiByteSourceTest {
    @Test
    fun sourceReadsTheSameComicAsTheWholeFile() {
        val file = syntheticComic()
        val whole = MobiComicExtractor.extract(file)
        val source = CountingSource(file)
        val streamed = MobiComicExtractor.extract(source)

        assertEquals(whole, streamed)
        assertEquals(listOf(3, 2), streamed.pages.map { it.record })
        assertEquals(
            listOf(MobiComicExtractor.ImageType.PNG, MobiComicExtractor.ImageType.JPEG),
            streamed.pages.map { it.type }
        )
        assertEquals("Big Volume", streamed.title)
        assertEquals("ja", streamed.language)
        assertEquals(true, streamed.rightToLeft)
        assertTrue(streamed.orderFromText)

        // No page image was read whole: at most the 4 KB sample that spots a
        // repeated picture, and far less than the file in all.
        assertTrue(source.largestRead <= 4_096, "largest read ${source.largestRead}")
        assertTrue(source.totalRead < file.size / 2, "read ${source.totalRead} of ${file.size}")
    }

    @Test
    fun pageImagesAreReadOneAtATimeFromWhereTheyAre() {
        val file = syntheticComic()
        val source = CountingSource(file)
        val comic = MobiComicExtractor.extract(source)
        for (page in comic.pages) {
            val before = source.totalRead
            val image = MobiComicExtractor.imageData(source, page)
            assertEquals(page.range.count.toLong(), source.totalRead - before)
            assertContentEquals(MobiComicExtractor.imageData(file, page), image)
            assertEquals(page.type, MobiComicExtractor.imageType(image, MobiByteRange(0, image.size)))
        }
        assertContentEquals(pngImage, MobiComicExtractor.imageData(source, comic.pages[0]))
        assertContentEquals(jpegImage, MobiComicExtractor.imageData(source, comic.pages[1]))
    }

    @Test
    fun sourceFailsTheSameWay() {
        val notMobi = ByteArray(200)
        val fromBytes = assertFailsWith<MobiComicExtractor.FailureException> { MobiComicExtractor.extract(notMobi) }
        val fromSource = assertFailsWith<MobiComicExtractor.FailureException> {
            MobiComicExtractor.extract(MobiByteArraySource(notMobi))
        }
        assertEquals(MobiComicExtractor.Failure.NOT_MOBI, fromBytes.failure)
        assertEquals(fromBytes.failure, fromSource.failure)

        val file = syntheticComic()
        val page = MobiComicExtractor.extract(file).pages.first()
        val outside = page.copy(range = MobiByteRange(file.size - 4, file.size + 4))
        val failure = assertFailsWith<MobiComicExtractor.FailureException> {
            MobiComicExtractor.imageData(CountingSource(file), outside)
        }
        assertEquals(MobiComicExtractor.Failure.NO_IMAGES, failure.failure)
    }

    private class CountingSource(private val bytes: ByteArray) : MobiByteSource {
        var totalRead = 0L
            private set
        var largestRead = 0
            private set

        override val size: Long get() = bytes.size.toLong()

        override fun read(offset: Long, length: Int): ByteArray {
            totalRead += length
            largestRead = maxOf(largestRead, length)
            val start = offset.toInt()
            return bytes.copyOfRange(start, start + length)
        }
    }

    // MARK: A synthetic KF7 comic: record 0, one text record, two large images.

    private val jpegImage = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) +
        ByteArray(12_000) { 1 }
    private val pngImage = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
        ByteArray(12_000) { 2 }

    private fun syntheticComic(): ByteArray {
        // Pages reference record 3 (1-based 2 from the first image) before record 2.
        val text = "<html><body><img recindex=\"00002\"/><img recindex=\"00001\"/></body></html>"
            .encodeToByteArray()
        val records = listOf(recordZero(textLength = text.size), text, jpegImage, pngImage)
        return palmDatabase(records)
    }

    private fun recordZero(textLength: Int): ByteArray {
        val headerLength = 0xE8
        val exth = exth(listOf(122 to "true", 503 to "Big Volume", 524 to "ja", 527 to "rtl"))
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
        putU16(palmDoc, 0, 1) // no compression
        putU32(palmDoc, 4, textLength.toLong())
        putU16(palmDoc, 8, 1) // one text record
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

    private fun palmDatabase(records: List<ByteArray>): ByteArray {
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

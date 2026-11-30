package com.jerreader.shared.manga

import kotlin.math.max
import kotlin.math.min

/** A half-open byte range in a file, Swift's `Range<Int>`: `lowerBound until upperBound`. */
data class MobiByteRange(val lowerBound: Int, val upperBound: Int) {
    val count: Int get() = upperBound - lowerBound
}

/**
 * A MOBI or AZW3 file read where its records are, so a large volume need not
 * be in memory: [MobiComicExtractor] reads the record table, the headers, the
 * text records and the first bytes of each image, and a page's image only
 * when [MobiComicExtractor.imageData] is asked for it.
 */
interface MobiByteSource {
    /** The file's length in bytes. */
    val size: Long

    /** The [length] bytes at [offset]; the range lies within [size]. */
    fun read(offset: Long, length: Int): ByteArray
}

/** A file already in memory, behind the ByteArray entry points. */
class MobiByteArraySource(private val bytes: ByteArray) : MobiByteSource {
    override val size: Long get() = bytes.size.toLong()

    override fun read(offset: Long, length: Int): ByteArray {
        val start = offset.toInt()
        return bytes.copyOfRange(start, start + length)
    }
}

/**
 * Reads the page images out of a MOBI or AZW3 comic (2.2.0). Only the
 * images: the text records are decompressed just far enough to learn the
 * order the pages reference their images in. Files with any DRM are
 * refused, never decrypted. The iOS twin is
 * `Jerreader/Data/Services/MobiComicExtractor.swift`; both are checked against
 * `shared/parity/mobi_comic.json`.
 *
 * Layout (MobileRead wiki, MOBI and KF8 pages): a PalmDB file whose record 0
 * holds the PalmDOC header (16 bytes), the MOBI header and an EXTH block;
 * text records follow, then image records from "first image index". A
 * combined MOBI7 + KF8 file has a `BOUNDARY` record, the KF8 part's own
 * record 0 right after it.
 *
 * The 32-bit header fields are read as Long, as Swift's 64-bit Int holds them.
 * Every entry point taking the whole file as a ByteArray has a twin taking a
 * [MobiByteSource]; both read the same bytes, so the parity fixtures cover
 * both.
 */
object MobiComicExtractor {
    enum class Failure(val id: String) {
        NOT_MOBI("notMobi"),
        DRM_PROTECTED("drmProtected"),
        /** A text book: Jerreader only brings MOBI/AZW3 comics in. */
        NOT_COMIC("notComic"),
        NO_IMAGES("noImages")
    }

    /** What [extract] and [imageData] throw (Swift `throws Failure`). */
    class FailureException(val failure: Failure) : Exception(failure.id)

    enum class ImageType(val rawValue: String, val fileExtension: String) {
        JPEG("jpeg", "jpg"),
        PNG("png", "png"),
        GIF("gif", "gif"),
        BMP("bmp", "bmp")
    }

    data class Page(
        /** The PalmDB record the image is stored in. */
        val record: Int,
        val type: ImageType,
        /** Where its bytes are in the file; [imageData] reads just these. */
        val range: MobiByteRange
    )

    data class Comic(
        val title: String?,
        val author: String?,
        val language: String?,
        /** null when the file does not say. */
        val rightToLeft: Boolean?,
        /** Pages in reading order. */
        val pages: List<Page>,
        /**
         * Whether the order came from the pages' own references (true)
         * or from the order the images are stored in (false).
         */
        val orderFromText: Boolean
    )

    private class Kf8Part(val start: Int, val header: Header)

    private class SampleKey(val bytes: ByteArray, val count: Int) {
        override fun equals(other: Any?): Boolean =
            other is SampleKey && other.count == count && other.bytes.contentEquals(bytes)

        override fun hashCode(): Int = bytes.contentHashCode() * 31 + count
    }

    private fun fail(failure: Failure): Nothing = throw FailureException(failure)

    // MARK: - Reading

    /** @throws FailureException */
    fun extract(data: ByteArray): Comic = extract(MobiByteArraySource(data))

    /** @throws FailureException */
    fun extract(source: MobiByteSource): Comic {
        val records = recordRanges(source)
        val first = records.firstOrNull()
        if (first == null || first.count < 16 + 24) fail(Failure.NOT_MOBI)
        val header = readHeader(source, first)
        if (header.isEncrypted) fail(Failure.DRM_PROTECTED)

        // The KF8 part of a combined file, or the whole of an AZW3.
        val boundary = records.indexOfFirst { range ->
            range.count == 8 && asciiAt(source.read(range.lowerBound.toLong(), 8), 0, "BOUNDARY")
        }
        val kf8Header = if (boundary >= 0 && boundary + 1 < records.size) {
            try {
                readHeader(source, records[boundary + 1])
            } catch (rejected: FailureException) {
                null
            }
        } else {
            null
        }
        val kf8: Kf8Part? = when {
            kf8Header != null -> {
                if (kf8Header.isEncrypted) fail(Failure.DRM_PROTECTED)
                Kf8Part(boundary + 1, kf8Header)
            }
            header.fileVersion >= 8 -> Kf8Part(0, header)
            else -> null
        }

        // The first of a key wins: record 0's EXTH over the KF8 part's.
        val exth: Map<Int, ByteArray> = (kf8?.header?.exth ?: emptyMap()) + header.exth
        val firstImage = header.firstImageIndex
        if (firstImage <= 0 || firstImage >= records.size) fail(Failure.NO_IMAGES)

        val images = HashMap<Int, ImageType>()
        for (index in firstImage.toInt() until records.size) {
            val type = imageType(source, records[index])
            if (type != null) images[index] = type
        }
        if (kf8 != null && kf8.header.firstImageIndex > 0) {
            val start = kf8.start + kf8.header.firstImageIndex
            if (start < records.size) {
                for (index in start.toInt() until records.size) {
                    if (images[index] != null) continue
                    val type = imageType(source, records[index])
                    if (type != null) images[index] = type
                }
            }
        }
        if (images.isEmpty()) fail(Failure.NO_IMAGES)

        fun imageAt(record: Long): ImageType? =
            if (record < 0 || record > Int.MAX_VALUE) null else images[record.toInt()]

        val thumbnail: Long? = exth[202]?.let { integer(it) }?.let { firstImage + it }
        val cover: Long? = exth[201]?.let { integer(it) }?.let { firstImage + it }

        val fixedLayout = exth[122]?.let { it.decodeToString().lowercase() == "true" } ?: false
        val comicType = exth[123]?.let { it.decodeToString().lowercase() == "comic" } ?: false
        val textPerImage = header.textLength.toDouble() / max(images.size, 1).toDouble()
        val looksLikeComic = fixedLayout || comicType || (images.size >= 8 && textPerImage < 3_000)
        if (!looksLikeComic) fail(Failure.NOT_COMIC)

        // The order the pages reference their images in. A combined file's
        // KF8 part may count its resources from its own first resource or
        // share the MOBI7 images; the base that lands on images wins.
        val ordered = ArrayList<Int>()
        val seen = HashSet<Int>()
        val candidates = ArrayList<Pair<List<Int>, List<Long>>>()
        if (kf8 != null) {
            val text = decodedText(source, records, kf8.start, kf8.header)
            candidates.add(
                Pair(
                    embedReferences(text),
                    listOf(kf8.start + kf8.header.firstImageIndex - 1, firstImage - 1)
                )
            )
        }
        if (kf8 == null || kf8.start != 0) {
            val text = decodedText(source, records, 0, header)
            candidates.add(Pair(recindexReferences(text), listOf(firstImage - 1)))
        }
        var references: List<Long> = emptyList()
        var bestHits = 0
        for ((candidateReferences, bases) in candidates) {
            for (base in bases) {
                val mapped = candidateReferences.map { base + it }
                val hits = mapped.filter { imageAt(it) != null }.toSet().size
                if (hits > bestHits) {
                    bestHits = hits
                    references = mapped
                }
            }
        }
        for (record in references) {
            if (imageAt(record) != null && record != thumbnail && seen.add(record.toInt())) {
                ordered.add(record.toInt())
            }
        }
        val orderFromText = ordered.isNotEmpty()
        if (orderFromText) {
            if (cover != null && imageAt(cover) != null && !seen.contains(cover.toInt())) {
                ordered.add(0, cover.toInt())
            }
        } else {
            ordered.addAll(images.keys.sorted().filter { it.toLong() != thumbnail })
            if (cover != null) {
                val index = ordered.indexOfFirst { it.toLong() == cover }
                if (index > 0) {
                    ordered.removeAt(index)
                    ordered.add(0, cover.toInt())
                }
            }
        }
        // The same picture stored twice (a cover repeated as page one).
        val digests = HashSet<SampleKey>()
        val unique = ordered.filter { record ->
            val range = records[record]
            val sample = source.read(range.lowerBound.toLong(), min(range.count, 4_096))
            digests.add(SampleKey(sample, range.count))
        }
        if (unique.isEmpty()) fail(Failure.NO_IMAGES)

        val progression = exth[527]?.decodeToString()?.lowercase()
        val mode = exth[525]?.decodeToString()?.lowercase()
        val direction: Boolean? = when {
            progression != null && (progression == "rtl" || progression == "ltr") -> progression == "rtl"
            mode != null && (mode.endsWith("-rl") || mode.endsWith("-lr")) -> mode.endsWith("-rl")
            else -> null
        }

        val title = exth[503]?.let { header.string(it) } ?: header.fullName
        val author = exth[100]?.let { header.string(it) }
        val language = exth[524]?.let { header.string(it) }
        return Comic(
            title = title?.let { MangaUnicode.trimmed(it) }?.ifEmpty { null },
            author = author?.let { MangaUnicode.trimmed(it) }?.ifEmpty { null },
            language = language?.let { MangaUnicode.trimmed(it) }?.ifEmpty { null },
            rightToLeft = direction,
            pages = unique.map { Page(record = it, type = images.getValue(it), range = records[it]) },
            orderFromText = orderFromText
        )
    }

    /** The bytes of one page's image. @throws FailureException */
    fun imageData(data: ByteArray, page: Page): ByteArray = imageData(MobiByteArraySource(data), page)

    /** The bytes of one page's image, read from where they are. @throws FailureException */
    fun imageData(source: MobiByteSource, page: Page): ByteArray {
        if (page.range.lowerBound < 0 || page.range.upperBound > source.size ||
            page.range.upperBound < page.range.lowerBound
        ) {
            fail(Failure.NO_IMAGES)
        }
        return source.read(page.range.lowerBound.toLong(), page.range.count)
    }

    // MARK: - PalmDB

    /** @throws FailureException */
    fun recordRanges(bytes: ByteArray): List<MobiByteRange> = recordRanges(MobiByteArraySource(bytes))

    /** @throws FailureException */
    fun recordRanges(source: MobiByteSource): List<MobiByteRange> {
        val size = source.size
        // Record offsets are 32-bit; a file Int cannot index is not one we read.
        if (size < 78 || size > Int.MAX_VALUE) fail(Failure.NOT_MOBI)
        val head = source.read(0, 78)
        if (!(asciiAt(head, 60, "BOOKMOBI") || asciiAt(head, 60, "BOOK"))) fail(Failure.NOT_MOBI)
        val count = u16(head, 76)
        if (count <= 0 || size < 78L + count * 8L) fail(Failure.NOT_MOBI)
        val table = source.read(78, count * 8)
        val offsets = LongArray(count) { u32(table, it * 8) }
        val ranges = ArrayList<MobiByteRange>(count)
        for (index in 0 until count) {
            val start = offsets[index]
            val end = if (index + 1 < count) offsets[index + 1] else size
            if (start > end || end > size) fail(Failure.NOT_MOBI)
            ranges.add(MobiByteRange(start.toInt(), end.toInt()))
        }
        return ranges
    }

    /** Record 0 of a part, read on its own; [Header] stays inside the record it is given. */
    private fun readHeader(source: MobiByteSource, record: MobiByteRange): Header =
        Header(source.read(record.lowerBound.toLong(), record.count), MobiByteRange(0, record.count))

    /** Record 0 of a part: PalmDOC header, MOBI header, EXTH. @throws FailureException */
    class Header(bytes: ByteArray, record: MobiByteRange) {
        val compression: Int
        val textLength: Long
        val textRecordCount: Int
        val isEncrypted: Boolean
        val encoding: Long
        val fileVersion: Long
        val firstImageIndex: Long
        val extraFlags: Int
        val fullName: String?
        /** EXTH records by type (the 32-bit type as an Int); the first of a repeated type. */
        val exth: Map<Int, ByteArray>

        init {
            val base = record.lowerBound
            if (record.count < 16 + 8 || !asciiAt(bytes, base + 16, "MOBI")) {
                throw FailureException(Failure.NOT_MOBI)
            }
            compression = u16(bytes, base)
            textLength = u32(bytes, base + 4)
            textRecordCount = u16(bytes, base + 8)
            val encryption = u16(bytes, base + 12)
            val headerLength = u32(bytes, base + 20)
            fun field(offset: Int): Long? {
                if (offset + 4 > 16 + headerLength || base + offset + 4 > record.upperBound) return null
                return u32(bytes, base + offset)
            }
            encoding = field(0x1C) ?: 1252L
            fileVersion = field(0x24) ?: 0L
            firstImageIndex = field(0x6C)?.let { if (it == 0xFFFF_FFFFL) 0L else it } ?: 0L
            val drmOffset = field(0xA8) ?: 0xFFFF_FFFFL
            val drmCount = field(0xAC) ?: 0L
            isEncrypted = encryption != 0 ||
                (drmOffset != 0xFFFF_FFFFL && drmCount > 0 && drmCount != 0xFFFF_FFFFL)
            extraFlags = if (16 + headerLength >= 0xF4 && base + 0xF4 <= record.upperBound) {
                u16(bytes, base + 0xF2)
            } else {
                0
            }
            val utf8 = encoding == 65001L
            val nameOffset = field(0x54)
            val nameLength = field(0x58)
            fullName = if (nameOffset != null && nameLength != null && nameLength > 0 &&
                base + nameOffset + nameLength <= record.upperBound
            ) {
                val start = (base + nameOffset).toInt()
                val raw = bytes.copyOfRange(start, start + nameLength.toInt())
                if (utf8) raw.decodeToString() else decodeWindows1252(raw)
            } else {
                null
            }
            val entries = HashMap<Int, ByteArray>()
            val exthFlags = field(0x80) ?: 0L
            val exthStart = base + 16 + headerLength
            if ((exthFlags and 0x40L) != 0L && exthStart + 12 <= record.upperBound &&
                asciiAt(bytes, exthStart.toInt(), "EXTH")
            ) {
                val count = u32(bytes, exthStart.toInt() + 8)
                var position = exthStart.toInt() + 12
                var entry = 0L
                while (entry < count) {
                    if (position + 8 > record.upperBound) break
                    val type = u32(bytes, position).toInt()
                    val length = u32(bytes, position + 4)
                    if (length < 8 || position + length > record.upperBound) break
                    // The first of a repeated type wins (several authors: the first).
                    if (!entries.containsKey(type)) {
                        entries[type] = bytes.copyOfRange(position + 8, position + length.toInt())
                    }
                    position += length.toInt()
                    entry += 1
                }
            }
            exth = entries
        }

        fun string(raw: ByteArray): String =
            if (encoding == 65001L) raw.decodeToString() else (decodeWindows1252(raw) ?: raw.decodeToString())
    }

    fun imageType(bytes: ByteArray, range: MobiByteRange): ImageType? {
        if (range.count < 8) return null
        return imageTypeAt(bytes, range.lowerBound, range.count)
    }

    /** The same, reading only the record's first 8 bytes. */
    fun imageType(source: MobiByteSource, range: MobiByteRange): ImageType? {
        if (range.count < 8) return null
        return imageTypeAt(source.read(range.lowerBound.toLong(), 8), 0, range.count)
    }

    /** [start] is where the record's bytes begin in [bytes]; [count] is the record's whole size. */
    private fun imageTypeAt(bytes: ByteArray, start: Int, count: Int): ImageType? {
        if (byteAt(bytes, start) == 0xFF && byteAt(bytes, start + 1) == 0xD8 && byteAt(bytes, start + 2) == 0xFF) {
            return ImageType.JPEG
        }
        if (PNG_SIGNATURE.indices.all { byteAt(bytes, start + it) == PNG_SIGNATURE[it] }) return ImageType.PNG
        if (asciiAt(bytes, start, "GIF8")) return ImageType.GIF
        if (byteAt(bytes, start) == 0x42 && byteAt(bytes, start + 1) == 0x4D && count >= 26) return ImageType.BMP
        return null
    }

    /** A 4-byte big-endian EXTH value; null for any other size or 0xFFFFFFFF. */
    fun integer(raw: ByteArray): Long? {
        if (raw.size != 4) return null
        val value = (byteAt(raw, 0).toLong() shl 24) or (byteAt(raw, 1).toLong() shl 16) or
            (byteAt(raw, 2).toLong() shl 8) or byteAt(raw, 3).toLong()
        return if (value == 0xFFFF_FFFFL) null else value
    }

    // MARK: - Text

    /**
     * The text of a part, as far as it can be decompressed: PalmDOC and
     * none; HUFF/CDIC gives nothing, and the record order is used instead.
     */
    fun decodedText(bytes: ByteArray, records: List<MobiByteRange>, start: Int, header: Header): ByteArray =
        decodedText(MobiByteArraySource(bytes), records, start, header)

    /** The same, reading one text record at a time. */
    fun decodedText(source: MobiByteSource, records: List<MobiByteRange>, start: Int, header: Header): ByteArray {
        if (header.compression != 1 && header.compression != 2) return ByteArray(0)
        val text = MobiByteBuilder(4_096)
        val limit = 32 * 1_024 * 1_024
        for (offset in 1..max(header.textRecordCount, 1)) {
            val index = start + offset
            if (header.textRecordCount <= 0 || index < 0 || index >= records.size) break
            val range = records[index]
            val record = source.read(range.lowerBound.toLong(), range.count)
            val trailing = trailingEntriesSize(record, header.extraFlags)
            val body = record.copyOfRange(0, max(record.size - trailing, 0))
            text.addAll(if (header.compression == 2) palmDOCDecompress(body) else body)
            if (text.size > limit) break
        }
        return text.toByteArray()
    }

    /** The size of the entries some files append to each text record. */
    fun trailingEntriesSize(record: ByteArray, flags: Int): Int {
        var total = 0L
        var bits = flags shr 1
        while (bits != 0) {
            if ((bits and 1) != 0) {
                // A backward varint: 7 bits a byte, the byte with the top
                // bit set is where the number begins.
                var value = 0L
                var shift = 0
                var position = record.size.toLong() - total
                while (position > 0) {
                    val byte = record[(position - 1).toInt()].toInt() and 0xFF
                    value = value or ((byte and 0x7F).toLong() shl shift)
                    shift += 7
                    position -= 1
                    if ((byte and 0x80) != 0 || shift >= 28) break
                }
                total += value
            }
            bits = bits shr 1
        }
        if ((flags and 1) != 0 && record.size.toLong() - total - 1 >= 0) {
            val last = record[(record.size.toLong() - total - 1).toInt()].toInt() and 0xFF
            total += (last and 0x3) + 1
        }
        return min(total, record.size.toLong()).toInt()
    }

    fun palmDOCDecompress(data: ByteArray): ByteArray {
        val out = MobiByteBuilder(data.size * 2)
        var index = 0
        while (index < data.size) {
            val byte = data[index].toInt() and 0xFF
            index += 1
            if (byte in 0x01..0x08) {
                val end = min(index + byte, data.size)
                out.addAll(data, index, end)
                index = end
            } else if (byte == 0x00 || byte in 0x09..0x7F) {
                out.add(byte)
            } else if (byte >= 0xC0) {
                out.add(0x20)
                out.add(byte xor 0x80)
            } else {
                if (index >= data.size) return out.toByteArray()
                val pair = (byte shl 8) or (data[index].toInt() and 0xFF)
                index += 1
                val distance = (pair shr 3) and 0x07FF
                val length = (pair and 0x07) + 3
                if (distance > 0 && distance <= out.size) {
                    val start = out.size - distance
                    for (step in 0 until length) {
                        out.add(out[start + step])
                    }
                }
            }
        }
        return out.toByteArray()
    }

    /** `recindex="00012"` in MOBI7 markup: 1-based, from the first image. */
    fun recindexReferences(text: ByteArray): List<Int> =
        references(text, marker = "recindex=", radix = 10, digits = 5, skipsQuote = true)

    /** `kindle:embed:000C` in KF8 markup: base 32, 1-based, from the first resource. */
    fun embedReferences(text: ByteArray): List<Int> =
        references(text, marker = "kindle:embed:", radix = 32, digits = 4, skipsQuote = false)

    private fun references(
        text: ByteArray,
        marker: String,
        radix: Int,
        digits: Int,
        skipsQuote: Boolean
    ): List<Int> {
        if (text.size < marker.length) return emptyList()
        val found = ArrayList<Int>()
        var index = 0
        val first = marker[0].code
        while (index <= text.size - marker.length) {
            if (byteAt(text, index) == first && asciiAt(text, index, marker)) {
                var position = index + marker.length
                if (skipsQuote && position < text.size &&
                    (byteAt(text, position) == 0x22 || byteAt(text, position) == 0x27)
                ) {
                    position += 1
                }
                var value = 0
                var count = 0
                while (position < text.size && count < digits) {
                    val digit = digitValue(byteAt(text, position), radix) ?: break
                    value = value * radix + digit
                    position += 1
                    count += 1
                }
                if (count > 0 && value > 0) found.add(value)
                index = position
            } else {
                index += 1
            }
        }
        return found
    }

    private fun digitValue(byte: Int, radix: Int): Int? {
        val value = when (byte) {
            in 0x30..0x39 -> byte - 0x30
            in 0x41..0x5A -> byte - 0x41 + 10
            in 0x61..0x7A -> byte - 0x61 + 10
            else -> return null
        }
        return if (value < radix) value else null
    }
}

// Byte helpers, file-private so the nested Header reads them directly.

private fun byteAt(bytes: ByteArray, offset: Int): Int = bytes[offset].toInt() and 0xFF

/** Whether `ascii` is spelled at `offset`; false when it would run past the end. */
private fun asciiAt(bytes: ByteArray, offset: Int, ascii: String): Boolean {
    if (offset < 0 || offset + ascii.length > bytes.size) return false
    for (index in ascii.indices) {
        if (byteAt(bytes, offset + index) != ascii[index].code) return false
    }
    return true
}

/** Big-endian; 0 past the end of the file, as Swift's `u16`. */
private fun u16(bytes: ByteArray, offset: Int): Int {
    if (offset + 2 > bytes.size) return 0
    return (byteAt(bytes, offset) shl 8) or byteAt(bytes, offset + 1)
}

/** Big-endian and unsigned (hence Long); 0 past the end of the file, as Swift's `u32`. */
private fun u32(bytes: ByteArray, offset: Int): Long {
    if (offset + 4 > bytes.size) return 0L
    return (byteAt(bytes, offset).toLong() shl 24) or (byteAt(bytes, offset + 1).toLong() shl 16) or
        (byteAt(bytes, offset + 2).toLong() shl 8) or byteAt(bytes, offset + 3).toLong()
}

private val PNG_SIGNATURE = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

private val WINDOWS_1252_HIGH = intArrayOf(
    0x20AC, 0, 0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021,
    0x02C6, 0x2030, 0x0160, 0x2039, 0x0152, 0, 0x017D, 0,
    0, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014,
    0x02DC, 0x2122, 0x0161, 0x203A, 0x0153, 0, 0x017E, 0x0178
)

/**
 * Windows-1252, as Foundation's `.windowsCP1252`: null when a byte has no
 * character (0x81, 0x8D, 0x8F, 0x90, 0x9D).
 */
private fun decodeWindows1252(raw: ByteArray): String? {
    val out = StringBuilder(raw.size)
    for (byte in raw) {
        val value = byte.toInt() and 0xFF
        if (value in 0x80..0x9F) {
            val mapped = WINDOWS_1252_HIGH[value - 0x80]
            if (mapped == 0) return null
            out.append(mapped.toChar())
        } else {
            out.append(value.toChar())
        }
    }
    return out.toString()
}

/** A growable byte buffer (common Kotlin has no ByteArrayOutputStream). */
private class MobiByteBuilder(capacity: Int) {
    private var buffer = ByteArray(max(capacity, 16))
    var size = 0
        private set

    private fun reserve(extra: Int) {
        if (size + extra <= buffer.size) return
        var capacity = buffer.size
        while (capacity < size + extra) capacity *= 2
        buffer = buffer.copyOf(capacity)
    }

    fun add(value: Int) {
        reserve(1)
        buffer[size] = value.toByte()
        size += 1
    }

    fun addAll(bytes: ByteArray, from: Int = 0, to: Int = bytes.size) {
        if (to <= from) return
        reserve(to - from)
        bytes.copyInto(buffer, destinationOffset = size, startIndex = from, endIndex = to)
        size += to - from
    }

    operator fun get(index: Int): Int = buffer[index].toInt() and 0xFF

    fun toByteArray(): ByteArray = buffer.copyOf(size)
}

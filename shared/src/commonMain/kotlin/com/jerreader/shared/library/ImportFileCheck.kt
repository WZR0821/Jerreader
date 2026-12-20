package com.jerreader.shared.library

/**
 * 2.10.0 §2.5: after a file is picked, its name and its first bytes must
 * agree. The system picker can only filter by the type the provider reports
 * (and many report EPUB, DOCX and CBZ as a ZIP and everything else as plain
 * binary), so a file named .epub can be anything. Pure bytes in, yes or no
 * out; both the picker, the folder list and "用 Jerreader 打开" go through it.
 *
 * Only the start of the file is read ([HEAD_BYTES]); the rules are lenient
 * where real files differ (a PDF with a few bytes before `%PDF`, a text file
 * in a legacy encoding) and strict where a mistake is common (a ZIP renamed
 * .epub, a PDF renamed .txt).
 */
object ImportFileCheck {
    /** How much of the file's start [matches] is given. */
    const val HEAD_BYTES = 64 * 1024

    /** The formats the check knows, keyed by file name extension. */
    private enum class Kind(val title: String) {
        EPUB("EPUB"), PDF("PDF"), DOCX("DOCX"), TXT("TXT"), AZW3("AZW3"), MOBI("MOBI"), CBZ("CBZ")
    }

    private fun kindOf(extension: String): Kind? = when (extension.trim().trimStart('.').lowercase()) {
        "epub" -> Kind.EPUB
        "pdf" -> Kind.PDF
        "docx" -> Kind.DOCX
        "txt", "text" -> Kind.TXT
        "azw3" -> Kind.AZW3
        "mobi" -> Kind.MOBI
        "cbz" -> Kind.CBZ
        else -> null
    }

    /** Whether the check has a rule for [extension]; other names are left to the existing name rules. */
    fun knows(extension: String): Boolean = kindOf(extension) != null

    /**
     * Whether [head] (the file's first bytes, up to [HEAD_BYTES]) is what a
     * file named with [extension] should be. False for an extension the
     * check does not know.
     */
    fun matches(extension: String, head: ByteArray): Boolean = when (kindOf(extension)) {
        Kind.EPUB -> isZip(head) && (
            firstEntryName(head) == "mimetype" ||
                contains(head, "application/epub+zip") ||
                contains(head, "META-INF/container.xml")
            )
        Kind.DOCX -> isZip(head) && (
            contains(head, "word/") ||
                // A large first entry can push word/ out of the first bytes;
                // an Office package whose first entry is [Content_Types].xml
                // and that is not a sheet or a deck is taken as a document.
                (head.size >= HEAD_BYTES && firstEntryName(head) == "[Content_Types].xml" &&
                    !contains(head, "xl/") && !contains(head, "ppt/"))
            )
        Kind.CBZ -> isZip(head)
        Kind.PDF -> pdfHeaderAt(head)
        Kind.AZW3, Kind.MOBI -> head.size >= 68 && regionIs(head, 60, "BOOKMOBI")
        Kind.TXT -> looksLikeText(head)
        null -> false
    }

    /** "这不是 EPUB 文件，请重新选择。" for a file named with [extension]; null when the check has no rule for it. */
    fun mismatchMessage(extension: String): String? =
        kindOf(extension)?.let { "这不是 ${it.title} 文件，请重新选择。" }

    /** Only a truncated ZIP sample can hide a container after a large cover.
     * Office packages must still get the wrong-format prompt on the picker. */
    fun mayHaveLateEpubContainer(head: ByteArray): Boolean {
        if (head.size < HEAD_BYTES || !isZip(head)) return false
        val first = firstEntryName(head) ?: return false
        return first != "[Content_Types].xml" && !first.startsWith("word/")
    }

    // MARK: ZIP

    private fun isZip(head: ByteArray): Boolean =
        head.size >= 30 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
            head[2] == 0x03.toByte() && head[3] == 0x04.toByte()

    /** The name of the first entry, from the first local file header; null when it does not fit in [head]. */
    private fun firstEntryName(head: ByteArray): String? {
        if (head.size < 30) return null
        val length = (head[26].toInt() and 0xFF) or ((head[27].toInt() and 0xFF) shl 8)
        if (length == 0 || 30 + length > head.size) return null
        return head.copyOfRange(30, 30 + length).decodeToString()
    }

    // MARK: PDF

    /** `%PDF` within the first 1024 bytes, as PDF readers accept. */
    private fun pdfHeaderAt(head: ByteArray): Boolean {
        val limit = minOf(head.size, 1024) - 4
        for (start in 0..limit) {
            if (regionIs(head, start, "%PDF")) return true
        }
        return false
    }

    // MARK: Text

    private val binarySignatures: List<ByteArray> = listOf(
        "%PDF".encodeToByteArray(),
        byteArrayOf(0x50, 0x4B, 0x03, 0x04),
        byteArrayOf(0x50, 0x4B, 0x05, 0x06),
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47),
        byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
        "GIF8".encodeToByteArray(),
        "Rar!".encodeToByteArray(),
        byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte()),
        byteArrayOf(0x7F, 0x45, 0x4C, 0x46),
        byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte())
    )

    /**
     * Text: not a known binary container, no NUL (unless it starts with a
     * UTF-16 mark), and either valid UTF-8 or, as GB18030 and Shift_JIS text
     * is, made of bytes that are almost all printable. Lenient on purpose:
     * the importer decides the encoding afterwards.
     */
    private fun looksLikeText(head: ByteArray): Boolean {
        if (head.isEmpty()) return true
        if (head.size >= 2) {
            val first = head[0].toInt() and 0xFF
            val second = head[1].toInt() and 0xFF
            if ((first == 0xFF && second == 0xFE) || (first == 0xFE && second == 0xFF)) return true
        }
        if (head.size >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()) return true
        if (binarySignatures.any { startsWith(head, it) }) return false
        if (head.size >= 68 && regionIs(head, 60, "BOOKMOBI")) return false
        var controls = 0
        for (byte in head) {
            val value = byte.toInt() and 0xFF
            if (value == 0) return false
            if ((value < 0x20 && value != 0x09 && value != 0x0A && value != 0x0C && value != 0x0D && value != 0x1A) || value == 0x7F) {
                controls += 1
            }
        }
        if (isValidUtf8(head)) return controls * 100 <= head.size
        return controls * 50 <= head.size
    }

    /** Valid UTF-8, allowing a character cut off at the end of [bytes] (the head is only the file's start). */
    private fun isValidUtf8(bytes: ByteArray): Boolean {
        var index = 0
        val size = bytes.size
        while (index < size) {
            val lead = bytes[index].toInt() and 0xFF
            val extra = when {
                lead < 0x80 -> 0
                lead in 0xC2..0xDF -> 1
                lead in 0xE0..0xEF -> 2
                lead in 0xF0..0xF4 -> 3
                else -> return false
            }
            if (index + extra >= size && extra > 0) {
                // Cut off by the end of the head: fine if what is there is continuation bytes.
                for (offset in index + 1 until size) {
                    if ((bytes[offset].toInt() and 0xC0) != 0x80) return false
                }
                return true
            }
            for (offset in 1..extra) {
                if ((bytes[index + offset].toInt() and 0xC0) != 0x80) return false
            }
            index += extra + 1
        }
        return true
    }

    // MARK: Bytes

    private fun regionIs(bytes: ByteArray, offset: Int, ascii: String): Boolean {
        if (offset < 0 || offset + ascii.length > bytes.size) return false
        for (position in ascii.indices) {
            if (bytes[offset + position] != ascii[position].code.toByte()) return false
        }
        return true
    }

    private fun startsWith(bytes: ByteArray, prefix: ByteArray): Boolean {
        if (bytes.size < prefix.size) return false
        for (position in prefix.indices) if (bytes[position] != prefix[position]) return false
        return true
    }

    private fun contains(bytes: ByteArray, ascii: String): Boolean {
        val last = bytes.size - ascii.length
        var start = 0
        while (start <= last) {
            if (regionIs(bytes, start, ascii)) return true
            start += 1
        }
        return false
    }
}

package com.jerreader.android.reader

import java.nio.charset.Charset
import org.readium.r2.shared.util.AbsoluteUrl
import org.readium.r2.shared.util.Try
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.data.Container
import org.readium.r2.shared.util.data.ReadError
import org.readium.r2.shared.util.resource.Resource

/**
 * Removes `style` attributes from the root `<html>` start tag of EPUB documents.
 *
 * Readium 3.4 renders reading settings by inserting its own `style` attribute
 * into `<html>` (see `ReadiumCss.injectHtml`). Calibre exports often ship a
 * `style` on the root tag too, e.g.
 * `<html xmlns="..." style="font-size:1.136rem;">`. The document then carries
 * two `style` attributes, and because EPUB content is served as
 * `application/xhtml+xml`, WebKit's strict XML parser rejects it with
 * "Attribute style redefined" on every page of the book.
 *
 * This container normalizes the bytes Readium serves, without touching the
 * immutable EPUB on disk. Readium's own style is injected afterwards, so
 * reading preferences keep working.
 */
internal class HtmlRootStyleNormalizingContainer(
    private val delegate: Container<Resource>
) : Container<Resource> {

    override val entries: Set<Url> get() = delegate.entries

    override fun get(url: Url): Resource? =
        delegate[url]?.let { resource ->
            // EPUB content documents are addressed by their file name. Only
            // those carry the root element Readium rewrites.
            if (url.isHtmlDocument()) HtmlRootStyleNormalizingResource(resource) else resource
        }

    override fun close() = delegate.close()
}

private fun Url.isHtmlDocument(): Boolean {
    val path = toString().substringBefore('#').substringBefore('?').lowercase()
    return path.endsWith(".xhtml") || path.endsWith(".html") || path.endsWith(".htm")
}

private class HtmlRootStyleNormalizingResource(
    private val delegate: Resource
) : Resource {

    private var sanitizedBytes: ByteArray? = null

    override val sourceUrl: AbsoluteUrl? get() = delegate.sourceUrl

    override suspend fun properties(): Try<Resource.Properties, ReadError> =
        delegate.properties()

    override suspend fun length(): Try<Long, ReadError> {
        val bytes = sanitized()
        return if (bytes == null) delegate.length() else Try.success(bytes.size.toLong())
    }

    override suspend fun read(range: LongRange?): Try<ByteArray, ReadError> {
        val bytes = sanitized()
        return if (bytes == null) delegate.read(range) else Try.success(bytes.sliceRange(range))
    }

    /**
     * The whole document is normalized once and then served, including byte
     * range requests made by Readium's WebView server.
     */
    private suspend fun sanitized(): ByteArray? {
        sanitizedBytes?.let { return it }
        val original = delegate.read().getOrNull() ?: return null
        val result = HtmlRootStyleNormalizer.sanitize(original) ?: original
        sanitizedBytes = result
        return result
    }

    override fun close() = delegate.close()
}

private fun ByteArray.sliceRange(range: LongRange?): ByteArray {
    if (range == null) return this
    val size = size.toLong()
    val first = range.first.coerceIn(0L, size).toInt()
    val endExclusive = (if (range.last == Long.MAX_VALUE) size else range.last + 1)
        .coerceIn(0L, size)
        .toInt()
    return if (endExclusive <= first) ByteArray(0) else copyOfRange(first, endExclusive)
}

/**
 * Pure byte-to-byte normalization used by [HtmlRootStyleNormalizingResource].
 *
 * Returns null when the document has no root `style` attribute, so callers can
 * keep serving the original bytes. Text and every other attribute are left
 * untouched; only attributes named `style` on the root `<html>` start tag are
 * removed.
 */
internal object HtmlRootStyleNormalizer {

    fun sanitize(source: ByteArray): ByteArray? {
        // UTF-16 documents are rare but legal; decode them so the parser sees
        // one character per code unit, then re-encode with the same charset.
        if (source.startsWith(0xFF, 0xFE)) {
            return sanitizeUtf16(source, offset = 2, charset = Charsets.UTF_16LE)
        }
        if (source.startsWith(0xFE, 0xFF)) {
            return sanitizeUtf16(source, offset = 2, charset = Charsets.UTF_16BE)
        }

        // Single-byte and UTF-8 documents can be edited in place: only ASCII
        // bytes are inspected or removed, so the original encoding survives.
        // The UTF-8 BOM is kept aside so every span index refers to the body.
        val offset = if (source.startsWith(0xEF, 0xBB, 0xBF)) 3 else 0
        val body = if (offset == 0) source else source.copyOfRange(offset, source.size)
        val spans = rootStyleSpans(ByteText(body)) ?: return null
        val normalized = body.withoutSpans(spans)
        return if (offset == 0) normalized else source.copyOfRange(0, offset) + normalized
    }

    private fun sanitizeUtf16(source: ByteArray, offset: Int, charset: Charset): ByteArray? {
        val text = String(source, offset, source.size - offset, charset)
        val spans = rootStyleSpans(StringText(text)) ?: return null
        val normalized = text.withoutSpans(spans)
        val prefix = source.copyOfRange(0, offset)
        return prefix + normalized.toByteArray(charset)
    }

    private fun ByteArray.startsWith(vararg values: Int): Boolean =
        size >= values.size && values.indices.all { index ->
            (this[index].toInt() and 0xFF) == values[index]
        }

    private fun rootStyleSpans(source: TextSource): List<IntRange>? {
        val rootStart = findRootHtmlTag(source) ?: return null
        // Skip "<" and the tag name; the cursor must sit after "html", not on
        // its last letter, or the whitespace before the first attribute is
        // consumed by a bogus attribute and left behind by the removal.
        val afterTagName = rootStart + 1 + HTML.length
        val tagEnd = findTagEnd(source, afterTagName) ?: return null

        val spans = mutableListOf<IntRange>()
        var cursor = afterTagName
        while (cursor < tagEnd) {
            // Leading whitespace belongs to the attribute so removing it does
            // not leave a double space behind.
            val spanStart = cursor
            while (cursor < tagEnd && source.charAt(cursor).isWhitespace()) cursor++
            if (cursor >= tagEnd || source.charAt(cursor) == '/') break

            val nameStart = cursor
            while (cursor < tagEnd && source.charAt(cursor).isNameChar()) cursor++
            if (cursor == nameStart) {
                cursor++
                continue
            }
            val nameEnd = cursor
            val isStyle = source.namesEqual(nameStart, nameEnd, STYLE)

            while (cursor < tagEnd && source.charAt(cursor).isWhitespace()) cursor++
            if (cursor < tagEnd && source.charAt(cursor) == '=') {
                cursor++
                while (cursor < tagEnd && source.charAt(cursor).isWhitespace()) cursor++
                if (cursor < tagEnd) {
                    val quote = source.charAt(cursor)
                    if (quote == '"' || quote == '\'') {
                        cursor++
                        while (cursor < tagEnd && source.charAt(cursor) != quote) cursor++
                        if (cursor < tagEnd) cursor++
                    } else {
                        while (cursor < tagEnd && !source.charAt(cursor).isWhitespace()) cursor++
                    }
                }
            }

            if (isStyle) spans += spanStart until cursor
        }
        return spans.ifEmpty { null }
    }

    /** Finds the root `<html>` start tag, skipping the XML prolog and comments. */
    private fun findRootHtmlTag(source: TextSource): Int? {
        var cursor = 0
        while (cursor < source.length) {
            val lt = source.indexOf('<', cursor) ?: return null
            if (lt + 1 >= source.length) return null
            when (source.charAt(lt + 1)) {
                '!' -> {
                    cursor = if (source.startsWith("<!--", lt)) {
                        val end = source.indexOf("-->", lt + 4) ?: return null
                        end + 3
                    } else {
                        val end = source.indexOf('>', lt + 2) ?: return null
                        end + 1
                    }
                }
                '?' -> {
                    val end = source.indexOf("?>", lt + 2) ?: return null
                    cursor = end + 2
                }
                else -> {
                    if (source.matchesHtml(lt + 1)) return lt
                    cursor = lt + 1
                }
            }
        }
        return null
    }

    private fun findTagEnd(source: TextSource, from: Int): Int? {
        var quote: Char? = null
        var cursor = from
        while (cursor < source.length) {
            val char = source.charAt(cursor)
            if (quote != null) {
                if (char == quote) quote = null
            } else {
                when (char) {
                    '"', '\'' -> quote = char
                    '>' -> return cursor
                }
            }
            cursor++
        }
        return null
    }

    private fun TextSource.matchesHtml(start: Int): Boolean {
        if (start + HTML.length > length) return false
        if (!namesEqual(start, start + HTML.length, HTML)) return false
        if (start + HTML.length == length) return false
        val next = charAt(start + HTML.length)
        return next.isWhitespace() || next == '>' || next == '/'
    }

    private fun TextSource.namesEqual(start: Int, end: Int, expected: String): Boolean {
        if (end - start != expected.length) return false
        for (index in expected.indices) {
            if (charAt(start + index).lowercaseChar() != expected[index]) return false
        }
        return true
    }

    private fun Char.isNameChar(): Boolean =
        isLetterOrDigit() || this == '-' || this == '_' || this == ':' || this == '.'

    private fun TextSource.indexOf(target: Char, from: Int): Int? {
        for (index in from until length) {
            if (charAt(index) == target) return index
        }
        return null
    }

    private fun TextSource.indexOf(target: String, from: Int): Int? {
        for (index in from..length - target.length) {
            if (namesEqual(index, index + target.length, target)) return index
        }
        return null
    }

    private fun TextSource.startsWith(target: String, at: Int): Boolean {
        if (at + target.length > length) return false
        for (index in target.indices) {
            if (charAt(at + index) != target[index]) return false
        }
        return true
    }

    private fun String.withoutSpans(spans: List<IntRange>): String {
        val builder = StringBuilder(length - spans.sumOf { it.last - it.first + 1 })
        var cursor = 0
        for (span in spans) {
            builder.append(this, cursor, span.first)
            cursor = span.last + 1
        }
        builder.append(this, cursor, length)
        return builder.toString()
    }

    private fun ByteArray.withoutSpans(spans: List<IntRange>): ByteArray {
        val removed = spans.sumOf { it.last - it.first + 1 }
        val result = ByteArray(size - removed)
        var sourceIndex = 0
        var resultIndex = 0
        for (span in spans) {
            val count = span.first - sourceIndex
            System.arraycopy(this, sourceIndex, result, resultIndex, count)
            sourceIndex = span.last + 1
            resultIndex += count
        }
        System.arraycopy(this, sourceIndex, result, resultIndex, size - sourceIndex)
        return result
    }

    private interface TextSource {
        val length: Int
        fun charAt(index: Int): Char
    }

    private class ByteText(
        private val bytes: ByteArray
    ) : TextSource {
        override val length: Int = bytes.size

        override fun charAt(index: Int): Char =
            (bytes[index].toInt() and 0xFF).toChar()
    }

    private class StringText(
        private val value: String
    ) : TextSource {
        override val length: Int get() = value.length

        override fun charAt(index: Int): Char = value[index]
    }

    private const val HTML = "html"
    private const val STYLE = "style"
}

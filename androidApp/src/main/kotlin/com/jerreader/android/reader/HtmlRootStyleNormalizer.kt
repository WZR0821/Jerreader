package com.jerreader.android.reader

/**
 * Adapted from yumirong11-web's Jerreader PR #4 (4ff1edb05ea1a80610ac3efb96d24db51824ff62).
 * Readium 3.4 adds a new style attribute to <html> without checking for one.
 * XHTML rejects the entire chapter if the publisher already supplied one.
 *
 * Move only those declarations into a root rule, before Readium serves the
 * page. Keep the original resource bytes outside the edits, including legacy
 * encodings. Only the opening tag is viewed as Latin-1 (one char per byte).
 */
internal object HtmlRootStyleNormalizer {
    private val attribute = Regex("""\s+([^\s=/>]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?""")

    fun normalize(source: ByteArray): ByteArray {
        val charset = when {
            source.size < 2 -> return source
            source[0] == 0xff.toByte() && source[1] == 0xfe.toByte() -> Charsets.UTF_16LE
            source[0] == 0xfe.toByte() && source[1] == 0xff.toByte() -> Charsets.UTF_16BE
            else -> return normalizeAsciiCompatible(source)
        }
        val utf8 = String(source, 2, source.size - 2, charset).toByteArray()
        val normalized = normalizeAsciiCompatible(utf8)
        if (normalized === utf8) return source
        return source.copyOf(2) + String(normalized, Charsets.UTF_8).toByteArray(charset)
    }

    private fun normalizeAsciiCompatible(source: ByteArray): ByteArray {
        val start = source.nextElement(0) ?: return source
        if (!source.isTag(start, "html")) return source
        val end = source.tagEnd(start) ?: return source
        val tag = String(source, start, end - start, Charsets.ISO_8859_1)
        if (!tag.contains("style", ignoreCase = true)) return source

        val clean = StringBuilder()
        val declarations = mutableListOf<String>()
        var kept = 0
        var cursor = "<html".length
        while (cursor < tag.lastIndex) {
            val match = attribute.matchAt(tag, cursor) ?: break
            cursor = match.range.last + 1
            if (!match.groupValues[1].equals("style", ignoreCase = true)) continue
            clean.append(tag, kept, match.range.first)
            kept = cursor
            val value = match.groups[2] ?: match.groups[3] ?: match.groups[4]
            if (value != null && value.value.isNotBlank()) declarations += value.value
        }
        if (kept == 0) return source
        clean.append(tag, kept, tag.length)
        val root = clean.toString().toByteArray(Charsets.ISO_8859_1)

        // Keep XML references such as &quot; intact. An attribute value must
        // never be able to close the style element or a CDATA section.
        val css = declarations.joinToString(";").replace("<", "\\3c ").replace("]]>", "]]\\3e ")
        val rule = if (css.isEmpty()) byteArrayOf() else
            "<style type=\"text/css\">:root { $css }</style>".toByteArray(Charsets.ISO_8859_1)
        val cleanSource = source.copyOfRange(0, start) + root + source.copyOfRange(end, source.size)
        return if (rule.isEmpty()) cleanSource else insertStyle(cleanSource, rule)
    }

    fun styleOffset(bytes: ByteArray): Int? {
        var at = bytes.nextElement(0) ?: return null
        var fallback: Int? = null
        while (true) {
            val end = bytes.tagEnd(at) ?: return fallback
            when {
                bytes.isTag(at, "head") -> return end
                bytes.isTag(at, "html") -> fallback = end
                bytes.isTag(at, "body") || bytes.isTag(at, "script") || fallback == null -> return fallback
            }
            at = bytes.nextElement(end) ?: return fallback
        }
    }

    fun insertStyle(bytes: ByteArray, rule: ByteArray): ByteArray {
        val at = styleOffset(bytes) ?: return bytes
        if (at >= 2 && bytes.char(at - 2) == '/') {
            return bytes.copyOfRange(0, at - 2) + ">".toByteArray() + rule +
                "</head>".toByteArray() + bytes.copyOfRange(at, bytes.size)
        }
        return ByteArray(bytes.size + rule.size).also { result ->
            bytes.copyInto(result, 0, 0, at)
            rule.copyInto(result, at)
            bytes.copyInto(result, at + rule.size, at)
        }
    }

    private fun ByteArray.nextElement(from: Int): Int? {
        var i = from
        while (i < size) {
            if (char(i) != '<') {
                i++
                continue
            }
            when {
                matches(i, "<!--") -> i = after("-->", i + 4) ?: return null
                matches(i, "<?") -> i = after("?>", i + 2) ?: return null
                matches(i, "<!") -> i = tagEnd(i, declaration = true) ?: return null
                else -> return i
            }
        }
        return null
    }

    /** Exclusive end. A > inside a quoted attribute or a DOCTYPE subset does not close the tag. */
    private fun ByteArray.tagEnd(start: Int, declaration: Boolean = false): Int? {
        var quote: Char? = null
        var depth = 0
        for (i in start + 1 until size) {
            val c = char(i)
            if (quote != null) {
                if (c == quote) quote = null
            } else when (c) {
                '\'', '"' -> quote = c
                '[' -> if (declaration) depth++
                ']' -> if (declaration && depth > 0) depth--
                '>' -> if (depth == 0) return i + 1
            }
        }
        return null
    }

    private fun ByteArray.isTag(start: Int, name: String): Boolean {
        val end = start + 1 + name.length
        return end < size && matches(start + 1, name) && char(end) in " \t\r\n/>"
    }

    private fun ByteArray.after(token: String, from: Int): Int? {
        for (i in from..size - token.length) if (matches(i, token)) return i + token.length
        return null
    }

    private fun ByteArray.matches(start: Int, token: String): Boolean =
        start + token.length <= size && token.indices.all { char(start + it).lowercaseChar() == token[it] }

    private fun ByteArray.char(index: Int): Char = (this[index].toInt() and 0xff).toChar()
}

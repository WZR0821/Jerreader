package com.jerreader.shared.ai

/**
 * Minimal JSON value tree plus a STRICT RFC 8259 parser and a writer, standard library only.
 * Strict on purpose: Android's org.json accepts single quotes, comments, unquoted keys and trailing commas,
 * which the structured call must treat as "not JSON" on both platforms (fixture structured_call.json).
 */
sealed class JsonValue {
    object Null : JsonValue() { override fun toString() = "null" }
    data class Bool(val value: Boolean) : JsonValue()

    /** [raw] is the literal as written. An integer literal has no fraction and no exponent. */
    data class Num(val raw: String) : JsonValue() {
        val isInteger: Boolean get() = raw.none { it == '.' || it == 'e' || it == 'E' }
        fun toLongOrNull(): Long? = if (isInteger) raw.toLongOrNull() else null

        /** An integer literal of any size as a Long, saturating at Long.MIN_VALUE / MAX_VALUE; null for a non-integer. */
        fun toLongSaturated(): Long? {
            if (!isInteger) return null
            return raw.toLongOrNull() ?: if (raw.startsWith("-")) Long.MIN_VALUE else Long.MAX_VALUE
        }
        fun toDouble(): Double = raw.toDouble()
    }

    data class Str(val value: String) : JsonValue()
    data class Arr(val items: List<JsonValue>) : JsonValue()

    /** Key order is kept; a repeated key keeps the last value (as Python and most parsers do). */
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue() {
        operator fun get(key: String): JsonValue? = fields[key]
        fun string(key: String): String? = (fields[key] as? Str)?.value
        fun array(key: String): List<JsonValue>? = (fields[key] as? Arr)?.items
        fun obj(key: String): Obj? = fields[key] as? Obj
    }

    /** Compact JSON text. */
    fun toJson(): String = StringBuilder().also { StrictJson.write(this, it) }.toString()

    companion object {
        fun str(s: String): JsonValue = Str(s)
        fun obj(vararg pairs: Pair<String, JsonValue>): Obj = Obj(linkedMapOf(*pairs))
        fun arr(vararg items: JsonValue): Arr = Arr(items.toList())
        fun bool(b: Boolean): JsonValue = Bool(b)
        fun int(n: Long): JsonValue = Num(n.toString())
    }
}

object StrictJson {
    /** Nesting limit: 256 nested arrays/objects parse (the top-level object is level 1), 257 do not. Same on both ends. */
    private const val MAX_DEPTH = 256

    /** Parses [text] as one JSON value; null for anything that is not valid RFC 8259 JSON. */
    fun parse(text: String): JsonValue? {
        val p = Parser(text)
        return try {
            p.skipWs()
            val v = p.value(0)
            p.skipWs()
            if (p.pos != text.length) null else v
        } catch (e: BadJson) {
            null
        }
    }

    private class BadJson : Exception()

    private class Parser(val s: String) {
        var pos = 0

        fun skipWs() {
            while (pos < s.length) {
                val c = s[pos]
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++ else break
            }
        }

        fun fail(): Nothing = throw BadJson()

        fun value(depth: Int): JsonValue {
            if (pos >= s.length) fail()
            return when (val c = s[pos]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> JsonValue.Str(string())
                't' -> literal("true", JsonValue.Bool(true))
                'f' -> literal("false", JsonValue.Bool(false))
                'n' -> literal("null", JsonValue.Null)
                else -> if (c == '-' || c in '0'..'9') number() else fail()
            }
        }

        fun literal(word: String, v: JsonValue): JsonValue {
            if (!s.startsWith(word, pos)) fail()
            pos += word.length
            return v
        }

        fun obj(depth: Int): JsonValue {
            if (depth >= MAX_DEPTH) fail() // nesting level = depth + 1
            pos++ // {
            val map = LinkedHashMap<String, JsonValue>()
            skipWs()
            if (pos < s.length && s[pos] == '}') { pos++; return JsonValue.Obj(map) }
            while (true) {
                skipWs()
                if (pos >= s.length || s[pos] != '"') fail()
                val k = string()
                skipWs()
                if (pos >= s.length || s[pos] != ':') fail()
                pos++
                skipWs()
                map[k] = value(depth + 1)
                skipWs()
                if (pos >= s.length) fail()
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> { pos++; return JsonValue.Obj(map) }
                    else -> fail()
                }
            }
        }

        fun arr(depth: Int): JsonValue {
            if (depth >= MAX_DEPTH) fail()
            pos++ // [
            val list = ArrayList<JsonValue>()
            skipWs()
            if (pos < s.length && s[pos] == ']') { pos++; return JsonValue.Arr(list) }
            while (true) {
                skipWs()
                list.add(value(depth + 1))
                skipWs()
                if (pos >= s.length) fail()
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> { pos++; return JsonValue.Arr(list) }
                    else -> fail()
                }
            }
        }

        fun string(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (pos >= s.length) fail()
                val c = s[pos++]
                when {
                    c == '"' -> return replaceLoneSurrogates(sb)
                    c < ' ' -> fail() // raw control characters are not allowed
                    c == '\\' -> {
                        if (pos >= s.length) fail()
                        when (s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) fail()
                                var code = 0
                                for (i in 0 until 4) {
                                    val d = hexValue(s[pos + i])
                                    if (d < 0) fail()
                                    code = code * 16 + d
                                }
                                pos += 4
                                sb.append(code.toChar())
                            }
                            else -> fail()
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        /** A \uD800-style escape without its partner becomes U+FFFD (same on both ends); valid pairs stay. */
        fun replaceLoneSurrogates(sb: StringBuilder): String {
            var i = 0
            while (i < sb.length) {
                val c = sb[i]
                if (c.isHighSurrogate()) {
                    if (i + 1 < sb.length && sb[i + 1].isLowSurrogate()) { i += 2; continue }
                    sb.setCharAt(i, '\uFFFD')
                } else if (c.isLowSurrogate()) {
                    sb.setCharAt(i, '\uFFFD')
                }
                i++
            }
            return sb.toString()
        }

        fun hexValue(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }

        fun number(): JsonValue {
            val start = pos
            if (s[pos] == '-') pos++
            if (pos >= s.length) fail()
            if (s[pos] == '0') {
                pos++
            } else if (s[pos] in '1'..'9') {
                while (pos < s.length && s[pos] in '0'..'9') pos++
            } else fail()
            if (pos < s.length && s[pos] == '.') {
                pos++
                val d = pos
                while (pos < s.length && s[pos] in '0'..'9') pos++
                if (pos == d) fail()
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                val d = pos
                while (pos < s.length && s[pos] in '0'..'9') pos++
                if (pos == d) fail()
            }
            return JsonValue.Num(s.substring(start, pos))
        }
    }

    internal fun write(v: JsonValue, out: StringBuilder) {
        when (v) {
            JsonValue.Null -> out.append("null")
            is JsonValue.Bool -> out.append(if (v.value) "true" else "false")
            is JsonValue.Num -> out.append(v.raw)
            is JsonValue.Str -> writeString(v.value, out)
            is JsonValue.Arr -> {
                out.append('[')
                v.items.forEachIndexed { i, x -> if (i > 0) out.append(','); write(x, out) }
                out.append(']')
            }
            is JsonValue.Obj -> {
                out.append('{')
                var first = true
                for ((k, x) in v.fields) {
                    if (!first) out.append(',')
                    first = false
                    writeString(k, out)
                    out.append(':')
                    write(x, out)
                }
                out.append('}')
            }
        }
    }

    private fun writeString(s: String, out: StringBuilder) {
        out.append('"')
        for (c in s) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c == '\b' -> out.append("\\b")
                c == '\u000C' -> out.append("\\f")
                c < ' ' -> {
                    out.append("\\u")
                    val h = c.code.toString(16)
                    repeat(4 - h.length) { out.append('0') }
                    out.append(h)
                }
                else -> out.append(c)
            }
        }
        out.append('"')
    }
}

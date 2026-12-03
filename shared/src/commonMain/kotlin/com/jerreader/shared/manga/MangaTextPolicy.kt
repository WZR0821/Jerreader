package com.jerreader.shared.manga

// What happens to a reading before it is shown or translated (2.2.0): the
// Kotlin twin of `Jerreader/Features/Reader/MangaTextPolicy.swift`, checked
// against `shared/parity/manga_text.json` by `MangaTextParityTest`.
//
// Swift judges text by `Character` (a grapheme cluster). Here a character is a
// `String` cut by `MangaUnicode.characters`, and the Character properties Swift
// uses (isWhitespace, isASCII, isLetter, isNumber) are rebuilt to match.

/**
 * The language a comic's lettering is read in. Only Japanese has furigana
 * to wipe and a character set to check readings against.
 */
enum class MangaTextLanguage(val rawValue: String) {
    JAPANESE("japanese"),
    CHINESE("chinese"),
    ENGLISH("english");

    val detectsFurigana: Boolean get() = this == JAPANESE

    /** English comics are always set horizontally; tall ovals must never be read vertically. */
    val supportsVerticalText: Boolean get() = this != ENGLISH

    /** Live Text / Vision locale identifiers. */
    val recognitionLocales: List<String>
        get() = when (this) {
            JAPANESE -> listOf("ja-JP")
            CHINESE -> listOf("zh-Hans", "zh-Hant")
            ENGLISH -> listOf("en-US")
        }

    companion object {
        /** From a book's language tag; Japanese when unknown, as most comics are (Swift `init(bookLanguage:)`). */
        fun fromBookLanguage(bookLanguage: String?): MangaTextLanguage {
            val tag = bookLanguage?.lowercase() ?: ""
            return when {
                tag.startsWith("zh") -> CHINESE
                tag.startsWith("en") -> ENGLISH
                else -> JAPANESE
            }
        }

        fun fromRawValue(rawValue: String): MangaTextLanguage? = entries.firstOrNull { it.rawValue == rawValue }

        /**
         * The language one reading is tidied, judged and translated in. A book
         * with a language tag keeps it ([fromBookLanguage]). An untagged one
         * (null or empty) is not assumed to be Japanese for this: the reading
         * is English when it has no kana or kanji and at least two Latin
         * letters that make up 60% or more of its Latin, kana, kanji and
         * Hangul letters, otherwise Japanese. Counted by code point, as Swift
         * counts Unicode scalars (Swift `resolved(bookLanguage:recognized:)`).
         */
        fun resolved(bookLanguage: String?, recognized: String): MangaTextLanguage {
            if (!bookLanguage.isNullOrEmpty()) return fromBookLanguage(bookLanguage)
            var latin = 0
            var hangul = 0
            for (codePoint in MangaUnicode.codePoints(recognized)) {
                when {
                    isKanaOrKanji(codePoint) -> return JAPANESE
                    isLatinLetter(codePoint) -> latin += 1
                    isHangul(codePoint) -> hangul += 1
                }
            }
            // latin / (latin + hangul) >= 60%, in integers so both platforms agree.
            return if (latin >= 2 && latin * 5 >= (latin + hangul) * 3) ENGLISH else JAPANESE
        }

        /** ASCII letters and the letters of Latin-1 and Latin Extended-A/B; full-width Ａ–Ｚ are left out. */
        private fun isLatinLetter(codePoint: Int): Boolean =
            codePoint in 0x41..0x5A || codePoint in 0x61..0x7A ||
                (codePoint in 0xC0..0x24F && codePoint != 0xD7 && codePoint != 0xF7)

        /** Hiragana, katakana (not the middle dot ・), half-width katakana, CJK ideographs, 々 and 〆. */
        private fun isKanaOrKanji(codePoint: Int): Boolean =
            codePoint in 0x3041..0x309F ||
                (codePoint in 0x30A1..0x30FF && codePoint != 0x30FB) ||
                codePoint in 0x31F0..0x31FF ||
                codePoint in 0xFF66..0xFF9F ||
                codePoint in 0x3400..0x4DBF ||
                codePoint in 0x4E00..0x9FFF ||
                codePoint in 0xF900..0xFAFF ||
                codePoint in 0x20000..0x2FFFF ||
                codePoint == 0x3005 || codePoint == 0x3006

        private fun isHangul(codePoint: Int): Boolean =
            codePoint in 0xAC00..0xD7A3 || codePoint in 0x1100..0x11FF || codePoint in 0x3130..0x318F
    }
}

object MangaTextPolicy {
    private val multipleSpaces = Regex(" {2,}")
    private val middleDotRun = Regex("・{2,}")
    private val ellipsisRun = Regex("…{2,}")
    private val longVowelRun = Regex("ー{2,}")

    private val cjkReplacements = listOf(
        "\n" to "", " " to "", "　" to "", "..." to "…",
        "‼" to "！！", "⁉" to "！？", "⁈" to "？！",
        "!" to "！", "?" to "？", "(" to "（", ")" to "）"
    )

    /**
     * Line breaks of the lettering are not sentence breaks; full-width
     * punctuation as the book prints it.
     */
    fun tidy(raw: String, language: MangaTextLanguage): String {
        var text = raw
        return when (language) {
            MangaTextLanguage.ENGLISH -> {
                // Lettering is broken into short lines; a hyphen at a line end
                // splits a word.
                text = text.replace("-\n", "")
                text = text.replace("\n", " ")
                text = multipleSpaces.replace(text, " ")
                MangaUnicode.trimmed(text)
            }
            MangaTextLanguage.JAPANESE, MangaTextLanguage.CHINESE -> {
                for ((pattern, replacement) in cjkReplacements) {
                    text = text.replace(pattern, replacement)
                }
                text = middleDotRun.replace(text, "…")
                // A lone middle dot that does not join two words is a squeezed ellipsis
                // (Swift: `・(?![\p{Han}\p{Hiragana}\p{Katakana}A-Za-z])`).
                text = replaceLoneMiddleDots(text)
                text = ellipsisRun.replace(text, "……")
                text
            }
        }
    }

    /** Every `・` not followed by Han, Hiragana or Katakana (by script) or an ASCII letter becomes `…`. */
    private fun replaceLoneMiddleDots(text: String): String {
        if (text.indexOf('・') < 0) return text
        val out = StringBuilder(text.length)
        for (index in text.indices) {
            val character = text[index]
            if (character != '・') {
                out.append(character)
                continue
            }
            val next = index + 1
            val joinsWords = next < text.length && MangaUnicode.isWordScript(MangaUnicode.codePointAt(text, next))
            out.append(if (joinsWords) '・' else '…')
        }
        return out.toString()
    }

    private val strokeCharacters: Set<String> = setOf(
        "一", "二", "三", "川", "ー", "｜", "丨", "|", "/", "\\", "_", "-", "＿",
        "‐", "−", "=", "＝", "l", "I", "1", "―", "—", "~", "～", "〜", ".", "・", "…"
    )

    /** Signs lettering uses that are outside Shift_JIS but are not misreads. */
    private val decorations: Set<String> = setOf(
        "♥", "♡", "❤", "☆", "★", "♪", "♫", "〜", "～", "—", "―", "‼", "⁉", "…"
    )

    /**
     * How much of a block a reading covers (2.2.3, as iOS): its characters
     * (spaces left out) over the count the block's lines suggest, at most 1.
     * Below `PARTIAL_READING` another crop is tried, and a dragged box still
     * below it after every try is shown as read only in part.
     */
    fun completeness(text: String, expected: Int): Double {
        if (expected <= 0) return 1.0
        var read = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAtCompat(index)
            if (!isWhitespaceScalar(codePoint)) read += 1
            index += if (codePoint > 0xFFFF) 2 else 1
        }
        return kotlin.math.min(1.0, read.toDouble() / expected.toDouble())
    }

    const val PARTIAL_READING = 0.6

    private fun String.codePointAtCompat(index: Int): Int {
        val high = this[index]
        if (high.isHighSurrogate() && index + 1 < length) {
            val low = this[index + 1]
            if (low.isLowSurrogate()) return ((high.code - 0xD800) shl 10) + (low.code - 0xDC00) + 0x10000
        }
        return high.code
    }

    /** Swift `CharacterSet.whitespacesAndNewlines`: Unicode White_Space. */
    private fun isWhitespaceScalar(scalar: Int): Boolean =
        scalar in 0x09..0x0D || scalar == 0x20 || scalar == 0x85 || scalar == 0xA0 || scalar == 0x1680 ||
            scalar in 0x2000..0x200A || scalar == 0x2028 || scalar == 0x2029 || scalar == 0x202F ||
            scalar == 0x205F || scalar == 0x3000

    /**
     * Does a reading look like text of the book's language at all? Live Text
     * gives no confidence, so the string itself is judged.
     * @param freeText outside a balloon, where a lone letter or digit
     *   is almost always a misread shape.
     * @param encodableInShiftJIS whether one character (a grapheme cluster as a String)
     *   can be written in Shift_JIS.
     */
    fun isPlausible(
        text: String,
        freeText: Boolean,
        language: MangaTextLanguage,
        encodableInShiftJIS: (String) -> Boolean
    ): Boolean {
        val characters = MangaUnicode.characters(text).filter { !MangaUnicode.isWhitespace(it) }
        if (characters.isEmpty()) return false
        if (freeText && characters.size == 1 && MangaUnicode.isASCII(characters[0])) {
            return false
        }
        if (characters.all { it in strokeCharacters }) {
            return false
        }
        if (characters.any { isHangul(it) }) {
            return false
        }
        return when (language) {
            MangaTextLanguage.JAPANESE -> {
                // Simplified-only hanzi and the like are outside what a Japanese
                // book prints; allow a rare kanji or two.
                val judged = characters.filter { it !in decorations }
                if (judged.isEmpty()) {
                    false
                } else {
                    val encodable = judged.count(encodableInShiftJIS)
                    encodable.toDouble() / judged.size.toDouble() >= 0.8
                }
            }
            MangaTextLanguage.CHINESE ->
                characters.any { isHan(it) } || characters.count { MangaUnicode.isLetter(it) } >= 2
            MangaTextLanguage.ENGLISH ->
                characters.count { MangaUnicode.isASCII(it) && MangaUnicode.isLetter(it) } >= 2 ||
                    (characters.size >= 2 && characters.all { MangaUnicode.isASCII(it) })
        }
    }

    /** Whether any scalar of a character is a Hangul syllable or jamo. */
    fun isHangul(character: String): Boolean = MangaUnicode.codePoints(character).any {
        it in 0xAC00..0xD7A3 || it in 0x1100..0x11FF || it in 0x3130..0x318F
    }

    /** Whether any scalar of a character is a CJK ideograph (URO or extension A). */
    fun isHan(character: String): Boolean = MangaUnicode.codePoints(character).any {
        it in 0x4E00..0x9FFF || it in 0x3400..0x4DBF
    }

    fun isKana(character: String): Boolean = MangaUnicode.codePoints(character).all {
        it in 0x3041..0x309F || it in 0x30A0..0x30FF || it in 0x31F0..0x31FF
    }

    private val soundEffectMarks: Set<String> = setOf(
        "ー", "〜", "～", "ッ", "っ", "！", "？", "!", "?", "…", "・", "、", "。", "♥", "♡", "♪"
    )

    /**
     * Lettering outside a balloon in katakana (ドドド, ガタッ, シーン), or a
     * short or doubled hiragana word (ぱっ, どきどき): a sound or mimetic
     * word, looked up rather than translated. A longer hiragana line
     * outside a balloon (ちがうって…) is an aside and is translated.
     */
    fun isSoundEffect(text: String, source: MangaTextSource, language: MangaTextLanguage): Boolean {
        if (language != MangaTextLanguage.JAPANESE || source == MangaTextSource.ENCLOSED) return false
        val core = MangaUnicode.characters(text).filter { it !in soundEffectMarks && !MangaUnicode.isWhitespace(it) }
        if (core.isEmpty() || core.size > 8) return false
        if (core.all { isKatakana(it) }) return true
        if (!core.all { isHiragana(it) }) return false
        if (core.size <= 2) return true
        val half = core.size / 2
        return core.size % 2 == 0 && core.subList(0, half) == core.subList(half, core.size)
    }

    /**
     * Whether a block should try the local dictionary first (and fall back to
     * sentence translation on miss), covering both free sound effects and
     * boxed katakana sound words such as シャコーン, シーン, ガタッ or ドキドキ,
     * without misclassifying ordinary loanwords like コーヒー！！ in dialogue.
     */
    fun prefersDictionaryLookup(text: String, isSoundEffect: Boolean, language: MangaTextLanguage): Boolean {
        if (language != MangaTextLanguage.JAPANESE) return false
        if (isSoundEffect) return true
        val trailingPunct = setOf("！", "？", "!", "?", "…")
        val nonSpace = MangaUnicode.characters(text).filter { !MangaUnicode.isWhitespace(it) }
        var end = nonSpace.size
        while (end > 0 && nonSpace[end - 1] in trailingPunct) end -= 1
        val stem = nonSpace.subList(0, end)
        val allowedMarks = setOf("ー", "〜", "～", "ッ")
        val core = stem.filter { it !in allowedMarks }
        if (core.size < 2 || core.size > 7 || !core.all { isKatakana(it) }) return false
        if ("〜" in stem || "～" in stem) return true
        if (stem.lastOrNull() == "ッ") return true
        if (stem.size >= 3 && stem[stem.size - 2] == "ー" && stem[stem.size - 1] == "ン") return true
        if (core.size >= 3 && core.toSet().size == 1) return true
        val half = core.size / 2
        return core.size >= 4 && core.size % 2 == 0 && core.subList(0, half) == core.subList(half, core.size)
    }

    fun isHiragana(character: String): Boolean = MangaUnicode.codePoints(character).all { it in 0x3041..0x309F }

    fun isKatakana(character: String): Boolean = MangaUnicode.codePoints(character).all {
        it in 0x30A0..0x30FF || it in 0x31F0..0x31FF
    }

    private val trailingSoundMarks: Set<String> = setOf("！", "？", "!", "?", "…", "ー")

    /**
     * A small ッ read as a full-size ツ at the end of a short katakana sound
     * (ガタツ → ガタッ, ビクツ！ → ビクッ！). Only for sound effects: シャツ in a
     * balloon is a shirt.
     */
    fun repairedSoundEffect(text: String): String {
        val characters = MangaUnicode.characters(text).toMutableList()
        var end = characters.size
        while (end > 0 && characters[end - 1] in trailingSoundMarks) end -= 1
        if (end < 2 || characters[end - 1] != "ツ") return text
        val stem = characters.subList(0, end - 1)
        if (stem.size !in 1..3 || !stem.all { isKatakana(it) } || "ー" in stem) {
            return text
        }
        characters[end - 1] = "ッ"
        return characters.joinToString("")
    }

    private val lookupMarks: Set<String> = setOf(
        "〜", "～", "！", "？", "!", "?", "…", "・", "、", "。", "♥", "♡", "♪"
    )

    /**
     * The form a sound effect is looked up by: its marks dropped and a
     * run folded to the doubled form dictionaries list (ドドドド → ドド,
     * ガタガタガタ → ガタガタ; ガタガタ stays).
     */
    fun soundEffectLookupForm(text: String): String {
        val stripped = MangaUnicode.characters(text)
            .filter { it !in lookupMarks && !MangaUnicode.isWhitespace(it) }
            .joinToString("")
        val core = longVowelRun.replace(stripped, "ー")
        val characters = MangaUnicode.characters(core)
        if (characters.size >= 3 && characters.toSet().size == 1) {
            return characters.take(2).joinToString("")
        }
        if (characters.size >= 6) {
            for (unit in 2..characters.size / 3) {
                if (characters.size % unit != 0) continue
                val head = characters.subList(0, unit)
                var repeated = true
                var start = 0
                while (start < characters.size) {
                    if (characters.subList(start, start + unit) != head) {
                        repeated = false
                        break
                    }
                    start += unit
                }
                if (repeated) return (head + head).joinToString("")
            }
        }
        return core
    }

    /**
     * Page numbers, running heads and scan watermarks: not worth a card.
     * @param bounds the text in page pixels.
     */
    fun isPageFurniture(
        text: String,
        bounds: MangaPixelRect,
        pageWidth: Int,
        pageHeight: Int
    ): Boolean {
        val lower = text.lowercase()
        if (lower.contains("http") || lower.contains("www.") || lower.contains(".com") ||
            lower.contains(".net") || lower.contains(".org")
        ) {
            return true
        }
        val digits = MangaUnicode.characters(text).filter { !MangaUnicode.isWhitespace(it) && it != "-" && it != "－" }
        val isNumber = digits.isNotEmpty() && digits.size <= 4 &&
            digits.all { MangaUnicode.isNumber(it) || (it.length == 1 && "０１２３４５６７８９".contains(it)) }
        if (!isNumber) return false
        val band = pageHeight.toDouble() * 0.08
        val sideBand = pageWidth.toDouble() * 0.08
        return bounds.maxY.toDouble() >= pageHeight.toDouble() - band ||
            bounds.minY.toDouble() <= band ||
            bounds.minX.toDouble() <= sideBand ||
            bounds.maxX.toDouble() >= pageWidth.toDouble() - sideBand
    }

    private class Band(var minY: Int, var maxY: Int, val members: MutableList<Int>)

    /**
     * The order the blocks of a page are read in: bands from top to bottom
     * (a block joins a band when its centre lies inside it), right to left
     * within a band for a right-to-left book. Returns indices into `rects`.
     */
    fun readingOrder(rects: List<MangaPixelRect>, rightToLeft: Boolean): List<Int> {
        val byTop = rects.indices.sortedWith(compareBy<Int>({ rects[it].minY }, { it }))
        val bands = ArrayList<Band>()
        for (index in byTop) {
            val rect = rects[index]
            val center = rect.centerY.toInt()
            val band = bands.lastOrNull { center >= it.minY && center <= it.maxY }
            if (band != null) {
                band.members.add(index)
                band.maxY = maxOf(band.maxY, rect.maxY)
            } else {
                bands.add(Band(rect.minY, rect.maxY, mutableListOf(index)))
            }
        }
        val alongBand = if (rightToLeft) {
            compareByDescending<Int> { rects[it].centerX }
        } else {
            compareBy<Int> { rects[it].centerX }
        }
        val order = alongBand.thenBy { it }
        return bands.flatMap { band -> band.members.sortedWith(order) }
    }

    /**
     * The tapped block with the two before it and the one after, in reading
     * order, as the translation's context; null when there are none.
     */
    fun context(around: Int, texts: List<String?>): String? {
        if (around !in texts.indices) return null
        val parts = ArrayList<String>()
        for (offset in intArrayOf(-2, -1, 0, 1)) {
            val position = around + offset
            if (position !in texts.indices) continue
            val text = texts[position]?.let { MangaUnicode.trimmed(it) } ?: continue
            if (text.isEmpty()) continue
            parts.add(text)
        }
        if (parts.size <= 1) return null
        return parts.joinToString("\n")
    }
}

/**
 * The bits of Swift's `Character` and `CharacterSet` the comic rules rely on,
 * in pure Kotlin so they run the same on every target.
 */
internal object MangaUnicode {
    fun codePointAt(text: String, index: Int): Int {
        val high = text[index]
        if (high.isHighSurrogate() && index + 1 < text.length) {
            val low = text[index + 1]
            if (low.isLowSurrogate()) {
                return ((high.code - 0xD800) shl 10) + (low.code - 0xDC00) + 0x10000
            }
        }
        return high.code
    }

    private fun charCount(codePoint: Int): Int = if (codePoint >= 0x10000) 2 else 1

    fun codePoints(text: String): List<Int> {
        val out = ArrayList<Int>(text.length)
        var index = 0
        while (index < text.length) {
            val codePoint = codePointAt(text, index)
            out.add(codePoint)
            index += charCount(codePoint)
        }
        return out
    }

    /**
     * The text cut into Swift-like Characters (extended grapheme clusters):
     * CR LF stays together, combining marks, variation selectors, emoji
     * modifiers and tags join the character before them, emoji joined by ZWJ
     * and flag pairs stay one character. Hangul jamo sequences are not joined.
     */
    fun characters(text: String): List<String> {
        val out = ArrayList<String>()
        var index = 0
        while (index < text.length) {
            val start = index
            val first = codePointAt(text, index)
            index += charCount(first)
            if (first == 0x0D) {
                if (index < text.length && text[index] == '\n') index += 1
            } else if (first != 0x0A && !(first < 0x20 || first in 0x7F..0x9F)) {
                var pictographicChain = isPictographic(first)
                var afterJoiner = false
                var regionalPair = isRegionalIndicator(first)
                while (index < text.length) {
                    val next = codePointAt(text, index)
                    when {
                        isExtend(next) -> afterJoiner = false
                        next == 0x200D -> {
                            afterJoiner = pictographicChain
                            pictographicChain = false
                        }
                        afterJoiner && isPictographic(next) -> {
                            afterJoiner = false
                            pictographicChain = true
                        }
                        regionalPair && isRegionalIndicator(next) -> regionalPair = false
                        else -> break
                    }
                    if (!isRegionalIndicator(next)) regionalPair = false
                    index += charCount(next)
                }
            }
            out.add(text.substring(start, index))
        }
        return out
    }

    private fun isExtend(codePoint: Int): Boolean {
        if (codePoint < 0x10000) {
            if (codePoint == 0x200C || codePoint == 0xFF9E || codePoint == 0xFF9F) return true
            if (codePoint in 0xD800..0xDFFF) return false
            return when (codePoint.toChar().category) {
                CharCategory.NON_SPACING_MARK, CharCategory.ENCLOSING_MARK, CharCategory.COMBINING_SPACING_MARK -> true
                else -> false
            }
        }
        return codePoint in 0x1F3FB..0x1F3FF || codePoint in 0xE0020..0xE007F || codePoint in 0xE0100..0xE01EF ||
            codePoint in 0x1D165..0x1D169 || codePoint in 0x1D16D..0x1D172
    }

    private fun isRegionalIndicator(codePoint: Int): Boolean = codePoint in 0x1F1E6..0x1F1FF

    /** Roughly Extended_Pictographic; only decides what a ZWJ joins. */
    private fun isPictographic(codePoint: Int): Boolean =
        codePoint == 0x00A9 || codePoint == 0x00AE || codePoint == 0x203C || codePoint == 0x2049 ||
            codePoint == 0x2122 || codePoint == 0x2139 || codePoint in 0x2194..0x21AA ||
            codePoint in 0x231A..0x23FF || codePoint in 0x25AA..0x25FE || codePoint in 0x2600..0x27BF ||
            codePoint in 0x2934..0x2935 || codePoint in 0x2B05..0x2B55 || codePoint == 0x3030 ||
            codePoint == 0x303D || codePoint == 0x3297 || codePoint == 0x3299 ||
            (codePoint in 0x1F000..0x1FAFF && !isRegionalIndicator(codePoint) && codePoint !in 0x1F3FB..0x1F3FF) ||
            codePoint in 0x1FC00..0x1FFFD

    /** Unicode White_Space, which is both Swift's `Character.isWhitespace` and `.whitespacesAndNewlines`. */
    fun isWhitespace(codeUnit: Char): Boolean {
        val code = codeUnit.code
        return code in 0x09..0x0D || code == 0x20 || code == 0x85 || code == 0xA0 || code == 0x1680 ||
            code in 0x2000..0x200A || code == 0x2028 || code == 0x2029 || code == 0x202F ||
            code == 0x205F || code == 0x3000
    }

    /** Swift `Character.isWhitespace`: the first scalar has White_Space. */
    fun isWhitespace(character: String): Boolean = character.isNotEmpty() && isWhitespace(character[0])

    /** Swift `trimmingCharacters(in: .whitespacesAndNewlines)`. */
    fun trimmed(text: String): String = text.trim { isWhitespace(it) }

    /** Swift `Character.isASCII`: one ASCII scalar, or CR LF. */
    fun isASCII(character: String): Boolean =
        character == "\r\n" || (character.length == 1 && character[0].code < 0x80)

    /** Swift `Character.isLetter`: the first scalar is in a Letter category. */
    fun isLetter(character: String): Boolean {
        if (character.isEmpty()) return false
        val first = codePointAt(character, 0)
        if (first < 0x10000) return first !in 0xD800..0xDFFF && first.toChar().isLetter()
        // Outside the BMP only the CJK ideograph planes are told apart (all Lo).
        return first in 0x20000..0x3FFFF
    }

    /** Swift `Character.isNumber`: the first scalar has a Numeric_Type (Unihan numerals included). */
    fun isNumber(character: String): Boolean {
        if (character.isEmpty()) return false
        val first = codePointAt(character, 0)
        if (first < 0x10000) {
            if (first in 0xD800..0xDFFF) return false
            return when (first.toChar().category) {
                CharCategory.DECIMAL_DIGIT_NUMBER, CharCategory.LETTER_NUMBER, CharCategory.OTHER_NUMBER -> true
                else -> first in HAN_NUMERALS
            }
        }
        return inRanges(first, SUPPLEMENTARY_NUMERIC)
    }

    /** Script Han, Hiragana or Katakana (not Script_Extensions: ー and ・ are Common), or A-Z a-z. */
    fun isWordScript(codePoint: Int): Boolean =
        codePoint in 0x41..0x5A || codePoint in 0x61..0x7A ||
            inRanges(codePoint, HAN_SCRIPT) || inRanges(codePoint, HIRAGANA_SCRIPT) || inRanges(codePoint, KATAKANA_SCRIPT)

    private fun inRanges(codePoint: Int, ranges: IntArray): Boolean {
        var index = 0
        while (index < ranges.size) {
            if (codePoint >= ranges[index] && codePoint <= ranges[index + 1]) return true
            index += 2
        }
        return false
    }

    /** BMP ideographs with a Unihan numeric value (kPrimary/kAccounting/kOtherNumeric), Unicode 13. */
    private val HAN_NUMERALS: Set<Int> = setOf(
        0x3405, 0x3483, 0x382A, 0x3B4D, 0x4E00, 0x4E03, 0x4E07, 0x4E09, 0x4E5D, 0x4E8C, 0x4E94, 0x4E96,
        0x4EBF, 0x4EC0, 0x4EDF, 0x4EE8, 0x4F0D, 0x4F70, 0x5104, 0x5146, 0x5169, 0x516B, 0x516D, 0x5341,
        0x5343, 0x5344, 0x5345, 0x534C, 0x53C1, 0x53C2, 0x53C3, 0x53C4, 0x56DB, 0x58F1, 0x58F9, 0x5E7A,
        0x5EFE, 0x5EFF, 0x5F0C, 0x5F0D, 0x5F0E, 0x5F10, 0x62FE, 0x634C, 0x67D2, 0x6F06, 0x7396, 0x767E,
        0x8086, 0x842C, 0x8CAE, 0x8CB3, 0x8D30, 0x9621, 0x9646, 0x964C, 0x9678, 0x96F6, 0xF96B, 0xF973,
        0xF978, 0xF9B2, 0xF9D1, 0xF9D3, 0xF9FD
    )

    /** Code points above the BMP with a Numeric_Type, as inclusive pairs (Unicode 13). */
    private val SUPPLEMENTARY_NUMERIC = intArrayOf(
        0x10107, 0x10133, 0x10140, 0x10178, 0x1018A, 0x1018B, 0x102E1, 0x102FB, 0x10320, 0x10323,
        0x10341, 0x10341, 0x1034A, 0x1034A, 0x103D1, 0x103D5, 0x104A0, 0x104A9, 0x10858, 0x1085F,
        0x10879, 0x1087F, 0x108A7, 0x108AF, 0x108FB, 0x108FF, 0x10916, 0x1091B, 0x109BC, 0x109BD,
        0x109C0, 0x109CF, 0x109D2, 0x109FF, 0x10A40, 0x10A48, 0x10A7D, 0x10A7E, 0x10A9D, 0x10A9F,
        0x10AEB, 0x10AEF, 0x10B58, 0x10B5F, 0x10B78, 0x10B7F, 0x10BA9, 0x10BAF, 0x10CFA, 0x10CFF,
        0x10D30, 0x10D39, 0x10E60, 0x10E7E, 0x10F1D, 0x10F26, 0x10F51, 0x10F54, 0x10FC5, 0x10FCB,
        0x11052, 0x1106F, 0x110F0, 0x110F9, 0x11136, 0x1113F, 0x111D0, 0x111D9, 0x111E1, 0x111F4,
        0x112F0, 0x112F9, 0x11450, 0x11459, 0x114D0, 0x114D9, 0x11650, 0x11659, 0x116C0, 0x116C9,
        0x11730, 0x1173B, 0x118E0, 0x118F2, 0x11950, 0x11959, 0x11C50, 0x11C6C, 0x11D50, 0x11D59,
        0x11DA0, 0x11DA9, 0x11FC0, 0x11FD4, 0x12400, 0x1246E, 0x16A60, 0x16A69, 0x16B50, 0x16B59,
        0x16B5B, 0x16B61, 0x16E80, 0x16E96, 0x1D2E0, 0x1D2F3, 0x1D360, 0x1D378, 0x1D7CE, 0x1D7FF,
        0x1E140, 0x1E149, 0x1E2F0, 0x1E2F9, 0x1E8C7, 0x1E8CF, 0x1E950, 0x1E959, 0x1EC71, 0x1ECAB,
        0x1ECAD, 0x1ECAF, 0x1ECB1, 0x1ECB4, 0x1ED01, 0x1ED2D, 0x1ED2F, 0x1ED3D, 0x1F100, 0x1F10C,
        0x1FBF0, 0x1FBF9, 0x20001, 0x20001, 0x20064, 0x20064, 0x200E2, 0x200E2, 0x20121, 0x20121,
        0x2092A, 0x2092A, 0x20983, 0x20983, 0x2098C, 0x2098C, 0x2099C, 0x2099C, 0x20AEA, 0x20AEA,
        0x20AFD, 0x20AFD, 0x20B19, 0x20B19, 0x22390, 0x22390, 0x22998, 0x22998, 0x23B1B, 0x23B1B,
        0x2626D, 0x2626D, 0x2F890, 0x2F890
    )

    /** Script=Han (Scripts.txt, Unicode 15.1), as inclusive pairs. */
    private val HAN_SCRIPT = intArrayOf(
        0x2E80, 0x2E99, 0x2E9B, 0x2EF3, 0x2F00, 0x2FD5, 0x3005, 0x3005, 0x3007, 0x3007,
        0x3021, 0x3029, 0x3038, 0x303B, 0x3400, 0x4DBF, 0x4E00, 0x9FFF, 0xF900, 0xFA6D,
        0xFA70, 0xFAD9, 0x16FE2, 0x16FE3, 0x16FF0, 0x16FF1, 0x20000, 0x2A6DF, 0x2A700, 0x2B739,
        0x2B740, 0x2B81D, 0x2B820, 0x2CEA1, 0x2CEB0, 0x2EBE0, 0x2EBF0, 0x2EE5D, 0x2F800, 0x2FA1D,
        0x30000, 0x3134A, 0x31350, 0x323AF
    )

    /** Script=Hiragana, as inclusive pairs. */
    private val HIRAGANA_SCRIPT = intArrayOf(
        0x3041, 0x3096, 0x309D, 0x309F, 0x1B001, 0x1B11F, 0x1B132, 0x1B132, 0x1B150, 0x1B152,
        0x1F200, 0x1F200
    )

    /** Script=Katakana, as inclusive pairs. */
    private val KATAKANA_SCRIPT = intArrayOf(
        0x30A1, 0x30FA, 0x30FD, 0x30FF, 0x31F0, 0x31FF, 0x32D0, 0x32FE, 0x3300, 0x3357,
        0xFF66, 0xFF6F, 0xFF71, 0xFF9D, 0x1AFF0, 0x1AFF3, 0x1AFF5, 0x1AFFB, 0x1AFFD, 0x1AFFE,
        0x1B000, 0x1B000, 0x1B120, 0x1B122, 0x1B155, 0x1B155, 0x1B164, 0x1B167
    )
}

package com.jerreader.shared.manga

import com.jerreader.shared.domain.LanguageCode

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

/**
 * How a read block's language was decided (2.9.0, Swift `MangaLanguageJudgement`).
 */
enum class MangaLanguageJudgement(val rawValue: String) {
    /**
     * The book's language, or for an untagged book what the reading points to
     * ([MangaTextLanguage.resolved]): as before 2.9.0.
     */
    BOOK("book"),

    /**
     * The other CJK language than the book's: in a Japanese or untagged book a
     * reading of kanji and few kana ([MangaTextPolicy.mayBeChinese]) read
     * again in Chinese came out clearly Chinese
     * ([MangaTextPolicy.isClearlyChinese]); in a Chinese book the reading's
     * kana lead ([MangaTextPolicy.scriptLanguage]). Judged in that language. A
     * reader's correction goes by `scriptLanguage` alone.
     */
    SCRIPT("script"),

    /**
     * The fallback engine read kanji and few kana where the first read
     * nothing believable, and one of the readings has a character only
     * simplified Chinese prints: kept as read, but likely Chinese (像是中文).
     * iOS only (taps through Vision); Android has no second engine, so it
     * never produces this.
     */
    LIKELY_CHINESE("likelyChinese");

    companion object {
        fun fromRawValue(rawValue: String): MangaLanguageJudgement? = entries.firstOrNull { it.rawValue == rawValue }
    }
}

object MangaTextPolicy {
    private val multipleSpaces = Regex(" {2,}")
    private val middleDotRun = Regex("・{2,}")
    private val longMiddleDotRun = Regex("・{4,}")
    private val ellipsisWithStops = Regex("…[.．]+|[.．]+…")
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
                // 2.5.0: vertical presentation forms (︙ ﹁ …) as the marks they
                // stand for, and the dots recognisers return for a middle dot
                // or an ellipsis dot (• ･ ·) as ・.
                text = MangaUnicode.characters(text).joinToString("") {
                    verticalForms[it] ?: if (it in dotLookalikes) "・" else it
                }
                for ((pattern, replacement) in cjkReplacements) {
                    text = text.replace(pattern, replacement)
                }
                // Six dots of …… read as … and a few full stops (….) or one by
                // one stay two ellipses (2.5.0).
                text = ellipsisWithStops.replace(text, "……")
                text = longMiddleDotRun.replace(text, "……")
                text = middleDotRun.replace(text, "…")
                // A lone middle dot that does not join two words is a squeezed ellipsis
                // (Swift: `・(?![\p{Han}\p{Hiragana}\p{Katakana}A-Za-z])`).
                text = replaceLoneMiddleDots(text)
                text = ellipsisRun.replace(text, "……")
                text
            }
        }
    }

    /**
     * Every `・` not followed by Han, Hiragana or Katakana (by script) or an
     * ASCII letter becomes `…`, except one between two digits (9・11, 2.5.0
     * review).
     */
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
            val betweenDigits = index > 0 && isDigitUnit(text[index - 1]) && next < text.length && isDigitUnit(text[next])
            out.append(if (joinsWords || betweenDigits) '・' else '…')
        }
        return out.toString()
    }

    private fun isDigitUnit(unit: Char): Boolean = unit in '0'..'9' || unit in '０'..'９'

    // MARK: - Misread marks (2.5.0 §2)

    /**
     * Vertical presentation forms as the ordinary marks they stand for. A
     * recogniser reading a column can return them; one character for one,
     * so offsets into the text do not move.
     */
    val verticalForms: Map<String, String> = mapOf(
        "︙" to "…", "︰" to "‥", "⋮" to "…", "⁝" to "…", "⋯" to "…",
        "︱" to "―", "︲" to "―", "︴" to "〜",
        "︵" to "（", "︶" to "）", "︷" to "｛", "︸" to "｝", "︹" to "〔", "︺" to "〕",
        "︻" to "【", "︼" to "】", "︽" to "《", "︾" to "》", "︿" to "〈", "﹀" to "〉",
        "﹁" to "「", "﹂" to "」", "﹃" to "『", "﹄" to "』", "﹇" to "［", "﹈" to "］",
        "︐" to "、", "︑" to "、", "︒" to "。", "︓" to "：", "︔" to "；", "︕" to "！", "︖" to "？",
        "︗" to "〖", "︘" to "〗"
    )

    /** Dots a recogniser returns for ・ (bullet, half-width and Latin middle dots). */
    private val dotLookalikes: Set<String> = setOf("•", "･", "·", "∙", "⋅", "‧")

    /*
     * What a reading of each cell shape may come back as, put back to the
     * mark the cell is (`repairedByShapes`). Anything else read there is
     * left alone.
     */
    private val dotsReadings: Set<String> = setOf(
        "…", "‥", "・", "･", "•", "·", ".", "．", "。", ":", "：", ";", "；", "︙", "︰", "⋮", "¦"
    )
    private val colonReadings: Set<String> = setOf(
        "：", ":", "…", "‥", "・", "･", "•", "·", ".", "．", "︓", "¨"
    )
    private val dotReadings: Set<String> = setOf(
        "・", "･", "•", "·", ".", "．", "。", "、", "‧", "∙", "⋅"
    )
    private val barReadings: Set<String> = setOf(
        "ー", "―", "—", "─", "━", "－", "-", "‐", "‑", "−", "–", "ｰ", "一",
        "1", "１", "l", "I", "|", "｜", "丨", "ǀ", "ı", "ⅼ", "〡", "し"
    )
    private val waveReadings: Set<String> = setOf(
        "〜", "～", "~", "∼", "∽", "≀", "S", "s", "§", "ʃ", "∫", "ξ", "ζ", "{", "}", "(", ")", "（", "）",
        "♪", "!", "！", "り", "る", "ろ", "ら", "う", "い", "し", "ゝ", "ゞ"
    )
    /**
     * Two of these side by side in one cell: digits or marks set across a
     * column (縦中横), read as two characters.
     */
    private val pairedReadings: Set<String> = setOf(
        "0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
        "０", "１", "２", "３", "４", "５", "６", "７", "８", "９", "!", "?", "！", "？"
    )
    private val colonPairReadings: Set<String> = setOf(".", "．", "・", "･")

    private const val UNREACHABLE = Int.MAX_VALUE / 4

    /**
     * The most cells a reading is aligned with ([repairedByShapes]); a longer
     * block is put right from context alone, as the alignment costs cells ×
     * characters (2.5.0 review).
     */
    const val MAX_ALIGNED_CELLS = 200

    /**
     * A reading's misread marks put back (2.5.0 §2 and review): for vertical
     * text whose cell shapes are known, by the shapes ([repairedByShapes]),
     * then from the characters around them ([repairedByContext]) only where
     * no cell settled them: a character in a cell judged a glyph is a
     * character and not a mark, so the mark rules (： → …, | → ー, 1 → ー)
     * leave it as read (レベル1アップ keeps its 1) and only the look-alike
     * letter rules (第ー話 → 第一話) still apply; a character in any other
     * cell (a colon, dots, a bar …) is left as the shapes put it. Context
     * alone puts right every character when the shapes are not known (a dark
     * box, a scanned PDF page, horizontal text) or the alignment is given up.
     * Swift `repaired(_:shapes:vertical:language:)`, checked against
     * `shared/parity/manga_text.json`.
     */
    fun repaired(
        text: String,
        shapes: List<MangaCellShape>,
        vertical: Boolean,
        language: MangaTextLanguage
    ): String {
        if (vertical) {
            val aligned = shapeAlignment(text, shapes, language)
            if (aligned != null) return contextRepaired(aligned.first, aligned.second, vertical, language)
        }
        return repairedByContext(text, vertical, language)
    }

    /**
     * A reading of vertical text matched against the shapes of its cells in
     * reading order (`MangaTextCrops.verticalCells`), its misread marks put
     * back (2.5.0 §2): a cell of dots read as ：・; or 。 becomes …, two
     * dots side by side become ：, a middle dot read as ．or 。 becomes ・,
     * a bar read as 1 l | 一 or し becomes ー after kana and ― otherwise, a
     * two-em dash becomes ――, a wave dash read as り or ～ becomes 〜, and
     * ！ or ？ set side by side read as ！： or ？： becomes ！！ or ？？. In
     * Chinese a cell of dots read as a colon stays one: Chinese sets its
     * colon upright, two dots down the column.
     *
     * The reading (tidied, so one character a cell) is aligned with the
     * cells allowing a cell of dots one to three characters and a cell of
     * digits or ！？ two; a character that does not fit its cell, a missing
     * one or an extra one costs 1. When the cheapest alignment costs more
     * than one per eight cells (at least 1), or there are more than
     * [MAX_ALIGNED_CELLS] cells, the reading is returned as it is. Of
     * alignments that cost the same, the one changing the fewest cells wins,
     * then taking characters, then skipping a cell. Swift
     * `repairedByShapes(_:shapes:language:)`, checked against `shared/parity/manga_text.json`.
     */
    fun repairedByShapes(
        text: String,
        shapes: List<MangaCellShape>,
        language: MangaTextLanguage = MangaTextLanguage.JAPANESE
    ): String {
        val aligned = shapeAlignment(text, shapes, language) ?: return text
        return aligned.first.joinToString("")
    }

    /** What settled a character of a reading before the context rules run. */
    private enum class SettledBy {
        /** No cell: every context rule may change it. */
        NOTHING,
        /** A cell judged a glyph: a character, not a mark. */
        GLYPH,
        /** A cell judged a mark (dots, a colon, a bar …): as the shapes put it. */
        MARK
    }

    /**
     * The reading aligned with its cells and put back by their shapes, with
     * what settled each character; null when the alignment is not tried or
     * given up (see [repairedByShapes]).
     */
    private fun shapeAlignment(
        text: String,
        shapes: List<MangaCellShape>,
        language: MangaTextLanguage
    ): Pair<List<String>, List<SettledBy>>? {
        val characters = MangaUnicode.characters(text)
        val cellCount = shapes.size
        val characterCount = characters.size
        if (cellCount <= 0 || cellCount > MAX_ALIGNED_CELLS || characterCount <= 0 ||
            characterCount > 3 * MAX_ALIGNED_CELLS
        ) {
            return null
        }
        // A cost is misfits × weight + cells changed, so equal misfits go to
        // the alignment that changes less (cells changed < weight).
        val weight = cellCount + 1
        val cost = Array(cellCount + 1) { IntArray(characterCount + 1) { UNREACHABLE } }
        // How the state was reached: k > 0 the cell took k characters, -1 the
        // cell was skipped, -2 the character was skipped.
        val move = Array(cellCount + 1) { IntArray(characterCount + 1) }
        cost[0][0] = 0
        for (cell in 0..cellCount) {
            for (taken in 0..characterCount) {
                if (cell == 0 && taken == 0) continue
                var best = UNREACHABLE
                var bestMove = 0
                if (cell > 0) {
                    for (width in 1..3) {
                        if (width > taken) continue
                        val before = cost[cell - 1][taken - width]
                        if (before >= UNREACHABLE) continue
                        val read = characters.subList(taken - width, taken)
                        val price = shapePrice(shapes[cell - 1], read) ?: continue
                        val total = before + price * weight + (if (alters(shapes[cell - 1], read, language)) 1 else 0)
                        if (total < best) {
                            best = total
                            bestMove = width
                        }
                    }
                    if (cost[cell - 1][taken] < UNREACHABLE && cost[cell - 1][taken] + weight < best) {
                        best = cost[cell - 1][taken] + weight
                        bestMove = -1
                    }
                }
                if (taken > 0 && cost[cell][taken - 1] < UNREACHABLE && cost[cell][taken - 1] + weight < best) {
                    best = cost[cell][taken - 1] + weight
                    bestMove = -2
                }
                cost[cell][taken] = best
                move[cell][taken] = bestMove
            }
        }
        if (cost[cellCount][characterCount] / weight > kotlin.math.max(1, cellCount / 8)) return null
        // Walk back to the pairing, then rebuild left to right so a bar can
        // look at what precedes it.
        val pairing = ArrayList<Pair<MangaCellShape?, List<String>>>()
        var cell = cellCount
        var taken = characterCount
        while (cell > 0 || taken > 0) {
            val step = move[cell][taken]
            if (step > 0) {
                pairing.add(Pair(shapes[cell - 1], characters.subList(taken - step, taken)))
                cell -= 1
                taken -= step
            } else if (step == -1) {
                cell -= 1
            } else {
                pairing.add(Pair(null, listOf(characters[taken - 1])))
                taken -= 1
            }
        }
        val ordered = pairing.asReversed()
        val out = ArrayList<String>()
        val settled = ArrayList<SettledBy>()
        for ((position, pair) in ordered.withIndex()) {
            val (shape, read) = pair
            if (shape == null) {
                out.addAll(read)
                repeat(read.size) { settled.add(SettledBy.NOTHING) }
                continue
            }
            var following: String? = null
            search@ for (later in position + 1 until ordered.size) {
                for (character in ordered[later].second) {
                    if (!MangaUnicode.isWhitespace(character)) {
                        following = character
                        break@search
                    }
                }
            }
            val put = shapeRepair(shape, read, out.lastOrNull { !MangaUnicode.isWhitespace(it) }, following, language) ?: read
            out.addAll(put)
            val by = if (shape == MangaCellShape.GLYPH) SettledBy.GLYPH else SettledBy.MARK
            repeat(put.size) { settled.add(by) }
        }
        return Pair(out, settled)
    }

    /**
     * What pairing characters with a cell costs: 0 when they fit it, 1 for
     * one character that does not, null when the cell cannot take that many.
     */
    private fun shapePrice(shape: MangaCellShape, read: List<String>): Int? = when (shape) {
        MangaCellShape.GLYPH -> when {
            read.size == 2 -> if (read.all { it in pairedReadings } || isMarkPairWithColon(read)) 0 else null
            read.size != 1 -> null
            else -> if (read[0] in dotsReadings) 1 else 0
        }
        MangaCellShape.DOTS -> when {
            read.all { it in dotsReadings } -> 0
            read.size == 1 -> 1
            else -> null
        }
        MangaCellShape.COLON -> when {
            read.size == 2 -> if (read.all { it in colonPairReadings }) 0 else null
            read.size != 1 -> null
            else -> if (read[0] in colonReadings) 0 else 1
        }
        MangaCellShape.DOT -> if (read.size != 1) null else if (read[0] in dotReadings) 0 else 1
        MangaCellShape.BAR -> if (read.size != 1) null else if (read[0] in barReadings) 0 else 1
        MangaCellShape.DASH -> when {
            read.size == 2 -> if (read.all { it in barReadings }) 0 else null
            read.size != 1 -> null
            else -> if (read[0] in barReadings) 0 else 1
        }
        MangaCellShape.WAVE -> if (read.size != 1) null else if (read[0] in waveReadings) 0 else 1
    }

    private val markPairHeads: Set<String> = setOf("！", "？", "!", "?")

    /** ！ or ？ and a colon: ！！ or ？？ set side by side in one cell, the dots of the second read as a colon. */
    private fun isMarkPairWithColon(read: List<String>): Boolean =
        read.size == 2 && read[0] in markPairHeads && read[1] in colonLookalikes

    /**
     * Whether pairing a reading with a cell changes it (a bar read as ー or
     * ― is taken as unchanged whatever precedes it).
     */
    private fun alters(shape: MangaCellShape, read: List<String>, language: MangaTextLanguage): Boolean {
        if (shape == MangaCellShape.BAR) {
            return read.size == 1 && read[0] != "ー" && read[0] != "―" && read[0] in barReadings
        }
        return shapeRepair(shape, read, null, null, language) != null
    }

    /**
     * The mark a cell's reading is put back to; null keeps the reading (it
     * is the mark already, or not one the cell's shape can be misread as).
     * [previous] is the character put out before it, [following] the first
     * one read after it.
     */
    private fun shapeRepair(
        shape: MangaCellShape,
        read: List<String>,
        previous: String?,
        following: String?,
        language: MangaTextLanguage
    ): List<String>? = when (shape) {
        // ！！ or ？？ side by side read as ！： or ？：.
        MangaCellShape.GLYPH -> if (!isMarkPairWithColon(read)) {
            null
        } else {
            val mark = if (read[0] == "!" || read[0] == "！") "！" else "？"
            listOf(mark, mark)
        }
        // One cell is one ellipsis, however many dots it was read as; but a
        // colon between digits is a colon set upright (10:30), and so is any
        // colon in Chinese.
        MangaCellShape.DOTS -> when {
            read.size == 1 && read[0] in colonLookalikes && (
                language == MangaTextLanguage.CHINESE ||
                    (previous != null && isDigit(previous) && following != null && isDigit(following))
                ) -> null
            !read.all { it in dotsReadings } || read == listOf("…") || read == listOf("‥") -> null
            else -> listOf("…")
        }
        MangaCellShape.COLON -> when {
            read.size == 2 -> listOf("：")
            read[0] !in colonReadings || read[0] == "：" || read[0] == ":" -> null
            else -> listOf("：")
        }
        MangaCellShape.DOT -> if (read[0] !in dotReadings || read[0] == "・") null else listOf("・")
        MangaCellShape.BAR -> if (read[0] !in barReadings) {
            null
        } else {
            val afterKana = previous != null && isKanaOrLongVowel(previous)
            // A digit 1 drawn as one straight stroke is a bar too: 1 becomes
            // a mark only after kana or next to another bar (1ー for ――), and
            // stays a digit anywhere else (1年, 10:30, 11時).
            if ((read[0] == "1" || read[0] == "１") && !afterKana && previous != "―" &&
                !(following != null && following in barMarks)
            ) {
                null
            } else {
                val mark = if (afterKana) "ー" else "―"
                if (read[0] == mark) null else listOf(mark)
            }
        }
        MangaCellShape.DASH ->
            if (!read.all { it in barReadings }) null else if (read == listOf("―", "―")) null else listOf("―", "―")
        MangaCellShape.WAVE -> if (read[0] !in waveReadings || read[0] == "〜") null else listOf("〜")
    }

    /**
     * Marks that are vertical strokes in a recogniser's eyes but never
     * letters of a Japanese word.
     */
    private val strokeLookalikes: Set<String> = setOf("|", "｜", "丨", "ǀ", "l", "I", "ı", "ⅼ", "￨", "│", "〡")
    private val colonLookalikes: Set<String> = setOf("：", ":", "；", ";")
    /** What the other half of a two-em dash read as one bar and a 1 can be. */
    private val barMarks: Set<String> = setOf("ー", "―", "—", "─", "━", "一", "|", "｜")
    private val dashLookalikes: Set<String> = setOf("—", "－", "-", "‐", "‑", "−", "─", "━", "–", "―", "ｰ")
    /**
     * Katakana drawn like a kanji numeral, put back between two kanji one of
     * which is a numeral or 第 (十ニ月, 第ー話). The other look-alikes (カ ロ
     * ト ハ ヒ ム メ …) between kanji are usually meant (一カ月, 数カ所,
     * 日ロ首脳, 我ハ王) and stay (2.5.0 review).
     */
    private val katakanaToKanji: Map<String, String> = mapOf("ニ" to "二", "ー" to "一")
    private val numeralKanji: Set<String> = setOf(
        "〇", "一", "二", "三", "四", "五", "六", "七", "八", "九", "十", "百", "千", "万", "億", "兆", "第"
    )
    /**
     * Kanji drawn almost like a katakana and never meant between two
     * katakana. 一 二 八 千 (numerals: マイナス一ポイント, ゲーム二セット) and
     * 力 (チーム力アップ) are left out: they stand there as themselves
     * (2.5.0 review).
     */
    private val kanjiToKatakana: Map<String, String> = mapOf(
        "口" to "ロ", "工" to "エ", "夕" to "タ", "卜" to "ト", "匕" to "ヒ", "乂" to "メ", "厶" to "ム", "彡" to "ミ",
        "才" to "オ", "又" to "ヌ"
    )
    /** Hiragana and katakana drawn alike; the particle へ between two katakana words (ゴールへシュート) stays. */
    private val hiraganaToKatakana: Map<String, String> = mapOf("べ" to "ベ", "ぺ" to "ペ", "り" to "リ")
    private val katakanaToHiragana: Map<String, String> = mapOf("ヘ" to "へ", "ベ" to "べ", "ペ" to "ぺ", "リ" to "り")
    private val longVowelPartners: Set<String> = setOf("ー", "っ", "ッ")
    private val counterKana: Set<String> = setOf("か", "が", "ヶ", "ケ", "カ", "ヵ")
    /** Small katakana, part of the mora before them. */
    private val smallKatakana: Set<String> = setOf("ァ", "ィ", "ゥ", "ェ", "ォ", "ャ", "ュ", "ョ", "ヮ", "ヵ", "ヶ", "ッ")

    /**
     * Misread marks and look-alike characters put back from the characters
     * around them, for a reading whose cell shapes are not known (a window
     * read around the finger, a dark box, a scanned PDF page) or whose
     * alignment was given up (2.5.0 §2 and review). Conservative: when in
     * doubt a character stays. One character for one; spaces and line
     * breaks are looked through.
     *
     * - Vertical presentation forms become the ordinary marks (Japanese
     *   and Chinese).
     * - Vertical Japanese only: ： : ； ; becomes ！ after ！ and ？ after ？
     *   (!! or ？？ set side by side), otherwise … unless it stands between
     *   two digits (10:30) or after a Latin letter (Q:); | ｜ l I and the
     *   like become ー after kana, or ― before kana when nothing Latin or
     *   numeric is next to it; 1 or １ becomes ー between two kana of one
     *   script (っ and ッ go with either, ー after it), but not after ー
     *   (ナンバー1の), not before つ or こ (1つ, 1こ), not before か ヶ ケ カ ヵ
     *   followed by a kanji (1か月), and after katakana only when it follows
     *   the first mora of the word (コ1ヒー, not レベル1アップ).
     * - Japanese, either direction: 口 工 夕 卜 匕 乂 厶 彡 才 又 between two
     *   katakana become the katakana they look like, and a dash (— - ―)
     *   there becomes ー; べ ぺ り between two katakana become katakana, and
     *   ヘ ベ ペ リ between two hiragana become hiragana. 一 二 and other kanji
     *   there stay.
     * - Japanese and Chinese: ニ or ー between two kanji becomes 二 or 一 when
     *   one of the two is a numeral or 第 (十ニ月, 第ー話).
     */
    fun repairedByContext(text: String, vertical: Boolean, language: MangaTextLanguage): String {
        val characters = MangaUnicode.characters(text)
        return contextRepaired(characters, List(characters.size) { SettledBy.NOTHING }, vertical, language)
    }

    /**
     * [repairedByContext] on characters: one settled by a glyph cell is spared
     * the mark rules, one settled by a mark cell every rule (both still count
     * as the neighbours of the others).
     */
    private fun contextRepaired(
        input: List<String>,
        cells: List<SettledBy>,
        vertical: Boolean,
        language: MangaTextLanguage
    ): String {
        if (language == MangaTextLanguage.ENGLISH || input.isEmpty()) return input.joinToString("")
        val characters = input.map { verticalForms[it] ?: it }.toMutableList()
        fun neighbour(start: Int, step: Int): Int? {
            var index = start + step
            while (index >= 0 && index < characters.size) {
                if (!MangaUnicode.isWhitespace(characters[index])) return index
                index += step
            }
            return null
        }
        // Big katakana in the run of katakana (and ー) ending at [end].
        fun katakanaMoras(end: Int): Int {
            var moras = 0
            var index: Int? = end
            while (index != null && isKatakanaOrLongVowel(characters[index])) {
                if (characters[index] != "ー" && characters[index] !in smallKatakana) moras += 1
                index = neighbour(index, -1)
            }
            return moras
        }
        for (index in characters.indices) {
            if (cells[index] == SettledBy.MARK) continue
            val character = characters[index]
            val beforeIndex = neighbour(index, -1)
            val before = beforeIndex?.let { characters[it] }
            val afterIndex = neighbour(index, 1)
            val after = afterIndex?.let { characters[it] }
            val afterNext = afterIndex?.let { neighbour(it, 1) }?.let { characters[it] }
            if (vertical && language == MangaTextLanguage.JAPANESE && cells[index] == SettledBy.NOTHING) {
                if (character in colonLookalikes) {
                    val betweenDigits = before != null && isDigit(before) && after != null && isDigit(after)
                    if (before == "！" || before == "？") {
                        // !! or ？？ set side by side across the column, read as ！： or ？：
                        characters[index] = before
                    } else if (!betweenDigits && !(before != null && isLatinLetter(before))) {
                        characters[index] = "…"
                    }
                    continue
                }
                if (character in strokeLookalikes) {
                    if (before != null && isKanaOrLongVowel(before)) {
                        characters[index] = "ー"
                    } else if (after != null && isKanaOrLongVowel(after) &&
                        !(before != null && (isLatinLetter(before) || isDigit(before)))
                    ) {
                        characters[index] = "―"
                    }
                    continue
                }
                if (character == "1" || character == "１") {
                    val moras = beforeIndex?.let { katakanaMoras(it) } ?: 0
                    if (longVowelFits(before, after, afterNext, moras)) {
                        characters[index] = "ー"
                    }
                    continue
                }
            }
            if (language == MangaTextLanguage.JAPANESE) {
                val katakanaBoth = before != null && isKatakanaOrLongVowel(before) &&
                    after != null && isKatakanaOrLongVowel(after)
                val kana = kanjiToKatakana[character] ?: hiraganaToKatakana[character]
                if (katakanaBoth && kana != null) {
                    characters[index] = kana
                    continue
                }
                if (katakanaBoth && character in dashLookalikes) {
                    characters[index] = "ー"
                    continue
                }
                val hiragana = katakanaToHiragana[character]
                if (before != null && isHiraganaLetter(before) && after != null && isHiraganaLetter(after) &&
                    hiragana != null
                ) {
                    characters[index] = hiragana
                    continue
                }
            }
            val kanji = katakanaToKanji[character]
            if (before != null && isKanji(before) && after != null && isKanji(after) && kanji != null &&
                (before in numeralKanji || after in numeralKanji)
            ) {
                characters[index] = kanji
            }
        }
        return characters.joinToString("")
    }

    /**
     * Whether a 1 between [before] and [after] is a long vowel (see
     * [repairedByContext]); [katakanaMoras] counts the big katakana of the
     * katakana run that ends with [before].
     */
    private fun longVowelFits(before: String?, after: String?, afterNext: String?, katakanaMoras: Int): Boolean {
        if (before == null || after == null || !isKanaOrLongVowel(before) || !isKanaOrLongVowel(after) ||
            before == "ー"
        ) {
            return false
        }
        if (before !in longVowelPartners && after !in longVowelPartners &&
            isHiraganaLetter(before) != isHiraganaLetter(after)
        ) {
            return false
        }
        if (after == "つ" || after == "こ") return false
        if (after in counterKana && afterNext != null && isKanji(afterNext)) return false
        // After katakana only right after a word's first mora (コ1ヒー): a
        // longer word before it is a name with its number (レベル1アップ).
        if (isKatakanaOrLongVowel(before) && katakanaMoras > 1) return false
        return true
    }

    private fun firstScalar(character: String): Int =
        if (character.isEmpty()) 0 else MangaUnicode.codePointAt(character, 0)

    /** Hiragana letters, small ones included (ぁ–ゖ). */
    private fun isHiraganaLetter(character: String): Boolean = firstScalar(character) in 0x3041..0x3096

    /** Katakana letters (ァ–ヺ, ㇰ–ㇿ) or the long vowel mark ー. */
    private fun isKatakanaOrLongVowel(character: String): Boolean {
        val value = firstScalar(character)
        return value in 0x30A1..0x30FA || value == 0x30FC || value in 0x31F0..0x31FF
    }

    private fun isKanaOrLongVowel(character: String): Boolean =
        isHiraganaLetter(character) || isKatakanaOrLongVowel(character)

    /** CJK ideographs with 々 〆 〇. */
    private fun isKanji(character: String): Boolean {
        val value = firstScalar(character)
        return value in 0x4E00..0x9FFF || value in 0x3400..0x4DBF ||
            value in 0xF900..0xFAFF || value in 0x20000..0x2FFFF ||
            value == 0x3005 || value == 0x3006 || value == 0x3007
    }

    private fun isDigit(character: String): Boolean {
        val value = firstScalar(character)
        return value in 0x30..0x39 || value in 0xFF10..0xFF19
    }

    private fun isLatinLetter(character: String): Boolean {
        val value = firstScalar(character)
        return value in 0x41..0x5A || value in 0x61..0x7A ||
            value in 0xFF21..0xFF3A || value in 0xFF41..0xFF5A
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
        // 2.6.0: an editor's note set in the margin (※CABG=…) beside the panels,
        // within 15% of an edge. Live Text reads the mark as ※, ^, ＾, * or ＊.
        val mark = MangaUnicode.characters(MangaUnicode.trimmed(text)).firstOrNull()
        if (mark != null && mark in NOTE_MARKS) {
            val noteBandY = pageHeight.toDouble() * 0.15
            val noteBandX = pageWidth.toDouble() * 0.15
            if (bounds.maxY.toDouble() >= pageHeight.toDouble() - noteBandY || bounds.minY.toDouble() <= noteBandY ||
                bounds.minX.toDouble() <= noteBandX || bounds.maxX.toDouble() >= pageWidth.toDouble() - noteBandX
            ) {
                return true
            }
        }
        // 2.6.0: a page number set between dashes or in brackets (—48—, ー13ー, (12)) is a number too.
        val digits = MangaUnicode.characters(text).filter { !MangaUnicode.isWhitespace(it) && it !in PAGE_NUMBER_DRESSING }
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

    private val NOTE_MARKS = setOf("※", "^", "＾", "*", "＊")

    private val PAGE_NUMBER_DRESSING = setOf(
        "-", "－", "—", "―", "‐", "−", "–", "ー", "一", "(", ")", "（", "）", "・", ".", "．", "·", "~", "～"
    )

    private val CHAPTER_NUMERALS = "0123456789０１２３４５６７８９一二三四五六七八九十百〇".map { it.toString() }.toSet()

    /**
     * Whether a reading opens with a chapter number (2.6.0), so a page
     * translation leaves the chapter title out (a tap still reads it): 第 and a
     * number (Arabic, full-width or kanji) and 話, 回 or 章, not followed by
     * hiragana (第2回の会議 is speech); or エピ and a number within the next four
     * characters (エピソード6). Spaces are ignored.
     */
    fun isChapterHeading(text: String): Boolean {
        val compact = MangaUnicode.characters(text).filter { !MangaUnicode.isWhitespace(it) }
        if (compact.isNotEmpty() && compact[0] == "第") {
            var position = 1
            while (position < compact.size && compact[position] in CHAPTER_NUMERALS) position += 1
            if (position == 1) return false
            if (position >= compact.size || compact[position] !in setOf("話", "回", "章")) return false
            if (position + 1 >= compact.size) return true
            val next = compact[position + 1]
            return !MangaUnicode.codePoints(next).all { it in 0x3041..0x309F }
        }
        if (compact.size >= 2 && compact[0] == "エ" && compact[1] == "ピ") {
            return compact.drop(2).take(4).any { it in CHAPTER_NUMERALS }
        }
        return false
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

    // MARK: - Whole-page readings worth erasing and translating (2.5.0 review)

    /**
     * Whether a reading of one block found on a whole page is text worth
     * erasing and translating, or a face, a hand or a sheet the geometry took
     * for a box and the recogniser read as noise (「2」「HESS」「こう.」「パ。」).
     * Judged by code point; punctuation, marks and spaces are left out, except
     * that ASCII punctuation other than ! and ? counts as noise. [language] is
     * the source language (null when not known):
     *
     * - Japanese: at least two kana or kanji, making up 60% or more of the
     *   rest, and when there are only two, nothing Latin and no ASCII
     *   punctuation beside them (こう. is not dialogue, はい！ is).
     * - English: a word of at least three Latin letters.
     * - Chinese: at least two Han characters.
     * - Unknown: any of the three.
     *
     * 2.9.0: in a short balloon ([shortBalloon], see
     * [MangaTextLocator.isShortBalloon]) one letter and its marks are believed
     * too ([isShortUtterance]: あ…, え！？, 呃…), as a tap on it always showed
     * them.
     *
     * Swift `MangaTextPolicy.isPlausiblePageText`, checked against
     * `shared/parity/manga_text.json`.
     */
    fun isPlausiblePageText(text: String, language: LanguageCode?, shortBalloon: Boolean = false): Boolean =
        isPlausiblePageTextForTag(text, language?.tag, shortBalloon)

    /**
     * [isPlausiblePageText] for a language tag (ja, en, zh-Hans; anything else
     * is unknown). Swift `isPlausiblePageText(_:languageTag:)`.
     */
    fun isPlausiblePageTextForTag(text: String, languageTag: String?, shortBalloon: Boolean = false): Boolean {
        if (shortBalloon && isShortUtterance(text, languageTag)) return true
        val tag = languageTag?.lowercase().orEmpty()
        var letters = 0
        var han = 0
        var others = 0
        var noise = 0
        var run = 0
        var longestWord = 0
        for (value in MangaUnicode.codePoints(text)) {
            val latin = value in 0x41..0x5A || value in 0x61..0x7A
            run = if (latin) run + 1 else 0
            longestWord = kotlin.math.max(longestWord, run)
            when (pageTextClass(value)) {
                PageTextClass.SPACE, PageTextClass.MARK -> Unit
                PageTextClass.KANA -> letters += 1
                PageTextClass.KANJI -> {
                    letters += 1
                    han += 1
                }
                PageTextClass.NOISE -> {
                    others += 1
                    noise += 1
                }
                PageTextClass.OTHER -> others += 1
            }
        }
        val japanese = letters >= 2 && letters * 5 >= (letters + others) * 3 && (letters >= 3 || noise == 0)
        val english = longestWord >= 3
        val chinese = han >= 2
        return when {
            tag.startsWith("ja") -> japanese
            tag.startsWith("en") -> english
            tag.startsWith("zh") -> chinese
            else -> japanese || english || chinese
        }
    }

    // MARK: - One letter and marks in a short balloon (2.9.0)

    /**
     * The marks a one-letter utterance may carry after its letter (2.9.0):
     * ellipses and dots, long vowels and dashes, wave dashes, ！ and ？, and
     * the colon a vertical ellipsis is misread as.
     */
    val shortUtteranceMarks: Set<String> = setOf(
        "…", "‥", "・", "ー", "―", "—", "－", "‐", "─", "〜", "～", "！", "？", "!", "?", "：", ":"
    )

    /** Han characters that are a stroke of drawing more often than a word. */
    private val strokeLikeHan: Set<String> = setOf("一", "二", "三", "川", "丨")

    /**
     * Whether a reading is one letter followed only by marks (2.9.0): あ…,
     * え！？, お――……, or for Chinese 呃…, 啊！; or a number of one or two
     * digits and a Han character after it, then marks (7月――, 3班…). Spaces
     * are ignored. The letter: a kana or a kanji for Japanese (`ja`), a Han
     * character for Chinese (`zh`), either for an unknown tag, never for
     * English; not one of 一 二 三 川 丨. After it one or more of
     * [shortUtteranceMarks] and nothing else (ーい, 「あ, あC, 1あ…, 123月…
     * are not). [isPlausiblePageText] believes it only in a short balloon.
     * Swift `isShortUtterance`.
     */
    fun isShortUtterance(text: String, languageTag: String?): Boolean {
        val tag = languageTag?.lowercase().orEmpty()
        if (tag.startsWith("en")) return false
        val characters = MangaUnicode.characters(text).filter { !MangaUnicode.isWhitespace(it) }
        val digits = characters.takeWhile { character ->
            val scalars = MangaUnicode.codePoints(character)
            scalars.size == 1 && (scalars[0] in 0x30..0x39 || scalars[0] in 0xFF10..0xFF19)
        }.size
        if (digits > 2 || characters.size < digits + 2) return false
        val first = characters[digits]
        if (first in strokeLikeHan) return false
        val scalars = MangaUnicode.codePoints(first)
        val kana = scalars.size == 1 && isKanaLetterScalar(scalars[0])
        val han = scalars.size == 1 && isHanScalar(scalars[0])
        val letter = if (digits > 0 || tag.startsWith("zh")) han else (kana || han)
        if (!letter) return false
        return characters.drop(digits + 1).all { it in shortUtteranceMarks }
    }

    // MARK: - Which language a block's own script points to (2.9.0)

    /**
     * Hiragana and katakana letters (the long-vowel mark ー and the middle dot
     * ・ left out: Chinese prints them too), half-width katakana letters, and
     * 々 〆, which only Japanese prints. Swift `isKanaLetterScalar`; not
     * [isKanaOrLongVowel], which has the long-vowel mark.
     */
    fun isKanaLetterScalar(value: Int): Boolean =
        value in 0x3041..0x3096 || value in 0x309D..0x309F ||
            value in 0x30A1..0x30FA || value in 0x30FD..0x30FF ||
            value in 0x31F0..0x31FF || value in 0xFF66..0xFF6F ||
            value in 0xFF71..0xFF9D || value == 0x3005 || value == 0x3006

    /** CJK ideographs: the unified block and extension A, the compatibility block, and the supplementary planes. Swift `isHanScalar`. */
    fun isHanScalar(value: Int): Boolean =
        value in 0x4E00..0x9FFF || value in 0x3400..0x4DBF ||
            value in 0xF900..0xFAFF || value in 0x20000..0x2FFFF

    /**
     * The Han characters of GB 2312 (both levels, 6763) that JIS X 0208 does
     * not have, radicals left out: 3413 simplified forms (说 这 么 啊 呃 晕
     * 该 …) that a Japanese book does not print (2.9.0). The table is
     * [MangaSimplifiedHanzi.text]; `manga_text.json` (`simplifiedOnly`) holds
     * its count and the characters, which both platforms' tests compare.
     */
    val simplifiedOnlyHanzi: Set<Int> by lazy { MangaUnicode.codePoints(MangaSimplifiedHanzi.text).toHashSet() }

    /** [MangaSimplifiedHanzi.text]: the same characters, in code-point order (for the parity check). */
    val simplifiedOnlyHanziText: String get() = MangaSimplifiedHanzi.text

    /**
     * What a reading's own script says its language is (2.9.0), whatever the
     * book is set to: Chinese when it has no kana ([isKanaLetterScalar]) and
     * at least one Han character only simplified Chinese prints
     * ([simplifiedOnlyHanzi]); Japanese when it has kana and they are at
     * least half of its kana and Han characters; null otherwise (Han both
     * languages print, Latin, digits, marks). Counted by code point.
     * Swift `scriptLanguage(of:)`.
     */
    fun scriptLanguage(text: String): MangaTextLanguage? {
        var kana = 0
        var han = 0
        var simplified = 0
        for (value in MangaUnicode.codePoints(text)) {
            if (isKanaLetterScalar(value)) {
                kana += 1
            } else if (isHanScalar(value)) {
                han += 1
                if (value in simplifiedOnlyHanzi) simplified += 1
            }
        }
        if (kana == 0 && simplified >= 1) return MangaTextLanguage.CHINESE
        if (kana >= 1 && kana * 2 >= kana + han) return MangaTextLanguage.JAPANESE
        return null
    }

    /**
     * Whether a Japanese-model reading may be simplified Chinese forced into
     * Japanese (2.9.0): at least one Han character and fewer than one kana
     * ([isKanaLetterScalar]) in three of them (清向, 不孩是送的啊, 量人群,
     * 怎么か好呀～). Such a reading is read again in Chinese. Swift `mayBeChinese`.
     */
    fun mayBeChinese(text: String): Boolean {
        var kana = 0
        var han = 0
        for (value in MangaUnicode.codePoints(text)) {
            if (isKanaLetterScalar(value)) kana += 1 else if (isHanScalar(value)) han += 1
        }
        return han >= 1 && kana * 3 < han
    }

    /** At least this many Han characters make a reading clearly Chinese (2.9.0, [isClearlyChinese]). */
    const val CLEARLY_CHINESE_MINIMUM_HAN = 3

    /**
     * Whether a reading in Chinese is clearly Chinese (2.9.0), enough to judge
     * a block of a Japanese or untagged book Chinese: no kana, at least one
     * simplified-only character ([simplifiedOnlyHanzi]), and either at least
     * [CLEARLY_CHINESE_MINIMUM_HAN] Han characters of which two or a third are
     * simplified-only (请问去学校要怎么走呢, 晕人群, but not 血小板60单位 or
     * 向原一乡, where the recogniser took a Japanese form for a simplified one,
     * nor 台吧 read off a face), or, in a short balloon, one letter and marks
     * ([isShortUtterance]: 呃…). Swift `isClearlyChinese`.
     */
    fun isClearlyChinese(text: String, shortBalloon: Boolean = false): Boolean {
        var kana = 0
        var han = 0
        var simplified = 0
        for (value in MangaUnicode.codePoints(text)) {
            if (isKanaLetterScalar(value)) {
                kana += 1
            } else if (isHanScalar(value)) {
                han += 1
                if (value in simplifiedOnlyHanzi) simplified += 1
            }
        }
        if (kana != 0 || simplified < 1) return false
        if (han >= CLEARLY_CHINESE_MINIMUM_HAN && (simplified >= 2 || simplified * 3 >= han)) return true
        return shortBalloon && isShortUtterance(text, "zh")
    }

    private enum class PageTextClass { SPACE, MARK, KANA, KANJI, NOISE, OTHER }

    /** What one code point of a page reading is, for [isPlausiblePageText]. */
    private fun pageTextClass(value: Int): PageTextClass = when (value) {
        in 0..0x20, 0x85, 0xA0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 ->
            PageTextClass.SPACE
        0x21, 0x3F -> PageTextClass.MARK
        in 0x41..0x5A, in 0x61..0x7A, in 0xFF21..0xFF3A, in 0xFF41..0xFF5A -> PageTextClass.NOISE
        in 0x22..0x2F, in 0x3A..0x40, in 0x5B..0x60, in 0x7B..0x7E -> PageTextClass.NOISE
        0x3005, 0x3006, 0x3007 -> PageTextClass.KANA
        in 0x3400..0x4DBF, in 0x4E00..0x9FFF, in 0xF900..0xFAFF, in 0x20000..0x2FFFF -> PageTextClass.KANJI
        in 0x3041..0x3096, in 0x309D..0x309F, in 0x30A1..0x30FA, in 0x30FD..0x30FF, in 0x31F0..0x31FF,
        in 0xFF66..0xFF6F, in 0xFF71..0xFF9D -> PageTextClass.KANA
        in 0xA1..0xBF, 0xD7, 0xF7, in 0x2010..0x205E, in 0x2190..0x2BFF, in 0x3001..0x3004, in 0x3008..0x303F,
        in 0x3099..0x309C, 0x30A0, 0x30FB, 0x30FC, in 0xFE10..0xFE1F, in 0xFE30..0xFE4F,
        in 0xFF01..0xFF0F, in 0xFF1A..0xFF20, in 0xFF3B..0xFF40, in 0xFF5B..0xFF65, 0xFF70, 0xFF9E, 0xFF9F,
        in 0x1F000..0x1FAFF -> PageTextClass.MARK
        else -> PageTextClass.OTHER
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

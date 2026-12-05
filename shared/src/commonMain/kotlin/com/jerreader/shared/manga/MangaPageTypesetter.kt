package com.jerreader.shared.manga

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// 漫画整页翻译的排字部分（2.5.0）：按气泡内部的实际形状，把译文逐字排进原文的位置。
// 只做几何：字宽按全角 1em、半角拉丁和数字 0.5em 估（界面可传入真实量宽），画字交给
// 界面。这是 iOS `Jerreader/Features/Reader/MangaPageTypesetter.swift` 的逐行移植；两端用
// 同一份 `shared/parity/manga_typeset.json` 核对（安卓 `MangaPageRenderParityTest`，iOS
// 主机测试 `manga-page-render`），改规则先改用例。
//
// 方向跟随原文：竖排气泡排竖排，横排旁白排横排。竖排的列从右往左；列与列顶端对齐，整块
// 在气泡里居中（天揃え），只有气泡的弧线让某一列在公共顶端放不下时，才把那一列单独挪动。
// 横排每行在本行可用宽度里居中。
//
// Swift 按 Unicode 标量（`unicodeScalars`）处理文字，这里按码点（自己拆代理对）；
// `preferredBreaks` 同样按码点计。

/** A rectangle in pixels, origin top-left. */
data class MangaTypesetRect(val x: Double, val y: Double, val width: Double, val height: Double) {
    val maxX: Double get() = x + width
    val maxY: Double get() = y + height
}

/** A stretch along one axis, in pixels: lower until upper. */
data class MangaTypesetRange(val lower: Double, val upper: Double) {
    val length: Double get() = upper - lower
}

/** What to typeset and where. */
data class MangaTypesetRequest(
    /** The translation. A line break forces a new column (row). */
    val text: String,
    /** Columns right to left (the source was vertical), else rows top to bottom. */
    val vertical: Boolean,
    /** The area the text may use: the balloon's inside, or for a box with no profile the rectangle itself. */
    val frame: MangaTypesetRect,
    /**
     * The inside across the frame, in equal steps: for vertical text sample
     * i covers x in frame.x + [i, i + 1) * frame.width / count and gives the
     * inside's [top, bottom] there; for horizontal text the same along y,
     * giving [left, right]. null where nothing is inside. Empty: the frame is
     * a rectangle. [MangaPageTypesetter.profile] reads one off a mask.
     */
    val profile: List<MangaTypesetRange?> = emptyList(),
    /** The source text's size in pixels (one em of the original lettering). */
    val sourceGlyphSize: Double,
    /** Kept clear of the outline at both ends of every line and beside the outer lines, in em. */
    val padding: Double = 0.3,
    /** Between neighbouring columns (rows), in em. */
    val lineGap: Double = 0.2,
    val maximumScale: Double = 1.1,
    val minimumScale: Double = 0.55,
    /**
     * Where lines break best, in code points of [text] (i: a break before
     * code point i): the word starts the platform's tokenizer finds (ICU
     * `BreakIterator`, `NLTokenizer`). Two characters with no boundary
     * between them are split only when a line has nowhere else to break.
     * null: anywhere between CJK characters.
     */
    val preferredBreaks: Set<Int>? = null,
    /**
     * The source text's glyph box, furigana left out, pixels: the block
     * takes its proportions (the original's column length) and is centred on
     * it. null: on the inside.
     */
    val sourceBounds: MangaTypesetRect? = null
)

/** One thing to draw. */
data class MangaTypesetGlyph(
    /** What to draw: a vertical form where there is one. */
    val text: String,
    /** The characters of the translation it stands for. */
    val original: String,
    /** The centre of its cell (row), pixels. */
    val x: Double,
    val y: Double,
    val kind: Kind,
    val fallback: Fallback,
    /**
     * Along the line, pixels: one cell, a rotated word's estimated length,
     * a row's estimated width. The cell is `fontSize` across the line.
     */
    val extent: Double,
    /** The most it may take along the line: a renderer whose measured word or row comes out longer squeezes it to this. */
    val room: Double
) {
    enum class Kind(val raw: String) {
        /** One character upright in its cell (vertical text). */
        UPRIGHT("upright"),

        /** A few half-width characters set side by side in one cell (縦中横). */
        TATE_CHU_YOKO("tateChuYoko"),

        /** Turned 90° clockwise round its centre: a Latin word, ー, 〜. */
        ROTATED("rotated"),

        /** A whole row of horizontal text, drawn as one run centred on (x, y). */
        LINE("line")
    }

    /**
     * What to do when the font has no glyph for [text] (a vertical
     * presentation form, U+FE10 …); the renderer checks (`Paint.hasGlyph`).
     */
    enum class Fallback(val raw: String) {
        /** [text] is [original]: nothing to fall back from. */
        NONE("none"),

        /** Draw [original] upright instead (！ ？). */
        UPRIGHT("upright"),

        /** Draw [original] turned 90° clockwise (brackets, dashes, ellipses, ：；). */
        ROTATE("rotate"),

        /** Draw [original] upright, moved half an em right and half an em up, where a vertical comma or full stop sits (，、。). */
        SHIFT_UP_RIGHT("shiftUpRight")
    }
}

data class MangaTypesetResult(
    val fontSize: Double,
    /** Between neighbouring columns (rows), pixels. */
    val lineGap: Double,
    val lineCount: Int,
    val glyphs: List<MangaTypesetGlyph>,
    /** The text did not fit even at the smallest size; it ends in an ellipsis. */
    val truncated: Boolean,
    /**
     * Set in columns. A vertical request comes back in rows when columns
     * would hold fewer than three characters each (2.5.0 review).
     */
    val vertical: Boolean = false
)

object MangaPageTypesetter {
    // Units

    private enum class PieceKind { GLYPH, TATE_CHU_YOKO, ROTATED, WORD, SPACE, NEWLINE }

    /** One unbreakable piece: a cell of vertical text, a word of horizontal text (Swift `Unit`). */
    private data class Piece(
        val kind: PieceKind,
        val text: String,
        val original: String,
        val fallback: MangaTypesetGlyph.Fallback = MangaTypesetGlyph.Fallback.NONE,
        /** Along the line, in em. */
        val advance: Double,
        /** May not begin a line (、。」！ー…). */
        val noStart: Boolean = false,
        /** May not end a line (「（). */
        val noEnd: Boolean = false,
        /** No break between this piece and the one before (inside …… or a long number). */
        val glued: Boolean = false,
        /** Where it starts in the text, in code points ([MangaTypesetRequest.preferredBreaks]). */
        val start: Int = 0
    )

    // Character classes

    /** Vertical presentation forms and what to draw without them. */
    private val verticalForms: Map<Int, Pair<Int, MangaTypesetGlyph.Fallback>> = run {
        val shift = MangaTypesetGlyph.Fallback.SHIFT_UP_RIGHT
        val rotate = MangaTypesetGlyph.Fallback.ROTATE
        val upright = MangaTypesetGlyph.Fallback.UPRIGHT
        mapOf(
            0xFF0C to (0xFE10 to shift), 0x3001 to (0xFE11 to shift), 0x3002 to (0xFE12 to shift),
            0xFF1A to (0xFE13 to rotate), 0xFF1B to (0xFE14 to rotate), 0xFF01 to (0xFE15 to upright), 0xFF1F to (0xFE16 to upright),
            0x3016 to (0xFE17 to rotate), 0x3017 to (0xFE18 to rotate), 0x2026 to (0xFE19 to rotate), 0x22EF to (0xFE19 to rotate),
            0x2025 to (0xFE30 to rotate), 0x2014 to (0xFE31 to rotate), 0x2015 to (0xFE31 to rotate), 0x2500 to (0xFE31 to rotate),
            0x2013 to (0xFE32 to rotate),
            0xFF08 to (0xFE35 to rotate), 0xFF09 to (0xFE36 to rotate), 0xFF5B to (0xFE37 to rotate), 0xFF5D to (0xFE38 to rotate),
            0x3014 to (0xFE39 to rotate), 0x3015 to (0xFE3A to rotate), 0x3010 to (0xFE3B to rotate), 0x3011 to (0xFE3C to rotate),
            0x300A to (0xFE3D to rotate), 0x300B to (0xFE3E to rotate), 0x3008 to (0xFE3F to rotate), 0x3009 to (0xFE40 to rotate),
            0x300C to (0xFE41 to rotate), 0x300D to (0xFE42 to rotate), 0x300E to (0xFE43 to rotate), 0x300F to (0xFE44 to rotate),
            0xFF3B to (0xFE47 to rotate), 0xFF3D to (0xFE48 to rotate)
        )
    }

    /** Set turned in vertical text, having no vertical form: the long vowel mark, wave dashes, lone hyphens. */
    private val turned: Set<Int> = setOf(0x30FC, 0x301C, 0xFF5E, 0x007E, 0x002D, 0x2010, 0x2212, 0xFF0D)

    /** May not begin a line: closing brackets, stops, ellipses, small kana. */
    private val noStartScalars: Set<Int> = HashSet<Int>().apply {
        addAll(
            listOf(
                0xFF09, 0x3015, 0x3011, 0x300B, 0x3009, 0x300D, 0x300F, 0xFF5D, 0x3017, 0xFF3D, 0x201D, 0x2019, 0x29, 0x5D, 0x7D,
                0xFF0C, 0x3001, 0x3002, 0xFF0E, 0xFF1A, 0xFF1B, 0xFF01, 0xFF1F, 0x2C, 0x2E, 0x3A, 0x3B, 0x21, 0x3F,
                0x2026, 0x2025, 0x22EF, 0x30FB, 0x30FC, 0x301C, 0xFF5E, 0x7E, 0x3005, 0x309D, 0x309E, 0x30FD, 0x30FE,
                0x3041, 0x3043, 0x3045, 0x3047, 0x3049, 0x3063, 0x3083, 0x3085, 0x3087, 0x308E, 0x3095, 0x3096,
                0x30A1, 0x30A3, 0x30A5, 0x30A7, 0x30A9, 0x30C3, 0x30E3, 0x30E5, 0x30E7, 0x30EE, 0x30F5, 0x30F6,
                0x25, 0xFF05, 0x2030, 0x2103, 0xB0,
                0xFE10, 0xFE11, 0xFE12, 0xFE13, 0xFE14, 0xFE15, 0xFE16, 0xFE18, 0xFE19, 0xFE30,
                0xFE36, 0xFE38, 0xFE3A, 0xFE3C, 0xFE3E, 0xFE40, 0xFE42, 0xFE44, 0xFE48
            )
        )
        for (v in 0x31F0..0x31FF) add(v)
    }

    /** May not end a line: opening brackets. */
    private val noEndScalars: Set<Int> = setOf(
        0xFF08, 0x3014, 0x3010, 0x300A, 0x3008, 0x300C, 0x300E, 0xFF5B, 0x3016, 0xFF3B, 0x201C, 0x2018, 0x28, 0x5B, 0x7B,
        0xFE35, 0xFE37, 0xFE39, 0xFE3B, 0xFE3D, 0xFE3F, 0xFE41, 0xFE43, 0xFE47, 0xFE17
    )

    private fun isSpace(v: Int): Boolean = v == 0x20 || v == 0x09 || v == 0xA0 || v == 0x3000

    private fun isDigit(v: Int): Boolean = (v in 0x30..0x39) || (v in 0xFF10..0xFF19)

    private fun isBang(v: Int): Boolean = v == 0x21 || v == 0x3F || v == 0xFF01 || v == 0xFF1F

    /** A Latin letter: ASCII, Latin-1 and Latin Extended (not × ÷). */
    private fun isLatinLetter(v: Int): Boolean =
        (v in 0x41..0x5A) || (v in 0x61..0x7A) || (v in 0xC0..0x24F && v != 0xD7 && v != 0xF7)

    /** Drawn one em wide by CJK fonts. */
    fun isFullWidth(v: Int): Boolean =
        (v in 0x1100..0x115F) || (v in 0x2E80..0xA4CF) || (v in 0xAC00..0xD7A3) ||
            (v in 0xF900..0xFAFF) || (v in 0xFE10..0xFE19) || (v in 0xFE30..0xFE4F) ||
            (v in 0xFF00..0xFF60) || (v in 0xFFE0..0xFFE6) || (v in 0x1F000..0x1FAFF) ||
            (v in 0x20000..0x3FFFF)

    /** General punctuation CJK fonts draw one em wide. */
    private val widePunctuation: Set<Int> = setOf(0x2014, 0x2015, 0x2025, 0x2026, 0x2018, 0x2019, 0x201C, 0x201D, 0x203B)

    /**
     * The estimate used when the renderer measures nothing: full-width one
     * em, half-width Latin, digits and punctuation half an em, a space 0.3.
     */
    fun estimatedAdvance(v: Int): Double {
        if (v == 0x20 || v == 0x09 || v == 0xA0) return 0.3
        if (isFullWidth(v)) return 1.0
        if (v in 0x2000..0x206F) return if (v in widePunctuation) 1.0 else 0.5
        if (v in 0x2100..0x2BFF) return 1.0
        return 0.5
    }

    fun estimatedWidth(text: String): Double {
        var total = 0.0
        for (v in codePoints(text)) total += estimatedAdvance(v)
        return total
    }

    /** The code points of [text] (Swift's unicode scalars); a lone surrogate counts as itself. */
    fun codePoints(text: String): IntArray {
        val out = IntArray(text.length)
        var count = 0
        var i = 0
        while (i < text.length) {
            val c = text[i].code
            if (c in 0xD800..0xDBFF && i + 1 < text.length && text[i + 1].code in 0xDC00..0xDFFF) {
                out[count] = 0x10000 + ((c - 0xD800) shl 10) + (text[i + 1].code - 0xDC00)
                i += 2
            } else {
                out[count] = c
                i += 1
            }
            count += 1
        }
        return out.copyOf(count)
    }

    /** A string of code points; surrogate values (not scalars) are left out, as Swift does. */
    private fun string(scalars: IntArray): String {
        val builder = StringBuilder()
        for (v in scalars) {
            if (v < 0 || v > 0x10FFFF || v in 0xD800..0xDFFF) continue
            if (v >= 0x10000) {
                builder.append(Char(0xD800 + ((v - 0x10000) shr 10)))
                builder.append(Char(0xDC00 + ((v - 0x10000) and 0x3FF)))
            } else {
                builder.append(Char(v))
            }
        }
        return builder.toString()
    }

    private fun stringOf(vararg scalars: Int): String = string(scalars)

    private fun lastScalar(text: String): Int? = codePoints(text).lastOrNull()

    private fun halfWidth(v: Int): Int = if (v in 0xFF01..0xFF5E) v - 0xFEE0 else v

    private fun fullWidth(v: Int): Int = if (v in 0x21..0x7E) v + 0xFEE0 else v

    /**
     * Quotes and ASCII punctuation in their vertical CJK forms: “” ‘’ and
     * ASCII quotes become 「」『』 (an apostrophe inside a word stays),
     * ( ) [ ] , : ; become full width.
     */
    private fun verticalNormalized(input: IntArray): IntArray {
        val out = IntArray(input.size)
        var doubleOpen = false
        var singleOpen = false
        for (index in input.indices) {
            val v = input[index]
            val before = if (index > 0) input[index - 1] else 0
            val after = if (index + 1 < input.size) input[index + 1] else 0
            val apostrophe = isLatinLetter(before) && isLatinLetter(after)
            out[index] = when (v) {
                0x201C -> 0x300C
                0x201D -> 0x300D
                0x2018 -> 0x300E
                0x2019 -> if (apostrophe) v else 0x300F
                0x22 -> {
                    val mark = if (doubleOpen) 0x300D else 0x300C
                    doubleOpen = !doubleOpen
                    mark
                }
                0x27 -> if (apostrophe) {
                    v
                } else {
                    val mark = if (singleOpen) 0x300F else 0x300E
                    singleOpen = !singleOpen
                    mark
                }
                0x28 -> 0xFF08
                0x29 -> 0xFF09
                0x5B -> 0xFF3B
                0x5D -> 0xFF3D
                0x7B -> 0xFF5B
                0x7D -> 0xFF5D
                0x2C -> 0xFF0C
                0x3A -> 0xFF1A
                0x3B -> 0xFF1B
                else -> v
            }
        }
        return out
    }

    private fun pieces(text: String, vertical: Boolean, measure: (String) -> Double): MutableList<Piece> {
        var scalars = codePoints(text)
        if (vertical) scalars = verticalNormalized(scalars)
        val units = ArrayList<Piece>()
        var i = 0
        fun appendSpace(v: Int, at: Int) {
            val last = units.lastOrNull()
            if (last != null && (last.kind == PieceKind.SPACE || last.kind == PieceKind.NEWLINE)) return
            if (units.isEmpty()) return
            val advance = if (v == 0x3000) 1.0 else measure(" ")
            units.add(
                Piece(
                    kind = PieceKind.SPACE, text = if (v == 0x3000) "\u3000" else " ", original = stringOf(v),
                    advance = advance, start = at
                )
            )
        }
        while (i < scalars.size) {
            val v = scalars[i]
            if (v == 0x0A) {
                if (units.lastOrNull()?.kind == PieceKind.SPACE) units.removeAt(units.size - 1)
                if (units.isNotEmpty() && units.last().kind != PieceKind.NEWLINE) {
                    units.add(Piece(kind = PieceKind.NEWLINE, text = "\n", original = "\n", advance = 0.0, start = i))
                }
                i += 1
                continue
            }
            if (v == 0x0D || v < 0x20 && v != 0x09) {
                i += 1
                continue
            }
            if (isSpace(v)) {
                appendSpace(v, i)
                i += 1
                continue
            }
            i = if (vertical) verticalPiece(scalars, i, units, measure) else horizontalPiece(scalars, i, units, measure)
        }
        while (units.isNotEmpty() && (units.last().kind == PieceKind.SPACE || units.last().kind == PieceKind.NEWLINE)) {
            units.removeAt(units.size - 1)
        }
        return units
    }

    /** Reads the piece (or pieces) starting at [start] of vertical text; returns the next index. */
    private fun verticalPiece(s: IntArray, start: Int, units: MutableList<Piece>, measure: (String) -> Double): Int {
        val v = s[start]
        // Numbers: one or two digits set across one cell, longer ones a digit a cell.
        if (isDigit(v)) {
            var end = start
            while (end < s.size && isDigit(s[end])) end += 1
            val digits = s.copyOfRange(start, end)
            if (digits.size <= 2) {
                units.add(
                    Piece(
                        kind = PieceKind.TATE_CHU_YOKO, text = string(IntArray(digits.size) { halfWidth(digits[it]) }),
                        original = string(digits), advance = 1.0, start = start
                    )
                )
            } else {
                for (offset in digits.indices) {
                    val d = digits[offset]
                    units.add(
                        Piece(
                            kind = PieceKind.GLYPH, text = stringOf(fullWidth(halfWidth(d))), original = stringOf(d),
                            advance = 1.0, glued = offset > 0, start = start + offset
                        )
                    )
                }
            }
            return end
        }
        // ！ and ？: pairs across one cell (!? !! ?!), a lone one upright.
        if (isBang(v)) {
            var end = start
            while (end < s.size && isBang(s[end])) end += 1
            var k = start
            while (k < end) {
                if (end - k >= 2) {
                    val pair = s.copyOfRange(k, k + 2)
                    units.add(
                        Piece(
                            kind = PieceKind.TATE_CHU_YOKO, text = string(IntArray(2) { halfWidth(pair[it]) }),
                            original = string(pair), advance = 1.0, noStart = true, glued = k > start, start = k
                        )
                    )
                    k += 2
                } else {
                    val full = fullWidth(halfWidth(s[k]))
                    val form = verticalForms.getValue(full)
                    units.add(
                        Piece(
                            kind = PieceKind.GLYPH, text = stringOf(form.first), original = stringOf(full), fallback = form.second,
                            advance = 1.0, noStart = true, glued = k > start, start = k
                        )
                    )
                    k += 1
                }
            }
            return end
        }
        // Latin words: turned, or across one cell when one or two capitals (OK, AI).
        if (isLatinLetter(v)) {
            var end = start + 1
            while (end < s.size) {
                if (isLatinLetter(s[end]) || isDigit(s[end]) && s[end] < 0x80) {
                    end += 1
                } else if ((s[end] == 0x27 || s[end] == 0x2019 || s[end] == 0x2D || s[end] == 0x2E) &&
                    end + 1 < s.size && isLatinLetter(s[end + 1])
                ) {
                    end += 2
                } else {
                    break
                }
            }
            val word = s.copyOfRange(start, end)
            val capitals = word.all { it in 0x41..0x5A }
            if (capitals && word.size <= 2) {
                units.add(Piece(kind = PieceKind.TATE_CHU_YOKO, text = string(word), original = string(word), advance = 1.0, start = start))
            } else {
                val text = string(word)
                units.add(Piece(kind = PieceKind.ROTATED, text = text, original = text, advance = measure(text), start = start))
            }
            return end
        }
        // Dots: ... (and longer) is an ellipsis, a cell per three dots.
        if (v == 0x2E) {
            var end = start
            while (end < s.size && s[end] == 0x2E) end += 1
            val count = end - start
            if (count >= 2) {
                for (k in 0 until max(1, count / 3)) {
                    units.add(
                        Piece(
                            kind = PieceKind.GLYPH, text = "\uFE19", original = "\u2026", fallback = MangaTypesetGlyph.Fallback.ROTATE,
                            advance = 1.0, noStart = true, glued = k > 0, start = start + 3 * k
                        )
                    )
                }
            } else {
                val between = start > 0 && isDigit(s[start - 1]) && end < s.size && isDigit(s[end])
                if (between) {
                    units.add(
                        Piece(
                            kind = PieceKind.GLYPH, text = "\uFF0E", original = ".", advance = 1.0, noStart = true, glued = true,
                            start = start
                        )
                    )
                } else {
                    units.add(
                        Piece(
                            kind = PieceKind.GLYPH, text = "\uFE12", original = "\u3002",
                            fallback = MangaTypesetGlyph.Fallback.SHIFT_UP_RIGHT, advance = 1.0, noStart = true, start = start
                        )
                    )
                }
            }
            return end
        }
        // Two or more ASCII hyphens are a dash.
        if (v == 0x2D && start + 1 < s.size && s[start + 1] == 0x2D) {
            var end = start
            while (end < s.size && s[end] == 0x2D) end += 1
            for (k in 0 until max(1, (end - start) / 2)) {
                units.add(
                    Piece(
                        kind = PieceKind.GLYPH, text = "\uFE31", original = "\u2014", fallback = MangaTypesetGlyph.Fallback.ROTATE,
                        advance = 1.0, glued = k > 0, start = start + 2 * k
                    )
                )
            }
            return end
        }
        val original = stringOf(v)
        val previous = units.lastOrNull()
        // A run of the same ellipsis or dash stays together.
        val continuesRun = previous != null && previous.original == original &&
            (v == 0x2026 || v == 0x22EF || v == 0x2014 || v == 0x2015 || v == 0x2500)
        val noStart = v in noStartScalars
        val noEnd = v in noEndScalars
        val form = verticalForms[v]
        if (form != null) {
            units.add(
                Piece(
                    kind = PieceKind.GLYPH, text = stringOf(form.first), original = original, fallback = form.second, advance = 1.0,
                    noStart = noStart, noEnd = noEnd, glued = continuesRun, start = start
                )
            )
        } else if (v in turned) {
            units.add(
                Piece(
                    kind = PieceKind.ROTATED, text = original, original = original, advance = 1.0, noStart = noStart, noEnd = noEnd,
                    start = start
                )
            )
        } else {
            val half = !isFullWidth(v) && v < 0x2000
            units.add(
                Piece(
                    kind = PieceKind.GLYPH, text = if (half) stringOf(fullWidth(v)) else original, original = original,
                    advance = 1.0, noStart = noStart, noEnd = noEnd, start = start
                )
            )
        }
        return start + 1
    }

    private fun wide(c: Int): Boolean = isFullWidth(c) || (c in 0x2000..0x206F) || c >= 0x2100

    /**
     * Reads the piece starting at [start] of horizontal text: one full-width
     * character, or a run of half-width ones (a word with its punctuation).
     */
    private fun horizontalPiece(s: IntArray, start: Int, units: MutableList<Piece>, measure: (String) -> Double): Int {
        val v = s[start]
        if (wide(v)) {
            val text = stringOf(v)
            val previous = units.lastOrNull()
            val continuesRun = previous != null && previous.original == text && (v == 0x2026 || v == 0x2014 || v == 0x2015)
            units.add(
                Piece(
                    kind = PieceKind.GLYPH, text = text, original = text, advance = if (isFullWidth(v)) 1.0 else measure(text),
                    noStart = v in noStartScalars, noEnd = v in noEndScalars, glued = continuesRun, start = start
                )
            )
            return start + 1
        }
        var end = start
        while (end < s.size && !isSpace(s[end]) && s[end] >= 0x20) {
            val c = s[end]
            if (wide(c)) {
                // A curly apostrophe between two letters stays in the word.
                val apostrophe = (c == 0x2019 || c == 0x2018) && end > start && isLatinLetter(s[end - 1]) &&
                    end + 1 < s.size && isLatinLetter(s[end + 1])
                if (!apostrophe) break
            }
            end += 1
        }
        val word = s.copyOfRange(start, end)
        val text = string(word)
        units.add(
            Piece(
                kind = PieceKind.WORD, text = text, original = text, advance = measure(text),
                noStart = word[0] in noStartScalars, noEnd = word[word.size - 1] in noEndScalars, start = start
            )
        )
        return end
    }

    // Breaking lines

    /** Whether a line may break before `units[b]`; with [words], not inside a word. */
    private fun canBreak(units: List<Piece>, b: Int, words: Set<Int>?): Boolean {
        if (units[b].kind == PieceKind.SPACE) return true
        if (units[b - 1].kind == PieceKind.SPACE) return !units[b].noStart
        if (units[b].noStart || units[b - 1].noEnd || units[b].glued) return false
        if (words != null && letter(units[b - 1]) && letter(units[b]) && units[b].start !in words) return false
        return true
    }

    /**
     * Ends a clause: a comma, stop, ! ? ellipsis, dash or closing bracket
     * (the last character of a word counts for Latin text).
     */
    private val clauseEnds: Set<Int> = setOf(
        0xFF0C, 0x3001, 0x3002, 0xFF01, 0xFF1F, 0xFF1B, 0xFF1A, 0x2026, 0x22EF, 0x2014, 0x2015,
        0x300D, 0x300F, 0xFF09, 0x300B, 0x3009, 0x3011, 0x3015, 0x21, 0x3F, 0x2C, 0x2E, 0x3B, 0x3A
    )

    /** Commas and stops, dropped before a closing ellipsis. */
    private val pauses: Set<Int> = setOf(0xFF0C, 0x3001, 0x3002, 0xFF1B, 0xFF1A, 0x2C, 0x2E, 0x3B, 0x3A)

    private fun clauseEnd(unit: Piece): Boolean {
        val last = lastScalar(unit.original) ?: return false
        return last in clauseEnds
    }

    private fun endsWithDigit(unit: Piece): Boolean {
        val last = lastScalar(unit.original) ?: return false
        return isDigit(last)
    }

    /** A character of a word (not punctuation, not a space). */
    private fun letter(unit: Piece): Boolean =
        (unit.kind == PieceKind.GLYPH || unit.kind == PieceKind.TATE_CHU_YOKO || unit.kind == PieceKind.ROTATED) &&
            !unit.noStart && !unit.noEnd

    /**
     * Splits a word that does not fit a line on its own: the longest head
     * that fits [room] em, hyphenated between two letters.
     */
    private fun split(unit: Piece, room: Double, measure: (String) -> Double): Pair<Piece, Piece>? {
        if (unit.kind != PieceKind.WORD && unit.kind != PieceKind.ROTATED) return null
        val scalars = codePoints(unit.text)
        if (scalars.size < 2) return null
        var cut = scalars.size - 1
        while (cut >= 1) {
            val head = scalars.copyOfRange(0, cut)
            val hyphen = isLatinLetter(head[head.size - 1]) && isLatinLetter(scalars[cut])
            val text = string(if (hyphen) head + intArrayOf(0x2D) else head)
            if (measure(text) <= room + 1e-9) {
                val tail = string(scalars.copyOfRange(cut, scalars.size))
                val first = unit.copy(text = text, original = string(head), advance = measure(text))
                val second = unit.copy(
                    text = tail, original = tail, advance = measure(tail), glued = false, noStart = false,
                    start = unit.start + cut
                )
                return Pair(first, second)
            }
            cut -= 1
        }
        return null
    }

    /**
     * Lays pieces into lines [capacities] pixels long, breaking only where
     * allowed (kinsoku: no 、。」！ー… at a line start, no 「（ at a line
     * end, nothing inside …… or a long number) unless a line has no allowed
     * break at all. A line no piece fits stays empty.
     */
    private fun fill(
        input: List<Piece>,
        capacities: List<Double>,
        size: Double,
        words: Set<Int>?,
        measure: (String) -> Double
    ): Pair<List<List<Piece>>, Boolean> {
        val units = input.toMutableList()
        val lines = ArrayList<List<Piece>>()
        var index = 0
        for (capacity in capacities) {
            while (index < units.size && (units[index].kind == PieceKind.SPACE || units[index].kind == PieceKind.NEWLINE)) index += 1
            if (index >= units.size) {
                lines.add(emptyList())
                continue
            }
            var used = 0.0
            var end = index
            var forced = false
            while (end < units.size) {
                if (units[end].kind == PieceKind.NEWLINE) {
                    forced = true
                    break
                }
                val advance = units[end].advance * size
                if (used + advance <= capacity + 1e-9) {
                    used += advance
                    end += 1
                } else {
                    break
                }
            }
            if (!forced && end < units.size) {
                if (end == index) {
                    val pieces = split(units[end], capacity / size, measure)
                    if (pieces == null) {
                        lines.add(emptyList())
                        continue
                    }
                    units[end] = pieces.first
                    units.add(end + 1, pieces.second)
                    end += 1
                } else {
                    // Between words where there is one, else anywhere allowed.
                    var b = end
                    while (b > index && !canBreak(units, b, words)) b -= 1
                    if (b == index && words != null) {
                        b = end
                        while (b > index && !canBreak(units, b, null)) b -= 1
                    }
                    if (b > index) end = b
                    // A clause ending at most three pieces back reads better
                    // as the line's end.
                    var p = end
                    while (p > index + 1 && end - p <= 3) {
                        if (clauseEnd(units[p - 1]) && canBreak(units, p, null)) {
                            end = p
                            break
                        }
                        p -= 1
                    }
                }
            }
            val line = units.subList(index, end).toMutableList()
            while (line.isNotEmpty() && line.last().kind == PieceKind.SPACE) line.removeAt(line.size - 1)
            lines.add(line)
            index = end
            if (forced) index += 1
        }
        while (index < units.size && (units[index].kind == PieceKind.SPACE || units[index].kind == PieceKind.NEWLINE)) index += 1
        return Pair(lines, index >= units.size)
    }

    // Geometry

    /**
     * The frame seen along the lines: `across` runs across them (x for
     * columns, y for rows), the profile gives the room along them.
     */
    private class Geometry(request: MangaTypesetRequest) {
        val acrossStart: Double
        val acrossLength: Double
        val alongDefault: MangaTypesetRange
        val profile: List<MangaTypesetRange?> = request.profile

        /** Where the block is centred across the lines. */
        var center: Double

        /**
         * The proportions the block aims for, length along the lines over
         * extent across them: the source text's, else the inside's.
         */
        val shape: Double

        /** Where the block is centred along the lines: the source text's middle; null, the roomiest line's. */
        val alongCenter: Double?

        init {
            val frame = request.frame
            acrossStart = if (request.vertical) frame.x else frame.y
            acrossLength = max(if (request.vertical) frame.width else frame.height, 0.0)
            alongDefault = if (request.vertical) MangaTypesetRange(frame.y, frame.maxY) else MangaTypesetRange(frame.x, frame.maxX)
            val source = request.sourceBounds
            if (source != null && source.width > 0 && source.height > 0) {
                center = if (request.vertical) source.x + source.width / 2 else source.y + source.height / 2
                shape = if (request.vertical) source.height / source.width else source.width / source.height
                alongCenter = if (request.vertical) source.y + source.height / 2 else source.x + source.width / 2
            } else {
                alongCenter = null
                val count = profile.size
                if (count == 0) {
                    center = acrossStart + acrossLength / 2
                    shape = alongDefault.length / max(acrossLength, 1e-9)
                } else {
                    val step = acrossLength / count.toDouble()
                    var longest = 0.0
                    for (range in profile) {
                        if (range != null) longest = max(longest, range.length)
                    }
                    var first = -1
                    var last = -1
                    for (i in profile.indices) {
                        val range = profile[i]
                        if (range != null && longest > 0 && range.length >= 0.5 * longest) {
                            if (first < 0) first = i
                            last = i
                        }
                    }
                    if (first < 0) {
                        center = acrossStart + acrossLength / 2
                        shape = 1.0
                    } else {
                        center = acrossStart + (first.toDouble() + last.toDouble() + 1) * step / 2
                        shape = longest / max((last - first + 1).toDouble() * step, 1e-9)
                    }
                }
            }
        }

        /**
         * Other places to centre the block when nothing fits round [center]
         * (a profile broken by a gap): the middles of the runs of samples
         * with room, the widest first.
         */
        fun otherCenters(): List<Double> {
            val count = profile.size
            if (count == 0) return emptyList()
            val step = acrossLength / count.toDouble()
            val runs = ArrayList<IntArray>()
            var i = 0
            while (i < count) {
                if (profile[i] == null) {
                    i += 1
                    continue
                }
                var j = i
                while (j < count && profile[j] != null) j += 1
                runs.add(intArrayOf(i, j))
                i = j
            }
            val sorted = runs.sortedWith(compareBy<IntArray>({ -(it[1] - it[0]) }, { it[0] }))
            val out = ArrayList<Double>()
            for (run in sorted) {
                val middle = acrossStart + (run[0] + run[1]).toDouble() * step / 2
                if (abs(middle - center) > 1e-9) out.add(middle)
            }
            return out
        }

        /**
         * The room along the lines common to every sample across a to b; null
         * when that runs past the frame or meets nothing inside.
         */
        fun room(a: Double, b: Double): MangaTypesetRange? {
            if (a < acrossStart - 1e-9 || b > acrossStart + acrossLength + 1e-9) return null
            val count = profile.size
            if (count <= 0) return alongDefault
            val step = acrossLength / count.toDouble()
            if (step <= 0) return null
            val i0 = max(0, min(count - 1, floor((a - acrossStart) / step).toInt()))
            val i1 = max(0, min(count - 1, ceil((b - acrossStart) / step).toInt() - 1))
            var lower = Double.NEGATIVE_INFINITY
            var upper = Double.POSITIVE_INFINITY
            for (i in i0..max(i0, i1)) {
                val range = profile[i] ?: return null
                lower = max(lower, range.lower)
                upper = min(upper, range.upper)
            }
            return if (upper > lower) MangaTypesetRange(lower, upper) else null
        }
    }

    private class Line(
        /** Across the lines, the line's centre. */
        val center: Double,
        /** Along the line, the room left after the padding. */
        val room: MangaTypesetRange
    )

    /**
     * The [count] lines of a block at [size], centred across the inside (moved
     * in where that would run past the frame); null when one of them has less
     * than a cell of room.
     */
    private fun lines(geometry: Geometry, request: MangaTypesetRequest, size: Double, count: Int): List<Line>? {
        val gap = request.lineGap * size
        val pad = request.padding * size
        val block = count.toDouble() * size + (count - 1).toDouble() * gap
        var middle = geometry.center
        val low = geometry.acrossStart + block / 2 + pad
        val high = geometry.acrossStart + geometry.acrossLength - block / 2 - pad
        if (low <= high) middle = min(max(middle, low), high)
        val result = ArrayList<Line>()
        for (k in 0 until count) {
            val center = if (request.vertical) {
                middle + block / 2 - size / 2 - k.toDouble() * (size + gap)
            } else {
                middle - block / 2 + size / 2 + k.toDouble() * (size + gap)
            }
            val range = geometry.room(center - size / 2 - pad, center + size / 2 + pad) ?: return null
            val room = MangaTypesetRange(range.lower + pad, range.upper - pad)
            if (room.length < size - 1e-9) return null
            result.add(Line(center, room))
        }
        return result
    }

    private class Arrangement(
        val lines: List<Line>,
        val content: List<List<Piece>>,
        val cost: Double,
        /**
         * The last line holds only one or two characters while another holds
         * four or more, or a line breaks inside a word (a number and its
         * counter, or a break kinsoku forbids): a slightly smaller size
         * without that is better.
         */
        val flawed: Boolean = false
    )

    /** Costs of the line breaker, in squared cells. */
    private object Cost {
        /** Per line: this times the square of its distance, in cells, from the mean line. */
        const val UNEVEN = 0.3

        /** A break right after a comma, stop, ! ? or closing bracket (a bonus). */
        const val CLAUSE = -1.5

        /** A break between two characters of one word (`preferredBreaks`). */
        const val INSIDE_WORD = 3.0

        /** A break between two one-character words: often an unknown name. */
        const val BETWEEN_SINGLES = 1.0

        /** A break between two CJK characters when no word starts are known. */
        const val UNKNOWN_WORDS = 0.5

        /** A line starting with one character and then a stop (里， 藤……): kinsoku pulled it off its word. */
        const val DANGLING = 2.5

        /** A break kinsoku forbids (、 at a line start, inside ……), only when nothing else fits. */
        const val FORBIDDEN = 50.0

        /** The last line holds one or two characters, not after a clause. */
        const val WIDOW = 4.0

        /** Times how far the block's proportions are from the target's (1 is a match). */
        const val SHAPE = 2.0
    }

    /** The cost of breaking a line before `units[b]` (b < units.size). */
    private fun breakCost(units: List<Piece>, b: Int, words: Set<Int>?): Double {
        if (units[b].kind == PieceKind.NEWLINE) return 0.0
        if (!canBreak(units, b, null)) return Cost.FORBIDDEN
        // A space the translation put between CJK words is a phrase break.
        if (units[b].kind == PieceKind.SPACE || units[b - 1].kind == PieceKind.SPACE || clauseEnd(units[b - 1])) return Cost.CLAUSE
        if (b + 1 < units.size && letter(units[b]) && units[b + 1].kind == PieceKind.GLYPH && clauseEnd(units[b + 1])) {
            return Cost.DANGLING
        }
        if (!letter(units[b - 1]) || !letter(units[b])) return 0.0
        // A number stays with the word after it (8千人, 10袋, 2年).
        if (endsWithDigit(units[b - 1]) && !endsWithDigit(units[b])) return Cost.INSIDE_WORD
        if (words == null) return Cost.UNKNOWN_WORDS
        if (units[b].start !in words) return Cost.INSIDE_WORD
        val previousSingle = units[b - 1].start in words
        val nextSingle = b + 1 >= units.size || units[b + 1].start in words
        return if (previousSingle && nextSingle) Cost.BETWEEN_SINGLES else 0.0
    }

    /**
     * Splits words longer than [room] em into hyphenated pieces that each
     * fit it: two pieces never share a line, so the hyphens always end one.
     */
    private fun splitLong(units: List<Piece>, room: Double, measure: (String) -> Double): List<Piece> {
        val out = ArrayList<Piece>()
        for (unit in units) {
            var rest = unit
            while (rest.advance > room + 1e-9) {
                val pieces = split(rest, room, measure) ?: break
                out.add(pieces.first)
                rest = pieces.second
            }
            out.add(rest)
        }
        return out
    }

    private class Broken(val lines: List<List<Piece>>, val cost: Double, val flawed: Boolean)

    /**
     * The best breaks of [units] into exactly `capacities.size` non-empty
     * lines no longer than their capacities (dynamic programming over break
     * positions, as Knuth and Plass break paragraphs): lines of even length,
     * breaks after clauses and between words, kinsoku kept, no one- or
     * two-character last line. null when they do not fit. `flawed`: a widow
     * line, or a break costing as much as one inside a word.
     */
    private fun breakLines(units: List<Piece>, capacities: List<Double>, size: Double, words: Set<Int>?): Broken? {
        val m = units.size
        val n = capacities.size
        if (m <= 0 || n <= 0) return null
        val prefix = DoubleArray(m + 1)
        var letters = 0
        for (i in 0 until m) {
            prefix[i + 1] = prefix[i] + (if (units[i].kind == PieceKind.NEWLINE) 0.0 else units[i].advance * size)
            if (units[i].kind != PieceKind.SPACE && units[i].kind != PieceKind.NEWLINE) letters += 1
        }
        var content = 0.0
        for (unit in units) {
            if (unit.kind != PieceKind.SPACE && unit.kind != PieceKind.NEWLINE) content += unit.advance * size
        }
        val mean = content / n.toDouble()
        val newlineAt = IntArray(m + 1) { m }
        for (i in m - 1 downTo 0) newlineAt[i] = if (units[i].kind == PieceKind.NEWLINE) i else newlineAt[i + 1]
        // Where the text has nothing left but spaces and line breaks.
        val restEmpty = BooleanArray(m + 1) { true }
        for (i in m - 1 downTo 0) {
            restEmpty[i] = restEmpty[i + 1] && (units[i].kind == PieceKind.SPACE || units[i].kind == PieceKind.NEWLINE)
        }
        // cost[k][p]: the cheapest k lines after which the next line starts at p.
        val cost = Array(n + 1) { DoubleArray(m + 1) { Double.POSITIVE_INFINITY } }
        val back = Array(n + 1) { IntArray(m + 1) { -1 } }
        val endAt = Array(n + 1) { IntArray(m + 1) { -1 } }
        val widows = Array(n + 1) { BooleanArray(m + 1) }
        cost[0][0] = 0.0
        for (k in 0 until n) {
            for (a in 0..m) {
                if (cost[k][a] >= Double.POSITIVE_INFINITY) continue
                var first = a
                while (first < m && (units[first].kind == PieceKind.SPACE || units[first].kind == PieceKind.NEWLINE)) first += 1
                if (first >= m) continue
                val limit = newlineAt[first]
                var b = first + 1
                while (b <= limit) {
                    var last = b
                    while (last > first && units[last - 1].kind == PieceKind.SPACE) last -= 1
                    val length = prefix[last] - prefix[first]
                    if (length > capacities[k] + 1e-9) break
                    val next = if (b < m && units[b].kind == PieceKind.NEWLINE) b + 1 else b
                    val final = restEmpty[next]
                    // Only the last line may end the text, and it must.
                    if (final == (k == n - 1)) {
                        val d = (length - mean) / size
                        var c = cost[k][a] + Cost.UNEVEN * d * d + (if (b < m) breakCost(units, b, words) else 0.0)
                        var widow = false
                        // A short last line after a clause or a space (25岁) is fine.
                        val afterClause = a > 0 && (units[a - 1].kind == PieceKind.NEWLINE ||
                            (a < m && breakCost(units, a, words) == Cost.CLAUSE))
                        if (final && n >= 2 && !afterClause) {
                            var count = 0
                            for (i in first until last) {
                                if (units[i].kind != PieceKind.SPACE) count += 1
                            }
                            if (count <= 2 && letters - count >= 4 * (n - 1)) {
                                widow = true
                                c += Cost.WIDOW
                            }
                        }
                        if (c < cost[k + 1][next]) {
                            cost[k + 1][next] = c
                            back[k + 1][next] = a
                            endAt[k + 1][next] = b
                            widows[k + 1][next] = widow
                        }
                    }
                    b += 1
                }
            }
        }
        var position = -1
        for (p in 0..m) {
            if (!restEmpty[p] || cost[n][p] >= Double.POSITIVE_INFINITY) continue
            if (position < 0 || cost[n][p] < cost[n][position]) position = p
        }
        if (position < 0) return null
        val total = cost[n][position]
        var flawed = widows[n][position]
        val lines = ArrayList<List<Piece>>()
        var k = n
        while (k > 0) {
            val a = back[k][position]
            val b = endAt[k][position]
            var first = a
            while (first < m && (units[first].kind == PieceKind.SPACE || units[first].kind == PieceKind.NEWLINE)) first += 1
            var last = b
            while (last > first && units[last - 1].kind == PieceKind.SPACE) last -= 1
            lines.add(units.subList(first, last).toList())
            if (k < n && b < m && breakCost(units, b, words) >= Cost.INSIDE_WORD) flawed = true
            position = a
            k -= 1
        }
        lines.reverse()
        return Broken(lines, total, flawed)
    }

    /**
     * The text in [count] lines at [size], broken as well as the line
     * breaker can, scored with how far the block's proportions are from the
     * target's. null when it does not fit. Without [splitting], a word longer
     * than every line fails.
     */
    private fun arrange(
        input: List<Piece>,
        geometry: Geometry,
        request: MangaTypesetRequest,
        size: Double,
        count: Int,
        splitting: Boolean,
        measure: (String) -> Double
    ): Arrangement? {
        val lines = lines(geometry, request, size, count) ?: return null
        val capacities = lines.map { it.room.length }
        val widest = capacities.maxOrNull() ?: 0.0
        val units: List<Piece>
        if (splitting) {
            units = splitLong(input, widest / size, measure)
        } else {
            for (unit in input) {
                if (unit.advance * size > widest + 1e-9) return null
            }
            units = input
        }
        val broken = breakLines(units, capacities, size, request.preferredBreaks) ?: return null
        var along = 0.0
        for (line in broken.lines) along = max(along, length(line, size))
        val across = count.toDouble() * size + (count - 1).toDouble() * request.lineGap * size
        val ratio = (along / max(across, 1e-9)) / max(geometry.shape, 1e-9)
        val shape = max(ratio, 1 / max(ratio, 1e-9)) - 1
        return Arrangement(lines, broken.lines, broken.cost + Cost.SHAPE * shape, broken.flawed)
    }

    private fun length(line: List<Piece>, size: Double): Double {
        var total = 0.0
        for (unit in line) total += unit.advance * size
        return total
    }

    /**
     * The arrangement at [size] with the lowest cost (breaks, evenness and
     * how well its proportions match the target's); none flawed when [strict].
     */
    private fun best(
        units: List<Piece>,
        geometry: Geometry,
        request: MangaTypesetRequest,
        size: Double,
        strict: Boolean,
        splitting: Boolean,
        measure: (String) -> Double
    ): Arrangement? {
        val gap = request.lineGap * size
        val most = max(1, floor((geometry.acrossLength + gap) / (size + gap)).toInt())
        var chosen: Arrangement? = null
        for (count in 1..most) {
            val arrangement = arrange(units, geometry, request, size, count, splitting, measure) ?: continue
            if (strict && arrangement.flawed) continue
            if (chosen == null || arrangement.cost < chosen.cost - 1e-9) chosen = arrangement
        }
        return chosen
    }

    /** The largest size from [low] to [high] some arrangement fits at, found by halving (12 steps), with that arrangement. */
    private fun largestFitting(
        units: List<Piece>,
        geometry: Geometry,
        request: MangaTypesetRequest,
        low: Double,
        high: Double,
        strict: Boolean,
        splitting: Boolean,
        measure: (String) -> Double
    ): Pair<Double, Arrangement>? {
        best(units, geometry, request, high, strict, splitting, measure)?.let { return Pair(high, it) }
        var found = best(units, geometry, request, low, strict, splitting, measure) ?: return null
        var fits = low
        var fails = high
        repeat(12) {
            val middle = (fits + fails) / 2
            val arrangement = best(units, geometry, request, middle, strict, splitting, measure)
            if (arrangement != null) {
                fits = middle
                found = arrangement
            } else {
                fails = middle
            }
        }
        return Pair(fits, found)
    }

    // Layout

    /**
     * Typesets a translation into its balloon. [measure] gives a string's
     * width in em (the renderer's font); null estimates it.
     *
     * A vertical request whose columns would hold fewer than three characters
     * on average at the size chosen, or more columns than half its characters (a
     * flat box, where one character a column reads backwards across and turns
     * …… into ：：), is tried in rows as well, on the box's inside seen across
     * ([transposedProfile]), and set in rows when they take at least
     * [ROWS_AGAINST_CRAMPED_COLUMNS] of the columns' size (2.5.0 review).
     */
    fun layout(request: MangaTypesetRequest, measure: ((String) -> Double)? = null): MangaTypesetResult {
        val measuring: (String) -> Double = measure ?: { estimatedWidth(it) }
        val placed = laidOut(request, measuring)
        if (!request.vertical || !placed.second) return placed.first
        val across = request.copy(vertical = false, profile = transposedProfile(request.profile, request.frame))
        val rows = laidOut(across, measuring).first
        if (rows.glyphs.isEmpty() || rows.fontSize < ROWS_AGAINST_CRAMPED_COLUMNS * placed.first.fontSize - 1e-9 ||
            (rows.truncated && !placed.first.truncated)
        ) {
            return placed.first
        }
        return rows
    }

    /** The fewest characters a column of vertical text should hold. */
    const val FEWEST_IN_COLUMN = 3

    /**
     * How large rows must come out, against cramped columns, to replace them.
     * Cramped columns read wrongly however large they are, so rows a little
     * smaller still win: the flat box of the sample page 0009 takes rows at
     * 0.78 of its one-character columns' size.
     */
    const val ROWS_AGAINST_CRAMPED_COLUMNS = 0.75

    /**
     * [layout] in the request's own direction, and whether it is cramped: set
     * in two or more columns that hold fewer than [FEWEST_IN_COLUMN] characters
     * on average at the size chosen, or in more columns than half its characters.
     */
    private fun laidOut(request: MangaTypesetRequest, measuring: (String) -> Double): Pair<MangaTypesetResult, Boolean> {
        val source = max(request.sourceGlyphSize, 1.0)
        val largest = source * request.maximumScale
        val smallest = source * min(request.minimumScale, request.maximumScale)
        val units = pieces(request.text, request.vertical, measuring)
        if (units.isEmpty()) {
            val size = min(max(source, smallest), largest)
            return Pair(MangaTypesetResult(size, request.lineGap * size, 0, emptyList(), false, request.vertical), false)
        }
        val geometry = Geometry(request)
        val centers = listOf(geometry.center) + geometry.otherCenters()
        var size = smallest
        var arrangement: Arrangement? = null
        var truncated = false
        // Round the source text first, elsewhere in the balloon only when
        // nothing fits there; whole words first, hyphenated only when a word
        // is longer than a line even at the smallest size.
        search@ for (center in centers) {
            geometry.center = center
            for (splitting in listOf(false, true)) {
                val fitting = largestFitting(units, geometry, request, smallest, largest, false, splitting, measuring) ?: continue
                size = fitting.first
                arrangement = fitting.second
                // A line of one or two characters left over, or a word
                // broken: a size up to a fifth smaller that avoids it is better.
                if (fitting.second.flawed) {
                    val evened = largestFitting(
                        units, geometry, request, max(smallest, fitting.first * 0.8), fitting.first, true, splitting, measuring
                    )
                    if (evened != null) {
                        size = evened.first
                        arrangement = evened.second
                    }
                }
                break@search
            }
        }
        if (arrangement == null) {
            truncated = true
            for (center in centers) {
                geometry.center = center
                val cut = truncatedArrangement(units, geometry, request, smallest, measuring)
                if (cut != null) {
                    arrangement = cut.first
                    truncated = cut.second
                    break
                }
            }
        }
        val chosen = arrangement
            ?: return Pair(MangaTypesetResult(size, request.lineGap * size, 0, emptyList(), true, request.vertical), false)
        val glyphs = if (request.vertical) {
            verticalGlyphs(chosen, size, geometry.alongCenter)
        } else {
            horizontalGlyphs(chosen, size, geometry.alongCenter)
        }
        var cramped = false
        if (request.vertical && chosen.content.size >= 2) {
            val characters = units.count { it.kind != PieceKind.SPACE && it.kind != PieceKind.NEWLINE }
            // What the columns hold on average, in whole characters.
            var holds = 0
            for (line in chosen.lines) holds += floor(line.room.length / size + 1e-9).toInt()
            val columns = chosen.content.size
            cramped = holds < FEWEST_IN_COLUMN * columns || columns * 2 > characters
        }
        return Pair(
            MangaTypesetResult(size, request.lineGap * size, chosen.content.size, glyphs, truncated, request.vertical),
            cramped
        )
    }

    /**
     * A vertical request's profile (the inside's top and bottom across x) seen
     * across the rows: as many samples down the frame, each the longest run of
     * columns whose inside holds the sample's middle line. Empty for an empty
     * profile (the frame is a rectangle). Swift `transposedProfile(_:frame:)`.
     */
    fun transposedProfile(profile: List<MangaTypesetRange?>, frame: MangaTypesetRect): List<MangaTypesetRange?> {
        val count = profile.size
        if (count <= 0 || frame.width <= 0 || frame.height <= 0) return emptyList()
        val across = frame.width / count.toDouble()
        val down = frame.height / count.toDouble()
        val out = ArrayList<MangaTypesetRange?>(count)
        for (j in 0 until count) {
            val middle = frame.y + (j.toDouble() + 0.5) * down
            var best = 0
            var bestStart = 0
            var run = 0
            for (i in 0..count) {
                val range = if (i < count) profile[i] else null
                val inside = range != null && range.lower <= middle && middle < range.upper
                if (inside) {
                    run += 1
                } else {
                    if (run > best) {
                        best = run
                        bestStart = i - run
                    }
                    run = 0
                }
            }
            out.add(
                if (best == 0) null
                else MangaTypesetRange(frame.x + bestStart.toDouble() * across, frame.x + (bestStart + best).toDouble() * across)
            )
        }
        return out
    }

    /**
     * What fits at the smallest size, in the block with the most room, the
     * last line ending in an ellipsis when something was left out.
     */
    private fun truncatedArrangement(
        units: List<Piece>,
        geometry: Geometry,
        request: MangaTypesetRequest,
        size: Double,
        measure: (String) -> Double
    ): Pair<Arrangement, Boolean>? {
        val gap = request.lineGap * size
        val most = max(1, floor((geometry.acrossLength + gap) / (size + gap)).toInt())
        var chosen: List<Line>? = null
        var chosenRoom = 0.0
        for (count in 1..most) {
            val lines = lines(geometry, request, size, count) ?: continue
            var room = 0.0
            for (line in lines) room += line.room.length
            if (chosen == null || room > chosenRoom + 1e-9) {
                chosen = lines
                chosenRoom = room
            }
        }
        val lines = chosen ?: return null
        val capacities = lines.map { it.room.length }
        val filled = fill(units, capacities, size, request.preferredBreaks, measure)
        val lastFilled = filled.first.indexOfLast { it.isNotEmpty() }
        if (lastFilled < 0) return null
        val content = filled.first.subList(0, lastFilled + 1).toMutableList()
        if (filled.second) {
            return Pair(Arrangement(lines.subList(0, lastFilled + 1), content, 0.0), false)
        }
        val ellipsis = if (request.vertical) {
            Piece(
                kind = PieceKind.GLYPH, text = "\uFE19", original = "\u2026", fallback = MangaTypesetGlyph.Fallback.ROTATE,
                advance = 1.0, noStart = true, start = -1
            )
        } else {
            Piece(kind = PieceKind.GLYPH, text = "\u2026", original = "\u2026", advance = measure("\u2026"), noStart = true, start = -1)
        }
        val last = content[lastFilled].toMutableList()
        while (last.isNotEmpty() && length(last, size) + ellipsis.advance * size > capacities[lastFilled] + 1e-9) {
            last.removeAt(last.size - 1)
            while (last.isNotEmpty() && last.last().kind == PieceKind.SPACE) last.removeAt(last.size - 1)
        }
        // No comma or stop right before the ellipsis (off the end of a word).
        while (last.isNotEmpty()) {
            val tail = last.last()
            if (tail.kind == PieceKind.SPACE) {
                last.removeAt(last.size - 1)
                continue
            }
            val end = lastScalar(tail.original)
            if (end == null || end !in pauses) break
            if (tail.kind == PieceKind.WORD) {
                var scalars = codePoints(tail.text)
                while (scalars.isNotEmpty() && scalars[scalars.size - 1] in pauses) scalars = scalars.copyOf(scalars.size - 1)
                if (scalars.isEmpty()) {
                    last.removeAt(last.size - 1)
                    continue
                }
                val text = string(scalars)
                last[last.size - 1] = tail.copy(text = text, original = text, advance = measure(text))
                break
            }
            last.removeAt(last.size - 1)
        }
        last.add(ellipsis)
        content[lastFilled] = last
        return Pair(Arrangement(lines.subList(0, lastFilled + 1), content, 0.0), true)
    }

    /**
     * Columns right to left. Their tops line up, the block centred on
     * [middle] (the source text's) or the roomiest column; a column the
     * balloon's curve leaves no room for at that top moves down (or up)
     * just enough.
     */
    private fun verticalGlyphs(arrangement: Arrangement, size: Double, middle: Double?): List<MangaTypesetGlyph> {
        val lines = arrangement.lines
        val lengths = arrangement.content.map { length(it, size) }
        var roomiest = 0
        for (k in 1 until max(lines.size, 1)) {
            if (lines[k].room.length > lines[roomiest].room.length + 1e-9) roomiest = k
        }
        val block = lengths.maxOrNull() ?: 0.0
        var top = (middle ?: ((lines[roomiest].room.lower + lines[roomiest].room.upper) / 2)) - block / 2
        var lowest = Double.NEGATIVE_INFINITY
        var highest = Double.POSITIVE_INFINITY
        for (k in lines.indices) {
            lowest = max(lowest, lines[k].room.lower)
            highest = min(highest, lines[k].room.upper - lengths[k])
        }
        if (lowest <= highest) top = min(max(top, lowest), highest)
        val glyphs = ArrayList<MangaTypesetGlyph>()
        for (k in arrangement.content.indices) {
            val line = arrangement.content[k]
            var cursor = min(max(top, lines[k].room.lower), lines[k].room.upper - lengths[k])
            for (unit in line) {
                val extent = unit.advance * size
                val kind = when (unit.kind) {
                    PieceKind.SPACE, PieceKind.NEWLINE -> null
                    PieceKind.TATE_CHU_YOKO -> MangaTypesetGlyph.Kind.TATE_CHU_YOKO
                    PieceKind.ROTATED, PieceKind.WORD -> MangaTypesetGlyph.Kind.ROTATED
                    PieceKind.GLYPH -> MangaTypesetGlyph.Kind.UPRIGHT
                }
                if (kind != null) {
                    glyphs.add(
                        MangaTypesetGlyph(
                            text = unit.text, original = unit.original, x = lines[k].center, y = cursor + extent / 2,
                            kind = kind, fallback = unit.fallback, extent = extent, room = extent
                        )
                    )
                }
                // Swift advances in a `defer`, spaces included.
                cursor += extent
            }
        }
        return glyphs
    }

    /** Rows top to bottom, each centred on [middle] (the source text's) as far as its room allows, else in its room. */
    private fun horizontalGlyphs(arrangement: Arrangement, size: Double, middle: Double?): List<MangaTypesetGlyph> {
        val glyphs = ArrayList<MangaTypesetGlyph>()
        for (k in arrangement.content.indices) {
            val line = arrangement.content[k]
            val text = StringBuilder()
            val original = StringBuilder()
            for (unit in line) {
                text.append(unit.text)
                original.append(unit.original)
            }
            val room = arrangement.lines[k].room
            val extent = length(line, size)
            var x = (room.lower + room.upper) / 2
            if (middle != null) x = max(room.lower + extent / 2, min(room.upper - extent / 2, middle))
            glyphs.add(
                MangaTypesetGlyph(
                    text = text.toString(), original = original.toString(), x = x, y = arrangement.lines[k].center,
                    kind = MangaTypesetGlyph.Kind.LINE, fallback = MangaTypesetGlyph.Fallback.NONE, extent = extent,
                    room = room.length
                )
            )
        }
        return glyphs
    }

    // Profiles

    /**
     * The inside of [mask] (1 inside, [width] x [height], laid at [originX],
     * [originY]) as a typesetting profile: [count] samples across the
     * columns (along x) for vertical text, across the rows (along y) for
     * horizontal, each the longest run of inside pixels through the sample's
     * middle line of pixels. The matching frame is the mask's rectangle.
     */
    fun profile(
        mask: ByteArray,
        width: Int,
        height: Int,
        vertical: Boolean,
        count: Int,
        originX: Double = 0.0,
        originY: Double = 0.0
    ): List<MangaTypesetRange?> {
        if (count <= 0 || width <= 0 || height <= 0 || mask.size != width * height) return emptyList()
        val out = ArrayList<MangaTypesetRange?>()
        val across = if (vertical) width else height
        val along = if (vertical) height else width
        for (i in 0 until count) {
            val line = ((2 * i + 1) * across) / (2 * count)
            var best = 0
            var bestStart = 0
            var run = 0
            for (j in 0..along) {
                val inside = j < along && mask[if (vertical) j * width + line else line * width + j].toInt() == 1
                if (inside) {
                    run += 1
                } else {
                    if (run > best) {
                        best = run
                        bestStart = j - run
                    }
                    run = 0
                }
            }
            if (best == 0) {
                out.add(null)
            } else {
                val origin = if (vertical) originY else originX
                out.add(MangaTypesetRange(origin + bestStart.toDouble(), origin + (bestStart + best).toDouble()))
            }
        }
        return out
    }
}

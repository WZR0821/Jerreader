import Foundation

// 漫画整页翻译的排字部分（2.5.0）：按气泡内部的实际形状，把译文逐字排进原文的位置。
// 只做几何，不依赖 CoreText：字宽按全角 1em、半角拉丁和数字 0.5em 估（界面可传入真实
// 量宽），画字交给界面。主机测试 `manga-page-render` 和安卓的 `MangaPageTypesetter.kt`
// 用同一份 `shared/parity/manga_typeset.json` 核对，改规则先改用例。
//
// 方向跟随原文：竖排气泡排竖排，横排旁白排横排。竖排的列从右往左；列与列顶端对齐，整块
// 在气泡里居中——样张里日文原稿的竖排对白就是这样排的（天揃え），只有气泡的弧线让某一列在
// 公共顶端放不下时，才把那一列单独往下挪。横排每行在本行可用宽度里居中。

/// A rectangle in pixels, origin top-left.
struct MangaTypesetRect: Equatable, Sendable {
    var x: Double
    var y: Double
    var width: Double
    var height: Double

    var maxX: Double { x + width }
    var maxY: Double { y + height }
}

/// A stretch along one axis, in pixels: lower ..< upper.
struct MangaTypesetRange: Equatable, Sendable {
    var lower: Double
    var upper: Double

    var length: Double { upper - lower }
}

/// What to typeset and where.
struct MangaTypesetRequest: Equatable, Sendable {
    /// The translation. A line break forces a new column (row).
    var text: String
    /// Columns right to left (the source was vertical), else rows top to bottom.
    var vertical: Bool
    /// The area the text may use: the balloon's inside, or for a box with no
    /// profile the rectangle itself.
    var frame: MangaTypesetRect
    /// The inside across the frame, in equal steps: for vertical text sample
    /// i covers x in frame.x + [i, i + 1) * frame.width / count and gives the
    /// inside's [top, bottom] there; for horizontal text the same along y,
    /// giving [left, right]. nil where nothing is inside. Empty: the frame is
    /// a rectangle. `MangaPageTypesetter.profile` reads one off a mask.
    var profile: [MangaTypesetRange?] = []
    /// The source text's size in pixels (one em of the original lettering).
    var sourceGlyphSize: Double
    /// Kept clear of the outline at both ends of every line and beside the
    /// outer lines, in em.
    var padding: Double = 0.3
    /// Between neighbouring columns (rows), in em.
    var lineGap: Double = 0.2
    var maximumScale: Double = 1.1
    var minimumScale: Double = 0.55
    /// Where lines break best, in Unicode scalars of `text` (i: a break
    /// before scalar i): the word starts the platform's tokenizer finds
    /// (`NLTokenizer`, ICU `BreakIterator`). Two characters with no boundary
    /// between them are split only when a line has nowhere else to break.
    /// nil: anywhere between CJK characters.
    var preferredBreaks: Set<Int>? = nil
    /// The source text's glyph box, furigana left out, pixels: the block
    /// takes its proportions (the original's column length) and is centred
    /// on it. nil: on the inside.
    var sourceBounds: MangaTypesetRect? = nil
}

/// One thing to draw.
struct MangaTypesetGlyph: Equatable, Sendable {
    enum Kind: String, Sendable {
        /// One character upright in its cell (vertical text).
        case upright
        /// A few half-width characters set side by side in one cell (縦中横).
        case tateChuYoko
        /// Turned 90° clockwise round its centre: a Latin word, ー, 〜.
        case rotated
        /// A whole row of horizontal text, drawn as one run centred on (x, y).
        case line
    }

    /// What to do when the font has no glyph for `text` (a vertical
    /// presentation form, U+FE10 ...); the renderer checks
    /// (`CTFontGetGlyphsForCharacters`, `Paint.hasGlyph`).
    enum Fallback: String, Sendable {
        /// `text` is `original`: nothing to fall back from.
        case none
        /// Draw `original` upright instead (！ ？).
        case upright
        /// Draw `original` turned 90° clockwise (brackets, dashes, ellipses, ：；).
        case rotate
        /// Draw `original` upright, moved half an em right and half an em up,
        /// where a vertical comma or full stop sits (，、。).
        case shiftUpRight
    }

    /// What to draw: a vertical form where there is one.
    var text: String
    /// The characters of the translation it stands for.
    var original: String
    /// The centre of its cell (row), pixels.
    var x: Double
    var y: Double
    var kind: Kind
    var fallback: Fallback
    /// Along the line, pixels: one cell, a rotated word's estimated length,
    /// a row's estimated width. The cell is `fontSize` across the line.
    var extent: Double
    /// The most it may take along the line: a renderer whose measured word
    /// or row comes out longer squeezes it to this.
    var room: Double
}

struct MangaTypesetResult: Equatable, Sendable {
    var fontSize: Double
    /// Between neighbouring columns (rows), pixels.
    var lineGap: Double
    var lineCount: Int
    var glyphs: [MangaTypesetGlyph]
    /// The text did not fit even at the smallest size; it ends in an ellipsis.
    var truncated: Bool
    /// Set in columns. A vertical request comes back in rows when columns
    /// would hold fewer than three characters each (2.5.0 review).
    var vertical: Bool = false
}

enum MangaPageTypesetter {
    // MARK: - Units

    private enum UnitKind: Equatable { case glyph, tateChuYoko, rotated, word, space, newline }

    /// One unbreakable piece: a cell of vertical text, a word of horizontal text.
    private struct Unit {
        var kind: UnitKind
        var text: String
        var original: String
        var fallback: MangaTypesetGlyph.Fallback = .none
        /// Along the line, in em.
        var advance: Double
        /// May not begin a line (、。」！ー…).
        var noStart = false
        /// May not end a line (「（).
        var noEnd = false
        /// No break between this unit and the one before (inside …… or a long number).
        var glued = false
        /// Where it starts in the text, in Unicode scalars (`preferredBreaks`).
        var start = 0
    }

    // MARK: Character classes

    /// Vertical presentation forms and what to draw without them.
    private static let verticalForms: [UInt32: (UInt32, MangaTypesetGlyph.Fallback)] = [
        0xFF0C: (0xFE10, .shiftUpRight), 0x3001: (0xFE11, .shiftUpRight), 0x3002: (0xFE12, .shiftUpRight),
        0xFF1A: (0xFE13, .rotate), 0xFF1B: (0xFE14, .rotate), 0xFF01: (0xFE15, .upright), 0xFF1F: (0xFE16, .upright),
        0x3016: (0xFE17, .rotate), 0x3017: (0xFE18, .rotate), 0x2026: (0xFE19, .rotate), 0x22EF: (0xFE19, .rotate),
        0x2025: (0xFE30, .rotate), 0x2014: (0xFE31, .rotate), 0x2015: (0xFE31, .rotate), 0x2500: (0xFE31, .rotate),
        0x2013: (0xFE32, .rotate),
        0xFF08: (0xFE35, .rotate), 0xFF09: (0xFE36, .rotate), 0xFF5B: (0xFE37, .rotate), 0xFF5D: (0xFE38, .rotate),
        0x3014: (0xFE39, .rotate), 0x3015: (0xFE3A, .rotate), 0x3010: (0xFE3B, .rotate), 0x3011: (0xFE3C, .rotate),
        0x300A: (0xFE3D, .rotate), 0x300B: (0xFE3E, .rotate), 0x3008: (0xFE3F, .rotate), 0x3009: (0xFE40, .rotate),
        0x300C: (0xFE41, .rotate), 0x300D: (0xFE42, .rotate), 0x300E: (0xFE43, .rotate), 0x300F: (0xFE44, .rotate),
        0xFF3B: (0xFE47, .rotate), 0xFF3D: (0xFE48, .rotate),
    ]

    /// Set turned in vertical text, having no vertical form: the long vowel
    /// mark, wave dashes, lone hyphens.
    private static let turned: Set<UInt32> = [0x30FC, 0x301C, 0xFF5E, 0x007E, 0x002D, 0x2010, 0x2212, 0xFF0D]

    /// May not begin a line: closing brackets, stops, ellipses, small kana.
    private static let noStartScalars: Set<UInt32> = {
        var set: Set<UInt32> = [
            0xFF09, 0x3015, 0x3011, 0x300B, 0x3009, 0x300D, 0x300F, 0xFF5D, 0x3017, 0xFF3D, 0x201D, 0x2019, 0x29, 0x5D, 0x7D,
            0xFF0C, 0x3001, 0x3002, 0xFF0E, 0xFF1A, 0xFF1B, 0xFF01, 0xFF1F, 0x2C, 0x2E, 0x3A, 0x3B, 0x21, 0x3F,
            0x2026, 0x2025, 0x22EF, 0x30FB, 0x30FC, 0x301C, 0xFF5E, 0x7E, 0x3005, 0x309D, 0x309E, 0x30FD, 0x30FE,
            0x3041, 0x3043, 0x3045, 0x3047, 0x3049, 0x3063, 0x3083, 0x3085, 0x3087, 0x308E, 0x3095, 0x3096,
            0x30A1, 0x30A3, 0x30A5, 0x30A7, 0x30A9, 0x30C3, 0x30E3, 0x30E5, 0x30E7, 0x30EE, 0x30F5, 0x30F6,
            0x25, 0xFF05, 0x2030, 0x2103, 0xB0,
            0xFE10, 0xFE11, 0xFE12, 0xFE13, 0xFE14, 0xFE15, 0xFE16, 0xFE18, 0xFE19, 0xFE30,
            0xFE36, 0xFE38, 0xFE3A, 0xFE3C, 0xFE3E, 0xFE40, 0xFE42, 0xFE44, 0xFE48,
        ]
        for v in UInt32(0x31F0) ... 0x31FF { set.insert(v) }
        return set
    }()

    /// May not end a line: opening brackets.
    private static let noEndScalars: Set<UInt32> = [
        0xFF08, 0x3014, 0x3010, 0x300A, 0x3008, 0x300C, 0x300E, 0xFF5B, 0x3016, 0xFF3B, 0x201C, 0x2018, 0x28, 0x5B, 0x7B,
        0xFE35, 0xFE37, 0xFE39, 0xFE3B, 0xFE3D, 0xFE3F, 0xFE41, 0xFE43, 0xFE47, 0xFE17,
    ]

    private static func isSpace(_ v: UInt32) -> Bool { v == 0x20 || v == 0x09 || v == 0xA0 || v == 0x3000 }

    private static func isDigit(_ v: UInt32) -> Bool { (v >= 0x30 && v <= 0x39) || (v >= 0xFF10 && v <= 0xFF19) }

    private static func isBang(_ v: UInt32) -> Bool { v == 0x21 || v == 0x3F || v == 0xFF01 || v == 0xFF1F }

    /// A Latin letter: ASCII, Latin-1 and Latin Extended (not × ÷).
    private static func isLatinLetter(_ v: UInt32) -> Bool {
        (v >= 0x41 && v <= 0x5A) || (v >= 0x61 && v <= 0x7A) || (v >= 0xC0 && v <= 0x24F && v != 0xD7 && v != 0xF7)
    }

    /// Drawn one em wide by CJK fonts.
    static func isFullWidth(_ v: UInt32) -> Bool {
        (v >= 0x1100 && v <= 0x115F) || (v >= 0x2E80 && v <= 0xA4CF) || (v >= 0xAC00 && v <= 0xD7A3)
            || (v >= 0xF900 && v <= 0xFAFF) || (v >= 0xFE10 && v <= 0xFE19) || (v >= 0xFE30 && v <= 0xFE4F)
            || (v >= 0xFF00 && v <= 0xFF60) || (v >= 0xFFE0 && v <= 0xFFE6) || (v >= 0x1F000 && v <= 0x1FAFF)
            || (v >= 0x20000 && v <= 0x3FFFF)
    }

    /// The estimate used when the renderer measures nothing: full-width one
    /// em, half-width Latin, digits and punctuation half an em, a space 0.3.
    static func estimatedAdvance(_ v: UInt32) -> Double {
        if v == 0x20 || v == 0x09 || v == 0xA0 { return 0.3 }
        if isFullWidth(v) { return 1 }
        if v >= 0x2000 && v <= 0x206F { return widePunctuation.contains(v) ? 1 : 0.5 }
        if v >= 0x2100 && v <= 0x2BFF { return 1 }
        return 0.5
    }

    /// General punctuation CJK fonts draw one em wide.
    private static let widePunctuation: Set<UInt32> = [0x2014, 0x2015, 0x2025, 0x2026, 0x2018, 0x2019, 0x201C, 0x201D, 0x203B]

    static func estimatedWidth(_ text: String) -> Double {
        text.unicodeScalars.reduce(0) { $0 + estimatedAdvance($1.value) }
    }

    private static func string(_ scalars: [UInt32]) -> String {
        var out = String.UnicodeScalarView()
        for v in scalars {
            if let scalar = Unicode.Scalar(v) { out.append(scalar) }
        }
        return String(out)
    }

    private static func halfWidth(_ v: UInt32) -> UInt32 {
        if v >= 0xFF01 && v <= 0xFF5E { return v - 0xFEE0 }
        return v
    }

    private static func fullWidth(_ v: UInt32) -> UInt32 {
        if v >= 0x21 && v <= 0x7E { return v + 0xFEE0 }
        return v
    }

    /// Quotes and ASCII punctuation in their vertical CJK forms: “” ‘’ and
    /// ASCII quotes become 「」『』 (an apostrophe inside a word stays),
    /// ( ) [ ] , : ; become full width.
    private static func verticalNormalized(_ input: [UInt32]) -> [UInt32] {
        var out: [UInt32] = []
        out.reserveCapacity(input.count)
        var doubleOpen = false, singleOpen = false
        for (index, v) in input.enumerated() {
            let before = index > 0 ? input[index - 1] : 0
            let after = index + 1 < input.count ? input[index + 1] : 0
            let apostrophe = isLatinLetter(before) && isLatinLetter(after)
            switch v {
            case 0x201C: out.append(0x300C)
            case 0x201D: out.append(0x300D)
            case 0x2018: out.append(0x300E)
            case 0x2019: out.append(apostrophe ? v : 0x300F)
            case 0x22:
                out.append(doubleOpen ? 0x300D : 0x300C)
                doubleOpen.toggle()
            case 0x27:
                if apostrophe {
                    out.append(v)
                } else {
                    out.append(singleOpen ? 0x300F : 0x300E)
                    singleOpen.toggle()
                }
            case 0x28: out.append(0xFF08)
            case 0x29: out.append(0xFF09)
            case 0x5B: out.append(0xFF3B)
            case 0x5D: out.append(0xFF3D)
            case 0x7B: out.append(0xFF5B)
            case 0x7D: out.append(0xFF5D)
            case 0x2C: out.append(0xFF0C)
            case 0x3A: out.append(0xFF1A)
            case 0x3B: out.append(0xFF1B)
            default: out.append(v)
            }
        }
        return out
    }

    private static func units(_ text: String, vertical: Bool, measure: (String) -> Double) -> [Unit] {
        var scalars = text.unicodeScalars.map(\.value)
        if vertical { scalars = verticalNormalized(scalars) }
        var units: [Unit] = []
        var i = 0
        func appendSpace(_ v: UInt32, at: Int) {
            if let last = units.last, last.kind == .space || last.kind == .newline { return }
            if units.isEmpty { return }
            let advance = v == 0x3000 ? 1 : measure(" ")
            units.append(Unit(kind: .space, text: v == 0x3000 ? "\u{3000}" : " ", original: string([v]), advance: advance, start: at))
        }
        while i < scalars.count {
            let v = scalars[i]
            if v == 0x0A {
                if let last = units.last, last.kind == .space { units.removeLast() }
                if !units.isEmpty, units.last?.kind != .newline {
                    units.append(Unit(kind: .newline, text: "\n", original: "\n", advance: 0, start: i))
                }
                i += 1
                continue
            }
            if v == 0x0D || v < 0x20 && v != 0x09 {
                i += 1
                continue
            }
            if isSpace(v) {
                appendSpace(v, at: i)
                i += 1
                continue
            }
            if vertical {
                i = verticalUnit(scalars, at: i, into: &units, measure: measure)
            } else {
                i = horizontalUnit(scalars, at: i, into: &units, measure: measure)
            }
        }
        while let last = units.last, last.kind == .space || last.kind == .newline { units.removeLast() }
        return units
    }

    /// Reads the unit (or units) starting at `start` of vertical text; returns the next index.
    private static func verticalUnit(_ s: [UInt32], at start: Int, into units: inout [Unit], measure: (String) -> Double) -> Int {
        let v = s[start]
        // Numbers: one or two digits set across one cell, longer ones a digit a cell.
        if isDigit(v) {
            var end = start
            while end < s.count && isDigit(s[end]) { end += 1 }
            let digits = Array(s[start ..< end])
            if digits.count <= 2 {
                units.append(Unit(kind: .tateChuYoko, text: string(digits.map(halfWidth)), original: string(digits), advance: 1, start: start))
            } else {
                for (offset, d) in digits.enumerated() {
                    units.append(Unit(kind: .glyph, text: string([fullWidth(halfWidth(d))]), original: string([d]),
                                      advance: 1, glued: offset > 0, start: start + offset))
                }
            }
            return end
        }
        // ！ and ？: pairs across one cell (!? !! ?!), a lone one upright.
        if isBang(v) {
            var end = start
            while end < s.count && isBang(s[end]) { end += 1 }
            var k = start
            while k < end {
                if end - k >= 2 {
                    let pair = Array(s[k ..< k + 2])
                    units.append(Unit(kind: .tateChuYoko, text: string(pair.map(halfWidth)), original: string(pair),
                                      advance: 1, noStart: true, glued: k > start, start: k))
                    k += 2
                } else {
                    let full = fullWidth(halfWidth(s[k]))
                    let form = verticalForms[full]!
                    units.append(Unit(kind: .glyph, text: string([form.0]), original: string([full]), fallback: form.1,
                                      advance: 1, noStart: true, glued: k > start, start: k))
                    k += 1
                }
            }
            return end
        }
        // Latin words: turned, or across one cell when one or two capitals (OK, AI).
        if isLatinLetter(v) {
            var end = start + 1
            while end < s.count {
                if isLatinLetter(s[end]) || isDigit(s[end]) && s[end] < 0x80 {
                    end += 1
                } else if (s[end] == 0x27 || s[end] == 0x2019 || s[end] == 0x2D || s[end] == 0x2E)
                    && end + 1 < s.count && isLatinLetter(s[end + 1])
                {
                    end += 2
                } else {
                    break
                }
            }
            let word = Array(s[start ..< end])
            let capitals = word.allSatisfy { $0 >= 0x41 && $0 <= 0x5A }
            if capitals && word.count <= 2 {
                units.append(Unit(kind: .tateChuYoko, text: string(word), original: string(word), advance: 1, start: start))
            } else {
                let text = string(word)
                units.append(Unit(kind: .rotated, text: text, original: text, advance: measure(text), start: start))
            }
            return end
        }
        // Dots: ... (and longer) is an ellipsis, a cell per three dots.
        if v == 0x2E {
            var end = start
            while end < s.count && s[end] == 0x2E { end += 1 }
            let count = end - start
            if count >= 2 {
                for k in 0 ..< max(1, count / 3) {
                    units.append(Unit(kind: .glyph, text: "\u{FE19}", original: "\u{2026}", fallback: .rotate, advance: 1,
                                      noStart: true, glued: k > 0, start: start + 3 * k))
                }
            } else {
                let between = start > 0 && isDigit(s[start - 1]) && end < s.count && isDigit(s[end])
                if between {
                    units.append(Unit(kind: .glyph, text: "\u{FF0E}", original: ".", advance: 1, noStart: true, glued: true, start: start))
                } else {
                    units.append(Unit(kind: .glyph, text: "\u{FE12}", original: "\u{3002}", fallback: .shiftUpRight,
                                      advance: 1, noStart: true, start: start))
                }
            }
            return end
        }
        // Two or more ASCII hyphens are a dash.
        if v == 0x2D, start + 1 < s.count, s[start + 1] == 0x2D {
            var end = start
            while end < s.count && s[end] == 0x2D { end += 1 }
            for k in 0 ..< max(1, (end - start) / 2) {
                units.append(Unit(kind: .glyph, text: "\u{FE31}", original: "\u{2014}", fallback: .rotate, advance: 1,
                                  glued: k > 0, start: start + 2 * k))
            }
            return end
        }
        let original = string([v])
        let previous = units.last
        // A run of the same ellipsis or dash stays together.
        let continuesRun = previous.map { $0.original == original && (v == 0x2026 || v == 0x22EF || v == 0x2014 || v == 0x2015 || v == 0x2500) } ?? false
        let noStart = noStartScalars.contains(v)
        let noEnd = noEndScalars.contains(v)
        if let form = verticalForms[v] {
            units.append(Unit(kind: .glyph, text: string([form.0]), original: original, fallback: form.1, advance: 1,
                              noStart: noStart, noEnd: noEnd, glued: continuesRun, start: start))
        } else if turned.contains(v) {
            units.append(Unit(kind: .rotated, text: original, original: original, advance: 1, noStart: noStart, noEnd: noEnd, start: start))
        } else {
            let half = !isFullWidth(v) && v < 0x2000
            units.append(Unit(kind: .glyph, text: half ? string([fullWidth(v)]) : original, original: original,
                              advance: 1, noStart: noStart, noEnd: noEnd, start: start))
        }
        return start + 1
    }

    /// Reads the unit starting at `start` of horizontal text: one full-width
    /// character, or a run of half-width ones (a word with its punctuation).
    private static func horizontalUnit(_ s: [UInt32], at start: Int, into units: inout [Unit], measure: (String) -> Double) -> Int {
        let v = s[start]
        func wide(_ c: UInt32) -> Bool { isFullWidth(c) || (c >= 0x2000 && c <= 0x206F) || c >= 0x2100 }
        if wide(v) {
            let text = string([v])
            let previous = units.last
            let continuesRun = previous.map { $0.original == text && (v == 0x2026 || v == 0x2014 || v == 0x2015) } ?? false
            units.append(Unit(kind: .glyph, text: text, original: text, advance: isFullWidth(v) ? 1 : measure(text),
                              noStart: noStartScalars.contains(v), noEnd: noEndScalars.contains(v), glued: continuesRun, start: start))
            return start + 1
        }
        var end = start
        while end < s.count, !isSpace(s[end]), s[end] >= 0x20 {
            let c = s[end]
            if wide(c) {
                // A curly apostrophe between two letters stays in the word.
                let apostrophe = (c == 0x2019 || c == 0x2018) && end > start && isLatinLetter(s[end - 1])
                    && end + 1 < s.count && isLatinLetter(s[end + 1])
                if !apostrophe { break }
            }
            end += 1
        }
        let word = Array(s[start ..< end])
        let text = string(word)
        units.append(Unit(kind: .word, text: text, original: text, advance: measure(text),
                          noStart: noStartScalars.contains(word[0]), noEnd: noEndScalars.contains(word[word.count - 1]), start: start))
        return end
    }

    // MARK: - Breaking lines

    /// Whether a line may break before `units[b]`; with `words`, not inside a word.
    private static func canBreak(_ units: [Unit], _ b: Int, _ words: Set<Int>?) -> Bool {
        if units[b].kind == .space { return true }
        if units[b - 1].kind == .space { return !units[b].noStart }
        if units[b].noStart || units[b - 1].noEnd || units[b].glued { return false }
        if let words, letter(units[b - 1]), letter(units[b]), !words.contains(units[b].start) { return false }
        return true
    }

    /// Ends a clause: a comma, stop, ! ? ellipsis, dash or closing bracket
    /// (the last character of a word counts for Latin text).
    private static let clauseEnds: Set<UInt32> = [
        0xFF0C, 0x3001, 0x3002, 0xFF01, 0xFF1F, 0xFF1B, 0xFF1A, 0x2026, 0x22EF, 0x2014, 0x2015,
        0x300D, 0x300F, 0xFF09, 0x300B, 0x3009, 0x3011, 0x3015, 0x21, 0x3F, 0x2C, 0x2E, 0x3B, 0x3A,
    ]

    /// Commas and stops, dropped before a closing ellipsis.
    private static let pauses: Set<UInt32> = [0xFF0C, 0x3001, 0x3002, 0xFF1B, 0xFF1A, 0x2C, 0x2E, 0x3B, 0x3A]

    private static func clauseEnd(_ unit: Unit) -> Bool {
        guard let last = unit.original.unicodeScalars.last else { return false }
        return clauseEnds.contains(last.value)
    }

    private static func endsWithDigit(_ unit: Unit) -> Bool {
        guard let last = unit.original.unicodeScalars.last else { return false }
        return isDigit(last.value)
    }

    /// A character of a word (not punctuation, not a space).
    private static func letter(_ unit: Unit) -> Bool {
        (unit.kind == .glyph || unit.kind == .tateChuYoko || unit.kind == .rotated) && !unit.noStart && !unit.noEnd
    }

    /// Splits a word that does not fit a line on its own: the longest head
    /// that fits `room` em, hyphenated between two letters.
    private static func split(_ unit: Unit, room: Double, measure: (String) -> Double) -> (Unit, Unit)? {
        guard unit.kind == .word || unit.kind == .rotated else { return nil }
        let scalars = unit.text.unicodeScalars.map(\.value)
        guard scalars.count >= 2 else { return nil }
        var cut = scalars.count - 1
        while cut >= 1 {
            let head = Array(scalars[0 ..< cut])
            let hyphen = isLatinLetter(head[head.count - 1]) && isLatinLetter(scalars[cut])
            let text = string(head + (hyphen ? [0x2D] : []))
            if measure(text) <= room + 1e-9 {
                let tail = string(Array(scalars[cut...]))
                var first = unit
                first.text = text
                first.original = string(head)
                first.advance = measure(text)
                var second = unit
                second.text = tail
                second.original = tail
                second.advance = measure(tail)
                second.glued = false
                second.noStart = false
                second.start = unit.start + cut
                return (first, second)
            }
            cut -= 1
        }
        return nil
    }

    /// Lays units into lines `capacities` pixels long, breaking only where
    /// allowed (kinsoku: no 、。」！ー… at a line start, no 「（ at a line
    /// end, nothing inside …… or a long number) unless a line has no allowed
    /// break at all. A line no unit fits stays empty.
    private static func fill(_ input: [Unit], capacities: [Double], size: Double, words: Set<Int>?,
                             measure: (String) -> Double) -> (lines: [[Unit]], placedAll: Bool)
    {
        var units = input
        var lines: [[Unit]] = []
        var index = 0
        for capacity in capacities {
            while index < units.count && (units[index].kind == .space || units[index].kind == .newline) { index += 1 }
            if index >= units.count {
                lines.append([])
                continue
            }
            var used = 0.0
            var end = index
            var forced = false
            while end < units.count {
                if units[end].kind == .newline {
                    forced = true
                    break
                }
                let advance = units[end].advance * size
                if used + advance <= capacity + 1e-9 {
                    used += advance
                    end += 1
                } else {
                    break
                }
            }
            if !forced && end < units.count {
                if end == index {
                    guard let (head, tail) = split(units[end], room: capacity / size, measure: measure) else {
                        lines.append([])
                        continue
                    }
                    units[end] = head
                    units.insert(tail, at: end + 1)
                    end += 1
                } else {
                    // Between words where there is one, else anywhere allowed.
                    var b = end
                    while b > index && !canBreak(units, b, words) { b -= 1 }
                    if b == index, words != nil {
                        b = end
                        while b > index && !canBreak(units, b, nil) { b -= 1 }
                    }
                    if b > index { end = b }
                    // A clause ending at most three units back reads better
                    // as the line's end.
                    var p = end
                    while p > index + 1 && end - p <= 3 {
                        if clauseEnd(units[p - 1]) && canBreak(units, p, nil) {
                            end = p
                            break
                        }
                        p -= 1
                    }
                }
            }
            var line = Array(units[index ..< end])
            while let last = line.last, last.kind == .space { line.removeLast() }
            lines.append(line)
            index = end
            if forced { index += 1 }
        }
        while index < units.count && (units[index].kind == .space || units[index].kind == .newline) { index += 1 }
        return (lines, index >= units.count)
    }

    // MARK: - Geometry

    /// The frame seen along the lines: `across` runs across them (x for
    /// columns, y for rows), the profile gives the room along them.
    private struct Geometry {
        var acrossStart: Double
        var acrossLength: Double
        var alongDefault: MangaTypesetRange
        var profile: [MangaTypesetRange?]
        /// Where the block is centred across the lines.
        var center: Double
        /// The proportions the block aims for, length along the lines over
        /// extent across them: the source text's, else the inside's.
        var shape: Double
        /// Where the block is centred along the lines: the source text's
        /// middle; nil, the roomiest line's.
        var alongCenter: Double?

        init(_ request: MangaTypesetRequest) {
            let frame = request.frame
            acrossStart = request.vertical ? frame.x : frame.y
            acrossLength = max(request.vertical ? frame.width : frame.height, 0)
            alongDefault = request.vertical ? MangaTypesetRange(lower: frame.y, upper: frame.maxY)
                : MangaTypesetRange(lower: frame.x, upper: frame.maxX)
            profile = request.profile
            alongCenter = nil
            if let source = request.sourceBounds, source.width > 0, source.height > 0 {
                center = request.vertical ? source.x + source.width / 2 : source.y + source.height / 2
                shape = request.vertical ? source.height / source.width : source.width / source.height
                alongCenter = request.vertical ? source.y + source.height / 2 : source.x + source.width / 2
                return
            }
            let count = profile.count
            if count == 0 {
                center = acrossStart + acrossLength / 2
                shape = alongDefault.length / max(acrossLength, 1e-9)
                return
            }
            let step = acrossLength / Double(count)
            var longest = 0.0
            for range in profile { if let range { longest = max(longest, range.length) } }
            var first = -1, last = -1
            for (i, range) in profile.enumerated() {
                if let range, longest > 0, range.length >= 0.5 * longest {
                    if first < 0 { first = i }
                    last = i
                }
            }
            if first < 0 {
                center = acrossStart + acrossLength / 2
                shape = 1
            } else {
                center = acrossStart + (Double(first) + Double(last) + 1) * step / 2
                shape = longest / max(Double(last - first + 1) * step, 1e-9)
            }
        }

        /// Other places to centre the block when nothing fits round `center`
        /// (a profile broken by a gap): the middles of the runs of samples
        /// with room, the widest first.
        func otherCenters() -> [Double] {
            let count = profile.count
            guard count > 0 else { return [] }
            let step = acrossLength / Double(count)
            var runs: [(start: Int, end: Int)] = []
            var i = 0
            while i < count {
                if profile[i] == nil {
                    i += 1
                    continue
                }
                var j = i
                while j < count && profile[j] != nil { j += 1 }
                runs.append((i, j))
                i = j
            }
            runs.sort { a, b in a.end - a.start != b.end - b.start ? a.end - a.start > b.end - b.start : a.start < b.start }
            var out: [Double] = []
            for run in runs {
                let middle = acrossStart + Double(run.start + run.end) * step / 2
                if abs(middle - center) > 1e-9 { out.append(middle) }
            }
            return out
        }

        /// The room along the lines common to every sample across a to b; nil
        /// when that runs past the frame or meets nothing inside.
        func room(from a: Double, to b: Double) -> MangaTypesetRange? {
            guard a >= acrossStart - 1e-9, b <= acrossStart + acrossLength + 1e-9 else { return nil }
            let count = profile.count
            guard count > 0 else { return alongDefault }
            let step = acrossLength / Double(count)
            guard step > 0 else { return nil }
            let i0 = max(0, min(count - 1, Int(((a - acrossStart) / step).rounded(.down))))
            let i1 = max(0, min(count - 1, Int(((b - acrossStart) / step).rounded(.up)) - 1))
            var lower = -Double.infinity, upper = Double.infinity
            for i in i0 ... max(i0, i1) {
                guard let range = profile[i] else { return nil }
                lower = max(lower, range.lower)
                upper = min(upper, range.upper)
            }
            return upper > lower ? MangaTypesetRange(lower: lower, upper: upper) : nil
        }
    }

    private struct Line {
        /// Across the lines, the line's centre.
        var center: Double
        /// Along the line, the room left after the padding.
        var room: MangaTypesetRange
    }

    /// The `count` lines of a block at `size`, centred across the inside (moved
    /// in where that would run past the frame); nil when one of them has less
    /// than a cell of room.
    private static func lines(_ geometry: Geometry, _ request: MangaTypesetRequest, size: Double, count: Int) -> [Line]? {
        let gap = request.lineGap * size
        let pad = request.padding * size
        let block = Double(count) * size + Double(count - 1) * gap
        var middle = geometry.center
        let low = geometry.acrossStart + block / 2 + pad
        let high = geometry.acrossStart + geometry.acrossLength - block / 2 - pad
        if low <= high { middle = min(max(middle, low), high) }
        var result: [Line] = []
        for k in 0 ..< count {
            let center = request.vertical
                ? middle + block / 2 - size / 2 - Double(k) * (size + gap)
                : middle - block / 2 + size / 2 + Double(k) * (size + gap)
            guard let range = geometry.room(from: center - size / 2 - pad, to: center + size / 2 + pad) else { return nil }
            let room = MangaTypesetRange(lower: range.lower + pad, upper: range.upper - pad)
            guard room.length >= size - 1e-9 else { return nil }
            result.append(Line(center: center, room: room))
        }
        return result
    }

    private struct Arrangement {
        var lines: [Line]
        var content: [[Unit]]
        var cost: Double
        /// The last line holds only one or two characters while another
        /// holds four or more, or a line breaks inside a word (a number and
        /// its counter, or a break kinsoku forbids): a slightly smaller size
        /// without that is better.
        var flawed = false
    }

    /// Costs of the line breaker, in squared cells.
    private enum Cost {
        /// Per line: this times the square of its distance, in cells, from the mean line.
        static let uneven = 0.3
        /// A break right after a comma, stop, ! ? or closing bracket (a bonus).
        static let clause = -1.5
        /// A break between two characters of one word (`preferredBreaks`).
        static let insideWord = 3.0
        /// A break between two one-character words: often an unknown name.
        static let betweenSingles = 1.0
        /// A break between two CJK characters when no word starts are known.
        static let unknownWords = 0.5
        /// A line starting with one character and then a stop (里， 藤……):
        /// kinsoku pulled it off its word.
        static let dangling = 2.5
        /// A break kinsoku forbids (、 at a line start, inside ……), only when nothing else fits.
        static let forbidden = 50.0
        /// The last line holds one or two characters, not after a clause.
        static let widow = 4.0
        /// Times how far the block's proportions are from the target's (1 is a match).
        static let shape = 2.0
    }

    /// The cost of breaking a line before `units[b]` (b < units.count).
    private static func breakCost(_ units: [Unit], _ b: Int, _ words: Set<Int>?) -> Double {
        if units[b].kind == .newline { return 0 }
        if !canBreak(units, b, nil) { return Cost.forbidden }
        // A space the translation put between CJK words is a phrase break.
        if units[b].kind == .space || units[b - 1].kind == .space || clauseEnd(units[b - 1]) { return Cost.clause }
        if b + 1 < units.count, letter(units[b]), units[b + 1].kind == .glyph, clauseEnd(units[b + 1]) { return Cost.dangling }
        guard letter(units[b - 1]), letter(units[b]) else { return 0 }
        // A number stays with the word after it (8千人, 10袋, 2年).
        if endsWithDigit(units[b - 1]) && !endsWithDigit(units[b]) { return Cost.insideWord }
        guard let words else { return Cost.unknownWords }
        if !words.contains(units[b].start) { return Cost.insideWord }
        let previousSingle = words.contains(units[b - 1].start)
        let nextSingle = b + 1 >= units.count || words.contains(units[b + 1].start)
        return previousSingle && nextSingle ? Cost.betweenSingles : 0
    }

    /// Splits words longer than `room` em into hyphenated pieces that each
    /// fit it: two pieces never share a line, so the hyphens always end one.
    private static func splitLong(_ units: [Unit], room: Double, measure: (String) -> Double) -> [Unit] {
        var out: [Unit] = []
        for unit in units {
            var rest = unit
            while rest.advance > room + 1e-9, let (head, tail) = split(rest, room: room, measure: measure) {
                out.append(head)
                rest = tail
            }
            out.append(rest)
        }
        return out
    }

    /// The best breaks of `units` into exactly `capacities.count` non-empty
    /// lines no longer than their capacities (dynamic programming over break
    /// positions, as Knuth and Plass break paragraphs): lines of even length,
    /// breaks after clauses and between words, kinsoku kept, no one- or
    /// two-character last line. nil when they do not fit. `flawed`: a widow
    /// line, or a break costing as much as one inside a word.
    private static func breakLines(_ units: [Unit], capacities: [Double], size: Double,
                                   words: Set<Int>?) -> (lines: [[Unit]], cost: Double, flawed: Bool)?
    {
        let m = units.count, n = capacities.count
        guard m > 0, n > 0 else { return nil }
        var prefix = [Double](repeating: 0, count: m + 1)
        var letters = 0
        for i in 0 ..< m {
            prefix[i + 1] = prefix[i] + (units[i].kind == .newline ? 0 : units[i].advance * size)
            if units[i].kind != .space && units[i].kind != .newline { letters += 1 }
        }
        var content = 0.0
        for unit in units where unit.kind != .space && unit.kind != .newline { content += unit.advance * size }
        let mean = content / Double(n)
        var newlineAt = [Int](repeating: m, count: m + 1)
        for i in stride(from: m - 1, through: 0, by: -1) { newlineAt[i] = units[i].kind == .newline ? i : newlineAt[i + 1] }
        // Where the text has nothing left but spaces and line breaks.
        var restEmpty = [Bool](repeating: true, count: m + 1)
        for i in stride(from: m - 1, through: 0, by: -1) {
            restEmpty[i] = restEmpty[i + 1] && (units[i].kind == .space || units[i].kind == .newline)
        }
        // cost[k][p]: the cheapest k lines after which the next line starts at p.
        var cost = [[Double]](repeating: [Double](repeating: .infinity, count: m + 1), count: n + 1)
        var back = [[Int]](repeating: [Int](repeating: -1, count: m + 1), count: n + 1)
        var endAt = [[Int]](repeating: [Int](repeating: -1, count: m + 1), count: n + 1)
        var widows = [[Bool]](repeating: [Bool](repeating: false, count: m + 1), count: n + 1)
        cost[0][0] = 0
        for k in 0 ..< n {
            for a in 0 ... m where cost[k][a] < .infinity {
                var first = a
                while first < m && (units[first].kind == .space || units[first].kind == .newline) { first += 1 }
                if first >= m { continue }
                let limit = newlineAt[first]
                var b = first + 1
                while b <= limit {
                    var last = b
                    while last > first && units[last - 1].kind == .space { last -= 1 }
                    let length = prefix[last] - prefix[first]
                    if length > capacities[k] + 1e-9 { break }
                    let next = b < m && units[b].kind == .newline ? b + 1 : b
                    let final = restEmpty[next]
                    // Only the last line may end the text, and it must.
                    if final == (k == n - 1) {
                        let d = (length - mean) / size
                        var c = cost[k][a] + Cost.uneven * d * d + (b < m ? breakCost(units, b, words) : 0)
                        var widow = false
                        // A short last line after a clause or a space (25岁) is fine.
                        let afterClause = a > 0 && (units[a - 1].kind == .newline
                            || (a < m && breakCost(units, a, words) == Cost.clause))
                        if final && n >= 2 && !afterClause {
                            var count = 0
                            for i in first ..< last where units[i].kind != .space { count += 1 }
                            if count <= 2 && letters - count >= 4 * (n - 1) {
                                widow = true
                                c += Cost.widow
                            }
                        }
                        if c < cost[k + 1][next] {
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
        for p in 0 ... m where restEmpty[p] && cost[n][p] < .infinity {
            if position < 0 || cost[n][p] < cost[n][position] { position = p }
        }
        guard position >= 0 else { return nil }
        let total = cost[n][position]
        var flawed = widows[n][position]
        var lines: [[Unit]] = []
        var k = n
        while k > 0 {
            let a = back[k][position], b = endAt[k][position]
            var first = a
            while first < m && (units[first].kind == .space || units[first].kind == .newline) { first += 1 }
            var last = b
            while last > first && units[last - 1].kind == .space { last -= 1 }
            lines.append(Array(units[first ..< last]))
            if k < n && b < m && breakCost(units, b, words) >= Cost.insideWord { flawed = true }
            position = a
            k -= 1
        }
        return (lines.reversed(), total, flawed)
    }

    /// How the search may lay the text.
    private struct Search {
        /// No flawed arrangement (`Arrangement.flawed`).
        var strict = false
        /// Words longer than a line may be hyphenated; else such a size fails.
        var splitting = false
    }

    /// The text in `count` lines at `size`, broken as well as the line
    /// breaker can, scored with how far the block's proportions are from the
    /// target's. nil when it does not fit.
    private static func arrange(_ input: [Unit], _ geometry: Geometry, _ request: MangaTypesetRequest, size: Double,
                                count: Int, splitting: Bool, measure: (String) -> Double) -> Arrangement?
    {
        guard let lines = lines(geometry, request, size: size, count: count) else { return nil }
        let capacities = lines.map(\.room.length)
        let widest = capacities.max() ?? 0
        let units: [Unit]
        if splitting {
            units = splitLong(input, room: widest / size, measure: measure)
        } else {
            for unit in input where unit.advance * size > widest + 1e-9 { return nil }
            units = input
        }
        guard let broken = breakLines(units, capacities: capacities, size: size, words: request.preferredBreaks) else {
            return nil
        }
        var along = 0.0
        for line in broken.lines { along = max(along, length(line, size)) }
        let across = Double(count) * size + Double(count - 1) * request.lineGap * size
        let ratio = (along / max(across, 1e-9)) / max(geometry.shape, 1e-9)
        let shape = max(ratio, 1 / max(ratio, 1e-9)) - 1
        return Arrangement(lines: lines, content: broken.lines, cost: broken.cost + Cost.shape * shape, flawed: broken.flawed)
    }

    private static func length(_ line: [Unit], _ size: Double) -> Double {
        var total = 0.0
        for unit in line { total += unit.advance * size }
        return total
    }

    /// The arrangement at `size` with the lowest cost (breaks, evenness and
    /// how well its proportions match the target's).
    private static func best(_ units: [Unit], _ geometry: Geometry, _ request: MangaTypesetRequest, size: Double,
                             search: Search, measure: (String) -> Double) -> Arrangement?
    {
        let gap = request.lineGap * size
        let most = max(1, Int(((geometry.acrossLength + gap) / (size + gap)).rounded(.down)))
        var chosen: Arrangement?
        for count in 1 ... most {
            guard let arrangement = arrange(units, geometry, request, size: size, count: count, splitting: search.splitting,
                                            measure: measure),
                  !search.strict || !arrangement.flawed else { continue }
            if chosen == nil || arrangement.cost < chosen!.cost - 1e-9 { chosen = arrangement }
        }
        return chosen
    }

    /// The largest size from `low` to `high` some arrangement fits at, found
    /// by halving (12 steps), with that arrangement.
    private static func largestFitting(_ units: [Unit], _ geometry: Geometry, _ request: MangaTypesetRequest, from low: Double,
                                       to high: Double, search: Search, measure: (String) -> Double) -> (Double, Arrangement)?
    {
        if let arrangement = best(units, geometry, request, size: high, search: search, measure: measure) {
            return (high, arrangement)
        }
        guard var found = best(units, geometry, request, size: low, search: search, measure: measure) else { return nil }
        var fits = low, fails = high
        for _ in 0 ..< 12 {
            let middle = (fits + fails) / 2
            if let arrangement = best(units, geometry, request, size: middle, search: search, measure: measure) {
                fits = middle
                found = arrangement
            } else {
                fails = middle
            }
        }
        return (fits, found)
    }

    // MARK: - Layout

    /// Typesets a translation into its balloon. `measure` gives a string's
    /// width in em (the renderer's font); the default estimates it.
    ///
    /// A vertical request whose columns would hold fewer than three
    /// characters on average at the size chosen, or more columns than half its
    /// characters (a flat box, where one character a column reads backwards
    /// across and turns …… into ：：), is tried in rows as well, on the
    /// box's inside seen across (`transposedProfile`), and set in rows when
    /// they take at least `rowsAgainstCrampedColumns` of the columns' size
    /// (2.5.0 review).
    static func layout(_ request: MangaTypesetRequest, measure: ((String) -> Double)? = nil) -> MangaTypesetResult {
        let measure = measure ?? { estimatedWidth($0) }
        let placed = laidOut(request, measure: measure)
        guard request.vertical, placed.cramped else { return placed.result }
        var across = request
        across.vertical = false
        across.profile = transposedProfile(request.profile, frame: request.frame)
        let rows = laidOut(across, measure: measure).result
        guard !rows.glyphs.isEmpty, rows.fontSize >= rowsAgainstCrampedColumns * placed.result.fontSize - 1e-9,
              !rows.truncated || placed.result.truncated
        else { return placed.result }
        return rows
    }

    /// The fewest characters a column of vertical text should hold.
    static let fewestInColumn = 3
    /// How large rows must come out, against cramped columns, to replace
    /// them. Cramped columns read wrongly however large they are, so rows a
    /// little smaller still win: the flat box of the sample page 0009 takes
    /// rows at 0.78 of its one-character columns' size.
    static let rowsAgainstCrampedColumns = 0.75

    /// `layout` in the request's own direction; `cramped`: set in two or more
    /// columns that hold fewer than `fewestInColumn` characters on average
    /// at the size chosen, or in more columns than half its characters.
    private static func laidOut(_ request: MangaTypesetRequest, measure: (String) -> Double)
        -> (result: MangaTypesetResult, cramped: Bool)
    {
        let source = max(request.sourceGlyphSize, 1)
        let largest = source * request.maximumScale
        let smallest = source * min(request.minimumScale, request.maximumScale)
        let units = units(request.text, vertical: request.vertical, measure: measure)
        guard !units.isEmpty else {
            let size = min(max(source, smallest), largest)
            return (MangaTypesetResult(fontSize: size, lineGap: request.lineGap * size, lineCount: 0, glyphs: [], truncated: false,
                                       vertical: request.vertical), false)
        }
        var geometry = Geometry(request)
        let centers = [geometry.center] + geometry.otherCenters()
        var size = smallest
        var arrangement: Arrangement?
        var truncated = false
        // Round the source text first, elsewhere in the balloon only when
        // nothing fits there; whole words first, hyphenated only when a word
        // is longer than a line even at the smallest size.
        search: for center in centers {
            geometry.center = center
            for splitting in [false, true] {
                guard let (found, fitting) = largestFitting(units, geometry, request, from: smallest, to: largest,
                                                            search: Search(strict: false, splitting: splitting),
                                                            measure: measure) else { continue }
                size = found
                arrangement = fitting
                // A line of one or two characters left over, or a word
                // broken: a size up to a fifth smaller that avoids it is better.
                if fitting.flawed,
                   let (even, evened) = largestFitting(units, geometry, request, from: max(smallest, found * 0.8), to: found,
                                                       search: Search(strict: true, splitting: splitting), measure: measure)
                {
                    size = even
                    arrangement = evened
                }
                break search
            }
        }
        if arrangement == nil {
            truncated = true
            for center in centers {
                geometry.center = center
                if let cut = truncatedArrangement(units, geometry, request, size: smallest, measure: measure) {
                    arrangement = cut.arrangement
                    truncated = cut.truncated
                    break
                }
            }
        }
        guard let arrangement else {
            return (MangaTypesetResult(fontSize: size, lineGap: request.lineGap * size, lineCount: 0, glyphs: [], truncated: true,
                                       vertical: request.vertical), false)
        }
        let glyphs = request.vertical ? verticalGlyphs(arrangement, size: size, middle: geometry.alongCenter)
            : horizontalGlyphs(arrangement, size: size, middle: geometry.alongCenter)
        var cramped = false
        if request.vertical, arrangement.content.count >= 2 {
            var characters = 0
            for unit in units where unit.kind != .space && unit.kind != .newline { characters += 1 }
            // What the columns hold on average, in whole characters.
            var holds = 0
            for line in arrangement.lines { holds += Int((line.room.length / size + 1e-9).rounded(.down)) }
            let columns = arrangement.content.count
            cramped = holds < fewestInColumn * columns || columns * 2 > characters
        }
        return (MangaTypesetResult(fontSize: size, lineGap: request.lineGap * size, lineCount: arrangement.content.count,
                                   glyphs: glyphs, truncated: truncated, vertical: request.vertical), cramped)
    }

    /// A vertical request's profile (the inside's top and bottom across x)
    /// seen across the rows: as many samples down the frame, each the
    /// longest run of columns whose inside holds the sample's middle line.
    /// Empty for an empty profile (the frame is a rectangle).
    static func transposedProfile(_ profile: [MangaTypesetRange?], frame: MangaTypesetRect) -> [MangaTypesetRange?] {
        let count = profile.count
        guard count > 0, frame.width > 0, frame.height > 0 else { return [] }
        let across = frame.width / Double(count)
        let down = frame.height / Double(count)
        var out: [MangaTypesetRange?] = []
        for j in 0 ..< count {
            let middle = frame.y + (Double(j) + 0.5) * down
            var best = 0, bestStart = 0, run = 0
            for i in 0 ... count {
                let inside: Bool
                if i < count, let range = profile[i] {
                    inside = range.lower <= middle && middle < range.upper
                } else {
                    inside = false
                }
                if inside {
                    run += 1
                } else {
                    if run > best {
                        best = run
                        bestStart = i - run
                    }
                    run = 0
                }
            }
            out.append(best == 0 ? nil
                : MangaTypesetRange(lower: frame.x + Double(bestStart) * across, upper: frame.x + Double(bestStart + best) * across))
        }
        return out
    }

    /// What fits at the smallest size, in the block with the most room, the
    /// last line ending in an ellipsis when something was left out.
    private static func truncatedArrangement(_ units: [Unit], _ geometry: Geometry, _ request: MangaTypesetRequest,
                                             size: Double, measure: (String) -> Double) -> (arrangement: Arrangement, truncated: Bool)?
    {
        let gap = request.lineGap * size
        let most = max(1, Int(((geometry.acrossLength + gap) / (size + gap)).rounded(.down)))
        var chosen: [Line]?
        var chosenRoom = 0.0
        for count in 1 ... most {
            guard let lines = lines(geometry, request, size: size, count: count) else { continue }
            var room = 0.0
            for line in lines { room += line.room.length }
            if chosen == nil || room > chosenRoom + 1e-9 {
                chosen = lines
                chosenRoom = room
            }
        }
        guard let lines = chosen else { return nil }
        let capacities = lines.map(\.room.length)
        let filled = fill(units, capacities: capacities, size: size, words: request.preferredBreaks, measure: measure)
        var content = filled.lines
        guard let lastFilled = content.lastIndex(where: { !$0.isEmpty }) else { return nil }
        content = Array(content[0 ... lastFilled])
        if filled.placedAll {
            return (Arrangement(lines: Array(lines[0 ... lastFilled]), content: content, cost: 0), false)
        }
        let ellipsis = request.vertical
            ? Unit(kind: .glyph, text: "\u{FE19}", original: "\u{2026}", fallback: .rotate, advance: 1, noStart: true, start: -1)
            : Unit(kind: .glyph, text: "\u{2026}", original: "\u{2026}", advance: measure("\u{2026}"), noStart: true, start: -1)
        var last = content[lastFilled]
        while !last.isEmpty && length(last, size) + ellipsis.advance * size > capacities[lastFilled] + 1e-9 {
            last.removeLast()
            while let tail = last.last, tail.kind == .space { last.removeLast() }
        }
        // No comma or stop right before the ellipsis (off the end of a word).
        while let tail = last.last {
            if tail.kind == .space {
                last.removeLast()
                continue
            }
            guard let end = tail.original.unicodeScalars.last?.value, pauses.contains(end) else { break }
            if tail.kind == .word {
                var scalars = tail.text.unicodeScalars.map(\.value)
                while let v = scalars.last, pauses.contains(v) { scalars.removeLast() }
                if scalars.isEmpty {
                    last.removeLast()
                    continue
                }
                var trimmed = tail
                trimmed.text = string(scalars)
                trimmed.original = trimmed.text
                trimmed.advance = measure(trimmed.text)
                last[last.count - 1] = trimmed
                break
            }
            last.removeLast()
        }
        last.append(ellipsis)
        content[lastFilled] = last
        return (Arrangement(lines: Array(lines[0 ... lastFilled]), content: content, cost: 0), true)
    }

    /// Columns right to left. Their tops line up, the block centred on
    /// `middle` (the source text's) or the roomiest column; a column the
    /// balloon's curve leaves no room for at that top moves down (or up)
    /// just enough.
    private static func verticalGlyphs(_ arrangement: Arrangement, size: Double, middle: Double?) -> [MangaTypesetGlyph] {
        let lines = arrangement.lines
        let lengths = arrangement.content.map { length($0, size) }
        var roomiest = 0
        for k in 1 ..< max(lines.count, 1) where lines[k].room.length > lines[roomiest].room.length + 1e-9 { roomiest = k }
        let block = lengths.max() ?? 0
        var top = (middle ?? (lines[roomiest].room.lower + lines[roomiest].room.upper) / 2) - block / 2
        var lowest = -Double.infinity, highest = Double.infinity
        for k in 0 ..< lines.count {
            lowest = max(lowest, lines[k].room.lower)
            highest = min(highest, lines[k].room.upper - lengths[k])
        }
        if lowest <= highest { top = min(max(top, lowest), highest) }
        var glyphs: [MangaTypesetGlyph] = []
        for (k, line) in arrangement.content.enumerated() {
            var cursor = min(max(top, lines[k].room.lower), lines[k].room.upper - lengths[k])
            for unit in line {
                let extent = unit.advance * size
                defer { cursor += extent }
                let kind: MangaTypesetGlyph.Kind
                switch unit.kind {
                case .space, .newline: continue
                case .tateChuYoko: kind = .tateChuYoko
                case .rotated, .word: kind = .rotated
                case .glyph: kind = .upright
                }
                glyphs.append(MangaTypesetGlyph(text: unit.text, original: unit.original, x: lines[k].center,
                                                y: cursor + extent / 2, kind: kind, fallback: unit.fallback,
                                                extent: extent, room: extent))
            }
        }
        return glyphs
    }

    /// Rows top to bottom, each centred on `middle` (the source text's) as
    /// far as its room allows, else in its room.
    private static func horizontalGlyphs(_ arrangement: Arrangement, size: Double, middle: Double?) -> [MangaTypesetGlyph] {
        var glyphs: [MangaTypesetGlyph] = []
        for (k, line) in arrangement.content.enumerated() {
            var text = "", original = ""
            for unit in line {
                text += unit.text
                original += unit.original
            }
            let room = arrangement.lines[k].room
            let extent = length(line, size)
            var x = (room.lower + room.upper) / 2
            if let middle { x = max(room.lower + extent / 2, min(room.upper - extent / 2, middle)) }
            glyphs.append(MangaTypesetGlyph(text: text, original: original, x: x,
                                            y: arrangement.lines[k].center, kind: .line, fallback: .none,
                                            extent: extent, room: room.length))
        }
        return glyphs
    }

    // MARK: - Profiles

    /// The inside of `mask` (1 inside, `width` x `height`, laid at `originX`,
    /// `originY`) as a typesetting profile: `count` samples across the
    /// columns (along x) for vertical text, across the rows (along y) for
    /// horizontal, each the longest run of inside pixels through the sample's
    /// middle line of pixels. The matching frame is the mask's rectangle.
    static func profile(mask: [UInt8], width: Int, height: Int, vertical: Bool, count: Int,
                        originX: Double = 0, originY: Double = 0) -> [MangaTypesetRange?]
    {
        guard count > 0, width > 0, height > 0, mask.count == width * height else { return [] }
        var out: [MangaTypesetRange?] = []
        let across = vertical ? width : height
        let along = vertical ? height : width
        for i in 0 ..< count {
            let line = ((2 * i + 1) * across) / (2 * count)
            var best = 0, bestStart = 0, run = 0
            for j in 0 ... along {
                let inside = j < along && mask[vertical ? j * width + line : line * width + j] == 1
                if inside {
                    run += 1
                } else {
                    if run > best {
                        best = run
                        bestStart = j - run
                    }
                    run = 0
                }
            }
            if best == 0 {
                out.append(nil)
            } else {
                let origin = vertical ? originY : originX
                out.append(MangaTypesetRange(lower: origin + Double(bestStart), upper: origin + Double(bestStart + best)))
            }
        }
        return out
    }
}

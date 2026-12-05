import Foundation

/// The language a comic's lettering is read in. Only Japanese has furigana
/// to wipe and a character set to check readings against.
enum MangaTextLanguage: String, Codable, Sendable {
    case japanese
    case chinese
    case english

    /// From a book's language tag; Japanese when unknown, as most comics are.
    init(bookLanguage: String?) {
        let tag = bookLanguage?.lowercased() ?? ""
        if tag.hasPrefix("zh") {
            self = .chinese
        } else if tag.hasPrefix("en") {
            self = .english
        } else {
            self = .japanese
        }
    }

    /// The language one reading is tidied, judged and translated in. A book
    /// with a language tag keeps it (`init(bookLanguage:)`). An untagged
    /// one (nil or empty) is not assumed to be Japanese for this: the
    /// reading is English when it has no kana or kanji and at least two
    /// Latin letters that make up 60% or more of its Latin, kana, kanji and
    /// Hangul letters, otherwise Japanese. Counted by Unicode scalar; the
    /// same rule runs on Android (`MangaTextLanguage.resolved`) against
    /// `shared/parity/manga_text.json`.
    static func resolved(bookLanguage: String?, recognized: String) -> MangaTextLanguage {
        if let bookLanguage, !bookLanguage.isEmpty {
            return MangaTextLanguage(bookLanguage: bookLanguage)
        }
        var latin = 0
        var hangul = 0
        for scalar in recognized.unicodeScalars {
            let value = scalar.value
            if isKanaOrKanjiScalar(value) {
                return .japanese
            } else if isLatinLetterScalar(value) {
                latin += 1
            } else if isHangulScalar(value) {
                hangul += 1
            }
        }
        // latin / (latin + hangul) >= 60%, in integers so both platforms agree.
        guard latin >= 2, latin * 5 >= (latin + hangul) * 3 else { return .japanese }
        return .english
    }

    /// ASCII letters and the letters of Latin-1 and Latin Extended-A/B.
    /// Full-width Ａ–Ｚ are left out: they are set in Japanese text.
    private static func isLatinLetterScalar(_ value: UInt32) -> Bool {
        (0x41 ... 0x5A).contains(value) || (0x61 ... 0x7A).contains(value)
            || ((0xC0 ... 0x24F).contains(value) && value != 0xD7 && value != 0xF7)
    }

    /// Hiragana, katakana (the long-vowel mark included, the middle dot
    /// ・ left out as punctuation), half-width katakana, and CJK ideographs
    /// with 々 and 〆.
    private static func isKanaOrKanjiScalar(_ value: UInt32) -> Bool {
        (0x3041 ... 0x309F).contains(value)
            || ((0x30A1 ... 0x30FF).contains(value) && value != 0x30FB)
            || (0x31F0 ... 0x31FF).contains(value)
            || (0xFF66 ... 0xFF9F).contains(value)
            || (0x3400 ... 0x4DBF).contains(value)
            || (0x4E00 ... 0x9FFF).contains(value)
            || (0xF900 ... 0xFAFF).contains(value)
            || (0x20000 ... 0x2FFFF).contains(value)
            || value == 0x3005 || value == 0x3006
    }

    private static func isHangulScalar(_ value: UInt32) -> Bool {
        (0xAC00 ... 0xD7A3).contains(value) || (0x1100 ... 0x11FF).contains(value)
            || (0x3130 ... 0x318F).contains(value)
    }

    var detectsFurigana: Bool { self == .japanese }

    /// Only CJK manga sets text vertically; tall narrow English balloons are
    /// always read in horizontal lines.
    var supportsVerticalText: Bool { self != .english }

    /// Live Text / Vision locale identifiers.
    var recognitionLocales: [String] {
        switch self {
        case .japanese: return ["ja-JP"]
        case .chinese: return ["zh-Hans", "zh-Hant"]
        case .english: return ["en-US"]
        }
    }
}

/// What happens to a reading before it is shown or translated (2.2.0). The
/// same rules run on Android (`MangaTextPolicy.kt`) against
/// `shared/parity/manga_text.json`.
enum MangaTextPolicy {
    /// Line breaks of the lettering are not sentence breaks; full-width
    /// punctuation as the book prints it.
    static func tidy(_ raw: String, language: MangaTextLanguage) -> String {
        var text = raw
        switch language {
        case .english:
            // Lettering is broken into short lines; a hyphen at a line end
            // splits a word.
            text = text.replacingOccurrences(of: "-\n", with: "")
            text = text.replacingOccurrences(of: "\n", with: " ")
            text = text.replacingOccurrences(of: " {2,}", with: " ", options: .regularExpression)
            return text.trimmingCharacters(in: .whitespacesAndNewlines)
        case .japanese, .chinese:
            // 2.5.0: vertical presentation forms (︙ ﹁ …) as the marks they
            // stand for, and the dots recognisers return for a middle dot
            // or an ellipsis dot (• ･ ·) as ・.
            text = String(text.map { verticalForms[$0] ?? (dotLookalikes.contains($0) ? "・" : $0) })
            for (from, to) in [
                ("\n", ""), (" ", ""), ("\u{3000}", ""), ("...", "…"),
                ("‼", "！！"), ("⁉", "！？"), ("⁈", "？！"),
                ("!", "！"), ("?", "？"), ("(", "（"), (")", "）"),
            ] {
                text = text.replacingOccurrences(of: from, with: to)
            }
            // Six dots of …… read as … and a few full stops (….) or one by
            // one stay two ellipses (2.5.0).
            text = text.replacingOccurrences(of: "…[.．]+|[.．]+…", with: "……", options: .regularExpression)
            text = text.replacingOccurrences(of: "・{4,}", with: "……", options: .regularExpression)
            text = text.replacingOccurrences(of: "・{2,}", with: "…", options: .regularExpression)
            // A lone middle dot that does not join two words is a squeezed
            // ellipsis; one between two digits (9・11) stays (2.5.0 review).
            text = text.replacingOccurrences(
                of: "(?<![0-9０-９])・(?![\\p{Han}\\p{Hiragana}\\p{Katakana}A-Za-z])"
                    + "|・(?![\\p{Han}\\p{Hiragana}\\p{Katakana}A-Za-z0-9０-９])",
                with: "…",
                options: .regularExpression
            )
            text = text.replacingOccurrences(of: "…{2,}", with: "……", options: .regularExpression)
            return text
        }
    }

    // MARK: - Misread marks (2.5.0 §2)

    /// Vertical presentation forms as the ordinary marks they stand for. A
    /// recogniser reading a column can return them; one character for one,
    /// so offsets into the text do not move.
    static let verticalForms: [Character: Character] = [
        "︙": "…", "︰": "‥", "⋮": "…", "⁝": "…", "⋯": "…",
        "︱": "―", "︲": "―", "︴": "〜",
        "︵": "（", "︶": "）", "︷": "｛", "︸": "｝", "︹": "〔", "︺": "〕",
        "︻": "【", "︼": "】", "︽": "《", "︾": "》", "︿": "〈", "﹀": "〉",
        "﹁": "「", "﹂": "」", "﹃": "『", "﹄": "』", "﹇": "［", "﹈": "］",
        "︐": "、", "︑": "、", "︒": "。", "︓": "：", "︔": "；", "︕": "！", "︖": "？",
        "︗": "〖", "︘": "〗",
    ]

    /// Dots a recogniser returns for ・ (bullet, half-width and Latin middle dots).
    private static let dotLookalikes: Set<Character> = ["•", "･", "·", "∙", "⋅", "‧"]

    /// What a reading of each cell shape may come back as, put back to the
    /// mark the cell is (`repairedByShapes`). Anything else read there is
    /// left alone.
    private static let dotsReadings: Set<Character> = [
        "…", "‥", "・", "･", "•", "·", ".", "．", "。", ":", "：", ";", "；", "︙", "︰", "⋮", "¦",
    ]
    private static let colonReadings: Set<Character> = [
        "：", ":", "…", "‥", "・", "･", "•", "·", ".", "．", "︓", "¨",
    ]
    private static let dotReadings: Set<Character> = [
        "・", "･", "•", "·", ".", "．", "。", "、", "‧", "∙", "⋅",
    ]
    private static let barReadings: Set<Character> = [
        "ー", "―", "—", "─", "━", "－", "-", "‐", "‑", "−", "–", "ｰ", "一",
        "1", "１", "l", "I", "|", "｜", "丨", "ǀ", "ı", "ⅼ", "〡", "し",
    ]
    private static let waveReadings: Set<Character> = [
        "〜", "～", "~", "∼", "∽", "≀", "S", "s", "§", "ʃ", "∫", "ξ", "ζ", "{", "}", "(", ")", "（", "）",
        "♪", "!", "！", "り", "る", "ろ", "ら", "う", "い", "し", "ゝ", "ゞ",
    ]
    /// Two of these side by side in one cell: digits or marks set across a
    /// column (縦中横), read as two characters.
    private static let pairedReadings: Set<Character> = [
        "0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
        "０", "１", "２", "３", "４", "５", "６", "７", "８", "９", "!", "?", "！", "？",
    ]

    /// The most cells a reading is aligned with (`repairedByShapes`); a
    /// longer block is put right from context alone, as the alignment
    /// costs cells × characters (2.5.0 review).
    static let maxAlignedCells = 200

    /// A reading's misread marks put back (2.5.0 §2 and review): for
    /// vertical text whose cell shapes are known, by the shapes
    /// (`repairedByShapes`), then from the characters around them
    /// (`repairedByContext`) only where no cell settled them: a character
    /// in a cell judged a glyph is a character and not a mark, so the
    /// mark rules (： → …, | → ー, 1 → ー) leave it as read (レベル1アップ
    /// keeps its 1) and only the look-alike letter rules (第ー話 → 第一話)
    /// still apply; a character in any other cell (a colon, dots, a bar …)
    /// is left as the shapes put it. Context alone puts right every
    /// character when the shapes are not known (a dark box, a scanned PDF
    /// page, horizontal text) or the alignment is given up. The same rule
    /// runs on Android against `shared/parity/manga_text.json`.
    static func repaired(
        _ text: String,
        shapes: [MangaCellShape],
        vertical: Bool,
        language: MangaTextLanguage
    ) -> String {
        if vertical, let aligned = shapeAlignment(text, shapes: shapes, language: language) {
            return contextRepaired(aligned.characters, cells: aligned.cells, vertical: vertical, language: language)
        }
        return repairedByContext(text, vertical: vertical, language: language)
    }

    /// A reading of vertical text matched against the shapes of its cells in
    /// reading order (`MangaTextCrops.verticalCells`), its misread marks put
    /// back (2.5.0 §2): a cell of dots read as ：・; or 。 becomes …, two
    /// dots side by side become ：, a middle dot read as ．or 。 becomes ・,
    /// a bar read as 1 l | 一 or し becomes ー after kana and ― otherwise, a
    /// two-em dash becomes ――, a wave dash read as り or ～ becomes 〜, and
    /// ！ or ？ set side by side read as ！： or ？： becomes ！！ or ？？.
    /// In Chinese a cell of dots read as a colon stays one: Chinese sets
    /// its colon upright, two dots down the column.
    ///
    /// The reading (tidied, so one character a cell) is aligned with the
    /// cells allowing a cell of dots one to three characters and a cell of
    /// digits or ！？ two; a character that does not fit its cell, a missing
    /// one or an extra one costs 1. When the cheapest alignment costs more
    /// than one per eight cells (at least 1), or there are more than
    /// `maxAlignedCells` cells, the reading is returned as it is. Of
    /// alignments that cost the same, the one changing the fewest cells
    /// wins, then taking characters, then skipping a cell. The same rule
    /// runs on Android against `shared/parity/manga_text.json`.
    static func repairedByShapes(
        _ text: String,
        shapes: [MangaCellShape],
        language: MangaTextLanguage = .japanese
    ) -> String {
        guard let aligned = shapeAlignment(text, shapes: shapes, language: language) else { return text }
        return String(aligned.characters)
    }

    /// What settled a character of a reading before the context rules run.
    private enum SettledBy {
        /// No cell: every context rule may change it.
        case nothing
        /// A cell judged a glyph: a character, not a mark.
        case glyph
        /// A cell judged a mark (dots, a colon, a bar …): as the shapes put it.
        case mark
    }

    /// The reading aligned with its cells and put back by their shapes, with
    /// what settled each character; nil when the alignment is not tried or
    /// given up (see `repairedByShapes`).
    private static func shapeAlignment(
        _ text: String,
        shapes: [MangaCellShape],
        language: MangaTextLanguage
    ) -> (characters: [Character], cells: [SettledBy])? {
        let characters = Array(text)
        let cellCount = shapes.count
        let characterCount = characters.count
        guard cellCount > 0, cellCount <= maxAlignedCells, characterCount > 0,
              characterCount <= 3 * maxAlignedCells
        else { return nil }
        let unreachable = Int.max / 4
        // A cost is misfits × weight + cells changed, so equal misfits go to
        // the alignment that changes less (cells changed < weight).
        let weight = cellCount + 1
        var cost = [[Int]](repeating: [Int](repeating: unreachable, count: characterCount + 1), count: cellCount + 1)
        // How the state was reached: k > 0 the cell took k characters, -1 the
        // cell was skipped, -2 the character was skipped.
        var move = [[Int]](repeating: [Int](repeating: 0, count: characterCount + 1), count: cellCount + 1)
        cost[0][0] = 0
        for cell in 0 ... cellCount {
            for taken in 0 ... characterCount where cell > 0 || taken > 0 {
                var best = unreachable
                var bestMove = 0
                if cell > 0 {
                    for width in 1 ... 3 where width <= taken {
                        let before = cost[cell - 1][taken - width]
                        let read = Array(characters[(taken - width) ..< taken])
                        guard before < unreachable, let price = shapePrice(shapes[cell - 1], read) else { continue }
                        let total = before + price * weight + (alters(shapes[cell - 1], read, language: language) ? 1 : 0)
                        if total < best {
                            best = total
                            bestMove = width
                        }
                    }
                    if cost[cell - 1][taken] < unreachable, cost[cell - 1][taken] + weight < best {
                        best = cost[cell - 1][taken] + weight
                        bestMove = -1
                    }
                }
                if taken > 0, cost[cell][taken - 1] < unreachable, cost[cell][taken - 1] + weight < best {
                    best = cost[cell][taken - 1] + weight
                    bestMove = -2
                }
                cost[cell][taken] = best
                move[cell][taken] = bestMove
            }
        }
        guard cost[cellCount][characterCount] / weight <= max(1, cellCount / 8) else { return nil }
        // Walk back to the pairing, then rebuild left to right so a bar can
        // look at what precedes it.
        var pairing: [(shape: MangaCellShape?, characters: [Character])] = []
        var cell = cellCount
        var taken = characterCount
        while cell > 0 || taken > 0 {
            let step = move[cell][taken]
            if step > 0 {
                pairing.append((shapes[cell - 1], Array(characters[(taken - step) ..< taken])))
                cell -= 1
                taken -= step
            } else if step == -1 {
                cell -= 1
            } else {
                pairing.append((nil, [characters[taken - 1]]))
                taken -= 1
            }
        }
        let ordered = Array(pairing.reversed())
        var out: [Character] = []
        var settled: [SettledBy] = []
        for (position, (shape, read)) in ordered.enumerated() {
            guard let shape else {
                out.append(contentsOf: read)
                settled.append(contentsOf: [SettledBy](repeating: .nothing, count: read.count))
                continue
            }
            let following = ordered[(position + 1)...].lazy.flatMap(\.characters).first { !$0.isWhitespace }
            let put = shapeRepair(
                shape, read,
                after: out.last(where: { !$0.isWhitespace }), before: following, language: language
            ) ?? read
            out.append(contentsOf: put)
            settled.append(contentsOf: [SettledBy](repeating: shape == .glyph ? .glyph : .mark, count: put.count))
        }
        return (out, settled)
    }

    /// What pairing characters with a cell costs: 0 when they fit it, 1 for
    /// one character that does not, nil when the cell cannot take that many.
    private static func shapePrice(_ shape: MangaCellShape, _ read: [Character]) -> Int? {
        switch shape {
        case .glyph:
            if read.count == 2 {
                return read.allSatisfy { pairedReadings.contains($0) } || isMarkPairWithColon(read) ? 0 : nil
            }
            guard read.count == 1 else { return nil }
            return dotsReadings.contains(read[0]) ? 1 : 0
        case .dots:
            if read.allSatisfy({ dotsReadings.contains($0) }) { return 0 }
            return read.count == 1 ? 1 : nil
        case .colon:
            if read.count == 2 { return read.allSatisfy { ".．・･".contains($0) } ? 0 : nil }
            guard read.count == 1 else { return nil }
            return colonReadings.contains(read[0]) ? 0 : 1
        case .dot:
            guard read.count == 1 else { return nil }
            return dotReadings.contains(read[0]) ? 0 : 1
        case .bar:
            guard read.count == 1 else { return nil }
            return barReadings.contains(read[0]) ? 0 : 1
        case .dash:
            if read.count == 2 { return read.allSatisfy { barReadings.contains($0) } ? 0 : nil }
            guard read.count == 1 else { return nil }
            return barReadings.contains(read[0]) ? 0 : 1
        case .wave:
            guard read.count == 1 else { return nil }
            return waveReadings.contains(read[0]) ? 0 : 1
        }
    }

    /// ！ or ？ and a colon: ！！ or ？？ set side by side in one cell, the
    /// dots of the second read as a colon.
    private static func isMarkPairWithColon(_ read: [Character]) -> Bool {
        read.count == 2 && "！？!?".contains(read[0]) && colonLookalikes.contains(read[1])
    }

    /// Whether pairing a reading with a cell changes it (a bar read as ー or
    /// ― is taken as unchanged whatever precedes it).
    private static func alters(_ shape: MangaCellShape, _ read: [Character], language: MangaTextLanguage) -> Bool {
        if shape == .bar {
            return read.count == 1 && read[0] != "ー" && read[0] != "―" && barReadings.contains(read[0])
        }
        return shapeRepair(shape, read, after: nil, before: nil, language: language) != nil
    }

    /// The mark a cell's reading is put back to; nil keeps the reading (it
    /// is the mark already, or not one the cell's shape can be misread as).
    /// `previous` is the character put out before it, `following` the
    /// first one read after it.
    private static func shapeRepair(
        _ shape: MangaCellShape,
        _ read: [Character],
        after previous: Character?,
        before following: Character?,
        language: MangaTextLanguage
    ) -> [Character]? {
        switch shape {
        case .glyph:
            // ！！ or ？？ side by side read as ！： or ？：.
            guard isMarkPairWithColon(read) else { return nil }
            let mark: Character = "!！".contains(read[0]) ? "！" : "？"
            return [mark, mark]
        case .dots:
            // One cell is one ellipsis, however many dots it was read as;
            // but a colon between digits is a colon set upright (10:30), and
            // so is any colon in Chinese.
            if read.count == 1, colonLookalikes.contains(read[0]),
               language == .chinese || (previous.map(isDigit) == true && following.map(isDigit) == true)
            {
                return nil
            }
            guard read.allSatisfy({ dotsReadings.contains($0) }), read != ["…"], read != ["‥"] else { return nil }
            return ["…"]
        case .colon:
            if read.count == 2 { return ["："] }
            guard colonReadings.contains(read[0]), read[0] != "：", read[0] != ":" else { return nil }
            return ["："]
        case .dot:
            guard dotReadings.contains(read[0]), read[0] != "・" else { return nil }
            return ["・"]
        case .bar:
            guard barReadings.contains(read[0]) else { return nil }
            let afterKana = previous.map(isKanaOrLongVowel) == true
            // A digit 1 drawn as one straight stroke is a bar too: 1 becomes
            // a mark only after kana or next to another bar (1ー for ――), and
            // stays a digit anywhere else (1年, 10:30, 11時).
            if read[0] == "1" || read[0] == "１", !afterKana, previous != "―",
               following.map(barMarks.contains) != true
            {
                return nil
            }
            let mark: Character = afterKana ? "ー" : "―"
            return read[0] == mark ? nil : [mark]
        case .dash:
            guard read.allSatisfy({ barReadings.contains($0) }) else { return nil }
            return read == ["―", "―"] ? nil : ["―", "―"]
        case .wave:
            guard waveReadings.contains(read[0]), read[0] != "〜" else { return nil }
            return ["〜"]
        }
    }

    /// Marks that are vertical strokes in a recogniser's eyes but never
    /// letters of a Japanese word.
    private static let strokeLookalikes: Set<Character> = ["|", "｜", "丨", "ǀ", "l", "I", "ı", "ⅼ", "￨", "│", "〡"]
    private static let colonLookalikes: Set<Character> = ["：", ":", "；", ";"]
    /// What the other half of a two-em dash read as one bar and a 1 can be.
    private static let barMarks: Set<Character> = ["ー", "―", "—", "─", "━", "一", "|", "｜"]
    private static let dashLookalikes: Set<Character> = ["—", "－", "-", "‐", "‑", "−", "─", "━", "–", "―", "ｰ"]
    /// Katakana drawn like a kanji numeral, put back between two kanji one
    /// of which is a numeral or 第 (十ニ月, 第ー話). The other look-alikes
    /// (カ ロ ト ハ ヒ ム メ …) between kanji are usually meant (一カ月,
    /// 数カ所, 日ロ首脳, 我ハ王) and stay (2.5.0 review).
    private static let katakanaToKanji: [Character: Character] = ["ニ": "二", "ー": "一"]
    private static let numeralKanji: Set<Character> = [
        "〇", "一", "二", "三", "四", "五", "六", "七", "八", "九", "十", "百", "千", "万", "億", "兆", "第",
    ]
    /// Kanji drawn almost like a katakana and never meant between two
    /// katakana. 一 二 八 千 (numerals: マイナス一ポイント, ゲーム二セット)
    /// and 力 (チーム力アップ) are left out: they stand there as themselves
    /// (2.5.0 review).
    private static let kanjiToKatakana: [Character: Character] = [
        "口": "ロ", "工": "エ", "夕": "タ", "卜": "ト", "匕": "ヒ", "乂": "メ", "厶": "ム", "彡": "ミ",
        "才": "オ", "又": "ヌ",
    ]
    /// Hiragana and katakana drawn alike; the particle へ between two
    /// katakana words (ゴールへシュート) stays.
    private static let hiraganaToKatakana: [Character: Character] = ["べ": "ベ", "ぺ": "ペ", "り": "リ"]
    private static let katakanaToHiragana: [Character: Character] = ["ヘ": "へ", "ベ": "べ", "ペ": "ぺ", "リ": "り"]
    /// Small katakana, part of the mora before them.
    private static let smallKatakana: Set<Character> = ["ァ", "ィ", "ゥ", "ェ", "ォ", "ャ", "ュ", "ョ", "ヮ", "ヵ", "ヶ", "ッ"]

    /// Misread marks and look-alike characters put back from the characters
    /// around them, for a reading whose cell shapes are not known (a window
    /// read around the finger, a dark box, a scanned PDF page) or whose
    /// alignment was given up (2.5.0 §2 and review). Conservative: when in
    /// doubt a character stays. One character for one; spaces and line
    /// breaks are looked through.
    ///
    /// - Vertical presentation forms become the ordinary marks (Japanese
    ///   and Chinese).
    /// - Vertical Japanese only: ： : ； ; becomes ！ after ！ and ？ after ？
    ///   (!! or ？？ set side by side), otherwise … unless it stands between
    ///   two digits (10:30) or after a Latin letter (Q:); | ｜ l I and the
    ///   like become ー after kana, or ― before kana when nothing Latin or
    ///   numeric is next to it; 1 or １ becomes ー between two kana of one
    ///   script (っ and ッ go with either, ー after it), but not after ー
    ///   (ナンバー1の), not before つ or こ (1つ, 1こ), not before か ヶ ケ
    ///   カ ヵ followed by a kanji (1か月), and after katakana only when it
    ///   follows the first mora of the word (コ1ヒー, not レベル1アップ).
    /// - Japanese, either direction: 口 工 夕 卜 匕 乂 厶 彡 才 又 between two
    ///   katakana become the katakana they look like, and a dash (— - ―)
    ///   there becomes ー; べ ぺ り between two katakana become katakana, and
    ///   ヘ ベ ペ リ between two hiragana become hiragana. 一 二 and other
    ///   kanji there stay.
    /// - Japanese and Chinese: ニ or ー between two kanji becomes 二 or 一
    ///   when one of the two is a numeral or 第 (十ニ月, 第ー話).
    static func repairedByContext(_ text: String, vertical: Bool, language: MangaTextLanguage) -> String {
        let characters = Array(text)
        return contextRepaired(
            characters, cells: [SettledBy](repeating: .nothing, count: characters.count), vertical: vertical, language: language
        )
    }

    /// `repairedByContext` on characters: one settled by a glyph cell is
    /// spared the mark rules, one settled by a mark cell every rule (both
    /// still count as the neighbours of the others).
    private static func contextRepaired(
        _ input: [Character],
        cells: [SettledBy],
        vertical: Bool,
        language: MangaTextLanguage
    ) -> String {
        guard language != .english, !input.isEmpty else { return String(input) }
        var characters = input.map { verticalForms[$0] ?? $0 }
        func neighbour(from start: Int, step: Int) -> Int? {
            var index = start + step
            while index >= 0, index < characters.count {
                if !characters[index].isWhitespace { return index }
                index += step
            }
            return nil
        }
        /// Big katakana in the run of katakana (and ー) ending at `end`.
        func katakanaMoras(endingAt end: Int) -> Int {
            var moras = 0
            var index: Int? = end
            while let current = index, isKatakanaOrLongVowel(characters[current]) {
                if characters[current] != "ー", !smallKatakana.contains(characters[current]) { moras += 1 }
                index = neighbour(from: current, step: -1)
            }
            return moras
        }
        for index in characters.indices where cells[index] != .mark {
            let character = characters[index]
            let beforeIndex = neighbour(from: index, step: -1)
            let before = beforeIndex.map { characters[$0] }
            let afterIndex = neighbour(from: index, step: 1)
            let after = afterIndex.map { characters[$0] }
            let afterNext = afterIndex.flatMap { neighbour(from: $0, step: 1) }.map { characters[$0] }
            if vertical, language == .japanese, cells[index] == .nothing {
                if colonLookalikes.contains(character) {
                    let betweenDigits = before.map(isDigit) == true && after.map(isDigit) == true
                    if let before, before == "！" || before == "？" {
                        // !! or ？？ set side by side across the column, read as ！： or ？：
                        characters[index] = before
                    } else if !betweenDigits, before.map(isLatinLetter) != true {
                        characters[index] = "…"
                    }
                    continue
                }
                if strokeLookalikes.contains(character) {
                    if before.map(isKanaOrLongVowel) == true {
                        characters[index] = "ー"
                    } else if after.map(isKanaOrLongVowel) == true,
                              before.map({ isLatinLetter($0) || isDigit($0) }) != true
                    {
                        characters[index] = "―"
                    }
                    continue
                }
                if character == "1" || character == "１" {
                    let moras = beforeIndex.map { katakanaMoras(endingAt: $0) } ?? 0
                    if longVowelFits(before: before, after: after, afterNext: afterNext, katakanaMoras: moras) {
                        characters[index] = "ー"
                    }
                    continue
                }
            }
            if language == .japanese {
                let katakanaBoth = before.map(isKatakanaOrLongVowel) == true && after.map(isKatakanaOrLongVowel) == true
                if katakanaBoth, let kana = kanjiToKatakana[character] ?? hiraganaToKatakana[character] {
                    characters[index] = kana
                    continue
                }
                if katakanaBoth, dashLookalikes.contains(character) {
                    characters[index] = "ー"
                    continue
                }
                if before.map(isHiraganaLetter) == true, after.map(isHiraganaLetter) == true,
                   let kana = katakanaToHiragana[character]
                {
                    characters[index] = kana
                    continue
                }
            }
            if let before, let after, isKanji(before), isKanji(after), let kanji = katakanaToKanji[character],
               numeralKanji.contains(before) || numeralKanji.contains(after)
            {
                characters[index] = kanji
            }
        }
        return String(characters)
    }

    /// Whether a 1 between `before` and `after` is a long vowel (see
    /// `repairedByContext`); `katakanaMoras` counts the big katakana of the
    /// katakana run that ends with `before`.
    private static func longVowelFits(
        before: Character?,
        after: Character?,
        afterNext: Character?,
        katakanaMoras: Int
    ) -> Bool {
        guard let before, let after, isKanaOrLongVowel(before), isKanaOrLongVowel(after), before != "ー" else {
            return false
        }
        let either: Set<Character> = ["ー", "っ", "ッ"]
        if !either.contains(before), !either.contains(after), isHiraganaLetter(before) != isHiraganaLetter(after) {
            return false
        }
        if after == "つ" || after == "こ" { return false }
        if ["か", "が", "ヶ", "ケ", "カ", "ヵ"].contains(after), let afterNext, isKanji(afterNext) { return false }
        // After katakana only right after a word's first mora (コ1ヒー): a
        // longer word before it is a name with its number (レベル1アップ).
        if isKatakanaOrLongVowel(before), katakanaMoras > 1 { return false }
        return true
    }

    private static func firstScalar(_ character: Character) -> UInt32 {
        character.unicodeScalars.first?.value ?? 0
    }

    /// Hiragana letters, small ones included (ぁ–ゖ).
    private static func isHiraganaLetter(_ character: Character) -> Bool {
        (0x3041 ... 0x3096).contains(firstScalar(character))
    }

    /// Katakana letters (ァ–ヺ, ㇰ–ㇿ) or the long vowel mark ー.
    private static func isKatakanaOrLongVowel(_ character: Character) -> Bool {
        let value = firstScalar(character)
        return (0x30A1 ... 0x30FA).contains(value) || value == 0x30FC || (0x31F0 ... 0x31FF).contains(value)
    }

    private static func isKanaOrLongVowel(_ character: Character) -> Bool {
        isHiraganaLetter(character) || isKatakanaOrLongVowel(character)
    }

    /// CJK ideographs with 々 〆 〇.
    private static func isKanji(_ character: Character) -> Bool {
        let value = firstScalar(character)
        return (0x4E00 ... 0x9FFF).contains(value) || (0x3400 ... 0x4DBF).contains(value)
            || (0xF900 ... 0xFAFF).contains(value) || (0x20000 ... 0x2FFFF).contains(value)
            || value == 0x3005 || value == 0x3006 || value == 0x3007
    }

    private static func isDigit(_ character: Character) -> Bool {
        let value = firstScalar(character)
        return (0x30 ... 0x39).contains(value) || (0xFF10 ... 0xFF19).contains(value)
    }

    private static func isLatinLetter(_ character: Character) -> Bool {
        let value = firstScalar(character)
        return (0x41 ... 0x5A).contains(value) || (0x61 ... 0x7A).contains(value)
            || (0xFF21 ... 0xFF3A).contains(value) || (0xFF41 ... 0xFF5A).contains(value)
    }

    private static let strokeCharacters: Set<Character> = [
        "一", "二", "三", "川", "ー", "｜", "丨", "|", "/", "\\", "_", "-", "＿",
        "‐", "−", "=", "＝", "l", "I", "1", "―", "—", "~", "～", "〜", ".", "・", "…",
    ]

    /// Signs lettering uses that are outside Shift_JIS but are not misreads.
    private static let decorations: Set<Character> = ["♥", "♡", "❤", "☆", "★", "♪", "♫", "〜", "～", "—", "―", "‼", "⁉", "…"]

    /// Does a reading look like text of the book's language at all? Live Text
    /// gives no confidence, so the string itself is judged.
    /// - Parameter freeText: outside a balloon, where a lone letter or digit
    ///   is almost always a misread shape.
    /// How much of a block a reading covers: its characters (spaces left
    /// out) over the count the block's lines suggest, at most 1 (2.2.3).
    /// Below `partialReading` another crop is tried, and a dragged box still
    /// below it after every try is shown as read only in part.
    static func completeness(_ text: String, expected: Int) -> Double {
        guard expected > 0 else { return 1 }
        let read = text.unicodeScalars.filter { !CharacterSet.whitespacesAndNewlines.contains($0) }.count
        return min(1, Double(read) / Double(expected))
    }

    static let partialReading = 0.6

    static func isPlausible(
        _ text: String,
        freeText: Bool,
        language: MangaTextLanguage,
        encodableInShiftJIS: (Character) -> Bool
    ) -> Bool {
        let characters = Array(text.filter { !$0.isWhitespace })
        guard !characters.isEmpty else { return false }
        if freeText, characters.count == 1, characters[0].isASCII {
            return false
        }
        if characters.allSatisfy({ strokeCharacters.contains($0) }) {
            return false
        }
        if characters.contains(where: isHangul) {
            return false
        }
        switch language {
        case .japanese:
            // Simplified-only hanzi and the like are outside what a Japanese
            // book prints; allow a rare kanji or two.
            let judged = characters.filter { !decorations.contains($0) }
            guard !judged.isEmpty else { return false }
            let encodable = judged.filter(encodableInShiftJIS).count
            return Double(encodable) / Double(judged.count) >= 0.8
        case .chinese:
            return characters.contains(where: isHan)
                || characters.filter(\.isLetter).count >= 2
        case .english:
            return characters.filter { $0.isASCII && $0.isLetter }.count >= 2
                || (characters.count >= 2 && characters.allSatisfy { $0.isASCII })
        }
    }

    static func isHangul(_ character: Character) -> Bool {
        character.unicodeScalars.contains { (0xAC00 ... 0xD7A3).contains($0.value) || (0x1100 ... 0x11FF).contains($0.value) || (0x3130 ... 0x318F).contains($0.value) }
    }

    static func isHan(_ character: Character) -> Bool {
        character.unicodeScalars.contains { (0x4E00 ... 0x9FFF).contains($0.value) || (0x3400 ... 0x4DBF).contains($0.value) }
    }

    static func isKana(_ character: Character) -> Bool {
        character.unicodeScalars.allSatisfy {
            (0x3041 ... 0x309F).contains($0.value) || (0x30A0 ... 0x30FF).contains($0.value)
                || (0x31F0 ... 0x31FF).contains($0.value)
        }
    }

    /// Lettering outside a balloon in katakana (ドドド, ガタッ, シーン), or a
    /// short or doubled hiragana word (ぱっ, どきどき): a sound or mimetic
    /// word, looked up rather than translated. A longer hiragana line
    /// outside a balloon (ちがうって…) is an aside and is translated.
    static func isSoundEffect(_ text: String, source: MangaTextSource, language: MangaTextLanguage) -> Bool {
        guard language == .japanese, source != .enclosed else { return false }
        let marks: Set<Character> = ["ー", "〜", "～", "ッ", "っ", "！", "？", "!", "?", "…", "・", "、", "。", "♥", "♡", "♪"]
        let core = Array(text.filter { !marks.contains($0) && !$0.isWhitespace })
        guard !core.isEmpty, core.count <= 8 else { return false }
        if core.allSatisfy(isKatakana) { return true }
        guard core.allSatisfy(isHiragana) else { return false }
        if core.count <= 2 { return true }
        let half = core.count / 2
        return core.count % 2 == 0 && Array(core[..<half]) == Array(core[half...])
    }

    /// Whether a block should try the local dictionary first (and fall back to
    /// sentence translation on miss), covering both free sound effects and
    /// boxed katakana sound words such as シャコーン, シーン, ガタッ or ドキドキ,
    /// without misclassifying ordinary loanwords like コーヒー！！ in dialogue.
    static func prefersDictionaryLookup(_ text: String, isSoundEffect: Bool, language: MangaTextLanguage) -> Bool {
        guard language == .japanese else { return false }
        if isSoundEffect { return true }
        let trailingPunct: Set<Character> = ["！", "？", "!", "?", "…"]
        let trimmed = Array(text.filter { !$0.isWhitespace }).reversed().drop(while: { trailingPunct.contains($0) }).reversed()
        let stem = Array(trimmed)
        let allowedMarks: Set<Character> = ["ー", "〜", "～", "ッ"]
        let core = stem.filter { !allowedMarks.contains($0) }
        guard core.count >= 2, core.count <= 7, core.allSatisfy(isKatakana) else { return false }
        if stem.contains("〜") || stem.contains("～") { return true }
        if stem.last == "ッ" { return true }
        if stem.count >= 3, stem[stem.count - 2] == "ー", stem[stem.count - 1] == "ン" { return true }
        if core.count >= 3, Set(core).count == 1 { return true }
        let half = core.count / 2
        return core.count >= 4 && core.count % 2 == 0 && Array(core[..<half]) == Array(core[half...])
    }

    static func isHiragana(_ character: Character) -> Bool {
        character.unicodeScalars.allSatisfy { (0x3041 ... 0x309F).contains($0.value) }
    }

    static func isKatakana(_ character: Character) -> Bool {
        character.unicodeScalars.allSatisfy {
            (0x30A0 ... 0x30FF).contains($0.value) || (0x31F0 ... 0x31FF).contains($0.value)
        }
    }

    /// A small ッ read as a full-size ツ at the end of a short katakana sound
    /// (ガタツ → ガタッ, ビクツ！ → ビクッ！). Only for sound effects: シャツ in a
    /// balloon is a shirt.
    static func repairedSoundEffect(_ text: String) -> String {
        var characters = Array(text)
        let trailingMarks: Set<Character> = ["！", "？", "!", "?", "…", "ー"]
        var end = characters.count
        while end > 0, trailingMarks.contains(characters[end - 1]) { end -= 1 }
        guard end >= 2, characters[end - 1] == "ツ" else { return text }
        let stem = characters[..<(end - 1)]
        guard (1 ... 3).contains(stem.count), stem.allSatisfy(isKatakana), !stem.contains("ー") else {
            return text
        }
        characters[end - 1] = "ッ"
        return String(characters)
    }

    /// The form a sound effect is looked up by: its marks dropped and a
    /// run folded to the doubled form dictionaries list (ドドドド → ドド,
    /// ガタガタガタ → ガタガタ; ガタガタ stays).
    static func soundEffectLookupForm(_ text: String) -> String {
        let marks: Set<Character> = ["〜", "～", "！", "？", "!", "?", "…", "・", "、", "。", "♥", "♡", "♪"]
        let core = String(text.filter { !marks.contains($0) && !$0.isWhitespace })
            .replacingOccurrences(of: "ー{2,}", with: "ー", options: .regularExpression)
        let characters = Array(core)
        if characters.count >= 3, Set(characters).count == 1 {
            return String(characters.prefix(2))
        }
        if characters.count >= 6 {
            for unit in 2 ... characters.count / 3 where characters.count % unit == 0 {
                let head = Array(characters[..<unit])
                let repeated = stride(from: 0, to: characters.count, by: unit).allSatisfy {
                    Array(characters[$0 ..< $0 + unit]) == head
                }
                if repeated { return String(head + head) }
            }
        }
        return core
    }

    /// Page numbers, running heads and scan watermarks: not worth a card.
    /// - Parameter bounds: the text in page pixels.
    static func isPageFurniture(
        _ text: String,
        bounds: MangaPixelRect,
        pageWidth: Int,
        pageHeight: Int
    ) -> Bool {
        let lower = text.lowercased()
        if lower.contains("http") || lower.contains("www.") || lower.contains(".com")
            || lower.contains(".net") || lower.contains(".org")
        {
            return true
        }
        // 2.6.0: an editor's note set in the margin (※CABG=…) beside the
        // panels, within 15% of an edge. Live Text reads the mark as ※, ^,
        // ＾, * or ＊.
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if let mark = trimmed.first, "※^＾*＊".contains(mark) {
            let noteBandY = Double(pageHeight) * 0.15
            let noteBandX = Double(pageWidth) * 0.15
            if Double(bounds.maxY) >= Double(pageHeight) - noteBandY || Double(bounds.minY) <= noteBandY
                || Double(bounds.minX) <= noteBandX || Double(bounds.maxX) >= Double(pageWidth) - noteBandX
            {
                return true
            }
        }
        // 2.6.0: a page number set between dashes or in brackets (—48—,
        // ー13ー, (12)) is a number too.
        let dressing: Set<Character> = [
            "-", "－", "—", "―", "‐", "−", "–", "ー", "一", "(", ")", "（", "）", "・", ".", "．", "·", "~", "～",
        ]
        let digits = text.filter { !$0.isWhitespace && !dressing.contains($0) }
        let isNumber = !digits.isEmpty && digits.count <= 4
            && digits.allSatisfy { $0.isNumber || "０１２３４５６７８９".contains($0) }
        guard isNumber else { return false }
        let band = Double(pageHeight) * 0.08
        let sideBand = Double(pageWidth) * 0.08
        return Double(bounds.maxY) >= Double(pageHeight) - band
            || Double(bounds.minY) <= band
            || Double(bounds.minX) <= sideBand
            || Double(bounds.maxX) >= Double(pageWidth) - sideBand
    }

    /// Whether a reading opens with a chapter number (2.6.0), so a page
    /// translation leaves the chapter title out (a tap still reads it): 第
    /// and a number (Arabic, full-width or kanji) and 話, 回 or 章, not
    /// followed by hiragana (第2回の会議 is speech); or エピ and a number
    /// within the next four characters (エピソード6). Spaces are ignored.
    static func isChapterHeading(_ text: String) -> Bool {
        let compact = text.filter { !$0.isWhitespace }
        let numerals = "0123456789０１２３４５６７８９一二三四五六七八九十百〇"
        if compact.hasPrefix("第") {
            let rest = compact.dropFirst()
            let number = rest.prefix { numerals.contains($0) }
            let after = rest.dropFirst(number.count)
            guard !number.isEmpty, let mark = after.first, "話回章".contains(mark) else { return false }
            guard let next = after.dropFirst().first else { return true }
            return !next.unicodeScalars.allSatisfy { (0x3041...0x309F).contains($0.value) }
        }
        // エピソード6, also as Live Text misreads it (エピンド6): エピ and a
        // number within the next four characters.
        if compact.hasPrefix("エピ") {
            return compact.dropFirst(2).prefix(4).contains { numerals.contains($0) }
        }
        return false
    }

    /// The order the blocks of a page are read in: bands from top to bottom
    /// (a block joins a band when its centre lies inside it), right to left
    /// within a band for a right-to-left book. Returns indices into `rects`.
    static func readingOrder(_ rects: [MangaPixelRect], rightToLeft: Bool) -> [Int] {
        let byTop = rects.indices.sorted {
            rects[$0].minY != rects[$1].minY ? rects[$0].minY < rects[$1].minY : $0 < $1
        }
        var bands: [(minY: Int, maxY: Int, members: [Int])] = []
        for index in byTop {
            let rect = rects[index]
            let center = Int(rect.centerY)
            if let bandIndex = bands.lastIndex(where: { center >= $0.minY && center <= $0.maxY }) {
                bands[bandIndex].members.append(index)
                bands[bandIndex].maxY = max(bands[bandIndex].maxY, rect.maxY)
            } else {
                bands.append((rect.minY, rect.maxY, [index]))
            }
        }
        return bands.flatMap { band in
            band.members.sorted {
                let a = rects[$0].centerX
                let b = rects[$1].centerX
                if a != b { return rightToLeft ? a > b : a < b }
                return $0 < $1
            }
        }
    }

    /// The tapped block with the two before it and the one after, in reading
    /// order, as the translation's context; nil when there are none.
    static func context(around index: Int, texts: [String?]) -> String? {
        guard texts.indices.contains(index) else { return nil }
        var parts: [String] = []
        for offset in [-2, -1, 0, 1] {
            let position = index + offset
            guard texts.indices.contains(position),
                  let text = texts[position]?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !text.isEmpty
            else { continue }
            parts.append(text)
        }
        guard parts.count > 1 else { return nil }
        return parts.joined(separator: "\n")
    }
}

// MARK: - Whole-page readings worth erasing and translating (2.5.0 review)

extension MangaTextPolicy {
    /// Whether a reading of one block found on a whole page is text worth
    /// erasing and translating, or a face, a hand or a sheet the geometry
    /// took for a box and the recogniser read as noise (「2」「HESS」「こう.」
    /// 「パ。」). Judged by scalar; punctuation, marks and spaces are left
    /// out, except that ASCII punctuation other than ! and ? counts as
    /// noise. `languageTag` is the source language's tag (ja, en, zh-Hans):
    ///
    /// - Japanese: at least two kana or kanji, making up 60% or more of
    ///   the rest, and when there are only two, nothing Latin and no ASCII
    ///   punctuation beside them (こう. is not dialogue, はい！ is).
    /// - English: a word of at least three Latin letters.
    /// - Chinese: at least two Han characters.
    /// - Unknown (nil or another tag): any of the three.
    ///
    /// The same rule runs on Android (`MangaTextPolicy.isPlausiblePageText`)
    /// against `shared/parity/manga_text.json`.
    static func isPlausiblePageText(_ text: String, languageTag: String?) -> Bool {
        let tag = languageTag?.lowercased() ?? ""
        var letters = 0
        var han = 0
        var others = 0
        var noise = 0
        var run = 0
        var longestWord = 0
        for scalar in text.unicodeScalars {
            let value = scalar.value
            let latin = (0x41 ... 0x5A).contains(value) || (0x61 ... 0x7A).contains(value)
            run = latin ? run + 1 : 0
            longestWord = max(longestWord, run)
            switch pageTextClass(value) {
            case .space, .mark:
                break
            case .kana:
                letters += 1
            case .kanji:
                letters += 1
                han += 1
            case .noise:
                others += 1
                noise += 1
            case .other:
                others += 1
            }
        }
        let japanese = letters >= 2 && letters * 5 >= (letters + others) * 3 && (letters >= 3 || noise == 0)
        let english = longestWord >= 3
        let chinese = han >= 2
        if tag.hasPrefix("ja") { return japanese }
        if tag.hasPrefix("en") { return english }
        if tag.hasPrefix("zh") { return chinese }
        return japanese || english || chinese
    }

    private enum PageTextClass {
        case space, mark, kana, kanji, noise, other
    }

    /// What one scalar of a page reading is, for `isPlausiblePageText`.
    private static func pageTextClass(_ value: UInt32) -> PageTextClass {
        switch value {
        case 0 ... 0x20, 0x85, 0xA0, 0x1680, 0x2000 ... 0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000:
            return .space
        case 0x21, 0x3F:
            return .mark
        case 0x41 ... 0x5A, 0x61 ... 0x7A, 0xFF21 ... 0xFF3A, 0xFF41 ... 0xFF5A:
            return .noise
        case 0x22 ... 0x2F, 0x3A ... 0x40, 0x5B ... 0x60, 0x7B ... 0x7E:
            return .noise
        case 0x3005, 0x3006, 0x3007, 0x3400 ... 0x4DBF, 0x4E00 ... 0x9FFF, 0xF900 ... 0xFAFF, 0x20000 ... 0x2FFFF:
            return value == 0x3005 || value == 0x3006 || value == 0x3007 ? .kana : .kanji
        case 0x3041 ... 0x3096, 0x309D ... 0x309F, 0x30A1 ... 0x30FA, 0x30FD ... 0x30FF, 0x31F0 ... 0x31FF,
             0xFF66 ... 0xFF6F, 0xFF71 ... 0xFF9D:
            return .kana
        case 0xA1 ... 0xBF, 0xD7, 0xF7, 0x2010 ... 0x205E, 0x2190 ... 0x2BFF, 0x3001 ... 0x3004, 0x3008 ... 0x303F,
             0x3099 ... 0x309C, 0x30A0, 0x30FB, 0x30FC, 0xFE10 ... 0xFE1F, 0xFE30 ... 0xFE4F,
             0xFF01 ... 0xFF0F, 0xFF1A ... 0xFF20, 0xFF3B ... 0xFF40, 0xFF5B ... 0xFF65, 0xFF70, 0xFF9E, 0xFF9F,
             0x1F000 ... 0x1FAFF:
            return .mark
        default:
            return .other
        }
    }
}

#if os(iOS)
// LanguageCode is not part of the host suites that compile this file
// (scripts/safe_ios_validation.py manga-text, manga-reader); the rule itself
// is checked there through `isPlausiblePageText(_:languageTag:)`.
extension MangaTextPolicy {
    /// `isPlausiblePageText(_:languageTag:)` for the book's source language
    /// (nil when not known).
    static func isPlausiblePageText(_ text: String, language: LanguageCode?) -> Bool {
        isPlausiblePageText(text, languageTag: language?.rawValue)
    }
}
#endif

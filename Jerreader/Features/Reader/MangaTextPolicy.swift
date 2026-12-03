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
            for (from, to) in [
                ("\n", ""), (" ", ""), ("\u{3000}", ""), ("...", "…"),
                ("‼", "！！"), ("⁉", "！？"), ("⁈", "？！"),
                ("!", "！"), ("?", "？"), ("(", "（"), (")", "）"),
            ] {
                text = text.replacingOccurrences(of: from, with: to)
            }
            text = text.replacingOccurrences(of: "・{2,}", with: "…", options: .regularExpression)
            // A lone middle dot that does not join two words is a squeezed ellipsis.
            text = text.replacingOccurrences(
                of: "・(?![\\p{Han}\\p{Hiragana}\\p{Katakana}A-Za-z])",
                with: "…",
                options: .regularExpression
            )
            text = text.replacingOccurrences(of: "…{2,}", with: "……", options: .regularExpression)
            return text
        }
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
        let digits = text.filter { !$0.isWhitespace && $0 != "-" && $0 != "－" }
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

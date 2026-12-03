import Foundation

/// 本章还剩约 N 分钟 (2.1.0, EPUB only): the reader's own pace so far, applied
/// to what is left of the chapter.
///
/// Mirrors shared/src/commonMain/kotlin/com/jerreader/shared/learning/ReadingProgressHints.kt;
/// checked against shared/parity/chapter_estimate.json.
enum ChapterTimeEstimatePolicy {
    static let minimumReadingSeconds: Double = 600
    static let minimumProgression = 0.02
    static let maximumMinutes = 120
    static let underOneMinuteSeconds: Double = 30

    /// Whole minutes left, 0 for under half a minute, or nil when the pace is
    /// not known well enough, the chapter end is unknown, or the position is
    /// already past it.
    static func minutes(readingSeconds: Double, progression: Double, chapterEnd: Double?) -> Int? {
        guard let chapterEnd, readingSeconds.isFinite, progression.isFinite, chapterEnd.isFinite,
              readingSeconds >= minimumReadingSeconds, progression >= minimumProgression,
              chapterEnd >= progression
        else { return nil }
        let remainingSeconds = (chapterEnd - progression) * readingSeconds / progression
        if remainingSeconds < underOneMinuteSeconds { return 0 }
        let minutes = max(1, (remainingSeconds / 60 + 0.5).rounded(.down))
        guard minutes <= Double(maximumMinutes) else { return nil }
        return Int(minutes)
    }

    static func text(minutes: Int?) -> String? {
        guard let minutes else { return nil }
        return minutes <= 0 ? "本章还剩不到 1 分钟" : "本章还剩约 \(minutes) 分钟"
    }

    static func text(readingSeconds: Double, progression: Double, chapterEnd: Double?) -> String? {
        text(minutes: minutes(readingSeconds: readingSeconds, progression: progression, chapterEnd: chapterEnd))
    }

    /// Where the shelf finds the chapter end the reader last saw for a book.
    static func chapterEndKey(bookID: UUID) -> String {
        "reader.chapterEnd.\(bookID.uuidString)"
    }
}

/// 「第 N 次查 · 上次 MM-dd」 on the lookup card and on a one-word translation
/// card. N counts this lookup; the previous date must be read before this
/// lookup is recorded. Checked against shared/parity/lookup_hint.json.
enum LookupHintPolicy {
    static let minimumHintCount = 2
    static let primaryAddToVocabularyCount = 3

    static func hint(
        lookupCount: Int,
        previousLookupAt: Date?,
        now: Date = Date(),
        calendar: Calendar = .current
    ) -> String? {
        guard lookupCount >= minimumHintCount else { return nil }
        let count = "第 \(lookupCount) 次查"
        guard let previousLookupAt else { return count }
        var calendar = calendar
        if calendar.identifier != .gregorian {
            let timeZone = calendar.timeZone
            calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = timeZone
        }
        let previousDay = calendar.startOfDay(for: previousLookupAt)
        let today = calendar.startOfDay(for: now)
        let days = calendar.dateComponents([.day], from: previousDay, to: today).day
        let label: String
        switch days {
        case 0:
            label = "今天"
        case 1:
            label = "昨天"
        default:
            let parts = calendar.dateComponents([.year, .month, .day], from: previousLookupAt)
            let year = parts.year ?? 0
            let month = parts.month ?? 0
            let day = parts.day ?? 0
            label = year == calendar.component(.year, from: now)
                ? String(format: "%02d-%02d", month, day)
                : String(format: "%04d-%02d-%02d", year, month, day)
        }
        return count + " · 上次 " + label
    }

    /// From the third lookup 「加入生词本」 is the card's solid button.
    static func addToVocabularyIsPrimary(lookupCount: Int) -> Bool {
        lookupCount >= primaryAddToVocabularyCount
    }
}

/// The red dot on the reading-companion button when a book is opened. A book
/// reopened within six hours does not light it; finishing a chapter still
/// does, elsewhere. Checked against shared/parity/companion_dot.json.
enum ReaderCompanionDotPolicy {
    static let minimumProgress = 0.01
    static let quietHours = 6
    private static let quietInterval = TimeInterval(quietHours * 60 * 60)

    /// `lastOpenedAt` is the previous open, read before this open is recorded;
    /// nil means never, which counts as long ago. A time in the future, after
    /// a clock change, counts as recent.
    static func showsDot(progress: Double, lastOpenedAt: Date?, now: Date = Date()) -> Bool {
        guard progress > minimumProgress else { return false }
        guard let lastOpenedAt else { return true }
        return now.timeIntervalSince(lastOpenedAt) >= quietInterval
    }
}

/// Whether a card's source text is one word that 加入生词本 (and a one-word
/// card's lookup count) may take, and the term it is saved under (2.2.2 §6.5).
///
/// Mirrors shared/src/commonMain/kotlin/com/jerreader/shared/learning/VocabularyCandidate.kt;
/// both are checked against shared/parity/word_eligibility.json. Characters
/// are named by code point rather than by regex script classes, so the two
/// platforms agree whatever Unicode version their regex engines carry.
///
/// - The text is normalized as `TranslationCacheStore.normalizedText` does
///   (line breaks, runs of white space, trimmed, NFC), so a decomposed accent
///   or a combining dakuten counts as the letter it composes into, and the
///   term is that normalized text.
/// - English: letters (and their combining marks), joined by single `'`, `’`
///   or `-` inside the word; at most `maximumCharacters` characters.
/// - Japanese: kanji, kana, ー, 々, 〆, the iteration marks ゝゞヽヾ, the
///   combining (semi-)voiced marks after a letter; at least one kanji or kana
///   letter, so 「ー」「々」 alone are not words; no punctuation such as 「・」;
///   at most `maximumCJKCharacters` characters.
/// - Simplified Chinese: hanzi (with 々 and 〇); at most `maximumCJKCharacters`.
/// - Kanji may carry an ideographic variation selector. Half-width katakana,
///   the spacing voiced marks ゛゜ and the Kangxi radicals are not taken.
enum ReaderVocabularyCandidate {
    static let maximumCharacters = 48
    static let maximumCJKCharacters = 8

    static func term(
        from text: String,
        language: LanguageCode?
    ) -> String? {
        guard let language else { return nil }
        let value = normalized(text)
        guard !value.isEmpty, value.count <= maximumCharacters else { return nil }
        let scalars = value.unicodeScalars.map(\.value)
        let accepted: Bool
        switch language {
        case .english:
            accepted = isLetterWord(value.unicodeScalars)
        case .japanese:
            accepted = value.count <= maximumCJKCharacters && isJapaneseWord(scalars)
        case .simplifiedChinese:
            accepted = value.count <= maximumCJKCharacters && isChineseWord(scalars)
        }
        return accepted ? value : nil
    }

    /// `TranslationCacheStore.normalizedText`, repeated here so this file
    /// builds on its own in the host suite.
    private static func normalized(_ text: String) -> String {
        text
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .precomposedStringWithCanonicalMapping
    }

    private static func isLetterWord(_ scalars: String.UnicodeScalarView) -> Bool {
        guard let first = scalars.first, isLetter(first) else { return false }
        var afterJoiner = false
        for scalar in scalars {
            if isLetter(scalar) || isMark(scalar) {
                afterJoiner = false
            } else if wordJoiners.contains(scalar.value) {
                if afterJoiner { return false }
                afterJoiner = true
            } else {
                return false
            }
        }
        return !afterJoiner
    }

    private static func isJapaneseWord(_ scalars: [UInt32]) -> Bool {
        var hasLetter = false
        for (index, scalar) in scalars.enumerated() {
            if isIdeograph(scalar) || isKanaLetter(scalar) || scalar == closingMark || scalar == ideographicZero {
                hasLetter = true
            } else if scalar == iterationMark || scalar == prolongedSoundMark || kanaIterationMarks.contains(scalar) {
                continue
            } else if index > 0, combiningKanaMarks.contains(scalar) || isVariationSelector(scalar) {
                continue
            } else {
                return false
            }
        }
        return hasLetter
    }

    private static func isChineseWord(_ scalars: [UInt32]) -> Bool {
        var hasLetter = false
        for (index, scalar) in scalars.enumerated() {
            if isIdeograph(scalar) || scalar == ideographicZero {
                hasLetter = true
            } else if scalar == iterationMark {
                continue
            } else if index > 0, isVariationSelector(scalar) {
                continue
            } else {
                return false
            }
        }
        return hasLetter
    }

    /// A letter of the Basic Multilingual Plane (Lu, Ll, Lt, Lm, Lo), as
    /// Kotlin's `Char.isLetter()`.
    private static func isLetter(_ scalar: Unicode.Scalar) -> Bool {
        guard scalar.value <= 0xFFFF else { return false }
        switch scalar.properties.generalCategory {
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter:
            return true
        default:
            return false
        }
    }

    /// A combining mark of the Basic Multilingual Plane (Mn, Mc, Me).
    private static func isMark(_ scalar: Unicode.Scalar) -> Bool {
        guard scalar.value <= 0xFFFF else { return false }
        switch scalar.properties.generalCategory {
        case .nonspacingMark, .spacingMark, .enclosingMark:
            return true
        default:
            return false
        }
    }

    private static func isIdeograph(_ scalar: UInt32) -> Bool {
        ideographRanges.contains { $0.contains(scalar) }
    }

    private static func isKanaLetter(_ scalar: UInt32) -> Bool {
        kanaLetterRanges.contains { $0.contains(scalar) }
    }

    private static let ideographRanges: [ClosedRange<UInt32>] = [
        0x3400 ... 0x4DBF, // Extension A
        0x4E00 ... 0x9FFF, // Unified Ideographs
        0xF900 ... 0xFAFF, // Compatibility Ideographs
        0x20000 ... 0x2FA1F, // Extensions B–F, I and the compatibility supplement
        0x30000 ... 0x323AF, // Extensions G and H
    ]

    private static let kanaLetterRanges: [ClosedRange<UInt32>] = [
        0x3041 ... 0x3096, // Hiragana
        0x309F ... 0x309F, // ゟ
        0x30A1 ... 0x30FA, // Katakana, ヵ and ヶ among them
        0x30FF ... 0x30FF, // ヿ
        0x31F0 ... 0x31FF, // Small katakana for Ainu
    ]

    private static func isVariationSelector(_ scalar: UInt32) -> Bool {
        (0xFE00 ... 0xFE0F as ClosedRange<UInt32>).contains(scalar)
            || (0xE0100 ... 0xE01EF as ClosedRange<UInt32>).contains(scalar)
    }

    private static let wordJoiners: Set<UInt32> = [0x27, 0x2019, 0x2D] // ' ’ -
    private static let kanaIterationMarks: Set<UInt32> = [0x309D, 0x309E, 0x30FD, 0x30FE]
    private static let combiningKanaMarks: Set<UInt32> = [0x3099, 0x309A]
    private static let iterationMark: UInt32 = 0x3005 // 々
    private static let closingMark: UInt32 = 0x3006 // 〆
    private static let ideographicZero: UInt32 = 0x3007 // 〇
    private static let prolongedSoundMark: UInt32 = 0x30FC // ー
}

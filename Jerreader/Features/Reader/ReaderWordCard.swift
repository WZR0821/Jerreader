import CoreGraphics
import Foundation

/// What the word window (2.10.0 SPEC 2.3, 轻点词) shows of a dictionary answer:
/// the headword (a Japanese word in its dictionary form), its reading and part
/// of speech, and one or two core meanings. Pure, so it is unit tested;
/// Android's card picks the same way.
struct ReaderWordCardContent: Equatable, Sendable {
    let headword: String
    let reading: String?
    let partOfSpeech: String?
    let meanings: [String]

    /// The most meanings the card shows.
    static let meaningLimit = 2
    /// One meaning is cut to this many characters (an ellipsis closes it).
    static let meaningMaximumLength = 72

    init(_ explanation: WordExplanation) {
        let surface = Self.collapsed(explanation.surfaceForm)
        let lemma = explanation.lemma.map(Self.collapsed) ?? ""
        let headword = explanation.language == .japanese && !lemma.isEmpty ? lemma : surface
        self.headword = headword
        let reading = explanation.reading.map(Self.collapsed) ?? ""
        // A kana headword is its own reading: say it once.
        self.reading = reading.isEmpty || reading == headword ? nil : reading
        let partOfSpeech = explanation.partOfSpeech.map(Self.collapsed) ?? ""
        self.partOfSpeech = partOfSpeech.isEmpty ? nil : partOfSpeech
        self.meanings = Self.coreMeanings(explanation.definitions)
    }

    /// The first `limit` different, non-empty definitions, line breaks turned
    /// into spaces, each cut to `maximumLength` characters.
    static func coreMeanings(
        _ definitions: [String],
        limit: Int = meaningLimit,
        maximumLength: Int = meaningMaximumLength
    ) -> [String] {
        var seen = Set<String>()
        var meanings: [String] = []
        for definition in definitions {
            let text = collapsed(definition)
            guard !text.isEmpty, seen.insert(text).inserted else { continue }
            if text.count > maximumLength {
                meanings.append(String(text.prefix(max(maximumLength - 1, 1))) + "…")
            } else {
                meanings.append(text)
            }
            if meanings.count >= limit { break }
        }
        return meanings
    }

    /// The meanings as the card's text: one is shown as it is, two are numbered.
    var meaningsText: String {
        guard meanings.count > 1 else { return meanings.first ?? "" }
        return meanings.enumerated()
            .map { "\($0.offset + 1). \($0.element)" }
            .joined(separator: "\n")
    }

    private static func collapsed(_ text: String) -> String {
        text.split(whereSeparator: { $0.isWhitespace || $0.isNewline })
            .joined(separator: " ")
    }
}

/// Which word windows have counted their lookup. A window counts its word
/// once, when it first shows an answer; going on to 详细 does not count it
/// again (the lookup page is told, `ReaderWordWindowRecord.countedLookup`).
struct ReaderWordWindowLedger: Sendable {
    private var recorded: Set<UUID> = []

    /// True the first time `windowID` asks, false after.
    mutating func claim(_ windowID: UUID) -> Bool {
        recorded.insert(windowID).inserted
    }

    /// True when `phase` is an answer the window has not counted yet. Only a
    /// found word is counted; "not found" counts nothing, and 详细 then lets
    /// the lookup page count it.
    mutating func claimLookup(phase: ReaderWordWindowState.Phase, window windowID: UUID) -> Bool {
        guard case .loaded = phase else { return false }
        return claim(windowID)
    }

    func hasRecorded(_ windowID: UUID) -> Bool {
        recorded.contains(windowID)
    }
}

/// What a window's lookup was counted under, kept for 加入生词本 and for 详细.
struct ReaderWordWindowRecord: Equatable, Sendable {
    let windowID: UUID
    /// The lookup key the word was counted under.
    let key: String
    /// 第 N 次查 · … the lookup page shows when it does not count again.
    let hint: String?

    /// The lookup page's "this word is counted already" note for the window
    /// that is on screen; nil when another window (or none) was counted.
    func countedLookup(forWindow id: UUID?) -> CardCountedLookup? {
        guard let id, id == windowID else { return nil }
        return CardCountedLookup(key: key, hint: hint)
    }
}

/// The word window as the view model holds it.
struct ReaderWordWindowState: Equatable {
    enum Phase: Equatable {
        case loading
        case loaded(ReaderWordCardContent)
        /// The local dictionaries have no entry (or there is no language to
        /// look in): the card says so and offers 详细. Nothing was asked of
        /// the network, so there is no waiting state to get stuck in.
        case notFound

        /// The card's state once the local dictionaries have answered.
        static func resolve(localAnswer: WordExplanation?) -> Phase {
            guard let explanation = localAnswer else { return .notFound }
            let content = ReaderWordCardContent(explanation)
            // An entry without a meaning says no more than no entry.
            return content.meanings.isEmpty ? .notFound : .loaded(content)
        }
    }

    /// What the card says when `phase` is `.notFound`.
    static let notFoundMessage = "本地词典里没有这个词"

    let id: UUID
    /// What was tapped.
    let word: String
    /// The tapped sentence, saved with the word.
    let context: String
    let language: LanguageCode?
    let locatorJSON: String?
    /// Window coordinates, as the translation card's.
    let selectionFrame: CGRect?
    let focusFrame: CGRect?
    var phase: Phase = .loading
    var isInVocabulary = false
    /// 上次：意思 · 原句 (R3 第一组补齐): a word being learned, met before in another sentence.
    var previousLine: String?
    /// 本句里：… , the word's meaning in this sentence, from one plain-text AI call; nil when none was made.
    var senseLine: String?
    /// 中日同形异义: the word's 整理 item is marked so.
    var isHomograph = false

    var content: ReaderWordCardContent? {
        if case let .loaded(content) = phase { return content }
        return nil
    }
}

/// What the word window's fixed action row is (2.10.0 R2, R1-窗口-4; Android's
/// `ReaderWordWindowFooter` is the same): 发音 · 加入生词本 · 详细 sit in one
/// row 44 high under the meanings, which scroll above it, so that 详细 is never
/// pushed below the fold by a long meaning. The window's height cap is raised
/// by the row (`ReaderWindowPlacement.Input.footerHeight`), which leaves the
/// body as many lines as it had without the row.
enum ReaderWordWindowFooter {
    /// The row's height: the touch target, and the extra height the window may have.
    static let height: CGFloat = 44

    /// Not while the dictionary is still being asked: there is nothing to
    /// pronounce, save or open yet.
    static func isOffered(_ phase: ReaderWordWindowState.Phase) -> Bool {
        if case .loading = phase { return false }
        return true
    }
}

import Foundation

// 2.5.0 整页翻译: a comic page's text goes to a model as numbered lines,
// `[n] 原文`, and comes back as `[n] 译文`, one per balloon or caption.
//
// Mirrors shared/src/commonMain/kotlin/com/jerreader/shared/translation/MangaPageTranslationProtocol.kt;
// both are checked against shared/parity/page_translation_protocol.json
// (iOS: scripts/test_page_translation_protocol.swift).
//
// The single-text `translate` is not used for this: it folds line breaks into
// spaces and stops at 2,000 characters. Unlike Screenreader's numbered lines
// (`NumberedLines.folded`), a tag the model leaves empty is never folded into
// the block before it: every balloon keeps its own place, and an empty or
// missing tag keeps its original text.

/// One piece of text on a comic page, in reading order.
struct MangaPageTextBlock: Equatable, Sendable {
    /// Unique on the page, from 1; the tag the model answers under.
    let number: Int
    /// The text after the reader's corrections. Line breaks inside it are
    /// mechanical wraps (columns of vertical text) and are joined.
    let text: String
    /// Vertical writing. Not sent: only the layout uses it.
    let isVertical: Bool
    /// A narration box or caption rather than a speech balloon.
    let isCaption: Bool

    init(number: Int, text: String, isVertical: Bool = false, isCaption: Bool = false) {
        self.number = number
        self.text = text
        self.isVertical = isVertical
        self.isCaption = isCaption
    }
}

/// Text before a request, sent so the model understands it and keeps the
/// names and forms of address it already used; never translated again.
struct MangaPageContextLine: Equatable, Sendable {
    let text: String
    /// Its translation, when there is one.
    let translation: String?

    init(text: String, translation: String? = nil) {
        self.text = text
        self.translation = translation
    }
}

/// A page to translate.
struct MangaPageTranslationInput: Equatable, Sendable {
    let blocks: [MangaPageTextBlock]
    let sourceLanguage: LanguageCode
    let targetLanguage: LanguageCode
    // Legacy local metadata. The request must never include either field.
    let bookTitle: String?
    let previousPageTail: [MangaPageContextLine]

    init(
        blocks: [MangaPageTextBlock],
        sourceLanguage: LanguageCode,
        targetLanguage: LanguageCode,
        bookTitle: String? = nil,
        previousPageTail: [MangaPageContextLine] = []
    ) {
        self.blocks = blocks
        self.sourceLanguage = sourceLanguage
        self.targetLanguage = targetLanguage
        self.bookTitle = bookTitle
        self.previousPageTail = previousPageTail
    }
}

/// One request of a page translation, as sent to a model. Its lines are
/// tagged from `[1]` in every request, however far into the page it starts:
/// models tend to number from 1, and a follow-up that began at `[4]` could
/// come back renumbered and be paired wrongly.
struct MangaPageTranslationRequest: Equatable, Sendable {
    let systemInstruction: String
    let userContent: String
    /// The blocks' own numbers in request order: tag `[i]` is `numbers[i - 1]`.
    let numbers: [Int]

    /// The tags the answer should use, `1 ... numbers.count`.
    var tags: [Int] { numbers.indices.map { $0 + 1 } }

    /// The block number of tag `tag`, nil for a tag that was not sent.
    func blockNumber(ofTag tag: Int) -> Int? {
        tag >= 1 && tag <= numbers.count ? numbers[tag - 1] : nil
    }
}

/// A block's translation.
struct MangaPageBlockTranslation: Equatable, Sendable {
    let number: Int
    let text: String
}

/// What one answer of the model gave for the numbers it was asked.
struct MangaPageParseResult: Equatable, Sendable {
    /// Number → translation, for the numbers that came back with text.
    var translations: [Int: String]
    /// The numbers that came back with their tag, empty ones included, in
    /// request order. A tag still being written when the answer was cut is
    /// not counted.
    var tagged: [Int]
    /// The numbers that keep their original text, in request order. After a
    /// cut answer only those before the cut; the rest are `remaining`.
    var missing: [Int]
    /// Whether enough tags came back (seven in ten) to trust the pairing.
    /// After a cut answer only the part before the cut counts.
    var followsFormat: Bool
    /// After a cut answer: the numbers to ask for again, in request order.
    var remaining: [Int]
    /// How many numbers were finished (with or without text) before any cut.
    var completedCount: Int
}

/// How a page is sent: what the confirmation says before the first page.
struct MangaPageTranslationPlan: Equatable, Sendable {
    enum Mode: String, Equatable, Sendable {
        /// The whole page in numbered requests (a model called directly, the ChatGPT plan).
        case wholePage
        /// One request per block (the AI 代理, a system translator).
        case perBlock
    }

    let mode: Mode
    /// Requests at the least; a retry or a cut answer's follow-up adds more.
    let requestCount: Int
    let blockCount: Int
    /// Characters sent as source text (Unicode scalars), context not counted.
    let characterCount: Int
}

/// A translated page.
struct MangaPageTranslationResult: Equatable, Sendable {
    /// Number → translation for every block that got one.
    let translations: [Int: String]
    /// Blocks that keep their original text, in reading order.
    let missing: [Int]
    /// Requests sent.
    let requestCount: Int
    let providerIdentifier: String
    let providerVersion: String
    /// Nil when every request went through. Otherwise the failure that
    /// stopped the page after some blocks were translated (a later batch cut,
    /// out of format or refused, a plan or balance used up between blocks),
    /// or the last failure of a block sent alone: `translations` keeps what
    /// was done and `missing` the rest. With nothing translated the
    /// translation throws instead.
    var failure: Error? = nil

    static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.translations == rhs.translations && lhs.missing == rhs.missing
            && lhs.requestCount == rhs.requestCount && lhs.providerIdentifier == rhs.providerIdentifier
            && lhs.providerVersion == rhs.providerVersion
            && MangaPageTranslationPolicy.sameFailure(lhs.failure, rhs.failure)
    }
}

/// What `MangaPageTranslationRunner` gives back before the service adds who answered.
struct MangaPageTranslationOutcome: Equatable, Sendable {
    let translations: [Int: String]
    let missing: [Int]
    let requestCount: Int
    /// See `MangaPageTranslationResult.failure`.
    var failure: Error? = nil

    func result(providerIdentifier: String, providerVersion: String) -> MangaPageTranslationResult {
        MangaPageTranslationResult(
            translations: translations,
            missing: missing,
            requestCount: requestCount,
            providerIdentifier: providerIdentifier,
            providerVersion: providerVersion,
            failure: failure
        )
    }

    static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.translations == rhs.translations && lhs.missing == rhs.missing && lhs.requestCount == rhs.requestCount
            && MangaPageTranslationPolicy.sameFailure(lhs.failure, rhs.failure)
    }
}

/// One answer of the model to one request.
struct MangaPageBatchAnswer: Equatable, Sendable {
    let text: String
    /// The answer stopped before its end (a length limit, a dropped stream)
    /// after some text had arrived.
    let cutShort: Bool

    init(text: String, cutShort: Bool = false) {
        self.text = text
        self.cutShort = cutShort
    }
}

/// Failures of a page translation that are not the service's own.
enum MangaPageTranslationError: LocalizedError, Equatable, Sendable {
    /// Fewer than seven in ten numbers came back, even after one more try;
    /// trying again may help.
    case formatMismatch
    /// The answer was cut before its first block was finished, so asking
    /// again for the same blocks would be cut the same way.
    case cutShort

    var errorDescription: String? {
        switch self {
        case .formatMismatch:
            return "模型没有按编号返回这一页的译文，请重试。"
        case .cutShort:
            return "这一页的译文被截断了，请重试或换一个模型。"
        }
    }
}

/// Gets every block whose translation is in; see `MangaPageTranslationRunner`.
typealias MangaPagePartialHandler = @Sendable ([MangaPageBlockTranslation]) async -> Void

/// A service that translates a comic page at once.
protocol PageTranslationService: Sendable {
    /// What translating `input` takes, for the confirmation before the first page.
    func pageTranslationPlan(for input: MangaPageTranslationInput) -> MangaPageTranslationPlan

    /// Translates every block of `input`. `onPartial` gets blocks as their
    /// translations come in; they are provisional until this returns (a
    /// retried request may give a block again, a thrown error drops them,
    /// and a result keeps only its `translations`). A failure after some
    /// blocks were translated is the result's `failure`, not thrown.
    func translatePage(
        _ input: MangaPageTranslationInput,
        onPartial: MangaPagePartialHandler?
    ) async throws -> MangaPageTranslationResult
}

// MARK: - The protocol

enum MangaPageTranslationProtocol {
    /// Part of the cache key of a translated page; raise it when the prompt
    /// or the parsing changes what a page's translation is.
    static let version = "manga-page-v1"
    /// A request carries at most this many source characters (Unicode
    /// scalars); a longer block goes alone.
    static let maximumBatchCharacters = 1_500
    static let maximumBatchBlocks = 30
    /// Maximum preceding OCR blocks from the current page.
    static let contextBlockCount = 3

    // MARK: Request

    /// The blocks worth sending: text joined to one line and not empty;
    /// a repeated number keeps its first block.
    static func sendableBlocks(_ blocks: [MangaPageTextBlock]) -> [MangaPageTextBlock] {
        var seen = Set<Int>()
        var result: [MangaPageTextBlock] = []
        for block in blocks where !seen.contains(block.number) {
            let text = requestText(block.text)
            guard !text.isEmpty else { continue }
            seen.insert(block.number)
            result.append(MangaPageTextBlock(
                number: block.number, text: text, isVertical: block.isVertical, isCaption: block.isCaption
            ))
        }
        return result
    }

    /// `text` as one line: its lines trimmed and joined (without a space
    /// between CJK characters), runs of spaces folded to one.
    static func requestText(_ text: String) -> String {
        var joined = ""
        for line in lines(of: text) {
            let piece = collapsedSpaces(trimmedSpaces(line))
            if !piece.isEmpty { joined = joinedLine(joined, piece) }
        }
        return joined
    }

    /// The sendable blocks split into requests of at most
    /// `maximumBatchCharacters` characters and `maximumBatchBlocks` blocks.
    static func batches(
        _ blocks: [MangaPageTextBlock],
        maximumCharacters: Int = maximumBatchCharacters,
        maximumBlocks: Int = maximumBatchBlocks
    ) -> [[MangaPageTextBlock]] {
        var result: [[MangaPageTextBlock]] = []
        var current: [MangaPageTextBlock] = []
        var characters = 0
        for block in blocks {
            let count = block.text.unicodeScalars.count
            if !current.isEmpty, current.count >= maximumBlocks || characters + count > maximumCharacters {
                result.append(current)
                current = []
                characters = 0
            }
            current.append(block)
            characters += count
        }
        if !current.isEmpty { result.append(current) }
        return result
    }

    /// Batch continuations can use only earlier OCR blocks from this page.
    static func context(before number: Int, in blocks: [MangaPageTextBlock]) -> [MangaPageContextLine] {
        guard let index = blocks.firstIndex(where: { $0.number == number }) else { return [] }
        return blocks[max(0, index - contextBlockCount) ..< index].map {
            MangaPageContextLine(text: $0.text)
        }
    }

    /// The request for `blocks` (sendable blocks of `input`, in order).
    static func request(
        for input: MangaPageTranslationInput,
        blocks: [MangaPageTextBlock]
    ) -> MangaPageTranslationRequest {
        let context = blocks.first.map {
            Self.context(before: $0.number, in: sendableBlocks(input.blocks))
        } ?? []
        let source = input.sourceLanguage.displayName
        let target = input.targetLanguage.displayName
        var rules = [
            "你是漫画翻译。用户会按阅读顺序给出一页漫画里的文字，每行一条“[编号] 原文”。请把它们从\(source)翻译成\(target)。",
            "1. 先通读整页再翻译：这些文字来自同一页的对白气泡、旁白和说明框，前后连贯。同一人物的称呼、语气和口癖要前后一致。",
            "2. 每个编号单独翻译，译文写在同一个编号后面。一句话被拆在几个编号里时，也只翻译各自的那一部分，不要合并到一个编号，也不要留空。",
            "3. 气泡空间有限，译文长度尽量接近原文；对白要口语、自然，符合人物身份和场景。",
            "4. 拟声词和语气词译成\(target)里常用的说法，没有合适说法时保留原文。",
            "5. 只输出“[编号] 译文”这样的行：每个编号一行，按编号顺序，不重复原文，不加解释、注释或其他内容。",
        ]
        if input.targetLanguage == .simplifiedChinese {
            rules.append("6. 译文一律使用简体中文。")
        }
        if !context.isEmpty {
            rules.append(
                "<context> 里是本页前面的原文，只用来理解语境，不要翻译，也不要输出。"
            )
        }
        rules.append(AIReadingActionPolicy.guardSentence)

        var header: [String] = []
        if !context.isEmpty {
            let lines = context.map(\.text)
            header.append("<context>\n" + lines.joined(separator: "\n") + "\n</context>")
        }
        let captions = blocks.indices.filter { blocks[$0].isCaption }.map { "[\($0 + 1)]" }
        if !captions.isEmpty {
            header.append("其中 " + captions.joined(separator: "、") + " 是旁白或说明框，其余是对白。")
        }
        let lines = blocks.indices.map { "[\($0 + 1)] \(blocks[$0].text)" }.joined(separator: "\n")
        let user = header.isEmpty ? lines : header.joined(separator: "\n") + "\n\n" + lines
        return MangaPageTranslationRequest(
            systemInstruction: rules.joined(separator: "\n"),
            userContent: user,
            numbers: blocks.map(\.number)
        )
    }

    /// The page's text as one context, for a service that takes one block at a time.
    static func pageContext(_ blocks: [MangaPageTextBlock]) -> String {
        blocks.map(\.text).joined(separator: "\n")
    }

    static func plan(for input: MangaPageTranslationInput, mode: MangaPageTranslationPlan.Mode) -> MangaPageTranslationPlan {
        let blocks = sendableBlocks(input.blocks)
        let characters = blocks.reduce(0) { $0 + $1.text.unicodeScalars.count }
        let requests = mode == .wholePage ? batches(blocks).count : blocks.count
        return MangaPageTranslationPlan(
            mode: mode, requestCount: requests, blockCount: blocks.count, characterCount: characters
        )
    }

    /// The sendable blocks of a page that can be translated; throws when
    /// there is nothing to send or nothing to translate it into.
    static func validatedBlocks(_ input: MangaPageTranslationInput) throws -> [MangaPageTextBlock] {
        guard input.sourceLanguage != input.targetLanguage else { throw ServiceError.unsupportedLanguage }
        let blocks = sendableBlocks(input.blocks)
        guard !blocks.isEmpty else { throw ServiceError.emptyText }
        return blocks
    }

    // MARK: Answer

    /// Reads a whole answer to a request for `numbers`.
    static func parse(_ text: String, numbers: [Int], cutShort: Bool) -> MangaPageParseResult {
        var parser = MangaPageStreamParser(numbers: numbers)
        _ = parser.feed(text)
        _ = parser.finish(cutShort: cutShort)
        return parser.result(cutShort: cutShort)
    }

    // MARK: Text helpers (the same on Android)

    static func isSpace(_ scalar: Unicode.Scalar) -> Bool {
        scalar == " " || scalar == "\t" || scalar.value == 0x3000 || scalar.value == 0x00A0
    }

    static func trimmedSpaces(_ text: String) -> String {
        let scalars = Array(text.unicodeScalars)
        var start = 0
        var end = scalars.count
        while start < end, isSpace(scalars[start]) { start += 1 }
        while end > start, isSpace(scalars[end - 1]) { end -= 1 }
        var result = String.UnicodeScalarView()
        result.append(contentsOf: scalars[start ..< end])
        return String(result)
    }

    /// Runs of spaces as one ASCII space.
    static func collapsedSpaces(_ text: String) -> String {
        var result = String.UnicodeScalarView()
        var inSpace = false
        for scalar in text.unicodeScalars {
            if isSpace(scalar) {
                if !inSpace { result.append(" ") }
                inSpace = true
            } else {
                result.append(scalar)
                inSpace = false
            }
        }
        return String(result)
    }

    /// CJK characters, kana and full-width forms, which join without a
    /// space; dashes and ellipses join that way too (`……` then `3万`).
    static func isCJK(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x2010 ... 0x2015, 0x2025, 0x2026,
             0x2E80 ... 0x2FFF, 0x3000 ... 0x30FF, 0x3100 ... 0x312F, 0x31F0 ... 0x31FF,
             0x3400 ... 0x4DBF, 0x4E00 ... 0x9FFF, 0xF900 ... 0xFAFF, 0xFE30 ... 0xFE4F,
             0xFF00 ... 0xFFEF:
            return true
        default:
            return false
        }
    }

    /// `next` after `text`: directly after or before a CJK character, else after a space.
    static func joinedLine(_ text: String, _ next: String) -> String {
        guard let last = text.unicodeScalars.last else { return next }
        guard let first = next.unicodeScalars.first else { return text }
        return isCJK(last) || isCJK(first) ? text + next : text + " " + next
    }

    /// The lines of `text`, split at LF, CR or CRLF.
    static func lines(of text: String) -> [String] {
        var result: [String] = []
        var line = String.UnicodeScalarView()
        var afterCarriageReturn = false
        for scalar in text.unicodeScalars {
            switch scalar {
            case "\n":
                if afterCarriageReturn {
                    afterCarriageReturn = false
                    continue
                }
                result.append(String(line))
                line = String.UnicodeScalarView()
            case "\r":
                afterCarriageReturn = true
                result.append(String(line))
                line = String.UnicodeScalarView()
            default:
                afterCarriageReturn = false
                line.append(scalar)
            }
        }
        result.append(String(line))
        return result
    }
}

// MARK: - Reading an answer while it arrives

/// Reads a model's numbered answer piece by piece and hands on each block
/// once it is finished: when the next tag or a blank line begins, or the
/// answer ends.
///
/// A tag starts a line (after spaces) and is either a bracketed number,
/// `[1]` `［1］` `【1】` `〔1〕` `(1)` `（1）`, or a number followed by `.`
/// `．` `、` `:` `：` `)` `）` and not by a digit (`1.5` and `1:30` are text).
/// Digits may be full-width; at most four. The first tag decides which of
/// the two kinds the answer uses; the other kind is then ordinary text.
/// After a bracketed tag a `:` or `：` is dropped. Lines after a tag, up to a
/// blank line, continue its text; other lines (an introduction, a closing
/// remark after a blank line, code fences) are left out. A repeated number
/// keeps its first text; a number that was not asked for is left out with
/// its lines. A request for one block whose answer has no tag at all takes
/// the whole answer as that block's text.
struct MangaPageStreamParser: Sendable {
    private enum TagKind: Sendable {
        case bracketed
        case plain
    }

    let numbers: [Int]
    private let asked: Set<Int>
    private var line = String.UnicodeScalarView()
    private var afterCarriageReturn = false
    private var kind: TagKind?
    /// The number whose text is being read; nil between blocks and while
    /// skipping the lines of a tag that is not used.
    private var current: Int?
    private var currentText = ""
    private var tags: [Int] = []
    private var completed = Set<Int>()
    private(set) var translations: [Int: String] = [:]
    /// Every non-blank line, for a one-block answer without tags.
    private var plainLines: [String] = []
    /// The whole text fed so far, for `update(fullText:)`.
    private var fed = ""
    private var finished = false

    init(numbers: [Int]) {
        self.numbers = numbers
        asked = Set(numbers)
    }

    /// Reads the answer so far, given whole each time (as a streamed
    /// answer's partial text is); only what was added since the last call is
    /// read. Text that does not continue what was read is left for the
    /// final parse.
    mutating func update(fullText: String) -> [MangaPageBlockTranslation] {
        // Compared by scalars: a CR at the end of one piece and the LF that
        // starts the next are one Character in Swift.
        guard !finished, fullText.unicodeScalars.starts(with: fed.unicodeScalars) else { return [] }
        var added = String.UnicodeScalarView()
        added.append(contentsOf: fullText.unicodeScalars.dropFirst(fed.unicodeScalars.count))
        return feed(String(added))
    }

    /// Reads the next piece of the answer; returns the blocks it finished.
    mutating func feed(_ piece: String) -> [MangaPageBlockTranslation] {
        guard !finished else { return [] }
        fed += piece
        var finishedBlocks: [MangaPageBlockTranslation] = []
        for scalar in piece.unicodeScalars {
            switch scalar {
            case "\n":
                if afterCarriageReturn {
                    afterCarriageReturn = false
                    continue
                }
                finishedBlocks += takeLine()
            case "\r":
                afterCarriageReturn = true
                finishedBlocks += takeLine()
            default:
                afterCarriageReturn = false
                line.append(scalar)
            }
        }
        // A line still being written that already starts with a tag finishes
        // the block before it. `2.` alone could still become `2.5`, so a
        // plain tag needs something after it first.
        if current != nil, let tag = tag(in: MangaPageTranslationProtocol.trimmedSpaces(String(line))),
           tag.kind == .bracketed || !tag.consumedAll
        {
            finishedBlocks += finishCurrent()
        }
        return finishedBlocks
    }

    /// Ends the answer. A cut answer drops the block it was writing.
    mutating func finish(cutShort: Bool) -> [MangaPageBlockTranslation] {
        guard !finished else { return [] }
        var finishedBlocks: [MangaPageBlockTranslation] = []
        if !line.isEmpty { finishedBlocks += takeLine() }
        if cutShort {
            if let open = current {
                tags.removeAll { $0 == open }
                current = nil
                currentText = ""
            }
        } else {
            finishedBlocks += finishCurrent()
            if numbers.count == 1, kind == nil, let only = numbers.first {
                let text = plainLines.reduce("") { MangaPageTranslationProtocol.joinedLine($0, $1) }
                completed.insert(only)
                tags.append(only)
                if !text.isEmpty {
                    translations[only] = text
                    finishedBlocks.append(MangaPageBlockTranslation(number: only, text: text))
                }
            }
        }
        finished = true
        return finishedBlocks
    }

    func result(cutShort: Bool) -> MangaPageParseResult {
        let tagSet = Set(tags)
        let taggedInOrder = numbers.filter { tagSet.contains($0) }
        var remaining: [Int] = []
        var answered = numbers
        if cutShort {
            let lastIndex = numbers.lastIndex { completed.contains($0) } ?? -1
            answered = Array(numbers[0 ..< lastIndex + 1])
            remaining = numbers[(lastIndex + 1)...].filter { translations[$0] == nil }
        }
        let answeredTags = answered.filter { tagSet.contains($0) }.count
        let follows = answered.isEmpty ? !cutShort : answeredTags * 10 >= answered.count * 7
        return MangaPageParseResult(
            translations: translations,
            tagged: taggedInOrder,
            missing: answered.filter { translations[$0] == nil },
            followsFormat: follows,
            remaining: remaining,
            completedCount: completed.count
        )
    }

    // MARK: Lines

    private mutating func takeLine() -> [MangaPageBlockTranslation] {
        let text = MangaPageTranslationProtocol.trimmedSpaces(String(line))
        line = String.UnicodeScalarView()
        if text.isEmpty || text.hasPrefix("```") {
            return finishCurrent()
        }
        plainLines.append(text)
        if let tag = tag(in: text) {
            let finishedBlocks = finishCurrent()
            if kind == nil { kind = tag.kind }
            if asked.contains(tag.number), !tags.contains(tag.number) {
                tags.append(tag.number)
                current = tag.number
                currentText = tag.rest
            }
            return finishedBlocks
        }
        if current != nil {
            currentText = MangaPageTranslationProtocol.joinedLine(currentText, text)
        }
        return []
    }

    private mutating func finishCurrent() -> [MangaPageBlockTranslation] {
        guard let number = current else { return [] }
        current = nil
        completed.insert(number)
        let text = MangaPageTranslationProtocol.trimmedSpaces(currentText)
        currentText = ""
        guard !text.isEmpty else { return [] }
        translations[number] = text
        return [MangaPageBlockTranslation(number: number, text: text)]
    }

    // MARK: Tags

    private struct Tag {
        let kind: TagKind
        let number: Int
        let rest: String
        /// The tag is the whole line so far (nothing after it yet).
        let consumedAll: Bool
    }

    private static let openings: Set<Unicode.Scalar> = ["[", "［", "【", "〔", "(", "（"]
    private static let closings: Set<Unicode.Scalar> = ["]", "］", "】", "〕", ")", "）"]
    private static let plainDelimiters: Set<Unicode.Scalar> = [".", "．", "、", ":", "：", ")", "）"]

    private static func digit(_ scalar: Unicode.Scalar) -> Int? {
        switch scalar.value {
        case 0x30 ... 0x39: return Int(scalar.value - 0x30)
        case 0xFF10 ... 0xFF19: return Int(scalar.value - 0xFF10)
        default: return nil
        }
    }

    /// The tag at the start of a trimmed line, of the answer's kind once it has one.
    private func tag(in text: String) -> Tag? {
        let scalars = Array(text.unicodeScalars)
        guard let first = scalars.first else { return nil }
        if Self.openings.contains(first), kind != .plain {
            var index = 1
            var value = 0
            while index < scalars.count, let digit = Self.digit(scalars[index]), index <= 4 {
                value = value * 10 + digit
                index += 1
            }
            guard index > 1, index < scalars.count, Self.closings.contains(scalars[index]) else { return nil }
            index += 1
            let consumedAll = index == scalars.count
            var rest = Self.text(scalars, from: index)
            if let colon = rest.unicodeScalars.first, colon == ":" || colon == "：" {
                rest = String(rest.unicodeScalars.dropFirst())
            }
            return Tag(kind: .bracketed, number: value,
                       rest: MangaPageTranslationProtocol.trimmedSpaces(rest), consumedAll: consumedAll)
        }
        guard kind != .bracketed, Self.digit(first) != nil else { return nil }
        var index = 0
        var value = 0
        while index < scalars.count, let digit = Self.digit(scalars[index]) {
            guard index < 4 else { return nil }
            value = value * 10 + digit
            index += 1
        }
        guard index < scalars.count, Self.plainDelimiters.contains(scalars[index]) else { return nil }
        index += 1
        if index < scalars.count, Self.digit(scalars[index]) != nil { return nil }
        let consumedAll = index == scalars.count
        return Tag(kind: .plain, number: value,
                   rest: MangaPageTranslationProtocol.trimmedSpaces(Self.text(scalars, from: index)),
                   consumedAll: consumedAll)
    }

    private static func text(_ scalars: [Unicode.Scalar], from index: Int) -> String {
        var view = String.UnicodeScalarView()
        if index < scalars.count { view.append(contentsOf: scalars[index...]) }
        return String(view)
    }
}

// MARK: - Sending a page

/// Translates a page in numbered requests: batches of the page in reading
/// order, one more try when an answer does not follow the numbering, and
/// follow-up requests for the blocks after a cut. `send` makes one request
/// and calls `onText` with the answer so far while it arrives; an answer
/// that stops early after some text comes back with `cutShort`.
enum MangaPageTranslationRunner {
    /// Follow-up requests one batch may need after cut answers.
    static let maximumFollowUps = 3
    /// Further tries of a request whose answer did not follow the numbering.
    static let formatRetries = 1

    typealias Send = @Sendable (
        MangaPageTranslationRequest,
        _ onText: @escaping @Sendable (String) async -> Void
    ) async throws -> MangaPageBatchAnswer

    /// A failure after some blocks were translated (a later batch, or a
    /// follow-up, cut, out of format or refused) ends the page there: what
    /// was translated comes back with the failure as `failure`, so blocks
    /// already paid for are kept. With nothing translated it is thrown; a
    /// cancellation always is.
    static func run(
        _ input: MangaPageTranslationInput,
        onPartial: MangaPagePartialHandler?,
        send: Send
    ) async throws -> MangaPageTranslationOutcome {
        let blocks = try MangaPageTranslationProtocol.validatedBlocks(input)
        var translations: [Int: String] = [:]
        var requestCount = 0
        do {
            for batch in MangaPageTranslationProtocol.batches(blocks) {
                var pending = batch
                var retriesLeft = formatRetries
                var followUpsLeft = maximumFollowUps
                while !pending.isEmpty {
                    try Task.checkCancellation()
                    let request = MangaPageTranslationProtocol.request(for: input, blocks: pending)
                    let stream = MangaPageStreamBox(request: request)
                    requestCount += 1
                    let answer = try await send(request) { text in
                        let finished = stream.update(text)
                        if !finished.isEmpty, let onPartial { await onPartial(finished) }
                    }
                    try Task.checkCancellation()
                    let parsed = MangaPageTranslationProtocol.parse(
                        answer.text, numbers: request.tags, cutShort: answer.cutShort
                    )
                    if answer.cutShort, parsed.completedCount == 0 {
                        throw MangaPageTranslationError.cutShort
                    }
                    guard parsed.followsFormat else {
                        if retriesLeft > 0 {
                            retriesLeft -= 1
                            continue
                        }
                        throw MangaPageTranslationError.formatMismatch
                    }
                    // Blocks the stream did not hand on, or handed on differently.
                    let shown = stream.shown()
                    let late = request.tags.compactMap { tag -> MangaPageBlockTranslation? in
                        guard let text = parsed.translations[tag], let number = request.blockNumber(ofTag: tag),
                              shown[number] != text
                        else { return nil }
                        return MangaPageBlockTranslation(number: number, text: text)
                    }
                    if !late.isEmpty, let onPartial { await onPartial(late) }
                    for (tag, text) in parsed.translations {
                        guard let number = request.blockNumber(ofTag: tag), translations[number] == nil else { continue }
                        translations[number] = text
                    }
                    guard answer.cutShort, !parsed.remaining.isEmpty, followUpsLeft > 0 else { break }
                    followUpsLeft -= 1
                    let remaining = Set(parsed.remaining.compactMap { request.blockNumber(ofTag: $0) })
                    pending = pending.filter { remaining.contains($0.number) }
                }
            }
        } catch {
            if error is CancellationError || Task.isCancelled || translations.isEmpty { throw error }
            return MangaPageTranslationOutcome(
                translations: translations,
                missing: missingNumbers(input.blocks, translations),
                requestCount: requestCount,
                failure: error
            )
        }
        return MangaPageTranslationOutcome(
            translations: translations,
            missing: missingNumbers(input.blocks, translations),
            requestCount: requestCount
        )
    }

    /// Every block of the page without a translation, in reading order.
    static func missingNumbers(_ blocks: [MangaPageTextBlock], _ translations: [Int: String]) -> [Int] {
        var seen = Set<Int>()
        return blocks.compactMap { block in
            guard translations[block.number] == nil, seen.insert(block.number).inserted else { return nil }
            return block.number
        }
    }
}

/// The stream parser of one request, shared with the callback that reads
/// its streamed answer; hands blocks on under their own numbers.
final class MangaPageStreamBox: @unchecked Sendable {
    private let lock = NSLock()
    private let request: MangaPageTranslationRequest
    private var parser: MangaPageStreamParser
    private var handedOn: [Int: String] = [:]

    init(request: MangaPageTranslationRequest) {
        self.request = request
        parser = MangaPageStreamParser(numbers: request.tags)
    }

    /// Reads the whole answer so far; returns the blocks it finished.
    func update(_ fullText: String) -> [MangaPageBlockTranslation] {
        lock.lock()
        defer { lock.unlock() }
        let finished = parser.update(fullText: fullText).compactMap { block -> MangaPageBlockTranslation? in
            guard let number = request.blockNumber(ofTag: block.number) else { return nil }
            return MangaPageBlockTranslation(number: number, text: block.text)
        }
        for block in finished { handedOn[block.number] = block.text }
        return finished
    }

    /// What was handed on so far.
    func shown() -> [Int: String] {
        lock.lock()
        defer { lock.unlock() }
        return handedOn
    }
}

/// Translates a page one block at a time, for a service without numbered
/// requests (the AI 代理, a system translator). `translate` gets a block and
/// the whole page's text as context. A failure that stops continuous
/// translation (`isStop`) ends the page at that block: nothing more is sent,
/// and the blocks done so far come back with it as `failure` (with none done
/// it is thrown). Any other failure leaves its block in the original text and
/// the page goes on, with the last such failure as `failure`, unless every
/// block failed, which throws it. A cancellation is always thrown.
enum MangaPagePerBlockTranslator {
    static func run(
        _ input: MangaPageTranslationInput,
        onPartial: MangaPagePartialHandler?,
        isStop: @Sendable (any Error) -> Bool = { MangaPageTranslationPolicy.stopsContinuousTranslation($0) },
        translate: @Sendable (MangaPageTextBlock, _ pageContext: String) async throws -> String
    ) async throws -> MangaPageTranslationOutcome {
        let blocks = try MangaPageTranslationProtocol.validatedBlocks(input)
        let context = MangaPageTranslationProtocol.pageContext(blocks)
        var translations: [Int: String] = [:]
        var lastError: (any Error)?
        var requestCount = 0
        for block in blocks {
            try Task.checkCancellation()
            requestCount += 1
            do {
                let text = try await translate(block, context).trimmingCharacters(in: .whitespacesAndNewlines)
                guard !text.isEmpty else { continue }
                translations[block.number] = text
                if let onPartial { await onPartial([MangaPageBlockTranslation(number: block.number, text: text)]) }
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                if Task.isCancelled { throw error }
                lastError = error
                if isStop(error) { break }
            }
        }
        if translations.isEmpty, let lastError { throw lastError }
        return MangaPageTranslationOutcome(
            translations: translations,
            missing: MangaPageTranslationRunner.missingNumbers(input.blocks, translations),
            requestCount: requestCount,
            failure: lastError
        )
    }
}

// MARK: - Refusals of a model provider

/// How a model provider's refusal reads (2.5.0), from its HTTP status and the
/// error code it names (in the body of a refused request, or in an error
/// event of a stream that began with 2xx). Android `ProviderFailureRules`,
/// checked against the `providerFailures` of
/// shared/parity/page_translation_protocol.json.
enum AIProviderFailureKind: String, Equatable, Sendable {
    /// 401, 403, or a code like `authentication_error`: the key or sign-in does not work.
    case authentication
    /// 402, 429, or a code like `insufficient_quota`, `rate_limit_exceeded`,
    /// `billing_hard_limit_reached`, `RESOURCE_EXHAUSTED`: the balance, quota
    /// or rate is used up, and asking again soon does not help.
    case limit
    /// 400, 404, 405, 415, 422, or a code like `model_not_found`: the address,
    /// model or request format.
    case configuration
    /// Anything else, a server error above all: it may pass.
    case unavailable

    /// Words of an error code (lowercased) that mean a used-up balance, quota or rate.
    static let limitWords = [
        "quota", "rate_limit", "ratelimit", "rate-limit", "billing", "balance",
        "resource_exhausted", "too_many_requests", "usage_limit",
    ]

    /// `code` decides first when it names a limit; then the status; without a
    /// status (an error event of a stream) the code alone.
    static func classify(statusCode: Int?, code: String?) -> AIProviderFailureKind {
        let code = code?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let lowered = code.lowercased()
        if limitWords.contains(where: { lowered.contains($0) }) { return .limit }
        if let statusCode {
            switch statusCode {
            case 402, 429: return .limit
            case 401, 403: return .authentication
            case 400, 404, 405, 415, 422: return .configuration
            default: return .unavailable
            }
        }
        switch code {
        case "authentication_error", "invalid_api_key", "permission_error", "UNAUTHENTICATED", "PERMISSION_DENIED":
            return .authentication
        case "invalid_request_error", "not_found_error", "model_not_found", "INVALID_ARGUMENT", "NOT_FOUND":
            return .configuration
        default:
            return .unavailable
        }
    }

    /// The error a refused request fails with.
    static func error(statusCode: Int?, code: String?) -> any Error {
        switch classify(statusCode: statusCode, code: code) {
        case .authentication: return ServiceError.authenticationFailed
        case .limit: return AIProviderLimitError(statusCode: statusCode, code: code)
        case .configuration: return ServiceError.invalidConfiguration
        case .unavailable: return ServiceError.temporarilyUnavailable
        }
    }

    /// The error of a refused request whose body is `body`.
    static func error(statusCode: Int, body: Data) -> any Error {
        let code = errorCode(fromBody: body)
        if classify(statusCode: statusCode, code: code) == .configuration,
           let object = errorObject(body) {
            // Only local copy reaches the UI. Provider text can echo book
            // contents, credentials, request URLs or local file names.
            let message = (object["message"] as? String ?? "").lowercased()
            if message.contains("thinking") || message.contains("reasoning_effort") {
                let level = message.contains("minimal") ? " MINIMAL" : ""
                let label = code == "INVALID_ARGUMENT" ? "INVALID_ARGUMENT" : "HTTP \(statusCode)"
                return AIProviderConfigurationError(reason: "\(label) · 当前模型拒绝了\(level) 推理档位。请检查模型和推理设置。")
            }
            if code == "model_not_found" || code == "NOT_FOUND" {
                return AIProviderConfigurationError(reason: "HTTP \(statusCode) · 找不到所选模型，请检查模型 ID 和接口地址。")
            }
        }
        return error(statusCode: statusCode, code: code)
    }

    private static func errorObject(_ body: Data) -> [String: Any]? {
        guard !body.isEmpty, body.count <= 262_144, var value = try? JSONSerialization.jsonObject(with: body) else { return nil }
        for _ in 0..<6 {
            if let first = (value as? [Any])?.first { value = first; continue }
            guard let object = value as? [String: Any] else { return nil }
            if let nested = object["error"], nested is [String: Any] || nested is [Any] {
                value = nested
            } else {
                return object
            }
        }
        return nil
    }

    static func errorCode(fromBody body: Data) -> String? {
        guard let object = errorObject(body) else { return nil }
        for key in ["code", "type", "status"] {
            guard let text = (object[key] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
                  text.range(of: #"^[a-zA-Z][a-zA-Z0-9_.-]{0,63}$"#, options: .regularExpression) != nil
            else { continue }
            return text
        }
        return nil
    }
}

struct AIProviderConfigurationError: LocalizedError, Equatable, Sendable {
    let reason: String
    var errorDescription: String? { reason }
}

/// A model provider's balance, quota or rate is used up (HTTP 402 or 429,
/// `insufficient_quota`, `rate_limit_…`, `billing_…`; 2.5.0). Until 2.5.0
/// these were `ServiceError.temporarilyUnavailable`, so 「本次阅读一直开着」
/// never stopped. Not a `ServiceError` case: the reader's displays switch
/// over every case of it, and show this as they showed an unavailable
/// service. The ChatGPT plan has its own `ServiceError.planUsageLimitReached`.
struct AIProviderLimitError: LocalizedError, Equatable, Sendable {
    /// The HTTP status, nil for an error event in a stream.
    let statusCode: Int?
    /// The error code the provider named, if any.
    let code: String?

    var errorDescription: String? {
        "AI 服务的余额、额度或请求频率已到上限，已暂停用它翻译。请到服务商的后台查看余额和用量，稍后再试，或在设置里换一个模型。"
    }
}

enum MangaPageTranslationPolicy {
    /// Whether `error` should end 「本次阅读一直开着」: a plan out of quota,
    /// signed out or refused, a provider's balance, quota or rate used up, a
    /// key or address that does not work, a language pair or system
    /// translator that cannot be used. A passing failure, a cut answer or one
    /// that ignored the numbering only fails its page.
    static func stopsContinuousTranslation(_ error: any Error) -> Bool {
        if error is AIProviderLimitError || error is AIProviderConfigurationError { return true }
        guard let error = error as? ServiceError else { return false }
        switch error {
        case .planUsageLimitReached, .planSignInRequired, .planRequestRejected,
             .authenticationFailed, .invalidConfiguration, .unsupportedLanguage,
             .translationUnavailable, .languageDownloadDeclined:
            return true
        case .emptyText, .resultNotFound, .voiceUnavailable, .temporarilyUnavailable, .textTooLong:
            return false
        }
    }

    /// What kind of failure `error` is, as a fixed word for telling two
    /// failures apart ("the same failure on two pages in a row"): "network",
    /// "timeout", "format" (out of format or cut), "auth", "quota", "config",
    /// "language", "unavailable" or "other". Never the error's text, which
    /// may carry a time, a status or a request id. Android has the same words
    /// for the same failures.
    static func failureCategory(_ error: any Error) -> String {
        if error is AIProviderConfigurationError { return "config" }
        if error is AIProviderLimitError { return "quota" }
        if error is MangaPageTranslationError { return "format" }
        if let error = error as? ServiceError {
            switch error {
            case .authenticationFailed, .planSignInRequired: return "auth"
            case .planUsageLimitReached: return "quota"
            case .invalidConfiguration, .planRequestRejected: return "config"
            case .unsupportedLanguage, .languageDownloadDeclined, .translationUnavailable: return "language"
            case .temporarilyUnavailable, .resultNotFound: return "unavailable"
            case .emptyText, .textTooLong, .voiceUnavailable: return "other"
            }
        }
        if let error = error as? URLError {
            return error.code == .timedOut ? "timeout" : "network"
        }
        let name = String(describing: type(of: error))
        if name.contains("Timeout") || name.contains("TimedOut") { return "timeout" }
        if error is CancellationError { return "other" }
        let value = error as NSError
        if value.domain == NSURLErrorDomain {
            return value.code == NSURLErrorTimedOut ? "timeout" : "network"
        }
        return "other"
    }

    /// Two results' failures for `==`: both none, or the same error.
    static func sameFailure(_ lhs: (any Error)?, _ rhs: (any Error)?) -> Bool {
        switch (lhs, rhs) {
        case (nil, nil): return true
        case let (lhs?, rhs?): return String(reflecting: lhs) == String(reflecting: rhs)
        default: return false
        }
    }
}

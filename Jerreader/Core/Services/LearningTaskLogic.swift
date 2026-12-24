import CryptoKit
import Foundation

// 2.10.0 (R3 batch 2): the prompts, the structure checks and the local checks of
// the three learning tasks 整理 (organize), 备题 (quiz) and 分级 (grading), the
// rules of 主动度, and the English exam levels. Pure logic on top of
// `JerreaderStructuredCall`; the host sends. It is the Swift side of Android's
// shared/ai/LearningTasks.kt and shared/lexical/ExamTags.kt: the system
// sentences and the one-letter-key JSON shapes are the same, word for word
// (a host test reads the Kotlin file and compares). Saving tokens (用户 12-10):
// one short system sentence, strict JSON with one-letter keys, only the
// fields that are needed, a tight max-token count, nothing sent when there is
// nothing to ask. Every id the model sends back is an index into what was
// sent, so the model never repeats a sentence and a quoted sentence cannot
// be wrong.

// MARK: - Drop reasons (the fixture's two, plus the one added in batch 2)

enum LearningDropReason {
    static let sentenceOutOfRange = "sentenceOutOfRange"
    static let surfaceNotInSentence = "surfaceNotInSentence"
    /// An item whose parts fail the feature's local check (options, answer, order).
    static let invalidItem = "invalidItem"
}

// MARK: - 主动度

enum LearningProactivityRules {
    /// The status a newly organised item gets: 积极 adds at once, the others wait for the reader's tap.
    static func newItemStatus(_ proactivity: LearningProactivity) -> String {
        proactivity == .active ? "accepted" : "suggested"
    }

    /// 适中 and 积极 organise the sentences read before today the first time the learning page opens each
    /// day; 安静 only when the reader taps 整理. Needs the reader's consent to send sentences, something
    /// waiting, and no run today yet.
    static func shouldAutoOrganize(
        proactivity: LearningProactivity, consented: Bool, lastAutoDay: String?, today: String, waitingSentences: Int
    ) -> Bool {
        proactivity != .quiet && consented && waitingSentences > 0 && lastAutoDay != today
    }

    /// Whether 备题 runs by itself (the same two levels; enough accepted material is checked by the host).
    static func shouldAutoPrepareQuiz(proactivity: LearningProactivity, consented: Bool) -> Bool {
        proactivity != .quiet && consented
    }
}

extension LearningUsageCap {
    /// Android's `AIDailyLimitPolicy.tapWordAlignmentAllowed`: false at or over the day's cap (cap 0 is no limit);
    /// the tap then goes to the dictionary. The same as `!holdsTapAlignment`.
    static func tapWordAlignmentAllowed(tokensToday: Int, cap: Int) -> Bool {
        !holdsTapAlignment(tokensToday: tokensToday, cap: cap)
    }
}

// MARK: - Text helpers (UTF-16 lengths and exact substring tests, as Kotlin's String)

enum LearningText {
    /// Kotlin's `String.length`.
    static func length(_ text: String) -> Int { text.utf16.count }

    /// Kotlin's `isBlank`.
    static func isBlank(_ text: String) -> Bool { text.unicodeScalars.allSatisfy { $0.properties.isWhitespace } }

    /// Kotlin's `trim()`.
    static func trimmed(_ text: String) -> String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    /// Kotlin's `take(n)` (UTF-16 units; a split pair would only matter for text beyond the BMP).
    static func take(_ text: String, _ count: Int) -> String {
        guard text.utf16.count > count else { return text }
        return String(decoding: Array(text.utf16.prefix(count)), as: UTF16.self)
    }

    /// Kotlin's `filterNot { it.isWhitespace() }`.
    static func squeezed(_ text: String) -> String {
        var out = String.UnicodeScalarView()
        for scalar in text.unicodeScalars where !scalar.properties.isWhitespace { out.append(scalar) }
        return String(out)
    }

    static func sha256Hex(_ text: String) -> String {
        SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    /// `text` with its first exact occurrence of `needle` replaced; nil when it does not occur.
    static func replacingFirst(of needle: String, in text: String, with replacement: String) -> String? {
        let hay = Array(text.utf8), n = Array(needle.utf8)
        guard let at = JerreaderText.firstIndex(of: n, in: hay, from: 0) else { return nil }
        return String(decoding: hay[..<at], as: UTF8.self) + replacement
            + String(decoding: hay[(at + n.count)...], as: UTF8.self)
    }
}

// MARK: - Random (a small seedable generator, so a test can fix the shuffles)

/// What the quiz shuffles and picks with. A class so a validator that holds it stays a value.
final class QuizRandom: @unchecked Sendable {
    private var state: UInt64
    private let lock = NSLock()

    init(seed: UInt64? = nil) {
        state = seed ?? UInt64.random(in: UInt64.min ... UInt64.max)
    }

    private func next() -> UInt64 {
        lock.lock()
        defer { lock.unlock() }
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }

    /// 0 ..< bound.
    func nextInt(_ bound: Int) -> Int { bound <= 1 ? 0 : Int(next() % UInt64(bound)) }

    func nextBool() -> Bool { next() & 1 == 1 }

    /// Fisher–Yates.
    func shuffled<T>(_ items: [T]) -> [T] {
        var list = items
        if list.count < 2 { return list }
        for i in stride(from: list.count - 1, to: 0, by: -1) {
            list.swapAt(i, nextInt(i + 1))
        }
        return list
    }
}

// MARK: - 整理

struct OrganizeItem: Equatable, Sendable {
    var sentence: Int
    /// "word" or "grammar".
    var kind: String
    var fragment: String
    var canonical: String
    var reading: String?
    var meaning: String
    var homograph: Bool
}

enum OrganizePrompt {
    static let sentencesPerRequest = 20
    static let maxOutputTokens = 1600
    static let maxSentenceChars = 400
    /// Added to the format retry after a structure failure. Same text on both ends.
    static let badStructureHint = "字段 s 必须是整数句序号，不是原句文字"

    static let system = #"从每句挑值得学的词和语法点。只输出JSON：{"x":[{"s":句序号(整数，不要写原句),"k":"w或g","f":原句里的原文片段,"c":词典形或语法规范写法,"r":读音(可省),"m":此句中的意思(短),"h":1(仅中日同形异义)}]}。f必须逐字出自该句。每句最多3项，没有就不写。"#

    /// One sentence a line: `0<TAB>text`.
    static func user(_ sentences: [String]) -> String {
        sentences.enumerated().map { "\($0.offset)\t\($0.element.replacingOccurrences(of: "\n", with: " "))" }.joined(separator: "\n")
    }
}

struct OrganizeValidator: JerreaderStructuredValidator, Sendable {
    let sentences: [String]

    private static let maxCanonical = 40
    private static let maxFragment = 60

    /// The model once wrote the whole sentence in "s" (R6-RM-1); the retry says which field is wrong.
    var badStructureHint: String? { OrganizePrompt.badStructureHint }

    func validate(_ object: JerreaderJSONValue) -> JerreaderValidation<OrganizeItem> {
        guard let list = object["x"]?.arrayValue else { return .badStructure }
        struct Raw { var s: Int; var kind: String; var f: String; var c: String; var r: String?; var m: String; var h: Bool }
        var raws: [Raw] = []
        for entry in list {
            guard let o = entry.objectValue, case .int(let s)? = o["s"] else { return .badStructure }
            let kind: String
            switch o["k"]?.stringValue {
            case "w": kind = "word"
            case "g": kind = "grammar"
            default: return .badStructure
            }
            guard let f = o["f"]?.stringValue, !LearningText.isBlank(f) else { return .badStructure }
            guard let cRaw = o["c"]?.stringValue, case let c = LearningText.trimmed(cRaw), !c.isEmpty else { return .badStructure }
            let r: String?
            switch o["r"] {
            case nil, .null?: r = nil
            case .string(let text)?: let t = LearningText.trimmed(text); r = t.isEmpty ? nil : t
            default: return .badStructure
            }
            let m: String
            switch o["m"] {
            case nil, .null?: m = ""
            case .string(let text)?: m = LearningText.trimmed(text)
            default: return .badStructure
            }
            let h: Bool
            switch o["h"] {
            case nil, .null?: h = false
            case .bool(let value)?: h = value
            case .int(let value)?: h = value != 0
            case .double?: h = true
            default: return .badStructure
            }
            raws.append(Raw(s: s, kind: kind, f: f, c: c, r: r, m: m, h: h))
        }
        var kept: [OrganizeItem] = []
        var dropped: [JerreaderDroppedItem] = []
        var seen = Set<String>()
        for (i, raw) in raws.enumerated() {
            if raw.s < 0 || raw.s >= sentences.count {
                dropped.append(.init(index: i, reason: LearningDropReason.sentenceOutOfRange))
            } else if !JerreaderText.containsExactly(sentences[raw.s], raw.f) {
                dropped.append(.init(index: i, reason: LearningDropReason.surfaceNotInSentence))
            } else if LearningText.length(raw.c) > Self.maxCanonical || LearningText.length(raw.f) > Self.maxFragment {
                dropped.append(.init(index: i, reason: LearningDropReason.invalidItem))
            } else if seen.insert("\(raw.s)|\(raw.kind)|\(raw.c)").inserted {
                kept.append(OrganizeItem(
                    sentence: raw.s, kind: raw.kind, fragment: raw.f, canonical: raw.c, reading: raw.r,
                    meaning: LearningText.take(raw.m, 80), homograph: raw.h
                ))
            }
            // The same thing twice in a sentence: the first stays, not an error.
        }
        return .checked(items: kept, dropped: dropped, modelItemCount: raws.count)
    }
}

// MARK: - 分级

struct GradingItem: Equatable, Sendable {
    var index: Int
    var level: String
}

enum GradingPrompt {
    static let maxPerRequest = 30
    static let maxOutputTokens = 400
    static let levels = ["N5", "N4", "N3", "N2", "N1"]
    static let system = #"给日语语法点估JLPT级别(N5到N1，参考值)。只输出JSON：{"x":[{"i":序号,"l":"N3"}]}"#

    static func user(_ points: [String]) -> String {
        points.enumerated().map { "\($0.offset)\t\($0.element)" }.joined(separator: "\n")
    }
}

struct GradingValidator: JerreaderStructuredValidator, Sendable {
    let count: Int

    func validate(_ object: JerreaderJSONValue) -> JerreaderValidation<GradingItem> {
        guard let list = object["x"]?.arrayValue else { return .badStructure }
        var raws: [(Int, String)] = []
        for entry in list {
            guard let o = entry.objectValue, case .int(let i)? = o["i"], let l = o["l"]?.stringValue else { return .badStructure }
            raws.append((i, LearningText.trimmed(l).uppercased()))
        }
        var kept: [GradingItem] = []
        var dropped: [JerreaderDroppedItem] = []
        var seen = Set<Int>()
        for (k, raw) in raws.enumerated() {
            if raw.0 < 0 || raw.0 >= count {
                dropped.append(.init(index: k, reason: LearningDropReason.sentenceOutOfRange))
            } else if !GradingPrompt.levels.contains(raw.1) {
                dropped.append(.init(index: k, reason: LearningDropReason.invalidItem))
            } else if seen.insert(raw.0).inserted {
                kept.append(GradingItem(index: raw.0, level: raw.1))
            }
        }
        return .checked(items: kept, dropped: dropped, modelItemCount: raws.count)
    }
}

// MARK: - 备题

enum QuizTypes {
    static let wordMeaning = "word_meaning"
    static let kanjiReading = "kanji_reading"
    static let cloze = "cloze"
    static let grammarChoice = "grammar_choice"
    static let sentenceOrder = "sentence_order"
    static let contextSense = "context_sense"
}

/// Something the local side picked to ask about; the type is chosen here too, so the model only supplies what a local rule cannot.
struct QuizMaterial: Equatable, Sendable {
    var index: Int
    var type: String
    var itemKey: String
    var sentenceKey: String
    var sentence: String
    var secondSentenceKey: String?
    var secondSentence: String?
    /// The word or grammar piece as written in `sentence`.
    var fragment: String
    var reading: String?
    /// What it means in `sentence`; the correct answer of a meaning question.
    var meaning: String
    var language: String?

    init(
        index: Int, type: String, itemKey: String, sentenceKey: String, sentence: String,
        secondSentenceKey: String? = nil, secondSentence: String? = nil, fragment: String,
        reading: String? = nil, meaning: String = "", language: String? = nil
    ) {
        self.index = index
        self.type = type
        self.itemKey = itemKey
        self.sentenceKey = sentenceKey
        self.sentence = sentence
        self.secondSentenceKey = secondSentenceKey
        self.secondSentence = secondSentence
        self.fragment = fragment
        self.reading = reading
        self.meaning = meaning
        self.language = language
    }
}

/// One question ready to store: `payloadJson` is the stem, the options (shuffled) and the answer.
struct QuizDraft: Equatable, Sendable {
    var material: QuizMaterial
    var payloadJson: String
    /// The stem text the question hash is made from.
    var stem: String

    /// SHA-256 of `type|itemKey|sentenceKey|stem` (notes/R3-schema.md section 6).
    var questionHash: String {
        LearningText.sha256Hex("\(material.type)|\(material.itemKey)|\(material.sentenceKey)|\(stem)")
    }
}

enum QuizPrompt {
    static let maxOutputTokens = 1800
    static let system = #"为每行出题，只输出JSON：{"x":[{"i":行号,...}]}。类型w/g/c/k：给3个看似合理但错误的干扰项"d":[..]，与正确答案同类、同长度；干扰项不得与正确答案相同或同义，也不得互相重复。整句须用与正确译文相同的语言写完整译句，改动具体含义，禁止复制原文、追加编号或只改语气标点。类型o：把原句切成3到6小段"p":[..]，连起来必须等于原句。类型s：给该词在两句中各自的意思"m":[甲,乙]，两者不同。"#

    private static func letter(_ type: String) -> String {
        switch type {
        case QuizTypes.wordMeaning: return "w"
        case QuizTypes.grammarChoice: return "g"
        case QuizTypes.cloze: return "c"
        case QuizTypes.kanjiReading: return "k"
        case QuizTypes.sentenceOrder: return "o"
        default: return "s"
        }
    }

    /// `i<TAB>letter<TAB>fragment<TAB>sentence[<TAB>second sentence | <TAB>correct answer]`
    static func user(_ materials: [QuizMaterial]) -> String {
        materials.map { m in
            let tail: String
            switch m.type {
            case QuizTypes.contextSense: tail = "\t" + (m.secondSentence ?? "")
            case QuizTypes.wordMeaning, QuizTypes.grammarChoice: tail = "\t正确:" + m.meaning
            case QuizTypes.kanjiReading: tail = "\t正确:" + (m.reading ?? "")
            default: tail = ""
            }
            return "\(m.index)\t\(letter(m.type))\t\(m.fragment)\t\(m.sentence.replacingOccurrences(of: "\n", with: " "))\(tail)"
        }.joined(separator: "\n")
    }
}

struct QuizValidator: JerreaderStructuredValidator, Sendable {
    let materials: [QuizMaterial]
    let random: QuizRandom

    init(materials: [QuizMaterial], random: QuizRandom = QuizRandom()) {
        self.materials = materials
        self.random = random
    }

    func validate(_ object: JerreaderJSONValue) -> JerreaderValidation<QuizDraft> {
        guard let list = object["x"]?.arrayValue else { return .badStructure }
        var kept: [QuizDraft] = []
        var dropped: [JerreaderDroppedItem] = []
        var used = Set<Int>()
        for (k, entry) in list.enumerated() {
            guard let o = entry.objectValue, case .int(let n)? = o["i"] else { return .badStructure }
            guard n >= 0, n < materials.count else {
                dropped.append(.init(index: k, reason: LearningDropReason.sentenceOutOfRange))
                continue
            }
            let material = materials[n]
            if !used.insert(material.index).inserted { continue }
            if let draft = draft(material, o) {
                kept.append(draft)
            } else {
                used.remove(material.index)
                dropped.append(.init(index: k, reason: LearningDropReason.invalidItem))
            }
        }
        return .checked(items: kept, dropped: dropped, modelItemCount: list.count)
    }

    private func strings(_ o: [String: JerreaderJSONValue], _ key: String) -> [String]? {
        guard let items = o[key]?.arrayValue else { return nil }
        var out: [String] = []
        for item in items {
            guard let text = item.stringValue else { return nil }
            out.append(LearningText.trimmed(text))
        }
        return out
    }

    private func draft(_ m: QuizMaterial, _ o: [String: JerreaderJSONValue]) -> QuizDraft? {
        switch m.type {
        case QuizTypes.wordMeaning, QuizTypes.grammarChoice:
            let prompt = m.fragment == m.sentence ? "请选择正确的意思" : m.type == QuizTypes.wordMeaning ? "「\(m.fragment)」在这句里是什么意思？" : "这句里的「\(m.fragment)」表示什么？"
            return choice(m, correct: m.meaning, distractors: strings(o, "d"), prompt: prompt, shown: m.sentence, blank: nil)
        case QuizTypes.kanjiReading:
            return choice(m, correct: m.reading ?? "", distractors: strings(o, "d"), prompt: "「\(m.fragment)」在这句里怎么读？", shown: m.sentence, blank: nil)
        case QuizTypes.cloze:
            guard let shown = LearningText.replacingFirst(of: m.fragment, in: m.sentence, with: "＿＿") else { return nil }
            return choice(m, correct: m.fragment, distractors: strings(o, "d"), prompt: "选出填入空格的词", shown: shown, blank: m.fragment)
        case QuizTypes.sentenceOrder:
            return order(m, parts: strings(o, "p"))
        case QuizTypes.contextSense:
            return context(m, meanings: strings(o, "m"))
        default:
            return nil
        }
    }

    func choice(
        _ m: QuizMaterial, correct: String, distractors: [String]?, prompt: String, shown: String, blank: String?
    ) -> QuizDraft? {
        guard !LearningText.isBlank(correct), let distractors, distractors.count == 3 else { return nil }
        if distractors.contains(where: { LearningText.isBlank($0) || LearningText.length($0) > 80 })
            || Set(distractors).count != 3 || distractors.contains(correct) { return nil }
        // Reject superficial differences only for full translations, never for a reading or a cloze.
        if m.type == QuizTypes.wordMeaning, m.fragment == m.sentence {
            let keys = (distractors + [correct]).map(QuizTextGate.key)
            guard Set(keys).count == 4, let answer = keys.last, !answer.isEmpty else { return nil }
            // Reject numbered copies and isolated words pretending to be sentence translations.
            let choices = keys.dropLast()
            let numbers = "0123456789０１２３４５６７８９一二三四五六七八九十"
            let stems = choices.map { String($0.reversed().drop(while: { numbers.contains($0) }).reversed()) }
            if Set(stems).count == 1 { return nil }
            if answer.count >= 9 && choices.contains(where: { $0.count * 3 < answer.count }) { return nil }
            func hasKana(_ value: String) -> Bool { value.unicodeScalars.contains { (0x3041...0x30FF).contains($0.value) } }
            if !hasKana(answer) && choices.allSatisfy(hasKana) { return nil }
        }
        let options = random.shuffled(distractors + [correct])
        var fields: [String: JerreaderJSONValue] = [
            "type": .string(m.type), "prompt": .string(prompt), "sentence": .string(shown),
            "options": .array(options.map { .string($0) }), "answer": .int(options.firstIndex(of: correct) ?? 0),
        ]
        if m.type == QuizTypes.kanjiReading, m.fragment == m.sentence {
            fields["prompt"] = .string("「\(m.fragment)」怎么读？")
            fields["source"] = fields.removeValue(forKey: "sentence")
        }
        if let blank { fields["blank"] = .string(blank) }
        if m.type != QuizTypes.kanjiReading, let reading = m.reading, !LearningText.isBlank(reading) {
            fields["reading"] = .string(reading)
        }
        return QuizDraft(material: m, payloadJson: JerreaderJSONValue.object(fields).serialized(), stem: "\(prompt)\u{1F}\(shown)")
    }

    private func order(_ m: QuizMaterial, parts: [String]?) -> QuizDraft? {
        guard let parts, (3 ... 6).contains(parts.count), !parts.contains(where: { LearningText.isBlank($0) }) else { return nil }
        guard LearningText.squeezed(parts.joined()) == LearningText.squeezed(m.sentence) else { return nil }
        let identity = Array(parts.indices)
        var shuffledIndex = random.shuffled(identity)
        if shuffledIndex == identity { shuffledIndex.reverse() }
        // `order[k]` is the index in `parts` (as shown) of the k-th piece of the sentence.
        let order = identity.map { shuffledIndex.firstIndex(of: $0) ?? 0 }
        let fields: [String: JerreaderJSONValue] = [
            "type": .string(m.type), "prompt": .string("把这些小段排回原句"),
            "parts": .array(shuffledIndex.map { .string(parts[$0]) }), "order": .array(order.map { .int($0) }),
        ]
        return QuizDraft(
            material: m, payloadJson: JerreaderJSONValue.object(fields).serialized(),
            stem: "order\u{1F}\(LearningText.squeezed(m.sentence))"
        )
    }

    private func context(_ m: QuizMaterial, meanings: [String]?) -> QuizDraft? {
        guard let second = m.secondSentence, let meanings, meanings.count == 2,
              !meanings.contains(where: { LearningText.isBlank($0) }), meanings[0] != meanings[1] else { return nil }
        let pick = random.nextInt(2)
        let sentences = [m.sentence, second]
        let asked = meanings[pick]
        let swap = random.nextBool()
        let shown = swap ? Array(sentences.reversed()) : sentences
        let answer = shown.firstIndex(of: sentences[pick]) ?? 0
        let prompt = "「\(m.fragment)」在哪一句里表示“\(asked)”？"
        let fields: [String: JerreaderJSONValue] = [
            "type": .string(m.type), "prompt": .string(prompt),
            "options": .array(shown.map { .string($0) }), "answer": .int(answer),
        ]
        return QuizDraft(
            material: m, payloadJson: JerreaderJSONValue.object(fields).serialized(),
            stem: "\(prompt)\u{1F}\(sentences[0])\u{1F}\(second)"
        )
    }
}

/// The local choice of what to ask about and in which form (the model only fills in the rest).
struct QuizSeed: Equatable, Sendable {
    var itemKey: String
    var kind: String
    var language: String
    var fragment: String
    var reading: String?
    var meaning: String
    /// (sentenceKey, text) of the sentences it was found in, first seen first.
    var sentences: [(key: String, text: String)]

    static func == (lhs: QuizSeed, rhs: QuizSeed) -> Bool {
        lhs.itemKey == rhs.itemKey && lhs.kind == rhs.kind && lhs.language == rhs.language && lhs.fragment == rhs.fragment
            && lhs.reading == rhs.reading && lhs.meaning == rhs.meaning
            && lhs.sentences.map(\.key) == rhs.sentences.map(\.key) && lhs.sentences.map(\.text) == rhs.sentences.map(\.text)
    }
}

enum QuizPlanner {
    private static let rotation = [
        QuizTypes.wordMeaning, QuizTypes.cloze, QuizTypes.contextSense, QuizTypes.kanjiReading, QuizTypes.sentenceOrder,
    ]

    private static func hasKanji(_ text: String) -> Bool {
        text.unicodeScalars.contains { (0x4E00 ... 0x9FFF).contains($0.value) }
    }

    private static func fits(_ type: String, _ seed: QuizSeed) -> Bool {
        guard let first = seed.sentences.first?.text, JerreaderText.containsExactly(first, seed.fragment) else { return false }
        switch type {
        case QuizTypes.wordMeaning: return (seed.kind == "word" || seed.kind == "sentence") && !LearningText.isBlank(seed.meaning)
        case QuizTypes.grammarChoice: return seed.kind == "grammar" && !LearningText.isBlank(seed.meaning)
        case QuizTypes.cloze: return first != seed.fragment
        case QuizTypes.contextSense:
            return seed.kind == "word" && seed.sentences.count >= 2 && JerreaderText.containsExactly(seed.sentences[1].text, seed.fragment)
        case QuizTypes.kanjiReading:
            return seed.kind == "word" && seed.language == "ja" && !LearningText.isBlank(seed.reading ?? "") && hasKanji(seed.fragment)
        case QuizTypes.sentenceOrder:
            return (8 ... 60).contains(LearningText.squeezed(first).utf16.count)
        default: return false
        }
    }

    /// `seeds` in the order to ask them; at most `count` materials, the question type rotating through what fits.
    static func plan(_ seeds: [QuizSeed], count: Int, requested: String? = nil) -> [QuizMaterial] {
        var out: [QuizMaterial] = []
        for (position, seed) in seeds.enumerated() {
            if out.count >= count { break }
            let candidates: [String]
            if seed.kind == "sentence" {
                candidates = [QuizTypes.wordMeaning, QuizTypes.sentenceOrder]
            } else if seed.kind == "grammar" {
                candidates = [QuizTypes.grammarChoice, QuizTypes.cloze, QuizTypes.sentenceOrder]
            } else {
                let at = position % rotation.count
                candidates = Array(rotation.dropFirst(at)) + Array(rotation.prefix(at))
            }
            guard let type = candidates.first(where: { (requested == nil || requested == $0) && fits($0, seed) }), let first = seed.sentences.first else { continue }
            let second = type == QuizTypes.contextSense ? seed.sentences[1] : nil
            out.append(QuizMaterial(
                index: out.count, type: type, itemKey: seed.itemKey, sentenceKey: first.key, sentence: first.text,
                secondSentenceKey: second?.key, secondSentence: second?.text, fragment: seed.fragment,
                reading: seed.reading, meaning: seed.meaning
            ))
        }
        return out
    }
}

// MARK: - JLPT reference levels (jlpt_levels.tsv)

/// JLPT reference levels by JMdict entry id (`jlpt_levels.tsv`: id TAB 5..1), the same file as shared/data
/// (a host test pins the hash of that file).
struct JlptLevelTable: Sendable {
    static let resourceName = "jlpt_levels"
    static let resourceExtension = "tsv"
    /// SHA-256 of shared/data/jlpt_levels.tsv; Android's test pins the same value.
    static let sha256 = "9a66973b7ecc4e93024573ec1b5d123b8cf4c7c9c914196450fce1d34d9186f7"

    private let levels: [Int64: Int]
    var count: Int { levels.count }

    init(levels: [Int64: Int] = [:]) { self.levels = levels }

    /// `N5`..`N1` for a JMdict entry id, or nil when the list does not have it.
    func level(entryID: Int64?) -> String? {
        entryID.flatMap { levels[$0] }.map { "N\($0)" }
    }

    static func parse(_ text: String) -> JlptLevelTable {
        var map: [Int64: Int] = [:]
        for line in text.split(whereSeparator: \.isNewline) {
            if line.isEmpty || line.hasPrefix("#") { continue }
            let parts = line.split(separator: "\t", omittingEmptySubsequences: false)
            guard parts.count >= 2,
                  let id = Int64(LearningText.trimmed(String(parts[0]))),
                  let level = Int(LearningText.trimmed(String(parts[1]))), (1 ... 5).contains(level) else { continue }
            map[id] = level
        }
        return JlptLevelTable(levels: map)
    }
}

// MARK: - 复习提醒 rules

enum ReviewReminderRules {
    static let title = "复习提醒"
    static let testMessage = "这是一条测试通知。收到它，说明每日复习提醒可以正常显示。"

    /// The notification says only how many words are due, nothing of their content (SPEC section 5).
    static func message(count: Int) -> String { "今天有 \(count) 个词要复习" }

    /// The next local `hour:minute` strictly after `now`; out of range values are clamped.
    static func nextTrigger(after now: Date, hour: Int, minute: Int, calendar: Calendar) -> Date {
        let components = DateComponents(hour: min(max(hour, 0), 23), minute: min(max(minute, 0), 59), second: 0)
        return calendar.nextDate(after: now, matching: components, matchingPolicy: .nextTime) ?? now.addingTimeInterval(86_400)
    }

    /// The next `days` local `hour:minute` times after `now`. iOS cannot post a notification with a count worked out at
    /// the time it fires, so the next days are scheduled one by one, each with the count due by then (see
    /// `ReviewReminderScheduler`).
    static func upcomingTriggers(after now: Date, hour: Int, minute: Int, days: Int, calendar: Calendar) -> [Date] {
        var out: [Date] = []
        var cursor = now
        for _ in 0 ..< max(0, days) {
            let next = nextTrigger(after: cursor, hour: hour, minute: minute, calendar: calendar)
            out.append(next)
            cursor = next
        }
        return out
    }
}

// MARK: - Limits (读过的句子、翻译缓存)

enum LearningLimits {
    /// 读过的句子: at most this many per book (and in the group without a book).
    static let maxSentencesPerBook = 5000
    /// 翻译缓存: the default most rows; the setting offers these, 0 is 不限.
    static let defaultTranslationCacheEntries = 20_000
    static let translationCacheOptions = [5_000, 20_000, 50_000, 0]
    /// The cache is checked once in this many writes.
    static let cacheTrimEvery = 100

    /// How many of the least recently used rows to remove so the cache ends at 90% of `limit`; 0 when it is within the limit or unlimited.
    static func cacheRowsToRemove(total: Int, limit: Int) -> Int {
        guard limit > 0, total > limit else { return 0 }
        return total - limit * 9 / 10
    }

    /// How many sentences of one book to remove to get to `maxPerBook`.
    static func sentencesToRemove(count: Int, maxPerBook: Int = maxSentencesPerBook) -> Int {
        max(0, count - maxPerBook)
    }
}

// MARK: - FSRS bridge (the old ladder record <-> the FSRS card)

enum LearningFSRSBridge {
    /// The old step-ladder record as an FSRS card, or nil for one never answered (a new word).
    static func legacyCard(step: Int, answerCount: Int, lastAnswerAt: Date?, dueAt: Date?, scheduler: JerreaderFSRSScheduler = .app) -> JerreaderFSRSCard? {
        scheduler.convertLegacy(
            step: step, answerCount: answerCount,
            lastAnswerAtMinutes: lastAnswerAt.map(JerreaderFSRSScheduler.minutes(from:)),
            dueAtMinutes: dueAt.map(JerreaderFSRSScheduler.minutes(from:))
        )
    }
}

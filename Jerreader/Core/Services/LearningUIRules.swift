import Foundation

// 2.10.0 (R3 batch 3, iOS 界面): the pure rules under the learning screens:
// level tags, how a quiz answer is checked and graded, the weakest points of a
// set, which cards 今天 shows, the daily-cap menu, the privacy facts, the
// 本句义 gate and prompt, and the demo data. Foundation only (with
// `JerreaderJSONValue` and `LearningSettings` from the other rules files), so
// the host tests compile it alone.

// MARK: - Level tags

enum LearningLevelTag {
    static let jlptLevels = ["N5", "N4", "N3", "N2", "N1"]

    /// The tag a row shows: the level, and for a grammar point whose level the AI estimated "AI 估".
    static func text(kind: String, level: String?, levelSource: String?) -> String? {
        guard let level, !level.isEmpty else { return nil }
        if kind == "grammar", levelSource == "ai" { return "\(level) · AI 估" }
        return level
    }
}

// MARK: - Quiz

/// The stem of a stored question (`QuizQuestionRecord.payloadJson`), as the prepared set wrote it.
struct QuizPayloadView: Equatable, Sendable {
    var type: String
    var prompt: String
    var sentence: String?
    var focus, explanation: String?
    var blank: String?
    var reading: String?
    var options: [String]
    var answer: Int?
    var parts: [String]
    var order: [Int]

    init?(json: String) {
        guard let data = json.data(using: .utf8),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = object["type"] as? String else { return nil }
        self.type = type
        prompt = object["prompt"] as? String ?? ""
        sentence = object["sentence"] as? String
        focus = object["focus"] as? String
        explanation = object["y"] as? String
        blank = object["blank"] as? String
        reading = object["reading"] as? String
        options = object["options"] as? [String] ?? []
        answer = object["answer"] as? Int
        parts = object["parts"] as? [String] ?? []
        order = (object["order"] as? [Any])?.compactMap { $0 as? Int } ?? []
    }

    var isOrder: Bool { type == QuizTypes.sentenceOrder }

    /// A short hint that costs the answer being counted as 模糊: the reading, the first letters of the answer,
    /// or the first piece of the sentence.
    var hint: String? {
        if isOrder { return parts.indices.contains(order.first ?? -1) ? "第一段是「\(parts[order[0]])」" : nil }
        guard let answer, options.indices.contains(answer) else { return nil }
        if let reading, !reading.isEmpty, type != QuizTypes.kanjiReading { return "读音：\(reading)" }
        let correct = options[answer]
        return "答案以「\(correct.prefix(1))」开头，共 \(correct.count) 个字"
    }
}

enum QuizAnswerRules {
    static func isCorrect(chosen: Int, payload: QuizPayloadView) -> Bool {
        payload.answer == chosen
    }

    /// `picks` are indices into the shown `parts`, in the order the reader tapped them.
    static func isCorrect(picks: [Int], payload: QuizPayloadView) -> Bool {
        !payload.order.isEmpty && picks == payload.order
    }

    /// The review grade an answer counts as: 看了提示 is 模糊 when right, a wrong answer is 不认识.
    static func grade(correct: Bool, usedHint: Bool) -> String {
        guard correct else { return "unknown" }
        return usedHint ? "fuzzy" : "known"
    }

    /// The points answered wrong most often (at most `limit`), most first; a tie keeps the question order.
    static func weakest(wrongItemKeys: [String], limit: Int = 3) -> [String] {
        var counts: [String: Int] = [:]
        var firstSeen: [String: Int] = [:]
        for (index, key) in wrongItemKeys.enumerated() {
            counts[key, default: 0] += 1
            if firstSeen[key] == nil { firstSeen[key] = index }
        }
        return counts.keys.sorted {
            counts[$0]! != counts[$1]! ? counts[$0]! > counts[$1]! : firstSeen[$0]! < firstSeen[$1]!
        }.prefix(limit).map { $0 }
    }
}

enum QuizSetupOptions {
    static let counts = [10, 20, 30]
    static let kinds: [(id: String, title: String)] = [("sentence", "句子"), ("word", "词"), ("grammar", "语法")]
    static let states: [(id: String, title: String)] = [("new", "新"), ("learning", "学习中"), ("due", "到期")]
    static let sources: [(id: String, title: String)] = [
        ("all", "翻译缓存"), ("favorites", "收藏"),
    ]

    /// The payload of a manual set: `{"count":10,"prepared":false,"scope":{...}}`; no scope for 今日推荐.
    static func payload(count: Int, scope: QuizScope, digest: String? = nil) -> String {
        var fields: [String: JerreaderJSONValue] = ["count": .int(count), "prepared": .bool(false)]
        if let digest { fields["digest"] = .string(digest) }
        if !scope.isRecommendation { fields["scope"] = scope.json }
        return JerreaderJSONValue.object(fields).serialized()
    }
}

// MARK: - 今天 cards

enum LearningTodayCards {
    enum QuizCard: Equatable { case none, start, make, configure }

    /// Nothing is shown for an empty page; 一组 ready beats everything; no AI gets one line of guidance.
    static func quizCard(hasReadySet: Bool, aiConfigured: Bool, acceptedCount: Int, pageHasContent: Bool) -> QuizCard {
        hasReadySet ? .start : .make
    }

    static func showsSuggestions(suggestedCount: Int) -> Bool { suggestedCount > 0 }

    static func suggestionSummary(words: Int, grammar: Int) -> String {
        switch (words, grammar) {
        case let (w, g) where w > 0 && g > 0: return "找到 \(w) 个词、\(g) 个语法点"
        case let (w, 0): return "找到 \(w) 个词"
        case let (_, g): return "找到 \(g) 个语法点"
        }
    }
}

// MARK: - Settings text

enum LearningSettingsOptions {
    static let dailyCaps = [0, 50_000, 100_000, 200_000, 500_000]

    static func capTitle(_ cap: Int) -> String {
        switch cap {
        case 0: return "不限"
        case 50_000: return "5 万"
        case 100_000: return "10 万"
        case 200_000: return "20 万"
        case 500_000: return "50 万"
        default: return "\(cap)"
        }
    }

    static func cacheTitle(_ entries: Int) -> String {
        switch entries {
        case 0: return "不限"
        case 5_000: return "5000 条"
        case 20_000: return "2 万条"
        case 50_000: return "5 万条"
        default: return "\(entries) 条"
        }
    }

    static func proactivityTitle(_ value: LearningProactivity) -> String {
        switch value {
        case .quiet: return "安静"
        case .normal: return "适中"
        case .active: return "积极"
        }
    }

    static func proactivityNote(_ value: LearningProactivity) -> String {
        switch value {
        case .quiet: return "安静：只在你点的时候做事。点词后不自动补充，不自动整理，不自动出题。"
        case .normal: return "适中：每天第一次打开学习页，整理今天之前读过的句子。自动出题需另行开启。结果等你确认后才进词句本。点词后会补一行本句里的意思。"
        case .active: return "积极：同适中，整理出的词和语法点直接加入词句本，你可以随时划掉。"
        }
    }

    /// Whether choosing this level should first ask to send read sentences.
    static func needsConsent(_ value: LearningProactivity, consented: Bool) -> Bool {
        value != .quiet && !consented
    }
}

enum LearningPrivacyFacts {
    /// 功能 → 发送什么 (the same facts as Android's privacy page).
    static let sends: [(feature: String, what: String)] = [
        ("点句翻译", "选中的句子和少量上下文"),
        ("原文点词对照", "被点的词、译文和原文那一句"),
        ("整理", "读过的句子，不含整章；需你先同意"),
        ("出题", "你接受的词和语法点，加上它们的原句"),
        ("讲题", "这一道题和你的答案"),
        ("分级", "语法点的名称"),
        ("拍照辅助", "缩小的照片，默认关闭"),
    ]
    static let neverSent = "不发送：书籍文件、整章内容、API Key、备份。"
}

// MARK: - 本句义 (点词自动跟出本句义)

enum SenseFollowRules {
    static let system = "用一句中文说明这个词在这句话里的意思，不超过20个字，不要解释语法，只回答意思。"
    static let maxOutputTokens = 60

    static func user(word: String, sentence: String) -> String { "词：\(word)\n句：\(sentence)" }

    /// After about one second, when the reader's 主动度 is not 安静, the day's cap is not reached and AI can be called.
    static func shouldFollow(proactivity: LearningProactivity, aiConfigured: Bool, tokensToday: Int, cap: Int) -> Bool {
        proactivity != .quiet && aiConfigured && !(cap > 0 && tokensToday >= cap)
    }

    static func cacheKey(word: String, sentence: String) -> String {
        word.precomposedStringWithCanonicalMapping + "\u{1F}" + sentence.filter { !$0.isWhitespace }
    }

    /// One line, no quotes, at most 40 characters; nil when the answer is empty.
    static func clean(_ raw: String) -> String? {
        let line = raw.split(whereSeparator: \.isNewline).first.map(String.init) ?? ""
        let trimmed = line.trimmingCharacters(in: CharacterSet(charactersIn: " \t\"“”「」"))
        return trimmed.isEmpty ? nil : String(trimmed.prefix(40))
    }
}

// MARK: - 看提示 (the same as Android: 选择题去掉两个错项, 排序题先放第一段)

enum QuizHintRules {
    /// The wrong options a hint takes away: the first two (the same count as Android, which picks them at random).
    static func hiddenOptions(optionCount: Int, answer: Int?) -> Set<Int> {
        guard let answer, (0 ..< optionCount).contains(answer) else { return [] }
        return Set((0 ..< optionCount).filter { $0 != answer }.prefix(2))
    }

    /// The piece a hint puts first in a sentence-order question: the index of the first part of the right order.
    static func startingPick(order: [Int], partCount: Int) -> Int? {
        guard let first = order.first, (0 ..< partCount).contains(first) else { return nil }
        return first
    }

    static let title = "看提示"
    static let usedTitle = "已看提示"
}

// MARK: - 词卡 (上次的意思和原句, 中日同形异义)

enum WordCardRules {
    static let homographLabel = "中日同形异义"

    /// 上次 row: only for a word that is being learned (in 词句本, not known or ignored) and was met in another sentence before.
    static func isPreviousOffered(isFavorite: Bool, statusRaw: String, hasOtherEncounter: Bool) -> Bool {
        guard hasOtherEncounter, statusRaw != "ignored", statusRaw != "known" else { return false }
        return isFavorite || statusRaw == "learning" || statusRaw == "familiar"
    }

    /// `上次：意思 · 原句` (the meaning cut at 16 characters, the sentence at 20, an ellipsis after each cut);
    /// either half alone when the other is empty; nil when both are.
    static func previousLine(meaning: String?, sentence: String?) -> String? {
        func clip(_ raw: String?, _ limit: Int) -> String {
            let text = (raw ?? "").split(whereSeparator: { $0.isWhitespace || $0.isNewline }).joined(separator: " ")
            return text.count > limit ? String(text.prefix(limit)) + "…" : text
        }
        let parts = [clip(meaning, 16), clip(sentence, 20)].filter { !$0.isEmpty }
        return parts.isEmpty ? nil : "上次：" + parts.joined(separator: " · ")
    }

    /// 本句义 row: `本句里：…`.
    static func senseLine(_ sense: String) -> String { "本句里：" + sense }
}

// MARK: - 词句本 词语 筛选 (级别, 来源: the same menus as Android)

enum NotebookLevelCycle {
    /// All, then the Japanese levels, then the English exams (the labels `ExamTags` writes).
    static let levels: [String?] = [nil, "N5", "N4", "N3", "N2", "N1", "CET4", "CET6", "考研", "IELTS", "TOEFL", "GRE"]

    static func next(after level: String?) -> String? {
        let index = levels.firstIndex(where: { $0 == level }) ?? 0
        return levels[(index + 1) % levels.count]
    }

    static func menuTitle(_ level: String?) -> String { "级别：\(level ?? "全部")（点一下换）" }
}

// MARK: - Demo data (own sample sentences, not from any book)

enum DemoLearningData {
    static let flagKey = "learning.demoSeeded"
    static let language = "ja"
    static let bookTitle = "演示"

    struct Sentence { let text: String; let translation: String }
    struct Item {
        let kind: String, canonical: String, surface: String, reading: String?, meaning: String
        let level: String, levelSource: String, homograph: Bool, sentenceIndex: Int
    }

    static let sentences: [Sentence] = [
        Sentence(text: "朝早く起きて、公園を散歩した。", translation: "早上早起，在公园里散了步。"),
        Sentence(text: "彼は約束を守る人だと思う。", translation: "我觉得他是个守约的人。"),
        Sentence(text: "雨が降っているにもかかわらず、試合は続いた。", translation: "尽管下着雨，比赛仍在继续。"),
        Sentence(text: "この問題は簡単そうに見えて、実は難しい。", translation: "这个问题看起来简单，其实很难。"),
        Sentence(text: "新しい仕事に慣れるまで、少し時間がかかった。", translation: "适应新工作花了一些时间。"),
        Sentence(text: "手紙を書くのは久しぶりだ。", translation: "好久没写信了。"),
    ]

    static let items: [Item] = [
        Item(kind: "word", canonical: "散歩", surface: "散歩", reading: "さんぽ", meaning: "散步", level: "N4", levelSource: "list", homograph: false, sentenceIndex: 0),
        Item(kind: "word", canonical: "約束", surface: "約束", reading: "やくそく", meaning: "约定、约会", level: "N4", levelSource: "list", homograph: false, sentenceIndex: 1),
        Item(kind: "word", canonical: "守る", surface: "守る", reading: "まもる", meaning: "遵守、保护", level: "N3", levelSource: "list", homograph: false, sentenceIndex: 1),
        Item(kind: "word", canonical: "試合", surface: "試合", reading: "しあい", meaning: "比赛", level: "N4", levelSource: "list", homograph: false, sentenceIndex: 2),
        Item(kind: "word", canonical: "手紙", surface: "手紙", reading: "てがみ", meaning: "信（不是厕纸）", level: "N4", levelSource: "list", homograph: true, sentenceIndex: 5),
        Item(kind: "word", canonical: "慣れる", surface: "慣れる", reading: "なれる", meaning: "习惯、适应", level: "N3", levelSource: "list", homograph: false, sentenceIndex: 4),
        Item(kind: "grammar", canonical: "〜にもかかわらず", surface: "にもかかわらず", reading: nil, meaning: "尽管……仍然……", level: "N2", levelSource: "ai", homograph: false, sentenceIndex: 2),
        Item(kind: "grammar", canonical: "〜そうに見える", surface: "そうに見えて", reading: nil, meaning: "看起来好像……", level: "N4", levelSource: "ai", homograph: false, sentenceIndex: 3),
    ]
}

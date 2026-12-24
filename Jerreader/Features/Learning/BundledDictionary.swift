import Foundation
import SQLite3

/// The two dictionaries shipped inside the app (2.2.3), moved over from the
/// 读屏 project: ECDICT's common English words with Chinese glosses, and
/// JMdict's common Japanese words with Chinese and English glosses. The
/// settings texts are final and match Android word for word.
enum BundledDictionaryInfo {
    static let englishResource = "en-zh-ecdict"
    static let japaneseResource = "ja-zh-jmdict"
    static let groupTitle = "内置词典"
    static let englishTitle = "英汉词典：ECDICT 常用词 58,249 条 · MIT"
    static let japaneseTitle = "日汉 / 日英词典：JMdict 常用词 22,671 条 · CC BY-SA 4.0"
    static let japaneseAttribution = "日汉词典数据基于 JMdict（© Electronic Dictionary Research and Development Group），经 jmdict-simplified 转换（版本 3.6.2，2026-11-30）。中文释义由 Claude Sonnet 依据 JMdict 英文释义生成。本词典数据按 CC BY-SA 4.0 提供。"
    static let englishProjectURL = URL(string: "https://github.com/skywind3000/ECDICT")!
    static let japaneseLicenseURL = URL(string: "https://creativecommons.org/licenses/by-sa/4.0/")!
    /// 2.10.0 (R3): the credits of the JLPT list and the tap-word data (docs/licenses).
    static let jlptCredit = "JLPT 词表：yomitan-jlpt-vocab（stephenmk），基于 Jonathan Waller 的 JLPT Resources，按 CC BY-SA 4.0 提供。"
    static let tapWordCredit = "点词切分数据：派生自 JMdict（© Electronic Dictionary Research and Development Group，CC BY-SA 4.0）和 ECDICT（MIT）。"
    static let englishUsageNote = "内置词典：ECDICT · MIT"
    static let japaneseUsageNote = "内置词典：JMdict · CC BY-SA 4.0"
}

/// One hit, already in the shape of `WordExplanation`'s fields.
struct BundledDictionaryEntry: Equatable, Sendable {
    var lemma: String
    var reading: String?
    var partOfSpeech: String?
    var definitions: [String]
    var inflectionNote: String?
    var usageNote: String
    /// 2.10.0 (R3 batch 2): the JMdict entry id of a Japanese hit (the JLPT list is by it).
    var entryID: Int64? = nil
    /// ECDICT's exam tags of an English hit (四级, 考研, ...), for the word's level.
    var examTags: [String] = []
}

/// The bundled SQLite files, opened read-only and immutable on first use.
/// One connection per file, confined to this actor so queries run one at a
/// time; a missing file leaves that layer out without an error.
actor BundledDictionaryStore {
    static let shared = BundledDictionaryStore(
        english: Bundle.main.url(forResource: BundledDictionaryInfo.englishResource, withExtension: "sqlite"),
        japanese: Bundle.main.url(forResource: BundledDictionaryInfo.japaneseResource, withExtension: "sqlite")
    )

    private let englishURL: URL?
    private let japaneseURL: URL?
    private var englishDatabase: BundledDictionaryDatabase?
    private var japaneseDatabase: BundledDictionaryDatabase?
    private var englishOpened = false
    private var japaneseOpened = false

    init(english: URL?, japanese: URL?) {
        englishURL = english
        japaneseURL = japanese
    }

    private func englishDB() -> BundledDictionaryDatabase? {
        if !englishOpened {
            englishOpened = true
            englishDatabase = englishURL.flatMap(BundledDictionaryDatabase.init(url:))
        }
        return englishDatabase
    }

    private func japaneseDB() -> BundledDictionaryDatabase? {
        if !japaneseOpened {
            japaneseOpened = true
            japaneseDatabase = japaneseURL.flatMap(BundledDictionaryDatabase.init(url:))
        }
        return japaneseDatabase
    }

    // MARK: English

    static let englishFormNames = ["past": "过去式", "participle": "过去分词", "ing": "现在分词", "third": "第三人称单数",
                                   "comparative": "比较级", "superlative": "最高级", "plural": "复数"]

    /// As 读屏's `lookupEnglish`: the base word of a recorded form first
    /// (ran → run), then the word's own entry, then regular inflections the
    /// form table does not list.
    func english(_ word: String) -> BundledDictionaryEntry? {
        let clean = Self.cleaned(word).replacingOccurrences(of: "\u{2019}", with: "'")
        guard !clean.isEmpty, clean.count <= 80, clean.contains(where: \.isLetter), !Task.isCancelled,
              let db = englishDB() else { return nil }
        let key = clean.lowercased()
        func note(_ headword: String, _ kind: String) -> String {
            "\(clean) 是 \(headword) 的\(Self.englishFormNames[kind] ?? "变形")"
        }
        for row in db.rows("SELECT entry, kind FROM forms WHERE form = ?1 ORDER BY rowid", [.text(key)]) {
            guard let id = row[0].intValue, let kind = row[1].textValue, var entry = englishEntry(id, in: db) else { continue }
            entry.inflectionNote = note(entry.lemma, kind)
            return entry
        }
        for id in db.integers("SELECT id FROM entries WHERE key = ?1 ORDER BY rank, id LIMIT 3", [.text(key)]) {
            if let entry = englishEntry(id, in: db) { return entry }
        }
        for (base, kind) in EnglishLemma.candidates(key) {
            guard !Task.isCancelled else { return nil }
            for id in db.integers("SELECT id FROM entries WHERE key = ?1 ORDER BY rank, id LIMIT 1", [.text(base)]) {
                guard var entry = englishEntry(id, in: db) else { continue }
                entry.inflectionNote = note(entry.lemma, kind)
                return entry
            }
        }
        return nil
    }

    private func englishEntry(_ id: Int64, in db: BundledDictionaryDatabase) -> BundledDictionaryEntry? {
        guard let row = db.rows("SELECT word, phonetic, senses, tags FROM entries WHERE id = ?1", [.integer(id)]).first,
              let word = row[0].textValue, let senses = row[2].textValue else { return nil }
        let definitions = senses.components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }
        guard !definitions.isEmpty else { return nil }
        let phonetic = row[1].textValue.flatMap { $0.isEmpty ? nil : $0 }
        return BundledDictionaryEntry(lemma: word, reading: phonetic,
                                      partOfSpeech: Self.englishPartOfSpeech(definitions),
                                      definitions: definitions, inflectionNote: nil,
                                      usageNote: BundledDictionaryInfo.englishUsageNote,
                                      examTags: ExamTags.split(row.count > 3 ? row[3].textValue : nil))
    }

    /// The word without surrounding spaces and punctuation, as Android's `cleanWord`.
    static func cleaned(_ word: String) -> String {
        word.trimmingCharacters(in: .whitespacesAndNewlines.union(.punctuationCharacters))
    }

    /// The part-of-speech prefixes of the sense lines ("n. 跑, 赛跑" → n.),
    /// each once, in order: "n. / vi. / vt. / a.". Domain labels such as
    /// "[医]" and lines without a prefix add nothing.
    static func englishPartOfSpeech(_ lines: [String]) -> String? {
        var labels: [String] = []
        for line in lines {
            guard let match = line.range(of: #"^[a-z]{1,6}\.(?:\s*&\s*[a-z]{1,6}\.)?"#, options: .regularExpression) else { continue }
            let label = String(line[match])
            if !labels.contains(label) { labels.append(label) }
        }
        return labels.isEmpty ? nil : labels.joined(separator: " / ")
    }

    // MARK: Japanese

    /// The first entry, by the keys table's rank, of the first candidate
    /// that names one: the word itself, then `extraCandidates` (Jerreader's
    /// own lemma guesses), then 读屏's deinflection. A deinflected candidate
    /// only counts when the entry has a fitting part of speech.
    func japanese(_ word: String, candidates extraCandidates: [String] = []) -> BundledDictionaryEntry? {
        let clean = Self.cleaned(word)
        guard !clean.isEmpty, clean.count <= 80, !Task.isCancelled, let db = japaneseDB() else { return nil }
        let deinflected = JapaneseDeinflection.candidates(clean)
        var ordered = [JapaneseDeinflection.Candidate(term: clean, kind: .any, reasons: [])]
        for extra in extraCandidates {
            let term = Self.cleaned(extra)
            guard !term.isEmpty else { continue }
            // A guess the deinflection also makes keeps its part of speech
            // and the reasons it was undone for.
            let known = deinflected.filter { $0.term == term }
            ordered += known.isEmpty ? [JapaneseDeinflection.Candidate(term: term, kind: .any, reasons: [])] : known
        }
        ordered += deinflected.dropFirst()
        var seen = Set<String>()
        for candidate in ordered {
            guard !Task.isCancelled else { return nil }
            guard seen.insert(candidate.term + "|" + "\(candidate.kind)").inserted else { continue }
            let ids = db.integers("SELECT entry FROM keys WHERE key = ?1 ORDER BY rank, rowid LIMIT 6", [.text(candidate.term)])
            for id in ids {
                guard let row = japaneseRow(id, in: db), candidate.kind.accepts(row.codes) else { continue }
                var entry = Self.japaneseEntry(row)
                guard !entry.definitions.isEmpty else { continue }
                // 勉強しました is a form of 勉強する, which the dictionary lists as 勉強.
                let base = candidate.kind == .suru ? candidate.term + "する" : candidate.term
                if candidate.term != clean, base != clean {
                    let reasons = candidate.reasons.isEmpty ? "" : "（" + candidate.reasons.joined(separator: "、") + "）"
                    entry.inflectionNote = "\(clean) → \(base)\(reasons)"
                }
                return entry
            }
        }
        return nil
    }

    struct JapaneseRow: Sendable {
        /// The JMdict entry id.
        var id: Int64 = 0
        var kanji: [String]
        var readings: [String]
        var senses: [JapaneseSense]
        var usuallyKana: Bool
        /// Every part-of-speech code of every sense.
        var codes: [String] { senses.flatMap(\.p) }
    }

    struct JapaneseSense: Decodable, Sendable {
        var p: [String]
        var z: String
        var e: [String]

        private enum CodingKeys: String, CodingKey { case p, z, e }

        init(p: [String], z: String, e: [String]) {
            self.p = p
            self.z = z
            self.e = e
        }

        init(from decoder: any Decoder) throws {
            let container = try decoder.container(keyedBy: CodingKeys.self)
            p = try container.decodeIfPresent([String].self, forKey: .p) ?? []
            z = try container.decodeIfPresent(String.self, forKey: .z) ?? ""
            e = try container.decodeIfPresent([String].self, forKey: .e) ?? []
        }
    }

    private func japaneseRow(_ id: Int64, in db: BundledDictionaryDatabase) -> JapaneseRow? {
        guard let row = db.rows("SELECT kanji, readings, senses, uk FROM entries WHERE id = ?1", [.integer(id)]).first,
              let kanji = row[0].textValue, let readings = row[1].textValue, let json = row[2].textValue,
              let senses = try? JSONDecoder().decode([JapaneseSense].self, from: Data(json.utf8)) else { return nil }
        func forms(_ text: String) -> [String] {
            text.split(separator: "\t").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        }
        return JapaneseRow(id: id, kanji: forms(kanji), readings: forms(readings),
                           senses: senses, usuallyKana: row[3].intValue == 1)
    }

    /// 读屏's `japaneseEntry`: the headword is the first kanji writing, or
    /// the first reading for a word usually written in kana or with no kanji.
    /// The reading is the first one, left out when it is the headword itself
    /// (ドキドキ, する), as on Android.
    static func japaneseEntry(_ row: JapaneseRow) -> BundledDictionaryEntry {
        let firstReading = row.readings.first
        let lemma = (row.usuallyKana ? nil : row.kanji.first) ?? firstReading ?? row.kanji.first ?? ""
        let reading = firstReading == lemma ? nil : firstReading
        let label = JapanesePartOfSpeech.label(row.senses.first?.p ?? [])
        return BundledDictionaryEntry(lemma: lemma, reading: reading,
                                      partOfSpeech: label.isEmpty ? nil : label,
                                      definitions: row.senses.map(japaneseDefinition).filter { !$0.isEmpty },
                                      inflectionNote: nil,
                                      usageNote: BundledDictionaryInfo.japaneseUsageNote,
                                      entryID: row.id)
    }

    /// "股份（share (in a company); stock）"; English only when a sense has
    /// no Chinese gloss.
    static func japaneseDefinition(_ sense: JapaneseSense) -> String {
        let chinese = sense.z.trimmingCharacters(in: .whitespacesAndNewlines)
        let english = sense.e.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
            .joined(separator: "; ")
        if chinese.isEmpty { return english }
        return english.isEmpty ? chinese : chinese + "（" + english + "）"
    }
}

/// One read-only connection with its prepared statements. Not Sendable:
/// only `BundledDictionaryStore` holds it, so it is used from one actor.
final class BundledDictionaryDatabase {
    enum Value: Sendable {
        case integer(Int64)
        case text(String)
        case null

        var intValue: Int64? { if case let .integer(value) = self { return value }; return nil }
        var textValue: String? { if case let .text(value) = self { return value }; return nil }
    }

    private var handle: OpaquePointer?
    private var statements: [String: OpaquePointer] = [:]

    init?(url: URL) {
        guard FileManager.default.fileExists(atPath: url.path) else { return nil }
        var db: OpaquePointer?
        let flags = SQLITE_OPEN_READONLY | SQLITE_OPEN_URI
        guard sqlite3_open_v2(Self.immutableURI(url), &db, flags, nil) == SQLITE_OK, let db else {
            sqlite3_close(db)
            return nil
        }
        handle = db
    }

    deinit {
        for statement in statements.values { sqlite3_finalize(statement) }
        sqlite3_close(handle)
    }

    /// `file:<path>?immutable=1`: the bundle never changes, so SQLite skips
    /// locking and change detection. The path is percent-encoded for the URI.
    static func immutableURI(_ url: URL) -> String {
        var allowed = CharacterSet.urlPathAllowed
        allowed.remove(charactersIn: "?#%")
        let path = url.standardizedFileURL.path
        return "file:" + (path.addingPercentEncoding(withAllowedCharacters: allowed) ?? path) + "?immutable=1"
    }

    private func prepared(_ sql: String) -> OpaquePointer? {
        if let cached = statements[sql] { return cached }
        var statement: OpaquePointer?
        guard let handle, sqlite3_prepare_v2(handle, sql, -1, &statement, nil) == SQLITE_OK, let statement else {
            sqlite3_finalize(statement)
            return nil
        }
        statements[sql] = statement
        return statement
    }

    func rows(_ sql: String, _ arguments: [Value]) -> [[Value]] {
        guard let statement = prepared(sql) else { return [] }
        defer {
            sqlite3_reset(statement)
            sqlite3_clear_bindings(statement)
        }
        let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)
        for (index, argument) in arguments.enumerated() {
            let position = Int32(index + 1)
            switch argument {
            case let .integer(value): sqlite3_bind_int64(statement, position, value)
            case let .text(value): sqlite3_bind_text(statement, position, value, -1, transient)
            case .null: sqlite3_bind_null(statement, position)
            }
        }
        var result: [[Value]] = []
        while sqlite3_step(statement) == SQLITE_ROW {
            var row: [Value] = []
            for column in 0..<sqlite3_column_count(statement) {
                switch sqlite3_column_type(statement, column) {
                case SQLITE_INTEGER: row.append(.integer(sqlite3_column_int64(statement, column)))
                case SQLITE_TEXT: row.append(sqlite3_column_text(statement, column).map { Value.text(String(cString: $0)) } ?? Value.null)
                default: row.append(.null)
                }
            }
            result.append(row)
        }
        return result
    }

    func integers(_ sql: String, _ arguments: [Value]) -> [Int64] {
        rows(sql, arguments).compactMap { $0.first?.intValue }
    }
}

/// English inflections the form table does not record: regular plurals,
/// tenses and comparisons. Each candidate is checked against the dictionary.
/// Moved unchanged from 读屏 (`DictionaryStore.swift`).
enum EnglishLemma {
    static func candidates(_ word: String) -> [(String, String)] {
        var list: [(String, String)] = []
        func add(_ base: String, _ kind: String) { if base.count >= 2, !list.contains(where: { $0.0 == base }) { list.append((base, kind)) } }
        let w = word.lowercased()
        if w.hasSuffix("'s") { add(String(w.dropLast(2)), "plural") }
        if w.hasSuffix("ies") { add(String(w.dropLast(3)) + "y", "plural") }
        if w.hasSuffix("es") { add(String(w.dropLast(2)), "plural") }
        if w.hasSuffix("s"), !w.hasSuffix("ss") { add(String(w.dropLast()), "plural") }
        if w.hasSuffix("ied") { add(String(w.dropLast(3)) + "y", "past") }
        if w.hasSuffix("ed") {
            let stem = String(w.dropLast(2))
            add(stem, "past"); add(stem + "e", "past")
            if let last = stem.last, stem.dropLast().last == last { add(String(stem.dropLast()), "past") }
        }
        if w.hasSuffix("ing") {
            let stem = String(w.dropLast(3))
            add(stem, "ing"); add(stem + "e", "ing")
            if let last = stem.last, stem.dropLast().last == last { add(String(stem.dropLast()), "ing") }
            if stem.hasSuffix("y") { add(String(stem.dropLast()) + "ie", "ing") }
        }
        if w.hasSuffix("ier") { add(String(w.dropLast(3)) + "y", "comparative") }
        if w.hasSuffix("er") { add(String(w.dropLast(2)), "comparative"); add(String(w.dropLast()), "comparative") }
        if w.hasSuffix("iest") { add(String(w.dropLast(4)) + "y", "superlative") }
        if w.hasSuffix("est") { add(String(w.dropLast(3)), "superlative"); add(String(w.dropLast(2)), "superlative") }
        return list
    }
}

/// JMdict's part-of-speech codes in the words a Chinese learner knows.
/// Moved unchanged from 读屏 (`DictionaryStore.swift`).
enum JapanesePartOfSpeech {
    static func label(_ codes: [String]) -> String {
        var names: [String] = []
        for code in codes {
            let name: String?
            switch code {
            case "n", "n-pref", "n-suf", "n-t", "n-adv": name = "名词"
            case "v1", "v1-s": name = "一段动词"
            case "vk": name = "カ变动词"
            case "vs", "vs-i", "vs-s", "vs-c": name = "する动词"
            case "vz": name = "サ变动词"
            case "vi": name = "自动词"
            case "vt": name = "他动词"
            case "adj-i", "adj-ix": name = "い形容词"
            case "adj-na": name = "な形容词"
            case "adj-no": name = "の形容词"
            case "adj-pn": name = "连体词"
            case "adj-t", "adj-f": name = "形容词"
            case "adv", "adv-to": name = "副词"
            case "prt": name = "助词"
            case "conj": name = "接续词"
            case "int": name = "感叹词"
            case "exp": name = "惯用语"
            case "pn": name = "代词"
            case "pref": name = "前缀"
            case "suf": name = "后缀"
            case "ctr": name = "量词"
            case "aux", "aux-v": name = "助动词"
            case "aux-adj": name = "补助形容词"
            case "num": name = "数词"
            case "cop": name = "系动词"
            default: name = code.hasPrefix("v5") ? "五段动词" : (code.hasPrefix("v2") || code.hasPrefix("v4") ? "古语动词" : nil)
            }
            if let name, !names.contains(name) { names.append(name) }
        }
        return names.prefix(3).joined(separator: " · ")
    }
}

/// Takes a conjugated Japanese word back to the forms a dictionary lists:
/// 食べられなかった → 食べる, 書きたい → 書く, 高すぎる → 高い, 勉強しました → 勉強.
/// Moved unchanged from 读屏 (`JapaneseDeinflection.swift`).
///
/// The rules only propose candidates. Each one is kept only when the
/// dictionary has it with a fitting part of speech, so a rule that also
/// matches some other word does no harm.
enum JapaneseDeinflection {
    enum Kind: Equatable, Sendable {
        /// The word as written, or after removing a copula.
        case any
        /// A verb in its dictionary form.
        case verb
        /// An い adjective.
        case adjective
        /// A noun that takes する.
        case suru

        func accepts(_ codes: [String]) -> Bool {
            switch self {
            case .any: return true
            case .verb: return codes.contains { $0.hasPrefix("v") && $0 != "vs" }
                || codes.contains("vs-i") || codes.contains("vs-s")
            case .adjective: return codes.contains { $0.hasPrefix("adj-i") }
            case .suru: return codes.contains { $0.hasPrefix("vs") }
            }
        }
    }

    struct Candidate: Equatable, Sendable {
        var term: String
        var kind: Kind
        /// What was undone, in order: 过去式, 否定形….
        var reasons: [String]
    }

    private struct Rule: Sendable {
        var from: String, to: String, kind: Kind, reason: String
    }

    private static let godan: [(stem: String, base: String)] = [("い", "う"), ("き", "く"), ("ぎ", "ぐ"), ("し", "す"), ("ち", "つ"),
                                                                ("に", "ぬ"), ("び", "ぶ"), ("み", "む"), ("り", "る")]
    private static let godanA: [(String, String)] = [("わ", "う"), ("か", "く"), ("が", "ぐ"), ("さ", "す"), ("た", "つ"),
                                                     ("な", "ぬ"), ("ば", "ぶ"), ("ま", "む"), ("ら", "る")]
    private static let godanE: [(String, String)] = [("え", "う"), ("け", "く"), ("げ", "ぐ"), ("せ", "す"), ("て", "つ"),
                                                     ("ね", "ぬ"), ("べ", "ぶ"), ("め", "む"), ("れ", "る")]
    private static let godanO: [(String, String)] = [("お", "う"), ("こ", "く"), ("ご", "ぐ"), ("そ", "す"), ("と", "つ"),
                                                     ("の", "ぬ"), ("ぼ", "ぶ"), ("も", "む"), ("ろ", "る")]

    private static let rules: [Rule] = {
        var list: [Rule] = []
        func add(_ from: String, _ to: String, _ kind: Kind, _ reason: String) { list.append(Rule(from: from, to: to, kind: kind, reason: reason)) }
        // Polite forms reduce to ます, which reduces to the dictionary form.
        for (from, reason) in [("ました", "过去式"), ("ません", "否定形"), ("ませんでした", "过去否定形"), ("ましょう", "意志形"), ("まして", "て形")] {
            add(from, "ます", .verb, reason)
        }
        add("ます", "る", .verb, "敬体")
        for (stem, base) in godan { add(stem + "ます", base, .verb, "敬体") }
        // Negative.
        add("ない", "る", .verb, "否定形")
        for (stem, base) in godanA { add(stem + "ない", base, .verb, "否定形") }
        add("こない", "くる", .verb, "否定形"); add("しない", "する", .verb, "否定形")
        for (from, reason) in [("なかった", "过去否定形"), ("なくて", "否定て形"), ("なければ", "否定假定形"), ("なきゃ", "否定假定形"),
                               ("なくちゃ", "否定假定形"), ("ないで", "否定て形"), ("ず", "否定形")] {
            add(from, "ない", .verb, reason)
        }
        // Past and て form.
        for (ending, reason) in [("た", "过去式"), ("て", "て形")] {
            let voiced = ending == "た" ? "だ" : "で"
            // 行った/行って is 行く far more often than 行う: tried first
            // (Jerreader 2.2.3; the Screenreader rules had it after った→う).
            add("行っ" + ending, "行く", .verb, reason); add("いっ" + ending, "いく", .verb, reason)
            add(ending, "る", .verb, reason)
            add("い" + ending, "く", .verb, reason); add("い" + voiced, "ぐ", .verb, reason)
            add("し" + ending, "す", .verb, reason)
            for base in ["う", "つ", "る"] { add("っ" + ending, base, .verb, reason) }
            for base in ["ぬ", "ぶ", "む"] { add("ん" + voiced, base, .verb, reason) }
            add("き" + ending, "くる", .verb, reason); add("来" + ending, "来る", .verb, reason)
        }
        // Continuing and finished actions go back to the て form.
        for (from, reason) in [("ている", "进行体"), ("てる", "进行体"), ("ていた", "进行体"), ("てた", "进行体"), ("ています", "进行体"),
                               ("ていない", "进行体"), ("てしまう", "完成体"), ("てしまった", "完成体"), ("ちゃう", "完成体"),
                               ("ちゃった", "完成体"), ("てください", "请求"), ("てくれる", "授受"), ("てもらう", "授受"),
                               ("てある", "存续体"), ("ておく", "准备体")] {
            add(from, "て", .verb, reason)
        }
        for (from, reason) in [("でいる", "进行体"), ("でる", "进行体"), ("でいた", "进行体"), ("でいます", "进行体"),
                               ("じゃう", "完成体"), ("じゃった", "完成体"), ("でください", "请求")] {
            add(from, "で", .verb, reason)
        }
        // Wishes go through the ます stem.
        add("たい", "ます", .verb, "愿望形")
        for (from, reason) in [("たかった", "愿望形"), ("たくない", "愿望形"), ("たくて", "愿望形")] { add(from, "たい", .verb, reason) }
        // Passive, potential, causative.
        add("られる", "る", .verb, "被动/可能形")
        for (stem, base) in godanA { add(stem + "れる", base, .verb, "被动形") }
        for (stem, base) in godanE { add(stem + "る", base, .verb, "可能形") }
        add("させる", "る", .verb, "使役形")
        for (stem, base) in godanA { add(stem + "せる", base, .verb, "使役形") }
        add("られた", "られる", .verb, "过去式"); add("られない", "られる", .verb, "否定形")
        // Conditional, volitional, imperative.
        for (stem, base) in godanE { add(stem + "ば", base, .verb, "假定形") }
        add("たら", "た", .verb, "假定形"); add("だら", "だ", .verb, "假定形")
        add("よう", "る", .verb, "意志形")
        for (stem, base) in godanO { add(stem + "う", base, .verb, "意志形") }
        add("ろ", "る", .verb, "命令形")
        for (stem, base) in godanE { add(stem, base, .verb, "命令形") }
        // い adjectives.
        for (from, reason) in [("かった", "过去式"), ("くない", "否定形"), ("くなかった", "过去否定形"), ("くて", "て形"), ("ければ", "假定形"),
                               ("く", "连用形"), ("さ", "名词化"), ("そう", "样态"), ("すぎる", "过度"), ("かったら", "假定形")] {
            add(from, "い", .adjective, reason)
        }
        // Nouns and な adjectives with a copula.
        for (from, reason) in [("です", "敬体"), ("でした", "过去式"), ("だ", ""), ("だった", "过去式"), ("じゃない", "否定形"),
                               ("ではない", "否定形"), ("な", "连体形"), ("に", "副词用法")] {
            add(from, "", .any, reason)
        }
        // Nouns that take する.
        for (from, reason) in [("する", ""), ("します", "敬体"), ("しました", "过去式"), ("した", "过去式"), ("して", "て形"),
                               ("しない", "否定形"), ("される", "被动形"), ("させる", "使役形"), ("できる", "可能形"),
                               ("しています", "进行体"), ("している", "进行体")] {
            add(from, "", .suru, reason)
        }
        return list
    }()

    /// The word itself first, then shallower guesses before deeper ones.
    static func candidates(_ word: String, depth: Int = 4) -> [Candidate] {
        var result = [Candidate(term: word, kind: .any, reasons: [])]
        var frontier = result
        var seen: Set<String> = [word]
        for _ in 0..<depth {
            var next: [Candidate] = []
            for candidate in frontier {
                for rule in rules where candidate.term.hasSuffix(rule.from) && candidate.term.count > rule.from.count - (rule.to.isEmpty ? 0 : 1) {
                    let stem = String(candidate.term.dropLast(rule.from.count))
                    let term = stem + rule.to
                    guard !term.isEmpty, term != candidate.term else { continue }
                    // A rule that ends in the ます or て form keeps going; the
                    // kind it reaches is the one that must match.
                    let reasons = rule.reason.isEmpty ? candidate.reasons : [rule.reason] + candidate.reasons
                    let found = Candidate(term: term, kind: rule.kind, reasons: reasons)
                    let key = term + "|" + "\(rule.kind)"
                    guard seen.insert(key).inserted else { continue }
                    next.append(found)
                }
            }
            result += next
            frontier = next
            if frontier.isEmpty { break }
        }
        return result
    }
}

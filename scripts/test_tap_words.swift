import CryptoKit
import Foundation

// Host test for the tap-word segmentation (2.10.0 R3, TapWordSegmenter.swift).
//  1. sha256 of the two bundled data files;
//  2. every case of shared/parity/tap_word_units.json: the units of the text and the unit of each tap must equal
//     shared/parity/tap_word_units_reference.json (the output of prework/tap-seg/segment.py) exactly;
//  3. accuracy against the expectations of tap_word_units.json (all, not uncertain, per language);
//  4. time per tap (median, p95);
//  5. the reader's present NLTokenizer tap path (ReaderWordSegmenter) on the same taps: accuracy only;
//  6. the lazily built shared table and its one-scalar fallback.
// Run from the repository root (safe_ios_validation.py host-test does).

/// Stand-in for the app's TranslationCacheStore (ReaderSentenceSegmentation.swift calls it); same body.
enum TranslationCacheStore {
    nonisolated static func normalizedText(_ text: String) -> String {
        text
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .precomposedStringWithCanonicalMapping
    }
}

@main
struct TapWordsHostTests {
    static var checks = 0
    static var failures = 0

    static func expect(_ condition: Bool, _ label: String) {
        checks += 1
        if !condition {
            failures += 1
            print("FAIL \(label)")
        }
    }

    static func sha256(_ path: String) -> String {
        guard let data = FileManager.default.contents(atPath: path) else { return "unreadable" }
        return SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    static func now() -> UInt64 { DispatchTime.now().uptimeNanoseconds }

    struct Expected {
        let start: Int?
        let end: Int?
        let function: Bool
    }

    // Function-word tables for scoring the reader's words (the same ones the Python score.py uses for raw tokens).
    static let jaFunction: Set<String> = [
        "は", "が", "を", "に", "で", "と", "も", "へ", "の", "や", "か", "ね", "よ", "な", "わ",
        "ぞ", "ぜ", "さ", "し", "ば", "から", "まで", "より", "ので", "のに", "けど", "けれど",
        "けれども", "ながら", "だけ", "しか", "ほど", "くらい", "ぐらい", "など", "ばかり", "こそ",
        "でも", "さえ", "すら", "って", "とか", "ねえ", "なあ", "よね", "かな", "かしら",
        "だ", "です", "でした", "だった", "でしょう", "だろう", "である",
    ]
    static let zhFunction: Set<String> = ["的", "地", "得", "了", "着", "过", "吗", "呢", "吧", "啊"]

    static func isSymbolText(_ s: String) -> Bool {
        let scalars = Array(s.unicodeScalars)
        return !scalars.isEmpty && scalars.allSatisfy { v in
            let c = TapChars.cls(v.value)
            return c == .P || c == .M
        }
    }

    static func utf16Slice(_ text: String, _ s: Int, _ e: Int) -> String {
        let u = Array(text.utf16)
        return String(decoding: u[s ..< e], as: UTF16.self)
    }

    static func percentile(_ sorted: [Double], _ p: Double) -> Double {
        if sorted.isEmpty { return 0 }
        let rank = Int((p * Double(sorted.count)).rounded(.up))
        return sorted[min(max(rank - 1, 0), sorted.count - 1)]
    }

    static func main() throws {
        // 1. data files
        let jaPath = "shared/data/ja_lexicon.tsv"
        let zhPath = "shared/data/zh_words.txt"
        expect(sha256(jaPath) == "d242e77bd4ac9fd0ae5e551994e69a89e574182f0fb77e39d8fc8e3d16cb6447", "sha256 ja_lexicon.tsv")
        expect(sha256(zhPath) == "606d9df05419f493bfeb07399368d8b356d6cc7d2e598bc3dde55e16fd26162d", "sha256 zh_words.txt")

        // NFKC on this platform leaves the scalars the lookup shortcut skips it for unchanged.
        var nfkcDiff = 0
        for r in [0x3041 ... 0x3096, 0x30A1 ... 0x30F6, 0x4E00 ... 0x9FFF] {
            for v in r {
                guard let sc = Unicode.Scalar(UInt32(v)) else { continue }
                let s = String(Character(sc))
                if Array(s.precomposedStringWithCompatibilityMapping.unicodeScalars) != [sc] { nfkcDiff += 1 }
            }
        }
        expect(nfkcDiff == 0, "NFKC is the identity on the lookup-shortcut ranges (\(nfkcDiff) differ)")

        // The build of the tables.
        let buildStart = now()
        guard let jaData = FileManager.default.contents(atPath: jaPath), let zhData = FileManager.default.contents(atPath: zhPath) else {
            print("FAIL data files unreadable")
            exit(1)
        }
        let lexicon = TapWordLexicon(jaTSV: jaData, zhWords: zhData)
        let buildMs = Double(now() - buildStart) / 1_000_000
        print("tables built in \(String(format: "%.0f", buildMs)) ms: ja keys \(lexicon.ja.count), zh words \(lexicon.zh.count)")
        expect(lexicon.ja.count == 45_879, "ja lexicon has 45879 keys (got \(lexicon.ja.count))")
        expect(lexicon.zh.count == 71_667, "zh word list has 71667 words (got \(lexicon.zh.count))")
        let segmenter = TapWordSegmenter(lexicon: lexicon)
        // Warm up the lazily built static tables so the first timed tap is not charged for them.
        _ = segmenter.unitAt(text: "食べた", language: .ja, utf16Offset: 0)

        // 2. against the reference
        let fixture = try Fixtures.load("tap_word_units.json")
        let reference = try Fixtures.load("tap_word_units_reference.json")
        let cases = fixture["cases"] as! [[String: Any]]
        let refCases = reference["cases"] as! [[String: Any]]
        expect(cases.count == refCases.count && cases.count == 60, "60 cases in fixture and reference")
        var refByID: [String: [String: Any]] = [:]
        for c in refCases { refByID[c["id"] as! String] = c }

        var caseMatches = 0
        var tapMatches = 0
        var tapTotal = 0
        var times: [Double] = []
        var accAll = (ok: 0, n: 0)
        var accCertain = (ok: 0, n: 0)
        var accLang: [String: (ok: Int, n: Int)] = [:]
        var expectationMisses: [String] = []
        var readerAll = (ok: 0, n: 0)
        var readerCertain = (ok: 0, n: 0)
        var readerLang: [String: (ok: Int, n: Int)] = [:]
        var readerWord = (ok: 0, n: 0)       // taps whose expectation is a content word: range equality only
        var readerMisses: [String] = []

        for c in cases {
            let id = c["id"] as! String
            let langName = c["language"] as! String
            guard let lang = TapWordLanguage(rawValue: langName), let ref = refByID[id] else {
                expect(false, "\(id): language or reference missing")
                continue
            }
            let text = c["text"] as! String
            var caseOK = true

            // units of the whole text
            let units = segmenter.units(text: text, language: lang)
            let refUnits = (ref["units"] as! [[Any]]).map { ($0[0] as! Int, $0[1] as! Int, $0[2] as! Bool) }
            let got = units.map { ($0.start, $0.end, $0.isFunction) }
            if got.count != refUnits.count || !zip(got, refUnits).allSatisfy({ $0 == $1 }) {
                caseOK = false
                print("DIFF \(id) units: got \(got) want \(refUnits)")
            }

            // taps
            let taps = c["taps"] as! [[String: Any]]
            let refTaps = ref["taps"] as! [[String: Any]]
            expect(taps.count == refTaps.count, "\(id): tap count")
            let ruby = c["ruby"] as? [[String: Any]]
            for (k, tap) in taps.enumerated() {
                tapTotal += 1
                let on = tap["on"] as! String
                let at: Int
                if on == "ruby", let ruby, let idx = int(tap["rubyIndex"]) {
                    at = int(ruby[idx]["start"])!
                } else {
                    at = int(tap["at"])!
                }
                let t0 = now()
                let unit = segmenter.unitAt(text: text, language: lang, utf16Offset: at)
                times.append(Double(now() - t0) / 1_000_000)

                // identical to the reference
                let refTap = refTaps[k]
                expect(int(refTap["textAt"]) == at, "\(id) tap \(k): reference textAt \(String(describing: refTap["textAt"])) vs \(at)")
                var same: Bool
                if isNull(refTap["unit"]) {
                    same = unit == nil
                } else {
                    let r = refTap["unit"] as! [Any]
                    same = unit != nil && unit!.start == (r[0] as! Int) && unit!.end == (r[1] as! Int) && unit!.isFunction == (r[2] as! Bool)
                }
                if same { tapMatches += 1 } else {
                    caseOK = false
                    print("DIFF \(id) tap \(k) at \(at): got \(unit.map { "[\($0.start),\($0.end),\($0.isFunction)]" } ?? "nil") want \(String(describing: refTap["unit"]))")
                }

                // against the expectation
                let expected = Expected(start: isNull(tap["start"]) ? nil : int(tap["start"]), end: isNull(tap["end"]) ? nil : int(tap["end"]),
                                        function: (tap["function"] as? Bool) ?? false)
                let uncertain = (tap["uncertain"] as? Bool) ?? false
                let right: Bool
                if expected.start == nil {
                    right = unit == nil
                } else {
                    right = unit != nil && unit!.start == expected.start && unit!.end == expected.end && unit!.isFunction == expected.function
                }
                accAll.n += 1; if right { accAll.ok += 1 }
                if !uncertain { accCertain.n += 1; if right { accCertain.ok += 1 } }
                var l = accLang[langName] ?? (0, 0); l.n += 1; if right { l.ok += 1 }; accLang[langName] = l
                if !right { expectationMisses.append("\(id)@\(at)\(uncertain ? " (uncertain)" : "")") }

                // the reader's present path
                let code: LanguageCode = lang == .ja ? .japanese : (lang == .en ? .english : .simplifiedChinese)
                let word = ReaderWordSegmenter.word(in: text, utf16Offset: at, language: code)
                let readerRight: Bool
                if expected.start == nil {
                    readerRight = word == nil
                } else if let w = word {
                    let s = w.utf16Range.lowerBound
                    let e = w.utf16Range.upperBound
                    let surface = utf16Slice(text, s, min(e, text.utf16.count))
                    let isFn: Bool
                    switch lang {
                    case .ja: isFn = jaFunction.contains(surface)
                    case .en: isFn = ["a", "an", "the"].contains(surface.lowercased())
                    case .zh: isFn = zhFunction.contains(surface)
                    }
                    readerRight = s == expected.start && e == expected.end && isFn == expected.function
                } else {
                    // no word: right only where the expectation is a symbol (no request either way)
                    let want = utf16Slice(text, expected.start!, expected.end!)
                    readerRight = expected.function && isSymbolText(want)
                }
                readerAll.n += 1; if readerRight { readerAll.ok += 1 }
                if !uncertain { readerCertain.n += 1; if readerRight { readerCertain.ok += 1 } }
                var rl = readerLang[langName] ?? (0, 0); rl.n += 1; if readerRight { rl.ok += 1 }; readerLang[langName] = rl
                if let w = word, expected.start != nil, !expected.function {
                    readerWord.n += 1
                    if w.utf16Range.lowerBound == expected.start && w.utf16Range.upperBound == expected.end { readerWord.ok += 1 }
                } else if word == nil, expected.start != nil, !expected.function {
                    readerWord.n += 1
                }
                if !readerRight { readerMisses.append("\(id)@\(at)") }
            }
            if caseOK { caseMatches += 1 }
        }
        expect(caseMatches == cases.count, "every case equals the reference (\(caseMatches)/\(cases.count))")
        expect(tapMatches == tapTotal, "every tap equals the reference (\(tapMatches)/\(tapTotal))")

        // 3. report
        print("REFERENCE: cases \(caseMatches)/\(cases.count), taps \(tapMatches)/\(tapTotal)")
        func pct(_ a: (ok: Int, n: Int)) -> String { "\(a.ok)/\(a.n) (\(String(format: "%.1f", a.n == 0 ? 0 : 100.0 * Double(a.ok) / Double(a.n)))%)" }
        print("ACCURACY vs expectations: all \(pct(accAll)); not uncertain \(pct(accCertain)); " + ["ja", "en", "zh"].map { "\($0) \(pct(accLang[$0] ?? (0, 0)))" }.joined(separator: "; "))
        print("ACCURACY misses: \(expectationMisses)")
        expect(accCertain.ok * 100 >= accCertain.n * 95, "gate: 95% of the not-uncertain taps")

        // 4. timing
        times.sort()
        print("TIMING per tap (\(times.count) taps, host build): median \(String(format: "%.3f", percentile(times, 0.5))) ms, p95 \(String(format: "%.3f", percentile(times, 0.95))) ms, max \(String(format: "%.3f", times.last ?? 0)) ms")

        // 5. the reader's present segmentation
        print("READER (NLTokenizer path) vs expectations: all \(pct(readerAll)); not uncertain \(pct(readerCertain)); "
              + ["ja", "en", "zh"].map { "\($0) \(pct(readerLang[$0] ?? (0, 0)))" }.joined(separator: "; ")
              + "; content-word taps (range only) \(pct(readerWord))")

        // 6. the shared service
        let slow = TapWordService(loader: {
            Thread.sleep(forTimeInterval: 0.4)
            return (jaData, zhData)
        })
        slow.prepare()
        expect(slow.segmenter(waiting: 0.05) == nil, "service: not ready after 0.05 s of a slow build gives nil")
        let early = slow.unitAt(text: "食べた。", language: .ja, utf16Offset: 1)
        _ = early
        expect(slow.segmenter(waiting: 5) != nil, "service: ready after the build")
        let viaService = slow.unitAt(text: "昨日、友達と映画を見た。", language: .ja, utf16Offset: 9)
        expect(viaService == TapWordUnit(start: 9, end: 11, isFunction: false), "service: 見た is one unit after the build")
        let broken = TapWordService(loader: { nil })
        let fb = broken.unitAt(text: "あ、い", language: .ja, utf16Offset: 1)
        expect(fb == TapWordUnit(start: 1, end: 2, isFunction: true, isFallback: true), "fallback: a symbol is one function unit")
        let fb2 = broken.unitAt(text: "食べた", language: .ja, utf16Offset: 1)
        expect(fb2 == TapWordUnit(start: 1, end: 2, isFunction: false, isFallback: true), "fallback: one scalar")
        expect(broken.unitAt(text: "a b", language: .en, utf16Offset: 1) == nil, "fallback: white space gives nothing")
        let fb3 = TapWordSegmenter.fallbackUnit(text: "x𠮷y", utf16Offset: 2)
        expect(fb3 == TapWordUnit(start: 1, end: 3, isFunction: false, isFallback: true), "fallback: a surrogate pair is one scalar")

        // 7. kanji words a platform tokenizer cut
        for case_ in try Fixtures.load("kanji_word_join.json")["cases"] as? [[String: String]] ?? [] {
            let tokens = (case_["tokens"] ?? "").components(separatedBy: "|")
            let text = tokens.joined()
            var at = text.startIndex
            let ranges = tokens.map { token -> Range<String.Index> in
                let end = text.unicodeScalars.index(at, offsetBy: token.unicodeScalars.count)
                defer { at = end }
                return at ..< end
            }
            let words = KanjiWordJoin.join(in: text, tokens: ranges) { lexicon.jaMask($0) != 0 }
                .map { String(text[$0]) }.joined(separator: "|")
            expect(words == case_["words"], "kanji join \(case_["tokens"] ?? ""): \(words)")
        }

        print("tap-words host test: \(checks) checks, \(failures) failures")
        if failures > 0 { exit(1) }
    }
}

import Foundation

// 2.10.0 R3: the tap-word segmentation (SPEC 4 "识词"). A port of
// prework/tap-seg/segment.py (the truth) following ALGORITHM.md; the bracketed
// numbers in the comments ([C] [B] [J1]...) are the ones of that file. Android's
// twin is shared/.../lexical/TapWordSegmenter.kt. Both read the same two data
// files (shared/data/ja_lexicon.tsv, zh_words.txt) and have to give the same
// unit on every case of shared/parity/tap_word_units.json.
//
// Everything is compared as Unicode scalars (never `String ==`, `hasPrefix`,
// `Character`: those compare by canonical equivalence), lengths count scalars,
// and UTF-16 offsets appear only at the two ends (`unitAt` / `units`).

// MARK: - Public surface

enum TapWordLanguage: String, Sendable {
    case ja
    case en
    case zh

    init(_ code: LanguageCode) {
        switch code {
        case .japanese: self = .ja
        case .english: self = .en
        case .simplifiedChinese: self = .zh
        }
    }
}

/// One tapped unit. Offsets are UTF-16, start inclusive, end exclusive.
/// `isFunction`: a function word or a symbol, which gets no request.
/// `isFallback`: the word tables were not ready in time, so the unit is one
/// scalar (the symbol rule of [C2] still applies); highlight only, no request.
struct TapWordUnit: Equatable, Sendable {
    let start: Int
    let end: Int
    let isFunction: Bool
    var isFallback: Bool = false
}

// MARK: - [C] character classes

enum TapClass: UInt8, Sendable {
    case K, H, T, D, L, S, P, M
}

enum TapChars {
    /// Inclusive ranges, checked in this order; the first hit wins.
    static let ranges: [(lo: UInt32, hi: UInt32, cls: TapClass)] = [
        (0x0009, 0x000D, .S), (0x0020, 0x0020, .S), (0x00A0, 0x00A0, .S),
        (0x2000, 0x200A, .S), (0x2028, 0x2029, .S), (0x202F, 0x202F, .S),
        (0x205F, 0x205F, .S), (0x3000, 0x3000, .S), (0xFEFF, 0xFEFF, .S),
        (0x0030, 0x0039, .D), (0xFF10, 0xFF19, .D),
        (0x0041, 0x005A, .L), (0x0061, 0x007A, .L), (0xFF21, 0xFF3A, .L), (0xFF41, 0xFF5A, .L),
        (0x00C0, 0x00D6, .L), (0x00D8, 0x00F6, .L), (0x00F8, 0x024F, .L),
        (0x0370, 0x03FF, .L), (0x0400, 0x04FF, .L), (0x1E00, 0x1EFF, .L),
        (0x0300, 0x036F, .M), (0x200C, 0x200D, .M), (0x20E3, 0x20E3, .M),
        (0xFE00, 0xFE0F, .M), (0x1F3FB, 0x1F3FF, .M), (0xE0020, 0xE007F, .M), (0xE0100, 0xE01EF, .M),
        (0x3005, 0x3007, .K), (0x30F5, 0x30F6, .K),
        (0x3400, 0x4DBF, .K), (0x4E00, 0x9FFF, .K), (0xF900, 0xFAFF, .K), (0x20000, 0x2FFFF, .K),
        (0x3041, 0x3096, .H), (0x3099, 0x309F, .H),
        (0x30A1, 0x30FA, .T), (0x30FB, 0x30FF, .T), (0x31F0, 0x31FF, .T), (0xFF66, 0xFF9F, .T),
    ]

    static func cls(_ cp: UInt32) -> TapClass {
        // Two shortcuts that give what the table gives (nothing above them overlaps).
        if cp >= 0x4E00 && cp <= 0x9FFF { return .K }
        if cp >= 0x3041 && cp <= 0x3096 { return .H }
        for r in ranges where cp >= r.lo && cp <= r.hi { return r.cls }
        return .P
    }
}

// MARK: - POS bits

/// Part-of-speech tags as bits of a UInt64. Only the tags the algorithm asks
/// about get a bit (38 of the 56 in the file); the others read as 0.
enum TapPOS {
    static let names: [String] = [
        "n", "pn", "adv", "adv-to", "adj-no", "adj-na", "adj-pn", "adj-t", "adj-f", "num", "ctr", "suf", "n-suf",
        "n-pref", "pref", "int", "conj", "exp", "unc", "vs",
        "v5u", "v5u-s", "v5k", "v5k-s", "v5g", "v5s", "v5t", "v5n", "v5b", "v5m", "v5r", "v5r-i", "v5aru",
        "v1", "v1-s", "vk", "vs-i", "adj-i",
    ]
    static let bits: [String: UInt64] = {
        var d: [String: UInt64] = [:]
        for (i, n) in names.enumerated() { d[n] = UInt64(1) << UInt64(i) }
        return d
    }()

    static func mask(_ list: [String]) -> UInt64 {
        var m: UInt64 = 0
        for n in list { m |= bits[n] ?? 0 }
        return m
    }

    static let nounish = mask(["n", "pn", "adv", "adv-to", "adj-no", "adj-na", "adj-pn", "adj-t", "adj-f", "num", "ctr",
                               "suf", "n-suf", "n-pref", "pref", "int", "conj", "exp", "unc", "vs"])
    static let adjNa = mask(["adj-na"])
    static let vs = mask(["vs"])
    static let exp = mask(["exp"])
    static let adjI = mask(["adj-i"])
    static let v1Stem = mask(["v1", "v1-s", "vk"])
    static let v1Dict = mask(["v1", "v1-s", "vk", "vs-i"])
    static let v5ri = mask(["v5r-i"])
    static let advPnAdjPn = mask(["adv", "pn", "adj-pn"])
    static let counter = mask(["ctr", "n-suf", "suf"])
}

// MARK: - [J4] conjugation chain tables

enum TapState: Int, CaseIterable, Sendable {
    case V1, V5A, V5I, V5E, V5O, ONT, OND, DICT, TA, TE, AI, NAI, AID, AIKU, SOU, MASU, MASEN, MASHOU
    case NA, VS, SURU, KURU, V1X, KEIGO, N, END
}

enum TapScalars {
    static func sc(_ s: String) -> [UInt32] { s.unicodeScalars.map { $0.value } }
    static func one(_ s: String) -> UInt32 { s.unicodeScalars.first!.value }
}

enum TapChain {
    typealias Tr = (surf: [UInt32], next: TapState)
    typealias Entry = (accepting: Bool, trans: [Tr])

    static func tr(_ list: [(String, TapState)]) -> [Tr] {
        list.map { (TapScalars.sc($0.0), $0.1) }
    }

    /// Rows of the u-kana: a i u e o (ROWS).
    static let rowChars: [(u: String, a: String, i: String, e: String, o: String)] = [
        ("う", "わ", "い", "え", "お"), ("く", "か", "き", "け", "こ"), ("ぐ", "が", "ぎ", "げ", "ご"),
        ("す", "さ", "し", "せ", "そ"), ("つ", "た", "ち", "て", "と"), ("ぬ", "な", "に", "ね", "の"),
        ("ぶ", "ば", "び", "べ", "ぼ"), ("む", "ま", "み", "め", "も"), ("る", "ら", "り", "れ", "ろ"),
    ]
    static func row(_ u: String) -> (a: String, i: String, e: String, o: String) {
        for r in rowChars where r.u == u { return (r.a, r.i, r.e, r.o) }
        return ("", "", "", "")
    }

    /// v5_aux: transitions of a kana v5 auxiliary verb (D2).
    static func v5Aux(_ dictForm: String, onbin: TapState) -> [(String, TapState)] {
        let sc = Array(dictForm.unicodeScalars)
        let stem = String(String.UnicodeScalarView(sc.dropLast()))
        let u = String(sc.last!)
        let r = row(u)
        let onbinKana: String
        if u != "く" && u != "ぐ" {
            onbinKana = onbin == .ONT ? "っ" : "ん"
        } else {
            onbinKana = "い"
        }
        var out: [(String, TapState)] = [
            (dictForm, .DICT), (stem + r.i, .V5I), (stem + r.e, .V5E), (stem + r.o, .V5O), (stem + onbinKana, onbin),
        ]
        if dictForm != "ある" { out.append((stem + r.a, .V5A)) }
        return out
    }

    static let table: [Entry] = {
        var t = [Entry](repeating: (false, []), count: TapState.allCases.count)
        func set(_ s: TapState, _ accepting: Bool, _ list: [(String, TapState)]) {
            t[s.rawValue] = (accepting, tr(list))
        }
        let renyouExt: [(String, TapState)] = [("ま", .MASU), ("た", .AI), ("そう", .SOU), ("ながら", .END), ("なさい", .END)]
        let tt: [(String, TapState)] = [("た", .TA), ("て", .TE), ("たら", .END), ("たり", .END)]
        let dd: [(String, TapState)] = [("だ", .TA), ("で", .TE), ("だら", .END), ("だり", .END)]
        var v1Tr: [(String, TapState)] = [
            ("る", .DICT), ("れば", .END), ("ろ", .END), ("よう", .END), ("られ", .V1), ("させ", .V1), ("な", .NAI),
            ("ず", .END), ("ずに", .END),
        ]
        v1Tr.append(contentsOf: renyouExt)
        v1Tr.append(contentsOf: tt)
        var teAux: [(String, TapState)] = [("い", .V1)]
        teAux.append(contentsOf: v5Aux("ある", onbin: .ONT))
        teAux.append(contentsOf: v5Aux("おく", onbin: .ONT))
        teAux.append(contentsOf: v5Aux("しまう", onbin: .ONT))
        teAux.append(("み", .V1))
        teAux.append(contentsOf: [("くる", .DICT), ("くれば", .END), ("き", .V1), ("こ", .V1)])
        teAux.append(contentsOf: [("いっ", .ONT), ("いか", .V5A), ("いき", .V5I), ("いく", .DICT), ("いけ", .V5E), ("いこ", .V5O)])
        teAux.append(("くれ", .V1))
        teAux.append(contentsOf: v5Aux("もらう", onbin: .ONT))
        teAux.append(("あげ", .V1))
        let ai: [(String, TapState)] = [
            ("い", .AID), ("かった", .TA), ("くて", .TE), ("く", .AIKU), ("ければ", .END), ("そう", .SOU), ("かろう", .END),
        ]
        var keigo: [(String, TapState)] = []
        for stem in ["ござ", "なさ", "くださ", "いらっしゃ", "おっしゃ"] {
            keigo += [(stem + "る", .DICT), (stem + "い", .V5I), (stem + "っ", .ONT), (stem + "ら", .V5A),
                      (stem + "れ", .V5E), (stem + "ろ", .V5O)]
        }
        set(.V1, true, v1Tr)
        set(.V5A, false, [("な", .NAI), ("れ", .V1), ("せ", .V1), ("され", .V1), ("ず", .END), ("ずに", .END), ("ぬ", .END)])
        set(.V5I, true, renyouExt)
        set(.V5E, true, v1Tr + [("ば", TapState.END)])
        set(.V5O, false, [("う", .END)])
        set(.ONT, false, tt)
        set(.OND, false, dd)
        set(.DICT, true, [("だろう", .END), ("でしょう", .END)])
        set(.TA, true, [("だろう", .END), ("でしょう", .END)])
        set(.TE, true, teAux)
        set(.AI, false, ai)
        set(.NAI, false, [("いで", TapState.TE)] + ai)
        set(.AID, true, [("です", .END), ("だろう", .END), ("でしょう", .END)])
        set(.AIKU, true, [("な", .AI)])
        set(.SOU, true, [("だ", .END), ("です", .END), ("な", .END), ("に", .END), ("だった", .END), ("でした", .END)])
        set(.MASU, false, [("す", .END), ("した", .TA), ("せん", .MASEN), ("しょう", .MASHOU), ("して", .TE)])
        set(.MASEN, true, [("でした", .END), ("か", .END)])
        set(.MASHOU, true, [("か", .END)])
        set(.NA, true, [("な", .END), ("に", .END), ("だ", .END), ("だった", .END), ("だろう", .END), ("です", .END),
                        ("でした", .END), ("でしょう", .END), ("で", .END), ("ではな", .AI), ("じゃな", .AI)])
        set(.VS, false, [("する", .DICT), ("すれば", .END), ("し", .V1), ("され", .V1), ("させ", .V1), ("でき", .V1), ("せず", .END)])
        set(.SURU, false, [("する", .DICT), ("すれば", .END), ("し", .V1), ("され", .V1), ("させ", .V1), ("せず", .END)])
        set(.KURU, false, [("くる", .DICT), ("くれば", .END), ("き", .V1X), ("こ", .V1X)])
        set(.V1X, false, v1Tr)
        set(.KEIGO, false, keigo)
        set(.N, true, [])
        set(.END, true, [])
        return t
    }()
}

// MARK: - Data: the two word tables

/// The word tables, built once and then read only: the Japanese POS map
/// (`ja_lexicon.tsv`, the [J1] map) and the Chinese word set (`zh_words.txt`).
final class TapWordLexicon: Sendable {
    let ja: [String: UInt64]
    let zh: Set<[UInt32]>

    init(jaTSV: Data, zhWords: Data) {
        var map: [String: UInt64] = [:]
        map.reserveCapacity(50_000)
        var tagCache: [String: UInt64] = [:]
        jaTSV.withUnsafeBytes { (raw: UnsafeRawBufferPointer) in
            let bytes = raw.bindMemory(to: UInt8.self)
            var lineStart = 0
            let count = bytes.count
            while lineStart < count {
                var lineEnd = lineStart
                while lineEnd < count && bytes[lineEnd] != 0x0A { lineEnd += 1 }
                var end = lineEnd
                if end > lineStart && bytes[end - 1] == 0x0D { end -= 1 }
                if end > lineStart && bytes[lineStart] != 0x23 {
                    var tab = lineStart
                    while tab < end && bytes[tab] != 0x09 { tab += 1 }
                    if tab < end {
                        let key = String(decoding: UnsafeBufferPointer(rebasing: bytes[lineStart ..< tab]), as: UTF8.self)
                        var mask: UInt64 = 0
                        var tagStart = tab + 1
                        while tagStart <= end {
                            var tagEnd = tagStart
                            while tagEnd < end && bytes[tagEnd] != 0x2C { tagEnd += 1 }
                            if tagEnd > tagStart {
                                let tag = String(decoding: UnsafeBufferPointer(rebasing: bytes[tagStart ..< tagEnd]), as: UTF8.self)
                                if let cached = tagCache[tag] {
                                    mask |= cached
                                } else {
                                    let bit = TapPOS.bits[tag] ?? 0
                                    tagCache[tag] = bit
                                    mask |= bit
                                }
                            }
                            tagStart = tagEnd + 1
                        }
                        map[key, default: 0] |= mask
                    }
                }
                lineStart = lineEnd + 1
            }
        }
        ja = map

        var words = Set<[UInt32]>()
        words.reserveCapacity(80_000)
        zhWords.withUnsafeBytes { (raw: UnsafeRawBufferPointer) in
            let bytes = raw.bindMemory(to: UInt8.self)
            var lineStart = 0
            let count = bytes.count
            while lineStart < count {
                var lineEnd = lineStart
                while lineEnd < count && bytes[lineEnd] != 0x0A { lineEnd += 1 }
                if lineEnd > lineStart {
                    let word = String(decoding: UnsafeBufferPointer(rebasing: bytes[lineStart ..< lineEnd]), as: UTF8.self)
                    let scalars = word.unicodeScalars.map { $0.value }
                    if !scalars.isEmpty { words.insert(scalars) }
                }
                lineStart = lineEnd + 1
            }
        }
        zh = words
    }

    /// [J1] lookup: NFKC of the key (only for the lookup, never for the text), then the map.
    func jaMask(_ key: [UInt32]) -> UInt64 {
        var plain = true
        for v in key where !((v >= 0x3041 && v <= 0x3096) || (v >= 0x4E00 && v <= 0x9FFF) || (v >= 0x30A1 && v <= 0x30F6)) {
            plain = false
            break
        }
        var view = String.UnicodeScalarView()
        for v in key { view.append(Unicode.Scalar(v) ?? "\u{FFFD}") }
        let s = String(view)
        return ja[plain ? s : s.precomposedStringWithCompatibilityMapping] ?? 0
    }
}

// MARK: - Segmenter

private enum TapKind { case noun, word, sym, kata, num, fn, prefix, kana }

private struct TapUnitInternal {
    var a: Int
    var b: Int
    var fn: Bool
    var kind: TapKind
    var pos: UInt64
}

/// Constants of the Japanese rules, as scalars.
private enum TapJa {
    static let jaFunction: [[UInt32]] = [
        "は", "が", "を", "に", "で", "と", "も", "へ", "の", "や", "か", "ね", "よ", "な", "わ",
        "ぞ", "ぜ", "さ", "し", "ば", "から", "まで", "より", "ので", "のに", "けど", "けれど",
        "けれども", "ながら", "だけ", "しか", "ほど", "くらい", "ぐらい", "など", "ばかり", "こそ",
        "でも", "さえ", "すら", "って", "とか", "ねえ", "なあ", "よね", "かな", "かしら",
        "だ", "です", "でした", "だった", "でしょう", "だろう", "である",
    ].map { TapScalars.sc($0) }.sorted { $0.count > $1.count }   // longest first; the order among equals does not matter

    static let honorifics: [[UInt32]] = ["さん", "さま", "様", "くん", "君", "ちゃん", "氏", "殿"].map { TapScalars.sc($0) }
    static let kanjiNum: Set<UInt32> = Set(TapScalars.sc("〇一二三四五六七八九十百千万億兆"))
    static let counterExtra: Set<UInt32> = Set(TapScalars.sc("円元秒杯足週点着位"))
    static let counterTail: Set<UInt32> = Set(TapScalars.sc("間目半"))
    static let innerParticles: Set<UInt32> = Set(TapScalars.sc("はがをにでともへ"))

    static let rowOrder: [UInt32] = TapScalars.sc("うくぐすつぬぶむる")
    /// u -> (a, i, e, o)
    static let rows: [UInt32: (a: UInt32, i: UInt32, e: UInt32, o: UInt32)] = {
        var d: [UInt32: (a: UInt32, i: UInt32, e: UInt32, o: UInt32)] = [:]
        for r in TapChain.rowChars {
            d[TapScalars.one(r.u)] = (TapScalars.one(r.a), TapScalars.one(r.i), TapScalars.one(r.e), TapScalars.one(r.o))
        }
        return d
    }()
    static let v5Pos: [UInt32: UInt64] = {
        var d: [UInt32: UInt64] = [:]
        d[TapScalars.one("う")] = TapPOS.mask(["v5u", "v5u-s"])
        d[TapScalars.one("く")] = TapPOS.mask(["v5k", "v5k-s"])
        d[TapScalars.one("ぐ")] = TapPOS.mask(["v5g"])
        d[TapScalars.one("す")] = TapPOS.mask(["v5s"])
        d[TapScalars.one("つ")] = TapPOS.mask(["v5t"])
        d[TapScalars.one("ぬ")] = TapPOS.mask(["v5n"])
        d[TapScalars.one("ぶ")] = TapPOS.mask(["v5b"])
        d[TapScalars.one("む")] = TapPOS.mask(["v5m"])
        d[TapScalars.one("る")] = TapPOS.mask(["v5r", "v5r-i", "v5aru"])
        return d
    }()

    struct OnbinItem: Sendable {
        let u: UInt32
        let pos: UInt64
        let state: TapState
    }

    static let onbin: [UInt32: [OnbinItem]] = {
        func item(_ u: String, _ tags: [String], _ st: TapState) -> OnbinItem {
            OnbinItem(u: TapScalars.one(u), pos: TapPOS.mask(tags), state: st)
        }
        var d: [UInt32: [OnbinItem]] = [:]
        var sokuon: [OnbinItem] = []
        sokuon.append(item("う", ["v5u", "v5u-s"], .ONT))
        sokuon.append(item("つ", ["v5t"], .ONT))
        sokuon.append(item("る", ["v5r", "v5r-i", "v5aru"], .ONT))
        sokuon.append(item("く", ["v5k-s"], .ONT))
        d[TapScalars.one("っ")] = sokuon
        var iOnbin: [OnbinItem] = []
        iOnbin.append(item("く", ["v5k"], .ONT))
        iOnbin.append(item("ぐ", ["v5g"], .OND))
        iOnbin.append(item("る", ["v5aru"], .V5I))
        d[TapScalars.one("い")] = iOnbin
        var hatsuon: [OnbinItem] = []
        hatsuon.append(item("ぬ", ["v5n"], .OND))
        hatsuon.append(item("ぶ", ["v5b"], .OND))
        hatsuon.append(item("む", ["v5m"], .OND))
        d[TapScalars.one("ん")] = hatsuon
        d[TapScalars.one("し")] = [item("す", ["v5s"], .ONT)]
        return d
    }()

    static let ru = TapScalars.one("る")
    static let i = TapScalars.one("い")
}

private enum TapEn {
    static let abbrev: Set<[UInt32]> = Set(["mr", "mrs", "ms", "dr", "st", "jr", "sr", "prof", "vs", "etc", "no", "fig", "vol", "inc", "ltd", "co"].map { TapScalars.sc($0) })
    static let articles: Set<[UInt32]> = Set(["a", "an", "the"].map { TapScalars.sc($0) })
}

private enum TapZh {
    static let function: Set<UInt32> = Set(TapScalars.sc("的地得了着过吗呢吧啊"))
    static let maxWord = 4
}

/// One call's working state: the scalars of the text and their UTF-16 starts.
private final class TapRun {
    let lex: TapWordLexicon
    let cps: [UInt32]
    let cl: [TapClass]
    let off: [Int]          // UTF-16 start of each scalar, plus the total at the end
    let n: Int
    private var cache: [[UInt32]: UInt64] = [:]

    static let terminators: Set<UInt32> = [0x3002, 0xFF01, 0xFF1F, 0x21, 0x3F, 0x0A, 0x0D, 0x2028, 0x2029]

    init(text: String, lex: TapWordLexicon) {
        self.lex = lex
        var cps: [UInt32] = []
        var cl: [TapClass] = []
        var off: [Int] = []
        cps.reserveCapacity(text.utf8.count)
        var o = 0
        for sc in text.unicodeScalars {
            let v = sc.value
            cps.append(v)
            cl.append(TapChars.cls(v))
            off.append(o)
            o += v > 0xFFFF ? 2 : 1
        }
        off.append(o)
        self.cps = cps
        self.cl = cl
        self.off = off
        self.n = cps.count
    }

    /// The scalar holding a UTF-16 offset (a low surrogate maps to its scalar), nil outside the text.
    func scalarIndex(atUTF16 at: Int) -> Int? {
        if at < 0 || at >= off[n] { return nil }
        var lo = 0
        var hi = n - 1
        while lo < hi {
            let mid = (lo + hi + 1) / 2
            if off[mid] <= at { lo = mid } else { hi = mid - 1 }
        }
        return lo
    }

    func sub(_ i: Int, _ j: Int) -> [UInt32] { Array(cps[i ..< j]) }

    func lookup(_ key: [UInt32]) -> UInt64 {
        if let m = cache[key] { return m }
        let m = lex.jaMask(key)
        cache[key] = m
        return m
    }

    // MARK: [B] sentences

    /// Scalar range [a, b) of the sentence holding scalar i; a terminator closes the sentence it ends.
    func sentenceBounds(_ i: Int) -> (Int, Int) {
        var a = i
        while a > 0 && !TapRun.terminators.contains(cps[a - 1]) { a -= 1 }
        var b = i
        while b < n && !TapRun.terminators.contains(cps[b]) { b += 1 }
        if b < n { b += 1 }
        return (a, b)
    }

    /// [C2] a P/M scalar plus the marks glued to it; a ZWJ also glues the scalar after it.
    func symbolEnd(_ i: Int, _ b: Int) -> Int {
        var j = i + 1
        while j < b && cl[j] == .M {
            if cps[j] == 0x200D && j + 1 < b { j += 2 } else { j += 1 }
        }
        return j
    }

    func matches(_ j: Int, _ surf: [UInt32]) -> Bool {
        var x = 0
        while x < surf.count {
            if cps[j + x] != surf[x] { return false }
            x += 1
        }
        return true
    }

    // MARK: [J4] chain

    func chainEnd(_ state: TapState, _ j: Int, _ b: Int, _ steps: Int = 0) -> Int {
        let entry = TapChain.table[state.rawValue]
        var best = entry.accepting ? j : -1
        if steps >= 12 { return best }
        for t in entry.trans {
            let k = j + t.surf.count
            if k <= b && matches(j, t.surf) {
                let e = chainEnd(t.next, k, b, steps + 1)
                if e > best { best = e }
            }
        }
        return best
    }

    // MARK: [J5] function words

    func jaFunctionLen(_ i: Int, _ b: Int) -> Int {
        for w in TapJa.jaFunction where i + w.count <= b && matches(i, w) { return w.count }
        return 0
    }

    static func tileable(_ s: [UInt32]) -> Bool {
        var ok = [Bool](repeating: false, count: s.count + 1)
        ok[0] = true
        if s.isEmpty { return true }
        for j in 1 ... s.count {
            for w in TapJa.jaFunction where w.count <= j && ok[j - w.count] {
                var same = true
                var x = 0
                while x < w.count {
                    if s[j - w.count + x] != w[x] { same = false; break }
                    x += 1
                }
                if same { ok[j] = true; break }
            }
        }
        return ok[s.count]
    }

    // MARK: [J3] heads

    func particleInside(_ p: [UInt32]) -> Bool {
        var x = 1
        while x < p.count {
            if TapJa.innerParticles.contains(p[x]) && TapChars.cls(p[x - 1]) == .K
                && (lookup(Array(p[0 ..< x])) & TapPOS.nounish) != 0 {
                return true
            }
            x += 1
        }
        return false
    }

    func headStates(_ p: [UInt32]) -> [(TapState, [UInt32])] {
        var out: [(TapState, [UInt32])] = []
        let pos = lookup(p)
        let last = p[p.count - 1]
        if pos & TapPOS.nounish != 0 {
            out.append((.N, p))
            if pos & TapPOS.adjNa != 0 { out.append((.NA, p)) }
            if pos & TapPOS.vs != 0 { out.append((.VS, p)) }
        }
        if let v5 = TapJa.v5Pos[last], pos & v5 != 0 { out.append((.DICT, p)) }
        if last == TapJa.ru && pos & TapPOS.v1Dict != 0 { out.append((.DICT, p)) }
        if last == TapJa.i && pos & TapPOS.adjI != 0 { out.append((.AID, p)) }
        let withRu = p + [TapJa.ru]
        if lookup(withRu) & TapPOS.v1Stem != 0 { out.append((.V1, withRu)) }
        let withI = p + [TapJa.i]
        if lookup(withI) & TapPOS.adjI != 0 { out.append((.AI, withI)) }
        if p.count >= 2 && TapChars.cls(last) == .H {
            let stem = Array(p[0 ..< p.count - 1])
            for u in TapJa.rowOrder {
                guard let r = TapJa.rows[u] else { continue }
                if last == r.a || last == r.i || last == r.e || last == r.o {
                    let key = stem + [u]
                    let kp = lookup(key)
                    if kp & TapJa.v5Pos[u]! != 0 {
                        if last == r.a && !(u == TapJa.ru && kp & TapPOS.v5ri != 0) {
                            out.append((.V5A, key))
                        } else if last == r.i {
                            out.append((.V5I, key))
                        } else if last == r.e {
                            out.append((.V5E, key))
                        } else if last == r.o {
                            out.append((.V5O, key))
                        }
                    }
                }
            }
            if let list = TapJa.onbin[last] {
                for item in list {
                    let key = stem + [item.u]
                    if lookup(key) & item.pos != 0 { out.append((item.state, key)) }
                }
            }
        }
        return out
    }

    /// [J3] best content candidate at i: (end, kind, pos) or nil.
    fileprivate func jaContent(_ i: Int, _ b: Int, hira: Bool) -> (end: Int, kind: TapKind, pos: UInt64)? {
        // best = (end, headLen, -order, kind, pos)
        var best: (e: Int, len: Int, order: Int, kind: TapKind, pos: UInt64)? = nil
        func greater(_ e: Int, _ len: Int, _ order: Int) -> Bool {
            guard let cur = best else { return true }
            if e != cur.e { return e > cur.e }
            if len != cur.len { return len > cur.len }
            return order > cur.order
        }
        var j = i
        while j < b && j - i < 8 && (cl[j] == .K || cl[j] == .H) { j += 1 }
        var hj = j
        while hj > i {
            let p = sub(i, hj)
            let states = headStates(p)
            for (order, item) in states.enumerated() {
                let st = item.0
                let key = item.1
                if st == .N && hira && TapRun.tileable(p) { continue }
                if (st == .N || st == .NA || st == .VS || lookup(key) & TapPOS.exp != 0) && particleInside(p) { continue }
                let e = chainEnd(st, hj, b)
                if e < 0 { continue }
                let kind: TapKind = (st == .N && e == hj) ? .noun : .word
                if greater(e, hj - i, -order) {
                    best = (e, hj - i, -order, kind, kind == .noun ? lookup(p) : 0)
                }
            }
            hj -= 1
        }
        if hira {
            let fixed: [TapState] = [.SURU, .KURU, .KEIGO]
            for (order, st) in fixed.enumerated() {
                let e = chainEnd(st, i, b)
                if e > i && greater(e, 0, -order) {
                    best = (e, 0, -order, .word, 0)
                }
            }
        }
        guard let r = best else { return nil }
        return (r.e, r.kind, r.pos)
    }

    /// [J6] numeral (+ counter) at i: (numeral end, unit end).
    func jaNumber(_ i: Int, _ b: Int) -> (Int, Int) {
        var j = i
        if cl[i] == .D {
            while j < b && (cl[j] == .D
                || (j > i && (cps[j] == 0x2C || cps[j] == 0x2E || cps[j] == 0xFF0C || cps[j] == 0xFF0E) && j + 1 < b && cl[j + 1] == .D)) {
                j += 1
            }
        } else {
            while j < b && TapJa.kanjiNum.contains(cps[j]) { j += 1 }
        }
        for count in [2, 1] {
            var k = j + count
            if k > b || cl[k - 1] != .K { continue }
            var inside = true
            for x in j ..< k where !(cl[x] == .K || cl[x] == .H) { inside = false; break }
            if !inside { continue }
            let c = sub(j, k)
            if lookup(c) & TapPOS.counter != 0 || (count == 1 && TapJa.counterExtra.contains(c[0])) {
                if k < b && TapJa.counterTail.contains(cps[k]) { k += 1 }
                return (j, k)
            }
        }
        return (j, j)
    }

    // MARK: [J2] Japanese main loop

    fileprivate func jaSegment(_ a: Int, _ b: Int) -> [TapUnitInternal] {
        var out: [TapUnitInternal] = []
        var i = a
        while i < b {
            let c = cl[i]
            if c == .S {
                i += 1
                continue
            }
            if c == .P || c == .M {
                let j = symbolEnd(i, b)
                out.append(TapUnitInternal(a: i, b: j, fn: true, kind: .sym, pos: 0))
                i = j
                continue
            }
            if c == .L {
                var j = i
                while j < b && (cl[j] == .L || cl[j] == .D) { j += 1 }
                out.append(TapUnitInternal(a: i, b: j, fn: false, kind: .word, pos: 0))
                i = j
                continue
            }
            if c == .T {
                var j = i
                while j < b && cl[j] == .T { j += 1 }
                let pos = lookup(sub(i, j))
                var states: [TapState] = []
                if pos & TapPOS.adjNa != 0 { states.append(.NA) }
                if pos & TapPOS.vs != 0 { states.append(.VS) }
                var e = j
                for st in states { e = max(e, chainEnd(st, j, b)) }
                out.append(TapUnitInternal(a: i, b: e, fn: false, kind: e == j ? .kata : .word, pos: 0))
                i = e
                continue
            }
            if c == .D || (c == .K && TapJa.kanjiNum.contains(cps[i])) {
                let (ne, ue) = jaNumber(i, b)
                let cont = c == .K ? jaContent(i, b, hira: false) : nil
                if cont == nil || ue > cont!.end || (ue == cont!.end && ue > ne) {
                    out.append(TapUnitInternal(a: i, b: ue, fn: false, kind: .num, pos: 0))
                    i = ue
                } else {
                    out.append(TapUnitInternal(a: i, b: cont!.end, fn: false, kind: cont!.kind, pos: cont!.pos))
                    i = cont!.end
                }
                continue
            }
            if c == .K {
                if let cont = jaContent(i, b, hira: false) {
                    out.append(TapUnitInternal(a: i, b: cont.end, fn: false, kind: cont.kind, pos: cont.pos))
                    i = cont.end
                } else {
                    out.append(TapUnitInternal(a: i, b: i + 1, fn: false, kind: .noun, pos: 0))
                    i += 1
                }
                continue
            }
            // hiragana [J5]
            let fl = jaFunctionLen(i, b)
            let cont = jaContent(i, b, hira: true)
            if let ct = cont, ct.end - i > fl {
                out.append(TapUnitInternal(a: i, b: ct.end, fn: false, kind: ct.kind, pos: ct.pos))
                i = ct.end
            } else if fl > 0 {
                out.append(TapUnitInternal(a: i, b: i + fl, fn: true, kind: .fn, pos: 0))
                i += fl
            } else {
                let kind: TapKind = (cps[i] == 0x304A || cps[i] == 0x3054) ? .prefix : .kana
                out.append(TapUnitInternal(a: i, b: i + 1, fn: false, kind: kind, pos: 0))
                i += 1
            }
        }
        return jaMerge(out)
    }

    /// [J7] a pure-kanji noun piece read as written with nothing chained.
    private func mergeableNoun(_ u: TapUnitInternal) -> Bool {
        if u.kind != .noun { return false }
        for x in u.a ..< u.b where cl[x] != .K { return false }
        if u.b - u.a >= 2 && u.pos & TapPOS.advPnAdjPn != 0 { return false }
        return true
    }

    private func isHonorific(_ u: TapUnitInternal) -> Bool {
        let len = u.b - u.a
        for h in TapJa.honorifics where h.count == len && matches(u.a, h) { return true }
        return false
    }

    private func jaMerge(_ us: [TapUnitInternal]) -> [TapUnitInternal] {
        var out: [TapUnitInternal] = []
        for u in us {
            if let prev = out.last {
                let adj = prev.b == u.a
                if adj && prev.kind == .kana && u.kind == .kana {
                    out[out.count - 1].b = u.b
                    continue
                }
                if adj && mergeableNoun(prev) && mergeableNoun(u) {
                    out[out.count - 1].b = u.b
                    out[out.count - 1].pos = 0
                    continue
                }
                if adj && prev.kind == .prefix && u.kind == .noun && cl[u.a] == .K {
                    out[out.count - 1].b = u.b
                    out[out.count - 1].kind = .noun
                    out[out.count - 1].pos = 0
                    continue
                }
                if adj && isHonorific(u) && (prev.kind == .kata || mergeableNoun(prev)) {
                    out[out.count - 1].b = u.b
                    out[out.count - 1].kind = .word
                    continue
                }
            }
            out.append(u)
        }
        return out
    }

    // MARK: [E1] English

    func enWordEnd(_ i: Int, _ b: Int) -> Int {
        var j = i
        while true {
            while j < b && (cl[j] == .L || cl[j] == .D || cl[j] == .M) { j += 1 }
            if j + 1 < b && (cl[j + 1] == .L || cl[j + 1] == .D) && j > i {
                let cp = cps[j]
                if (cp == 0x27 || cp == 0x2019) && cl[j - 1] == .L && cl[j + 1] == .L {
                    j += 1
                    continue
                }
                if cp == 0x2D || cp == 0x2010 || cp == 0x2011 {
                    j += 1
                    continue
                }
                if (cp == 0x2C || cp == 0x2E || cp == 0x3A) && cl[j - 1] == .D && cl[j + 1] == .D {
                    j += 1
                    continue
                }
                if cp == 0x2E && j + 2 < b && cps[j + 2] == 0x2E && cl[j - 1] == .L && (j - 1 == i || cps[j - 2] == 0x2E) {
                    j += 1
                    continue
                }
            }
            break
        }
        if j < b && cps[j] == 0x2E {
            let w = nfkcLower(sub(i, j))
            if TapEn.abbrev.contains(w) || (w.count >= 3 && w[1] == 0x2E) { j += 1 }
        }
        return j
    }

    /// NFKC then lower case, as scalars (Python `nfkc(s).lower()`).
    func nfkcLower(_ s: [UInt32]) -> [UInt32] {
        var view = String.UnicodeScalarView()
        for v in s { view.append(Unicode.Scalar(v) ?? "\u{FFFD}") }
        return String(view).precomposedStringWithCompatibilityMapping.lowercased().unicodeScalars.map { $0.value }
    }

    fileprivate func enSegment(_ a: Int, _ b: Int) -> [TapUnitInternal] {
        var out: [TapUnitInternal] = []
        var i = a
        while i < b {
            let c = cl[i]
            if c == .S {
                i += 1
            } else if c == .L || c == .D {
                let j = enWordEnd(i, b)
                out.append(TapUnitInternal(a: i, b: j, fn: TapEn.articles.contains(nfkcLower(sub(i, j))), kind: .word, pos: 0))
                i = j
            } else if c == .K || c == .H || c == .T {
                out.append(TapUnitInternal(a: i, b: i + 1, fn: false, kind: .word, pos: 0))
                i += 1
            } else {
                let j = symbolEnd(i, b)
                out.append(TapUnitInternal(a: i, b: j, fn: true, kind: .sym, pos: 0))
                i = j
            }
        }
        return out
    }

    // MARK: [Z1] [Z2] Chinese

    func zhForward(_ s: [UInt32]) -> [Int] {
        var out: [Int] = []
        var i = 0
        while i < s.count {
            var n = 1
            var k = min(TapZh.maxWord, s.count - i)
            while k >= 2 {
                if lex.zh.contains(Array(s[i ..< i + k])) { n = k; break }
                k -= 1
            }
            out.append(n)
            i += n
        }
        return out
    }

    func zhBackward(_ s: [UInt32]) -> [Int] {
        var out: [Int] = []
        var j = s.count
        while j > 0 {
            var n = 1
            var k = min(TapZh.maxWord, j)
            while k >= 2 {
                if lex.zh.contains(Array(s[j - k ..< j])) { n = k; break }
                k -= 1
            }
            out.append(n)
            j -= n
        }
        return out.reversed()
    }

    func zhPick(_ f: [Int], _ bk: [Int]) -> [Int] {
        if f == bk { return f }
        let kf = (f.count, f.filter { $0 == 1 }.count)
        let kb = (bk.count, bk.filter { $0 == 1 }.count)
        let fwd = kf.0 != kb.0 ? kf.0 < kb.0 : kf.1 < kb.1
        return fwd ? f : bk
    }

    fileprivate func zhSegment(_ a: Int, _ b: Int) -> [TapUnitInternal] {
        var out: [TapUnitInternal] = []
        var i = a
        while i < b {
            let c = cl[i]
            if c == .S {
                i += 1
            } else if c == .K {
                var j = i
                while j < b && cl[j] == .K { j += 1 }
                let s = sub(i, j)
                var x = i
                for n in zhPick(zhForward(s), zhBackward(s)) {
                    out.append(TapUnitInternal(a: x, b: x + n, fn: n == 1 && TapZh.function.contains(cps[x]), kind: .word, pos: 0))
                    x += n
                }
                i = j
            } else if c == .L || c == .D {
                let j = enWordEnd(i, b)
                out.append(TapUnitInternal(a: i, b: j, fn: false, kind: .word, pos: 0))
                i = j
            } else if c == .H || c == .T {
                out.append(TapUnitInternal(a: i, b: i + 1, fn: false, kind: .word, pos: 0))
                i += 1
            } else {
                let j = symbolEnd(i, b)
                out.append(TapUnitInternal(a: i, b: j, fn: true, kind: .sym, pos: 0))
                i = j
            }
        }
        return out
    }

    fileprivate func segment(_ lang: TapWordLanguage, _ a: Int, _ b: Int) -> [TapUnitInternal] {
        switch lang {
        case .ja: return jaSegment(a, b)
        case .zh: return zhSegment(a, b)
        case .en: return enSegment(a, b)
        }
    }
}

/// The segmenter over a built word table. Pure and thread-safe: every call builds its own working state.
struct TapWordSegmenter: Sendable {
    let lexicon: TapWordLexicon

    init(lexicon: TapWordLexicon) {
        self.lexicon = lexicon
    }

    /// Units of the whole text (UTF-16 offsets), sentence by sentence.
    func units(text: String, language: TapWordLanguage) -> [TapWordUnit] {
        let run = TapRun(text: text, lex: lexicon)
        var out: [TapWordUnit] = []
        var a = 0
        while a < run.n {
            let (_, b) = run.sentenceBounds(a)
            for u in run.segment(language, a, b) {
                out.append(TapWordUnit(start: run.off[u.a], end: run.off[u.b], isFunction: u.fn))
            }
            a = b
        }
        return out
    }

    /// The unit under a UTF-16 offset; only the sentence holding it is cut. nil on white space or outside the text.
    func unitAt(text: String, language: TapWordLanguage, utf16Offset at: Int) -> TapWordUnit? {
        let run = TapRun(text: text, lex: lexicon)
        guard let i = run.scalarIndex(atUTF16: at) else { return nil }
        let (a, b) = run.sentenceBounds(i)
        for u in run.segment(language, a, b) where u.a <= i && i < u.b {
            return TapWordUnit(start: run.off[u.a], end: run.off[u.b], isFunction: u.fn)
        }
        return nil
    }

    /// What a tap gets while the tables are not there: the scalar alone, a symbol with the marks glued to it
    /// ([C2]); white space gives nil. Highlight only: the caller sends no request.
    static func fallbackUnit(text: String, utf16Offset at: Int) -> TapWordUnit? {
        var cps: [UInt32] = []
        var off: [Int] = []
        var o = 0
        for sc in text.unicodeScalars {
            cps.append(sc.value)
            off.append(o)
            o += sc.value > 0xFFFF ? 2 : 1
        }
        off.append(o)
        if at < 0 || at >= o || cps.isEmpty { return nil }
        var i = 0
        while i + 1 < cps.count && off[i + 1] <= at { i += 1 }
        let c = TapChars.cls(cps[i])
        if c == .S { return nil }
        var j = i + 1
        var isSymbol = false
        if c == .P || c == .M {
            isSymbol = true
            while j < cps.count && TapChars.cls(cps[j]) == .M {
                if cps[j] == 0x200D && j + 1 < cps.count { j += 2 } else { j += 1 }
            }
        }
        return TapWordUnit(start: off[i], end: off[j], isFunction: isSymbol, isFallback: true)
    }
}

// MARK: - Kanji words a platform tokenizer cut

/// `NLTokenizer` gives 図書|館 and Android's ICU cuts other words, while the
/// dictionary has them whole. Neighbouring all-kanji tokens that make a
/// headword together are one word; the longest wins. Android's twin is in
/// shared/.../lexical/TapWordSegmenter.kt (shared/parity/kanji_word_join.json).
enum KanjiWordJoin {
    static let maximumLength = 8

    static func join(
        in text: String,
        tokens: [Range<String.Index>],
        isHeadword: ([UInt32]) -> Bool
    ) -> [Range<String.Index>] {
        var out: [Range<String.Index>] = []
        out.reserveCapacity(tokens.count)
        var first = 0
        while first < tokens.count {
            var last = first
            var word = kanji(text[tokens[first]])
            var next = first + 1
            while !word.isEmpty, next < tokens.count, tokens[next].lowerBound == tokens[next - 1].upperBound {
                let more = kanji(text[tokens[next]])
                guard !more.isEmpty, word.count + more.count <= maximumLength else { break }
                word += more
                if isHeadword(word) { last = next }
                next += 1
            }
            out.append(tokens[first].lowerBound ..< tokens[last].upperBound)
            first = last + 1
        }
        return out
    }

    /// The scalars of an all-kanji token, empty for any other.
    private static func kanji(_ token: Substring) -> [UInt32] {
        let scalars = token.unicodeScalars.map(\.value)
        let isKanji = scalars.allSatisfy {
            (0x4E00 ... 0x9FFF).contains($0) || (0x3400 ... 0x4DBF).contains($0) || $0 == 0x3005
        }
        return isKanji ? scalars : []
    }
}

// MARK: - The lazily built shared table

/// Builds the word tables once, in the background, and answers taps from them.
/// `prepare()` starts the build (the app calls it when idle, or at the latest when
/// the first translation window opens); a tap before the build is done waits up
/// to `maxWait` seconds and then gets the one-scalar fallback.
final class TapWordService: @unchecked Sendable {
    static let shared = TapWordService()
    static let maxWait: TimeInterval = 1.5

    private let condition = NSCondition()
    private var started = false
    private var failed = false
    private var segmenter: TapWordSegmenter?
    private let loader: @Sendable () -> (ja: Data, zh: Data)?

    init(loader: @escaping @Sendable () -> (ja: Data, zh: Data)? = TapWordService.bundleLoader) {
        self.loader = loader
    }

    static let bundleLoader: @Sendable () -> (ja: Data, zh: Data)? = {
        guard let jaURL = Bundle.main.url(forResource: "ja_lexicon", withExtension: "tsv"),
              let zhURL = Bundle.main.url(forResource: "zh_words", withExtension: "txt"),
              let ja = try? Data(contentsOf: jaURL, options: .mappedIfSafe),
              let zh = try? Data(contentsOf: zhURL, options: .mappedIfSafe)
        else { return nil }
        return (ja, zh)
    }

    var isReady: Bool {
        condition.lock()
        defer { condition.unlock() }
        return segmenter != nil
    }

    /// Starts the build if it has not started. Cheap to call again.
    func prepare() {
        condition.lock()
        if started {
            condition.unlock()
            return
        }
        started = true
        condition.unlock()
        DispatchQueue.global(qos: .utility).async { [self] in
            let built: TapWordSegmenter?
            if let data = loader() {
                built = TapWordSegmenter(lexicon: TapWordLexicon(jaTSV: data.ja, zhWords: data.zh))
            } else {
                built = nil
            }
            condition.lock()
            segmenter = built
            failed = built == nil
            condition.broadcast()
            condition.unlock()
        }
    }

    /// The segmenter once it is built, waiting at most `timeout` seconds; nil if it is not there in time.
    func segmenter(waiting timeout: TimeInterval = TapWordService.maxWait) -> TapWordSegmenter? {
        prepare()
        let deadline = Date(timeIntervalSinceNow: timeout)
        condition.lock()
        defer { condition.unlock() }
        while segmenter == nil && !failed {
            if !condition.wait(until: deadline) { break }
        }
        return segmenter
    }

    /// The entry point of the third batch: the unit under a UTF-16 offset.
    func unitAt(text: String, language: TapWordLanguage, utf16Offset: Int) -> TapWordUnit? {
        if let s = segmenter() {
            return s.unitAt(text: text, language: language, utf16Offset: utf16Offset)
        }
        return TapWordSegmenter.fallbackUnit(text: text, utf16Offset: utf16Offset)
    }
}

import Foundation

/// Shared expectations and prompts live in shared/parity/quiz_quality.json.
/// Only screen obvious defects here. The author may still skip an unhelpful sentence.
enum QuizTextGate {
    private static let mojibake = try! NSRegularExpression(pattern: #"(?:Ã.|â€.?|[縺繧譁]){2}"#)
    private static let words = try! NSRegularExpression(pattern: #"[A-Za-z]+(?:['’][A-Za-z]+)*"#)
    private static let stops = Set("呀啦啊吗呢嘛吧哟哦噢呗诶哈嘿哎哇咯喽嘞哒唉呐呀么笑wW")

    static func clean(_ text: String) -> Bool {
        guard !text.unicodeScalars.contains(where: { scalar in
            switch scalar.properties.generalCategory {
            case .control, .privateUse: return true
            default: return scalar.value == 0xfffd || (0x2e80...0x2fdf).contains(scalar.value) || "丶亅丿亠".unicodeScalars.contains(scalar)
            }
        }) else { return false }
        return mojibake.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)) == nil
    }

    static func line(_ text: String) -> String {
        text.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
    }

    static func admits(_ raw: String, _ translated: String, _ language: String, hasFocus: Bool = false) -> Bool {
        let source = line(raw), translation = line(translated)
        return admitsSource(source, language, hasFocus: hasFocus) && clean(translation) && translation.contains(where: { $0.isLetter }) &&
            source.trimmingCharacters(in: .whitespaces) != translation.trimmingCharacters(in: .whitespaces)
    }

    private static func admitsSource(_ source: String, _ language: String, hasFocus: Bool) -> Bool {
        guard source.utf16.count <= 500, clean(source) else { return false }
        if hasFocus { return source.contains(where: { $0.isLetter }) }
        let text = source.precomposedStringWithCompatibilityMapping
        if language.lowercased().hasPrefix("en") {
            return words.matches(in: text, range: NSRange(text.startIndex..., in: text))
                .filter { String(text[Range($0.range, in: text)!]).lowercased().contains(where: { $0 != "w" }) }.count >= 3
        }
        let content = text.filter { $0.isLetter && !"wW笑".contains($0) }
        return content.count >= (language.hasPrefix("ja") || language.hasPrefix("zh") ? 4 : 1)
    }

    static func key(_ text: String) -> String {
        var s = text.precomposedStringWithCompatibilityMapping.filter { !$0.isWhitespace && !$0.isPunctuation }
        let original = s
        while let last = s.last, stops.contains(last) { s.removeLast() }
        return s.isEmpty ? original : s
    }

    static func distinct(_ options: [String]) -> Bool {
        let keys = options.map(key)
        return keys.count == 4 && !keys.contains("") && Set(keys).count == 4 && options.allSatisfy(clean)
    }

    /// Remove unpaired marks without disturbing a matched quote, or an apostrophe inside a word.
    private static func paired(_ text: String) -> String {
        let pairs: [Character: Character] = ["（": "）", "(": ")", "「": "」", "『": "』", "“": "”", "‘": "’", "\"": "\"", "'": "'"]
        let chars = Array(text)
        var open: [(Character, Int)] = []
        var discard = Set<Int>()
        for (i, char) in chars.enumerated() {
            if (char == "'" || char == "’") && i > 0 && i + 1 < chars.count &&
                chars[i - 1].isASCII && chars[i - 1].isLetter && chars[i + 1].isASCII && chars[i + 1].isLetter { continue }
            if let top = open.last, top.0 == char { open.removeLast() }
            else if let closing = pairs[char] { open.append((closing, i)) }
            else if pairs.values.contains(char) { discard.insert(i) }
        }
        discard.formUnion(open.map { $0.1 })
        return String(chars.indices.filter { !discard.contains($0) }.map { chars[$0] }).trimmingCharacters(in: .whitespaces)
    }

    static func choices(_ answer: String, _ distractors: [String]) -> [String]? {
        var choices = [paired(answer)]
        var seen = Set([key(choices[0])])
        for raw in distractors where clean(raw) {
            let text = paired(raw)
            let normalized = key(text)
            if !normalized.isEmpty && seen.insert(normalized).inserted { choices.append(text) }
            if choices.count == 4 { break }
        }
        guard choices.count == 4 else { return nil }
        let stripped = choices.map { text in
            text.replacingOccurrences(of: #"(?:（[^（）]*）|\([^()]*\))$"#, with: "", options: .regularExpression)
                .trimmingCharacters(in: .whitespaces)
        }
        if zip(choices, stripped).contains(where: { $0 == $1 }) { choices = stripped }
        return distinct(choices) ? choices : nil
    }

    static func contains(_ source: String, _ focus: String) -> Bool {
        let pieces = focus.split(whereSeparator: { $0 == "…" || $0 == "～" })
        var rest = source[...]
        for part in pieces {
            guard let match = rest.range(of: part) else { return false }
            rest = rest[match.upperBound...]
        }
        return !pieces.isEmpty
    }

    /// Recover only complete, individually strict objects in a broken quiz array.
    /// A missing quote/bracket on one row must not swallow the following rows.
    static func recover(_ raw: String) -> JerreaderJSONValue? {
        guard let array = raw.range(of: #""x"\s*:\s*\["#, options: .regularExpression) else { return nil }
        let text = String(raw[array.upperBound...]).replacingOccurrences(
            of: #"\]\s*\}\s*(?:```)?\s*$"#, with: "", options: .regularExpression)
        let pattern = #"\{\s*"(?:i|f|t|d|a|skip|ok|y)"\s*:"#
        var cursor = text.startIndex
        var items: [JerreaderJSONValue] = []
        while let start = text.range(of: pattern, options: .regularExpression, range: cursor..<text.endIndex) {
            cursor = start.upperBound
            let bound = text.range(of: pattern, options: .regularExpression, range: cursor..<text.endIndex)?.lowerBound ?? text.endIndex
            guard let end = text[start.lowerBound..<bound].lastIndex(of: "}"),
                  let value = JerreaderStrictJSON.parse(String(text[start.lowerBound...end])),
                  case .int = value["i"] else { continue }
            items.append(value)
        }
        return items.isEmpty ? nil : .object(["x": .array(items)])
    }
}

enum QuizAuthorPrompt {
    static let system = """
    你给中文读者出外语选择题。每行是：行号、原句、译文。每行最多出一道，只输出JSON：{"x":[...]}。
    原句是乱码、识别错误、残缺，或只是应声、寒暄、玩笑短句，没有值得学的词或语法，就输出{"i":行号,"skip":"原因"}，不要硬出。
    能出就先挑这句里最值得学的一处，再选最合适的题型，输出{"i":行号,"t":题型,"f":"考点","a":"正确答案","d":["错1","错2","错3"],"y":"一句话讲为什么"}：
    w 问词义：f是原句里的词，a和d是中文意思。
    g 问语法：f是原句里的语法形式，a和d是中文说明。
    c 挖空：f是原句里的词，a等于f，d是同类的外语词，填进去意思或语法明显不对。
    m 选译文：f留空，a用给出的译文，d每个只改一处事实（人物、时间、否定、动作、原因、先后），三处各不同。
    f是原句里连着的一段，一字不差，不能带“…”或“～”；前后呼应的语法只写其中一段，在a里说明和什么呼应。先用w、g、c，整句没有突出考点时才用m。
    错误选项要像学习者真会犯的错，但放进这句里必须不成立；近义词、换语气、换标点都不行，也不能和正确答案一样。四个选项长度、写法相近，只写意思本身，不超过15个字，不带原句里别的词的意思。
    文字里需要引号时用「」，不用英文双引号。
    """
    static let audit = "每行是一道选择题：题目、原句、四个选项。你来做题，不计较语气和说法，列出每题说得通的选项编号，可以不止一个，也可以没有；题目本身读不懂就给空。只输出JSON：{\"x\":[{\"i\":题号,\"ok\":[编号]}]}"
}

extension QuizTextGate {
    static func original(_ payload: JerreaderJSONValue) -> String? {
        if let source = payload["source"]?.stringValue { return source }
        if let shown = payload["sentence"]?.stringValue {
            if let blank = payload["blank"]?.stringValue, let gap = shown.range(of: "＿＿") {
                return shown.replacingCharacters(in: gap, with: blank)
            }
            return shown
        }
        if let order = payload["order"]?.arrayValue, let parts = payload["parts"]?.arrayValue {
            var original = ""
            for index in order {
                guard case .int(let n) = index, parts.indices.contains(n), let part = parts[n].stringValue else { return nil }
                original += part
            }
            return original
        }
        if payload["type"]?.stringValue == "context_sense", case .int(let n) = payload["answer"] {
            return payload["options"]?[n]?.stringValue
        }
        return nil
    }

    static func keepUnstarted(_ payload: JerreaderJSONValue, hasFocus: Bool = false) -> Bool {
        guard let source = original(payload) else { return false }
        if payload["y"]?.stringValue != nil { return true }
        let english = source.allSatisfy { !$0.isLetter || $0.isASCII }
        guard admitsSource(line(source), english ? "en" : "ja", hasFocus: hasFocus) else { return false }
        if payload["type"]?.stringValue == "sentence_order" { return true }
        guard let options = payload["options"]?.arrayValue, case .int(let n) = payload["answer"],
              options.indices.contains(n), let correct = options[n].stringValue else { return false }
        let choices = options.compactMap(\.stringValue)
        if payload["type"]?.stringValue == "context_sense" {
            return choices.count == 2 && Set(choices.map(key)).count == 2 && choices.allSatisfy(clean)
        }
        guard distinct(choices) else { return false }
        return payload["type"]?.stringValue != "word_meaning" || admits(source, correct, english ? "en" : "ja", hasFocus: hasFocus)
    }
}

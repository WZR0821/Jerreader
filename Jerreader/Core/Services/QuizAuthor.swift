import Foundation

/// The opt-in reading, order and context questions keep their reviewed protocol.
enum QuizAuthor {
    static let legacy = [QuizTypes.kanjiReading, QuizTypes.sentenceOrder, QuizTypes.contextSense]
    static let codes = [QuizTypes.wordMeaning: "w", QuizTypes.grammarChoice: "g", QuizTypes.cloze: "c"]

    static func plan(_ seeds: [QuizSeed], count: Int, requested: String?) -> [QuizMaterial] {
        let limit = count + (count * 3 + 9) / 10
        if let requested, legacy.contains(requested) {
            let input = seeds.filter { requested == QuizTypes.kanjiReading || $0.kind != "word" || $0.sentences.first?.text != $0.fragment }
            return QuizPlanner.plan(input, count: limit, requested: requested)
        }
        var seen = Set<String>(), result: [QuizMaterial] = []
        for seed in seeds {
            if result.count >= limit { break }
            guard let (key, source) = seed.sentences.first,
                  QuizTextGate.admits(source, seed.meaning, seed.language, hasFocus: seed.kind != "sentence"),
                  seed.kind != "word" || source != seed.fragment || requested == nil || requested == QuizTypes.wordMeaning,
                  seen.insert(source).inserted else { continue }
            result.append(QuizMaterial(index: result.count, type: requested ?? "auto", itemKey: seed.itemKey,
                sentenceKey: key, sentence: source, fragment: seed.kind == "sentence" ? "" : seed.fragment,
                reading: seed.reading, meaning: seed.meaning, language: seed.language))
        }
        return result
    }

    static func system(_ rows: [QuizMaterial]) -> String {
        var system = QuizAuthorPrompt.system + "\n原句是日语、英语或别的外语都照样出，不因为语种跳过。"
        if let type = rows.first?.type, let code = codes[type] { system += "\n这组只出 " + code + "。" }
        if rows.contains(where: { !$0.fragment.isEmpty }) { system += "\n每行第四列是指定的考点：f必须和第四列一字不差，只考它在这句里的意思或用法，不许另挑，也不许加长、缩短；这样的行只出w、g、c。" }
        return system
    }

    static func user(_ rows: [QuizMaterial]) -> String {
        rows.enumerated().map { i, m in
            [String(i), m.sentence, m.meaning] + (m.fragment.isEmpty ? [] : [m.fragment])
        }.map { $0.joined(separator: "\t") }.joined(separator: "\n")
    }
}

struct AuthoredQuizValidator: JerreaderStructuredValidator, Sendable {
    let rows: [QuizMaterial]
    let random: QuizRandom
    func recover(_ text: String) -> JerreaderJSONValue? { QuizTextGate.recover(text) }

    func validate(_ object: JerreaderJSONValue) -> JerreaderValidation<QuizDraft> {
        guard let list = object["x"]?.arrayValue else { return .badStructure }
        var used = Set<Int>(), drafts: [QuizDraft] = [], dropped: [JerreaderDroppedItem] = []
        for (index, row) in list.enumerated() {
            guard case .int(let i) = row["i"], rows.indices.contains(i), used.insert(i).inserted,
                  row["skip"] == nil, let draft = draft(rows[i], row) else {
                dropped.append(.init(index: index, reason: LearningDropReason.invalidItem))
                continue
            }
            drafts.append(draft)
        }
        // An explicit skip, including a whole batch of skips, is not a format failure.
        return .checked(items: drafts, dropped: dropped, modelItemCount: drafts.count)
    }

    private func draft(_ source: QuizMaterial, _ row: JerreaderJSONValue) -> QuizDraft? {
        guard let code = row["t"]?.stringValue, source.type == "auto" || QuizAuthor.codes[source.type] == code,
              let focus = row["f"]?.stringValue, source.fragment.isEmpty || source.fragment == focus,
              let answer = row["a"]?.stringValue, let distractors = row["d"]?.arrayValue,
              let why = row["y"]?.stringValue, !LearningText.isBlank(why), why.utf16.count <= 500 else { return nil }
        guard let cleaned = QuizTextGate.choices(answer, distractors.compactMap(\.stringValue)) else { return nil }
        let options = Array(cleaned.dropFirst())
        let alone = !source.fragment.isEmpty && source.fragment == source.sentence
        guard !alone || code == "w" else { return nil }
        var material = source
        var shown = source.sentence
        let prompt: String
        if code != "m" && !QuizTextGate.contains(source.sentence, focus) { return nil }
        switch code {
        case "w":
            material.type = QuizTypes.wordMeaning
            prompt = alone ? "「\(focus)」是什么意思？" : "「\(focus)」在这句里是什么意思？"
        case "g":
            material.type = QuizTypes.grammarChoice
            prompt = "这句里的「\(focus)」表示什么？"
        case "c":
            guard answer == focus, cleaned[0] == focus, let gap = LearningText.replacingFirst(of: focus, in: shown, with: "＿＿") else { return nil }
            material.type = QuizTypes.cloze
            shown = gap
            prompt = "选出填入空格的词"
        case "m":
            guard focus.isEmpty, answer == source.meaning else { return nil }
            material.type = QuizTypes.wordMeaning
            prompt = "选出正确的译文"
        default: return nil
        }
        material.fragment = code == "m" ? source.sentence : focus
        guard let base = QuizValidator(materials: [material], random: random).choice(material, correct: cleaned[0],
              distractors: options, prompt: prompt, shown: shown, blank: code == "c" ? focus : nil),
              case .object(var fields) = JerreaderStrictJSON.parse(base.payloadJson) else { return nil }
        if alone { fields.removeValue(forKey: "sentence") }
        fields["y"] = .string(why)
        fields["focus"] = .string(focus)
        fields["source"] = .string(source.sentence)
        fields["translation"] = .string(source.meaning)
        fields["kind"] = .string(code)
        if let language = source.language { fields["language"] = .string(language) }
        return QuizDraft(material: material, payloadJson: JerreaderJSONValue.object(fields).serialized(), stem: base.stem)
    }
}

/// Only the question, visible text and four shuffled options go to the independent check.
/// Both question and option numbers are explicitly one-based on the wire.
struct QuizAudit: JerreaderStructuredValidator, Sendable {
    let drafts: [QuizDraft]
    var user: String {
        drafts.enumerated().map { i, draft in
            let p = JerreaderStrictJSON.parse(draft.payloadJson)
            var columns = [String(i + 1), p?["prompt"]?.stringValue ?? "", p?["sentence"]?.stringValue ?? ""]
            for (j, v) in (p?["options"]?.arrayValue ?? []).enumerated() {
                columns.append("\(j + 1). " + (v.stringValue ?? ""))
            }
            return columns.joined(separator: "\t")
        }.joined(separator: "\n")
    }

    func validate(_ object: JerreaderJSONValue) -> JerreaderValidation<QuizDraft> {
        guard let rows = object["x"]?.arrayValue else { return .badStructure }
        var seen = Set<Int>(), valid = Set<Int>()
        for row in rows {
            guard case .int(let i) = row["i"], i > 0, i <= drafts.count else { continue }
            guard seen.insert(i).inserted else { valid.remove(i); continue }
            guard let ok = row["ok"]?.arrayValue, ok.count == 1, case .int(let chosen) = ok[0],
                  case .int(let answer) = JerreaderStrictJSON.parse(drafts[i - 1].payloadJson)?["answer"],
                  chosen == answer + 1 else { continue }
            valid.insert(i)
        }
        let items = drafts.enumerated().compactMap { valid.contains($0.offset + 1) ? $0.element : nil }
        return .checked(items: items, dropped: [], modelItemCount: items.count)
    }
}

extension QuizTextGate {
    static func blockedKey(_ source: String) -> String {
        "quizBlocked:" + LearningText.sha256Hex(line(source))
    }
}

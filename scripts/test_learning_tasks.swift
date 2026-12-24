import CryptoKit
import Foundation

// Host test for the R3 batch-2 logic (LearningTaskLogic.swift, ExamTags.swift): the prompts and validators of 整理,
// 分级 and 备题, the planner, 主动度, the English exam levels, the JLPT list (and the hash of the file that is
// bundled), the reminder times, the limits, the FSRS conversion of old records, and the structured-call flow run over
// the real validators with a scripted answer. Android's LearningTasksTest and ReviewReminderRulesTest are the
// cases; the system sentences are compared with the Kotlin file itself, word for word. Run from the repository
// root (safe_ios_validation.py host-test does).

@main
struct LearningTasksHostTests {
    static var checks = 0
    static var failures = 0

    static func expect(_ condition: Bool, _ label: String) {
        checks += 1
        if !condition {
            failures += 1
            print("FAIL \(label)")
        }
    }

    static let sentences = ["彼は走っている。", "静かな部屋で本を読んだ。"]

    static func parse(_ json: String) -> JerreaderJSONValue { JerreaderStrictJSON.parse(json)! }

    static func reasons<I>(_ result: JerreaderValidation<I>) -> [String] {
        if case let .checked(_, dropped, _) = result { return dropped.map(\.reason) }
        return ["badStructure"]
    }

    static func items<I>(_ result: JerreaderValidation<I>) -> [I] {
        if case let .checked(items, _, _) = result { return items }
        return []
    }

    static func isBadStructure<I>(_ result: JerreaderValidation<I>) -> Bool {
        if case .badStructure = result { return true }
        return false
    }

    /// A result the flow turns into noValidItems: something was sent, nothing survived.
    static func isNoValidItems<I>(_ result: JerreaderValidation<I>) -> Bool {
        if case let .checked(items, _, count) = result { return count > 0 && items.isEmpty }
        return false
    }

    static func main() async throws {
        let root = URL(fileURLWithPath: FileManager.default.currentDirectoryPath)
        try kotlinIdentity(root)
        organize()
        grading()
        quiz()
        try author(root)
        try sentenceChoices(root)
        planner()
        proactivity()
        examTags()
        try jlpt(root)
        reminder()
        limits()
        fsrsBridge()
        await flow()
        print("learning-tasks: \(checks - failures) of \(checks) checks passed")
        exit(failures == 0 ? 0 : 1)
    }

    // MARK: Word for word with Android

    /// The text of `const val SYSTEM = "..."` lines of the Kotlin file, unescaped.
    static func kotlinSystemSentences(_ source: String) -> [String] {
        var out: [String] = []
        for line in source.split(separator: "\n") {
            guard let range = line.range(of: "const val SYSTEM = \"") else { continue }
            var rest = String(line[range.upperBound...])
            guard rest.hasSuffix("\"") else { continue }
            rest.removeLast()
            var text = ""
            var escaped = false
            for character in rest {
                if escaped { text.append(character); escaped = false } else if character == "\\" { escaped = true } else { text.append(character) }
            }
            out.append(text)
        }
        return out
    }

    static func kotlinIdentity(_ root: URL) throws {
        let path = root.appendingPathComponent("shared/src/commonMain/kotlin/com/jerreader/shared/ai/LearningTasks.kt")
        guard let source = try? String(contentsOf: path, encoding: .utf8) else {
            expect(false, "android: LearningTasks.kt is readable")
            return
        }
        let systems = kotlinSystemSentences(source)
        expect(systems.count == 3, "android: three system sentences found (\(systems.count))")
        // The file lists them in the order organize, grading, quiz.
        if systems.count == 3 {
            expect(systems[0] == OrganizePrompt.system, "same system sentence: 整理")
            expect(systems[1] == GradingPrompt.system, "same system sentence: 分级")
            expect(systems[2] == QuizPrompt.system, "same system sentence: 备题")
        }
        for (name, value) in [
            ("SENTENCES_PER_REQUEST", OrganizePrompt.sentencesPerRequest), ("MAX_SENTENCE_CHARS", OrganizePrompt.maxSentenceChars),
            ("MAX_PER_REQUEST", GradingPrompt.maxPerRequest),
        ] {
            expect(source.contains("const val \(name) = \(value)"), "same constant \(name) = \(value)")
        }
        // MAX_OUTPUT_TOKENS appears once in each of the three objects: 1600, 400, 1800.
        for value in [OrganizePrompt.maxOutputTokens, GradingPrompt.maxOutputTokens, QuizPrompt.maxOutputTokens] {
            expect(source.contains("const val MAX_OUTPUT_TOKENS = \(value)"), "same MAX_OUTPUT_TOKENS \(value)")
        }
        let structured = (try? String(contentsOf: root.appendingPathComponent("shared/src/commonMain/kotlin/com/jerreader/shared/ai/StructuredCall.kt"), encoding: .utf8)) ?? ""
        expect(structured.contains("InvalidItem(\"invalidItem\")") && LearningDropReason.invalidItem == "invalidItem", "same drop reason code invalidItem")
        expect(structured.contains("SentenceOutOfRange(\"sentenceOutOfRange\")") && structured.contains("SurfaceNotInSentence(\"surfaceNotInSentence\")"), "same drop reason codes")
        expect(source.contains("MAX_CANONICAL = 40") && source.contains("MAX_FRAGMENT = 60"), "same organise length limits")
    }

    // MARK: 整理

    static func organize() {
        let validator = OrganizeValidator(sentences: sentences)
        let kept = validator.validate(parse(
            """
            {"x":[{"s":0,"k":"w","f":"走って","c":"走る","r":"はしる","m":"跑"},
                  {"s":1,"k":"g","f":"で","c":"〜で","m":"场所"},
                  {"s":1,"k":"w","f":"図書館","c":"図書館","m":"图书馆"},
                  {"s":5,"k":"w","f":"本","c":"本","m":"书"}]}
            """))
        expect(items(kept).map(\.canonical) == ["走る", "〜で"], "organize: keeps what is in the sentence")
        expect(items(kept).first?.kind == "word" && items(kept).last?.kind == "grammar", "organize: w and g become word and grammar")
        expect(items(kept).first?.reading == "はしる" && items(kept).first?.meaning == "跑", "organize: reading and meaning")
        expect(reasons(kept) == ["surfaceNotInSentence", "sentenceOutOfRange"], "organize: drop reasons")

        expect(isBadStructure(validator.validate(parse(#"{"items":[]}"#))), "organize: needs x")
        expect(isBadStructure(validator.validate(parse(#"{"x":[{"s":0,"k":"x","f":"走","c":"走る"}]}"#))), "organize: unknown kind letter")
        expect(isBadStructure(validator.validate(parse(#"{"x":[{"s":"0","k":"w","f":"走","c":"走る"}]}"#))), "organize: s must be a number")
        expect(isBadStructure(validator.validate(parse(#"{"x":[{"s":0.5,"k":"w","f":"走","c":"走る"}]}"#))), "organize: s must be an integer")
        expect(isBadStructure(validator.validate(parse(#"{"x":[{"s":0,"k":"w","f":" ","c":"走る"}]}"#))), "organize: blank fragment")
        expect(isBadStructure(validator.validate(parse(#"{"x":[{"s":0,"k":"w","f":"走","c":"走る","r":3}]}"#))), "organize: reading must be text")
        expect(isNoValidItems(validator.validate(parse(#"{"x":[{"s":0,"k":"w","f":"食べ","c":"食べる"}]}"#))), "organize: nothing found in the sentence")
        expect(items(validator.validate(parse(#"{"x":[]}"#))).isEmpty && !isNoValidItems(validator.validate(parse(#"{"x":[]}"#))), "organize: an empty answer is fine")
        let twice = validator.validate(parse(#"{"x":[{"s":0,"k":"w","f":"走って","c":"走る"},{"s":0,"k":"w","f":"走","c":"走る"}]}"#))
        expect(items(twice).count == 1 && reasons(twice).isEmpty, "organize: the same thing twice is kept once, no drop")
        let long = String(repeating: "あ", count: 41)
        let tooLong = OrganizeValidator(sentences: ["彼は走っている。"]).validate(parse(#"{"x":[{"s":0,"k":"w","f":"走って","c":"\#(long)"}]}"#))
        expect(reasons(tooLong) == ["invalidItem"], "organize: a canonical form over 40 is an invalid item")
        let homograph = validator.validate(parse(#"{"x":[{"s":0,"k":"w","f":"走って","c":"走る","h":1}]}"#))
        expect(items(homograph).first?.homograph == true, "organize: h=1 is a homograph")
        expect(OrganizePrompt.system.utf16.count < 200, "organize: the system sentence is short")
        expect(OrganizePrompt.user(sentences) == "0\t彼は走っている。\n1\t静かな部屋で本を読んだ。", "organize: user text numbers the sentences")
        expect(OrganizePrompt.user(["a\nb"]) == "0\ta b", "organize: a line break in a sentence is a space")
    }

    // MARK: 分级

    static func grading() {
        let ok = GradingValidator(count: 2).validate(parse(#"{"x":[{"i":0,"l":"n3"},{"i":1,"l":"N9"},{"i":7,"l":"N1"},{"i":0,"l":"N2"}]}"#))
        expect(items(ok) == [GradingItem(index: 0, level: "N3")], "grading: only levels in range, the first answer kept")
        expect(reasons(ok) == ["invalidItem", "sentenceOutOfRange"], "grading: two dropped (\(reasons(ok)))")
        expect(isNoValidItems(GradingValidator(count: 1).validate(parse(#"{"x":[{"i":0,"l":"高"}]}"#))), "grading: nothing valid")
        expect(isBadStructure(GradingValidator(count: 1).validate(parse(#"{"x":[{"i":"0","l":"N3"}]}"#))), "grading: i must be a number")
        expect(GradingPrompt.user(["〜うちに", "〜ながら"]) == "0\t〜うちに\n1\t〜ながら", "grading: user text")
    }

    // MARK: 备题

    static func material(_ type: String, fragment: String = "走って", sentence: String = "彼は走っている。", second: String? = nil) -> QuizMaterial {
        QuizMaterial(
            index: 0, type: type, itemKey: "word|ja|走る", sentenceKey: "k1", sentence: sentence,
            secondSentenceKey: second == nil ? nil : "k2", secondSentence: second, fragment: fragment, reading: "はしる", meaning: "跑"
        )
    }

    static func author(_ root: URL) throws {
        let solo = QuizSeed(itemKey: "word|ja|約束", kind: "word", language: "ja", fragment: "約束",
            reading: "やくそく", meaning: "约定", sentences: [("word", "約束")])
        expect(QuizAuthor.plan([solo], count: 1, requested: QuizTypes.cloze).isEmpty, "never blank a whole word")
        let plannedWord = QuizAuthor.plan([solo], count: 1, requested: nil)
        let soloValidator = AuthoredQuizValidator(rows: plannedWord, random: QuizRandom(seed: 3))
        let wordAnswer = parse(#"{"x":[{"i":0,"t":"w","f":"約束","a":"约定","d":["法律","报酬","道歉"],"y":"双方说定的事。"}]}"#)
        let single = items(soloValidator.validate(wordAnswer)).first.map { parse($0.payloadJson) }
        expect(single?["sentence"] == nil && single?["prompt"]?.stringValue == "「約束」是什么意思？", "no redundant context")
        let replay = parse(try String(contentsOf: root.appendingPathComponent("shared/parity/quiz_replay.json"), encoding: .utf8))
        for example in replay["choices"]!.arrayValue! {
            let raw = example[0]!.arrayValue!.compactMap(\.stringValue)
            expect(QuizTextGate.choices(raw[0], Array(raw.dropFirst())) == example[1]?.arrayValue?.compactMap(\.stringValue), raw.joined())
        }
        for sample in replay["cases"]!.arrayValue! {
            let raw = sample["raw"]!.stringValue!
            let name = sample["name"]!.stringValue!
            guard let input = sample["rows"]?.arrayValue else {
                let rows = parse(raw)["x"]!.arrayValue!
                expect(rows.count == 20 && rows.dropFirst().allSatisfy { $0["d"]?.arrayValue?.count == 4 }, "four distractors")
                continue
            }
            let type = QuizAuthor.codes.first { $0.value == sample["only"]?.stringValue }?.key ?? "auto"
            let rows = input.enumerated().map { i, line in
                QuizMaterial(index: i, type: type, itemKey: "sentence|\(i)", sentenceKey: "key\(i)",
                    sentence: line["source"]!.stringValue!, fragment: line["focus"]!.stringValue!, meaning: line["translation"]!.stringValue!)
            }
            expect(QuizAuthor.system(rows) == sample["system"]?.stringValue, name + " system")
            let validator = AuthoredQuizValidator(rows: rows, random: QuizRandom(seed: 3))
            let data = Data(JerreaderJSONValue.object(["choices": .array([.object(["message": .object(["content": .string(raw)])])])]).serialized().utf8)
            let (_, result, _) = JerreaderStructuredCall.evaluate(format: .chatCompletions, data: data, validator: validator)
            let kept = result ?? []
            print("quiz replay \(name) \(kept.count)/\(rows.count) \(kept.map { $0.material.index })")
            expect(kept.map { .int($0.material.index) } == sample["accepted"]!.arrayValue!, name + " row IDs")
            expect(kept.allSatisfy { $0.material.sentence != "オレも遅刻w" }, "screenshot skipped")
        }
        let fixture = parse(try String(contentsOf: root.appendingPathComponent("shared/parity/quiz_author.json"), encoding: .utf8))
        let list = fixture["rows"]!.arrayValue!
        let rows = list.indices.map { n in
            QuizMaterial(index: n, type: "auto", itemKey: "sentence|\(n)", sentenceKey: "key\(n)",
                         sentence: fixture["sentence"]!.stringValue!, fragment: "", meaning: fixture["translation"]!.stringValue!)
        }
        let validator = AuthoredQuizValidator(rows: rows, random: QuizRandom(seed: 3))
        let drafts = items(validator.validate(.object(["x": .array(list)])))
        expect(drafts.map { .int($0.material.index) } == fixture["accepted"]!.arrayValue!, "author keeps only locally checked choices")
        guard let first = drafts.first else { return }
        for draft in drafts.suffix(3) {
            let options = parse(draft.payloadJson)["options"]?.arrayValue?.compactMap(\.stringValue) ?? []
            expect(Set(options) == ["昨天", "今天", "明天", "后天"], "first three unique distractors")
        }
        var restricted = rows[0]
        restricted.fragment = "明日"
        restricted.type = QuizTypes.wordMeaning
        expect(QuizAuthor.system([restricted]) == [QuizAuthorPrompt.system, fixture["languageRule"]!.stringValue!,
            "这组只出 w。", fixture["focusRule"]!.stringValue!].joined(separator: "\n"), "prompt suffix order")
        let audit = QuizAudit(drafts: drafts)
        guard case .int(let answer) = parse(first.payloadJson)["answer"] else { return expect(false, "missing answer") }
        expect(!audit.user.contains("今天的下一天") && !audit.user.contains("answer"), "blind audit")
        let verdict = parse(#"{"x":[{"i":1,"ok":[\#(answer + 1)]},{"i":2,"ok":[1,2]},{"i":3,"ok":[]},{"i":4,"ok":[7]}]}"#)
        expect(items(audit.validate(verdict)) == [first], "only a unique, correct choice passes")
        let broken = #"{"x":[\#(list[0].serialized()),{"i":6,"d":bad},\#(list[2].serialized())]}"#
        let data = Data(JerreaderJSONValue.object(["choices": .array([.object(["message": .object(["content": .string(broken)])])])]).serialized().utf8)
        let (_, kept, _) = JerreaderStructuredCall.evaluate(format: .chatCompletions, data: data, validator: validator)
        expect(kept?.map(\.material.index) == [0,2], "broken row does not poison surrounding rows")
        let wrong = AuthoredQuizValidator(rows: [material(QuizTypes.cloze)], random: QuizRandom(seed: 3))
        expect(items(wrong.validate(.object(["x": .array(list)]))).isEmpty, "honor requested type and focus")
        let seeds = (0..<42).map { i in QuizSeed(itemKey: "s\(i)", kind: "sentence", language: "ja", fragment: "",
            reading: nil, meaning: "译文", sentences: [("s\(i)", "明日の雨です\(i)")]) }
        let planned = QuizAuthor.plan(seeds, count: 30, requested: QuizTypes.grammarChoice)
        expect(planned.count == 39 && QuizAuthor.system(planned).hasSuffix("这组只出 g。"), "30% reserve and requested type")
    }

    static func quizResult(_ m: QuizMaterial, _ json: String, seed: UInt64 = 1) -> JerreaderValidation<QuizDraft> {
        QuizValidator(materials: [m], random: QuizRandom(seed: seed)).validate(parse(json))
    }

    static func payload(_ draft: QuizDraft) -> JerreaderJSONValue { parse(draft.payloadJson) }

    static func sentenceChoices(_ root: URL) throws {
        struct Cases: Decodable {
            struct Row: Decodable {
                let correct: String
                let others: [String]
                let valid: Bool
            }
            let sentenceChoices: [Row]
        }
        let url = root.appendingPathComponent("shared/parity/learning_session.json")
        let cases = try JSONDecoder().decode(Cases.self, from: Data(contentsOf: url))
        for row in cases.sentenceChoices {
            var m = material(QuizTypes.wordMeaning, fragment: "行く。", sentence: "行く。")
            m.meaning = row.correct
            let options = String(decoding: try JSONEncoder().encode(row.others), as: UTF8.self)
            let result = quizResult(m, #"{"x":[{"i":0,"d":\#(options)}]}"#)
            expect(items(result).count == (row.valid ? 1 : 0), "quiz: meaningful differences in sentence options for " + row.correct)
        }
    }

    static func quiz() {
        let word = quizResult(material(QuizTypes.wordMeaning), #"{"x":[{"i":0,"d":["走","飞","吃"]}]}"#)
        if let draft = items(word).first {
            let p = payload(draft)
            let options = (p["options"]?.arrayValue ?? []).compactMap(\.stringValue)
            var answer = -1
            if case .int(let a)? = p["answer"] { answer = a }
            expect(options.count == 4 && Set(options).count == 4, "quiz: four different options")
            expect(options.indices.contains(answer) && options[answer] == "跑", "quiz: the answer is the local meaning")
            expect(p["reading"]?.stringValue == "はしる", "quiz: a word question carries the reading")
        } else {
            expect(false, "quiz: a word meaning question is made")
        }
        for bad in [#"["a","b"]"#, #"["跑","b","c"]"#, #"["a","a","b"]"#, #"["a","","b"]"#] {
            expect(isNoValidItems(quizResult(material(QuizTypes.wordMeaning), #"{"x":[{"i":0,"d":\#(bad)}]}"#)), "quiz: bad distractors \(bad)")
        }
        expect(reasons(quizResult(material(QuizTypes.wordMeaning), #"{"x":[{"i":0,"d":["a","b"]}]}"#)) == ["invalidItem"], "quiz: an invalid item has its drop reason")

        let cloze = quizResult(material(QuizTypes.cloze), #"{"x":[{"i":0,"d":["歩いて","泳いで","飛んで"]}]}"#)
        if let draft = items(cloze).first {
            let p = payload(draft)
            expect(p["sentence"]?.stringValue == "彼は＿＿いる。" && p["blank"]?.stringValue == "走って", "quiz: cloze blanks the fragment in the known sentence")
        } else {
            expect(false, "quiz: a cloze question is made")
        }
        let missing = quizResult(material(QuizTypes.cloze, fragment: "歩いて"), #"{"x":[{"i":0,"d":["a","b","c"]}]}"#)
        expect(isNoValidItems(missing), "quiz: a fragment not in the sentence makes no cloze")

        let m = material(QuizTypes.sentenceOrder)
        expect(items(quizResult(m, #"{"x":[{"i":0,"p":["彼は","走って","いる。"]}]}"#)).count == 1, "quiz: parts that join back are accepted")
        expect(isNoValidItems(quizResult(m, #"{"x":[{"i":0,"p":["彼は","走って","いた。"]}]}"#)), "quiz: parts that do not join back are not")
        expect(isNoValidItems(quizResult(m, #"{"x":[{"i":0,"p":["彼は走っている。"]}]}"#)), "quiz: one part is not a puzzle")
        for seed in UInt64(1) ... 20 {
            guard let draft = items(quizResult(m, #"{"x":[{"i":0,"p":["彼は","走って","いる。"]}]}"#, seed: seed)).first else {
                expect(false, "quiz: order draft for seed \(seed)")
                continue
            }
            let p = payload(draft)
            let parts = (p["parts"]?.arrayValue ?? []).compactMap(\.stringValue)
            let order = (p["order"]?.arrayValue ?? []).compactMap { value -> Int? in if case .int(let i) = value { return i }; return nil }
            expect(order.count == 3 && order.allSatisfy { parts.indices.contains($0) } && order.map { parts[$0] }.joined() == "彼は走っている。",
                   "quiz: order puts the parts back (seed \(seed))")
            expect(parts != ["彼は", "走って", "いる。"], "quiz: the parts are shuffled (seed \(seed))")
        }

        let c = material(QuizTypes.contextSense, second: "車が走った。")
        if let draft = items(quizResult(c, #"{"x":[{"i":0,"m":["跑","行驶"]}]}"#)).first {
            let p = payload(draft)
            var answer = -1
            if case .int(let a)? = p["answer"] { answer = a }
            let options = (p["options"]?.arrayValue ?? []).compactMap(\.stringValue)
            expect(options.count == 2 && Set(options) == ["彼は走っている。", "車が走った。"], "quiz: context sense offers the two sentences")
            let asked = (p["prompt"]?.stringValue ?? "")
            let wantsFirst = asked.contains("“跑”")
            expect(options.indices.contains(answer) && options[answer] == (wantsFirst ? "彼は走っている。" : "車が走った。"), "quiz: the answer is the sentence the asked meaning belongs to")
        } else {
            expect(false, "quiz: a context sense question is made")
        }
        expect(isNoValidItems(quizResult(c, #"{"x":[{"i":0,"m":["跑","跑"]}]}"#)), "quiz: two equal meanings")
        expect(isNoValidItems(quizResult(material(QuizTypes.contextSense), #"{"x":[{"i":0,"m":["a","b"]}]}"#)), "quiz: no second sentence")

        if let draft = items(quizResult(material(QuizTypes.cloze), #"{"x":[{"i":0,"d":["a","b","c"]}]}"#)).first {
            expect(draft.questionHash.count == 64 && draft.questionHash == draft.questionHash, "quiz: the hash is 64 hex characters")
            expect(draft.stem.hasPrefix("选出填入空格的词"), "quiz: the stem starts with the prompt")
            expect(draft.questionHash == LearningText.sha256Hex("cloze|word|ja|走る|k1|\(draft.stem)"), "quiz: the hash follows R3-schema section 6")
        } else {
            expect(false, "quiz: a hash draft is made")
        }
        // The same index twice is asked once; an index out of range is dropped.
        let twice = QuizValidator(materials: [material(QuizTypes.cloze)], random: QuizRandom(seed: 3)).validate(parse(
            #"{"x":[{"i":0,"d":["a","b","c"]},{"i":0,"d":["d","e","f"]},{"i":4,"d":["a","b","c"]}]}"#))
        expect(items(twice).count == 1 && reasons(twice) == ["sentenceOutOfRange"], "quiz: an index used twice is skipped, one out of range dropped")
        expect(isBadStructure(QuizValidator(materials: [], random: QuizRandom(seed: 1)).validate(parse(#"{"x":[3]}"#))), "quiz: an entry that is not an object")
        expect(QuizPrompt.system.utf16.count < 260, "quiz: the system sentence is short")
    }

    // MARK: Planner

    static func planner() {
        let seeds = [
            QuizSeed(itemKey: "word|ja|走る", kind: "word", language: "ja", fragment: "走って", reading: "はしる", meaning: "跑",
                     sentences: [(key: "a", text: "彼は走っている。"), (key: "b", text: "車が走った。")]),
            QuizSeed(itemKey: "grammar|ja|〜ている", kind: "grammar", language: "ja", fragment: "ている", reading: nil, meaning: "正在",
                     sentences: [(key: "a", text: "彼は走っている。")]),
            QuizSeed(itemKey: "word|en|run", kind: "word", language: "en", fragment: "run", reading: nil, meaning: "",
                     sentences: [(key: "c", text: "I run.")]),
        ]
        let materials = QuizPlanner.plan(seeds, count: 10)
        expect(materials.map(\.type) == [QuizTypes.wordMeaning, QuizTypes.grammarChoice, QuizTypes.cloze], "planner: the local side chooses the types (\(materials.map(\.type)))")
        expect(materials.map(\.index) == [0, 1, 2], "planner: indexes count from 0")
        expect(QuizPlanner.plan(seeds, count: 2).count == 2, "planner: at most count")
        expect(QuizPrompt.user(materials).split(separator: "\n").first.map(String.init) == "0\tw\t走って\t彼は走っている。\t正确:跑", "planner: the first prompt line")
        // A Japanese word with kanji and a reading rotates to the reading question at position 3.
        let rotating = (0 ..< 4).map { i in
            QuizSeed(itemKey: "word|ja|w\(i)", kind: "word", language: "ja", fragment: "走って", reading: "はしる", meaning: "跑",
                     sentences: [(key: "k\(i)", text: "彼は走っている。")])
        }
        expect(QuizPlanner.plan(rotating, count: 4).map(\.type) == [QuizTypes.wordMeaning, QuizTypes.cloze, QuizTypes.kanjiReading, QuizTypes.kanjiReading],
               "planner: the type rotates through what fits (\(QuizPlanner.plan(rotating, count: 4).map(\.type)))")
        let line = QuizPrompt.user(QuizPlanner.plan(rotating, count: 4)).split(separator: "\n").map(String.init)
        expect(line[2] == "2\tk\t走って\t彼は走っている。\t正确:はしる", "planner: a reading line carries the reading")
    }

    // MARK: 主动度 and the cap

    static func proactivity() {
        expect(LearningProactivityRules.shouldAutoOrganize(proactivity: .normal, consented: true, lastAutoDay: "2026-12-09", today: "2026-12-10", waitingSentences: 3), "proactivity: normal organizes the first time of the day")
        expect(!LearningProactivityRules.shouldAutoOrganize(proactivity: .normal, consented: true, lastAutoDay: "2026-12-10", today: "2026-12-10", waitingSentences: 3), "proactivity: not twice a day")
        expect(!LearningProactivityRules.shouldAutoOrganize(proactivity: .normal, consented: true, lastAutoDay: nil, today: "2026-12-10", waitingSentences: 0), "proactivity: nothing waiting, nothing sent")
        expect(!LearningProactivityRules.shouldAutoOrganize(proactivity: .normal, consented: false, lastAutoDay: nil, today: "2026-12-10", waitingSentences: 3), "proactivity: no consent, nothing sent")
        expect(!LearningProactivityRules.shouldAutoOrganize(proactivity: .quiet, consented: true, lastAutoDay: nil, today: "2026-12-10", waitingSentences: 3), "proactivity: quiet is by tap only")
        expect(!LearningProactivityRules.shouldAutoPrepareQuiz(proactivity: .quiet, consented: true), "proactivity: quiet does not prepare")
        expect(LearningProactivityRules.shouldAutoPrepareQuiz(proactivity: .active, consented: true) && !LearningProactivityRules.shouldAutoPrepareQuiz(proactivity: .normal, consented: false), "proactivity: prepare needs a level and consent")
        expect(LearningProactivityRules.newItemStatus(.normal) == "suggested" && LearningProactivityRules.newItemStatus(.quiet) == "suggested"
               && LearningProactivityRules.newItemStatus(.active) == "accepted", "proactivity: only 积极 adds at once")
        expect(!LearningUsageCap.tapWordAlignmentAllowed(tokensToday: 200_000, cap: 200_000) && LearningUsageCap.tapWordAlignmentAllowed(tokensToday: 199_999, cap: 200_000)
               && LearningUsageCap.tapWordAlignmentAllowed(tokensToday: 9, cap: 0), "cap: tapWordAlignmentAllowed")
    }

    // MARK: English levels

    static func examTags() {
        expect(ExamTags.level(ExamTags.split("高考 四级 六级 考研 托福 雅思 GRE")) == "CET4", "exam: the easiest is the level")
        expect(ExamTags.level(ExamTags.split("考研 托福")) == "考研", "exam: 考研")
        expect(ExamTags.level(ExamTags.split("托福 雅思 GRE")) == "IELTS", "exam: IELTS before TOEFL")
        expect(ExamTags.level(ExamTags.split("GRE")) == "GRE", "exam: GRE")
        expect(ExamTags.level(ExamTags.split("中考 高考")) == nil, "exam: 中考 高考 are not levels")
        expect(ExamTags.level(ExamTags.split(nil)) == nil, "exam: no tags")
        expect(ExamTags.labels(ExamTags.split("六级 四级")) == ["CET4", "CET6"], "exam: labels in order")
    }

    // MARK: JLPT list

    static func sha256Hex(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }

    static func jlpt(_ root: URL) throws {
        let shared = try Data(contentsOf: root.appendingPathComponent("shared/data/jlpt_levels.tsv"))
        expect(sha256Hex(shared) == JlptLevelTable.sha256, "jlpt: shared/data/jlpt_levels.tsv has the pinned hash")
        expect(JlptLevelTable.sha256 == "9a66973b7ecc4e93024573ec1b5d123b8cf4c7c9c914196450fce1d34d9186f7", "jlpt: the pinned hash is Android's")
        let android = root.appendingPathComponent("androidApp/src/main/assets/jlpt_levels.tsv")
        if let bundled = try? Data(contentsOf: android) { expect(bundled == shared, "jlpt: Android's asset is the same file") }
        let table = JlptLevelTable.parse(String(decoding: shared, as: UTF8.self))
        expect(table.count == 7_747, "jlpt: 7747 entries (\(table.count))")
        expect(table.level(entryID: 1000225) == "N1" && table.level(entryID: 1358280) == "N5" && table.level(entryID: 1) == nil && table.level(entryID: nil) == nil, "jlpt: levels by entry id")
        // The bundled dictionary: 食べる is entry 1358280, N5.
        let parsed = JlptLevelTable.parse("# c\n10\t3\n11\t9\nx\t1\n12\t1\n")
        expect(parsed.count == 2 && parsed.level(entryID: 10) == "N3" && parsed.level(entryID: 12) == "N1" && parsed.level(entryID: 11) == nil, "jlpt: comments and bad rows are skipped")
    }

    // MARK: Reminder

    static func reminder() {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Shanghai")!
        func date(_ hour: Int, _ minute: Int, day: Int = 10) -> Date {
            calendar.date(from: DateComponents(year: 2026, month: 12, day: day, hour: hour, minute: minute))!
        }
        expect(ReviewReminderRules.nextTrigger(after: date(9, 30), hour: 20, minute: 0, calendar: calendar) == date(20, 0), "reminder: today when not passed")
        expect(ReviewReminderRules.nextTrigger(after: date(20, 0), hour: 20, minute: 0, calendar: calendar) == date(20, 0, day: 11), "reminder: at the minute is the next day")
        expect(ReviewReminderRules.nextTrigger(after: date(22, 0), hour: 7, minute: 5, calendar: calendar) == date(7, 5, day: 11), "reminder: tomorrow morning")
        expect(ReviewReminderRules.nextTrigger(after: date(1, 0), hour: 99, minute: 99, calendar: calendar) == date(23, 59), "reminder: out of range values are clamped")
        expect(ReviewReminderRules.message(count: 12) == "今天有 12 个词要复习", "reminder: the message says only the count")
        let week = ReviewReminderRules.upcomingTriggers(after: date(9, 30), hour: 20, minute: 0, days: 7, calendar: calendar)
        expect(week.count == 7 && week.first == date(20, 0) && week.last == date(20, 0, day: 16), "reminder: seven days from today")
        expect(zip(week, week.dropFirst()).allSatisfy { $1.timeIntervalSince($0) == 86_400 }, "reminder: a day apart")
        expect(ReviewReminderRules.upcomingTriggers(after: date(9, 30), hour: 20, minute: 0, days: 0, calendar: calendar).isEmpty, "reminder: no days, no triggers")
    }

    // MARK: Limits

    static func limits() {
        expect(LearningLimits.maxSentencesPerBook == 5000 && LearningLimits.defaultTranslationCacheEntries == 20_000, "limits: 5000 sentences a book, 20000 cache rows")
        expect(LearningLimits.translationCacheOptions == [5_000, 20_000, 50_000, 0], "limits: the cache setting offers 5000, 20000, 50000, none")
        expect(LearningLimits.cacheRowsToRemove(total: 20_001, limit: 20_000) == 2_001, "limits: trim to 90% of the limit")
        expect(LearningLimits.cacheRowsToRemove(total: 20_000, limit: 20_000) == 0 && LearningLimits.cacheRowsToRemove(total: 99_999, limit: 0) == 0, "limits: within the limit or unlimited, nothing goes")
        expect(LearningLimits.sentencesToRemove(count: 5_003) == 3 && LearningLimits.sentencesToRemove(count: 4_999) == 0, "limits: sentences over the cap")
        expect(LearningLimits.cacheTrimEvery == 100, "limits: the cache is looked at every 100 writes")
    }

    // MARK: FSRS conversion

    static func fsrsBridge() {
        let answered = Date(timeIntervalSince1970: 1_800_000_000)
        let due = answered.addingTimeInterval(7 * 86_400)
        let card = LearningFSRSBridge.legacyCard(step: 2, answerCount: 3, lastAnswerAt: answered, dueAt: due)
        expect(card?.state == .review && card?.stability == 7 && card?.dueAtMinutes == JerreaderFSRSScheduler.minutes(from: due), "fsrs: step 2 is stability 7 days, due unchanged")
        expect(card?.lastReviewAtMinutes == JerreaderFSRSScheduler.minutes(from: answered), "fsrs: the last answer is the last review")
        expect(LearningFSRSBridge.legacyCard(step: 2, answerCount: 0, lastAnswerAt: nil, dueAt: due) == nil, "fsrs: never answered is a new word")
        expect(LearningFSRSBridge.legacyCard(step: 2, answerCount: 1, lastAnswerAt: answered, dueAt: nil) == nil, "fsrs: no due time, no conversion")
        expect(LearningFSRSBridge.legacyCard(step: 9, answerCount: 1, lastAnswerAt: answered, dueAt: due)?.stability == 60, "fsrs: the step is clamped to the ladder")
        // Reviewing a converted card moves it on from its last review: 认识 is later than 不认识.
        if let card {
            let now = JerreaderFSRSScheduler.minutes(from: due)
            let known = JerreaderFSRSScheduler.app.review(card, grade: .known, atMinutes: now)
            let unknown = JerreaderFSRSScheduler.app.review(card, grade: .unknown, atMinutes: now)
            expect(known.dueAtMinutes > now + 1440 && unknown.dueAtMinutes <= now + 11, "fsrs: 认识 goes days out, 不认识 ten minutes")
            expect(known.state == .review && unknown.state == .relearning, "fsrs: 不认识 relearns")
        }
    }

    // MARK: The flow over the real validators

    struct Script {
        var answers: [String]
        var statuses: [Int] = []
    }

    static func chatBody(_ text: String) -> Data {
        let body = JerreaderJSONValue.object([
            "choices": .array([.object(["message": .object(["role": .string("assistant"), "content": .string(text)])])]),
        ])
        return Data(body.serialized().utf8)
    }

    final class Sent: @unchecked Sendable {
        var requests: [JerreaderStructuredRequest] = []
    }

    static func run<V: JerreaderStructuredValidator>(_ validator: V, user: String, system: String, answers: [String], maxTokens: Int) async -> (JerreaderStructuredResult<V.Item>, [JerreaderStructuredRequest]) {
        let sent = Sent()
        var remaining = answers
        let result = await JerreaderStructuredCall.run(
            format: .chatCompletions, model: "mock", system: system, user: user, validator: validator, maxOutputTokens: maxTokens
        ) { request in
            sent.requests.append(request)
            let text = remaining.isEmpty ? "" : remaining.removeFirst()
            return JerreaderHTTPResult(status: 200, body: chatBody(text))
        }
        return (result, sent.requests)
    }

    static func flow() async {
        // 整理: a good answer is one request; the body asks for the tight token count.
        let good = #"{"x":[{"s":0,"k":"w","f":"走って","c":"走る","r":"はしる","m":"跑"}]}"#
        let (first, firstRequests) = await run(OrganizeValidator(sentences: sentences), user: OrganizePrompt.user(sentences),
                                               system: OrganizePrompt.system, answers: [good], maxTokens: OrganizePrompt.maxOutputTokens)
        expect(first.outcome == .parsed && first.requestCount == 1 && first.items?.count == 1, "flow: a good organise answer is one request")
        expect(firstRequests.first?.body["max_tokens"] == .int(1600), "flow: the organise request asks for at most 1600 tokens")
        expect(firstRequests.first?.system == OrganizePrompt.system && firstRequests.first?.user == "0\t彼は走っている。\n1\t静かな部屋で本を読んだ。", "flow: the system and user text go out as built")
        // Bad structure first, then good: one format retry.
        let (retried, retriedRequests) = await run(OrganizeValidator(sentences: sentences), user: OrganizePrompt.user(sentences),
                                                   system: OrganizePrompt.system, answers: ["not json", good], maxTokens: 1600)
        expect(retried.outcome == .parsed && retried.requestCount == 2 && retried.retryReason == .notJSON, "flow: one format retry after text that is not JSON")
        expect(retriedRequests.last?.user.contains("上一次的回答不符合要求") == true, "flow: the retry says what was wrong")
        // Organise: the retry after a bad structure names field s; other reasons stay generic (R6-RM-1).
        expect(OrganizePrompt.system.contains(#""s":句序号(整数，不要写原句)"#) && !OrganizePrompt.system.contains("句号"), "flow: organise system asks for a sentence number")
        let wholeSentence = #"{"x":[{"s":"彼は走っている。","k":"w","f":"走って","c":"走る"}]}"#
        let (named, namedRequests) = await run(OrganizeValidator(sentences: sentences), user: OrganizePrompt.user(sentences),
                                               system: OrganizePrompt.system, answers: [wholeSentence, good], maxTokens: 1600)
        expect(named.outcome == .parsed && named.retryReason == .badStructure, "flow: s as text is a bad structure and is retried")
        expect(namedRequests.last?.user == OrganizePrompt.user(sentences) + "\n\n上一次的回答不符合要求：缺少必须的字段或字段类型不对（字段 s 必须是整数句序号，不是原句文字）。请只输出符合要求的 JSON，不要加说明。", "flow: the retry names field s")
        expect(JerreaderStructuredCall.retryUserMessage(user: "u", reason: .notJSON, hint: OrganizePrompt.badStructureHint) == "u\n\n上一次的回答不符合要求：不是有效的 JSON。请只输出符合要求的 JSON，不要加说明。", "flow: a hint only goes with badStructure")
        expect(GradingValidator(count: 1).badStructureHint == nil, "flow: grading has no hint")
        // Nothing found in the sentences twice: degraded.
        let nothing = #"{"x":[{"s":0,"k":"w","f":"食べ","c":"食べる"}]}"#
        let (degraded, _) = await run(OrganizeValidator(sentences: sentences), user: "u", system: "s", answers: [nothing, nothing], maxTokens: 1600)
        expect(degraded.outcome == .degraded && degraded.requestCount == 2 && degraded.degradedReason == .noValidItems, "flow: nothing valid twice degrades with noValidItems")
        // 分级 and 备题 go through the same flow.
        let (graded, gradedRequests) = await run(GradingValidator(count: 2), user: GradingPrompt.user(["〜うちに", "〜ながら"]),
                                                 system: GradingPrompt.system, answers: [#"{"x":[{"i":0,"l":"N3"},{"i":1,"l":"N4"}]}"#], maxTokens: GradingPrompt.maxOutputTokens)
        expect(graded.items == [GradingItem(index: 0, level: "N3"), GradingItem(index: 1, level: "N4")] && gradedRequests.first?.body["max_tokens"] == .int(400), "flow: grading, 400 tokens")
        let materials = [material(QuizTypes.wordMeaning)]
        let (quizzed, quizRequests) = await run(QuizValidator(materials: materials, random: QuizRandom(seed: 5)), user: QuizPrompt.user(materials),
                                                system: QuizPrompt.system, answers: [#"{"x":[{"i":0,"d":["走","飞","吃"]}]}"#], maxTokens: QuizPrompt.maxOutputTokens)
        expect(quizzed.items?.count == 1 && quizRequests.first?.body["max_tokens"] == .int(1800), "flow: quiz, 1800 tokens")
        // The answer may come in a fenced block.
        let (fenced, _) = await run(GradingValidator(count: 1), user: "u", system: "s", answers: ["```json\n{\"x\":[{\"i\":0,\"l\":\"N2\"}]}\n```"], maxTokens: 400)
        expect(fenced.outcome == .parsed && fenced.items?.first?.level == "N2", "flow: a fenced answer is read")
    }
}

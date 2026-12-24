import Foundation

/// The bundled ECDICT and JMdict files (2.2.3), read straight from
/// shared/dictionaries/. Android's bundled dictionary test uses the same cases.
@main
enum BundledDictionaryTests {
    static func main() async throws {
        let root = URL(fileURLWithPath: FileManager.default.currentDirectoryPath)
        let englishURL = root.appendingPathComponent("shared/dictionaries/en-zh-ecdict.sqlite")
        let japaneseURL = root.appendingPathComponent("shared/dictionaries/ja-zh-jmdict.sqlite")
        let attributes = try [englishURL, japaneseURL].map { try FileManager.default.attributesOfItem(atPath: $0.path) }
        let store = BundledDictionaryStore(english: englishURL, japanese: japaneseURL)

        // English: the exact entry, a recorded form, a capitalised form, a
        // plural, a rule-only inflection and a miss.
        for (word, expected) in [("任せて", "任せる"), ("握れ", "握る"), ("しやがって", nil), ("握れそうにない", nil)] {
            let entry = await store.japanese(word)
            precondition(entry?.lemma == expected, "Unexpected headword for " + word + ": " + (entry?.lemma ?? "nil"))
        }
        let turned = await store.english("turned down")
        precondition(turned == nil || turned?.lemma == "turn down")
        print("quiz dictionary: 任せて → 任せる, 握れ → 握る, しやがって → sentence, 握れそうにない → sentence, turned down → " + (turned?.lemma ?? "sentence"))
        let run = await store.english("run")
        precondition(run?.lemma == "run", "run")
        precondition(run?.definitions.first?.hasPrefix("n.") == true, "run: first sense is n.")
        precondition(run?.reading == "rʌn" && run?.partOfSpeech == "n. / vi. / vt. / a.", "run: phonetic and parts of speech")
        precondition(run?.inflectionNote == nil && run?.usageNote == "内置词典：ECDICT · MIT", "run: notes")
        let ran = await store.english("ran")
        precondition(ran?.lemma == "run" && ran?.inflectionNote?.contains("过去式") == true, "ran")
        precondition(ran?.inflectionNote == "ran 是 run 的过去式", "ran: note")
        let running = await store.english("Running")
        precondition(running?.lemma == "run" && running?.inflectionNote == "Running 是 run 的现在分词", "Running")
        let children = await store.english("children")
        precondition(children?.lemma == "child" && children?.inflectionNote == "children 是 child 的复数", "children")
        let emails = await store.english("emails")
        precondition(emails?.lemma == "email" && emails?.inflectionNote == "emails 是 email 的复数", "emails: rule-only plural")
        let missEnglish = await store.english("qwzx")
        precondition(missEnglish == nil, "qwzx is not in the bundled dictionary")
        let digits = await store.english("2026")
        precondition(digits == nil, "no letters, no English lookup")

        // 2.10.0 (R3 batch 2): ECDICT's exam tags come out with the entry, and a Japanese hit has its JMdict id.
        precondition(run?.examTags == ["中考", "高考"] && ExamTags.level(run?.examTags ?? []) == nil, "run: tags, no exam level")
        let abandon = await store.english("abandon")
        precondition(ExamTags.level(abandon?.examTags ?? []) == "CET4" && ExamTags.labels(abandon?.examTags ?? []) == ["CET4", "CET6", "考研", "TOEFL", "GRE"],
                     "abandon: the easiest exam is its level")
        let taberu = await store.japanese("食べる")
        precondition(taberu?.entryID == 1358280 && taberu?.examTags.isEmpty == true, "食べる: entry id")

        // Japanese: Chinese with English glosses, a conjugated verb, a later
        // sense, a reading, a word usually written in kana and a miss.
        let kabushiki = await store.japanese("株式")
        precondition(kabushiki?.lemma == "株式" && kabushiki?.reading == "かぶしき" && kabushiki?.partOfSpeech == "名词", "株式")
        precondition(kabushiki?.definitions.contains { $0.contains("股份") && $0.contains("share (in a company)") } == true, "株式: glosses")
        precondition(kabushiki?.definitions == ["股份（share (in a company); stock）"], "株式: definition format")
        precondition(kabushiki?.inflectionNote == nil && kabushiki?.usageNote == "内置词典：JMdict · CC BY-SA 4.0", "株式: notes")
        let tabemashita = await store.japanese("食べました")
        precondition(tabemashita?.lemma == "食べる" && tabemashita?.reading == "たべる", "食べました")
        precondition(tabemashita?.inflectionNote == "食べました → 食べる（敬体、过去式）", "食べました: note")
        let withGuesses = await store.japanese("食べました", candidates: ["食べました", "食べる"])
        precondition(withGuesses == tabemashita, "Jerreader's own lemma guesses keep the deinflection reasons")
        let itta = await store.japanese("行った")
        precondition(itta?.lemma == "行く", "行った is 行く, not 行う: \(itta?.lemma ?? "nil")")
        let shiki = await store.japanese("式")
        precondition(shiki?.definitions.contains { $0.contains("婚礼") } == true, "式: 婚礼")
        let reading = await store.japanese("かぶしき")
        precondition(reading?.lemma == "株式", "かぶしき names 株式")
        let suru = await store.japanese("する")
        precondition(suru?.lemma == "する" && suru?.reading == nil, "する is usually written in kana; no reading beside itself")
        let benkyou = await store.japanese("勉強しました")
        precondition(benkyou?.lemma == "勉強" && benkyou?.inflectionNote == "勉強しました → 勉強する（过去式）", "勉強しました")
        let benkyouSuru = await store.japanese("勉強する")
        precondition(benkyouSuru?.lemma == "勉強" && benkyouSuru?.inflectionNote == nil, "勉強する needs no note")
        // A lemma guess the deinflection also makes must fit its part of
        // speech: いました is いる, not the noun 卯 (う).
        let imashita = await store.japanese("いました", candidates: ["いました", "う", "いる"])
        precondition(imashita?.lemma == "いる" && imashita?.inflectionNote == "いました → いる（敬体、过去式）", "いました")
        let dokidoki = await store.japanese("ドキドキ")
        precondition(dokidoki?.lemma == "ドキドキ" && dokidoki?.reading == nil
            && dokidoki?.definitions.first?.hasPrefix("扑通扑通") == true, "ドキドキ")
        let missJapanese = await store.japanese("ぬぉぉぉ")
        precondition(missJapanese == nil, "no entry")

        // A missing file leaves that layer out quietly.
        let missing = BundledDictionaryStore(english: root.appendingPathComponent("shared/dictionaries/missing.sqlite"), japanese: nil)
        let missingEnglish = await missing.english("run")
        let missingJapanese = await missing.japanese("株式")
        precondition(missingEnglish == nil && missingJapanese == nil, "missing files are skipped")

        // Read-only, immutable: the files stay exactly as shipped.
        let after = try [englishURL, japaneseURL].map { try FileManager.default.attributesOfItem(atPath: $0.path) }
        for (before, now) in zip(attributes, after) {
            precondition(before[.size] as? Int == now[.size] as? Int, "size unchanged")
            precondition(before[.modificationDate] as? Date == now[.modificationDate] as? Date, "modification date unchanged")
        }
        precondition(BundledDictionaryDatabase.immutableURI(URL(fileURLWithPath: "/a b/词典?.sqlite"))
            == "file:/a%20b/%E8%AF%8D%E5%85%B8%3F.sqlite?immutable=1", "URI escaping")

        print("PASS: bundled ECDICT (run, ran, Running, children, emails, qwzx) and JMdict (株式, 食べました, 行った, 式, かぶしき, する, 勉強しました, いました, ドキドキ, miss), missing files, read-only")
    }
}

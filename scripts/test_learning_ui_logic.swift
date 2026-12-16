import Foundation

// Host test for the rules under the R3 learning screens (LearningUIRules.swift, QuizScope.swift): level tags, how a
// quiz answer is read, checked and graded, the weakest points, the quiz scope filter and its payload (the keys
// source/bookId/kinds/levels/states, as Android), which 今天 cards show, the settings menus, 本句义 and the demo data.

@main
struct LearningUIHostTests {
    static var checks = 0
    static var failures = 0

    static func expect(_ condition: Bool, _ label: String) {
        checks += 1
        if !condition { failures += 1; print("FAIL \(label)") }
    }

    static func main() {
        // Level tags.
        expect(LearningLevelTag.text(kind: "word", level: "N3", levelSource: "list") == "N3", "tag: word")
        expect(LearningLevelTag.text(kind: "grammar", level: "N2", levelSource: "ai") == "N2 · AI 估", "tag: grammar by AI")
        expect(LearningLevelTag.text(kind: "grammar", level: "N2", levelSource: "user") == "N2", "tag: grammar by user")
        expect(LearningLevelTag.text(kind: "word", level: nil, levelSource: nil) == nil, "tag: none")

        // Quiz payload, checking, grading.
        let choice = #"{"type":"word_meaning","prompt":"p","sentence":"s","options":["a","b","c","d"],"answer":2,"reading":"よみ"}"#
        let view = QuizPayloadView(json: choice)!
        expect(view.options.count == 4 && view.answer == 2 && !view.isOrder, "payload: choice")
        expect(QuizAnswerRules.isCorrect(chosen: 2, payload: view) && !QuizAnswerRules.isCorrect(chosen: 1, payload: view), "check: choice")
        expect(view.hint == "读音：よみ", "hint: reading first")
        let order = QuizPayloadView(json: #"{"type":"sentence_order","prompt":"p","parts":["B","C","A"],"order":[2,0,1]}"#)!
        expect(order.isOrder && order.parts == ["B", "C", "A"], "payload: order")
        expect(QuizAnswerRules.isCorrect(picks: [2, 0, 1], payload: order), "check: order right")
        expect(!QuizAnswerRules.isCorrect(picks: [0, 1, 2], payload: order), "check: order wrong")
        expect(order.hint == "第一段是「A」", "hint: first piece")
        expect(QuizPayloadView(json: "nope") == nil, "payload: bad json")
        expect(QuizAnswerRules.grade(correct: true, usedHint: false) == "known", "grade: known")
        expect(QuizAnswerRules.grade(correct: true, usedHint: true) == "fuzzy", "grade: hint is fuzzy")
        expect(QuizAnswerRules.grade(correct: false, usedHint: true) == "unknown", "grade: wrong is unknown")
        expect(QuizAnswerRules.weakest(wrongItemKeys: ["b", "a", "b", "c", "a", "b"]) == ["b", "a", "c"], "weakest: by count")
        expect(QuizAnswerRules.weakest(wrongItemKeys: ["x", "y", "z", "w"], limit: 2) == ["x", "y"], "weakest: ties keep order, limit")
        expect(QuizAnswerRules.weakest(wrongItemKeys: []).isEmpty, "weakest: none")

        // Scope: payload keys and the filter.
        var scope = QuizScope()
        expect(scope.isRecommendation, "scope: default is the recommendation")
        expect(!QuizSetupOptions.payload(count: 10, scope: scope).contains("scope"), "payload: no scope for the recommendation")
        scope = QuizScope(source: .book, bookId: "B1", kinds: ["word"], levels: ["N3", "N2"], states: ["due"])
        let payload = QuizSetupOptions.payload(count: 20, scope: scope)
        for key in ["\"source\":\"book\"", "\"bookId\":\"B1\"", "\"kinds\":[\"word\"]", "\"levels\":[\"N3\",\"N2\"]", "\"states\":[\"due\"]", "\"count\":20", "\"prepared\":false"] {
            expect(payload.contains(key), "payload has \(key)")
        }
        let parsed = (try? JSONSerialization.jsonObject(with: Data(payload.utf8))) as? [String: Any] ?? [:]
        expect(QuizScope(payload: parsed) == scope, "scope: round trip through the payload")
        expect(QuizScope(payload: ["count": 10]) == nil, "scope: absent")
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        func facts(kind: String = "word", level: String? = "N3", books: Set<String> = ["B1"], seenDaysAgo: Double = 1, fav: Bool = false, state: String = "review", due: Double? = -1) -> QuizScope.Facts {
            QuizScope.Facts(kind: kind, level: level, bookIds: books, lastSeen: now.addingTimeInterval(-seenDaysAgo * 86_400),
                            isFavorite: fav, state: state, dueAt: due.map { now.addingTimeInterval($0 * 86_400) })
        }
        expect(scope.admits(facts(), now: now), "scope: all match")
        expect(!scope.admits(facts(kind: "grammar"), now: now), "scope: kind")
        expect(!scope.admits(facts(level: "N5"), now: now), "scope: level")
        expect(!scope.admits(facts(level: nil), now: now), "scope: no level fails a level filter")
        expect(!scope.admits(facts(books: ["B2"]), now: now), "scope: book")
        expect(!scope.admits(facts(due: 2), now: now), "scope: not yet due")
        expect(!scope.admits(facts(state: "new", due: nil), now: now), "scope: new is not due")
        expect(QuizScope(source: .recent7).admits(facts(seenDaysAgo: 3), now: now) && !QuizScope(source: .recent7).admits(facts(seenDaysAgo: 9), now: now), "scope: recent7")
        expect(QuizScope(source: .favorites).admits(facts(fav: true), now: now) && !QuizScope(source: .favorites).admits(facts(), now: now), "scope: favorites")
        expect(QuizScope(states: ["new"]).admits(facts(state: "new", due: nil), now: now), "scope: new")
        expect(QuizScope(states: ["learning"]).admits(facts(state: "relearning"), now: now), "scope: learning includes relearning")

        // 今天 cards.
        expect(LearningTodayCards.quizCard(hasReadySet: true, aiConfigured: false, acceptedCount: 0, pageHasContent: true) == .start, "card: ready set")
        expect(LearningTodayCards.quizCard(hasReadySet: false, aiConfigured: false, acceptedCount: 9, pageHasContent: true) == .make, "card: configure after preview")
        expect(LearningTodayCards.quizCard(hasReadySet: false, aiConfigured: true, acceptedCount: 3, pageHasContent: true) == .make, "card: make")
        expect(LearningTodayCards.quizCard(hasReadySet: false, aiConfigured: true, acceptedCount: 2, pageHasContent: true) == .make, "card: no accepted minimum")
        expect(LearningTodayCards.quizCard(hasReadySet: false, aiConfigured: false, acceptedCount: 0, pageHasContent: false) == .make, "card: cache remains accessible")
        expect(!LearningTodayCards.showsSuggestions(suggestedCount: 0) && LearningTodayCards.showsSuggestions(suggestedCount: 1), "card: suggestions")
        expect(LearningTodayCards.suggestionSummary(words: 5, grammar: 2) == "找到 5 个词、2 个语法点", "summary: both")
        expect(LearningTodayCards.suggestionSummary(words: 0, grammar: 2) == "找到 2 个语法点", "summary: grammar")

        // Settings texts.
        expect(LearningSettingsOptions.dailyCaps.contains(LearningSettings.defaultDailyTokenCap), "cap: default is an option")
        expect(LearningSettingsOptions.capTitle(0) == "不限" && LearningSettingsOptions.capTitle(200_000) == "20 万", "cap: titles")
        expect(LearningSettingsOptions.cacheTitle(20_000) == "2 万条" && LearningSettingsOptions.cacheTitle(0) == "不限", "cache: titles")
        expect(LearningSettingsOptions.needsConsent(.normal, consented: false) && !LearningSettingsOptions.needsConsent(.quiet, consented: false)
               && !LearningSettingsOptions.needsConsent(.active, consented: true), "consent: asked for 适中/积极 first")
        expect(LearningPrivacyFacts.sends.count == 7 && LearningPrivacyFacts.neverSent.contains("API Key"), "privacy: facts")

        // 本句义.
        expect(SenseFollowRules.shouldFollow(proactivity: .normal, aiConfigured: true, tokensToday: 10, cap: 100), "sense: goes")
        expect(!SenseFollowRules.shouldFollow(proactivity: .quiet, aiConfigured: true, tokensToday: 0, cap: 100), "sense: quiet")
        expect(!SenseFollowRules.shouldFollow(proactivity: .active, aiConfigured: false, tokensToday: 0, cap: 100), "sense: no AI")
        expect(!SenseFollowRules.shouldFollow(proactivity: .active, aiConfigured: true, tokensToday: 100, cap: 100), "sense: cap reached")
        expect(SenseFollowRules.shouldFollow(proactivity: .active, aiConfigured: true, tokensToday: 999, cap: 0), "sense: no cap")
        expect(SenseFollowRules.clean("  「尽管」\n第二行") == "尽管", "sense: one line, no quotes")
        expect(SenseFollowRules.clean("  \n") == nil, "sense: empty")
        expect(SenseFollowRules.cacheKey(word: "猫", sentence: "猫が 好き") == SenseFollowRules.cacheKey(word: "猫", sentence: "猫が好き"), "sense: key ignores spaces")

        // 看提示 (as Android): a choice loses two wrong options, an order question starts with its first piece.
        expect(QuizHintRules.hiddenOptions(optionCount: 4, answer: 2) == [0, 1], "hint: two wrong options go")
        expect(QuizHintRules.hiddenOptions(optionCount: 4, answer: 0) == [1, 2], "hint: the answer stays")
        expect(QuizHintRules.hiddenOptions(optionCount: 3, answer: 1).count == 2 && !QuizHintRules.hiddenOptions(optionCount: 3, answer: 1).contains(1), "hint: three options")
        expect(QuizHintRules.hiddenOptions(optionCount: 4, answer: nil).isEmpty && QuizHintRules.hiddenOptions(optionCount: 4, answer: 9).isEmpty, "hint: no answer, nothing hidden")
        expect(QuizHintRules.startingPick(order: [2, 0, 1], partCount: 3) == 2 && QuizHintRules.startingPick(order: [], partCount: 3) == nil
               && QuizHintRules.startingPick(order: [5], partCount: 3) == nil, "hint: order starts with the first piece")

        // 词卡: 上次 row, 同形异义 label.
        expect(WordCardRules.isPreviousOffered(isFavorite: true, statusRaw: "new", hasOtherEncounter: true), "previous: collected word")
        expect(WordCardRules.isPreviousOffered(isFavorite: false, statusRaw: "learning", hasOtherEncounter: true), "previous: learning word")
        expect(!WordCardRules.isPreviousOffered(isFavorite: true, statusRaw: "known", hasOtherEncounter: true), "previous: not a known word")
        expect(!WordCardRules.isPreviousOffered(isFavorite: true, statusRaw: "ignored", hasOtherEncounter: true), "previous: not an ignored word")
        expect(!WordCardRules.isPreviousOffered(isFavorite: true, statusRaw: "learning", hasOtherEncounter: false), "previous: needs an earlier sentence")
        expect(!WordCardRules.isPreviousOffered(isFavorite: false, statusRaw: "new", hasOtherEncounter: true), "previous: not a plain look-up")
        expect(WordCardRules.previousLine(meaning: "散步", sentence: "朝早く起きて、公園を散歩した。") == "上次：散步 · 朝早く起きて、公園を散歩した。", "previous: both")
        expect(WordCardRules.previousLine(meaning: nil, sentence: "ある日のこと。") == "上次：ある日のこと。", "previous: sentence only")
        expect(WordCardRules.previousLine(meaning: "意思", sentence: " ") == "上次：意思", "previous: meaning only")
        expect(WordCardRules.previousLine(meaning: "", sentence: nil) == nil, "previous: nothing")
        expect(WordCardRules.previousLine(meaning: nil, sentence: String(repeating: "あ", count: 30)) == "上次：" + String(repeating: "あ", count: 20) + "…", "previous: sentence cut at 20")
        expect(WordCardRules.homographLabel == "中日同形异义" && WordCardRules.senseLine("尽管") == "本句里：尽管", "card: labels")

        // 词句本 级别 cycle.
        expect(NotebookLevelCycle.next(after: nil) == "N5" && NotebookLevelCycle.next(after: "N1") == "CET4" && NotebookLevelCycle.next(after: "GRE") == nil, "level cycle")
        expect(NotebookLevelCycle.levels.count == 12 && NotebookLevelCycle.menuTitle(nil) == "级别：全部（点一下换）", "level menu title")

        // Demo data: our own sentences, eight items, every item has a sentence, the levels are real.
        expect(DemoLearningData.items.count == 8, "demo: eight items")
        expect(DemoLearningData.items.allSatisfy { DemoLearningData.sentences.indices.contains($0.sentenceIndex) }, "demo: sentence index")
        expect(DemoLearningData.items.allSatisfy { LearningLevelTag.jlptLevels.contains($0.level) }, "demo: levels")
        expect(DemoLearningData.items.contains { $0.isHomographCheck }, "demo: one homograph")

        print("learning-ui-logic: \(checks - failures)/\(checks) passed")
        if failures > 0 { exit(1) }
    }
}

private extension DemoLearningData.Item {
    var isHomographCheck: Bool { homograph }
}

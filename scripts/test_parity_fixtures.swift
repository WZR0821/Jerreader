import Foundation

// Runs the cases in shared/parity/ against the Swift rules. The Android host
// test ParityFixturesTest runs the same files against the shared Kotlin rules,
// so a rule changed on one platform only fails one of the two.

private struct WordReviewFixture: Decodable {
    struct Step: Decodable { let grade: String; let step: Int; let delayMs: Int64 }
    struct Case: Decodable {
        let name: String
        let startStep: Int
        let paused: Bool
        let prefilledAnswers: Int
        let steps: [Step]
        let finalAnswerCount: Int
    }
    let nowMs: Int64
    let cases: [Case]
}

private struct WordStatusFixture: Decodable {
    struct StatusCase: Decodable {
        let name: String
        let step: Int
        let answers: Int
        let mark: String?
        let status: String
    }
    struct DueCase: Decodable {
        let name: String
        let answers: Int
        let paused: Bool
        let mark: String?
        let dueAtOffsetMs: Int64?
        let due: Bool
    }
    struct AllowanceCase: Decodable { let name: String; let limit: Int; let introducedToday: Int; let allowance: Int }
    struct RelookupCase: Decodable {
        let name: String
        let step: Int
        let answers: Int
        let mark: String?
        let dueAtOffsetMs: Int64?
        let previousLookupAt: String?
        let now: String
        let applied: Bool
        let expectStep: Int
        let expectDueNow: Bool
        let expectMark: String?
    }
    struct Limits: Decodable { let words: Int; let newWords: Int; let sentences: Int; let newSentences: Int }
    struct Introduced: Decodable { let words: Int; let sentences: Int }
    struct SessionItem: Decodable {
        let id: String
        let kind: String
        let bookId: String?
        let answers: Int
        let dueAtOffsetMs: Int64?
        let createdAtMs: Int64
        let mark: String?
        let paused: Bool
    }
    struct SessionCase: Decodable {
        let name: String
        let limits: Limits
        let introducedToday: Introduced
        let bookOrder: [String]
        let items: [SessionItem]
        let expect: [String]
    }
    let nowMs: Int64
    let status: [StatusCase]
    let due: [DueCase]
    let newAllowance: [AllowanceCase]
    let relookupTimeZone: String
    let relookup: [RelookupCase]
    let session: [SessionCase]
}

private struct WordEncounterFixture: Decodable {
    struct KeyCase: Decodable {
        let name: String
        let lookupKey: String
        let bookId: String?
        let pageIndex: Int?
        let sentence: String
        let key: String
    }
    struct PruneEntry: Decodable { let id: String; let lastSeenAtMs: Int64; let firstSeenAtMs: Int64 }
    struct PruneCase: Decodable { let name: String; let cap: Int; let encounters: [PruneEntry]; let kept: [String] }
    struct BestEntry: Decodable { let id: String; let bookId: String?; let lastSeenAtMs: Int64 }
    struct BestCase: Decodable { let name: String; let bookId: String?; let encounters: [BestEntry]; let best: String? }
    struct RotateEntry: Decodable { let id: String; let bookId: String?; let firstSeenAtMs: Int64 }
    struct RotateCase: Decodable {
        let name: String
        let bookId: String?
        let answers: Int
        let encounters: [RotateEntry]
        let pick: String?
    }
    struct BelongsCase: Decodable {
        let name: String
        let bookId: String
        let legacySourceBookId: String?
        let encounterBookIds: [String?]
        let belongs: Bool
    }
    let cap: Int
    let key: [KeyCase]
    let prune: [PruneCase]
    let best: [BestCase]
    let belongs: [BelongsCase]
    let rotate: [RotateCase]
}

private struct SentencePracticeFixture: Decodable {
    struct Expected: Decodable { let answer: String; let prompt: String }
    struct Case: Decodable { let name: String; let source: String; let answer: String; let expected: Expected? }
    let cases: [Case]
}

private struct BackupPruneFixture: Decodable {
    struct Backup: Decodable { let name: String; let createdAtMs: Int64; let sizeBytes: Int64 }
    struct Case: Decodable {
        let name: String
        let retentionDays: Int
        let maximumBackupCount: Int
        let maximumTotalBytes: Int64
        let backups: [Backup]
        let removed: [String]
        let remaining: [String]
        let isOverLimit: Bool
    }
    let nowMs: Int64
    let cases: [Case]
}

private struct ReadingCompanionFixture: Decodable {
    struct Signal: Decodable {
        let lookupKey: String
        let displayTerm: String
        let lemma: String?
        let sentenceContext: String
        let sourceBookId: String
        let sourceBookTitle: String
        let lookupCount: Int
        let known: [Bool]
    }
    struct ReviewSummaryCase: Decodable {
        let name: String
        let known: [Bool]
        let failedAnswerCount: Int
        let lapseCount: Int
        let successStreak: Int
        let hasUnresolvedFailure: Bool
    }
    struct MapItem: Decodable { let lookupKey: String; let kind: String; let score: Int; let reason: String }
    struct ConfusionMapCase: Decodable {
        let name: String
        let limit: Int
        let bookId: String?
        let signals: [Signal]
        let items: [MapItem]
        let topKind: String?
        let summary: String
    }
    struct AssistCase: Decodable {
        let name: String
        let mode: String
        let bookId: String?
        let signals: [Signal]
        let level: String
        let focusTerms: [String]
        let instruction: String
        let reason: String
    }
    struct ClosureItem: Decodable { let lookupKey: String; let displayTerm: String; let sentenceContext: String }
    struct ClosurePrompt: Decodable { let title: String; let prompt: String; let searchTerm: String? }
    struct ClosureCase: Decodable {
        let name: String
        let mode: String
        let chapterTitle: String
        let items: [ClosureItem]
        let prompts: [ClosurePrompt]
    }
    struct RecapCase: Decodable {
        let name: String
        let mode: String
        let bookTitle: String
        let chapterTitle: String
        let terms: [String]
        let title: String
        let bullets: [String]
    }
    struct LensPromptCase: Decodable {
        let name: String
        let mode: String
        let companionMode: String
        let assistLevel: String
        let adaptiveInstruction: String?
        let focusTerms: [String]
        let sourceLanguage: String?
        let responseLanguage: String
        let grammarPrompt: String?
        let expected: String
    }
    let reviewSummary: [ReviewSummaryCase]
    let confusionMap: [ConfusionMapCase]
    let assist: [AssistCase]
    let closure: [ClosureCase]
    let recap: [RecapCase]
    let lensPrompt: [LensPromptCase]
}

private struct AIActionsFixture: Decodable {
    struct Action: Decodable { let id: String; let title: String }
    struct ActionsCase: Decodable { let sourceLanguage: String?; let expected: [Action] }
    struct PresetsCase: Decodable { let sourceLanguage: String?; let expected: [String] }
    struct InstructionCase: Decodable {
        let name: String
        let action: String
        let sourceLanguage: String?
        let responseLanguage: String
        let expected: String
    }
    struct MaterialCase: Decodable {
        let name: String
        let source: String
        let translation: String?
        let context: String?
        let expected: String
    }
    struct Turn: Decodable { let question: String; let answer: String? }
    struct Message: Decodable { let role: String; let text: String }
    struct FollowUpCase: Decodable {
        let name: String
        let source: String
        let translation: String?
        let context: String?
        let sourceLanguage: String?
        let responseLanguage: String
        let turns: [Turn]
        let messages: [Message]
        let flattened: String
    }
    struct BadgeCase: Decodable { let model: String?; let usedContext: Bool; let expected: String }
    let guardSentence: String
    let maximumFollowUpTurns: Int
    let actions: [ActionsCase]
    let presets: [PresetsCase]
    let instructions: [InstructionCase]
    let material: [MaterialCase]
    let followUp: [FollowUpCase]
    let badge: [BadgeCase]

    enum CodingKeys: String, CodingKey {
        case guardSentence = "guard"
        case maximumFollowUpTurns, actions, presets, instructions, material, followUp, badge
    }
}

private struct ChapterEstimateFixture: Decodable {
    struct Rule: Decodable {
        let minimumReadingSeconds: Double
        let minimumProgression: Double
        let maximumMinutes: Int
        let underOneMinuteSeconds: Double
    }
    struct Case: Decodable {
        let name: String
        let readingSeconds: Double
        let progression: Double
        let chapterEnd: Double?
        let minutes: Int?
        let text: String?
    }
    let rule: Rule
    let cases: [Case]
}

private struct LookupHintFixture: Decodable {
    struct Case: Decodable {
        let name: String
        let lookupCount: Int
        let previousLookupAt: String?
        let hint: String?
        let addToVocabularyIsPrimary: Bool
    }
    let timeZone: String
    let now: String
    let cases: [Case]
}

private struct CompanionDotFixture: Decodable {
    struct Case: Decodable {
        let name: String
        let progress: Double
        let lastOpenedAt: String?
        let expected: Bool
    }
    let minimumProgress: Double
    let quietHours: Int
    let now: String
    let cases: [Case]
}

private struct WordEligibilityFixture: Decodable {
    struct Case: Decodable {
        let name: String
        let text: String
        let language: String?
        let term: String?
    }
    let cases: [Case]
}

private var failures = 0

private func expect<T: Equatable>(_ actual: T, _ expected: T, _ label: String) {
    guard actual != expected else { return }
    failures += 1
    print("FAIL: \(label): expected \(expected), got \(actual)")
}

private func load<T: Decodable>(_ name: String, as type: T.Type) throws -> T {
    // safe_ios_validation.py runs host suites from the repository root.
    let url = URL(fileURLWithPath: "shared/parity/" + name)
    return try JSONDecoder().decode(T.self, from: Data(contentsOf: url))
}

private func date(_ milliseconds: Int64) -> Date {
    Date(timeIntervalSince1970: Double(milliseconds) / 1000)
}

private func fail(_ message: String) {
    failures += 1
    print("FAIL: " + message)
}

/// A language tag of a fixture; a tag the app does not know fails the case.
private func language(_ tag: String?, _ label: String) -> (ok: Bool, value: LanguageCode?) {
    guard let tag else { return (true, nil) }
    guard let value = LanguageCode(rawValue: tag) else {
        fail(label + ": unknown language " + tag)
        return (false, nil)
    }
    return (true, value)
}

private func isoDate(_ text: String, _ label: String) -> Date? {
    let formatter = ISO8601DateFormatter()
    formatter.formatOptions = [.withInternetDateTime]
    guard let value = formatter.date(from: text) else {
        fail(label + ": unreadable date " + text)
        return nil
    }
    return value
}

private func signal(_ json: ReadingCompanionFixture.Signal) -> ReadingErrorSignal {
    ReadingErrorSignal(
        lookupKey: json.lookupKey,
        displayTerm: json.displayTerm,
        lemma: json.lemma,
        sentenceContext: json.sentenceContext,
        sourceBookID: json.sourceBookId,
        sourceBookTitle: json.sourceBookTitle,
        lookupCount: json.lookupCount,
        review: ReadingReviewSummary.of(json.known)
    )
}

/// The Kotlin test builds the same placeholder items for the closure and recap cases.
private func confusionItem(_ key: String, _ term: String, _ sentence: String) -> ReadingConfusionItem {
    ReadingConfusionItem(
        lookupKey: key,
        displayTerm: term,
        kind: .wordMeaning,
        score: 1,
        reason: "",
        sentenceContext: sentence,
        sourceBookID: "b1",
        sourceBookTitle: "书一"
    )
}

private func checkReadingCompanion() throws {
    let root = try load("reading_companion.json", as: ReadingCompanionFixture.self)

    for testCase in root.reviewSummary {
        expect(
            ReadingReviewSummary.of(testCase.known),
            ReadingReviewSummary(
                failedAnswerCount: testCase.failedAnswerCount,
                lapseCount: testCase.lapseCount,
                successStreak: testCase.successStreak,
                hasUnresolvedFailure: testCase.hasUnresolvedFailure
            ),
            testCase.name
        )
    }

    for testCase in root.confusionMap {
        let map = ReadingConfusionMapPolicy.build(
            testCase.signals.map(signal),
            limit: testCase.limit,
            bookID: testCase.bookId
        )
        expect(map.items.map(\.lookupKey), testCase.items.map(\.lookupKey), testCase.name + ": order")
        for (want, got) in zip(testCase.items, map.items) {
            let label = testCase.name + ", " + got.lookupKey
            expect(got.kind.rawValue, want.kind, label + ": kind")
            expect(got.score, want.score, label + ": score")
            expect(got.reason, want.reason, label + ": reason")
        }
        expect(map.topKind?.rawValue, testCase.topKind, testCase.name + ": top kind")
        expect(map.summary, testCase.summary, testCase.name + ": summary")
    }

    for testCase in root.assist {
        let assist = AdaptiveReadingAssistPolicy.resolve(
            testCase.signals.map(signal),
            mode: ReadingCompanionMode.from(storageID: testCase.mode),
            bookID: testCase.bookId
        )
        expect(assist.level.rawValue, testCase.level, testCase.name + ": level")
        expect(assist.focusTerms, testCase.focusTerms, testCase.name + ": focus")
        expect(assist.instruction, testCase.instruction, testCase.name + ": instruction")
        expect(assist.reason, testCase.reason, testCase.name + ": reason")
    }

    for testCase in root.closure {
        let plan = ChapterClosurePolicy.build(
            mode: ReadingCompanionMode.from(storageID: testCase.mode),
            chapterTitle: testCase.chapterTitle,
            confusionItems: testCase.items.map { confusionItem($0.lookupKey, $0.displayTerm, $0.sentenceContext) }
        )
        expect(plan.chapterTitle, testCase.chapterTitle, testCase.name + ": chapter")
        expect(plan.estimatedSeconds, 90, testCase.name + ": seconds")
        expect(plan.prompts.count, testCase.prompts.count, testCase.name + ": prompt count")
        for (index, (want, got)) in zip(testCase.prompts, plan.prompts).enumerated() {
            let label = testCase.name + ", prompt \(index + 1)"
            expect(got.title, want.title, label + ": title")
            expect(got.prompt, want.prompt, label + ": text")
            expect(got.searchTerm, want.searchTerm, label + ": search")
        }
    }

    for testCase in root.recap {
        let recap = ContinuationRecapPolicy.build(
            mode: ReadingCompanionMode.from(storageID: testCase.mode),
            bookTitle: testCase.bookTitle,
            chapterTitle: testCase.chapterTitle,
            confusionItems: testCase.terms.map { confusionItem("k|" + $0, $0, "") }
        )
        expect(recap.title, testCase.title, testCase.name + ": title")
        expect(recap.bullets, testCase.bullets, testCase.name + ": bullets")
    }

    for testCase in root.lensPrompt {
        guard let mode = AIReadingLensMode(rawValue: testCase.mode),
              let level = ReadingAssistLevel(rawValue: testCase.assistLevel),
              let response = LanguageCode(rawValue: testCase.responseLanguage)
        else {
            fail(testCase.name + ": unknown mode, level or language")
            continue
        }
        let source: LanguageCode?
        if let tag = testCase.sourceLanguage {
            guard let parsed = LanguageCode(rawValue: tag) else {
                fail(testCase.name + ": unknown source language " + tag)
                continue
            }
            source = parsed
        } else {
            source = nil
        }
        let options = ReadingLensOptions(
            mode: mode,
            companionMode: ReadingCompanionMode.from(storageID: testCase.companionMode),
            assistLevel: level,
            adaptiveInstruction: testCase.adaptiveInstruction,
            focusTerms: testCase.focusTerms
        )
        expect(
            AIReadingLensPromptPolicy.rendered(
                options,
                sourceLanguage: source,
                responseLanguage: response,
                grammarPrompt: testCase.grammarPrompt
            ),
            testCase.expected,
            testCase.name
        )
    }

    let total = root.reviewSummary.count + root.confusionMap.count + root.assist.count
        + root.closure.count + root.recap.count + root.lensPrompt.count
    print("checked \(total) reading-companion cases")
}

private func checkAIActions() throws {
    let root = try load("ai_actions.json", as: AIActionsFixture.self)
    expect(AIReadingActionPolicy.guardSentence, root.guardSentence, "ai actions: guard")
    expect(AIReadingActionPolicy.maximumFollowUpTurns, root.maximumFollowUpTurns, "ai actions: maximum turns")

    for testCase in root.actions {
        let label = "actions for " + (testCase.sourceLanguage ?? "auto")
        let source = language(testCase.sourceLanguage, label)
        guard source.ok else { continue }
        let actions = AIReadingActionPolicy.actions(for: source.value)
        expect(actions.map(\.rawValue), testCase.expected.map(\.id), label + ": ids")
        expect(actions.map(\.title), testCase.expected.map(\.title), label + ": titles")
    }

    for testCase in root.presets {
        let label = "presets for " + (testCase.sourceLanguage ?? "auto")
        let source = language(testCase.sourceLanguage, label)
        guard source.ok else { continue }
        expect(AIReadingActionPolicy.presets(for: source.value), testCase.expected, label)
    }

    for testCase in root.instructions {
        let source = language(testCase.sourceLanguage, testCase.name)
        let response = language(testCase.responseLanguage, testCase.name)
        guard source.ok, response.ok, let responseLanguage = response.value,
              let action = AIReadingAction(rawValue: testCase.action)
        else {
            fail(testCase.name + ": unknown action or language")
            continue
        }
        expect(
            AIReadingActionPolicy.instruction(
                for: action, sourceLanguage: source.value, responseLanguage: responseLanguage
            ),
            testCase.expected,
            testCase.name
        )
    }

    for testCase in root.material {
        expect(
            AIReadingActionPolicy.material(
                source: testCase.source, translation: testCase.translation, context: testCase.context
            ),
            testCase.expected,
            testCase.name
        )
    }

    for testCase in root.followUp {
        let source = language(testCase.sourceLanguage, testCase.name)
        let response = language(testCase.responseLanguage, testCase.name)
        guard source.ok, response.ok, let responseLanguage = response.value else { continue }
        let turns = testCase.turns.map { AIFollowUpTurn(question: $0.question, answer: $0.answer) }
        let messages = AIReadingActionPolicy.followUpMessages(
            source: testCase.source,
            translation: testCase.translation,
            context: testCase.context,
            sourceLanguage: source.value,
            responseLanguage: responseLanguage,
            turns: turns
        )
        expect(messages.map(\.role.rawValue), testCase.messages.map(\.role), testCase.name + ": roles")
        expect(messages.map(\.text), testCase.messages.map(\.text), testCase.name + ": messages")
        expect(
            AIReadingActionPolicy.followUpFlattened(
                source: testCase.source,
                translation: testCase.translation,
                context: testCase.context,
                turns: turns
            ),
            testCase.flattened,
            testCase.name + ": flattened"
        )
    }

    for testCase in root.badge {
        expect(
            AIReadingActionPolicy.badge(model: testCase.model, usedContext: testCase.usedContext),
            testCase.expected,
            "badge for " + (testCase.model ?? "nil")
        )
    }

    let total = root.actions.count + root.presets.count + root.instructions.count
        + root.material.count + root.followUp.count + root.badge.count
    print("checked \(total) ai-action cases")
}

private func checkChapterEstimate() throws {
    let root = try load("chapter_estimate.json", as: ChapterEstimateFixture.self)
    expect(ChapterTimeEstimatePolicy.minimumReadingSeconds, root.rule.minimumReadingSeconds, "chapter: minimum seconds")
    expect(ChapterTimeEstimatePolicy.minimumProgression, root.rule.minimumProgression, "chapter: minimum progression")
    expect(ChapterTimeEstimatePolicy.maximumMinutes, root.rule.maximumMinutes, "chapter: maximum minutes")
    expect(ChapterTimeEstimatePolicy.underOneMinuteSeconds, root.rule.underOneMinuteSeconds, "chapter: under a minute")
    for testCase in root.cases {
        let minutes = ChapterTimeEstimatePolicy.minutes(
            readingSeconds: testCase.readingSeconds,
            progression: testCase.progression,
            chapterEnd: testCase.chapterEnd
        )
        expect(minutes, testCase.minutes, testCase.name + ": minutes")
        expect(ChapterTimeEstimatePolicy.text(minutes: minutes), testCase.text, testCase.name + ": text")
    }
    print("checked \(root.cases.count) chapter-estimate cases")
}

private func checkLookupHint() throws {
    let root = try load("lookup_hint.json", as: LookupHintFixture.self)
    guard let timeZone = TimeZone(identifier: root.timeZone) else {
        fail("lookup hint: unknown time zone " + root.timeZone)
        return
    }
    guard let now = isoDate(root.now, "lookup hint: now") else { return }
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = timeZone
    for testCase in root.cases {
        var previous: Date?
        if let text = testCase.previousLookupAt {
            guard let parsed = isoDate(text, testCase.name) else { continue }
            previous = parsed
        }
        expect(
            LookupHintPolicy.hint(
                lookupCount: testCase.lookupCount, previousLookupAt: previous, now: now, calendar: calendar
            ),
            testCase.hint,
            testCase.name + ": hint"
        )
        expect(
            LookupHintPolicy.addToVocabularyIsPrimary(lookupCount: testCase.lookupCount),
            testCase.addToVocabularyIsPrimary,
            testCase.name + ": primary"
        )
    }
    print("checked \(root.cases.count) lookup-hint cases")
}

private func checkCompanionDot() throws {
    let root = try load("companion_dot.json", as: CompanionDotFixture.self)
    expect(ReaderCompanionDotPolicy.minimumProgress, root.minimumProgress, "dot: minimum progress")
    expect(ReaderCompanionDotPolicy.quietHours, root.quietHours, "dot: quiet hours")
    guard let now = isoDate(root.now, "dot: now") else { return }
    for testCase in root.cases {
        var last: Date?
        if let text = testCase.lastOpenedAt {
            guard let parsed = isoDate(text, testCase.name) else { continue }
            last = parsed
        }
        expect(
            ReaderCompanionDotPolicy.showsDot(progress: testCase.progress, lastOpenedAt: last, now: now),
            testCase.expected,
            testCase.name
        )
    }
    print("checked \(root.cases.count) companion-dot cases")
}

/// 2.2.2 §6.5: which card texts 加入生词本 takes. Terms are compared scalar by
/// scalar: Swift's `==` treats canonically equivalent strings as equal, which
/// would hide a missing NFC step.
private func checkWordEligibility() throws {
    let root = try load("word_eligibility.json", as: WordEligibilityFixture.self)
    for testCase in root.cases {
        let tag = language(testCase.language, testCase.name)
        guard tag.ok else { continue }
        let term = ReaderVocabularyCandidate.term(from: testCase.text, language: tag.value)
        expect(
            term.map { $0.unicodeScalars.map(\.value) },
            testCase.term.map { $0.unicodeScalars.map(\.value) },
            testCase.name
        )
    }
    if root.cases.count < 40 {
        fail("word eligibility: word_eligibility.json lost its cases")
    }
    print("checked \(root.cases.count) word-eligibility cases")
}

/// 2.7.0 §2.2: vocabulary status and which words are due.
private func checkWordStatus() throws {
    let root = try load("word_status.json", as: WordStatusFixture.self)
    let now = date(root.nowMs)
    for testCase in root.status {
        var state = WordReviewState()
        state.step = testCase.step
        state.mark = testCase.mark
        state.answers = Array(
            repeating: ReviewAnswer(at: Date(timeIntervalSince1970: 0), known: false),
            count: testCase.answers
        )
        expect(VocabularyStatus.of(state).rawValue, testCase.status, testCase.name)
    }
    for testCase in root.due {
        var state = WordReviewState()
        state.paused = testCase.paused
        state.mark = testCase.mark
        state.answers = Array(
            repeating: ReviewAnswer(at: Date(timeIntervalSince1970: 0), known: false),
            count: testCase.answers
        )
        state.dueAt = testCase.dueAtOffsetMs.map { date(root.nowMs + $0) } ?? .distantPast
        expect(state.isDue(at: now), testCase.due, testCase.name)
    }
    for testCase in root.newAllowance {
        expect(
            ReviewSessionRules.newAllowance(limit: testCase.limit, introducedToday: testCase.introducedToday),
            testCase.allowance, testCase.name
        )
    }
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: root.relookupTimeZone) ?? .current
    for testCase in root.relookup {
        var state = WordReviewState()
        state.step = testCase.step
        state.mark = testCase.mark
        state.answers = Array(
            repeating: ReviewAnswer(at: Date(timeIntervalSince1970: 0), known: false),
            count: testCase.answers
        )
        state.dueAt = testCase.dueAtOffsetMs.map { date(root.nowMs + $0) } ?? .distantPast
        guard let at = isoDate(testCase.now, testCase.name) else { continue }
        let previous = testCase.previousLookupAt.flatMap { isoDate($0, testCase.name) }
        let applied = state.applyRelookup(previousLookupAt: previous, now: at, calendar: calendar)
        expect(applied, testCase.applied, testCase.name + ": applied")
        expect(state.step, testCase.expectStep, testCase.name + ": step")
        expect(state.dueAt == at, testCase.expectDueNow, testCase.name + ": due now")
        expect(state.mark, testCase.expectMark, testCase.name + ": mark")
    }
    for testCase in root.session {
        let items = testCase.items.map { item -> ReviewSessionRules.Item in
            var state = WordReviewState()
            state.paused = item.paused
            state.mark = item.mark
            state.answers = Array(
                repeating: ReviewAnswer(at: Date(timeIntervalSince1970: 0), known: false),
                count: item.answers
            )
            state.dueAt = item.dueAtOffsetMs.map { date(root.nowMs + $0) } ?? .distantPast
            return ReviewSessionRules.Item(
                id: item.id, kind: item.kind == "word" ? .word : .sentence, bookID: item.bookId,
                state: state, createdAt: date(item.createdAtMs)
            )
        }
        let limits = ReviewSessionRules.Limits(
            words: testCase.limits.words, newWords: testCase.limits.newWords,
            sentences: testCase.limits.sentences, newSentences: testCase.limits.newSentences
        )
        let ids = ReviewSessionRules.session(
            items: items, limits: limits,
            introducedToday: (testCase.introducedToday.words, testCase.introducedToday.sentences),
            bookOrder: testCase.bookOrder, now: now
        )
        expect(ids, testCase.expect, testCase.name)
    }
    if root.status.count < 10 || root.due.count < 9 || root.relookup.count < 7 || root.session.count < 5 {
        fail("word status: word_status.json lost its cases")
    }
    print("checked \(root.status.count) status, \(root.due.count) due, \(root.newAllowance.count) allowance, \(root.relookup.count) relookup, \(root.session.count) session cases")
}

/// 2.7.0 §2.1: the encounter key, the 30-per-word cap, the best encounter and
/// which words belong to a book.
private func checkWordEncounter() throws {
    let root = try load("word_encounter.json", as: WordEncounterFixture.self)
    expect(WordEncounterRules.cap, root.cap, "encounter cap")
    for testCase in root.key {
        let key = WordEncounterRules.key(
            lookupKey: testCase.lookupKey, bookID: testCase.bookId,
            pageIndex: testCase.pageIndex, sentence: testCase.sentence
        )
        expect(key, testCase.key, testCase.name)
    }
    for testCase in root.prune {
        let entries = testCase.encounters.map {
            WordEncounterRules.Entry(id: $0.id, lastSeenAtMs: $0.lastSeenAtMs, firstSeenAtMs: $0.firstSeenAtMs)
        }
        expect(WordEncounterRules.pruned(entries, cap: testCase.cap), testCase.kept, testCase.name)
    }
    for testCase in root.best {
        let entries = testCase.encounters.map {
            WordEncounterRules.Entry(id: $0.id, bookID: $0.bookId, lastSeenAtMs: $0.lastSeenAtMs)
        }
        expect(WordEncounterRules.best(entries, bookID: testCase.bookId), testCase.best, testCase.name)
    }
    for testCase in root.belongs {
        expect(
            WordEncounterRules.belongs(
                bookID: testCase.bookId, legacySourceBookID: testCase.legacySourceBookId,
                encounterBookIDs: testCase.encounterBookIds
            ),
            testCase.belongs, testCase.name
        )
    }
    for testCase in root.rotate {
        let entries = testCase.encounters.map {
            WordEncounterRules.Entry(id: $0.id, bookID: $0.bookId, firstSeenAtMs: $0.firstSeenAtMs)
        }
        expect(WordEncounterRules.rotate(entries, bookID: testCase.bookId, answers: testCase.answers), testCase.pick, testCase.name)
    }
    if root.key.count < 8 || root.prune.count < 6 || root.best.count < 5 || root.belongs.count < 4 {
        fail("word encounter: word_encounter.json lost its cases")
    }
    print("checked \(root.key.count) key, \(root.prune.count) prune, \(root.best.count) best, \(root.belongs.count) belongs, \(root.rotate.count) rotate cases")
}

private func checkLearningLoop() throws {
    let url = URL(fileURLWithPath: "shared/parity/learning_loop.json")
    guard let root = JerreaderStrictJSON.parse(try String(contentsOf: url, encoding: .utf8)) else {
        return expect(false, true, "learning loop fixture")
    }
    func rows(_ key: String) -> [JerreaderJSONValue] { root[key]!.arrayValue! }
    func number(_ value: JerreaderJSONValue?) -> Int {
        if case .int(let n) = value { return n }
        return -1
    }
    for c in rows("weakSection") {
        expect(LearningLoop.showWeakest(number(c[0])), number(c[1]) == 1, "distinct incorrect topics")
    }
    for c in rows("batch") {
        expect(LearningLoop.batchSize(number(c[0])), number(c[1]), "manual session size")
    }
    for c in rows("swipe") {
        expect(LearningLoop.swipe(open: c["open"]!.isTrue, x: Double(number(c["x"])), y: Double(number(c["y"])),
                                  velocity: Double(number(c["vx"]))), number(c["grade"]), "review gesture")
    }
    for c in rows("add") {
        expect(LearningLoop.target(correct: c["correct"]!.isTrue, hint: c["hint"]!.isTrue,
            selected: c["selected"]!.isTrue, kind: c["kind"]!.stringValue!), c["target"]!.stringValue!, "selection")
    }
    for c in rows("undo") {
        expect(LearningLoop.undoable(milliseconds: number(c["ms"])), c["allowed"]!.isTrue, "undo deadline")
    }
    for c in rows("pick") {
        expect(LearningLoop.matches(book: c["book"]!.stringValue!, books: ["A"], kind: c["kind"]!.stringValue!,
            want: c["want"]!.stringValue!, filter: c["filter"]!.stringValue!, due: c["due"]!.isTrue,
            learning: c["learning"]!.isTrue), c["in"]!.isTrue, "manual review filter")
    }
    for c in rows("details") {
        expect(LearningLoop.detail(c["kind"]!.stringValue!), c["page"]!.stringValue!, "weak point")
    }
    for c in rows("retry") {
        let original = c["payload"]!
        let retry = LearningLoop.retry(original, shuffle: c["shuffle"]!.arrayValue!.map { number($0) })
        expect(retry == nil, c["invalid"]?.isTrue == true, "invalid retry")
        guard let retry else { continue }
        expect(retry["answer"], c["answer"], "remapped answer")
        expect(retry["order"], c["order"], "remapped parts")
        expect(retry["y"], original["y"], "keep explanation")
        expect(retry["options"]?[number(retry["answer"])], original["options"]?[number(original["answer"])], "same answer")
    }
    for c in rows("map") {
        expect(LearningLoop.mapAction(saved: c["saved"]!.isTrue), c["action"]!.stringValue!, "confusion map")
    }
    for c in rows("next") {
        expect(LearningLoop.next(wrong: number(c["wrong"]), due: number(c["due"]), book: c["book"]!.isTrue),
               c["action"]!.stringValue!, "one next step")
    }
    expect(rows("entry").compactMap(\.stringValue), [LearningLoop.local, LearningLoop.ai], "entry costs")
    for c in rows("relookup") {
        expect(LearningLoop.relookup(known: c["known"]!.isTrue, rescheduled: c["rescheduled"]!.isTrue),
               c["message"]!.stringValue!, "return mastered word")
    }
}

private func checkQuizQuality() throws {
    struct Fixture: Decodable {
        struct Gate: Decodable { let source, translation, language: String; let hasFocus, allowed: Bool }
        struct Focus: Decodable { let source, part: String; let valid: Bool }
        struct Choices: Decodable { let options: [String]; let valid: Bool }
        struct Broken: Decodable { let text: String; let ids: [Int] }
        let system, audit: String
        let gate: [Gate], equivalent: [[String]], focus: [Focus], choices: [Choices], broken: [Broken]
    }
    let url = URL(fileURLWithPath: "shared/parity/quiz_history.json")
    let history = JerreaderStrictJSON.parse(try String(contentsOf: url, encoding: .utf8))?["cases"]?.arrayValue ?? []
    expect(history.count, 12, "old quiz coverage")
    for row in history {
        let payload = row["payload"] ?? .null
        expect(QuizTextGate.original(payload), row["source"]?.stringValue, "recover original")
        expect(QuizTextGate.keepUnstarted(payload, hasFocus: row["hasFocus"]?.isTrue == true), row["keep"]?.isTrue == true, row["name"]?.stringValue ?? "")
    }
    let cases = try load("quiz_quality.json", as: Fixture.self)
    expect(QuizAuthorPrompt.system, cases.system, "quiz author prompt")
    expect(QuizAuthorPrompt.audit, cases.audit, "blind review prompt")
    expect(cases.gate.count >= 60, true, "gate coverage")
    for c in cases.gate {
        expect(QuizTextGate.admits(c.source, c.translation, c.language, hasFocus: c.hasFocus), c.allowed, c.source + " / " + c.translation)
    }
    for group in cases.equivalent { expect(Set(group.map(QuizTextGate.key)).count, 1, group.joined()) }
    for c in cases.focus { expect(QuizTextGate.contains(c.source, c.part), c.valid, c.part) }
    for c in cases.choices { expect(QuizTextGate.distinct(c.options), c.valid, c.options.joined()) }
    for c in cases.broken {
        let ids = QuizTextGate.recover(c.text)?["x"]?.arrayValue?.compactMap { row -> Int? in
            if case .int(let n) = row["i"] { return n }
            return nil
        }
        expect(ids ?? [], c.ids, "recover " + c.text)
    }
    print("checked \(cases.gate.count) quiz sources, \(cases.broken.count) damaged replies, options, focus and both prompts")
}

@main
struct ParityFixtureTests {
    static func main() throws {
        try checkLearningLoop()
        try checkQuizQuality()
        struct Quotations: Decodable {
            struct Sample: Decodable {
                let name, text: String
                let width, height, size: Double
                let pad: Bool
                let lines: [String]
            }
            let cases: [Sample]
        }
        let samples = try load("home_quotation.json", as: Quotations.self).cases
        for sample in samples {
            let result = QuotationColumns.fit(sample.text, width: sample.width, height: sample.height, pad: sample.pad)
            expect(result.size, sample.size, sample.name + " size")
            expect(result.lines, sample.lines, sample.name + " columns")
        }
        print("checked \(samples.count) vertical quotations")
        struct Session: Decodable {
            struct Reimport: Decodable { let old, target: String; let live, fingerprintMatch, reconnect: Bool }
            let reimport: [Reimport]
            struct Scope: Decodable { let book, origin: String?; let batch, allow: Bool }
            struct Restore: Decodable { let local, incoming, already, expected: Int; let independent: Bool }
            struct Today: Decodable { let reviewed, due, new, relearning, total: Int }
            struct Ratings: Decodable { let days: [String]; let known: [Bool]; let first: [Int]; let `repeat`: Int }
            struct Reset: Decodable { let paused: Bool; let mark: String; let answers: Int }
            struct WordFace: Decodable {
                let surface: String, lemma, reading, translation: String?
                let meanings: [String]
                let showReading, showTranslation: Bool
            }
            let wordFace: [WordFace]
            let reset: [Reset]
            let ratings: [Ratings]
            struct Automatic: Decodable { let consent, history, paused, quiet, autoQuiz, explain, quiz: Bool }
            let automatic: [Automatic]
            struct Events: Decodable { let valid, seen: [String]; let accepted: [Int] }
            let scope: [Scope], restore: [Restore], today: [Today], events: [Events]
        }
        let session = try load("learning_session.json", as: Session.self)
        for c in session.automatic {
            for quiz in [false, true] {
                expect(LearningSessionRules.allowsAutomatic(consent: c.consent, history: c.history, paused: c.paused,
                    quiet: c.quiet, autoQuiz: c.autoQuiz, quiz: quiz), quiz ? c.quiz : c.explain, "automatic permission")
            }
        }
        for c in session.reimport {
            expect(LearningSessionRules.reconnect(c.old, c.target, c.live, c.fingerprintMatch), c.reconnect, "deleted book reimport")
        }
        for c in session.wordFace {
            expect(LearningSessionRules.faceReading(c.surface, c.lemma, c.reading) != nil, c.showReading, "surface reading")
            expect(LearningSessionRules.sentenceTranslation(c.translation, c.meanings) != nil, c.showTranslation, "distinct translation")
        }
        for c in session.reset {
            var state = WordReviewState()
            state.paused = c.paused
            state.mark = c.mark.isEmpty ? nil : c.mark
            for _ in 0..<c.answers { state.grade(.known, at: Date(timeIntervalSince1970: 1)) }
            let fresh = state.resetSchedule().resetSchedule()
            expect(fresh.isNew, true, "restart schedule")
            expect(fresh.paused, c.paused, "preserve pause")
            expect(fresh.mark ?? "", c.mark, "preserve manual status")
            expect(fresh.history.count, c.answers, "retain reset history once")
        }
        for c in session.scope {
            expect(LearningSessionRules.admits(c.book, c.origin, c.batch), c.allow, "source restriction")
        }
        for c in session.restore {
            expect(LearningSessionRules.restored(c.local, c.incoming, c.already, c.independent), c.expected, "restore once")
        }
        for c in session.today {
            expect(LearningSessionRules.total(c.reviewed, c.due, c.new, c.relearning), c.total, "distinct today")
        }
        for c in session.ratings {
            let ids = LearningSessionRules.firstRatings(c.days)
            expect(ids, c.first, "first formal self-rating per local day")
            expect(c.known.count - ids.count, c.repeat, "repeat reviews")
        }
        for c in session.events {
            expect(ReaderPracticeRules.acceptedIndices(valid: Set(c.valid), answers: c.seen), c.accepted, "event ID")
        }
        let review = try load("word_review.json", as: WordReviewFixture.self)
        let now = date(review.nowMs)
        for testCase in review.cases {
            var state = WordReviewState()
            state.step = testCase.startStep
            state.paused = testCase.paused
            state.answers = Array(
                repeating: ReviewAnswer(at: Date(timeIntervalSince1970: 0), known: false),
                count: testCase.prefilledAnswers
            )
            for (index, step) in testCase.steps.enumerated() {
                guard let grade = ReviewGrade(rawValue: step.grade) else {
                    failures += 1
                    print("FAIL: \(testCase.name): unknown grade \(step.grade)")
                    continue
                }
                state.grade(grade, at: now)
                let label = "\(testCase.name), answer \(index + 1)"
                expect(state.step, step.step, label + ": step")
                expect(Int64((state.dueAt.timeIntervalSince(now) * 1000).rounded()), step.delayMs, label + ": delay")
                expect(state.answers.last?.known, grade == .known, label + ": recorded")
            }
            expect(state.paused, testCase.paused, testCase.name + ": paused")
            expect(state.answers.count, testCase.finalAnswerCount, testCase.name + ": history size")
        }
        print("checked \(review.cases.count) review cases")

        struct ReaderCases: Decodable {
            struct Score: Decodable { let ids, answers: [String]; let correct: [Bool]; let expected: [Int] }
            struct Cloze: Decodable { let text, answer: String }
            let cloze: [Cloze]
            struct Order: Decodable { let text, result: String; let eligible, valid: Bool }
            let orders: [Order]
            struct Parts: Decodable { let text: String; let pieces: [String]; let valid: Bool }
            struct Turn: Decodable { let progress: Double; let cancelled, commit: Bool }
            struct Seam: Decodable { let widths: [Int]; let overlap, expected: Int }
            let score: [Score]; let parts: [Parts]; let turn: [Turn]; let seam: [Seam]
        }
        let cases = try load("reader_practice.json", as: ReaderCases.self)
        for c in cases.cloze { expect(ReaderPracticeRules.missingWord(c.text), c.answer, "cloze") }
        for c in cases.score {
            let indices = ReaderPracticeRules.acceptedIndices(valid: Set(c.ids), answers: c.answers)
            expect([indices.filter { c.correct[$0] }.count, c.ids.count], c.expected, "score")
        }
        for c in cases.orders {
            expect(ReaderPracticeRules.canOrder(c.text), c.eligible, "order eligibility")
            expect(ReaderPracticeRules.order(c.text, response: c.result) != nil, c.valid, "order response")
        }
        for c in cases.parts { expect(ReaderPracticeRules.validOrder(c.text, pieces: c.pieces), c.valid, "parts") }
        for c in cases.turn { expect(ReaderPracticeRules.commits(progress: c.progress, cancelled: c.cancelled), c.commit, "turn") }
        for c in cases.seam { expect(ReaderPracticeRules.joinedWidth(c.widths[0], c.widths[1], overlap: c.overlap), c.expected, "seam") }
        let practice = try load("sentence_practice.json", as: SentencePracticeFixture.self)
        for testCase in practice.cases {
            let made = SentencePractice.make(source: testCase.source, answer: testCase.answer)
            let expected = testCase.expected.map { SentencePractice(answer: $0.answer, prompt: $0.prompt) }
            expect(made, expected, testCase.name)
        }
        print("checked \(practice.cases.count) sentence-practice cases")

        let prune = try load("backup_prune.json", as: BackupPruneFixture.self)
        let pruneNow = date(prune.nowMs)
        for testCase in prune.cases {
            let plan = LibraryBackupPruner.plan(
                testCase.backups,
                limits: LibraryBackupPruner.Limits(
                    retentionDays: testCase.retentionDays,
                    maximumBackupCount: testCase.maximumBackupCount,
                    maximumTotalBytes: testCase.maximumTotalBytes
                ),
                now: pruneNow,
                createdAt: { date($0.createdAtMs) },
                size: \.sizeBytes
            )
            expect(plan.removed.map(\.name), testCase.removed, testCase.name + ": removed")
            expect(plan.remaining.map(\.name), testCase.remaining, testCase.name + ": remaining")
            expect(plan.isOverLimit, testCase.isOverLimit, testCase.name + ": over limit")
        }
        print("checked \(prune.cases.count) backup-prune cases")

        try checkReadingCompanion()
        try checkAIActions()
        try checkChapterEstimate()
        try checkLookupHint()
        try checkCompanionDot()
        try checkWordEligibility()
        try checkWordStatus()
        try checkWordEncounter()

        guard failures == 0 else {
            print("FAIL: \(failures) parity mismatch(es)")
            exit(1)
        }
        print("PASS: Swift rules match shared/parity fixtures")
    }
}

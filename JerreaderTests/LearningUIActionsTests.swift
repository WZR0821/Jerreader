import SwiftData
import XCTest
@testable import Jerreader

// 2.10.0 (R3 batch 3, iOS 界面): what the learning screens do to the data: accepting and ignoring what 整理 found,
// answering a quiz question into the review, the quiz scope in a prepared set, the demo data, and the plain-text
// call with the mock. Needs SwiftData, so it runs on a simulator (not run in the r3ui copy).

@MainActor
final class LearningUIActionsTests: XCTestCase {
    private var held: [ModelContainer] = []

    private func makeContext() throws -> ModelContext {
        let schema = Schema(versionedSchema: JerreaderSchemaV6.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        held.append(container)
        return container.mainContext
    }

    private func suggested(_ canonical: String, kind: String = "word", in context: ModelContext, sentence: String = "猫が好きだ。") -> LearningItemRecord {
        let key = LearningItemRules.itemKey(kind: kind, language: "ja", canonical: canonical)
        let item = LearningItemRecord(itemKey: key, kind: kind, language: "ja", canonical: canonical)
        item.surface = canonical
        item.meaning = "意思"
        item.reading = "よみ"
        context.insert(item)
        let sentenceKey = ReadSentenceRules.key(bookID: nil, pageIndex: nil, text: sentence)
        context.insert(ReadSentenceRecord(
            sentenceKey: sentenceKey, bookID: nil, bookTitle: nil, sourceText: sentence, translatedText: "我喜欢猫。",
            sourceLanguage: "ja", targetLanguage: "zh-Hans", providerIdentifier: "mock"
        ))
        context.insert(LearningItemSourceRecord(itemKey: key, sentenceKey: sentenceKey, fragment: canonical))
        try? context.save()
        return item
    }

    func testStaleFormalAndDirectCardsCannotAdvanceTwice() throws {
        let context = try makeContext()
        let item = suggested("猫", in: context)
        XCTAssertTrue(LearningItemActions(context: context).accept(item))
        let key = try XCTUnwrap(item.lookupKey)
        let word = try XCTUnwrap(WordLookupStore.find(key: key, in: context))
        let entry = LearningStore.SessionEntry(kind: .word, id: word.id)
        let card = try XCTUnwrap(ReviewCardContext.load(entry, scopeBookID: nil, in: context))
        let stale = try XCTUnwrap(ReviewCardContext.load(entry, scopeBookID: nil, in: context))
        XCTAssertTrue(try card.applyIfCurrent(.known, in: context))
        let first = word.reviewData
        XCTAssertFalse(try stale.applyIfCurrent(.unknown, in: context))
        XCTAssertEqual(first, word.reviewData)
        XCTAssertEqual(LearningStore.state(of: word).answers.count, 1)
        let stamp = Date()
        let row = FSRSStateRecord(itemKind: "direct", itemKey: "old", at: stamp)
        row.dueAt = stamp
        context.insert(row)
        try context.save()
        XCTAssertTrue(try LearningStore.advanceDirectIfDue("old", grade: .known, at: stamp, in: context))
        try context.save()
        let due = row.dueAt
        XCTAssertFalse(try LearningStore.advanceDirectIfDue("old", grade: .unknown, at: stamp, in: context))
        XCTAssertEqual(row.reps, 1)
        XCTAssertEqual(row.dueAt, due)
        context.delete(row)
        try context.save()
        XCTAssertFalse(try LearningStore.advanceDirectIfDue("old", grade: .unknown, at: stamp, in: context))
    }

    func testAcceptingAWordMakesItsRecordAndFillsBackTheKey() throws {
        let context = try makeContext()
        let item = suggested("猫", in: context)
        XCTAssertTrue(LearningItemActions(context: context).accept(item))
        XCTAssertEqual(item.status, "accepted")
        let key = try XCTUnwrap(item.lookupKey)
        let word = try XCTUnwrap(WordLookupStore.find(key: key, in: context))
        XCTAssertTrue(word.isFavorite)
        XCTAssertEqual(word.lookupCount, 0, "accepting is not a lookup")
        XCTAssertEqual(word.sentenceContext, "猫が好きだ。")
    }

    func testAcceptingAGrammarPointOnlyChangesStatusAndDismissedIsNotAcceptedAgain() throws {
        let context = try makeContext()
        let point = suggested("〜ながら", kind: "grammar", in: context)
        let other = suggested("犬", in: context, sentence: "犬が走る。")
        let actions = LearningItemActions(context: context)
        actions.accept(point)
        actions.dismiss(other)
        XCTAssertEqual(point.status, "accepted")
        XCTAssertNil(point.lookupKey)
        XCTAssertEqual(other.status, "dismissed")
        let left = try context.fetch(FetchDescriptor<LearningItemRecord>(predicate: #Predicate { $0.status == "suggested" }))
        XCTAssertTrue(left.isEmpty)
    }

    func testAnsweringRecordsTheHintWithoutChangingTheSchedule() throws {
        let context = try makeContext()
        let item = suggested("猫", in: context)
        LearningItemActions(context: context).accept(item)
        let question = QuizQuestionRecord(setId: UUID())
        question.itemKey = item.itemKey
        question.type = QuizTypes.wordMeaning
        question.payloadJson = "{\"type\":\"word_meaning\",\"prompt\":\"p\",\"options\":[\"a\",\"b\",\"c\",\"d\"],\"answer\":1}"
        context.insert(question)
        let grade = QuizAnswering(context: context).record(question: question, correct: true, usedHint: true, chosen: [1])
        XCTAssertEqual(grade, "fuzzy")
        XCTAssertEqual(question.status, "answered")
        let answers = try context.fetch(FetchDescriptor<QuizAnswerRecord>())
        XCTAssertEqual(answers.count, 1)
        XCTAssertTrue(answers[0].usedHint)
        XCTAssertNil(FSRSRows.row(kind: FSRSRows.word, key: try XCTUnwrap(item.lookupKey), in: context))
    }

    func testFeedbackPersistsUntilNextAndManualNotesWin() throws {
        let context = try makeContext()
        let group = QuizSetRecord()
        group.status = "doing"
        context.insert(group)
        let q = QuizQuestionRecord(setId: group.id)
        context.insert(q)
        context.insert(QuizQuestionRecord(setId: group.id))
        let quiz = QuizAnswering(context: context)
        quiz.record(question: q, correct: false, usedHint: true, chosen: [2])
        quiz.record(question: q, correct: true, usedHint: false, chosen: [0])
        let answer = try XCTUnwrap(quiz.feedback(for: group))
        XCTAssertFalse(answer.correct)
        XCTAssertEqual(answer.selectedIndices, [2])
        XCTAssertEqual(try quiz.snapshot(group).pending.count, 1)
        XCTAssertTrue(quiz.storeExplanation(for: q, text: "讲解", note: true))
        answer.explanationNote = "我的 #标签"
        try context.save()
        XCTAssertTrue(quiz.storeExplanation(for: q, text: "新讲解", note: true))
        XCTAssertEqual(answer.explanationNote, "我的 #标签")
        XCTAssertEqual(answer.explanationText, "新讲解")
        try quiz.acknowledge(group)
        XCTAssertNil(try quiz.feedback(for: group))
        XCTAssertEqual(try quiz.snapshot(group).results.count, 1)
    }

    func testRepeatedRemovalAndFailedCommitPreserveFeedbackAndNotes() throws {
        let context = try makeContext()
        let group = QuizSetRecord()
        group.status = "doing"
        group.questionCount = 2
        context.insert(group)
        let question = QuizQuestionRecord(setId: group.id)
        let other = QuizQuestionRecord(setId: group.id)
        other.position = 1
        context.insert(question)
        context.insert(other)
        let service = QuizAnswering(context: context)
        for choice in [1, 0] {
            service.record(question: question, correct: choice == 0, usedHint: false, chosen: [choice], waitForFeedback: true)
        }
        XCTAssertTrue(service.storeExplanation(for: question, text: "原笔记", note: true))
        let answer = try XCTUnwrap(service.feedback(for: group))
        XCTAssertEqual(answer.selectedIndices, [1])
        XCTAssertEqual(try service.snapshot(group).results.count, 1)
        let groupID = group.id
        func storedCount() throws -> Int {
            let check = ModelContext(context.container)
            let rows = try check.fetch(FetchDescriptor<QuizSetRecord>(predicate: #Predicate { $0.id == groupID }))
            return try XCTUnwrap(rows.first).questionCount
        }
        XCTAssertEqual(group.questionCount, 2)
        XCTAssertEqual(try storedCount(), 2)
        var failing = service
        failing.commitRemoval = { _ in throw CocoaError(.fileWriteOutOfSpace) }
        XCTAssertFalse(failing.removeQuestion(question))
        XCTAssertFalse(context.hasChanges)
        XCTAssertEqual(try storedCount(), 2)
        XCTAssertEqual(group.questionCount, 2)
        XCTAssertEqual(group.status, "doing")
        XCTAssertEqual(question.status, "answered")
        XCTAssertEqual(try service.feedback(for: group)?.id, answer.id)
        XCTAssertEqual(try service.snapshot(group).results.count, 1)
        XCTAssertTrue(service.removeQuestion(question))
        XCTAssertNil(try service.feedback(for: group))
        XCTAssertTrue(try service.snapshot(group).results.isEmpty)
        service.record(question: other, correct: true, usedHint: false, chosen: [0], waitForFeedback: true)
        XCTAssertTrue(service.removeQuestion(question))
        XCTAssertEqual(group.questionCount, 1)
        XCTAssertEqual(try service.feedback(for: group)?.questionId, other.id)
        XCTAssertEqual(answer.explanationNote, "原笔记")
        XCTAssertFalse(failing.removeQuestion(other))
        XCTAssertFalse(context.hasChanges)
        XCTAssertEqual(try storedCount(), 1)
        XCTAssertEqual(group.questionCount, 1)
        XCTAssertEqual(group.status, "doing")
        XCTAssertNil(group.finishedAt)
        XCTAssertEqual(other.status, "answered")
        XCTAssertEqual(try service.feedback(for: group)?.questionId, other.id)
        XCTAssertTrue(service.removeQuestion(other))
        XCTAssertEqual(group.status, "done")
        XCTAssertEqual(try storedCount(), 0)
        XCTAssertEqual(group.questionCount, 0)
        XCTAssertNil(try service.feedback(for: group))
    }

    func testLastAnswerCanStillResumeBeforeViewingResults() throws {
        let context = try makeContext()
        let set = QuizSetRecord()
        set.status = "doing"
        context.insert(set)
        set.questionCount = 1
        let final = QuizQuestionRecord(setId: set.id)
        context.insert(final)
        let service = QuizAnswering(context: context)
        service.record(question: final, correct: false, usedHint: false, chosen: [1], waitForFeedback: true)
        XCTAssertEqual(QuizAnswering.openSet(in: context)?.id, set.id)
        XCTAssertTrue(QuizSetupView.isOpen(set))
        XCTAssertEqual(try service.feedback(for: set)?.selectedIndices, [1])
        try service.acknowledge(set)
        XCTAssertEqual(set.status, "done")
        XCTAssertFalse(QuizSetupView.isOpen(set))
        XCTAssertEqual(try service.snapshot(set).results.count, 1)
        XCTAssertNil(QuizAnswering.openSet(in: context))
    }

    func testRatingIDsSurviveThreeRestoresWithInterleavedLocalActivity() throws {
        let day = Date(timeIntervalSince1970: 1_800_000_000)
        let first = ReviewAnswer(at: day, known: true, eventID: UUID())
        let second = ReviewAnswer(at: day, known: false, eventID: UUID())
        let third = ReviewAnswer(at: day.addingTimeInterval(600), known: true, eventID: UUID())
        let backup = try JSONEncoder().encode(WordReviewState(answers: [first, second]))
        var local = try JSONEncoder().encode(WordReviewState(answers: [first], mark: "known"))
        for i in 0..<3 {
            local = try XCTUnwrap(LibraryBackupService.mergedReview(local, backup, [:]))
            if i == 0 {
                var state = WordReviewState.decode(local)
                state.answers.append(third)
                local = try JSONEncoder().encode(state)
            }
        }
        let state = WordReviewState.decode(local)
        XCTAssertEqual(state.answers, [first, second, third])
        XCTAssertEqual(state.mark, "known")
    }

    func testGrammarPracticeDoesNotScheduleASuggestion() throws {
        let context = try makeContext()
        let point = suggested("〜ながら", kind: "grammar", in: context)
        let question = QuizQuestionRecord(setId: UUID())
        question.itemKey = point.itemKey
        context.insert(question)
        QuizAnswering(context: context).record(question: question, correct: false, usedHint: false, chosen: [0])
        XCTAssertNil(FSRSRows.row(kind: "grammar", key: point.itemKey, in: context))
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<QuizAnswerRecord>()), 1)
    }

    func testAScopedQuizSetOnlyTakesItemsInTheScope() async throws {
        let context = try makeContext()
        for (canonical, level, kind) in [("猫", "N5", "word"), ("犬", "N2", "word"), ("〜ながら", "N4", "grammar")] {
            let item = suggested(canonical, kind: kind, in: context, sentence: "\(canonical)の文です。")
            item.level = level
            item.status = "accepted"
            item.meaning = "意思\(canonical)"
        }
        try context.save()
        let ai = MockLearningAI { _ in nil }
        let handler = QuizPrepareTaskHandler(context: context, ai: ai, random: QuizRandom(seed: 3))
        let scope = QuizScope(source: .all, kinds: ["word"], levels: ["N5"])
        let payload = QuizSetupOptions.payload(count: 3, scope: scope)
        let task = LearningTaskRecord(kind: "quiz_prepare", dedupeKey: "t", payloadJson: payload, auto: false)
        do { try await handler.handle(task); XCTFail("accepted suggestions are not cache entries") } catch {}
        XCTAssertTrue(ai.requests.isEmpty, "never substitute accepted items for cache")
        let stored = QuizPrepareTaskHandler.scopeJson(count: 3, scope: scope)
        var fields = TaskPayload.object(stored)
        XCTAssertEqual(fields.removeValue(forKey: "count") as? Int, 3)
        XCTAssertEqual(fields as NSDictionary, TaskPayload.object(scope.json.serialized()) as NSDictionary)
        let restored = try XCTUnwrap(QuizScope(payload: ["scope": TaskPayload.object(stored)]))
        XCTAssertEqual(restored.json.serialized(), scope.json.serialized())
    }

    func testDemoSeedsOnceAndClears() throws {
        let context = try makeContext()
        let defaults = UserDefaults(suiteName: "demo-\(UUID().uuidString)")!
        XCTAssertTrue(DemoLearningSeed.isOffered(in: context, aiConfigured: false, defaults: defaults))
        let seed = DemoLearningSeed(context: context, defaults: defaults)
        try seed.seed()
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<LearningItemRecord>()), DemoLearningData.items.count)
        XCTAssertNotNil(QuizAnswering.openSet(in: context))
        XCTAssertFalse(DemoLearningSeed.isOffered(in: context, aiConfigured: false, defaults: defaults))
        try seed.clear()
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<LearningItemRecord>()), 0)
        XCTAssertNil(QuizAnswering.openSet(in: context))
        XCTAssertFalse(DemoLearningSeed.isOffered(in: context, aiConfigured: false, defaults: defaults), "does not come back after clearing")
    }

    func testDemoAfterDueAndReopeningHasNoExportOrRealQueueImpact() throws {
        for sameName in [false, true] {
            let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            let suite = "demo-reopen-" + UUID().uuidString
            let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
            defer {
                defaults.removePersistentDomain(forName: suite)
                try? FileManager.default.removeItem(at: folder)
            }
            let schema = Schema(versionedSchema: JerreaderSchemaV6.self)
            let file = folder.appendingPathComponent("test.store")
            func open() throws -> ModelContainer {
                try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, url: file)])
            }
            let start = Date().addingTimeInterval(-1200)
            let expected = sameName ? 1 : 0
            let options = LibraryBackupOptions(scopes: [.learning])
            var key: String?
            try autoreleasepool {
                let container = try open()
                let context = container.mainContext
                if sameName {
                    let word = WordLookupRecord(explanation: WordExplanation(surfaceForm: "散歩", lemma: "散歩",
                        reading: "さんぽ", language: .japanese, partOfSpeech: nil, definitions: ["真实同名收藏"],
                        usageNote: nil, sentenceContext: nil), isFavorite: true)
                    context.insert(word)
                    key = word.lookupKey
                    try context.save()
                }
                let demo = DemoLearningSeed(context: context, defaults: defaults, now: { start })
                try demo.seed()
                let item = try XCTUnwrap(context.fetch(FetchDescriptor<LearningItemRecord>()).first { $0.canonical == "散歩" })
                XCTAssertTrue(LearningItemActions(context: context).accept(item))
                let sample = try XCTUnwrap(WordLookupStore.find(key: try XCTUnwrap(item.lookupKey), in: context))
                let group = try XCTUnwrap(QuizAnswering.openSet(in: context))
                let quiz = QuizAnswering(context: context, now: { start })
                let question = try XCTUnwrap(quiz.snapshot(group).pending.first)
                quiz.record(question: question, correct: false, usedHint: false, chosen: [1], waitForFeedback: true)
                XCTAssertEqual(try quiz.snapshot(group).results.first?.correct, false)
                // History created by older versions can have a rating on a demo word.
                try LearningStore.gradeWord(sample, .unknown, at: start, in: context)
                let schedule = try XCTUnwrap(FSRSRows.row(kind: FSRSRows.word, key: sample.lookupKey, in: context))
                XCTAssertGreaterThan(schedule.dueAt, start)
                XCTAssertLessThan(schedule.dueAt, Date())
                XCTAssertEqual(LearningStore.reviewSession(in: context).count, expected)
                XCTAssertEqual(LearningStore.todayCounts(in: context).reviewedToday, 0)
                let snapshot = try LibraryBackupService.snapshot(context: context, options: options).records
                XCTAssertEqual(snapshot.words.map(\.lookupKey), [key].compactMap { $0 })
                XCTAssertFalse(String(decoding: try JSONEncoder().encode(snapshot), as: UTF8.self).contains("demo|"))
                let raw = try LibraryBackupLearningFoundation.export(from: context)
                XCTAssertTrue(raw.quizSets?.isEmpty == true)
                XCTAssertTrue(raw.quizQuestions?.isEmpty == true)
                XCTAssertTrue(raw.quizAnswers?.isEmpty == true)
                XCTAssertTrue(raw.fsrsStates?.isEmpty == true)
                XCTAssertTrue(raw.isEmpty)
                // The archive omits an entirely empty learning foundation for older readers.
                XCTAssertNil(snapshot.quizSets)
                XCTAssertNil(snapshot.quizQuestions)
                XCTAssertNil(snapshot.quizAnswers)
                XCTAssertNil(snapshot.fsrsStates)
                try demo.clear()
                try demo.clear()
            }
            let reopened = try open()
            let context = reopened.mainContext
            XCTAssertFalse(DemoLearningSeed.hasDemo(in: context))
            XCTAssertFalse(DemoLearningSeed.isOffered(in: context, aiConfigured: false, defaults: defaults))
            XCTAssertEqual(try context.fetchCount(FetchDescriptor<LearningItemRecord>()), 0)
            XCTAssertEqual(try context.fetchCount(FetchDescriptor<LearningItemSourceRecord>()), 0)
            XCTAssertEqual(try context.fetchCount(FetchDescriptor<ReadSentenceRecord>()), 0)
            XCTAssertEqual(try context.fetchCount(FetchDescriptor<QuizSetRecord>()), 0)
            XCTAssertEqual(try context.fetchCount(FetchDescriptor<QuizQuestionRecord>()), 0)
            XCTAssertEqual(try context.fetchCount(FetchDescriptor<QuizAnswerRecord>()), 0)
            XCTAssertEqual(try context.fetchCount(FetchDescriptor<FSRSStateRecord>()), 0)
            XCTAssertEqual(try context.fetchCount(FetchDescriptor<WordLookupRecord>()), expected)
            XCTAssertEqual(LearningStore.reviewSession(in: context).count, expected)
            let records = try LibraryBackupService.snapshot(context: context, options: options).records
            XCTAssertEqual(records.words.map(\.lookupKey), [key].compactMap { $0 })
            XCTAssertFalse(String(decoding: try JSONEncoder().encode(records), as: UTF8.self).contains("demo|"))
        }
    }

    func testDemoFavoriteAndProgressAreSeparateFromSameRealWord() throws {
        let context = try makeContext()
        let seed = DemoLearningSeed(context: context, defaults: UserDefaults(suiteName: "demo-\(UUID())")!)
        try seed.seed()
        let sample = try XCTUnwrap(context.fetch(FetchDescriptor<LearningItemRecord>()).first { $0.canonical == "散歩" })
        let actions = LearningItemActions(context: context)
        XCTAssertTrue(actions.accept(sample))
        let demo = try XCTUnwrap(WordLookupStore.find(key: try XCTUnwrap(sample.lookupKey), in: context))
        let real = WordLookupRecord(explanation: demo.wordExplanation, isFavorite: true)
        context.insert(real)
        try context.save()
        XCTAssertNotEqual(real.lookupKey, demo.lookupKey)
        try LearningStore.gradeWord(demo, .unknown, in: context)
        try LearningStore.gradeWord(real, .known, in: context)
        let saved = real.reviewData
        try seed.clear()
        XCTAssertEqual(try context.fetch(FetchDescriptor<WordLookupRecord>()).map(\.lookupKey), [real.lookupKey])
        XCTAssertEqual(real.reviewData, saved)
        XCTAssertEqual(try context.fetch(FetchDescriptor<FSRSStateRecord>()).map(\.itemKey), [real.lookupKey])
    }

    func testDemoClearPreservesRealSourcesAndRecountsAfterRepeatedClear() throws {
        let context = try makeContext()
        let seed = DemoLearningSeed(context: context, defaults: UserDefaults(suiteName: "demo-\(UUID())")!)
        try seed.seed()
        let key = "demo|word|ja|散歩"
        let item = try XCTUnwrap(context.fetch(FetchDescriptor<LearningItemRecord>()).first { $0.itemKey == key })
        item.status = "accepted"
        item.sourceCount = 99
        context.insert(ReadSentenceRecord(sentenceKey: "real", bookID: UUID(), bookTitle: "书", sourceText: "今朝散歩した。",
            translatedText: "今早散步。", sourceLanguage: "ja", targetLanguage: "zh-Hans", providerIdentifier: "demo"))
        context.insert(LearningItemSourceRecord(itemKey: key, sentenceKey: "real", fragment: "散歩", senseNote: "书中原义"))
        try context.save()
        try seed.clear()
        try seed.clear()
        let kept = try context.fetch(FetchDescriptor<LearningItemRecord>())
        XCTAssertEqual(kept.map(\.itemKey), [key])
        XCTAssertEqual(kept.first?.sourceCount, 1)
        XCTAssertEqual(kept.first?.status, "accepted")
        XCTAssertEqual(try context.fetch(FetchDescriptor<LearningItemSourceRecord>()).map(\.senseNote), ["书中原义"])
        XCTAssertEqual(try context.fetch(FetchDescriptor<ReadSentenceRecord>()).map(\.sentenceKey), ["real"])
        XCTAssertFalse(DemoLearningSeed.hasDemo(in: context))
    }

    func testDemoClearKeepsEditsNotesReviewsAndOtherQuizzes() throws {
        let context = try makeContext()
        let seed = DemoLearningSeed(context: context, defaults: UserDefaults(suiteName: "demo-\(UUID())")!)
        try seed.seed()
        let items = try context.fetch(FetchDescriptor<LearningItemRecord>())
        func row(_ name: String) throws -> LearningItemRecord { try XCTUnwrap(items.first { $0.canonical == name }) }
        try row("散歩").meaning = "我的释义"
        try row("約束").status = "accepted"
        try row("手紙").lookupKey = "ja|手紙"
        try row("〜そうに見える").grammarNoteIdsJson = "[1]"
        context.insert(FSRSStateRecord(itemKind: "grammar", itemKey: try row("〜にもかかわらず").itemKey))
        let set = QuizSetRecord()
        let q = QuizQuestionRecord(setId: set.id)
        q.itemKey = try row("試合").itemKey
        q.sentenceKey = try XCTUnwrap(context.fetch(FetchDescriptor<ReadSentenceRecord>()).first { $0.pageIndex == 2 }).sentenceKey
        context.insert(set)
        context.insert(q)
        context.insert(QuizAnswerRecord(questionId: q.id, setId: set.id))
        let demo = try XCTUnwrap(context.fetch(FetchDescriptor<QuizQuestionRecord>()).first { $0.setId != set.id })
        context.insert(QuizAnswerRecord(questionId: demo.id, setId: demo.setId))
        try context.save()
        try seed.clear()
        let kept = try context.fetch(FetchDescriptor<LearningItemRecord>())
        XCTAssertEqual(Set(kept.map(\.canonical)), ["散歩", "約束", "手紙", "〜そうに見える", "〜にもかかわらず", "試合"])
        XCTAssertTrue(kept.allSatisfy { $0.sourceCount == 0 })
        XCTAssertEqual(try row("散歩").meaning, "我的释义")
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<FSRSStateRecord>()), 1)
        XCTAssertEqual(try context.fetch(FetchDescriptor<QuizQuestionRecord>()).map(\.id), [q.id])
        XCTAssertEqual(try context.fetch(FetchDescriptor<QuizAnswerRecord>()).map(\.setId), [set.id])
        XCTAssertEqual(try context.fetch(FetchDescriptor<ReadSentenceRecord>()).first?.sentenceKey, q.sentenceKey)
        XCTAssertFalse(DemoLearningSeed.hasDemo(in: context))
    }

    func testDemoRestoredKeysAndEditedSources() throws {
        let context = try makeContext()
        let seed = DemoLearningSeed(context: context, defaults: UserDefaults(suiteName: "demo-\(UUID())")!)
        try seed.seed()
        let links = try context.fetch(FetchDescriptor<LearningItemSourceRecord>())
        let sentence = try XCTUnwrap(context.fetch(FetchDescriptor<ReadSentenceRecord>()).first { $0.pageIndex == 0 })
        let link = try XCTUnwrap(links.first { $0.sentenceKey == sentence.sentenceKey })
        // 2.10.0 restore derives the hash without the demo prefix.
        sentence.sentenceKey = ReadSentenceRules.key(bookID: nil, pageIndex: 0, text: sentence.sourceText)
        link.sentenceKey = sentence.sentenceKey
        link.pairKey = link.itemKey + "|" + link.sentenceKey
        let edited = try XCTUnwrap(links.first { $0.itemKey == "demo|word|ja|手紙" })
        edited.senseNote = "个人笔记"
        try context.save()
        try seed.clear()
        XCTAssertEqual(try context.fetch(FetchDescriptor<LearningItemSourceRecord>()).map(\.senseNote), ["个人笔记"])
        XCTAssertEqual(try context.fetch(FetchDescriptor<LearningItemRecord>()).map(\.canonical), ["手紙"])
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<ReadSentenceRecord>()), 1)
        XCTAssertFalse(DemoLearningSeed.hasDemo(in: context))
    }

    func testDemoWritesRollBackOnFailedSave() throws {
        let context = try makeContext()
        let defaults = UserDefaults(suiteName: "demo-\(UUID())")!
        let seed = DemoLearningSeed(context: context, defaults: defaults)
        var failing = seed
        failing.commit = { _ in throw CocoaError(.fileWriteOutOfSpace) }
        XCTAssertThrowsError(try failing.seed())
        XCTAssertFalse(defaults.bool(forKey: DemoLearningData.flagKey))
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<LearningItemRecord>()), 0)
        try seed.seed()
        XCTAssertThrowsError(try failing.clear())
        XCTAssertFalse(context.hasChanges)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<LearningItemRecord>()), 8)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<LearningItemSourceRecord>()), 8)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<ReadSentenceRecord>()), 6)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<QuizQuestionRecord>()), 3)
        try seed.clear()
        XCTAssertFalse(DemoLearningSeed.hasDemo(in: context))
    }

    func testDemoNeverOverwritesOrClearsAnExistingSameKey() throws {
        let context = try makeContext()
        let old = suggested("散歩", in: context)
        let seed = DemoLearningSeed(context: context, defaults: UserDefaults(suiteName: "demo-\(UUID())")!)
        try seed.seed()
        try seed.clear()
        XCTAssertEqual(try context.fetch(FetchDescriptor<LearningItemRecord>()).map(\.id), [old.id])
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<LearningItemSourceRecord>()), 1)
        XCTAssertEqual(old.meaning, "意思")
    }

    func testTheMockTextPortRecordsTheRequest() async {
        let port = MockLearningText(answer: "意思")
        let text = await port.run(feature: .quizExplain, system: "s", user: "u", maxOutputTokens: 100, auto: false)
        XCTAssertEqual(text, "意思")
        XCTAssertEqual(port.requests.count, 1)
        XCTAssertEqual(port.requests[0].feature, .quizExplain)
    }

    func testLearningSettingsRoundTripThroughTheirKeys() {
        let defaults = UserDefaults(suiteName: "settings-\(UUID().uuidString)")!
        var value = LearningSettings()
        value.proactivity = .active
        value.dailyTokenCap = 500_000
        value.reminderEnabled = true
        value.write(to: defaults)
        XCTAssertEqual(LearningSettings(defaults: defaults), value)
    }

    // MARK: 本句义 (R3 第一组补齐)

    private func follower(
        _ port: MockLearningText, proactivity: LearningProactivity = .normal, configured: Bool = true, cap: Int = 200_000, used: Int = 0
    ) -> WordSenseFollower {
        var settings = LearningSettings()
        settings.proactivity = proactivity
        settings.sentencesConsent = true
        settings.dailyTokenCap = cap
        return WordSenseFollower(port: port, settings: { settings }, aiConfigured: { configured }, tokensToday: { used })
    }

    func testRevocationDoesNotReviveDelayedSenseOrAutoQuiz() async throws {
        let suite = "Permission-" + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set(true, forKey: "learning.autoQuiz")
        let port = MockLearningText()
        let follower = WordSenseFollower(port: port, settings: { LearningSettings(defaults: defaults) },
            aiConfigured: { true }, tokensToday: { 0 }, revision: { defaults.integer(forKey: LearningSettings.revisionKey) })
        var settings = LearningSettings(defaults: defaults)
        XCTAssertFalse(settings.autoQuiz)
        let denied = await follower.follow(word: "猫", sentence: "猫がいる。")
        XCTAssertNil(denied)
        settings.sentencesConsent = true
        settings.autoQuiz = true
        settings.write(to: defaults)
        let token = try XCTUnwrap(follower.permission)
        settings.sentencesConsent = false
        settings.write(to: defaults)
        XCTAssertNil(follower.permission)
        var restored = LearningSettings(defaults: defaults)
        restored.sentencesConsent = true
        restored.write(to: defaults)
        XCTAssertFalse(LearningSettings(defaults: defaults).autoQuiz)
        let stale = await follower.follow(word: "猫", sentence: "猫がいる。", expected: token)
        XCTAssertNil(stale)
        XCTAssertTrue(port.requests.isEmpty)
        let fresh = await follower.follow(word: "猫", sentence: "猫がいる。")
        XCTAssertNotNil(fresh)
        XCTAssertEqual(port.requests.count, 1)
    }

    func testTheSenseFollowerAsksOnceAsAnExplainCallAndCleansTheAnswer() async {
        let port = MockLearningText(answer: " 「尽管」\n第二行")
        let sense = await follower(port).follow(word: "にもかかわらず", sentence: "雨が降っているにもかかわらず、試合は続いた。")
        XCTAssertEqual(sense, "尽管")
        XCTAssertEqual(port.requests.count, 1)
        XCTAssertEqual(port.requests[0].feature, .explain, "the usage goes to the existing 讲解 feature")
        XCTAssertEqual(port.requests[0].system, SenseFollowRules.system)
        XCTAssertEqual(port.requests[0].user, SenseFollowRules.user(word: "にもかかわらず", sentence: "雨が降っているにもかかわらず、試合は続いた。"))
    }

    func testTheSenseFollowerSendsNothingInQuietPastTheCapOrWithoutAI() async {
        for (label, subject, port) in [
            ("安静", { (p: MockLearningText) in self.follower(p, proactivity: .quiet) }, MockLearningText()),
            ("到上限", { (p: MockLearningText) in self.follower(p, cap: 1000, used: 1000) }, MockLearningText()),
            ("没配置 AI", { (p: MockLearningText) in self.follower(p, configured: false) }, MockLearningText()),
        ] as [(String, (MockLearningText) -> WordSenseFollower, MockLearningText)] {
            let sense = await subject(port).follow(word: "猫", sentence: "猫が好きだ。")
            XCTAssertNil(sense, label)
            XCTAssertEqual(port.requests.count, 0, "\(label): no request")
        }
    }

    func testAFailedOrEmptyAnswerShowsNothing() async {
        let failed = MockLearningText(answer: nil)
        let none = await follower(failed).follow(word: "猫", sentence: "猫が好きだ。")
        XCTAssertNil(none)
        XCTAssertEqual(failed.requests.count, 1)
        let empty = MockLearningText(answer: "  \n ")
        let blank = await follower(empty).follow(word: "猫", sentence: "猫が好きだ。")
        XCTAssertNil(blank)
    }

    // MARK: The word window's card (R3 第一组补齐)

    private func makeReader(follower: WordSenseFollower?, in context: ModelContext) throws -> EPUBReaderViewModel {
        let book = BookRecord(title: "Test Book", author: "A", language: "ja", localFileName: "unused.epub", fileFingerprint: UUID().uuidString)
        context.insert(book)
        try context.save()
        let suite = "WordWindowSense.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defaults.removePersistentDomain(forName: suite)
        let model = EPUBReaderViewModel(
            book: book, modelContext: context, lexicalLookupService: MockLexicalLookupService(),
            translationSettings: TranslationSettingsStore(defaults: defaults, credentialStore: WordWindowCredentialStore())
        )
        model.senseFollowerOverride = follower
        model.senseFollowDelay = .milliseconds(30)
        return model
    }

    private func waitUntil(_ label: String, timeout: TimeInterval = 5, _ condition: () -> Bool) async {
        let end = Date().addingTimeInterval(timeout)
        while !condition(), Date() < end { try? await Task.sleep(for: .milliseconds(20)) }
        XCTAssertTrue(condition(), label)
    }

    private func tap(_ model: EPUBReaderViewModel, word: String, in sentence: String) {
        model.requestWordLookup(for: ReaderSelectionPayload(text: word, contextText: sentence, locatorJSON: nil, frame: nil))
    }

    func testTheWordWindowShowsTheSenseAfterTheAnswerAndAsksOnce() async throws {
        let context = try makeContext()
        let port = MockLearningText(answer: "喜欢的东西")
        let model = try makeReader(follower: follower(port), in: context)
        tap(model, word: "猫", in: "猫が好きだ。")
        await waitUntil("the card shows the sense") { model.wordWindow?.senseLine == "喜欢的东西" }
        XCTAssertEqual(port.requests.count, 1)
        XCTAssertEqual(port.requests[0].feature, .explain)
        // The same word in the same sentence is not asked twice.
        tap(model, word: "猫", in: "猫が好きだ。")
        await waitUntil("the sense is back") { model.wordWindow?.senseLine == "喜欢的东西" }
        XCTAssertEqual(port.requests.count, 1, "the second tap comes from the window's memory")
    }

    func testTheWordWindowAsksNothingInQuietAndShowsNoSense() async throws {
        let context = try makeContext()
        let port = MockLearningText()
        let model = try makeReader(follower: follower(port, proactivity: .quiet), in: context)
        tap(model, word: "猫", in: "猫が好きだ。")
        await waitUntil("the card has its answer") { model.wordWindow?.content != nil }
        try? await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(port.requests.count, 0)
        XCTAssertNil(model.wordWindow?.senseLine)
    }

    func testTheWordWindowSaysWhereAWordBeingLearnedWasMetLastAndMarksAHomograph() async throws {
        let context = try makeContext()
        let model = try makeReader(follower: follower(MockLearningText(answer: nil)), in: context)
        tap(model, word: "猫", in: "猫が好きだ。")
        await waitUntil("the first lookup is counted") { model.wordWindow?.content != nil && (try? context.fetchCount(FetchDescriptor<WordLookupRecord>())) == 1 }
        await waitUntil("the lookup's record is there") { model.wordWindow?.isInVocabulary == false }
        XCTAssertNil(model.wordWindow?.previousLine, "a word met for the first time has no 上次")
        model.addWordWindowToVocabulary()
        let word = try XCTUnwrap(context.fetch(FetchDescriptor<WordLookupRecord>()).first)
        XCTAssertTrue(word.isFavorite)
        let item = LearningItemRecord(
            itemKey: LearningItemRules.itemKey(kind: "word", language: "ja", canonical: "猫"), kind: "word", language: "ja", canonical: "猫"
        )
        item.lookupKey = word.lookupKey
        item.isHomograph = true
        context.insert(item)
        try context.save()
        tap(model, word: "猫", in: "猫は魚を食べる。")
        await waitUntil("上次 shows the first sentence") { model.wordWindow?.previousLine?.contains("猫が好きだ。") == true }
        XCTAssertTrue(model.wordWindow?.previousLine?.hasPrefix("上次：") == true)
        XCTAssertEqual(model.wordWindow?.isHomograph, true)
    }
}

@MainActor
private final class WordWindowCredentialStore: TranslationCredentialStoring {
    private var secrets: [String: String] = [:]
    func readSecret(account: String) throws -> String? { secrets[account] }
    func saveSecret(_ secret: String?, account: String) throws { secrets[account] = secret }
}

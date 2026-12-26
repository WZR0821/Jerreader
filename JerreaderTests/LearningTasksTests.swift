import CryptoKit
import SwiftData
import XCTest
@testable import Jerreader

// 2.10.0 (R3 batch 2): the three background tasks on the queue (整理, 备题, 分级)
// with a mock model, the FSRS review and the migration of old records, the
// read-sentence backfill and cap, the translation cache cap, the 主动度 calls
// and the bundled JLPT list. The pure rules (prompts, validators, planner,
// limits, reminder times) are in the host suite `learning-tasks`; these need
// SwiftData and the app's services, so they run on a simulator (not run in the
// r3a copy: merged first, run by the host).

private struct StubLexicon: LearningLexicon {
    var confirmed = true
    var level: String? = "N5"
    func wordInfo(language: String, canonical: String) async -> WordDictionaryInfo {
        WordDictionaryInfo(confirmed: confirmed, level: level)
    }
}

@MainActor
final class LearningTasksTests: XCTestCase {
    func testReminderWaitsForTheTabHostAndIsConsumedOnce() {
        let route = ReviewReminderRoute()
        route.open(identifier: "unrelated")
        XCTAssertFalse(route.consume())
        route.open(identifier: ReviewReminderScheduler.testIdentifier)
        XCTAssertTrue(route.pending)
        XCTAssertTrue(route.consume())
        XCTAssertFalse(route.consume())
        route.open(identifier: ReviewReminderScheduler.identifierPrefix + ".2")
        XCTAssertTrue(route.consume())
    }

    private var held: [ModelContainer] = []

    private func makeContext() throws -> ModelContext {
        let schema = Schema(versionedSchema: JerreaderSchemaV6.self)
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        held.append(container)
        return container.mainContext
    }

    private func settings(proactivity: LearningProactivity = .normal, consent: Bool = true) -> LearningSettings {
        var value = LearningSettings()
        value.proactivity = proactivity
        value.sentencesConsent = consent
        return value
    }

    private func queue(_ context: ModelContext) -> LearningTaskQueue {
        LearningTaskQueue(context: context, settings: { LearningSettings() }, onWiFi: { true })
    }

    private func read(_ text: String, _ translation: String = "译文", language: String = "ja", book: UUID? = nil, in context: ModelContext, at date: Date = Date(timeIntervalSince1970: 1_700_000_000)) {
        ReadSentenceStore.record(
            ReadSentenceInput(
                bookID: book, bookTitle: book == nil ? nil : "书", sourceText: text, translatedText: translation,
                sourceLanguage: language, targetLanguage: "zh-Hans", providerIdentifier: "mock", date: date
            ),
            in: context
        )
    }

    private func count<T: PersistentModel>(_ type: T.Type, in context: ModelContext) -> Int {
        (try? context.fetchCount(FetchDescriptor<T>())) ?? 0
    }

    // MARK: 整理

    func testOrganizeKeepsWhatIsInTheSentenceAndMarksTheSentencesDone() async throws {
        let context = try makeContext()
        read("彼は走っている。", in: context, at: Date(timeIntervalSince1970: 1_700_000_000))
        read("静かな部屋で本を読んだ。", in: context, at: Date(timeIntervalSince1970: 1_700_000_100))
        let ai = MockLearningAI { _ in
            #"{"x":[{"s":0,"k":"w","f":"走って","c":"走る","r":"はしる","m":"跑"},{"s":1,"k":"g","f":"で","c":"〜で","m":"场所"},{"s":1,"k":"w","f":"図書館","c":"図書館","m":"x"}]}"#
        }
        var graded = 0
        let handler = OrganizeTaskHandler(
            context: context, ai: ai, settings: { self.settings(proactivity: .active) }, lexicon: StubLexicon(level: "N5"),
            needsGrading: { _ in graded += 1 }
        )
        let q = queue(context)
        let task = try XCTUnwrap(q.enqueue(kind: .organize, dedupeKey: "organize|manual", auto: false))
        let outcome = await q.runNext { try await handler.handle($0) }
        XCTAssertEqual(outcome, .ran(kind: "organize", state: .succeeded))
        XCTAssertEqual(task.state, "succeeded")
        XCTAssertEqual(ai.requests.count, 1)
        XCTAssertEqual(ai.requests.first?.system, OrganizePrompt.system)
        let items = try context.fetch(FetchDescriptor<LearningItemRecord>(sortBy: [SortDescriptor(\.itemKey)]))
        XCTAssertEqual(items.map(\.itemKey), ["grammar|ja|〜で", "word|ja|走る"])
        let word = try XCTUnwrap(items.first { $0.kind == "word" })
        XCTAssertEqual(word.level, "N5")
        XCTAssertEqual(word.levelSource, "list")
        XCTAssertTrue(word.dictConfirmed)
        XCTAssertEqual(word.status, "accepted", "积极 adds at once")
        XCTAssertEqual(word.sourceCount, 1)
        XCTAssertEqual(count(LearningItemSourceRecord.self, in: context), 2)
        let sentences = try context.fetch(FetchDescriptor<ReadSentenceRecord>())
        XCTAssertTrue(sentences.allSatisfy { $0.organizedAt != nil })
        XCTAssertEqual(graded, 0, "manual organization does not authorize extra grading calls")
    }

    func testOrganizeNeedsConsentAndStopsAtTheCapWithoutRetry() async throws {
        let context = try makeContext()
        read("彼は走っている。", in: context)
        let ai = MockLearningAI { _ in #"{"x":[]}"# }
        let noConsent = OrganizeTaskHandler(context: context, ai: ai, settings: { self.settings(consent: false) }, lexicon: StubLexicon())
        let q = queue(context)
        let task = try XCTUnwrap(q.enqueue(kind: .organize, dedupeKey: "a", auto: true))
        _ = await q.runNext { try await noConsent.handle($0) }
        XCTAssertEqual(task.state, "failed")
        XCTAssertEqual(task.attempts, 1, "no consent is not tried again")
        XCTAssertEqual(task.lastError, "noConsent")
        XCTAssertTrue(ai.requests.isEmpty)

        ai.stopped = .dailyLimit
        let capped = OrganizeTaskHandler(context: context, ai: ai, settings: { self.settings() }, lexicon: StubLexicon())
        let second = try XCTUnwrap(q.enqueue(kind: .organize, dedupeKey: "b", auto: true))
        _ = await q.runNext { try await capped.handle($0) }
        XCTAssertEqual(second.state, "failed")
        XCTAssertEqual(second.lastError, "dailyLimit")
        XCTAssertEqual(second.attempts, 1)
        XCTAssertTrue(ai.requests.isEmpty, "nothing is sent at the cap")
    }

    func testOrganizeNeverSubstitutesUnconfirmedRows() async throws {
        let context = try makeContext()
        read("雨がやんだ。", in: context)
        read("送らない行。", in: context)
        let rows = try context.fetch(FetchDescriptor<ReadSentenceRecord>())
        let selected = try XCTUnwrap(rows.first { $0.sourceText == "雨がやんだ。" })
        let ai = MockLearningAI { _ in nil }
        let handler = OrganizeTaskHandler(context: context, ai: ai, settings: { self.settings(consent: false) }, lexicon: StubLexicon())
        let q = queue(context)
        let payload = JerreaderJSONValue.object(["confirmed": .array([.string(selected.sentenceKey)])]).serialized()
        _ = q.enqueue(kind: .organize, dedupeKey: "selected", payloadJson: payload, auto: false)
        _ = await q.runNext { try await handler.handle($0) }
        XCTAssertEqual(ai.requests.count, 1)
        XCTAssertTrue(ai.requests.first?.user.contains("雨がやんだ。") == true)
        XCTAssertFalse(ai.requests.first?.user.contains("送らない行") == true)
        context.delete(selected)
        try context.save()
        let stale = try XCTUnwrap(q.enqueue(kind: .organize, dedupeKey: "stale", payloadJson: payload, auto: false))
        _ = await q.runNext { try await handler.handle($0) }
        XCTAssertEqual(stale.lastError, "materialsChanged")
        XCTAssertEqual(ai.requests.count, 1)
    }

    func testOrganizeStopsAfterFailureAndKeepsTheSentences() async throws {
        let context = try makeContext()
        read("彼は走っている。", in: context)
        let ai = MockLearningAI { _ in nil }
        let handler = OrganizeTaskHandler(context: context, ai: ai, settings: { self.settings() }, lexicon: StubLexicon())
        let q = queue(context)
        let task = try XCTUnwrap(q.enqueue(kind: .organize, dedupeKey: "a", auto: false))
        _ = await q.runNext { try await handler.handle($0) }
        XCTAssertEqual(task.state, "failed")
        let idle = await q.runNext { try await handler.handle($0) }
        XCTAssertEqual(idle, .nothingQueued)
        XCTAssertEqual(ai.requests.count, 1)
        XCTAssertEqual(task.state, "failed")
        XCTAssertEqual(task.lastError, "degraded:requestFailed")
        let sentence = try XCTUnwrap(context.fetch(FetchDescriptor<ReadSentenceRecord>()).first)
        XCTAssertNil(sentence.organizedAt, "a failed run leaves the sentence for the next one")
    }

    func testUnknownBatchIsNotReplayedByANewAutomaticTask() async throws {
        let context = try makeContext()
        read("彼は走っている。", in: context)
        let ai = MockLearningAI { _ in nil }
        let handler = OrganizeTaskHandler(context: context, ai: ai, settings: { self.settings() }, lexicon: StubLexicon())
        let q = queue(context)
        for day in ["a", "b"] {
            let task = try XCTUnwrap(q.enqueue(kind: .organize, dedupeKey: day, auto: true))
            _ = await q.runNext { try await handler.handle($0) }
            XCTAssertEqual(task.state, "failed")
            if day == "b" { XCTAssertEqual(task.lastError, "alreadyAttempted") }
        }
        XCTAssertEqual(ai.requests.count, 1)
    }

    func testOrganizeSkipsLongAndLetterlessSentencesWithoutSendingThem() async throws {
        let context = try makeContext()
        read("12345 ！！", in: context)
        read(String(repeating: "あ", count: 401), in: context)
        let ai = MockLearningAI { _ in #"{"x":[]}"# }
        let handler = OrganizeTaskHandler(context: context, ai: ai, settings: { self.settings() }, lexicon: StubLexicon())
        let q = queue(context)
        _ = q.enqueue(kind: .organize, dedupeKey: "a", auto: false)
        _ = await q.runNext { try await handler.handle($0) }
        XCTAssertTrue(ai.requests.isEmpty)
        XCTAssertTrue(try context.fetch(FetchDescriptor<ReadSentenceRecord>()).allSatisfy { $0.organizedAt != nil })
    }

    // MARK: 分级

    func testGradingAsksOnceAndKeepsWhatTheReaderSet() async throws {
        let context = try makeContext()
        for canonical in ["〜うちに", "〜ながら"] {
            let item = LearningItemRecord(itemKey: "grammar|ja|\(canonical)", kind: "grammar", language: "ja", canonical: canonical)
            context.insert(item)
        }
        context.insert(GrammarLevelCacheRecord(grammarKey: "ja|〜ながら", level: "N4", source: "user"))
        try context.save()
        let ai = MockLearningAI { _ in #"{"x":[{"i":0,"l":"N3"}]}"# }
        let handler = GradingTaskHandler(context: context, ai: ai)
        let q = queue(context)
        _ = q.enqueue(kind: .grade, dedupeKey: "grade", auto: true)
        _ = await q.runNext { try await handler.handle($0) }
        XCTAssertEqual(ai.requests.count, 1)
        XCTAssertTrue(ai.requests[0].user == "0\t〜うちに", "only the point without a cached level is asked")
        let items = try context.fetch(FetchDescriptor<LearningItemRecord>())
        XCTAssertEqual(items.first { $0.canonical == "〜うちに" }?.level, "N3")
        XCTAssertEqual(items.first { $0.canonical == "〜うちに" }?.levelSource, "ai")
        XCTAssertEqual(items.first { $0.canonical == "〜ながら" }?.level, "N4", "the reader's level comes from the cache, no request")
        XCTAssertEqual(items.first { $0.canonical == "〜ながら" }?.levelSource, "user")
        _ = q.enqueue(kind: .grade, dedupeKey: "grade", auto: true, requeueFinished: true)
        _ = await q.runNext { try await handler.handle($0) }
        XCTAssertEqual(ai.requests.count, 1, "each point is estimated once")
    }

    // MARK: 备题

    private func acceptedItem(_ canonical: String, fragment: String, sentence: String, meaning: String, in context: ModelContext) {
        read(sentence, in: context)
        let key = LearningItemRules.itemKey(kind: "word", language: "ja", canonical: canonical)
        let item = LearningItemRecord(itemKey: key, kind: "word", language: "ja", canonical: canonical)
        item.meaning = meaning
        item.reading = "よみ"
        item.status = "accepted"
        context.insert(item)
        context.insert(LearningItemSourceRecord(
            itemKey: key, sentenceKey: ReadSentenceRules.key(bookID: nil, pageIndex: nil, text: sentence), fragment: fragment, senseNote: meaning
        ))
        try? context.save()
    }

    func testQuizSelectionDueUndoAndRetryKeepTheOriginalSheet() async throws {
        let context = try makeContext()
        let now = Date()
        let service = QuizAnswering(context: context, now: { now })
        let set = QuizSetRecord()
        set.status = "doing"
        set.questionCount = 3
        context.insert(set)
        let rows = [
            #"{"type":"word_meaning","kind":"w","focus":"任せて","source":"ここは私に任せて。","translation":"明天回去。","options":["回去","飞","跑","睡"],"answer":0,"y":"回到原处。"}"#,
            #"{"type":"word_meaning","kind":"m","source":"雨が降った。","translation":"下雨了。","options":["下雨了。","晴天","台风","打雷"],"answer":0,"y":"过去式。"}"#,
            #"{"type":"cloze","kind":"c","source":"本を読んだ。","translation":"读过书。","options":["本","海","天","雲"],"answer":0,"y":"读书。"}"#
        ]
        for (i, payload) in rows.enumerated() {
            let q = QuizQuestionRecord(setId: set.id)
            q.position = i
            q.type = i == 2 ? "cloze" : "word_meaning"
            q.payloadJson = payload
            context.insert(q)
        }
        try context.save()
        for q in try service.snapshot(set).questions {
            _ = service.record(question: q, correct: q.position == 2, usedHint: q.position == 2, chosen: [q.position == 2 ? 0 : 2])
        }
        let candidates = try await QuizReviewCandidate.candidates(set, in: context)
        XCTAssertEqual(candidates.count, 3)
        XCTAssertEqual(candidates[0].preview, "收这个词：任せる")
        XCTAssertEqual(candidates[1].preview, "收这句：雨が降った。")
        XCTAssertNotNil(candidates[0].entry?.reading)
        XCTAssertNotNil(candidates[0].entry?.partOfSpeech)
        XCTAssertEqual(LearningStore.todayCounts(in: context).dueWords, 0)
        let undo = try service.addToReview([candidates[0]])
        XCTAssertEqual(LearningStore.todayCounts(in: context).dueWords, 1)
        XCTAssertEqual(LearningStore.todayCounts(in: context).dueSentences, 0)
        try undo.undo(in: context)
        XCTAssertNil(WordLookupStore.find(key: "ja|任せる", in: context))
        XCTAssertEqual(LearningStore.todayCounts(in: context).dueWords, 0)
        _ = try service.addToReview([candidates[1]])
        let sentence = try XCTUnwrap(context.fetch(FetchDescriptor<TranslationFavoriteRecord>()).first)
        try LearningStore.grade(sentence, .known, at: now, in: context)
        let before = LearningStore.state(of: sentence)
        let schedule = try XCTUnwrap(FSRSRows.row(kind: FSRSRows.sentence, key: sentence.favoriteKey, in: context))
        let due = schedule.dueAt, stability = schedule.stability
        let second = try service.addToReview([candidates[1]])
        XCTAssertEqual(schedule.stability, stability)
        XCTAssertEqual(LearningStore.state(of: sentence).answers, before.answers)
        XCTAssertEqual(LearningStore.todayCounts(in: context).dueSentences, 1)
        try second.undo(in: context)
        XCTAssertEqual(LearningStore.state(of: sentence), before)
        XCTAssertEqual(schedule.dueAt, due)
        let stale = try service.addToReview([candidates[1]])
        try LearningStore.grade(sentence, .known, at: now.addingTimeInterval(1), in: context)
        let graded = LearningStore.state(of: sentence), next = schedule.dueAt
        try stale.undo(in: context)
        XCTAssertEqual(LearningStore.state(of: sentence), graded)
        XCTAssertEqual(schedule.dueAt, next)
        let retry = try XCTUnwrap(service.retryWrong(set))
        XCTAssertEqual(try service.snapshot(retry).questions.count, 2)
        XCTAssertEqual(try service.snapshot(set).questions.map(\.payloadJson), rows)
        XCTAssertEqual(try service.snapshot(set).results.count, 3)
        XCTAssertEqual(try LearningUpgrade.link("quizRetry:" + retry.id.uuidString, in: context)?.value, set.id.uuidString)
    }

    func testUnstartedScreeningAndExplicitReportSurviveBackup() throws {
        let context = try makeContext()
        let repo = QuizAnswering(context: context)
        let set = QuizSetRecord()
        set.status = "ready"
        set.questionCount = 2
        context.insert(set)
        let invalid = QuizQuestionRecord(setId: set.id)
        invalid.type = "word_meaning"
        invalid.payloadJson = #"{"type":"word_meaning","sentence":"オレも遅刻w","options":["我也迟到了呢","我也迟到了w","甲","乙"],"answer":0}"#
        let valid = QuizQuestionRecord(setId: set.id)
        valid.position = 1
        valid.type = "word_meaning"
        valid.payloadJson = #"{"type":"word_meaning","sentence":"明日は帰る。","options":["明天回去","今天回去","他要睡了","没有回去"],"answer":0}"#
        context.insert(invalid)
        context.insert(valid)
        try context.save()
        set.status = "doing"
        try repo.recheckUnstarted(set)
        XCTAssertEqual(try repo.snapshot(set).questions.count, 2)
        set.status = "ready"
        try repo.recheckUnstarted(set)
        XCTAssertEqual(set.questionCount, 1)
        XCTAssertEqual(invalid.status, "removed")
        XCTAssertTrue(try QuizSources.blocked(in: context).isEmpty)
        XCTAssertTrue(repo.removeQuestion(valid))
        let restored = try makeContext()
        _ = try LibraryBackupLearningFoundation.merge(LibraryBackupLearningFoundation.export(from: context),
                                                      bookIDMap: [:], into: restored)
        try restored.save()
        XCTAssertEqual(try QuizSources.blocked(in: restored), [QuizTextGate.blockedKey("明日は帰る。")])
    }

    func testQuizPrepareUsesExactCacheRowsWithoutAcceptedItems() async throws {
        let context = try makeContext()
        let q = queue(context)
        let ai = MockLearningAI { request in
            if request.system == QuizAuthorPrompt.audit { return nil } // a failed audit keeps the checked set
            let rows = (0..<3).map { i in
                #"{"i":\#(i),"t":"m","f":"","a":"译文","d":["甲","乙","丙"],"y":"核对解释。"}"#
            }
            return #"{"x":[\#(rows.joined(separator: ","))]}"#
        }
        let handler = QuizPrepareTaskHandler(context: context, ai: ai, random: QuizRandom(seed: 7))
        let early = try XCTUnwrap(q.enqueue(kind: .quizPrepare, dedupeKey: "early", payloadJson: #"{"count":10,"prepared":false}"#, auto: false))
        _ = await q.runNext { try await handler.handle($0) }
        XCTAssertEqual(early.state, "failed")
        XCTAssertEqual(early.lastError, "notEnoughMaterial")
        XCTAssertEqual(early.attempts, 1)
        XCTAssertTrue(ai.requests.isEmpty, "nothing is sent for too little material")

        for text in ["彼は走っている。", "公園を歩いている。", "静かな部屋で本を読んだ。"] {
            read(text, book: UUID(), in: context)
            context.insert(TranslationCacheRecord(cacheKey: text, sourceText: text, translatedText: "译文",
                sourceLanguage: .japanese, targetLanguage: .simplifiedChinese, providerIdentifier: "mock", providerVersion: "1"))
        }
        try context.save()
        let task = try XCTUnwrap(q.enqueue(kind: .quizPrepare, dedupeKey: "quiz", payloadJson: #"{"count":10,"prepared":true}"#, auto: true))
        let refreshed = expectation(forNotification: .learningDataChanged, object: nil)
        _ = await q.runNext { try await handler.handle($0) }
        await fulfillment(of: [refreshed], timeout: 2)
        XCTAssertEqual(task.state, "succeeded")
        XCTAssertEqual(ai.requests.count, 2)
        XCTAssertEqual(ai.requests[0].system, QuizAuthor.system([]))
        XCTAssertEqual(ai.requests[1].system, QuizAuthorPrompt.audit)
        XCTAssertFalse(ai.requests[1].user.contains("核对解释"))
        let sets = try context.fetch(FetchDescriptor<QuizSetRecord>())
        XCTAssertEqual(sets.count, 1)
        XCTAssertTrue(sets[0].prepared)
        XCTAssertEqual(sets[0].status, "ready")
        let questions = try context.fetch(FetchDescriptor<QuizQuestionRecord>(sortBy: [SortDescriptor(\.position)]))
        XCTAssertEqual(questions.count, sets[0].questionCount)
        XCTAssertEqual(questions.count, 3)
        XCTAssertEqual(questions.map(\.position), [0, 1, 2])
        XCTAssertTrue(questions.allSatisfy { $0.status == "pending" && $0.questionHash.count == 64 && $0.sentenceKey != nil })

        // A question the reader removed is not made again.
        let removedHash = questions[0].questionHash
        questions[0].status = "removed"
        try context.save()
        let again = try XCTUnwrap(q.enqueue(kind: .quizPrepare, dedupeKey: "quiz2", payloadJson: #"{"count":10,"prepared":true}"#, auto: true))
        let sameRandom = QuizPrepareTaskHandler(context: context, ai: ai, random: QuizRandom(seed: 7))
        _ = await q.runNext { try await sameRandom.handle($0) }
        XCTAssertEqual(again.state, "succeeded")
        let allQuestions = try context.fetch(FetchDescriptor<QuizQuestionRecord>())
        XCTAssertEqual(allQuestions.filter { $0.questionHash == removedHash && $0.status != "removed" }.count, 0)
    }

    func testOneUnattributedCacheSentenceAndNoImplicitRepair() async throws {
        let context = try makeContext()
        context.insert(TranslationCacheRecord(cacheKey: "one", sourceText: "あれは猫だ。", translatedText: "那是猫。",
            sourceLanguage: .japanese, targetLanguage: .simplifiedChinese, providerIdentifier: "mock", providerVersion: "1"))
        try context.save()
        XCTAssertEqual(try QuizSources.seeds(QuizScope(), in: context).count, 1)
        XCTAssertTrue(try QuizSources.seeds(QuizScope(bookId: UUID().uuidString), in: context).isEmpty)
        XCTAssertTrue(try QuizSources.seeds(QuizScope(source: .favorites), in: context).isEmpty)
        XCTAssertTrue(try QuizSources.seeds(QuizScope(), in: context, automatic: true).isEmpty)
        let ai = MockLearningAI { _ in "bad json" }
        let handler = QuizPrepareTaskHandler(context: context, ai: ai)
        let task = LearningTaskRecord(kind: "quiz_prepare", dedupeKey: "manual", payloadJson: "{}", auto: false)
        do { try await handler.handle(task); XCTFail("invalid reply") } catch {}
        XCTAssertEqual(ai.requests.count, 1)
        XCTAssertEqual(count(QuizSetRecord.self, in: context), 0)
    }

    // MARK: FSRS

    func testForecastPersistsTheDisplayedDelayForEveryGrade() throws {
        let context = try makeContext()
        let service = FSRSReviewService(context: context)
        let t0 = Date(timeIntervalSince1970: 1_800_000_000)
        let minute = JerreaderFSRSScheduler.minutes(from: t0)
        let forecast = ReviewForecast(nil, atMinutes: minute)
        let stamp = t0.addingTimeInterval(86_401.234)
        for (index, grade) in [ReviewGrade.unknown, .fuzzy, .known].enumerated() {
            let rating = FSRSRows.grade(grade)
            let label = forecast.label(rating)
            let key = String(index)
            XCTAssertNil(FSRSRows.row(kind: FSRSRows.word, key: key, in: context))
            let answer = service.grade(itemKind: FSRSRows.word, itemKey: key, legacy: WordReviewState(),
                                       grade: grade, at: stamp, bookID: nil, forecast: forecast)
            try context.save()
            let row = try XCTUnwrap(FSRSRows.row(kind: FSRSRows.word, key: key, in: context))
            XCTAssertEqual(answer.dueAt, row.dueAt)
            let interval = row.dueAt.timeIntervalSince(stamp) / 60
            XCTAssertEqual(forecast.answer(rating, atMinutes: minute).dueAtMinutes - minute, interval, accuracy: 0.00001)
            XCTAssertEqual(label, ReviewForecast.intervalLabel(minutes: Int(interval.rounded())))
        }
    }

    func testOldestWeekUsesOnlyEligibleActivityAndHasNoArtificialTwoYearLimit() throws {
        var calendar = Calendar(identifier: .iso8601)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "Asia/Tokyo"))
        let today = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 26)))
        let old = UUID(), new = UUID(), future = UUID()
        func attempt(_ ago: Int, _ key: UUID) -> ReadingGrowthSnapshot.Attempt {
            .init(at: calendar.date(byAdding: .weekOfYear, value: -ago, to: today)!, correct: true, bookID: key)
        }
        func oldest(_ key: UUID?) throws -> Int {
            let request = ReadingGrowthSnapshot.Request(activities: [], reviews: [],
                start: calendar.dateInterval(of: .weekOfYear, for: today)!.start, bookID: key,
                calendar: calendar, enabled: true, attempts: [attempt(119, old), attempt(3, new), attempt(-2, future)], today: today)
            return try ReadingGrowthSnapshot(request: request).oldestWeek
        }
        XCTAssertEqual(try oldest(nil), 119)
        XCTAssertEqual(try oldest(new), 3)
        XCTAssertEqual(try oldest(future), 0)
        XCTAssertEqual(try oldest(UUID()), 0)
    }

    func testReviewWritesTheFSRSStateAndTheOldRecordWithTheSameDueTime() throws {
        let context = try makeContext()
        let service = FSRSReviewService(context: context)
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        let first = service.grade(itemKind: FSRSRows.word, itemKey: "ja|猫", legacy: WordReviewState(), grade: .known, at: start, bookID: nil)
        try context.save()
        let row = try XCTUnwrap(FSRSRows.row(kind: FSRSRows.word, key: "ja|猫", in: context))
        XCTAssertEqual(first.dueAt, row.dueAt, "the old record carries FSRS's due time")
        XCTAssertEqual(first.answers.count, 1)
        XCTAssertEqual(first.step, 1, "the ladder step moves as before")
        XCTAssertEqual(row.reps, 1)
        XCTAssertEqual(row.lapses, 0)
        XCTAssertFalse(row.migratedFromLegacy)
        XCTAssertGreaterThan(row.dueAt, start)

        let second = service.grade(itemKind: FSRSRows.word, itemKey: "ja|猫", legacy: first, grade: .unknown, at: row.dueAt, bookID: nil)
        try context.save()
        XCTAssertEqual(row.reps, 2)
        XCTAssertEqual(row.lapses, 1)
        XCTAssertEqual(second.dueAt, row.dueAt)
        XCTAssertEqual(count(FSRSStateRecord.self, in: context), 1)
        XCTAssertEqual(row.state, "relearning")

        // A record that was reset starts again.
        _ = service.grade(itemKind: FSRSRows.word, itemKey: "ja|猫", legacy: WordReviewState(), grade: .known, at: start, bookID: nil)
        XCTAssertEqual(row.reps, 1)
    }

    func testOldRecordsAreConvertedOnceAndAnAnsweredWordKeepsItsDueTime() throws {
        let context = try makeContext()
        let answered = Date(timeIntervalSince1970: 1_800_000_000)
        var old = WordReviewState()
        old.grade(.known, at: answered)
        old.grade(.known, at: answered.addingTimeInterval(86_400))
        func explanation(_ surface: String, _ reading: String) -> WordExplanation {
            WordExplanation(surfaceForm: surface, lemma: surface, reading: reading, language: .japanese, partOfSpeech: nil,
                            definitions: [surface], usageNote: nil, sentenceContext: nil)
        }
        let word = WordLookupRecord(explanation: explanation("猫", "ねこ"), isFavorite: true)
        word.reviewData = try JSONEncoder().encode(old)
        context.insert(word)
        let fresh = WordLookupRecord(explanation: explanation("犬", "いぬ"), isFavorite: true)
        context.insert(fresh)
        try context.save()
        let migration = LegacyReviewMigration(context: context)
        XCTAssertEqual(migration.run(), 1, "only the answered word is converted")
        XCTAssertEqual(migration.run(), 0, "running it again adds nothing")
        let row = try XCTUnwrap(FSRSRows.row(kind: FSRSRows.word, key: word.lookupKey, in: context))
        XCTAssertTrue(row.migratedFromLegacy)
        XCTAssertEqual(row.state, "review")
        XCTAssertEqual(row.dueAt, old.dueAt)
        XCTAssertEqual(row.reps, 2)
        XCTAssertEqual(row.stability, JerreaderFSRSScheduler.legacyLadderDays[Swift.min(Swift.max(old.step, 0), 5)])
        // Grading it goes on from the converted card.
        let next = FSRSReviewService(context: context).grade(
            itemKind: FSRSRows.word, itemKey: word.lookupKey, legacy: old, grade: .known, at: old.dueAt, bookID: nil
        )
        XCTAssertEqual(row.reps, 3)
        XCTAssertGreaterThan(next.dueAt, old.dueAt)
    }

    // MARK: 读过的句子

    func testClearingEachSourceOnlyRemovesItsOwnLinks() throws {
        let context = try makeContext()
        let book = UUID()
        read("猫が好き。", book: book, in: context)
        let key = try XCTUnwrap(context.fetch(FetchDescriptor<ReadSentenceRecord>()).first?.sentenceKey)
        context.insert(TranslationCacheRecord(cacheKey: "k", sourceText: "猫が好き。", translatedText: "译",
            sourceLanguage: .japanese, targetLanguage: .simplifiedChinese, providerIdentifier: "mock", providerVersion: "v1"))
        context.insert(LearningLink("cache:k:" + key, key))
        context.insert(LearningLink("legacy:" + key, "saved"))
        context.insert(LearningLink("returning:saved", key))
        context.insert(LearningLink("paused:saved", "progress"))
        try context.save()
        XCTAssertEqual(TranslationCacheStore(modelContext: context).clear(), 1)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<TranslationCacheRecord>()), 0)
        XCTAssertNil(try LearningUpgrade.link("cache:k:" + key, in: context))
        try ReadSentenceStore.clear(bookID: UUID(), in: context)
        XCTAssertEqual(try LearningUpgrade.link("legacy:" + key, in: context)?.value, "saved")
        try ReadSentenceStore.clear(bookID: book, in: context)
        XCTAssertNil(try LearningUpgrade.link("legacy:" + key, in: context))
        XCTAssertNil(try LearningUpgrade.link("returning:saved", in: context))
        XCTAssertEqual(try LearningUpgrade.link("paused:saved", in: context)?.value, "progress")
    }

    func testBackfillSkipsExactReadOriginsAcrossBooksAndPages() async throws {
        let context = try makeContext()
        let a = UUID(), b = UUID()
        for (index, book) in [a, b, a].enumerated() {
            let text = index == 2 ? "漫画。" : "同じ文。"
            context.insert(ReadSentenceRecord(sentenceKey: "legacy-\(index)", bookID: book, bookTitle: "A",
                origin: index == 2 ? "page" : "card", sourceText: text, translatedText: "译：" + text,
                sourceLanguage: "ja", targetLanguage: "zh-Hans", providerIdentifier: "p"))
        }
        for text in ["同じ文。", "漫画。", "別の文。"] {
            context.insert(TranslationCacheRecord(cacheKey: text, sourceText: text, translatedText: "译：" + text,
                sourceLanguage: .japanese, targetLanguage: .simplifiedChinese, providerIdentifier: "p", providerVersion: "v1"))
        }
        try context.save()
        let maintenance = ReadSentenceMaintenance(context: context)
        let added = await maintenance.backfillFromTranslationCache(pageSize: 1)
        XCTAssertEqual(added, 1)
        let rows = try context.fetch(FetchDescriptor<ReadSentenceRecord>())
        XCTAssertEqual(rows.count, 4)
        XCTAssertEqual(rows.filter { $0.unknownOrigin }.map(\.sourceText), ["別の文。"])
        XCTAssertEqual(Set(rows.filter { $0.sourceText == "同じ文。" }.compactMap(\.bookID)), [a, b])
        XCTAssertEqual(rows.first { $0.sourceText == "漫画。" }?.origin, "page")
    }

    func testBackfillTakesTheOldCacheOnceAndKeepsTheCapPerBook() async throws {
        let context = try makeContext()
        let book = UUID()
        let favorite = TranslationFavoriteRecord(
            favoriteKey: "fav", sourceText: "猫が好き。", translatedText: "喜欢猫。", sourceLanguage: .japanese, targetLanguage: .simplifiedChinese,
            providerIdentifier: "p", bookID: book, bookTitle: "书", locatorJSON: nil
        )
        context.insert(favorite)
        for text in ["猫が好き。", "犬が好き。", "鳥が好き。"] {
            context.insert(TranslationCacheRecord(
                cacheKey: "k-" + text, sourceText: text, translatedText: "译", sourceLanguage: .japanese, targetLanguage: .simplifiedChinese,
                providerIdentifier: "p", providerVersion: "v1"
            ))
        }
        context.insert(TranslationCacheRecord(
            cacheKey: "k-explain", sourceText: "猫", translatedText: "讲解", sourceLanguage: .japanese, targetLanguage: .simplifiedChinese,
            providerIdentifier: "p", providerVersion: "v1" + ExplanationResultStore.versionSuffix
        ))
        try context.save()
        let maintenance = ReadSentenceMaintenance(context: context)
        let added = await maintenance.backfillFromTranslationCache(pageSize: 2)
        XCTAssertEqual(added, 3, "the explanation row is not a sentence")
        let rows = try context.fetch(FetchDescriptor<ReadSentenceRecord>())
        XCTAssertTrue(rows.allSatisfy { $0.origin == "backfill" })
        XCTAssertEqual(rows.first { $0.sourceText == "猫が好き。" }?.bookID, book, "a saved translation gives the book")
        XCTAssertEqual(rows.first { $0.sourceText == "猫が好き。" }?.unknownOrigin, false)
        XCTAssertEqual(rows.first { $0.sourceText == "犬が好き。" }?.unknownOrigin, true)
        XCTAssertNil(rows.first { $0.sourceText == "犬が好き。" }?.bookID)
        let again = await maintenance.backfillFromTranslationCache(pageSize: 2)
        XCTAssertEqual(again, 0, "it can run again")

        // The cap: the oldest unreferenced go first.
        let capBook = UUID()
        for i in 0 ..< 5 { read("句子 \(i)", book: capBook, in: context, at: Date(timeIntervalSince1970: 1_700_000_000 + Double(i))) }
        context.insert(LearningItemSourceRecord(
            itemKey: "word|ja|x", sentenceKey: ReadSentenceRules.key(bookID: capBook.uuidString, pageIndex: nil, text: "句子 0"), fragment: "句"
        ))
        try context.save()
        XCTAssertEqual(maintenance.trimToLimit(maxPerBook: 3), 2)
        let left = try context.fetch(FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate { $0.bookID == capBook }))
        XCTAssertEqual(Set(left.map(\.sourceText)), ["句子 0", "句子 3", "句子 4"], "句子 0 is cited by a result, so 句子 1 and 句子 2 went")
        XCTAssertEqual(maintenance.clearBook(capBook), 3)
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<ReadSentenceRecord>(predicate: #Predicate { $0.bookID == capBook })), 0)
        XCTAssertEqual(maintenance.clearAll(), 3, "the three backfilled ones are what is left")
        XCTAssertEqual(count(ReadSentenceRecord.self, in: context), 0)
    }

    // MARK: 翻译缓存

    func testTranslationCacheTrimsTheLeastRecentlyUsedToNinetyPercent() throws {
        let context = try makeContext()
        let store = TranslationCacheStore(modelContext: context)
        for i in 0 ..< 12 {
            context.insert(TranslationCacheRecord(
                cacheKey: String(format: "k%02d", i), sourceText: "s\(i)", translatedText: "t", sourceLanguage: .japanese,
                targetLanguage: .simplifiedChinese, providerIdentifier: "p", providerVersion: "v",
                createdAt: Date(timeIntervalSince1970: 1_700_000_000), lastAccessedAt: Date(timeIntervalSince1970: 1_700_000_000 + Double(i))
            ))
        }
        try context.save()
        XCTAssertEqual(store.entryCount(), 12)
        XCTAssertEqual(store.trimToLimit(0), 0, "0 keeps everything")
        XCTAssertEqual(store.trimToLimit(20), 0, "within the limit")
        XCTAssertEqual(store.trimToLimit(10), 3, "down to 90% of 10")
        XCTAssertEqual(store.entryCount(), 9)
        let left = try context.fetch(FetchDescriptor<TranslationCacheRecord>(sortBy: [SortDescriptor(\.cacheKey)]))
        XCTAssertEqual(left.first?.cacheKey, "k03", "the three used longest ago went")
        XCTAssertEqual(store.clear(), 9)
        XCTAssertEqual(store.entryCount(), 0)
        XCTAssertEqual(TranslationCacheLimitStore.options, [5_000, 20_000, 50_000, 0])
    }

    // MARK: 主动度

    private func freshDefaults(_ name: String) -> UserDefaults {
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        return defaults
    }

    func testTheLearningPageQueuesTheDaysTasksOnlyWhenTheSettingsAllowAndSomethingWaits() throws {
        let context = try makeContext()
        let q = queue(context)
        let defaults = freshDefaults("LearningTasksAutomation")
        let today = Date(timeIntervalSince1970: 1_800_000_000)
        var current = settings(proactivity: .normal)
        var queuedCalls = 0
        let automation = LearningAutomation(
            context: context, queue: q, settings: { current }, defaults: defaults, now: { today }, onQueued: { queuedCalls += 1 }
        )
        XCTAssertTrue(automation.onLearningPageOpened().isEmpty, "nothing waits, nothing is queued")
        read("昨日の文。", in: context, at: today.addingTimeInterval(-2 * 86_400))
        read("今日の文。", in: context, at: today.addingTimeInterval(60))
        current.sentencesConsent = false
        XCTAssertTrue(automation.onLearningPageOpened().isEmpty, "no consent")
        current.sentencesConsent = true
        current.proactivity = .quiet
        XCTAssertTrue(automation.onLearningPageOpened().isEmpty, "安静 is by tap only")
        current.proactivity = .normal
        let queued = automation.onLearningPageOpened()
        XCTAssertEqual(queued.map(\.kind), ["organize"])
        XCTAssertTrue(queued[0].auto)
        XCTAssertTrue(queued[0].payloadJson.contains("beforeMs"))
        XCTAssertEqual(queuedCalls, 1)
        XCTAssertTrue(automation.onLearningPageOpened().isEmpty, "once a day")

        let manual = try XCTUnwrap(automation.organizeNow())
        XCTAssertFalse(manual.auto)
        XCTAssertEqual(manual.dedupeKey, "organize|manual")
        let quiz = try XCTUnwrap(automation.prepareQuizNow(count: 12))
        XCTAssertEqual(quiz.kind, "quiz_prepare")
        XCTAssertTrue(quiz.payloadJson.contains("12"))
        defaults.removePersistentDomain(forName: "LearningTasksAutomation")
    }

    // MARK: The JLPT list

    func testTheBundledJlptListIsTheSharedFile() throws {
        let url = try XCTUnwrap(Bundle.main.url(forResource: JlptLevelTable.resourceName, withExtension: JlptLevelTable.resourceExtension))
        let data = try Data(contentsOf: url)
        XCTAssertEqual(SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined(), JlptLevelTable.sha256)
        XCTAssertEqual(JlptLevelTable.bundled.count, 7_747)
        XCTAssertEqual(JlptLevelTable.bundled.level(entryID: 1_358_280), "N5")
    }

    func testTheBundledLexiconConfirmsAndLevelsWords() async throws {
        let lexicon = BundledLearningLexicon()
        let taberu = await lexicon.wordInfo(language: "ja", canonical: "食べる")
        XCTAssertTrue(taberu.confirmed)
        XCTAssertEqual(taberu.level, "N5")
        let abandon = await lexicon.wordInfo(language: "en", canonical: "abandon")
        XCTAssertEqual(abandon, WordDictionaryInfo(confirmed: true, level: "CET4"))
        let none = await lexicon.wordInfo(language: "ja", canonical: "ぬぉぉぉ")
        XCTAssertEqual(none, WordDictionaryInfo(confirmed: false, level: nil))
        let chinese = await lexicon.wordInfo(language: "zh-Hans", canonical: "猫")
        XCTAssertFalse(chinese.confirmed)
    }
}

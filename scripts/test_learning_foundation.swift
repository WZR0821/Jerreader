import Foundation

// Host test for the R3 batch-1 rules (LearningFoundationRules.swift) and the
// backup shape of the new tables (LibraryBackupLearningRecords.swift): the read
// sentence key (with the answers Android must reproduce), item and grammar
// keys, the learning settings, the daily cap, the queue gates and retry, and
// that an older archive without the new arrays reads as empty. Run from the
// repository root (safe_ios_validation.py host-test does).

@main
struct LearningFoundationHostTests {
    static var checks = 0
    static var failures = 0

    static func expect(_ condition: Bool, _ label: String) {
        checks += 1
        if !condition {
            failures += 1
            print("FAIL \(label)")
        }
    }

    static func main() throws {
        // The read sentence key: shared with Android (R3-schema.md section 1).
        let book = "11111111-2222-3333-4444-555555555555"
        expect(ReadSentenceRules.key(bookID: book, pageIndex: nil, text: "猫が 好き。")
               == "f7d20825636d08aa62988a44ecd89fede44da5fe194c8a1db2e9fce7799f61be", "key: book, no page, inner space dropped")
        expect(ReadSentenceRules.key(bookID: nil, pageIndex: 3, text: "Hello,  world")
               == "a0d97ba69362de60aab240f70673c5696245aced34da41244a0440781f87e937", "key: no book, page 3")
        expect(ReadSentenceRules.key(bookID: book, pageIndex: nil, text: "e\u{0301}")
               == "34a720524b4b6ff1eff2389e1738c9e1c69cf389ad785a321a9672b015703b86", "key: NFC before hashing")
        expect(ReadSentenceRules.key(bookID: book, pageIndex: nil, text: "猫が好き。")
               == ReadSentenceRules.key(bookID: book, pageIndex: nil, text: " 猫が\n好き。 "), "key: white space does not matter")
        expect(ReadSentenceRules.key(bookID: book, pageIndex: 1, text: "a") != ReadSentenceRules.key(bookID: book, pageIndex: 2, text: "a"), "key: page matters")

        // Item and grammar keys.
        expect(LearningItemRules.itemKey(kind: "word", language: "ja", canonical: " ﾈｺ ") == "word|ja|ネコ", "item key: NFKC half-width kana")
        expect(LearningItemRules.itemKey(kind: "word", language: "en", canonical: "Run") == "word|en|run", "item key: English lowercased")
        expect(LearningItemRules.itemKey(kind: "grammar", language: "ja", canonical: "〜うちに") == "grammar|ja|〜うちに", "item key: grammar kept")
        expect(LearningItemRules.grammarKey(language: "ja", canonical: "〜うちに") == "ja|〜うちに", "grammar key")

        // Settings: defaults, a round trip, and values clamped.
        let defaults = UserDefaults(suiteName: "LearningFoundationHostTests")!
        defaults.removePersistentDomain(forName: "LearningFoundationHostTests")
        let fresh = LearningSettings(defaults: defaults)
        expect(fresh == LearningSettings(), "settings: an empty store reads as the defaults")
        expect(fresh.proactivity == .normal && fresh.dailyTokenCap == 200_000 && fresh.wifiOnly && !fresh.queuePaused, "settings: default values")
        expect(fresh.reminderHour == 20 && fresh.reminderMinute == 0 && !fresh.reminderEnabled, "settings: reminder defaults")
        var changed = fresh
        changed.proactivity = .active
        changed.dailyTokenCap = 50_000
        changed.wifiOnly = false
        changed.queuePaused = true
        changed.modelProviderId = "deepSeek"
        changed.model = "deepseek-chat"
        changed.sentencesConsent = true
        changed.reminderEnabled = true
        changed.reminderHour = 7
        changed.reminderMinute = 45
        changed.write(to: defaults)
        expect(LearningSettings(defaults: defaults) == changed, "settings: round trip")
        defaults.set(99, forKey: LearningSettings.Keys.reminderHour)
        defaults.set(-5, forKey: LearningSettings.Keys.reminderMinute)
        defaults.set("nonsense", forKey: LearningSettings.Keys.proactivity)
        let clamped = LearningSettings(defaults: defaults)
        expect(clamped.reminderHour == 23 && clamped.reminderMinute == 0 && clamped.proactivity == .normal, "settings: out of range and unknown values clamp")
        expect(Set(LearningSettings.Keys.all).count == 10, "settings: ten distinct keys")
        defaults.removePersistentDomain(forName: "LearningFoundationHostTests")

        // The daily cap: automatic stops, manual goes on with a notice, 0 is no limit.
        expect(LearningUsageCap.verdict(auto: true, tokensToday: 199_999, cap: 200_000) == .allowed, "cap: below")
        expect(LearningUsageCap.verdict(auto: true, tokensToday: 200_000, cap: 200_000) == .stopped, "cap: auto at the cap stops")
        expect(LearningUsageCap.verdict(auto: false, tokensToday: 500_000, cap: 200_000) == .allowedWithNotice, "cap: manual over the cap is told")
        expect(LearningUsageCap.verdict(auto: true, tokensToday: 9_999_999, cap: 0) == .allowed, "cap: 0 is no limit")
        expect(LearningUsageCap.countsToward(featureID: "organize") && LearningUsageCap.countsToward(featureID: "photoAssist"), "cap: learning features count")
        expect(LearningUsageCap.countsToward(featureID: "translate") && LearningUsageCap.countsToward(featureID: "explain"), "cap: every feature counts")
        expect(LearningUsageCap.holdsTapAlignment(tokensToday: 200_000, cap: 200_000) && !LearningUsageCap.holdsTapAlignment(tokensToday: 1, cap: 200_000)
               && !LearningUsageCap.holdsTapAlignment(tokensToday: 9, cap: 0), "cap: a tap alignment request is held at the cap")

        // Queue gates.
        var gate = LearningSettings()
        expect(LearningTaskRules.gate(auto: true, settings: gate, onWiFi: true, tokensToday: 0) == .run, "gate: auto on Wi-Fi runs")
        expect(LearningTaskRules.gate(auto: true, settings: gate, onWiFi: false, tokensToday: 0) == .needsWiFi, "gate: auto off Wi-Fi waits")
        expect(LearningTaskRules.gate(auto: false, settings: gate, onWiFi: false, tokensToday: 0) == .run, "gate: manual ignores Wi-Fi")
        expect(LearningTaskRules.gate(auto: true, settings: gate, onWiFi: true, tokensToday: 200_000) == .heldByCap, "gate: auto at the cap is held")
        expect(LearningTaskRules.gate(auto: false, settings: gate, onWiFi: true, tokensToday: 900_000) == .run, "gate: manual ignores the cap")
        gate.queuePaused = true
        expect(LearningTaskRules.gate(auto: false, settings: gate, onWiFi: true, tokensToday: 0) == .paused, "gate: pause holds manual too")
        gate.queuePaused = false
        gate.wifiOnly = false
        expect(LearningTaskRules.gate(auto: true, settings: gate, onWiFi: false, tokensToday: 0) == .run, "gate: Wi-Fi only off")

        // Retry: the second failure is final.
        expect(LearningTaskRules.stateAfter(succeeded: true, cancelled: false, attempts: 1) == .succeeded, "retry: success")
        expect(LearningTaskRules.stateAfter(succeeded: false, cancelled: false, attempts: 1) == .failed, "no retry without another confirmation")
        expect(LearningTaskRules.stateAfter(succeeded: false, cancelled: false, attempts: 2) == .failed, "retry: second failure is final")
        expect(LearningTaskRules.stateAfter(succeeded: false, cancelled: true, attempts: 1) == .cancelled, "retry: cancelled")
        expect(LearningTaskRules.errorCategory(statusCode: 429, timedOut: false, offline: false) == "http-429", "error category: status")
        expect(LearningTaskRules.errorCategory(statusCode: nil, timedOut: true, offline: false) == "timeout", "error category: timeout")
        expect(LearningTaskKind.quizPrepare.rawValue == "quiz_prepare", "task kind id")

        // Backup: an older archive has none of the arrays; a full one round trips.
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        encoder.outputFormatting = [.sortedKeys]
        let old = try decoder.decode(BackupLearningFoundation.self, from: Data("{\"books\":[],\"words\":[]}".utf8))
        expect(old.isEmpty && old.readSentences == nil && old.fsrsStates == nil, "backup: an older archive reads as empty")

        let date = Date(timeIntervalSince1970: 1_800_000_000)
        let id = UUID()
        let full = BackupLearningFoundation(
            readSentences: [BackupReadSentence(
                id: id, sentenceKey: "k", bookID: UUID(), bookTitle: "雪国", sourceKind: "comic", origin: "page",
                sourceText: "猫", translatedText: "cat", sourceLanguage: "ja", targetLanguage: "zh-Hans",
                providerIdentifier: "p", locatorJSON: nil, pageIndex: 4, regionJSON: "{\"x\":0.1}",
                cropFileName: nil, firstReadAt: date, lastReadAt: date, seenCount: 2, unknownOrigin: false, organizedAt: nil)],
            learningItems: [BackupLearningItem(
                id: id, itemKey: "word|ja|猫", kind: "word", language: "ja", canonical: "猫", surface: "猫", reading: "ねこ",
                meaning: "cat", level: "N5", levelSource: "list", dictConfirmed: true, isHomograph: false, status: "suggested",
                lookupKey: nil, grammarNoteIdsJson: nil, sourceCount: 1, createdAt: date, updatedAt: date)],
            learningItemSources: [BackupLearningItemSource(id: id, itemKey: "word|ja|猫", sentenceKey: "k", fragment: "猫", senseNote: "", createdAt: date)],
            grammarLevels: [BackupGrammarLevel(grammarKey: "ja|〜うちに", level: "N3", source: "ai", model: "m", estimatedAt: date)],
            quizSets: [BackupQuizSet(id: id, createdAt: date, scopeJson: "{}", status: "done", questionCount: 1, prepared: true, providerId: nil, model: nil, finishedAt: date)],
            quizQuestions: [BackupQuizQuestion(id: id, setId: id, position: 0, type: "cloze", itemKey: nil, sentenceKey: "k", payloadJson: "{}", questionHash: "h", status: "answered", createdAt: date)],
            quizAnswers: [BackupQuizAnswer(id: id, questionId: id, setId: id, answeredAt: date, correct: true, usedHint: false, grade: "known", chosenJson: "[1]", elapsedMs: 1200, explanationText: nil, explanationNote: nil)],
            fsrsStates: [BackupFSRSState(stateKey: "word|ja|猫", itemKind: "word", itemKey: "ja|猫", state: "review", step: nil, stability: 3.5, difficulty: 6.4, dueAt: date, lastReviewAt: date, reps: 3, lapses: 0, migratedFromLegacy: true, updatedAt: date)]
        )
        let data = try encoder.encode(full)
        let back = try decoder.decode(BackupLearningFoundation.self, from: data)
        expect(back == full && !back.isEmpty, "backup: round trip of all eight arrays")
        let text = String(decoding: data, as: UTF8.self)
        for name in ["readSentences", "learningItems", "learningItemSources", "grammarLevels", "quizSets", "quizQuestions", "quizAnswers", "fsrsStates"] {
            expect(text.contains("\"\(name)\""), "backup: array key \(name)")
        }

        print("learning-foundation: \(checks - failures) of \(checks) checks passed")
        exit(failures == 0 ? 0 : 1)
    }
}

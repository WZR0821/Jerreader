import CryptoKit
import Foundation

// 2.10.0 (R3 batch 1): the pure rules under the learning features: the key of a
// read sentence, item and grammar keys, the learning settings and their keys,
// the daily token cap, and what the task queue may run. Foundation only, so
// the host tests compile it alone. Spec: notes R3-schema.md (Android has the
// same keys and rules).

// MARK: - Keys

enum ReadSentenceRules {
    /// Lowercase hex SHA-256 of `bookId|pageIndex|text`: absent values are
    /// empty, the text is NFC with every white-space character removed. As
    /// `WordEncounterRules.key` without the lookup key.
    static func key(bookID: String?, pageIndex: Int?, text: String) -> String {
        let squeezed = text.precomposedStringWithCanonicalMapping.filter { !$0.isWhitespace }
        let joined = [bookID ?? "", pageIndex.map(String.init) ?? "", squeezed].joined(separator: "|")
        return SHA256.hash(data: Data(joined.utf8)).map { String(format: "%02x", $0) }.joined()
    }
}

enum LearningItemRules {
    /// `kind|language|canonical`, the canonical form NFKC and trimmed; English lowercased.
    static func itemKey(kind: String, language: String, canonical: String) -> String {
        [kind, language, normalizedCanonical(canonical, language: language)].joined(separator: "|")
    }

    /// `language|canonical`, the key of the grammar level cache.
    static func grammarKey(language: String, canonical: String) -> String {
        language + "|" + normalizedCanonical(canonical, language: language)
    }

    static func normalizedCanonical(_ text: String, language: String) -> String {
        let folded = text.precomposedStringWithCompatibilityMapping.trimmingCharacters(in: .whitespacesAndNewlines)
        return language == "en" ? folded.lowercased() : folded
    }
}

// MARK: - Settings

/// How actively the learning features run on their own (主动度).
enum LearningProactivity: String, CaseIterable, Sendable {
    case quiet, normal, active
}

/// The learning settings, under the keys Android uses too (R3-schema.md section 11).
struct LearningSettings: Equatable, Sendable {
    enum Keys {
        static let proactivity = "learning.proactivity"
        static let dailyTokenCap = "learning.dailyTokenCap"
        static let wifiOnly = "learning.wifiOnly"
        static let queuePaused = "learning.queuePaused"
        static let modelProviderId = "learning.modelProviderId"
        static let model = "learning.model"
        static let sentencesConsent = "learning.sentencesConsent"
        static let reminderEnabled = "review.reminder.enabled"
        static let reminderHour = "review.reminder.hour"
        static let reminderMinute = "review.reminder.minute"
        static let all = [
            proactivity, dailyTokenCap, wifiOnly, queuePaused, modelProviderId, model,
            sentencesConsent, reminderEnabled, reminderHour, reminderMinute,
        ]
    }

    static let defaultDailyTokenCap = 200_000

    var proactivity: LearningProactivity = .normal
    /// Input plus output tokens an automatic task may use in one day; 0 is no limit.
    var dailyTokenCap = LearningSettings.defaultDailyTokenCap
    var wifiOnly = true
    var queuePaused = false
    /// The provider entry the learning tasks use; empty is the one translation uses.
    var modelProviderId = ""
    /// The model; empty is the entry's own.
    var model = ""
    var savesHistory = true
    var autoQuiz = false
    var sentencesConsent = false
    var reminderEnabled = false
    var reminderHour = 20
    var reminderMinute = 0

    init() {}

    init(defaults: UserDefaults) {
        if let raw = defaults.string(forKey: Keys.proactivity), let value = LearningProactivity(rawValue: raw) {
            proactivity = value
        }
        if defaults.object(forKey: Keys.dailyTokenCap) != nil {
            dailyTokenCap = max(0, defaults.integer(forKey: Keys.dailyTokenCap))
        }
        if defaults.object(forKey: Keys.wifiOnly) != nil { wifiOnly = defaults.bool(forKey: Keys.wifiOnly) }
        queuePaused = defaults.bool(forKey: Keys.queuePaused)
        modelProviderId = defaults.string(forKey: Keys.modelProviderId) ?? ""
        model = defaults.string(forKey: Keys.model) ?? ""
        savesHistory = !defaults.bool(forKey: "learning.disableHistory")
        sentencesConsent = defaults.bool(forKey: Keys.sentencesConsent)
        autoQuiz = sentencesConsent && savesHistory && defaults.bool(forKey: "learning.autoQuiz")
        reminderEnabled = defaults.bool(forKey: Keys.reminderEnabled)
        if defaults.object(forKey: Keys.reminderHour) != nil {
            reminderHour = min(max(defaults.integer(forKey: Keys.reminderHour), 0), 23)
        }
        if defaults.object(forKey: Keys.reminderMinute) != nil {
            reminderMinute = min(max(defaults.integer(forKey: Keys.reminderMinute), 0), 59)
        }
    }

    static let revisionKey = "learning.permissionRevision"

    func write(to defaults: UserDefaults) {
        let old = LearningSettings(defaults: defaults)
        if old.sentencesConsent != sentencesConsent || old.proactivity != proactivity || old.wifiOnly != wifiOnly ||
            old.autoQuiz != autoQuiz || old.savesHistory != savesHistory || old.queuePaused != queuePaused {
            defaults.set(defaults.integer(forKey: Self.revisionKey) + 1, forKey: Self.revisionKey)
        }
        defaults.set(proactivity.rawValue, forKey: Keys.proactivity)
        defaults.set(dailyTokenCap, forKey: Keys.dailyTokenCap)
        defaults.set(wifiOnly, forKey: Keys.wifiOnly)
        defaults.set(queuePaused, forKey: Keys.queuePaused)
        defaults.set(modelProviderId, forKey: Keys.modelProviderId)
        defaults.set(model, forKey: Keys.model)
        defaults.set(autoQuiz && sentencesConsent && savesHistory, forKey: "learning.autoQuiz")
        defaults.set(!savesHistory, forKey: "learning.disableHistory")
        defaults.set(sentencesConsent, forKey: Keys.sentencesConsent)
        defaults.set(reminderEnabled, forKey: Keys.reminderEnabled)
        defaults.set(reminderHour, forKey: Keys.reminderHour)
        defaults.set(reminderMinute, forKey: Keys.reminderMinute)
    }
}

// MARK: - Daily cap

enum LearningUsageCap {
    enum Verdict: Equatable, Sendable {
        /// Go ahead.
        case allowed
        /// An automatic task stops: the day's cap is reached.
        case stopped
        /// A manual request is not held, but the user is told the day's cap is passed.
        case allowedWithNotice
    }

    /// `tokensToday`: input plus output tokens of all features today. Other
    /// manual actions (translate, explain) are never held, only told.
    static func verdict(auto: Bool, tokensToday: Int, cap: Int) -> Verdict {
        guard cap > 0, tokensToday >= cap else { return .allowed }
        return auto ? .stopped : .allowedWithNotice
    }

    /// The day's total counts every feature (host decision 12-10, over
    /// R3-schema.md first draft): translation, explanation and the learning
    /// features alike.
    static func countsToward(featureID: String) -> Bool { true }

    /// A tap-for-correspondence request (原文点词) is held at the cap too and
    /// answered from the dictionary instead; it is counted under 翻译.
    static func holdsTapAlignment(tokensToday: Int, cap: Int) -> Bool {
        cap > 0 && tokensToday >= cap
    }
}

// MARK: - Task queue

enum LearningTaskKind: String, CaseIterable, Sendable {
    case organize
    case quizPrepare = "quiz_prepare"
    case grade
}

enum LearningTaskState: String, Sendable {
    case queued, running, succeeded, failed, cancelled
}

enum LearningTaskRules {
    /// One user confirmation authorizes one attempt.
    static let maxAttempts = 1

    enum Gate: Equatable, Sendable {
        case run
        case paused
        case needsWiFi
        case heldByCap
    }

    /// Whether a queued task may start now. A manual task ignores the pause
    /// for Wi-Fi and the cap (it was asked for), but not the pause switch of
    /// the queue itself; an automatic one is held by all three.
    static func gate(auto: Bool, settings: LearningSettings, onWiFi: Bool, tokensToday: Int) -> Gate {
        if settings.queuePaused { return .paused }
        guard auto else { return .run }
        if settings.wifiOnly && !onWiFi { return .needsWiFi }
        if LearningUsageCap.verdict(auto: true, tokensToday: tokensToday, cap: settings.dailyTokenCap) == .stopped {
            return .heldByCap
        }
        return .run
    }

    /// What a task becomes when its run ended. `attempts` already counts this run.
    static func stateAfter(succeeded: Bool, cancelled: Bool, attempts: Int) -> LearningTaskState {
        if cancelled { return .cancelled }
        if succeeded { return .succeeded }
        return attempts >= maxAttempts ? .failed : .queued
    }

    /// The reason kept with a failed task: a category and a status, never content.
    static func errorCategory(statusCode: Int?, timedOut: Bool, offline: Bool) -> String {
        if offline { return "offline" }
        if timedOut { return "timeout" }
        if let statusCode { return "http-\(statusCode)" }
        return "other"
    }
}

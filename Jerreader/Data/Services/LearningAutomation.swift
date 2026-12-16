import Foundation
import SwiftData

// 2.10.0 (R3 batch 2): 主动度三档 over the queue and the one object the app
// builds at launch (`LearningServices`), the Swift side of Android's
// LearningAutomation / AppGraph wiring. The calls the learning screens make
// (batch 2's interface, in the main checkout):
//   LearningServices.shared.automation?.onLearningPageOpened()   学习页打开
//   .automation?.organizeNow(bookID:) / .prepareQuizNow(count:)  手动整理、出题
//   .readSentences?.clearAll() / .clearBook(_)                   清空读过的句子
//   .reminder + refreshReminder()                                复习提醒
//   .queue                                                       队列状态
// 安静: nothing by itself, only the reader's taps. 适中 and 积极: the first time
// the learning page opens each day, the sentences read before today are
// organised (and a quiz set is prepared when material is there); 积极 also adds
// the results without asking (the status `OrganizeTaskHandler` gives). Nothing is
// queued when nothing waits, so nothing is sent for nothing. Every task goes
// through the queue's gates (暂停, 仅 Wi-Fi, 每日上限).

@MainActor
final class LearningAutomation {
    static let lastAutoDayKey = "learning.lastAutoOrganizeDay"

    private let context: ModelContext
    private let queue: LearningTaskQueue
    private let settings: () -> LearningSettings
    private let defaults: UserDefaults
    private let now: () -> Date
    private let calendar: Calendar
    private let onQueued: () -> Void

    init(
        context: ModelContext, queue: LearningTaskQueue,
        settings: @escaping () -> LearningSettings = { LearningSettings(defaults: .standard) },
        defaults: UserDefaults = .standard, now: @escaping () -> Date = { Date() }, calendar: Calendar = .current,
        onQueued: @escaping () -> Void = {}
    ) {
        self.context = context
        self.queue = queue
        self.settings = settings
        self.defaults = defaults
        self.now = now
        self.calendar = calendar
        self.onQueued = onQueued
    }

    /// `yyyy-MM-dd` of the local day of `date`.
    static func dayString(_ date: Date, calendar: Calendar) -> String {
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }

    /// The learning page opened: queue the day's automatic tasks the settings allow. Returns what was queued.
    @discardableResult
    func onLearningPageOpened() -> [LearningTaskRecord] {
        let current = settings()
        let day = Self.dayString(now(), calendar: calendar)
        let before = calendar.startOfDay(for: now())
        let waiting = (try? context.fetchCount(FetchDescriptor<ReadSentenceRecord>(
            predicate: #Predicate { $0.organizedAt == nil && $0.origin != "page" && $0.providerIdentifier != "demo" && $0.firstReadAt < before }
        ))) ?? 0
        var queued: [LearningTaskRecord] = []
        if current.savesHistory, !current.queuePaused, LearningProactivityRules.shouldAutoOrganize(
            proactivity: current.proactivity, consented: current.sentencesConsent,
            lastAutoDay: defaults.string(forKey: Self.lastAutoDayKey), today: day, waitingSentences: waiting
        ) {
            let payload = JerreaderJSONValue.object(["beforeMs": .int(Int(before.timeIntervalSince1970 * 1000))]).serialized()
            if let task = queue.enqueue(
                kind: .organize, dedupeKey: "organize|\(day)", payloadJson: payload, auto: true, requeueFinished: false
            ) { queued.append(task) }
            defaults.set(day, forKey: Self.lastAutoDayKey)
        }
        if current.autoQuiz, current.savesHistory, !current.queuePaused, LearningProactivityRules.shouldAutoPrepareQuiz(proactivity: current.proactivity, consented: current.sentencesConsent),
           openPreparedSetCount(since: .distantPast) == 0 {
            let payload = JerreaderJSONValue.object([
                "count": .int(QuizPrepareTaskHandler.defaultCount), "prepared": .bool(true),
            ]).serialized()
            if let task = queue.enqueue(
                kind: .quizPrepare, dedupeKey: "quiz_prepare|\(day)", payloadJson: payload, auto: true, requeueFinished: false
            ) { queued.append(task) }
        }
        if !queued.isEmpty { onQueued() }
        return queued
    }

    /// 整理 by tap (any mode): the sentences waiting, all the way to now; not held by 仅 Wi-Fi or the day's cap.
    @discardableResult
    func organizeNow(bookID: UUID? = nil, before: Date = Date(), batches: Int = OrganizeTaskHandler.defaultMaxBatches, confirmed: [String]? = nil) -> LearningTaskRecord? {
        var fields: [String: JerreaderJSONValue] = [
            "beforeMs": .int(Int(before.timeIntervalSince1970 * 1000)), "maxBatches": .int(batches)
        ]
        if let confirmed { fields["confirmed"] = .array(confirmed.map(JerreaderJSONValue.string)) }
        if let bookID { fields["bookId"] = .string(bookID.uuidString) }
        let task = queue.enqueue(
            kind: .organize, dedupeKey: "organize|manual", payloadJson: JerreaderJSONValue.object(fields).serialized(),
            auto: false, requeueFinished: true
        )
        onQueued()
        return task
    }

    /// 出题 by tap: a set of `count` questions from the accepted items.
    @discardableResult
    func prepareQuizNow(count: Int = QuizPrepareTaskHandler.defaultCount, scope: QuizScope? = nil, digest: String? = nil) -> LearningTaskRecord? {
        let payload = QuizSetupOptions.payload(count: count, scope: scope ?? QuizScope(), digest: digest)
        let task = queue.enqueue(
            kind: .quizPrepare, dedupeKey: "quiz_prepare|manual", payloadJson: payload, auto: false, requeueFinished: true
        )
        onQueued()
        return task
    }

    /// Queues 分级 for the grammar points still without a level; the task itself finds them.
    func gradeWaiting(auto: Bool) {
        queue.enqueue(kind: .grade, dedupeKey: "grade|waiting", payloadJson: "{}", auto: auto, requeueFinished: true)
        onQueued()
    }

    private func acceptedCount() -> Int {
        (try? context.fetchCount(FetchDescriptor<LearningItemRecord>(predicate: #Predicate { $0.status == "accepted" }))) ?? 0
    }

    private func openPreparedSetCount(since: Date) -> Int {
        (try? context.fetchCount(FetchDescriptor<QuizSetRecord>(
            predicate: #Predicate { ($0.status == "preparing" || $0.status == "ready" || $0.status == "doing") && $0.createdAt >= since }
        ))) ?? 0
    }
}

// MARK: - The app's learning services

/// Built once at launch (`JerreaderApp`), like `AIUsageRecorder.shared`. Holds the queue and what runs on it, the
/// housekeeping that runs after launch, and the reminder. The model comes from the settings at each request.
@MainActor
final class LearningServices {
    static let shared = LearningServices()

    private(set) var queue: LearningTaskQueue?
    private(set) var automation: LearningAutomation?
    private(set) var readSentences: ReadSentenceMaintenance?
    private(set) var reminder: ReviewReminderScheduler?
    private var dispatcher: LearningTaskDispatcher?
    private var context: ModelContext?
    private var draining = false

    private init() {}

    func install(_ container: ModelContainer, defaults: UserDefaults = .standard) {
        guard context == nil else { return }
        let context = container.mainContext
        self.context = context
        let queue = LearningTaskQueue(context: context)
        queue.recoverInterrupted()
        let ai = LearningAIService(tokensToday: { LearningUsageToday.tokens(in: context) })
        let settings: () -> LearningSettings = { LearningSettings(defaults: defaults) }
        let automation = LearningAutomation(
            context: context, queue: queue, settings: settings, defaults: defaults,
            onQueued: { [weak self] in self?.kick() }
        )
        let grading = GradingTaskHandler(context: context, ai: ai)
        dispatcher = LearningTaskDispatcher(
            organize: OrganizeTaskHandler(
                context: context, ai: ai, settings: settings, lexicon: BundledLearningLexicon(),
                needsGrading: { auto in automation.gradeWaiting(auto: auto) }
            ),
            grading: grading,
            quiz: QuizPrepareTaskHandler(context: context, ai: ai)
        )
        self.queue = queue
        self.automation = automation
        readSentences = ReadSentenceMaintenance(context: context)
        let reminder = ReviewReminderScheduler()
        reminder.installDelegate()
        self.reminder = reminder
        // After launch, in slices: the filling in of the old cache, the caps, the FSRS states, the reminders.
        Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            await self?.readSentences?.runStartupWork(defaults: defaults)
            await Task.yield()
            LegacyReviewMigration(context: context).run()
            await Task.yield()
            TranslationCacheStore(modelContext: context).trimToLimit()
            await self?.refreshReminder()
        }
    }

    /// Makes the reminders again from the settings and today's due words; call after a setting changes, when the app
    /// comes forward and after a review ends.
    func refreshReminder(defaults: UserDefaults = .standard) async {
        guard let reminder, let context else { return }
        let settings = LearningSettings(defaults: defaults)
        let due = settings.reminderEnabled ? (try? context.fetch(FetchDescriptor<FSRSStateRecord>(
            predicate: #Predicate { $0.itemKind == "direct" }))) ?? [] : []
        let available = Set(((try? context.fetch(FetchDescriptor<ReadSentenceRecord>())) ?? []).map(\.sentenceKey))
        let dates = due.filter { available.contains($0.itemKey) }.map(\.dueAt)
        await reminder.apply(settings, sentences: { date in dates.filter { $0 <= date }.count }) { date in
            LearningStore.dueWordCount(at: date, in: context)
        }
    }

    /// Runs the queue in the background after something was queued; one drain at a time.
    func kick() {
        guard !draining, let queue, let dispatcher else { return }
        draining = true
        Task { @MainActor [weak self] in
            while true {
                let outcome = await queue.runNext { task in try await dispatcher.handle(task) }
                if case .ran = outcome { continue }
                break
            }
            self?.draining = false
        }
    }
}

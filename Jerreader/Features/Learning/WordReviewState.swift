import Foundation

enum ReviewGrade: String, CaseIterable {
    case unknown, fuzzy, known
    var title: String {
        switch self {
        case .unknown: return "不认识"
        case .fuzzy: return "模糊"
        case .known: return "认识"
        }
    }
}

/// Stored with the word: deleting it also removes its schedule and history.
struct WordReviewState: Codable, Equatable, Sendable {
    var step = 0
    var dueAt: Date = .distantPast
    var paused = false
    var answers: [ReviewAnswer] = []
    /// "known" or "ignored" (2.7.0): set by hand, leaves the review queue.
    /// Absent in older data, which means no mark.
    var mark: String? = nil
    // Imported FSRS snapshots can have a due date but no per-answer grade.
    var lastScheduledAt: Date? = nil

    var priorAnswers: [ReviewAnswer]? = nil
    var history: [ReviewAnswer] { (priorAnswers ?? []) + answers }

    func resetSchedule() -> Self {
        var fresh = Self()
        fresh.mark = mark
        fresh.paused = paused
        fresh.priorAnswers = Array(history.suffix(1000))
        return fresh
    }

    static let markKnown = "known"
    static let markIgnored = "ignored"

    /// Neither paused nor marked known or ignored: the word can be in a review queue.
    var isInQueue: Bool {
        !paused && mark != Self.markKnown && mark != Self.markIgnored
    }

    /// Never answered: NEW, not due. It enters review only through the daily new
    /// allowance (2.7.0 §7.1).
    var isNew: Bool { answers.isEmpty && lastScheduledAt == nil }

    /// Answered at least once, in the queue, and due by `now` (fixture `due`).
    func isDue(at now: Date) -> Bool {
        !isNew && isInQueue && dueAt <= now
    }

    /// A word in 词句本 looked up again in a reader (fixture `relookup`): applies only
    /// when it has answers, is not marked ignored, and its previous lookup was on an
    /// earlier local day than `now` (or never). Steps down one level, due now, and a
    /// "known" mark is cleared. Returns whether it applied.
    @discardableResult
    mutating func applyRelookup(previousLookupAt: Date?, now: Date, calendar: Calendar) -> Bool {
        guard !answers.isEmpty, mark != Self.markIgnored else { return false }
        if let previousLookupAt, calendar.startOfDay(for: previousLookupAt) >= calendar.startOfDay(for: now) {
            return false
        }
        step = max(step - 1, 0)
        dueAt = now
        if mark == Self.markKnown { mark = nil }
        return true
    }

    mutating func grade(_ grade: ReviewGrade, at now: Date, bookID: UUID? = nil) {
        let days = [1, 3, 7, 14, 30, 60]
        step = min(max(step, 0), days.count - 1)
        let seconds: TimeInterval
        switch grade {
        case .known:
            seconds = Double(days[step]) * 86_400
            step = min(step + 1, days.count - 1)
        case .fuzzy:
            seconds = 86_400
            step = max(step - 1, 0)
        case .unknown:
            seconds = 600
            step = 0
        }
        dueAt = now.addingTimeInterval(seconds)
        answers.append(ReviewAnswer(at: now, known: grade == .known, bookID: bookID))
        // Reports cover recent weeks, so keep a bounded local history.
        answers = Array(answers.suffix(1000))
    }

    static func decode(_ data: Data?) -> Self {
        data.flatMap { try? JSONDecoder().decode(Self.self, from: $0) } ?? Self()
    }
}

/// How well a word is known (2.7.0), computed from its review state:
/// shared/parity/word_status.json.
enum VocabularyStatus: String, CaseIterable, Sendable {
    case new, learning, familiar, known, ignored

    var title: String {
        switch self {
        case .new: return "新词"
        case .learning: return "学习中"
        case .familiar: return "熟悉"
        case .known: return "已掌握"
        case .ignored: return "已忽略"
        }
    }

    static func of(_ state: WordReviewState) -> VocabularyStatus {
        switch state.mark {
        case WordReviewState.markIgnored: return .ignored
        case WordReviewState.markKnown: return .known
        default: break
        }
        if state.isNew { return .new }
        let step = min(max(state.step, 0), 5)
        if step >= 4 { return .known }
        if step >= 2 { return .familiar }
        return .learning
    }
}

struct ReviewAnswer: Codable, Equatable, Sendable {
    var at: Date
    var known: Bool
    var bookID: UUID? = nil
    var reviewGrade: String? = nil
    var quizAnswerID: UUID? = nil
    var eventID: UUID? = nil
}

/// Immutable values can be prepared away from SwiftData and the main actor.
struct WordReviewSnapshot: Sendable {
    struct Input: Equatable, Sendable {
        let id: UUID
        let data: Data?
    }
    let states: [UUID: WordReviewState]
    let orderedIDs: [UUID]

    init(inputs: [Input], checkpoint: () throws -> Void = {},
         decode: (Data?) -> WordReviewState = WordReviewState.decode) throws {
        var decoded: [UUID: WordReviewState] = [:]
        decoded.reserveCapacity(inputs.count)
        for input in inputs {
            try checkpoint()
            decoded[input.id] = decode(input.data)
        }
        states = decoded
        orderedIDs = inputs.enumerated().sorted {
            let left = decoded[$0.element.id]!.dueAt
            let right = decoded[$1.element.id]!.dueAt
            return left == right ? $0.offset < $1.offset : left < right
        }.map(\.element.id)
    }

    /// What the review page works through: the due words, then new ones up to
    /// today's allowance (2.7.0 §7.1). `newestFirst` lists the inputs the way new
    /// words should be taken (the newest first).
    func reviewQueue(
        at date: Date,
        calendar: Calendar = .current,
        limits: ReviewSessionRules.Limits = .init(),
        newestFirst: [UUID]
    ) -> [UUID] {
        let introduced = ReviewSessionRules.introducedToday(Array(states.values), now: date, calendar: calendar)
        let allowance = ReviewSessionRules.newAllowance(limit: limits.newWords, introducedToday: introduced)
        let fresh = newestFirst.filter { id in
            guard let state = states[id] else { return false }
            return state.isNew && state.isInQueue
        }.prefix(allowance)
        return dueIDs(at: date) + fresh
    }

    func dueIDs(at date: Date) -> [UUID] {
        orderedIDs.filter { id in
            guard let state = states[id] else { return false }
            return state.isDue(at: date)
        }
    }
}

/// The daily new allowance and the review group (2.7.0 §7.1, fixture
/// `newAllowance` and `session`).
enum ReviewSessionRules {
    struct Limits: Equatable, Sendable {
        var words = 10
        var newWords = 10
        var sentences = 5
        var newSentences = 5
    }

    enum Kind: String, Sendable { case word, sentence, grammar }

    struct Item: Sendable {
        var id: String
        var kind: Kind
        var bookID: String?
        var state: WordReviewState
        var createdAt: Date
    }

    static func newAllowance(limit: Int, introducedToday: Int) -> Int {
        max(0, limit - introducedToday)
    }

    /// How many of `states` were first answered on today's local date.
    static func introducedToday(_ states: [WordReviewState], now: Date, calendar: Calendar) -> Int {
        let start = calendar.startOfDay(for: now)
        let end = calendar.date(byAdding: .day, value: 1, to: start) ?? start.addingTimeInterval(86_400)
        return states.filter { state in
            guard let first = state.history.first?.at else { return false }
            return first >= start && first < end
        }.count
    }

    /// Due items (dueAt, id) then new ones (createdAt desc, id desc, up to the
    /// allowance), capped at the limit, for words and then sentences; grouped by
    /// book in `bookOrder` (unlisted or no book last), words before sentences,
    /// keeping the selection order. Returns item ids.
    static func session(
        items: [Item],
        limits: Limits = Limits(),
        introducedToday: (words: Int, sentences: Int),
        bookOrder: [String],
        now: Date
    ) -> [String] {
        func select(_ kind: Kind, limit: Int, newLimit: Int, introduced: Int) -> [Item] {
            let pool = items.filter { $0.kind == kind }
            let due = pool.filter { $0.state.isDue(at: now) }.sorted {
                $0.state.dueAt == $1.state.dueAt ? $0.id < $1.id : $0.state.dueAt < $1.state.dueAt
            }
            let fresh = pool.filter { $0.state.isNew && $0.state.isInQueue }.sorted {
                $0.createdAt == $1.createdAt ? $0.id > $1.id : $0.createdAt > $1.createdAt
            }.prefix(newAllowance(limit: newLimit, introducedToday: introduced))
            return Array((due + fresh).prefix(max(limit, 0)))
        }
        let words = select(.word, limit: limits.words, newLimit: limits.newWords, introduced: introducedToday.words)
        let sentences = select(.sentence, limit: limits.sentences, newLimit: limits.newSentences, introduced: introducedToday.sentences)
        let rank = Dictionary(bookOrder.enumerated().map { ($1, $0) }, uniquingKeysWith: { first, _ in first })
        func group(_ item: Item) -> Int {
            item.bookID.flatMap { rank[$0] } ?? bookOrder.count
        }
        var result: [String] = []
        for index in 0 ... bookOrder.count {
            result += words.filter { group($0) == index }.map(\.id)
            result += sentences.filter { group($0) == index }.map(\.id)
        }
        return result
    }
}

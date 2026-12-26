import Foundation

// FSRS-6 scheduler (port of open-spaced-repetition/py-fsrs v6.3.4 fsrs/scheduler.py, MIT licence,
// (c) Open Spaced Repetition), default parameters, no optimisation, no fuzz.
// Pure logic, Foundation only. All times are minutes on one free clock (the host converts Date with
// `JerreaderFSRS.minutes(from:)`). Sections: 2.10.0 SPEC 5 "复习间隔换成 FSRS".

public enum JerreaderFSRSState: String, Equatable, Sendable {
    case learning, review, relearning
}

/// App grades: 不认识 = Again, 模糊 = Hard, 认识 = Good. Easy is never used by the app.
public enum JerreaderFSRSGrade: String, Equatable, Sendable {
    case unknown, fuzzy, known
    public var rating: Int {
        switch self {
        case .unknown: return 1
        case .fuzzy: return 2
        case .known: return 3
        }
    }
}

public struct JerreaderFSRSCard: Equatable, Sendable {
    public var state: JerreaderFSRSState
    /// Learning / relearning step index; nil in review state.
    public var step: Int?
    /// nil until the first review.
    public var stability: Double?
    public var difficulty: Double?
    public var dueAtMinutes: Double
    public var lastReviewAtMinutes: Double?

    public init(state: JerreaderFSRSState, step: Int?, stability: Double?, difficulty: Double?,
                dueAtMinutes: Double, lastReviewAtMinutes: Double?) {
        self.state = state
        self.step = step
        self.stability = stability
        self.difficulty = difficulty
        self.dueAtMinutes = dueAtMinutes
        self.lastReviewAtMinutes = lastReviewAtMinutes
    }

    /// A never-reviewed card (learning state, step 0, no memory state).
    public static func new(atMinutes: Double = 0) -> JerreaderFSRSCard {
        JerreaderFSRSCard(state: .learning, step: 0, stability: nil, difficulty: nil,
                          dueAtMinutes: atMinutes, lastReviewAtMinutes: nil)
    }

    /// Minutes between the last review and the due time (nil before the first review).
    public var intervalMinutes: Double? {
        lastReviewAtMinutes.map { dueAtMinutes - $0 }
    }
}

public struct JerreaderFSRSScheduler: Sendable {
    public static let defaultParameters: [Double] = [
        0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796,
        1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542,
    ]
    public static let stabilityMin = 0.001
    public static let minutesPerDay = 1440.0

    /// The app's configuration: one 10-minute learning step and one 10-minute relearning step.
    public static let app = JerreaderFSRSScheduler(learningStepsMinutes: [10], relearningStepsMinutes: [10])
    /// py-fsrs library defaults (learning 1 and 10 minutes, relearning 10); used by the official test vectors.
    public static let libraryDefault = JerreaderFSRSScheduler(learningStepsMinutes: [1, 10], relearningStepsMinutes: [10])

    public let w: [Double]
    public let learningStepsMinutes: [Double]
    public let relearningStepsMinutes: [Double]
    public let desiredRetention: Double
    public let maximumIntervalDays: Int
    let decay: Double
    let factor: Double

    public init(learningStepsMinutes: [Double], relearningStepsMinutes: [Double],
                desiredRetention: Double = 0.9, maximumIntervalDays: Int = 36500,
                parameters: [Double] = JerreaderFSRSScheduler.defaultParameters) {
        self.w = parameters
        self.learningStepsMinutes = learningStepsMinutes
        self.relearningStepsMinutes = relearningStepsMinutes
        self.desiredRetention = desiredRetention
        self.maximumIntervalDays = maximumIntervalDays
        self.decay = -parameters[20]
        self.factor = pow(0.9, 1 / (-parameters[20])) - 1
    }

    public static func minutes(from date: Date) -> Double { date.timeIntervalSince1970 / 60 }
    public static func date(fromMinutes m: Double) -> Date { Date(timeIntervalSince1970: m * 60) }

    // MARK: formulas

    public func retrievability(stability: Double, elapsedDays: Int) -> Double {
        pow(1 + factor * Double(max(0, elapsedDays)) / stability, decay)
    }

    public func initialStability(rating: Int) -> Double { max(w[rating - 1], Self.stabilityMin) }

    public func initialDifficulty(rating: Int, clamped: Bool = true) -> Double {
        let d = w[4] - exp(w[5] * Double(rating - 1)) + 1
        return clamped ? min(max(d, 1), 10) : d
    }

    /// Whole days, half up (the reference rounds half to even; no fixture value is near .5).
    public func nextIntervalDays(stability: Double) -> Int {
        let x = (stability / factor) * (pow(desiredRetention, 1 / decay) - 1)
        let r = Int(x.rounded())
        return min(max(r, 1), maximumIntervalDays)
    }

    func shortTermStability(_ s: Double, rating: Int) -> Double {
        var inc = exp(w[17] * (Double(rating) - 3 + w[18])) * pow(s, -w[19])
        if rating >= 2 { inc = max(inc, 1) }
        return max(s * inc, Self.stabilityMin)
    }

    func nextDifficulty(_ d: Double, rating: Int) -> Double {
        let arg1 = initialDifficulty(rating: 4, clamped: false)
        let delta = -(w[6] * Double(rating - 3))
        let arg2 = d + (10 - d) * delta / 9
        let nd = w[7] * arg1 + (1 - w[7]) * arg2
        return min(max(nd, 1), 10)
    }

    func nextStability(d: Double, s: Double, r: Double, rating: Int) -> Double {
        let ns: Double
        if rating == 1 {
            let longT = w[11] * pow(d, -w[12]) * (pow(s + 1, w[13]) - 1) * exp((1 - r) * w[14])
            let shortT = s / exp(w[17] * w[18])
            ns = min(longT, shortT)
        } else {
            let hp = rating == 2 ? w[15] : 1
            let eb = rating == 4 ? w[16] : 1
            ns = s * (1 + exp(w[8]) * (11 - d) * pow(s, -w[9]) * (exp((1 - r) * w[10]) - 1) * hp * eb)
        }
        return max(ns, Self.stabilityMin)
    }

    // MARK: one review

    public func review(_ card: JerreaderFSRSCard, grade: JerreaderFSRSGrade, atMinutes t: Double) -> JerreaderFSRSCard {
        review(card, rating: grade.rating, atMinutes: t)
    }

    /// rating 1 Again, 2 Hard, 3 Good, 4 Easy. Returns the card after the review (due = t + interval).
    public func review(_ card: JerreaderFSRSCard, rating: Int, atMinutes t: Double) -> JerreaderFSRSCard {
        var c = card
        let days: Int? = c.lastReviewAtMinutes.map { Int(floor((t - $0) / Self.minutesPerDay)) }
        let day = Self.minutesPerDay

        func updateSD() {
            if c.stability == nil || c.difficulty == nil {
                c.stability = initialStability(rating: rating)
                c.difficulty = initialDifficulty(rating: rating)
            } else if let d = days, d < 1 {
                c.stability = shortTermStability(c.stability!, rating: rating)
                c.difficulty = nextDifficulty(c.difficulty!, rating: rating)
            } else {
                let r = retrievability(stability: c.stability!, elapsedDays: days ?? 0)
                c.stability = nextStability(d: c.difficulty!, s: c.stability!, r: r, rating: rating)
                c.difficulty = nextDifficulty(c.difficulty!, rating: rating)
            }
        }
        func toReview() -> Double {
            c.state = .review
            c.step = nil
            return Double(nextIntervalDays(stability: c.stability!)) * day
        }
        func stepsBranch(_ steps: [Double]) -> Double {
            let step = c.step ?? 0
            if steps.isEmpty || (step >= steps.count && rating >= 2) { return toReview() }
            switch rating {
            case 1:
                c.step = 0
                return steps[0]
            case 2:
                if step == 0 && steps.count == 1 { return steps[0] * 1.5 }
                if step == 0 && steps.count >= 2 { return (steps[0] + steps[1]) / 2 }
                return steps[step]
            case 3:
                if step + 1 == steps.count { return toReview() }
                c.step = step + 1
                return steps[step + 1]
            default:
                return toReview()
            }
        }

        let interval: Double
        switch c.state {
        case .learning:
            updateSD()
            interval = stepsBranch(learningStepsMinutes)
        case .review:
            if let d = days, d < 1 {
                c.stability = shortTermStability(c.stability!, rating: rating)
            } else {
                let r = retrievability(stability: c.stability!, elapsedDays: days ?? 0)
                c.stability = nextStability(d: c.difficulty!, s: c.stability!, r: r, rating: rating)
            }
            c.difficulty = nextDifficulty(c.difficulty!, rating: rating)
            if rating == 1 && !relearningStepsMinutes.isEmpty {
                c.state = .relearning
                c.step = 0
                interval = relearningStepsMinutes[0]
            } else {
                interval = Double(nextIntervalDays(stability: c.stability!)) * day
            }
        case .relearning:
            updateSD()
            interval = stepsBranch(relearningStepsMinutes)
        }
        c.dueAtMinutes = t + interval
        c.lastReviewAtMinutes = t
        return c
    }

    // MARK: old WordReviewState conversion

    public static let legacyLadderDays: [Double] = [1, 3, 7, 14, 30, 60]

    /// Old record (step 0...5 of the 1/3/7/14/30/60 ladder, dueAt, answers) -> FSRS review card, no rescheduling.
    /// nil when the word was never answered (it starts as a new card). The step is clamped into 0...5 first.
    /// difficulty = initial difficulty of Hard (rating 2); last review = the latest answer; due unchanged.
    public func convertLegacy(step: Int, answerCount: Int, lastAnswerAtMinutes: Double?, dueAtMinutes: Double?) -> JerreaderFSRSCard? {
        guard answerCount > 0, let last = lastAnswerAtMinutes, let due = dueAtMinutes else { return nil }
        let cs = min(max(step, 0), Self.legacyLadderDays.count - 1)
        return JerreaderFSRSCard(state: .review, step: nil, stability: Self.legacyLadderDays[cs],
                                 difficulty: initialDifficulty(rating: 2), dueAtMinutes: due, lastReviewAtMinutes: last)
    }
}

/// A reveal freezes all three decisions. A slow answer moves the clock origin,
/// never the chosen interval (even across an elapsed-day boundary).
struct ReviewForecast: Sendable {
    private let choices: [JerreaderFSRSGrade: JerreaderFSRSCard]
    private let point: Double
    let original: JerreaderFSRSCard?

    init(_ card: JerreaderFSRSCard?, atMinutes now: Double) {
        original = card
        point = now
        let start = card ?? .new(atMinutes: now)
        choices = Dictionary(uniqueKeysWithValues: [JerreaderFSRSGrade.unknown, .fuzzy, .known].map {
            ($0, JerreaderFSRSScheduler.app.review(start, grade: $0, atMinutes: now))
        })
    }

    func answer(_ grade: JerreaderFSRSGrade, atMinutes now: Double) -> JerreaderFSRSCard {
        var result = choices[grade]!
        result.dueAtMinutes = now + (result.dueAtMinutes - point)
        result.lastReviewAtMinutes = now
        return result
    }

    func label(_ grade: JerreaderFSRSGrade) -> String {
        Self.intervalLabel(minutes: Int((choices[grade]!.dueAtMinutes - point).rounded()))
    }

    // Keep non-integral months in days rather than rounding off a due day.
    static func intervalLabel(minutes: Int) -> String {
        for (unit, name) in [(43200, "个月"), (1440, "天"), (60, "小时")] where minutes >= unit && minutes % unit == 0 {
            return "\(minutes / unit) \(name)后"
        }
        return "\(minutes) 分钟后"
    }
}

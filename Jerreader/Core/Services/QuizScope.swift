import Foundation

// 2.10.0 (R3 batch 3): which items a quiz set is made from. The same keys as
// Android (host decision 12-10): scope.source = all | book | recent7 | favorites,
// bookId, kinds (word, grammar), levels (N5..N1, exam tags), states (new,
// learning, due). A payload without `scope` is today's recommendation.
// Foundation only, so the host tests compile it alone.

struct QuizScope: Equatable, Sendable {
    enum Source: String, Sendable { case all, book, recent7, favorites }

    var source: Source = .all
    var bookId: String?
    var kinds: [String] = []
    var levels: [String] = []
    var states: [String] = []
    var recent = false
    var language: String?
    var questionType: String?

    /// Nothing narrowed: today's recommendation.
    var isRecommendation: Bool { source == .all && bookId == nil && !recent && language == nil && questionType == nil && kinds.isEmpty && levels.isEmpty && states.isEmpty }

    init(source: Source = .all, bookId: String? = nil, kinds: [String] = [], levels: [String] = [], states: [String] = [],
         recent: Bool = false, language: String? = nil, questionType: String? = nil) {
        self.source = source
        self.bookId = bookId
        self.kinds = kinds
        self.levels = levels
        self.states = states
        self.recent = recent
        self.language = language
        self.questionType = questionType
    }

    /// From the payload's `scope` object; nil when there is none.
    init?(payload: [String: Any]) {
        guard let object = payload["scope"] as? [String: Any] else { return nil }
        source = (object["source"] as? String).flatMap(Source.init(rawValue:)) ?? .all
        recent = object["recent"] as? Bool ?? false
        language = object["language"] as? String
        questionType = object["type"] as? String
        bookId = object["bookId"] as? String
        kinds = (object["kinds"] as? [String]) ?? []
        levels = (object["levels"] as? [String]) ?? []
        states = (object["states"] as? [String]) ?? []
    }

    var json: JerreaderJSONValue {
        var fields: [String: JerreaderJSONValue] = ["source": .string(source.rawValue)]
        if recent { fields["recent"] = .bool(true) }
        if let language { fields["language"] = .string(language) }
        if let questionType { fields["type"] = .string(questionType) }
        if let bookId { fields["bookId"] = .string(bookId) }
        fields["kinds"] = .array(kinds.map { .string($0) })
        fields["levels"] = .array(levels.map { .string($0) })
        fields["states"] = .array(states.map { .string($0) })
        return .object(fields)
    }

    /// What one item is, for the filter.
    struct Facts: Sendable {
        var kind: String
        var level: String?
        var bookIds: Set<String>
        var lastSeen: Date
        var isFavorite: Bool
        /// "new" (never answered), "learning" or "review" (answered; "due" asks for dueAt <= now).
        var state: String
        var dueAt: Date?
    }

    func admits(_ facts: Facts, now: Date) -> Bool {
        if let bookId, bookId.isEmpty || !facts.bookIds.contains(bookId) { return false }
        if !kinds.isEmpty, !kinds.contains(facts.kind) { return false }
        if !levels.isEmpty, !(facts.level.map { levels.contains($0) } ?? false) { return false }
        switch source {
        case .all: break
        case .book: if bookId == nil { return false }
        case .recent7: if facts.lastSeen < now.addingTimeInterval(-7 * 86_400) { return false }
        case .favorites: if !facts.isFavorite { return false }
        }
        if !states.isEmpty {
            let due = (facts.dueAt.map { $0 <= now } ?? false) && facts.state != "new"
            let matches = states.contains { wanted in
                switch wanted {
                case "new": return facts.state == "new"
                case "due": return due
                case "learning": return facts.state == "learning" || facts.state == "relearning"
                default: return facts.state == wanted
                }
            }
            if !matches { return false }
        }
        return true
    }
}

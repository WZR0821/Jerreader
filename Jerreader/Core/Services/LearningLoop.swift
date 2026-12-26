import Foundation

/// Local decisions shared with Android. No record is scheduled until the reader confirms the selection.
enum LearningLoop {
    static let local = "本机练习，不花钱"
    static let ai = "AI 出题，会用你的密钥"

    static func week(_ ago: Int, delta: Int, oldest: Int) -> Int {
        min(max(0, oldest), max(0, ago + delta))
    }

    static func showWeakest(_ distinctMistakes: Int) -> Bool { distinctMistakes >= 4 }
    static func batchSize(_ count: Int) -> Int { min(count, 50) }

    static func horizontal(x: Double, y: Double) -> Bool { abs(x) > 12 && abs(x) >= abs(y) * 1.5 }

    /// 1 = known, -1 = unknown, 0 = return to the deck.
    static func swipe(open: Bool, x: Double, y: Double, velocity: Double) -> Int {
        guard open, horizontal(x: x, y: y),
              abs(x) > 80 || (abs(x) > 20 && abs(velocity) > 800 && velocity * x > 0) else { return 0 }
        return x > 0 ? 1 : -1
    }

    static func target(correct: Bool, hint: Bool, selected: Bool, kind: String) -> String {
        guard selected, !correct || hint else { return "" }
        return kind == "w" ? "word" : "sentence"
    }

    static func undoable(milliseconds: Int) -> Bool { (0..<5000).contains(milliseconds) }

    static func matches(book: String, books: Set<String>, kind: String, want: String, filter: String,
                        due: Bool, learning: Bool) -> Bool {
        (book.isEmpty || books.contains(book)) && (want.isEmpty || kind == want) &&
            (filter == "all" || filter == "due" && due || filter == "learning" && learning)
    }

    static func detail(_ kind: String) -> String {
        switch kind { case "w": return "word"; case "g": return "grammar"; default: return "question" }
    }

    static func mapAction(saved: Bool) -> String { saved ? "词语详情" : "加入生词本" }

    static func next(wrong: Int, due: Int, book: Bool) -> String {
        if wrong > 0 { return "retry" }
        if due > 0 { return "review" }
        return book ? "read" : ""
    }

    static func relookup(known: Bool, rescheduled: Bool) -> String {
        known && rescheduled ? "之前标了已掌握，已排回今天" : ""
    }

    /// Permutation maps displayed positions to the old indices. Preserve examples and explanations.
    static func retry(_ payload: JerreaderJSONValue, shuffle: [Int]? = nil) -> JerreaderJSONValue? {
        guard var fields = payload.objectValue else { return nil }
        let key = fields["parts"] == nil ? "options" : "parts"
        guard let items = fields[key]?.arrayValue, items.count > 1 else { return nil }
        let original = Array(items.indices)
        var permutation = shuffle ?? original.shuffled()
        guard permutation.sorted() == original else { return nil }
        if permutation == original { permutation.reverse() }
        fields[key] = .array(permutation.map { items[$0] })
        if key == "parts" {
            guard let order = fields["order"]?.arrayValue else { return nil }
            let indices = order.compactMap { value -> Int? in
                guard case .int(let index) = value else { return nil }
                return permutation.firstIndex(of: index)
            }
            guard order.count == original.count, indices.sorted() == original else { return nil }
            fields["order"] = .array(indices.map { .int($0) })
        } else {
            guard case .int(let answer) = fields["answer"], let index = permutation.firstIndex(of: answer) else { return nil }
            fields["answer"] = .int(index)
        }
        return .object(fields)
    }
}

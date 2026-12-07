import CryptoKit
import Foundation

/// 2.7.0 出处 rules (docs/SPEC_2.7.0.md §2.1) shared with Android; the cases are
/// in shared/parity/word_encounter.json. Pure values, no SwiftData.
enum WordEncounterRules {
    /// Encounters kept per word.
    static let cap = 30

    /// Lowercase hex SHA-256 of `lookupKey|bookId|pageIndex|sentence`: absent
    /// values are empty, the sentence is NFC with every white-space
    /// character removed.
    static func key(lookupKey: String, bookID: String?, pageIndex: Int?, sentence: String?) -> String {
        let text = (sentence ?? "").precomposedStringWithCanonicalMapping.filter { !$0.isWhitespace }
        let joined = [lookupKey, bookID ?? "", pageIndex.map(String.init) ?? "", text].joined(separator: "|")
        return SHA256.hash(data: Data(joined.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    struct Entry: Equatable, Sendable {
        var id: String
        var bookID: String? = nil
        var lastSeenAtMs: Int64 = 0
        var firstSeenAtMs: Int64 = 0
    }

    static func milliseconds(_ date: Date) -> Int64 {
        Int64((date.timeIntervalSince1970 * 1000).rounded())
    }

    /// The ids to keep, sorted ascending. Over `cap` the first encounter (the smallest
    /// (firstSeenAt, id)) is always kept, and among the rest the smallest
    /// (lastSeenAt, firstSeenAt, id) go first.
    static func pruned(_ entries: [Entry], cap: Int = WordEncounterRules.cap) -> [String] {
        guard entries.count > cap else { return entries.map(\.id).sorted() }
        guard cap > 0, let first = entries.min(by: { firstEarlier($0, $1) }) else { return [] }
        let rest = entries.filter { $0.id != first.id }
            .sorted { newer($0, than: $1) }
            .prefix(cap - 1)
        return ([first.id] + rest.map(\.id)).sorted()
    }

    /// The ids `pruned` removes, in input order.
    static func overflow(_ entries: [Entry], cap: Int = WordEncounterRules.cap) -> [String] {
        let kept = Set(pruned(entries, cap: cap))
        return entries.map(\.id).filter { !kept.contains($0) }
    }

    /// Which encounter a review card shows: the word's encounters, in the filter
    /// book if it has any there, by (firstSeenAt, id); index `answers` mod count.
    static func rotate(_ entries: [Entry], bookID: String? = nil, answers: Int) -> String? {
        var pool = entries
        if let bookID {
            let inBook = entries.filter { $0.bookID == bookID }
            if !inBook.isEmpty { pool = inBook }
        }
        guard !pool.isEmpty else { return nil }
        pool.sort { firstEarlier($0, $1) }
        return pool[max(answers, 0) % pool.count].id
    }

    /// The best encounter: in the filter book if any, else among all; the
    /// greatest (lastSeenAt, id).
    static func best(_ entries: [Entry], bookID: String? = nil) -> String? {
        var pool = entries
        if let bookID {
            let inBook = entries.filter { $0.bookID == bookID }
            if !inBook.isEmpty { pool = inBook }
        }
        return pool.max { a, b in
            a.lastSeenAtMs == b.lastSeenAtMs ? a.id < b.id : a.lastSeenAtMs < b.lastSeenAtMs
        }?.id
    }

    /// A word belongs to a book when any encounter is in it, or the word's
    /// legacy `sourceBookID` is that book.
    static func belongs(bookID: String, legacySourceBookID: String?, encounterBookIDs: [String?]) -> Bool {
        legacySourceBookID == bookID || encounterBookIDs.contains { $0 == bookID }
    }

    private static func firstEarlier(_ a: Entry, _ b: Entry) -> Bool {
        a.firstSeenAtMs == b.firstSeenAtMs ? a.id < b.id : a.firstSeenAtMs < b.firstSeenAtMs
    }

    private static func newer(_ a: Entry, than b: Entry) -> Bool {
        if a.lastSeenAtMs != b.lastSeenAtMs { return a.lastSeenAtMs > b.lastSeenAtMs }
        if a.firstSeenAtMs != b.firstSeenAtMs { return a.firstSeenAtMs > b.firstSeenAtMs }
        return a.id > b.id
    }
}

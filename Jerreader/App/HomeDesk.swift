import Foundation

/// A desk selection is transient. Never update a book's reading timestamp for
/// pulling it out, swiping on the desk or following a search result.
struct HomeDesk {
    struct Volume: Decodable, Equatable, Sendable {
        let id: String
        let opened: Int64
        let progress: Double
        let imported: Int64
        var finished: Bool { (progress * 100).rounded() >= 100 }
        var button: String { finished ? "打开" : opened > 0 ? "接着读" : "开始读" }
    }
    struct Line: Decodable, Sendable {
        let id: String
        let key: String
        let time: Int64
        let origin: String
        let demo: Bool
    }

    let current: Volume?
    let recent: [String]
    let button: String

    init(_ books: [Volume], selected: String? = nil, loading: Bool = false) {
        let opened = books.filter { $0.opened > 0 }.sorted {
            if $0.opened != $1.opened { return $0.opened > $1.opened }
            return $0.id < $1.id
        }
        current = selected.flatMap { id in books.first { $0.id == id } } ?? opened.first
            ?? books.max { $0.imported == $1.imported ? $0.id > $1.id : $0.imported < $1.imported }
        recent = Array(opened.lazy.filter { !$0.finished }.prefix(8).map(\.id))
        button = current?.button ?? (loading ? "" : "导入书籍")
    }

    /// Take the successor from the old reading order before removing the book.
    var successor: String? {
        guard let next = neighbor(1), next != current?.id else { return nil }
        return next
    }

    func neighbor(_ step: Int) -> String? {
        guard !recent.isEmpty else { return nil }
        guard let index = recent.firstIndex(where: { $0 == current?.id }) else {
            return step > 0 ? recent.first : recent.last
        }
        return recent[(index + step % recent.count + recent.count) % recent.count]
    }

    func sentence(_ lines: [Line], history: Bool) -> String? {
        guard history, let current, current.opened > 0 else { return nil }
        return lines.lazy.filter { $0.id == current.id && $0.origin != "page" && !$0.demo }
            .max { $0.time == $1.time ? $0.key > $1.key : $0.time < $1.time }?.key
    }
}

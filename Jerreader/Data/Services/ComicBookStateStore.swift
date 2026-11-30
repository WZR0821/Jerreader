import CoreGraphics
import Foundation

/// A rectangle in unit coordinates of a page (0…1, origin top-left).
struct ComicUnitRect: Codable, Equatable, Hashable, Sendable {
    let x: Double
    let y: Double
    let width: Double
    let height: Double

    init(_ rect: CGRect) {
        x = Double(rect.minX)
        y = Double(rect.minY)
        width = Double(rect.width)
        height = Double(rect.height)
    }

    var rect: CGRect {
        CGRect(x: x, y: y, width: width, height: height)
    }

    /// Whether two boxes are the same block found twice (IoU >= 0.5).
    func matches(_ other: CGRect) -> Bool {
        let own = rect
        let intersection = own.intersection(other)
        guard !intersection.isNull, intersection.width > 0, intersection.height > 0 else { return false }
        let inter = intersection.width * intersection.height
        let union = own.width * own.height + other.width * other.height - inter
        guard union > 0 else { return false }
        return inter / union >= 0.5
    }
}

/// What the reader taught Jerreader about one comic (2.2.0): the page
/// direction they chose, the boxes they said are not text, and readings they
/// corrected. Kept in the app's own Application Support, never in the book.
struct ComicBookState: Codable, Equatable, Sendable {
    struct Correction: Codable, Equatable, Sendable {
        let bounds: ComicUnitRect
        let text: String
    }

    var directionOverride: ComicReadingDirection?
    /// Page index (as a string key) → boxes that are not text.
    var notText: [String: [ComicUnitRect]] = [:]
    /// Page index (as a string key) → corrected readings.
    var corrections: [String: [Correction]] = [:]

    var hasLearnedChanges: Bool {
        notText.values.contains { !$0.isEmpty } || corrections.values.contains { !$0.isEmpty }
    }

    func isNotText(page: Int, bounds: CGRect) -> Bool {
        notText[String(page)]?.contains { $0.matches(bounds) } ?? false
    }

    func correction(page: Int, bounds: CGRect) -> String? {
        corrections[String(page)]?.last { $0.bounds.matches(bounds) }?.text
    }
}

@MainActor
final class ComicBookStateStore {
    static let shared = ComicBookStateStore()

    private let fileManager: FileManager
    private let rootDirectoryURL: URL?
    private var cache: [UUID: ComicBookState] = [:]

    init(fileManager: FileManager = .default, rootDirectoryURL: URL? = nil) {
        self.fileManager = fileManager
        self.rootDirectoryURL = rootDirectoryURL
    }

    func state(for bookID: UUID) -> ComicBookState {
        if let cached = cache[bookID] { return cached }
        var state = ComicBookState()
        if let url = fileURL(for: bookID),
           let data = try? Data(contentsOf: url),
           let decoded = try? JSONDecoder().decode(ComicBookState.self, from: data) {
            state = decoded
        }
        cache[bookID] = state
        return state
    }

    func update(_ bookID: UUID, _ change: (inout ComicBookState) -> Void) {
        var state = state(for: bookID)
        change(&state)
        cache[bookID] = state
        guard let url = fileURL(for: bookID),
              let data = try? JSONEncoder().encode(state)
        else { return }
        try? data.write(to: url, options: .atomic)
    }

    func remove(_ bookID: UUID) {
        cache[bookID] = nil
        if let url = fileURL(for: bookID) {
            try? fileManager.removeItem(at: url)
        }
    }

    private func fileURL(for bookID: UUID) -> URL? {
        let root: URL
        if let rootDirectoryURL {
            root = rootDirectoryURL
        } else {
            guard let support = try? fileManager.url(
                for: .applicationSupportDirectory,
                in: .userDomainMask,
                appropriateFor: nil,
                create: true
            ) else { return nil }
            root = support.appendingPathComponent("Jerreader", isDirectory: true)
        }
        let directory = root.appendingPathComponent("ComicState", isDirectory: true)
        try? fileManager.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory.appendingPathComponent("\(bookID.uuidString.lowercased()).json", isDirectory: false)
    }
}

/// App-wide comic reading switches, in UserDefaults.
enum ComicReaderDefaults {
    /// Read every balloon of a page as it opens, so a tap answers at once
    /// and the neighbouring balloons are known as context. On the device only.
    static let prescanKey = "reader.comic.prescanBalloons"
    /// Outline the balloons the scan found.
    static let markersKey = "reader.comic.showBalloonMarkers"

    static var prescansBalloons: Bool {
        UserDefaults.standard.object(forKey: prescanKey) as? Bool ?? true
    }

    static var showsBalloonMarkers: Bool {
        UserDefaults.standard.object(forKey: markersKey) as? Bool ?? false
    }
}

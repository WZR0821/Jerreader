import Foundation
import Observation

/// The 小说/非虚构 choice of one open book: it shapes the AI reading lens and
/// is picked in the AI 解读 sheet. Mirrors the Android ReaderActivity.
@MainActor
@Observable
final class ReaderCompanionModel {
    let bookID: String
    private(set) var mode: ReadingCompanionMode

    @ObservationIgnored private let defaults: UserDefaults

    init(bookID: UUID, defaults: UserDefaults = .standard) {
        self.bookID = bookID.uuidString
        self.defaults = defaults
        mode = ReadingCompanionMode.from(
            storageID: defaults.string(forKey: Self.modeKey(bookID.uuidString))
        )
    }

    /// The mode belongs to the book: a novel and an essay collection read differently.
    func setMode(_ newMode: ReadingCompanionMode) {
        guard newMode != mode else { return }
        mode = newMode
        defaults.set(newMode.rawValue, forKey: Self.modeKey(bookID))
    }

    private static func modeKey(_ bookID: String) -> String {
        "jerreader.readerCompanion.mode.\(bookID)"
    }
}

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

    init(x: Double, y: Double, width: Double, height: Double) {
        self.x = x
        self.y = y
        self.width = width
        self.height = height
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

    func matches(_ other: ComicUnitRect) -> Bool {
        overlapRatio(with: other) >= ComicBookState.strongOverlap
    }

    /// Intersection over union with another box; 0 when they do not overlap.
    func overlapRatio(with other: ComicUnitRect) -> Double {
        let left = max(x, other.x)
        let top = max(y, other.y)
        let right = min(x + width, other.x + other.width)
        let bottom = min(y + height, other.y + other.height)
        guard right > left, bottom > top else { return 0 }
        let inter = (right - left) * (bottom - top)
        let union = width * height + other.width * other.height - inter
        guard union > 0 else { return 0 }
        return inter / union
    }

    /// A box a page can hold: finite, not empty, on the page give or take a sliver.
    var isPlausibleOnPage: Bool {
        guard [x, y, width, height].allSatisfy(\.isFinite), width > 0, height > 0 else { return false }
        return x >= -0.05 && y >= -0.05 && x + width <= 1.05 && y + height <= 1.05
    }
}

/// What the reader taught Jerreader about one comic (2.2.0): the page
/// direction they chose, the boxes they said are not text, and readings they
/// corrected. Kept in the app's own Application Support, never in the book.
struct ComicBookState: Codable, Equatable, Sendable {
    struct Correction: Codable, Equatable, Hashable, Sendable {
        let bounds: ComicUnitRect
        let text: String
        /// What was read off the page before the first correction (2.2.2).
        /// With the page and the overlap it finds the correction again after
        /// the block finder changes and draws the box a little differently.
        var recognized: String? = nil
        /// When the reader made it, in milliseconds since 1970 (2.2.2); nil
        /// in records written before. A restore keeps the newer of two.
        var updatedAtMillis: Int64? = nil

        /// The same correction as made, whatever fingerprint it was kept
        /// with (a correction of a corrected block keeps the first one).
        func isSameEdit(as other: Correction) -> Bool {
            bounds == other.bounds && text == other.text && updatedAtMillis == other.updatedAtMillis
        }
    }

    var directionOverride: ComicReadingDirection?
    /// Page index (as a string key) → boxes that are not text.
    var notText: [String: [ComicUnitRect]] = [:]
    /// Page index (as a string key) → corrected readings.
    var corrections: [String: [Correction]] = [:]
    /// When this state was last saved, in milliseconds since 1970 (2.2.2).
    var updatedAtMillis: Int64?

    var hasLearnedChanges: Bool {
        notText.values.contains { !$0.isEmpty } || corrections.values.contains { !$0.isEmpty }
    }

    /// Nothing learned and no direction chosen: nothing worth keeping.
    var isEmpty: Bool {
        !hasLearnedChanges && directionOverride == nil
    }

    func isNotText(page: Int, bounds: CGRect) -> Bool {
        notText[String(page)]?.contains { $0.matches(bounds) } ?? false
    }

    /// The reader's correction of a block, if exactly one kept correction is
    /// it: the same box (IoU >= 0.5), or else the same reading on an
    /// overlapping box. Several such candidates apply none and keep all.
    func correction(page: Int, bounds: CGRect, recognized: String? = nil) -> String? {
        guard case let .unique(index) = correctionMatch(
            page: page,
            bounds: ComicUnitRect(bounds),
            recognized: recognized
        ) else { return nil }
        return corrections[String(page)]?[index].text
    }
}

/// How a block read off a page finds the reader's correction (2.2.2).
enum ComicCorrectionMatch: Equatable, Sendable {
    case none
    case unique(index: Int)
    /// Several kept corrections could be this block; none applies and none is dropped.
    case ambiguous
}

extension ComicBookState {
    /// The same block found twice.
    static let strongOverlap = 0.5
    /// Enough overlap for a box drawn by a newer block finder, when the
    /// reading under it is the same.
    static let weakOverlap = 0.1

    private enum CodingKeys: String, CodingKey {
        case directionOverride, notText, corrections, updatedAtMillis
    }

    /// Fields this build does not know are ignored, and a direction it does
    /// not know reads as none, so a newer file or Android's still opens.
    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        directionOverride = try? container.decodeIfPresent(ComicReadingDirection.self, forKey: .directionOverride)
        notText = try container.decodeIfPresent([String: [ComicUnitRect]].self, forKey: .notText) ?? [:]
        corrections = try container.decodeIfPresent([String: [Correction]].self, forKey: .corrections) ?? [:]
        updatedAtMillis = try container.decodeIfPresent(Int64.self, forKey: .updatedAtMillis)
    }

    func encode(to encoder: any Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encodeIfPresent(directionOverride, forKey: .directionOverride)
        try container.encode(notText, forKey: .notText)
        try container.encode(corrections, forKey: .corrections)
        try container.encodeIfPresent(updatedAtMillis, forKey: .updatedAtMillis)
    }

    /// A reading folded for comparison: compatibility forms, case, spaces
    /// and punctuation set aside. Nil when nothing is left.
    static func fingerprint(_ text: String?) -> String? {
        guard let text else { return nil }
        let folded = text.precomposedStringWithCompatibilityMapping.lowercased()
        let ignored = CharacterSet.whitespacesAndNewlines.union(.punctuationCharacters)
        let scalars = folded.unicodeScalars.filter { !ignored.contains($0) }
        let value = String(String.UnicodeScalarView(scalars))
        return value.isEmpty ? nil : value
    }

    func correctionMatch(page: Int, bounds: ComicUnitRect, recognized: String?) -> ComicCorrectionMatch {
        let items = corrections[String(page)] ?? []
        if let strong = items.indices.last(where: {
            items[$0].bounds.overlapRatio(with: bounds) >= Self.strongOverlap
        }) {
            return .unique(index: strong)
        }
        guard let wanted = Self.fingerprint(recognized) else { return .none }
        let weak = items.indices.filter {
            items[$0].bounds.overlapRatio(with: bounds) >= Self.weakOverlap
                && Self.fingerprint(items[$0].recognized) == wanted
        }
        switch weak.count {
        case 0: return .none
        case 1: return .unique(index: weak[0])
        default: return .ambiguous
        }
    }

    /// The kept corrections of `page` that `correction` takes the place of:
    /// those on the same box, or else the one the same reading finds.
    func replacedCorrectionIndices(page: Int, by correction: Correction) -> [Int] {
        let items = corrections[String(page)] ?? []
        let replaced = items.indices.filter {
            items[$0].bounds.overlapRatio(with: correction.bounds) >= Self.strongOverlap
        }
        guard replaced.isEmpty else { return replaced }
        if case let .unique(index) = correctionMatch(
            page: page,
            bounds: correction.bounds,
            recognized: correction.recognized
        ) {
            return [index]
        }
        return []
    }

    /// Whether `page` keeps `correction` as it was saved (2.6.0: what 撤销
    /// can still take back).
    func keeps(_ correction: Correction, page: Int) -> Bool {
        corrections[String(page)]?.contains { $0.isSameEdit(as: correction) } ?? false
    }

    /// The state with `edit` applied. Applying the same edit twice gives the
    /// same state as once, so a retried save never doubles a record.
    func applying(_ edit: ComicStateEdit) -> ComicBookState {
        var next = self
        switch edit {
        case let .markNotText(page, bounds):
            let key = String(page)
            var rects = next.notText[key] ?? []
            if !rects.contains(where: { $0.overlapRatio(with: bounds) >= Self.strongOverlap }) {
                rects.append(bounds)
            }
            next.notText[key] = rects
        case let .unmarkNotText(page, bounds):
            let key = String(page)
            var rects = next.notText[key] ?? []
            rects.removeAll { $0 == bounds }
            next.notText[key] = rects.isEmpty ? nil : rects
        case let .setCorrection(page, correction):
            let key = String(page)
            var items = next.corrections[key] ?? []
            let replaced = next.replacedCorrectionIndices(page: page, by: correction)
            // The first reading off the page stays the fingerprint, however
            // often the block is corrected again.
            let firstReading = replaced.compactMap { items[$0].recognized }.last ?? correction.recognized
            for index in replaced.sorted(by: >) {
                items.remove(at: index)
            }
            var kept = correction
            kept.recognized = firstReading
            items.append(kept)
            next.corrections[key] = items
        case let .revertCorrection(page, made, restoring):
            let key = String(page)
            var items = next.corrections[key] ?? []
            items.removeAll { $0.isSameEdit(as: made) }
            for item in restoring where !items.contains(item) {
                items.append(item)
            }
            next.corrections[key] = items.isEmpty ? nil : items
        case let .setDirectionOverride(direction):
            next.directionOverride = direction
        case .resetLearned:
            next.notText = [:]
            next.corrections = [:]
        case let .replace(state):
            next = state
        }
        return next
    }

    /// The learned content alone, for telling whether an edit changed anything.
    var withoutTimestamp: ComicBookState {
        var copy = self
        copy.updatedAtMillis = nil
        return copy
    }

    /// The state with its pages renumbered, for a book whose pages moved
    /// (a re-import). A page `map` cannot place keeps its number, so nothing
    /// is lost; records landing on one page are merged.
    func remappingPages(_ newPage: (Int) -> Int?) -> ComicBookState {
        var next = self
        next.notText = [:]
        next.corrections = [:]
        for key in notText.keys.sorted() {
            let rects = notText[key] ?? []
            guard let page = Int(key) else {
                next.notText[key, default: []].append(contentsOf: rects)
                continue
            }
            let target = newPage(page) ?? page
            for rect in rects {
                next = next.applying(.markNotText(page: target, bounds: rect))
            }
        }
        for key in corrections.keys.sorted() {
            var target = key
            if let page = Int(key) {
                target = String(newPage(page) ?? page)
            }
            next.corrections[target, default: []].append(contentsOf: corrections[key] ?? [])
        }
        return next
    }

    /// Why a state from outside (a backup) cannot be used; nil when it can.
    var validationProblem: String? {
        var count = 0
        for (key, rects) in notText {
            guard let page = Int(key), (0 ... 100_000).contains(page) else { return "页码无效" }
            guard rects.allSatisfy(\.isPlausibleOnPage) else { return "位置无效" }
            count += rects.count
        }
        for (key, items) in corrections {
            guard let page = Int(key), (0 ... 100_000).contains(page) else { return "页码无效" }
            for item in items {
                guard item.bounds.isPlausibleOnPage else { return "位置无效" }
                let text = item.text.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !text.isEmpty, item.text.count <= 4_000 else { return "原文修订内容无效" }
            }
            count += items.count
        }
        return count <= 20_000 ? nil : "记录过多"
    }

    /// Merges a state from a backup into this one, this device's (2.2.2).
    ///
    /// Marks and corrections only one side has are all kept. For a block both
    /// corrected differently, the newer wins when both say when they were
    /// made; otherwise this device's stays and the clash is counted. A
    /// correction that could be any of several kept ones is added beside
    /// them, never in their place.
    func mergingBackup(_ incoming: ComicBookState) -> (state: ComicBookState, report: ComicStateMergeReport) {
        var merged = self
        var report = ComicStateMergeReport()
        for (key, rects) in incoming.notText {
            guard let page = Int(key) else { continue }
            for rect in rects where !(merged.notText[key] ?? []).contains(where: { $0.matches(rect) }) {
                merged = merged.applying(.markNotText(page: page, bounds: rect))
                report.added += 1
            }
        }
        for (key, items) in incoming.corrections {
            guard let page = Int(key) else { continue }
            for item in items {
                switch merged.correctionMatch(page: page, bounds: item.bounds, recognized: item.recognized) {
                case .none:
                    merged.corrections[key, default: []].append(item)
                    report.added += 1
                case .ambiguous:
                    merged.corrections[key, default: []].append(item)
                    report.keptBoth += 1
                case let .unique(index):
                    let local = merged.corrections[key]![index]
                    guard local.text != item.text else { continue }
                    if let theirs = item.updatedAtMillis, let mine = local.updatedAtMillis, theirs > mine {
                        merged.corrections[key]![index] = item
                        report.tookBackup += 1
                    } else {
                        report.keptLocal += 1
                    }
                }
            }
        }
        if let theirs = incoming.directionOverride, theirs != merged.directionOverride {
            if merged.directionOverride == nil {
                merged.directionOverride = theirs
                report.added += 1
            } else if let backupTime = incoming.updatedAtMillis,
                      let localTime = updatedAtMillis,
                      backupTime > localTime
            {
                merged.directionOverride = theirs
                report.tookBackup += 1
            } else {
                report.keptLocal += 1
            }
        }
        report.changed = merged.withoutTimestamp != withoutTimestamp
        return (merged, report)
    }
}

/// What merging one book's backed-up state did (2.2.2).
struct ComicStateMergeReport: Equatable, Sendable {
    var added = 0
    var keptLocal = 0
    var tookBackup = 0
    var keptBoth = 0
    var changed = false
}

/// One change to what the reader taught Jerreader about a comic (2.2.2).
/// Each applies to the latest saved state, and twice is the same as once.
enum ComicStateEdit: Equatable, Sendable {
    case markNotText(page: Int, bounds: ComicUnitRect)
    /// Takes a 这不是字 back: the very box marked.
    case unmarkNotText(page: Int, bounds: ComicUnitRect)
    case setCorrection(page: Int, correction: ComicBookState.Correction)
    /// Takes a 原文修订 back (2.6.0): drops `made` and puts back the
    /// corrections it had replaced (none when the block had none).
    case revertCorrection(page: Int, made: ComicBookState.Correction, restoring: [ComicBookState.Correction])
    case setDirectionOverride(ComicReadingDirection?)
    case resetLearned
    case replace(ComicBookState)
}

/// Where a comic's state file stands (2.2.2).
enum ComicStateHealth: Equatable, Sendable {
    case healthy
    /// The file could not be read. Its bytes were kept beside it
    /// (`recoveryCopy`; nil when even that failed) and, until the reader's
    /// next saved change, the file itself is left as it is.
    case degraded(recoveryCopy: URL?)
}

/// The step of a save that failed; the state on disk and in memory is the
/// one from before.
enum ComicStateWriteStage: String, Equatable, Sendable {
    case directory
    case encoding
    case temporaryFile
    case replace
}

/// What saving an edit came to (2.2.2).
enum ComicStateCommitResult: Equatable, Sendable {
    /// On disk; this is the state now published.
    case saved(ComicBookState)
    /// Nothing changed on disk or in memory; the edit waits for a retry.
    case retryableFailure(ComicStateWriteStage)
    /// The file on disk cannot be read and could not be set aside, so it is
    /// not overwritten; nothing was saved.
    case corrupt

    var savedState: ComicBookState? {
        if case let .saved(state) = self { return state }
        return nil
    }

    var isSaved: Bool { savedState != nil }
}

/// The file operations a comic's state goes through, so tests can make
/// each step fail.
protocol ComicStateFileSystem: AnyObject {
    func fileExists(at url: URL) -> Bool
    func contents(of url: URL) throws -> Data
    func createDirectory(at url: URL) throws
    /// Writes the next state beside the real file and flushes it to storage.
    func writeTemporaryFile(_ data: Data, to url: URL) throws
    /// Puts `temporary` in place of `target` in one step (rename).
    func replaceItem(at target: URL, withTemporaryItemAt temporary: URL) throws
    /// Keeps an unreadable file's bytes for recovery.
    func writeRecoveryCopy(_ data: Data, to url: URL) throws
    func removeItem(at url: URL) throws
    func contentsOfDirectory(at url: URL) -> [URL]
}

final class ComicStateDiskFileSystem: ComicStateFileSystem {
    private let fileManager: FileManager

    init(fileManager: FileManager = .default) {
        self.fileManager = fileManager
    }

    func fileExists(at url: URL) -> Bool {
        fileManager.fileExists(atPath: url.path)
    }

    func contents(of url: URL) throws -> Data {
        try Data(contentsOf: url)
    }

    func createDirectory(at url: URL) throws {
        try fileManager.createDirectory(at: url, withIntermediateDirectories: true)
    }

    func writeTemporaryFile(_ data: Data, to url: URL) throws {
        try data.write(to: url)
        let handle = try FileHandle(forWritingTo: url)
        defer { try? handle.close() }
        try handle.synchronize()
    }

    func replaceItem(at target: URL, withTemporaryItemAt temporary: URL) throws {
        let status = temporary.withUnsafeFileSystemRepresentation { source in
            target.withUnsafeFileSystemRepresentation { destination in
                rename(source, destination)
            }
        }
        guard status == 0 else {
            throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO)
        }
    }

    func writeRecoveryCopy(_ data: Data, to url: URL) throws {
        try data.write(to: url, options: .withoutOverwriting)
    }

    func removeItem(at url: URL) throws {
        try fileManager.removeItem(at: url)
    }

    func contentsOfDirectory(at url: URL) -> [URL] {
        (try? fileManager.contentsOfDirectory(at: url, includingPropertiesForKeys: nil)) ?? []
    }
}

/// Each comic's learned state, one JSON file per book (2.2.0).
///
/// 2.2.2: a change is saved before it is believed. Edits of a book apply in
/// order to its latest saved state; the result is written to a temporary
/// file and renamed over the real one, and only then becomes what `state`
/// returns. A failed save leaves the file and the last good state as they
/// were and keeps the edit for `retryPending`. An unreadable file is copied
/// aside (`<book>.json.corrupt`) and left in place until the reader's next
/// saved change.
@MainActor
final class ComicBookStateStore {
    static let shared = ComicBookStateStore()

    private let fileManager: FileManager
    private let rootDirectoryURL: URL?
    private let fileSystem: any ComicStateFileSystem
    private let now: () -> Date
    private var cache: [UUID: ComicBookState] = [:]
    private var healthByBook: [UUID: ComicStateHealth] = [:]
    private var pending: [UUID: [ComicStateEdit]] = [:]

    init(
        fileManager: FileManager = .default,
        rootDirectoryURL: URL? = nil,
        fileSystem: (any ComicStateFileSystem)? = nil,
        now: @escaping () -> Date = { Date() }
    ) {
        self.fileManager = fileManager
        self.rootDirectoryURL = rootDirectoryURL
        self.fileSystem = fileSystem ?? ComicStateDiskFileSystem(fileManager: fileManager)
        self.now = now
    }

    // MARK: Reading

    /// The last state saved (or read) for the book; empty for a book with none.
    func state(for bookID: UUID) -> ComicBookState {
        if let cached = cache[bookID] { return cached }
        let loaded = load(bookID)
        cache[bookID] = loaded
        return loaded
    }

    func health(for bookID: UUID) -> ComicStateHealth {
        _ = state(for: bookID)
        return currentHealth(bookID)
    }

    /// Edits whose save failed, oldest first; the next commit or retry
    /// applies them first.
    func pendingEdits(for bookID: UUID) -> [ComicStateEdit] {
        pending[bookID] ?? []
    }

    /// The saved state with the pending edits applied: what the book will
    /// hold once they are saved.
    func projectedState(for bookID: UUID) -> ComicBookState {
        pendingEdits(for: bookID).reduce(state(for: bookID)) { $0.applying($1) }
    }

    /// The state to put in a backup: nil for a book with nothing learned or
    /// whose file cannot be read.
    func backupState(for bookID: UUID) -> ComicBookState? {
        let state = state(for: bookID)
        guard currentHealth(bookID) == .healthy, !state.isEmpty else { return nil }
        return state
    }

    /// The copies of the book's unreadable files kept for recovery.
    func recoveryCopies(for bookID: UUID) -> [URL] {
        guard let directory = directoryURL() else { return [] }
        let prefix = fileName(for: bookID) + ".corrupt"
        return fileSystem.contentsOfDirectory(at: directory)
            .filter { $0.lastPathComponent.hasPrefix(prefix) }
            .sorted { $0.lastPathComponent < $1.lastPathComponent }
    }

    // MARK: Saving

    @discardableResult
    func commit(_ edit: ComicStateEdit, for bookID: UUID, userInitiated: Bool = true) -> ComicStateCommitResult {
        commit([edit], for: bookID, userInitiated: userInitiated)
    }

    /// Saves `edits` (after any pending ones) on the book's latest state.
    ///
    /// - Parameter userInitiated: false for what the app records by itself
    ///   (a detected direction): those never replace an unreadable file and
    ///   are not kept for a retry.
    @discardableResult
    func commit(_ edits: [ComicStateEdit], for bookID: UUID, userInitiated: Bool = true) -> ComicStateCommitResult {
        var current = state(for: bookID)
        if case .degraded = currentHealth(bookID) {
            switch prepareDegradedWrite(bookID, overwriting: userInitiated) {
            case let .recovered(state):
                current = state
            case .overwritable:
                break
            case .blocked:
                if userInitiated { keepPending(edits, for: bookID) }
                return .corrupt
            }
        }
        let queued = pending[bookID] ?? []
        var next = (queued + edits).reduce(current) { $0.applying($1) }
        guard next.withoutTimestamp != current.withoutTimestamp else {
            pending[bookID] = nil
            return .saved(current)
        }
        next.updatedAtMillis = Int64((now().timeIntervalSince1970 * 1_000).rounded())
        if let stage = write(next, for: bookID) {
            if userInitiated { keepPending(edits, for: bookID) }
            return .retryableFailure(stage)
        }
        cache[bookID] = next
        healthByBook[bookID] = .healthy
        pending[bookID] = nil
        return .saved(next)
    }

    /// Saves the edits whose save failed. Repeating it changes nothing more.
    @discardableResult
    func retryPending(for bookID: UUID) -> ComicStateCommitResult {
        commit([], for: bookID)
    }

    func discardPending(for bookID: UUID) {
        pending[bookID] = nil
    }

    /// Compatibility with 2.2.0 callers; an app-made change, so it neither
    /// replaces an unreadable file nor waits for a retry.
    @discardableResult
    func update(_ bookID: UUID, _ change: (inout ComicBookState) -> Void) -> ComicStateCommitResult {
        var changed = projectedState(for: bookID)
        change(&changed)
        return commit([.replace(changed)], for: bookID, userInitiated: false)
    }

    /// Renumbers the book's pages (for a re-import whose pages moved). A
    /// page `map` returns nil for keeps its number.
    @discardableResult
    func remapPages(for bookID: UUID, _ map: (Int) -> Int?) -> ComicStateCommitResult {
        commit([.replace(projectedState(for: bookID).remappingPages(map))], for: bookID)
    }

    /// Carries one book's state over to another book ID (a re-import under a
    /// new ID), then clears the old one. What the target already has wins
    /// on a clash.
    @discardableResult
    func moveState(from oldID: UUID, to newID: UUID) -> ComicStateCommitResult {
        guard oldID != newID else { return .saved(state(for: newID)) }
        let source = projectedState(for: oldID)
        guard !source.isEmpty else {
            remove(oldID)
            return .saved(state(for: newID))
        }
        let merged = projectedState(for: newID).mergingBackup(source).state
        let result = commit([.replace(merged)], for: newID)
        if result.isSaved { remove(oldID) }
        return result
    }

    /// Merges a state from a backup into the book's (2.2.2).
    func mergeRestored(
        _ incoming: ComicBookState,
        into bookID: UUID
    ) -> (result: ComicStateCommitResult, report: ComicStateMergeReport) {
        let local = projectedState(for: bookID)
        let merged = local.mergingBackup(incoming)
        guard merged.report.changed else { return (.saved(state(for: bookID)), merged.report) }
        return (commit([.replace(merged.state)], for: bookID), merged.report)
    }

    // MARK: Clearing

    /// Forgets the book: its file, recovery copies, half-written file,
    /// cache and waiting edits. For a deleted book.
    func remove(_ bookID: UUID) {
        cache[bookID] = nil
        healthByBook[bookID] = nil
        pending[bookID] = nil
        guard let directory = directoryURL() else { return }
        let prefix = fileName(for: bookID)
        for url in fileSystem.contentsOfDirectory(at: directory) where url.lastPathComponent.hasPrefix(prefix) {
            try? fileSystem.removeItem(at: url)
        }
    }

    /// Deletes the copies kept of unreadable files, after the reader reset
    /// the book's records.
    func discardRecoveryCopies(for bookID: UUID) {
        for url in recoveryCopies(for: bookID) {
            try? fileSystem.removeItem(at: url)
        }
        if case .degraded = currentHealth(bookID) {
            healthByBook[bookID] = .degraded(recoveryCopy: nil)
        }
    }

    // MARK: Files

    private enum DegradedWrite {
        case recovered(ComicBookState)
        case overwritable
        case blocked
    }

    private func load(_ bookID: UUID) -> ComicBookState {
        guard let url = fileURL(for: bookID), fileSystem.fileExists(at: url) else {
            healthByBook[bookID] = .healthy
            return ComicBookState()
        }
        let data: Data
        do {
            data = try fileSystem.contents(of: url)
        } catch {
            healthByBook[bookID] = .degraded(recoveryCopy: nil)
            return ComicBookState()
        }
        if let decoded = try? JSONDecoder().decode(ComicBookState.self, from: data) {
            healthByBook[bookID] = .healthy
            return decoded
        }
        healthByBook[bookID] = .degraded(recoveryCopy: preserve(data, of: url))
        return ComicBookState()
    }

    /// Before writing over a file that could not be read: read it again
    /// (it may have been passing trouble), else make sure its bytes are
    /// kept, else refuse.
    private func prepareDegradedWrite(_ bookID: UUID, overwriting: Bool) -> DegradedWrite {
        guard let url = fileURL(for: bookID) else { return .blocked }
        guard fileSystem.fileExists(at: url) else {
            healthByBook[bookID] = .healthy
            cache[bookID] = ComicBookState()
            return .recovered(ComicBookState())
        }
        guard let data = try? fileSystem.contents(of: url) else { return .blocked }
        if let decoded = try? JSONDecoder().decode(ComicBookState.self, from: data) {
            healthByBook[bookID] = .healthy
            cache[bookID] = decoded
            return .recovered(decoded)
        }
        var copy: URL?
        if case let .degraded(kept) = currentHealth(bookID),
           let kept, fileSystem.fileExists(at: kept)
        {
            copy = kept
        } else {
            copy = preserve(data, of: url)
            healthByBook[bookID] = .degraded(recoveryCopy: copy)
        }
        guard overwriting, copy != nil else { return .blocked }
        return .overwritable
    }

    /// Keeps the bytes of an unreadable file beside it: `<book>.json.corrupt`,
    /// or `.corrupt-2`… when an earlier, different copy is there.
    private func preserve(_ data: Data, of url: URL) -> URL? {
        for index in 1 ... 20 {
            let candidate = url.appendingPathExtension(index == 1 ? "corrupt" : "corrupt-\(index)")
            if fileSystem.fileExists(at: candidate) {
                if (try? fileSystem.contents(of: candidate)) == data { return candidate }
                continue
            }
            do {
                try fileSystem.writeRecoveryCopy(data, to: candidate)
                return candidate
            } catch {
                return nil
            }
        }
        return nil
    }

    /// Writes `state` beside the book's file and renames it into place;
    /// nil on success, otherwise the step that failed.
    private func write(_ state: ComicBookState, for bookID: UUID) -> ComicStateWriteStage? {
        guard let directory = directoryURL() else { return .directory }
        do {
            try fileSystem.createDirectory(at: directory)
        } catch {
            return .directory
        }
        let target = directory.appendingPathComponent(fileName(for: bookID), isDirectory: false)
        let temporary = directory.appendingPathComponent(fileName(for: bookID) + ".part", isDirectory: false)
        let data: Data
        do {
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.sortedKeys]
            data = try encoder.encode(state)
        } catch {
            return .encoding
        }
        do {
            try fileSystem.writeTemporaryFile(data, to: temporary)
        } catch {
            try? fileSystem.removeItem(at: temporary)
            return .temporaryFile
        }
        do {
            try fileSystem.replaceItem(at: target, withTemporaryItemAt: temporary)
        } catch {
            try? fileSystem.removeItem(at: temporary)
            return .replace
        }
        return nil
    }

    private func currentHealth(_ bookID: UUID) -> ComicStateHealth {
        healthByBook[bookID] ?? ComicStateHealth.healthy
    }

    private func keepPending(_ edits: [ComicStateEdit], for bookID: UUID) {
        var queue = pending[bookID] ?? []
        for edit in edits where !queue.contains(edit) {
            queue.append(edit)
        }
        pending[bookID] = queue.isEmpty ? nil : queue
    }

    private func fileName(for bookID: UUID) -> String {
        "\(bookID.uuidString.lowercased()).json"
    }

    private func fileURL(for bookID: UUID) -> URL? {
        directoryURL()?.appendingPathComponent(fileName(for: bookID), isDirectory: false)
    }

    private func directoryURL() -> URL? {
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
        return root.appendingPathComponent("ComicState", isDirectory: true)
    }
}

// MARK: - The reader's edits and what the page shows of them

/// A notice about the reader's comic edits (2.2.2); Android words it the
/// same (`ComicStateNotice.kt`).
struct ComicStateNotice: Equatable, Sendable {
    enum Action: String, Equatable, Sendable {
        case undo
        case retry
        /// 手输 on 这里没认出字 (2.6.0): the card opens to type the text.
        case typeIn

        var title: String {
            switch self {
            case .undo: return "撤销"
            case .retry: return "重试"
            case .typeIn: return "手输"
            }
        }
    }

    let message: String
    let action: Action?

    static func notTextSaved(undoable: Bool) -> ComicStateNotice {
        ComicStateNotice(message: "已记住：这里不是字", action: undoable ? .undo : nil)
    }

    /// 2.6.0: a saved 原文修订 can be taken back, as a 这不是字 can.
    static func correctionSaved(undoable: Bool) -> ComicStateNotice {
        ComicStateNotice(message: "已记住原文修订", action: undoable ? .undo : nil)
    }

    /// A tap found text-shaped ink it could not read (2.6.0: with 手输).
    static func nothingRead(_ message: String) -> ComicStateNotice {
        ComicStateNotice(message: message, action: .typeIn)
    }

    static let undoSaved = ComicStateNotice(message: "已撤销上一次误标", action: nil)
    static let correctionUndone = ComicStateNotice(message: "已撤销原文修订", action: nil)
    static let resetSaved = ComicStateNotice(message: "已重置本书的原文修订与误标记录", action: nil)
    static let notTextFailed = ComicStateNotice(message: "“这不是字”没有保存成功", action: .retry)
    static let correctionFailed = ComicStateNotice(message: "原文修订没有保存成功", action: .retry)
    static let undoFailed = ComicStateNotice(message: "撤销没有保存成功", action: .retry)
    static let resetFailed = ComicStateNotice(message: "重置没有保存成功", action: .retry)
    static let directionFailed = ComicStateNotice(message: "阅读方向没有保存成功", action: .retry)
    static let unreadable = ComicStateNotice(message: "本书的漫画记录读不出来，这次没有保存", action: nil)
    static let degradedOnOpen = ComicStateNotice(
        message: "本书的漫画记录损坏，已另存一份；之后的改动会重新记录",
        action: nil
    )
}

/// The reader's edits of one comic and what to tell them (2.2.2): every
/// edit is saved before the page acts on it, a failed one waits for 重试,
/// and the last 这不是字 can be taken back once.
@MainActor
final class ComicStateEditor {
    enum Action: Hashable, Sendable {
        case markNotText(page: Int, bounds: ComicUnitRect)
        case correct(page: Int, bounds: ComicUnitRect, text: String)
        case undoNotText(page: Int, bounds: ComicUnitRect)
        case reset
        case direction(ComicReadingDirection?)
    }

    struct Outcome: Equatable {
        let result: ComicStateCommitResult
        /// Edits now on disk whose effect on the page is still to apply,
        /// oldest first: the one just made, or those a retry saved.
        let applied: [Action]
        let notice: ComicStateNotice?

        var isSaved: Bool { result.isSaved }
    }

    struct UndoableMark: Equatable, Sendable {
        let page: Int
        let bounds: ComicUnitRect
    }

    /// A 原文修订 that 撤销 can take back (2.6.0), with what it replaced.
    struct UndoableCorrection: Equatable, Sendable {
        let page: Int
        /// The correction as saved.
        let made: ComicBookState.Correction
        /// The kept corrections it took the place of; empty when the block
        /// had none and showed what was read off the page.
        let replaced: [ComicBookState.Correction]
        /// What the block showed before: the last correction it replaced,
        /// else what was read there ("" for text typed where nothing was read).
        let restoredText: String
    }

    let bookID: UUID
    private let store: ComicBookStateStore
    private let now: () -> Date
    /// Edits whose save failed, in the order made.
    private(set) var pending: [Action] = []
    /// The 这不是字 that 撤销 takes back; one only, and only while it is the
    /// last edit (2.6.0).
    private(set) var undoableMark: UndoableMark?
    /// The 原文修订 that 撤销 takes back (2.6.0); one only, and only while it
    /// is the last edit. A mark and a correction are never both undoable.
    private(set) var undoableCorrection: UndoableCorrection?
    /// What taking back each 原文修订 not yet saved would restore.
    private var correctionUndos: [Action: UndoableCorrection] = [:]
    /// The `.correct` actions that take a 原文修订 back rather than make one:
    /// the page shows `text` again, and the notices are 撤销's.
    private var correctionReverts: Set<Action> = []
    /// The notice for the last edit or retry.
    private(set) var notice: ComicStateNotice?

    init(bookID: UUID, store: ComicBookStateStore, now: @escaping () -> Date = { Date() }) {
        self.bookID = bookID
        self.store = store
        self.now = now
    }

    var state: ComicBookState { store.state(for: bookID) }

    /// What to say as the book opens when its file could not be read.
    var openingNotice: ComicStateNotice? {
        if case .degraded = store.health(for: bookID) { return .degradedOnOpen }
        return nil
    }

    func markNotText(page: Int, bounds: CGRect) -> Outcome {
        let rect = ComicUnitRect(bounds)
        return run(.markNotText(page: page, bounds: rect), edit: .markNotText(page: page, bounds: rect))
    }

    /// - Parameter recognized: what was read off the page, kept as the
    ///   correction's fingerprint.
    func correct(page: Int, bounds: CGRect, recognized: String?, text: String) -> Outcome {
        let rect = ComicUnitRect(bounds)
        let correction = ComicBookState.Correction(
            bounds: rect,
            text: text,
            recognized: recognized,
            updatedAtMillis: Int64((now().timeIntervalSince1970 * 1_000).rounded())
        )
        let action = Action.correct(page: page, bounds: rect, text: text)
        // What 撤销 would put back: the corrections this one replaces in the
        // state it will be saved on (2.6.0).
        let projected = store.projectedState(for: bookID)
        let items = projected.corrections[String(page)] ?? []
        let replaced = projected.replacedCorrectionIndices(page: page, by: correction)
            .sorted()
            .map { items[$0] }
        correctionReverts.remove(action)
        correctionUndos[action] = UndoableCorrection(
            page: page,
            made: correction,
            replaced: replaced,
            restoredText: replaced.last?.text ?? recognized ?? ""
        )
        return run(action, edit: .setCorrection(page: page, correction: correction))
    }

    /// 撤销 on the last edit's notice (2.6.0): takes back the last 这不是字
    /// or the last 原文修订, whichever was the last edit; nil when there is
    /// none to take back.
    func undoLastEdit() -> Outcome? {
        undoableCorrection != nil ? undoLastCorrection() : undoLastMark()
    }

    /// 2.2.2's name for 撤销, kept for the reader's existing caller: since
    /// 2.6.0 it takes back the last edit, a 这不是字 or a 原文修订
    /// (`undoLastEdit`).
    func undoLastNotText() -> Outcome? {
        undoLastEdit()
    }

    /// Takes back the last 这不是字; nil when there is none to take back.
    private func undoLastMark() -> Outcome? {
        guard let mark = undoableMark else { return nil }
        undoableMark = nil
        return run(
            .undoNotText(page: mark.page, bounds: mark.bounds),
            edit: .unmarkNotText(page: mark.page, bounds: mark.bounds)
        )
    }

    /// Takes back the last 原文修订 (2.6.0): the block shows what it showed
    /// before (`UndoableCorrection.restoredText`). Its applied action is a
    /// `.correct` to that text, so the page reads and translates it again
    /// as after any 原文修订. Nil when there is none to take back.
    func undoLastCorrection() -> Outcome? {
        guard let undo = undoableCorrection else { return nil }
        undoableCorrection = nil
        let action = Action.correct(page: undo.page, bounds: undo.made.bounds, text: undo.restoredText)
        correctionUndos[action] = nil
        correctionReverts.insert(action)
        return run(
            action,
            edit: .revertCorrection(page: undo.page, made: undo.made, restoring: undo.replaced)
        )
    }

    func resetLearned() -> Outcome {
        undoableMark = nil
        undoableCorrection = nil
        return run(.reset, edit: .resetLearned)
    }

    func setDirectionOverride(_ direction: ComicReadingDirection?) -> Outcome {
        run(.direction(direction), edit: .setDirectionOverride(direction))
    }

    /// Saves the edits whose save failed; again and again changes nothing more.
    func retry() -> Outcome {
        finish(store.retryPending(for: bookID), attempted: nil)
    }

    func dismissNotice() {
        notice = nil
    }

    private func run(_ action: Action, edit: ComicStateEdit) -> Outcome {
        finish(store.commit(edit, for: bookID), attempted: action)
    }

    private func finish(_ result: ComicStateCommitResult, attempted: Action?) -> Outcome {
        switch result {
        case let .saved(state):
            let applied = pending + (attempted.map { [$0] } ?? [])
            pending = []
            // The notice is the last edit's; 撤销 is offered for that edit
            // only (2.6.0: a 原文修订 as well as a 这不是字).
            var lastNotice: ComicStateNotice?
            for action in applied {
                switch action {
                case let .markNotText(page, bounds):
                    let marked = state.notText[String(page)]?.contains(bounds) == true
                    undoableMark = marked ? UndoableMark(page: page, bounds: bounds) : nil
                    undoableCorrection = nil
                    lastNotice = .notTextSaved(undoable: undoableMark != nil)
                case .undoNotText:
                    undoableMark = nil
                    undoableCorrection = nil
                    lastNotice = .undoSaved
                case .reset:
                    undoableMark = nil
                    undoableCorrection = nil
                    correctionUndos = [:]
                    correctionReverts = []
                    lastNotice = .resetSaved
                case .correct:
                    undoableMark = nil
                    if correctionReverts.remove(action) != nil {
                        undoableCorrection = nil
                        lastNotice = .correctionUndone
                    } else {
                        let undo = correctionUndos.removeValue(forKey: action)
                        undoableCorrection = undo.flatMap { state.keeps($0.made, page: $0.page) ? $0 : nil }
                        lastNotice = .correctionSaved(undoable: undoableCorrection != nil)
                    }
                case .direction:
                    lastNotice = nil
                }
            }
            if applied.contains(.reset) {
                store.discardRecoveryCopies(for: bookID)
            }
            notice = lastNotice
            return Outcome(result: result, applied: applied, notice: notice)
        case .retryableFailure, .corrupt:
            if let attempted, !pending.contains(attempted) {
                pending.append(attempted)
            }
            if case .corrupt = result {
                notice = .unreadable
            } else {
                notice = (attempted ?? pending.last).map { failedNotice($0) }
            }
            return Outcome(result: result, applied: [], notice: notice)
        }
    }

    private func failedNotice(_ action: Action) -> ComicStateNotice {
        switch action {
        case .markNotText: return .notTextFailed
        case .correct: return correctionReverts.contains(action) ? .undoFailed : .correctionFailed
        case .undoNotText: return .undoFailed
        case .reset: return .resetFailed
        case .direction: return .directionFailed
        }
    }
}

// MARK: - Backup (2.2.2)

/// One book's learned state in a backup. Android writes the same fields
/// (`ComicStateBackup.kt`), under the same entry name.
struct ComicStateBackupRecord: Equatable, Sendable {
    /// The book's ID when it was exported, lowercased.
    let bookID: String
    /// The book's content fingerprint (`BookRecord.fileFingerprint`).
    let fingerprint: String
    let sourceFingerprint: String?
    let title: String?
    let state: ComicBookState
}

/// What restoring the comic records of a backup did (2.2.2).
struct ComicStateRestoreReport: Equatable, Sendable {
    /// Whether the backup carried comic records at all.
    var present = false
    var restoredBooks = 0
    var unchangedBooks = 0
    var keptLocal = 0
    var tookBackup = 0
    var keptBoth = 0
    /// Why records were left out, one line each.
    var skipped: [String] = []

    /// A sentence for the restore message; nil when there is nothing to say.
    var summary: String? {
        var parts: [String] = []
        if restoredBooks > 0 { parts.append("恢复了 \(restoredBooks) 本漫画的原文修订与误标记录") }
        if keptLocal > 0 { parts.append("\(keptLocal) 处与本机不同，保留了本机的") }
        if tookBackup > 0 { parts.append("\(tookBackup) 处用了备份里较新的") }
        if keptBoth > 0 { parts.append("\(keptBoth) 处无法判断是否同一块，两边都保留") }
        if !skipped.isEmpty { parts.append("跳过 \(skipped.count) 条无法使用的漫画记录") }
        return parts.isEmpty ? nil : parts.joined(separator: "，") + "。"
    }
}

/// The optional `comic/state.json` entry of a backup (2.2.2): versioned on
/// its own, so a backup without it, or with one this build cannot read,
/// still restores everything else.
enum ComicStateBackup {
    static let entryPath = "comic/state.json"
    static let formatVersion = 1

    private struct Payload: Encodable {
        struct Book: Encodable {
            let bookId: String
            let fingerprint: String
            let sourceFingerprint: String?
            let title: String?
            let state: ComicBookState
        }

        let formatVersion: Int
        let exportedAtMillis: Int64
        let books: [Book]
    }

    static func encode(_ records: [ComicStateBackupRecord], exportedAt: Date) throws -> Data {
        let payload = Payload(
            formatVersion: formatVersion,
            exportedAtMillis: Int64((exportedAt.timeIntervalSince1970 * 1_000).rounded()),
            books: records.map {
                Payload.Book(
                    bookId: $0.bookID,
                    fingerprint: $0.fingerprint,
                    sourceFingerprint: $0.sourceFingerprint,
                    title: $0.title,
                    state: $0.state
                )
            }
        )
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return try encoder.encode(payload)
    }

    struct Decoded: Equatable, Sendable {
        var records: [ComicStateBackupRecord] = []
        var skipped: [String] = []
    }

    /// Never throws: what cannot be used becomes a line in `skipped`.
    static func decode(_ data: Data) -> Decoded {
        guard let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            return Decoded(skipped: ["漫画记录无法读取"])
        }
        guard let version = root["formatVersion"] as? Int, version >= 1 else {
            return Decoded(skipped: ["漫画记录版本无效"])
        }
        guard version <= formatVersion else {
            return Decoded(skipped: ["漫画记录来自更新版本的 Jerreader"])
        }
        guard let books = root["books"] as? [Any] else {
            return Decoded(skipped: ["漫画记录无法读取"])
        }
        var decoded = Decoded()
        for (index, item) in books.enumerated() {
            let label = ((item as? [String: Any])?["title"] as? String).map { "《\($0)》" } ?? "第 \(index + 1) 条"
            guard let object = item as? [String: Any],
                  let bookID = object["bookId"] as? String, !bookID.isEmpty,
                  let fingerprint = object["fingerprint"] as? String, !fingerprint.isEmpty,
                  let stateObject = object["state"] as? [String: Any],
                  let stateData = try? JSONSerialization.data(withJSONObject: stateObject),
                  let state = try? JSONDecoder().decode(ComicBookState.self, from: stateData)
            else {
                decoded.skipped.append("\(label)：记录无法读取")
                continue
            }
            if let problem = state.validationProblem {
                decoded.skipped.append("\(label)：\(problem)")
                continue
            }
            decoded.records.append(
                ComicStateBackupRecord(
                    bookID: bookID.lowercased(),
                    fingerprint: fingerprint,
                    sourceFingerprint: (object["sourceFingerprint"] as? String).flatMap { $0.isEmpty ? nil : $0 },
                    title: object["title"] as? String,
                    state: state
                )
            )
        }
        return decoded
    }

    /// Merges each record into the local book it belongs to.
    ///
    /// - Parameters:
    ///   - archiveFingerprints: book ID → fingerprint from the backup's own
    ///     book list; a record that disagrees with it is left out.
    ///   - localBookID: the local book with the record's content, found by
    ///     fingerprint (never by title), or nil.
    @MainActor
    static func restore(
        _ decoded: Decoded,
        archiveFingerprints: [String: String],
        into store: ComicBookStateStore,
        localBookID: (ComicStateBackupRecord) -> UUID?
    ) -> ComicStateRestoreReport {
        var report = ComicStateRestoreReport(present: true, skipped: decoded.skipped)
        for record in decoded.records {
            let label = record.title.map { "《\($0)》" } ?? record.bookID
            if let listed = archiveFingerprints[record.bookID], listed != record.fingerprint {
                report.skipped.append("\(label)：书籍身份不一致")
                continue
            }
            guard let bookID = localBookID(record) else {
                report.skipped.append("\(label)：本机书架没有这本书")
                continue
            }
            let merged = store.mergeRestored(record.state, into: bookID)
            guard merged.result.isSaved else {
                report.skipped.append("\(label)：保存失败")
                continue
            }
            if merged.report.changed {
                report.restoredBooks += 1
            } else {
                report.unchangedBooks += 1
            }
            report.keptLocal += merged.report.keptLocal
            report.tookBackup += merged.report.tookBackup
            report.keptBoth += merged.report.keptBoth
        }
        return report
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

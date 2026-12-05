import CoreGraphics
import CryptoKit
import Foundation

// 2.5.0 整页翻译: what a comic page was translated into, kept so that a page
// read again costs nothing. Kept apart from the comic's learned state
// (`ComicBookStateStore`), which goes into backups: these are only a cache.
// Android keeps the same in ComicPageTranslationStore.kt.

/// Which translation of a page a file holds: the page's content (a
/// fingerprint the reader makes from the page image, not its number), the
/// language it went into, the service that answered and the protocol.
struct ComicPageTranslationKey: Hashable, Sendable {
    let pageFingerprint: String
    let targetLanguage: LanguageCode
    /// `providerVersion` of the service, which changes with its model, address and prompts.
    let providerVersion: String
    let protocolVersion: String

    init(
        pageFingerprint: String,
        targetLanguage: LanguageCode,
        providerVersion: String,
        protocolVersion: String = MangaPageTranslationProtocol.version
    ) {
        self.pageFingerprint = pageFingerprint
        self.targetLanguage = targetLanguage
        self.providerVersion = providerVersion
        self.protocolVersion = protocolVersion
    }
}

/// One block's translation.
struct ComicPageTranslationEntry: Codable, Equatable, Sendable {
    let text: String
    /// Who translated it (the service's provider identifier).
    let source: String
    /// When, in milliseconds since 1970.
    let savedAt: Int64
}

/// The key of a block inside its page: where it is (its unit rectangle in
/// hundredths of the page) and a hash of its text after the reader's
/// corrections. Correcting a block's text gives it a new key, so only that
/// block is translated again; the others keep theirs.
enum ComicPageBlockKey {
    static func make(bounds: CGRect, text: String) -> String {
        let parts = [bounds.minX, bounds.minY, bounds.width, bounds.height].map { value -> String in
            guard value.isFinite else { return "0" }
            return String(Int((value * 100 + 0.5).rounded(.down)))
        }
        let normalized = MangaPageTranslationProtocol.requestText(text)
        return parts.joined(separator: ",") + "#" + ComicPageTranslationStore.hexDigest(normalized, bytes: 8)
    }
}

/// Every translated page of every comic: one JSON file per page and
/// translation (`<page>-<variant>.json`) under
/// `Application Support/Jerreader/ComicPageTranslations/<book>/`.
///
/// A file is written beside its place and renamed over it, so a page is
/// either its old or its new translation; a file that cannot be read is
/// moved aside as `.corrupt` and the page counts as untranslated. Work on one
/// book is serial; books do not wait for each other.
final class ComicPageTranslationStore: @unchecked Sendable {
    static let shared = ComicPageTranslationStore()

    static let directoryName = "ComicPageTranslations"
    private static let fileVersion = 1

    private let rootDirectoryURL: URL?
    private let fileManager: FileManager
    private let now: @Sendable () -> Date
    private let locksLock = NSLock()
    private var locks: [String: NSLock] = [:]

    /// - Parameter rootDirectoryURL: the folder `ComicPageTranslations` goes
    ///   in; `Application Support/Jerreader` when nil.
    init(
        rootDirectoryURL: URL? = nil,
        fileManager: FileManager = .default,
        now: @escaping @Sendable () -> Date = { Date() }
    ) {
        self.rootDirectoryURL = rootDirectoryURL
        self.fileManager = fileManager
        self.now = now
    }

    // MARK: Reading

    /// The page's translated blocks, by block key; empty when it has none.
    func translations(for key: ComicPageTranslationKey, bookID: UUID) -> [String: ComicPageTranslationEntry] {
        withBook(bookID) {
            guard let url = fileURL(for: key, bookID: bookID) else { return [:] }
            return read(url, as: key)?.blocks ?? [:]
        }
    }

    /// How many bytes the book's translations take on disk.
    func byteCount(for bookID: UUID) -> Int64 {
        withBook(bookID) {
            guard let directory = bookDirectory(bookID) else { return 0 }
            return files(in: directory).reduce(Int64(0)) { total, url in
                let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
                return total + Int64(size)
            }
        }
    }

    // MARK: Saving

    /// Adds `texts` (block key → translation) to the page; a block it
    /// already had is replaced. False when nothing could be written.
    @discardableResult
    func save(_ texts: [String: String], source: String, for key: ComicPageTranslationKey, bookID: UUID) -> Bool {
        guard !texts.isEmpty else { return true }
        return withBook(bookID) {
            guard let url = fileURL(for: key, bookID: bookID) else { return false }
            var page = read(url, as: key) ?? PageFile(key: key)
            let stamp = Int64((now().timeIntervalSince1970 * 1000).rounded())
            for (blockKey, text) in texts {
                page.blocks[blockKey] = ComicPageTranslationEntry(text: text, source: source, savedAt: stamp)
            }
            return write(page, to: url)
        }
    }

    /// Forgets the blocks under `blockKeys` in every translation of the page
    /// (every language and service), so they are translated again.
    @discardableResult
    func invalidate(blockKeys: Set<String>, pageFingerprint: String, bookID: UUID) -> Bool {
        guard !blockKeys.isEmpty else { return true }
        return withBook(bookID) {
            guard let directory = bookDirectory(bookID) else { return false }
            let prefix = Self.hexDigest(pageFingerprint, bytes: 16) + "-"
            var saved = true
            for url in files(in: directory)
            where url.lastPathComponent.hasPrefix(prefix) && url.pathExtension == "json" {
                guard var page = decode(url) else { continue }
                let before = page.blocks.count
                page.blocks = page.blocks.filter { !blockKeys.contains($0.key) }
                guard page.blocks.count != before else { continue }
                if page.blocks.isEmpty {
                    try? fileManager.removeItem(at: url)
                } else if !write(page, to: url) {
                    saved = false
                }
            }
            return saved
        }
    }

    // MARK: Books

    /// Forgets the book's translations, for a deleted book.
    func removeBook(_ bookID: UUID) {
        withBook(bookID) {
            guard let directory = bookDirectory(bookID) else { return }
            try? fileManager.removeItem(at: directory)
        }
    }

    /// Carries one book's translations over to another book ID (a book made
    /// again under a new ID), then forgets the old one. Where both have a
    /// page, the target's blocks win.
    @discardableResult
    func move(fromBook oldID: UUID, toBook newID: UUID) -> Bool {
        guard oldID != newID else { return true }
        return withBooks(oldID, newID) {
            guard let source = bookDirectory(oldID), let target = bookDirectory(newID) else { return false }
            guard fileManager.fileExists(atPath: source.path) else { return true }
            do {
                if !fileManager.fileExists(atPath: target.path) {
                    try fileManager.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
                    try fileManager.moveItem(at: source, to: target)
                    return true
                }
                for url in files(in: source) where url.pathExtension == "json" {
                    let destination = target.appendingPathComponent(url.lastPathComponent, isDirectory: false)
                    if !fileManager.fileExists(atPath: destination.path) {
                        try fileManager.moveItem(at: url, to: destination)
                        continue
                    }
                    guard let incoming = decode(url) else { continue }
                    guard var kept = decode(destination) else {
                        _ = write(incoming, to: destination)
                        continue
                    }
                    guard kept.key == incoming.key else { continue }
                    kept.blocks.merge(incoming.blocks) { current, _ in current }
                    guard write(kept, to: destination) else { return false }
                }
                try fileManager.removeItem(at: source)
                return true
            } catch {
                return false
            }
        }
    }

    // MARK: Files

    private struct PageFile: Codable, Equatable {
        var version: Int
        var page: String
        var target: String
        var provider: String
        var protocolVersion: String
        var blocks: [String: ComicPageTranslationEntry]

        init(key: ComicPageTranslationKey) {
            version = ComicPageTranslationStore.fileVersion
            page = key.pageFingerprint
            target = key.targetLanguage.rawValue
            provider = key.providerVersion
            protocolVersion = key.protocolVersion
            blocks = [:]
        }

        var key: [String] { [page, target, provider, protocolVersion] }

        func matches(_ key: ComicPageTranslationKey) -> Bool {
            page == key.pageFingerprint && target == key.targetLanguage.rawValue
                && provider == key.providerVersion && protocolVersion == key.protocolVersion
        }

        enum CodingKeys: String, CodingKey {
            case version, page, target, provider, blocks
            case protocolVersion = "protocol"
        }
    }

    /// The page's file when it holds this translation; a file that cannot be
    /// read is moved aside.
    private func read(_ url: URL, as key: ComicPageTranslationKey) -> PageFile? {
        guard fileManager.fileExists(atPath: url.path) else { return nil }
        guard let page = decode(url) else {
            setAside(url)
            return nil
        }
        return page.matches(key) ? page : nil
    }

    private func decode(_ url: URL) -> PageFile? {
        guard let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(PageFile.self, from: data)
    }

    /// Keeps an unreadable file's bytes as `<file>.corrupt`, replacing an older copy.
    private func setAside(_ url: URL) {
        let copy = url.appendingPathExtension("corrupt")
        try? fileManager.removeItem(at: copy)
        if (try? fileManager.moveItem(at: url, to: copy)) == nil {
            try? fileManager.removeItem(at: url)
        }
    }

    private func write(_ page: PageFile, to url: URL) -> Bool {
        let temporary = url.appendingPathExtension("part")
        do {
            try fileManager.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.sortedKeys]
            try encoder.encode(page).write(to: temporary)
            // rename(2): the old file stays whole until the new one takes its name.
            let status = temporary.withUnsafeFileSystemRepresentation { from in
                url.withUnsafeFileSystemRepresentation { to in rename(from, to) }
            }
            guard status == 0 else {
                try? fileManager.removeItem(at: temporary)
                return false
            }
            return true
        } catch {
            try? fileManager.removeItem(at: temporary)
            return false
        }
    }

    private func files(in directory: URL) -> [URL] {
        (try? fileManager.contentsOfDirectory(
            at: directory, includingPropertiesForKeys: [.fileSizeKey], options: [.skipsHiddenFiles]
        )) ?? []
    }

    private func fileURL(for key: ComicPageTranslationKey, bookID: UUID) -> URL? {
        let variant = [key.targetLanguage.rawValue, key.providerVersion, key.protocolVersion].joined(separator: "\u{1F}")
        let name = Self.hexDigest(key.pageFingerprint, bytes: 16) + "-" + Self.hexDigest(variant, bytes: 8) + ".json"
        return bookDirectory(bookID)?.appendingPathComponent(name, isDirectory: false)
    }

    private func bookDirectory(_ bookID: UUID) -> URL? {
        let root: URL
        if let rootDirectoryURL {
            root = rootDirectoryURL
        } else {
            guard let support = try? fileManager.url(
                for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true
            ) else { return nil }
            root = support.appendingPathComponent("Jerreader", isDirectory: true)
        }
        return root
            .appendingPathComponent(Self.directoryName, isDirectory: true)
            .appendingPathComponent(bookID.uuidString.lowercased(), isDirectory: true)
    }

    static func hexDigest(_ text: String, bytes: Int) -> String {
        SHA256.hash(data: Data(text.utf8)).prefix(bytes).map { String(format: "%02x", $0) }.joined()
    }

    // MARK: Serial work per book

    private func lock(for bookID: UUID) -> NSLock {
        locksLock.lock()
        defer { locksLock.unlock() }
        let id = bookID.uuidString.lowercased()
        if let lock = locks[id] { return lock }
        let lock = NSLock()
        locks[id] = lock
        return lock
    }

    private func withBook<T>(_ bookID: UUID, _ work: () -> T) -> T {
        let lock = lock(for: bookID)
        lock.lock()
        defer { lock.unlock() }
        return work()
    }

    /// Both books' locks, always taken in the same order.
    private func withBooks<T>(_ first: UUID, _ second: UUID, _ work: () -> T) -> T {
        let ordered = [first, second].sorted { $0.uuidString.lowercased() < $1.uuidString.lowercased() }
        let a = lock(for: ordered[0])
        let b = lock(for: ordered[1])
        a.lock()
        b.lock()
        defer {
            b.unlock()
            a.unlock()
        }
        return work()
    }
}

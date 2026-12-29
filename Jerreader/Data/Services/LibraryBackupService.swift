import CryptoKit
import Foundation
import ImageIO
@preconcurrency import ReadiumShared
import ReadiumZIPFoundation
import SwiftData

/// Errors surfaced to the backup and restore UI.
enum LibraryBackupError: LocalizedError {
    case archiveCreationFailed
    case archiveUnreadable
    case incompatibleArchive
    case invalidSelection
    case missingBookFile(String)
    case unverifiedBook(String)
    case conflictingComicPages(String)
    case invalidBackupCopy(String)
    case archiveEntryTooLarge
    case storageUnavailable
    case backupFolderUnavailable
    case backupFolderReadOnly
    case operationInProgress

    var errorDescription: String? {
        switch self {
        case .archiveCreationFailed:
            return "备份文件没有生成成功，请重试。"
        case .archiveUnreadable:
            return "这个文件不是有效的Jerreader备份，或者已经损坏。"
        case .incompatibleArchive:
            return "这个备份来自更新版本的Jerreader，请先升级 App。"
        case .invalidSelection:
            return "请至少选择一项要备份的内容。"
        case let .missingBookFile(title):
            return "“\(title)”的本地书籍文件已经缺失，无法生成完整备份。"
        case let .invalidBackupCopy(title):
            return "《\(title)》未通过校验，本次没有生成备份。已有备份已保留。"
        case let .conflictingComicPages(title):
            return "《\(title)》的本机漫画与备份的页面内容或顺序不同，无法确认哪份正确。未修复，原书和备份均已保留。"
        case let .unverifiedBook(title):
            return "未能安全修复《\(title)》。已保留原书记录和批注，请检查本地副本或改用另一份完好备份。"
        case .archiveEntryTooLarge:
            return "备份中包含异常大的文件，已停止恢复以保护本机存储。"
        case .storageUnavailable:
            return "本机存储空间不足或不可写入。"
        case .backupFolderUnavailable:
            return "无法访问已选择的备份文件夹。请在备份中心重新选择文件夹；如果使用 iCloud Drive，请确认 iCloud 已登录且文件夹仍然存在。"
        case .backupFolderReadOnly:
            return "所选文件夹不可写入，请选择 iCloud Drive 或“文件”中的其他文件夹。"
        case .operationInProgress:
            return "另一项备份操作正在进行，请稍后再试。"
        }
    }
}

extension EPUBImportService {
    /// This fork of ZIPFoundation exposes ArchiveError, but Data.CompressionError
    /// is internal. Recognize only the decoder's specific corrupt-data case.
    /// Unknown errors (including a changed dependency) must fail closed.
    static func isDamagedConversion(_ error: Error) -> Bool {
        if let zip = error as? Archive.ArchiveError {
            switch zip {
            case .invalidCRC32, .localHeaderNotFound, .invalidLocalHeaderDataOffset,
                 .invalidLocalHeaderSize, .invalidCentralDirectoryOffset, .invalidCentralDirectorySize,
                 .invalidCentralDirectoryEntryCount, .missingEndOfCentralDirectoryRecord:
                return true
            default: return false
            }
        }
        return String(reflecting: type(of: error)).hasSuffix(".Data.CompressionError")
            && String(describing: error) == "corruptedData"
    }
}

private enum BackupComicCopy {
    case direct, generated, inferred

    static func conversion(named name: String) -> Self {
        let lower = name.lowercased()
        return lower.hasSuffix("-converted.cbz") || lower.hasSuffix("-mobi.cbz") ? .generated : .inferred
    }

    // Old restores stripped the origin suffix. A mismatched source hash
    // alone is never evidence of a conversion. Require the writer's actual
    // container layout in addition to checking Readium's entire reading order.
    static func matchesLegacyWriter(_ entries: [Entry]) -> Bool {
        guard entries.count > 1, let info = entries.last, info.path == "ComicInfo.xml",
              info.isCompressed else { return false }
        let digits = max(4, String(entries.count - 1).count)
        for (index, entry) in entries.dropLast().enumerated() {
            let number = String(index + 1)
            let expected = String(repeating: "0", count: digits - number.count) + number
            guard entry.type == .file, !entry.isCompressed,
                  (entry.path as NSString).deletingPathExtension == expected else { return false }
        }
        return true
    }
}

private extension EPUBImportService {
    /// Conversion produces a ZIP whose digest need not match the input. Check
    /// its members, then let the production reader resolve the actual spine.
    func readableConversion(
        at url: URL, comic copy: BackupComicCopy?, expectedPages: [String]? = nil
    ) async throws -> Bool {
        guard fileManager.isReadableFile(atPath: url.path) else { throw BookImportError.inaccessibleFile }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        guard try file.read(upToCount: 4) == Data([0x50, 0x4b, 3, 4]) else { return false }
        let comic = copy != nil
        let numbered = comic && copy != .direct
        var pageCount: Int?
        do {
            let archive = try await Archive(url: url, accessMode: .read)
            var remaining = UInt64(8 * 1024 * 1024 * 1024)
            let entries = try await archive.entries()
            if copy == .inferred && !BackupComicCopy.matchesLegacyWriter(entries) { return false }
            for entry in entries where entry.type != .directory {
                try Task.checkCancellation()
                guard entry.type == .file, entry.uncompressedSize <= 300 * 1024 * 1024,
                      entry.uncompressedSize <= remaining else { throw LibraryBackupError.archiveEntryTooLarge }
                remaining -= entry.uncompressedSize
                let metadata = numbered && entry.path == "ComicInfo.xml"
                    ? LibraryBackupService.ChunkBuffer(maximumBytes: 1_048_576) : nil
                let crc = try await archive.extract(entry) { try metadata?.append($0) }
                if let metadata {
                    let xml = String(decoding: try metadata.result(), as: UTF8.self)
                    guard let start = xml.range(of: "<PageCount>")?.upperBound,
                          let end = xml[start...].firstIndex(of: "<"),
                          let count = Int(xml[start..<end]) else { return false }
                    if copy == .inferred {
                        guard count == entries.count - 1,
                              xml.hasPrefix("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<ComicInfo xmlns:xsi="),
                              xml.hasSuffix("</Manga>\n</ComicInfo>\n") else { return false }
                    }
                    pageCount = count
                }
                guard crc == entry.checksum else { return false }
            }
        } catch where Self.isDamagedConversion(error) { return false }
        let publication: Publication
        do {
            publication = try await openPublication(at: url, expectedFormat: comic ? .informalComic : .epub,
                                                    invalidError: comic ? .invalidComic : .invalidEPUB)
        } catch BookImportError.invalidComic { return false }
        catch BookImportError.invalidEPUB { return false }
        catch BookImportError.unsupportedFormat { return false }
        defer { publication.close() }
        guard !publication.readingOrder.isEmpty else { return false }
        if numbered && pageCount != publication.readingOrder.count { return false }
        if let expectedPages, expectedPages.count != publication.readingOrder.count { return false }
        for (index, link) in publication.readingOrder.enumerated() {
            try Task.checkCancellation()
            guard let data = await ComicEPUBInspector.data(of: publication, link: link), !data.isEmpty else { return false }
            if comic {
                if numbered {
                    let page = URL(fileURLWithPath: link.url().string).deletingPathExtension().lastPathComponent
                    guard Int(page) == index + 1 else { return false }
                }
                if let expectedPages, Self.sha256Hex(data) != expectedPages[index] { return false }
                guard let source = CGImageSourceCreateWithData(data as CFData, nil),
                      CGImageSourceCreateThumbnailAtIndex(source, 0, [
                          kCGImageSourceCreateThumbnailFromImageAlways: true,
                          kCGImageSourceThumbnailMaxPixelSize: 32
                      ] as CFDictionary) != nil else { return false }
            } else {
                let parser = XMLParser(data: data)
                parser.shouldResolveExternalEntities = false
                guard parser.parse() else { return false }
            }
        }
        return true
    }
}

struct LibraryBackupSummary: Equatable, Codable, Sendable {
    var books = 0
    var bookmarks = 0
    var annotations = 0
    var favorites = 0
    var words = 0
    var grammarNotes: Int? = nil
    // Restore-only count. Missing in historical manifests.
    var learningRows: Int? = nil

    var isEmpty: Bool {
        books == 0 && bookmarks == 0 && annotations == 0
            && favorites == 0 && words == 0 && (grammarNotes ?? 0) == 0 && (learningRows ?? 0) == 0
    }

    var description: String {
        var parts: [String] = []
        if books > 0 { parts.append("\(books) 本书") }
        if bookmarks > 0 { parts.append("\(bookmarks) 个书签") }
        if annotations > 0 { parts.append("\(annotations) 条批注") }
        if favorites > 0 { parts.append("\(favorites) 条翻译收藏") }
        if words > 0 { parts.append("\(words) 条生词/历史") }
        if let grammarNotes, grammarNotes > 0 { parts.append("\(grammarNotes) 条语法收藏") }
        if let learningRows, learningRows > 0 { parts.append("\(learningRows) 条学习记录") }
        return parts.isEmpty ? "设置或已有内容" : parts.joined(separator: " · ")
    }
}

struct LibraryBackupArchiveInfo: Equatable, Sendable, Identifiable {
    var id: String { url.standardizedFileURL.path }
    let url: URL
    let createdAt: Date
    let appVersion: String
    let appBuild: String?
    let scopes: Set<LibraryBackupScope>
    let summary: LibraryBackupSummary
    let fileSize: Int64
    var unverifiedOrder: [String] = []

    var comicOrderWarning: String {
        guard let title = unverifiedOrder.first else { return "" }
        let count = unverifiedOrder.count == 1 ? "" : "等\(unverifiedOrder.count)本"
        return " 《\(title)》\(count)缺少原始页序记录，请检查漫画页序并保留原备份。"
    }

    var versionText: String {
        return appVersion
    }
}

struct LibraryBackupRestoreResult: Equatable, Sendable {
    let archive: LibraryBackupArchiveInfo
    let restored: LibraryBackupSummary
    let didRestoreSettings: Bool
    /// The regimen the archive carried, already written to `UserDefaults`.
    /// Nil for archives written before archives carried one.
    let inheritedProfile: LibraryBackupProfile?
    /// What became of the comics' 改字, 误标 and directions (2.2.2); empty
    /// for a backup without them.
    let screenshotFailures: Int
    let comicStates: ComicStateRestoreReport

    init(
        archive: LibraryBackupArchiveInfo,
        restored: LibraryBackupSummary,
        didRestoreSettings: Bool,
        inheritedProfile: LibraryBackupProfile? = nil,
        screenshotFailures: Int = 0,
        comicStates: ComicStateRestoreReport = ComicStateRestoreReport()
    ) {
        self.archive = archive
        self.restored = restored
        self.didRestoreSettings = didRestoreSettings
        self.inheritedProfile = inheritedProfile
        self.screenshotFailures = screenshotFailures
        self.comicStates = comicStates
    }
}

/// Exports and restores everything the user selected.
///
/// Records are JSON rather than a raw SwiftData store so newer schema versions
/// can continue to restore older archives. API credentials never enter this
/// format.
struct LibraryBackupService: @unchecked Sendable {
    static let fileExtension = "jerreader-backup"
    static let typeIdentifier = "com.jerreader.backup"

    private static let currentVersion = 2
    private static let manifestPath = "manifest.json"
    private static let recordsPath = "records.json"
    private static let defaultsPath = "defaults.json"
    private static let booksPrefix = "Books/"
    private static let coversPrefix = "Covers/"
    private static let learningMediaPrefix = "LearningMedia/"
    private static let maximumLearningMediaBytes: UInt64 = 8 * 1_024 * 1_024
    private static let maximumMetadataBytes: UInt64 = 32 * 1_024 * 1_024
    private static let maximumPublicationBytes: UInt64 = 300 * 1_024 * 1_024
    private static let maximumCoverBytes: UInt64 = 32 * 1_024 * 1_024
    private static let maximumRestoreBytes: UInt64 = 8 * 1_024 * 1_024 * 1_024
    private static let maximumRecordCount = 200_000

    /// The imported-library root, not the managed backup directory.
    private let rootDirectoryURL: URL?
    private let defaults: UserDefaults
    /// Where the comics' learned states are read and merged (2.2.2); by
    /// default the one beside the library.
    private let injectedComicStates: ComicBookStateStore?
    /// Where the comic crops of encounters and favorites live (2.7.0).
    private let media: LearningMediaStore

    private var fileManager: FileManager { .default }
#if DEBUG
    var digestChunkObserver: (@Sendable (URL, Int, Bool) -> Void)?
#endif

    init(
        rootDirectoryURL: URL? = nil,
        defaults: UserDefaults = .standard,
        comicStates: ComicBookStateStore? = nil,
        media: LearningMediaStore = .shared
    ) {
        self.rootDirectoryURL = rootDirectoryURL
        self.defaults = defaults
        self.injectedComicStates = comicStates
        self.media = media
    }

    // MARK: - Export

    @MainActor
    func exportArchive(
        context: ModelContext,
        to destinationURL: URL,
        options: LibraryBackupOptions = .full
    ) async throws -> LibraryBackupArchiveInfo {
        guard !options.scopes.isEmpty else {
            throw LibraryBackupError.invalidSelection
        }

        let payload = try Self.snapshot(
            context: context,
            options: options,
            screenshotComics: screenshotComicStore()
        )
        let directories = try directoriesOrThrow()
        let exportedDefaults = options.includes(.settings)
            ? Self.exportableDefaults(defaults: defaults)
            : nil
        let appVersion = Bundle.main.infoDictionary?[
            "CFBundleShortVersionString"
        ] as? String ?? ""
        let appBuild = Bundle.main.infoDictionary?["CFBundleVersion"] as? String
        let profile = LibraryBackupPolicyStore.currentProfile(defaults: defaults)
        let comicStates = Self.comicStateBackupData(
            books: payload.records.books,
            options: options,
            store: comicStateStore()
        )

        // Snapshot SwiftData on the main actor, then do hashing and archive I/O
        // on a utility task so a large library cannot freeze the interface or
        // trigger the iOS watchdog.
        return try await Task.detached(priority: .utility) {
            try await exportPayload(
                payload,
                directories: directories,
                destinationURL: destinationURL,
                options: options,
                defaults: exportedDefaults,
                appVersion: appVersion,
                appBuild: appBuild,
                profile: profile,
                comicStates: comicStates
            )
        }.value
    }

    /// The comics' learned states for the archive (2.2.2), with the
    /// library or the reading records; nil when no book has any.
    @MainActor
    private static func comicStateBackupData(
        books: [BackupBook],
        options: LibraryBackupOptions,
        store: ComicBookStateStore
    ) -> Data? {
        guard options.includes(.library) || options.includes(.reading) else { return nil }
        let records = books.compactMap { book -> ComicStateBackupRecord? in
            guard let state = store.backupState(for: book.id) else { return nil }
            return ComicStateBackupRecord(
                bookID: book.id.uuidString.lowercased(),
                fingerprint: book.fileFingerprint,
                sourceFingerprint: nil,
                title: book.title,
                state: state
            )
        }
        guard !records.isEmpty else { return nil }
        return try? ComicStateBackup.encode(records, exportedAt: Date())
    }

    /// Where what 截图成册／拍照扫描 kept for each comic is read and written.
    private func screenshotComicStore() -> ScreenshotComicStore {
        if let rootDirectoryURL { return ScreenshotComicStore(rootDirectoryURL: rootDirectoryURL) }
        return .shared
    }

    /// Puts the archive's kept records back beside the books they belong to,
    /// found by fingerprint; a book that already has one here keeps its own.
    @MainActor
    private func restoreScreenshotComics(
        _ kept: [BackupScreenshotComic]?,
        context: ModelContext
    ) -> Int {
        guard let kept, !kept.isEmpty else { return 0 }
        var failures = 0
        var localByFingerprint: [String: UUID] = [:]
        for book in (try? context.fetch(FetchDescriptor<BookRecord>())) ?? []
        where book.isScreenshotComic && localByFingerprint[book.fileFingerprint] == nil {
            localByFingerprint[book.fileFingerprint] = book.id
        }
        let store = screenshotComicStore()
        for item in kept {
            guard let id = localByFingerprint[item.fingerprint] else { failures += 1; continue }
            if store.record(for: id) == nil && !store.save(item.record, for: id) { failures += 1 }
        }
        return failures
    }

    @MainActor
    private func comicStateStore() -> ComicBookStateStore {
        if let injectedComicStates { return injectedComicStates }
        if let rootDirectoryURL { return ComicBookStateStore(rootDirectoryURL: rootDirectoryURL) }
        return .shared
    }

    private func exportPayload(
        _ originalPayload: (records: BackupRecords, summary: LibraryBackupSummary),
        directories: (books: URL, covers: URL),
        destinationURL: URL,
        options: LibraryBackupOptions,
        defaults: [String: BackupDefaultValue]?,
        appVersion: String,
        appBuild: String?,
        profile: LibraryBackupProfile?,
        comicStates: Data?
    ) async throws -> LibraryBackupArchiveInfo {
        var payload = originalPayload
        if options.includes(.library) {
            for index in payload.records.books.indices {
                var book = payload.records.books[index]
                guard Self.isSafeLeafName(book.localFileName) else {
                    throw LibraryBackupError.archiveCreationFailed
                }
                let bookURL = directories.books.appendingPathComponent(book.localFileName)
                guard fileManager.isReadableFile(atPath: bookURL.path) else {
                    throw LibraryBackupError.missingBookFile(book.title)
                }
                let bookDigest = try digest(at: bookURL)
                book.archivedFileSHA256 = bookDigest.sha256
                book.archivedFileSize = bookDigest.size

                if let coverName = book.coverFileName,
                   Self.isSafeLeafName(coverName)
                {
                    let coverURL = directories.covers.appendingPathComponent(coverName)
                    if fileManager.isReadableFile(atPath: coverURL.path) {
                        let coverDigest = try digest(at: coverURL)
                        book.archivedCoverSHA256 = coverDigest.sha256
                        book.archivedCoverSize = coverDigest.size
                    } else {
                        book.coverFileName = nil
                    }
                } else {
                    book.coverFileName = nil
                }
                payload.records.books[index] = book
            }
        }

        // Only the crops that exist and are referenced go in (2.7.0 §2.6).
        var learningMedia: [String] = []
        if options.includes(.learning) {
            var seen = Set<String>()
            func keep(_ name: String?) -> String? {
                guard let name else { return nil }
                guard LearningMediaStore.isValid(name),
                      fileManager.isReadableFile(atPath: media.url(for: name).path)
                else { return nil }
                if seen.insert(name).inserted { learningMedia.append(name) }
                return name
            }
            for index in payload.records.favorites.indices {
                payload.records.favorites[index].cropFileName = keep(payload.records.favorites[index].cropFileName)
            }
            if var encounters = payload.records.encounters {
                for index in encounters.indices {
                    encounters[index].cropFileName = keep(encounters[index].cropFileName)
                }
                payload.records.encounters = encounters
            }
        }

        let parent = destinationURL.deletingLastPathComponent()
        let stagingURL = parent.appendingPathComponent(
            ".\(destinationURL.lastPathComponent).\(UUID().uuidString).partial"
        )
        do {
            try fileManager.createDirectory(at: parent, withIntermediateDirectories: true)
        } catch {
            throw LibraryBackupError.storageUnavailable
        }
        defer { try? fileManager.removeItem(at: stagingURL) }

        guard let archive = try? await Archive(url: stagingURL, accessMode: .create) else {
            throw LibraryBackupError.archiveCreationFailed
        }
        let createdAt = Date()
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        encoder.outputFormatting = [.sortedKeys]

        do {
            let manifest = BackupManifest(
                version: Self.currentVersion,
                createdAt: createdAt,
                appVersion: appVersion,
                appBuild: appBuild,
                summary: payload.summary,
                scopes: options.scopes.sorted { $0.rawValue < $1.rawValue },
                profile: profile
            )
            try await add(data: encoder.encode(manifest), at: Self.manifestPath, to: archive)
            try await add(data: encoder.encode(payload.records), at: Self.recordsPath, to: archive)
            if let defaults {
                try await add(data: encoder.encode(defaults), at: Self.defaultsPath, to: archive)
            }
            // Its own versioned entry: older builds skip it, and a newer
            // one restores a backup without it as before.
            if let comicStates {
                try await add(data: comicStates, at: ComicStateBackup.entryPath, to: archive)
            }
            for name in learningMedia {
                try await addFile(at: media.url(for: name), path: Self.learningMediaPrefix + name, to: archive)
            }
            if options.includes(.library) {
                for book in payload.records.books {
                    try await addFile(
                        at: directories.books.appendingPathComponent(book.localFileName),
                        path: Self.booksPrefix + book.localFileName,
                        to: archive
                    )
                    if let coverName = book.coverFileName {
                        try await addFile(
                            at: directories.covers.appendingPathComponent(coverName),
                            path: Self.coversPrefix + coverName,
                            to: archive
                        )
                    }
                }
            }

            // Reopen what we actually wrote, including the bytes read after
            // snapshotting. Never replace the last good file on a failed check.
            let replacing = fileManager.fileExists(atPath: destinationURL.path)
            _ = try await verifyArchive(at: stagingURL, allowingInferredCopies: !replacing)
            try Task.checkCancellation()
            // A valid final-name archive appears only after every entry and
            // digest has completed. Existing destinations remain untouched if
            // any earlier step fails.
            if replacing {
                _ = try fileManager.replaceItemAt(destinationURL, withItemAt: stagingURL)
            } else {
                try fileManager.moveItem(at: stagingURL, to: destinationURL)
            }
        } catch let error as LibraryBackupError {
            throw error
        } catch {
            throw LibraryBackupError.archiveCreationFailed
        }

        return LibraryBackupArchiveInfo(
            url: destinationURL,
            createdAt: createdAt,
            appVersion: appVersion,
            appBuild: appBuild,
            scopes: options.scopes,
            summary: payload.summary,
            fileSize: fileSize(at: destinationURL),
            unverifiedOrder: options.includes(.library) ? payload.records.books.compactMap {
                Self.needsComicOrderCheck($0) ? $0.title : nil
            } : []
        )
    }

    private static func needsComicOrderCheck(_ book: BackupBook) -> Bool {
        book.localFileName.lowercased().hasSuffix(".cbz") &&
            BackupComicCopy.conversion(named: book.localFileName) == .inferred &&
            !ScreenshotComicMarker.isScreenshotComic(fileFingerprint: book.fileFingerprint) &&
            book.archivedFileSHA256?.lowercased() != book.fileFingerprint.lowercased()
    }

    // MARK: - Inspect and restore

    func inspectArchive(at sourceURL: URL) async throws -> LibraryBackupArchiveInfo {
        let inspected = try await inspectPayload(at: sourceURL, includesRecords: false)
        return LibraryBackupArchiveInfo(
            url: sourceURL,
            createdAt: inspected.manifest.createdAt,
            appVersion: inspected.manifest.appVersion,
            appBuild: inspected.manifest.appBuild,
            scopes: inspected.manifest.resolvedScopes,
            summary: inspected.manifest.summary,
            fileSize: fileSize(at: sourceURL)
        )
    }

    @MainActor
    func importArchive(
        from sourceURL: URL,
        context: ModelContext,
        commit: @MainActor (ModelContext) throws -> Void = { try $0.save() }
    ) async throws -> LibraryBackupRestoreResult {
        let inspected = try await inspectPayload(at: sourceURL, includesRecords: true)
        guard var records = inspected.records else {
            throw LibraryBackupError.archiveUnreadable
        }
        let scopes = inspected.manifest.resolvedScopes
        let restoredDefaults = try await validatedDefaults(in: inspected)
        let directories = try directoriesOrThrow()
        let stagingRoot = fileManager.temporaryDirectory
            .appendingPathComponent("JerreaderRestore", isDirectory: true)
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer { try? fileManager.removeItem(at: stagingRoot) }

        var movedURLs: [URL] = []
        var repairs: [PendingRepair] = []
        var unverifiedOrder = [String]()
        var switched: [(book: BookRecord, original: String)] = []
        func undoRestore() {
            // SwiftData rollback can leave an already retained shelf object
            // pointing at the unsaved name. Revert it before unlinking files.
            for (book, original) in switched.reversed() { book.localFileName = original }
            context.rollback()
            for url in movedURLs { try? fileManager.removeItem(at: url) }
        }
        do {
            try fileManager.createDirectory(
                at: stagingRoot,
                withIntermediateDirectories: true
            )
            if scopes.contains(.library) {
                let existing = Dictionary(
                    try context.fetch(FetchDescriptor<BookRecord>()).map { ($0.fileFingerprint, $0) },
                    uniquingKeysWith: { first, _ in first }
                )
                var validatedFingerprints = Set<String>()
                for index in records.books.indices {
                    var book = records.books[index]
                    guard Self.isSafeLeafName(book.localFileName) else {
                        throw LibraryBackupError.archiveUnreadable
                    }
                    guard validatedFingerprints.insert(
                        book.fileFingerprint
                    ).inserted else {
                        continue
                    }
                    let local = existing[book.fileFingerprint]
                    let needsImport = local == nil

                    let restoredBookName = uniqueRestoredName(
                        preservingExtensionOf: book.localFileName
                    )
                    let stagedBookURL = stagingRoot.appendingPathComponent(
                        restoredBookName,
                        isDirectory: false
                    )
                    let snapshot = local.map(LocalCopy.init)
                    book.archivedFileSHA256 = try await stagePublication(
                        book, in: inspected, at: stagedBookURL, local: snapshot
                    )
                    if needsImport {
                        if Self.needsComicOrderCheck(book) { unverifiedOrder.append(book.title) }
                        book.localFileName = restoredBookName
                    }

                    var validatedCoverURL: URL?
                    if let coverName = book.coverFileName {
                        guard Self.isSafeLeafName(coverName) else {
                            throw LibraryBackupError.archiveUnreadable
                        }
                        if (try? await inspected.archive.get(
                            Self.coversPrefix + coverName
                        )) != nil {
                            let restoredCoverName = uniqueRestoredName(
                                preservingExtensionOf: coverName
                            )
                            let stagedCoverURL = stagingRoot.appendingPathComponent(
                                restoredCoverName,
                                isDirectory: false
                            )
                            try await extractValidated(
                                path: Self.coversPrefix + coverName,
                                from: inspected.archive,
                                to: stagedCoverURL,
                                maximumBytes: Self.maximumCoverBytes,
                                expectedSHA256: book.archivedCoverSHA256,
                                expectedSize: book.archivedCoverSize
                            )
                            validatedCoverURL = stagedCoverURL
                            if needsImport {
                                book.coverFileName = restoredCoverName
                            }
                        } else {
                            guard inspected.manifest.version < 2 else {
                                throw LibraryBackupError.archiveUnreadable
                            }
                            book.coverFileName = nil
                        }
                    }
                    if needsImport {
                        records.books[index] = book
                    } else {
                        // Never hand SwiftData objects to the file worker or mutate
                        // them while an await could let another import take place.
                        if let snapshot {
                            let repair = try await Task.detached(priority: .utility) { [book] in
                                try await planRepair(snapshot, from: book, staged: stagedBookURL, books: directories.books)
                            }.value
                            try Task.checkCancellation()
                            if let repair {
                                if Self.needsComicOrderCheck(book) { unverifiedOrder.append(book.title) }
                                repairs.append(repair)
                            }
                            else { try? fileManager.removeItem(at: stagedBookURL) }
                        }
                        if let validatedCoverURL {
                            try? fileManager.removeItem(at: validatedCoverURL)
                        }
                    }
                }

                for book in records.books
                where existing[book.fileFingerprint] == nil {
                    let stagedBook = stagingRoot.appendingPathComponent(
                        book.localFileName,
                        isDirectory: false
                    )
                    guard fileManager.fileExists(atPath: stagedBook.path) else {
                        // Duplicate fingerprints inside a hand-edited archive
                        // are ignored by merge; only the first needs a file.
                        continue
                    }
                    let finalBook = directories.books.appendingPathComponent(
                        book.localFileName,
                        isDirectory: false
                    )
                    try fileManager.moveItem(at: stagedBook, to: finalBook)
                    movedURLs.append(finalBook)

                    if let coverName = book.coverFileName {
                        let stagedCover = stagingRoot.appendingPathComponent(
                            coverName,
                            isDirectory: false
                        )
                        if fileManager.fileExists(atPath: stagedCover.path) {
                            let finalCover = directories.covers.appendingPathComponent(
                                coverName,
                                isDirectory: false
                            )
                            try fileManager.moveItem(at: stagedCover, to: finalCover)
                            movedURLs.append(finalCover)
                        }
                    }
                }
            }

            var cropFiles = [CropRestore]()
            let restored = try Self.merge(
                records: records,
                scopes: scopes,
                into: context,
                cropFiles: &cropFiles
            )
            await restoreLearningMedia(cropFiles, from: inspected.archive,
                                       stagingRoot: stagingRoot, movedURLs: &movedURLs)
            // No suspension between the final identity check, switching the
            // shelf references and saving. A failed save removes only our copies.
            try Task.checkCancellation()
            if !repairs.isEmpty {
                let latest = try context.fetch(FetchDescriptor<BookRecord>())
                let byID = Dictionary(latest.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
                for repair in repairs {
                    let copy = repair.copy
                    guard let row = byID[copy.id], !row.isDeleted,
                          row.fileFingerprint == copy.fingerprint, row.sourceFormat == copy.format,
                          row.localFileName == copy.name,
                          try fileVersion(repair.current, title: copy.title) == repair.version
                    else { throw LibraryBackupError.unverifiedBook(copy.title) }
                    let destination = directories.books.appendingPathComponent(repair.staged.lastPathComponent)
                    try fileManager.moveItem(at: repair.staged, to: destination)
                    movedURLs.append(destination)
                    switched.append((row, copy.name))
                    row.localFileName = destination.lastPathComponent
                }
            }
            try commit(context)

            // After the books are in, so each record finds its book; a bad
            // record is reported and skipped, never failing the restore.
            let comicStates = await restoreComicStates(
                from: inspected.archive,
                archiveBooks: records.books,
                context: context
            )

            let screenshotFailures = restoreScreenshotComics(records.screenshotComics, context: context)

            let didRestoreSettings = restoredDefaults != nil
            if let values = restoredDefaults {
                Self.restoreDefaults(values, defaults: defaults)
            }

            // After the settings scope, so that an archive which carries both
            // cannot end up with two disagreeing copies of the schedule: the
            // manifest's regimen is the one that travels unconditionally, so
            // it is the one that wins.
            let inheritedProfile = inspected.manifest.profile
            if let inheritedProfile {
                LibraryBackupPolicyStore.apply(
                    inheritedProfile,
                    lastAutomaticBackupAt: inspected.manifest.createdAt,
                    defaults: defaults
                )
            }

            let info = LibraryBackupArchiveInfo(
                url: sourceURL,
                createdAt: inspected.manifest.createdAt,
                appVersion: inspected.manifest.appVersion,
                appBuild: inspected.manifest.appBuild,
                scopes: scopes,
                summary: inspected.manifest.summary,
                fileSize: fileSize(at: sourceURL),
                unverifiedOrder: unverifiedOrder
            )
            return LibraryBackupRestoreResult(
                archive: info,
                restored: restored,
                didRestoreSettings: didRestoreSettings,
                inheritedProfile: inheritedProfile,
                screenshotFailures: screenshotFailures,
                comicStates: comicStates
            )
        } catch let error as LibraryBackupError {
            undoRestore()
            throw error
        } catch {
            undoRestore()
            throw LibraryBackupError.storageUnavailable
        }
    }

    private func validatedDefaults(in inspected: InspectedPayload) async throws -> [String: BackupDefaultValue]? {
        let scopes = inspected.manifest.resolvedScopes
        let restoredDefaults: [String: BackupDefaultValue]?
        if scopes.contains(.settings) {
            let defaultsData = try await data(
                at: Self.defaultsPath,
                in: inspected.archive,
                maximumBytes: Self.maximumMetadataBytes
            )
            guard let values = try? Self.decoder.decode(
                [String: BackupDefaultValue].self,
                from: defaultsData
            ) else {
                throw LibraryBackupError.archiveUnreadable
            }
            restoredDefaults = values
        } else {
            restoredDefaults = nil
        }
        return restoredDefaults
    }

    /// A manifest is enough to list a backup, never to declare its books
    /// recoverable. Check one staged copy at a time, without touching SwiftData.
    /// A legacy conversion can be recovered into an empty shelf or saved
    /// separately. Without independent provenance it must never authorize
    /// pruning or replacing a backup, even if the container looks pristine.
    func verifyArchive(at url: URL, allowingInferredCopies: Bool = false) async throws -> Bool {
        let inspected = try await verifiedPayload(at: url, allowingInferredCopies: allowingInferredCopies)
        return inspected.manifest.resolvedScopes.contains(.library) && inspected.records?.books.isEmpty == false
    }

    func verifiedContents(at url: URL) async throws -> LibraryBackupPruner.Contents {
        try await recoveryKeys(for: verifiedPayload(at: url, allowingInferredCopies: false))
    }

    /// A failed publication cannot replace another copy. Its readable records
    /// can still tell us what would be lost by deleting the damaged archive.
    func requiredContents(at url: URL) async throws -> LibraryBackupPruner.Contents {
        try await recoveryKeys(for: inspectPayload(at: url, includesRecords: true))
    }

    private func recoveryKeys(for payload: InspectedPayload) async throws -> LibraryBackupPruner.Contents {
        guard let records = payload.records else { throw LibraryBackupError.archiveUnreadable }
        let scopes = payload.manifest.resolvedScopes
        var keys = Set<String>()
        var counters = [String: [String: Double]]()
        var books = [UUID: String]()
        for book in records.books {
            guard books.updateValue(book.fileFingerprint, forKey: book.id) == nil else {
                throw LibraryBackupError.archiveUnreadable
            }
            if scopes.contains(.library) { keys.insert("book:" + book.fileFingerprint) }
            if scopes.contains(.reading), book.lastReadLocatorJSON != nil || book.lastReadProgress > 0 ||
                book.activityData != nil || book.totalReadingSeconds > 0 {
                keys.insert("progress:" + book.fileFingerprint)
                var values = [String: Double]()
                if book.totalReadingSeconds > 0 { values["total"] = book.totalReadingSeconds }
                if let data = book.activityData {
                    let activity = try JSONDecoder().decode(ReadingActivity.self, from: data)
                    for (day, row) in activity.days {
                        if row.seconds > 0 { values[day + ":s"] = row.seconds }
                        if row.queries > 0 { values[day + ":q"] = Double(row.queries) }
                    }
                }
                if !values.isEmpty {
                    // A query-only record without a locator or duration does not
                    // update a book already imported from a separate library.
                    let detached = !scopes.contains(.library) && book.totalReadingSeconds <= 0 && book.lastReadLocatorJSON == nil
                    let key = (detached ? "reading-only:" : "activity:") + book.fileFingerprint
                    guard counters.updateValue(values, forKey: key) == nil else { throw LibraryBackupError.archiveUnreadable }
                }
            }
        }
        // Book IDs are local to a database. Only a publication, never a
        // reading/learning reference, supplies the corresponding book key.
        func owner(_ id: UUID?) -> String {
            guard let id else { return "detached" }
            return books[id].map { "book:" + $0 } ?? "unresolved:" + id.uuidString
        }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        @discardableResult
        func include<T: Encodable>(_ kind: String, _ row: T, book: UUID? = nil) throws -> String {
            let digest = SHA256.hash(data: try encoder.encode(row))
            let key = kind + ":" + Data(digest).base64EncodedString() + ":" + owner(book)
            keys.insert(key)
            return key
        }
        if scopes.contains(.reading) {
            for mark in records.bookmarks {
                try include("bookmark", [mark.id.uuidString, mark.locatorJSON], book: mark.bookID)
            }
            for note in records.annotations {
                try include("annotation", [note.id.uuidString, note.locatorJSON, note.selectedText,
                                           note.noteText, note.anchorJSON ?? ""], book: note.bookID)
            }
        }
        guard scopes.contains(.learning) else { return .init(keys: keys, counters: counters) }
        // An unchanged UUID file name does not prove the archived crop survived.
        func includeCrop(_ name: String?, record: String) async throws {
            guard let name else { return }
            guard LearningMediaStore.isValid(name) else { throw LibraryBackupError.archiveUnreadable }
            try Task.checkCancellation()
            let bytes = try await data(at: Self.learningMediaPrefix + name, in: payload.archive,
                                       maximumBytes: Self.maximumLearningMediaBytes)
            keys.insert("crop:" + record + ":" + Data(SHA256.hash(data: bytes)).base64EncodedString())
        }
        // Bind the actual saved review to its card and to the books in its history.
        func review(_ data: Data?, card: String, book: UUID?) throws {
            guard let data else { return }
            let links = WordReviewState.decode(data).history.map { owner($0.bookID) }
            try include("review", [card, data.base64EncodedString()] + links, book: book)
        }
        for word in records.words {
            let key = try include("word", [word.lookupKey, word.surfaceForm, String(word.isFavorite)], book: word.sourceBookID)
            let history = "lookup:\(key):\(word.id):\(word.createdAt.timeIntervalSince1970):\(word.isInHistory)"
            counters[history] = ["count": Double(word.lookupCount), "last": word.lastLookedUpAt.timeIntervalSince1970]
            try review(word.reviewData, card: "word:" + word.lookupKey, book: word.sourceBookID)
        }
        for item in records.favorites {
            let key = try include("favorite", item, book: item.bookID)
            try await includeCrop(item.cropFileName, record: key)
            try review(item.reviewData, card: "favorite:" + item.favoriteKey, book: item.bookID)
        }
        for item in records.grammarNotes ?? [] { try include("grammar", item, book: item.bookID) }
        for item in records.encounters ?? [] {
            let key = try include("encounter", item, book: item.bookID)
            try await includeCrop(item.cropFileName, record: key)
        }
        for item in records.readSentences ?? [] { try include("sentence", item, book: item.bookID) }
        for item in records.scheduleLinks ?? [] { try include("schedule", item, book: item.bookID) }
        for item in records.cardNotes ?? [] { try include("cardNote", item) }
        for item in records.fsrsStates ?? [] { try include("fsrs", item) }
        for item in records.learningItems ?? [] { try include("item", item) }
        for item in records.learningItemSources ?? [] { try include("source", item) }
        for item in records.grammarLevels ?? [] { try include("level", item) }
        for item in records.quizSets ?? [] { try include("quiz", item) }
        for item in records.quizQuestions ?? [] { try include("question", item) }
        for item in records.quizAnswers ?? [] { try include("answer", item) }
        return .init(keys: keys, counters: counters)
    }

    private func verifiedPayload(at url: URL, allowingInferredCopies: Bool) async throws -> InspectedPayload {
        let inspected = try await inspectPayload(at: url, includesRecords: true)
        _ = try await validatedDefaults(in: inspected)
        guard let records = inspected.records else { throw LibraryBackupError.archiveUnreadable }
        guard inspected.manifest.resolvedScopes.contains(.library), !records.books.isEmpty else { return inspected }
        let staging = fileManager.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try fileManager.createDirectory(at: staging, withIntermediateDirectories: true)
        defer { try? fileManager.removeItem(at: staging) }
        for book in records.books {
            try Task.checkCancellation()
            let file = staging.appendingPathComponent(uniqueRestoredName(preservingExtensionOf: book.localFileName))
            defer { try? fileManager.removeItem(at: file) }
            do {
                _ = try await stagePublication(book, in: inspected, at: file, local: nil,
                                               allowingInferredCopies: allowingInferredCopies)
                if let name = book.coverFileName {
                    let path = Self.coversPrefix + name
                    if inspected.manifest.version < 2, try await inspected.archive.get(path) == nil { continue }
                    let cover = staging.appendingPathComponent(UUID().uuidString)
                    defer { try? fileManager.removeItem(at: cover) }
                    try await extractValidated(path: path, from: inspected.archive, to: cover,
                                               maximumBytes: Self.maximumCoverBytes,
                                               expectedSHA256: book.archivedCoverSHA256, expectedSize: book.archivedCoverSize)
                }
            } catch {
                try Task.checkCancellation()
                throw LibraryBackupError.invalidBackupCopy(book.title)
            }
        }
        return inspected
    }

    /// Used before publishing an export, before pruning, and on both restore
    /// paths. The archive digest describes its bytes, not their original source.
    private func stagePublication(
        _ book: BackupBook, in inspected: InspectedPayload, at url: URL, local: LocalCopy?,
        allowingInferredCopies: Bool = true
    ) async throws -> String {
        let hash = try await extractValidated(
            path: Self.booksPrefix + book.localFileName, from: inspected.archive, to: url,
            maximumBytes: Self.maximumPublicationBytes, expectedSHA256: book.archivedFileSHA256,
            expectedSize: book.archivedFileSize
        )
        let title = local?.title ?? book.title
        let format = BookFormat(rawValue: local?.format ?? book.sourceFormat)
        let ext = url.pathExtension.lowercased()
        let original = hash == book.fileFingerprint.lowercased()
        let directCBZ = [book.localFileName, local?.name ?? ""].contains { $0.lowercased().hasSuffix("-direct.cbz") }
        if ext == "pdf" || format == .pdf || (format == .epub && ext == "epub") || directCBZ {
            guard original else { throw LibraryBackupError.unverifiedBook(title) }
        }
        if format == .text || format == .docx || ext == "cbz" {
            let album = inspected.records?.screenshotComics?.first { $0.fingerprint == book.fileFingerprint }
            if let album, album.record.source != ScreenshotComicMarker.source(fileFingerprint: book.fileFingerprint) {
                throw LibraryBackupError.unverifiedBook(title)
            }
            var comic: BackupComicCopy?
            if ext == "cbz" {
                if original { comic = .direct }
                else if album != nil { comic = .generated }
                else { comic = .conversion(named: book.localFileName) }
                guard comic != .inferred || allowingInferredCopies else {
                    throw LibraryBackupError.unverifiedBook(title)
                }
            }
            do {
                let importer = EPUBImportService(rootDirectoryURL: rootDirectoryURL)
                guard try await importer.readableConversion(
                    at: url, comic: comic, expectedPages: album?.record.pages.map(\.sha256)
                ) else { throw LibraryBackupError.unverifiedBook(title) }
            } catch {
                try Task.checkCancellation()
                throw LibraryBackupError.unverifiedBook(title)
            }
        }
        return hash
    }

    private struct LocalCopy: Sendable {
        let id: UUID
        let title, name, format, fingerprint: String

        @MainActor init(_ row: BookRecord) {
            id = row.id
            title = row.title
            name = row.localFileName
            format = row.sourceFormat
            fingerprint = row.fileFingerprint
        }
    }

    private struct FileVersion: Equatable, Sendable {
        let inode, size: UInt64
        let modified: Date
    }

    private struct PendingRepair: Sendable {
        let copy: LocalCopy
        let current, staged: URL
        let version: FileVersion?
    }

    private func fileVersion(_ url: URL, title: String) throws -> FileVersion? {
        do {
            let attrs = try fileManager.attributesOfItem(atPath: url.path)
            guard attrs[.type] as? FileAttributeType == .typeRegular,
                  let inode = attrs[.systemFileNumber] as? NSNumber,
                  let size = attrs[.size] as? NSNumber, let modified = attrs[.modificationDate] as? Date
            else { throw LibraryBackupError.unverifiedBook(title) }
            return FileVersion(inode: inode.uint64Value, size: size.uint64Value, modified: modified)
        } catch CocoaError.fileReadNoSuchFile { return nil }
        catch CocoaError.fileNoSuchFile { return nil }
        catch { throw LibraryBackupError.unverifiedBook(title) }
    }

    private func planRepair(
        _ copy: LocalCopy, from backup: BackupBook, staged: URL, books: URL
    ) async throws -> PendingRepair? {
        let uncertain = LibraryBackupError.unverifiedBook(copy.title)
        guard Self.isSafeLeafName(copy.name) else { throw uncertain }
        let current = books.appendingPathComponent(copy.name)
        let version = try fileVersion(current, title: copy.title)
        let archived = backup.archivedFileSHA256?.lowercased()
        let direct = archived == copy.fingerprint.lowercased()
        let type = BookFormat(rawValue: copy.format)
        let savedPages = ScreenshotComicMarker.isScreenshotComic(fileFingerprint: copy.fingerprint)
            ? screenshotComicStore().record(for: copy.id)?.pages.map(\.sha256) : nil
        let converted = type == .docx || type == .text ||
            (type == .comic && current.pathExtension.lowercased() == "cbz" && !direct)
        let importer = EPUBImportService(rootDirectoryURL: rootDirectoryURL)
        do {
            if version != nil {
                // A regenerated book or an appended screenshot comic may be
                // newer than this archive but still use the same source ID.
                if converted {
                    let comic: BackupComicCopy? = type == .comic
                        ? (savedPages == nil ? .conversion(named: copy.name) : .generated) : nil
                    if comic == .inferred, try digest(at: current).sha256 == copy.fingerprint.lowercased() {
                        // A healthy opaque original disproves this archive's inferred conversion.
                        throw uncertain
                    }
                    if try await importer.readableConversion(at: current, comic: comic,
                                                             expectedPages: savedPages) {
                        // A legacy UUID and a self-consistent ZIP cannot establish
                        // page order. Compare Readium's actual pages independently
                        // when both copies decode. Neither wins a disagreement.
                        if type == .comic, savedPages == nil,
                           comic == .inferred || Self.needsComicOrderCheck(backup) {
                            let localPages = try await importer.libraryComicPages(localFileName: copy.name)
                            guard try await importer.readableConversion(
                                at: staged, comic: .generated, expectedPages: localPages.fingerprints
                            ) else { throw LibraryBackupError.conflictingComicPages(copy.title) }
                        }
                        return nil
                    }
                } else {
                    // Legacy archives have no copy hash. Leave a readable local
                    // original alone when its own source fingerprint agrees.
                    let hash = try digest(at: current).sha256
                    if hash == copy.fingerprint.lowercased() { return nil }
                    guard direct else { throw uncertain }
                }
            }
            guard archived != nil, current.pathExtension.lowercased() == staged.pathExtension.lowercased()
            else { throw uncertain }
            // An appended local album can have more pages than its backup.
            // Do not repair it with a different set of pages under its newer record.
            if let savedPages {
                guard try await importer.readableConversion(at: staged, comic: .generated, expectedPages: savedPages)
                else { throw uncertain }
            }
        } catch LibraryBackupError.conflictingComicPages(let title) {
            throw LibraryBackupError.conflictingComicPages(title)
        } catch { throw uncertain }
        return PendingRepair(copy: copy, current: current, staged: staged, version: version)
    }

    private func readableCrop(_ url: URL) -> Bool {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return false }
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
                                        kCGImageSourceThumbnailMaxPixelSize: LearningMediaStore.maximumSide,
                                        kCGImageSourceShouldCacheImmediately: true]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) != nil &&
            CGImageSourceGetStatusAtIndex(source, 0) == .statusComplete
    }

    @MainActor
    private func restoreLearningMedia(
        _ requests: [CropRestore],
        from archive: Archive,
        stagingRoot: URL,
        movedURLs: inout [URL]
    ) async {
        var restored = [String: String]()
        for request in requests {
            let name = request.name
            let local = request.local.flatMap { LearningMediaStore.isValid($0) ? media.url(for: $0) : nil }
            if let local, readableCrop(local) { continue }
            if let saved = restored[name] {
                if local == nil || readableCrop(media.url(for: saved)) { request.attach(saved) }
                continue
            }
            let staged = stagingRoot.appendingPathComponent("media-" + name, isDirectory: false)
            defer { try? fileManager.removeItem(at: staged) }
            do {
                try await extractValidated(
                    path: Self.learningMediaPrefix + name,
                    from: archive,
                    to: staged,
                    maximumBytes: Self.maximumLearningMediaBytes,
                    expectedSHA256: nil,
                    expectedSize: nil
                )
                if local != nil && !readableCrop(staged) { continue }
                // Never overwrite another record's file. Rollback removes only newly created copies.
                let target = media.url(for: name)
                var saved = name
                if !fileManager.contentsEqual(atPath: target.path, andPath: staged.path) {
                    if fileManager.fileExists(atPath: target.path) { saved = UUID().uuidString + ".jpg" }
                    try fileManager.createDirectory(at: media.directory, withIntermediateDirectories: true)
                    try fileManager.moveItem(at: staged, to: media.url(for: saved))
                    movedURLs.append(media.url(for: saved))
                }
                restored[name] = saved
                request.attach(saved)
            } catch {
                // Missing optional media must not detach an existing image or abort the other records.
                continue
            }
        }
    }

    /// Merges the archive's comic records into the books they belong to,
    /// found by content fingerprint (so a book restored under a new ID, or
    /// one already here, gets its own records and a namesake does not).
    @MainActor
    private func restoreComicStates(
        from archive: Archive,
        archiveBooks: [BackupBook],
        context: ModelContext
    ) async -> ComicStateRestoreReport {
        guard (try? await archive.get(ComicStateBackup.entryPath)) != nil else {
            return ComicStateRestoreReport()
        }
        let payload: Data
        do {
            payload = try await data(
                at: ComicStateBackup.entryPath,
                in: archive,
                maximumBytes: Self.maximumMetadataBytes
            )
        } catch {
            return ComicStateRestoreReport(present: true, skipped: ["漫画记录无法读取"])
        }
        let decoded = ComicStateBackup.decode(payload)
        var localByFingerprint: [String: UUID] = [:]
        for book in (try? context.fetch(FetchDescriptor<BookRecord>())) ?? []
        where localByFingerprint[book.fileFingerprint] == nil {
            localByFingerprint[book.fileFingerprint] = book.id
        }
        var archiveFingerprints: [String: String] = [:]
        for book in archiveBooks {
            archiveFingerprints[book.id.uuidString.lowercased()] = book.fileFingerprint
        }
        return ComicStateBackup.restore(
            decoded,
            archiveFingerprints: archiveFingerprints,
            into: comicStateStore()
        ) { record in
            localByFingerprint[record.fingerprint]
                ?? record.sourceFingerprint.flatMap { localByFingerprint[$0] }
        }
    }

    // MARK: - Validation

    private struct InspectedPayload {
        let archive: Archive
        let manifest: BackupManifest
        let records: BackupRecords?
    }

    private func inspectPayload(
        at sourceURL: URL,
        includesRecords: Bool
    ) async throws -> InspectedPayload {
        guard sourceURL.isFileURL,
              let archive = try? await Archive(url: sourceURL, accessMode: .read)
        else {
            throw LibraryBackupError.archiveUnreadable
        }

        let manifestData = try await data(
            at: Self.manifestPath,
            in: archive,
            maximumBytes: Self.maximumMetadataBytes
        )
        guard let manifest = try? Self.decoder.decode(
            BackupManifest.self,
            from: manifestData
        ) else {
            throw LibraryBackupError.archiveUnreadable
        }
        guard manifest.version > 0,
              manifest.version <= Self.currentVersion
        else {
            throw LibraryBackupError.incompatibleArchive
        }
        guard !manifest.resolvedScopes.isEmpty else {
            throw LibraryBackupError.archiveUnreadable
        }

        var records: BackupRecords?
        if includesRecords {
            let recordsData = try await data(
                at: Self.recordsPath,
                in: archive,
                maximumBytes: Self.maximumMetadataBytes
            )
            guard let decoded = try? Self.decoder.decode(
                BackupRecords.self,
                from: recordsData
            ) else {
                throw LibraryBackupError.archiveUnreadable
            }
            try Self.validate(
                decoded,
                scopes: manifest.resolvedScopes,
                archiveVersion: manifest.version
            )
            records = decoded
        }
        return InspectedPayload(
            archive: archive,
            manifest: manifest,
            records: records
        )
    }

    private static func validate(
        _ records: BackupRecords,
        scopes: Set<LibraryBackupScope>,
        archiveVersion: Int
    ) throws {
        let declaredRestoreBytes = records.books.reduce(UInt64(0)) { partial, book in
            let publication = UInt64(max(book.archivedFileSize ?? 0, 0))
            let cover = UInt64(max(book.archivedCoverSize ?? 0, 0))
            return partial.addingReportingOverflow(publication).overflow
                ? Self.maximumRestoreBytes + 1
                : partial + publication + cover
        }
        guard declaredRestoreBytes <= Self.maximumRestoreBytes else {
            throw LibraryBackupError.archiveEntryTooLarge
        }
        let totalCount = records.books.count
            + records.bookmarks.count
            + records.annotations.count
            + records.favorites.count
            + records.words.count
            + (records.encounters ?? []).count
            + (records.readSentences ?? []).count
            + (records.learningItems ?? []).count
            + (records.learningItemSources ?? []).count
            + (records.quizQuestions ?? []).count
            + (records.quizAnswers ?? []).count
        guard totalCount <= maximumRecordCount else {
            throw LibraryBackupError.archiveUnreadable
        }
        guard records.books.allSatisfy({
            !$0.fileFingerprint.isEmpty
                && isSafeLeafName($0.localFileName)
                && ($0.coverFileName.map(isSafeLeafName) ?? true)
        }) else {
            throw LibraryBackupError.archiveUnreadable
        }
        if archiveVersion >= 2, scopes.contains(.library) {
            guard records.books.allSatisfy({ book in
                isSHA256(book.archivedFileSHA256)
                    && isValidSize(
                        book.archivedFileSize,
                        maximum: maximumPublicationBytes
                    )
                    && (
                        book.coverFileName == nil
                            || (
                                isSHA256(book.archivedCoverSHA256)
                                    && isValidSize(
                                        book.archivedCoverSize,
                                        maximum: maximumCoverBytes
                                    )
                            )
                    )
            }) else {
                throw LibraryBackupError.archiveUnreadable
            }
        }
        if !scopes.contains(.reading),
           !records.bookmarks.isEmpty || !records.annotations.isEmpty
        {
            throw LibraryBackupError.archiveUnreadable
        }
        if !scopes.contains(.learning),
           !records.favorites.isEmpty || !records.words.isEmpty || !(records.grammarNotes ?? []).isEmpty
            || !(records.encounters ?? []).isEmpty || !records.learningFoundation.isEmpty
        {
            throw LibraryBackupError.archiveUnreadable
        }
    }

    private static func isSafeLeafName(_ name: String) -> Bool {
        guard !name.isEmpty,
              name != ".",
              name != "..",
              !name.contains("/"),
              !name.contains("\\"),
              !name.contains("\0")
        else { return false }
        return URL(fileURLWithPath: name).lastPathComponent == name
    }

    private static func isSHA256(_ value: String?) -> Bool {
        guard let value, value.count == 64 else { return false }
        return value.unicodeScalars.allSatisfy {
            (48 ... 57).contains($0.value)
                || (65 ... 70).contains($0.value)
                || (97 ... 102).contains($0.value)
        }
    }

    private static func isValidSize(
        _ value: Int64?,
        maximum: UInt64
    ) -> Bool {
        guard let value, value >= 0 else { return false }
        return UInt64(value) <= maximum
    }

    // MARK: - Archive helpers

    private static var decoder: JSONDecoder {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        return decoder
    }

    private func directoriesOrThrow() throws -> (books: URL, covers: URL) {
        do {
            return try LibraryPaths.prepareDirectories(
                fileManager: fileManager,
                rootDirectoryURL: rootDirectoryURL
            )
        } catch {
            throw LibraryBackupError.storageUnavailable
        }
    }

    private func add(
        data: Data,
        at path: String,
        to archive: Archive
    ) async throws {
        try await archive.addEntry(
            with: path,
            type: .file,
            uncompressedSize: Int64(data.count),
            compressionMethod: .deflate
        ) { position, size in
            let start = min(max(Int(position), 0), data.count)
            let end = min(start + size, data.count)
            return data.subdata(in: start ..< end)
        }
    }

    private func addFile(
        at url: URL,
        path: String,
        to archive: Archive
    ) async throws {
        guard fileManager.isReadableFile(atPath: url.path) else {
            throw LibraryBackupError.archiveCreationFailed
        }
        // Publications are already compressed containers in most cases.
        try await archive.addEntry(
            with: path,
            fileURL: url,
            compressionMethod: .none
        )
    }

    private func data(
        at path: String,
        in archive: Archive,
        maximumBytes: UInt64
    ) async throws -> Data {
        guard let entry = try? await archive.get(path),
              entry.type == .file,
              entry.uncompressedSize <= maximumBytes
        else {
            throw LibraryBackupError.archiveUnreadable
        }
        let buffer = ChunkBuffer(maximumBytes: maximumBytes)
        do {
            _ = try await archive.extract(entry) { chunk in
                try buffer.append(chunk)
            }
            return try buffer.result()
        } catch let error as LibraryBackupError {
            throw error
        } catch {
            throw LibraryBackupError.archiveUnreadable
        }
    }

    @discardableResult
    private func extractValidated(
        path: String,
        from archive: Archive,
        to destinationURL: URL,
        maximumBytes: UInt64,
        expectedSHA256: String?,
        expectedSize: Int64?
    ) async throws -> String {
        guard let entry = try? await archive.get(path),
              entry.type == .file
        else {
            throw LibraryBackupError.archiveUnreadable
        }
        guard entry.uncompressedSize <= maximumBytes else {
            throw LibraryBackupError.archiveEntryTooLarge
        }
        do {
            _ = try await archive.extract(entry, to: destinationURL)
        } catch {
            throw LibraryBackupError.archiveUnreadable
        }
        let value = try await Task.detached(priority: .utility) { try digest(at: destinationURL) }.value
        if let expectedSize, value.size != expectedSize {
            throw LibraryBackupError.archiveUnreadable
        }
        if let expectedSHA256,
           value.sha256.caseInsensitiveCompare(expectedSHA256) != .orderedSame
        {
            throw LibraryBackupError.archiveUnreadable
        }
        return value.sha256
    }

    private func digest(at url: URL) throws -> (sha256: String, size: Int64) {
        do {
            let handle = try FileHandle(forReadingFrom: url)
            defer { try? handle.close() }
            var hasher = SHA256()
            var size: Int64 = 0
            while let data = try handle.read(upToCount: 1_048_576), !data.isEmpty {
#if DEBUG
                digestChunkObserver?(url, data.count, Thread.isMainThread)
#endif
                hasher.update(data: data)
                size += Int64(data.count)
            }
            let hash = hasher.finalize()
                .map { String(format: "%02x", $0) }
                .joined()
            return (hash, size)
        } catch {
            throw LibraryBackupError.storageUnavailable
        }
    }

    private func uniqueRestoredName(
        preservingExtensionOf originalName: String
    ) -> String {
        let pathExtension = URL(fileURLWithPath: originalName).pathExtension
        let base = UUID().uuidString.lowercased()
        // Keep the importer's origin marker through every later backup.
        if let suffix = ["-direct.cbz", "-converted.cbz", "-mobi.cbz"].first(where: {
            originalName.lowercased().hasSuffix($0)
        }) { return base + suffix }
        return pathExtension.isEmpty ? base : "\(base).\(pathExtension)"
    }

    private func fileSize(at url: URL) -> Int64 {
        let values = try? url.resourceValues(forKeys: [.fileSizeKey])
        return Int64(values?.fileSize ?? 0)
    }

    fileprivate final class ChunkBuffer: @unchecked Sendable {
        private let lock = NSLock()
        private let maximumBytes: UInt64
        private var storage = Data()
        private var overflowed = false

        init(maximumBytes: UInt64) {
            self.maximumBytes = maximumBytes
        }

        func append(_ chunk: Data) throws {
            lock.lock()
            defer { lock.unlock() }
            guard !overflowed,
                  UInt64(storage.count) + UInt64(chunk.count) <= maximumBytes
            else {
                overflowed = true
                throw LibraryBackupError.archiveEntryTooLarge
            }
            storage.append(chunk)
        }

        func result() throws -> Data {
            lock.lock()
            defer { lock.unlock() }
            guard !overflowed else {
                throw LibraryBackupError.archiveEntryTooLarge
            }
            return storage
        }
    }
}

import CryptoKit
import Foundation
import ImageIO
import PDFKit
@preconcurrency import ReadiumShared
@preconcurrency import ReadiumStreamer
import ReadiumZIPFoundation
import UIKit
import UniformTypeIdentifiers

/// Which way a comic's pages turn (2.2.0). Stored in the book's
/// `readerDetectedPublicationLayout` as the file declared it; the reader's own
/// choice is kept apart in `ComicBookStateStore`.
///
/// 2.6.0 adds 竖向条漫: the pages run top to bottom as one strip, scrolled
/// rather than turned. Android stores the same raw value ("comic-webtoon").
enum ComicReadingDirection: String, Codable, Sendable, CaseIterable {
    case rightToLeft = "comic-rtl"
    case leftToRight = "comic-ltr"
    case webtoon = "comic-webtoon"

    var title: String {
        switch self {
        case .rightToLeft: return "从右往左（日漫）"
        case .leftToRight: return "从左往右"
        case .webtoon: return "竖向条漫"
        }
    }

    /// The three-way switch of the comic settings and of 截图成册 (2.6.0).
    var shortTitle: String {
        switch self {
        case .rightToLeft: return "从右往左"
        case .leftToRight: return "从左往右"
        case .webtoon: return "竖向条漫"
        }
    }

    /// Whether the blocks of a page are put in order right to left (the
    /// reading order of 整页翻译 and of a card's context): a right-to-left
    /// comic, or a vertical one in Japanese (or of unknown language), whose
    /// balloons side by side still read that way.
    func readsBlocksRightToLeft(language: String?) -> Bool {
        switch self {
        case .rightToLeft: return true
        case .leftToRight: return false
        case .webtoon: return ComicReadingDirection.fallback(language: language) == .rightToLeft
        }
    }

    /// When the file does not say: right to left for Japanese and for books
    /// of unknown language, as most comics read in Jerreader are manga.
    static func fallback(language: String?) -> ComicReadingDirection {
        let tag = language?.lowercased() ?? ""
        if tag.isEmpty || tag.hasPrefix("ja") { return .rightToLeft }
        return .leftToRight
    }

    /// The direction a comic opens in: the one the file or the reader set
    /// (`explicit`: a stored layout, a declared right-to-left progression, a
    /// detected strip), else the one its language implies.
    static func opening(explicit: ComicReadingDirection?, language: String?) -> ComicReadingDirection {
        explicit ?? .fallback(language: language)
    }

    /// The choice to store before a comic's language changes (2.9.0, the
    /// card's 本书都用这个源语言): a comic whose direction only the language
    /// decides would turn its pages the other way once the language
    /// changes, so the direction it has now is stored as the reader's own
    /// choice first. Nil when nothing needs storing: the direction is
    /// already explicit or already the reader's choice.
    static func overrideToKeep(
        explicit: ComicReadingDirection?,
        storedOverride: ComicReadingDirection?,
        current: ComicReadingDirection
    ) -> ComicReadingDirection? {
        guard explicit == nil, storedOverride == nil else { return nil }
        return current
    }
}

/// Turns comics into the library's comic copy (2.2.0): a CBZ of the page
/// images in reading order with a ComicInfo.xml, or the PDF itself. The
/// file the reader picked is only read; DRM is refused, never removed.
extension EPUBImportService {
    /// AZW3, MOBI or CBZ, by extension.
    func importComicFile(
        from sourceURL: URL,
        existingFingerprints: Set<String>
    ) async throws -> ImportedBook {
        switch sourceURL.pathExtension.lowercased() {
        case "azw3", "mobi":
            return try await importComicMOBI(from: sourceURL, existingFingerprints: existingFingerprints)
        case "cbz":
            return try await importComicCBZ(from: sourceURL, existingFingerprints: existingFingerprints)
        default:
            throw BookImportError.unsupportedFormat
        }
    }

    // MARK: - MOBI / AZW3

    private func importComicMOBI(
        from sourceURL: URL,
        existingFingerprints: Set<String>
    ) async throws -> ImportedBook {
        let fingerprint = try checkedFingerprint(sourceURL, existingFingerprints)
        let data: Data
        do {
            data = try Data(contentsOf: sourceURL, options: .mappedIfSafe)
        } catch {
            throw BookImportError.inaccessibleFile
        }
        let comic: MobiComicExtractor.Comic
        do {
            comic = try MobiComicExtractor.extract(data)
        } catch MobiComicExtractor.Failure.drmProtected {
            throw BookImportError.protectedPublication
        } catch MobiComicExtractor.Failure.notComic {
            throw BookImportError.textMobiUnsupported
        } catch {
            throw BookImportError.invalidComic
        }
        let direction = comic.rightToLeft.map { $0 ? ComicReadingDirection.rightToLeft : .leftToRight }
            ?? .fallback(language: comic.language)
        let title = comic.title ?? fallbackTitle(for: sourceURL)
        let pages = comic.pages
        return try await writeComicArchive(
            title: title,
            author: comic.author,
            language: comic.language,
            direction: direction,
            fingerprint: fingerprint,
            fromMobi: true,
            pageCount: pages.count
        ) { index in
            let page = pages[index]
            return (try MobiComicExtractor.imageData(data, page: page), page.type.fileExtension)
        }
    }

    // MARK: - CBZ

    private func importComicCBZ(
        from sourceURL: URL,
        existingFingerprints: Set<String>
    ) async throws -> ImportedBook {
        let fingerprint = try checkedFingerprint(sourceURL, existingFingerprints)
        let directories = try LibraryPaths.prepareDirectories(fileManager: fileManager, rootDirectoryURL: rootDirectoryURL)
        let localFileName = "\(UUID().uuidString.lowercased())-direct.cbz"
        let localURL = directories.books.appendingPathComponent(localFileName, isDirectory: false)
        var coverFileName: String?
        do {
            try fileManager.copyItem(at: sourceURL, to: localURL)
            let publication = try await openPublication(
                at: localURL,
                expectedFormat: .informalComic,
                invalidError: .invalidComic
            )
            defer { publication.close() }
            guard !publication.readingOrder.isEmpty else { throw BookImportError.invalidComic }
            if let coverData = await publicationCoverData(publication) {
                coverFileName = try storeCover(coverData, in: directories.covers)
            }
            let title = publication.metadata.title?.trimmingCharacters(in: .whitespacesAndNewlines)
                .nonEmpty ?? fallbackTitle(for: sourceURL)
            let author = publication.metadata.authors.map(\.name).joined(separator: "、")
                .trimmingCharacters(in: .whitespacesAndNewlines).nonEmpty ?? "未知作者"
            let language = publication.metadata.languages.first
            let explicit = await explicitComicDirection(in: localURL)
            let direction: ComicReadingDirection = if publication.metadata.readingProgression == .rtl {
                .rightToLeft
            } else if publication.metadata.readingProgression == .ltr {
                .leftToRight
            } else if let explicit {
                explicit
            } else {
                .fallback(language: language)
            }
            return ImportedBook(
                sourceFormat: .comic,
                publicationIdentifier: publication.metadata.identifier,
                title: title,
                author: author,
                language: language,
                localFileName: localFileName,
                coverFileName: coverFileName,
                fileFingerprint: fingerprint,
                comicDirection: direction
            )
        } catch {
            try? fileManager.removeItem(at: localURL)
            removeCover(coverFileName, in: directories.covers)
            throw Self.importError(error)
        }
    }

    private func explicitComicDirection(in cbzURL: URL) async -> ComicReadingDirection? {
        guard let readiumURL = FileURL(url: cbzURL),
              case let .success(.container(asset)) = await assetRetriever.retrieve(url: readiumURL)
        else { return nil }
        let entries = asset.container.entries
        let target = entries.first(where: { $0.string.caseInsensitiveCompare("ComicInfo.xml") == .orderedSame })
            ?? entries.first(where: {
                guard let name = $0.lastPathSegment else { return false }
                return name.caseInsensitiveCompare("ComicInfo.xml") == .orderedSame && !name.hasPrefix("._")
            })
        guard let target,
              let resource = asset.container[target],
              let xmlData = try? await resource.read().get()
        else { return nil }
        return ComicInfoXML.parseExplicitDirection(from: xmlData)
    }

    // MARK: - PDF

    /// A PDF read as a comic: the file is kept as it is and its pages are
    /// drawn as pictures.
    func importComicPDF(
        from sourceURL: URL,
        existingFingerprints: Set<String>
    ) async throws -> ImportedBook {
        let fingerprint = try checkedFingerprint(sourceURL, existingFingerprints)
        let directories = try LibraryPaths.prepareDirectories(fileManager: fileManager, rootDirectoryURL: rootDirectoryURL)
        let localFileName = "\(UUID().uuidString.lowercased()).pdf"
        let localURL = directories.books.appendingPathComponent(localFileName, isDirectory: false)
        var coverFileName: String?
        do {
            try fileManager.copyItem(at: sourceURL, to: localURL)
            let publication = try await openPublication(at: localURL, expectedFormat: .pdf, invalidError: .invalidPDF)
            defer { publication.close() }
            if let coverData = await publicationCoverData(publication) ?? pdfThumbnailData(at: localURL) {
                coverFileName = try storeCover(coverData, in: directories.covers)
            }
            let title = publication.metadata.title?.trimmingCharacters(in: .whitespacesAndNewlines)
                .nonEmpty ?? fallbackTitle(for: sourceURL)
            let author = publication.metadata.authors.map(\.name).joined(separator: "、")
                .trimmingCharacters(in: .whitespacesAndNewlines).nonEmpty ?? "未知作者"
            let language = publication.metadata.languages.first
            return ImportedBook(
                sourceFormat: .comic,
                publicationIdentifier: publication.metadata.identifier,
                title: title,
                author: author,
                language: language,
                localFileName: localFileName,
                coverFileName: coverFileName,
                fileFingerprint: fingerprint,
                comicDirection: .fallback(language: language)
            )
        } catch {
            try? fileManager.removeItem(at: localURL)
            removeCover(coverFileName, in: directories.covers)
            throw Self.importError(error)
        }
    }

    // MARK: - EPUB

    /// Whether a normally chosen EPUB is a comic of one whole picture a page
    /// (2.2.2): every spine document shows exactly one image and nothing
    /// else. Reads only the spine documents and stops at the first one that
    /// is not, so a novel costs one chapter.
    func isImageComicEPUB(at url: URL) async -> Bool {
        guard let publication = try? await openPublication(at: url, expectedFormat: .epub, invalidError: .invalidEPUB) else {
            return false
        }
        defer { publication.close() }
        return await ComicEPUBInspector.analyze(publication, purpose: .automaticDetection).isAutomaticComic
    }

    /// A normally chosen EPUB as a comic when it is one whole picture a page
    /// (2.2.2); nil when it is not, or when its pictures cannot be read, so
    /// the caller imports it as it is with Readium.
    func importAutomaticComicEPUB(
        from sourceURL: URL,
        existingFingerprints: Set<String>
    ) async throws -> ImportedBook? {
        guard await isImageComicEPUB(at: sourceURL) else { return nil }
        do {
            return try await importComicEPUB(
                from: sourceURL,
                existingFingerprints: existingFingerprints,
                explicitlyChosen: false
            )
        } catch BookImportError.invalidComic {
            return nil
        } catch BookImportError.notImageComic {
            return nil
        } catch is ComicEPUBUnsupportedLayoutError {
            return nil
        }
    }

    /// An EPUB as a comic: one page for every picture, in reading order,
    /// a picture shown twice being two pages (2.2.2).
    ///
    /// - Parameter explicitlyChosen: the reader chose 漫画. A spine document
    ///   may then hold several whole pictures one after another, each its
    ///   own page. A layout that cannot become pages without losing or
    ///   changing what the book shows throws
    ///   `ComicEPUBUnsupportedLayoutError`; the shelf then offers 用原版打开.
    func importComicEPUB(
        from sourceURL: URL,
        existingFingerprints: Set<String>,
        explicitlyChosen: Bool = true
    ) async throws -> ImportedBook {
        let fingerprint = try checkedFingerprint(sourceURL, existingFingerprints)
        let publication = try await openPublication(at: sourceURL, expectedFormat: .epub, invalidError: .invalidEPUB)
        defer { publication.close() }
        let analysis = await ComicEPUBInspector.analyze(
            publication,
            purpose: explicitlyChosen ? .explicitComic : .automaticDetection
        )
        if !explicitlyChosen, !analysis.isAutomaticComic {
            throw BookImportError.notImageComic
        }
        let pages = try analysis.comicPages()
        let metadata = comicMetadata(of: publication, sourceURL: sourceURL)
        var cache = ComicEPUBImageCache(pages: pages)
        let imported = try await writeComicArchive(
            title: metadata.title,
            author: metadata.author,
            language: metadata.language,
            direction: metadata.direction,
            fingerprint: fingerprint,
            pageCount: pages.count
        ) { index in
            try await self.comicEPUBPageData(publication, pages[index], cache: &cache)
        }
        return ImportedBook(
            sourceFormat: imported.sourceFormat,
            publicationIdentifier: publication.metadata.identifier,
            title: imported.title,
            author: imported.author,
            language: imported.language,
            localFileName: imported.localFileName,
            coverFileName: imported.coverFileName,
            fileFingerprint: imported.fileFingerprint,
            comicDirection: imported.comicDirection
        )
    }

    /// The bytes of one planned page. A picture several pages show is read
    /// once and kept only until its last page is written.
    private func comicEPUBPageData(
        _ publication: Publication,
        _ page: ComicEPUBInspector.Page,
        cache: inout ComicEPUBImageCache
    ) async throws -> (data: Data, fileExtension: String) {
        let key = page.url.string
        let data: Data
        if let cached = cache.data[key] {
            data = cached
        } else {
            guard let read = await ComicEPUBInspector.data(of: publication, at: page.url),
                  !read.isEmpty
            else { throw BookImportError.invalidComic }
            data = read
        }
        let remaining = (cache.remainingUses[key] ?? 1) - 1
        cache.remainingUses[key] = remaining
        cache.data[key] = remaining > 0 ? data : nil
        return (data, page.fileExtension)
    }

    private func comicMetadata(
        of publication: Publication,
        sourceURL: URL
    ) -> (title: String, author: String?, language: String?, direction: ComicReadingDirection) {
        let language = publication.metadata.languages.first
        let direction: ComicReadingDirection
        switch publication.metadata.readingProgression {
        case .rtl: direction = .rightToLeft
        case .ltr: direction = .leftToRight
        default: direction = .fallback(language: language)
        }
        let title = publication.metadata.title?.trimmingCharacters(in: .whitespacesAndNewlines)
            .nonEmpty ?? fallbackTitle(for: sourceURL)
        let author = publication.metadata.authors.map(\.name).joined(separator: "、")
            .trimmingCharacters(in: .whitespacesAndNewlines).nonEmpty
        return (title, author, language, direction)
    }

    // MARK: - Rebuilding a comic from its EPUB (2.2.2)

    /// Builds a new library copy of an EPUB comic from the EPUB it was made
    /// of, for books 2.2.0–2.2.1 imported with pages missing. The picked EPUB
    /// must be the one the book was imported from (`recordedFingerprint`).
    /// The old copy is only read; the new one gets a new file name, and the
    /// caller switches the book over (or discards the plan).
    func buildComicRegeneration(
        localFileName: String,
        recordedFingerprint: String,
        epubURL: URL
    ) async throws -> ComicRegenerationPlan {
        guard localFileName.lowercased().hasSuffix(".cbz") else {
            throw ComicRegenerationError.notConvertedComic
        }
        guard fileManager.isReadableFile(atPath: epubURL.path) else {
            throw BookImportError.inaccessibleFile
        }
        guard try fileFingerprint(for: epubURL) == recordedFingerprint else {
            throw ComicRegenerationError.differentSource
        }
        let old = try await libraryComicPages(localFileName: localFileName)
        let publication = try await openPublication(at: epubURL, expectedFormat: .epub, invalidError: .invalidEPUB)
        defer { publication.close() }
        let pages = try await ComicEPUBInspector.analyze(publication, purpose: .explicitComic).comicPages()

        // Same count: hash the pictures first, as nothing may need writing.
        if pages.count == old.fingerprints.count {
            var cache = ComicEPUBImageCache(pages: pages)
            var fingerprints: [String] = []
            for page in pages {
                try Task.checkCancellation()
                let data = try await comicEPUBPageData(publication, page, cache: &cache).data
                fingerprints.append(Self.sha256Hex(data))
            }
            if fingerprints == old.fingerprints {
                throw ComicRegenerationError.upToDate(pageCount: pages.count)
            }
        }

        let metadata = comicMetadata(of: publication, sourceURL: epubURL)
        var cache = ComicEPUBImageCache(pages: pages)
        let written = try await writeVerifiedComicArchive(
            title: metadata.title,
            author: metadata.author,
            language: metadata.language,
            direction: metadata.direction,
            pageCount: pages.count,
            makesCover: false
        ) { index in
            try await self.comicEPUBPageData(publication, pages[index], cache: &cache)
        }
        return ComicRegenerationPlan(
            oldLocalFileName: localFileName,
            newLocalFileName: written.localFileName,
            oldPageHrefs: old.hrefs,
            newPageLocatorJSON: written.pageLocatorJSON,
            pageMapping: ComicPageRemap.mapping(old: old.fingerprints, new: written.pageFingerprints)
        )
    }

    /// Removes the copy a plan made, when the reader does not switch to it.
    func discardComicRegeneration(_ plan: ComicRegenerationPlan) {
        try? removeFiles(localFileName: plan.newLocalFileName, coverFileName: nil)
    }

    /// The SHA-256 and reading-order href of every page of a library CBZ,
    /// read without changing the file or its modification time.
    func libraryComicPages(localFileName: String) async throws -> (fingerprints: [String], hrefs: [String]) {
        let url = try LibraryPaths.bookURL(
            fileName: localFileName,
            fileManager: fileManager,
            rootDirectoryURL: rootDirectoryURL
        )
        guard fileManager.isReadableFile(atPath: url.path) else { throw BookImportError.inaccessibleFile }
        let access = try? LibraryPublicationReadOnlyAccess.prepare(url: url, fileManager: fileManager)
        defer { access?.restoreModificationDate() }
        let publication = try await openPublication(at: url, expectedFormat: .informalComic, invalidError: .invalidComic)
        defer { publication.close() }
        var fingerprints: [String] = []
        var hrefs: [String] = []
        for link in publication.readingOrder {
            try Task.checkCancellation()
            guard let data = await ComicEPUBInspector.data(of: publication, link: link),
                  !data.isEmpty
            else { throw BookImportError.invalidComic }
            fingerprints.append(Self.sha256Hex(data))
            hrefs.append(link.url().string)
        }
        guard !fingerprints.isEmpty else { throw BookImportError.invalidComic }
        return (fingerprints, hrefs)
    }

    // MARK: - Shared

    private func checkedFingerprint(_ url: URL, _ existing: Set<String>) throws -> String {
        guard fileManager.isReadableFile(atPath: url.path) else { throw BookImportError.inaccessibleFile }
        let fingerprint = try fileFingerprint(for: url)
        guard !existing.contains(fingerprint) else {
            throw DuplicateBookImportError(fingerprint: fingerprint)
        }
        return fingerprint
    }

    /// Writes the pages, verifies them and moves the archive into the
    /// library (see `writeVerifiedComicArchive`).
    func writeComicArchive(
        title: String,
        author: String?,
        language: String?,
        direction: ComicReadingDirection,
        fingerprint: String,
        fromMobi: Bool = false,
        pageCount: Int,
        page: (Int) async throws -> (data: Data, fileExtension: String)
    ) async throws -> ImportedBook {
        let written = try await writeVerifiedComicArchive(
            title: title,
            author: author,
            language: language,
            direction: direction,
            pageCount: pageCount,
            fromMobi: fromMobi,
            page: page
        )
        return ImportedBook(
            sourceFormat: .comic,
            publicationIdentifier: nil,
            title: title,
            author: author ?? "未知作者",
            language: language,
            localFileName: written.localFileName,
            coverFileName: written.coverFileName,
            fileFingerprint: fingerprint,
            comicDirection: direction
        )
    }

    /// Writes the pages, in order, as `0001.jpg`… with a ComicInfo.xml,
    /// stored uncompressed (the images are compressed already), into the
    /// library's staging folder (2.2.2). The staged archive is then opened
    /// with Readium and checked page by page: every page readable, as many
    /// pages as planned, each the very image planned for it (SHA-256). Only
    /// then does it move into Books and get a cover. Any failure, a
    /// cancellation or a page that cannot be written included, removes
    /// everything this call made, so the shelf never gets half a book.
    func writeVerifiedComicArchive(
        title: String,
        author: String?,
        language: String?,
        direction: ComicReadingDirection,
        pageCount: Int,
        makesCover: Bool = true,
        fromMobi: Bool = false,
        page: (Int) async throws -> (data: Data, fileExtension: String)
    ) async throws -> VerifiedComicArchive {
        guard pageCount > 0 else { throw BookImportError.invalidComic }
        let directories = try LibraryPaths.prepareDirectories(fileManager: fileManager, rootDirectoryURL: rootDirectoryURL)
        let staging = try LibraryPaths.stagingDirectory(fileManager: fileManager, rootDirectoryURL: rootDirectoryURL)
        removeAbandonedStagingFiles(in: staging)
        let origin = fromMobi ? "mobi" : "converted"
        let localFileName = "\(UUID().uuidString.lowercased())-\(origin).cbz"
        let stagedURL = staging.appendingPathComponent(localFileName, isDirectory: false)
        let localURL = directories.books.appendingPathComponent(localFileName, isDirectory: false)
        var coverFileName: String?
        var didMove = false
        do {
            var expected: [String] = []
            var firstPage: Data?
            // Its own scope, so the archive is closed before Readium reads it.
            do {
                let archive = try await Archive(url: stagedURL, accessMode: .create)
                let digits = max(4, String(pageCount).count)
                for index in 0 ..< pageCount {
                    try Task.checkCancellation()
                    let (data, fileExtension) = try await page(index)
                    guard !data.isEmpty else { throw BookImportError.invalidComic }
                    if index == 0 { firstPage = data }
                    expected.append(Self.sha256Hex(data))
                    let name = String(repeating: "0", count: max(digits - String(index + 1).count, 0))
                        + "\(index + 1).\(fileExtension)"
                    try await archive.addEntry(
                        with: name,
                        type: .file,
                        uncompressedSize: Int64(data.count),
                        compressionMethod: .none
                    ) { position, size in
                        let start = min(max(Int(position), 0), data.count)
                        let end = min(start + size, data.count)
                        return data.subdata(in: start ..< end)
                    }
                }
                let info = Data(ComicInfoXML.make(
                    title: title,
                    author: author,
                    language: language,
                    direction: direction,
                    pageCount: pageCount
                ).utf8)
                try await archive.addEntry(
                    with: "ComicInfo.xml",
                    type: .file,
                    uncompressedSize: Int64(info.count),
                    compressionMethod: .deflate
                ) { position, size in
                    let start = min(max(Int(position), 0), info.count)
                    let end = min(start + size, info.count)
                    return info.subdata(in: start ..< end)
                }
            }
            try Task.checkCancellation()
            let locators = try await verifyComicArchive(at: stagedURL, expectedFingerprints: expected)
            try Task.checkCancellation()
            try fileManager.moveItem(at: stagedURL, to: localURL)
            didMove = true
            if makesCover, let firstPage, let cover = Self.coverJPEG(from: firstPage) {
                coverFileName = try storeCover(cover, in: directories.covers)
            }
            return VerifiedComicArchive(
                localFileName: localFileName,
                coverFileName: coverFileName,
                pageFingerprints: expected,
                pageLocatorJSON: locators
            )
        } catch {
            try? fileManager.removeItem(at: stagedURL)
            if didMove { try? fileManager.removeItem(at: localURL) }
            removeCover(coverFileName, in: directories.covers)
            throw Self.importError(error)
        }
    }

    /// Opens a staged archive the way the reader will and checks it against
    /// the plan; returns each page's reader locator.
    private func verifyComicArchive(at url: URL, expectedFingerprints: [String]) async throws -> [String] {
        let publication = try await openPublication(at: url, expectedFormat: .informalComic, invalidError: .invalidComic)
        defer { publication.close() }
        let links = publication.readingOrder
        guard links.count == expectedFingerprints.count else { throw BookImportError.invalidComic }
        var locators: [String] = []
        for (index, link) in links.enumerated() {
            try Task.checkCancellation()
            guard let data = await ComicEPUBInspector.data(of: publication, link: link),
                  !data.isEmpty,
                  Self.sha256Hex(data) == expectedFingerprints[index]
            else { throw BookImportError.invalidComic }
            locators.append(Self.comicPageLocatorJSON(link: link, index: index, pageCount: links.count))
        }
        return locators
    }

    /// The locator the comic reader stores for a page (`ComicReaderHost.locator(for:)`).
    private static func comicPageLocatorJSON(link: Link, index: Int, pageCount: Int) -> String {
        let locator = Locator(
            href: link.url(),
            mediaType: link.mediaType ?? .jpeg,
            title: "第 \(index + 1) / \(pageCount) 页",
            locations: .init(
                progression: 0,
                totalProgression: ComicPageProgress.totalProgression(index: index, pageCount: pageCount),
                position: index + 1
            )
        )
        return (try? locator.jsonString()) ?? ""
    }

    /// Staged archives left by an import the app did not live to finish.
    private func removeAbandonedStagingFiles(in directory: URL) {
        guard let items = try? fileManager.contentsOfDirectory(
            at: directory,
            includingPropertiesForKeys: [.contentModificationDateKey]
        ) else { return }
        let cutoff = Date().addingTimeInterval(-24 * 60 * 60)
        for item in items {
            let modified = (try? item.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate
            if let modified, modified < cutoff {
                try? fileManager.removeItem(at: item)
            }
        }
    }

    static func sha256Hex(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    private func storeCover(_ data: Data, in directory: URL) throws -> String {
        let fileName = "\(UUID().uuidString.lowercased()).jpg"
        try data.write(to: directory.appendingPathComponent(fileName, isDirectory: false), options: .atomic)
        return fileName
    }

    private func removeCover(_ fileName: String?, in directory: URL) {
        guard let fileName else { return }
        try? fileManager.removeItem(at: directory.appendingPathComponent(fileName, isDirectory: false))
    }

    /// A JPEG of the first page at most 1080 on its long side.
    static func coverJPEG(from data: Data) -> Data? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                  kCGImageSourceCreateThumbnailFromImageAlways: true,
                  kCGImageSourceCreateThumbnailWithTransform: true,
                  kCGImageSourceThumbnailMaxPixelSize: 1_080,
              ] as CFDictionary)
        else { return nil }
        return UIImage(cgImage: image).jpegData(compressionQuality: 0.86)
    }

    private static func importError(_ error: Error) -> Error {
        if let duplicate = error as? DuplicateBookImportError { return duplicate }
        if let importError = error as? BookImportError { return importError }
        if error is ComicEPUBUnsupportedLayoutError { return error }
        if error is ComicRegenerationError { return error }
        if error is CancellationError { return error }
        return BookImportError.storageUnavailable
    }
}

/// A comic archive written, checked and moved into the library (2.2.2).
struct VerifiedComicArchive: Sendable {
    let localFileName: String
    let coverFileName: String?
    /// SHA-256 of each page's image, in reading order.
    let pageFingerprints: [String]
    /// The reader's locator of each page, in reading order.
    let pageLocatorJSON: [String]
}

/// Pictures several pages show, kept from their first read to their last use.
struct ComicEPUBImageCache: Sendable {
    var remainingUses: [String: Int] = [:]
    var data: [String: Data] = [:]

    init(pages: [ComicEPUBInspector.Page]) {
        for page in pages {
            remainingUses[page.url.string, default: 0] += 1
        }
    }
}

/// A layout a comic made of the EPUB would not show faithfully (2.2.2).
/// The shelf answers it with 用原版打开: the EPUB imported as it is.
struct ComicEPUBUnsupportedLayoutError: LocalizedError, Equatable, Sendable {
    /// The spine document, counted from 1.
    let documentNumber: Int
    let documentName: String
    let issue: ComicEPUBInspector.Issue

    /// What the page does, for messages that do not offer 用原版打开.
    var reason: String {
        "第 \(documentNumber) 个页面（\(documentName)）\(issue.explanation)"
    }

    var errorDescription: String? {
        "这本 EPUB 的\(reason)，转成漫画会丢失或改变内容。可以选“用原版打开”，按原来的排版阅读。"
    }
}

/// Looks at an EPUB's spine documents for comic pages (2.2.2).
///
/// Telling whether a book suits the comic reader and listing what its pages
/// show are kept apart: `analyze` records, for every spine document in
/// Readium's reading order, each picture it references in document order
/// (every occurrence, a picture shown twice included), whether it has text
/// a reader would see, and layouts a page per picture cannot keep (SVG crops
/// and composites, CSS positioning, embedded media, missing or unusable
/// pictures). `Analysis` then answers both questions. Android's
/// `ComicEpubLayout` follows the same rules.
enum ComicEPUBInspector {
    /// Why a spine document cannot become comic pages as it is. The order
    /// is the order messages name them in.
    enum Issue: String, CaseIterable, Sendable {
        case unreadableDocument
        case visibleText
        case svgLayout
        case positionedLayout
        case unsupportedMedia
        case missingImage
        case unsupportedImageType

        var explanation: String {
            switch self {
            case .unreadableDocument: return "页面文件无法读取"
            case .visibleText: return "有文字正文"
            case .svgLayout: return "用 SVG 裁切或拼接画面"
            case .positionedLayout: return "用 CSS 定位、浮动、表格或背景图拼版"
            case .unsupportedMedia: return "含视频、画布或嵌入内容"
            case .missingImage: return "引用的图片在文件里找不到"
            case .unsupportedImageType: return "图片格式无法转成漫画页"
            }
        }
    }

    enum Purpose: Sendable {
        /// A normal import asking whether the EPUB is one whole picture a
        /// page; stops at the first document that is not.
        case automaticDetection
        /// The reader chose 漫画; stops at the first document with an issue.
        case explicitComic
    }

    struct MarkupAnalysis: Equatable, Sendable {
        /// `src` / `href` of every `<img>` and SVG `<image>`, in document order.
        let imageSources: [String]
        let visibleTextLength: Int
        let issues: Set<Issue>
    }

    struct ImageReference: Sendable {
        let source: String
        /// Resolved against the document; nil when it cannot be.
        let url: AnyURL?
        /// The page file's extension, nil for a picture a comic cannot hold.
        let fileExtension: String?
        /// Whether the EPUB holds the resource.
        let exists: Bool
    }

    struct Document: Sendable {
        /// The document's place in the reading order, from 0.
        let spineIndex: Int
        let name: String
        let images: [ImageReference]
        let visibleTextLength: Int
        /// In `Issue.allCases` order.
        let issues: [Issue]

        var isSingleWholeImage: Bool { issues.isEmpty && images.count == 1 }
    }

    struct Page: Sendable {
        let spineIndex: Int
        /// The picture's place among its document's pictures, from 0.
        let order: Int
        let url: AnyURL
        let fileExtension: String
    }

    struct Analysis: Sendable {
        let documents: [Document]
        /// False when the analysis stopped before the last document.
        let isComplete: Bool

        /// Every spine document shows exactly one whole picture and nothing
        /// else: a normal import reads it as a comic.
        var isAutomaticComic: Bool {
            isComplete && !documents.isEmpty && documents.allSatisfy(\.isSingleWholeImage)
        }

        /// One page per picture occurrence, in reading order. Throws
        /// `ComicEPUBUnsupportedLayoutError` for the first document with an
        /// issue, and `BookImportError.notImageComic` when nothing is left.
        func comicPages() throws -> [Page] {
            if let failing = documents.first(where: { !$0.issues.isEmpty }), let issue = failing.issues.first {
                throw ComicEPUBUnsupportedLayoutError(
                    documentNumber: failing.spineIndex + 1,
                    documentName: failing.name,
                    issue: issue
                )
            }
            var pages: [Page] = []
            for document in documents {
                for (order, image) in document.images.enumerated() {
                    guard let url = image.url, let fileExtension = image.fileExtension else {
                        throw BookImportError.invalidComic
                    }
                    pages.append(Page(spineIndex: document.spineIndex, order: order, url: url, fileExtension: fileExtension))
                }
            }
            guard !pages.isEmpty else { throw BookImportError.notImageComic }
            return pages
        }
    }

    // MARK: Readium

    /// One resource's bytes, read here rather than on the import actor,
    /// as the page analysis is: Readium's resources are not Sendable.
    static func data(of publication: Publication, at url: AnyURL) async -> Data? {
        guard let resource = publication.get(url) else { return nil }
        return try? await resource.read().get()
    }

    static func data(of publication: Publication, link: Link) async -> Data? {
        guard let resource = publication.get(link) else { return nil }
        return try? await resource.read().get()
    }

    static func analyze(_ publication: Publication, purpose: Purpose) async -> Analysis {
        var documents: [Document] = []
        for (index, link) in publication.readingOrder.enumerated() {
            let pageURL = link.url()
            let name = pageURL.lastPathSegment ?? pageURL.string
            let document: Document
            if let mediaType = link.mediaType, mediaType.isBitmap {
                document = Self.document(
                    spineIndex: index,
                    name: name,
                    images: [reference(for: pageURL, source: pageURL.string, in: publication)],
                    markup: MarkupAnalysis(imageSources: [pageURL.string], visibleTextLength: 0, issues: [])
                )
            } else if let resource = publication.get(link),
                      let data = try? await resource.read().get()
            {
                let markup = analyzeMarkup(String(decoding: data, as: UTF8.self))
                let references = markup.imageSources.map { source in
                    reference(source: source, relativeTo: pageURL, in: publication)
                }
                document = Self.document(spineIndex: index, name: name, images: references, markup: markup)
            } else {
                document = Document(
                    spineIndex: index,
                    name: name,
                    images: [],
                    visibleTextLength: 0,
                    issues: [.unreadableDocument]
                )
            }
            documents.append(document)
            if stops(after: document, purpose: purpose) {
                return Analysis(documents: documents, isComplete: false)
            }
        }
        return Analysis(documents: documents, isComplete: true)
    }

    private static func reference(
        source: String,
        relativeTo pageURL: AnyURL,
        in publication: Publication
    ) -> ImageReference {
        let trimmed = source.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.lowercased().hasPrefix("data:"),
              let relative = AnyURL(string: trimmed) ?? AnyURL(legacyHREF: trimmed),
              let resolved = pageURL.resolve(relative)?.normalized
        else {
            return ImageReference(source: source, url: nil, fileExtension: nil, exists: false)
        }
        return reference(for: resolved, source: source, in: publication)
    }

    private static func reference(for url: AnyURL, source: String, in publication: Publication) -> ImageReference {
        ImageReference(
            source: source,
            url: url,
            fileExtension: comicImageExtension(
                mediaType: publication.linkWithHREF(url)?.mediaType?.string,
                path: url.string
            ),
            exists: publication.get(url) != nil
        )
    }

    // MARK: Rules shared with Android

    static func document(
        spineIndex: Int,
        name: String,
        images: [ImageReference],
        markup: MarkupAnalysis
    ) -> Document {
        var issues = markup.issues
        if images.contains(where: { !$0.exists }) { issues.insert(.missingImage) }
        if images.contains(where: { $0.exists && $0.fileExtension == nil }) { issues.insert(.unsupportedImageType) }
        return Document(
            spineIndex: spineIndex,
            name: name,
            images: images,
            visibleTextLength: markup.visibleTextLength,
            issues: Issue.allCases.filter(issues.contains)
        )
    }

    static func stops(after document: Document, purpose: Purpose) -> Bool {
        switch purpose {
        case .automaticDetection: return !document.isSingleWholeImage
        case .explicitComic: return !document.issues.isEmpty
        }
    }

    /// The extension a picture gets in the comic archive, from its manifest
    /// media type or else its file name; nil for one the archive cannot hold
    /// as a page (SVG, HEIC and the like).
    static func comicImageExtension(mediaType: String?, path: String) -> String? {
        let type = (mediaType ?? "").lowercased()
            .split(separator: ";").first
            .map { $0.trimmingCharacters(in: .whitespaces) } ?? ""
        switch type {
        case "image/jpeg", "image/jpg", "image/pjpeg": return "jpg"
        case "image/png": return "png"
        case "image/gif": return "gif"
        case "image/webp": return "webp"
        case "image/bmp", "image/x-bmp", "image/x-ms-bmp": return "bmp"
        case "image/tiff": return "tiff"
        case "image/avif": return "avif"
        default:
            if type.hasPrefix("image/") { return nil }
        }
        var name = path
        if let cut = name.firstIndex(where: { $0 == "?" || $0 == "#" }) {
            name = String(name[..<cut])
        }
        if let slash = name.lastIndex(of: "/") {
            name = String(name[name.index(after: slash)...])
        }
        guard let dot = name.lastIndex(of: ".") else { return nil }
        let pathExtension = name[name.index(after: dot)...].lowercased()
        switch pathExtension {
        case "jpg", "jpeg": return "jpg"
        case "png", "gif", "webp", "bmp", "avif": return pathExtension
        case "tif", "tiff": return "tiff"
        default: return nil
        }
    }

    /// What a spine document shows, from its markup alone.
    static func analyzeMarkup(_ markup: String) -> MarkupAnalysis {
        let styleSheets = captures(#"<style\b[^>]*>([\s\S]*?)</style\s*>"#, in: markup)
        var body = markup
        if let start = body.range(of: "<body", options: .caseInsensitive) {
            body = String(body[start.lowerBound...])
        }
        body = removing(#"<!--[\s\S]*?-->"#, from: body)
        body = removing(#"<script\b[\s\S]*?</script\s*>"#, from: body)
        body = removing(#"<style\b[\s\S]*?</style\s*>"#, from: body)
        let inlineStyles = captures(#"\bstyle\s*=\s*"([^"]*)""#, in: body)
            + captures(#"\bstyle\s*=\s*'([^']*)'"#, in: body)
        let css = (styleSheets + inlineStyles).joined(separator: "\n")
        let sources = captures(
            #"<(?:img|image)\b[^>]*?\b(?:src|xlink:href|href)\s*=\s*["']([^"']+)["']"#,
            in: body
        )

        var text = removing(#"<(title|desc)\b[^>]*>[\s\S]*?</\1\s*>"#, from: body)
        text = removing(#"<[^>]*>"#, from: text)
        text = removing(#"&[a-zA-Z#0-9]+;"#, from: text)
        let visibleTextLength = text.filter { !$0.isWhitespace && !invisibleCharacters.contains($0) }.count

        var issues = Set<Issue>()
        if visibleTextLength > 0 { issues.insert(.visibleText) }
        if contains(#"<(?:video|audio|canvas|iframe|object|embed)\b"#, in: body) {
            issues.insert(.unsupportedMedia)
        }
        if cropPatterns.contains(where: { contains($0, in: css) })
            || (sources.count > 1 && (contains(#"<table\b"#, in: body)
                || arrangementPatterns.contains(where: { contains($0, in: css) })))
        {
            issues.insert(.positionedLayout)
        }
        for svg in groups(#"<svg\b([^>]*)>([\s\S]*?)</svg\s*>"#, in: body) where svg.count == 2 {
            if svgAltersImage(attributes: svg[0], inner: svg[1]) {
                issues.insert(.svgLayout)
                break
            }
        }
        return MarkupAnalysis(imageSources: sources, visibleTextLength: visibleTextLength, issues: issues)
    }

    private static let invisibleCharacters: Set<Character> = ["\u{200B}", "\u{200C}", "\u{200D}", "\u{2060}", "\u{FEFF}"]

    /// The start of a CSS property name, vendor prefix allowed.
    private static let property = #"(?:^|[\s;{"'])(?:-webkit-|-moz-|-ms-|-epub-)?"#

    /// CSS that shows part of a picture, moves it off its place or paints
    /// one the page does not list as an image.
    private static let cropPatterns = [
        property + #"transform\s*:\s*(?!none\b)[^;}\s]"#,
        property + #"clip(?:-path)?\s*:\s*(?!auto\b|none\b)[^;}\s]"#,
        property + #"object-position\s*:"#,
        property + #"object-fit\s*:\s*(?:cover|none)\b"#,
        property + #"background(?:-image)?\s*:[^;}]*url\s*\("#,
        #"(?:^|[\s;{"'])(?:margin(?:-(?:left|right|top|bottom))?|left|right|top|bottom)\s*:[^;}]*?-\s*\d"#,
    ]

    /// CSS that lays several pictures out beside or over each other.
    private static let arrangementPatterns = [
        property + #"position\s*:\s*(?:absolute|fixed)\b"#,
        property + #"float\s*:\s*(?:left|right)\b"#,
        property + #"display\s*:\s*(?:inline-)?(?:flex|grid)\b"#,
    ]

    /// Whether an SVG shows anything but one whole picture filling its
    /// viewBox: a crop, an offset, a composite or a drawing.
    private static func svgAltersImage(attributes: String, inner: String) -> Bool {
        let images = captures(#"<image\b([^>]*)>"#, in: inner)
        guard images.count == 1, let imageAttributes = images.first else { return true }
        if contains(
            #"<(?:clipPath|mask|use|path|rect|circle|ellipse|polygon|polyline|line|text|pattern|foreignObject)\b"#,
            in: inner
        ) {
            return true
        }
        if contains(#"(?:^|\s)transform\s*="#, in: attributes + " " + inner) { return true }
        if contains(#"(?:^|\s)preserveAspectRatio\s*=\s*["'][^"']*\bslice\b"#, in: attributes + " " + imageAttributes) {
            return true
        }
        for name in ["x", "y"] {
            guard let raw = attribute(name, in: imageAttributes) else { continue }
            let number = raw.hasSuffix("%") ? String(raw.dropLast()) : raw
            guard let value = svgNumber(number), value == 0 else { return true }
        }
        guard let rawViewBox = attribute("viewBox", in: attributes) else { return false }
        let viewBox = rawViewBox.split(whereSeparator: { $0 == "," || $0.isWhitespace }).compactMap { Double($0) }
        guard viewBox.count == 4 else { return true }
        if viewBox[0] != 0 || viewBox[1] != 0 { return true }
        for (name, expected) in [("width", viewBox[2]), ("height", viewBox[3])] {
            guard let raw = attribute(name, in: imageAttributes) else { continue }
            if raw.hasSuffix("%") {
                if svgNumber(String(raw.dropLast())) != 100 { return true }
                continue
            }
            guard let value = svgNumber(raw), abs(value - expected) <= 0.5 else { return true }
        }
        return false
    }

    private static func attribute(_ name: String, in attributes: String) -> String? {
        captures(#"(?:^|\s)"# + name + #"\s*=\s*["']([^"']*)["']"#, in: attributes).first?
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func svgNumber(_ raw: String) -> Double? {
        var value = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if value.hasSuffix("px") { value.removeLast(2) }
        return Double(value)
    }

    // MARK: Regular expressions

    private static func expression(_ pattern: String) -> NSRegularExpression? {
        try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive])
    }

    private static func groups(_ pattern: String, in text: String) -> [[String]] {
        guard let regex = expression(pattern) else { return [] }
        return regex.matches(in: text, range: NSRange(text.startIndex..., in: text)).map { match in
            (1 ..< match.numberOfRanges).map { index in
                Range(match.range(at: index), in: text).map { String(text[$0]) } ?? ""
            }
        }
    }

    private static func captures(_ pattern: String, in text: String) -> [String] {
        groups(pattern, in: text).compactMap(\.first)
    }

    private static func contains(_ pattern: String, in text: String) -> Bool {
        guard let regex = expression(pattern) else { return false }
        return regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)) != nil
    }

    private static func removing(_ pattern: String, from text: String) -> String {
        guard let regex = expression(pattern) else { return text }
        return regex.stringByReplacingMatches(
            in: text,
            range: NSRange(text.startIndex..., in: text),
            withTemplate: ""
        )
    }
}

/// Moves what was kept per page of a comic onto the pages of its rebuilt
/// copy (2.2.2). Pages are matched by their picture: the k-th old page
/// showing a picture becomes the k-th new page showing the same picture
/// (SHA-256). Android's `ComicPageRemap` follows the same rules.
enum ComicPageRemap {
    /// For every old page, its new page, or nil when the new copy does not
    /// show that picture that many times.
    static func mapping(old: [String], new: [String]) -> [Int?] {
        var positions: [String: [Int]] = [:]
        for (index, fingerprint) in new.enumerated() {
            positions[fingerprint, default: []].append(index)
        }
        var seen: [String: Int] = [:]
        return old.map { fingerprint in
            let occurrence = seen[fingerprint, default: 0]
            seen[fingerprint] = occurrence + 1
            guard let candidates = positions[fingerprint], occurrence < candidates.count else { return nil }
            return candidates[occurrence]
        }
    }

    /// The old page a stored comic locator points at, as the comic reader
    /// finds it: the page href first, then the position, then the progression.
    static func oldPageIndex(locatorJSON: String, oldHrefs: [String]) -> Int? {
        let count = oldHrefs.count
        guard count > 0,
              let data = locatorJSON.data(using: .utf8),
              let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        else { return nil }
        if let href = object["href"] as? String {
            let key = normalizedHref(href)
            if let index = oldHrefs.firstIndex(where: { normalizedHref($0) == key }) {
                return index
            }
        }
        let locations = object["locations"] as? [String: Any]
        if let position = (locations?["position"] as? NSNumber)?.intValue, position >= 1 {
            return min(position - 1, count - 1)
        }
        if let total = (locations?["totalProgression"] as? NSNumber)?.doubleValue, total.isFinite {
            return min(max(Int((total * Double(count - 1)).rounded()), 0), count - 1)
        }
        return nil
    }

    static func normalizedHref(_ href: String) -> String {
        var value = href
        if let hash = value.firstIndex(of: "#") {
            value = String(value[..<hash])
        }
        while value.hasPrefix("/") {
            value.removeFirst()
        }
        return value.removingPercentEncoding ?? value
    }
}

/// A rebuilt copy of a comic waiting for the reader's go-ahead (2.2.2).
struct ComicRegenerationPlan: Sendable {
    let oldLocalFileName: String
    let newLocalFileName: String
    /// The old copy's page hrefs, in reading order.
    let oldPageHrefs: [String]
    /// The new copy's page locators, in reading order.
    let newPageLocatorJSON: [String]
    /// For every old page, its new page or nil.
    let pageMapping: [Int?]

    var oldPageCount: Int { oldPageHrefs.count }
    var newPageCount: Int { newPageLocatorJSON.count }

    func newPage(forOldPage page: Int) -> Int? {
        guard pageMapping.indices.contains(page) else { return nil }
        return pageMapping[page]
    }

    /// The new page a locator stored for the old copy lands on, or nil.
    func newPage(forLocatorJSON json: String) -> Int? {
        ComicPageRemap.oldPageIndex(locatorJSON: json, oldHrefs: oldPageHrefs).flatMap { newPage(forOldPage: $0) }
    }

    /// The key the reader gives a bookmark on a page of the new copy.
    func bookmarkKey(bookID: UUID, page: Int) -> String? {
        guard newPageLocatorJSON.indices.contains(page),
              let locator = try? Locator(jsonString: newPageLocatorJSON[page])
        else { return nil }
        return ReadingBookmarkStore.key(bookID: bookID, locator: locator)
    }

    /// The comic reader's title of a page of the new copy.
    func pageTitle(_ page: Int) -> String {
        "第 \(page + 1) / \(newPageCount) 页"
    }
}

enum ComicRegenerationError: LocalizedError, Equatable, Sendable {
    /// The book's library copy is not a CBZ Jerreader made.
    case notConvertedComic
    case notEPUB
    /// The picked EPUB is not the one the book was imported from.
    case differentSource
    /// The rebuilt copy would show the same pages.
    case upToDate(pageCount: Int)

    var errorDescription: String? {
        switch self {
        case .notConvertedComic:
            return "只有从 EPUB 转成的漫画可以重新生成。"
        case .notEPUB:
            return "请选择当初导入这本漫画时用的 EPUB 文件。"
        case .differentSource:
            return "所选文件与这本书当初导入的 EPUB 不一致，请选择原来的 EPUB 文件。"
        case let .upToDate(pageCount):
            return "这本书的页数没有变化（共 \(pageCount) 页），无需修复。"
        }
    }
}

/// The ComicInfo.xml Readium reads a CBZ's title, author, language and,
/// through `Manga`, its right-to-left direction from.
enum ComicInfoXML {
    static func make(
        title: String,
        author: String?,
        language: String?,
        direction: ComicReadingDirection,
        pageCount: Int
    ) -> String {
        var lines = [
            #"<?xml version="1.0" encoding="utf-8"?>"#,
            #"<ComicInfo xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:xsd="http://www.w3.org/2001/XMLSchema">"#,
            "  <Title>\(escaped(title))</Title>",
        ]
        if let author, !author.isEmpty { lines.append("  <Writer>\(escaped(author))</Writer>") }
        if let language, !language.isEmpty { lines.append("  <LanguageISO>\(escaped(language))</LanguageISO>") }
        lines.append("  <PageCount>\(pageCount)</PageCount>")
        // ComicInfo has no value for a vertical comic: it reads as "No"; the
        // book's own record keeps that it scrolls (2.6.0).
        lines.append("  <Manga>\(direction == .rightToLeft ? "YesAndRightToLeft" : "No")</Manga>")
        lines.append("</ComicInfo>")
        return lines.joined(separator: "\n") + "\n"
    }

    static func parseExplicitDirection(from xmlData: Data) -> ComicReadingDirection? {
        guard !xmlData.isEmpty else { return nil }
        let xml = String(decoding: xmlData, as: UTF8.self)
        guard let regex = try? NSRegularExpression(pattern: #"<Manga>\s*([^<]+?)\s*</Manga>"#, options: [.caseInsensitive]),
              let match = regex.firstMatch(in: xml, range: NSRange(xml.startIndex..., in: xml)),
              let range = Range(match.range(at: 1), in: xml)
        else { return nil }
        switch xml[range].lowercased() {
        case "yes", "yesandrighttoleft": return .rightToLeft
        case "no": return .leftToRight
        default: return nil
        }
    }

    private static func escaped(_ value: String) -> String {
        value.replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
            .replacingOccurrences(of: "\"", with: "&quot;")
    }
}

private extension String {
    var nonEmpty: String? { isEmpty ? nil : self }
}

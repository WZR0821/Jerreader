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
enum ComicReadingDirection: String, Codable, Sendable, CaseIterable {
    case rightToLeft = "comic-rtl"
    case leftToRight = "comic-ltr"

    var title: String {
        switch self {
        case .rightToLeft: return "从右往左（日漫）"
        case .leftToRight: return "从左往右"
        }
    }

    /// When the file does not say: right to left for Japanese and for books
    /// of unknown language, as most comics read in Jerreader are manga.
    static func fallback(language: String?) -> ComicReadingDirection {
        let tag = language?.lowercased() ?? ""
        if tag.isEmpty || tag.hasPrefix("ja") { return .rightToLeft }
        return .leftToRight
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
        let localFileName = "\(UUID().uuidString.lowercased()).cbz"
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
        defer { asset.container.close() }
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

    /// Whether an EPUB is one picture a page; reads only the spine documents.
    func isImageComicEPUB(at url: URL) async -> Bool {
        guard let publication = try? await openPublication(at: url, expectedFormat: .epub, invalidError: .invalidEPUB) else {
            return false
        }
        defer { publication.close() }
        return await ComicEPUBInspector.pageImages(of: publication) != nil
    }

    func importComicEPUB(
        from sourceURL: URL,
        existingFingerprints: Set<String>
    ) async throws -> ImportedBook {
        let fingerprint = try checkedFingerprint(sourceURL, existingFingerprints)
        let publication = try await openPublication(at: sourceURL, expectedFormat: .epub, invalidError: .invalidEPUB)
        defer { publication.close() }
        guard let images = await ComicEPUBInspector.pageImages(of: publication) else {
            throw BookImportError.notImageComic
        }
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
        var imported = try await writeComicArchive(
            title: title,
            author: author,
            language: language,
            direction: direction,
            fingerprint: fingerprint,
            pageCount: images.count
        ) { index in
            guard let resource = publication.get(images[index].url),
                  let data = try? await resource.read().get(),
                  !data.isEmpty
            else { throw BookImportError.invalidComic }
            return (data, images[index].fileExtension)
        }
        imported = ImportedBook(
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
        return imported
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

    /// Writes the pages, in order, as `0001.jpg`… with a ComicInfo.xml,
    /// stored uncompressed (the images are compressed already), then opens
    /// the archive with Readium once to be sure it reads.
    private func writeComicArchive(
        title: String,
        author: String?,
        language: String?,
        direction: ComicReadingDirection,
        fingerprint: String,
        pageCount: Int,
        page: (Int) async throws -> (data: Data, fileExtension: String)
    ) async throws -> ImportedBook {
        guard pageCount > 0 else { throw BookImportError.invalidComic }
        let directories = try LibraryPaths.prepareDirectories(fileManager: fileManager, rootDirectoryURL: rootDirectoryURL)
        let localFileName = "\(UUID().uuidString.lowercased()).cbz"
        let localURL = directories.books.appendingPathComponent(localFileName, isDirectory: false)
        var coverFileName: String?
        do {
            // Its own scope, so the archive is closed before Readium reads it.
            do {
            let archive = try await Archive(url: localURL, accessMode: .create)
            let digits = max(4, String(pageCount).count)
            for index in 0 ..< pageCount {
                try Task.checkCancellation()
                let (data, fileExtension) = try await page(index)
                if index == 0, let cover = Self.coverJPEG(from: data) {
                    coverFileName = try storeCover(cover, in: directories.covers)
                }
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
            let publication = try await openPublication(
                at: localURL,
                expectedFormat: .informalComic,
                invalidError: .invalidComic
            )
            let readable = !publication.readingOrder.isEmpty
            publication.close()
            guard readable else { throw BookImportError.invalidComic }
            return ImportedBook(
                sourceFormat: .comic,
                publicationIdentifier: nil,
                title: title,
                author: author ?? "未知作者",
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
        if error is CancellationError { return error }
        return BookImportError.storageUnavailable
    }
}

/// Finds the page images of an EPUB that is one picture a page: a
/// fixed-layout (pre-paginated) manga EPUB, or any EPUB whose spine
/// documents each hold an image and next to no text.
enum ComicEPUBInspector {
    struct PageImage: Sendable {
        let url: AnyURL
        let fileExtension: String
    }

    /// The images in reading order, or nil when the EPUB is not a picture book.
    static func pageImages(of publication: Publication) async -> [PageImage]? {
        let links = publication.readingOrder
        guard !links.isEmpty else { return nil }
        var images: [PageImage] = []
        var pagesWithImage = 0
        var visibleText = 0
        let isFixed = publication.metadata.layout == .fixed
        // Pages allowed without a picture; a novel stops at its first
        // chapter, so every EPUB import can afford the check.
        let allowedMissing = isFixed ? Int(Double(links.count) * 0.2) : 0
        for (offset, link) in links.enumerated() {
            if offset - pagesWithImage > allowedMissing || visibleText > 30 * links.count {
                return nil
            }
            let pageURL = link.url()
            if let mediaType = link.mediaType, mediaType.isBitmap {
                images.append(PageImage(url: pageURL, fileExtension: fileExtension(for: pageURL)))
                pagesWithImage += 1
                continue
            }
            guard let resource = publication.get(link),
                  let data = try? await resource.read().get()
            else { continue }
            let markup = String(decoding: data, as: UTF8.self)
            let sources = imageSources(in: markup)
            visibleText += visibleTextLength(markup)
            var found = false
            for source in sources.prefix(2) {
                guard let relative = AnyURL(string: source) ?? AnyURL(legacyHREF: source),
                      let resolved = pageURL.resolve(relative)?.normalized
                else { continue }
                if images.last?.url == resolved { continue }
                images.append(PageImage(url: resolved, fileExtension: fileExtension(for: resolved)))
                found = true
            }
            if found { pagesWithImage += 1 }
        }
        let pageCount = links.count
        let averageText = Double(visibleText) / Double(pageCount)
        guard !images.isEmpty,
              Double(pagesWithImage) >= 0.8 * Double(pageCount),
              averageText <= 30,
              isFixed || pagesWithImage == pageCount
        else { return nil }
        return images
    }

    /// `<img src>` and SVG `<image href>` / `xlink:href`, in document order.
    static func imageSources(in markup: String) -> [String] {
        let pattern = #"<(?:img|image)\b[^>]*?\b(?:src|xlink:href|href)\s*=\s*["']([^"']+)["']"#
        guard let regex = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else { return [] }
        let range = NSRange(markup.startIndex..., in: markup)
        return regex.matches(in: markup, range: range).compactMap { match in
            Range(match.range(at: 1), in: markup).map { String(markup[$0]) }
        }
    }

    /// Characters a reader would see: the body without tags or spaces.
    static func visibleTextLength(_ markup: String) -> Int {
        var body = markup
        if let start = body.range(of: "<body", options: .caseInsensitive) {
            body = String(body[start.lowerBound...])
        }
        body = body.replacingOccurrences(of: "<[^>]*>", with: "", options: .regularExpression)
        body = body.replacingOccurrences(of: "&[a-zA-Z#0-9]+;", with: "", options: .regularExpression)
        return body.filter { !$0.isWhitespace }.count
    }

    private static func fileExtension(for url: AnyURL) -> String {
        let ext = url.pathExtension?.rawValue.lowercased() ?? ""
        switch ext {
        case "jpg", "jpeg": return "jpg"
        case "png", "gif", "webp", "bmp", "tif", "tiff", "avif": return ext
        default: return "jpg"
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

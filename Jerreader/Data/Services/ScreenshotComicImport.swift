import CoreGraphics
import Foundation
import ImageIO
@preconcurrency import ReadiumShared
import UIKit
import UniformTypeIdentifiers

// 截图成册（2.6.0）：把一批漫画截图排成一本新漫画（库内仍是 CBZ），也能把新截图
// 追加到已有的截图漫画。排序、裁边、去重、黑屏、条漫拼切的规则都在
// `ScreenshotComicRules`（两端共用、对拍）；这里只负责把图片读成像素、按规则
// 裁切拼接、写成 JPEG（质量 0.9，不缩小）并经 `writeVerifiedComicArchive` 校验后
// 放进书架。追加时旧页按原字节写进新副本，指纹不变，阅读状态按指纹映射。

// MARK: - Marker

/// How the shelf knows a comic was made from screenshots: its record's
/// `fileFingerprint` (a book made here has no source file to hash) starts
/// with `fingerprintPrefix`. The fingerprint travels in backups, so the mark
/// does too. Android uses the same prefix.
enum ScreenshotComicMarker {
    static let fingerprintPrefix = "screenshot-comic:"
    /// A comic made from 拍照扫描 (2.10.0) keeps the prefix above (it is still
    /// made here, and every screenshot-comic path applies) and adds this after
    /// it, so the shelf and a backup know its source without reading anything.
    static let photoFingerprintPrefix = "screenshot-comic:photo:"
    /// The shelf card's small label (Android's cover badge says the same).
    static let badgeTitle = "截图"
    /// The same for a comic made from photos.
    static let photoBadgeTitle = "拍照"
    /// The note under 截图／图片's ways in; Android `SCREENSHOT_IMPORT_FOOTNOTE`.
    static let importFootnote =
        "截图会按截图时间排好，自动裁掉状态栏、工具栏和黑边，跳过完全相同的图，黑屏的图（可能是禁止截图的 App）默认不收。确认后才生成漫画，之后还可以继续加到同一本。"

    static func isScreenshotComic(fileFingerprint: String) -> Bool {
        fileFingerprint.hasPrefix(fingerprintPrefix)
    }

    static func newFingerprint(source: ScreenshotComicSource = .screenshot) -> String {
        (source == .photo ? photoFingerprintPrefix : fingerprintPrefix) + UUID().uuidString.lowercased()
    }

    /// Where a screenshot comic's pages came from, by its fingerprint.
    static func source(fileFingerprint: String) -> ScreenshotComicSource {
        fileFingerprint.hasPrefix(photoFingerprintPrefix) ? .photo : .screenshot
    }

    /// The shelf card's label for a comic of this source.
    static func badgeTitle(for source: ScreenshotComicSource) -> String {
        source == .photo ? photoBadgeTitle : badgeTitle
    }

    /// "拍照漫画 2026-12-10": the default title of a new comic made from photos.
    static func defaultPhotoTitle(on date: Date = Date(), calendar: Calendar = .current) -> String {
        "拍照漫画" + String(defaultTitle(on: date, calendar: calendar).dropFirst("截图漫画".count))
    }

    /// "截图漫画 2026-12-05": the default title of a new comic.
    static func defaultTitle(on date: Date = Date(), calendar: Calendar = .current) -> String {
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        let year = parts.year ?? 0
        let month = parts.month ?? 1
        let day = parts.day ?? 1
        return String(format: "截图漫画 %04ld-%02ld-%02ld", year, month, day)
    }
}

/// What a comic made here was made from (2.10.0).
enum ScreenshotComicSource: String, Codable, Sendable {
    case screenshot
    case photo
}

extension BookRecord {
    /// A comic made by 截图成册 (2.6.0) or 拍照扫描 (2.10.0).
    var isScreenshotComic: Bool {
        format == .comic && ScreenshotComicMarker.isScreenshotComic(fileFingerprint: fileFingerprint)
    }

    /// A comic made from photos (拍照扫描).
    var isPhotoComic: Bool {
        isScreenshotComic && ScreenshotComicMarker.source(fileFingerprint: fileFingerprint) == .photo
    }

    var screenshotComicSource: ScreenshotComicSource {
        ScreenshotComicMarker.source(fileFingerprint: fileFingerprint)
    }
}

// MARK: - Pictures

/// One picture picked for 截图成册, already copied into the app's own
/// temporary folder (the reader's photos and files are only read once).
struct ScreenshotSourcePicture: Identifiable, Equatable, Sendable {
    let id: UUID
    let fileURL: URL
    /// The picture's own name when the picker gave it (IMG_1234.PNG,
    /// Screenshot_20261205-101010.png …), used to sort.
    let fileName: String
    /// Its place in the reader's selection, 0 first.
    let selectionIndex: Int
    /// When it was taken, when the picker said; else read from its metadata.
    var captureTimeMillis: Int64?

    init(id: UUID = UUID(), fileURL: URL, fileName: String, selectionIndex: Int, captureTimeMillis: Int64? = nil) {
        self.id = id
        self.fileURL = fileURL
        self.fileName = fileName
        self.selectionIndex = selectionIndex
        self.captureTimeMillis = captureTimeMillis
    }
}

/// A picture read once: its summary for the rules (`ScreenshotSignature`,
/// about 1 MB; the pixels themselves are let go), its size, a small
/// thumbnail and when it was taken.
final class ScreenshotPreparedPicture: Identifiable, @unchecked Sendable {
    let source: ScreenshotSourcePicture
    let signature: ScreenshotSignature
    let thumbnail: UIImage?
    let captureTimeMillis: Int64?

    var id: UUID { source.id }
    var pixelWidth: Int { signature.width }
    var pixelHeight: Int { signature.height }

    init(source: ScreenshotSourcePicture, signature: ScreenshotSignature, thumbnail: UIImage?, captureTimeMillis: Int64?) {
        self.source = source
        self.signature = signature
        self.thumbnail = thumbnail
        self.captureTimeMillis = captureTimeMillis
    }

    var sortItem: ScreenshotSortItem {
        ScreenshotSortItem(fileName: source.fileName, captureTimeMillis: captureTimeMillis, selectionIndex: source.selectionIndex)
    }
}

enum ScreenshotComicError: LocalizedError, Equatable, Sendable {
    case unreadablePicture(String)
    case nothingToAdd
    case notScreenshotComic

    var errorDescription: String? {
        switch self {
        case let .unreadablePicture(name):
            return name.isEmpty ? "有一张图片读不出来。" : "图片“\(name)”读不出来。"
        case .nothingToAdd:
            return "没有可以放进书里的图片：全是黑屏、空白或与书里已有的页完全相同。"
        case .notScreenshotComic:
            return "只能把截图加到用截图做成的漫画里。"
        }
    }
}

/// Reading pictures into pixels and writing pages out (2.6.0).
enum ScreenshotComicPipeline {
    static let jpegQuality: CGFloat = 0.9
    static let thumbnailSide = 360
    /// A picture larger than this (in pixels) is read smaller, the same way
    /// every time it is read, so its crop boxes still fit: 50 million pixels
    /// (200 MB of RGBA) is far past any phone screen.
    static let maximumPixels = 50_000_000

    /// Reads a picture: its signature, thumbnail and capture time.
    static func prepare(_ source: ScreenshotSourcePicture) throws -> ScreenshotPreparedPicture {
        guard let imageSource = CGImageSourceCreateWithURL(
            source.fileURL as CFURL,
            [kCGImageSourceShouldCache: false] as CFDictionary
        ) else { throw ScreenshotComicError.unreadablePicture(source.fileName) }
        let signature: ScreenshotSignature
        do {
            guard let image = decodeFull(imageSource), let rgba = rgbaPixels(of: image) else {
                throw ScreenshotComicError.unreadablePicture(source.fileName)
            }
            signature = ScreenshotComicRules.signature(width: image.width, height: image.height, rgba: rgba)
        }
        let properties = CGImageSourceCopyPropertiesAtIndex(imageSource, 0, nil) as? [CFString: Any] ?? [:]
        let thumbnail = CGImageSourceCreateThumbnailAtIndex(imageSource, 0, [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: thumbnailSide,
        ] as CFDictionary).map { UIImage(cgImage: $0) }
        return ScreenshotPreparedPicture(
            source: source,
            signature: signature,
            thumbnail: thumbnail,
            captureTimeMillis: source.captureTimeMillis ?? captureTime(from: properties)
        )
    }

    /// The picture at full size, turned upright (its orientation applied).
    static func decodeFull(_ source: CGImageSource) -> CGImage? {
        guard let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = (properties[kCGImagePropertyPixelWidth] as? NSNumber)?.intValue,
              let height = (properties[kCGImagePropertyPixelHeight] as? NSNumber)?.intValue,
              width > 0, height > 0
        else { return nil }
        var side = max(width, height)
        let pixels = Double(width) * Double(height)
        if pixels > Double(maximumPixels) {
            side = Int(Double(side) * (Double(maximumPixels) / pixels).squareRoot())
        }
        return CGImageSourceCreateThumbnailAtIndex(source, 0, [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: max(side, 1),
            kCGImageSourceShouldCacheImmediately: true,
        ] as CFDictionary)
    }

    static func decodeFull(url: URL) -> CGImage? {
        guard let source = CGImageSourceCreateWithURL(url as CFURL, [kCGImageSourceShouldCache: false] as CFDictionary) else {
            return nil
        }
        return decodeFull(source)
    }

    static func decodeFull(data: Data) -> CGImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary) else {
            return nil
        }
        return decodeFull(source)
    }

    /// R G B A bytes, top row first, on white (a transparent pixel reads as paper).
    static func rgbaPixels(of image: CGImage) -> [UInt8]? {
        let width = image.width
        let height = image.height
        guard width > 0, height > 0 else { return nil }
        var pixels = [UInt8](repeating: 0, count: width * height * 4)
        let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = rgbaContext(buffer, width: width, height: height) else { return false }
            context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
            return true
        }
        return drawn ? pixels : nil
    }

    /// A white RGBA context over `buffer` (top row first).
    private static func rgbaContext(_ buffer: UnsafeMutableRawBufferPointer, width: Int, height: Int) -> CGContext? {
        guard let base = buffer.baseAddress,
              let space = CGColorSpace(name: CGColorSpace.sRGB),
              let context = CGContext(
                  data: base,
                  width: width,
                  height: height,
                  bitsPerComponent: 8,
                  bytesPerRow: width * 4,
                  space: space,
                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue
              )
        else { return nil }
        context.setFillColor(CGColor(srgbRed: 1, green: 1, blue: 1, alpha: 1))
        context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        context.interpolationQuality = .none
        return context
    }

    /// The pixels of `box` (top-left origin) of a picture.
    static func crop(_ image: CGImage, _ box: ScreenshotBox) -> CGImage? {
        let bounded = CGRect(x: box.x0, y: box.y0, width: box.width, height: box.height)
            .intersection(CGRect(x: 0, y: 0, width: image.width, height: image.height))
        guard !bounded.isNull, bounded.width >= 1, bounded.height >= 1 else { return nil }
        if bounded.width == CGFloat(image.width), bounded.height == CGFloat(image.height) { return image }
        return image.cropping(to: bounded)
    }

    /// A page of pieces drawn one under the other, as wide as the first, and
    /// its pixels (for its fingerprint).
    static func stitch(_ pieces: [(image: CGImage, box: ScreenshotBox)]) -> (image: CGImage, rgba: [UInt8])? {
        guard let first = pieces.first, first.box.width > 0 else { return nil }
        let width = first.box.width
        let height = pieces.reduce(0) { $0 + $1.box.height }
        guard height > 0 else { return nil }
        var pixels = [UInt8](repeating: 0, count: width * height * 4)
        let image = pixels.withUnsafeMutableBytes { buffer -> CGImage? in
            guard let context = rgbaContext(buffer, width: width, height: height) else { return nil }
            var y = 0
            for piece in pieces {
                guard let cropped = crop(piece.image, piece.box) else { return nil }
                let h = piece.box.height
                // Core Graphics counts up from the bottom; the buffer's first row is the top.
                context.draw(cropped, in: CGRect(x: 0, y: height - y - h, width: piece.box.width, height: h))
                y += h
            }
            return context.makeImage()
        }
        guard let image else { return nil }
        return (image, pixels)
    }

    static func jpegData(_ image: CGImage) -> Data? {
        let data = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(
            data as CFMutableData,
            UTType.jpeg.identifier as CFString,
            1,
            nil
        ) else { return nil }
        CGImageDestinationAddImage(
            destination,
            image,
            [kCGImageDestinationLossyCompressionQuality: jpegQuality] as CFDictionary
        )
        guard CGImageDestinationFinalize(destination) else { return nil }
        return data as Data
    }

    // MARK: Capture time

    /// When the picture was taken, from its EXIF (or TIFF) date, in ms since
    /// 1970; the EXIF time-zone offset and fraction of a second when given.
    static func captureTime(from properties: [CFString: Any], timeZone: TimeZone = .current) -> Int64? {
        let exif = properties[kCGImagePropertyExifDictionary] as? [CFString: Any]
        let tiff = properties[kCGImagePropertyTIFFDictionary] as? [CFString: Any]
        let original = exif?[kCGImagePropertyExifDateTimeOriginal] as? String
        let digitized = exif?[kCGImagePropertyExifDateTimeDigitized] as? String
        guard let raw = original ?? digitized ?? (tiff?[kCGImagePropertyTIFFDateTime] as? String) else { return nil }
        let offset = (exif?[kCGImagePropertyExifOffsetTimeOriginal] as? String)
            ?? (exif?[kCGImagePropertyExifOffsetTime] as? String)
        let subsecond = original != nil
            ? exif?[kCGImagePropertyExifSubsecTimeOriginal] as? String
            : exif?[kCGImagePropertyExifSubsecTime] as? String
        return exifTime(raw, offset: offset, subsecond: subsecond, timeZone: timeZone)
    }

    /// "2026:12:05 10:10:10" (+ "+09:00", "123") → ms since 1970.
    static func exifTime(_ raw: String, offset: String?, subsecond: String?, timeZone: TimeZone = .current) -> Int64? {
        let text = String(raw.trimmingCharacters(in: .whitespacesAndNewlines).prefix(19))
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.dateFormat = "yyyy:MM:dd HH:mm:ss"
        formatter.timeZone = offset.flatMap(Self.timeZone(offset:)) ?? timeZone
        guard let date = formatter.date(from: text) else { return nil }
        var millis = Int64((date.timeIntervalSince1970 * 1_000).rounded())
        if let subsecond {
            let digits = subsecond.trimmingCharacters(in: .whitespaces).prefix { $0.isASCII && $0.isNumber }
            if !digits.isEmpty {
                let three = String((digits + "000").prefix(3))
                millis += Int64(three) ?? 0
            }
        }
        return millis
    }

    /// "+09:00" or "-05:30".
    private static func timeZone(offset: String) -> TimeZone? {
        let text = offset.trimmingCharacters(in: .whitespaces)
        guard text.count >= 6, let sign = text.first, sign == "+" || sign == "-" else { return nil }
        let parts = text.dropFirst().split(separator: ":")
        guard parts.count == 2, let hours = Int(parts[0]), let minutes = Int(parts[1]) else { return nil }
        let seconds = (hours * 3_600 + minutes * 60) * (sign == "-" ? -1 : 1)
        return TimeZone(secondsFromGMT: seconds)
    }
}

// MARK: - What is kept with a screenshot comic

/// Kept for each screenshot comic in the app's own data folder (never in
/// the book file): the screen bands found, how its pages were made (one a
/// picture, or cut from a strip), and each page's picture hash and
/// fingerprint, which the next batch is checked against (追加).
struct ScreenshotComicRecord: Codable, Equatable, Sendable {
    /// 2: `source` (2.10.0). A version 1 record reads as `.screenshot`.
    static let currentVersion = 2

    var version: Int
    /// What the pages were made from.
    var source: ScreenshotComicSource
    /// The pages were cut from a vertical strip (竖向条漫), not one a picture.
    var webtoon: Bool
    var bands: [Band]
    var pages: [Page]

    struct Band: Codable, Equatable, Sendable {
        var width: Int
        var height: Int
        var top: Int
        var bottom: Int
    }

    struct Page: Codable, Equatable, Sendable {
        /// SHA-256 of the page's bytes in the comic archive.
        var sha256: String
        var fingerprint: Print
    }

    /// `ScreenshotFingerprint`, its hashes as 16 hex digits and its grid as
    /// base64, one byte a cell.
    struct Print: Codable, Equatable, Sendable {
        var horizontal: String
        var vertical: String
        var thumbWidth: Int
        var thumbHeight: Int
        var thumb: String

        init(_ fingerprint: ScreenshotFingerprint) {
            horizontal = String(fingerprint.horizontal, radix: 16)
            vertical = String(fingerprint.vertical, radix: 16)
            thumbWidth = fingerprint.thumbWidth
            thumbHeight = fingerprint.thumbHeight
            thumb = Data(fingerprint.thumb.map { UInt8(clamping: $0) }).base64EncodedString()
        }

        var fingerprint: ScreenshotFingerprint? {
            guard let horizontal = UInt64(horizontal, radix: 16),
                  let vertical = UInt64(vertical, radix: 16),
                  let bytes = Data(base64Encoded: thumb),
                  bytes.count == thumbWidth * thumbHeight
            else { return nil }
            return ScreenshotFingerprint(
                horizontal: horizontal,
                vertical: vertical,
                thumbWidth: thumbWidth,
                thumbHeight: thumbHeight,
                thumb: bytes.map { Int($0) }
            )
        }
    }

    init(
        source: ScreenshotComicSource = .screenshot,
        webtoon: Bool,
        bands: [ScreenshotSizeBands],
        pages: [(sha256: String, fingerprint: ScreenshotFingerprint)]
    ) {
        version = Self.currentVersion
        self.source = source
        self.webtoon = webtoon
        self.bands = bands.map { Band(width: $0.width, height: $0.height, top: $0.bands.top, bottom: $0.bands.bottom) }
        self.pages = pages.map { Page(sha256: $0.sha256, fingerprint: Print($0.fingerprint)) }
    }

    var sizeBands: [ScreenshotSizeBands] {
        bands.map {
            ScreenshotSizeBands(width: $0.width, height: $0.height, bands: ScreenshotBands(top: $0.top, bottom: $0.bottom))
        }
    }

    private enum CodingKeys: String, CodingKey {
        case version, source, webtoon, bands, pages
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        version = try container.decode(Int.self, forKey: .version)
        source = try container.decodeIfPresent(ScreenshotComicSource.self, forKey: .source) ?? .screenshot
        webtoon = try container.decode(Bool.self, forKey: .webtoon)
        bands = try container.decode([Band].self, forKey: .bands)
        pages = try container.decode([Page].self, forKey: .pages)
    }

    /// Bands found before, with those of a new batch put over them.
    static func merged(_ old: [ScreenshotSizeBands], _ new: [ScreenshotSizeBands]) -> [ScreenshotSizeBands] {
        var merged = old.filter { band in !new.contains { $0.width == band.width && $0.height == band.height } }
        merged.append(contentsOf: new)
        return merged
    }
}

/// `Application Support/Jerreader/ScreenshotComics/<book>.json`, one file a
/// screenshot comic, written whole and renamed into place.
final class ScreenshotComicStore: @unchecked Sendable {
    static let shared = ScreenshotComicStore()
    static let directoryName = "ScreenshotComics"

    private let rootDirectoryURL: URL?
    private let fileManager: FileManager
    private let lock = NSLock()

    /// - Parameter rootDirectoryURL: the folder `ScreenshotComics` goes in;
    ///   `Application Support/Jerreader` when nil.
    init(rootDirectoryURL: URL? = nil, fileManager: FileManager = .default) {
        self.rootDirectoryURL = rootDirectoryURL
        self.fileManager = fileManager
    }

    func record(for bookID: UUID) -> ScreenshotComicRecord? {
        lock.lock()
        defer { lock.unlock() }
        guard let url = fileURL(for: bookID), let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(ScreenshotComicRecord.self, from: data)
    }

    @discardableResult
    func save(_ record: ScreenshotComicRecord, for bookID: UUID) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard let url = fileURL(for: bookID) else { return false }
        do {
            try fileManager.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.sortedKeys]
            try encoder.encode(record).write(to: url, options: .atomic)
            return true
        } catch {
            return false
        }
    }

    func remove(_ bookID: UUID) {
        lock.lock()
        defer { lock.unlock() }
        guard let url = fileURL(for: bookID) else { return }
        try? fileManager.removeItem(at: url)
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
        return root
            .appendingPathComponent(Self.directoryName, isDirectory: true)
            .appendingPathComponent("\(bookID.uuidString.lowercased()).json", isDirectory: false)
    }
}

// MARK: - Writing

/// An existing screenshot comic new pictures go into (追加).
struct ScreenshotComicAppendTarget: Sendable {
    let localFileName: String
    /// Each page's reading-order href, SHA-256 and fingerprint, in order.
    let pageHrefs: [String]
    let pageHashes: [String]
    let pageFingerprints: [ScreenshotFingerprint]
    let bands: [ScreenshotSizeBands]
    let webtoon: Bool
    /// What its pages were made from (kept when pages are added).
    var source: ScreenshotComicSource = .screenshot

    var pageCount: Int { pageHashes.count }
}

/// A comic written by 截图成册, checked, in Books, not yet on the shelf.
struct ScreenshotComicWriteResult: Sendable {
    let archive: VerifiedComicArchive
    let record: ScreenshotComicRecord
    /// Pages the pictures made.
    let addedPages: Int
    /// For 追加: how the old copy's pages, position, bookmarks and state map
    /// onto the new one (`ComicRegenerationApplier.apply`).
    let plan: ComicRegenerationPlan?
}

extension EPUBImportService {
    /// What 追加 needs of a screenshot comic: its pages' hrefs and hashes
    /// (read without changing the file), and their fingerprints, from what
    /// was kept for the book while that still matches its pages, otherwise
    /// worked out from the pages themselves.
    func screenshotComicAppendTarget(
        localFileName: String,
        record: ScreenshotComicRecord?
    ) async throws -> ScreenshotComicAppendTarget {
        let pages = try await libraryComicPages(localFileName: localFileName)
        var fingerprints: [ScreenshotFingerprint] = []
        if let record, record.pages.map(\.sha256) == pages.fingerprints {
            fingerprints = record.pages.compactMap(\.fingerprint.fingerprint)
        }
        if fingerprints.count != pages.fingerprints.count {
            fingerprints = try await computedPageFingerprints(localFileName: localFileName)
        }
        guard fingerprints.count == pages.fingerprints.count else { throw BookImportError.invalidComic }
        return ScreenshotComicAppendTarget(
            localFileName: localFileName,
            pageHrefs: pages.hrefs,
            pageHashes: pages.fingerprints,
            pageFingerprints: fingerprints,
            bands: record?.sizeBands ?? [],
            webtoon: record?.webtoon ?? false,
            source: record?.source ?? .screenshot
        )
    }

    /// Every page's fingerprint over its whole picture.
    private func computedPageFingerprints(localFileName: String) async throws -> [ScreenshotFingerprint] {
        try await withLibraryComic(localFileName: localFileName) { publication in
            var prints: [ScreenshotFingerprint] = []
            for link in publication.readingOrder {
                try Task.checkCancellation()
                guard let signature = await Self.pageSignature(publication, link) else {
                    throw BookImportError.invalidComic
                }
                prints.append(ScreenshotComicRules.fingerprint(
                    signature,
                    box: .full(width: signature.width, height: signature.height)
                ))
            }
            return prints
        }
    }

    private static func pageSignature(_ publication: Publication, _ link: Link) async -> ScreenshotSignature? {
        guard let data = await ComicEPUBInspector.data(of: publication, link: link),
              let image = ScreenshotComicPipeline.decodeFull(data: data),
              let rgba = ScreenshotComicPipeline.rgbaPixels(of: image)
        else { return nil }
        return ScreenshotComicRules.signature(width: image.width, height: image.height, rgba: rgba)
    }

    /// Opens a library comic only to read it; its modification time is put back.
    private func withLibraryComic<T: Sendable>(
        localFileName: String,
        _ body: (Publication) async throws -> T
    ) async throws -> T {
        let url = try LibraryPaths.bookURL(fileName: localFileName, fileManager: fileManager, rootDirectoryURL: rootDirectoryURL)
        guard fileManager.isReadableFile(atPath: url.path) else { throw BookImportError.inaccessibleFile }
        let access = try? LibraryPublicationReadOnlyAccess.prepare(url: url, fileManager: fileManager)
        defer { access?.restoreModificationDate() }
        let publication = try await openPublication(at: url, expectedFormat: .informalComic, invalidError: .invalidComic)
        defer { publication.close() }
        return try await body(publication)
    }

    /// Writes the pictures (in book order, each one the reader kept) as a
    /// comic: one page a picture cut to its box, or (`webtoon`) the strip of
    /// pictures, their repeats cut off, sliced into pages. With `target`,
    /// the target's pages come first and last, unchanged byte for byte, the
    /// new ones before its page `insertAt` (its page count for the end).
    /// Pages are JPEG at quality 0.9, full size. The archive is checked
    /// before it reaches Books; a failure or cancellation leaves nothing.
    ///
    /// `source: .photo` (拍照扫描): the pictures are pages already cut, so each
    /// goes in whole as its own page (no crop, no strip, `webtoon` ignored).
    func writeScreenshotComic(
        _ pictures: [ScreenshotPreparedPicture],
        webtoon requestedWebtoon: Bool,
        title: String,
        language: String?,
        direction: ComicReadingDirection,
        source: ScreenshotComicSource = .screenshot,
        appendingTo target: ScreenshotComicAppendTarget? = nil,
        insertAt requestedInsert: Int? = nil,
        progress: @escaping @Sendable (Double) -> Void = { _ in }
    ) async throws -> ScreenshotComicWriteResult {
        guard !pictures.isEmpty else { throw ScreenshotComicError.nothingToAdd }
        let webtoon = source == .photo ? false : requestedWebtoon
        let signatures = pictures.map(\.signature)
        let batch = ScreenshotComicRules.analyzeBatch(
            signatures,
            existing: target?.pageFingerprints ?? [],
            knownBands: target?.bands ?? [],
            mode: source == .photo ? .photo : .screenshot
        )
        let oldCount = target?.pageCount ?? 0
        let insertAt = min(max(requestedInsert ?? oldCount, 0), oldCount)

        if let target {
            return try await withLibraryComic(localFileName: target.localFileName) { publication in
                let links = publication.readingOrder
                guard links.count == target.pageCount else { throw BookImportError.invalidComic }
                var previous: ScreenshotSignature?
                if webtoon, insertAt > 0 {
                    previous = await Self.pageSignature(publication, links[insertAt - 1])
                }
                let newPages = Self.plannedPages(pictures, batch: batch, webtoon: webtoon, previous: previous)
                guard !newPages.isEmpty else { throw ScreenshotComicError.nothingToAdd }
                return try await self.writeScreenshotPages(
                    pictures,
                    batch: batch,
                    newPages: newPages,
                    webtoon: webtoon,
                    source: source,
                    title: title,
                    language: language,
                    direction: direction,
                    old: (publication: publication, links: links, target: target),
                    insertAt: insertAt,
                    progress: progress
                )
            }
        }
        let newPages = Self.plannedPages(pictures, batch: batch, webtoon: webtoon, previous: nil)
        guard !newPages.isEmpty else { throw ScreenshotComicError.nothingToAdd }
        return try await writeScreenshotPages(
            pictures,
            batch: batch,
            newPages: newPages,
            webtoon: webtoon,
            source: source,
            title: title,
            language: language,
            direction: direction,
            old: nil,
            insertAt: 0,
            progress: progress
        )
    }

    /// The new pages: one a picture cut to its own box; or the strip.
    static func plannedPages(
        _ pictures: [ScreenshotPreparedPicture],
        batch: ScreenshotBatch,
        webtoon: Bool,
        previous: ScreenshotSignature?
    ) -> [ScreenshotPage] {
        if webtoon {
            return ScreenshotComicRules.planWebtoon(
                pictures.map(\.signature),
                boxes: batch.items.map(\.unifiedBox),
                previous: previous,
                previousBox: previous.map { .full(width: $0.width, height: $0.height) }
            ).pages
        }
        return pictures.indices.compactMap { index in
            let box = ScreenshotBox.full(width: pictures[index].pixelWidth, height: pictures[index].pixelHeight)
            return box.isEmpty ? nil : ScreenshotPage(pieces: [ScreenshotPiece(picture: index, box: box)])
        }
    }

    private enum PlannedPage {
        case old(Int)
        case new(Int)
    }

    private func writeScreenshotPages(
        _ pictures: [ScreenshotPreparedPicture],
        batch: ScreenshotBatch,
        newPages: [ScreenshotPage],
        webtoon: Bool,
        source: ScreenshotComicSource,
        title: String,
        language: String?,
        direction: ComicReadingDirection,
        old: (publication: Publication, links: [Link], target: ScreenshotComicAppendTarget)?,
        insertAt: Int,
        progress: @escaping @Sendable (Double) -> Void
    ) async throws -> ScreenshotComicWriteResult {
        let oldCount = old?.target.pageCount ?? 0
        let plan: [PlannedPage] = (0 ..< insertAt).map { .old($0) }
            + newPages.indices.map { .new($0) }
            + (insertAt ..< oldCount).map { .old($0) }
        var decoded: [Int: CGImage] = [:]
        var decodedOrder: [Int] = []
        var newPrints: [Int: ScreenshotFingerprint] = [:]
        func picture(_ index: Int) throws -> CGImage {
            if let image = decoded[index] { return image }
            guard let image = ScreenshotComicPipeline.decodeFull(url: pictures[index].source.fileURL),
                  image.width == pictures[index].pixelWidth, image.height == pictures[index].pixelHeight
            else { throw BookImportError.invalidComic }
            decoded[index] = image
            decodedOrder.append(index)
            // A strip page draws from two pictures at most at a time.
            while decodedOrder.count > 2 {
                decoded[decodedOrder.removeFirst()] = nil
            }
            return image
        }
        let total = Double(plan.count)
        let archive = try await writeVerifiedComicArchive(
            title: title,
            author: nil,
            language: language,
            direction: direction,
            pageCount: plan.count,
            makesCover: old == nil
        ) { index in
            defer { progress(min(Double(index + 1) / total, 1) * 0.92) }
            switch plan[index] {
            case let .old(page):
                guard let old,
                      let data = await ComicEPUBInspector.data(of: old.publication, link: old.links[page]),
                      !data.isEmpty
                else { throw BookImportError.invalidComic }
                let link = old.links[page]
                let fileExtension = ComicEPUBInspector.comicImageExtension(
                    mediaType: link.mediaType?.string,
                    path: link.url().string
                ) ?? "jpg"
                return (data, fileExtension)
            case let .new(number):
                let page = newPages[number]
                if !webtoon, page.pieces.count == 1 {
                    let piece = page.pieces[0]
                    guard let cropped = ScreenshotComicPipeline.crop(try picture(piece.picture), piece.box),
                          let data = ScreenshotComicPipeline.jpegData(cropped)
                    else { throw BookImportError.invalidComic }
                    newPrints[number] = ScreenshotComicRules.fingerprint(pictures[piece.picture].signature, box: piece.box)
                    return (data, "jpg")
                }
                var parts: [(image: CGImage, box: ScreenshotBox)] = []
                for piece in page.pieces {
                    parts.append((try picture(piece.picture), piece.box))
                }
                guard let stitched = ScreenshotComicPipeline.stitch(parts),
                      let data = ScreenshotComicPipeline.jpegData(stitched.image)
                else { throw BookImportError.invalidComic }
                let signature = ScreenshotComicRules.signature(
                    width: stitched.image.width,
                    height: stitched.image.height,
                    rgba: stitched.rgba
                )
                newPrints[number] = ScreenshotComicRules.fingerprint(
                    signature,
                    box: .full(width: signature.width, height: signature.height)
                )
                return (data, "jpg")
            }
        }
        progress(1)
        var pages: [(sha256: String, fingerprint: ScreenshotFingerprint)] = []
        for (index, entry) in plan.enumerated() {
            switch entry {
            case let .old(page):
                if let target = old?.target {
                    pages.append((archive.pageFingerprints[index], target.pageFingerprints[page]))
                }
            case let .new(number):
                if let print = newPrints[number] {
                    pages.append((archive.pageFingerprints[index], print))
                }
            }
        }
        // Pages added to a comic keep what it was made from and how it is laid out.
        let record = ScreenshotComicRecord(
            source: old?.target.source ?? source,
            webtoon: source == .photo ? (old?.target.webtoon ?? false) : webtoon,
            bands: ScreenshotComicRecord.merged(old?.target.bands ?? [], batch.bands),
            pages: pages
        )
        var regeneration: ComicRegenerationPlan?
        if let target = old?.target {
            regeneration = ComicRegenerationPlan(
                oldLocalFileName: target.localFileName,
                newLocalFileName: archive.localFileName,
                oldPageHrefs: target.pageHrefs,
                newPageLocatorJSON: archive.pageLocatorJSON,
                pageMapping: ComicPageRemap.mapping(old: target.pageHashes, new: archive.pageFingerprints)
            )
        }
        return ScreenshotComicWriteResult(
            archive: archive,
            record: record,
            addedPages: newPages.count,
            plan: regeneration
        )
    }
}

import CryptoKit
import Foundation
import ImageIO
import PDFKit
import ReadiumZIPFoundation

/// The book itself is an immutable input. Both the tiny derived record and
/// the decoded value can be discarded without touching application data.
actor SpineCache {
    static let shared = SpineCache()
    private var ready: [String: SpineArt] = [:]
    // A cover may still be arriving on the first read. Share that work
    // with concurrent callers, but retain only a complete sample.
    private struct Sample: Sendable {
        let art: SpineArt
        let complete: Bool
    }
    private var jobs: [String: Task<Sample, Never>] = [:]

    struct Source: Hashable, Sendable {
        let fingerprint: String
        let file: String
        let cover: String?
        var key: String {
            let bytes = Data((fingerprint + "\u{0}" + (cover ?? "")).utf8)
            return SHA256.hash(data: bytes).map { String(format: "%02x", $0) }.joined()
        }

        @MainActor init(_ book: BookRecord) {
            fingerprint = book.fileFingerprint
            file = book.localFileName
            cover = book.coverFileName
        }
    }

    func art(_ input: Source) async -> SpineArt {
        let key = input.key
        if let value = ready[key] { return value }
        if let task = jobs[key] { return await task.value.art }
        let task = Task.detached(priority: .utility) { await Self.read(input, key: key) }
        jobs[key] = task
        let value = await task.value
        jobs[key] = nil
        guard value.complete else { return value.art }
        if ready.count >= 1024 { ready.removeAll(keepingCapacity: true) }
        ready[key] = value.art
        return value.art
    }

    private static func read(_ input: Source, key: String) async -> Sample {
        let fm = FileManager.default
        let dir = fm.urls(for: .cachesDirectory, in: .userDomainMask).first?
            .appendingPathComponent("Spines-v1", isDirectory: true)
        let cache = dir?.appendingPathComponent(key)
        if let cache, let data = try? Data(contentsOf: cache),
           let art = try? JSONDecoder().decode(SpineArt.self, from: data), art.pages > 0,
           SpineArt.contrast(art.base, art.ink) >= 4.5 { return Sample(art: art, complete: true) }
        let url = try? LibraryPaths.bookURL(fileName: input.file)
        var count: Int?
        if let url { count = await pages(url) }
        let pixels = input.cover.flatMap { try? LibraryPaths.coverURL(fileName: $0) }.map(sample) ?? []
        let result = SpineArt(fingerprint: input.fingerprint, pixels: pixels, pages: count ?? 200)
        let complete = count != nil && (input.cover == nil || !pixels.isEmpty)
        if let cache, let dir, complete {
            try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
            try? JSONEncoder().encode(result).write(to: cache, options: .atomic)
        }
        return Sample(art: result, complete: complete)
    }

    static func pages(_ url: URL) async -> Int? {
        let ext = url.pathExtension.lowercased()
        if ext == "pdf" { return PDFDocument(url: url)?.pageCount }
        guard let archive = try? await Archive(url: url, accessMode: .read),
              let entries = try? await archive.entries() else { return nil }
        if ext == "cbz" || ext == "zip" {
            let images = Set(["jpg", "jpeg", "webp", "png", "avif", "heic", "gif", "bmp"])
            return max(1, entries.filter { images.contains(($0.path as NSString).pathExtension.lowercased()) }.count)
        }
        var length: Int64 = 0
        for item in entries where ["xhtml", "html", "htm"].contains((item.path as NSString).pathExtension.lowercased()) {
            length += Int64(min(UInt64(Int64.max - length), item.uncompressedSize))
        }
        return SpineArt.epubPages(length)
    }

    private static func sample(_ url: URL) -> [Int] {
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
                                        kCGImageSourceThumbnailMaxPixelSize: 96,
                                        kCGImageSourceCreateThumbnailWithTransform: true]
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
              let context = CGContext(data: nil, width: 24, height: 36, bitsPerComponent: 8, bytesPerRow: 96,
                                      space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue),
              let data = context.data?.assumingMemoryBound(to: UInt8.self) else { return [] }
        context.setFillColor(gray: 1, alpha: 1)
        context.fill(CGRect(x: 0, y: 0, width: 24, height: 36))
        context.draw(image, in: CGRect(x: 0, y: 0, width: 24, height: 36))
        return stride(from: 0, to: 24 * 36 * 4, by: 4).map { offset in
            let red = Int(data[offset]) << 16
            let green = Int(data[offset + 1]) << 8
            return red | green | Int(data[offset + 2])
        }
    }
}

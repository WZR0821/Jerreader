import Foundation
import ImageIO
import UniformTypeIdentifiers

/// The comic crops that go with encounters and favorites (2.7.0 §2.4): small
/// JPEG files in `Application Support/LearningMedia/<UUID>.jpg`, referenced by
/// file name only.
struct LearningMediaStore: Sendable {
    let directory: URL

    /// The longest side a crop is scaled down to, in pixels.
    static let maximumSide = 640
    static let jpegQuality = 0.8
    /// How far the block's box grows on every side, as a share of its width/height.
    static let margin = 0.15

    static let shared = LearningMediaStore(directory: defaultDirectory)

    static var defaultDirectory: URL {
        let base = (try? FileManager.default.url(
            for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true
        )) ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent("LearningMedia", isDirectory: true)
    }

    init(directory: URL) {
        self.directory = directory
    }

    func url(for fileName: String) -> URL {
        directory.appendingPathComponent(fileName, isDirectory: false)
    }

    func exists(_ fileName: String) -> Bool {
        FileManager.default.fileExists(atPath: url(for: fileName).path)
    }

    func data(for fileName: String) -> Data? {
        try? Data(contentsOf: url(for: fileName))
    }

    /// Stores `data` under a new `<UUID>.jpg` and returns the file name.
    func write(_ data: Data) throws -> String {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let name = UUID().uuidString + ".jpg"
        try data.write(to: url(for: name), options: .atomic)
        return name
    }

    /// Stores `data` under a given name (a backup restore keeps the names).
    func write(_ data: Data, named fileName: String) throws {
        guard Self.isValid(fileName) else { throw CocoaError(.fileWriteInvalidFileName) }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try data.write(to: url(for: fileName), options: .atomic)
    }

    func delete(_ fileName: String) {
        guard Self.isValid(fileName) else { return }
        try? FileManager.default.removeItem(at: url(for: fileName))
    }

    /// Plain `<name>.jpg`: no separators, no dots in front.
    static func isValid(_ fileName: String) -> Bool {
        !fileName.isEmpty && !fileName.contains("/") && !fileName.contains("\\") && !fileName.hasPrefix(".")
            && fileName.lowercased().hasSuffix(".jpg")
    }

    /// The region of the page to crop for a block: its box grown by the margin
    /// on every side and clamped to the page, in 0…1 page coordinates.
    static func cropRegion(for bounds: CGRect) -> CGRect {
        let grown = bounds.insetBy(dx: -bounds.width * margin, dy: -bounds.height * margin)
        return grown.intersection(CGRect(x: 0, y: 0, width: 1, height: 1))
    }

    /// A JPEG of the block with its margin, cut from the page's original image
    /// (not the erased one), at most `maximumSide` pixels on the long side.
    static func cropJPEG(from page: CGImage, blockBounds: CGRect) -> Data? {
        let region = cropRegion(for: blockBounds)
        guard !region.isNull, region.width > 0, region.height > 0 else { return nil }
        let rect = CGRect(
            x: region.minX * CGFloat(page.width),
            y: region.minY * CGFloat(page.height),
            width: region.width * CGFloat(page.width),
            height: region.height * CGFloat(page.height)
        ).integral.intersection(CGRect(x: 0, y: 0, width: page.width, height: page.height))
        guard rect.width >= 1, rect.height >= 1, let source = page.cropping(to: rect) else { return nil }
        // Drawn into an opaque bitmap: JPEG has no alpha, and the long side is capped.
        let longest = max(source.width, source.height)
        let scale = longest > maximumSide ? Double(maximumSide) / Double(longest) : 1
        let width = max(Int((Double(source.width) * scale).rounded()), 1)
        let height = max(Int((Double(source.height) * scale).rounded()), 1)
        guard let context = CGContext(
            data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
        ) else { return nil }
        context.interpolationQuality = .high
        context.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
        context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        context.draw(source, in: CGRect(x: 0, y: 0, width: width, height: height))
        guard let cropped = context.makeImage() else { return nil }
        let output = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(
            output, UTType.jpeg.identifier as CFString, 1, nil
        ) else { return nil }
        CGImageDestinationAddImage(destination, cropped, [
            kCGImageDestinationLossyCompressionQuality: jpegQuality,
        ] as CFDictionary)
        guard CGImageDestinationFinalize(destination) else { return nil }
        return output as Data
    }
}

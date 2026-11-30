import CoreGraphics
import Foundation
import ImageIO
@preconcurrency import Vision
import VisionKit

/// One block of text read off a comic page (2.2.0).
struct MangaReadBlock: Equatable, Sendable {
    /// The reading, tidied (`MangaTextPolicy.tidy`).
    let text: String
    let source: MangaTextSource
    let isSoundEffect: Bool
    /// The block in unit coordinates of the page: 0…1, origin top-left.
    let bounds: CGRect
    /// The glyphs alone, furigana left out, in the same coordinates.
    let textBounds: CGRect
    let isVertical: Bool
    /// The language the reading was tidied and judged in, and is translated
    /// from: the book's, or for a book without a language tag the one the
    /// reading itself points to (`MangaTextLanguage.resolved`).
    let language: MangaTextLanguage
}

enum MangaReadOutcome: Equatable, Sendable {
    case found(MangaReadBlock)
    /// Something text-shaped was there, but no crop gave a believable reading.
    case unreadable(bounds: CGRect, source: MangaTextSource)
    /// A page number or a watermark.
    case pageFurniture
    /// Nothing that looks like text under the finger.
    case nothing
}

/// Reads the text of one crop.
protocol MangaTextRecognizer: Sendable {
    /// Whether it reads vertical columns; the others get vertical text
    /// re-laid as one horizontal line first.
    var readsVerticalText: Bool { get }
    func transcript(of image: CGImage, language: MangaTextLanguage) async -> String?
}

/// The system's Live Text (VisionKit): reads vertical Japanese, which
/// `VNRecognizeTextRequest` does not, but gives neither confidence nor boxes,
/// so every crop is judged by `MangaTextPolicy.isPlausible`. Reuses one
/// `ImageAnalyzer` and falls back to Vision if Live Text returns nothing.
final class LiveTextMangaRecognizer: MangaTextRecognizer, @unchecked Sendable {
    let readsVerticalText = true
    private let analyzer = ImageAnalyzer()
    private let fallback = VisionMangaRecognizer()

    func transcript(of image: CGImage, language: MangaTextLanguage) async -> String? {
        var configuration = ImageAnalyzer.Configuration([.text])
        configuration.locales = language.recognitionLocales
        if let analysis = try? await analyzer.analyze(
            image,
            orientation: .up,
            configuration: configuration
        ), !analysis.transcript.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return analysis.transcript
        }
        return await fallback.transcript(of: image, language: language)
    }
}

/// Vision's text request, for devices without Live Text. Horizontal only.
struct VisionMangaRecognizer: MangaTextRecognizer {
    let readsVerticalText = false

    func transcript(of image: CGImage, language: MangaTextLanguage) async -> String? {
        let locales = language.recognitionLocales
        return await Task.detached(priority: .userInitiated) {
            let request = VNRecognizeTextRequest()
            request.recognitionLevel = .accurate
            request.usesLanguageCorrection = true
            request.recognitionLanguages = locales
            let handler = VNImageRequestHandler(cgImage: image, options: [:])
            guard (try? handler.perform([request])) != nil else { return nil }
            let lines = (request.results ?? [])
                .sorted {
                    // Vision's origin is bottom-left: higher lines first.
                    abs($0.boundingBox.midY - $1.boundingBox.midY) > 0.02
                        ? $0.boundingBox.midY > $1.boundingBox.midY
                        : $0.boundingBox.minX < $1.boundingBox.minX
                }
                .compactMap { $0.topCandidates(1).first }
                .filter { $0.confidence >= 0.2 }
                .map(\.string)
            return lines.isEmpty ? nil : lines.joined(separator: "\n")
        }.value
    }
}

enum MangaRecognizers {
    static func preferred() -> any MangaTextRecognizer {
        ImageAnalyzer.isSupported ? LiveTextMangaRecognizer() : VisionMangaRecognizer()
    }
}

/// Page analysis and reading, off the main thread. Keeps the last few pages
/// labelled and every reading of them, so a second tap on a balloon, or a
/// balloon the page scan already read, answers at once.
actor MangaPageTextReader {
    /// Pages are analysed at most this large on their long side.
    static let maximumAnalysisSide = 2_200
    private static let cachedPageCount = 3

    private struct PageState {
        let analysis: MangaPageAnalysis
        var inverted: MangaPageAnalysis?
        /// Readings by block (pixel rect and whether inverted); text "" when unreadable.
        var readings: [ReadingKey: Reading] = [:]
        /// Every block read so far, for the context of the next one.
        var blocks: [MangaReadBlock] = []
        var didScanEnclosed = false
    }

    private struct ReadingKey: Hashable {
        let rect: MangaPixelRect
        let isInverted: Bool
    }

    private struct Reading {
        let text: String
        let language: MangaTextLanguage
    }

    /// What the page is read with before there is any text: furigana,
    /// vertical columns and the recognizer's locale. The book's language;
    /// Japanese when it has no tag.
    private let language: MangaTextLanguage
    /// The book's language tag, nil when it has none. Then every reading is
    /// tidied, judged and translated in the language it points to.
    private let bookLanguage: String?
    private let recognizer: any MangaTextRecognizer
    private var pages: [Int: PageState] = [:]
    private var recency: [Int] = []

    init(bookLanguage: String?, recognizer: any MangaTextRecognizer = MangaRecognizers.preferred()) {
        let tag = bookLanguage.flatMap { $0.isEmpty ? nil : $0 }
        self.bookLanguage = tag
        language = MangaTextLanguage(bookLanguage: tag)
        self.recognizer = recognizer
    }

    /// The language a transcript is tidied and judged in.
    private func readingLanguage(for transcript: String) -> MangaTextLanguage {
        MangaTextLanguage.resolved(bookLanguage: bookLanguage, recognized: transcript)
    }

    /// Labels a page once; later calls for the same page are free.
    func prepare(page: Int, image: CGImage) {
        if pages[page] != nil {
            touch(page)
            return
        }
        guard let gray = Self.grayImage(from: image, maximumSide: Self.maximumAnalysisSide) else { return }
        pages[page] = PageState(analysis: MangaPageAnalysis(image: gray))
        touch(page)
        while recency.count > Self.cachedPageCount, let oldest = recency.first {
            recency.removeFirst()
            pages[oldest] = nil
        }
    }

    func isPrepared(page: Int) -> Bool {
        pages[page] != nil
    }

    private func touch(_ page: Int) {
        recency.removeAll { $0 == page }
        recency.append(page)
    }

    /// Reads what is under a tap at a unit point of the page.
    func read(page: Int, at point: CGPoint) async -> MangaReadOutcome {
        guard let state = pages[page] else { return .nothing }
        let analysis = state.analysis
        let x = Int(point.x * CGFloat(analysis.width))
        let y = Int(point.y * CGFloat(analysis.height))
        let dark = MangaTextLocator.isDark(analysis.image, x: x, y: y)
        let target = dark ? invertedAnalysis(page: page) ?? analysis : analysis
        let outcome = MangaTextLocator.locate(
            in: target,
            x: x,
            y: y,
            isInverted: dark,
            detectsFurigana: language.detectsFurigana,
            allowsVertical: language.supportsVerticalText
        )
        switch outcome {
        case let .text(location):
            return await read(location, in: target, page: page, tap: (x, y))
        case .nothing:
            // White lettering on black may not separate into blobs at all:
            // the square around the finger is still worth one reading.
            guard dark,
                  let window = MangaTextCrops.window(
                      analysis.image, x: x, y: y,
                      half: max(analysis.scaled(MangaTextRules.windowCropHalf), 24)
                  ),
                  let image = Self.cgImage(from: window)
            else { return .nothing }
            let raw = await recognizer.transcript(of: image, language: language) ?? ""
            let readLanguage = readingLanguage(for: raw)
            let text = MangaTextPolicy.tidy(raw, language: readLanguage)
            guard plausible(text, freeText: true, language: readLanguage) else { return .nothing }
            let half = max(analysis.scaled(MangaTextRules.windowCropHalf), 24)
            let rect = MangaPixelRect(minX: x - half, minY: y - half, maxX: x + half, maxY: y + half)
                .clipped(width: analysis.width, height: analysis.height) ?? MangaPixelRect(x: x, y: y, width: 1, height: 1)
            let block = MangaReadBlock(
                text: text,
                source: .freeText,
                isSoundEffect: MangaTextPolicy.isSoundEffect(text, source: .freeText, language: readLanguage),
                bounds: unitRect(rect, analysis),
                textBounds: unitRect(rect, analysis),
                isVertical: readLanguage.supportsVerticalText,
                language: readLanguage
            )
            remember(block, page: page)
            return .found(block)
        }
    }

    /// Reads the ink inside a rectangle the reader dragged (unit coordinates).
    func read(page: Int, in rect: CGRect) async -> MangaReadOutcome {
        guard let state = pages[page] else { return .nothing }
        let analysis = state.analysis
        let pixelRect = MangaPixelRect(
            minX: Int(rect.minX * CGFloat(analysis.width)),
            minY: Int(rect.minY * CGFloat(analysis.height)),
            maxX: Int(rect.maxX * CGFloat(analysis.width)),
            maxY: Int(rect.maxY * CGFloat(analysis.height))
        )
        let dark = analysis.image.meanValue(in: pixelRect) < MangaTextRules.darkMean
        let target = dark ? invertedAnalysis(page: page) ?? analysis : analysis
        guard let location = MangaTextLocator.manualSelection(
            in: target,
            rect: pixelRect,
            isInverted: dark,
            detectsFurigana: language.detectsFurigana,
            allowsVertical: language.supportsVerticalText
        ) else {
            return .unreadable(bounds: unitRect(pixelRect, analysis), source: .manual)
        }
        return await read(location, in: target, page: page, tap: nil)
    }

    /// Reads every balloon and caption box of the page, so a tap on one is
    /// answered at once and its neighbours are known as context. Stops
    /// between boxes when the task is cancelled. Returns the boxes read.
    /// The balloons and caption boxes of a prepared page, found by geometry
    /// alone (nothing is read), in unit coordinates; nil until the page is
    /// prepared. An edge tap inside one is read; anywhere else there turns.
    func enclosedBounds(page: Int) -> [CGRect]? {
        guard let state = pages[page] else { return nil }
        let analysis = state.analysis
        return MangaTextLocator.enclosedRegions(
            in: analysis,
            detectsFurigana: language.detectsFurigana,
            allowsVertical: language.supportsVerticalText
        ).map { unitRect($0.bounds, analysis) }
    }

    func scanEnclosedText(page: Int) async -> [MangaReadBlock] {
        guard let state = pages[page] else { return [] }
        guard !state.didScanEnclosed else { return state.blocks }
        let analysis = state.analysis
        let locations = MangaTextLocator.enclosedRegions(
            in: analysis,
            detectsFurigana: language.detectsFurigana,
            allowsVertical: language.supportsVerticalText
        )
        for location in locations {
            if Task.isCancelled { return pages[page]?.blocks ?? [] }
            _ = await read(location, in: analysis, page: page, tap: nil)
        }
        if !Task.isCancelled {
            pages[page]?.didScanEnclosed = true
        }
        return pages[page]?.blocks ?? []
    }

    /// The blocks read so far on a page.
    func knownBlocks(page: Int) -> [MangaReadBlock] {
        pages[page]?.blocks ?? []
    }

    /// The block with its neighbours in reading order, as translation context.
    func context(page: Int, for block: MangaReadBlock, rightToLeft: Bool) -> String? {
        var blocks = pages[page]?.blocks.filter { !$0.isSoundEffect } ?? []
        if !blocks.contains(where: { $0.bounds == block.bounds }) {
            blocks.append(block)
        }
        guard blocks.count > 1, let analysis = pages[page]?.analysis else { return nil }
        let rects = blocks.map { pixelRect($0.bounds, analysis) }
        let order = MangaTextPolicy.readingOrder(rects, rightToLeft: rightToLeft)
        let texts = order.map { blocks[$0].text as String? }
        guard let position = order.firstIndex(where: { blocks[$0].bounds == block.bounds }) else { return nil }
        return MangaTextPolicy.context(around: position, texts: texts)
    }

    /// Replaces the reading of a block with the reader's correction.
    func correct(page: Int, block: MangaReadBlock, text: String) {
        guard var state = pages[page] else { return }
        if let index = state.blocks.firstIndex(where: { $0.bounds == block.bounds }) {
            state.blocks[index] = MangaReadBlock(
                text: text,
                source: block.source,
                isSoundEffect: block.isSoundEffect,
                bounds: block.bounds,
                textBounds: block.textBounds,
                isVertical: block.isVertical,
                language: block.language
            )
        }
        pages[page] = state
    }

    /// Forgets a block the reader said is not text.
    func forget(page: Int, bounds: CGRect) {
        pages[page]?.blocks.removeAll { $0.bounds == bounds }
    }

    // MARK: - Reading one located block

    private func read(
        _ location: MangaTextLocation,
        in analysis: MangaPageAnalysis,
        page: Int,
        tap: (x: Int, y: Int)?
    ) async -> MangaReadOutcome {
        let key = ReadingKey(rect: location.bounds, isInverted: location.isInverted)
        let unitBounds = unitRect(location.bounds, analysis)
        if let cached = pages[page]?.readings[key] {
            guard !cached.text.isEmpty else {
                return .unreadable(bounds: unitBounds, source: location.source)
            }
            return outcome(for: cached, location: location, analysis: analysis, page: page, remembers: false)
        }
        let freeText = location.source != .enclosed
        var found: Reading?
        for attempt in attempts(for: location, in: analysis, tap: tap) {
            if Task.isCancelled { return .nothing }
            guard let image = attempt() else { continue }
            // Recognised in the book's language (Japanese when untagged);
            // tidied and judged in the language the transcript points to.
            let raw = await recognizer.transcript(of: image, language: language) ?? ""
            let readLanguage = readingLanguage(for: raw)
            let text = MangaTextPolicy.tidy(raw, language: readLanguage)
            if plausible(text, freeText: freeText, language: readLanguage) {
                found = Reading(text: text, language: readLanguage)
                break
            }
        }
        guard !Task.isCancelled else { return .nothing }
        pages[page]?.readings[key] = found ?? Reading(text: "", language: language)
        guard let found else {
            return .unreadable(bounds: unitBounds, source: location.source)
        }
        return outcome(for: found, location: location, analysis: analysis, page: page, remembers: true)
    }

    private func outcome(
        for reading: Reading,
        location: MangaTextLocation,
        analysis: MangaPageAnalysis,
        page: Int,
        remembers: Bool
    ) -> MangaReadOutcome {
        let text = reading.text
        if location.source != .manual,
           MangaTextPolicy.isPageFurniture(
               text,
               bounds: location.textBounds,
               pageWidth: analysis.width,
               pageHeight: analysis.height
           )
        {
            return .pageFurniture
        }
        let isSoundEffect = MangaTextPolicy.isSoundEffect(text, source: location.source, language: reading.language)
        let block = MangaReadBlock(
            text: isSoundEffect ? MangaTextPolicy.repairedSoundEffect(text) : text,
            source: location.source,
            isSoundEffect: isSoundEffect,
            bounds: unitRect(location.bounds, analysis),
            textBounds: unitRect(location.textBounds, analysis),
            isVertical: location.layout.isVertical,
            language: reading.language
        )
        if remembers || !(pages[page]?.blocks.contains(where: { $0.bounds == block.bounds }) ?? false) {
            remember(block, page: page)
        }
        return .found(block)
    }

    private func remember(_ block: MangaReadBlock, page: Int) {
        guard var state = pages[page] else { return }
        state.blocks.removeAll { $0.bounds == block.bounds }
        state.blocks.append(block)
        pages[page] = state
    }

    /// The crops to try, in order, built lazily so a first success costs one.
    private func attempts(
        for location: MangaTextLocation,
        in analysis: MangaPageAnalysis,
        tap: (x: Int, y: Int)?
    ) -> [() -> CGImage?] {
        let layout = location.layout
        let factor = MangaTextCrops.readingFactor(glyphSize: layout.glyphSize)
        func prepared(_ make: @escaping () -> MangaGrayImage?) -> () -> CGImage? {
            { make().flatMap { Self.cgImage(from: $0, factor: factor) } }
        }
        let verticalCjk = language.supportsVerticalText && layout.isVertical
        var crops: [() -> CGImage?] = []
        if !recognizer.readsVerticalText && verticalCjk {
            crops.append(prepared { MangaTextCrops.restackedVertical(analysis, location: location) })
        }
        switch location.source {
        case .enclosed:
            crops.append(prepared { MangaTextCrops.enclosed(analysis, location: location) })
            if location.isInverted, let tap {
                let half = max(analysis.scaled(MangaTextRules.windowCropHalf), 24)
                crops.append {
                    MangaTextCrops.window(analysis.image, x: tap.x, y: tap.y, half: half)
                        .flatMap { Self.cgImage(from: $0) }
                }
            }
        case .freeText, .manual:
            let glyphs = location.glyphIDs
            let size = max(Int(layout.glyphSize), 8)
            let textBounds = location.textBounds
            crops.append(prepared { MangaTextCrops.glyphsOnly(analysis, ids: glyphs) })
            crops.append(prepared {
                MangaTextCrops.box(analysis.image, rect: textBounds, padding: max(Int(layout.glyphSize * 0.8), 24))
            })
            crops.append(prepared {
                MangaTextCrops.box(analysis.image, rect: textBounds.expanded(by: size), padding: 0)
            })
        }
        if recognizer.readsVerticalText && verticalCjk {
            crops.append(prepared { MangaTextCrops.restackedVertical(analysis, location: location) })
        }
        return crops
    }

    private func invertedAnalysis(page: Int) -> MangaPageAnalysis? {
        guard var state = pages[page] else { return nil }
        if let inverted = state.inverted { return inverted }
        let inverted = MangaPageAnalysis(image: state.analysis.image.inverted())
        state.inverted = inverted
        pages[page] = state
        return inverted
    }

    private func plausible(_ text: String, freeText: Bool, language: MangaTextLanguage) -> Bool {
        MangaTextPolicy.isPlausible(
            text,
            freeText: freeText,
            language: language,
            encodableInShiftJIS: { String($0).data(using: .shiftJIS, allowLossyConversion: false) != nil }
        )
    }

    private func unitRect(_ rect: MangaPixelRect, _ analysis: MangaPageAnalysis) -> CGRect {
        CGRect(
            x: CGFloat(rect.minX) / CGFloat(analysis.width),
            y: CGFloat(rect.minY) / CGFloat(analysis.height),
            width: CGFloat(rect.width) / CGFloat(analysis.width),
            height: CGFloat(rect.height) / CGFloat(analysis.height)
        )
    }

    private func pixelRect(_ rect: CGRect, _ analysis: MangaPageAnalysis) -> MangaPixelRect {
        MangaPixelRect(
            x: Int(rect.minX * CGFloat(analysis.width)),
            y: Int(rect.minY * CGFloat(analysis.height)),
            width: max(Int(rect.width * CGFloat(analysis.width)), 1),
            height: max(Int(rect.height * CGFloat(analysis.height)), 1)
        )
    }

    // MARK: - Pixels

    /// The page in grey, at most `maximumSide` on its long side.
    static func grayImage(from image: CGImage, maximumSide: Int) -> MangaGrayImage? {
        let longSide = max(image.width, image.height)
        let factor = longSide > maximumSide ? Double(maximumSide) / Double(longSide) : 1
        let width = max(Int((Double(image.width) * factor).rounded()), 1)
        let height = max(Int((Double(image.height) * factor).rounded()), 1)
        var pixels = [UInt8](repeating: 255, count: width * height)
        let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(
                data: buffer.baseAddress,
                width: width,
                height: height,
                bitsPerComponent: 8,
                bytesPerRow: width,
                space: CGColorSpaceCreateDeviceGray(),
                bitmapInfo: CGImageAlphaInfo.none.rawValue
            ) else { return false }
            context.setFillColor(gray: 1, alpha: 1)
            context.fill(CGRect(x: 0, y: 0, width: width, height: height))
            context.interpolationQuality = .high
            context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
            return true
        }
        return drawn ? MangaGrayImage(width: width, height: height, pixels: pixels) : nil
    }

    /// A grey crop as an image, resized by `factor`.
    static func cgImage(from gray: MangaGrayImage, factor: Double = 1) -> CGImage? {
        guard let provider = CGDataProvider(data: Data(gray.pixels) as CFData),
              let image = CGImage(
                  width: gray.width,
                  height: gray.height,
                  bitsPerComponent: 8,
                  bitsPerPixel: 8,
                  bytesPerRow: gray.width,
                  space: CGColorSpaceCreateDeviceGray(),
                  bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.none.rawValue),
                  provider: provider,
                  decode: nil,
                  shouldInterpolate: false,
                  intent: .defaultIntent
              )
        else { return nil }
        guard abs(factor - 1) > 0.01 else { return image }
        let width = max(Int((Double(gray.width) * factor).rounded()), 1)
        let height = max(Int((Double(gray.height) * factor).rounded()), 1)
        guard let context = CGContext(
            data: nil,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: 0,
            space: CGColorSpaceCreateDeviceGray(),
            bitmapInfo: CGImageAlphaInfo.none.rawValue
        ) else { return image }
        context.interpolationQuality = .high
        context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        return context.makeImage() ?? image
    }
}

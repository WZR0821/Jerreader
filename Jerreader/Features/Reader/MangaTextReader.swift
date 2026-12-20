import CoreGraphics
import Foundation
import ImageIO
import OSLog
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
    /// The block's lines (columns for vertical text) in reading order, in
    /// the same coordinates; empty when the geometry is unknown (a window
    /// read around the finger). What is highlighted (2.2.3).
    var lines: [MangaReadLine] = []
    /// Only part of the block was read: a manual box whose reading covers
    /// too few of the lines found in it. The card says so (2.2.3).
    var isPartial = false
    /// The inked readings (furigana) beside the lines, one box per blob, in
    /// the same coordinates: the selection's outline takes them in (2.5.0).
    var furigana: [CGRect] = []
    /// 2.9.0: a white balloon holding one short line
    /// (`MangaTextLocator.isShortBalloon`), where 整页翻译 believes a
    /// reading of one letter and marks (あ…, `MangaTextPolicy.isPlausiblePageText`).
    var isShortBalloon = false
    /// 2.9.0: how `language` was decided. `language` is the block's own:
    /// `.script` when it is the other CJK language than the book's (a
    /// balloon in a Japanese or untagged book that read again in Chinese is
    /// clearly Chinese is `.chinese`; kana in a Chinese book are
    /// `.japanese`; a reader's correction by its script), `.likelyChinese`
    /// when a tap's fallback (Vision) reading looked like Chinese forced
    /// into kanji and could not be settled (`language` stays the book's).
    var languageJudgement: MangaLanguageJudgement = .book

    /// 2.9.0: the language the block was judged to be in (`language`), for
    /// the card's 已是中文 and 整页翻译 leaving such blocks as they are.
    var resolvedLanguage: MangaTextLanguage { language }

    /// 2.9.0: what 整页翻译 believes of this reading
    /// (`MangaTextPolicy.isPlausiblePageText` in its own language, short
    /// balloons included).
    var isPlausiblePageText: Bool {
        MangaTextPolicy.isPlausiblePageText(text, languageTag: language.pageTextTag, shortBalloon: isShortBalloon)
    }

    /// What the page highlights: the text's own lines, or its glyph box.
    var highlightRects: [CGRect] {
        lines.isEmpty ? [textBounds] : lines.map(\.bounds)
    }

    /// Only placement uses the enclosing balloon. Recognition, corrections,
    /// and the saved reading location still belong to the reader's own crop.
    func comparisonBounds(enclosures: [CGRect]) -> CGRect {
        let ink = highlightBounds
        if source == .freeText { return ink }
        let selection = bounds.union(ink)
        guard source == .manual, !ink.isEmpty else { return selection }
        let enclosing = enclosures.lazy.filter { $0.contains(ink) }.min {
            $0.width * $0.height < $1.width * $1.height
        }
        guard let enclosing else { return selection }
        return selection.union(enclosing)
    }

    /// The union of `highlightRects` and the furigana the outline takes in.
    var highlightBounds: CGRect {
        let rects = highlightRects + furigana
        return rects.dropFirst().reduce(rects[0]) { $0.union($1) }
    }
}

/// One line of a read block (a column for vertical text), 0…1 of the page.
struct MangaReadLine: Equatable, Sendable {
    let bounds: CGRect
}

/// What a long press can select in a block (2.2.3 §7): its pieces in
/// reading order, words for English rows and lines (columns) otherwise, in
/// unit coordinates of the page, and the one under the finger. Selections
/// snap to whole pieces; there is no character-level selection.
struct MangaSelectionTarget: Equatable, Sendable {
    enum Granularity: Equatable, Sendable { case word, line }

    /// The block the pieces belong to, located but not read (text "").
    let block: MangaReadBlock
    let segments: [CGRect]
    let index: Int
    let granularity: Granularity
    /// The furigana beside each piece (2.5.0): every inked reading of the
    /// block goes to the piece nearest it. As many lists as `segments`.
    var segmentFurigana: [[CGRect]] = []

    /// The furigana of the pieces `range` covers.
    func furigana(of range: ClosedRange<Int>) -> [CGRect] {
        guard segmentFurigana.count == segments.count else { return [] }
        return range.flatMap { segmentFurigana[$0] }
    }

    /// The union of the pieces `range` covers.
    func bounds(of range: ClosedRange<Int>) -> CGRect {
        segments[range].dropFirst().reduce(segments[range.lowerBound]) { $0.union($1) }
    }

    /// The piece nearest a unit point, for a handle being dragged.
    func nearestSegment(to point: CGPoint) -> Int {
        var best = index
        var bestDistance = CGFloat.infinity
        for (offset, rect) in segments.enumerated() {
            let dx = max(0, max(rect.minX - point.x, point.x - rect.maxX))
            let dy = max(0, max(rect.minY - point.y, point.y - rect.maxY))
            let distance = dx * dx + dy * dy
            if distance < bestDistance {
                bestDistance = distance
                best = offset
            }
        }
        return best
    }
}

/// A balloon or caption box as 整页翻译 (2.5.0) reads it: its reading, and
/// where it was found, which the text is wiped by.
struct MangaPageScanItem: Sendable {
    /// The reading tidied, as the card would show it (sound effects
    /// repaired); text "" when no crop gave a believable reading.
    let block: MangaReadBlock
    /// Where geometry found it, in `analysis`.
    let location: MangaTextLocation
    let analysis: MangaPageAnalysis
    /// Found on the inverted page: light lettering in a black box.
    let isInverted: Bool
    /// A page number or a watermark.
    let isPageFurniture: Bool
}

/// A page read for 整页翻译 (2.5.0): its white balloons and caption boxes in
/// label order, then its black caption boxes.
struct MangaPageScan: Sendable {
    /// The page as analysed, which its fingerprint is made from.
    let analysis: MangaPageAnalysis
    let items: [MangaPageScanItem]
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
/// `ImageAnalyzer`; falling back to Vision happens at the reader level with
/// horizontal restacked crops instead of passing raw vertical crops to Vision.
final class LiveTextMangaRecognizer: MangaTextRecognizer, @unchecked Sendable {
    let readsVerticalText = true
    private let analyzer = ImageAnalyzer()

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
        return nil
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
    /// Pages are analysed at most this large on their long side (but a very
    /// tall page keeps its width, `MangaTextRules.analysisSize`).
    static let maximumAnalysisSide = 2_200
    /// The size a page of `width`×`height` is analysed at (2.6.0,
    /// `MangaTextRules.analysisSize`).
    static func analysisSize(width: Int, height: Int) -> (width: Int, height: Int) {
        MangaTextRules.analysisSize(width: width, height: height, maximumSide: maximumAnalysisSide)
    }
    private static let cachedPageCount = 3

    private struct PageState {
        let analysis: MangaPageAnalysis
        var inverted: MangaPageAnalysis?
        /// Readings by block (pixel rect and whether inverted); text "" when unreadable.
        var readings: [ReadingKey: Reading] = [:]
        /// Every block read so far, for the context of the next one.
        var blocks: [MangaReadBlock] = []
        var didScanEnclosed = false
        /// 2.6.0: every block of text on the page by geometry
        /// (`MangaTextLocator.pageTextBlocks`), found once; taps, the
        /// prescan and 整页翻译 all use it.
        var locations: [MangaTextLocation]?
        /// The page blocks that are margin furniture (`marginFurniture`):
        /// not read by the scans, not a known block, a tap on one does nothing.
        var marginLocations: [MangaTextLocation] = []
    }

    private struct ReadingKey: Hashable {
        let rect: MangaPixelRect
        let isInverted: Bool
    }

    private struct Reading {
        let text: String
        let language: MangaTextLanguage
        /// `MangaTextPolicy.completeness` of the reading against its block.
        var completeness: Double = 1
        var isPartial = false
        /// 2.9.0: how `language` was decided.
        var judgement: MangaLanguageJudgement = .book
    }

    /// What the page is read with before there is any text: furigana,
    /// vertical columns and the recognizer's locale. The book's language;
    /// Japanese when it has no tag.
    private let language: MangaTextLanguage
    /// The book's language tag, nil when it has none. Then every reading is
    /// tidied, judged and translated in the language it points to.
    private let bookLanguage: String?
    /// Whether a block may be judged another CJK language than the book's
    /// (2.9.0: a Chinese balloon in a Japanese book, kana in a Chinese one).
    /// Off for a reader made for a language the reader chose on the card:
    /// every block is then read in that language, as chosen.
    private let judgesEachBlock: Bool
    private let recognizer: any MangaTextRecognizer
    private var pages: [Int: PageState] = [:]
    private var recency: [Int] = []
    /// Page analyses under way, so a tap and the page scan preparing the
    /// same page share one (2.2.3 §4).
    private var preparing: [Int: Task<MangaPageAnalysis?, Never>] = [:]
    /// What a tap read on a page before the page itself was analysed (the
    /// window around the finger, `quickRead`), kept in page coordinates and
    /// handed to the page once it is.
    private var early: [Int: (readings: [ReadingKey: Reading], blocks: [MangaReadBlock])] = [:]
    nonisolated static let log = Logger(subsystem: "com.jerreader.app", category: "ComicRead")

    init(
        bookLanguage: String?,
        judgesEachBlock: Bool = true,
        recognizer: any MangaTextRecognizer = MangaRecognizers.preferred()
    ) {
        let tag = bookLanguage.flatMap { $0.isEmpty ? nil : $0 }
        self.bookLanguage = tag
        language = MangaTextLanguage(bookLanguage: tag)
        self.judgesEachBlock = judgesEachBlock
        self.recognizer = recognizer
    }

    /// The language a recogniser's transcript is tidied and judged in: the
    /// book's (or for an untagged book the one the reading points to),
    /// except that 2.9.0 kana in a Chinese book are judged Japanese
    /// (`kanaInChineseBook`). Chinese in a Japanese or untagged book is not
    /// taken from a transcript alone (Live Text's Japanese model reads 単
    /// as 单, and a face as 台吧): only from a reading again in Chinese that
    /// is clearly Chinese (`read`, `MangaTextPolicy.isClearlyChinese`).
    private func readingLanguage(for transcript: String) -> MangaTextLanguage {
        kanaInChineseBook(transcript) ?? MangaTextLanguage.resolved(bookLanguage: bookLanguage, recognized: transcript)
    }

    /// How `readingLanguage(for:)` decided (2.9.0).
    private func judgement(for transcript: String) -> MangaLanguageJudgement {
        kanaInChineseBook(transcript) == nil ? .book : .script
    }

    /// Japanese for a transcript of a Chinese book whose kana lead
    /// (`MangaTextPolicy.scriptLanguage`, 2.9.0); nil otherwise.
    private func kanaInChineseBook(_ transcript: String) -> MangaTextLanguage? {
        guard judgesEachBlock, language == .chinese,
              MangaTextPolicy.scriptLanguage(of: transcript) == .japanese
        else { return nil }
        return .japanese
    }

    /// The other CJK language text the reader typed points to (2.9.0,
    /// `MangaTextPolicy.scriptLanguage`): Chinese in a Japanese or untagged
    /// book (no kana, a simplified-only character), Japanese in a Chinese
    /// one; nil when it is the book's own or the book is English. A
    /// correction is what the reader means, so its script settles it.
    private func typedScript(_ text: String) -> MangaTextLanguage? {
        guard language != .english, let script = MangaTextPolicy.scriptLanguage(of: text),
              script != language, script != .english
        else { return nil }
        return script
    }

    /// Labels a page once; later calls for the same page are free, and a
    /// call while it is being labelled waits for that one (2.2.3: the work
    /// runs off the actor, so a tap is not held up behind it).
    func prepare(page: Int, image: CGImage) async {
        if pages[page] != nil {
            touch(page)
            return
        }
        if let running = preparing[page] {
            _ = await running.value
            return
        }
        let started = Date()
        let task = Task.detached(priority: .userInitiated) { () -> MangaPageAnalysis? in
            guard let gray = Self.analysisGray(from: image) else { return nil }
            return MangaPageAnalysis(image: gray)
        }
        preparing[page] = task
        let analysis = await task.value
        preparing[page] = nil
        guard let analysis, pages[page] == nil else { return }
        var state = PageState(analysis: analysis)
        if let held = early.removeValue(forKey: page) {
            state.readings.merge(held.readings) { current, _ in current }
            state.blocks.append(contentsOf: held.blocks)
        }
        pages[page] = state
        Self.log.debug("page \(page) analysed in \(Int(Date().timeIntervalSince(started) * 1_000)) ms, \(analysis.image.width)x\(analysis.image.height)")
        touch(page)
        while recency.count > Self.cachedPageCount, let oldest = recency.first {
            recency.removeFirst()
            pages[oldest] = nil
            early[oldest] = nil
        }
    }

    func isPrepared(page: Int) -> Bool {
        pages[page] != nil
    }

    private func touch(_ page: Int) {
        recency.removeAll { $0 == page }
        recency.append(page)
    }

    /// A block located by geometry, ready to read: the analysis it was found
    /// in, the tap in that analysis, and where that analysis sits on the page.
    private struct LocatedTarget {
        let location: MangaTextLocation
        let analysis: MangaPageAnalysis
        let tap: (x: Int, y: Int)?
        let offset: (x: Int, y: Int)
    }

    private enum TapTarget {
        case located(LocatedTarget)
        /// Dark surroundings with no blobs: the square around the finger.
        case darkWindow
        /// A margin block (2.6.0): a note or a page number, not read.
        case furniture
        case nothing
    }

    /// Where the text under a tap is, by geometry alone.
    private func tapTarget(page: Int, x: Int, y: Int) -> TapTarget {
        guard let analysis = pages[page]?.analysis else { return .nothing }
        let dark = MangaTextLocator.isDark(analysis.image, x: x, y: y)
        // 2.6.0: a tap on a block the page's detection found reads that block.
        if !dark, let location = pageBlock(page: page, x: x, y: y) {
            return .located(LocatedTarget(location: location, analysis: analysis, tap: (x, y), offset: (0, 0)))
        }
        if !dark, isOnMarginBlock(page: page, x: x, y: y) { return .furniture }
        let target = dark ? invertedAnalysis(page: page) ?? analysis : analysis
        let outcome = MangaTextLocator.locate(
            in: target,
            x: x,
            y: y,
            isInverted: dark,
            detectsFurigana: language.detectsFurigana,
            allowsVertical: language.supportsVerticalText
        )
        if case let .text(location) = outcome {
            return .located(LocatedTarget(location: location, analysis: target, tap: (x, y), offset: (0, 0)))
        }
        // Coloured/shaded caption boxes (e.g. orange narration boxes in colour comics)
        // sit below page white but hold dark lettering; locally stretch and retry once.
        if !dark,
           let local = MangaTextLocator.coloredBoxAnalysis(
               analysis.image, x: x, y: y, whiteThreshold: analysis.whiteThreshold
           ),
           case let .text(localLocation) = MangaTextLocator.locate(
               in: local.analysis,
               x: local.tapX,
               y: local.tapY,
               isInverted: false,
               detectsFurigana: language.detectsFurigana,
               allowsVertical: language.supportsVerticalText
           )
        {
            return .located(LocatedTarget(
                location: localLocation,
                analysis: local.analysis,
                tap: (local.tapX, local.tapY),
                offset: (local.offsetX, local.offsetY)
            ))
        }
        return dark ? .darkWindow : .nothing
    }

    /// Every block of text on a prepared page by geometry (2.6.0), found once.
    private func pageLocations(page: Int) -> [MangaTextLocation] {
        guard let state = pages[page] else { return [] }
        if let known = state.locations { return known }
        let started = Date()
        let all = MangaTextLocator.pageTextBlocks(
            in: state.analysis,
            detectsFurigana: language.detectsFurigana,
            allowsVertical: language.supportsVerticalText
        )
        let margin = MangaTextLocator.marginFurniture(state.analysis, blocks: all)
        let found = all.indices.filter { !margin[$0] }.map { all[$0] }
        pages[page]?.locations = found
        pages[page]?.marginLocations = all.indices.filter { margin[$0] }.map { all[$0] }
        Self.log.debug("page \(page) text blocks: \(found.count) (+\(all.count - found.count) in the margin) in \(Int(Date().timeIntervalSince(started) * 1_000)) ms")
        return found
    }

    /// Whether a tap at (x, y) is on a margin block of the page (2.6.0).
    private func isOnMarginBlock(page: Int, x: Int, y: Int) -> Bool {
        _ = pageLocations(page: page)
        return pages[page]?.marginLocations.contains { location in
            location.bounds.expanded(by: max(3, Int((0.5 * location.layout.glyphSize).rounded()))).contains(x: x, y: y)
        } ?? false
    }

    /// The page block a tap at (x, y) is on (2.6.0): one whose box, grown by
    /// half a glyph, holds the tap; of several, the one whose text is
    /// nearest, then the smaller.
    private func pageBlock(page: Int, x: Int, y: Int) -> MangaTextLocation? {
        var best: MangaTextLocation?
        var bestKey = (Int.max, Int.max)
        for location in pageLocations(page: page) {
            let grow = max(3, Int((0.5 * location.layout.glyphSize).rounded()))
            guard location.bounds.expanded(by: grow).contains(x: x, y: y) else { continue }
            let text = location.textBounds
            let distance = max(0, max(text.minX - x, x - text.maxX)) + max(0, max(text.minY - y, y - text.maxY))
            let key = (distance, location.bounds.area)
            if key < bestKey {
                bestKey = key
                best = location
            }
        }
        return best
    }

    /// The block under a tap as geometry finds it, nothing read (its text
    /// is empty): shown while the recognizer runs. Nil when nothing there
    /// looks like text, or the page is not prepared.
    func locatedBlock(page: Int, at point: CGPoint) -> MangaReadBlock? {
        guard let analysis = pages[page]?.analysis else { return nil }
        let x = Int(point.x * CGFloat(analysis.width))
        let y = Int(point.y * CGFloat(analysis.height))
        guard case let .located(target) = tapTarget(page: page, x: x, y: y) else { return nil }
        return block(text: "", isSoundEffect: false, language: language, target: target)
    }

    /// The ink inside a dragged rectangle as geometry finds it, nothing read.
    func locatedBlock(page: Int, in rect: CGRect) -> MangaReadBlock? {
        guard let target = manualTarget(page: page, in: rect) else { return nil }
        return block(text: "", isSoundEffect: false, language: language, target: target)
    }

    /// Reads what is under a tap at a unit point of the page.
    func read(page: Int, at point: CGPoint) async -> MangaReadOutcome {
        guard let state = pages[page] else { return .nothing }
        let analysis = state.analysis
        let x = Int(point.x * CGFloat(analysis.width))
        let y = Int(point.y * CGFloat(analysis.height))
        switch tapTarget(page: page, x: x, y: y) {
        case let .located(target):
            return await read(target.location, in: target.analysis, page: page, tap: target.tap, offset: target.offset)
        case .nothing:
            return .nothing
        case .furniture:
            return .pageFurniture
        case .darkWindow:
            // White lettering on black may not separate into blobs at all:
            // the square around the finger is still worth one reading.
            guard let window = MangaTextCrops.window(
                      analysis.image, x: x, y: y,
                      half: max(analysis.scaled(MangaTextRules.windowCropHalf), 24)
                  ),
                  let image = Self.cgImage(from: window)
            else { return .nothing }
            let raw = await recognizer.transcript(of: image, language: language) ?? ""
            let readLanguage = readingLanguage(for: raw)
            // The block is shown as vertical for CJK, so read as vertical.
            let text = Self.cleaned(raw, language: readLanguage, vertical: true, shapes: [])
            Self.log.debug("page \(page) dark window: raw «\(raw, privacy: .public)» → «\(text, privacy: .public)»")
            guard plausible(text, freeText: true, language: readLanguage) else { return .nothing }
            let half = max(analysis.scaled(MangaTextRules.windowCropHalf), 24)
            let rect = MangaPixelRect(minX: x - half, minY: y - half, maxX: x + half, maxY: y + half)
                .clipped(width: analysis.width, height: analysis.height) ?? MangaPixelRect(x: x, y: y, width: 1, height: 1)
            var block = MangaReadBlock(
                text: text,
                source: .freeText,
                isSoundEffect: MangaTextPolicy.isSoundEffect(text, source: .freeText, language: readLanguage),
                bounds: unitRect(rect, analysis),
                textBounds: unitRect(rect, analysis),
                isVertical: readLanguage.supportsVerticalText,
                language: readLanguage
            )
            block.languageJudgement = judgement(for: raw)
            remember(block, page: page)
            return .found(block)
        }
    }

    private func manualPixelRect(_ rect: CGRect, _ analysis: MangaPageAnalysis) -> MangaPixelRect {
        MangaPixelRect(
            minX: Int(rect.minX * CGFloat(analysis.width)),
            minY: Int(rect.minY * CGFloat(analysis.height)),
            maxX: min(analysis.width - 1, Int(ceil(rect.maxX * CGFloat(analysis.width))) - 1),
            maxY: min(analysis.height - 1, Int(ceil(rect.maxY * CGFloat(analysis.height))) - 1)
        )
    }

    /// The ink inside a dragged rectangle, located.
    private func manualTarget(page: Int, in rect: CGRect) -> LocatedTarget? {
        guard let analysis = pages[page]?.analysis else { return nil }
        let pixelRect = manualPixelRect(rect, analysis)
        let dark = analysis.image.meanValue(in: pixelRect) < MangaTextRules.darkMean
        // A box over a coloured caption: stretched locally first (2.2.3).
        if !dark {
            guard let manual = MangaTextLocator.manualTarget(
                in: analysis,
                rect: pixelRect,
                detectsFurigana: language.detectsFurigana,
                allowsVertical: language.supportsVerticalText
            ) else { return nil }
            return LocatedTarget(
                location: manual.location, analysis: manual.analysis, tap: nil,
                offset: (manual.offsetX, manual.offsetY)
            )
        }
        let target = dark ? invertedAnalysis(page: page) ?? analysis : analysis
        guard let location = MangaTextLocator.manualSelection(
            in: target,
            rect: pixelRect,
            isInverted: dark,
            detectsFurigana: language.detectsFurigana,
            allowsVertical: language.supportsVerticalText
        ) else { return nil }
        return LocatedTarget(location: location, analysis: target, tap: nil, offset: (0, 0))
    }

    /// Reads the ink inside a rectangle the reader dragged (unit coordinates).
    func read(page: Int, in rect: CGRect, original: CGImage? = nil) async -> MangaReadOutcome {
        let box = rect.standardized.intersection(CGRect(x: 0, y: 0, width: 1, height: 1))
        guard !box.isEmpty, !box.isNull, let state = pages[page] else { return .nothing }
        if let target = manualTarget(page: page, in: box) {
            let pixels = offsetRect(target.location.textBounds, by: target.offset)
            let selectedPixels = manualPixelRect(box, state.analysis)
            if pixels.minX >= selectedPixels.minX, pixels.maxX <= selectedPixels.maxX,
               pixels.minY >= selectedPixels.minY, pixels.maxY <= selectedPixels.maxY {
                let result = await read(target.location, in: target.analysis, page: page, tap: nil, offset: target.offset)
                guard !Task.isCancelled else { return .nothing }
                if case .found(let block) = result {
                    var selected = MangaReadBlock(text: block.text, source: .manual, isSoundEffect: block.isSoundEffect,
                        bounds: box, textBounds: box.intersection(block.textBounds), isVertical: block.isVertical,
                        language: block.language, lines: block.lines.filter { box.contains($0.bounds) })
                    selected.furigana = block.furigana.filter { box.contains($0) }
                    selected.isPartial = block.isPartial
                    selected.languageJudgement = block.languageJudgement
                    return .found(selected)
                }
            }
        }
        // An explicit box can contain a single character or a caption that has
        // no balloon. Use only its pixels, never the neighbouring page text.
        let missed = MangaReadOutcome.unreadable(bounds: box, source: .manual)
        guard !Task.isCancelled else { return .nothing }
        let gray: MangaGrayImage
        if let original {
            let crop = box.applying(CGAffineTransform(scaleX: CGFloat(original.width), y: CGFloat(original.height))).integral
            guard let tile = original.cropping(to: crop),
                  let input = Self.grayImage(from: tile, maximumSide: 1600) else { return missed }
            gray = input
        } else {
            let source = state.analysis.image
            let pixels = manualPixelRect(box, state.analysis)
            guard pixels.width > 0, pixels.height > 0 else { return missed }
            var values: [UInt8] = []
            for y in pixels.minY...pixels.maxY {
                let i = y * source.width + pixels.minX
                values.append(contentsOf: source.pixels[i..<(i + pixels.width)])
            }
            gray = MangaGrayImage(width: pixels.width, height: pixels.height, pixels: values)
        }
        let full = MangaPixelRect(x: 0, y: 0, width: gray.width, height: gray.height)
        let light = gray.meanValue(in: full) < MangaTextRules.darkMean ? gray.inverted() : gray
        let vertical = language.supportsVerticalText && gray.height > gray.width
        let longest = Double(max(gray.width, gray.height))
        for attempt in 0...1 {
            guard !Task.isCancelled else { return .nothing }
            let factor = min(2000 / longest, attempt == 0 ? max(1, min(4, 640 / longest)) : 2.5)
            let tile = attempt == 0 ? light : light.inverted()
            guard let image = Self.cgImage(from: tile, factor: factor) else { continue }
            let raw = await recognizer.transcript(of: image, language: language) ?? ""
            guard !Task.isCancelled else { return .nothing }
            let resolved = readingLanguage(for: raw)
            let text = Self.cleaned(raw, language: resolved, vertical: vertical, shapes: [])
            guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }
            var block = MangaReadBlock(text: text, source: .manual, isSoundEffect: false, bounds: box,
                textBounds: box, isVertical: vertical, language: resolved)
            block.languageJudgement = judgement(for: raw)
            block.isPartial = !plausible(text, freeText: true, language: resolved)
            return .found(block)
        }
        return missed
    }

    // MARK: - A tap before the page is analysed (2.2.3 §4)

    /// The window around the finger, as shares of the page's width and
    /// height on each side.
    static let quickWindowHalfWidth = 0.24
    static let quickWindowHalfHeight = 0.17

    private struct QuickWindow: Sendable {
        let location: MangaTextLocation
        let analysis: MangaPageAnalysis
        let tap: (x: Int, y: Int)
        let offset: (x: Int, y: Int)
    }

    /// A tap on a page not analysed yet: the area around the finger is
    /// analysed alone, and a balloon found whole inside it is read at once,
    /// in page coordinates, its reading kept for the page. Nil when that is
    /// not conclusive (dark there, no balloon, or one the window cuts): the
    /// caller then analyses the whole page and reads as usual. `onLocated`
    /// gets the balloon as geometry found it, nothing read, before the
    /// recognizer runs, as `locatedBlock` does on an analysed page, so the
    /// caller can show where it is reading.
    func quickRead(
        page: Int,
        image: CGImage,
        at point: CGPoint,
        onLocated: (@Sendable (MangaReadBlock) async -> Void)? = nil
    ) async -> MangaReadOutcome? {
        guard pages[page] == nil else { return nil }
        let language = language
        let started = Date()
        let window = await Task.detached(priority: .userInitiated) { () -> QuickWindow? in
            Self.quickWindow(image: image, point: point, language: language)
        }.value
        Self.log.debug("page \(page) quick window \(window == nil ? "inconclusive" : "found a balloon", privacy: .public) in \(Int(Date().timeIntervalSince(started) * 1_000)) ms")
        guard let window, !Task.isCancelled, pages[page] == nil else { return nil }
        if let onLocated {
            let target = LocatedTarget(location: window.location, analysis: window.analysis, tap: window.tap, offset: window.offset)
            await onLocated(block(text: "", isSoundEffect: false, language: language, target: target))
            guard !Task.isCancelled, pages[page] == nil else { return nil }
        }
        return await read(window.location, in: window.analysis, page: page, tap: window.tap, offset: window.offset)
    }

    private nonisolated static func quickWindow(
        image: CGImage,
        point: CGPoint,
        language: MangaTextLanguage
    ) -> QuickWindow? {
        guard let gray = analysisGray(from: image) else { return nil }
        let x = Int(point.x * CGFloat(gray.width))
        let y = Int(point.y * CGFloat(gray.height))
        guard x >= 0, y >= 0, x < gray.width, y < gray.height,
              !MangaTextLocator.isDark(gray, x: x, y: y)
        else { return nil }
        let halfWidth = max(Int(Double(gray.width) * quickWindowHalfWidth), 60)
        let halfHeight = max(Int(Double(gray.height) * quickWindowHalfHeight), 60)
        let x0 = max(x - halfWidth, 0)
        let y0 = max(y - halfHeight, 0)
        let x1 = min(x + halfWidth, gray.width - 1)
        let y1 = min(y + halfHeight, gray.height - 1)
        let width = x1 - x0 + 1
        let height = y1 - y0 + 1
        // A window about as large as the page saves nothing.
        guard width * height * 2 < gray.width * gray.height else { return nil }
        var pixels = [UInt8](repeating: 255, count: width * height)
        for row in 0 ..< height {
            let source = (y0 + row) * gray.width + x0
            for column in 0 ..< width {
                pixels[row * width + column] = gray.pixels[source + column]
            }
        }
        let analysis = MangaPageAnalysis(
            image: MangaGrayImage(width: width, height: height, pixels: pixels),
            pageWidth: gray.width,
            pageHeight: gray.height
        )
        guard case let .text(location) = MangaTextLocator.locate(
            in: analysis,
            x: x - x0,
            y: y - y0,
            isInverted: false,
            detectsFurigana: language.detectsFurigana,
            allowsVertical: language.supportsVerticalText
        ), location.source == .enclosed else { return nil }
        // Whole inside the window, unless the window's edge is the page's.
        let bounds = location.bounds
        let margin = 2
        if bounds.minX <= margin && x0 > 0 { return nil }
        if bounds.minY <= margin && y0 > 0 { return nil }
        if bounds.maxX >= width - 1 - margin && x1 < gray.width - 1 { return nil }
        if bounds.maxY >= height - 1 - margin && y1 < gray.height - 1 { return nil }
        return QuickWindow(location: location, analysis: analysis, tap: (x - x0, y - y0), offset: (x0, y0))
    }

    // MARK: - Selecting words or lines (2.2.3 §7)

    /// What a long press at a unit point can select; nil when no located
    /// text is within a glyph of it (the press then drags a free box).
    func selectionTarget(page: Int, at point: CGPoint) -> MangaSelectionTarget? {
        guard let analysis = pages[page]?.analysis else { return nil }
        let x = Int(point.x * CGFloat(analysis.width))
        let y = Int(point.y * CGFloat(analysis.height))
        guard case let .located(target) = tapTarget(page: page, x: x, y: y),
              let tap = target.tap
        else { return nil }
        let pieces = selectionPieces(target)
        guard let index = MangaTextLocator.segmentIndex(
            pieces.segments,
            x: tap.x,
            y: tap.y,
            reach: max(target.location.layout.glyphSize, 8)
        ) else { return nil }
        return MangaSelectionTarget(
            block: block(text: "", isSoundEffect: false, language: language, target: target),
            segments: pieces.segments.map { unitRect(offsetRect($0.rect, by: target.offset), target.analysis) },
            index: index,
            granularity: pieces.latin ? .word : .line,
            segmentFurigana: furiganaBySegment(target, segments: pieces.segments)
        )
    }

    private func selectionPieces(_ target: LocatedTarget) -> (segments: [MangaTextLine], latin: Bool) {
        let latin = language == .english && !target.location.layout.isVertical
        return (MangaTextLocator.selectionSegments(target.analysis, location: target.location, latin: latin), latin)
    }

    /// Each furigana blob of a located block given to the piece nearest its
    /// centre, in unit coordinates of the page (2.5.0).
    private func furiganaBySegment(_ target: LocatedTarget, segments: [MangaTextLine]) -> [[CGRect]] {
        var result = [[CGRect]](repeating: [], count: segments.count)
        guard !segments.isEmpty else { return result }
        for id in target.location.layout.furiganaIDs.sorted() {
            let blob = target.analysis.inkBlobs[Int(id)]
            var best = 0
            var bestDistance = Double.infinity
            for (index, segment) in segments.enumerated() {
                let rect = segment.rect
                let dx = max(0, max(Double(rect.minX) - blob.centerX, blob.centerX - Double(rect.maxX)))
                let dy = max(0, max(Double(rect.minY) - blob.centerY, blob.centerY - Double(rect.maxY)))
                let distance = dx * dx + dy * dy
                if distance < bestDistance {
                    bestDistance = distance
                    best = index
                }
            }
            result[best].append(unitRect(offsetRect(blob.rect, by: target.offset), target.analysis))
        }
        return result
    }

    /// Reads the pieces `range` of the selection a long press found at
    /// `anchor`: only those pieces are cropped and read. The result is not
    /// kept as one of the page's blocks.
    func readSelection(page: Int, anchor: CGPoint, range: ClosedRange<Int>) async -> MangaReadOutcome {
        guard let pageAnalysis = pages[page]?.analysis else { return .nothing }
        let x = Int(anchor.x * CGFloat(pageAnalysis.width))
        let y = Int(anchor.y * CGFloat(pageAnalysis.height))
        guard case let .located(target) = tapTarget(page: page, x: x, y: y) else { return .nothing }
        let location = target.location
        let analysis = target.analysis
        let segments = selectionPieces(target).segments
        guard range.lowerBound >= 0, range.upperBound < segments.count else { return .nothing }
        let chosen = Array(segments[range])
        let chosenFurigana = furiganaBySegment(target, segments: segments)[range].flatMap { $0 }
        let ids = chosen.flatMap(\.glyphIDs).sorted()
        guard let union = analysis.bounds(of: ids) else { return .nothing }
        let pageRect = offsetRect(union, by: target.offset)
        let unitBounds = unitRect(pageRect, analysis)
        let key = ReadingKey(rect: pageRect, isInverted: location.isInverted)
        var reading = pages[page]?.readings[key]
        if reading == nil {
            let layout = location.layout
            let factor = MangaTextCrops.readingFactor(glyphSize: layout.glyphSize)
            let verticalCjk = language.supportsVerticalText && layout.isVertical
            let restacked = MangaTextLocation(
                source: .manual,
                bounds: union,
                textBounds: union,
                layout: MangaGlyphLayout(
                    glyphSize: layout.glyphSize,
                    isVertical: layout.isVertical,
                    lineCenters: chosen.map { Double($0.rect.minX + $0.rect.maxX) / 2 },
                    furiganaIDs: []
                ),
                inkIDs: ids,
                region: nil,
                isInverted: location.isInverted
            )
            func glyphs() -> CGImage? {
                MangaTextCrops.glyphsOnly(analysis, ids: ids).flatMap { Self.cgImage(from: $0, factor: factor) }
            }
            func stacked() -> CGImage? {
                MangaTextCrops.restackedVertical(analysis, location: restacked).flatMap { Self.cgImage(from: $0, factor: factor) }
            }
            var found = Reading(text: "", language: language, completeness: 0)
            let shapes = verticalCjk ? MangaTextCrops.verticalCells(analysis, location: restacked).map(\.shape) : []
            let tries: [(String, any MangaTextRecognizer, () -> CGImage?)] = verticalCjk && !recognizer.readsVerticalText
                ? [("restacked", recognizer, stacked), ("glyphs", recognizer, glyphs)]
                : verticalCjk
                    ? [("glyphs", recognizer, glyphs), ("vision restacked", VisionMangaRecognizer(), stacked)]
                    : [("glyphs", recognizer, glyphs)]
            for (number, (name, reader, crop)) in tries.enumerated() {
                if Task.isCancelled { return .nothing }
                guard let image = crop() else { continue }
                let raw = await reader.transcript(of: image, language: language) ?? ""
                let readLanguage = readingLanguage(for: raw)
                let text = Self.cleaned(raw, language: readLanguage, vertical: layout.isVertical, shapes: shapes)
                let isPlausible = plausible(text, freeText: true, language: readLanguage)
                Self.log.debug("page \(page) selection try \(number + 1) \(name, privacy: .public): raw «\(raw, privacy: .public)» → «\(text, privacy: .public)»\(isPlausible ? " used" : "", privacy: .public)")
                if isPlausible {
                    found = Reading(text: text, language: readLanguage, judgement: judgement(for: raw))
                    break
                }
            }
            guard !Task.isCancelled else { return .nothing }
            store(found, for: key, page: page)
            reading = found
        }
        guard let reading, !reading.text.isEmpty else {
            return .unreadable(bounds: unitBounds, source: .manual)
        }
        var selected = MangaReadBlock(
            text: reading.text,
            source: .manual,
            isSoundEffect: false,
            bounds: unitBounds,
            textBounds: unitBounds,
            isVertical: location.layout.isVertical,
            language: reading.language,
            lines: chosen.map { MangaReadLine(bounds: unitRect(offsetRect($0.rect, by: target.offset), analysis)) },
            furigana: chosenFurigana
        )
        selected.languageJudgement = reading.judgement
        return .found(selected)
    }

    /// The reading of the block a selection was made in, when the page has
    /// read it: the selection's context for translation.
    func knownText(page: Int, blockBounds: CGRect) -> String? {
        let target = ComicUnitRect(blockBounds)
        return pages[page]?.blocks.first { target.matches($0.bounds) }?.text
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
        return pageLocations(page: page).map { unitRect($0.bounds, analysis) }
    }

    func scanEnclosedText(
        page: Int,
        excluding isNotText: @Sendable (CGRect) -> Bool = { _ in false }
    ) async -> [MangaReadBlock] {
        guard let state = pages[page] else { return [] }
        guard !state.didScanEnclosed else { return state.blocks.filter { !isNotText($0.bounds) } }
        let analysis = state.analysis
        let locations = pageLocations(page: page)
        for location in locations {
            if Task.isCancelled { return pages[page]?.blocks.filter { !isNotText($0.bounds) } ?? [] }
            let unit = unitRect(location.bounds, analysis)
            if isNotText(unit) { continue }
            _ = await read(location, in: analysis, page: page, tap: nil)
        }
        if !Task.isCancelled {
            pages[page]?.didScanEnclosed = true
        }
        return pages[page]?.blocks.filter { !isNotText($0.bounds) } ?? []
    }

    /// The blocks read so far on a page.
    func knownBlocks(page: Int) -> [MangaReadBlock] {
        pages[page]?.blocks ?? []
    }

    // MARK: - 整页翻译 (2.5.0)

    /// The boxes 整页翻译 reads on a prepared page: the white balloons and
    /// caption boxes the page scan reads, then the black caption boxes found
    /// on the inverted page, leaving out those the reader said are not text.
    private func pageTranslationTargets(
        page: Int,
        excluding isNotText: (CGRect) -> Bool
    ) -> [(location: MangaTextLocation, analysis: MangaPageAnalysis)]? {
        guard let analysis = pages[page]?.analysis else { return nil }
        var targets: [(location: MangaTextLocation, analysis: MangaPageAnalysis)] = []
        for location in pageLocations(page: page) where !isNotText(unitRect(location.bounds, analysis)) {
            targets.append((location, analysis))
        }
        if let inverted = invertedAnalysis(page: page) {
            for location in MangaTextLocator.pageDarkBlocks(
                inInverted: inverted,
                detectsFurigana: language.detectsFurigana,
                allowsVertical: language.supportsVerticalText
            ) where !isNotText(unitRect(location.bounds, inverted)) {
                // Read as a tap on the dark box would be: its readings are
                // kept apart from a white box of the same rectangle.
                let dark = MangaTextLocation(
                    source: location.source,
                    bounds: location.bounds,
                    textBounds: location.textBounds,
                    layout: location.layout,
                    inkIDs: location.inkIDs,
                    region: location.region,
                    isInverted: true
                )
                targets.append((dark, inverted))
            }
        }
        return targets
    }

    /// Reads every box 整页翻译 translates on a prepared page, reusing what
    /// was read before, and reports (read, all) as it goes. Nil when the page
    /// is not prepared or the task is cancelled part way: what was read is
    /// kept, so the next call goes on from there.
    func scanForPageTranslation(
        page: Int,
        excluding isNotText: @Sendable (CGRect) -> Bool = { _ in false },
        onProgress: @Sendable (Int, Int) async -> Void = { _, _ in }
    ) async -> MangaPageScan? {
        guard let targets = pageTranslationTargets(page: page, excluding: isNotText) else { return nil }
        await onProgress(0, targets.count)
        for (done, target) in targets.enumerated() {
            if Task.isCancelled { return nil }
            _ = await read(target.location, in: target.analysis, page: page, tap: nil)
            await onProgress(done + 1, targets.count)
        }
        guard !Task.isCancelled, pages[page] != nil else { return nil }
        pages[page]?.didScanEnclosed = true
        return pageScan(page: page, targets: targets)
    }

    private func pageScan(
        page: Int,
        targets: [(location: MangaTextLocation, analysis: MangaPageAnalysis)]
    ) -> MangaPageScan? {
        guard let state = pages[page] else { return nil }
        var items: [MangaPageScanItem] = []
        for (location, analysis) in targets {
            let key = ReadingKey(rect: location.bounds, isInverted: location.isInverted)
            guard let reading = state.readings[key] else { return nil }
            let target = LocatedTarget(location: location, analysis: analysis, tap: nil, offset: (0, 0))
            var furniture = false
            var block: MangaReadBlock
            if reading.text.isEmpty {
                block = self.block(text: "", isSoundEffect: false, language: reading.language, target: target)
            } else {
                furniture = MangaTextPolicy.isPageFurniture(
                    reading.text,
                    bounds: location.textBounds,
                    pageWidth: analysis.pageWidth,
                    pageHeight: analysis.pageHeight
                ) || MangaTextPolicy.isChapterHeading(reading.text)
                let isSoundEffect = MangaTextPolicy.isSoundEffect(
                    reading.text, source: location.foundOnPage ? .enclosed : location.source, language: reading.language
                )
                block = self.block(
                    text: isSoundEffect ? MangaTextPolicy.repairedSoundEffect(reading.text) : reading.text,
                    isSoundEffect: isSoundEffect,
                    language: reading.language,
                    target: target
                )
                block.isPartial = reading.isPartial
                // 2.9.0: and how its language was decided.
                block.languageJudgement = reading.judgement
            }
            items.append(MangaPageScanItem(
                block: block,
                location: location,
                analysis: analysis,
                isInverted: location.isInverted,
                isPageFurniture: furniture
            ))
        }
        return MangaPageScan(analysis: state.analysis, items: items)
    }

    /// The block with its neighbours in reading order, as translation context.
    func context(
        page: Int,
        for block: MangaReadBlock,
        rightToLeft: Bool,
        excluding isNotText: @Sendable (CGRect) -> Bool = { _ in false }
    ) -> String? {
        var blocks = pages[page]?.blocks.filter { !$0.isSoundEffect && !isNotText($0.bounds) } ?? []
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
        let target = ComicUnitRect(block.bounds)
        let typed = typedScript(text)
        let correctedLanguage = typed ?? MangaTextLanguage.resolved(bookLanguage: bookLanguage, recognized: text)
        if let index = state.blocks.firstIndex(where: { target.matches($0.bounds) }) {
            var corrected = MangaReadBlock(
                text: text,
                source: block.source,
                isSoundEffect: false,
                bounds: state.blocks[index].bounds,
                textBounds: state.blocks[index].textBounds,
                isVertical: state.blocks[index].isVertical,
                language: correctedLanguage,
                lines: state.blocks[index].lines,
                furigana: state.blocks[index].furigana
            )
            corrected.isShortBalloon = state.blocks[index].isShortBalloon
            corrected.languageJudgement = typed == nil ? .book : .script
            state.blocks[index] = corrected
        }
        pages[page] = state
    }

    /// Forgets a block the reader said is not text.
    func forget(page: Int, bounds: CGRect) {
        let target = ComicUnitRect(bounds)
        pages[page]?.blocks.removeAll { target.matches($0.bounds) }
    }

    // MARK: - Reading one located block

    private func read(
        _ location: MangaTextLocation,
        in analysis: MangaPageAnalysis,
        page: Int,
        tap: (x: Int, y: Int)?,
        offset: (x: Int, y: Int) = (0, 0)
    ) async -> MangaReadOutcome {
        let pageBounds = offsetRect(location.bounds, by: offset)
        let key = ReadingKey(rect: pageBounds, isInverted: location.isInverted)
        let unitBounds = unitRect(pageBounds, analysis)
        if let cached = pages[page]?.readings[key] ?? early[page]?.readings[key] {
            guard !cached.text.isEmpty else {
                return .unreadable(bounds: unitBounds, source: location.source)
            }
            return outcome(for: cached, location: location, analysis: analysis, page: page, remembers: false, offset: offset)
        }
        let freeText = location.source != .enclosed
        let lines = MangaTextLocator.textLines(analysis, location: location)
        // 2.5.0 §2: the shapes of the character cells, for putting back
        // marks a reading of vertical text gets wrong (： for …, 1 for ー).
        let shapes = language.supportsVerticalText && location.layout.isVertical
            ? MangaTextCrops.verticalCells(analysis, location: location).map(\.shape)
            : []
        // 2.2.3: the first plausible reading is taken only when it covers
        // the block's lines; otherwise the other crops are tried and the
        // fullest reading kept, then the lines one by one.
        var best: Reading?
        var bestTry = "none"
        var crops = 0
        let started = Date()
        // 2.9.0: `forced` is the language a re-reading was made in (its
        // reading is judged in it), `judged` how the language was decided
        // when not by the transcript itself.
        func consider(
            _ raw: String,
            try name: String,
            in forced: MangaTextLanguage? = nil,
            judged: MangaLanguageJudgement? = nil
        ) -> Bool {
            crops += 1
            let readLanguage = forced ?? readingLanguage(for: raw)
            let readJudgement = judged ?? (forced.map { $0 == language ? MangaLanguageJudgement.book : .script } ?? judgement(for: raw))
            let text = Self.cleaned(raw, language: readLanguage, vertical: location.layout.isVertical, shapes: shapes)
            // 2.5.0: which crop, what the recogniser returned and what was
            // made of it, so a misreading can be traced to its source.
            Self.log.debug("page \(page) try \(crops) \(name, privacy: .public): raw «\(raw, privacy: .public)» → «\(text, privacy: .public)»")
            guard plausible(text, freeText: freeText, language: readLanguage) else { return false }
            let expected = MangaTextLocator.expectedCharacters(
                lines: lines, layout: location.layout, latin: readLanguage == .english
            )
            let completeness = MangaTextPolicy.completeness(text, expected: expected)
            if let current = best,
               current.completeness > completeness + 0.05
                   || (abs(current.completeness - completeness) <= 0.05 && current.text.count >= text.count)
            {
                return current.completeness >= MangaTextPolicy.partialReading
            }
            best = Reading(text: text, language: readLanguage, completeness: completeness, judgement: readJudgement)
            bestTry = "\(crops) \(name)"
            return completeness >= MangaTextPolicy.partialReading
        }
        // 2.9.0: whether the block is a short balloon, worked out the first
        // time a reading again in Chinese needs it (呃… is clearly Chinese
        // there only).
        var shortBalloonCache: Bool?
        func shortBalloon() -> Bool {
            if let known = shortBalloonCache { return known }
            let known = MangaTextLocator.isShortBalloon(analysis, location: location)
            shortBalloonCache = known
            return known
        }
        // 2.9.0: a block is read again in the other CJK language once at most.
        var readAgain = false
        for (name, attempt) in attempts(for: location, in: analysis, tap: tap, readsVerticalText: recognizer.readsVerticalText) {
            if Task.isCancelled { return .nothing }
            guard let image = attempt() else { continue }
            // Recognised in the book's language (Japanese when untagged);
            // tidied and judged in the language the transcript points to.
            let raw = await recognizer.transcript(of: image, language: language) ?? ""
            // 2.9.0: what the Japanese model makes of a simplified Chinese
            // balloon is kanji and few kana (清向, 不孩是送的啊), so such a
            // reading in a Japanese or untagged book is read again in Chinese;
            // a clearly Chinese reading (`isClearlyChinese`) is taken and
            // judged Chinese, past the Shift_JIS check. Kana in a Chinese
            // book are read again in Japanese. Otherwise the first reading is
            // judged as before.
            if judgesEachBlock, !readAgain, language == .japanese, MangaTextPolicy.mayBeChinese(raw) {
                readAgain = true
                let again = await recognizer.transcript(of: image, language: .chinese) ?? ""
                if MangaTextPolicy.isClearlyChinese(again, shortBalloon: shortBalloon()),
                   consider(again, try: name + " as zh", in: .chinese)
                {
                    break
                }
            } else if !readAgain, kanaInChineseBook(raw) != nil {
                readAgain = true
                let again = await recognizer.transcript(of: image, language: .japanese) ?? ""
                if MangaTextPolicy.scriptLanguage(of: again) == .japanese,
                   consider(again, try: name + " as ja", in: .japanese)
                {
                    break
                }
            }
            if consider(raw, try: name) { break }
        }
        // 2.6.0: the page scan (no tap, not a dragged box) reads many blocks;
        // one no crop read is a face or a sheet more often than not, and is
        // not worth Vision and a reading per line.
        let scanning = tap == nil && location.source != .manual
        // If Live Text could not read any attempt, fall back once to Vision
        // using horizontal-first crops (with vertical Japanese restacked).
        if best == nil, !scanning, !Task.isCancelled, recognizer is LiveTextMangaRecognizer {
            let vision = VisionMangaRecognizer()
            var visionReadAgain = false
            for (name, attempt) in attempts(for: location, in: analysis, tap: tap, readsVerticalText: false) {
                if Task.isCancelled { return .nothing }
                guard let image = attempt() else { continue }
                let raw = await vision.transcript(of: image, language: language) ?? ""
                // 2.9.0: kanji and few kana from Vision in a Japanese (or
                // untagged) book, where Live Text read nothing believable,
                // may be simplified Chinese forced into Japanese kanji
                // (量人群 for 晕人群): read again in Chinese (Live Text) and
                // taken when clearly Chinese; otherwise kept as Vision read
                // it, marked likely Chinese (像是中文) when either reading has
                // a character only simplified Chinese prints.
                if judgesEachBlock, !visionReadAgain, language == .japanese, MangaTextPolicy.mayBeChinese(raw) {
                    visionReadAgain = true
                    let again = await recognizer.transcript(of: image, language: .chinese) ?? ""
                    if MangaTextPolicy.isClearlyChinese(again, shortBalloon: shortBalloon()),
                       consider(again, try: "vision " + name + " as zh", in: .chinese)
                    {
                        break
                    }
                    let hint = MangaTextPolicy.scriptLanguage(of: again) == .chinese
                        || MangaTextPolicy.scriptLanguage(of: raw) == .chinese
                    if consider(raw, try: "vision " + name, judged: hint ? .likelyChinese : nil) { break }
                    continue
                }
                if consider(raw, try: "vision " + name) { break }
            }
        }
        // Several lines and still a word of them: read each line alone and
        // join them in reading order.
        // On the page scan only when what was read looks like page text.
        if (best?.completeness ?? 0) < MangaTextPolicy.partialReading,
           !scanning || best.map({ MangaTextPolicy.isPlausiblePageText($0.text, languageTag: $0.language.pageTextTag) }) == true,
           lines.count >= 2, lines.count <= MangaTextRules.maximumLinesReadOneByOne, !Task.isCancelled
        {
            let factor = MangaTextCrops.readingFactor(glyphSize: location.layout.glyphSize)
            var parts: [String] = []
            for line in lines {
                if Task.isCancelled { return .nothing }
                guard let crop = MangaTextCrops.glyphsOnly(analysis, ids: line.glyphIDs),
                      let image = Self.cgImage(from: crop, factor: factor)
                else { continue }
                let raw = await recognizer.transcript(of: image, language: language) ?? ""
                let part = raw.trimmingCharacters(in: .whitespacesAndNewlines)
                if !part.isEmpty { parts.append(part) }
            }
            if !parts.isEmpty { _ = consider(parts.joined(separator: "\n"), try: "lines") }
        }
        guard !Task.isCancelled else { return .nothing }
        Self.log.debug("page \(page) \(location.source.rawValue, privacy: .public) block: \(crops) crops read in \(Int(Date().timeIntervalSince(started) * 1_000)) ms, \(lines.count) lines, completeness \(best?.completeness ?? 0), used try \(bestTry, privacy: .public)")
        if var reading = best {
            let partialBelow = location.source == .manual ? MangaTextPolicy.partialReading : MangaTextRules.partialTapReading
            reading.isPartial = reading.completeness < partialBelow
            best = reading
        }
        store(best ?? Reading(text: "", language: language, completeness: 0), for: key, page: page)
        guard let found = best else {
            return .unreadable(bounds: unitBounds, source: location.source)
        }
        return outcome(for: found, location: location, analysis: analysis, page: page, remembers: true, offset: offset)
    }

    private func outcome(
        for reading: Reading,
        location: MangaTextLocation,
        analysis: MangaPageAnalysis,
        page: Int,
        remembers: Bool,
        offset: (x: Int, y: Int) = (0, 0)
    ) -> MangaReadOutcome {
        let text = reading.text
        let pageTextBounds = offsetRect(location.textBounds, by: offset)
        if location.source != .manual,
           MangaTextPolicy.isPageFurniture(
               text,
               bounds: pageTextBounds,
               pageWidth: analysis.pageWidth,
               pageHeight: analysis.pageHeight
           )
        {
            return .pageFurniture
        }
        let isSoundEffect = MangaTextPolicy.isSoundEffect(
            text, source: location.foundOnPage ? .enclosed : location.source, language: reading.language
        )
        var block = block(
            text: isSoundEffect ? MangaTextPolicy.repairedSoundEffect(text) : text,
            isSoundEffect: isSoundEffect,
            language: reading.language,
            target: LocatedTarget(location: location, analysis: analysis, tap: nil, offset: offset)
        )
        block.isPartial = reading.isPartial
        block.languageJudgement = reading.judgement
        let known = pages[page]?.blocks ?? early[page]?.blocks ?? []
        if remembers || !known.contains(where: { $0.bounds == block.bounds }) {
            remember(block, page: page)
        }
        return .found(block)
    }

    /// A block for a located target, its lines included, in unit
    /// coordinates of the page.
    private func block(
        text: String,
        isSoundEffect: Bool,
        language: MangaTextLanguage,
        target: LocatedTarget
    ) -> MangaReadBlock {
        let location = target.location
        let analysis = target.analysis
        let lines = MangaTextLocator.textLines(analysis, location: location).map {
            MangaReadLine(bounds: unitRect(offsetRect($0.rect, by: target.offset), analysis))
        }
        let furigana = location.layout.furiganaIDs.sorted().map {
            unitRect(offsetRect(analysis.inkBlobs[Int($0)].rect, by: target.offset), analysis)
        }
        var block = MangaReadBlock(
            text: text,
            source: location.source,
            isSoundEffect: isSoundEffect,
            bounds: unitRect(offsetRect(location.bounds, by: target.offset), analysis),
            textBounds: unitRect(offsetRect(location.textBounds, by: target.offset), analysis),
            isVertical: location.layout.isVertical,
            language: language,
            lines: lines,
            furigana: furigana
        )
        block.isShortBalloon = MangaTextLocator.isShortBalloon(analysis, location: location)
        return block
    }

    private func remember(_ block: MangaReadBlock, page: Int) {
        guard var state = pages[page] else {
            var held = early[page] ?? ([:], [])
            held.blocks.removeAll { $0.bounds == block.bounds }
            held.blocks.append(block)
            early[page] = held
            return
        }
        state.blocks.removeAll { $0.bounds == block.bounds }
        state.blocks.append(block)
        pages[page] = state
    }

    private func store(_ reading: Reading, for key: ReadingKey, page: Int) {
        if pages[page] != nil {
            pages[page]?.readings[key] = reading
        } else {
            var held = early[page] ?? ([:], [])
            held.readings[key] = reading
            early[page] = held
        }
    }

    /// The crops to try, in order, built lazily so a first success costs
    /// one, each with the name the log gives it (2.5.0).
    private func attempts(
        for location: MangaTextLocation,
        in analysis: MangaPageAnalysis,
        tap: (x: Int, y: Int)?,
        readsVerticalText: Bool
    ) -> [(name: String, make: () -> CGImage?)] {
        let layout = location.layout
        let factor = MangaTextCrops.readingFactor(glyphSize: layout.glyphSize)
        func prepared(_ make: @escaping () -> MangaGrayImage?) -> () -> CGImage? {
            { make().flatMap { Self.cgImage(from: $0, factor: factor) } }
        }
        let verticalCjk = language.supportsVerticalText && layout.isVertical
        var crops: [(name: String, make: () -> CGImage?)] = []
        // Faint edges of one- or two-stroke kana can disappear from the
        // component mask. Keep their original tones within the same cells.
        if verticalCjk, analysis.paperWhite >= MangaTextRules.paperWhiteAutoMin,
           analysis.paperWhite < MangaTextRules.paperWhiteAutoThreshold,
           MangaTextLocator.isShortBalloon(analysis, location: location) {
            crops.append(("faded short balloon", prepared {
                let crop = readsVerticalText
                    ? MangaTextCrops.box(analysis.image, rect: location.textBounds, padding: 0)
                    : MangaTextCrops.restackedVertical(analysis, location: location, continuousTone: true)
                return crop.flatMap(MangaTextCrops.fadedCaption)
            }))
        }
        if !readsVerticalText && verticalCjk {
            crops.append(("restacked", prepared { MangaTextCrops.restackedVertical(analysis, location: location) }))
        }
        switch location.source {
        case .enclosed:
            crops.append(("balloon", prepared { MangaTextCrops.enclosed(analysis, location: location) }))
            if location.isInverted, let tap {
                let half = max(analysis.scaled(MangaTextRules.windowCropHalf), 24)
                crops.append(("window", {
                    MangaTextCrops.window(analysis.image, x: tap.x, y: tap.y, half: half)
                        .flatMap { Self.cgImage(from: $0) }
                }))
            }
            // 2.2.3: tried only when the balloon's own crop reads too little.
            let glyphs = location.glyphIDs
            crops.append(("glyphs", prepared { MangaTextCrops.glyphsOnly(analysis, ids: glyphs) }))
        case .freeText, .manual:
            let glyphs = location.glyphIDs
            let size = max(Int(layout.glyphSize), 8)
            let textBounds = location.textBounds
            crops.append(("glyphs", prepared { MangaTextCrops.glyphsOnly(analysis, ids: glyphs) }))
            crops.append(("box", prepared {
                MangaTextCrops.box(analysis, rect: textBounds, padding: max(Int(layout.glyphSize * 0.8), 24))
            }))
            // Widening a manual crop would read ink beyond the user's box.
            if location.source != .manual {
                crops.append(("wide box", prepared {
                    MangaTextCrops.box(analysis, rect: textBounds.expanded(by: size), padding: 0)
                }))
            }
        }
        if readsVerticalText && verticalCjk {
            crops.append(("restacked", prepared { MangaTextCrops.restackedVertical(analysis, location: location) }))
        }
        return crops
    }

    /// A reading tidied, then its misread marks put back (2.5.0 §2): by the
    /// shapes of its character cells when they are known (vertical text),
    /// and from the characters around them only where no cell settled
    /// them, or for every character when the shapes are not known or the
    /// alignment is given up (2.5.0 review, `MangaTextPolicy.repaired`).
    static func cleaned(
        _ raw: String,
        language: MangaTextLanguage,
        vertical: Bool,
        shapes: [MangaCellShape]
    ) -> String {
        let text = MangaTextPolicy.tidy(raw, language: language)
        let verticalText = vertical && language.supportsVerticalText
        return MangaTextPolicy.repaired(text, shapes: shapes, vertical: verticalText, language: language)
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

    private func offsetRect(_ rect: MangaPixelRect, by offset: (x: Int, y: Int)) -> MangaPixelRect {
        guard offset.x != 0 || offset.y != 0 else { return rect }
        return MangaPixelRect(
            minX: rect.minX + offset.x,
            minY: rect.minY + offset.y,
            maxX: rect.maxX + offset.x,
            maxY: rect.maxY + offset.y
        )
    }

    private func unitRect(_ rect: MangaPixelRect, _ analysis: MangaPageAnalysis) -> CGRect {
        CGRect(
            x: CGFloat(rect.minX) / CGFloat(analysis.pageWidth),
            y: CGFloat(rect.minY) / CGFloat(analysis.pageHeight),
            width: CGFloat(rect.width) / CGFloat(analysis.pageWidth),
            height: CGFloat(rect.height) / CGFloat(analysis.pageHeight)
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

    /// The page in grey at the size it is analysed at (`analysisSize`).
    static func analysisGray(from image: CGImage) -> MangaGrayImage? {
        let size = analysisSize(width: image.width, height: image.height)
        return grayImage(from: image, width: size.width, height: size.height)
    }

    /// The page in grey, at most `maximumSide` on its long side.
    static func grayImage(from image: CGImage, maximumSide: Int) -> MangaGrayImage? {
        let longSide = max(image.width, image.height)
        let factor = longSide > maximumSide ? Double(maximumSide) / Double(longSide) : 1
        let width = max(Int((Double(image.width) * factor).rounded()), 1)
        let height = max(Int((Double(image.height) * factor).rounded()), 1)
        return grayImage(from: image, width: width, height: height)
    }

    /// The page in grey, drawn `width`×`height`.
    static func grayImage(from image: CGImage, width: Int, height: Int) -> MangaGrayImage? {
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

extension MangaTextLanguage {
    /// The tag `MangaTextPolicy.isPlausiblePageText` judges a reading by (2.6.0).
    var pageTextTag: String {
        switch self {
        case .japanese: return "ja"
        case .english: return "en"
        case .chinese: return "zh"
        }
    }
}

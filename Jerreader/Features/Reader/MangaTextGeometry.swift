import Foundation

// 漫画识字的几何部分（2.2.0）：点一下之后，先在本机找出这块字的范围，抠成一张
// 干净的小图、抹掉注音，再交给系统的识字引擎。这里只有纯计算，不依赖 UIKit，
// 主机测试 `manga-text` 和安卓的 `MangaTextGeometry.kt` 用同一份
// `shared/parity/manga_text.json` 核对，改规则先改用例。
//
// 阈值按 1500 像素宽的页面定，别的宽度按比例缩放（`scale`）。

/// An 8-bit grey page, row-major, 0 black … 255 white.
struct MangaGrayImage: Equatable, Sendable {
    let width: Int
    let height: Int
    var pixels: [UInt8]

    init(width: Int, height: Int, pixels: [UInt8]) {
        precondition(width > 0 && height > 0 && pixels.count == width * height)
        self.width = width
        self.height = height
        self.pixels = pixels
    }

    init(width: Int, height: Int, fill: UInt8) {
        self.init(
            width: max(width, 1),
            height: max(height, 1),
            pixels: [UInt8](repeating: fill, count: max(width, 1) * max(height, 1))
        )
    }

    func inverted() -> MangaGrayImage {
        MangaGrayImage(width: width, height: height, pixels: pixels.map { 255 &- $0 })
    }

    /// The mean grey of `rect` clipped to the image; 255 for an empty rect.
    func meanValue(in rect: MangaPixelRect) -> Int {
        guard let clipped = rect.clipped(width: width, height: height) else { return 255 }
        var sum = 0
        for y in clipped.minY ... clipped.maxY {
            let row = y * width
            for x in clipped.minX ... clipped.maxX {
                sum += Int(pixels[row + x])
            }
        }
        return sum / max(clipped.width * clipped.height, 1)
    }
}

/// An inclusive pixel rectangle.
struct MangaPixelRect: Equatable, Hashable, Codable, Sendable {
    var minX: Int
    var minY: Int
    var maxX: Int
    var maxY: Int

    init(minX: Int, minY: Int, maxX: Int, maxY: Int) {
        self.minX = minX
        self.minY = minY
        self.maxX = maxX
        self.maxY = maxY
    }

    init(x: Int, y: Int, width: Int, height: Int) {
        self.init(minX: x, minY: y, maxX: x + width - 1, maxY: y + height - 1)
    }

    var width: Int { maxX - minX + 1 }
    var height: Int { maxY - minY + 1 }
    var area: Int { max(width, 0) * max(height, 0) }
    var centerX: Double { Double(minX + maxX) / 2 }
    var centerY: Double { Double(minY + maxY) / 2 }

    func union(_ other: MangaPixelRect) -> MangaPixelRect {
        MangaPixelRect(
            minX: min(minX, other.minX), minY: min(minY, other.minY),
            maxX: max(maxX, other.maxX), maxY: max(maxY, other.maxY)
        )
    }

    func expanded(by amount: Int) -> MangaPixelRect {
        MangaPixelRect(minX: minX - amount, minY: minY - amount, maxX: maxX + amount, maxY: maxY + amount)
    }

    func contains(x: Int, y: Int) -> Bool {
        x >= minX && x <= maxX && y >= minY && y <= maxY
    }

    func intersects(_ other: MangaPixelRect) -> Bool {
        minX <= other.maxX && other.minX <= maxX && minY <= other.maxY && other.minY <= maxY
    }

    /// The share of the smaller rect covered by both.
    func overlapShare(_ other: MangaPixelRect) -> Double {
        let ix = min(maxX, other.maxX) - max(minX, other.minX) + 1
        let iy = min(maxY, other.maxY) - max(minY, other.minY) + 1
        guard ix > 0, iy > 0 else { return 0 }
        return Double(ix * iy) / Double(max(min(area, other.area), 1))
    }

    func clipped(width: Int, height: Int) -> MangaPixelRect? {
        let rect = MangaPixelRect(
            minX: max(minX, 0), minY: max(minY, 0),
            maxX: min(maxX, width - 1), maxY: min(maxY, height - 1)
        )
        return rect.maxX >= rect.minX && rect.maxY >= rect.minY ? rect : nil
    }
}

/// One connected component: a white area or an ink blob.
struct MangaBlob: Equatable, Sendable {
    var area = 0
    var minX = Int.max
    var minY = Int.max
    var maxX = -1
    var maxY = -1
    var touchesBorder = false

    var width: Int { maxX - minX + 1 }
    var height: Int { maxY - minY + 1 }
    var dimension: Double { Double(max(width, height)) }
    var fill: Double { Double(area) / Double(max(width * height, 1)) }
    var aspect: Double { Double(max(width, height)) / Double(max(min(width, height), 1)) }
    var centerX: Double { Double(minX + maxX) / 2 }
    var centerY: Double { Double(minY + maxY) / 2 }
    var rect: MangaPixelRect { MangaPixelRect(minX: minX, minY: minY, maxX: maxX, maxY: maxY) }

    /// The gap between two boxes along each axis, 0 when they overlap.
    func gaps(to other: MangaBlob) -> (dx: Int, dy: Int) {
        (max(0, max(minX - other.maxX, other.minX - maxX)),
         max(0, max(minY - other.maxY, other.minY - maxY)))
    }
}

enum MangaTextRules {
    /// The page width the thresholds were tuned on.
    static let referenceWidth = 1500.0
    static let whiteThreshold: UInt8 = 200
    static let inkThreshold: UInt8 = 160
    /// Pages whose 90th-percentile brightness sits below this (aged/gray scans)
    /// adapt their white and ink thresholds relative to the paper tone.
    static let paperWhiteAutoThreshold: UInt8 = 238
    static let paperWhiteAutoMin: UInt8 = 150
    /// Stricter local threshold used to isolate unbordered white balloons on bright colour art.
    static let brightBalloonThreshold: UInt8 = 244
    /// Local window half-size for normalising coloured/shaded caption boxes (e.g. orange captions).
    static let coloredBoxWindowHalf = 360.0
    static let coloredBoxSampleHalf = 90.0
    static let coloredBoxMinContrast = 55
    /// Caps preventing free-text clustering from running away across panel art or whole pages.
    static let freeTextMaxWidthShare = 0.55
    static let freeTextMaxHeightShare = 0.55
    static let freeTextMaxAreaShare = 0.22
    /// Free text (2.2.3): the widest gap joined across lines before the
    /// direction is known, and along a line after (a full-width space), in glyphs.
    static let freeTextLineGap = 0.8
    static let freeTextWordGap = 1.5
    /// A seed with at least this share of paper around it is text on paper;
    /// then a neighbour needs `freeTextPaperNeighbourShare`, and a run of
    /// background this many glyphs long between two glyphs is a barrier.
    static let freeTextPaperSeedShare = 0.75
    static let freeTextPaperNeighbourShare = 0.5
    static let freeTextBackgroundRun = 0.25
    /// Free-text blobs smaller than this, in glyphs (radicals, dakuten,
    /// punctuation), join only within half a glyph of another.
    static let freeTextSmallestBridge = 0.45
    /// A tap whose surroundings average darker than this reads the page inverted.
    static let darkMean = 110
    static let tapWindowHalf = 20.0
    /// Outer window sampled to tell dark backgrounds from thick black strokes on white.
    static let darkOuterWindowHalf = 55.0
    static let darkOuterBrightThreshold: UInt8 = 185
    static let darkOuterBrightMean = 145
    static let darkOuterBrightShare = 0.35
    static let minimumBalloonArea = 900.0
    static let maximumBalloonPageShare = 0.25
    static let maximumNestedWhiteShare = 0.15
    static let maximumLargestInkShare = 0.25
    static let minimumInkRatio = 0.008
    static let minimumBalloonSolidity = 0.58
    static let minimumLargeBalloonSolidity = 0.66
    static let largeBalloonPageShare = 0.01
    static let minimumBalloonGlyphSize = 13.5
    static let minimumSingleGlyphSize = 24.0
    static let closeWindowHalf = 420.0
    static let windowCropHalf = 165.0
    /// Glyphs read best at about this height in pixels.
    static let readingGlyphHeight = 44.0
    /// 2.2.3: a block of at most this many lines is read line by line when
    /// every crop of it read too little.
    static let maximumLinesReadOneByOne = 8
    /// 2.2.3: texts of one enclosed area farther apart than this, in glyphs
    /// across their lines, are separate (sub-)balloons.
    static let subBalloonGap = 1.5
    /// A tapped block read below this completeness is shown as read in
    /// part (a dragged box: `MangaTextPolicy.partialReading`).
    static let partialTapReading = 0.4
    /// 2.2.3 selection: Latin letters of one line farther apart than this
    /// share of the line's median letter height are separate words.
    static let selectionWordGap = 0.35
}

enum MangaComponentLabeling {
    /// Labels the `true` pixels of `mask`; label 0 is background and
    /// `blobs[0]` is an empty placeholder so a label indexes its blob.
    static func label(
        mask: [Bool],
        width: Int,
        height: Int,
        eightConnected: Bool
    ) -> (labels: [Int32], blobs: [MangaBlob]) {
        let count = width * height
        var labels = [Int32](repeating: 0, count: count)
        var blobs = [MangaBlob()]
        var stack: [Int] = []
        stack.reserveCapacity(4096)
        mask.withUnsafeBufferPointer { maskBuffer in
            labels.withUnsafeMutableBufferPointer { labelBuffer in
                for start in 0 ..< count where maskBuffer[start] && labelBuffer[start] == 0 {
                    let id = Int32(blobs.count)
                    var blob = MangaBlob()
                    labelBuffer[start] = id
                    stack.append(start)
                    while let index = stack.popLast() {
                        let x = index % width
                        let y = index / width
                        blob.area += 1
                        if x < blob.minX { blob.minX = x }
                        if x > blob.maxX { blob.maxX = x }
                        if y < blob.minY { blob.minY = y }
                        if y > blob.maxY { blob.maxY = y }
                        if x == 0 || y == 0 || x == width - 1 || y == height - 1 {
                            blob.touchesBorder = true
                        }
                        for dy in -1 ... 1 {
                            let ny = y + dy
                            if ny < 0 || ny >= height { continue }
                            for dx in -1 ... 1 {
                                if dx == 0 && dy == 0 { continue }
                                if !eightConnected && dx != 0 && dy != 0 { continue }
                                let nx = x + dx
                                if nx < 0 || nx >= width { continue }
                                let neighbour = ny * width + nx
                                if maskBuffer[neighbour] && labelBuffer[neighbour] == 0 {
                                    labelBuffer[neighbour] = id
                                    stack.append(neighbour)
                                }
                            }
                        }
                    }
                    blobs.append(blob)
                }
            }
        }
        return (labels, blobs)
    }
}

/// One page, labelled once: the white areas (balloon candidates, 4-connected
/// so a balloon does not leak through a diagonal gap in its outline) and the
/// ink blobs (glyph candidates, 8-connected).
final class MangaPageAnalysis: @unchecked Sendable {
    let image: MangaGrayImage
    let scale: Double
    let pageWidth: Int
    let pageHeight: Int
    let paperWhite: UInt8
    let whiteThreshold: UInt8
    let inkThreshold: UInt8
    let whiteLabels: [Int32]
    let whiteBlobs: [MangaBlob]
    let inkLabels: [Int32]
    let inkBlobs: [MangaBlob]

    init(image: MangaGrayImage, pageWidth: Int? = nil, pageHeight: Int? = nil) {
        self.image = image
        let resolvedPageWidth = pageWidth ?? image.width
        let resolvedPageHeight = pageHeight ?? image.height
        self.pageWidth = resolvedPageWidth
        self.pageHeight = resolvedPageHeight
        scale = Double(resolvedPageWidth) / MangaTextRules.referenceWidth
        let count = image.width * image.height
        var histogram = [Int](repeating: 0, count: 256)
        image.pixels.withUnsafeBufferPointer { pixels in
            for index in 0 ..< count {
                histogram[Int(pixels[index])] += 1
            }
        }
        let target90 = Int(Double(count) * 0.90)
        var acc = 0
        var p90 = 255
        if count > 0 {
            for value in 0 ..< 256 {
                acc += histogram[value]
                if acc >= target90 {
                    p90 = value
                    break
                }
            }
        }
        let resolvedPaper = UInt8(p90)
        paperWhite = resolvedPaper
        let resolvedWhite: UInt8
        let resolvedInk: UInt8
        if resolvedPaper >= MangaTextRules.paperWhiteAutoMin && resolvedPaper < MangaTextRules.paperWhiteAutoThreshold {
            let w = min(Int(MangaTextRules.whiteThreshold), max(145, Int(resolvedPaper) - 20))
            let k = min(w - 16, max(Int(MangaTextRules.inkThreshold), Int(resolvedPaper) - 36))
            resolvedWhite = UInt8(w)
            resolvedInk = UInt8(k)
        } else {
            resolvedWhite = MangaTextRules.whiteThreshold
            resolvedInk = MangaTextRules.inkThreshold
        }
        whiteThreshold = resolvedWhite
        inkThreshold = resolvedInk

        var white = [Bool](repeating: false, count: count)
        var ink = [Bool](repeating: false, count: count)
        image.pixels.withUnsafeBufferPointer { pixels in
            for index in 0 ..< count {
                let value = pixels[index]
                white[index] = value >= resolvedWhite
                ink[index] = value < resolvedInk
            }
        }
        (whiteLabels, whiteBlobs) = MangaComponentLabeling.label(
            mask: white, width: image.width, height: image.height, eightConnected: false
        )
        (inkLabels, inkBlobs) = MangaComponentLabeling.label(
            mask: ink, width: image.width, height: image.height, eightConnected: true
        )
    }

    /// Gently stretches low-contrast gray/yellowed scans to white paper + dark ink for OCR,
    /// while leaving bright digital pages untouched.
    func normalizedPixel(_ value: UInt8) -> UInt8 {
        guard paperWhite >= MangaTextRules.paperWhiteAutoMin && paperWhite < MangaTextRules.paperWhiteAutoThreshold else {
            return value
        }
        let high = max(Int(paperWhite) - 6, 140)
        let low = max(0, Int(inkThreshold) - 115)
        let span = max(high - low, 40)
        let v = Int(value)
        if v >= high { return 255 }
        if v <= low { return 0 }
        return UInt8(((Double(v - low) / Double(span)) * 255.0).rounded())
    }

    var width: Int { image.width }
    var height: Int { image.height }

    func scaled(_ value: Double) -> Int {
        Int((value * scale).rounded())
    }

    /// The bounding box of some ink blobs.
    func bounds(of ids: [Int32]) -> MangaPixelRect? {
        guard let first = ids.first else { return nil }
        var rect = inkBlobs[Int(first)].rect
        for id in ids.dropFirst() {
            rect = rect.union(inkBlobs[Int(id)].rect)
        }
        return rect
    }
}

/// A white area plus everything it encloses: a balloon or caption box.
struct MangaEnclosedRegion: Equatable, Sendable {
    let label: Int32
    let bounds: MangaPixelRect
    /// `bounds.width * bounds.height`, true inside the outline.
    let enclosed: [Bool]
    let whiteArea: Int
    let enclosedArea: Int
    let nestedWhite: Int
    let inkArea: Int
    let inkIDs: [Int32]

    var inkRatio: Double {
        Double(inkArea) / Double(max(whiteArea + enclosedArea, 1))
    }

    /// White that belongs to something else inside (another balloon, a
    /// face); the counters of glyphs stay tiny.
    var nestedShare: Double {
        Double(nestedWhite) / Double(max(whiteArea, 1))
    }
}

/// Glyph size, writing direction and the furigana of one block of text.
struct MangaGlyphLayout: Equatable, Sendable {
    var glyphSize = 0.0
    var isVertical = true
    /// Column centres (x) for vertical text, row centres (y) for horizontal.
    var lineCenters: [Double] = []
    var furiganaIDs: Set<Int32> = []

    var lineCount: Int { lineCenters.count }
}

enum MangaTextSource: String, Codable, Sendable {
    /// Inside a balloon or caption box.
    case enclosed
    /// No box around it: lettering, sound effects, a handwritten aside.
    case freeText
    /// A rectangle the reader dragged.
    case manual
}

struct MangaTextLocation: Equatable, Sendable {
    let source: MangaTextSource
    /// The block in page pixels: the balloon for enclosed text, the glyphs otherwise.
    let bounds: MangaPixelRect
    /// The glyphs themselves, furigana left out.
    let textBounds: MangaPixelRect
    let layout: MangaGlyphLayout
    /// Every ink blob of the block, furigana included.
    let inkIDs: [Int32]
    let region: MangaEnclosedRegion?
    /// Located on the inverted page (white lettering on black).
    let isInverted: Bool
    /// Free text the page's detection found on paper (2.6.0,
    /// `pageTextBlocks`): an open balloon or a caption more than lettering,
    /// so it is judged like a balloon's text (never a sound effect).
    var foundOnPage = false

    /// The ink that is text, furigana left out.
    var glyphIDs: [Int32] {
        inkIDs.filter { !layout.furiganaIDs.contains($0) }
    }
}

/// One line of a block (a column for vertical text) in page pixels: what is
/// highlighted, and later what a selection handle snaps to (2.2.3).
struct MangaTextLine: Equatable, Sendable {
    /// The line's glyphs, furigana left out.
    let rect: MangaPixelRect
    let glyphIDs: [Int32]
}

/// What one character cell of a vertical column is shaped like (2.5.0 §2).
/// It decides whether the cell is turned when the column is re-laid as one
/// line, and which misreadings of it `MangaTextPolicy.repairedByShapes`
/// puts back. The same shapes on Android (`MangaCellShape`); the raw values
/// are the names `shared/parity/manga_text.json` uses.
enum MangaCellShape: String, Equatable, Sendable {
    /// A character, or anything not told apart below.
    case glyph
    /// Small dots down the column's axis (a vertical ellipsis ︙), or three
    /// or more side by side (an ellipsis set without its vertical form).
    case dots
    /// Two small dots side by side: a colon turned for vertical text.
    case colon
    /// One small solid dot on the axis with room above and below: a middle dot (・).
    case dot
    /// One straight tall stroke on the axis, alone in its rows: a long
    /// vowel (ー) or a dash (―).
    case bar
    /// A bar at least two characters long: a two-em dash (――).
    case dash
    /// One tall stroke on the axis that sways left and right: a wave dash (〜).
    case wave
}

/// One character cell of a vertical column, top to bottom (2.5.0).
struct MangaGlyphCell: Equatable, Sendable {
    let ids: [Int32]
    let rect: MangaPixelRect
    let shape: MangaCellShape
    /// Turned a quarter in a restacked line, so it reads as its horizontal form.
    let rotates: Bool
}

enum MangaLocateOutcome: Equatable, Sendable {
    case text(MangaTextLocation)
    /// Nothing that looks like text under the finger, and why.
    case nothing(String)
}

/// A locally contrast-stretched crop centred on a coloured/shaded caption box,
/// allowing normal white-background geometry and OCR to read non-white captions.
struct MangaLocalAnalysis: @unchecked Sendable {
    let analysis: MangaPageAnalysis
    let offsetX: Int
    let offsetY: Int
    let tapX: Int
    let tapY: Int
}

enum MangaTextLocator {
    /// Whether the surroundings of a tap are dark, so the page is read inverted.
    /// A second, wider sample rejects taps that landed squarely on a thick black
    /// stroke drawn on white paper.
    static func isDark(_ image: MangaGrayImage, x: Int, y: Int) -> Bool {
        let scale = Double(image.width) / MangaTextRules.referenceWidth
        let half = max(Int((MangaTextRules.tapWindowHalf * scale).rounded()), 6)
        let rect = MangaPixelRect(minX: x - half, minY: y - half, maxX: x + half, maxY: y + half)
        guard image.meanValue(in: rect) < MangaTextRules.darkMean else { return false }
        let outerHalf = max(Int((MangaTextRules.darkOuterWindowHalf * scale).rounded()), 18)
        let outerRect = MangaPixelRect(
            minX: x - outerHalf, minY: y - outerHalf,
            maxX: x + outerHalf, maxY: y + outerHalf
        )
        guard let clipped = outerRect.clipped(width: image.width, height: image.height) else { return true }
        var sum = 0
        var bright = 0
        for oy in clipped.minY ... clipped.maxY {
            let row = oy * image.width
            for ox in clipped.minX ... clipped.maxX {
                let value = image.pixels[row + ox]
                sum += Int(value)
                if value >= MangaTextRules.darkOuterBrightThreshold { bright += 1 }
            }
        }
        let count = max(clipped.width * clipped.height, 1)
        let outerMean = sum / count
        let brightShare = Double(bright) / Double(count)
        if outerMean >= MangaTextRules.darkOuterBrightMean || brightShare >= MangaTextRules.darkOuterBrightShare {
            return false
        }
        return true
    }

    /// What is under a tap at page pixel (x, y) of `analysis`.
    /// - Parameters:
    ///   - detectsFurigana: false for books without ruby (Chinese, English).
    ///   - allowsVertical: false for horizontal-only languages (English).
    static func locate(
        in analysis: MangaPageAnalysis,
        x: Int,
        y: Int,
        isInverted: Bool = false,
        detectsFurigana: Bool = true,
        allowsVertical: Bool = true
    ) -> MangaLocateOutcome {
        guard x >= 0, y >= 0, x < analysis.width, y < analysis.height else {
            return .nothing("点在页面外")
        }
        let half = max(analysis.scaled(MangaTextRules.tapWindowHalf), 6)
        var counts: [Int32: Int] = [:]
        for wy in max(0, y - half) ... min(analysis.height - 1, y + half) {
            let row = wy * analysis.width
            for wx in max(0, x - half) ... min(analysis.width - 1, x + half) {
                let label = analysis.whiteLabels[row + wx]
                if label != 0 { counts[label, default: 0] += 1 }
            }
        }
        var reason = "手指下没有白底"
        // The majority label; ties go to the smaller label so both platforms agree.
        if let label = counts.max(by: { $0.value != $1.value ? $0.value < $1.value : $0.key > $1.key })?.key {
            switch balloonVerdict(analysis, label: label) {
            case let .accepted(region):
                return .text(subBlock(analysis, of: makeEnclosedLocation(
                    analysis, region: region, isInverted: isInverted,
                    detectsFurigana: detectsFurigana, allowsVertical: allowsVertical
                ), x: x, y: y))
            case let .rejected(why):
                reason = why
                if why == "白底连到页边" || why == "白底太大" {
                    if let closed = closedBalloonRegion(analysis, x: x, y: y) {
                        return .text(subBlock(analysis, of: makeEnclosedLocation(
                            analysis, region: closed, isInverted: isInverted,
                            detectsFurigana: detectsFurigana, allowsVertical: allowsVertical
                        ), x: x, y: y))
                    }
                    // Colour comics often draw pure-white balloons without black outlines against bright skies;
                    // retrying local closure at a stricter white threshold cleanly seals them.
                    if analysis.paperWhite >= 245 {
                        let sampleRect = MangaPixelRect(minX: x - half, minY: y - half, maxX: x + half, maxY: y + half)
                        if analysis.image.meanValue(in: sampleRect) >= 225,
                           let brightClosed = closedBalloonRegion(
                               analysis, x: x, y: y, threshold: MangaTextRules.brightBalloonThreshold
                           )
                        {
                            return .text(subBlock(analysis, of: makeEnclosedLocation(
                                analysis, region: brightClosed, isInverted: isInverted,
                                detectsFurigana: detectsFurigana, allowsVertical: allowsVertical
                            ), x: x, y: y))
                        }
                    }
                }
            }
        }
        let cluster = freeTextCluster(analysis, x: x, y: y, allowsVertical: allowsVertical)
        if !cluster.isEmpty, let bounds = analysis.bounds(of: cluster) {
            // Free text has no ruby worth wiping: what sits beside a sound
            // effect is more lettering, not a reading.
            var layout = analyzeGlyphs(
                analysis, ids: cluster, detectsFurigana: false, allowsVertical: allowsVertical
            )
            layout.furiganaIDs = []
            return .text(MangaTextLocation(
                source: .freeText,
                bounds: bounds,
                textBounds: bounds,
                layout: layout,
                inkIDs: cluster,
                region: nil,
                isInverted: isInverted
            ))
        }
        return .nothing(reason)
    }

    private static func makeEnclosedLocation(
        _ analysis: MangaPageAnalysis,
        region: MangaEnclosedRegion,
        isInverted: Bool,
        detectsFurigana: Bool,
        allowsVertical: Bool
    ) -> MangaTextLocation {
        let layout = analyzeGlyphs(
            analysis, ids: region.inkIDs, detectsFurigana: detectsFurigana, allowsVertical: allowsVertical
        )
        let glyphs = region.inkIDs.filter { !layout.furiganaIDs.contains($0) }
        return MangaTextLocation(
            source: .enclosed,
            bounds: region.bounds,
            textBounds: analysis.bounds(of: glyphs) ?? region.bounds,
            layout: layout,
            inkIDs: region.inkIDs,
            region: region,
            isInverted: isInverted
        )
    }

    /// The separate texts of one enclosed area (2.2.3): balloons drawn
    /// joined at a neck share one white area, but their texts stand apart
    /// by more than `subBalloonGap` glyphs across the lines. One location
    /// per text, in reading order, each with the part of the area around
    /// it; the area itself when it holds one text.
    static func subBlocks(_ analysis: MangaPageAnalysis, of location: MangaTextLocation) -> [MangaTextLocation] {
        guard let region = location.region, location.layout.glyphSize >= 1 else { return [location] }
        let lines = textLines(analysis, location: location)
        guard lines.count >= 2 else { return [location] }
        let size = location.layout.glyphSize
        let vertical = location.layout.isVertical
        // Sparse lettering spaces its lines wider too: the gap must also
        // be twice the usual gap between glyphs along a line.
        var charGaps: [Int] = []
        for line in lines {
            let blobs = line.glyphIDs.map { analysis.inkBlobs[Int($0)] }
                .sorted { vertical ? $0.minY < $1.minY : $0.minX < $1.minX }
            for index in 1 ..< max(blobs.count, 1) {
                let gap = vertical ? blobs[index].minY - blobs[index - 1].maxY - 1 : blobs[index].minX - blobs[index - 1].maxX - 1
                if gap > 0 { charGaps.append(gap) }
            }
        }
        let typicalGap = charGaps.isEmpty ? 0 : charGaps.sorted()[charGaps.count / 2]
        let splitGap = max(MangaTextRules.subBalloonGap * size, 2.0 * Double(typicalGap))
        var groups: [[MangaTextLine]] = [[lines[0]]]
        for index in 1 ..< lines.count {
            let previous = lines[index - 1].rect
            let line = lines[index].rect
            // Columns run right to left, rows top to bottom.
            let gap = vertical ? previous.minX - line.maxX - 1 : line.minY - previous.maxY - 1
            if Double(gap) > splitGap {
                groups.append([lines[index]])
            } else {
                groups[groups.count - 1].append(lines[index])
            }
        }
        guard groups.count >= 2 else { return [location] }
        let margin = Int((0.6 * size).rounded())
        return groups.compactMap { group in
            let glyphs = group.flatMap(\.glyphIDs)
            guard let textRect = analysis.bounds(of: glyphs),
                  let bounds = textRect.expanded(by: margin).clipped(width: analysis.width, height: analysis.height)
            else { return nil }
            let clipped = MangaPixelRect(
                minX: max(bounds.minX, region.bounds.minX),
                minY: max(bounds.minY, region.bounds.minY),
                maxX: min(bounds.maxX, region.bounds.maxX),
                maxY: min(bounds.maxY, region.bounds.maxY)
            )
            // Its own furigana: small blobs of the area beside its lines.
            let reach = textRect.expanded(by: Int((1.2 * size).rounded()))
            let furigana = location.layout.furiganaIDs.filter { id in
                let blob = analysis.inkBlobs[Int(id)]
                return reach.contains(x: Int(blob.centerX), y: Int(blob.centerY))
            }
            let ids = Set(glyphs).union(furigana).sorted()
            var layout = location.layout
            let centers = group.map { vertical ? $0.rect.centerX : $0.rect.centerY }
            layout.lineCenters = location.layout.lineCenters.filter { center in
                centers.contains { abs($0 - center) <= 1.0 * size }
            }
            layout.furiganaIDs = Set(furigana)
            return MangaTextLocation(
                source: .enclosed,
                bounds: clipped,
                textBounds: textRect,
                layout: layout,
                inkIDs: ids,
                region: cropRegion(region, to: clipped, inkIDs: ids),
                isInverted: location.isInverted
            )
        }
    }

    /// The sub-balloon of `location` a tap at (x, y) belongs to: the one
    /// whose area holds it, else the one whose text is nearest.
    static func subBlock(_ analysis: MangaPageAnalysis, of location: MangaTextLocation, x: Int, y: Int) -> MangaTextLocation {
        let parts = subBlocks(analysis, of: location)
        guard parts.count >= 2 else { return location }
        if let holding = parts.first(where: { $0.bounds.contains(x: x, y: y) }) {
            return holding
        }
        func distance(_ rect: MangaPixelRect) -> Int {
            max(0, max(rect.minX - x, x - rect.maxX)) + max(0, max(rect.minY - y, y - rect.maxY))
        }
        return parts.min { distance($0.textBounds) < distance($1.textBounds) } ?? location
    }

    /// The part of an enclosed area inside `rect`, keeping only `inkIDs`.
    private static func cropRegion(_ region: MangaEnclosedRegion, to rect: MangaPixelRect, inkIDs: [Int32]) -> MangaEnclosedRegion {
        let width = rect.width
        var enclosed = [Bool](repeating: false, count: width * rect.height)
        for y in 0 ..< rect.height {
            for x in 0 ..< width {
                let sx = rect.minX + x - region.bounds.minX
                let sy = rect.minY + y - region.bounds.minY
                if sx >= 0, sy >= 0, sx < region.bounds.width, sy < region.bounds.height {
                    enclosed[y * width + x] = region.enclosed[sy * region.bounds.width + sx]
                }
            }
        }
        return MangaEnclosedRegion(
            label: region.label,
            bounds: rect,
            enclosed: enclosed,
            whiteArea: region.whiteArea,
            enclosedArea: region.enclosedArea,
            nestedWhite: region.nestedWhite,
            inkArea: region.inkArea,
            inkIDs: inkIDs
        )
    }

    /// The ink inside a rectangle the reader dragged.
    static func manualSelection(
        in analysis: MangaPageAnalysis,
        rect: MangaPixelRect,
        isInverted: Bool = false,
        detectsFurigana: Bool = true,
        allowsVertical: Bool = true
    ) -> MangaTextLocation? {
        guard let clipped = rect.clipped(width: analysis.width, height: analysis.height),
              clipped.width >= 4, clipped.height >= 4
        else { return nil }
        let pageWidth = Double(analysis.width)
        var ids: [Int32] = []
        for (index, blob) in analysis.inkBlobs.enumerated() where index > 0 {
            guard blob.area >= 2,
                  blob.dimension <= 0.35 * pageWidth,
                  clipped.contains(x: Int(blob.centerX), y: Int(blob.centerY))
            else { continue }
            ids.append(Int32(index))
        }
        guard !ids.isEmpty else { return nil }
        let layout = analyzeGlyphs(
            analysis, ids: ids, detectsFurigana: detectsFurigana, allowsVertical: allowsVertical
        )
        let glyphs = ids.filter { !layout.furiganaIDs.contains($0) }
        return MangaTextLocation(
            source: .manual,
            bounds: clipped,
            textBounds: analysis.bounds(of: glyphs) ?? clipped,
            layout: layout,
            inkIDs: ids,
            region: nil,
            isInverted: isInverted
        )
    }

    /// Every balloon and caption box on the page that holds ink, in label order.
    static func enclosedRegions(
        in analysis: MangaPageAnalysis,
        detectsFurigana: Bool = true,
        allowsVertical: Bool = true
    ) -> [MangaTextLocation] {
        var found: [MangaTextLocation] = []
        for index in 1 ..< analysis.whiteBlobs.count {
            guard case let .accepted(region) = balloonVerdict(analysis, label: Int32(index)) else {
                continue
            }
            found += subBlocks(analysis, of: makeEnclosedLocation(
                analysis, region: region, isInverted: false,
                detectsFurigana: detectsFurigana, allowsVertical: allowsVertical
            ))
        }
        return found
    }

    enum BalloonVerdict: Equatable {
        case accepted(MangaEnclosedRegion)
        case rejected(String)
    }

    /// Whether a white area is a balloon or caption box with text in it.
    static func balloonVerdict(_ analysis: MangaPageAnalysis, label: Int32) -> BalloonVerdict {
        let blob = analysis.whiteBlobs[Int(label)]
        let pageArea = Double(analysis.pageWidth * analysis.pageHeight)
        if blob.touchesBorder { return .rejected("白底连到页边") }
        if Double(blob.area) < MangaTextRules.minimumBalloonArea * analysis.scale * analysis.scale {
            return .rejected("白底太小")
        }
        if Double(blob.area) > MangaTextRules.maximumBalloonPageShare * pageArea {
            return .rejected("白底太大")
        }
        let region = buildRegion(analysis, label: label)
        return validateRegion(analysis, region: region, blobArea: blob.area)
    }

    private static func validateRegion(
        _ analysis: MangaPageAnalysis,
        region: MangaEnclosedRegion,
        blobArea: Int
    ) -> BalloonVerdict {
        let pageArea = Double(analysis.pageWidth * analysis.pageHeight)
        if Double(blobArea) < MangaTextRules.minimumBalloonArea * analysis.scale * analysis.scale {
            return .rejected("白底太小")
        }
        if Double(blobArea) > MangaTextRules.maximumBalloonPageShare * pageArea {
            return .rejected("白底太大")
        }
        let largest = region.inkIDs
            .map { Double(analysis.inkBlobs[Int($0)].width * analysis.inkBlobs[Int($0)].height) }
            .max() ?? 0
        if region.nestedShare > MangaTextRules.maximumNestedWhiteShare
            || largest / Double(max(region.bounds.area, 1)) > MangaTextRules.maximumLargestInkShare
        {
            return .rejected("白底里还套着别的图形，是背景")
        }
        if region.inkRatio < MangaTextRules.minimumInkRatio {
            return .rejected("白底里没有墨迹")
        }
        let solidity = Double(region.whiteArea + region.enclosedArea) / Double(max(region.bounds.area, 1))
        if solidity < MangaTextRules.minimumBalloonSolidity
            || (Double(blobArea) > MangaTextRules.largeBalloonPageShare * pageArea
                && solidity < MangaTextRules.minimumLargeBalloonSolidity)
        {
            return .rejected("白底形状过于不规则，是背景")
        }
        let sized = region.inkIDs.map { analysis.inkBlobs[Int($0)] }.filter { $0.area >= 4 }
        if sized.isEmpty {
            return .rejected("白底里没有成块文字")
        }
        if sized.count == 1 {
            let only = sized[0]
            let minSingle = max(MangaTextRules.minimumSingleGlyphSize * analysis.scale, 10.0)
            let isSolidDot = only.fill >= 0.85 && only.aspect <= 1.5
            if only.dimension < minSingle || only.aspect > 5.5 || isSolidDot {
                return .rejected("白底里没有成块文字")
            }
        }
        let dimensions = sized.map(\.dimension).sorted(by: >)
        let glyphSize = dimensions[min(dimensions.count - 1, dimensions.count / 6)]
        if glyphSize < max(MangaTextRules.minimumBalloonGlyphSize * analysis.scale, 6.0) {
            return .rejected("白底里墨迹太细小，是背景")
        }
        let normalCount = sized.filter { $0.aspect <= 5.5 }.count
        let longLineCount = sized.filter { $0.aspect > 6.5 }.count
        if normalCount == 0 || longLineCount * 2 > sized.count {
            return .rejected("白底里主要是线条，是背景")
        }
        return .accepted(region)
    }

    /// Builds a locally contrast-stretched analysis window when a tap lands on a
    /// coloured or shaded caption box (brighter than dark black, darker than page white)
    /// that holds crisp dark lettering (e.g. orange/yellow narration boxes in colour comics).
    static func coloredBoxAnalysis(
        _ image: MangaGrayImage,
        x: Int,
        y: Int,
        whiteThreshold: UInt8
    ) -> MangaLocalAnalysis? {
        guard x >= 0, y >= 0, x < image.width, y < image.height else { return nil }
        let scale = Double(image.width) / MangaTextRules.referenceWidth
        let tapHalf = max(Int((MangaTextRules.tapWindowHalf * scale).rounded()), 6)
        let tapRect = MangaPixelRect(minX: x - tapHalf, minY: y - tapHalf, maxX: x + tapHalf, maxY: y + tapHalf)
        guard let clippedTap = tapRect.clipped(width: image.width, height: image.height) else { return nil }
        var tapHist = [Int](repeating: 0, count: 256)
        var tapCount = 0
        for oy in clippedTap.minY ... clippedTap.maxY {
            let row = oy * image.width
            for ox in clippedTap.minX ... clippedTap.maxX {
                tapHist[Int(image.pixels[row + ox])] += 1
                tapCount += 1
            }
        }
        guard tapCount > 0 else { return nil }
        let coreP85 = percentile(tapHist, count: tapCount, fraction: 0.85)
        // Must sit clearly between dark-background invert territory and regular white paper.
        guard coreP85 >= MangaTextRules.darkMean && coreP85 < Int(whiteThreshold) else { return nil }

        let sampleHalf = max(Int((MangaTextRules.coloredBoxSampleHalf * scale).rounded()), 36)
        let sampleRect = MangaPixelRect(
            minX: x - sampleHalf, minY: y - sampleHalf, maxX: x + sampleHalf, maxY: y + sampleHalf
        )
        guard let clippedSample = sampleRect.clipped(width: image.width, height: image.height) else { return nil }
        var sampleHist = [Int](repeating: 0, count: 256)
        var sampleCount = 0
        for oy in clippedSample.minY ... clippedSample.maxY {
            let row = oy * image.width
            for ox in clippedSample.minX ... clippedSample.maxX {
                sampleHist[Int(image.pixels[row + ox])] += 1
                sampleCount += 1
            }
        }
        guard sampleCount > 0 else { return nil }
        let boxInk = percentile(sampleHist, count: sampleCount, fraction: 0.08)
        let boxBg = min(coreP85, percentile(sampleHist, count: sampleCount, fraction: 0.85))
        guard boxBg - boxInk >= MangaTextRules.coloredBoxMinContrast else { return nil }

        let half = max(Int((MangaTextRules.coloredBoxWindowHalf * scale).rounded()), 100)
        let wx0 = max(x - half, 0)
        let wy0 = max(y - half, 0)
        let wx1 = min(x + half, image.width - 1)
        let wy1 = min(y + half, image.height - 1)
        let w = wx1 - wx0 + 1
        let h = wy1 - wy0 + 1
        guard w >= 24, h >= 24 else { return nil }

        let low = max(0, boxInk - 8)
        let high = min(255, max(low + 50, boxBg - 8))
        let span = Double(high - low)
        var stretched = MangaGrayImage(width: w, height: h, fill: 255)
        for ly in 0 ..< h {
            let srcRow = (wy0 + ly) * image.width + wx0
            let dstRow = ly * w
            for lx in 0 ..< w {
                let v = Int(image.pixels[srcRow + lx])
                if v >= high {
                    stretched.pixels[dstRow + lx] = 255
                } else if v <= low {
                    stretched.pixels[dstRow + lx] = 0
                } else {
                    stretched.pixels[dstRow + lx] = UInt8(((Double(v - low) / span) * 255.0).rounded())
                }
            }
        }
        return MangaLocalAnalysis(
            analysis: MangaPageAnalysis(image: stretched, pageWidth: image.width, pageHeight: image.height),
            offsetX: wx0,
            offsetY: wy0,
            tapX: x - wx0,
            tapY: y - wy0
        )
    }

    /// A dragged rectangle over a coloured or shaded box (darker than page
    /// white, lighter than ink): the rectangle and a small margin locally
    /// stretched to white paper and dark ink, so its lettering separates
    /// into glyphs instead of the whole box reading as one ink blob (2.2.3).
    /// Nil when the rectangle's background is already page white or there
    /// is too little contrast in it. `tapX`/`tapY` is the rectangle's centre.
    static func manualLocalAnalysis(
        _ image: MangaGrayImage,
        rect: MangaPixelRect,
        whiteThreshold: UInt8
    ) -> MangaLocalAnalysis? {
        guard let clipped = rect.clipped(width: image.width, height: image.height),
              clipped.width >= 8, clipped.height >= 8
        else { return nil }
        var histogram = [Int](repeating: 0, count: 256)
        var count = 0
        for y in clipped.minY ... clipped.maxY {
            let row = y * image.width
            for x in clipped.minX ... clipped.maxX {
                histogram[Int(image.pixels[row + x])] += 1
                count += 1
            }
        }
        // The box's own colour is its commonest shade (a box drawn a little
        // larger than the caption takes in some page white too); its ink
        // the darkest 2 per cent.
        var bins = [Int](repeating: 0, count: 32)
        for value in 0 ..< 256 { bins[value / 8] += histogram[value] }
        var modal = 0
        for bin in 1 ..< 32 where bins[bin] > bins[modal] { modal = bin }
        var weighted = 0
        for value in modal * 8 ..< modal * 8 + 8 { weighted += value * histogram[value] }
        let background = bins[modal] == 0 ? 255 : weighted / bins[modal]
        let ink = percentile(histogram, count: count, fraction: 0.02)
        guard background < Int(whiteThreshold),
              background >= MangaTextRules.darkMean,
              background - ink >= MangaTextRules.coloredBoxMinContrast
        else { return nil }
        let scale = Double(image.width) / MangaTextRules.referenceWidth
        let margin = max(Int((8 * scale).rounded()), 4)
        guard let window = clipped.expanded(by: margin).clipped(width: image.width, height: image.height) else {
            return nil
        }
        let low = max(0, ink - 8)
        let high = min(255, max(low + 50, background - 8))
        let span = Double(high - low)
        var stretched = MangaGrayImage(width: window.width, height: window.height, fill: 255)
        for ly in 0 ..< window.height {
            let sourceRow = (window.minY + ly) * image.width + window.minX
            let targetRow = ly * window.width
            for lx in 0 ..< window.width {
                let value = Int(image.pixels[sourceRow + lx])
                if value >= high {
                    stretched.pixels[targetRow + lx] = 255
                } else if value <= low {
                    stretched.pixels[targetRow + lx] = 0
                } else {
                    stretched.pixels[targetRow + lx] = UInt8(((Double(value - low) / span) * 255.0).rounded())
                }
            }
        }
        return MangaLocalAnalysis(
            analysis: MangaPageAnalysis(image: stretched, pageWidth: image.width, pageHeight: image.height),
            offsetX: window.minX,
            offsetY: window.minY,
            tapX: Int(clipped.centerX) - window.minX,
            tapY: Int(clipped.centerY) - window.minY
        )
    }

    /// A dragged rectangle read on a locally stretched copy, with where
    /// that copy sits on the page.
    struct ManualTarget {
        let location: MangaTextLocation
        let analysis: MangaPageAnalysis
        let offsetX: Int
        let offsetY: Int
    }

    /// The ink inside a dragged rectangle on a page that is not dark there:
    /// over a coloured caption read on a locally stretched copy
    /// (`manualLocalAnalysis`), otherwise on the page itself (2.2.3).
    static func manualTarget(
        in analysis: MangaPageAnalysis,
        rect: MangaPixelRect,
        detectsFurigana: Bool = true,
        allowsVertical: Bool = true
    ) -> ManualTarget? {
        if let local = manualLocalAnalysis(analysis.image, rect: rect, whiteThreshold: analysis.whiteThreshold),
           let location = manualSelection(
               in: local.analysis,
               rect: MangaPixelRect(
                   minX: rect.minX - local.offsetX,
                   minY: rect.minY - local.offsetY,
                   maxX: rect.maxX - local.offsetX,
                   maxY: rect.maxY - local.offsetY
               ),
               detectsFurigana: detectsFurigana,
               allowsVertical: allowsVertical
           )
        {
            return ManualTarget(location: location, analysis: local.analysis, offsetX: local.offsetX, offsetY: local.offsetY)
        }
        guard let location = manualSelection(
            in: analysis, rect: rect, detectsFurigana: detectsFurigana, allowsVertical: allowsVertical
        ) else { return nil }
        return ManualTarget(location: location, analysis: analysis, offsetX: 0, offsetY: 0)
    }

    /// About how many characters a block's lines hold, to tell a reading
    /// that covers the block from one that caught a word of it (2.2.3).
    /// Vertical and CJK lines count one per glyph along the line; Latin
    /// lines one per three quarters of their height across.
    static func expectedCharacters(lines: [MangaTextLine], layout: MangaGlyphLayout, latin: Bool) -> Int {
        var total = 0.0
        for line in lines {
            let rect = line.rect
            if latin {
                total += max(1, Double(rect.width) / max(0.75 * Double(rect.height), 1))
            } else {
                let along = layout.isVertical ? rect.height : rect.width
                total += max(1, Double(along) / max(layout.glyphSize, 1))
            }
        }
        return Int(total.rounded())
    }

    private static func percentile(_ histogram: [Int], count: Int, fraction: Double) -> Int {
        let target = Int(Double(count) * fraction)
        var acc = 0
        for value in 0 ..< 256 {
            acc += histogram[value]
            if acc >= target { return value }
        }
        return 255
    }

    /// Tries to seal a small 1–6 px break in a balloon's outline locally around
    /// a tap so slightly open balloons stay intact without affecting page scan.
    static func closedBalloonRegion(
        _ analysis: MangaPageAnalysis,
        x: Int,
        y: Int,
        threshold: UInt8? = nil
    ) -> MangaEnclosedRegion? {
        let whiteThreshold = threshold ?? analysis.whiteThreshold
        let half = max(analysis.scaled(MangaTextRules.closeWindowHalf), 120)
        let wx0 = max(x - half, 0)
        let wy0 = max(y - half, 0)
        let wx1 = min(x + half, analysis.width - 1)
        let wy1 = min(y + half, analysis.height - 1)
        let w = wx1 - wx0 + 1
        let h = wy1 - wy0 + 1
        guard w >= 12, h >= 12 else { return nil }

        let pageWidth = analysis.width
        var barrier = [Bool](repeating: false, count: w * h)
        for ly in 0 ..< h {
            let pageRow = (wy0 + ly) * pageWidth + wx0
            let localRow = ly * w
            for lx in 0 ..< w {
                barrier[localRow + lx] = analysis.image.pixels[pageRow + lx] < whiteThreshold
            }
        }

        let r1 = max(analysis.scaled(2.5), 2)
        let r2 = max(analysis.scaled(4.0), 3)
        let radii = r1 == r2 ? [r1] : [r1, r2]
        let tx = x - wx0
        let ty = y - wy0
        let search = max(analysis.scaled(MangaTextRules.tapWindowHalf), 6)

        for radius in radii {
            // Separable box dilation of `barrier` by `radius` in O(w * h).
            var horiz = [Bool](repeating: false, count: w * h)
            var rowPrefix = [Int](repeating: 0, count: w + 1)
            for ly in 0 ..< h {
                let row = ly * w
                rowPrefix[0] = 0
                for lx in 0 ..< w {
                    rowPrefix[lx + 1] = rowPrefix[lx] + (barrier[row + lx] ? 1 : 0)
                }
                for lx in 0 ..< w {
                    let a = max(0, lx - radius)
                    let b = min(w, lx + radius + 1)
                    horiz[row + lx] = rowPrefix[b] > rowPrefix[a]
                }
            }
            var closed = [Bool](repeating: false, count: w * h)
            var colPrefix = [Int](repeating: 0, count: h + 1)
            for lx in 0 ..< w {
                colPrefix[0] = 0
                for ly in 0 ..< h {
                    colPrefix[ly + 1] = colPrefix[ly] + (horiz[ly * w + lx] ? 1 : 0)
                }
                for ly in 0 ..< h {
                    let a = max(0, ly - radius)
                    let b = min(h, ly + radius + 1)
                    closed[ly * w + lx] = colPrefix[b] > colPrefix[a]
                }
            }

            var seedX = -1
            var seedY = -1
            if !closed[ty * w + tx] {
                seedX = tx
                seedY = ty
            } else {
                var bestDist = Int.max
                let sy0 = max(0, ty - search)
                let sy1 = min(h - 1, ty + search)
                let sx0 = max(0, tx - search)
                let sx1 = min(w - 1, tx + search)
                for ly in sy0 ... sy1 {
                    let dy = ly - ty
                    for lx in sx0 ... sx1 where !closed[ly * w + lx] {
                        let dx = lx - tx
                        let d2 = dx * dx + dy * dy
                        if d2 < bestDist {
                            bestDist = d2
                            seedX = lx
                            seedY = ly
                        }
                    }
                }
            }
            guard seedX >= 0 else { continue }

            // 4-connected flood inside `!closed`.
            var dist = [Int](repeating: -1, count: w * h)
            var queue: [Int] = []
            queue.reserveCapacity(4096)
            let startIdx = seedY * w + seedX
            dist[startIdx] = 0
            queue.append(startIdx)
            var head = 0
            var touchesWindow = false
            while head < queue.count {
                let idx = queue[head]
                head += 1
                let lx = idx % w
                let ly = idx / w
                if lx == 0 || ly == 0 || lx == w - 1 || ly == h - 1 {
                    touchesWindow = true
                    break
                }
                let n1 = idx - 1
                if !closed[n1] && dist[n1] < 0 { dist[n1] = 0; queue.append(n1) }
                let n2 = idx + 1
                if !closed[n2] && dist[n2] < 0 { dist[n2] = 0; queue.append(n2) }
                let n3 = idx - w
                if !closed[n3] && dist[n3] < 0 { dist[n3] = 0; queue.append(n3) }
                let n4 = idx + w
                if !closed[n4] && dist[n4] < 0 { dist[n4] = 0; queue.append(n4) }
            }
            if touchesWindow || queue.isEmpty { continue }

            // Expand `core` up to `radius` steps strictly through original white pixels
            // so the original balloon wall is restored without ever jumping over ink strokes.
            head = 0
            while head < queue.count {
                let idx = queue[head]
                head += 1
                let d = dist[idx]
                if d >= radius { continue }
                let lx = idx % w
                let ly = idx / w
                let nextD = d + 1
                if lx > 0 {
                    let n = idx - 1
                    if dist[n] < 0 && !barrier[n] { dist[n] = nextD; queue.append(n) }
                }
                if lx < w - 1 {
                    let n = idx + 1
                    if dist[n] < 0 && !barrier[n] { dist[n] = nextD; queue.append(n) }
                }
                if ly > 0 {
                    let n = idx - w
                    if dist[n] < 0 && !barrier[n] { dist[n] = nextD; queue.append(n) }
                }
                if ly < h - 1 {
                    let n = idx + w
                    if dist[n] < 0 && !barrier[n] { dist[n] = nextD; queue.append(n) }
                }
            }

            var minX = Int.max
            var minY = Int.max
            var maxX = -1
            var maxY = -1
            var whiteArea = 0
            for idx in queue {
                let px = wx0 + idx % w
                let py = wy0 + idx / w
                whiteArea += 1
                if px < minX { minX = px }
                if px > maxX { maxX = px }
                if py < minY { minY = py }
                if py > maxY { maxY = py }
            }
            if whiteArea == 0 || minX == 0 || minY == 0 || maxX == analysis.width - 1 || maxY == analysis.height - 1 {
                continue
            }

            let rx0 = max(minX - 1, 0)
            let ry0 = max(minY - 1, 0)
            let rx1 = min(maxX + 1, analysis.width - 1)
            let ry1 = min(maxY + 1, analysis.height - 1)
            let region = buildRegionFromBounds(
                analysis, label: -1, whiteArea: whiteArea,
                x0: rx0, y0: ry0, x1: rx1, y1: ry1
            ) { px, py in
                let lx = px - wx0
                let ly = py - wy0
                return lx >= 0 && lx < w && ly >= 0 && ly < h && dist[ly * w + lx] >= 0
            }
            if case let .accepted(valid) = validateRegion(analysis, region: region, blobArea: whiteArea) {
                return valid
            }
        }
        return nil
    }

    /// The white area `label` and everything its outline encloses.
    static func buildRegion(_ analysis: MangaPageAnalysis, label: Int32) -> MangaEnclosedRegion {
        let blob = analysis.whiteBlobs[Int(label)]
        let x0 = max(blob.minX - 1, 0)
        let y0 = max(blob.minY - 1, 0)
        let x1 = min(blob.maxX + 1, analysis.width - 1)
        let y1 = min(blob.maxY + 1, analysis.height - 1)
        let pageWidth = analysis.width
        return buildRegionFromBounds(
            analysis, label: label, whiteArea: blob.area,
            x0: x0, y0: y0, x1: x1, y1: y1
        ) { px, py in
            analysis.whiteLabels[py * pageWidth + px] == label
        }
    }

    private static func buildRegionFromBounds(
        _ analysis: MangaPageAnalysis,
        label: Int32,
        whiteArea: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        isWhite: (Int, Int) -> Bool
    ) -> MangaEnclosedRegion {
        let pageWidth = analysis.width
        let width = x1 - x0 + 1
        let height = y1 - y0 + 1
        // 0 enclosed, 1 the white area itself, 2 outside.
        var state = [UInt8](repeating: 0, count: width * height)
        for y in 0 ..< height {
            for x in 0 ..< width where isWhite(x0 + x, y0 + y) {
                state[y * width + x] = 1
            }
        }
        var stack: [Int] = []
        func push(_ index: Int) {
            if state[index] == 0 {
                state[index] = 2
                stack.append(index)
            }
        }
        for x in 0 ..< width {
            push(x)
            push((height - 1) * width + x)
        }
        for y in 0 ..< height {
            push(y * width)
            push(y * width + width - 1)
        }
        while let index = stack.popLast() {
            let x = index % width
            let y = index / width
            if x > 0 { push(index - 1) }
            if x < width - 1 { push(index + 1) }
            if y > 0 { push(index - width) }
            if y < height - 1 { push(index + width) }
        }
        var enclosed = [Bool](repeating: false, count: width * height)
        var enclosedArea = 0
        var nestedWhite = 0
        var inkArea = 0
        var ids = Set<Int32>()
        for y in 0 ..< height {
            for x in 0 ..< width where state[y * width + x] == 0 {
                enclosed[y * width + x] = true
                enclosedArea += 1
                let pageIndex = (y0 + y) * pageWidth + x0 + x
                if analysis.image.pixels[pageIndex] >= analysis.whiteThreshold {
                    nestedWhite += 1
                }
                let id = analysis.inkLabels[pageIndex]
                if id != 0 {
                    ids.insert(id)
                    inkArea += 1
                }
            }
        }
        return MangaEnclosedRegion(
            label: label,
            bounds: MangaPixelRect(minX: x0, minY: y0, maxX: x1, maxY: y1),
            enclosed: enclosed,
            whiteArea: whiteArea,
            enclosedArea: enclosedArea,
            nestedWhite: nestedWhite,
            inkArea: inkArea,
            inkIDs: ids.sorted()
        )
    }

    /// The lines of a located block in reading order: columns right to left
    /// for vertical text, rows top to bottom for horizontal. A glyph
    /// (furigana left out) within a glyph size of the nearest line centre
    /// belongs to that line. One further off joins it only when it is at
    /// most two glyph sizes from the centre and lies along the line within
    /// the span of its near glyphs, half a glyph size either way: a mark
    /// set beside a column (a vertical ！？) belongs to it, so the selection
    /// and the line's own reading cover it (2.5.0), while a stray speck
    /// further off or past the line's ends is left out and does not
    /// stretch the line's box (2.5.0 review).
    static func textLines(_ analysis: MangaPageAnalysis, location: MangaTextLocation) -> [MangaTextLine] {
        let layout = location.layout
        let glyphs = location.glyphIDs.filter { analysis.inkBlobs[Int($0)].area >= 2 }
        guard !glyphs.isEmpty else { return [] }
        let centers = layout.isVertical ? layout.lineCenters.sorted(by: >) : layout.lineCenters.sorted()
        guard !centers.isEmpty else {
            guard let rect = analysis.bounds(of: glyphs) else { return [] }
            return [MangaTextLine(rect: rect, glyphIDs: glyphs)]
        }
        // Without a glyph size every glyph goes to its nearest line.
        let size = layout.glyphSize > 0 ? layout.glyphSize : .infinity
        var members = [[Int32]](repeating: [], count: centers.count)
        var far: [(id: Int32, line: Int, distance: Double)] = []
        for id in glyphs {
            let blob = analysis.inkBlobs[Int(id)]
            let position = layout.isVertical ? blob.centerX : blob.centerY
            var best = 0
            var bestDistance = Double.infinity
            for (index, center) in centers.enumerated() {
                let distance = abs(position - center)
                if distance < bestDistance {
                    bestDistance = distance
                    best = index
                }
            }
            if bestDistance <= size {
                members[best].append(id)
            } else {
                far.append((id, best, bestDistance))
            }
        }
        // The span of each line along its direction, from its near glyphs.
        let spans: [(low: Int, high: Int)?] = members.map { ids in
            guard let rect = analysis.bounds(of: ids) else { return nil }
            return layout.isVertical ? (rect.minY, rect.maxY) : (rect.minX, rect.maxX)
        }
        for item in far where item.distance <= 2 * size {
            guard let span = spans[item.line] else { continue }
            let blob = analysis.inkBlobs[Int(item.id)]
            let low = Double(layout.isVertical ? blob.minY : blob.minX)
            let high = Double(layout.isVertical ? blob.maxY : blob.maxX)
            if low >= Double(span.low) - 0.5 * size, high <= Double(span.high) + 0.5 * size {
                members[item.line].append(item.id)
            }
        }
        return members.compactMap { ids in
            guard let rect = analysis.bounds(of: ids) else { return nil }
            return MangaTextLine(rect: rect, glyphIDs: ids.sorted())
        }
    }

    /// What a long press selects and a handle snaps to (2.2.3 §7), in
    /// reading order: words for Latin text in rows, lines (columns for
    /// vertical text) otherwise. Character-level pieces are not offered.
    static func selectionSegments(
        _ analysis: MangaPageAnalysis,
        location: MangaTextLocation,
        latin: Bool
    ) -> [MangaTextLine] {
        let lines = textLines(analysis, location: location)
        guard latin, !location.layout.isVertical else { return lines }
        var segments: [MangaTextLine] = []
        for line in lines {
            let blobs = line.glyphIDs
                .map { (id: $0, blob: analysis.inkBlobs[Int($0)]) }
                .sorted { $0.blob.minX != $1.blob.minX ? $0.blob.minX < $1.blob.minX : $0.id < $1.id }
            let heights = blobs.map(\.blob.height).sorted()
            guard !heights.isEmpty else { continue }
            let letterHeight = Double(heights[heights.count / 2])
            let gap = MangaTextRules.selectionWordGap * letterHeight
            var word: [Int32] = []
            var right = Int.min
            for item in blobs {
                if !word.isEmpty, Double(item.blob.minX - right - 1) > gap {
                    if let rect = analysis.bounds(of: word) {
                        segments.append(MangaTextLine(rect: rect, glyphIDs: word.sorted()))
                    }
                    word = []
                    right = Int.min
                }
                word.append(item.id)
                right = max(right, item.blob.maxX)
            }
            if let rect = analysis.bounds(of: word) {
                segments.append(MangaTextLine(rect: rect, glyphIDs: word.sorted()))
            }
        }
        return segments
    }

    /// The segment under a point: one whose box holds it, else the nearest
    /// within `reach` pixels; nil when none is that close.
    static func segmentIndex(_ segments: [MangaTextLine], x: Int, y: Int, reach: Double) -> Int? {
        var best: Int?
        var bestDistance = Double.infinity
        for (index, segment) in segments.enumerated() {
            let rect = segment.rect
            let dx = Double(max(0, max(rect.minX - x, x - rect.maxX)))
            let dy = Double(max(0, max(rect.minY - y, y - rect.maxY)))
            let distance = (dx * dx + dy * dy).squareRoot()
            if distance < bestDistance {
                bestDistance = distance
                best = index
            }
        }
        return bestDistance <= reach ? best : nil
    }

    /// Sorted values grouped where neighbours are more than `gap` apart.
    static func clusterGroups(_ values: [Double], gap: Double) -> [[Double]] {
        var groups: [[Double]] = []
        var current: [Double] = []
        for value in values.sorted() {
            if let last = current.last, value - last > gap {
                groups.append(current)
                current = []
            }
            current.append(value)
        }
        if !current.isEmpty {
            groups.append(current)
        }
        return groups
    }

    /// Sorted values grouped where neighbours are more than `gap` apart; the group means.
    static func clusterMeans(_ values: [Double], gap: Double) -> [Double] {
        clusterGroups(values, gap: gap).map { $0.reduce(0, +) / Double($0.count) }
    }

    /// Glyph size, writing direction, and which blobs are furigana: small blobs
    /// just outside a column (to its right) or a row (above it), while small
    /// parts of real glyphs stay inside it.
    static func analyzeGlyphs(
        _ analysis: MangaPageAnalysis,
        ids: [Int32],
        detectsFurigana: Bool,
        allowsVertical: Bool = true,
        forcesVertical: Bool = false
    ) -> MangaGlyphLayout {
        let all = ids.map { ($0, analysis.inkBlobs[Int($0)]) }
        let sized = all.filter { $0.1.area >= 4 }
        guard !sized.isEmpty else { return MangaGlyphLayout() }
        let size = glyphSize(of: sized.map(\.1))
        let large = sized.filter { $0.1.dimension >= 0.7 * size }
        let colGroups = clusterGroups(large.map(\.1.centerX), gap: 0.6 * size)
        let rowGroups = clusterGroups(large.map(\.1.centerY), gap: 0.6 * size)
        var columns = colGroups.map { $0.reduce(0, +) / Double($0.count) }
        var rows = rowGroups.map { $0.reduce(0, +) / Double($0.count) }
        let isVertical: Bool
        if !allowsVertical {
            isVertical = false
        } else if forcesVertical || large.count <= 1 {
            // 2.7.0: a scanned PDF page already judged vertical as a whole
            // (`PDFVerticalColumnReader`) takes its columns and furigana
            // by the rules below without judging the direction again.
            isVertical = true
        } else {
            let minX = large.map(\.1.minX).min() ?? 0
            let maxX = large.map(\.1.maxX).max() ?? 0
            let minY = large.map(\.1.minY).min() ?? 0
            let maxY = large.map(\.1.maxY).max() ?? 0
            let boxW = Double(max(maxX - minX + 1, 1))
            let boxH = Double(max(maxY - minY + 1, 1))

            // Multi-line horizontal text often smears its staggered X centres into one wide
            // column while keeping tight row bands (and vice versa for staggered vertical columns).
            let maxColSpread = colGroups.map { ($0.last ?? 0) - ($0.first ?? 0) }.max() ?? 0
            let maxRowSpread = rowGroups.map { ($0.last ?? 0) - ($0.first ?? 0) }.max() ?? 0
            let colsClean = maxColSpread <= 1.35 * size
            let rowsClean = maxRowSpread <= 1.35 * size
            if rowsClean && !colsClean && rowGroups.count >= 2 && boxW >= boxH * 0.85 {
                isVertical = false
            } else if colsClean && !rowsClean && colGroups.count >= 2 && boxH >= boxW * 0.85 {
                isVertical = true
            } else {
                // Count distinct-character neighbours along each axis; require centre separation
                // >= 0.75 * size so left/right radicals of one kanji never vote as horizontal lines.
                var horizontalScore = 0
                var verticalScore = 0
                for i in 0 ..< large.count {
                    let a = large[i].1
                    var hasH = false
                    var hasV = false
                    for j in 0 ..< large.count where i != j {
                        let b = large[j].1
                        let (dx, dy) = a.gaps(to: b)
                        let centerDX = abs(a.centerX - b.centerX)
                        let centerDY = abs(a.centerY - b.centerY)
                        if !hasH && centerDY <= 0.45 * size && centerDX >= 0.75 * size && Double(dx) <= 0.65 * size {
                            hasH = true
                        }
                        if !hasV && centerDX <= 0.45 * size && centerDY >= 0.75 * size && Double(dy) <= 0.65 * size {
                            hasV = true
                        }
                        if hasH && hasV { break }
                    }
                    if hasH { horizontalScore += 1 }
                    if hasV { verticalScore += 1 }
                }
                if horizontalScore >= 2 && horizontalScore * 4 > verticalScore * 5 {
                    isVertical = false
                } else if verticalScore >= 2 && verticalScore * 4 > horizontalScore * 5 {
                    isVertical = true
                } else if boxH >= boxW * 1.4 && large.count >= 4 {
                    isVertical = true
                } else if boxW >= boxH * 1.4 && large.count >= 4 {
                    isVertical = false
                } else {
                    isVertical = columns.count <= rows.count
                }
            }
        }
        // Tightly spaced vertical columns (e.g. vintage scans) can smear across the 0.6 * size gap
        // when split kanji radicals bridge adjacent columns; refine column centres with tighter gap.
        if isVertical {
            let maxColSpread = colGroups.map { ($0.last ?? 0) - ($0.first ?? 0) }.max() ?? 0
            if maxColSpread > 1.35 * size {
                let fullGlyphXs = large
                    .filter { Double($0.1.width) >= 0.45 * size }
                    .map(\.1.centerX)
                let refined = clusterMeans(fullGlyphXs.isEmpty ? large.map(\.1.centerX) : fullGlyphXs, gap: 0.42 * size)
                if refined.count > columns.count {
                    columns = refined
                }
            }
        } else {
            let maxRowSpread = rowGroups.map { ($0.last ?? 0) - ($0.first ?? 0) }.max() ?? 0
            if maxRowSpread > 1.35 * size {
                let fullGlyphYs = large
                    .filter { Double($0.1.height) >= 0.45 * size }
                    .map(\.1.centerY)
                let refined = clusterMeans(fullGlyphYs.isEmpty ? large.map(\.1.centerY) : fullGlyphYs, gap: 0.42 * size)
                if refined.count > rows.count {
                    rows = refined
                }
            }
        }
        var layout = MangaGlyphLayout()
        layout.glyphSize = size
        layout.isVertical = isVertical
        layout.lineCenters = layout.isVertical ? columns : rows
        guard detectsFurigana else { return layout }
        for (id, blob) in all where blob.dimension < 0.7 * size {
            if layout.isVertical {
                let center = blob.centerX
                if columns.contains(where: { abs(center - $0) <= 0.56 * size }) { continue }
                if columns.contains(where: { center - $0 > 0.56 * size && center - $0 <= 1.1 * size }) {
                    layout.furiganaIDs.insert(id)
                }
            } else {
                let center = blob.centerY
                if rows.contains(where: { abs(center - $0) <= 0.56 * size }) { continue }
                if rows.contains(where: { $0 - center > 0.56 * size && $0 - center <= 1.1 * size }) {
                    layout.furiganaIDs.insert(id)
                }
            }
        }
        return layout
    }

    /// The glyph size of a block's blobs (those of area 4 or more): the
    /// dimension a sixth of the way down from the longest (2.2.0).
    /// 2.9.0: a line (`aspect` over `glyphLineAspect`) longer than
    /// `glyphLineLength` times the glyphs' own size is left out, as a
    /// two-em dash (あの——) or a rule is no glyph and made a two-kana
    /// balloon's glyphs look half their size. The glyphs' own size is the
    /// same sixth taken over the blobs that are not lines and at least
    /// `glyphShapeFloor` of the longest of those (an ellipsis's dots do not
    /// set it). When there are none, or their size is under `glyphBaseFloor`
    /// of the longest blob (!! is two strokes and two dots), every blob
    /// counts, as before; so does a block with more than
    /// `glyphLineMaximumCount` such lines (hatching, not a dash), with one
    /// longer than `glyphLineMaximumLength` times the glyphs' size, or with
    /// one that does not run on from a glyph or dot of its line (centred
    /// within `glyphLineOffset` of the glyphs' size across, at most that size
    /// away along: a panel or door edge beside a small balloon is neither),
    /// and a block without one keeps its size.
    static func glyphSize(of blobs: [MangaBlob]) -> Double {
        func sixth(_ values: [Double]) -> Double {
            let sorted = values.sorted(by: >)
            return sorted[min(sorted.count - 1, sorted.count / 6)]
        }
        let all = blobs.map(\.dimension)
        let shapes = blobs.filter { $0.aspect <= MangaTextRules.glyphLineAspect }
        guard let longestShape = shapes.map(\.dimension).max(), let longest = all.max() else { return sixth(all) }
        let base = sixth(shapes.filter { $0.dimension >= MangaTextRules.glyphShapeFloor * longestShape }.map(\.dimension))
        guard base >= MangaTextRules.glyphBaseFloor * longest else { return sixth(all) }
        let isLine = { (blob: MangaBlob) in
            blob.aspect > MangaTextRules.glyphLineAspect && blob.dimension > MangaTextRules.glyphLineLength * base
        }
        let lines = blobs.filter(isLine)
        let others = blobs.filter { !isLine($0) }
        // A dash runs on from a glyph or a dot of its own line: centred on
        // it across, at most a glyph from it along.
        func continuesText(_ line: MangaBlob) -> Bool {
            let vertical = line.height >= line.width
            return others.contains { blob in
                let gap = blob.gaps(to: line)
                return vertical
                    ? abs(blob.centerX - line.centerX) <= MangaTextRules.glyphLineOffset * base && Double(gap.dy) <= base
                    : abs(blob.centerY - line.centerY) <= MangaTextRules.glyphLineOffset * base && Double(gap.dx) <= base
            }
        }
        guard !lines.isEmpty, lines.count <= MangaTextRules.glyphLineMaximumCount,
              lines.allSatisfy({ $0.dimension <= MangaTextRules.glyphLineMaximumLength * base && continuesText($0) })
        else { return sixth(all) }
        return sixth(others.map(\.dimension))
    }

    /// Which way a free-text cluster may also join across a wide gap (a
    /// full-width space) once its direction is known.
    private enum WideAxis { case none, horizontal, vertical, both }

    /// Text with no balloon around it: start from the glyph-sized blobs under
    /// the finger and keep adding neighbours of similar size. Outlines, long
    /// lines and screentone dots stay out. Returns the ids sorted.
    ///
    /// 2.2.3: two passes. The first joins only close neighbours, a gap of up
    /// to 0.8 glyph across or along a line; the second, once the cluster's
    /// direction is known, also joins up to 1.5 glyphs along the line (a
    /// full-width space) but still only 0.8 across it, so a second word or
    /// balloon a line and more away stays apart. When the glyphs under the
    /// finger sit on plain paper, a neighbour must sit on paper too, and a
    /// run of drawn or coloured background between two glyphs is a barrier:
    /// the cluster neither leaks into the drawing around a borderless
    /// balloon nor across to the next balloon.
    static func freeTextCluster(
        _ analysis: MangaPageAnalysis,
        x tapX: Int,
        y tapY: Int,
        allowsVertical: Bool = true
    ) -> [Int32] {
        let pageWidth = Double(analysis.pageWidth)
        let pageHeight = Double(analysis.pageHeight)
        let seedRadius = Int(0.045 * pageWidth)
        let reach = Int(0.45 * pageWidth)
        let maxClusterWidth = Int((MangaTextRules.freeTextMaxWidthShare * pageWidth).rounded())
        let maxClusterHeight = Int((MangaTextRules.freeTextMaxHeightShare * pageHeight).rounded())
        let maxClusterArea = MangaTextRules.freeTextMaxAreaShare * pageWidth * pageHeight
        var near: [(Int32, MangaBlob)] = []
        for (index, blob) in analysis.inkBlobs.enumerated() where index > 0 {
            if blob.area < 4 || blob.dimension > 0.2 * pageWidth { continue }
            if blob.maxX < tapX - reach || blob.minX > tapX + reach
                || blob.maxY < tapY - reach || blob.minY > tapY + reach { continue }
            near.append((Int32(index), blob))
        }
        func glyphLike(_ blob: MangaBlob) -> Bool {
            blob.fill >= 0.1 && blob.aspect <= 6
                && !(blob.fill >= 0.88 && blob.aspect <= 2.5
                    && Double(min(blob.width, blob.height)) >= 0.007 * pageWidth)
        }
        // Horizontal-only text (English) is measured by its height: brush
        // lettering often runs several letters into one blob, whose width
        // says nothing about the size of a letter (2.2.3).
        func extent(_ blob: MangaBlob) -> Double {
            allowsVertical ? blob.dimension : Double(blob.height)
        }
        func distance(_ blob: MangaBlob) -> Int {
            max(0, max(blob.minX - tapX, tapX - blob.maxX), max(blob.minY - tapY, tapY - blob.maxY))
        }
        var seeds = near.filter { glyphLike($0.1) && distance($0.1) <= max(Int(0.012 * pageWidth), 6) }
        if seeds.isEmpty {
            seeds = Array(
                near.filter { glyphLike($0.1) && distance($0.1) <= seedRadius }
                    .sorted { distance($0.1) != distance($1.1) ? distance($0.1) < distance($1.1) : $0.0 < $1.0 }
                    .prefix(3)
            )
        }
        guard let size = seeds.map({ extent($0.1) }).max(), size >= 6 else { return [] }
        // The share of paper around a blob: pixels within 0.2 glyph of its
        // box that are not ink, and of those the ones at paper white.
        var ringCache: [Int32: Double] = [:]
        func paperAround(_ id: Int32, _ blob: MangaBlob) -> Double {
            if let cached = ringCache[id] { return cached }
            let r = max(2, Int(0.2 * size))
            let x0 = max(blob.minX - r, 0)
            let x1 = min(blob.maxX + r, analysis.width - 1)
            let y0 = max(blob.minY - r, 0)
            let y1 = min(blob.maxY + r, analysis.height - 1)
            var paper = 0
            var total = 0
            for y in y0 ... y1 {
                let row = y * analysis.width
                for x in x0 ... x1 {
                    if x >= blob.minX && x <= blob.maxX && y >= blob.minY && y <= blob.maxY { continue }
                    let value = analysis.image.pixels[row + x]
                    if value < analysis.inkThreshold { continue }
                    total += 1
                    if value >= analysis.whiteThreshold { paper += 1 }
                }
            }
            let share = total == 0 ? 1.0 : Double(paper) / Double(total)
            ringCache[id] = share
            return share
        }
        let onPaper = seeds.map { paperAround($0.0, $0.1) }.max() ?? 0 >= MangaTextRules.freeTextPaperSeedShare
        func hasBarrierBetween(_ aID: Int32, _ a: MangaBlob, _ bID: Int32, _ b: MangaBlob) -> Bool {
            let x0 = a.centerX, y0 = a.centerY
            let x1 = b.centerX, y1 = b.centerY
            let steps = max(Int(abs(x1 - x0).rounded()), Int(abs(y1 - y0).rounded()))
            guard steps > 1 else { return false }
            let maxX = analysis.width - 1
            let maxY = analysis.height - 1
            let lineBarrierDim = max(2.2 * size, 0.08 * pageWidth)
            let backgroundRunLimit = max(3, Int(MangaTextRules.freeTextBackgroundRun * size))
            var run = 0
            for step in 1 ..< steps {
                let t = Double(step) / Double(steps)
                let sx = min(max(Int((x0 + (x1 - x0) * t).rounded()), 0), maxX)
                let sy = min(max(Int((y0 + (y1 - y0) * t).rounded()), 0), maxY)
                let index = sy * analysis.width + sx
                let id = analysis.inkLabels[index]
                if id == aID || id == bID {
                    run = 0
                    continue
                }
                if id != 0 {
                    let obstacle = analysis.inkBlobs[Int(id)]
                    if obstacle.dimension > 0.2 * pageWidth {
                        return true
                    }
                    // Balloon outlines, panel borders and long drawing strokes act as barriers too.
                    if obstacle.dimension > lineBarrierDim && !glyphLike(obstacle) {
                        return true
                    }
                }
                guard onPaper else { continue }
                // On paper, glyphs in between are fine; drawn or coloured
                // background in between is not.
                if analysis.image.pixels[index] >= analysis.whiteThreshold {
                    run = 0
                    continue
                }
                if id != 0 {
                    let obstacle = analysis.inkBlobs[Int(id)]
                    if glyphLike(obstacle) && extent(obstacle) <= 1.7 * size {
                        run = 0
                        continue
                    }
                }
                run += 1
                if run >= backgroundRunLimit {
                    return true
                }
            }
            return false
        }
        func joins(_ aID: Int32, _ a: MangaBlob, _ bID: Int32, _ b: MangaBlob, _ wide: WideAxis) -> Bool {
            let (dx, dy) = a.gaps(to: b)
            if Double(max(dx, dy)) <= 0.35 * size { return true }
            if Double(max(dx, dy)) <= 0.5 * size { return !hasBarrierBetween(aID, a, bID, b) }
            // Parts of a glyph (a radical, a dakuten) and punctuation join
            // only next to one; a wider gap is crossed by glyphs alone.
            let smallest = MangaTextRules.freeTextSmallestBridge * size
            if extent(a) < smallest || extent(b) < smallest { return false }
            let close = MangaTextRules.freeTextLineGap
            let along = MangaTextRules.freeTextWordGap
            if abs(a.centerX - b.centerX) <= 0.55 * size {
                let limit = wide == .vertical || wide == .both ? along : close
                if Double(dy) <= limit * size && !hasBarrierBetween(aID, a, bID, b) { return true }
            }
            if abs(a.centerY - b.centerY) <= 0.55 * size {
                let limit = wide == .horizontal || wide == .both ? along : close
                if Double(dx) <= limit * size && !hasBarrierBetween(aID, a, bID, b) { return true }
            }
            return false
        }
        var cluster = seeds.filter { extent($0.1) >= 0.2 * size }
        guard !cluster.isEmpty else { return [] }
        var clusterMinX = cluster.map(\.1.minX).min()!
        var clusterMinY = cluster.map(\.1.minY).min()!
        var clusterMaxX = cluster.map(\.1.maxX).max()!
        var clusterMaxY = cluster.map(\.1.maxY).max()!
        var members = Set(cluster.map(\.0))
        var rest = near.filter { candidate in
            glyphLike(candidate.1) && extent(candidate.1) >= 0.2 * size
                && extent(candidate.1) <= 1.7 * size && !members.contains(candidate.0)
                && (!onPaper || paperAround(candidate.0, candidate.1) >= MangaTextRules.freeTextPaperNeighbourShare)
        }.sorted { distance($0.1) != distance($1.1) ? distance($0.1) < distance($1.1) : $0.0 < $1.0 }
        func grow(_ wide: WideAxis) {
            var changed = true
            var rounds = 0
            while changed && rounds < 40 {
                changed = false
                rounds += 1
                var index = 0
                while index < rest.count {
                    let candidate = rest[index]
                    let candMinX = min(clusterMinX, candidate.1.minX)
                    let candMinY = min(clusterMinY, candidate.1.minY)
                    let candMaxX = max(clusterMaxX, candidate.1.maxX)
                    let candMaxY = max(clusterMaxY, candidate.1.maxY)
                    let candW = candMaxX - candMinX + 1
                    let candH = candMaxY - candMinY + 1
                    if candW <= maxClusterWidth
                        && candH <= maxClusterHeight
                        && Double(candW * candH) <= maxClusterArea
                        && cluster.contains(where: { joins($0.0, $0.1, candidate.0, candidate.1, wide) })
                    {
                        let joined = rest.remove(at: index)
                        cluster.append(joined)
                        members.insert(joined.0)
                        clusterMinX = candMinX
                        clusterMinY = candMinY
                        clusterMaxX = candMaxX
                        clusterMaxY = candMaxY
                        changed = true
                    } else {
                        index += 1
                    }
                }
            }
        }
        grow(.none)
        // The direction the first pass found decides which way a full-width
        // space may be crossed; one glyph alone does not tell.
        let large = cluster.filter { extent($0.1) >= 0.7 * size }
        let wide: WideAxis
        if !allowsVertical {
            wide = .horizontal
        } else if large.count >= 2 {
            let layout = analyzeGlyphs(analysis, ids: cluster.map(\.0), detectsFurigana: false, allowsVertical: true)
            wide = layout.isVertical ? .vertical : .horizontal
        } else {
            wide = .both
        }
        grow(wide)
        guard !cluster.isEmpty else { return [] }
        // Punctuation, long-vowel bars and dots that lie inside the block.
        let margin = Int(0.15 * size)
        let box = MangaPixelRect(
            minX: cluster.map(\.1.minX).min()! - margin,
            minY: cluster.map(\.1.minY).min()! - margin,
            maxX: cluster.map(\.1.maxX).max()! + margin,
            maxY: cluster.map(\.1.maxY).max()! + margin
        )
        // 2.2.3: only next to a member or to punctuation already taken (the
        // dots of an ellipsis), so the glyphs of another block that merely
        // fall inside the box (a narration column beside a drawn sound)
        // stay out.
        var extras: [(Int32, MangaBlob)] = []
        var pending = near.filter { candidate in
            box.contains(x: Int(candidate.1.centerX), y: Int(candidate.1.centerY))
                && extent(candidate.1) <= 1.0 * size && !members.contains(candidate.0)
        }
        var added = true
        while added {
            added = false
            var index = 0
            while index < pending.count {
                let candidate = pending[index]
                let adjacent = (cluster + extras).contains { member in
                    let (dx, dy) = member.1.gaps(to: candidate.1)
                    return Double(max(dx, dy)) <= 0.5 * size
                }
                if adjacent {
                    extras.append(pending.remove(at: index))
                    added = true
                } else {
                    index += 1
                }
            }
        }
        // More than that is screentone, not punctuation.
        if extras.count <= cluster.count * 4 {
            cluster += extras
        }
        return cluster.map(\.0).sorted()
    }
}

/// The pictures handed to the recogniser: the block on a clean white card.
enum MangaTextCrops {
    /// Stretch only the tone range inside this caption. The margin is white,
    /// so no pixels from adjacent text or the panel edge enter the OCR crop.
    static func fadedCaption(_ image: MangaGrayImage) -> MangaGrayImage? {
        guard (64...600_000).contains(image.pixels.count) else { return nil }
        var histogram = [Int](repeating: 0, count: 256)
        for pixel in image.pixels { histogram[Int(pixel)] += 1 }
        func percentile(_ percent: Int) -> Int {
            let count = (image.pixels.count * percent + 99) / 100
            var sum = 0
            for (level, frequency) in histogram.enumerated() {
                sum += frequency
                if sum >= count { return level }
            }
            return 255
        }
        let ink = percentile(2), paper = percentile(75)
        guard paper >= Int(MangaTextRules.paperWhiteAutoMin),
              paper < Int(MangaTextRules.paperWhiteAutoThreshold),
              (24...132).contains(paper - ink) else { return nil }
        let span = paper - 6 - ink
        let lut = (0...255).map { UInt8(clamping: ($0 - ink) * 255 / span) }
        let margin = min(28, max(6, min(image.width, image.height) / 4))
        var out = MangaGrayImage(width: image.width + 2 * margin, height: image.height + 2 * margin, fill: 255)
        for y in 0..<image.height {
            let row = (y + margin) * out.width + margin
            for x in 0..<image.width {
                out.pixels[row + x] = lut[Int(image.pixels[y * image.width + x])]
            }
        }
        return out
    }

    /// A balloon's own content on white, furigana wiped with a small rim
    /// for their soft edges.
    static func enclosed(
        _ analysis: MangaPageAnalysis,
        location: MangaTextLocation,
        wipesFurigana: Bool = true,
        padding: Int = 24
    ) -> MangaGrayImage? {
        guard let region = location.region else { return nil }
        let bounds = region.bounds
        var out = MangaGrayImage(width: bounds.width + padding * 2, height: bounds.height + padding * 2, fill: 255)
        for y in 0 ..< bounds.height {
            for x in 0 ..< bounds.width where region.enclosed[y * bounds.width + x] {
                out.pixels[(y + padding) * out.width + x + padding] =
                    analysis.normalizedPixel(analysis.image.pixels[(bounds.minY + y) * analysis.width + bounds.minX + x])
            }
        }
        let furigana = location.layout.furiganaIDs
        if wipesFurigana, !furigana.isEmpty {
            let rim = rimWidth(analysis)
            for y in 0 ..< bounds.height {
                for x in 0 ..< bounds.width
                    where furigana.contains(analysis.inkLabels[(bounds.minY + y) * analysis.width + bounds.minX + x])
                {
                    for dy in -rim ... rim {
                        for dx in -rim ... rim {
                            let ox = x + dx + padding
                            let oy = y + dy + padding
                            if ox >= 0 && oy >= 0 && ox < out.width && oy < out.height {
                                out.pixels[oy * out.width + ox] = 255
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    /// Two pixels at full size, one on a small page.
    static func rimWidth(_ analysis: MangaPageAnalysis) -> Int {
        analysis.scale >= 0.8 ? 2 : 1
    }

    /// Only the chosen blobs, with a 2 px rim, on white.
    static func glyphsOnly(
        _ analysis: MangaPageAnalysis,
        ids: [Int32],
        padding: Int = 28
    ) -> MangaGrayImage? {
        guard let box = analysis.bounds(of: ids)?.expanded(by: 2)
            .clipped(width: analysis.width, height: analysis.height)
        else { return nil }
        let set = Set(ids)
        let width = box.width
        let height = box.height
        var keep = [Bool](repeating: false, count: width * height)
        for y in 0 ..< height {
            for x in 0 ..< width where set.contains(analysis.inkLabels[(box.minY + y) * analysis.width + box.minX + x]) {
                for dy in -2 ... 2 {
                    for dx in -2 ... 2 {
                        let ox = x + dx
                        let oy = y + dy
                        if ox >= 0 && oy >= 0 && ox < width && oy < height {
                            keep[oy * width + ox] = true
                        }
                    }
                }
            }
        }
        var out = MangaGrayImage(width: width + padding * 2, height: height + padding * 2, fill: 255)
        for y in 0 ..< height {
            for x in 0 ..< width where keep[y * width + x] {
                out.pixels[(y + padding) * out.width + x + padding] =
                    analysis.normalizedPixel(analysis.image.pixels[(box.minY + y) * analysis.width + box.minX + x])
            }
        }
        return out
    }

    /// A plain rectangle of the page, background included, with white padding.
    static func box(_ image: MangaGrayImage, rect: MangaPixelRect, padding: Int) -> MangaGrayImage? {
        guard let clipped = rect.clipped(width: image.width, height: image.height) else { return nil }
        var out = MangaGrayImage(
            width: clipped.width + padding * 2,
            height: clipped.height + padding * 2,
            fill: 255
        )
        for y in clipped.minY ... clipped.maxY {
            let source = y * image.width
            let target = (y - clipped.minY + padding) * out.width + padding
            for x in clipped.minX ... clipped.maxX {
                out.pixels[target + x - clipped.minX] = image.pixels[source + x]
            }
        }
        return out
    }

    /// A plain rectangle of the page with low-contrast scan normalisation applied.
    static func box(_ analysis: MangaPageAnalysis, rect: MangaPixelRect, padding: Int) -> MangaGrayImage? {
        guard let clipped = rect.clipped(width: analysis.width, height: analysis.height) else { return nil }
        var out = MangaGrayImage(
            width: clipped.width + padding * 2,
            height: clipped.height + padding * 2,
            fill: 255
        )
        for y in clipped.minY ... clipped.maxY {
            let source = y * analysis.width
            let target = (y - clipped.minY + padding) * out.width + padding
            for x in clipped.minX ... clipped.maxX {
                out.pixels[target + x - clipped.minX] = analysis.normalizedPixel(analysis.image.pixels[source + x])
            }
        }
        return out
    }

    /// The square around a tap, inverted when it is dark.
    static func window(_ image: MangaGrayImage, x: Int, y: Int, half: Int) -> MangaGrayImage? {
        guard var crop = box(
            image,
            rect: MangaPixelRect(minX: x - half, minY: y - half, maxX: x + half, maxY: y + half),
            padding: 0
        ) else { return nil }
        let mean = crop.pixels.reduce(0) { $0 + Int($1) } / max(crop.pixels.count, 1)
        if mean < MangaTextRules.darkMean {
            crop = crop.inverted()
        }
        return crop
    }

    /// How much to resize a crop so its glyphs are about 44 px tall: tiny
    /// print and huge lettering both read worse. 1 when already close.
    static func readingFactor(glyphSize: Double) -> Double {
        guard glyphSize > 0, glyphSize < 36 || glyphSize > 64 else { return 1 }
        return min(4, max(0.25, MangaTextRules.readingGlyphHeight / max(glyphSize, 6)))
    }

    /// Vertical text laid out as one horizontal line, for recognisers that
    /// only read horizontal text (Vision's fallback on iOS, ML Kit on
    /// Android): columns right to left, each cut into character cells top to
    /// bottom (`verticalCells`), the cells placed left to right. A long-vowel
    /// bar, a wave dash, a column of dots or a turned colon is turned a
    /// quarter so it reads as its horizontal form.
    static func restackedVertical(
        _ analysis: MangaPageAnalysis,
        location: MangaTextLocation,
        continuousTone: Bool = false
    ) -> MangaGrayImage? {
        let cells = verticalCells(analysis, location: location)
        guard !cells.isEmpty else { return nil }
        let size = location.layout.glyphSize
        let padding = Int(0.6 * size)
        let spacing = max(Int(0.12 * size), 2)
        var totalWidth = padding
        var maxDrawnHeight = 0
        for cell in cells {
            totalWidth += (cell.rotates ? cell.rect.height : cell.rect.width) + spacing
            maxDrawnHeight = max(maxDrawnHeight, cell.rotates ? cell.rect.width : cell.rect.height)
        }
        totalWidth += padding
        let lineHeight = max(Int(1.3 * size), maxDrawnHeight) + padding * 2
        var out = MangaGrayImage(
            width: totalWidth, height: lineHeight, fill: continuousTone ? analysis.paperWhite : 255
        )
        var cursor = padding
        let middle = lineHeight / 2
        let baseline = min(lineHeight - padding, middle + Int(0.45 * size))
        for cell in cells {
            let rect = cell.rect
            let ids = Set(cell.ids)
            let drawnWidth = cell.rotates ? rect.height : rect.width
            let drawnHeight = cell.rotates ? rect.width : rect.height
            // Marks (dots, a middle dot) sit on the middle like their
            // horizontal forms; only a small character sits on the baseline.
            let isSmallKana = cell.shape == .glyph
                && !cell.rotates
                && Double(drawnHeight) <= 0.68 * size
                && Double(drawnWidth) <= 0.78 * size
                && Double(drawnWidth) <= Double(drawnHeight) * 1.75
            let top = isSmallKana ? max(padding, baseline - drawnHeight) : middle - drawnHeight / 2
            for y in 0 ..< rect.height {
                for x in 0 ..< rect.width {
                    let pageIndex = (rect.minY + y) * analysis.width + rect.minX + x
                    let label = analysis.inkLabels[pageIndex]
                    guard ids.contains(label) || (continuousTone && label == 0) else { continue }
                    // A quarter turn counter-clockwise: (x, y) → (y, width - 1 - x).
                    let ox = cell.rotates ? cursor + y : cursor + x
                    let oy = cell.rotates ? top + (rect.width - 1 - x) : top + y
                    if ox >= 0 && oy >= 0 && ox < out.width && oy < out.height {
                        let pixel = analysis.image.pixels[pageIndex]
                        out.pixels[oy * out.width + ox] = continuousTone ? pixel : analysis.normalizedPixel(pixel)
                    }
                }
            }
            cursor += drawnWidth + spacing
        }
        return out
    }

    /// The character cells of vertical text in reading order (2.5.0 §2):
    /// columns right to left, each cut top to bottom, furigana left out.
    /// Marks are found first and kept whole: dots down the column's axis
    /// (about three to a cell, ︙), dots side by side (a turned colon, or an
    /// ellipsis set without its vertical form), a lone middle dot, and one
    /// tall stroke alone in its rows (a long vowel or dash, or a wave dash);
    /// nothing else joins them and they join nothing, so a long vowel no
    /// longer takes the dot of the ン after it and an ellipsis is no longer
    /// cut two and one. The other blobs are cut as before: a blob joins the
    /// cell above when it overlaps or nearly touches it, or completes a
    /// short one (the strokes of 二). Empty for horizontal text.
    static func verticalCells(_ analysis: MangaPageAnalysis, location: MangaTextLocation) -> [MangaGlyphCell] {
        let layout = location.layout
        guard layout.isVertical, layout.glyphSize >= 6, !layout.lineCenters.isEmpty else { return [] }
        let size = layout.glyphSize
        let glyphs = location.glyphIDs.map { ($0, analysis.inkBlobs[Int($0)]) }.filter { $0.1.area >= 2 }
        guard !glyphs.isEmpty else { return [] }
        // Right to left, as a Japanese page is read.
        let columns = layout.lineCenters.sorted(by: >)
        var byColumn = [[(Int32, MangaBlob)]](repeating: [], count: columns.count)
        for glyph in glyphs {
            var best = 0
            var bestDistance = Double.infinity
            for (index, center) in columns.enumerated() {
                let distance = abs(glyph.1.centerX - center)
                if distance < bestDistance {
                    bestDistance = distance
                    best = index
                }
            }
            if bestDistance <= 1.0 * size {
                byColumn[best].append(glyph)
            }
        }
        var cells: [MangaGlyphCell] = []
        for (columnIndex, column) in byColumn.enumerated() where !column.isEmpty {
            let sorted = column.sorted { $0.1.minY != $1.1.minY ? $0.1.minY < $1.1.minY : $0.0 < $1.0 }
            let marks = columnMarks(analysis, sorted: sorted, axis: columns[columnIndex], size: size)
            var current: [(Int32, MangaBlob)] = []
            var top = 0
            var bottom = 0
            func flush() {
                guard !current.isEmpty else { return }
                cells.append(plainCell(current, size: size))
                current = []
            }
            var index = 0
            while index < sorted.count {
                if let mark = marks[index] {
                    flush()
                    let members = Array(sorted[index ..< index + mark.count])
                    cells.append(contentsOf: markCells(members, shape: mark.shape))
                    index += mark.count
                    continue
                }
                let glyph = sorted[index]
                index += 1
                if current.isEmpty {
                    current = [glyph]
                    top = glyph.1.minY
                    bottom = glyph.1.maxY
                    continue
                }
                let mergedHeight = Double(max(bottom, glyph.1.maxY) - top + 1)
                let gap = Double(glyph.1.minY - bottom - 1)
                let cellHeight = Double(bottom - top + 1)
                let overlapping = gap <= 0.12 * size && mergedHeight <= 1.25 * size
                // Strokes of 二 or 三 sit apart but stay within one glyph.
                let unfinished = cellHeight < 0.6 * size && gap <= 0.45 * size && mergedHeight <= 1.1 * size
                if overlapping || unfinished {
                    current.append(glyph)
                    bottom = max(bottom, glyph.1.maxY)
                } else {
                    flush()
                    current = [glyph]
                    top = glyph.1.minY
                    bottom = glyph.1.maxY
                }
            }
            flush()
        }
        // A bar two characters long is a two-em dash (――): measured against
        // the cells that are characters, as the glyph size of a short
        // balloon can be the dash itself.
        let heights = cells.filter { $0.shape == .glyph && Double($0.rect.height) >= 0.3 * size }
            .map(\.rect.height).sorted()
        let character = heights.isEmpty ? size : Double(heights[heights.count / 2])
        let typed = cells.map { cell in
            guard cell.shape == .bar, Double(cell.rect.height) >= 1.6 * character else { return cell }
            return MangaGlyphCell(ids: cell.ids, rect: cell.rect, shape: .dash, rotates: true)
        }
        // Two hairline bars end to end are a two-em dash set as two ― (――).
        // A long vowel is several times thicker in the fonts measured
        // (height 4–11 widths against 17–40 for ― at 40 px), so ーー stays
        // two bars; at small print the two cannot be told apart and stay too.
        func isHairline(_ rect: MangaPixelRect) -> Bool {
            Double(rect.height) >= 0.9 * size && Double(rect.height) >= 14 * Double(rect.width)
        }
        var joined: [MangaGlyphCell] = []
        for cell in typed {
            if cell.shape == .bar, let last = joined.last, last.shape == .bar,
               isHairline(last.rect), isHairline(cell.rect),
               cell.rect.minY > last.rect.maxY, Double(cell.rect.minY - last.rect.maxY - 1) <= 0.35 * size,
               abs(cell.rect.centerX - last.rect.centerX) <= 0.15 * size
            {
                joined[joined.count - 1] = MangaGlyphCell(
                    ids: last.ids + cell.ids, rect: last.rect.union(cell.rect), shape: .dash, rotates: true
                )
            } else {
                joined.append(cell)
            }
        }
        return joined
    }

    /// A cell cut the old way; turned as before (`rotatesInHorizontalLine`).
    private static func plainCell(_ members: [(Int32, MangaBlob)], size: Double) -> MangaGlyphCell {
        let rect = members.dropFirst().reduce(members[0].1.rect) { $0.union($1.1.rect) }
        let rotates = rotatesInHorizontalLine(members.map(\.1), size: size)
        let shape: MangaCellShape = !rotates ? .glyph : members.count == 1 ? .bar : .dots
        return MangaGlyphCell(ids: members.map(\.0), rect: rect, shape: shape, rotates: rotates)
    }

    /// The cells of one mark: a run of dots down the axis is cut into cells
    /// of about three dots (one ellipsis each); any other mark is one cell.
    private static func markCells(_ members: [(Int32, MangaBlob)], shape: MangaCellShape) -> [MangaGlyphCell] {
        func cell(_ part: ArraySlice<(Int32, MangaBlob)>, _ rotates: Bool) -> MangaGlyphCell {
            let rect = part.dropFirst().reduce(part[part.startIndex].1.rect) { $0.union($1.1.rect) }
            return MangaGlyphCell(ids: part.map(\.0), rect: rect, shape: shape, rotates: rotates)
        }
        switch shape {
        case .dots where members.count >= 2 && members[0].1.maxY < members[1].1.minY:
            // Down the axis: turned. Groups of three; four stays one, five is
            // two and three, and so on.
            let groups = max(1, (members.count + 1) / 3)
            return (0 ..< groups).map { group in
                cell(members[(group * members.count / groups) ..< ((group + 1) * members.count / groups)], true)
            }
        case .dots, .dot:
            // Side by side, or one middle dot: already as they read across.
            return [cell(members[...], false)]
        case .colon, .bar, .dash, .wave:
            return [cell(members[...], true)]
        case .glyph:
            return [cell(members[...], false)]
        }
    }

    /// The marks of one column, keyed by the index of their first blob in
    /// `sorted` (top to bottom): how many blobs from there belong to the
    /// mark and what it is. Members are always consecutive in `sorted`.
    private static func columnMarks(
        _ analysis: MangaPageAnalysis,
        sorted: [(Int32, MangaBlob)],
        axis: Double,
        size: Double
    ) -> [Int: (count: Int, shape: MangaCellShape)] {
        let count = sorted.count
        /// A small, compact, solid blob: one dot of an ellipsis or colon.
        func isDot(_ blob: MangaBlob) -> Bool {
            blob.dimension <= 0.3 * size && blob.aspect <= 2.0 && blob.fill >= 0.4
        }
        /// The dot of ！ (or of !! set side by side): a stroke ends just above it.
        func isUnderStroke(_ position: Int) -> Bool {
            let dot = sorted[position].1
            for other in 0 ..< count where other != position {
                let stroke = sorted[other].1
                let gap = dot.minY - stroke.maxY - 1
                if gap >= 0, Double(gap) <= 0.35 * size,
                   Double(stroke.height) >= 0.4 * size, stroke.height >= 2 * stroke.width,
                   abs(stroke.centerX - dot.centerX) <= 0.15 * size
                {
                    return true
                }
            }
            return false
        }
        /// The dot of ？ (or of ！？ ？？ set side by side): a part of a
        /// character no wider than half a glyph and at least a third of one
        /// tall ends just above it, over it (2.5.0 review).
        func isUnderNarrowMark(_ position: Int) -> Bool {
            let dot = sorted[position].1
            for other in 0 ..< count where other != position {
                let mark = sorted[other].1
                let gap = dot.minY - mark.maxY - 1
                if gap >= 0, Double(gap) <= 0.3 * size,
                   Double(mark.height) >= 0.3 * size, Double(mark.width) <= 0.6 * size,
                   dot.centerX >= Double(mark.minX) - 0.1 * size, dot.centerX <= Double(mark.maxX) + 0.1 * size
                {
                    return true
                }
            }
            return false
        }
        /// No other blob of the column reaches more than a tenth of a glyph
        /// into the rows of `sorted[first ..< end]`.
        func isAlone(_ first: Int, _ end: Int) -> Bool {
            var top = Int.max
            var bottom = Int.min
            for index in first ..< end {
                top = min(top, sorted[index].1.minY)
                bottom = max(bottom, sorted[index].1.maxY)
            }
            for index in 0 ..< count where index < first || index >= end {
                let blob = sorted[index].1
                let overlap = min(bottom, blob.maxY) - max(top, blob.minY) + 1
                if Double(overlap) > 0.1 * size { return false }
            }
            return true
        }
        var marks: [Int: (count: Int, shape: MangaCellShape)] = [:]
        var index = 0
        while index < count {
            let blob = sorted[index].1
            // Dots down the axis, each below the last: a vertical ellipsis.
            if isDot(blob), abs(blob.centerX - axis) <= 0.25 * size {
                var end = index + 1
                while end < count {
                    let previous = sorted[end - 1].1
                    let next = sorted[end].1
                    let gap = next.minY - previous.maxY - 1
                    guard isDot(next), abs(next.centerX - axis) <= 0.25 * size,
                          gap >= 1, Double(gap) <= 0.7 * size,
                          abs(next.centerX - previous.centerX) <= 0.15 * size,
                          max(next.dimension, previous.dimension) <= 2 * min(next.dimension, previous.dimension)
                    else { break }
                    end += 1
                }
                if end - index >= 2, isAlone(index, end) {
                    marks[index] = (end - index, .dots)
                    index = end
                    continue
                }
            }
            // Dots side by side on one row: two are a turned colon, three
            // or more an ellipsis without its vertical form.
            if isDot(blob), abs(blob.centerX - axis) <= 0.6 * size {
                var end = index + 1
                while end < count {
                    let next = sorted[end].1
                    guard isDot(next), abs(next.centerY - blob.centerY) <= 0.15 * size,
                          abs(next.centerX - axis) <= 0.6 * size
                    else { break }
                    end += 1
                }
                if end - index >= 2 {
                    let xs = sorted[index ..< end].map(\.1.centerX).sorted()
                    var apart = true
                    for position in 1 ..< xs.count where xs[position] - xs[position - 1] < 0.15 * size {
                        apart = false
                    }
                    // Not the dots of !! set side by side, nor of ？？ or ！？
                    // (each dot right under the rest of its mark).
                    let underStrokes = (index ..< end).contains { isUnderStroke($0) }
                        || (index ..< end).allSatisfy { isUnderNarrowMark($0) }
                    if apart, !underStrokes, xs[xs.count - 1] - xs[0] <= 1.0 * size, isAlone(index, end) {
                        marks[index] = (end - index, end - index == 2 ? .colon : .dots)
                        index = end
                        continue
                    }
                }
            }
            // A middle dot: one solid round dot on the axis with a quarter
            // glyph of room above and below (the top stroke of う is not).
            if isDot(blob), blob.fill >= 0.6, blob.aspect <= 1.5, abs(blob.centerX - axis) <= 0.15 * size {
                var above = Int.min
                for previous in 0 ..< index {
                    above = max(above, sorted[previous].1.maxY)
                }
                let roomAbove = index == 0 || Double(blob.minY - above - 1) >= 0.25 * size
                let roomBelow = index + 1 >= count || Double(sorted[index + 1].1.minY - blob.maxY - 1) >= 0.25 * size
                if roomAbove, roomBelow, !isUnderStroke(index), isAlone(index, index + 1) {
                    marks[index] = (1, .dot)
                    index += 1
                    continue
                }
            }
            // One tall stroke on the axis alone in its rows: a bar when it
            // is straight, a wave dash when it sways twice. Not the stroke of
            // ！ (a dot right below it) nor a digit 1 (shorter than a glyph).
            if Double(blob.height) >= 0.75 * size, abs(blob.centerX - axis) <= 0.3 * size,
               isAlone(index, index + 1)
            {
                var exclamation = false
                if index + 1 < count {
                    let next = sorted[index + 1].1
                    let gap = next.minY - blob.maxY - 1
                    exclamation = isDot(next) && Double(gap) <= 0.35 * size
                        && abs(next.centerX - blob.centerX) <= 0.15 * size
                }
                if !exclamation {
                    let ratio = Double(blob.height) / Double(max(blob.width, 1))
                    let turns = strokeTurns(analysis, id: sorted[index].0, blob: blob, hysteresis: max(1.5, 0.06 * size))
                    if rotatesInHorizontalLine([blob], size: size)
                        || (Double(blob.height) >= 0.9 * size && ratio >= 3.0 && blob.fill >= 0.4 && turns <= 1)
                    {
                        marks[index] = (1, .bar)
                    } else if ratio >= 2.7, blob.fill <= 0.65, turns >= 2 {
                        marks[index] = (1, .wave)
                    }
                }
            }
            index += 1
        }
        return marks
    }

    /// How many times a stroke's horizontal middle turns back on its way
    /// down, counting only moves of at least `hysteresis` pixels: 0 for a
    /// straight bar, 2 for a wave dash (〜) set vertically.
    static func strokeTurns(_ analysis: MangaPageAnalysis, id: Int32, blob: MangaBlob, hysteresis: Double) -> Int {
        var middles: [Double] = []
        for y in blob.minY ... blob.maxY {
            var low = Int.max
            var high = Int.min
            let row = y * analysis.width
            for x in blob.minX ... blob.maxX where analysis.inkLabels[row + x] == id {
                if x < low { low = x }
                if x > high { high = x }
            }
            if high >= low { middles.append(Double(low + high) / 2) }
        }
        guard let first = middles.first else { return 0 }
        var trend = 0
        var turns = 0
        var extreme = first
        var highest = first
        var lowest = first
        for middle in middles.dropFirst() {
            if trend == 0 {
                highest = max(highest, middle)
                lowest = min(lowest, middle)
                if middle - lowest >= hysteresis {
                    trend = 1
                    extreme = middle
                } else if highest - middle >= hysteresis {
                    trend = -1
                    extreme = middle
                }
            } else if trend == 1 {
                if middle > extreme {
                    extreme = middle
                } else if extreme - middle >= hysteresis {
                    trend = -1
                    extreme = middle
                    turns += 1
                }
            } else {
                if middle < extreme {
                    extreme = middle
                } else if middle - extreme >= hysteresis {
                    trend = 1
                    extreme = middle
                    turns += 1
                }
            }
        }
        return turns
    }

    /// A vertical long-vowel bar (one solid tall stroke) or a column of
    /// equal dots (a vertical ellipsis): their horizontal forms are turned.
    static func rotatesInHorizontalLine(_ blobs: [MangaBlob], size: Double) -> Bool {
        if blobs.count == 1, let bar = blobs.first {
            return bar.height >= Int(0.75 * size) && Double(bar.height) >= 4.2 * Double(bar.width)
                && bar.fill >= 0.6
        }
        guard blobs.count >= 2 else { return false }
        let small = blobs.allSatisfy { $0.dimension <= 0.3 * size }
        let xs = blobs.map(\.centerX)
        let aligned = (xs.max()! - xs.min()!) <= 0.2 * size
        return small && aligned
    }
}

// MARK: - Whole-page text detection (2.6.0)
//
// 2.6.0：一页先找出全部文字块，整页翻译、预读和点按都用这一份结果。思路借自
// comic-text-detector / mokuro 的“先找字、再按方向和间距合成块”（只借思路、自己
// 用现有的连通域重写）：封闭气泡照旧（`enclosedRegions`），其余没被气泡收走的
// 墨迹里，凡是“在白纸上、像字”的连通域都当一次点按的起点，按点按时同一套
// 生长规则（`freeTextCluster` 的两遍生长）合成块，再用几何判断它像不像一块字。
// 规则改动和每轮评测数字见 docs/RELEASE_2.6.0_2026-12-05.md 第 1、2 节。

extension MangaTextRules {
    /// A free-text seed is a glyph-like blob at least this share of the page
    /// width on its long side, and at most `pageSeedMaxShare`.
    static let pageSeedMinShare = 0.009
    static let pageSeedMaxShare = 0.07
    /// A free-text block's glyph size is at least this share of the page width.
    static let pageMinGlyphShare = 0.0095
    /// A free-text block covers at most this share of the page.
    static let pageMaxBlockAreaShare = 0.12
    /// `textLikeness` a page block must have: a balloon at least one cell
    /// about a glyph square (a face or a sheet has none); free text three,
    /// at most this share of foreign ink in its box and at least this share
    /// of paper among the rest.
    static let pageBalloonMinimumCells = 1
    /// In `textLikeness`, foreign ink counts only when its blob is drawing:
    /// longer than this many glyphs, or not glyph-like.
    static let likenessDrawingSize = 2.0
    /// A line of a free-text cluster with more of its box's ink drawing than
    /// this is trimmed (`trimmedLines`).
    static let trimForeignInk = 0.5
    /// A cell wider across its line than this many glyphs is drawing to
    /// `trimmedLines` (2.6.0 r5; letters run together along a line are
    /// long but not wide).
    static let trimLargeCellAcross = 1.3
    /// A balloon whose text-like clusters hold less than this share of its
    /// ink (furigana left out) is a white panel with a drawing in it: its
    /// clusters are the blocks, not the whole area.
    static let pageBalloonTextInkShare = 0.5
    /// …and whose box is at least this many times the glyph boxes of
    /// those clusters (a balloon crowded with marks is still a balloon).
    static let pagePanelAreaRatio = 4.0
    /// …and which holds a stroke no cluster took longer than this many of
    /// the clusters' glyphs (drawing; a two-em dash is two).
    static let pagePanelDrawingSize = 2.5
    /// Free-text lines of one caption (`mergedLines`): glyph sizes within
    /// this ratio, overlapping along by this share of the shorter, at most
    /// this many glyphs apart across.
    static let pageLineMergeSizeRatio = 1.35
    static let pageLineMergeOverlap = 0.5
    static let pageLineMergeGap = 1.25
    /// …or end to end on one line (overlapping across by `pageLineMergeOverlap`
    /// of the narrower), at most this many glyphs apart along it.
    static let pageLineMergeAlongGap = 1.6
    /// A black caption box needs this many cells about a glyph square.
    static let pageDarkBoxMinimumCells = 2
    static let pageFreeTextMinimumCells = 3
    static let pageFreeTextMaximumForeignInk = 0.2
    static let pageFreeTextMinimumPaper = 0.7

    /// 2.9.0 (`MangaTextLocator.glyphSize`): a blob longer than this many
    /// times its width is a line, and a line longer than `glyphLineLength`
    /// times the glyphs' own size does not set the glyph size. The glyphs'
    /// own size comes from the blobs that are not lines and at least
    /// `glyphShapeFloor` of the longest of them, and counts only when it is
    /// at least `glyphBaseFloor` of the longest blob. A two-em dash is about
    /// twice the glyphs (2.2 to 2.4 times in the samples); a stroke of a
    /// drawing next to a balloon's outline a glyph and a quarter long is not.
    static let glyphLineAspect = 4.0
    static let glyphLineLength = 1.5
    static let glyphShapeFloor = 0.3
    static let glyphBaseFloor = 0.25
    /// More lines than this in a block are drawing (hatching, speed lines),
    /// not the dashes of a line of text: then every blob sets the size.
    static let glyphLineMaximumCount = 2
    /// A line longer than this many glyphs is a panel edge or a drawn line,
    /// not a dash (a four-em dash is four): then every blob sets the size.
    static let glyphLineMaximumLength = 5.0
    /// A dash is centred within this many glyphs of a glyph or dot of its
    /// line, across the line.
    static let glyphLineOffset = 0.5
    /// 2.9.0 (`MangaTextLocator.isShortBalloon`): a white balloon whose text
    /// is one line at most this many glyphs across and along.
    static let shortBalloonAcross = 1.6
    static let shortBalloonAlong = 6.5
}

extension MangaTextLocator {
    /// Every block of text on a white page by geometry alone (2.6.0): the
    /// balloons and caption boxes (`enclosedRegions`), then the text with no
    /// closed box round it that sits on paper (`pageFreeTextClusters`).
    static func pageTextBlocks(
        in analysis: MangaPageAnalysis,
        detectsFurigana: Bool = true,
        allowsVertical: Bool = true
    ) -> [MangaTextLocation] {
        var blocks: [MangaTextLocation] = []
        let balloons = enclosedRegions(in: analysis, detectsFurigana: detectsFurigana, allowsVertical: allowsVertical)
        // A balloon's ink is never free text outside it, even when the
        // balloon is not kept.
        var claimed = Set<Int32>()
        for balloon in balloons { claimed.formUnion(balloon.inkIDs) }
        func textLike(_ location: MangaTextLocation) -> Bool {
            let likeness = textLikeness(analysis, ids: location.glyphIDs, layout: location.layout)
            return likeness.goodCells >= MangaTextRules.pageFreeTextMinimumCells
                && likeness.foreignInk <= MangaTextRules.pageFreeTextMaximumForeignInk
                && likeness.paper >= MangaTextRules.pageFreeTextMinimumPaper
        }
        // The text-like clusters inside the balloons, to tell a balloon from
        // a white panel holding a caption and a drawing.
        // A cluster that is not text-like may be a caption grown into a
        // drawing beside it: its text lines alone may be.
        func kept(_ cluster: [Int32]) -> MangaTextLocation? {
            let location = freeTextLocation(analysis, ids: cluster, detectsFurigana: detectsFurigana, allowsVertical: allowsVertical)
            if textLike(location) { return location }
            guard let trimmed = trimmedLines(analysis, location, detectsFurigana: detectsFurigana, allowsVertical: allowsVertical),
                  textLike(trimmed) else { return nil }
            return trimmed
        }
        let inside = pageFreeTextClusters(analysis, claimed: [], allowsVertical: allowsVertical, restrictedTo: claimed)
            .compactMap(kept)
        var usedInside = Set<Int>()
        var free: [MangaTextLocation] = []
        for balloon in balloons {
            let own = Set(balloon.inkIDs)
            let held = inside.indices.filter { index in
                !usedInside.contains(index)
                    && inside[index].inkIDs.filter(own.contains).count * 2 >= inside[index].inkIDs.count
            }
            var balloonInk = 0
            for id in balloon.glyphIDs { balloonInk += analysis.inkBlobs[Int(id)].area }
            var textInk = 0
            for index in held {
                for id in inside[index].glyphIDs where own.contains(id) { textInk += analysis.inkBlobs[Int(id)].area }
            }
            var heldArea = 0
            var heldIDs = Set<Int32>()
            var heldGlyph = 0.0
            for index in held {
                heldArea += inside[index].textBounds.area
                heldIDs.formUnion(inside[index].inkIDs)
                heldGlyph = max(heldGlyph, inside[index].layout.glyphSize)
            }
            // Drawing beside the text: a stroke of the balloon's own longer
            // than `pagePanelDrawingSize` glyphs that no cluster took.
            let drawn = balloon.glyphIDs.contains { id in
                !heldIDs.contains(id)
                    && analysis.inkBlobs[Int(id)].dimension > MangaTextRules.pagePanelDrawingSize * heldGlyph
            }
            if !held.isEmpty, drawn, Double(textInk) < MangaTextRules.pageBalloonTextInkShare * Double(balloonInk),
               Double(balloon.bounds.area) >= MangaTextRules.pagePanelAreaRatio * Double(heldArea)
            {
                // Mostly drawing: its captions, not the whole area.
                free += held.map { inside[$0] }
                usedInside.formUnion(held)
            } else if textLikeness(analysis, ids: balloon.glyphIDs, layout: balloon.layout).goodCells
                >= MangaTextRules.pageBalloonMinimumCells
            {
                blocks.append(balloon)
                usedInside.formUnion(held)
            } else if !held.isEmpty {
                free += held.map { inside[$0] }
                usedInside.formUnion(held)
            }
        }
        for cluster in pageFreeTextClusters(analysis, claimed: claimed, allowsVertical: allowsVertical) {
            if let location = kept(cluster) { free.append(location) }
        }
        let captions = mergedLines(
            analysis, free, detectsFurigana: detectsFurigana, allowsVertical: allowsVertical
        )
        return blocks + captions.flatMap {
            splitCaptions(analysis, $0, detectsFurigana: detectsFurigana, allowsVertical: allowsVertical)
        }
    }

    // A full-width space is valid inside a phrase. Separate neighbouring
    // captions only if a clear gutter runs through multiple rows of both.
    private static func splitCaptions(
        _ analysis: MangaPageAnalysis, _ block: MangaTextLocation, detectsFurigana: Bool, allowsVertical: Bool
    ) -> [MangaTextLocation] {
        let em = block.layout.glyphSize
        guard !block.layout.isVertical, block.layout.lineCount >= 2, em > 0,
              Double(block.textBounds.width) >= 5 * em else { return [block] }
        let ink = block.inkIDs.map { analysis.inkBlobs[Int($0)] }.sorted { $0.minX < $1.minX }
        guard var end = ink.first?.maxX else { return [block] }
        let lines = textLines(analysis, location: block)
        var best = 0
        var cut = 0
        for blob in ink {
            let gap = blob.minX - end - 1
            if Double(gap) >= em, gap > best, Double(end - block.textBounds.minX + 1) >= em * 1.8,
               Double(block.textBounds.maxX - blob.minX + 1) >= em * 1.8,
               lines.filter({ Double(end - $0.rect.minX) >= em && Double($0.rect.maxX - blob.minX) >= em }).count >= 2 {
                best = gap
                cut = blob.minX
            }
            end = max(end, blob.maxX)
        }
        guard best > 0 else { return [block] }
        let left = block.inkIDs.filter { analysis.inkBlobs[Int($0)].minX < cut }
        let right = block.inkIDs.filter { analysis.inkBlobs[Int($0)].minX >= cut }
        let halves = [left, right].map {
            freeTextLocation(analysis, ids: $0, detectsFurigana: detectsFurigana, allowsVertical: allowsVertical)
        }
        guard halves.allSatisfy({ !$0.layout.isVertical && $0.layout.lineCount >= 2 }) else { return [block] }
        return halves
    }

    /// A free-text cluster without its lines that are not text (2.6.0): a
    /// cluster grown from a caption can take in a run of drawing beside it.
    /// A line (`textLines`) stays when, measured alone with the cluster's
    /// layout (`textLikeness`), at least one of its cells is about a glyph
    /// square, those cells are at least twice the cells wider than
    /// `trimLargeCellAcross` glyphs (small kana, dots, dashes and letters
    /// run together do not count against a line), and at most
    /// `trimForeignInk` of the ink in its box is drawing. `pageTextBlocks`
    /// trims only a cluster that is not text-like as it is. The kept lines' glyphs and the furigana within a
    /// glyph of them make the block again; nil when no line stays. A cluster
    /// of one line, or whose lines all stay, comes back as it was.
    static func trimmedLines(
        _ analysis: MangaPageAnalysis,
        _ location: MangaTextLocation,
        detectsFurigana: Bool,
        allowsVertical: Bool
    ) -> MangaTextLocation? {
        let lines = textLines(analysis, location: location)
        guard lines.count >= 2 else { return location }
        let kept = lines.filter { line in
            let likeness = textLikeness(analysis, ids: line.glyphIDs, layout: location.layout)
            return likeness.goodCells >= 1 && likeness.largeCells * 2 <= likeness.goodCells
                && likeness.foreignInk <= MangaTextRules.trimForeignInk
        }
        guard kept.count < lines.count else { return location }
        guard !kept.isEmpty else { return nil }
        let glyphs = kept.flatMap(\.glyphIDs)
        guard let box = analysis.bounds(of: glyphs) else { return nil }
        let reach = box.expanded(by: Int(location.layout.glyphSize.rounded()))
        let furigana = location.layout.furiganaIDs.filter { id in
            let blob = analysis.inkBlobs[Int(id)]
            return reach.contains(x: Int(blob.centerX), y: Int(blob.centerY))
        }
        // Small marks of the kept lines left out of `textLines` (specks under area 2).
        let ids = Array(Set(glyphs).union(furigana)).sorted()
        return freeTextLocation(analysis, ids: ids, detectsFurigana: detectsFurigana, allowsVertical: allowsVertical)
    }

    /// Free-text blocks that are lines of one caption, joined (2.6.0): the
    /// columns of a narration set wider apart than a tap's free text joins
    /// (0.8 glyph) are found one by one. Two blocks are joined, repeatedly
    /// and in order, when both run the same way, their glyph sizes are
    /// within `pageLineMergeSizeRatio` of each other, they overlap along
    /// their lines by at least `pageLineMergeOverlap` of the shorter one,
    /// the gap across is at most `pageLineMergeGap` of the larger glyph
    /// size, and nothing drawn larger than two glyphs crosses that gap.
    static func mergedLines(
        _ analysis: MangaPageAnalysis,
        _ blocks: [MangaTextLocation],
        detectsFurigana: Bool,
        allowsVertical: Bool
    ) -> [MangaTextLocation] {
        var groups: [[Int32]] = blocks.map(\.inkIDs)
        var layouts = blocks.map(\.layout)
        var boxes = blocks.map(\.textBounds)
        func barrier(_ gap: MangaPixelRect, _ members: Set<Int32>, size: Double) -> Bool {
            guard let clipped = gap.clipped(width: analysis.width, height: analysis.height) else { return false }
            for y in clipped.minY ... clipped.maxY {
                let row = y * analysis.width
                for x in clipped.minX ... clipped.maxX {
                    let id = analysis.inkLabels[row + x]
                    if id != 0, !members.contains(id), analysis.inkBlobs[Int(id)].dimension > 2 * size { return true }
                }
            }
            return false
        }
        var merged = true
        while merged {
            merged = false
            outer: for i in groups.indices {
                for j in groups.indices where j > i {
                    let a = layouts[i], b = layouts[j]
                    guard a.isVertical == b.isVertical, a.glyphSize >= 1, b.glyphSize >= 1,
                          max(a.glyphSize, b.glyphSize) <= MangaTextRules.pageLineMergeSizeRatio * min(a.glyphSize, b.glyphSize)
                    else { continue }
                    let size = max(a.glyphSize, b.glyphSize)
                    let ra = boxes[i], rb = boxes[j]
                    let vertical = a.isVertical
                    // Along the lines (y for columns) and across them.
                    let alongLow = vertical ? max(ra.minY, rb.minY) : max(ra.minX, rb.minX)
                    let alongHigh = vertical ? min(ra.maxY, rb.maxY) : min(ra.maxX, rb.maxX)
                    let shorter = vertical ? min(ra.height, rb.height) : min(ra.width, rb.width)
                    let acrossLow = vertical ? max(ra.minX, rb.minX) : max(ra.minY, rb.minY)
                    let acrossHigh = vertical ? min(ra.maxX, rb.maxX) : min(ra.maxY, rb.maxY)
                    let narrower = vertical ? min(ra.width, rb.width) : min(ra.height, rb.height)
                    let between: MangaPixelRect
                    let gap: Int
                    if Double(alongHigh - alongLow + 1) >= MangaTextRules.pageLineMergeOverlap * Double(shorter) {
                        // Side by side: neighbouring lines (or boxes that
                        // overlap, gap < 0).
                        gap = acrossLow - acrossHigh - 1
                        guard Double(gap) <= MangaTextRules.pageLineMergeGap * size else { continue }
                        between = vertical
                            ? MangaPixelRect(minX: acrossHigh + 1, minY: alongLow, maxX: acrossLow - 1, maxY: alongHigh)
                            : MangaPixelRect(minX: alongLow, minY: acrossHigh + 1, maxX: alongHigh, maxY: acrossLow - 1)
                    } else if Double(acrossHigh - acrossLow + 1) >= MangaTextRules.pageLineMergeOverlap * Double(narrower) {
                        // End to end: one line broken by a wider space.
                        gap = alongLow - alongHigh - 1
                        guard Double(gap) <= MangaTextRules.pageLineMergeAlongGap * size else { continue }
                        between = vertical
                            ? MangaPixelRect(minX: acrossLow, minY: alongHigh + 1, maxX: acrossHigh, maxY: alongLow - 1)
                            : MangaPixelRect(minX: alongHigh + 1, minY: acrossLow, maxX: alongLow - 1, maxY: acrossHigh)
                    } else {
                        continue
                    }
                    let members = Set(groups[i]).union(groups[j])
                    if gap > 0, barrier(between, members, size: size) { continue }
                    let ids = Array(members).sorted()
                    let location = freeTextLocation(analysis, ids: ids, detectsFurigana: detectsFurigana, allowsVertical: allowsVertical)
                    groups[i] = ids
                    layouts[i] = location.layout
                    boxes[i] = location.textBounds
                    groups.remove(at: j)
                    layouts.remove(at: j)
                    boxes.remove(at: j)
                    merged = true
                    break outer
                }
            }
        }
        return groups.map { freeTextLocation(analysis, ids: $0, detectsFurigana: detectsFurigana, allowsVertical: allowsVertical) }
    }

    /// The black caption boxes of a page (2.6.0): the balloons of its
    /// inverted analysis whose text has at least `pageDarkBoxMinimumCells`
    /// cells about a glyph square (`textLikeness`). On a night scene the
    /// inverted page is full of "balloons" (lit windows, highlights).
    static func pageDarkBlocks(
        inInverted inverted: MangaPageAnalysis,
        detectsFurigana: Bool = true,
        allowsVertical: Bool = true
    ) -> [MangaTextLocation] {
        enclosedRegions(in: inverted, detectsFurigana: detectsFurigana, allowsVertical: allowsVertical).filter {
            textLikeness(inverted, ids: $0.glyphIDs, layout: $0.layout).goodCells >= MangaTextRules.pageDarkBoxMinimumCells
        }
    }

    /// Whether a block is a white balloon holding one short line of text
    /// (2.9.0), where a reading of one letter and marks (あ…, え！？) is
    /// believed (`MangaTextPolicy.isShortUtterance`): found as a closed
    /// balloon (`source == .enclosed`, not on the inverted page, not page
    /// free text), with a glyph size, one line by `textLines`, that line at
    /// most `shortBalloonAcross` glyphs across and `shortBalloonAlong` along.
    /// A face or a drawing a white area holds is seldom one glyph-wide line.
    static func isShortBalloon(_ analysis: MangaPageAnalysis, location: MangaTextLocation) -> Bool {
        guard location.source == .enclosed, !location.isInverted, !location.foundOnPage,
              location.layout.glyphSize >= 1
        else { return false }
        let lines = textLines(analysis, location: location)
        guard lines.count == 1, let line = lines.first else { return false }
        let size = location.layout.glyphSize
        let vertical = location.layout.isVertical
        let across = Double(vertical ? line.rect.width : line.rect.height)
        let along = Double(vertical ? line.rect.height : line.rect.width)
        return across <= MangaTextRules.shortBalloonAcross * size && along <= MangaTextRules.shortBalloonAlong * size
    }

    /// A located free-text block (2.6.0). Unlike a tap's free text it keeps
    /// its furigana apart, and carries a box round its ink as its region
    /// (label -1, all of it inside) so the page can wipe it.
    static func freeTextLocation(
        _ analysis: MangaPageAnalysis,
        ids: [Int32],
        detectsFurigana: Bool,
        allowsVertical: Bool,
        isInverted: Bool = false
    ) -> MangaTextLocation {
        let layout = analyzeGlyphs(analysis, ids: ids, detectsFurigana: detectsFurigana, allowsVertical: allowsVertical)
        let all = analysis.bounds(of: ids) ?? MangaPixelRect(x: 0, y: 0, width: 1, height: 1)
        let glyphs = ids.filter { !layout.furiganaIDs.contains($0) }
        let margin = max(2, Int((0.25 * layout.glyphSize).rounded()))
        let box = all.expanded(by: margin).clipped(width: analysis.width, height: analysis.height) ?? all
        var inkArea = 0
        for id in ids { inkArea += analysis.inkBlobs[Int(id)].area }
        let region = MangaEnclosedRegion(
            label: -1,
            bounds: box,
            enclosed: [Bool](repeating: true, count: box.width * box.height),
            whiteArea: box.area,
            enclosedArea: 0,
            nestedWhite: 0,
            inkArea: inkArea,
            inkIDs: ids
        )
        return MangaTextLocation(
            source: .freeText,
            bounds: all,
            textBounds: analysis.bounds(of: glyphs) ?? all,
            layout: layout,
            inkIDs: ids,
            region: region,
            isInverted: isInverted,
            foundOnPage: true
        )
    }

    /// Text with no closed box round it, found page-wide (2.6.0): each
    /// glyph-like blob on paper not yet taken is grown as a tap there would
    /// grow it (`freeTextCluster`'s two passes, the same joins and barriers),
    /// and the cluster kept when it looks like lines of glyphs
    /// (`isPageTextCluster`). Blobs in `claimed` (balloons) are left out.
    /// Clusters as sorted ids, in the order their seeds come (label order).
    static func pageFreeTextClusters(
        _ analysis: MangaPageAnalysis,
        claimed: Set<Int32>,
        allowsVertical: Bool,
        restrictedTo only: Set<Int32>? = nil
    ) -> [[Int32]] {
        let pageWidth = Double(analysis.pageWidth)
        let pageHeight = Double(analysis.pageHeight)
        let blobs = analysis.inkBlobs
        let count = blobs.count
        guard count > 1 else { return [] }
        let maxClusterWidth = Int((MangaTextRules.freeTextMaxWidthShare * pageWidth).rounded())
        let maxClusterHeight = Int((MangaTextRules.freeTextMaxHeightShare * pageHeight).rounded())
        let maxClusterArea = MangaTextRules.freeTextMaxAreaShare * pageWidth * pageHeight
        // Candidates: what a tap's `near` takes (area >= 4, at most 0.2 page
        // wide), not in a balloon.
        var candidate = [Bool](repeating: false, count: count)
        for index in 1 ..< count {
            let blob = blobs[index]
            if blob.area < 4 || blob.dimension > 0.2 * pageWidth || claimed.contains(Int32(index)) { continue }
            if let only, !only.contains(Int32(index)) { continue }
            candidate[index] = true
        }
        // A grid of candidate ids by the cells their boxes cover.
        let cell = max(16, Int(0.03 * pageWidth))
        let gridWidth = (analysis.width + cell - 1) / cell
        let gridHeight = (analysis.height + cell - 1) / cell
        var grid = [[Int32]](repeating: [], count: gridWidth * gridHeight)
        for index in 1 ..< count where candidate[index] {
            let blob = blobs[index]
            for gy in (blob.minY / cell) ... min(blob.maxY / cell, gridHeight - 1) {
                for gx in (blob.minX / cell) ... min(blob.maxX / cell, gridWidth - 1) {
                    grid[gy * gridWidth + gx].append(Int32(index))
                }
            }
        }
        var stamp = [Int](repeating: 0, count: count)
        var stampValue = 0
        /// Candidate ids whose boxes meet `rect`, ascending.
        func query(_ rect: MangaPixelRect) -> [Int32] {
            stampValue += 1
            var found: [Int32] = []
            let gx0 = max(rect.minX / cell, 0), gx1 = min(max(rect.maxX, 0) / cell, gridWidth - 1)
            let gy0 = max(rect.minY / cell, 0), gy1 = min(max(rect.maxY, 0) / cell, gridHeight - 1)
            guard gx0 <= gx1, gy0 <= gy1 else { return [] }
            for gy in gy0 ... gy1 {
                for gx in gx0 ... gx1 {
                    for id in grid[gy * gridWidth + gx] where stamp[Int(id)] != stampValue {
                        stamp[Int(id)] = stampValue
                        if blobs[Int(id)].rect.intersects(rect) { found.append(id) }
                    }
                }
            }
            return found.sorted()
        }
        func glyphLike(_ blob: MangaBlob) -> Bool {
            blob.fill >= 0.1 && blob.aspect <= 6
                && !(blob.fill >= 0.88 && blob.aspect <= 2.5
                    && Double(min(blob.width, blob.height)) >= 0.007 * pageWidth)
        }
        func extent(_ blob: MangaBlob) -> Double {
            allowsVertical ? blob.dimension : Double(blob.height)
        }
        // The share of paper round a blob within `r` of its box (as a tap's
        // `paperAround`), cached by blob and radius.
        var paperCache: [Int: Double] = [:]
        func paperAround(_ id: Int32, radius r: Int) -> Double {
            let key = Int(id) << 12 | min(r, 4095)
            if let cached = paperCache[key] { return cached }
            let blob = blobs[Int(id)]
            let x0 = max(blob.minX - r, 0)
            let x1 = min(blob.maxX + r, analysis.width - 1)
            let y0 = max(blob.minY - r, 0)
            let y1 = min(blob.maxY + r, analysis.height - 1)
            var paper = 0
            var total = 0
            analysis.image.pixels.withUnsafeBufferPointer { pixels in
                for y in y0 ... y1 {
                    let row = y * analysis.width
                    for x in x0 ... x1 {
                        if x >= blob.minX && x <= blob.maxX && y >= blob.minY && y <= blob.maxY { continue }
                        let value = pixels[row + x]
                        if value < analysis.inkThreshold { continue }
                        total += 1
                        if value >= analysis.whiteThreshold { paper += 1 }
                    }
                }
            }
            let share = total == 0 ? 1.0 : Double(paper) / Double(total)
            paperCache[key] = share
            return share
        }
        var assigned = [Bool](repeating: false, count: count)
        var clusters: [[Int32]] = []
        let seedMin = MangaTextRules.pageSeedMinShare * pageWidth
        let seedMax = MangaTextRules.pageSeedMaxShare * pageWidth
        let seedReach = max(Int(0.012 * pageWidth), 6)
        // 2.6.0 r5: two passes. In the first a cluster that is not text
        // spends all its members (as a tap would leave them). The second
        // seeds again only from those members, for lettering a drawing grew
        // into (an open balloon beside a figure); there a cluster that is
        // not text spends only its seeds.
        var spent = [Bool](repeating: false, count: count)
        for pass in 0 ..< 2 {
            if pass == 1 {
                for index in 1 ..< count where spent[index] { assigned[index] = false }
            }
            for seedIndex in 1 ..< count where candidate[seedIndex] && !assigned[seedIndex] && (pass == 0 || spent[seedIndex]) {
                let seedBlob = blobs[seedIndex]
                let seedExtent = extent(seedBlob)
                guard seedExtent >= seedMin, seedExtent <= seedMax, glyphLike(seedBlob),
                      paperAround(Int32(seedIndex), radius: max(2, Int(0.2 * seedExtent))) >= MangaTextRules.freeTextPaperSeedShare
                else { continue }
                // As a tap at the seed's centre: the glyph-like blobs within
                // 1.2% of the page width of it.
                let tapX = Int(seedBlob.centerX)
                let tapY = Int(seedBlob.centerY)
                func distance(_ blob: MangaBlob) -> Int {
                    max(0, max(blob.minX - tapX, tapX - blob.maxX), max(blob.minY - tapY, tapY - blob.maxY))
                }
                let seeds = query(MangaPixelRect(minX: tapX - seedReach, minY: tapY - seedReach, maxX: tapX + seedReach, maxY: tapY + seedReach))
                    .filter { !assigned[Int($0)] && glyphLike(blobs[Int($0)]) && distance(blobs[Int($0)]) <= seedReach }
                guard let size = seeds.map({ extent(blobs[Int($0)]) }).max(), size >= 6 else { continue }
                let radius = max(2, Int(0.2 * size))
                let onPaper = (seeds.map { paperAround($0, radius: radius) }.max() ?? 0) >= MangaTextRules.freeTextPaperSeedShare
                func eligible(_ id: Int32) -> Bool {
                    let blob = blobs[Int(id)]
                    return !assigned[Int(id)] && glyphLike(blob) && extent(blob) >= 0.2 * size && extent(blob) <= 1.7 * size
                        && (!onPaper || paperAround(id, radius: radius) >= MangaTextRules.freeTextPaperNeighbourShare)
                }
                func hasBarrierBetween(_ aID: Int32, _ a: MangaBlob, _ bID: Int32, _ b: MangaBlob) -> Bool {
                    let x0 = a.centerX, y0 = a.centerY
                    let x1 = b.centerX, y1 = b.centerY
                    let steps = max(Int(abs(x1 - x0).rounded()), Int(abs(y1 - y0).rounded()))
                    guard steps > 1 else { return false }
                    let maxX = analysis.width - 1
                    let maxY = analysis.height - 1
                    let lineBarrierDim = max(2.2 * size, 0.08 * pageWidth)
                    let backgroundRunLimit = max(3, Int(MangaTextRules.freeTextBackgroundRun * size))
                    var run = 0
                    for step in 1 ..< steps {
                        let t = Double(step) / Double(steps)
                        let sx = min(max(Int((x0 + (x1 - x0) * t).rounded()), 0), maxX)
                        let sy = min(max(Int((y0 + (y1 - y0) * t).rounded()), 0), maxY)
                        let index = sy * analysis.width + sx
                        let id = analysis.inkLabels[index]
                        if id == aID || id == bID {
                            run = 0
                            continue
                        }
                        if id != 0 {
                            let obstacle = blobs[Int(id)]
                            if obstacle.dimension > 0.2 * pageWidth { return true }
                            if obstacle.dimension > lineBarrierDim && !glyphLike(obstacle) { return true }
                        }
                        guard onPaper else { continue }
                        if analysis.image.pixels[index] >= analysis.whiteThreshold {
                            run = 0
                            continue
                        }
                        if id != 0 {
                            let obstacle = blobs[Int(id)]
                            if glyphLike(obstacle) && extent(obstacle) <= 1.7 * size {
                                run = 0
                                continue
                            }
                        }
                        run += 1
                        if run >= backgroundRunLimit { return true }
                    }
                    return false
                }
                func joins(_ aID: Int32, _ bID: Int32, _ wide: WideAxis) -> Bool {
                    let a = blobs[Int(aID)], b = blobs[Int(bID)]
                    let (dx, dy) = a.gaps(to: b)
                    if Double(max(dx, dy)) <= 0.35 * size { return true }
                    if Double(max(dx, dy)) <= 0.5 * size { return !hasBarrierBetween(aID, a, bID, b) }
                    let smallest = MangaTextRules.freeTextSmallestBridge * size
                    if extent(a) < smallest || extent(b) < smallest { return false }
                    let close = MangaTextRules.freeTextLineGap
                    let along = MangaTextRules.freeTextWordGap
                    if abs(a.centerX - b.centerX) <= 0.55 * size {
                        let limit = wide == .vertical || wide == .both ? along : close
                        if Double(dy) <= limit * size && !hasBarrierBetween(aID, a, bID, b) { return true }
                    }
                    if abs(a.centerY - b.centerY) <= 0.55 * size {
                        let limit = wide == .horizontal || wide == .both ? along : close
                        if Double(dx) <= limit * size && !hasBarrierBetween(aID, a, bID, b) { return true }
                    }
                    return false
                }
                var cluster = seeds.filter { extent(blobs[Int($0)]) >= 0.2 * size }
                guard !cluster.isEmpty else { continue }
                var members = Set(cluster)
                var box = analysis.bounds(of: cluster)!
                let reach = Int((1.6 * size).rounded()) + 1
                func grow(_ wide: WideAxis) {
                    var queue = cluster
                    var head = 0
                    while head < queue.count {
                        let member = queue[head]
                        head += 1
                        for id in query(blobs[Int(member)].rect.expanded(by: reach))
                            where !members.contains(id) && eligible(id)
                        {
                            let grown = box.union(blobs[Int(id)].rect)
                            guard grown.width <= maxClusterWidth, grown.height <= maxClusterHeight,
                                  Double(grown.area) <= maxClusterArea,
                                  joins(member, id, wide)
                            else { continue }
                            members.insert(id)
                            cluster.append(id)
                            queue.append(id)
                            box = grown
                        }
                    }
                }
                grow(.none)
                let large = cluster.filter { extent(blobs[Int($0)]) >= 0.7 * size }
                let wide: WideAxis
                if !allowsVertical {
                    wide = .horizontal
                } else if large.count >= 2 {
                    wide = analyzeGlyphs(analysis, ids: cluster, detectsFurigana: false, allowsVertical: true).isVertical
                        ? .vertical : .horizontal
                } else {
                    wide = .both
                }
                grow(wide)
                // Punctuation, bars and dots inside the block next to a member.
                let margin = Int(0.15 * size)
                let inside = box.expanded(by: margin)
                var pending = query(inside).filter { id in
                    let blob = blobs[Int(id)]
                    return !members.contains(id) && !assigned[Int(id)]
                        && inside.contains(x: Int(blob.centerX), y: Int(blob.centerY)) && extent(blob) <= 1.0 * size
                }
                var extras: [Int32] = []
                var added = true
                while added {
                    added = false
                    var index = 0
                    while index < pending.count {
                        let blob = blobs[Int(pending[index])]
                        let adjacent = (cluster + extras).contains { member in
                            let (dx, dy) = blobs[Int(member)].gaps(to: blob)
                            return Double(max(dx, dy)) <= 0.5 * size
                        }
                        if adjacent {
                            extras.append(pending.remove(at: index))
                            added = true
                        } else {
                            index += 1
                        }
                    }
                }
                if extras.count <= cluster.count * 4 { cluster += extras }
                if onPaper, isPageTextCluster(analysis, ids: cluster, size: size, allowsVertical: allowsVertical) {
                    for id in cluster { assigned[Int(id)] = true }
                    clusters.append(cluster.sorted())
                } else if pass == 0 {
                    for id in cluster {
                        assigned[Int(id)] = true
                        spent[Int(id)] = true
                    }
                } else {
                    // Not text again: only its seeds are spent.
                    for id in seeds { assigned[Int(id)] = true }
                }
            }
        }
        return clusters
    }

    /// Whether a page-wide free-text cluster looks like a block of text
    /// (2.6.0): glyphs at least `pageMinGlyphShare` of the page wide, two
    /// of them glyph-sized or more, at least one and a half glyphs along its
    /// lines, at most `pageMaxBlockAreaShare` of the page.
    static func isPageTextCluster(
        _ analysis: MangaPageAnalysis,
        ids: [Int32],
        size: Double,
        allowsVertical: Bool
    ) -> Bool {
        let pageWidth = Double(analysis.pageWidth)
        guard size >= MangaTextRules.pageMinGlyphShare * pageWidth,
              let box = analysis.bounds(of: ids),
              Double(box.area) <= MangaTextRules.pageMaxBlockAreaShare * pageWidth * Double(analysis.pageHeight)
        else { return false }
        let blobs = ids.map { analysis.inkBlobs[Int($0)] }
        let extent: (MangaBlob) -> Double = { allowsVertical ? $0.dimension : Double($0.height) }
        let large = blobs.filter { extent($0) >= 0.7 * size }
        guard large.count >= 2 else { return false }
        let layout = analyzeGlyphs(analysis, ids: ids, detectsFurigana: false, allowsVertical: allowsVertical)
        let along = layout.isVertical ? Double(box.height) : Double(box.width)
        return along >= 1.5 * size
    }
}

/// How much a page-wide free-text cluster looks like lines of glyphs (2.6.0).
struct MangaTextLikeness: Equatable, Sendable {
    /// Of the ink inside the glyph box, the share that belongs to blobs not
    /// in the cluster that are drawing (2.6.0 r3: longer than
    /// `likenessDrawingSize` glyphs or not glyph-like; lettering of another
    /// size beside it does not count).
    var foreignInk = 0.0
    /// Of the box's pixels that are not the cluster's ink, the share at paper white.
    var paper = 0.0
    /// Character cells along the lines (blobs overlapping along a line).
    var cells = 0
    /// Cells about a glyph long and a glyph wide.
    var goodCells = 0
    /// Cells wider across their line than `trimLargeCellAcross` glyphs
    /// (2.6.0 r5).
    var largeCells = 0
}

extension MangaTextLocator {
    /// The likeness measures of a cluster (`MangaTextLikeness`), its glyph
    /// size and lines taken from `layout`.
    static func textLikeness(
        _ analysis: MangaPageAnalysis,
        ids: [Int32],
        layout: MangaGlyphLayout
    ) -> MangaTextLikeness {
        var result = MangaTextLikeness()
        guard let box = analysis.bounds(of: ids) else { return result }
        let members = Set(ids)
        var drawingCache: [Int32: Bool] = [:]
        /// A blob more than `likenessDrawingSize` glyphs long, or not
        /// glyph-like (fill under 0.1, or longer than 6 times its width).
        func drawing(_ id: Int32) -> Bool {
            if let known = drawingCache[id] { return known }
            let blob = analysis.inkBlobs[Int(id)]
            let verdict = blob.dimension > MangaTextRules.likenessDrawingSize * max(layout.glyphSize, 1)
                || blob.fill < 0.1 || blob.aspect > 6
            drawingCache[id] = verdict
            return verdict
        }
        var ink = 0
        var foreign = 0
        var other = 0
        var paper = 0
        analysis.image.pixels.withUnsafeBufferPointer { pixels in
            analysis.inkLabels.withUnsafeBufferPointer { labels in
                for y in box.minY ... box.maxY {
                    let row = y * analysis.width
                    for x in box.minX ... box.maxX {
                        let label = labels[row + x]
                        if label != 0 {
                            ink += 1
                            if !members.contains(label) {
                                other += 1
                                // Drawing, not lettering of another size.
                                if drawing(label) { foreign += 1 }
                            }
                        } else {
                            other += 1
                            if pixels[row + x] >= analysis.whiteThreshold { paper += 1 }
                        }
                    }
                }
            }
        }
        result.foreignInk = ink == 0 ? 1 : Double(foreign) / Double(ink)
        result.paper = other == 0 ? 1 : Double(paper) / Double(other)
        let size = layout.glyphSize
        guard size >= 1 else { return result }
        let location = MangaTextLocation(
            source: .freeText, bounds: box, textBounds: box, layout: layout, inkIDs: ids, region: nil, isInverted: false
        )
        for line in textLines(analysis, location: location) {
            let spans = line.glyphIDs.map { id -> (low: Int, high: Int, crossLow: Int, crossHigh: Int) in
                let blob = analysis.inkBlobs[Int(id)]
                return layout.isVertical
                    ? (blob.minY, blob.maxY, blob.minX, blob.maxX)
                    : (blob.minX, blob.maxX, blob.minY, blob.maxY)
            }.sorted { $0.low != $1.low ? $0.low < $1.low : $0.high < $1.high }
            var cell: (low: Int, high: Int, crossLow: Int, crossHigh: Int)?
            func close() {
                guard let done = cell else { return }
                result.cells += 1
                let along = Double(done.high - done.low + 1)
                let across = Double(done.crossHigh - done.crossLow + 1)
                if along >= 0.5 * size, along <= 1.3 * size, across >= 0.4 * size, across <= 1.3 * size {
                    result.goodCells += 1
                }
                if across > MangaTextRules.trimLargeCellAcross * size {
                    result.largeCells += 1
                }
            }
            for span in spans {
                if var current = cell, span.low <= current.high {
                    current.high = max(current.high, span.high)
                    current.crossLow = min(current.crossLow, span.crossLow)
                    current.crossHigh = max(current.crossHigh, span.crossHigh)
                    cell = current
                } else {
                    close()
                    cell = span
                }
            }
            close()
        }
        return result
    }
}

// MARK: - Page margins (2.6.0)

extension MangaTextLocator {
    /// The part of the page the drawing takes (2.6.0): the box round every
    /// ink blob at least `liveAreaBlobShare` of the page width long (panel
    /// borders, large drawing) that does not touch the page's edge (a
    /// scanner's dark border or a bled picture says nothing of the margin).
    /// The whole page when there is none.
    static func liveArea(_ analysis: MangaPageAnalysis) -> MangaPixelRect {
        let floor = MangaTextRules.liveAreaBlobShare * Double(analysis.pageWidth)
        var box: MangaPixelRect?
        for blob in analysis.inkBlobs.dropFirst() where blob.dimension >= floor && !blob.touchesBorder {
            box = box.map { $0.union(blob.rect) } ?? blob.rect
        }
        return box ?? MangaPixelRect(x: 0, y: 0, width: analysis.width, height: analysis.height)
    }

    /// The page blocks that are margin furniture (2.6.0): a note, a running
    /// head or a page number set in the margin. A block is one when its
    /// glyph box lies wholly outside the live area (`liveArea`) and wholly
    /// within `marginBandShare` of an edge of the page, and its
    /// glyphs are smaller than `marginGlyphRatio` of the page's body text
    /// (the median glyph size of its blocks with at least
    /// `pageFreeTextMinimumCells` cells about a glyph square; two such
    /// blocks at least, else nothing is furniture). A balloon or caption
    /// set in the margin in the body's own size stays text.
    static func marginFurniture(_ analysis: MangaPageAnalysis, blocks: [MangaTextLocation]) -> [Bool] {
        let live = liveArea(analysis)
        var sizes: [Double] = []
        for block in blocks
            where textLikeness(analysis, ids: block.glyphIDs, layout: block.layout).goodCells >= MangaTextRules.pageFreeTextMinimumCells
        {
            sizes.append(block.layout.glyphSize)
        }
        guard sizes.count >= 2 else { return blocks.map { _ in false } }
        sizes.sort()
        let typical = sizes.count % 2 == 1 ? sizes[sizes.count / 2] : (sizes[sizes.count / 2 - 1] + sizes[sizes.count / 2]) / 2
        return blocks.map { block in
            let text = block.textBounds
            let outside = text.maxX < live.minX || text.minX > live.maxX || text.maxY < live.minY || text.minY > live.maxY
            // Within the band along an edge of the page (a bled picture can
            // leave the live area small and far from the margin).
            let bandX = MangaTextRules.marginBandShare * Double(analysis.width)
            let bandY = MangaTextRules.marginBandShare * Double(analysis.height)
            let inBand = Double(text.maxX) <= bandX || Double(text.minX) >= Double(analysis.width) - bandX
                || Double(text.maxY) <= bandY || Double(text.minY) >= Double(analysis.height) - bandY
            return outside && inBand && block.layout.glyphSize < MangaTextRules.marginGlyphRatio * typical
        }
    }
}

extension MangaTextRules {
    /// Blobs this share of the page width long or longer outline the live area.
    static let liveAreaBlobShare = 0.3
    /// Margin furniture is set smaller than this share of the body's glyphs.
    static let marginGlyphRatio = 0.9
    /// …and lies wholly within this share of the page from one of its edges.
    static let marginBandShare = 0.12

    /// A page is analysed at most `maximumSide` (2200) on its long side, but
    /// never narrower than this or the page itself (a strip 800×12000 would
    /// otherwise be read 147 pixels wide), within `maximumAnalysisPixels`
    /// in all (2.6.0).
    static let minimumAnalysisWidth = 1_000
    static let maximumAnalysisPixels = 12_000_000

    /// The size a page of `width`×`height` is analysed at (2.6.0): scaled by
    /// min(1, maximumSide / long side); raised so the width is at least
    /// min(width, `minimumAnalysisWidth`); lowered so width×height stays
    /// within `maximumAnalysisPixels`; never enlarged. Each side rounded,
    /// at least 1.
    static func analysisSize(width: Int, height: Int, maximumSide: Int) -> (width: Int, height: Int) {
        let w = Double(max(width, 1))
        let h = Double(max(height, 1))
        var factor = min(1, Double(maximumSide) / max(w, h))
        let narrowest = min(w, Double(minimumAnalysisWidth))
        if w * factor < narrowest { factor = narrowest / w }
        if w * h * factor * factor > Double(maximumAnalysisPixels) {
            factor = (Double(maximumAnalysisPixels) / (w * h)).squareRoot()
        }
        factor = min(factor, 1)
        return (max(Int((w * factor).rounded()), 1), max(Int((h * factor).rounded()), 1))
    }
}

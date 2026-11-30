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
    let whiteLabels: [Int32]
    let whiteBlobs: [MangaBlob]
    let inkLabels: [Int32]
    let inkBlobs: [MangaBlob]

    init(image: MangaGrayImage) {
        self.image = image
        scale = Double(image.width) / MangaTextRules.referenceWidth
        let count = image.width * image.height
        var white = [Bool](repeating: false, count: count)
        var ink = [Bool](repeating: false, count: count)
        image.pixels.withUnsafeBufferPointer { pixels in
            for index in 0 ..< count {
                let value = pixels[index]
                white[index] = value >= MangaTextRules.whiteThreshold
                ink[index] = value < MangaTextRules.inkThreshold
            }
        }
        (whiteLabels, whiteBlobs) = MangaComponentLabeling.label(
            mask: white, width: image.width, height: image.height, eightConnected: false
        )
        (inkLabels, inkBlobs) = MangaComponentLabeling.label(
            mask: ink, width: image.width, height: image.height, eightConnected: true
        )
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

    /// The ink that is text, furigana left out.
    var glyphIDs: [Int32] {
        inkIDs.filter { !layout.furiganaIDs.contains($0) }
    }
}

enum MangaLocateOutcome: Equatable, Sendable {
    case text(MangaTextLocation)
    /// Nothing that looks like text under the finger, and why.
    case nothing(String)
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
                return .text(makeEnclosedLocation(
                    analysis, region: region, isInverted: isInverted,
                    detectsFurigana: detectsFurigana, allowsVertical: allowsVertical
                ))
            case let .rejected(why):
                reason = why
                if why == "白底连到页边" || why == "白底太大",
                   let closed = closedBalloonRegion(analysis, x: x, y: y)
                {
                    return .text(makeEnclosedLocation(
                        analysis, region: closed, isInverted: isInverted,
                        detectsFurigana: detectsFurigana, allowsVertical: allowsVertical
                    ))
                }
            }
        }
        let cluster = freeTextCluster(analysis, x: x, y: y)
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
            found.append(makeEnclosedLocation(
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
        let pageArea = Double(analysis.width * analysis.height)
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
        let pageArea = Double(analysis.width * analysis.height)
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

    /// Tries to seal a small 1–6 px break in a balloon's outline locally around
    /// a tap so slightly open balloons stay intact without affecting page scan.
    static func closedBalloonRegion(_ analysis: MangaPageAnalysis, x: Int, y: Int) -> MangaEnclosedRegion? {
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
                barrier[localRow + lx] = analysis.image.pixels[pageRow + lx] < MangaTextRules.whiteThreshold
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
                if analysis.image.pixels[pageIndex] >= MangaTextRules.whiteThreshold {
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

    /// Sorted values grouped where neighbours are more than `gap` apart; the group means.
    static func clusterMeans(_ values: [Double], gap: Double) -> [Double] {
        var means: [Double] = []
        var current: [Double] = []
        for value in values.sorted() {
            if let last = current.last, value - last > gap {
                means.append(current.reduce(0, +) / Double(current.count))
                current = []
            }
            current.append(value)
        }
        if !current.isEmpty {
            means.append(current.reduce(0, +) / Double(current.count))
        }
        return means
    }

    /// Glyph size, writing direction, and which blobs are furigana: small blobs
    /// just outside a column (to its right) or a row (above it), while small
    /// parts of real glyphs stay inside it.
    static func analyzeGlyphs(
        _ analysis: MangaPageAnalysis,
        ids: [Int32],
        detectsFurigana: Bool,
        allowsVertical: Bool = true
    ) -> MangaGlyphLayout {
        let all = ids.map { ($0, analysis.inkBlobs[Int($0)]) }
        let sized = all.filter { $0.1.area >= 4 }
        guard !sized.isEmpty else { return MangaGlyphLayout() }
        let dimensions = sized.map(\.1.dimension).sorted(by: >)
        let size = dimensions[min(dimensions.count - 1, dimensions.count / 6)]
        let large = sized.filter { $0.1.dimension >= 0.7 * size }
        let columns = clusterMeans(large.map(\.1.centerX), gap: 0.6 * size)
        let rows = clusterMeans(large.map(\.1.centerY), gap: 0.6 * size)
        var layout = MangaGlyphLayout()
        layout.glyphSize = size
        layout.isVertical = allowsVertical && columns.count <= rows.count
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

    /// Text with no balloon around it: start from the glyph-sized blobs under
    /// the finger and keep adding neighbours of similar size. Outlines, long
    /// lines and screentone dots stay out. Returns the ids sorted.
    static func freeTextCluster(_ analysis: MangaPageAnalysis, x tapX: Int, y tapY: Int) -> [Int32] {
        let pageWidth = Double(analysis.width)
        let seedRadius = Int(0.045 * pageWidth)
        let reach = Int(0.45 * pageWidth)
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
        func hasBarrierBetween(_ a: MangaBlob, _ b: MangaBlob) -> Bool {
            let x0 = a.centerX, y0 = a.centerY
            let x1 = b.centerX, y1 = b.centerY
            let steps = max(Int(abs(x1 - x0).rounded()), Int(abs(y1 - y0).rounded()))
            guard steps > 1 else { return false }
            let maxX = analysis.width - 1
            let maxY = analysis.height - 1
            for step in 1 ..< steps {
                let t = Double(step) / Double(steps)
                let sx = min(max(Int((x0 + (x1 - x0) * t).rounded()), 0), maxX)
                let sy = min(max(Int((y0 + (y1 - y0) * t).rounded()), 0), maxY)
                let id = analysis.inkLabels[sy * analysis.width + sx]
                if id != 0 && analysis.inkBlobs[Int(id)].dimension > 0.2 * pageWidth {
                    return true
                }
            }
            return false
        }
        func joins(_ a: MangaBlob, _ b: MangaBlob, _ size: Double) -> Bool {
            let (dx, dy) = a.gaps(to: b)
            if Double(max(dx, dy)) <= 0.5 * size { return true }
            if abs(a.centerX - b.centerX) <= 0.55 * size {
                if Double(dy) <= size { return true }
                if Double(dy) <= 1.5 * size && !hasBarrierBetween(a, b) { return true }
            }
            if abs(a.centerY - b.centerY) <= 0.55 * size {
                if Double(dx) <= size { return true }
                if Double(dx) <= 1.5 * size && !hasBarrierBetween(a, b) { return true }
            }
            return false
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
        guard let size = seeds.map(\.1.dimension).max(), size >= 6 else { return [] }
        var cluster = seeds.filter { $0.1.dimension >= 0.2 * size }
        var members = Set(cluster.map(\.0))
        var rest = near.filter { candidate in
            glyphLike(candidate.1) && candidate.1.dimension >= 0.2 * size
                && candidate.1.dimension <= 1.7 * size && !members.contains(candidate.0)
        }
        var changed = true
        var rounds = 0
        while changed && rounds < 40 {
            changed = false
            rounds += 1
            var index = 0
            while index < rest.count {
                if cluster.contains(where: { joins($0.1, rest[index].1, size) }) {
                    let joined = rest.remove(at: index)
                    cluster.append(joined)
                    members.insert(joined.0)
                    changed = true
                } else {
                    index += 1
                }
            }
        }
        guard !cluster.isEmpty else { return [] }
        // Punctuation, long-vowel bars and dots that lie inside the block.
        let margin = Int(0.15 * size)
        let box = MangaPixelRect(
            minX: cluster.map(\.1.minX).min()! - margin,
            minY: cluster.map(\.1.minY).min()! - margin,
            maxX: cluster.map(\.1.maxX).max()! + margin,
            maxY: cluster.map(\.1.maxY).max()! + margin
        )
        let extras = near.filter { candidate in
            box.contains(x: Int(candidate.1.centerX), y: Int(candidate.1.centerY))
                && candidate.1.dimension <= 1.7 * size && !members.contains(candidate.0)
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
                    analysis.image.pixels[(bounds.minY + y) * analysis.width + bounds.minX + x]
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
                    analysis.image.pixels[(box.minY + y) * analysis.width + box.minX + x]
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
    /// bottom, the cells placed left to right. A long-vowel bar or a column
    /// of dots is turned a quarter so it reads as its horizontal form.
    static func restackedVertical(
        _ analysis: MangaPageAnalysis,
        location: MangaTextLocation
    ) -> MangaGrayImage? {
        let layout = location.layout
        guard layout.isVertical, layout.glyphSize >= 6, !layout.lineCenters.isEmpty else { return nil }
        let size = layout.glyphSize
        let glyphs = location.glyphIDs.map { ($0, analysis.inkBlobs[Int($0)]) }.filter { $0.1.area >= 2 }
        guard !glyphs.isEmpty else { return nil }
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
        var cells: [[(Int32, MangaBlob)]] = []
        for column in byColumn where !column.isEmpty {
            let sorted = column.sorted { $0.1.minY != $1.1.minY ? $0.1.minY < $1.1.minY : $0.0 < $1.0 }
            var current: [(Int32, MangaBlob)] = []
            var top = 0
            var bottom = 0
            for glyph in sorted {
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
                    cells.append(current)
                    current = [glyph]
                    top = glyph.1.minY
                    bottom = glyph.1.maxY
                }
            }
            if !current.isEmpty { cells.append(current) }
        }
        guard !cells.isEmpty else { return nil }

        let padding = Int(0.6 * size)
        let spacing = max(Int(0.12 * size), 2)
        struct Placed { let ids: Set<Int32>; let rect: MangaPixelRect; let rotates: Bool }
        var placed: [Placed] = []
        var totalWidth = padding
        var maxDrawnHeight = 0
        for cell in cells {
            let rect = cell.dropFirst().reduce(cell[0].1.rect) { $0.union($1.1.rect) }
            let rotates = rotatesInHorizontalLine(cell.map(\.1), size: size)
            placed.append(Placed(ids: Set(cell.map(\.0)), rect: rect, rotates: rotates))
            totalWidth += (rotates ? rect.height : rect.width) + spacing
            maxDrawnHeight = max(maxDrawnHeight, rotates ? rect.width : rect.height)
        }
        totalWidth += padding
        let lineHeight = max(Int(1.3 * size), maxDrawnHeight) + padding * 2
        var out = MangaGrayImage(width: totalWidth, height: lineHeight, fill: 255)
        var cursor = padding
        let middle = lineHeight / 2
        let baseline = min(lineHeight - padding, middle + Int(0.45 * size))
        for cell in placed {
            let rect = cell.rect
            let drawnWidth = cell.rotates ? rect.height : rect.width
            let drawnHeight = cell.rotates ? rect.width : rect.height
            let isSmallKana = !cell.rotates
                && Double(drawnHeight) <= 0.68 * size
                && Double(drawnWidth) <= 0.78 * size
                && Double(drawnWidth) <= Double(drawnHeight) * 1.75
            let top = isSmallKana ? max(padding, baseline - drawnHeight) : middle - drawnHeight / 2
            for y in 0 ..< rect.height {
                for x in 0 ..< rect.width {
                    let pageIndex = (rect.minY + y) * analysis.width + rect.minX + x
                    guard cell.ids.contains(analysis.inkLabels[pageIndex]) else { continue }
                    // A quarter turn counter-clockwise: (x, y) → (y, width - 1 - x).
                    let ox = cell.rotates ? cursor + y : cursor + x
                    let oy = cell.rotates ? top + (rect.width - 1 - x) : top + y
                    if ox >= 0 && oy >= 0 && ox < out.width && oy < out.height {
                        out.pixels[oy * out.width + ox] = analysis.image.pixels[pageIndex]
                    }
                }
            }
            cursor += drawnWidth + spacing
        }
        return out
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

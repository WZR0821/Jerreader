import Foundation

// 漫画整页翻译的擦字部分（2.5.0）：把气泡和说明框里的原文从页面上抹掉、补上底色，
// 译文再由 `MangaPageTypesetter` 排在原位置。这里只有纯计算，不依赖 UIKit；主机测试
// `manga-page-render` 和安卓的 `MangaPageEraser.kt` 用同一份 `shared/parity/manga_erase.json`
// 核对，改规则先改用例。
//
// 补底的分层办法（纯色 → 带颗粒的纯色 → 推拉填充）来自读屏的 `ImageTextEraser`（同一作者，
// MIT），那边按文字框取样；这里直接用识字时已有的墨迹（含注音）和气泡内部，全部是整数运算，
// 两端逐字节一致。

/// An RGBA8 picture (or a part of one), row-major, top row first, four bytes a
/// pixel. Pages are opaque: alpha is read as 255 whatever it holds.
struct MangaRGBAImage: Equatable, Sendable {
    let width: Int
    let height: Int
    var pixels: [UInt8]

    init(width: Int, height: Int, pixels: [UInt8]) {
        precondition(width > 0 && height > 0 && pixels.count == width * height * 4)
        self.width = width
        self.height = height
        self.pixels = pixels
    }
}

/// A rectangle of whole pixels, half-open: x0 ..< x1, y0 ..< y1.
struct MangaEraseSpan: Equatable, Hashable, Sendable {
    var x0: Int
    var y0: Int
    var x1: Int
    var y1: Int

    var width: Int { max(0, x1 - x0) }
    var height: Int { max(0, y1 - y0) }
    var isEmpty: Bool { x1 <= x0 || y1 <= y0 }

    static let empty = MangaEraseSpan(x0: 0, y0: 0, x1: 0, y1: 0)
}

/// A colour, 0 ... 255 a channel.
struct MangaEraseColor: Equatable, Hashable, Sendable {
    var red: Int
    var green: Int
    var blue: Int

    // Only the replacement lettering changes. Keep the sampled colours for
    // inpainting and leave saturated or reverse lettering alone if legible.
    func forTranslation(on paper: Self) -> Self {
        let base = paper.luminance + 0.05
        let endpoint = base * base >= 0.0525 ? 0 : 255
        for step in 0...8 {
            func blend(_ value: Int) -> Int {
                (value * (8 - step) + endpoint * step + 4) / 8
            }
            let candidate = Self(red: blend(red), green: blend(green), blue: blend(blue))
            let ink = candidate.luminance + 0.05
            if max(base, ink) >= 5 * min(base, ink) { return candidate }
        }
        return Self(red: endpoint, green: endpoint, blue: endpoint)
    }

    private var luminance: Double {
        func linear(_ value: Int) -> Double {
            let x = Double(value) / 255
            return x <= 0.04045 ? x / 12.92 : pow((x + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue)
    }
}

/// What erasing one block of text gave.
struct MangaEraseResult: Equatable, Sendable {
    /// How the background under the text was rebuilt.
    enum Fill: String, Sendable {
        /// No ink: nothing was erased.
        case none
        /// One colour (a white balloon, a black caption box): its median.
        case flat
        /// One colour with paper grain or JPEG noise: the median plus the
        /// grain around it, carried in by push–pull.
        case grain
        /// A screen tone, a gradient or a picture: push–pull from the pixels around.
        case blended
    }

    /// Why a block may not have come out clean; the reader marks such blocks.
    enum Issue: String, Sendable {
        /// Ink lies outside the balloon's inside, where nothing is erased.
        case outside
        /// Much of the grown ink ran past the inside: text pressed against the outline.
        case clipped
        /// Something dark reaches in from the outline right next to the text:
        /// most often a glyph drawn touching the outline, which belongs to
        /// the outline and stays.
        case outline
        /// Clear ink-coloured pixels are left just past the erased strokes.
        case residual
        /// The block is larger than `MangaPageEraser.pushPullPixelLimit`: its
        /// background was not rebuilt but filled with one colour (2.5.0 review).
        case oversized
    }

    let width: Int
    let height: Int
    /// Premultiplied RGBA8, the size of the input: opaque over the erased
    /// strokes, fading over a few pixels around them, transparent elsewhere.
    let patch: [UInt8]
    /// The smallest span holding every patch pixel that is not transparent;
    /// `.empty` when nothing was erased. Overlays keep only this part.
    let bounds: MangaEraseSpan
    /// The colour the text sat on, the median of the inside around it.
    let background: MangaEraseColor
    /// The source text's colour, for the translation drawn over the patch.
    let ink: MangaEraseColor
    let fill: Fill
    let issues: [Issue]
    /// Opaque patch pixels.
    let erasedPixels: Int
    /// How far the ink was grown, in pixels.
    let growRadius: Int
    /// The counts the issues were judged on, for the log.
    let measures: Measures

    struct Measures: Equatable, Sendable {
        /// Stroke pixels given.
        var ink = 0
        /// Of those, outside the inside.
        var outside = 0
        /// Grown stroke pixels, and how many of them the inside cut off.
        var grown = 0
        var clipped = 0
        /// Dark pixels reaching in from the outline next to the text.
        var intruding = 0
        /// Ink-coloured pixels left just past the erased area.
        var residual = 0
    }

    var clean: Bool { issues.isEmpty }
}

enum MangaPageEraser {
    /// Fixed-point weight of a fully known pixel in push–pull.
    private static let weightScale = 256

    /// The most pixels a block's background is rebuilt over with push–pull,
    /// which holds several width × height × 3 arrays (hundreds of MB for a
    /// large screen-toned area). A larger block is filled with its
    /// background colour and marked `.oversized` (2.5.0 review).
    static let pushPullPixelLimit = 1_500_000

    /// Swift's `rounded()` for the non-negative values used here (ties up),
    /// written out so Kotlin computes the same.
    static func roundHalfUp(_ value: Double) -> Int {
        Int((value + 0.5).rounded(.down))
    }

    /// How far the strokes are grown before erasing: about 0.08 of a glyph
    /// for the antialiased edge, plus the display-to-analysis resolution ratio
    /// (the mask was read on the coarser analysis grid), plus one.
    static func growRadius(glyphSize: Double, resolutionRatio: Double) -> Int {
        max(1, roundHalfUp(0.08 * max(glyphSize, 0))) + roundHalfUp(max(resolutionRatio, 0)) + 1
    }

    // MARK: - Masks from the page analysis

    /// 1 where `labels` (a page `labelsWidth` wide) holds one of `ids`, over `span`.
    static func labelMask(_ labels: [Int32], labelsWidth: Int, span: MangaEraseSpan, ids: Set<Int32>) -> [UInt8] {
        var mask = [UInt8](repeating: 0, count: span.width * span.height)
        let labelsHeight = labelsWidth > 0 ? labels.count / labelsWidth : 0
        for y in 0 ..< span.height {
            let py = span.y0 + y
            if py < 0 || py >= labelsHeight { continue }
            for x in 0 ..< span.width {
                let px = span.x0 + x
                if px < 0 || px >= labelsWidth { continue }
                if ids.contains(labels[py * labelsWidth + px]) { mask[y * span.width + x] = 1 }
            }
        }
        return mask
    }

    /// The inside of a balloon over `span`: its white area (`whiteLabel` in
    /// `whiteLabels`) and everything that area encloses (`enclosed`, laid over
    /// `enclosedSpan`, as `MangaEnclosedRegion` holds it). The outline is not inside.
    static func interiorMask(
        whiteLabels: [Int32],
        labelsWidth: Int,
        span: MangaEraseSpan,
        whiteLabel: Int32,
        enclosed: [Bool],
        enclosedSpan: MangaEraseSpan
    ) -> [UInt8] {
        var mask = [UInt8](repeating: 0, count: span.width * span.height)
        let labelsHeight = labelsWidth > 0 ? whiteLabels.count / labelsWidth : 0
        for y in 0 ..< span.height {
            let py = span.y0 + y
            if py < 0 || py >= labelsHeight { continue }
            for x in 0 ..< span.width {
                let px = span.x0 + x
                if px < 0 || px >= labelsWidth { continue }
                var inside = whiteLabels[py * labelsWidth + px] == whiteLabel
                if !inside, px >= enclosedSpan.x0, px < enclosedSpan.x1, py >= enclosedSpan.y0, py < enclosedSpan.y1 {
                    inside = enclosed[(py - enclosedSpan.y0) * enclosedSpan.width + px - enclosedSpan.x0]
                }
                if inside { mask[y * span.width + x] = 1 }
            }
        }
        return mask
    }

    /// Nearest-neighbour resampling by unit coordinates: `mask` covers `source`
    /// of a page `sourceWidth` x `sourceHeight` big (the analysis grid); the
    /// result covers `target` of the same page drawn `targetWidth` x
    /// `targetHeight` big (the display grid). Each target pixel reads the
    /// source pixel under its centre; outside `source` reads 0.
    static func resample(
        _ mask: [UInt8],
        source: MangaEraseSpan,
        sourceWidth: Int,
        sourceHeight: Int,
        target: MangaEraseSpan,
        targetWidth: Int,
        targetHeight: Int
    ) -> [UInt8] {
        let tw = target.width
        var out = [UInt8](repeating: 0, count: tw * target.height)
        guard targetWidth > 0, targetHeight > 0, !source.isEmpty else { return out }
        var columns = [Int](repeating: -1, count: tw)
        for tx in 0 ..< tw {
            let sx = ((2 * (target.x0 + tx) + 1) * sourceWidth) / (2 * targetWidth)
            if sx >= source.x0, sx < source.x1 { columns[tx] = sx - source.x0 }
        }
        for ty in 0 ..< target.height {
            let sy = ((2 * (target.y0 + ty) + 1) * sourceHeight) / (2 * targetHeight)
            if sy < source.y0 || sy >= source.y1 { continue }
            let row = (sy - source.y0) * source.width
            for tx in 0 ..< tw where columns[tx] >= 0 {
                out[ty * tw + tx] = mask[row + columns[tx]]
            }
        }
        return out
    }

    /// A square maximum filter of `radius`, done as two passes.
    static func dilate(_ mask: [UInt8], width: Int, height: Int, radius: Int) -> [UInt8] {
        guard radius > 0, width > 0, height > 0 else { return mask }
        var across = [UInt8](repeating: 0, count: mask.count)
        for y in 0 ..< height {
            let row = y * width
            var last = -radius - 1
            for x in 0 ..< width {
                if mask[row + x] == 1 { last = x }
                if x - last <= radius { across[row + x] = 1 }
            }
            last = width + radius + 1
            for x in stride(from: width - 1, through: 0, by: -1) {
                if mask[row + x] == 1 { last = x }
                if last - x <= radius { across[row + x] = 1 }
            }
        }
        var out = [UInt8](repeating: 0, count: mask.count)
        for x in 0 ..< width {
            var last = -radius - 1
            for y in 0 ..< height {
                if across[y * width + x] == 1 { last = y }
                if y - last <= radius { out[y * width + x] = 1 }
            }
            last = height + radius + 1
            for y in stride(from: height - 1, through: 0, by: -1) {
                if across[y * width + x] == 1 { last = y }
                if last - y <= radius { out[y * width + x] = 1 }
            }
        }
        return out
    }

    /// A square minimum filter: pixels past the edge count as set, so a mask
    /// running off the picture is not worn away there.
    static func erode(_ mask: [UInt8], width: Int, height: Int, radius: Int) -> [UInt8] {
        guard radius > 0 else { return mask }
        let grown = dilate(mask.map { 1 &- $0 }, width: width, height: height, radius: radius)
        return grown.map { 1 &- $0 }
    }

    /// Morphological closing (grow, then shrink back) with a square of
    /// `radius`: fills notches and gaps narrower than about twice the radius.
    /// Past the edge counts as unset, so a mask touching the edge is not
    /// closed along it.
    static func close(_ mask: [UInt8], width: Int, height: Int, radius: Int) -> [UInt8] {
        guard radius > 0, width > 0, height > 0 else { return mask }
        let pad = radius + 1
        let pw = width + 2 * pad, ph = height + 2 * pad
        var padded = [UInt8](repeating: 0, count: pw * ph)
        for y in 0 ..< height {
            for x in 0 ..< width { padded[(y + pad) * pw + x + pad] = mask[y * width + x] }
        }
        let closed = erode(dilate(padded, width: pw, height: ph, radius: radius), width: pw, height: ph, radius: radius)
        var out = [UInt8](repeating: 0, count: width * height)
        for y in 0 ..< height {
            for x in 0 ..< width { out[y * width + x] = closed[(y + pad) * pw + x + pad] }
        }
        return out
    }

    // MARK: - Erasing

    /// Erases one block of text.
    /// - Parameters:
    ///   - image: the block's part of the page at display resolution.
    ///   - ink: 1 for every stroke pixel to erase, furigana included, on the
    ///     same grid (`labelMask` then `resample`). Grown here.
    ///   - interior: 1 inside the balloon or caption box (`interiorMask` then
    ///     `resample`); nil for text with no box round it. Nothing outside it
    ///     is touched, so the outline stays.
    ///   - glyphSize: the source glyph size in display pixels.
    ///   - resolutionRatio: display pixels per analysis pixel.
    ///   - pixelLimit: the most pixels rebuilt with push–pull
    ///     (`pushPullPixelLimit`; tests pass a small one).
    static func erase(
        _ image: MangaRGBAImage,
        ink: [UInt8],
        interior: [UInt8]?,
        glyphSize: Double,
        resolutionRatio: Double = 1,
        pixelLimit: Int = pushPullPixelLimit
    ) -> MangaEraseResult {
        let w = image.width, h = image.height, n = w * h
        precondition(ink.count == n && (interior?.count ?? n) == n)
        let px = image.pixels
        let glyph = max(glyphSize, 1)
        let grow = growRadius(glyphSize: glyph, resolutionRatio: resolutionRatio)

        // Where the patch may draw. Masks resampled from the analysis grid can
        // be a pixel off at the outline, so they keep one pixel clear of it.
        let inside: [UInt8]
        if let interior {
            let resampled = abs(resolutionRatio - 1) >= 0.001
            inside = resampled ? erode(interior, width: w, height: h, radius: 1) : interior
        } else {
            inside = [UInt8](repeating: 1, count: n)
        }

        var inkCount = 0, inkOutside = 0
        for i in 0 ..< n where ink[i] == 1 {
            inkCount += 1
            if inside[i] == 0 { inkOutside += 1 }
        }
        let grown = dilate(ink, width: w, height: h, radius: grow)
        var mask = [UInt8](repeating: 0, count: n)
        var grownCount = 0, maskCount = 0
        for i in 0 ..< n where grown[i] == 1 {
            grownCount += 1
            if inside[i] == 1 {
                mask[i] = 1
                maskCount += 1
            }
        }

        // The background: the median of the inside around the strokes, within
        // about a glyph of them; the whole inside when that is too little.
        let ring = dilate(mask, width: w, height: h, radius: max(3, roundHalfUp(glyph)))
        var samples: [Int] = []
        samples.reserveCapacity(min(n, 65_536))
        for i in 0 ..< n where ring[i] == 1 && mask[i] == 0 && inside[i] == 1 { samples.append(i) }
        if samples.count < 8 {
            samples.removeAll(keepingCapacity: true)
            for i in 0 ..< n where mask[i] == 0 && inside[i] == 1 { samples.append(i) }
        }
        let background: MangaEraseColor
        if samples.isEmpty {
            background = MangaEraseColor(red: 255, green: 255, blue: 255)
        } else {
            background = median(px, samples)
        }

        func distance(_ i: Int, _ c: MangaEraseColor) -> Int {
            let r = Int(px[i * 4]) - c.red, g = Int(px[i * 4 + 1]) - c.green, b = Int(px[i * 4 + 2]) - c.blue
            return r * r + g * g + b * b
        }

        // The ink colour: the median of the stroke pixels at least half as far
        // from the background as the farthest (the cores, not the soft edges).
        var farthest = 0
        for i in 0 ..< n where ink[i] == 1 && inside[i] == 1 { farthest = max(farthest, distance(i, background)) }
        var cores: [Int] = []
        if farthest > 0 {
            for i in 0 ..< n where ink[i] == 1 && inside[i] == 1 && distance(i, background) * 4 >= farthest { cores.append(i) }
        }
        let inkColor: MangaEraseColor
        if !cores.isEmpty {
            inkColor = median(px, cores)
        } else {
            let luma = background.red * 299 + background.green * 587 + background.blue * 114
            inkColor = luma >= 127_500 ? MangaEraseColor(red: 0, green: 0, blue: 0) : MangaEraseColor(red: 255, green: 255, blue: 255)
        }

        guard inkCount > 0, maskCount > 0 else {
            var issues: [MangaEraseResult.Issue] = []
            if inkCount > 0 { issues.append(.outside) }
            let measures = MangaEraseResult.Measures(ink: inkCount, outside: inkOutside, grown: grownCount,
                                                     clipped: grownCount - maskCount)
            return MangaEraseResult(width: w, height: h, patch: [UInt8](repeating: 0, count: n * 4), bounds: .empty,
                                    background: background, ink: inkColor, fill: .none, issues: issues,
                                    erasedPixels: 0, growRadius: grow, measures: measures)
        }

        let dr = inkColor.red - background.red, dg = inkColor.green - background.green, db = inkColor.blue - background.blue
        let contrast = Double(dr * dr + dg * dg + db * db).squareRoot()
        // A clear stroke pixel is at least this far (squared) from the background.
        let clearAway = max(26.0, contrast * 0.2)
        let limit = Int(clearAway * clearAway)

        // One colour round the text when nearly every sample is within 16 of
        // the median (Koharu's first layer, as in 读屏). The grain is how far
        // the samples like the background stray from it: a few dark pixels
        // (the outline, a stray stroke) are not grain.
        var near = 0, grainSum = 0, likeSamples = 0
        for i in samples {
            let r = abs(Int(px[i * 4]) - background.red), g = abs(Int(px[i * 4 + 1]) - background.green),
                b = abs(Int(px[i * 4 + 2]) - background.blue)
            if r <= 16 && g <= 16 && b <= 16 { near += 1 }
            if r * r + g * g + b * b <= 48 * 48 {
                likeSamples += 1
                grainSum += r + g + b
            }
        }
        let flat = !samples.isEmpty && near * 100 >= samples.count * 97
        // The pixels right next to the erased strokes.
        var edge = 0, edgeOff = 0, edgeLike = 0
        for y in 0 ..< h {
            for x in 0 ..< w {
                let i = y * w + x
                guard mask[i] == 0, inside[i] == 1 else { continue }
                let touching = (x > 0 && mask[i - 1] == 1) || (x + 1 < w && mask[i + 1] == 1)
                    || (y > 0 && mask[i - w] == 1) || (y + 1 < h && mask[i + w] == 1)
                guard touching else { continue }
                edge += 1
                let r = abs(Int(px[i * 4]) - background.red), g = abs(Int(px[i * 4 + 1]) - background.green),
                    b = abs(Int(px[i * 4 + 2]) - background.blue)
                edgeOff += r + g + b
                if r * r + g * g + b * b <= 48 * 48 { edgeLike += 1 }
            }
        }
        let grain = !samples.isEmpty && (grainSum * 2 > likeSamples * 15 || (edge >= 16 && edgeOff > edge * 24))

        let fill: MangaEraseResult.Fill
        var filled: [Int]
        var smooth: [Int]
        let oversized = !(flat && !grain) && n > pixelLimit
        if (flat && !grain) || oversized {
            fill = .flat
            filled = []
            smooth = []
        } else {
            var unknown = [UInt8](repeating: 0, count: n)
            for i in 0 ..< n where mask[i] == 1 || inside[i] == 0 { unknown[i] = 1 }
            if flat {
                fill = .grain
                (filled, smooth) = pushPull(px, width: w, height: h, unknown: unknown, base: background,
                                            background: background, selective: true)
            } else {
                fill = .blended
                let selective = edge >= 16 ? edgeLike * 2 >= edge : likeSamples * 2 >= samples.count
                (filled, smooth) = pushPull(px, width: w, height: h, unknown: unknown, base: nil,
                                            background: background, selective: selective)
            }
        }

        var patch = [UInt8](repeating: 0, count: n * 4)
        var erased = 0
        for i in 0 ..< n where mask[i] == 1 {
            if fill == .flat {
                patch[i * 4] = UInt8(background.red)
                patch[i * 4 + 1] = UInt8(background.green)
                patch[i * 4 + 2] = UInt8(background.blue)
            } else {
                patch[i * 4] = UInt8(filled[i * 3])
                patch[i * 4 + 1] = UInt8(filled[i * 3 + 1])
                patch[i * 4 + 2] = UInt8(filled[i * 3 + 2])
            }
            patch[i * 4 + 3] = 255
            erased += 1
        }

        // A soft edge: faint pixels just past the strokes (leftover
        // antialiasing, JPEG ringing) are drawn part of the way towards the
        // rebuilt background, less with every pixel out. Clear detail (a
        // screen-tone dot, the outline's own edge) is left alone.
        let feather = fill == .flat ? 2 : max(2, min(3, grow / 2))
        var reached = mask
        for step in 1 ... feather {
            let next = dilate(mask, width: w, height: h, radius: step)
            let alpha = (765 * (feather + 1 - step) + 2 * (feather + 1)) / (4 * (feather + 1))
            for i in 0 ..< n where next[i] == 1 && reached[i] == 0 {
                reached[i] = 1
                guard inside[i] == 1 else { continue }
                let model = fill == .flat ? background
                    : MangaEraseColor(red: smooth[i * 3], green: smooth[i * 3 + 1], blue: smooth[i * 3 + 2])
                guard distance(i, model) < limit else { continue }
                patch[i * 4] = UInt8(model.red * alpha / 255)
                patch[i * 4 + 1] = UInt8(model.green * alpha / 255)
                patch[i * 4 + 2] = UInt8(model.blue * alpha / 255)
                patch[i * 4 + 3] = UInt8(alpha)
            }
        }

        // MARK: Whether it came out clean

        var issues: [MangaEraseResult.Issue] = []
        var measures = MangaEraseResult.Measures(ink: inkCount, outside: inkOutside, grown: grownCount,
                                                 clipped: grownCount - maskCount)
        if inkOutside > max(2, inkCount * 3 / 100) { issues.append(.outside) }
        if interior != nil, (grownCount - maskCount) * 100 > grownCount * 35 { issues.append(.clipped) }
        if let interior {
            // Dark pixels in notches of the inside right by the text: the
            // outline closed over a glyph-sized gap reaches them.
            let reach = max(2, roundHalfUp(0.6 * glyph))
            let closed = close(interior, width: w, height: h, radius: reach)
            let around = dilate(ink, width: w, height: h, radius: max(2, roundHalfUp(glyph)))
            var intruding = 0
            for i in 0 ..< n where closed[i] == 1 && interior[i] == 0 && around[i] == 1 && distance(i, background) >= limit {
                intruding += 1
            }
            measures.intruding = intruding
            if intruding > max(8, inkCount * 15 / 100) { issues.append(.outline) }
        }
        if fill != .blended {
            // Ink-coloured pixels left just past the erased area.
            let past = dilate(mask, width: w, height: h, radius: feather + 1)
            var left = 0
            for i in 0 ..< n where past[i] == 1 && mask[i] == 0 && inside[i] == 1 && patch[i * 4 + 3] == 0
                && distance(i, background) >= limit
            {
                left += 1
            }
            measures.residual = left
            if left > max(4, inkCount * 3 / 100) { issues.append(.residual) }
        }
        if oversized { issues.append(.oversized) }

        var bounds = MangaEraseSpan(x0: w, y0: h, x1: 0, y1: 0)
        for y in 0 ..< h {
            for x in 0 ..< w where patch[(y * w + x) * 4 + 3] != 0 {
                bounds.x0 = min(bounds.x0, x)
                bounds.y0 = min(bounds.y0, y)
                bounds.x1 = max(bounds.x1, x + 1)
                bounds.y1 = max(bounds.y1, y + 1)
            }
        }
        if bounds.isEmpty { bounds = .empty }
        return MangaEraseResult(width: w, height: h, patch: patch, bounds: bounds, background: background, ink: inkColor,
                                fill: fill, issues: issues, erasedPixels: erased, growRadius: grow, measures: measures)
    }

    /// The per-channel median of some pixels: the value at index count / 2 of
    /// each channel sorted, read off a histogram.
    static func median(_ px: [UInt8], _ indices: [Int]) -> MangaEraseColor {
        var histograms = [Int](repeating: 0, count: 768)
        for i in indices {
            histograms[Int(px[i * 4])] += 1
            histograms[256 + Int(px[i * 4 + 1])] += 1
            histograms[512 + Int(px[i * 4 + 2])] += 1
        }
        func channel(_ c: Int) -> Int {
            var seen = 0
            for v in 0 ..< 256 {
                seen += histograms[c * 256 + v]
                if seen > indices.count / 2 { return v }
            }
            return 255
        }
        return MangaEraseColor(red: channel(0), green: channel(1), blue: channel(2))
    }

    /// Division rounded to nearest, ties away from zero, for any sign.
    static func divideRounded(_ value: Int, _ divisor: Int) -> Int {
        value >= 0 ? (value + divisor / 2) / divisor : -((-value + divisor / 2) / divisor)
    }

    /// Push–pull (Gortler et al., 1996) in whole numbers: the known pixels
    /// are averaged into a pyramid and pulled back down into the unknown
    /// ones, a soft continuation with no visible edge. Weights are fixed
    /// point (`weightScale` is a fully known pixel), colours are kept times
    /// the weight. With a `base` (a flat colour with grain) only the
    /// difference from it is carried.
    /// - Parameters:
    ///   - unknown: 1 where the colour is rebuilt, or must not be read (past
    ///     the balloon's outline).
    ///   - selective: known pixels unlike the background (or, with a base,
    ///     far from it) count only where nothing else is near.
    /// - Returns: RGB for every pixel, three ints each: `filled` (known
    ///   pixels as they were, unknown ones rebuilt) and `smooth` (the
    ///   background alone, what the soft edge blends to).
    static func pushPull(
        _ px: [UInt8],
        width w0: Int,
        height h0: Int,
        unknown: [UInt8],
        base: MangaEraseColor?,
        background: MangaEraseColor,
        selective: Bool
    ) -> (filled: [Int], smooth: [Int]) {
        let full = weightScale
        let b0 = base?.red ?? 0, b1 = base?.green ?? 0, b2 = base?.blue ?? 0
        var widths = [w0], heights = [h0]
        var colors: [[Int]] = [], weights: [[Int]] = []
        var color = [Int](repeating: 0, count: w0 * h0 * 3)
        var weight = [Int](repeating: 0, count: w0 * h0)
        for i in 0 ..< w0 * h0 where unknown[i] == 0 {
            var r = Int(px[i * 4]), g = Int(px[i * 4 + 1]), b = Int(px[i * 4 + 2])
            let like: Bool
            if base != nil {
                r -= b0; g -= b1; b -= b2
                like = r * r + g * g + b * b <= 48 * 48
            } else {
                let dr = r - background.red, dg = g - background.green, db = b - background.blue
                like = dr * dr + dg * dg + db * db <= 48 * 48
            }
            let counted = !selective || like ? full : 1
            weight[i] = counted
            color[i * 3] = r * counted
            color[i * 3 + 1] = g * counted
            color[i * 3 + 2] = b * counted
        }
        colors.append(color)
        weights.append(weight)
        // Pull: average down until one pixel is left.
        while widths[widths.count - 1] > 1 || heights[heights.count - 1] > 1 {
            let fw = widths[widths.count - 1], fh = heights[heights.count - 1]
            let cw = (fw + 1) / 2, ch = (fh + 1) / 2
            let fine = colors[colors.count - 1], fineWeight = weights[weights.count - 1]
            var coarse = [Int](repeating: 0, count: cw * ch * 3)
            var coarseWeight = [Int](repeating: 0, count: cw * ch)
            for y in 0 ..< ch {
                for x in 0 ..< cw {
                    var r = 0, g = 0, b = 0, total = 0
                    for dy in 0 ..< 2 where y * 2 + dy < fh {
                        for dx in 0 ..< 2 where x * 2 + dx < fw {
                            let i = (y * 2 + dy) * fw + x * 2 + dx
                            r += fine[i * 3]; g += fine[i * 3 + 1]; b += fine[i * 3 + 2]
                            total += fineWeight[i]
                        }
                    }
                    guard total > 0 else { continue }
                    let kept = min(full, total)
                    let i = y * cw + x
                    coarse[i * 3] = r * kept / total
                    coarse[i * 3 + 1] = g * kept / total
                    coarse[i * 3 + 2] = b * kept / total
                    coarseWeight[i] = kept
                }
            }
            colors.append(coarse)
            weights.append(coarseWeight)
            widths.append(cw)
            heights.append(ch)
        }
        // The top: a window with nothing known takes the background colour
        // (with a base, the base itself).
        let top = colors.count - 1
        if weights[top][0] < full {
            let missing = full - weights[top][0]
            if base == nil {
                colors[top][0] += missing * background.red
                colors[top][1] += missing * background.green
                colors[top][2] += missing * background.blue
            }
            weights[top][0] = full
        }
        // Push: fill each level from the one above, bilinearly, the offsets in
        // quarters of a coarse pixel. Level 0 also keeps what came from above
        // for every pixel: the smooth background.
        var smoothValues = [Int](repeating: 0, count: w0 * h0 * 3)
        func mapped(_ v: Int, _ coarseCount: Int) -> (Int, Int, Int) {
            let k = v / 2
            if v % 2 == 0 {
                return k == 0 ? (0, 0, 0) : (k - 1, min(coarseCount - 1, k), 3)
            }
            return k >= coarseCount - 1 ? (coarseCount - 1, coarseCount - 1, 0) : (k, k + 1, 1)
        }
        if top > 0 {
            for level in stride(from: top - 1, through: 0, by: -1) {
                let fw = widths[level], fh = heights[level], cw = widths[level + 1], ch = heights[level + 1]
                let coarse = colors[level + 1]
                for y in 0 ..< fh {
                    let (y0, y1, ty) = mapped(y, ch)
                    for x in 0 ..< fw {
                        let i = y * fw + x
                        let wv = weights[level][i]
                        guard wv < full || level == 0 else { continue }
                        let (x0, x1, tx) = mapped(x, cw)
                        for c in 0 ..< 3 {
                            let a = coarse[(y0 * cw + x0) * 3 + c] * (4 - tx) + coarse[(y0 * cw + x1) * 3 + c] * tx
                            let b = coarse[(y1 * cw + x0) * 3 + c] * (4 - tx) + coarse[(y1 * cw + x1) * 3 + c] * tx
                            let above = divideRounded(a * (4 - ty) + b * ty, 16)
                            if level == 0 { smoothValues[i * 3 + c] = above }
                            if wv < full { colors[level][i * 3 + c] += divideRounded((full - wv) * above, full) }
                        }
                        weights[level][i] = full
                    }
                }
            }
        } else {
            for c in 0 ..< 3 { smoothValues[c] = colors[0][c] }
        }
        var filled = [Int](repeating: 0, count: w0 * h0 * 3)
        var smooth = filled
        let offsets = [b0, b1, b2]
        for i in 0 ..< w0 * h0 {
            for c in 0 ..< 3 {
                smooth[i * 3 + c] = max(0, min(255, divideRounded(smoothValues[i * 3 + c], full) + offsets[c]))
                filled[i * 3 + c] = unknown[i] == 0 ? Int(px[i * 4 + c])
                    : max(0, min(255, divideRounded(colors[0][i * 3 + c], full) + offsets[c]))
            }
        }
        return (filled, smooth)
    }
}

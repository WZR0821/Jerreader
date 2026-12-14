import Foundation

// 截图成册（2.6.0）的两端共用规则：把一批漫画截图排序、裁掉界面边框、去重、挑出全黑图，
// 条漫模式下找出相邻截图的重叠、把整条重新切页。这里只有纯计算，不依赖 UIKit；
// 像素先压成一份 `ScreenshotSignature`（每行 128 段的均值和起伏、每列 128 段的均值和起伏），
// 之后的规则都只看这份摘要，一批几十张截图也不用同时留着整张像素。
//
// 和安卓 `shared/src/commonMain/kotlin/com/jerreader/shared/manga/ScreenshotComic.kt` 逐条同规则；
// 两端用同一份 `shared/parity/screenshot_comic.json` 核对（iOS 主机测试 `screenshot-comic`，
// 安卓 `ScreenshotComicParityTest`），改规则先改用例。全部是整数运算（只有重叠打分用 Double，
// 两端运算顺序相同），两端逐位一致。阈值的依据写在各常量旁边（2.6.0 用真实漫画页合成的截图
// 实测，脚本和结果留在仓库外的工作目录，不进仓库）。
//
// 思路参考：感知哈希用的是公开的 dHash 做法（Neal Krawetz 的 "Kind of Like That"），
// 条漫按空白横带切页是常见做法；没有拷贝任何 GPL 项目的代码。

/// One picked picture's sort keys (rule 1).
struct ScreenshotSortItem: Equatable, Sendable {
    var fileName: String
    /// When the picture was taken (ms since 1970), if the picker gave it.
    var captureTimeMillis: Int64?
    /// Its place in the user's selection, 0 first.
    var selectionIndex: Int
}

/// A rectangle of whole pixels, half-open: x0 ..< x1, y0 ..< y1.
struct ScreenshotBox: Equatable, Hashable, Sendable {
    var x0: Int
    var y0: Int
    var x1: Int
    var y1: Int

    var width: Int { max(0, x1 - x0) }
    var height: Int { max(0, y1 - y0) }
    var isEmpty: Bool { x1 <= x0 || y1 <= y0 }

    /// The smallest box holding both.
    func union(_ other: ScreenshotBox) -> ScreenshotBox {
        ScreenshotBox(x0: min(x0, other.x0), y0: min(y0, other.y0), x1: max(x1, other.x1), y1: max(y1, other.y1))
    }

    static func full(width: Int, height: Int) -> ScreenshotBox {
        ScreenshotBox(x0: 0, y0: 0, x1: width, y1: height)
    }
}

/// What the rules keep of one picture, made once from its pixels
/// (`ScreenshotComicRules.signature`). Luma is (77 R + 150 G + 29 B + 128) >> 8.
///
/// - Rows: every pixel row split into `bins` (at most 128) runs of columns,
///   bin b holding columns b * width / bins ..< (b + 1) * width / bins; for
///   each run the rounded mean luma and the spread (brightest minus darkest).
/// - Columns: every pixel column split into `bands` (at most 128) runs of rows
///   the same way, mean and spread of each.
/// - `pixelHash`: FNV-1a 64 over the R, G, B bytes of every pixel, row-major.
/// - A 32 × 32 (or smaller) grid of mean luma over the whole picture.
struct ScreenshotSignature: Sendable {
    let width: Int
    let height: Int
    let bins: Int
    let rowMean: [UInt8]
    let rowSpread: [UInt8]
    let bands: Int
    let columnMean: [UInt8]
    let columnSpread: [UInt8]
    let pixelHash: UInt64
    let thumbWidth: Int
    let thumbHeight: Int
    let thumb: [Int]

    /// First column of bin `b` (b may be `bins`, giving the width).
    func binStart(_ b: Int) -> Int { b * width / bins }

    /// First row of band `k` (k may be `bands`, giving the height).
    func bandStart(_ k: Int) -> Int { k * height / bands }

    func mean(_ y: Int, _ b: Int) -> Int { Int(rowMean[y * bins + b]) }
    func spread(_ y: Int, _ b: Int) -> Int { Int(rowSpread[y * bins + b]) }
    func columnMeanAt(_ x: Int, _ k: Int) -> Int { Int(columnMean[k * width + x]) }
    func columnSpreadAt(_ x: Int, _ k: Int) -> Int { Int(columnSpread[k * width + x]) }
}

/// Rule 4: a picture with nothing on it.
enum ScreenshotBlankKind: String, Sendable {
    case none
    /// All but a few specks black (an app that blocks screenshots).
    case black
    /// All one other colour.
    case solid
}

/// Rule 2 (b): rows of interface the same in a batch of same-size screenshots.
struct ScreenshotBands: Equatable, Sendable {
    var top: Int
    var bottom: Int

    var isEmpty: Bool { top == 0 && bottom == 0 }

    static let none = ScreenshotBands(top: 0, bottom: 0)
}

/// The interface bands found for one screenshot size. A batch returns them so
/// the comic can keep them: a later batch of only one or two screenshots of the
/// same size (or the same shape, scaled) is cropped the same way.
struct ScreenshotSizeBands: Equatable, Sendable {
    var width: Int
    var height: Int
    var bands: ScreenshotBands
}

/// Rule 3: a picture's perceptual fingerprint over its crop box: a 64-bit
/// row-wise dHash, a 64-bit column-wise dHash and a 32 × 32 (or smaller) grid
/// of mean luma. Book pages already in a comic get theirs from their whole
/// picture (`fingerprint(signature(page), .full(...))`).
struct ScreenshotFingerprint: Equatable, Sendable {
    var horizontal: UInt64
    var vertical: UInt64
    var thumbWidth: Int
    var thumbHeight: Int
    var thumb: [Int]
}

enum ScreenshotDuplicate: String, Sendable {
    case none
    /// Close enough that the user should decide.
    case similar
    /// The same picture (at most the status bar differs): skipped.
    case identical
}

/// What the batch rules found for one picture, in the order given.
struct ScreenshotBatchItem: Sendable {
    var blank: ScreenshotBlankKind
    /// This picture's own crop (rule 2 a + b). The whole picture when blank.
    var box: ScreenshotBox
    /// The crop for every picture of this size: the union of their own boxes.
    var unifiedBox: ScreenshotBox
    var fingerprint: ScreenshotFingerprint
    var duplicate: ScreenshotDuplicate
    /// The earlier picture of this batch it repeats, or -1.
    var duplicateOf: Int
    /// The existing page it repeats (index into `existing`), or -1.
    var duplicateOfExisting: Int
    /// Rows at the top of `unifiedBox` repeating the bottom of the previous
    /// kept picture (rule 5); 0 for the first, a blank or an identical one.
    var overlap: Int

    /// Blank and identical pictures do not go into the book.
    var kept: Bool { blank == .none && duplicate != .identical }
}

/// Which kind of batch the rules read. `photo` (拍照导入, 2.10.0): pages the
/// scanner already straightened and cut, so no interface bars are looked for,
/// no plain edge is cropped, no strip is made; a repeat is only marked
/// (`similar`, never `identical`), so the reader decides.
enum ScreenshotBatchMode: String, Sendable {
    case screenshot
    case photo
}

struct ScreenshotBatch: Sendable {
    var items: [ScreenshotBatchItem]
    /// Rule 7: whether to offer the vertical-scroll layout first.
    var suggestWebtoon: Bool
    /// Bands found for each size with at least 3 distinct pictures (keep them with the comic).
    var bands: [ScreenshotSizeBands]
}

/// Rows box.y0 ..< box.y1 and columns box.x0 ..< box.x1 of picture `picture`.
struct ScreenshotPiece: Equatable, Hashable, Sendable {
    var picture: Int
    var box: ScreenshotBox
}

/// One new comic page: its pieces drawn top to bottom at their own width.
struct ScreenshotPage: Equatable, Sendable {
    var pieces: [ScreenshotPiece]
    var height: Int { pieces.reduce(0) { $0 + $1.box.height } }
}

struct ScreenshotWebtoonPlan: Equatable, Sendable {
    /// Rows cut from the top of each picture's box as repeats of the one before.
    var overlaps: [Int]
    var pages: [ScreenshotPage]
}

enum ScreenshotComicRules {
    // MARK: Signature

    static let rowBins = 128
    static let columnBands = 128
    static let thumbSize = 32

    // Rule 2 (a): solid bars. A bin of a JPEG black/white bar has a mean within
    // ±3 and a spread under 25 in the test screenshots; a 1-pixel antialiased
    // line moves a ~9-pixel bin's mean by 15+ and its spread by 60+.
    static let solidTolerance = 12
    static let solidSpread = 40
    /// Plain rows (columns) are cut run after run: a row more than 16 levels
    /// from the one before starts a new run (status-bar background → border line
    /// → letterbox → the page's own margin), while a run drifting more than
    /// solidTolerance from its first row (a sky gradient) stops the crop.
    static let solidStep = 16
    /// A crop leaving less than this many pixels either way is not made.
    static let minCroppedSide = 16

    // Rule 2 (b): interface bands. A row is the same in a picture when at most
    // a quarter of its bins differ by more than 20 from the batch's median (the
    // clock, battery, notification icons and page number of a status or tool
    // bar move 4–17 % of the bins) and at most 40 % differ by more than 6:
    // interface is drawn the same to the pixel (JPEG too: same blocks, same
    // bytes), while scanner background or paper that merely looks alike
    // differs a little everywhere. A row is interface when at least 80 % of
    // the pictures (and 3) agree.
    static let stableMinPictures = 3
    static let stableSample = 24
    static let stableTolerance = 20
    static let stableFractionPercent = 25
    static let stableFineTolerance = 6
    static let stableFinePercent = 40
    static let stableAgreePercent = 80
    /// Bands deeper than this share of the height are not trusted.
    static let stableMaxPercent = 45
    /// How far back from the content a stable edge (a frame line) is given back.
    static let stablePullbackPercent = 2
    /// A picture whose own rows differ from the batch next to its content
    /// (a taller page, a banner) keeps them; differing rows up to this far
    /// apart (per cent of the height) count as one.
    static let stableGapPercent = 2
    /// Shapes within 0.5 % (width × height cross products) count as the same screen, scaled.
    static let sameShapePerMille = 5

    // Rule 3: duplicates.
    /// Rows in the top and bottom 8 % may differ in identical screenshots (status bar, home bar).
    static let edgeZonePercent = 8
    static let nearPixelTolerance = 16
    /// At most 1 bin in 5000 outside the edge zones differs by more than nearPixelTolerance.
    static let nearDifferPerTenThousand = 2
    /// And the mean difference there is at most 1.0 (×10: 10).
    static let nearMeanTenths = 10
    /// Whole-picture thumbnails this close (mean ×10) are compared row by row.
    static let nearPrefilterTenths = 40
    /// Fingerprints: identical when no cell differs by more than 8 and the mean is ≤ 1.5.
    static let identicalThumbMax = 8
    static let identicalThumbMeanTenths = 15
    /// Similar when at most 20 of 128 hash bits differ and the thumbnails' mean difference is ≤ 10.
    static let similarHashBits = 20
    static let similarThumbMeanTenths = 100

    // Rule 4: blank pictures.
    static let blankTolerance = 24
    static let blankSpread = 48
    /// Off-colour bins allowed between 8 % and 92 % of the height, per ten thousand.
    static let blankMiddlePerTenThousand = 10
    /// And in the whole picture (the status bar), per cent.
    static let blankAllPercent = 4
    /// Below this median luma a blank picture is black.
    static let blankBlackLuma = 48

    // Rule 5: overlap.
    static let overlapCells = 64
    static let overlapMinRows = 12
    /// Rows with content (in either picture) the matched overlap needs.
    static let overlapMinInformative = 12
    /// A row has content when its cells span 12 levels or two bins have a spread of 64.
    static let informativeRange = 12
    static let informativeSpread = 64
    /// Mean cell difference (0 … 255) over the content rows of an accepted overlap.
    static let overlapMaxScore = 6.0
    static let overlapCandidates = 6
    static let overlapRefineRows = 3
    /// Another good match further than this from the best makes the overlap ambiguous: 0.
    static let overlapAmbiguityRows = 8
    /// A true match is a sharp minimum: shifted by 8 rows the score must reach
    /// at least twice the match plus 1. Two unrelated textures (scanner
    /// background, screentone) score alike at every shift.
    static let overlapSharpnessShift = 8
    static let overlapSharpnessRatio = 2.0
    static let overlapSharpnessMargin = 1.0

    // Rule 6: pages of a vertical strip (heights in per cent of the width).
    static let pageMinPercent = 100
    static let pageMaxPercent = 250
    static let pageTargetPercent = 160
    /// A blank band at least this tall (per cent of the width, and 8 rows) is a scene gap.
    static let gapGoodPercent = 3
    static let gapMinRows = 2
    static let costShortGap = 300
    static let costInk = 1000
    static let costPage = 100

    // Rule 7.
    /// Cropped pictures this tall (median height / width, per cent) are a vertical comic.
    static let webtoonAspectPercent = 180
    /// Taller than any phone screen (21:9 is 233 %): a long picture, not a screenshot.
    static let webtoonLongPercent = 240

    // MARK: - Rule 1: order

    /// The order to put `items` in, as indices into `items`: by capture time,
    /// then the date and time in the file name, then the numbers in the file
    /// name (natural order), then the selection order. A key is used only when
    /// every item has it, so the order is the same whatever the sort.
    static func sortOrder(_ items: [ScreenshotSortItem]) -> [Int] {
        if items.isEmpty { return [] }
        let useCapture = items.allSatisfy { $0.captureTimeMillis != nil }
        let nameTimes = items.map { filenameTime($0.fileName) }
        let useNameTime = nameTimes.allSatisfy { $0 != nil }
        let useNameNumber = items.allSatisfy { hasDigit($0.fileName) }
        func compare(_ i: Int, _ j: Int) -> Int {
            func sign<T: Comparable>(_ a: T, _ b: T) -> Int { a < b ? -1 : (a > b ? 1 : 0) }
            var c = 0
            if useCapture { c = sign(items[i].captureTimeMillis!, items[j].captureTimeMillis!) }
            if c == 0 && useNameTime { c = sign(nameTimes[i]!, nameTimes[j]!) }
            if c == 0 && useNameNumber { c = naturalCompare(items[i].fileName, items[j].fileName) }
            if c == 0 { c = sign(items[i].selectionIndex, items[j].selectionIndex) }
            if c == 0 { c = sign(i, j) }
            return c
        }
        return Array(items.indices).sorted { compare($0, $1) < 0 }
    }

    private static let space = "[ \u{00A0}\u{202F}]"

    // yyyy[sep]MM[sep]dd, then an optional T / _ / - / space / " at ", an
    // optional 上午/下午/午前/午後, HH mm ss with optional separators, optional
    // milliseconds, an optional AM/PM. The same pattern runs in java.util.regex on Android.
    private static let nameTimePattern: NSRegularExpression = {
        let pattern = "(?<![0-9])((?:19|20)[0-9]{2})([-_.]?)(0[1-9]|1[0-2])\\2(0[1-9]|[12][0-9]|3[01])" +
            "(?:[-_T ]|\(space)at\(space))?\(space)*(上午|下午|午前|午後)?\(space)*" +
            "([01]?[0-9]|2[0-3])[-_.:]?([0-5][0-9])[-_.:]?([0-5][0-9])(?:[-_.]?([0-9]{3}))?(?![0-9])" +
            "(?:\(space)*([AaPp][Mm]))?"
        return try! NSRegularExpression(pattern: pattern)
    }()

    /// The date and time in a file name as yyyyMMddHHmmssSSS (a number that
    /// sorts like the time), or nil: Screenshot_20261205-101010.png,
    /// Screenshot 2026-12-05 at 10.10.10.png, IMG_20261205_101010.jpg,
    /// 截屏2026-12-05 下午3.04.05.png, Screen Shot 2026-12-05 at 1.02.03 PM.png.
    static func filenameTime(_ name: String) -> Int64? {
        let whole = NSRange(name.startIndex..<name.endIndex, in: name)
        guard let match = nameTimePattern.firstMatch(in: name, range: whole) else { return nil }
        func group(_ k: Int) -> String {
            let range = match.range(at: k)
            guard range.location != NSNotFound, let r = Range(range, in: name) else { return "" }
            return String(name[r])
        }
        let year = Int64(group(1)) ?? 0
        let month = Int64(group(3)) ?? 0
        let day = Int64(group(4)) ?? 0
        var hour = Int64(group(6)) ?? 0
        let minute = Int64(group(7)) ?? 0
        let second = Int64(group(8)) ?? 0
        let millis = Int64(group(9)) ?? 0
        let cjk = group(5)
        let marker = cjk.isEmpty ? group(10).uppercased() : cjk
        if hour <= 12 {
            if (marker == "下午" || marker == "午後" || marker == "PM") && hour < 12 { hour += 12 }
            if (marker == "上午" || marker == "午前" || marker == "AM") && hour == 12 { hour = 0 }
        }
        return ((((year * 100 + month) * 100 + day) * 100 + hour) * 100 + minute) * 100_000 + second * 1000 + millis
    }

    /// Natural order: runs of digits (ASCII or full-width) compare by value,
    /// other characters by Unicode scalar with A–Z folded to a–z, digits before
    /// other characters. Returns -1, 0 or 1.
    static func naturalCompare(_ a: String, _ b: String) -> Int {
        let x = a.unicodeScalars.map { Int($0.value) }
        let y = b.unicodeScalars.map { Int($0.value) }
        var i = 0
        var j = 0
        while i < x.count && j < y.count {
            let dx = digitValue(x[i]) >= 0
            let dy = digitValue(y[j]) >= 0
            if dx && dy {
                var ie = i
                while ie < x.count && digitValue(x[ie]) >= 0 { ie += 1 }
                var je = j
                while je < y.count && digitValue(y[je]) >= 0 { je += 1 }
                var si = i
                while si < ie - 1 && digitValue(x[si]) == 0 { si += 1 }
                var sj = j
                while sj < je - 1 && digitValue(y[sj]) == 0 { sj += 1 }
                let lx = ie - si
                let ly = je - sj
                if lx != ly { return lx < ly ? -1 : 1 }
                for k in 0..<lx {
                    let vx = digitValue(x[si + k])
                    let vy = digitValue(y[sj + k])
                    if vx != vy { return vx < vy ? -1 : 1 }
                }
                i = ie
                j = je
            } else if dx != dy {
                return dx ? -1 : 1
            } else {
                let cx = fold(x[i])
                let cy = fold(y[j])
                if cx != cy { return cx < cy ? -1 : 1 }
                i += 1
                j += 1
            }
        }
        let rx = x.count - i
        let ry = y.count - j
        return rx == ry ? 0 : (rx < ry ? -1 : 1)
    }

    private static func hasDigit(_ name: String) -> Bool {
        name.unicodeScalars.contains { digitValue(Int($0.value)) >= 0 }
    }

    private static func digitValue(_ scalar: Int) -> Int {
        switch scalar {
        case 0x30...0x39: return scalar - 0x30
        case 0xFF10...0xFF19: return scalar - 0xFF10
        default: return -1
        }
    }

    private static func fold(_ scalar: Int) -> Int { (0x41...0x5A).contains(scalar) ? scalar + 32 : scalar }

    // MARK: - Signature

    /// `rgba`: width * height * 4 bytes, R G B A, row-major, top row first.
    static func signature(width: Int, height: Int, rgba: [UInt8]) -> ScreenshotSignature {
        precondition(width > 0 && height > 0 && rgba.count == width * height * 4)
        return rgba.withUnsafeBufferPointer { pixels in
            build(width: width, height: height) { y, rgb in
                var i = y * width * 4
                for x in 0..<width {
                    rgb[x] = (Int(pixels[i]) << 16) | (Int(pixels[i + 1]) << 8) | Int(pixels[i + 2])
                    i += 4
                }
            }
        }
    }

    private static let fnv64Offset: UInt64 = 0xcbf2_9ce4_8422_2325
    private static let fnv64Prime: UInt64 = 0x0000_0100_0000_01b3

    private static func build(width: Int, height: Int, fillRow: (Int, inout [Int]) -> Void) -> ScreenshotSignature {
        let bins = min(width, rowBins)
        let bands = min(height, columnBands)
        var binOf = [Int](repeating: 0, count: width)
        for b in 0..<bins {
            for x in (b * width / bins)..<((b + 1) * width / bins) { binOf[x] = b }
        }
        var binCount = [Int](repeating: 0, count: bins)
        for x in 0..<width { binCount[binOf[x]] += 1 }
        var rowMean = [UInt8](repeating: 0, count: height * bins)
        var rowSpread = [UInt8](repeating: 0, count: height * bins)
        var columnMean = [UInt8](repeating: 0, count: width * bands)
        var columnSpread = [UInt8](repeating: 0, count: width * bands)
        var rgb = [Int](repeating: 0, count: width)
        var sum = [Int](repeating: 0, count: bins)
        var lo = [Int](repeating: 255, count: bins)
        var hi = [Int](repeating: 0, count: bins)
        var columnSum = [Int](repeating: 0, count: width)
        var columnLo = [Int](repeating: 255, count: width)
        var columnHi = [Int](repeating: 0, count: width)
        var hash = fnv64Offset
        var band = 0
        var bandFrom = 0
        var bandEnd = height / bands
        for y in 0..<height {
            fillRow(y, &rgb)
            for b in 0..<bins {
                sum[b] = 0
                lo[b] = 255
                hi[b] = 0
            }
            for x in 0..<width {
                let p = rgb[x]
                let r = (p >> 16) & 0xFF
                let g = (p >> 8) & 0xFF
                let bl = p & 0xFF
                hash = (hash ^ UInt64(r)) &* fnv64Prime
                hash = (hash ^ UInt64(g)) &* fnv64Prime
                hash = (hash ^ UInt64(bl)) &* fnv64Prime
                let v = (77 * r + 150 * g + 29 * bl + 128) >> 8
                let b = binOf[x]
                sum[b] += v
                if v < lo[b] { lo[b] = v }
                if v > hi[b] { hi[b] = v }
                columnSum[x] += v
                if v < columnLo[x] { columnLo[x] = v }
                if v > columnHi[x] { columnHi[x] = v }
            }
            let base = y * bins
            for b in 0..<bins {
                let n = binCount[b]
                rowMean[base + b] = UInt8((sum[b] + n / 2) / n)
                rowSpread[base + b] = UInt8(hi[b] - lo[b])
            }
            if y + 1 == bandEnd {
                let n = bandEnd - bandFrom
                let cb = band * width
                for x in 0..<width {
                    columnMean[cb + x] = UInt8((columnSum[x] + n / 2) / n)
                    columnSpread[cb + x] = UInt8(columnHi[x] - columnLo[x])
                    columnSum[x] = 0
                    columnLo[x] = 255
                    columnHi[x] = 0
                }
                band += 1
                bandFrom = bandEnd
                bandEnd = (band + 1) * height / bands
            }
        }
        let partial = ScreenshotSignature(width: width, height: height, bins: bins, rowMean: rowMean, rowSpread: rowSpread,
                                          bands: bands, columnMean: columnMean, columnSpread: columnSpread, pixelHash: hash,
                                          thumbWidth: 0, thumbHeight: 0, thumb: [])
        let tw = min(thumbSize, width)
        let th = min(thumbSize, height)
        let thumb = grid(partial, .full(width: width, height: height), cols: tw, rows: th)
            ?? [Int](repeating: 0, count: tw * th)
        return ScreenshotSignature(width: width, height: height, bins: bins, rowMean: rowMean, rowSpread: rowSpread,
                                   bands: bands, columnMean: columnMean, columnSpread: columnSpread, pixelHash: hash,
                                   thumbWidth: tw, thumbHeight: th, thumb: thumb)
    }

    // MARK: - Shared helpers

    /// Bins lying wholly inside columns x0 ..< x1; the bins touching them if none does.
    private static func binsInside(_ sig: ScreenshotSignature, _ x0: Int, _ x1: Int) -> (Int, Int) {
        var b0 = 0
        while b0 < sig.bins && sig.binStart(b0) < x0 { b0 += 1 }
        var b1 = sig.bins
        while b1 > b0 && sig.binStart(b1) > x1 { b1 -= 1 }
        if b1 > b0 { return (b0, b1) }
        var t0 = 0
        while t0 + 1 < sig.bins && sig.binStart(t0 + 1) <= x0 { t0 += 1 }
        var t1 = t0 + 1
        while t1 < sig.bins && sig.binStart(t1) < x1 { t1 += 1 }
        return (t0, t1)
    }

    /// Bands lying wholly inside rows y0 ..< y1 (may be empty).
    private static func bandsInside(_ sig: ScreenshotSignature, _ y0: Int, _ y1: Int) -> (Int, Int) {
        var k0 = 0
        while k0 < sig.bands && sig.bandStart(k0) < y0 { k0 += 1 }
        var k1 = sig.bands
        while k1 > k0 && sig.bandStart(k1) > y1 { k1 -= 1 }
        return (k0, max(k0, k1))
    }

    /// The lower median of the first `count` values (sorted in place).
    private static func median(_ values: inout [Int], _ count: Int) -> Int {
        values[0..<count].sort()
        return values[(count - 1) / 2]
    }

    private static func rowMedian(_ sig: ScreenshotSignature, _ y: Int, _ b0: Int, _ b1: Int, _ scratch: inout [Int]) -> Int {
        for b in b0..<b1 { scratch[b - b0] = sig.mean(y, b) }
        return median(&scratch, b1 - b0)
    }

    /// Every bin of row `y` within solidTolerance of `color` and calm.
    private static func rowSolid(_ sig: ScreenshotSignature, _ y: Int, _ b0: Int, _ b1: Int, _ color: Int) -> Bool {
        for b in b0..<b1 where abs(sig.mean(y, b) - color) > solidTolerance || sig.spread(y, b) > solidSpread {
            return false
        }
        return true
    }

    private static func columnSolid(_ sig: ScreenshotSignature, _ x: Int, _ k0: Int, _ k1: Int, _ color: Int) -> Bool {
        for k in k0..<k1 where abs(sig.columnMeanAt(x, k) - color) > solidTolerance || sig.columnSpreadAt(x, k) > solidSpread {
            return false
        }
        return true
    }

    /// Mean luma over a grid of cells covering `box`: cells split the box's
    /// pixels evenly, and a bin counts by the columns it shares with a cell, so
    /// the same picture at another width (a page already in the comic, a
    /// scaled copy) gives nearly the same grid. Nil when the box has fewer
    /// pixels than cells.
    private static func grid(_ sig: ScreenshotSignature, _ box: ScreenshotBox, cols: Int, rows: Int) -> [Int]? {
        let nw = box.width
        let nh = box.height
        if cols < 1 || rows < 1 || nw < cols || nh < rows { return nil }
        var out = [Int](repeating: 0, count: cols * rows)
        var first = [Int](repeating: 0, count: cols)
        var weights = [[Int]](repeating: [], count: cols)
        for cx in 0..<cols {
            let ca = box.x0 + cx * nw / cols
            let cb = box.x0 + (cx + 1) * nw / cols
            var b = 0
            while b + 1 < sig.bins && sig.binStart(b + 1) <= ca { b += 1 }
            var e = b
            while e < sig.bins && sig.binStart(e) < cb { e += 1 }
            first[cx] = b
            weights[cx] = (b..<e).map { k in max(0, min(sig.binStart(k + 1), cb) - max(sig.binStart(k), ca)) }
        }
        for cy in 0..<rows {
            let ya = box.y0 + cy * nh / rows
            let yb = box.y0 + (cy + 1) * nh / rows
            for cx in 0..<cols {
                let w = weights[cx]
                let b0 = first[cx]
                var sum = 0
                var span = 0
                for k in 0..<w.count { span += w[k] }
                for y in ya..<yb {
                    for k in 0..<w.count { sum += sig.mean(y, b0 + k) * w[k] }
                }
                let count = (yb - ya) * span
                out[cy * cols + cx] = (sum + count / 2) / count
            }
        }
        return out
    }

    // MARK: - Rule 4: blank

    static func blankKind(_ sig: ScreenshotSignature) -> ScreenshotBlankKind {
        var histogram = [Int](repeating: 0, count: 256)
        let total = sig.height * sig.bins
        for value in sig.rowMean { histogram[Int(value)] += 1 }
        var level = 0
        var seen = 0
        while level < 255 {
            seen += histogram[level]
            if seen * 2 >= total { break }
            level += 1
        }
        let edge = sig.height * edgeZonePercent / 100
        var offMiddle = 0
        var middle = 0
        var offAll = 0
        for y in 0..<sig.height {
            let inMiddle = y >= edge && y < sig.height - edge
            for b in 0..<sig.bins {
                let off = abs(sig.mean(y, b) - level) > blankTolerance || sig.spread(y, b) > blankSpread
                if off { offAll += 1 }
                if inMiddle {
                    middle += 1
                    if off { offMiddle += 1 }
                }
            }
        }
        let blank = offMiddle * 10_000 <= middle * blankMiddlePerTenThousand && offAll * 100 <= total * blankAllPercent
        if !blank { return .none }
        return level < blankBlackLuma ? .black : .solid
    }

    // MARK: - Rule 2: crops

    /// Rule 2 (a): `within` less the solid bars on its four sides (black,
    /// white or any one colour, JPEG noise allowed), top and bottom first, then
    /// the sides, twice. Returns `within` when the bars would leave less than
    /// minCroppedSide pixels.
    static func solidCrop(_ sig: ScreenshotSignature, within: ScreenshotBox) -> ScreenshotBox {
        if within.isEmpty { return within }
        var box = within
        for _ in 0..<2 {
            box = cropRows(sig, box)
            box = cropColumns(sig, box)
        }
        if box.width < minCroppedSide || box.height < minCroppedSide { return within }
        return box
    }

    /// Walks `count` lines from an edge while each is plain (solidStep rules);
    /// `lineMedian` gives a line's median, `solid` whether it is plain in a colour.
    /// Returns how many lines were plain.
    private static func plainRun(_ count: Int, _ lineMedian: (Int) -> Int, _ solid: (Int, Int) -> Bool) -> Int {
        var run = 0
        var color = -1
        var previous = -1
        while run < count {
            let m = lineMedian(run)
            if !solid(run, m) { break }
            if color < 0 || abs(m - previous) > solidStep {
                color = m
            } else if abs(m - color) > solidTolerance {
                break
            }
            previous = m
            run += 1
        }
        return run
    }

    private static func cropRows(_ sig: ScreenshotSignature, _ box: ScreenshotBox) -> ScreenshotBox {
        let (b0, b1) = binsInside(sig, box.x0, box.x1)
        if b1 <= b0 { return box }
        var scratch = [Int](repeating: 0, count: b1 - b0)
        let height = box.height
        let top = plainRun(height, { rowMedian(sig, box.y0 + $0, b0, b1, &scratch) }) { i, m in
            rowSolid(sig, box.y0 + i, b0, b1, m)
        }
        if top >= height { return box }
        let bottom = plainRun(height - top, { rowMedian(sig, box.y1 - 1 - $0, b0, b1, &scratch) }) { i, m in
            rowSolid(sig, box.y1 - 1 - i, b0, b1, m)
        }
        return ScreenshotBox(x0: box.x0, y0: box.y0 + top, x1: box.x1, y1: box.y1 - bottom)
    }

    private static func cropColumns(_ sig: ScreenshotSignature, _ box: ScreenshotBox) -> ScreenshotBox {
        let (k0, k1) = bandsInside(sig, box.y0, box.y1)
        if k1 <= k0 { return box }
        var scratch = [Int](repeating: 0, count: k1 - k0)
        func columnMedian(_ x: Int) -> Int {
            for k in k0..<k1 { scratch[k - k0] = sig.columnMeanAt(x, k) }
            return median(&scratch, k1 - k0)
        }
        let width = box.width
        let left = plainRun(width, { columnMedian(box.x0 + $0) }) { i, m in columnSolid(sig, box.x0 + i, k0, k1, m) }
        if left >= width { return box }
        let right = plainRun(width - left, { columnMedian(box.x1 - 1 - $0) }) { i, m in
            columnSolid(sig, box.x1 - 1 - i, k0, k1, m)
        }
        return ScreenshotBox(x0: box.x0 + left, y0: box.y0, x1: box.x1 - right, y1: box.y1)
    }

    /// Rule 2 (b): the rows at the top and bottom that are the same in a
    /// batch of same-size screenshots (status bar, a reader's tool bars), the
    /// clock and other small changes allowed. Only runs from the edges inwards.
    /// Plain rows (one colour) between the bars and the content are left to
    /// `solidCrop`, which stops where the colour changes (a black letterbox
    /// around a white page); a stable line right against the content (a page's
    /// frame) is given back when a plain row separates it from the bars. `.none`
    /// for fewer than 3 pictures or a band deeper than stableMaxPercent.
    static func stableBands(_ group: [ScreenshotSignature]) -> ScreenshotBands { scanBands(group).bands }

    /// The group's bands and each picture's (smaller where its own content reaches into them).
    private struct BandScan {
        var bands: ScreenshotBands
        var perPicture: [ScreenshotBands]
    }

    private static func scanBands(_ group: [ScreenshotSignature]) -> BandScan {
        let none = BandScan(bands: .none, perPicture: [ScreenshotBands](repeating: .none, count: group.count))
        if group.count < stableMinPictures { return none }
        let first = group[0]
        for sig in group where sig.width != first.width || sig.height != first.height { return none }
        let sample = group.count <= stableSample ? group : (0..<stableSample).map { group[$0 * group.count / stableSample] }
        let n = sample.count
        let bins = first.bins
        let height = first.height
        let limit = height * stableMaxPercent / 100
        let walk = max(2, height * stablePullbackPercent / 100)
        let gap = max(2, height * stableGapPercent / 100)
        var scratch = [Int](repeating: 0, count: max(n, bins))
        // Per row: the batch's median mean (bins values) then median spread (bins values).
        var medians: [Int: [Int]] = [:]
        func mediansOf(_ y: Int) -> [Int] {
            if let row = medians[y] { return row }
            var row = [Int](repeating: 0, count: 2 * bins)
            for b in 0..<bins {
                for k in 0..<n { scratch[k] = sample[k].mean(y, b) }
                row[b] = median(&scratch, n)
                for k in 0..<n { scratch[k] = sample[k].spread(y, b) }
                row[bins + b] = median(&scratch, n)
            }
            medians[y] = row
            return row
        }
        func agrees(_ sig: ScreenshotSignature, _ y: Int) -> Bool {
            let m = mediansOf(y)
            var big = 0
            var fine = 0
            for b in 0..<bins {
                let d = abs(sig.mean(y, b) - m[b])
                if d > stableTolerance { big += 1 }
                if d > stableFineTolerance { fine += 1 }
            }
            return big * 100 <= bins * stableFractionPercent && fine * 100 <= bins * stableFinePercent
        }
        func stable(_ y: Int) -> Bool {
            var agree = 0
            for sig in sample where agrees(sig, y) { agree += 1 }
            return agree >= stableMinPictures && agree * 100 >= n * stableAgreePercent
        }
        // Plain: the median row is one colour and so is the row of most pictures
        // (a slider knob that moves is in every picture but not in the median).
        func plain(_ y: Int) -> Bool {
            let m = mediansOf(y)
            for b in 0..<bins { scratch[b] = m[b] }
            let color = median(&scratch, bins)
            for b in 0..<bins where abs(m[b] - color) > solidTolerance || m[bins + b] > solidSpread {
                return false
            }
            var own = 0
            for sig in sample where rowSolid(sig, y, 0, bins, rowMedian(sig, y, 0, bins, &scratch)) { own += 1 }
            return own * 100 >= n * stableAgreePercent
        }

        var top = 0
        while top <= limit && top < height && stable(top) { top += 1 }
        if top > limit {
            top = 0
        } else if top > 0 {
            var k = top
            while k > 0 && top - k < walk && !plain(k - 1) { k -= 1 }
            if !(k > 0 && plain(k - 1)) { k = top }
            while k > 0 && plain(k - 1) { k -= 1 }
            top = k
        }

        var bottomRows = 0
        while bottomRows <= limit && bottomRows < height && stable(height - 1 - bottomRows) { bottomRows += 1 }
        if bottomRows > limit {
            bottomRows = 0
        } else if bottomRows > 0 {
            let edge = height - bottomRows
            var k = edge
            while k < height && k - edge < walk && !plain(k) { k += 1 }
            if !(k < height && plain(k)) { k = edge }
            while k < height && plain(k) { k += 1 }
            bottomRows = height - k
        }
        if top + bottomRows >= height - minCroppedSide { return none }
        let bands = ScreenshotBands(top: top, bottom: bottomRows)
        let perPicture = group.map { sig -> ScreenshotBands in
            var start = top
            var y = top - 1
            while y >= 0 {
                if !agrees(sig, y) { start = y } else if start - y > gap { break }
                y -= 1
            }
            var end = height - bottomRows
            y = end
            while y < height {
                if !agrees(sig, y) { end = y + 1 } else if y + 1 - end > gap { break }
                y += 1
            }
            return ScreenshotBands(top: start, bottom: height - end)
        }
        return BandScan(bands: bands, perPicture: perPicture)
    }

    /// One picture's crop: the batch's bands (if any) cut, then its solid bars.
    static func cropBox(_ sig: ScreenshotSignature, bands: ScreenshotBands) -> ScreenshotBox {
        solidCrop(sig, within: ScreenshotBox(x0: 0, y0: bands.top, x1: sig.width, y1: sig.height - bands.bottom))
    }

    // MARK: - Rule 3: duplicates

    static func fingerprint(_ sig: ScreenshotSignature, box: ScreenshotBox) -> ScreenshotFingerprint {
        let wide = grid(sig, box, cols: 9, rows: 8)
        let tall = grid(sig, box, cols: 8, rows: 9)
        var horizontal: UInt64 = 0
        var vertical: UInt64 = 0
        if let wide, let tall {
            for r in 0..<8 {
                for c in 0..<8 {
                    let bit: UInt64 = 1 << UInt64(r * 8 + c)
                    if wide[r * 9 + c] < wide[r * 9 + c + 1] { horizontal |= bit }
                    if tall[r * 8 + c] < tall[(r + 1) * 8 + c] { vertical |= bit }
                }
            }
        }
        let tw = max(1, min(thumbSize, box.width))
        let th = max(1, min(thumbSize, box.height))
        let thumb = grid(sig, box, cols: tw, rows: th) ?? [Int](repeating: 0, count: tw * th)
        return ScreenshotFingerprint(horizontal: horizontal, vertical: vertical, thumbWidth: tw, thumbHeight: th, thumb: thumb)
    }

    /// Differing bits of the two 64-bit hashes, 0 … 128.
    static func hashDistance(_ a: ScreenshotFingerprint, _ b: ScreenshotFingerprint) -> Int {
        (a.horizontal ^ b.horizontal).nonzeroBitCount + (a.vertical ^ b.vertical).nonzeroBitCount
    }

    static func compareFingerprints(_ a: ScreenshotFingerprint, _ b: ScreenshotFingerprint) -> ScreenshotDuplicate {
        let distance = hashDistance(a, b)
        if a.thumbWidth == b.thumbWidth && a.thumbHeight == b.thumbHeight {
            let count = a.thumb.count
            var sum = 0
            var most = 0
            for i in 0..<count {
                let d = abs(a.thumb[i] - b.thumb[i])
                sum += d
                if d > most { most = d }
            }
            if most <= identicalThumbMax && sum * 10 <= count * identicalThumbMeanTenths { return .identical }
            if distance <= similarHashBits && sum * 10 <= count * similarThumbMeanTenths { return .similar }
            return .none
        }
        return distance <= similarHashBits ? .similar : .none
    }

    /// Two same-size screenshots that differ only in the top and bottom
    /// edgeZonePercent of rows (clock, notifications) or by JPEG noise.
    static func nearIdentical(_ a: ScreenshotSignature, _ b: ScreenshotSignature) -> Bool {
        if a.width != b.width || a.height != b.height { return false }
        if a.pixelHash == b.pixelHash { return true }
        let edge = a.height * edgeZonePercent / 100
        var count = 0
        var differ = 0
        var sum = 0
        if edge < a.height - edge {
            for y in edge..<(a.height - edge) {
                for bin in 0..<a.bins {
                    let d = abs(a.mean(y, bin) - b.mean(y, bin))
                    sum += d
                    if d > nearPixelTolerance { differ += 1 }
                    count += 1
                }
            }
        }
        if count == 0 { return false }
        return differ * 10_000 <= count * nearDifferPerTenThousand && sum * 10 <= count * nearMeanTenths
    }

    private static func thumbsClose(_ a: ScreenshotSignature, _ b: ScreenshotSignature) -> Bool {
        if a.thumbWidth != b.thumbWidth || a.thumbHeight != b.thumbHeight { return false }
        var sum = 0
        for i in 0..<a.thumb.count { sum += abs(a.thumb[i] - b.thumb[i]) }
        return sum * 10 <= a.thumb.count * nearPrefilterTenths
    }

    /// Same screen shape within sameShapePerMille.
    private static func sameShape(_ w1: Int, _ h1: Int, _ w2: Int, _ h2: Int) -> Bool {
        let a = w1 * h2
        let b = w2 * h1
        return abs(a - b) * 1000 <= max(a, b) * sameShapePerMille
    }

    /// `bands` of a `fromHeight`-tall screen on one `toHeight` tall (rounded).
    private static func scaleBands(_ bands: ScreenshotBands, from fromHeight: Int, to toHeight: Int) -> ScreenshotBands {
        if fromHeight == toHeight { return bands }
        return ScreenshotBands(top: (bands.top * toHeight + fromHeight / 2) / fromHeight,
                               bottom: (bands.bottom * toHeight + fromHeight / 2) / fromHeight)
    }

    /// Rules 2–5 and 7 over one batch, `pictures` in the order they will go in
    /// (after `sortOrder`). `existing`: fingerprints of the pages already in the
    /// comic the batch is added to. `knownBands`: the bands the comic kept from
    /// earlier batches (`ScreenshotBatch.bands`); a size with fewer than 3
    /// distinct pictures uses them, or the bands of a same-shape size scaled.
    static func analyzeBatch(_ pictures: [ScreenshotSignature], existing: [ScreenshotFingerprint] = [],
                             knownBands: [ScreenshotSizeBands] = [],
                             mode: ScreenshotBatchMode = .screenshot) -> ScreenshotBatch {
        if mode == .photo { return analyzePhotoBatch(pictures, existing: existing) }
        let n = pictures.count
        let blank = pictures.map { blankKind($0) }
        // Pass 1: the same picture (pixels, or all but the status bar).
        var sameAs = [Int](repeating: -1, count: n)
        for i in 0..<n where blank[i] == .none {
            for j in 0..<i {
                if blank[j] != .none || sameAs[j] >= 0 { continue }
                let a = pictures[i]
                let b = pictures[j]
                if a.width != b.width || a.height != b.height { continue }
                if a.pixelHash == b.pixelHash || (thumbsClose(a, b) && nearIdentical(a, b)) {
                    sameAs[i] = j
                    break
                }
            }
        }
        // Interface bands per picture size, from the distinct pictures of that size.
        var sizes: [Int] = []
        var members: [[Int]] = []
        for i in 0..<n where blank[i] == .none && sameAs[i] < 0 {
            let key = pictures[i].width * 1_000_000_000 + pictures[i].height
            if let g = sizes.firstIndex(of: key) {
                members[g].append(i)
            } else {
                sizes.append(key)
                members.append([i])
            }
        }
        let scans = members.map { list in scanBands(list.map { pictures[$0] }) }
        var found: [ScreenshotSizeBands] = []
        for g in members.indices where members[g].count >= stableMinPictures {
            let sig = pictures[members[g][0]]
            found.append(ScreenshotSizeBands(width: sig.width, height: sig.height, bands: scans[g].bands))
        }
        // Sizes with too few pictures: the comic's bands for that size, else a same-shape size's, scaled.
        var pictureBands = [ScreenshotBands](repeating: .none, count: n)
        for g in members.indices {
            let list = members[g]
            if list.count >= stableMinPictures {
                for k in list.indices { pictureBands[list[k]] = scans[g].perPicture[k] }
                continue
            }
            let w = pictures[list[0]].width
            let h = pictures[list[0]].height
            let exact = knownBands.first { $0.width == w && $0.height == h && !$0.bands.isEmpty }
            let shaped = exact ?? (found + knownBands).first { !$0.bands.isEmpty && sameShape($0.width, $0.height, w, h) }
            let bands = shaped.map { scaleBands($0.bands, from: $0.height, to: h) } ?? .none
            for i in list { pictureBands[i] = bands }
        }
        for i in 0..<n where sameAs[i] >= 0 { pictureBands[i] = pictureBands[sameAs[i]] }
        func groupOf(_ i: Int) -> Int { sizes.firstIndex(of: pictures[i].width * 1_000_000_000 + pictures[i].height) ?? -1 }
        let boxes: [ScreenshotBox] = (0..<n).map { i in
            let sig = pictures[i]
            if blank[i] != .none { return .full(width: sig.width, height: sig.height) }
            return cropBox(sig, bands: pictureBands[i])
        }
        let unifiedOfGroup: [ScreenshotBox] = members.map { list in
            var u = boxes[list[0]]
            for i in list { u = u.union(boxes[i]) }
            return u
        }
        let unified: [ScreenshotBox] = (0..<n).map { i in
            let g = blank[i] == .none ? groupOf(i) : -1
            return g >= 0 ? unifiedOfGroup[g] : boxes[i]
        }
        let prints = (0..<n).map { fingerprint(pictures[$0], box: boxes[$0]) }
        // Pass 2: fingerprints, within the batch and against the existing pages.
        var duplicate = [ScreenshotDuplicate](repeating: .none, count: n)
        var duplicateOf = [Int](repeating: -1, count: n)
        var duplicateOfExisting = [Int](repeating: -1, count: n)
        for i in 0..<n where blank[i] == .none {
            if sameAs[i] >= 0 {
                duplicate[i] = .identical
                duplicateOf[i] = sameAs[i]
                continue
            }
            var similar = -1
            var similarDistance = Int.max
            var identical = -1
            for j in 0..<i {
                if blank[j] != .none || duplicate[j] == .identical { continue }
                switch compareFingerprints(prints[i], prints[j]) {
                case .identical:
                    identical = j
                case .similar:
                    let d = hashDistance(prints[i], prints[j])
                    if d < similarDistance {
                        similarDistance = d
                        similar = j
                    }
                case .none:
                    break
                }
                if identical >= 0 { break }
            }
            if identical >= 0 {
                duplicate[i] = .identical
                duplicateOf[i] = identical
                continue
            }
            var similarExisting = -1
            var similarExistingDistance = Int.max
            var identicalExisting = -1
            // Appending can encounter earlier cropped pages or new full-size pages.
            let full = ScreenshotBox.full(width: pictures[i].width, height: pictures[i].height)
            let untrimmed = existing.isEmpty || boxes[i] == full ? prints[i] : fingerprint(pictures[i], box: full)
            for k in existing.indices {
                let old = compareFingerprints(prints[i], existing[k])
                let original = compareFingerprints(untrimmed, existing[k])
                let match: ScreenshotDuplicate
                if old == .identical || original == .identical { match = .identical }
                else if old == .similar || original == .similar { match = .similar }
                else { match = .none }
                switch match {
                case .identical:
                    identicalExisting = k
                case .similar:
                    let d = min(hashDistance(prints[i], existing[k]), hashDistance(untrimmed, existing[k]))
                    if d < similarExistingDistance {
                        similarExistingDistance = d
                        similarExisting = k
                    }
                case .none:
                    break
                }
                if identicalExisting >= 0 { break }
            }
            if identicalExisting >= 0 {
                duplicate[i] = .identical
                duplicateOfExisting[i] = identicalExisting
            } else if similar >= 0 {
                duplicate[i] = .similar
                duplicateOf[i] = similar
            } else if similarExisting >= 0 {
                duplicate[i] = .similar
                duplicateOfExisting[i] = similarExisting
            }
        }
        // Overlaps between consecutive kept pictures, over the unified boxes.
        var overlaps = [Int](repeating: 0, count: n)
        var keptShapes: [ScreenshotBox] = []
        var keptOverlaps: [Int] = []
        var previous = -1
        for i in 0..<n where blank[i] == .none && duplicate[i] != .identical {
            if previous >= 0 { overlaps[i] = overlap(pictures[previous], unified[previous], pictures[i], unified[i]) }
            // Rule 7 measures the unified boxes. One whose bars were not found (one or
            // two screenshots) still holds the status bar and letterbox, so it only
            // counts when it is longer than any screen (a long picture saved whole).
            let u = unified[i]
            let trusted = !pictureBands[i].isEmpty || u.height * 100 > u.width * webtoonLongPercent
            keptShapes.append(trusted ? u : ScreenshotBox(x0: 0, y0: 0, x1: 0, y1: 0))
            keptOverlaps.append(overlaps[i])
            previous = i
        }
        let items = (0..<n).map { i in
            ScreenshotBatchItem(blank: blank[i], box: boxes[i], unifiedBox: unified[i], fingerprint: prints[i],
                                duplicate: duplicate[i], duplicateOf: duplicateOf[i],
                                duplicateOfExisting: duplicateOfExisting[i], overlap: overlaps[i])
        }
        return ScreenshotBatch(items: items, suggestWebtoon: suggestWebtoon(keptShapes, overlaps: keptOverlaps), bands: found)
    }

    /// The batch rules for photo pages (`ScreenshotBatchMode.photo`): a blank
    /// page is told apart as before; every box is the whole picture; a page
    /// that repeats an earlier one (of the batch or of the comic) is marked
    /// `similar` at most, whatever the match, and still goes in. No overlaps,
    /// no bands, no strip.
    static func analyzePhotoBatch(_ pictures: [ScreenshotSignature], existing: [ScreenshotFingerprint]) -> ScreenshotBatch {
        let n = pictures.count
        let blank = pictures.map { blankKind($0) }
        let boxes = pictures.map { ScreenshotBox.full(width: $0.width, height: $0.height) }
        let prints = (0..<n).map { fingerprint(pictures[$0], box: boxes[$0]) }
        var items: [ScreenshotBatchItem] = []
        for i in 0..<n {
            var duplicate = ScreenshotDuplicate.none
            var duplicateOf = -1
            var duplicateOfExisting = -1
            if blank[i] == .none {
                var best = Int.max
                for j in 0..<i where blank[j] == .none {
                    if compareFingerprints(prints[i], prints[j]) == .none { continue }
                    let d = hashDistance(prints[i], prints[j])
                    if d < best {
                        best = d
                        duplicateOf = j
                    }
                }
                var bestExisting = Int.max
                for k in existing.indices {
                    if compareFingerprints(prints[i], existing[k]) == .none { continue }
                    let d = hashDistance(prints[i], existing[k])
                    if d < bestExisting {
                        bestExisting = d
                        duplicateOfExisting = k
                    }
                }
                if duplicateOf >= 0 || duplicateOfExisting >= 0 {
                    duplicate = .similar
                    // The nearer of the two stays; the other is left out.
                    if best <= bestExisting { duplicateOfExisting = -1 } else { duplicateOf = -1 }
                }
            }
            items.append(ScreenshotBatchItem(blank: blank[i], box: boxes[i], unifiedBox: boxes[i], fingerprint: prints[i],
                                             duplicate: duplicate, duplicateOf: duplicateOf,
                                             duplicateOfExisting: duplicateOfExisting, overlap: 0))
        }
        return ScreenshotBatch(items: items, suggestWebtoon: false, bands: [])
    }

    // MARK: - Rule 5: overlap

    /// Per-row cell means over a box's columns and whether each row has content.
    private struct RowCells {
        var rows: Int
        var cells: Int
        var values: [Int]
        var informative: [Bool]
    }

    private static func rowCells(_ sig: ScreenshotSignature, _ box: ScreenshotBox, _ cells: Int) -> RowCells {
        let (b0, b1) = binsInside(sig, box.x0, box.x1)
        let xs = sig.binStart(b0)
        let xe = sig.binStart(b1)
        let span = xe - xs
        // Each cell: the bins it overlaps and by how many columns.
        var cellFrom = [Int](repeating: 0, count: cells)
        var cellLength = [Int](repeating: 0, count: cells)
        var weights = [[Int]](repeating: [], count: cells)
        for c in 0..<cells {
            let ca = xs + c * span / cells
            let cb = xs + (c + 1) * span / cells
            var first = b0
            while first < b1 && sig.binStart(first + 1) <= ca { first += 1 }
            var last = first
            while last < b1 && sig.binStart(last) < cb { last += 1 }
            cellFrom[c] = first
            cellLength[c] = cb - ca
            weights[c] = (first..<last).map { b in max(0, min(sig.binStart(b + 1), cb) - max(sig.binStart(b), ca)) }
        }
        let rows = box.height
        var values = [Int](repeating: 0, count: rows * cells)
        var informative = [Bool](repeating: false, count: rows)
        for r in 0..<rows {
            let y = box.y0 + r
            var lo = 255
            var hi = 0
            for c in 0..<cells {
                var sum = 0
                let w = weights[c]
                for k in 0..<w.count { sum += sig.mean(y, cellFrom[c] + k) * w[k] }
                let length = cellLength[c]
                let v = (sum + length / 2) / length
                values[r * cells + c] = v
                if v < lo { lo = v }
                if v > hi { hi = v }
            }
            var busy = 0
            for b in b0..<b1 where sig.spread(y, b) >= informativeSpread { busy += 1 }
            informative[r] = hi - lo >= informativeRange || busy >= 2
        }
        return RowCells(rows: rows, cells: cells, values: values, informative: informative)
    }

    /// Rows grouped by 4 starting at `phase`, cells grouped by 4; a group has content if any row has.
    private static func coarse(_ source: RowCells, _ phase: Int) -> RowCells {
        let rows = max(0, (source.rows - phase) / 4)
        let cells = (source.cells + 3) / 4
        var values = [Int](repeating: 0, count: rows * cells)
        var informative = [Bool](repeating: false, count: rows)
        for j in 0..<rows {
            let r0 = phase + 4 * j
            var any = false
            for r in r0..<(r0 + 4) where source.informative[r] { any = true }
            informative[j] = any
            for cc in 0..<cells {
                var sum = 0
                var count = 0
                for r in r0..<(r0 + 4) {
                    for c in (4 * cc)..<min(source.cells, 4 * cc + 4) {
                        sum += source.values[r * source.cells + c]
                        count += 1
                    }
                }
                values[j * cells + cc] = (sum + count / 2) / count
            }
        }
        return RowCells(rows: rows, cells: cells, values: values, informative: informative)
    }

    private struct Scored {
        var overlap: Int
        var score: Double
        var rows: Int
    }

    /// Rule 5: how many rows at the top of `boxB` in `b` repeat the bottom of
    /// `boxA` in `a` (scrolling screenshots), or 0 when there is no reliable
    /// match. Only rows with content (in either picture) are compared, so a
    /// plain background cannot match by itself; JPEG noise is allowed; a second
    /// good match elsewhere makes the answer 0. The boxes must be as wide
    /// (within 1 %); may return the whole height of `boxB`.
    static func overlap(_ a: ScreenshotSignature, _ boxA: ScreenshotBox, _ b: ScreenshotSignature, _ boxB: ScreenshotBox) -> Int {
        overlapDetail(a, boxA, b, boxB).overlap
    }

    /// What `overlap` decided: the rows, the best match's score and the sharpness check's score (−1 if none).
    struct OverlapDetail {
        var overlap: Int
        var best: Int
        var score: Double
        var shifted: Double
        var reason: String
    }

    static func overlapDetail(_ a: ScreenshotSignature, _ boxA: ScreenshotBox,
                              _ b: ScreenshotSignature, _ boxB: ScreenshotBox) -> OverlapDetail {
        func none(_ reason: String) -> OverlapDetail { OverlapDetail(overlap: 0, best: 0, score: -1, shifted: -1, reason: reason) }
        if boxA.isEmpty || boxB.isEmpty { return none("empty box") }
        if abs(boxA.width - boxB.width) * 100 > max(boxA.width, boxB.width) { return none("widths differ") }
        let rangeA = binsInside(a, boxA.x0, boxA.x1)
        let rangeB = binsInside(b, boxB.x0, boxB.x1)
        let cells = min(overlapCells, min(rangeA.1 - rangeA.0, rangeB.1 - rangeB.0))
        if cells < 1 { return none("no columns") }
        let ha = boxA.height
        let hb = boxB.height
        let most = min(ha, hb)
        if most < overlapMinRows { return none("too short") }
        let fa = rowCells(a, boxA, cells)
        let fb = rowCells(b, boxB, cells)
        let coarseA = (0..<4).map { coarse(fa, $0) }
        let coarseB = coarse(fb, 0)
        let kc = coarseB.cells

        var rough: [Scored] = []
        for o in overlapMinRows...most {
            let s = ha - o
            let ca = coarseA[s % 4]
            let ja = s / 4
            let m = o / 4
            var total = 0
            var rows = 0
            for j in 0..<m {
                if !ca.informative[ja + j] && !coarseB.informative[j] { continue }
                rows += 1
                let pa = (ja + j) * kc
                let pb = j * kc
                for c in 0..<kc { total += abs(ca.values[pa + c] - coarseB.values[pb + c]) }
            }
            if rows >= 3 { rough.append(Scored(overlap: o, score: Double(total) / Double(rows * kc), rows: rows)) }
        }
        if rough.isEmpty { return none("no content rows") }
        let ranked = rough.sorted { p, q in
            p.score < q.score || (p.score == q.score && p.overlap > q.overlap)
        }

        var evaluated: [Int: Scored] = [:]
        func full(_ o: Int) -> Scored {
            if let e = evaluated[o] { return e }
            let s = ha - o
            var total = 0
            var rows = 0
            for i in 0..<o {
                if !fa.informative[s + i] && !fb.informative[i] { continue }
                rows += 1
                let pa = (s + i) * cells
                let pb = i * cells
                for c in 0..<cells { total += abs(fa.values[pa + c] - fb.values[pb + c]) }
            }
            let score = rows > 0 ? Double(total) / Double(rows * cells) : Double.greatestFiniteMagnitude
            let e = Scored(overlap: o, score: score, rows: rows)
            evaluated[o] = e
            return e
        }
        for candidate in ranked.prefix(overlapCandidates) {
            let lower = max(overlapMinRows, candidate.overlap - overlapRefineRows)
            let upper = min(most, candidate.overlap + overlapRefineRows)
            if lower > upper { continue }
            for o in lower...upper { _ = full(o) }
        }
        var best: Scored?
        for o in evaluated.keys.sorted() {
            let e = evaluated[o]!
            if e.rows < overlapMinInformative { continue }
            if let current = best {
                if e.score < current.score || (e.score == current.score && e.overlap > current.overlap) { best = e }
            } else {
                best = e
            }
        }
        guard let chosen = best else { return none("too few content rows") }
        if chosen.score > overlapMaxScore {
            return OverlapDetail(overlap: 0, best: chosen.overlap, score: chosen.score, shifted: -1, reason: "score")
        }
        for e in evaluated.values where e.rows >= overlapMinInformative && e.score <= overlapMaxScore &&
            abs(e.overlap - chosen.overlap) > overlapAmbiguityRows {
            return OverlapDetail(overlap: 0, best: chosen.overlap, score: chosen.score, shifted: -1, reason: "ambiguous")
        }
        var shifted = -1.0
        for o in [chosen.overlap - overlapSharpnessShift, chosen.overlap + overlapSharpnessShift] {
            if o < overlapMinRows || o > most { continue }
            let e = full(o)
            if e.rows == 0 { continue }
            if shifted < 0 || e.score < shifted { shifted = e.score }
        }
        if shifted >= 0 && shifted < chosen.score * overlapSharpnessRatio + overlapSharpnessMargin {
            return OverlapDetail(overlap: 0, best: chosen.overlap, score: chosen.score, shifted: shifted, reason: "not sharp")
        }
        return OverlapDetail(overlap: chosen.overlap, best: chosen.overlap, score: chosen.score, shifted: shifted, reason: "ok")
    }

    // MARK: - Rule 6: pages of a vertical strip

    /// Rule 6: cuts `pieces` (drawn one under the other, all as wide as the
    /// first) into pages between pageMinPercent and pageMaxPercent of the
    /// width tall (the last may be shorter). Cuts go in the middle of blank
    /// bands (rows of one colour) where it can, a tall band preferred, else at
    /// the row with the least ink; among those, pages near pageTargetPercent.
    static func slicePages(_ pictures: [ScreenshotSignature], _ pieces: [ScreenshotPiece]) -> [ScreenshotPage] {
        let strip = pieces.filter { !$0.box.isEmpty }
        if strip.isEmpty { return [] }
        let width = strip[0].box.width
        let total = strip.reduce(0) { $0 + $1.box.height }
        let minHeight = max(1, width * pageMinPercent / 100)
        let maxHeight = max(minHeight, width * pageMaxPercent / 100)
        let target = width * pageTargetPercent / 100
        if total <= maxHeight { return [ScreenshotPage(pieces: strip)] }

        var blank = [Bool](repeating: false, count: total)
        var ink = [Int](repeating: 0, count: total)
        var row = 0
        for piece in strip {
            let sig = pictures[piece.picture]
            let (b0, b1) = binsInside(sig, piece.box.x0, piece.box.x1)
            let nb = b1 - b0
            var scratch = [Int](repeating: 0, count: nb)
            for y in piece.box.y0..<piece.box.y1 {
                let med = rowMedian(sig, y, b0, b1, &scratch)
                var calm = true
                var sum = 0
                for b in b0..<b1 {
                    let d = abs(sig.mean(y, b) - med)
                    let s = sig.spread(y, b)
                    if d > solidTolerance || s > solidSpread { calm = false }
                    sum += d + s / 2
                }
                blank[row] = calm
                ink[row] = sum * 1000 / (nb * 255)
                row += 1
            }
        }

        var cost = [Int](repeating: -1, count: total + 1)
        func offer(_ position: Int, _ value: Int) {
            if position <= 0 || position >= total { return }
            if cost[position] < 0 || value < cost[position] { cost[position] = value }
        }
        let gapGood = max(8, width * gapGoodPercent / 100)
        var y = 0
        while y < total {
            if !blank[y] {
                y += 1
                continue
            }
            var end = y
            while end < total && blank[end] { end += 1 }
            let length = end - y
            if length >= gapMinRows {
                let value = length >= gapGood ? 0 : costShortGap
                offer(y + length / 2, value)
                if length > width / 2 {
                    let step = max(1, width / 4)
                    var p = y + width / 8
                    while p < end - width / 8 {
                        offer(p, value)
                        p += step
                    }
                }
            }
            y = end
        }
        let block = max(1, width / 4)
        var start = 0
        while start < total {
            let stop = min(total, start + block)
            var bestRow = -1
            for r in start..<stop where !blank[r] {
                if bestRow < 0 || ink[r] < ink[bestRow] { bestRow = r }
            }
            if bestRow >= 0 { offer(bestRow, costInk + ink[bestRow]) }
            start = stop
        }

        var positions = [0]
        for p in 1..<total where cost[p] >= 0 { positions.append(p) }
        positions.append(total)
        let last = positions.count - 1
        let inf = Int.max / 4
        var best = [Int](repeating: inf, count: positions.count)
        var from = [Int](repeating: -1, count: positions.count)
        best[0] = 0
        for j in 1...last {
            var i = j - 1
            while i >= 0 {
                let h = positions[j] - positions[i]
                if h > maxHeight { break }
                if (h >= minHeight || j == last) && best[i] < inf {
                    var penalty = abs(h - target) * 100 / width
                    if h < minHeight { penalty += 2000 + (minHeight - h) * 1000 / width }
                    let value = best[i] + costPage + penalty + (j == last ? 0 : cost[positions[j]])
                    if value < best[j] {
                        best[j] = value
                        from[j] = i
                    }
                }
                i -= 1
            }
        }
        var cuts: [Int] = []
        if best[last] >= inf {
            var p = target
            while p < total {
                cuts.append(p)
                p += max(1, target)
            }
        } else {
            var k = from[last]
            while k > 0 {
                cuts.append(positions[k])
                k = from[k]
            }
            cuts.reverse()
        }
        let bounds = [0] + cuts + [total]
        return (0..<(bounds.count - 1)).map { ScreenshotPage(pieces: piecesBetween(strip, bounds[$0], bounds[$0 + 1])) }
    }

    private static func piecesBetween(_ strip: [ScreenshotPiece], _ top: Int, _ bottom: Int) -> [ScreenshotPiece] {
        var out: [ScreenshotPiece] = []
        var at = 0
        for piece in strip {
            let h = piece.box.height
            let a = max(top, at)
            let b = min(bottom, at + h)
            if b > a {
                out.append(ScreenshotPiece(picture: piece.picture,
                                           box: ScreenshotBox(x0: piece.box.x0, y0: piece.box.y0 + a - at,
                                                              x1: piece.box.x1, y1: piece.box.y0 + b - at)))
            }
            at += h
        }
        return out
    }

    /// Rules 5 and 6 for the vertical layout: `pictures` in reading order with
    /// their crop `boxes` (use the unified boxes), each picture's repeat of the
    /// one before cut off, consecutive pictures of the same crop width joined
    /// into one strip and cut into pages. `previous` / `previousBox`: the last
    /// page already in the comic when adding to it, compared with the first
    /// picture; old pages are not cut again.
    static func planWebtoon(_ pictures: [ScreenshotSignature], boxes: [ScreenshotBox],
                            previous: ScreenshotSignature? = nil, previousBox: ScreenshotBox? = nil) -> ScreenshotWebtoonPlan {
        let n = pictures.count
        var overlaps = [Int](repeating: 0, count: n)
        for i in 0..<n {
            let sig = i == 0 ? previous : pictures[i - 1]
            let box = i == 0 ? previousBox : boxes[i - 1]
            if let sig, let box { overlaps[i] = overlap(sig, box, pictures[i], boxes[i]) }
        }
        var pages: [ScreenshotPage] = []
        var strip: [ScreenshotPiece] = []
        for i in 0..<n {
            let box = boxes[i]
            if overlaps[i] >= box.height { continue }
            let piece = ScreenshotPiece(picture: i, box: ScreenshotBox(x0: box.x0, y0: box.y0 + overlaps[i], x1: box.x1, y1: box.y1))
            if !strip.isEmpty && strip[0].box.width != piece.box.width {
                pages.append(contentsOf: slicePages(pictures, strip))
                strip.removeAll()
            }
            strip.append(piece)
        }
        if !strip.isEmpty { pages.append(contentsOf: slicePages(pictures, strip)) }
        return ScreenshotWebtoonPlan(overlaps: overlaps, pages: pages)
    }

    // MARK: - Rule 7

    /// Whether a batch looks like a vertical comic: most consecutive pictures
    /// overlap, or the cropped pictures are tall (median height ≥ 1.8 × width).
    /// `boxes` and `overlaps`: the kept pictures', in order; empty boxes are not
    /// measured (`analyzeBatch` empties the ones whose bars were not found).
    static func suggestWebtoon(_ boxes: [ScreenshotBox], overlaps: [Int]) -> Bool {
        let n = boxes.count
        if n == 0 { return false }
        if n >= 2 {
            var with = 0
            for i in 1..<n where i < overlaps.count && overlaps[i] > 0 { with += 1 }
            if with > 0 && with * 2 >= n - 1 { return true }
        }
        let aspects = boxes.filter { !$0.isEmpty }.map { $0.height * 100 / $0.width }.sorted()
        if aspects.isEmpty { return false }
        return aspects[(aspects.count - 1) / 2] >= webtoonAspectPercent
    }

    /// Whether an existing comic (CBZ …) opens as a vertical comic: most pages taller than 2.5 × their width.
    static func defaultToWebtoon(_ pageSizes: [(width: Int, height: Int)]) -> Bool {
        if pageSizes.isEmpty { return false }
        let tall = pageSizes.filter { $0.width > 0 && $0.height * 10 > $0.width * 25 }.count
        return tall * 2 > pageSizes.count
    }
}

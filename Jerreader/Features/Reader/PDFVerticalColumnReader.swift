import CoreGraphics
import Foundation

// 2.7.0 §3.2: vertical Japanese on a scanned PDF page, read the way comic
// text is read. Vision's whole-page request does not read vertical
// Japanese (on the evaluation pages it returned no line at all); a page
// whose recognized lines are mostly vertical, or whose ink stands in
// columns while Vision found little Japanese, is read again column by
// column: the page's contrast is stretched and the page straightened, its
// glyphs are gathered into columns with the comic page geometry
// (`MangaTextLocator.analyzeGlyphs`, which marks the furigana and keeps
// them out; furigana run together into tall blobs are taken out first),
// each column is read by Live Text from its own rectangle of the page,
// then re-laid as one horizontal line (`MangaTextCrops.restackedVertical`)
// for Live Text and for Vision when that reads too little or too much,
// and its long-vowel and dash marks are put back by the shapes of its
// cells (`MangaTextPolicy.repaired`). Every column becomes one OCR line
// (text + column box) for `PDFOCRTextSelector`. Horizontal pages keep
// Vision's lines unchanged. No UIKit: the 2.7.0 Mac evaluation (kept
// outside the repository, synthetic pages only) runs this file as it is. Crops tried and why (evaluation, 2.7.0): the plain
// rectangle reads best; `glyphsOnly` and a rectangle with the other ink
// wiped lose 一 二 and turn many 。 into 、 or drop them, and a column
// without its 。 runs sentences together.

enum PDFVerticalColumnReader {
    enum Decision: String, Sendable {
        /// Vision's lines kept: a horizontal page, or nothing to read.
        case horizontal
        /// Most recognized characters sit in vertical lines.
        case verticalLines
        /// Vision read little Japanese, but the ink stands in columns.
        case verticalGeometry
    }

    /// One column (or one tier of a column) of a page.
    struct Column: Sendable {
        let location: MangaTextLocation
        /// On the straightened page, in pixels of `Layout.analysis`.
        let rect: MangaPixelRect
        /// On the page as given, unit coordinates with a lower-left origin
        /// (Vision's, like `PDFOCRTextObservation.boundingBox`).
        let box: CGRect
    }

    struct Layout: @unchecked Sendable {
        /// The straightened page.
        let analysis: MangaPageAnalysis
        let glyphSize: Double
        let skewDegrees: Double
        /// The ink reads in columns.
        let isVertical: Bool
        /// Right to left, then top to bottom.
        let columns: [Column]
    }

    struct Reading: Sendable {
        let decision: Decision
        let observations: [PDFOCRTextObservation]
        let layout: Layout?
        /// Which crop each column was read from (for the evaluation log).
        let tries: [String]
    }

    /// Vision's lines, replaced by column readings when the page is vertical.
    static func observations(
        for image: CGImage,
        recognized: [PDFOCRTextObservation],
        bookLanguage: String?
    ) async -> [PDFOCRTextObservation] {
        await read(image: image, recognized: recognized, bookLanguage: bookLanguage).observations
    }

    /// Crops tried on a column, in order (`readColumn`).
    static let columnAttempts = ["box", "restacked", "vision restacked"]
    /// Columns read at the same time, each with its own recognizer.
    static let concurrentColumns = 2

    static func read(
        image: CGImage,
        recognized: [PDFOCRTextObservation],
        bookLanguage: String?,
        makeRecognizer: @escaping @Sendable () -> any MangaTextRecognizer = { MangaRecognizers.preferred() },
        attempts: [String] = columnAttempts,
        lanes: Int = concurrentColumns
    ) async -> Reading {
        let unchanged = Reading(decision: .horizontal, observations: recognized, layout: nil, tries: [])
        let language = textLanguage(bookLanguage)
        guard let language else { return unchanged }
        let decision = verticalDecision(recognized: recognized)
        guard decision != .horizontal || mayBeVerticalScan(recognized: recognized) else {
            return unchanged
        }
        guard !Task.isCancelled,
              let gray = MangaPageTextReader.grayImage(from: image, width: image.width, height: image.height),
              let layout = Self.layout(of: gray),
              !Task.isCancelled
        else { return unchanged }
        guard layout.isVertical, !layout.columns.isEmpty else { return unchanged }
        // A few columns at a time, each lane with its own recognizer; the
        // readings are put back in column order.
        let queue = ColumnQueue(count: layout.columns.count)
        var readings = [(text: String, used: String)](repeating: ("", "none"), count: layout.columns.count)
        await withTaskGroup(of: [(Int, String, String)].self) { group in
            for _ in 0 ..< max(1, min(lanes, layout.columns.count)) {
                group.addTask {
                    let recognizer = makeRecognizer()
                    var done: [(Int, String, String)] = []
                    while !Task.isCancelled, let index = await queue.take() {
                        let reading = await readColumn(
                            layout.columns[index],
                            in: layout,
                            language: language,
                            recognizer: recognizer,
                            attempts: attempts
                        )
                        done.append((index, reading.text, reading.used))
                    }
                    return done
                }
            }
            for await lane in group {
                for (index, text, used) in lane {
                    readings[index] = (text, used)
                }
            }
        }
        guard !Task.isCancelled else { return unchanged }
        var observations: [PDFOCRTextObservation] = []
        for (column, reading) in zip(layout.columns, readings) where !reading.text.isEmpty {
            observations.append(PDFOCRTextObservation(text: reading.text, boundingBox: column.box))
        }
        guard !observations.isEmpty else { return unchanged }
        return Reading(
            decision: decision == .horizontal ? .verticalGeometry : decision,
            observations: observations,
            layout: layout,
            tries: readings.map(\.used)
        )
    }

    /// Hands out column indices to the lanes of `read`.
    private actor ColumnQueue {
        private var next = 0
        private let count: Int

        init(count: Int) {
            self.count = count
        }

        func take() -> Int? {
            guard next < count else { return nil }
            defer { next += 1 }
            return next
        }
    }

    // MARK: - Deciding

    /// Japanese and Chinese books (and books with no language) can be set vertically.
    static func textLanguage(_ bookLanguage: String?) -> MangaTextLanguage? {
        guard let tag = bookLanguage?.lowercased(), !tag.isEmpty else { return .japanese }
        if tag.hasPrefix("ja") { return .japanese }
        if tag.hasPrefix("zh") { return .chinese }
        return nil
    }

    /// Vertical lines hold most of the recognized characters
    /// (`PDFOCRTextSelector.verticalCharacterShare`).
    static func verticalDecision(recognized: [PDFOCRTextObservation]) -> Decision {
        let share = PDFOCRTextSelector.verticalCharacterShare(of: recognized)
        return share.vertical >= 6 && share.vertical * 2 > share.total ? .verticalLines : .horizontal
    }

    /// Vision found little Japanese on the page: the page geometry decides.
    static func mayBeVerticalScan(recognized: [PDFOCRTextObservation]) -> Bool {
        var japanese = 0
        var total = 0
        for observation in recognized {
            for character in observation.text where !character.isWhitespace {
                total += 1
                if MangaTextPolicy.isKana(character) || MangaTextPolicy.isHan(character) { japanese += 1 }
            }
        }
        return japanese < 80 || japanese * 2 < total
    }

    // MARK: - Columns

    /// The page straightened and its glyphs gathered into columns.
    static func layout(of page: MangaGrayImage) -> Layout? {
        let gray = stretched(page)
        let first = MangaPageAnalysis(image: gray)
        guard let firstGlyphs = glyphCandidates(first) else { return nil }
        let skew = skewDegrees(first, ids: firstGlyphs.large, size: firstGlyphs.size)
        var analysis = first
        var glyphs = firstGlyphs
        if abs(skew) >= 0.15 {
            let straightened = rotated(gray, degrees: skew, fill: first.paperWhite)
            let second = MangaPageAnalysis(image: straightened)
            guard let secondGlyphs = glyphCandidates(second) else { return nil }
            analysis = second
            glyphs = secondGlyphs
        }
        let size = glyphs.size
        guard isColumnar(analysis, ids: glyphs.large, size: size) else {
            return Layout(analysis: analysis, glyphSize: size, skewDegrees: skew, isVertical: false, columns: [])
        }
        var ids = glyphs.all
        var pageLayout = MangaTextLocator.analyzeGlyphs(
            analysis, ids: ids, detectsFurigana: true, forcesVertical: true
        )
        // Dense furigana run together into tall blobs that pass for
        // glyphs and stand as columns of their own; such a column is taken
        // out (its narrow blobs left out of the page) and the page judged again.
        let rubyRuns = furiganaRuns(analysis, ids: ids, centers: pageLayout.lineCenters, size: pageLayout.glyphSize)
        if !rubyRuns.isEmpty {
            ids.removeAll { rubyRuns.contains($0) }
            pageLayout = MangaTextLocator.analyzeGlyphs(
                analysis, ids: ids, detectsFurigana: true, forcesVertical: true
            )
        }
        guard !pageLayout.lineCenters.isEmpty, pageLayout.glyphSize >= 6,
              let pageRect = analysis.bounds(of: ids)
        else { return nil }
        let page = MangaTextLocation(
            source: .freeText,
            bounds: pageRect,
            textBounds: pageRect,
            layout: pageLayout,
            inkIDs: ids,
            region: nil,
            isInverted: false
        )
        let lines = MangaTextLocator.textLines(analysis, location: page)
        var columns: [Column] = []
        for line in lines {
            for segment in tiers(of: line.glyphIDs, in: analysis, size: pageLayout.glyphSize) {
                guard let rect = analysis.bounds(of: segment) else { continue }
                var layout = MangaGlyphLayout()
                layout.glyphSize = pageLayout.glyphSize
                layout.isVertical = true
                layout.lineCenters = [Double(rect.minX + rect.maxX) / 2]
                let location = MangaTextLocation(
                    source: .freeText,
                    bounds: rect,
                    textBounds: rect,
                    layout: layout,
                    inkIDs: segment,
                    region: nil,
                    isInverted: false
                )
                columns.append(Column(
                    location: location,
                    rect: rect,
                    box: pageBox(rect, analysis: analysis, skew: skew)
                ))
            }
        }
        columns.sort { lhs, rhs in
            let size = pageLayout.glyphSize
            let lhsX = Double(lhs.rect.minX + lhs.rect.maxX) / 2
            let rhsX = Double(rhs.rect.minX + rhs.rect.maxX) / 2
            if abs(lhsX - rhsX) > 0.6 * size { return lhsX > rhsX }
            return lhs.rect.minY < rhs.rect.minY
        }
        return Layout(
            analysis: analysis,
            glyphSize: pageLayout.glyphSize,
            skewDegrees: skew,
            isVertical: true,
            columns: columns
        )
    }

    /// The page's contrast stretched from its darkest ink (the 1st
    /// percentile) to its paper (the median, less a margin): a light scan
    /// of thin type otherwise breaks every stroke at the comic ink
    /// threshold and the glyphs fall apart into specks.
    static func stretched(_ gray: MangaGrayImage) -> MangaGrayImage {
        var histogram = [Int](repeating: 0, count: 256)
        for value in gray.pixels { histogram[Int(value)] += 1 }
        func percentile(_ fraction: Double) -> Int {
            let target = Int(Double(gray.pixels.count) * fraction)
            var seen = 0
            for value in 0 ..< 256 {
                seen += histogram[value]
                if seen > target { return value }
            }
            return 255
        }
        let ink = percentile(0.01)
        let paper = percentile(0.5)
        let span = max(paper - 24 - ink, 40)
        var table = [UInt8](repeating: 0, count: 256)
        for value in 0 ..< 256 {
            table[value] = UInt8(min(max((value - ink) * 255 / span, 0), 255))
        }
        return MangaGrayImage(width: gray.width, height: gray.height, pixels: gray.pixels.map { table[Int($0)] })
    }

    struct GlyphCandidates {
        let size: Double
        /// Everything that may be text, furigana and marks included.
        let all: [Int32]
        /// Glyph-sized blobs.
        let large: [Int32]
    }

    /// The ink that may be text: not touching the page edge, not a drawing
    /// or a rule, not a speck; and the glyph size (`analyzeGlyphs`' rule).
    static func glyphCandidates(_ analysis: MangaPageAnalysis) -> GlyphCandidates? {
        let blobs = analysis.inkBlobs
        let maximum = Double(max(analysis.width, analysis.height)) * 0.06
        var sized: [(Int32, MangaBlob)] = []
        for (index, blob) in blobs.enumerated() where blob.area >= 4 && !blob.touchesBorder && blob.dimension <= maximum {
            sized.append((Int32(index), blob))
        }
        guard sized.count >= 12 else { return nil }
        let dimensions = sized.map(\.1.dimension).sorted(by: >)
        // `analyzeGlyphs`' rule (the sixth largest), but never below the
        // size of the blobs that hold the first 30 % of the ink: on a page
        // set with furigana throughout, ruby kana and the pieces of split
        // kanji outnumber whole glyphs and pull the sixth down to ruby size.
        var size = dimensions[min(dimensions.count - 1, dimensions.count / 6)]
        let byDimension = sized.sorted { $0.1.dimension > $1.1.dimension }
        let totalInk = byDimension.reduce(0) { $0 + $1.1.area }
        var inked = 0
        for (_, blob) in byDimension {
            inked += blob.area
            if Double(inked) >= 0.3 * Double(totalInk) {
                size = max(size, blob.dimension)
                break
            }
        }
        guard size >= 8 else { return nil }
        let all = sized.filter { $0.1.dimension <= 2.5 * size && $0.1.dimension >= 0.08 * size }.map(\.0)
        let large = sized.filter { $0.1.dimension >= 0.7 * size && $0.1.dimension <= 2.5 * size }.map(\.0)
        guard large.count >= 8 else { return nil }
        return GlyphCandidates(size: size, all: all, large: large)
    }

    /// The angle (degrees) the columns lean by: the one under which the
    /// glyph centres stack into the sharpest columns.
    static func skewDegrees(_ analysis: MangaPageAnalysis, ids: [Int32], size: Double) -> Double {
        let centers = ids.map { (analysis.inkBlobs[Int($0)].centerX, analysis.inkBlobs[Int($0)].centerY) }
        let bin = max(size * 0.25, 2)
        var best = 0.0
        var bestScore = -1.0
        var angle = -3.0
        while angle <= 3.0001 {
            let slope = tan(angle * .pi / 180)
            var counts: [Int: Int] = [:]
            for (x, y) in centers {
                counts[Int(((x - y * slope) / bin).rounded(.down)), default: 0] += 1
            }
            let score = counts.values.reduce(0.0) { $0 + Double($1 * $1) }
            if score > bestScore + 1e-9 || (abs(score - bestScore) <= 1e-9 && abs(angle) < abs(best)) {
                bestScore = score
                best = angle
            }
            angle += 0.1
        }
        return (best * 10).rounded() / 10
    }

    /// The page turned so a column leaning by `degrees` stands upright;
    /// what comes in from outside is paper.
    static func rotated(_ gray: MangaGrayImage, degrees: Double, fill: UInt8) -> MangaGrayImage {
        let width = gray.width
        let height = gray.height
        let radians = degrees * .pi / 180
        let cosine = cos(radians)
        let sine = sin(radians)
        let centerX = Double(width) / 2
        let centerY = Double(height) / 2
        var out = [UInt8](repeating: fill, count: width * height)
        gray.pixels.withUnsafeBufferPointer { source in
            for y in 0 ..< height {
                let dy = Double(y) - centerY
                for x in 0 ..< width {
                    let dx = Double(x) - centerX
                    let sx = centerX + dx * cosine + dy * sine
                    let sy = centerY - dx * sine + dy * cosine
                    let x0 = Int(sx.rounded(.down))
                    let y0 = Int(sy.rounded(.down))
                    guard x0 >= 0, y0 >= 0, x0 + 1 < width, y0 + 1 < height else { continue }
                    let fx = sx - Double(x0)
                    let fy = sy - Double(y0)
                    let p00 = Double(source[y0 * width + x0])
                    let p10 = Double(source[y0 * width + x0 + 1])
                    let p01 = Double(source[(y0 + 1) * width + x0])
                    let p11 = Double(source[(y0 + 1) * width + x0 + 1])
                    let top = p00 + (p10 - p00) * fx
                    let bottom = p01 + (p11 - p01) * fx
                    out[y * width + x] = UInt8(min(max((top + (bottom - top) * fy).rounded(), 0), 255))
                }
            }
        }
        return MangaGrayImage(width: width, height: height, pixels: out)
    }

    /// A rectangle of the straightened page as a Vision box on the page as
    /// given: its centre turned back with the page, its size kept. (The
    /// box around the turned rectangle would be a glyph wider at 1.5° and
    /// reach into the next column.)
    static func pageBox(_ rect: MangaPixelRect, analysis: MangaPageAnalysis, skew: Double) -> CGRect {
        let width = Double(analysis.width)
        let height = Double(analysis.height)
        let radians = skew * .pi / 180
        let dx = Double(rect.minX + rect.maxX + 1) / 2 - width / 2
        let dy = Double(rect.minY + rect.maxY + 1) / 2 - height / 2
        let centerX = width / 2 + dx * cos(radians) + dy * sin(radians)
        let centerY = height / 2 - dx * sin(radians) + dy * cos(radians)
        let boxWidth = Double(rect.width)
        let boxHeight = Double(rect.height)
        let minX = max(centerX - boxWidth / 2, 0)
        let maxX = min(centerX + boxWidth / 2, width)
        let minY = max(centerY - boxHeight / 2, 0)
        let maxY = min(centerY + boxHeight / 2, height)
        return CGRect(
            x: minX / width,
            y: 1 - maxY / height,
            width: max(maxX - minX, 1) / width,
            height: max(maxY - minY, 1) / height
        )
    }

    /// Whether the glyphs stand in columns: most have a close neighbour
    /// above or below them and far fewer one beside them (centres at least
    /// 0.75 glyph apart, so the halves of one kanji never vote).
    static func isColumnar(_ analysis: MangaPageAnalysis, ids: [Int32], size: Double) -> Bool {
        let blobs = ids.map { analysis.inkBlobs[Int($0)] }
        guard blobs.count >= 8 else { return false }
        // A grid of cells one glyph wide, so neighbours are found nearby only.
        let cell = max(size, 4)
        var grid: [Int: [Int]] = [:]
        func key(_ x: Int, _ y: Int) -> Int { x &* 100_003 &+ y }
        for (index, blob) in blobs.enumerated() {
            grid[key(Int(blob.centerX / cell), Int(blob.centerY / cell)), default: []].append(index)
        }
        var vertical = 0
        var horizontal = 0
        for (index, a) in blobs.enumerated() {
            let gx = Int(a.centerX / cell)
            let gy = Int(a.centerY / cell)
            var hasVertical = false
            var hasHorizontal = false
            for nx in gx - 2 ... gx + 2 {
                for ny in gy - 2 ... gy + 2 {
                    for other in grid[key(nx, ny)] ?? [] where other != index {
                        let b = blobs[other]
                        let (dx, dy) = a.gaps(to: b)
                        let centerDX = abs(a.centerX - b.centerX)
                        let centerDY = abs(a.centerY - b.centerY)
                        if centerDX <= 0.45 * size, centerDY >= 0.75 * size, Double(dy) <= 0.45 * size {
                            hasVertical = true
                        }
                        if centerDY <= 0.45 * size, centerDX >= 0.75 * size, Double(dx) <= 0.45 * size {
                            hasHorizontal = true
                        }
                    }
                }
            }
            if hasVertical { vertical += 1 }
            if hasHorizontal { horizontal += 1 }
        }
        return Double(vertical) >= 0.4 * Double(blobs.count) && vertical >= 2 * horizontal
    }

    /// The blobs of "columns" that are furigana run together: a column
    /// whose glyph-sized blobs are mostly narrow (under 0.62 glyph wide)
    /// and that stands 0.45–1.2 glyph right of another column.
    static func furiganaRuns(_ analysis: MangaPageAnalysis, ids: [Int32], centers: [Double], size: Double) -> Set<Int32> {
        guard centers.count >= 2, size > 0 else { return [] }
        var runs = Set<Int32>()
        for center in centers {
            guard centers.contains(where: { center - $0 > 0.45 * size && center - $0 < 1.2 * size }) else { continue }
            let members = ids.filter {
                let blob = analysis.inkBlobs[Int($0)]
                return abs(blob.centerX - center) <= 0.35 * size && blob.dimension >= 0.7 * size
            }
            guard !members.isEmpty else { continue }
            let narrow = members.filter { Double(analysis.inkBlobs[Int($0)].width) < 0.62 * size }
            guard Double(narrow.count) >= 0.6 * Double(members.count) else { continue }
            for id in ids {
                let blob = analysis.inkBlobs[Int(id)]
                if abs(blob.centerX - center) <= 0.35 * size, Double(blob.width) < 0.62 * size {
                    runs.insert(id)
                }
            }
        }
        return runs
    }

    /// A column cut where it is empty for more than two and a half glyphs:
    /// the tiers of a page set in two bands, a running head or a folio.
    static func tiers(of ids: [Int32], in analysis: MangaPageAnalysis, size: Double) -> [[Int32]] {
        let sorted = ids.sorted { analysis.inkBlobs[Int($0)].minY < analysis.inkBlobs[Int($1)].minY }
        var result: [[Int32]] = []
        var current: [Int32] = []
        var bottom = Int.min
        for id in sorted {
            let blob = analysis.inkBlobs[Int(id)]
            if !current.isEmpty, Double(blob.minY - bottom) > 2.5 * size {
                result.append(current)
                current = []
                bottom = Int.min
            }
            current.append(id)
            bottom = max(bottom, blob.maxY)
        }
        if !current.isEmpty { result.append(current) }
        // A tier of a few specks is not text.
        return result.filter { tier in
            tier.contains { analysis.inkBlobs[Int($0)].dimension >= 0.5 * size }
        }
    }

    // MARK: - Reading a column

    /// The column's rectangle of the page as printed, a fifth of a glyph
    /// wider all round, with every other blob in it (furigana, the edge of
    /// the next column) wiped with a small rim. Unlike
    /// `MangaTextCrops.glyphsOnly` it keeps the soft edges of the strokes
    /// themselves, without which Live Text drops thin characters (一 二)
    /// and the full stop of a column.
    static func columnBox(_ analysis: MangaPageAnalysis, column: Column, size: Double, padding: Int = 24) -> MangaGrayImage? {
        let margin = max(Int((0.2 * size).rounded()), 2)
        guard let box = column.rect.expanded(by: margin).clipped(width: analysis.width, height: analysis.height) else {
            return nil
        }
        let own = Set(column.location.glyphIDs)
        let rim = MangaTextCrops.rimWidth(analysis)
        var out = MangaGrayImage(width: box.width + padding * 2, height: box.height + padding * 2, fill: 255)
        for y in 0 ..< box.height {
            for x in 0 ..< box.width {
                out.pixels[(y + padding) * out.width + x + padding] =
                    analysis.normalizedPixel(analysis.image.pixels[(box.minY + y) * analysis.width + box.minX + x])
            }
        }
        for y in 0 ..< box.height {
            for x in 0 ..< box.width {
                let label = analysis.inkLabels[(box.minY + y) * analysis.width + box.minX + x]
                guard label != 0, !own.contains(label) else { continue }
                for dy in -rim ... rim {
                    for dx in -rim ... rim {
                        let ox = x + dx + padding
                        let oy = y + dy + padding
                        if ox >= 0, oy >= 0, ox < out.width, oy < out.height {
                            out.pixels[oy * out.width + ox] = 255
                        }
                    }
                }
            }
        }
        return out
    }

    /// The column read: Live Text on its rectangle of the page, then on it
    /// re-laid as one line, then Vision on that line, until a reading's
    /// length is within 12 % of the column's character cells; otherwise
    /// the reading closest in length wins.
    static func readColumn(
        _ column: Column,
        in layout: Layout,
        language: MangaTextLanguage,
        recognizer: any MangaTextRecognizer,
        attempts names: [String] = columnAttempts
    ) async -> (text: String, used: String) {
        let analysis = layout.analysis
        let location = column.location
        let cells = MangaTextCrops.verticalCells(analysis, location: location)
        // Book type is not comic lettering: a full stop drawn as a ring
        // that the threshold breaks in two is taken for dots (︙) and a
        // comma for a middle dot, and the shape repair would turn 。 into
        // … and 、 into ・. Only the strokes (ー ― 〜) are put back by shape.
        let shapes = cells.map { cell -> MangaCellShape in
            switch cell.shape {
            case .dots, .colon, .dot: return .glyph
            default: return cell.shape
            }
        }
        let expected = max(cells.count, 1)
        let factor = MangaTextCrops.readingFactor(glyphSize: layout.glyphSize)
        var attempts: [(name: String, recognizer: any MangaTextRecognizer, make: () -> MangaGrayImage?)] = []
        for name in names {
            switch name {
            case "box" where recognizer.readsVerticalText:
                attempts.append((name, recognizer, { MangaTextCrops.box(analysis, rect: column.rect, padding: 24) }))
            case "clean box" where recognizer.readsVerticalText:
                attempts.append((name, recognizer, { columnBox(analysis, column: column, size: layout.glyphSize) }))
            case "column" where recognizer.readsVerticalText:
                attempts.append((name, recognizer, { MangaTextCrops.glyphsOnly(analysis, ids: location.glyphIDs) }))
            case "restacked" where recognizer.readsVerticalText:
                attempts.append((name, recognizer, { MangaTextCrops.restackedVertical(analysis, location: location) }))
            case "vision restacked":
                attempts.append((name, VisionMangaRecognizer(), { MangaTextCrops.restackedVertical(analysis, location: location) }))
            default:
                continue
            }
        }
        var best: (text: String, score: Double, name: String)?
        for attempt in attempts {
            if Task.isCancelled { return ("", "cancelled") }
            guard let crop = attempt.make(),
                  let image = MangaPageTextReader.cgImage(from: crop, factor: factor)
            else { continue }
            let raw = await attempt.recognizer.transcript(of: image, language: language) ?? ""
            let text = MangaPageTextReader.cleaned(raw, language: language, vertical: true, shapes: shapes)
            guard MangaTextPolicy.isPlausible(
                text,
                freeText: false,
                language: language,
                encodableInShiftJIS: { String($0).data(using: .shiftJIS, allowLossyConversion: false) != nil }
            ) else { continue }
            let count = Double(text.filter { !$0.isWhitespace }.count)
            let score = abs(count - Double(expected)) / Double(expected)
            if best == nil || score < best!.score {
                best = (text, score, attempt.name)
            }
            if score <= 0.12 { break }
        }
        return best.map { ($0.text, $0.name) } ?? ("", "none")
    }
}

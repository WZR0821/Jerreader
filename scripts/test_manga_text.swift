import Foundation

// Runs shared/parity/manga_text.json and shared/parity/mobi_comic.json
// against the Swift comic rules (2.2.0). Android's MangaTextParityTest runs
// the same files against the Kotlin twins.

private struct MangaFixture: Decodable {
    struct Shape: Decodable {
        let kind: String
        let x: Int?, y: Int?, w: Int?, h: Int?
        let cx: Double?, cy: Double?, rx: Double?, ry: Double?
        let thickness: Int?
        let spacing: Int?
        let value: Int
    }
    struct Expected: Decodable {
        let source: String
        let inverted: Bool?
        let vertical: Bool?
        let lines: Int?
        let glyphSize: Double?
        let furigana: Int?
        let glyphs: Int?
        let textBounds: [Int]?
        /// 2.2.3 selection: how many segments (words, or lines) the block
        /// has, which one the point is on, and their boxes.
        let segments: Int?
        let segmentAt: Int?
        let segmentRects: [[Int]]?
    }
    struct Tap: Decodable { let x: Int; let y: Int; let expected: Expected }
    struct Manual: Decodable { let rect: [Int]; let expected: Expected }
    struct RestackedSegment: Decodable {
        let index: Int
        let width: Int
        let height: Int
        let belowCenter: Bool?
    }
    struct RestackedCheck: Decodable {
        let minWidth: Int?
        let minHeight: Int?
        let segments: [RestackedSegment]?
    }
    struct Page: Decodable {
        let name: String
        let language: String?
        let width: Int
        let height: Int
        let background: Int
        let shapes: [Shape]
        let taps: [Tap]
        let manual: [Manual]?
        let enclosedCount: Int
        let restackedWidthAtLeast: Int?
        let restacked: RestackedCheck?
        /// 2.5.0 §2: the shapes of the first enclosed block's character
        /// cells (`MangaTextCrops.verticalCells`), in reading order, and the
        /// indices of the cells turned in the restacked line.
        let cells: [String]?
        let cellsRotated: [Int]?
        /// 2.6.0: the sources of `MangaTextLocator.pageTextBlocks`, in order.
        let pageBlocks: [String]?
        /// 2.6.0: the glyph boxes of those blocks ([minX, minY, maxX, maxY]).
        let pageBlockBounds: [[Int]]?
        /// 2.6.0: `MangaTextLocator.marginFurniture` of those blocks.
        let pageMargin: [Bool]?
        /// 2.9.0: `MangaTextLocator.isShortBalloon` of those blocks.
        let pageShortBalloon: [Bool]?
        /// 2.9.0: the glyph size of each of those blocks.
        let pageGlyphSizes: [Double]?
    }
    struct TidyCase: Decodable { let language: String; let input: String; let output: String }
    struct PlausibleCase: Decodable { let language: String; let freeText: Bool; let text: String; let expected: Bool }
    struct SoundCase: Decodable { let text: String; let source: String; let expected: Bool }
    struct FormCase: Decodable { let text: String; let expected: String }
    struct FurnitureCase: Decodable { let text: String; let bounds: [Int]; let width: Int; let height: Int; let expected: Bool }
    struct ChapterCase: Decodable { let text: String; let expected: Bool }
    struct OrderCase: Decodable { let rects: [[Int]]; let rightToLeft: Bool; let expected: [Int] }
    struct ContextCase: Decodable { let texts: [String]; let index: Int; let expected: String? }
    struct ResolvedCase: Decodable { let bookLanguage: String?; let recognized: String; let expected: String }
    struct CompletenessCase: Decodable { let text: String; let expected: Int; let value: Double }
    struct ShapeRepairCase: Decodable { let text: String; let shapes: [String]; let expected: String; let language: String? }
    struct RepairCase: Decodable {
        let language: String; let vertical: Bool; let text: String; let shapes: [String]; let expected: String
    }
    struct PageTextCase: Decodable { let text: String; let language: String?; let expected: Bool }
    struct ContextRepairCase: Decodable { let language: String; let vertical: Bool; let text: String; let expected: String }
    /// 2.6.0: the size a page is analysed at (`MangaTextRules.analysisSize`, long side 2200).
    struct AnalysisSizeCase: Decodable { let width: Int; let height: Int; let expected: [Int] }
    /// 2.9.0: `isPlausiblePageText` in a short balloon or not.
    struct ShortPageTextCase: Decodable { let text: String; let language: String?; let shortBalloon: Bool; let expected: Bool }
    /// 2.9.0: `MangaTextPolicy.scriptLanguage` (nil as null).
    struct ScriptCase: Decodable { let text: String; let expected: String? }
    struct FlagCase: Decodable { let text: String; let expected: Bool }
    /// 2.9.0: `MangaTextPolicy.simplifiedOnlyHanziText`, character for character.
    struct SimplifiedTable: Decodable { let count: Int; let characters: String }
    /// 2.9.0: `MangaTextLocator.glyphSize` of blobs given as [minX, minY, maxX, maxY].
    struct GlyphSizeCase: Decodable { let name: String; let blobs: [[Int]]; let expected: Double }
    let pages: [Page]
    let tidy: [TidyCase]
    let plausible: [PlausibleCase]
    let soundEffect: [SoundCase]
    let lookupForm: [FormCase]
    let repairedSoundEffect: [FormCase]
    let furniture: [FurnitureCase]
    let readingOrder: [OrderCase]
    let context: [ContextCase]
    let resolvedLanguage: [ResolvedCase]
    let completeness: [CompletenessCase]?
    let shapeRepair: [ShapeRepairCase]?
    let contextRepair: [ContextRepairCase]?
    let repair: [RepairCase]?
    let plausiblePage: [PageTextCase]?
    let analysisSize: [AnalysisSizeCase]?
    let chapterHeading: [ChapterCase]?
    /// 2.9.0 (new keys, so an older twin skips them): pages for the glyph
    /// size and short balloons, and the short-utterance and script rules.
    let shortPages: [Page]?
    let shortUtterance: [PageTextCase]?
    let plausiblePageShort: [ShortPageTextCase]?
    let scriptLanguage: [ScriptCase]?
    let mayBeChinese: [FlagCase]?
    let clearlyChinese: [ShortPageTextCase]?
    let simplifiedOnly: SimplifiedTable?
    let glyphSize: [GlyphSizeCase]?
}

private struct MobiFixture: Decodable {
    struct Expected: Decodable {
        let error: String?
        let pages: [Int]?
        let types: [String]?
        let orderFromText: Bool?
        let rightToLeft: Bool?
        let title: String?
        let author: String?
        let language: String?
    }
    struct File: Decodable { let name: String; let base64: String; let expected: Expected }
    struct Palm: Decodable { let input: String; let output: String }
    struct Trailing: Decodable { let record: String; let flags: Int; let size: Int }
    let files: [File]
    let palmdoc: [Palm]
    let trailing: [Trailing]
}

private var failures = 0
private var checks = 0

private func expect(_ condition: Bool, _ message: @autoclosure () -> String) {
    checks += 1
    if !condition {
        failures += 1
        print("FAIL: \(message())")
    }
}

private func draw(_ page: MangaFixture.Page) -> MangaGrayImage {
    var image = MangaGrayImage(width: page.width, height: page.height, fill: UInt8(page.background))
    func set(_ x: Int, _ y: Int, _ value: Int) {
        guard x >= 0, y >= 0, x < page.width, y < page.height else { return }
        image.pixels[y * page.width + x] = UInt8(value)
    }
    for shape in page.shapes {
        switch shape.kind {
        case "rect":
            for y in shape.y! ..< shape.y! + shape.h! { for x in shape.x! ..< shape.x! + shape.w! { set(x, y, shape.value) } }
        case "frame":
            let t = shape.thickness!
            for y in shape.y! ..< shape.y! + shape.h! {
                for x in shape.x! ..< shape.x! + shape.w! {
                    if x < shape.x! + t || x >= shape.x! + shape.w! - t || y < shape.y! + t || y >= shape.y! + shape.h! - t {
                        set(x, y, shape.value)
                    }
                }
            }
        case "ellipse", "ellipseRing":
            let cx = shape.cx!, cy = shape.cy!, rx = shape.rx!, ry = shape.ry!
            let t = Double(shape.thickness ?? 0)
            for y in Int(cy - ry) - 1 ... Int(cy + ry) + 1 {
                for x in Int(cx - rx) - 1 ... Int(cx + rx) + 1 {
                    let dx = Double(x) - cx, dy = Double(y) - cy
                    let outer = (dx / rx) * (dx / rx) + (dy / ry) * (dy / ry)
                    guard outer <= 1 else { continue }
                    if shape.kind == "ellipse" {
                        set(x, y, shape.value)
                    } else {
                        let inner = (dx / (rx - t)) * (dx / (rx - t)) + (dy / (ry - t)) * (dy / (ry - t))
                        if inner > 1 { set(x, y, shape.value) }
                    }
                }
            }
        case "dots":
            for y in stride(from: shape.y!, to: shape.y! + shape.h!, by: shape.spacing!) {
                for x in stride(from: shape.x!, to: shape.x! + shape.w!, by: shape.spacing!) {
                    set(x, y, shape.value); set(x + 1, y, shape.value); set(x, y + 1, shape.value); set(x + 1, y + 1, shape.value)
                }
            }
        default:
            fatalError("unknown shape \(shape.kind)")
        }
    }
    return image
}

private func check(_ location: MangaTextLocation?, _ expected: MangaFixture.Expected, _ label: String) {
    guard let location else {
        expect(expected.source == "nothing", "\(label): found nothing, expected \(expected.source)")
        return
    }
    expect(location.source.rawValue == expected.source, "\(label): source \(location.source.rawValue), expected \(expected.source)")
    if let inverted = expected.inverted { expect(location.isInverted == inverted, "\(label): inverted \(location.isInverted)") }
    if let vertical = expected.vertical { expect(location.layout.isVertical == vertical, "\(label): vertical \(location.layout.isVertical)") }
    if let lines = expected.lines { expect(location.layout.lineCount == lines, "\(label): lines \(location.layout.lineCount), expected \(lines)") }
    if let size = expected.glyphSize { expect(location.layout.glyphSize == size, "\(label): glyph size \(location.layout.glyphSize), expected \(size)") }
    if let furigana = expected.furigana { expect(location.layout.furiganaIDs.count == furigana, "\(label): furigana \(location.layout.furiganaIDs.count), expected \(furigana)") }
    if let glyphs = expected.glyphs { expect(location.glyphIDs.count == glyphs, "\(label): glyphs \(location.glyphIDs.count), expected \(glyphs)") }
    if let bounds = expected.textBounds {
        let actual = [location.textBounds.minX, location.textBounds.minY, location.textBounds.maxX, location.textBounds.maxY]
        expect(actual == bounds, "\(label): text bounds \(actual), expected \(bounds)")
    }
}

/// The selection segments of a located block (2.2.3 §7), as the reader
/// makes them: words for English rows, lines otherwise; reach one glyph.
private func checkSegments(
    _ analysis: MangaPageAnalysis,
    _ location: MangaTextLocation,
    _ tap: MangaFixture.Tap,
    _ lang: MangaTextLanguage,
    _ label: String
) {
    let expected = tap.expected
    guard expected.segments != nil || expected.segmentAt != nil || expected.segmentRects != nil else { return }
    let segments = MangaTextLocator.selectionSegments(analysis, location: location, latin: lang == .english)
    if let count = expected.segments {
        expect(segments.count == count, "\(label): segments \(segments.count), expected \(count)")
    }
    if let index = expected.segmentAt {
        let actual = MangaTextLocator.segmentIndex(
            segments, x: tap.x, y: tap.y, reach: max(location.layout.glyphSize, 8)
        )
        expect(actual == index, "\(label): segment at point \(String(describing: actual)), expected \(index)")
    }
    if let rects = expected.segmentRects {
        let actual = segments.map { [$0.rect.minX, $0.rect.minY, $0.rect.maxX, $0.rect.maxY] }
        expect(actual == rects, "\(label): segment rects \(actual), expected \(rects)")
    }
}

/// A location found on a locally stretched copy, moved back onto the page.
private func pageLocation(_ location: MangaTextLocation, offsetX: Int, offsetY: Int) -> MangaTextLocation {
    func moved(_ rect: MangaPixelRect) -> MangaPixelRect {
        MangaPixelRect(minX: rect.minX + offsetX, minY: rect.minY + offsetY, maxX: rect.maxX + offsetX, maxY: rect.maxY + offsetY)
    }
    return MangaTextLocation(
        source: location.source,
        bounds: moved(location.bounds),
        textBounds: moved(location.textBounds),
        layout: location.layout,
        inkIDs: location.inkIDs,
        region: location.region,
        isInverted: location.isInverted
    )
}

private func language(_ name: String) -> MangaTextLanguage {
    MangaTextLanguage(rawValue: name)!
}

private func restackedSegments(_ image: MangaGrayImage) -> [MangaPixelRect] {
    var segments: [MangaPixelRect] = []
    var startX: Int?
    var minY = Int.max
    var maxY = -1
    for x in 0 ..< image.width {
        var colMinY = Int.max
        var colMaxY = -1
        for y in 0 ..< image.height where image.pixels[y * image.width + x] < 250 {
            if y < colMinY { colMinY = y }
            if y > colMaxY { colMaxY = y }
        }
        if colMaxY >= 0 {
            if startX == nil { startX = x; minY = colMinY; maxY = colMaxY }
            else { minY = min(minY, colMinY); maxY = max(maxY, colMaxY) }
        } else if let sx = startX {
            segments.append(MangaPixelRect(minX: sx, minY: minY, maxX: x - 1, maxY: maxY))
            startX = nil
        }
    }
    if let sx = startX {
        segments.append(MangaPixelRect(minX: sx, minY: minY, maxX: image.width - 1, maxY: maxY))
    }
    return segments
}

private func runManga(_ fixture: MangaFixture) {
    for page in fixture.pages + (fixture.shortPages ?? []) {
        let lang = language(page.language ?? "japanese")
        let image = draw(page)
        let analysis = MangaPageAnalysis(image: image)
        var inverted: MangaPageAnalysis?
        for tap in page.taps {
            let dark = MangaTextLocator.isDark(image, x: tap.x, y: tap.y)
            let target: MangaPageAnalysis
            if dark {
                if inverted == nil { inverted = MangaPageAnalysis(image: image.inverted()) }
                target = inverted!
            } else {
                target = analysis
            }
            let outcome = MangaTextLocator.locate(
                in: target,
                x: tap.x,
                y: tap.y,
                isInverted: dark,
                detectsFurigana: lang.detectsFurigana,
                allowsVertical: lang.supportsVerticalText
            )
            let label = "\(page.name) tap (\(tap.x),\(tap.y))"
            switch outcome {
            case let .text(location):
                check(location, tap.expected, label)
                checkSegments(target, location, tap, lang, label)
            case .nothing:
                if !dark,
                   let local = MangaTextLocator.coloredBoxAnalysis(
                       image, x: tap.x, y: tap.y, whiteThreshold: analysis.whiteThreshold
                   ),
                   case let .text(localLocation) = MangaTextLocator.locate(
                       in: local.analysis,
                       x: local.tapX,
                       y: local.tapY,
                       isInverted: false,
                       detectsFurigana: lang.detectsFurigana,
                       allowsVertical: lang.supportsVerticalText
                   )
                {
                    check(localLocation, tap.expected, label)
                } else {
                    check(nil, tap.expected, label)
                }
            }
        }
        for manual in page.manual ?? [] {
            let rect = MangaPixelRect(minX: manual.rect[0], minY: manual.rect[1], maxX: manual.rect[2], maxY: manual.rect[3])
            // As the reader does on a page that is not dark there (2.2.3):
            // a coloured caption is read on a locally stretched copy.
            let target = MangaTextLocator.manualTarget(
                in: analysis,
                rect: rect,
                detectsFurigana: lang.detectsFurigana,
                allowsVertical: lang.supportsVerticalText
            )
            check(
                target.map { pageLocation($0.location, offsetX: $0.offsetX, offsetY: $0.offsetY) },
                manual.expected,
                "\(page.name) manual \(manual.rect)"
            )
        }
        let enclosed = MangaTextLocator.enclosedRegions(
            in: analysis,
            detectsFurigana: lang.detectsFurigana,
            allowsVertical: lang.supportsVerticalText
        )
        expect(enclosed.count == page.enclosedCount, "\(page.name): \(enclosed.count) enclosed regions, expected \(page.enclosedCount)")
        if let sources = page.pageBlocks {
            let blocks = MangaTextLocator.pageTextBlocks(
                in: analysis,
                detectsFurigana: lang.detectsFurigana,
                allowsVertical: lang.supportsVerticalText
            )
            let found = blocks.map(\.source.rawValue)
            expect(found == sources, "\(page.name): page blocks \(found), expected \(sources)")
            if let margin = page.pageMargin {
                let found = MangaTextLocator.marginFurniture(analysis, blocks: blocks)
                expect(found == margin, "\(page.name): margin furniture \(found), expected \(margin)")
            }
            if let bounds = page.pageBlockBounds {
                let boxes = blocks.map { [$0.textBounds.minX, $0.textBounds.minY, $0.textBounds.maxX, $0.textBounds.maxY] }
                expect(boxes == bounds, "\(page.name): page block boxes \(boxes), expected \(bounds)")
            }
            if let short = page.pageShortBalloon {
                let found = blocks.map { MangaTextLocator.isShortBalloon(analysis, location: $0) }
                expect(found == short, "\(page.name): short balloons \(found), expected \(short)")
            }
            if let sizes = page.pageGlyphSizes {
                let found = blocks.map(\.layout.glyphSize)
                expect(found == sizes, "\(page.name): page block glyph sizes \(found), expected \(sizes)")
            }
        }
        if let minimum = page.restackedWidthAtLeast, let first = enclosed.first {
            let restacked = MangaTextCrops.restackedVertical(analysis, location: first)
            expect((restacked?.width ?? 0) >= minimum, "\(page.name): restacked width \(restacked?.width ?? 0)")
            expect((restacked?.height ?? Int.max) < (restacked?.width ?? 0), "\(page.name): restacked line is not horizontal")
        }
        if let spec = page.restacked, let first = enclosed.first {
            let restacked = MangaTextCrops.restackedVertical(analysis, location: first)
            expect(restacked != nil, "\(page.name): restacked is nil")
            if let restacked {
                if let minW = spec.minWidth {
                    expect(restacked.width >= minW, "\(page.name): restacked width \(restacked.width) < \(minW)")
                }
                if let minH = spec.minHeight {
                    expect(restacked.height >= minH, "\(page.name): restacked height \(restacked.height) < \(minH)")
                }
                let segments = restackedSegments(restacked)
                for seg in spec.segments ?? [] {
                    expect(seg.index < segments.count, "\(page.name): restacked segment \(seg.index) missing (count \(segments.count))")
                    if seg.index < segments.count {
                        let box = segments[seg.index]
                        expect(box.width == seg.width && box.height == seg.height,
                               "\(page.name): segment \(seg.index) size \(box.width)x\(box.height), expected \(seg.width)x\(seg.height)")
                        if seg.belowCenter == true {
                            expect(box.centerY > Double(restacked.height) / 2.0 + 2.0,
                                   "\(page.name): segment \(seg.index) centerY \(box.centerY) not below center \(Double(restacked.height) / 2.0)")
                        }
                    }
                }
            }
        }
        if let expectedCells = page.cells, let first = enclosed.first {
            let cells = MangaTextCrops.verticalCells(analysis, location: first)
            let shapes = cells.map(\.shape.rawValue)
            expect(shapes == expectedCells, "\(page.name): cells \(shapes), expected \(expectedCells)")
            if let rotated = page.cellsRotated {
                let turned = cells.indices.filter { cells[$0].rotates }
                expect(turned == rotated, "\(page.name): turned cells \(turned), expected \(rotated)")
            }
        }
        if let first = enclosed.first {
            expect(MangaTextCrops.enclosed(analysis, location: first) != nil, "\(page.name): no enclosed crop")
        }
    }
    for item in fixture.tidy {
        let output = MangaTextPolicy.tidy(item.input, language: language(item.language))
        expect(output == item.output, "tidy \(item.input.debugDescription) → \(output.debugDescription), expected \(item.output.debugDescription)")
    }
    for item in fixture.plausible {
        let verdict = MangaTextPolicy.isPlausible(
            item.text, freeText: item.freeText, language: language(item.language),
            encodableInShiftJIS: { String($0).data(using: .shiftJIS, allowLossyConversion: false) != nil }
        )
        expect(verdict == item.expected, "plausible \(item.text.debugDescription) (\(item.language), free \(item.freeText)) → \(verdict)")
    }
    for item in fixture.soundEffect {
        let verdict = MangaTextPolicy.isSoundEffect(item.text, source: MangaTextSource(rawValue: item.source)!, language: .japanese)
        expect(verdict == item.expected, "sound effect \(item.text) (\(item.source)) → \(verdict)")
    }
    for item in fixture.lookupForm {
        let form = MangaTextPolicy.soundEffectLookupForm(item.text)
        expect(form == item.expected, "lookup form \(item.text) → \(form), expected \(item.expected)")
    }
    for item in fixture.repairedSoundEffect {
        let form = MangaTextPolicy.repairedSoundEffect(item.text)
        expect(form == item.expected, "repaired \(item.text) → \(form), expected \(item.expected)")
    }
    for item in fixture.furniture {
        let rect = MangaPixelRect(minX: item.bounds[0], minY: item.bounds[1], maxX: item.bounds[2], maxY: item.bounds[3])
        let verdict = MangaTextPolicy.isPageFurniture(item.text, bounds: rect, pageWidth: item.width, pageHeight: item.height)
        expect(verdict == item.expected, "furniture \(item.text) \(item.bounds) → \(verdict)")
    }
    for item in fixture.chapterHeading ?? [] {
        let verdict = MangaTextPolicy.isChapterHeading(item.text)
        expect(verdict == item.expected, "chapter heading \(item.text) → \(verdict)")
    }
    for item in fixture.readingOrder {
        let rects = item.rects.map { MangaPixelRect(minX: $0[0], minY: $0[1], maxX: $0[2], maxY: $0[3]) }
        let order = MangaTextPolicy.readingOrder(rects, rightToLeft: item.rightToLeft)
        expect(order == item.expected, "reading order \(item.rects) rtl \(item.rightToLeft) → \(order), expected \(item.expected)")
    }
    for item in fixture.context {
        let context = MangaTextPolicy.context(around: item.index, texts: item.texts.map { $0 })
        expect(context == item.expected, "context \(item.texts) @\(item.index) → \(context.debugDescription)")
    }
    for item in fixture.resolvedLanguage {
        let resolved = MangaTextLanguage.resolved(bookLanguage: item.bookLanguage, recognized: item.recognized)
        expect(
            resolved.rawValue == item.expected,
            "resolved \(item.bookLanguage.debugDescription) \(item.recognized.debugDescription) → \(resolved.rawValue), expected \(item.expected)"
        )
    }
    for item in fixture.shapeRepair ?? [] {
        let shapes = item.shapes.map { MangaCellShape(rawValue: $0)! }
        let output = MangaTextPolicy.repairedByShapes(item.text, shapes: shapes, language: language(item.language ?? "japanese"))
        expect(output == item.expected, "shape repair \(item.text.debugDescription) \(item.shapes) → \(output.debugDescription), expected \(item.expected.debugDescription)")
    }
    for item in fixture.repair ?? [] {
        let shapes = item.shapes.map { MangaCellShape(rawValue: $0)! }
        let output = MangaTextPolicy.repaired(item.text, shapes: shapes, vertical: item.vertical, language: language(item.language))
        expect(
            output == item.expected,
            "repair \(item.text.debugDescription) \(item.shapes) (\(item.language), vertical \(item.vertical)) → \(output.debugDescription), expected \(item.expected.debugDescription)"
        )
    }
    for item in fixture.analysisSize ?? [] {
        let size = MangaTextRules.analysisSize(width: item.width, height: item.height, maximumSide: 2_200)
        expect([size.width, size.height] == item.expected,
               "analysis size \(item.width)x\(item.height) → \(size.width)x\(size.height), expected \(item.expected)")
    }
    for item in fixture.plausiblePage ?? [] {
        let verdict = MangaTextPolicy.isPlausiblePageText(item.text, languageTag: item.language)
        expect(verdict == item.expected, "page text \(item.text.debugDescription) (\(item.language ?? "unknown")) → \(verdict)")
    }
    for item in fixture.shortUtterance ?? [] {
        let verdict = MangaTextPolicy.isShortUtterance(item.text, languageTag: item.language)
        expect(verdict == item.expected, "short utterance \(item.text.debugDescription) (\(item.language ?? "unknown")) → \(verdict)")
    }
    for item in fixture.plausiblePageShort ?? [] {
        let verdict = MangaTextPolicy.isPlausiblePageText(item.text, languageTag: item.language, shortBalloon: item.shortBalloon)
        expect(verdict == item.expected,
               "page text \(item.text.debugDescription) (\(item.language ?? "unknown"), short balloon \(item.shortBalloon)) → \(verdict)")
    }
    for item in fixture.scriptLanguage ?? [] {
        let found = MangaTextPolicy.scriptLanguage(of: item.text)?.rawValue
        expect(found == item.expected, "script language \(item.text.debugDescription) → \(found ?? "nil"), expected \(item.expected ?? "nil")")
    }
    for item in fixture.mayBeChinese ?? [] {
        let verdict = MangaTextPolicy.mayBeChinese(item.text)
        expect(verdict == item.expected, "may be Chinese \(item.text.debugDescription) → \(verdict)")
    }
    for item in fixture.clearlyChinese ?? [] {
        let verdict = MangaTextPolicy.isClearlyChinese(item.text, shortBalloon: item.shortBalloon)
        expect(verdict == item.expected, "clearly Chinese \(item.text.debugDescription) (short balloon \(item.shortBalloon)) → \(verdict)")
    }
    if let table = fixture.simplifiedOnly {
        let ours = MangaTextPolicy.simplifiedOnlyHanziText
        expect(ours.unicodeScalars.count == table.count, "simplified-only hanzi: \(ours.unicodeScalars.count), expected \(table.count)")
        expect(ours == table.characters, "simplified-only hanzi differ from the fixture")
        expect(MangaTextPolicy.simplifiedOnlyHanzi.count == table.count, "simplified-only set: \(MangaTextPolicy.simplifiedOnlyHanzi.count)")
    }
    for item in fixture.glyphSize ?? [] {
        let blobs = item.blobs.map { box in
            MangaBlob(area: (box[2] - box[0] + 1) * (box[3] - box[1] + 1), minX: box[0], minY: box[1], maxX: box[2], maxY: box[3])
        }
        let size = MangaTextLocator.glyphSize(of: blobs)
        expect(size == item.expected, "glyph size \(item.name) → \(size), expected \(item.expected)")
    }
    for item in fixture.contextRepair ?? [] {
        let output = MangaTextPolicy.repairedByContext(item.text, vertical: item.vertical, language: language(item.language))
        expect(
            output == item.expected,
            "context repair \(item.text.debugDescription) (\(item.language), vertical \(item.vertical)) → \(output.debugDescription), expected \(item.expected.debugDescription)"
        )
    }
    for item in fixture.completeness ?? [] {
        let value = MangaTextPolicy.completeness(item.text, expected: item.expected)
        expect(abs(value - item.value) < 0.001, "completeness \(item.text.debugDescription) / \(item.expected) → \(value), expected \(item.value)")
    }
    expect(MangaTextPolicy.prefersDictionaryLookup("ドドド", isSoundEffect: true, language: .japanese) == true, "bare sfx prefers dictionary")
    expect(MangaTextPolicy.prefersDictionaryLookup("シャコーン", isSoundEffect: false, language: .japanese) == true, "enclosed katakana sfx prefers dictionary")
    expect(MangaTextPolicy.prefersDictionaryLookup("コーヒー！！", isSoundEffect: false, language: .japanese) == false, "loanword without sfx pattern does not force dictionary")
    expect(MangaTextPolicy.prefersDictionaryLookup("先生、急患です！", isSoundEffect: false, language: .japanese) == false, "sentence dialogue does not prefer dictionary")
    expect(MangaTextPolicy.prefersDictionaryLookup("BOOM!", isSoundEffect: true, language: .english) == false, "english sfx uses translation")
}

private func runMobi(_ fixture: MobiFixture) {
    for file in fixture.files {
        let data = Data(base64Encoded: file.base64)!
        do {
            let comic = try MobiComicExtractor.extract(data)
            expect(file.expected.error == nil, "\(file.name): read, expected \(file.expected.error ?? "")")
            if let pages = file.expected.pages { expect(comic.pages.map(\.record) == pages, "\(file.name): pages \(comic.pages.map(\.record)), expected \(pages)") }
            if let types = file.expected.types { expect(comic.pages.map(\.type.rawValue) == types, "\(file.name): types \(comic.pages.map(\.type.rawValue))") }
            if let fromText = file.expected.orderFromText { expect(comic.orderFromText == fromText, "\(file.name): order from text \(comic.orderFromText)") }
            expect(comic.rightToLeft == file.expected.rightToLeft, "\(file.name): rtl \(String(describing: comic.rightToLeft))")
            expect(comic.title == file.expected.title, "\(file.name): title \(String(describing: comic.title))")
            expect(comic.author == file.expected.author, "\(file.name): author \(String(describing: comic.author))")
            expect(comic.language == file.expected.language, "\(file.name): language \(String(describing: comic.language))")
            if let first = comic.pages.first {
                let image = try MobiComicExtractor.imageData(data, page: first)
                expect(MobiComicExtractor.imageType(image, 0 ..< image.count) == first.type, "\(file.name): first image bytes")
            }
        } catch let failure as MobiComicExtractor.Failure {
            expect("\(failure)" == file.expected.error, "\(file.name): failed with \(failure), expected \(file.expected.error ?? "success")")
        } catch {
            expect(false, "\(file.name): unexpected error \(error)")
        }
    }
    for item in fixture.palmdoc {
        let output = MobiComicExtractor.palmDOCDecompress([UInt8](Data(base64Encoded: item.input)!))
        expect(Data(output) == Data(base64Encoded: item.output)!, "palmdoc \(item.input) → \(String(decoding: output, as: UTF8.self))")
    }
    for item in fixture.trailing {
        let size = MobiComicExtractor.trailingEntriesSize([UInt8](Data(base64Encoded: item.record)!), flags: item.flags)
        expect(size == item.size, "trailing flags \(item.flags) → \(size), expected \(item.size)")
    }
}

@main
private enum MangaTextTests {
    static func main() throws {
        let decoder = JSONDecoder()
        let manga = try decoder.decode(MangaFixture.self, from: Data(contentsOf: URL(fileURLWithPath: "shared/parity/manga_text.json")))
        let mobi = try decoder.decode(MobiFixture.self, from: Data(contentsOf: URL(fileURLWithPath: "shared/parity/mobi_comic.json")))
        runManga(manga)
        runMobi(mobi)
        if failures > 0 {
            print("manga-text: \(failures) of \(checks) checks failed")
            exit(1)
        }
        print("manga-text: all \(checks) checks passed")
    }
}

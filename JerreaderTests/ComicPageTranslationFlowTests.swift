import CoreGraphics
import Foundation
import XCTest
@testable import Jerreader

// 2.5.0 整页翻译 in the comic reader: the page fingerprint translations are
// kept under, which blocks of a read page are sent and in what order, the
// words of the confirmation, and that 改字 or 这不是字 makes only that block
// be translated again. The same rules as Android's ComicPageTranslationPolicyTest.

final class ComicPageTranslationFlowTests: XCTestCase {
    // MARK: Fingerprint

    func testFingerprintIsStableAndTellsPagesApart() {
        // Squares that fill whole cells of the 32 x 32 thumbnail.
        let page = Self.page(width: 320, height: 448) { x, y in (x / 40 + y / 56) % 2 == 0 ? 20 : 235 }
        let same = ComicPageFingerprint.make(page)
        XCTAssertEqual(same, ComicPageFingerprint.make(page), "the same picture gives the same fingerprint")
        XCTAssertEqual(same.count, 32)

        // A grain of noise that stays within a level is the same page.
        var noisy = page
        for index in stride(from: 0, to: noisy.pixels.count, by: 97) {
            noisy.pixels[index] = noisy.pixels[index] == 20 ? 21 : 234
        }
        XCTAssertEqual(ComicPageFingerprint.make(noisy), same)

        // Another drawing is another page.
        let other = Self.page(width: 320, height: 448) { x, y in (x / 40 + y / 56) % 2 == 0 ? 235 : 20 }
        XCTAssertNotEqual(ComicPageFingerprint.make(other), same)

        // The same thumbnail as a spread is another page.
        let spread = Self.page(width: 448, height: 320) { _, _ in 255 }
        let portrait = Self.page(width: 320, height: 448) { _, _ in 255 }
        XCTAssertNotEqual(ComicPageFingerprint.make(spread), ComicPageFingerprint.make(portrait))
    }

    // MARK: Which blocks are sent

    func testItemsLeaveOutUnreadNotTextSoundEffectsAndPageNumbers() {
        let blocks = [
            Self.scanBlock("右の吹き出し", x: 0.6, y: 0.1),
            Self.scanBlock(nil, x: 0.1, y: 0.1), // a face geometry took for a balloon
            Self.scanBlock("ドン", x: 0.4, y: 0.4, soundEffect: true),
            Self.scanBlock("12", x: 0.45, y: 0.95, furniture: true),
            Self.scanBlock("左の吹き出し", x: 0.1, y: 0.5),
            Self.scanBlock("顔じゃない", x: 0.6, y: 0.6),
            Self.scanBlock("黒い枠", x: 0.3, y: 0.8, inverted: true),
            Self.scanBlock("   ", x: 0.8, y: 0.8),
        ]
        let notText = blocks[5].bounds
        let items = ComicPageTranslationPolicy.items(
            blocks,
            rightToLeft: true,
            isNotText: { ComicPageTranslationPolicy.sameBlock($0, notText) },
            correction: { _, _ in nil }
        )
        XCTAssertEqual(items.map(\.text), ["右の吹き出し", "左の吹き出し", "黒い枠"])
        XCTAssertEqual(items.map(\.number), [1, 2, 3])
        XCTAssertEqual(items.map(\.scanIndex), [0, 4, 6])
        XCTAssertEqual(items.map(\.isCaption), [false, false, true], "a black box is sent as a caption")
        XCTAssertEqual(items.first?.key, ComicPageBlockKey.make(bounds: blocks[0].bounds, text: "右の吹き出し"))
    }

    func testCorrectionReplacesTheTextSent() {
        let blocks = [Self.scanBlock("読み違い", x: 0.2, y: 0.2)]
        let items = ComicPageTranslationPolicy.items(
            blocks, rightToLeft: true, isNotText: { _ in false },
            correction: { _, recognized in recognized == "読み違い" ? "  読み直し " : nil }
        )
        XCTAssertEqual(items.map(\.text), ["読み直し"])
        XCTAssertEqual(items.first?.key, ComicPageBlockKey.make(bounds: blocks[0].bounds, text: "読み直し"))
    }

    // MARK: 改字 and 这不是字 forget one block

    func testACorrectionMakesOnlyThatBlockStale() throws {
        let blocks = [
            Self.scanBlock("一つ目", x: 0.6, y: 0.1),
            Self.scanBlock("二つ目", x: 0.1, y: 0.1),
            Self.scanBlock("三つ目", x: 0.3, y: 0.6),
        ]
        let before = ComicPageTranslationPolicy.items(
            blocks, rightToLeft: true, isNotText: { _ in false }, correction: { _, _ in nil }
        )
        let corrected = blocks[1].bounds
        let after = ComicPageTranslationPolicy.items(
            blocks, rightToLeft: true, isNotText: { _ in false },
            correction: { bounds, _ in ComicPageTranslationPolicy.sameBlock(bounds, corrected) ? "ふたつめ" : nil }
        )
        let stale = ComicPageTranslationPolicy.staleKeys(before: before, after: after)
        XCTAssertEqual(stale, [before[1].key])

        // The page's kept translations lose that block only, and only it is sent again.
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("ComicPageTranslationFlowTests-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = ComicPageTranslationStore(rootDirectoryURL: root)
        let bookID = UUID()
        let key = ComicPageTranslationKey(pageFingerprint: "page", targetLanguage: .simplifiedChinese, providerVersion: "mock-1.0")
        var texts: [String: String] = [:]
        for item in before {
            texts[item.key] = "译文 \(item.number)"
        }
        XCTAssertTrue(store.save(texts, source: "mock", for: key, bookID: bookID))
        XCTAssertTrue(store.invalidate(blockKeys: stale, pageFingerprint: "page", bookID: bookID))
        let kept = store.translations(for: key, bookID: bookID)
        XCTAssertEqual(Set(kept.keys), [before[0].key, before[2].key])
        let pending = ComicPageTranslationPolicy.pending(after, translated: Set(kept.keys))
        XCTAssertEqual(pending.map(\.text), ["ふたつめ"])
    }

    func testMarkingABlockNotTextMakesOnlyItStale() {
        let blocks = [
            Self.scanBlock("一つ目", x: 0.6, y: 0.1),
            Self.scanBlock("服の模様", x: 0.1, y: 0.1),
        ]
        let before = ComicPageTranslationPolicy.items(
            blocks, rightToLeft: true, isNotText: { _ in false }, correction: { _, _ in nil }
        )
        let marked = blocks[1].bounds
        let after = ComicPageTranslationPolicy.items(
            blocks, rightToLeft: true, isNotText: { ComicPageTranslationPolicy.sameBlock($0, marked) },
            correction: { _, _ in nil }
        )
        XCTAssertEqual(after.map(\.text), ["一つ目"])
        XCTAssertEqual(ComicPageTranslationPolicy.staleKeys(before: before, after: after), [before[1].key])
    }

    func testABlockReadOnlyInPartIsLeftInTheOriginal() {
        let blocks = [
            Self.scanBlock("全部読めた", x: 0.6, y: 0.1),
            Self.scanBlock("一部だけ", x: 0.1, y: 0.1, partial: true),
        ]
        let items = ComicPageTranslationPolicy.items(
            blocks, rightToLeft: true, isNotText: { _ in false }, correction: { _, _ in nil }
        )
        XCTAssertEqual(items.map(\.text), ["全部読めた"], "a block read only in part is neither sent nor wiped")
    }

    // MARK: What is sent, from which language

    func testBlocksAlreadyInTheTargetLanguageAreLeftAndTheSourceIsTheMajority() throws {
        let blocks = [
            Self.scanBlock("Wait for me!", x: 0.8, y: 0.05, language: .english),
            Self.scanBlock("一つ目", x: 0.6, y: 0.3),
            Self.scanBlock("二つ目", x: 0.4, y: 0.3),
            Self.scanBlock("Over there!", x: 0.2, y: 0.3, language: .english),
            Self.scanBlock("三つ目", x: 0.5, y: 0.7),
        ]
        let items = ComicPageTranslationPolicy.items(
            blocks, rightToLeft: true, isNotText: { _ in false }, correction: { _, _ in nil }
        )
        // Into English: the English balloons stay, and the page is not skipped
        // because its first balloon is English.
        let english = try XCTUnwrap(ComicPageTranslationPolicy.sendable(items, fixedSource: nil, target: .english))
        XCTAssertEqual(english.source, .japanese)
        XCTAssertEqual(english.items.map(\.text), ["一つ目", "二つ目", "三つ目"])
        // Into Chinese: everything goes, from the language most blocks were read in.
        let chinese = try XCTUnwrap(ComicPageTranslationPolicy.sendable(items, fixedSource: nil, target: .simplifiedChinese))
        XCTAssertEqual(chinese.source, .japanese)
        XCTAssertEqual(chinese.items.count, 5)
        // A tie goes to the language met first in reading order.
        let tie = try XCTUnwrap(ComicPageTranslationPolicy.sendable(
            Array(items.prefix(2)), fixedSource: nil, target: .simplifiedChinese
        ))
        XCTAssertEqual(tie.source, items[0].language.translationLanguage)
        // A source chosen in the settings is used as it is.
        let fixed = try XCTUnwrap(ComicPageTranslationPolicy.sendable(items, fixedSource: .english, target: .simplifiedChinese))
        XCTAssertEqual(fixed.source, .english)
        XCTAssertEqual(fixed.items.count, 5)
        // Nothing to send: all in the target language, or the chosen source is the target.
        XCTAssertNil(ComicPageTranslationPolicy.sendable(
            items.filter { $0.language == .english }, fixedSource: nil, target: .english
        ))
        XCTAssertNil(ComicPageTranslationPolicy.sendable(items, fixedSource: .english, target: .english))
    }

    func testOnlyACorrectionForgetsAKeptTranslation() {
        let blocks = [
            Self.scanBlock("一つ目", x: 0.6, y: 0.1),
            Self.scanBlock("読み違い", x: 0.1, y: 0.1),
            Self.scanBlock("服の模様", x: 0.3, y: 0.6),
        ]
        let before = ComicPageTranslationPolicy.items(
            blocks, rightToLeft: true, isNotText: { _ in false }, correction: { _, _ in nil }
        )
        let corrected = blocks[1].bounds
        let marked = blocks[2].bounds
        let after = ComicPageTranslationPolicy.items(
            blocks, rightToLeft: true,
            isNotText: { ComicPageTranslationPolicy.sameBlock($0, marked) },
            correction: { bounds, _ in ComicPageTranslationPolicy.sameBlock(bounds, corrected) ? "読み直し" : nil }
        )
        let stale = ComicPageTranslationPolicy.staleKeys(before: before, after: after)
        XCTAssertEqual(stale.count, 2)
        // 改字 forgets the old reading's translation; 这不是字 only hides its
        // block, so 撤销 shows the kept translation again without a request.
        let byText = Dictionary(uniqueKeysWithValues: before.map { ($0.text, $0.key) })
        XCTAssertEqual(
            ComicPageTranslationPolicy.correctedKeys(before: before, after: after),
            [byText["読み違い"]!]
        )
    }

    // MARK: Words

    func testConfirmationWording() {
        XCTAssertEqual(
            ComicPageTranslationPolicy.confirmationMessage(providerName: nil, plan: nil),
            "用本机翻译这一页识别出的文字，不消耗 token。"
        )
        XCTAssertEqual(
            ComicPageTranslationPolicy.confirmationMessage(providerName: "DeepSeek", plan: nil),
            "会把这一页识别出的文字发给 DeepSeek，会消耗 AI 的 token；只发文字，不发图片。"
        )
        let whole = MangaPageTranslationPlan(mode: .wholePage, requestCount: 1, blockCount: 6, characterCount: 84)
        XCTAssertEqual(
            ComicPageTranslationPolicy.confirmationMessage(providerName: "DeepSeek", plan: whole),
            "会把这一页识别出的文字发给 DeepSeek，会消耗 AI 的 token；只发文字，不发图片。约 84 字，1 次请求。"
        )
        let perBlock = MangaPageTranslationPlan(mode: .perBlock, requestCount: 6, blockCount: 6, characterCount: 84)
        XCTAssertEqual(ComicPageTranslationPolicy.planLine(perBlock), "共 6 段，会发 6 次请求")
        XCTAssertEqual(ComicPageTranslationPolicy.readingLabel(done: 2, total: 5), "识字 2/5")
        XCTAssertEqual(ComicPageTranslationPolicy.readingLabel(done: 0, total: 0), "识字…")
        XCTAssertEqual(ComicPageTranslationPolicy.stoppedMessage("额度用完了。"), "已停止整页翻译：额度用完了。")
        XCTAssertEqual(ComicPageTranslationPolicy.continuousOffMessage, "已关闭整页翻译“一直开着”")
    }

    func testTailCarriesTheLastThreeBlocksWithTheirTranslations() {
        let blocks = (0 ..< 5).map { Self.scanBlock("台詞\($0)", x: 0.1, y: Double($0) * 0.18) }
        let items = ComicPageTranslationPolicy.items(
            blocks, rightToLeft: true, isNotText: { _ in false }, correction: { _, _ in nil }
        )
        let tail = ComicPageTranslationPolicy.tail(items, translations: [items[4].key: "台词4"])
        XCTAssertEqual(tail.map(\.text), ["台詞2", "台詞3", "台詞4"])
        XCTAssertEqual(tail.map(\.translation), [nil, nil, "台词4"])
    }

    // MARK: Helpers

    private static func page(width: Int, height: Int, _ shade: (Int, Int) -> UInt8) -> MangaGrayImage {
        var pixels = [UInt8](repeating: 255, count: width * height)
        for y in 0 ..< height {
            for x in 0 ..< width {
                pixels[y * width + x] = shade(x, y)
            }
        }
        return MangaGrayImage(width: width, height: height, pixels: pixels)
    }

    /// A box a tenth of the page wide at (x, y), read as `text` (nil: nothing believable).
    static func scanBlock(
        _ text: String?,
        x: Double,
        y: Double,
        soundEffect: Bool = false,
        furniture: Bool = false,
        inverted: Bool = false,
        partial: Bool = false,
        language: MangaTextLanguage = .japanese
    ) -> ComicPageScanBlock {
        let bounds = CGRect(x: x, y: y, width: 0.1, height: 0.15)
        let pixels = MangaPixelRect(
            minX: Int(x * 1_000), minY: Int(y * 1_400), maxX: Int((x + 0.1) * 1_000) - 1, maxY: Int((y + 0.15) * 1_400) - 1
        )
        let block = text.map { text -> MangaReadBlock in
            var read = MangaReadBlock(
                text: text,
                source: .enclosed,
                isSoundEffect: soundEffect,
                bounds: bounds,
                textBounds: bounds.insetBy(dx: 0.01, dy: 0.01),
                isVertical: true,
                language: language
            )
            read.isPartial = partial
            return read
        }
        return ComicPageScanBlock(
            bounds: bounds, pixelBounds: pixels, block: block,
            isFurniture: furniture, isInverted: inverted, erase: nil
        )
    }
}

// MARK: - When 整页翻译 stops (the same rule as Android's ComicPageTranslationStopTracker)

final class ComicPageTranslationStopTrackerTests: XCTestCase {
    /// Two failures `failureCategory` tells apart, neither lasting.
    private let passing: any Error = ServiceError.temporarilyUnavailable
    private let unnumbered: any Error = MangaPageTranslationError.formatMismatch

    func testALastingFailureStopsAtOnce() {
        var tracker = ComicPageTranslationStopTracker()
        XCTAssertTrue(MangaPageTranslationPolicy.stopsContinuousTranslation(ServiceError.planUsageLimitReached))
        XCTAssertTrue(tracker.failed(page: 3, error: ServiceError.planUsageLimitReached))
    }

    func testTheSameFailureOnTwoPagesInARowStops() {
        var tracker = ComicPageTranslationStopTracker()
        XCTAssertFalse(MangaPageTranslationPolicy.stopsContinuousTranslation(passing))
        XCTAssertFalse(tracker.failed(page: 3, error: passing), "one page failing only fails that page")
        XCTAssertTrue(tracker.failed(page: 4, error: passing), "the next page failing the same way stops")
    }

    func testTheSamePageFailingAgainIsNotTwoPages() {
        var tracker = ComicPageTranslationStopTracker()
        XCTAssertFalse(tracker.failed(page: 3, error: passing))
        XCTAssertFalse(tracker.failed(page: 3, error: passing), "重试 on the same page")
    }

    func testAPageTranslatedInBetweenClearsTheRecord() {
        var tracker = ComicPageTranslationStopTracker()
        XCTAssertFalse(tracker.failed(page: 3, error: passing))
        tracker.succeeded()
        XCTAssertFalse(tracker.failed(page: 5, error: passing))
    }

    func testFailuresOfDifferentKindsDoNotStop() {
        XCTAssertNotEqual(
            MangaPageTranslationPolicy.failureCategory(passing),
            MangaPageTranslationPolicy.failureCategory(unnumbered),
            "the two failures must be of different kinds for this check"
        )
        var tracker = ComicPageTranslationStopTracker()
        XCTAssertFalse(tracker.failed(page: 3, error: passing))
        XCTAssertFalse(tracker.failed(page: 4, error: unnumbered))
        tracker.reset()
        XCTAssertFalse(tracker.failed(page: 5, error: unnumbered), "turning 整页翻译 on again starts over")
    }
}

// MARK: - The outline of a comic selection (2.5.0; Android draws the same)

final class ComicSelectionShapeTests: XCTestCase {
    private let size = CGSize(width: 1_000, height: 1_400)

    /// A rectangle given in points of a view `size` big, in unit coordinates.
    private func unit(_ x: CGFloat, _ y: CGFloat, _ width: CGFloat, _ height: CGFloat) -> CGRect {
        CGRect(x: x / size.width, y: y / size.height, width: width / size.width, height: height / size.height)
    }

    private func subpathCount(_ path: CGPath) -> Int {
        var count = 0
        path.applyWithBlock { element in
            if element.pointee.type == .moveToPoint { count += 1 }
        }
        return count
    }

    /// Two vertical columns of a balloon and an inked reading beside the
    /// first: one outline round both columns that takes the reading in,
    /// stepped where the second column is shorter.
    func testTwoColumnsWithFuriganaMakeOneOutlineRoundTheReading() throws {
        let first = unit(500, 400, 40, 280) // the right-hand column, read first
        let second = unit(440, 400, 40, 200) // shorter, to its left
        let ruby = unit(544, 420, 12, 36) // beside the first column's top
        let shape = ComicSelectionShape(lines: [first, second], furigana: [ruby], isVertical: true)
        let path = try XCTUnwrap(shape.path(in: size))

        XCTAssertEqual(subpathCount(path), 1, "one outline for the whole block")
        XCTAssertTrue(path.contains(CGPoint(x: 520, y: 640)), "the first column")
        XCTAssertTrue(path.contains(CGPoint(x: 460, y: 500)), "the second column")
        XCTAssertTrue(path.contains(CGPoint(x: 490, y: 500)), "the gap between the columns is bridged")
        XCTAssertTrue(path.contains(CGPoint(x: 550, y: 438)), "the furigana is inside")
        XCTAssertFalse(path.contains(CGPoint(x: 552, y: 640)), "beside the column below its furigana stays out")
        XCTAssertFalse(path.contains(CGPoint(x: 460, y: 650)), "below the shorter column stays out")
        XCTAssertFalse(path.contains(CGPoint(x: 490, y: 650)), "the gap is bridged only where both columns are")
    }

    /// A sound effect has no lines to follow: a rounded box round its glyphs.
    func testASoundEffectIsARoundedBoxRoundItsLettering() throws {
        let glyphs = unit(200, 280, 100, 70)
        let block = MangaReadBlock(
            text: "ドン",
            source: .enclosed,
            isSoundEffect: true,
            bounds: unit(180, 260, 140, 110),
            textBounds: glyphs,
            isVertical: false,
            language: .japanese,
            lines: [MangaReadLine(bounds: glyphs)]
        )
        let shape = ComicSelectionShape(block: block)
        XCTAssertEqual(shape.box, glyphs)
        let path = try XCTUnwrap(shape.path(in: size))
        XCTAssertEqual(subpathCount(path), 1)

        // side = min(100, 70) = 70; padding = clamp(0.08 x side, 2, 6) = 5.6;
        // radius = min(clamp-at-least(0.12 x side, 3), 10, half the padded short side) = 8.4.
        let padded = CGRect(x: 200, y: 280, width: 100, height: 70).insetBy(dx: -5.6, dy: -5.6)
        let bounds = path.boundingBoxOfPath
        XCTAssertEqual(bounds.minX, padded.minX, accuracy: 0.01)
        XCTAssertEqual(bounds.minY, padded.minY, accuracy: 0.01)
        XCTAssertEqual(bounds.maxX, padded.maxX, accuracy: 0.01)
        XCTAssertEqual(bounds.maxY, padded.maxY, accuracy: 0.01)
        XCTAssertFalse(path.contains(CGPoint(x: padded.minX + 1, y: padded.minY + 1)), "the corners are rounded")
        XCTAssertTrue(path.contains(CGPoint(x: padded.midX, y: padded.minY + 1)), "the edge between the corners is straight")
        XCTAssertTrue(path.contains(CGPoint(x: padded.midX, y: padded.midY)))
    }
}

// MARK: - Translating a page never touches the book (AGENTS.md: books are immutable input)

/// Reads every box of the drawn page as the UI test's comic does.
private struct ScriptedMangaRecognizer: MangaTextRecognizer {
    let readsVerticalText = true

    func transcript(of image: CGImage, language: MangaTextLanguage) async -> String? {
        "テストです"
    }
}

final class ComicPageTranslationBookImmutabilityTests: XCTestCase {
    /// A one-page PDF comic like the UI test's: two balloons with columns of
    /// hollow squares for glyphs.
    private func drawComic(at url: URL) throws {
        var box = CGRect(x: 0, y: 0, width: 1_000, height: 1_400)
        guard let consumer = CGDataConsumer(url: url as CFURL),
              let context = CGContext(consumer: consumer, mediaBox: &box, nil)
        else { throw CocoaError(.fileWriteUnknown) }
        context.beginPDFPage(nil)
        context.translateBy(x: 0, y: box.height)
        context.scaleBy(x: 1, y: -1)
        context.setFillColor(CGColor(gray: 1, alpha: 1))
        context.fill(box)
        context.setStrokeColor(CGColor(gray: 0, alpha: 1))
        context.setLineWidth(5)
        context.strokeEllipse(in: CGRect(x: 280, y: 370, width: 440, height: 660))
        context.strokeEllipse(in: CGRect(x: 610, y: 60, width: 300, height: 380))
        for row in 0 ..< 5 {
            context.stroke(CGRect(x: 522.5, y: 562.5 + CGFloat(row) * 56, width: 39, height: 39))
            context.stroke(CGRect(x: 454.5, y: 562.5 + CGFloat(row) * 56, width: 39, height: 39))
        }
        for row in 0 ..< 4 {
            context.stroke(CGRect(x: 740.5, y: 142.5 + CGFloat(row) * 56, width: 39, height: 39))
        }
        context.endPDFPage()
        context.closePDF()
    }

    /// The whole of 整页翻译 on a comic page, the Mock answering: the page
    /// is read, its text sent, the answer kept and drawn over the picture.
    /// The book file keeps its bytes and its modification date, nothing is
    /// written beside it, and what is kept goes to Application Support.
    func testTranslatingAComicPageLeavesTheBookFileAsItWas() async throws {
        let fileManager = FileManager.default
        let directory = fileManager.temporaryDirectory
            .appendingPathComponent("ComicPageTranslationBook-\(UUID().uuidString)", isDirectory: true)
        try fileManager.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? fileManager.removeItem(at: directory) }
        let book = directory.appendingPathComponent("comic.pdf", isDirectory: false)
        try drawComic(at: book)
        let stamp = Date(timeIntervalSince1970: 1_700_000_000)
        try fileManager.setAttributes([.modificationDate: stamp], ofItemAtPath: book.path)
        let bytes = try Data(contentsOf: book)

        // Read the page as the reader does.
        let source = ComicPDFPageSource(url: book, pageCount: 1)
        let picture = await source.image(at: 0)
        let image = try XCTUnwrap(picture)
        let reader = MangaPageTextReader(bookLanguage: "ja", recognizer: ScriptedMangaRecognizer())
        await reader.prepare(page: 0, image: image)
        let scanned = await reader.scanForPageTranslation(page: 0)
        let scan = try XCTUnwrap(scanned, "the drawn page is read")
        let record = ComicPageScanRecord.make(page: 0, scan: scan)
        let items = ComicPageTranslationPolicy.items(
            record.blocks, rightToLeft: true, isNotText: { _ in false }, correction: { _, _ in nil }
        )
        XCTAssertFalse(items.isEmpty, "the balloons are found")

        // Send it to the Mock and keep the answer, as the reader does.
        let batch = try XCTUnwrap(ComicPageTranslationPolicy.sendable(items, fixedSource: nil, target: .simplifiedChinese))
        let input = MangaPageTranslationInput(
            blocks: batch.items.map {
                MangaPageTextBlock(number: $0.number, text: $0.text, isVertical: $0.isVertical, isCaption: $0.isCaption)
            },
            sourceLanguage: batch.source,
            targetLanguage: .simplifiedChinese
        )
        let result = try await MockTranslationService().translatePage(input, onPartial: nil)
        var texts: [String: String] = [:]
        for item in batch.items {
            if let text = result.translations[item.number] { texts[item.key] = text }
        }
        XCTAssertEqual(texts.count, batch.items.count)
        let bookID = UUID()
        let store = ComicPageTranslationStore.shared
        defer { store.removeBook(bookID) }
        let key = ComicPageTranslationKey(
            pageFingerprint: record.fingerprint, targetLanguage: .simplifiedChinese, providerVersion: "mock-1.0"
        )
        XCTAssertTrue(store.save(texts, source: result.providerIdentifier, for: key, bookID: bookID))

        // Tiles are drawn on their own pictures; the page picture is only read.
        var tiles = 0
        for item in batch.items {
            guard let text = texts[item.key], let erase = record.blocks[item.scanIndex].erase,
                  let erased = ComicPageTileRenderer.erase(erase, page: image)
            else { continue }
            if ComicPageTileRenderer.tile(erased, text: text, number: item.number, language: .simplifiedChinese) != nil {
                tiles += 1
            }
        }
        XCTAssertGreaterThan(tiles, 0, "the translation is drawn over the page")

        // The book is as it was, and nothing was written beside it.
        XCTAssertEqual(try Data(contentsOf: book), bytes, "the book's bytes are unchanged")
        let attributes = try fileManager.attributesOfItem(atPath: book.path)
        XCTAssertEqual(attributes[.modificationDate] as? Date, stamp, "the book's modification date is unchanged")
        XCTAssertEqual(try fileManager.contentsOfDirectory(atPath: directory.path), ["comic.pdf"])

        // What is kept is in Application Support, under the book's ID.
        let support = try fileManager.url(
            for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: false
        )
        let kept = support
            .appendingPathComponent("Jerreader", isDirectory: true)
            .appendingPathComponent(ComicPageTranslationStore.directoryName, isDirectory: true)
            .appendingPathComponent(bookID.uuidString.lowercased(), isDirectory: true)
        let files = try fileManager.contentsOfDirectory(atPath: kept.path)
        XCTAssertFalse(files.isEmpty)
        XCTAssertTrue(files.allSatisfy { $0.hasSuffix(".json") })
        XCTAssertEqual(store.translations(for: key, bookID: bookID).count, texts.count)
    }
}

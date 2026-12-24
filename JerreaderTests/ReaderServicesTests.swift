import AVFoundation
import CoreGraphics
import PDFKit
@preconcurrency import ReadiumShared
import SwiftData
@preconcurrency import WebKit
import XCTest
@testable import Jerreader

@MainActor
final class ReaderServicesTests: XCTestCase {
    func testReaderWindowResizesAndAvoidsLocalKeyboard() throws {
        let layer = CGRect(x: 72, y: 40, width: 834, height: 900)
        let local = try XCTUnwrap(ReaderTranslationOverlayPlacement.localSelectionFrame(
            CGRect(x: 124, y: 345, width: 100, height: 24), relativeTo: layer
        ))
        XCTAssertEqual(local, CGRect(x: 52, y: 305, width: 100, height: 24))
        let focus = ReaderWindowPlacement.Rect(x: local.minX, y: local.minY, width: local.width, height: local.height)
        let id = UUID()
        for kind in [ReaderWindowPlacement.Kind.word, .translation] {
            var input = ReaderWindowPlacement.Input(
                screenWidth: layer.width, screenHeight: layer.height,
                safe: .init(x: 0, y: 64, width: layer.width, height: 760),
                focus: focus, selection: focus, kind: kind, contentHeight: 500, headerHeight: 44, lineHeight: 23
            )
            let state = ReaderWindowLayoutState()
            let first = ReaderWindowLock(request: id, input: input)
            state.prepare(key: first)
            state.lock(ReaderWindowPlacement.place(input))
            input.contentHeight = 680
            state.prepare(key: ReaderWindowLock(request: id, input: input))
            XCTAssertNotNil(state.lockedSide, "Streaming must not change sides")
            for keyboard in [
                CGRect(x: 0, y: 540, width: 834, height: 360),
                CGRect(x: 210, y: 200, width: 320, height: 470),
                CGRect(x: -80, y: 100, width: 380, height: 300)
            ] {
                let adjusted = ReaderWindowSpace.avoiding(keyboard, in: input)
                XCTAssertNotEqual(ReaderWindowLock(request: id, input: adjusted), first)
                let result = ReaderWindowPlacement.place(adjusted).frame
                let rect = CGRect(x: result.x, y: result.y, width: result.width, height: result.height)
                XCTAssertFalse(rect.intersects(keyboard))
                XCTAssertFalse(rect.intersects(local))
                XCTAssertTrue(CGRect(origin: .zero, size: layer.size).contains(rect))
            }
            XCTAssertEqual(ReaderWindowSpace.avoiding(nil, in: input).safe, input.safe)
            XCTAssertEqual(ReaderWindowSpace.avoiding(layer.offsetBy(dx: 1000, dy: 0), in: input).safe, input.safe)
            input.screenWidth = 340
            input.safe.width = 340
            state.prepare(key: ReaderWindowLock(request: id, input: input))
            XCTAssertNil(state.lockedSide)
            let narrow = ReaderWindowPlacement.place(input)
            XCTAssertLessThanOrEqual(narrow.frame.maxX, 340)
            state.lock(narrow)
            input.focus.y += 100
            state.prepare(key: ReaderWindowLock(request: id, input: input))
            XCTAssertNil(state.lockedAnchor)
        }
    }

    func testBookSearchRetainsPartialRowsAndRetriesWithoutDuplicatingThem() async throws {
        let controller = SearchingReaderController()
        let search = ReaderSearchModel()
        func settle() async throws {
            for _ in 0..<200 where search.isSearching {
                try await Task.sleep(for: .milliseconds(10))
            }
            XCTAssertFalse(search.isSearching)
        }

        controller.batchSizeForTest = 95
        controller.failAfterBatch = true
        search.search("雨", in: controller)
        try await settle()
        XCTAssertEqual(search.phase, .more)
        XCTAssertEqual(search.results.count, 80)
        search.loadMore(in: controller)
        try await settle()
        XCTAssertEqual(search.phase, .failed)
        XCTAssertNotNil(search.errorMessage)
        XCTAssertEqual(search.results.count, 95)
        let first = search.results.first?.id
        controller.failAfterBatch = false
        controller.batchSizeForTest = 182
        search.loadMore(in: controller)
        try await settle()
        XCTAssertEqual(search.phase, .more)
        XCTAssertEqual(search.results.count, 175)
        XCTAssertEqual(search.results.first?.id, first)
        XCTAssertNil(search.errorMessage)
        search.cancel()
        XCTAssertEqual(search.results.count, 175)
        search.loadMore(in: controller)
        try await settle()
        XCTAssertEqual(search.phase, .results)
        XCTAssertEqual(search.results.count, 182)
        XCTAssertEqual(controller.queries.count, 3)

        search.search("空", in: controller)
        try await settle()
        XCTAssertEqual(search.phase, .more)
        search.search("", in: controller)
        XCTAssertEqual(search.phase, .idle)
        XCTAssertTrue(search.results.isEmpty)
        XCTAssertTrue(search.lastQuery.isEmpty)
    }

    /// 2.0.1: closing the navigation panel before a book search answered
    /// left “无结果” behind on reopening. `EPUBReaderViewModel` reruns the
    /// search when `wasInterrupted` is set (`resumeInterruptedSearch`).
    func testBookSearchCutShortByClosingThePanelIsMarkedAndRunsAgain() async throws {
        let controller = SearchingReaderController()
        let search = ReaderSearchModel()

        // A search that finished is not rerun.
        controller.answersAtOnce = true
        search.search("ナミヤ", in: controller)
        for _ in 0 ..< 200 where search.isSearching {
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertEqual(search.results.count, 1)
        search.cancel()
        XCTAssertFalse(search.wasInterrupted, "closing after the results came must not rerun")

        // One still running when the panel closes is.
        controller.answersAtOnce = false
        search.search("雑貨店", in: controller)
        XCTAssertTrue(search.isSearching)
        for _ in 0 ..< 200 where controller.queries.count < 2 {
            try await Task.sleep(for: .milliseconds(10))
        }
        search.cancel()
        XCTAssertTrue(search.wasInterrupted)
        XCTAssertFalse(search.isSearching)
        for _ in 0 ..< 200 where controller.cancellations == 0 {
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertEqual(controller.cancellations, 1)
        XCTAssertEqual(search.results.count, 0)
        XCTAssertEqual(search.lastQuery, "雑貨店", "the panel shows the cut-short query again")

        // Reopening: what `resumeInterruptedSearch` does.
        controller.answersAtOnce = true
        if search.wasInterrupted {
            search.search(search.lastQuery, in: controller)
        }
        XCTAssertFalse(search.wasInterrupted)
        for _ in 0 ..< 200 where search.isSearching {
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertEqual(controller.queries, ["ナミヤ", "雑貨店", "雑貨店"])
        XCTAssertEqual(search.results.count, 1)
        XCTAssertNil(search.errorMessage)
    }

    func testNativeSelectionGestureGateBlocksTrailingTapWithoutBlockingLaterTap() {
        var gate = EPUBSelectionGestureGate()

        gate.noteNativeSelection(at: 100)

        XCTAssertTrue(gate.shouldSuppressTap(at: 100.9))
        XCTAssertTrue(gate.shouldSuppressTap(at: 101.5))
        XCTAssertFalse(gate.shouldSuppressTap(at: 101.501))
        XCTAssertNil(gate.suppressTapUntilUptime)
    }

    func testRepeatedNativeSelectionCallbacksExtendGestureGate() {
        var gate = EPUBSelectionGestureGate()

        gate.noteNativeSelection(at: 200)
        gate.noteNativeSelection(at: 201)

        XCTAssertTrue(gate.shouldSuppressTap(at: 202.4))
        XCTAssertFalse(gate.shouldSuppressTap(at: 202.501))
    }

    func testLongPressSelectionDoesNotRecognizeAlongsidePagePan() {
        XCTAssertFalse(
            EPUBLongPressPageTurnPolicy.allowsSimultaneousRecognition(
                otherGestureIsPagePan: true
            )
        )
        XCTAssertTrue(
            EPUBLongPressPageTurnPolicy.allowsSimultaneousRecognition(
                otherGestureIsPagePan: false
            )
        )
    }

    func testFollowReadingRangeNormalizesAndClipsToSelectedText() throws {
        let highlight = try XCTUnwrap(
            ReaderSpeechHighlight(
                utf16Range: NSRange(location: 5, length: 4),
                totalLength: 10
            )
        )

        XCTAssertEqual(highlight.lowerBound, 0.5, accuracy: 0.0001)
        XCTAssertEqual(highlight.upperBound, 0.9, accuracy: 0.0001)
        XCTAssertNil(
            ReaderSpeechHighlight(
                utf16Range: NSRange(location: 0, length: 0),
                totalLength: 10
            )
        )
    }

    func testFollowReadingRateIsMonotonicAndClamped() {
        let slow = SystemSpeechService.utteranceRate(multiplier: 0.1)
        let normal = SystemSpeechService.utteranceRate(multiplier: 1)
        let fast = SystemSpeechService.utteranceRate(multiplier: 9)

        XCTAssertGreaterThan(normal, slow)
        XCTAssertGreaterThan(fast, normal)
        XCTAssertGreaterThanOrEqual(slow, AVSpeechUtteranceMinimumSpeechRate)
        XCTAssertLessThanOrEqual(fast, AVSpeechUtteranceMaximumSpeechRate)
    }

    func testFollowReadingGeometryUsesSameSelectionOverlayAcrossFormats() throws {
        let highlight = try XCTUnwrap(
            ReaderSpeechHighlight(
                utf16Range: NSRange(location: 2, length: 6),
                totalLength: 10
            )
        )
        let rectangles = ReaderSpeechHighlightGeometry.rectangles(
            in: [
                CGRect(x: 10, y: 20, width: 100, height: 18),
                CGRect(x: 10, y: 44, width: 100, height: 18),
            ],
            highlight: highlight
        )

        XCTAssertEqual(rectangles.count, 2)
        XCTAssertEqual(rectangles[0].minX, 50, accuracy: 0.01)
        XCTAssertEqual(rectangles[0].maxX, 110, accuracy: 0.01)
        XCTAssertEqual(rectangles[1].minX, 10, accuracy: 0.01)
        XCTAssertEqual(rectangles[1].maxX, 70, accuracy: 0.01)
    }

    func testSelectionViewportConversionCompensatesNegativeVerticalContentOffset() {
        let destination = UIView(frame: CGRect(x: 0, y: 0, width: 402, height: 874))
        let webView = WKWebView(frame: destination.bounds)
        destination.addSubview(webView)
        webView.scrollView.contentInset.top = 62
        webView.scrollView.contentOffset = CGPoint(x: 14_683, y: -62)

        let converted = EPUBSelectionBridge.convertViewportRect(
            CGRect(x: 240, y: 152.9, width: 17, height: 16),
            from: webView,
            to: destination
        )

        XCTAssertEqual(converted.minX, 240, accuracy: 0.01)
        XCTAssertEqual(converted.minY, 214.9, accuracy: 0.01)
        XCTAssertEqual(converted.width, 17, accuracy: 0.01)
        XCTAssertEqual(converted.height, 16, accuracy: 0.01)

        let domPoint = EPUBSelectionBridge.domViewportPoint(
            CGPoint(x: converted.midX, y: converted.midY),
            in: webView
        )
        XCTAssertEqual(domPoint.x, 248.5, accuracy: 0.01)
        XCTAssertEqual(domPoint.y, 160.9, accuracy: 0.01)
    }

    func testTranslationTextNormalizationTrimsAndCollapsesWhitespace() {
        XCTAssertEqual(
            TranslationCacheStore.normalizedText("  The\r\n evening\tlight   faded. \n"),
            "The evening light faded."
        )
        XCTAssertEqual(TranslationCacheStore.normalizedText("\n\t  \r"), "")
    }

    func testTranslationOutputRejectsUnicodeWhichRendersAsABlankCard() {
        XCTAssertNil(
            TranslationOutputPolicy.displayText(
                " \n\u{200B}\u{200E}\u{2060}\u{FEFF}\t"
            )
        )
        XCTAssertEqual(
            TranslationOutputPolicy.displayText("\n  可以看见的译文。 \n"),
            "可以看见的译文。"
        )
        XCTAssertNil(
            ContextExplanationOutputPolicy.validated(
                ContextExplanationResult(
                    explanation: "\u{200B}\u{2060}",
                    providerIdentifier: "test",
                    providerVersion: "v1"
                )
            )
        )
    }

    func testInvisibleLegacyCacheRowIsEvictedInsteadOfDisplayed() throws {
        let container = try makeCacheContainer()
        let sourceText = "Do not show an empty cache result."
        let key = TranslationCacheStore.cacheKey(
            text: sourceText,
            sourceLanguage: .english,
            targetLanguage: .simplifiedChinese
        )
        container.mainContext.insert(
            TranslationCacheRecord(
                cacheKey: key,
                sourceText: sourceText,
                translatedText: "\u{200B}\u{2060}",
                sourceLanguage: .english,
                targetLanguage: .simplifiedChinese,
                providerIdentifier: TranslationCacheStore.appleProviderIdentifier,
                providerVersion: TranslationCacheStore.appleProviderVersion
            )
        )
        try container.mainContext.save()

        let store = TranslationCacheStore(modelContext: container.mainContext)
        XCTAssertNil(
            store.result(
                for: sourceText,
                sourceLanguage: .english,
                targetLanguage: .simplifiedChinese
            )
        )
        XCTAssertTrue(
            try container.mainContext.fetch(
                FetchDescriptor<TranslationCacheRecord>()
            ).isEmpty
        )
    }

    func testTranslationCacheRoundTripMarksResultAsCached() throws {
        let container = try makeCacheContainer()
        let store = TranslationCacheStore(modelContext: container.mainContext)
        let original = makeResult(
            sourceText: "The evening light faded behind the hills.",
            translatedText: "暮色渐渐隐没在群山之后。"
        )

        XCTAssertTrue(store.store(original))
        let cached = store.result(
            for: "  The evening\r\nlight faded behind the hills.\r\n",
            sourceLanguage: .english,
            targetLanguage: .simplifiedChinese
        )

        XCTAssertEqual(cached?.translatedText, original.translatedText)
        XCTAssertEqual(cached?.sourceText, original.sourceText)
        XCTAssertEqual(cached?.isFromCache, true)

        let records = try container.mainContext.fetch(
            FetchDescriptor<TranslationCacheRecord>()
        )
        XCTAssertEqual(records.count, 1)
        XCTAssertEqual(records.first?.accessCount, 2)
    }

    func testCacheKeyCanonicalizesUnicodeAndWhitespaceButKeepsLanguagePair() {
        let composed = TranslationCacheStore.cacheKey(
            text: " café\nau lait ",
            sourceLanguage: .english,
            targetLanguage: .simplifiedChinese
        )
        let decomposed = TranslationCacheStore.cacheKey(
            text: "cafe\u{301}   au\tlait",
            sourceLanguage: .english,
            targetLanguage: .simplifiedChinese
        )
        let japanese = TranslationCacheStore.cacheKey(
            text: "café au lait",
            sourceLanguage: .japanese,
            targetLanguage: .simplifiedChinese
        )

        XCTAssertEqual(composed, decomposed)
        XCTAssertNotEqual(composed, japanese)
    }

    func testTranslationCacheSeparatesTheSameSentenceByParagraphContext() throws {
        let container = try makeCacheContainer()
        let store = TranslationCacheStore(modelContext: container.mainContext)
        let result = makeResult(sourceText: "It was light.")

        XCTAssertTrue(store.store(result, contextText: "She lifted the box. It was light."))
        XCTAssertNotNil(
            store.result(
                for: result.sourceText,
                contextText: "She lifted the box. It was light.",
                sourceLanguage: .english,
                targetLanguage: .simplifiedChinese
            )
        )
        XCTAssertNil(
            store.result(
                for: result.sourceText,
                contextText: "The lamp came on. It was light.",
                sourceLanguage: .english,
                targetLanguage: .simplifiedChinese
            )
        )
    }

    func testReaderLanguageDetectorPrioritizesSelectedTextThenUsesMetadataFallback() {
        XCTAssertEqual(
            ReaderLanguageDetector.detect(text: "ambiguous", bookLanguage: "ja-JP"),
            .english
        )
        XCTAssertEqual(
            ReaderLanguageDetector.detect(text: "静かな夜でした。", bookLanguage: nil),
            .japanese
        )
        XCTAssertEqual(
            ReaderLanguageDetector.detect(text: "It was a quiet night.", bookLanguage: nil),
            .english
        )
        XCTAssertEqual(
            ReaderLanguageDetector.detect(text: "这是一个安静的夜晚。", bookLanguage: "zh-Hans"),
            .simplifiedChinese
        )
        XCTAssertNil(ReaderLanguageDetector.detect(text: "12345。", bookLanguage: nil))
    }

    func testLexicalLookupLanguageResolverSupportsAutomaticAndManualChoices() {
        XCTAssertEqual(
            LexicalLookupLanguageResolver.resolve(
                choice: .automatic,
                word: "食べました",
                sentenceContext: nil
            ),
            .japanese
        )
        XCTAssertEqual(
            LexicalLookupLanguageResolver.resolve(
                choice: .automatic,
                word: "went",
                sentenceContext: nil
            ),
            .english
        )
        XCTAssertEqual(
            LexicalLookupLanguageResolver.resolve(
                choice: .automatic,
                word: "勉強",
                sentenceContext: "昨日は家で勉強しました。"
            ),
            .japanese
        )
        XCTAssertEqual(
            LexicalLookupLanguageResolver.resolve(
                choice: .automatic,
                word: "勉強",
                sentenceContext: nil
            ),
            .japanese
        )
        XCTAssertEqual(
            LexicalLookupLanguageResolver.resolve(
                choice: .english,
                word: "食べる",
                sentenceContext: nil
            ),
            .english
        )
    }

    func testTranslationOverlayPlacementAvoidsSelectionAndViewportEdges() {
        let below = ReaderTranslationOverlayPlacement.centerY(
            selectionFrame: CGRect(x: 20, y: 80, width: 120, height: 24),
            viewportHeight: 800,
            cardHeight: 140,
            topInset: 60,
            bottomInset: 40
        )
        let above = ReaderTranslationOverlayPlacement.centerY(
            selectionFrame: CGRect(x: 20, y: 680, width: 120, height: 24),
            viewportHeight: 800,
            cardHeight: 140,
            topInset: 60,
            bottomInset: 40
        )
        let fallback = ReaderTranslationOverlayPlacement.centerY(
            selectionFrame: nil,
            viewportHeight: 800,
            cardHeight: 140,
            topInset: 60,
            bottomInset: 40
        )

        XCTAssertGreaterThan(below, 104)
        XCTAssertLessThan(above, 680)
        XCTAssertEqual(fallback, 130)
        XCTAssertLessThanOrEqual(above, 690)
    }

    func testOnlyShortTranslationAccentGetsACompactHeightCap() {
        XCTAssertEqual(ReaderTranslationAccentMetric.maximumHeight(for: "好。"), 22)
        XCTAssertNil(
            ReaderTranslationAccentMetric.maximumHeight(
                for: String(repeating: "译", count: 60)
            )
        )
    }

    func testTranslationContentAlwaysKeepsVisibleHeightAndCapsOverflow() {
        XCTAssertEqual(
            ReaderTranslationContentMetric.height(measured: 0, maximum: 180),
            54
        )
        XCTAssertEqual(
            ReaderTranslationContentMetric.height(measured: 92, maximum: 180),
            92
        )
        XCTAssertEqual(
            ReaderTranslationContentMetric.height(measured: 320, maximum: 180),
            180
        )
        // A paragraph may opt into a larger maximum, but a four-line result
        // must still hug its actual content instead of producing blank space.
        XCTAssertEqual(
            ReaderTranslationContentMetric.height(measured: 92, maximum: 260),
            92
        )
    }

    /// 2.2.0: while the progress slider of a comic is dragged, the page it
    /// names is the one Readium's seek lands on (page i sits at i / N, the
    /// last page not past the drop wins), and a one-page comic is read
    /// through rather than stuck at 0%.
    func testComicProgressLabelNamesThePageTheSeekLandsOn() {
        // Ten pages: 17% is the second page, not the third.
        XCTAssertEqual(ComicPageProgress.landingIndex(progression: 0.17, pageCount: 10), 1)
        XCTAssertEqual(ComicPageProgress.landingIndex(progression: 0, pageCount: 10), 0)
        XCTAssertEqual(ComicPageProgress.landingIndex(progression: 0.2, pageCount: 10), 2)
        XCTAssertEqual(ComicPageProgress.landingIndex(progression: 0.3, pageCount: 10), 3)
        XCTAssertEqual(ComicPageProgress.landingIndex(progression: 0.99, pageCount: 10), 9)
        XCTAssertEqual(ComicPageProgress.landingIndex(progression: 1, pageCount: 10), 9)
        XCTAssertEqual(ComicPageProgress.landingIndex(progression: 0.6, pageCount: 1), 0)
        // Letting go of the thumb where a page put it stays on that page.
        for count in [2, 3, 7, 10, 23, 240] {
            for index in 0 ..< count {
                let progression = ComicPageProgress.totalProgression(index: index, pageCount: count)
                XCTAssertEqual(
                    ComicPageProgress.landingIndex(progression: progression, pageCount: count),
                    index,
                    "page \(index + 1) of \(count)"
                )
            }
        }
        XCTAssertEqual(ComicPageProgress.totalProgression(index: 0, pageCount: 1), 1)
        XCTAssertEqual(ComicPageProgress.totalProgression(index: 0, pageCount: 10), 0)
        XCTAssertEqual(ComicPageProgress.totalProgression(index: 9, pageCount: 10), 1)
    }

    /// 2.2.0: a comic without a language tag used to be read as Japanese
    /// throughout, so an English balloon lost every space (“IDON'TKNOW”).
    /// The reading is now tidied and judged in the language it points to;
    /// a book tagged Japanese is read as before.
    func testUntaggedComicKeepsTheSpacesOfAnEnglishBalloon() async throws {
        // The caption box of shared/parity/manga_text.json: a frame with four
        // glyph boxes and a furigana dot, tapped inside the frame.
        var page = MangaGrayImage(width: 400, height: 400, fill: 255)
        func fill(_ x: Int, _ y: Int, _ width: Int, _ height: Int, thickness: Int? = nil) {
            for row in y ..< y + height {
                for column in x ..< x + width {
                    if let thickness,
                       column >= x + thickness, column < x + width - thickness,
                       row >= y + thickness, row < y + height - thickness
                    {
                        continue
                    }
                    page.pixels[row * 400 + column] = 0
                }
            }
        }
        fill(40, 40, 160, 50, thickness: 3)
        for x in [60, 76, 92, 108] {
            fill(x, 59, 12, 12, thickness: 2)
        }
        fill(64, 52, 3, 3)
        let image = try XCTUnwrap(MangaPageTextReader.cgImage(from: page))
        let tap = CGPoint(x: 150.0 / 400, y: 52.0 / 400)
        let recognizer = FixedMangaRecognizer(answer: "I DON'T\nKNOW")

        let untagged = MangaPageTextReader(bookLanguage: nil, recognizer: recognizer)
        await untagged.prepare(page: 0, image: image)
        guard case let .found(english) = await untagged.read(page: 0, at: tap) else {
            return XCTFail("the balloon was not read")
        }
        XCTAssertEqual(english.text, "I DON'T KNOW")
        XCTAssertEqual(english.language, .english)
        XCTAssertFalse(english.isSoundEffect)

        let japanese = MangaPageTextReader(bookLanguage: "ja", recognizer: recognizer)
        await japanese.prepare(page: 0, image: image)
        guard case let .found(tagged) = await japanese.read(page: 0, at: tap) else {
            return XCTFail("the balloon was not read")
        }
        XCTAssertEqual(tagged.text, "IDON'TKNOW")
        XCTAssertEqual(tagged.language, .japanese)
    }

    func testComicVisionResponsesSkipsReasoningItems() throws {
        let json = """
        {
          "output": [
            {"type": "reasoning", "content": [{"type": "reasoning_text", "text": "thinking..."}]},
            {"type": "message", "content": [{"type": "output_text", "text": "{\\"source\\":\\"はあ\\",\\"translation\\":\\"唉\\",\\"note\\":\\"\\"}"}]}
          ]
        }
        """
        let data = try XCTUnwrap(json.data(using: .utf8))
        let text = ComicVisionAIService.answerText(from: data, style: .responses)
        let answer = text.flatMap(ComicVisionAIService.parse)
        XCTAssertEqual(answer?.source, "はあ")
        XCTAssertEqual(answer?.translation, "唉")
    }

    func testComicBookStateStoreBacksUpCorruptFileInsteadOfSilentlyOverwriting() throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("comic-state-corrupt-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let bookID = UUID()
        let stateDir = root.appendingPathComponent("ComicState", isDirectory: true)
        try FileManager.default.createDirectory(at: stateDir, withIntermediateDirectories: true)
        let fileURL = stateDir.appendingPathComponent("\(bookID.uuidString.lowercased()).json")
        try Data("{corrupt-json".utf8).write(to: fileURL)

        let store = ComicBookStateStore(rootDirectoryURL: root)
        let recovered = store.state(for: bookID)
        XCTAssertFalse(recovered.hasLearnedChanges)
        let backupURL = fileURL.appendingPathExtension("corrupt")
        XCTAssertTrue(FileManager.default.fileExists(atPath: backupURL.path))
    }

    func testLongParagraphTranslationPrefersExpandedMaximumViewport() {
        XCTAssertTrue(
            ReaderTranslationViewportPolicy.prefersExpandedMaximumHeight(
                sourceCharacterCount: 210,
                translatedCharacterCount: 120,
                isParagraph: true
            )
        )
        XCTAssertTrue(
            ReaderTranslationViewportPolicy.prefersExpandedMaximumHeight(
                sourceCharacterCount: 90,
                translatedCharacterCount: 42,
                isParagraph: true
            )
        )
        XCTAssertFalse(
            ReaderTranslationViewportPolicy.prefersExpandedMaximumHeight(
                sourceCharacterCount: 42,
                translatedCharacterCount: 24,
                isParagraph: false
            )
        )
    }

    func testStandaloneTranslatorResolvesAutomaticChineseEnglishAndJapanese() throws {
        let english = try StandaloneTranslationRequestPolicy.makeRequest(
            text: "The night was quiet.",
            sourceChoice: .automatic,
            targetLanguage: .simplifiedChinese,
            mode: .sentence
        )
        let japanese = try StandaloneTranslationRequestPolicy.makeRequest(
            text: "夜は静かだった。",
            sourceChoice: .automatic,
            targetLanguage: .english,
            mode: .sentence
        )
        let chinese = try StandaloneTranslationRequestPolicy.makeRequest(
            text: "夜晚很安静。",
            sourceChoice: .automatic,
            targetLanguage: .japanese,
            mode: .sentence
        )

        XCTAssertEqual(english.sourceLanguage, .english)
        XCTAssertEqual(japanese.sourceLanguage, .japanese)
        XCTAssertEqual(chinese.sourceLanguage, .simplifiedChinese)
    }

    func testStandaloneTranslatorRejectsSameDirectionAndAppliesModeLimits() {
        XCTAssertThrowsError(
            try StandaloneTranslationRequestPolicy.makeRequest(
                text: "hello",
                sourceChoice: .english,
                targetLanguage: .english,
                mode: .word
            )
        ) { error in
            XCTAssertEqual(
                error as? StandaloneTranslationValidationError,
                .sameLanguage
            )
        }

        XCTAssertThrowsError(
            try StandaloneTranslationRequestPolicy.makeRequest(
                text: String(repeating: "a", count: 81),
                sourceChoice: .english,
                targetLanguage: .japanese,
                mode: .word
            )
        ) { error in
            XCTAssertEqual(
                error as? StandaloneTranslationValidationError,
                .textTooLong(maximum: 80)
            )
        }

        XCTAssertNoThrow(
            try StandaloneTranslationRequestPolicy.makeRequest(
                text: String(repeating: "a", count: 81),
                sourceChoice: .english,
                targetLanguage: .japanese,
                mode: .sentence
            )
        )
    }

    func testStandaloneWordModeUsesConciseAIPrompt() {
        let prompt = StandaloneTranslationMode.word.translationPrompt(
            fallback: "sentence fallback"
        )

        XCTAssertTrue(prompt.contains("只输出译词"))
        XCTAssertFalse(prompt.contains("sentence fallback"))
        XCTAssertEqual(
            StandaloneTranslationMode.sentence.translationPrompt(
                fallback: "custom sentence prompt"
            ),
            "custom sentence prompt"
        )
    }

    func testStandaloneWordModeOnlyAddsDictionaryDetailsForJapaneseAndEnglish() {
        let japaneseWord = StandaloneTranslationRequest(
            id: UUID(),
            text: "食べました",
            sourceLanguage: .japanese,
            targetLanguage: .simplifiedChinese,
            mode: .word
        )
        let englishWord = StandaloneTranslationRequest(
            id: UUID(),
            text: "went",
            sourceLanguage: .english,
            targetLanguage: .simplifiedChinese,
            mode: .word
        )
        let chineseWord = StandaloneTranslationRequest(
            id: UUID(),
            text: "阅读",
            sourceLanguage: .simplifiedChinese,
            targetLanguage: .japanese,
            mode: .word
        )
        let japaneseSentence = StandaloneTranslationRequest(
            id: UUID(),
            text: "私は学生です。",
            sourceLanguage: .japanese,
            targetLanguage: .simplifiedChinese,
            mode: .sentence
        )

        XCTAssertTrue(StandaloneLexicalLookupPolicy.supports(japaneseWord))
        XCTAssertTrue(StandaloneLexicalLookupPolicy.supports(englishWord))
        XCTAssertFalse(StandaloneLexicalLookupPolicy.supports(chineseWord))
        XCTAssertFalse(StandaloneLexicalLookupPolicy.supports(japaneseSentence))
    }

    func testJapaneseFuriganaPreservesTextAndAnnotatesKanjiRuns() {
        let source = "私は学生です。食べました。"
        let segments = JapaneseFuriganaFormatter.segments(for: source)

        XCTAssertEqual(segments.map(\.text).joined(), source)
        XCTAssertTrue(
            segments.contains {
                $0.text == "私" && $0.reading?.isEmpty == false
            }
        )
        XCTAssertTrue(
            segments.contains {
                $0.text == "学生" && $0.reading?.isEmpty == false
            }
        )
        XCTAssertTrue(
            segments.contains {
                $0.text == "食" && $0.reading?.isEmpty == false
            }
        )
        XCTAssertFalse(
            segments.contains {
                $0.text.contains("です") && $0.reading != nil
            }
        )
    }

    func testProductionTimingAllowsLanguageDownloadAndLongerGrammarAnalysis() {
        XCTAssertGreaterThan(
            ReaderTranslationTiming.standard.appleRequestTimeout,
            .seconds(30)
        )
        XCTAssertGreaterThan(
            ReaderTranslationTiming.standard.contextExplanationRequestTimeout,
            ReaderTranslationTiming.standard.backendRequestTimeout
        )
    }

    func testReaderVocabularyCandidateAcceptsWordsButRejectsSentences() {
        XCTAssertEqual(
            ReaderVocabularyCandidate.term(from: "reader's", language: .english),
            "reader's"
        )
        XCTAssertEqual(
            ReaderVocabularyCandidate.term(from: "食べました", language: .japanese),
            "食べました"
        )
        XCTAssertEqual(
            ReaderVocabularyCandidate.term(from: "结构", language: .simplifiedChinese),
            "结构"
        )
        XCTAssertNil(
            ReaderVocabularyCandidate.term(
                from: "This is a sentence.",
                language: .english
            )
        )
        XCTAssertNil(
            ReaderVocabularyCandidate.term(
                from: "これは文です。",
                language: .japanese
            )
        )
        XCTAssertNil(
            ReaderVocabularyCandidate.term(
                from: "日本の医療を背負っていくのは君達です",
                language: .japanese
            )
        )
    }

    func testTranslationOverlayPlacementTracksSelectionAndClampsHorizontally() {
        let cardSize = CGSize(width: 220, height: 120)
        let upperSelection = CGRect(x: 4, y: 90, width: 70, height: 28)
        let lowerSelection = CGRect(x: 300, y: 590, width: 80, height: 28)

        let upperPosition = ReaderTranslationOverlayPlacement.position(
            selectionFrame: upperSelection,
            viewportSize: CGSize(width: 390, height: 780),
            cardSize: cardSize,
            topInset: 60,
            bottomInset: 36
        )
        let lowerPosition = ReaderTranslationOverlayPlacement.position(
            selectionFrame: lowerSelection,
            viewportSize: CGSize(width: 390, height: 780),
            cardSize: cardSize,
            topInset: 60,
            bottomInset: 36
        )

        XCTAssertGreaterThan(upperPosition.y, upperSelection.maxY)
        XCTAssertLessThan(lowerPosition.y, lowerSelection.minY)
        XCTAssertEqual(upperPosition.x, 124)
        XCTAssertEqual(lowerPosition.x, 266)
        XCTAssertNotEqual(upperPosition, lowerPosition)
    }

    func testManuallyMovedTranslationOverlayRemainsInsideViewport() {
        let viewport = CGSize(width: 390, height: 780)
        let card = CGSize(width: 362, height: 160)
        let upperLeft = ReaderTranslationOverlayPlacement.clampedPosition(
            CGPoint(x: -500, y: -500),
            viewportSize: viewport,
            cardSize: card,
            topInset: 54,
            bottomInset: 34
        )
        let lowerRight = ReaderTranslationOverlayPlacement.clampedPosition(
            CGPoint(x: 900, y: 1_200),
            viewportSize: viewport,
            cardSize: card,
            topInset: 54,
            bottomInset: 34
        )

        XCTAssertEqual(upperLeft, CGPoint(x: 195, y: 134))
        XCTAssertEqual(lowerRight, CGPoint(x: 195, y: 666))
    }

    func testTranslationOverlayConvertsWindowCoordinatesIntoItsSafeAreaSpace() {
        let local = ReaderTranslationOverlayPlacement.localSelectionFrame(
            CGRect(x: 42, y: 318, width: 126, height: 36),
            relativeTo: CGRect(x: 0, y: 59, width: 390, height: 687)
        )

        XCTAssertEqual(local, CGRect(x: 42, y: 259, width: 126, height: 36))
        XCTAssertNil(
            ReaderTranslationOverlayPlacement.localSelectionFrame(
                nil,
                relativeTo: CGRect(x: 0, y: 59, width: 390, height: 687)
            )
        )
    }

    func testTranslationOverlayKeepsAStableSideAsItsContentHeightChanges() {
        let selection = CGRect(x: 120, y: 330, width: 130, height: 30)
        let compact = ReaderTranslationOverlayPlacement.layout(
            selectionFrame: selection,
            viewportSize: CGSize(width: 390, height: 780),
            cardSize: CGSize(width: 280, height: 72),
            topInset: 60,
            bottomInset: 36
        )
        let expanded = ReaderTranslationOverlayPlacement.layout(
            selectionFrame: selection,
            viewportSize: CGSize(width: 390, height: 780),
            cardSize: CGSize(width: 350, height: 180),
            topInset: 60,
            bottomInset: 36
        )

        XCTAssertEqual(compact.edge, expanded.edge)
        XCTAssertEqual(compact.maximumCardHeight, expanded.maximumCardHeight)
        XCTAssertEqual(compact.availableHeight, expanded.availableHeight)
    }

    func testTranslationOverlayUsesTheFreeRegionAwayFromTopAndBottomSelections() {
        let viewport = CGSize(width: 390, height: 780)
        let card = CGSize(width: 300, height: 76)
        let topSelection = CGRect(x: 105, y: 82, width: 180, height: 28)
        let bottomSelection = CGRect(x: 105, y: 676, width: 180, height: 28)
        let topLayout = ReaderTranslationOverlayPlacement.layout(
            selectionFrame: topSelection,
            viewportSize: viewport,
            cardSize: card,
            topInset: 60,
            bottomInset: 36
        )
        let bottomLayout = ReaderTranslationOverlayPlacement.layout(
            selectionFrame: bottomSelection,
            viewportSize: viewport,
            cardSize: card,
            topInset: 60,
            bottomInset: 36
        )

        XCTAssertEqual(topLayout.edge, .below)
        XCTAssertGreaterThanOrEqual(
            topLayout.position.y - card.height / 2,
            topSelection.maxY + 18
        )
        XCTAssertEqual(bottomLayout.edge, .above)
        XCTAssertLessThanOrEqual(
            bottomLayout.position.y + card.height / 2,
            bottomSelection.minY - 18
        )
    }

    func testVerticalTranslationOverlayUsesSideSpaceAndStaysAboveBottomInset() {
        let viewport = CGSize(width: 430, height: 800)
        let card = CGSize(width: 300, height: 246)
        let verticalSelection = CGRect(x: 370, y: 350, width: 24, height: 390)
        let layout = ReaderTranslationOverlayPlacement.layout(
            selectionFrame: verticalSelection,
            viewportSize: viewport,
            cardSize: card,
            topInset: 58,
            bottomInset: 40,
            horizontalInset: 16,
            gap: 24,
            minimumCardHeight: 108,
            preferredMaximumCardHeight: 246,
            prefersHorizontalAvoidance: true
        )
        let cardFrame = CGRect(
            x: layout.position.x - card.width / 2,
            y: layout.position.y - card.height / 2,
            width: card.width,
            height: card.height
        )

        XCTAssertEqual(layout.edge, .left)
        XCTAssertLessThanOrEqual(cardFrame.maxX, verticalSelection.minX - 24)
        XCTAssertGreaterThanOrEqual(cardFrame.minY, 58)
        XCTAssertLessThanOrEqual(cardFrame.maxY, viewport.height - 40)
    }

    func testVerticalTranslationOverlayShrinksIntoRealIPhoneSideSpace() {
        let viewport = CGSize(width: 390, height: 844)
        let preferredCard = CGSize(width: 248, height: 280)
        let verticalSelection = CGRect(x: 252, y: 150, width: 26, height: 540)
        let layout = ReaderTranslationOverlayPlacement.layout(
            selectionFrame: verticalSelection,
            viewportSize: viewport,
            cardSize: preferredCard,
            topInset: 58,
            bottomInset: 42,
            horizontalInset: 12,
            gap: 16,
            minimumCardHeight: 108,
            preferredMaximumCardHeight: 280,
            prefersHorizontalAvoidance: true,
            minimumHorizontalCardWidth: 188
        )
        let cardFrame = CGRect(
            x: layout.position.x - layout.cardWidth / 2,
            y: layout.position.y - preferredCard.height / 2,
            width: layout.cardWidth,
            height: preferredCard.height
        )

        XCTAssertEqual(layout.edge, .left)
        XCTAssertEqual(layout.cardWidth, 224)
        XCTAssertEqual(layout.maximumCardHeight, 280)
        XCTAssertLessThanOrEqual(cardFrame.maxX, verticalSelection.minX - 16)
        XCTAssertGreaterThanOrEqual(cardFrame.minY, 58)
        XCTAssertLessThanOrEqual(cardFrame.maxY, viewport.height - 42)
        XCTAssertFalse(cardFrame.intersects(verticalSelection))
    }

    func testVerticalSideAvoidanceDoesNotDependOnlyOnCachedMetadata() {
        let tallJapaneseSelection = CGRect(x: 260, y: 140, width: 28, height: 410)

        XCTAssertTrue(
            ReaderTranslationLayoutPolicy.usesVerticalSideAvoidance(
                isReflowable: true,
                preservesPublicationOrientation: true,
                publicationIsVertical: false,
                isJapaneseBook: false,
                selectionFrame: tallJapaneseSelection
            )
        )
        XCTAssertFalse(
            ReaderTranslationLayoutPolicy.usesVerticalSideAvoidance(
                isReflowable: true,
                preservesPublicationOrientation: true,
                publicationIsVertical: false,
                isJapaneseBook: true,
                selectionFrame: CGRect(x: 30, y: 160, width: 330, height: 180)
            )
        )
        XCTAssertEqual(
            ReaderTranslationLayoutPolicy.selectionGap(
                isParagraph: true,
                usesVerticalSideAvoidance: true
            ),
            12
        )
    }

    func testVerticalParagraphFloatingWindowUsesTappedColumnWhenWholeSelectionIsWide() {
        let viewport = CGSize(width: 390, height: 844)
        let wholeParagraph = CGRect(x: 42, y: 120, width: 306, height: 610)
        let tappedColumn = CGRect(x: 252, y: 260, width: 24, height: 280)
        let layout = ReaderTranslationOverlayPlacement.layout(
            selectionFrame: wholeParagraph,
            horizontalAvoidanceFrame: tappedColumn,
            viewportSize: viewport,
            cardSize: CGSize(width: 220, height: 300),
            topInset: 58,
            bottomInset: 42,
            horizontalInset: 12,
            gap: 12,
            minimumCardHeight: 108,
            preferredMaximumCardHeight: 300,
            prefersHorizontalAvoidance: true,
            minimumHorizontalCardWidth: 144
        )
        let floatingWindow = CGRect(
            x: layout.position.x - layout.cardWidth / 2,
            y: layout.position.y - layout.maximumCardHeight / 2,
            width: layout.cardWidth,
            height: layout.maximumCardHeight
        )

        XCTAssertEqual(layout.edge, .left)
        XCTAssertEqual(layout.cardWidth, 220)
        XCTAssertLessThanOrEqual(floatingWindow.maxX, tappedColumn.minX - 12)
        XCTAssertFalse(floatingWindow.intersects(tappedColumn))
        XCTAssertGreaterThanOrEqual(floatingWindow.minY, 58)
        XCTAssertLessThanOrEqual(floatingWindow.maxY, viewport.height - 42)
    }

    func testParagraphTranslationKeepsExpandedGapFromOriginalText() {
        let paragraph = CGRect(x: 36, y: 170, width: 318, height: 280)
        let card = CGSize(width: 334, height: 126)
        let layout = ReaderTranslationOverlayPlacement.layout(
            selectionFrame: paragraph,
            viewportSize: CGSize(width: 390, height: 844),
            cardSize: card,
            topInset: 58,
            bottomInset: 42,
            gap: 26,
            minimumCardHeight: 108,
            preferredMaximumCardHeight: 246
        )
        let cardFrame = CGRect(
            x: layout.position.x - card.width / 2,
            y: layout.position.y - card.height / 2,
            width: card.width,
            height: card.height
        )

        XCTAssertGreaterThanOrEqual(cardFrame.minY, paragraph.maxY + 26)
        XCTAssertFalse(cardFrame.intersects(paragraph.insetBy(dx: -26, dy: -26)))
    }

    func testLongParagraphCardKeepsComfortableHeightWithoutCoveringOriginal() {
        let viewport = CGSize(width: 390, height: 844)
        let card = CGSize(width: 358, height: 280)
        let paragraph = CGRect(x: 32, y: 430, width: 326, height: 220)
        let layout = ReaderTranslationOverlayPlacement.layout(
            selectionFrame: paragraph,
            viewportSize: viewport,
            cardSize: card,
            topInset: 58,
            bottomInset: 42,
            horizontalInset: 16,
            gap: 26,
            minimumCardHeight: 108,
            preferredMaximumCardHeight: 280,
            prefersHorizontalAvoidance: true,
            minimumHorizontalCardWidth: 220
        )
        let resolvedHeight = min(card.height, layout.maximumCardHeight)
        let cardFrame = CGRect(
            x: layout.position.x - layout.cardWidth / 2,
            y: layout.position.y - resolvedHeight / 2,
            width: layout.cardWidth,
            height: resolvedHeight
        )

        XCTAssertEqual(layout.edge, .above)
        XCTAssertEqual(layout.maximumCardHeight, 280)
        XCTAssertEqual(resolvedHeight, 280)
        XCTAssertLessThanOrEqual(cardFrame.maxY, paragraph.minY - 26)
        XCTAssertFalse(cardFrame.intersects(paragraph))
    }

    func testTopTranslationModeNeverCoversATopSelection() {
        let viewport = CGSize(width: 390, height: 780)
        let card = CGSize(width: 320, height: 126)
        let selection = CGRect(x: 70, y: 78, width: 250, height: 52)
        let layout = ReaderTranslationOverlayPlacement.layout(
            selectionFrame: selection,
            viewportSize: viewport,
            cardSize: card,
            topInset: 59,
            bottomInset: 34,
            gap: 18,
            minimumCardHeight: 108,
            preferredMaximumCardHeight: 220,
            prefersTop: true
        )
        let cardFrame = CGRect(
            x: layout.position.x - card.width / 2,
            y: layout.position.y - card.height / 2,
            width: card.width,
            height: card.height
        )

        XCTAssertFalse(cardFrame.intersects(selection.insetBy(dx: -18, dy: -18)))
        XCTAssertEqual(layout.edge, .below)
    }

    func testTranslationOverlayAvoidsTheWholeParagraphSelection() {
        let viewport = CGSize(width: 390, height: 780)
        let card = CGSize(width: 334, height: 126)
        let paragraph = CGRect(x: 34, y: 178, width: 322, height: 326)
        let layout = ReaderTranslationOverlayPlacement.layout(
            selectionFrame: paragraph,
            viewportSize: viewport,
            cardSize: card,
            topInset: 58,
            bottomInset: 42,
            gap: 18,
            minimumCardHeight: 108,
            preferredMaximumCardHeight: 220
        )
        let cardFrame = CGRect(
            x: layout.position.x - card.width / 2,
            y: layout.position.y - card.height / 2,
            width: card.width,
            height: card.height
        )

        XCTAssertEqual(layout.edge, .below)
        XCTAssertFalse(
            cardFrame.intersects(paragraph.insetBy(dx: -18, dy: -18))
        )
    }

    func testSearchPreviewKeepsTheMatchAndFullLocator() throws {
        let before = String(repeating: "一段很长的前文", count: 20) + "紧邻"
        let locator = Locator(
            href: try XCTUnwrap(AnyURL(string: "chapter.xhtml")), mediaType: .xhtml,
            text: .init(after: "后文", before: before, highlight: "電話")
        )
        let hit = ReaderSearchResult(locator: locator)
        XCTAssertTrue(hit.text.before?.hasSuffix("紧邻") == true)
        XCTAssertEqual(hit.text.before?.count, 15)
        XCTAssertEqual(hit.text.highlight, "電話")
        XCTAssertEqual(hit.locator.text.before, before)
    }

    func testPassageAnchorUsesContextAcrossRuby() async throws {
        let web = WKWebView(frame: CGRect(x: 0, y: 0, width: 390, height: 600))
        web.loadHTMLString("""
        <!doctype html><html lang="ja"><meta name="viewport" content="width=device-width">
        <style>html{writing-mode:vertical-rl}p{margin:0;width:460px}</style>
        <body><p>昨日電話開始</p><p>今日<ruby>電<rt>でん</rt></ruby>話終了</p></body></html>
        """, baseURL: nil)
        for _ in 0 ..< 200 {
            if try await web.evaluateJavaScript("!!document.querySelector('ruby') && document.readyState === 'complete'") as? Bool == true { break }
            try await Task.sleep(for: .milliseconds(10))
        }
        let before = try await web.evaluateJavaScript("document.body.innerHTML") as? String
        func offset(_ prefix: String, _ suffix: String) async throws -> Double {
            let script = """
            (function(quote, prefix, suffix, fraction, expectedVertical, rtl) {
            \(EPUBReaderViewController.passageOffsetScript)
            })('電話', '\(prefix)', '\(suffix)', 0, true, true)
            """
            let result = try await web.evaluateJavaScript(script)
            return try XCTUnwrap(result as? NSNumber).doubleValue
        }
        let first = try await offset("昨日", "開始")
        let second = try await offset("今日", "終了")
        XCTAssertLessThan(first, 390)
        XCTAssertGreaterThan(second, 390)
        let after = try await web.evaluateJavaScript("document.body.innerHTML") as? String
        XCTAssertEqual(before, after)
    }

    func testVerticalRestorationAllowsOneTruncatedCSSPoint() {
        func page(_ distance: CGFloat) -> CGFloat {
            ReaderTapInteractionPolicy.restoredPageIndex(distance: distance, width: 402)
        }
        XCTAssertEqual(page(floor(0.26885635728617074 * 26914)), 18)
        XCTAssertEqual(page(7235), 18)
        XCTAssertEqual(page(7236), 18)
        XCTAssertEqual(page(7234), 17)
        XCTAssertEqual(page(0), 0)
        XCTAssertEqual(page(7236 + 201), 18)
    }

    func testVerticalTypographyKeepsSourceGlyphAtUnchangedViewportWidth() {
        // Measured in a 402 pt viewport. Changing the font alone can move
        // the source glyph across a page boundary without a size transition.
        func offset(_ glyph: CGFloat, content: CGFloat) -> CGFloat {
            ReaderTapInteractionPolicy.rotatedOffset(
                glyph: glyph, from: 18874, oldWidth: 402, oldContent: 26914,
                width: 402, content: content, rtl: true
            )
        }
        XCTAssertEqual(offset(7922.5, content: 28120), 20080)
        XCTAssertEqual(offset(8232, content: 28924), 20482)
        XCTAssertEqual(offset(5064, content: 18472), 13246)
    }

    func testVerticalRotationUsesGlyphThenFallsBackToChapterProgress() {
        func target(_ glyph: CGFloat?, rtl: Bool = true) -> CGFloat {
            ReaderTapInteractionPolicy.rotatedOffset(
                glyph: glyph, from: rtl ? 18874 : 7638, oldWidth: 402, oldContent: 26914,
                width: 750, content: 69710, rtl: rtl
            )
        }
        XCTAssertEqual(target(nil), 49460)
        XCTAssertEqual(target(.nan), 49460)
        XCTAssertEqual(target(20345), 48710)
        XCTAssertEqual(target(20345, rtl: false), 20250)
        XCTAssertEqual(target(69709), 0)
        XCTAssertEqual(target(0), 68960)
    }

    func testQuickTranslationTapPolicySuppressesOnlyTapModePageTurns() {
        func holds(_ x: CGFloat, _ proposed: CGFloat, rtl: Bool = true) -> Bool {
            ReaderTapInteractionPolicy.preservesVerticalTap(
                from: x, to: proposed, width: 440, maximum: 2070, rtl: rtl
            )
        }
        XCTAssertTrue(holds(1630, 1760)) // UIKit's left-origin snap used to slip one page.
        XCTAssertTrue(holds(1630, 1650))
        // The native selection shifts by 20 pt before page alignment.
        XCTAssertTrue(ReaderTapInteractionPolicy.preservesVerticalTap(
            from: 18874, to: 18894, width: 402, maximum: 26512, rtl: true
        ))
        XCTAssertFalse(ReaderTapInteractionPolicy.preservesVerticalTap(
            from: 18874, to: 19276, width: 402, maximum: 26512, rtl: true
        ))
        XCTAssertTrue(holds(2070, 2200))
        XCTAssertFalse(holds(1630, 1190)) // an explicit page turn
        XCTAssertFalse(holds(1440, 1540)) // a locator between pages
        XCTAssertFalse(holds(1320, 1450, rtl: false))
        XCTAssertTrue(
            ReaderTapInteractionPolicy.suppressesPageTurn(
                quickSentenceTranslationEnabled: true,
                disablesTapPageTurnsDuringQuickTranslation: true
            )
        )
        XCTAssertFalse(
            ReaderTapInteractionPolicy.suppressesPageTurn(
                quickSentenceTranslationEnabled: false,
                disablesTapPageTurnsDuringQuickTranslation: true
            )
        )
        XCTAssertFalse(
            ReaderTapInteractionPolicy.suppressesPageTurn(
                quickSentenceTranslationEnabled: true,
                disablesTapPageTurnsDuringQuickTranslation: false
            )
        )
    }

    func testReaderLoadWatchdogLeavesLoadingAndAllowsAnotherAttempt() async throws {
        let opener = HangingReaderPublicationOpener()
        let (model, _, _) = try makeReaderModel(
            publicationService: opener,
            loadTiming: ReaderLoadTiming(openTimeout: .milliseconds(35))
        )

        let firstAttempt = Task { await model.load() }
        while opener.callCount == 0 {
            await Task.yield()
        }
        try await Task.sleep(for: .milliseconds(100))

        guard case let .failed(message) = model.loadState else {
            firstAttempt.cancel()
            model.close()
            return XCTFail("The loading watchdog should replace the spinner with a failure state")
        }
        XCTAssertEqual(message, ReaderError.openTimedOut.localizedDescription)
        let cancellationDeadline = ContinuousClock().now.advanced(by: .seconds(1))
        while opener.cancellationCount < 1,
              ContinuousClock().now < cancellationDeadline
        {
            await Task.yield()
        }
        XCTAssertEqual(opener.cancellationCount, 1)

        let secondAttempt = Task { await model.load() }
        while opener.callCount < 2 {
            await Task.yield()
        }
        XCTAssertEqual(opener.callCount, 2)
        guard case .loading = model.loadState else {
            firstAttempt.cancel()
            secondAttempt.cancel()
            model.close()
            return XCTFail("A timed-out reader should allow an immediate retry")
        }

        firstAttempt.cancel()
        secondAttempt.cancel()
        model.close()
        await firstAttempt.value
        await secondAttempt.value
    }

    func testTransientFirstOpenCancellationRetriesWithoutShowingGenericFailure() async throws {
        let opener = FirstCancellationReaderPublicationOpener()
        let (model, _, _) = try makeReaderModel(publicationService: opener)

        await model.load()
        let deadline = ContinuousClock().now.advanced(by: .seconds(1))
        while opener.callCount < 2, ContinuousClock().now < deadline {
            await Task.yield()
        }
        while case .loading = model.loadState, ContinuousClock().now < deadline {
            await Task.yield()
        }

        XCTAssertEqual(opener.callCount, 2)
        guard case let .failed(message) = model.loadState else {
            model.close()
            return XCTFail("The independent retry should finish with the fixture's real error")
        }
        XCTAssertEqual(message, ReaderError.invalidEPUB.localizedDescription)
        XCTAssertNotEqual(message, "操作没有完成，请稍后重试。")
        model.close()
    }

    func testClosedReaderModelCanStartAFreshAttemptWhenSwiftUIReusesIt() async throws {
        let opener = CountingFailingReaderPublicationOpener()
        let (model, _, _) = try makeReaderModel(publicationService: opener)

        await model.load()
        guard case .failed = model.loadState else {
            model.close()
            return XCTFail("The fixture should finish its first failed attempt")
        }
        model.close()

        await model.load()
        XCTAssertEqual(opener.callCount, 2)
        guard case .failed = model.loadState else {
            model.close()
            return XCTFail("A reused model must not remain in its old loading state")
        }
        model.close()
    }

    func testSmartSelectionCompletesPartialWord() {
        XCTAssertEqual(
            ReaderSmartSelection.resolvedText(
                highlight: "ead",
                before: "Please r",
                after: " this book. Then rest."
            ),
            "read"
        )
    }

    func testSmartSelectionCompletesMultiwordSelectionToSentence() {
        XCTAssertEqual(
            ReaderSmartSelection.resolvedText(
                highlight: "light faded",
                before: "Intro. The evening ",
                after: " behind the hills. Another sentence."
            ),
            "The evening light faded behind the hills."
        )
    }

    func testSmartSelectionDoesNotTreatEnglishTitleAsSentenceBoundary() {
        XCTAssertEqual(
            ReaderSmartSelection.resolvedText(
                highlight: "looked up",
                before: "Earlier context. Dr. Smith ",
                after: ". The room was quiet."
            ),
            "Dr. Smith looked up."
        )
    }

    func testSmartSelectionDoesNotSplitEnglishInitialismOrDecimal() {
        XCTAssertEqual(
            ReaderSmartSelection.resolvedText(
                highlight: "was still growing",
                before: "Earlier context. The U.S. market ",
                after: " at 3.14 percent. Investors waited."
            ),
            "The U.S. market was still growing at 3.14 percent."
        )
    }

    func testSmartSelectionKeepsEnglishPersonalInitialsInTheSentence() {
        XCTAssertEqual(
            ReaderSmartSelection.resolvedText(
                highlight: "Rowling yesterday",
                before: "Earlier context. She met J. K. ",
                after: ". They spoke for an hour."
            ),
            "She met J. K. Rowling yesterday."
        )
    }

    func testSmartSelectionIgnoresSelectionEdgeWhitespaceWhenCompletingSentence() {
        XCTAssertEqual(
            ReaderSmartSelection.resolvedText(
                highlight: " light faded \n",
                before: "Intro. The evening",
                after: "behind the hills. Another sentence."
            ),
            "The evening light faded behind the hills."
        )
    }

    func testSmartSelectionDoesNotGrowIntoNeighbouringSpokenLines() {
        // Readium's context joins paragraphs with a line break; three spoken
        // lines used to come back as one "sentence".
        XCTAssertEqual(
            ReaderSmartSelection.resolvedText(
                highlight: "どういうこと",
                before: "「待てよ」\n「",
                after: "だ」\n敦也がいった。"
            ),
            "「どういうことだ」"
        )
    }

    func testSmartSelectionKeepsExactRangeWhenTheSentenceIsParagraphSized() {
        let before = String(repeating: "長い説明が続き、", count: 18)
        let after = String(repeating: "さらに話が続き、", count: 18) + "終わった。"
        XCTAssertEqual(
            ReaderSmartSelection.resolvedText(
                highlight: "その結果",
                before: before,
                after: after
            ),
            "その結果"
        )
    }

    func testRubyAnnotationHeuristicRecognizesKanaButNotBaseText() {
        XCTAssertTrue(ReaderJapaneseSelection.isLikelyRubyAnnotation("ふりがな"))
        XCTAssertTrue(ReaderJapaneseSelection.isLikelyRubyAnnotation("トウ キョウ"))
        XCTAssertTrue(ReaderJapaneseSelection.isLikelyRubyAnnotation("ｶﾞｸｾｲ"))
        XCTAssertTrue(ReaderJapaneseSelection.isLikelyRubyAnnotation("とうきょう・だいがく"))
        XCTAssertTrue(ReaderJapaneseSelection.isLikelyRubyAnnotation("とうきょう。"))

        XCTAssertFalse(ReaderJapaneseSelection.isLikelyRubyAnnotation("漢字"))
        XCTAssertFalse(ReaderJapaneseSelection.isLikelyRubyAnnotation("東京とうきょう"))
        XCTAssertFalse(ReaderJapaneseSelection.isLikelyRubyAnnotation("ruby"))
        XCTAssertFalse(ReaderJapaneseSelection.isLikelyRubyAnnotation(""))
    }

    func testSelectionPolicyLetsPhysicalTouchesReachRubyBaseWithoutRewritingRanges() {
        let japanese = EPUBReaderViewController.selectionPolicyScript(
            detachRubyAnnotations: true
        )
        let other = EPUBReaderViewController.selectionPolicyScript(
            detachRubyAnnotations: false
        )
        // The long-press word guard is the one part that listens for
        // selections and puts a long press's word right
        // (testLongPressWordGuardSelectsTheWordUnderTheFinger). It only
        // watches: touches still reach the ruby base untouched.
        let guardScript = EPUBReaderViewController.longPressWordGuardScript
        XCTAssertFalse(guardScript.contains("touchstart"))
        XCTAssertFalse(guardScript.contains("preventDefault"))
        XCTAssertFalse(guardScript.contains("stopPropagation"))
        XCTAssertTrue(guardScript.contains("passive: true"))

        for script in [japanese, other] {
            XCTAssertTrue(script.contains("-webkit-user-select:none"))
            XCTAssertTrue(script.contains("pointer-events:none"))
            XCTAssertTrue(script.contains("data-jerreader-rt"))
            XCTAssertTrue(script.contains("content: attr(data-jerreader-rt)"))
            XCTAssertTrue(script.contains("__jerreaderReaderSelectionBridgeVersion = 3"))
            XCTAssertEqual(script.components(separatedBy: guardScript).count, 2, "the guard is installed once")
            // Outside the guard the policy rewrites no range.
            let policy = script.replacingOccurrences(of: guardScript, with: "")
            XCTAssertFalse(policy.contains("touchstart"))
            XCTAssertFalse(policy.contains("selectionchange"))
            XCTAssertFalse(policy.contains("selection.addRange"))
            XCTAssertFalse(policy.contains("setTimeout"))
        }
        XCTAssertTrue(japanese.contains("const bookPrefersDetachment = true"))
        XCTAssertTrue(other.contains("const bookPrefersDetachment = false"))
    }

    func testSelectionPolicyLeavesNonJapaneseRubyDOMUntouched() async throws {
        let webView = WKWebView(frame: CGRect(x: 0, y: 0, width: 390, height: 400))
        webView.loadHTMLString(
            """
            <!doctype html><html lang="zh"><head>
            <meta name="viewport" content="width=device-width">
            </head><body>
            <p style="font-size:28px;margin:40px">
              我去<ruby>北京<rt id="pinyin">Beijing</rt></ruby>上学。
            </p>
            </body></html>
            """,
            baseURL: nil
        )
        for _ in 0 ..< 100 {
            if try await webView.evaluateJavaScript(
                "document.getElementById('pinyin') !== null"
            ) as? Bool == true {
                break
            }
            try await Task.sleep(for: .milliseconds(10))
        }

        _ = try await webView.evaluateJavaScript(
            EPUBReaderViewController.selectionPolicyScript(
                detachRubyAnnotations: false
            )
        )
        try await Task.sleep(for: .milliseconds(60))

        let stateRaw = try await webView.evaluateJavaScript(
            """
            (() => {
              const rt = document.getElementById('pinyin');
              const style = getComputedStyle(rt);
              return {
                version: globalThis.__jerreaderReaderSelectionBridgeVersion,
                text: rt.textContent,
                hasTextNodes: rt.firstChild !== null,
                detached: rt.dataset.jerreaderRt !== undefined,
                userSelect: style.userSelect || style.webkitUserSelect
              };
            })()
            """
        )
        let state = try XCTUnwrap(stateRaw as? [String: Any])
        XCTAssertEqual((state["version"] as? NSNumber)?.intValue, 3)
        XCTAssertEqual(state["text"] as? String, "Beijing")
        XCTAssertEqual(state["hasTextNodes"] as? Bool, true)
        XCTAssertEqual(state["detached"] as? Bool, false)
        XCTAssertEqual(state["userSelect"] as? String, "none")
    }

    func testEPUBCrossPageContextReadsNeighbouringBaseTextAndExcludesRuby() async throws {
        let webView = WKWebView(
            frame: CGRect(x: 0, y: 0, width: 390, height: 600)
        )
        let host = UIViewController()
        host.view.frame = webView.bounds
        host.view.backgroundColor = .white
        host.view.addSubview(webView)
        let windowScene = try XCTUnwrap(
            UIApplication.shared.connectedScenes
                .compactMap { $0 as? UIWindowScene }
                .first
        )
        let window = UIWindow(windowScene: windowScene)
        window.frame = webView.bounds
        window.windowLevel = .alert + 1
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer {
            window.isHidden = true
            window.rootViewController = nil
        }

        webView.loadHTMLString(
            """
            <!doctype html><html lang="ja"><head>
            <meta name="viewport" content="width=device-width">
            </head><body>
              <p id="context-start">廊下には誰もいなかった。</p>
              <p>彼は<ruby>扉<rt>とびら</rt></ruby>に手をかけたが、声を聞いて立ち止まった。</p>
              <p>部屋は静かだった。</p>
            </body></html>
            """,
            baseURL: nil
        )
        var didLoad = false
        for _ in 0 ..< 300 {
            if try await webView.evaluateJavaScript(
                "document.readyState === 'complete' && document.getElementById('context-start') !== null"
            ) as? Bool == true {
                didLoad = true
                break
            }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertTrue(didLoad, "The WebKit document must finish loading before context extraction")
        guard didLoad else { return }
        window.layoutIfNeeded()
        host.view.layoutIfNeeded()
        webView.layoutIfNeeded()

        let rawContext = try await webView.evaluateJavaScript(
            EPUBReaderViewController.crossPageDocumentContextScript(
                sourceText: "手をかけたが、声を聞いて立ち止まった。"
            )
        )
        let context = try XCTUnwrap(rawContext as? String)

        XCTAssertTrue(context.contains("彼は扉に手をかけた"))
        XCTAssertTrue(context.contains("部屋は静かだった"))
        XCTAssertFalse(context.contains("とびら"))
        let expansion = try XCTUnwrap(
            ReaderCrossPageTranslationResolver.expansion(
                sourceText: "手をかけたが、声を聞いて立ち止まった。",
                contextText: context,
                language: .japanese
            )
        )
        XCTAssertEqual(
            expansion.text,
            "彼は扉に手をかけたが、声を聞いて立ち止まった。"
        )
    }

    func testQuickSentenceHitUsesTheTouchedSideOfAWrappedCaret() async throws {
        let webView = WKWebView(
            frame: CGRect(x: 0, y: 0, width: 390, height: 600)
        )
        let host = UIViewController()
        host.view.frame = webView.bounds
        host.view.backgroundColor = .white
        host.view.addSubview(webView)
        let windowScene = try XCTUnwrap(
            UIApplication.shared.connectedScenes
                .compactMap { $0 as? UIWindowScene }
                .first
        )
        let window = UIWindow(windowScene: windowScene)
        window.frame = webView.bounds
        window.windowLevel = .alert + 1
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer {
            window.isHidden = true
            window.rootViewController = nil
        }

        webView.loadHTMLString(
            """
            <!doctype html><html lang="ja"><head>
            <meta name="viewport" content="width=device-width">
            <style>
            p { font: 24px/1.5 sans-serif; line-break: anywhere; inline-size: 6em; }
            #vertical { writing-mode: vertical-rl; }
            </style></head><body>
            <p id="horizontal">春夏秋冬東西南北上下左右</p>
            <p id="vertical">春夏秋冬東西南北上下左右</p>
            </body></html>
            """,
            baseURL: nil
        )
        for _ in 0 ..< 300 {
            if try await webView.evaluateJavaScript(
                "document.readyState === 'complete' && !!document.getElementById('vertical')"
            ) as? Bool == true { break }
            try await Task.sleep(for: .milliseconds(10))
        }
        window.layoutIfNeeded()
        host.view.layoutIfNeeded()
        webView.layoutIfNeeded()
        _ = try await webView.callAsyncJavaScript(
            "await document.fonts.ready; await new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r))); return true",
            arguments: [:], in: nil, contentWorld: .page
        )
        for mode in ["horizontal", "vertical"] {
            // Use actual line breaks and hit the trailing and leading quarters
            // on opposite sides of the same insertion offset.
            let rawPoints = try await webView.evaluateJavaScript(
                """
                (() => {
                  const n = document.getElementById('\(mode)').firstChild;
                  const vertical = '\(mode)' === 'vertical';
                  const range = document.createRange();
                  const points = [];
                  let previous;
                  for (let i = 0; i < n.length; i++) {
                    range.setStart(n, i);
                    range.setEnd(n, i + 1);
                    const r = Array.from(range.getClientRects()).find(box => box.width > 0.5 && box.height > 0.5);
                    if (!r) throw new Error("Missing visible glyph at " + i);
                    if (previous && (vertical ? r.top < previous.top : r.left < previous.left)) {
                      for (const [box, offset, fraction] of [[previous, i-1, 0.8], [r, i, 0.2]]) {
                        const x = box.left + box.width * (vertical ? 0.5 : fraction);
                        const y = box.top + box.height * (vertical ? fraction : 0.5);
                        const caret = document.caretRangeFromPoint(x, y);
                        points.push({ x, y, offset, caret: caret?.startOffset ?? -1,
                          left: box.left, top: box.top, right: box.right, bottom: box.bottom });
                      }
                      break;
                    }
                    previous = r;
                  }
                  return points;
                })()
                """
            )
            let points = try XCTUnwrap(rawPoints as? [[String: NSNumber]])
            XCTAssertEqual(points.count, 2, mode)
            for sample in points {
                let point = CGPoint(
                    x: CGFloat(truncating: try XCTUnwrap(sample["x"])),
                    y: CGFloat(truncating: try XCTUnwrap(sample["y"]))
                )
                let raw = try await webView.evaluateJavaScript(
                    EPUBReaderViewController.quickSentenceHitScript(at: point)
                )
                let hit = try XCTUnwrap(raw as? [String: Any], "\(mode) at \(point)")
                let rect = try XCTUnwrap(hit["rect"] as? [String: NSNumber])
                print("WRAP \(mode) sample=\(sample) offset=\(String(describing: hit["offset"])) rect=\(rect)")
                XCTAssertEqual(hit["offset"] as? NSNumber, sample["offset"], "\(mode) at \(point)")
                XCTAssertEqual(try XCTUnwrap(rect["x"]).doubleValue, try XCTUnwrap(sample["left"]).doubleValue, accuracy: 0.5)
                XCTAssertEqual(try XCTUnwrap(rect["y"]).doubleValue, try XCTUnwrap(sample["top"]).doubleValue, accuracy: 0.5)
            }
        }
    }

    func testQuickSentenceHitReadsTextThatSitsOutsideEveryBlock() async throws {
        let webView = WKWebView(
            frame: CGRect(x: 0, y: 0, width: 390, height: 600)
        )
        let host = UIViewController()
        host.view.frame = webView.bounds
        host.view.backgroundColor = .white
        host.view.addSubview(webView)
        let windowScene = try XCTUnwrap(
            UIApplication.shared.connectedScenes
                .compactMap { $0 as? UIWindowScene }
                .first
        )
        let window = UIWindow(windowScene: windowScene)
        window.frame = webView.bounds
        window.windowLevel = .alert + 1
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer {
            window.isHidden = true
            window.rootViewController = nil
        }

        // Some EPUBs put text straight into body: a loose span, or bare text
        // with no element of its own. A tap on either still reads it.
        webView.loadHTMLString(
            """
            <!doctype html><html lang="en"><head>
            <meta name="viewport" content="width=device-width">
            </head><body style="margin:40px 24px;font-size:28px"><span id="loose">A loose line sits in the body.</span><br>Bare words follow it here.</body></html>
            """,
            baseURL: nil
        )
        for _ in 0 ..< 300 {
            if try await webView.evaluateJavaScript(
                "document.readyState === 'complete' && document.getElementById('loose') !== null"
            ) as? Bool == true {
                break
            }
            try await Task.sleep(for: .milliseconds(10))
        }
        window.layoutIfNeeded()
        host.view.layoutIfNeeded()
        webView.layoutIfNeeded()

        let cases: [(node: String, text: String, wholeParagraph: Bool)] = [
            ("document.getElementById('loose').firstChild", "A loose line sits in the body.", true),
            ("document.body.lastChild", "Bare words follow it here.", false)
        ]
        for testCase in cases {
            let rawPoint = try await webView.evaluateJavaScript(
                """
                (() => {
                  const node = \(testCase.node);
                  const range = document.createRange();
                  range.setStart(node, 2);
                  range.setEnd(node, 3);
                  const rect = range.getBoundingClientRect();
                  return { x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 };
                })()
                """
            )
            let pointJSON = try XCTUnwrap(rawPoint as? [String: Any])
            let point = CGPoint(
                x: CGFloat(truncating: try XCTUnwrap(pointJSON["x"] as? NSNumber)),
                y: CGFloat(truncating: try XCTUnwrap(pointJSON["y"] as? NSNumber))
            )
            let rawHit = try await webView.evaluateJavaScript(
                EPUBReaderViewController.quickSentenceHitScript(at: point)
            )
            let hit = try XCTUnwrap(
                rawHit as? [String: Any],
                "A tap on \(testCase.text) found no text."
            )
            let paragraph = try XCTUnwrap(hit["paragraph"] as? String)
            let offset = try XCTUnwrap((hit["offset"] as? NSNumber)?.intValue)
            if testCase.wholeParagraph {
                XCTAssertEqual(paragraph, testCase.text)
            }
            let start = (paragraph as NSString).range(of: testCase.text).location
            XCTAssertNotEqual(start, NSNotFound, paragraph)
            XCTAssertTrue(
                (2 ... 3).contains(offset - start),
                "The tap on \(testCase.text) landed at \(offset - start)."
            )
        }
    }

    func testQuickSentenceSpeechHighlightTracksDOMRangeAndExcludesRuby() async throws {
        let webView = WKWebView(
            frame: CGRect(x: 0, y: 0, width: 390, height: 600)
        )
        let host = UIViewController()
        host.view.frame = webView.bounds
        host.view.backgroundColor = .white
        host.view.addSubview(webView)
        let windowScene = try XCTUnwrap(
            UIApplication.shared.connectedScenes
                .compactMap { $0 as? UIWindowScene }
                .first
        )
        let window = UIWindow(windowScene: windowScene)
        window.frame = webView.bounds
        window.windowLevel = .alert + 1
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer {
            window.isHidden = true
            window.rootViewController = nil
        }

        let sentence = "彼は扉を開けた。"
        webView.loadHTMLString(
            """
            <!doctype html><html lang="ja"><head>
            <meta name="viewport" content="width=device-width">
            </head><body>
              <p id="line" style="font-size:40px;margin:80px 24px">彼は<ruby>扉<rt id="reading">とびら</rt></ruby>を開けた。</p>
            </body></html>
            """,
            baseURL: nil
        )
        for _ in 0 ..< 300 {
            if try await webView.evaluateJavaScript(
                "document.readyState === 'complete' && document.getElementById('reading') !== null"
            ) as? Bool == true {
                break
            }
            try await Task.sleep(for: .milliseconds(10))
        }
        window.layoutIfNeeded()
        host.view.layoutIfNeeded()
        webView.layoutIfNeeded()
        _ = try await webView.evaluateJavaScript(
            EPUBReaderViewController.selectionPolicyScript(
                detachRubyAnnotations: true
            )
        )

        for _ in 0 ..< 100 {
            if try await webView.evaluateJavaScript(
                "document.getElementById('reading').dataset.jerreaderRt !== undefined"
            ) as? Bool == true {
                break
            }
            try await Task.sleep(for: .milliseconds(10))
        }

        let rawPoint = try await webView.evaluateJavaScript(
            """
            (() => {
              const node = document.getElementById('line').firstChild;
              const range = document.createRange();
              range.setStart(node, 0);
              range.setEnd(node, 1);
              const rect = range.getBoundingClientRect();
              return { x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 };
            })()
            """
        )
        let pointJSON = try XCTUnwrap(rawPoint as? [String: Any])
        let point = CGPoint(
            x: CGFloat(truncating: try XCTUnwrap(pointJSON["x"] as? NSNumber)),
            y: CGFloat(truncating: try XCTUnwrap(pointJSON["y"] as? NSNumber))
        )
        let requestToken = "speech-highlight-test"
        let baseHighlight = try await webView.evaluateJavaScript(
            EPUBReaderViewController.quickSentenceHighlightScript(
                at: point,
                utf16Range: 0 ..< (sentence as NSString).length,
                requestToken: requestToken
            )
        )
        XCTAssertNotNil(baseHighlight as? [String: Any])

        let spokenRange = try XCTUnwrap(
            ReaderSpeechHighlight(
                utf16Range: NSRange(location: 2, length: 1),
                totalLength: (sentence as NSString).length
            )
        )
        let didPaint = try await webView.evaluateJavaScript(
            EPUBReaderViewController.quickSentenceSpeechHighlightScript(
                spokenRange,
                matching: requestToken,
                sequence: 1
            )
        ) as? Bool
        XCTAssertEqual(didPaint, true)

        let rawState = try await webView.evaluateJavaScript(
            """
            (() => {
              const state = globalThis.__jerreaderReaderQuickSentenceSelection;
              return {
                baseMarkers: document.getElementById(
                  'jerreader-reader-quick-sentence-highlight'
                )?.children.length || 0,
                // 2.5.0: the sentence is an SVG outline; its path carries the
                // fill and the stroke.
                baseShape: document.getElementById(
                  'jerreader-reader-quick-sentence-highlight'
                )?.firstElementChild?.namespaceURI || '',
                baseBackground: document.getElementById(
                  'jerreader-reader-quick-sentence-highlight'
                )?.querySelector('path')?.style.fill || '',
                baseBorder: document.getElementById(
                  'jerreader-reader-quick-sentence-highlight'
                )?.querySelector('path')?.style.stroke || '',
                baseStrokeWidth: document.getElementById(
                  'jerreader-reader-quick-sentence-highlight'
                )?.querySelector('path')?.style.strokeWidth || '',
                baseTiles: JSON.parse(document.getElementById(
                  'jerreader-reader-quick-sentence-highlight'
                )?.dataset.jerreaderReaderTiles || '[]').length,
                spokenMarkers: document.getElementById(
                  'jerreader-reader-quick-sentence-speech-highlight'
                )?.children.length || 0,
                hasRubyNode: state.nodes.some(
                  (node) => Boolean(node.parentElement?.closest('rt,rp'))
                ),
                // One marker must hold both the kanji and its reading: the
                // furigana join the kanji's tile instead of a strip of their own.
                ...(() => {
                  const reading = document.getElementById('reading');
                  const kanjiRange = document.createRange();
                  kanjiRange.selectNodeContents(reading.closest('ruby').firstChild);
                  const kana = reading.getBoundingClientRect();
                  const kanji = kanjiRange.getBoundingClientRect();
                  const holds = (rect, box) => {
                    const x = (box.left + box.right) / 2;
                    const y = (box.top + box.bottom) / 2;
                    return x >= rect.left - 1 && x <= rect.right + 1 &&
                      y >= rect.top - 1 && y <= rect.bottom + 1;
                  };
                  const joined = (id) => Array.from(
                    document.getElementById(id)?.children || []
                  ).some((marker) => {
                    const rect = marker.getBoundingClientRect();
                    return holds(rect, kana) && holds(rect, kanji);
                  });
                  return {
                    baseRubyJoined: joined('jerreader-reader-quick-sentence-highlight'),
                    spokenRubyJoined: joined('jerreader-reader-quick-sentence-speech-highlight')
                  };
                })()
              };
            })()
            """
        )
        let state = try XCTUnwrap(rawState as? [String: Any])
        XCTAssertEqual(
            state["baseRubyJoined"] as? Bool, true,
            "The sentence highlight should paint 扉 and とびら as one tile"
        )
        XCTAssertEqual(
            state["spokenRubyJoined"] as? Bool, true,
            "The spoken-word highlight should paint 扉 and とびら as one tile"
        )
        XCTAssertGreaterThan((state["baseMarkers"] as? NSNumber)?.intValue ?? 0, 0)
        XCTAssertEqual(state["baseShape"] as? String, "http://www.w3.org/2000/svg")
        XCTAssertTrue(
            (state["baseBackground"] as? String)?.contains("rgba") == true
        )
        XCTAssertTrue(
            (state["baseBorder"] as? String)?.contains("rgba") == true
        )
        XCTAssertEqual(state["baseStrokeWidth"] as? String, "0.75px")
        // The tiles, one per line run, stay with the overlay for the UI-test
        // diagnostics even though the outline is what is painted.
        XCTAssertGreaterThan((state["baseTiles"] as? NSNumber)?.intValue ?? 0, 0)
        XCTAssertGreaterThan((state["spokenMarkers"] as? NSNumber)?.intValue ?? 0, 0)
        XCTAssertEqual(state["hasRubyNode"] as? Bool, false)

        let didClear = try await webView.evaluateJavaScript(
            EPUBReaderViewController.quickSentenceSpeechHighlightScript(
                nil,
                matching: requestToken,
                sequence: 2
            )
        ) as? Bool
        XCTAssertEqual(didClear, true)
        let didRemoveSpokenHighlight = try await webView.evaluateJavaScript(
            "document.getElementById('jerreader-reader-quick-sentence-speech-highlight') === null"
        ) as? Bool
        XCTAssertEqual(didRemoveSpokenHighlight, true)
    }

    func testRubySelectionBridgeRecoversKanjiWithoutMutatingNativeSelection() async throws {
        let webView = WKWebView(frame: CGRect(x: 0, y: 0, width: 390, height: 600))
        let host = UIViewController()
        host.view.frame = webView.bounds
        host.view.backgroundColor = .white
        host.view.addSubview(webView)
        let windowScene = try XCTUnwrap(
            UIApplication.shared.connectedScenes
                .compactMap { $0 as? UIWindowScene }
                .first
        )
        let window = UIWindow(windowScene: windowScene)
        window.frame = webView.bounds
        window.windowLevel = .alert + 1
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer {
            window.isHidden = true
            window.rootViewController = nil
        }

        webView.loadHTMLString(
            """
            <!doctype html><html><head>
            <meta name="viewport" content="width=device-width">
            </head><body>
            <p id="text" style="font-size:42px;margin:70px 30px">
              私は<ruby>東京<rt id="reading">とうきょう</rt></ruby>へ行く。
            </p>
            <p id="multi" style="font-size:28px;margin:20px 30px">私は<ruby>東京<rt id="reading2">とうきょう</rt></ruby>と<ruby>大学<rt id="reading3">だいがく</rt></ruby>へ行く。</p>
            </body></html>
            """,
            baseURL: nil
        )

        for _ in 0 ..< 100 {
            if try await webView.evaluateJavaScript(
                "document.getElementById('reading') !== null"
            ) as? Bool == true {
                break
            }
            try await Task.sleep(for: .milliseconds(10))
        }
        window.layoutIfNeeded()
        host.view.layoutIfNeeded()
        webView.layoutIfNeeded()
        _ = try await webView.evaluateJavaScript(
            EPUBReaderViewController.selectionPolicyScript(
                detachRubyAnnotations: true
            )
        )

        // The v3 policy detaches annotation text at DOMContentLoaded; give the
        // sweep a moment when the document was still parsing at injection.
        for _ in 0 ..< 100 {
            if try await webView.evaluateJavaScript(
                "document.getElementById('reading').dataset.jerreaderRt !== undefined"
            ) as? Bool == true {
                break
            }
            try await Task.sleep(for: .milliseconds(10))
        }

        let rawPolicy = try await webView.evaluateJavaScript(
            """
                (() => {
                  const rt = document.getElementById('reading');
                  const style = getComputedStyle(rt);
                  const rect = rt.getBoundingClientRect();
                  const hit = document.elementFromPoint(
                    rect.left + rect.width / 2,
                    rect.top + rect.height / 2
                  );
                  return {
                    version: globalThis.__jerreaderReaderSelectionBridgeVersion,
                    userSelect: style.userSelect || style.webkitUserSelect,
                    pointerEvents: style.pointerEvents,
                    hitIsAnnotation: Boolean(hit?.closest?.('rt,rp')),
                    detachedReading: rt.dataset.jerreaderRt,
                    residualText: rt.textContent,
                    hasTextNodes: rt.firstChild !== null,
                    annotationStillRendered: rect.width > 1 && rect.height > 1
                  };
                })()
            """
        )
        let policy = try XCTUnwrap(rawPolicy as? [String: Any])
        XCTAssertEqual((policy["version"] as? NSNumber)?.intValue, 3)
        XCTAssertEqual(policy["userSelect"] as? String, "none")
        XCTAssertEqual(policy["pointerEvents"] as? String, "none")
        XCTAssertEqual(policy["hitIsAnnotation"] as? Bool, false)
        XCTAssertEqual(policy["detachedReading"] as? String, "とうきょう")
        XCTAssertEqual(policy["residualText"] as? String, "")
        XCTAssertEqual(policy["hasTextNodes"] as? Bool, false)
        XCTAssertEqual(
            policy["annotationStillRendered"] as? Bool,
            true,
            "The pseudo-element reading must keep the annotation visible"
        )

        let baseRectRaw = try await webView.evaluateJavaScript(
            """
            (() => {
              getSelection()?.removeAllRanges();
              const base = document.querySelector('ruby').firstChild;
              const range = document.createRange();
              range.selectNodeContents(base);
              const rect = range.getBoundingClientRect();
              return { x: rect.left, y: rect.top, width: rect.width, height: rect.height };
            })()
            """
        )
        let baseRectJSON = try XCTUnwrap(baseRectRaw as? [String: Any])
        let baseRect = CGRect(
            x: CGFloat(truncating: try XCTUnwrap(baseRectJSON["x"] as? NSNumber)),
            y: CGFloat(truncating: try XCTUnwrap(baseRectJSON["y"] as? NSNumber)),
            width: CGFloat(truncating: try XCTUnwrap(baseRectJSON["width"] as? NSNumber)),
            height: CGFloat(truncating: try XCTUnwrap(baseRectJSON["height"] as? NSNumber))
        )
        let pointFallbackRaw = try await webView.evaluateJavaScript(
            EPUBReaderViewController.selectionPointSnapshotScript(
                at: CGPoint(x: baseRect.midX, y: baseRect.midY),
                selectedText: "とうきょう"
            )
        )
        let pointFallback = try XCTUnwrap(pointFallbackRaw as? [String: Any])
        XCTAssertEqual(pointFallback["normalizedText"] as? String, "東京")
        XCTAssertEqual(pointFallback["recoveredFromRuby"] as? Bool, true)
        XCTAssertEqual(pointFallback["anchorRole"] as? String, "pointFallback")

        // Under the v3 policy a Range simply cannot contain annotation text:
        // the reading no longer exists as DOM text. The historical worst case
        // — a selection spanning the whole <ruby> element — must therefore
        // resolve to base text only, with no recovery step required.
        let annotationRangeBefore = try await webView.evaluateJavaScript(
            """
            (() => {
              const reading = document.getElementById('reading');
              const probe = document.createRange();
              probe.selectNodeContents(reading);
              const range = document.createRange();
              range.selectNodeContents(reading.closest('ruby'));
              const selection = getSelection();
              selection.removeAllRanges();
              selection.addRange(range);
              return {
                readingRangeText: probe.toString(),
                rangeText: range.toString(),
                selectionText: selection.toString(),
                endpointIsAnnotation:
                  selection.anchorNode?.parentElement?.closest('rt,rp') != null
              };
            })()
            """
        ) as? [String: Any]
        XCTAssertEqual(annotationRangeBefore?["readingRangeText"] as? String, "")
        XCTAssertEqual(annotationRangeBefore?["rangeText"] as? String, "東京")
        XCTAssertEqual(annotationRangeBefore?["selectionText"] as? String, "東京")
        XCTAssertEqual(annotationRangeBefore?["endpointIsAnnotation"] as? Bool, false)

        let annotationRaw = try await webView.evaluateJavaScript(
            EPUBReaderViewController.nativeSelectionSnapshotScript
        )
        let annotationSnapshot = try XCTUnwrap(annotationRaw as? [String: Any])
        XCTAssertEqual(annotationSnapshot["rawText"] as? String, "東京")
        XCTAssertEqual(annotationSnapshot["normalizedText"] as? String, "東京")
        XCTAssertEqual(annotationSnapshot["recoveredFromRuby"] as? Bool, false)
        XCTAssertGreaterThan(
            (annotationSnapshot["rectCount"] as? NSNumber)?.intValue ?? 0,
            0
        )
        XCTAssertFalse((annotationSnapshot["rects"] as? [Any] ?? []).isEmpty)

        // The bridge paints UIKit rectangles over the base text. It does not
        // alter the programmatic annotation Range used to simulate the
        // defensive fallback path.
        let decoded = try XCTUnwrap(
            EPUBSelectionSnapshot(javaScriptValue: try XCTUnwrap(annotationRaw))
        )
        let bridge = EPUBSelectionBridge()
        bridge.attach(to: host.view)
        host.view.layoutIfNeeded()
        let windowFrame = bridge.display(
            snapshot: decoded,
            from: webView
        )
        XCTAssertNotNil(windowFrame)
        XCTAssertFalse(bridge.displayedRects.isEmpty)
        let annotationRangeAfter = try await webView.evaluateJavaScript(
            """
            (() => {
              const selection = getSelection();
              const range = selection.getRangeAt(0);
              return {
                rangeText: range.toString(),
                endpointIsAnnotation:
                  selection.anchorNode?.parentElement?.closest('rt,rp') != null
              };
            })()
            """
        ) as? [String: Any]
        XCTAssertEqual(annotationRangeAfter?["rangeText"] as? String, "東京")
        XCTAssertEqual(annotationRangeAfter?["endpointIsAnnotation"] as? Bool, false)

        _ = try await webView.evaluateJavaScript(
            """
            (() => {
              const base = document.querySelector('ruby').firstChild;
              const range = document.createRange();
              range.selectNodeContents(base);
              const selection = getSelection();
              selection.removeAllRanges();
              selection.addRange(range);
              return true;
            })()
            """
        )
        let baseRaw = try await webView.evaluateJavaScript(
            EPUBReaderViewController.nativeSelectionSnapshotScript
        )
        let baseSnapshot = try XCTUnwrap(baseRaw as? [String: Any])
        XCTAssertEqual(baseSnapshot["normalizedText"] as? String, "東京")
        XCTAssertEqual(baseSnapshot["recoveredFromRuby"] as? Bool, false)
        XCTAssertEqual(baseSnapshot["anchorRole"] as? String, "rubyBase")

        // The visible highlight must cover the whole ruby unit: the furigana
        // box above the selected kanji has to be inside the snapshot geometry,
        // otherwise the selection looks "skipped" under its annotation.
        let readingRectRaw = try await webView.evaluateJavaScript(
            """
            (() => {
              const rect = document.getElementById('reading').getBoundingClientRect();
              return { x: rect.left, y: rect.top, width: rect.width, height: rect.height };
            })()
            """
        )
        let readingRectJSON = try XCTUnwrap(readingRectRaw as? [String: Any])
        let readingRect = CGRect(
            x: CGFloat(truncating: try XCTUnwrap(readingRectJSON["x"] as? NSNumber)),
            y: CGFloat(truncating: try XCTUnwrap(readingRectJSON["y"] as? NSNumber)),
            width: CGFloat(truncating: try XCTUnwrap(readingRectJSON["width"] as? NSNumber)),
            height: CGFloat(truncating: try XCTUnwrap(readingRectJSON["height"] as? NSNumber))
        )
        let baseDecoded = try XCTUnwrap(EPUBSelectionSnapshot(javaScriptValue: try XCTUnwrap(baseRaw)))
        let baseUnion = baseDecoded.localRects.dropFirst().reduce(
            baseDecoded.localRects[0]
        ) { $0.union($1) }
        XCTAssertTrue(
            baseUnion.insetBy(dx: -1, dy: -1).contains(
                CGPoint(x: readingRect.midX, y: readingRect.midY)
            ),
            "Selection rects \(baseDecoded.localRects) must cover furigana \(readingRect)"
        )
        // ...and cover it as one region: the kana join the tile of the kanji
        // below them, so there is no gap and no second outline between 東京
        // and とうきょう (shared/parity/selection_tiles.json).
        let kanjiRect = try await Self.clientRect(
            of: "document.querySelector('#text ruby').firstChild",
            in: webView
        )
        XCTAssertEqual(
            baseDecoded.localRects.count, 1,
            "A one-line ruby selection should be one tile, got \(baseDecoded.localRects)"
        )
        XCTAssertTrue(
            baseUnion.insetBy(dx: -1, dy: -1).contains(CGPoint(x: kanjiRect.midX, y: kanjiRect.midY)),
            "Selection tile \(baseUnion) must cover the kanji \(kanjiRect)"
        )
        XCTAssertLessThanOrEqual(baseUnion.minY, readingRect.minY + 1)
        XCTAssertGreaterThanOrEqual(baseUnion.maxY, kanjiRect.maxY - 1)
        // 2.5.0: what the selection view paints is the outline the page
        // works out, one ring for a one-line selection, holding the kanji
        // and the reading that sticks out above it.
        XCTAssertEqual((baseSnapshot["ringCount"] as? NSNumber)?.intValue, 1)
        XCTAssertEqual(
            baseDecoded.localRings.count, 1,
            "A one-line ruby selection should be one outline, got \(baseDecoded.localRings)"
        )
        if let ring = baseDecoded.localRings.first {
            XCTAssertGreaterThanOrEqual(ring.count, 4)
            let ringBounds = try XCTUnwrap(EPUBSelectionBridge.bounds(of: ring))
            XCTAssertTrue(
                ringBounds.insetBy(dx: -1, dy: -1).contains(
                    CGPoint(x: readingRect.midX, y: readingRect.midY)
                ) && ringBounds.insetBy(dx: -1, dy: -1).contains(
                    CGPoint(x: kanjiRect.midX, y: kanjiRect.midY)
                ),
                "Outline \(ringBounds) should hold the kanji \(kanjiRect) and kana \(readingRect)"
            )
            XCTAssertLessThanOrEqual(ringBounds.minY, readingRect.minY + 1)
        }
        let baseFrame = bridge.display(snapshot: baseDecoded, from: webView)
        XCTAssertNotNil(baseFrame)
        XCTAssertEqual(
            bridge.displayedRects.count, 1,
            "The UIKit highlight must keep the ruby tile whole, got \(bridge.displayedRects)"
        )
        XCTAssertEqual(
            bridge.displayedRings.count, 1,
            "The UIKit highlight must paint the page's outline, got \(bridge.displayedRings)"
        )

        _ = try await webView.evaluateJavaScript(
            """
            (() => {
              const range = document.createRange();
              range.selectNodeContents(document.getElementById('multi'));
              const selection = getSelection();
              selection.removeAllRanges();
              selection.addRange(range);
              return true;
            })()
            """
        )
        let multiRaw = try await webView.evaluateJavaScript(
            EPUBReaderViewController.nativeSelectionSnapshotScript
        )
        let multi = try XCTUnwrap(multiRaw as? [String: Any])
        XCTAssertEqual(
            TranslationCacheStore.normalizedText(
                multi["normalizedText"] as? String ?? ""
            ),
            "私は東京と大学へ行く。"
        )
        XCTAssertEqual(multi["recoveredFromRuby"] as? Bool, false)
        // Each reading joins the tile of its own kanji, and the tiles of a
        // multi-ruby selection never overlap one another.
        let multiDecoded = try XCTUnwrap(EPUBSelectionSnapshot(javaScriptValue: try XCTUnwrap(multiRaw)))
        for readingID in ["reading2", "reading3"] {
            let kana = try await Self.clientRect(
                of: "document.getElementById('\(readingID)')",
                in: webView
            )
            let kanji = try await Self.clientRect(
                of: "document.getElementById('\(readingID)').closest('ruby').firstChild",
                in: webView
            )
            let tile = multiDecoded.localRects.first {
                $0.insetBy(dx: -1, dy: -1).contains(CGPoint(x: kana.midX, y: kana.midY))
            }
            XCTAssertNotNil(tile, "No tile covers \(readingID) \(kana): \(multiDecoded.localRects)")
            if let tile {
                XCTAssertTrue(
                    tile.insetBy(dx: -1, dy: -1).contains(CGPoint(x: kanji.midX, y: kanji.midY)),
                    "\(readingID) and its kanji \(kanji) should share tile \(tile)"
                )
            }
        }
        for (index, tile) in multiDecoded.localRects.enumerated() {
            for other in multiDecoded.localRects.dropFirst(index + 1) {
                let overlap = tile.intersection(other)
                XCTAssertTrue(
                    overlap.isNull || overlap.width * overlap.height <= 1,
                    "Tiles \(tile) and \(other) overlap"
                )
            }
        }
        // The outline of the whole sentence: every reading lies in a ring.
        XCTAssertFalse(multiDecoded.localRings.isEmpty, "No outline for \(multiDecoded.localRects)")
        XCTAssertEqual(
            (multi["ringCount"] as? NSNumber)?.intValue,
            multiDecoded.localRings.count
        )
        for readingID in ["reading2", "reading3"] {
            let kana = try await Self.clientRect(
                of: "document.getElementById('\(readingID)')",
                in: webView
            )
            XCTAssertTrue(
                multiDecoded.localRings.contains { ring in
                    EPUBSelectionBridge.bounds(of: ring)?
                        .insetBy(dx: -1, dy: -1)
                        .contains(CGPoint(x: kana.midX, y: kana.midY)) == true
                },
                "No outline holds \(readingID) \(kana): \(multiDecoded.localRings)"
            )
        }

        let verticalStateRaw = try await webView.evaluateJavaScript(
            """
            (() => {
              document.documentElement.style.writingMode = 'vertical-rl';
              document.documentElement.style.textOrientation = 'mixed';
              const reading = document.getElementById('reading3');
              const ruby = reading.closest('ruby');
              const walker = document.createTreeWalker(ruby, NodeFilter.SHOW_TEXT, {
                acceptNode(node) {
                  return node.parentElement?.closest('rt,rp')
                    ? NodeFilter.FILTER_REJECT
                    : NodeFilter.FILTER_ACCEPT;
                }
              });
              const base = walker.nextNode();
              const range = document.createRange();
              range.setStart(base, 0);
              range.setEnd(base, base.data.length);
              const selection = getSelection();
              selection.removeAllRanges();
              selection.addRange(range);
              const rect = reading.getBoundingClientRect();
              return {
                annotationStillRendered: rect.width > 1 && rect.height > 1,
                annotationHasTextNodes: reading.firstChild !== null
              };
            })()
            """
        )
        let verticalState = try XCTUnwrap(verticalStateRaw as? [String: Any])
        XCTAssertEqual(verticalState["annotationStillRendered"] as? Bool, true)
        XCTAssertEqual(verticalState["annotationHasTextNodes"] as? Bool, false)
        try await Task.sleep(for: .milliseconds(40))
        let verticalRaw = try await webView.evaluateJavaScript(
            EPUBReaderViewController.nativeSelectionSnapshotScript
        )
        let vertical = try XCTUnwrap(verticalRaw as? [String: Any])
        XCTAssertEqual(vertical["normalizedText"] as? String, "大学")
        XCTAssertEqual(vertical["recoveredFromRuby"] as? Bool, false)
        XCTAssertGreaterThan(
            (vertical["rectCount"] as? NSNumber)?.intValue ?? 0,
            0
        )

        // Having rectangles in the snapshot is not the same as painting them:
        // the bridge still has to convert them into the highlight view's space
        // and keep the ones that intersect it. Vertical books are where that
        // conversion is most likely to drop everything, so assert the drawn
        // result, not just the geometry that feeds it.
        let verticalDecoded = try XCTUnwrap(
            EPUBSelectionSnapshot(javaScriptValue: try XCTUnwrap(verticalRaw))
        )
        let verticalFrame = bridge.display(
            snapshot: verticalDecoded,
            from: webView
        )
        XCTAssertNotNil(
            verticalFrame,
            "Vertical selection produced no drawable frame. DOM rects: "
                + "\(verticalDecoded.localRects) webView.bounds=\(webView.bounds)"
        )
        XCTAssertFalse(
            bridge.displayedRects.isEmpty,
            "Vertical selection highlight was dropped before painting"
        )
        // In vertical text the reading sits beside the column; it still joins
        // the kanji's tile, so 大学 and だいがく are one region.
        let verticalKana = try await Self.clientRect(
            of: "document.getElementById('reading3')",
            in: webView
        )
        let verticalKanji = try await Self.clientRect(
            of: "document.getElementById('reading3').closest('ruby').firstChild",
            in: webView
        )
        XCTAssertEqual(
            verticalDecoded.localRects.count, 1,
            "A one-column ruby selection should be one tile, got \(verticalDecoded.localRects)"
        )
        if let tile = verticalDecoded.localRects.first {
            XCTAssertTrue(
                tile.insetBy(dx: -1, dy: -1).contains(
                    CGPoint(x: verticalKana.midX, y: verticalKana.midY)
                ) && tile.insetBy(dx: -1, dy: -1).contains(
                    CGPoint(x: verticalKanji.midX, y: verticalKanji.midY)
                ),
                "Vertical tile \(tile) should hold the kanji \(verticalKanji) and kana \(verticalKana)"
            )
        }
        // One outline for the column, the reading sticking out beside it.
        XCTAssertEqual(vertical["vertical"] as? Bool, true)
        XCTAssertEqual(
            verticalDecoded.localRings.count, 1,
            "A one-column ruby selection should be one outline, got \(verticalDecoded.localRings)"
        )
        if let ring = verticalDecoded.localRings.first,
           let ringBounds = EPUBSelectionBridge.bounds(of: ring) {
            XCTAssertTrue(
                ringBounds.insetBy(dx: -1, dy: -1).contains(
                    CGPoint(x: verticalKana.midX, y: verticalKana.midY)
                ) && ringBounds.insetBy(dx: -1, dy: -1).contains(
                    CGPoint(x: verticalKanji.midX, y: verticalKanji.midY)
                ),
                "Vertical outline \(ringBounds) should hold the kanji \(verticalKanji) and kana \(verticalKana)"
            )
        }
        XCTAssertFalse(
            bridge.displayedRings.isEmpty,
            "The vertical outline was dropped before painting"
        )
        // The reader's own writing mode wins over what the page reports.
        let configuredRaw = try await webView.evaluateJavaScript(
            EPUBReaderViewController.selectionSnapshotScript(vertical: true)
        )
        let configured = try XCTUnwrap(configuredRaw as? [String: Any])
        XCTAssertEqual(configured["vertical"] as? Bool, true)
        XCTAssertEqual(
            (configured["rings"] as? [Any])?.count,
            verticalDecoded.localRings.count
        )

        let snapshotConfiguration = WKSnapshotConfiguration()
        snapshotConfiguration.rect = webView.bounds
        let image = try await webView.takeSnapshot(configuration: snapshotConfiguration)
        let attachment = XCTAttachment(image: image)
        attachment.name = "ruby-selection-bridge-base-highlight"
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testExternalRubyPublicationFixtureWhenProvided() async throws {
        // A chapter of a real book from outside the repository: a file the
        // simulator can read (JERREADER_RUBY_FIXTURE_PATH, 2.5.0) or the
        // chapter itself in base64.
        let fixtureData: Data
        if let path = ProcessInfo.processInfo.environment["JERREADER_RUBY_FIXTURE_PATH"], !path.isEmpty {
            fixtureData = try Data(contentsOf: URL(fileURLWithPath: path))
        } else {
            guard let encodedHTML = ProcessInfo.processInfo.environment[
                "JERREADER_RUBY_FIXTURE_BASE64"
            ] else {
                throw XCTSkip("Set JERREADER_RUBY_FIXTURE_PATH or JERREADER_RUBY_FIXTURE_BASE64 for a real-publication check")
            }
            fixtureData = try XCTUnwrap(Data(base64Encoded: encodedHTML))
        }
        let fixtureHTML = try XCTUnwrap(String(data: fixtureData, encoding: .utf8))
        let webView = WKWebView(frame: CGRect(x: 0, y: 0, width: 430, height: 700))
        webView.loadHTMLString(fixtureHTML, baseURL: nil)

        var rubyCount = 0
        for _ in 0 ..< 200 {
            rubyCount = (try? await webView.evaluateJavaScript(
                "document.querySelectorAll('ruby > rt').length"
            ) as? NSNumber)?.intValue ?? 0
            if rubyCount > 0 { break }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertGreaterThan(rubyCount, 0)
        _ = try await webView.evaluateJavaScript(
            EPUBReaderViewController.selectionPolicyScript(
                detachRubyAnnotations: true
            )
        )

        for _ in 0 ..< 100 {
            if try await webView.evaluateJavaScript(
                "document.querySelector('rt')?.dataset.jerreaderRt !== undefined"
            ) as? Bool == true {
                break
            }
            try await Task.sleep(for: .milliseconds(10))
        }

        // This fixture path deliberately prefers grouped Japanese ruby such as
        // <ruby>base<rt>reading</rt>base<rt>reading</rt></ruby>, which is more
        // demanding than the single-pair synthetic regression above. Under the
        // v3 policy the readings live in data attributes, so even a selection
        // over the whole ruby element can only ever contain base text.
        let structureRaw = try await webView.evaluateJavaScript(
            """
            (() => {
              const rubies = Array.from(document.querySelectorAll('ruby'));
              const ruby = rubies.find((candidate) =>
                Array.from(candidate.children).filter((child) => child.matches('rt')).length > 1
              ) || rubies[0];
              const readings = Array.from(ruby.querySelectorAll('rt'));
              const clone = ruby.cloneNode(true);
              clone.querySelectorAll('rt,rp').forEach((node) => node.remove());
              const range = document.createRange();
              range.selectNodeContents(ruby);
              const selection = getSelection();
              selection.removeAllRanges();
              selection.addRange(range);
              ruby.scrollIntoView({ block: 'center', inline: 'center' });
              globalThis.__jerreaderRealFixtureRuby = ruby;
              globalThis.__jerreaderRealFixtureExpectedBase = clone.textContent;
              return {
                rubyCount: rubies.length,
                directReadingCount: Array.from(ruby.children)
                  .filter((child) => child.matches('rt')).length,
                readingsDetached: readings.every((candidate) =>
                  candidate.firstChild === null &&
                  (candidate.dataset.jerreaderRt || '').length > 0
                ),
                annotationsStillRendered: readings.every((candidate) => {
                  const rect = candidate.getBoundingClientRect();
                  return rect.width > 1 && rect.height > 1;
                }),
                visibleText: ruby.textContent,
                expectedBase: clone.textContent
              };
            })()
            """
        )
        let structure = try XCTUnwrap(structureRaw as? [String: Any])
        XCTAssertGreaterThanOrEqual(
            (structure["directReadingCount"] as? NSNumber)?.intValue ?? 0,
            2,
            "The supplied real fixture should exercise grouped ruby"
        )
        XCTAssertEqual(structure["readingsDetached"] as? Bool, true)
        XCTAssertEqual(structure["annotationsStillRendered"] as? Bool, true)
        let expectedBase = try XCTUnwrap(structure["expectedBase"] as? String)
        XCTAssertEqual(
            TranslationCacheStore.normalizedText(
                structure["visibleText"] as? String ?? ""
            ),
            TranslationCacheStore.normalizedText(expectedBase),
            "Detached readings must no longer appear in the DOM text flow"
        )

        var correctedVisibleText: String?
        for _ in 0 ..< 80 {
            correctedVisibleText = try await webView.evaluateJavaScript(
                "getSelection().toString()"
            ) as? String
            if TranslationCacheStore.normalizedText(correctedVisibleText ?? "")
                == TranslationCacheStore.normalizedText(expectedBase)
            {
                break
            }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertTrue(
            TranslationCacheStore.normalizedText(correctedVisibleText ?? "")
                == TranslationCacheStore.normalizedText(expectedBase)
        )

        let horizontalRaw = try await webView.evaluateJavaScript(
            EPUBReaderViewController.nativeSelectionSnapshotScript
        )
        let horizontal = try XCTUnwrap(horizontalRaw as? [String: Any])
        XCTAssertTrue(
            TranslationCacheStore.normalizedText(
                horizontal["normalizedText"] as? String ?? ""
            ) == TranslationCacheStore.normalizedText(expectedBase)
        )
        XCTAssertGreaterThan(
            (horizontal["rectCount"] as? NSNumber)?.intValue ?? 0,
            0
        )

        let multiBlockRaw = try await webView.evaluateJavaScript(
            """
            (() => {
              const block = Array.from(document.querySelectorAll(
                'p,li,blockquote,dd,dt,figcaption,td,th'
              )).find((candidate) => candidate.querySelectorAll('ruby').length >= 2);
              if (!block) return null;
              const clone = block.cloneNode(true);
              clone.querySelectorAll('rt,rp').forEach((node) => node.remove());
              const range = document.createRange();
              range.selectNodeContents(block);
              const selection = getSelection();
              selection.removeAllRanges();
              selection.addRange(range);
              globalThis.__jerreaderRealFixtureMultiBase = clone.textContent;
              return {
                rubyCount: block.querySelectorAll('ruby').length,
                expectedBase: clone.textContent
              };
            })()
            """
        )
        let multiBlock = try XCTUnwrap(
            multiBlockRaw as? [String: Any],
            "The supplied real fixture should contain a block with multiple ruby groups"
        )
        XCTAssertGreaterThanOrEqual(
            (multiBlock["rubyCount"] as? NSNumber)?.intValue ?? 0,
            2
        )
        let multiSnapshotRaw = try await webView.evaluateJavaScript(
            EPUBReaderViewController.nativeSelectionSnapshotScript
        )
        let multiSnapshot = try XCTUnwrap(multiSnapshotRaw as? [String: Any])
        XCTAssertTrue(
            TranslationCacheStore.normalizedText(
                multiSnapshot["normalizedText"] as? String ?? ""
            ) == TranslationCacheStore.normalizedText(
                multiBlock["expectedBase"] as? String ?? ""
            )
        )

        let verticalSetup = try await webView.evaluateJavaScript(
            """
            (() => {
              document.documentElement.style.writingMode = 'vertical-rl';
              document.documentElement.style.textOrientation = 'mixed';
              const ruby = globalThis.__jerreaderRealFixtureRuby;
              const range = document.createRange();
              range.selectNodeContents(ruby);
              const selection = getSelection();
              selection.removeAllRanges();
              selection.addRange(range);
              ruby.scrollIntoView({ block: 'center', inline: 'center' });
              return getComputedStyle(document.documentElement).writingMode;
            })()
            """
        ) as? String
        XCTAssertEqual(verticalSetup, "vertical-rl")
        try await Task.sleep(for: .milliseconds(50))

        var correctedVerticalText: String?
        for _ in 0 ..< 80 {
            correctedVerticalText = try await webView.evaluateJavaScript(
                "getSelection().toString()"
            ) as? String
            if TranslationCacheStore.normalizedText(correctedVerticalText ?? "")
                == TranslationCacheStore.normalizedText(expectedBase)
            {
                break
            }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertTrue(
            TranslationCacheStore.normalizedText(correctedVerticalText ?? "")
                == TranslationCacheStore.normalizedText(expectedBase)
        )
        let verticalRaw = try await webView.evaluateJavaScript(
            EPUBReaderViewController.nativeSelectionSnapshotScript
        )
        let vertical = try XCTUnwrap(verticalRaw as? [String: Any])
        XCTAssertTrue(
            TranslationCacheStore.normalizedText(
                vertical["normalizedText"] as? String ?? ""
            ) == TranslationCacheStore.normalizedText(expectedBase)
        )
        XCTAssertGreaterThan(
            (vertical["rectCount"] as? NSNumber)?.intValue ?? 0,
            0
        )
    }

    func testHorizontalJapanesePreferencesForceLeftToRightPagination() {
        let horizontal = EPUBReaderViewController.preferences(
            fontSize: 1,
            theme: .coolGray,
            fontChoice: .serif,
            lineHeight: 1.4,
            paragraphSpacing: 1.25,
            pageMargins: 1,
            textOrientation: .horizontal
        )
        let publication = EPUBReaderViewController.preferences(
            fontSize: 1,
            theme: .coolGray,
            fontChoice: .serif,
            lineHeight: 1.4,
            paragraphSpacing: 0.5,
            pageMargins: 1,
            textOrientation: .publication,
            publicationLayout: .verticalRTL
        )

        XCTAssertEqual(horizontal.readingProgression, .ltr)
        XCTAssertEqual(horizontal.verticalText, false)
        XCTAssertEqual(horizontal.scroll, false)
        XCTAssertEqual(horizontal.columnCount, .auto)
        // Readium removes the explicit `.auto` value from its sparse
        // preferences object; nil is the effective automatic spread default.
        XCTAssertNil(horizontal.spread)
        XCTAssertEqual(horizontal.paragraphSpacing, 1.25)

        XCTAssertEqual(publication.readingProgression, .rtl)
        XCTAssertEqual(publication.verticalText, true)
        XCTAssertEqual(publication.scroll, false)
        XCTAssertEqual(publication.columnCount, .auto)
        XCTAssertEqual(publication.spread, .never)
        XCTAssertEqual(publication.paragraphSpacing, 0.5)
    }

    /// The regression this guards is the whole reason the horizontal switch
    /// used to fail. Readium's `cjk-horizontal` variant declares no
    /// `writing-mode` at all, so selecting it only stops enforcing vertical
    /// text. A publication that pins its own writing mode — the EBPAJ
    /// `.vrtl` pattern reproduced below, including the `!important` and
    /// vendor-prefixed forms found in the wild — stayed vertical forever.
    /// Readium's own runtime (`readium-reflowable`: native selection
    /// callbacks, decorations, gestures) is registered on the very
    /// `WKUserContentController` handed to `setupUserScripts`. Clearing that
    /// controller to re-register our own scripts silently removed Readium's
    /// too, which killed selection highlighting the moment the reader switched
    /// orientation. Nothing in the reader may remove user scripts.
    func testReaderNeverRemovesScriptsFromReadiumsContentController() throws {
        // The controller and the JavaScript it injects live in two files.
        let source = try ["EPUBReaderHost.swift", "EPUBReaderScripts.swift"].map { name in
            try String(
                contentsOf: URL(
                    fileURLWithPath: #filePath
                )
                .deletingLastPathComponent()
                .deletingLastPathComponent()
                .appendingPathComponent("Jerreader/Features/Reader/" + name),
                encoding: .utf8
            )
        }.joined(separator: "\n")

        XCTAssertFalse(
            source.contains("removeAllUserScripts"),
            "Removing user scripts also deletes Readium's own runtime script"
        )
        XCTAssertFalse(source.contains("removeScriptMessageHandler"))
    }

    /// The document-start injection bakes in whatever mode was active when its
    /// WebView was created, so it must defer to the mode recorded by the host;
    /// the host's own application must instead record what it wants. The
    /// round trip is asserted on the generated source rather than at runtime
    /// because `localStorage` is unavailable to the origins a unit-test
    /// WKWebView can load.
    /// Tap-to-translate paints its highlight with an in-page overlay. It used
    /// to position the markers with `window.scrollX/scrollY`, which describes
    /// the containing block only in an ordinary horizontal-tb document. In
    /// `vertical-rl` every marker landed off-screen, so tapping a sentence in a
    /// Japanese book showed the translation with no highlight at all — while
    /// long-press, which paints through the UIKit bridge, kept working. The
    /// markers must land on the text in both writing modes.
    /// A long press selects the word under the finger. WebKit takes the word
    /// that ends at the caret under the finger, so a press on the first
    /// quarter of 東 selected は. The guard in the selection policy script
    /// selects the word that holds the pressed character instead, and puts
    /// right WebKit's later picks of the same word while the finger is down
    /// and as it lifts. Taps, drags, presses on punctuation and selections
    /// that already hold the pressed character are left alone. A press in a
    /// ruby's blank room (玄 くろう leaves room between 玄 and 人), or on the
    /// part of its reading over that room, counts as the nearest kanji, 玄.
    /// WebKit's pick can also stop at a ruby inside a word: a press on the
    /// second half of 玄 picked 玄 alone. Such a pick grows to the word, 玄人,
    /// which a press on 玄's first half selects; so does a pick of 見 alone,
    /// or of the る after its ruby, in 見る.
    func testLongPressWordGuardSelectsTheWordUnderTheFinger() async throws {
        XCTAssertTrue(
            EPUBReaderViewController.selectionPolicyScript(detachRubyAnnotations: true)
                .contains("jerreaderInstallLongPressWordGuard();")
        )
        for writingMode in ["horizontal-tb", "vertical-rl"] {
            let webView = WKWebView(frame: CGRect(x: 0, y: 0, width: 390, height: 600))
            let host = UIViewController()
            host.view.frame = webView.bounds
            host.view.backgroundColor = .white
            host.view.addSubview(webView)
            let windowScene = try XCTUnwrap(
                UIApplication.shared.connectedScenes
                    .compactMap { $0 as? UIWindowScene }
                    .first
            )
            let window = UIWindow(windowScene: windowScene)
            window.frame = webView.bounds
            window.windowLevel = .alert + 1
            window.rootViewController = host
            window.makeKeyAndVisible()
            defer {
                window.isHidden = true
                window.rootViewController = nil
            }

            webView.loadHTMLString(
                """
                <!doctype html><html lang="ja"><head>
                <meta name="viewport" content="width=device-width">
                <style>
                  html { writing-mode: \(writingMode); }
                  body { margin: 40px; font-size: 32px; line-height: 2.4; }
                </style>
                </head><body>
                <p id="p">私は<ruby id="ruby">東京<rt id="reading">とうきょう</rt></ruby>へ行く。</p>
                <p id="pm">彼は<ruby id="mono">玄<rt id="mono-reading">くろう</rt>人<rt>と</rt></ruby>だ。</p>
                <p id="po">彼が<ruby id="okuri">見<rt>み</rt></ruby>る。</p>
                </body></html>
                """,
                baseURL: nil
            )
            for _ in 0 ..< 200 {
                if try await webView.evaluateJavaScript(
                    "document.getElementById('reading') !== null"
                ) as? Bool == true {
                    break
                }
                try await Task.sleep(for: .milliseconds(10))
            }
            window.layoutIfNeeded()
            webView.layoutIfNeeded()
            _ = try await webView.evaluateJavaScript(
                EPUBReaderViewController.selectionPolicyScript(detachRubyAnnotations: true)
            )
            for _ in 0 ..< 100 {
                if try await webView.evaluateJavaScript(
                    "document.getElementById('reading').dataset.jerreaderRt !== undefined"
                ) as? Bool == true {
                    break
                }
                try await Task.sleep(for: .milliseconds(10))
            }
            try await Task.sleep(for: .milliseconds(80))

            // Where things are: the press point a quarter of the way into 東
            // (the first half, where WebKit's caret sits before 東), and the
            // ranges the cases select.
            let layout = try await webView.evaluateJavaScript(
                """
                (() => {
                  if (!globalThis.__jerreaderLongPressWordGuard) return 'no guard';
                  const p = document.getElementById('p');
                  const ruby = document.getElementById('ruby');
                  const vertical = getComputedStyle(p).writingMode.startsWith('vertical');
                  const glyph = (node, offset) => {
                    const range = document.createRange();
                    range.setStart(node, offset);
                    range.setEnd(node, offset + 1);
                    return Array.from(range.getClientRects())
                      .find((rect) => rect.width > 0.5 && rect.height > 0.5);
                  };
                  const at = (node, offset, fraction) => {
                    const rect = glyph(node, offset);
                    return vertical
                      ? { x: rect.left + rect.width / 2, y: rect.top + rect.height * fraction }
                      : { x: rect.left + rect.width * fraction, y: rect.top + rect.height / 2 };
                  };
                  const pm = document.getElementById('pm');
                  const mono = document.getElementById('mono');
                  const po = document.getElementById('po');
                  const okuri = document.getElementById('okuri');
                  const t = {
                    before: p.firstChild,
                    base: ruby.firstChild,
                    after: ruby.nextSibling,
                    monoBefore: pm.firstChild,
                    gen: mono.firstChild,
                    nin: mono.childNodes[2],
                    okuriBefore: po.firstChild,
                    mi: okuri.firstChild,
                    ru: okuri.nextSibling,
                    vertical
                  };
                  t.select = (name) => {
                    const ranges = {
                      ha: [t.before, 1, t.before, 2],
                      he: [t.after, 0, t.after, 1],
                      tokyo: [t.base, 0, t.base, 2],
                      iku: [t.after, 1, t.after, 3],
                      ha2: [t.monoBefore, 1, t.monoBefore, 2],
                      gen: [t.gen, 0, t.gen, 1],
                      nin: [t.nin, 0, t.nin, 1],
                      genElement: [mono, 0, mono, 1],
                      ga: [t.okuriBefore, 1, t.okuriBefore, 2],
                      mi: [t.mi, 0, t.mi, 1],
                      ru: [t.ru, 0, t.ru, 1]
                    };
                    getSelection().setBaseAndExtent(...ranges[name]);
                    return getSelection().toString();
                  };
                  t.at = at;
                  t.press = at(t.base, 0, 0.25);
                  // A quarter of the way from 玄 to 人, in the room くろう
                  // leaves between them, on 玄's line and on the reading. A
                  // WebKit that measures 玄 with that room has no gap between
                  // the two, and the press goes on 玄's second half instead.
                  const gen = glyph(t.gen, 0);
                  const nin = glyph(t.nin, 0);
                  const reading = document.getElementById('mono-reading').getBoundingClientRect();
                  const genEnd = vertical ? gen.bottom : gen.right;
                  const gap = (vertical ? nin.top : nin.left) - genEnd;
                  const along = gap >= 2
                    ? genEnd + gap / 4
                    : (vertical ? gen.top + gen.height * 0.75 : gen.left + gen.width * 0.75);
                  const line = vertical ? gen.left + gen.width / 2 : gen.top + gen.height / 2;
                  const onReading = vertical ? reading.left + reading.width / 2 : reading.top + reading.height / 2;
                  t.room = vertical ? { x: line, y: along } : { x: along, y: line };
                  t.roomReading = vertical ? { x: onReading, y: along } : { x: along, y: onReading };
                  t.finger = (type, point) => document.dispatchEvent(new PointerEvent(type, {
                    pointerType: 'touch', isPrimary: true, pointerId: 7,
                    clientX: point.x, clientY: point.y, bubbles: true
                  }));
                  globalThis.__guardTest = t;
                  return t.base.data + '|' + t.before.data + '|' + t.after.data + '|' + vertical +
                    '|' + t.gen.data + t.nin.data + '|' + t.okuriBefore.data + t.mi.data + t.ru.data;
                })()
                """
            ) as? String
            XCTAssertEqual(
                layout,
                "東京|私は|へ行く。|\(writingMode == "vertical-rl")|玄人|彼が見る。",
                "\(writingMode): page set up"
            )

            // The guard on its own: each selection against a pressed character.
            let directRaw = try await webView.evaluateJavaScript(
                """
                (() => {
                  const t = globalThis.__guardTest;
                  const guard = globalThis.__jerreaderLongPressWordGuard;
                  const run = (selection, point) => {
                    t.select(selection);
                    const result = guard.correct(point.x, point.y);
                    return result + ':' + getSelection().toString();
                  };
                  const rows = {
                    before: run('ha', t.press),
                    after: run('he', t.at(t.base, 1, 0.75)),
                    holds: run('tokyo', t.press),
                    apart: run('iku', t.press),
                    punctuation: run('iku', t.at(t.after, 3, 0.5)),
                    room: run('ha2', t.room),
                    roomReading: run('ha2', t.roomReading),
                    split: run('gen', t.at(t.gen, 0, 0.75)),
                    splitSecond: run('nin', t.at(t.nin, 0, 0.75)),
                    splitElement: run('genElement', t.at(t.gen, 0, 0.75)),
                    plain: run('iku', t.at(t.after, 1, 0.5)),
                    besideRuby: run('he', t.at(t.after, 0, 0.75)),
                    wholeRuby: run('tokyo', t.at(t.base, 1, 0.75)),
                    okuriFront: run('ga', t.at(t.mi, 0, 0.25)),
                    okuri: run('mi', t.at(t.mi, 0, 0.75)),
                    okuriKana: run('ru', t.at(t.ru, 0, 0.75))
                  };
                  getSelection().removeAllRanges();
                  rows.empty = guard.correct(t.press.x, t.press.y);
                  return rows;
                })()
                """
            )
            let direct = try XCTUnwrap(
                directRaw as? [String: String],
                "\(writingMode): the guard's cases ran"
            )
            // は ends right before the pressed 東: the word holding 東 is chosen.
            let before = try XCTUnwrap(direct["before"])
            XCTAssertTrue(before.hasPrefix("moved:"), "\(writingMode): \(before)")
            XCTAssertTrue(before.contains("東") && !before.contains("は"), "\(writingMode): \(before)")
            // へ starts right after the pressed 京 (Chromium's side of the
            // boundary): the word holding 京 is chosen.
            let after = try XCTUnwrap(direct["after"])
            XCTAssertTrue(after.hasPrefix("moved:"), "\(writingMode): \(after)")
            XCTAssertTrue(after.contains("京") && !after.contains("へ"), "\(writingMode): \(after)")
            XCTAssertEqual(direct["holds"], "kept:東京", writingMode)
            XCTAssertEqual(direct["apart"], "kept:行く", writingMode)
            XCTAssertEqual(direct["punctuation"], "kept:行く", writingMode)
            XCTAssertEqual(direct["empty"], "none", writingMode)
            // は ends right before 玄, and the press is in the room after 玄
            // (or on the reading over it): the word holding 玄 is chosen.
            for name in ["room", "roomReading"] {
                let row = try XCTUnwrap(direct[name], "\(writingMode): \(name)")
                XCTAssertTrue(row.hasPrefix("moved:"), "\(writingMode) \(name): \(row)")
                XCTAssertTrue(
                    row.contains("玄") && !row.contains("は") && !row.contains("だ"),
                    "\(writingMode) \(name): \(row)"
                )
            }
            // A pick of 玄 alone or 人 alone (by text offsets, or by the ruby's
            // child positions) holds the pressed character but stops at a
            // ruby inside 玄人: it grows to that word.
            for name in ["split", "splitSecond", "splitElement"] {
                let row = try XCTUnwrap(direct[name], "\(writingMode): \(name)")
                XCTAssertTrue(row.hasPrefix("moved:"), "\(writingMode) \(name): \(row)")
                XCTAssertTrue(
                    row.contains("玄") && row.contains("人") && !row.contains("は") && !row.contains("だ"),
                    "\(writingMode) \(name): \(row)"
                )
            }
            // A pick that already is the whole word stays, beside a ruby or not.
            XCTAssertEqual(direct["plain"], "kept:行く", writingMode)
            XCTAssertEqual(direct["besideRuby"], "kept:へ", writingMode)
            XCTAssertEqual(direct["wholeRuby"], "kept:東京", writingMode)
            // 見 has a reading and る does not. A press on the second half of
            // 見, or on る, selects what a press on 見's first half selects.
            let okuriFront = try XCTUnwrap(direct["okuriFront"])
            XCTAssertTrue(okuriFront.hasPrefix("moved:"), "\(writingMode): \(okuriFront)")
            let okuriWord = String(okuriFront.dropFirst("moved:".count))
            XCTAssertTrue(
                okuriWord.contains("見") && !okuriWord.contains("が") && !okuriWord.contains("。"),
                "\(writingMode): \(okuriFront)"
            )
            let okuri = try XCTUnwrap(direct["okuri"])
            XCTAssertTrue(okuri.hasSuffix(":" + okuriWord), "\(writingMode): \(okuri) against \(okuriFront)")
            let okuriKana = try XCTUnwrap(direct["okuriKana"])
            XCTAssertEqual(
                okuriKana,
                okuriWord.contains("る") ? "moved:" + okuriWord : "kept:る",
                "\(writingMode): \(okuriKana) against \(okuriFront)"
            )
            XCTAssertFalse(
                direct.values.joined().contains("とうきょう") || direct.values.joined().contains("くろう"),
                "\(writingMode): the selections hold no reading"
            )

            func step(_ script: String) async throws -> String? {
                try await webView.evaluateJavaScript(
                    "(() => { const t = globalThis.__guardTest; \(script) })()"
                ) as? String
            }
            func selected(after delay: Int = 150) async throws -> String? {
                try await Task.sleep(for: .milliseconds(delay))
                return try await step("return getSelection().toString();")
            }

            // A long press on the first quarter of 東: WebKit's pick of は is
            // put right, again while the finger stays down and as it lifts,
            // and left alone once the press is over.
            _ = try await step("getSelection().removeAllRanges(); t.finger('pointerdown', t.press); return 'down';")
            try await Task.sleep(for: .milliseconds(450))
            _ = try await step("return t.select('ha');")
            let first = try await selected()
            XCTAssertTrue(
                first?.contains("東") == true && first?.contains("は") == false,
                "\(writingMode): a long press must select the word under the finger, got \(String(describing: first))"
            )
            _ = try await step("return t.select('ha');")
            let held = try await selected()
            XCTAssertEqual(held, first, "\(writingMode): WebKit's pick while the finger is down")
            _ = try await step("t.finger('pointerup', t.press); return t.select('ha');")
            let lifted = try await selected()
            XCTAssertEqual(lifted, first, "\(writingMode): WebKit's pick as the finger lifts")
            try await Task.sleep(for: .milliseconds(900))
            _ = try await step("return t.select('ha');")
            let later = try await selected()
            XCTAssertEqual(later, "は", "\(writingMode): a selection after the press is left alone")

            // A tap: the selection that follows it is not a long press's pick.
            _ = try await step(
                "getSelection().removeAllRanges(); t.finger('pointerdown', t.press); " +
                    "t.finger('pointerup', t.press); return t.select('ha');"
            )
            let tapped = try await selected()
            XCTAssertEqual(tapped, "は", "\(writingMode): a tap is left alone")

            // A finger that moved is choosing text, not pressing a word.
            _ = try await step(
                "getSelection().removeAllRanges(); t.finger('pointerdown', t.press); " +
                    "t.finger('pointermove', { x: t.press.x + 30, y: t.press.y + 30 }); return 'moved';"
            )
            try await Task.sleep(for: .milliseconds(450))
            _ = try await step("t.finger('pointerup', t.press); return t.select('ha');")
            let dragged = try await selected()
            XCTAssertEqual(dragged, "は", "\(writingMode): a drag is left alone")
        }
    }

    func testQuickSentenceHighlightLandsOnTheTextInVerticalWriting() async throws {
        for writingMode in ["horizontal-tb", "vertical-rl"] {
            let webView = WKWebView(
                frame: CGRect(x: 0, y: 0, width: 390, height: 640)
            )
            webView.loadHTMLString(
                """
                <!doctype html><html lang="ja"><head>
                <meta name="viewport" content="width=device-width">
                <style>
                  html { writing-mode: \(writingMode); }
                  body { margin: 24px; font-size: 22px; }
                </style>
                </head><body>
                <p id="p">吾輩は猫である。名前はまだ無い。どこで生れたか頓と見当がつかぬ。</p>
                </body></html>
                """,
                baseURL: nil
            )
            for _ in 0 ..< 200 {
                if try await webView.evaluateJavaScript(
                    "document.getElementById('p') !== null"
                ) as? Bool == true {
                    break
                }
                try await Task.sleep(for: .milliseconds(10))
            }
            try await Task.sleep(for: .milliseconds(80))

            // Tap an actual glyph. In vertical writing the center of the
            // paragraph's bounding box can be whitespace between columns.
            let probeRaw = try await webView.evaluateJavaScript(
                """
                (() => {
                  const paragraph = document.getElementById('p');
                  const text = paragraph.firstChild;
                  if (!text || text.nodeType !== Node.TEXT_NODE) return null;
                  const range = document.createRange();
                  range.setStart(text, 0);
                  range.setEnd(text, 1);
                  const rect = Array.from(range.getClientRects()).find(
                    candidate => (
                      candidate.width > 0 && candidate.height > 0 &&
                      candidate.right > 0 && candidate.bottom > 0 &&
                      candidate.left < innerWidth && candidate.top < innerHeight
                    )
                  );
                  if (!rect) return null;
                  return { x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 };
                })()
                """
            )
            let probe = try XCTUnwrap(probeRaw as? [String: Any])
            let point = CGPoint(
                x: CGFloat(truncating: try XCTUnwrap(probe["x"] as? NSNumber)),
                y: CGFloat(truncating: try XCTUnwrap(probe["y"] as? NSNumber))
            )

            _ = try await webView.evaluateJavaScript(
                EPUBReaderViewController.quickSentenceHighlightScript(
                    at: point,
                    utf16Range: 0 ..< 8,
                    requestToken: "test-\(writingMode)"
                )
            )

            // The markers must overlap the paragraph, and be on screen.
            let placementRaw = try await webView.evaluateJavaScript(
                """
                (() => {
                  const overlay = document.getElementById(
                    'jerreader-reader-quick-sentence-highlight'
                  );
                  if (!overlay) return null;
                  const markers = Array.from(overlay.children).map(
                    (node) => node.getBoundingClientRect()
                  );
                  if (!markers.length) return null;
                  const text = document.getElementById('p').getBoundingClientRect();
                  const onScreen = markers.filter((rect) =>
                    rect.width > 0.5 && rect.height > 0.5 &&
                    rect.right > 0 && rect.bottom > 0 &&
                    rect.left < window.innerWidth && rect.top < window.innerHeight
                  );
                  const overlapping = onScreen.filter((rect) =>
                    rect.right > text.left && rect.left < text.right &&
                    rect.bottom > text.top && rect.top < text.bottom
                  );
                  return {
                    markers: markers.length,
                    onScreen: onScreen.length,
                    overlapping: overlapping.length
                  };
                })()
                """
            )
            let placement = try XCTUnwrap(
                placementRaw as? [String: Any],
                "No overlay was produced in \(writingMode)"
            )
            XCTAssertGreaterThan(
                (placement["onScreen"] as? NSNumber)?.intValue ?? 0,
                0,
                "Every highlight marker was positioned off-screen in \(writingMode)"
            )
            XCTAssertGreaterThan(
                (placement["overlapping"] as? NSNumber)?.intValue ?? 0,
                0,
                "The highlight did not land on the text in \(writingMode)"
            )
        }
    }

    /// The tap-translation highlight is drawn inside the publication's own
    /// document, so ReadiumCSS's theme rules apply to it. Those rules — copied
    /// here from `ReadiumCSS-after.css` — force every element's background to
    /// `transparent !important` in sepia, at night, and whenever a page colour
    /// is set (cool grey, any custom background). The markers used a plain
    /// inline `background`, which loses to them: the selection kept its
    /// outline and lost its fill on every page except plain white. Since
    /// 2.5.0 the sentence is an SVG outline, and ReadiumCSS also sizes every
    /// svg like an image and blends it with multiply in sepia (the svg rules
    /// below stand in for those).
    func testQuickSentenceHighlightKeepsItsFillUnderReadiumThemeRules() async throws {
        let rootStyles = [
            "--USER__appearance: readium-night-on;",
            "--USER__appearance: readium-sepia-on;",
            "--USER__backgroundColor: #EDF5FA; --USER__textColor: #1C2630;"
        ]
        for (index, rootStyle) in rootStyles.enumerated() {
            let theme: ReaderThemeChoice = switch index {
            case 0: .dark
            case 1: .sepia
            default: .coolGray
            }
            let palette = ReaderSelectionVisualStyle.palette(
                theme: theme,
                customBackgroundHex: "",
                customSelectionColorHex: ""
            )
            let webView = WKWebView(
                frame: CGRect(x: 0, y: 0, width: 390, height: 640)
            )
            webView.loadHTMLString(
                """
                <!doctype html><html lang="ja" style="\(rootStyle)"><head>
                <meta name="viewport" content="width=device-width">
                <style>
                  :root[style*="readium-night-on"] *:not(a) {
                    color: inherit !important;
                    background-color: transparent !important;
                    border-color: currentColor !important;
                  }
                  :root[style*="readium-sepia-on"] *:not(a) {
                    color: inherit !important;
                    background-color: transparent !important;
                  }
                  :root[style*="--USER__backgroundColor"] * {
                    background-color: transparent !important;
                  }
                  /* ReadiumCSS-before.css sizes every svg like an image,
                     ReadiumCSS-after.css blends it with multiply in sepia. */
                  img, svg {
                    width: auto; height: auto;
                    max-width: 1px; max-height: 1px;
                  }
                  :root[style*="readium-sepia-on"] svg {
                    background-color: transparent !important;
                    mix-blend-mode: multiply;
                  }
                  body { margin: 24px; font-size: 22px; color: #808080; }
                </style>
                </head><body>
                <p id="p">吾輩は猫である。名前はまだ無い。</p>
                </body></html>
                """,
                baseURL: nil
            )
            for _ in 0 ..< 200 {
                if try await webView.evaluateJavaScript(
                    "document.getElementById('p') !== null"
                ) as? Bool == true {
                    break
                }
                try await Task.sleep(for: .milliseconds(10))
            }
            try await Task.sleep(for: .milliseconds(80))

            let probeRaw = try await webView.evaluateJavaScript(
                """
                (() => {
                  const text = document.getElementById('p').firstChild;
                  const range = document.createRange();
                  range.setStart(text, 0);
                  range.setEnd(text, 1);
                  const rect = range.getBoundingClientRect();
                  return { x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 };
                })()
                """
            )
            let probe = try XCTUnwrap(probeRaw as? [String: Any])
            let point = CGPoint(
                x: CGFloat(truncating: try XCTUnwrap(probe["x"] as? NSNumber)),
                y: CGFloat(truncating: try XCTUnwrap(probe["y"] as? NSNumber))
            )
            let token = "fill-\(index)"
            _ = try await webView.evaluateJavaScript(
                EPUBReaderViewController.quickSentenceHighlightScript(
                    at: point,
                    utf16Range: 0 ..< 8,
                    requestToken: token,
                    palette: palette
                )
            )
            let spoken = try XCTUnwrap(
                ReaderSpeechHighlight(
                    utf16Range: NSRange(location: 1, length: 2),
                    totalLength: 8
                )
            )
            _ = try await webView.evaluateJavaScript(
                EPUBReaderViewController.quickSentenceSpeechHighlightScript(
                    spoken,
                    matching: token,
                    sequence: 1,
                    palette: palette
                )
            )

            let paintRaw = try await webView.evaluateJavaScript(
                """
                (() => {
                  const computed = (id) => {
                    const marker = document.getElementById(id)?.firstElementChild;
                    if (!marker) return null;
                    const style = getComputedStyle(marker);
                    return {
                      fill: style.backgroundColor,
                      border: style.borderTopColor,
                      borderWidth: style.borderTopWidth
                    };
                  };
                  // The sentence is an SVG outline (2.5.0): its path holds
                  // the paint, and the svg must keep its size and blending.
                  const outline = (id) => {
                    const shape = document.getElementById(id)?.firstElementChild;
                    const path = shape?.querySelector('path');
                    if (!shape || !path) return null;
                    const style = getComputedStyle(path);
                    const box = shape.getBoundingClientRect();
                    return {
                      fill: style.fill,
                      border: style.stroke,
                      borderWidth: style.strokeWidth,
                      blend: getComputedStyle(shape).mixBlendMode,
                      width: box.width,
                      height: box.height
                    };
                  };
                  return {
                    base: outline('jerreader-reader-quick-sentence-highlight'),
                    spoken: computed(
                      'jerreader-reader-quick-sentence-speech-highlight'
                    )
                  };
                })()
                """
            )
            let paint = try XCTUnwrap(paintRaw as? [String: Any])
            let base = try XCTUnwrap(
                paint["base"] as? [String: Any],
                "No highlight was produced under \(rootStyle)"
            )
            let spokenPaint = try XCTUnwrap(
                paint["spoken"] as? [String: Any],
                "No speech highlight was produced under \(rootStyle)"
            )

            func alpha(_ css: Any?) -> Double {
                guard let css = css as? String else { return 0 }
                let numbers = css
                    .drop { $0 != "(" }.dropFirst()
                    .prefix { $0 != ")" }
                    .split(separator: ",")
                    .compactMap {
                        Double($0.trimmingCharacters(in: .whitespaces))
                    }
                // `rgb(r, g, b)` is opaque; `rgba(r, g, b, a)` carries alpha.
                return numbers.count == 4 ? numbers[3] : (numbers.count == 3 ? 1 : 0)
            }

            XCTAssertGreaterThan(
                alpha(base["fill"]),
                0.25,
                "The selection fill was forced transparent under \(rootStyle)"
            )
            XCTAssertGreaterThan(
                alpha(spokenPaint["fill"]),
                alpha(base["fill"]),
                "The spoken span must read stronger than the selection under \(rootStyle)"
            )
            // At night ReadiumCSS also repaints every border in the text
            // colour (#808080 here, fully opaque). The outline must stay ours.
            XCTAssertNotEqual(
                base["border"] as? String,
                "rgb(128, 128, 128)",
                "The selection outline took the text colour under \(rootStyle)"
            )
            XCTAssertGreaterThan(
                alpha(base["border"]),
                0.25,
                "The selection outline lost its stroke under \(rootStyle)"
            )
            XCTAssertEqual(
                base["borderWidth"] as? String,
                "0.75px",
                "The selection outline changed its width under \(rootStyle)"
            )
            XCTAssertEqual(
                base["blend"] as? String,
                "normal",
                "The selection outline was blended with the page under \(rootStyle)"
            )
            XCTAssertGreaterThan(
                (base["width"] as? NSNumber)?.doubleValue ?? 0,
                4,
                "The page's svg rules shrank the selection under \(rootStyle)"
            )
            XCTAssertGreaterThan(
                (base["height"] as? NSNumber)?.doubleValue ?? 0,
                4,
                "The page's svg rules shrank the selection under \(rootStyle)"
            )
            XCTAssertEqual(
                spokenPaint["borderWidth"] as? String,
                "0px",
                "The spoken span must not grow an outline under \(rootStyle)"
            )
        }
    }

    func testVerticalPaginationUsesIndependentInsetsAndRelayoutsAnnotations() async throws {
        let web = WKWebView(frame: CGRect(x: 0, y: 0, width: 402, height: 652))
        let host = UIViewController()
        host.view.frame = web.bounds
        host.view.backgroundColor = .white
        host.view.addSubview(web)
        let windowScene = try XCTUnwrap(
            UIApplication.shared.connectedScenes
                .compactMap { $0 as? UIWindowScene }
                .first
        )
        let window = UIWindow(windowScene: windowScene)
        window.frame = web.bounds
        window.windowLevel = .alert + 1
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer {
            window.isHidden = true
            window.rootViewController = nil
        }

        web.loadHTMLString("""
            <!DOCTYPE html><html lang="ja" style="--USER__pageMargins:1.5"><head>
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <style>
              html { writing-mode:vertical-rl; --RS__pageGutter:20px; }
              html,body { margin:0; padding:0; box-sizing:border-box; }
              :root[style*="--USER__pageMargins"] body {
                padding:calc(var(--RS__pageGutter) * var(--USER__pageMargins)) 0 !important;
              }
            </style></head><body>文字と余白<script>
              window.draws = 0;
              window.readium = {getDecorations: () => ({items:[{}], requestLayout: () => window.draws++})};
            </script></body></html>
            """, baseURL: nil)
        for _ in 0 ..< 100 {
            if try await web.evaluateJavaScript("!!window.readium") as? Bool == true { break }
            try await Task.sleep(for: .milliseconds(15))
        }
        for inset in [8, 43] {
            _ = try await web.evaluateJavaScript(EPUBReaderViewController.verticalPaginationPolicyScript(
                enabled: true, authoritative: true, verticalInset: inset
            ))
            let raw = try await web.evaluateJavaScript("""
                (() => {
                  const s = getComputedStyle(document.body);
                  return [s.paddingTop, s.paddingBottom, s.paddingLeft, s.paddingRight, s.columnGap];
                })()
                """)
            XCTAssertEqual(raw as? [String], ["\(inset)px", "\(inset)px", "30px", "30px", "60px"])
        }
        for _ in 0 ..< 100 {
            if (try await web.evaluateJavaScript("window.draws") as? Int ?? 0) > 0 { break }
            try await Task.sleep(for: .milliseconds(15))
        }
        let draws = try await web.evaluateJavaScript("window.draws") as? Int
        XCTAssertGreaterThan(draws ?? 0, 0)
        _ = try await web.evaluateJavaScript(EPUBReaderViewController.verticalPaginationPolicyScript(
            enabled: false, authoritative: true
        ))
        let padding = try await web.evaluateJavaScript("getComputedStyle(document.body).paddingTop")
        XCTAssertEqual(padding as? String, "30px")
    }

    func testVerticalPaginationKeepsStandaloneSVGOnOnePageWithoutResizingProse() async throws {
        let script = EPUBReaderViewController.verticalPaginationPolicyScript(enabled: true, authoritative: true)
        for prose in ["", "本の本文"] {
            let configuration = WKWebViewConfiguration()
            configuration.userContentController.addUserScript(
                WKUserScript(source: script, injectionTime: .atDocumentStart, forMainFrameOnly: true)
            )
            let web = WKWebView(frame: CGRect(x: 0, y: 0, width: 390, height: 630), configuration: configuration)
            web.loadHTMLString("""
                <!DOCTYPE html><html lang="ja"><head>
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <style>
                html { writing-mode:vertical-rl; --RS__pageGutter:20px; }
                html,body { margin:0; padding:0; box-sizing:border-box; }
                </style></head><body><div>\(prose)<svg xmlns="http://www.w3.org/2000/svg"
                width="100%" height="100%" viewBox="0 0 1442 2048">
                <image width="1442" height="2048"/></svg></div></body></html>
                """, baseURL: nil)
            for _ in 0 ..< 200 {
                if try await web.evaluateJavaScript(
                    "document.readyState === 'complete' && !!document.querySelector('svg image')"
                ) as? Bool == true { break }
                try await Task.sleep(for: .milliseconds(10))
            }
            let result = try await web.evaluateJavaScript("""
                (() => {
                  const root = document.documentElement;
                  const svg = document.querySelector('svg');
                  const rect = svg.getBoundingClientRect();
                  return [root.hasAttribute('data-jerreader-illustration') ? 1 : 0,
                    root.scrollWidth - innerWidth, rect.left, innerWidth - rect.right,
                    rect.width, rect.height, svg.getClientRects().length];
                })()
                """)
            let metrics = try XCTUnwrap(result as? [Double])
            XCTAssertEqual(metrics.count, 7)
            XCTAssertEqual(metrics[0], prose.isEmpty ? 1 : 0)
            if prose.isEmpty {
                XCTAssertLessThanOrEqual(metrics[1], 1)
                XCTAssertGreaterThanOrEqual(metrics[2], -1)
                XCTAssertGreaterThanOrEqual(metrics[3], -1)
                XCTAssertGreaterThan(metrics[4], 300)
                XCTAssertGreaterThan(metrics[5], 500)
                XCTAssertEqual(metrics[6], 1)
            }
        }
    }

    func testWritingModePolicyReadsStoredModeOnlyWhenNotAuthoritative() {
        let injected = EPUBReaderViewController.writingModePolicyScript(
            forcesHorizontal: false,
            authoritative: false
        )
        let applied = EPUBReaderViewController.writingModePolicyScript(
            forcesHorizontal: true,
            authoritative: true
        )

        XCTAssertTrue(injected.contains("const authoritative = false"))
        XCTAssertTrue(applied.contains("const authoritative = true"))
        // The key name is asserted rather than a full call expression: the
        // generated source wraps those calls across lines.
        for script in [injected, applied] {
            XCTAssertTrue(script.contains("getItem("))
            XCTAssertTrue(script.contains("setItem('jerreaderReaderWritingMode', mode)"))
            XCTAssertTrue(script.contains("'jerreaderReaderWritingMode'"))
        }
    }

    func testWritingModePolicyForcesHorizontalOverPublisherVerticalCSS() async throws {
        let webView = WKWebView(frame: CGRect(x: 0, y: 0, width: 390, height: 600))
        webView.loadHTMLString(
            """
            <!doctype html><html lang="ja" class="vrtl"><head>
            <meta name="viewport" content="width=device-width">
            <style>
              .vrtl {
                -webkit-writing-mode: vertical-rl;
                -epub-writing-mode: vertical-rl;
                writing-mode: vertical-rl;
              }
              #pinned { writing-mode: vertical-rl !important; }
            </style>
            </head><body class="vrtl">
            <p id="plain" style="font-size:22px">吾輩は猫である。</p>
            <div id="pinned"><p>名前はまだ無い。</p></div>
            </body></html>
            """,
            baseURL: nil
        )
        for _ in 0 ..< 200 {
            if try await webView.evaluateJavaScript(
                "document.getElementById('pinned') !== null"
            ) as? Bool == true {
                break
            }
            try await Task.sleep(for: .milliseconds(10))
        }

        // Baseline: the publication really is vertical before the policy runs.
        let before = try await webView.evaluateJavaScript(
            """
            ({
              root: getComputedStyle(document.documentElement).writingMode,
              body: getComputedStyle(document.body).writingMode,
              pinned: getComputedStyle(document.getElementById('pinned')).writingMode
            })
            """
        ) as? [String: Any]
        XCTAssertEqual(before?["root"] as? String, "vertical-rl")
        XCTAssertEqual(before?["pinned"] as? String, "vertical-rl")

        _ = try await webView.evaluateJavaScript(
            EPUBReaderViewController.writingModePolicyScript(
                forcesHorizontal: true
            )
        )
        try await Task.sleep(for: .milliseconds(60))

        let horizontalRaw = try await webView.evaluateJavaScript(
            """
            ({
              root: getComputedStyle(document.documentElement).writingMode,
              body: getComputedStyle(document.body).writingMode,
              plain: getComputedStyle(document.getElementById('plain')).writingMode,
              pinned: getComputedStyle(document.getElementById('pinned')).writingMode,
              policy: globalThis.__jerreaderReaderWritingModePolicy
            })
            """
        )
        let horizontal = try XCTUnwrap(horizontalRaw as? [String: Any])
        XCTAssertEqual(horizontal["policy"] as? String, "horizontal")
        XCTAssertEqual(horizontal["root"] as? String, "horizontal-tb")
        XCTAssertEqual(horizontal["body"] as? String, "horizontal-tb")
        XCTAssertEqual(horizontal["plain"] as? String, "horizontal-tb")
        XCTAssertEqual(
            horizontal["pinned"] as? String,
            "horizontal-tb",
            "A publisher !important rule must not survive the switch"
        )

        // Switching back must hand the layout to the publication again, with
        // no residue from the horizontal pass.
        _ = try await webView.evaluateJavaScript(
            EPUBReaderViewController.writingModePolicyScript(
                forcesHorizontal: false
            )
        )
        try await Task.sleep(for: .milliseconds(60))

        let restoredRaw = try await webView.evaluateJavaScript(
            """
            ({
              root: getComputedStyle(document.documentElement).writingMode,
              pinned: getComputedStyle(document.getElementById('pinned')).writingMode,
              policy: globalThis.__jerreaderReaderWritingModePolicy,
              residue: document.querySelectorAll('[data-jerreader-writing-mode]').length,
              styleText: document.getElementById(
                'jerreader-reader-writing-mode-policy'
              ).textContent
            })
            """
        )
        let restored = try XCTUnwrap(restoredRaw as? [String: Any])
        XCTAssertEqual(restored["policy"] as? String, "publication")
        XCTAssertEqual(restored["root"] as? String, "vertical-rl")
        XCTAssertEqual(restored["pinned"] as? String, "vertical-rl")
        XCTAssertEqual((restored["residue"] as? NSNumber)?.intValue, 0)
        XCTAssertEqual(restored["styleText"] as? String, "")
    }

    func testWritingModePolicyIsIdempotentAndLeavesHorizontalBooksAlone() async throws {
        let webView = WKWebView(frame: CGRect(x: 0, y: 0, width: 390, height: 400))
        webView.loadHTMLString(
            """
            <!doctype html><html lang="en"><head>
            <meta name="viewport" content="width=device-width">
            </head><body><p id="text">A plain horizontal book.</p></body></html>
            """,
            baseURL: nil
        )
        for _ in 0 ..< 200 {
            if try await webView.evaluateJavaScript(
                "document.getElementById('text') !== null"
            ) as? Bool == true {
                break
            }
            try await Task.sleep(for: .milliseconds(10))
        }

        // `publication` mode must be inert: no marker attributes, no rules.
        _ = try await webView.evaluateJavaScript(
            EPUBReaderViewController.writingModePolicyScript(
                forcesHorizontal: false
            )
        )
        let inertRaw = try await webView.evaluateJavaScript(
            """
            ({
              writingMode: getComputedStyle(document.body).writingMode,
              marked: document.querySelectorAll('[data-jerreader-writing-mode]').length,
              inlineRoot: document.documentElement.getAttribute('style') || ''
            })
            """
        )
        let inert = try XCTUnwrap(inertRaw as? [String: Any])
        XCTAssertEqual(inert["writingMode"] as? String, "horizontal-tb")
        XCTAssertEqual((inert["marked"] as? NSNumber)?.intValue, 0)
        XCTAssertFalse((inert["inlineRoot"] as? String ?? "").contains("writing-mode"))

        // Repeated evaluation is what the layout pass does; it must settle
        // instead of appending another style element each time.
        for _ in 0 ..< 3 {
            _ = try await webView.evaluateJavaScript(
                EPUBReaderViewController.writingModePolicyScript(
                    forcesHorizontal: true
                )
            )
        }
        let repeatedRaw = try await webView.evaluateJavaScript(
            """
            ({
              styles: document.querySelectorAll(
                '#jerreader-reader-writing-mode-policy'
              ).length,
              writingMode: getComputedStyle(document.body).writingMode,
              policy: globalThis.__jerreaderReaderWritingModePolicy
            })
            """
        )
        let repeated = try XCTUnwrap(repeatedRaw as? [String: Any])
        XCTAssertEqual((repeated["styles"] as? NSNumber)?.intValue, 1)
        XCTAssertEqual(repeated["writingMode"] as? String, "horizontal-tb")
        XCTAssertEqual(repeated["policy"] as? String, "horizontal")
    }

    func testWritingModePolicyScriptCarriesTheRequestedModeOnly() {
        let horizontal = EPUBReaderViewController.writingModePolicyScript(
            forcesHorizontal: true
        )
        let publication = EPUBReaderViewController.writingModePolicyScript(
            forcesHorizontal: false
        )

        XCTAssertTrue(horizontal.contains("let mode = 'horizontal'"))
        XCTAssertTrue(publication.contains("let mode = 'publication'"))
        // The vendor-prefixed aliases are required: Japanese publications still
        // ship `-epub-`/`-webkit-` only declarations.
        XCTAssertTrue(horizontal.contains("-epub-writing-mode:horizontal-tb !important"))
        XCTAssertTrue(horizontal.contains("-webkit-writing-mode:horizontal-tb !important"))
        XCTAssertTrue(horizontal.contains("writing-mode:horizontal-tb !important"))
        for script in [horizontal, publication] {
            XCTAssertFalse(script.contains("vertical-rl"))
            XCTAssertFalse(script.contains("setTimeout"))
        }
    }

    func testReadingEdgeModesAndOldDisabledPreference() throws {
        let name = "edge-\(UUID())"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        XCTAssertEqual(ReaderEdgeMode.read(defaults), .blank)
        defaults.set(true, forKey: "translation.quickSentenceDisablesTapPageTurns")
        XCTAssertEqual(ReaderEdgeMode.read(defaults), .off)
        defaults.set(false, forKey: "translation.quickSentenceDisablesTapPageTurns")
        XCTAssertEqual(ReaderEdgeMode.read(defaults), .full)
        defaults.set(ReaderEdgeMode.blank.rawValue, forKey: ReaderEdgeMode.key)
        XCTAssertEqual(ReaderEdgeMode.read(defaults), .blank)
        for x in [0.0, 20, 20.1, 381.9, 382, 402] {
            let reserved = x <= 20 || x >= 382
            XCTAssertEqual(ReaderTapArbitration.isSystemEdge(x: x, width: 402), reserved)
            for mode in ReaderEdgeMode.allCases {
                for comic in [false, true] {
                    XCTAssertEqual(mode.includes(x: x, width: 402, comic: comic), !reserved && mode != .off)
                }
            }
        }
        for x in [10, 32, 70, 210, 335, 367, 392] {
            XCTAssertFalse(ReaderEdgeMode.off.includes(x: CGFloat(x), width: 402))
            XCTAssertEqual(ReaderEdgeMode.blank.includes(x: CGFloat(x), width: 402), [32, 367].contains(x))
            XCTAssertEqual(ReaderEdgeMode.full.includes(x: CGFloat(x), width: 402), [32,70,335,367].contains(x))
        }
    }

    func testFoldingChaptersWithSameNameRestoresCurrentAncestors() {
        let items = [0,1,2,0,1].enumerated().map {
            ReaderOutlineItem(title: "同名", link: Link(href: "a.xhtml#\($0.offset)"), depth: $0.element)
        }
        let folded = Set([items[0].id, items[1].id])
        XCTAssertEqual(ReaderOutlineBuilder.rows(items, collapsed: folded).map(\.id), [items[0].id, items[3].id, items[4].id])
        XCTAssertEqual(ReaderOutlineBuilder.ancestors(items, of: items[2].id), folded)
        XCTAssertEqual(ReaderOutlineBuilder.ancestors(items, of: items[4].id), [items[3].id])
    }

    func testVerticalExpandedWindowRespectsFocusAfterReflow() {
        let glyph = ReaderWindowPlacement.Rect(x: 164, y: 495, width: 17, height: 16)
        var input = ReaderWindowPlacement.Input(screenWidth: 430, screenHeight: 932,
            safe: .init(x: 0, y: 85, width: 430, height: 760), focus: glyph, selection: glyph,
            vertical: true, contentHeight: 440, headerHeight: 44, lineHeight: 22, lockedSide: .left)
        input.focus.x = 48
        let initial = ReaderWindowPlacement.place(input)
        let expanded = ReaderWindowLayout.raiseCap(initial, to: 760 * 0.82, input: input)
        XCTAssertEqual(expanded.edge, .right)
        XCTAssertEqual(expanded.frame.height, 440, accuracy: 1)
        XCTAssertGreaterThanOrEqual(expanded.frame.minX, input.focus.maxX + 12)
        XCTAssertLessThanOrEqual(expanded.frame.maxY, input.safe.maxY)
    }

    func testOutlineBuilderKeepsARealTableOfContents() {
        let outline = ReaderOutlineBuilder.build(
            tableOfContents: [
                Link(href: "text/ch1.xhtml", title: "第一章"),
                Link(
                    href: "text/ch2.xhtml",
                    title: "第二章",
                    children: [Link(href: "text/ch2.xhtml#s2", title: "第二節")]
                )
            ],
            readingOrder: [
                Link(href: "text/cover.xhtml", mediaType: .xhtml),
                Link(href: "text/ch1.xhtml", mediaType: .xhtml),
                Link(href: "text/ch2.xhtml", mediaType: .xhtml)
            ]
        )

        XCTAssertEqual(outline.map(\.title), ["第一章", "第二章", "第二節"])
        XCTAssertEqual(outline.map(\.depth), [0, 0, 1])
        XCTAssertFalse(outline.contains { $0.isGenerated })
        // A nested entry pointing at a fragment must resolve to the resource,
        // otherwise the current chapter can never be matched.
        XCTAssertEqual(outline[2].resourceKey, "text/ch2.xhtml")
    }

    func testOutlineBuilderGeneratesContentsWhenThePublicationShipsNone() {
        let outline = ReaderOutlineBuilder.build(
            tableOfContents: [],
            readingOrder: [
                Link(href: "text/part0001.html", mediaType: .html),
                Link(href: "text/part0002.html", mediaType: .html),
                Link(href: "text/afterword.html", mediaType: .html, title: "あとがき"),
                Link(href: "images/cover.jpg", mediaType: .jpeg)
            ]
        )

        // Opaque file names become positional labels; a real title is kept.
        XCTAssertEqual(outline.map(\.title), ["第 1 节", "第 2 节", "あとがき"])
        XCTAssertEqual(outline.map(\.isGenerated), [true, true, false])
        XCTAssertEqual(outline.map(\.depth), [0, 0, 0])
    }

    func testOutlineBuilderReplacesACoverOnlyTableOfContents() {
        // A one-entry NCX cannot navigate anywhere, so the reading order is the
        // more useful source even though a table of contents technically exists.
        let outline = ReaderOutlineBuilder.build(
            tableOfContents: [Link(href: "text/cover.xhtml", title: "封面")],
            readingOrder: [
                Link(href: "text/cover.xhtml", mediaType: .xhtml),
                Link(href: "text/body01.xhtml", mediaType: .xhtml),
                Link(href: "text/body02.xhtml", mediaType: .xhtml)
            ]
        )

        XCTAssertEqual(outline.count, 3)
        XCTAssertTrue(outline.allSatisfy(\.isGenerated))
    }

    func testOutlineBuilderLeavesASingleDocumentBookAlone() {
        let outline = ReaderOutlineBuilder.build(
            tableOfContents: [],
            readingOrder: [Link(href: "text/only.xhtml", mediaType: .xhtml)]
        )

        XCTAssertTrue(
            outline.isEmpty,
            "A single-document book has nothing to navigate between"
        )
    }

    func testOutlineResourceKeyIgnoresFragmentsQueriesAndLeadingSlashes() {
        XCTAssertEqual(
            ReaderOutlineItem.resourceKey(for: "/text/ch1.xhtml#anchor"),
            "text/ch1.xhtml"
        )
        XCTAssertEqual(
            ReaderOutlineItem.resourceKey(for: "text/ch1.xhtml?v=2"),
            "text/ch1.xhtml"
        )
        XCTAssertEqual(
            ReaderOutlineItem.resourceKey(for: "text/%E7%AC%AC%E4%B8%80.xhtml"),
            "text/第一.xhtml"
        )
    }

    // 2.0.1: reading time was keyed by the device's calendar, so under the
    // Japanese or Buddhist calendar the weekly report never found it.
    func testReadingActivityDayKeysAreGregorianWhateverTheDeviceCalendar() throws {
        var components = DateComponents()
        components.year = 2026; components.month = 11; components.day = 19; components.hour = 12
        let date = try XCTUnwrap(ReadingActivity.dayCalendar.date(from: components))
        XCTAssertEqual(ReadingActivity.key(date), "2026-11-19")

        var activity = ReadingActivity()
        activity.record(from: date, to: date.addingTimeInterval(600))
        activity.query(at: date)
        XCTAssertEqual(activity.days["2026-11-19"], ReadingDay(seconds: 600, queries: 1))

        // Days written before the fix come back under their Gregorian key.
        XCTAssertEqual(ReadingActivity.gregorianKey("0008-11-19"), "2026-11-19")
        XCTAssertEqual(ReadingActivity.gregorianKey("0115-11-19"), "2026-11-19")
        XCTAssertEqual(ReadingActivity.gregorianKey("2569-11-19"), "2026-11-19")
        XCTAssertEqual(ReadingActivity.gregorianKey("2026-11-19"), "2026-11-19")
        XCTAssertEqual(ReadingActivity.gregorianKey("5787-03-09"), "5787-03-09")
        let stored = try JSONEncoder().encode(ReadingActivity(days: [
            "0008-11-18": ReadingDay(seconds: 300, queries: 1),
            "2026-11-18": ReadingDay(seconds: 60, queries: 2),
            "2026-11-17": ReadingDay(seconds: 30, queries: 0),
        ]))
        let repaired = ReadingActivity.decode(stored)
        XCTAssertEqual(repaired.days, [
            "2026-11-18": ReadingDay(seconds: 360, queries: 3),
            "2026-11-17": ReadingDay(seconds: 30, queries: 0),
        ])
    }

    // 2.0.1: a PDF's last page reads (N−1)/N, so short PDFs never finished
    // and a one-page PDF never even started.
    func testPDFProgressReadsTheLastPageAsFinished() {
        XCTAssertEqual(ReaderPDFProgress.adjusted(0.9, position: 10, pageCount: 10), 1)
        XCTAssertEqual(ReaderPDFProgress.adjusted(0, position: 1, pageCount: 1), 1)
        XCTAssertEqual(ReaderPDFProgress.adjusted(0.8, position: 9, pageCount: 10), 0.8)
        XCTAssertEqual(ReaderPDFProgress.adjusted(0, position: 1, pageCount: 10), 0)
        // Not a PDF, or its page count is not known yet: left as reported.
        XCTAssertEqual(ReaderPDFProgress.adjusted(0.42, position: 7, pageCount: nil), 0.42)
        XCTAssertEqual(ReaderPDFProgress.adjusted(0.42, position: nil, pageCount: 7), 0.42)
        XCTAssertEqual(ReaderPDFProgress.adjusted(0.42, position: 3, pageCount: 0), 0.42)
    }

    // 2.0.1: every entry of a shared resource used to start where the
    // resource starts, so the "current chapter" was the last one of the file
    // — for a PDF, the last chapter of the book on every page.
    func testOutlinePositionReadsPDFPagesAndAnchors() {
        XCTAssertEqual(ReaderOutlineItem.fragment(of: "book.pdf#page=12"), "page=12")
        XCTAssertEqual(ReaderOutlineItem.fragment(of: "text/ch1.xhtml#%E7%AF%80"), "節")
        XCTAssertNil(ReaderOutlineItem.fragment(of: "text/ch1.xhtml"))
        XCTAssertNil(ReaderOutlineItem.fragment(of: "text/ch1.xhtml#"))

        XCTAssertEqual(ReaderOutlinePosition.pdfPage(fragment: "page=12"), 12)
        XCTAssertEqual(ReaderOutlinePosition.pdfPage(fragment: "zoom=2&page=3"), 3)
        XCTAssertNil(ReaderOutlinePosition.pdfPage(fragment: "page=0"))
        XCTAssertNil(ReaderOutlinePosition.pdfPage(fragment: "section-2"))
        XCTAssertNil(ReaderOutlinePosition.pdfPage(fragment: nil))

        let head = "<html><head><title>t</title></head>"
        let body = "<body><h2 id=\"s1\">一</h2>"
            + String(repeating: "あ", count: 300)
            + "<h2 id='s2'>二</h2>"
            + String(repeating: "い", count: 300)
            + "<a name=\"s3\"></a>"
            + String(repeating: "う", count: 300)
            + "</body></html>"
        let markup = Data((head + body).utf8)
        let first = ReaderOutlinePosition.fraction(ofAnchor: "s1", in: markup)
        let second = ReaderOutlinePosition.fraction(ofAnchor: "s2", in: markup)
        let third = ReaderOutlinePosition.fraction(ofAnchor: "s3", in: markup)
        XCTAssertNotNil(first)
        XCTAssertNotNil(second)
        XCTAssertNotNil(third)
        // Measured from the body, so the first heading sits at the very top.
        XCTAssertLessThan(first ?? 1, 0.02)
        XCTAssertEqual(second ?? 0, 1.0 / 3.0, accuracy: 0.03)
        XCTAssertEqual(third ?? 0, 2.0 / 3.0, accuracy: 0.03)
        XCTAssertNil(ReaderOutlinePosition.fraction(ofAnchor: "missing", in: markup))
        XCTAssertNil(ReaderOutlinePosition.fraction(ofAnchor: "s1", in: Data()))
    }

    func testOutlinePositionPicksTheEntryThePageIsIn() {
        func entry(_ title: String, _ href: String, fraction: Double?, start: Double?) -> ReaderOutlineItem {
            var item = ReaderOutlineItem(title: title, link: Link(href: href), depth: 0)
            item.resourceFraction = fraction
            item.startProgression = start
            return item
        }
        // A 100-page PDF with chapters on pages 1, 11 and 51.
        let chapters = [
            entry("序", "book.pdf#page=1", fraction: 0, start: 0),
            entry("上", "book.pdf#page=11", fraction: 0.10, start: 0.10),
            entry("下", "book.pdf#page=51", fraction: 0.50, start: 0.50)
        ]
        func current(_ progression: Double) -> String? {
            ReaderOutlinePosition.current(
                among: chapters,
                resourceProgression: progression,
                totalProgression: progression
            )?.title
        }
        XCTAssertEqual(current(0), "序")
        XCTAssertEqual(current(0.09), "序")
        XCTAssertEqual(current(0.10), "上")
        XCTAssertEqual(current(0.49), "上")
        XCTAssertEqual(current(0.50), "下")
        XCTAssertEqual(current(0.99), "下")

        // A part and its first chapter start at the same place: the more
        // specific, later entry wins.
        let nested = [
            entry("第一部", "text/p1.xhtml", fraction: 0, start: 0.2),
            entry("第一章", "text/p1.xhtml#c1", fraction: 0, start: 0.2),
            entry("第二章", "text/p1.xhtml#c2", fraction: 0.6, start: 0.26)
        ]
        XCTAssertEqual(
            ReaderOutlinePosition.current(
                among: nested, resourceProgression: 0.3, totalProgression: 0.23
            )?.title,
            "第一章"
        )
        XCTAssertEqual(
            ReaderOutlinePosition.current(
                among: nested, resourceProgression: 0.7, totalProgression: 0.27
            )?.title,
            "第二章"
        )

        // Before the positions are resolved the fractions are unknown; the
        // whole-publication figure still decides, and a page ahead of every
        // entry falls back to the first.
        let unresolved = [
            entry("甲", "text/a.xhtml#x", fraction: nil, start: 0.4),
            entry("乙", "text/a.xhtml#y", fraction: nil, start: 0.5)
        ]
        XCTAssertEqual(
            ReaderOutlinePosition.current(
                among: unresolved, resourceProgression: 0.9, totalProgression: 0.45
            )?.title,
            "甲"
        )
        XCTAssertEqual(
            ReaderOutlinePosition.current(
                among: unresolved, resourceProgression: nil, totalProgression: 0.1
            )?.title,
            "甲"
        )
        XCTAssertNil(
            ReaderOutlinePosition.current(
                among: [], resourceProgression: 0.5, totalProgression: 0.5
            )
        )
    }

    func testPublicationLayoutDetectorFindsVerticalCSSWithoutLanguageMetadata() {
        XCTAssertEqual(
            JapanesePublicationLayoutDetector.detect(
                markupSamples: [
                    "html { -epub-writing-mode: vertical-rl; }"
                ],
                languages: [],
                metadataReadingProgression: .auto
            ),
            .verticalRTL
        )
        XCTAssertEqual(
            JapanesePublicationLayoutDetector.detect(
                markupSamples: [
                    "body { writing-mode : vertical-lr !important; }"
                ],
                languages: ["en"],
                metadataReadingProgression: .ltr
            ),
            .verticalLTR
        )
        XCTAssertEqual(
            JapanesePublicationLayoutDetector.detect(
                markupSamples: [],
                languages: ["ja"],
                metadataReadingProgression: .rtl
            ),
            .verticalRTL
        )
    }

    func testReaderPreferencesSupportScrollingAndCustomBackground() {
        let preferences = EPUBReaderViewController.preferences(
            fontSize: 1,
            theme: .light,
            fontChoice: .serif,
            lineHeight: 1.4,
            paragraphSpacing: 0,
            pageMargins: 1,
            textOrientation: .horizontal,
            publicationLayout: .verticalRTL,
            readingMode: .scrolling,
            customBackgroundHex: "#102030"
        )

        XCTAssertEqual(preferences.scroll, true)
        XCTAssertEqual(preferences.readingProgression, .ltr)
        XCTAssertEqual(preferences.verticalText, false)
        XCTAssertEqual(preferences.backgroundColor?.rawValue, 0x102030)
        XCTAssertEqual(preferences.textColor?.rawValue, 0xF4F7FA)
    }

    func testReaderFontSizingUsesHalfPointStepsInsteadOfFivePercentSteps() {
        XCTAssertEqual(ReaderFontSizing.pointSize(fromScale: 1), 17)
        XCTAssertEqual(ReaderFontSizing.scale(fromPointSize: 17), 1, accuracy: 0.0001)
        XCTAssertEqual(ReaderFontSizing.pointSize(fromScale: 0.1), 12)
        XCTAssertEqual(ReaderFontSizing.pointSize(fromScale: 5), 32)
        XCTAssertEqual(ReaderFontSizing.pointSize(fromScale: 1.05), 18)

        let halfPointChange = ReaderFontSizing.scale(fromPointSize: 17.5) - 1
        XCTAssertGreaterThan(halfPointChange, 0)
        XCTAssertLessThan(halfPointChange, 0.05)
    }

    func testGlobalReaderDefaultsApplyOnlyWhenExplicitlyRequested() throws {
        let suiteName = "JerreaderTests.ReaderDefaults.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        defaults.removePersistentDomain(forName: suiteName)
        defaults.set(19.5, forKey: ReaderAppearanceDefaults.fontPointSizeKey)
        defaults.set(
            ReaderThemeChoice.dark.rawValue,
            forKey: ReaderAppearanceDefaults.themeKey
        )
        defaults.set(
            ReaderReadingMode.scrolling.rawValue,
            forKey: ReaderAppearanceDefaults.readingModeKey
        )
        defaults.set(
            ReaderFontChoice.sansSerif.rawValue,
            forKey: ReaderAppearanceDefaults.fontFamilyKey
        )
        defaults.set(1.8, forKey: ReaderAppearanceDefaults.lineHeightKey)
        defaults.set(0.7, forKey: ReaderAppearanceDefaults.paragraphSpacingKey)
        defaults.set(1.3, forKey: ReaderAppearanceDefaults.pageMarginsKey)
        defaults.set(
            "#243447",
            forKey: ReaderAppearanceDefaults.customBackgroundHexKey
        )
        defaults.set(
            "#FF55AA",
            forKey: ReaderAppearanceDefaults.customSelectionColorHexKey
        )
        defaults.set(
            ReaderTextOrientationChoice.horizontal.rawValue,
            forKey: ReaderTextOrientationDefaults.storageKey
        )

        let preferences = ReaderAppearanceDefaults.current(defaults: defaults)
        let book = BookRecord(
            title: "测试书",
            author: "作者",
            language: "ja",
            localFileName: "book.epub",
            fileFingerprint: UUID().uuidString
        )
        XCTAssertEqual(book.readerFontSize, 1)

        ReaderAppearanceDefaults.apply(preferences, to: book)

        XCTAssertEqual(book.readerFontSize, 19.5 / 17, accuracy: 0.0001)
        XCTAssertEqual(book.readerTheme, ReaderThemeChoice.dark.rawValue)
        XCTAssertTrue(book.readerScrollEnabled)
        XCTAssertEqual(book.readerCustomBackgroundHex, "#243447")
        XCTAssertEqual(book.readerCustomSelectionColorHex, "#FF55AA")
        XCTAssertEqual(
            book.readerTextOrientation,
            ReaderTextOrientationChoice.horizontal.rawValue
        )
    }

    func testAppThemeColorChoicePersistsAndFallsBackSafely() throws {
        let suiteName = "JerreaderTests.AppTheme.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        defaults.removePersistentDomain(forName: suiteName)

        XCTAssertEqual(JerreaderThemePreferences.current(defaults: defaults), .native)
        defaults.set(
            JerreaderThemeColorChoice.berry.rawValue,
            forKey: JerreaderThemePreferences.storageKey
        )
        XCTAssertEqual(JerreaderThemePreferences.current(defaults: defaults), .berry)
        defaults.set("not-a-theme", forKey: JerreaderThemePreferences.storageKey)
        XCTAssertEqual(JerreaderThemePreferences.current(defaults: defaults), .native)

        // 2.0.1: three more colours, appended so the five stored names keep
        // their meaning. Android lists the same eight in the same order.
        XCTAssertEqual(
            JerreaderThemeColorChoice.allCases.map(\.rawValue),
            ["ocean", "forest", "wisteria", "amber", "berry", "teal", "terracotta", "graphite", "native"]
        )
        XCTAssertEqual(
            JerreaderThemeColorChoice.allCases.map(\.title),
            ["玻璃书店", "老图书馆", "紫藤花廊", "老图书馆", "紫藤花廊", "玻璃书店", "老图书馆", "清水展厅", "原生"]
        )
        defaults.set(
            JerreaderThemeColorChoice.graphite.rawValue,
            forKey: JerreaderThemePreferences.storageKey
        )
        XCTAssertEqual(JerreaderThemePreferences.current(defaults: defaults), .graphite)
        defaults.set("native", forKey: JerreaderThemePreferences.storageKey)
        XCTAssertEqual(JerreaderThemePreferences.current(defaults: defaults), .native)
    }

    func testAppearanceModeDefaultsToTheSystemAndFallsBackSafely() throws {
        let suiteName = "JerreaderTests.AppearanceMode.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        defaults.removePersistentDomain(forName: suiteName)

        XCTAssertEqual(JerreaderThemePreferences.appearanceMode(defaults: defaults), .system)
        for mode in JerreaderAppearanceMode.allCases {
            defaults.set(mode.rawValue, forKey: JerreaderThemePreferences.appearanceModeKey)
            XCTAssertEqual(JerreaderThemePreferences.appearanceMode(defaults: defaults), mode)
        }
        defaults.set("sepia", forKey: JerreaderThemePreferences.appearanceModeKey)
        XCTAssertEqual(JerreaderThemePreferences.appearanceMode(defaults: defaults), .system)

        // The raw values Android stores, and what each asks of a window.
        XCTAssertEqual(JerreaderAppearanceMode.allCases.map(\.rawValue), ["system", "light", "dark"])
        XCTAssertEqual(JerreaderAppearanceMode.allCases.map(\.title), ["跟随系统", "浅色", "深色"])
        XCTAssertEqual(JerreaderAppearanceMode.system.interfaceStyle, .unspecified)
        XCTAssertEqual(JerreaderAppearanceMode.light.interfaceStyle, .light)
        XCTAssertEqual(JerreaderAppearanceMode.dark.interfaceStyle, .dark)
    }

    func testSelectionPalettesAdaptToThemeAndCustomColors() {
        let light = ReaderSelectionVisualStyle.palette(
            theme: .light,
            customBackgroundHex: "",
            customSelectionColorHex: ""
        )
        let sepia = ReaderSelectionVisualStyle.palette(
            theme: .sepia,
            customBackgroundHex: "",
            customSelectionColorHex: ""
        )
        let dark = ReaderSelectionVisualStyle.palette(
            theme: .dark,
            customBackgroundHex: "",
            customSelectionColorHex: ""
        )
        let custom = ReaderSelectionVisualStyle.palette(
            theme: .light,
            customBackgroundHex: "#18202A",
            customSelectionColorHex: "#FF55AA"
        )

        XCTAssertNotEqual(light.fill.cgColor.components, sepia.fill.cgColor.components)
        XCTAssertNotEqual(light.fill.cgColor.components, dark.fill.cgColor.components)
        XCTAssertGreaterThan(dark.fill.cgColor.alpha, light.fill.cgColor.alpha)
        var red: CGFloat = 0
        var green: CGFloat = 0
        var blue: CGFloat = 0
        var alpha: CGFloat = 0
        XCTAssertTrue(
            custom.fill.getRed(
                &red,
                green: &green,
                blue: &blue,
                alpha: &alpha
            )
        )
        XCTAssertGreaterThan(red, blue)
        XCTAssertGreaterThan(red, green)
        XCTAssertGreaterThan(alpha, 0.3)
    }

    func testReaderModelPersistsASelectedHalfPointFontSize() throws {
        let (model, container, book) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }

        model.updateFontPointSize(17.5)

        XCTAssertEqual(model.fontPointSize, 17.5, accuracy: 0.0001)
        XCTAssertEqual(
            book.readerFontSize,
            ReaderFontSizing.scale(fromPointSize: 17.5),
            accuracy: 0.0001
        )
    }

    func testStandardLayoutKeepsBarsThroughContentTapsAndTranslations() throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }

        model.setLayoutMode(.immersive)
        model.setLayoutMode(.standard)
        XCTAssertEqual(model.layoutMode, .standard)
        XCTAssertTrue(model.isChromeVisible)

        model.handleContentTap()
        XCTAssertTrue(model.isChromeVisible)
        model.handleContentTap()
        XCTAssertTrue(model.isChromeVisible)

        // A translation asks for the bars to go; the standard layout keeps them.
        model.controlsVisible = false
        XCTAssertTrue(model.isChromeVisible)
    }

    func testImmersiveLayoutStartsHiddenTogglesOnTapAndAutoHides() async throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }
        model.chromeAutoHideDelay = .milliseconds(40)

        model.setLayoutMode(.immersive)
        XCTAssertFalse(model.isChromeVisible)

        model.handleContentTap()
        XCTAssertTrue(model.isChromeVisible)
        model.handleContentTap()
        XCTAssertFalse(model.isChromeVisible)

        model.handleContentTap()
        XCTAssertTrue(model.isChromeVisible)
        try await Task.sleep(for: .milliseconds(200))
        XCTAssertFalse(model.isChromeVisible, "the bars hide again on their own")

        // Dragging the progress slider holds the bars until the finger lifts.
        model.handleContentTap()
        model.setChromeAutoHideSuspended(true)
        try await Task.sleep(for: .milliseconds(200))
        XCTAssertTrue(model.isChromeVisible)
        model.setChromeAutoHideSuspended(false)
        try await Task.sleep(for: .milliseconds(200))
        XCTAssertFalse(model.isChromeVisible)

        model.setLayoutMode(.standard)
        XCTAssertTrue(model.isChromeVisible)
    }

    func testReaderLayoutModeDefaultsToStandardAndReadsStoredValue() throws {
        let suiteName = "JerreaderTests.layout.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }

        XCTAssertEqual(ReaderInterfaceDefaults.layoutMode(defaults: defaults), .standard)
        defaults.set("immersive", forKey: ReaderInterfaceDefaults.layoutModeKey)
        XCTAssertEqual(ReaderInterfaceDefaults.layoutMode(defaults: defaults), .immersive)
        defaults.set("unknown", forKey: ReaderInterfaceDefaults.layoutModeKey)
        XCTAssertEqual(ReaderInterfaceDefaults.layoutMode(defaults: defaults), .standard)
        XCTAssertEqual(ReaderLayoutMode.allCases.map(\.title), ["标准", "沉浸"])
    }

    /// 上下边距 (2.0.1). An untouched setting must reproduce 2.0.0's 14pt gap
    /// exactly, so the update moves nobody's page.
    func testVerticalMarginsDefaultToTheShippedGapAndClampStoredValues() throws {
        let suiteName = "JerreaderTests.verticalMargins.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }

        XCTAssertEqual(ReaderInterfaceDefaults.verticalMargins(defaults: defaults), 1)
        XCTAssertEqual(
            ReaderInterfaceDefaults.pageEdgeInset(verticalMargins: 1),
            ReaderInterfaceDefaults.contentEdgeInset
        )
        XCTAssertEqual(ReaderInterfaceDefaults.pageEdgeInset(verticalMargins: 0), 0)
        XCTAssertEqual(ReaderInterfaceDefaults.pageEdgeInset(verticalMargins: 2.5), 35)
        XCTAssertEqual(ReaderInterfaceDefaults.pageEdgeInset(verticalMargins: 4), 56)

        defaults.set(2.5, forKey: ReaderInterfaceDefaults.verticalMarginsKey)
        XCTAssertEqual(ReaderInterfaceDefaults.verticalMargins(defaults: defaults), 2.5)
        defaults.set(-3.0, forKey: ReaderInterfaceDefaults.verticalMarginsKey)
        XCTAssertEqual(ReaderInterfaceDefaults.verticalMargins(defaults: defaults), 0)
        defaults.set(99.0, forKey: ReaderInterfaceDefaults.verticalMarginsKey)
        XCTAssertEqual(ReaderInterfaceDefaults.verticalMargins(defaults: defaults), 4)
        defaults.set(Double.nan, forKey: ReaderInterfaceDefaults.verticalMarginsKey)
        XCTAssertEqual(ReaderInterfaceDefaults.verticalMargins(defaults: defaults), 1)
        XCTAssertEqual(
            [0.0, 0.7, 0.8, 1.0, 1.5, 1.6, 4.0].map(ReaderInterfaceDefaults.verticalMarginsLabel),
            ["窄", "窄", "标准", "标准", "标准", "宽", "宽"]
        )
    }

    func testQuickTranslationIndicatorAutoHidesWithoutDisablingPointTranslation() async throws {
        let timing = ReaderQuickTranslationIndicatorTiming(
            autoExitDelay: .milliseconds(20)
        )
        let (model, container, _) = try makeReaderModel(
            quickTranslationIndicatorTiming: timing
        )
        defer { withExtendedLifetime(container) {} }

        XCTAssertTrue(model.isQuickSentenceTranslationEnabled)
        XCTAssertTrue(model.translationSettings.quickSentenceTranslationEnabled)

        model.quickTranslationIndicatorDidAppear()
        try await Task.sleep(for: .milliseconds(80))

        XCTAssertTrue(model.isQuickSentenceTranslationEnabled)
        XCTAssertTrue(model.translationSettings.quickSentenceTranslationEnabled)
        XCTAssertFalse(model.isQuickTranslationIndicatorVisible)
    }

    func testQuickTranslationIndicatorCancellationKeepsModeActive() async throws {
        let timing = ReaderQuickTranslationIndicatorTiming(
            autoExitDelay: .milliseconds(20)
        )
        let (model, container, _) = try makeReaderModel(
            quickTranslationIndicatorTiming: timing
        )
        defer { withExtendedLifetime(container) {} }

        model.quickTranslationIndicatorDidAppear()
        model.quickTranslationIndicatorDidDisappear()
        try await Task.sleep(for: .milliseconds(80))

        XCTAssertTrue(model.isQuickSentenceTranslationEnabled)
        XCTAssertTrue(model.isQuickTranslationIndicatorVisible)
    }

    func testBookWithoutLanguageMetadataCanPersistHorizontalOverride() throws {
        let (model, container, book) = try makeReaderModel(bookLanguage: nil)
        defer { withExtendedLifetime(container) {} }

        XCTAssertTrue(model.isReflowableBook)
        model.updateTextOrientation(.horizontal)

        XCTAssertEqual(model.textOrientation, .horizontal)
        XCTAssertEqual(book.readerTextOrientation, ReaderTextOrientationChoice.horizontal.rawValue)
    }

    func testThreeLayerSelectionKeepsInitialLongPressSmart() throws {
        var resolver = ReaderSelectionIntentResolver()

        let resolution = try XCTUnwrap(
            resolver.resolve(
                highlight: "ead",
                before: "Please r",
                after: " this book. Then rest."
            )
        )

        XCTAssertEqual(resolution.text, "read")
        XCTAssertEqual(resolution.trigger, .smartSelection)
    }

    func testThreeLayerSelectionUsesExactTextAfterHandleAdjustment() throws {
        var resolver = ReaderSelectionIntentResolver()
        _ = resolver.resolve(
            highlight: "light",
            before: "Intro. The evening ",
            after: " faded behind the hills. Another sentence."
        )

        let adjusted = try XCTUnwrap(
            resolver.resolve(
                highlight: "light faded",
                before: "Intro. The evening ",
                after: " behind the hills. Another sentence."
            )
        )

        XCTAssertEqual(adjusted.text, "light faded")
        XCTAssertEqual(adjusted.trigger, .preciseSelection)
    }

    func testThreeLayerSelectionResetRestoresSmartSelection() throws {
        var resolver = ReaderSelectionIntentResolver()
        _ = resolver.resolve(
            highlight: "light",
            before: "Intro. The evening ",
            after: " faded behind the hills. Another sentence."
        )
        _ = resolver.resolve(
            highlight: "light faded",
            before: "Intro. The evening ",
            after: " behind the hills. Another sentence."
        )

        resolver.reset()
        let restarted = try XCTUnwrap(
            resolver.resolve(
                highlight: "light faded",
                before: "Intro. The evening ",
                after: " behind the hills. Another sentence."
            )
        )

        XCTAssertEqual(restarted.text, "The evening light faded behind the hills.")
        XCTAssertEqual(restarted.trigger, .smartSelection)
    }

    func testThreeLayerSelectionStaysExactAfterFallbackDelivery() throws {
        var resolver = ReaderSelectionIntentResolver()
        // The long-press fallback delivered "light" exactly; the handle drag
        // that follows must not be completed to the whole sentence.
        resolver.markPrecise(after: "light")

        let adjusted = try XCTUnwrap(
            resolver.resolve(
                highlight: "light faded",
                before: "Intro. The evening ",
                after: " behind the hills. Another sentence."
            )
        )

        XCTAssertEqual(adjusted.text, "light faded")
        XCTAssertEqual(adjusted.trigger, .preciseSelection)
    }

    func testQuickSentenceSegmentationHandlesEnglishAbbreviations() throws {
        let paragraph = "Dr. Smith looked up. The evening sky was clear! He smiled."
        let offset = (paragraph as NSString).range(of: "sky").location
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: offset,
                language: .english
            )
        )

        XCTAssertEqual(segment.text, "The evening sky was clear!")
        XCTAssertEqual(segment.contextText, paragraph)
    }

    func testShortTapWordSegmentationReturnsWholeEnglishWordWithSentence() throws {
        let paragraph = "Dr. Smith looked up. The evening sky was clear! He smiled."
        let offset = (paragraph as NSString).range(of: "evening").location + 3
        let segment = try XCTUnwrap(
            ReaderWordSegmenter.word(
                in: paragraph,
                utf16Offset: offset,
                language: .english
            )
        )

        XCTAssertEqual(segment.text, "evening")
        XCTAssertEqual(segment.contextText, "The evening sky was clear!")
        XCTAssertEqual(
            segment.utf16Range,
            (paragraph as NSString).range(of: "evening").location
                ..< NSMaxRange((paragraph as NSString).range(of: "evening"))
        )
    }

    func testShortTapWordSegmentationIgnoresNumbersAndBlankText() {
        let paragraph = "It rose 3.14 percent."
        let offset = (paragraph as NSString).range(of: "3.14").location + 1
        XCTAssertNil(ReaderWordSegmenter.word(in: paragraph, utf16Offset: offset, language: .english))
        XCTAssertNil(ReaderWordSegmenter.word(in: "   ", utf16Offset: 1, language: .english))
    }

    func testShortTapWordSegmentationJoinsJapaneseInflection() throws {
        let paragraph = "彼はパンを食べました。"
        for probe in ["食", "まし"] {
            let offset = (paragraph as NSString).range(of: probe).location
            let segment = try XCTUnwrap(
                ReaderWordSegmenter.word(
                    in: paragraph,
                    utf16Offset: offset,
                    language: .japanese
                ),
                probe
            )
            XCTAssertEqual(segment.text, "食べました", probe)
            XCTAssertEqual(segment.contextText, paragraph, probe)
        }
    }

    func testShortTapGivesAKanjiWordTheTokenizerCutsWhole() throws {
        // NLTokenizer gives 図書|館; the dictionary has the word whole.
        XCTAssertNotNil(TapWordService.shared.segmenter(waiting: 20))
        let paragraph = "駅前の小さな図書館へ向かった。"
        for probe in ["図", "書", "館"] {
            let offset = (paragraph as NSString).range(of: probe).location
            let segment = try XCTUnwrap(
                ReaderWordSegmenter.word(in: paragraph, utf16Offset: offset, language: .japanese), probe
            )
            XCTAssertEqual(segment.text, "図書館", probe)
        }
    }

    func testShortTapWordSegmentationDoesNotJoinNegationOntoNoun() throws {
        let paragraph = "それは問題ない。"
        let offset = (paragraph as NSString).range(of: "問題").location
        let segment = try XCTUnwrap(
            ReaderWordSegmenter.word(
                in: paragraph,
                utf16Offset: offset,
                language: .japanese
            )
        )
        XCTAssertEqual(segment.text, "問題")
    }

    func testShortTapWordSegmentationKeepsPrefixesAndParticlesOffTheWordBefore() throws {
        // The tokenizer gives 昨日|お|茶|を and 昨日|ご飯|を: neither お, を nor
        // ご飯 is okurigana of 昨日. A tap on a prefix, or on the kanji after
        // it, means the word the prefix starts (お茶, お母さん).
        // It keeps okurigana with its verb (行か|ない, 泳が|ない), so a lone が,
        // に, で or と after a noun is a particle, and takes no inflection.
        // Whichever glyph of a word is tapped, the word is the same.
        let cases: [(paragraph: String, probe: String, word: String)] = [
            ("昨日お茶を飲んだ。", "お", "お茶"),
            ("昨日お茶を飲んだ。", "茶", "お茶"),
            ("昨日お茶を飲んだ。", "を", "を"),
            ("昨日お茶を飲んだ。", "飲", "飲んだ"),
            ("昨日お茶を飲んだ。", "だ", "飲んだ"),
            ("昨日ご飯を食べました。", "ご", "ご飯"),
            ("昨日ご飯を食べました。", "を", "を"),
            ("彼はパンを食べました。", "た", "食べました"),
            ("お母さんが来た。", "お", "お母さん"),
            ("お母さんが来た。", "母", "お母さん"),
            ("彼は来た。", "来", "来た"),
            ("本を読んでいた。", "読", "読んでいた"),
            ("本を読んでいた。", "で", "読んでいた"),
            ("食べませんでした。", "で", "食べませんでした"),
            ("行かなかった。", "た", "行かなかった"),
            ("死にたい。", "死", "死にたい"),
            ("話していました。", "い", "話していました"),
            ("日本は美しい。", "は", "は"),
            ("それはない。", "は", "は"),
            ("それはない。", "ない", "ない"),
            ("猫が好きだ。", "が", "が"),
            ("彼は来た。", "た", "来た"),
            ("お金がない。", "お", "お金"),
            ("時間がない。", "が", "が"),
            ("時間がない。", "ない", "ない"),
            ("家にいる。", "に", "に"),
            ("学生である。", "で", "で"),
            ("友達といる。", "と", "と"),
            ("何かある。", "か", "何か"),
            ("本かもしれない。", "か", "か"),
            ("雨でした。", "た", "でした"),
            ("夜だ。", "だ", "だ"),
            ("行かない。", "か", "行かない"),
            ("泳がない。", "が", "泳がない"),
        ]
        for item in cases {
            let label = "\(item.paragraph) \(item.probe)"
            let offset = (item.paragraph as NSString).range(of: item.probe).location
            let segment = try XCTUnwrap(
                ReaderWordSegmenter.word(
                    in: item.paragraph,
                    utf16Offset: offset,
                    language: .japanese
                ),
                label
            )
            XCTAssertEqual(segment.text, item.word, label)
        }
    }

    func testJapaneseWordBoundsReadWebViewStyleTokensAsWholeWords() {
        // Android's WebView splits words more finely than NLTokenizer
        // (食|べ|ま|した, 上|が|っ|た), and its short tap uses the same rules:
        // any token of a word gives the whole word, and particles stay apart.
        let cases: [(tokens: String, words: String)] = [
            ("彼|は|パン|を|食|べ|ま|した", "彼|は|パン|を|食べました|食べました|食べました|食べました"),
            ("食|べ|ま|せん|で|した", "食べませんでした|食べませんでした|食べませんでした|食べませんでした|食べませんでした|食べませんでした"),
            ("上|が|っ|た", "上がった|上がった|上がった|上がった"),
            ("美|しか|っ|た", "美しかった|美しかった|美しかった|美しかった"),
            ("下|が|ら|ない", "下がらない|下がらない|下がらない|下がらない"),
            ("本|を|読|んで|い|た", "本|を|読んでいた|読んでいた|読んでいた|読んでいた"),
            ("時間|が|ない", "時間|が|ない"),
            ("雨|で|した", "雨|でした|でした"),
            ("死|に|たい", "死にたい|死にたい|死にたい"),
            ("行|か|なか|っ|た", "行かなかった|行かなかった|行かなかった|行かなかった|行かなかった"),
            ("昨日|ご|飯|を", "昨日|ご飯|ご飯|を"),
            ("走|って|帰|っ|た", "走って|走って|帰った|帰った|帰った"),
            ("話|し|てい|ま|した", "話していました|話していました|話していました|話していました|話していました"),
        ]
        for item in cases {
            let tokens = item.tokens.split(separator: "|").map(String.init)
            let words = item.words.split(separator: "|").map(String.init)
            XCTAssertEqual(tokens.count, words.count, item.tokens)
            let paragraph = tokens.joined()
            var ranges: [Range<String.Index>] = []
            var lower = paragraph.startIndex
            for token in tokens {
                let upper = paragraph.index(lower, offsetBy: token.count)
                ranges.append(lower ..< upper)
                lower = upper
            }
            for (tapped, word) in words.enumerated() {
                let bounds = ReaderWordSegmenter.japaneseWordBounds(in: paragraph, tokens: ranges, tapped: tapped)
                XCTAssertEqual(String(paragraph[bounds]), word, "\(item.tokens) \(tokens[tapped])")
            }
        }
    }

    func testRepairedJapaneseTokensGiveWholeWordsFromEitherTokenizer() {
        // 2.1.0: the words NLTokenizer (iOS) and ICU (Android's WebView, words
        // only) give for these phrases, and the word each glyph gives once
        // the tokens are repaired. Android runs the same rules in JavaScript.
        let cases: [(tokens: String, words: String)] = [
            ("ご注意|くだ|さい",
             "ご注意|ご注意|ご注意|ください|ください|ください|ください"),
            ("ご|注意|ください",
             "ご注意|ご注意|ご注意|ください|ください|ください|ください"),
            ("おい|し|そうですね",
             "おいし|おいし|おいし|そう|そう|です|です|ね"),
            ("おいし|そう|です|ね",
             "おいし|おいし|おいし|そう|そう|です|です|ね"),
            ("悲|し|そうだ",
             "悲し|悲し|そう|そう|だ"),
            ("帰|ったらしい",
             "帰った|帰った|帰った|らしい|らしい|らしい"),
            ("帰っ|た|らしい",
             "帰った|帰った|帰った|らしい|らしい|らしい"),
            ("本|を|読|んじゃ|っ|た",
             "本|を|読ん|読ん|じゃった|じゃった|じゃった|じゃった"),
            ("本|を|読ん|じゃっ|た",
             "本|を|読ん|読ん|じゃった|じゃった|じゃった|じゃった"),
            ("彼|は|振り|返|っ|た",
             "彼|は|振り返った|振り返った|振り返った|振り返った|振り返った"),
            ("彼|は|振り返っ|た",
             "彼|は|振り返った|振り返った|振り返った|振り返った|振り返った"),
            ("立ち|止まり|振り|返|っ|た",
             "立ち止まり|立ち止まり|立ち止まり|立ち止まり|立ち止まり|振り返った|振り返った|振り返った|振り返った|振り返った"),
            ("すみません|で|した",
             "すみませんでした|すみませんでした|すみませんでした|すみませんでした|すみませんでした|すみませんでした|すみませんでした|すみませんでした"),
            ("すみ|ませ|ん|でし|た",
             "すみませんでした|すみませんでした|すみませんでした|すみませんでした|すみませんでした|すみませんでした|すみませんでした|すみませんでした"),
            ("ご|ちそう|さま",
             "ごちそうさま|ごちそうさま|ごちそうさま|ごちそうさま|ごちそうさま|ごちそうさま"),
            ("お|めでとう",
             "おめでとう|おめでとう|おめでとう|おめでとう|おめでとう"),
            ("そうですね",
             "そう|そう|です|です|ね"),
            ("よ|さ|そうだ",
             "よさ|よさ|そう|そう|だ"),
            ("行く|ことに|した",
             "行く|行く|こと|こと|に|した|した"),
            ("行く|こと|に|し|た",
             "行く|行く|こと|こと|に|した|した"),
            ("も|しそう|なら",
             "もし|もし|そう|そう|なら|なら"),
            ("雨|が|降り|出|した",
             "雨|が|降り出した|降り出した|降り出した|降り出した|降り出した"),
            ("雨|が|降り|出し|た",
             "雨|が|降り出した|降り出した|降り出した|降り出した|降り出した"),
        ]
        for item in cases {
            let tokens = item.tokens.split(separator: "|").map(String.init)
            let words = item.words.split(separator: "|").map(String.init)
            let paragraph = tokens.joined()
            guard paragraph.count == words.count else {
                XCTFail("\(item.tokens): \(words.count) words for \(paragraph.count) glyphs"); continue
            }
            var ranges: [Range<String.Index>] = []
            var lower = paragraph.startIndex
            for token in tokens {
                let upper = paragraph.index(lower, offsetBy: token.count)
                ranges.append(lower ..< upper)
                lower = upper
            }
            let repaired = ReaderWordSegmenter.repairedJapaneseTokens(in: paragraph, tokens: ranges)
            for (offset, glyph) in paragraph.indices.enumerated() {
                guard let tapped = repaired.firstIndex(where: { $0.contains(glyph) }) else {
                    XCTFail("\(item.tokens): no token holds glyph \(offset)"); continue
                }
                let bounds = ReaderWordSegmenter.japaneseWordBounds(in: paragraph, tokens: repaired, tapped: tapped)
                XCTAssertEqual(String(paragraph[bounds]), words[offset], "\(item.tokens) glyph \(offset)")
            }
        }
    }

    func testShortTapGivesAndroidsWordForEveryGlyphOfTheSharedParagraph() throws {
        // 2.1.0: Android's ReaderWordLookupTest taps every glyph of this
        // paragraph in a WebView and expects these same words.
        let paragraph = "ご注意ください　おいしそうですね　悲しそうだ　帰ったらしい　本を読んじゃった　彼は振り返った　"
            + "すみませんでした　よさそうだ　行くことにした　もしそうなら行く　雨が降り出した　そうですね"
        let expected = [
            "ご注意|ご注意|ご注意|ください|ください|ください|ください",
            "おいし|おいし|おいし|そう|そう|です|です|ね",
            "悲し|悲し|そう|そう|だ",
            "帰った|帰った|帰った|らしい|らしい|らしい",
            "本|を|読ん|読ん|じゃった|じゃった|じゃった|じゃった",
            "彼|は|振り返った|振り返った|振り返った|振り返った|振り返った",
            "すみませんでした|すみませんでした|すみませんでした|すみませんでした|すみませんでした|すみませんでした|すみませんでした|すみませんでした",
            "よさ|よさ|そう|そう|だ",
            "行く|行く|こと|こと|に|した|した",
            "もし|もし|そう|そう|なら|なら|行く|行く",
            "雨|が|降り出した|降り出した|降り出した|降り出した|降り出した",
            "そう|そう|です|です|ね",
        ].flatMap { $0.split(separator: "|").map(String.init) }
        var picked: [String] = []
        for (offset, glyph) in paragraph.utf16.enumerated() where glyph != 0x3000 {
            let segment = try XCTUnwrap(
                ReaderWordSegmenter.word(in: paragraph, utf16Offset: offset, language: .japanese),
                "glyph \(offset)"
            )
            picked.append(segment.text)
        }
        XCTAssertEqual(picked, expected)
    }

    /// 2.5.0 §2: …… ―― and ー are not sentence ends, so the marks put back
    /// in comic and scanned-PDF readings do not cut a sentence (Android
    /// `keepsEllipsesDashesAndLongVowelsInsideTheSentence`).
    func testQuickSentenceSegmentationKeepsEllipsesDashesAndLongVowels() throws {
        let cases: [(String, String, String, LanguageCode)] = [
            ("そんな……まさか。次の文。", "まさか", "そんな……まさか。", .japanese),
            ("そんな……。次の文。", "そんな", "そんな……。", .japanese),
            ("彼は――いや、私は行く。次の文。", "いや", "彼は――いや、私は行く。", .japanese),
            ("コーヒーを飲む。次の文。", "コーヒー", "コーヒーを飲む。", .japanese),
            ("すごーい！次の文。", "すごーい", "すごーい！", .japanese),
            ("あ……あの……ちょっと。次の文。", "あの", "あ……あの……ちょっと。", .japanese),
            ("待って...まだ。次の文。", "まだ", "待って...まだ。", .japanese),
            ("他说……我不知道——真的。下一句。", "我不知道", "他说……我不知道——真的。", .simplifiedChinese),
        ]
        for (paragraph, target, expected, language) in cases {
            let segment = try XCTUnwrap(
                ReaderSentenceSegmenter.sentence(
                    in: paragraph,
                    utf16Offset: (paragraph as NSString).range(of: target).location,
                    language: language
                ),
                target
            )
            XCTAssertEqual(segment.text, expected, target)
        }
    }

    func testQuickSentenceSegmentationKeepsEnglishTitleWithFirstSentence() throws {
        let paragraph = "Dr. Smith looked up. The evening sky was clear."
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "Smith").location,
                language: .english
            )
        )

        XCTAssertEqual(segment.text, "Dr. Smith looked up.")
    }

    func testQuickSentenceSegmentationKeepsInitialismDecimalAndClosingQuote() throws {
        let paragraph = #"She said, “The U.S. market rose 3.14 percent.” Investors agreed."#
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "market").location,
                language: .english
            )
        )

        XCTAssertEqual(segment.text, #"She said, “The U.S. market rose 3.14 percent.”"#)
    }

    func testQuickSentenceSegmentationKeepsEnglishPersonalInitialsTogether() throws {
        let paragraph = "She met J. K. Rowling yesterday. They spoke for an hour."
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "Rowling").location,
                language: .english
            )
        )

        XCTAssertEqual(segment.text, "She met J. K. Rowling yesterday.")
    }

    func testQuickSentenceSegmentationCanEndAfterEnglishInitialism() throws {
        let paragraph = "He lives in the U.S. He moved there last year."
        let secondHe = (paragraph as NSString).range(
            of: "He",
            options: [],
            range: NSRange(location: 1, length: (paragraph as NSString).length - 1)
        ).location
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: secondHe,
                language: .english
            )
        )

        XCTAssertEqual(segment.text, "He moved there last year.")
    }

    func testQuickSentenceSegmentationKeepsInitialismBeforeProperNoun() throws {
        let paragraph = "He joined the U.S. Army last year. Then he left."
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "Army").location,
                language: .english
            )
        )

        XCTAssertEqual(segment.text, "He joined the U.S. Army last year.")
    }

    func testQuickSentenceSegmentationDoesNotSplitPauseEllipsis() throws {
        let paragraph = "Wait... what happened? Nobody knew."
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "what").location,
                language: .english
            )
        )

        XCTAssertEqual(segment.text, "Wait... what happened?")
    }

    func testQuickSentenceSegmentationDoesNotMergeSectionLetterWithNextSentence() throws {
        let paragraph = "We chose plan B. Then we left."
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "Then").location,
                language: .english
            )
        )

        XCTAssertEqual(segment.text, "Then we left.")
    }

    func testQuickSentenceSegmentationKeepsNumberAbbreviationWithValue() throws {
        let paragraph = "No. 5 was missing. We searched every room."
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "missing").location,
                language: .english
            )
        )

        XCTAssertEqual(segment.text, "No. 5 was missing.")
    }

    func testQuickSentenceSegmentationTreatsSourceLineWrapAsWhitespace() throws {
        let paragraph = "The evening light\nfaded behind the hills. Another sentence."
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "faded").location,
                language: .english
            )
        )

        XCTAssertEqual(segment.text, "The evening light faded behind the hills.")
        XCTAssertEqual(
            segment.utf16Range,
            0 ..< ("The evening light\nfaded behind the hills." as NSString).length
        )
    }

    /// The same English tap targets as Android's `ReaderEnglishSentenceTest`
    /// (2.1.0): titles, initials, ellipses and sentences inside long
    /// quotations. Each case taps the target word and the first, middle and
    /// last character of the expected sentence. The two long passages are
    /// public-domain text from Project Gutenberg (Stevenson; Wilde), shortened.
    func testEnglishSentenceTapTargetsMatchAndroid() {
        let enfield = [
            "“I see you feel as I do,” said Mr. Enfield. “Yes, it’s a bad story. For my man ",
            "was a fellow that nobody could have to do with, a really damnable man; and the ",
            "person that drew the cheque is the very pink of the proprieties, celebrated ",
            "too, and (what makes it worse) one of your fellows who do what they call good. ",
            "Blackmail, I suppose.”"
        ].joined()
        let wotton = [
            "“Not send it anywhere? My dear fellow, why? Have you any reason? What odd chaps ",
            "you painters are! You do anything in the world to gain a reputation. As soon as ",
            "you have one, you seem to want to throw it away. It is silly of you, for there ",
            "is only one thing in the world worse than being talked about, and that is not ",
            "being talked about. A portrait like this would set you far above all the young ",
            "men in England.”"
        ].joined()
        let lastClosingQuote = "<last closing quote>"
        let cases: [(text: String, target: String, expected: String)] = [
            // titleBeforeANameDoesNotEndTheSentence
            ("Mr. Bennet was odd. His wife was not.", "Bennet",
             "Mr. Bennet was odd."),
            // sentenceAfterATitledNameStartsAfterItsPeriod
            ("Mr. Bennet was odd. His wife was not.", "wife",
             "His wife was not."),
            // pronounIBeforeAPeriodStillEndsTheSentence
            ("I said so, and so did I. He laughed.", "laughed",
             "He laughed."),
            // pronounIBeforeAPeriodKeepsItsOwnSentence
            ("I said so, and so did I. He laughed.", "said",
             "I said so, and so did I."),
            // initialismEndsTheSentenceBeforeAClearStarter
            ("He lives in the U.S. He moved there.", "moved",
             "He moved there."),
            // initialismInsideASentenceKeepsGoing
            ("The U.S. Army arrived. It was late.", "Army",
             "The U.S. Army arrived."),
            // lowerCaseAfterAPeriodContinues
            ("It was 5 p.m. and dark. Nobody came.", "dark",
             "It was 5 p.m. and dark."),
            // ellipsisBeforeALowerCaseWordContinues
            ("Wait... what is it? Nothing.", "what",
             "Wait... what is it?"),
            // ellipsisBeforeACapitalStartsANewSentence
            ("Wait... What is it?", "What",
             "What is it?"),
            // reportingClauseStaysWithTheQuoteBeforeIt
            ("“Yes,” Holmes said. “I think so.”", "Holmes",
             "“Yes,” Holmes said."),
            // quotedSentenceKeepsItsClosingQuote
            ("“Yes,” Holmes said. “I think so.”", "think",
             "“I think so.”"),
            // sentenceInsideAQuoteEndsWithItsReportingClause
            ("“You go away. It is silly of you,” he said. Then.", "silly",
             "It is silly of you,” he said."),
            // tapOnAClosingQuoteBelongsToTheSentenceItCloses
            ("“You go away. It is silly.” Then he left.", lastClosingQuote,
             "It is silly.”"),
            // numberAbbreviationKeepsItsValue
            ("No. 5 was missing. We searched every room.", "missing",
             "No. 5 was missing."),
            // numberAbbreviationBeforeAWordStillEnds
            ("He said no. Then he left.", "Then",
             "Then he left."),
            // severalTitlesInOneSentence
            ("Dr. Jekyll met Mrs. Poole on St. James Street.", "Poole",
             "Dr. Jekyll met Mrs. Poole on St. James Street."),
            // titleAfterADashKeepsTheSentence
            ("A perfect misanthropist’s Heaven—and Mr. Heathcliff and I are a pair.", "pair",
             "A perfect misanthropist’s Heaven—and Mr. Heathcliff and I are a pair."),
            // longQuoteOpeningSentenceEndsAtItsReportingClause
            (enfield, "feel",
             "“I see you feel as I do,” said Mr. Enfield."),
            // longQuoteFirstSpokenSentence
            (enfield, "bad story",
             "“Yes, it’s a bad story."),
            // longQuoteMiddleSentenceIsSelectedAlone
            (enfield, "damnable",
             [
                 "For my man was a fellow that nobody could have to do with, a really damnable ",
                 "man; and the person that drew the cheque is the very pink of the proprieties, ",
                 "celebrated too, and (what makes it worse) one of your fellows who do what they ",
                 "call good."
             ].joined()),
            // longQuoteLastSentenceKeepsTheClosingQuote
            (enfield, "suppose",
             "Blackmail, I suppose.”"),
            // longQuoteQuestionIsSelectedAlone
            (wotton, "why",
             "My dear fellow, why?"),
            // longQuoteExclamationIsSelectedAlone
            (wotton, "painters",
             "What odd chaps you painters are!"),
            // longQuoteLongSentenceIsSelectedAlone
            (wotton, "silly",
             [
                 "It is silly of you, for there is only one thing in the world worse than being ",
                 "talked about, and that is not being talked about."
             ].joined()),
        ]
        for (text, target, expected) in cases {
            let nsText = text as NSString
            let start = nsText.range(of: expected).location
            let targetOffset = target == lastClosingQuote
                ? nsText.range(of: "”", options: .backwards).location
                : nsText.range(of: target).location
            guard start != NSNotFound, targetOffset != NSNotFound else {
                XCTFail("case text is inconsistent: \(expected)")
                continue
            }
            let length = (expected as NSString).length
            for offset in [targetOffset, start, start + length / 2, start + length - 1] {
                let segment = ReaderSentenceSegmenter.sentence(
                    in: text,
                    utf16Offset: offset,
                    language: .english
                )
                XCTAssertEqual(segment?.text, expected, "tap at \(offset) in: \(text.prefix(40))")
            }
        }
    }

    func testQuickSentenceSegmentationSupportsJapaneseAndChinese() throws {
        let japanese = "彼は本を閉じた。窓の外を見ると、雨が降っていた。やがて立ち上がった。"
        let japaneseSegment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: japanese,
                utf16Offset: (japanese as NSString).range(of: "雨").location,
                language: .japanese
            )
        )
        XCTAssertEqual(japaneseSegment.text, "窓の外を見ると、雨が降っていた。")

        let chinese = "他合上了书。窗外正在下雨！房间里很安静。"
        let chineseSegment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: chinese,
                utf16Offset: (chinese as NSString).range(of: "下雨").location,
                language: .simplifiedChinese
            )
        )
        XCTAssertEqual(chineseSegment.text, "窗外正在下雨！")
    }

    func testJapaneseQuotedQuestionKeepsFollowingQuotativeClause() throws {
        let paragraph = "「本当？」と彼は聞いた。私は答えた。"
        for target in ["本当", "彼は"] {
            let segment = try XCTUnwrap(
                ReaderSentenceSegmenter.sentence(
                    in: paragraph,
                    utf16Offset: (paragraph as NSString).range(of: target).location,
                    language: .japanese
                )
            )
            XCTAssertEqual(segment.text, "「本当？」と彼は聞いた。")
        }
    }

    func testJapaneseQuotedExclamationKeepsFollowingQuotativeClause() throws {
        let paragraph = "『危ない！』って彼女は叫んだ。皆が振り返った。"
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "危ない").location,
                language: .japanese
            )
        )

        XCTAssertEqual(segment.text, "『危ない！』って彼女は叫んだ。")
    }

    func testJapaneseClosedQuoteDoesNotConsumeIndependentNextSentence() throws {
        let paragraph = "「本当？」私は答えた。"
        let quoted = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "本当").location,
                language: .japanese
            )
        )
        let following = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "私").location,
                language: .japanese
            )
        )

        XCTAssertEqual(quoted.text, "「本当？」")
        XCTAssertEqual(following.text, "私は答えた。")
    }

    func testJapaneseNestedQuoteKeepsOuterQuoteBoundary() throws {
        let paragraph = "『彼は「行く」と言った。』私は驚いた。"
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "行く").location,
                language: .japanese
            )
        )

        XCTAssertEqual(segment.text, "『彼は「行く」と言った。』")
    }

    func testJapaneseSpokenLinesWithoutTerminatorsAreSeparateSentences() throws {
        let paragraph = "「待てよ」「どういうことだ」敦也がいった。"
        let expected = ["待て": "「待てよ」", "どういう": "「どういうことだ」", "敦也": "敦也がいった。"]
        for (target, sentence) in expected {
            let segment = try XCTUnwrap(
                ReaderSentenceSegmenter.sentence(
                    in: paragraph,
                    utf16Offset: (paragraph as NSString).range(of: target).location,
                    language: .japanese
                )
            )
            XCTAssertEqual(segment.text, sentence, target)
        }
    }

    func testJapaneseSpokenLinesSplitAcrossParagraphBreaks() throws {
        let context = "「待てよ」\n　「どういうことだ」\n　敦也がいった。"
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: context,
                utf16Offset: (context as NSString).range(of: "どういう").location,
                language: .japanese
            )
        )

        XCTAssertEqual(segment.text, "「どういうことだ」")
    }

    func testJapaneseQuoteUsedAsANounStaysInItsSentence() throws {
        for paragraph in ["「待てよ」の一言で彼は止まった。", "最初の言葉は「待てよ」だった。"] {
            let segment = try XCTUnwrap(
                ReaderSentenceSegmenter.sentence(
                    in: paragraph + "次の話。",
                    utf16Offset: ((paragraph + "次の話。") as NSString).range(of: "待て").location,
                    language: .japanese
                )
            )
            XCTAssertEqual(segment.text, paragraph)
        }
    }

    func testJapaneseSpokenLineKeepsTheMarkThatFollowsIt() throws {
        let paragraph = "「待てよ」。敦也がいった。"
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "待て").location,
                language: .japanese
            )
        )

        XCTAssertEqual(segment.text, "「待てよ」。")
    }

    func testJapaneseAdverbAfterSpokenLineStartsANewSentence() throws {
        let paragraph = "「待てよ」もう遅い。"
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "遅い").location,
                language: .japanese
            )
        )

        XCTAssertEqual(segment.text, "もう遅い。")
    }

    func testQuickSentenceContextIsBoundedAroundTheTarget() throws {
        let sentence = "The target sentence needs context."
        let paragraph = String(repeating: "Earlier context. ", count: 100)
            + sentence
            + String(repeating: " Later context.", count: 100)
        let segment = try XCTUnwrap(
            ReaderSentenceSegmenter.sentence(
                in: paragraph,
                utf16Offset: (paragraph as NSString).range(of: "target").location,
                language: .english
            )
        )

        XCTAssertLessThanOrEqual(
            segment.contextText.count,
            ReaderSentenceSegmenter.maximumContextCharacterCount
        )
        XCTAssertTrue(segment.contextText.contains(sentence))
    }

    func testPDFOCRSentenceJoinsWrappedLinesAndExcludesNextSentence() throws {
        let observations = [
            PDFOCRTextObservation(
                text: "The evening light",
                boundingBox: CGRect(x: 0.10, y: 0.82, width: 0.42, height: 0.055)
            ),
            PDFOCRTextObservation(
                text: "faded behind the hills. Another sentence.",
                boundingBox: CGRect(x: 0.10, y: 0.75, width: 0.58, height: 0.055)
            ),
        ]

        let selection = try XCTUnwrap(
            PDFOCRTextSelector.sentence(
                at: CGPoint(x: 0.25, y: 0.84),
                observations: observations,
                preferredLanguage: .english
            )
        )

        XCTAssertEqual(selection.text, "The evening light faded behind the hills.")
        XCTAssertEqual(selection.boundingBoxes.count, 2)
        XCTAssertTrue(selection.contextText?.contains("Another sentence.") == true)
    }

    func testParagraphSegmenterReturnsExactlyOneTrimmedBlock() throws {
        let source = " \n  第一段🙂包含两句话。第二句话也在本段。 \n"
        let offset = (source as NSString).range(of: "第二").location
        let segment = try XCTUnwrap(
            ReaderParagraphSegmenter.paragraph(
                in: source,
                utf16Offset: offset
            )
        )

        XCTAssertEqual(segment.text, "第一段🙂包含两句话。第二句话也在本段。")
        let selected = (source as NSString).substring(
            with: NSRange(
                location: segment.utf16Range.lowerBound,
                length: segment.utf16Range.count
            )
        )
        XCTAssertEqual(selected, segment.text)
    }

    func testPDFOCRParagraphJoinsOnlyTheTappedGeometryGroup() throws {
        let observations = [
            PDFOCRTextObservation(
                text: "First paragraph starts",
                boundingBox: CGRect(x: 0.10, y: 0.82, width: 0.52, height: 0.05)
            ),
            PDFOCRTextObservation(
                text: "and continues here.",
                boundingBox: CGRect(x: 0.10, y: 0.76, width: 0.44, height: 0.05)
            ),
            PDFOCRTextObservation(
                text: "Second paragraph.",
                boundingBox: CGRect(x: 0.18, y: 0.63, width: 0.42, height: 0.05)
            ),
        ]

        let selection = try XCTUnwrap(
            PDFOCRTextSelector.paragraph(
                at: CGPoint(x: 0.24, y: 0.83),
                observations: observations,
                preferredLanguage: .english
            )
        )

        XCTAssertEqual(
            selection.text,
            "First paragraph starts and continues here."
        )
        XCTAssertEqual(selection.boundingBoxes.count, 2)
    }

    func testPDFTextLayerSentenceJoinsWrapsButStopsAtParagraphBoundary() throws {
        let pageText = """
        Unpunctuated heading

        The evening light
        faded behind the hills. Another sentence.
        """
        let offset = (pageText as NSString).range(of: "faded").location
        let selection = try XCTUnwrap(
            PDFTextLayerSentenceSelector.sentence(
                in: pageText,
                utf16Offset: offset,
                language: .english
            )
        )

        XCTAssertEqual(selection.text, "The evening light faded behind the hills.")
        XCTAssertFalse(selection.text.contains("heading"))
        XCTAssertFalse(selection.text.contains("Another sentence"))
    }

    func testPDFPaperModeKeepsTextLayerSentenceInsideTappedColumn() throws {
        var cursor = 0
        func line(_ text: String, bounds: CGRect) -> PDFPaperTextLine {
            defer { cursor += text.utf16.count + 1 }
            return PDFPaperTextLine(
                text: text,
                pageUTF16Range: NSRange(
                    location: cursor,
                    length: text.utf16.count
                ),
                bounds: bounds
            )
        }

        let leftFirst = line(
            "Left sentence begins",
            bounds: CGRect(x: 42, y: 700, width: 225, height: 18)
        )
        let rightFirst = line(
            "Right column must stay separate.",
            bounds: CGRect(x: 330, y: 700, width: 225, height: 18)
        )
        let leftSecond = line(
            "and ends here. A second sentence follows.",
            bounds: CGRect(x: 42, y: 676, width: 225, height: 18)
        )
        let rightSecond = line(
            "It has an unrelated continuation.",
            bounds: CGRect(x: 330, y: 676, width: 225, height: 18)
        )
        let selection = try XCTUnwrap(
            PDFPaperTextSelector.selection(
                unit: .sentence,
                pageBounds: CGRect(x: 0, y: 0, width: 600, height: 800),
                pagePoint: CGPoint(x: 110, y: 708),
                utf16Offset: leftFirst.pageUTF16Range.location + 6,
                lines: [leftFirst, rightFirst, leftSecond, rightSecond],
                language: .english
            )
        )

        XCTAssertEqual(selection.text, "Left sentence begins and ends here.")
        XCTAssertEqual(selection.pageUTF16Ranges.count, 2)
        for range in selection.pageUTF16Ranges {
            XCTAssertFalse(NSIntersectionRange(range, rightFirst.pageUTF16Range).length > 0)
            XCTAssertFalse(NSIntersectionRange(range, rightSecond.pageUTF16Range).length > 0)
        }
    }

    func testPDFPaperModeFallsBackForFullWidthTextLayerHeading() {
        let heading = PDFPaperTextLine(
            text: "A Full Width Paper Heading",
            pageUTF16Range: NSRange(location: 0, length: 26),
            bounds: CGRect(x: 45, y: 740, width: 510, height: 24)
        )
        let left = PDFPaperTextLine(
            text: "Left body.",
            pageUTF16Range: NSRange(location: 27, length: 10),
            bounds: CGRect(x: 45, y: 700, width: 220, height: 18)
        )
        let right = PDFPaperTextLine(
            text: "Right body.",
            pageUTF16Range: NSRange(location: 38, length: 11),
            bounds: CGRect(x: 335, y: 700, width: 220, height: 18)
        )

        XCTAssertNil(
            PDFPaperTextSelector.selection(
                unit: .sentence,
                pageBounds: CGRect(x: 0, y: 0, width: 600, height: 800),
                pagePoint: CGPoint(x: 300, y: 750),
                utf16Offset: 5,
                lines: [heading, left, right],
                language: .english
            )
        )
    }

    func testPDFTextLayerParagraphJoinsWrapsAndStopsAtBlankLine() throws {
        let pageText = """
        Heading

        This paragraph wraps
        onto another physical line. It has two sentences.

        Next paragraph.
        """
        let offset = (pageText as NSString).range(of: "another").location
        let selection = try XCTUnwrap(
            PDFTextLayerSentenceSelector.paragraph(
                in: pageText,
                utf16Offset: offset
            )
        )

        XCTAssertEqual(
            selection.text,
            "This paragraph wraps onto another physical line. It has two sentences."
        )
        XCTAssertFalse(selection.text.contains("Heading"))
        XCTAssertFalse(selection.text.contains("Next paragraph"))
    }

    func testPDFTextLayerSentenceStopsBeforeIndentedNewParagraphWithoutPunctuation() throws {
        let pageText = "First paragraph has no punctuation\n  A new paragraph starts here."
        let selection = try XCTUnwrap(
            PDFTextLayerSentenceSelector.sentence(
                in: pageText,
                utf16Offset: 8,
                language: .english
            )
        )

        XCTAssertEqual(selection.text, "First paragraph has no punctuation")
    }

    /// Hidden OCR layers and CJK typesetting often produce page text with no
    /// sentence terminator anywhere. The tokenizer then reports the entire
    /// window as one sentence, and tapping a single line translated the whole
    /// page. The tap must stay bounded even when the text gives no help.
    func testPDFTextLayerSentenceNeverTranslatesAWholeUnpunctuatedPage() throws {
        let line = String(repeating: "あ", count: 90)
        let pageText = (0 ..< 8).map { _ in line }.joined(separator: "\n")
        let offset = (pageText as NSString).length / 2

        let selection = try XCTUnwrap(
            PDFTextLayerSentenceSelector.sentence(
                in: pageText,
                utf16Offset: offset,
                language: .japanese
            )
        )

        XCTAssertLessThanOrEqual(
            selection.text.count,
            PDFTextLayerSentenceSelector.maximumTappedSentenceCharacterCount
        )
        XCTAssertLessThan(
            selection.text.count,
            pageText.count / 2,
            "A tap must not select most of the page"
        )
        XCTAssertFalse(selection.text.isEmpty)
    }

    func testPDFTextLayerSentenceFallsBackToTheClauseAroundAVeryLongLine() throws {
        // One physical line, no full stop, only clause marks.
        let clause = String(repeating: "彼は歩いた", count: 40)
        let pageText = clause + "、" + String(repeating: "空は青い", count: 40)
        let offset = (pageText as NSString).length - 20

        let selection = try XCTUnwrap(
            PDFTextLayerSentenceSelector.sentence(
                in: pageText,
                utf16Offset: offset,
                language: .japanese
            )
        )

        XCTAssertLessThanOrEqual(
            selection.text.count,
            PDFTextLayerSentenceSelector.maximumTappedSentenceCharacterCount
        )
        XCTAssertFalse(selection.text.contains("彼は歩いた彼は歩いた彼は歩いた彼は歩いた彼は歩いた彼は歩いた"))
    }

    func testPDFTextLayerSentenceKeepsNormalSentencesIntact() throws {
        // The cap must not shorten ordinary prose.
        let pageText = "月が昇った。部屋は静かになった。彼は本を閉じた。"
        let offset = (pageText as NSString).range(of: "部屋").location

        let selection = try XCTUnwrap(
            PDFTextLayerSentenceSelector.sentence(
                in: pageText,
                utf16Offset: offset,
                language: .japanese
            )
        )

        XCTAssertEqual(selection.text, "部屋は静かになった。")
    }

    func testPDFTextLayerSentenceDoesNotMergeShortHeadingWithoutBlankLine() throws {
        let pageText = """
        Selectable text PDF
        The moon rose slowly. The room became quiet.
        """
        let offset = (pageText as NSString).range(of: "moon").location

        let selection = try XCTUnwrap(
            PDFTextLayerSentenceSelector.sentence(
                in: pageText,
                utf16Offset: offset,
                language: .english
            )
        )

        XCTAssertEqual(selection.text, "The moon rose slowly.")
        XCTAssertFalse(selection.text.contains("Selectable text PDF"))
    }

    func testPDFRepeatedRowsAtVisibleInkEdges() throws {
        let line = "朝から静かな雨が降り続いていました。"
        let renderer = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 595, height: 842))
        let data = renderer.pdfData { context in
            context.beginPage()
            for row in 0 ..< 22 {
                (line as NSString).draw(
                    at: CGPoint(x: 60, y: 24 + 36 * row),
                    withAttributes: [.font: UIFont.systemFont(ofSize: 26), .foregroundColor: UIColor.black]
                )
            }
        }
        let document = try XCTUnwrap(PDFDocument(data: data))
        let page = try XCTUnwrap(document.page(at: 0))
        let text = try XCTUnwrap(page.string)
        let resolver = PDFTextLayerHitResolver(page: page)
        XCTAssertTrue(resolver.isUsable)
        // Page-space equivalent of the nine actual taps in the UI grid.
        let taps: [(CGFloat, CGFloat)] = [
            (48, 172), (201, 174), (326, 185),
            (45, 441), (201, 437), (326, 447),
            (48, 687), (208, 687), (325, 687)
        ]
        let scale: CGFloat = 394.1 / 595
        for (x, y) in taps {
            let point = CGPoint(x: (x - 4) / scale, y: 842 - (y - 153.2) / scale)
            let hit = try XCTUnwrap(resolver.hit(
                at: point, tolerance: CGSize(width: 16 / scale, height: 16 / scale)
            ))
            let sentence = try XCTUnwrap(PDFTextLayerSentenceSelector.sentence(
                in: text, utf16Offset: hit.utf16Index, language: .japanese
            ))
            XCTAssertEqual(sentence.text, line)
            let selection = try XCTUnwrap(page.selection(for: NSRange(
                location: sentence.utf16Range.lowerBound, length: sentence.utf16Range.count
            )))
            let boxes = PDFTranslationHighlightGeometry.pageRectangles(
                for: selection, on: page, expectedText: sentence.text
            )
            XCTAssertTrue(boxes.contains { $0.insetBy(dx: -2, dy: -2).contains(point) },
                          "point=\(point) hit=\(hit.utf16Index) boxes=\(boxes)")
        }
    }

    func testPDFGlyphHitKeepsTheDrawnRowAcrossTheWholePage() throws {
        let rows = Array("一二三四五六七八九十月火水木金土日朝昼夜雨雪")
        let renderer = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 595, height: 842))
        let data = renderer.pdfData { context in
            context.beginPage()
            for (row, mark) in rows.enumerated() {
                ("\(mark)から静かな雨が降り続いていました。" as NSString).draw(
                    at: CGPoint(x: 60, y: 24 + 36 * row),
                    withAttributes: [.font: UIFont.systemFont(ofSize: 26)]
                )
            }
        }
        let document = try XCTUnwrap(PDFDocument(data: data))
        let page = try XCTUnwrap(document.page(at: 0))
        let text = try XCTUnwrap(page.string)
        let resolver = PDFTextLayerHitResolver(page: page)
        XCTAssertTrue(resolver.isUsable)
        var misses = [String]()
        for (row, mark) in rows.enumerated() {
            let line = "\(mark)から静かな雨が降り続いていました。"
            let range = (text as NSString).range(of: line)
            XCTAssertNotEqual(range.location, NSNotFound)
            for column in [0, 9, 16] {
                let point = CGPoint(x: 73 + 26 * column, y: 842 - (24 + 36 * row + 16))
                let hit = try XCTUnwrap(resolver.hit(at: point, tolerance: CGSize(width: 12, height: 12)))
                let segment = try XCTUnwrap(PDFTextLayerSentenceSelector.sentence(
                    in: text, utf16Offset: hit.utf16Index, language: .japanese
                ))
                let selection = try XCTUnwrap(page.selection(for: NSRange(
                    location: segment.utf16Range.lowerBound, length: segment.utf16Range.count
                )))
                let boxes = PDFTranslationHighlightGeometry.pageRectangles(
                    for: selection, on: page, expectedText: segment.text
                )
                let containsTap = boxes.contains { $0.insetBy(dx: -2, dy: -2).contains(point) }
                if !range.contains(hit.utf16Index) || segment.text != line || !containsTap {
                    let expected = page.characterBounds(at: range.location + column)
                    let detail = "row=\(row) col=\(column) at=\(point) want=\(range.location + column) stored=\(expected) hit=\(hit.utf16Index) glyph=\(hit.bounds) range=\(segment.utf16Range) selected=\(segment.text.prefix(2)) boxes=\(boxes)"
                    print("PDF_ROW " + detail)
                    misses.append(detail)
                }
            }
        }
        XCTAssertTrue(misses.isEmpty, "\(misses.count) wrong hits, first: \(misses.first ?? "-")")
    }

    func testPDFTextLayerHitResolverAcceptsNearGlyphTapButRejectsBlankArea() throws {
        let renderer = UIGraphicsPDFRenderer(
            bounds: CGRect(x: 0, y: 0, width: 320, height: 480)
        )
        let data = renderer.pdfData { context in
            context.beginPage()
            NSString(string: "Tap this sentence.").draw(
                at: CGPoint(x: 36, y: 70),
                withAttributes: [.font: UIFont.systemFont(ofSize: 22)]
            )
        }
        let document = try XCTUnwrap(PDFDocument(data: data))
        let page = try XCTUnwrap(document.page(at: 0))
        let wordRange = NSRange(location: 4, length: 4)
        let word = try XCTUnwrap(page.selection(for: wordRange))
        let bounds = word.bounds(for: page).standardized
        let nearStroke = CGPoint(x: bounds.midX, y: bounds.maxY + 5)

        let hit = PDFTextLayerHitResolver.hit(
            on: page,
            at: nearStroke,
            tolerance: CGSize(width: 16, height: 10)
        )
        let resolved = try XCTUnwrap(hit, "word=\(bounds) glyphs=\((4...7).map { page.characterBounds(at: $0) }) usable=\(PDFTextLayerHitResolver(page: page).isUsable)")
        XCTAssertTrue(wordRange.contains(resolved.utf16Index))

        XCTAssertNil(
            PDFTextLayerHitResolver.hit(
                on: page,
                at: CGPoint(x: 280, y: 420),
                tolerance: CGSize(width: 16, height: 10)
            )
        )
    }

    func testPDFCustomOCRLongPressNeverCompetesWithSelectableTextLayer() {
        XCTAssertTrue(PDFSelectionGesturePolicy.isShortTap(duration: 0.08, distance: 1))
        XCTAssertFalse(PDFSelectionGesturePolicy.isShortTap(duration: 0.08, distance: 12))
        XCTAssertFalse(PDFSelectionGesturePolicy.isShortTap(
            duration: PDFSelectionGesturePolicy.ocrLongPressDuration, distance: 0
        ))
        XCTAssertGreaterThanOrEqual(PDFSelectionGesturePolicy.ocrLongPressDuration, 0.25)
        XCTAssertLessThanOrEqual(PDFSelectionGesturePolicy.ocrLongPressDuration, 0.35)
        XCTAssertFalse(
            PDFSelectionGesturePolicy.usesCustomOCRLongPress(
                hasUsableTextLayer: true
            )
        )
        XCTAssertTrue(
            PDFSelectionGesturePolicy.usesCustomOCRLongPress(
                hasUsableTextLayer: false
            )
        )
        XCTAssertFalse(
            PDFSelectionGesturePolicy.allowsSimultaneousRecognition(
                otherGestureIsPagePan: true
            )
        )
        XCTAssertTrue(
            PDFSelectionGesturePolicy.allowsSimultaneousRecognition(
                otherGestureIsPagePan: false
            )
        )
        XCTAssertFalse(PDFSelectionGesturePolicy.allowsSimultaneousRecognition(
            otherGestureIsPagePan: false, otherGestureIsLongPress: true
        ))
    }

    func testPDFOCRHighlightClipsContextFromTheSameRecognizedLine() throws {
        let fullBox = CGRect(x: 0.10, y: 0.80, width: 0.78, height: 0.05)
        let selection = try XCTUnwrap(
            PDFOCRTextSelector.sentence(
                at: CGPoint(x: 0.20, y: 0.82),
                observations: [
                    PDFOCRTextObservation(
                        text: "Translate this. Ignore this context.",
                        boundingBox: fullBox
                    ),
                ],
                preferredLanguage: .english
            )
        )
        let highlight = try XCTUnwrap(selection.boundingBoxes.first)

        XCTAssertEqual(selection.text, "Translate this.")
        XCTAssertEqual(selection.boundingBoxes.count, 1)
        XCTAssertEqual(highlight.minX, fullBox.minX, accuracy: 0.0001)
        XCTAssertLessThan(highlight.width, fullBox.width * 0.6)
    }

    func testPDFTranslationMenuRejectsOnlyEmptySelections() {
        XCTAssertFalse(PDFTranslationMenuPolicy.canTranslate(nil))
        XCTAssertFalse(PDFTranslationMenuPolicy.canTranslate(" \n "))
        XCTAssertTrue(PDFTranslationMenuPolicy.canTranslate("選択した文"))
    }

    func testPDFTranslationHighlightRendersEverySentenceLineAndClears() {
        let highlightView = PDFTranslationHighlightView(
            frame: CGRect(x: 0, y: 0, width: 390, height: 780)
        )
        let rectangles = [
            CGRect(x: 32, y: 120, width: 250, height: 22),
            CGRect(x: 32, y: 146, width: 180, height: 22),
        ]

        highlightView.show(rectangles: rectangles)

        XCTAssertFalse(highlightView.isHidden)
        XCTAssertEqual(highlightView.highlightedRectangleCount, 2)
        // 2.5.0: the two lines are one outline, stepped in at the short one.
        XCTAssertEqual(highlightView.highlightedOutlineCount, 1)

        highlightView.clear()
        XCTAssertTrue(highlightView.isHidden)
        XCTAssertEqual(highlightView.highlightedRectangleCount, 0)
        XCTAssertEqual(highlightView.highlightedOutlineCount, 0)

        // Lines far apart stay two outlines.
        highlightView.show(rectangles: [
            CGRect(x: 32, y: 120, width: 250, height: 22),
            CGRect(x: 32, y: 300, width: 180, height: 22),
        ])
        XCTAssertEqual(highlightView.highlightedOutlineCount, 2)
    }

    func testPDFTranslationHighlightReadsTallLinesAsVerticalText() {
        XCTAssertTrue(PDFTranslationHighlightView.isVerticalText([
            CGRect(x: 126, y: 0, width: 20, height: 300),
            CGRect(x: 100, y: 0, width: 20, height: 150),
        ]))
        XCTAssertFalse(PDFTranslationHighlightView.isVerticalText([
            CGRect(x: 32, y: 120, width: 250, height: 22),
            CGRect(x: 32, y: 146, width: 18, height: 22),
        ]))
        XCTAssertFalse(PDFTranslationHighlightView.isVerticalText([]))
    }

    /// The page hands the selection view its outline as `{x, y, r}` corners
    /// (2.5.0). A ring that cannot be drawn is dropped whole; a missing or
    /// negative radius is a square corner.
    func testSelectionSnapshotReadsOutlineRings() throws {
        func corner(_ x: Any, _ y: Any, _ r: Any? = nil) -> [String: Any] {
            var json: [String: Any] = ["x": x, "y": y]
            if let r { json["r"] = r }
            return json
        }
        let rings = EPUBSelectionSnapshot.rings(from: [
            [corner(10, 20, 3), corner(110, 20, 3), corner(110, 44, 3), corner(10, 44, -1)],
            [corner(0, 0, 3), corner(5, 0, 3), corner(5, 5, 3)],
            [corner(0, 0), corner(Double.nan, 0), corner(5, 5), corner(0, 5)],
            "not a ring",
            [corner(0, 0), corner(8, 0), corner(8, 8), corner(0, 8)],
        ] as [Any])
        XCTAssertEqual(rings.count, 2)
        XCTAssertEqual(rings[0], [
            ReaderSelectionOutline.Vertex(x: 10, y: 20, r: 3),
            ReaderSelectionOutline.Vertex(x: 110, y: 20, r: 3),
            ReaderSelectionOutline.Vertex(x: 110, y: 44, r: 3),
            ReaderSelectionOutline.Vertex(x: 10, y: 44, r: 0),
        ])
        XCTAssertEqual(rings[1].map(\.r), [0, 0, 0, 0])
        XCTAssertTrue(EPUBSelectionSnapshot.rings(from: nil).isEmpty)

        let snapshot = try XCTUnwrap(
            EPUBSelectionSnapshot(javaScriptValue: [
                "normalizedText": "東京",
                "rects": [["x": 10, "y": 20, "width": 100, "height": 24]],
                "rings": [[corner(10, 18, 3), corner(110, 18, 3), corner(110, 44, 3), corner(10, 44, 3)]],
            ] as [String: Any])
        )
        XCTAssertEqual(snapshot.localRects.count, 1)
        XCTAssertEqual(snapshot.localRings.count, 1)
        XCTAssertEqual(
            EPUBSelectionBridge.bounds(of: snapshot.localRings[0]),
            CGRect(x: 10, y: 18, width: 100, height: 26)
        )
        // A page script without rings still gives a snapshot; the selection
        // view then outlines its tiles.
        let withoutRings = try XCTUnwrap(
            EPUBSelectionSnapshot(javaScriptValue: [
                "normalizedText": "東京",
                "rects": [["x": 10, "y": 20, "width": 100, "height": 24]],
            ] as [String: Any])
        )
        XCTAssertTrue(withoutRings.localRings.isEmpty)
    }

    /// The outline paint is an object literal for the page's painter.
    func testOutlinePaintIsAScriptObjectLiteral() {
        let paint = EPUBReaderViewController.outlinePaintJS(
            fill: "rgba(64,145,209,0.300)",
            stroke: "rgba(40,100,160,0.640)"
        )
        XCTAssertEqual(
            paint,
            "{ fill: \"rgba(64,145,209,0.300)\", stroke: \"rgba(40,100,160,0.640)\", strokeWidth: 0.75 }"
        )
    }

    func testPDFTranslationHighlightFiltersAnUnrelatedTextBlock() throws {
        let renderer = UIGraphicsPDFRenderer(
            bounds: CGRect(x: 0, y: 0, width: 320, height: 480)
        )
        let data = renderer.pdfData { context in
            context.beginPage()
            NSString(string: "Unrelated heading").draw(
                at: CGPoint(x: 36, y: 48),
                withAttributes: [.font: UIFont.boldSystemFont(ofSize: 22)]
            )
            NSString(string: "Translate this sentence.").draw(
                at: CGPoint(x: 36, y: 96),
                withAttributes: [.font: UIFont.systemFont(ofSize: 18)]
            )
        }
        let document = try XCTUnwrap(PDFDocument(data: data))
        let page = try XCTUnwrap(document.page(at: 0))
        let pageText = try XCTUnwrap(page.string as NSString?)
        let sentenceRange = pageText.range(of: "Translate this sentence.")
        let combinedSelection = try XCTUnwrap(
            page.selection(
                for: NSRange(
                    location: 0,
                    length: NSMaxRange(sentenceRange)
                )
            )
        )
        let sentenceSelection = try XCTUnwrap(page.selection(for: sentenceRange))
        let sentenceBounds = sentenceSelection.bounds(for: page).standardized

        let rectangles = PDFTranslationHighlightGeometry.pageRectangles(
            for: combinedSelection,
            on: page,
            expectedText: "Translate this sentence."
        )

        XCTAssertEqual(rectangles.count, 1)
        XCTAssertTrue(rectangles[0].intersects(sentenceBounds))
    }

    func testPDFHitToleranceAndSemanticHighlightRecomputeAcrossZoom() throws {
        let renderer = UIGraphicsPDFRenderer(
            bounds: CGRect(x: 0, y: 0, width: 320, height: 480)
        )
        let data = renderer.pdfData { context in
            context.beginPage()
            NSString(string: "Zoom stays highlighted.").draw(
                at: CGPoint(x: 32, y: 88),
                withAttributes: [.font: UIFont.systemFont(ofSize: 20)]
            )
        }
        let document = try XCTUnwrap(PDFDocument(data: data))
        let page = try XCTUnwrap(document.page(at: 0))
        let pageText = try XCTUnwrap(page.string as NSString?)
        let sentenceRange = pageText.range(of: "Zoom stays highlighted.")
        let selection = try XCTUnwrap(page.selection(for: sentenceRange))
        let anchor = PDFTranslationHighlightAnchor.text(
            pageIndex: 0,
            selection: selection,
            expectedText: "Zoom stays highlighted."
        )
        guard case let .text(pageIndex, retainedSelection, expectedText) = anchor else {
            return XCTFail("Text PDF highlights must retain a semantic PDFSelection")
        }
        XCTAssertEqual(pageIndex, 0)
        XCTAssertTrue(retainedSelection === selection)
        XCTAssertEqual(expectedText, "Zoom stays highlighted.")

        let pdfView = PDFView(frame: CGRect(x: 0, y: 0, width: 390, height: 700))
        pdfView.document = document
        pdfView.displayMode = .singlePage
        pdfView.displayDirection = .vertical
        pdfView.autoScales = false
        pdfView.minScaleFactor = 0.25
        pdfView.maxScaleFactor = 4
        pdfView.scaleFactor = 1
        pdfView.layoutIfNeeded()

        let pageBounds = selection.bounds(for: page).standardized
        let viewPointAtOne = pdfView.convert(
            CGPoint(x: pageBounds.midX, y: pageBounds.midY),
            from: page
        )
        let toleranceAtOne = PDFTextLayerHitTolerance.pageSpaceTolerance(
            around: viewPointAtOne,
            in: pdfView,
            on: page
        )
        let rectanglesAtOne = PDFTranslationHighlightGeometry.viewRectangles(
            for: retainedSelection,
            on: page,
            in: pdfView,
            expectedText: expectedText
        )
        let firstRectangle = try XCTUnwrap(rectanglesAtOne.first)
        pdfView.highlightedSelections = [retainedSelection]

        pdfView.scaleFactor = 2
        pdfView.layoutIfNeeded()
        let viewPointAtTwo = pdfView.convert(
            CGPoint(x: pageBounds.midX, y: pageBounds.midY),
            from: page
        )
        let toleranceAtTwo = PDFTextLayerHitTolerance.pageSpaceTolerance(
            around: viewPointAtTwo,
            in: pdfView,
            on: page
        )
        let rectanglesAtTwo = PDFTranslationHighlightGeometry.viewRectangles(
            for: retainedSelection,
            on: page,
            in: pdfView,
            expectedText: expectedText
        )
        let secondRectangle = try XCTUnwrap(rectanglesAtTwo.first)

        // Twelve screen points become fewer PDF page units when zoomed in,
        // while the same semantic PDFSelection renders to a larger view rect.
        XCTAssertLessThan(toleranceAtTwo.width, toleranceAtOne.width)
        XCTAssertLessThan(toleranceAtTwo.height, toleranceAtOne.height)
        XCTAssertGreaterThan(secondRectangle.width, firstRectangle.width)
        XCTAssertGreaterThan(secondRectangle.height, firstRectangle.height)
        XCTAssertEqual(
            pdfView.highlightedSelections?.first?.string,
            retainedSelection.string
        )

        page.rotation = 90
        pdfView.layoutIfNeeded()
        let rotatedPoint = pdfView.convert(
            CGPoint(x: pageBounds.midX, y: pageBounds.midY),
            from: page
        )
        let rotatedTolerance = PDFTextLayerHitTolerance.pageSpaceTolerance(
            around: rotatedPoint,
            in: pdfView,
            on: page
        )
        XCTAssertTrue(rotatedTolerance.width.isFinite)
        XCTAssertTrue(rotatedTolerance.height.isFinite)
        XCTAssertGreaterThan(rotatedTolerance.width, 0.5)
        XCTAssertGreaterThan(rotatedTolerance.height, 0.5)
    }

    func testPDFOCRSentenceDoesNotMixAdjacentColumns() throws {
        let observations = [
            PDFOCRTextObservation(
                text: "Left column begins here",
                boundingBox: CGRect(x: 0.08, y: 0.82, width: 0.36, height: 0.05)
            ),
            PDFOCRTextObservation(
                text: "and ends here.",
                boundingBox: CGRect(x: 0.08, y: 0.75, width: 0.30, height: 0.05)
            ),
            PDFOCRTextObservation(
                text: "Right column must stay separate.",
                boundingBox: CGRect(x: 0.56, y: 0.82, width: 0.36, height: 0.05)
            ),
        ]

        let selection = try XCTUnwrap(
            PDFOCRTextSelector.sentence(
                at: CGPoint(x: 0.18, y: 0.84),
                observations: observations,
                preferredLanguage: .english
            )
        )

        XCTAssertEqual(selection.text, "Left column begins here and ends here.")
        XCTAssertFalse(selection.text.contains("Right column"))
        XCTAssertEqual(selection.boundingBoxes.count, 2)
    }

    func testPDFOCRPaperModeKeepsParagraphInsideTappedColumn() throws {
        let observations = [
            PDFOCRTextObservation(
                text: "Left paragraph first line",
                boundingBox: CGRect(x: 0.08, y: 0.82, width: 0.36, height: 0.04)
            ),
            PDFOCRTextObservation(
                text: "left paragraph continuation.",
                boundingBox: CGRect(x: 0.08, y: 0.76, width: 0.34, height: 0.04)
            ),
            PDFOCRTextObservation(
                text: "Right column first line",
                boundingBox: CGRect(x: 0.56, y: 0.82, width: 0.36, height: 0.04)
            ),
            PDFOCRTextObservation(
                text: "right column continuation.",
                boundingBox: CGRect(x: 0.56, y: 0.76, width: 0.34, height: 0.04)
            ),
        ]

        let selection = try XCTUnwrap(
            PDFOCRTextSelector.paragraph(
                at: CGPoint(x: 0.18, y: 0.84),
                observations: observations,
                preferredLanguage: .english,
                paperMode: true
            )
        )

        XCTAssertEqual(
            selection.text,
            "Left paragraph first line left paragraph continuation."
        )
        XCTAssertFalse(selection.text.contains("Right column"))
        XCTAssertEqual(selection.boundingBoxes.count, 2)

        let entries = ["：経済学", ":国際関係論", "と地域研究", "：社会学"].enumerated().map { index, text in
            PDFOCRTextObservation(
                text: text,
                boundingBox: CGRect(x: 0.56, y: 0.82 - CGFloat(index) * 0.06, width: 0.34, height: 0.04)
            )
        }
        let directory = Array(observations.prefix(2)) + entries
        for y: CGFloat in [0.78, 0.72] {
            let item = try XCTUnwrap(PDFOCRTextSelector.paragraph(
                at: CGPoint(x: 0.65, y: y), observations: directory,
                preferredLanguage: .japanese, paperMode: true
            ))
            XCTAssertEqual(item.lineIndices, [3, 4])
            XCTAssertTrue(item.text.contains("国際関係論と地域研究"))
        }

        // One-character hanging indent, measured on a scanned directory.
        let columns: [PDFOCRTextObservation] = [
            .init(text: "左の名前", boundingBox: CGRect(x: 0.11, y: 0.5654, width: 0.29, height: 0.0174)),
            .init(text: "：前の項目", boundingBox: CGRect(x: 0.5216, y: 0.5914, width: 0.2136, height: 0.0177)),
            .init(text: "：地域社会の研究、教育と文化、", boundingBox: CGRect(x: 0.5216, y: 0.5654, width: 0.2772, height: 0.0174)),
            .init(text: "社会科学の調査と資料の収集", boundingBox: CGRect(x: 0.5441, y: 0.5407, width: 0.3511, height: 0.0161)),
            .init(text: "：次の項目", boundingBox: CGRect(x: 0.5277, y: 0.5159, width: 0.1314, height: 0.0146))
        ]
        for point in [CGPoint(x: 0.611, y: 0.573), CGPoint(x: 0.702, y: 0.553)] {
            let sentence = try XCTUnwrap(PDFOCRTextSelector.sentence(
                at: point, observations: columns, preferredLanguage: .japanese, paperMode: true
            ))
            XCTAssertEqual(sentence.lineIndices, [2, 3])
            XCTAssertEqual(sentence.text, columns[2].text + columns[3].text)
        }
        let names = columns + [
            PDFOCRTextObservation(text: "別の名前", boundingBox: CGRect(x: 0.11, y: 0.5914, width: 0.29, height: 0.0177)),
            PDFOCRTextObservation(text: "下の名前", boundingBox: CGRect(x: 0.11, y: 0.5159, width: 0.29, height: 0.0146))
        ]
        let label = try XCTUnwrap(PDFOCRTextSelector.paragraph(
            at: CGPoint(x: 0.16, y: 0.573), observations: names, preferredLanguage: .japanese, paperMode: true
        ))
        XCTAssertEqual(label.lineIndices, [0])
        XCTAssertEqual(label.text, "左の名前")
    }

    func testPDFOCRSentenceStopsAtIndentedParagraphWhenPunctuationIsMissing() throws {
        let observations = [
            PDFOCRTextObservation(
                text: "The first paragraph continues",
                boundingBox: CGRect(x: 0.10, y: 0.82, width: 0.52, height: 0.04)
            ),
            PDFOCRTextObservation(
                text: "without terminal punctuation",
                boundingBox: CGRect(x: 0.10, y: 0.76, width: 0.50, height: 0.04)
            ),
            PDFOCRTextObservation(
                text: "A new indented paragraph starts here.",
                boundingBox: CGRect(x: 0.14, y: 0.70, width: 0.60, height: 0.04)
            ),
        ]

        let selection = try XCTUnwrap(
            PDFOCRTextSelector.sentence(
                at: CGPoint(x: 0.25, y: 0.84),
                observations: observations,
                preferredLanguage: .english
            )
        )

        XCTAssertEqual(
            selection.text,
            "The first paragraph continues without terminal punctuation"
        )
        XCTAssertFalse(selection.text.contains("new indented paragraph"))
        XCTAssertEqual(selection.boundingBoxes.count, 2)
    }

    func testPDFOCRSentenceStopsAtLargeParagraphGap() throws {
        let observations = [
            PDFOCRTextObservation(
                text: "A paragraph without punctuation",
                boundingBox: CGRect(x: 0.10, y: 0.82, width: 0.50, height: 0.04)
            ),
            PDFOCRTextObservation(
                text: "A distant paragraph begins here.",
                boundingBox: CGRect(x: 0.10, y: 0.67, width: 0.52, height: 0.04)
            ),
        ]

        let selection = try XCTUnwrap(
            PDFOCRTextSelector.sentence(
                at: CGPoint(x: 0.24, y: 0.84),
                observations: observations,
                preferredLanguage: .english
            )
        )

        XCTAssertEqual(selection.text, "A paragraph without punctuation")
        XCTAssertEqual(selection.boundingBoxes.count, 1)
    }

    func testPDFOCRJapaneseRubyIsExcludedInFavorOfKanjiBase() throws {
        let observations = [
            PDFOCRTextObservation(
                text: "彼は東京へ行った。",
                boundingBox: CGRect(x: 0.10, y: 0.70, width: 0.62, height: 0.055)
            ),
            PDFOCRTextObservation(
                text: "とうきょう",
                boundingBox: CGRect(x: 0.29, y: 0.76, width: 0.16, height: 0.022)
            ),
        ]

        let selection = try XCTUnwrap(
            PDFOCRTextSelector.sentence(
                at: CGPoint(x: 0.36, y: 0.77),
                observations: observations,
                preferredLanguage: .japanese
            )
        )

        XCTAssertEqual(selection.text, "彼は東京へ行った。")
        XCTAssertFalse(selection.text.contains("とうきょう"))
        XCTAssertEqual(selection.boundingBoxes.count, 1)
    }

    func testPDFOCRVerticalKanjiUsesGeometryWithoutLanguageMetadata() throws {
        let observations = [
            PDFOCRTextObservation(
                text: "東京大学",
                boundingBox: CGRect(x: 0.78, y: 0.20, width: 0.04, height: 0.62)
            ),
            PDFOCRTextObservation(
                text: "図書館。次章。",
                boundingBox: CGRect(x: 0.71, y: 0.20, width: 0.04, height: 0.62)
            ),
        ]

        let selection = try XCTUnwrap(
            PDFOCRTextSelector.sentence(
                at: CGPoint(x: 0.80, y: 0.70),
                observations: observations,
                preferredLanguage: nil
            )
        )

        XCTAssertEqual(selection.text, "東京大学図書館。")
        XCTAssertEqual(selection.boundingBoxes.count, 2)
    }

    func testPDFOCRSelectionIgnoresDistantBlankArea() {
        let observations = [
            PDFOCRTextObservation(
                text: "A visible sentence.",
                boundingBox: CGRect(x: 0.10, y: 0.80, width: 0.40, height: 0.05)
            ),
        ]

        XCTAssertNil(
            PDFOCRTextSelector.sentence(
                at: CGPoint(x: 0.92, y: 0.10),
                observations: observations,
                preferredLanguage: .english
            )
        )
    }

    func testPDFOCRPageCoordinateMappingRoundTripsVisibleTap() throws {
        let page = CGRect(x: 40, y: 100, width: 300, height: 500)
        let normalized = try XCTUnwrap(
            PDFOCRPageCoordinateMapper.normalizedPoint(
                CGPoint(x: 100, y: 200),
                in: page
            )
        )

        XCTAssertEqual(normalized.x, 0.2, accuracy: 0.0001)
        XCTAssertEqual(normalized.y, 0.8, accuracy: 0.0001)

        let highlight = try XCTUnwrap(
            PDFOCRPageCoordinateMapper.viewRectangle(
                for: CGRect(x: 0.18, y: 0.78, width: 0.12, height: 0.05),
                in: page
            )
        )
        XCTAssertTrue(highlight.contains(CGPoint(x: 100, y: 200)))
    }

    func testPDFOCRPageCoordinateMappingRejectsOutsideTap() {
        XCTAssertNil(
            PDFOCRPageCoordinateMapper.normalizedPoint(
                CGPoint(x: 8, y: 8),
                in: CGRect(x: 40, y: 100, width: 300, height: 500)
            )
        )
    }

    func testPDFOCRVisibleFirstLineTapSelectsFirstRecognizedSentence() throws {
        let page = CGRect(x: 4, y: 182, width: 394, height: 510)
        let observations = [
            PDFOCRTextObservation(
                text: "The moon rose slowly.",
                boundingBox: CGRect(x: 0.086, y: 0.625, width: 0.324, height: 0.029)
            ),
            PDFOCRTextObservation(
                text: "The room became quiet.",
                boundingBox: CGRect(x: 0.086, y: 0.575, width: 0.348, height: 0.026)
            ),
            PDFOCRTextObservation(
                text: "Tap a sentence to run local OCR.",
                boundingBox: CGRect(x: 0.086, y: 0.399, width: 0.476, height: 0.024)
            ),
        ]
        let firstLinePoint = CGPoint(
            x: page.minX + 0.20 * page.width,
            y: page.minY + (1 - 0.639) * page.height
        )
        let normalized = try XCTUnwrap(
            PDFOCRPageCoordinateMapper.normalizedPoint(firstLinePoint, in: page)
        )
        let selection = try XCTUnwrap(
            PDFOCRTextSelector.sentence(
                at: normalized,
                observations: observations,
                preferredLanguage: .english
            )
        )

        XCTAssertEqual(normalized.y, 0.639, accuracy: 0.0001)
        XCTAssertEqual(selection.text, "The moon rose slowly.")
    }

    func testQuickSentenceModeDefaultsOnAndPersistsExplicitOptOut() throws {
        let suiteName = "JerreaderTests.QuickSentence.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        defaults.removePersistentDomain(forName: suiteName)

        var store: TranslationSettingsStore? = TranslationSettingsStore(
            defaults: defaults,
            credentialStore: TestTranslationCredentialStore()
        )
        XCTAssertEqual(store?.quickSentenceTranslationEnabled, true)
        XCTAssertEqual(store?.translationHapticsEnabled, true)
        XCTAssertEqual(
            store?.disablesTapPageTurnsDuringQuickTranslation,
            true
        )
        XCTAssertEqual(store?.quickTranslationUnit, .sentence)
        store?.quickSentenceTranslationEnabled = false
        store?.quickTranslationUnit = .paragraph
        store?.translationHapticsEnabled = false
        store?.disablesTapPageTurnsDuringQuickTranslation = false
        store = nil

        let restored = TranslationSettingsStore(
            defaults: defaults,
            credentialStore: TestTranslationCredentialStore()
        )
        XCTAssertEqual(restored.quickSentenceTranslationEnabled, false)
        XCTAssertEqual(restored.quickTranslationUnit, .paragraph)
        XCTAssertEqual(restored.translationHapticsEnabled, false)
        XCTAssertEqual(
            restored.disablesTapPageTurnsDuringQuickTranslation,
            false
        )
    }

    func testLanguageDirectionAndCustomAIPromptsPersistAndReachConfiguration()
        throws
    {
        let suiteName = "JerreaderTests.CustomPrompts.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        defaults.removePersistentDomain(forName: suiteName)
        let credentials = TestTranslationCredentialStore()
        var store: TranslationSettingsStore? = TranslationSettingsStore(
            defaults: defaults,
            credentialStore: credentials
        )

        store?.sourceLanguageChoice = .english
        store?.targetLanguage = .japanese
        store?.translationPromptTemplate =
            "Translate {source_language} into {target_language}."
        store?.grammarAnalysisPromptTemplate =
            "Explain {source_language} in {response_language}."
        store?.directAPIKey = "local-test-key"

        XCTAssertEqual(
            store?.directAPIConfiguration?.translationPromptTemplate,
            "Translate {source_language} into {target_language}."
        )
        store = nil

        let restored = TranslationSettingsStore(
            defaults: defaults,
            credentialStore: credentials
        )
        XCTAssertEqual(restored.sourceLanguageChoice, .english)
        XCTAssertEqual(restored.targetLanguage, .japanese)
        XCTAssertEqual(
            AIPromptTemplateDefaults.rendered(
                restored.translationPromptTemplate,
                sourceLanguage: .english,
                targetLanguage: .japanese
            ),
            "Translate 英语 into 日语."
        )
        XCTAssertEqual(
            restored.grammarAnalysisPromptTemplate,
            "Explain {source_language} in {response_language}."
        )
    }

    func testLegacyDefaultGrammarPromptMigratesWithoutOverwritingCustomPrompt() throws {
        let suiteName = "JerreaderTests.GrammarPromptMigration.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        defaults.removePersistentDomain(forName: suiteName)
        defaults.set(
            AIPromptTemplateDefaults.legacyGrammarAnalysis,
            forKey: "translation.prompt.grammarAnalysis"
        )

        var store: TranslationSettingsStore? = TranslationSettingsStore(
            defaults: defaults,
            credentialStore: TestTranslationCredentialStore()
        )
        XCTAssertEqual(
            store?.grammarAnalysisPromptTemplate,
            AIPromptTemplateDefaults.grammarAnalysis
        )
        XCTAssertTrue(
            store?.grammarAnalysisPromptTemplate.contains("关键语法") == true
        )
        XCTAssertTrue(
            store?.grammarAnalysisPromptTemplate.contains("1–3 点") == true
        )

        store?.grammarAnalysisPromptTemplate = "CUSTOM GRAMMAR PROMPT"
        store = nil
        let restored = TranslationSettingsStore(
            defaults: defaults,
            credentialStore: TestTranslationCredentialStore()
        )
        XCTAssertEqual(
            restored.grammarAnalysisPromptTemplate,
            "CUSTOM GRAMMAR PROMPT"
        )
    }

    func testDirectAPIKeysAreKeptSeparateForEachProvider() throws {
        let suiteName = "JerreaderTests.DirectAPI.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        defaults.removePersistentDomain(forName: suiteName)
        let credentials = TestTranslationCredentialStore()
        let store = TranslationSettingsStore(
            defaults: defaults,
            credentialStore: credentials
        )

        store.directAPIProvider = .openAI
        store.directAPIKey = "openai-local-key"
        store.directAPIModel = "openai-model"
        store.directAPIProvider = .deepSeek
        XCTAssertEqual(store.directAPIKey, "")
        store.directAPIKey = "deepseek-local-key"
        store.directAPIProvider = .openAI

        XCTAssertEqual(store.directAPIKey, "openai-local-key")
        XCTAssertEqual(store.directAPIModel, "openai-model")
        XCTAssertEqual(store.directAPIConfiguration?.provider, .openAI)
    }

    func testDirectAPIDefaultsStartWithDeepSeekAndPinClaudeChatGPTAndDeepSeek() throws {
        let suiteName = "JerreaderTests.DirectDefaults.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        defaults.removePersistentDomain(forName: suiteName)
        let store = TranslationSettingsStore(
            defaults: defaults,
            credentialStore: TestTranslationCredentialStore()
        )

        XCTAssertEqual(store.provider, .apple)
        XCTAssertEqual(store.directAPIProvider, .deepSeek)
        XCTAssertEqual(store.directAPIModel, "deepseek-flash")
        XCTAssertNil(store.directAPIConfiguration)
        XCTAssertEqual(
            Array(DirectAIProviderChoice.presets.prefix(3)),
            [.anthropic, .openAI, .deepSeek]
        )
        XCTAssertEqual(DirectAIProviderChoice.anthropic.defaultModel, "claude-haiku-5-5")
        XCTAssertEqual(DirectAIProviderChoice.kimi.defaultModel, "kimi-k3.1-pro")

        store.directAPIProvider = .kimi
        store.directAPIKey = "local-kimi-key"
        let configuration = try XCTUnwrap(store.directAPIConfiguration)
        XCTAssertEqual(configuration.provider, .kimi)
        XCTAssertEqual(configuration.model, "kimi-k3.1-pro")
        XCTAssertEqual(configuration.style, .chatCompletions)
        XCTAssertEqual(
            configuration.endpoint.absoluteString,
            "https://api.moonshot.cn/v1/chat/completions"
        )
    }

    // 2.0.1: restoring a backup reloads the settings. The reload rebuilt the
    // list of ready providers from API keys alone, and the ChatGPT plan has
    // none, so a signed-in plan showed as 未设置 until the app was restarted.
    func testReloadingSettingsKeepsASignedInChatGPTPlanReady() throws {
        let suiteName = "JerreaderTests.PlanReload.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        defaults.removePersistentDomain(forName: suiteName)
        let store = TranslationSettingsStore(
            defaults: defaults,
            credentialStore: TestTranslationCredentialStore()
        )
        XCTAssertTrue(try store.addProvider(.preset(.anthropic), key: "claude-local-key"))
        store.chatGPTPlanSessionChanged(
            ChatGPTPlanAccount(email: "reader@example.test", planType: "plus")
        )
        XCTAssertTrue(store.keyedProviderIDs.contains(TranslationSettingsStore.chatGPTPlanID))

        store.reloadNonSensitivePreferences()

        XCTAssertTrue(store.keyedProviderIDs.contains(TranslationSettingsStore.chatGPTPlanID))
        XCTAssertTrue(store.keyedProviderIDs.contains("anthropic"))

        // Signed out, a reload must not bring it back.
        store.chatGPTPlanSignedOut()
        store.reloadNonSensitivePreferences()
        XCTAssertFalse(store.keyedProviderIDs.contains(TranslationSettingsStore.chatGPTPlanID))
    }

    // 2.0.1: signing in to the plan forced it into use by saying the provider
    // in use had no key. That also dropped a default DeepSeek the user had
    // already given a key, so it had to be added and keyed again to go back.
    func testSigningInToThePlanKeepsADefaultProviderThatHasAKey() throws {
        let account = ChatGPTPlanAccount(email: "reader@example.test", planType: "plus")
        let models = [ChatGPTPlanModel(slug: "gpt-plan-model", displayName: "Plan Model")]
        let planID = TranslationSettingsStore.chatGPTPlanID
        let defaultID = DirectAIProviderChoice.defaultProvider.rawValue

        let keyedSuite = "JerreaderTests.PlanTakesOver.\(UUID().uuidString)"
        let keyedDefaults = try XCTUnwrap(UserDefaults(suiteName: keyedSuite))
        defer { keyedDefaults.removePersistentDomain(forName: keyedSuite) }
        keyedDefaults.removePersistentDomain(forName: keyedSuite)
        let keyed = TranslationSettingsStore(
            defaults: keyedDefaults,
            credentialStore: TestTranslationCredentialStore()
        )
        try keyed.saveKey("default-local-key", for: defaultID)
        keyed.chatGPTPlanSignedIn(account, models: models)
        XCTAssertEqual(keyed.aiProviders.activeID, planID)
        XCTAssertEqual(keyed.aiProviders.entries.map(\.id), [defaultID, planID])
        XCTAssertEqual(keyed.apiKey(for: defaultID), "default-local-key")

        // With no key the untouched default still gives way, as before.
        let bareSuite = "JerreaderTests.PlanReplaces.\(UUID().uuidString)"
        let bareDefaults = try XCTUnwrap(UserDefaults(suiteName: bareSuite))
        defer { bareDefaults.removePersistentDomain(forName: bareSuite) }
        bareDefaults.removePersistentDomain(forName: bareSuite)
        let bare = TranslationSettingsStore(
            defaults: bareDefaults,
            credentialStore: TestTranslationCredentialStore()
        )
        bare.chatGPTPlanSignedIn(account, models: models)
        XCTAssertEqual(bare.aiProviders.activeID, planID)
        XCTAssertEqual(bare.aiProviders.entries.map(\.id), [planID])

        // Without a model the plan cannot translate, so nothing changes hands.
        var waiting = AIProviderSettings.fresh
        let empty = AIProviderEntry(
            id: planID, kind: .chatGPTPlan, name: nil,
            baseURL: DirectAIProviderChoice.chatGPTPlan.defaultBaseURL, model: "", models: []
        )
        let inUse = waiting.add(empty, activeHasKey: true, takesOver: false)
        XCTAssertFalse(inUse)
        XCTAssertEqual(waiting.activeID, defaultID)
        XCTAssertEqual(waiting.entries.map(\.id), [defaultID, planID])
    }

    func testAddingProviderPutsItInUseOnlyWhenTheModelInUseHasNoKey() throws {
        let suiteName = "JerreaderTests.AIProviders.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        defaults.removePersistentDomain(forName: suiteName)
        let store = TranslationSettingsStore(
            defaults: defaults,
            credentialStore: TestTranslationCredentialStore()
        )

        // The untouched default gives way to the first provider with a key.
        XCTAssertTrue(try store.addProvider(.preset(.anthropic), key: " claude-local-key "))
        XCTAssertEqual(store.aiProviders.activeID, "anthropic")
        XCTAssertEqual(store.aiProviders.entries.map(\.id), ["anthropic"])
        XCTAssertEqual(store.apiKey(for: "anthropic"), "claude-local-key")
        XCTAssertEqual(store.keyedProviderIDs, ["anthropic"])
        XCTAssertEqual(
            store.directAPIConfiguration?.endpoint.absoluteString,
            "https://api.anthropic.com/v1/messages"
        )
        XCTAssertEqual(store.directAPIConfiguration?.style, .anthropicMessages)

        // A second provider is kept, while the one in use stays in use.
        XCTAssertFalse(try store.addProvider(.preset(.openAI), key: "openai-local-key"))
        XCTAssertEqual(store.aiProviders.activeID, "anthropic")
        XCTAssertEqual(store.aiProviders.entries.map(\.id), ["anthropic", "openAI"])

        XCTAssertThrowsError(try store.removeProvider("anthropic")) { error in
            XCTAssertEqual(error as? AIProviderSettingsError, .removingActiveProvider)
        }
        store.changeProviders { $0.activate("openAI", model: "gpt-6.1-sol") }
        XCTAssertEqual(store.directAPIConfiguration?.model, "gpt-6.1-sol")
        XCTAssertEqual(
            store.directAPIConfiguration?.endpoint.absoluteString,
            "https://api.openai.com/v1/responses"
        )
        try store.removeProvider("anthropic")
        XCTAssertEqual(store.aiProviders.entries.map(\.id), ["openAI"])
        XCTAssertEqual(store.apiKey(for: "anthropic"), "")
        XCTAssertFalse(store.keyedProviderIDs.contains("anthropic"))

        XCTAssertThrowsError(
            try store.addProvider(
                AIProviderEntry(
                    id: AIProviderEntry.newCustomID(), kind: .openAICompatible, name: "Plain",
                    baseURL: "http://plain.example.test/v1", model: "m",
                    models: [AIModelEntry(id: "m", style: .chatCompletions)]
                ),
                key: "plain-key"
            )
        ) { error in
            XCTAssertEqual(error as? AIProviderSettingsError, .invalidAddress)
        }

        // Providers and their models come back on the next launch; keys stay in the keychain.
        let saved = try XCTUnwrap(defaults.string(forKey: "translation.aiProviders.v1"))
        XCTAssertFalse(saved.contains("openai-local-key"))
        let reopened = TranslationSettingsStore(
            defaults: defaults,
            credentialStore: TestTranslationCredentialStore()
        )
        XCTAssertEqual(reopened.aiProviders, store.aiProviders)
    }

    func testLegacyDirectAPISettingsMigrateWithTheirModelAndRequestURL() throws {
        let suiteName = "JerreaderTests.AIProviderMigration.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }
        defaults.removePersistentDomain(forName: suiteName)
        defaults.set("anthropic", forKey: "translation.directAPI.provider")
        defaults.set("claude-legacy", forKey: "translation.directAPI.model.anthropic")
        defaults.set(
            "https://compatible.example.test/v1/chat/completions",
            forKey: "translation.directAPI.endpoint.openAICompatible"
        )
        defaults.set("compatible-model", forKey: "translation.directAPI.model.openAICompatible")
        let credentials = TestTranslationCredentialStore()
        try credentials.saveSecret("legacy-claude-key", account: "direct-api-anthropic")

        let store = TranslationSettingsStore(defaults: defaults, credentialStore: credentials)

        XCTAssertEqual(store.aiProviders.entries.map(\.id), ["anthropic", "openAICompatible"])
        XCTAssertEqual(store.directAPIProvider, .anthropic)
        XCTAssertEqual(store.directAPIKey, "legacy-claude-key")
        let configuration = try XCTUnwrap(store.directAPIConfiguration)
        XCTAssertEqual(configuration.model, "claude-legacy")
        XCTAssertEqual(configuration.style, .anthropicMessages)
        XCTAssertEqual(configuration.endpoint.absoluteString, "https://api.anthropic.com/v1/messages")
        let compatible = try XCTUnwrap(store.aiProviders.entry("openAICompatible"))
        XCTAssertEqual(compatible.baseURL, "https://compatible.example.test/v1")
        XCTAssertEqual(compatible.activeModel, AIModelEntry(id: "compatible-model", style: .chatCompletions))
        XCTAssertNotNil(defaults.string(forKey: "translation.aiProviders.v1"))
    }

    func testEveryDirectAIProviderHasLocalAssetSlotAndReadableFallbackMark() {
        let providers = DirectAIProviderChoice.allCases
        XCTAssertTrue(
            providers.allSatisfy { $0.localLogoAssetName.hasPrefix("ProviderLogo") }
        )
        XCTAssertTrue(providers.allSatisfy { !$0.fallbackMark.isEmpty })
        XCTAssertEqual(Set(providers.map(\.fallbackMark)).count, providers.count)
    }

    func testTransientFailureRetriesOnceAndThenCachesTheResult() async throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }
        let service = FlakyTranslationService()

        model.requestTranslation(for: selection("Retry this sentence."))
        await model.performPendingTranslation(using: service)

        let callCount = await service.numberOfCalls()
        XCTAssertEqual(callCount, 2)
        guard case let .success(_, result, _) = model.translationState else {
            return XCTFail("The second attempt should complete the translation")
        }
        XCTAssertEqual(result.translatedText, "重试成功。")
    }

    func testInvisibleProviderResultRetriesAndNeverBecomesBlankSuccess() async throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }
        let service = InvisibleThenValidTranslationService()

        model.requestTranslation(for: selection("Recover the visible translation."))
        await model.performPendingTranslation(using: service)

        let callCount = await service.numberOfCalls()
        XCTAssertEqual(callCount, 2)
        guard case let .success(_, result, _) = model.translationState else {
            return XCTFail("A visible retry result should replace the empty response")
        }
        XCTAssertEqual(result.translatedText, "恢复后的可见译文。")
    }

    func testTransientFailureSwitchesToConfiguredFallbackOnlyOnce() async throws {
        let (model, container, _) = try makeReaderModel(
            backendTranslationServiceFactory: { _ in
                SuspendedTranslationService()
            }
        )
        defer { withExtendedLifetime(container) {} }
        model.translationSettings.provider = .apple
        model.translationSettings.backendEndpoint = "https://translation.invalid/v1/translate"
        model.translationSettings.fallbackProvider = .backendProxy
        model.translationSettings.automaticRetryEnabled = false

        model.requestTranslation(for: selection("Use the fallback."))
        await model.performPendingTranslation(
            using: FailingTranslationService(error: .temporarilyUnavailable)
        )

        guard case let .loading(request) = model.translationState else {
            return XCTFail("A configured fallback should begin a fresh request")
        }
        XCTAssertEqual(request.provider, .backendProxy)
        XCTAssertTrue(request.didUseFallback)
        model.close()
    }

    func testReadingBookmarkCanBeAddedAndRemovedAtAStableLocation() throws {
        let container = try ModelContainer(
            for: BookRecord.self,
            ReadingBookmarkRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
        let book = BookRecord(
            title: "Bookmark Test",
            author: "Reader",
            localFileName: "bookmark.epub",
            fileFingerprint: "bookmark-test"
        )
        container.mainContext.insert(book)
        let store = ReadingBookmarkStore(modelContext: container.mainContext)
        let locator = Locator(
            href: try XCTUnwrap(AnyURL(string: "chapter-1.xhtml")),
            mediaType: .xhtml,
            title: "第一章",
            locations: .init(progression: 0.25, totalProgression: 0.4, position: 18),
            text: .init(after: " after", before: "Before ", highlight: "selected")
        )

        XCTAssertTrue(try store.toggle(book: book, locator: locator, chapterTitle: "第一章"))
        XCTAssertTrue(store.isBookmarked(bookID: book.id, locator: locator))
        let bookmarks = store.bookmarks(for: book.id)
        XCTAssertEqual(bookmarks.count, 1)
        XCTAssertEqual(bookmarks.first?.excerpt, "Before selected after")
        XCTAssertEqual(bookmarks.first?.progress, 0.4)

        XCTAssertFalse(try store.toggle(book: book, locator: locator, chapterTitle: "第一章"))
        XCTAssertTrue(store.bookmarks(for: book.id).isEmpty)
    }

    func testReadingAnnotationRoundTripUpdatesInsteadOfDuplicating() throws {
        let container = try ModelContainer(
            for: BookRecord.self,
            ReadingAnnotationRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
        let book = BookRecord(
            title: "Annotation Test",
            author: "Reader",
            localFileName: "annotation.epub",
            fileFingerprint: "annotation-test"
        )
        container.mainContext.insert(book)
        let store = ReadingAnnotationStore(modelContext: container.mainContext)
        let locator = Locator(
            href: try XCTUnwrap(AnyURL(string: "chapter-2.xhtml")),
            mediaType: .xhtml,
            title: "第二章",
            locations: .init(progression: 0.4, totalProgression: 0.55),
            text: .init(
                after: " The room became quiet.",
                before: "Before this, ",
                highlight: "the lamp came on."
            )
        )
        let locatorJSON = try XCTUnwrap(locator.readerJSONString)

        let first = try store.save(
            book: book,
            locatorJSON: locatorJSON,
            anchorJSON: nil,
            selectedText: "the lamp came on.",
            noteText: "",
            color: .yellow,
            chapterTitle: "第二章",
            progress: 0.55
        )
        let updated = try store.save(
            book: book,
            locatorJSON: locatorJSON,
            anchorJSON: #"{"pageIndex":1}"#,
            selectedText: "  the lamp came on. ",
            noteText: "这里照应上一段。",
            color: .blue,
            chapterTitle: "第二章",
            progress: 0.56
        )

        XCTAssertEqual(updated.id, first.id)
        XCTAssertEqual(store.annotations(for: book.id).count, 1)
        XCTAssertEqual(updated.noteText, "这里照应上一段。")
        XCTAssertEqual(updated.color, .blue)
        XCTAssertEqual(updated.progress, 0.56, accuracy: 0.0001)
        XCTAssertEqual(updated.anchorJSON, #"{"pageIndex":1}"#)
        XCTAssertEqual(
            store.annotation(
                bookID: book.id,
                locatorJSON: locatorJSON,
                selectedText: "the lamp came on."
            )?.id,
            first.id
        )

        try store.delete(updated)
        XCTAssertTrue(store.annotations(for: book.id).isEmpty)
    }

    func testReadingAnnotationUsesSemanticLocatorIdentityAndPreservesParagraphs() throws {
        let container = try ModelContainer(
            for: BookRecord.self,
            ReadingAnnotationRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
        let book = BookRecord(
            title: "Long Reading",
            author: "Reader",
            localFileName: "long.epub",
            fileFingerprint: "long-reading-test"
        )
        container.mainContext.insert(book)
        let store = ReadingAnnotationStore(modelContext: container.mainContext)
        let compactLocator = #"{"href":"chapter.xhtml","locations":{"progression":0.42}}"#
        let reorderedLocator = """
        {
          "locations" : { "progression" : 0.42 },
          "href" : "chapter.xhtml"
        }
        """

        let first = try store.save(
            book: book,
            locatorJSON: compactLocator,
            anchorJSON: nil,
            selectedText: "第一段。\r\n第二段。",
            noteText: "  保留\n笔记换行。  ",
            color: .mint,
            chapterTitle: " ",
            progress: .nan
        )
        let updated = try store.save(
            book: book,
            locatorJSON: reorderedLocator,
            anchorJSON: nil,
            selectedText: "第一段。 第二段。",
            noteText: "更新",
            color: .purple,
            chapterTitle: "第三章",
            progress: 1.4
        )

        XCTAssertEqual(updated.id, first.id)
        XCTAssertEqual(store.annotations(for: book.id).count, 1)
        XCTAssertEqual(first.progress, 1)
        XCTAssertEqual(first.noteText, "更新")
        XCTAssertEqual(first.chapterTitle, "第三章")
        XCTAssertEqual(first.color, .purple)
    }

    func testReadingAnnotationPreservesDisplayLineBreaksAndClampsInvalidProgress() throws {
        let container = try ModelContainer(
            for: BookRecord.self,
            ReadingAnnotationRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
        let book = BookRecord(
            title: "Paragraphs",
            author: "Reader",
            localFileName: "paragraphs.epub",
            fileFingerprint: "paragraph-test"
        )
        container.mainContext.insert(book)
        let store = ReadingAnnotationStore(modelContext: container.mainContext)

        let record = try store.save(
            book: book,
            locatorJSON: #"{"href":"p.xhtml"}"#,
            anchorJSON: nil,
            selectedText: "  First paragraph.\r\nSecond paragraph.  ",
            noteText: "  line one\rline two  ",
            color: .yellow,
            chapterTitle: "",
            progress: .nan
        )

        XCTAssertEqual(record.selectedText, "First paragraph.\nSecond paragraph.")
        XCTAssertEqual(record.noteText, "line one\nline two")
        XCTAssertEqual(record.chapterTitle, book.title)
        XCTAssertEqual(record.progress, 0)
    }

    func testReadingAnnotationDeleteAllOnlyRemovesRequestedBook() throws {
        let container = try ModelContainer(
            for: BookRecord.self,
            ReadingAnnotationRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
        let firstBook = BookRecord(
            title: "First",
            author: "Reader",
            localFileName: "first.epub",
            fileFingerprint: "annotation-first"
        )
        let secondBook = BookRecord(
            title: "Second",
            author: "Reader",
            localFileName: "second.epub",
            fileFingerprint: "annotation-second"
        )
        container.mainContext.insert(firstBook)
        container.mainContext.insert(secondBook)
        let store = ReadingAnnotationStore(modelContext: container.mainContext)
        for book in [firstBook, secondBook] {
            try store.save(
                book: book,
                locatorJSON: #"{"href":"chapter.xhtml"}"#,
                anchorJSON: nil,
                selectedText: "Marked sentence.",
                noteText: "",
                color: .blue,
                chapterTitle: "正文",
                progress: 0.2
            )
        }

        try store.deleteAll(for: firstBook.id)

        XCTAssertTrue(store.annotations(for: firstBook.id).isEmpty)
        XCTAssertEqual(store.annotations(for: secondBook.id).count, 1)
    }

    func testPDFAnnotationAnchorRoundTripsNormalizedGeometry() throws {
        let anchor = ReaderPDFAnnotationAnchor(
            pageIndex: 7,
            coordinateSpace: .vision,
            rectangles: [
                CGRect(x: 0.12, y: 0.68, width: 0.44, height: 0.05),
                CGRect(x: 0.12, y: 0.61, width: 0.31, height: 0.05),
            ]
        )

        let decoded = try XCTUnwrap(
            ReaderPDFAnnotationAnchor(jsonString: anchor.jsonString)
        )

        XCTAssertEqual(decoded, anchor)
        XCTAssertEqual(decoded.rectangles.map(\.cgRect), anchor.rectangles.map(\.cgRect))
    }

    func testRepeatedEquivalentSelectionKeepsCurrentTranslationRequest() throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }

        model.requestTranslation(for: selection("Translate this sentence."))
        let firstRequestID = model.translationState.request?.id
        model.requestTranslation(for: selection("  Translate this   sentence.  "))

        XCTAssertEqual(model.translationState.request?.id, firstRequestID)
    }

    func testCardAndFavoriteUseOnlyLocalDictionaryEvenOnMiss() async throws {
        struct Miss: LexicalLookupService {
            func lookup(word: String, sentenceContext: String?, language: LanguageCode) async throws -> WordExplanation {
                XCTFail("Displaying or saving a translation must never call the full dictionary")
                throw CancellationError()
            }
            func localLookup(word: String, sentenceContext: String?, language: LanguageCode) async -> WordExplanation? { nil }
        }
        let (model, container, _) = try makeReaderModel(lexicalLookupService: Miss())
        defer { withExtendedLifetime(container) {} }
        model.requestTranslation(for: selection("reader"))
        await model.performPendingTranslation(using: MockTranslationService())
        model.addCurrentSelectionToVocabulary()
        for _ in 0 ..< 100 where !model.isCurrentSelectionInVocabulary {
            try await Task.sleep(for: .milliseconds(10))
        }
        let records = try container.mainContext.fetch(FetchDescriptor<WordLookupRecord>())
        let record = try XCTUnwrap(records.first)
        XCTAssertEqual(records.count, 1)
        XCTAssertEqual(record.lookupCount, 1)
        XCTAssertTrue(record.isFavorite)
        XCTAssertFalse(record.definitions.isEmpty)
        XCTAssertEqual(record.usageNote, "从阅读正文加入；释义来自本次译文。")
    }

    func testReaderWordCanBeAddedDirectlyToVocabularyWithCurrentTranslation() async throws {
        let (model, container, book) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }

        model.requestTranslation(for: selection("reader"))
        await model.performPendingTranslation(using: MockTranslationService())
        XCTAssertTrue(model.canAddCurrentSelectionToVocabulary)

        model.addCurrentSelectionToVocabulary()
        for _ in 0 ..< 20 where !model.isCurrentSelectionInVocabulary {
            await Task.yield()
        }

        let records = try container.mainContext.fetch(
            FetchDescriptor<WordLookupRecord>()
        )
        let record = try XCTUnwrap(records.first)
        XCTAssertEqual(records.count, 1)
        XCTAssertEqual(record.surfaceForm, "reader")
        XCTAssertTrue(record.isFavorite)
        XCTAssertEqual(record.sourceBookID, book.id)
        XCTAssertEqual(record.sourceBookTitle, book.title)
        XCTAssertTrue(model.isCurrentSelectionInVocabulary)
    }

    func testRepeatedEquivalentSelectionMovesOverlayWithoutNewTranslationRequest() throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }
        let firstFrame = CGRect(x: 30, y: 110, width: 90, height: 24)
        let movedFrame = CGRect(x: 210, y: 560, width: 120, height: 48)

        model.requestTranslation(
            for: ReaderSelectionPayload(
                text: "Translate this sentence.",
                locatorJSON: "selection-location",
                frame: firstFrame
            )
        )
        let firstRequestID = model.translationState.request?.id

        model.requestTranslation(
            for: ReaderSelectionPayload(
                text: "  Translate this sentence.  ",
                locatorJSON: "selection-location",
                frame: movedFrame
            )
        )

        XCTAssertEqual(model.translationState.request?.id, firstRequestID)
        XCTAssertEqual(model.translationAnchorFrame, movedFrame)
        XCTAssertEqual(model.translationState.request?.selectionFrame, firstFrame)
    }

    func testThreeInteractionLayersShareRequestWithinTheSameChapter() throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }
        let firstFrame = CGRect(x: 40, y: 180, width: 190, height: 24)
        let movedFrame = CGRect(x: 55, y: 190, width: 210, height: 44)
        let currentLocation = #"{"href":"chapter-1.xhtml","locations":{"progression":0.2}}"#
        let selectionLocation = #"{"href":"chapter-1.xhtml","locations":{"progression":0.24},"text":{"highlight":"The sky was clear."}}"#

        model.requestTranslation(
            for: ReaderSelectionPayload(
                text: "The sky was clear.",
                contextText: "Earlier. The sky was clear. Later.",
                locatorJSON: currentLocation,
                frame: firstFrame,
                trigger: .quickSentence
            )
        )
        let firstRequestID = model.translationState.request?.id

        model.requestTranslation(
            for: ReaderSelectionPayload(
                text: "The sky was clear.",
                contextText: "Different Readium context around the same sentence.",
                locatorJSON: selectionLocation,
                frame: movedFrame,
                trigger: .preciseSelection
            )
        )

        XCTAssertEqual(model.translationState.request?.id, firstRequestID)
        XCTAssertEqual(model.translationAnchorFrame, movedFrame)
    }

    func testSameTextAtDifferentBookLocationCreatesFreshContextualRequest() throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }

        model.requestTranslation(
            for: ReaderSelectionPayload(
                text: "Repeated sentence.",
                locatorJSON: "chapter-1-location",
                frame: CGRect(x: 30, y: 110, width: 120, height: 24)
            )
        )
        let firstRequestID = model.translationState.request?.id

        model.requestTranslation(
            for: ReaderSelectionPayload(
                text: "Repeated sentence.",
                locatorJSON: "chapter-2-location",
                frame: CGRect(x: 30, y: 510, width: 120, height: 24)
            )
        )

        XCTAssertNotEqual(model.translationState.request?.id, firstRequestID)
        XCTAssertEqual(
            model.translationState.request?.locatorJSON,
            "chapter-2-location"
        )
    }

    func testSelectionValidationAcceptsTwoThousandAndRejectsTwoThousandOneCharacters() throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }

        model.requestTranslation(for: selection(String(repeating: "a", count: 2_000)))
        guard case let .loading(request) = model.translationState else {
            return XCTFail("A 2,000-character selection should be accepted")
        }
        XCTAssertEqual(request.sourceText.count, 2_000)

        model.dismissTranslation()
        model.requestTranslation(for: selection(String(repeating: "a", count: 2_001)))
        guard case let .failure(_, error) = model.translationState else {
            return XCTFail("A 2,001-character selection should be rejected")
        }
        XCTAssertEqual(error, .textTooLong(limit: 2_000))
    }

    func testEmptyAndUnsupportedSelectionsProduceTypedErrors() throws {
        let (englishModel, englishContainer, _) = try makeReaderModel()
        defer { withExtendedLifetime(englishContainer) {} }
        englishModel.requestTranslation(for: selection(" \n\t "))
        guard case let .failure(_, emptyError) = englishModel.translationState else {
            return XCTFail("An empty selection should fail")
        }
        XCTAssertEqual(emptyError, .emptySelection)

        let (unknownModel, unknownContainer, _) = try makeReaderModel(bookLanguage: nil)
        defer { withExtendedLifetime(unknownContainer) {} }
        unknownModel.requestTranslation(for: selection("12345。"))
        guard case let .failure(_, languageError) = unknownModel.translationState else {
            return XCTFail("An unsupported language should fail")
        }
        XCTAssertEqual(languageError, .unsupportedLanguage)
    }

    func testSelectionContextIsRetainedInTranslationRequest() throws {
        let (model, container, book) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }
        let frame = CGRect(x: 18, y: 42, width: 160, height: 28)
        let payload = ReaderSelectionPayload(
            text: "  A selected sentence.  ",
            contextText: "Before it. A selected sentence. After it.",
            locatorJSON: "{\"href\":\"chapter-1.xhtml\"}",
            frame: frame,
            trigger: .quickSentence
        )

        model.requestTranslation(for: payload)
        guard case let .loading(request) = model.translationState else {
            return XCTFail("A valid selection should create a loading request")
        }

        XCTAssertEqual(request.bookID, book.id)
        XCTAssertEqual(request.sourceText, "A selected sentence.")
        XCTAssertEqual(request.contextText, "Before it. A selected sentence. After it.")
        XCTAssertEqual(request.targetLanguage, .simplifiedChinese)
        XCTAssertEqual(request.provider, .apple)
        XCTAssertEqual(request.providerIdentifier, TranslationCacheStore.appleProviderIdentifier)
        XCTAssertEqual(request.locatorJSON, payload.locatorJSON)
        XCTAssertEqual(request.selectionFrame, frame)
        XCTAssertEqual(request.trigger, .quickSentence)
    }

    func testContextIsForwardedToContextAwareTranslationService() async throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }
        let service = RecordingTranslationService()
        let context = "The room was dark. It was light enough to read by the window."

        model.requestTranslation(
            for: ReaderSelectionPayload(
                text: "It was light enough to read by the window.",
                contextText: context,
                locatorJSON: "context-location",
                frame: nil,
                trigger: .quickSentence
            )
        )
        await model.performPendingTranslation(using: service)

        let capturedContext = await service.lastContext()
        XCTAssertEqual(capturedContext, context)
    }

    func testSameSourceAndTargetLanguageFailsBeforeServiceRequest() throws {
        let (model, container, _) = try makeReaderModel(bookLanguage: "en")
        defer { withExtendedLifetime(container) {} }
        model.translationSettings.targetLanguage = .english

        model.requestTranslation(for: selection("This is already English."))

        guard case let .failure(_, error) = model.translationState else {
            return XCTFail("The same source and target should fail immediately")
        }
        XCTAssertEqual(error, .sameLanguage)
    }

    func testCacheHitDoesNotCallTranslationService() async throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }
        let store = TranslationCacheStore(modelContext: container.mainContext)
        XCTAssertTrue(store.store(makeResult(sourceText: "Already translated.")))
        let service = RecordingTranslationService()

        model.requestTranslation(for: selection("Already translated."))
        await model.performPendingTranslation(using: service)

        guard case let .success(_, result, source) = model.translationState else {
            return XCTFail("A cache hit should immediately succeed")
        }
        XCTAssertTrue(result.isFromCache)
        XCTAssertEqual(source, .cache)
        let callCount = await service.numberOfCalls()
        XCTAssertEqual(callCount, 0)
    }

    func testCacheMissCallsServiceOnceAndPersistsResult() async throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }
        let service = RecordingTranslationService()

        model.requestTranslation(for: selection("Translate this sentence."))
        await model.performPendingTranslation(using: service)

        guard case let .success(_, result, source) = model.translationState else {
            return XCTFail("A cache miss should succeed through the service")
        }
        XCTAssertEqual(result.translatedText, "译文：Translate this sentence.")
        XCTAssertEqual(source, .appleTranslation)
        let callCount = await service.numberOfCalls()
        XCTAssertEqual(callCount, 1)

        let records = try container.mainContext.fetch(
            FetchDescriptor<TranslationCacheRecord>()
        )
        XCTAssertEqual(records.count, 1)
        XCTAssertEqual(records.first?.sourceText, "Translate this sentence.")
    }

    func testAppleCacheIsSharedAcrossInteractionContexts() async throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }
        let service = RecordingTranslationService()

        model.requestTranslation(
            for: ReaderSelectionPayload(
                text: "A shared sentence.",
                contextText: "First paragraph context.",
                locatorJSON: #"{"href":"chapter-1.xhtml"}"#,
                frame: nil,
                trigger: .quickSentence
            )
        )
        await model.performPendingTranslation(using: service)
        model.dismissTranslation()

        model.requestTranslation(
            for: ReaderSelectionPayload(
                text: "A shared sentence.",
                contextText: "A different selection context.",
                locatorJSON: #"{"href":"chapter-2.xhtml"}"#,
                frame: nil,
                trigger: .preciseSelection
            )
        )
        await model.performPendingTranslation(using: service)

        guard case let .success(_, result, source) = model.translationState else {
            return XCTFail("The second interaction should reuse the Apple cache")
        }
        XCTAssertTrue(result.isFromCache)
        XCTAssertEqual(source, .cache)
        let callCount = await service.numberOfCalls()
        XCTAssertEqual(callCount, 1)

        let records = try container.mainContext.fetch(
            FetchDescriptor<TranslationCacheRecord>()
        )
        XCTAssertEqual(records.count, 1)
    }

    func testForcedRetryBypassesExistingCache() async throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }
        let store = TranslationCacheStore(modelContext: container.mainContext)
        XCTAssertTrue(store.store(makeResult(sourceText: "Use a fresh translation.")))
        let service = RecordingTranslationService()

        model.requestTranslation(for: selection("Use a fresh translation."))
        guard case .success = model.translationState else {
            return XCTFail("The first result should come from cache")
        }

        model.retryTranslation()
        await model.performPendingTranslation(using: service)

        guard case let .success(_, result, source) = model.translationState else {
            return XCTFail("Forced retry should complete")
        }
        XCTAssertFalse(result.isFromCache)
        XCTAssertEqual(source, .appleTranslation)
        let callCount = await service.numberOfCalls()
        XCTAssertEqual(callCount, 1)
    }

    func testManualRetranslationHasPerTextCooldownAndCannotStartConcurrentRequest() async throws {
        let timing = ReaderTranslationTiming(
            appleLaunchRetryDelay: .seconds(1),
            appleLaunchTimeout: .seconds(1),
            appleRequestTimeout: .seconds(1),
            backendRequestTimeout: .seconds(1),
            manualRetryCooldown: .milliseconds(120)
        )
        let (model, container, _) = try makeReaderModel(translationTiming: timing)
        defer { withExtendedLifetime(container) {} }
        let store = TranslationCacheStore(modelContext: container.mainContext)
        XCTAssertTrue(store.store(makeResult(sourceText: "Retry only once.")))
        let service = RecordingTranslationService()

        model.requestTranslation(for: selection("Retry only once."))
        XCTAssertTrue(model.canRetryTranslation)

        model.retryTranslation()
        guard case let .loading(firstRetry) = model.translationState else {
            return XCTFail("The first manual retranslation should start")
        }
        XCTAssertTrue(model.isTranslationRetryCoolingDown)
        XCTAssertFalse(model.canRetryTranslation)

        // A second tap while the first provider request is loading must be a
        // no-op; in particular it must not replace the request ID.
        model.retryTranslation()
        XCTAssertEqual(model.translationState.request?.id, firstRetry.id)

        await model.performPendingTranslation(using: service)
        guard case let .success(completedRetry, _, _) = model.translationState else {
            return XCTFail("The first manual retranslation should complete")
        }
        XCTAssertEqual(completedRetry.id, firstRetry.id)
        XCTAssertTrue(model.isTranslationRetryCoolingDown)

        // Success exposes the button again, so the cooldown itself must still
        // prevent duplicate paid requests for the same text.
        model.retryTranslation()
        XCTAssertEqual(model.translationState.request?.id, firstRetry.id)
        let callCountDuringCooldown = await service.numberOfCalls()
        XCTAssertEqual(callCountDuringCooldown, 1)

        try await Task.sleep(for: .milliseconds(180))
        XCTAssertFalse(model.isTranslationRetryCoolingDown)
        XCTAssertTrue(model.canRetryTranslation)

        model.retryTranslation()
        guard case let .loading(secondRetry) = model.translationState else {
            return XCTFail("Retranslation should be available after cooldown")
        }
        XCTAssertNotEqual(secondRetry.id, firstRetry.id)
        model.dismissTranslation()
    }

    func testManualRetranslationCooldownDoesNotBlockDifferentText() throws {
        let timing = ReaderTranslationTiming(
            appleLaunchRetryDelay: .seconds(1),
            appleLaunchTimeout: .seconds(1),
            appleRequestTimeout: .seconds(1),
            backendRequestTimeout: .seconds(1),
            manualRetryCooldown: .seconds(5)
        )
        let (model, container, _) = try makeReaderModel(translationTiming: timing)
        defer { withExtendedLifetime(container) {} }
        let store = TranslationCacheStore(modelContext: container.mainContext)
        XCTAssertTrue(store.store(makeResult(sourceText: "First cached sentence.")))
        XCTAssertTrue(store.store(makeResult(sourceText: "Second cached sentence.")))

        model.requestTranslation(for: selection("First cached sentence."))
        model.retryTranslation()
        XCTAssertTrue(model.isTranslationRetryCoolingDown)

        model.requestTranslation(for: selection("Second cached sentence."))
        guard case let .success(request, _, .cache) = model.translationState else {
            return XCTFail("A different cached sentence should open immediately")
        }
        XCTAssertEqual(request.sourceText, "Second cached sentence.")
        XCTAssertFalse(model.isTranslationRetryCoolingDown)
        XCTAssertTrue(model.canRetryTranslation)
    }

    func testSlowerOldRequestCannotOverwriteNewerResult() async throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }
        let service = ControlledTranslationService()

        model.requestTranslation(for: selection("Request A"))
        let taskA = Task { await model.performPendingTranslation(using: service) }
        await service.waitUntilRequested("Request A")

        model.requestTranslation(for: selection("Request B"))
        let taskB = Task { await model.performPendingTranslation(using: service) }
        await service.waitUntilRequested("Request B")

        await service.complete("Request B", translatedText: "B result")
        await taskB.value
        await service.complete("Request A", translatedText: "A result")
        await taskA.value

        guard case let .success(request, result, _) = model.translationState else {
            return XCTFail("The newer request should remain successful")
        }
        XCTAssertEqual(request.sourceText, "Request B")
        XCTAssertEqual(result.translatedText, "B result")
    }

    func testDismissedRequestCannotWriteBackLateResult() async throws {
        let (model, container, _) = try makeReaderModel()
        defer { withExtendedLifetime(container) {} }
        let service = ControlledTranslationService()

        model.requestTranslation(for: selection("Dismiss me"))
        let task = Task { await model.performPendingTranslation(using: service) }
        await service.waitUntilRequested("Dismiss me")

        model.dismissTranslation()
        await service.complete("Dismiss me", translatedText: "Late result")
        await task.value

        XCTAssertEqual(model.translationState, .idle)
        XCTAssertNil(model.presentedTranslationRequest)
    }

    func testTranslationWatchdogStopsAnUnstartedAppleRequest() async throws {
        let timing = ReaderTranslationTiming(
            appleLaunchRetryDelay: .milliseconds(10),
            appleLaunchTimeout: .milliseconds(15),
            appleRequestTimeout: .milliseconds(25),
            backendRequestTimeout: .milliseconds(25)
        )
        let (model, container, _) = try makeReaderModel(translationTiming: timing)
        defer { withExtendedLifetime(container) {} }

        model.requestTranslation(for: selection("Watchdog request"))
        let clock = ContinuousClock()
        let deadline = clock.now.advanced(by: .seconds(2))
        while case .loading = model.translationState, clock.now < deadline {
            // A cold simulator can resume this test and the watchdog's first
            // sleep in the same main-actor turn. Polling gives the watchdog a
            // deterministic opportunity to schedule and finish its second
            // bounded wait without weakening the production timeout.
            try await Task.sleep(for: .milliseconds(20))
        }

        guard case let .failure(_, error) = model.translationState else {
            return XCTFail("A request whose TranslationSession never starts must time out")
        }
        XCTAssertEqual(error, .timedOut)
        XCTAssertTrue(error.canRetry)
        XCTAssertNil(model.translationConfiguration)
    }

    func testLateProviderResultCannotOverwriteTranslationTimeout() async throws {
        let timing = ReaderTranslationTiming(
            appleLaunchRetryDelay: .milliseconds(10),
            appleLaunchTimeout: .milliseconds(15),
            appleRequestTimeout: .milliseconds(25),
            backendRequestTimeout: .milliseconds(25)
        )
        let (model, container, _) = try makeReaderModel(translationTiming: timing)
        defer { withExtendedLifetime(container) {} }
        let service = ControlledTranslationService()

        model.requestTranslation(for: selection("Slow provider"))
        let providerTask = Task {
            await model.performPendingTranslation(using: service)
        }
        await service.waitUntilRequested("Slow provider")
        let clock = ContinuousClock()
        let deadline = clock.now.advanced(by: .seconds(2))
        while case .loading = model.translationState, clock.now < deadline {
            // Simulator scheduling can pause the main actor for longer than
            // the deliberately tiny test timeout. Observe the state change
            // instead of assuming an 80 ms wall-clock sleep is sufficient.
            try await Task.sleep(for: .milliseconds(20))
        }

        guard case let .failure(_, timeoutError) = model.translationState else {
            return XCTFail("The watchdog should replace loading with a timeout")
        }
        XCTAssertEqual(timeoutError, .appleLanguagePreparationTimedOut)

        await service.complete("Slow provider", translatedText: "Too late")
        await providerTask.value

        guard case let .failure(_, finalError) = model.translationState else {
            return XCTFail("A late result must not replace the timeout")
        }
        XCTAssertEqual(finalError, .appleLanguagePreparationTimedOut)
    }

    func testCancellationAndServiceFailureMapToRetryableErrors() async throws {
        let (cancelModel, cancelContainer, _) = try makeReaderModel()
        defer { withExtendedLifetime(cancelContainer) {} }
        cancelModel.requestTranslation(for: selection("Cancel this"))
        await cancelModel.performPendingTranslation(using: CancellingTranslationService())
        guard case let .failure(_, cancellationError) = cancelModel.translationState else {
            return XCTFail("Cancellation should produce a failure state")
        }
        XCTAssertEqual(cancellationError, .userCancelled)
        XCTAssertTrue(cancellationError.canRetry)

        let (failureModel, failureContainer, _) = try makeReaderModel()
        defer { withExtendedLifetime(failureContainer) {} }
        failureModel.requestTranslation(for: selection("Fail this"))
        await failureModel.performPendingTranslation(
            using: FailingTranslationService(error: .translationUnavailable)
        )
        guard case let .failure(_, serviceError) = failureModel.translationState else {
            return XCTFail("Service failure should produce a failure state")
        }
        XCTAssertEqual(serviceError, .translationUnavailable)
        XCTAssertTrue(serviceError.canRetry)

        let (downloadModel, downloadContainer, _) = try makeReaderModel()
        defer { withExtendedLifetime(downloadContainer) {} }
        downloadModel.requestTranslation(for: selection("Download language"))
        await downloadModel.performPendingTranslation(
            using: FailingTranslationService(error: .languageDownloadDeclined)
        )
        guard case let .failure(_, downloadError) = downloadModel.translationState else {
            return XCTFail("Language download refusal should produce a failure state")
        }
        XCTAssertEqual(downloadError, .languageDownloadDeclined)
        XCTAssertTrue(downloadError.canRetry)
    }

    func testMockTranslationAcceptsBoundaryAndRejectsOversizedSelection() async throws {
        let boundaryResult = try await MockTranslationService().translate(
            text: String(repeating: "a", count: 2_000),
            sourceLanguage: .english,
            targetLanguage: .simplifiedChinese
        )
        XCTAssertEqual(boundaryResult.sourceText.count, 2_000)

        do {
            _ = try await MockTranslationService().translate(
                text: String(repeating: "a", count: 2_001),
                sourceLanguage: .english,
                targetLanguage: .simplifiedChinese
            )
            XCTFail("Expected an oversized selection error")
        } catch {
            XCTAssertEqual(error as? ServiceError, .textTooLong)
        }
    }

    func testCrossPageExpansionCompletesAnEnglishSentenceAcrossVisualPages() throws {
        let context = """
        The corridor was empty. He reached for the
        door, but stopped when he heard a voice. Nobody moved.
        """

        let expansion = try XCTUnwrap(
            ReaderCrossPageTranslationResolver.expansion(
                sourceText: "door, but stopped when he heard a voice.",
                contextText: context,
                language: .english
            )
        )

        XCTAssertEqual(
            expansion.text,
            "He reached for the door, but stopped when he heard a voice."
        )
        XCTAssertTrue(expansion.text.contains("He reached for the door"))
        XCTAssertFalse(expansion.text.contains("corridor"))
        XCTAssertFalse(expansion.text.contains("Nobody moved"))
    }

    func testCrossPageExpansionCompletesJapaneseTextAcrossVisualPages() throws {
        let context = "廊下には誰もいなかった。彼は扉に手を\nかけたが、声を聞いて立ち止まった。部屋は静かだった。"

        let expansion = try XCTUnwrap(
            ReaderCrossPageTranslationResolver.expansion(
                sourceText: "かけたが、声を聞いて立ち止まった。",
                contextText: context,
                language: .japanese
            )
        )

        XCTAssertEqual(
            expansion.text,
            "彼は扉に手を かけたが、声を聞いて立ち止まった。"
        )
        XCTAssertTrue(expansion.text.contains("彼は扉に手を"))
        XCTAssertFalse(expansion.text.contains("廊下には"))
        XCTAssertFalse(expansion.text.contains("部屋は静か"))
    }

    /// 2.5.0: the card's 更多 offers 扩展跨页句段 only for a sentence a page
    /// edge seems to cut, as Android's `ReaderCrossPageExpansionTest`.
    func testCrossPageExpansionIsOfferedOnlyForASentenceAPageEdgeCut() {
        typealias Resolver = ReaderCrossPageTranslationResolver
        // Cut at the page's end: it stops without ending its sentence.
        XCTAssertTrue(Resolver.touchesPageEdge(sourceText: "She read until", contextText: nil, language: .english))
        XCTAssertTrue(Resolver.touchesPageEdge(sourceText: "彼女は家に", contextText: nil, language: .japanese))
        // Cut at the page's start: the text around it shows the sentence began earlier.
        XCTAssertTrue(
            Resolver.touchesPageEdge(
                sourceText: "帰りました。",
                contextText: "彼女は家に帰りました。それから本を開きました。",
                language: .japanese
            )
        )
        // Whole sentences inside the page.
        XCTAssertFalse(
            Resolver.touchesPageEdge(
                sourceText: "She went home.",
                contextText: "The evening was quiet. She went home. Then she slept.",
                language: .english
            )
        )
        XCTAssertFalse(Resolver.touchesPageEdge(sourceText: "彼女は家に帰りました。", contextText: nil, language: .japanese))
        XCTAssertFalse(Resolver.touchesPageEdge(sourceText: "「何だよ」", contextText: nil, language: .japanese))
        XCTAssertFalse(Resolver.touchesPageEdge(sourceText: "He said \"Stop.\"", contextText: nil, language: .english))
        XCTAssertFalse(Resolver.touchesPageEdge(sourceText: "  ", contextText: nil, language: .english))
    }

    /// 2.5.0 review: a short page-end fragment is not a word, and a heading or
    /// a line ending in 「――」「：」 is not cut by a page edge; Android's
    /// `crossPageExpansionTellsFragmentsFromWordsAndHeadingsFromCuts`, the same cases.
    func testCrossPageExpansionTellsFragmentsFromWordsAndHeadingsFromCuts() {
        typealias Resolver = ReaderCrossPageTranslationResolver
        let words: [(String, LanguageCode)] = [
            ("食べ物", .japanese), ("話し合い", .japanese), ("特に", .japanese), ("東京", .japanese),
            ("言って", .japanese), ("一石二鸟", .simplifiedChinese), ("reading", .english),
        ]
        for (text, language) in words {
            XCTAssertTrue(Resolver.isSingleWord(text, language: language), "\(text) is a word")
        }
        let fragments: [(String, LanguageCode?)] = [
            ("彼はそう言って", .japanese), ("彼女は家に", .japanese), ("ゲームを", .japanese), ("バスで", .japanese),
            ("彼は", .japanese), ("他这么说着", .simplifiedChinese), ("She read", .english), ("食べ物", nil),
        ]
        for (text, language) in fragments {
            XCTAssertFalse(Resolver.isSingleWord(text, language: language), "\(text) is not a word")
        }
        // 「彼はそう言って」 at a page's end is offered; a word is not.
        XCTAssertTrue(Resolver.offersExpansion(sourceText: "彼はそう言って", contextText: nil, language: .japanese))
        XCTAssertFalse(Resolver.offersExpansion(sourceText: "食べ物", contextText: nil, language: .japanese))
        XCTAssertFalse(Resolver.offersExpansion(sourceText: "彼女は家に帰りました。", contextText: nil, language: .japanese))

        // A line ending in a dash or a colon, and a heading, end where they are meant to.
        let notCut: [(String, String?, LanguageCode)] = [
            ("そうか――", nil, .japanese), ("そうか——", nil, .simplifiedChinese), ("彼は振り返って言った：", nil, .japanese),
            ("He said:", nil, .english), ("第一章　旅立ち", "第一章 旅立ち 朝が来た。", .japanese),
            ("第3話 再会", nil, .japanese), ("プロローグ", nil, .japanese),
            ("Chapter 3", "Chapter 3 The rain had stopped.", .english), ("Part II", nil, .english), ("十二", nil, .japanese),
        ]
        for (text, context, language) in notCut {
            XCTAssertFalse(Resolver.touchesPageEdge(sourceText: text, contextText: context, language: language), text)
        }
        // Not headings: they still stop without ending their sentence.
        let cut: [(String, LanguageCode)] = [
            ("第一に考えるべきは", .japanese), ("Chapters of my life were", .english), ("Part of the plan was", .english),
        ]
        for (text, language) in cut {
            XCTAssertTrue(Resolver.touchesPageEdge(sourceText: text, contextText: nil, language: language), text)
        }
        XCTAssertTrue(Resolver.endsLine("（そうか――）"))
        XCTAssertFalse(Resolver.endsLine("そうか"))
    }

    func testCrossPageExpansionRefusesToInventUnavailableContext() {
        XCTAssertNil(
            ReaderCrossPageTranslationResolver.expansion(
                sourceText: "Only this sentence is available.",
                contextText: "Only this sentence is available.",
                language: .english
            )
        )
    }

    func testPDFOrdinaryTranslationKeepsPageNeighboursOutOfTheRequest() throws {
        let heading = "Religion, Tradition, and Art"
        XCTAssertNil(PDFTranslationMenuPolicy.requestContext(for: heading, onPage: nil))
        XCTAssertNil(PDFTranslationMenuPolicy.requestContext(for: heading, onPage: heading))
        XCTAssertNil(PDFTranslationMenuPolicy.requestContext(for: heading, onPage: "Other page"))
        XCTAssertNil(PDFTranslationMenuPolicy.requestContext(
            for: heading, onPage: heading + String(repeating: "x", count: 2_000)
        ))
        let local = "He opened the door."
        XCTAssertEqual(PDFTranslationMenuPolicy.requestContext(for: "door", onPage: local), local)
        let fragment = "door, but stopped when he heard a voice."
        let context = try XCTUnwrap(ReaderCrossPageContextBuilder.context(
            sourceText: fragment, previousPageText: "Previous. He reached for the",
            localContext: nil, nextPageText: "Next page."
        ))
        XCTAssertTrue(ReaderCrossPageTranslationResolver.offersExpansion(
            sourceText: fragment, contextText: context, language: .english
        ))
        let repaired = try XCTUnwrap(ReaderCrossPageTranslationResolver.expansion(
            sourceText: fragment, contextText: context, language: .english
        ))
        XCTAssertEqual(repaired.text, "He reached for the " + fragment)
    }

    func testCrossPageContextAlwaysRetainsASelectionNearBottomOfLongPDFPage() throws {
        let source = "The selected sentence is near the page bottom."
        let local = String(repeating: "Earlier local context. ", count: 90)
            + source
            + " Final local words."

        let context = try XCTUnwrap(
            ReaderCrossPageContextBuilder.context(
                sourceText: source,
                previousPageText: String(repeating: "Previous page. ", count: 80),
                localContext: local,
                nextPageText: "The next page continues this idea. Another sentence."
            )
        )

        XCTAssertLessThanOrEqual(
            context.count,
            ReaderSentenceSegmenter.maximumContextCharacterCount
        )
        XCTAssertTrue(context.contains(source))
        XCTAssertTrue(context.contains("next page continues"))
    }

    func testMockContextExplanationUsesNoNetworkAndKeepsFocusedText() async throws {
        let result = try await MockTranslationService().explain(
            ContextExplanationRequest(
                focusedText: "It was light.",
                contextText: "She lifted the box. It was light.",
                sourceLanguage: .english,
                responseLanguage: .simplifiedChinese
            )
        )

        XCTAssertTrue(result.explanation.contains("It was light."))
        XCTAssertEqual(result.providerIdentifier, "mock-explanation")
    }

    func testContextExplanationWatchdogStopsAHangingProvider() async throws {
        let timing = ReaderTranslationTiming(
            appleLaunchRetryDelay: .milliseconds(10),
            appleLaunchTimeout: .milliseconds(15),
            appleRequestTimeout: .milliseconds(25),
            backendRequestTimeout: .milliseconds(25)
        )
        let (model, container, _) = try makeReaderModel(
            translationTiming: timing,
            backendTranslationServiceFactory: { _ in
                SuspendedContextTranslationService()
            }
        )
        defer { withExtendedLifetime(container) {} }
        model.translationSettings.provider = .backendProxy
        model.translationSettings.backendEndpoint =
            "https://translation.example.test/v1/selection"

        model.requestTranslation(
            for: ReaderSelectionPayload(
                text: "It was light.",
                contextText: "She lifted the box. It was light.",
                locatorJSON: nil,
                frame: nil
            )
        )
        model.requestContextExplanation()
        try await Task.sleep(for: .milliseconds(90))

        guard case let .failure(_, error) = model.contextExplanationState else {
            return XCTFail("Expected the context explanation watchdog to fail the request")
        }
        XCTAssertEqual(error, .timedOut)
    }

    func testContextExplanationPolicyBoundsContextAroundFocusedText() throws {
        let focused = "The selected sentence is close to the end."
        let request = ContextExplanationRequest(
            focusedText: focused,
            contextText: String(repeating: "Earlier context. ", count: 120)
                + focused
                + String(repeating: " Later context.", count: 120),
            sourceLanguage: .english,
            responseLanguage: .simplifiedChinese
        )

        let prepared = ContextExplanationInputPolicy.prepared(request)

        XCTAssertEqual(prepared.focusedText, focused)
        XCTAssertLessThanOrEqual(
            try XCTUnwrap(prepared.contextText).count,
            ContextExplanationInputPolicy.maximumContextCharacterCount
        )
        XCTAssertTrue(try XCTUnwrap(prepared.contextText).contains(focused))
    }

    func testContextualLookupSeparatesChosenSenseAndSentenceCache() {
        let sentence = ContextExplanationRequest(focusedText: "食べる", contextText: "これで食べる。",
            sourceLanguage: .japanese, responseLanguage: .simplifiedChinese)
        var word = sentence
        word.isWordLookup = true
        word.dictionaryEntry = "吃"
        func key(_ request: ContextExplanationRequest) -> String {
            ContextExplanationInputPolicy.semanticIdentity(for: request, providerIdentifier: "mock", providerVersion: "1")
        }
        XCTAssertNotEqual(key(sentence), key(word))
        let previous = key(word)
        word.dictionaryEntry = "维持生计"
        XCTAssertNotEqual(previous, key(word))
        XCTAssertTrue(ContextExplanationInputPolicy.prepared(word).isWordLookup)
    }

    func testContextExplanationSemanticIdentityNormalizesEquivalentWhitespace() {
        let first = ContextExplanationRequest(
            focusedText: "It was light.",
            contextText: "She lifted the box.\nIt was light.",
            sourceLanguage: .english,
            responseLanguage: .simplifiedChinese
        )
        let second = ContextExplanationRequest(
            focusedText: " It was light. ",
            contextText: "She lifted the box.   It was light.",
            sourceLanguage: .english,
            responseLanguage: .simplifiedChinese
        )

        XCTAssertEqual(
            ContextExplanationInputPolicy.semanticIdentity(
                for: first,
                providerIdentifier: "provider",
                providerVersion: "v1"
            ),
            ContextExplanationInputPolicy.semanticIdentity(
                for: second,
                providerIdentifier: "provider",
                providerVersion: "v1"
            )
        )
    }

    private func makeCacheContainer() throws -> ModelContainer {
        try ModelContainer(
            for: TranslationCacheRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
    }

    private func makeReaderModel(
        bookLanguage: String? = "en",
        publicationService: any ReaderPublicationOpening = EPUBPublicationService(),
        loadTiming: ReaderLoadTiming = .standard,
        translationTiming: ReaderTranslationTiming = .standard,
        quickTranslationIndicatorTiming: ReaderQuickTranslationIndicatorTiming = .standard,
        lexicalLookupService: any LexicalLookupService = MockLexicalLookupService(),
        backendTranslationServiceFactory: @escaping
            (BackendTranslationConfiguration) -> any TranslationService = {
                BackendTranslationService(configuration: $0)
            }
    ) throws -> (EPUBReaderViewModel, ModelContainer, BookRecord) {
        let container = try ModelContainer(
            for: BookRecord.self,
            TranslationCacheRecord.self,
            TranslationFavoriteRecord.self,
            ReadingBookmarkRecord.self,
            ReadingAnnotationRecord.self,
            WordLookupRecord.self,
            WordEncounterRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
        let book = BookRecord(
            title: "Test Book",
            author: "Test Author",
            language: bookLanguage,
            localFileName: "unused.epub",
            fileFingerprint: UUID().uuidString
        )
        container.mainContext.insert(book)
        try container.mainContext.save()
        let suiteName = "JerreaderTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defaults.removePersistentDomain(forName: suiteName)
        let translationSettings = TranslationSettingsStore(
            defaults: defaults,
            credentialStore: TestTranslationCredentialStore()
        )
        translationSettings.provider = .apple
        translationSettings.targetLanguage = .simplifiedChinese
        return (
            EPUBReaderViewModel(
                book: book,
                modelContext: container.mainContext,
                lexicalLookupService: lexicalLookupService,
                translationSettings: translationSettings,
                publicationService: publicationService,
                loadTiming: loadTiming,
                translationTiming: translationTiming,
                quickTranslationIndicatorTiming: quickTranslationIndicatorTiming,
                backendTranslationServiceFactory: backendTranslationServiceFactory
            ),
            container,
            book
        )
    }

    private func selection(_ text: String) -> ReaderSelectionPayload {
        ReaderSelectionPayload(text: text, locatorJSON: nil, frame: nil)
    }

    /// The client rect of a DOM node: an element's own box, or a text node's
    /// box measured through a Range. `nodeExpression` is evaluated in the page.
    /// (Detached ruby readings have no text nodes, so an `rt` must be
    /// measured as an element.)
    private static func clientRect(
        of nodeExpression: String,
        in webView: WKWebView
    ) async throws -> CGRect {
        let raw = try await webView.evaluateJavaScript(
            """
            (() => {
              const node = \(nodeExpression);
              let rect;
              if (node.nodeType === Node.ELEMENT_NODE) {
                rect = node.getBoundingClientRect();
              } else {
                const range = document.createRange();
                range.selectNodeContents(node);
                rect = range.getBoundingClientRect();
              }
              return { x: rect.left, y: rect.top, width: rect.width, height: rect.height };
            })()
            """
        )
        let json = try XCTUnwrap(raw as? [String: Any])
        return CGRect(
            x: CGFloat(truncating: try XCTUnwrap(json["x"] as? NSNumber)),
            y: CGFloat(truncating: try XCTUnwrap(json["y"] as? NSNumber)),
            width: CGFloat(truncating: try XCTUnwrap(json["width"] as? NSNumber)),
            height: CGFloat(truncating: try XCTUnwrap(json["height"] as? NSNumber))
        )
    }

    private func makeResult(
        sourceText: String,
        translatedText: String? = nil
    ) -> TranslationResult {
        TranslationResult(
            sourceText: sourceText,
            translatedText: translatedText ?? "译文：\(sourceText)",
            sourceLanguage: .english,
            targetLanguage: .simplifiedChinese,
            providerIdentifier: TranslationCacheStore.appleProviderIdentifier,
            providerVersion: TranslationCacheStore.appleProviderVersion,
            isFromCache: false
        )
    }
}

@MainActor
private final class TestTranslationCredentialStore: TranslationCredentialStoring {
    private var secrets: [String: String] = [:]

    func readSecret(account: String) throws -> String? {
        secrets[account]
    }

    func saveSecret(_ secret: String?, account: String) throws {
        secrets[account] = secret
    }
}

/// Only `search` does anything: it answers at once, or waits until cancelled.
@MainActor
private final class SearchingReaderController: UIViewController, PublicationReaderController {
    var batchSizeForTest = 1
    var failAfterBatch = false

    func searchInBatches(
        _ query: String,
        receive: @MainActor ([Locator]) async throws -> Void
    ) async throws {
        let hits = try await search(query)
        if let row = hits.first {
            try await receive(Array(repeating: row, count: batchSizeForTest))
        }
        if failAfterBatch { throw ReaderSearchError.failed }
    }

    var answersAtOnce = true
    private(set) var queries: [String] = []
    private(set) var cancellations = 0

    var onLocationChange: ((Locator) -> Void)?
    var onSelectedText: ((ReaderSelectionPayload) -> Void)?
    var onSelectionFrameChange: ((CGRect?) -> Void)?
    var onContentTap: (() -> Void)?
    var onReaderError: ((String) -> Void)?
    var onReaderActivityChange: ((String?) -> Void)?
    var onPaginationModeChange: ((Bool) -> Void)?
    var onAnnotationActivated: ((UUID) -> Void)?
    var isPaginated: Bool { true }
    var supportsQuickSentenceTranslation: Bool { false }
    var currentLocator: Locator? { nil }

    func search(_ query: String) async throws -> [Locator] {
        queries.append(query)
        if !answersAtOnce {
            do {
                try await Task.sleep(for: .seconds(60))
            } catch {
                cancellations += 1
                throw CancellationError()
            }
        }
        return [
            Locator(
                href: AnyURL(string: "chapter.xhtml")!,
                mediaType: .xhtml,
                title: "第一章",
                locations: .init(progression: 0.5, totalProgression: 0.5),
                text: .init(highlight: query)
            )
        ]
    }

    func navigateBackward() {}
    func navigateForward() {}
    func navigate(to link: ReadiumShared.Link) {}
    func navigate(to locator: Locator) {}
    func crossPageContext(for sourceText: String) async -> String? { nil }
    func clearSelection() {}
    func updateSpeechHighlight(_ highlight: ReaderSpeechHighlight?) {}
    func applyAnnotations(_ annotations: [ReaderAnnotationPresentation]) {}
    func setQuickSentenceTranslationEnabled(_ enabled: Bool) {}
    func setQuickTranslationUnit(_ unit: ReaderQuickTranslationUnit) {}
    func setQuickSentenceTapPageTurnsDisabled(_ disabled: Bool) {}
    func applyPreferences(
        fontSize: Double,
        theme: ReaderThemeChoice,
        fontChoice: ReaderFontChoice,
        lineHeight: Double,
        paragraphSpacing: Double,
        pageMargins: Double,
        textOrientation: ReaderTextOrientationChoice,
        readingMode: ReaderReadingMode,
        customBackgroundHex: String,
        customSelectionColorHex: String
    ) {}
}

@MainActor
private final class HangingReaderPublicationOpener: ReaderPublicationOpening {
    private(set) var callCount = 0
    private(set) var cancellationCount = 0

    func open(book: BookRecord) async throws -> Publication {
        callCount += 1
        do {
            try await Task.sleep(for: .seconds(60))
        } catch is CancellationError {
            cancellationCount += 1
            throw CancellationError()
        }
        throw ReaderError.invalidEPUB
    }
}

@MainActor
private final class CountingFailingReaderPublicationOpener: ReaderPublicationOpening {
    private(set) var callCount = 0

    func open(book: BookRecord) async throws -> Publication {
        callCount += 1
        throw ReaderError.invalidEPUB
    }
}

@MainActor
private final class FirstCancellationReaderPublicationOpener: ReaderPublicationOpening {
    private(set) var callCount = 0

    func open(book: BookRecord) async throws -> Publication {
        callCount += 1
        if callCount == 1 {
            throw CancellationError()
        }
        throw ReaderError.invalidEPUB
    }
}

private actor RecordingTranslationService: TranslationService {
    private var callCount = 0
    private var capturedContext: String?

    func translate(
        text: String,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode
    ) async throws -> TranslationResult {
        try await translate(
            text: text,
            context: nil,
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage
        )
    }

    func translate(
        text: String,
        context: String?,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode
    ) async throws -> TranslationResult {
        guard let sourceLanguage else { throw ServiceError.unsupportedLanguage }
        callCount += 1
        capturedContext = context
        return TranslationResult(
            sourceText: text,
            translatedText: "译文：\(text)",
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage,
            providerIdentifier: TranslationCacheStore.appleProviderIdentifier,
            providerVersion: TranslationCacheStore.appleProviderVersion,
            isFromCache: false
        )
    }

    func numberOfCalls() -> Int {
        callCount
    }

    func lastContext() -> String? {
        capturedContext
    }
}

private actor FlakyTranslationService: TranslationService {
    private var callCount = 0

    func translate(
        text: String,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode
    ) async throws -> TranslationResult {
        guard let sourceLanguage else { throw ServiceError.unsupportedLanguage }
        callCount += 1
        if callCount == 1 {
            throw ServiceError.temporarilyUnavailable
        }
        return TranslationResult(
            sourceText: text,
            translatedText: "重试成功。",
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage,
            providerIdentifier: TranslationCacheStore.appleProviderIdentifier,
            providerVersion: TranslationCacheStore.appleProviderVersion,
            isFromCache: false
        )
    }

    func numberOfCalls() -> Int {
        callCount
    }
}

private actor InvisibleThenValidTranslationService: TranslationService {
    private var callCount = 0

    func translate(
        text: String,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode
    ) async throws -> TranslationResult {
        guard let sourceLanguage else { throw ServiceError.unsupportedLanguage }
        callCount += 1
        return TranslationResult(
            sourceText: text,
            translatedText: callCount == 1
                ? "\u{200B}\u{2060}"
                : "恢复后的可见译文。",
            sourceLanguage: sourceLanguage,
            targetLanguage: targetLanguage,
            providerIdentifier: TranslationCacheStore.appleProviderIdentifier,
            providerVersion: TranslationCacheStore.appleProviderVersion,
            isFromCache: false
        )
    }

    func numberOfCalls() -> Int {
        callCount
    }
}

private actor ControlledTranslationService: TranslationService {
    private struct PendingRequest {
        let sourceLanguage: LanguageCode
        let targetLanguage: LanguageCode
        let continuation: CheckedContinuation<TranslationResult, Error>
    }

    private var pending: [String: PendingRequest] = [:]
    private var requestedTexts: Set<String> = []
    private var requestWaiters: [String: [CheckedContinuation<Void, Never>]] = [:]

    func translate(
        text: String,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode
    ) async throws -> TranslationResult {
        guard let sourceLanguage else { throw ServiceError.unsupportedLanguage }
        requestedTexts.insert(text)
        requestWaiters.removeValue(forKey: text)?.forEach { $0.resume() }

        return try await withCheckedThrowingContinuation { continuation in
            pending[text] = PendingRequest(
                sourceLanguage: sourceLanguage,
                targetLanguage: targetLanguage,
                continuation: continuation
            )
        }
    }

    func waitUntilRequested(_ text: String) async {
        guard !requestedTexts.contains(text) else { return }
        await withCheckedContinuation { continuation in
            requestWaiters[text, default: []].append(continuation)
        }
    }

    func complete(_ text: String, translatedText: String) {
        guard let request = pending.removeValue(forKey: text) else { return }
        request.continuation.resume(
            returning: TranslationResult(
                sourceText: text,
                translatedText: translatedText,
                sourceLanguage: request.sourceLanguage,
                targetLanguage: request.targetLanguage,
                providerIdentifier: TranslationCacheStore.appleProviderIdentifier,
                providerVersion: TranslationCacheStore.appleProviderVersion,
                isFromCache: false
            )
        )
    }
}

private struct CancellingTranslationService: TranslationService {
    func translate(
        text: String,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode
    ) async throws -> TranslationResult {
        throw CancellationError()
    }
}

private struct FailingTranslationService: TranslationService {
    let error: ServiceError

    func translate(
        text: String,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode
    ) async throws -> TranslationResult {
        throw error
    }
}

private struct SuspendedTranslationService: TranslationService {
    func translate(
        text: String,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode
    ) async throws -> TranslationResult {
        try await Task.sleep(for: .seconds(60))
        throw ServiceError.temporarilyUnavailable
    }
}

private struct SuspendedContextTranslationService:
    TranslationService,
    ContextExplanationService
{
    func translate(
        text: String,
        sourceLanguage: LanguageCode?,
        targetLanguage: LanguageCode
    ) async throws -> TranslationResult {
        try await Task.sleep(for: .seconds(60))
        throw ServiceError.temporarilyUnavailable
    }

    func explain(
        _ request: ContextExplanationRequest
    ) async throws -> ContextExplanationResult {
        try await Task.sleep(for: .seconds(60))
        throw ServiceError.temporarilyUnavailable
    }
}

/// Reads every crop as the same text, so a comic test can check what
/// happens to a reading without Live Text.
private struct FixedMangaRecognizer: MangaTextRecognizer {
    let readsVerticalText = true
    let answer: String

    func transcript(of image: CGImage, language: MangaTextLanguage) async -> String? {
        answer
    }
}

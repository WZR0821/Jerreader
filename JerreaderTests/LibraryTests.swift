import CryptoKit
import Foundation
import Darwin
import PDFKit
@preconcurrency import ReadiumShared
import ReadiumZIPFoundation
import SwiftData
import UIKit
@preconcurrency import WebKit
import XCTest
@testable import Jerreader

@MainActor
final class LibraryTests: XCTestCase {
    func testBookRecordPersistsInSwiftData() throws {
        let configuration = ModelConfiguration(isStoredInMemoryOnly: true)
        let container = try ModelContainer(
            for: BookRecord.self,
            configurations: configuration
        )
        let context = container.mainContext
        context.insert(BookRecord(
            title: "测试书籍",
            author: "测试作者",
            language: "ja",
            localFileName: "book.epub",
            fileFingerprint: "fingerprint"
        ))
        try context.save()

        let records = try context.fetch(FetchDescriptor<BookRecord>())
        XCTAssertEqual(records.count, 1)
        XCTAssertEqual(records.first?.title, "测试书籍")
        XCTAssertEqual(records.first?.format, .epub)
    }

    func testBookRecordNormalizesProgressStatsCategoryAndTags() {
        let book = BookRecord(
            title: "Long Read",
            author: "Reader",
            localFileName: "long.epub",
            fileFingerprint: "organization-test",
            lastReadProgress: 1.8,
            totalReadingSeconds: -10,
            category: "文学",
            series: " 夜读 ",
            tags: [" 日本 ", "文学", "日本", ""]
        )

        XCTAssertEqual(book.lastReadProgress, 1)
        XCTAssertEqual(book.totalReadingSeconds, 0)
        XCTAssertEqual(book.series, "夜读")
        XCTAssertEqual(book.tags, ["日本", "文学"])

        book.updateOrganization(
            category: "  长篇  ",
            series: " 文库系列 ",
            tags: ["Classic", "classic", " 阅读 "]
        )
        XCTAssertEqual(book.category, "长篇")
        XCTAssertEqual(book.series, "文库系列")
        XCTAssertEqual(book.tags, ["Classic", "阅读"])
    }

    func testBookRecordClampsFollowReadingRate() {
        let fast = BookRecord(
            title: "Fast",
            author: "Reader",
            localFileName: "fast.epub",
            fileFingerprint: "speech-fast",
            readerSpeechRate: 9
        )
        let slow = BookRecord(
            title: "Slow",
            author: "Reader",
            localFileName: "slow.epub",
            fileFingerprint: "speech-slow",
            readerSpeechRate: 0.1
        )

        XCTAssertEqual(fast.readerSpeechRate, 2)
        XCTAssertEqual(slow.readerSpeechRate, 0.5)
    }

    func testBookRecordDefaultsToPublicationTextOrientation() {
        let book = BookRecord(
            title: "縦書き",
            author: "作者",
            language: nil,
            localFileName: "vertical.epub",
            fileFingerprint: "orientation-default"
        )

        XCTAssertEqual(
            book.readerTextOrientation,
            ReaderTextOrientationChoice.publication.rawValue
        )
    }

    func testOpeningTheSameBookCreatesANewReaderSessionIdentity() {
        let book = BookRecord(
            title: "Repeated Open",
            author: "Reader",
            localFileName: "repeat.epub",
            fileFingerprint: "repeat-session"
        )

        let first = LibraryReaderSession(book: book)
        let second = LibraryReaderSession(book: book)

        XCTAssertTrue(first.book === second.book)
        XCTAssertNotEqual(first.id, second.id)
    }

    func testBookDeletionStagesBookmarksAndAnnotationsWithoutTouchingOtherBooks() throws {
        let container = try ModelContainer(
            for: BookRecord.self,
            ReadingBookmarkRecord.self,
            ReadingAnnotationRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
        let context = container.mainContext
        let deletedBookID = UUID()
        let retainedBookID = UUID()

        context.insert(ReadingBookmarkRecord(
            bookmarkKey: "deleted-bookmark",
            bookID: deletedBookID,
            bookTitle: "Deleted",
            locatorJSON: #"{"href":"chapter-1"}"#,
            chapterTitle: "Chapter 1",
            progress: 0.2
        ))
        context.insert(ReadingBookmarkRecord(
            bookmarkKey: "retained-bookmark",
            bookID: retainedBookID,
            bookTitle: "Retained",
            locatorJSON: #"{"href":"chapter-2"}"#,
            chapterTitle: "Chapter 2",
            progress: 0.4
        ))
        context.insert(ReadingAnnotationRecord(
            annotationKey: "deleted-annotation",
            bookID: deletedBookID,
            bookTitle: "Deleted",
            locatorJSON: #"{"href":"chapter-1"}"#,
            selectedText: "Selected text",
            chapterTitle: "Chapter 1",
            progress: 0.2
        ))
        context.insert(ReadingAnnotationRecord(
            annotationKey: "retained-annotation",
            bookID: retainedBookID,
            bookTitle: "Retained",
            locatorJSON: #"{"href":"chapter-2"}"#,
            selectedText: "Retained text",
            chapterTitle: "Chapter 2",
            progress: 0.4
        ))
        try context.save()

        try LibraryBookDeletion.stageAssociatedRecords(
            for: deletedBookID,
            in: context
        )
        try context.save()

        let bookmarks = try context.fetch(FetchDescriptor<ReadingBookmarkRecord>())
        let annotations = try context.fetch(FetchDescriptor<ReadingAnnotationRecord>())
        XCTAssertEqual(bookmarks.map(\.bookID), [retainedBookID])
        XCTAssertEqual(annotations.map(\.bookID), [retainedBookID])
    }

    func testLastOpenedTextUsesMinuteHourAndDayBucketsWithoutSeconds() {
        let now = Date(timeIntervalSince1970: 1_000_000)

        XCTAssertEqual(
            JerreaderRelativeTime.string(from: now.addingTimeInterval(-12), now: now),
            "刚刚"
        )
        XCTAssertEqual(
            JerreaderRelativeTime.string(from: now.addingTimeInterval(-125), now: now),
            "2 分钟前"
        )
        XCTAssertEqual(
            JerreaderRelativeTime.string(from: now.addingTimeInterval(-7_400), now: now),
            "2 小时前"
        )
        XCTAssertEqual(
            JerreaderRelativeTime.string(from: now.addingTimeInterval(-180_000), now: now),
            "2 天前"
        )
    }

    func testSupportedDocumentExtensionsResolveToExpectedFormats() {
        XCTAssertEqual(BookFormat(fileURL: URL(fileURLWithPath: "/tmp/book.EPUB")), .epub)
        XCTAssertEqual(BookFormat(fileURL: URL(fileURLWithPath: "/tmp/paper.pdf")), .pdf)
        XCTAssertEqual(BookFormat(fileURL: URL(fileURLWithPath: "/tmp/notes.docx")), .docx)
        XCTAssertEqual(BookFormat(fileURL: URL(fileURLWithPath: "/tmp/story.txt")), .text)
        XCTAssertNil(BookFormat(fileURL: URL(fileURLWithPath: "/tmp/legacy.doc")))
    }

    func testTXTImportBuildsAValidatedReflowableEPUB() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let sourceURL = root.appendingPathComponent("静かな夜.txt")
        try Data("静かな夜でした。\n\n彼は本を閉じ、窓の外を見た。".utf8)
            .write(to: sourceURL)

        let service = EPUBImportService(rootDirectoryURL: root)
        let imported = try await service.importBook(
            from: sourceURL,
            existingFingerprints: []
        )
        let localURL = try LibraryPaths.bookURL(
            fileName: imported.localFileName,
            rootDirectoryURL: root
        )

        XCTAssertEqual(imported.sourceFormat, .text)
        XCTAssertEqual(imported.title, "静かな夜")
        XCTAssertEqual(localURL.pathExtension, "epub")
        XCTAssertTrue(FileManager.default.fileExists(atPath: localURL.path))
        XCTAssertGreaterThan(try Data(contentsOf: localURL).count, 100)
    }

    func testFreshImportedEPUBOpensAndBuildsNavigatorOnFirstAttempt() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let sourceURL = root.appendingPathComponent("first-open.txt")
        try Data("初回から開ける本文です。\n\n二つ目の段落です。".utf8)
            .write(to: sourceURL)
        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: sourceURL, existingFingerprints: [])
        let book = BookRecord(
            title: imported.title,
            author: imported.author,
            language: imported.language,
            sourceFormat: imported.sourceFormat.rawValue,
            localFileName: imported.localFileName,
            coverFileName: imported.coverFileName,
            fileFingerprint: imported.fileFingerprint
        )

        let publication = try await EPUBPublicationService(rootDirectoryURL: root)
            .open(book: book)
        XCTAssertFalse(publication.readingOrder.isEmpty)

        var controller: EPUBReaderViewController? = try EPUBReaderViewController(
            publication: publication,
            initialLocation: nil,
            fontSize: 1,
            theme: .coolGray,
            fontChoice: .serif,
            lineHeight: 1.4,
            paragraphSpacing: 1,
            pageMargins: 1,
            textOrientation: .horizontal,
            bookLanguage: imported.language
        )
        let windowScene = try XCTUnwrap(
            UIApplication.shared.connectedScenes
                .compactMap { $0 as? UIWindowScene }
                .first
        )
        let window = UIWindow(windowScene: windowScene)
        window.frame = CGRect(x: 0, y: 0, width: 393, height: 852)
        window.windowLevel = .alert + 1
        window.rootViewController = controller
        window.makeKeyAndVisible()
        controller?.loadViewIfNeeded()
        controller?.view.frame = window.bounds
        controller?.view.layoutIfNeeded()
        XCTAssertNotNil(controller?.navigator.view)

        var firstSpineScriptInstalled = false
        for _ in 0 ..< 200 {
            if let webView = firstWebView(in: controller?.navigator.view),
               let installed = try? await webView.evaluateJavaScript(
                   "globalThis.__jerreaderReaderSelectionBridgeVersion === 3"
               ) as? Bool,
               installed
            {
                firstSpineScriptInstalled = true
                break
            }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertTrue(
            firstSpineScriptInstalled,
            "The selection policy must be injected before the first Readium spine WebView loads"
        )

        window.rootViewController = nil
        window.isHidden = true
        controller = nil
        publication.close()
    }

    private actor MarkedTapService: TranslationService {
        var calls = 0
        func translate(text: String, sourceLanguage: LanguageCode?, targetLanguage: LanguageCode) async throws -> TranslationResult {
            calls += 1
            return try await MockTranslationService().translate(
                text: text, sourceLanguage: sourceLanguage, targetLanguage: targetLanguage)
        }
    }

    // Feed the visible navigator into the same callbacks as a loaded reader,
    // with actual in-memory annotation, translation, and word-window state.
    private func checkMarkedWindows(
        _ surface: any PublicationReaderController, _ book: BookRecord, _ mark: ReadingAnnotationRecord,
        root: URL, label: String, pairedTap: ((Bool, Int) async throws -> Void)? = nil,
        tap: () async throws -> Void, plain: () async throws -> Void
    ) async throws {
        let suite = "MarkedTap." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = try ModelContainer(
            for: BookRecord.self, TranslationCacheRecord.self, TranslationFavoriteRecord.self,
            ReadingBookmarkRecord.self, ReadingAnnotationRecord.self, WordLookupRecord.self, WordEncounterRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true))
        let context = store.mainContext
        context.insert(book)
        context.insert(mark)
        try context.save()
        let service = MarkedTapService()
        let settings = TranslationSettingsStore(defaults: defaults)
        settings.provider = .backendProxy
        settings.backendEndpoint = "https://test.invalid/local"
        settings.targetLanguage = .simplifiedChinese
        let model = EPUBReaderViewModel(book: book, modelContext: context,
            lexicalLookupService: MockLexicalLookupService(), translationSettings: settings,
            publicationService: EPUBPublicationService(rootDirectoryURL: root),
            backendTranslationServiceFactory: { _ in service })
        await model.load()
        defer { model.close() }
        let wired = try XCTUnwrap(model.controller)
        let gated = try XCTUnwrap(surface as? any ReaderWindowTapGated)
        model.wireWindowTapGate(on: surface)
        var opened: [UUID] = []
        let activate = wired.onAnnotationActivated
        surface.onAnnotationActivated = { id in opened.append(id); activate?(id) }
        var selections = 0
        surface.onSelectedText = { value in selections += 1; wired.onSelectedText?(value) }
        var cases: [(String, Bool, Bool, Int)] = [("none", false, true, 0)]
        if pairedTap == nil {
            cases += [("translation", false, true, 0), ("word", false, true, 0), ("translation", true, true, 0)]
        } else {
            for kind in ["translation", "word"] {
                for close in [true, false] {
                    for first in [false, true] {
                        for delay in [0, 300, 800] { cases.append((kind, close, first, delay)) }
                    }
                }
            }
        }
        for (number, entry) in cases.enumerated() {
            let (prior, closeOnly, noteFirst, delay) = entry
            opened.removeAll()
            gated.windowOutsideTapSetting = { closeOnly ? .closeOnly : .lookupNew }
            surface.setQuickSentenceTranslationEnabled(prior != "word")
            if prior == "word" {
                model.requestWordLookup(for: ReaderSelectionPayload(text: "shop", locatorJSON: nil, frame: nil))
                XCTAssertNotNil(model.wordWindow)
            } else if prior != "none" {
                model.requestTranslation(for: ReaderSelectionPayload(
                    text: "Previous window number \(number).", locatorJSON: nil, frame: nil))
                for _ in 0..<80 {
                    if case .success = model.translationState { break }
                    try await Task.sleep(for: .milliseconds(40))
                }
                guard case .success = model.translationState else { return XCTFail("Missing mock window \(label)") }
            }
            try await Task.sleep(for: .milliseconds(400))
            XCTAssertEqual(model.isWindowOpen, prior != "none")
            let before = await service.calls
            if let pairedTap, prior != "none" { try await pairedTap(noteFirst, delay) }
            else { try await tap() }
            try await Task.sleep(for: .milliseconds(850))
            let after = await service.calls
            XCTAssertEqual(model.presentedAnnotationEditor?.annotationID, closeOnly ? nil : mark.id, prior)
            XCTAssertEqual(opened, closeOnly ? [] : [mark.id], "\(prior) close=\(closeOnly) noteFirst=\(noteFirst) delay=\(delay)")
            XCTAssertFalse(model.isWindowOpen, prior)
            XCTAssertEqual(selections, 0, prior)
            XCTAssertEqual(before, after, prior)
            print("MARK-QA \(label) prior=\(prior) close=\(closeOnly) noteFirst=\(noteFirst) delay=\(delay) mark=\(mark.id) opened=\(opened.count) editor=\(String(describing: model.presentedAnnotationEditor?.annotationID)) calls=\(before)->\(after) window=\(model.isWindowOpen) selected=\(selections)")
            model.presentedAnnotationEditor = nil
        }
        try await Task.sleep(for: .milliseconds(400))
        surface.setQuickSentenceTranslationEnabled(true)
        let before = await service.calls
        try await plain()
        for _ in 0..<100 {
            if await service.calls > before { break }
            try await Task.sleep(for: .milliseconds(40))
        }
        let after = await service.calls
        XCTAssertEqual(selections, 1)
        XCTAssertEqual(after, before + 1)
        surface.onSelectedText = nil
        surface.onAnnotationActivated = nil
    }

    func testOneMarkedEPUBTouchIsOnlyANoteInEitherCallbackOrder() async throws {
        try await exerciseMarkedEPUB(overlapping: false)
    }

    func testClosedEPUBTouchCannotStealNextWordOrAnnotation() async throws {
        try await exerciseMarkedEPUB(overlapping: true)
    }

    func testFirstTapAtReusedPageCoordinatesWorksInBothDirections() async throws {
        try await exerciseMarkedEPUB(overlapping: true, acrossPages: true)
    }

    func testDelayedEPUBAnnotationAfterChapterTurn() async throws {
        try await exerciseMarkedEPUB(overlapping: true, acrossPages: true, delayed: .paginated)
    }

    func testDelayedEPUBAnnotationAfterScrollingWithinChapter() async throws {
        try await exerciseMarkedEPUB(overlapping: true, acrossPages: true, delayed: .scrolling)
    }

    private func exerciseMarkedEPUB(
        overlapping: Bool, acrossPages: Bool = false, delayed: ReaderReadingMode? = nil
    ) async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let url = root.appendingPathComponent(acrossPages ? "朝.epub" : "朝.txt")
        let line = "ミナは小さく頭を下げて、窓際の席に座った。"
        let rest = overlapping ? "風が止んだ。\n\n雨が降った。\n\n日が昇る。\n\n空は青い。" : "次の段落を読んだ。"
        if acrossPages {
            // Keep the timed chapter turn inside Readium's preload window.
            // A jump across many resources can rebuild both WebViews.
            let targets: [String]
            switch delayed {
            case .paginated: targets = ["庭"]
            case .scrolling: targets = ["庭", "空", "海", "虹", "花", "月", "雪", "星", "窓", "雲", "山", "森"]
            case nil: targets = ["庭", "空", "海"]
            }
            let plain = targets.map { "<p>ミナは小さく頭を上げて、\($0)を見た。</p>" }
            var documents = ["<p>\(line)</p>"] + plain
            if delayed == .scrolling {
                let spacer = String(repeating: "<p>遠くに灯りが見える。</p>", count: 36)
                documents = [documents[0] + spacer + plain.joined() + spacer]
            }
            _ = try await writeComicTestEPUB(to: url, documents: documents, images: [], fixedLayout: false)
        } else {
            try ("第一章　朝\n\n" + line + "\n\n" + rest).write(to: url, atomically: true, encoding: .utf8)
        }
        let item = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: url, existingFingerprints: [])
        let book = BookRecord(
            title: item.title, author: item.author, language: item.language,
            sourceFormat: item.sourceFormat.rawValue, localFileName: item.localFileName,
            coverFileName: item.coverFileName, fileFingerprint: item.fileFingerprint
        )
        let service = EPUBPublicationService(rootDirectoryURL: root)
        let publication = try await service.open(book: book)
        defer { publication.close() }
        let host = try EPUBReaderViewController(
            publication: publication, initialLocation: nil, fontSize: 1, theme: .coolGray,
            fontChoice: .serif, lineHeight: 1.4, paragraphSpacing: 1, pageMargins: 1,
            textOrientation: .horizontal, readingMode: delayed ?? .paginated, bookLanguage: item.language
        )
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.frame = CGRect(x: 0, y: 0, width: 393, height: 852)
        window.windowLevel = .alert + 1
        window.rootViewController = host
        window.makeKeyAndVisible()
        defer { window.isHidden = true; window.rootViewController = nil }
        host.view.layoutIfNeeded()
        host.setQuickSentenceTranslationEnabled(true)
        // currentLocation is published before the spread can render marks.
        // Wait for the active document and its decoration listener together.
        let ready = """
        document.readyState === 'complete' && document.body.innerText.includes('下げ') &&
          window.readium?.getDecorations('\(EPUBReaderViewController.annotationDecorationGroup)').isActivable()
        """
        var loaded: WKWebView?
        for _ in 0 ..< 300 {
            for web in allWebViews(in: host.navigator.view) where !web.isLoading {
                if host.navigator.currentLocation != nil,
                   (try? await web.evaluateJavaScript(ready) as? Bool) == true { loaded = web; break }
            }
            if loaded != nil { break }
            try await Task.sleep(for: .milliseconds(25))
        }
        let web = try XCTUnwrap(loaded, "no visible EPUB text with active decorations")
        let location = try XCTUnwrap(host.navigator.currentLocation)
        let locator = location.copy(text: { $0 = Locator.Text(after: "て、窓際の席に座った。", before: "ミナは小さく頭を", highlight: "下げ") })
        let note = ReadingAnnotationRecord(
            annotationKey: "epub-tap", bookID: book.id, bookTitle: book.title,
            locatorJSON: try XCTUnwrap(locator.readerJSONString), anchorJSON: nil,
            selectedText: "下げ", chapterTitle: "", progress: 0
        )
        host.applyAnnotations([ReaderAnnotationPresentation(note)])
        let query = """
        (() => {
          const item = window.readium.getDecorations('\(EPUBReaderViewController.annotationDecorationGroup)').items[0];
          const rect = item?.clickableElements?.[0]?.getBoundingClientRect();
          return rect?.width ? [rect.x + rect.width / 2, rect.y + rect.height / 2] : [];
        })()
        """
        var center: [Double] = []
        for _ in 0 ..< 200 {
            center = (try await web.evaluateJavaScript(query) as? [Double]) ?? []
            if center.count == 2 { break }
            try await Task.sleep(for: .milliseconds(20))
        }
        guard center.count == 2 else {
            let state = try await web.evaluateJavaScript("""
            JSON.stringify([document.visibilityState, location.pathname, document.body.innerText,
              window.readium.getDecorations('\(EPUBReaderViewController.annotationDecorationGroup)').items.map(i =>
                [i.decoration.id, i.clickableElements?.map(e => e.getBoundingClientRect())])])
            """)
            return XCTFail("Readium did not draw \(note.locatorJSON), DOM \(state)")
        }
        let zero = EPUBSelectionBridge.domViewportPoint(.zero, in: web)
        let point = web.convert(CGPoint(x: center[0] - zero.x, y: center[1] - zero.y), to: host.navigator.view)
        let click = """
        document.elementFromPoint(\(center[0]), \(center[1])).dispatchEvent(
          new MouseEvent('click', {bubbles:true, clientX:\(center[0]), clientY:\(center[1])}))
        """
        if overlapping {
            let other = location.copy(text: {
                $0 = Locator.Text(after: "の席に座った。", before: "下げて、", highlight: "窓際")
            })
            let second = ReadingAnnotationRecord(
                annotationKey: "other-tap", bookID: book.id, bookTitle: book.title,
                locatorJSON: try XCTUnwrap(other.readerJSONString), anchorJSON: nil,
                selectedText: "窓際", chapterTitle: "", progress: 0
            )
            host.applyAnnotations([ReaderAnnotationPresentation(note), ReaderAnnotationPresentation(second)])
            try await checkConsecutiveTouches(host, web: web, book: book, root: root, first: note, second: second,
                                             start: point, firstClick: click,
                                             pages: acrossPages ? publication.readingOrder : [], delayed: delayed)
            return
        }
        var notes: [UUID] = []
        var requests = 0
        var blanks = 0
        host.onSelectedText = { _ in requests += 1 }
        host.onAnnotationActivated = { notes.append($0) }
        host.onContentTap = { blanks += 1 }
        for noteFirst in [false, true] {
            for delay in [0, 300, 800] {
                notes.removeAll()
                if noteFirst { _ = try await web.evaluateJavaScript(click) }
                else { host.navigator(host.navigator, didTapAt: point) }
                if delay > 0 { try await Task.sleep(for: .milliseconds(delay)) }
                if noteFirst { host.navigator(host.navigator, didTapAt: point) }
                else { _ = try await web.evaluateJavaScript(click) }
                try await Task.sleep(for: .milliseconds(180))
                let context = "noteFirst=\(noteFirst), delay=\(delay)ms"
                XCTAssertEqual(notes, [note.id], context)
                XCTAssertEqual(requests, 0, context)
                XCTAssertEqual(blanks, 0, context)
            }
        }
        try await checkMarkedWindows(host, book, note, root: root, label: "epub", pairedTap: { noteFirst, delay in
            if noteFirst { _ = try await web.evaluateJavaScript(click) }
            else { host.navigator(host.navigator, didTapAt: point) }
            if delay > 0 { try await Task.sleep(for: .milliseconds(delay)) }
            if noteFirst { host.navigator(host.navigator, didTapAt: point) }
            else { _ = try await web.evaluateJavaScript(click) }
        }) {
            _ = try await web.evaluateJavaScript(click)
            host.navigator(host.navigator, didTapAt: point)
        } plain: {
            host.applyAnnotations([])
            try await Task.sleep(for: .milliseconds(350))
            host.navigator(host.navigator, didTapAt: point)
        }
        host.isWindowOpen = nil
        host.millisecondsSinceWindowClosed = nil
        host.onSelectedText = { _ in requests += 1 }
        // An unmarked tap at the exact same point must still select text.
        host.applyAnnotations([])
        host.navigator(host.navigator, didTapAt: point)
        for _ in 0 ..< 100 where requests == 0 { try await Task.sleep(for: .milliseconds(20)) }
        XCTAssertEqual(requests, 1)
    }

    private func checkDisplacedClicks(
        host: EPUBReaderViewController, model: EPUBReaderViewModel, service: MarkedTapService,
        mode: ReaderReadingMode, start: CGPoint, scratch: ModelContext,
        show: (Int, CGPoint) async throws -> WKWebView,
        hit: (WKWebView, CGPoint, Bool) async throws -> Void,
        stats: () -> (notes: Int, selections: Int, blanks: Int)
    ) async throws {
        XCTAssertEqual(host.isPaginated, mode == .paginated)
        if mode == .paginated {
            // Resolve and display both real chapters once before timing.
            _ = try await show(1, start)
            _ = try await show(0, start)
        }
        var total = 0
        for word in [false, true] {
            var index = 0
            for delay in [300, 800] {
                for after in [false, true] {
                    for offset in 0...2 {
                        index += 1
                        if mode == .paginated && !word {
                            // Always hit an uncached translation even though the
                            // same adjacent page is reused. Only this test's
                            // isolated, in-memory store is involved.
                            for entry in try scratch.fetch(FetchDescriptor<TranslationCacheRecord>()) {
                                scratch.delete(entry)
                            }
                            try scratch.save()
                        }
                        let point = CGPoint(x: start.x + CGFloat(offset), y: start.y)
                        let current = try await show(0, start)
                        host.setQuickSentenceTranslationEnabled(!word)
                        if word {
                            model.requestWordLookup(for: ReaderSelectionPayload(text: "shop", locatorJSON: nil, frame: nil))
                        } else {
                            model.requestTranslation(for: ReaderSelectionPayload(
                                text: "Before moving \(index)", locatorJSON: nil, frame: nil))
                            for _ in 0..<80 {
                                if case .success = model.translationState { break }
                                try await Task.sleep(for: .milliseconds(40))
                            }
                            guard case .success = model.translationState else { return XCTFail("No initial translation") }
                        }
                        guard model.isWindowOpen else { return XCTFail("No initial card") }
                        let protection = ReaderTapArbitration.windowCloseProtectionMs
                        if let previous = host.millisecondsSinceWindowClosed?(), previous < protection {
                            try await Task.sleep(for: .milliseconds(Int((protection - previous).rounded(.up))))
                        }
                        let before = await service.calls
                        host.holdNextDecoration = true
                        try await hit(current, start, true)
                        for _ in 0..<40 where host.holdNextDecoration { try await Task.sleep(for: .milliseconds(10)) }
                        guard !host.holdNextDecoration, !model.isWindowOpen else {
                            return XCTFail("No original decoration click held after the page callback")
                        }
                        let held = ProcessInfo.processInfo.systemUptime
                        let next = try await show(mode == .paginated ? 1 : index, point)
                        XCTAssertEqual(current === next, mode == .scrolling)
                        func waitFromClose(_ ms: Int) async throws {
                            let remaining = Double(ms) - 1000 * (ProcessInfo.processInfo.systemUptime - held)
                            if remaining > 0 { try await Task.sleep(for: .milliseconds(Int(remaining.rounded(.up)))) }
                        }
                        func deliver() async throws -> Int {
                            try await waitFromClose(delay)
                            let elapsed = try XCTUnwrap(host.deliverHeldDecoration())
                            XCTAssertGreaterThanOrEqual(elapsed * 1000, Double(delay))
                            // Let the WebView answer the live hit query.
                            _ = try await next.evaluateJavaScript("true")
                            try await Task.sleep(for: .milliseconds(100))
                            XCTAssertEqual(stats().notes, 0)
                            XCTAssertNil(model.presentedAnnotationEditor)
                            return Int(elapsed * 1000)
                        }
                        var ms = -1
                        if !after { ms = try await deliver() }
                        try await waitFromClose(Int(protection.rounded(.up)) + 1)
                        XCTAssertFalse(model.isWindowOpen)
                        XCTAssertEqual(stats().selections, total)
                        let middle = await service.calls
                        XCTAssertEqual(middle, before)
                        try await hit(next, point, false)
                        total += 1
                        for _ in 0..<100 {
                            if word && model.wordWindow != nil { break }
                            if !word, case .success = model.translationState { break }
                            try await Task.sleep(for: .milliseconds(20))
                        }
                        let newID = word ? model.wordWindow?.id : model.translationState.request?.id
                        XCTAssertNotNil(newID)
                        if after { ms = try await deliver() }
                        XCTAssertEqual(word ? model.wordWindow?.id : model.translationState.request?.id, newID)
                        XCTAssertTrue(model.isWindowOpen)
                        XCTAssertEqual(model.wordWindow != nil, word)
                        if !word {
                            guard case .success = model.translationState else { return XCTFail("Lost translation") }
                        }
                        let final = await service.calls
                        XCTAssertEqual(final - before, word ? 0 : 1)
                        XCTAssertEqual(stats().selections, total)
                        XCTAssertEqual(stats().notes, 0)
                        XCTAssertEqual(stats().blanks, 0)
                        print("DISPLACED-QA mode=\(mode.rawValue) word=\(word) delay=\(delay) actual=\(ms) after=\(after) dx=\(offset) calls=\(before)->\(middle)->\(final) notes=\(stats().notes) selected=\(stats().selections) window=\(model.isWindowOpen) sameID=\(newID != nil && (word ? model.wordWindow?.id : model.translationState.request?.id) == newID)")
                        model.dismissTranslation()
                    }
                }
            }
        }
        XCTAssertEqual(total, 24)
    }

    private func checkConsecutiveTouches(
        _ host: EPUBReaderViewController, web: WKWebView, book: BookRecord, root: URL,
        first: ReadingAnnotationRecord, second: ReadingAnnotationRecord, start: CGPoint, firstClick: String,
        pages: [ReadiumShared.Link], delayed: ReaderReadingMode?
    ) async throws {
        let suite = "ConsecutiveTaps." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = try ModelContainer(
            for: BookRecord.self, TranslationCacheRecord.self, TranslationFavoriteRecord.self,
            ReadingBookmarkRecord.self, ReadingAnnotationRecord.self, WordLookupRecord.self, WordEncounterRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true))
        let db = store.mainContext
        db.insert(book)
        db.insert(first)
        db.insert(second)
        try db.save()
        let service = MarkedTapService()
        let settings = TranslationSettingsStore(defaults: defaults)
        settings.provider = .backendProxy
        settings.backendEndpoint = "https://test.invalid/local"
        settings.targetLanguage = .simplifiedChinese
        let model = EPUBReaderViewModel(book: book, modelContext: db,
            lexicalLookupService: MockLexicalLookupService(), translationSettings: settings,
            publicationService: EPUBPublicationService(rootDirectoryURL: root),
            backendTranslationServiceFactory: { _ in service })
        await model.load()
        defer { model.close() }
        let wired = try XCTUnwrap(model.controller)
        model.wireWindowTapGate(on: host)
        host.windowOutsideTapSetting = { .closeOnly }
        var opened: [UUID] = []
        var selected: [String] = []
        var blanks = 0
        host.onAnnotationActivated = { id in opened.append(id); wired.onAnnotationActivated?(id) }
        host.onSelectedText = { item in selected.append(item.text); wired.onSelectedText?(item) }
        host.onContentTap = { blanks += 1 }
        if !pages.isEmpty {
            let home = web.scrollView.contentOffset
            let expectedPages = delayed == .scrolling ? 1 : (delayed == nil ? 4 : 2)
            guard pages.count == expectedPages else { return XCTFail("Unexpected test spine") }
            // Wait for the destination, not a prefetched offscreen web view.
            func show(_ index: Int, at point: CGPoint) async throws -> WKWebView {
                if delayed == .scrolling {
                    // Same resource, WebView and screen point. Only the
                    // scroll offset and the decoration under that point change.
                    let scroll = web.scrollView
                    let local = host.navigator.view.convert(point, to: web)
                    let position = EPUBSelectionBridge.domViewportPoint(local, in: web)
                    if index == 0 {
                        scroll.setContentOffset(home, animated: false)
                    } else {
                        let query = """
                        (() => {
                          const p = Array.from(document.querySelectorAll('p')).filter(
                            n => n.textContent.includes('上げて'))[\(index - 1)];
                          const range = document.createRange();
                          range.setStart(p.firstChild, 8); range.setEnd(p.firstChild, 9);
                          const r = range.getBoundingClientRect();
                          return r.top + r.height / 2;
                        })()
                        """
                        let value = try await web.evaluateJavaScript(query)
                        let y = try XCTUnwrap(value as? Double)
                        scroll.setContentOffset(CGPoint(x: home.x, y: scroll.contentOffset.y + y - position.y),
                                                animated: false)
                        XCTAssertGreaterThan(scroll.contentOffset.y, home.y + 100)
                    }
                    for _ in 0..<100 {
                        let dom = EPUBSelectionBridge.domViewportPoint(local, in: web)
                        let probe = """
                        (() => {
                          const p = document.caretRangeFromPoint(\(dom.x), \(dom.y))?.startContainer?.parentElement?.closest('p');
                          if (!p) return false;
                          if (\(index == 0)) return p.textContent.includes('下げて');
                          return Array.from(document.querySelectorAll('p')).filter(
                            n => n.textContent.includes('上げて')).indexOf(p) === \(index - 1);
                        })()
                        """
                        if (try? await web.evaluateJavaScript(probe) as? Bool) == true { return web }
                        try await Task.sleep(for: .milliseconds(20))
                    }
                    throw NSError(domain: "Missing scrolled paragraph at \(point)", code: index)
                }
                let link = pages[index]
                if host.navigator.currentLocation?.href != link.url() {
                    let moved = await host.navigator.go(to: link, options: .none)
                    XCTAssertTrue(moved)
                }
                for _ in 0 ..< 160 {
                    if host.navigator.currentLocation?.href == link.url() {
                        for candidate in allWebViews(in: host.navigator.view) where !candidate.isLoading {
                            let local = host.navigator.view.convert(point, to: candidate)
                            guard candidate.bounds.contains(local), candidate.window != nil else { continue }
                            let dom = EPUBSelectionBridge.domViewportPoint(local, in: candidate)
                            let probe = """
                            (() => {
                              if (document.readyState !== 'complete') return false;
                              const group = window.readium?.getDecorations('\(EPUBReaderViewController.annotationDecorationGroup)');
                              const x = \(dom.x), y = \(dom.y);
                              if (\(index == 0)) {
                                const item = group?.items.find(i => i.decoration.id === '\(first.id.uuidString)');
                                return !!item?.clickableElements?.some(e => {
                                  const r = e.getBoundingClientRect();
                                  return r.left < x && x < r.right && r.top < y && y < r.bottom;
                                });
                              }
                              const node = document.caretRangeFromPoint(x, y)?.startContainer;
                              return !!node?.textContent?.includes('上げて') && !group?.items?.length;
                            })()
                            """
                            if (try? await candidate.evaluateJavaScript(probe) as? Bool) == true { return candidate }
                        }
                    }
                    try await Task.sleep(for: .milliseconds(30))
                }
                throw NSError(domain: "Missing visible EPUB target at \(point)", code: index)
            }
            func hit(_ web: WKWebView, at point: CGPoint, marked: Bool) async throws {
                host.readerTouchBegan(at: point)
                if marked {
                    let dom = EPUBSelectionBridge.domViewportPoint(host.navigator.view.convert(point, to: web), in: web)
                    _ = try await web.evaluateJavaScript("""
                        document.elementFromPoint(\(dom.x), \(dom.y)).dispatchEvent(
                            new MouseEvent('click', {bubbles: true, clientX:\(dom.x), clientY:\(dom.y)}))
                        """)
                } else {
                    host.navigator(host.navigator, didTapAt: point)
                }
            }
            let a = CGPoint(x: start.x.rounded(), y: start.y.rounded())
            if let delayed {
                try await checkDisplacedClicks(host: host, model: model, service: service, mode: delayed, start: a,
                    scratch: db, show: show, hit: hit, stats: { (opened.count, selected.count, blanks) })
                return
            }
            for word in [false, true] {
                for offset in 0...2 {
                    for markFirst in [false, true] {
                        let b = CGPoint(x: a.x + CGFloat(offset), y: a.y)
                        let current = try await show(markFirst ? 0 : offset + 1, at: a)
                        host.setQuickSentenceTranslationEnabled(!word)
                        if word {
                            model.requestWordLookup(for: ReaderSelectionPayload(text: "shop", locatorJSON: nil, frame: nil))
                            XCTAssertNotNil(model.wordWindow)
                        } else {
                            model.requestTranslation(for: ReaderSelectionPayload(
                                text: "Before turning \(offset) \(markFirst)", locatorJSON: nil, frame: nil))
                            for _ in 0..<80 {
                                if case .success = model.translationState { break }
                                try await Task.sleep(for: .milliseconds(40))
                            }
                            guard case .success = model.translationState else { return XCTFail("No initial translation") }
                        }
                        XCTAssertTrue(model.isWindowOpen)
                        opened.removeAll()
                        selected.removeAll()
                        // The preceding case dismisses its last card directly.
                        // Do not start another case in that dismissal's guard.
                        // Keep both taps and the real turn below unmodified.
                        let guardMs = ReaderTapArbitration.windowCloseProtectionMs
                        let previous: Double? = host.millisecondsSinceWindowClosed?()
                        if let previous, previous < guardMs {
                            try await Task.sleep(for: .milliseconds(Int((guardMs - previous).rounded(.up))))
                        }
                        let ready: Double? = host.millisecondsSinceWindowClosed?()
                        if let ready { XCTAssertGreaterThanOrEqual(ready, guardMs) }
                        print("PAGE-SETUP word=\(word) markFirst=\(markFirst) dx=\(offset) previousMs=\(Int(previous ?? -1)) readyMs=\(Int(ready ?? -1))")
                        let before = await service.calls
                        try await hit(current, at: a, marked: markFirst)
                        for _ in 0..<40 where model.isWindowOpen { try await Task.sleep(for: .milliseconds(20)) }
                        XCTAssertFalse(model.isWindowOpen)
                        let next = try await show(markFirst ? offset + 1 : 0, at: b)
                        XCTAssertTrue(current !== next)
                        // An independent tap after the existing close guard.
                        try await Task.sleep(for: .milliseconds(300))
                        XCTAssertTrue(opened.isEmpty && selected.isEmpty)
                        let middle = await service.calls
                        XCTAssertEqual(middle, before)
                        try await hit(next, at: b, marked: !markFirst)
                        for _ in 0..<80 {
                            if !markFirst && !opened.isEmpty { break }
                            if markFirst && word && model.wordWindow != nil { break }
                            if markFirst && !word, case .success = model.translationState { break }
                            try await Task.sleep(for: .milliseconds(40))
                        }
                        let after = await service.calls
                        XCTAssertEqual(opened, markFirst ? [] : [first.id])
                        XCTAssertEqual(model.presentedAnnotationEditor?.annotationID, markFirst ? nil : first.id)
                        XCTAssertEqual(selected.count, markFirst ? 1 : 0)
                        XCTAssertEqual(after - before, markFirst && !word ? 1 : 0)
                        XCTAssertEqual(model.isWindowOpen, markFirst)
                        XCTAssertEqual(model.wordWindow != nil, markFirst && word)
                        XCTAssertEqual(blanks, 0)
                        print("PAGE-QA word=\(word) markFirst=\(markFirst) dx=\(offset) x=\(a.x)->\(b.x) y=\(a.y) notes=\(opened.count) selected=\(selected.count) calls=\(before)->\(middle)->\(after)")
                        model.presentedAnnotationEditor = nil
                        model.dismissTranslation()
                    }
                }
            }
            return
        }
        var plainIndex = 0
        for word in [false, true] {
            for anotherNote in [false, true] {
                for delay in [300, 800] {
                    let target = anotherNote ? "窓際" : ["風が止んだ", "雨が降った", "日が昇る", "空は青い"][plainIndex]
                    if !anotherNote { plainIndex += 1 }
                    let probe = """
                    (() => {
                      const group = window.readium.getDecorations('\(EPUBReaderViewController.annotationDecorationGroup)');
                      const item = group.items.find(t => t.decoration.id === '\(second.id.uuidString)');
                      if (!item?.clickableElements?.length) return [];
                      let r = item.clickableElements[0].getBoundingClientRect();
                      if (!\(anotherNote)) {
                        const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
                        while (walker.nextNode()) {
                          const node = walker.currentNode, i = node.data.indexOf('\(target)');
                          if (i < 0) continue;
                          const range = document.createRange();
                          range.setStart(node, i); range.setEnd(node, i + 1); r = range.getBoundingClientRect(); break;
                        }
                      }
                      return [r.x + r.width / 2, r.y + r.height / 2];
                    })()
                    """
                    let xy = try await web.evaluateJavaScript(probe) as? [Double] ?? []
                    guard xy.count == 2 else { return XCTFail("Missing second decoration") }
                    let zero = EPUBSelectionBridge.domViewportPoint(.zero, in: web)
                    let next = web.convert(CGPoint(x: xy[0] - zero.x, y: xy[1] - zero.y), to: host.navigator.view)
                    XCTAssertTrue(host.navigator.view.bounds.contains(next))
                    XCTAssertGreaterThan(hypot(next.x - start.x, next.y - start.y), 10)
                    host.setQuickSentenceTranslationEnabled(!word)
                    if word {
                        model.requestWordLookup(for: ReaderSelectionPayload(text: "shop", locatorJSON: nil, frame: nil))
                        XCTAssertNotNil(model.wordWindow)
                    } else {
                        model.requestTranslation(for: ReaderSelectionPayload(
                            text: "Initial \(target) \(delay)", locatorJSON: nil, frame: nil))
                        for _ in 0 ..< 80 {
                            if case .success = model.translationState { break }
                            try await Task.sleep(for: .milliseconds(40))
                        }
                        guard case .success = model.translationState else { return XCTFail("Initial card missing") }
                    }
                    XCTAssertTrue(model.isWindowOpen)
                    opened.removeAll()
                    selected.removeAll()
                    let before = await service.calls
                    host.readerTouchBegan(at: start)
                    host.navigator(host.navigator, didTapAt: start)
                    XCTAssertFalse(model.isWindowOpen)
                    host.readerTouchBegan(at: next)
                    // A arrives between B's down and up, or after B has
                    // already opened a new card / a different note.
                    try await Task.sleep(for: .milliseconds(300))
                    if delay == 300 {
                        _ = try await web.evaluateJavaScript(firstClick)
                        XCTAssertTrue(opened.isEmpty && selected.isEmpty)
                        let now = await service.calls
                        XCTAssertEqual(now, before)
                    }
                    host.navigator(host.navigator, didTapAt: next)
                    if anotherNote {
                        _ = try await web.evaluateJavaScript("""
                        document.elementFromPoint(\(xy[0]), \(xy[1])).dispatchEvent(
                          new MouseEvent('click', {bubbles:true, clientX:\(xy[0]), clientY:\(xy[1])}))
                        """)
                    }
                    if delay == 800 {
                        try await Task.sleep(for: .milliseconds(500))
                        _ = try await web.evaluateJavaScript(firstClick)
                    }
                    for _ in 0 ..< 80 {
                        if anotherNote ? !opened.isEmpty : model.isWindowOpen { break }
                        try await Task.sleep(for: .milliseconds(40))
                    }
                    try await Task.sleep(for: .milliseconds(300))
                    let after = await service.calls
                    XCTAssertEqual(opened, anotherNote ? [second.id] : [])
                    XCTAssertEqual(model.presentedAnnotationEditor?.annotationID, anotherNote ? second.id : nil)
                    XCTAssertEqual(selected.count, anotherNote ? 0 : 1)
                    if !anotherNote {
                        XCTAssertTrue(selected.first?.contains(String(target.prefix(1))) == true, "\(selected)")
                        XCTAssertEqual(model.wordWindow != nil, word)
                    }
                    XCTAssertEqual(model.isWindowOpen, !anotherNote)
                    XCTAssertEqual(blanks, 0)
                    XCTAssertEqual(after - before, anotherNote || word ? 0 : 1)
                    print("OVERLAP-QA word=\(word) anotherNote=\(anotherNote) delay=\(delay) firstNotes=\(opened.filter { $0 == first.id }.count) secondNotes=\(opened.filter { $0 == second.id }.count) selections=\(selected.count) calls=\(before)->\(after) window=\(model.isWindowOpen)")
                    model.presentedAnnotationEditor = nil
                    model.dismissTranslation()
                    try await Task.sleep(for: .milliseconds(300))
                }
            }
        }
    }

    func testCalibreRootStyleDoesNotDuplicateReadiumStyleInXHTML() throws {
        let page = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE html>
        <!-- <html style="ignored"> -->
        <html xmlns="http://www.w3.org/1999/xhtml" title="a > b" lang="ja"
            data-style="keep" style='font-size:1.136rem;writing-mode:vertical-rl;font-family:&quot;明朝&quot;'>
          <head title=">"><title>テスト</title></head>
          <body style="margin:0"><p style="color:red">第一章</p></body>
        </html>
        """
        func parsesAfterInjection(_ html: String) -> Bool {
            let injected = html.replacingOccurrences(
                of: "<html xmlns=", with: "<html style=\"--USER__view:readium-paged-on;\" xmlns="
            )
            let parser = XMLParser(data: Data(injected.utf8))
            return parser.parse() && parser.parserError == nil
        }
        XCTAssertFalse(parsesAfterInjection(page))
        let data = EPUBRootStyleNormalizer.normalize(Data(page.utf8))
        let output = try XCTUnwrap(String(data: data, encoding: .utf8))
        XCTAssertTrue(parsesAfterInjection(output))
        XCTAssertTrue(output.contains("<!-- <html style=\"ignored\"> -->"))
        XCTAssertTrue(output.contains("data-style=\"keep\""))
        XCTAssertTrue(output.contains(":root { font-size:1.136rem;writing-mode:vertical-rl;font-family:&quot;明朝&quot; }"))
        XCTAssertTrue(output.contains("<body style=\"margin:0\"><p style=\"color:red\">第一章</p></body>"))
        XCTAssertEqual(EPUBRootStyleNormalizer.normalize(data), data)
    }

    func testPDFTitleAndUTF16RootStyle() throws {
        XCTAssertEqual(EPUBImportService.pdfDisplayTitle("<8CBB91E390A28A4582CC8F94918A20566F6C2E362E696E6462>"), "現代世界の諸相 Vol.6")
        XCTAssertEqual(EPUBImportService.pdfDisplayTitle("<FEFF65E5672C>"), "日本")
        XCTAssertEqual(EPUBImportService.pdfDisplayTitle("A.indb 说明"), "A.indb 说明")
        XCTAssertNil(EPUBImportService.pdfDisplayTitle("<8CB>"))
        let page = "<html style='color:red'><!-- <head> --><head data-a='>' /><body>日本語</body></html>"
        for enc in [String.Encoding.utf16LittleEndian, .utf16BigEndian] {
            let data = try XCTUnwrap(("\u{FEFF}" + page).data(using: enc))
            let result = EPUBRootStyleNormalizer.normalize(data)
            let text = try XCTUnwrap(String(data: result.dropFirst(2), encoding: enc))
            XCTAssertTrue(text.contains("<!-- <head> -->"))
            XCTAssertTrue(text.contains("</style></head><body>日本語"))
            XCTAssertEqual(EPUBRootStyleNormalizer.normalize(result), result)
        }
    }

    func testRootStyleLeavesPlainDocumentsAndOtherAttributesAlone() {
        for page in [
            "<html><head></head><body style='color:red'>test</body></html>",
            "<html data-style='x' title=\" style='example' \"><head></head></html>",
            "<svg><html style='x:y'></html></svg>", "<html style='unfinished>"
        ] {
            let input = Data(page.utf8)
            XCTAssertEqual(EPUBRootStyleNormalizer.normalize(input), input)
        }
        let input = Data("\u{FEFF}<HTML STYLE='color:red' style=\"font-size:2em\"><HEAD></HEAD></HTML>".utf8)
        let expected = "\u{FEFF}<HTML><HEAD><style type=\"text/css\">:root { color:red;font-size:2em }</style></HEAD></HTML>"
        XCTAssertEqual(EPUBRootStyleNormalizer.normalize(input), Data(expected.utf8))
    }

    func testCalibreEPUBRendersPublisherStyleAcrossDirectionChanges() async throws {
        try await checkVerticalEPUBDirectionChanges(calibreRoot: true)
    }

    /// End-to-end proof for the one-tap vertical/horizontal switch on the book
    /// shape that used to defeat it: a Japanese publication whose own
    /// stylesheet pins `vertical-rl`. Readium's `cjk-horizontal` variant
    /// declares no writing mode at all, so before the writing-mode policy the
    /// text stayed vertical here no matter which preferences were submitted.
    func testVerticalJapaneseEPUBSwitchesToHorizontalAndBackWithReadingDirection() async throws {
        try await checkVerticalEPUBDirectionChanges(calibreRoot: false)
    }

    private func checkVerticalEPUBDirectionChanges(calibreRoot: Bool) async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(
            at: root,
            withIntermediateDirectories: true
        )
        defer { try? FileManager.default.removeItem(at: root) }

        let sourceURL = root.appendingPathComponent("vertical-source.epub")
        try await writeVerticalJapaneseEPUB(
            to: sourceURL, repetitions: 120, calibreRoot: calibreRoot
        )
        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: sourceURL, existingFingerprints: [])
        let immutableBookURL = try LibraryPaths.bookURL(
            fileName: imported.localFileName, rootDirectoryURL: root
        )
        let immutableBookData = try Data(contentsOf: immutableBookURL)
        let immutableBookAttributes = try FileManager.default.attributesOfItem(atPath: immutableBookURL.path)
        let immutableBookDate = try XCTUnwrap(immutableBookAttributes[.modificationDate] as? Date)
        let book = BookRecord(
            title: imported.title,
            author: imported.author,
            language: imported.language,
            sourceFormat: imported.sourceFormat.rawValue,
            localFileName: imported.localFileName,
            coverFileName: imported.coverFileName,
            fileFingerprint: imported.fileFingerprint
        )
        let publication = try await EPUBPublicationService(rootDirectoryURL: root)
            .open(book: book)
        defer {
            publication.close()
            XCTAssertEqual(try? Data(contentsOf: immutableBookURL), immutableBookData)
            let finalAttributes = try? FileManager.default.attributesOfItem(atPath: immutableBookURL.path)
            let finalDate = finalAttributes?[.modificationDate] as? Date
            XCTAssertEqual(finalDate, immutableBookDate, "Reading and layout changes must preserve the publication modification date")
        }

        let layout = await JapanesePublicationLayoutDetector.detect(
            in: publication,
            fallbackLanguage: imported.language
        )
        XCTAssertEqual(
            layout,
            .verticalRTL,
            "The fixture must be recognised as a right-to-left vertical book"
        )

        var controller: EPUBReaderViewController? = try EPUBReaderViewController(
            publication: publication,
            initialLocation: nil,
            fontSize: 1,
            theme: .light,
            fontChoice: .serif,
            lineHeight: 1.4,
            paragraphSpacing: 1,
            pageMargins: 1,
            textOrientation: .publication,
            publicationLayout: layout,
            readingMode: .paginated,
            customBackgroundHex: "",
            bookLanguage: imported.language
        )
        let windowScene = try XCTUnwrap(
            UIApplication.shared.connectedScenes
                .compactMap { $0 as? UIWindowScene }
                .first
        )
        let window = UIWindow(windowScene: windowScene)
        window.frame = CGRect(x: 0, y: 0, width: 393, height: 852)
        window.windowLevel = .alert + 1
        window.rootViewController = controller
        window.makeKeyAndVisible()
        defer {
            window.rootViewController = nil
            window.isHidden = true
            controller = nil
        }
        controller?.loadViewIfNeeded()
        controller?.view.frame = window.bounds
        controller?.view.layoutIfNeeded()

        // Reading the writing mode while the chapter is still loading is
        // meaningless: before its stylesheet is applied even a vertical book
        // computes as `horizontal-tb`, which would make this test pass without
        // the policy doing anything. Only a fully loaded document counts, and
        // the value has to survive a confirmation pass.
        func chapterWritingMode() async -> String? {
            for webView in allWebViews(in: controller?.navigator.view) {
                guard let value = try? await webView.evaluateJavaScript(
                    """
                    (() => {
                      if (document.readyState !== 'complete') return null;
                      if (!document.getElementById('paragraph') || document.querySelector('parsererror')) return null;
                      if (\(calibreRoot ? "true" : "false")) {
                        const root = getComputedStyle(document.documentElement);
                        if (root.getPropertyValue('--book-marker').trim() !== 'calibre') return null;
                        // Readium may override the font size. Check the parsed publisher rule separately.
                        const styles = Array.from(document.querySelectorAll('head style'));
                        if (!styles.some(s => Array.from(s.sheet?.cssRules ?? []).some(rule =>
                          rule.selectorText === ':root' && rule.style.fontSize === '1.136rem'
                        ))) return null;
                      }
                      const mode = getComputedStyle(document.documentElement).writingMode;
                      const links = Array.from(document.querySelectorAll('link[rel="stylesheet"]'));
                      const css = links.map(link => link.getAttribute('href') || '').filter(href => href.includes('ReadiumCSS'));
                      if (!css.length || mode.startsWith('vertical') !== css.some(href => href.includes('/cjk-vertical/'))) return null;
                      return mode;
                    })()
                    """
                ) as? String, !value.isEmpty else { continue }
                return value
            }
            return nil
        }

        func settledWritingMode(
            expecting expected: String,
            timeoutSteps: Int = 240
        ) async -> String? {
            var last: String?
            for _ in 0 ..< timeoutSteps {
                controller?.view.layoutIfNeeded()
                let value = await chapterWritingMode()
                if let value {
                    last = value
                    if value == expected {
                        try? await Task.sleep(for: .milliseconds(650))
                        controller?.view.layoutIfNeeded()
                        let confirmed = await chapterWritingMode()
                        if confirmed == expected { return expected }
                        last = confirmed ?? last
                    }
                }
                try? await Task.sleep(for: .milliseconds(50))
            }
            return last
        }

        // 原版：竖排 + 从右向左翻页。
        let verticalMode = await settledWritingMode(expecting: "vertical-rl")
        XCTAssertEqual(verticalMode, "vertical-rl")
        XCTAssertEqual(controller?.navigator.settings.readingProgression, .rtl)
        XCTAssertEqual(controller?.navigator.settings.verticalText, true)
        func visibleCharacterIDs(_ label: String) async throws -> (Set<String>, Int) {
            let webView = try XCTUnwrap(allWebViews(in: controller?.navigator.view).first)
            let geometryValue = try await webView.evaluateJavaScript("""
                (() => {
                    const w = innerWidth, h = innerHeight;
                    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
                    let node, nodeIndex = 0, clipped = 0, total = 0;
                    const visible = [], edges = [];
                    while (node = walker.nextNode()) {
                        const index = nodeIndex++;
                        if (!node.textContent.trim() || node.parentElement.closest('rt,rp,script,style')) continue;
                        for (let i = 0; i < node.length; i++) {
                            if (/\\s/.test(node.data[i])) continue;
                            total++;
                            const range = document.createRange(); range.setStart(node,i); range.setEnd(node,i+1);
                            const r = range.getBoundingClientRect();
                            if (r.width < 1 || r.right <= 0 || r.left >= w || r.bottom <= 0 || r.top >= h) continue;
                            visible.push(index + ':' + i);
                            if (r.left < -0.5 || r.right > w + 0.5) {
                                clipped++;
                                if (edges.length < 4) edges.push({left:r.left, right:r.right, text:node.data[i]});
                            }
                        }
                    }
                    const style = getComputedStyle(document.documentElement);
                    return {width:w, height:h, visible, total, clipped, edges, scrollX,
                      bodyWidth:document.body.scrollWidth, documentWidth:document.scrollingElement.scrollWidth,
                      bodyAxis:getComputedStyle(document.body).getPropertyValue('-webkit-column-axis'),
                      bodyLayoutWidth:getComputedStyle(document.body).width,
                      axis:style.getPropertyValue('-webkit-column-axis'), columns:style.columnWidth};
                })()
                """)
            let geometry = try XCTUnwrap(geometryValue as? [String: Any])
            let attachment = XCTAttachment(string: String(describing: geometry))
            attachment.name = "vertical-edge-geometry-" + label
            attachment.lifetime = .keepAlways
            add(attachment)
            let screenshot = XCTAttachment(image: UIGraphicsImageRenderer(bounds: webView.bounds).image { _ in
                webView.drawHierarchy(in: webView.bounds, afterScreenUpdates: true)
            })
            screenshot.name = "vertical-page-edges-" + label
            screenshot.lifetime = .keepAlways
            add(screenshot)
            XCTAssertTrue(webView.scrollView.isPagingEnabled, "Loading must not disable page snapping")
            XCTAssertEqual(geometry["clipped"] as? Int, 0, "Both outer columns must be fully visible: \(label)")
            let visible = Set(geometry["visible"] as? [String] ?? [])
            XCTAssertGreaterThan(visible.count, 0)
            return (visible, geometry["total"] as? Int ?? 0)
        }
        func assertCompleteVerticalPages(prefix: String) async throws {
            let webView = try XCTUnwrap(allWebViews(in: controller?.navigator.view).first)
            // A font change preserves the current passage. A DOM scroll does
            // not end that restoration, so walk back like a reader would.
            func chapterOffset() async throws -> Double {
                let value = try await webView.evaluateJavaScript("window.scrollX")
                return try XCTUnwrap(value as? NSNumber).doubleValue
            }
            for _ in 0..<48 {
                let before = try await chapterOffset()
                if abs(before) < 0.5 { break }
                controller?.navigateBackward()
                try await Task.sleep(for: .milliseconds(600))
                let after = try await chapterOffset()
                if abs(after - before) < 0.5 { break }
            }
            let start = try await chapterOffset()
            XCTAssertEqual(start, 0, accuracy: 0.5, "\(prefix) must start at the first vertical page")
            let firstPage = try await visibleCharacterIDs(prefix + "first")
            var allVisible = firstPage.0
            var pages = [firstPage.0]
            var pageTurns = 0
            while pageTurns < 48 {
                let scrollView = try XCTUnwrap(allWebViews(in: controller?.navigator.view).first?.scrollView)
                let before = scrollView.contentOffset.x
                controller?.navigateForward()
                try await Task.sleep(for: .milliseconds(600))
                if abs(scrollView.contentOffset.x - before) < 0.5 { break }
                pageTurns += 1
                let page = try await visibleCharacterIDs(prefix + "next-\(pageTurns)")
                allVisible.formUnion(page.0)
                pages.append(page.0)
            }
            XCTAssertGreaterThan(pageTurns, 0, "The long fixture must exercise an actual page boundary")
            XCTAssertEqual(allVisible.count, firstPage.1, "No characters may disappear between vertical pages")
            for index in pages.dropLast().indices.reversed() {
                controller?.navigateBackward()
                try await Task.sleep(for: .milliseconds(600))
                let previous = try await visibleCharacterIDs(prefix + "previous-\(index)")
                XCTAssertEqual(previous.0, pages[index], "Backward pagination must revisit the same complete page without skipping")
            }

        }
        try await assertCompleteVerticalPages(prefix: "normal-")
        // Switch layouts from inside the chapter, not from its already-aligned edge.
        for _ in 0..<2 {
            controller?.navigateForward()
            try await Task.sleep(for: .milliseconds(600))
        }

        // Match the app: preference changes occur while a settings sheet covers the reader.
        let preferencesSheet = UIViewController()
        preferencesSheet.modalPresentationStyle = .pageSheet
        controller?.present(preferencesSheet, animated: false)
        try await Task.sleep(for: .milliseconds(200))

        // 一键横排：文字必须真的变横，翻页方向必须变成从左向右。
        controller?.applyPreferences(
            fontSize: 1,
            theme: .light,
            fontChoice: .serif,
            lineHeight: 1.4,
            paragraphSpacing: 1,
            pageMargins: 1,
            textOrientation: .horizontal,
            readingMode: .paginated,
            customBackgroundHex: ""
        )
        try await Task.sleep(for: .milliseconds(750))
        preferencesSheet.dismiss(animated: false)
        let horizontalMode = await settledWritingMode(expecting: "horizontal-tb")
        XCTAssertEqual(
            horizontalMode,
            "horizontal-tb",
            "The publisher's own vertical CSS must not survive the switch"
        )
        XCTAssertEqual(controller?.navigator.settings.readingProgression, .ltr)
        XCTAssertEqual(controller?.navigator.settings.verticalText, false)
        for webView in allWebViews(in: controller?.navigator.view) {
            XCTAssertTrue(webView.scrollView.isPagingEnabled, "Horizontal page mode must keep Readium's UIKit snapping")
        }

        // 切回原版：把版式交还给出版物，方向也回到从右向左。
        controller?.applyPreferences(
            fontSize: 1,
            theme: .light,
            fontChoice: .serif,
            lineHeight: 1.4,
            paragraphSpacing: 1,
            pageMargins: 1,
            textOrientation: .publication,
            readingMode: .paginated,
            customBackgroundHex: ""
        )
        let restoredMode = await settledWritingMode(expecting: "vertical-rl")
        XCTAssertEqual(restoredMode, "vertical-rl")
        XCTAssertEqual(controller?.navigator.settings.readingProgression, .rtl)
        XCTAssertEqual(controller?.navigator.settings.verticalText, true)
        _ = try await visibleCharacterIDs("restored")

        controller?.applyPreferences(
            fontSize: 1.5, theme: .light, fontChoice: .serif,
            lineHeight: 1.6, paragraphSpacing: 1.3, pageMargins: 1.5,
            textOrientation: .publication, readingMode: .paginated,
            customBackgroundHex: ""
        )
        _ = await settledWritingMode(expecting: "vertical-rl")
        var fontSettled = false
        for _ in 0..<100 {
            if let webView = allWebViews(in: controller?.navigator.view).first,
               let size = try? await webView.evaluateJavaScript("parseFloat(getComputedStyle(document.body).fontSize)") as? Double,
               size >= 23 {
                fontSettled = true
                break
            }
            try await Task.sleep(for: .milliseconds(50))
        }
        XCTAssertTrue(fontSettled, "The larger-font pagination must actually be rendered")
        try await Task.sleep(for: .milliseconds(350))
        try await assertCompleteVerticalPages(prefix: "large-")
    }

    /// Runs the same vertical/horizontal round trip against a real book on
    /// disk. Publications differ wildly in *where* they declare the vertical
    /// mode — on `<html>` via a class, on `html` via an element selector, on
    /// an inner wrapper, or nowhere at all (leaving it to Readium) — so a
    /// suspect book can be checked directly. The simulator does not inherit
    /// the shell environment, so the variable needs the `TEST_RUNNER_` prefix
    /// that xcodebuild forwards and strips:
    ///
    ///     TEST_RUNNER_JERREADER_LAYOUT_EPUB_PATH="/path/to/book.epub" \
    ///       xcodebuild test -project Jerreader.xcodeproj -scheme Jerreader \
    ///       -destination 'platform=iOS Simulator,name=iPhone 16 Pro' \
    ///       -only-testing:JerreaderTests/LibraryTests/testExternalEPUBSwitchesBetweenVerticalAndHorizontal \
    ///       CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO
    ///
    /// No book is committed to the repository; without the variable this skips.
    func testExternalEPUBSwitchesBetweenVerticalAndHorizontal() async throws {
        guard let path = ProcessInfo.processInfo.environment[
            "JERREADER_LAYOUT_EPUB_PATH"
        ], !path.isEmpty else {
            throw XCTSkip("Set JERREADER_LAYOUT_EPUB_PATH to check a real book")
        }
        let sourceURL = URL(fileURLWithPath: path)
        XCTAssertTrue(
            FileManager.default.fileExists(atPath: sourceURL.path),
            "No EPUB at \(sourceURL.path)"
        )

        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(
            at: root,
            withIntermediateDirectories: true
        )
        defer { try? FileManager.default.removeItem(at: root) }

        let sourceBefore = try comicTestSnapshot(sourceURL)
        defer { XCTAssertEqual(try? comicTestSnapshot(sourceURL), sourceBefore) }
        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: sourceURL, existingFingerprints: [])
        let storedURL = try LibraryPaths.bookURL(fileName: imported.localFileName, rootDirectoryURL: root)
        let storedBefore = try comicTestSnapshot(storedURL)
        XCTAssertEqual(sourceBefore.sha256, storedBefore.sha256)
        defer { XCTAssertEqual(try? comicTestSnapshot(storedURL), storedBefore) }
        let book = BookRecord(
            title: imported.title,
            author: imported.author,
            language: imported.language,
            sourceFormat: imported.sourceFormat.rawValue,
            localFileName: imported.localFileName,
            coverFileName: imported.coverFileName,
            fileFingerprint: imported.fileFingerprint
        )
        let publication = try await EPUBPublicationService(rootDirectoryURL: root)
            .open(book: book)
        defer { publication.close() }

        let layout = await JapanesePublicationLayoutDetector.detect(
            in: publication,
            fallbackLanguage: imported.language
        )
        XCTAssertTrue(
            layout.verticalText,
            "\(imported.title) was not detected as a vertical publication"
        )

        // Start on a spine item that actually carries body text. The opening
        // items of a real book are a cover and a title page, and those are
        // exactly the pages whose markup is least representative.
        let htmlLinks = publication.readingOrder.filter {
            $0.mediaType?.isHTML != false
        }
        let textLink = htmlLinks.isEmpty
            ? nil
            : htmlLinks[min(htmlLinks.count / 3, htmlLinks.count - 1)]
        let initialLocation = textLink.flatMap { link -> Locator? in
            guard let href = AnyURL(string: link.href) else { return nil }
            return Locator(
                href: href,
                mediaType: link.mediaType ?? .xhtml,
                title: link.title,
                locations: .init(progression: 0)
            )
        }

        var controller: EPUBReaderViewController? = try EPUBReaderViewController(
            publication: publication,
            initialLocation: initialLocation,
            fontSize: 1,
            theme: .light,
            fontChoice: .serif,
            lineHeight: 1.4,
            paragraphSpacing: 0,
            pageMargins: 1,
            textOrientation: .publication,
            publicationLayout: layout,
            readingMode: .paginated,
            customBackgroundHex: "",
            bookLanguage: imported.language
        )
        let windowScene = try XCTUnwrap(
            UIApplication.shared.connectedScenes
                .compactMap { $0 as? UIWindowScene }
                .first
        )
        let window = UIWindow(windowScene: windowScene)
        // Use the same logical viewport and default paragraph spacing as the Android visual check.
        window.frame = CGRect(x: 0, y: 0, width: 402, height: 874)
        window.windowLevel = .alert + 1
        window.rootViewController = controller
        window.makeKeyAndVisible()
        defer {
            window.rootViewController = nil
            window.isHidden = true
            controller = nil
        }
        controller?.loadViewIfNeeded()
        controller?.view.frame = window.bounds
        controller?.view.layoutIfNeeded()

        func loadedWritingMode() async -> String? {
            for webView in allWebViews(in: controller?.navigator.view) {
                guard let value = try? await webView.evaluateJavaScript(
                    """
                    (() => {
                      if (document.readyState !== 'complete') return null;
                      if (!document.body?.textContent?.trim() || document.querySelector('parsererror')) return null;
                      return getComputedStyle(document.documentElement).writingMode;
                    })()
                    """
                ) as? String, !value.isEmpty else { continue }
                return value
            }
            return nil
        }

        func settled(expecting expected: String) async -> String? {
            var last: String?
            for _ in 0 ..< 240 {
                controller?.view.layoutIfNeeded()
                if let value = await loadedWritingMode() {
                    last = value
                    if value == expected {
                        try? await Task.sleep(for: .milliseconds(250))
                        controller?.view.layoutIfNeeded()
                        let confirmed = await loadedWritingMode()
                        if confirmed == expected { return expected }
                        last = confirmed ?? last
                    }
                }
                try? await Task.sleep(for: .milliseconds(50))
            }
            return last
        }

        // Only export pages during an explicit visual comparison with the Android fixture.
        func captureLayout(_ name: String) {
            guard ProcessInfo.processInfo.environment["JERREADER_CAPTURE_LAYOUT"] == "1" else { return }
            let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
                window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
            }
            let attachment = XCTAttachment(image: image)
            attachment.name = "iphone-calibre-\(name)"
            attachment.lifetime = .keepAlways
            add(attachment)
        }

        let openedMode = await settled(expecting: "vertical-rl")
        captureLayout("vertical")
        XCTAssertEqual(
            openedMode,
            "vertical-rl",
            "\(imported.title) did not open as a vertical book"
        )
        XCTAssertEqual(controller?.navigator.settings.readingProgression, .rtl)

        controller?.applyPreferences(
            fontSize: 1,
            theme: .light,
            fontChoice: .serif,
            lineHeight: 1.4,
            paragraphSpacing: 0,
            pageMargins: 1,
            textOrientation: .horizontal,
            readingMode: .paginated,
            customBackgroundHex: ""
        )
        let horizontalMode = await settled(expecting: "horizontal-tb")
        captureLayout("horizontal")
        XCTAssertEqual(
            horizontalMode,
            "horizontal-tb",
            "\(imported.title) did not switch to horizontal"
        )
        XCTAssertEqual(controller?.navigator.settings.readingProgression, .ltr)

        controller?.applyPreferences(
            fontSize: 1,
            theme: .light,
            fontChoice: .serif,
            lineHeight: 1.4,
            paragraphSpacing: 0,
            pageMargins: 1,
            textOrientation: .publication,
            readingMode: .paginated,
            customBackgroundHex: ""
        )
        let restoredMode = await settled(expecting: "vertical-rl")
        XCTAssertEqual(
            restoredMode,
            "vertical-rl",
            "\(imported.title) did not return to the publication layout"
        )
        XCTAssertEqual(controller?.navigator.settings.readingProgression, .rtl)

        if let query = ProcessInfo.processInfo.environment["JERREADER_LAYOUT_SEARCH"], !query.isEmpty {
            let reader = try XCTUnwrap(controller)
            let hits = try await reader.search(query)
            let hit = try XCTUnwrap(hits.first)
            XCTAssertNotEqual(hit.href, initialLocation?.href)
            reader.navigate(to: hit)
            let literal = String(decoding: try JSONEncoder().encode(query), as: UTF8.self)
            func targetVisible() async -> Bool {
                for web in allWebViews(in: reader.navigator.view) where web.window != nil {
                    guard web.convert(web.bounds, to: window).intersects(window.bounds) else { continue }
                    let result = try? await web.evaluateJavaScript("""
                        (() => {
                            const query = \(literal);
                            const w = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
                            for (let n = w.nextNode(); n; n = w.nextNode()) {
                                if (n.parentElement.closest('rt,rp,script,style')) continue;
                                const i = n.data.indexOf(query);
                                if (i < 0) continue;
                                const r = document.createRange();
                                r.setStart(n,i); r.setEnd(n,i+query.length);
                                const b = r.getBoundingClientRect();
                                return b.width > 0 && b.height > 0 && b.left >= 0 && b.right <= innerWidth
                                    && b.top >= 0 && b.bottom <= innerHeight;
                            }
                            return false;
                        })()
                        """)
                    if result as? Bool == true { return true }
                }
                return false
            }
            for _ in 0..<100 {
                if await targetVisible() { break }
                try await Task.sleep(for: .milliseconds(150))
            }
            try await Task.sleep(for: .seconds(1))
            captureLayout("search-arrived")
            let visible = await targetVisible()
            XCTAssertTrue(visible, "First match is outside the viewport after chapter navigation")
        }
    }

    func testExternalRubyEPUBRecoversBaseSelectionInHorizontalAndVerticalModes() async throws {
        // A real book from outside the repository: a path the simulator can
        // read (JERREADER_RUBY_EPUB_PATH, 2.5.0), or one copied into the test
        // host as a resource.
        let sourceURL: URL
        if let path = ProcessInfo.processInfo.environment["JERREADER_RUBY_EPUB_PATH"], !path.isEmpty {
            sourceURL = URL(fileURLWithPath: path)
        } else {
            let resourceName = ProcessInfo.processInfo.environment[
                "JERREADER_RUBY_EPUB_RESOURCE"
            ] ?? (Bundle.main.url(
                forResource: "RealRubyBook",
                withExtension: "epub"
            ) == nil ? nil : "RealRubyBook")
            guard let resourceName else {
                throw XCTSkip("Set JERREADER_RUBY_EPUB_PATH or JERREADER_RUBY_EPUB_RESOURCE for a real EPUB check")
            }
            sourceURL = try XCTUnwrap(
                Bundle.main.url(forResource: resourceName, withExtension: "epub"),
                "The requested real EPUB fixture is not present in the test host"
            )
        }
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let sourceBefore = try comicTestSnapshot(sourceURL)
        defer { XCTAssertEqual(try? comicTestSnapshot(sourceURL), sourceBefore) }
        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: sourceURL, existingFingerprints: [])
        let storedURL = try LibraryPaths.bookURL(fileName: imported.localFileName, rootDirectoryURL: root)
        let storedBefore = try comicTestSnapshot(storedURL)
        XCTAssertEqual(sourceBefore.sha256, storedBefore.sha256)
        defer { XCTAssertEqual(try? comicTestSnapshot(storedURL), storedBefore) }
        let book = BookRecord(
            title: imported.title,
            author: imported.author,
            language: imported.language,
            sourceFormat: imported.sourceFormat.rawValue,
            localFileName: imported.localFileName,
            coverFileName: imported.coverFileName,
            fileFingerprint: imported.fileFingerprint
        )
        let publication = try await EPUBPublicationService(rootDirectoryURL: root)
            .open(book: book)
        defer { publication.close() }
        // The original fixture names its ruby chapter part0005; the 2.5.0
        // verification copy of the same novel names chapters p-00N, and p-001
        // opens with a mono ruby (base, rt, base, rt) on its first screen.
        let chapterKeys = [
            ProcessInfo.processInfo.environment["JERREADER_RUBY_EPUB_CHAPTER"],
            "part0005",
            "p-001",
            "p-005"
        ].compactMap { $0 }.filter { !$0.isEmpty }
        let rubyChapter = try XCTUnwrap(
            chapterKeys.lazy.compactMap { key in
                publication.readingOrder.first(where: { $0.href.contains(key) })
            }.first,
            "The supplied verification book no longer contains the expected ruby chapter"
        )
        let rubyHref = try XCTUnwrap(
            AnyURL(string: rubyChapter.href),
            "The real ruby chapter has an invalid HREF"
        )
        let rubyLocator = Locator(
            href: rubyHref,
            mediaType: rubyChapter.mediaType ?? .xhtml,
            title: rubyChapter.title,
            locations: .init(progression: 0)
        )

        let detected = await JapanesePublicationLayoutDetector.detect(in: publication, fallbackLanguage: imported.language)
        var controller: EPUBReaderViewController? = try EPUBReaderViewController(
            publication: publication,
            initialLocation: rubyLocator,
            fontSize: 1,
            theme: .coolGray,
            fontChoice: .serif,
            lineHeight: 1.4,
            paragraphSpacing: 1,
            pageMargins: 1,
            textOrientation: .horizontal,
            publicationLayout: detected,
            bookLanguage: imported.language
        )
        let windowScene = try XCTUnwrap(
            UIApplication.shared.connectedScenes
                .compactMap { $0 as? UIWindowScene }
                .first
        )
        let window = UIWindow(windowScene: windowScene)
        window.frame = CGRect(x: 0, y: 0, width: 393, height: 852)
        window.windowLevel = .alert + 1
        window.rootViewController = controller
        window.makeKeyAndVisible()
        defer {
            window.rootViewController = nil
            window.isHidden = true
            controller = nil
        }
        controller?.loadViewIfNeeded()
        controller?.view.frame = window.bounds
        controller?.view.layoutIfNeeded()

        var rubyWebView: WKWebView?
        for _ in 0 ..< 300 {
            for candidate in allWebViews(in: controller?.navigator.view) {
                guard let controller,
                      candidate.convert(candidate.bounds, to: controller.view)
                        .intersects(controller.view.bounds)
                else { continue }
                let state = try? await candidate.evaluateJavaScript(
                    """
                    ({
                      rubyCount: document.querySelectorAll('ruby > rt').length,
                      bridgeVersion: globalThis.__jerreaderReaderSelectionBridgeVersion || 0
                    })
                    """
                ) as? [String: Any]
                if (state?["rubyCount"] as? NSNumber)?.intValue ?? 0 > 0,
                   (state?["bridgeVersion"] as? NSNumber)?.intValue == 3 {
                    rubyWebView = candidate
                    break
                }
            }
            if rubyWebView != nil { break }
            try await Task.sleep(for: .milliseconds(20))
        }
        let webView = try XCTUnwrap(
            rubyWebView,
            "Readium did not render the real ruby chapter with selection bridge v3"
        )

        // The selection geometry only keeps boxes inside the viewport, and a
        // paginated chapter does not bring a later page in for scrollIntoView,
        // so the fixture picks a ruby the reader actually shows. A mono ruby
        // (base, rt, base, rt) is preferred: it exercises the paired-reading path.
        let rubyHelpers = """
        const jerreaderTestPickRuby = () => {
          const onScreen = (element) => Array.from(element.getClientRects()).some((rect) =>
            rect.width > 1 && rect.height > 1 &&
            rect.left >= 0 && rect.top >= 0 &&
            rect.right <= window.innerWidth && rect.bottom <= window.innerHeight
          );
          const readings = (candidate) =>
            Array.from(candidate.children).filter((child) => child.matches('rt')).length;
          const rubies = Array.from(document.querySelectorAll('ruby'));
          return rubies.find((candidate) => readings(candidate) > 1 && onScreen(candidate)) ||
            rubies.find((candidate) => readings(candidate) > 0 && onScreen(candidate)) ||
            null;
        };
        // The v3 policy leaves no reading text to select. Selecting the base
        // segment in front of the first annotation is the closest physical
        // analogue of a long press on that kanji group.
        const jerreaderTestSelectRubyBase = (ruby) => {
          const reading = Array.from(ruby.children).find((child) => child.matches('rt'));
          const children = Array.from(ruby.childNodes);
          const directReading = children.find(
            (child) => child === reading || child.contains?.(reading)
          );
          const readingIndex = children.indexOf(directReading);
          let segmentStart = 0;
          for (let index = readingIndex - 1; index >= 0; index -= 1) {
            const child = children[index];
            const element = child.nodeType === Node.ELEMENT_NODE ? child : null;
            if (element?.matches?.('rt,rp') || element?.querySelector?.('rt,rp')) {
              segmentStart = index + 1;
              break;
            }
          }
          const expectedBase = children
            .slice(segmentStart, readingIndex)
            .map((child) => {
              const clone = child.cloneNode(true);
              if (clone.querySelectorAll) {
                clone.querySelectorAll('rt,rp').forEach((node) => node.remove());
              }
              return clone.textContent || '';
            })
            .join('');
          const range = document.createRange();
          range.setStart(ruby, segmentStart);
          range.setEnd(ruby, readingIndex);
          const selection = getSelection();
          selection.removeAllRanges();
          selection.addRange(range);
          return { reading, range, selection, expectedBase };
        };
        const jerreaderTestRubyGeometry = (ruby) => {
          const rect = ruby?.getBoundingClientRect?.();
          return rect ? [rect.left, rect.top, rect.width, rect.height].map(Math.round).join(',') +
            ' viewport=' + window.innerWidth + 'x' + window.innerHeight +
            ' scroll=' + Math.round(window.scrollX) + ',' + Math.round(window.scrollY) : 'none';
        };
        """
        try await Task.sleep(for: .milliseconds(750))
        let fixtureRaw = try await webView.evaluateJavaScript(
            """
            (() => {
              \(rubyHelpers)
              const ruby = jerreaderTestPickRuby();
              if (!ruby) return null;
              const { reading, range, selection, expectedBase } = jerreaderTestSelectRubyBase(ruby);

              const style = getComputedStyle(reading);
              const rect = reading.getBoundingClientRect();
              const hit = document.elementFromPoint(
                rect.left + rect.width / 2,
                rect.top + rect.height / 2
              );
              return {
                expectedBase,
                geometry: jerreaderTestRubyGeometry(ruby),
                rawRange: range.toString(),
                selectionText: selection.toString(),
                readingDetached: reading.firstChild === null &&
                  (reading.dataset.jerreaderRt || '').length > 0,
                annotationStillRendered: rect.width > 1 && rect.height > 1,
                userSelect: style.userSelect || style.webkitUserSelect,
                pointerEvents: style.pointerEvents,
                hitIsAnnotation: Boolean(hit?.closest?.('rt,rp'))
              };
            })()
            """
        )
        let fixture = try XCTUnwrap(
            fixtureRaw as? [String: Any],
            "The first screen of the real ruby chapter shows no ruby"
        )
        let expectedBase = TranslationCacheStore.normalizedText(
            try XCTUnwrap(fixture["expectedBase"] as? String)
        )
        XCTAssertFalse(expectedBase.isEmpty)
        XCTAssertEqual(
            TranslationCacheStore.normalizedText(
                fixture["rawRange"] as? String ?? ""
            ),
            expectedBase
        )
        XCTAssertEqual(
            TranslationCacheStore.normalizedText(
                fixture["selectionText"] as? String ?? ""
            ),
            expectedBase
        )
        XCTAssertEqual(fixture["readingDetached"] as? Bool, true)
        XCTAssertEqual(fixture["annotationStillRendered"] as? Bool, true)
        XCTAssertEqual(fixture["userSelect"] as? String, "none")
        XCTAssertEqual(fixture["pointerEvents"] as? String, "none")
        XCTAssertEqual(fixture["hitIsAnnotation"] as? Bool, false)

        let horizontalRaw = try await webView.evaluateJavaScript(
            EPUBReaderViewController.nativeSelectionSnapshotScript
        )
        let horizontal = try XCTUnwrap(horizontalRaw as? [String: Any])
        XCTAssertEqual(
            TranslationCacheStore.normalizedText(
                horizontal["normalizedText"] as? String ?? ""
            ),
            expectedBase
        )
        XCTAssertEqual(horizontal["recoveredFromRuby"] as? Bool, false)
        XCTAssertGreaterThan(
            (horizontal["rectCount"] as? NSNumber)?.intValue ?? 0,
            0,
            "ruby=\(fixture["geometry"] as? String ?? "?")"
        )

        let bridge = EPUBSelectionBridge()
        if let controller {
            bridge.attach(to: controller.view)
            controller.view.layoutIfNeeded()
        }
        let horizontalSnapshot = try XCTUnwrap(
            EPUBSelectionSnapshot(javaScriptValue: try XCTUnwrap(horizontalRaw))
        )
        let horizontalFrame = bridge.display(
            snapshot: horizontalSnapshot,
            from: webView
        )
        let horizontalGeometry = """
        DOM=\(horizontalSnapshot.localRects)
        webView.frame=\(webView.frame) bounds=\(webView.bounds)
        webViewInController=\(webView.convert(webView.bounds, to: controller?.view))
        controller.bounds=\(String(describing: controller?.view.bounds))
        """
        XCTAssertNotNil(horizontalFrame, horizontalGeometry)
        XCTAssertFalse(bridge.displayedRects.isEmpty, horizontalGeometry)
        try await Task.sleep(for: .milliseconds(120))
        let horizontalImage = UIGraphicsImageRenderer(bounds: window.bounds).image { context in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        let horizontalAttachment = XCTAttachment(image: horizontalImage)
        horizontalAttachment.name = "real-epub-horizontal-kanji-selection"
        horizontalAttachment.lifetime = .keepAlways
        add(horizontalAttachment)

        // Vertical text lays the chapter out anew, so the ruby on screen may
        // be a different one: pick again rather than reuse the horizontal one.
        bridge.clear()
        controller?.applyPreferences(
            fontSize: 1, theme: .coolGray, fontChoice: .serif, lineHeight: 1.4,
            paragraphSpacing: 1, pageMargins: 1, textOrientation: .publication,
            readingMode: .paginated, customBackgroundHex: ""
        )
        // A change of reading direction can replace the navigator's web view.
        // Observe the reloaded chapter instead of forcing inline CSS on its old DOM.
        var visibleVertical: WKWebView?
        for _ in 0..<80 {
            try await Task.sleep(for: .milliseconds(125))
            for candidate in allWebViews(in: controller?.navigator.view) {
                guard let controller, !candidate.isLoading,
                      candidate.convert(candidate.bounds, to: controller.view).intersects(controller.view.bounds)
                else { continue }
                let ready = try? await candidate.evaluateJavaScript("""
                    (() => {
                      \(rubyHelpers)
                      return document.readyState === 'complete' &&
                        globalThis.__jerreaderReaderSelectionBridgeVersion === 3 &&
                        getComputedStyle(document.documentElement).writingMode === 'vertical-rl' &&
                        Boolean(jerreaderTestPickRuby());
                    })()
                    """) as? Bool
                if ready == true { visibleVertical = candidate; break }
            }
            if visibleVertical != nil { break }
        }
        let verticalWeb = try XCTUnwrap(visibleVertical, "No visible vertical ruby in the reloaded chapter")
        let verticalFixtureRaw = try await verticalWeb.evaluateJavaScript(
            """
            (() => {
              \(rubyHelpers)
              const ruby = jerreaderTestPickRuby();
              if (!ruby) return null;
              const { expectedBase } = jerreaderTestSelectRubyBase(ruby);
              return {
                writingMode: getComputedStyle(document.documentElement).writingMode,
                expectedBase,
                geometry: jerreaderTestRubyGeometry(ruby)
              };
            })()
            """
        )
        let verticalFixture = try XCTUnwrap(verticalFixtureRaw as? [String: Any])
        XCTAssertEqual(verticalFixture["writingMode"] as? String, "vertical-rl")
        let verticalExpectedBase = TranslationCacheStore.normalizedText(
            try XCTUnwrap(
                verticalFixture["expectedBase"] as? String,
                "The vertical layout shows no ruby on its first screen"
            )
        )
        XCTAssertFalse(verticalExpectedBase.isEmpty)
        try await Task.sleep(for: .milliseconds(80))
        let verticalRaw = try await verticalWeb.evaluateJavaScript(
            EPUBReaderViewController.nativeSelectionSnapshotScript
        )
        let vertical = try XCTUnwrap(verticalRaw as? [String: Any])
        XCTAssertEqual(
            TranslationCacheStore.normalizedText(
                vertical["normalizedText"] as? String ?? ""
            ),
            verticalExpectedBase
        )
        XCTAssertEqual(vertical["recoveredFromRuby"] as? Bool, false)
        XCTAssertGreaterThan(
            (vertical["rectCount"] as? NSNumber)?.intValue ?? 0,
            0,
            "ruby=\(verticalFixture["geometry"] as? String ?? "?")"
        )
        let verticalSnapshot = try XCTUnwrap(
            EPUBSelectionSnapshot(javaScriptValue: try XCTUnwrap(verticalRaw))
        )
        let verticalFrame = bridge.display(
            snapshot: verticalSnapshot,
            from: verticalWeb
        )
        let verticalGeometry = """
        DOM=\(verticalSnapshot.localRects)
        verticalWeb.frame=\(verticalWeb.frame) bounds=\(verticalWeb.bounds)
        webViewInController=\(verticalWeb.convert(verticalWeb.bounds, to: controller?.view))
        controller.bounds=\(String(describing: controller?.view.bounds))
        """
        XCTAssertNotNil(verticalFrame, verticalGeometry)
        try await Task.sleep(for: .milliseconds(120))
        let verticalImage = UIGraphicsImageRenderer(bounds: window.bounds).image { context in
            window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        let verticalAttachment = XCTAttachment(image: verticalImage)
        verticalAttachment.name = "real-epub-vertical-kanji-selection"
        verticalAttachment.lifetime = .keepAlways
        add(verticalAttachment)
    }

    func testNativeEPUBImportCanBeOpenedImmediatelyOnFirstAttempt() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let sourceURL = root.appendingPathComponent("immediate-open.epub")
        try await ReflowableEPUBBuilder.build(
            content: ReflowableDocumentContent(
                title: "Immediate Open",
                author: "Jerreader Tests",
                language: "ja-JP",
                paragraphs: ["導入直後の一回目から開きます。"]
            ),
            destinationURL: sourceURL
        )
        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: sourceURL, existingFingerprints: [])
        let book = BookRecord(
            title: imported.title,
            author: imported.author,
            language: imported.language,
            sourceFormat: imported.sourceFormat.rawValue,
            localFileName: imported.localFileName,
            coverFileName: imported.coverFileName,
            fileFingerprint: imported.fileFingerprint
        )

        let publication = try await EPUBPublicationService(rootDirectoryURL: root)
            .open(book: book)
        XCTAssertEqual(publication.metadata.title, "Immediate Open")
        XCTAssertFalse(publication.readingOrder.isEmpty)
        publication.close()
    }

    func testDOCXParserKeepsBaseKanjiAndDropsRubyAnnotation() throws {
        let documentXML = Data("""
        <?xml version="1.0" encoding="UTF-8"?>
        <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:body>
            <w:p>
              <w:r><w:t>私は</w:t></w:r>
              <w:ruby>
                <w:rt><w:r><w:t>とうきょう</w:t></w:r></w:rt>
                <w:rubyBase><w:r><w:t>東京</w:t></w:r></w:rubyBase>
              </w:ruby>
              <w:r><w:t>で学ぶ。</w:t></w:r>
            </w:p>
          </w:body>
        </w:document>
        """.utf8)
        let coreXML = Data("""
        <?xml version="1.0" encoding="UTF-8"?>
        <cp:coreProperties
          xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
          xmlns:dc="http://purl.org/dc/elements/1.1/">
          <dc:title>日本語の読書</dc:title>
          <dc:creator>読鼠</dc:creator>
          <dc:language>ja-JP</dc:language>
        </cp:coreProperties>
        """.utf8)

        let content = try DOCXDocumentParser.parse(
            documentXML: documentXML,
            corePropertiesXML: coreXML,
            fallbackTitle: "fallback"
        )

        XCTAssertEqual(content.title, "日本語の読書")
        XCTAssertEqual(content.author, "読鼠")
        XCTAssertEqual(content.language, "ja-JP")
        XCTAssertEqual(content.paragraphs, ["私は東京で学ぶ。"])
        XCTAssertFalse(content.plainText.contains("とうきょう"))
    }

    func testDOCXImportExtractsArchiveAndBuildsReadableEPUB() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let fixtureBase64 = "UEsDBAoAAAAAAMV98lwAAAAAAAAAAAAAAAAFABwAd29yZC9VVAkAAzEhW2o+IVtqdXgLAAEE9QEAAAQUAAAAUEsDBBQAAAAIAMV98lzOcQTD2gAAACEBAAARABwAd29yZC9kb2N1bWVudC54bWxVVAkAAzEhW2oxIVtqdXgLAAEE9QEAAAQUAAAAs7GvyM1RKEstKs7Mz7NVMtQzUFJIzUvOT8nMS7dVCg1x07VQsrfjsim3SslPLs1NzStRAGrIK7Yqt1XKKCkpsNLXL07OSM1NLNbLL0jNA8ql5RflJpYAuUXp+uX5RSkFRfnJqcXFQPNyc/SNDAzM9HMTM/OU7LgUFICmJuWnVIKYYE6BHZAoAhEldi7+zhFAl6ToluTrAimFgsSixPSixIIMPRt9kDyILAKTBVj1P5u+9NmcNS9WzXvcuO7Zuq0vJux93Lj8cePMxw1NWA0AMSCOAbFgnrXjAgBQSwMECgAAAAAAxX3yXAAAAAAAAAAAAAAAAAkAHABkb2NQcm9wcy9VVAkAAzEhW2o+IVtqdXgLAAEE9QEAAAQUAAAAUEsDBBQAAAAIAMV98lwRFuMB1wAAAEkBAAARABwAZG9jUHJvcHMvY29yZS54bWxVVAkAAzEhW2oxIVtqdXgLAAEE9QEAAAQUAAAAZZDBTsMwDIbvfYoo99YtB4SqNjswTWIXdhgSVysxWUebRI6HeHxCNXrhFuf//Mn2sPteZvVFnKcYRt01rVYUbHRT8KN+Ox/qJ70z1WBTbyPTiWMilolypVTpDLm3adQXkdQDZHuhBXNTmFDCj8gLSinZQ0L7iZ7goW0fYSFBh4Lwq6zT5tSb1NlNmm48rwpngWZaKEiGrulAm4IPzvYyyUxm//r8rl6CkGeUsswAW3TnLBNKZHMkLi9HrM6UJa/gX3ZHZwz+VuY1V6yPp5XYvqoB/l3DVD9QSwECHgMKAAAAAADFffJcAAAAAAAAAAAAAAAABQAYAAAAAAAAABAA7UEAAAAAd29yZC9VVAUAAzEhW2p1eAsAAQT1AQAABBQAAABQSwECHgMUAAAACADFffJcznEEw9oAAAAhAQAAEQAYAAAAAAABAAAApIE/AAAAd29yZC9kb2N1bWVudC54bWxVVAUAAzEhW2p1eAsAAQT1AQAABBQAAABQSwECHgMKAAAAAADFffJcAAAAAAAAAAAAAAAACQAYAAAAAAAAABAA7UFkAQAAZG9jUHJvcHMvVVQFAAMxIVtqdXgLAAEE9QEAAAQUAAAAUEsBAh4DFAAAAAgAxX3yXBEW4wHXAAAASQEAABEAGAAAAAAAAQAAAKSBpwEAAGRvY1Byb3BzL2NvcmUueG1sVVQFAAMxIVtqdXgLAAEE9QEAAAQUAAAAUEsFBgAAAAAEAAQASAEAAMkCAAAAAA=="
        let fixture = try XCTUnwrap(Data(base64Encoded: fixtureBase64))
        let sourceURL = root.appendingPathComponent("integration.docx")
        try fixture.write(to: sourceURL)

        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: sourceURL, existingFingerprints: [])
        let localURL = try LibraryPaths.bookURL(
            fileName: imported.localFileName,
            rootDirectoryURL: root
        )

        XCTAssertEqual(imported.sourceFormat, .docx)
        XCTAssertEqual(imported.title, "DOCX Integration")
        XCTAssertEqual(imported.author, "Jerreader Tests")
        XCTAssertEqual(imported.language, "ja-JP")
        XCTAssertEqual(localURL.pathExtension, "epub")
        XCTAssertTrue(FileManager.default.fileExists(atPath: localURL.path))
    }

    func testPDFImportCopiesDocumentAndCreatesCover() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let sourceURL = root.appendingPathComponent("Reader PDF.pdf")
        let renderer = UIGraphicsPDFRenderer(
            bounds: CGRect(x: 0, y: 0, width: 320, height: 480)
        )
        let data = renderer.pdfData { context in
            context.beginPage()
            let attributes: [NSAttributedString.Key: Any] = [
                .font: UIFont.systemFont(ofSize: 22),
                .foregroundColor: UIColor.black,
            ]
            NSString(string: "Jerreader selectable PDF text")
                .draw(at: CGPoint(x: 28, y: 48), withAttributes: attributes)
        }
        try data.write(to: sourceURL)

        let service = EPUBImportService(rootDirectoryURL: root)
        let imported = try await service.importBook(
            from: sourceURL,
            existingFingerprints: []
        )
        let localURL = try LibraryPaths.bookURL(
            fileName: imported.localFileName,
            rootDirectoryURL: root
        )

        XCTAssertEqual(imported.sourceFormat, .pdf)
        XCTAssertEqual(localURL.pathExtension, "pdf")
        XCTAssertTrue(FileManager.default.fileExists(atPath: localURL.path))
        XCTAssertNotNil(imported.coverFileName)
        if let coverFileName = imported.coverFileName {
            let coverURL = try LibraryPaths.coverURL(
                fileName: coverFileName,
                rootDirectoryURL: root
            )
            XCTAssertTrue(FileManager.default.fileExists(atPath: coverURL.path))
        }
    }

    func testImportedPDFStartsTheReadiumPDFNavigator() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let sourceURL = root.appendingPathComponent("navigator.pdf")
        let renderer = UIGraphicsPDFRenderer(
            bounds: CGRect(x: 0, y: 0, width: 320, height: 480)
        )
        try renderer.pdfData { context in
            context.beginPage()
            NSString(string: "Selectable PDF page")
                .draw(at: CGPoint(x: 24, y: 44), withAttributes: [
                    .font: UIFont.systemFont(ofSize: 20),
                ])
        }.write(to: sourceURL)

        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: sourceURL, existingFingerprints: [])
        let record = BookRecord(
            title: imported.title,
            author: imported.author,
            language: imported.language,
            sourceFormat: imported.sourceFormat.rawValue,
            localFileName: imported.localFileName,
            coverFileName: imported.coverFileName,
            fileFingerprint: imported.fileFingerprint
        )
        let publication = try await EPUBPublicationService(
            rootDirectoryURL: root
        ).open(book: record)
        var controller: PDFReaderViewController? = try PDFReaderViewController(
            publication: publication,
            initialLocation: nil,
            theme: .coolGray,
            bookLanguage: nil
        )

        controller?.loadViewIfNeeded()
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 390, height: 844))
        window.rootViewController = controller
        window.makeKeyAndVisible()

        var pdfView: PDFView?
        for _ in 0 ..< 80 {
            pdfView = controller?.view.flatMap(firstPDFView)
            if pdfView?.document?.pageCount == 1 {
                break
            }
            try await Task.sleep(for: .milliseconds(25))
        }

        XCTAssertEqual(controller?.isPaginated, true)
        XCTAssertEqual(controller?.supportsQuickSentenceTranslation, true)
        XCTAssertTrue(controller?.navigator.parent === controller)

        let resolvedPDFView = try XCTUnwrap(pdfView)
        let page = try XCTUnwrap(resolvedPDFView.document?.page(at: 0))
        let pageText = try XCTUnwrap(page.string as NSString?)
        let range = pageText.range(of: "Selectable PDF page")
        let nativeSelection = try XCTUnwrap(page.selection(for: range))
        resolvedPDFView.setCurrentSelection(nativeSelection, animate: false)

        var payload: ReaderSelectionPayload?
        controller?.onSelectedText = { payload = $0 }
        XCTAssertEqual(
            controller?.canPerformAction(
                #selector(PDFReaderViewController.translateCurrentSelection(_:)),
                withSender: nil
            ),
            true
        )
        controller?.translateCurrentSelection(nil)
        XCTAssertEqual(payload?.text, "Selectable PDF page")
        XCTAssertEqual(payload?.trigger, .preciseSelection)
        XCTAssertNotNil(payload?.annotationAnchorJSON)

        window.rootViewController = nil
        window.isHidden = true
        controller = nil
        publication.close()
    }

    /// 2.0.1. Highlights saved in a PDF are handed to the reader as the book
    /// opens, which is before Readium has put the document into its PDF view.
    /// Nothing could be drawn at that moment and nothing drew them later, so a
    /// reopened PDF showed none of its highlights until one of them changed.
    func testPDFHighlightsGivenBeforeTheDocumentLoadsAreDrawnOnceItDoes() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let sourceURL = root.appendingPathComponent("highlighted.pdf")
        try UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 320, height: 480))
            .pdfData { context in
                context.beginPage()
                NSString(string: "Highlighted PDF page")
                    .draw(at: CGPoint(x: 24, y: 44), withAttributes: [
                        .font: UIFont.systemFont(ofSize: 20),
                    ])
            }
            .write(to: sourceURL)

        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: sourceURL, existingFingerprints: [])
        let book = BookRecord(
            title: imported.title,
            author: imported.author,
            language: imported.language,
            sourceFormat: imported.sourceFormat.rawValue,
            localFileName: imported.localFileName,
            coverFileName: imported.coverFileName,
            fileFingerprint: imported.fileFingerprint
        )
        let publication = try await EPUBPublicationService(rootDirectoryURL: root).open(book: book)
        var controller: PDFReaderViewController? = try PDFReaderViewController(
            publication: publication,
            initialLocation: nil,
            theme: .light,
            bookLanguage: nil
        )

        let highlight = ReadingAnnotationRecord(
            annotationKey: "highlight-before-document",
            bookID: book.id,
            bookTitle: book.title,
            locatorJSON: #"{"href":"highlighted.pdf"}"#,
            anchorJSON: ReaderPDFAnnotationAnchor(
                pageIndex: 0,
                coordinateSpace: .pdfPage,
                rectangles: [CGRect(x: 0.07, y: 0.86, width: 0.6, height: 0.06)]
            ).jsonString,
            selectedText: "Highlighted PDF page",
            chapterTitle: "",
            progress: 0
        )
        // As the reader does: the saved highlights arrive first, the view and
        // its document after.
        controller?.applyAnnotations([ReaderAnnotationPresentation(highlight)])

        controller?.loadViewIfNeeded()
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 390, height: 844))
        window.rootViewController = controller
        window.makeKeyAndVisible()

        var drawn: [PDFAnnotation] = []
        for _ in 0 ..< 120 {
            let page = controller?.view.flatMap(firstPDFView)?.document?.page(at: 0)
            drawn = page?.annotations.filter { $0.userName == "Jerreader:\(highlight.id.uuidString)" } ?? []
            if !drawn.isEmpty { break }
            try await Task.sleep(for: .milliseconds(25))
        }

        XCTAssertEqual(drawn.count, 1, "the saved highlight must be on its page once the PDF is shown")

        // A second pass over the same document must not stack a copy on top.
        controller?.applyAnnotations([ReaderAnnotationPresentation(highlight)])
        let page = controller?.view.flatMap(firstPDFView)?.document?.page(at: 0)
        XCTAssertEqual(
            page?.annotations.filter { $0.userName?.hasPrefix("Jerreader:") == true }.count,
            1
        )

        window.rootViewController = nil
        window.isHidden = true
        controller = nil
        publication.close()
    }

    /// Another app's highlight and link over a sentence used to swallow the
    /// tap, so the sentence could not be translated; the reader's own
    /// highlight has to open wherever it sits, page-turn edges included.
    func testPDFTapTranslatesUnderAnotherAppsAnnotationAndOpensOwnHighlight() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let pageBounds = CGRect(x: 0, y: 0, width: 320, height: 480)
        let rendered = UIGraphicsPDFRenderer(bounds: pageBounds).pdfData { context in
            context.beginPage()
            let attributes: [NSAttributedString.Key: Any] = [
                .font: UIFont.systemFont(ofSize: 20),
            ]
            NSString(string: "Foreign notes cover this line.")
                .draw(at: CGPoint(x: 24, y: 44), withAttributes: attributes)
            NSString(string: "My highlight sits here.")
                .draw(at: CGPoint(x: 24, y: 200), withAttributes: attributes)
        }
        // What another reader leaves behind: a highlight and a link area over
        // the whole first line.
        let annotatedDocument = try XCTUnwrap(PDFKit.PDFDocument(data: rendered))
        let annotatedPage = try XCTUnwrap(annotatedDocument.page(at: 0))
        let foreignBounds = CGRect(x: 16, y: 404, width: 300, height: 36)
        let foreignHighlight = PDFAnnotation(
            bounds: foreignBounds,
            forType: .highlight,
            withProperties: nil
        )
        foreignHighlight.color = .yellow
        foreignHighlight.userName = "Another Reader"
        annotatedPage.addAnnotation(foreignHighlight)
        let foreignLink = PDFAnnotation(bounds: foreignBounds, forType: .link, withProperties: nil)
        foreignLink.url = URL(string: "https://example.com/note")
        annotatedPage.addAnnotation(foreignLink)
        let sourceURL = root.appendingPathComponent("annotated.pdf")
        try XCTUnwrap(annotatedDocument.dataRepresentation()).write(to: sourceURL)

        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: sourceURL, existingFingerprints: [])
        let book = BookRecord(
            title: imported.title,
            author: imported.author,
            language: imported.language,
            sourceFormat: imported.sourceFormat.rawValue,
            localFileName: imported.localFileName,
            coverFileName: imported.coverFileName,
            fileFingerprint: imported.fileFingerprint
        )
        let publication = try await EPUBPublicationService(rootDirectoryURL: root).open(book: book)
        var controller: PDFReaderViewController? = try PDFReaderViewController(
            publication: publication,
            initialLocation: nil,
            theme: .light,
            bookLanguage: nil
        )
        let ownHighlight = ReadingAnnotationRecord(
            annotationKey: "own-highlight-second-line",
            bookID: book.id,
            bookTitle: book.title,
            locatorJSON: #"{"href":"annotated.pdf"}"#,
            anchorJSON: ReaderPDFAnnotationAnchor(
                pageIndex: 0,
                coordinateSpace: .pdfPage,
                rectangles: [CGRect(x: 0.06, y: 0.52, width: 0.7, height: 0.075)]
            ).jsonString,
            selectedText: "My highlight sits here.",
            chapterTitle: "",
            progress: 0
        )
        controller?.applyAnnotations([ReaderAnnotationPresentation(ownHighlight)])

        var payloads: [ReaderSelectionPayload] = []
        var activated: [UUID] = []
        var contentTaps = 0
        controller?.onSelectedText = { payloads.append($0) }
        controller?.onAnnotationActivated = { activated.append($0) }
        controller?.onContentTap = { contentTaps += 1 }

        controller?.loadViewIfNeeded()
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 390, height: 844))
        window.rootViewController = controller
        window.makeKeyAndVisible()
        // Readium picks one or two pages from its size once it lays out.
        window.layoutIfNeeded()

        var drawnPage: PDFPage?
        for _ in 0 ..< 160 {
            let page = controller?.view.flatMap(firstPDFView)?.document?.page(at: 0)
            if page?.annotations.contains(where: {
                $0.userName == "Jerreader:\(ownHighlight.id.uuidString)"
            }) == true {
                drawnPage = page
                break
            }
            try await Task.sleep(for: .milliseconds(25))
        }
        let page = try XCTUnwrap(drawnPage, "the PDF and the saved highlight must be showing")
        let pdfView = try XCTUnwrap(controller?.view.flatMap(firstPDFView))
        XCTAssertEqual(
            page.annotations.filter { $0.userName == "Another Reader" }.count,
            1,
            "the other app's highlight stays in the file"
        )
        window.layoutIfNeeded()
        let reader = try XCTUnwrap(controller)
        func tap(atPagePoint pagePoint: CGPoint) -> CGPoint {
            let inPDFView = pdfView.convert(pagePoint, from: page)
            let point = pdfView.convert(inPDFView, to: reader.navigator.view)
            reader.navigator(reader.navigator, didTapAt: point)
            return point
        }

        // Tap translation on: the sentence under the other app's annotation
        // is translated, not swallowed.
        reader.setQuickSentenceTranslationEnabled(true)
        _ = tap(atPagePoint: CGPoint(x: 150, y: 424))
        XCTAssertEqual(payloads.count, 1, "the tap under the foreign annotation must translate")
        XCTAssertTrue(
            payloads.first?.text.contains("Foreign notes cover this line") == true,
            payloads.first?.text ?? "nothing"
        )
        XCTAssertEqual(payloads.first?.trigger, .quickSentence)
        XCTAssertTrue(activated.isEmpty, "another app's highlight is not the reader's to open")

        // The reader's own highlight opens instead of being translated.
        _ = tap(atPagePoint: CGPoint(x: 120, y: 268))
        XCTAssertEqual(activated, [ownHighlight.id])
        XCTAssertEqual(payloads.count, 1)

        // Tap translation off, a tap on the highlight inside the left
        // page-turn band still opens it rather than turning the page.
        reader.setQuickSentenceTranslationEnabled(false)
        let edgePoint = tap(atPagePoint: CGPoint(x: 34, y: 268))
        let edge = max(72, reader.view.bounds.width * 0.22)
        XCTAssertLessThanOrEqual(edgePoint.x, edge, "the tap must be inside the page-turn band")
        XCTAssertEqual(activated, [ownHighlight.id, ownHighlight.id])
        XCTAssertEqual(contentTaps, 0)

        // With tap translation off, a tap on text under the foreign annotation
        // triggers quick word lookup (aligned with EPUB), and a blank tap
        // toggles reader controls.
        _ = tap(atPagePoint: CGPoint(x: 150, y: 424))
        XCTAssertEqual(payloads.count, 2)
        XCTAssertEqual(payloads.last?.trigger, .quickWord)
        XCTAssertEqual(activated.count, 2)
        XCTAssertEqual(contentTaps, 0)

        _ = tap(atPagePoint: CGPoint(x: 150, y: 80))
        XCTAssertEqual(contentTaps, 1)
        XCTAssertEqual(payloads.count, 2)
        XCTAssertEqual(activated.count, 2)

        // Exercise PDFKit's real page transform and panned viewport. Never reuse
        // the screen coordinates measured before zooming or moving this page.
        let scale = pdfView.scaleFactor
        pdfView.autoScales = false
        pdfView.scaleFactor = min(pdfView.maxScaleFactor, scale * 1.45)
        window.layoutIfNeeded()
        try await Task.sleep(for: .milliseconds(250))
        XCTAssertGreaterThan(pdfView.scaleFactor, scale)
        // PDFKit can nest the document scroll view inside a page controller.
        // The outer paging scroll view moves between pages, not within this page.
        func pageScroller(in view: UIView) -> UIScrollView? {
            for subview in view.subviews {
                if let child = pageScroller(in: subview) { return child }
                if let scroll = subview as? UIScrollView, scroll.contentSize.width > scroll.bounds.width + 12,
                   !scroll.bounds.isEmpty, scroll.window != nil { return scroll }
            }
            return nil
        }
        let scroller = try XCTUnwrap(pageScroller(in: pdfView))
        let anchor = CGPoint(x: 120, y: 268)
        let oldPoint = pdfView.convert(anchor, from: page)
        let x = scroller.contentOffset.x
        let extent = scroller.contentSize.width - scroller.bounds.width
        scroller.setContentOffset(CGPoint(x: min(extent, max(0, x + (x < extent / 2 ? 22 : -22))),
                                          y: scroller.contentOffset.y), animated: false)
        try await Task.sleep(for: .milliseconds(250))
        let moved = pdfView.convert(anchor, from: page)
        XCTAssertTrue(pdfView.bounds.contains(moved), "The transformed mark must be visible")
        XCTAssertGreaterThan(abs(moved.x - oldPoint.x), 2)
        XCTAssertGreaterThan(abs(x - scroller.contentOffset.x), 2)
        print("PDF-QA scale=\(scale)->\(pdfView.scaleFactor) x=\(x)->\(scroller.contentOffset.x)")
        try await checkMarkedWindows(reader, book, ownHighlight, root: root, label: "pdf") {
            _ = tap(atPagePoint: CGPoint(x: 120, y: 268))
        } plain: {
            _ = tap(atPagePoint: CGPoint(x: 150, y: 424))
        }
        window.rootViewController = nil
        window.isHidden = true
        controller = nil
        publication.close()
    }

    /// With two pages side by side PDFKit's `currentPage` is only one of
    /// them. OCR on the other page used to finish and then return early,
    /// leaving 正在识别本页文字… up and the sentence untranslated.
    func testPDFOCRTapOnTheOtherOfTwoSideBySidePagesTranslatesIt() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let pageSize = CGSize(width: 320, height: 480)
        let texts = ["Left page words.", "Right page sentence."]
        func scan(_ text: String) -> UIImage {
            let size = CGSize(width: 960, height: 1440)
            return UIGraphicsImageRenderer(size: size).image { context in
                UIColor.white.setFill()
                context.fill(CGRect(origin: .zero, size: size))
                NSString(string: text).draw(
                    in: CGRect(x: 60, y: 560, width: 860, height: 400),
                    withAttributes: [
                        .font: UIFont.systemFont(ofSize: 92, weight: .medium),
                        .foregroundColor: UIColor.black,
                    ]
                )
            }
        }
        // Pages that are only pictures, as a scan is, so tapping goes to OCR.
        let sourceURL = root.appendingPathComponent("scanned.pdf")
        try UIGraphicsPDFRenderer(bounds: CGRect(origin: .zero, size: pageSize))
            .pdfData { context in
                for text in texts {
                    context.beginPage()
                    scan(text).draw(in: CGRect(origin: .zero, size: pageSize))
                }
            }
            .write(to: sourceURL)

        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: sourceURL, existingFingerprints: [])
        let book = BookRecord(
            title: imported.title,
            author: imported.author,
            language: "en",
            sourceFormat: imported.sourceFormat.rawValue,
            localFileName: imported.localFileName,
            coverFileName: imported.coverFileName,
            fileFingerprint: imported.fileFingerprint
        )
        let publication = try await EPUBPublicationService(rootDirectoryURL: root).open(book: book)
        var controller: PDFReaderViewController? = try PDFReaderViewController(
            publication: publication,
            initialLocation: nil,
            theme: .light,
            bookLanguage: "en"
        )
        var payloads: [ReaderSelectionPayload] = []
        var activities: [String?] = []
        var errors: [String] = []
        controller?.onSelectedText = { payloads.append($0) }
        controller?.onReaderActivityChange = { activities.append($0) }
        controller?.onReaderError = { errors.append($0) }

        controller?.loadViewIfNeeded()
        // A phone on its side.
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 844, height: 390))
        window.rootViewController = controller
        window.makeKeyAndVisible()
        // Readium picks one or two pages from its size once it lays out.
        window.layoutIfNeeded()

        var shownView: PDFView?
        for _ in 0 ..< 200 {
            if let pdfView = controller?.view.flatMap(firstPDFView),
               pdfView.document?.pageCount == 2,
               pdfView.displayMode == .twoUp,
               pdfView.visiblePages.count == 2
            {
                shownView = pdfView
                break
            }
            try await Task.sleep(for: .milliseconds(25))
        }
        let pdfView = try XCTUnwrap(shownView, "both pages must be side by side")
        window.layoutIfNeeded()
        let target = try XCTUnwrap(
            pdfView.visiblePages.first { $0 !== pdfView.currentPage },
            "one of the two pages is not PDFKit's current page"
        )
        let targetIndex = try XCTUnwrap(pdfView.document?.index(for: target))
        let reader = try XCTUnwrap(controller)
        reader.setQuickSentenceTranslationEnabled(true)

        // The first line of the scan sits about 205pt down a 480pt page.
        let pagePoint = CGPoint(x: 90, y: pageSize.height - 205)
        let point = pdfView.convert(pdfView.convert(pagePoint, from: target), to: reader.navigator.view)
        reader.navigator(reader.navigator, didTapAt: point)

        for _ in 0 ..< 600 where payloads.isEmpty && errors.isEmpty {
            try await Task.sleep(for: .milliseconds(50))
        }

        XCTAssertEqual(errors, [])
        XCTAssertEqual(payloads.count, 1, "the OCR sentence on page \(targetIndex + 1) must be delivered")
        let recognized = payloads.first?.text.lowercased() ?? ""
        XCTAssertTrue(
            recognized.contains(texts[targetIndex].lowercased().split(separator: " ")[0]),
            recognized
        )
        // Starting a recognition first cancels any earlier one, which
        // clears the line, so the busy text is the second report.
        XCTAssertTrue(activities.contains("正在识别本页文字…"), "\(activities)")
        XCTAssertEqual(activities.last ?? "still busy", nil, "the busy line must go away")

        window.rootViewController = nil
        window.isHidden = true
        controller = nil
        publication.close()
    }

    func testVisionOCRRecognizesRenderedEnglishSentence() async throws {
        let renderer = UIGraphicsImageRenderer(
            size: CGSize(width: 900, height: 360)
        )
        let image = renderer.image { context in
            UIColor.white.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 900, height: 360))
            NSString(string: "OCR sentence for Jerreader.").draw(
                at: CGPoint(x: 54, y: 130),
                withAttributes: [
                    .font: UIFont.systemFont(ofSize: 58, weight: .medium),
                    .foregroundColor: UIColor.black,
                ]
            )
        }
        let cgImage = try XCTUnwrap(image.cgImage)

        let observations = try await PDFPageTextRecognizer.recognize(
            cgImage: cgImage,
            languages: ["en-US"]
        )
        let recognized = observations.map(\.text).joined(separator: " ").lowercased()

        XCTAssertTrue(recognized.contains("ocr sentence"), recognized)
        XCTAssertTrue(observations.allSatisfy { !$0.boundingBox.isEmpty })
    }

    func testImporterRejectsNonEPUBFile() async throws {
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString)
            .appendingPathExtension("txt")
        try Data("not an epub".utf8).write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }

        do {
            _ = try await EPUBImportService().importEPUB(
                from: url,
                existingFingerprints: []
            )
            XCTFail("Expected an unsupported format error")
        } catch {
            XCTAssertEqual(error as? BookImportError, .unsupportedFormat)
        }
    }

    func testImporterDetectsDuplicateBeforeParsing() async throws {
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString)
            .appendingPathExtension("epub")
        let data = Data("duplicate fixture".utf8)
        try data.write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }

        let fingerprint = SHA256.hash(data: data)
            .map { String(format: "%02x", $0) }
            .joined()

        do {
            _ = try await EPUBImportService().importEPUB(
                from: url,
                existingFingerprints: [fingerprint]
            )
            XCTFail("Expected a duplicate book error")
        } catch {
            XCTAssertEqual(
                error as? DuplicateBookImportError,
                DuplicateBookImportError(fingerprint: fingerprint)
            )
        }
    }

    func testImportReadsSourceWithoutChangingItsModificationDate() async throws {
        let sourceRoot = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        let libraryRoot = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: sourceRoot, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: libraryRoot, withIntermediateDirectories: true)
        defer {
            try? FileManager.default.removeItem(at: sourceRoot)
            try? FileManager.default.removeItem(at: libraryRoot)
        }

        let sourceURL = sourceRoot.appendingPathComponent("read-only-source.txt")
        try Data("只读导入测试。".utf8).write(to: sourceURL)
        let originalDate = Date(timeIntervalSince1970: 946_684_800)
        try FileManager.default.setAttributes(
            [.modificationDate: originalDate],
            ofItemAtPath: sourceURL.path
        )

        _ = try await EPUBImportService(rootDirectoryURL: libraryRoot)
            .importBook(from: sourceURL, existingFingerprints: [])

        let attributes = try FileManager.default.attributesOfItem(atPath: sourceURL.path)
        let dateAfterImport = try XCTUnwrap(attributes[.modificationDate] as? Date)
        XCTAssertEqual(dateAfterImport.timeIntervalSince1970, originalDate.timeIntervalSince1970)
    }

    func testReadOnlyBookAccessPreservesNanosecondsAndSkipsUnchangedMetadata() throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let data = Data("Immutable publication input".utf8)
        try data.write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }
        let expected = timespec(tv_sec: 1_700_000_000, tv_nsec: 123_456_789)
        let times = [timespec(tv_sec: 0, tv_nsec: Int(UTIME_OMIT)), expected]
        let result = url.withUnsafeFileSystemRepresentation { path in
            guard let path else { return Int32(-1) }
            return times.withUnsafeBufferPointer { Darwin.utimensat(AT_FDCWD, path, $0.baseAddress, 0) }
        }
        XCTAssertEqual(result, 0)
        func metadata() throws -> stat {
            var value = stat()
            let status = url.withUnsafeFileSystemRepresentation { path in
                guard let path else { return Int32(-1) }
                return Darwin.lstat(path, &value)
            }
            guard status == 0 else { throw POSIXError(.EIO) }
            return value
        }
        let access = try LibraryPublicationReadOnlyAccess.prepare(url: url)
        let prepared = try metadata()
        access.restoreModificationDate()
        let unchanged = try metadata()
        XCTAssertEqual(unchanged.st_mtimespec.tv_sec, expected.tv_sec)
        XCTAssertEqual(unchanged.st_mtimespec.tv_nsec, expected.tv_nsec)
        XCTAssertEqual(unchanged.st_ctimespec.tv_sec, prepared.st_ctimespec.tv_sec)
        XCTAssertEqual(unchanged.st_ctimespec.tv_nsec, prepared.st_ctimespec.tv_nsec)

        try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSince1970: 1_800_000_000)], ofItemAtPath: url.path)
        access.restoreModificationDate()
        let restored = try metadata()
        XCTAssertEqual(restored.st_mtimespec.tv_sec, expected.tv_sec)
        XCTAssertEqual(restored.st_mtimespec.tv_nsec, expected.tv_nsec)
        XCTAssertEqual(try Data(contentsOf: url), data)
    }

    func testOpeningStoredBookIsReadOnlyAndPreservesModificationDate() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(
            at: root,
            withIntermediateDirectories: true
        )
        defer { try? FileManager.default.removeItem(at: root) }

        let sourceURL = root.appendingPathComponent("open-read-only.txt")
        try Data("打开不能修改书籍。\n\n第二个段落。".utf8).write(to: sourceURL)
        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: sourceURL, existingFingerprints: [])
        let localURL = try LibraryPaths.bookURL(
            fileName: imported.localFileName,
            rootDirectoryURL: root
        )
        let originalData = try Data(contentsOf: localURL)
        let originalDate = Date(timeIntervalSince1970: 978_307_200)
        try FileManager.default.setAttributes(
            [
                .modificationDate: originalDate,
                .posixPermissions: 0o644,
            ],
            ofItemAtPath: localURL.path
        )
        let spinePages = await SpineCache.pages(localURL)
        XCTAssertGreaterThan(spinePages ?? 0, 0)
        let book = BookRecord(
            title: imported.title,
            author: imported.author,
            language: imported.language,
            sourceFormat: imported.sourceFormat.rawValue,
            localFileName: imported.localFileName,
            fileFingerprint: imported.fileFingerprint
        )

        let publicationService = EPUBPublicationService(rootDirectoryURL: root)
        let publication = try await publicationService.open(book: book)

        // Simulate a framework touching metadata after open() has returned.
        // The reader retains the service for the entire Navigator session and
        // reasserts the captured date during persistence and final close.
        try FileManager.default.setAttributes(
            [.modificationDate: Date(timeIntervalSince1970: 1_700_000_000)],
            ofItemAtPath: localURL.path
        )
        publicationService.reassertBookFileMetadata()
        publication.close()
        publicationService.finishBookFileAccess()

        let attributes = try FileManager.default.attributesOfItem(
            atPath: localURL.path
        )
        let dateAfterOpen = try XCTUnwrap(
            attributes[.modificationDate] as? Date
        )
        let permissions = try XCTUnwrap(
            attributes[.posixPermissions] as? NSNumber
        ).intValue
        XCTAssertEqual(
            dateAfterOpen.timeIntervalSince1970,
            originalDate.timeIntervalSince1970
        )
        XCTAssertEqual(permissions & 0o222, 0)
        XCTAssertEqual(try Data(contentsOf: localURL), originalData)
    }

    func testAppDoesNotRequestOpeningProviderDocumentsInPlace() {
        XCTAssertEqual(
            Bundle.main.object(forInfoDictionaryKey: "LSSupportsOpeningDocumentsInPlace") as? Bool,
            false
        )
    }

    func testIncomingDuplicateMatchesExistingShelfRecord() async throws {
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString)
            .appendingPathExtension("epub")
        try Data("existing shelf copy".utf8).write(to: url)
        defer { try? FileManager.default.removeItem(at: url) }

        let fingerprint = try await EPUBImportService()
            .fingerprintForIncomingDocument(at: url)
        let existingBook = BookRecord(
            title: "已导入的书",
            author: "作者",
            localFileName: "existing.epub",
            fileFingerprint: fingerprint
        )
        let unrelatedBook = BookRecord(
            title: "另一本书",
            author: "作者",
            localFileName: "unrelated.epub",
            fileFingerprint: "another-fingerprint"
        )

        let match = LibraryBookMatcher.matching(
            fingerprint: fingerprint,
            in: [unrelatedBook, existingBook]
        )

        XCTAssertTrue(match === existingBook)
        XCTAssertNil(
            LibraryBookMatcher.matching(
                fingerprint: "missing-fingerprint",
                in: [unrelatedBook, existingBook]
            )
        )
    }

    func testRemoveFilesDeletesBookAndCoverAndIsIdempotent() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let directories = try LibraryPaths.prepareDirectories(rootDirectoryURL: root)
        let bookFileName = "book.epub"
        let coverFileName = "cover.jpg"
        let bookURL = directories.books.appendingPathComponent(bookFileName)
        let coverURL = directories.covers.appendingPathComponent(coverFileName)
        try Data("epub fixture".utf8).write(to: bookURL)
        try Data("cover fixture".utf8).write(to: coverURL)

        let service = EPUBImportService(rootDirectoryURL: root)
        try await service.removeFiles(
            localFileName: bookFileName,
            coverFileName: coverFileName
        )

        XCTAssertFalse(FileManager.default.fileExists(atPath: bookURL.path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: coverURL.path))

        try await service.removeFiles(
            localFileName: bookFileName,
            coverFileName: coverFileName
        )
    }

    func testComicCbzNaturalOrderAndImmutableImportAndOpen() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let cbzURL = root.appendingPathComponent("natural-comic.cbz")
        let archive = try await Archive(url: cbzURL, accessMode: .create)
        func solidPNG(_ color: UIColor) -> Data {
            let renderer = UIGraphicsImageRenderer(size: CGSize(width: 16, height: 16))
            return renderer.pngData { ctx in
                color.setFill()
                ctx.fill(CGRect(x: 0, y: 0, width: 16, height: 16))
            }
        }
        let entries: [(String, Data)] = [
            ("ch1/page_10.png", solidPNG(.blue)),
            ("ch1/page_2.png", solidPNG(.green)),
            ("ch1/page_1.png", solidPNG(.red)),
            ("sub/ComicInfo.xml", Data("""
            <?xml version="1.0" encoding="utf-8"?>
            <ComicInfo><Title>Natural Order Manga</Title><Manga>No</Manga></ComicInfo>
            """.utf8)),
        ]
        for (path, data) in entries {
            try await archive.addEntry(
                with: path,
                type: .file,
                uncompressedSize: Int64(data.count),
                compressionMethod: .deflate
            ) { pos, size in
                let s = min(max(Int(pos), 0), data.count)
                let e = min(s + size, data.count)
                return data.subdata(in: s ..< e)
            }
        }

        let fixedDate = Date(timeIntervalSince1970: 1_700_600_500)
        try FileManager.default.setAttributes([.modificationDate: fixedDate], ofItemAtPath: cbzURL.path)
        let sourceBytesBefore = try Data(contentsOf: cbzURL)
        let sourceModBefore = try FileManager.default.attributesOfItem(atPath: cbzURL.path)[.modificationDate] as? Date

        let importer = EPUBImportService(rootDirectoryURL: root)
        let imported = try await importer.importBook(from: cbzURL, existingFingerprints: [])
        XCTAssertEqual(imported.sourceFormat, .comic)
        XCTAssertEqual(imported.title, "Natural Order Manga")
        XCTAssertEqual(imported.comicDirection, .leftToRight)

        let storedURL = try LibraryPaths.bookURL(fileName: imported.localFileName, rootDirectoryURL: root)
        let storedBytesBefore = try Data(contentsOf: storedURL)
        let storedModBefore = try FileManager.default.attributesOfItem(atPath: storedURL.path)[.modificationDate] as? Date

        let spinePages = await SpineCache.pages(storedURL)
        XCTAssertEqual(spinePages, 3)
        let record = BookRecord(
            title: imported.title,
            author: imported.author,
            language: imported.language,
            sourceFormat: imported.sourceFormat.rawValue,
            localFileName: imported.localFileName,
            coverFileName: imported.coverFileName,
            fileFingerprint: imported.fileFingerprint,
            readerDetectedPublicationLayout: imported.comicDirection?.rawValue ?? ""
        )
        XCTAssertFalse(ComicRegenerationApplier.canRegenerate(record))
        let converted = await importer.isConvertedComicCopy(name: imported.localFileName, sourceFingerprint: imported.fileFingerprint)
        XCTAssertFalse(converted)
        let publicationService = EPUBPublicationService(rootDirectoryURL: root)
        let publication = try await publicationService.open(book: record)
        defer { publication.close() }
        let hrefs = publication.readingOrder.map { $0.href }
        XCTAssertEqual(hrefs.count, 3)
        XCTAssertTrue(hrefs[0].hasSuffix("page_1.png"), "Expected page_1 first, got \(hrefs)")
        XCTAssertTrue(hrefs[1].hasSuffix("page_2.png"), "Expected page_2 second, got \(hrefs)")
        XCTAssertTrue(hrefs[2].hasSuffix("page_10.png"), "Expected page_10 third, got \(hrefs)")

        let pageSource = ComicPublicationImageSource(publication: publication)
        XCTAssertEqual(pageSource.pageCount, 3)
        let firstImage = await pageSource.image(at: 0)
        XCTAssertNotNil(firstImage)
        publicationService.reassertBookFileMetadata()
        publicationService.finishBookFileAccess()

        XCTAssertEqual(try Data(contentsOf: cbzURL), sourceBytesBefore)
        XCTAssertEqual(
            try FileManager.default.attributesOfItem(atPath: cbzURL.path)[.modificationDate] as? Date,
            sourceModBefore
        )
        XCTAssertEqual(try Data(contentsOf: storedURL), storedBytesBefore)
        XCTAssertEqual(
            try FileManager.default.attributesOfItem(atPath: storedURL.path)[.modificationDate] as? Date,
            storedModBefore
        )
    }
}

@MainActor
private func firstPDFView(in view: UIView) -> PDFView? {
    if let pdfView = view as? PDFView {
        return pdfView
    }
    for subview in view.subviews {
        if let pdfView = firstPDFView(in: subview) {
            return pdfView
        }
    }
    return nil
}

@MainActor
private func firstWebView(in root: UIView?) -> WKWebView? {
    guard let root else { return nil }
    if let webView = root as? WKWebView {
        return webView
    }
    for subview in root.subviews {
        if let webView = firstWebView(in: subview) {
            return webView
        }
    }
    return nil
}

@MainActor
private func allWebViews(in root: UIView?) -> [WKWebView] {
    guard let root else { return [] }
    var result: [WKWebView] = []
    if let webView = root as? WKWebView {
        result.append(webView)
    }
    for subview in root.subviews {
        result.append(contentsOf: allWebViews(in: subview))
    }
    return result
}

/// Builds a Japanese EPUB that pins its own vertical writing mode, the way
/// real EBPAJ publications do. This is the shape Readium preferences alone can
/// never turn horizontal, so the fixture has to reproduce it exactly:
/// `<html class="vrtl">` plus a publisher rule using the vendor-prefixed
/// properties, and an `rtl` spine progression.
@discardableResult
func writeVerticalJapaneseEPUB(
    to destinationURL: URL,
    title: String = "縦書きの本",
    repetitions: Int = 1,
    calibreRoot: Bool = false,
    uncompressedTestBytes: Int64 = 0
) async throws -> URL {
    let rootStyle = calibreRoot
        ? #" style="font-size:1.136rem; writing-mode:vertical-rl; --book-marker:calibre;""#
        : ""
    let identifier = "urn:uuid:\(UUID().uuidString.lowercased())"
    let modified = ISO8601DateFormatter().string(from: Date())
    let files: [(path: String, data: Data, compressed: Bool)] = [
        ("mimetype", Data("application/epub+zip".utf8), false),
        ("META-INF/container.xml", Data("""
        <?xml version="1.0" encoding="UTF-8"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles>
            <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
          </rootfiles>
        </container>
        """.utf8), true),
        ("OEBPS/content.opf", Data("""
        <?xml version="1.0" encoding="UTF-8"?>
        <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id" xml:lang="ja">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            <dc:identifier id="book-id">\(identifier)</dc:identifier>
            <dc:title>\(title)</dc:title>
            <dc:creator>テスト</dc:creator>
            <dc:language>ja</dc:language>
            <meta property="dcterms:modified">\(modified)</meta>
          </metadata>
          <manifest>
            <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
            <item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
            <item id="style" href="style.css" media-type="text/css"/>
          </manifest>
          <spine page-progression-direction="rtl">
            <itemref idref="chapter"/>
          </spine>
        </package>
        """.utf8), true),
        ("OEBPS/nav.xhtml", Data("""
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE html>
        <html xmlns="http://www.w3.org/1999/xhtml" lang="ja" xml:lang="ja">
          <head><title>目次</title></head>
          <body><nav epub:type="toc" xmlns:epub="http://www.idpf.org/2007/ops"><ol><li><a href="chapter.xhtml">\(title)</a></li></ol></nav></body>
        </html>
        """.utf8), true),
        ("OEBPS/chapter.xhtml", Data("""
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE html>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="ja" xml:lang="ja" class="vrtl"\(rootStyle)>
          <head>
            <meta charset="utf-8"/>
            <title>\(title)</title>
            <link rel="stylesheet" type="text/css" href="style.css"/>
          </head>
          <body class="vrtl">
            <p id="paragraph">\(String(repeating: "吾輩は猫である。名前はまだ無い。どこで生れたか頓と見当がつかぬ。", count: repetitions))</p>
            <p>何でも薄暗いじめじめした所でニャーニャー泣いていた事だけは記憶している。</p>
          </body>
        </html>
        """.utf8), true),
        // For the Calibre fixture only the root attribute supplies the direction.
        ("OEBPS/style.css", Data((calibreRoot ? "html { height: 100%; }" : """
        html { height: 100%; }
        .vrtl {
          -webkit-writing-mode: vertical-rl;
          -epub-writing-mode: vertical-rl;
          writing-mode: vertical-rl;
        }
        """).utf8), true),
    ]

    let archive = try await Archive(url: destinationURL, accessMode: .create)
    for file in files {
        let data = file.data
        try await archive.addEntry(
            with: file.path,
            type: .file,
            uncompressedSize: Int64(data.count),
            compressionMethod: file.compressed ? .deflate : .none
        ) { position, size in
            let start = min(max(Int(position), 0), data.count)
            let end = min(start + size, data.count)
            return data.subdata(in: start ..< end)
        }
    }
    if uncompressedTestBytes > 0 {
        try await archive.addEntry(with: "OEBPS/large-test.bin", type: .file,
                                   uncompressedSize: uncompressedTestBytes, compressionMethod: .none) { offset, size in
            Data(repeating: 0x62, count: min(size, Int(uncompressedTestBytes - offset)))
        }
    }
    return destinationURL
}

// MARK: - 2.2.2 comic EPUB import completeness

@MainActor
func writeBackupComicEPUB(to url: URL, pages: Int) async throws {
    let images = (0 ..< pages).map { ComicTestImage(path: "p\($0).png", data: comicTestPNG($0 + 20)) }
    try await writeComicTestEPUB(to: url, documents: images.map { #"<img src="\#($0.path)" alt=""/>"# }, images: images)
}

/// Image EPUB import (2.2.2 §3): every picture becomes a page in reading
/// order, layouts a page per picture cannot keep stay with Readium or are
/// refused with a reason, a failed conversion leaves nothing behind, and a
/// comic imported with pages missing can be rebuilt from its EPUB. Android's
/// `ComicEpubLayoutTest` and `ComicEpubImportTest` use the same cases.
@MainActor
final class ComicEPUBImportTests: XCTestCase {
    // MARK: Pages per spine document

    func testExplicitComicKeepsEveryPictureOfDocumentsWithOneTwoThreeAndFiveImages() async throws {
        let root = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let images = (0 ..< 11).map { ComicTestImage(path: "images/p\($0).png", data: comicTestPNG($0)) }
        let counts = [1, 2, 3, 5]
        var next = 0
        var documents: [String] = []
        for count in counts {
            documents.append((0 ..< count).map { _ in
                defer { next += 1 }
                return #"<div><img src="images/p\#(next).png" alt=""/></div>"#
            }.joined())
        }
        let source = try await writeComicTestEPUB(
            to: root.appendingPathComponent("counts.epub"),
            documents: documents,
            images: images
        )

        let comicRoot = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: comicRoot) }
        let comic = try await EPUBImportService(rootDirectoryURL: comicRoot)
            .importBook(from: source, existingFingerprints: [], asComic: true)
        XCTAssertEqual(comic.sourceFormat, .comic)
        XCTAssertTrue(comic.localFileName.hasSuffix("-converted.cbz"))
        let converted = await EPUBImportService(rootDirectoryURL: comicRoot)
            .isConvertedComicCopy(name: comic.localFileName, sourceFingerprint: comic.fileFingerprint)
        XCTAssertTrue(converted)
        let pages = try await comicTestPageFingerprints(comic, root: comicRoot)
        XCTAssertEqual(pages, images.map { comicTestSHA256($0.data) })

        // Chosen normally, several pictures on a page stay with Readium,
        // which shows all of them.
        let plainRoot = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: plainRoot) }
        let plain = try await EPUBImportService(rootDirectoryURL: plainRoot)
            .importBook(from: source, existingFingerprints: [])
        XCTAssertEqual(plain.sourceFormat, .epub)
        try await assertReadiumShowsAllPictures(plain, root: plainRoot, documents: 4, images: images)
    }

    func testFourPicturesInTwoDocumentsShowInFullThroughBothEntrances() async throws {
        // The 2026-12-02 review fixture: the first spine document references
        // p0–p2, the second p3; 2.2.1 kept pictures 1, 2 and 4.
        let root = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let images = (0 ..< 4).map { ComicTestImage(path: "p\($0).png", data: comicTestPNG($0)) }
        let source = try await writeComicTestEPUB(
            to: root.appendingPathComponent("ComicAudit.epub"),
            documents: [
                #"<img alt="" src="p0.png"/><img alt="" src="p1.png"/><img alt="" src="p2.png"/>"#,
                #"<img alt="" src="p3.png"/>"#,
            ],
            images: images,
            fixedLayout: false
        )

        let comicRoot = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: comicRoot) }
        let comic = try await EPUBImportService(rootDirectoryURL: comicRoot)
            .importBook(from: source, existingFingerprints: [], asComic: true)
        XCTAssertTrue(comic.localFileName.hasSuffix("-converted.cbz"))
        let converted = await EPUBImportService(rootDirectoryURL: comicRoot)
            .isConvertedComicCopy(name: comic.localFileName, sourceFingerprint: comic.fileFingerprint)
        XCTAssertTrue(converted)
        let pages = try await comicTestPageFingerprints(comic, root: comicRoot)
        XCTAssertEqual(pages.count, 4)
        XCTAssertEqual(pages, images.map { comicTestSHA256($0.data) })

        let plainRoot = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: plainRoot) }
        let plain = try await EPUBImportService(rootDirectoryURL: plainRoot)
            .importBook(from: source, existingFingerprints: [])
        XCTAssertEqual(plain.sourceFormat, .epub)
        try await assertReadiumShowsAllPictures(plain, root: plainRoot, documents: 2, images: images)
    }

    func testOnePicturePerDocumentStaysAComicAndKeepsARepeatedPicture() async throws {
        let root = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let a = ComicTestImage(path: "a.png", data: comicTestPNG(1))
        let b = ComicTestImage(path: "b.png", data: comicTestPNG(2))
        let source = try await writeComicTestEPUB(
            to: root.appendingPathComponent("repeated.epub"),
            documents: [
                #"<img src="a.png" alt=""/>"#,
                #"<img src="a.png" alt=""/>"#,
                // The SVG wrapper fixed-layout manga use: one whole picture.
                #"<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 12 18"><image width="12" height="18" xlink:href="b.png"/></svg>"#,
                #"<img src="a.png" alt=""/>"#,
            ],
            images: [a, b]
        )
        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: source, existingFingerprints: [])
        XCTAssertEqual(imported.sourceFormat, .comic)
        let pages = try await comicTestPageFingerprints(imported, root: root)
        XCTAssertEqual(pages, [a, a, b, a].map { comicTestSHA256($0.data) })
    }

    func testBatchImportsIndependentlyAndRemovesOnlyStagedCopies() async throws {
        let root = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let other = root.appendingPathComponent("other", isDirectory: true)
        try FileManager.default.createDirectory(at: other, withIntermediateDirectories: true)
        let a = root.appendingPathComponent("book.txt")
        let b = other.appendingPathComponent("book.txt")
        let bad = root.appendingPathComponent("invalid.epub")
        try Data("第一章\n朝の光が窓から差し込んだ。".utf8).write(to: a)
        try Data("第二章\n雨はなかなか止まなかった。".utf8).write(to: b)
        try Data("This is not an EPUB archive.".utf8).write(to: bad)
        let sources = [a, bad, a, b]
        let snapshots = try sources.map(comicTestSnapshot)
        let library = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: library) }
        let service = EPUBImportService(rootDirectoryURL: library)
        var accepted = Set<String>()
        for round in 1...2 {
            let picked = try sources.map { try BookDirectoryAccess.copy(root: root, file: $0) }
            let result = await PublicationBatchResult.run(picked, choice: .all, shelf: .books, existing: accepted) { url, known in
                let record = try await service.importBook(from: url, existingFingerprints: known)
                accepted.insert(record.fileFingerprint)
                return record.fileFingerprint
            }
            XCTAssertEqual(result.imported, round == 1 ? 2 : 0)
            XCTAssertEqual(result.duplicates, round == 1 ? 1 : 3)
            XCTAssertEqual(result.failed, 1)
            XCTAssertTrue(result.message.contains("第 2 项未导入（invalid.epub）"))
            XCTAssertFalse(result.message.contains(root.path))
            XCTAssertEqual(accepted.count, 2)
            XCTAssertTrue(picked.allSatisfy { !FileManager.default.fileExists(atPath: $0.path) })
            XCTAssertEqual(try sources.map(comicTestSnapshot), snapshots)
        }
    }

    func testDirectoryComicRetainsCopyUntilOriginalLayoutDecision() async throws {
        let root = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let source = try await writeComicTestEPUB(
            to: root.appendingPathComponent("mixed.epub"),
            documents: [#"<img src="a.png" alt=""/>"#, #"<p>第二章</p><img src="a.png" alt=""/>"#],
            images: [ComicTestImage(path: "a.png", data: comicTestPNG(3))]
        )
        let original = try comicTestSnapshot(source)
        let library = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: library) }
        let service = EPUBImportService(rootDirectoryURL: library)
        for retry in [false, true] {
            let copy = try BookDirectoryAccess.copy(root: root, file: source)
            var picked: BookDirectoryAccess.PickedFile? = .init(copy)
            do {
                _ = try await service.importBook(from: XCTUnwrap(picked).url, existingFingerprints: [], asComic: true)
                XCTFail("Expected mixed content to require a decision")
            } catch is ComicEPUBUnsupportedLayoutError {}
            XCTAssertTrue(FileManager.default.fileExists(atPath: copy.path))
            if retry {
                let book = try await service.importBook(
                    from: XCTUnwrap(picked).url, existingFingerprints: [], keepsOriginalLayout: true
                )
                XCTAssertEqual(book.sourceFormat, .epub)
            }
            picked = nil
            XCTAssertFalse(FileManager.default.fileExists(atPath: copy.path))
            XCTAssertEqual(try comicTestSnapshot(source), original)
        }
    }

    // MARK: Layouts a comic would not keep

    func testUnsupportedLayoutsStayWithReadiumAndExplicitComicExplainsWhy() async throws {
        let a = ComicTestImage(path: "a.png", data: comicTestPNG(3))
        let b = ComicTestImage(path: "b.png", data: comicTestPNG(4))
        let svg = #"xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink""#
        let cases: [(name: String, documents: [String], number: Int, issue: ComicEPUBInspector.Issue)] = [
            ("svg-crop", [
                #"<svg \#(svg) viewBox="0 0 6 18"><image width="12" height="18" xlink:href="a.png"/></svg>"#,
                #"<svg \#(svg) viewBox="6 0 6 18"><image width="12" height="18" xlink:href="a.png"/></svg>"#,
            ], 1, .svgLayout),
            ("cover-decoration", [
                #"<img src="a.png" alt="" style="width:100%"/><img src="b.png" alt="" style="position:absolute; top:4%; right:4%; width:20%"/>"#,
                #"<img src="b.png" alt=""/>"#,
            ], 1, .positionedLayout),
            ("mixed-text", [
                #"<img src="a.png" alt=""/>"#,
                #"<h1>第二章</h1><p>雨はなかなか止まなかった。</p><img src="b.png" alt=""/>"#,
            ], 2, .visibleText),
            ("missing-image", [
                #"<img src="a.png" alt=""/>"#,
                #"<img src="missing.png" alt=""/>"#,
            ], 2, .missingImage),
        ]
        for testCase in cases {
            let root = try makeComicTestRoot()
            defer { try? FileManager.default.removeItem(at: root) }
            let source = try await writeComicTestEPUB(
                to: root.appendingPathComponent("\(testCase.name).epub"),
                documents: testCase.documents,
                images: [a, b]
            )

            let comicRoot = try makeComicTestRoot()
            defer { try? FileManager.default.removeItem(at: comicRoot) }
            let service = EPUBImportService(rootDirectoryURL: comicRoot)
            do {
                _ = try await service.importBook(from: source, existingFingerprints: [], asComic: true)
                XCTFail("\(testCase.name): expected an unsupported layout")
            } catch let error as ComicEPUBUnsupportedLayoutError {
                XCTAssertEqual(error.documentNumber, testCase.number, testCase.name)
                XCTAssertEqual(error.issue, testCase.issue, testCase.name)
                XCTAssertTrue(error.errorDescription?.contains("用原版打开") == true, testCase.name)
            }
            try assertNoLibraryFiles(in: comicRoot, testCase.name)

            // 用原版打开: the same file as it is.
            let original = try await service.importBook(
                from: source,
                existingFingerprints: [],
                keepsOriginalLayout: true
            )
            XCTAssertEqual(original.sourceFormat, .epub, testCase.name)

            let plainRoot = try makeComicTestRoot()
            defer { try? FileManager.default.removeItem(at: plainRoot) }
            let plain = try await EPUBImportService(rootDirectoryURL: plainRoot)
                .importBook(from: source, existingFingerprints: [])
            XCTAssertEqual(plain.sourceFormat, .epub, testCase.name)
        }
    }

    // MARK: Failures leave nothing

    func testFailureOnTheLastPageOrCancellationLeavesNoHalfBook() async throws {
        let root = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let service = EPUBImportService(rootDirectoryURL: root)
        let pages = (0 ..< 3).map { comicTestPNG($0) }

        do {
            _ = try await service.writeComicArchive(
                title: "Half",
                author: nil,
                language: "ja",
                direction: .rightToLeft,
                fingerprint: "write-failure",
                pageCount: pages.count
            ) { @Sendable index in
                if index == pages.count - 1 { throw BookImportError.invalidComic }
                return (pages[index], "png")
            }
            XCTFail("Expected the last page to fail")
        } catch {
            XCTAssertEqual(error as? BookImportError, .invalidComic)
        }
        try assertNoLibraryFiles(in: root, "last page")

        do {
            _ = try await service.writeComicArchive(
                title: "Cancelled",
                author: nil,
                language: "ja",
                direction: .rightToLeft,
                fingerprint: "cancelled",
                pageCount: pages.count
            ) { @Sendable index in
                if index == pages.count - 1 { throw CancellationError() }
                return (pages[index], "png")
            }
            XCTFail("Expected a cancellation")
        } catch {
            XCTAssertTrue(error is CancellationError, "\(error)")
        }
        try assertNoLibraryFiles(in: root, "cancelled")

        // A complete one still goes through and checks out.
        let complete = try await service.writeComicArchive(
            title: "Complete",
            author: nil,
            language: "ja",
            direction: .rightToLeft,
            fingerprint: "complete",
            pageCount: pages.count
        ) { @Sendable index in (pages[index], "png") }
        let completePages = try await comicTestPageFingerprints(complete, root: root)
        XCTAssertEqual(completePages, pages.map(comicTestSHA256))
        let staging = try LibraryPaths.stagingDirectory(rootDirectoryURL: root)
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: staging.path), [])
    }

    // MARK: Books are read-only inputs

    func testComicImportOpenAndCloseKeepSourceAndLibraryCopyUnchangedToTheNanosecond() async throws {
        let root = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let images = (0 ..< 3).map { ComicTestImage(path: "p\($0).png", data: comicTestPNG($0 + 20)) }
        let source = try await writeComicTestEPUB(
            to: root.appendingPathComponent("immutable.epub"),
            documents: images.map { #"<img src="\#($0.path)" alt=""/>"# },
            images: images
        )
        try setComicTestModificationTime(source, seconds: 1_700_000_000, nanoseconds: 123_456_789)
        let sourceBefore = try comicTestSnapshot(source)

        let service = EPUBImportService(rootDirectoryURL: root)
        let imported = try await service.importBook(from: source, existingFingerprints: [])
        XCTAssertEqual(imported.sourceFormat, .comic)
        let copy = try LibraryPaths.bookURL(fileName: imported.localFileName, rootDirectoryURL: root)
        try setComicTestModificationTime(copy, seconds: 1_700_000_100, nanoseconds: 987_654_321)
        let copyBefore = try comicTestSnapshot(copy)

        // Open, read every page, close: what the reader does.
        let shown = try await comicTestPageFingerprints(imported, root: root)
        XCTAssertEqual(shown, images.map { comicTestSHA256($0.data) })

        XCTAssertEqual(try comicTestSnapshot(source), sourceBefore)
        XCTAssertEqual(try comicTestSnapshot(copy), copyBefore)

        // Importing it again finds the book already on the shelf.
        do {
            _ = try await service.importBook(from: source, existingFingerprints: [imported.fileFingerprint])
            XCTFail("Expected a duplicate")
        } catch {
            XCTAssertEqual(error as? DuplicateBookImportError, DuplicateBookImportError(fingerprint: imported.fileFingerprint))
        }
        XCTAssertEqual(try comicTestSnapshot(source), sourceBefore)
    }

    // MARK: Rules shared with Android

    func testMarkupRulesMatchAndroid() throws {
        let plain = ComicEPUBInspector.analyzeMarkup(
            #"<html><head><title>3</title><style>body{margin:0}</style></head><body><div style="text-align:center;top:0.0%;"><img src="a.jpg" alt="Page 3"/></div></body></html>"#
        )
        XCTAssertEqual(plain.imageSources, ["a.jpg"])
        XCTAssertEqual(plain.visibleTextLength, 0)
        XCTAssertEqual(plain.issues, [])

        let wrapped = ComicEPUBInspector.analyzeMarkup(
            #"<body><svg viewBox="0 0 1280 1825" preserveAspectRatio="xMidYMid meet"><image width="1280" height="1825" xlink:href="../image/i-001.jpg"/></svg></body>"#
        )
        XCTAssertEqual(wrapped.imageSources, ["../image/i-001.jpg"])
        XCTAssertEqual(wrapped.issues, [])

        let cropped = ComicEPUBInspector.analyzeMarkup(
            #"<body><svg viewBox="0 0 640 1825"><image width="1280" height="1825" xlink:href="a.jpg"/></svg></body>"#
        )
        XCTAssertEqual(cropped.issues, [.svgLayout])
        XCTAssertEqual(
            ComicEPUBInspector.analyzeMarkup(#"<body><svg viewBox="0 0 10 10"><image width="10" height="10" preserveAspectRatio="xMidYMid slice" href="a.jpg"/></svg></body>"#).issues,
            [.svgLayout]
        )

        let several = ComicEPUBInspector.analyzeMarkup(
            #"<body><img src="1.png"/><img src="2.png"/><img src="1.png"/></body>"#
        )
        XCTAssertEqual(several.imageSources, ["1.png", "2.png", "1.png"])
        XCTAssertEqual(several.issues, [])

        XCTAssertEqual(
            ComicEPUBInspector.analyzeMarkup(#"<body><img src="1.png" style="float:left"/><img src="2.png"/></body>"#).issues,
            [.positionedLayout]
        )
        // Positioning one whole picture loses nothing; cropping it does.
        XCTAssertEqual(
            ComicEPUBInspector.analyzeMarkup(#"<body><img src="1.png" style="position:absolute;top:0;left:0;width:100%"/></body>"#).issues,
            []
        )
        XCTAssertEqual(
            ComicEPUBInspector.analyzeMarkup(#"<body><img src="1.png" style="object-fit: cover"/></body>"#).issues,
            [.positionedLayout]
        )
        XCTAssertEqual(
            ComicEPUBInspector.analyzeMarkup(#"<body><p style="text-transform: uppercase"><img src="1.png"/></p></body>"#).issues,
            []
        )

        let text = ComicEPUBInspector.analyzeMarkup(#"<body><p>あ</p><img src="1.png"/></body>"#)
        XCTAssertEqual(text.visibleTextLength, 1)
        XCTAssertEqual(text.issues, [.visibleText])
        XCTAssertEqual(
            ComicEPUBInspector.analyzeMarkup("<body>&#160;\u{200B}<!-- 3 --><img src=\"1.png\"/></body>").visibleTextLength,
            0
        )
        XCTAssertEqual(
            ComicEPUBInspector.analyzeMarkup(#"<body><video src="a.mp4"></video></body>"#).issues,
            [.unsupportedMedia]
        )

        XCTAssertEqual(ComicEPUBInspector.comicImageExtension(mediaType: "image/jpeg", path: "x"), "jpg")
        XCTAssertEqual(ComicEPUBInspector.comicImageExtension(mediaType: nil, path: "a/B.JPEG?v=1"), "jpg")
        XCTAssertEqual(ComicEPUBInspector.comicImageExtension(mediaType: nil, path: "a/b.tif"), "tiff")
        XCTAssertNil(ComicEPUBInspector.comicImageExtension(mediaType: "image/svg+xml", path: "a.svg"))
        XCTAssertNil(ComicEPUBInspector.comicImageExtension(mediaType: nil, path: "a.svg"))

        // Telling whether a book is a comic and listing its pages are apart.
        func reference(_ path: String, exists: Bool = true) -> ComicEPUBInspector.ImageReference {
            ComicEPUBInspector.ImageReference(
                source: path,
                url: AnyURL(string: path),
                fileExtension: ComicEPUBInspector.comicImageExtension(mediaType: nil, path: path),
                exists: exists
            )
        }
        func document(_ index: Int, _ paths: [String], missing: Bool = false) -> ComicEPUBInspector.Document {
            ComicEPUBInspector.document(
                spineIndex: index,
                name: "p\(index).xhtml",
                images: paths.map { reference($0, exists: !missing) },
                markup: .init(imageSources: paths, visibleTextLength: 0, issues: [])
            )
        }
        let single = ComicEPUBInspector.Analysis(documents: [document(0, ["a.png"]), document(1, ["a.png"])], isComplete: true)
        XCTAssertTrue(single.isAutomaticComic)
        XCTAssertEqual(try single.comicPages().map(\.url.string), ["a.png", "a.png"])
        let multiple = ComicEPUBInspector.Analysis(documents: [document(0, ["a.png", "b.png", "c.png"]), document(1, ["d.png"])], isComplete: true)
        XCTAssertFalse(multiple.isAutomaticComic)
        XCTAssertEqual(try multiple.comicPages().map(\.spineIndex), [0, 0, 0, 1])
        XCTAssertEqual(try multiple.comicPages().map(\.order), [0, 1, 2, 0])
        let missing = ComicEPUBInspector.Analysis(documents: [document(0, ["a.png"]), document(1, ["x.png"], missing: true)], isComplete: true)
        XCTAssertFalse(missing.isAutomaticComic)
        XCTAssertThrowsError(try missing.comicPages()) { error in
            XCTAssertEqual(error as? ComicEPUBUnsupportedLayoutError,
                           ComicEPUBUnsupportedLayoutError(documentNumber: 2, documentName: "p1.xhtml", issue: .missingImage))
        }
        let blank = ComicEPUBInspector.Analysis(documents: [document(0, [])], isComplete: true)
        XCTAssertFalse(blank.isAutomaticComic)
        XCTAssertThrowsError(try blank.comicPages()) { error in
            XCTAssertEqual(error as? BookImportError, .notImageComic)
        }
    }

    func testPageRemapMatchesPicturesByFingerprintAndOccurrence() {
        XCTAssertEqual(ComicPageRemap.mapping(old: ["h1", "h2", "h4"], new: ["h1", "h2", "h3", "h4"]), [0, 1, 3])
        XCTAssertEqual(ComicPageRemap.mapping(old: ["a", "a", "b"], new: ["a", "b", "a", "a"]), [0, 2, 1])
        XCTAssertEqual(ComicPageRemap.mapping(old: ["a", "a", "x"], new: ["a"]), [0, nil, nil])

        let hrefs = ["0001.png", "0002.png", "0003.png"]
        XCTAssertEqual(ComicPageRemap.oldPageIndex(
            locatorJSON: #"{"href":"0003.png","type":"image/png","locations":{"position":1}}"#,
            oldHrefs: hrefs
        ), 2)
        XCTAssertEqual(ComicPageRemap.oldPageIndex(
            locatorJSON: #"{"href":"gone.png","type":"image/png","locations":{"position":2}}"#,
            oldHrefs: hrefs
        ), 1)
        XCTAssertEqual(ComicPageRemap.oldPageIndex(
            locatorJSON: #"{"href":"gone.png","type":"image/png","locations":{"totalProgression":1}}"#,
            oldHrefs: hrefs
        ), 2)
        XCTAssertNil(ComicPageRemap.oldPageIndex(locatorJSON: "not json", oldHrefs: hrefs))
    }

    // MARK: Rebuilding a comic imported with pages missing

    func testRebuildingALeakyComicMovesPositionBookmarksAndStateOntoTheRightPages() async throws {
        let root = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let images = (0 ..< 4).map { ComicTestImage(path: "p\($0).png", data: comicTestPNG($0 + 40)) }
        let source = try await writeComicTestEPUB(
            to: root.appendingPathComponent("leaky.epub"),
            documents: [
                #"<img alt="" src="p0.png"/><img alt="" src="p1.png"/><img alt="" src="p2.png"/>"#,
                #"<img alt="" src="p3.png"/>"#,
            ],
            images: images,
            fixedLayout: false
        )
        let sourceFingerprint = comicTestSHA256(try Data(contentsOf: source))
        let service = EPUBImportService(rootDirectoryURL: root)

        // The copy 2.2.1 made: pictures 1, 2 and 4.
        let leaky = [images[0], images[1], images[3]]
        let old = try await service.writeComicArchive(
            title: "Leaky",
            author: nil,
            language: "en",
            direction: .leftToRight,
            fingerprint: sourceFingerprint,
            pageCount: leaky.count
        ) { @Sendable index in (leaky[index].data, "png") }
        let oldURL = try LibraryPaths.bookURL(fileName: old.localFileName, rootDirectoryURL: root)
        let oldBefore = try comicTestSnapshot(oldURL)
        let oldHrefs = try await service.libraryComicPages(localFileName: old.localFileName).hrefs
        func oldLocator(_ page: Int) -> String {
            #"{"href":"\#(oldHrefs[page])","type":"image/png","title":"第 \#(page + 1) / 3 页","locations":{"position":\#(page + 1),"progression":0,"totalProgression":\#(Double(page) / 2)}}"#
        }

        let container = try ModelContainer(
            for: BookRecord.self,
            ReadingBookmarkRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
        let context = container.mainContext
        let book = BookRecord(
            title: "Leaky",
            author: "Tester",
            sourceFormat: BookFormat.comic.rawValue,
            localFileName: old.localFileName,
            fileFingerprint: sourceFingerprint,
            lastReadLocatorJSON: oldLocator(2),
            lastReadProgress: 1
        )
        context.insert(book)
        for page in [0, 2] {
            context.insert(ReadingBookmarkRecord(
                bookmarkKey: "old-\(page)",
                bookID: book.id,
                bookTitle: "Leaky",
                locatorJSON: oldLocator(page),
                chapterTitle: "第 \(page + 1) / 3 页",
                progress: Double(page) / 2
            ))
        }
        try context.save()
        let states = ComicBookStateStore(rootDirectoryURL: root)
        states.update(book.id) { state in
            state.notText["2"] = [ComicUnitRect(CGRect(x: 0.1, y: 0.1, width: 0.2, height: 0.2))]
        }

        // A different EPUB is refused before anything is written.
        let other = try await writeComicTestEPUB(
            to: root.appendingPathComponent("other.epub"),
            documents: [#"<img alt="" src="p0.png"/>"#],
            images: [images[0]]
        )
        do {
            _ = try await service.prepareComicRegeneration(
                localFileName: old.localFileName,
                recordedFingerprint: sourceFingerprint,
                from: other
            )
            XCTFail("Expected a different-source error")
        } catch {
            XCTAssertEqual(error as? ComicRegenerationError, .differentSource)
        }
        let booksDirectory = try LibraryPaths.prepareDirectories(rootDirectoryURL: root).books
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: booksDirectory.path), [old.localFileName])

        let plan = try await service.prepareComicRegeneration(
            localFileName: old.localFileName,
            recordedFingerprint: sourceFingerprint,
            from: source
        )
        XCTAssertEqual(plan.oldPageCount, 3)
        XCTAssertEqual(plan.newPageCount, 4)
        XCTAssertEqual(plan.pageMapping, [0, 1, 3])
        XCTAssertNotEqual(plan.newLocalFileName, old.localFileName)
        XCTAssertEqual(try comicTestSnapshot(oldURL), oldBefore)

        let preview = try ComicRegenerationApplier.preview(plan, for: book, in: context, states: states)
        XCTAssertEqual(preview, ComicRegenerationPreview(oldPageCount: 3, newPageCount: 4, mappedRecords: 4, unmappedRecords: 0))
        XCTAssertTrue(preview.message.hasPrefix("页数 3→4，可映射 4 条，无法映射 0 条。"))

        let stateResult = try ComicRegenerationApplier.apply(plan, to: book, in: context, states: states)
        XCTAssertTrue(stateResult.isSaved)
        XCTAssertEqual(book.localFileName, plan.newLocalFileName)
        XCTAssertEqual(book.lastReadLocatorJSON, plan.newPageLocatorJSON[3])
        XCTAssertEqual(book.lastReadProgress, 1)
        let bookmarks = try context.fetch(FetchDescriptor<ReadingBookmarkRecord>())
            .sorted { $0.progress < $1.progress }
        XCTAssertEqual(bookmarks.map(\.locatorJSON), [plan.newPageLocatorJSON[0], plan.newPageLocatorJSON[3]])
        XCTAssertEqual(bookmarks.map(\.chapterTitle), ["第 1 / 4 页", "第 4 / 4 页"])
        XCTAssertEqual(Set(bookmarks.map(\.bookmarkKey)).count, 2)
        XCTAssertEqual(states.state(for: book.id).notText.keys.sorted(), ["3"])

        // The old copy stays until the shelf removes it after the switch.
        XCTAssertEqual(try comicTestSnapshot(oldURL), oldBefore)
        try await service.removeFiles(localFileName: old.localFileName, coverFileName: nil)
        let rebuilt = ImportedBook(
            sourceFormat: .comic,
            publicationIdentifier: nil,
            title: "Leaky",
            author: "Tester",
            language: "en",
            localFileName: plan.newLocalFileName,
            coverFileName: nil,
            fileFingerprint: sourceFingerprint
        )
        let rebuiltPages = try await comicTestPageFingerprints(rebuilt, root: root)
        XCTAssertEqual(rebuiltPages, images.map { comicTestSHA256($0.data) })

        // Nothing is left to rebuild.
        do {
            _ = try await service.prepareComicRegeneration(
                localFileName: plan.newLocalFileName,
                recordedFingerprint: sourceFingerprint,
                from: source
            )
            XCTFail("Expected the book to be up to date")
        } catch {
            XCTAssertEqual(error as? ComicRegenerationError, .upToDate(pageCount: 4))
        }
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: booksDirectory.path), [plan.newLocalFileName])
    }

    func testCancellingARebuildKeepsTheBookOnItsCopy() async throws {
        let root = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let images = (0 ..< 2).map { ComicTestImage(path: "p\($0).png", data: comicTestPNG($0 + 60)) }
        let source = try await writeComicTestEPUB(
            to: root.appendingPathComponent("two.epub"),
            documents: [#"<img alt="" src="p0.png"/><img alt="" src="p1.png"/>"#],
            images: images
        )
        let sourceFingerprint = comicTestSHA256(try Data(contentsOf: source))
        let service = EPUBImportService(rootDirectoryURL: root)
        let first = images[0].data
        let old = try await service.writeComicArchive(
            title: "Two",
            author: nil,
            language: "ja",
            direction: .rightToLeft,
            fingerprint: sourceFingerprint,
            pageCount: 1
        ) { @Sendable _ in (first, "png") }

        let container = try ModelContainer(
            for: BookRecord.self,
            ReadingBookmarkRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
        let context = container.mainContext
        let book = BookRecord(
            title: "Two",
            author: "Tester",
            sourceFormat: BookFormat.comic.rawValue,
            localFileName: old.localFileName,
            fileFingerprint: sourceFingerprint
        )
        context.insert(book)
        try context.save()
        XCTAssertTrue(ComicRegenerationApplier.canRegenerate(book))

        let plan = try await service.prepareComicRegeneration(
            localFileName: old.localFileName,
            recordedFingerprint: sourceFingerprint,
            from: source
        )
        XCTAssertEqual(plan.oldPageCount, 1)
        XCTAssertEqual(plan.newPageCount, 2)
        let preview = try ComicRegenerationApplier.preview(
            plan,
            for: book,
            in: context,
            states: ComicBookStateStore(rootDirectoryURL: root)
        )
        XCTAssertEqual(preview, ComicRegenerationPreview(oldPageCount: 1, newPageCount: 2, mappedRecords: 0, unmappedRecords: 0))

        // 取消.
        await service.discardComicRegeneration(plan)
        let booksDirectory = try LibraryPaths.prepareDirectories(rootDirectoryURL: root).books
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: booksDirectory.path), [old.localFileName])
        XCTAssertEqual(book.localFileName, old.localFileName)
        let staging = try LibraryPaths.stagingDirectory(rootDirectoryURL: root)
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: staging.path), [])
    }
}

// MARK: - Shelf sections (2.5.0)

/// The cases of shared/parity/library_shelf.json; Android's
/// LibraryShelfParityTest (shared androidHostTest) runs the same file.
private struct LibraryShelfFixture: Decodable {
    struct ShelfKindCase: Decodable {
        let sourceFormat: String
        let kind: String
    }

    struct StorageCase: Decodable {
        let raw: String?
        let kind: String
    }

    struct Copy: Decodable {
        let title: String
        let allItemsTitle: String
        let allFolderTitle: String
        let noMatchTitle: String
        let importTitle: String
        let batchTitle: String
        let batchSelectionTitle: String
        let emptyTitle: String
        let emptyMessage: String
    }

    struct AsComicCase: Decodable {
        let shelf: String
        let asComic: Bool
    }

    struct FileCheck: Decodable {
        let shelf: String
        let choice: String
        let fileName: String
        let accepted: Bool
        let message: String?
    }

    struct FormatKeyCase: Decodable {
        let sourceFormat: String
        let fileName: String
        let key: String
        let label: String
    }

    struct FormatOptionsCase: Decodable {
        let keys: [String]
        let options: [String]
    }

    struct SearchHintCase: Decodable {
        let shelf: String
        let currentCount: Int
        let otherCount: Int
        let hint: String?
    }

    struct LandingCase: Decodable {
        let shelf: String
        let chosenAsComic: Bool
        let fileName: String
        let importedSourceFormat: String
        let landsOn: String
        let notice: String?
    }

    struct MoveCase: Decodable {
        let from: String
        let to: String
        let notice: String?
    }

    let shelfKinds: [ShelfKindCase]
    let storage: [StorageCase]
    let copy: [String: Copy]
    let importChoices: [String: [String]]
    let importsAsComic: [AsComicCase]
    let fileChecks: [FileCheck]
    let formatKeys: [FormatKeyCase]
    let formatOptions: [FormatOptionsCase]
    let searchHints: [SearchHintCase]
    let importLanding: [LandingCase]
    let moveNotices: [MoveCase]
}

/// 书籍｜漫画 (2.5.0): the rules both apps share, and the PDF paths the
/// sections add still leaving every book file as it was.
@MainActor
final class LibraryShelfParityTests: XCTestCase {
    func testStrictFolderFilteringAndStagedCopies() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let child = root.appendingPathComponent("另一个目录")
        let fm = FileManager.default
        try fm.createDirectory(at: child, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: root) }
        for ext in ["EPUB", "pdf", "docx", "txt", "mobi", "azw3", "cbz", "zip", "jpg"] {
            try Data("测试".utf8).write(to: root.appendingPathComponent("同名." + ext))
        }
        let nested = child.appendingPathComponent("同名.pdf")
        try Data("嵌套".utf8).write(to: nested)
        try fm.createSymbolicLink(at: child.appendingPathComponent("循环"), withDestinationURL: root)
        let date = try nested.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
        try Data("临时".utf8).write(to: root.appendingPathComponent("~$文档.pdf"))
        let partial = try BookDirectoryAccess.scan(root: root, folder: root, format: .pdf, shelf: .books, recursive: true, limit: 1)
        XCTAssertEqual(partial.entries.count, 1)
        XCTAssertTrue(partial.limited)
        XCTAssertThrowsError(try BookDirectoryAccess.list(root: child, folder: root, format: .pdf, shelf: .books, recursive: true))
        let top = try BookDirectoryAccess.list(root: root, folder: root, format: .pdf, shelf: .books, recursive: false)
        XCTAssertEqual(top.filter { !$0.folder }.map(\.path), ["同名.pdf"])
        XCTAssertEqual(top.filter(\.folder).count, 1)
        let pdf = try BookDirectoryAccess.list(root: root, folder: root, format: .pdf, shelf: .books, recursive: true)
        XCTAssertEqual(Set(pdf.filter { !$0.folder }.map(\.path)), ["同名.pdf","另一个目录/同名.pdf"])
        let comics = try BookDirectoryAccess.list(root: root, folder: root, format: .all, shelf: .comics, recursive: false)
        XCTAssertEqual(Set(comics.filter { !$0.folder }.map { $0.url.pathExtension.lowercased() }), ["azw3", "mobi", "cbz", "epub", "pdf"])
        let staged = try BookDirectoryAccess.copy(root: root, file: nested)
        defer { BookDirectoryAccess.removeStagedCopy(staged) }
        XCTAssertNotEqual(staged.standardizedFileURL, nested.standardizedFileURL)
        XCTAssertEqual(try Data(contentsOf: staged), try Data(contentsOf: nested))
        XCTAssertEqual(try nested.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate, date)
        let empty = child.appendingPathComponent("空.epub")
        try Data().write(to: empty)
        XCTAssertThrowsError(try BookDirectoryAccess.copy(root: root, file: empty))
        XCTAssertThrowsError(try BookDirectoryAccess.copy(root: child, file: root.appendingPathComponent("同名.pdf")))
    }

    private func fixture() throws -> LibraryShelfFixture {
        let url = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("shared/parity/library_shelf.json")
        return try JSONDecoder().decode(LibraryShelfFixture.self, from: Data(contentsOf: url))
    }

    private func kind(_ raw: String) throws -> LibraryShelfKind {
        try XCTUnwrap(LibraryShelfKind(rawValue: raw), raw)
    }

    private func choice(_ raw: String) throws -> LibraryImportChoice {
        try XCTUnwrap(LibraryImportChoice(rawValue: raw), raw)
    }

    // MARK: Rules shared with Android

    func testSectionsFollowTheSourceFormatAsOnAndroid() throws {
        let fixture = try fixture()
        XCTAssertGreaterThanOrEqual(fixture.shelfKinds.count, 8)
        for item in fixture.shelfKinds {
            XCTAssertEqual(
                LibraryShelfKind(sourceFormat: item.sourceFormat).rawValue,
                item.kind,
                "sourceFormat \(item.sourceFormat)"
            )
        }
        XCTAssertEqual(LibraryShelfKind.storageKey, "library.shelfKind")
        for item in fixture.storage {
            XCTAssertEqual(
                LibraryShelfKind(storageValue: item.raw).rawValue,
                item.kind,
                "stored \(item.raw ?? "nil")"
            )
        }
    }

    func testSectionCopyMatchesAndroid() throws {
        let fixture = try fixture()
        for kind in LibraryShelfKind.allCases {
            let copy = try XCTUnwrap(fixture.copy[kind.rawValue], kind.rawValue)
            XCTAssertEqual(kind.title, copy.title)
            XCTAssertEqual(kind.allItemsTitle, copy.allItemsTitle)
            XCTAssertEqual(kind.allFolderTitle, copy.allFolderTitle)
            XCTAssertEqual(kind.noMatchTitle, copy.noMatchTitle)
            XCTAssertEqual(kind.importTitle, copy.importTitle)
            XCTAssertEqual(kind.batchTitle, copy.batchTitle)
            XCTAssertEqual(kind.batchSelectionTitle, copy.batchSelectionTitle)
            XCTAssertEqual(kind.emptyTitle, copy.emptyTitle)
            XCTAssertEqual(kind.emptyMessage, copy.emptyMessage)
            XCTAssertEqual(kind.identifier, "library.shelfKind.\(kind.rawValue)")
        }
    }

    func testImportChoicesAndTheFileNameCheckMatchAndroid() throws {
        let fixture = try fixture()
        for (rawShelf, expected) in fixture.importChoices {
            let shelf = try kind(rawShelf)
            XCTAssertEqual(LibraryShelfPolicy.importChoices(for: shelf).map(\.rawValue), expected, rawShelf)
        }
        for item in fixture.importsAsComic {
            XCTAssertEqual(LibraryShelfPolicy.importsAsComic(on: try kind(item.shelf)), item.asComic, item.shelf)
        }
        XCTAssertGreaterThanOrEqual(fixture.fileChecks.count, 20)
        for check in fixture.fileChecks {
            let shelf = try kind(check.shelf)
            let picked = try choice(check.choice)
            let label = "\(check.shelf) \(check.choice) \(check.fileName)"
            XCTAssertEqual(
                LibraryShelfPolicy.accepts(fileName: check.fileName, choice: picked, on: shelf),
                check.accepted,
                label
            )
            if let message = check.message {
                XCTAssertEqual(LibraryShelfPolicy.wrongFileMessage(picked, on: shelf), message, label)
            }
        }
    }

    func testFormatFilterMatchesAndroid() throws {
        let fixture = try fixture()
        for item in fixture.formatKeys {
            let key = LibraryShelfPolicy.formatKey(sourceFormat: item.sourceFormat, libraryFileName: item.fileName)
            XCTAssertEqual(key, item.key, "\(item.sourceFormat) \(item.fileName)")
            XCTAssertEqual(LibraryShelfPolicy.formatLabel(key), item.label, key)
        }
        for item in fixture.formatOptions {
            XCTAssertEqual(LibraryShelfPolicy.formatOptions(item.keys), item.options, "\(item.keys)")
        }
    }

    func testSearchHintsLandingAndNoticesMatchAndroid() throws {
        let fixture = try fixture()
        for item in fixture.searchHints {
            XCTAssertEqual(
                LibraryShelfPolicy.searchHint(
                    on: try kind(item.shelf),
                    currentCount: item.currentCount,
                    otherCount: item.otherCount
                ),
                item.hint,
                "\(item.shelf) \(item.currentCount)/\(item.otherCount)"
            )
        }
        for item in fixture.importLanding {
            let label = "\(item.shelf) \(item.fileName) → \(item.importedSourceFormat)"
            XCTAssertEqual(
                LibraryShelfKind(sourceFormat: item.importedSourceFormat).rawValue,
                item.landsOn,
                label
            )
            XCTAssertEqual(
                LibraryShelfPolicy.importNotice(
                    shelfAtImport: try kind(item.shelf),
                    chosenAsComic: item.chosenAsComic,
                    sourceFileName: item.fileName,
                    importedSourceFormat: item.importedSourceFormat
                ),
                item.notice,
                label
            )
        }
        for item in fixture.moveNotices {
            XCTAssertEqual(
                LibraryShelfPolicy.moveNotice(from: item.from, to: item.to),
                item.notice,
                "\(item.from) → \(item.to)"
            )
        }
    }

    // MARK: Books are read-only inputs

    /// A text PDF imported on 书籍, opened in the PDF reader and closed.
    func testTextPDFImportOpenAndCloseKeepSourceAndCopyUnchangedToTheNanosecond() async throws {
        let root = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let source = root.appendingPathComponent("text.pdf")
        try writeShelfTestPDF(to: source)
        try setComicTestModificationTime(source, seconds: 1_700_000_000, nanoseconds: 123_456_789)
        let sourceBefore = try comicTestSnapshot(source)

        let imported = try await EPUBImportService(rootDirectoryURL: root).importBook(
            from: source,
            existingFingerprints: [],
            asComic: LibraryShelfPolicy.importsAsComic(on: .books)
        )
        XCTAssertEqual(imported.sourceFormat, .pdf)
        XCTAssertEqual(LibraryShelfKind(sourceFormat: imported.sourceFormat.rawValue), .books)
        XCTAssertEqual(try comicTestSnapshot(source), sourceBefore)

        let copy = try LibraryPaths.bookURL(fileName: imported.localFileName, rootDirectoryURL: root)
        try setComicTestModificationTime(copy, seconds: 1_700_000_100, nanoseconds: 987_654_321)
        let copyBefore = try comicTestSnapshot(copy)

        let spinePages = await SpineCache.pages(copy)
        XCTAssertEqual(spinePages, 2)
        try await openAndCloseInPDFReader(shelfTestRecord(imported), root: root)

        XCTAssertEqual(try comicTestSnapshot(source), sourceBefore)
        XCTAssertEqual(try comicTestSnapshot(copy), copyBefore)
    }

    /// A PDF imported on 漫画 (read as a comic), its pages drawn as the comic
    /// reader draws them, then closed.
    func testComicPDFImportOpenAndCloseKeepSourceAndCopyUnchangedToTheNanosecond() async throws {
        let root = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let source = root.appendingPathComponent("scan.pdf")
        try writeShelfTestPDF(to: source)
        try setComicTestModificationTime(source, seconds: 1_700_000_200, nanoseconds: 222_333_444)
        let sourceBefore = try comicTestSnapshot(source)

        let imported = try await EPUBImportService(rootDirectoryURL: root).importBook(
            from: source,
            existingFingerprints: [],
            asComic: LibraryShelfPolicy.importsAsComic(on: .comics)
        )
        XCTAssertEqual(imported.sourceFormat, .comic)
        XCTAssertEqual(LibraryShelfKind(sourceFormat: imported.sourceFormat.rawValue), .comics)
        XCTAssertTrue(imported.localFileName.hasSuffix(".pdf"))
        XCTAssertEqual(try comicTestSnapshot(source), sourceBefore)

        let copy = try LibraryPaths.bookURL(fileName: imported.localFileName, rootDirectoryURL: root)
        try setComicTestModificationTime(copy, seconds: 1_700_000_300, nanoseconds: 555_666_777)
        let copyBefore = try comicTestSnapshot(copy)

        try await openAndCloseAsComic(shelfTestRecord(imported), root: root)

        XCTAssertEqual(try comicTestSnapshot(source), sourceBefore)
        XCTAssertEqual(try comicTestSnapshot(copy), copyBefore)
    }

    /// 按漫画阅读 switched on and off again: only the record changes; the
    /// PDF opens both ways and stays exactly as it was.
    func testPDFSwitchedToComicAndBackOpensBothWaysWithTheCopyUnchangedToTheNanosecond() async throws {
        let root = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let source = root.appendingPathComponent("switch.pdf")
        try writeShelfTestPDF(to: source)

        let imported = try await EPUBImportService(rootDirectoryURL: root)
            .importBook(from: source, existingFingerprints: [])
        let record = shelfTestRecord(imported)
        let fileName = record.localFileName
        let copy = try LibraryPaths.bookURL(fileName: fileName, rootDirectoryURL: root)
        try setComicTestModificationTime(copy, seconds: 1_700_000_400, nanoseconds: 13_579_246)
        let copyBefore = try comicTestSnapshot(copy)

        try await openAndCloseInPDFReader(record, root: root)
        XCTAssertEqual(try comicTestSnapshot(copy), copyBefore)

        // 按漫画阅读 on: the book moves to 漫画.
        let beforeComic = record.sourceFormat
        record.format = .comic
        XCTAssertEqual(LibraryShelfKind(sourceFormat: record.sourceFormat), .comics)
        XCTAssertEqual(LibraryShelfPolicy.moveNotice(from: beforeComic, to: record.sourceFormat), "已移到漫画")
        XCTAssertEqual(record.localFileName, fileName)
        try await openAndCloseAsComic(record, root: root)
        XCTAssertEqual(try comicTestSnapshot(copy), copyBefore)

        // And off again: back to 书籍.
        let beforeBook = record.sourceFormat
        record.format = .pdf
        XCTAssertEqual(LibraryShelfKind(sourceFormat: record.sourceFormat), .books)
        XCTAssertEqual(LibraryShelfPolicy.moveNotice(from: beforeBook, to: record.sourceFormat), "已移到小说")
        XCTAssertEqual(record.localFileName, fileName)
        try await openAndCloseInPDFReader(record, root: root)
        XCTAssertEqual(try comicTestSnapshot(copy), copyBefore)
    }

    // MARK: Helpers

    private func writeShelfTestPDF(to url: URL) throws {
        try UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 320, height: 480)).pdfData { context in
            for index in 1 ... 2 {
                context.beginPage()
                NSString(string: "Shelf test page \(index)")
                    .draw(at: CGPoint(x: 24, y: 44), withAttributes: [
                        .font: UIFont.systemFont(ofSize: 20),
                    ])
            }
        }.write(to: url)
    }

    func testExternalPDFTitleAndImmutableOpen() async throws {
        guard let path = ProcessInfo.processInfo.environment["JERREADER_LAYOUT_PDF_PATH"], !path.isEmpty else {
            throw XCTSkip("Requires the local test PDF")
        }
        let source = URL(fileURLWithPath: path)
        let sourceBefore = try comicTestSnapshot(source)
        defer { XCTAssertEqual(try? comicTestSnapshot(source), sourceBefore) }
        let root = try makeComicTestRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let book = try await EPUBImportService(rootDirectoryURL: root).importBook(
            from: source, existingFingerprints: [], asComic: false
        )
        XCTAssertEqual(book.sourceFormat, .pdf)
        XCTAssertEqual(book.title, "現代世界の諸相 Vol.6")
        let stored = try LibraryPaths.bookURL(fileName: book.localFileName, rootDirectoryURL: root)
        let before = try comicTestSnapshot(stored)
        XCTAssertEqual(sourceBefore.sha256, before.sha256)
        let sourcePages = try XCTUnwrap(PDFDocument(url: source)?.pageCount)
        XCTAssertEqual(sourcePages, 94)
        let pdf = try XCTUnwrap(PDFDocument(url: stored))
        let contents = try XCTUnwrap(pdf.page(at: 0))
        XCTAssertTrue(PDFTextLayerHitResolver(page: contents).isUsable)
        // The sidebar/footer text is present but the body is missing from
        // PDFKit's map. The footer on page 90 previously trapped in getWordRange.
        for (number, x, y) in [(6, 0.43, 0.68), (8, 0.47, 0.53), (90, 0.44, 0.95)] {
            let page = try XCTUnwrap(pdf.page(at: number - 1))
            let box = page.bounds(for: .cropBox)
            let layer = PDFTextLayerHitResolver(page: page)
            let tap = CGPoint(x: box.minX + box.width * CGFloat(x),
                              y: box.maxY - box.height * CGFloat(y))
            XCTAssertFalse(layer.isUsable, "Page \(number) needs local recognition")
            XCTAssertNil(layer.hit(at: tap, tolerance: CGSize(width: 22, height: 22)))
        }
        try await openAndCloseInPDFReader(shelfTestRecord(book), root: root, expectedPages: sourcePages)
        XCTAssertEqual(try comicTestSnapshot(stored), before)
    }

    private func shelfTestRecord(_ imported: ImportedBook) -> BookRecord {
        BookRecord(
            title: imported.title,
            author: imported.author,
            language: imported.language,
            sourceFormat: imported.sourceFormat.rawValue,
            localFileName: imported.localFileName,
            coverFileName: imported.coverFileName,
            fileFingerprint: imported.fileFingerprint
        )
    }

    /// What the PDF reader does: open the publication, show it, close.
    private func openAndCloseInPDFReader(
        _ record: BookRecord,
        root: URL,
        expectedPages: Int = 2,
        file: StaticString = #filePath,
        line: UInt = #line
    ) async throws {
        let service = EPUBPublicationService(rootDirectoryURL: root)
        let publication = try await service.open(book: record)
        var controller: PDFReaderViewController? = try PDFReaderViewController(
            publication: publication,
            initialLocation: nil,
            theme: .coolGray,
            bookLanguage: nil
        )
        controller?.loadViewIfNeeded()
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 390, height: 844))
        window.rootViewController = controller
        window.makeKeyAndVisible()

        var pageCount = 0
        for _ in 0 ..< 80 {
            pageCount = controller?.view.flatMap(firstPDFView)?.document?.pageCount ?? 0
            if pageCount > 0 {
                break
            }
            try await Task.sleep(for: .milliseconds(25))
        }
        XCTAssertEqual(pageCount, expectedPages, "PDF reader pages", file: file, line: line)

        window.rootViewController = nil
        window.isHidden = true
        controller = nil
        service.reassertBookFileMetadata()
        publication.close()
        service.finishBookFileAccess()
    }

    /// What the comic reader does with a PDF: open the publication, draw
    /// every page from the library copy, close.
    private func openAndCloseAsComic(
        _ record: BookRecord,
        root: URL,
        file: StaticString = #filePath,
        line: UInt = #line
    ) async throws {
        let service = EPUBPublicationService(rootDirectoryURL: root)
        let publication = try await service.open(book: record)
        XCTAssertEqual(publication.readingOrder.count, 1, file: file, line: line)
        let url = try LibraryPaths.bookURL(fileName: record.localFileName, rootDirectoryURL: root)
        let document = try XCTUnwrap(CGPDFDocument(url as CFURL), file: file, line: line)
        let source = ComicPDFPageSource(url: url, pageCount: document.numberOfPages)
        XCTAssertEqual(source.pageCount, 2, "comic pages", file: file, line: line)
        for index in 0 ..< source.pageCount {
            let image = await source.image(at: index)
            XCTAssertNotNil(image, "comic page \(index)", file: file, line: line)
        }
        service.reassertBookFileMetadata()
        publication.close()
        service.finishBookFileAccess()
    }
}

private struct ComicTestImage {
    let path: String
    let data: Data
}

private struct ComicTestSnapshot: Equatable {
    let sha256: String
    let seconds: Int
    let nanoseconds: Int
}

private func makeComicTestRoot() throws -> URL {
    let root = FileManager.default.temporaryDirectory
        .appendingPathComponent("comic-epub-\(UUID().uuidString)", isDirectory: true)
    try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    return root
}

/// A small PNG whose bytes differ for every index.
@MainActor
private func comicTestPNG(_ index: Int) -> Data {
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    let renderer = UIGraphicsImageRenderer(size: CGSize(width: 12, height: 18), format: format)
    return renderer.pngData { context in
        UIColor(
            hue: CGFloat(index % 24) / 24,
            saturation: 0.85,
            brightness: max(0.95 - CGFloat(index / 24) * 0.2, 0.2),
            alpha: 1
        ).setFill()
        context.fill(CGRect(x: 0, y: 0, width: 12, height: 18))
        UIColor.black.setFill()
        context.fill(CGRect(x: index % 12, y: (index / 12) % 18, width: 1, height: 1))
    }
}

private func comicTestSHA256(_ data: Data) -> String {
    SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
}

/// An EPUB of the given spine document bodies, with the pictures beside them.
@discardableResult
private func writeComicTestEPUB(
    to url: URL,
    documents: [String],
    images: [ComicTestImage],
    fixedLayout: Bool = true
) async throws -> URL {
    let identifier = "urn:uuid:\(UUID().uuidString.lowercased())"
    var manifest = [#"<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>"#]
    var spine: [String] = []
    var files: [(path: String, data: Data, compressed: Bool)] = [
        ("mimetype", Data("application/epub+zip".utf8), false),
        ("META-INF/container.xml", Data("""
        <?xml version="1.0" encoding="UTF-8"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
        </container>
        """.utf8), true),
        ("OEBPS/nav.xhtml", Data("""
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
          <head><title>Contents</title></head>
          <body><nav epub:type="toc"><ol><li><a href="page-1.xhtml">Start</a></li></ol></nav></body>
        </html>
        """.utf8), true),
    ]
    for (index, body) in documents.enumerated() {
        let name = "page-\(index + 1).xhtml"
        manifest.append(#"<item id="page\#(index + 1)" href="\#(name)" media-type="application/xhtml+xml"/>"#)
        spine.append(#"<itemref idref="page\#(index + 1)"/>"#)
        files.append(("OEBPS/\(name)", Data("""
        <?xml version="1.0" encoding="UTF-8"?>
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xmlns:xlink="http://www.w3.org/1999/xlink">
          <head><meta charset="utf-8"/><title>Page \(index + 1)</title></head>
          <body>\(body)</body>
        </html>
        """.utf8), true))
    }
    for (index, image) in images.enumerated() {
        manifest.append(#"<item id="image\#(index + 1)" href="\#(image.path)" media-type="image/png"/>"#)
        files.append(("OEBPS/\(image.path)", image.data, false))
    }
    let layout = fixedLayout ? #"<meta property="rendition:layout">pre-paginated</meta>"# : ""
    files.insert(("OEBPS/content.opf", Data("""
    <?xml version="1.0" encoding="UTF-8"?>
    <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id">
      <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
        <dc:identifier id="book-id">\(identifier)</dc:identifier>
        <dc:title>Comic Test</dc:title>
        <dc:language>en</dc:language>
        <meta property="dcterms:modified">2026-12-02T00:00:00Z</meta>
        \(layout)
      </metadata>
      <manifest>
        \(manifest.joined(separator: "\n    "))
      </manifest>
      <spine>
        \(spine.joined(separator: "\n    "))
      </spine>
    </package>
    """.utf8), true), at: 2)

    let archive = try await Archive(url: url, accessMode: .create)
    for file in files {
        let data = file.data
        try await archive.addEntry(
            with: file.path,
            type: .file,
            uncompressedSize: Int64(data.count),
            compressionMethod: file.compressed ? .deflate : .none
        ) { position, size in
            let start = min(max(Int(position), 0), data.count)
            let end = min(start + size, data.count)
            return data.subdata(in: start ..< end)
        }
    }
    return url
}

/// The SHA-256 of every page the comic reader shows, read through Readium
/// the way the reader opens the book, then closed again.
@MainActor
private func comicTestPageFingerprints(_ imported: ImportedBook, root: URL) async throws -> [String] {
    let record = BookRecord(
        title: imported.title,
        author: imported.author,
        sourceFormat: imported.sourceFormat.rawValue,
        localFileName: imported.localFileName,
        fileFingerprint: imported.fileFingerprint
    )
    let service = EPUBPublicationService(rootDirectoryURL: root)
    let publication = try await service.open(book: record)
    var fingerprints: [String] = []
    for link in publication.readingOrder {
        let data = await ComicEPUBInspector.data(of: publication, link: link)
        fingerprints.append(comicTestSHA256(try XCTUnwrap(data)))
    }
    service.reassertBookFileMetadata()
    publication.close()
    service.finishBookFileAccess()
    return fingerprints
}

/// The EPUB as Readium opens it: every spine document, every picture there.
@MainActor
private func assertReadiumShowsAllPictures(
    _ imported: ImportedBook,
    root: URL,
    documents: Int,
    images: [ComicTestImage],
    file: StaticString = #filePath,
    line: UInt = #line
) async throws {
    let record = BookRecord(
        title: imported.title,
        author: imported.author,
        sourceFormat: imported.sourceFormat.rawValue,
        localFileName: imported.localFileName,
        fileFingerprint: imported.fileFingerprint
    )
    let service = EPUBPublicationService(rootDirectoryURL: root)
    let publication = try await service.open(book: record)
    XCTAssertEqual(publication.readingOrder.count, documents, file: file, line: line)
    for image in images {
        let url = try XCTUnwrap(AnyURL(string: "OEBPS/\(image.path)"), file: file, line: line)
        let read = await ComicEPUBInspector.data(of: publication, at: url)
        let data = try XCTUnwrap(read, image.path, file: file, line: line)
        XCTAssertEqual(data, image.data, image.path, file: file, line: line)
    }
    publication.close()
    service.finishBookFileAccess()
}

private func assertNoLibraryFiles(
    in root: URL,
    _ label: String,
    file: StaticString = #filePath,
    line: UInt = #line
) throws {
    let directories = try LibraryPaths.prepareDirectories(rootDirectoryURL: root)
    let staging = try LibraryPaths.stagingDirectory(rootDirectoryURL: root)
    for directory in [directories.books, directories.covers, staging] {
        XCTAssertEqual(
            try FileManager.default.contentsOfDirectory(atPath: directory.path),
            [],
            "\(label): \(directory.lastPathComponent)",
            file: file,
            line: line
        )
    }
}

private func setComicTestModificationTime(_ url: URL, seconds: Int, nanoseconds: Int) throws {
    let times = [timespec(tv_sec: 0, tv_nsec: Int(UTIME_OMIT)), timespec(tv_sec: seconds, tv_nsec: nanoseconds)]
    let status = url.withUnsafeFileSystemRepresentation { path in
        guard let path else { return Int32(-1) }
        return times.withUnsafeBufferPointer { Darwin.utimensat(AT_FDCWD, path, $0.baseAddress, 0) }
    }
    guard status == 0 else { throw POSIXError(.EIO) }
}

private func comicTestSnapshot(_ url: URL) throws -> ComicTestSnapshot {
    var value = stat()
    let status = url.withUnsafeFileSystemRepresentation { path in
        guard let path else { return Int32(-1) }
        return Darwin.lstat(path, &value)
    }
    guard status == 0 else { throw POSIXError(.EIO) }
    return ComicTestSnapshot(
        sha256: comicTestSHA256(try Data(contentsOf: url)),
        seconds: value.st_mtimespec.tv_sec,
        nanoseconds: value.st_mtimespec.tv_nsec
    )
}


private struct OneGlyphReader: MangaTextRecognizer {
    let readsVerticalText = true
    func transcript(of image: CGImage, language: MangaTextLanguage) async -> String? {
        image.width < image.height ? "字" : nil
    }
}

@MainActor
final class ComicBoxTests: XCTestCase {
    func testFadedCaptionRestoresShadesOnlyInsideTheCrop() throws {
        var source = MangaGrayImage(width: 12, height: 24, fill: 213)
        source.pixels.replaceSubrange(0..<12, with: repeatElement(UInt8(129), count: 12))
        source.pixels[12] = 168
        let result = try XCTUnwrap(MangaTextCrops.fadedCaption(source))
        XCTAssertEqual(result.width, 24)
        XCTAssertEqual(result.height, 36)
        XCTAssertEqual(result.pixels[6 * 24 + 6], 0)
        XCTAssertEqual(result.pixels[7 * 24 + 6], 127)
        XCTAssertEqual(result.pixels.filter { $0 < 255 }.count, 13)
        XCTAssertNil(MangaTextCrops.fadedCaption(MangaGrayImage(width: 20, height: 20, fill: 210)))
        source.pixels.replaceSubrange(13..<288, with: repeatElement(UInt8(255), count: 275))
        XCTAssertNil(MangaTextCrops.fadedCaption(source))
    }

    func testManualBoxWithoutLocatorOnlyReadsItsOwnPixels() async throws {
        let source = try XCTUnwrap(MangaPageTextReader.cgImage(from: MangaGrayImage(width: 600, height: 400, fill: 255)))
        let reader = MangaPageTextReader(bookLanguage: "ja", recognizer: OneGlyphReader())
        await reader.prepare(page: 0, image: source)
        let rect = CGRect(x: 0.9, y: 0.6, width: 0.18, height: 0.5)
        let area = rect.intersection(CGRect(x: 0, y: 0, width: 1, height: 1))
        let location = await reader.locatedBlock(page: 0, in: area)
        XCTAssertNil(location)
        let result = await reader.read(page: 0, in: rect, original: source)
        guard case let .found(block) = result else { return XCTFail("Missed a single character in a manual crop") }
        XCTAssertEqual(block.text, "字")
        XCTAssertEqual(block.bounds, area)
        XCTAssertEqual(block.textBounds, area)
        let empty = await reader.read(page: 0, in: .zero, original: source)
        guard case .nothing = empty else { return XCTFail("Empty selection was read") }
    }

    func testOffPhotoHandlesFitAndMicroMovesAreContinuous() {
        let q = [CGPoint(x: -0.34, y: -0.14), CGPoint(x: 1.1, y: 0),
                 CGPoint(x: 1, y: 1), CGPoint(x: 0, y: 1)]
        for size in [CGSize(width: 320, height: 412), CGSize(width: 720, height: 176)] {
            let rect = PhotoScanFrameGeometry.fitted(photo: CGSize(width: 1280, height: 1707), in: size, points: q)
            for p in q {
                XCTAssertTrue((22...size.width-22).contains(rect.minX + rect.width * p.x))
                XCTAssertTrue((22...size.height-22).contains(rect.minY + rect.height * p.y))
            }
            let moved = PhotoScanFrameGeometry.movedCorner(start: q, corner: 0,
                translation: CGSize(width: 1, height: 0), size: rect.size)
            XCTAssertEqual((moved[0].x - q[0].x) * rect.width, 1, accuracy: 0.001)
            XCTAssertEqual(moved[0].y, q[0].y)
        }
        XCTAssertFalse(PhotoScanFrameGeometry.isAcceptable([q[0], q[2], q[1], q[3]]))
    }

    private func fixtureFolder() throws -> URL {
        guard let path = ProcessInfo.processInfo.environment["JERREADER_BOX_FIXTURES"] else {
            throw XCTSkip("Requires the local paired photo and comic samples")
        }
        return URL(fileURLWithPath: path)
    }

    func testPageEditorOnOriginalPhotos() async throws {
        let urls = try FileManager.default.contentsOfDirectory(at: fixtureFolder(), includingPropertiesForKeys: nil)
            .filter { $0.pathExtension == "jpg" }.sorted { $0.lastPathComponent < $1.lastPathComponent }
        guard urls.count >= 2 else { return XCTFail("Missing real sample pair") }
        let inputs = Array(urls.prefix(2))
        let before = try inputs.map { try Data(contentsOf: $0) }
        let dates = try inputs.map { try $0.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate }
        for preview in [true, false] {
            let original = try await PageDraft().render(inputs[0], next: nil, preview: preview)
            let enhanced = try await PageDraft(scan: true).render(inputs[0], next: nil, preview: preview, reviewed: true)
            XCTAssertEqual(enhanced.width, original.width)
            XCTAssertEqual(enhanced.height, original.height)
        }
        for overlap in [0.0, 0.05, 0.15, -0.05] {
            var recipe = PageDraft()
            recipe.merge = true; recipe.joint = overlap; recipe.swap = overlap < 0; recipe.rise = 0.02
            let preview = try await recipe.render(inputs[0], next: inputs[1], preview: true)
            let export = try await recipe.render(inputs[0], next: inputs[1], preview: false)
            XCTAssertEqual(Double(preview.width)/Double(preview.height), Double(export.width)/Double(export.height), accuracy: 0.008)
        }
        for (i, url) in inputs.enumerated() {
            XCTAssertEqual(try Data(contentsOf: url), before[i])
            XCTAssertEqual(try url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate, dates[i])
        }
        let mesh = PaperBend(width: 720, height: 1080, edge: 0.09, gutter: -0.09, spine: 0.3)
        for i in 0...100 {
            for j in 1...100 {
                let x = Double(i)/100, y = Double(j)/100
                XCTAssertGreaterThan(mesh.point(x,y).y, mesh.point(x,y-0.01).y)
                XCTAssertGreaterThan(mesh.point(y,x).x, mesh.point(y-0.01,x).x)
            }
        }
    }

    func testLocalPhotoFrames() async throws {
        executionTimeAllowance = 900
        let folder = try fixtureFolder()
        let urls = try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)
            .filter { $0.pathExtension == "jpg" }.sorted { $0.lastPathComponent < $1.lastPathComponent }
        XCTAssertEqual(urls.count, 31)
        var records: [(prefix: String, decision: OrientationDecision, alternative: Bool)] = []
        for (i, url) in urls.enumerated() {
            do {
                let rgb = try XCTUnwrap(PhotoScanImageIO.loadRGB(url))
                let g = reviewQuad(rgb, options: ScanOptions())
                let result = await scanPhoto(rgb) { @Sendable plane in
                    await PhotoScanVisionRecognizer().read(plane)
                }
                let orientation = result.orientation.quarters
                XCTAssertTrue((0...3).contains(orientation))
                XCTAssertTrue(g.quad.isConvex)
                let coords = g.quad.corners.map { "\($0.x),\($0.y)" }.joined(separator: " ")
                records.append(("RAW_QUAD \(i+1) \(rgb.width) \(rgb.height) \(coords) \(g.confidence) \(g.suggestAdjust)", result.orientation, g.alternative != nil))
            }
        }
        let vote = PhotoScanBatch.majorityOrientation(votes: records.map {
            (quarters: $0.decision.quarters, confident: $0.decision.confident)
        })
        for row in records {
            let d = row.decision
            var effective = d.quarters
            if let vote, PhotoScanBatch.needsOrientationFallback(confident: d.confident, scores: d.scores,
                                                                  predicted: d.quarters, majority: vote) {
                effective = vote
            }
            print("\(row.prefix) \(effective) raw=\(d.quarters) alt=\(row.alternative)")
        }
    }

    // Compare anonymous counts only. Normalise both platforms identically.
    private func alignment(_ reference: String, _ observed: String) -> String {
        func units(_ text: String) -> [UInt16] {
            Array(text.precomposedStringWithCompatibilityMapping.uppercased().filter { !$0.isWhitespace }.utf16)
        }
        let a = units(reference), b = units(observed)
        var cost = Array(0...b.count), common = [Int](repeating: 0, count: b.count + 1)
        for (i, x) in a.enumerated() {
            let previous = cost, matches = common
            cost[0] = i + 1
            for (j, y) in b.enumerated() {
                cost[j + 1] = min(previous[j + 1] + 1, cost[j] + 1, previous[j] + (x == y ? 0 : 1))
                common[j + 1] = x == y ? matches[j] + 1 : max(matches[j + 1], common[j])
            }
        }
        return "truth=\(a.count) size=\(b.count) edits=\(cost[b.count]) matched=\(common[b.count])"
    }

    /// Local samples only. Compare fresh single-tap recognition with a separate,
    /// cold page scan so the tap cannot seed the page's recognition cache.
    func testLocalBalloonCandidates() async throws {
        let root = try fixtureFolder()
        let manifest = root.appendingPathComponent("targets.json")
        guard FileManager.default.fileExists(atPath: manifest.path) else {
            throw XCTSkip("Requires local short balloon samples")
        }
        let input = try JSONSerialization.jsonObject(with: Data(contentsOf: manifest))
        let pages = try XCTUnwrap(input as? [[[Any]]])
        XCTAssertEqual(pages.map(\.count), [2, 1])
        for (page, targets) in pages.enumerated() {
            let url = root.appendingPathComponent("\(page + 1).jpg")
            let before = try comicTestSnapshot(url)
            let image = try XCTUnwrap(UIImage(contentsOfFile: url.path)?.cgImage)
            let automatic = MangaPageTextReader(bookLanguage: "ja")
            let manual = MangaPageTextReader(bookLanguage: "ja")
            await automatic.prepare(page: page, image: image)
            await manual.prepare(page: page, image: image)
            let result = await automatic.scanForPageTranslation(page: page)
            let scan = ComicPageScanRecord.make(page: page, scan: try XCTUnwrap(result))
            let items = ComicPageTranslationPolicy.items(
                scan.blocks, rightToLeft: true, isNotText: { _ in false }, correction: { _, _ in nil }
            )
            for (index, target) in targets.enumerated() {
                guard target.count == 5 else { return XCTFail("Invalid local balloon target") }
                let point = CGPoint(x: try XCTUnwrap(target[0] as? Double), y: try XCTUnwrap(target[1] as? Double))
                let reference = try XCTUnwrap(target[2] as? String)
                let token = try XCTUnwrap(target[3] as? String)
                let neighbour = try XCTUnwrap(target[4] as? String)
                let matching = scan.blocks.filter { $0.bounds.contains(point) }
                let read = matching.compactMap { $0.block?.text }.joined()
                let kept = items.filter { $0.bounds.contains(point) }.map(\.text).joined()
                var tap = ""
                if case .found(let block) = await manual.read(page: page, at: point) { tap = block.text }
                let mixed = [tap, kept].contains { $0.contains(neighbour) }
                print("BALLOON page=\(page + 1) at=\(index + 1) boxes=\(matching.count) tap=\(tap.contains(token)) raw=\(read.contains(token)) kept=\(kept.contains(token)) mixed=\(mixed) \(alignment(reference, kept))")
                XCTAssertFalse(mixed)
                XCTAssertTrue(tap.contains(token))
                XCTAssertTrue(kept.contains(token))
            }
            XCTAssertEqual(try comicTestSnapshot(url), before)
        }
    }

    func testEnglishBalloonKeepsTheLastLine() async throws {
        let folder = try fixtureFolder()
        let url = folder.appendingPathComponent("english.jpg")
        let before = try comicTestSnapshot(url)
        let data = try Data(contentsOf: folder.appendingPathComponent("english.json"))
        let fields = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [Any])
        XCTAssertEqual(fields.count, 7)
        let v = try fields.prefix(6).map { CGFloat(try XCTUnwrap($0 as? Double)) }
        let image = try XCTUnwrap(UIImage(contentsOfFile: url.path)?.cgImage)
        let reader = MangaPageTextReader(bookLanguage: "en")
        await reader.prepare(page: 0, image: image)
        let tap = await reader.read(page: 0, at: CGPoint(x: v[0], y: v[1]))
        let box = await reader.read(page: 0, in: CGRect(x: v[2], y: v[3], width: v[4], height: v[5]), original: image)
        func letters(_ text: String) -> String { text.uppercased().filter { $0.isLetter || $0.isNumber } }
        let expected = letters(try XCTUnwrap(fields[6] as? String))
        XCTAssertFalse(expected.isEmpty)
        for outcome in [tap, box] {
            guard case .found(let block) = outcome else { return XCTFail("No English balloon") }
            XCTAssertTrue(letters(block.text) == expected, "Missing or extraneous text")
        }
        XCTAssertEqual(try comicTestSnapshot(url), before)
    }

    func testLocalComics() async throws {
        // Local corpus includes both automatic and manual OCR on every point.
        executionTimeAllowance = 420
        let folder = try fixtureFolder()
        let fm = FileManager.default
        let data = try Data(contentsOf: folder.appendingPathComponent("samples.json"))
        let entries = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [[Any]])
        var plans: [(Int, Int, [(Double, Double, String, CGRect, String)])] = []
        for item in entries {
            let points = try XCTUnwrap(item[2] as? [[Any]])
            let targets = try points.map { point in
                let r = try XCTUnwrap(point[3] as? [Double])
                let rect = CGRect(x: r[0], y: r[1], width: r[2] - r[0], height: r[3] - r[1])
                return (try XCTUnwrap(point[0] as? Double), try XCTUnwrap(point[1] as? Double),
                        try XCTUnwrap(point[2] as? String), rect, try XCTUnwrap(point[4] as? String))
            }
            plans.append((try XCTUnwrap(item[0] as? Int), try XCTUnwrap(item[1] as? Int), targets))
        }
        XCTAssertEqual(plans.reduce(0) { $0 + $1.2.count }, 26)
        for id in 0..<3 {
            let url = folder.appendingPathComponent("books/\(id).cbz")
            let root = try makeComicTestRoot()
            defer { try? fm.removeItem(at: root) }
            let source = root.appendingPathComponent("sample.cbz")
            try fm.copyItem(at: url, to: source)
            let before = try comicTestSnapshot(source)
            let importer = EPUBImportService(rootDirectoryURL: root)
            let imported = try await importer.importBook(from: source, existingFingerprints: [])
            let stored = try LibraryPaths.bookURL(fileName: imported.localFileName, rootDirectoryURL: root)
            let storedBefore = try comicTestSnapshot(stored)
            let record = BookRecord(title: imported.title, author: imported.author, language: imported.language,
                sourceFormat: imported.sourceFormat.rawValue, localFileName: imported.localFileName,
                coverFileName: imported.coverFileName, fileFingerprint: imported.fileFingerprint,
                readerDetectedPublicationLayout: imported.comicDirection?.rawValue ?? "")
            let svc = EPUBPublicationService(rootDirectoryURL: root)
            let pub = try await svc.open(book: record)
            do {
                let pages = ComicPublicationImageSource(publication: pub)
                let reader = MangaPageTextReader(bookLanguage: id == 1 ? "en" : "ja")
                for (which, index, points) in plans where which == id {
                    let decoded = await pages.image(at: index - 1)
                    let image = try XCTUnwrap(decoded)
                    await reader.prepare(page: index - 1, image: image)
                    for (n, pt) in points.enumerated() {
                        let t = Date()
                        let outcome = await reader.read(page: index - 1, at: CGPoint(x: pt.0, y: pt.1))
                        var status = "miss"
                        switch outcome {
                        case .found(let block):
                            let value = block.text.precomposedStringWithCompatibilityMapping.uppercased().filter { !$0.isWhitespace }
                            status = "found size=\(value.count) token=\(value.contains(pt.2) ? 1:0) vertical=\(block.isVertical ? 1:0)"
                        case .pageFurniture: status = "furniture"
                        case .unreadable: status = "unreadable"
                        case .nothing: break
                        }
                        print("AUDIT_TAP id=\(id) page=\(index) at=\(n+1) outcome=\(status) ms=\(Int(-t.timeIntervalSinceNow*1000))")
                    }
                    for (n, pt) in points.enumerated() {
                        let start = Date()
                        let outcome = await reader.read(page: index - 1, in: pt.3, original: image)
                        var observed = ""
                        if case .found(let block) = outcome {
                            observed = block.text
                            XCTAssertEqual(block.bounds.minX, pt.3.minX, accuracy: 0.00001)
                            XCTAssertEqual(block.bounds.maxY, pt.3.maxY, accuracy: 0.00001)
                        }
                        let ms = Int(-start.timeIntervalSinceNow * 1000)
                        print("AUDIT_BOX id=\(id) page=\(index) at=\(n+1) \(alignment(pt.4, observed)) ms=\(ms)")
                    }
                }
            }
            pub.close()
            svc.reassertBookFileMetadata()
            svc.finishBookFileAccess()
            XCTAssertEqual(try comicTestSnapshot(source), before)
            XCTAssertEqual(try comicTestSnapshot(stored), storedBefore)
            print("AUDIT_CHECKED id=\(id)")
        }
    }
}

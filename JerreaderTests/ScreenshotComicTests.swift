import CryptoKit
import Foundation
import ImageIO
@preconcurrency import ReadiumShared
import SwiftData
import UIKit
import XCTest
@testable import Jerreader

/// 截图成册 and 竖向条漫 (2.6.0): screenshots become a checked comic of
/// cropped JPEG pages, more can be added without touching the old copy (its
/// position, bookmarks and 这不是字 following their pictures), and the
/// strip's page arithmetic.
@MainActor
final class ScreenshotComicTests: XCTestCase {
    // MARK: Writing a comic

    func testScreenshotsBecomeACheckedComicOfCroppedJPEGPages() async throws {
        let root = try makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let service = EPUBImportService(rootDirectoryURL: root)

        // Four screenshots of different pages, a black one (an app that
        // forbids screenshots) and the second one again.
        var files = (0 ..< 4).map { screenshotPNG($0) }
        files.append(solidPNG(.black))
        files.append(files[1])
        let pictures = try preparePictures(files, in: root)
        let batch = ScreenshotComicRules.analyzeBatch(pictures.map(\.signature))
        XCTAssertEqual(batch.items[4].blank, .black)
        XCTAssertFalse(batch.items[4].kept, "黑屏 is left out by default")
        XCTAssertEqual(batch.items[5].duplicate, .identical)
        XCTAssertEqual(batch.items[5].duplicateOf, 1)
        XCTAssertFalse(batch.items[5].kept)
        XCTAssertTrue(batch.items[0 ..< 4].allSatisfy(\.kept))

        // What the confirmation page sends on: the kept ones.
        let chosen = pictures.indices.filter { batch.items[$0].kept }.map { pictures[$0] }
        let expectedBoxes = chosen.map { ScreenshotBox.full(width: $0.pixelWidth, height: $0.pixelHeight) }
        XCTAssertTrue(expectedBoxes.allSatisfy { !$0.isEmpty })
        let result = try await service.writeScreenshotComic(
            chosen,
            webtoon: false,
            title: "截图漫画 2026-12-05",
            language: "ja",
            direction: .rightToLeft
        )
        XCTAssertNil(result.plan)
        XCTAssertEqual(result.addedPages, 4)
        XCTAssertTrue(result.archive.localFileName.hasSuffix(".cbz"))
        XCTAssertNotNil(result.archive.coverFileName)

        let pages = try await pageData(result.archive.localFileName, root: root)
        XCTAssertEqual(pages.count, 4)
        for (index, page) in pages.enumerated() {
            XCTAssertEqual(Array(page.prefix(3)), [0xFF, 0xD8, 0xFF], "Page \(index) is a JPEG")
            let size = try XCTUnwrap(pixelSize(page))
            XCTAssertEqual(Int(size.width), expectedBoxes[index].width, "Page \(index) keeps the full image width")
            XCTAssertEqual(Int(size.height), expectedBoxes[index].height)
        }
        XCTAssertEqual(result.archive.pageFingerprints, pages.map(sha256))

        // What is kept beside the book: each page's hash and fingerprint, losslessly.
        XCTAssertFalse(result.record.webtoon)
        XCTAssertEqual(result.record.pages.map(\.sha256), result.archive.pageFingerprints)
        let decoded = try JSONDecoder().decode(
            ScreenshotComicRecord.self,
            from: JSONEncoder().encode(result.record)
        )
        XCTAssertEqual(decoded, result.record)
        let stored = decoded.pages.compactMap(\.fingerprint.fingerprint)
        let analyzed = chosen.indices.map { ScreenshotComicRules.fingerprint(chosen[$0].signature, box: expectedBoxes[$0]) }
        XCTAssertEqual(stored, analyzed)
    }

    func testCancellingTheWriteLeavesNothingBehind() async throws {
        let root = try makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let service = EPUBImportService(rootDirectoryURL: root)
        let pictures = try preparePictures((0 ..< 3).map { screenshotPNG($0 + 10) }, in: root)
        let task = Task {
            try await service.writeScreenshotComic(pictures, webtoon: false, title: "T", language: "ja", direction: .rightToLeft)
        }
        task.cancel()
        do {
            _ = try await task.value
            XCTFail("Expected the cancelled write to stop")
        } catch {
            XCTAssertTrue(error is CancellationError, "\(error)")
        }
        let directories = try LibraryPaths.prepareDirectories(rootDirectoryURL: root)
        let staging = try LibraryPaths.stagingDirectory(rootDirectoryURL: root)
        for directory in [directories.books, directories.covers, staging] {
            XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: directory.path), [], directory.lastPathComponent)
        }
    }

    // MARK: Adding to a comic

    func testAddingAfterTheCurrentPageMovesPositionBookmarksAndStateWithTheirPictures() async throws {
        let root = try makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let service = EPUBImportService(rootDirectoryURL: root)
        let states = ComicBookStateStore(rootDirectoryURL: root)
        let store = ScreenshotComicStore(rootDirectoryURL: root)
        let container = try ModelContainer(
            for: BookRecord.self,
            ReadingBookmarkRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
        let context = container.mainContext

        let first = try preparePictures((0 ..< 3).map { screenshotPNG($0 + 20) }, in: root)
        let made = try await service.writeScreenshotComic(
            first,
            webtoon: false,
            title: "追加测试",
            language: "ja",
            direction: .rightToLeft
        )
        let book = try ScreenshotComicLibrary.insertNewBook(
            made,
            title: "追加测试",
            language: "ja",
            direction: .rightToLeft,
            in: context,
            store: store
        )
        XCTAssertTrue(book.isScreenshotComic)
        XCTAssertEqual(book.format, .comic)
        XCTAssertEqual(book.readerDetectedPublicationLayout, ComicReadingDirection.rightToLeft.rawValue)
        XCTAssertEqual(store.record(for: book.id), made.record)

        // Read up to page 2, bookmarks on pages 1 and 3, 这不是字 on page 3.
        let oldLocators = made.archive.pageLocatorJSON
        book.lastReadLocatorJSON = oldLocators[1]
        for page in [0, 2] {
            context.insert(ReadingBookmarkRecord(
                bookmarkKey: "old-\(page)",
                bookID: book.id,
                bookTitle: book.title,
                locatorJSON: oldLocators[page],
                chapterTitle: "第 \(page + 1) / 3 页",
                progress: Double(page) / 2
            ))
        }
        try context.save()
        states.update(book.id) { state in
            state.notText["2"] = [ComicUnitRect(CGRect(x: 0.1, y: 0.1, width: 0.2, height: 0.2))]
        }
        let oldFileName = book.localFileName
        let oldURL = try LibraryPaths.bookURL(fileName: oldFileName, rootDirectoryURL: root)
        let oldBefore = try snapshot(oldURL)
        let oldPages = try await pageData(oldFileName, root: root)

        // What 追加 reads of the book changes nothing in it.
        let target = try await service.screenshotComicAppendTarget(
            localFileName: oldFileName,
            record: store.record(for: book.id)
        )
        XCTAssertEqual(target.pageCount, 3)
        XCTAssertFalse(target.webtoon)
        XCTAssertEqual(target.pageHashes, made.archive.pageFingerprints)
        XCTAssertEqual(target.pageFingerprints, made.record.pages.compactMap(\.fingerprint.fingerprint))
        XCTAssertEqual(
            ComicPageRemap.oldPageIndex(locatorJSON: oldLocators[1], oldHrefs: target.pageHrefs),
            1,
            "插到当前页之后 knows the page being read"
        )
        XCTAssertEqual(try snapshot(oldURL), oldBefore)

        // Without a kept record, the fingerprints are worked out from the pages.
        let recomputed = try await service.screenshotComicAppendTarget(localFileName: oldFileName, record: nil)
        XCTAssertEqual(recomputed.pageFingerprints.count, 3)
        XCTAssertEqual(try snapshot(oldURL), oldBefore)

        // Two new screenshots, after page 2.
        let added = try preparePictures((0 ..< 2).map { screenshotPNG($0 + 30) }, in: root)
        // A file in place of the record directory forces a real atomic-save failure.
        // The old book must survive and the rejected replacement must be discarded.
        let blocked = root.appendingPathComponent("blocked-store")
        try Data([1]).write(to: blocked)
        let failingStore = ScreenshotComicStore(rootDirectoryURL: blocked)
        let rejected = try await service.writeScreenshotComic(
            added, webtoon: false, title: book.title, language: book.language,
            direction: .rightToLeft, appendingTo: target, insertAt: 2
        )
        let rejectedPlan = try XCTUnwrap(rejected.plan)
        let rejectedURL = try LibraryPaths.bookURL(fileName: rejectedPlan.newLocalFileName, rootDirectoryURL: root)
        XCTAssertTrue(FileManager.default.fileExists(atPath: rejectedURL.path))
        do {
            _ = try await ScreenshotComicLibrary.switchToNewCopy(
                rejected, plan: rejectedPlan, bookID: book.id, in: context,
                importer: service, states: states, store: failingStore
            )
            XCTFail("Expected a record write failure")
        } catch is ScreenshotComicSwitchError {}
        XCTAssertFalse(FileManager.default.fileExists(atPath: rejectedURL.path))
        XCTAssertEqual(try context.fetchCount(FetchDescriptor<BookRecord>()), 1)
        XCTAssertEqual(book.localFileName, oldFileName)
        XCTAssertEqual(book.lastReadLocatorJSON, oldLocators[1])
        XCTAssertEqual(store.record(for: book.id), made.record)
        XCTAssertEqual(try snapshot(oldURL), oldBefore)
        let unchanged = try await pageData(oldFileName, root: root)
        XCTAssertEqual(unchanged, oldPages)

        // Retry the identical edit with the writable store.
        let result = try await service.writeScreenshotComic(
            added,
            webtoon: false,
            title: book.title,
            language: book.language,
            direction: .rightToLeft,
            appendingTo: target,
            insertAt: 2
        )
        let plan = try XCTUnwrap(result.plan)
        XCTAssertEqual(result.addedPages, 2)
        XCTAssertNil(result.archive.coverFileName, "The book keeps its cover")
        XCTAssertEqual(plan.oldLocalFileName, oldFileName)
        XCTAssertEqual(plan.pageMapping, [0, 1, 4])
        XCTAssertEqual(try snapshot(oldURL), oldBefore, "The old copy is never written to")

        let newPages = try await pageData(plan.newLocalFileName, root: root)
        XCTAssertEqual(newPages.count, 5)
        XCTAssertEqual([newPages[0], newPages[1], newPages[4]], oldPages, "Old pages keep their bytes")
        XCTAssertEqual(result.record.pages.count, 5)
        XCTAssertEqual(result.record.pages.map(\.sha256), newPages.map(sha256))

        let outcome = try await ScreenshotComicLibrary.switchToNewCopy(
            result,
            plan: plan,
            bookID: book.id,
            in: context,
            importer: service,
            states: states,
            store: store
        )
        guard case let .appended(switched, addedPages, totalPages, stateSaved) = outcome else {
            return XCTFail("Expected pages added, got \(outcome)")
        }
        XCTAssertEqual(switched.id, book.id)
        XCTAssertEqual(addedPages, 2)
        XCTAssertEqual(totalPages, 5)
        XCTAssertTrue(stateSaved)
        XCTAssertEqual(book.localFileName, plan.newLocalFileName)
        XCTAssertEqual(book.lastReadLocatorJSON, plan.newPageLocatorJSON[1])
        let bookmarks = try context.fetch(FetchDescriptor<ReadingBookmarkRecord>()).sorted { $0.progress < $1.progress }
        XCTAssertEqual(bookmarks.map(\.locatorJSON), [plan.newPageLocatorJSON[0], plan.newPageLocatorJSON[4]])
        XCTAssertEqual(states.state(for: book.id).notText.keys.sorted(), ["4"])
        XCTAssertEqual(store.record(for: book.id), result.record)
        XCTAssertFalse(FileManager.default.fileExists(atPath: oldURL.path), "The old copy goes once the book moved")
        let booksDirectory = try LibraryPaths.prepareDirectories(rootDirectoryURL: root).books
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: booksDirectory.path), [plan.newLocalFileName])

        // Pictures that are all already in the book add nothing.
        let again = try await service.screenshotComicAppendTarget(
            localFileName: book.localFileName,
            record: store.record(for: book.id)
        )
        let repeatBatch = ScreenshotComicRules.analyzeBatch(
            added.map(\.signature),
            existing: again.pageFingerprints,
            knownBands: again.bands
        )
        XCTAssertEqual(repeatBatch.items.map(\.duplicate), [.identical, .identical])
        XCTAssertEqual(repeatBatch.items.map(\.duplicateOfExisting), [2, 3])
    }

    func testAStripKeepsItsPagesWhenMoreScreenshotsAreAdded() async throws {
        let root = try makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let service = EPUBImportService(rootDirectoryURL: root)

        // Four screenshots scrolling down one long page, a quarter overlapping.
        let first = try preparePictures([0, 500, 1_000, 1_500].map { stripScreenshotPNG(offset: $0, index: $0 / 500) }, in: root)
        let made = try await service.writeScreenshotComic(
            first,
            webtoon: true,
            title: "条漫",
            language: "ja",
            direction: .webtoon
        )
        XCTAssertTrue(made.record.webtoon)
        let oldPages = try await pageData(made.archive.localFileName, root: root)
        XCTAssertFalse(oldPages.isEmpty)
        XCTAssertEqual(made.addedPages, oldPages.count)
        XCTAssertEqual(made.record.pages.count, oldPages.count)
        let widths = Set(try oldPages.map { try XCTUnwrap(pixelSize($0)).width })
        XCTAssertEqual(widths.count, 1, "A strip's pages are all as wide")

        let record = made.record
        let target = try await service.screenshotComicAppendTarget(localFileName: made.archive.localFileName, record: record)
        XCTAssertTrue(target.webtoon)
        let more = try preparePictures([2_000, 2_260].map { stripScreenshotPNG(offset: $0, index: $0 / 500 + 1) }, in: root)
        let result = try await service.writeScreenshotComic(
            more,
            webtoon: true,
            title: "条漫",
            language: "ja",
            direction: .webtoon,
            appendingTo: target
        )
        let plan = try XCTUnwrap(result.plan)
        XCTAssertEqual(plan.pageMapping, (0 ..< oldPages.count).map { Int?($0) }, "New pages go after the old ones by default")
        let newPages = try await pageData(plan.newLocalFileName, root: root)
        XCTAssertGreaterThan(newPages.count, oldPages.count)
        XCTAssertEqual(Array(newPages.prefix(oldPages.count)), oldPages)
        XCTAssertEqual(result.addedPages, newPages.count - oldPages.count)
        XCTAssertTrue(result.record.webtoon)
        XCTAssertEqual(result.record.pages.count, newPages.count)
    }

    // MARK: What is kept

    func testTheRecordStoreKeepsOneFilePerBookOutsideTheBook() throws {
        let root = try makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let store = ScreenshotComicStore(rootDirectoryURL: root)
        let bookID = UUID()
        let print = ScreenshotFingerprint(
            horizontal: 0xFFFF_0000_1234_ABCD,
            vertical: 1,
            thumbWidth: 2,
            thumbHeight: 2,
            thumb: [0, 128, 255, 7]
        )
        let record = ScreenshotComicRecord(
            webtoon: true,
            bands: [ScreenshotSizeBands(width: 1_179, height: 2_556, bands: ScreenshotBands(top: 160, bottom: 250))],
            pages: [("ab", print)]
        )
        XCTAssertEqual(record.pages[0].fingerprint.fingerprint, print)
        XCTAssertEqual(record.sizeBands.first?.bands, ScreenshotBands(top: 160, bottom: 250))
        XCTAssertNil(store.record(for: bookID))
        XCTAssertTrue(store.save(record, for: bookID))
        XCTAssertEqual(store.record(for: bookID), record)
        let file = root.appendingPathComponent(ScreenshotComicStore.directoryName, isDirectory: true)
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: file.path).count, 1)
        store.remove(bookID)
        XCTAssertNil(store.record(for: bookID))

        let merged = ScreenshotComicRecord.merged(
            [
                ScreenshotSizeBands(width: 10, height: 20, bands: ScreenshotBands(top: 1, bottom: 1)),
                ScreenshotSizeBands(width: 30, height: 40, bands: ScreenshotBands(top: 2, bottom: 2)),
            ],
            [ScreenshotSizeBands(width: 10, height: 20, bands: ScreenshotBands(top: 3, bottom: 3))]
        )
        XCTAssertEqual(merged.map(\.bands.top), [2, 3])
    }

    func testScreenshotComicsAreMarkedByTheirFingerprint() {
        let marker = ScreenshotComicMarker.newFingerprint()
        XCTAssertTrue(marker.hasPrefix("screenshot-comic:"))
        XCTAssertNotEqual(marker, ScreenshotComicMarker.newFingerprint())
        let comic = BookRecord(title: "a", author: "b", sourceFormat: BookFormat.comic.rawValue, localFileName: "a.cbz", fileFingerprint: marker)
        XCTAssertTrue(comic.isScreenshotComic)
        XCTAssertFalse(ComicRegenerationApplier.canRegenerate(comic), "No original EPUB to rebuild from")
        let other = BookRecord(title: "a", author: "b", sourceFormat: BookFormat.comic.rawValue, localFileName: "b.cbz", fileFingerprint: "abc")
        XCTAssertFalse(other.isScreenshotComic)
        let book = BookRecord(title: "a", author: "b", localFileName: "c.epub", fileFingerprint: ScreenshotComicMarker.newFingerprint())
        XCTAssertFalse(book.isScreenshotComic)

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let date = Date(timeIntervalSince1970: 1_796_436_000) // 2026-12-05 02:00 UTC
        XCTAssertEqual(ScreenshotComicMarker.defaultTitle(on: date, calendar: calendar), "截图漫画 2026-12-05")
    }

    func testCaptureTimesComeFromEXIF() throws {
        let utc = TimeZone(secondsFromGMT: 0)!
        // 2026-12-05 10:10:10 at +09:00 is 01:10:10 UTC.
        let expected: Int64 = 1_796_433_010_000
        XCTAssertEqual(ScreenshotComicPipeline.exifTime("2026:12:05 10:10:10", offset: "+09:00", subsecond: nil, timeZone: utc), expected)
        XCTAssertEqual(ScreenshotComicPipeline.exifTime("2026:12:05 10:10:10", offset: "+09:00", subsecond: "12", timeZone: utc), expected + 120)
        XCTAssertEqual(
            ScreenshotComicPipeline.exifTime("2026:12:05 01:10:10", offset: nil, subsecond: "5", timeZone: utc),
            expected + 500
        )
        XCTAssertNil(ScreenshotComicPipeline.exifTime("not a date", offset: nil, subsecond: nil, timeZone: utc))
        let properties: [CFString: Any] = [
            kCGImagePropertyExifDictionary: [
                kCGImagePropertyExifDateTimeOriginal: "2026:12:05 10:10:10",
                kCGImagePropertyExifOffsetTimeOriginal: "+09:00",
            ] as [CFString: Any],
        ]
        XCTAssertEqual(ScreenshotComicPipeline.captureTime(from: properties, timeZone: utc), expected)
        XCTAssertNil(ScreenshotComicPipeline.captureTime(from: [:], timeZone: utc))
    }

    // MARK: 竖向条漫

    func testTheThirdReadingDirectionIsStoredAsBothAppsSpellIt() throws {
        XCTAssertEqual(ComicReadingDirection.webtoon.rawValue, "comic-webtoon")
        XCTAssertEqual(ComicReadingDirection(rawValue: "comic-webtoon"), .webtoon)
        XCTAssertEqual(ComicReadingDirection.allCases, [.rightToLeft, .leftToRight, .webtoon])
        XCTAssertEqual(ComicReadingDirection.allCases.map(\.shortTitle), ["从右往左", "从左往右", "竖向条漫"])
        XCTAssertTrue(ComicReadingDirection.webtoon.readsBlocksRightToLeft(language: "ja"))
        XCTAssertFalse(ComicReadingDirection.webtoon.readsBlocksRightToLeft(language: "en"))
        XCTAssertTrue(ComicReadingDirection.rightToLeft.readsBlocksRightToLeft(language: "en"))
        XCTAssertFalse(ComicReadingDirection.leftToRight.readsBlocksRightToLeft(language: "ja"))

        // Per book, in the comic's state file, as Android writes it.
        let json = #"{"directionOverride":"comic-webtoon","notText":{},"corrections":{}}"#
        let state = try JSONDecoder().decode(ComicBookState.self, from: Data(json.utf8))
        XCTAssertEqual(state.directionOverride, .webtoon)
        let again = try JSONDecoder().decode(ComicBookState.self, from: JSONEncoder().encode(state))
        XCTAssertEqual(again.directionOverride, .webtoon)
        let unknown = try JSONDecoder().decode(ComicBookState.self, from: Data(#"{"directionOverride":"comic-ttb"}"#.utf8))
        XCTAssertNil(unknown.directionOverride)

        let root = try makeRoot()
        defer { try? FileManager.default.removeItem(at: root) }
        let bookID = UUID()
        let store = ComicBookStateStore(rootDirectoryURL: root)
        XCTAssertTrue(store.update(bookID) { $0.directionOverride = .webtoon }.isSaved)
        XCTAssertEqual(ComicBookStateStore(rootDirectoryURL: root).state(for: bookID).directionOverride, .webtoon)
        XCTAssertTrue(store.update(bookID) { $0.directionOverride = .leftToRight }.isSaved)
        XCTAssertEqual(ComicBookStateStore(rootDirectoryURL: root).state(for: bookID).directionOverride, .leftToRight)

        // A strip's ComicInfo does not claim manga order.
        let info = ComicInfoXML.make(title: "t", author: nil, language: "ja", direction: .webtoon, pageCount: 3)
        XCTAssertTrue(info.contains("<Manga>No</Manga>"), info)
    }

    func testStripPagesStackAtTheScreenWidth() {
        var layout = ComicWebtoonLayout(pageCount: 4)
        // Nothing known yet: every page the typical strip shape.
        XCTAssertEqual(layout.tops(width: 100), [0, 160, 320, 480, 640])
        XCTAssertTrue(layout.setSize(CGSize(width: 800, height: 4_000), at: 0))
        XCTAssertFalse(layout.setSize(CGSize(width: 800, height: 4_001), at: 0), "A rounding difference moves nothing")
        XCTAssertTrue(layout.setSize(CGSize(width: 800, height: 400), at: 2))
        XCTAssertFalse(layout.setSize(.zero, at: 1))
        XCTAssertFalse(layout.setSize(CGSize(width: 1, height: 1), at: 9))
        // Unknown pages take the median known shape (the lower of the two).
        let tops = layout.tops(width: 100)
        XCTAssertEqual(tops, [0, 500, 550, 600, 650])

        XCTAssertEqual(ComicWebtoonLayout.page(containing: -10, tops: tops), 0)
        XCTAssertEqual(ComicWebtoonLayout.page(containing: 499, tops: tops), 0)
        XCTAssertEqual(ComicWebtoonLayout.page(containing: 500, tops: tops), 1)
        XCTAssertEqual(ComicWebtoonLayout.page(containing: 620, tops: tops), 3)
        XCTAssertEqual(ComicWebtoonLayout.page(containing: 9_999, tops: tops), 3)

        // The page at the middle of the screen; the ends always reachable.
        XCTAssertEqual(ComicWebtoonLayout.currentPage(top: 0, viewport: 200, tops: tops), 0)
        XCTAssertEqual(ComicWebtoonLayout.currentPage(top: 400, viewport: 200, tops: tops), 1)
        XCTAssertEqual(ComicWebtoonLayout.currentPage(top: 300, viewport: 200, tops: tops), 0)
        XCTAssertEqual(ComicWebtoonLayout.currentPage(top: 450, viewport: 200, tops: tops), 3, "The bottom of the strip reads as its last page")
        XCTAssertEqual(ComicWebtoonLayout.currentPage(top: 0, viewport: 900, tops: tops), 0, "A strip that fits reads as its first page")

        // Going to a page: a tall page from its top, a short one centred.
        XCTAssertEqual(ComicWebtoonLayout.targetTop(page: 0, viewport: 200, tops: tops), 0)
        XCTAssertEqual(ComicWebtoonLayout.targetTop(page: 1, viewport: 200, tops: tops), 425)
        XCTAssertEqual(ComicWebtoonLayout.targetTop(page: 3, viewport: 200, tops: tops), 450, "Never past the end")
        XCTAssertEqual(ComicWebtoonLayout.targetTop(page: 7, viewport: 200, tops: tops), 450)
        let tallTops: [CGFloat] = [0, 1_000, 2_000]
        XCTAssertEqual(ComicWebtoonLayout.targetTop(page: 1, viewport: 800, tops: tallTops), 1_000)
        XCTAssertEqual(ComicWebtoonLayout.currentPage(top: 1_000, viewport: 800, tops: tallTops), 1)

        // A place on the strip survives a new layout.
        let anchor = ComicWebtoonLayout.anchor(at: 250, tops: tops)
        XCTAssertEqual(anchor, ComicWebtoonLayout.Anchor(page: 0, fraction: 0.5))
        XCTAssertEqual(ComicWebtoonLayout.y(of: anchor, tops: [0, 1_000, 1_100]), 500)

        XCTAssertEqual(ComicWebtoonLayout.loadingOrder(pageCount: 5, from: 2), [2, 3, 4, 1, 0])
        XCTAssertEqual(ComicWebtoonLayout.loadingOrder(pageCount: 3, from: 9), [2, 1, 0])
        XCTAssertEqual(ComicWebtoonLayout.loadingOrder(pageCount: 0, from: 0), [])
    }

    func testComicsOfTallPagesOpenAsStrips() throws {
        let samples = ComicWebtoonDetection.sampleIndices(pageCount: 100)
        XCTAssertEqual(samples.count, 30)
        XCTAssertEqual(samples.first, 0)
        XCTAssertEqual(samples.last, 99)
        XCTAssertEqual(samples, samples.sorted())
        XCTAssertEqual(Set(samples).count, samples.count)
        XCTAssertEqual(samples[1], 3)
        XCTAssertEqual(ComicWebtoonDetection.sampleIndices(pageCount: 12), Array(0 ..< 12))
        XCTAssertEqual(ComicWebtoonDetection.sampleIndices(pageCount: 0), [])

        let tall = CGSize(width: 800, height: 12_000)
        let page = CGSize(width: 800, height: 1_200)
        XCTAssertTrue(ComicWebtoonDetection.isWebtoon([tall, tall, page]))
        XCTAssertFalse(ComicWebtoonDetection.isWebtoon([tall, page, page]))
        XCTAssertFalse(ComicWebtoonDetection.isWebtoon([]))
        XCTAssertFalse(ComicWebtoonDetection.isWebtoon([CGSize(width: 800, height: 2_000)]), "2.5 times as tall is not yet a strip")

        let defaults = try XCTUnwrap(UserDefaults(suiteName: "ScreenshotComicTests.\(UUID().uuidString)"))
        let bookID = UUID()
        XCTAssertNil(ComicWebtoonDetection.cached(bookID: bookID, localFileName: "a.cbz", defaults: defaults))
        ComicWebtoonDetection.remember(true, bookID: bookID, localFileName: "a.cbz", defaults: defaults)
        XCTAssertEqual(ComicWebtoonDetection.cached(bookID: bookID, localFileName: "a.cbz", defaults: defaults), true)
        XCTAssertNil(ComicWebtoonDetection.cached(bookID: bookID, localFileName: "b.cbz", defaults: defaults), "A new copy is judged again")
        ComicWebtoonDetection.remember(false, bookID: bookID, localFileName: "b.cbz", defaults: defaults)
        XCTAssertEqual(ComicWebtoonDetection.cached(bookID: bookID, localFileName: "b.cbz", defaults: defaults), false)
        ComicWebtoonDetection.forget(bookID: bookID, defaults: defaults)
        XCTAssertNil(ComicWebtoonDetection.cached(bookID: bookID, localFileName: "b.cbz", defaults: defaults))
    }

    func testTallPagesAreDecodedByTheirWidth() {
        XCTAssertEqual(ComicImageDecoding.decodedLongSide(width: 1_000, height: 1_500), ComicImageDecoding.displayPixelSide)
        XCTAssertEqual(ComicImageDecoding.decodedLongSide(width: 800, height: 12_000), 12_000)
        XCTAssertEqual(ComicImageDecoding.decodedLongSide(width: 3_200, height: 12_000), 6_000)
        XCTAssertEqual(ComicImageDecoding.decodedLongSide(width: 2_000, height: 40_000), ComicImageDecoding.stripLongSide)
        XCTAssertEqual(ComicImageDecoding.decodedLongSide(width: 12_000, height: 800), 12_000, "Either way round")
        XCTAssertEqual(ComicImageDecoding.decodedLongSide(width: 0, height: 100), ComicImageDecoding.displayPixelSide)
    }

    // MARK: Helpers

    private func makeRoot() throws -> URL {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("screenshot-comic-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        return root
    }

    /// Writes the pictures under `root/pictures` and reads them as the sheet does.
    private func preparePictures(_ files: [Data], in root: URL) throws -> [ScreenshotPreparedPicture] {
        let folder = root.appendingPathComponent("pictures-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return try files.enumerated().map { index, data in
            let name = String(format: "IMG_%04ld.PNG", index + 1)
            let url = folder.appendingPathComponent(name)
            try data.write(to: url)
            return try ScreenshotComicPipeline.prepare(
                ScreenshotSourcePicture(fileURL: url, fileName: name, selectionIndex: index)
            )
        }
    }

    /// Every page's bytes, read through Readium the way the reader opens the book.
    private func pageData(_ localFileName: String, root: URL) async throws -> [Data] {
        let record = BookRecord(
            title: "t",
            author: "a",
            sourceFormat: BookFormat.comic.rawValue,
            localFileName: localFileName,
            fileFingerprint: UUID().uuidString
        )
        let service = EPUBPublicationService(rootDirectoryURL: root)
        let publication = try await service.open(book: record)
        var pages: [Data] = []
        for link in publication.readingOrder {
            let data = await ComicEPUBInspector.data(of: publication, link: link)
            pages.append(try XCTUnwrap(data))
        }
        service.reassertBookFileMetadata()
        publication.close()
        service.finishBookFileAccess()
        return pages
    }

    private func pixelSize(_ data: Data) -> CGSize? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = (properties[kCGImagePropertyPixelWidth] as? NSNumber)?.doubleValue,
              let height = (properties[kCGImagePropertyPixelHeight] as? NSNumber)?.doubleValue
        else { return nil }
        return CGSize(width: width, height: height)
    }

    private func sha256(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    private struct FileSnapshot: Equatable {
        let sha256: String
        let modified: Date?
    }

    /// Read fresh each time (URL resource values may be cached).
    private func snapshot(_ url: URL) throws -> FileSnapshot {
        let attributes = try FileManager.default.attributesOfItem(atPath: url.path)
        return FileSnapshot(sha256: sha256(try Data(contentsOf: url)), modified: attributes[.modificationDate] as? Date)
    }

    private static let screenSize = CGSize(width: 390, height: 844)
    private static let statusBar: CGFloat = 44
    private static let toolbar: CGFloat = 60

    /// A phone screenshot: a status bar whose clock moves, a toolbar, and a
    /// page of `index`'s own panels between them.
    private func screenshotPNG(_ index: Int) -> Data {
        render { cg, size in
            var random = SeededRandom(seed: UInt64(index + 1) * 7_919)
            for _ in 0 ..< 16 {
                let rect = CGRect(
                    x: CGFloat(random.next(10 ... 300)),
                    y: Self.statusBar + CGFloat(random.next(10 ... 640)),
                    width: CGFloat(random.next(20 ... 120)),
                    height: CGFloat(random.next(10 ... 90))
                )
                cg.setFillColor(UIColor(white: CGFloat(random.next(0 ... 60)) / 100, alpha: 1).cgColor)
                cg.fill(rect)
            }
            self.drawBars(cg, size: size, index: index)
        }
    }

    /// A screenshot of one long page (3000 tall) scrolled to `offset`.
    private func stripScreenshotPNG(offset: Int, index: Int) -> Data {
        render { cg, size in
            let window = size.height - Self.statusBar - Self.toolbar
            cg.saveGState()
            cg.clip(to: CGRect(x: 0, y: Self.statusBar, width: size.width, height: window))
            cg.translateBy(x: 0, y: Self.statusBar - CGFloat(offset))
            var random = SeededRandom(seed: 99)
            for _ in 0 ..< 90 {
                let rect = CGRect(
                    x: CGFloat(random.next(0 ... 330)),
                    y: CGFloat(random.next(0 ... 2_980)),
                    width: CGFloat(random.next(20 ... 140)),
                    height: CGFloat(random.next(8 ... 70))
                )
                cg.setFillColor(UIColor(white: CGFloat(random.next(0 ... 70)) / 100, alpha: 1).cgColor)
                cg.fill(rect)
            }
            cg.restoreGState()
            self.drawBars(cg, size: size, index: index)
        }
    }

    private func drawBars(_ cg: CGContext, size: CGSize, index: Int) {
        cg.setFillColor(UIColor(white: 0.92, alpha: 1).cgColor)
        cg.fill(CGRect(x: 0, y: 0, width: size.width, height: Self.statusBar))
        cg.setFillColor(UIColor.black.cgColor)
        cg.fill(CGRect(x: 20 + CGFloat(index % 6) * 7, y: 14, width: 40, height: 16))
        cg.fill(CGRect(x: size.width - 60, y: 16, width: 36, height: 12))
        cg.setFillColor(UIColor(white: 0.85, alpha: 1).cgColor)
        cg.fill(CGRect(x: 0, y: size.height - Self.toolbar, width: size.width, height: Self.toolbar))
        cg.setFillColor(UIColor(white: 0.3, alpha: 1).cgColor)
        for column in 0 ..< 4 {
            cg.fill(CGRect(x: 40 + CGFloat(column) * 90, y: size.height - 42, width: 24, height: 24))
        }
    }

    private func solidPNG(_ color: UIColor) -> Data {
        render { cg, size in
            cg.setFillColor(color.cgColor)
            cg.fill(CGRect(origin: .zero, size: size))
        }
    }

    private func render(_ draw: (CGContext, CGSize) -> Void) -> Data {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let size = Self.screenSize
        return UIGraphicsImageRenderer(size: size, format: format).pngData { context in
            context.cgContext.setFillColor(UIColor.white.cgColor)
            context.cgContext.fill(CGRect(origin: .zero, size: size))
            draw(context.cgContext, size)
        }
    }
}

/// The same numbers every run.
private struct SeededRandom {
    private var state: UInt64

    init(seed: UInt64) {
        state = seed &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
    }

    mutating func next(_ range: ClosedRange<Int>) -> Int {
        state = state &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
        let span = UInt64(range.upperBound - range.lowerBound + 1)
        return range.lowerBound + Int((state >> 33) % span)
    }
}

import Foundation
import ImageIO
import UIKit
import XCTest
@testable import Jerreader

// 拍照导入 (2.10.0) 的设置、云端建议框、成册来源和备份。核心的像素对拍在 host 套件
// scan-core，成册规则在 host 套件 screenshot-comic（photoBatch）；这里是 App 一侧的部分，
// 云端一律用 Mock，不发网络。

private final class CloudScriptClient: BackendTranslationHTTPClient, @unchecked Sendable {
    struct Reply {
        let status: Int
        let body: String
    }

    private let lock = NSLock()
    private var replies: [Reply]
    private var recorded: [URLRequest] = []

    init(_ replies: [Reply]) { self.replies = replies }

    var requests: [URLRequest] { lock.withLock { recorded } }

    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        try lock.withLock {
            recorded.append(request)
            guard !replies.isEmpty else { throw URLError(.notConnectedToInternet) }
            let reply = replies.removeFirst()
            let response = HTTPURLResponse(url: request.url!, statusCode: reply.status, httpVersion: "HTTP/1.1", headerFields: nil)!
            return (Data(reply.body.utf8), response)
        }
    }
}

private final class UsageCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var entries: [(String, Bool)] = []
    func add(_ id: String, _ ok: Bool) { lock.withLock { entries.append((id, ok)) } }
    var all: [(String, Bool)] { lock.withLock { entries } }
}

@MainActor
final class PhotoScanSettingsAndSourceTests: XCTestCase {
    // MARK: Settings

    func testTheTwoSwitchesDefaultAsTheDesignSays() throws {
        let defaults = try XCTUnwrap(UserDefaults(suiteName: "photoscan-\(UUID().uuidString)"))
        XCTAssertTrue(PhotoScanSettings.localModelFlatten(defaults: defaults), "本机模型展平 默认开")
        XCTAssertFalse(PhotoScanSettings.cloudAssistIsOn(defaults: defaults), "云端看图辅助 默认关")
        XCTAssertFalse(PhotoScanSettings.cloudAssistEnabled(defaults: defaults))
        XCTAssertEqual(PhotoScanSettings.localModelFlattenKey, "photoScan.localModelFlatten")
        XCTAssertEqual(PhotoScanSettings.cloudAssistKey, "photoScan.cloudAssist")
        XCTAssertEqual(PhotoScanSettings.cloudAssistDisclosedKey, "photoScan.cloudAssistDisclosed")

        PhotoScanSettings.setLocalModelFlatten(false, defaults: defaults)
        XCTAssertFalse(PhotoScanSettings.localModelFlatten(defaults: defaults))
    }

    func testCloudAssistOnlyTurnsOnAfterTheDisclosureWasConfirmed() throws {
        let defaults = try XCTUnwrap(UserDefaults(suiteName: "photoscan-\(UUID().uuidString)"))
        XCTAssertFalse(PhotoScanSettings.turnCloudAssistOn(defaults: defaults), "没确认过说明就不能开")
        XCTAssertFalse(PhotoScanSettings.cloudAssistIsOn(defaults: defaults))
        XCTAssertTrue(PhotoScanSettings.turnCloudAssistOn(confirmedDisclosure: true, defaults: defaults))
        XCTAssertTrue(PhotoScanSettings.cloudAssistEnabled(defaults: defaults))
        PhotoScanSettings.turnCloudAssistOff(defaults: defaults)
        XCTAssertFalse(PhotoScanSettings.cloudAssistEnabled(defaults: defaults))
        XCTAssertTrue(PhotoScanSettings.cloudAssistDisclosed(defaults: defaults), "说明确认过一次就记住")
        XCTAssertTrue(PhotoScanSettings.turnCloudAssistOn(defaults: defaults))
    }

    // MARK: Source, record, badge

    func testPhotoComicsAreMarkedByTheirFingerprintAndKeepTheScreenshotPrefix() {
        let photo = ScreenshotComicMarker.newFingerprint(source: .photo)
        XCTAssertTrue(photo.hasPrefix("screenshot-comic:photo:"))
        XCTAssertTrue(ScreenshotComicMarker.isScreenshotComic(fileFingerprint: photo), "每条截图成册的路径对照片漫画也成立")
        XCTAssertEqual(ScreenshotComicMarker.source(fileFingerprint: photo), .photo)
        let screenshot = ScreenshotComicMarker.newFingerprint()
        XCTAssertEqual(ScreenshotComicMarker.source(fileFingerprint: screenshot), .screenshot)
        XCTAssertEqual(ScreenshotComicMarker.source(fileFingerprint: "abc"), .screenshot)

        let comic = BookRecord(title: "a", author: "b", sourceFormat: BookFormat.comic.rawValue, localFileName: "a.cbz", fileFingerprint: photo)
        XCTAssertTrue(comic.isScreenshotComic)
        XCTAssertTrue(comic.isPhotoComic)
        XCTAssertEqual(ScreenshotComicMarker.badgeTitle(for: comic.screenshotComicSource), "拍照")
        let other = BookRecord(title: "a", author: "b", sourceFormat: BookFormat.comic.rawValue, localFileName: "b.cbz", fileFingerprint: screenshot)
        XCTAssertFalse(other.isPhotoComic)
        XCTAssertEqual(ScreenshotComicMarker.badgeTitle(for: other.screenshotComicSource), "截图")

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        let date = Date(timeIntervalSince1970: 1_796_436_000) // 2026-12-05 02:00 UTC
        XCTAssertEqual(ScreenshotComicMarker.defaultPhotoTitle(on: date, calendar: calendar), "拍照漫画 2026-12-05")
    }

    func testARecordIsVersion2AndAVersion1RecordReadsAsScreenshot() throws {
        let print = ScreenshotFingerprint(horizontal: 1, vertical: 2, thumbWidth: 1, thumbHeight: 1, thumb: [7])
        let made = ScreenshotComicRecord(source: .photo, webtoon: false, bands: [], pages: [("ab", print)])
        XCTAssertEqual(made.version, 2)
        XCTAssertEqual(made.source, .photo)
        let decoded = try JSONDecoder().decode(ScreenshotComicRecord.self, from: JSONEncoder().encode(made))
        XCTAssertEqual(decoded, made)
        XCTAssertEqual(ScreenshotComicRecord(webtoon: true, bands: [], pages: []).source, .screenshot)

        let old = """
        {"version":1,"webtoon":true,"bands":[{"width":10,"height":20,"top":1,"bottom":2}],
         "pages":[{"sha256":"ab","fingerprint":{"horizontal":"1","vertical":"2","thumbWidth":1,"thumbHeight":1,"thumb":"Bw=="}}]}
        """
        let v1 = try JSONDecoder().decode(ScreenshotComicRecord.self, from: Data(old.utf8))
        XCTAssertEqual(v1.version, 1)
        XCTAssertEqual(v1.source, .screenshot)
        XCTAssertTrue(v1.webtoon)
        XCTAssertEqual(v1.pages.count, 1)
    }

    func testTheBackupCarriesTheKeptRecordsAndAnOldArchiveStillReads() throws {
        let print = ScreenshotFingerprint(horizontal: 1, vertical: 2, thumbWidth: 1, thumbHeight: 1, thumb: [7])
        let record = ScreenshotComicRecord(source: .photo, webtoon: false, bands: [], pages: [("ab", print)])
        let id = UUID()
        var records = BackupRecords()
        records.screenshotComics = [BackupScreenshotComic(bookID: id, fingerprint: "screenshot-comic:photo:x", record: record)]
        let back = try JSONDecoder().decode(BackupRecords.self, from: JSONEncoder().encode(records))
        XCTAssertEqual(back.screenshotComics?.first?.bookID, id)
        XCTAssertEqual(back.screenshotComics?.first?.record, record)
        XCTAssertEqual(back.screenshotComics?.first?.record.source, .photo)

        // An archive written before 2.10.0 has no such key.
        let plain = try JSONEncoder().encode(BackupRecords())
        var object = try XCTUnwrap(JSONSerialization.jsonObject(with: plain) as? [String: Any])
        object.removeValue(forKey: "screenshotComics")
        let old = try JSONDecoder().decode(BackupRecords.self, from: JSONSerialization.data(withJSONObject: object))
        XCTAssertNil(old.screenshotComics)
    }

    // MARK: Writing photo pages

    func testPhotoPagesGoInWholeAndTheRecordSaysPhoto() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("photo-comic-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let service = EPUBImportService(rootDirectoryURL: root)
        // Two pages of different size, each with a plain white edge a screenshot would have cropped.
        let sizes = [CGSize(width: 300, height: 420), CGSize(width: 260, height: 380)]
        var pictures: [ScreenshotPreparedPicture] = []
        for (index, size) in sizes.enumerated() {
            let url = root.appendingPathComponent(String(format: "page-%03ld.png", index + 1))
            try pagePNG(size: size, seed: index + 3).write(to: url)
            pictures.append(try ScreenshotComicPipeline.prepare(
                ScreenshotSourcePicture(fileURL: url, fileName: url.lastPathComponent, selectionIndex: index)
            ))
        }
        let batch = ScreenshotComicRules.analyzeBatch(pictures.map(\.signature), mode: .photo)
        XCTAssertEqual(batch.items.map(\.box), pictures.map { ScreenshotBox.full(width: $0.pixelWidth, height: $0.pixelHeight) })
        XCTAssertTrue(batch.items.allSatisfy { $0.overlap == 0 && $0.duplicate != .identical })
        XCTAssertFalse(batch.suggestWebtoon)

        let result = try await service.writeScreenshotComic(
            pictures,
            webtoon: true, // ignored for photo pages
            title: "拍照漫画 2026-12-10",
            language: "ja",
            direction: .rightToLeft,
            source: .photo
        )
        XCTAssertEqual(result.addedPages, 2)
        XCTAssertEqual(result.record.source, .photo)
        XCTAssertFalse(result.record.webtoon)
        XCTAssertEqual(result.record.pages.count, 2)

        var written: [CGSize] = []
        for data in try await pageData(result.archive.localFileName, root: root) {
            XCTAssertEqual(Array(data.prefix(3)), [0xFF, 0xD8, 0xFF], "页面写成 JPEG（只压一次）")
            let source = try XCTUnwrap(CGImageSourceCreateWithData(data as CFData, nil))
            let properties = try XCTUnwrap(CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any])
            written.append(CGSize(
                width: (properties[kCGImagePropertyPixelWidth] as? NSNumber)?.doubleValue ?? 0,
                height: (properties[kCGImagePropertyPixelHeight] as? NSNumber)?.doubleValue ?? 0
            ))
        }
        XCTAssertEqual(written, sizes, "照片页整页写入，不裁边、不缩小")
    }

    /// Every page's bytes, read through Readium the way the reader opens the book.
    private func pageData(_ localFileName: String, root: URL) async throws -> [Data] {
        let record = BookRecord(
            title: "t", author: "a", sourceFormat: BookFormat.comic.rawValue,
            localFileName: localFileName, fileFingerprint: UUID().uuidString
        )
        let service = EPUBPublicationService(rootDirectoryURL: root)
        let opened = try await service.open(book: record)
        // The test reads the resources one at a time and nothing else touches them.
        nonisolated(unsafe) let publication = opened
        var pages: [Data] = []
        for link in publication.readingOrder {
            let data = await ComicEPUBInspector.data(of: publication, link: link)
            pages.append(try XCTUnwrap(data))
        }
        return pages
    }

    private func pagePNG(size: CGSize, seed: Int) -> Data {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: size, format: format).pngData { context in
            let cg = context.cgContext
            cg.setFillColor(UIColor.white.cgColor)
            cg.fill(CGRect(origin: .zero, size: size))
            for k in 0 ..< 14 {
                let x = CGFloat((k * 37 + seed * 53) % Int(size.width - 80)) + 30
                let y = CGFloat((k * 71 + seed * 29) % Int(size.height - 80)) + 30
                cg.setFillColor(UIColor(white: CGFloat((k * 13 + seed * 7) % 60) / 100, alpha: 1).cgColor)
                cg.fill(CGRect(x: x, y: y, width: 40 + CGFloat(k % 4) * 10, height: 20 + CGFloat(k % 3) * 12))
            }
        }
    }

    // MARK: Cloud suggestion

    private func configuration(_ provider: DirectAIProviderChoice = .deepSeek) -> DirectAITranslationConfiguration {
        DirectAITranslationConfiguration(
            provider: provider,
            endpoint: URL(string: "https://api.deepseek.test/chat/completions")!,
            model: "deepseek-flash",
            apiKey: "test-key",
            style: .chatCompletions
        )
    }

    private func answer(_ content: String) -> String {
        let object: [String: Any] = ["choices": [["message": ["content": content]]]]
        let data = (try? JSONSerialization.data(withJSONObject: object)) ?? Data()
        return String(decoding: data, as: UTF8.self)
    }

    func testAGoodSuggestionIsKeptAndEachSendIsCountedOnce() async throws {
        let reply = answer("```json\n{\"corners\":{\"tl\":[40,60],\"tr\":[790,200],\"br\":[960,700],\"bl\":[40,700]}}\n```")
        let client = CloudScriptClient([.init(status: 200, body: reply)])
        let counter = UsageCounter()
        let assist = PhotoScanCloudAssist(configuration: configuration(), client: client, usageHook: counter.add)
        let corners = await assist.suggestFrame(imageJPEG: Data([0xFF, 0xD8, 0xFF, 0xD9]), width: 1000, height: 750)
        XCTAssertEqual(corners, [CGPoint(x: 40, y: 60), CGPoint(x: 790, y: 200), CGPoint(x: 960, y: 700), CGPoint(x: 40, y: 700)])
        XCTAssertEqual(client.requests.count, 1)
        XCTAssertEqual(counter.all.count, 1)
        XCTAssertEqual(counter.all.first?.0, "photoAssist")
        XCTAssertEqual(counter.all.first?.1, true)

        // DeepSeek's thinking is switched off; the picture goes as a data URL.
        let body = try XCTUnwrap(client.requests.first?.httpBody)
        let object = try XCTUnwrap(JSONSerialization.jsonObject(with: body) as? [String: Any])
        XCTAssertEqual((object["thinking"] as? [String: Any])?["type"] as? String, "disabled")
        XCTAssertTrue(String(decoding: body, as: UTF8.self).contains("image_url"))
        XCTAssertTrue(String(decoding: body, as: UTF8.self).contains("base64,"))
        XCTAssertTrue(String(decoding: body, as: UTF8.self).contains("宽 1000、高 750"))
    }

    func testOtherProvidersGetNoThinkingField() async throws {
        let reply = answer("{\"corners\":{\"tl\":[0,0],\"tr\":[100,0],\"br\":[100,100],\"bl\":[0,100]}}")
        let client = CloudScriptClient([.init(status: 200, body: reply)])
        let assist = PhotoScanCloudAssist(configuration: configuration(.openAICompatible), client: client)
        _ = await assist.suggestFrame(imageJPEG: Data([1]), width: 100, height: 100)
        let body = try XCTUnwrap(client.requests.first?.httpBody)
        let object = try XCTUnwrap(JSONSerialization.jsonObject(with: body) as? [String: Any])
        XCTAssertNil(object["thinking"])
    }

    func testBadAnswersAndFailuresAreSilentAndStillCounted() async {
        let counter = UsageCounter()
        let bad = CloudScriptClient([
            .init(status: 200, body: answer("没有框")),
            .init(status: 500, body: "{}"),
            .init(status: 200, body: answer("{\"corners\":{\"tl\":[0,0],\"tr\":[10,0],\"br\":[10,10],\"bl\":[0,10]}}")),
        ])
        let assist = PhotoScanCloudAssist(configuration: configuration(), client: bad, usageHook: counter.add)
        let first = await assist.suggestFrame(imageJPEG: Data([1]), width: 100, height: 100)
        let second = await assist.suggestFrame(imageJPEG: Data([1]), width: 100, height: 100)
        let third = await assist.suggestFrame(imageJPEG: Data([1]), width: 100, height: 100)
        let fourth = await assist.suggestFrame(imageJPEG: Data([1]), width: 100, height: 100) // no reply left: the network fails
        XCTAssertNil(first)
        XCTAssertNil(second)
        XCTAssertNil(third, "面积不到 10% 的框丢弃")
        XCTAssertNil(fourth)
        XCTAssertEqual(counter.all.count, 4, "每 send 一次记一次")
        XCTAssertTrue(counter.all.allSatisfy { !$0.1 })

        // Not configured, or a plan that cannot take pictures: nothing is sent at all.
        let idle = CloudScriptClient([])
        let plan = DirectAITranslationConfiguration(
            provider: .chatGPTPlan, endpoint: ChatGPTPlan.responsesURL, model: "m", apiKey: "chatgpt-plan", style: .responses
        )
        let noKey = DirectAITranslationConfiguration(
            provider: .deepSeek, endpoint: URL(string: "https://api.deepseek.test/x")!, model: "m", apiKey: "", style: .chatCompletions
        )
        let counter2 = UsageCounter()
        let nothing1 = await PhotoScanCloudAssist(configuration: plan, client: idle, usageHook: counter2.add)
            .suggestFrame(imageJPEG: Data([1]), width: 10, height: 10)
        let nothing2 = await PhotoScanCloudAssist(configuration: noKey, client: idle, usageHook: counter2.add)
            .suggestFrame(imageJPEG: Data([1]), width: 10, height: 10)
        XCTAssertNil(nothing1)
        XCTAssertNil(nothing2)
        XCTAssertTrue(idle.requests.isEmpty)
        XCTAssertTrue(counter2.all.isEmpty)
    }

    func testTheLocalCheckOfTheFourCorners() {
        let good = [CGPoint(x: 100, y: 100), CGPoint(x: 900, y: 100), CGPoint(x: 900, y: 700), CGPoint(x: 100, y: 700)]
        XCTAssertEqual(PhotoScanCloudAssist.validated(good, width: 1000, height: 800), good)
        // A corner a little outside is pulled in; more than 2% outside is dropped.
        let slightly = [CGPoint(x: -10, y: -10), CGPoint(x: 1010, y: -10), CGPoint(x: 1010, y: 810), CGPoint(x: -10, y: 810)]
        XCTAssertEqual(
            PhotoScanCloudAssist.validated(slightly, width: 1000, height: 800),
            [CGPoint(x: 0, y: 0), CGPoint(x: 1000, y: 0), CGPoint(x: 1000, y: 800), CGPoint(x: 0, y: 800)]
        )
        let far = [CGPoint(x: -100, y: 0), CGPoint(x: 1000, y: 0), CGPoint(x: 1000, y: 800), CGPoint(x: 0, y: 800)]
        XCTAssertNil(PhotoScanCloudAssist.validated(far, width: 1000, height: 800))
        // Not convex (a bow tie), counter-clockwise, too small, wrong count.
        let bowTie = [CGPoint(x: 100, y: 100), CGPoint(x: 900, y: 700), CGPoint(x: 900, y: 100), CGPoint(x: 100, y: 700)]
        XCTAssertNil(PhotoScanCloudAssist.validated(bowTie, width: 1000, height: 800))
        XCTAssertNil(PhotoScanCloudAssist.validated(Array(good.reversed()), width: 1000, height: 800))
        let small = [CGPoint(x: 100, y: 100), CGPoint(x: 250, y: 100), CGPoint(x: 250, y: 250), CGPoint(x: 100, y: 250)]
        XCTAssertNil(PhotoScanCloudAssist.validated(small, width: 1000, height: 800), "面积不到 10%")
        XCTAssertNil(PhotoScanCloudAssist.validated(Array(good.prefix(3)), width: 1000, height: 800))
        // Exactly 10%.
        let tenPercent = [CGPoint(x: 0, y: 0), CGPoint(x: 400, y: 0), CGPoint(x: 400, y: 200), CGPoint(x: 0, y: 200)]
        XCTAssertNotNil(PhotoScanCloudAssist.validated(tenPercent, width: 1000, height: 800))
    }

    func testThePictureSentIsShrunkToTheLongSideWithoutEnlarging() throws {
        func make(_ w: Int, _ h: Int) throws -> CGImage {
            let space = try XCTUnwrap(CGColorSpace(name: CGColorSpace.sRGB))
            let context = try XCTUnwrap(CGContext(
                data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
            ))
            context.setFillColor(UIColor.gray.cgColor)
            context.fill(CGRect(x: 0, y: 0, width: w, height: h))
            return try XCTUnwrap(context.makeImage())
        }
        let big = try XCTUnwrap(PhotoScanCloudAssist.shrunk(try make(3000, 2000)))
        XCTAssertEqual(big.width, 1024)
        XCTAssertEqual(big.height, 683)
        XCTAssertEqual(Array(big.jpeg.prefix(3)), [0xFF, 0xD8, 0xFF])
        let small = try XCTUnwrap(PhotoScanCloudAssist.shrunk(try make(600, 800)))
        XCTAssertEqual(small.width, 600)
        XCTAssertEqual(small.height, 800)
        let tall = try XCTUnwrap(PhotoScanCloudAssist.shrunk(try make(1000, 4000)))
        XCTAssertEqual(tall.height, 1024)
        XCTAssertEqual(tall.width, 256)
    }
}

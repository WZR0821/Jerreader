import CoreGraphics
import Foundation

// Host test for 拍照导入's settings and cloud suggestion (2.10.0): PhotoScanSettings
// (the two switches and the disclosure), and PhotoScanCloudAssist with a scripted
// network (nothing is sent): the request, the answer, the local check of the four
// corners, the shrinking, and the usage hook (once per send, under "photoAssist").

private final class ScriptClient: BackendTranslationHTTPClient, @unchecked Sendable {
    private let lock = NSLock()
    private var replies: [(Int, String)]
    private(set) var requests: [URLRequest] = []
    init(_ replies: [(Int, String)]) { self.replies = replies }
    func data(for request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        try lock.withLock {
            requests.append(request)
            guard !replies.isEmpty else { throw URLError(.notConnectedToInternet) }
            let reply = replies.removeFirst()
            if reply.0 == -1 { throw URLError(.cancelled) }
            return (Data(reply.1.utf8), HTTPURLResponse(url: request.url!, statusCode: reply.0, httpVersion: "HTTP/1.1", headerFields: nil)!)
        }
    }
}

private final class Counter: @unchecked Sendable {
    private let lock = NSLock()
    private var items: [(String, Bool)] = []
    private var records: [PhotoScanCloudUsage] = []
    func record(_ value: PhotoScanCloudUsage) { lock.withLock { records.append(value) } }
    var ledger: [PhotoScanCloudUsage] { lock.withLock { records } }
    func add(_ id: String, _ ok: Bool) { lock.withLock { items.append((id, ok)) } }
    var all: [(String, Bool)] { lock.withLock { items } }
}

@main
struct PhotoScanCloudTests {
    static var checks = 0
    static var failures = 0

    static func expect(_ condition: Bool, _ message: @autoclosure () -> String) {
        checks += 1
        if !condition {
            failures += 1
            print("FAIL " + message())
        }
    }

    static func configuration(_ provider: DirectAIProviderChoice = .deepSeek, key: String = "k") -> DirectAITranslationConfiguration {
        DirectAITranslationConfiguration(
            provider: provider, endpoint: URL(string: "https://api.deepseek.test/chat/completions")!,
            model: "deepseek-flash", apiKey: key, style: .chatCompletions
        )
    }

    static func answer(_ content: String) -> String {
        let object: [String: Any] = ["choices": [["message": ["content": content]]]]
        return String(decoding: (try? JSONSerialization.data(withJSONObject: object)) ?? Data(), as: UTF8.self)
    }

    static func main() async {
        settings()
        validation()
        shrinking()
        await asking()
        print("photo-scan-cloud: \(checks - failures) of \(checks) checks passed")
        exit(failures == 0 ? 0 : 1)
    }

    static func settings() {
        let defaults = UserDefaults(suiteName: "photoscan-host-\(UUID().uuidString)")!
        expect(PhotoScanSettings.localModelFlatten(defaults: defaults), "flatten defaults on")
        expect(!PhotoScanSettings.cloudAssistIsOn(defaults: defaults), "cloud defaults off")
        expect(!PhotoScanSettings.turnCloudAssistOn(defaults: defaults), "no turning on before the disclosure")
        expect(PhotoScanSettings.turnCloudAssistOn(confirmedDisclosure: true, defaults: defaults), "turns on once confirmed")
        expect(PhotoScanSettings.cloudAssistEnabled(defaults: defaults), "enabled")
        PhotoScanSettings.turnCloudAssistOff(defaults: defaults)
        expect(!PhotoScanSettings.cloudAssistEnabled(defaults: defaults) && PhotoScanSettings.cloudAssistDisclosed(defaults: defaults),
               "off keeps the disclosure")
        expect(PhotoScanSettings.localModelFlattenKey == "photoScan.localModelFlatten"
            && PhotoScanSettings.cloudAssistKey == "photoScan.cloudAssist"
            && PhotoScanSettings.cloudAssistDisclosedKey == "photoScan.cloudAssistDisclosed", "keys")
        PhotoScanSettings.setLocalModelFlatten(false, defaults: defaults)
        expect(!PhotoScanSettings.localModelFlatten(defaults: defaults), "flatten off")
    }

    static func validation() {
        func p(_ x: Double, _ y: Double) -> CGPoint { CGPoint(x: x, y: y) }
        let good = [p(100, 100), p(900, 100), p(900, 700), p(100, 700)]
        expect(PhotoScanCloudAssist.validated(good, width: 1000, height: 800) == good, "good quad kept")
        let slight = [p(-10, -10), p(1010, -10), p(1010, 810), p(-10, 810)]
        expect(PhotoScanCloudAssist.validated(slight, width: 1000, height: 800) == [p(0, 0), p(1000, 0), p(1000, 800), p(0, 800)],
               "slightly outside is pulled in")
        expect(PhotoScanCloudAssist.validated([p(-100, 0), p(1000, 0), p(1000, 800), p(0, 800)], width: 1000, height: 800) == nil,
               "far outside dropped")
        expect(PhotoScanCloudAssist.validated([p(100, 100), p(900, 700), p(900, 100), p(100, 700)], width: 1000, height: 800) == nil,
               "bow tie dropped")
        expect(PhotoScanCloudAssist.validated(Array(good.reversed()), width: 1000, height: 800) == nil, "counter-clockwise dropped")
        expect(PhotoScanCloudAssist.validated([p(100, 100), p(250, 100), p(250, 250), p(100, 250)], width: 1000, height: 800) == nil,
               "under 10% dropped")
        expect(PhotoScanCloudAssist.validated(Array(good.prefix(3)), width: 1000, height: 800) == nil, "three corners dropped")
        expect(PhotoScanCloudAssist.validated([p(0, 0), p(400, 0), p(400, 200), p(0, 200)], width: 1000, height: 800) != nil,
               "exactly 10% kept")
        expect(PhotoScanCloudAssist.validated([p(0, 0), p(.nan, 0), p(400, 200), p(0, 200)], width: 1000, height: 800) == nil, "nan dropped")
        let text = "```json\n{\"corners\":{\"tl\":[1,2],\"tr\":[3,4],\"br\":[5,6],\"bl\":[7,8]}}\n```"
        expect(PhotoScanCloudAssist.parseCorners(text) == [p(1, 2), p(3, 4), p(5, 6), p(7, 8)], "fenced answer read")
        expect(PhotoScanCloudAssist.parseCorners("{\"corners\":{\"tl\":[1,2]}}") == nil, "missing corners")
        expect(PhotoScanCloudAssist.parseCorners(text.replacingOccurrences(of: "[1,2]", with: "[true,2]")) == nil, "reject booleans")
        expect(PhotoScanCloudAssist.parseCorners(text.replacingOccurrences(of: "{\"corners\"", with: "{\"unit\":\"normalized\",\"corners\"")) == nil, "unsupported units are not pixels")
        let normalized = #"{"unit":"0-1000","corners":{"tl":[100,100],"tr":[900,100],"br":[900,900],"bl":[100,900]}}"#
        let unit = #"{"coordinate_space":"0-1","corners":{"tl":[0.1,0.1],"tr":[0.9,0.1],"br":[0.9,0.9],"bl":[0.1,0.9]}}"#
        for source in [normalized, unit] {
            let points = PhotoScanCloudAssist.parseCorners(source, width: 800, height: 600)
            expect(points == [p(80,60), p(720,60), p(720,540), p(80,540)], "explicit range scales per axis")
            expect(PhotoScanCloudAssist.parseCorners(source, width: 0, height: 600) == nil, "no dimensions")
        }
        for tag in [#""rotation":false"#, #""coordinate_space":"px""#, #""width":400"#, #""rotation":90"#] {
            let conflict = normalized.replacingOccurrences(of: #""corners":"#, with: tag + #","corners":"#)
            expect(PhotoScanCloudAssist.parseCorners(conflict, width: 800, height: 600) == nil, "conflicting units or orientation")
        }
        expect(PhotoScanCloudAssist.parseCorners("no frame") == nil, "plain words")
    }

    static func image(_ w: Int, _ h: Int) -> CGImage {
        let context = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0,
                                space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
        context.setFillColor(CGColor(gray: 0.5, alpha: 1))
        context.fill(CGRect(x: 0, y: 0, width: w, height: h))
        return context.makeImage()!
    }

    static func shrinking() {
        let big = PhotoScanCloudAssist.shrunk(image(3000, 2000))
        expect(big?.width == 1024 && big?.height == 683, "3000x2000 -> \(big?.width ?? 0)x\(big?.height ?? 0)")
        expect(big.map { Array($0.jpeg.prefix(3)) == [0xFF, 0xD8, 0xFF] } == true, "JPEG")
        let small = PhotoScanCloudAssist.shrunk(image(600, 800))
        expect(small?.width == 600 && small?.height == 800, "not enlarged")
        let tall = PhotoScanCloudAssist.shrunk(image(1000, 4000))
        expect(tall?.width == 256 && tall?.height == 1024, "tall")
    }

    static func asking() async {
        let reply = answer("{\"corners\":{\"tl\":[40,60],\"tr\":[790,200],\"br\":[960,700],\"bl\":[40,700]}}")
        let client = ScriptClient([(200, reply)])
        let counter = Counter()
        let assist = PhotoScanCloudAssist(configuration: configuration(), client: client,
                                          usageHook: { counter.add($0, $1) })
        let corners = await assist.suggestFrame(imageJPEG: Data([0xFF, 0xD8, 0xFF, 0xD9]), width: 1000, height: 750)
        expect(corners == [CGPoint(x: 40, y: 60), CGPoint(x: 790, y: 200), CGPoint(x: 960, y: 700), CGPoint(x: 40, y: 700)], "good answer")
        expect(client.requests.count == 1 && counter.all.count == 1 && counter.all[0].0 == "photoAssist" && counter.all[0].1, "one send, one count")
        if let body = client.requests.first?.httpBody, let object = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any] {
            expect((object["thinking"] as? [String: Any])?["type"] as? String == "disabled", "deepseek thinking off")
            let text = String(decoding: body, as: UTF8.self)
            expect(text.contains("image_url") && text.contains("base64,") && text.contains("宽 1000、高 750"), "picture and size in the request")
        } else {
            expect(false, "no request body")
        }

        let other = ScriptClient([(200, reply)])
        _ = await PhotoScanCloudAssist(configuration: configuration(.openAICompatible), client: other)
            .suggestFrame(imageJPEG: Data([1]), width: 100, height: 100)
        if let body = other.requests.first?.httpBody, let object = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any] {
            expect(object["thinking"] == nil, "no thinking field for other providers")
        } else {
            expect(false, "no request body (other)")
        }

        let bad = ScriptClient([(200, answer("没有框")), (500, "{}"),
                                (200, answer("{\"corners\":{\"tl\":[0,0],\"tr\":[10,0],\"br\":[10,10],\"bl\":[0,10]}}"))])
        let counter2 = Counter()
        let silent = PhotoScanCloudAssist(configuration: configuration(), client: bad,
                                          usageHook: { counter2.add($0, $1) })
        var gave: [[CGPoint]?] = []
        for _ in 0 ..< 4 { gave.append(await silent.suggestFrame(imageJPEG: Data([1]), width: 100, height: 100)) }
        expect(gave.allSatisfy { $0 == nil }, "bad answers and failures are silent")
        expect(counter2.all.count == 4 && counter2.all.allSatisfy { !$0.1 }, "each send counted once, as failed")

        let idle = ScriptClient([])
        let counter3 = Counter()
        let noKey = await PhotoScanCloudAssist(configuration: configuration(key: ""), client: idle,
                                               usageHook: { counter3.add($0, $1) })
            .suggestFrame(imageJPEG: Data([1]), width: 10, height: 10)
        expect(noKey == nil && idle.requests.isEmpty && counter3.all.isEmpty, "no key: nothing sent, nothing counted")
        let cancelled = Task {
            withUnsafeCurrentTask { $0?.cancel() }
            return await PhotoScanCloudAssist(configuration: configuration(), client: idle,
                                              usageRecord: { counter3.record($0) })
                .suggestFrame(imageJPEG: Data([1]), width: 10, height: 10)
        }
        _ = await cancelled.value
        expect(idle.requests.isEmpty && counter3.ledger.isEmpty, "cancelled before send: no request or usage")
        let interrupted = ScriptClient([(-1, "")])
        _ = await PhotoScanCloudAssist(configuration: configuration(), client: interrupted,
                                      usageRecord: { counter3.record($0) })
            .suggestFrame(imageJPEG: Data([1]), width: 10, height: 10)
        expect(interrupted.requests.count == 1 && counter3.ledger.count == 1 &&
               counter3.ledger.first?.cancelled == true, "cancelled after send: one cancelled request")
        let upright = await PhotoScanCloudAssist(configuration: configuration(), client: ScriptClient([(200, reply)]))
            .suggestFrame(upright: image(2000, 1500))
        // 2000x1500 is shrunk to 1024x768 before sending; the answer (1000x750 style coordinates) is scaled back up.
        expect(upright?.count == 4 && abs((upright?[0].x ?? 0) - 40 * 2000.0 / 1024) < 0.01, "answer scaled back to the full picture")
    }
}

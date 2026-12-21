import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

// 拍照导入的“云端看图辅助” (2.10.0)：开关开着、某页自动找边拿不准时，把摆正后缩小到
// 长边 ≤1024 的照片发给用户配置的看图模型，请它给出页面四角；本机核对后，只在调框页
// 显示成“AI 建议”，不自动采用。方向不用云端的。失败一律静默（返回 nil）。
// 提示词和返回格式照评测工具 scan-eval/cloud/cloud_ask.py（去掉方向和跨页两项，因为
// 发出去的图已经摆正）。两端同一套：安卓 `PhotoScanCloudAssist`。

/// What it takes to ask. Everything the network needs comes in through
/// `client`, so tests send nothing.
struct PhotoScanCloudAssist: Sendable {
    /// 发出去的照片长边上限。
    static let longSide = 1024
    static let jpegQuality: CGFloat = 0.8
    static let requestTimeout: TimeInterval = 60
    /// 合格的框至少占整张图的这么多（10%）。
    static let minimumAreaFraction = 0.10
    /// 四角可以比图边多出的比例（2%），再多就丢弃；没超过的夹回图内。
    static let outsideTolerance = 0.02

    /// 用量功能 id（= AIUsageFeature.photoAssist.rawValue，“拍照辅助”）。正式记账走 `usageRecord`。
    static let photoAssistUsageFeatureID = "photoAssist"

    let configuration: DirectAITranslationConfiguration
    private let client: any BackendTranslationHTTPClient
    /// 每发出一次请求（不论成败）调用一次，参数是用量功能 id 和是否成功（测试用）。
    private let usageHook: @Sendable (_ featureID: String, _ succeeded: Bool) -> Void
    /// 每发出一次请求调用一次，带记账要的全部内容；App 里由调用方接到 AIUsageRecorder（记成 .photoAssist）。
    private let usageRecord: (@Sendable (PhotoScanCloudUsage) -> Void)?

    init(
        configuration: DirectAITranslationConfiguration,
        client: any BackendTranslationHTTPClient = URLSessionBackendTranslationHTTPClient(),
        usageHook: @escaping @Sendable (_ featureID: String, _ succeeded: Bool) -> Void = { _, _ in },
        usageRecord: (@Sendable (PhotoScanCloudUsage) -> Void)? = nil
    ) {
        self.configuration = configuration
        self.client = client
        self.usageHook = usageHook
        self.usageRecord = usageRecord
    }

    /// 只有填了 API Key 的模型能收图（ChatGPT 套餐走自己的登录，不行）。
    static func canSendPictures(_ configuration: DirectAITranslationConfiguration) -> Bool {
        ComicVisionAIService.canSendPictures(configuration)
    }

    // MARK: Ask

    /// 摆正后的照片（任意大小）→ 建议的四角，按左上、右上、右下、左下，坐标是传入这张图的像素。
    /// 没配好、被拒、读不出、不合格都返回 nil。
    func suggestFrame(upright image: CGImage) async -> [CGPoint]? {
        guard let small = Self.shrunk(image) else { return nil }
        guard let corners = await suggestFrame(imageJPEG: small.jpeg, width: small.width, height: small.height) else {
            return nil
        }
        let scaleX = Double(image.width) / Double(small.width)
        let scaleY = Double(image.height) / Double(small.height)
        return corners.map { CGPoint(x: $0.x * scaleX, y: $0.y * scaleY) }
    }

    /// 已缩好的 JPEG（宽高是它的像素）→ 四角，坐标是这张小图的像素。
    func suggestFrame(imageJPEG: Data, width: Int, height: Int) async -> [CGPoint]? {
        guard width > 0, height > 0, Self.canSendPictures(configuration),
              configuration.endpoint.scheme?.lowercased() == "https",
              configuration.endpoint.host?.isEmpty == false,
              !configuration.model.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !configuration.apiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else { return nil }
        let prompt = Self.prompt(width: width, height: height)
        guard var request = try? ComicVisionAIService.makeRequest(
            configuration: configuration,
            system: prompt.system,
            question: prompt.question,
            imageJPEG: imageJPEG
        ) else { return nil }
        request.timeoutInterval = Self.requestTimeout
        Self.disableThinking(&request, configuration: configuration)
        let data: Data
        let response: HTTPURLResponse
        guard !Task.isCancelled else { return nil }
        do {
            (data, response) = try await client.data(for: request)
        } catch {
            usageHook(Self.photoAssistUsageFeatureID, false)
            usageRecord?(PhotoScanCloudUsage(refused: false, body: nil, inputText: prompt.system + prompt.question,
                                             outputText: "", succeeded: false,
                                             cancelled: Task.isCancelled || error is CancellationError ||
                                                 (error as? URLError)?.code == .cancelled))
            return nil
        }
        // 记法照 ComicVisionAIService：非 2xx 是拒绝；2xx 读回应里的用量，读出合格四角才算成功。
        let refused = !(200 ..< 300).contains(response.statusCode)
        let text = refused ? nil : ComicVisionAIService.answerText(from: data, style: configuration.style)
        let corners = text.flatMap { Self.parseCorners($0, width: width, height: height) }.flatMap { Self.validated($0, width: width, height: height) }
        usageHook(Self.photoAssistUsageFeatureID, corners != nil)
        usageRecord?(PhotoScanCloudUsage(refused: refused, body: refused ? nil : data,
                                         inputText: prompt.system + prompt.question,
                                         outputText: text ?? "", succeeded: corners != nil))
        return corners
    }

    // MARK: Prompt

    static func prompt(width: Int, height: Int) -> (system: String, question: String) {
        let system = """
        你是文档扫描助手。图里是一张用手机拍的书页照片，已经摆正（文字方向正确）。\
        照片里可能有桌布、手指、旁边的书页。请找出主体书页（占画面最大、内容最完整的那一页；完整的左右跨页算一整张）。\
        沿着主体书页的纸边（纸和桌布、纸和旁边书页的交界，不是画格的黑框）给出四个角的像素坐标。\
        只输出一个 JSON，不要别的文字：{"unit":"px","corners":{"tl":[x,y],"tr":[x,y],"br":[x,y],"bl":[x,y]}}
        """
        let question = """
        这张图宽 \(width)、高 \(height) 像素，坐标原点在左上角，x 向右、y 向下。\
        corners 按图里看到的左上 tl、右上 tr、右下 br、左下 bl 给出；被画面裁掉的角，给出画面边上的估计位置。
        """
        return (system, question)
    }

    /// DeepSeek（和豆包）默认会先长时间思考，看图定位用不着；评测里不关就把输出额度全花在思考上。
    /// 别的服务商不认这个字段，不加。
    private static func disableThinking(_ request: inout URLRequest, configuration: DirectAITranslationConfiguration) {
        if configuration.provider == .gemini, let data = request.httpBody,
           var body = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
            let fields = AIRequestTuning.extraFields(kind: .gemini, style: configuration.style,
                                                      model: configuration.model, reasoning: nil, quick: true)
            body.merge(fields) { _, value in value }
            request.httpBody = try? JSONSerialization.data(withJSONObject: body, options: [.sortedKeys])
            return
        }
        guard configuration.style == .chatCompletions,
              configuration.provider == .deepSeek || configuration.provider == .doubao,
              let body = request.httpBody,
              var object = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any]
        else { return }
        object["thinking"] = ["type": "disabled"]
        request.httpBody = try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys])
    }

    // MARK: Answer

    /// The four corners (tl, tr, br, bl) of the JSON object the prompt asks for, fenced or not.
    static func parseCorners(_ answer: String, width: Int? = nil, height: Int? = nil) -> [CGPoint]? {
        guard let start = answer.firstIndex(of: "{"), let end = answer.lastIndex(of: "}"), start < end,
              let data = String(answer[start ... end]).data(using: .utf8),
              let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let corners = object["corners"] as? [String: Any]
        else { return nil }
        // The prompt specifies upright pixels. Never infer units from magnitudes.
        for (field, expected) in [("rotation", 0 as Int?), ("width", width), ("height", height)] where object[field] != nil {
            guard let value = object[field] as? NSNumber, CFGetTypeID(value) != CFBooleanGetTypeID(),
                  let expected, value.doubleValue == Double(expected) else { return nil }
        }
        var range: Double?
        for key in ["unit", "units", "coordinateUnit", "coordinate_space", "coordinateSpace"] where object[key] != nil {
            guard let label = object[key] as? String else { return nil }
            let next: Double
            switch label.lowercased() {
            case "px", "pixel", "pixels": next = 0
            case "0-1", "0–1", "normalized_0_1", "normalized_1", "[0,1]": next = 1
            case "0-1000", "0–1000", "normalized_0_1000", "normalized_1000", "[0,1000]": next = 1000
            default: return nil
            }
            if let range, range != next { return nil }
            range = next
        }
        var sx = 1.0, sy = 1.0
        if let range, range > 0 {
            guard let width, let height, width > 0, height > 0 else { return nil }
            sx = Double(width) / range
            sy = Double(height) / range
        }
        var points: [CGPoint] = []
        for key in ["tl", "tr", "br", "bl"] {
            guard let pair = corners[key] as? [Any], pair.count == 2,
                  let x = pair[0] as? NSNumber, let y = pair[1] as? NSNumber,
                  CFGetTypeID(x) != CFBooleanGetTypeID(), CFGetTypeID(y) != CFBooleanGetTypeID(),
                  x.doubleValue.isFinite, y.doubleValue.isFinite
            else { return nil }
            points.append(CGPoint(x: x.doubleValue * sx, y: y.doubleValue * sy))
        }
        return points
    }

    /// 本机核对：四个角各自不比图边多出 2% 以上（多出一点的夹回图内），连成凸四边形
    /// （顺时针、不退化），面积 ≥ 整张图的 10%。不合格返回 nil。
    static func validated(_ corners: [CGPoint], width: Int, height: Int) -> [CGPoint]? {
        guard corners.count == 4, width > 0, height > 0 else { return nil }
        let w = Double(width)
        let h = Double(height)
        var clamped: [CGPoint] = []
        for corner in corners {
            guard corner.x.isFinite, corner.y.isFinite,
                  corner.x >= -outsideTolerance * w, corner.x <= (1 + outsideTolerance) * w,
                  corner.y >= -outsideTolerance * h, corner.y <= (1 + outsideTolerance) * h
            else { return nil }
            clamped.append(CGPoint(x: min(max(corner.x, 0), w), y: min(max(corner.y, 0), h)))
        }
        guard clamped[0].x + clamped[3].x < clamped[1].x + clamped[2].x,
              clamped[0].y + clamped[1].y < clamped[2].y + clamped[3].y else { return nil }
        // Clockwise on screen (y down): every turn has a positive cross product.
        for i in 0 ..< 4 {
            let a = clamped[i]
            let b = clamped[(i + 1) % 4]
            let c = clamped[(i + 2) % 4]
            let cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if cross <= 1e-6 { return nil }
        }
        var twice = 0.0
        for i in 0 ..< 4 {
            let a = clamped[i]
            let b = clamped[(i + 1) % 4]
            twice += a.x * b.y - b.x * a.y
        }
        guard abs(twice) / 2 >= minimumAreaFraction * w * h else { return nil }
        return clamped
    }

    // MARK: Shrinking

    /// 缩到长边 ≤ `longSide`（不放大），重画成 sRGB 再压 JPEG 0.8。
    static func shrunk(_ image: CGImage, longSide: Int = PhotoScanCloudAssist.longSide) -> (jpeg: Data, width: Int, height: Int)? {
        let long = max(image.width, image.height)
        guard long > 0 else { return nil }
        let scale = min(1.0, Double(longSide) / Double(long))
        let width = max(1, Int((Double(image.width) * scale).rounded()))
        let height = max(1, Int((Double(image.height) * scale).rounded()))
        guard let space = CGColorSpace(name: CGColorSpace.sRGB),
              let context = CGContext(
                  data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                  bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
              )
        else { return nil }
        context.interpolationQuality = .high
        context.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        guard let small = context.makeImage() else { return nil }
        let data = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(
            data as CFMutableData, UTType.jpeg.identifier as CFString, 1, nil
        ) else { return nil }
        CGImageDestinationAddImage(
            destination, small, [kCGImageDestinationLossyCompressionQuality: jpegQuality] as CFDictionary
        )
        guard CGImageDestinationFinalize(destination) else { return nil }
        return (data as Data, width, height)
    }
}

/// 云端建议一次请求的记账内容（拍照辅助）。图片不是文字：输入只算提示词和问题。
struct PhotoScanCloudUsage: Sendable {
    let refused: Bool
    let body: Data?
    let inputText: String
    let outputText: String
    let succeeded: Bool
    var cancelled = false
}

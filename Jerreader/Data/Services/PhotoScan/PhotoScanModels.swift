// Jerreader 2.10.0 拍照导入：校对页用的数据（两端同名：PhotoScanPhoto、PhotoScanPage）。
// 坐标一律是“工作照片”坐标：照片按 EXIF 转正、长边缩到 ≤ 3200 后的像素，原点左上，y 向下。
// 框（Quad）的顺序是照片方位的左上、右上、右下、左下。

import CoreGraphics
import Foundation

struct PhotoScanPhoto: Identifiable, Sendable {
    let id: UUID
    /// 应用临时目录里的原照片副本（成册写完或放弃时整目录删除）。
    var fileURL: URL
    /// EXIF 拍摄时间；没有为 nil（排序时整批按选取顺序）。
    var captureTime: Date?
    var pickIndex: Int
    var focal35: Double?
    /// 工作照片尺寸（框的坐标系）。
    var width: Int
    var height: Int
    /// 自动找的页面框（`findPageQuad`）：四角、置信度、是否建议调整、原因。
    var autoGuess: PageQuadGuess
    /// 本地估的页面长宽比（宽/高，转正后）；找不到页面为 nil。批内取中位数用。
    var aspectEstimate: Double?
    var size: CGSize { CGSize(width: width, height: height) }
}

struct PhotoScanPage: Identifiable, Sendable {
    let id: UUID
    let photoId: UUID
    /// 这页在照片里的序号（一张照片切成两页时 0、1，日漫右页在前）。
    var indexInPhoto: Int
    /// 自动框（照片坐标）。整张照片一页时就是 `findPageQuad` 的框；切成两页时是该输出页四角经页面映射回照片的框。
    var autoQuad: Quad?
    /// 用户在调框页确认过的框；没调过为 nil。
    var userQuad: Quad?
    /// 云端建议框（照片坐标），只在调框页显示成“AI 建议”按钮，不自动采用。
    var aiQuad: Quad?
    /// 核心判（或批内回填、用户调框时指定）的方向：页面要顺时针转几个 90° 才正。
    var orientation: Int
    /// 用户在校对页点“转 90°”的次数（直接旋转输出页；再调框时 orientationOverride = orientation + rotationSteps）。
    var rotationSteps: Int
    /// 方向存疑：没认出字，方向按同批多数或默认定的，要用户看一眼。
    var orientationDoubtful: Bool
    var hints: [String]
    var needsAttention: Bool
    /// 校对阶段的输出页（无损 PNG，灰度页是单通道）和缩略图（JPEG，长边 640）。
    var outputFile: URL
    var thumbnailFile: URL
    var outputWidth: Int
    var outputHeight: Int
    var isGray: Bool
    /// 走了本机模型展平。
    var deep: Bool
    /// 正在处理（刚加入、或调框/转向后重做）：卡片显示转圈，不可编辑。
    var isProcessing: Bool

    var outputSize: CGSize { CGSize(width: outputWidth, height: outputHeight) }
    var effectiveOrientation: Int { PhotoScanBatch.effectiveOrientation(auto: orientation, rotationSteps: rotationSteps) }
    /// 调框页打开时的初始框：用户框优先，其次自动框。
    var initialQuad: Quad? { userQuad ?? autoQuad }
    /// 卡片上图下方那一行字。
    var displayHint: String { PhotoScanBatch.displayHint(hints) }
}

/// 把照片按页面方向摆正的显示用图，加照片坐标 ↔ 显示坐标的换算（调框页用）。
/// 显示坐标 = 摆正后的工作照片坐标，原点左上；`image` 的像素尺寸可能比它小，视图按 `displaySize` 缩放即可。
struct PhotoScanUprightPhoto: @unchecked Sendable {
    let image: CGImage
    let photoWidth: Double
    let photoHeight: Double
    let quarters: Int

    var displaySize: CGSize {
        let u = PhotoScanBatch.uprightSize(width: photoWidth, height: photoHeight, quarters: quarters)
        return CGSize(width: u.width, height: u.height)
    }

    func toDisplay(_ p: CGPoint) -> CGPoint {
        let r = PhotoScanBatch.toUpright(Pt(Double(p.x), Double(p.y)), width: photoWidth, height: photoHeight, quarters: quarters)
        return CGPoint(x: r.x, y: r.y)
    }

    func toPhoto(_ p: CGPoint) -> CGPoint {
        let r = PhotoScanBatch.fromUpright(Pt(Double(p.x), Double(p.y)), width: photoWidth, height: photoHeight, quarters: quarters)
        return CGPoint(x: r.x, y: r.y)
    }

    /// 照片方位的框 → 显示用的四个角（左上、右上、右下、左下，按显示位置排）。
    func displayCorners(of quad: Quad) -> [CGPoint] {
        PhotoScanBatch.displayQuad(quad, width: photoWidth, height: photoHeight, quarters: quarters).corners.map { CGPoint(x: $0.x, y: $0.y) }
    }

    /// 调框页拖出来的四个显示角（任意顺序）→ 照片方位的框。
    func photoQuad(fromDisplayCorners corners: [CGPoint]) -> Quad {
        PhotoScanBatch.photoQuad(fromDisplay: PhotoScanBatch.orderedQuad(corners.map { Pt(Double($0.x), Double($0.y)) }),
                                 width: photoWidth, height: photoHeight, quarters: quarters)
    }

    /// 整张照片在显示坐标里的四个角（“整张”按钮）。
    var fullDisplayCorners: [CGPoint] {
        let s = displaySize
        return [CGPoint(x: 0, y: 0), CGPoint(x: s.width, y: 0), CGPoint(x: s.width, y: s.height), CGPoint(x: 0, y: s.height)]
    }

    /// 显示框能不能点“完成”：凸、面积不小于照片的 5%。
    func isValidFrame(displayCorners corners: [CGPoint]) -> Bool {
        guard corners.count == 4 else { return false }
        let q = Quad(corners.map { Pt(Double($0.x), Double($0.y)) })
        return PhotoScanBatch.isValidFrame(q, photoWidth: photoWidth, photoHeight: photoHeight)
    }
}

/// 云端看图辅助的接口（I2 的 PhotoScanCloudSuggester 实现）：给一张摆正的缩小照片（JPEG，长边 ≤ 1024），
/// 返回四个角在这张图上的像素坐标（顺序不限）；失败、没配置、用户没开都返回 nil，会话静默忽略。
/// 本机核对和换算回照片坐标由会话做（`PhotoScanBatch.validatedAIQuad`）。
protocol PhotoScanQuadSuggesting: Sendable {
    func suggestQuad(jpeg: Data, imageWidth: Int, imageHeight: Int) async -> [CGPoint]?
}

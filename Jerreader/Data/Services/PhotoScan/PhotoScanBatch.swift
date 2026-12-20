// Jerreader 2.10.0 拍照导入：一批照片的纯逻辑（顺序、批内方向回填、提示、四角校验、转正坐标换算）。
//
// 只依赖 Foundation 和 Core/ 里的几何类型，不碰图像、文件、界面，所以能放进 host-test 套件 `scan-core` 直接测。
// 规则出处：docs/ 里的 R5 两端共用设计第 1 节（处理流程）和第 6 节（调框页）。安卓的 PhotoScanBatch.kt 写同一套。

import Foundation

/// 每张照片两步。fraction 表示整批进度，校对页各阶段按本阶段已完成的张数显示。
struct PhotoScanProgress: Equatable, Sendable {
    enum Phase: String, Sendable { case analyzing, scanning, checkingOrientation, suggesting }
    var phase: Phase = .analyzing
    var processed = 0
    var total = 0
    var unitsDone = 0
    var unitsTotal = 0
    var fraction: Double { unitsTotal > 0 ? min(1, Double(unitsDone) / Double(unitsTotal)) : 0 }
    var text: String {
        switch phase {
        case .checkingOrientation: "正在复核照片方向…"
        case .suggesting: "正在核对边框建议…"
        case .analyzing: "正在查找页面边框 \(min(unitsDone, total))/\(total)"
        case .scanning where processed == 0 && total > 0: "正在处理第 1 张，共 \(total) 张"
        case .scanning: "已处理 \(processed)/\(total)"
        }
    }
}

/// 排序用的键：拍摄时间（EXIF DateTimeOriginal，没有为 nil）和选取顺序。
struct PhotoScanOrderKey: Sendable {
    var captureTime: Date?
    var pickIndex: Int
    init(captureTime: Date?, pickIndex: Int) { self.captureTime = captureTime; self.pickIndex = pickIndex }
}

enum PhotoScanBatch {
    /// 方向判不出（完全没有识字证据）时，页面上的提示。和核心 `QualityReport.hints` 里的同一句。
    static let doubtfulOrientationHint = "这页没认出字，方向是按同批其它页定的，请确认"
    /// 没有任何提示时卡片上写的字。
    static let neutralHint = "已自动矫正"
    /// 调框页：框的面积至少占照片这么多才能点“完成”。
    static let minFrameAreaFraction = 0.05
    /// 云端建议框：面积至少占照片这么多，出图不超过这么多（占边长）。
    static let minAIQuadAreaFraction = 0.10
    static let maxAIQuadOverflow = 0.02
    /// 交给核心前照片缩到的长边。
    static let workLongSide = 3200
    /// 单次最多加入的张数（相册多选的上限）。
    static let maxPhotos = 100

    // MARK: - 顺序

    /// 按拍摄时间排，同时间按选取顺序。只要有一张没有拍摄时间，整批按选取顺序（混排没有可靠的办法）。
    /// 返回 `items` 的新顺序（稳定）。
    static func order<T>(_ items: [T], key: (T) -> PhotoScanOrderKey) -> [T] {
        let keys = items.map(key)
        let allTimed = !keys.isEmpty && keys.allSatisfy { $0.captureTime != nil }
        let idx = items.indices.sorted { a, b in
            let ka = keys[a], kb = keys[b]
            if allTimed, let ta = ka.captureTime, let tb = kb.captureTime, ta != tb { return ta < tb }
            if ka.pickIndex != kb.pickIndex { return ka.pickIndex < kb.pickIndex }
            return a < b
        }
        return idx.map { items[$0] }
    }

    // MARK: - 批内长宽比、方向回填

    /// 批内页面长宽比：各张估计的中位数（核心 `batchPageAspect`，不到 3 张得 nil）。
    static func batchAspect(_ estimates: [Double?]) -> Double? { batchPageAspect(estimates.compactMap { $0 }) }

    /// 批内多数方向：只数“有把握”的；票数最高的那个（并列取靠前的）；一票都没有得 nil。
    static func majorityOrientation(votes: [(quarters: Int, confident: Bool)]) -> Int? {
        var count = [0, 0, 0, 0]
        for v in votes where v.confident { count[((v.quarters % 4) + 4) % 4] += 1 }
        guard let best = count.indices.max(by: { count[$0] < count[$1] }), count[best] > 0 else { return nil }
        return best
    }

    /// 判方向“完全没证据”：四个方向的识字分最高也不到 3。
    static func noOrientationEvidence(scores: [Double?]) -> Bool {
        (scores.compactMap { $0 }.max() ?? 0) < 3
    }

    /// 要不要按批内多数方向整张重跑：没把握、完全没证据、自己判的方向和多数不同。
    /// 有弱证据（3–6 分）的保留自己的判断（评测第 2 轮 25 号 5:0 判对了却被多数改错）。
    static func needsOrientationFallback(confident: Bool, scores: [Double?], predicted: Int, majority: Int) -> Bool {
        !confident && noOrientationEvidence(scores: scores) && predicted != majority
    }

    // MARK: - 提示

    /// 核心里和“框、方向”有关的质量提示（没拍全、背景接近、方向没证据）：用户调过框的页不再显示。
    private static func qualityHints(_ set: (inout QualityReport) -> Void) -> [String] {
        var q = QualityReport()
        set(&q)
        return q.hints
    }
    private static let framingHints: Set<String> = Set(qualityHints { $0.pageCutOff = true; $0.lowContrastBackground = true; $0.orientationUnsure = true })
    private static let cutOffHint = qualityHints { $0.pageCutOff = true }[0]
    private static let lowContrastHint = qualityHints { $0.lowContrastBackground = true }[0]
    private static let fingerHint = qualityHints { $0.fingerOverContent = true }[0]

    /// 找边原因（核心 `findPageQuad` 的原话）→ 校对页和调框页上的整句。两端同一份文字。
    static func reasonText(_ reason: String) -> String {
        switch reason {
        case "没找到页面": return "没找到页面，请手动调整边框"
        case "四角置信度低": return "四角不太确定，请确认边框"
        case "背景和纸颜色接近": return "背景和纸颜色接近，请确认边框"
        case "手指压画面": return "手指挡住了部分画面，建议重拍"
        case "页面没拍全": return "这一页没拍全，建议重拍"
        default: return reason
        }
    }

    /// 一页的提示文字，顺序：质量提示（核心给的顺序）→ 方向存疑 → 找边原因（和质量提示重复的不再加）。
    /// 找边原因只在建议调整时才出，且用整句（`reasonText`）。
    /// `userAdjusted`：用户已经手动调过框，只留和框、方向无关的提示（糊、暗、反光、手指），方向存疑和找边原因都不再列。
    static func hints(quality: [String], reasons: [String], suggestAdjust: Bool, orientationDoubtful: Bool,
                      userAdjusted: Bool = false) -> [String] {
        var out: [String] = []
        for h in quality where !(userAdjusted && framingHints.contains(h)) { out.append(h) }
        if userAdjusted { return out }
        if orientationDoubtful && !out.contains(doubtfulOrientationHint) { out.append(doubtfulOrientationHint) }
        if suggestAdjust {
            for r in reasons {
                let duplicate = (r == "背景和纸颜色接近" && quality.contains(lowContrastHint))
                    || (r == "页面没拍全" && quality.contains(cutOffHint))
                    || (r == "手指压画面" && quality.contains(fingerHint))
                if duplicate { continue }
                let text = reasonText(r)
                if !out.contains(text) { out.append(text) }
            }
        }
        return out
    }

    /// 调框页顶部一行：没调过框时，建议调整就写第一条找边原因的整句；否则页上要留意就写第一条提示；其余 nil（用默认说明）。
    static func frameCaption(userAdjusted: Bool, suggestAdjust: Bool, reasons: [String], needsAttention: Bool, hints: [String]) -> String? {
        guard !userAdjusted else { return nil }
        if suggestAdjust, let first = reasons.first { return reasonText(first) }
        if needsAttention, let first = hints.first { return first }
        return nil
    }

    /// 卡片上要提醒用户看一眼的页：找边建议调整、有质量提示、或方向存疑。
    static func needsAttention(suggestAdjust: Bool, hints: [String], orientationDoubtful: Bool) -> Bool {
        suggestAdjust || !hints.isEmpty || orientationDoubtful
    }

    /// 卡片上显示的一行字：第一条提示，没有写“已自动矫正”。
    static func displayHint(_ hints: [String]) -> String { hints.first ?? neutralHint }

    // MARK: - 四角

    /// 四个点排成照片方位的（左上、右上、右下、左下）：顺时针，从 x+y 最小的那个起。
    static func orderedQuad(_ pts: [Pt]) -> Quad {
        precondition(pts.count == 4)
        return Quad(orderClockwise(pts))
    }

    /// 四边形面积（绝对值）。
    static func area(_ q: Quad) -> Double { abs(q.signedArea) }

    /// 调框页“完成”能不能点：凸四边形，面积不小于照片的 5%。
    static func isValidFrame(_ q: Quad, photoWidth: Double, photoHeight: Double) -> Bool {
        q.isConvex && area(q) >= minFrameAreaFraction * photoWidth * photoHeight
    }

    /// 整张照片的框（“整张”按钮）。
    static func fullQuad(width: Double, height: Double) -> Quad {
        Quad(Pt(0, 0), Pt(width, 0), Pt(width, height), Pt(0, height))
    }

    /// 云端给的四角（发出去那张图的像素坐标，顺序不限）本机核对：凸四边形、面积 ≥ 10%、不出图 2% 以上。
    /// 通过的钳到图内，排成（左上、右上、右下、左下）；不通过得 nil。
    static func validatedAIQuad(_ pts: [Pt], imageWidth W: Double, imageHeight H: Double) -> Quad? {
        guard pts.count == 4, W > 0, H > 0 else { return nil }
        for p in pts {
            if !p.x.isFinite || !p.y.isFinite { return nil }
            if p.x < -maxAIQuadOverflow * W || p.x > (1 + maxAIQuadOverflow) * W { return nil }
            if p.y < -maxAIQuadOverflow * H || p.y > (1 + maxAIQuadOverflow) * H { return nil }
        }
        let q = orderedQuad(pts.map { Pt(min(max($0.x, 0), W), min(max($0.y, 0), H)) })
        guard q.isConvex, area(q) >= minAIQuadAreaFraction * W * H else { return nil }
        return q
    }

    /// 一页输出的页面映射（输出页坐标 → 照片坐标）取四角，排成照片方位。切成两页的照片里，
    /// 每页的初始框就是它；整张照片只有一页时用 `findPageQuad` 的框。
    static func quad(fromPageMap map: PageMap) -> Quad {
        orderedQuad([map.point(0, 0), map.point(1, 0), map.point(1, 1), map.point(0, 1)])
    }

    // MARK: - 转正坐标（调框页把照片摆正显示）

    /// 照片（宽 w、高 h）顺时针转 q 个 90° 后的尺寸。
    static func uprightSize(width w: Double, height h: Double, quarters q: Int) -> (width: Double, height: Double) {
        ((q % 2 + 2) % 2 == 0) ? (w, h) : (h, w)
    }

    /// 照片坐标 → 转正后的照片坐标。
    static func toUpright(_ p: Pt, width w: Double, height h: Double, quarters q: Int) -> Pt {
        rotatePoint90(p, w: w, h: h, quarters: q)
    }

    /// 转正后的照片坐标 → 照片坐标。
    static func fromUpright(_ p: Pt, width w: Double, height h: Double, quarters q: Int) -> Pt {
        let u = uprightSize(width: w, height: h, quarters: q)
        return rotatePoint90(p, w: u.width, h: u.height, quarters: (4 - ((q % 4) + 4) % 4) % 4)
    }

    /// 照片方位的框 → 转正后显示用的框（左上、右上、右下、左下，按显示的位置排）。
    static func displayQuad(_ q: Quad, width w: Double, height h: Double, quarters: Int) -> Quad {
        orderedQuad(q.corners.map { toUpright($0, width: w, height: h, quarters: quarters) })
    }

    /// 显示用的框（调框页拖出来的）→ 照片方位的框。
    static func photoQuad(fromDisplay q: Quad, width w: Double, height h: Double, quarters: Int) -> Quad {
        orderedQuad(q.corners.map { fromUpright($0, width: w, height: h, quarters: quarters) })
    }

    // MARK: - 转向

    /// 用户点“转 90°”：顺时针再转一次。
    static func nextRotation(_ steps: Int) -> Int { ((steps % 4) + 4 + 1) % 4 }
    /// 之后若再调框，核心的 orientationOverride = 自动方向 + 用户转的次数。
    static func effectiveOrientation(auto: Int, rotationSteps: Int) -> Int { (((auto + rotationSteps) % 4) + 4) % 4 }
}

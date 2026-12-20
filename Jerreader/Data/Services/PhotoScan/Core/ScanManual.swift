// Jerreader 2.10.0 拍照扫描参考实现 —— 手动调框（SPEC 6.4，12-10 用户提出）。
//
// 用户原话：“还有一种办法就是允许手动对选框进行调整，类似扫描全能王那样，这样的话可能会比自动识别更加精准”。
// - userDetection：用用户的四角代替自动找的框（手动四角始终为直边，曲面在成册编辑中单独调整），自动检测的肤色、主块掩膜和书缝边照留着给手指、残块、书沟增益用。
// - findPageQuad：只找框、不出图（编辑页显示初始框用），给出四角、置信度、是否建议用户调框和原因。

import Foundation

/// 用户四角（工作图坐标，照片方位）→ PageDetection。base 是自动检测结果（可为 nil），只借它的掩膜和书缝边。
public func userDetection(_ q: Quad, base: PageDetection?, workW: Int, workH: Int) -> PageDetection {
    let tol = 0.01 * Double(max(workW, workH))
    let W = Double(workW), H = Double(workH)
    func onFrame(_ a: Pt, _ b: Pt) -> Bool {
        (a.x < tol && b.x < tol) || (a.y < tol && b.y < tol) || (a.x > W - tol && b.x > W - tol) || (a.y > H - tol && b.y > H - tol)
    }
    func side(_ a: Pt, _ b: Pt) -> SideFit { SideFit(curve: .straight(a, b), support: 1, border: onFrame(a, b), curved: false) }
    let c = q.corners
    var d = PageDetection(quad: q, top: side(c[0], c[1]), right: side(c[1], c[2]), bottom: side(c[3], c[2]), left: side(c[0], c[3]),
                          score: 1, coarse: q, sideScores: [1, 1, 1, 1], extensionPenalty: 0)
    d.method = "user"
    if let b = base {
        d.analysisSize = b.analysisSize; d.bgMask = b.bgMask; d.mainMask = b.mainMask; d.skinMask = b.skinMask; d.gutterSide = b.gutterSide
    }
    return d
}

public struct PageQuadGuess {
    /// 原图坐标、照片方位的四角（左上、右上、右下、左下）。
    public var quad: Quad
    /// 0–1：没贴画面边的各边精修有效点比例的最小值（四边都贴边时 1）。
    public var confidence: Double
    public var suggestAdjust: Bool
    public var reasons: [String]
    /// 缩工作图、找框各花的毫秒。
    public var resizeMs: Double
    public var detectMs: Double
    public var alternative: Quad? = nil
    public var chosenWorkLong: Int? = nil
    // Keep the scalar only. Detection masks and resized pixels never enter the batch.
    public var aspectEstimate: Double? = nil
}

public struct QuadGuessParams {
    public var minConfidence = 0.15   // quad-1 校准：四角误差 >35‰ 的 10 张里 6 张置信度 <0.15，其余 4 张另有没拍全/背景接近的原因；0.5 会标 27/31
    public var fingerInside = 0.003     // 框内（四边各往里收 3%）肤色面积 / 框面积
    public init() {}
}

/// 只找框、不出图。找不到页面时返回整张照片的框并建议调框。
public func findPageQuad(_ src: RGBImage, options: ScanOptions = ScanOptions(), params: QuadGuessParams = QuadGuessParams(), estimateAspect: Bool = false) -> PageQuadGuess {
    var t0 = Date()
    let (ww, wh) = fitLongSide(src.width, src.height, options.workLong)
    let work = src.map { areaResize($0, to: ww, wh) }
    let s = Double(src.width) / Double(ww)
    let resizeMs = Date().timeIntervalSince(t0) * 1000
    t0 = Date()
    guard let d = detectPage(work: work, params: options.detector) else {
        let W = Double(src.width), H = Double(src.height)
        return PageQuadGuess(quad: Quad(Pt(0, 0), Pt(W, 0), Pt(W, H), Pt(0, H)), confidence: 0, suggestAdjust: true,
                             reasons: ["没找到页面"], resizeMs: resizeMs, detectMs: Date().timeIntervalSince(t0) * 1000)
    }
    var reasons: [String] = []
    let sides = [d.top, d.right, d.bottom, d.left]
    let conf = sides.filter { !$0.border }.map(\.support).min() ?? 1
    if conf < params.minConfidence { reasons.append("四角置信度低") }
    if d.method == "lines" { reasons.append("背景和纸颜色接近") }
    // 手指：伸到页外的肤色块，在框内（四边往里收 3%）占的面积
    let (aw, ah) = d.analysisSize
    if !d.skinMask.isEmpty && aw > 0 {
        let qs = d.quad.corners.map { Pt($0.x * Double(aw) / Double(ww), $0.y * Double(ah) / Double(wh)) }
        let sm = componentsOutside(d.skinMask, w: aw, h: ah, polygon: qs)
        let cx = qs.map(\.x).reduce(0, +) / 4, cy = qs.map(\.y).reduce(0, +) / 4
        let inner = qs.map { Pt(cx + 0.94 * ($0.x - cx), cy + 0.94 * ($0.y - cy)) }
        var n = 0, area = 0
        for y in 0..<ah { for x in 0..<aw {
            let p = Pt(Double(x) + 0.5, Double(y) + 0.5)
            guard pointInPolygon(p, qs) else { continue }
            area += 1
            if sm[y * aw + x] != 0 && pointInPolygon(p, inner) { n += 1 }
        } }
        if area > 0 && Double(n) > params.fingerInside * Double(area) { reasons.append("手指压画面") }
    }
    let tol = 0.01 * Double(max(ww, wh))
    let qc = d.quad.corners
    for k in 0..<4 {
        let a = qc[k], b = qc[(k + 1) % 4]
        let onFrame = (a.x < tol && b.x < tol) || (a.y < tol && b.y < tol) || (a.x > Double(ww) - tol && b.x > Double(ww) - tol) || (a.y > Double(wh) - tol && b.y > Double(wh) - tol)
        if sides[k].border || onFrame { reasons.append("页面没拍全"); break }
    }
    return PageQuadGuess(quad: d.quad.scaled(s), confidence: conf, suggestAdjust: !reasons.isEmpty, reasons: reasons,
                         resizeMs: resizeMs, detectMs: Date().timeIntervalSince(t0) * 1000,
                         aspectEstimate: estimateAspect ? detectedPageAspect(src, det: d, scale: s, options: options) : nil)
}

// A page extending far off the sensor or taking most of the frame can be
// a neighbouring leaf. Compare two independent detections before committing
// the scale. Re-run that scale for warping, so curved edges stay intact.
func reviewQuad(_ src: RGBImage, options: ScanOptions) -> PageQuadGuess {
    let primary = findPageQuad(src, options: options, estimateAspect: true)
    let width = Double(src.width), height = Double(src.height)
    func area(_ q: Quad) -> Double { abs(q.signedArea) / (width * height) }
    func excess(_ q: Quad) -> Double {
        q.corners.reduce(0.0) { best, p in
            let x = p.x / width, y = p.y / height
            return max(best, -x, x - 1, -y, y - 1)
        }
    }
    guard options.workLong >= 1200, max(src.width, src.height) > options.workLong * 9 / 10,
          area(primary.quad) > 0.87 || excess(primary.quad) > 0.09 || primary.confidence < 0.08
    else { return primary }
    var otherOptions = options
    otherOptions.workLong = options.workLong * 19 / 20
    let other = findPageQuad(src, options: otherOptions, estimateAspect: true)
    guard other.quad.isConvex, other.quad.minInteriorAngle >= 28,
          area(other.quad) >= max(0.32, area(primary.quad) * 0.58),
          other.confidence > 0, !other.reasons.contains("没找到页面") else { return primary }
    let delta = zip(primary.quad.corners, other.quad.corners).map { (a, b) in
        hypot((a.x-b.x)/width, (a.y-b.y)/height)
    }.max() ?? 0
    guard delta > 0.045 else { return primary }
    func rank(_ g: PageQuadGuess) -> Double {
        let edge = min(g.confidence, 0.5)
        return edge - 2 * excess(g.quad) - 5 * max(0, area(g.quad) - 0.82)
            - (g.reasons.contains("没找到页面") ? 1 : 0)
    }
    let switchScale = rank(other) > rank(primary) + 0.12
    var result = switchScale ? other : primary
    result.chosenWorkLong = switchScale ? otherOptions.workLong : options.workLong
    result.alternative = switchScale ? primary.quad : other.quad
    result.suggestAdjust = true
    result.reasons.append("有两个可能的边框，请确认")
    result.resizeMs = primary.resizeMs + other.resizeMs
    result.detectMs = primary.detectMs + other.detectMs
    return result
}

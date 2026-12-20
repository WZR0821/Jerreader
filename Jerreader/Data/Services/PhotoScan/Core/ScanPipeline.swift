// Jerreader 2.10.0 拍照扫描参考实现 —— 处理链（读入后的全部步骤）和判方向。
//
// 顺序（规格 6.2）：工作图（长边 1600，面积平均缩小）→ 分出页面 → 映射（透视 + 弯边，弯得够明显再柱面展平）
// → 判方向（小图四个方向识字）→ 全分辨率重采样 → 转正 → 跨页切分 → 质量提示 → 光照与增强。
// 识字由调用方提供（iOS/Mac 用系统识字，安卓用 ML Kit），核心只管怎么用分数做决定。

import Foundation

public struct ScanOptions {
    public var detector = DetectorParams()
    public var enhance = EnhanceParams()
    public var workLong = 1600
    public var maxOutputLong = 3000
    public var orientationLong = 1600
    public var flatten = true
    /// 弯边离弦的最大距离超过边长的这个比例才做柱面展平（B 档），否则只做透视（A 档）。
    public var flattenMinBow = 0.006
    public var splitSpreads = true
    public var rightToLeft = true         // 日漫：跨页时右页在前
    public var focal35: Double? = nil
    public var enhanceOutput = true
    /// 直接指定方向（批内回填用），nil 时自己判。
    public var orientationOverride: Int? = nil
    /// 深度展平（UVDoc）：有模型时走主路；没有模型或模型输出不可信时退回本地展平。
    public var deepFlatten = true
    /// 给 UVDoc 的裁块在四角外接框外扩的比例。
    public var cropMargin = 0.05
    /// 实验：裁块里本地主块以外涂深灰再给 UVDoc。
    public var maskCropBackground = false
    /// 被画面裁掉的边往外长（growToFrame）。第 5 轮实验：08、30、03 长错了边（书脊侧的主块带着邻页），19、27 该长的没长
    /// （本地主块没连到画面边），净效果不好，默认关。
    public var growCutOff = false
    public var preservePrintedEdges = false
    /// 展平后二次裁边（背景线、邻页谷，画格线护栏）和手指填白。
    public var postTrim = true
    /// 是否真的按 trimFlattened 的结果裁。第 5 轮几何指标：裁边让背景均值 0.98%→0.88%，切掉的页面 7.4%→8.8%（18 到 24.5%），
    /// 得不偿失，默认不裁，只在白边上填纸色（手指、背景、邻页残条）。
    public var trimInsets = false
    /// 第 6 轮试过只裁书沟一侧（背景线、邻页谷，最多 4%）：背景 0.98→0.91%，切掉 7.40→7.91%，本该治的 09、11 没变。默认关。
    public var gutterTrim = false
    public var gutterTrimMax = 0.04
    public var trim = TrimParams()
    /// 第 7 轮：白行取证的边带填白、边上小指尖扩散补平的面积上限（页面比例）。
    public var junkFill = true
    public var junk = JunkFillParams()
    public var fingerInpaintMax = 0.01
    /// 书沟折线几何夹（白行法在书沟一侧没出手时）；tol 按工作图长边比例。
    public var gutterClip = false   // 第 7 轮校准：02（干净页）上会填掉 5% 页面、缺墨 0.1→2%，本地书沟边太直太紧，默认关
    /// 没有画格线的边（出血）上，残块和手指按多深算“白边”。第 6 轮是 4%；第 7 轮校准 18、26 出血边被填掉 4–6% 的画（缺墨 +3–4%），改 0：出血边不填。
    public var noFrameFill = 0.0
    public var fillFrameMax = 0.08
    /// 手指只认有一部分伸到页面四边形以外的肤色块。
    public var skinBorderOnly = true
    /// 手动调框（SPEC 6.4）：用户给的四角，原图坐标、照片方位（左上、右上、右下、左下）。给了就不用自动找的框；
    /// 这个框是硬边界：输出像素来源落在框外的填纸白，输出裁到框内区域的外接矩形。方向用 orientationOverride 给。
    public var userQuad: Quad? = nil
    /// 评测用：留下补手指前的页面和手指掩膜。
    public var keepDebug = false
    /// “主块以外”残块：画格线以外那部分有墨比例超过这个就不填。
    public var npMaxInk = 0.03
    public var gutterClipTol = 0.004
    /// 页面长宽比（宽/高，转正后）。批内导入时传本批的中位数；nil 用这张自己的估计。
    public var pageAspect: Double? = nil
    public init() {}
}

public struct OrientationDecision {
    public var quarters: Int              // 矫正后的页面要顺时针转几个 90°
    public var scores: [Double?]          // 四个方向的识字分（没识的为 nil）
    public var confident: Bool
}

public struct ScanPage {
    public var image: RGBImage
    public var isGray: Bool
    public var enhance: EnhanceInfo
}

public struct ScanResult {
    public var detection: PageDetection?
    public var map: PageMap?              // 原图坐标、照片方位的映射（展平后的）
    public var flattened: Bool
    public var orientation: OrientationDecision
    public var pages: [ScanPage]
    public var quality: QualityReport
    public var spreadSplitX: Int?
    public var timings: [String: Double] = [:]   // 毫秒
    /// 每页输出到原图的映射（转正后页面坐标 → 原图连续坐标，含裁边），点按回原图、评测都用它。
    public var pageMaps: [PageMap] = []
    /// 走了深度展平（UVDoc）。
    public var deep = false
    /// 本地估的页面长宽比（宽/高，转正后），批内取中位数用。
    public var aspectEstimate: Double = 0
    /// 展平后二次裁边的结果（调试、评测用）。
    public var trim: TrimResult?
    /// 没填掉（压到画面）的贴边手指面积占页面的比例。
    public var fingerArea = 0.0
    /// 第 7 轮：边带填白线（上右下左，沿边 t → 深度比例 a + b·t）。
    public var junkLines: [(a: Double, b: Double)?] = [nil, nil, nil, nil]
    /// 第 7 轮：书沟折线几何夹出过手。
    public var gutterClipped = false
    /// 第 7 轮：压到画面的贴边肤色块总面积（页面比例）和其中扩散补平的块数。
    public var fingerContentArea = 0.0
    public var fingerInpainted = 0
    /// 评测用（options.keepDebug）：补手指之前的页面、压画面的肤色块掩膜（分析图尺寸，覆盖整页）。
    public var debugPrefill: RGBImage? = nil
    public var debugFingerMask: (mask: [Bool], w: Int, h: Int)? = nil
    /// 填过的像素（分析图尺寸 w×h，覆盖增强前的整页）和那时的页面映射；评测算“缺墨”用。
    public var fillLog: (mask: [Bool], w: Int, h: Int, map: PageMap)?
}

/// 判方向（重排竖排字 + 读出的行方向）。
/// 1. 先按“单页是竖的”取让页面变竖的方向 a，重排、识字：正向字数 up、倒向字数 down。
///    大的 ≥ 3 且 ≥ 小的 3 倍（一边倒）：up 大取 a，down 大取 a+2，定了。
/// 2. 不然再试 a+1（横过来的两种），证据打 0.6 折（单页多半是竖的），四个方向里取分最高的。
/// 3. 最高分 < 3：没把握，用 fallback（批内多数或拍摄方向），校对页提示。
/// scores[q] = 支持“顺时针转 q 次”的字数（第二组已打折）。
public func decideOrientation(_ page: RGBImage, fallback: Int = 0,
                              read: (Plane) async -> [TextObservation]) async -> OrientationDecision {
    var scores = [Double?](repeating: nil, count: 4)
    let a = page.width > page.height ? 1 : 0
    // 先只用重排（竖排）证据；够决定（≥ 6 分且 3 倍于反向）就不再整页直读，省一次识字（约 0.7 秒）。
    let pa = rotate90(page, quarters: a)
    let e0 = await orientationEvidence(pa, direct: false, read: read)
    if max(e0.up, e0.down) >= 6 && max(e0.up, e0.down) >= 3 * min(e0.up, e0.down) {
        scores[a] = e0.up; scores[(a + 2) % 4] = e0.down
        return OrientationDecision(quarters: e0.up >= e0.down ? a : (a + 2) % 4, scores: scores, confident: true)
    }
    let ed = await orientationEvidence(pa, restack: false, read: read)
    let e1 = (up: e0.up + ed.up, down: e0.down + ed.down, columns: e0.columns)
    scores[a] = e1.up; scores[(a + 2) % 4] = e1.down
    let hi = max(e1.up, e1.down), lo = min(e1.up, e1.down)
    if hi >= 3 && hi >= 3 * lo {
        return OrientationDecision(quarters: e1.up >= e1.down ? a : (a + 2) % 4, scores: scores, confident: hi >= 6)
    }
    let b = (a + 1) % 4
    let e2 = await orientationEvidence(rotate90(page, quarters: b), read: read)
    scores[b] = 0.6 * e2.up; scores[(b + 2) % 4] = 0.6 * e2.down
    var bestQ = 0
    for q in 1..<4 where (scores[q] ?? 0) > (scores[bestQ] ?? 0) { bestQ = q }
    let sorted = scores.map { $0 ?? 0 }.sorted(by: >)
    if sorted[0] < 3 { return OrientationDecision(quarters: fallback, scores: scores, confident: false) }
    return OrientationDecision(quarters: bestQ, scores: scores, confident: sorted[0] >= 6 && sorted[0] >= 2 * sorted[1])
}

/// 把工作图坐标的映射换到原图坐标。
struct ScaledMap: PageMap {
    let base: PageMap
    let s: Double
    func point(_ u: Double, _ v: Double) -> Pt { base.point(u, v) * s }
}

/// 弯边离弦的最大距离。
func bow(_ c: EdgeCurve) -> Double {
    guard let a = c.points.first, let b = c.points.last, c.points.count > 2 else { return 0 }
    return c.points.map { distanceToSegment($0, a, b) }.max() ?? 0
}

/// 页面映射在原图上的输出尺寸（不放大，长边不超过 maxLong）及超采样比。
func outputSize(_ m: PageMap, cylinder: CylinderMap?, maxLong: Int) -> (Int, Int, Double) {
    var (w, h) = mappedSize(m)
    if let c = cylinder {
        // 以最长的母线（离镜头最近的那条）为尺度
        let base = c.base
        var href = 0.0
        for i in 0...64 {
            let t = Double(i) / 64
            let len = c.axis == 0 ? base.point(t, 0).dist(base.point(t, 1)) : base.point(0, t).dist(base.point(1, t))
            href = max(href, len)
        }
        if c.axis == 0 { h = href; w = href * c.aspect } else { w = href; h = href / c.aspect }
    }
    let s = min(1, Double(maxLong) / max(w, h))
    return (max(16, Int((w * s).rounded())), max(16, Int((h * s).rounded())), 1 / s)
}

/// 深度展平模型：输入 uvModelInput 的 3×712×488，返回 2×45×31 网格；失败返回 nil。
public typealias FlattenModel = ([Float]) async -> [Float]?

/// 网格是否可信：值都是有限数且绝对值 ≤ 1.3，映射出的页面轮廓（折线围成的面积）占裁块 ≥ 25%。没有查翻折。
public func uvGridSane(_ g: GridMap) -> Bool {
    if g.grid.contains(where: { !$0.isFinite || abs($0) > 1.3 }) { return false }
    var o: [Pt] = []
    for i in 0...40 { o.append(g.point(Double(i) / 40, 0)) }
    for i in 0...40 { o.append(g.point(1, Double(i) / 40)) }
    for i in 0...40 { o.append(g.point(1 - Double(i) / 40, 1)) }
    for i in 0...40 { o.append(g.point(0, 1 - Double(i) / 40)) }
    var area = 0.0
    for i in 0..<o.count { let a = o[i], b = o[(i + 1) % o.count]; area += a.x * b.y - b.x * a.y }
    area = abs(area) / 2
    return area >= 0.25 * Double(g.rect.w * g.rect.h)
}

/// UVDoc may end inside a printed panel. Read sparse strips *outside* the
/// prediction before expanding it. The binding requires separate ink evidence.
func retainingPaper(_ grid: GridMap, source: RGBImage, gutter: Int) -> GridMap {
    let q = grid.quarters, w = Double(source.width), h = Double(source.height)
    let (width, height) = q % 2 == 0 ? (w, h) : (h, w)
    guard height > width, width >= 240 else { return grid }
    let binding = gutter < 0 ? -1 : (gutter + q) % 4
    func paper(_ x: Double, _ y: Double) -> Bool {
        guard x >= 0, y >= 0, x < width, y < height else { return false }
        let p = rotatePoint90(Pt(x, y), w: width, h: height, quarters: (4 - q) % 4)
        let radius = max(1, Int(height / 540))
        var r = 0.0, g = 0.0, b = 0.0, g2 = 0.0
        for dy in -radius...radius {
            for dx in -radius...radius {
                let i = Int(p.x) + dx, j = Int(p.y) + dy
                let green = Double(source.g.at(i, j))
                r += Double(source.r.at(i, j))
                g += green
                b += Double(source.b.at(i, j))
                g2 += green * green
            }
        }
        let count = Double((2 * radius + 1) * (2 * radius + 1))
        let mean = g / count
        return mean > 123 && r - g < 37 * count && r - b >= -6 * count && g2 / count - mean * mean < 1225
    }
    // A line of type crossing the binding-side crop gives several short
    // ink runs, with lighter paper on both sides. A solid spine does not.
    func bindingMargin(_ side: Int) -> Double {
        let sign = side == 3 ? -1.0 : 1.0
        var last = false, runs = 0, peak = 0
        var across: Float = 0
        for i in 0..<300 {
            let t = 0.02 + Double(i) * 0.96 / 299
            let point = grid.point(side == 3 ? 0 : 1, t)
            let p = rotatePoint90(point, w: w, h: h, quarters: q)
            func sample(_ offset: Int) -> Float {
                let r = rotatePoint90(Pt(p.x + Double(offset) * sign * width / 1000, p.y),
                                      w: width, h: height, quarters: (4 - q) % 4)
                return source.g.at(Int(r.x), Int(r.y))
            }
            var outer: Float = 0, inner: Float = 0, center: Float = 255
            for k in -8...0 { inner = max(inner, sample(k)) }
            for k in -3...3 { center = min(center, sample(k)) }
            for k in 9...24 { outer = max(outer, sample(k)) }
            // A brightening beyond the spine suggests the opposite page.
            across += sample(12) + sample(20) - sample(-10) - sample(-6)
            let ink = inner >= 65 && outer >= 58 && center < min(70, 0.6 * min(inner, outer))
            if i % 50 == 0 { runs = 0 }
            if ink && !last { runs += 1; peak = max(peak, runs) }
            last = ink
        }
        return peak >= 4 && across <= 2 * 300 * 3 ? 0.022 : 0
    }
    func depth(_ side: Int) -> Double {
        if side == binding { return side % 2 == 1 ? bindingMargin(side) : 0 }
        let vertical = side % 2 == 0
        if !vertical && (binding != (side + 2) % 4 || gutter < 0) { return 0 }
        let edge = side == 0 || side == 3 ? 0.0 : 1.0
        let sign = edge == 0 ? -1.0 : 1.0
        let points = (1...19).map { k -> Pt in
            let t = Double(k) / 20
            let original = vertical ? grid.point(t, edge) : grid.point(edge, t)
            return rotatePoint90(original, w: w, h: h, quarters: q)
        }
        func votes(_ fraction: Double) -> Int {
            let dx = vertical ? 0 : width * fraction * sign
            let dy = vertical ? height * fraction * sign : 0
            return points.filter { paper($0.x + dx, $0.y + dy) }.count
        }
        // Only recover a lateral strip when a broad area of paper is present
        // all the way towards the outer edge, away from a known spine.
        if !vertical {
            guard votes(0.012) >= 7, votes(0.045) >= 6, votes(0.09) >= 6 else { return 0 }
            return 0.115
        }
        guard votes(0.012) >= 6, votes(0.025) >= 5 else { return 0 }
        if votes(0.045) >= 8 { return 0.065 }
        return 0.029
    }
    let top = depth(0), right = depth(1), bottom = depth(2), left = depth(3)
    guard top + bottom + left + right > 0 else { return grid }
    let cols = UVDoc.gridW, rows = UVDoc.gridH
    let (cw, ch) = grid.uprightSize
    func upright(_ u: Double, _ v: Double) -> Pt {
        rotatePoint90(grid.point(u, v), w: w, h: h, quarters: q)
    }
    // Interpolate the two end displacements across a column/row. Using
    // each interior point's own clearance here can collapse the outer cells.
    let across = (0..<cols).map { i -> (Double, Double) in
        let u = Double(i) / Double(cols - 1)
        return (min(top * height, max(0, upright(u, 0).y)),
                min(bottom * height, max(0, height - upright(u, 1).y)))
    }
    var adjusted = grid.grid
    for y in 0..<rows {
        let v = Double(y) / Double(rows - 1)
        let a = min(left * width, max(0, upright(0, v).x))
        let b = min(right * width, max(0, width - upright(1, v).x))
        for x in 0..<cols {
            let u = Double(x) / Double(cols - 1)
            let dx = u * b - (1 - u) * a
            let dy = v * across[x].1 - (1 - v) * across[x].0
            adjusted[y * cols + x] += Float(2 * dx / (cw - 1))
            adjusted[rows * cols + y * cols + x] += Float(2 * dy / (ch - 1))
        }
    }
    let proposed = GridMap(grid: adjusted, rect: grid.rect, quarters: q)
    func node(_ i: Int) -> Pt {
        Pt(Double(adjusted[i]), Double(adjusted[i + rows * cols]))
    }
    for y in 0..<(rows - 1) {
        for x in 0..<(cols - 1) {
            let i = y * cols + x
            let a = node(i), b = node(i + 1), c = node(i + cols + 1), d = node(i + cols)
            guard cross(b - a, d - a) > 0, cross(c - b, a - b) > 0,
                  cross(d - c, b - c) > 0, cross(a - d, c - d) > 0 else { return grid }
        }
    }
    return uvGridSane(proposed) ? proposed : grid
}

/// 本地映射（照片方位）：透视 + 弯边，弯得够明显再柱面展平。det 为 nil 时整张图内收 2%。workScale = 原图宽 / 工作图宽。
public func localPageMap(_ src: RGBImage, det: PageDetection?, workScale s: Double, options: ScanOptions) -> (PageMap, CylinderMap?) {
    var map: PageMap
    if let d = det, let m = d.pageMap() {
        map = ScaledMap(base: m, s: s)
    } else {
        // 没找到：整张图内收 2% 当页面
        let iw = Double(src.width), ih = Double(src.height)
        map = QuadMap(Quad(Pt(0.02 * iw, 0.02 * ih), Pt(0.98 * iw, 0.02 * ih), Pt(0.98 * iw, 0.98 * ih), Pt(0.02 * iw, 0.98 * ih)))!
    }
    // B 档：柱面展平
    var cylinder: CylinderMap?
    if options.flatten, let d = det {
        let tb = max(bow(d.top.curve) / max(1, d.quad.tl.dist(d.quad.tr)), bow(d.bottom.curve) / max(1, d.quad.bl.dist(d.quad.br)))
        let lr = max(bow(d.left.curve) / max(1, d.quad.tl.dist(d.quad.bl)), bow(d.right.curve) / max(1, d.quad.tr.dist(d.quad.br)))
        // 书缝已知：头边、尾边是和书缝相邻的两条边。书缝在上/下 → 左右两边弯 → 沿 v 展平（axis 1）；
        // 书缝在左/右 → 上下两边弯 → 沿 u 展平（axis 0）。书缝不知道时按哪一对弯得厉害。
        var axis = tb >= lr ? 0 : 1
        var bowNeeded = max(tb, lr)
        if d.gutterSide == 0 || d.gutterSide == 2 { axis = 1; bowNeeded = lr }
        if d.gutterSide == 1 || d.gutterSide == 3 { axis = 0; bowNeeded = tb }
        if bowNeeded >= options.flattenMinBow {
            let f = focalPixels(width: src.width, height: src.height, focal35: options.focal35)
            let c = CylinderMap(base: map, axis: axis, focal: f, center: Pt(Double(src.width) / 2, Double(src.height) / 2))
            // 估出来的长宽比离谱（> 2.2 或 < 0.45）就不展平，退回透视
            if c.aspect > 0.45 && c.aspect < 2.2 { cylinder = c; map = c }
        }
    }
    return (map, cylinder)
}

/// 不识字、不跑模型，只估这张的页面长宽比（宽/高，取竖放：短边/长边）。批内导入先对每张调一次、取中位数，
/// 再作为 ScanOptions.pageAspect 传给 scanPhoto（UVDoc 的网格不带长宽比，单张透视估的又不稳）。
public func estimatePageAspect(_ src: RGBImage, options: ScanOptions = ScanOptions()) -> Double? {
    let (ww, wh) = fitLongSide(src.width, src.height, options.workLong)
    let work = src.map { areaResize($0, to: ww, wh) }
    guard let det = detectPage(work: work, params: options.detector) else { return nil }
    return detectedPageAspect(src, det: det, scale: Double(src.width) / Double(ww), options: options)
}

func detectedPageAspect(_ src: RGBImage, det: PageDetection, scale: Double, options: ScanOptions) -> Double {
    let (m, c) = localPageMap(src, det: det, workScale: scale, options: options)
    let (w, h, _) = outputSize(m, cylinder: c, maxLong: options.maxOutputLong)
    return Double(min(w, h)) / Double(max(w, h))
}

/// 批内长宽比：各张估计的中位数（只用 0.5–0.95 之间的，跨页、找边失败的不算）；不到 3 张返回 nil。
public func batchPageAspect(_ estimates: [Double]) -> Double? {
    let v = estimates.filter { $0 > 0.5 && $0 < 0.95 }.sorted()
    if v.count < 3 { return nil }
    return v.count % 2 == 1 ? v[v.count / 2] : (v[v.count / 2 - 1] + v[v.count / 2]) / 2
}

public func scanPhoto(_ src: RGBImage, options: ScanOptions = ScanOptions(), orientationFallback: Int = 0,
                      model: FlattenModel? = nil,
                      read: (Plane) async -> [TextObservation]) async -> ScanResult {
    var timings: [String: Double] = [:]
    var t0 = Date()
    func lap(_ k: String) { timings[k] = Date().timeIntervalSince(t0) * 1000; t0 = Date() }
    let (ww, wh) = fitLongSide(src.width, src.height, options.workLong)
    let work = src.map { areaResize($0, to: ww, wh) }
    lap("work")
    var det = detectPage(work: work, params: options.detector)
    let s = Double(src.width) / Double(ww)
    if let uq = options.userQuad { det = userDetection(uq.scaled(1 / s), base: det, workW: ww, workH: wh) }
    lap("detect")
    let (map, cylinder) = localPageMap(src, det: det, workScale: s, options: options)
    lap("map")
    // 判方向：用工作图重采样一张小图
    let (ow, oh, _) = outputSize(map, cylinder: cylinder, maxLong: options.orientationLong)
    let workMap = ScaledMap(base: map, s: 1 / s)
    let small = warpPage(work, map: workMap, outW: ow, outH: oh, sourceScale: 1)
    var quality = assessQuality(small.luma())
    quality.lowContrastBackground = det?.method == "lines" || det == nil
    let orient: OrientationDecision
    if let q = options.orientationOverride {
        orient = OrientationDecision(quarters: q, scores: [nil, nil, nil, nil], confident: false)
    } else {
        orient = await decideOrientation(small, fallback: orientationFallback, read: read)
    }
    quality.orientationUnsure = options.orientationOverride == nil && (orient.scores.compactMap { $0 }.max() ?? 0) < 3
    lap("orientation")
    // 本地估的长宽比（转正后 宽/高）和页面像素尺寸
    let (fw, fh, sc) = outputSize(map, cylinder: cylinder, maxLong: options.maxOutputLong)
    let aspectEst = orient.quarters % 2 == 0 ? Double(fw) / Double(fh) : Double(fh) / Double(fw)
    // 深度展平：外扩裁块 → 转正 → UVDoc → 网格映射
    var extendedPaper = false
    var recoveredBinding = false
    var deepMap: GridMap?
    if let model = model, options.deepFlatten, let d = det {
        let rect = uvCropRect(quad: d.quad.scaled(s), imageWidth: src.width, imageHeight: src.height, margin: options.cropMargin)
        var block = rotate90(src.map { crop($0, x0: rect.x0, y0: rect.y0, w: rect.w, h: rect.h) }, quarters: orient.quarters)
        if options.maskCropBackground && !d.mainMask.isEmpty {
            let (aw, ah) = d.analysisSize
            block = uvMaskBlock(block, rect: rect, quarters: orient.quarters, mask: d.mainMask, maskW: aw, maskH: ah,
                                srcW: src.width, srcH: src.height, dilate: max(1, Int(0.015 * Double(max(aw, ah)))))
        }
        lap("crop")
        if let g = await model(uvModelInput(block)), g.count == 2 * UVDoc.gridW * UVDoc.gridH {
            let gm = GridMap(grid: g, rect: rect, quarters: orient.quarters)
            if uvGridSane(gm) {
                deepMap = options.preservePrintedEdges && options.userQuad == nil && !options.growCutOff
                    ? retainingPaper(gm, source: src, gutter: d.gutterSide) : gm
                if let adjusted = deepMap {
                    extendedPaper = adjusted.grid != gm.grid
                    let side = d.gutterSide < 0 ? -1 : (d.gutterSide + orient.quarters) % 4
                    let x = side == 3 ? 0 : UVDoc.gridW - 1
                    recoveredBinding = (side == 1 || side == 3) && adjusted.grid[x] != gm.grid[x]
                }
            }
        }
        lap("model")
    }
    var page: RGBImage
    var upright: PageMap
    var cutOff = false
    if let gm = deepMap {
        var m: PageMap = gm
        // 被画面裁掉的边往外长到画面边
        if options.growCutOff, let d = det, !d.mainMask.isEmpty {
            let (aw, ah) = d.analysisSize
            // 只在本地找边认为贴着画面边框的边上长（第 5 轮试过不加这条：08、30 的主块带着邻页，长进了背景 12%）
            var allowed = [false, false, false, false]
            let sides = [d.top, d.right, d.bottom, d.left]
            let Wd = Double(work.width), Hd = Double(work.height), tol = 0.02 * max(Wd, Hd)
            let qc = d.quad.corners
            for k in 0..<4 {
                let a = qc[k], b = qc[(k + 1) % 4]
                let nearFrame = (a.x < tol && b.x < tol) || (a.y < tol && b.y < tol) || (a.x > Wd - tol && b.x > Wd - tol) || (a.y > Hd - tol && b.y > Hd - tol)
                if sides[k].border || nearFrame { allowed[(k + orient.quarters) % 4] = true }
            }
            var ext = growToFrame(gm, mask: d.mainMask, maskW: aw, maskH: ah, srcW: src.width, srcH: src.height)
            for k in 0..<4 where !allowed[k] { ext[k] = 0 }
            if ext.contains(where: { $0 > 0 }) {
                m = SubMap(base: gm, u0: -ext[3], u1: 1 + ext[1], v0: -ext[0], v1: 1 + ext[2])
                cutOff = true
            }
        }
        // 批内长宽比只给竖页、而且四边都在画面里的页用；跨页、被画面裁掉的页用自己估的（看得见的那部分的比例）
        let aspect = (aspectEst < 1.1 && !cutOff ? options.pageAspect : nil) ?? aspectEst
        let long = Double(max(fw, fh))
        let ow = aspect <= 1 ? max(16, Int((long * aspect).rounded())) : Int(long)
        let oh = aspect <= 1 ? Int(long) : max(16, Int((long / aspect).rounded()))
        page = warpPage(src, map: m, outW: ow, outH: oh, sourceScale: sc)
        upright = m
    } else {
        page = warpPage(src, map: map, outW: fw, outH: fh, sourceScale: sc)
        page = rotate90(page, quarters: orient.quarters)
        upright = RotatedMap(base: map, quarters: orient.quarters)
    }
    lap("warp")
    // 手动调框：框是硬边界。先把输出裁到“来源在框内”的外接矩形，再把框外的填纸白（软边）
    if let uq = options.userQuad {
        let poly = uq.corners
        let (bw, bh) = fitLongSide(page.width, page.height, 400)
        var x0 = bw, y0 = bh, x1 = -1, y1 = -1
        for y in 0..<bh { for x in 0..<bw {
            let p = upright.point((Double(x) + 0.5) / Double(bw), (Double(y) + 0.5) / Double(bh))
            if pointInPolygon(p, poly) { x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y) }
        } }
        if x1 >= x0 && y1 >= y0 {
            let u0 = Double(x0) / Double(bw), u1 = Double(x1 + 1) / Double(bw), v0 = Double(y0) / Double(bh), v1 = Double(y1 + 1) / Double(bh)
            if u0 > 0 || v0 > 0 || u1 < 1 || v1 < 1 {
                let px0 = Int(u0 * Double(page.width)), py0 = Int(v0 * Double(page.height))
                let pw = max(16, min(page.width - px0, Int(u1 * Double(page.width)) - px0))
                let ph = max(16, min(page.height - py0, Int(v1 * Double(page.height)) - py0))
                page = page.map { crop($0, x0: px0, y0: py0, w: pw, h: ph) }
                upright = SubMap(base: upright, u0: u0, u1: u1, v0: v0, v1: v1)
            }
            let (mw, mh) = fitLongSide(page.width, page.height, 400)
            var outside = [Bool](repeating: false, count: mw * mh)
            for y in 0..<mh { for x in 0..<mw {
                outside[y * mw + x] = !pointInPolygon(upright.point((Double(x) + 0.5) / Double(mw), (Double(y) + 0.5) / Double(mh)), poly)
            } }
            if outside.contains(true) { fillMaskSoft(&page, mask: outside, maskW: mw, maskH: mh, paper: paperColor(page)) }
        }
        lap("userQuad")
    }
    // 展平后二次裁边 + 手指（压在白边上的用纸色填，压到画面的出提示）
    var trimInfo: TrimResult?
    var fingerArea = 0.0
    var junkLines: [(a: Double, b: Double)?] = [nil, nil, nil, nil]
    var gutterClipped = false
    var fingerContentArea = 0.0, fingerInpainted = 0
    var debugPrefill: RGBImage? = nil
    var debugFingerMask: (mask: [Bool], w: Int, h: Int)? = nil
    var fillLog: (mask: [Bool], w: Int, h: Int, map: PageMap)?
    if options.postTrim {
        let (tw, th) = fitLongSide(page.width, page.height, options.trim.analysisLong)
        var np: [Bool]?
        var skin: [Bool]?
        if let d = det, !d.mainMask.isEmpty {
            let (aw, ah) = d.analysisSize
            let notMain = d.mainMask.map { $0 == 0 ? UInt8(1) : UInt8(0) }
            np = projectMask(map: upright, outW: tw, outH: th, mask: notMain, maskW: aw, maskH: ah, srcW: src.width, srcH: src.height, outside: false)
            if !d.skinMask.isEmpty {
                // 第 7 轮：手指是从画面外伸进来的——只留和照片边框连通的肤色块（15 号泛黄页上画里的肤色误检成手指）
                // 改：肤色块有一部分在检出的页面四边形以外（拿书的手指都伸到页外）；只连边框太严，28 号真手指会丢
                let qs = d.quad.corners.map { Pt($0.x * Double(aw) / Double(work.width), $0.y * Double(ah) / Double(work.height)) }
                let sm = options.skinBorderOnly ? componentsOutside(d.skinMask, w: aw, h: ah, polygon: qs) : d.skinMask
                skin = projectMask(map: upright, outW: tw, outH: th, mask: sm, maskW: aw, maskH: ah, srcW: src.width, srcH: src.height)
                // 手指不作为裁边依据（不为去手指裁内容），只填白边上的
                for i in 0..<(tw * th) where skin![i] { np![i] = false }
            }
        }
        let gs = det.map { $0.gutterSide >= 0 ? ($0.gutterSide + orient.quarters) % 4 : -1 } ?? -1
        let tr = trimFlattened(page, notPage: np, gutterSide: gs, params: options.trim)
        let W = page.width, H = page.height
        // 默认只裁书沟一侧（第 6 轮）：书沟已知时只裁那一边；不知道时左右两边只认“邻页谷”。最多 gutterTrimMax。
        var ins = tr.insets
        if !options.trimInsets {
            for k in 0..<4 {
                let keep = gs >= 0 ? (k == gs) : ((k == 1 || k == 3) && tr.reasons[k] == "邻页谷")
                ins[k] = keep && options.gutterTrim ? min(ins[k], options.gutterTrimMax) : 0
            }
        }
        let x0 = Int((ins[3] * Double(W)).rounded()), x1 = W - Int((ins[1] * Double(W)).rounded())
        let y0 = Int((ins[0] * Double(H)).rounded()), y1 = H - Int((ins[2] * Double(H)).rounded())
        if x1 - x0 >= W / 2 && y1 - y0 >= H / 2 && (x0 > 0 || y0 > 0 || x1 < W || y1 < H) {
            page = page.map { crop($0, x0: x0, y0: y0, w: x1 - x0, h: y1 - y0) }
            upright = SubMap(base: upright, u0: Double(x0) / Double(W), u1: Double(x1) / Double(W), v0: Double(y0) / Double(H), v1: Double(y1) / Double(H))
        }
        // 手指：裁后页面上，贴边的肤色块
        let cropped = page.width < W || page.height < H
        let crop0 = cropped ? (Double(x0) / Double(W), Double(y0) / Double(H), Double(x1 - x0) / Double(W), Double(y1 - y0) / Double(H)) : (0.0, 0.0, 1.0, 1.0)
        var log = [Bool](repeating: false, count: tw * th)
        if let uq = options.userQuad {
            for y in 0..<th { for x in 0..<tw where !pointInPolygon(upright.point((Double(x) + 0.5) / Double(tw), (Double(y) + 0.5) / Double(th)), uq.corners) { log[y * tw + x] = true } }
        }
        // 第 7 轮校准：18、26、13 的外框被误检在 11–16% 深（画里的横线），残块填色会填进画里 → 填色用的外框深度封顶 8%
        let fillFrame = tr.frameDepth.map { $0.map { min($0, options.fillFrameMax) } }
        // 第 7 轮：白行取证的边带填白（垃圾条贯通整条边，内容不会）
        if options.junkFill {
            // 第 9 轮：被画面裁掉的边上不许“外框当垃圾条”（18 右边 2.5% 深的真外框被填掉，缺墨 +2.05%）
            var cutPage = [false, false, false, false]
            if let d = det {
                let Wd = Double(work.width), Hd = Double(work.height), tol = 0.01 * max(Wd, Hd)
                let qc = d.quad.corners
                let sd = [d.top, d.right, d.bottom, d.left]
                for k in 0..<4 {
                    let a = qc[k], b = qc[(k + 1) % 4]
                    let onFrame = (a.x < tol && b.x < tol) || (a.y < tol && b.y < tol) || (a.x > Wd - tol && b.x > Wd - tol) || (a.y > Hd - tol && b.y > Hd - tol)
                    if sd[k].border || onFrame { cutPage[(k + orient.quarters) % 4] = true }
                }
            }
            var jr = junkStripEvidence(page, frameDepth: fillFrame, frameAsJunkAllowed: cutPage.map { !$0 }, params: options.junk)
            // The continuous line next to recovered type is often the panel border.
            if recoveredBinding && gs >= 0 { jr.lines[gs] = nil }
            if jr.lines.contains(where: { $0 != nil }) {
                let filled = applyJunkFill(&page, lines: jr.lines, paper: paperColor(page))
                for y in 0..<th { for x in 0..<tw where filled[min(page.height - 1, (y * page.height + page.height / 2) / th) * page.width + min(page.width - 1, (x * page.width + page.width / 2) / tw)] { log[y * tw + x] = true } }
            }
            junkLines = jr.lines
            // 次选：书沟一侧白行法没出手、本地检出了书沟边 → 来源落在书沟边外侧的填纸白
            if options.gutterClip, gs >= 0, jr.lines[gs] == nil, let d = det, d.gutterSide >= 0 {
                // 第 9 轮修：d.quad 是工作图坐标，页面映射是原图坐标（第 7 轮在 02 上填掉 5% 就是这个比例错了）
                let tol = options.gutterClipTol * Double(max(src.width, src.height))
                let cm = gutterClipMask(map: upright, quad: d.quad.scaled(s), quadGutter: d.gutterSide, pageSide: gs, outW: tw, outH: th,
                                        tol: tol, frameDepth: tr.frameDepth[gs])
                if cm.contains(true) {
                    fillMaskSoft(&page, mask: cm, maskW: tw, maskH: th, paper: paperColor(page))
                    for i in 0..<cm.count where cm[i] { log[i] = true }
                    gutterClipped = true
                }
            }
        }
        if ProcessInfo.processInfo.environment["DEBUG_FILL"] != nil { print("fill junk+clip", log.filter { $0 }.count, "/", log.count, "frame", tr.frameDepth.map { $0.map { String(format: "%.3f", $0) } ?? "-" }) }
        // 背景、邻页残条（主块以外、不是手指）：贴边、在画格线以外的块填纸色，不出提示
        if let n = np {
            // A page number can occupy much less than 3% of a recovered margin.
            let inkLimit = extendedPaper ? min(options.npMaxInk, 0.001) : options.npMaxInk
            _ = fillFingers(&page, skinFull: n, skinW: tw, skinH: th, cropFraction: crop0, frameDepth: fillFrame,
                            noFrameDepth: options.noFrameFill, maxInkFrac: inkLimit, fillLog: &log)
        }
        if ProcessInfo.processInfo.environment["DEBUG_FILL"] != nil { print("fill np", log.filter { $0 }.count, "/", log.count) }
        if options.keepDebug, skin != nil { debugPrefill = page }
        if let sk = skin {
            let f = fillFingers(&page, skinFull: sk, skinW: tw, skinH: th, cropFraction: crop0, frameDepth: fillFrame,
                                inpaintMax: options.fingerInpaintMax, noFrameDepth: options.noFrameFill, fillLog: &log)
            if f.coversContent { quality.fingerOverContent = true }
            fingerArea = f.residualFraction
            fingerContentArea = f.contentArea
            if options.keepDebug && !f.contentMask.isEmpty { debugFingerMask = (f.contentMask, tw, th) }
            fingerInpainted = f.inpainted
        }
        if ProcessInfo.processInfo.environment["DEBUG_FILL"] != nil { print("fill finger", log.filter { $0 }.count, "/", log.count) }
        trimInfo = tr
        fillLog = (log, tw, th, upright)
    }
    // 来源在照片外的部分（被画面裁掉的页）填纸色，不留拉长的边缘像素
    if cutOff {
        let (tw, th) = fitLongSide(page.width, page.height, options.trim.analysisLong)
        let off = offFrameMask(upright, outW: tw, outH: th, srcW: src.width, srcH: src.height)
        if off.contains(true) { fillMaskPaper(&page, mask: off, maskW: tw, maskH: th) }
    }
    // 第 7 轮：页面贴着画面边框（被裁掉）就提示重拍
    if let d = det {
        let Wd = Double(work.width), Hd = Double(work.height), tol = 0.01 * max(Wd, Hd)
        let qc = d.quad.corners
        let sides = [d.top, d.right, d.bottom, d.left]
        for k in 0..<4 {
            let a = qc[k], b = qc[(k + 1) % 4]
            let onFrame = (a.x < tol && b.x < tol) || (a.y < tol && b.y < tol) || (a.x > Wd - tol && b.x > Wd - tol) || (a.y > Hd - tol && b.y > Hd - tol)
            if sides[k].border || onFrame { quality.pageCutOff = true }
        }
    }
    lap("trim")
    var pieces: [RGBImage] = [page]
    var pieceMaps: [PageMap] = [upright]
    var splitX: Int?
    if options.splitSpreads, let (x, _) = findSpreadSplit(page.luma()) {
        let left = page.map { crop($0, x0: 0, y0: 0, w: x, h: $0.height) }
        let right = page.map { crop($0, x0: x, y0: 0, w: $0.width - x, h: $0.height) }
        let ux = Double(x) / Double(page.width)
        let lm = SubMap(base: upright, u0: 0, u1: ux, v0: 0, v1: 1), rm = SubMap(base: upright, u0: ux, u1: 1, v0: 0, v1: 1)
        pieces = options.rightToLeft ? [right, left] : [left, right]
        pieceMaps = options.rightToLeft ? [rm, lm] : [lm, rm]
        splitX = x
    }
    var pages: [ScanPage] = []
    var maps: [PageMap] = []
    for (k, p) in pieces.enumerated() {
        if options.enhanceOutput {
            let (e, info) = enhancePage(p, params: options.enhance)
            pages.append(ScanPage(image: e, isGray: info.isGray, enhance: info))
            // 增强里的裁边（四边各内收 trimFraction，按像素取整）
            let tx = Double(p.width - e.width) / 2 / Double(p.width), ty = Double(p.height - e.height) / 2 / Double(p.height)
            maps.append(SubMap(base: pieceMaps[k], u0: tx, u1: 1 - tx, v0: ty, v1: 1 - ty))
        } else {
            pages.append(ScanPage(image: p, isGray: false, enhance: EnhanceInfo()))
            maps.append(pieceMaps[k])
        }
    }
    lap("enhance")
    var result = ScanResult(detection: det, map: map, flattened: cylinder != nil, orientation: orient, pages: pages,
                            quality: quality, spreadSplitX: splitX, timings: timings)
    result.pageMaps = maps
    result.deep = deepMap != nil
    result.aspectEstimate = aspectEst
    result.trim = trimInfo
    result.fingerArea = fingerArea
    result.junkLines = junkLines
    result.gutterClipped = gutterClipped
    result.fingerContentArea = fingerContentArea
    result.debugPrefill = debugPrefill
    result.debugFingerMask = debugFingerMask
    result.fingerInpainted = fingerInpainted
    if fillLog == nil {
        let (tw, th) = fitLongSide(page.width, page.height, options.trim.analysisLong)
        fillLog = ([Bool](repeating: false, count: tw * th), tw, th, upright)
    }
    result.fillLog = fillLog
    return result
}

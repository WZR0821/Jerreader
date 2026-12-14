// Jerreader 2.10.0 拍照扫描参考实现 —— 分出页面（找四边、四角、弯边）。
//
// 两段：
// 1. 粗找（分析图，长边 480）：梯度点做方向受限的霍夫投票，取近横、近竖两组候选直线，加上四条画面边框
//    （页面被裁出画面时用）；枚举“两横两竖”组成的四边形，逐个打分，取最高分。
//    打分 = 四边的“边支持率”平均 − 角外延惩罚 + 面积奖励：
//    - 边支持率：沿边每 2 像素取一点，比较内外两侧 3 像素处的特征（亮度、黄蓝、红绿、纹理）；
//      差得够大、或者这一点是暗谷（书缝阴影），算有边。手指上的点不计。
//    - 角外延惩罚：把相邻两边越过角往外延长 12%，外延段上还有边，说明这不是真角（是画框线、
//      不是页边）。这条专门用来分开“书缝”和“画格线”：书缝处上下边会拐、画格线处页边照样往前走。
//    - 画面边框当边时，没有边可比，改看“框内一条是不是背景”：和其它边外侧（背景）的特征比，
//      不像背景就说明页面被裁出了画面。
// 2. 精修（工作图，长边 1600）：沿每条边取 48 个点，在法向 ±0.8% 对角线（区域法；直线法退路用 refineSearchFraction = 1.2%）内找对比度最大处（抛物线插值到亚像素），
//    稳健拟合直线和二次曲线，二次明显更好就当弯边；相邻两边的曲线求交得四角。

import Foundation

public struct DetectorParams {
    public var analysisLong = 480
    public var edgeQuantile: Float = 0.85      // 梯度前 15% 的像素才投票
    public var voteSpreadDeg = 3               // 每个点只投给法向 ±3° 的直线
    public var linesPerGroup = 16
    public var probe: Float = 3                // 分析图上边两侧取样距离（像素）
    public var supportThreshold: Float = 30    // 合成对比度 ≥ 它算“有边”
    public var valleyThreshold: Float = 18     // 比两侧都暗这么多算暗谷（书缝）
    public var extensionFraction = 0.12
    public var extensionWeight = 0.5
    public var areaWeight = 0.35
    public var borderUnknown = 0.2
    public var refineSamples = 48
    public var refineSearchFraction = 0.012    // 精修时法向搜索半径 / 工作图对角线
    public var refineProbe: Float = 4
    public init() {}
}

/// 候选直线（分析图坐标）。
public struct CandidateLine {
    public var line: Line
    public var votes: Float
    public var border: Int     // -1 不是边框；0 上 1 右 2 下 3 左
}

/// 一条边的结果（照片坐标系下按照片方位命名：top/right/bottom/left）。
public struct SideFit {
    public var curve: EdgeCurve      // 从一个角到另一个角
    public var support: Double       // 精修时有效点比例
    public var border: Bool          // 在画面边框上（页面被裁出）
    public var curved: Bool
}

public struct PageDetection {
    /// 照片方位的四角：左上、右上、右下、左下（照片坐标，原图像素）。
    public var quad: Quad
    public var top: SideFit, right: SideFit, bottom: SideFit, left: SideFit
    public var score: Double
    /// 粗找阶段四边形（原图像素）。
    public var coarse: Quad
    public var sideScores: [Double]
    public var extensionPenalty: Double
    /// 粗找的候选直线（工作图坐标，调试用）。
    public var candidates: [Line] = []
    /// "region"（按区域）或 "lines"（没有背景时按直线打分）。
    public var method = "region"
    /// 书缝在哪条边（0 上 1 右 2 下 3 左，照片方位），-1 不知道。
    public var gutterSide = -1
    /// 调试：分析图尺寸、背景掩膜、主块掩膜。
    public var analysisSize = (0, 0)
    public var bgMask: [UInt8] = []
    public var mainMask: [UInt8] = []
    /// 肤色掩膜（分析图尺寸；背景本身是肤色时全 0）。展平后找手指用。
    public var skinMask: [UInt8] = []

    /// 照片方位的页面映射。
    public func pageMap() -> PageMap? {
        let anyCurved = top.curve.points.count > 2 || bottom.curve.points.count > 2 || left.curve.points.count > 2 || right.curve.points.count > 2
        if !anyCurved { return QuadMap(quad) }
        return CurvedQuadMap(quad: quad, top: top.curve, bottom: bottom.curve, left: left.curve, right: right.curve)
    }
}

// MARK: - 粗找

func houghLines(_ f: FeatureMaps, bg: BackgroundModel, params: DetectorParams) -> [CandidateLine] {
    let w = f.width, h = f.height
    let diag = Int((Double(w * w + h * h)).squareRoot().rounded(.up))
    let nRho = 2 * diag + 1
    var acc = [Float](repeating: 0, count: 180 * nRho)
    var cosT = [Double](repeating: 0, count: 180), sinT = cosT
    for k in 0..<180 { cosT[k] = cos(Double(k) * .pi / 180); sinT[k] = sin(Double(k) * .pi / 180) }
    // 边框附近 3 像素不投票（避开画面边框处的假梯度）
    let thr = max(4, percentile(f.mag.data, params.edgeQuantile))
    for y in 3..<(h - 3) {
        for x in 3..<(w - 3) {
            let m = f.mag[x, y]
            if m < thr { continue }
            // 细化：沿梯度方向不是局部最大的不投
            let gxv = f.gx[x, y] / m, gyv = f.gy[x, y] / m
            let m1 = f.mag.sample(Float(x) + 0.5 + gxv, Float(y) + 0.5 + gyv)
            let m2 = f.mag.sample(Float(x) + 0.5 - gxv, Float(y) + 0.5 - gyv)
            if m < m1 || m < m2 { continue }
            var phi = atan2(Double(gyv), Double(gxv))
            if phi < 0 { phi += .pi }
            let k0 = Int((phi * 180 / .pi).rounded()) % 180
            var wgt = min(m, 25)        // 封顶：墨线梯度极大，别让画里的线把页边挤出候选
            // 一侧是背景、另一侧不是：多半是页边，权重 ×3
            let pa = Pt(Double(x) + 0.5 + Double(gxv) * 5, Double(y) + 0.5 + Double(gyv) * 5)
            let pb = Pt(Double(x) + 0.5 - Double(gxv) * 5, Double(y) + 0.5 - Double(gyv) * 5)
            if bg.bgAt(pa) != bg.bgAt(pb) { wgt *= 3 }
            let px = Double(x) + 0.5, py = Double(y) + 0.5
            for dk in -params.voteSpreadDeg...params.voteSpreadDeg {
                let k = ((k0 + dk) % 180 + 180) % 180
                let rho = px * cosT[k] + py * sinT[k]
                let bin = Int((rho + Double(diag)).rounded())
                if bin >= 0 && bin < nRho { acc[k * nRho + bin] += wgt }
            }
        }
    }
    // 非极大抑制：±3°、±4 像素
    var peaks: [(Int, Int, Float)] = []
    let maxV = acc.max() ?? 0
    if maxV <= 0 { return [] }
    for k in 0..<180 {
        for b in 0..<nRho {
            let v = acc[k * nRho + b]
            if v < maxV * 0.08 { continue }
            var isMax = true
            outer: for dk in -3...3 {
                for db in -4...4 where !(dk == 0 && db == 0) {
                    var kk = k + dk, bb = b + db
                    if kk < 0 { kk += 180; bb = nRho - 1 - bb } else if kk >= 180 { kk -= 180; bb = nRho - 1 - bb }
                    if bb < 0 || bb >= nRho { continue }
                    let o = acc[kk * nRho + bb]
                    if o > v || (o == v && (dk < 0 || (dk == 0 && db < 0))) { isMax = false; break outer }
                }
            }
            if isMax { peaks.append((k, b, v)) }
        }
    }
    peaks.sort { $0.2 > $1.2 }
    var horiz: [CandidateLine] = [], vert: [CandidateLine] = []
    for (k, b, v) in peaks {
        let line = Line(theta: Double(k) * .pi / 180, rho: Double(b - diag))
        let isH = k >= 45 && k < 135
        if isH { if horiz.count < params.linesPerGroup { horiz.append(CandidateLine(line: line, votes: v, border: -1)) } }
        else if vert.count < params.linesPerGroup { vert.append(CandidateLine(line: line, votes: v, border: -1)) }
        if horiz.count >= params.linesPerGroup && vert.count >= params.linesPerGroup { break }
    }
    return horiz + vert
}

/// 背景模型：从画面边框一圈（4%）里不像纸、不是手指的像素聚类（k-means，k=3，特征是 7×7 局部统计），
/// 占这一圈 12% 以上、且类内紧凑的类当背景。页面占满画面时没有背景类，`modes` 为空。
/// 掩膜只认“像背景并且和画面边框连通”的像素。
public struct BackgroundModel {
    public var modes: [((Float, Float, Float, Float), Float)] = []   // (中心, 半径)
    public var paper: (Float, Float, Float) = (220, 25, 12)
    public var hasBackground: Bool { !modes.isEmpty }
    /// 画面边框一圈里 ≥ 35% 是“肤色”：那是木桌一类的背景，不是手指。调用方据此关掉 FeatureMaps 的皮肤判定。
    public var skinBackground = false
    public var mask: [UInt8] = []
    public var width = 0, height = 0

    @inline(__always) public func isBackground(_ ft: (Float, Float, Float, Float)) -> Bool {
        for (c, r) in modes where FeatureMaps.bgDistance(ft, c) <= r { return true }
        return false
    }

    @inline(__always) public func bgAt(_ p: Pt) -> Bool {
        if mask.isEmpty { return false }
        let x = Int(p.x), y = Int(p.y)
        if x < 0 || y < 0 || x >= width || y >= height { return false }
        return mask[y * width + x] != 0
    }

    mutating func buildMask(_ f: FeatureMaps) {
        width = f.width; height = f.height
        let w = width, h = height
        mask = [UInt8](repeating: 0, count: w * h)
        if modes.isEmpty { return }
        var like = [Bool](repeating: false, count: w * h)
        let skinOn = !skinBackground
        for y in 0..<h { for x in 0..<w { like[y * w + x] = !(skinOn && f.isSkin(x, y)) && isBackground(f.bgFeature(x, y)) } }
        var queue: [Int] = []
        for x in 0..<w { for y in [0, h - 1] where like[y * w + x] && mask[y * w + x] == 0 { mask[y * w + x] = 1; queue.append(y * w + x) } }
        for y in 0..<h { for x in [0, w - 1] where like[y * w + x] && mask[y * w + x] == 0 { mask[y * w + x] = 1; queue.append(y * w + x) } }
        var head = 0
        while head < queue.count {
            let i = queue[head]; head += 1
            let x = i % w, y = i / w
            for (nx, ny) in [(x - 1, y), (x + 1, y), (x, y - 1), (x, y + 1)] where nx >= 0 && ny >= 0 && nx < w && ny < h {
                let j = ny * w + nx
                if like[j] && mask[j] == 0 { mask[j] = 1; queue.append(j) }
            }
        }
    }

    public init(_ f: FeatureMaps) {
        let w = f.width, h = f.height
        let lq = percentile255(f.L.data, 0.7)
        var ls: [Float] = [], ys: [Float] = [], as_: [Float] = []
        for i in 0..<(w * h) where f.T.data[i] < 3 && f.L.data[i] >= lq {
            ls.append(f.L.data[i]); ys.append(f.Y.data[i]); as_.append(f.A.data[i])
        }
        if ls.count > 50 { paper = (percentile(ls, 0.5), percentile(ys, 0.5), percentile(as_, 0.5)) }
        let band = max(4, Int(0.04 * Double(min(w, h))))
        var ring: [(Float, Float, Float, Float)] = []
        var ringTotal = 0
        var ringSkin = 0
        for y in 0..<h {
            for x in 0..<w where (x < band || y < band || x >= w - band || y >= h - band) && (x + y) % 2 == 0 {
                ringTotal += 1; if f.isSkin(x, y) { ringSkin += 1 }
            }
        }
        skinBackground = ringTotal > 0 && Double(ringSkin) >= 0.35 * Double(ringTotal)
        ringTotal = 0
        for y in 0..<h {
            for x in 0..<w where x < band || y < band || x >= w - band || y >= h - band {
                if (x + y) % 2 != 0 { continue }
                ringTotal += 1
                if !skinBackground && f.isSkin(x, y) { continue }
                let ft = f.bgFeature(x, y)
                // 像纸（亮、平、纸色）的不要
                let dPaper = abs(ft.0 - paper.0) + 2 * abs(ft.2 - paper.1) + 2 * abs(ft.3 - paper.2) + 1.2 * ft.1
                if dPaper < 45 { continue }
                ring.append(ft)
            }
        }
        if ring.count < max(30, ringTotal / 10) { buildMask(f); return }
        let sortedL = ring.map(\.0).sorted()
        var centers: [(Float, Float, Float, Float)] = [0.2, 0.5, 0.8].map { q in
            let target = sortedL[Int(Double(sortedL.count - 1) * q)]
            return ring.min { abs($0.0 - target) < abs($1.0 - target) }!
        }
        var assign = [Int](repeating: 0, count: ring.count)
        for _ in 0..<10 {
            for (i, ft) in ring.enumerated() {
                var bi = 0, bd = Float.greatestFiniteMagnitude
                for (k, c) in centers.enumerated() { let d = FeatureMaps.bgDistance(ft, c); if d < bd { bd = d; bi = k } }
                assign[i] = bi
            }
            for k in 0..<centers.count {
                var acc: (Float, Float, Float, Float) = (0, 0, 0, 0); var n: Float = 0
                for (i, ft) in ring.enumerated() where assign[i] == k { acc.0 += ft.0; acc.1 += ft.1; acc.2 += ft.2; acc.3 += ft.3; n += 1 }
                if n > 0 { centers[k] = (acc.0 / n, acc.1 / n, acc.2 / n, acc.3 / n) }
            }
        }
        let dbg = ProcessInfo.processInfo.environment["DEBUG_BGK"] != nil
        if dbg { print("ring", ring.count, "of", ringTotal, "paper", paper) }
        for k in 0..<centers.count {
            var ds: [Float] = []
            for (i, ft) in ring.enumerated() where assign[i] == k { ds.append(FeatureMaps.bgDistance(ft, centers[k])) }
            if dbg { print(String(format: "  类%d 数 %d (%.0f%%) 中心 L%.0f S%.0f Y%.0f A%.0f p80 %.1f", k, ds.count, 100 * Double(ds.count) / Double(ringTotal), centers[k].0, centers[k].1, centers[k].2, centers[k].3, ds.isEmpty ? 0 : percentile(ds, 0.8))) }
            if Double(ds.count) < 0.12 * Double(ringTotal) { continue }
            let p80 = percentile(ds, 0.8)
            if p80 > 55 { continue }                       // 类内太散：多半是画面，不是一块布（布面有光照渐变，p80 常到 40–50）
            let r = min(50, max(20, 1.2 * p80))
            let c = centers[k]
            let chroma = 2 * abs(c.2 - paper.1) + 2 * abs(c.3 - paper.2)
            if chroma < 30 && c.0 > 90 { continue }       // 和纸同色调、偏亮：相邻页或画面
            modes.append((c, r))
        }
        buildMask(f)
    }
}

/// 一条候选直线上逐点的情况（沿线每 2 像素一点），前缀和，O(1) 算任意一段。
/// 每点在法向 ±3 像素内找对比度最大的位置（容忍霍夫的 1° 量化和轻微弯曲），
/// 再看两侧 8 像素处是不是背景。
struct LineProfile {
    let origin: Pt
    let dir: Pt
    let normal: Pt
    let s0: Double
    let step: Double
    var sup: [Int]        // 前缀和：有边
    var cnt: [Int]        // 前缀和：计入（画面内、不是手指）
    var plusBg: [Int], plusValid: [Int]
    var minusBg: [Int], minusValid: [Int]
    var count: Int { sup.count - 1 }

    func index(_ s: Double) -> Int { max(0, min(count, Int(((s - s0) / step).rounded()))) }
    func param(_ p: Pt) -> Double { dot(p - origin, dir) }
    func diff(_ a: [Int], _ sa: Double, _ sb: Double) -> Int { a[index(max(sa, sb))] - a[index(min(sa, sb))] }
}

func makeProfile(_ line: Line, _ f: FeatureMaps, bg: BackgroundModel, params: DetectorParams) -> LineProfile {
    let w = Double(f.width), h = Double(f.height)
    let dir = line.direction
    let n = Pt(line.nx, line.ny)
    let origin = n * line.rho
    var lo = -Double.greatestFiniteMagnitude, hi = Double.greatestFiniteMagnitude
    func clip(_ o: Double, _ d: Double, _ minV: Double, _ maxV: Double) {
        if abs(d) < 1e-12 { if o < minV || o > maxV { lo = 1; hi = 0 }; return }
        var a = (minV - o) / d, b = (maxV - o) / d
        if a > b { swap(&a, &b) }
        lo = max(lo, a); hi = min(hi, b)
    }
    clip(origin.x, dir.x, 0, w); clip(origin.y, dir.y, 0, h)
    let step = 2.0
    var sup = [0], cnt = [0], pb = [0], pv = [0], mb = [0], mv = [0]
    func inside(_ q: Pt) -> Bool { q.x > 1 && q.y > 1 && q.x < w - 1 && q.y < h - 1 }
    if hi > lo {
        let pr = Double(params.probe)
        var s = lo
        while s <= hi {
            let q = origin + dir * s
            var best: Float = 0
            var counted = false
            for o in -3...3 {
                let qq = q + n * Double(o)
                let qi = qq + n * pr, qo = qq - n * pr
                if !inside(qi) || !inside(qo) { continue }
                if f.isSkin(Int(qi.x), Int(qi.y)) || f.isSkin(Int(qo.x), Int(qo.y)) { continue }
                counted = true
                best = max(best, FeatureMaps.distance(f.feature(Float(qi.x), Float(qi.y)), f.feature(Float(qo.x), Float(qo.y))))
            }
            sup.append(sup.last! + (counted && best >= params.supportThreshold ? 1 : 0))
            cnt.append(cnt.last! + (counted ? 1 : 0))
            let qp = q + n * 8, qm = q - n * 8
            let vp = inside(qp), vm = inside(qm)
            pv.append(pv.last! + (vp ? 1 : 0)); mv.append(mv.last! + (vm ? 1 : 0))
            pb.append(pb.last! + (vp && bg.bgAt(qp) ? 1 : 0))
            mb.append(mb.last! + (vm && bg.bgAt(qm) ? 1 : 0))
            s += step
        }
    }
    return LineProfile(origin: origin, dir: dir, normal: n, s0: hi > lo ? lo : 0, step: step,
                       sup: sup, cnt: cnt, plusBg: pb, plusValid: pv, minusBg: mb, minusValid: mv)
}

struct CoarseResult {
    var quad: Quad           // 分析图坐标，照片方位 tl,tr,br,bl
    var borders: [Bool]      // top,right,bottom,left 是否画面边框
    var gutter: Int          // 哪条边按书缝计分（-1 没有）
    var score: Double
    var sideScores: [Double]
    var ext: Double
    var candidates: [Line] = []
}

func coarseDetect(_ f: FeatureMaps, params: DetectorParams) -> CoarseResult? {
    let w = Double(f.width), h = Double(f.height)
    let bg = BackgroundModel(f)
    let cands = houghLines(f, bg: bg, params: params)
    let horiz = cands.filter { abs($0.line.ny) >= abs($0.line.nx) } + [
        CandidateLine(line: Line(nx: 0, ny: 1, rho: 0), votes: 0, border: 0),
        CandidateLine(line: Line(nx: 0, ny: 1, rho: h), votes: 0, border: 2)]
    let vert = cands.filter { abs($0.line.ny) < abs($0.line.nx) } + [
        CandidateLine(line: Line(nx: 1, ny: 0, rho: 0), votes: 0, border: 3),
        CandidateLine(line: Line(nx: 1, ny: 0, rho: w), votes: 0, border: 1)]
    let hp = horiz.map { makeProfile($0.line, f, bg: bg, params: params) }
    let vp = vert.map { makeProfile($0.line, f, bg: bg, params: params) }
    func yAt(_ l: Line, _ x: Double) -> Double { abs(l.ny) > 1e-9 ? (l.rho - l.nx * x) / l.ny : .infinity }
    func xAt(_ l: Line, _ y: Double) -> Double { abs(l.nx) > 1e-9 ? (l.rho - l.ny * y) / l.nx : .infinity }
    var best: CoarseResult?
    let imgArea = w * h
    for i in 0..<horiz.count {
        for j in 0..<horiz.count where j != i {
            let t = horiz[i], b = horiz[j]
            if t.border == 2 || b.border == 0 { continue }
            let yt = yAt(t.line, w / 2), yb = yAt(b.line, w / 2)
            if !(yb - yt >= 0.25 * h) { continue }
            if t.line.angle(to: b.line) > 0.6 { continue }
            for k in 0..<vert.count {
                for m in 0..<vert.count where m != k {
                    let l = vert[k], r = vert[m]
                    if l.border == 1 || r.border == 3 { continue }
                    let xl = xAt(l.line, h / 2), xr = xAt(r.line, h / 2)
                    if !(xr - xl >= 0.25 * w) { continue }
                    if l.line.angle(to: r.line) > 0.6 { continue }
                    let borders = [t.border >= 0, r.border >= 0, b.border >= 0, l.border >= 0]
                    if borders.filter({ $0 }).count > 2 { continue }
                    guard let tl = t.line.intersect(l.line), let tr = t.line.intersect(r.line),
                          let br = b.line.intersect(r.line), let bl = b.line.intersect(l.line) else { continue }
                    let q = Quad(tl, tr, br, bl)
                    if !q.isConvex || q.minInteriorAngle < 55 { continue }
                    if q.corners.contains(where: { $0.x < -0.15 * w || $0.x > 1.15 * w || $0.y < -0.15 * h || $0.y > 1.15 * h }) { continue }
                    let area = abs(q.signedArea)
                    if area < 0.12 * imgArea { continue }
                    let s = scoreQuad(q, borders: borders, profiles: [hp[i], vp[m], hp[j], vp[k]], f: f, bg: bg,
                                      params: params, imgArea: imgArea)
                    if s.score > (best?.score ?? -1) { best = s }
                }
            }
        }
    }
    best?.candidates = cands.map(\.line)
    return best
}

/// 四边形打分。profiles 顺序：top, right, bottom, left。
/// 普通边 = 边支持 ×（0.3 + 0.7×外侧是背景的比例）×（1 − 0.7×内侧是背景的比例）；
/// 书缝边 = 边支持 ×（外侧不是背景）×（内侧不是背景）× 0.75，一个四边形最多一条；
/// 画面边框 = 0.8 ×（框内一条不是背景的比例）。没有背景模型（页面占满画面）时普通边按 0.65 折算。
/// 边支持 = 全长支持率和三段里最差一段的平均：页边要从头到尾都有边，书缝处上下边会拐，延到相邻页那段就没了。
func scoreQuad(_ q: Quad, borders: [Bool], profiles: [LineProfile], f: FeatureMaps, bg: BackgroundModel,
               params: DetectorParams, imgArea: Double) -> CoarseResult {
    let c = q.corners
    let center = Pt(c.map(\.x).reduce(0, +) / 4, c.map(\.y).reduce(0, +) / 4)
    var regular = [Double](repeating: 0, count: 4), gutterS = regular
    var extSum = 0.0, extN = 0
    for k in 0..<4 where !borders[k] {
        let pf = profiles[k]
        let a = c[k], b = c[(k + 1) % 4]
        let sa = pf.param(a), sb = pf.param(b)
        let lo = min(sa, sb), hi = max(sa, sb)
        let cntAll = pf.diff(pf.cnt, lo, hi)
        if cntAll < 10 { regular[k] = params.borderUnknown; continue }
        let edge = Double(pf.diff(pf.sup, lo, hi)) / Double(cntAll)
        var edgeMin = edge
        for part in 0..<3 {
            let p0 = lo + (hi - lo) * Double(part) / 3, p1 = lo + (hi - lo) * Double(part + 1) / 3
            let cn = pf.diff(pf.cnt, p0, p1)
            if cn >= 4 { edgeMin = min(edgeMin, Double(pf.diff(pf.sup, p0, p1)) / Double(cn)) }
        }
        let E = 0.5 * edge + 0.5 * edgeMin
        let plusOut = dot(center - a, pf.normal) < 0
        let ob = plusOut ? pf.diff(pf.plusBg, lo, hi) : pf.diff(pf.minusBg, lo, hi)
        let ov = plusOut ? pf.diff(pf.plusValid, lo, hi) : pf.diff(pf.minusValid, lo, hi)
        let ib = plusOut ? pf.diff(pf.minusBg, lo, hi) : pf.diff(pf.plusBg, lo, hi)
        let iv = plusOut ? pf.diff(pf.minusValid, lo, hi) : pf.diff(pf.plusValid, lo, hi)
        let outerBg = ov > 0 ? Double(ob) / Double(ov) : 0
        let innerBg = iv > 0 ? Double(ib) / Double(iv) : 0
        if bg.hasBackground {
            regular[k] = E * (0.3 + 0.7 * outerBg) * (1 - 0.7 * innerBg)
            gutterS[k] = E * (1 - outerBg) * (1 - innerBg) * 0.75
        } else {
            regular[k] = E * 0.65
        }
        let ext = (hi - lo) * params.extensionFraction
        for (e0, e1) in [(lo - ext, lo), (hi, hi + ext)] {
            let cn = pf.diff(pf.cnt, e0, e1)
            if cn >= 5 { extSum += Double(pf.diff(pf.sup, e0, e1)) / Double(cn); extN += 1 }
        }
    }
    var sides = regular
    var gutter = -1
    var gain = 0.0
    for k in 0..<4 where !borders[k] && gutterS[k] - regular[k] > gain { gain = gutterS[k] - regular[k]; gutter = k }
    if gutter >= 0 { sides[gutter] = gutterS[gutter] }
    for k in 0..<4 where borders[k] {
        sides[k] = borderSupport(c[k], c[(k + 1) % 4], center: center, f: f, bg: bg, params: params)
    }
    let ext = extN > 0 ? extSum / Double(extN) : 0
    let areaFrac = min(1, abs(q.signedArea) / imgArea)
    let score = sides.reduce(0, +) / 4 - params.extensionWeight * ext + params.areaWeight * areaFrac
    return CoarseResult(quad: q, borders: borders, gutter: gutter, score: score, sideScores: sides, ext: ext)
}

/// 画面边框当边：框内一条（深 6 像素）不是背景的比例 × 0.8。
func borderSupport(_ a: Pt, _ b: Pt, center: Pt, f: FeatureMaps, bg: BackgroundModel, params: DetectorParams) -> Double {
    if !bg.hasBackground { return 0.6 }
    let d = b - a
    var n = Pt(-d.y, d.x) * (1 / d.length)
    if dot(center - a, n) < 0 { n = n * -1 }
    let w = Double(f.width), h = Double(f.height)
    let steps = max(2, Int(a.dist(b) / 3))
    var pageLike = 0, cnt = 0
    for i in 0...steps {
        let q = Pt.lerp(a, b, Double(i) / Double(steps)) + n * 6
        if q.x < 1 || q.y < 1 || q.x > w - 1 || q.y > h - 1 { continue }
        cnt += 1
        if !bg.bgAt(q) { pageLike += 1 }
    }
    return cnt > 4 ? 0.8 * Double(pageLike) / Double(cnt) : params.borderUnknown
}

// MARK: - 精修

/// 在工作图特征上精修一条边。a→b 是粗边（工作图坐标），n 指向页内。
/// 返回采样到的边点（工作图坐标）和对应参数 t。
func refineSidePoints(_ f: FeatureMaps, _ a: Pt, _ b: Pt, inward n: Pt, params: DetectorParams) -> [(Double, Pt)] {
    let w = Double(f.width), h = Double(f.height)
    let diag = (w * w + h * h).squareRoot()
    let R = params.refineSearchFraction * diag
    let pr = Double(params.refineProbe)
    var out: [(Double, Pt)] = []
    let M = params.refineSamples
    for i in 0..<M {
        let t = 0.03 + 0.94 * Double(i) / Double(M - 1)
        let base = Pt.lerp(a, b, t)
        var bestC: Float = 0, bestS = 0.0
        var prof: [Float] = []
        var ss: [Double] = []
        var s = -R
        while s <= R {
            let q = base + n * s
            let qi = q + n * pr, qo = q - n * pr
            if qi.x < 1 || qo.x < 1 || qi.y < 1 || qo.y < 1 || qi.x > w - 1 || qo.x > w - 1 || qi.y > h - 1 || qo.y > h - 1 {
                prof.append(0); ss.append(s); s += 0.5; continue
            }
            if f.isSkin(Int(qi.x), Int(qi.y)) || f.isSkin(Int(qo.x), Int(qo.y)) { prof.append(0); ss.append(s); s += 0.5; continue }
            let fi = f.feature(Float(qi.x), Float(qi.y)), fo = f.feature(Float(qo.x), Float(qo.y))
            var c = FeatureMaps.distance(fi, fo)
            let valley = min(fi.0, fo.0) - f.L.sample(Float(q.x), Float(q.y))
            if valley > 0 { c = max(c, valley * 1.6) }
            prof.append(c); ss.append(s)
            s += 0.5
        }
        // 取最大；离粗边越远轻微扣分，避免跳到并排的画格线上
        for k in 0..<prof.count {
            let pen = Float(1 - 0.25 * abs(ss[k]) / R)
            let v = prof[k] * pen
            if v > bestC { bestC = v; bestS = ss[k] }
        }
        if bestC < params.supportThreshold { continue }
        // 抛物线亚像素
        if let k = ss.firstIndex(of: bestS), k > 0, k < prof.count - 1 {
            let y0 = prof[k - 1], y1 = prof[k], y2 = prof[k + 1]
            let den = y0 - 2 * y1 + y2
            if abs(den) > 1e-6 { bestS += Double(0.5 * (y0 - y2) / den) * 0.5 }
        }
        out.append((t, base + n * bestS))
    }
    return out
}

/// 一条边：直线或二次曲线（以粗边为基线、偏移是 t 的二次函数）。
struct SideModel {
    var a: Pt, b: Pt, n: Pt         // 基线和法向
    var coeffs: [Double]            // 偏移(t) 多项式
    var support: Double
    var curved: Bool
    func point(_ t: Double) -> Pt { Pt.lerp(a, b, t) + n * polyEval(coeffs, t) }
}

func fitSide(_ pts: [(Double, Pt)], a: Pt, b: Pt, n: Pt, total: Int, allowCurve: Bool) -> SideModel {
    // 把点换成 (t, 偏移)
    let d = b - a, L2 = dot(d, d)
    var ts: [Double] = [], os: [Double] = []
    for (_, p) in pts {
        ts.append(dot(p - a, d) / L2)
        os.append(dot(p - a, n))
    }
    func irls(_ degree: Int) -> ([Double], Double, [Double])? {
        var w = [Double](repeating: 1, count: ts.count)
        var c: [Double]? = polyFit(ts, os, degree: degree)
        for _ in 0..<6 {
            guard let cc = c else { return nil }
            for i in 0..<ts.count {
                let r = abs(os[i] - polyEval(cc, ts[i])) / 3.0      // Tukey c = 3 像素
                w[i] = r < 1 ? (1 - r * r) * (1 - r * r) : 0
            }
            c = polyFit(ts, os, degree: degree, weights: w)
        }
        guard let cc = c else { return nil }
        var ss = 0.0, sw = 0.0
        for i in 0..<ts.count where w[i] > 0 { let r = os[i] - polyEval(cc, ts[i]); ss += w[i] * r * r; sw += w[i] }
        return (cc, sw > 0 ? (ss / sw).squareRoot() : 99, w)
    }
    guard ts.count >= 6, let lin = irls(1) else {
        return SideModel(a: a, b: b, n: n, coeffs: [0, 0], support: Double(ts.count) / Double(max(1, total)), curved: false)
    }
    let inl = lin.2.filter { $0 > 0 }.count
    var model = SideModel(a: a, b: b, n: n, coeffs: lin.0, support: Double(inl) / Double(max(1, total)), curved: false)
    if allowCurve, ts.count >= 12, let quad = irls(2) {
        // 二次项带来的最大偏离（t∈[0,1] 上二次曲线离其弦的最大距离 = |c2|/4）
        let bow = abs(quad.0[2]) / 4
        if bow > 1.5 && quad.1 < lin.1 * 0.8 {
            model = SideModel(a: a, b: b, n: n, coeffs: quad.0, support: Double(quad.2.filter { $0 > 0 }.count) / Double(max(1, total)), curved: true)
        }
    }
    return model
}

/// 两条边模型的交点：在 t∈[-0.25, 1.25] 上把两条曲线采成折线求交，取离 guess 最近的交点；没有就退回直线交点。
func intersectSides(_ s1: SideModel, _ s2: SideModel, guess: Pt) -> Pt {
    func poly(_ s: SideModel) -> [Pt] { (0...60).map { s.point(-0.25 + 1.5 * Double($0) / 60) } }
    let p1 = poly(s1), p2 = poly(s2)
    var bestP: Pt?
    var bestD = Double.greatestFiniteMagnitude
    for i in 0..<(p1.count - 1) {
        for j in 0..<(p2.count - 1) {
            if let x = segmentIntersection(p1[i], p1[i + 1], p2[j], p2[j + 1]) {
                let dd = x.dist(guess)
                if dd < bestD { bestD = dd; bestP = x }
            }
        }
    }
    if let p = bestP { return p }
    let l1 = Line(through: s1.point(0), s1.point(1)), l2 = Line(through: s2.point(0), s2.point(1))
    return l1.intersect(l2) ?? guess
}

func segmentIntersection(_ a: Pt, _ b: Pt, _ c: Pt, _ d: Pt) -> Pt? {
    let r = b - a, s = d - c
    let den = cross(r, s)
    if abs(den) < 1e-12 { return nil }
    let t = cross(c - a, s) / den, u = cross(c - a, r) / den
    if t < 0 || t > 1 || u < 0 || u > 1 { return nil }
    return a + r * t
}

/// 曲线上从 p0 到 p1（两个角）的一段，采成折线。
func sideCurve(_ s: SideModel, from p0: Pt, to p1: Pt, segments: Int = 24) -> EdgeCurve {
    let d = s.b - s.a, L2 = dot(d, d)
    let t0 = dot(p0 - s.a, d) / L2, t1 = dot(p1 - s.a, d) / L2
    if !s.curved { return .straight(p0, p1) }
    var pts: [Pt] = [p0]
    for i in 1..<segments { pts.append(s.point(t0 + (t1 - t0) * Double(i) / Double(segments))) }
    pts.append(p1)
    return EdgeCurve(pts)
}

// MARK: - 入口

extension SideModel {
    func scaled(_ s: Double) -> SideModel {
        SideModel(a: a * s, b: b * s, n: n, coeffs: coeffs.map { $0 * s }, support: support, curved: curved)
    }
}

/// 沿已有边模型（可能是曲线）精修：每个 t 处以模型点为中心、沿法向 ±R 找对比度最大处。
func refineAlongModel(_ f: FeatureMaps, _ m: SideModel, radius R: Double, params: DetectorParams) -> [(Double, Pt)] {
    let w = Double(f.width), h = Double(f.height)
    let pr = Double(params.refineProbe)
    let n = m.n
    var out: [(Double, Pt)] = []
    let M = params.refineSamples
    for i in 0..<M {
        let t = 0.03 + 0.94 * Double(i) / Double(M - 1)
        let base = m.point(t)
        var prof: [Float] = [], ss: [Double] = []
        var s = -R
        while s <= R {
            let q = base + n * s
            let qi = q + n * pr, qo = q - n * pr
            var c: Float = 0
            if qi.x >= 1, qo.x >= 1, qi.y >= 1, qo.y >= 1, qi.x <= w - 1, qo.x <= w - 1, qi.y <= h - 1, qo.y <= h - 1,
               !f.isSkin(Int(qi.x), Int(qi.y)), !f.isSkin(Int(qo.x), Int(qo.y)) {
                let fi = f.feature(Float(qi.x), Float(qi.y)), fo = f.feature(Float(qo.x), Float(qo.y))
                c = FeatureMaps.distance(fi, fo)
                let valley = min(fi.0, fo.0) - f.L.sample(Float(q.x), Float(q.y))
                if valley > 0 { c = max(c, valley * 1.6) }
            }
            prof.append(c); ss.append(s)
            s += 0.5
        }
        var bk = -1
        var bv: Float = 0
        for k in 0..<prof.count {
            let v = prof[k] * Float(1 - 0.3 * abs(ss[k]) / R)
            if v > bv { bv = v; bk = k }
        }
        if bk < 0 || bv < params.supportThreshold { continue }
        var bs = ss[bk]
        if bk > 0 && bk < prof.count - 1 {
            let y0 = prof[bk - 1], y1 = prof[bk], y2 = prof[bk + 1]
            let den = y0 - 2 * y1 + y2
            if abs(den) > 1e-6 { bs += Double(0.5 * (y0 - y2) / den) * 0.5 }
        }
        out.append((t, base + n * bs))
    }
    return out
}

/// 在工作图上找页面。返回的坐标是工作图像素。
public func detectPage(work: RGBImage, params: DetectorParams = DetectorParams()) -> PageDetection? {
    let (aw, ah) = fitLongSide(work.width, work.height, params.analysisLong)
    let small = work.map { areaResize($0, to: aw, ah) }
    var fa = FeatureMaps(small)
    let bg = BackgroundModel(fa)
    if bg.skinBackground { fa.skinEnabled = false }
    let s = Double(work.width) / Double(aw)
    var models: [SideModel]
    var borders: [Bool]
    var coarseQuad: Quad
    var score = 0.0, sideScores = [Double](repeating: 0, count: 4), ext = 0.0
    var cands: [Line] = []
    var method = "region"
    var mainMask: [UInt8] = []
    var gutterSide = -1
    if let region = regionDetect(fa, bg: bg, params: params) {
        mainMask = region.mask
        gutterSide = region.gutterSide
        models = fitRegionSides(region, f: fa).map { $0.scaled(s) }
        borders = region.borders
        coarseQuad = region.quad.scaled(s)
        score = region.foregroundFraction
        cands = region.cuts.map { Line(nx: $0.nx, ny: $0.ny, rho: $0.rho * s) }
    } else if let coarse = coarseDetect(fa, params: params) {
        method = "lines"
        let cq = coarse.quad.scaled(s)
        let c = cq.corners
        let center = Pt(c.map(\.x).reduce(0, +) / 4, c.map(\.y).reduce(0, +) / 4)
        models = (0..<4).map { k in
            let a = c[k], b = c[(k + 1) % 4]
            let d = b - a
            var n = Pt(-d.y, d.x) * (1 / d.length)
            if dot(center - a, n) < 0 { n = n * -1 }
            return SideModel(a: a, b: b, n: n, coeffs: [0, 0], support: 0, curved: false)
        }
        borders = coarse.borders
        coarseQuad = cq
        score = coarse.score; sideScores = coarse.sideScores; ext = coarse.ext
        cands = coarse.candidates.map { Line(nx: $0.nx, ny: $0.ny, rho: $0.rho * s) }
    } else { return nil }
    // 精修
    var fw = FeatureMaps(work)
    if bg.skinBackground { fw.skinEnabled = false }
    let diag = (Double(work.width * work.width + work.height * work.height)).squareRoot()
    let R = method == "region" ? 0.008 * diag : params.refineSearchFraction * diag
    var refined: [SideModel] = []
    for k in 0..<4 {
        if borders[k] { refined.append(models[k]); continue }
        // 第 2 轮试过书沟边把搜索半径放宽到对角线 2%：31 张整体持平（均差 60.0→60.3），没留。
        let pts = refineAlongModel(fw, models[k], radius: R, params: params)
        if pts.count < 8 { refined.append(models[k]); continue }
        refined.append(fitSide(pts, a: models[k].a, b: models[k].b, n: models[k].n, total: params.refineSamples, allowCurve: true))
        sideScores[k] = refined[k].support
    }
    let c0 = coarseQuad.corners
    // 角点护栏：两条边接近平行、或二次曲线外推时，交点会飞到很远（照片 12 第 1 轮四角均差 1395 像素、输出 1313×2447）。
    // 交点离粗检的角超过对角线 25% 就退回粗检的角（粗检角来自主块凸包，总在画面里或画面边上）。
    func guarded(_ p: Pt, _ k: Int) -> Pt { p.dist(c0[k]) > 0.25 * diag ? c0[k] : p }
    let tl = guarded(intersectSides(refined[3], refined[0], guess: c0[0]), 0)
    let tr = guarded(intersectSides(refined[0], refined[1], guess: c0[1]), 1)
    let br = guarded(intersectSides(refined[1], refined[2], guess: c0[2]), 2)
    let bl = guarded(intersectSides(refined[2], refined[3], guess: c0[3]), 3)
    let q = Quad(tl, tr, br, bl)
    func fit(_ k: Int, _ p0: Pt, _ p1: Pt) -> SideFit {
        SideFit(curve: sideCurve(refined[k], from: p0, to: p1), support: refined[k].support, border: borders[k], curved: refined[k].curved)
    }
    var det = PageDetection(quad: q, top: fit(0, tl, tr), right: fit(1, tr, br), bottom: fit(2, bl, br), left: fit(3, tl, bl),
                            score: score, coarse: coarseQuad, sideScores: sideScores, extensionPenalty: ext, candidates: cands)
    det.method = method
    det.gutterSide = gutterSide
    det.analysisSize = (aw, ah); det.bgMask = bg.mask; det.mainMask = mainMask
    var sk = [UInt8](repeating: 0, count: aw * ah)
    for y in 0..<ah { for x in 0..<aw where fa.isSkin(x, y) { sk[y * aw + x] = 1 } }
    det.skinMask = sk
    return det
}

// MARK: - 调试：给定四角打分（评测时拿真值四边形和选中的比）

public func debugScore(work: RGBImage, quad: Quad, params: DetectorParams = DetectorParams()) -> (score: Double, sides: [Double], ext: Double, borders: [Bool], gutter: Int) {
    let (aw, ah) = fitLongSide(work.width, work.height, params.analysisLong)
    let small = work.map { areaResize($0, to: aw, ah) }
    let f = FeatureMaps(small)
    let bg = BackgroundModel(f)
    let s = Double(aw) / Double(work.width)
    let q = quad.scaled(s)
    let c = q.corners
    let w = Double(aw), h = Double(ah)
    var borders: [Bool] = []
    var profiles: [LineProfile] = []
    for k in 0..<4 {
        let a = c[k], b = c[(k + 1) % 4]
        let tol = 3.0
        let onBorder = (abs(a.x) < tol && abs(b.x) < tol) || (abs(a.y) < tol && abs(b.y) < tol) ||
            (abs(a.x - w) < tol && abs(b.x - w) < tol) || (abs(a.y - h) < tol && abs(b.y - h) < tol)
        borders.append(onBorder)
        profiles.append(makeProfile(Line(through: a, b), f, bg: bg, params: params))
    }
    let r = scoreQuad(q, borders: borders, profiles: profiles, f: f, bg: bg, params: params, imgArea: w * h)
    return (r.score, r.sideScores, r.ext, borders, r.gutter)
}

// MARK: - 外部给的四角（云端兜底、用户拖角）就近吸附到真实边缘

/// 吸附结果：新四角、每条边的边缘支持率（0–1，越高越像真边）、每条边是否贴着画面边框。
public struct SnapResult {
    public var quad: Quad
    public var support: [Double]
    public var border: [Bool]
    /// 本地核验：凸、面积 ≥ 画面 15%、最小内角 ≥ 40°、不贴边框的边支持率都 ≥ 0.35。
    public var verified: Bool
}

/// 把外部四角（工作图坐标，按照片方位的 tl,tr,br,bl）沿每条边法向 ±searchFraction×对角线 找最强边缘，重拟合再求交。
/// 贴着画面边框（两端都在边框 2% 以内）的边不动。没找到足够边缘点的边保持原样、支持率记 0。
public func snapQuadToEdges(work: RGBImage, quad: Quad, searchFraction: Double = 0.03, params: DetectorParams = DetectorParams()) -> SnapResult {
    let fw = FeatureMaps(work)
    let w = Double(work.width), h = Double(work.height)
    let diag = (w * w + h * h).squareRoot()
    let c = quad.corners
    let center = Pt(c.map(\.x).reduce(0, +) / 4, c.map(\.y).reduce(0, +) / 4)
    var models: [SideModel] = [], support: [Double] = [], border: [Bool] = []
    let tol = 0.02 * min(w, h)
    for k in 0..<4 {
        let a = c[k], b = c[(k + 1) % 4]
        let d = b - a
        var n = Pt(-d.y, d.x) * (1 / max(1e-9, d.length))
        if dot(center - a, n) < 0 { n = n * -1 }
        let base = SideModel(a: a, b: b, n: n, coeffs: [0, 0], support: 0, curved: false)
        let onB = (a.x < tol && b.x < tol) || (a.y < tol && b.y < tol) || (a.x > w - tol && b.x > w - tol) || (a.y > h - tol && b.y > h - tol)
        border.append(onB)
        if onB { models.append(base); support.append(0); continue }
        let pts = refineAlongModel(fw, base, radius: searchFraction * diag, params: params)
        if pts.count < 8 { models.append(base); support.append(Double(pts.count) / Double(params.refineSamples)); continue }
        let m = fitSide(pts, a: a, b: b, n: n, total: params.refineSamples, allowCurve: true)
        models.append(m); support.append(m.support)
    }
    func guarded(_ p: Pt, _ k: Int) -> Pt { p.dist(c[k]) > 0.1 * diag ? c[k] : p }
    let q = Quad(guarded(intersectSides(models[3], models[0], guess: c[0]), 0), guarded(intersectSides(models[0], models[1], guess: c[1]), 1),
                 guarded(intersectSides(models[1], models[2], guess: c[2]), 2), guarded(intersectSides(models[2], models[3], guess: c[3]), 3))
    let area = abs(q.signedArea)
    let ok = q.isConvex && area >= 0.15 * w * h && q.minInteriorAngle >= 40 &&
        (0..<4).allSatisfy { border[$0] || support[$0] >= 0.35 }
    return SnapResult(quad: q, support: support, border: border, verified: ok)
}

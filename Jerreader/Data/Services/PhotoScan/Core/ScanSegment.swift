// Jerreader 2.10.0 拍照扫描参考实现 —— 按区域分出页面（主路径）。
//
// 1. 前景 = 不和画面边框连通的背景以外的一切（背景掩膜见 BackgroundModel），去掉手指，取最大连通块。
//    这样画里的大块暗部、网点都算前景，页边弯成什么样也不影响。
// 2. 切书缝：前景里常带着相邻页（露出一条）或翻起的书页。对每条霍夫候选直线，看它是不是把前景切成
//    “主页 + 一条”：沿线（前景内那段）大部分有边、切下的那块不大（≤ 前景 25%）、并且在线的两端，
//    前景轮廓在线两侧不共线（书缝处上下边会拐；画格线处页边照直走到画面边上）。满足的取得分最高的一条切掉，
//    最多切两刀。
// 3. 拟四边：主块轮廓取凸包，在凸包顶点里找面积最大的四边形当初始四角；轮廓点按最近的边分组，
//    贴画面边框的点、挨着手指的点不参与；每条边做稳健直线和二次曲线拟合。
// 坐标都在分析图（长边 480）上，最后交给工作图上的精修。

import Foundation

struct RegionResult {
    var quad: Quad                 // 分析图坐标，照片方位 tl,tr,br,bl（初始四角）
    var mask: [UInt8]              // 主块掩膜
    var cuts: [Line]               // 切掉的书缝线
    var borders: [Bool]            // 四边是否贴画面边框（top,right,bottom,left）
    var gutterSide = -1            // 哪条边是切出来的书缝（0 上 1 右 2 下 3 左，照片方位），-1 没有
    var foregroundFraction: Double
}

/// 4 连通标记，返回每个像素的块号（-1 表示不在掩膜里）和各块大小。
func labelComponents(_ m: [UInt8], _ w: Int, _ h: Int) -> ([Int32], [Int]) {
    var lab = [Int32](repeating: -1, count: w * h)
    var sizes: [Int] = []
    var stack: [Int] = []
    for i in 0..<(w * h) where m[i] != 0 && lab[i] < 0 {
        let id = Int32(sizes.count)
        var n = 0
        lab[i] = id; stack.append(i)
        while let j = stack.popLast() {
            n += 1
            let x = j % w, y = j / w
            if x > 0, m[j - 1] != 0, lab[j - 1] < 0 { lab[j - 1] = id; stack.append(j - 1) }
            if x < w - 1, m[j + 1] != 0, lab[j + 1] < 0 { lab[j + 1] = id; stack.append(j + 1) }
            if y > 0, m[j - w] != 0, lab[j - w] < 0 { lab[j - w] = id; stack.append(j - w) }
            if y < h - 1, m[j + w] != 0, lab[j + w] < 0 { lab[j + w] = id; stack.append(j + w) }
        }
        sizes.append(n)
    }
    return (lab, sizes)
}

func largestComponent(_ m: [UInt8], _ w: Int, _ h: Int) -> [UInt8] {
    let (lab, sizes) = labelComponents(m, w, h)
    guard let best = sizes.indices.max(by: { sizes[$0] < sizes[$1] }) else { return m }
    return lab.map { $0 == Int32(best) ? 1 : 0 }
}

/// 凸包（Andrew 单调链），逆时针（y 向下时看起来顺时针），不含共线点。
func convexHull(_ pts: [Pt]) -> [Pt] {
    let p = pts.sorted { $0.x != $1.x ? $0.x < $1.x : $0.y < $1.y }
    if p.count < 3 { return p }
    var lower: [Pt] = [], upper: [Pt] = []
    for q in p {
        while lower.count >= 2 && cross(lower[lower.count - 1] - lower[lower.count - 2], q - lower[lower.count - 2]) <= 0 { lower.removeLast() }
        lower.append(q)
    }
    for q in p.reversed() {
        while upper.count >= 2 && cross(upper[upper.count - 1] - upper[upper.count - 2], q - upper[upper.count - 2]) <= 0 { upper.removeLast() }
        upper.append(q)
    }
    return Array(lower.dropLast() + upper.dropLast())
}

/// 凸包顶点里面积最大的四边形（顶点多时先等距抽到 48 个）。
func maxAreaQuad(_ hull: [Pt]) -> [Pt]? {
    var hv = hull
    if hv.count < 4 { return nil }
    if hv.count > 48 {
        // 按周长等距抽样，保留形状
        var per = [0.0]
        for i in 0..<hv.count { per.append(per.last! + hv[i].dist(hv[(i + 1) % hv.count])) }
        let total = per.last!
        var out: [Pt] = []
        var k = 0
        for s in 0..<48 {
            let target = total * Double(s) / 48
            while k + 1 < per.count - 1 && per[k + 1] <= target { k += 1 }
            out.append(hv[k])
        }
        hv = out
    }
    let n = hv.count
    func area(_ a: Pt, _ b: Pt, _ c: Pt, _ d: Pt) -> Double { abs(cross(a, b) + cross(b, c) + cross(c, d) + cross(d, a)) / 2 }
    var best = 0.0
    var bi = (0, 1, 2, 3)
    for i in 0..<n {
        for j in (i + 1)..<n {
            for k in (j + 1)..<n {
                for l in (k + 1)..<n {
                    let a = area(hv[i], hv[j], hv[k], hv[l])
                    if a > best { best = a; bi = (i, j, k, l) }
                }
            }
        }
    }
    return [hv[bi.0], hv[bi.1], hv[bi.2], hv[bi.3]]
}

/// 线把掩膜分成两侧，返回（+ 侧像素数，− 侧像素数）。
func splitCounts(_ m: [UInt8], _ w: Int, _ h: Int, _ l: Line) -> (Int, Int) {
    var p = 0, n = 0
    for y in 0..<h {
        for x in 0..<w where m[y * w + x] != 0 {
            if l.signedDistance(Pt(Double(x) + 0.5, Double(y) + 0.5)) >= 0 { p += 1 } else { n += 1 }
        }
    }
    return (p, n)
}

/// 前景轮廓点：掩膜内、4 邻域有掩膜外的像素（画面边上的像素也算，另标出来）。
struct BoundaryPoint { var p: Pt; var onBorder: Bool; var nearSkin: Bool }

func boundaryPoints(_ m: [UInt8], _ w: Int, _ h: Int, skin: (Int, Int) -> Bool) -> [BoundaryPoint] {
    var out: [BoundaryPoint] = []
    for y in 0..<h {
        for x in 0..<w where m[y * w + x] != 0 {
            let border = x == 0 || y == 0 || x == w - 1 || y == h - 1
            var edge = border
            if !edge {
                edge = m[y * w + x - 1] == 0 || m[y * w + x + 1] == 0 || m[(y - 1) * w + x] == 0 || m[(y + 1) * w + x] == 0
            }
            if !edge { continue }
            var ns = false
            for dy in -2...2 { for dx in -2...2 { if skin(x + dx, y + dy) { ns = true } } }
            out.append(BoundaryPoint(p: Pt(Double(x) + 0.5, Double(y) + 0.5), onBorder: border, nearSkin: ns))
        }
    }
    return out
}

/// 点到凸多边形边界的距离（点在多边形内时就是“凹进去多深”）。
func distanceToPolygon(_ p: Pt, _ poly: [Pt]) -> Double {
    var d = Double.greatestFiniteMagnitude
    for i in 0..<poly.count { d = min(d, distanceToSegment(p, poly[i], poly[(i + 1) % poly.count])) }
    return d
}

/// 书缝判定。返回（得分，保留 + 侧？），得分 0 表示不切。条件：
/// - 线和前景的主方向之一夹角 ≤ 15°（书缝平行于页边；斜线都是画里的）；
/// - 切下的那块占前景 2%–25%（相邻页露出一条）；
/// - 沿线（前景内那段）≥ 65% 的点有边或暗谷；
/// - “凹口”：线在前景里的两个端点，至少一端凹进前景凸包 ≥ max(3, 1.5% 跨度)，另一端也凹进去或者贴着画面边框。
///   两页在书脊处相交成角、或者相邻页错开一截，轮廓在书缝两端会凹进去；画格线伸到页边时，端点就在凸包上。
func gutterScore(_ l: Line, mask m: [UInt8], w: Int, h: Int, f: FeatureMaps, hull: [Pt], axes: [Pt], params: DetectorParams) -> (Double, Bool) {
    let dir = l.direction
    if !axes.contains(where: { abs(dot($0, dir)) >= cos(15.0 * .pi / 180) }) { return (0, true) }
    let (pc, nc) = splitCounts(m, w, h, l)
    let total = pc + nc
    if total == 0 { return (0, true) }
    let small = min(pc, nc)
    if Double(small) < 0.02 * Double(total) || Double(small) > 0.25 * Double(total) { return (0, true) }
    let keepPlus = pc >= nc
    let o = Pt(l.nx, l.ny) * l.rho
    let diag = Double(w + h)
    var sup = 0, cnt = 0
    var sMin = Double.greatestFiniteMagnitude, sMax = -Double.greatestFiniteMagnitude
    var s = -diag
    let pr = Double(params.probe)
    let n = Pt(l.nx, l.ny)
    while s <= diag {
        let q = o + dir * s
        let xi = Int(q.x), yi = Int(q.y)
        if xi >= 0, yi >= 0, xi < w, yi < h, m[yi * w + xi] != 0 { sMin = min(sMin, s); sMax = max(sMax, s) }
        s += 2
        if xi < 2 || yi < 2 || xi >= w - 2 || yi >= h - 2 || m[yi * w + xi] == 0 { continue }
        var best: Float = 0
        var valley: Float = 0
        for off in -3...3 {
            let qq = q + n * Double(off)
            let qi = qq + n * pr, qo = qq - n * pr
            if qi.x < 1 || qo.x < 1 || qi.y < 1 || qo.y < 1 || qi.x > Double(w) - 1 || qo.x > Double(w) - 1 || qi.y > Double(h) - 1 || qo.y > Double(h) - 1 { continue }
            let fi = f.feature(Float(qi.x), Float(qi.y)), fo = f.feature(Float(qo.x), Float(qo.y))
            best = max(best, FeatureMaps.distance(fi, fo))
            valley = max(valley, min(fi.0, fo.0) - f.L.sample(Float(qq.x), Float(qq.y)))
        }
        cnt += 1
        if best >= params.supportThreshold || valley >= params.valleyThreshold { sup += 1 }
    }
    if cnt < 15 { return (0, keepPlus) }
    let support = Double(sup) / Double(cnt)
    if support < 0.65 { return (0, keepPlus) }
    let span = sMax - sMin
    // 切下那块要贴着画面边框（≥ 线在前景内长度的 30%）：相邻页、翻起的书页都伸出画面；画格切下的一块四周是页边。
    var borderTouch = 0
    for x in 0..<w {
        for y in [0, h - 1] where m[y * w + x] != 0 && ((l.signedDistance(Pt(Double(x) + 0.5, Double(y) + 0.5)) >= 0) != keepPlus) { borderTouch += 1 }
    }
    for y in 0..<h {
        for x in [0, w - 1] where m[y * w + x] != 0 && ((l.signedDistance(Pt(Double(x) + 0.5, Double(y) + 0.5)) >= 0) != keepPlus) { borderTouch += 1 }
    }
    if Double(borderTouch) < 0.3 * span { return (0, keepPlus) }
    // 第 2 轮试过“切下那块远侧是画面边框还是背景”的检验（按轮廓像素数、按垂直射线两种），
    // 能救 19、26，但把 14、16、27 等真切口也拒掉，净效果不稳，已撤掉；记在交接笔记里。
    var kinks = 0, borderEnds = 0
    for endS in [sMin, sMax] {
        let e = o + dir * endS
        if e.x < 3 || e.y < 3 || e.x > Double(w) - 3 || e.y > Double(h) - 3 { borderEnds += 1; continue }
        if endKink(e, l, keepPlus: keepPlus, mask: m, w: w, h: h, span: span) { kinks += 1 }
    }
    if kinks == 0 || kinks + borderEnds < 2 { return (0, keepPlus) }
    let shapeBonus = 1 - Double(small) / Double(total)
    return (support * (0.7 + 0.3 * shapeBonus), keepPlus)
}

/// 线的一端 e 处，前景轮廓在线两侧是否“拐”：各取离线 3%–18% 跨度、离端点 18% 跨度以内的轮廓点拟直线，
/// 两条线夹角 > 12°，或另一侧的点离主侧直线的中位距离 > max(4, 3% 跨度)，算拐。
func endKink(_ e: Pt, _ l: Line, keepPlus: Bool, mask m: [UInt8], w: Int, h: Int, span: Double) -> Bool {
    let r = 0.18 * span
    var mainPts: [Pt] = [], otherPts: [Pt] = []
    let x0 = max(1, Int(e.x - r)), x1 = min(w - 2, Int(e.x + r)), y0 = max(1, Int(e.y - r)), y1 = min(h - 2, Int(e.y + r))
    if x1 <= x0 || y1 <= y0 { return false }
    for y in y0...y1 {
        for x in x0...x1 where m[y * w + x] != 0 {
            if !(m[y * w + x - 1] == 0 || m[y * w + x + 1] == 0 || m[(y - 1) * w + x] == 0 || m[(y + 1) * w + x] == 0) { continue }
            let p = Pt(Double(x) + 0.5, Double(y) + 0.5)
            if p.dist(e) > r { continue }
            let sd = l.signedDistance(p)
            if abs(sd) < 0.03 * span || abs(sd) > r { continue }
            if (sd >= 0) == keepPlus { mainPts.append(p) } else { otherPts.append(p) }
        }
    }
    if mainPts.count < 5 || otherPts.count < 4 { return false }
    guard let (ml, _) = robustFitLine(mainPts, c: 2), let (ol, _) = robustFitLine(otherPts, c: 2) else { return false }
    if ml.angle(to: ol) > 12 * .pi / 180 { return true }
    let dev = percentile(otherPts.map { Float(abs(ml.signedDistance($0))) }, 0.5)
    return Double(dev) > max(4, 0.03 * span)
}

func regionDetect(_ f: FeatureMaps, bg: BackgroundModel, params: DetectorParams) -> RegionResult? {
    if !bg.hasBackground { return nil }
    let w = f.width, h = f.height
    var fg = [UInt8](repeating: 0, count: w * h)
    for y in 0..<h { for x in 0..<w { fg[y * w + x] = (bg.mask[y * w + x] == 0 && !f.isSkin(x, y)) ? 1 : 0 } }
    fg = largestComponent(fg, w, h)
    let fgCount = fg.reduce(0) { $0 + Int($1) }
    if Double(fgCount) < 0.12 * Double(w * h) { return nil }
    // 切书缝（最多两刀）
    let cands = houghLines(f, bg: bg, params: params)
    var cuts: [Line] = []
    for _ in 0..<2 {
        let hull = convexHull(boundaryPoints(fg, w, h, skin: { _, _ in false }).map(\.p))
        guard let q0 = maxAreaQuad(hull) else { break }
        let qo = orderClockwise(q0)
        let axes = (0..<4).map { k -> Pt in let d = qo[(k + 1) % 4] - qo[k]; return d * (1 / d.length) }
        var best: (Double, Line, Bool)?
        for c in cands {
            if cuts.contains(where: { $0.angle(to: c.line) < 0.05 && abs($0.rho - c.line.rho) < 6 }) { continue }
            let (sc, keepPlus) = gutterScore(c.line, mask: fg, w: w, h: h, f: f, hull: hull, axes: axes, params: params)
            if sc > (best?.0 ?? 0) { best = (sc, c.line, keepPlus) }
        }
        guard let (_, l, keepPlus) = best else { break }
        for y in 0..<h {
            for x in 0..<w where fg[y * w + x] != 0 {
                let sd = l.signedDistance(Pt(Double(x) + 0.5, Double(y) + 0.5))
                if (sd >= 0) != keepPlus { fg[y * w + x] = 0 }
            }
        }
        fg = largestComponent(fg, w, h)
        cuts.append(l)
    }
    // 初始四角：凸包的最大面积四边形
    let bps = boundaryPoints(fg, w, h, skin: { x, y in x >= 0 && y >= 0 && x < w && y < h && f.isSkin(x, y) })
    let hull = convexHull(bps.map(\.p))
    guard let corners4 = maxAreaQuad(hull) else { return nil }
    let ordered = orderClockwise(corners4)
    let q = Quad(ordered)
    // 每条边是否贴画面边框：边的两端都在边框 3 像素内且在同一条边框上
    let W = Double(w), H = Double(h)
    var borders: [Bool] = []
    for k in 0..<4 {
        let a = q.corners[k], b = q.corners[(k + 1) % 4]
        let t = 3.0
        borders.append((a.x < t && b.x < t) || (a.y < t && b.y < t) || (a.x > W - t && b.x > W - t) || (a.y > H - t && b.y > H - t))
    }
    // 书缝边：和第一刀平行（< 10°）且两端离这条线最近的边
    var gutterSide = -1
    if let cut = cuts.first {
        var bestD = Double.greatestFiniteMagnitude
        for k in 0..<4 {
            let a = q.corners[k], b = q.corners[(k + 1) % 4]
            if Line(through: a, b).angle(to: cut) > 10 * .pi / 180 { continue }
            let d = abs(cut.signedDistance(a)) + abs(cut.signedDistance(b))
            if d < bestD { bestD = d; gutterSide = k }
        }
        if bestD > 0.1 * Double(w + h) { gutterSide = -1 }
    }
    return RegionResult(quad: q, mask: fg, cuts: cuts, borders: borders, gutterSide: gutterSide,
                        foregroundFraction: Double(fgCount) / Double(w * h))
}

/// 用主块轮廓点拟合四边（分析图坐标）。返回四条边模型（top,right,bottom,left）。
func fitRegionSides(_ r: RegionResult, f: FeatureMaps) -> [SideModel] {
    let w = f.width, h = f.height
    let bps = boundaryPoints(r.mask, w, h, skin: { x, y in x >= 0 && y >= 0 && x < w && y < h && f.isSkin(x, y) })
    let c = r.quad.corners
    let center = Pt(c.map(\.x).reduce(0, +) / 4, c.map(\.y).reduce(0, +) / 4)
    var groups = [[Pt]](repeating: [], count: 4)
    for bp in bps where !bp.onBorder && !bp.nearSkin {
        var bestK = -1, bestD = Double.greatestFiniteMagnitude
        for k in 0..<4 {
            let d = distanceToSegment(bp.p, c[k], c[(k + 1) % 4])
            if d < bestD { bestD = d; bestK = k }
        }
        // 离角太近的点（角上圆角、卷角）不用于拟边
        let a = c[bestK], b = c[(bestK + 1) % 4]
        let L = a.dist(b)
        let t = dot(bp.p - a, b - a) / (L * L)
        if t < 0.06 || t > 0.94 { continue }
        if bestD > 0.08 * L { continue }
        groups[bestK].append(bp.p)
    }
    var models: [SideModel] = []
    for k in 0..<4 {
        let a = c[k], b = c[(k + 1) % 4]
        let d = b - a
        var n = Pt(-d.y, d.x) * (1 / d.length)
        if dot(center - a, n) < 0 { n = n * -1 }
        if r.borders[k] || groups[k].count < 8 {
            models.append(SideModel(a: a, b: b, n: n, coeffs: [0, 0], support: 0, curved: false))
            continue
        }
        let pts = groups[k].map { (0.0, $0) }
        models.append(fitSide(pts, a: a, b: b, n: n, total: max(8, Int(d.length)), allowCurve: true))
    }
    return models
}

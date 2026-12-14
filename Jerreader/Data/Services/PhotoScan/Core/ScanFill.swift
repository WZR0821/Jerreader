// Jerreader 2.10.0 拍照扫描参考实现 —— 第 7 轮起：边带填白（白行取证）、平滑填色、扩散补平。
//
// 原则（规划会话 12-10 定）：UVDoc 只管页内形变，不再定边界；输出四周边带里凡不是内容的像素都填纸白，只填不裁，尺寸不变。
// 垃圾条（页厚竖条、书沟暗带、书沟折线、邻页卷边）的特征：沿边从头贯通到尾，连上下白边、画格之间的白缝都穿过去；
// 内容（出血画格）到了白缝和白边就断。所以：
// 1. 以左边为例，“白行”= 这一行离边 10%–25% 那段 ≥ 90% 是纸（亮度 ≥ 0.8 × 纸白）。相邻白行（间隔 ≤ 2）成簇。
// 2. 每簇取最外 12% 的中位亮度剖面。某个深度（±2 像素内）在所有簇里都“不白”（< 0.7 × 该簇自己的纸白）才算垃圾；只在外框线以外找。
//    至少两簇、且分在这条边的上下两半，证据不够不动这条边。
// 3. 垃圾带 = 从边到“所有簇都不白”的最靠里位置 J；edgeWalk 允许每簇从 J 再往里走（默认 0，第 7 轮校准走了会抹掉出血画）；
//    内沿按簇中心拟一条直线（簇少于 3 个时取中位常数），线外全填纸白（出血行同样按线填），边界 1.5 像素软过渡。
// 4. 上下边同理（“白列”）。
// 分析图：页面面积平均缩到长边 600。

import Foundation

public struct JunkFillParams {
    public var analysisLong = 600
    public var whiteFrom = 0.10, whiteTo = 0.25     // 白行判定段（离边的比例）
    public var whiteFrac = 0.9
    public var paperRel: Float = 0.8                // 纸 = 亮度 ≥ 0.8 × 纸白
    public var junkRel: Float = 0.7                 // 垃圾 = 簇剖面 < 0.7 × 该簇纸白
    public var band = 0.12                          // 只看最外 12%
    public var wobble = 2                           // 每簇容许的摆动（分析图像素）
    public var frameAsJunkClusters = 1_000_000   // 第 9 轮关掉：07 右（页厚线，6 簇）和 18 右（真外框，7 簇）白行证据分不开，开着 18 缺墨 +2.05%
    public var normalize = true
    public var frameAsJunkMaxDepth = 0.04             // 只有 4% 以内的“外框”才可能是页厚线（18 号 7–8% 深的外框被当垃圾条，缺墨 +2.1%）
    public var edgeWalk = 0.0                       // 每簇内沿从 J 往里最多走多少（第 7 轮校准：走 1.5% 会抹掉 13 号右下出血画，改 0 = 只填到 J+1）
    public init() {}
}

public struct JunkFillResult {
    /// 每条边（上右下左）填白边界：沿边位置 t∈[0,1] → 深度比例 = a + b·t；nil = 这条边没动。
    public var lines: [(a: Double, b: Double)?] = [nil, nil, nil, nil]
    public var clusters = [0, 0, 0, 0]               // 每条边的白行（列）簇数
    public var evidence = [false, false, false, false]  // 这条边证据够（≥ 2 簇、分在两半）
    public var frameWasJunk = [false, false, false, false]  // 检出的“外框”其实贯通所有白行簇，按垃圾条算
}

/// 白行取证：返回每条边的填白线（分析图上量，比例表示）。page 是转正、未增强的页面。
public func junkStripEvidence(_ page: RGBImage, frameDepth: [Double?] = [nil, nil, nil, nil],
                              frameAsJunkAllowed: [Bool] = [true, true, true, true], params: JunkFillParams = JunkFillParams()) -> JunkFillResult {
    let (w, h) = fitLongSide(page.width, page.height, params.analysisLong)
    var L = areaResize(page.luma(), to: w, h)
    // 第 8 轮：按当地纸白归一（±6% 长边的最大值再模糊），取证前去掉阴影；增强前的页上，阴影一侧的白行凑不够簇
    if params.normalize {
        let r = max(3, Int(0.06 * Double(max(w, h))))
        var m1 = L.data, m2 = L.data
        for y in 0..<h { for x in 0..<w { var m: Float = 0; for k in max(0, x - r)...min(w - 1, x + r) { m = max(m, L.data[y * w + k]) }; m1[y * w + x] = m } }
        for y in 0..<h { for x in 0..<w { var m: Float = 0; for k in max(0, y - r)...min(h - 1, y + r) { m = max(m, m1[k * w + x]) }; m2[y * w + x] = m } }
        let bg = gaussianBlur(Plane(width: w, height: h, data: m2), sigma: Float(r) / 2)
        let gmax = bg.data.max() ?? 1
        for i in 0..<L.data.count { L.data[i] = L.data[i] / max(1e-3, bg.data[i]) * gmax }
    }
    var central: [Float] = []
    for y in stride(from: h / 4, to: 3 * h / 4, by: 2) { for x in stride(from: w / 4, to: 3 * w / 4, by: 2) { central.append(L.data[y * w + x]) } }
    let P = percentile(central, 0.9)
    var res = JunkFillResult()
    for side in 0..<4 {
        let vertical = side % 2 == 1
        let along = vertical ? h : w, depthN = vertical ? w : h
        let d0 = Int(params.whiteFrom * Double(depthN)), d1 = max(d0 + 1, Int(params.whiteTo * Double(depthN)))
        let bandN = max(3, Int(params.band * Double(depthN)))
        // 白行
        var white = [Bool](repeating: false, count: along)
        for a in 0..<along {
            var c = 0
            for d in d0..<d1 where L.data[sideIndex(side, a: a, d: d, w: w, h: h)] >= params.paperRel * P { c += 1 }
            white[a] = Double(c) >= params.whiteFrac * Double(d1 - d0)
        }
        // 成簇
        var clusters: [[Int]] = []
        var cur: [Int] = []
        var gap = 0
        for a in 0..<along {
            if white[a] { cur.append(a); gap = 0 } else if !cur.isEmpty {
                gap += 1
                if gap > 2 { if cur.count >= 2 { clusters.append(cur) }; cur = []; gap = 0 }
            }
        }
        if cur.count >= 2 { clusters.append(cur) }
        res.clusters[side] = clusters.count
        guard clusters.count >= 2 else { continue }
        let centers = clusters.map { Double($0.reduce(0, +)) / Double($0.count) / Double(along) }
        guard centers.contains(where: { $0 < 0.5 }), centers.contains(where: { $0 >= 0.5 }) else { continue }
        // 每簇的中位剖面和自己的纸白
        var profs: [[Float]] = [], levels: [Float] = []
        for c in clusters {
            var prof = [Float](repeating: 0, count: bandN)
            for d in 0..<bandN { prof[d] = percentile(c.map { L.data[sideIndex(side, a: $0, d: d, w: w, h: h)] }, 0.5) }
            var lv: [Float] = []
            for a in c { for d in stride(from: d0, to: d1, by: 2) { lv.append(L.data[sideIndex(side, a: a, d: d, w: w, h: h)]) } }
            profs.append(prof); levels.append(percentile(lv, 0.5))
        }
        res.evidence[side] = true
        // 所有簇都不白的最靠里位置（每簇容许 ±wobble 像素摆动，书沟折线是弯的）；画格线护栏：只在外框线以外找
        var limit = frameDepth[side].map { min(bandN, Int(($0 - 0.003) * Double(depthN))) } ?? bandN
        let wob = params.wobble
        // 第 8 轮：画格线检测会把页厚线、书沟折线本身当成外框（07 右 3.5%、23 右 0.7%、25 右 1.2%）。
        // 这条“外框”要是穿过 ≥ frameAsJunkClusters 个白行簇、每簇都暗，就当垃圾条：外框贯通不了这么多白缝和白边。
        if limit < bandN, frameAsJunkAllowed[side], clusters.count >= params.frameAsJunkClusters, let fdep = frameDepth[side], fdep <= params.frameAsJunkMaxDepth {
            let fd = min(bandN - 1, Int(fdep * Double(depthN)))
            var all = true
            for k in 0..<profs.count {
                var dk = false
                for e in max(0, fd - wob)...min(bandN - 1, fd + wob) where profs[k][e] < params.junkRel * levels[k] { dk = true; break }
                if !dk { all = false; break }
            }
            if all { limit = bandN; res.frameWasJunk[side] = true }
        }
        var J = -1
        for d in 0..<max(0, limit) {
            var all = true
            for k in 0..<profs.count {
                var dk = false
                for e in max(0, d - wob)...min(bandN - 1, d + wob) where profs[k][e] < params.junkRel * levels[k] { dk = true; break }
                if !dk { all = false; break }
            }
            if all { J = d }
        }
        if ProcessInfo.processInfo.environment["DEBUG_JUNK"] != nil { print("junk side", side, "簇", clusters.count, "J", J, "limit", limit) }
        guard J >= 0 else { continue }
        // 每簇内沿：从 J 附近最靠里的暗处往里走到第一个白位置
        var edges: [Double] = []
        var edgeCenters: [Double] = []
        for k in 0..<profs.count {
            var e = J
            for q in J...min(bandN - 1, J + wob) where profs[k][q] < params.junkRel * levels[k] { e = q }
            // 往里最多走 1.5%（垃圾条窄；第 7 轮校准 13 号一簇走进灰色画里，拟出来的线填了 3.5% 页面）
            let cap = min(bandN, max(limit, J + 1), J + 1 + Int(params.edgeWalk * Double(depthN)))
            if e > J + wob { e = J }   // J 附近的暗位置只用来对齐摆动，不往里多填
            while e + 1 < cap && profs[k][e + 1] < params.paperRel * levels[k] { e += 1 }
            edges.append(Double(e + 1) / Double(depthN)); edgeCenters.append(centers[k])
        }
        if edges.count >= 5 {
            let n = Double(edges.count)
            let mx = edgeCenters.reduce(0, +) / n, my = edges.reduce(0, +) / n
            var sxy = 0.0, sxx = 0.0
            for i in 0..<edges.count { sxy += (edgeCenters[i] - mx) * (edges[i] - my); sxx += (edgeCenters[i] - mx) * (edgeCenters[i] - mx) }
            let b = sxx > 1e-9 ? sxy / sxx : 0
            res.lines[side] = (my - b * mx, b)
        } else {
            res.lines[side] = (edges.sorted()[edges.count / 2], 0)
        }
        // 上限：不超过最外 band
        if let l = res.lines[side] {
            let cap = params.band
            res.lines[side] = (min(l.a, cap), max(-cap, min(cap, l.b)))
        }
    }
    return res
}

/// 按填白线把边带填成纸色（1.5 像素软过渡），返回填了的像素掩膜（页面全分辨率）。
public func applyJunkFill(_ page: inout RGBImage, lines: [(a: Double, b: Double)?], paper: (Float, Float, Float)) -> [Bool] {
    let W = page.width, H = page.height
    var filled = [Bool](repeating: false, count: W * H)
    for y in 0..<H {
        for x in 0..<W {
            var alpha: Float = 0
            for side in 0..<4 {
                guard let l = lines[side] else { continue }
                let vertical = side % 2 == 1
                let t = vertical ? (Double(y) + 0.5) / Double(H) : (Double(x) + 0.5) / Double(W)
                let depthPx = vertical ? Double(W) : Double(H)
                let lim = max(0, l.a + l.b * t) * depthPx
                let d: Double
                switch side { case 0: d = Double(y) + 0.5; case 1: d = Double(W - x) - 0.5; case 2: d = Double(H - y) - 0.5; default: d = Double(x) + 0.5 }
                // lim 以内 α=1，lim..lim+1.5 线性过渡
                let a = Float(max(0, min(1, (lim + 1.5 - d) / 1.5)))
                alpha = max(alpha, a)
            }
            if alpha > 0 {
                let k = y * W + x
                page.r.data[k] = page.r.data[k] * (1 - alpha) + paper.0 * alpha
                page.g.data[k] = page.g.data[k] * (1 - alpha) + paper.1 * alpha
                page.b.data[k] = page.b.data[k] * (1 - alpha) + paper.2 * alpha
                if alpha >= 0.5 { filled[k] = true }
            }
        }
    }
    return filled
}

/// 纸色：页面亮度第 85 百分位以上像素的 RGB 中位数。
public func paperColor(_ page: RGBImage) -> (Float, Float, Float) {
    let L = page.luma()
    let p85 = percentile(stride(from: 0, to: L.data.count, by: 7).map { L.data[$0] }, 0.85)
    var rs: [Float] = [], gs: [Float] = [], bs: [Float] = []
    var i = 0
    while i < L.data.count { if L.data[i] >= p85 { rs.append(page.r.data[i]); gs.append(page.g.data[i]); bs.append(page.b.data[i]) }; i += 5 }
    if rs.isEmpty { return (245, 245, 245) }
    return (percentile(rs, 0.5), percentile(gs, 0.5), percentile(bs, 0.5))
}

/// 扩散补平（多尺度推拉）：mask 为真的像素按周围已知像素平滑补上。只在掩膜外接框外扩 8 像素的范围里做。
/// 拉：逐级 2×2 合并，值 = Σ(权·值)/Σ权，权 = min(1, Σ权)；推：从最粗一级往回，未知部分 = 本级权·本级值 + (1−权)·上一级双线性放大。
public func inpaintPushPull(_ page: inout RGBImage, mask: [Bool]) {
    let W = page.width, H = page.height
    var x0 = W, y0 = H, x1 = -1, y1 = -1
    for y in 0..<H { for x in 0..<W where mask[y * W + x] { x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y) } }
    if x1 < 0 { return }
    x0 = max(0, x0 - 8); y0 = max(0, y0 - 8); x1 = min(W - 1, x1 + 8); y1 = min(H - 1, y1 + 8)
    let bw = x1 - x0 + 1, bh = y1 - y0 + 1
    for ch in 0..<3 {
        var levels: [(v: [Float], wt: [Float], w: Int, h: Int)] = []
        var v = [Float](repeating: 0, count: bw * bh), wt = v
        for y in 0..<bh { for x in 0..<bw {
            let k = (y + y0) * W + (x + x0)
            let src = ch == 0 ? page.r.data[k] : (ch == 1 ? page.g.data[k] : page.b.data[k])
            let known = !mask[k]
            v[y * bw + x] = known ? src : 0; wt[y * bw + x] = known ? 1 : 0
        } }
        levels.append((v, wt, bw, bh))
        while levels.last!.w > 1 || levels.last!.h > 1 {
            let p = levels.last!
            let nw = max(1, (p.w + 1) / 2), nh = max(1, (p.h + 1) / 2)
            var nv = [Float](repeating: 0, count: nw * nh), nwt = nv
            for y in 0..<nh { for x in 0..<nw {
                var sv: Float = 0, sw: Float = 0
                for dy in 0..<2 { for dx in 0..<2 {
                    let xx = 2 * x + dx, yy = 2 * y + dy
                    if xx < p.w && yy < p.h { let i = yy * p.w + xx; sv += p.v[i] * p.wt[i]; sw += p.wt[i] }
                } }
                nv[y * nw + x] = sw > 0 ? sv / sw : 0; nwt[y * nw + x] = min(1, sw)
            } }
            levels.append((nv, nwt, nw, nh))
        }
        for k in stride(from: levels.count - 2, through: 0, by: -1) {
            let c = levels[k + 1]
            var p = levels[k]
            for y in 0..<p.h { for x in 0..<p.w {
                let i = y * p.w + x
                if p.wt[i] >= 1 { continue }
                // 上一级双线性（像素中心对齐）
                let fx = min(Float(c.w - 1), max(0, (Float(x) + 0.5) / 2 - 0.5)), fy = min(Float(c.h - 1), max(0, (Float(y) + 0.5) / 2 - 0.5))
                let ix = Int(fx), iy = Int(fy), ax = fx - Float(ix), ay = fy - Float(iy)
                let ix1 = min(c.w - 1, ix + 1), iy1 = min(c.h - 1, iy + 1)
                let up = (c.v[iy * c.w + ix] * (1 - ax) + c.v[iy * c.w + ix1] * ax) * (1 - ay) + (c.v[iy1 * c.w + ix] * (1 - ax) + c.v[iy1 * c.w + ix1] * ax) * ay
                p.v[i] = p.wt[i] * p.v[i] + (1 - p.wt[i]) * up
                p.wt[i] = 1
            } }
            levels[k] = p
        }
        let out = levels[0].v
        for y in 0..<bh { for x in 0..<bw {
            let k = (y + y0) * W + (x + x0)
            guard mask[k] else { continue }
            if ch == 0 { page.r.data[k] = out[y * bw + x] } else if ch == 1 { page.g.data[k] = out[y * bw + x] } else { page.b.data[k] = out[y * bw + x] }
        } }
    }
}

/// 按掩膜（分析图尺寸）软边填纸色：掩膜 σ=1 格高斯模糊后双线性取 α。
public func fillMaskSoft(_ page: inout RGBImage, mask: [Bool], maskW: Int, maskH: Int, paper: (Float, Float, Float)) {
    let soft = gaussianBlur(Plane(width: maskW, height: maskH, data: mask.map { $0 ? 1 : 0 }), sigma: 1)
    let W = page.width, H = page.height
    for y in 0..<H {
        let fy = Float((Double(y) + 0.5) / Double(H) * Double(maskH))
        for x in 0..<W {
            let a = min(1, 2 * soft.sample(Float((Double(x) + 0.5) / Double(W) * Double(maskW)), fy))
            if a > 0.01 {
                let k = y * W + x
                page.r.data[k] = page.r.data[k] * (1 - a) + paper.0 * a
                page.g.data[k] = page.g.data[k] * (1 - a) + paper.1 * a
                page.b.data[k] = page.b.data[k] * (1 - a) + paper.2 * a
            }
        }
    }
}

/// 书沟折线几何夹（白行法证据不够时的次选）：输出页（分析图 outW×outH）上，来源点落在本地检出四边形书沟边外侧、
/// 超出 tol（工作图像素）的格子。只看页面书沟一侧最外 band，且在外框线以外。
/// quadGutter：四边形上书沟那条边的序号（corners[g] → corners[g+1]）；pageSide：它在转正页面上是哪条边（上右下左）。
public func gutterClipMask(map: PageMap, quad: Quad, quadGutter g: Int, pageSide: Int, outW: Int, outH: Int,
                           tol: Double, band: Double = 0.12, frameDepth: Double? = nil) -> [Bool] {
    let c = quad.corners
    let a = c[g], b = c[(g + 1) % 4]
    let cx = c.map(\.x).reduce(0, +) / 4, cy = c.map(\.y).reduce(0, +) / 4
    let nx0 = -(b.y - a.y), ny0 = b.x - a.x
    let len = max(1e-9, (nx0 * nx0 + ny0 * ny0).squareRoot())
    var nx = nx0 / len, ny = ny0 / len
    if (cx - a.x) * nx + (cy - a.y) * ny > 0 { nx = -nx; ny = -ny }     // 法向朝外
    let lim = min(band, frameDepth.map { $0 - 0.003 } ?? band)
    var m = [Bool](repeating: false, count: outW * outH)
    for y in 0..<outH { for x in 0..<outW {
        let u = (Double(x) + 0.5) / Double(outW), v = (Double(y) + 0.5) / Double(outH)
        let depth: Double
        switch pageSide { case 0: depth = v; case 1: depth = 1 - u; case 2: depth = 1 - v; default: depth = u }
        guard depth < lim else { continue }
        let p = map.point(u, v)
        if (p.x - a.x) * nx + (p.y - a.y) * ny > tol { m[y * outW + x] = true }
    } }
    return m
}

/// 掩膜里和图像边框连通（4 邻接）的部分。
public func borderConnected(_ mask: [UInt8], w: Int, h: Int) -> [UInt8] {
    var out = [UInt8](repeating: 0, count: w * h)
    var stack: [Int] = []
    for x in 0..<w { stack.append(x); stack.append((h - 1) * w + x) }
    for y in 0..<h { stack.append(y * w); stack.append(y * w + w - 1) }
    while let i = stack.popLast() {
        guard mask[i] != 0, out[i] == 0 else { continue }
        out[i] = 1
        let x = i % w, y = i / w
        if x > 0 { stack.append(i - 1) }
        if x < w - 1 { stack.append(i + 1) }
        if y > 0 { stack.append(i - w) }
        if y < h - 1 { stack.append(i + w) }
    }
    return out
}

/// 掩膜里有像素落在多边形外（或连到图像边框）的连通块（4 邻接）。
public func componentsOutside(_ mask: [UInt8], w: Int, h: Int, polygon: [Pt]) -> [UInt8] {
    var lab = [Int32](repeating: -1, count: w * h)
    var keep: [Bool] = []
    var stack: [Int] = []
    for s0 in 0..<(w * h) where mask[s0] != 0 && lab[s0] < 0 {
        let id = Int32(keep.count)
        var outside = false
        lab[s0] = id; stack.append(s0)
        while let i = stack.popLast() {
            let x = i % w, y = i / w
            if !outside && (x == 0 || y == 0 || x == w - 1 || y == h - 1 || !pointInPolygon(Pt(Double(x) + 0.5, Double(y) + 0.5), polygon)) { outside = true }
            for j in [x > 0 ? i - 1 : -1, x < w - 1 ? i + 1 : -1, y > 0 ? i - w : -1, y < h - 1 ? i + w : -1] where j >= 0 && mask[j] != 0 && lab[j] < 0 {
                lab[j] = id; stack.append(j)
            }
        }
        keep.append(outside)
    }
    return (0..<(w * h)).map { lab[$0] >= 0 && keep[Int(lab[$0])] ? 1 : 0 }
}

/// 射线法判点在多边形内。
public func pointInPolygon(_ p: Pt, _ poly: [Pt]) -> Bool {
    var inside = false
    var j = poly.count - 1
    for i in 0..<poly.count {
        let a = poly[i], b = poly[j]
        if (a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x { inside.toggle() }
        j = i
    }
    return inside
}

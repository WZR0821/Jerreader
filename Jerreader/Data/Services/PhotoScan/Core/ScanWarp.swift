// Jerreader 2.10.0 拍照扫描参考实现 —— 页面映射与重采样（矫正、展平共用）。
//
// 做法：先把“输出像素 → 照片坐标”的映射在粗网格上算出来（每 meshStep 个输出像素一个节点），
// 网格内对坐标做双线性插值，再在照片上双线性取样。这样任何映射（单应、带弯边的 Coons、柱面）
// 都走同一条重采样路径，安卓照着写也只需要一个 remap。
// 输出比照片里的页面小很多时（缩小比 > 1.25），每个输出像素取 k×k 个子样本平均（k = ceil(比)），
// 相当于缩小前先按比例模糊，保护网点。

import Foundation

/// 边：从一个角到另一个角的折线（照片坐标），至少 2 个点；首尾就是两个角。
public struct EdgeCurve: Codable {
    public var points: [Pt]
    public init(_ points: [Pt]) { self.points = points }
    public static func straight(_ a: Pt, _ b: Pt) -> EdgeCurve { EdgeCurve([a, b]) }

    /// 过两角和一个中点的二次曲线（中点取在 t=0.5），采样成 n 段折线。
    public static func quadratic(_ a: Pt, mid m: Pt, _ b: Pt, segments n: Int = 32) -> EdgeCurve {
        let c = m * 2 - (a + b) * 0.5      // 二次贝塞尔控制点
        return EdgeCurve((0...n).map { i in
            let t = Double(i) / Double(n)
            return a * ((1 - t) * (1 - t)) + c * (2 * t * (1 - t)) + b * (t * t)
        })
    }
}

/// 页面映射：单位正方形 (u, v) ∈ [0,1]²（u 向右、v 向下，摆正后的页面）→ 照片坐标。
public protocol PageMap {
    func point(_ u: Double, _ v: Double) -> Pt
}

/// 纯透视：四角的单应。
public struct QuadMap: PageMap {
    public let h: Homography
    public init?(_ q: Quad) {
        guard let h = Homography.from([Pt(0, 0), Pt(1, 0), Pt(1, 1), Pt(0, 1)], to: q.corners) else { return nil }
        self.h = h
    }
    public func point(_ u: Double, _ v: Double) -> Pt { h.apply(Pt(u, v)) }
}

/// 透视 + 弯边：先用四角单应，再把四条边相对各自弦的偏移按 Coons 方式混合进来。
/// 弯边的参数化：把曲线上的点投到弦上、经单应反算出参数 t，这样透视下的远近压缩也算进去了。
public struct CurvedQuadMap: PageMap {
    public let base: QuadMap
    let top: [Pt], bottom: [Pt], left: [Pt], right: [Pt]   // 各边在 t = i/(n-1) 处的偏移
    let n: Int

    /// top: tl→tr，bottom: bl→br，left: tl→bl，right: tr→br。
    public init?(quad q: Quad, top: EdgeCurve, bottom: EdgeCurve, left: EdgeCurve, right: EdgeCurve, samples: Int = 65) {
        guard let b = QuadMap(q) else { return nil }
        base = b; n = samples
        guard let inv = Homography.from(q.corners, to: [Pt(0, 0), Pt(1, 0), Pt(1, 1), Pt(0, 1)]) else { return nil }
        func residual(_ e: EdgeCurve, horizontal: Bool, fixed: Double) -> [Pt] {
            // 曲线上每个点 → 反算的参数 s（沿边方向的单位坐标），偏移 = 点 − 弦上同参数的点。
            var ts: [Double] = [], ds: [Pt] = []
            for p in e.points {
                // 弦上参数：把点投到弦（直线）上后反算单应。
                let a = e.points.first!, z = e.points.last!
                let d = z - a, l2 = dot(d, d)
                let tt = l2 > 0 ? dot(p - a, d) / l2 : 0
                let onChord = a + d * tt
                let uv = inv.apply(onChord)
                let s = horizontal ? uv.x : uv.y
                let chordPt = horizontal ? b.point(s, fixed) : b.point(fixed, s)
                ts.append(s); ds.append(p - chordPt)
            }
            // 重采样到等间隔 t
            return (0..<samples).map { i in
                let t = Double(i) / Double(samples - 1)
                return interpolate(ts, ds, at: t)
            }
        }
        self.top = residual(top, horizontal: true, fixed: 0)
        self.bottom = residual(bottom, horizontal: true, fixed: 1)
        self.left = residual(left, horizontal: false, fixed: 0)
        self.right = residual(right, horizontal: false, fixed: 1)
    }

    @inline(__always) func lookup(_ arr: [Pt], _ t: Double) -> Pt {
        let f = max(0, min(1, t)) * Double(n - 1)
        let i = min(n - 2, Int(f)), a = f - Double(i)
        return Pt.lerp(arr[i], arr[i + 1], a)
    }

    public func point(_ u: Double, _ v: Double) -> Pt {
        let p = base.point(u, v)
        let d = lookup(top, u) * (1 - v) + lookup(bottom, u) * v + lookup(left, v) * (1 - u) + lookup(right, v) * u
        // 角上偏移为 0（曲线过角），Coons 的角修正项省略。
        return p + d
    }
}

/// 在单调（不一定）的采样 (ts, ds) 上按 t 线性插值；先按 t 排序。
func interpolate(_ ts: [Double], _ ds: [Pt], at t: Double) -> Pt {
    let idx = ts.indices.sorted { ts[$0] < ts[$1] }
    let st = idx.map { ts[$0] }, sd = idx.map { ds[$0] }
    if t <= st[0] { return sd[0] }
    if t >= st[st.count - 1] { return sd[sd.count - 1] }
    var k = 0
    while k + 1 < st.count && st[k + 1] < t { k += 1 }
    let span = st[k + 1] - st[k]
    let a = span > 1e-12 ? (t - st[k]) / span : 0
    return Pt.lerp(sd[k], sd[k + 1], a)
}

/// 按映射重采样出 outW×outH 的页面。`sourceScale` = 照片里页面的像素尺寸 / 输出尺寸（估计值），
/// 大于 1.25 时按 k×k 超采样平均。
public func warpPage(_ img: RGBImage, map: PageMap, outW: Int, outH: Int, sourceScale: Double, meshStep: Int = 8) -> RGBImage {
    let k = sourceScale > 1.25 ? Int(sourceScale.rounded(.up)) : 1
    // 网格节点：输出像素坐标 0, step, 2·step, …, 以及最后一格的边界
    let gw = outW / meshStep + 2, gh = outH / meshStep + 2
    var gx = [Float](repeating: 0, count: gw * gh), gy = gx
    for j in 0..<gh {
        for i in 0..<gw {
            let p = map.point(Double(i * meshStep) / Double(outW), Double(j * meshStep) / Double(outH))
            gx[j * gw + i] = Float(p.x); gy[j * gw + i] = Float(p.y)
        }
    }
    var r = [Float](repeating: 0, count: outW * outH), g = r, b = r
    let inv = 1 / Float(meshStep)
    let sub = 1 / Float(k)
    let norm = 1 / Float(k * k)
    for y in 0..<outH {
        for x in 0..<outW {
            var ar: Float = 0, ag: Float = 0, ab: Float = 0
            for sy in 0..<k {
                let oy = Float(y) + (Float(sy) + 0.5) * sub
                let fy = oy * inv
                let j = min(gh - 2, Int(fy)), ay = fy - Float(j)
                for sx in 0..<k {
                    let ox = Float(x) + (Float(sx) + 0.5) * sub
                    let fx = ox * inv
                    let i = min(gw - 2, Int(fx)), ax = fx - Float(i)
                    let i00 = j * gw + i
                    let px = (gx[i00] * (1 - ax) + gx[i00 + 1] * ax) * (1 - ay) + (gx[i00 + gw] * (1 - ax) + gx[i00 + gw + 1] * ax) * ay
                    let py = (gy[i00] * (1 - ax) + gy[i00 + 1] * ax) * (1 - ay) + (gy[i00 + gw] * (1 - ax) + gy[i00 + gw + 1] * ax) * ay
                    ar += img.r.sample(px, py); ag += img.g.sample(px, py); ab += img.b.sample(px, py)
                }
            }
            let o = y * outW + x
            r[o] = ar * norm; g[o] = ag * norm; b[o] = ab * norm
        }
    }
    return RGBImage(r: Plane(width: outW, height: outH, data: r), g: Plane(width: outW, height: outH, data: g),
                    b: Plane(width: outW, height: outH, data: b))
}

/// 映射在照片里的页面尺寸（沿上下边、左右边的折线长度平均），用来定输出尺寸。
public func mappedSize(_ map: PageMap, samples: Int = 32) -> (w: Double, h: Double) {
    func len(_ f: (Double) -> Pt) -> Double {
        var l = 0.0, prev = f(0)
        for i in 1...samples { let p = f(Double(i) / Double(samples)); l += p.dist(prev); prev = p }
        return l
    }
    let w = (len { map.point($0, 0) } + len { map.point($0, 1) }) / 2
    let h = (len { map.point(0, $0) } + len { map.point(1, $0) }) / 2
    return (w, h)
}

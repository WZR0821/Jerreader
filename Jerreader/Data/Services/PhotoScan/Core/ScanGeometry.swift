// Jerreader 2.10.0 拍照扫描参考实现 —— 几何：点、直线、单应、拟合。
// 几何一律用 Double。坐标是连续坐标（像素中心在 +0.5）。

import Foundation

public struct Pt: Equatable, Codable {
    public var x: Double
    public var y: Double
    public init(_ x: Double, _ y: Double) { self.x = x; self.y = y }
    public static func + (a: Pt, b: Pt) -> Pt { Pt(a.x + b.x, a.y + b.y) }
    public static func - (a: Pt, b: Pt) -> Pt { Pt(a.x - b.x, a.y - b.y) }
    public static func * (a: Pt, s: Double) -> Pt { Pt(a.x * s, a.y * s) }
    public var length: Double { (x * x + y * y).squareRoot() }
    public func dist(_ o: Pt) -> Double { (self - o).length }
    public static func lerp(_ a: Pt, _ b: Pt, _ t: Double) -> Pt { Pt(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t) }
}

@inline(__always) func cross(_ a: Pt, _ b: Pt) -> Double { a.x * b.y - a.y * b.x }
@inline(__always) func dot(_ a: Pt, _ b: Pt) -> Double { a.x * b.x + a.y * b.y }

/// 法向式直线：x·cosθ + y·sinθ = ρ（|n| = 1）。
public struct Line: Codable {
    public var nx: Double
    public var ny: Double
    public var rho: Double
    public init(nx: Double, ny: Double, rho: Double) {
        let l = (nx * nx + ny * ny).squareRoot()
        self.nx = nx / l; self.ny = ny / l; self.rho = rho / l
    }
    public init(theta: Double, rho: Double) { self.init(nx: cos(theta), ny: sin(theta), rho: rho) }
    /// 过两点。
    public init(through a: Pt, _ b: Pt) {
        let d = b - a
        self.init(nx: -d.y, ny: d.x, rho: -d.y * a.x + d.x * a.y)
    }
    /// 有符号距离（法向一侧为正）。
    @inline(__always) public func signedDistance(_ p: Pt) -> Double { nx * p.x + ny * p.y - rho }
    public var direction: Pt { Pt(-ny, nx) }
    public func intersect(_ o: Line) -> Pt? {
        let det = nx * o.ny - ny * o.nx
        if abs(det) < 1e-9 { return nil }
        return Pt((rho * o.ny - ny * o.rho) / det, (nx * o.rho - rho * o.nx) / det)
    }
    /// 两线夹角（0–π/2）。
    public func angle(to o: Line) -> Double { acos(min(1, abs(nx * o.nx + ny * o.ny))) }
}

/// 加权总体最小二乘直线拟合（主成分方向）。点少于 2 返回 nil。
public func fitLine(_ pts: [Pt], weights: [Double]? = nil) -> Line? {
    if pts.count < 2 { return nil }
    var sw = 0.0, mx = 0.0, my = 0.0
    for (i, p) in pts.enumerated() { let w = weights?[i] ?? 1; sw += w; mx += w * p.x; my += w * p.y }
    if sw <= 0 { return nil }
    mx /= sw; my /= sw
    var sxx = 0.0, sxy = 0.0, syy = 0.0
    for (i, p) in pts.enumerated() {
        let w = weights?[i] ?? 1, dx = p.x - mx, dy = p.y - my
        sxx += w * dx * dx; sxy += w * dx * dy; syy += w * dy * dy
    }
    // 最小特征值对应的特征向量是法向。
    let theta = 0.5 * atan2(2 * sxy, sxx - syy)   // 主方向角
    let dir = Pt(cos(theta), sin(theta))
    return Line(nx: -dir.y, ny: dir.x, rho: -dir.y * mx + dir.x * my)
}

/// 稳健直线拟合：IRLS + Tukey 权（c 像素）。先用全部点，迭代 iterations 次。
public func robustFitLine(_ pts: [Pt], c: Double, iterations: Int = 6) -> (line: Line, inlierRatio: Double)? {
    guard var line = fitLine(pts) else { return nil }
    var w = [Double](repeating: 1, count: pts.count)
    for _ in 0..<iterations {
        for (i, p) in pts.enumerated() {
            let r = abs(line.signedDistance(p)) / c
            w[i] = r < 1 ? (1 - r * r) * (1 - r * r) : 0
        }
        guard let l = fitLine(pts, weights: w) else { break }
        line = l
    }
    let inl = pts.filter { abs(line.signedDistance($0)) < c }.count
    return (line, Double(inl) / Double(max(1, pts.count)))
}

/// 加权多项式最小二乘 y = Σ a_k t^k（k ≤ degree），正规方程 + 高斯消元。
public func polyFit(_ t: [Double], _ y: [Double], degree: Int, weights: [Double]? = nil) -> [Double]? {
    let n = degree + 1
    if t.count < n { return nil }
    var a = [[Double]](repeating: [Double](repeating: 0, count: n + 1), count: n)
    for i in 0..<t.count {
        let w = weights?[i] ?? 1
        if w <= 0 { continue }
        var pw = [Double](repeating: 1, count: 2 * n)
        for k in 1..<(2 * n) { pw[k] = pw[k - 1] * t[i] }
        for r in 0..<n {
            for c in 0..<n { a[r][c] += w * pw[r + c] }
            a[r][n] += w * pw[r] * y[i]
        }
    }
    return solveLinear(&a, n)
}

public func polyEval(_ c: [Double], _ t: Double) -> Double {
    var acc = 0.0
    for k in stride(from: c.count - 1, through: 0, by: -1) { acc = acc * t + c[k] }
    return acc
}

/// 增广矩阵 a（n×(n+1)）的部分选主元高斯消元。奇异返回 nil。
func solveLinear(_ a: inout [[Double]], _ n: Int) -> [Double]? {
    for col in 0..<n {
        var piv = col
        for r in (col + 1)..<max(col + 1, n) where abs(a[r][col]) > abs(a[piv][col]) { piv = r }
        if abs(a[piv][col]) < 1e-12 { return nil }
        if piv != col { a.swapAt(piv, col) }
        for r in 0..<n where r != col {
            let f = a[r][col] / a[col][col]
            if f == 0 { continue }
            for c in col...n { a[r][c] -= f * a[col][c] }
        }
    }
    return (0..<n).map { a[$0][n] / a[$0][$0] }
}

/// 3×3 单应（行优先，h[8] 归一为 1）。
public struct Homography {
    public var h: [Double]
    public init(_ h: [Double]) { self.h = h }

    @inline(__always) public func apply(_ p: Pt) -> Pt {
        let w = h[6] * p.x + h[7] * p.y + h[8]
        return Pt((h[0] * p.x + h[1] * p.y + h[2]) / w, (h[3] * p.x + h[4] * p.y + h[5]) / w)
    }

    /// 由 4 对点求 src→dst 的单应（直接线性变换，8×8 方程）。
    public static func from(_ src: [Pt], to dst: [Pt]) -> Homography? {
        precondition(src.count == 4 && dst.count == 4)
        var a = [[Double]](repeating: [Double](repeating: 0, count: 9), count: 8)
        for i in 0..<4 {
            let (x, y, u, v) = (src[i].x, src[i].y, dst[i].x, dst[i].y)
            a[2 * i] = [x, y, 1, 0, 0, 0, -u * x, -u * y, u]
            a[2 * i + 1] = [0, 0, 0, x, y, 1, -v * x, -v * y, v]
        }
        guard let s = solveLinear(&a, 8) else { return nil }
        return Homography(s + [1])
    }
}

/// 页面四边形：按“摆正后的页面”顺序 左上、右上、右下、左下（照片坐标）。
public struct Quad: Codable {
    public var tl: Pt, tr: Pt, br: Pt, bl: Pt
    public init(_ tl: Pt, _ tr: Pt, _ br: Pt, _ bl: Pt) { self.tl = tl; self.tr = tr; self.br = br; self.bl = bl }
    public var corners: [Pt] { [tl, tr, br, bl] }
    public init(_ c: [Pt]) { self.init(c[0], c[1], c[2], c[3]) }

    public func scaled(_ s: Double) -> Quad { Quad(corners.map { $0 * s }) }

    /// 有向面积（顺时针为正，y 向下的图像坐标）。
    public var signedArea: Double {
        let c = corners
        var a = 0.0
        for i in 0..<4 { a += cross(c[i], c[(i + 1) % 4]) }
        return a / 2
    }

    /// 是否为凸四边形（四个叉积同号）。
    public var isConvex: Bool {
        let c = corners
        var sign = 0.0
        for i in 0..<4 {
            let z = cross(c[(i + 1) % 4] - c[i], c[(i + 2) % 4] - c[(i + 1) % 4])
            if abs(z) < 1e-9 { return false }
            if sign == 0 { sign = z } else if sign * z < 0 { return false }
        }
        return true
    }

    /// 四个内角里最小的（度）。
    public var minInteriorAngle: Double {
        let c = corners
        var m = 180.0
        for i in 0..<4 {
            let a = c[(i + 3) % 4] - c[i], b = c[(i + 1) % 4] - c[i]
            let ang = acos(max(-1, min(1, dot(a, b) / (a.length * b.length)))) * 180 / .pi
            m = min(m, ang)
        }
        return m
    }

    /// 摆正后的宽高估计（对边平均）。
    public var meanSize: (w: Double, h: Double) {
        ((tl.dist(tr) + bl.dist(br)) / 2, (tl.dist(bl) + tr.dist(br)) / 2)
    }

    /// 按顺时针 quarter×90° 旋转“页面顺序”（照片坐标不变，只换哪个角算左上）。
    /// 页面要顺时针转 q 次才正 ⇒ 现在照片里页面的左上角在原来的“左下”位置……
    public func reordered(rotationQuarters q: Int) -> Quad {
        let c = corners
        let k = ((q % 4) + 4) % 4
        // 顺时针转 k 次后的左上角，是转之前按 tl,tr,br,bl 顺序往后数 (4-k)%4 个。
        return Quad((0..<4).map { c[($0 + 4 - k) % 4] })
    }
}

/// 点到线段的距离。
public func distanceToSegment(_ p: Pt, _ a: Pt, _ b: Pt) -> Double {
    let d = b - a
    let l2 = dot(d, d)
    if l2 == 0 { return p.dist(a) }
    let t = max(0, min(1, dot(p - a, d) / l2))
    return p.dist(a + d * t)
}

/// 把四个点排成（照片坐标里的）顺时针，起点为 x+y 最小的那个。
public func orderClockwise(_ pts: [Pt]) -> [Pt] {
    let cx = pts.map(\.x).reduce(0, +) / 4, cy = pts.map(\.y).reduce(0, +) / 4
    let s = pts.sorted { atan2($0.y - cy, $0.x - cx) < atan2($1.y - cy, $1.x - cx) }
    let start = s.indices.min { s[$0].x + s[$0].y < s[$1].x + s[$1].y }!
    return (0..<4).map { s[(start + $0) % 4] }
}

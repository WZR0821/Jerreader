// Jerreader 2.10.0 拍照扫描参考实现 —— 像素缓冲与基础运算。
//
// 约定（两端移植必须一致）：
// - 所有图都是行优先的平面数组；彩色图拆成 r/g/b 三个 Float 平面，量纲 0–255。
// - 连续坐标：像素 (i, j) 占 [i, i+1) × [j, j+1)，中心在 (i+0.5, j+0.5)。
//   双线性取样 sample(x, y) 先减 0.5 再取整，边界钳到最近像素（clamp-to-edge）。
// - 只用 Float（32 位）做像素运算；几何（单应、拟合）用 Double。
// - 不依赖 UIKit/AppKit/CoreImage，只用 Foundation，方便原样放进 iOS 工程、照着写 Kotlin。

import Foundation

/// 单通道浮点图。
public struct Plane {
    public let width: Int
    public let height: Int
    public var data: [Float]

    public init(width: Int, height: Int, data: [Float]) {
        precondition(data.count == width * height)
        self.width = width; self.height = height; self.data = data
    }

    public init(width: Int, height: Int, fill: Float = 0) {
        self.width = width; self.height = height
        self.data = [Float](repeating: fill, count: width * height)
    }

    @inline(__always) public subscript(x: Int, y: Int) -> Float {
        get { data[y * width + x] }
        set { data[y * width + x] = newValue }
    }

    /// 钳到边界的取值。
    @inline(__always) public func at(_ x: Int, _ y: Int) -> Float {
        let xx = x < 0 ? 0 : (x >= width ? width - 1 : x)
        let yy = y < 0 ? 0 : (y >= height ? height - 1 : y)
        return data[yy * width + xx]
    }

    /// 双线性取样，(x, y) 是连续坐标（像素中心在 +0.5）。
    @inline(__always) public func sample(_ x: Float, _ y: Float) -> Float {
        let fx = x - 0.5, fy = y - 0.5
        let x0f = fx.rounded(.down), y0f = fy.rounded(.down)
        let ax = fx - x0f, ay = fy - y0f
        let x0 = Int(x0f), y0 = Int(y0f)
        let v00 = at(x0, y0), v10 = at(x0 + 1, y0)
        let v01 = at(x0, y0 + 1), v11 = at(x0 + 1, y0 + 1)
        let top = v00 + (v10 - v00) * ax
        let bot = v01 + (v11 - v01) * ax
        return top + (bot - top) * ay
    }
}

/// 彩色图：三个平面。
public struct RGBImage {
    public var r: Plane
    public var g: Plane
    public var b: Plane
    public var width: Int { r.width }
    public var height: Int { r.height }

    public init(r: Plane, g: Plane, b: Plane) { self.r = r; self.g = g; self.b = b }

    /// 从 8 位 RGBA（无预乘）建图。
    public init(rgba: [UInt8], width: Int, height: Int) {
        var rr = [Float](repeating: 0, count: width * height)
        var gg = rr, bb = rr
        for i in 0..<(width * height) {
            rr[i] = Float(rgba[4 * i]); gg[i] = Float(rgba[4 * i + 1]); bb[i] = Float(rgba[4 * i + 2])
        }
        r = Plane(width: width, height: height, data: rr)
        g = Plane(width: width, height: height, data: gg)
        b = Plane(width: width, height: height, data: bb)
    }

    /// 转回 8 位 RGBA（四舍五入、钳到 0–255，alpha=255）。
    public func toRGBA() -> [UInt8] {
        let n = width * height
        var out = [UInt8](repeating: 255, count: n * 4)
        for i in 0..<n {
            out[4 * i] = clampByte(r.data[i]); out[4 * i + 1] = clampByte(g.data[i]); out[4 * i + 2] = clampByte(b.data[i])
        }
        return out
    }

    /// 亮度（Rec.601 权重，和安卓 ColorMatrix 常用的一致）。
    public func luma() -> Plane {
        var out = [Float](repeating: 0, count: width * height)
        for i in 0..<out.count { out[i] = 0.299 * r.data[i] + 0.587 * g.data[i] + 0.114 * b.data[i] }
        return Plane(width: width, height: height, data: out)
    }

    public func map(_ f: (Plane) -> Plane) -> RGBImage { RGBImage(r: f(r), g: f(g), b: f(b)) }
}

@inline(__always) public func clampByte(_ v: Float) -> UInt8 {
    if !(v > 0) { return 0 }          // 也接住 NaN
    if v >= 255 { return 255 }
    return UInt8(v + 0.5)
}

// MARK: - 缩放

/// 精确面积平均缩小（每个输出像素 = 它覆盖的源区域的加权平均）。
/// 这就是“缩小前先按比例模糊”：盒子宽度等于缩放比，网点在缩小时被平均成灰，不会混叠成摩尔纹。
/// 只用于缩小；放大请用 `bilinearResize`。可分离：先横后竖。
public func areaResize(_ p: Plane, to dw: Int, _ dh: Int) -> Plane {
    precondition(dw >= 1 && dh >= 1)
    if dw == p.width && dh == p.height { return p }
    let horiz = areaWeights(src: p.width, dst: dw)
    let vert = areaWeights(src: p.height, dst: dh)
    // 横向
    var tmp = [Float](repeating: 0, count: dw * p.height)
    p.data.withUnsafeBufferPointer { src in
        for y in 0..<p.height {
            let row = y * p.width
            for x in 0..<dw {
                var acc: Float = 0
                for (i, w) in horiz[x] { acc += src[row + i] * w }
                tmp[y * dw + x] = acc
            }
        }
    }
    // 纵向
    var out = [Float](repeating: 0, count: dw * dh)
    for y in 0..<dh {
        for (i, w) in vert[y] {
            let srow = i * dw, drow = y * dw
            for x in 0..<dw { out[drow + x] += tmp[srow + x] * w }
        }
    }
    return Plane(width: dw, height: dh, data: out)
}

/// 输出第 j 格覆盖源区间 [j·s, (j+1)·s)，s = src/dst；权重 = 重叠长度 / s。
/// src < dst（放大）时退化为最近邻式的分段常数，不用于放大。
func areaWeights(src: Int, dst: Int) -> [[(Int, Float)]] {
    let s = Double(src) / Double(dst)
    var out: [[(Int, Float)]] = []
    out.reserveCapacity(dst)
    for j in 0..<dst {
        let a = Double(j) * s, b = Double(j + 1) * s
        var list: [(Int, Float)] = []
        var i = Int(a.rounded(.down))
        while Double(i) < b && i < src {
            let lo = max(a, Double(i)), hi = min(b, Double(i + 1))
            if hi > lo { list.append((i, Float((hi - lo) / s))) }
            i += 1
        }
        if list.isEmpty { list.append((min(src - 1, Int(a)), 1)) }
        out.append(list)
    }
    return out
}

/// 双线性缩放（放大或轻微缩小；大比例缩小请先 areaResize）。
public func bilinearResize(_ p: Plane, to dw: Int, _ dh: Int) -> Plane {
    var out = [Float](repeating: 0, count: dw * dh)
    let sx = Float(p.width) / Float(dw), sy = Float(p.height) / Float(dh)
    for y in 0..<dh {
        let fy = (Float(y) + 0.5) * sy
        for x in 0..<dw { out[y * dw + x] = p.sample((Float(x) + 0.5) * sx, fy) }
    }
    return Plane(width: dw, height: dh, data: out)
}

/// 按长边缩小后的尺寸（四舍五入，至少 1）。
public func fitLongSide(_ w: Int, _ h: Int, _ longSide: Int) -> (Int, Int) {
    let m = max(w, h)
    if m <= longSide { return (w, h) }
    let s = Double(longSide) / Double(m)
    return (max(1, Int((Double(w) * s).rounded())), max(1, Int((Double(h) * s).rounded())))
}

// MARK: - 滤波

/// 可分离高斯模糊，核半径 ceil(3σ)，边界钳到边。σ ≤ 0 时原样返回。
public func gaussianBlur(_ p: Plane, sigma: Float) -> Plane {
    if sigma <= 0 { return p }
    let r = Int((3 * sigma).rounded(.up))
    var k = [Float](repeating: 0, count: 2 * r + 1)
    var sum: Float = 0
    for i in -r...r { let v = expf(-Float(i * i) / (2 * sigma * sigma)); k[i + r] = v; sum += v }
    for i in 0..<k.count { k[i] /= sum }
    let w = p.width, h = p.height
    var tmp = [Float](repeating: 0, count: w * h)
    p.data.withUnsafeBufferPointer { src in
        for y in 0..<h {
            let row = y * w
            for x in 0..<w {
                var acc: Float = 0
                for i in -r...r {
                    var xx = x + i
                    if xx < 0 { xx = 0 } else if xx >= w { xx = w - 1 }
                    acc += src[row + xx] * k[i + r]
                }
                tmp[row + x] = acc
            }
        }
    }
    var out = [Float](repeating: 0, count: w * h)
    for y in 0..<h {
        for i in -r...r {
            var yy = y + i
            if yy < 0 { yy = 0 } else if yy >= h { yy = h - 1 }
            let kv = k[i + r], srow = yy * w, drow = y * w
            for x in 0..<w { out[drow + x] += tmp[srow + x] * kv }
        }
    }
    return Plane(width: w, height: h, data: out)
}

/// 盒式均值（窗口 (2r+1)²，边界按实际覆盖的像素数平均），用积分图，O(1)/像素。
public func boxMean(_ p: Plane, radius r: Int) -> Plane {
    let w = p.width, h = p.height
    var integ = [Double](repeating: 0, count: (w + 1) * (h + 1))
    for y in 0..<h {
        var rowSum: Double = 0
        for x in 0..<w {
            rowSum += Double(p.data[y * w + x])
            integ[(y + 1) * (w + 1) + x + 1] = integ[y * (w + 1) + x + 1] + rowSum
        }
    }
    var out = [Float](repeating: 0, count: w * h)
    for y in 0..<h {
        let y0 = max(0, y - r), y1 = min(h, y + r + 1)
        for x in 0..<w {
            let x0 = max(0, x - r), x1 = min(w, x + r + 1)
            let s = integ[y1 * (w + 1) + x1] - integ[y0 * (w + 1) + x1] - integ[y1 * (w + 1) + x0] + integ[y0 * (w + 1) + x0]
            out[y * w + x] = Float(s / Double((x1 - x0) * (y1 - y0)))
        }
    }
    return Plane(width: w, height: h, data: out)
}

/// Sobel 梯度（除以 8，单位是“每像素灰度差”），边界钳到边。
public func sobel(_ p: Plane) -> (gx: Plane, gy: Plane) {
    let w = p.width, h = p.height
    var gx = [Float](repeating: 0, count: w * h), gy = gx
    for y in 0..<h {
        for x in 0..<w {
            let a = p.at(x - 1, y - 1), b = p.at(x, y - 1), c = p.at(x + 1, y - 1)
            let d = p.at(x - 1, y), f = p.at(x + 1, y)
            let g = p.at(x - 1, y + 1), hh = p.at(x, y + 1), i = p.at(x + 1, y + 1)
            gx[y * w + x] = ((c + 2 * f + i) - (a + 2 * d + g)) / 8
            gy[y * w + x] = ((g + 2 * hh + i) - (a + 2 * b + c)) / 8
        }
    }
    return (Plane(width: w, height: h, data: gx), Plane(width: w, height: h, data: gy))
}

/// 百分位数（0–1），对数据做一份拷贝排序。
public func percentile(_ v: [Float], _ q: Float) -> Float {
    if v.isEmpty { return 0 }
    let s = v.sorted()
    let idx = min(s.count - 1, max(0, Int((Float(s.count - 1) * q).rounded())))
    return s[idx]
}

/// 直方图法的百分位（值域 0–255，256 格），比排序快，用于大图。
public func percentile255(_ v: [Float], _ q: Float, mask: [Bool]? = nil) -> Float {
    var hist = [Int](repeating: 0, count: 256)
    var n = 0
    for i in 0..<v.count {
        if let m = mask, !m[i] { continue }
        let b = Int(max(0, min(255, v[i])))
        hist[b] += 1; n += 1
    }
    if n == 0 { return 0 }
    let target = Int(Float(n - 1) * q)
    var acc = 0
    for b in 0..<256 { acc += hist[b]; if acc > target { return Float(b) } }
    return 255
}

// MARK: - 旋转（90° 的整数倍，无插值）

/// 顺时针转 quarter×90°。
public func rotate90(_ p: Plane, quarters: Int) -> Plane {
    let q = ((quarters % 4) + 4) % 4
    if q == 0 { return p }
    let w = p.width, h = p.height
    let nw = q == 2 ? w : h, nh = q == 2 ? h : w
    var out = [Float](repeating: 0, count: nw * nh)
    for y in 0..<h {
        for x in 0..<w {
            let v = p.data[y * w + x]
            let (nx, ny): (Int, Int)
            switch q {
            case 1: (nx, ny) = (h - 1 - y, x)          // 顺时针 90°
            case 2: (nx, ny) = (w - 1 - x, h - 1 - y)
            default: (nx, ny) = (y, w - 1 - x)         // 顺时针 270°
            }
            out[ny * nw + nx] = v
        }
    }
    return Plane(width: nw, height: nh, data: out)
}

public func rotate90(_ img: RGBImage, quarters: Int) -> RGBImage { img.map { rotate90($0, quarters: quarters) } }

/// 连续坐标下，顺时针转 quarter×90° 后点的新坐标（图宽 w、高 h 为旋转前尺寸）。
public func rotatePoint90(_ p: Pt, w: Double, h: Double, quarters: Int) -> Pt {
    switch ((quarters % 4) + 4) % 4 {
    case 1: return Pt(h - p.y, p.x)
    case 2: return Pt(w - p.x, h - p.y)
    case 3: return Pt(p.y, w - p.x)
    default: return p
    }
}

/// 截取矩形 [x0, x0+w) × [y0, y0+h)，越界部分钳到边。
public func crop(_ p: Plane, x0: Int, y0: Int, w: Int, h: Int) -> Plane {
    var out = [Float](repeating: 0, count: w * h)
    for y in 0..<h { for x in 0..<w { out[y * w + x] = p.at(x0 + x, y0 + y) } }
    return Plane(width: w, height: h, data: out)
}

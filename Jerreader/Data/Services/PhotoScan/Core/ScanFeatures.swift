// Jerreader 2.10.0 拍照扫描参考实现 —— 分析用特征图。
//
// 特征（都在分析图上，长边 480）：
// - L：亮度。
// - Y：黄蓝对立 (R+G)/2 − B。书页纸偏黄、布面和桌面多半偏冷，是分开纸面和背景最便宜的线索。
// - A：红绿对立 R − G。手指（皮肤）A、Y 都高，饱和度明显高于纸。
// - T：纹理强度 = |L − 高斯(L, σ=2)| 的 7×7 均值。条纹布、网点和画面高，纸面留白低。
// 每个特征先做 σ=1.2 的高斯平滑，再在边两侧取样比较。

import Foundation

public struct FeatureMaps {
    public let width: Int
    public let height: Int
    public let L: Plane
    public let Y: Plane
    public let A: Plane
    public let T: Plane
    public let gx: Plane          // 合成梯度（取 L 与 2Y 中更强的那个）
    public let gy: Plane
    public let mag: Plane
    /// 背景判定用的 7×7 局部统计：均值亮度、局部亮度标准差、均值黄蓝、均值红绿。
    /// 布纹是均匀的高反差细纹（标准差稳定地高），实心墨块平（标准差低），细网点在分析图上已被平均掉。
    public let bL: Plane, bS: Plane, bY: Plane, bA: Plane
    /// 每个特征在合成对比度里的权重（L1 距离）：亮度 1，颜色 2，纹理 1.5。
    public static let wL: Float = 1, wY: Float = 2, wA: Float = 2, wT: Float = 1.5

    public init(_ img: RGBImage) {
        width = img.width; height = img.height
        let n = width * height
        let L0 = img.luma()
        var y0 = Plane(width: width, height: height), a0 = y0
        for i in 0..<n {
            let r = img.r.data[i], g = img.g.data[i], b = img.b.data[i]
            y0.data[i] = (r + g) / 2 - b
            a0.data[i] = r - g
        }
        let hp = gaussianBlur(L0, sigma: 2)
        var dev = Plane(width: width, height: height)
        for i in 0..<n { dev.data[i] = abs(L0.data[i] - hp.data[i]) }
        T = boxMean(dev, radius: 3)
        L = gaussianBlur(L0, sigma: 1.2)
        Y = gaussianBlur(y0, sigma: 1.2)
        A = gaussianBlur(a0, sigma: 1.2)
        let (lx, ly) = sobel(L)
        var y2 = Y
        for i in 0..<n { y2.data[i] *= 2 }
        let (cx, cy) = sobel(y2)
        var gxx = Plane(width: width, height: height), gyy = gxx, m = gxx
        for i in 0..<n {
            let ml = lx.data[i] * lx.data[i] + ly.data[i] * ly.data[i]
            let mc = cx.data[i] * cx.data[i] + cy.data[i] * cy.data[i]
            if ml >= mc { gxx.data[i] = lx.data[i]; gyy.data[i] = ly.data[i]; m.data[i] = ml.squareRoot() }
            else { gxx.data[i] = cx.data[i]; gyy.data[i] = cy.data[i]; m.data[i] = mc.squareRoot() }
        }
        gx = gxx; gy = gyy; mag = m
        bL = boxMean(L0, radius: 3)
        var sq = L0
        for i in 0..<n { sq.data[i] = L0.data[i] * L0.data[i] }
        let m2 = boxMean(sq, radius: 3)
        var sd = Plane(width: width, height: height)
        for i in 0..<n { sd.data[i] = max(0, m2.data[i] - bL.data[i] * bL.data[i]).squareRoot() }
        bS = sd
        bY = boxMean(y0, radius: 3)
        bA = boxMean(a0, radius: 3)
    }

    @inline(__always) public func bgFeature(_ x: Int, _ y: Int) -> (Float, Float, Float, Float) {
        (bL[x, y], bS[x, y], bY[x, y], bA[x, y])
    }

    /// 背景特征距离：亮度 1、标准差 1.2、颜色各 2。
    @inline(__always) public static func bgDistance(_ a: (Float, Float, Float, Float), _ b: (Float, Float, Float, Float)) -> Float {
        abs(a.0 - b.0) + 1.2 * abs(a.1 - b.1) + 2 * abs(a.2 - b.2) + 2 * abs(a.3 - b.3)
    }

    /// 点 p 的特征向量（双线性）。
    @inline(__always) public func feature(_ x: Float, _ y: Float) -> (Float, Float, Float, Float) {
        (L.sample(x, y), Y.sample(x, y), A.sample(x, y), T.sample(x, y))
    }

    @inline(__always) public static func distance(_ a: (Float, Float, Float, Float), _ b: (Float, Float, Float, Float)) -> Float {
        wL * abs(a.0 - b.0) + wY * abs(a.1 - b.1) + wA * abs(a.2 - b.2) + wT * abs(a.3 - b.3)
    }

    /// 皮肤（手指）判定：偏红且饱和、亮度中等。阈值按这批照片和常见肤色定，宁缺毋滥。
    /// 背景本身是肤色系（木桌、橙色桌布）时关掉皮肤判定，否则整圈背景都被当成手指（第 2 轮合成样本木纹背景全错）。
    public var skinEnabled = true
    @inline(__always) public func isSkin(_ x: Int, _ y: Int) -> Bool {
        if !skinEnabled { return false }
        let a = A.at(x, y), yy = Y.at(x, y), l = L.at(x, y)
        return a > 28 && yy > 30 && l > 60 && l < 235
    }
}

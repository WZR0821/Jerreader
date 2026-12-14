// Jerreader 2.10.0 拍照扫描参考实现 —— 光照均衡、去黄、色调曲线、锐化、裁边、判灰度。
//
// 光照：只从“纸”估纸白。把页面分成约 48 格（长边），每格取亮度第 90 百分位当这格的纸白候选；
// 和全页纸白（所有格候选的第 75 百分位）比，低于 55% 的格多半是大块黑色或网点（不是阴影），不参与，
// 用周围有效格扩散填上；再对格子做 3×3 中值、σ=1.2 格的高斯平滑，双线性放大成纸白曲面 W。
// 每个像素 RGB 同乘 g = 目标纸白 / W（三通道同一个增益，颜色不变）。阴影、一边亮一边暗就去掉了，
// 暗的画面因为不参与估计，不会被提亮。全程不做二值化。
// 书沟一维增益（第 5 轮起）：48 格的纸白曲面跟不上书沟边几十像素内的陡暗带。每列（行）纸面像素 L/W 的第 90 百分位
// 比中间列暗多少，平滑（σ = 0.8% 边长）后在离边 18% 以内补回来（只补暗，最多 1.6 倍）。见 ScanTrim.swift shadowGain1D。
// 去黄（可选，默认开）：纸面像素的 RGB 中位数当纸色，三通道各乘一个增益让纸变中性白。
// 色调：黑点取亮度第 0.5 百分位（不超过 60），纸白在 W 归一后是 245；用 smoothstep 混合的温和曲线把
// [黑点, 245] 拉到 [0, 255]，中间调基本线性，两端略压。
// 锐化：亮度上 σ=1.0 的反锐化掩模，强度 0.5，只加在亮度上（三通道同加），不放大彩色噪点。
// 裁边：四边各内收 0.6%，去掉矫正后残留的一丝背景。
// 判灰度：去黄后，色差（最大−最小通道）> 28 且饱和度 > 0.15 的像素不到 1%，或不到 15% 且强饱和像素不到 0.2%，就存灰度。

import Foundation

public struct EnhanceParams {
    public var grid = 48
    public var inkFraction: Float = 0.55
    public var targetWhite: Float = 245
    public var neutralizePaper = true
    public var sharpenAmount: Float = 0.5
    public var sharpenSigma: Float = 1.0
    public var trimFraction = 0.006
    /// 书沟一维增益（第 5 轮）：纸白曲面跟不上的边缘暗带，按列（行）再补一次。
    public var shadowGain1D = true
    public init() {}
}

public struct EnhanceInfo {
    public var paperLevel: Float = 0        // 处理前纸白（候选纸面像素亮度的 75 分位）
    public var shadingRange: Float = 0      // 纸白曲面最暗/最亮
    public var blackPoint: Float = 0
    public var isGray = false
    public var colorFraction: Float = 0
}

/// 纸白曲面（和图同尺寸的亮度平面）。
public func estimatePaperWhite(_ L: Plane, params: EnhanceParams = EnhanceParams()) -> (Plane, Float) {
    let w = L.width, h = L.height
    let cell = max(4, max(w, h) / params.grid)
    let gw = (w + cell - 1) / cell, gh = (h + cell - 1) / cell
    var cand = [Float](repeating: 0, count: gw * gh)
    for gy in 0..<gh {
        for gx in 0..<gw {
            var hist = [Int](repeating: 0, count: 256)
            var n = 0
            for y in (gy * cell)..<min(h, (gy + 1) * cell) {
                for x in (gx * cell)..<min(w, (gx + 1) * cell) {
                    hist[Int(max(0, min(255, L.data[y * w + x])))] += 1; n += 1
                }
            }
            let target = Int(Float(n) * 0.9)
            var acc = 0, v = 255
            for b in 0..<256 { acc += hist[b]; if acc > target { v = b; break } }
            cand[gy * gw + gx] = Float(v)
        }
    }
    let global = percentile(cand, 0.75)
    var valid = cand.map { $0 >= params.inkFraction * global }
    var grid = cand
    // 扩散填补无效格：反复取有效邻格平均，最多 gw+gh 轮
    for _ in 0..<(gw + gh) {
        var changed = false
        var next = grid, nextValid = valid
        for gy in 0..<gh {
            for gx in 0..<gw where !valid[gy * gw + gx] {
                var s: Float = 0, c: Float = 0
                for (dx, dy) in [(-1, 0), (1, 0), (0, -1), (0, 1), (-1, -1), (1, 1), (-1, 1), (1, -1)] {
                    let x = gx + dx, y = gy + dy
                    if x < 0 || y < 0 || x >= gw || y >= gh || !valid[y * gw + x] { continue }
                    s += grid[y * gw + x]; c += 1
                }
                if c > 0 { next[gy * gw + gx] = s / c; nextValid[gy * gw + gx] = true; changed = true }
            }
        }
        grid = next; valid = nextValid
        if !changed { break }
    }
    for i in 0..<grid.count where !valid[i] { grid[i] = global }
    // 3×3 中值
    var med = grid
    for gy in 0..<gh {
        for gx in 0..<gw {
            var v: [Float] = []
            for dy in -1...1 { for dx in -1...1 {
                let x = min(gw - 1, max(0, gx + dx)), y = min(gh - 1, max(0, gy + dy))
                v.append(grid[y * gw + x])
            } }
            v.sort(); med[gy * gw + gx] = v[v.count / 2]
        }
    }
    let smooth = gaussianBlur(Plane(width: gw, height: gh, data: med), sigma: 1.2)
    // 双线性放大（格子中心对齐）
    var out = Plane(width: w, height: h)
    for y in 0..<h {
        let fy = (Float(y) + 0.5) / Float(cell)
        for x in 0..<w {
            out.data[y * w + x] = max(1, smooth.sample((Float(x) + 0.5) / Float(cell), fy))
        }
    }
    return (out, global)
}

/// 完整增强：返回处理后的图（RGB 或灰度三通道相同）和信息。
public func enhancePage(_ img: RGBImage, params: EnhanceParams = EnhanceParams()) -> (RGBImage, EnhanceInfo) {
    var info = EnhanceInfo()
    let w = img.width, h = img.height, n = w * h
    let L = img.luma()
    let (W, global) = estimatePaperWhite(L, params: params)
    info.paperLevel = global
    let wmin = percentile(W.data.enumerated().filter { $0.offset % 7 == 0 }.map(\.element), 0.02)
    let wmax = percentile(W.data.enumerated().filter { $0.offset % 7 == 0 }.map(\.element), 0.98)
    info.shadingRange = wmin / max(1, wmax)
    var r = img.r.data, g = img.g.data, b = img.b.data
    var colG = [Float](repeating: 1, count: w), rowG = [Float](repeating: 1, count: h)
    if params.shadowGain1D {
        colG = shadowGain1D(L: L, W: W, axis: 0)
        rowG = shadowGain1D(L: L, W: W, axis: 1)
    }
    for i in 0..<n {
        let k = params.targetWhite / W.data[i] * colG[i % w] * rowG[i / w]
        r[i] *= k; g[i] *= k; b[i] *= k
    }
    // 去黄：纸面像素（归一后亮度 ≥ 225）的 RGB 中位数
    if params.neutralizePaper {
        var pr: [Float] = [], pg: [Float] = [], pb: [Float] = []
        var i = 0
        while i < n {
            let l = 0.299 * r[i] + 0.587 * g[i] + 0.114 * b[i]
            if l >= 225 && l <= 270 { pr.append(r[i]); pg.append(g[i]); pb.append(b[i]) }
            i += 3
        }
        if pr.count > 200 {
            let mr = percentile(pr, 0.5), mg = percentile(pg, 0.5), mb = percentile(pb, 0.5)
            let ml = 0.299 * mr + 0.587 * mg + 0.114 * mb
            let kr = ml / max(1, mr), kg = ml / max(1, mg), kb = ml / max(1, mb)
            for j in 0..<n { r[j] *= kr; g[j] *= kg; b[j] *= kb }
        }
    }
    // 判灰度
    var colorful = 0, strong = 0
    var j = 0
    while j < n {
        let mx = max(r[j], g[j], b[j]), mn = min(r[j], g[j], b[j])
        if mx - mn > 28 && (mx - mn) / max(1, mx) > 0.15 { colorful += 1 }
        if mx - mn > 60 && (mx - mn) / max(1, mx) > 0.35 { strong += 1 }
        j += 2
    }
    info.colorFraction = Float(colorful) / Float(max(1, n / 2))
    // 第 6 轮：黑白漫画照片因为纸黄、暖光、残留手指，“有色”像素常有 1–9%（第 5 轮 31 张全部 > 1%，全存了彩色，偏黄偏灰）。
    // 改成：有色 < 1%，或有色 < 15% 且强饱和（色差 > 60、饱和度 > 0.35）< 0.2%，就当黑白页存灰度。
    let strongFraction = Float(strong) / Float(max(1, n / 2))
    info.isGray = info.colorFraction < 0.01 || (info.colorFraction < 0.15 && strongFraction < 0.002)
    // 色调曲线
    var lum = [Float](repeating: 0, count: n)
    for i in 0..<n { lum[i] = 0.299 * r[i] + 0.587 * g[i] + 0.114 * b[i] }
    let bp = min(60, percentile255(lum.enumerated().filter { $0.offset % 5 == 0 }.map(\.element), 0.005))
    info.blackPoint = bp
    let wp = params.targetWhite
    func curve(_ v: Float) -> Float {
        let t = max(0, min(1.08, (v - bp) / (wp - bp)))
        if t >= 1 { return 255 }
        // 线性和 smoothstep 各半：中间调基本线性，两端略压
        let s = t * t * (3 - 2 * t)
        return 255 * (0.5 * t + 0.5 * s)
    }
    var lut = [Float](repeating: 0, count: 300)
    for k in 0..<300 { lut[k] = curve(Float(k)) }
    func applyLUT(_ v: Float) -> Float {
        let x = max(0, min(298.999, v))
        let i0 = Int(x), a = x - Float(i0)
        return lut[i0] * (1 - a) + lut[i0 + 1] * a
    }
    if info.isGray {
        for i in 0..<n { let v = applyLUT(lum[i]); r[i] = v; g[i] = v; b[i] = v }
    } else {
        // 按亮度算增益，三通道同乘，保色
        for i in 0..<n {
            let l = max(1, lum[i])
            let k = applyLUT(l) / l
            r[i] *= k; g[i] *= k; b[i] *= k
        }
    }
    // 锐化（亮度上的反锐化掩模）
    if params.sharpenAmount > 0 {
        var l2 = Plane(width: w, height: h)
        for i in 0..<n { l2.data[i] = 0.299 * r[i] + 0.587 * g[i] + 0.114 * b[i] }
        let bl = gaussianBlur(l2, sigma: params.sharpenSigma)
        for i in 0..<n {
            let d = params.sharpenAmount * (l2.data[i] - bl.data[i])
            r[i] = max(0, min(255, r[i] + d)); g[i] = max(0, min(255, g[i] + d)); b[i] = max(0, min(255, b[i] + d))
        }
    } else {
        for i in 0..<n { r[i] = max(0, min(255, r[i])); g[i] = max(0, min(255, g[i])); b[i] = max(0, min(255, b[i])) }
    }
    var out = RGBImage(r: Plane(width: w, height: h, data: r), g: Plane(width: w, height: h, data: g), b: Plane(width: w, height: h, data: b))
    // 裁边
    let tx = Int((Double(w) * params.trimFraction).rounded()), ty = Int((Double(h) * params.trimFraction).rounded())
    if tx > 0 || ty > 0 {
        out = out.map { crop($0, x0: tx, y0: ty, w: w - 2 * tx, h: h - 2 * ty) }
    }
    return (out, info)
}

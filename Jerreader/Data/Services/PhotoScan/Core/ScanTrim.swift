// Jerreader 2.10.0 拍照扫描参考实现 —— 展平后的二次裁边、手指、书沟一维增益（第 5 轮起）。
//
// 展平后页面基本摆正，问题变成一维的，按行列剖面做：
// - “不是本页”掩膜：本地找边的主块掩膜（背景、切掉的邻页、手指都不在主块里）经页面映射投到展平后的页面上。
// - 最外画格线：墨（亮度 < 纸白 × 0.5，且不在“不是本页”里）中属于长竖线（长横线）的点，从边往里第一个的距离。
//   漫画最外一圈画格线之外是白边，裁边不许越过画格线（留至少 1% 白边），越过就回退。
// 坐标：分析图把页面面积平均缩到长边 600；四边编号 0 上 1 右 2 下 3 左（转正后页面）。

import Foundation

/// 把原图上的掩膜（分析图尺寸，1 = 是）经映射投到 outW×outH 的页面网格上（取像素中心对应点，最近邻）。
public func projectMask(map: PageMap, outW: Int, outH: Int, mask: [UInt8], maskW: Int, maskH: Int,
                        srcW: Int, srcH: Int, outside: Bool = false) -> [Bool] {
    var out = [Bool](repeating: false, count: outW * outH)
    let sx = Double(maskW) / Double(srcW), sy = Double(maskH) / Double(srcH)
    for y in 0..<outH {
        for x in 0..<outW {
            let p = map.point((Double(x) + 0.5) / Double(outW), (Double(y) + 0.5) / Double(outH))
            let mx = Int((p.x * sx).rounded(.down)), my = Int((p.y * sy).rounded(.down))
            if mx < 0 || my < 0 || mx >= maskW || my >= maskH { out[y * outW + x] = outside; continue }
            out[y * outW + x] = mask[my * maskW + mx] != 0
        }
    }
    return out
}

/// 某条边方向上的一条线（行或列）：side 0/2 是列 a 上从上/下往里第 d 个像素，1/3 是行 a 上从右/左往里。
@inline(__always) func sideIndex(_ side: Int, a: Int, d: Int, w: Int, h: Int) -> Int {
    switch side {
    case 0: return d * w + a
    case 1: return a * w + (w - 1 - d)
    case 2: return (h - 1 - d) * w + a
    default: return a * w + d
    }
}

/// 每条线上最外画格线离边的距离（像素，分析图），找不到为 nil。只在 [from, depthMax) 里找。
/// 长线：沿边方向的连续墨长 ≥ max(8, 边长 3%)。
public func outerFrameProfile(ink: [Bool], w: Int, h: Int, side: Int, from: Int = 0, depthMax: Int) -> [Int?] {
    let vertical = side % 2 == 1          // 左右边找竖线
    let along = vertical ? h : w
    let minRun = max(8, Int(0.03 * Double(along)))
    // 沿边方向的连续墨长
    var run = [Int](repeating: 0, count: w * h)
    if vertical {
        for x in 0..<w {
            var y = 0
            while y < h {
                if !ink[y * w + x] { y += 1; continue }
                var e = y
                while e < h && ink[e * w + x] { e += 1 }
                for k in y..<e { run[k * w + x] = e - y }
                y = e
            }
        }
    } else {
        for y in 0..<h {
            var x = 0
            while x < w {
                if !ink[y * w + x] { x += 1; continue }
                var e = x
                while e < w && ink[y * w + e] { e += 1 }
                for k in x..<e { run[y * w + k] = e - x }
                x = e
            }
        }
    }
    var out = [Int?](repeating: nil, count: along)
    for a in 0..<along {
        for d in max(0, from)..<min(depthMax, vertical ? w : h) {
            let i = sideIndex(side, a: a, d: d, w: w, h: h)
            if ink[i] && run[i] >= minRun { out[a] = d; break }
        }
    }
    return out
}

/// 书沟一维增益：每列（axis 0）或每行（axis 1）纸面亮度比纸白曲面暗多少，平滑后补回来。只补暗、不压亮，
/// 只在离边 maxBand 以内起作用（前 60% 全量，后 40% 线性减到 0），最多 maxGain 倍。
/// 纸面估计：这一列里 L/W ≥ 0.55 的像素（排除墨和大块黑）取第 90 百分位（网点之间的纸也算纸）；
/// 这类像素不到 25% 的列不估，用两边插值。参考值 = 中间 50% 列的中位数。
public func shadowGain1D(L: Plane, W: Plane, axis: Int, maxBand: Double = 0.18, maxGain: Float = 1.6, sigmaFraction: Double = 0.008) -> [Float] {
    let w = L.width, h = L.height
    let n = axis == 0 ? w : h, m = axis == 0 ? h : w
    var level = [Float?](repeating: nil, count: n)
    var buf: [Float] = []
    buf.reserveCapacity(m)
    let step = max(1, m / 400)
    for a in 0..<n {
        buf.removeAll(keepingCapacity: true)
        var total = 0
        var b = 0
        while b < m {
            let i = axis == 0 ? b * w + a : a * w + b
            let r = L.data[i] / max(1, W.data[i])
            total += 1
            if r >= 0.55 { buf.append(r) }
            b += step
        }
        if buf.count >= total / 4 { level[a] = percentile(buf, 0.9) }
    }
    // 插值补空
    var filled = [Float](repeating: 1, count: n)
    let known = (0..<n).filter { level[$0] != nil }
    if known.isEmpty { return filled }
    for a in 0..<n {
        if let v = level[a] { filled[a] = v; continue }
        let lo = known.last { $0 < a }, hi = known.first { $0 > a }
        switch (lo, hi) {
        case let (l?, r?): let t = Float(a - l) / Float(r - l); filled[a] = level[l]! * (1 - t) + level[r]! * t
        case let (l?, nil): filled[a] = level[l]!
        case let (nil, r?): filled[a] = level[r]!
        default: break
        }
    }
    let sm = gaussianBlur(Plane(width: n, height: 1, data: filled), sigma: Float(max(1, sigmaFraction * Double(n)))).data
    let mid = Array(sm[(n / 4)..<max(n / 4 + 1, 3 * n / 4)])
    let ref = percentile(mid, 0.5)
    var gain = [Float](repeating: 1, count: n)
    let band = maxBand * Double(n)
    for a in 0..<n {
        let edge = Double(min(a, n - 1 - a))
        if edge >= band { continue }
        let wgt = edge < 0.6 * band ? Float(1) : Float((band - edge) / (0.4 * band))
        let g = min(maxGain, max(1, ref / max(0.05, sm[a])))
        gain[a] = 1 + (g - 1) * wgt
    }
    return gain
}

public struct TrimParams {
    public var analysisLong = 600
    /// 普通边最多裁页面的 15%，书沟边 24%（邻页窄条最宽见过 17%）。
    public var band = 0.15
    public var gutterBand = 0.24
    /// 一条线上“不是本页”的像素占比 ≥ 这个就算背景线，从边往里连续的背景线都裁掉。
    public var notPageFrac = 0.4
    /// 邻页谷：谷外（靠边一侧）纸面亮度比谷底高 ≥ valleyRise × 纸白，谷底比纸白暗 ≥ valleyDepth × 纸白。
    public var valleyRise: Float = 0.06
    public var valleyDepth: Float = 0.05
    /// 画格线外至少留页宽（高）1% 的白边；这边找不到画格线（出血）时邻页谷最多裁 6%。
    public var keepMargin = 0.01
    public var noFrameLimit = 0.06
    /// 白边先验：白边上一条线里纸像素的最低占比。
    public var marginPaperFrac = 0.6
    public init() {}
}

public struct TrimResult {
    public var insets = [0.0, 0.0, 0.0, 0.0]        // 上右下左，占页面高（上下）或宽（左右）的比例
    public var reasons = ["", "", "", ""]           // 背景 / 邻页谷 / 空
    public var guarded = [false, false, false, false] // 想裁的越过了画格线，退回
    public var frameDepth: [Double?] = [nil, nil, nil, nil]
}

/// 展平后二次裁边。page 是转正、未增强的页面；notPage 是分析图尺寸（长边 analysisLong）的“不是本页”掩膜，可为 nil；
/// gutterSide 是转正后书沟在哪条边（0–3），-1 不知道。
public func trimFlattened(_ page: RGBImage, notPage: [Bool]?, gutterSide: Int, params: TrimParams = TrimParams()) -> TrimResult {
    let (w, h) = fitLongSide(page.width, page.height, params.analysisLong)
    let L = areaResize(page.luma(), to: w, h)
    var central: [Float] = []
    for y in stride(from: h / 4, to: 3 * h / 4, by: 2) { for x in stride(from: w / 4, to: 3 * w / 4, by: 2) { central.append(L.data[y * w + x]) } }
    let P = percentile(central, 0.9)
    let np = (notPage?.count == w * h) ? notPage! : [Bool](repeating: false, count: w * h)
    var ink = [Bool](repeating: false, count: w * h)
    for i in 0..<(w * h) { ink[i] = L.data[i] < 0.5 * P && !np[i] }
    var res = TrimResult()
    for side in 0..<4 {
        let vertical = side % 2 == 1
        let along = vertical ? h : w, depthN = vertical ? w : h
        // 书沟不知道（直线法、没切书缝）时左右两边都按书沟边找邻页谷
        let isGutter = side == gutterSide || (gutterSide < 0 && side % 2 == 1)
        let bandPx = max(2, Int((isGutter ? params.gutterBand : params.band) * Double(depthN)))
        let a0 = Int(0.05 * Double(along)), a1 = max(a0 + 1, Int(0.95 * Double(along)))
        // 1. 背景
        func frac(_ d: Int) -> Double {
            var c = 0
            for a in a0..<a1 where np[sideIndex(side, a: a, d: d, w: w, h: h)] { c += 1 }
            return Double(c) / Double(a1 - a0)
        }
        var bgInset = 0
        while bgInset < bandPx && (frac(bgInset) >= params.notPageFrac || (bgInset + 1 < bandPx && frac(bgInset + 1) >= params.notPageFrac)) { bgInset += 1 }
        // 2. 邻页谷（只看书沟边）：每条线中间 80% 的亮度第 85 百分位，平滑后找谷
        var valley: Int?
        if isGutter && bgInset + 3 < bandPx {
            var q = [Float](repeating: 0, count: bandPx)
            for d in 0..<bandPx {
                var v: [Float] = []
                for a in stride(from: Int(0.1 * Double(along)), to: Int(0.9 * Double(along)), by: 2) { v.append(L.data[sideIndex(side, a: a, d: d, w: w, h: h)]) }
                q[d] = percentile(v, 0.85)
            }
            let r = max(2, Int(0.01 * Double(depthN)))
            var qs = q
            for d in 0..<bandPx {
                var s: Float = 0, c: Float = 0
                for k in max(0, d - r)...min(bandPx - 1, d + r) { s += q[k]; c += 1 }
                qs[d] = s / c
            }
            // 搜索区间 [bgInset+2, bandPx−r) 为空时不找（移植核对指出：原写法在窄页上会越界）
            if bgInset + 2 < bandPx - r {
                var dmin = bgInset + 2
                for d in (bgInset + 2)..<(bandPx - r) where qs[d] < qs[dmin] { dmin = d }
                let outside = qs[bgInset...dmin].max() ?? 0
                if dmin < bandPx - r - 1 && outside - qs[dmin] >= params.valleyRise * P && P - qs[dmin] >= params.valleyDepth * P {
                    valley = dmin
                }
            }
        }
        // 3. 画格线护栏：从背景线以内找最外画格线
        let prof = outerFrameProfile(ink: ink, w: w, h: h, side: side, from: bgInset, depthMax: Int(0.35 * Double(depthN)))
        let found = prof[a0..<a1].compactMap { $0 }
        var frameD: Int?
        if Double(found.count) >= 0.4 * Double(a1 - a0) {
            frameD = Int(percentile(found.map { Float($0) }, 0.25))
            res.frameDepth[side] = Double(frameD!) / Double(depthN)
        }
        let keep = Int((params.keepMargin * Double(depthN)).rounded(.up))
        var inset = bgInset
        if let f = frameD, inset > f - keep { inset = max(0, f - keep); res.guarded[side] = true }
        // 找不到画格线（出血画或没认出来）时，背景线最多裁 noFrameLimit（第 5 轮 06 没有护栏裁掉了 21%）
        let noFrameMax = Int(params.noFrameLimit * Double(depthN))
        if frameD == nil && inset > noFrameMax { inset = noFrameMax; res.guarded[side] = true }
        if inset > 0 { res.reasons[side] = "背景" }
        // 4. 白边先验（第 5 轮）：这边找得到画格线时，从画格线外 keep 处往外走，白边上一条线 ≥ 60% 是纸（亮、不是墨）；
        //    走到第一条不是白边的线（页厚竖条、书沟暗缝、背景、邻页）就是页边，从那里切。破格的画、页码只占一小段，不影响。
        //    护栏（第 5 轮第一版没有，16、04 裁掉 25–29%）：画格线要在 12% 以内；画格线外紧挨着的那条线必须是白边；
        //    白边至少 1% 宽；否则不按这条裁。
        if let f = frameD, f - keep > inset, Double(f) <= 0.12 * Double(depthN) {
            let thr: Float = (isGutter ? 0.6 : 0.75) * P
            func isPaper(_ d: Int) -> Bool {
                var paper = 0
                for a in a0..<a1 {
                    let i = sideIndex(side, a: a, d: d, w: w, h: h)
                    if L.data[i] >= thr && !np[i] { paper += 1 }
                }
                return Double(paper) >= params.marginPaperFrac * Double(a1 - a0)
            }
            let start = f - keep
            if isPaper(start - 1) {
                var d = start
                while d > inset && isPaper(d - 1) { d -= 1 }
                if d > inset && Double(start - d) >= 0.01 * Double(depthN) { inset = d; res.reasons[side] = "白边外" }
            }
        }
        if let v = valley, v > inset {
            // 谷要在本页画格线之外：谷以内（往页中）找最外画格线，谷和它之间要有 ≥ 1.5% 的白边
            let inner = outerFrameProfile(ink: ink, w: w, h: h, side: side, from: v, depthMax: Int(0.4 * Double(depthN)))
            let fi = inner[a0..<a1].compactMap { $0 }
            let innerD = Double(fi.count) >= 0.4 * Double(a1 - a0) ? Int(percentile(fi.map { Float($0) }, 0.25)) : nil
            let ok: Bool
            if let d = innerD { ok = Double(d - v) >= 0.015 * Double(depthN) } else { ok = Double(v) <= params.noFrameLimit * Double(depthN) }
            if ok { inset = v; res.reasons[side] = "邻页谷" } else { res.guarded[side] = true }
        }
        res.insets[side] = Double(inset) / Double(depthN)
    }
    return res
}

public struct FingerResult {
    public var filled = 0               // 填掉的块数
    public var coversContent = false    // 有贴边肤色块压进画格线以内
    public var residualFraction = 0.0   // 没填掉的贴边肤色块面积 / 裁后页面面积
    public var inpainted = 0            // 扩散补平的块数
    public var skippedInk = 0           // 块里有墨、没填的块数
    public var contentArea = 0.0        // 压到画面的贴边肤色块总面积（补平的、保留的都算）/ 页面
    public var contentMask: [Bool] = [] // 压到画面的肤色块（掩膜尺寸；评测导出用）
}

/// 手指：裁边前页面的肤色投影（skinW×skinH，长边 analysisLong）里，贴着裁后页面边（1% 以内）、面积 ≥ 页面 0.05% 的连通块。
/// 整块都在最外画格线以外（白边上）的，用纸色填掉（纸色 = 页面亮度第 85 百分位以上像素的 RGB 中位数，块膨胀 1 格）；
/// 压进画格线以内的不填，返回 coversContent，由调用方出提示。不为去手指裁内容。
/// cropFraction：裁后页面在裁前页面里的 (x, y, 宽, 高) 比例；frameDepth：裁前页面四边画格线离边的比例，nil 按 4%。
public func fillFingers(_ page: inout RGBImage, skinFull: [Bool], skinW: Int, skinH: Int,
                        cropFraction c: (Double, Double, Double, Double), frameDepth: [Double?],
                        inpaintMax: Double = 0, noFrameDepth: Double = 0.04, maxInkFrac: Double? = nil, fillLog: inout [Bool]) -> FingerResult {
    // 墨图（掩膜尺寸）：比 ±5 格内最亮处暗 40%、且那处够亮
    var inkMap: [Bool]? = nil
    if maxInkFrac != nil {
        let L = areaResize(page.luma(), to: skinW, skinH).data
        var m1 = L, m2 = L
        for y in 0..<skinH { for x in 0..<skinW { var m: Float = 0; for k in max(0, x - 5)...min(skinW - 1, x + 5) { m = max(m, L[y * skinW + k]) }; m1[y * skinW + x] = m } }
        for y in 0..<skinH { for x in 0..<skinW { var m: Float = 0; for k in max(0, y - 5)...min(skinH - 1, y + 5) { m = max(m, m1[k * skinW + x]) }; m2[y * skinW + x] = m } }
        let P = percentile(stride(from: 0, to: L.count, by: 3).map { L[$0] }, 0.9)
        inkMap = (0..<L.count).map { L[$0] < 0.6 * m2[$0] && m2[$0] > 0.5 * P }
    }
    var res = FingerResult()
    let m = skinFull.map { $0 ? UInt8(1) : UInt8(0) }
    let (lab, sizes) = labelComponents(m, skinW, skinH)
    if sizes.isEmpty { return res }
    let fd = frameDepth.map { $0 ?? noFrameDepth }
    let cx0 = c.0, cx1 = c.0 + c.2, cy0 = c.1, cy1 = c.1 + c.3
    let tol = 0.01
    var touches = [Bool](repeating: false, count: sizes.count)
    var contentPx = [Int](repeating: 0, count: sizes.count)
    for y in 0..<skinH {
        for x in 0..<skinW {
            let l = Int(lab[y * skinW + x])
            if l < 0 { continue }
            let fx = (Double(x) + 0.5) / Double(skinW), fy = (Double(y) + 0.5) / Double(skinH)
            if fx < cx0 || fx > cx1 || fy < cy0 || fy > cy1 { continue }
            if fx - cx0 < tol || cx1 - fx < tol || fy - cy0 < tol || cy1 - fy < tol { touches[l] = true }
            if fx > fd[3] && fx < 1 - fd[1] && fy > fd[0] && fy < 1 - fd[2] { contentPx[l] += 1 }
        }
    }
    let minArea = Int(0.0005 * Double(skinW * skinH))
    var fill = [UInt8](repeating: 0, count: skinW * skinH)
    var any = false
    var inpaintComps: [Int] = []
    for l in 0..<sizes.count where touches[l] && sizes[l] >= minArea {
        // 压进画格线以内的部分 ≥ 页面 0.1% 才算压到画面（第 5 轮 05、15、30 的提示是投影边缘几个像素造成的误报）
        let content = Double(contentPx[l]) >= 0.001 * Double(skinW * skinH) * c.2 * c.3
        let areaFrac = Double(sizes[l]) / (Double(skinW * skinH) * c.2 * c.3)
        if content {
            res.contentArea += areaFrac
            if res.contentMask.isEmpty { res.contentMask = [Bool](repeating: false, count: skinW * skinH) }
            for i in 0..<(skinW * skinH) where Int(lab[i]) == l { res.contentMask[i] = true }
        }
        // 指尖还是整根手指：块里离最近页边最深的点（页面比例）
        var depthMax = 0.0
        if content {
            for y in 0..<skinH { for x in 0..<skinW where Int(lab[y * skinW + x]) == l {
                let fx = (Double(x) + 0.5) / Double(skinW), fy = (Double(y) + 0.5) / Double(skinH)
                depthMax = max(depthMax, min(fx, 1 - fx, fy, 1 - fy))
            } }
            if ProcessInfo.processInfo.environment["DEBUG_FINGER"] != nil { print(String(format: "finger 面积 %.2f%% 深 %.1f%%", 100 * areaFrac, 100 * depthMax)) }
        }
        if content {
            // 第 7 轮：压到画面、面积 ≤ inpaintMax（页面 1%）的边上指尖，扩散补平；更大的保留、出提示
            if areaFrac <= inpaintMax { inpaintComps.append(l); res.inpainted += 1; continue }
            res.coversContent = true; res.residualFraction += areaFrac; continue
        }
        // 第 7 轮：块里画格线以外那部分有墨（比当地纸白暗 40%）超过 maxInkFrac 就不填（18、26：UVDoc 展开的页比本地主块大，主块外是真页面上的画）
        if let mi = maxInkFrac, let ik = inkMap {
            var n = 0, ink = 0
            for y in 0..<skinH { for x in 0..<skinW where Int(lab[y * skinW + x]) == l {
                let fx = (Double(x) + 0.5) / Double(skinW), fy = (Double(y) + 0.5) / Double(skinH)
                if fx > fd[3] && fx < 1 - fd[1] && fy > fd[0] && fy < 1 - fd[2] { continue }
                n += 1; if ik[y * skinW + x] { ink += 1 }
            } }
            if n > 0 && Double(ink) > mi * Double(n) { res.skippedInk += 1; continue }
        }
        res.filled += 1; any = true
        for i in 0..<(skinW * skinH) where Int(lab[i]) == l { fill[i] = 1 }
    }
    // 扩散补平的块：掩膜放大到页面分辨率（膨胀 1 格），推拉补平
    if !inpaintComps.isEmpty {
        var im = [UInt8](repeating: 0, count: skinW * skinH)
        for i in 0..<(skinW * skinH) where inpaintComps.contains(Int(lab[i])) { im[i] = 1 }
        let dm = dilateMask(im, w: skinW, h: skinH, radius: 1)
        for i in 0..<(skinW * skinH) where dm[i] != 0 { fillLog[i] = true }
        let W = page.width, H = page.height
        var full = [Bool](repeating: false, count: W * H)
        for y in 0..<H {
            let my = min(skinH - 1, max(0, Int((c.1 + (Double(y) + 0.5) / Double(H) * c.3) * Double(skinH))))
            for x in 0..<W {
                let mx = min(skinW - 1, max(0, Int((c.0 + (Double(x) + 0.5) / Double(W) * c.2) * Double(skinW))))
                full[y * W + x] = dm[my * skinW + mx] != 0
            }
        }
        inpaintPushPull(&page, mask: full)
    }
    if !any { return res }
    var fm = dilateMask(fill, w: skinW, h: skinH, radius: 1)
    // 第 7 轮：只填画格线以外（白边上）的像素，块里伸进画格的部分不填（第 7 轮校准：整块填让 02 缺墨 0.09%→4.8%）
    for y in 0..<skinH { for x in 0..<skinW where fm[y * skinW + x] != 0 {
        let fx = (Double(x) + 0.5) / Double(skinW), fy = (Double(y) + 0.5) / Double(skinH)
        if fx > fd[3] && fx < 1 - fd[1] && fy > fd[0] && fy < 1 - fd[2] { fm[y * skinW + x] = 0 }
    } }
    for i in 0..<(skinW * skinH) where fm[i] != 0 { fillLog[i] = true }
    // 纸色
    let L = page.luma()
    let p85 = percentile(stride(from: 0, to: L.data.count, by: 7).map { L.data[$0] }, 0.85)
    var rs: [Float] = [], gs: [Float] = [], bs: [Float] = []
    var i = 0
    while i < L.data.count { if L.data[i] >= p85 { rs.append(page.r.data[i]); gs.append(page.g.data[i]); bs.append(page.b.data[i]) }; i += 5 }
    let pr = percentile(rs, 0.5), pg = percentile(gs, 0.5), pb = percentile(bs, 0.5)
    // 软边：掩膜 σ=1 格高斯模糊后双线性取 α（第 6 轮最近邻放大，24、25 填白处有锯齿）
    let soft = gaussianBlur(Plane(width: skinW, height: skinH, data: fm.map { Float($0) }), sigma: 1)
    let W = page.width, H = page.height
    for y in 0..<H {
        let fy = Float((cy0 + (Double(y) + 0.5) / Double(H) * c.3) * Double(skinH))
        for x in 0..<W {
            let fx = Float((cx0 + (Double(x) + 0.5) / Double(W) * c.2) * Double(skinW))
            let a = min(1, 2 * soft.sample(fx, fy))
            if a > 0.01 {
                let k = y * W + x
                page.r.data[k] = page.r.data[k] * (1 - a) + pr * a
                page.g.data[k] = page.g.data[k] * (1 - a) + pg * a
                page.b.data[k] = page.b.data[k] * (1 - a) + pb * a
            }
        }
    }
    return res
}

/// 掩膜（maskW×maskH，覆盖整页）为真的像素填纸色（页面亮度第 85 百分位以上像素的 RGB 中位数）。
public func fillMaskPaper(_ page: inout RGBImage, mask: [Bool], maskW: Int, maskH: Int) {
    let L = page.luma()
    let p85 = percentile(stride(from: 0, to: L.data.count, by: 7).map { L.data[$0] }, 0.85)
    var rs: [Float] = [], gs: [Float] = [], bs: [Float] = []
    var i = 0
    while i < L.data.count { if L.data[i] >= p85 { rs.append(page.r.data[i]); gs.append(page.g.data[i]); bs.append(page.b.data[i]) }; i += 5 }
    if rs.isEmpty { return }
    let pr = percentile(rs, 0.5), pg = percentile(gs, 0.5), pb = percentile(bs, 0.5)
    let W = page.width, H = page.height
    for y in 0..<H {
        let my = min(maskH - 1, y * maskH / H)
        for x in 0..<W where mask[my * maskW + min(maskW - 1, x * maskW / W)] {
            let k = y * W + x
            page.r.data[k] = pr; page.g.data[k] = pg; page.b.data[k] = pb
        }
    }
}

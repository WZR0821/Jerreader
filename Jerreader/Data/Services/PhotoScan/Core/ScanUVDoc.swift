// Jerreader 2.10.0 拍照扫描参考实现 —— 深度展平（UVDoc）的前后处理。模型本身由调用方注入（iOS Core ML、
// 安卓 ONNX/TFLite、评测时 PyTorch），这里只放两端必须逐位一致的纯函数：
//
// 1. 裁块 uvCropRect：本地找边的四角（原图像素）取外接框，四边各外扩 margin（框宽高的 5%），钳到图内，取整。
//    给 UVDoc 的是“页面 + 一圈背景”，它按这种图训练；裁得太紧（只给矫正好的页）它会往里收、切掉页边（B2 接法，识字掉到 92%）。
// 2. 转正：裁块按判出的方向顺时针转 quarters 个 90°，让页面竖着、字头朝上再进模型（UVDoc 训练图都是正的）。
// 3. 模型输入 uvModelInput：面积平均缩到 488×712（宽×高），RGB 除以 255，按 CHW（先 R 平面、再 G、再 B）排成 Float 数组。
// 4. 模型输出：2×45×31 的采样网格（先 x 平面、再 y 平面，每个平面 45 行 31 列），值在 [-1, 1]，align_corners=True 约定：
//    -1 是第一个像素的中心，+1 是最后一个像素的中心。
// 5. 网格映射 GridMap：页面坐标 (u, v) ∈ [0,1]² → 网格坐标 (u·30, v·44) 双线性取值 → 转正后裁块的连续坐标
//    x = 0.5 + (gx + 1) / 2 · (宽 − 1) → 反转回裁块方位 → 加裁块左上角 = 原图连续坐标。然后照旧用 warpPage 重采样，
//    输出尺寸（也就是长宽比）由调用方定：UVDoc 的网格不带长宽比信息。
//    和原仓库（把网格按 align_corners 双线性放大到输出尺寸再 grid_sample）的差别：这里 u 跨满网格两端，输出边上差半个像素。

import Foundation

public enum UVDoc {
    public static let inputW = 488
    public static let inputH = 712
    public static let gridW = 31
    public static let gridH = 45
}

public struct IntRect: Codable, Equatable {
    public var x0: Int, y0: Int, w: Int, h: Int
    public init(x0: Int, y0: Int, w: Int, h: Int) { self.x0 = x0; self.y0 = y0; self.w = w; self.h = h }
}

/// 裁块：四角外接框四边各外扩 margin，钳到图内。坐标取整：左上向下取整、右下向上取整。
public func uvCropRect(quad: Quad, imageWidth W: Int, imageHeight H: Int, margin: Double = 0.05) -> IntRect {
    let c = quad.corners
    let x0 = c.map(\.x).min()!, x1 = c.map(\.x).max()!, y0 = c.map(\.y).min()!, y1 = c.map(\.y).max()!
    let mx = (x1 - x0) * margin, my = (y1 - y0) * margin
    let a = max(0, Int((x0 - mx).rounded(.down))), b = max(0, Int((y0 - my).rounded(.down)))
    let e = min(W, Int((x1 + mx).rounded(.up))), f = min(H, Int((y1 + my).rounded(.up)))
    return IntRect(x0: a, y0: b, w: max(16, e - a), h: max(16, f - b))
}

/// 模型输入：面积平均缩到 488×712，除以 255，CHW。
public func uvModelInput(_ img: RGBImage) -> [Float] {
    let w = UVDoc.inputW, h = UVDoc.inputH
    var out = [Float]()
    out.reserveCapacity(3 * w * h)
    for p in [img.r, img.g, img.b] {
        let s = (p.width == w && p.height == h) ? p : areaResize(p, to: w, h)
        for v in s.data { out.append(v / 255) }
    }
    return out
}

/// Crop, rotate and mask directly into a single reusable plane. The full
/// resolution RGB crop and its rotated/masked copies never overlap inference.
func uvCroppedInput(_ src: RGBImage, rect: IntRect, quarters: Int, mask: [UInt8], maskW: Int, maskH: Int,
                    dilate: Int) -> [Float] {
    // uvCropRect has a 16-pixel minimum. At the extreme edge crop()
    // extends the last pixel and uvMaskBlock treats the exterior as background.
    if rect.x0 < 0 || rect.y0 < 0 || rect.x0 + rect.w > src.width || rect.y0 + rect.h > src.height {
        let cropImage = src.map { crop($0, x0: rect.x0, y0: rect.y0, w: rect.w, h: rect.h) }
        let block = rotate90(cropImage, quarters: quarters)
        if mask.isEmpty { return uvModelInput(block) }
        return uvModelInput(uvMaskBlock(block, rect: rect, quarters: quarters, mask: mask, maskW: maskW,
                                         maskH: maskH, srcW: src.width, srcH: src.height, dilate: dilate))
    }
    let q = quarters & 3
    let w = q % 2 == 0 ? rect.w : rect.h, h = q % 2 == 0 ? rect.h : rect.w
    let dm = mask.isEmpty ? [] : dilateMask(mask, w: maskW, h: maskH, radius: dilate)
    let sx = Double(maskW) / Double(src.width), sy = Double(maskH) / Double(src.height)
    let mx = (0..<rect.w).map { Int((Double(rect.x0 + $0) + 0.5) * sx) }
    var plane = Plane(width: w, height: h)
    var result = [Float]()
    result.reserveCapacity(3 * UVDoc.inputW * UVDoc.inputH)
    for channel in [src.r, src.g, src.b] {
        for y in 0..<rect.h {
            let offset = (rect.y0 + y) * src.width + rect.x0
            let my = Int((Double(rect.y0 + y) + 0.5) * sy) * maskW
            let start: Int, step: Int
            switch q {
            case 1: start = w - 1 - y; step = w
            case 2: start = (h - y) * w - 1; step = -1
            case 3: start = (h - 1) * w + y; step = -w
            default: start = y * w; step = 1
            }
            for x in 0..<rect.w {
                plane.data[start + step * x] = dm.isEmpty || dm[my + mx[x]] != 0 ? channel.data[offset + x] : 40
            }
        }
        let scaled = areaResize(plane, to: UVDoc.inputW, UVDoc.inputH)
        for value in scaled.data { result.append(value / 255) }
    }
    return result
}

/// UVDoc 网格映射：页面 (u, v) → 原图连续坐标。
public struct GridMap: PageMap {
    public let grid: [Float]          // 2 × gridH × gridW
    public let rect: IntRect          // 裁块在原图里的位置（转正前）
    public let quarters: Int          // 裁块顺时针转了几个 90° 再进模型

    public init(grid: [Float], rect: IntRect, quarters: Int) {
        precondition(grid.count == 2 * UVDoc.gridW * UVDoc.gridH)
        self.grid = grid; self.rect = rect; self.quarters = ((quarters % 4) + 4) % 4
    }

    /// 转正后裁块的宽高。
    var uprightSize: (Double, Double) {
        quarters % 2 == 0 ? (Double(rect.w), Double(rect.h)) : (Double(rect.h), Double(rect.w))
    }

    /// 网格双线性取值，返回 [-1,1] 的 (x, y)；[0,1] 以外线性外推。
    public func gridValue(_ u: Double, _ v: Double) -> (Double, Double) {
        let gw = UVDoc.gridW, gh = UVDoc.gridH
        // 不钳：u、v 出了 [0,1] 就按边上一格线性外推（被画面裁掉的边往外长时用）
        let fx = u * Double(gw - 1), fy = v * Double(gh - 1)
        let i = min(gw - 2, max(0, Int(fx.rounded(.down)))), j = min(gh - 2, max(0, Int(fy.rounded(.down))))
        let ax = fx - Double(i), ay = fy - Double(j)
        func g(_ c: Int, _ x: Int, _ y: Int) -> Double { Double(grid[c * gw * gh + y * gw + x]) }
        var r = (0.0, 0.0)
        for c in 0..<2 {
            let top = g(c, i, j) * (1 - ax) + g(c, i + 1, j) * ax
            let bot = g(c, i, j + 1) * (1 - ax) + g(c, i + 1, j + 1) * ax
            let val = top * (1 - ay) + bot * ay
            if c == 0 { r.0 = val } else { r.1 = val }
        }
        return r
    }

    public func point(_ u: Double, _ v: Double) -> Pt {
        let (gx, gy) = gridValue(u, v)
        let (uw, uh) = uprightSize
        let pu = Pt(0.5 + (gx + 1) / 2 * (uw - 1), 0.5 + (gy + 1) / 2 * (uh - 1))
        // 反转回裁块方位：顺时针转 (4 − q) 次
        let pc = rotatePoint90(pu, w: uw, h: uh, quarters: (4 - quarters) % 4)
        return Pt(pc.x + Double(rect.x0), pc.y + Double(rect.y0))
    }
}

/// 取映射的一个子矩形 [u0,u1]×[v0,v1]（裁边后的页面仍是一个映射，评测和点按回原图都要用）。
public struct SubMap: PageMap {
    public let base: PageMap
    public let u0: Double, u1: Double, v0: Double, v1: Double
    public init(base: PageMap, u0: Double, u1: Double, v0: Double, v1: Double) {
        self.base = base; self.u0 = u0; self.u1 = u1; self.v0 = v0; self.v1 = v1
    }
    public func point(_ u: Double, _ v: Double) -> Pt { base.point(u0 + u * (u1 - u0), v0 + v * (v1 - v0)) }
}

/// 照片方位的映射转成“转正后页面”的映射：页面先按 map 矫正、再顺时针转 q 次，等价于这个映射。
public struct RotatedMap: PageMap {
    public let base: PageMap
    public let quarters: Int
    public init(base: PageMap, quarters: Int) { self.base = base; self.quarters = ((quarters % 4) + 4) % 4 }
    public func point(_ u: Double, _ v: Double) -> Pt {
        // 转正后页面的 (u, v) 对应转正前的 (u', v')：逆时针转 q 次
        switch quarters {
        case 1: return base.point(v, 1 - u)
        case 2: return base.point(1 - u, 1 - v)
        case 3: return base.point(1 - v, u)
        default: return base.point(u, v)
        }
    }
}

/// 掩膜膨胀（方形结构元，半径 r 像素）。
public func dilateMask(_ m: [UInt8], w: Int, h: Int, radius r: Int) -> [UInt8] {
    if r <= 0 { return m }
    var tmp = [UInt8](repeating: 0, count: w * h), out = tmp
    for y in 0..<h {
        for x in 0..<w where m[y * w + x] != 0 {
            for k in max(0, x - r)...min(w - 1, x + r) { tmp[y * w + k] = 1 }
        }
    }
    for x in 0..<w {
        for y in 0..<h where tmp[y * w + x] != 0 {
            for k in max(0, y - r)...min(h - 1, y + r) { out[k * w + x] = 1 }
        }
    }
    return out
}

/// 实验（第 4 轮 B1m）：裁块里本地主块（膨胀后）以外的像素涂成深灰，让 UVDoc 只看见这一页。
/// block 是已转正的裁块；mask 是分析图尺寸的主块掩膜；srcW/srcH 是原图尺寸。
public func uvMaskBlock(_ block: RGBImage, rect: IntRect, quarters: Int, mask: [UInt8], maskW: Int, maskH: Int,
                        srcW: Int, srcH: Int, dilate: Int, fill: Float = 40) -> RGBImage {
    let dm = dilateMask(mask, w: maskW, h: maskH, radius: dilate)
    var out = block
    let bw = Double(block.width), bh = Double(block.height)
    let sx = Double(maskW) / Double(srcW), sy = Double(maskH) / Double(srcH)
    for y in 0..<block.height {
        for x in 0..<block.width {
            let pc = rotatePoint90(Pt(Double(x) + 0.5, Double(y) + 0.5), w: bw, h: bh, quarters: (4 - quarters) % 4)
            let mx = Int(((pc.x + Double(rect.x0)) * sx).rounded(.down)), my = Int(((pc.y + Double(rect.y0)) * sy).rounded(.down))
            let inside = mx >= 0 && my >= 0 && mx < maskW && my < maskH && dm[my * maskW + mx] != 0
            if !inside { let i = y * block.width + x; out.r.data[i] = fill; out.g.data[i] = fill; out.b.data[i] = fill }
        }
    }
    return out
}

/// 被画面裁掉的边往外长（第 5 轮）：UVDoc 按“四边都在图里”训练，页面一边被画面裁掉时它会把这边往里收（第 4 轮 18、19、20、27
/// 这类照片少了 10–15% 的页面）。对每条边，按 0.5% 一步把边往外推（网格线性外推），边中间 80% 上取 21 个点：
/// 一半以上出了画面 → 这边确实被裁，取这个外推量；画面内的点里在本地主块掩膜内的不到 60% → 页面到头了，不长（返回 0）。
/// 返回上右下左的外推量（页面宽/高的比例），最多 maxGrow。
public func growToFrame(_ m: PageMap, mask: [UInt8], maskW: Int, maskH: Int, srcW: Int, srcH: Int,
                        maxGrow: Double = 0.2, step: Double = 0.005) -> [Double] {
    var ext = [0.0, 0.0, 0.0, 0.0]
    let sx = Double(maskW) / Double(srcW), sy = Double(maskH) / Double(srcH)
    for side in 0..<4 {
        var e = 0.0
        while e + step <= maxGrow + 1e-9 {
            e += step
            var out = 0, inMask = 0, n = 0
            for k in 0...20 {
                let a = 0.1 + 0.8 * Double(k) / 20
                let uv: (Double, Double) = [(a, -e), (1 + e, a), (a, 1 + e), (-e, a)][side]
                let p = m.point(uv.0, uv.1)
                n += 1
                if p.x < 0 || p.y < 0 || p.x >= Double(srcW) || p.y >= Double(srcH) { out += 1; continue }
                let mx = Int(p.x * sx), my = Int(p.y * sy)
                if mx < maskW && my < maskH && mask[my * maskW + mx] != 0 { inMask += 1 }
            }
            if 2 * out >= n { ext[side] = e; break }
            let inFrame = n - out
            if inFrame > 0 && Double(inMask) < 0.6 * Double(inFrame) { break }
        }
    }
    return ext
}

/// 页面上来源落在照片外的像素（分析图尺寸，长边 analysisLong），填纸色用。
public func offFrameMask(_ m: PageMap, outW: Int, outH: Int, srcW: Int, srcH: Int) -> [Bool] {
    var r = [Bool](repeating: false, count: outW * outH)
    for y in 0..<outH {
        for x in 0..<outW {
            let p = m.point((Double(x) + 0.5) / Double(outW), (Double(y) + 0.5) / Double(outH))
            r[y * outW + x] = p.x < 0 || p.y < 0 || p.x >= Double(srcW) || p.y >= Double(srcH)
        }
    }
    return r
}

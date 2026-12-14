// Jerreader 2.10.0 拍照扫描参考实现 —— 判方向用的“竖排字重排成横排”。
//
// 为什么要这样：系统的 Live Text 会自己转方向（四个方向读出来一样），没法拿来判方向；
// Vision 的识字只认横排，但它读倒过来的横排时置信度会掉到 0.5 左右（正的接近 1.0）。
// 所以把页面里竖排的字一列一列找出来、按字切开、从左到右排成横行，交给 Vision 读：
// 页面是正的 → 重排出来是正的横行，置信度高；页面是倒的 → 重排出来恰好是转了 180° 的横行，置信度低；
// 页面横着 → 竖列变成了横行，找不到竖列，几乎没有字。
//
// 步骤（页面先缩到长边 1600）：
// 1. 墨：亮度 < 纸白 − 0.4 ×（纸白 − 黑点），纸白是曲面（estimatePaperWhite），黑点是全页 1% 分位。
// 2. 字号不定（对白 1–2%，旧杂志小字 0.8%，大字 4–6% 页面长边），按 6 个字号 m 各找一遍：组成块的长边在 [0.3m, 1.3m]。
// 3. 字块画成实心框，竖向膨胀 0.6m、横向 0.15m，连通块就是一列；高 ≥ 2.2 × 宽、≥ 2.5m、宽在 [0.45m, 1.6m]、
//    周围外扩半个字后亮像素 ≥ 50%（字在气泡或留白上）的算竖列；不同字号找到的重叠列留长的。
// 4. 每列按横向投影的空行切成字格，太扁的格并到邻格；每格缩放到同一高度，从左到右排成一行。
// 5. 最多 40 列，每列一行，行间留白，拼成一张图。

import Foundation

public struct RestackResult {
    public var image: Plane          // 白底黑字的灰度图；没有竖列时 1×1
    public var columns: Int
}

public func restackVerticalText(_ page: RGBImage, longSide: Int = 1600, maxColumns: Int = 40) -> RestackResult {
    let (w, h) = fitLongSide(page.width, page.height, longSide)
    let L = areaResize(page.luma(), to: w, h)
    let (W, _) = estimatePaperWhite(L)
    var ink = [UInt8](repeating: 0, count: w * h)
    var bright = Plane(width: w, height: h)
    // 墨的门限按纸白和黑点之间取：低于 纸白 − 0.4 ×（纸白 − 黑点）。黑点 = 全页亮度 1% 分位。
    // 第 2 轮前是固定 0.6 × 纸白：灰底、低反差的旧杂志扫描（Garo）字只有 110–130 灰，整页只找到 124 个墨块、一列也没有。
    let black = percentile(L.data, 0.01)
    if ProcessInfo.processInfo.environment["DEBUG_RESTACK"] != nil { print("  纸白中位", percentile(W.data, 0.5), "黑点", black) }
    for i in 0..<(w * h) {
        ink[i] = L.data[i] < W.data[i] - 0.4 * max(0, W.data[i] - black) ? 1 : 0
        bright.data[i] = L.data[i] > 0.8 * W.data[i] ? 1 : 0
    }
    // 8 连通块
    var lab = [Int32](repeating: -1, count: w * h)
    var boxes: [(Int, Int, Int, Int)] = []
    var stack: [Int] = []
    for i in 0..<(w * h) where ink[i] != 0 && lab[i] < 0 {
        let id = Int32(boxes.count)
        var b = (i % w, i / w, i % w, i / w)
        lab[i] = id; stack.append(i)
        while let j = stack.popLast() {
            let x = j % w, y = j / w
            b.0 = min(b.0, x); b.1 = min(b.1, y); b.2 = max(b.2, x); b.3 = max(b.3, y)
            for dy in -1...1 {
                for dx in -1...1 where dx != 0 || dy != 0 {
                    let nx = x + dx, ny = y + dy
                    if nx < 0 || ny < 0 || nx >= w || ny >= h { continue }
                    let k = ny * w + nx
                    if ink[k] != 0 && lab[k] < 0 { lab[k] = id; stack.append(k) }
                }
            }
        }
        boxes.append(b)
    }
    // 积分图：亮像素比例（判断列是不是在气泡、留白上）
    let bw1 = w + 1
    var integ = [Int32](repeating: 0, count: (w + 1) * (h + 1))
    for y in 0..<h {
        var row: Int32 = 0
        for x in 0..<w { row += bright.data[y * w + x] > 0 ? 1 : 0; integ[(y + 1) * bw1 + x + 1] = integ[y * bw1 + x + 1] + row }
    }
    func brightFrac(_ x0: Int, _ y0: Int, _ x1: Int, _ y1: Int) -> Double {
        let a = max(0, x0), b = max(0, y0), c = min(w, x1 + 1), d = min(h, y1 + 1)
        if c <= a || d <= b { return 0 }
        let s = integ[d * bw1 + c] - integ[b * bw1 + c] - integ[d * bw1 + a] + integ[b * bw1 + a]
        return Double(s) / Double((c - a) * (d - b))
    }
    let H = Double(max(w, h))
    // 多个字号分别找列：字高 m ∈ {0.8%, 1.2%, 1.8%, 2.7%, 4%, 6%} × 页面长边（0.8% 是第 2 轮为 Garo 小字杂志页加的）；字的组成块取 [0.3m, 1.3m]
    var cols: [(Int, Int, Int, Int, Int)] = []   // x0,y0,x1,y1,字高
    for frac in [0.008, 0.012, 0.018, 0.027, 0.04, 0.06] {
        let m = frac * H
        let glyph = boxes.filter { b in
            let bw = Double(b.2 - b.0 + 1), bh = Double(b.3 - b.1 + 1)
            return max(bw, bh) >= 0.3 * m && bw <= 1.3 * m && bh <= 1.3 * m
        }
        if glyph.count < 3 { continue }
        defer { if ProcessInfo.processInfo.environment["DEBUG_RESTACK"] != nil { print(String(format: "  字号 %.3f 块 %d 字块 %d", frac, boxes.count, glyph.count)) } }
        let medH = Int(m)
        var fill = [UInt8](repeating: 0, count: w * h)
        let dv = max(2, Int(0.6 * m)), dh = max(1, Int(0.15 * m))
        for b in glyph {
            for y in max(0, b.1 - dv)...min(h - 1, b.3 + dv) {
                for x in max(0, b.0 - dh)...min(w - 1, b.2 + dh) { fill[y * w + x] = 1 }
            }
        }
        let (clab, sizes) = labelComponents(fill, w, h)
        var cb = [(Int, Int, Int, Int)](repeating: (Int.max, Int.max, -1, -1), count: sizes.count)
        for y in 0..<h {
            for x in 0..<w {
                let l = clab[y * w + x]
                if l < 0 { continue }
                var b = cb[Int(l)]
                b.0 = min(b.0, x); b.1 = min(b.1, y); b.2 = max(b.2, x); b.3 = max(b.3, y)
                cb[Int(l)] = b
            }
        }
        let dbg = ProcessInfo.processInfo.environment["DEBUG_RESTACK"] != nil
        var nShape = 0, nBright = 0
        for b in cb where b.2 >= 0 {
            let x0 = b.0 + dh, x1 = b.2 - dh, y0 = b.1 + dv, y1 = b.3 - dv
            let cw = x1 - x0 + 1, ch = y1 - y0 + 1
            if cw < 2 || ch < 2 { continue }
            if dbg && Double(ch) >= 2.2 * Double(cw) && Double(ch) >= 2.5 * m && Double(cw) <= 1.6 * m && Double(cw) >= 0.45 * m {
                nShape += 1
                if brightFrac(x0 - Int(0.5 * m), y0 - Int(0.5 * m), x1 + Int(0.5 * m), y1 + Int(0.5 * m)) >= 0.5 { nBright += 1 }
            }
            if !(Double(ch) >= 2.2 * Double(cw) && Double(ch) >= 2.5 * m && Double(cw) <= 1.6 * m && Double(cw) >= 0.45 * m) { continue }
            // 列周围（外扩半个字）亮的占一半以上：字在气泡或留白上，不是画里的竖线
            let pad = Int(0.5 * m)
            if brightFrac(x0 - pad, y0 - pad, x1 + pad, y1 + pad) < 0.5 { continue }
            // 和已有的列重叠就留下字格更多（更长）的
            if let k = cols.firstIndex(where: { o in min(o.2, x1) - max(o.0, x0) > 0 && min(o.3, y1) - max(o.1, y0) > 0 }) {
                if (cols[k].3 - cols[k].1) < ch { cols[k] = (x0, y0, x1, y1, medH) }
                continue
            }
            cols.append((x0, y0, x1, y1, medH))
        }
        if dbg { print("    形状合格 \(nShape) 亮背景合格 \(nBright) 累计列 \(cols.count)") }
    }
    if cols.isEmpty { return RestackResult(image: Plane(width: 1, height: 1, fill: 255), columns: 0) }
    cols.sort { Double($0.3 - $0.1) / Double($0.4) > Double($1.3 - $1.1) / Double($1.4) }
    cols = Array(cols.prefix(maxColumns))
    let cellH = 48
    var lines: [Plane] = []
    for c in cols {
        let x0 = max(0, c.0 - 2), x1 = min(w - 1, c.2 + 2)
        let cwid = x1 - x0 + 1
        var rows: [Bool] = []
        for y in c.1...c.3 {
            var any = false
            for x in x0...x1 where ink[y * w + x] != 0 { any = true; break }
            rows.append(any)
        }
        var cells: [(Int, Int)] = []
        var start: Int? = nil
        for (k, r) in rows.enumerated() {
            if r && start == nil { start = k }
            if !r, let s0 = start { cells.append((s0, k - 1)); start = nil }
        }
        if let s0 = start { cells.append((s0, rows.count - 1)) }
        var merged: [(Int, Int)] = []
        for cell in cells {
            if let last = merged.last, Double(cell.1 - last.0 + 1) <= 1.15 * Double(cwid),
               Double(last.1 - last.0 + 1) < 0.6 * Double(cwid) || Double(cell.1 - cell.0 + 1) < 0.6 * Double(cwid) {
                merged[merged.count - 1] = (last.0, cell.1)
            } else { merged.append(cell) }
        }
        if merged.count < 2 { continue }
        let gap = cellH / 6
        var line = Plane(width: merged.count * (cellH + gap) + gap, height: cellH + 2 * gap, fill: 255)
        for (k, cell) in merged.enumerated() {
            let gy0 = c.1 + cell.0, gy1 = c.1 + cell.1
            let gh = gy1 - gy0 + 1
            let sc = Double(cellH) / Double(max(gh, cwid))
            let dw = max(1, Int(Double(cwid) * sc)), dhh = max(1, Int(Double(gh) * sc))
            let ox = gap + k * (cellH + gap) + (cellH - dw) / 2, oy = gap + (cellH - dhh) / 2
            // 缩小时先按比例取平均（避免锯齿）：每个目标像素取 k×k 个源点
            let ss = max(1, Int((1 / sc).rounded(.up)))
            for yy in 0..<dhh {
                for xx in 0..<dw {
                    var acc: Float = 0
                    for sy in 0..<ss { for sx in 0..<ss {
                        let px = Float(x0) + (Float(xx) + (Float(sx) + 0.5) / Float(ss)) / Float(sc)
                        let py = Float(gy0) + (Float(yy) + (Float(sy) + 0.5) / Float(ss)) / Float(sc)
                        acc += L.sample(px, py) / max(1, W.sample(px, py)) * 255
                    } }
                    line[ox + xx, oy + yy] = min(255, max(0, acc / Float(ss * ss)))
                }
            }
        }
        lines.append(line)
    }
    if lines.isEmpty { return RestackResult(image: Plane(width: 1, height: 1, fill: 255), columns: 0) }
    let outW = min(4000, lines.map(\.width).max()!)
    let lineGap = cellH
    var out = Plane(width: outW, height: lines.map(\.height).reduce(0, +) + lineGap * (lines.count + 1), fill: 255)
    var y = lineGap
    for l in lines {
        for yy in 0..<l.height { for xx in 0..<min(outW, l.width) { out[xx, y + yy] = l[xx, yy] } }
        y += l.height + lineGap
    }
    return RestackResult(image: out, columns: lines.count)
}

/// 识字器对重排图的一条观测：字数和这行文字“从左往右”的方向在图上的横向分量（TR.x − TL.x，正 = 字是正的）。
/// Vision 会自动把倒置的横行转过来读，但观测的四角是按文字自身的方向给的：倒置的行 TR 在 TL 左边。
public struct TextObservation {
    public var kana: Int
    public var kanji: Int
    public var dirX: Double
    public init(kana: Int, kanji: Int, dirX: Double) { self.kana = kana; self.kanji = kanji; self.dirX = dirX }
    public var weight: Double { Double(kana) + 0.6 * Double(kanji) }
}

/// 对一个候选方向（页面已转好）：重排、识字，返回（正向字数，倒向字数，竖列数）。
/// restack = 是否做竖排重排读；direct = 是否整页直读横排。两者分开是为了先用便宜的重排证据，不够再补直读。
public func orientationEvidence(_ page: RGBImage, restack: Bool = true, direct: Bool = true, read: (Plane) async -> [TextObservation]) async -> (up: Double, down: Double, columns: Int) {
    let r = restack ? restackVerticalText(page) : RestackResult(image: Plane(width: 1, height: 1, fill: 255), columns: 0)
    var up = 0.0, down = 0.0
    if r.columns > 0 {
        for o in await read(r.image) {
            if o.dirX > 0 { up += o.weight } else if o.dirX < 0 { down += o.weight }
        }
    }
    // 横排字（横排的日文条漫、中文漫画、彩色网漫）：整页直接读，行方向同样看 dirX。
    // 竖排页正着或倒着读几乎读不出字，不影响竖排页的判断。（第 2 轮合成样本 pc06 横排页判错后加的）
    if !direct { return (up, down, r.columns) }
    let (w, h) = fitLongSide(page.width, page.height, 1600)
    for o in await read(areaResize(page.luma(), to: w, h)) {
        if o.dirX > 0 { up += o.weight } else if o.dirX < 0 { down += o.weight }
    }
    return (up, down, r.columns)
}

// Jerreader 2.10.0 拍照扫描参考实现 —— 质量提示（糊、太暗、反光）和跨页切分。
import Foundation

public struct QualityReport {
    public var sharpness: Float = 0     // 拉普拉斯绝对值均值 / 对比度
    public var paperLevel: Float = 0
    public var glareFraction: Float = 0
    public var blurry = false
    public var dark = false
    public var glare = false
    /// 没找到和纸分得开的背景（白桌、纸堆上拍）：找边退回直线法，四角可能不准。
    public var lowContrastBackground = false
    /// 判方向没有任何证据（无字页、全是画）：方向按同批多数或默认，需要用户看一眼。
    public var orientationUnsure = false
    /// 手指压到了画面（不只是白边）：没去掉，提示重拍。
    public var fingerOverContent = false
    /// 页面有一边贴着画面边框（没拍全）。
    public var pageCutOff = false
    public var hints: [String] {
        var h: [String] = []
        if pageCutOff { h.append("这一页没拍全，建议重拍") }
        if fingerOverContent { h.append("手指挡住了部分画面，建议重拍") }
        if lowContrastBackground { h.append("背景和纸颜色太接近，四角可能不准；放在深色桌面上重拍，或手动拖角") }
        if orientationUnsure { h.append("这页没认出字，方向是按同批其它页定的，请确认") }
        if blurry { h.append("照片有点糊，建议重拍") }
        if dark { h.append("光线太暗，建议开灯或换个地方重拍") }
        if glare { h.append("页面有反光，换个角度重拍") }
        return h
    }
}

/// 在矫正后、增强前的页面亮度上判断。阈值按 1600 级别的工作分辨率定（页面长边 ~1000–1600 像素）。
/// - 清晰度：|拉普拉斯| 的第 90 百分位 / (纸白 − 墨黑)。字边清楚时 > 0.10；< 0.05 提示糊。
/// - 太暗：纸白（亮度第 90 百分位）< 90。
/// - 反光：亮度 ≥ 250 且周围 5×5 都 ≥ 245 的像素超过 1.5%（纸本身拉不到这么白，过曝的光斑才会）。
public func assessQuality(_ L: Plane) -> QualityReport {
    var q = QualityReport()
    let w = L.width, h = L.height
    var lap: [Float] = []
    lap.reserveCapacity((w / 2) * (h / 2))
    var y = 1
    while y < h - 1 {
        var x = 1
        while x < w - 1 {
            let c = L[x, y]
            let v = abs(4 * c - L[x - 1, y] - L[x + 1, y] - L[x, y - 1] - L[x, y + 1])
            lap.append(v)
            x += 2
        }
        y += 2
    }
    let white = percentile255(L.data, 0.9), black = percentile255(L.data, 0.03)
    q.paperLevel = white
    q.sharpness = percentile(lap, 0.9) / max(10, white - black)
    q.blurry = q.sharpness < 0.05
    q.dark = white < 90
    var bright = 0
    y = 2
    while y < h - 2 {
        var x = 2
        while x < w - 2 {
            if L[x, y] >= 250 {
                var all = true
                for dy in -2...2 { for dx in -2...2 where L[x + dx, y + dy] < 245 { all = false } }
                if all { bright += 1 }
            }
            x += 2
        }
        y += 2
    }
    q.glareFraction = Float(bright) / Float(max(1, (w / 2) * (h / 2)))
    q.glare = q.glareFraction > 0.015
    return q
}

/// 跨页切分：摆正后宽 > 高 × 1.15 才考虑。在 38%–62% 宽度里找书缝：每列取中间 80% 高度的亮度均值，
/// 书缝是一道暗谷（比左右 3% 宽处都暗）或一条强竖边。谷够深（≥ 6 级）就在谷底切，否则在正中切。
/// 返回切分列（像素）；不是跨页返回 nil。日漫默认右页在前，由调用方决定顺序。
public func findSpreadSplit(_ L: Plane, minAspect: Double = 1.15) -> (x: Int, depth: Float)? {
    let w = L.width, h = L.height
    if Double(w) < Double(h) * minAspect { return nil }
    var col = [Float](repeating: 0, count: w)
    let y0 = h / 10, y1 = h - h / 10
    for x in 0..<w {
        var s: Float = 0
        for y in stride(from: y0, to: y1, by: 2) { s += L[x, y] }
        col[x] = s / Float((y1 - y0 + 1) / 2)
    }
    let sm = gaussianBlur(Plane(width: w, height: 1, data: col), sigma: Float(w) * 0.004)
    let off = max(2, Int(Double(w) * 0.03))
    var bestX = w / 2
    var bestD: Float = 0
    for x in Int(Double(w) * 0.38)..<Int(Double(w) * 0.62) {
        let l = sm.data[max(0, x - off)], r = sm.data[min(w - 1, x + off)]
        let d = min(l, r) - sm.data[x]
        if d > bestD { bestD = d; bestX = x }
    }
    return bestD >= 6 ? (bestX, bestD) : (w / 2, bestD)
}

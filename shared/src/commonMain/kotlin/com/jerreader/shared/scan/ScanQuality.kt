// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第二段）—— 质量提示（糊、太暗、反光、没拍全…）和跨页切分。
// 对应 Swift: ScanQuality.swift。提示文字逐字照抄，顺序固定。

package com.jerreader.shared.scan

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class QualityReport {
    /** 拉普拉斯绝对值第 90 百分位 / 对比度。 */
    var sharpness: Float = 0f
    var paperLevel: Float = 0f
    var glareFraction: Float = 0f
    var blurry = false
    var dark = false
    var glare = false
    /** 没找到和纸分得开的背景（白桌、纸堆上拍）：找边退回直线法，四角可能不准。 */
    var lowContrastBackground = false
    /** 判方向没有任何证据（无字页、全是画）：方向按同批多数或默认，需要用户看一眼。 */
    var orientationUnsure = false
    /** 手指压到了画面（不只是白边）：没去掉，提示重拍。 */
    var fingerOverContent = false
    /** 页面有一边贴着画面边框（没拍全）。 */
    var pageCutOff = false

    val hints: List<String>
        get() {
            val h = ArrayList<String>()
            if (pageCutOff) h.add("这一页没拍全，建议重拍")
            if (fingerOverContent) h.add("手指挡住了部分画面，建议重拍")
            if (lowContrastBackground) h.add("背景和纸颜色太接近，四角可能不准；放在深色桌面上重拍，或手动拖角")
            if (orientationUnsure) h.add("这页没认出字，方向是按同批其它页定的，请确认")
            if (blurry) h.add("照片有点糊，建议重拍")
            if (dark) h.add("光线太暗，建议开灯或换个地方重拍")
            if (glare) h.add("页面有反光，换个角度重拍")
            return h
        }
}

/**
 * 在矫正后、增强前的页面亮度上判断。阈值按 1600 级别的工作分辨率定。
 * 清晰度：|拉普拉斯| 的第 90 百分位 / (纸白 − 墨黑)，< 0.05 提示糊；太暗：纸白（亮度第 90 百分位）< 90；
 * 反光：亮度 ≥ 250 且周围 5×5 都 ≥ 245 的像素超过 1.5%。
 */
fun assessQuality(L: Plane): QualityReport {
    val q = QualityReport()
    val w = L.width
    val h = L.height
    val lap = FloatList()
    var y = 1
    while (y < h - 1) {
        var x = 1
        while (x < w - 1) {
            val c = L[x, y]
            val v = abs(4f * c - L[x - 1, y] - L[x + 1, y] - L[x, y - 1] - L[x, y + 1])
            lap.add(v)
            x += 2
        }
        y += 2
    }
    val white = percentile255(L.data, 0.9f)
    val black = percentile255(L.data, 0.03f)
    q.paperLevel = white
    q.sharpness = percentile(lap.toArray(), 0.9f) / max(10f, white - black)
    q.blurry = q.sharpness < 0.05f
    q.dark = white < 90f
    var bright = 0
    y = 2
    while (y < h - 2) {
        var x = 2
        while (x < w - 2) {
            if (L[x, y] >= 250f) {
                var all = true
                for (dy in -2..2) for (dx in -2..2) if (L[x + dx, y + dy] < 245f) all = false
                if (all) bright += 1
            }
            x += 2
        }
        y += 2
    }
    q.glareFraction = bright.toFloat() / max(1, (w / 2) * (h / 2)).toFloat()
    q.glare = q.glareFraction > 0.015f
    return q
}

class SpreadSplit(val x: Int, val depth: Float)

/**
 * 跨页切分：摆正后宽 > 高 × 1.15 才考虑。在 38%–62% 宽度里找书缝：每列取中间 80% 高度的亮度均值，
 * 书缝是一道暗谷（比左右 3% 宽处都暗）。谷够深（≥ 6 级）就在谷底切，否则在正中切。不是跨页返回 null。
 */
fun findSpreadSplit(L: Plane, minAspect: Double = 1.15): SpreadSplit? {
    val w = L.width
    val h = L.height
    if (w.toDouble() < h.toDouble() * minAspect) return null
    val col = FloatArray(w)
    val y0 = h / 10
    val y1 = h - h / 10
    val denom = ((y1 - y0 + 1) / 2).toFloat()
    for (x in 0 until w) {
        var s = 0f
        var y = y0
        while (y < y1) { s += L[x, y]; y += 2 }
        col[x] = s / denom
    }
    val sm = gaussianBlur(Plane(w, 1, col), w.toFloat() * 0.004f)
    val off = max(2, (w.toDouble() * 0.03).toInt())
    var bestX = w / 2
    var bestD = 0f
    for (x in (w.toDouble() * 0.38).toInt() until (w.toDouble() * 0.62).toInt()) {
        val l = sm.data[max(0, x - off)]
        val r = sm.data[min(w - 1, x + off)]
        val d = min(l, r) - sm.data[x]
        if (d > bestD) { bestD = d; bestX = x }
    }
    return if (bestD >= 6f) SpreadSplit(bestX, bestD) else SpreadSplit(w / 2, bestD)
}

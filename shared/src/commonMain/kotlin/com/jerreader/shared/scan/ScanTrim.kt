// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第二段）—— 展平后的二次裁边、手指、书沟一维增益。
// 对应 Swift: ScanTrim.swift。坐标：分析图把页面面积平均缩到长边 600；四边编号 0 上 1 右 2 下 3 左（转正后页面）。
//
// 和 Swift 的几处写法差异（行为相同）：
// - 掩膜用 BooleanArray / ByteArray；“Int?” 的数组用 IntArray，-1 表示没找到；
// - fillFingers 的页面是原地修改（RGBImage 的平面可变），fillLog 也是原地改的 BooleanArray；
// - 没移植只给评测导出用的 FingerResult.contentMask 和调试输出。

package com.jerreader.shared.scan

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 把原图上的掩膜（分析图尺寸，1 = 是）经映射投到 outW×outH 的页面网格上（取像素中心对应点，最近邻）。 */
fun projectMask(
    map: PageMap, outW: Int, outH: Int, mask: ByteArray, maskW: Int, maskH: Int,
    srcW: Int, srcH: Int, outside: Boolean = false,
): BooleanArray {
    val out = BooleanArray(outW * outH)
    val sx = maskW.toDouble() / srcW.toDouble()
    val sy = maskH.toDouble() / srcH.toDouble()
    for (y in 0 until outH) {
        for (x in 0 until outW) {
            val p = map.point((x.toDouble() + 0.5) / outW.toDouble(), (y.toDouble() + 0.5) / outH.toDouble())
            val mx = floor(p.x * sx).toInt()
            val my = floor(p.y * sy).toInt()
            if (mx < 0 || my < 0 || mx >= maskW || my >= maskH) { out[y * outW + x] = outside; continue }
            out[y * outW + x] = mask[my * maskW + mx].toInt() != 0
        }
    }
    return out
}

/** 某条边方向上的一条线（行或列）：side 0/2 是列 a 上从上/下往里第 d 个像素，1/3 是行 a 上从右/左往里。 */
fun sideIndex(side: Int, a: Int, d: Int, w: Int, h: Int): Int = when (side) {
    0 -> d * w + a
    1 -> a * w + (w - 1 - d)
    2 -> (h - 1 - d) * w + a
    else -> a * w + d
}

/**
 * 每条线上最外画格线离边的距离（像素，分析图），找不到为 -1。只在 [from, depthMax) 里找。
 * 长线：沿边方向的连续墨长 ≥ max(8, 边长 3%)。
 */
fun outerFrameProfile(ink: BooleanArray, w: Int, h: Int, side: Int, from: Int = 0, depthMax: Int): IntArray {
    val vertical = side % 2 == 1          // 左右边找竖线
    val along = if (vertical) h else w
    val minRun = max(8, (0.03 * along.toDouble()).toInt())
    // 沿边方向的连续墨长
    val run = IntArray(w * h)
    if (vertical) {
        for (x in 0 until w) {
            var y = 0
            while (y < h) {
                if (!ink[y * w + x]) { y += 1; continue }
                var e = y
                while (e < h && ink[e * w + x]) e += 1
                for (k in y until e) run[k * w + x] = e - y
                y = e
            }
        }
    } else {
        for (y in 0 until h) {
            var x = 0
            while (x < w) {
                if (!ink[y * w + x]) { x += 1; continue }
                var e = x
                while (e < w && ink[y * w + e]) e += 1
                for (k in x until e) run[y * w + k] = e - x
                x = e
            }
        }
    }
    val out = IntArray(along) { -1 }
    for (a in 0 until along) {
        for (d in max(0, from) until min(depthMax, if (vertical) w else h)) {
            val i = sideIndex(side, a, d, w, h)
            if (ink[i] && run[i] >= minRun) { out[a] = d; break }
        }
    }
    return out
}

/**
 * 书沟一维增益：每列（axis 0）或每行（axis 1）纸面亮度比纸白曲面暗多少，平滑后补回来。只补暗、不压亮，
 * 只在离边 maxBand 以内起作用（前 60% 全量，后 40% 线性减到 0），最多 maxGain 倍。
 */
fun shadowGain1D(
    L: Plane, W: Plane, axis: Int, maxBand: Double = 0.18, maxGain: Float = 1.6f, sigmaFraction: Double = 0.008,
): FloatArray {
    val w = L.width
    val h = L.height
    val n = if (axis == 0) w else h
    val m = if (axis == 0) h else w
    val level = FloatArray(n)
    val has = BooleanArray(n)
    val step = max(1, m / 400)
    val tmp = FloatArray((m + step - 1) / step)
    for (a in 0 until n) {
        var bufSize = 0
        var total = 0
        var b = 0
        while (b < m) {
            val i = if (axis == 0) b * w + a else a * w + b
            val r = L.data[i] / max(1f, W.data[i])
            total += 1
            if (r >= 0.55f) { tmp[bufSize] = r; bufSize += 1 }
            b += step
        }
        if (bufSize >= total / 4) {
            level[a] = percentile(tmp.copyOf(bufSize), 0.9f)
            has[a] = true
        }
    }
    // 插值补空
    val filled = FloatArray(n) { 1f }
    var anyKnown = false
    for (a in 0 until n) if (has[a]) { anyKnown = true; break }
    if (!anyKnown) return filled
    // 每个位置左右最近的有值位置
    val lo = IntArray(n) { -1 }
    val hi = IntArray(n) { -1 }
    var last = -1
    for (a in 0 until n) { if (has[a]) last = a; lo[a] = if (has[a]) -1 else last }
    last = -1
    for (a in n - 1 downTo 0) { if (has[a]) last = a; hi[a] = if (has[a]) -1 else last }
    for (a in 0 until n) {
        if (has[a]) { filled[a] = level[a]; continue }
        val l = lo[a]
        val r = hi[a]
        if (l >= 0 && r >= 0) {
            val t = (a - l).toFloat() / (r - l).toFloat()
            filled[a] = level[l] * (1f - t) + level[r] * t
        } else if (l >= 0) filled[a] = level[l]
        else if (r >= 0) filled[a] = level[r]
    }
    val sm = gaussianBlur(Plane(n, 1, filled), max(1.0, sigmaFraction * n.toDouble()).toFloat()).data
    val mid = sm.copyOfRange(n / 4, max(n / 4 + 1, 3 * n / 4))
    val ref = percentile(mid, 0.5f)
    val gain = FloatArray(n) { 1f }
    val band = maxBand * n.toDouble()
    for (a in 0 until n) {
        val edge = min(a, n - 1 - a).toDouble()
        if (edge >= band) continue
        val wgt = if (edge < 0.6 * band) 1f else ((band - edge) / (0.4 * band)).toFloat()
        val g = min(maxGain, max(1f, ref / max(0.05f, sm[a])))
        gain[a] = 1f + (g - 1f) * wgt
    }
    return gain
}

class TrimParams {
    var analysisLong = 600
    /** 普通边最多裁页面的 15%，书沟边 24%。 */
    var band = 0.15
    var gutterBand = 0.24
    /** 一条线上“不是本页”的像素占比 ≥ 这个就算背景线。 */
    var notPageFrac = 0.4
    /** 邻页谷：谷外纸面亮度比谷底高 ≥ valleyRise × 纸白，谷底比纸白暗 ≥ valleyDepth × 纸白。 */
    var valleyRise: Float = 0.06f
    var valleyDepth: Float = 0.05f
    /** 画格线外至少留页宽（高）1% 的白边；找不到画格线时邻页谷最多裁 6%。 */
    var keepMargin = 0.01
    var noFrameLimit = 0.06
    /** 白边先验：白边上一条线里纸像素的最低占比。 */
    var marginPaperFrac = 0.6
}

class TrimResult {
    /** 上右下左，占页面高（上下）或宽（左右）的比例。 */
    val insets = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
    /** 背景 / 邻页谷 / 白边外 / 空。 */
    val reasons = arrayOf("", "", "", "")
    /** 想裁的越过了画格线，退回。 */
    val guarded = booleanArrayOf(false, false, false, false)
    val frameDepth: Array<Double?> = arrayOfNulls(4)
}

/**
 * 展平后二次裁边。page 是转正、未增强的页面；notPage 是分析图尺寸（长边 analysisLong）的“不是本页”掩膜，可为 null；
 * gutterSide 是转正后书沟在哪条边（0–3），-1 不知道。
 */
fun trimFlattened(page: RGBImage, notPage: BooleanArray?, gutterSide: Int, params: TrimParams = TrimParams()): TrimResult {
    val (w, h) = fitLongSide(page.width, page.height, params.analysisLong)
    val L = areaResize(page.luma(), w, h)
    val centralL = FloatList()
    run {
        var y = h / 4
        while (y < 3 * h / 4) {
            var x = w / 4
            while (x < 3 * w / 4) { centralL.add(L.data[y * w + x]); x += 2 }
            y += 2
        }
    }
    val P = percentile(centralL.toArray(), 0.9f)
    val np = if (notPage != null && notPage.size == w * h) notPage else BooleanArray(w * h)
    val ink = BooleanArray(w * h) { L.data[it] < 0.5f * P && !np[it] }
    val res = TrimResult()
    for (side in 0 until 4) {
        val vertical = side % 2 == 1
        val along = if (vertical) h else w
        val depthN = if (vertical) w else h
        // 书沟不知道（直线法、没切书缝）时左右两边都按书沟边找邻页谷
        val isGutter = side == gutterSide || (gutterSide < 0 && side % 2 == 1)
        val bandPx = max(2, ((if (isGutter) params.gutterBand else params.band) * depthN.toDouble()).toInt())
        val a0 = (0.05 * along.toDouble()).toInt()
        val a1 = max(a0 + 1, (0.95 * along.toDouble()).toInt())
        // 1. 背景
        fun frac(d: Int): Double {
            var c = 0
            for (a in a0 until a1) if (np[sideIndex(side, a, d, w, h)]) c += 1
            return c.toDouble() / (a1 - a0).toDouble()
        }
        var bgInset = 0
        while (bgInset < bandPx && (frac(bgInset) >= params.notPageFrac ||
                (bgInset + 1 < bandPx && frac(bgInset + 1) >= params.notPageFrac))) bgInset += 1
        // 2. 邻页谷（只看书沟边）：每条线中间 80% 的亮度第 85 百分位，平滑后找谷
        var valley = -1
        if (isGutter && bgInset + 3 < bandPx) {
            val q = FloatArray(bandPx)
            for (d in 0 until bandPx) {
                val v = FloatList()
                var a = (0.1 * along.toDouble()).toInt()
                val aEnd = (0.9 * along.toDouble()).toInt()
                while (a < aEnd) { v.add(L.data[sideIndex(side, a, d, w, h)]); a += 2 }
                q[d] = percentile(v.toArray(), 0.85f)
            }
            val r = max(2, (0.01 * depthN.toDouble()).toInt())
            val qs = q.copyOf()
            for (d in 0 until bandPx) {
                var s = 0f
                var c = 0f
                for (k in max(0, d - r)..min(bandPx - 1, d + r)) { s += q[k]; c += 1f }
                qs[d] = s / c
            }
            // 搜索区间 [bgInset+2, bandPx−r) 为空时不找
            if (bgInset + 2 < bandPx - r) {
                var dmin = bgInset + 2
                for (d in (bgInset + 2) until (bandPx - r)) if (qs[d] < qs[dmin]) dmin = d
                var outside = qs[bgInset]
                for (k in bgInset..dmin) if (qs[k] > outside) outside = qs[k]
                if (dmin < bandPx - r - 1 && outside - qs[dmin] >= params.valleyRise * P && P - qs[dmin] >= params.valleyDepth * P) {
                    valley = dmin
                }
            }
        }
        // 3. 画格线护栏：从背景线以内找最外画格线
        val prof = outerFrameProfile(ink, w, h, side, bgInset, (0.35 * depthN.toDouble()).toInt())
        val found = FloatList()
        for (a in a0 until a1) if (prof[a] >= 0) found.add(prof[a].toFloat())
        var frameD = -1
        if (found.size.toDouble() >= 0.4 * (a1 - a0).toDouble()) {
            frameD = percentile(found.toArray(), 0.25f).toInt()
            res.frameDepth[side] = frameD.toDouble() / depthN.toDouble()
        }
        val keep = ceil(params.keepMargin * depthN.toDouble()).toInt()
        var inset = bgInset
        if (frameD >= 0 && inset > frameD - keep) { inset = max(0, frameD - keep); res.guarded[side] = true }
        // 找不到画格线（出血画或没认出来）时，背景线最多裁 noFrameLimit
        val noFrameMax = (params.noFrameLimit * depthN.toDouble()).toInt()
        if (frameD < 0 && inset > noFrameMax) { inset = noFrameMax; res.guarded[side] = true }
        if (inset > 0) res.reasons[side] = "背景"
        // 4. 白边先验：这边找得到画格线时，从画格线外 keep 处往外走，白边上一条线 ≥ 60% 是纸；走到第一条不是白边的线就是页边
        if (frameD >= 0 && frameD - keep > inset && frameD.toDouble() <= 0.12 * depthN.toDouble()) {
            val thr = (if (isGutter) 0.6f else 0.75f) * P
            fun isPaper(d: Int): Boolean {
                var paper = 0
                for (a in a0 until a1) {
                    val i = sideIndex(side, a, d, w, h)
                    if (L.data[i] >= thr && !np[i]) paper += 1
                }
                return paper.toDouble() >= params.marginPaperFrac * (a1 - a0).toDouble()
            }
            val start = frameD - keep
            if (isPaper(start - 1)) {
                var d = start
                while (d > inset && isPaper(d - 1)) d -= 1
                if (d > inset && (start - d).toDouble() >= 0.01 * depthN.toDouble()) { inset = d; res.reasons[side] = "白边外" }
            }
        }
        if (valley >= 0 && valley > inset) {
            // 谷要在本页画格线之外：谷以内（往页中）找最外画格线，谷和它之间要有 ≥ 1.5% 的白边
            val inner = outerFrameProfile(ink, w, h, side, valley, (0.4 * depthN.toDouble()).toInt())
            val fi = FloatList()
            for (a in a0 until a1) if (inner[a] >= 0) fi.add(inner[a].toFloat())
            val innerD = if (fi.size.toDouble() >= 0.4 * (a1 - a0).toDouble()) percentile(fi.toArray(), 0.25f).toInt() else -1
            val ok = if (innerD >= 0) (innerD - valley).toDouble() >= 0.015 * depthN.toDouble()
            else valley.toDouble() <= params.noFrameLimit * depthN.toDouble()
            if (ok) { inset = valley; res.reasons[side] = "邻页谷" } else res.guarded[side] = true
        }
        res.insets[side] = inset.toDouble() / depthN.toDouble()
    }
    return res
}

class FingerResult {
    /** 填掉的块数。 */
    var filled = 0
    /** 有贴边肤色块压进画格线以内。 */
    var coversContent = false
    /** 没填掉的贴边肤色块面积 / 裁后页面面积。 */
    var residualFraction = 0.0
    /** 扩散补平的块数。 */
    var inpainted = 0
    /** 块里有墨、没填的块数。 */
    var skippedInk = 0
    /** 压到画面的贴边肤色块总面积（补平的、保留的都算）/ 页面。 */
    var contentArea = 0.0
}

/** 裁后页面在裁前页面里的位置和大小（比例）。 */
class CropFraction(val x: Double, val y: Double, val w: Double, val h: Double) {
    companion object { val FULL = CropFraction(0.0, 0.0, 1.0, 1.0) }
}

/** 纸色：页面亮度第 85 百分位以上像素的 RGB 中位数（每 7 个取一个定 p85，每 5 个取一个取像素）；没有像素时三个中位数都是 0。 */
internal fun medianPaper(page: RGBImage): Triple<Float, Float, Float> {
    val L = page.luma()
    val p85 = percentile(everyNthFloat(L.data, 7), 0.85f)
    val rs = FloatList()
    val gs = FloatList()
    val bs = FloatList()
    var i = 0
    while (i < L.data.size) {
        if (L.data[i] >= p85) { rs.add(page.r.data[i]); gs.add(page.g.data[i]); bs.add(page.b.data[i]) }
        i += 5
    }
    return Triple(percentile(rs.toArray(), 0.5f), percentile(gs.toArray(), 0.5f), percentile(bs.toArray(), 0.5f))
}

internal fun everyNthFloat(data: FloatArray, step: Int): FloatArray {
    val n = (data.size + step - 1) / step
    return FloatArray(n) { data[it * step] }
}

/**
 * 手指：裁边前页面的肤色投影（skinW×skinH，长边 analysisLong）里，贴着裁后页面边（1% 以内）、面积 ≥ 页面 0.05% 的连通块。
 * 整块都在最外画格线以外（白边上）的，用纸色填掉；压进画格线以内的：面积 ≤ inpaintMax 的扩散补平，更大的保留并返回 coversContent。
 * page 原地修改；fillLog（skinW×skinH）原地记下填过的格子。frameDepth：裁前页面四边画格线离边的比例（上右下左），null 按 noFrameDepth。
 */
fun fillFingers(
    page: RGBImage, skinFull: BooleanArray, skinW: Int, skinH: Int,
    cropFraction: CropFraction, frameDepth: Array<Double?>,
    inpaintMax: Double = 0.0, noFrameDepth: Double = 0.04, maxInkFrac: Double? = null, fillLog: BooleanArray,
): FingerResult {
    val c = cropFraction
    // 墨图（掩膜尺寸）：比 ±5 格内最亮处暗 40%、且那处够亮
    var inkMap: BooleanArray? = null
    if (maxInkFrac != null) {
        val L = areaResize(page.luma(), skinW, skinH).data
        val m1 = L.copyOf()
        val m2 = L.copyOf()
        for (y in 0 until skinH) for (x in 0 until skinW) {
            var m = 0f
            for (k in max(0, x - 5)..min(skinW - 1, x + 5)) m = max(m, L[y * skinW + k])
            m1[y * skinW + x] = m
        }
        for (y in 0 until skinH) for (x in 0 until skinW) {
            var m = 0f
            for (k in max(0, y - 5)..min(skinH - 1, y + 5)) m = max(m, m1[k * skinW + x])
            m2[y * skinW + x] = m
        }
        val P = percentile(everyNthFloat(L, 3), 0.9f)
        inkMap = BooleanArray(L.size) { L[it] < 0.6f * m2[it] && m2[it] > 0.5f * P }
    }
    val res = FingerResult()
    val m = ByteArray(skinFull.size) { if (skinFull[it]) 1 else 0 }
    val labels = labelComponents(m, skinW, skinH)
    val lab = labels.lab
    val sizes = labels.sizes
    if (sizes.isEmpty()) return res
    val fd = DoubleArray(4) { frameDepth[it] ?: noFrameDepth }
    val cx0 = c.x
    val cx1 = c.x + c.w
    val cy0 = c.y
    val cy1 = c.y + c.h
    val tol = 0.01
    val touches = BooleanArray(sizes.size)
    val contentPx = IntArray(sizes.size)
    for (y in 0 until skinH) {
        for (x in 0 until skinW) {
            val l = lab[y * skinW + x]
            if (l < 0) continue
            val fx = (x.toDouble() + 0.5) / skinW.toDouble()
            val fy = (y.toDouble() + 0.5) / skinH.toDouble()
            if (fx < cx0 || fx > cx1 || fy < cy0 || fy > cy1) continue
            if (fx - cx0 < tol || cx1 - fx < tol || fy - cy0 < tol || cy1 - fy < tol) touches[l] = true
            if (fx > fd[3] && fx < 1 - fd[1] && fy > fd[0] && fy < 1 - fd[2]) contentPx[l] += 1
        }
    }
    val minArea = (0.0005 * (skinW * skinH).toDouble()).toInt()
    val fill = ByteArray(skinW * skinH)
    var any = false
    val inpaintComps = ArrayList<Int>()
    for (l in sizes.indices) {
        if (!(touches[l] && sizes[l] >= minArea)) continue
        // 压进画格线以内的部分 ≥ 页面 0.1% 才算压到画面
        val content = contentPx[l].toDouble() >= 0.001 * (skinW * skinH).toDouble() * c.w * c.h
        val areaFrac = sizes[l].toDouble() / ((skinW * skinH).toDouble() * c.w * c.h)
        if (content) res.contentArea += areaFrac
        if (content) {
            // 压到画面、面积 ≤ inpaintMax（页面 1%）的边上指尖，扩散补平；更大的保留、出提示
            if (areaFrac <= inpaintMax) { inpaintComps.add(l); res.inpainted += 1; continue }
            res.coversContent = true
            res.residualFraction += areaFrac
            continue
        }
        // 块里画格线以外那部分有墨（比当地纸白暗 40%）超过 maxInkFrac 就不填
        if (maxInkFrac != null && inkMap != null) {
            var n = 0
            var ink = 0
            for (y in 0 until skinH) for (x in 0 until skinW) {
                if (lab[y * skinW + x] != l) continue
                val fx = (x.toDouble() + 0.5) / skinW.toDouble()
                val fy = (y.toDouble() + 0.5) / skinH.toDouble()
                if (fx > fd[3] && fx < 1 - fd[1] && fy > fd[0] && fy < 1 - fd[2]) continue
                n += 1
                if (inkMap[y * skinW + x]) ink += 1
            }
            if (n > 0 && ink.toDouble() > maxInkFrac * n.toDouble()) { res.skippedInk += 1; continue }
        }
        res.filled += 1
        any = true
        for (i in 0 until skinW * skinH) if (lab[i] == l) fill[i] = 1
    }
    // 扩散补平的块：掩膜放大到页面分辨率（膨胀 1 格），推拉补平
    if (inpaintComps.isNotEmpty()) {
        val im = ByteArray(skinW * skinH)
        for (i in 0 until skinW * skinH) if (lab[i] >= 0 && inpaintComps.contains(lab[i])) im[i] = 1
        val dm = dilateMask(im, skinW, skinH, 1)
        for (i in 0 until skinW * skinH) if (dm[i].toInt() != 0) fillLog[i] = true
        val W = page.width
        val H = page.height
        val full = BooleanArray(W * H)
        for (y in 0 until H) {
            val my = min(skinH - 1, max(0, ((c.y + (y.toDouble() + 0.5) / H.toDouble() * c.h) * skinH.toDouble()).toInt()))
            for (x in 0 until W) {
                val mx = min(skinW - 1, max(0, ((c.x + (x.toDouble() + 0.5) / W.toDouble() * c.w) * skinW.toDouble()).toInt()))
                full[y * W + x] = dm[my * skinW + mx].toInt() != 0
            }
        }
        inpaintPushPull(page, full)
    }
    if (!any) return res
    val fm = dilateMask(fill, skinW, skinH, 1).copyOf()
    // 只填画格线以外（白边上）的像素，块里伸进画格的部分不填
    for (y in 0 until skinH) for (x in 0 until skinW) {
        if (fm[y * skinW + x].toInt() == 0) continue
        val fx = (x.toDouble() + 0.5) / skinW.toDouble()
        val fy = (y.toDouble() + 0.5) / skinH.toDouble()
        if (fx > fd[3] && fx < 1 - fd[1] && fy > fd[0] && fy < 1 - fd[2]) fm[y * skinW + x] = 0
    }
    for (i in 0 until skinW * skinH) if (fm[i].toInt() != 0) fillLog[i] = true
    // 纸色（此时，补平之后的页面；没有“空返回”保护）
    val (pr, pg, pb) = medianPaper(page)
    // 软边：掩膜 σ=1 格高斯模糊后双线性取 α
    val soft = gaussianBlur(Plane(skinW, skinH, FloatArray(fm.size) { if (fm[it].toInt() != 0) 1f else 0f }), 1f)
    val W = page.width
    val H = page.height
    for (y in 0 until H) {
        val fy = ((cy0 + (y.toDouble() + 0.5) / H.toDouble() * c.h) * skinH.toDouble()).toFloat()
        for (x in 0 until W) {
            val fx = ((cx0 + (x.toDouble() + 0.5) / W.toDouble() * c.w) * skinW.toDouble()).toFloat()
            val a = min(1f, 2f * soft.sample(fx, fy))
            if (a > 0.01f) {
                val k = y * W + x
                page.r.data[k] = page.r.data[k] * (1f - a) + pr * a
                page.g.data[k] = page.g.data[k] * (1f - a) + pg * a
                page.b.data[k] = page.b.data[k] * (1f - a) + pb * a
            }
        }
    }
    return res
}

/** 掩膜（maskW×maskH，覆盖整页）为真的像素填纸色（页面亮度第 85 百分位以上像素的 RGB 中位数）。没有候选像素就什么也不做。 */
fun fillMaskPaper(page: RGBImage, mask: BooleanArray, maskW: Int, maskH: Int) {
    val L = page.luma()
    val p85 = percentile(everyNthFloat(L.data, 7), 0.85f)
    var any = false
    var i = 0
    while (i < L.data.size) { if (L.data[i] >= p85) { any = true; break }; i += 5 }
    if (!any) return
    val (pr, pg, pb) = medianPaper(page)
    val W = page.width
    val H = page.height
    for (y in 0 until H) {
        val my = min(maskH - 1, y * maskH / H)
        for (x in 0 until W) {
            if (!mask[my * maskW + min(maskW - 1, x * maskW / W)]) continue
            val k = y * W + x
            page.r.data[k] = pr; page.g.data[k] = pg; page.b.data[k] = pb
        }
    }
}

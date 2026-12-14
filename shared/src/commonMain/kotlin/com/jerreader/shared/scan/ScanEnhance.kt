// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第二段）—— 光照均衡、去黄、色调曲线、锐化、裁边、判灰度。
// 对应 Swift: ScanEnhance.swift。像素运算全 Float（字面量一律写 0.5f 这种形式），裁边比例用 Double。

package com.jerreader.shared.scan

import kotlin.math.max
import kotlin.math.min

class EnhanceParams {
    var grid = 48
    var inkFraction: Float = 0.55f
    var targetWhite: Float = 245f
    var neutralizePaper = true
    var sharpenAmount: Float = 0.5f
    var sharpenSigma: Float = 1.0f
    var trimFraction = 0.006
    /** 书沟一维增益：纸白曲面跟不上的边缘暗带，按列（行）再补一次。 */
    var shadowGain1D = true
}

class EnhanceInfo {
    /** 处理前纸白（候选纸面像素亮度的 75 分位）。 */
    var paperLevel: Float = 0f
    /** 纸白曲面最暗/最亮。 */
    var shadingRange: Float = 0f
    var blackPoint: Float = 0f
    var isGray = false
    var colorFraction: Float = 0f
}

private val NEIGHBORS = arrayOf(
    intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1),
    intArrayOf(-1, -1), intArrayOf(1, 1), intArrayOf(-1, 1), intArrayOf(1, -1),
)

/** 纸白曲面（和图同尺寸的亮度平面）和全页纸白（所有格候选的第 75 百分位）。 */
fun estimatePaperWhite(L: Plane, params: EnhanceParams = EnhanceParams()): Pair<Plane, Float> {
    val w = L.width
    val h = L.height
    val cell = max(4, max(w, h) / params.grid)
    val gw = (w + cell - 1) / cell
    val gh = (h + cell - 1) / cell
    val cand = FloatArray(gw * gh)
    for (gy in 0 until gh) {
        for (gx in 0 until gw) {
            val hist = IntArray(256)
            var n = 0
            for (y in (gy * cell) until min(h, (gy + 1) * cell)) {
                for (x in (gx * cell) until min(w, (gx + 1) * cell)) {
                    hist[max(0f, min(255f, L.data[y * w + x])).toInt()] += 1
                    n += 1
                }
            }
            val target = (n.toFloat() * 0.9f).toInt()
            var acc = 0
            var v = 255
            for (b in 0 until 256) {
                acc += hist[b]
                if (acc > target) { v = b; break }
            }
            cand[gy * gw + gx] = v.toFloat()
        }
    }
    val global = percentile(cand, 0.75f)
    var valid = BooleanArray(cand.size) { cand[it] >= params.inkFraction * global }
    var grid = cand.copyOf()
    // 扩散填补无效格：反复取有效邻格平均，最多 gw+gh 轮（Jacobi 式：读上一轮、写新数组）
    for (iter in 0 until (gw + gh)) {
        var changed = false
        val next = grid.copyOf()
        val nextValid = valid.copyOf()
        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                if (valid[gy * gw + gx]) continue
                var s = 0f
                var c = 0f
                for (d in NEIGHBORS) {
                    val x = gx + d[0]
                    val y = gy + d[1]
                    if (x < 0 || y < 0 || x >= gw || y >= gh || !valid[y * gw + x]) continue
                    s += grid[y * gw + x]
                    c += 1f
                }
                if (c > 0f) { next[gy * gw + gx] = s / c; nextValid[gy * gw + gx] = true; changed = true }
            }
        }
        grid = next
        valid = nextValid
        if (!changed) break
    }
    for (i in grid.indices) if (!valid[i]) grid[i] = global
    // 3×3 中值
    val med = grid.copyOf()
    val v9 = FloatArray(9)
    for (gy in 0 until gh) {
        for (gx in 0 until gw) {
            var k = 0
            for (dy in -1..1) for (dx in -1..1) {
                val x = min(gw - 1, max(0, gx + dx))
                val y = min(gh - 1, max(0, gy + dy))
                v9[k] = grid[y * gw + x]; k += 1
            }
            v9.sort()
            med[gy * gw + gx] = v9[4]
        }
    }
    val smooth = gaussianBlur(Plane(gw, gh, med), 1.2f)
    // 双线性放大（格子中心对齐）
    val out = FloatArray(w * h)
    val cellF = cell.toFloat()
    for (y in 0 until h) {
        val fy = (y.toFloat() + 0.5f) / cellF
        for (x in 0 until w) {
            out[y * w + x] = max(1f, smooth.sample((x.toFloat() + 0.5f) / cellF, fy))
        }
    }
    return Pair(Plane(w, h, out), global)
}

/** 取 data 里每隔 step 个（从 0 起）的元素。 */
private fun everyNth(data: FloatArray, step: Int): FloatArray {
    val n = (data.size + step - 1) / step
    return FloatArray(n) { data[it * step] }
}

/** 完整增强：返回处理后的图（RGB 或灰度三通道相同）和信息。输入不改。 */
fun enhancePage(img: RGBImage, params: EnhanceParams = EnhanceParams()): Pair<RGBImage, EnhanceInfo> {
    val info = EnhanceInfo()
    val w = img.width
    val h = img.height
    val n = w * h
    val L = img.luma()
    val (W, global) = estimatePaperWhite(L, params)
    info.paperLevel = global
    val wsub = everyNth(W.data, 7)
    val wmin = percentile(wsub, 0.02f)
    val wmax = percentile(wsub, 0.98f)
    info.shadingRange = wmin / max(1f, wmax)
    val r = img.r.data.copyOf()
    val g = img.g.data.copyOf()
    val b = img.b.data.copyOf()
    var colG = FloatArray(w) { 1f }
    var rowG = FloatArray(h) { 1f }
    if (params.shadowGain1D) {
        colG = shadowGain1D(L, W, 0)
        rowG = shadowGain1D(L, W, 1)
    }
    for (i in 0 until n) {
        val k = params.targetWhite / W.data[i] * colG[i % w] * rowG[i / w]
        r[i] *= k; g[i] *= k; b[i] *= k
    }
    // 去黄：纸面像素（归一后亮度 ∈ [225, 270]，每 3 个取一个）的 RGB 中位数
    if (params.neutralizePaper) {
        val pr = FloatList()
        val pg = FloatList()
        val pb = FloatList()
        var i = 0
        while (i < n) {
            val l = 0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i]
            if (l >= 225f && l <= 270f) { pr.add(r[i]); pg.add(g[i]); pb.add(b[i]) }
            i += 3
        }
        if (pr.size > 200) {
            val mr = percentile(pr.toArray(), 0.5f)
            val mg = percentile(pg.toArray(), 0.5f)
            val mb = percentile(pb.toArray(), 0.5f)
            val ml = 0.299f * mr + 0.587f * mg + 0.114f * mb
            val kr = ml / max(1f, mr)
            val kg = ml / max(1f, mg)
            val kb = ml / max(1f, mb)
            for (j in 0 until n) { r[j] *= kr; g[j] *= kg; b[j] *= kb }
        }
    }
    // 判灰度
    var colorful = 0
    var strong = 0
    var j = 0
    while (j < n) {
        val mx = max(r[j], max(g[j], b[j]))
        val mn = min(r[j], min(g[j], b[j]))
        if (mx - mn > 28f && (mx - mn) / max(1f, mx) > 0.15f) colorful += 1
        if (mx - mn > 60f && (mx - mn) / max(1f, mx) > 0.35f) strong += 1
        j += 2
    }
    info.colorFraction = colorful.toFloat() / max(1, n / 2).toFloat()
    val strongFraction = strong.toFloat() / max(1, n / 2).toFloat()
    info.isGray = info.colorFraction < 0.01f || (info.colorFraction < 0.15f && strongFraction < 0.002f)
    // 色调曲线
    val lum = FloatArray(n) { 0.299f * r[it] + 0.587f * g[it] + 0.114f * b[it] }
    val bp = min(60f, percentile255(everyNth(lum, 5), 0.005f))
    info.blackPoint = bp
    val wp = params.targetWhite
    fun curve(v: Float): Float {
        val t = max(0f, min(1.08f, (v - bp) / (wp - bp)))
        if (t >= 1f) return 255f
        // 线性和 smoothstep 各半：中间调基本线性，两端略压
        val s = t * t * (3f - 2f * t)
        return 255f * (0.5f * t + 0.5f * s)
    }
    val lut = FloatArray(300) { curve(it.toFloat()) }
    fun applyLUT(v: Float): Float {
        val x = max(0f, min(298.999f, v))
        val i0 = x.toInt()
        val a = x - i0.toFloat()
        return lut[i0] * (1f - a) + lut[i0 + 1] * a
    }
    if (info.isGray) {
        for (i in 0 until n) { val v = applyLUT(lum[i]); r[i] = v; g[i] = v; b[i] = v }
    } else {
        // 按亮度算增益，三通道同乘，保色
        for (i in 0 until n) {
            val l = max(1f, lum[i])
            val k = applyLUT(l) / l
            r[i] *= k; g[i] *= k; b[i] *= k
        }
    }
    // 锐化（亮度上的反锐化掩模）
    if (params.sharpenAmount > 0f) {
        val l2 = FloatArray(n) { 0.299f * r[it] + 0.587f * g[it] + 0.114f * b[it] }
        val bl = gaussianBlur(Plane(w, h, l2), params.sharpenSigma)
        for (i in 0 until n) {
            val d = params.sharpenAmount * (l2[i] - bl.data[i])
            r[i] = max(0f, min(255f, r[i] + d)); g[i] = max(0f, min(255f, g[i] + d)); b[i] = max(0f, min(255f, b[i] + d))
        }
    } else {
        for (i in 0 until n) { r[i] = max(0f, min(255f, r[i])); g[i] = max(0f, min(255f, g[i])); b[i] = max(0f, min(255f, b[i])) }
    }
    var out = RGBImage(Plane(w, h, r), Plane(w, h, g), Plane(w, h, b))
    // 裁边
    val tx = roundAway(w.toDouble() * params.trimFraction).toInt()
    val ty = roundAway(h.toDouble() * params.trimFraction).toInt()
    if (tx > 0 || ty > 0) out = out.map { crop(it, tx, ty, w - 2 * tx, h - 2 * ty) }
    return Pair(out, info)
}

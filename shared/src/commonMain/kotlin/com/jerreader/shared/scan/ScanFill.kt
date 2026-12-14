// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第二段）—— 边带填白（白行取证）、平滑填色、扩散补平。
// 对应 Swift: ScanFill.swift。pointInPolygon、componentsOutside 在 ScanMask.kt（第一段已写），这里不重复。
//
// 原则：UVDoc 只管页内形变，输出四周边带里凡不是内容的像素都填纸白，只填不裁，尺寸不变。
// 去手指不接任何补画模型：压画面 ≤ 页面 1% 的小指尖用 inpaintPushPull（推拉扩散）补平，更大的保留并提示重拍（见 ScanTrim.kt fillFingers）。

package com.jerreader.shared.scan

import kotlin.math.max
import kotlin.math.min

class JunkFillParams {
    var analysisLong = 600
    /** 白行判定段（离边的比例）。 */
    var whiteFrom = 0.10
    var whiteTo = 0.25
    var whiteFrac = 0.9
    /** 纸 = 亮度 ≥ 0.8 × 纸白。 */
    var paperRel: Float = 0.8f
    /** 垃圾 = 簇剖面 < 0.7 × 该簇纸白。 */
    var junkRel: Float = 0.7f
    /** 只看最外 12%。 */
    var band = 0.12
    /** 每簇容许的摆动（分析图像素）。 */
    var wobble = 2
    /** 第 9 轮关掉（1_000_000 = 关）：页厚线和真外框在白行证据上分不开。 */
    var frameAsJunkClusters = 1_000_000
    var normalize = true
    var frameAsJunkMaxDepth = 0.04
    /** 每簇内沿从 J 往里最多走多少（页面深度比例）；0 = 只填到 J+1 附近。 */
    var edgeWalk = 0.0
}

/** 填白线：沿边位置 t∈[0,1] → 深度比例 a + b·t。 */
class JunkLine(val a: Double, val b: Double)

class JunkFillResult {
    /** 每条边（上右下左）填白边界；null = 这条边没动。 */
    val lines: Array<JunkLine?> = arrayOfNulls(4)
    /** 每条边的白行（列）簇数。 */
    val clusters = intArrayOf(0, 0, 0, 0)
    /** 这条边证据够（≥ 2 簇、分在两半）。 */
    val evidence = booleanArrayOf(false, false, false, false)
    /** 检出的“外框”其实贯通所有白行簇，按垃圾条算。 */
    val frameWasJunk = booleanArrayOf(false, false, false, false)
}

/** 白行取证：返回每条边的填白线（分析图上量，比例表示）。page 是转正、未增强的页面，不改。 */
fun junkStripEvidence(
    page: RGBImage,
    frameDepth: Array<Double?> = arrayOf(null, null, null, null),
    frameAsJunkAllowed: BooleanArray = booleanArrayOf(true, true, true, true),
    params: JunkFillParams = JunkFillParams(),
): JunkFillResult {
    val (w, h) = fitLongSide(page.width, page.height, params.analysisLong)
    val Lp = areaResize(page.luma(), w, h)
    val L = Plane(w, h, Lp.data.copyOf())
    // 按当地纸白归一（±6% 长边的最大值再模糊），取证前去掉阴影
    if (params.normalize) {
        val r = max(3, (0.06 * max(w, h).toDouble()).toInt())
        val m1 = L.data.copyOf()
        val m2 = L.data.copyOf()
        for (y in 0 until h) for (x in 0 until w) {
            var m = 0f
            for (k in max(0, x - r)..min(w - 1, x + r)) m = max(m, L.data[y * w + k])
            m1[y * w + x] = m
        }
        for (y in 0 until h) for (x in 0 until w) {
            var m = 0f
            for (k in max(0, y - r)..min(h - 1, y + r)) m = max(m, m1[k * w + x])
            m2[y * w + x] = m
        }
        val bg = gaussianBlur(Plane(w, h, m2), r.toFloat() / 2f)
        var gmax = bg.data[0]
        for (v in bg.data) if (v > gmax) gmax = v
        for (i in L.data.indices) L.data[i] = L.data[i] / max(1e-3f, bg.data[i]) * gmax
    }
    val central = FloatList()
    run {
        var y = h / 4
        while (y < 3 * h / 4) {
            var x = w / 4
            while (x < 3 * w / 4) { central.add(L.data[y * w + x]); x += 2 }
            y += 2
        }
    }
    val P = percentile(central.toArray(), 0.9f)
    val res = JunkFillResult()
    for (side in 0 until 4) {
        val vertical = side % 2 == 1
        val along = if (vertical) h else w
        val depthN = if (vertical) w else h
        val d0 = (params.whiteFrom * depthN.toDouble()).toInt()
        val d1 = max(d0 + 1, (params.whiteTo * depthN.toDouble()).toInt())
        val bandN = max(3, (params.band * depthN.toDouble()).toInt())
        // 白行
        val white = BooleanArray(along)
        for (a in 0 until along) {
            var c = 0
            for (d in d0 until d1) if (L.data[sideIndex(side, a, d, w, h)] >= params.paperRel * P) c += 1
            white[a] = c.toDouble() >= params.whiteFrac * (d1 - d0).toDouble()
        }
        // 成簇：簇里只存白行下标，间隙里的不白行不存
        val clusters = ArrayList<IntArray>()
        var cur = ArrayList<Int>()
        var gap = 0
        for (a in 0 until along) {
            if (white[a]) { cur.add(a); gap = 0 }
            else if (cur.isNotEmpty()) {
                gap += 1
                if (gap > 2) {
                    if (cur.size >= 2) clusters.add(cur.toIntArray())
                    cur = ArrayList()
                    gap = 0
                }
            }
        }
        if (cur.size >= 2) clusters.add(cur.toIntArray())
        res.clusters[side] = clusters.size
        if (clusters.size < 2) continue
        val centers = DoubleArray(clusters.size) { k ->
            var s = 0
            for (v in clusters[k]) s += v
            s.toDouble() / clusters[k].size.toDouble() / along.toDouble()
        }
        if (!(centers.any { it < 0.5 } && centers.any { it >= 0.5 })) continue
        // 每簇的中位剖面和自己的纸白
        val profs = ArrayList<FloatArray>()
        val levels = FloatArray(clusters.size)
        for ((ci, c) in clusters.withIndex()) {
            val prof = FloatArray(bandN)
            for (d in 0 until bandN) {
                prof[d] = percentile(FloatArray(c.size) { L.data[sideIndex(side, c[it], d, w, h)] }, 0.5f)
            }
            val lv = FloatList()
            for (a in c) {
                var d = d0
                while (d < d1) { lv.add(L.data[sideIndex(side, a, d, w, h)]); d += 2 }
            }
            profs.add(prof)
            levels[ci] = percentile(lv.toArray(), 0.5f)
        }
        res.evidence[side] = true
        // 所有簇都不白的最靠里位置（每簇容许 ±wobble 像素摆动）；画格线护栏：只在外框线以外找
        val fdSide = frameDepth[side]
        var limit = if (fdSide != null) min(bandN, ((fdSide - 0.003) * depthN.toDouble()).toInt()) else bandN
        val wob = params.wobble
        // 这条“外框”要是穿过 ≥ frameAsJunkClusters 个白行簇、每簇都暗，就当垃圾条
        if (limit < bandN && frameAsJunkAllowed[side] && clusters.size >= params.frameAsJunkClusters &&
            fdSide != null && fdSide <= params.frameAsJunkMaxDepth) {
            val fd = min(bandN - 1, (fdSide * depthN.toDouble()).toInt())
            var all = true
            for (k in profs.indices) {
                var dk = false
                for (e in max(0, fd - wob)..min(bandN - 1, fd + wob)) {
                    if (profs[k][e] < params.junkRel * levels[k]) { dk = true; break }
                }
                if (!dk) { all = false; break }
            }
            if (all) { limit = bandN; res.frameWasJunk[side] = true }
        }
        var J = -1
        for (d in 0 until max(0, limit)) {
            var all = true
            for (k in profs.indices) {
                var dk = false
                for (e in max(0, d - wob)..min(bandN - 1, d + wob)) {
                    if (profs[k][e] < params.junkRel * levels[k]) { dk = true; break }
                }
                if (!dk) { all = false; break }
            }
            if (all) J = d
        }
        if (J < 0) continue
        // 每簇内沿
        val edges = ArrayList<Double>()
        val edgeCenters = ArrayList<Double>()
        for (k in profs.indices) {
            var e = J
            for (q in J..min(bandN - 1, J + wob)) if (profs[k][q] < params.junkRel * levels[k]) e = q
            val cap = min(bandN, min(max(limit, J + 1), J + 1 + (params.edgeWalk * depthN.toDouble()).toInt()))
            if (e > J + wob) e = J
            while (e + 1 < cap && profs[k][e + 1] < params.paperRel * levels[k]) e += 1
            edges.add((e + 1).toDouble() / depthN.toDouble())
            edgeCenters.add(centers[k])
        }
        var line: JunkLine
        if (edges.size >= 5) {
            val n = edges.size.toDouble()
            var sx = 0.0
            var sy = 0.0
            for (v in edgeCenters) sx += v
            for (v in edges) sy += v
            val mx = sx / n
            val my = sy / n
            var sxy = 0.0
            var sxx = 0.0
            for (i in edges.indices) {
                sxy += (edgeCenters[i] - mx) * (edges[i] - my)
                sxx += (edgeCenters[i] - mx) * (edgeCenters[i] - mx)
            }
            val b = if (sxx > 1e-9) sxy / sxx else 0.0
            line = JunkLine(my - b * mx, b)
        } else {
            line = JunkLine(edges.sorted()[edges.size / 2], 0.0)
        }
        // 上限：不超过最外 band
        val cap = params.band
        line = JunkLine(min(line.a, cap), max(-cap, min(cap, line.b)))
        res.lines[side] = line
    }
    return res
}

/** 按填白线把边带填成纸色（1.5 像素软过渡），页面原地修改，返回填了的像素掩膜（页面全分辨率）。 */
fun applyJunkFill(page: RGBImage, lines: Array<JunkLine?>, paper: Triple<Float, Float, Float>): BooleanArray {
    val W = page.width
    val H = page.height
    val filled = BooleanArray(W * H)
    for (y in 0 until H) {
        for (x in 0 until W) {
            var alpha = 0f
            for (side in 0 until 4) {
                val l = lines[side] ?: continue
                val vertical = side % 2 == 1
                val t = if (vertical) (y.toDouble() + 0.5) / H.toDouble() else (x.toDouble() + 0.5) / W.toDouble()
                val depthPx = if (vertical) W.toDouble() else H.toDouble()
                val lim = max(0.0, l.a + l.b * t) * depthPx
                val d = when (side) {
                    0 -> y.toDouble() + 0.5
                    1 -> (W - x).toDouble() - 0.5
                    2 -> (H - y).toDouble() - 0.5
                    else -> x.toDouble() + 0.5
                }
                // lim 以内 α=1，lim..lim+1.5 线性过渡
                val a = max(0.0, min(1.0, (lim + 1.5 - d) / 1.5)).toFloat()
                alpha = max(alpha, a)
            }
            if (alpha > 0f) {
                val k = y * W + x
                page.r.data[k] = page.r.data[k] * (1f - alpha) + paper.first * alpha
                page.g.data[k] = page.g.data[k] * (1f - alpha) + paper.second * alpha
                page.b.data[k] = page.b.data[k] * (1f - alpha) + paper.third * alpha
                if (alpha >= 0.5f) filled[k] = true
            }
        }
    }
    return filled
}

/** 纸色：页面亮度第 85 百分位以上像素的 RGB 中位数；没有像素返回 (245, 245, 245)。 */
fun paperColor(page: RGBImage): Triple<Float, Float, Float> {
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
    if (rs.size == 0) return Triple(245f, 245f, 245f)
    return Triple(percentile(rs.toArray(), 0.5f), percentile(gs.toArray(), 0.5f), percentile(bs.toArray(), 0.5f))
}

private class PPLevel(val v: FloatArray, val wt: FloatArray, val w: Int, val h: Int)

/**
 * 扩散补平（多尺度推拉）：mask 为真的像素按周围已知像素平滑补上，页面原地修改。只在掩膜外接框外扩 8 像素的范围里做。
 * 拉：逐级 2×2 合并，值 = Σ(权·值)/Σ权，权 = min(1, Σ权)；推：从最粗一级往回，未知部分 = 本级权·本级值 + (1−权)·上一级双线性放大。
 */
fun inpaintPushPull(page: RGBImage, mask: BooleanArray) {
    val W = page.width
    val H = page.height
    var x0 = W
    var y0 = H
    var x1 = -1
    var y1 = -1
    for (y in 0 until H) for (x in 0 until W) {
        if (mask[y * W + x]) { x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y) }
    }
    if (x1 < 0) return
    x0 = max(0, x0 - 8); y0 = max(0, y0 - 8); x1 = min(W - 1, x1 + 8); y1 = min(H - 1, y1 + 8)
    val bw = x1 - x0 + 1
    val bh = y1 - y0 + 1
    for (ch in 0 until 3) {
        val plane = when (ch) { 0 -> page.r.data; 1 -> page.g.data; else -> page.b.data }
        val levels = ArrayList<PPLevel>()
        val v0 = FloatArray(bw * bh)
        val wt0 = FloatArray(bw * bh)
        for (y in 0 until bh) for (x in 0 until bw) {
            val k = (y + y0) * W + (x + x0)
            val known = !mask[k]
            v0[y * bw + x] = if (known) plane[k] else 0f
            wt0[y * bw + x] = if (known) 1f else 0f
        }
        levels.add(PPLevel(v0, wt0, bw, bh))
        while (levels.last().w > 1 || levels.last().h > 1) {
            val p = levels.last()
            val nw = max(1, (p.w + 1) / 2)
            val nh = max(1, (p.h + 1) / 2)
            val nv = FloatArray(nw * nh)
            val nwt = FloatArray(nw * nh)
            for (y in 0 until nh) for (x in 0 until nw) {
                var sv = 0f
                var sw = 0f
                for (dy in 0 until 2) for (dx in 0 until 2) {
                    val xx = 2 * x + dx
                    val yy = 2 * y + dy
                    if (xx < p.w && yy < p.h) { val i = yy * p.w + xx; sv += p.v[i] * p.wt[i]; sw += p.wt[i] }
                }
                nv[y * nw + x] = if (sw > 0f) sv / sw else 0f
                nwt[y * nw + x] = min(1f, sw)
            }
            levels.add(PPLevel(nv, nwt, nw, nh))
        }
        for (k in levels.size - 2 downTo 0) {
            val c = levels[k + 1]
            val p = levels[k]
            for (y in 0 until p.h) for (x in 0 until p.w) {
                val i = y * p.w + x
                if (p.wt[i] >= 1f) continue
                // 上一级双线性（像素中心对齐）
                val fx = min((c.w - 1).toFloat(), max(0f, (x.toFloat() + 0.5f) / 2f - 0.5f))
                val fy = min((c.h - 1).toFloat(), max(0f, (y.toFloat() + 0.5f) / 2f - 0.5f))
                val ix = fx.toInt()
                val iy = fy.toInt()
                val ax = fx - ix.toFloat()
                val ay = fy - iy.toFloat()
                val ix1 = min(c.w - 1, ix + 1)
                val iy1 = min(c.h - 1, iy + 1)
                val up = (c.v[iy * c.w + ix] * (1f - ax) + c.v[iy * c.w + ix1] * ax) * (1f - ay) +
                    (c.v[iy1 * c.w + ix] * (1f - ax) + c.v[iy1 * c.w + ix1] * ax) * ay
                p.v[i] = p.wt[i] * p.v[i] + (1f - p.wt[i]) * up
                p.wt[i] = 1f
            }
        }
        val out = levels[0].v
        for (y in 0 until bh) for (x in 0 until bw) {
            val k = (y + y0) * W + (x + x0)
            if (!mask[k]) continue
            plane[k] = out[y * bw + x]
        }
    }
}

/** 按掩膜（maskW×maskH，覆盖整页）软边填纸色：掩膜 σ=1 格高斯模糊后双线性取 α，×2。页面原地修改。 */
fun fillMaskSoft(page: RGBImage, mask: BooleanArray, maskW: Int, maskH: Int, paper: Triple<Float, Float, Float>) {
    val soft = gaussianBlur(Plane(maskW, maskH, FloatArray(mask.size) { if (mask[it]) 1f else 0f }), 1f)
    val W = page.width
    val H = page.height
    for (y in 0 until H) {
        val fy = ((y.toDouble() + 0.5) / H.toDouble() * maskH.toDouble()).toFloat()
        for (x in 0 until W) {
            val a = min(1f, 2f * soft.sample(((x.toDouble() + 0.5) / W.toDouble() * maskW.toDouble()).toFloat(), fy))
            if (a > 0.01f) {
                val k = y * W + x
                page.r.data[k] = page.r.data[k] * (1f - a) + paper.first * a
                page.g.data[k] = page.g.data[k] * (1f - a) + paper.second * a
                page.b.data[k] = page.b.data[k] * (1f - a) + paper.third * a
            }
        }
    }
}

/**
 * 书沟折线几何夹（默认关）：输出页（分析图 outW×outH）上，来源点落在本地检出四边形书沟边外侧、超出 tol（工作图像素）的格子。
 * quadGutter：四边形上书沟那条边的序号（corners[g] → corners[g+1]）；pageSide：它在转正页面上是哪条边（上右下左）。
 */
fun gutterClipMask(
    map: PageMap, quad: Quad, quadGutter: Int, pageSide: Int, outW: Int, outH: Int,
    tol: Double, band: Double = 0.12, frameDepth: Double? = null,
): BooleanArray {
    val c = quad.corners
    val a = c[quadGutter]
    val b = c[(quadGutter + 1) % 4]
    val cx = c.sumOf { it.x } / 4
    val cy = c.sumOf { it.y } / 4
    val nx0 = -(b.y - a.y)
    val ny0 = b.x - a.x
    val len = max(1e-9, kotlin.math.sqrt(nx0 * nx0 + ny0 * ny0))
    var nx = nx0 / len
    var ny = ny0 / len
    if ((cx - a.x) * nx + (cy - a.y) * ny > 0) { nx = -nx; ny = -ny }     // 法向朝外
    val lim = min(band, if (frameDepth != null) frameDepth - 0.003 else band)
    val m = BooleanArray(outW * outH)
    for (y in 0 until outH) for (x in 0 until outW) {
        val u = (x.toDouble() + 0.5) / outW.toDouble()
        val v = (y.toDouble() + 0.5) / outH.toDouble()
        val depth = when (pageSide) { 0 -> v; 1 -> 1 - u; 2 -> 1 - v; else -> u }
        if (!(depth < lim)) continue
        val p = map.point(u, v)
        if ((p.x - a.x) * nx + (p.y - a.y) * ny > tol) m[y * outW + x] = true
    }
    return m
}


/** 掩膜（0 / 非 0）里和图像边框 4 邻接连通的部分（输出 0/1）。 */
fun borderConnected(mask: ByteArray, w: Int, h: Int): ByteArray {
    val out = ByteArray(w * h)
    var stack = IntArray(max(16, 2 * (w + h)))
    var sp = 0
    fun push(i: Int) {
        if (sp == stack.size) stack = stack.copyOf(stack.size * 2)
        stack[sp++] = i
    }
    for (x in 0 until w) { push(x); push((h - 1) * w + x) }
    for (y in 0 until h) { push(y * w); push(y * w + w - 1) }
    while (sp > 0) {
        val i = stack[--sp]
        if (mask[i].toInt() == 0 || out[i].toInt() != 0) continue
        out[i] = 1
        val x = i % w
        val y = i / w
        if (x > 0) push(i - 1)
        if (x < w - 1) push(i + 1)
        if (y > 0) push(i - w)
        if (y < h - 1) push(i + w)
    }
    return out
}

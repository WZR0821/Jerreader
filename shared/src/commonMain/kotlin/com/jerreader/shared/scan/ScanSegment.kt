// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第一段）—— 按区域分出页面（主路径）。
// 对应 Swift: ScanSegment.swift。
//
// 前景 = 不和画面边框连通的背景以外的一切（去掉手指，取最大连通块）；切书缝（最多两刀）；
// 主块轮廓取凸包，在凸包顶点里找面积最大的四边形当初始四角；轮廓点按最近的边分组，稳健拟合直线和二次曲线。
// 坐标都在分析图（长边 480）上，最后交给工作图上的精修（ScanDetect.kt 的 detectPage）。

package com.jerreader.shared.scan

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

class RegionResult(
    /** 分析图坐标，照片方位 tl,tr,br,bl（初始四角）。 */
    val quad: Quad,
    /** 主块掩膜（0/1）。 */
    val mask: ByteArray,
    /** 切掉的书缝线。 */
    val cuts: List<Line>,
    /** 四边是否贴画面边框（top,right,bottom,left）。 */
    val borders: List<Boolean>,
    /** 哪条边是切出来的书缝（0 上 1 右 2 下 3 左，照片方位），-1 没有。 */
    val gutterSide: Int,
    val foregroundFraction: Double,
)

class Labels(val lab: IntArray, val sizes: IntArray)

/** 4 连通标记，块号按栅格扫描首个像素先后；不在掩膜里的像素是 -1。显式栈，不递归。 */
fun labelComponents(m: ByteArray, w: Int, h: Int): Labels {
    val lab = IntArray(w * h) { -1 }
    val sizes = ArrayList<Int>()
    val stack = IntArray(w * h)
    for (i in 0 until (w * h)) {
        if (m[i].toInt() == 0 || lab[i] >= 0) continue
        val id = sizes.size
        var n = 0
        var sp = 0
        lab[i] = id
        stack[sp++] = i
        while (sp > 0) {
            val j = stack[--sp]
            n += 1
            val x = j % w
            val y = j / w
            if (x > 0 && m[j - 1].toInt() != 0 && lab[j - 1] < 0) { lab[j - 1] = id; stack[sp++] = j - 1 }
            if (x < w - 1 && m[j + 1].toInt() != 0 && lab[j + 1] < 0) { lab[j + 1] = id; stack[sp++] = j + 1 }
            if (y > 0 && m[j - w].toInt() != 0 && lab[j - w] < 0) { lab[j - w] = id; stack[sp++] = j - w }
            if (y < h - 1 && m[j + w].toInt() != 0 && lab[j + w] < 0) { lab[j + w] = id; stack[sp++] = j + w }
        }
        sizes.add(n)
    }
    return Labels(lab, sizes.toIntArray())
}

/** 最大连通块（并列取先出现的）；没有任何块时原样返回 m。 */
fun largestComponent(m: ByteArray, w: Int, h: Int): ByteArray {
    val l = labelComponents(m, w, h)
    if (l.sizes.isEmpty()) return m
    var best = 0
    for (i in 1 until l.sizes.size) if (l.sizes[best] < l.sizes[i]) best = i
    return ByteArray(w * h) { if (l.lab[it] == best) 1 else 0 }
}

/** 凸包（Andrew 单调链），不含共线点（弹出条件 cross ≤ 0）。 */
fun convexHull(pts: List<Pt>): List<Pt> {
    val p = pts.sortedWith(Comparator { a, b -> if (a.x != b.x) a.x.compareTo(b.x) else a.y.compareTo(b.y) })
    if (p.size < 3) return p
    val lower = ArrayList<Pt>()
    val upper = ArrayList<Pt>()
    for (q in p) {
        while (lower.size >= 2 && cross(lower[lower.size - 1] - lower[lower.size - 2], q - lower[lower.size - 2]) <= 0) lower.removeAt(lower.size - 1)
        lower.add(q)
    }
    for (q in p.asReversed()) {
        while (upper.size >= 2 && cross(upper[upper.size - 1] - upper[upper.size - 2], q - upper[upper.size - 2]) <= 0) upper.removeAt(upper.size - 1)
        upper.add(q)
    }
    return lower.dropLast(1) + upper.dropLast(1)
}

/** 凸包顶点里面积最大的四边形（顶点 > 48 个时按周长等距抽到 48 个）；严格 > 取先出现的。 */
fun maxAreaQuad(hull: List<Pt>): List<Pt>? {
    var hv = hull
    if (hv.size < 4) return null
    if (hv.size > 48) {
        val per = ArrayList<Double>()
        per.add(0.0)
        for (i in hv.indices) per.add(per.last() + hv[i].dist(hv[(i + 1) % hv.size]))
        val total = per.last()
        val out = ArrayList<Pt>()
        var k = 0
        for (s in 0 until 48) {
            val target = total * s.toDouble() / 48
            while (k + 1 < per.size - 1 && per[k + 1] <= target) k += 1
            out.add(hv[k])
        }
        hv = out
    }
    val n = hv.size
    fun area(a: Pt, b: Pt, c: Pt, d: Pt): Double = abs(cross(a, b) + cross(b, c) + cross(c, d) + cross(d, a)) / 2
    var best = 0.0
    var bi0 = 0
    var bi1 = 1
    var bi2 = 2
    var bi3 = 3
    for (i in 0 until n) {
        for (j in (i + 1) until n) {
            for (k in (j + 1) until n) {
                for (l in (k + 1) until n) {
                    val a = area(hv[i], hv[j], hv[k], hv[l])
                    if (a > best) { best = a; bi0 = i; bi1 = j; bi2 = k; bi3 = l }
                }
            }
        }
    }
    return listOf(hv[bi0], hv[bi1], hv[bi2], hv[bi3])
}

/** 线把掩膜分成两侧，返回（+ 侧像素数，− 侧像素数）；signedDistance ≥ 0 算 + 侧。 */
fun splitCounts(m: ByteArray, w: Int, h: Int, l: Line): Pair<Int, Int> {
    var p = 0
    var n = 0
    for (y in 0 until h) {
        for (x in 0 until w) {
            if (m[y * w + x].toInt() == 0) continue
            if (l.signedDistance(Pt(x.toDouble() + 0.5, y.toDouble() + 0.5)) >= 0) p += 1 else n += 1
        }
    }
    return Pair(p, n)
}

/** 前景轮廓点：掩膜内、4 邻域有掩膜外的像素（画面边上的像素也算，另标 onBorder；nearSkin = 5×5 内有肤色）。 */
class BoundaryPoint(val p: Pt, val onBorder: Boolean, val nearSkin: Boolean)

fun boundaryPoints(m: ByteArray, w: Int, h: Int, skin: (Int, Int) -> Boolean): List<BoundaryPoint> {
    val out = ArrayList<BoundaryPoint>()
    for (y in 0 until h) {
        for (x in 0 until w) {
            if (m[y * w + x].toInt() == 0) continue
            val border = x == 0 || y == 0 || x == w - 1 || y == h - 1
            var edge = border
            if (!edge) {
                edge = m[y * w + x - 1].toInt() == 0 || m[y * w + x + 1].toInt() == 0 ||
                    m[(y - 1) * w + x].toInt() == 0 || m[(y + 1) * w + x].toInt() == 0
            }
            if (!edge) continue
            var ns = false
            for (dy in -2..2) for (dx in -2..2) if (skin(x + dx, y + dy)) ns = true
            out.add(BoundaryPoint(Pt(x.toDouble() + 0.5, y.toDouble() + 0.5), border, ns))
        }
    }
    return out
}

/**
 * 书缝判定。返回（得分，保留 + 侧？），得分 0 表示不切。条件（以代码为准）：
 * 线和前景主方向之一夹角 ≤ 15°；切下较小一侧占前景 ≥ 2% 且 ≤ 25%；沿线（前景内）每 2 像素一点，
 * 法向 ±3 偏移里取 distance 最大值 ≥ 30 或暗谷 ≥ 18 算有边；参与点数 ≥ 15；支持率 ≥ 0.65；
 * 切下的那块贴画面边框的像素数 ≥ 0.3·span；线两端至少一端有 endKink 且（kink 数 + 贴边端点数）≥ 2。
 */
fun gutterScore(l: Line, m: ByteArray, w: Int, h: Int, f: FeatureMaps, axes: List<Pt>, params: DetectorParams): Pair<Double, Boolean> {
    val dir = l.direction
    val c15 = cos(15.0 * PI / 180)
    if (!axes.any { abs(dot(it, dir)) >= c15 }) return Pair(0.0, true)
    val (pc, nc) = splitCounts(m, w, h, l)
    val total = pc + nc
    if (total == 0) return Pair(0.0, true)
    val small = min(pc, nc)
    if (small.toDouble() < 0.02 * total.toDouble() || small.toDouble() > 0.25 * total.toDouble()) return Pair(0.0, true)
    val keepPlus = pc >= nc
    val o = Pt(l.nx, l.ny) * l.rho
    val diag = (w + h).toDouble()
    var sup = 0
    var cnt = 0
    var sMin = Double.MAX_VALUE
    var sMax = -Double.MAX_VALUE
    var s = -diag
    val pr = params.probe.toDouble()
    val n = Pt(l.nx, l.ny)
    while (s <= diag) {
        val q = o + dir * s
        val xi = q.x.toInt()
        val yi = q.y.toInt()
        if (xi >= 0 && yi >= 0 && xi < w && yi < h && m[yi * w + xi].toInt() != 0) {
            sMin = min(sMin, s)
            sMax = max(sMax, s)
        }
        s += 2
        if (xi < 2 || yi < 2 || xi >= w - 2 || yi >= h - 2 || m[yi * w + xi].toInt() == 0) continue
        var best = 0f
        var valley = 0f
        for (off in -3..3) {
            val qq = q + n * off.toDouble()
            val qi = qq + n * pr
            val qo = qq - n * pr
            if (qi.x < 1 || qo.x < 1 || qi.y < 1 || qo.y < 1 || qi.x > w.toDouble() - 1 || qo.x > w.toDouble() - 1 ||
                qi.y > h.toDouble() - 1 || qo.y > h.toDouble() - 1) continue
            val fi = f.feature(qi.x.toFloat(), qi.y.toFloat())
            val fo = f.feature(qo.x.toFloat(), qo.y.toFloat())
            best = max(best, FeatureMaps.distance(fi, fo))
            valley = max(valley, min(fi.a, fo.a) - f.L.sample(qq.x.toFloat(), qq.y.toFloat()))
        }
        cnt += 1
        if (best >= params.supportThreshold || valley >= params.valleyThreshold) sup += 1
    }
    if (cnt < 15) return Pair(0.0, keepPlus)
    val support = sup.toDouble() / cnt.toDouble()
    if (support < 0.65) return Pair(0.0, keepPlus)
    val span = sMax - sMin
    var borderTouch = 0
    for (x in 0 until w) {
        for (y in intArrayOf(0, h - 1)) {
            if (m[y * w + x].toInt() != 0 && ((l.signedDistance(Pt(x.toDouble() + 0.5, y.toDouble() + 0.5)) >= 0) != keepPlus)) borderTouch += 1
        }
    }
    for (y in 0 until h) {
        for (x in intArrayOf(0, w - 1)) {
            if (m[y * w + x].toInt() != 0 && ((l.signedDistance(Pt(x.toDouble() + 0.5, y.toDouble() + 0.5)) >= 0) != keepPlus)) borderTouch += 1
        }
    }
    if (borderTouch.toDouble() < 0.3 * span) return Pair(0.0, keepPlus)
    var kinks = 0
    var borderEnds = 0
    for (endS in doubleArrayOf(sMin, sMax)) {
        val e = o + dir * endS
        if (e.x < 3 || e.y < 3 || e.x > w.toDouble() - 3 || e.y > h.toDouble() - 3) { borderEnds += 1; continue }
        if (endKink(e, l, keepPlus, m, w, h, span)) kinks += 1
    }
    if (kinks == 0 || kinks + borderEnds < 2) return Pair(0.0, keepPlus)
    val shapeBonus = 1 - small.toDouble() / total.toDouble()
    return Pair(support * (0.7 + 0.3 * shapeBonus), keepPlus)
}

/**
 * 线的一端 e 处，前景轮廓在线两侧是否“拐”：各取离线 3%–18% 跨度、离端点 18% 跨度以内的轮廓点
 * （保留一侧 ≥ 5 点、另一侧 ≥ 4 点）做 robustFitLine(c: 2)，两条线夹角 > 12°，
 * 或另一侧点到主侧直线的中位距离 > max(4, 3% 跨度) 算拐。
 */
fun endKink(e: Pt, l: Line, keepPlus: Boolean, m: ByteArray, w: Int, h: Int, span: Double): Boolean {
    val r = 0.18 * span
    val mainPts = ArrayList<Pt>()
    val otherPts = ArrayList<Pt>()
    val x0 = max(1, (e.x - r).toInt())
    val x1 = min(w - 2, (e.x + r).toInt())
    val y0 = max(1, (e.y - r).toInt())
    val y1 = min(h - 2, (e.y + r).toInt())
    if (x1 <= x0 || y1 <= y0) return false
    for (y in y0..y1) {
        for (x in x0..x1) {
            if (m[y * w + x].toInt() == 0) continue
            if (!(m[y * w + x - 1].toInt() == 0 || m[y * w + x + 1].toInt() == 0 || m[(y - 1) * w + x].toInt() == 0 || m[(y + 1) * w + x].toInt() == 0)) continue
            val p = Pt(x.toDouble() + 0.5, y.toDouble() + 0.5)
            if (p.dist(e) > r) continue
            val sd = l.signedDistance(p)
            if (abs(sd) < 0.03 * span || abs(sd) > r) continue
            if ((sd >= 0) == keepPlus) mainPts.add(p) else otherPts.add(p)
        }
    }
    if (mainPts.size < 5 || otherPts.size < 4) return false
    val ml = robustFitLine(mainPts, 2.0)?.line ?: return false
    val ol = robustFitLine(otherPts, 2.0)?.line ?: return false
    if (ml.angle(ol) > 12 * PI / 180) return true
    val dev = percentile(FloatArray(otherPts.size) { abs(ml.signedDistance(otherPts[it])).toFloat() }, 0.5f)
    return dev.toDouble() > max(4.0, 0.03 * span)
}

fun regionDetect(f: FeatureMaps, bg: BackgroundModel, params: DetectorParams): RegionResult? {
    if (!bg.hasBackground) return null
    val w = f.width
    val h = f.height
    var fg = ByteArray(w * h)
    for (y in 0 until h) for (x in 0 until w) {
        fg[y * w + x] = if (bg.mask[y * w + x].toInt() == 0 && !f.isSkin(x, y)) 1 else 0
    }
    fg = largestComponent(fg, w, h)
    var fgCount = 0
    for (v in fg) fgCount += v.toInt()
    if (fgCount.toDouble() < 0.12 * (w * h).toDouble()) return null
    // 切书缝（最多两刀）
    val cands = houghLines(f, bg, params)
    val cuts = ArrayList<Line>()
    for (round in 0 until 2) {
        val hull = convexHull(boundaryPoints(fg, w, h) { _, _ -> false }.map { it.p })
        val q0 = maxAreaQuad(hull) ?: break
        val qo = orderClockwise(q0)
        val axes = (0 until 4).map { k ->
            val d = qo[(k + 1) % 4] - qo[k]
            d * (1 / d.length)
        }
        var bestScore = 0.0
        var bestLine: Line? = null
        var bestKeep = true
        for (c in cands) {
            if (cuts.any { it.angle(c.line) < 0.05 && abs(it.rho - c.line.rho) < 6 }) continue
            val (sc, keepPlus) = gutterScore(c.line, fg, w, h, f, axes, params)
            if (sc > bestScore) { bestScore = sc; bestLine = c.line; bestKeep = keepPlus }
        }
        val l = bestLine ?: break
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (fg[y * w + x].toInt() == 0) continue
                val sd = l.signedDistance(Pt(x.toDouble() + 0.5, y.toDouble() + 0.5))
                if ((sd >= 0) != bestKeep) fg[y * w + x] = 0
            }
        }
        fg = largestComponent(fg, w, h)
        cuts.add(l)
    }
    // 初始四角：凸包的最大面积四边形
    val bps = boundaryPoints(fg, w, h) { x, y -> x >= 0 && y >= 0 && x < w && y < h && f.isSkin(x, y) }
    val hull = convexHull(bps.map { it.p })
    val corners4 = maxAreaQuad(hull) ?: return null
    val ordered = orderClockwise(corners4)
    val q = Quad(ordered)
    // 每条边是否贴画面边框：边的两端都在边框 3 像素内且在同一条边框上
    val W = w.toDouble()
    val H = h.toDouble()
    val borders = ArrayList<Boolean>()
    for (k in 0 until 4) {
        val a = q.corners[k]
        val b = q.corners[(k + 1) % 4]
        val t = 3.0
        borders.add((a.x < t && b.x < t) || (a.y < t && b.y < t) || (a.x > W - t && b.x > W - t) || (a.y > H - t && b.y > H - t))
    }
    // 书缝边：和第一刀平行（< 10°）且两端离这条线最近的边
    var gutterSide = -1
    if (cuts.isNotEmpty()) {
        val cut = cuts[0]
        var bestD = Double.MAX_VALUE
        for (k in 0 until 4) {
            val a = q.corners[k]
            val b = q.corners[(k + 1) % 4]
            if (Line.through(a, b).angle(cut) > 10 * PI / 180) continue
            val d = abs(cut.signedDistance(a)) + abs(cut.signedDistance(b))
            if (d < bestD) { bestD = d; gutterSide = k }
        }
        if (bestD > 0.1 * (w + h).toDouble()) gutterSide = -1
    }
    return RegionResult(q, fg, cuts, borders, gutterSide, fgCount.toDouble() / (w * h).toDouble())
}

/** 用主块轮廓点拟合四边（分析图坐标）。返回四条边模型（top,right,bottom,left）。 */
fun fitRegionSides(r: RegionResult, f: FeatureMaps): List<SideModel> {
    val w = f.width
    val h = f.height
    val bps = boundaryPoints(r.mask, w, h) { x, y -> x >= 0 && y >= 0 && x < w && y < h && f.isSkin(x, y) }
    val c = r.quad.corners
    var sx = 0.0
    var sy = 0.0
    for (p in c) { sx += p.x; sy += p.y }
    val center = Pt(sx / 4, sy / 4)
    val groups = List(4) { ArrayList<Pt>() }
    for (bp in bps) {
        if (bp.onBorder || bp.nearSkin) continue
        var bestK = -1
        var bestD = Double.MAX_VALUE
        for (k in 0 until 4) {
            val d = distanceToSegment(bp.p, c[k], c[(k + 1) % 4])
            if (d < bestD) { bestD = d; bestK = k }
        }
        val a = c[bestK]
        val b = c[(bestK + 1) % 4]
        val L = a.dist(b)
        val t = dot(bp.p - a, b - a) / (L * L)
        if (t < 0.06 || t > 0.94) continue
        if (bestD > 0.08 * L) continue
        groups[bestK].add(bp.p)
    }
    val models = ArrayList<SideModel>()
    for (k in 0 until 4) {
        val a = c[k]
        val b = c[(k + 1) % 4]
        val d = b - a
        var n = Pt(-d.y, d.x) * (1 / d.length)
        if (dot(center - a, n) < 0) n = n * -1.0
        if (r.borders[k] || groups[k].size < 8) {
            models.add(SideModel(a, b, n, doubleArrayOf(0.0, 0.0), 0.0, false))
            continue
        }
        val pts = groups[k].map { Pair(0.0, it) }
        models.add(fitSide(pts, a, b, n, max(8, d.length.toInt()), true))
    }
    return models
}

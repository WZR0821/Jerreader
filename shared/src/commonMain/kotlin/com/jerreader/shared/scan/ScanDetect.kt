// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第一段）—— 分出页面：粗找（霍夫 + 背景模型）、精修、四角。
// 对应 Swift: ScanDetect.swift。区域法（主路径）在 ScanSegment.kt。
//
// 没有移植：refineSidePoints（Swift 里没有调用者）、debugScore（只用于评测）、DEBUG_BGK 调试输出。
// 浮点、取整、遍历顺序、并列规则一律照 Swift（KOTLIN-PORT 第 4 节）。

package com.jerreader.shared.scan

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class DetectorParams {
    var analysisLong = 480
    var edgeQuantile: Float = 0.85f       // 梯度前 15% 的像素才投票
    var voteSpreadDeg = 3                 // 每个点只投给法向 ±3° 的直线
    var linesPerGroup = 16
    var probe: Float = 3f                 // 分析图上边两侧取样距离（像素）
    var supportThreshold: Float = 30f     // 合成对比度 ≥ 它算“有边”
    var valleyThreshold: Float = 18f      // 比两侧都暗这么多算暗谷（书缝）
    var extensionFraction = 0.12
    var extensionWeight = 0.5
    var areaWeight = 0.35
    var borderUnknown = 0.2
    var refineSamples = 48
    var refineSearchFraction = 0.012      // 精修时法向搜索半径 / 工作图对角线（lines 路径；region 路径固定 0.008）
    var refineProbe: Float = 4f
}

/** 候选直线（分析图坐标）。border：-1 不是边框；0 上 1 右 2 下 3 左。 */
class CandidateLine(val line: Line, val votes: Float, val border: Int)

/** 一条边（照片方位命名 top/right/bottom/left）：折线、精修有效点比例、是否在画面边框上、是否弯边。 */
class SideFit(val curve: EdgeCurve, val support: Double, val border: Boolean, val curved: Boolean)

class PageDetection(
    /** 照片方位的四角：左上、右上、右下、左下（工作图像素；scanPhoto 之外的调用方要自己乘比例）。 */
    var quad: Quad,
    var top: SideFit,
    var right: SideFit,
    var bottom: SideFit,
    var left: SideFit,
    var score: Double,
    /** 粗找阶段四边形。 */
    var coarse: Quad,
    var sideScores: List<Double>,
    var extensionPenalty: Double,
    var candidates: List<Line> = emptyList(),
) {
    /** "region" 或 "lines"（没有背景时按直线打分）或 "user"（手动框，见 ScanManual.kt）。 */
    var method = "region"
    /** 书缝在哪条边（0 上 1 右 2 下 3 左，照片方位），-1 不知道。 */
    var gutterSide = -1
    /** 分析图尺寸、背景掩膜、主块掩膜（0/1 字节）。 */
    var analysisSize = Pair(0, 0)
    var bgMask = ByteArray(0)
    var mainMask = ByteArray(0)
    /** 肤色掩膜（分析图尺寸；背景本身是肤色时全 0）。 */
    var skinMask = ByteArray(0)

    /** 照片方位的页面映射：任一边点数 > 2 才走 CurvedQuadMap。 */
    fun pageMap(): PageMap? {
        val anyCurved = top.curve.points.size > 2 || bottom.curve.points.size > 2 || left.curve.points.size > 2 || right.curve.points.size > 2
        if (!anyCurved) return QuadMap.of(quad)
        return CurvedQuadMap.of(quad, top.curve, bottom.curve, left.curve, right.curve)
    }
}

// MARK: - 粗找：霍夫

private class Peak(val k: Int, val b: Int, val v: Float)

fun houghLines(f: FeatureMaps, bg: BackgroundModel, params: DetectorParams): List<CandidateLine> {
    val w = f.width
    val h = f.height
    val diag = ceil(sqrt((w * w + h * h).toDouble())).toInt()
    val nRho = 2 * diag + 1
    val acc = FloatArray(180 * nRho)
    val cosT = DoubleArray(180)
    val sinT = DoubleArray(180)
    for (k in 0 until 180) {
        cosT[k] = cos(k.toDouble() * PI / 180)
        sinT[k] = sin(k.toDouble() * PI / 180)
    }
    val thr = max(4f, percentile(f.mag.data, params.edgeQuantile))
    for (y in 3 until (h - 3)) {
        for (x in 3 until (w - 3)) {
            val m = f.mag[x, y]
            if (m < thr) continue
            val gxv = f.gx[x, y] / m
            val gyv = f.gy[x, y] / m
            val m1 = f.mag.sample(x.toFloat() + 0.5f + gxv, y.toFloat() + 0.5f + gyv)
            val m2 = f.mag.sample(x.toFloat() + 0.5f - gxv, y.toFloat() + 0.5f - gyv)
            if (m < m1 || m < m2) continue
            var phi = atan2(gyv.toDouble(), gxv.toDouble())
            if (phi < 0) phi += PI
            val k0 = roundAway(phi * 180 / PI).toInt() % 180
            var wgt = min(m, 25f)
            val pa = Pt(x.toDouble() + 0.5 + gxv.toDouble() * 5, y.toDouble() + 0.5 + gyv.toDouble() * 5)
            val pb = Pt(x.toDouble() + 0.5 - gxv.toDouble() * 5, y.toDouble() + 0.5 - gyv.toDouble() * 5)
            if (bg.bgAt(pa) != bg.bgAt(pb)) wgt *= 3f
            val px = x.toDouble() + 0.5
            val py = y.toDouble() + 0.5
            for (dk in -params.voteSpreadDeg..params.voteSpreadDeg) {
                val k = ((k0 + dk) % 180 + 180) % 180
                val rho = px * cosT[k] + py * sinT[k]
                val bin = roundAway(rho + diag.toDouble()).toInt()
                if (bin >= 0 && bin < nRho) acc[k * nRho + bin] += wgt
            }
        }
    }
    // 非极大抑制：±3°、±4 像素
    var maxV = Float.NEGATIVE_INFINITY
    for (v in acc) if (v > maxV) maxV = v
    if (acc.isEmpty()) maxV = 0f
    if (maxV <= 0f) return emptyList()
    val peaks = ArrayList<Peak>()
    for (k in 0 until 180) {
        for (b in 0 until nRho) {
            val v = acc[k * nRho + b]
            if (v < maxV * 0.08f) continue
            var isMax = true
            outer@ for (dk in -3..3) {
                for (db in -4..4) {
                    if (dk == 0 && db == 0) continue
                    var kk = k + dk
                    var bb = b + db
                    if (kk < 0) { kk += 180; bb = nRho - 1 - bb } else if (kk >= 180) { kk -= 180; bb = nRho - 1 - bb }
                    if (bb < 0 || bb >= nRho) continue
                    val o = acc[kk * nRho + bb]
                    if (o > v || (o == v && (dk < 0 || (dk == 0 && db < 0)))) { isMax = false; break@outer }
                }
            }
            if (isMax) peaks.add(Peak(k, b, v))
        }
    }
    // 票数降序；并列保持扫描顺序（稳定排序）。
    val sorted = peaks.sortedByDescending { it.v }
    val horiz = ArrayList<CandidateLine>()
    val vert = ArrayList<CandidateLine>()
    for (pk in sorted) {
        val line = Line.fromTheta(pk.k.toDouble() * PI / 180, (pk.b - diag).toDouble())
        val isH = pk.k >= 45 && pk.k < 135
        if (isH) {
            if (horiz.size < params.linesPerGroup) horiz.add(CandidateLine(line, pk.v, -1))
        } else if (vert.size < params.linesPerGroup) {
            vert.add(CandidateLine(line, pk.v, -1))
        }
        if (horiz.size >= params.linesPerGroup && vert.size >= params.linesPerGroup) break
    }
    return horiz + vert
}

// MARK: - 背景模型

class BgMode(val c: F4, val r: Float)

/**
 * 背景模型：从画面边框一圈（4%）里不像纸、不是手指的像素聚类（k-means，k=3，特征是 7×7 局部统计），
 * 占这一圈 12% 以上、且类内紧凑的类当背景。页面占满画面时没有背景类（modes 为空）。
 * 掩膜只认“像背景并且和画面边框连通”的像素。
 */
class BackgroundModel(f: FeatureMaps) {
    val modes = ArrayList<BgMode>()
    var paperL = 220f
    var paperY = 25f
    var paperA = 12f
    val hasBackground: Boolean get() = modes.isNotEmpty()
    /** 画面边框一圈里 ≥ 35% 是“肤色”：木桌一类的背景，不是手指。 */
    var skinBackground = false
    var mask = ByteArray(0)
    var width = 0
    var height = 0

    fun isBackground(ft: F4): Boolean {
        for (m in modes) if (FeatureMaps.bgDistance(ft, m.c) <= m.r) return true
        return false
    }

    fun bgAt(p: Pt): Boolean {
        if (mask.isEmpty()) return false
        val x = p.x.toInt()
        val y = p.y.toInt()
        if (x < 0 || y < 0 || x >= width || y >= height) return false
        return mask[y * width + x].toInt() != 0
    }

    private fun buildMask(f: FeatureMaps) {
        width = f.width
        height = f.height
        val w = width
        val h = height
        mask = ByteArray(w * h)
        if (modes.isEmpty()) return
        val like = BooleanArray(w * h)
        val skinOn = !skinBackground
        for (y in 0 until h) for (x in 0 until w) {
            like[y * w + x] = !(skinOn && f.isSkin(x, y)) && isBackground(f.bgFeature(x, y))
        }
        val queue = IntArray(w * h)
        var qn = 0
        for (x in 0 until w) for (y in intArrayOf(0, h - 1)) {
            if (like[y * w + x] && mask[y * w + x].toInt() == 0) { mask[y * w + x] = 1; queue[qn++] = y * w + x }
        }
        for (y in 0 until h) for (x in intArrayOf(0, w - 1)) {
            if (like[y * w + x] && mask[y * w + x].toInt() == 0) { mask[y * w + x] = 1; queue[qn++] = y * w + x }
        }
        var head = 0
        while (head < qn) {
            val i = queue[head]
            head += 1
            val x = i % w
            val y = i / w
            if (x - 1 >= 0) { val j = y * w + x - 1; if (like[j] && mask[j].toInt() == 0) { mask[j] = 1; queue[qn++] = j } }
            if (x + 1 < w) { val j = y * w + x + 1; if (like[j] && mask[j].toInt() == 0) { mask[j] = 1; queue[qn++] = j } }
            if (y - 1 >= 0) { val j = (y - 1) * w + x; if (like[j] && mask[j].toInt() == 0) { mask[j] = 1; queue[qn++] = j } }
            if (y + 1 < h) { val j = (y + 1) * w + x; if (like[j] && mask[j].toInt() == 0) { mask[j] = 1; queue[qn++] = j } }
        }
    }

    init {
        val w = f.width
        val h = f.height
        val lq = percentile255(f.L.data, 0.7f)
        val ls = FloatList()
        val ys = FloatList()
        val asL = FloatList()
        for (i in 0 until (w * h)) {
            if (f.T.data[i] < 3f && f.L.data[i] >= lq) {
                ls.add(f.L.data[i]); ys.add(f.Y.data[i]); asL.add(f.A.data[i])
            }
        }
        if (ls.size > 50) {
            paperL = percentile(ls.toArray(), 0.5f)
            paperY = percentile(ys.toArray(), 0.5f)
            paperA = percentile(asL.toArray(), 0.5f)
        }
        val band = max(4, (0.04 * min(w, h).toDouble()).toInt())
        val ring = ArrayList<F4>()
        var ringTotal = 0
        var ringSkin = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (!((x < band || y < band || x >= w - band || y >= h - band) && (x + y) % 2 == 0)) continue
                ringTotal += 1
                if (f.isSkin(x, y)) ringSkin += 1
            }
        }
        skinBackground = ringTotal > 0 && ringSkin.toDouble() >= 0.35 * ringTotal.toDouble()
        ringTotal = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (!(x < band || y < band || x >= w - band || y >= h - band)) continue
                if ((x + y) % 2 != 0) continue
                ringTotal += 1
                if (!skinBackground && f.isSkin(x, y)) continue
                val ft = f.bgFeature(x, y)
                // 像纸（亮、平、纸色）的不要
                val dPaper = abs(ft.a - paperL) + 2f * abs(ft.c - paperY) + 2f * abs(ft.d - paperA) + 1.2f * ft.b
                if (dPaper < 45f) continue
                ring.add(ft)
            }
        }
        if (ring.size < max(30, ringTotal / 10)) {
            buildMask(f)
        } else {
            val sortedL = FloatArray(ring.size) { ring[it].a }
            sortedL.sort()
            val centers = arrayOfNulls<F4>(3)
            val qs = doubleArrayOf(0.2, 0.5, 0.8)
            for (qi in 0 until 3) {
                val target = sortedL[((sortedL.size - 1).toDouble() * qs[qi]).toInt()]
                var best = ring[0]
                for (i in 1 until ring.size) {
                    if (abs(ring[i].a - target) < abs(best.a - target)) best = ring[i]
                }
                centers[qi] = best
            }
            val assign = IntArray(ring.size)
            for (iter in 0 until 10) {
                for (i in ring.indices) {
                    val ft = ring[i]
                    var bi = 0
                    var bd = Float.MAX_VALUE
                    for (k in 0 until 3) {
                        val d = FeatureMaps.bgDistance(ft, centers[k]!!)
                        if (d < bd) { bd = d; bi = k }
                    }
                    assign[i] = bi
                }
                for (k in 0 until 3) {
                    var a0 = 0f; var a1 = 0f; var a2 = 0f; var a3 = 0f
                    var n = 0f
                    for (i in ring.indices) {
                        if (assign[i] != k) continue
                        val ft = ring[i]
                        a0 += ft.a; a1 += ft.b; a2 += ft.c; a3 += ft.d
                        n += 1f
                    }
                    if (n > 0f) centers[k] = F4(a0 / n, a1 / n, a2 / n, a3 / n)
                }
            }
            for (k in 0 until 3) {
                val ds = FloatList()
                for (i in ring.indices) if (assign[i] == k) ds.add(FeatureMaps.bgDistance(ring[i], centers[k]!!))
                if (ds.size.toDouble() < 0.12 * ringTotal.toDouble()) continue
                val p80 = percentile(ds.toArray(), 0.8f)
                if (p80 > 55f) continue   // 类内太散：多半是画面，不是一块布
                val r = min(50f, max(20f, 1.2f * p80))
                val c = centers[k]!!
                val chroma = 2f * abs(c.c - paperY) + 2f * abs(c.d - paperA)
                if (chroma < 30f && c.a > 90f) continue   // 和纸同色调、偏亮：相邻页或画面
                modes.add(BgMode(c, r))
            }
            buildMask(f)
        }
    }
}

/** 简单的可增长 FloatArray（避免装箱）。 */
class FloatList(cap: Int = 16) {
    private var a = FloatArray(cap)
    var size = 0
        private set

    fun add(v: Float) {
        if (size == a.size) a = a.copyOf(max(16, a.size * 2))
        a[size++] = v
    }

    operator fun get(i: Int): Float = a[i]
    fun toArray(): FloatArray = a.copyOf(size)
}

// MARK: - 直线剖面

/**
 * 一条候选直线上逐点的情况（沿线每 2 像素一点，`while s <= hi { …; s += 2 }` 累加），前缀和。
 * 每点在法向 ±3 像素内找对比度最大的位置，再看两侧 8 像素处是不是背景。
 */
class LineProfile(
    val origin: Pt,
    val dir: Pt,
    val normal: Pt,
    val s0: Double,
    val step: Double,
    val sup: IntArray,
    val cnt: IntArray,
    val plusBg: IntArray,
    val plusValid: IntArray,
    val minusBg: IntArray,
    val minusValid: IntArray,
) {
    val count: Int get() = sup.size - 1

    fun index(s: Double): Int = max(0, min(count, roundAway((s - s0) / step).toInt()))
    fun param(p: Pt): Double = dot(p - origin, dir)
    fun diff(a: IntArray, sa: Double, sb: Double): Int = a[index(max(sa, sb))] - a[index(min(sa, sb))]
}

fun makeProfile(line: Line, f: FeatureMaps, bg: BackgroundModel, params: DetectorParams): LineProfile {
    val w = f.width.toDouble()
    val h = f.height.toDouble()
    val dir = line.direction
    val n = Pt(line.nx, line.ny)
    val origin = n * line.rho
    var lo = -Double.MAX_VALUE
    var hi = Double.MAX_VALUE
    fun clip(o: Double, d: Double, minV: Double, maxV: Double) {
        if (abs(d) < 1e-12) {
            if (o < minV || o > maxV) { lo = 1.0; hi = 0.0 }
            return
        }
        var a = (minV - o) / d
        var b = (maxV - o) / d
        if (a > b) { val t = a; a = b; b = t }
        lo = max(lo, a)
        hi = min(hi, b)
    }
    clip(origin.x, dir.x, 0.0, w)
    clip(origin.y, dir.y, 0.0, h)
    val step = 2.0
    val sup = ArrayList<Int>().apply { add(0) }
    val cnt = ArrayList<Int>().apply { add(0) }
    val pb = ArrayList<Int>().apply { add(0) }
    val pv = ArrayList<Int>().apply { add(0) }
    val mb = ArrayList<Int>().apply { add(0) }
    val mv = ArrayList<Int>().apply { add(0) }
    fun inside(q: Pt): Boolean = q.x > 1 && q.y > 1 && q.x < w - 1 && q.y < h - 1
    if (hi > lo) {
        val pr = params.probe.toDouble()
        var s = lo
        while (s <= hi) {
            val q = origin + dir * s
            var best = 0f
            var counted = false
            for (o in -3..3) {
                val qq = q + n * o.toDouble()
                val qi = qq + n * pr
                val qo = qq - n * pr
                if (!inside(qi) || !inside(qo)) continue
                if (f.isSkin(qi.x.toInt(), qi.y.toInt()) || f.isSkin(qo.x.toInt(), qo.y.toInt())) continue
                counted = true
                best = max(best, FeatureMaps.distance(f.feature(qi.x.toFloat(), qi.y.toFloat()), f.feature(qo.x.toFloat(), qo.y.toFloat())))
            }
            sup.add(sup.last() + (if (counted && best >= params.supportThreshold) 1 else 0))
            cnt.add(cnt.last() + (if (counted) 1 else 0))
            val qp = q + n * 8.0
            val qm = q - n * 8.0
            val vp = inside(qp)
            val vm = inside(qm)
            pv.add(pv.last() + (if (vp) 1 else 0))
            mv.add(mv.last() + (if (vm) 1 else 0))
            pb.add(pb.last() + (if (vp && bg.bgAt(qp)) 1 else 0))
            mb.add(mb.last() + (if (vm && bg.bgAt(qm)) 1 else 0))
            s += step
        }
    }
    return LineProfile(origin, dir, n, if (hi > lo) lo else 0.0, step,
        sup.toIntArray(), cnt.toIntArray(), pb.toIntArray(), pv.toIntArray(), mb.toIntArray(), mv.toIntArray())
}

class CoarseResult(
    /** 分析图坐标，照片方位 tl,tr,br,bl。 */
    val quad: Quad,
    /** top,right,bottom,left 是否画面边框。 */
    val borders: List<Boolean>,
    /** 哪条边按书缝计分（-1 没有）。 */
    val gutter: Int,
    val score: Double,
    val sideScores: List<Double>,
    val ext: Double,
    var candidates: List<Line> = emptyList(),
)

fun coarseDetect(f: FeatureMaps, params: DetectorParams): CoarseResult? {
    val w = f.width.toDouble()
    val h = f.height.toDouble()
    val bg = BackgroundModel(f)
    val cands = houghLines(f, bg, params)
    val horiz = cands.filter { abs(it.line.ny) >= abs(it.line.nx) } + listOf(
        CandidateLine(Line(0.0, 1.0, 0.0), 0f, 0),
        CandidateLine(Line(0.0, 1.0, h), 0f, 2))
    val vert = cands.filter { abs(it.line.ny) < abs(it.line.nx) } + listOf(
        CandidateLine(Line(1.0, 0.0, 0.0), 0f, 3),
        CandidateLine(Line(1.0, 0.0, w), 0f, 1))
    val hp = horiz.map { makeProfile(it.line, f, bg, params) }
    val vp = vert.map { makeProfile(it.line, f, bg, params) }
    fun yAt(l: Line, x: Double): Double = if (abs(l.ny) > 1e-9) (l.rho - l.nx * x) / l.ny else Double.POSITIVE_INFINITY
    fun xAt(l: Line, y: Double): Double = if (abs(l.nx) > 1e-9) (l.rho - l.ny * y) / l.nx else Double.POSITIVE_INFINITY
    var best: CoarseResult? = null
    val imgArea = w * h
    for (i in horiz.indices) {
        for (j in horiz.indices) {
            if (j == i) continue
            val t = horiz[i]
            val b = horiz[j]
            if (t.border == 2 || b.border == 0) continue
            val yt = yAt(t.line, w / 2)
            val yb = yAt(b.line, w / 2)
            if (!(yb - yt >= 0.25 * h)) continue
            if (t.line.angle(b.line) > 0.6) continue
            for (k in vert.indices) {
                for (m in vert.indices) {
                    if (m == k) continue
                    val l = vert[k]
                    val r = vert[m]
                    if (l.border == 1 || r.border == 3) continue
                    val xl = xAt(l.line, h / 2)
                    val xr = xAt(r.line, h / 2)
                    if (!(xr - xl >= 0.25 * w)) continue
                    if (l.line.angle(r.line) > 0.6) continue
                    val borders = listOf(t.border >= 0, r.border >= 0, b.border >= 0, l.border >= 0)
                    if (borders.count { it } > 2) continue
                    val tl = t.line.intersect(l.line) ?: continue
                    val tr = t.line.intersect(r.line) ?: continue
                    val br = b.line.intersect(r.line) ?: continue
                    val bl = b.line.intersect(l.line) ?: continue
                    val q = Quad(tl, tr, br, bl)
                    if (!q.isConvex || q.minInteriorAngle < 55) continue
                    if (q.corners.any { it.x < -0.15 * w || it.x > 1.15 * w || it.y < -0.15 * h || it.y > 1.15 * h }) continue
                    val area = abs(q.signedArea)
                    if (area < 0.12 * imgArea) continue
                    val s = scoreQuad(q, borders, listOf(hp[i], vp[m], hp[j], vp[k]), f, bg, params, imgArea)
                    if (s.score > (best?.score ?: -1.0)) best = s
                }
            }
        }
    }
    best?.candidates = cands.map { it.line }
    return best
}

/**
 * 四边形打分。profiles 顺序：top, right, bottom, left。
 * 普通边 = 边支持 ×（0.3 + 0.7×外侧是背景的比例）×（1 − 0.7×内侧是背景的比例）；
 * 书缝边 = 边支持 ×（外侧不是背景）×（内侧不是背景）× 0.75，一个四边形最多一条；
 * 画面边框 = 0.8 ×（框内一条不是背景的比例）。没有背景模型时普通边按 0.65 折算。
 */
fun scoreQuad(q: Quad, borders: List<Boolean>, profiles: List<LineProfile>, f: FeatureMaps, bg: BackgroundModel,
              params: DetectorParams, imgArea: Double): CoarseResult {
    val c = q.corners
    var sx = 0.0
    var sy = 0.0
    for (p in c) { sx += p.x; sy += p.y }
    val center = Pt(sx / 4, sy / 4)
    val regular = DoubleArray(4)
    val gutterS = DoubleArray(4)
    var extSum = 0.0
    var extN = 0
    for (k in 0 until 4) {
        if (borders[k]) continue
        val pf = profiles[k]
        val a = c[k]
        val b = c[(k + 1) % 4]
        val sa = pf.param(a)
        val sb = pf.param(b)
        val lo = min(sa, sb)
        val hi = max(sa, sb)
        val cntAll = pf.diff(pf.cnt, lo, hi)
        if (cntAll < 10) { regular[k] = params.borderUnknown; continue }
        val edge = pf.diff(pf.sup, lo, hi).toDouble() / cntAll.toDouble()
        var edgeMin = edge
        for (part in 0 until 3) {
            val p0 = lo + (hi - lo) * part.toDouble() / 3
            val p1 = lo + (hi - lo) * (part + 1).toDouble() / 3
            val cn = pf.diff(pf.cnt, p0, p1)
            if (cn >= 4) edgeMin = min(edgeMin, pf.diff(pf.sup, p0, p1).toDouble() / cn.toDouble())
        }
        val E = 0.5 * edge + 0.5 * edgeMin
        val plusOut = dot(center - a, pf.normal) < 0
        val ob = if (plusOut) pf.diff(pf.plusBg, lo, hi) else pf.diff(pf.minusBg, lo, hi)
        val ov = if (plusOut) pf.diff(pf.plusValid, lo, hi) else pf.diff(pf.minusValid, lo, hi)
        val ib = if (plusOut) pf.diff(pf.minusBg, lo, hi) else pf.diff(pf.plusBg, lo, hi)
        val iv = if (plusOut) pf.diff(pf.minusValid, lo, hi) else pf.diff(pf.plusValid, lo, hi)
        val outerBg = if (ov > 0) ob.toDouble() / ov.toDouble() else 0.0
        val innerBg = if (iv > 0) ib.toDouble() / iv.toDouble() else 0.0
        if (bg.hasBackground) {
            regular[k] = E * (0.3 + 0.7 * outerBg) * (1 - 0.7 * innerBg)
            gutterS[k] = E * (1 - outerBg) * (1 - innerBg) * 0.75
        } else {
            regular[k] = E * 0.65
        }
        val ext = (hi - lo) * params.extensionFraction
        val e0s = doubleArrayOf(lo - ext, hi)
        val e1s = doubleArrayOf(lo, hi + ext)
        for (e in 0 until 2) {
            val cn = pf.diff(pf.cnt, e0s[e], e1s[e])
            if (cn >= 5) { extSum += pf.diff(pf.sup, e0s[e], e1s[e]).toDouble() / cn.toDouble(); extN += 1 }
        }
    }
    val sides = regular.copyOf()
    var gutter = -1
    var gain = 0.0
    for (k in 0 until 4) {
        if (!borders[k] && gutterS[k] - regular[k] > gain) { gain = gutterS[k] - regular[k]; gutter = k }
    }
    if (gutter >= 0) sides[gutter] = gutterS[gutter]
    for (k in 0 until 4) {
        if (borders[k]) sides[k] = borderSupport(c[k], c[(k + 1) % 4], center, f, bg, params)
    }
    val ext = if (extN > 0) extSum / extN.toDouble() else 0.0
    val areaFrac = min(1.0, abs(q.signedArea) / imgArea)
    var total = 0.0
    for (v in sides) total += v
    val score = total / 4 - params.extensionWeight * ext + params.areaWeight * areaFrac
    return CoarseResult(q, borders, gutter, score, sides.toList(), ext)
}

/** 画面边框当边：框内一条（深 6 像素）不是背景的比例 × 0.8。 */
fun borderSupport(a: Pt, b: Pt, center: Pt, f: FeatureMaps, bg: BackgroundModel, params: DetectorParams): Double {
    if (!bg.hasBackground) return 0.6
    val d = b - a
    var n = Pt(-d.y, d.x) * (1 / d.length)
    if (dot(center - a, n) < 0) n = n * -1.0
    val w = f.width.toDouble()
    val h = f.height.toDouble()
    val steps = max(2, (a.dist(b) / 3).toInt())
    var pageLike = 0
    var cnt = 0
    for (i in 0..steps) {
        val q = Pt.lerp(a, b, i.toDouble() / steps.toDouble()) + n * 6.0
        if (q.x < 1 || q.y < 1 || q.x > w - 1 || q.y > h - 1) continue
        cnt += 1
        if (!bg.bgAt(q)) pageLike += 1
    }
    return if (cnt > 4) 0.8 * pageLike.toDouble() / cnt.toDouble() else params.borderUnknown
}

// MARK: - 精修

/** 一条边：直线或二次曲线（以粗边为基线、偏移是 t 的多项式）。 */
class SideModel(val a: Pt, val b: Pt, val n: Pt, val coeffs: DoubleArray, val support: Double, val curved: Boolean) {
    fun point(t: Double): Pt = Pt.lerp(a, b, t) + n * polyEval(coeffs, t)

    /** a、b 和 coeffs 乘 s，法向 n 不变。 */
    fun scaled(s: Double): SideModel = SideModel(a * s, b * s, n, DoubleArray(coeffs.size) { coeffs[it] * s }, support, curved)
}

private class Irls(val c: DoubleArray, val rms: Double, val w: DoubleArray)

/** pts 是 (t, 点) 对（t 在这里不用，重新按基线投影）。 */
fun fitSide(pts: List<Pair<Double, Pt>>, a: Pt, b: Pt, n: Pt, total: Int, allowCurve: Boolean): SideModel {
    val d = b - a
    val L2 = dot(d, d)
    val ts = DoubleArray(pts.size)
    val os = DoubleArray(pts.size)
    for (i in pts.indices) {
        val p = pts[i].second
        ts[i] = dot(p - a, d) / L2
        os[i] = dot(p - a, n)
    }
    fun irls(degree: Int): Irls? {
        val w = DoubleArray(ts.size) { 1.0 }
        var c: DoubleArray? = polyFit(ts, os, degree)
        for (iter in 0 until 6) {
            val cc = c ?: return null
            for (i in ts.indices) {
                val r = abs(os[i] - polyEval(cc, ts[i])) / 3.0      // Tukey c = 3 像素
                w[i] = if (r < 1) (1 - r * r) * (1 - r * r) else 0.0
            }
            c = polyFit(ts, os, degree, w)
        }
        val cc = c ?: return null
        var ss = 0.0
        var sw = 0.0
        for (i in ts.indices) {
            if (w[i] > 0) { val r = os[i] - polyEval(cc, ts[i]); ss += w[i] * r * r; sw += w[i] }
        }
        return Irls(cc, if (sw > 0) sqrt(ss / sw) else 99.0, w)
    }
    val lin = if (ts.size >= 6) irls(1) else null
    if (lin == null) {
        return SideModel(a, b, n, doubleArrayOf(0.0, 0.0), ts.size.toDouble() / max(1, total).toDouble(), false)
    }
    val inl = lin.w.count { it > 0 }
    var model = SideModel(a, b, n, lin.c, inl.toDouble() / max(1, total).toDouble(), false)
    if (allowCurve && ts.size >= 12) {
        val quad = irls(2)
        if (quad != null) {
            // 二次项带来的最大偏离（t∈[0,1] 上二次曲线离其弦的最大距离 = |c2|/4）
            val bow = abs(quad.c[2]) / 4
            if (bow > 1.5 && quad.rms < lin.rms * 0.8) {
                model = SideModel(a, b, n, quad.c, quad.w.count { it > 0 }.toDouble() / max(1, total).toDouble(), true)
            }
        }
    }
    return model
}

fun segmentIntersection(a: Pt, b: Pt, c: Pt, d: Pt): Pt? {
    val r = b - a
    val s = d - c
    val den = cross(r, s)
    if (abs(den) < 1e-12) return null
    val t = cross(c - a, s) / den
    val u = cross(c - a, r) / den
    if (t < 0 || t > 1 || u < 0 || u > 1) return null
    return a + r * t
}

/** 两条边模型的交点：t∈[-0.25, 1.25] 上各采 61 点成折线求交，取离 guess 最近的；没有就退回直线交点，再不行用 guess。 */
fun intersectSides(s1: SideModel, s2: SideModel, guess: Pt): Pt {
    fun poly(s: SideModel): List<Pt> = (0..60).map { s.point(-0.25 + 1.5 * it.toDouble() / 60) }
    val p1 = poly(s1)
    val p2 = poly(s2)
    var bestP: Pt? = null
    var bestD = Double.MAX_VALUE
    for (i in 0 until (p1.size - 1)) {
        for (j in 0 until (p2.size - 1)) {
            val x = segmentIntersection(p1[i], p1[i + 1], p2[j], p2[j + 1])
            if (x != null) {
                val dd = x.dist(guess)
                if (dd < bestD) { bestD = dd; bestP = x }
            }
        }
    }
    if (bestP != null) return bestP
    val l1 = Line.through(s1.point(0.0), s1.point(1.0))
    val l2 = Line.through(s2.point(0.0), s2.point(1.0))
    return l1.intersect(l2) ?: guess
}

/** 曲线上从 p0 到 p1（两个角）的一段，直边就是 [p0, p1]，弯边 segments+1 个点。 */
fun sideCurve(s: SideModel, p0: Pt, p1: Pt, segments: Int = 24): EdgeCurve {
    val d = s.b - s.a
    val L2 = dot(d, d)
    val t0 = dot(p0 - s.a, d) / L2
    val t1 = dot(p1 - s.a, d) / L2
    if (!s.curved) return EdgeCurve.straight(p0, p1)
    val pts = ArrayList<Pt>()
    pts.add(p0)
    for (i in 1 until segments) pts.add(s.point(t0 + (t1 - t0) * i.toDouble() / segments.toDouble()))
    pts.add(p1)
    return EdgeCurve(pts)
}

/** 沿已有边模型（可能是曲线）精修：每个 t 处以模型点为中心、沿法向 ±R 找对比度最大处（步长 0.5，累加）。 */
fun refineAlongModel(f: FeatureMaps, m: SideModel, radius: Double, params: DetectorParams): List<Pair<Double, Pt>> {
    val R = radius
    val w = f.width.toDouble()
    val h = f.height.toDouble()
    val pr = params.refineProbe.toDouble()
    val n = m.n
    val out = ArrayList<Pair<Double, Pt>>()
    val M = params.refineSamples
    for (i in 0 until M) {
        val t = 0.03 + 0.94 * i.toDouble() / (M - 1).toDouble()
        val base = m.point(t)
        val prof = FloatList()
        val ss = ArrayList<Double>()
        var s = -R
        while (s <= R) {
            val q = base + n * s
            val qi = q + n * pr
            val qo = q - n * pr
            var c = 0f
            if (qi.x >= 1 && qo.x >= 1 && qi.y >= 1 && qo.y >= 1 && qi.x <= w - 1 && qo.x <= w - 1 && qi.y <= h - 1 && qo.y <= h - 1 &&
                !f.isSkin(qi.x.toInt(), qi.y.toInt()) && !f.isSkin(qo.x.toInt(), qo.y.toInt())) {
                val fi = f.feature(qi.x.toFloat(), qi.y.toFloat())
                val fo = f.feature(qo.x.toFloat(), qo.y.toFloat())
                c = FeatureMaps.distance(fi, fo)
                val valley = min(fi.a, fo.a) - f.L.sample(q.x.toFloat(), q.y.toFloat())
                if (valley > 0f) c = max(c, valley * 1.6f)
            }
            prof.add(c)
            ss.add(s)
            s += 0.5
        }
        var bk = -1
        var bv = 0f
        for (k in 0 until prof.size) {
            val v = prof[k] * (1 - 0.3 * abs(ss[k]) / R).toFloat()
            if (v > bv) { bv = v; bk = k }
        }
        if (bk < 0 || bv < params.supportThreshold) continue
        var bs = ss[bk]
        if (bk > 0 && bk < prof.size - 1) {
            val y0 = prof[bk - 1]
            val y1 = prof[bk]
            val y2 = prof[bk + 1]
            val den = y0 - 2f * y1 + y2
            if (abs(den) > 1e-6f) bs += (0.5f * (y0 - y2) / den).toDouble() * 0.5
        }
        out.add(Pair(t, base + n * bs))
    }
    return out
}

// MARK: - 入口

/** 在工作图上找页面。返回的坐标是工作图像素；找不到返回 null。 */
fun detectPage(work: RGBImage, params: DetectorParams = DetectorParams()): PageDetection? {
    val (aw, ah) = fitLongSide(work.width, work.height, params.analysisLong)
    val small = work.map { areaResize(it, aw, ah) }
    val fa = FeatureMaps(small)
    val bg = BackgroundModel(fa)
    if (bg.skinBackground) fa.skinEnabled = false
    val s = work.width.toDouble() / aw.toDouble()
    val models: List<SideModel>
    val borders: List<Boolean>
    val coarseQuad: Quad
    var score = 0.0
    var sideScores = DoubleArray(4)
    var ext = 0.0
    val cands: List<Line>
    var method = "region"
    var mainMask = ByteArray(0)
    var gutterSide = -1
    val region = regionDetect(fa, bg, params)
    if (region != null) {
        mainMask = region.mask
        gutterSide = region.gutterSide
        models = fitRegionSides(region, fa).map { it.scaled(s) }
        borders = region.borders
        coarseQuad = region.quad.scaled(s)
        score = region.foregroundFraction
        cands = region.cuts.map { Line(it.nx, it.ny, it.rho * s) }
    } else {
        val coarse = coarseDetect(fa, params) ?: return null
        method = "lines"
        val cq = coarse.quad.scaled(s)
        val c = cq.corners
        var sx = 0.0
        var sy = 0.0
        for (p in c) { sx += p.x; sy += p.y }
        val center = Pt(sx / 4, sy / 4)
        models = (0 until 4).map { k ->
            val a = c[k]
            val b = c[(k + 1) % 4]
            val d = b - a
            var n = Pt(-d.y, d.x) * (1 / d.length)
            if (dot(center - a, n) < 0) n = n * -1.0
            SideModel(a, b, n, doubleArrayOf(0.0, 0.0), 0.0, false)
        }
        borders = coarse.borders
        coarseQuad = cq
        score = coarse.score
        sideScores = coarse.sideScores.toDoubleArray()
        ext = coarse.ext
        cands = coarse.candidates.map { Line(it.nx, it.ny, it.rho * s) }
    }
    // 精修
    val fw = FeatureMaps(work)
    if (bg.skinBackground) fw.skinEnabled = false
    val diag = sqrt((work.width * work.width + work.height * work.height).toDouble())
    val R = if (method == "region") 0.008 * diag else params.refineSearchFraction * diag
    val refined = ArrayList<SideModel>()
    for (k in 0 until 4) {
        if (borders[k]) { refined.add(models[k]); continue }
        val pts = refineAlongModel(fw, models[k], R, params)
        if (pts.size < 8) { refined.add(models[k]); continue }
        refined.add(fitSide(pts, models[k].a, models[k].b, models[k].n, params.refineSamples, true))
        sideScores[k] = refined[k].support
    }
    val c0 = coarseQuad.corners
    // 角点护栏：交点离粗检的角超过对角线 25% 就退回粗检的角。
    fun guarded(p: Pt, k: Int): Pt = if (p.dist(c0[k]) > 0.25 * diag) c0[k] else p
    val tl = guarded(intersectSides(refined[3], refined[0], c0[0]), 0)
    val tr = guarded(intersectSides(refined[0], refined[1], c0[1]), 1)
    val br = guarded(intersectSides(refined[1], refined[2], c0[2]), 2)
    val bl = guarded(intersectSides(refined[2], refined[3], c0[3]), 3)
    val q = Quad(tl, tr, br, bl)
    fun fit(k: Int, p0: Pt, p1: Pt): SideFit =
        SideFit(sideCurve(refined[k], p0, p1), refined[k].support, borders[k], refined[k].curved)
    val det = PageDetection(q, fit(0, tl, tr), fit(1, tr, br), fit(2, bl, br), fit(3, tl, bl),
        score, coarseQuad, sideScores.toList(), ext, cands)
    det.method = method
    det.gutterSide = gutterSide
    det.analysisSize = Pair(aw, ah)
    det.bgMask = bg.mask
    det.mainMask = mainMask
    val sk = ByteArray(aw * ah)
    for (y in 0 until ah) for (x in 0 until aw) if (fa.isSkin(x, y)) sk[y * aw + x] = 1
    det.skinMask = sk
    return det
}

// MARK: - 外部给的四角就近吸附到真实边缘

/** 吸附结果：新四角、每条边的边缘支持率（0–1）、每条边是否贴着画面边框。 */
class SnapResult(
    val quad: Quad,
    val support: List<Double>,
    val border: List<Boolean>,
    /** 凸、面积 ≥ 画面 15%、最小内角 ≥ 40°、不贴边框的边支持率都 ≥ 0.35。 */
    val verified: Boolean,
)

/** 把外部四角（工作图坐标、照片方位）沿每条边法向 ±searchFraction×对角线 找最强边缘，重拟合再求交。 */
fun snapQuadToEdges(work: RGBImage, quad: Quad, searchFraction: Double = 0.03, params: DetectorParams = DetectorParams()): SnapResult {
    val fw = FeatureMaps(work)
    val w = work.width.toDouble()
    val h = work.height.toDouble()
    val diag = sqrt(w * w + h * h)
    val c = quad.corners
    var sx = 0.0
    var sy = 0.0
    for (p in c) { sx += p.x; sy += p.y }
    val center = Pt(sx / 4, sy / 4)
    val models = ArrayList<SideModel>()
    val support = ArrayList<Double>()
    val border = ArrayList<Boolean>()
    val tol = 0.02 * min(w, h)
    for (k in 0 until 4) {
        val a = c[k]
        val b = c[(k + 1) % 4]
        val d = b - a
        var n = Pt(-d.y, d.x) * (1 / max(1e-9, d.length))
        if (dot(center - a, n) < 0) n = n * -1.0
        val base = SideModel(a, b, n, doubleArrayOf(0.0, 0.0), 0.0, false)
        val onB = (a.x < tol && b.x < tol) || (a.y < tol && b.y < tol) || (a.x > w - tol && b.x > w - tol) || (a.y > h - tol && b.y > h - tol)
        border.add(onB)
        if (onB) { models.add(base); support.add(0.0); continue }
        val pts = refineAlongModel(fw, base, searchFraction * diag, params)
        if (pts.size < 8) { models.add(base); support.add(pts.size.toDouble() / params.refineSamples.toDouble()); continue }
        val m = fitSide(pts, a, b, n, params.refineSamples, true)
        models.add(m)
        support.add(m.support)
    }
    fun guarded(p: Pt, k: Int): Pt = if (p.dist(c[k]) > 0.1 * diag) c[k] else p
    val q = Quad(
        guarded(intersectSides(models[3], models[0], c[0]), 0), guarded(intersectSides(models[0], models[1], c[1]), 1),
        guarded(intersectSides(models[1], models[2], c[2]), 2), guarded(intersectSides(models[2], models[3], c[3]), 3))
    val area = abs(q.signedArea)
    var ok = q.isConvex && area >= 0.15 * w * h && q.minInteriorAngle >= 40
    if (ok) for (k in 0 until 4) if (!(border[k] || support[k] >= 0.35)) ok = false
    return SnapResult(q, support, border, ok)
}

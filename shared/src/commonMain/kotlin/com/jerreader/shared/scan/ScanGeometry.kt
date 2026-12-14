// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第一段）—— 几何：点、直线、单应、拟合。
// 对应 Swift: ScanGeometry.swift。几何一律 Double。坐标是连续坐标（像素中心在 +0.5）。

package com.jerreader.shared.scan

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class Pt(val x: Double, val y: Double) {
    operator fun plus(o: Pt): Pt = Pt(x + o.x, y + o.y)
    operator fun minus(o: Pt): Pt = Pt(x - o.x, y - o.y)
    operator fun times(s: Double): Pt = Pt(x * s, y * s)
    val length: Double get() = sqrt(x * x + y * y)
    fun dist(o: Pt): Double = (this - o).length

    companion object {
        fun lerp(a: Pt, b: Pt, t: Double): Pt = Pt(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
    }
}

internal fun cross(a: Pt, b: Pt): Double = a.x * b.y - a.y * b.x
internal fun dot(a: Pt, b: Pt): Double = a.x * b.x + a.y * b.y

/**
 * 法向式直线：x·nx + y·ny = rho。构造时总是把 (nx, ny, rho) 同除以 hypot(nx, ny)
 * （已归一化的再传进来也会再除一次，和 Swift 一致，别省）。
 */
class Line(nx: Double, ny: Double, rho: Double) {
    val nx: Double
    val ny: Double
    val rho: Double

    init {
        val l = sqrt(nx * nx + ny * ny)
        this.nx = nx / l
        this.ny = ny / l
        this.rho = rho / l
    }

    /** 有符号距离（法向一侧为正）。 */
    fun signedDistance(p: Pt): Double = nx * p.x + ny * p.y - rho

    val direction: Pt get() = Pt(-ny, nx)

    fun intersect(o: Line): Pt? {
        val det = nx * o.ny - ny * o.nx
        if (abs(det) < 1e-9) return null
        return Pt((rho * o.ny - ny * o.rho) / det, (nx * o.rho - rho * o.nx) / det)
    }

    /** 两线夹角（0–π/2）。 */
    fun angle(o: Line): Double = acos(min(1.0, abs(nx * o.nx + ny * o.ny)))

    companion object {
        fun fromTheta(theta: Double, rho: Double): Line = Line(cos(theta), sin(theta), rho)

        /** 过两点。 */
        fun through(a: Pt, b: Pt): Line {
            val d = b - a
            return Line(-d.y, d.x, -d.y * a.x + d.x * a.y)
        }
    }
}

/** 加权总体最小二乘直线拟合（主成分方向）。点少于 2 或权和 ≤ 0 返回 null。 */
fun fitLine(pts: List<Pt>, weights: DoubleArray? = null): Line? {
    if (pts.size < 2) return null
    var sw = 0.0
    var mx = 0.0
    var my = 0.0
    for (i in pts.indices) {
        val p = pts[i]
        val w = weights?.get(i) ?: 1.0
        sw += w
        mx += w * p.x
        my += w * p.y
    }
    if (sw <= 0) return null
    mx /= sw
    my /= sw
    var sxx = 0.0
    var sxy = 0.0
    var syy = 0.0
    for (i in pts.indices) {
        val p = pts[i]
        val w = weights?.get(i) ?: 1.0
        val dx = p.x - mx
        val dy = p.y - my
        sxx += w * dx * dx
        sxy += w * dx * dy
        syy += w * dy * dy
    }
    val theta = 0.5 * atan2(2 * sxy, sxx - syy)
    val dirX = cos(theta)
    val dirY = sin(theta)
    return Line(-dirY, dirX, -dirY * mx + dirX * my)
}

class RobustLine(val line: Line, val inlierRatio: Double)

/** 稳健直线拟合：先用全部点（权 1）拟合，再 IRLS + Tukey 双权函数迭代 iterations 次。 */
fun robustFitLine(pts: List<Pt>, c: Double, iterations: Int = 6): RobustLine? {
    var line = fitLine(pts) ?: return null
    val w = DoubleArray(pts.size) { 1.0 }
    for (iter in 0 until iterations) {
        for (i in pts.indices) {
            val r = abs(line.signedDistance(pts[i])) / c
            w[i] = if (r < 1) (1 - r * r) * (1 - r * r) else 0.0
        }
        val l = fitLine(pts, w) ?: break
        line = l
    }
    var inl = 0
    for (p in pts) if (abs(line.signedDistance(p)) < c) inl += 1
    return RobustLine(line, inl.toDouble() / max(1, pts.size).toDouble())
}

/** 加权多项式最小二乘 y = Σ a_k t^k（k ≤ degree），正规方程 + 高斯–约当。 */
fun polyFit(t: DoubleArray, y: DoubleArray, degree: Int, weights: DoubleArray? = null): DoubleArray? {
    val n = degree + 1
    if (t.size < n) return null
    val a = Array(n) { DoubleArray(n + 1) }
    for (i in t.indices) {
        val w = weights?.get(i) ?: 1.0
        if (w <= 0) continue
        val pw = DoubleArray(2 * n)
        pw[0] = 1.0
        for (k in 1 until 2 * n) pw[k] = pw[k - 1] * t[i]
        for (r in 0 until n) {
            for (c in 0 until n) a[r][c] += w * pw[r + c]
            a[r][n] += w * pw[r] * y[i]
        }
    }
    return solveLinear(a, n)
}

fun polyEval(c: DoubleArray, t: Double): Double {
    var acc = 0.0
    for (k in c.size - 1 downTo 0) acc = acc * t + c[k]
    return acc
}

/** 增广矩阵 a（n×(n+1)）的部分选主元高斯–约当（会改 a）。奇异（|主元| < 1e-12）返回 null。 */
fun solveLinear(a: Array<DoubleArray>, n: Int): DoubleArray? {
    for (col in 0 until n) {
        var piv = col
        for (r in (col + 1) until max(col + 1, n)) {
            if (abs(a[r][col]) > abs(a[piv][col])) piv = r
        }
        if (abs(a[piv][col]) < 1e-12) return null
        if (piv != col) { val t = a[piv]; a[piv] = a[col]; a[col] = t }
        for (r in 0 until n) {
            if (r == col) continue
            val f = a[r][col] / a[col][col]
            if (f == 0.0) continue
            for (c in col..n) a[r][c] -= f * a[col][c]
        }
    }
    return DoubleArray(n) { a[it][n] / a[it][it] }
}

/** 3×3 单应（行优先，h[8] 归一为 1）。 */
class Homography(val h: DoubleArray) {
    fun apply(p: Pt): Pt {
        val w = h[6] * p.x + h[7] * p.y + h[8]
        return Pt((h[0] * p.x + h[1] * p.y + h[2]) / w, (h[3] * p.x + h[4] * p.y + h[5]) / w)
    }

    companion object {
        /** 由 4 对点求 src→dst 的单应（8×8 直接线性变换）。 */
        fun from(src: List<Pt>, dst: List<Pt>): Homography? {
            require(src.size == 4 && dst.size == 4)
            val a = Array(8) { DoubleArray(9) }
            for (i in 0 until 4) {
                val x = src[i].x
                val y = src[i].y
                val u = dst[i].x
                val v = dst[i].y
                a[2 * i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
                a[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
            }
            val s = solveLinear(a, 8) ?: return null
            return Homography(s + 1.0)
        }
    }
}

/** 四边形：左上、右上、右下、左下。照片方位还是摆正后的页面方位，由用的地方定（见 KOTLIN-PORT 约定 7）。 */
data class Quad(val tl: Pt, val tr: Pt, val br: Pt, val bl: Pt) {
    constructor(c: List<Pt>) : this(c[0], c[1], c[2], c[3])

    val corners: List<Pt> get() = listOf(tl, tr, br, bl)

    fun scaled(s: Double): Quad = Quad(corners.map { it * s })

    /** 有向面积（顺时针为正，y 向下的图像坐标）。 */
    val signedArea: Double
        get() {
            val c = corners
            var a = 0.0
            for (i in 0 until 4) a += cross(c[i], c[(i + 1) % 4])
            return a / 2
        }

    /** 四个叉积同号，任何一个 |z| < 1e-9 都算不凸。 */
    val isConvex: Boolean
        get() {
            val c = corners
            var sign = 0.0
            for (i in 0 until 4) {
                val z = cross(c[(i + 1) % 4] - c[i], c[(i + 2) % 4] - c[(i + 1) % 4])
                if (abs(z) < 1e-9) return false
                if (sign == 0.0) sign = z else if (sign * z < 0) return false
            }
            return true
        }

    /** 四个内角里最小的（度）。 */
    val minInteriorAngle: Double
        get() {
            val c = corners
            var m = 180.0
            for (i in 0 until 4) {
                val a = c[(i + 3) % 4] - c[i]
                val b = c[(i + 1) % 4] - c[i]
                val ang = acos(max(-1.0, min(1.0, dot(a, b) / (a.length * b.length)))) * 180 / PI
                m = min(m, ang)
            }
            return m
        }

    /** 摆正后的宽高估计（对边平均）。 */
    val meanSize: Pair<Double, Double>
        get() = Pair((tl.dist(tr) + bl.dist(br)) / 2, (tl.dist(bl) + tr.dist(br)) / 2)

    /** 页面要顺时针转 q 次才正：`photo[i] = page[(i + q) % 4]` 的反向，按下标公式写（约定 7）。 */
    fun reordered(rotationQuarters: Int): Quad {
        val c = corners
        val k = ((rotationQuarters % 4) + 4) % 4
        return Quad((0 until 4).map { c[(it + 4 - k) % 4] })
    }
}

/** 点到线段的距离。 */
fun distanceToSegment(p: Pt, a: Pt, b: Pt): Double {
    val d = b - a
    val l2 = dot(d, d)
    if (l2 == 0.0) return p.dist(a)
    val t = max(0.0, min(1.0, dot(p - a, d) / l2))
    return p.dist(a + d * t)
}

/** 四个点排成顺时针（按 atan2 升序，稳定排序），起点是 x+y 最小的（并列取先出现的）。 */
fun orderClockwise(pts: List<Pt>): List<Pt> {
    var sx = 0.0
    var sy = 0.0
    for (p in pts) { sx += p.x; sy += p.y }
    val cx = sx / 4
    val cy = sy / 4
    val s = pts.sortedBy { atan2(it.y - cy, it.x - cx) }
    var start = 0
    for (i in 1 until s.size) if (s[i].x + s[i].y < s[start].x + s[start].y) start = i
    return (0 until 4).map { s[(start + it) % 4] }
}

// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第二段）—— B 档：不带模型的柱面展平。
// 对应 Swift: ScanFlatten.swift。几何全 Double。

package com.jerreader.shared.scan

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 在已有映射（通常是带弯边的 CurvedQuadMap）上，沿 axis 方向按真实弧长重新参数化。
 * axis = 0：沿 u（书脊竖着，母线是 v 方向的线）；axis = 1：沿 v（书脊横着，母线是 u 方向的线）。
 */
class CylinderMap(val base: PageMap, val axis: Int, focal: Double, center: Pt, samples: Int = 129) : PageMap {
    private val table: DoubleArray
    /** 真实长宽比（宽/高，按 base 的 u/v 方向）。 */
    val aspect: Double
    /** 弧长相对“照片里直接量”的放大倍数，调试用。 */
    val stretch: Double

    init {
        val n = samples
        fun ends(t: Double): Pair<Pt, Pt> =
            if (axis == 0) Pair(base.point(t, 0.0), base.point(t, 1.0)) else Pair(base.point(0.0, t), base.point(1.0, t))
        val hs = DoubleArray(n)
        val ms = ArrayList<Pt>(n)
        for (i in 0 until n) {
            val t = i.toDouble() / (n - 1).toDouble()
            val (a, b) = ends(t)
            hs[i] = a.dist(b)
            ms.add(Pt.lerp(a, b, 0.5))
        }
        var href = hs[0]
        for (v in hs) if (v > href) href = v
        // 三维点（以 Z_ref 为单位）：Z = href/h，X = (m − c)·Z/f
        val px = DoubleArray(n)
        val py = DoubleArray(n)
        val pz = DoubleArray(n)
        for (i in 0 until n) {
            val z = href / max(1e-6, hs[i])
            px[i] = (ms[i].x - center.x) * z / focal
            py[i] = (ms[i].y - center.y) * z / focal
            pz[i] = z
        }
        val s = DoubleArray(n)
        for (i in 1 until n) {
            val d0 = px[i] - px[i - 1]
            val d1 = py[i] - py[i - 1]
            val d2 = pz[i] - pz[i - 1]
            s[i] = s[i - 1] + sqrt(d0 * d0 + d1 * d1 + d2 * d2)
        }
        val total = s[n - 1]
        val hh = href / focal
        aspect = if (axis == 0) total / hh else hh / total
        var flat = 0.0
        for (i in 1 until n) flat += ms[i].dist(ms[i - 1])
        stretch = total / max(1e-9, flat / focal)
        // 反查表：等弧长 → 原参数
        val tab = DoubleArray(n)
        var k = 0
        for (j in 0 until n) {
            val target = total * j.toDouble() / (n - 1).toDouble()
            while (k < n - 2 && s[k + 1] < target) k += 1
            val span = s[k + 1] - s[k]
            val a = if (span > 1e-12) (target - s[k]) / span else 0.0
            tab[j] = (k.toDouble() + max(0.0, min(1.0, a))) / (n - 1).toDouble()
        }
        table = tab
    }

    private fun lookup(t: Double): Double {
        val f = max(0.0, min(1.0, t)) * (table.size - 1).toDouble()
        val i = min(table.size - 2, f.toInt())
        val a = f - i.toDouble()
        return table[i] * (1 - a) + table[i + 1] * a
    }

    override fun point(u: Double, v: Double): Pt =
        if (axis == 0) base.point(lookup(u), v) else base.point(u, lookup(v))
}

/**
 * 焦距（像素）：EXIF 35mm 等效焦距 f35 换算，没有就按手机主摄常见的 26mm。
 * 等效焦距按对角线换算：f_px = f35 / 43.27 × 对角线像素。
 */
fun focalPixels(width: Int, height: Int, focal35: Double?): Double {
    val diag = sqrt((width.toLong() * width + height.toLong() * height).toDouble())
    return (focal35 ?: 26.0) / 43.27 * diag
}

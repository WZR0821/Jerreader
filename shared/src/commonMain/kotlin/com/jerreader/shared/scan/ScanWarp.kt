// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第一段）—— 页面映射与重采样。
// 对应 Swift: ScanWarp.swift（外加 ScanPipeline.swift 里的 ScaledMap，放在这里是因为 pageMap() 要用）。
//
// 做法同 Swift：先在粗网格（每 meshStep 个输出像素一个节点）上求映射，网格内双线性插值坐标，
// 再在照片上双线性取样。网格节点的 (u, v) 会超过 1（最后几列、行），映射必须能外推，别钳。

package com.jerreader.shared.scan

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 边：从一个角到另一个角的折线（照片坐标），至少 2 个点；首尾就是两个角。 */
class EdgeCurve(val points: List<Pt>) {
    companion object {
        fun straight(a: Pt, b: Pt): EdgeCurve = EdgeCurve(listOf(a, b))

        /** 过两角和一个中点的二次曲线，采样成 n 段折线（只在评测真值里用）。 */
        fun quadratic(a: Pt, mid: Pt, b: Pt, segments: Int = 32): EdgeCurve {
            val c = mid * 2.0 - (a + b) * 0.5
            return EdgeCurve((0..segments).map { i ->
                val t = i.toDouble() / segments.toDouble()
                a * ((1 - t) * (1 - t)) + c * (2 * t * (1 - t)) + b * (t * t)
            })
        }
    }
}

/** 页面映射：单位正方形 (u, v) ∈ [0,1]²（u 向右、v 向下）→ 照片坐标。 */
interface PageMap {
    fun point(u: Double, v: Double): Pt
}

/** 纯透视：单位正方形 → 四角的单应。 */
class QuadMap private constructor(val h: Homography) : PageMap {
    override fun point(u: Double, v: Double): Pt = h.apply(Pt(u, v))

    companion object {
        fun of(q: Quad): QuadMap? {
            val h = Homography.from(listOf(Pt(0.0, 0.0), Pt(1.0, 0.0), Pt(1.0, 1.0), Pt(0.0, 1.0)), q.corners) ?: return null
            return QuadMap(h)
        }
    }
}

/** 映射输出乘一个比例（工作图 ↔ 原图像素）。 */
class ScaledMap(val base: PageMap, val s: Double) : PageMap {
    override fun point(u: Double, v: Double): Pt = base.point(u, v) * s
}

/** 透视 + 弯边：四角单应，再把四条边相对各自弦的偏移按 Coons 方式混合进来（角修正项省略）。 */
class CurvedQuadMap private constructor(
    val base: QuadMap,
    private val top: List<Pt>,
    private val bottom: List<Pt>,
    private val left: List<Pt>,
    private val right: List<Pt>,
    private val n: Int,
) : PageMap {

    private fun lookup(arr: List<Pt>, t: Double): Pt {
        val f = max(0.0, min(1.0, t)) * (n - 1).toDouble()
        val i = min(n - 2, f.toInt())
        val a = f - i.toDouble()
        return Pt.lerp(arr[i], arr[i + 1], a)
    }

    override fun point(u: Double, v: Double): Pt {
        val p = base.point(u, v)
        val d = lookup(top, u) * (1 - v) + lookup(bottom, u) * v + lookup(left, v) * (1 - u) + lookup(right, v) * u
        return p + d
    }

    companion object {
        /** top: tl→tr，bottom: bl→br，left: tl→bl，right: tr→br。 */
        fun of(quad: Quad, top: EdgeCurve, bottom: EdgeCurve, left: EdgeCurve, right: EdgeCurve, samples: Int = 65): CurvedQuadMap? {
            val b = QuadMap.of(quad) ?: return null
            val inv = Homography.from(quad.corners, listOf(Pt(0.0, 0.0), Pt(1.0, 0.0), Pt(1.0, 1.0), Pt(0.0, 1.0))) ?: return null

            fun residual(e: EdgeCurve, horizontal: Boolean, fixed: Double): List<Pt> {
                val ts = ArrayList<Double>()
                val ds = ArrayList<Pt>()
                for (p in e.points) {
                    val a = e.points.first()
                    val z = e.points.last()
                    val d = z - a
                    val l2 = dot(d, d)
                    val tt = if (l2 > 0) dot(p - a, d) / l2 else 0.0
                    val onChord = a + d * tt
                    val uv = inv.apply(onChord)
                    val s = if (horizontal) uv.x else uv.y
                    val chordPt = if (horizontal) b.point(s, fixed) else b.point(fixed, s)
                    ts.add(s)
                    ds.add(p - chordPt)
                }
                return (0 until samples).map { i ->
                    val t = i.toDouble() / (samples - 1).toDouble()
                    interpolate(ts, ds, t)
                }
            }

            return CurvedQuadMap(
                b,
                residual(top, true, 0.0),
                residual(bottom, true, 1.0),
                residual(left, false, 0.0),
                residual(right, false, 1.0),
                samples,
            )
        }
    }
}

/** 在采样 (ts, ds) 上按 t 线性插值；先按 ts 稳定升序重排。 */
internal fun interpolate(ts: List<Double>, ds: List<Pt>, t: Double): Pt {
    val idx = ts.indices.sortedBy { ts[it] }
    val st = idx.map { ts[it] }
    val sd = idx.map { ds[it] }
    if (t <= st[0]) return sd[0]
    if (t >= st[st.size - 1]) return sd[sd.size - 1]
    var k = 0
    while (k + 1 < st.size && st[k + 1] < t) k += 1
    val span = st[k + 1] - st[k]
    val a = if (span > 1e-12) (t - st[k]) / span else 0.0
    return Pt.lerp(sd[k], sd[k + 1], a)
}

/**
 * 按映射重采样出 outW×outH 的页面。sourceScale 是照片里页面像素尺寸 / 输出尺寸（估计值），
 * 大于 1.25 时每个输出像素取 k×k（k = ceil(sourceScale)）个子样本平均。全程 Float。
 */
private fun bilinearChannel(
    data: FloatArray, a: Int, b: Int, c: Int, d: Int, ax: Float, ay: Float
): Float {
    val top = data[a] + (data[b] - data[a]) * ax
    val bottom = data[c] + (data[d] - data[c]) * ax
    return top + (bottom - top) * ay
}

fun warpPage(img: RGBImage, map: PageMap, outW: Int, outH: Int, sourceScale: Double, meshStep: Int = 8): RGBImage {
    val k = if (sourceScale > 1.25) ceil(sourceScale).toInt() else 1
    val gw = outW / meshStep + 2
    val gh = outH / meshStep + 2
    val gx = FloatArray(gw * gh)
    val gy = FloatArray(gw * gh)
    for (j in 0 until gh) {
        for (i in 0 until gw) {
            val p = map.point((i * meshStep).toDouble() / outW.toDouble(), (j * meshStep).toDouble() / outH.toDouble())
            gx[j * gw + i] = p.x.toFloat()
            gy[j * gw + i] = p.y.toFloat()
        }
    }
    val r = FloatArray(outW * outH)
    val g = FloatArray(outW * outH)
    val b = FloatArray(outW * outH)
    val inv = 1f / meshStep.toFloat()
    val sub = 1f / k.toFloat()
    val norm = 1f / (k * k).toFloat()
    for (y in 0 until outH) {
        for (x in 0 until outW) {
            var ar = 0f
            var ag = 0f
            var ab = 0f
            for (sy in 0 until k) {
                val oy = y.toFloat() + (sy.toFloat() + 0.5f) * sub
                val fy = oy * inv
                val j = min(gh - 2, fy.toInt())
                val ay = fy - j.toFloat()
                for (sx in 0 until k) {
                    val ox = x.toFloat() + (sx.toFloat() + 0.5f) * sub
                    val fx = ox * inv
                    val i = min(gw - 2, fx.toInt())
                    val ax = fx - i.toFloat()
                    val i00 = j * gw + i
                    val px = (gx[i00] * (1f - ax) + gx[i00 + 1] * ax) * (1f - ay) + (gx[i00 + gw] * (1f - ax) + gx[i00 + gw + 1] * ax) * ay
                    val py = (gy[i00] * (1f - ax) + gy[i00 + 1] * ax) * (1f - ay) + (gy[i00 + gw] * (1f - ax) + gy[i00 + gw + 1] * ax) * ay
                    // Plane.sample uses the same four clamped indices for R, G
                    // and B. Compute them once per subpixel, in the same order.
                    val u = px - 0.5f
                    val v = py - 0.5f
                    val x0 = floor(u)
                    val y0 = floor(v)
                    val left = x0.toInt().coerceIn(0, img.width - 1)
                    val right = (x0.toInt() + 1).coerceIn(0, img.width - 1)
                    val top = y0.toInt().coerceIn(0, img.height - 1) * img.width
                    val bottom = (y0.toInt() + 1).coerceIn(0, img.height - 1) * img.width
                    val a = top + left
                    val bIndex = top + right
                    val c = bottom + left
                    val d = bottom + right
                    ar += bilinearChannel(img.r.data, a, bIndex, c, d, u - x0, v - y0)
                    ag += bilinearChannel(img.g.data, a, bIndex, c, d, u - x0, v - y0)
                    ab += bilinearChannel(img.b.data, a, bIndex, c, d, u - x0, v - y0)
                }
            }
            val o = y * outW + x
            r[o] = ar * norm
            g[o] = ag * norm
            b[o] = ab * norm
        }
    }
    return RGBImage(Plane(outW, outH, r), Plane(outW, outH, g), Plane(outW, outH, b))
}

/** 映射在照片里的页面尺寸（上、下边折线长度平均为宽，左、右边平均为高）。 */
fun mappedSize(map: PageMap, samples: Int = 32): Pair<Double, Double> {
    fun len(f: (Double) -> Pt): Double {
        var l = 0.0
        var prev = f(0.0)
        for (i in 1..samples) {
            val p = f(i.toDouble() / samples.toDouble())
            l += p.dist(prev)
            prev = p
        }
        return l
    }
    val w = (len { map.point(it, 0.0) } + len { map.point(it, 1.0) }) / 2
    val h = (len { map.point(0.0, it) } + len { map.point(1.0, it) }) / 2
    return Pair(w, h)
}

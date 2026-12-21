// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第二段）—— 深度展平（UVDoc）的前后处理。
// 对应 Swift: ScanUVDoc.swift。模型本身不在这里：安卓上 R5 用 ONNX Runtime 实现 FlattenModel（见 ScanPipeline.kt）。
//
// 输入张量：形状 [1, 3, 712, 488]（N、C、H、W），RGB，0–1，CHW 展平成 FloatArray（uvModelInput）。
// 输出张量：grid2d，形状 [1, 2, 45, 31]，展平成 2790 个 Float：先整个 x 平面、后整个 y 平面，
// 每个平面 45 行（y）× 31 列（x），行优先；align_corners = True 约定。

package com.jerreader.shared.scan

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

object UVDoc {
    const val inputW = 488
    const val inputH = 712
    const val gridW = 31
    const val gridH = 45
}

/** 整数矩形：(x0, y0) 左上角，w×h。 */
data class IntRect(val x0: Int, val y0: Int, val w: Int, val h: Int)

/** 裁块：四角外接框四边各外扩 margin，钳到图内。坐标取整：左上向下取整、右下向上取整。 */
fun uvCropRect(quad: Quad, imageWidth: Int, imageHeight: Int, margin: Double = 0.05): IntRect {
    val c = quad.corners
    val x0 = c.minOf { it.x }
    val x1 = c.maxOf { it.x }
    val y0 = c.minOf { it.y }
    val y1 = c.maxOf { it.y }
    val mx = (x1 - x0) * margin
    val my = (y1 - y0) * margin
    val a = max(0, floor(x0 - mx).toInt())
    val b = max(0, floor(y0 - my).toInt())
    val e = min(imageWidth, ceil(x1 + mx).toInt())
    val f = min(imageHeight, ceil(y1 + my).toInt())
    return IntRect(a, b, max(16, e - a), max(16, f - b))
}

/** 模型输入：面积平均缩到 488×712（宽×高），除以 255，CHW（先 R、再 G、再 B）。共 3·712·488 个 Float。 */
fun uvModelInput(img: RGBImage): FloatArray {
    val w = UVDoc.inputW
    val h = UVDoc.inputH
    val out = FloatArray(3 * w * h)
    var o = 0
    for (p in listOf(img.r, img.g, img.b)) {
        val s = if (p.width == w && p.height == h) p else areaResize(p, w, h)
        for (v in s.data) { out[o] = v / 255f; o += 1 }
    }
    return out
}

/** Keep only one full-sized temporary plane. Mask indices are shared across channels. */
internal fun uvCroppedInput(
    src: RGBImage, rect: IntRect, quarters: Int, mask: ByteArray, maskW: Int, maskH: Int, dilate: Int
): FloatArray {
    if (rect.x0 < 0 || rect.y0 < 0 || rect.x0 + rect.w > src.width || rect.y0 + rect.h > src.height) {
        val block = rotate90(src.map { crop(it, rect.x0, rect.y0, rect.w, rect.h) }, quarters)
        if (mask.isEmpty()) return uvModelInput(block)
        return uvModelInput(uvMaskBlock(block, rect, quarters, mask, maskW, maskH, src.width, src.height, dilate))
    }
    val q = quarters and 3
    val w = if (q % 2 == 0) rect.w else rect.h
    val h = if (q % 2 == 0) rect.h else rect.w
    val dm = if (mask.isEmpty()) mask else dilateMask(mask, maskW, maskH, dilate)
    val sx = maskW.toDouble() / src.width
    val sy = maskH.toDouble() / src.height
    val mx = IntArray(rect.w) { ((rect.x0 + it + 0.5) * sx).toInt() }
    val plane = Plane(w, h)
    val data = plane.data
    val out = FloatArray(3 * UVDoc.inputW * UVDoc.inputH)
    var index = 0
    val step = when (q) { 1 -> w; 2 -> -1; 3 -> -w; else -> 1 }
    for (channel in listOf(src.r.data, src.g.data, src.b.data)) {
        for (y in 0 until rect.h) {
            val offset = (rect.y0 + y) * src.width + rect.x0
            val my = ((rect.y0 + y + 0.5) * sy).toInt() * maskW
            var dest = when (q) {
                1 -> w - 1 - y
                2 -> (h - y) * w - 1
                3 -> (h - 1) * w + y
                else -> y * w
            }
            for (x in 0 until rect.w) {
                data[dest] = if (dm.isEmpty() || dm[my + mx[x]].toInt() != 0) channel[offset + x] else 40f
                dest += step
            }
        }
        for (value in areaResize(plane, UVDoc.inputW, UVDoc.inputH).data) out[index++] = value / 255f
    }
    return out
}

/** UVDoc 网格映射：页面 (u, v) → 原图连续坐标。 */
class GridMap(val grid: FloatArray, val rect: IntRect, quarters: Int) : PageMap {
    /** 裁块顺时针转了几个 90° 再进模型（0–3）。 */
    val quarters: Int = ((quarters % 4) + 4) % 4

    init {
        require(grid.size == 2 * UVDoc.gridW * UVDoc.gridH) { "GridMap: 网格应有 2790 个值，实际 ${grid.size}" }
    }

    /** 转正后裁块的宽高。 */
    private val uprightW: Double get() = if (quarters % 2 == 0) rect.w.toDouble() else rect.h.toDouble()
    private val uprightH: Double get() = if (quarters % 2 == 0) rect.h.toDouble() else rect.w.toDouble()

    private fun g(c: Int, x: Int, y: Int): Double = grid[c * UVDoc.gridW * UVDoc.gridH + y * UVDoc.gridW + x].toDouble()

    /** 网格双线性取值，返回 [-1,1] 的 (x, y)；[0,1] 以外按边上一格线性外推（不钳 ax、ay）。 */
    fun gridValue(u: Double, v: Double): Pair<Double, Double> {
        val gw = UVDoc.gridW
        val gh = UVDoc.gridH
        val fx = u * (gw - 1).toDouble()
        val fy = v * (gh - 1).toDouble()
        val i = min(gw - 2, max(0, floor(fx).toInt()))
        val j = min(gh - 2, max(0, floor(fy).toInt()))
        val ax = fx - i.toDouble()
        val ay = fy - j.toDouble()
        val r = DoubleArray(2)
        for (c in 0 until 2) {
            val top = g(c, i, j) * (1 - ax) + g(c, i + 1, j) * ax
            val bot = g(c, i, j + 1) * (1 - ax) + g(c, i + 1, j + 1) * ax
            r[c] = top * (1 - ay) + bot * ay
        }
        return Pair(r[0], r[1])
    }

    override fun point(u: Double, v: Double): Pt {
        val (gx, gy) = gridValue(u, v)
        val uw = uprightW
        val uh = uprightH
        val pu = Pt(0.5 + (gx + 1) / 2 * (uw - 1), 0.5 + (gy + 1) / 2 * (uh - 1))
        // 反转回裁块方位：顺时针转 (4 − q) 次
        val pc = rotatePoint90(pu, uw, uh, (4 - quarters) % 4)
        return Pt(pc.x + rect.x0.toDouble(), pc.y + rect.y0.toDouble())
    }
}

/** 取映射的一个子矩形 [u0,u1]×[v0,v1]（裁边后的页面仍是一个映射）。 */
class SubMap(val base: PageMap, val u0: Double, val u1: Double, val v0: Double, val v1: Double) : PageMap {
    override fun point(u: Double, v: Double): Pt = base.point(u0 + u * (u1 - u0), v0 + v * (v1 - v0))
}

/** 照片方位的映射转成“转正后页面”的映射：页面先按 map 矫正、再顺时针转 q 次，等价于这个映射。 */
class RotatedMap(val base: PageMap, quarters: Int) : PageMap {
    val quarters: Int = ((quarters % 4) + 4) % 4
    override fun point(u: Double, v: Double): Pt = when (quarters) {
        1 -> base.point(v, 1 - u)
        2 -> base.point(1 - u, 1 - v)
        3 -> base.point(1 - v, u)
        else -> base.point(u, v)
    }
}

/** 掩膜膨胀（方形结构元，半径 r 像素），0/1 字节；r ≤ 0 原样返回。先横后竖。 */
fun dilateMask(m: ByteArray, w: Int, h: Int, radius: Int): ByteArray {
    if (radius <= 0) return m
    val tmp = ByteArray(w * h)
    val out = ByteArray(w * h)
    for (y in 0 until h) {
        for (x in 0 until w) {
            if (m[y * w + x].toInt() == 0) continue
            for (k in max(0, x - radius)..min(w - 1, x + radius)) tmp[y * w + k] = 1
        }
    }
    for (x in 0 until w) {
        for (y in 0 until h) {
            if (tmp[y * w + x].toInt() == 0) continue
            for (k in max(0, y - radius)..min(h - 1, y + radius)) out[k * w + x] = 1
        }
    }
    return out
}

/**
 * 实验（默认关）：裁块里本地主块（膨胀后）以外的像素涂成深灰。block 是已转正的裁块；
 * mask 是分析图尺寸的主块掩膜；srcW/srcH 是原图尺寸。
 */
fun uvMaskBlock(
    block: RGBImage, rect: IntRect, quarters: Int, mask: ByteArray, maskW: Int, maskH: Int,
    srcW: Int, srcH: Int, dilate: Int, fill: Float = 40f,
): RGBImage {
    val dm = dilateMask(mask, maskW, maskH, dilate)
    val out = RGBImage(block.r.copy(), block.g.copy(), block.b.copy())
    val bw = block.width.toDouble()
    val bh = block.height.toDouble()
    val sx = maskW.toDouble() / srcW.toDouble()
    val sy = maskH.toDouble() / srcH.toDouble()
    for (y in 0 until block.height) {
        for (x in 0 until block.width) {
            val pc = rotatePoint90(Pt(x.toDouble() + 0.5, y.toDouble() + 0.5), bw, bh, (4 - quarters) % 4)
            val mx = floor((pc.x + rect.x0.toDouble()) * sx).toInt()
            val my = floor((pc.y + rect.y0.toDouble()) * sy).toInt()
            val inside = mx >= 0 && my >= 0 && mx < maskW && my < maskH && dm[my * maskW + mx].toInt() != 0
            if (!inside) {
                val i = y * block.width + x
                out.r.data[i] = fill; out.g.data[i] = fill; out.b.data[i] = fill
            }
        }
    }
    return out
}

/**
 * 被画面裁掉的边往外长（默认关）。对每条边按 0.5% 一步把边往外推（网格线性外推），边中间 80% 上取 21 个点：
 * 一半以上出了画面 → 取这个外推量；画面内的点里在主块掩膜内的不到 60% → 页面到头了，不长（0）。
 * 返回上右下左的外推量（页面宽/高的比例），最多 maxGrow。
 */
fun growToFrame(
    m: PageMap, mask: ByteArray, maskW: Int, maskH: Int, srcW: Int, srcH: Int,
    maxGrow: Double = 0.2, step: Double = 0.005,
): DoubleArray {
    val ext = DoubleArray(4)
    val sx = maskW.toDouble() / srcW.toDouble()
    val sy = maskH.toDouble() / srcH.toDouble()
    for (side in 0 until 4) {
        var e = 0.0
        while (e + step <= maxGrow + 1e-9) {
            e += step
            var out = 0
            var inMask = 0
            var n = 0
            for (k in 0..20) {
                val a = 0.1 + 0.8 * k.toDouble() / 20.0
                val p = when (side) {
                    0 -> m.point(a, -e)
                    1 -> m.point(1 + e, a)
                    2 -> m.point(a, 1 + e)
                    else -> m.point(-e, a)
                }
                n += 1
                if (p.x < 0 || p.y < 0 || p.x >= srcW.toDouble() || p.y >= srcH.toDouble()) { out += 1; continue }
                val mx = (p.x * sx).toInt()
                val my = (p.y * sy).toInt()
                if (mx < maskW && my < maskH && mask[my * maskW + mx].toInt() != 0) inMask += 1
            }
            if (2 * out >= n) { ext[side] = e; break }
            val inFrame = n - out
            if (inFrame > 0 && inMask.toDouble() < 0.6 * inFrame.toDouble()) break
        }
    }
    return ext
}

/** 页面上来源落在照片外的像素（outW×outH），填纸色用。 */
fun offFrameMask(m: PageMap, outW: Int, outH: Int, srcW: Int, srcH: Int): BooleanArray {
    val r = BooleanArray(outW * outH)
    for (y in 0 until outH) {
        for (x in 0 until outW) {
            val p = m.point((x.toDouble() + 0.5) / outW.toDouble(), (y.toDouble() + 0.5) / outH.toDouble())
            r[y * outW + x] = p.x < 0 || p.y < 0 || p.x >= srcW.toDouble() || p.y >= srcH.toDouble()
        }
    }
    return r
}

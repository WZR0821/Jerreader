// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第一段）—— 像素缓冲与基础运算。
// 对应 Swift: ScanImage.swift。只用 Kotlin 标准库（commonMain），不碰 java.* 和 Android API。
//
// 约定同 Swift 参考实现（KOTLIN-PORT.md 第 2、4 节）：
// - 行优先的 FloatArray；彩色图是 r、g、b 三个平面，量纲 0–255。
// - 连续坐标：像素 (i, j) 占 [i, i+1)×[j, j+1)，中心在 (i+0.5, j+0.5)。
// - 像素运算 Float，几何 Double。浮点字面量一律写 `0.5f` 这种 Float 形式。
// - 取整：Swift 的 rounded() 是 .5 远离零，Kotlin 的 round() 是四舍六入五成双，不能用 —— 用下面的 roundAway。

package com.jerreader.shared.scan

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Swift `Double.rounded()`：四舍五入，.5 远离零。 */
fun roundAway(x: Double): Double {
    if (x >= 0.0) {
        val f = floor(x)
        return if (x - f >= 0.5) f + 1.0 else f
    }
    val ax = -x
    val f = floor(ax)
    return -(if (ax - f >= 0.5) f + 1.0 else f)
}

/** Swift `Float.rounded()`：四舍五入，.5 远离零。 */
fun roundAway(x: Float): Float {
    if (x >= 0f) {
        val f = floor(x)
        return if (x - f >= 0.5f) f + 1f else f
    }
    val ax = -x
    val f = floor(ax)
    return -(if (ax - f >= 0.5f) f + 1f else f)
}

/** 单通道浮点图。 */
class Plane(val width: Int, val height: Int, val data: FloatArray) {
    constructor(width: Int, height: Int) : this(width, height, FloatArray(width * height))

    init {
        require(data.size == width * height) { "Plane: data.size ${data.size} != ${width}x$height" }
    }

    operator fun get(x: Int, y: Int): Float = data[y * width + x]
    operator fun set(x: Int, y: Int, v: Float) { data[y * width + x] = v }

    /** 钳到边界的取值。 */
    fun at(x: Int, y: Int): Float {
        val xx = if (x < 0) 0 else if (x >= width) width - 1 else x
        val yy = if (y < 0) 0 else if (y >= height) height - 1 else y
        return data[yy * width + xx]
    }

    /** 双线性取样，(x, y) 是连续坐标（像素中心在 +0.5），全程 Float。 */
    fun sample(x: Float, y: Float): Float {
        val fx = x - 0.5f
        val fy = y - 0.5f
        val x0f = floor(fx)
        val y0f = floor(fy)
        val ax = fx - x0f
        val ay = fy - y0f
        val x0 = x0f.toInt()
        val y0 = y0f.toInt()
        val v00 = at(x0, y0)
        val v10 = at(x0 + 1, y0)
        val v01 = at(x0, y0 + 1)
        val v11 = at(x0 + 1, y0 + 1)
        val top = v00 + (v10 - v00) * ax
        val bot = v01 + (v11 - v01) * ax
        return top + (bot - top) * ay
    }

    fun copy(): Plane = Plane(width, height, data.copyOf())
}

/** 彩色图：三个平面。 */
class RGBImage(val r: Plane, val g: Plane, val b: Plane) {
    val width: Int get() = r.width
    val height: Int get() = r.height

    /** 从 8 位 RGBA（无预乘）建图；每个像素 4 个字节，按 0–255 的 Int 给。 */
    companion object {
        fun fromRGBA(rgba: ByteArray, width: Int, height: Int): RGBImage {
            val n = width * height
            val rr = FloatArray(n)
            val gg = FloatArray(n)
            val bb = FloatArray(n)
            for (i in 0 until n) {
                rr[i] = (rgba[4 * i].toInt() and 0xFF).toFloat()
                gg[i] = (rgba[4 * i + 1].toInt() and 0xFF).toFloat()
                bb[i] = (rgba[4 * i + 2].toInt() and 0xFF).toFloat()
            }
            return RGBImage(Plane(width, height, rr), Plane(width, height, gg), Plane(width, height, bb))
        }

        /** 从 Android 的 ARGB_8888 `getPixels` 数组（每个 Int 是 0xAARRGGBB）建图。 */
        fun fromArgbInts(px: IntArray, width: Int, height: Int): RGBImage {
            val n = width * height
            val rr = FloatArray(n)
            val gg = FloatArray(n)
            val bb = FloatArray(n)
            for (i in 0 until n) {
                val p = px[i]
                rr[i] = ((p shr 16) and 0xFF).toFloat()
                gg[i] = ((p shr 8) and 0xFF).toFloat()
                bb[i] = (p and 0xFF).toFloat()
            }
            return RGBImage(Plane(width, height, rr), Plane(width, height, gg), Plane(width, height, bb))
        }
    }

    /** 转回 8 位 RGBA（四舍五入、钳到 0–255，alpha=255）。 */
    fun toRGBA(): ByteArray {
        val n = width * height
        val out = ByteArray(n * 4)
        for (i in 0 until n) {
            out[4 * i] = clampByte(r.data[i]).toByte()
            out[4 * i + 1] = clampByte(g.data[i]).toByte()
            out[4 * i + 2] = clampByte(b.data[i]).toByte()
            out[4 * i + 3] = 255.toByte()
        }
        return out
    }

    /** 转成 ARGB_8888 的 Int 数组（给 `Bitmap.setPixels`）。 */
    fun toArgbInts(): IntArray {
        val n = width * height
        val out = IntArray(n)
        for (i in 0 until n) {
            out[i] = (0xFF shl 24) or (clampByte(r.data[i]) shl 16) or (clampByte(g.data[i]) shl 8) or clampByte(b.data[i])
        }
        return out
    }

    /** 亮度，Rec.601 权重，Float，按 0.299 r + 0.587 g + 0.114 b 的顺序加。 */
    fun luma(): Plane {
        val out = FloatArray(width * height)
        for (i in out.indices) out[i] = 0.299f * r.data[i] + 0.587f * g.data[i] + 0.114f * b.data[i]
        return Plane(width, height, out)
    }

    fun map(f: (Plane) -> Plane): RGBImage = RGBImage(f(r), f(g), f(b))
}

/** 0–255 的整数；非正和 NaN → 0，≥255 → 255，其余 `Int(v + 0.5)`（截断）。 */
fun clampByte(v: Float): Int {
    if (!(v > 0f)) return 0
    if (v >= 255f) return 255
    return (v + 0.5f).toInt()
}

// MARK: - 缩放

/**
 * 精确面积平均缩小（每个输出像素 = 它覆盖的源区域的加权平均），先横后竖。
 * 尺寸相同原样返回（同一个对象）。放大也能算（r5 的 uvModelInput 走放大），权重通式不变。
 */
fun areaResize(p: Plane, dw: Int, dh: Int): Plane {
    require(dw >= 1 && dh >= 1)
    if (dw == p.width && dh == p.height) return p
    val horiz = AreaWeights.compute(p.width, dw)
    val vert = AreaWeights.compute(p.height, dh)
    val tmp = FloatArray(dw * p.height)
    val src = p.data
    for (y in 0 until p.height) {
        val row = y * p.width
        for (x in 0 until dw) {
            var acc = 0f
            val idx = horiz.idx[x]
            val wts = horiz.w[x]
            for (k in idx.indices) acc += src[row + idx[k]] * wts[k]
            tmp[y * dw + x] = acc
        }
    }
    val out = FloatArray(dw * dh)
    for (y in 0 until dh) {
        val idx = vert.idx[y]
        val wts = vert.w[y]
        val drow = y * dw
        for (k in idx.indices) {
            val srow = idx[k] * dw
            val wv = wts[k]
            for (x in 0 until dw) out[drow + x] += tmp[srow + x] * wv
        }
    }
    return Plane(dw, dh, out)
}

/** 输出第 j 格覆盖源区间 [j·s, (j+1)·s)，s = src/dst（Double）；权重 = 重叠长度 / s，算完存成 Float。 */
class AreaWeights(val idx: Array<IntArray>, val w: Array<FloatArray>) {
    companion object {
        fun compute(src: Int, dst: Int): AreaWeights {
            val s = src.toDouble() / dst.toDouble()
            val idxs = ArrayList<IntArray>(dst)
            val ws = ArrayList<FloatArray>(dst)
            for (j in 0 until dst) {
                val a = j.toDouble() * s
                val b = (j + 1).toDouble() * s
                val li = ArrayList<Int>()
                val lw = ArrayList<Float>()
                var i = floor(a).toInt()
                while (i.toDouble() < b && i < src) {
                    val lo = max(a, i.toDouble())
                    val hi = min(b, (i + 1).toDouble())
                    if (hi > lo) { li.add(i); lw.add(((hi - lo) / s).toFloat()) }
                    i += 1
                }
                if (li.isEmpty()) { li.add(min(src - 1, a.toInt())); lw.add(1f) }
                idxs.add(li.toIntArray())
                ws.add(lw.toFloatArray())
            }
            return AreaWeights(idxs.toTypedArray(), ws.toTypedArray())
        }
    }
}

/** 双线性缩放（放大或轻微缩小）。 */
fun bilinearResize(p: Plane, dw: Int, dh: Int): Plane {
    val out = FloatArray(dw * dh)
    val sx = p.width.toFloat() / dw.toFloat()
    val sy = p.height.toFloat() / dh.toFloat()
    for (y in 0 until dh) {
        val fy = (y.toFloat() + 0.5f) * sy
        for (x in 0 until dw) out[y * dw + x] = p.sample((x.toFloat() + 0.5f) * sx, fy)
    }
    return Plane(dw, dh, out)
}

/** 按长边缩小后的尺寸（四舍五入，至少 1）；长边 ≤ longSide 原样。 */
fun fitLongSide(w: Int, h: Int, longSide: Int): Pair<Int, Int> {
    val m = max(w, h)
    if (m <= longSide) return Pair(w, h)
    val s = longSide.toDouble() / m.toDouble()
    return Pair(max(1, roundAway(w.toDouble() * s).toInt()), max(1, roundAway(h.toDouble() * s).toInt()))
}

// MARK: - 滤波

/** 可分离高斯模糊，核半径 ceil(3σ)，边界钳到边，先横后竖，核先求和再除。σ ≤ 0 原样返回。 */
fun gaussianBlur(p: Plane, sigma: Float): Plane {
    if (sigma <= 0f) return p
    val r = ceil(3f * sigma).toInt()
    val k = FloatArray(2 * r + 1)
    var sum = 0f
    for (i in -r..r) {
        val v = exp(-(i * i).toFloat() / (2f * sigma * sigma))
        k[i + r] = v
        sum += v
    }
    for (i in k.indices) k[i] = k[i] / sum
    val w = p.width
    val h = p.height
    val tmp = FloatArray(w * h)
    val src = p.data
    for (y in 0 until h) {
        val row = y * w
        for (x in 0 until w) {
            var acc = 0f
            for (i in -r..r) {
                var xx = x + i
                if (xx < 0) xx = 0 else if (xx >= w) xx = w - 1
                acc += src[row + xx] * k[i + r]
            }
            tmp[row + x] = acc
        }
    }
    val out = FloatArray(w * h)
    for (y in 0 until h) {
        val drow = y * w
        for (i in -r..r) {
            var yy = y + i
            if (yy < 0) yy = 0 else if (yy >= h) yy = h - 1
            val kv = k[i + r]
            val srow = yy * w
            for (x in 0 until w) out[drow + x] += tmp[srow + x] * kv
        }
    }
    return Plane(w, h, out)
}

/** 盒式均值（窗口 (2r+1)²，边界按实际覆盖的像素数平均）；积分图是 Double，输出 Float。 */
fun boxMean(p: Plane, r: Int): Plane {
    val w = p.width
    val h = p.height
    val integ = DoubleArray((w + 1) * (h + 1))
    for (y in 0 until h) {
        var rowSum = 0.0
        for (x in 0 until w) {
            rowSum += p.data[y * w + x].toDouble()
            integ[(y + 1) * (w + 1) + x + 1] = integ[y * (w + 1) + x + 1] + rowSum
        }
    }
    val out = FloatArray(w * h)
    for (y in 0 until h) {
        val y0 = max(0, y - r)
        val y1 = min(h, y + r + 1)
        for (x in 0 until w) {
            val x0 = max(0, x - r)
            val x1 = min(w, x + r + 1)
            val s = integ[y1 * (w + 1) + x1] - integ[y0 * (w + 1) + x1] - integ[y1 * (w + 1) + x0] + integ[y0 * (w + 1) + x0]
            out[y * w + x] = (s / ((x1 - x0) * (y1 - y0)).toDouble()).toFloat()
        }
    }
    return Plane(w, h, out)
}

class Gradient(val gx: Plane, val gy: Plane)

/** Sobel 梯度（除以 8），边界钳到边。 */
fun sobel(p: Plane): Gradient {
    val w = p.width
    val h = p.height
    val gx = FloatArray(w * h)
    val gy = FloatArray(w * h)
    for (y in 0 until h) {
        for (x in 0 until w) {
            val a = p.at(x - 1, y - 1)
            val b = p.at(x, y - 1)
            val c = p.at(x + 1, y - 1)
            val d = p.at(x - 1, y)
            val f = p.at(x + 1, y)
            val g = p.at(x - 1, y + 1)
            val hh = p.at(x, y + 1)
            val i = p.at(x + 1, y + 1)
            gx[y * w + x] = ((c + 2f * f + i) - (a + 2f * d + g)) / 8f
            gy[y * w + x] = ((g + 2f * hh + i) - (a + 2f * b + c)) / 8f
        }
    }
    return Gradient(Plane(w, h, gx), Plane(w, h, gy))
}

/** 百分位数（排序版）：`idx = Int((Float(n-1) * q).rounded())` 夹在 [0, n-1]；空数组返回 0。 */
fun percentile(v: FloatArray, q: Float): Float {
    if (v.isEmpty()) return 0f
    val s = v.copyOf()
    s.sort()
    val idx = min(s.size - 1, max(0, roundAway((s.size - 1).toFloat() * q).toInt()))
    return s[idx]
}

/** 直方图法的百分位（值域 0–255，256 格）；格号用截断，`target = Int(Float(n-1) * q)`；n = 0 返回 0。 */
fun percentile255(v: FloatArray, q: Float, mask: BooleanArray? = null): Float {
    val hist = IntArray(256)
    var n = 0
    for (i in v.indices) {
        if (mask != null && !mask[i]) continue
        val b = max(0f, min(255f, v[i])).toInt()
        hist[b] += 1
        n += 1
    }
    if (n == 0) return 0f
    val target = ((n - 1).toFloat() * q).toInt()
    var acc = 0
    for (b in 0 until 256) {
        acc += hist[b]
        if (acc > target) return b.toFloat()
    }
    return 255f
}

// MARK: - 旋转（90° 的整数倍，无插值）

/** 顺时针转 quarters×90°。 */
fun rotate90(p: Plane, quarters: Int): Plane {
    val q = ((quarters % 4) + 4) % 4
    if (q == 0) return p
    val w = p.width
    val h = p.height
    val nw = if (q == 2) w else h
    val nh = if (q == 2) h else w
    val out = FloatArray(nw * nh)
    for (y in 0 until h) {
        for (x in 0 until w) {
            val v = p.data[y * w + x]
            val nx: Int
            val ny: Int
            when (q) {
                1 -> { nx = h - 1 - y; ny = x }
                2 -> { nx = w - 1 - x; ny = h - 1 - y }
                else -> { nx = y; ny = w - 1 - x }
            }
            out[ny * nw + nx] = v
        }
    }
    return Plane(nw, nh, out)
}

fun rotate90(img: RGBImage, quarters: Int): RGBImage = img.map { rotate90(it, quarters) }

/** 连续坐标下，顺时针转 quarters×90° 后点的新坐标（w、h 为旋转前的图宽高）。 */
fun rotatePoint90(p: Pt, w: Double, h: Double, quarters: Int): Pt = when (((quarters % 4) + 4) % 4) {
    1 -> Pt(h - p.y, p.x)
    2 -> Pt(w - p.x, h - p.y)
    3 -> Pt(p.y, w - p.x)
    else -> p
}

/** 截取矩形 [x0, x0+w) × [y0, y0+h)，越界部分钳到边。 */
fun crop(p: Plane, x0: Int, y0: Int, w: Int, h: Int): Plane {
    val out = FloatArray(w * h)
    for (y in 0 until h) for (x in 0 until w) out[y * w + x] = p.at(x0 + x, y0 + y)
    return Plane(w, h, out)
}

/** 掩膜（0/1 字节）的读取：非 0 为真。 */
fun ByteArray.on(i: Int): Boolean = this[i].toInt() != 0


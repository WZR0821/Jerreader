package com.jerreader.shared.scan

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.math.max

/** 测试专用：PNG 解码只在这里（javax.imageio），核心代码里没有。 */
object Fx {
    /** 样例在仓库 shared/parity/scan/（两端共用）；Gradle 从 shared 模块目录跑测试，也往上找，从仓库根跑同样找得到。 */
    val dir: File = run {
        System.getProperty("scan.fixtures")?.let { return@run File(it) }
        var d: File? = File("").absoluteFile
        while (d != null) {
            for (c in listOf(File(d, "parity/scan"), File(d, "shared/parity/scan"))) {
                if (File(c, "functions.json").isFile) return@run c
            }
            d = d.parentFile
        }
        error("找不到 shared/parity/scan（从 ${File("").absolutePath} 往上）")
    }

    fun file(name: String) = File(dir, name)
    fun json(name: String): JSONObject = JSONObject(file(name).readText())

    /** 无色彩管理地读 8 位 PNG：直接取 raster 样本；灰度图三通道相同；调色板图走 getRGB。 */
    fun loadPng(f: File): RGBImage {
        val img = ImageIO.read(f) ?: error("读不了 ${f.path}")
        val w = img.width
        val h = img.height
        val n = w * h
        val r = FloatArray(n)
        val g = FloatArray(n)
        val b = FloatArray(n)
        val ras = img.raster
        val cm = img.colorModel
        if (cm is java.awt.image.IndexColorModel) {
            for (y in 0 until h) for (x in 0 until w) {
                val p = img.getRGB(x, y)
                r[y * w + x] = ((p shr 16) and 0xFF).toFloat(); g[y * w + x] = ((p shr 8) and 0xFF).toFloat(); b[y * w + x] = (p and 0xFF).toFloat()
            }
        } else {
            val bands = ras.numBands
            val px = IntArray(bands)
            for (y in 0 until h) for (x in 0 until w) {
                ras.getPixel(x, y, px)
                if (bands >= 3) { r[y * w + x] = px[0].toFloat(); g[y * w + x] = px[1].toFloat(); b[y * w + x] = px[2].toFloat() }
                else { r[y * w + x] = px[0].toFloat(); g[y * w + x] = px[0].toFloat(); b[y * w + x] = px[0].toFloat() }
            }
        }
        return RGBImage(Plane(w, h, r), Plane(w, h, g), Plane(w, h, b))
    }
}

fun JSONArray.doubles(): DoubleArray = DoubleArray(length()) { getDouble(it) }
fun JSONArray.ints(): IntArray = IntArray(length()) { getInt(it) }
fun JSONArray.pts(): List<Pt> = (0 until length()).map { val a = getJSONArray(it); Pt(a.getDouble(0), a.getDouble(1)) }
fun JSONArray.bools(): List<Boolean> = (0 until length()).map { getBoolean(it) }
fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }

/** 相对误差（分母取 max(|expected|, 1)）。 */
fun relErr(a: Double, e: Double): Double = abs(a - e) / max(abs(e), 1.0)

fun maxRelErr(a: FloatArray, e: DoubleArray): Double {
    require(a.size == e.size) { "长度 ${a.size} != ${e.size}" }
    var m = 0.0
    for (i in a.indices) m = max(m, relErr(a[i].toDouble(), e[i]))
    return m
}

fun maxPtDist(a: List<Pt>, e: List<Pt>): Double {
    require(a.size == e.size)
    var m = 0.0
    for (i in a.indices) m = max(m, a[i].dist(e[i]))
    return m
}

/** RGB 三通道平均绝对差（要求尺寸相同）。 */
fun meanAbsDiff(a: RGBImage, b: RGBImage, x0: Int = 0, y0: Int = 0, x1: Int = a.width, y1: Int = a.height): Double {
    require(a.width == b.width && a.height == b.height)
    var s = 0.0
    var n = 0L
    for (y in y0 until y1) for (x in x0 until x1) {
        val i = y * a.width + x
        s += abs(a.r.data[i] - b.r.data[i]) + abs(a.g.data[i] - b.g.data[i]) + abs(a.b.data[i] - b.b.data[i])
        n += 3
    }
    return s / n
}

/** 把图四舍五入到 8 位再比（和 Swift 写 PNG 时一致）。 */
fun quantized(img: RGBImage): RGBImage = img.map { p -> Plane(p.width, p.height, FloatArray(p.data.size) { clampByte(p.data[it]).toFloat() }) }

/** 不依赖 kotlinx.coroutines 跑一个不真正挂起的 suspend 块（测试里的注入接口都是同步返回的）。 */
fun <T> runSuspend(block: suspend () -> T): T {
    var result: Result<T>? = null
    block.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
    return (result ?: error("协程没有同步完成")).getOrThrow()
}

/** 掩膜（0/1 逐字节）的 FNV-1a 64 位哈希，16 位小写十六进制。 */
fun fnvHash(b: ByteArray): String {
    var h = -3750763034362895579L // 14695981039346656037
    for (x in b) { h = h xor (x.toLong() and 0xFF); h *= 1099511628211L }
    return java.lang.Long.toHexString(h).padStart(16, '0')
}

fun maskSummary(m: BooleanArray, w: Int, h: Int): Triple<Int, List<Int>, String> {
    var x0 = w; var y0 = h; var x1 = -1; var y1 = -1; var n = 0
    for (y in 0 until h) for (x in 0 until w) if (m[y * w + x]) { n += 1; x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y) }
    return Triple(n, if (x1 < 0) emptyList() else listOf(x0, y0, x1, y1), fnvHash(ByteArray(m.size) { if (m[it]) 1 else 0 }))
}

fun maskRows(m: BooleanArray, w: Int, h: Int): List<String> = (0 until h).map { y -> (0 until w).joinToString("") { if (m[y * w + it]) "1" else "0" } }

fun RGBImage.px(x: Int, y: Int): DoubleArray = doubleArrayOf(r[x, y].toDouble(), g[x, y].toDouble(), b[x, y].toDouble())

fun RGBImage.means(): DoubleArray = doubleArrayOf(
    r.data.sumOf { it.toDouble() } / r.data.size, g.data.sumOf { it.toDouble() } / g.data.size, b.data.sumOf { it.toDouble() } / b.data.size)

fun solid(w: Int, h: Int, r: Float, g: Float, b: Float): RGBImage =
    RGBImage(Plane(w, h, FloatArray(w * h) { r }), Plane(w, h, FloatArray(w * h) { g }), Plane(w, h, FloatArray(w * h) { b }))

/** 填矩形 [x0,x1) × [y0,y1)。 */
fun RGBImage.rect(x0: Int, y0: Int, x1: Int, y1: Int, c: FloatArray) {
    for (y in maxOf(0, y0) until minOf(height, y1)) for (x in maxOf(0, x0) until minOf(width, x1)) {
        r[x, y] = c[0]; g[x, y] = c[1]; b[x, y] = c[2]
    }
}

fun RGBImage.copyImg(): RGBImage = RGBImage(r.copy(), g.copy(), b.copy())

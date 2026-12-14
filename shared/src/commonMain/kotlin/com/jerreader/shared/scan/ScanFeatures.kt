// Jerreader 2.10.0 拍照扫描 Kotlin 移植（第一段）—— 分析用特征图。
// 对应 Swift: ScanFeatures.swift。
//
// L 亮度；Y = (R+G)/2 − B；A = R − G；T = |L − 高斯(L, σ=2)| 的 7×7 均值。
// 每个特征先做 σ=1.2 的高斯平滑，再在边两侧取样比较。

package com.jerreader.shared.scan

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** 四个 Float 的特征向量（Swift 里是 (Float, Float, Float, Float) 元组）。 */
class F4(val a: Float, val b: Float, val c: Float, val d: Float)

class FeatureMaps(img: RGBImage) {
    val width: Int = img.width
    val height: Int = img.height
    val L: Plane
    val Y: Plane
    val A: Plane
    val T: Plane
    /** 合成梯度（取 L 与 2Y 中更强的那个）。 */
    val gx: Plane
    val gy: Plane
    val mag: Plane
    /** 背景判定用的 7×7 局部统计：均值亮度、局部亮度标准差、均值黄蓝、均值红绿。 */
    val bL: Plane
    val bS: Plane
    val bY: Plane
    val bA: Plane

    /** 皮肤（手指）判定开关；背景本身是肤色（木桌）时调用方关掉。 */
    var skinEnabled = true

    init {
        val n = width * height
        val L0 = img.luma()
        val y0 = Plane(width, height)
        val a0 = Plane(width, height)
        for (i in 0 until n) {
            val r = img.r.data[i]
            val g = img.g.data[i]
            val b = img.b.data[i]
            y0.data[i] = (r + g) / 2f - b
            a0.data[i] = r - g
        }
        val hp = gaussianBlur(L0, 2f)
        val dev = Plane(width, height)
        for (i in 0 until n) dev.data[i] = abs(L0.data[i] - hp.data[i])
        T = boxMean(dev, 3)
        val lS = gaussianBlur(L0, 1.2f)
        val yS = gaussianBlur(y0, 1.2f)
        L = lS
        Y = yS
        A = gaussianBlur(a0, 1.2f)
        val lg = sobel(lS)
        val y2 = Plane(width, height, FloatArray(n) { yS.data[it] * 2f })
        val cg = sobel(y2)
        val gxx = Plane(width, height)
        val gyy = Plane(width, height)
        val m = Plane(width, height)
        for (i in 0 until n) {
            val lx = lg.gx.data[i]
            val ly = lg.gy.data[i]
            val cx = cg.gx.data[i]
            val cy = cg.gy.data[i]
            val ml = lx * lx + ly * ly
            val mc = cx * cx + cy * cy
            if (ml >= mc) {
                gxx.data[i] = lx; gyy.data[i] = ly; m.data[i] = sqrt(ml)
            } else {
                gxx.data[i] = cx; gyy.data[i] = cy; m.data[i] = sqrt(mc)
            }
        }
        gx = gxx
        gy = gyy
        mag = m
        val bLm = boxMean(L0, 3)
        bL = bLm
        val sq = Plane(width, height, FloatArray(n) { L0.data[it] * L0.data[it] })
        val m2 = boxMean(sq, 3)
        val sd = Plane(width, height)
        for (i in 0 until n) sd.data[i] = sqrt(max(0f, m2.data[i] - bLm.data[i] * bLm.data[i]))
        bS = sd
        bY = boxMean(y0, 3)
        bA = boxMean(a0, 3)
    }

    fun bgFeature(x: Int, y: Int): F4 = F4(bL[x, y], bS[x, y], bY[x, y], bA[x, y])

    /** 点 (x, y)（连续坐标）的特征向量（双线性）：L、Y、A、T。 */
    fun feature(x: Float, y: Float): F4 = F4(L.sample(x, y), Y.sample(x, y), A.sample(x, y), T.sample(x, y))

    /** 皮肤判定：A > 28 && Y > 30 && 60 < L < 235（平滑后的 L/Y/A，钳边取值）。 */
    fun isSkin(x: Int, y: Int): Boolean {
        if (!skinEnabled) return false
        val a = A.at(x, y)
        val yy = Y.at(x, y)
        val l = L.at(x, y)
        return a > 28f && yy > 30f && l > 60f && l < 235f
    }

    companion object {
        const val wL: Float = 1f
        const val wY: Float = 2f
        const val wA: Float = 2f
        const val wT: Float = 1.5f

        /** 背景特征距离：亮度 1、标准差 1.2、颜色各 2。 */
        fun bgDistance(a: F4, b: F4): Float =
            abs(a.a - b.a) + 1.2f * abs(a.b - b.b) + 2f * abs(a.c - b.c) + 2f * abs(a.d - b.d)

        /** 合成对比度：L 1、Y 2、A 2、T 1.5（L1 距离）。 */
        fun distance(a: F4, b: F4): Float =
            wL * abs(a.a - b.a) + wY * abs(a.b - b.b) + wA * abs(a.c - b.c) + wT * abs(a.d - b.d)
    }
}

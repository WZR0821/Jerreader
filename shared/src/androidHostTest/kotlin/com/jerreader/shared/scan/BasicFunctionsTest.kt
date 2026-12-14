package com.jerreader.shared.scan

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** functions.json 里本段函数的全部用例（estimatePaperWhite 属第二段的 Enhance）。 */
class BasicFunctionsTest {
    private val fn = Fx.json("functions.json")

    private fun ramp7x5() = Plane(7, 5, FloatArray(35) { (it * 7 % 255).toFloat() })

    @Test fun areaResize_7x5_to_3x2() {
        val o = fn.getJSONObject("areaResize_7x5_to_3x2")
        val input = o.getJSONArray("input").doubles()
        val p = Plane(7, 5, FloatArray(35) { input[it].toFloat() })
        val r = areaResize(p, 3, 2)
        val e = o.getJSONArray("output").doubles()
        val m = maxRelErr(r.data, e)
        println("areaResize_7x5_to_3x2 最大相对误差 $m  ${r.data.toList()}")
        assertEquals(3, r.width); assertEquals(2, r.height)
        assertTrue(m <= 1e-5, "相对误差 $m")
    }

    @Test fun areaResize_sameSizeReturnsSameObject() {
        val p = ramp7x5()
        assertTrue(areaResize(p, 7, 5) === p)
    }

    @Test fun bilinearSample_ramp() {
        val p = ramp7x5()
        val cases = fn.getJSONArray("bilinearSample_ramp")
        var worst = 0.0
        for (i in 0 until cases.length()) {
            val c = cases.getJSONArray(i)
            val v = p.sample(c.getDouble(0).toFloat(), c.getDouble(1).toFloat())
            worst = maxOf(worst, relErr(v.toDouble(), c.getDouble(2)))
        }
        println("bilinearSample_ramp 最大相对误差 $worst")
        assertTrue(worst <= 1e-5, "相对误差 $worst")
    }

    @Test fun boxMean_ramp_r1() {
        val e = fn.getJSONArray("boxMean_ramp_r1").doubles()
        val r = boxMean(ramp7x5(), 1)
        val m = maxRelErr(r.data, e)
        println("boxMean_ramp_r1 最大相对误差 $m")
        assertTrue(m <= 1e-5, "相对误差 $m")
    }

    @Test fun gaussianBlur_delta9x9_sigma1_2_row4() {
        val delta = Plane(9, 9)
        delta.data[40] = 255f
        val r = gaussianBlur(delta, 1.2f)
        val e = fn.getJSONArray("gaussianBlur_delta9x9_sigma1.2_row4").doubles()
        val row = r.data.copyOfRange(36, 45)
        val m = maxRelErr(row, e)
        println("gaussianBlur 最大相对误差 $m")
        assertTrue(m <= 1e-5, "相对误差 $m")
    }

    @Test fun homography_unit_to_quad() {
        val o = fn.getJSONObject("homography_unit_to_quad")
        val dst = o.getJSONArray("quad").pts()
        val h = assertNotNull(Homography.from(listOf(Pt(0.0, 0.0), Pt(1.0, 0.0), Pt(1.0, 1.0), Pt(0.0, 1.0)), dst))
        val e = o.getJSONArray("h").doubles()
        var worst = 0.0
        for (i in 0 until 9) worst = maxOf(worst, relErr(h.h[i], e[i]))
        for ((key, p) in listOf("apply(0.5,0.5)" to Pt(0.5, 0.5), "apply(0.25,0.8)" to Pt(0.25, 0.8))) {
            val a = o.getJSONArray(key).doubles()
            val r = h.apply(p)
            worst = maxOf(worst, relErr(r.x, a[0]), relErr(r.y, a[1]))
        }
        println("homography 最大相对误差 $worst")
        assertTrue(worst <= 1e-9, "相对误差 $worst")
    }

    @Test fun percentile_cases() {
        val o = fn.getJSONObject("percentile")
        val v = FloatArray(10) { o.getJSONArray("input").getDouble(it).toFloat() }
        assertEquals(o.getDouble("q0.1").toFloat(), percentile(v, 0.1f))
        assertEquals(o.getDouble("q0.5").toFloat(), percentile(v, 0.5f))
        assertEquals(o.getDouble("q0.9").toFloat(), percentile(v, 0.9f))
    }

    @Test fun robustFitLine_c3() {
        val o = fn.getJSONObject("robustFitLine_c3")
        val pts = o.getJSONArray("points").pts()
        val r = assertNotNull(robustFitLine(pts, 3.0))
        val worst = maxOf(relErr(r.line.nx, o.getDouble("nx")), relErr(r.line.ny, o.getDouble("ny")),
            relErr(r.line.rho, o.getDouble("rho")), relErr(r.inlierRatio, o.getDouble("inlierRatio")))
        println("robustFitLine 最大相对误差 $worst")
        assertTrue(worst <= 1e-9, "相对误差 $worst")
    }

    @Test fun rotate90_3x2() {
        val cases = fn.getJSONArray("rotate90_3x2")
        val src = Plane(3, 2, floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f))
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val r = rotate90(src, c.getInt("q"))
            assertEquals(c.getInt("w"), r.width)
            assertEquals(c.getInt("h"), r.height)
            assertContentEquals(FloatArray(6) { c.getJSONArray("data").getDouble(it).toFloat() }, r.data)
        }
    }
}

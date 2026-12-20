package com.jerreader.shared.scan

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** functions-manual.json：userDetection、findPageQuad（含找不到页面）、默认值，以及各场景 auto / user 的检测量。 */
class ManualFixtureTest {
    private val m = Fx.json("functions-manual.json")

    @Test fun quadGuessDefaults() {
        val d = m.getJSONObject("quadGuessDefaults")
        val p = QuadGuessParams()
        assertEquals(d.getDouble("minConfidence"), p.minConfidence)
        assertEquals(d.getDouble("fingerInside"), p.fingerInside)
    }

    @Test fun scanOptionsDefaults() {
        val d = m.getJSONObject("scanOptionsDefaults")
        val o = ScanOptions()
        assertEquals(d.getBoolean("gutterClip"), o.gutterClip)
        assertEquals(d.getDouble("gutterClipTol"), o.gutterClipTol)
        assertEquals(d.getBoolean("keepDebug"), o.keepDebug)
        assertEquals(d.getInt("workLong"), o.workLong)
        assertNull(o.userQuad)
    }

    private fun sideCheck(name: String, which: String, s: SideFit, e: JSONObject) {
        assertEquals(e.getBoolean("border"), s.border, "$name $which border")
        assertEquals(e.getBoolean("curved"), s.curved, "$name $which curved")
        assertEquals(e.getDouble("support"), s.support, "$name $which support")
        val pts = e.getJSONArray("points").pts()
        assertEquals(pts.size, s.curve.points.size, "$name $which 点数")
        assertTrue(maxPtDist(s.curve.points, pts) < 1e-9, "$name $which 点")
    }

    @Test fun userDetection_cases() {
        val arr = m.getJSONArray("userDetection")
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            val name = e.getString("name")
            val ws = e.getJSONArray("workSize").ints()
            val q = Quad(e.getJSONArray("quad").pts())
            var base: PageDetection? = null
            if (e.getBoolean("hasBase")) {
                // 底座：随便四条边（border 全真、弯曲、score 7、method lines），只有掩膜和 gutterSide 会被借走
                val c = q.corners
                val side = SideFit(EdgeCurve(listOf(c[0], Pt(1.0, 1.0), c[1])), 0.3, true, true)
                val b = PageDetection(Quad(c.map { it * 2.0 }), side, side, side, side, 7.0, q, listOf(7.0, 7.0, 7.0, 7.0), 0.5)
                b.method = "lines"
                b.gutterSide = e.getInt("gutterSide")
                val a = e.getJSONArray("analysisSize").ints()
                b.analysisSize = Pair(a[0], a[1])
                b.bgMask = ByteArray(e.getJSONArray("bgMask").length()) { e.getJSONArray("bgMask").getInt(it).toByte() }
                b.mainMask = ByteArray(e.getJSONArray("mainMask").length()) { e.getJSONArray("mainMask").getInt(it).toByte() }
                b.skinMask = ByteArray(e.getJSONArray("skinMask").length()) { e.getJSONArray("skinMask").getInt(it).toByte() }
                base = b
            }
            val d = userDetection(q, base, ws[0], ws[1])
            assertEquals(e.getString("method"), d.method, name)
            assertEquals(e.getDouble("score"), d.score, name)
            assertEquals(e.getJSONArray("sideScores").doubles().toList(), d.sideScores, name)
            assertEquals(e.getDouble("extensionPenalty"), d.extensionPenalty, name)
            assertEquals(e.getBoolean("coarseEqualsQuad"), d.coarse == d.quad, name)
            sideCheck(name, "top", d.top, e.getJSONObject("top"))
            sideCheck(name, "right", d.right, e.getJSONObject("right"))
            sideCheck(name, "bottom", d.bottom, e.getJSONObject("bottom"))
            sideCheck(name, "left", d.left, e.getJSONObject("left"))
            assertEquals(e.getInt("gutterSide"), d.gutterSide, name)
            val a = e.getJSONArray("analysisSize").ints()
            assertEquals(listOf(a[0], a[1]), listOf(d.analysisSize.first, d.analysisSize.second), name)
            assertEquals(e.getJSONArray("bgMask").length(), d.bgMask.size, "$name bgMask")
            assertEquals(e.getJSONArray("mainMask").length(), d.mainMask.size, "$name mainMask")
            assertEquals(e.getJSONArray("skinMask").length(), d.skinMask.size, "$name skinMask")
            for (k in 0 until d.skinMask.size) assertEquals(e.getJSONArray("skinMask").getInt(k), d.skinMask[k].toInt(), "$name skinMask[$k]")
            assertEquals(e.getBoolean("pageMapIsQuadMap"), d.pageMap() is QuadMap, name)
        }
    }

    @Test fun findPageQuadBlank() {
        val e = m.getJSONObject("findPageQuadBlank")
        val img = Fx.loadPng(Fx.file(e.getString("image")))
        val g = findPageQuad(img)
        assertEquals(e.getJSONArray("reasons").strings(), g.reasons)
        assertEquals(e.getBoolean("suggestAdjust"), g.suggestAdjust)
        assertEquals(e.getDouble("confidence"), g.confidence)
        assertTrue(maxPtDist(g.quad.corners, e.getJSONArray("quad").pts()) < 1e-9)
    }

    private val sceneNames = listOf("flat", "bowed", "neighbor-strip", "low-contrast", "no-background", "finger", "cut-off")

    private fun scene(name: String): JSONObject {
        val arr = m.getJSONArray("scenes")
        for (i in 0 until arr.length()) if (arr.getJSONObject(i).getString("name") == name) return arr.getJSONObject(i)
        error("没有场景 $name")
    }

    private fun checkScene(name: String) {
        val sc = scene(name)
        val img = Fx.loadPng(Fx.file(sc.getString("image")))
        val ps = sc.getJSONArray("photoSize").ints()
        assertEquals(listOf(img.width, img.height), ps.toList(), "$name photoSize")
        val opts = ScanOptions().apply { workLong = sc.getInt("workLong") }
        val g = findPageQuad(img, opts, aspectOptions = opts)
        assertEquals(estimatePageAspect(img, opts), g.aspectEstimate, "$name reused page aspect")
        val e = sc.getJSONObject("findPageQuad")
        val err = maxPtDist(g.quad.corners, e.getJSONArray("quad").pts())
        println("scene $name findPageQuad 四角最大差 %.4f px（容差 1.5），置信度 %.4f / %.4f，reasons=%s".format(err, g.confidence, e.getDouble("confidence"), g.reasons))
        assertTrue(err <= 1.5, "$name findPageQuad 四角差 $err")
        assertTrue(abs(g.confidence - e.getDouble("confidence")) <= 1e-3, "$name confidence ${g.confidence}")
        assertEquals(e.getBoolean("suggestAdjust"), g.suggestAdjust, "$name suggestAdjust")
        assertEquals(e.getJSONArray("reasons").strings(), g.reasons, "$name reasons")

        // runs：auto 的检测结果（工作图坐标）和各 user 运行里的 userDetection
        val (ww, wh) = fitLongSide(img.width, img.height, opts.workLong)
        val s = img.width.toDouble() / ww
        val work = img.map { areaResize(it, ww, wh) }
        val auto = detectPage(work, opts.detector)
        val runs = sc.getJSONArray("runs")
        for (i in 0 until runs.length()) {
            val r = runs.getJSONObject(i)
            val label = r.getString("label")
            val eq = r.getJSONArray("detectionQuad").pts()
            val eb = r.getJSONArray("detectionBorder").bools()
            if (label == "auto") {
                val d = assertNotNull(auto, "$name auto 没找到")
                assertEquals(r.getString("detectionMethod"), d.method, "$name auto method")
                val derr = maxPtDist(d.quad.corners, eq)
                assertTrue(derr <= 1.5, "$name auto detectionQuad 差 $derr")
                assertEquals(eb, listOf(d.top.border, d.right.border, d.bottom.border, d.left.border), "$name auto border")
            } else {
                val uq = Quad(r.getJSONArray("userQuad").pts())
                val d = userDetection(uq.scaled(1 / s), auto, ww, wh)
                assertEquals(r.getString("detectionMethod"), d.method, "$name $label method")
                assertTrue(maxPtDist(d.quad.corners, eq) <= 1.5, "$name $label detectionQuad")
                assertEquals(eb, listOf(d.top.border, d.right.border, d.bottom.border, d.left.border), "$name $label border")
            }
        }
    }

    @Test fun scene_flat() = checkScene("flat")
    @Test fun scene_bowed() = checkScene("bowed")
    @Test fun scene_neighborStrip() = checkScene("neighbor-strip")
    @Test fun scene_lowContrast() = checkScene("low-contrast")
    @Test fun scene_noBackground() = checkScene("no-background")
    @Test fun scene_finger() = checkScene("finger")
    @Test fun scene_cutOff() = checkScene("cut-off")
}

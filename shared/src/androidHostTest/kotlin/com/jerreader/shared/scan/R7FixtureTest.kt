package com.jerreader.shared.scan

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** functions-r7.json 里本段函数的用例（评测指标 lineDeviations、inkAndBackground 不属于 App，不移植）。 */
class R7FixtureTest {
    private val r7 = Fx.json("functions-r7.json")

    private fun img(name: String) = Fx.loadPng(Fx.file(name))

    private fun assertPx(msg: String, p: RGBImage, probes: JSONArray, tol: Double) {
        for (i in 0 until probes.length()) {
            val e = probes.getJSONObject(i)
            val xy = e.getJSONArray("xy").ints()
            val rgb = e.getJSONArray("rgb").doubles()
            val got = p.px(xy[0], xy[1])
            for (c in 0 until 3) assertTrue(abs(got[c] - rgb[c]) <= tol, "$msg 探点 ${xy.toList()} 通道 $c：得 ${got[c]}，要 ${rgb[c]}")
        }
    }

    // ---------------------------------------------------------------- scanOptionsDefaults
    @Test fun scanOptionsDefaults() {
        val d = r7.getJSONObject("scanOptionsDefaults")
        val o = ScanOptions()
        assertEquals(d.getBoolean("junkFill"), o.junkFill)
        assertEquals(d.getDouble("fingerInpaintMax"), o.fingerInpaintMax)
        assertEquals(d.getBoolean("gutterClip"), o.gutterClip)
        assertEquals(d.getDouble("gutterClipTol"), o.gutterClipTol)
        assertEquals(d.getDouble("noFrameFill"), o.noFrameFill)
        assertEquals(d.getDouble("fillFrameMax"), o.fillFrameMax)
        assertEquals(d.getBoolean("skinBorderOnly"), o.skinBorderOnly)
        assertEquals(d.getDouble("npMaxInk"), o.npMaxInk)
        assertEquals(d.getBoolean("postTrim"), o.postTrim)
        assertEquals(d.getBoolean("trimInsets"), o.trimInsets)
        assertEquals(d.getBoolean("gutterTrim"), o.gutterTrim)
        assertEquals(d.getDouble("gutterTrimMax"), o.gutterTrimMax)
        assertEquals(d.getBoolean("growCutOff"), o.growCutOff)
        assertEquals(d.getBoolean("deepFlatten"), o.deepFlatten)
        assertEquals(d.getDouble("cropMargin"), o.cropMargin)
        assertEquals(d.getBoolean("flatten"), o.flatten)
        assertEquals(d.getInt("maxOutputLong"), o.maxOutputLong)
        assertEquals(d.getInt("workLong"), o.workLong)
        val j = d.getJSONObject("junk")
        val jp = o.junk
        assertEquals(j.getInt("analysisLong"), jp.analysisLong)
        assertEquals(j.getDouble("band"), jp.band)
        assertEquals(j.getDouble("edgeWalk"), jp.edgeWalk)
        assertEquals(j.getInt("frameAsJunkClusters"), jp.frameAsJunkClusters)
        assertEquals(j.getDouble("frameAsJunkMaxDepth"), jp.frameAsJunkMaxDepth)
        assertEquals(j.getDouble("junkRel"), jp.junkRel.toDouble())
        assertEquals(j.getBoolean("normalize"), jp.normalize)
        assertEquals(j.getDouble("paperRel"), jp.paperRel.toDouble())
        assertEquals(j.getDouble("whiteFrac"), jp.whiteFrac)
        assertEquals(j.getDouble("whiteFrom"), jp.whiteFrom)
        assertEquals(j.getDouble("whiteTo"), jp.whiteTo)
        assertEquals(j.getInt("wobble"), jp.wobble)
        val t = d.getJSONObject("trim")
        val tp = o.trim
        assertEquals(t.getInt("analysisLong"), tp.analysisLong)
        assertEquals(t.getDouble("band"), tp.band)
        assertEquals(t.getDouble("gutterBand"), tp.gutterBand)
        assertEquals(t.getDouble("keepMargin"), tp.keepMargin)
        assertEquals(t.getDouble("marginPaperFrac"), tp.marginPaperFrac)
        assertEquals(t.getDouble("noFrameLimit"), tp.noFrameLimit)
        assertEquals(t.getDouble("notPageFrac"), tp.notPageFrac)
        assertEquals(t.getDouble("valleyDepth"), tp.valleyDepth.toDouble())
        assertEquals(t.getDouble("valleyRise"), tp.valleyRise.toDouble())
    }

    // ---------------------------------------------------------------- qualityHints
    @Test fun qualityHints() {
        val arr = r7.getJSONArray("qualityHints")
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            val q = QualityReport()
            q.pageCutOff = e.getBoolean("pageCutOff"); q.fingerOverContent = e.getBoolean("fingerOverContent")
            q.lowContrastBackground = e.getBoolean("lowContrastBackground"); q.orientationUnsure = e.getBoolean("orientationUnsure")
            q.blurry = e.getBoolean("blurry"); q.dark = e.getBoolean("dark"); q.glare = e.getBoolean("glare")
            assertEquals(e.getJSONArray("hints").strings(), q.hints, "case $i")
        }
    }

    // ---------------------------------------------------------------- junkStripEvidence
    @Test fun junkStripEvidence_cases() {
        val cases = r7.getJSONObject("junkStripEvidence").getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val page = img(c.getString("image"))
            val fd = c.getJSONArray("frameDepth").doubles().map { if (it < 0) null else it }.toTypedArray()
            val allowed = c.getJSONArray("frameAsJunkAllowed").bools().toBooleanArray()
            val p = JunkFillParams()
            val ch = c.getJSONObject("paramsChanged")
            if (ch.has("frameAsJunkClusters")) p.frameAsJunkClusters = ch.getInt("frameAsJunkClusters")
            if (ch.has("wobble")) p.wobble = ch.getInt("wobble")
            if (ch.has("normalize")) p.normalize = ch.getBoolean("normalize")
            val r = junkStripEvidence(page, fd, allowed, p)
            assertEquals(c.getJSONArray("clusters").ints().toList(), r.clusters.toList(), "$name clusters")
            assertEquals(c.getJSONArray("evidence").bools(), r.evidence.toList(), "$name evidence")
            assertEquals(c.getJSONArray("frameWasJunk").bools(), r.frameWasJunk.toList(), "$name frameWasJunk")
            val ls = c.getJSONArray("lines")
            for (k in 0 until 4) {
                if (ls.isNull(k)) assertNull(r.lines[k], "$name 边 $k 应没有线")
                else {
                    val e = ls.getJSONArray(k).doubles()
                    val l = r.lines[k] ?: error("$name 边 $k 应有线")
                    assertTrue(relErr(l.a, e[0]) <= 1e-6 && relErr(l.b, e[1]) <= 1e-6, "$name 边 $k：(${l.a}, ${l.b}) vs ${e.toList()}")
                }
            }
        }
    }

    // ---------------------------------------------------------------- applyJunkFill
    @Test fun applyJunkFill_onStripPage() {
        val o = r7.getJSONObject("applyJunkFill").getJSONObject("onStripPage")
        val page = img("r7-junk-strip.png")
        val jr = junkStripEvidence(page)
        val left = jr.lines[3] ?: error("没有左线")
        val e = o.getJSONArray("leftLine").doubles()
        assertTrue(relErr(left.a, e[0]) <= 1e-6 && relErr(left.b, e[1]) <= 1e-6)
        val paper = o.getJSONArray("paper").doubles()
        val pc = paperColor(page)
        assertEquals(listOf(paper[0].toFloat(), paper[1].toFloat(), paper[2].toFloat()), listOf(pc.first, pc.second, pc.third))
        val filled = applyJunkFill(page, jr.lines, pc)
        val (n, bbox, hash) = maskSummary(filled, page.width, page.height)
        val f = o.getJSONObject("filled")
        assertEquals(f.getInt("count"), n); assertEquals(f.getJSONArray("bbox").ints().toList(), bbox); assertEquals(f.getString("hash"), hash)
        val m = o.getJSONArray("means").doubles()
        val got = page.means()
        for (c in 0 until 3) assertTrue(abs(got[c] - m[c]) <= 0.05, "means $c ${got[c]} vs ${m[c]}")
        assertPx("onStripPage", page, o.getJSONArray("probes"), 0.5)
        for ((key, y) in listOf("rowR_y10_x0to19" to 10, "rowR_y400_x0to19" to 400)) {
            val row = o.getJSONArray(key).doubles()
            for (x in 0 until 20) assertTrue(abs(page.r[x, y] - row[x]) <= 0.5, "$key x=$x ${page.r[x, y]} vs ${row[x]}")
        }
    }

    @Test fun applyJunkFill_syntheticFourSides() {
        val o = r7.getJSONObject("applyJunkFill").getJSONObject("syntheticFourSides")
        val page = solid(50, 40, 60f, 70f, 80f)
        val lines = arrayOf<JunkLine?>(JunkLine(0.05, 0.0), JunkLine(0.04, 0.06), null, JunkLine(0.1, -0.05))
        val p = o.getJSONArray("paper").doubles()
        val filled = applyJunkFill(page, lines, Triple(p[0].toFloat(), p[1].toFloat(), p[2].toFloat()))
        val (n, bbox, hash) = maskSummary(filled, 50, 40)
        val f = o.getJSONObject("filled")
        assertEquals(f.getInt("count"), n); assertEquals(f.getJSONArray("bbox").ints().toList(), bbox); assertEquals(f.getString("hash"), hash)
        val m = o.getJSONArray("means").doubles()
        val got = page.means()
        for (c in 0 until 3) assertTrue(abs(got[c] - m[c]) <= 0.05, "means $c")
        assertPx("synthetic", page, o.getJSONArray("probes"), 0.5)
    }

    // ---------------------------------------------------------------- paperColor
    @Test fun paperColor_cases() {
        val arr = r7.getJSONArray("paperColor")
        for (i in 0 until arr.length()) {
            val e = arr.getJSONObject(i)
            val file = e.getString("image")
            val page = if (file == "(内存)") solid(10, 10, 0f, 0f, 0f) else img(file)
            val pc = paperColor(page)
            val exp = e.getJSONArray("paper").doubles()
            assertEquals(exp.toList(), listOf(pc.first.toDouble(), pc.second.toDouble(), pc.third.toDouble()), "case $i")
        }
    }

    // ---------------------------------------------------------------- inpaintPushPull
    @Test fun inpaintPushPull_cases() {
        val grad = img("r7-gradient.png")
        val cases = r7.getJSONObject("inpaintPushPull").getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val m = BooleanArray(64 * 48)
            val rects = c.getJSONArray("maskRects")
            for (k in 0 until rects.length()) {
                val r = rects.getJSONArray(k).ints()
                for (y in r[1] until r[3]) for (x in r[0] until r[2]) m[y * 64 + x] = true
            }
            val p = grad.copyImg()
            inpaintPushPull(p, m)
            var n = 0; var changedOutside = 0
            val sum = DoubleArray(3); val maxErr = DoubleArray(3)
            for (k in 0 until 64 * 48) {
                val a = floatArrayOf(p.r.data[k], p.g.data[k], p.b.data[k])
                val b = floatArrayOf(grad.r.data[k], grad.g.data[k], grad.b.data[k])
                if (m[k]) { n += 1; for (ch in 0 until 3) { maxErr[ch] = max(maxErr[ch], abs(a[ch] - b[ch]).toDouble()); sum[ch] += a[ch].toDouble() } }
                else if (a[0] != b[0] || a[1] != b[1] || a[2] != b[2]) changedOutside += 1
            }
            assertEquals(c.getInt("maskCount"), n, name)
            assertEquals(0, changedOutside, "$name 掩膜外有改动")
            assertEquals(c.getInt("changedOutsideMask"), changedOutside, name)
            val hm = c.getJSONArray("holeMean").doubles()
            val he = c.getJSONArray("holeMaxAbsErrVsOriginal").doubles()
            for (ch in 0 until 3) {
                assertTrue(relErr(sum[ch] / max(1, n), hm[ch]) <= 1e-3, "$name holeMean $ch ${sum[ch] / max(1, n)} vs ${hm[ch]}")
                assertTrue(relErr(maxErr[ch], he[ch]) <= 1e-3, "$name holeMaxErr $ch ${maxErr[ch]} vs ${he[ch]}")
            }
            val pr = c.getJSONArray("probes")
            for (k in 0 until pr.length()) {
                val e = pr.getJSONObject(k)
                val xy = e.getJSONArray("xy").ints()
                val rgb = e.getJSONArray("rgb").doubles()
                val got = p.px(xy[0], xy[1])
                for (ch in 0 until 3) assertTrue(relErr(got[ch], rgb[ch]) <= 1e-3, "$name 探点 ${xy.toList()} $ch ${got[ch]} vs ${rgb[ch]}")
            }
        }
    }

    // ---------------------------------------------------------------- fillMaskSoft
    @Test fun fillMaskSoft_case() {
        val o = r7.getJSONObject("fillMaskSoft")
        val page = solid(40, 30, 100f, 110f, 120f)
        val mk = BooleanArray(20 * 15)
        for (y in 4 until 8) for (x in 5 until 9) mk[y * 20 + x] = true
        val pp = o.getJSONArray("paper").doubles()
        fillMaskSoft(page, mk, 20, 15, Triple(pp[0].toFloat(), pp[1].toFloat(), pp[2].toFloat()))
        val m = o.getJSONArray("means").doubles()
        val got = page.means()
        for (c in 0 until 3) assertTrue(abs(got[c] - m[c]) <= 0.05, "means $c ${got[c]} vs ${m[c]}")
        val row = o.getJSONArray("rowR_y12_x4to25").doubles()
        for (k in row.indices) assertTrue(abs(page.r[4 + k, 12] - row[k]) <= 0.5, "row x=${4 + k}")
        val col = o.getJSONArray("colG_x14_y4to19").doubles()
        for (k in col.indices) assertTrue(abs(page.g[14, 4 + k] - col[k]) <= 0.5, "col y=${4 + k}")
        assertPx("fillMaskSoft", page, o.getJSONArray("probes"), 0.5)
    }

    // ---------------------------------------------------------------- gutterClipMask
    @Test fun gutterClipMask_cases() {
        val det = Quad(Pt(100.0, 50.0), Pt(700.0, 60.0), Pt(690.0, 950.0), Pt(95.0, 940.0))
        val cases = r7.getJSONObject("gutterClipMask").getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val mq = QuadMap.of(Quad(c.getJSONArray("mapQuad").pts()))!!
            val fdv = c.getDouble("frameDepth")
            val m = gutterClipMask(mq, det, c.getInt("quadGutter"), c.getInt("pageSide"), 30, 40, c.getDouble("tol"), 0.12, if (fdv < 0) null else fdv)
            assertEquals(c.getInt("count"), m.count { it }, name)
            assertEquals(c.getJSONArray("rows").strings(), maskRows(m, 30, 40), name)
        }
    }

    // ---------------------------------------------------------------- borderConnected
    @Test fun borderConnected_case() {
        val o = r7.getJSONObject("borderConnected")
        val w = o.getInt("w"); val h = o.getInt("h")
        val rows = o.getJSONArray("input").strings()
        val mask = ByteArray(w * h) { if (rows[it / w][it % w] == '#') 1 else 0 }
        val out = borderConnected(mask, w, h)
        val exp = o.getJSONArray("output").strings()
        for (y in 0 until h) assertEquals(exp[y], (0 until w).joinToString("") { out[y * w + it].toString() }, "第 $y 行")
    }

    // ---------------------------------------------------------------- fillFingers
    @Test fun fillFingers_cases() {
        val base = img("r7-finger-page.png")
        val crop = img("r7-finger-page-crop.png")
        val cases = r7.getJSONObject("fillFingers").getJSONArray("cases")
        val skinColor = floatArrayOf(220f, 170f, 140f)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val cropped = c.getString("page") == "r7-finger-page-crop.png"
            val page = (if (cropped) crop else base).copyImg()
            val skin = BooleanArray(200 * 280)
            val rects = c.getJSONArray("skinRects")
            for (k in 0 until rects.length()) {
                val r = rects.getJSONArray(k).ints()
                for (y in r[1] until r[3]) for (x in r[0] until r[2]) skin[y * 200 + x] = true
                if (c.getBoolean("paintSkin")) {
                    if (cropped) page.rect(r[0] - 10, r[1] - 14, r[2] - 10, r[3] - 14, skinColor) else page.rect(r[0], r[1], r[2], r[3], skinColor)
                }
            }
            val cf = c.getJSONArray("cropFraction").doubles()
            val fd = c.getJSONArray("frameDepth").doubles().map { if (it < 0) null else it }.toTypedArray()
            val mi = c.getDouble("maxInkFrac")
            val log = BooleanArray(200 * 280)
            val r = fillFingers(page, skin, 200, 280, CropFraction(cf[0], cf[1], cf[2], cf[3]), fd,
                c.getDouble("inpaintMax"), c.getDouble("noFrameDepth"), if (mi < 0) null else mi, log)
            assertEquals(c.getInt("filled"), r.filled, "$name filled")
            assertEquals(c.getBoolean("coversContent"), r.coversContent, "$name coversContent")
            assertEquals(c.getInt("inpainted"), r.inpainted, "$name inpainted")
            assertEquals(c.getInt("skippedInk"), r.skippedInk, "$name skippedInk")
            assertTrue(abs(c.getDouble("residualFraction") - r.residualFraction) <= 1e-9, "$name residualFraction ${r.residualFraction}")
            assertTrue(abs(c.getDouble("contentArea") - r.contentArea) <= 1e-9, "$name contentArea ${r.contentArea}")
            val (n, bbox, hash) = maskSummary(log, 200, 280)
            val fl = c.getJSONObject("fillLog")
            assertEquals(fl.getInt("count"), n, "$name fillLog.count")
            assertEquals(fl.getJSONArray("bbox").ints().toList(), bbox, "$name fillLog.bbox")
            assertEquals(fl.getString("hash"), hash, "$name fillLog.hash")
            val me = c.getJSONArray("means").doubles()
            val gm = page.means()
            for (ch in 0 until 3) assertTrue(abs(gm[ch] - me[ch]) <= 0.05, "$name means $ch ${gm[ch]} vs ${me[ch]}")
            assertPx(name, page, c.getJSONArray("probes"), 0.5)
        }
    }

    // ---------------------------------------------------------------- bandDirt（评测指标，在测试里按说明 8.7.2 写，用来检验 trimFlattened + junkStripEvidence 的组合）
    private fun bandDirt(page: RGBImage): DoubleArray {
        val fd = trimFlattened(page, null, -1).frameDepth
        val jr = junkStripEvidence(page, fd)
        return DoubleArray(4) { s ->
            if (!jr.evidence[s]) -1.0
            else jr.lines[s]?.let { max(0.0, it.a + 0.5 * it.b) } ?: 0.0
        }
    }

    @Test fun bandDirt_cases() {
        val cases = r7.getJSONObject("bandDirt").getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val page = img(c.getString("image"))
            val fd = trimFlattened(page, null, -1).frameDepth
            val efd = c.getJSONArray("trimFlattenedFrameDepth").doubles()
            for (k in 0 until 4) {
                val got = fd[k] ?: -1.0
                assertTrue(relErr(got, efd[k]) <= 1e-6, "$name frameDepth[$k] $got vs ${efd[k]}")
            }
            val bd = bandDirt(page)
            val eb = c.getJSONArray("bandDirt").doubles()
            for (k in 0 until 4) assertTrue(relErr(bd[k], eb[k]) <= 1e-6, "$name bandDirt[$k] ${bd[k]} vs ${eb[k]}")
        }
    }
}

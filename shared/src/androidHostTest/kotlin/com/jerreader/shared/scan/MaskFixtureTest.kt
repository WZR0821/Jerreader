package com.jerreader.shared.scan

import kotlin.test.Test
import kotlin.test.assertEquals

/** functions-r7.json 里 componentsOutside、pointInPolygon 两项（findPageQuad 要用，所以第一段先写了）。 */
class MaskFixtureTest {
    private val r7 = Fx.json("functions-r7.json")

    @Test fun pointInPolygon_L() {
        val o = r7.getJSONObject("pointInPolygon")
        val poly = o.getJSONArray("polygon").pts()
        val pts = o.getJSONArray("points")
        for (i in 0 until pts.length()) {
            val e = pts.getJSONObject(i)
            val p = e.getJSONArray("p").doubles()
            assertEquals(e.getBoolean("inside"), pointInPolygon(Pt(p[0], p[1]), poly), "点 ${p.toList()}")
        }
    }

    @Test fun componentsOutside_cases() {
        val o = r7.getJSONObject("componentsOutside")
        val w = o.getInt("w")
        val h = o.getInt("h")
        val rows = o.getJSONArray("input").strings()
        val mask = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) mask[y * w + x] = if (rows[y][x] == '#') 1 else 0
        val out = componentsOutside(mask, w, h, o.getJSONArray("polygon").pts())
        val exp = o.getJSONArray("output").strings()
        for (y in 0 until h) {
            val line = (0 until w).joinToString("") { out[y * w + it].toString() }
            assertEquals(exp[y], line, "第 $y 行")
        }
    }
}

package com.jerreader.shared.parity

import com.jerreader.shared.manga.MangaEraseColor
import com.jerreader.shared.manga.MangaEraseSpan
import com.jerreader.shared.manga.MangaPageEraser
import com.jerreader.shared.manga.MangaPageTypesetter
import com.jerreader.shared.manga.MangaRGBAImage
import com.jerreader.shared.manga.MangaTypesetRange
import com.jerreader.shared.manga.MangaTypesetRect
import com.jerreader.shared.manga.MangaTypesetRequest
import com.jerreader.shared.manga.MangaTypesetResult
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

/**
 * Runs shared/parity/manga_erase.json and shared/parity/manga_typeset.json
 * against the Kotlin whole-page translation rules (2.5.0), check for check
 * the way the iOS host suite `manga-page-render`
 * (scripts/test_manga_page_render.swift) runs them against the Swift rules:
 * the same pictures drawn from the same rules, the same assertions.
 * Failures are collected so one run lists every case that disagrees.
 */
class MangaPageRenderParityTest {
    private class Checks(private val suite: String) {
        private var count = 0
        private val failures = ArrayList<String>()

        fun expect(condition: Boolean, message: () -> String) {
            count += 1
            if (!condition) failures.add(message())
        }

        fun finish() {
            println("$suite: ${count - failures.size} of $count checks passed")
            assertTrue(
                failures.isEmpty(),
                "$suite: ${failures.size} of $count checks failed:\n" + failures.joinToString("\n")
            )
        }
    }

    @Test
    fun mangaPageRenderMatchesFixtures() {
        val checks = Checks("manga-page-render")
        val erase = fixture("manga_erase.json")
        val samples = erase.getJSONArray("translationInk").objects()
        checks.expect(samples.isNotEmpty()) { "missing translation ink cases" }
        for (sample in samples) {
            fun color(key: String): MangaEraseColor {
                val v = sample.getJSONArray(key).ints()
                return MangaEraseColor(v[0], v[1], v[2])
            }
            val actual = color("ink").forTranslation(color("background"))
            checks.expect(actual == color("expected")) { "translation ink $sample: $actual" }
        }
        checks.expect(erase.optInt("pushPullPixelLimit", -1) == MangaPageEraser.PUSH_PULL_PIXEL_LIMIT) {
            "push–pull pixel limit ${MangaPageEraser.PUSH_PULL_PIXEL_LIMIT}, expected ${erase.opt("pushPullPixelLimit")}"
        }
        runErase(erase, checks)
        runTypeset(fixture("manga_typeset.json"), checks)
        checks.finish()
    }

    // Drawing

    /** Whether pixel (x, y) is in a shape: rect / ellipse / all / rects. */
    private fun contains(shape: JSONObject, x: Int, y: Int): Boolean {
        if (shape.optBoolean("all", false)) return true
        if (shape.has("rect")) {
            val r = shape.getJSONArray("rect").ints()
            return x >= r[0] && x < r[2] && y >= r[1] && y < r[3]
        }
        if (shape.has("ellipse")) {
            val e = shape.getJSONArray("ellipse").ints()
            val a = (e[2] - e[0]).toLong()
            val b = (e[3] - e[1]).toLong()
            val dx = (2 * x + 1 - e[0] - e[2]).toLong()
            val dy = (2 * y + 1 - e[1] - e[3]).toLong()
            return dx * dx * b * b + dy * dy * a * a <= a * a * b * b
        }
        if (shape.has("rects")) {
            val rects = shape.getJSONArray("rects")
            for (k in 0 until rects.length()) {
                val r = rects.getJSONArray(k).ints()
                if (x >= r[0] && x < r[2] && y >= r[1] && y < r[3]) return true
            }
        }
        return false
    }

    /** 1 where the shapes, added and subtracted in order, cover. */
    private fun shapeMask(shapes: List<JSONObject>, width: Int, height: Int): ByteArray {
        val mask = ByteArray(width * height)
        for (shape in shapes) {
            val value: Byte = if (shape.optBoolean("subtract", false)) 0 else 1
            for (y in 0 until height) {
                for (x in 0 until width) {
                    if (contains(shape, x, y)) mask[y * width + x] = value
                }
            }
        }
        return mask
    }

    private fun paintColor(op: JSONObject, x: Int, y: Int, width: Int): IntArray {
        if (op.has("color")) return op.getJSONArray("color").ints().toIntArray()
        if (op.has("tone")) {
            val tone = op.getJSONObject("tone")
            val period = tone.getInt("period")
            val dot = tone.getInt("dot")
            val key = if (x % period < dot && y % period < dot) "on" else "off"
            return tone.getJSONArray(key).ints().toIntArray()
        }
        if (op.has("gradient")) {
            val gradient = op.getJSONObject("gradient")
            val from = gradient.getJSONArray("from").ints()
            val to = gradient.getJSONArray("to").ints()
            return IntArray(3) { from[it] + (to[it] - from[it]) * x / max(1, width - 1) }
        }
        if (op.has("grain")) {
            val grain = op.getJSONObject("grain")
            val color = grain.getJSONArray("color").ints()
            val amplitude = grain.getInt("amplitude")
            val n = (x * 131 + y * 197 + x * y * 17) % 1009
            val offset = n % (2 * amplitude + 1) - amplitude
            return IntArray(3) { max(0, min(255, color[it] + offset)) }
        }
        return intArrayOf(255, 255, 255)
    }

    /** The case's picture and stroke mask. */
    private fun draw(item: JSONObject): Pair<MangaRGBAImage, ByteArray> {
        val w = item.getInt("width")
        val h = item.getInt("height")
        val pixels = ByteArray(w * h * 4) { 255.toByte() }
        val ink = ByteArray(w * h)
        fun set(x: Int, y: Int, color: IntArray) {
            val i = (y * w + x) * 4
            pixels[i] = color[0].toByte()
            pixels[i + 1] = color[1].toByte()
            pixels[i + 2] = color[2].toByte()
            pixels[i + 3] = 255.toByte()
        }
        for (op in item.getJSONArray("ops").objects()) {
            if (op.has("halo")) {
                val color = op.getJSONArray("halo").ints().toIntArray()
                val rects = ArrayList<List<Int>>()
                if (op.has("rect")) rects.add(op.getJSONArray("rect").ints())
                op.optJSONArray("rects")?.let { list -> for (k in 0 until list.length()) rects.add(list.getJSONArray(k).ints()) }
                for (r in rects) {
                    for (y in max(0, r[1] - 1) until min(h, r[3] + 1)) {
                        for (x in max(0, r[0] - 1) until min(w, r[2] + 1)) set(x, y, color)
                    }
                }
            }
            val marks = op.optBoolean("ink", false)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    if (!contains(op, x, y)) continue
                    set(x, y, paintColor(op, x, y, w))
                    if (marks) ink[y * w + x] = 1
                }
            }
        }
        return Pair(MangaRGBAImage(w, h, pixels), ink)
    }

    private fun fnv1a(bytes: ByteArray): String {
        var hash = 0x811C9DC5.toInt()
        for (byte in bytes) {
            hash = hash xor (byte.toInt() and 0xFF)
            hash *= 16777619
        }
        return (hash.toLong() and 0xFFFFFFFFL).toString(16).padStart(8, '0')
    }

    // Erasing

    private fun runErase(root: JSONObject, checks: Checks) {
        for (item in root.getJSONArray("erase").objects()) {
            val name = item.getString("name")
            val (image, ink) = draw(item)
            val w = image.width
            val h = image.height
            val interior = if (item.isNull("interior")) null else shapeMask(item.getJSONArray("interior").objects(), w, h)
            val glyph = item.optDouble("glyphSize", 10.0)
            val ratio = item.optDouble("resolutionRatio", 1.0)
            // 2.5.0 review: a case may lower the push–pull limit to try it on a small picture.
            val limit = item.optInt("pixelLimit", MangaPageEraser.PUSH_PULL_PIXEL_LIMIT)
            val result = MangaPageEraser.erase(image, ink, interior, glyph, ratio, limit)
            var alphaSum = 0
            for (i in 0 until w * h) alphaSum += result.patch[i * 4 + 3].toInt() and 0xFF
            val m = result.measures
            val expected = item.optJSONObject("expected")
            if (expected == null) {
                checks.expect(false) { "erase $name: no expected values" }
            } else {
                checks.expect(expected.getString("fill") == result.fill.raw) {
                    "erase $name: fill ${result.fill.raw}, expected ${expected.getString("fill")}"
                }
                val issues = result.issues.map { it.raw }
                checks.expect(expected.getJSONArray("issues").strings() == issues) {
                    "erase $name: issues $issues, expected ${expected.getJSONArray("issues")}"
                }
                checks.expect(expected.getInt("erased") == result.erasedPixels) {
                    "erase $name: erased ${result.erasedPixels}, expected ${expected.getInt("erased")}"
                }
                checks.expect(expected.getInt("grow") == result.growRadius) {
                    "erase $name: grow ${result.growRadius}, expected ${expected.getInt("grow")}"
                }
                checks.expect(expected.getInt("alphaSum") == alphaSum) {
                    "erase $name: alphaSum $alphaSum, expected ${expected.getInt("alphaSum")}"
                }
                val bounds = listOf(result.bounds.x0, result.bounds.y0, result.bounds.x1, result.bounds.y1)
                checks.expect(expected.getJSONArray("bounds").ints() == bounds) {
                    "erase $name: bounds $bounds, expected ${expected.getJSONArray("bounds")}"
                }
                val background = listOf(result.background.red, result.background.green, result.background.blue)
                checks.expect(expected.getJSONArray("background").ints() == background) {
                    "erase $name: background $background, expected ${expected.getJSONArray("background")}"
                }
                val inkColor = listOf(result.ink.red, result.ink.green, result.ink.blue)
                checks.expect(expected.getJSONArray("ink").ints() == inkColor) {
                    "erase $name: ink $inkColor, expected ${expected.getJSONArray("ink")}"
                }
                val measures = listOf(m.ink, m.outside, m.grown, m.clipped, m.intruding, m.residual)
                checks.expect(expected.getJSONArray("measures").ints() == measures) {
                    "erase $name: measures $measures, expected ${expected.getJSONArray("measures")}"
                }
                val checksum = fnv1a(result.patch)
                checks.expect(expected.getString("checksum") == checksum) {
                    "erase $name: checksum $checksum, expected ${expected.getString("checksum")}"
                }
            }
            // Rules every patch keeps, whatever the case expects.
            var inside = interior ?: ByteArray(w * h) { 1 }
            if (interior != null && abs(ratio - 1) >= 0.001) inside = MangaPageEraser.erode(inside, w, h, 1)
            var outsideDrawn = 0
            var premultiplied = true
            var inkLeft = 0
            var opaque = 0
            for (i in 0 until w * h) {
                val alpha = result.patch[i * 4 + 3].toInt() and 0xFF
                if (alpha != 0 && inside[i].toInt() == 0) outsideDrawn += 1
                for (c in 0 until 3) {
                    if ((result.patch[i * 4 + c].toInt() and 0xFF) > alpha) premultiplied = false
                }
                if (ink[i].toInt() == 1 && inside[i].toInt() == 1 && result.fill.raw != "none" && alpha != 255) inkLeft += 1
                if (alpha == 255) opaque += 1
            }
            checks.expect(outsideDrawn == 0) { "erase $name: $outsideDrawn patch pixels outside the inside" }
            checks.expect(premultiplied) { "erase $name: patch is not premultiplied" }
            checks.expect(inkLeft == 0) { "erase $name: $inkLeft stroke pixels inside not covered" }
            checks.expect(opaque == result.erasedPixels) { "erase $name: $opaque opaque pixels, erasedPixels ${result.erasedPixels}" }
        }

        for (item in root.getJSONArray("growRadius").objects()) {
            val glyph = item.getDouble("glyphSize")
            val ratio = item.getDouble("resolutionRatio")
            val got = MangaPageEraser.growRadius(glyph, ratio)
            checks.expect(got == item.getInt("expected")) { "growRadius($glyph, $ratio) = $got, expected ${item.getInt("expected")}" }
        }
        for (item in root.getJSONArray("labelMask").objects()) {
            val name = item.getString("name")
            val (labels, labelsWidth) = grid(item.getJSONArray("labels").strings())
            val span = span(item.getJSONArray("span"))
            val mask = MangaPageEraser.labelMask(labels, labelsWidth, span, item.getJSONArray("ids").ints().toSet())
            val got = rowStrings(mask, span.width)
            val want = item.getJSONArray("expected").strings()
            checks.expect(got == want) { "labelMask $name: $got, expected $want" }
        }
        for (item in root.getJSONArray("interiorMask").objects()) {
            val name = item.getString("name")
            val (labels, labelsWidth) = grid(item.getJSONArray("whiteLabels").strings())
            val span = span(item.getJSONArray("span"))
            val enclosedValues = grid(item.getJSONArray("enclosed").strings()).first
            val enclosed = BooleanArray(enclosedValues.size) { enclosedValues[it] == 1 }
            val mask = MangaPageEraser.interiorMask(
                labels, labelsWidth, span, item.getInt("whiteLabel"), enclosed, span(item.getJSONArray("enclosedSpan"))
            )
            val got = rowStrings(mask, span.width)
            val want = item.getJSONArray("expected").strings()
            checks.expect(got == want) { "interiorMask $name: $got, expected $want" }
        }
        for (item in root.getJSONArray("resample").objects()) {
            val name = item.getString("name")
            val sourceValues = grid(item.getJSONArray("mask").strings()).first
            val source = ByteArray(sourceValues.size) { sourceValues[it].toByte() }
            val sourceSize = item.getJSONArray("sourceSize").ints()
            val targetSize = item.getJSONArray("targetSize").ints()
            val target = span(item.getJSONArray("target"))
            val mask = MangaPageEraser.resample(
                source, span(item.getJSONArray("source")), sourceSize[0], sourceSize[1], target, targetSize[0], targetSize[1]
            )
            val got = rowStrings(mask, target.width)
            val want = item.getJSONArray("expected").strings()
            checks.expect(got == want) { "resample $name: $got, expected $want" }
        }
        for (item in root.getJSONArray("morphology").objects()) {
            val name = item.getString("name")
            val rows = item.getJSONArray("mask").strings()
            val (values, width) = grid(rows)
            val mask = ByteArray(values.size) { values[it].toByte() }
            val height = rows.size
            val radius = item.getInt("radius")
            val out = when (item.getString("op")) {
                "dilate" -> MangaPageEraser.dilate(mask, width, height, radius)
                "erode" -> MangaPageEraser.erode(mask, width, height, radius)
                else -> MangaPageEraser.close(mask, width, height, radius)
            }
            val got = rowStrings(out, width)
            val want = item.getJSONArray("expected").strings()
            checks.expect(got == want) { "morphology $name: $got, expected $want" }
        }
    }

    // Typesetting

    private fun request(item: JSONObject): MangaTypesetRequest {
        val vertical = item.optBoolean("vertical", true)
        var frame = MangaTypesetRect(0.0, 0.0, 0.0, 0.0)
        var profile: List<MangaTypesetRange?> = emptyList()
        item.optJSONObject("profileMask")?.let { spec ->
            val size = spec.getJSONArray("size").ints()
            val origin = spec.getJSONArray("origin").ints()
            val mask = shapeMask(spec.getJSONArray("shapes").objects(), size[0], size[1])
            profile = MangaPageTypesetter.profile(
                mask, size[0], size[1], vertical, spec.getInt("count"), origin[0].toDouble(), origin[1].toDouble()
            )
            frame = MangaTypesetRect(origin[0].toDouble(), origin[1].toDouble(), size[0].toDouble(), size[1].toDouble())
        }
        item.optJSONArray("frame")?.let { values ->
            val v = values.doubles()
            frame = MangaTypesetRect(v[0], v[1], v[2], v[3])
        }
        item.optJSONArray("profile")?.let { samples ->
            profile = List(samples.length()) { k ->
                if (samples.isNull(k)) {
                    null
                } else {
                    val v = samples.getJSONArray(k).doubles()
                    MangaTypesetRange(v[0], v[1])
                }
            }
        }
        val defaults = MangaTypesetRequest(text = "", vertical = vertical, frame = frame, sourceGlyphSize = 20.0)
        return MangaTypesetRequest(
            text = item.optString("text", ""),
            vertical = vertical,
            frame = frame,
            profile = profile,
            sourceGlyphSize = item.optDouble("sourceGlyphSize", 20.0),
            padding = item.optDouble("padding", defaults.padding),
            lineGap = item.optDouble("lineGap", defaults.lineGap),
            maximumScale = item.optDouble("maximumScale", defaults.maximumScale),
            minimumScale = item.optDouble("minimumScale", defaults.minimumScale),
            preferredBreaks = item.optJSONArray("preferredBreaks")?.ints()?.toSet(),
            sourceBounds = item.optJSONArray("sourceBounds")?.doubles()?.let { MangaTypesetRect(it[0], it[1], it[2], it[3]) }
        )
    }

    /** The originals of each column (vertical) or row. */
    private fun lines(result: MangaTypesetResult, vertical: Boolean): List<String> {
        if (!vertical) return result.glyphs.map { it.original }
        val out = ArrayList<String>()
        var column: Double? = null
        for (glyph in result.glyphs) {
            if (column != null && abs(column - glyph.x) < 1e-6) {
                out[out.size - 1] = out[out.size - 1] + glyph.original
            } else {
                out.add(glyph.original)
            }
            column = glyph.x
        }
        return out
    }

    private fun near(a: Double, b: Double): Boolean = abs(a - b) <= 0.01

    private fun runTypeset(root: JSONObject, checks: Checks) {
        for (item in root.getJSONArray("typeset").objects()) {
            val name = item.getString("name")
            val request = request(item)
            val result = MangaPageTypesetter.layout(request)
            // 2.5.0 review: a vertical request may come back in rows.
            val gotLines = lines(result, result.vertical)
            val expected = item.optJSONObject("expected")
            if (expected == null) {
                checks.expect(false) { "typeset $name: no expected values" }
                continue
            }
            checks.expect(near(expected.getDouble("fontSize"), result.fontSize)) {
                "typeset $name: font size ${result.fontSize}, expected ${expected.getDouble("fontSize")}"
            }
            checks.expect(near(expected.getDouble("lineGap"), result.lineGap)) {
                "typeset $name: line gap ${result.lineGap}, expected ${expected.getDouble("lineGap")}"
            }
            checks.expect(expected.getInt("lineCount") == result.lineCount) {
                "typeset $name: ${result.lineCount} lines, expected ${expected.getInt("lineCount")}"
            }
            checks.expect(expected.getBoolean("truncated") == result.truncated) { "typeset $name: truncated ${result.truncated}" }
            val wantVertical = expected.optBoolean("vertical", request.vertical)
            checks.expect(wantVertical == result.vertical) { "typeset $name: vertical ${result.vertical}, expected $wantVertical" }
            val wantLines = expected.getJSONArray("lines").strings()
            checks.expect(wantLines == gotLines) { "typeset $name: lines $gotLines, expected $wantLines" }
            val wanted = expected.getJSONArray("glyphs")
            checks.expect(wanted.length() == result.glyphs.size) {
                "typeset $name: ${result.glyphs.size} glyphs, expected ${wanted.length()}"
            }
            for (index in 0 until min(wanted.length(), result.glyphs.size)) {
                val row = wanted.getJSONArray(index)
                val glyph = result.glyphs[index]
                val same = row.length() == 8 && row.getString(0) == glyph.text && row.getString(1) == glyph.original &&
                    near(row.getDouble(2), glyph.x) && near(row.getDouble(3), glyph.y) &&
                    row.getString(4) == glyph.kind.raw && row.getString(5) == glyph.fallback.raw &&
                    near(row.getDouble(6), glyph.extent) && near(row.getDouble(7), glyph.room)
                checks.expect(same) { "typeset $name: glyph $index $glyph, expected $row" }
            }
            // Rules every layout keeps: inside the frame, within the scales.
            val frame = request.frame
            val size = result.fontSize
            for (glyph in result.glyphs) {
                val halfAcross = size / 2
                val halfAlong = glyph.extent / 2
                val hx = if (result.vertical) halfAcross else halfAlong
                val hy = if (result.vertical) halfAlong else halfAcross
                checks.expect(
                    glyph.x - hx >= frame.x - 1e-6 && glyph.x + hx <= frame.maxX + 1e-6 &&
                        glyph.y - hy >= frame.y - 1e-6 && glyph.y + hy <= frame.maxY + 1e-6
                ) { "typeset $name: ${glyph.original} at (${glyph.x}, ${glyph.y}) leaves the frame" }
            }
            if (result.glyphs.isNotEmpty()) {
                val source = max(request.sourceGlyphSize, 1.0)
                checks.expect(
                    size >= source * min(request.minimumScale, request.maximumScale) - 1e-6 &&
                        size <= source * request.maximumScale + 1e-6
                ) { "typeset $name: font size $size out of scale" }
                checks.expect(gotLines.size == result.lineCount) {
                    "typeset $name: ${gotLines.size} lines drawn, lineCount ${result.lineCount}"
                }
            }
        }

        for (item in root.getJSONArray("profiles").objects()) {
            val name = item.getString("name")
            val size = item.getJSONArray("size").ints()
            val origin = item.getJSONArray("origin").ints()
            val mask = shapeMask(item.getJSONArray("shapes").objects(), size[0], size[1])
            val got = MangaPageTypesetter.profile(
                mask, size[0], size[1], item.optBoolean("vertical", true), item.getInt("count"),
                origin[0].toDouble(), origin[1].toDouble()
            )
            val wanted = item.optJSONArray("expected") ?: JSONArray()
            var same = wanted.length() == got.size
            for (k in 0 until min(wanted.length(), got.size)) {
                val range = got[k]
                same = if (!wanted.isNull(k) && range != null) {
                    val pair = wanted.getJSONArray(k)
                    same && near(pair.getDouble(0), range.lower) && near(pair.getDouble(1), range.upper)
                } else {
                    same && wanted.isNull(k) && range == null
                }
            }
            val shown = got.map { range -> range?.let { "[${round3(it.lower)}, ${round3(it.upper)}]" } ?: "null" }
            checks.expect(same) { "profile $name: $shown, expected $wanted" }
        }
    }

    private fun round3(value: Double): Double = (value * 1000).roundToLong() / 1000.0

    // Fixtures

    /** Rows of 0/1 (or label digits) as a flat array, and the row length. */
    private fun grid(rows: List<String>): Pair<IntArray, Int> {
        val values = ArrayList<Int>()
        for (row in rows) {
            for (character in row) values.add(character.digitToIntOrNull() ?: 0)
        }
        return Pair(values.toIntArray(), rows.firstOrNull()?.length ?: 0)
    }

    private fun rowStrings(mask: ByteArray, width: Int): List<String> {
        if (width <= 0) return emptyList()
        val out = ArrayList<String>()
        var index = 0
        while (index < mask.size) {
            val row = StringBuilder()
            for (k in index until index + width) row.append(mask[k].toInt())
            out.add(row.toString())
            index += width
        }
        return out
    }

    private fun span(values: JSONArray): MangaEraseSpan {
        val v = values.ints()
        return MangaEraseSpan(v[0], v[1], v[2], v[3])
    }

    private fun fixture(name: String): JSONObject {
        // Gradle runs host tests from the module directory, but walk up so
        // the test also finds the files when run from the repository root.
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            for (candidate in listOf(File(dir, "parity/$name"), File(dir, "shared/parity/$name"))) {
                if (candidate.isFile) return JSONObject(candidate.readText())
            }
            dir = dir.parentFile
        }
        error("parity fixture $name not found above ${File("").absolutePath}")
    }

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private fun JSONArray.strings(): List<String> = List(length()) { getString(it) }

    private fun JSONArray.ints(): List<Int> = List(length()) { getInt(it) }

    private fun JSONArray.doubles(): List<Double> = List(length()) { getDouble(it) }
}

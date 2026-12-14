package com.jerreader.shared.parity

import com.jerreader.shared.manga.ScreenshotBands
import com.jerreader.shared.manga.ScreenshotBox
import com.jerreader.shared.manga.ScreenshotComicRules
import com.jerreader.shared.manga.ScreenshotFingerprint
import com.jerreader.shared.manga.ScreenshotPage
import com.jerreader.shared.manga.ScreenshotPiece
import com.jerreader.shared.manga.ScreenshotSignature
import com.jerreader.shared.manga.ScreenshotSizeBands
import com.jerreader.shared.manga.ScreenshotSortItem
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

/**
 * Runs shared/parity/screenshot_comic.json against the Kotlin screenshot-comic
 * rules (2.6.0, ScreenshotComic.kt), case for case the way the iOS host suite
 * `screenshot-comic` (scripts/test_screenshot_comic.swift) runs them against
 * ScreenshotComicRules.swift: the same pictures drawn from the same ops, every
 * result compared with the case's expected JSON, plus rules every result keeps.
 * Failures are collected so one run lists every case that disagrees.
 */
class ScreenshotComicParityTest {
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
    fun screenshotComicMatchesFixtures() {
        val checks = Checks("screenshot-comic")
        val root = fixture("screenshot_comic.json")
        val actual = actualResults(root, checks)
        for (section in SECTIONS) {
            val cases = root.optJSONArray(section) ?: JSONArray()
            val got = actual.getJSONArray(section)
            checks.expect(cases.length() > 0) { "$section: no cases" }
            for (k in 0 until cases.length()) {
                val case = cases.getJSONObject(k)
                val label = "$section ${case.optString("name", k.toString())}"
                if (!case.has("expected")) {
                    checks.expect(false) { "$label: no expected value" }
                    continue
                }
                val want = case.get("expected")
                val have = got.get(k)
                checks.expect(same(want, have)) { "$label: got $have, expected $want" }
            }
        }
        checks.finish()
    }

    // Pictures

    private class Picture(val width: Int, val height: Int, val rgba: ByteArray) {
        fun channel(x: Int, y: Int, c: Int): Int = rgba[(y * width + x) * 4 + c].toInt() and 0xFF
    }

    private fun draw(specs: JSONArray): Map<String, Picture> {
        val out = LinkedHashMap<String, Picture>()
        for (spec in specs.objects()) {
            val w = spec.getInt("width")
            val h = spec.getInt("height")
            val px = ByteArray(w * h * 4) { if (it % 4 == 3) 255.toByte() else 0 }
            fun set(x: Int, y: Int, color: List<Int>) {
                val i = (y * w + x) * 4
                for (c in 0 until 3) px[i + c] = color[c].toByte()
            }
            fun get(x: Int, y: Int, c: Int): Int = px[(y * w + x) * 4 + c].toInt() and 0xFF
            for (op in spec.getJSONArray("ops").objects()) {
                when {
                    op.has("fill") -> {
                        val color = op.getJSONArray("fill").ints()
                        for (y in 0 until h) for (x in 0 until w) set(x, y, color)
                    }
                    op.has("rect") && op.has("color") && !op.has("copy") -> {
                        val r = op.getJSONArray("rect").ints()
                        val color = op.getJSONArray("color").ints()
                        for (y in max(0, r[1]) until min(h, r[3])) for (x in max(0, r[0]) until min(w, r[2])) set(x, y, color)
                    }
                    op.has("ellipse") -> {
                        val e = op.getJSONArray("ellipse").ints()
                        val color = op.getJSONArray("color").ints()
                        val a = (e[2] - e[0]).toLong()
                        val b = (e[3] - e[1]).toLong()
                        for (y in 0 until h) {
                            for (x in 0 until w) {
                                val dx = (2 * x + 1 - e[0] - e[2]).toLong()
                                val dy = (2 * y + 1 - e[1] - e[3]).toLong()
                                if (dx * dx * b * b + dy * dy * a * a <= a * a * b * b) set(x, y, color)
                            }
                        }
                    }
                    op.has("blocks") -> {
                        val r = op.getJSONArray("blocks").ints()
                        val cell = op.getInt("cell")
                        val seed = op.getInt("seed")
                        val colors = op.getJSONArray("colors").let { list -> List(list.length()) { list.getJSONArray(it).ints() } }
                        for (y in max(0, r[1]) until min(h, r[3])) {
                            for (x in max(0, r[0]) until min(w, r[2])) {
                                val cx = (x - r[0]) / cell
                                val cy = (y - r[1]) / cell
                                val n = (cx * 131 + cy * 197 + cx * cy * 17 + seed * 7919) % 1009
                                set(x, y, colors[n % colors.size])
                            }
                        }
                    }
                    op.has("copy") -> {
                        val src = out.getValue(op.getString("copy"))
                        val from = op.getJSONArray("from").ints()
                        val r = op.getJSONArray("rect").ints()
                        for (y in r[1] until r[3]) {
                            for (x in r[0] until r[2]) {
                                val sx = from[0] + x - r[0]
                                val sy = from[1] + y - r[1]
                                set(x, y, List(3) { src.channel(sx, sy, it) })
                            }
                        }
                    }
                    op.has("scale") -> {
                        val src = out.getValue(op.getString("scale"))
                        for (y in 0 until h) {
                            for (x in 0 until w) set(x, y, List(3) { src.channel(x * src.width / w, y * src.height / h, it) })
                        }
                    }
                    op.has("gradient") -> {
                        val r = op.getJSONArray("gradient").ints()
                        val from = op.getJSONArray("from").ints()
                        val to = op.getJSONArray("to").ints()
                        for (y in r[1] until r[3]) {
                            val color = List(3) { from[it] + (to[it] - from[it]) * (y - r[1]) / max(1, r[3] - r[1] - 1) }
                            for (x in r[0] until r[2]) set(x, y, color)
                        }
                    }
                    op.has("noise") -> {
                        val amplitude = op.getInt("noise")
                        val seed = op.getInt("seed")
                        val r = op.optJSONArray("rect")?.ints() ?: listOf(0, 0, w, h)
                        for (y in r[1] until r[3]) {
                            for (x in r[0] until r[2]) {
                                val n = (x * 131 + y * 197 + x * y * 17 + seed * 7919) % 1009
                                val offset = n % (2 * amplitude + 1) - amplitude
                                set(x, y, List(3) { max(0, min(255, get(x, y, it) + offset)) })
                            }
                        }
                    }
                    else -> error("unknown op $op")
                }
            }
            out[spec.getString("name")] = Picture(w, h, px)
        }
        return out
    }

    // Results

    /** Every section's results, in case order, as JSON shaped like the expected values. */
    fun actualResults(root: JSONObject): JSONObject = actualResults(root, Checks("emit"))

    private fun actualResults(root: JSONObject, checks: Checks): JSONObject {
        val pictures = draw(root.getJSONArray("pictures"))
        val sigs = HashMap<String, ScreenshotSignature>()
        fun sig(name: String): ScreenshotSignature = sigs.getOrPut(name) {
            val p = pictures.getValue(name)
            val s = ScreenshotComicRules.signature(p.width, p.height, p.rgba)
            // The ARGB entry (Android Bitmap pixels) must give the same summary.
            val argb = IntArray(p.width * p.height) { i ->
                (0xFF shl 24) or (p.channel(i % p.width, i / p.width, 0) shl 16) or
                    (p.channel(i % p.width, i / p.width, 1) shl 8) or p.channel(i % p.width, i / p.width, 2)
            }
            val t = ScreenshotComicRules.signatureArgb(p.width, p.height, argb)
            checks.expect(t.pixelHash == s.pixelHash && same(digest(t), digest(s))) { "signature $name: RGBA and ARGB entries differ" }
            s
        }
        val out = JSONObject()

        out.put("sort", JSONArray(root.getJSONArray("sort").objects().map { case ->
            val items = case.getJSONArray("items").objects().map {
                ScreenshotSortItem(
                    it.getString("fileName"),
                    if (it.isNull("captureTime")) null else it.getLong("captureTime"),
                    it.getInt("selection")
                )
            }
            val order = ScreenshotComicRules.sortOrder(items)
            checks.expect(order.sorted() == items.indices.toList()) { "sort ${case.optString("name")}: not a permutation" }
            JSONArray(order)
        }))
        out.put("filenameTime", JSONArray(root.getJSONArray("filenameTime").objects().map { case ->
            ScreenshotComicRules.filenameTime(case.getString("name"))?.toString() ?: JSONObject.NULL
        }))
        out.put("naturalCompare", JSONArray(root.getJSONArray("naturalCompare").objects().map { case ->
            val a = case.getString("a")
            val b = case.getString("b")
            val ab = ScreenshotComicRules.naturalCompare(a, b)
            checks.expect(ab == -ScreenshotComicRules.naturalCompare(b, a)) { "naturalCompare $a / $b is not antisymmetric" }
            ab
        }))
        out.put("signature", JSONArray(root.getJSONArray("signature").objects().map { case -> digest(sig(case.getString("picture"))) }))
        out.put("blank", JSONArray(root.getJSONArray("blank").objects().map { case ->
            ScreenshotComicRules.blankKind(sig(case.getString("picture"))).raw
        }))
        out.put("solidCrop", JSONArray(root.getJSONArray("solidCrop").objects().map { case ->
            val within = box(case.getJSONArray("within"))
            val got = ScreenshotComicRules.solidCrop(sig(case.getString("picture")), within)
            checks.expect(got.x0 >= within.x0 && got.y0 >= within.y0 && got.x1 <= within.x1 && got.y1 <= within.y1 && !got.isEmpty) {
                "solidCrop ${case.getString("picture")}: $got leaves $within"
            }
            boxJson(got)
        }))
        out.put("stableBands", JSONArray(root.getJSONArray("stableBands").objects().map { case ->
            val bands = ScreenshotComicRules.stableBands(case.getJSONArray("pictures").strings().map { sig(it) })
            JSONArray(listOf(bands.top, bands.bottom))
        }))
        out.put("fingerprint", JSONArray(root.getJSONArray("fingerprint").objects().map { case ->
            printJson(ScreenshotComicRules.fingerprint(sig(case.getString("picture")), box(case.getJSONArray("box"))))
        }))
        out.put("compare", JSONArray(root.getJSONArray("compare").objects().map { case ->
            val a = ScreenshotComicRules.fingerprint(sig(case.getString("a")), box(case.getJSONArray("boxA")))
            val b = ScreenshotComicRules.fingerprint(sig(case.getString("b")), box(case.getJSONArray("boxB")))
            val relation = ScreenshotComicRules.compareFingerprints(a, b)
            checks.expect(relation == ScreenshotComicRules.compareFingerprints(b, a)) { "compare ${case.getString("b")}: not symmetric" }
            JSONObject().put("relation", relation.raw).put("distance", ScreenshotComicRules.hashDistance(a, b))
        }))
        out.put("nearIdentical", JSONArray(root.getJSONArray("nearIdentical").objects().map { case ->
            ScreenshotComicRules.nearIdentical(sig(case.getString("a")), sig(case.getString("b")))
        }))
        fun batchResult(label: String, case: JSONObject): JSONObject {
            // `"mode": "photo"` (拍照导入, 2.10.0): the photo rules; no known bands, no webtoon.
            val photo = case.optString("mode") == "photo"
            val names = case.getJSONArray("pictures").strings()
            val existing = (case.optJSONArray("existing") ?: JSONArray()).objects().map {
                val s = sig(it.getString("picture"))
                ScreenshotComicRules.fingerprint(s, ScreenshotBox.full(s.width, s.height))
            }
            val known = (case.optJSONArray("knownBands") ?: JSONArray()).let { list ->
                List(list.length()) { k ->
                    val v = list.getJSONArray(k).ints()
                    ScreenshotSizeBands(v[0], v[1], ScreenshotBands(v[2], v[3]))
                }
            }
            val batch = if (photo) {
                ScreenshotComicRules.analyzePhotoBatch(names.map { sig(it) }, existing)
            } else {
                ScreenshotComicRules.analyzeBatch(names.map { sig(it) }, existing, known)
            }
            for ((i, item) in batch.items.withIndex()) {
                val s = sig(names[i])
                val b = item.box
                checks.expect(!b.isEmpty && b.x0 >= 0 && b.y0 >= 0 && b.x1 <= s.width && b.y1 <= s.height) {
                    "$label ${case.getString("name")} #$i: box $b outside the picture"
                }
                val u = item.unifiedBox
                checks.expect(u.x0 <= b.x0 && u.y0 <= b.y0 && u.x1 >= b.x1 && u.y1 >= b.y1) {
                    "$label ${case.getString("name")} #$i: unified $u does not hold $b"
                }
            }
            return JSONObject()
                .put("items", JSONArray(batch.items.map {
                    JSONObject()
                        .put("blank", it.blank.raw)
                        .put("box", boxJson(it.box))
                        .put("unified", boxJson(it.unifiedBox))
                        .put("duplicate", it.duplicate.raw)
                        .put("duplicateOf", it.duplicateOf)
                        .put("duplicateOfExisting", it.duplicateOfExisting)
                        .put("overlap", it.overlap)
                }))
                .put("suggestWebtoon", batch.suggestWebtoon)
                .put("bands", JSONArray(batch.bands.map { JSONArray(listOf(it.width, it.height, it.bands.top, it.bands.bottom)) }))
        }
        out.put("batch", JSONArray(root.getJSONArray("batch").objects().map { batchResult("batch", it) }))
        // 拍照导入 (2.10.0): the same results under the photo rules; absent in a fixture from before.
        out.put("photoBatch", JSONArray((root.optJSONArray("photoBatch") ?: JSONArray()).objects().map { case ->
            checks.expect(case.optString("mode") == "photo") { "photoBatch ${case.optString("name")}: mode is not photo" }
            val result = batchResult("photoBatch", case)
            checks.expect(!result.getBoolean("suggestWebtoon") && result.getJSONArray("bands").length() == 0) {
                "photoBatch ${case.optString("name")}: photo rules must not suggest a webtoon or find bands"
            }
            result
        }))
        out.put("overlap", JSONArray(root.getJSONArray("overlap").objects().map { case ->
            val boxA = box(case.getJSONArray("boxA"))
            val boxB = box(case.getJSONArray("boxB"))
            val o = ScreenshotComicRules.overlap(sig(case.getString("a")), boxA, sig(case.getString("b")), boxB)
            checks.expect(o >= 0 && o <= min(boxA.height, boxB.height)) { "overlap ${case.getString("b")}: $o out of range" }
            o
        }))
        out.put("slice", JSONArray(root.getJSONArray("slice").objects().map { case ->
            val names = case.getJSONArray("pictures").strings()
            val pieces = case.getJSONArray("pieces").let { list -> List(list.length()) { piece(list.getJSONArray(it)) } }
            val pages = ScreenshotComicRules.slicePages(names.map { sig(it) }, pieces)
            checkPages("slice ${case.getString("name")}", pieces, pages, checks)
            pagesJson(pages)
        }))
        out.put("webtoon", JSONArray(root.getJSONArray("webtoon").objects().map { case ->
            val names = case.getJSONArray("pictures").strings()
            val boxes = case.getJSONArray("boxes").let { list -> List(list.length()) { box(list.getJSONArray(it)) } }
            val previous = case.optJSONObject("previous")
            val plan = ScreenshotComicRules.planWebtoon(
                names.map { sig(it) }, boxes,
                previous?.let { sig(it.getString("picture")) }, previous?.let { box(it.getJSONArray("box")) }
            )
            val pieces = boxes.mapIndexedNotNull { i, b ->
                if (plan.overlaps[i] >= b.height) null else ScreenshotPiece(i, ScreenshotBox(b.x0, b.y0 + plan.overlaps[i], b.x1, b.y1))
            }
            checkPages("webtoon ${case.getString("name")}", pieces, plan.pages, checks)
            JSONObject().put("overlaps", JSONArray(plan.overlaps)).put("pages", pagesJson(plan.pages))
        }))
        out.put("suggest", JSONArray(root.getJSONArray("suggest").objects().map { case ->
            val boxes = case.getJSONArray("boxes").let { list -> List(list.length()) { box(list.getJSONArray(it)) } }
            ScreenshotComicRules.suggestWebtoon(boxes, case.getJSONArray("overlaps").ints())
        }))
        out.put("defaultWebtoon", JSONArray(root.getJSONArray("defaultWebtoon").objects().map { case ->
            val sizes = case.getJSONArray("sizes").let { list -> List(list.length()) { list.getJSONArray(it).ints().let { v -> Pair(v[0], v[1]) } } }
            ScreenshotComicRules.defaultToWebtoon(sizes)
        }))
        return out
    }

    /** Pages hold every row of [pieces] once, in order; each page within the height rules but the last. */
    private fun checkPages(label: String, pieces: List<ScreenshotPiece>, pages: List<ScreenshotPage>, checks: Checks) {
        val wanted = ArrayList<Pair<Int, Int>>()
        for (p in pieces) for (y in p.box.y0 until p.box.y1) wanted.add(Pair(p.picture, y))
        val got = ArrayList<Pair<Int, Int>>()
        for (page in pages) for (p in page.pieces) for (y in p.box.y0 until p.box.y1) got.add(Pair(p.picture, y))
        checks.expect(got == wanted) { "$label: pages do not hold the pieces' rows once in order" }
        // Height rules per strip (a strip ends where the width changes).
        var k = 0
        while (k < pages.size) {
            val width = pages[k].pieces[0].box.width
            var end = k
            while (end + 1 < pages.size && pages[end + 1].pieces[0].box.width == width) end++
            val most = max(max(1, width * ScreenshotComicRules.PAGE_MIN_PERCENT / 100), width * ScreenshotComicRules.PAGE_MAX_PERCENT / 100)
            for (i in k..end) {
                val h = pages[i].height
                checks.expect(h <= most || end == k) { "$label: page $i is $h rows (most $most)" }
                checks.expect(h >= width * ScreenshotComicRules.PAGE_MIN_PERCENT / 100 || i == end) { "$label: page $i is $h rows, too short" }
            }
            k = end + 1
        }
    }

    // JSON

    private fun same(a: Any?, b: Any?): Boolean = when {
        // Android's org.json (the host tests' classpath) has no similar().
        a is JSONObject && b is JSONObject ->
            a.length() == b.length() && a.keys().asSequence().all { key -> b.has(key) && same(a.opt(key), b.opt(key)) }
        a is JSONArray && b is JSONArray ->
            a.length() == b.length() && (0 until a.length()).all { i -> same(a.opt(i), b.opt(i)) }
        a == JSONObject.NULL || b == JSONObject.NULL -> a == b
        a is Number && b is Number -> a.toLong() == b.toLong()
        else -> a == b
    }

    private fun digest(s: ScreenshotSignature): JSONObject = JSONObject()
        .put("size", JSONArray(listOf(s.width, s.height, s.bins, s.bands)))
        .put("pixelHash", hex64(s.pixelHash))
        .put("rowMean", fnv(s.rowMean))
        .put("rowSpread", fnv(s.rowSpread))
        .put("columnMean", fnv(s.columnMean))
        .put("columnSpread", fnv(s.columnSpread))
        .put("thumb", fnv(ByteArray(s.thumb.size) { s.thumb[it].toByte() }))

    private fun printJson(f: ScreenshotFingerprint): JSONObject = JSONObject()
        .put("horizontal", hex64(f.horizontal))
        .put("vertical", hex64(f.vertical))
        .put("thumbSize", JSONArray(listOf(f.thumbWidth, f.thumbHeight)))
        .put("thumb", fnv(ByteArray(f.thumb.size) { f.thumb[it].toByte() }))

    private fun fnv(bytes: ByteArray): String {
        var hash = 0x811C9DC5.toInt()
        for (byte in bytes) {
            hash = hash xor (byte.toInt() and 0xFF)
            hash *= 16777619
        }
        return (hash.toLong() and 0xFFFFFFFFL).toString(16).padStart(8, '0')
    }

    private fun hex64(v: Long): String = v.toULong().toString(16).padStart(16, '0')

    private fun box(v: JSONArray): ScreenshotBox = v.ints().let { ScreenshotBox(it[0], it[1], it[2], it[3]) }

    private fun boxJson(b: ScreenshotBox): JSONArray = JSONArray(listOf(b.x0, b.y0, b.x1, b.y1))

    private fun piece(v: JSONArray): ScreenshotPiece = v.ints().let { ScreenshotPiece(it[0], ScreenshotBox(it[1], it[2], it[3], it[4])) }

    private fun pagesJson(pages: List<ScreenshotPage>): JSONArray = JSONArray(pages.map { page ->
        JSONArray(page.pieces.map { JSONArray(listOf(it.picture, it.box.x0, it.box.y0, it.box.x1, it.box.y1)) })
    })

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

    companion object {
        val SECTIONS = listOf(
            "sort", "filenameTime", "naturalCompare", "signature", "blank", "solidCrop", "stableBands", "fingerprint",
            "compare", "nearIdentical", "batch", "photoBatch", "overlap", "slice", "webtoon", "suggest", "defaultWebtoon"
        )
    }
}

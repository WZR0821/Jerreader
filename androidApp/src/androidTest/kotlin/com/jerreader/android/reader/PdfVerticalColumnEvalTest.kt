package com.jerreader.android.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.jerreader.android.comic.MangaPageTextReader
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.pdf.PdfOcrLine
import com.jerreader.shared.pdf.PdfOcrTextSelector
import java.io.File
import java.text.Normalizer
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Ignore
import org.junit.Test

/**
 * 2.7.0 SPEC 3.2 on a device with the real ML Kit Japanese model: a vertical
 * scanned PDF page by columns. The four pages are synthetic (self-written
 * text, `assets/pdf-eval/`, re-encoded small; the 2.7.0 evaluation set of iOS
 * `pdf-eval/RESULTS.md` is the full 28): a vertical page with little ruby
 * (em 32), one with heavy ruby (em 40), a vertical two-page spread (em 28),
 * and a horizontal Japanese page.
 *
 * Each page runs the path the PDF controller runs: the page at the size
 * `PdfTapTranslationController.ocrPage` renders it (2200 px on the long
 * side), ML Kit's whole-page pass, then [verticalOcrColumns] (the pass
 * rebuilt by columns from its characters). The lines the selector would get
 * are scored against ML Kit's own lines on the same pass; the numbers (CER
 * with the definition of the iOS evaluation, taps to sentence, seconds) go
 * to logcat, tag [TAG]. Asserted, with some room over the first device run
 * (12-07: CER 6.4 %, 5.0 %, 5.1 % against ML Kit's 15.9 %, 58.1 %, 5.4 %;
 * exact taps 7, 3, 12 against 7, 3, 10; ML Kit's time plus 0.1 s): a
 * vertical page rebuilt by columns, CER at most [MAXIMUM_VERTICAL_CER] and
 * not above ML Kit's, no fewer exact taps than ML Kit's lines, at most twice
 * ML Kit's time; the heavy-ruby page under half ML Kit's CER; the horizontal
 * page left as ML Kit read it.
 *
 * CER: NFKC, white space, punctuation and symbols removed (ー and 々 kept),
 * lines in reading order, edit distance over the truth's length. A tap is
 * the middle character of a line of the truth; it is "exact" when the
 * sentence the selector picks from the recognized lines equals the one it
 * picks from the true lines, "near" within 10 % of it.
 */
class PdfVerticalColumnEvalTest {
    private lateinit var recognizer: TextRecognizer

    @Before
    fun openRecognizer() {
        recognizer = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }

    @After
    fun closeRecognizer() {
        recognizer.close()
    }

    @Test
    fun verticalPageWithLittleRubyIsReadByColumns() {
        assertVerticalPageRead(run("v-em32-r1"))
    }

    @Test
    fun verticalPageWithHeavyRubyIsReadByColumns() {
        val result = run("v-em40-r3")
        assertVerticalPageRead(result)
        assertTrue("${result.id}: CER ${result.cer} not well under ML Kit's ${result.mlKitCer}", result.cer <= 0.5 * result.mlKitCer)
    }

    @Test
    fun verticalTwoPageSpreadIsReadByColumns() {
        assertVerticalPageRead(run("s-em28-r2"))
    }

    @Test
    fun horizontalJapanesePageStaysHorizontalAndUnchanged() {
        val result = run("h-ja-em28-r0")
        assertNull("a horizontal page is not read by columns", result.columns)
        // The lines the selector gets are ML Kit's own, untouched.
        assertEquals(result.mlKitLines, result.lines)
        assertTrue("the horizontal page was read at all", result.lines.isNotEmpty())
    }

    private fun assertVerticalPageRead(result: PageResult) {
        assertNotNull("${result.id} was not judged vertical", result.columns)
        assertTrue("${result.id}: CER ${result.cer}", result.cer <= MAXIMUM_VERTICAL_CER)
        assertTrue("${result.id}: CER ${result.cer} above ML Kit's ${result.mlKitCer}", result.cer <= result.mlKitCer + 0.005)
        assertTrue("${result.id}: ${result.exact} exact taps, ML Kit's lines ${result.mlKitExact}", result.exact >= result.mlKitExact)
        assertTrue(
            "${result.id}: ${result.seconds} s, ML Kit alone ${result.mlKitSeconds} s",
            result.seconds <= 2 * result.mlKitSeconds
        )
    }

    // region one page

    private class TruthLine(val text: String, val line: PdfOcrLine, val tap: Pair<Double, Double>?)

    private class PageResult(
        val id: String,
        val vertical: Boolean,
        val mlKitLines: List<PdfOcrLine>,
        val lines: List<PdfOcrLine>,
        val columns: PdfVerticalColumns?,
        val cer: Double,
        val mlKitCer: Double,
        val taps: Int,
        val exact: Int,
        val near: Int,
        val mlKitExact: Int,
        val seconds: Double,
        val mlKitSeconds: Double
    )

    private fun run(id: String): PageResult {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val decoded = assets.open("pdf-eval/$id.jpg").use { BitmapFactory.decodeStream(it) }
        assertNotNull("pdf-eval/$id.jpg", decoded)
        // The size PdfTapTranslationController.ocrPage renders a page at.
        val bitmap = scaledToLongSide(decoded, PRODUCTION_LONG_SIDE)
        if (bitmap !== decoded) decoded.recycle()
        val truthJson = assets.open("pdf-eval/$id.json").use { JSONObject(it.readBytes().toString(Charsets.UTF_8)) }
        val vertical = truthJson.getBoolean("vertical")
        val truth = truthLines(truthJson)
        val language = truthJson.getString("lang")
        try {
            val started = System.nanoTime()
            // The page pass of PdfTapTranslationController.ocrPage.
            val page = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), 180, TimeUnit.SECONDS)
            val mlKitSeconds = (System.nanoTime() - started) / 1e9
            val mlKit = pdfOcrLines(page.recognizedLineBoxes(), bitmap.width, bitmap.height)
            val rebuildStarted = System.nanoTime()
            val columns = verticalOcrColumns(page, bitmap.width, bitmap.height, language)
            val rebuildMs = (System.nanoTime() - rebuildStarted) / 1e6
            val seconds = (System.nanoTime() - started) / 1e9
            val lines = columns?.lines ?: mlKit
            val reference = norm(truth.sortedWith(readingOrder<TruthLine>(vertical) { it.line }).joinToString("") { it.text })
            val cer = errorRate(norm(ordered(lines, vertical)), reference)
            val mlKitCer = errorRate(norm(ordered(mlKit, vertical)), reference)
            var taps = 0
            var exact = 0
            var near = 0
            var mlKitExact = 0
            val trueLines = truth.map { it.line }
            for (item in truth) {
                val tap = item.tap ?: continue
                val oracle = sentence(tap, trueLines)?.let(::norm).orEmpty()
                if (oracle.isEmpty()) continue
                taps += 1
                val got = sentence(tap, lines)?.let(::norm).orEmpty()
                if (got == oracle) exact += 1
                if (distance(got, oracle) <= 0.1 * oracle.length) near += 1
                if (sentence(tap, mlKit)?.let(::norm).orEmpty() == oracle) mlKitExact += 1
            }
            Log.i(
                TAG,
                "page $id (${bitmap.width}x${bitmap.height}): ${if (columns == null) "horizontal" else columns.decision.name.lowercase()}, " +
                    "${columns?.columnCount ?: 0} columns (${columns?.rubyDropped ?: 0} ruby characters left out), " +
                    "CER %.1f%% (ML Kit alone %.1f%%), taps exact %d/%d near %d/%d (ML Kit alone exact %d), %.2f s (ML Kit %.2f s, rebuild %.1f ms)".format(
                        cer * 100, mlKitCer * 100, exact, taps, near, taps, mlKitExact, seconds, mlKitSeconds, rebuildMs
                    )
            )
            return PageResult(id, vertical, mlKit, lines, columns, cer, mlKitCer, taps, exact, near, mlKitExact, seconds, mlKitSeconds)
        } finally {
            bitmap.recycle()
        }
    }

    private fun truthLines(json: JSONObject): List<TruthLine> {
        val array = json.getJSONArray("lines")
        return (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            val box = item.getJSONArray("box")
            val tap = if (item.isNull("tap")) {
                null
            } else {
                item.getJSONArray("tap").let { it.getDouble(0) to it.getDouble(1) }
            }
            TruthLine(
                text = item.getString("text"),
                line = PdfOcrLine(item.getString("text"), box.getDouble(0), box.getDouble(1), box.getDouble(2), box.getDouble(3)),
                tap = tap
            )
        }
    }

    private fun sentence(tap: Pair<Double, Double>, lines: List<PdfOcrLine>): String? =
        PdfOcrTextSelector.sentence(tap.first, tap.second, lines, LanguageCode.JAPANESE, false)?.text

    // endregion

    // region recording (offline evaluation)

    /**
     * Not a check, and not part of a validation run: run by hand (take out
     * the @Ignore) to record what ML Kit reads of the four pages at the
     * production size, for offline work on [verticalOcrColumns]
     * (`pdf-eval-android` beside the 2.7.0 evaluation). Each recognition goes
     * to logcat as JSON, tag [DUMP_TAG], cut into lines of at most
     * [DUMP_CHUNK_BYTES] bytes ("<page>/prod <n>/<count> <part>"), and to a
     * file of the same content in the app's `learning-ui` folder, which the
     * validation script pulls with the screenshots. JSON: `b` a box [left,
     * top, right, bottom] in pixels, `cp` corner points flat, `a` angle, `c`
     * confidence, `t` text; blocks > lines > `els` (elements) > `sy` (symbols).
     */
    @Ignore("records ML Kit's reading for offline work; run by hand")
    @Test
    fun dumpMlKitPages() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val assets = instrumentation.context.assets
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "learning-ui").apply { mkdirs() }
        Log.i(DUMP_TAG, "device ${Build.MANUFACTURER} ${Build.MODEL} sdk ${Build.VERSION.SDK_INT} abi ${Build.SUPPORTED_ABIS.joinToString()}")
        // ML Kit loads its model on the first call; that is no page's time.
        runCatching {
            val warm = assets.open("pdf-eval/h-ja-em28-r0.jpg").use { BitmapFactory.decodeStream(it) }
            Tasks.await(recognizer.process(InputImage.fromBitmap(warm, 0)), 180, TimeUnit.SECONDS)
            warm.recycle()
        }
        for (id in VERTICAL_PAGES + "h-ja-em28-r0") {
            try {
                val source = assets.open("pdf-eval/$id.jpg").use { BitmapFactory.decodeStream(it) } ?: continue
                val production = scaledToLongSide(source, PRODUCTION_LONG_SIDE)
                if (production !== source) source.recycle()
                try {
                    dumpRecognition(id, "prod", production, directory)
                } finally {
                    production.recycle()
                }
            } catch (error: Throwable) {
                Log.w(DUMP_TAG, "page $id: dump failed", error)
            }
        }
        Log.i(DUMP_TAG, "done")
    }

    private fun dumpRecognition(id: String, variant: String, bitmap: Bitmap, directory: File) {
        val started = System.nanoTime()
        val text = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), 180, TimeUnit.SECONDS)
        val ms = millis(started)
        var lineCount = 0
        var symbolCount = 0
        val blocks = JSONArray()
        for (block in text.textBlocks) {
            val lines = JSONArray()
            for (line in block.lines) {
                lineCount += 1
                val elements = JSONArray()
                for (element in line.elements) {
                    val symbols = JSONArray()
                    for (symbol in element.symbols) {
                        symbolCount += 1
                        symbols.put(
                            node(symbol.text, symbol.boundingBox, symbol.cornerPoints)
                                .put("a", rounded1(symbol.angle))
                                .put("c", rounded3(symbol.confidence))
                        )
                    }
                    elements.put(
                        node(element.text, element.boundingBox, element.cornerPoints)
                            .put("a", rounded1(element.angle))
                            .put("c", rounded3(element.confidence))
                            .put("sy", symbols)
                    )
                }
                lines.put(
                    node(line.text, line.boundingBox, line.cornerPoints)
                        .put("a", rounded1(line.angle))
                        .put("c", rounded3(line.confidence))
                        .put("lang", line.recognizedLanguage)
                        .put("els", elements)
                )
            }
            blocks.put(
                node(null, block.boundingBox, block.cornerPoints)
                    .put("lang", block.recognizedLanguage)
                    .put("lines", lines)
            )
        }
        val json = JSONObject()
            .put("page", id)
            .put("variant", variant)
            .put("w", bitmap.width)
            .put("h", bitmap.height)
            .put("ms", ms)
            .put("blocks", blocks)
        Log.i(
            DUMP_TAG,
            "$id/$variant ${bitmap.width}x${bitmap.height}: ${text.textBlocks.size} blocks, $lineCount lines, " +
                "$symbolCount symbols, ${text.text.length} chars, $ms ms"
        )
        emit("$id/$variant", json.toString(), directory)
    }

    private fun node(text: String?, box: Rect?, corners: Array<Point>?): JSONObject {
        val json = JSONObject()
        if (text != null) json.put("t", text)
        if (box != null) json.put("b", JSONArray(listOf(box.left, box.top, box.right, box.bottom)))
        if (corners != null) json.put("cp", JSONArray(corners.flatMap { listOf(it.x, it.y) }))
        return json
    }

    /** [payload] to logcat in parts of at most [DUMP_CHUNK_BYTES] UTF-8 bytes, and to a file in [directory]. */
    private fun emit(key: String, payload: String, directory: File) {
        val parts = ArrayList<String>()
        var start = 0
        while (start < payload.length) {
            var end = start
            var bytes = 0
            while (end < payload.length) {
                val code = payload[end].code
                val size = when {
                    code < 0x80 -> 1
                    code < 0x800 -> 2
                    Character.isSurrogate(payload[end]) -> 2
                    else -> 3
                }
                if (bytes + size > DUMP_CHUNK_BYTES) break
                bytes += size
                end += 1
            }
            if (end < payload.length && end > start + 1 && Character.isHighSurrogate(payload[end - 1])) end -= 1
            parts.add(payload.substring(start, end))
            start = end
        }
        for ((index, part) in parts.withIndex()) {
            Log.i(DUMP_TAG, "$key ${index + 1}/${parts.size} $part")
            // logd keeps up with a burst of this size, but give it room.
            if (index % 40 == 39) Thread.sleep(20)
        }
        runCatching { File(directory, "pdf-ocr-${key.replace('/', '-')}.json").writeText(payload) }
    }

    private fun scaledToLongSide(bitmap: Bitmap, longSide: Int): Bitmap {
        val factor = longSide.toDouble() / maxOf(bitmap.width, bitmap.height)
        if (abs(factor - 1) < 0.001) return bitmap
        // As ocrPage: the scaled size truncated.
        val width = (bitmap.width * factor).toInt().coerceAtLeast(1)
        val height = (bitmap.height * factor).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, width, height, true)
    }

    private fun millis(started: Long): Long = (System.nanoTime() - started) / 1_000_000

    private fun rounded1(value: Float): Double = if (value.isFinite()) (value * 10).roundToInt() / 10.0 else -999.0

    private fun rounded3(value: Float): Double = if (value.isFinite()) (value * 1000).roundToInt() / 1000.0 else -999.0

    // endregion

    // region scoring (the definition of pdf-eval/score.py)

    /** The lines as the page reads: vertical right to left then top to bottom, horizontal top to bottom then left to right. */
    private fun <T> readingOrder(vertical: Boolean, line: (T) -> PdfOcrLine): Comparator<T> =
        Comparator { lhs, rhs ->
            val a = line(lhs)
            val b = line(rhs)
            if (vertical) {
                val byColumn = Math.rint(-(a.left + a.width / 2) * 200).compareTo(Math.rint(-(b.left + b.width / 2) * 200))
                if (byColumn != 0) byColumn else a.top.compareTo(b.top)
            } else {
                val byRow = Math.rint((a.top + a.height / 2) * 100).compareTo(Math.rint((b.top + b.height / 2) * 100))
                if (byRow != 0) byRow else a.left.compareTo(b.left)
            }
        }

    private fun ordered(lines: List<PdfOcrLine>, vertical: Boolean): String =
        lines.sortedWith(readingOrder<PdfOcrLine>(vertical) { it }).joinToString("") { it.text }

    private fun norm(text: String): String {
        val builder = StringBuilder()
        for (char in Normalizer.normalize(text, Normalizer.Form.NFKC)) {
            if (char.isWhitespace()) continue
            val type = Character.getType(char)
            val punctuationOrSymbol = type in PUNCTUATION_AND_SYMBOL_TYPES
            if (punctuationOrSymbol && char != 'ー' && char != '々') continue
            builder.append(char)
        }
        return builder.toString()
    }

    private fun errorRate(read: String, truth: String): Double = distance(read, truth) / maxOf(truth.length, 1).toDouble()

    private fun distance(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                current[j] = min(
                    min(previous[j] + 1, current[j - 1] + 1),
                    previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1
                )
            }
            previous = current
        }
        return previous[b.length]
    }

    // endregion

    private companion object {
        const val TAG = "PdfVerticalEval"

        val VERTICAL_PAGES = listOf("v-em32-r1", "v-em40-r3", "s-em28-r2")

        /** The long side PdfTapTranslationController.ocrPage renders a scanned page at (at least 2200 px). */
        const val PRODUCTION_LONG_SIDE = 2200

        /** A vertical page's CER may not pass this (the first device run measured 5.0–6.4 %). */
        const val MAXIMUM_VERTICAL_CER = 0.09

        /** [dumpMlKitPages]: logcat tag, bytes per logcat line (logd's limit is about 4 KB). */
        const val DUMP_TAG = "PdfOcrDump"
        const val DUMP_CHUNK_BYTES = 3000

        val PUNCTUATION_AND_SYMBOL_TYPES = setOf(
            Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
            Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
            Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL,
            Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL
        ).map { it.toInt() }.toSet()
    }
}

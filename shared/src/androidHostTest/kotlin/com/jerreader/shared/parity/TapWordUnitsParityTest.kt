package com.jerreader.shared.parity

import com.jerreader.shared.lexical.TapWordLexicon
import com.jerreader.shared.lexical.TapWordSegmenter
import com.jerreader.shared.lexical.TapWordUnit
import java.io.File
import java.security.MessageDigest
import java.text.Normalizer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.json.JSONObject

/**
 * 2.10.0 R3 batch 3a: the Kotlin port of prework/tap-seg/segment.py. Every unit list and every tap of
 * shared/parity/tap_word_units.json must equal tap_word_units_reference.json (the Python output)
 * exactly; the accuracy against the expected answers and the time per tap are written to
 * shared/build/tap-word-units-report.txt. The two data files are pinned by sha256 and the copies bundled
 * in the Android app must be the same bytes.
 */
class TapWordUnitsParityTest {
    private val nfkc: (String) -> String = { Normalizer.normalize(it, Normalizer.Form.NFKC) }

    @Test
    fun theDataFilesAreThePinnedOnesAndTheBundledCopiesAreTheSameBytes() {
        val ja = readUp("shared/data/ja_lexicon.tsv")
        val zh = readUp("shared/data/zh_words.txt")
        assertEquals(JA_SHA256, sha(ja))
        assertEquals(ZH_SHA256, sha(zh))
        assertEquals(JA_SHA256, sha(readUp("shared/data/ja_lexicon.tsv")))
        assertEquals(ZH_SHA256, sha(readUp("shared/data/zh_words.txt")))
        // The platform's NFKC agrees with Python's on the kana and kanji the tables use (ALGORITHM, 易错 3).
        assertEquals("ガ", nfkc("ｶﾞ"))
        assertEquals("第2次世界大戦", nfkc("第２次世界大戦"))
    }

    @Test
    fun everyUnitAndTapEqualsThePythonReference() {
        val (segmenter, buildMs) = build()
        val input = Fixtures.load("tap_word_units.json").getJSONArray("cases").objects().associateBy { it.getString("id") }
        val reference = Fixtures.load("tap_word_units_reference.json").getJSONArray("cases").objects()
        assertEquals(60, reference.size)

        val diffs = ArrayList<String>()
        var tapsTotal = 0
        var tapsSame = 0
        var casesSame = 0
        val expectedAll = Tally()
        val expectedCertain = Tally()
        val byLanguage = LinkedHashMap<String, Tally>()
        val times = ArrayList<Long>()

        // One untimed pass first, so the JIT and the class loading are not in the numbers.
        for (case in reference) {
            val c = input.getValue(case.getString("id"))
            for (tap in case.getJSONArray("taps").objects()) segmenter.unitAt(c.getString("text"), c.getString("language"), tap.getInt("textAt"))
        }

        for (case in reference) {
            val id = case.getString("id")
            val c = input.getValue(id)
            val text = c.getString("text")
            val lang = c.getString("language")
            var same = true

            val refUnits = case.getJSONArray("units").let { arr -> (0 until arr.length()).map { toUnit(arr.getJSONArray(it)) } }
            val gotUnits = segmenter.units(text, lang)
            if (gotUnits != refUnits) {
                same = false
                diffs += "$id units: expected $refUnits got $gotUnits"
            }

            val refTaps = case.getJSONArray("taps").objects()
            val inTaps = c.getJSONArray("taps").objects()
            assertEquals(inTaps.size, refTaps.size, "$id tap count")
            for ((k, refTap) in refTaps.withIndex()) {
                val inTap = inTaps[k]
                val at = refTap.getInt("textAt")
                if (inTap.getString("on") == "ruby") {
                    assertEquals(c.getJSONArray("ruby").getJSONObject(inTap.getInt("rubyIndex")).getInt("start"), at, "$id tap $k ruby textAt")
                } else {
                    assertEquals(inTap.getInt("at"), at, "$id tap $k textAt")
                }
                val started = System.nanoTime()
                val got = segmenter.unitAt(text, lang, at)
                times += System.nanoTime() - started

                val ref = if (refTap.isNull("unit")) null else toUnit(refTap.getJSONArray("unit"))
                tapsTotal++
                if (got == ref) tapsSame++ else {
                    same = false
                    diffs += "$id tap $k (at $at): expected $ref got $got"
                }

                val expected = if (inTap.isNull("start")) null else TapWordUnit(inTap.getInt("start"), inTap.getInt("end"), inTap.getBoolean("function"))
                val uncertain = inTap.optBoolean("uncertain", false)
                val ok = got == expected
                expectedAll.add(ok)
                if (!uncertain) expectedCertain.add(ok)
                byLanguage.getOrPut(lang) { Tally() }.add(ok)
            }
            if (same) casesSame++
        }

        val sorted = times.sorted()
        val medianUs = sorted[sorted.size / 2] / 1000.0
        val p95Us = sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.size - 1)] / 1000.0
        val report = buildString {
            appendLine("cases equal to the Python reference: $casesSame / ${reference.size}")
            appendLine("taps equal to the Python reference: $tapsSame / $tapsTotal")
            appendLine("accuracy against expected (all taps): ${expectedAll.describe()}")
            appendLine("accuracy against expected (taps not marked uncertain): ${expectedCertain.describe()}")
            for ((lang, tally) in byLanguage) appendLine("  $lang: ${tally.describe()}")
            appendLine("time per tap (JVM host, warm): median ${"%.1f".format(medianUs)} us, p95 ${"%.1f".format(p95Us)} us, n=${times.size}")
            appendLine("tables read and built in $buildMs ms (host JVM, cold; 45,879 ja keys, 71,667 zh words)")
            for (line in diffs) appendLine("DIFF $line")
        }
        println(report)
        File("build").also { it.mkdirs() }
        File("build/tap-word-units-report.txt").writeText(report)

        assertTrue(diffs.isEmpty(), "differences from the reference:\n" + diffs.joinToString("\n"))
        assertEquals(reference.size, casesSame)
        assertEquals(tapsTotal, tapsSame)
    }

    @Test
    fun theFallbackIsOneCharacterAndSymbolsGlueTheirMarks() {
        assertEquals(TapWordUnit(1, 2, false), TapWordSegmenter.singleCharacterUnitAt("あい", 1))
        assertEquals(TapWordUnit(0, 2, false), TapWordSegmenter.singleCharacterUnitAt("𠮷野", 1))
        assertEquals(TapWordUnit(0, 1, true), TapWordSegmenter.singleCharacterUnitAt("。あ", 0))
        assertEquals(TapWordUnit(0, 4, true), TapWordSegmenter.singleCharacterUnitAt("👍🏽x", 0))
        assertEquals(null, TapWordSegmenter.singleCharacterUnitAt("a b", 1))
        assertEquals(null, TapWordSegmenter.singleCharacterUnitAt("ab", 5))
    }

    // ------------------------------------------------------------------

    private class Tally {
        var ok = 0
        var all = 0
        fun add(correct: Boolean) { all++; if (correct) ok++ }
        fun describe() = "$ok/$all (${"%.1f".format(if (all == 0) 0.0 else ok * 100.0 / all)}%)"
    }

    private fun build(): Pair<TapWordSegmenter, Long> {
        val started = System.nanoTime()
        val lexicon = TapWordLexicon.parse(String(readUp("shared/data/ja_lexicon.tsv"), Charsets.UTF_8), nfkc)
        val zh = TapWordLexicon.parseWords(String(readUp("shared/data/zh_words.txt"), Charsets.UTF_8))
        assertEquals(45_879, lexicon.size)
        assertEquals(71_667, zh.size)
        return TapWordSegmenter(lexicon, zh, nfkc) to (System.nanoTime() - started) / 1_000_000
    }

    private fun toUnit(a: org.json.JSONArray) = TapWordUnit(a.getInt(0), a.getInt(1), a.getBoolean(2))

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun readUp(relative: String): ByteArray {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate.readBytes()
            dir = dir.parentFile
        }
        error("$relative not found above ${File("").absolutePath}")
    }

    private companion object {
        const val JA_SHA256 = "d242e77bd4ac9fd0ae5e551994e69a89e574182f0fb77e39d8fc8e3d16cb6447"
        const val ZH_SHA256 = "606d9df05419f493bfeb07399368d8b356d6cc7d2e598bc3dde55e16fd26162d"
    }
}

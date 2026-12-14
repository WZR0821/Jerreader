package com.jerreader.android.reader

import android.icu.text.BreakIterator
import android.icu.util.ULocale
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 2.10.0 R3 batch 3a: how well the reader's present segmentation (android.icu word BreakIterator per language, the
 * breaks [JapaneseWordBreaks] hands to the short-tap script for Japanese) does on the tap-word cases. Only the
 * accuracy is recorded, nothing is changed and nothing is asserted about it: ICU needs a device, so this runs after
 * the merge. A tap selects the segment that holds the tapped character; a segment whose rule status is below
 * WORD_NONE_LIMIT (punctuation, spaces) is a non-word, which is the function-word answer; a tap on white space has no unit.
 * The short-tap script's own merging rules on top of ICU (they run in the WebView) are not part of this number.
 *
 * Result: logcat tag TapWordCurrent and `tap-word-current-segmentation.txt` in the app's files directory.
 */
class TapWordCurrentSegmentationTest {
    private class Tally {
        var ok = 0
        var all = 0
        fun add(correct: Boolean) { all++; if (correct) ok++ }
        fun describe() = "$ok/$all (${"%.1f".format(if (all == 0) 0.0 else ok * 100.0 / all)}%)"
    }

    @Test
    fun recordTheAccuracyOfTheReadersCurrentSegmentation() {
        val context = InstrumentationRegistry.getInstrumentation().context
        val fixture = JSONObject(context.assets.open("tap_word_units.json").bufferedReader(Charsets.UTF_8).use { it.readText() })
        val cases = fixture.getJSONArray("cases")
        val all = Tally()
        val certain = Tally()
        val byLanguage = LinkedHashMap<String, Tally>()
        val misses = ArrayList<String>()
        for (index in 0 until cases.length()) {
            val case = cases.getJSONObject(index)
            val text = case.getString("text")
            val language = case.getString("language")
            val segments = segments(text, language)
            val taps = case.getJSONArray("taps")
            for (k in 0 until taps.length()) {
                val tap = taps.getJSONObject(k)
                val at = if (tap.getString("on") == "ruby") {
                    case.getJSONArray("ruby").getJSONObject(tap.getInt("rubyIndex")).getInt("start")
                } else {
                    tap.getInt("at")
                }
                val got = segments.firstOrNull { at >= it.start && at < it.end }
                    ?.takeUnless { text.substring(it.start, it.end).isBlank() }
                    ?.let { Triple(it.start, it.end, !it.wordLike) }
                val expected = if (tap.isNull("start")) null else Triple(tap.getInt("start"), tap.getInt("end"), tap.getBoolean("function"))
                val ok = got == expected
                all.add(ok)
                if (!tap.optBoolean("uncertain", false)) certain.add(ok)
                byLanguage.getOrPut(language) { Tally() }.add(ok)
                if (!ok) misses += "${case.getString("id")} at $at: expected $expected got $got"
            }
        }
        val report = buildString {
            appendLine("reader current segmentation (android.icu word BreakIterator) on tap_word_units.json")
            appendLine("all taps: ${all.describe()}")
            appendLine("taps not marked uncertain: ${certain.describe()}")
            for ((language, tally) in byLanguage) appendLine("  $language: ${tally.describe()}")
            misses.forEach { appendLine("MISS $it") }
        }
        Log.i("TapWordCurrent", report)
        File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "tap-word-current-segmentation.txt").writeText(report)
        // Nothing about the accuracy is asserted; the log and the file are the result. Only the fixture must have been read.
        assertEquals(60, cases.length())
    }

    private class Segment(val start: Int, val end: Int, val wordLike: Boolean)

    private fun segments(text: String, language: String): List<Segment> {
        val locale = when (language) {
            "ja" -> ULocale.JAPANESE
            "zh" -> ULocale.SIMPLIFIED_CHINESE
            else -> ULocale.ENGLISH
        }
        val iterator = BreakIterator.getWordInstance(locale)
        iterator.setText(text)
        val out = ArrayList<Segment>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            out += Segment(start, end, iterator.ruleStatus >= BreakIterator.WORD_NONE_LIMIT)
            start = end
            end = iterator.next()
        }
        return out
    }
}

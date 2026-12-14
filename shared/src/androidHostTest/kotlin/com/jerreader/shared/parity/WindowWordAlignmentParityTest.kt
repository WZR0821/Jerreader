package com.jerreader.shared.parity

import com.jerreader.shared.lexical.AlignmentAnswer
import com.jerreader.shared.lexical.AlignmentAnswerParser
import com.jerreader.shared.lexical.AlignmentPrompt
import com.jerreader.shared.lexical.AlignmentSession
import com.jerreader.shared.lexical.DictionaryFallback
import com.jerreader.shared.lexical.GlossSource
import com.jerreader.shared.lexical.TapKind
import com.jerreader.shared.lexical.TapPolicy
import com.jerreader.shared.lexical.TextRange
import org.json.JSONArray
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowWordAlignmentParityTest {
    private val doc = Fixtures.load("window_word_alignment.json")

    private fun range(a: JSONArray) = TextRange(a.getInt(0), a.getInt(1))
    private fun rangeOrNull(a: JSONArray?) = a?.let { range(it) }

    @Test
    fun promptAssembly() {
        val p = doc.getJSONObject("prompt")
        assertEquals(p.getString("system"), AlignmentPrompt.SYSTEM)
        val cases = p.getJSONArray("cases").objects()
        assertTrue(cases.isNotEmpty())
        for (c in cases) {
            assertEquals(
                c.getString("expectedUser"),
                AlignmentPrompt.userMessage(c.getString("translation"), c.getString("source"), c.getInt("start"), c.getInt("end")),
                c.getString("name"),
            )
        }
    }

    @Test
    fun promptPrefixIsStableAcrossTapsOnOneCard() {
        // SPEC: several taps on one card share everything before the 【 (provider prefix cache)
        val a = AlignmentPrompt.userMessage("T", "ABCDEF", 1, 2)
        val b = AlignmentPrompt.userMessage("T", "ABCDEF", 4, 5)
        assertEquals("译文：T\n原文：A【B】CDEF", a)
        assertEquals("译文：T\n原文：ABCD【E】F", b)
        assertTrue(a.startsWith("译文：T\n原文：A") && b.startsWith("译文：T\n原文：A"))
    }

    @Test
    fun replyParsing() {
        val cases = doc.getJSONObject("parse").getJSONArray("cases").objects()
        assertTrue(cases.size >= 20)
        for (c in cases) {
            val got = AlignmentAnswerParser.parse(c.getString("reply"), c.getString("translation"))
            val e = c.getJSONObject("expected")
            assertEquals(e.getBoolean("correspondence"), got.correspondence, "${c.getString("name")} correspondence")
            assertEquals(e.getJSONArray("ranges").let { a -> (0 until a.length()).map { range(a.getJSONArray(it)) } }, got.ranges, "${c.getString("name")} ranges")
        }
    }

    @Test
    fun noRequestDecisions() {
        for (c in doc.getJSONObject("noRequest").getJSONArray("cases").objects()) {
            val kind = when (c.getString("kind")) {
                "tap" -> TapKind.Tap
                "revisionState" -> TapKind.RevisionState
                "nonAITranslation" -> TapKind.NonAiTranslation
                "selection" -> TapKind.Selection
                else -> error(c.getString("kind"))
            }
            val found = !c.isNull("start")
            val fn = if (c.isNull("unitIsFunctionWord")) false else c.getBoolean("unitIsFunctionWord")
            val d = TapPolicy.decide(kind, found, fn)
            val e = c.getJSONObject("expected")
            val name = c.getString("name")
            if (e.has("sendsRequest")) assertEquals(e.getBoolean("sendsRequest"), d.sendsRequest, "$name sendsRequest")
            if (e.has("showsNoCorrespondenceLine")) assertEquals(e.getBoolean("showsNoCorrespondenceLine"), d.showsNoCorrespondenceLine, "$name line")
            if (e.has("highlightsSource")) assertEquals(e.getBoolean("highlightsSource"), d.highlightsSource, "$name highlight")
            if (e.has("ignoresTap")) assertEquals(e.getBoolean("ignoresTap"), d.ignoresTap, "$name ignoresTap")
            if (e.has("usesFallback")) assertEquals(e.getBoolean("usesFallback"), d.usesFallback, "$name usesFallback")
            // a non-fallback kind never reports usesFallback, a revision tap never does anything
            if (kind == TapKind.RevisionState) assertFalse(d.sendsRequest || d.highlightsSource || d.showsNoCorrespondenceLine, name)
        }
        assertEquals("这个词在译文里没有单独对应", AlignmentPrompt.NO_CORRESPONDENCE_LINE)
        assertEquals(doc.getJSONObject("fallback").getString("hint"), AlignmentPrompt.NO_CORRESPONDENCE_LINE)
    }

    @Test
    fun dictionaryFallback() {
        val cases = doc.getJSONObject("fallback").getJSONArray("cases").objects()
        assertTrue(cases.size >= 15)
        for (c in cases) {
            val name = c.getString("name")
            val r = DictionaryFallback.match(c.getString("entryZh"), c.getString("language"), c.getString("translation"), c.getString("source"), c.getInt("start"), c.getInt("end"))
            val e = c.getJSONObject("expected")
            assertEquals(e.getJSONArray("candidates").strings(), r.candidates, "$name candidates")
            assertEquals(e.strOrNull("matched"), r.matched, "$name matched")
            assertEquals(rangeOrNull(e.optJSONArray("range")), r.range, "$name range")
            assertEquals(e.getBoolean("showsNoCorrespondenceLine"), r.showsNoCorrespondenceLine, "$name line")
        }
    }

    @Test
    fun dictionaryFallbackThroughTheInterface() {
        val cases = doc.getJSONObject("fallback").getJSONArray("cases").objects()
        val c = cases.first()
        val dict = GlossSource { word, language -> if (word == "成績" && language == c.getString("language")) c.getString("entryZh") else null }
        val viaDict = DictionaryFallback.match(dict, "成績", c.getString("language"), c.getString("translation"), c.getString("source"), c.getInt("start"), c.getInt("end"))
        assertEquals(c.getJSONObject("expected").strOrNull("matched"), viaDict.matched)
        val missing = DictionaryFallback.match(dict, "未登録", "ja", "x", "y", 0, 1)
        assertNull(missing.matched)
        assertTrue(missing.showsNoCorrespondenceLine)
    }

    @Test
    fun tapSequences() {
        val seqs = doc.getJSONObject("tapSequences")
        assertEquals(250L, seqs.getLong("debounceMs"))
        assertEquals(250L, AlignmentSession.DEBOUNCE_MS)
        for (c in seqs.getJSONArray("cases").objects()) {
            val name = c.getString("name")
            val session = AlignmentSession<String>(seqs.getLong("debounceMs"))
            val sent = ArrayList<Pair<Long, TextRange>>()
            fun record(r: com.jerreader.shared.lexical.SentRequest?) { if (r != null) sent.add(r.atMs to r.range) }
            // timers that expire strictly before an event fire first; at the same instant the session itself counts a
            // due request as already sent when the event is a tap or tapEmpty
            fun fireBefore(t: Long, inclusive: Boolean) {
                while (true) {
                    val due = session.nextDueMs() ?: break
                    if (if (inclusive) due > t else due >= t) break
                    record(session.due(due))
                }
            }
            for (ev in c.getJSONArray("events").objects()) {
                val at = ev.getLong("atMs")
                when (ev.getString("type")) {
                    "tap" -> { fireBefore(at, false); record(session.tap(at, range(ev.getJSONArray("range"))).sent) }
                    "tapEmpty" -> { fireBefore(at, false); record(session.tapEmpty(at)) }
                    "response" -> { fireBefore(at, true); session.response(range(ev.getJSONArray("range")), ev.getString("reply")) }
                    "requestFailed" -> { fireBefore(at, true); session.requestFailed(range(ev.getJSONArray("range"))) }
                    else -> error(ev.getString("type"))
                }
            }
            fireBefore(Long.MAX_VALUE, true)
            val e = c.getJSONObject("expected")
            val expSent = e.getJSONArray("requestsSent").objects().map { it.getLong("atMs") to range(it.getJSONArray("range")) }
            assertEquals(expSent, sent, "$name requests")
            assertEquals(e.getJSONArray("cacheKeysAtEnd").let { a -> (0 until a.length()).map { range(a.getJSONArray(it)) } }, session.cachedRanges, "$name cache")
            assertEquals(rangeOrNull(e.optJSONArray("selectionAtEnd")), session.selection, "$name selection")
        }
    }

    @Test
    fun inFlightRangeIsNotRequestedTwice() {
        val s = AlignmentSession<AlignmentAnswer>()
        val a = TextRange(0, 2)
        val b = TextRange(3, 5)
        s.tap(0, a)
        assertEquals(a, s.due(250)?.range)
        s.tap(300, b)          // a's request is out, b is selected
        s.tap(400, a)          // back to a before its answer: no second request
        assertNull(s.nextDueMs())
        s.response(a, AlignmentAnswer.NONE)
        assertTrue(s.isCached(a))
        // a request that failed can be sent again
        val f = TextRange(6, 8)
        s.tap(1000, f); assertEquals(f, s.due(1250)?.range)
        s.tap(1300, b); s.tap(1400, f)
        assertNull(s.nextDueMs())
        s.requestFailed(f)
        s.tap(1500, b); s.tap(1600, f)
        assertEquals(1850L, s.nextDueMs())
    }

    @Test
    fun hintIsShownOncePerCard() {
        val s = AlignmentSession<String>()
        assertTrue(s.takeHint())
        assertFalse(s.takeHint())
    }
}

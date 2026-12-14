package com.jerreader.shared.parity

import com.jerreader.shared.ai.DegradedReason
import com.jerreader.shared.ai.JsonExtractor
import com.jerreader.shared.ai.JsonValue
import com.jerreader.shared.ai.RetryReason
import com.jerreader.shared.ai.StrictJson
import com.jerreader.shared.ai.StructuredCall
import com.jerreader.shared.ai.StructuredFormat
import com.jerreader.shared.ai.StructuredOutcome
import com.jerreader.shared.ai.StructuredRequest
import com.jerreader.shared.ai.StructuredText
import com.jerreader.shared.ai.StructuredTransport
import com.jerreader.shared.ai.StructuredTransportResult
import com.jerreader.shared.ai.TermsValidator
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StructuredCallParityTest {
    private val doc = Fixtures.load("structured_call.json")

    private fun fmt(id: String) = assertNotNull(StructuredFormat.fromId(id), "format $id")

    @Test
    fun jsonExtraction() {
        for (c in doc.getJSONObject("jsonExtraction").getJSONArray("cases").objects()) {
            assertEquals(c.strOrNull("json"), JsonExtractor.extract(c.getString("text")), c.getString("name"))
        }
    }

    @Test
    fun textExtraction() {
        for (c in doc.getJSONArray("textExtraction").objects()) {
            val body = StrictJson.parse(c.getJSONObject("body").toString())
            assertEquals(c.getString("text"), StructuredText.extract(fmt(c.getString("format")), body), c.getString("name"))
        }
    }

    @Test
    fun retryTextsMatchFixture() {
        val retry = doc.getJSONObject("retry")
        assertEquals(retry.getString("userSuffix"), StructuredCall.RETRY_SUFFIX_TEMPLATE)
        val reasons = retry.getJSONObject("reasons")
        for (r in RetryReason.entries) assertEquals(reasons.getString(r.code), r.text, r.code)
        assertEquals(RetryReason.entries.size, reasons.length())
    }

    /** every field of [subset] present in [actual] with the same value; arrays: same length, element-wise subset. */
    private fun subset(subset: JsonValue, actual: JsonValue?, path: String) {
        when (subset) {
            is JsonValue.Obj -> {
                val a = actual as? JsonValue.Obj ?: error("$path: not an object")
                for ((k, v) in subset.fields) subset(v, a[k], "$path.$k")
            }
            is JsonValue.Arr -> {
                val a = actual as? JsonValue.Arr ?: error("$path: not an array")
                assertEquals(subset.items.size, a.items.size, "$path length")
                subset.items.forEachIndexed { i, v -> subset(v, a.items[i], "$path[$i]") }
            }
            else -> assertEquals(subset, actual, path)
        }
    }

    @Test
    fun requestBodies() {
        val req = doc.getJSONObject("requests")
        for (c in req.getJSONArray("cases").objects()) {
            val f = fmt(c.getString("format"))
            val built = StructuredRequest(f, req.getString("model"), req.getString("system"), req.getString("user"))
            val parsed = assertNotNull(StrictJson.parse(built.body().toJson()), "${f.id}: body is valid JSON")
            subset(assertNotNull(StrictJson.parse(c.getJSONObject("subset").toString())), parsed, f.id)
            c.optJSONArray("absent")?.strings()?.forEach { k -> assertNull((parsed as JsonValue.Obj)[k], "${f.id}: $k must be absent") }
            // JSON mode adds fields but keeps the subset
            val withMode = StructuredRequest(f, req.getString("model"), req.getString("system"), req.getString("user"), jsonMode = true)
            subset(assertNotNull(StrictJson.parse(c.getJSONObject("subset").toString())), StrictJson.parse(withMode.body().toJson()), "${f.id} jsonMode")
        }
    }

    private class FakeTransport(private val responses: List<JSONObject>) : StructuredTransport {
        val sent = ArrayList<StructuredRequest>()
        override suspend fun send(request: StructuredRequest): StructuredTransportResult {
            val i = sent.size
            sent.add(request)
            check(i < responses.size) { "more requests than the case has responses" }
            val r = responses[i]
            return StructuredTransportResult.Response(r.getInt("status"), r.getJSONObject("body").toString())
        }
    }

    @Test
    fun flowCases() {
        val req = doc.getJSONObject("requests")
        for (c in doc.getJSONArray("cases").objects()) {
            val name = c.getString("name")
            val format = fmt(c.getString("format"))
            assertEquals("terms", c.getString("validator"), name)
            val sentences = c.getJSONArray("sentences").strings()
            val transport = FakeTransport(c.getJSONArray("responses").objects())
            val request = StructuredRequest(format, req.getString("model"), req.getString("system"), req.getString("user"))
            val result = runSuspend { StructuredCall.run(transport, request, TermsValidator(sentences)) }
            val e = c.getJSONObject("expected")
            assertEquals(e.getString("outcome") == "parsed", result.outcome == StructuredOutcome.Parsed, "$name outcome")
            assertEquals(e.getInt("requestCount"), result.requestCount, "$name requestCount")
            assertEquals(result.requestCount, transport.sent.size, "$name requests sent")
            assertEquals(e.strOrNull("retryReason"), result.retryReason?.code, "$name retryReason")
            assertEquals(e.strOrNull("degradedReason"), result.degradedReason?.code, "$name degradedReason")
            if (e.isNull("result")) {
                assertNull(result.items, "$name result")
            } else {
                val exp = e.getJSONArray("result").objects()
                val got = assertNotNull(result.items, "$name result")
                assertEquals(exp.size, got.size, "$name result size")
                exp.forEachIndexed { i, x ->
                    assertEquals(x.getInt("sentence"), got[i].sentence, "$name item $i sentence")
                    assertEquals(x.getString("surface"), got[i].surface, "$name item $i surface")
                    assertEquals(x.strOrNull("reading"), got[i].reading, "$name item $i reading")
                }
            }
            val expDropped = e.getJSONArray("dropped").objects()
            assertEquals(expDropped.map { it.getInt("index") to it.getString("reason") }, result.dropped.map { it.index to it.reason.code }, "$name dropped")
            // the retry: same format and system, user message = original + suffix, nothing else changes
            if (transport.sent.size == 2) {
                assertEquals(e.getString("secondUserMessage"), transport.sent[1].user, "$name second user message")
                assertEquals(e.getString("secondUserMessage"), result.retryUserMessage, "$name retryUserMessage")
                assertEquals(transport.sent[0].system, transport.sent[1].system, "$name system")
                assertEquals(transport.sent[0].format, transport.sent[1].format, "$name format")
                assertEquals(request.user, transport.sent[0].user, "$name first user")
            } else {
                assertTrue(!e.has("secondUserMessage"), "$name has no second message")
                assertNull(result.retryUserMessage)
            }
        }
    }

    @Test
    fun networkFailureDoesNotRetry() {
        val transport = StructuredTransport { StructuredTransportResult.Failure("timeout") }
        val r = runSuspend {
            StructuredCall.run(transport, StructuredRequest(StructuredFormat.ChatCompletions, "m", "s", "u"), TermsValidator(listOf("x")))
        }
        assertEquals(StructuredOutcome.Degraded, r.outcome)
        assertEquals(1, r.requestCount)
        assertEquals(DegradedReason.RequestFailed, r.degradedReason)
        assertNull(r.retryReason)
    }

    @Test
    fun retryHttpFailureDegradesAsRequestFailed() {
        var n = 0
        val transport = StructuredTransport {
            n++
            if (n == 1) StructuredTransportResult.Response(200, """{"choices":[{"message":{"content":"no json here"}}]}""")
            else StructuredTransportResult.Response(500, "{}")
        }
        val r = runSuspend {
            StructuredCall.run(transport, StructuredRequest(StructuredFormat.ChatCompletions, "m", "s", "u"), TermsValidator(listOf("x")))
        }
        assertEquals(2, r.requestCount)
        assertEquals(DegradedReason.RequestFailed, r.degradedReason)
        assertEquals(RetryReason.NotJson, r.retryReason)
    }

    @Test
    fun strictParserEdges() {
        val bad = listOf("{'a':1}", "{\"a\":1,}", "{a:1}", "{\"a\":01}", "{\"a\":NaN}", "{\"a\":\"x\ty\"}", "{\"a\":1} x", "[1,]", "{\"a\":\"\\x\"}", "{\"a\":+1}", "{\"a\":1.}", "{\"a\":.5}", "")
        for (b in bad) assertNull(StrictJson.parse(b), "must reject: $b")
        val good = listOf("{}", "[]", "{\"a\":[1,2.5e3,-0,true,false,null,\"\\u00e9\\ud83d\\ude00\\n\"]}", " \t\r\n{\"a\" : 1 }\n")
        for (g in good) assertNotNull(StrictJson.parse(g), "must accept: $g")
        val v = StrictJson.parse("{\"a\":\"\\u00e9\\ud83d\\ude00\\n\\\"\"}") as JsonValue.Obj
        assertEquals("é😀\n\"", v.string("a"))
        assertEquals(v, StrictJson.parse(v.toJson()))
        assertTrue((StrictJson.parse("{\"n\":1.0}") as JsonValue.Obj)["n"].let { it is JsonValue.Num && !it.isInteger })
    }

    @Test
    fun loneSurrogatesAndDepth() {
        assertEquals("\uFFFD", (StrictJson.parse("{\"a\":\"\\ud800\"}") as JsonValue.Obj).string("a"))
        assertEquals("\uFFFDx", (StrictJson.parse("{\"a\":\"\\udc00x\"}") as JsonValue.Obj).string("a"))
        assertEquals("\uD83D\uDE00", (StrictJson.parse("{\"a\":\"\\ud83d\\ude00\"}") as JsonValue.Obj).string("a"))
        assertEquals("\uFFFD\uFFFD", (StrictJson.parse("{\"a\":\"\\ude00\\ud83d\"}") as JsonValue.Obj).string("a"))
        assertNotNull(StrictJson.parse("[".repeat(256) + "]".repeat(256)))
        assertNull(StrictJson.parse("[".repeat(257) + "]".repeat(257)))
    }
}

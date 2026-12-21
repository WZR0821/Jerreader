package com.jerreader.shared.parity

import com.jerreader.shared.translation.AIFeature
import com.jerreader.shared.translation.AIStreamOptionsPolicy
import com.jerreader.shared.translation.AIUsage
import com.jerreader.shared.translation.AIUsageAccumulator
import com.jerreader.shared.translation.AIUsageEstimator
import com.jerreader.shared.translation.AIUsageNumberFormat
import com.jerreader.shared.translation.AIUsageWire
import com.jerreader.shared.translation.DeepSeekBalanceParser
import com.jerreader.shared.translation.DeepSeekBalanceRules
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.9.0 AI 用量计数: reads shared/parity/ai_usage.json against the shared Kotlin rules (how a
 * usage count is read from each wire format, whole and streamed, which providers are asked for
 * usage in a stream, the estimate, the feature ids and the DeepSeek balance). iOS runs the same
 * file in its host-test suite, so a change on one side that the other does not make fails one
 * of the two.
 */
class AIUsageParityTest {
    private val fixture = fixture("ai_usage.json")

    @Test
    fun featureIdsMatchTheFixture() {
        val expected = fixture.getJSONArray("features").objects().map { it.getString("id") to it.getString("title") }
        assertEquals(expected, AIFeature.entries.map { it.id to it.title })
        assertEquals(AIFeature.OTHER, AIFeature.fromId("something-new"))
        assertEquals(AIFeature.OTHER, AIFeature.fromId(null))
    }

    @Test
    fun wholeBodiesGiveTheExpectedUsage() {
        val cases = fixture.getJSONArray("bodies").objects()
        assertTrue(cases.size >= 6)
        cases.forEach { case ->
            val name = case.getString("name")
            val wire = AIUsageWire.fromRaw(case.getString("format"))
            assertNotNull(wire, "$name: format")
            assertUsage(case.opt("expected"), AIUsageAccumulator.ofBody(wire, case.getJSONObject("body")), name)
        }
    }

    @Test
    fun streamsGiveTheExpectedUsage() {
        val cases = fixture.getJSONArray("streams").objects()
        assertTrue(cases.size >= 8)
        cases.forEach { case ->
            val name = case.getString("name")
            val wire = AIUsageWire.fromRaw(case.getString("format"))
            assertNotNull(wire, "$name: format")
            val accumulator = AIUsageAccumulator(wire)
            case.getJSONArray("events").objects().forEach(accumulator::feed)
            assertUsage(case.opt("expected"), accumulator.usage, name)
        }
    }

    @Test
    fun onlyTheListedProvidersAreAskedForUsage() {
        val cases = fixture.getJSONObject("streamOptions").getJSONArray("cases").objects()
        assertEquals(11, cases.size)
        cases.forEach { case ->
            val provider = case.getString("provider")
            assertEquals(case.getBoolean("sendsIncludeUsage"), AIStreamOptionsPolicy.sendsIncludeUsage(provider), provider)
        }
    }

    @Test
    fun theEstimateMatchesTheFixture() {
        val cases = fixture.getJSONObject("estimate").getJSONArray("cases").objects()
        assertTrue(cases.size >= 6)
        cases.forEach { case ->
            val text = case.getString("text")
            assertEquals(case.getInt("tokens"), AIUsageEstimator.tokens(text), "estimate of \"$text\"")
        }
    }

    @Test
    fun theNumbersOnScreenMatchTheFixture() {
        val cases = fixture.getJSONObject("numberFormat").getJSONArray("cases").objects()
        // Every case of the fixture, so a case added on one side is not skipped on the other.
        assertEquals(11, cases.size)
        cases.forEach { case ->
            val value = case.getLong("value")
            assertEquals(case.getString("text"), AIUsageNumberFormat.tokens(value), "format of $value")
        }
    }

    @Test
    fun theRecordingRulesAreStatedInTheFixture() {
        // The rules themselves are exercised by android usage/AIUsageRecordingTest; this keeps the
        // section from being dropped from the file unnoticed.
        assertTrue(fixture.getJSONObject("recording").getString("description").isNotBlank())
    }

    @Test
    fun theBalanceAddressAndLineMatchTheFixture() {
        val balance = fixture.getJSONObject("balance")
        balance.getJSONArray("urls").objects().forEach { case ->
            val base = case.getString("baseURL")
            val expected = if (case.isNull("expected")) null else case.getString("expected")
            assertEquals(expected, DeepSeekBalanceRules.url(base), base)
        }
        val cases = balance.getJSONArray("cases").objects()
        assertEquals(3, cases.size)
        cases.forEach { case ->
            val name = case.getString("name")
            val expected = case.getJSONObject("expected")
            val actual = DeepSeekBalanceParser.parse(case.getJSONObject("body").toString())
            assertNotNull(actual, name)
            assertEquals(expected.getBoolean("available"), actual.available, "$name: available")
            assertEquals(expected.getString("display"), actual.display, "$name: display")
            assertEquals(if (expected.isNull("note")) null else expected.getString("note"), actual.note, "$name: note")
            val entries = expected.getJSONArray("entries").objects()
            assertEquals(entries.size, actual.entries.size, "$name: entries")
            entries.forEachIndexed { index, entry ->
                val got = actual.entries[index]
                assertEquals(entry.getString("currency"), got.currency, "$name: currency")
                assertEquals(entry.getString("total"), got.total, "$name: total")
                assertEquals(entry.getString("granted"), got.granted, "$name: granted")
                assertEquals(entry.getString("toppedUp"), got.toppedUp, "$name: toppedUp")
            }
        }
    }

    private fun assertUsage(expected: Any?, actual: AIUsage?, name: String) {
        if (expected == null || expected == JSONObject.NULL) {
            assertNull(actual, "$name: no usage")
            return
        }
        val fields = expected as JSONObject
        assertNotNull(actual, "$name: usage")
        assertEquals(int(fields, "inputTokens"), actual.inputTokens, "$name: inputTokens")
        assertEquals(int(fields, "cachedInputTokens"), actual.cachedInputTokens, "$name: cachedInputTokens")
        assertEquals(int(fields, "outputTokens"), actual.outputTokens, "$name: outputTokens")
        assertEquals(int(fields, "reasoningTokens"), actual.reasoningTokens, "$name: reasoningTokens")
        assertEquals(int(fields, "providerTotalTokens"), actual.providerTotalTokens, "$name: total")
        assertEquals(int(fields, "toolInputTokens"), actual.toolInputTokens, "$name: tools")
    }

    private fun int(fields: JSONObject, name: String): Int? = if (fields.isNull(name)) null else fields.getInt(name)

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private fun fixture(name: String): JSONObject {
        // Gradle runs host tests from the module directory; walk up so the test
        // also finds the file when run from the repository root.
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            for (candidate in listOf(File(dir, "parity/$name"), File(dir, "shared/parity/$name"))) {
                if (candidate.isFile) return JSONObject(candidate.readText())
            }
            dir = dir.parentFile
        }
        error("parity fixture $name not found")
    }
}

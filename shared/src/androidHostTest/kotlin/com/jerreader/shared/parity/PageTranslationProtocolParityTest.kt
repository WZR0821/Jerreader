package com.jerreader.shared.parity

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.AIReadingActionPolicy
import com.jerreader.shared.translation.MangaPageBatchAnswer
import com.jerreader.shared.translation.MangaPageBlockTranslation
import com.jerreader.shared.translation.MangaPageContextLine
import com.jerreader.shared.translation.MangaPagePerBlockTranslator
import com.jerreader.shared.translation.MangaPageStreamParser
import com.jerreader.shared.translation.MangaPageTextBlock
import com.jerreader.shared.translation.MangaPageTranslationFailure
import com.jerreader.shared.translation.MangaPageTranslationInput
import com.jerreader.shared.translation.MangaPageTranslationOutcome
import com.jerreader.shared.translation.MangaPageTranslationPlan
import com.jerreader.shared.translation.MangaPageTranslationPolicy
import com.jerreader.shared.translation.MangaPageTranslationProtocol
import com.jerreader.shared.translation.MangaPageTranslationRequest
import com.jerreader.shared.translation.MangaPageTranslationRunner
import com.jerreader.shared.translation.MockPageTranslationService
import com.jerreader.shared.translation.ProviderFailureDetails
import com.jerreader.shared.translation.ProviderFailureKind
import com.jerreader.shared.translation.ProviderFailureRules
import com.jerreader.shared.translation.TranslationFailure
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.5.0 整页翻译: the numbered-line protocol against the cases iOS runs in
 * scripts/test_page_translation_protocol.swift (host-test suite
 * `page-translation-protocol`), read from shared/parity/page_translation_protocol.json,
 * then the same runner, per-block, policy and mock cases the harness runs,
 * and how a provider's refusal reads (`providerFailures`).
 */
class PageTranslationProtocolParityTest {
    private val failures = mutableListOf<String>()

    private fun expect(condition: Boolean, message: () -> String) {
        if (!condition) failures += message()
    }

    private fun assertNoFailures() {
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    // Parity

    @Test
    fun theProtocolMatchesTheSharedCases() {
        val fixture = fixture("page_translation_protocol.json")
        assertEquals(MangaPageTranslationProtocol.VERSION, fixture.getString("version"))
        val render = fixture.getJSONArray("render").objects()
        val batches = fixture.getJSONArray("batches").objects()
        val parse = fixture.getJSONArray("parse").objects()
        val refusals = fixture.getJSONArray("providerFailures").objects()
        assertTrue(render.size + batches.size + parse.size >= 20, "page_translation_protocol.json should carry at least 20 cases")
        assertTrue(refusals.size >= 20, "page_translation_protocol.json should carry at least 20 provider failure cases")
        render.forEach(::checkRender)
        batches.forEach(::checkBatches)
        parse.forEach(::checkParse)
        refusals.forEach(::checkProviderFailure)
        assertNoFailures()
    }

    /** A refusal as the app throws it: the provider's words, with its details as the cause. */
    private fun refusal(statusCode: Int?, errorCode: String?, text: String = "翻译服务返回错误：x"): TranslationFailure.ProviderRejected =
        TranslationFailure.ProviderRejected(text).apply { initCause(ProviderFailureDetails.of(statusCode, errorCode)) }

    private fun checkProviderFailure(item: JSONObject) {
        val name = item.getString("name")
        val status = if (item.isNull("status")) null else item.getInt("status")
        val code = if (item.isNull("code")) null else item.getString("code")
        val kind = ProviderFailureRules.kind(status, code)
        expect(kind.id == item.getString("kind")) { "$name: kind ${kind.id}" }
        val error = refusal(status, code)
        val category = MangaPageTranslationPolicy.failureCategory(error)
        expect(category == item.getString("category")) { "$name: category $category" }
        val stops = MangaPageTranslationPolicy.stopsContinuousTranslation(error)
        expect(stops == item.getBoolean("stops")) { "$name: stops $stops" }
    }

    private fun renderedRequest(item: JSONObject): MangaPageTranslationRequest {
        val page = input(item.getJSONObject("input"))
        val sendable = MangaPageTranslationProtocol.sendableBlocks(page.blocks)
        val numbers = item.optJSONArray("requestNumbers")?.ints() ?: sendable.map { it.number }
        val asked = sendable.filter { it.number in numbers }
        val context = MangaPageTranslationProtocol.context(
            asked.first().number,
            sendable,
            page.previousPageTail,
            numberedTexts(item.optJSONObject("translations"))
        )
        return MangaPageTranslationProtocol.request(page, asked, context)
    }

    private fun checkRender(item: JSONObject) {
        val name = item.getString("name")
        val expected = item.getJSONObject("expected")
        val request = renderedRequest(item)
        expect(request.numbers == expected.getJSONArray("numbers").ints()) { "$name: numbers ${request.numbers}" }
        expect(request.systemInstruction == expected.getString("system")) {
            "$name: system instruction differs:\n${request.systemInstruction}"
        }
        expect(request.userContent == expected.getString("user")) { "$name: user content differs:\n${request.userContent}" }
        expect(request.systemInstruction.endsWith(AIReadingActionPolicy.GUARD)) { "$name: guard is the last line" }
        expect(request.tags == (1..request.numbers.size).toList()) { "$name: tags start at 1" }
    }

    private fun checkBatches(item: JSONObject) {
        val name = item.getString("name")
        val expected = item.getJSONObject("expected")
        val sendable = MangaPageTranslationProtocol.sendableBlocks(blocks(item.getJSONArray("blocks")))
        expect(sendable.map { it.number } == expected.getJSONArray("sendable").ints()) {
            "$name: sendable ${sendable.map { it.number }}"
        }
        expected.optJSONArray("sendableTexts")?.let { texts ->
            expect(sendable.map { it.text } == texts.strings()) { "$name: sendable texts ${sendable.map { it.text }}" }
        }
        val split = MangaPageTranslationProtocol.batches(
            sendable,
            item.optInt("maximumCharacters", MangaPageTranslationProtocol.MAXIMUM_BATCH_CHARACTERS),
            item.optInt("maximumBlocks", MangaPageTranslationProtocol.MAXIMUM_BATCH_BLOCKS)
        )
        val numbers = split.map { batch -> batch.map { it.number } }
        val wantedBatches = expected.getJSONArray("batches").let { array -> List(array.length()) { array.getJSONArray(it).ints() } }
        expect(numbers == wantedBatches) { "$name: batches $numbers" }
        val tail = contextLines(item.optJSONArray("previousPageTail"))
        val translations = numberedTexts(item.optJSONObject("translations"))
        val contexts = split.map { batch ->
            MangaPageTranslationProtocol.context(batch.first().number, sendable, tail, translations)
        }
        val wanted = expected.getJSONArray("contexts").let { array -> List(array.length()) { contextLines(array.getJSONArray(it)) } }
        expect(contexts == wanted) { "$name: contexts $contexts" }
    }

    private fun checkParse(item: JSONObject) {
        val name = item.getString("name")
        val expected = item.getJSONObject("expected")
        val numbers = item.getJSONArray("numbers").ints()
        val cut = item.optBoolean("cutShort", false)
        val result = if (item.has("text")) {
            val text = item.getString("text")
            val whole = MangaPageTranslationProtocol.parse(text, numbers, cut)
            // Fed a character at a time, the answer reads the same.
            val parser = MangaPageStreamParser(numbers)
            val handedOn = mutableListOf<MangaPageBlockTranslation>()
            codePoints(text).forEach { handedOn += parser.feed(it) }
            handedOn += parser.finish(cut)
            expect(parser.result(cut) == whole) { "$name: fed piecemeal reads differently" }
            val byNumber = LinkedHashMap<Int, String>()
            handedOn.forEach { if (it.number !in byNumber) byNumber[it.number] = it.text }
            expect(byNumber == whole.translations && handedOn.size == whole.translations.size) {
                "$name: piecemeal hand-on $handedOn vs ${whole.translations}"
            }
            whole
        } else {
            val parser = MangaPageStreamParser(numbers)
            val wanted = expected.getJSONArray("emitted").let { array -> List(array.length()) { emitted(array.getJSONArray(it)) } }
            val fragments = item.optJSONArray("fragments")
            if (fragments != null) {
                fragments.strings().forEachIndexed { index, fragment ->
                    val got = parser.feed(fragment)
                    expect(got == wanted[index]) { "$name: fragment $index handed on $got" }
                }
            } else {
                item.getJSONArray("fullTexts").strings().forEachIndexed { index, text ->
                    val got = parser.update(text)
                    expect(got == wanted[index]) { "$name: update $index handed on $got" }
                }
            }
            val atEnd = parser.finish(cut)
            expect(atEnd == emitted(expected.optJSONArray("finishEmitted"))) { "$name: finish handed on $atEnd" }
            parser.result(cut)
        }
        expect(result.translations == numberedTexts(expected.optJSONObject("translations"))) {
            "$name: translations ${result.translations}"
        }
        expect(result.tagged == expected.getJSONArray("tagged").ints()) { "$name: tagged ${result.tagged}" }
        expect(result.missing == expected.getJSONArray("missing").ints()) { "$name: missing ${result.missing}" }
        expect(result.followsFormat == expected.getBoolean("followsFormat")) { "$name: followsFormat ${result.followsFormat}" }
        expect(result.remaining == expected.getJSONArray("remaining").ints()) { "$name: remaining ${result.remaining}" }
        expect(result.completedCount == expected.getInt("completedCount")) { "$name: completed ${result.completedCount}" }
    }

    // Runner

    /** Plays one scripted answer per request, streaming each in pieces of [piece] characters, and keeps the requests. */
    private class Script(
        answers: List<MangaPageBatchAnswer>,
        private val piece: Int = 3,
        private val streams: Boolean = true,
        /** Thrown once the answers run out. */
        private val failure: Exception = TranslationFailure.ServiceUnavailable
    ) {
        private val answers = ArrayDeque(answers)
        val requests = mutableListOf<MangaPageTranslationRequest>()

        fun send(request: MangaPageTranslationRequest, onText: (String) -> Unit): MangaPageBatchAnswer {
            requests += request
            val answer = answers.removeFirstOrNull() ?: throw failure
            if (streams) {
                var end = 0
                while (end < answer.text.length) {
                    end = minOf(answer.text.length, end + piece)
                    onText(answer.text.substring(0, end))
                }
            }
            return answer
        }
    }

    private fun page(
        texts: List<String>,
        captions: Set<Int> = emptySet(),
        tail: List<MangaPageContextLine> = emptyList()
    ) = MangaPageTranslationInput(
        blocks = texts.mapIndexed { index, text ->
            MangaPageTextBlock(number = index + 1, text = text, isVertical = true, isCaption = (index + 1) in captions)
        },
        sourceLanguage = LanguageCode.JAPANESE,
        targetLanguage = LanguageCode.CHINESE_SIMPLIFIED,
        bookTitle = "测试",
        previousPageTail = tail
    )

    private fun translate(
        input: MangaPageTranslationInput,
        script: Script,
        partials: MutableList<MangaPageBlockTranslation> = mutableListOf()
    ): Result<MangaPageTranslationOutcome> = runBlocking {
        runCatching {
            MangaPageTranslationRunner.run(input, { partials.addAll(it) }) { request, onText -> script.send(request, onText) }
        }
    }

    @Test
    fun theRunnerSendsBatchesRetriesAndFollowsUp() {
        // One request; blocks are handed on while the answer streams.
        run {
            val script = Script(listOf(MangaPageBatchAnswer("[1] 喂，等等！\n[2] 干什么啊\n[3] 那天夜里……")))
            val partials = mutableListOf<MangaPageBlockTranslation>()
            val outcome = translate(page(listOf("おい、\n待てよ！", "なんだよ", "その夜……"), captions = setOf(3)), script, partials).getOrNull()
            expect(outcome?.translations == mapOf(1 to "喂，等等！", 2 to "干什么啊", 3 to "那天夜里……")) { "runner one request: $outcome" }
            expect(outcome != null && outcome.missing.isEmpty() && outcome.requestCount == 1) { "runner one request count/missing" }
            expect(partials.map { it.number } == listOf(1, 2, 3)) { "runner streamed hand-on order $partials" }
            val request = script.requests.firstOrNull()
            expect(request?.userContent?.contains("[1] おい、待てよ！") == true) { "runner request joins columns" }
            expect(request?.userContent?.contains("其中 [3] 是旁白或说明框") == true) { "runner request marks the caption" }
        }
        // A tag left out keeps its block in the original; nothing is handed on for it.
        run {
            val script = Script(listOf(MangaPageBatchAnswer("[1] 甲\n[2] 乙\n[4] 丁")))
            val partials = mutableListOf<MangaPageBlockTranslation>()
            val outcome = translate(page(listOf("あ", "い", "う", "え")), script, partials).getOrNull()
            expect(outcome != null && outcome.translations == mapOf(1 to "甲", 2 to "乙", 4 to "丁") && outcome.missing == listOf(3)) {
                "runner missing tag: $outcome"
            }
            expect(partials.none { it.number == 3 }) { "runner hands nothing on for a missing tag" }
        }
        // An answer that ignores the numbering is asked once more.
        run {
            val script = Script(listOf(MangaPageBatchAnswer("以下是译文：甲乙丙"), MangaPageBatchAnswer("[1] 甲\n[2] 乙\n[3] 丙")))
            val outcome = translate(page(listOf("あ", "い", "う")), script).getOrNull()
            expect(outcome != null && outcome.translations.size == 3 && outcome.requestCount == 2) { "runner format retry: $outcome" }
            expect(script.requests.size == 2 && script.requests[0] == script.requests[1]) { "runner retries the same request" }
        }
        // Twice: 格式不符, which may be retried by the reader.
        run {
            val script = Script(listOf(MangaPageBatchAnswer("甲乙丙"), MangaPageBatchAnswer("[1] 甲\n丙")))
            val result = translate(page(listOf("あ", "い", "う")), script)
            expect(result.exceptionOrNull() == MangaPageTranslationFailure(MangaPageTranslationFailure.Kind.FORMAT_MISMATCH)) {
                "runner format mismatch: $result"
            }
            expect(script.requests.size == 2) { "runner format mismatch after two requests" }
        }
        // A cut answer: only the blocks after the last finished tag are asked
        // again, tagged from [1], with what came back as context.
        run {
            val script = Script(
                listOf(
                    MangaPageBatchAnswer("[1] 甲\n[2] 乙\n[3] 丙", cutShort = true),
                    MangaPageBatchAnswer("[1] 丙丙\n[2] 丁")
                )
            )
            val partials = mutableListOf<MangaPageBlockTranslation>()
            val outcome = translate(page(listOf("あ", "い", "う", "え")), script, partials).getOrNull()
            expect(outcome != null && outcome.translations == mapOf(1 to "甲", 2 to "乙", 3 to "丙丙", 4 to "丁") && outcome.requestCount == 2) {
                "runner cut follow-up: $outcome"
            }
            val follow = script.requests.lastOrNull()
            expect(follow?.numbers == listOf(3, 4)) { "runner follow-up numbers ${follow?.numbers}" }
            expect(follow?.userContent?.contains("あ → 甲\nい → 乙\n</context>") == true) {
                "runner follow-up context: ${follow?.userContent}"
            }
            expect(follow?.userContent?.endsWith("[1] う\n[2] え") == true) { "runner follow-up tags from 1" }
            expect(partials.map { it.number } == listOf(1, 2, 3, 4)) { "runner follow-up hand-on $partials" }
        }
        // Cut before the first block finished: asking again would be cut again.
        run {
            val script = Script(listOf(MangaPageBatchAnswer("[1] 甲甲甲", cutShort = true)))
            val result = translate(page(listOf("あ", "い")), script)
            expect(result.exceptionOrNull() == MangaPageTranslationFailure(MangaPageTranslationFailure.Kind.CUT_SHORT)) {
                "runner cut without progress: $result"
            }
            expect(script.requests.size == 1) { "runner does not repeat a cut without progress" }
        }
        // Cut again and again: three follow-ups at most, then the rest keep the original.
        run {
            val script = Script(
                listOf(
                    MangaPageBatchAnswer("[1] 一\n[2] 二", cutShort = true),
                    MangaPageBatchAnswer("[1] 二\n[2] 三", cutShort = true),
                    MangaPageBatchAnswer("[1] 三\n[2] 四", cutShort = true),
                    MangaPageBatchAnswer("[1] 四\n[2] 五", cutShort = true)
                )
            )
            val outcome = translate(page(listOf("a", "b", "c", "d", "e", "f")), script).getOrNull()
            expect(
                outcome != null && outcome.translations == mapOf(1 to "一", 2 to "二", 3 to "三", 4 to "四") &&
                    outcome.missing == listOf(5, 6) && outcome.requestCount == 4
            ) { "runner follow-up limit: $outcome" }
        }
        // A long page goes in batches; the second gets the first's translations as context.
        run {
            val texts = (1..32).map { "第${it}句" }
            val first = (1..30).joinToString("\n") { "[$it] 句$it" }
            val script = Script(listOf(MangaPageBatchAnswer(first), MangaPageBatchAnswer("[1] 句31\n[2] 句32")), piece = 40)
            val outcome = translate(page(texts, tail = listOf(MangaPageContextLine("前", "前译"))), script).getOrNull()
            expect(outcome != null && outcome.translations.size == 32 && outcome.requestCount == 2) { "runner batches: $outcome" }
            expect(script.requests.firstOrNull()?.userContent?.contains("<context>\n前 → 前译\n</context>") == true) {
                "runner first batch has the previous page"
            }
            expect(script.requests.lastOrNull()?.numbers == listOf(31, 32)) { "runner second batch numbers" }
            expect(script.requests.lastOrNull()?.userContent?.contains("第28句 → 句28\n第29句 → 句29\n第30句 → 句30") == true) {
                "runner second batch context"
            }
        }
        // A service that does not stream: every block is handed on with the answer.
        run {
            val script = Script(listOf(MangaPageBatchAnswer("[1] 甲\n[2] 乙")), streams = false)
            val partials = mutableListOf<MangaPageBlockTranslation>()
            translate(page(listOf("あ", "い")), script, partials)
            expect(partials == listOf(MangaPageBlockTranslation(1, "甲"), MangaPageBlockTranslation(2, "乙"))) {
                "runner hands on a whole answer $partials"
            }
        }
        // Blank blocks are not sent and stay missing; a page with nothing to
        // send, or into its own language, is refused before any request.
        run {
            val script = Script(listOf(MangaPageBatchAnswer("[1] 乙")))
            val outcome = translate(page(listOf(" ", "い", "\n")), script).getOrNull()
            expect(outcome != null && outcome.translations == mapOf(2 to "乙") && outcome.missing == listOf(1, 3)) { "runner blank blocks: $outcome" }
            val empty = Script(emptyList())
            expect(translate(page(listOf("  ")), empty).exceptionOrNull() == TranslationFailure.EmptyInput) { "runner empty page" }
            val same = MangaPageTranslationInput(
                blocks = page(listOf("あ")).blocks,
                sourceLanguage = LanguageCode.JAPANESE,
                targetLanguage = LanguageCode.JAPANESE
            )
            expect(translate(same, empty).exceptionOrNull() == TranslationFailure.UnsupportedLanguage) { "runner same language" }
            expect(empty.requests.isEmpty()) { "runner sends nothing for a refused page" }
        }
        // A failure of the service itself reaches the caller as it is.
        run {
            val result = translate(page(listOf("あ")), Script(emptyList()))
            expect(result.exceptionOrNull() == TranslationFailure.ServiceUnavailable) { "runner passes the service's error on" }
        }
        // A failure after some blocks keeps them (2.5.0): the second batch
        // ignores the numbering twice, so the page ends with the first batch's
        // blocks, the rest missing and the failure kept.
        run {
            val texts = (1..32).map { "第${it}句" }
            val first = (1..30).joinToString("\n") { "[$it] 句$it" }
            val script = Script(
                listOf(MangaPageBatchAnswer(first), MangaPageBatchAnswer("甲乙"), MangaPageBatchAnswer("乙甲")),
                piece = 40
            )
            val result = translate(page(texts), script)
            val outcome = result.getOrNull()
            expect(outcome != null && outcome.translations.size == 30 && outcome.missing == listOf(31, 32) && outcome.requestCount == 3) {
                "runner keeps the first batch: $result"
            }
            expect(outcome?.failure == MangaPageTranslationFailure(MangaPageTranslationFailure.Kind.FORMAT_MISMATCH)) {
                "runner keeps the second batch's failure: ${outcome?.failure}"
            }
        }
        // A cut answer's follow-up refused for a used-up balance: the blocks of
        // the cut answer stay; nothing more is sent.
        run {
            val limit = refusal(429, "insufficient_quota")
            val script = Script(listOf(MangaPageBatchAnswer("[1] 甲\n[2] 乙\n[3] 丙", cutShort = true)), failure = limit)
            val outcome = translate(page(listOf("あ", "い", "う", "え")), script).getOrNull()
            expect(
                outcome != null && outcome.translations == mapOf(1 to "甲", 2 to "乙") && outcome.missing == listOf(3, 4) &&
                    outcome.requestCount == 2
            ) { "runner keeps a cut answer's blocks: $outcome" }
            expect(outcome?.failure === limit) { "runner keeps the refusal ${outcome?.failure}" }
            expect(script.requests.size == 2) { "runner sends nothing after the refusal" }
        }
        // The third of three batches fails: the first two are kept, in order.
        run {
            val texts = (1..61).map { "第${it}句" }
            val first = (1..30).joinToString("\n") { "[$it] 句$it" }
            val second = (1..30).joinToString("\n") { "[$it] 句${it + 30}" }
            val script = Script(
                listOf(MangaPageBatchAnswer(first), MangaPageBatchAnswer(second)),
                piece = 60,
                failure = TranslationFailure.InvalidConfiguration
            )
            val outcome = translate(page(texts), script).getOrNull()
            expect(outcome != null && outcome.translations.size == 60 && outcome.translations[60] == "句60" && outcome.missing == listOf(61)) {
                "runner keeps two batches: ${outcome?.missing}"
            }
            expect(outcome?.failure == TranslationFailure.InvalidConfiguration) { "runner third batch failure" }
        }
        // Everything went through: no failure.
        run {
            val outcome = translate(page(listOf("あ")), Script(listOf(MangaPageBatchAnswer("[1] 甲")))).getOrNull()
            expect(outcome != null && outcome.failure == null) { "runner success has no failure" }
            val result = outcome?.result("p", "v")
            expect(result?.failure == null && result?.translations == mapOf(1 to "甲")) { "result of a success" }
            val failed = MangaPageTranslationOutcome(mapOf(1 to "甲"), listOf(2), 2, TranslationFailure.ServiceUnavailable)
            expect(failed.result("p", "v").failure == TranslationFailure.ServiceUnavailable) { "result carries the failure" }
            expect(failed != MangaPageTranslationOutcome(mapOf(1 to "甲"), listOf(2), 2)) { "a failure makes another outcome" }
        }
        // The confirmation's numbers.
        run {
            val input = page(List(32) { "あい" } + "  ")
            val whole = MangaPageTranslationProtocol.plan(input, MangaPageTranslationPlan.Mode.WHOLE_PAGE)
            expect(whole == MangaPageTranslationPlan(MangaPageTranslationPlan.Mode.WHOLE_PAGE, 2, 32, 64)) { "plan whole page $whole" }
            val perBlock = MangaPageTranslationProtocol.plan(input, MangaPageTranslationPlan.Mode.PER_BLOCK)
            expect(perBlock.requestCount == 32) { "plan per block $perBlock" }
        }
        assertNoFailures()
    }

    // Per block

    @Test
    fun perBlockTranslationKeepsGoingPastPassingFailures() = runBlocking<Unit> {
        val input = page(listOf("おい、\n待てよ！", "なんだよ", "  ", "その夜"))
        val contexts = mutableListOf<String>()
        val partials = mutableListOf<MangaPageBlockTranslation>()
        val outcome = MangaPagePerBlockTranslator.run(input, { partials.addAll(it) }) { block, context ->
            contexts += context
            if (block.number == 2) throw TranslationFailure.ServiceUnavailable
            " 译${block.number}\n"
        }
        assertEquals(mapOf(1 to "译1", 4 to "译4"), outcome.translations)
        assertEquals(listOf(2, 3), outcome.missing)
        assertEquals(3, outcome.requestCount)
        assertEquals(List(3) { "おい、待てよ！\nなんだよ\nその夜" }, contexts)
        assertEquals(listOf(1, 4), partials.map { it.number })
        assertEquals(TranslationFailure.ServiceUnavailable, outcome.failure, "per block keeps the passing failure")

        // A failure that stops continuous translation ends the page at once.
        var calls = 0
        val stopped = runCatching {
            MangaPagePerBlockTranslator.run(input, null) { _, _ ->
                calls += 1
                throw TranslationFailure.InvalidConfiguration
            }
        }
        assertEquals(TranslationFailure.InvalidConfiguration, stopped.exceptionOrNull())
        assertEquals(1, calls)

        // A stop after a block was translated (2.5.0): that block is kept,
        // nothing more is sent, and the stop is the failure.
        var sent = 0
        val limit = refusal(402, null)
        val kept = MangaPagePerBlockTranslator.run(input, null) { block, _ ->
            sent += 1
            if (block.number == 1) "译1" else throw limit
        }
        assertEquals(mapOf(1 to "译1"), kept.translations)
        assertEquals(listOf(2, 3, 4), kept.missing)
        assertEquals(2, kept.requestCount)
        assertTrue(kept.failure === limit, "per block stop failure ${kept.failure}")
        assertEquals(2, sent)

        // Everything translated: no failure.
        val whole = MangaPagePerBlockTranslator.run(input, null) { block, _ -> "译${block.number}" }
        assertEquals(null, whole.failure)
        assertEquals(listOf(3), whole.missing)

        // Every block failing passes the last failure on.
        val allFailed = runCatching {
            MangaPagePerBlockTranslator.run(input, null) { _, _ -> throw TranslationFailure.TextTooLong }
        }
        assertEquals(TranslationFailure.TextTooLong, allFailed.exceptionOrNull())
    }

    @Test
    fun onlySettingsThatDoNotWorkStopContinuousTranslation() {
        val stops = listOf(
            TranslationFailure.ConfigurationMissing,
            TranslationFailure.InvalidConfiguration,
            TranslationFailure.AIModelNotReady,
            TranslationFailure.UnsupportedLanguage,
            TranslationFailure.LocalModelsMissing("日语"),
            refusal(401, null),
            refusal(429, null),
            refusal(400, null)
        )
        stops.forEach { assertTrue(MangaPageTranslationPolicy.stopsContinuousTranslation(it), "$it should stop") }
        val passes = listOf(
            TranslationFailure.ServiceUnavailable,
            TranslationFailure.TextTooLong,
            TranslationFailure.EmptyInput,
            TranslationFailure.ProviderRejected("翻译服务返回 HTTP 503。"),
            refusal(503, null, "翻译服务返回 HTTP 503。"),
            MangaPageTranslationFailure(MangaPageTranslationFailure.Kind.FORMAT_MISMATCH),
            MangaPageTranslationFailure(MangaPageTranslationFailure.Kind.CUT_SHORT),
            CancellationException("cancelled")
        )
        passes.forEach { assertFalse(MangaPageTranslationPolicy.stopsContinuousTranslation(it), "$it should not stop") }
    }

    @Test
    fun everyFailureHasAFixedCategory() {
        class ComicPageTranslationTimeout : Exception("请求超时")
        class AIStreamTimeoutException : Exception("The answer went quiet.")
        class SomethingElse : Exception("x")
        val categories = listOf<Pair<Throwable, String>>(
            refusal(401, null) to "auth",
            refusal(403, "PERMISSION_DENIED") to "auth",
            refusal(429, "rate_limit_exceeded") to "quota",
            refusal(402, null) to "quota",
            refusal(null, "insufficient_quota") to "quota",
            refusal(404, null) to "config",
            refusal(500, null) to "unavailable",
            TranslationFailure.ProviderRejected("ChatGPT 套餐的额度已用完") to "other",
            TranslationFailure.ConfigurationMissing to "config",
            TranslationFailure.InvalidConfiguration to "config",
            TranslationFailure.AIModelNotReady to "config",
            TranslationFailure.UnsupportedLanguage to "language",
            TranslationFailure.LocalModelsMissing("日语") to "language",
            TranslationFailure.ServiceUnavailable to "unavailable",
            TranslationFailure.EmptyInput to "other",
            TranslationFailure.TextTooLong to "other",
            MangaPageTranslationFailure(MangaPageTranslationFailure.Kind.FORMAT_MISMATCH) to "format",
            MangaPageTranslationFailure(MangaPageTranslationFailure.Kind.CUT_SHORT) to "format",
            ComicPageTranslationTimeout() to "timeout",
            AIStreamTimeoutException() to "timeout",
            java.net.SocketTimeoutException("read timed out") to "timeout",
            java.io.IOException("reset") to "network",
            java.net.UnknownHostException("api.example.test") to "network",
            java.net.ConnectException("refused") to "network",
            CancellationException("cancelled") to "other",
            SomethingElse() to "other"
        )
        for ((error, category) in categories) {
            expect(MangaPageTranslationPolicy.failureCategory(error) == category) {
                "category of $error: ${MangaPageTranslationPolicy.failureCategory(error)}, wanted $category"
            }
        }
        // The same failure twice is the same category, whatever its text says.
        expect(
            MangaPageTranslationPolicy.failureCategory(refusal(429, null, "翻译服务返回错误：retry after 12s")) ==
                MangaPageTranslationPolicy.failureCategory(refusal(429, null, "翻译服务返回错误：retry after 40s"))
        ) { "category ignores the text" }
        // A copy of a refusal (as coroutines' stack-trace recovery makes one) keeps its details.
        val copy = TranslationFailure.ProviderRejected("翻译服务返回错误：x").apply { initCause(refusal(401, null)) }
        expect(MangaPageTranslationPolicy.providerFailureKind(copy) == ProviderFailureKind.AUTHENTICATION) { "copy keeps the kind" }
        expect(MangaPageTranslationPolicy.stopsContinuousTranslation(copy)) { "copy stops" }
        expect(MangaPageTranslationPolicy.providerFailureKind(TranslationFailure.ProviderRejected("x")) == null) { "no details" }
        assertNoFailures()
    }

    // Mock

    @Test
    fun theMockAnswersThroughTheProtocol() = runBlocking<Unit> {
        val input = page(listOf("あ", "い", "う", "え"))
        val partials = mutableListOf<MangaPageBlockTranslation>()
        val mock = MockPageTranslationService(streams = true, pieceDelayMillis = 0)
        val result = mock.translatePage(input) { partials.addAll(it) }
        assertEquals((1..4).associateWith { MockPageTranslationService.pageTranslationText(it) }, result.translations)
        assertEquals(MockPageTranslationService.IDENTIFIER, result.providerIdentifier)
        assertEquals(1, result.requestCount)
        assertEquals(listOf(1, 2, 3, 4), partials.map { it.number })
        assertEquals(1, mock.pageTranslationPlan(input).requestCount)

        mock.missingNumbers = setOf(2)
        assertEquals(listOf(2), mock.translatePage(input, null).missing)

        mock.missingNumbers = emptySet()
        mock.failure = MockPageTranslationService.Failure.FORMAT_MISMATCH
        val mismatch = runCatching { mock.translatePage(input, null) }.exceptionOrNull()
        assertEquals(MangaPageTranslationFailure(MangaPageTranslationFailure.Kind.FORMAT_MISMATCH), mismatch)
        assertFalse(mock.stopsContinuousTranslation(mismatch!!))

        mock.failure = MockPageTranslationService.Failure.USAGE_LIMIT
        val limit = runCatching { mock.translatePage(input, null) }.exceptionOrNull()
        assertTrue(limit is TranslationFailure.ProviderRejected, "usage limit: $limit")
        assertTrue(mock.stopsContinuousTranslation(limit!!))

        mock.failure = MockPageTranslationService.Failure.UNAVAILABLE
        val unavailable = runCatching { mock.translatePage(input, null) }.exceptionOrNull()
        assertEquals(TranslationFailure.ServiceUnavailable, unavailable)
        assertFalse(mock.stopsContinuousTranslation(unavailable!!))
    }

    // Fixture reading

    private fun input(item: JSONObject) = MangaPageTranslationInput(
        blocks = blocks(item.getJSONArray("blocks")),
        sourceLanguage = requireNotNull(LanguageCode.fromTag(item.getString("source"))),
        targetLanguage = requireNotNull(LanguageCode.fromTag(item.getString("target"))),
        bookTitle = if (item.has("title") && !item.isNull("title")) item.getString("title") else null,
        previousPageTail = contextLines(item.optJSONArray("previousPageTail"))
    )

    private fun blocks(array: JSONArray): List<MangaPageTextBlock> = array.objects().map { block ->
        MangaPageTextBlock(
            number = block.getInt("number"),
            text = block.getString("text"),
            isVertical = block.optBoolean("vertical", false),
            isCaption = block.optBoolean("caption", false)
        )
    }

    private fun contextLines(array: JSONArray?): List<MangaPageContextLine> = array?.objects().orEmpty().map { line ->
        MangaPageContextLine(
            text = line.getString("text"),
            translation = if (line.has("translation") && !line.isNull("translation")) line.getString("translation") else null
        )
    }

    private fun numberedTexts(item: JSONObject?): Map<Int, String> {
        val result = LinkedHashMap<Int, String>()
        if (item == null) return result
        for (key in item.keys()) result[key.toInt()] = item.getString(key)
        return result
    }

    private fun emitted(array: JSONArray?): List<MangaPageBlockTranslation> =
        if (array == null) {
            emptyList()
        } else {
            List(array.length()) { index ->
                val pair = array.getJSONArray(index)
                MangaPageBlockTranslation(pair.getInt(0), pair.getString(1))
            }
        }

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private fun JSONArray.ints(): List<Int> = List(length()) { getInt(it) }

    private fun JSONArray.strings(): List<String> = List(length()) { getString(it) }

    /** [text] a code point at a time, as the iOS harness feeds it a scalar at a time. */
    private fun codePoints(text: String): List<String> {
        val pieces = mutableListOf<String>()
        var index = 0
        while (index < text.length) {
            val size = if (Character.isHighSurrogate(text[index]) && index + 1 < text.length) 2 else 1
            pieces += text.substring(index, index + size)
            index += size
        }
        return pieces
    }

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
        error("parity fixture $name not found above ${File("").absolutePath}")
    }
}

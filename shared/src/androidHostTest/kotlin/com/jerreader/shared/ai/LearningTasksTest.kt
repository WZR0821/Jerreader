package com.jerreader.shared.ai

import com.jerreader.shared.lexical.ExamTags
import com.jerreader.shared.parity.runSuspend
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 整理、分级、备题的结构检查和本机核对，以及主动度的门控 (2.10.0 R3 第二批). */
class LearningTasksTest {
    private val sentences = listOf("彼は走っている。", "静かな部屋で本を読んだ。")

    private fun organize(json: String): ValidationResult<OrganizeItem> =
        OrganizeValidator(sentences).validate(StrictJson.parse(json) as JsonValue.Obj)

    @Test fun organizeKeepsWhatIsInTheSentenceAndDropsTheRest() {
        val result = organize(
            """{"x":[{"s":0,"k":"w","f":"走って","c":"走る","r":"はしる","m":"跑"},
                    {"s":1,"k":"g","f":"で","c":"〜で","m":"场所"},
                    {"s":1,"k":"w","f":"図書館","c":"図書館","m":"图书馆"},
                    {"s":5,"k":"w","f":"本","c":"本","m":"书"}]}"""
        ) as ValidationResult.Valid
        assertEquals(listOf("走る", "〜で"), result.items.map { it.canonical })
        assertEquals("word", result.items[0].kind)
        assertEquals("grammar", result.items[1].kind)
        assertEquals(listOf(DropReason.SurfaceNotInSentence, DropReason.SentenceOutOfRange), result.dropped.map { it.reason })
    }

    @Test fun organizeNeedsTheDocumentedShapeAndSomethingKept() {
        assertEquals(ValidationResult.Invalid(RetryReason.BadStructure), organize("""{"items":[]}"""))
        assertEquals(ValidationResult.Invalid(RetryReason.BadStructure), organize("""{"x":[{"s":0,"k":"x","f":"走","c":"走る"}]}"""))
        assertEquals(ValidationResult.Invalid(RetryReason.BadStructure), organize("""{"x":[{"s":"0","k":"w","f":"走","c":"走る"}]}"""))
        assertEquals(ValidationResult.Invalid(RetryReason.NoValidItems), organize("""{"x":[{"s":0,"k":"w","f":"食べ","c":"食べる"}]}"""))
        assertTrue(organize("""{"x":[]}""") is ValidationResult.Valid) // nothing worth learning is a fine answer
        val twice = organize("""{"x":[{"s":0,"k":"w","f":"走って","c":"走る"},{"s":0,"k":"w","f":"走","c":"走る"}]}""") as ValidationResult.Valid
        assertEquals(1, twice.items.size)
    }

    @Test fun organizePromptIsShortAndNumbersTheSentences() {
        assertTrue(OrganizePrompt.SYSTEM.length < 200)
        assertEquals("0\t彼は走っている。\n1\t静かな部屋で本を読んだ。", OrganizePrompt.user(sentences))
    }

    @Test fun organizeSystemAsksForASentenceNumberNotTheSentence() {
        assertTrue(OrganizePrompt.SYSTEM.contains("\"s\":句序号(整数，不要写原句)"))
        assertFalse(OrganizePrompt.SYSTEM.contains("句号"))
    }

    @Test fun theFormatRetryNamesFieldSWhenOrganizeIsBadStructure() {
        val goodAnswer = """{"x":[{"s":0,"k":"w","f":"走って","c":"走る"}]}"""
        val badAnswer = """{"x":[{"s":"彼は走っている。","k":"w","f":"走って","c":"走る"}]}"""
        val answers = ArrayDeque(listOf(badAnswer, goodAnswer))
        fun body(text: String) = """{"choices":[{"message":{"content":"${text.replace("\\", "\\\\").replace("\"", "\\\"")}"}}]}"""
        val transport = StructuredTransport { StructuredTransportResult.Response(200, body(answers.removeFirst())) }
        val request = StructuredRequest(StructuredFormat.ChatCompletions, "m", OrganizePrompt.SYSTEM, OrganizePrompt.user(sentences))
        val r = runSuspend { StructuredCall.run(transport, request, OrganizeValidator(sentences)) }
        assertEquals(StructuredOutcome.Parsed, r.outcome)
        assertEquals(RetryReason.BadStructure, r.retryReason)
        assertEquals(
            OrganizePrompt.user(sentences) + "\n\n上一次的回答不符合要求：缺少必须的字段或字段类型不对（字段 s 必须是整数句序号，不是原句文字）。请只输出符合要求的 JSON，不要加说明。",
            r.retryUserMessage
        )
        // Other reasons and validators without a hint keep the generic text.
        assertEquals(
            "u\n\n上一次的回答不符合要求：不是有效的 JSON。请只输出符合要求的 JSON，不要加说明。",
            StructuredCall.retryUserMessage("u", RetryReason.NotJson, OrganizePrompt.BAD_STRUCTURE_HINT)
        )
        assertNull(GradingValidator(1).badStructureHint)
    }

    @Test fun gradingAcceptsOnlyLevelsInRange() {
        val ok = GradingValidator(2).validate(StrictJson.parse("""{"x":[{"i":0,"l":"n3"},{"i":1,"l":"N9"},{"i":7,"l":"N1"},{"i":0,"l":"N2"}]}""") as JsonValue.Obj)
            as ValidationResult.Valid
        assertEquals(listOf(GradingItem(0, "N3")), ok.items)
        assertEquals(2, ok.dropped.size)
        assertEquals(
            ValidationResult.Invalid(RetryReason.NoValidItems),
            GradingValidator(1).validate(StrictJson.parse("""{"x":[{"i":0,"l":"高"}]}""") as JsonValue.Obj)
        )
    }

    private fun material(type: String, fragment: String = "走って", sentence: String = "彼は走っている。", second: String? = null) =
        QuizMaterial(0, type, "word|ja|走る", "k1", sentence, if (second != null) "k2" else null, second, fragment, "はしる", "跑")

    private fun quiz(m: QuizMaterial, json: String): ValidationResult<QuizDraft> =
        QuizValidator(listOf(m), Random(1)).validate(StrictJson.parse(json) as JsonValue.Obj)

    @Test fun choiceQuestionsKeepTheLocalAnswerAndCheckTheDistractors() {
        val ok = quiz(material(QuizTypes.WORD_MEANING), """{"x":[{"i":0,"d":["走","飞","吃"]}]}""") as ValidationResult.Valid
        val payload = StrictJson.parse(ok.items.single().payloadJson) as JsonValue.Obj
        val options = payload.array("options")!!.map { (it as JsonValue.Str).value }
        val answer = (payload["answer"] as JsonValue.Num).toLongOrNull()!!.toInt()
        assertEquals(4, options.size)
        assertEquals("跑", options[answer])
        assertEquals(4, options.toSet().size)
        for (bad in listOf("""["a","b"]""", """["跑","b","c"]""", """["a","a","b"]""", """["a","","b"]""")) {
            assertEquals(ValidationResult.Invalid(RetryReason.NoValidItems), quiz(material(QuizTypes.WORD_MEANING), """{"x":[{"i":0,"d":$bad}]}"""))
        }
    }

    @Test fun clozeBlanksTheFragmentInTheKnownSentence() {
        val ok = quiz(material(QuizTypes.CLOZE), """{"x":[{"i":0,"d":["歩いて","泳いで","飛んで"]}]}""") as ValidationResult.Valid
        val payload = StrictJson.parse(ok.items.single().payloadJson) as JsonValue.Obj
        assertEquals("彼は＿＿いる。", payload.string("sentence"))
        assertEquals("走って", payload.string("blank"))
    }

    @Test fun sentenceOrderMustJoinBackToTheSentence() {
        val m = material(QuizTypes.SENTENCE_ORDER)
        assertTrue(quiz(m, """{"x":[{"i":0,"p":["彼は","走って","いる。"]}]}""") is ValidationResult.Valid)
        assertTrue(quiz(m, """{"x":[{"i":0,"p":["彼は","走って","いた。"]}]}""") is ValidationResult.Invalid)
        assertTrue(quiz(m, """{"x":[{"i":0,"p":["彼は走っている。"]}]}""") is ValidationResult.Invalid)
        val draft = (quiz(m, """{"x":[{"i":0,"p":["彼は","走って","いる。"]}]}""") as ValidationResult.Valid).items.single()
        val payload = StrictJson.parse(draft.payloadJson) as JsonValue.Obj
        val parts = payload.array("parts")!!.map { (it as JsonValue.Str).value }
        val order = payload.array("order")!!.map { (it as JsonValue.Num).toLongOrNull()!!.toInt() }
        assertEquals("彼は走っている。", order.joinToString("") { parts[it] })
        assertNotEquals(listOf("彼は", "走って", "いる。"), parts) // shuffled
    }

    @Test fun contextSenseNeedsTwoDifferentMeanings() {
        val m = material(QuizTypes.CONTEXT_SENSE, second = "車が走った。")
        val ok = quiz(m, """{"x":[{"i":0,"m":["跑","行驶"]}]}""") as ValidationResult.Valid
        val payload = StrictJson.parse(ok.items.single().payloadJson) as JsonValue.Obj
        assertEquals(2, payload.array("options")!!.size)
        assertTrue(quiz(m, """{"x":[{"i":0,"m":["跑","跑"]}]}""") is ValidationResult.Invalid)
        assertTrue(quiz(material(QuizTypes.CONTEXT_SENSE), """{"x":[{"i":0,"m":["a","b"]}]}""") is ValidationResult.Invalid)
    }

    @Test fun theQuestionHashFollowsTheSchemaAndIsStable() {
        val draft = (quiz(material(QuizTypes.CLOZE), """{"x":[{"i":0,"d":["a","b","c"]}]}""") as ValidationResult.Valid).items.single()
        assertEquals(64, draft.questionHash.length)
        assertEquals(draft.questionHash, draft.copy().questionHash)
        assertTrue(draft.stem.startsWith("选出填入空格的词"))
    }

    @Test fun theLocalSideChoosesTheTypeAndTheModelOnlyFillsIn() {
        val seeds = listOf(
            QuizSeed("word|ja|走る", "word", "ja", "走って", "はしる", "跑", listOf("a" to "彼は走っている。", "b" to "車が走った。")),
            QuizSeed("grammar|ja|〜ている", "grammar", "ja", "ている", null, "正在", listOf("a" to "彼は走っている。")),
            QuizSeed("word|en|run", "word", "en", "run", null, "", listOf("c" to "I run."))
        )
        val materials = QuizPlanner.plan(seeds, 10)
        assertEquals(listOf(QuizTypes.WORD_MEANING, QuizTypes.GRAMMAR_CHOICE, QuizTypes.CLOZE), materials.map { it.type })
        assertEquals(listOf(0, 1, 2), materials.map { it.index })
        assertEquals(2, QuizPlanner.plan(seeds, 2).size)
        val line = QuizPrompt.user(materials).lines().first()
        assertEquals("0\tw\t走って\t彼は走っている。\t正确:跑", line)
        assertTrue(QuizPrompt.SYSTEM.length < 260)
    }

    @Test fun proactivityDecidesWhatRunsByItself() {
        val normal = LearningProactivity.Normal
        assertTrue(LearningProactivityRules.shouldAutoOrganize(normal, true, "2026-12-09", "2026-12-10", 3))
        assertFalse(LearningProactivityRules.shouldAutoOrganize(normal, true, "2026-12-10", "2026-12-10", 3))
        assertFalse(LearningProactivityRules.shouldAutoOrganize(normal, true, null, "2026-12-10", 0))
        assertFalse(LearningProactivityRules.shouldAutoOrganize(normal, false, null, "2026-12-10", 3))
        assertFalse(LearningProactivityRules.shouldAutoOrganize(LearningProactivity.Quiet, true, null, "2026-12-10", 3))
        assertFalse(LearningProactivityRules.shouldAutoPrepareQuiz(LearningProactivity.Quiet, true))
        assertEquals("suggested", LearningProactivityRules.newItemStatus(normal))
        assertEquals("suggested", LearningProactivityRules.newItemStatus(LearningProactivity.Quiet))
        assertEquals("accepted", LearningProactivityRules.newItemStatus(LearningProactivity.Active))
    }

    @Test fun englishLevelIsTheEasiestListedExam() {
        assertEquals("CET4", ExamTags.level(ExamTags.split("高考 四级 六级 考研 托福 雅思 GRE")))
        assertEquals("考研", ExamTags.level(ExamTags.split("考研 托福")))
        assertEquals("IELTS", ExamTags.level(ExamTags.split("托福 雅思 GRE")))
        assertEquals("GRE", ExamTags.level(ExamTags.split("GRE")))
        assertNull(ExamTags.level(ExamTags.split("中考 高考")))
        assertNull(ExamTags.level(ExamTags.split(null)))
        assertEquals(listOf("CET4", "CET6"), ExamTags.labels(ExamTags.split("六级 四级")))
    }
}

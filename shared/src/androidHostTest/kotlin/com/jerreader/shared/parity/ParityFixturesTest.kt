package com.jerreader.shared.parity

import com.jerreader.shared.ai.JsonValue
import com.jerreader.shared.ai.QuizMaterial
import com.jerreader.shared.ai.QuizTypes
import com.jerreader.shared.ai.QuizValidator
import com.jerreader.shared.ai.StrictJson
import com.jerreader.shared.ai.ValidationResult
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.AdaptiveReadingAssistPolicy
import com.jerreader.shared.learning.ChapterClosurePolicy
import com.jerreader.shared.learning.ContinuationRecapPolicy
import com.jerreader.shared.learning.ReadingAssistLevel
import com.jerreader.shared.learning.ReadingCompanionMode
import com.jerreader.shared.learning.ReadingConfusionItem
import com.jerreader.shared.learning.ReadingConfusionKind
import com.jerreader.shared.learning.ReadingConfusionMapPolicy
import com.jerreader.shared.learning.ReadingErrorSignal
import com.jerreader.shared.learning.ReadingReviewSummary
import com.jerreader.shared.learning.ReviewAnswer
import com.jerreader.shared.learning.ReviewGrade
import com.jerreader.shared.learning.SentencePractice
import com.jerreader.shared.learning.WordReviewState
import com.jerreader.shared.library.LibraryBackupArchiveInfo
import com.jerreader.shared.library.LibraryBackupPolicy
import com.jerreader.shared.library.LibraryBackupPruner
import com.jerreader.shared.learning.CalendarDay
import com.jerreader.shared.learning.ChapterTimeEstimatePolicy
import com.jerreader.shared.learning.LookupHintPolicy
import com.jerreader.shared.learning.ReaderCompanionDotPolicy
import com.jerreader.shared.learning.EncounterStamp
import com.jerreader.shared.learning.IntroducedToday
import com.jerreader.shared.learning.ReviewCandidate
import com.jerreader.shared.learning.ReviewItemKind
import com.jerreader.shared.learning.ReviewLimits
import com.jerreader.shared.learning.ReviewSessionRules
import com.jerreader.shared.learning.VocabularyCandidatePolicy
import com.jerreader.shared.learning.VocabularyStatus
import com.jerreader.shared.learning.VocabularyStatusRules
import com.jerreader.shared.learning.WordEncounterRules
import com.jerreader.shared.pdf.PdfOcrLine
import com.jerreader.shared.pdf.PdfOcrTextSelector
import com.jerreader.shared.translation.AIFollowUpTurn
import com.jerreader.shared.translation.AIReadingAction
import com.jerreader.shared.translation.AIReadingActionPolicy
import com.jerreader.shared.translation.AIReadingLensMode
import com.jerreader.shared.translation.AIReadingLensPromptPolicy
import com.jerreader.shared.translation.ReadingLensOptions
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Runs the cases in `shared/parity/` against the shared Kotlin rules. The iOS
 * host suite `parity-fixtures` (scripts/test_parity_fixtures.swift) runs the
 * same files against the Swift rules, so a change on one side that the other
 * does not make fails one of the two.
 */
class ParityFixturesTest {
    @Test fun wordWithoutSentence() {
        val author = com.jerreader.shared.ai.QuizAuthor
        val word = com.jerreader.shared.ai.QuizSeed("word|ja|約束", "word", "ja", "約束", "やくそく", "约定", listOf("word" to "約束"))
        assertEquals(true, author.plan(listOf(word), 1, QuizTypes.CLOZE).isEmpty())
        val validator = com.jerreader.shared.ai.AuthoredQuizValidator(author.plan(listOf(word), 1, null), kotlin.random.Random(3))
        val raw = """{"x":[{"i":0,"t":"w","f":"約束","a":"约定","d":["法律","报酬","道歉"],"y":"双方说定的事。"}]}"""
        val draft = (validator.validate(StrictJson.parse(raw) as JsonValue.Obj) as ValidationResult.Valid).items.single()
        val item = JSONObject(draft.payloadJson)
        assertEquals(false, item.has("sentence"))
        assertEquals("「約束」是什么意思？", item.getString("prompt"))
    }

    @Test fun replayAuthoredQuestions() {
        val replay = fixture("quiz_replay.json")
        val tests = replay.getJSONArray("choices")
        repeat(tests.length()) { i ->
            val example = tests.getJSONArray(i)
            val raw = example.getJSONArray(0).strings()
            assertEquals(example.optJSONArray(1)?.strings(), com.jerreader.shared.ai.QuizTextGate.choices(raw[0], raw.drop(1)))
        }
        for (sample in replay.getJSONArray("cases").objects()) {
            val raw = sample.getString("raw")
            val input = sample.optJSONArray("rows")
            if (input == null) {
                val rows = JSONObject(raw).getJSONArray("x")
                assertEquals(20, rows.length())
                for (i in 1 until rows.length()) assertEquals(4, rows.getJSONObject(i).getJSONArray("d").length())
                continue
            }
            val type = when (sample.getString("only")) { "g" -> "grammar_choice"; "w" -> "word_meaning"; else -> "auto" }
            val rows = List(input.length()) { i ->
                val line = input.getJSONObject(i)
                com.jerreader.shared.ai.QuizMaterial(i, type, "sentence|$i", "key$i", line.getString("source"),
                    fragment = line.getString("focus"), meaning = line.getString("translation"))
            }
            assertEquals(sample.getString("system"), com.jerreader.shared.ai.QuizAuthor.system(rows))
            val validator = com.jerreader.shared.ai.AuthoredQuizValidator(rows, kotlin.random.Random(3))
            val body = JsonValue.obj("choices" to JsonValue.arr(JsonValue.obj("message" to JsonValue.obj("content" to JsonValue.str(raw)))))
            val result = com.jerreader.shared.ai.StructuredCall.check(com.jerreader.shared.ai.StructuredFormat.ChatCompletions, body.toJson(), validator) as ValidationResult.Valid
            val kept = result.items
            val ids = sample.getJSONArray("accepted")
            assertEquals(List(ids.length()) { ids.getInt(it) }, kept.map { it.material.index }, sample.getString("name"))
            assertEquals(false, kept.any { it.material.sentence == "オレも遅刻w" })
        }
    }

    @Test fun authoredQuestionsAndBlindAudit() {
        val sample = fixture("quiz_author.json")
        val list = sample.getJSONArray("rows")
        val rows = List(list.length()) { i ->
            com.jerreader.shared.ai.QuizMaterial(i, "auto", "sentence|$i", "key$i", sample.getString("sentence"),
                fragment = "", meaning = sample.getString("translation"))
        }
        val validator = com.jerreader.shared.ai.AuthoredQuizValidator(rows, kotlin.random.Random(3))
        val result = validator.validate(JsonValue.obj("x" to StrictJson.parse(list.toString())!!)) as ValidationResult.Valid
        val expected = sample.getJSONArray("accepted")
        assertEquals(List(expected.length()) { expected.getInt(it) }, result.items.map { it.material.index })
        result.items.takeLast(3).forEach { item ->
            val options = JSONObject(item.payloadJson).getJSONArray("options").strings()
            assertEquals(setOf("昨天", "今天", "明天", "后天"), options.toSet())
        }
        val restricted = rows.first().copy(fragment = "明日", type = com.jerreader.shared.ai.QuizTypes.WORD_MEANING)
        assertEquals(listOf(com.jerreader.shared.ai.QuizAuthorPrompt.SYSTEM, sample.getString("languageRule"),
            "这组只出 w。", sample.getString("focusRule")).joinToString("\n"), com.jerreader.shared.ai.QuizAuthor.system(listOf(restricted)))
        val first = result.items.first()
        val audit = com.jerreader.shared.ai.QuizAudit(result.items)
        val correct = JSONObject(first.payloadJson).getInt("answer") + 1
        assertEquals(false, audit.user.contains("今天的下一天") || audit.user.contains("answer"))
        val verdict = StrictJson.parse("""{"x":[{"i":1,"ok":[$correct]},{"i":2,"ok":[1,2]},{"i":3,"ok":[]},{"i":4,"ok":[7]}]}""") as JsonValue.Obj
        assertEquals(listOf(first), (audit.validate(verdict) as ValidationResult.Valid).items)
        val broken = """{"x":[${list.get(0)},{"i":6,"d":bad},${list.get(2)}]}"""
        val body = JsonValue.obj("choices" to JsonValue.arr(JsonValue.obj("message" to JsonValue.obj("content" to JsonValue.str(broken)))))
        val parsed = com.jerreader.shared.ai.StructuredCall.check(com.jerreader.shared.ai.StructuredFormat.ChatCompletions,
            body.toJson(), validator) as ValidationResult.Valid
        assertEquals(listOf(0, 2), parsed.items.map { it.material.index })
        val seeds = List(42) { i -> com.jerreader.shared.ai.QuizSeed("s$i", "sentence", "ja", "", null, "译文",
            listOf("s$i" to "明日の雨です$i")) }
        val planned = com.jerreader.shared.ai.QuizAuthor.plan(seeds, 30, QuizTypes.GRAMMAR_CHOICE)
        assertEquals(39, planned.size)
        assertEquals(true, com.jerreader.shared.ai.QuizAuthor.system(planned).endsWith("这组只出 g。"))
    }

    @Test fun learningLoop() {
        val loop = com.jerreader.shared.learning.LearningLoop
        val root = fixture("learning_loop.json")
        val weak = root.getJSONArray("weakSection")
        for (i in 0 until weak.length()) {
            val pair = weak.getJSONArray(i)
            assertEquals(pair.getInt(1) == 1, loop.showWeakest(pair.getInt(0)))
        }
        val batches = root.getJSONArray("batch")
        for (i in 0 until batches.length()) {
            val pair = batches.getJSONArray(i)
            assertEquals(pair.getInt(1), loop.batchSize(pair.getInt(0)))
        }
        root.getJSONArray("swipe").objects().forEach { c ->
            assertEquals(c.getInt("grade"), loop.swipe(c.getBoolean("open"), c.getInt("x").toFloat(),
                c.getInt("y").toFloat(), c.getInt("vx").toFloat()))
        }
        root.getJSONArray("add").objects().forEach { c ->
            assertEquals(c.getString("target"), loop.target(c.getBoolean("correct"), c.getBoolean("hint"),
                c.getBoolean("selected"), c.getString("kind")))
        }
        root.getJSONArray("undo").objects().forEach { c ->
            assertEquals(c.getBoolean("allowed"), loop.undoable(c.getLong("ms")))
        }
        root.getJSONArray("pick").objects().forEach { c ->
            assertEquals(c.getBoolean("in"), loop.matches(c.getString("book"), setOf("A"), c.getString("kind"),
                c.getString("want"), c.getString("filter"), c.getBoolean("due"), c.getBoolean("learning")))
        }
        root.getJSONArray("details").objects().forEach { c ->
            assertEquals(c.getString("page"), loop.detail(c.getString("kind")))
        }
        root.getJSONArray("retry").objects().forEach { c ->
            val sample = StrictJson.parse(c.toString()) as JsonValue.Obj
            val original = sample.obj("payload")!!
            val order = c.getJSONArray("shuffle")
            val result = loop.retry(original, List(order.length()) { order.getInt(it) })
            assertEquals(c.optBoolean("invalid"), result == null)
            if (result != null) {
                assertEquals(sample["answer"], result["answer"])
                assertEquals(sample["order"], result["order"])
                assertEquals(original["y"], result["y"])
                fun choice(row: JsonValue.Obj) = row.array("options")?.get((row["answer"] as JsonValue.Num).raw.toInt())
                assertEquals(choice(original), choice(result))
            }
        }
        root.getJSONArray("map").objects().forEach { c ->
            assertEquals(c.getString("action"), loop.mapAction(c.getBoolean("saved")))
        }
        root.getJSONArray("next").objects().forEach { c ->
            assertEquals(c.getString("action"), loop.next(c.getInt("wrong"), c.getInt("due"), c.getBoolean("book")))
        }
        assertEquals(root.getJSONArray("entry").strings(), listOf(loop.LOCAL, loop.AI))
        root.getJSONArray("relookup").objects().forEach { c ->
            assertEquals(c.getString("message"), loop.relookup(c.getBoolean("known"), c.getBoolean("rescheduled")))
        }
    }

    @Test fun quizQuality() {
        fixture("quiz_history.json").getJSONArray("cases").objects().forEach { c ->
            val payload = StrictJson.parse(c.getJSONObject("payload").toString()) as JsonValue.Obj
            val gate = com.jerreader.shared.ai.QuizTextGate
            assertEquals(c.getString("source"), gate.original(payload), c.getString("name"))
            assertEquals(c.getBoolean("keep"), gate.keepUnstarted(payload, c.optBoolean("hasFocus")), c.getString("name"))
        }
        val rows = fixture("quiz_quality.json")
        val gate = com.jerreader.shared.ai.QuizTextGate
        assertEquals(rows.getString("system"), com.jerreader.shared.ai.QuizAuthorPrompt.SYSTEM)
        assertEquals(rows.getString("audit"), com.jerreader.shared.ai.QuizAuthorPrompt.AUDIT)
        assertEquals(true, rows.getJSONArray("gate").length() >= 60)
        rows.getJSONArray("gate").objects().forEach { c ->
            assertEquals(c.getBoolean("allowed"), gate.admits(c.getString("source"), c.getString("translation"),
                c.getString("language"), c.getBoolean("hasFocus")), c.toString())
        }
        val groups = rows.getJSONArray("equivalent")
        repeat(groups.length()) {
            val group = groups.getJSONArray(it).strings()
            assertEquals(1, group.map(gate::key).distinct().size, group.toString())
        }
        rows.getJSONArray("focus").objects().forEach { c ->
            assertEquals(c.getBoolean("valid"), gate.contains(c.getString("source"), c.getString("part")), c.toString())
        }
        rows.getJSONArray("choices").objects().forEach { c ->
            assertEquals(c.getBoolean("valid"), gate.distinct(c.getJSONArray("options").strings()), c.toString())
        }
        rows.getJSONArray("broken").objects().forEach { c ->
            val ids = c.getJSONArray("ids")
            val result = gate.recover(c.getString("text"))?.array("x")?.map { ((it as JsonValue.Obj)["i"] as JsonValue.Num).raw.toInt() }
            assertEquals(List(ids.length()) { ids.getInt(it) }, result, c.toString())
        }
    }

    @Test fun verticalQuotations() {
        fixture("home_quotation.json").getJSONArray("cases").objects().forEach { row ->
            val result = com.jerreader.shared.ui.QuotationColumns.fit(row.getString("text"),
                row.getDouble("width"), row.getDouble("height"), row.getBoolean("pad"))
            assertEquals(row.getDouble("size"), result.size, row.getString("name"))
            assertEquals(row.getJSONArray("lines").strings(), result.lines, row.getString("name"))
        }
    }

    @Test fun learningSession() {
        val rules = com.jerreader.shared.learning.LearningSessionRules
        val root = fixture("learning_session.json")
        root.getJSONArray("automatic").objects().forEach { row ->
            for (quiz in listOf(false, true)) {
                assertEquals(row.getBoolean(if (quiz) "quiz" else "explain"), rules.allowsAutomatic(
                    row.getBoolean("consent"), row.getBoolean("history"), row.getBoolean("paused"),
                    row.getBoolean("quiet"), row.getBoolean("autoQuiz"), quiz))
            }
        }
        root.getJSONArray("reimport").objects().forEach { row ->
            assertEquals(row.getBoolean("reconnect"), rules.reconnect(row.getString("old"), row.getString("target"),
                row.getBoolean("live"), row.getBoolean("fingerprintMatch")))
        }
        root.getJSONArray("sentenceChoices").objects().forEach { row ->
            val m = QuizMaterial(0, QuizTypes.WORD_MEANING, "s", "k", "行く。", null, null, "行く。", null, row.getString("correct"))
            val options = row.getJSONArray("others")
            val json = StrictJson.parse("""{"x":[{"i":0,"d":$options}]}""") as JsonValue.Obj
            val result = QuizValidator(listOf(m)).validate(json)
            assertEquals(row.getBoolean("valid"), result is ValidationResult.Valid)
        }
        root.getJSONArray("wordFace").objects().forEach { c ->
            assertEquals(c.getBoolean("showReading"), rules.faceReading(c.getString("surface"), c.nullableString("lemma"),
                c.nullableString("reading")) != null)
            assertEquals(c.getBoolean("showTranslation"), rules.sentenceTranslation(c.nullableString("translation"),
                c.getJSONArray("meanings").strings()) != null)
        }
        root.getJSONArray("reset").objects().forEach { c ->
            var state = com.jerreader.shared.learning.WordReviewState(paused = c.getBoolean("paused"),
                mark = c.getString("mark").ifEmpty { null })
            repeat(c.getInt("answers")) { state = state.grade(com.jerreader.shared.learning.ReviewGrade.KNOWN, 1) }
            val fresh = state.resetSchedule().resetSchedule()
            assertEquals(true, fresh.answers.isEmpty() && fresh.lastScheduledAt == null)
            assertEquals(state.paused, fresh.paused)
            assertEquals(state.mark, fresh.mark)
            assertEquals(c.getInt("answers"), fresh.history.size)
        }
        root.getJSONArray("ratings").objects().forEach { c ->
            val days = c.getJSONArray("days")
            val ids = rules.firstRatings((0 until days.length()).map { days.getString(it) })
            val expected = c.getJSONArray("first")
            assertEquals((0 until expected.length()).map { expected.getInt(it) }, ids)
            assertEquals(c.getInt("repeat"), days.length() - ids.size)
        }
        root.getJSONArray("scope").objects().forEach { c ->
            fun book(key: String) = if (c.isNull(key)) null else c.getString(key)
            assertEquals(c.getBoolean("allow"), rules.admits(book("book"), book("origin"), c.getBoolean("batch")))
        }
        root.getJSONArray("restore").objects().forEach { c ->
            assertEquals(c.getInt("expected"), rules.restored(c.getInt("local"), c.getInt("incoming"),
                c.getInt("already"), c.getBoolean("independent")))
        }
        root.getJSONArray("today").objects().forEach { c ->
            assertEquals(c.getInt("total"), rules.total(c.getInt("reviewed"), c.getInt("due"), c.getInt("new"), c.getInt("relearning")))
        }
        root.getJSONArray("events").objects().forEach { c ->
            fun values(key: String) = c.getJSONArray(key).let { a -> (0 until a.length()).map { a.getString(it) } }
            val expected = c.getJSONArray("accepted")
            assertEquals((0 until expected.length()).map { expected.getInt(it) },
                com.jerreader.shared.learning.ReaderPracticeRules.acceptedIndices(values("valid").toSet(), values("seen")))
        }
    }

    @Test fun readerPractice() {
        val rules = com.jerreader.shared.learning.ReaderPracticeRules
        val root = fixture("reader_practice.json")
        root.getJSONArray("cloze").objects().forEach { c ->
            assertEquals(c.getString("answer"), rules.missingWord(c.getString("text")))
        }
        root.getJSONArray("score").objects().forEach { c ->
            val ids = c.getJSONArray("ids")
            val a = c.getJSONArray("answers")
            val indices = rules.acceptedIndices((0 until ids.length()).map { ids.getString(it) }.toSet(),
                (0 until a.length()).map { a.getString(it) })
            assertEquals(c.getJSONArray("expected").getInt(0), indices.count { c.getJSONArray("correct").getBoolean(it) })
            assertEquals(c.getJSONArray("expected").getInt(1), ids.length())
        }
        root.getJSONArray("orders").objects().forEach { c ->
            val text = c.getString("text")
            assertEquals(c.getBoolean("eligible"), rules.canOrder(text))
            assertEquals(c.getBoolean("valid"), rules.order(text, c.getString("result")) != null)
        }
        root.getJSONArray("parts").objects().forEach { c ->
            val a = c.getJSONArray("pieces")
            assertEquals(c.getBoolean("valid"), rules.validOrder(c.getString("text"), (0 until a.length()).map { a.getString(it) }))
        }
        root.getJSONArray("turn").objects().forEach { c ->
            assertEquals(c.getBoolean("commit"), rules.commits(c.getDouble("progress"), c.getBoolean("cancelled")))
        }
        root.getJSONArray("seam").objects().forEach { c ->
            val widths = c.getJSONArray("widths")
            assertEquals(c.getInt("expected"), rules.joinedWidth(widths.getInt(0), widths.getInt(1), c.getInt("overlap")))
        }
    }

    @Test
    fun wordReviewMatchesFixtures() {
        val root = fixture("word_review.json")
        val now = root.getLong("nowMs")
        root.getJSONArray("cases").objects().forEach { case ->
            val name = case.getString("name")
            var state = WordReviewState(
                step = case.getInt("startStep"),
                paused = case.getBoolean("paused"),
                answers = List(case.getInt("prefilledAnswers")) { ReviewAnswer(at = 0, known = false) }
            )
            case.getJSONArray("steps").objects().forEachIndexed { index, step ->
                val grade = ReviewGrade.valueOf(step.getString("grade").uppercase())
                state = state.grade(grade, now)
                assertEquals(step.getInt("step"), state.step, "$name, answer ${index + 1}: step")
                assertEquals(step.getLong("delayMs"), state.dueAt - now, "$name, answer ${index + 1}: delay")
                assertEquals(grade == ReviewGrade.KNOWN, state.answers.last().known, "$name, answer ${index + 1}: recorded")
            }
            assertEquals(case.getBoolean("paused"), state.paused, "$name: paused")
            assertEquals(case.getInt("finalAnswerCount"), state.answers.size, "$name: history size")
        }
    }

    @Test
    fun sentencePracticeMatchesFixtures() {
        fixture("sentence_practice.json").getJSONArray("cases").objects().forEach { case ->
            val name = case.getString("name")
            val made = SentencePractice.make(case.getString("source"), case.getString("answer"))
            val expected = case.optJSONObject("expected")
            if (expected == null) {
                assertNull(made, name)
            } else {
                assertEquals(
                    SentencePractice(expected.getString("answer"), expected.getString("prompt")),
                    made,
                    name
                )
            }
        }
    }

    @Test
    fun backupPruningMatchesFixtures() {
        val root = fixture("backup_prune.json")
        val now = root.getLong("nowMs")
        root.getJSONArray("cases").objects().forEach { case ->
            val name = case.getString("name")
            val backups = case.getJSONArray("backups").objects().map {
                LibraryBackupArchiveInfo(
                    name = it.getString("name"),
                    createdAtEpochMillis = it.getLong("createdAtMs"),
                    sizeBytes = it.getLong("sizeBytes")
                )
            }
            val plan = LibraryBackupPruner.plan(
                backups,
                LibraryBackupPolicy(
                    retentionDays = case.getInt("retentionDays"),
                    maximumBackupCount = case.getInt("maximumBackupCount"),
                    maximumTotalBytes = case.getLong("maximumTotalBytes")
                ),
                now
            )
            assertEquals(case.getJSONArray("removed").strings(), plan.removed.map { it.name }, "$name: removed")
            assertEquals(case.getJSONArray("remaining").strings(), plan.remaining.map { it.name }, "$name: remaining")
            assertEquals(case.getBoolean("isOverLimit"), plan.isOverLimit, "$name: over limit")
        }
    }

    @Test
    fun readingCompanionMatchesFixtures() {
        val root = fixture("reading_companion.json")

        root.getJSONArray("reviewSummary").objects().forEach { case ->
            val name = case.getString("name")
            assertEquals(
                ReadingReviewSummary(
                    failedAnswerCount = case.getInt("failedAnswerCount"),
                    lapseCount = case.getInt("lapseCount"),
                    successStreak = case.getInt("successStreak"),
                    hasUnresolvedFailure = case.getBoolean("hasUnresolvedFailure")
                ),
                ReadingReviewSummary.of(case.getJSONArray("known").booleans()),
                name
            )
        }

        root.getJSONArray("confusionMap").objects().forEach { case ->
            val name = case.getString("name")
            val map = ReadingConfusionMapPolicy.build(
                signals = case.getJSONArray("signals").objects().map(::signal),
                limit = case.getInt("limit"),
                bookId = case.nullableString("bookId")
            )
            val expected = case.getJSONArray("items").objects()
            assertEquals(expected.map { it.getString("lookupKey") }, map.items.map { it.lookupKey }, "$name: order")
            expected.zip(map.items).forEach { (want, got) ->
                val label = "$name, ${got.lookupKey}"
                assertEquals(kind(want.getString("kind")), got.kind, "$label: kind")
                assertEquals(want.getInt("score"), got.score, "$label: score")
                assertEquals(want.getString("reason"), got.reason, "$label: reason")
            }
            assertEquals(case.nullableString("topKind")?.let(::kind), map.topKind, "$name: top kind")
            assertEquals(case.getString("summary"), map.summary, "$name: summary")
        }

        root.getJSONArray("assist").objects().forEach { case ->
            val name = case.getString("name")
            val assist = AdaptiveReadingAssistPolicy.resolve(
                allSignals = case.getJSONArray("signals").objects().map(::signal),
                mode = ReadingCompanionMode.fromStorageId(case.getString("mode")),
                bookId = case.nullableString("bookId")
            )
            assertEquals(level(case.getString("level")), assist.level, "$name: level")
            assertEquals(case.getJSONArray("focusTerms").strings(), assist.focusTerms, "$name: focus")
            assertEquals(case.getString("instruction"), assist.instruction, "$name: instruction")
            assertEquals(case.getString("reason"), assist.reason, "$name: reason")
        }

        root.getJSONArray("closure").objects().forEach { case ->
            val name = case.getString("name")
            val plan = ChapterClosurePolicy.build(
                mode = ReadingCompanionMode.fromStorageId(case.getString("mode")),
                chapterTitle = case.getString("chapterTitle"),
                confusionItems = case.getJSONArray("items").objects().map {
                    confusionItem(it.getString("lookupKey"), it.getString("displayTerm"), it.getString("sentenceContext"))
                }
            )
            assertEquals(case.getString("chapterTitle"), plan.chapterTitle, "$name: chapter")
            assertEquals(90, plan.estimatedSeconds, "$name: seconds")
            val expected = case.getJSONArray("prompts").objects()
            assertEquals(expected.size, plan.prompts.size, "$name: prompt count")
            expected.zip(plan.prompts).forEachIndexed { index, (want, got) ->
                assertEquals(want.getString("title"), got.title, "$name, prompt ${index + 1}: title")
                assertEquals(want.getString("prompt"), got.prompt, "$name, prompt ${index + 1}: text")
                assertEquals(want.nullableString("searchTerm"), got.searchTerm, "$name, prompt ${index + 1}: search")
            }
        }

        root.getJSONArray("recap").objects().forEach { case ->
            val name = case.getString("name")
            val recap = ContinuationRecapPolicy.build(
                mode = ReadingCompanionMode.fromStorageId(case.getString("mode")),
                bookTitle = case.getString("bookTitle"),
                chapterTitle = case.getString("chapterTitle"),
                confusionItems = case.getJSONArray("terms").strings().map { confusionItem("k|$it", it, "") }
            )
            assertEquals(case.getString("title"), recap.title, "$name: title")
            assertEquals(case.getJSONArray("bullets").strings(), recap.bullets, "$name: bullets")
        }

        root.getJSONArray("lensPrompt").objects().forEach { case ->
            val name = case.getString("name")
            val options = ReadingLensOptions(
                mode = AIReadingLensMode.entries.single { it.storageId == case.getString("mode") },
                companionMode = ReadingCompanionMode.fromStorageId(case.getString("companionMode")),
                assistLevel = level(case.getString("assistLevel")),
                adaptiveInstruction = case.nullableString("adaptiveInstruction"),
                focusTerms = case.getJSONArray("focusTerms").strings()
            )
            assertEquals(
                case.getString("expected"),
                AIReadingLensPromptPolicy.rendered(
                    options = options,
                    sourceLanguage = case.nullableString("sourceLanguage")?.let(::language),
                    responseLanguage = language(case.getString("responseLanguage")),
                    grammarPrompt = case.nullableString("grammarPrompt")
                ),
                name
            )
        }
    }

    @Test
    fun aiActionsMatchFixtures() {
        val root = fixture("ai_actions.json")
        assertEquals(root.getString("guard"), AIReadingActionPolicy.GUARD)
        assertEquals(root.getInt("maximumFollowUpTurns"), AIReadingActionPolicy.MAXIMUM_FOLLOW_UP_TURNS)

        root.getJSONArray("actions").objects().forEach { case ->
            val source = case.nullableString("sourceLanguage")?.let(::language)
            val expected = case.getJSONArray("expected").objects().map { it.getString("id") to it.getString("title") }
            assertEquals(expected, AIReadingActionPolicy.actions(source).map { it.id to it.title }, "actions $source")
        }
        root.getJSONArray("presets").objects().forEach { case ->
            val source = case.nullableString("sourceLanguage")?.let(::language)
            assertEquals(case.getJSONArray("expected").strings(), AIReadingActionPolicy.presets(source), "presets $source")
        }
        root.getJSONArray("instructions").objects().forEach { case ->
            val action = requireNotNull(AIReadingAction.fromId(case.getString("action")))
            assertEquals(
                case.getString("expected"),
                AIReadingActionPolicy.instruction(
                    action,
                    case.nullableString("sourceLanguage")?.let(::language),
                    language(case.getString("responseLanguage"))
                ),
                case.getString("name")
            )
        }
        root.getJSONArray("material").objects().forEach { case ->
            assertEquals(
                case.getString("expected"),
                AIReadingActionPolicy.material(
                    case.getString("source"),
                    case.nullableString("translation"),
                    case.nullableString("context")
                ),
                case.getString("name")
            )
        }
        root.getJSONArray("followUp").objects().forEach { case ->
            val name = case.getString("name")
            val turns = case.getJSONArray("turns").objects().map {
                AIFollowUpTurn(it.getString("question"), it.nullableString("answer"))
            }
            val messages = AIReadingActionPolicy.followUpMessages(
                source = case.getString("source"),
                translation = case.nullableString("translation"),
                context = case.nullableString("context"),
                sourceLanguage = case.nullableString("sourceLanguage")?.let(::language),
                responseLanguage = language(case.getString("responseLanguage")),
                turns = turns
            )
            assertEquals(
                case.getJSONArray("messages").objects().map { it.getString("role") to it.getString("text") },
                messages.map { it.role.id to it.text },
                "$name messages"
            )
            assertEquals(
                case.getString("flattened"),
                AIReadingActionPolicy.followUpFlattened(
                    source = case.getString("source"),
                    translation = case.nullableString("translation"),
                    context = case.nullableString("context"),
                    turns = turns
                ),
                "$name flattened"
            )
        }
        root.getJSONArray("badge").objects().forEach { case ->
            assertEquals(
                case.getString("expected"),
                AIReadingActionPolicy.badge(case.getString("model"), case.getBoolean("usedContext"))
            )
        }
    }

    @Test
    fun chapterEstimateMatchesFixtures() {
        val root = fixture("chapter_estimate.json")
        val rule = root.getJSONObject("rule")
        assertEquals(rule.getDouble("minimumReadingSeconds"), ChapterTimeEstimatePolicy.MINIMUM_READING_SECONDS)
        assertEquals(rule.getDouble("minimumProgression"), ChapterTimeEstimatePolicy.MINIMUM_PROGRESSION)
        assertEquals(rule.getInt("maximumMinutes"), ChapterTimeEstimatePolicy.MAXIMUM_MINUTES)
        assertEquals(rule.getDouble("underOneMinuteSeconds"), ChapterTimeEstimatePolicy.UNDER_ONE_MINUTE_SECONDS)
        root.getJSONArray("cases").objects().forEach { case ->
            val name = case.getString("name")
            val chapterEnd = if (case.isNull("chapterEnd")) null else case.getDouble("chapterEnd")
            val minutes = ChapterTimeEstimatePolicy.minutes(
                readingSeconds = case.getDouble("readingSeconds"),
                progression = case.getDouble("progression"),
                chapterEnd = chapterEnd
            )
            assertEquals(if (case.isNull("minutes")) null else case.getInt("minutes"), minutes, name)
            assertEquals(case.nullableString("text"), ChapterTimeEstimatePolicy.text(minutes), name)
        }
    }

    @Test
    fun lookupHintMatchesFixtures() {
        val root = fixture("lookup_hint.json")
        val zone = java.time.ZoneId.of(root.getString("timeZone"))
        fun day(iso: String): CalendarDay {
            val local = java.time.OffsetDateTime.parse(iso).atZoneSameInstant(zone).toLocalDate()
            return CalendarDay(local.year, local.monthValue, local.dayOfMonth)
        }
        val today = day(root.getString("now"))
        root.getJSONArray("cases").objects().forEach { case ->
            val name = case.getString("name")
            val count = case.getInt("lookupCount")
            assertEquals(
                case.nullableString("hint"),
                LookupHintPolicy.hint(count, case.nullableString("previousLookupAt")?.let(::day), today),
                name
            )
            assertEquals(case.getBoolean("addToVocabularyIsPrimary"), LookupHintPolicy.addToVocabularyIsPrimary(count), name)
        }
    }

    @Test
    fun companionDotMatchesFixtures() {
        val root = fixture("companion_dot.json")
        assertEquals(root.getDouble("minimumProgress"), ReaderCompanionDotPolicy.MINIMUM_PROGRESS)
        assertEquals(root.getInt("quietHours"), ReaderCompanionDotPolicy.QUIET_HOURS)
        fun millis(iso: String) = java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()
        val now = millis(root.getString("now"))
        root.getJSONArray("cases").objects().forEach { case ->
            assertEquals(
                case.getBoolean("expected"),
                ReaderCompanionDotPolicy.showsDot(
                    progress = case.getDouble("progress"),
                    lastOpenedAtMillis = case.nullableString("lastOpenedAt")?.let(::millis),
                    nowMillis = now
                ),
                case.getString("name")
            )
        }
    }

    /** 2.2.2 §6.5: which card texts 加入生词本 takes, and the term saved. */
    @Test
    fun wordEligibilityMatchesFixtures() {
        val cases = fixture("word_eligibility.json").getJSONArray("cases").objects()
        cases.forEach { case ->
            val name = case.getString("name")
            val languageCode = case.nullableString("language")?.let { language(it) }
            assertEquals(case.nullableString("term"), VocabularyCandidatePolicy.term(case.getString("text"), languageCode), name)
        }
        // The fixture is meant to cover these; a trimmed file would pass vacuously.
        assertEquals(true, cases.size >= 40, "word_eligibility.json lost its cases")
    }

    /** 2.7.0 §2.2 and 7.1: the status ladder, marks, due versus new, the daily allowance, relookup and the session. */
    @Test
    fun wordStatusMatchesFixtures() {
        val root = fixture("word_status.json")
        val now = root.getLong("nowMs")
        val statuses = root.getJSONArray("status").objects()
        statuses.forEach { case ->
            val state = WordReviewState(
                step = case.getInt("step"),
                answers = List(case.getInt("answers")) { ReviewAnswer(at = 0, known = true) },
                mark = case.nullableString("mark")
            )
            assertEquals(case.getString("status"), VocabularyStatusRules.of(state).storageId, case.getString("name"))
        }
        val dues = root.getJSONArray("due").objects()
        dues.forEach { case ->
            val state = WordReviewState(
                dueAt = if (case.isNull("dueAtOffsetMs")) 0 else now + case.getLong("dueAtOffsetMs"),
                paused = case.getBoolean("paused"),
                answers = List(case.getInt("answers")) { ReviewAnswer(at = 0, known = true) },
                mark = case.nullableString("mark")
            )
            assertEquals(case.getBoolean("due"), VocabularyStatusRules.isDue(state, now), case.getString("name"))
            assertEquals(case.getBoolean("due"), state.isDue(now), case.getString("name"))
        }
        assertEquals(true, statuses.size >= 12 && dues.size >= 9, "word_status.json lost its cases")
        assertEquals(listOf("新词", "学习中", "熟悉", "已掌握", "已忽略"), VocabularyStatus.entries.map { it.title })

        root.getJSONArray("newAllowance").objects().forEach { case ->
            assertEquals(
                case.getInt("allowance"),
                ReviewSessionRules.newAllowance(case.getInt("limit"), case.getInt("introducedToday")),
                case.getString("name")
            )
        }

        val zone = java.time.ZoneId.of(root.getString("relookupTimeZone"))
        fun at(iso: String) = java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()
        fun dayOf(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay()
        root.getJSONArray("relookup").objects().forEach { case ->
            val name = case.getString("name")
            val nowAt = at(case.getString("now"))
            val state = WordReviewState(
                step = case.getInt("step"),
                dueAt = if (case.isNull("dueAtOffsetMs")) 0 else nowAt + case.getLong("dueAtOffsetMs"),
                answers = List(case.getInt("answers")) { ReviewAnswer(at = 0, known = true) },
                mark = case.nullableString("mark")
            )
            val previous = case.nullableString("previousLookupAt")?.let(::at)
            val (next, applied) = VocabularyStatusRules.relookup(state, previous, nowAt, ::dayOf)
            assertEquals(case.getBoolean("applied"), applied, "$name: applied")
            assertEquals(case.getInt("expectStep"), next.step, "$name: step")
            assertEquals(case.getBoolean("expectDueNow"), next.dueAt <= nowAt && next.answers.isNotEmpty(), "$name: due now")
            assertEquals(case.nullableString("expectMark"), next.mark, "$name: mark")
        }

        root.getJSONArray("session").objects().forEach { case ->
            val limits = case.getJSONObject("limits")
            val introduced = case.getJSONObject("introducedToday")
            val items = case.getJSONArray("items").objects().map {
                ReviewCandidate(
                    id = it.getString("id"),
                    kind = if (it.getString("kind") == "word") ReviewItemKind.WORD else ReviewItemKind.SENTENCE,
                    bookId = it.nullableString("bookId"),
                    answers = it.getInt("answers"),
                    dueAt = if (it.isNull("dueAtOffsetMs")) 0 else now + it.getLong("dueAtOffsetMs"),
                    createdAt = it.getLong("createdAtMs"),
                    mark = it.nullableString("mark"),
                    paused = it.getBoolean("paused")
                )
            }
            val built = ReviewSessionRules.build(
                items,
                ReviewLimits(limits.getInt("words"), limits.getInt("newWords"), limits.getInt("sentences"), limits.getInt("newSentences")),
                IntroducedToday(introduced.getInt("words"), introduced.getInt("sentences")),
                case.getJSONArray("bookOrder").strings(),
                now
            )
            assertEquals(case.getJSONArray("expect").strings(), built.map { it.id }, case.getString("name"))
        }
    }

    /** 2.7.0 §2.1 and 7.1: the encounter key, the 30 cap, the best and rotating encounter, which book a word belongs to. */
    @Test
    fun wordEncounterMatchesFixtures() {
        val root = fixture("word_encounter.json")
        val keys = root.getJSONArray("key").objects()
        keys.forEach { case ->
            assertEquals(
                case.getString("key"),
                WordEncounterRules.key(
                    case.getString("lookupKey"),
                    case.nullableString("bookId"),
                    if (case.isNull("pageIndex")) null else case.getInt("pageIndex"),
                    case.getString("sentence")
                ),
                case.getString("name")
            )
        }
        root.getJSONArray("prune").objects().forEach { case ->
            val stamps = case.getJSONArray("encounters").objects().map {
                EncounterStamp(it.getString("id"), null, it.getLong("firstSeenAtMs"), it.getLong("lastSeenAtMs"))
            }
            assertEquals(
                case.getJSONArray("kept").strings(),
                WordEncounterRules.kept(stamps, case.getInt("cap")),
                case.getString("name")
            )
        }
        root.getJSONArray("best").objects().forEach { case ->
            val stamps = case.getJSONArray("encounters").objects().map {
                EncounterStamp(it.getString("id"), it.nullableString("bookId"), 0, it.getLong("lastSeenAtMs"))
            }
            assertEquals(
                case.nullableString("best"),
                WordEncounterRules.best(stamps, case.nullableString("bookId"))?.id,
                case.getString("name")
            )
        }
        root.getJSONArray("rotate").objects().forEach { case ->
            val stamps = case.getJSONArray("encounters").objects().map {
                EncounterStamp(it.getString("id"), it.nullableString("bookId"), it.getLong("firstSeenAtMs"), 0)
            }
            assertEquals(
                case.nullableString("pick"),
                WordEncounterRules.rotate(stamps, case.nullableString("bookId"), case.getInt("answers"))?.id,
                case.getString("name")
            )
        }
        root.getJSONArray("belongs").objects().forEach { case ->
            assertEquals(
                case.getBoolean("belongs"),
                WordEncounterRules.belongs(
                    case.getString("bookId"),
                    case.nullableString("legacySourceBookId"),
                    case.getJSONArray("encounterBookIds").strings()
                ),
                case.getString("name")
            )
        }
        assertEquals(WordEncounterRules.CAP, root.getInt("cap"))
        assertEquals(true, keys.size >= 10, "word_encounter.json lost its cases")
    }

    private fun signal(json: JSONObject) = ReadingErrorSignal(
        lookupKey = json.getString("lookupKey"),
        displayTerm = json.getString("displayTerm"),
        lemma = json.nullableString("lemma"),
        sentenceContext = json.getString("sentenceContext"),
        sourceBookId = json.getString("sourceBookId"),
        sourceBookTitle = json.getString("sourceBookTitle"),
        lookupCount = json.getInt("lookupCount"),
        review = ReadingReviewSummary.of(json.getJSONArray("known").booleans())
    )

    /**
     * 2.7.0 SPEC 3.1: the scanned-PDF tap rules. The iOS side runs the same
     * file against `PDFOCRTextSelector` (PDFOCRSelectionParityTests).
     */
    @Test
    fun pdfOcrSelectionMatchesFixtures() {
        val cases = fixture("pdf_ocr_selection.json").getJSONArray("cases").objects()
        check(cases.size >= 10) { "pdf_ocr_selection.json should hold the full case list" }
        cases.forEach { case ->
            val name = case.getString("name")
            val lines = case.getJSONArray("lines").objects().map { line ->
                val box = line.getJSONArray("box")
                PdfOcrLine(
                    text = line.getString("text"),
                    left = box.getDouble(0),
                    top = box.getDouble(1),
                    width = box.getDouble(2),
                    height = box.getDouble(3)
                )
            }
            val tap = case.getJSONArray("tap")
            val languageCode = case.nullableString("language")?.let { language(it) }
            val paperMode = case.getBoolean("paperMode")
            val selection = if (case.getString("mode") == "paragraph") {
                PdfOcrTextSelector.paragraph(tap.getDouble(0), tap.getDouble(1), lines, languageCode, paperMode)
            } else {
                PdfOcrTextSelector.sentence(tap.getDouble(0), tap.getDouble(1), lines, languageCode, paperMode)
            }
            if (case.isNull("expect")) {
                assertNull(selection, "$name: nothing selected")
            } else {
                val expect = case.getJSONObject("expect")
                assertEquals(expect.getString("text"), selection?.text, "$name: text")
                assertEquals(
                    List(expect.getJSONArray("lines").length()) { expect.getJSONArray("lines").getInt(it) },
                    selection?.lineIndices,
                    "$name: line indices"
                )
            }
        }
    }

    private fun confusionItem(key: String, term: String, sentence: String) = ReadingConfusionItem(
        lookupKey = key,
        displayTerm = term,
        kind = ReadingConfusionKind.WORD_MEANING,
        score = 1,
        reason = "",
        sentenceContext = sentence,
        sourceBookId = "b1",
        sourceBookTitle = "书一"
    )

    private fun kind(id: String) = ReadingConfusionKind.entries.single { it.storageId == id }

    private fun level(id: String) = ReadingAssistLevel.entries.single { it.storageId == id }

    private fun language(tag: String) = requireNotNull(LanguageCode.fromTag(tag)) { "unknown language $tag" }

    private fun JSONObject.nullableString(key: String): String? = if (isNull(key)) null else getString(key)

    private fun JSONArray.booleans(): List<Boolean> = List(length()) { getBoolean(it) }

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
}

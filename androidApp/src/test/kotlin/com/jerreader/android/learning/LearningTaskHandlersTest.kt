package com.jerreader.android.learning

import com.jerreader.android.data.LearningItemEntity
import com.jerreader.android.data.ReadSentenceEntity
import com.jerreader.android.translation.MockStructuredAI
import com.jerreader.android.translation.StructuredStop
import com.jerreader.shared.ai.AITask
import com.jerreader.shared.ai.AITaskStatus
import com.jerreader.shared.ai.AITrigger
import com.jerreader.shared.ai.LearningAISettings
import com.jerreader.shared.ai.LearningProactivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 整理、分级、备题的处理函数, on the Mock: what is stored, what is sent, and what is not sent. */
class LearningTaskHandlersTest {
    private val dao = FakeLearningAIDao()
    private var settings = LearningAISettings(sentencesConsent = true)
    private var ids = 0
    private val lexicon = object : LearningLexicon {
        override suspend fun wordInfo(language: String, canonical: String) =
            if (canonical == "走る") WordDictionaryInfo(true, "N5") else WordDictionaryInfo(false, null)
    }
    private var gradingAsked = 0
    private val organizeAnswer = """{"x":[{"s":0,"k":"w","f":"走って","c":"走る","r":"はしる","m":"跑","h":0},
        {"s":0,"k":"g","f":"ている","c":"〜ている","m":"正在做"},{"s":1,"k":"w","f":"静かな","c":"静か","m":"安静"},{"s":1,"k":"w","f":"存在しない","c":"x","m":"x"}]}"""

    private fun sentence(n: Int, text: String, first: Long = 100L * n) = ReadSentenceEntity(
        "id$n", "key$n", "book", "书", "book", "card", text, "译", "ja", "zh-Hans", "mock", null, null, null, null,
        first, first, 1, false, null
    ).also { dao.sentences[it.id] = it }

    private fun task(kind: String = "organize", trigger: AITrigger = AITrigger.Automatic, payload: String = "{}") =
        AITask("t${++ids}", kind, "d$ids", trigger, payload, AITaskStatus.Running, 1, 0, 0, null, null, null)

    private fun organizer(ai: MockStructuredAI) =
        OrganizeTaskHandler(dao, ai, { settings }, lexicon, needsGrading = { gradingAsked++ }, clock = { 5_000L })

    @Test fun manualOrganizationNeverSubstitutesUnconfirmedOrDeletedBookRows() = runBlocking<Unit> {
        val confirmed = sentence(1, "彼は走っている。")
        val unrelated = sentence(2, "別の本の文章。")
        val ai = MockStructuredAI { organizeAnswer }
        val payload = """{"bookId":"book","confirmed":["key1"],"beforeMs":500}"""
        val unavailable = OrganizeTaskHandler(dao, ai, { settings }, lexicon, bookExists = { false })
        assertEquals("materialsChanged", unavailable.handle(task(trigger = AITrigger.Manual, payload = payload)).error)
        dao.sentences.remove(confirmed.id)
        assertEquals("materialsChanged", organizer(ai).handle(task(trigger = AITrigger.Manual, payload = payload)).error)
        assertTrue(ai.requests.isEmpty())
        dao.sentences[confirmed.id] = confirmed
        assertTrue(organizer(ai).handle(task(trigger = AITrigger.Manual, payload = payload)).success)
        assertEquals(1, ai.requests.size)
        assertNotNull(dao.sentences[confirmed.id]?.organizedAtEpochMillis)
        assertNull(dao.sentences[unrelated.id]?.organizedAtEpochMillis)
    }

    @Test fun organiseKeepsCheckedItemsAndSourcesAndMarksTheSentences() = runBlocking<Unit> {
        sentence(0, "彼は走っている。"); sentence(1, "静かな部屋で本を読んだ。")
        val ai = MockStructuredAI { organizeAnswer }
        val outcome = organizer(ai).handle(task())
        assertTrue(outcome.success)
        assertEquals(1, ai.requests.size)
        assertEquals(setOf("word|ja|走る", "grammar|ja|〜ている", "word|ja|静か"), dao.items.values.map { it.itemKey }.toSet())
        val run = dao.itemByKey("word|ja|走る")!!
        assertEquals("N5", run.level); assertEquals("list", run.levelSource); assertTrue(run.dictConfirmed)
        assertEquals("suggested", run.status); assertEquals(1, run.sourceCount)
        assertNull(dao.itemByKey("word|ja|静か")!!.level)
        assertEquals(3, dao.itemSources.size)
        assertTrue(dao.sentences.values.all { it.organizedAtEpochMillis == 5_000L })
        assertEquals(1, gradingAsked) // a grammar point without a level wants 分级
    }

    @Test fun anActiveReaderGetsItemsAddedAtOnceAndNothingIsSentTwice() = runBlocking<Unit> {
        settings = settings.copy(proactivity = LearningProactivity.Active)
        sentence(0, "彼は走っている。"); sentence(1, "静かな部屋で本を読んだ。")
        val ai = MockStructuredAI { organizeAnswer }
        organizer(ai).handle(task())
        assertTrue(dao.items.values.all { it.status == "accepted" })
        // Everything is organised now: a second run has nothing to send.
        assertTrue(organizer(ai).handle(task()).success)
        assertEquals(1, ai.requests.size)
    }

    @Test fun aDismissedItemIsNotSuggestedAgainAndASecondSentenceAddsASource() = runBlocking<Unit> {
        sentence(0, "彼は走っている。")
        organizer(MockStructuredAI { organizeAnswer }).handle(task())
        val item = dao.itemByKey("word|ja|走る")!!
        dao.updateItem(item.copy(status = "dismissed"))
        sentence(2, "彼は走って帰った。", first = 900)
        val again = MockStructuredAI { """{"x":[{"s":0,"k":"w","f":"走って","c":"走る","m":"跑"}]}""" }
        organizer(again).handle(task())
        assertEquals(1, dao.itemSources.values.count { it.itemKey == "word|ja|走る" })
        assertEquals("dismissed", dao.itemByKey("word|ja|走る")!!.status)
    }

    @Test fun nothingIsSentWithoutConsentWithoutSentencesOrWhenTheDayIsUsedUp() = runBlocking<Unit> {
        sentence(0, "彼は走っている。")
        val ai = MockStructuredAI { organizeAnswer }
        settings = settings.copy(sentencesConsent = false)
        val refused = organizer(ai).handle(task())
        assertFalse(refused.success); assertFalse(refused.retry); assertEquals("noConsent", refused.error)
        settings = settings.copy(sentencesConsent = true)
        ai.stopped = StructuredStop.DailyLimit
        val limited = organizer(ai).handle(task())
        assertEquals("dailyLimit", limited.error); assertFalse(limited.retry)
        assertNull(dao.sentences["id0"]!!.organizedAtEpochMillis) // left for the next run
        assertEquals(0, ai.requests.size)
        dao.sentences.clear()
        ai.stopped = null
        assertTrue(organizer(ai).handle(task()).success)
        assertEquals(0, ai.requests.size)
    }

    @Test fun aBadAnswerStopsAfterOneRequestWithoutStoringAnything() = runBlocking<Unit> {
        sentence(0, "彼は走っている。")
        val ai = MockStructuredAI { "not json" }
        val outcome = organizer(ai).handle(task())
        assertFalse(outcome.success); assertFalse(outcome.retry)
        assertEquals("degraded:notJSON", outcome.error)
        assertEquals(1, ai.requests.size)
        assertTrue(dao.items.isEmpty())
        assertNull(dao.sentences["id0"]!!.organizedAtEpochMillis)
    }

    @Test fun aRequestCarriesTwentySentencesAtMostAndSkipsTheUnaskable() = runBlocking<Unit> {
        for (n in 0 until 25) sentence(n, "彼は走っている$n。")
        sentence(90, "。。。", first = 1); sentence(91, "あ".repeat(500), first = 2)
        val ai = MockStructuredAI { """{"x":[]}""" }
        organizer(ai).handle(task(payload = """{"maxBatches":1}"""))
        assertEquals(1, ai.requests.size)
        assertEquals(18, ai.requests.single().user.lines().size) // 20 read, two of them unaskable
        assertNotNull(dao.sentences["id91"]!!.organizedAtEpochMillis) // too long to send: marked, not sent
    }

    @Test fun gradingAsksOncePerGrammarPointAndCachesTheAnswer() = runBlocking<Unit> {
        fun grammar(n: Int, canonical: String, level: String? = null) = LearningItemEntity(
            "g$n", "grammar|ja|$canonical", "grammar", "ja", canonical, canonical, null, "x", level, null, false, false,
            "suggested", null, null, 1, 0, 0
        ).also { dao.items[it.id] = it }
        grammar(1, "〜ている"); grammar(2, "〜うちに"); grammar(3, "〜ながら", level = "N4")
        val ai = MockStructuredAI { """{"x":[{"i":0,"l":"N5"},{"i":1,"l":"N3"}]}""" }
        val handler = GradingTaskHandler(dao, ai, clock = { 7L })
        assertTrue(handler.handle(task("grade")).success)
        assertEquals("N5", dao.itemByKey("grammar|ja|〜ている")!!.level)
        assertEquals("ai", dao.itemByKey("grammar|ja|〜うちに")!!.levelSource)
        assertEquals("N3", dao.grammarLevel("ja|〜うちに")!!.level)
        assertEquals(1, ai.requests.size)
        assertEquals("0\t〜ている\n1\t〜うちに", ai.requests.single().user)
        // A new copy of an already graded point takes the cache, and nothing is sent.
        grammar(4, "〜うちに").let { dao.items["g4"] = it.copy(itemKey = "grammar|ja|〜うちに|b") }
        assertTrue(handler.handle(task("grade")).success)
        assertEquals(1, ai.requests.size)
        assertEquals("N3", dao.items["g4"]!!.level)
    }

    @Test fun aReaderSetGrammarLevelIsNeverOverwritten() = runBlocking<Unit> {
        dao.upsertGrammarLevel(com.jerreader.android.data.GrammarLevelCacheEntity("ja|〜ている", "N2", "user", null, 1))
        dao.items["g1"] = LearningItemEntity("g1", "grammar|ja|〜ている", "grammar", "ja", "〜ている", "ている", null, "x", null, null, false, false, "suggested", null, null, 1, 0, 0)
        val ai = MockStructuredAI { """{"x":[{"i":0,"l":"N5"}]}""" }
        GradingTaskHandler(dao, ai).handle(task("grade"))
        assertEquals("N2", dao.items["g1"]!!.level); assertEquals("user", dao.items["g1"]!!.levelSource)
        assertEquals(0, ai.requests.size)
    }

    @Test fun quizPreparationStoresOnlyCheckedQuestionsAndSkipsRemovedOnes() = runBlocking<Unit> {
        val texts = listOf("彼は走っている。", "静かな部屋で本を読んだ。", "私は学生です。", "猫が好きです。")
        val seeds = texts.mapIndexed { n, text -> com.jerreader.shared.ai.QuizSeed(
            "sentence|$n", "sentence", "ja", text, null, "译$n", listOf("key$n" to text)) }
        val ai = MockStructuredAI { request ->
            if (request.system == com.jerreader.shared.ai.QuizAuthorPrompt.AUDIT) {
                request.user.lines().mapIndexed { i, line ->
                    val option = line.split('\t').drop(3).indexOfFirst { ". 译" in it } + 1
                    """{"i":${i+1},"ok":[$option]}"""
                }.joinToString(",", """{"x":[""", "]}")
            } else texts.indices.joinToString(",", """{"x":[""", "]}") { i ->
                val bad = if (i == 2) """["甲","乙"]""" else """["甲","乙","丙"]"""
                """{"i":$i,"t":"m","f":"","a":"译$i","d":$bad,"y":"本题解释"}"""
            }
        }
        val outcome = QuizPrepareTaskHandler(dao, ai, sourceRows = { _, _, _ -> seeds }, clock = { 9L }).handle(task("quiz_prepare", payload = """{"count":4}"""))
        assertTrue(outcome.success)
        val set = dao.quizSets.values.single()
        assertEquals(2, ai.requests.size)
        assertFalse(ai.requests.last().user.contains("本题解释"))
        assertTrue(dao.quizQuestions.values.all { it.payloadJson.contains("本题解释") })
        assertEquals(3, set.questionCount); assertTrue(set.prepared); assertEquals("ready", set.status)
        assertEquals(3, dao.quizQuestions.size)
        assertTrue(dao.quizQuestions.values.all { it.sentenceKey != null && it.questionHash.length == 64 })
        // Remove one question: the same set made again leaves it out.
        val gone = dao.quizQuestions.values.first()
        dao.quizQuestions[gone.id] = gone.copy(status = "removed")
        QuizPrepareTaskHandler(dao, ai, sourceRows = { _, _, _ -> seeds }, clock = { 10L }).handle(task("quiz_prepare", payload = """{"count":4}"""))
        assertTrue(dao.quizSets.size == 2)
        assertTrue(dao.quizQuestions.values.filter { it.setId != set.id }.none { it.questionHash == gone.questionHash })
    }

    @Test fun quizPreparationWithTooLittleMaterialSendsNothing() = runBlocking<Unit> {
        val ai = MockStructuredAI { """{"x":[]}""" }
        val outcome = QuizPrepareTaskHandler(dao, ai, sourceRows = { _, _, _ -> emptyList() }).handle(task("quiz_prepare"))
        assertEquals("notEnoughMaterial", outcome.error); assertFalse(outcome.retry)
        assertEquals(0, ai.requests.size)
    }
}

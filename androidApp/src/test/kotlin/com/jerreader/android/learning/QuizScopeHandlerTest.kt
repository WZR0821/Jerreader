package com.jerreader.android.learning

import com.jerreader.android.data.LearningItemEntity
import com.jerreader.android.data.LearningItemSourceEntity
import com.jerreader.android.data.QuizAnswerEntity
import com.jerreader.android.data.ReadSentenceEntity
import com.jerreader.android.translation.MockStructuredAI
import com.jerreader.shared.ai.AITask
import com.jerreader.shared.ai.AITaskStatus
import com.jerreader.shared.ai.AITrigger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 一键出题: the payload's `scope` narrows the material (same keys as iOS), the stored question payloads parse, and the answers grade. */
class QuizScopeHandlerTest {
    private val dao = FakeLearningAIDao()
    private var ids = 0

    private fun task(payload: String) = AITask("t${++ids}", "quiz_prepare", "d$ids", AITrigger.Manual, payload, AITaskStatus.Running, 1, 0, 0, null, null, null)

    /** Four accepted words: three N5 from book a (two favorites among them are not needed), one N3 from book b. */
    private fun material() {
        val texts = listOf("彼は走っている。", "静かな部屋で本を読んだ。", "私は学生です。", "猫が好きです。")
        val words = listOf(Triple("走って", "走る", "N5"), Triple("静かな", "静か", "N5"), Triple("学生", "学生", "N5"), Triple("好き", "好き", "N3"))
        texts.forEachIndexed { n, text ->
            val book = if (n == 3) "b" else "a"
            dao.sentences["id$n"] = ReadSentenceEntity("id$n", "key$n", book, "书", "book", "card", text, "译", "ja", "zh-Hans", "mock", null, null, null, null, 100L, 100L, 1, false, null)
            val (surface, canon, level) = words[n]
            dao.items["i$n"] = LearningItemEntity("i$n", "word|ja|$canon", "word", "ja", canon, surface, "よみ", "意思$n", level, "list", true, false, "accepted", "ja|$canon", null, 1, 0, n.toLong())
            dao.itemSources["s$n"] = LearningItemSourceEntity("s$n", "word|ja|$canon", "key$n", surface, "", 0)
        }
    }

    private fun fixture(favorites: Set<String>? = null): suspend (com.jerreader.shared.ai.QuizScope, Long, Boolean) -> List<com.jerreader.shared.ai.QuizSeed> =
        { scope, now, _ ->
            dao.items.values.mapNotNull { item ->
                val src = dao.sourcesOf(item.itemKey).first()
                val row = dao.sentencesByKeys(listOf(src.sentenceKey)).first()
                val facts = com.jerreader.shared.ai.QuizScope.Facts(item.kind, item.level, setOfNotNull(row.bookId),
                    row.lastReadAtEpochMillis, favorites == null || item.lookupKey in favorites, "new", null)
                if (!scope.admits(facts, now)) null else com.jerreader.shared.ai.QuizSeed(item.itemKey, item.kind, item.language,
                    src.fragment, item.reading, item.meaning, listOf(src.sentenceKey to row.sourceText))
            }
        }

    private fun mock() = MockStructuredAI { request ->
        if (request.system == com.jerreader.shared.ai.QuizAuthorPrompt.AUDIT) null // transport unavailable
        else request.user.lines().mapIndexed { index, line ->
            val focus = line.substringAfterLast('\t')
            """{"i":$index,"t":"w","f":"$focus","a":"词义","d":["古代","开门","衣服"],"y":"按原句判断。"}"""
        }.joinToString(",", """{"x":[""", "]}")
    }

    @Test fun aLevelScopeLeavesOutTheOtherLevelsAndIsStoredOnTheSet() = runBlocking<Unit> {
        material()
        val ai = mock()
        val payload = """{"count":10,"prepared":false,"scope":{"source":"all","kinds":["word"],"levels":["N5"],"states":[]}}"""
        val outcome = QuizPrepareTaskHandler(dao, ai, sourceRows = fixture(), clock = { 9L }).handle(task(payload))
        assertTrue(outcome.success)
        val questions = dao.quizQuestions.values
        assertEquals(3, questions.size)
        assertTrue(questions.none { it.itemKey == "word|ja|好き" })
        val set = dao.quizSets.values.single()
        assertFalse(set.prepared)
        assertTrue(set.scopeJson.contains("\"levels\":[\"N5\"]"))
    }

    @Test fun oneMatchingItemMakesOneQuestionWithoutExpandingTheBook() = runBlocking<Unit> {
        material()
        val ai = mock()
        val outcome = QuizPrepareTaskHandler(dao, ai, sourceRows = fixture()).handle(task("""{"count":10,"scope":{"source":"book","bookId":"b"}}"""))
        assertTrue(outcome.success)
        assertEquals(2, ai.requests.size)
        assertEquals(com.jerreader.shared.ai.QuizAuthorPrompt.AUDIT, ai.requests.last().system)
        assertEquals("key3", dao.quizQuestions.values.single().sentenceKey)
    }

    @Test fun theFavoritesScopeAsksTheHostWhichWordsAreFavorites() = runBlocking<Unit> {
        material()
        val ai = mock()
        val handler = QuizPrepareTaskHandler(dao, ai, sourceRows = fixture(setOf("ja|走る", "ja|静か", "ja|学生")))
        val outcome = handler.handle(task("""{"count":10,"scope":{"source":"favorites"}}"""))
        assertTrue(outcome.success)
        assertEquals(3, dao.quizQuestions.size)
    }

    @Test fun storedQuestionPayloadsParseAndOrderChecksTheSequence() {
        val choice = QuizQuestionView.parse("word_meaning", """{"type":"word_meaning","prompt":"p","sentence":"s","options":["a","b","c","d"],"answer":2}""")
        assertTrue(choice is QuizQuestionView.Choice)
        assertEquals("c", (choice as QuizQuestionView.Choice).correctText)
        val order = QuizQuestionView.parse("sentence_order", """{"type":"sentence_order","prompt":"p","parts":["c","a","b"],"order":[1,2,0]}""") as QuizQuestionView.Order
        assertEquals("abc", order.correctText)
        assertTrue(order.isCorrect(listOf(1, 2, 0)))
        assertFalse(order.isCorrect(listOf(0, 1, 2)))
        assertNull(QuizQuestionView.parse("word_meaning", """{"prompt":"p","options":["a","b"],"answer":5}"""))
        assertNull(QuizQuestionView.parse("word_meaning", "not json"))
    }

    @Test fun answersGradeAsKnownFuzzyOrUnknownAndTheWeakestItemsLead() {
        assertEquals("known", QuizResultRules.grade(correct = true, usedHint = false))
        assertEquals("fuzzy", QuizResultRules.grade(correct = true, usedHint = true))
        assertEquals("unknown", QuizResultRules.grade(correct = false, usedHint = true))
        fun answer(id: String, question: String, correct: Boolean, hint: Boolean = false) =
            QuizAnswerEntity(id, question, "set", 0, correct, hint, QuizResultRules.grade(correct, hint), null, null, null, null)
        val answers = listOf(answer("1", "q1", false), answer("2", "q2", false), answer("3", "q3", true, hint = true), answer("4", "q4", false))
        val result = QuizResultRules.summarize(answers, { mapOf("q1" to "A", "q2" to "A", "q4" to "B", "q3" to "C")[it] }, total = 4)
        assertEquals(1, result.correct); assertEquals(1, result.hinted)
        assertEquals(listOf("A", "B"), result.weakItemKeys)
        assertNotNull(result)
    }
}

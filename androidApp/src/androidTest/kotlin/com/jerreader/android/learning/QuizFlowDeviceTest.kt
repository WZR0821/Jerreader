package com.jerreader.android.learning

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.LearningItemEntity
import com.jerreader.android.data.LearningItemSourceEntity
import com.jerreader.android.data.QuizQuestionEntity
import com.jerreader.android.data.QuizSetEntity
import com.jerreader.android.data.ReadSentenceEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 2.10.0 R3 界面批 on the real Room: 确认卡 accept (a WordLookup that is a favorite, `lookupKey` written back) and dismiss,
 * and 做题 (answer rows, the question state, the review entry for a word and for a grammar point, 题目有问题).
 * Needs a device; run after the merge.
 */
class QuizFlowDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: JerreaderDatabase
    private lateinit var records: LearningRecordRepository
    private lateinit var actions: LearningItemActions
    private lateinit var quiz: QuizRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, JerreaderDatabase::class.java).build()
        records = LearningRecordRepository(db.learningDao(), media = null, fsrs = FsrsReviewService(db.learningAiDao()))
        actions = LearningItemActions(db.learningAiDao(), records)
        quiz = QuizRepository(db.learningAiDao(), records, actions, database = db)
    }

    @After fun tearDown() { db.close() }

    private fun item(kind: String, canonical: String, status: String) = LearningItemEntity(
        "id-$canonical", "$kind|ja|$canonical", kind, "ja", canonical, canonical, "よみ", "意思", "N3", "list", true, false, status, null, null, 1, 0, 0
    )

    private suspend fun seed(item: LearningItemEntity) {
        val dao = db.learningAiDao()
        dao.insertSentencesIgnoringExisting(
            listOf(ReadSentenceEntity("s-${item.canonical}", "key-${item.canonical}", "book", "书", "book", "card", "彼は${item.canonical}。", "译", "ja", "zh-Hans", "p", null, null, null, null, 1, 1, 1, false, null))
        )
        dao.insertItemIgnoringExisting(item)
        dao.insertItemSourceIgnoringExisting(LearningItemSourceEntity("src-${item.canonical}", item.itemKey, "key-${item.canonical}", item.canonical, "本句义", 0))
    }

    @Test fun acceptingAWordMakesAFavoriteLookupAndWritesTheKeyBack() = runBlocking<Unit> {
        val word = item("word", "走る", "suggested"); seed(word)
        val grammar = item("grammar", "〜ている", "suggested"); seed(grammar)
        val accepted = actions.accept(word)
        assertEquals("accepted", accepted.status)
        assertEquals("ja|走る", accepted.lookupKey)
        val lookup = db.learningDao().word("ja|走る")
        assertNotNull(lookup); assertTrue(lookup!!.isFavorite)
        assertEquals("accepted", db.learningAiDao().itemByKey(word.itemKey)!!.status)
        assertEquals("accepted", actions.accept(grammar).status)
        assertEquals(null, db.learningAiDao().itemByKey(grammar.itemKey)!!.lookupKey)
        val dismissed = actions.dismiss(item("word", "食べる", "suggested").also { seed(it) })
        assertEquals("dismissed", dismissed.status)
        assertTrue(db.learningAiDao().itemsByStatus("suggested").isEmpty())
    }

    @Test fun practiceAnswersDoNotCreateWordOrGrammarSchedules() = runBlocking<Unit> {
        val dao = db.learningAiDao()
        val word = item("word", "走る", "accepted"); seed(word)
        val grammar = item("grammar", "〜ている", "accepted"); seed(grammar)
        dao.insertQuizSetsIgnoringExisting(listOf(QuizSetEntity("set", 1, "{}", "ready", 3, false, null, null, null)))
        fun question(id: String, itemKey: String) = QuizQuestionEntity(
            id, "set", 0, "word_meaning", itemKey, null, """{"type":"word_meaning","prompt":"p","sentence":"s","options":["a","b","c","d"],"answer":1}""", "hash$id", "pending", 1
        )
        dao.insertQuizQuestionsIgnoringExisting(listOf(question("q1", word.itemKey), question("q2", grammar.itemKey), question("q3", word.itemKey)))
        val session = quiz.open("set")!!
        assertEquals("doing", dao.quizSet("set")!!.status)
        assertEquals(3, session.questions.size)

        val right = quiz.answer(session.questions[0], correct = true, usedHint = false, chosen = "b", elapsedMs = 1200)
        assertEquals("known", right.grade)
        assertEquals("b", QuizRepository.chosenText(right))
        assertEquals(right.id, quiz.open("set")!!.feedback?.id)
        assertEquals(right.id, quiz.answer(session.questions[0], false, true, "a", null).id)
        assertEquals(1, dao.quizAnswersOfSet("set").size)
        quiz.acknowledge("set")
        org.junit.Assert.assertNull(quiz.open("set")!!.feedback)
        org.junit.Assert.assertNull(dao.fsrsState("word|ja|走る"))
        quiz.remove(session.questions[2])
        val wrong = quiz.answer(session.questions[1], correct = false, usedHint = true, chosen = "a", elapsedMs = null, waitForFeedback = true)
        assertEquals("doing", dao.quizSet("set")!!.status)
        assertEquals(wrong.id, quiz.open("set")!!.feedback?.id)
        quiz.acknowledge("set")
        assertEquals("done", dao.quizSet("set")!!.status)
        assertEquals("unknown", wrong.grade)
        quiz.saveNote(wrong.id, "原讲解")
        val notes = db.sessionDao()
        assertEquals(1, notes.editNote(wrong.id, "手动 #易错"))
        dao.updateAnswerExplanation(wrong.id, "补充讲解", "不可覆盖")
        suspend fun answerRow() = notes.answers(DemoLearningSeed.DEMO_SCOPE_JSON).first().single { it.answer.id == wrong.id }.answer
        assertEquals("手动 #易错", answerRow().explanationNote)
        assertEquals("补充讲解", answerRow().explanationText)
        assertEquals(1, notes.editNote(wrong.id, null))
        assertEquals(null, answerRow().explanationNote)
        assertEquals("补充讲解", answerRow().explanationText)
        org.junit.Assert.assertNull(dao.fsrsState("grammar|grammar|ja|〜ている"))
        assertEquals("removed", dao.quizQuestionsOfSet("set").first { it.id == "q3" }.status)

        assertEquals(2, dao.quizSet("set")!!.questionCount)
        val result = quiz.finish("set")
        assertEquals(1, result.correct); assertEquals(2, result.total)
        assertEquals(listOf("grammar|ja|〜ている"), result.weakItemKeys)
        assertEquals("done", dao.quizSet("set")!!.status)
    }
}

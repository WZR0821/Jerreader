package com.jerreader.android.learning

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.FsrsStateEntity
import com.jerreader.android.data.LearningItemSourceEntity
import com.jerreader.android.data.QuizAnswerEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 2.10.0 R3 第一组补齐 on the real Room: the demo is written and cleared with the new queries, the 语法点库 lists the
 * accepted grammar points by name, the word window's 中日同形异义 is read by lookup key, and 整理's accept keeps the
 * homograph mark. Needs a device.
 */
class FirstGroupDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: JerreaderDatabase
    private lateinit var seed: DemoLearningSeed
    private var flagged = false

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, JerreaderDatabase::class.java).build()
        seed = DemoLearningSeed(db, object : DemoFlag {
            override fun isSet() = flagged
            override fun set() { flagged = true }
        })
    }

    @After fun tearDown() { db.close() }

    @Test fun theDemoIsWrittenAndClearedOnRoom() = runBlocking<Unit> {
        val dao = db.learningAiDao()
        assertTrue(seed.isOffered(aiConfigured = false))
        seed.seed()
        assertEquals(6, dao.demoSentenceCount())
        assertEquals(8, dao.itemCount())
        assertEquals(8, dao.itemsByStatus("suggested").size)
        val set = dao.preparedSetSince(0L)!!
        assertEquals(3, dao.quizQuestionsOfSet(set.id).size)
        val session = db.sessionDao()
        val demo = DemoLearningSeed.DEMO_SCOPE_JSON
        val answers = dao.quizQuestionsOfSet(set.id).mapIndexed { i, question ->
            QuizAnswerEntity("demo-$i", question.id, set.id, i.toLong(), i > 0, false, "known", null, 1, null, null)
        }
        dao.insertQuizAnswersIgnoringExisting(answers)
        assertTrue(session.history(demo).first().isEmpty())
        assertTrue(session.answers(demo).first().isEmpty())
        assertTrue(session.answers(demo, "other").first().isEmpty())
        assertEquals(answers, session.answers(demo, set.id).first().map { it.answer })
        val first = answers.first()
        dao.updateQuizQuestionStatus(first.questionId, "answered")
        assertEquals(1, dao.updateAnswerExplanation(first.id, "原讲解", "原讲解"))
        fun current() = session.answers(demo, set.id)
        assertEquals("原讲解", current().first().first().answer.explanationNote)
        assertEquals(1, session.editNote(first.id, "自写笔记"))
        assertEquals(1, dao.updateAnswerExplanation(first.id, "新讲解", "新讲解"))
        assertEquals("自写笔记", current().first().first().answer.explanationNote)
        assertTrue(session.answers(demo).first().isEmpty())
        assertEquals(1, session.editNote(first.id, null))
        val after = current().first().first().answer
        assertNull(after.explanationNote)
        assertEquals("新讲解", after.explanationText)
        assertTrue(session.answers(demo).first().isEmpty())
        assertFalse(seed.isOffered(aiConfigured = false))
        seed.clear()
        assertTrue(session.answers(demo, set.id).first().isEmpty())
        assertEquals(0, dao.demoSentenceCount())
        assertEquals(0, dao.itemCount())
        assertNull(dao.preparedSetSince(0L))
        assertTrue(dao.sourcesOf("demo|word|ja|散歩").isEmpty())
        assertFalse(seed.hasDemo())
        assertFalse(seed.isOffered(aiConfigured = false))
    }

    @Test fun clearOnlyRemovesTheDemoSideOfSharedItems() = runBlocking<Unit> {
        val dao = db.learningAiDao()
        seed.seed()
        val key = "demo|word|ja|散歩"
        val sentence = dao.allSentences().first().copy(id = "real", sentenceKey = "real", bookId = "book",
            bookTitle = "书", sourceText = "今朝散歩した。", unknownOrigin = false)
        dao.insertSentenceIgnoringExisting(sentence)
        dao.insertItemSourceIgnoringExisting(LearningItemSourceEntity("realLink", key, "real", "散歩", "书中原义", 2))
        dao.updateItem(dao.itemByKey(key)!!.copy(sourceCount = 99, status = "accepted"))
        seed.clear()
        seed.clear()
        assertEquals(listOf(sentence), dao.allSentences())
        assertEquals(listOf("realLink"), dao.sourcesOf(key).map { it.id })
        assertEquals("accepted", dao.allItems().single().status)
        assertEquals(1, dao.itemByKey(key)!!.sourceCount)
        assertFalse(seed.hasDemo())
    }

    @Test fun clearKeepsEditsFavoritesNotesReviewsAndOtherQuizzes() = runBlocking<Unit> {
        val dao = db.learningAiDao()
        seed.seed()
        val items = dao.allItems().associateBy { it.canonical }
        dao.updateItem(items.getValue("散歩").copy(meaning = "我的释义"))
        dao.updateItem(items.getValue("約束").copy(status = "accepted"))
        dao.updateItem(items.getValue("手紙").copy(lookupKey = "ja|手紙"))
        dao.updateItem(items.getValue("〜そうに見える").copy(grammarNoteIdsJson = "[1]"))
        val grammar = items.getValue("〜にもかかわらず").itemKey
        dao.upsertFsrsState(FsrsStateEntity("grammar|$grammar", "grammar", grammar, "review", null,
            null, null, 1L, null, 1, 0, false, 1L))
        val set = dao.allQuizSets().single().copy(id = "real", scopeJson = "{}", prepared = false)
        val original = dao.allQuizQuestions().first { it.position == 2 }
        val question = original.copy(id = "realQ", setId = set.id, itemKey = items.getValue("試合").itemKey)
        dao.insertQuizSetsIgnoringExisting(listOf(set))
        dao.insertQuizQuestionsIgnoringExisting(listOf(question))
        val answer = QuizAnswerEntity("realA", question.id, set.id, 1L, true, false, "known", null, 1, null, null)
        dao.insertQuizAnswersIgnoringExisting(listOf(answer, answer.copy(id = "demoA", questionId = original.id, setId = original.setId)))
        seed.clear()
        assertEquals(setOf("散歩", "約束", "手紙", "〜そうに見える", "〜にもかかわらず", "試合"), dao.allItems().map { it.canonical }.toSet())
        assertTrue(dao.allItems().all { it.sourceCount == 0 })
        assertEquals("我的释义", dao.itemByKey("demo|word|ja|散歩")!!.meaning)
        assertEquals(1, dao.allFsrsStates().size)
        assertEquals(listOf(question), dao.allQuizQuestions())
        assertEquals(listOf(answer), dao.allQuizAnswers())
        assertEquals(question.sentenceKey, dao.allSentences().single().sentenceKey)
        assertFalse(seed.hasDemo())
    }

    @Test fun demoWritesRollBackWhenRoomRejectsALateStatement() = runBlocking<Unit> {
        val dao = db.learningAiDao()
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER reject_seed BEFORE INSERT ON quiz_questions BEGIN SELECT RAISE(ABORT, 'seed'); END")
        assertTrue(runCatching { seed.seed() }.isFailure)
        assertFalse(flagged)
        assertEquals(0, dao.itemCount())
        assertTrue(dao.allSentences().isEmpty())
        sql.execSQL("DROP TRIGGER reject_seed")
        seed.seed()
        sql.execSQL("CREATE TRIGGER reject_clear BEFORE DELETE ON quiz_sets BEGIN SELECT RAISE(ABORT, 'clear'); END")
        assertTrue(runCatching { seed.clear() }.isFailure)
        assertEquals(6, dao.demoSentenceCount())
        assertEquals(8, dao.itemCount())
        assertEquals(8, dao.allItemSources().size)
        assertEquals(3, dao.allQuizQuestions().size)
        sql.execSQL("DROP TRIGGER reject_clear")
        seed.clear()
        assertFalse(seed.hasDemo())
    }

    @Test fun theGrammarLibraryListsAcceptedPointsAndAWordsHomographMarkIsReadByItsLookupKey() = runBlocking<Unit> {
        val dao = db.learningAiDao()
        val records = LearningRecordRepository(db.learningDao(), media = null, fsrs = FsrsReviewService(dao))
        val actions = LearningItemActions(dao, records)
        seed.seed()
        for (item in dao.itemsByStatus("suggested")) actions.accept(item)
        val library = dao.observeAcceptedGrammar().first()
        assertEquals(listOf("〜そうに見える", "〜にもかかわらず"), library.map { it.canonical }.sorted())
        assertEquals("N2 · AI 估", LearningItemActions.levelText(library.single { it.canonical == "〜にもかかわらず" }))
        assertEquals(true, dao.isHomographByLookupKey(dao.allItems().single { it.canonical == "手紙" }.lookupKey!!))
        assertEquals(false, dao.isHomographByLookupKey(dao.allItems().single { it.canonical == "散歩" }.lookupKey!!))
        assertNull(dao.isHomographByLookupKey("ja|犬"))
        actions.dismissAll(library)
        assertTrue(dao.observeAcceptedGrammar().first().isEmpty())
    }
}

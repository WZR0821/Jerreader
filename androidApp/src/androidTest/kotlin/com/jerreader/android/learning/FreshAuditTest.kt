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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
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
class FreshAuditTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: JerreaderDatabase
    private lateinit var records: LearningRecordRepository
    private lateinit var actions: LearningItemActions
    private lateinit var quiz: QuizRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, JerreaderDatabase::class.java).build()
        records = LearningRecordRepository(db.learningDao(), media = null, fsrs = FsrsReviewService(db.learningAiDao()))
        actions = LearningItemActions(db.learningAiDao(), records)
        quiz = QuizRepository(db.learningAiDao(), records, actions)
    }

    @After fun tearDown() { db.close() }

    private val dao get() = db.learningAiDao()
    private fun demo() = DemoLearningSeed(db, object : DemoFlag {
        override fun isSet() = false
        override fun set() {}
    })
    @Test fun realSourceSurvivesDemoClear() = runBlocking<Unit> {
        val seed = demo()
        seed.seed()
        val key = dao.allQuizQuestions().first { it.position == 0 }.itemKey!!
        dao.insertSentenceIgnoringExisting(ReadSentenceEntity("real", "realKey", "book", "书", "book", "card", "今朝散歩した。", "译", "ja", "zh-Hans", "offline", "p", null, null, null, 1, 1, 1, false, null))
        dao.insertItemSourceIgnoringExisting(LearningItemSourceEntity("realSrc", key, "realKey", "散歩", "散步", 2))
        dao.updateItem(dao.itemByKey(key)!!.copy(sourceCount = 2, status = "accepted"))
        assertEquals(2, dao.sourcesOf(key).size)
        seed.clear()
        assertEquals("real sources after clear", 1, dao.sourcesOf(key).size)
        assertNotNull(dao.itemByKey(key))
    }
    @Test fun scoreExcludesReportedQuestion() = runBlocking<Unit> {
        demo().seed()
        val session = quiz.open(dao.allQuizSets().single().id)!!
        for (q in session.questions) quiz.answer(q, true, false, "ok", 800)
        quiz.remove(session.questions.first())
        val r = quiz.finish(session.set.id)
        assertEquals("correct=${r.correct}, total=${r.total}", 2, r.correct)
    }
    @Test fun cacheExcludesExplanationAndFollowsLastTap() = runBlocking<Unit> {
        val stored = com.jerreader.android.data.TranslationCacheEntity("1","雨がやんだ。","JAPANESE","CHINESE_SIMPLIFIED",
            "mock","雨停了。","offline",1,2)
        val cache = db.translationCacheDao()
        cache.upsert(stored)
        cache.upsert(stored.copy(cacheKey = "2", normalizedSourceText = "空", translatedText = "天", lastAccessedAtEpochMillis = 4))
        cache.upsert(stored.copy(cacheKey = "3", serviceNamespace = "a|explain|b", lastAccessedAtEpochMillis = 10))
        assertEquals(listOf("2", "1"), dao.practiceCache().first().map { it.cacheKey })
        cache.touch("1", 11)
        assertEquals(listOf("1", "2"), dao.practiceCache().first().map { it.cacheKey })
        assertEquals(0, dao.recentTranslations().first().size)
        cache.clear()
        assertTrue(dao.practiceCache().first().isEmpty())
    }

    @Test fun simultaneousSubmissionsAndReportedAll() = runBlocking<Unit> {
        demo().seed()
        val session = quiz.open(dao.allQuizSets().single().id)!!
        (1..5).map { async { quiz.answer(session.questions.first(), true, false, "ok", 100) } }.awaitAll()
        assertEquals(1, dao.allQuizAnswers().size)
        val resumed = quiz.open(session.set.id)!!
        resumed.questions.filter { it.id != session.questions.first().id }.forEachIndexed { i, q ->
            quiz.answer(q, i != 0, false, "ok", 100)
        }
        assertEquals(2, quiz.finish(session.set.id).correct)
        session.questions.forEach { quiz.remove(it) }
        assertEquals(0, quiz.finish(session.set.id).total)
    }

    @Test fun duplicateSubmitIsIdempotent() = runBlocking<Unit> {
        demo().seed()
        val question = dao.allQuizQuestions().first()
        repeat(2) { quiz.answer(question, true, false, "ok", 900) }
        assertEquals("answers for one question",1,dao.allQuizAnswers().size)
    }
}

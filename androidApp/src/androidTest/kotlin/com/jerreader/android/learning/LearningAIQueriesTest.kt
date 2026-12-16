package com.jerreader.android.learning

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.LearningItemSourceEntity
import com.jerreader.android.data.ReadSentenceEntity
import com.jerreader.android.data.TranslationCacheEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 2.10.0 R3 第二批 queries on the real Room (the JVM tests run them on fakes): the unorganised sentences, the per-book cap
 * with a book that is null, the translation-cache backfill page and the size cap. Needs a device; run after the merge.
 */
class LearningAIQueriesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: JerreaderDatabase

    @Before fun setUp() { db = Room.inMemoryDatabaseBuilder(context, JerreaderDatabase::class.java).build() }
    @After fun tearDown() { db.close() }

    private fun sentence(n: Int, book: String?, last: Long) = ReadSentenceEntity(
        "id$n", "key$n", book, null, "book", "card", "s$n", "t", "ja", "zh-Hans", "p", null, null, null, null, last, last, 1, false, null
    )

    @Test fun sentenceQueriesTreatANullBookAsItsOwnGroup() = runBlocking<Unit> {
        val dao = db.learningAiDao()
        dao.insertSentencesIgnoringExisting((1..6).map { sentence(it, "b1", it.toLong()) } + sentence(7, null, 1) + sentence(8, null, 2))
        dao.insertItemSourceIgnoringExisting(LearningItemSourceEntity("x", "word|ja|a", "key1", "s1", "", 0))
        assertEquals(8, dao.unorganizedSentenceCount(null, Long.MAX_VALUE))
        assertEquals(6, dao.unorganizedSentenceCount("b1", Long.MAX_VALUE))
        // A null book in the organise queries means every book (as the count above): sentences 1, 2, 7 and 8 were first read before 3.
        assertEquals(4, dao.unorganizedSentences(null, 3, 10).size)
        assertEquals(2, dao.unorganizedSentences("b1", 3, 10).size)
        assertEquals(setOf("b1", null), dao.sentenceBookIds().toSet())
        assertEquals(2, dao.sentenceCountOfBook(null))
        assertEquals(listOf("key2", "key3", "key4"), dao.oldestUnreferencedSentenceKeys("b1", 3))
        assertEquals(listOf("key7"), dao.oldestUnreferencedSentenceKeys(null, 1))
        assertEquals(2, dao.markSentencesOrganized(listOf("key7", "key8"), 9))
        assertEquals(6, dao.unorganizedSentenceCount(null, Long.MAX_VALUE))
        assertEquals(1, dao.deleteSentencesByKeys(listOf("key2")))
        assertEquals(2, dao.deleteSentencesOfBook(null))
        assertEquals(5, dao.deleteAllSentences())
    }

    @Test fun theMaintenanceRunsAgainstTheRealTables() = runBlocking<Unit> {
        val cache = db.translationCacheDao()
        for (i in 1..5) cache.upsert(TranslationCacheEntity("k$i", "猫が好き$i。", "JAPANESE", "CHINESE_SIMPLIFIED", "ns|jerreader-direct-api-v2", "译$i", "p", i.toLong(), i.toLong()))
        cache.upsert(TranslationCacheEntity("e", "解説", "JAPANESE", "CHINESE_SIMPLIFIED", "ns|explain|guard-v2", "x", "p", 1, 1))
        val maintenance = ReadSentenceMaintenance(db.learningAiDao(), cache, db.learningDao(), links = db.sessionDao())
        assertEquals(5, maintenance.backfillFromTranslationCache(pageSize = 2))
        assertEquals(0, maintenance.backfillFromTranslationCache())
        assertTrue(db.learningAiDao().allSentences().all { it.origin == "backfill" && it.unknownOrigin })
        assertEquals(2, maintenance.trimToLimit(maxPerBook = 3))
        assertEquals(6, cache.count())
        assertEquals(listOf("e", "k1"), cache.oldestKeys(2))
        assertEquals(3, cache.deleteKeys(listOf("k1", "k2", "k3")))
        assertEquals(3, cache.count())
        val links = db.sessionDao()
        val key = db.learningAiDao().allSentences().first().sentenceKey
        links.save(com.jerreader.android.data.LearningLink("cache:k4:$key", key))
        links.save(com.jerreader.android.data.LearningLink("legacy:$key", "saved"))
        links.save(com.jerreader.android.data.LearningLink("returning:saved", key))
        links.save(com.jerreader.android.data.LearningLink("paused:saved", "progress"))
        val repo = com.jerreader.android.translation.TranslationCacheRepository(cache, database = db)
        assertEquals(3, repo.clear())
        assertEquals(null, links.value("cache:k4:$key"))
        assertEquals("saved", links.value("legacy:$key"))
        assertEquals(3, maintenance.clearAll())
        assertEquals(null, links.value("legacy:$key"))
        assertEquals(null, links.value("returning:saved"))
        assertEquals("progress", links.value("paused:saved"))
    }
}

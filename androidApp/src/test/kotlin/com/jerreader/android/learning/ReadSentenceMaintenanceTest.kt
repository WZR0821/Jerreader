package com.jerreader.android.learning

import com.jerreader.android.data.LearningItemSourceEntity
import com.jerreader.android.data.ReadSentenceEntity
import com.jerreader.android.data.TranslationCacheDao
import com.jerreader.android.data.TranslationCacheEntity
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.shared.learning.ReadSentenceRules
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** 旧译文缓存补进读过的句子、每本书 5000 条上限、清空 (2.10.0 第二批). */
class ReadSentenceMaintenanceTest {
    private val ai = FakeLearningAIDao()
    private val learning = FakeLearningDao()
    private val cacheRows = LinkedHashMap<String, TranslationCacheEntity>()
    private var ids = 0

    private val cacheDao: TranslationCacheDao = Proxy.newProxyInstance(
        TranslationCacheDao::class.java.classLoader, arrayOf(TranslationCacheDao::class.java)
    ) { _, method, args ->
        when (method.name) {
            "translationsAfter" -> cacheRows.values.filter { !it.serviceNamespace.contains("|explain|") && it.cacheKey > args[0] as String }
                .sortedBy { it.cacheKey }.take(args[1] as Int)
            "count" -> cacheRows.size
            "oldestKeys" -> cacheRows.values.sortedWith(compareBy({ it.lastAccessedAtEpochMillis }, { it.cacheKey })).take(args[0] as Int).map { it.cacheKey }
            "deleteKeys" -> (args[0] as List<*>).count { cacheRows.remove(it as String) != null }
            "clear" -> cacheRows.size.also { cacheRows.clear() }
            else -> error("Unexpected DAO call: ${method.name}")
        }
    } as TranslationCacheDao

    private val maintenance = ReadSentenceMaintenance(ai, cacheDao, learning.dao, clock = { 1L }, newId = { "n${++ids}" })

    private fun cache(key: String, text: String, ns: String = "x|jerreader-direct-api-v2", source: String = "JAPANESE", at: Long = 10) {
        cacheRows[key] = TranslationCacheEntity(key, text, source, "CHINESE_SIMPLIFIED", ns, "译：$text", "p", at, at + 1)
    }

    @Test fun theCacheBecomesSentencesAndKnownTextsGetTheirBook() = runBlocking<Unit> {
        cache("k1", "彼は走っている。"); cache("k2", "猫が好き。"); cache("k3", "解説", ns = "x|explain|guard-v2")
        cache("k4", "x", source = "AUTOMATIC")
        learning.encounters["e"] = WordEncounterEntity(
            "e", "ek", "w", "book-9", "那本书", "book", false, "彼は走っている。", null, """{"p":1}""", null, null, null, 1, 2, 1
        )
        assertEquals(2, maintenance.backfillFromTranslationCache(pageSize = 1))
        val rows = ai.sentences.values.associateBy { it.sourceText }
        val known = rows.getValue("彼は走っている。")
        assertEquals("book-9", known.bookId); assertEquals("那本书", known.bookTitle); assertFalse(known.unknownOrigin)
        assertEquals("backfill", known.origin); assertEquals("ja", known.sourceLanguage); assertEquals("zh-Hans", known.targetLanguage)
        assertEquals("""{"p":1}""", known.locatorJson)
        assertEquals("7f1b6524c821ef73e65cfd108c96da4cb80dfe4a680361360558d2cb5872863c", known.sentenceKey)
        assertFalse(known.sentenceKey == locatedSentenceKey("book-9", null, "彼は走っている。", "ja", "zh-Hans", """{"p":2}""", null))
        assertEquals(11L, known.lastReadAtEpochMillis)
        val unknown = rows.getValue("猫が好き。")
        assertNull(unknown.bookId); assertTrue(unknown.unknownOrigin)
        assertNull(rows["解説"]) // an explanation is not a read sentence
    }

    @Test fun existingOriginsDoNotProduceAnExtraUnknownCopy() = runBlocking<Unit> {
        listOf("a", "b", "a").forEachIndexed { index, book ->
            val text = if (index == 2) "漫画。" else "同じ文。"
            val base = sentence(index, book, 1L)
            ai.sentences[base.id] = base.copy(sourceText = text, translatedText = "译：$text",
                origin = if (index == 2) "page" else "card")
        }
        for (text in listOf("同じ文。", "漫画。", "別の文。")) cache(text, text)
        assertEquals(1, maintenance.backfillFromTranslationCache(pageSize = 1))
        val rows = ai.allSentences()
        assertEquals(4, rows.size)
        assertEquals("別の文。", rows.single { it.unknownOrigin }.sourceText)
        assertEquals(setOf("a", "b"), rows.filter { it.sourceText == "同じ文。" }.mapNotNull { it.bookId }.toSet())
        assertEquals("page", rows.single { it.sourceText == "漫画。" }.origin)
    }

    @Test fun runningTheBackfillAgainAddsNothing() = runBlocking<Unit> {
        cache("k1", "猫が好き。")
        assertEquals(1, maintenance.backfillFromTranslationCache())
        assertEquals(0, maintenance.backfillFromTranslationCache())
        assertEquals(1, ai.sentences.size)
    }

    private fun sentence(n: Int, book: String?, last: Long) = ReadSentenceEntity(
        "id$n", "key$n", book, null, "book", "card", "s$n", "t", "ja", "zh-Hans", "p", null, null, null, null, last, last, 1, false, null
    ).also { ai.sentences[it.id] = it }

    @Test fun deskPicksTheLatestCompleteCardForThisBookAndBreaksTiesByKey() = runBlocking<Unit> {
        sentence(1, "book", 1)
        sentence(3, "book", 2)
        val expected = sentence(2, "book", 2)
        sentence(4, "other", 3)
        ai.updateSentences(listOf(
            sentence(5, "book", 4).copy(origin = "page"),
            sentence(6, "book", 5).copy(providerIdentifier = "demo"),
            sentence(7, "book", 6).copy(translatedText = ""),
            sentence(8, "book", 7).copy(sourceText = "")
        ))
        assertEquals(expected, ai.deskLine("book").first())
        assertNull(ai.deskLine("missing").first())
    }

    @Test fun theCapRemovesTheOldestSentencesNothingRefersToPerBook() = runBlocking<Unit> {
        for (n in 1..6) sentence(n, "b1", last = n.toLong())
        sentence(7, "b2", 1); sentence(8, null, 1)
        ai.itemSources["x"] = LearningItemSourceEntity("x", "word|ja|a", "key1", "s1", "", 0) // the oldest is in use
        assertEquals(3, maintenance.trimToLimit(maxPerBook = 3))
        assertEquals(setOf("key1", "key5", "key6", "key7", "key8"), ai.sentences.values.map { it.sentenceKey }.toSet())
        assertEquals(0, maintenance.trimToLimit(maxPerBook = 3))
    }

    @Test fun clearingOneBookOrEverything() = runBlocking<Unit> {
        sentence(1, "b1", 1); sentence(2, "b2", 1); sentence(3, null, 1)
        for ((kind, key) in listOf("direct" to "key1", "direct" to "key2", "word" to "key1")) {
            ai.upsertFsrsState(FsrsRows.row(kind, key, com.jerreader.shared.review.Fsrs.newCard(10L), 0, 0, false, 10L))
        }
        assertEquals(1, maintenance.clearBook("b1"))
        assertEquals(setOf("direct|key2", "word|key1"), ai.fsrs.keys)
        assertEquals(2, ai.sentences.size)
        assertEquals(2, maintenance.clearAll())
        assertEquals(setOf("word|key1"), ai.fsrs.keys)
        assertTrue(ai.sentences.isEmpty())
    }
}

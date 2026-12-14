package com.jerreader.android.translation

import com.jerreader.android.data.TranslationCacheDao
import com.jerreader.android.data.TranslationCacheEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** 翻译缓存容量上限: the oldest by last use go first, down to 90% of the limit; 0 keeps everything; clearing empties it. */
class TranslationCacheTrimTest {
    private val rows = LinkedHashMap<String, TranslationCacheEntity>()
    private val dao: TranslationCacheDao = Proxy.newProxyInstance(
        TranslationCacheDao::class.java.classLoader, arrayOf(TranslationCacheDao::class.java)
    ) { _, method, args ->
        when (method.name) {
            "count" -> rows.size
            "oldestKeys" -> rows.values.sortedWith(compareBy({ it.lastAccessedAtEpochMillis }, { it.cacheKey })).take(args[0] as Int).map { it.cacheKey }
            "deleteKeys" -> (args[0] as List<*>).count { rows.remove(it as String) != null }
            "clear" -> rows.size.also { rows.clear() }
            else -> error("Unexpected DAO call: ${method.name}")
        }
    } as TranslationCacheDao
    private val repository = TranslationCacheRepository(dao)

    private fun fill(n: Int) = (1..n).forEach { i ->
        rows["k$i"] = TranslationCacheEntity("k$i", "t", "JAPANESE", "CHINESE_SIMPLIFIED", "ns", "x", "p", i.toLong(), i.toLong())
    }

    @Test fun overTheLimitTheOldestGoDownToNinetyPercent() = runBlocking<Unit> {
        fill(1_000)
        assertEquals(0, repository.trimToLimit(1_000)) // at the limit: nothing
        fill(1_050)
        assertEquals(1_050 - 900, repository.trimToLimit(1_000))
        assertEquals(900, repository.entryCount())
        assertTrue("k1" !in rows && "k1050" in rows)
    }

    @Test fun noLimitKeepsEverythingAndClearEmptiesTheTable() = runBlocking<Unit> {
        fill(50)
        assertEquals(0, repository.trimToLimit(0))
        assertEquals(50, repository.entryCount())
        assertEquals(50, repository.clear())
        assertEquals(0, repository.entryCount())
    }
}

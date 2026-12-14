package com.jerreader.android.learning

import com.jerreader.android.data.TranslationCacheDao
import com.jerreader.android.data.TranslationCacheEntity
import com.jerreader.android.translation.CachedTranslationService
import com.jerreader.android.translation.TranslationCacheRepository
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.ReadSentenceRules
import com.jerreader.shared.translation.AIAnswerSource
import com.jerreader.shared.translation.ReadingOrigin
import com.jerreader.shared.translation.StreamingTranslationService
import com.jerreader.shared.translation.TranslationRequest
import com.jerreader.shared.translation.TranslationResult
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.10.0 读过的句子: one row for each sentence shown, a second sighting counts, and the cache's service hands every reader translation here. */
class ReadSentenceRecorderTest {
    private val dao = FakeLearningAIDao()
    private var now = 1_000L
    private var ids = 0
    private val recorder = ReadSentenceRecorder(dao, clock = { now }, newId = { "s${++ids}" }, scope = CoroutineScope(Dispatchers.Unconfined))

    private fun input(
        origin: ReadingOrigin = ReadingOrigin("book-1", "书"),
        text: String = "彼は走っている。",
        translated: String = "他在跑。"
    ) = ReadSentenceInput(origin, text, translated, LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "mock")

    @Test fun aSentenceIsOneRowAndSeeingItAgainOnlyCounts() = runBlocking<Unit> {
        recorder.write(input())
        now = 5_000L
        // The same text with other spacing is the same sentence; the latest translation is kept.
        recorder.write(input(text = "彼は 走っている。", translated = "他正在跑。"))
        val row = dao.allSentences().single()
        assertEquals(2, row.seenCount)
        assertEquals(1_000L, row.firstReadAtEpochMillis)
        assertEquals(5_000L, row.lastReadAtEpochMillis)
        assertEquals("他正在跑。", row.translatedText)
        assertEquals("book", row.sourceKind)
        assertEquals("card", row.origin)
        assertEquals("ja", row.sourceLanguage)
        assertEquals("zh-Hans", row.targetLanguage)
        assertEquals(ReadSentenceRules.key("book-1", null, "彼は走っている。"), row.sentenceKey)
        assertNull(row.organizedAtEpochMillis)
        assertEquals(false, row.unknownOrigin)
    }

    @Test fun theSameTextInAnotherBookOrOnAnotherComicPageIsAnotherSentence() = runBlocking<Unit> {
        recorder.write(input())
        recorder.write(input(origin = ReadingOrigin("book-2", "别的书")))
        recorder.write(input(origin = ReadingOrigin("book-3", "漫画", ReadingOrigin.SOURCE_KIND_COMIC, ReadingOrigin.ORIGIN_PAGE, pageIndex = 4, regionJson = """{"x":0.1}""")))
        recorder.write(input(origin = ReadingOrigin("book-3", "漫画", ReadingOrigin.SOURCE_KIND_COMIC, ReadingOrigin.ORIGIN_PAGE, pageIndex = 5)))
        assertEquals(4, dao.allSentences().size)
        val comic = dao.allSentences().first { it.pageIndex == 4 }
        assertEquals("comic", comic.sourceKind)
        assertEquals("page", comic.origin)
        assertEquals("""{"x":0.1}""", comic.regionJson)
    }

    @Test fun nothingIsRecordedWithoutTextOrWithoutATranslation() = runBlocking<Unit> {
        recorder.write(input(text = "  \n "))
        recorder.write(input(translated = "   "))
        assertTrue(dao.allSentences().isEmpty())
    }

    private fun cacheDao(): TranslationCacheDao {
        val rows = HashMap<String, TranslationCacheEntity>()
        return Proxy.newProxyInstance(
            TranslationCacheDao::class.java.classLoader,
            arrayOf(TranslationCacheDao::class.java)
        ) { _, method, args ->
            when (method.name) {
                "cache" -> rows[args[0] as String]
                "upsert" -> { val value = args[0] as TranslationCacheEntity; rows[value.cacheKey] = value; Unit }
                "touch" -> Unit
                "delete" -> { rows.remove(args[0] as String); Unit }
                else -> error("Unexpected DAO call: ${method.name}")
            }
        } as TranslationCacheDao
    }

    private fun cachedService(delegateCalls: IntArray): CachedTranslationService {
        val delegate = object : StreamingTranslationService {
            override val identifier = "scripted"
            override suspend fun translate(request: TranslationRequest) = translateStreaming(request) {}
            override suspend fun translateStreaming(request: TranslationRequest, onPartial: (String) -> Unit): TranslationResult {
                delegateCalls[0]++
                return TranslationResult("他在跑。", LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "scripted")
            }
        }
        return CachedTranslationService(
            delegate = delegate,
            cache = TranslationCacheRepository(cacheDao()),
            translationNamespaceBase = { "test" },
            explanationNamespaceBase = { "test" },
            cachedAnswerSource = { _, _, _ -> AIAnswerSource("m", isAIModel = true) },
            readSentences = recorder
        )
    }

    @Test fun theCachedServiceRecordsAFreshAndACachedTranslationOfAReader() = runBlocking<Unit> {
        val calls = intArrayOf(0)
        val service = cachedService(calls)
        val request = TranslationRequest("彼は走っている。", LanguageCode.JAPANESE, reading = ReadingOrigin("book-1", "书"))
        assertEquals(false, service.translateStreaming(request) {}.isFromCache)
        assertEquals(true, service.translateStreaming(request) {}.isFromCache)
        assertEquals(1, calls[0])
        // One row, seen twice: the answer from the cache is a sighting too.
        assertEquals(2, dao.allSentences().single().seenCount)
        // The non-streaming path as well.
        service.translate(request)
        assertEquals(3, dao.allSentences().single().seenCount)
    }

    @Test fun aTranslationThatIsNotReadingIsNeverRecorded() = runBlocking<Unit> {
        val service = cachedService(intArrayOf(0))
        service.translateStreaming(TranslationRequest("彼は走っている。", LanguageCode.JAPANESE)) {}
        assertTrue(dao.allSentences().isEmpty())
    }
}

package com.jerreader.android.comic

import com.jerreader.shared.domain.LanguageCode
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 2.5.0 整页翻译: a page's translations are kept per page, language, service
 * and protocol, survive unreadable files, follow a remade book and are cleared
 * with it. The same cases as iOS `ComicPageTranslationStoreTests`.
 */
class ComicPageTranslationStoreTest {
    private lateinit var root: File
    private val book = "8F0B1C6E-2D7A-4C1B-9E3F-00000000A001"
    private val otherBook = "8F0B1C6E-2D7A-4C1B-9E3F-00000000A002"

    @Before
    fun setUp() {
        root = Files.createTempDirectory("comic-page-translations").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun store(nowMillis: Long = 1_800_000_000_000L) = ComicPageTranslationStore(root) { nowMillis }

    private fun key(
        page: String = "page-a",
        provider: String = "provider-1",
        target: LanguageCode = LanguageCode.CHINESE_SIMPLIFIED
    ) = ComicPageTranslationKey(pageFingerprint = page, targetLanguage = target, providerVersion = provider)

    private val bookDirectory: File
        get() = File(File(root, ComicPageTranslationStore.DIRECTORY_NAME), book.lowercase())

    private fun Map<String, ComicPageTranslationEntry>.texts(): Map<String, String> = mapValues { it.value.text }

    @Test
    fun blocksAreSavedPerPageAndReadBack() {
        val store = store()
        assertTrue(store.translations(key(), book).isEmpty())
        assertTrue(store.save(mapOf("b1" to "甲", "b2" to "乙"), "direct-ai-deepSeek", key(), book))
        assertTrue(store.save(mapOf("b2" to "乙乙", "b3" to "丙"), "mock", key(), book))
        val page = store.translations(key(), book)
        assertEquals(mapOf("b1" to "甲", "b2" to "乙乙", "b3" to "丙"), page.texts())
        assertEquals("direct-ai-deepSeek", page["b1"]?.source)
        assertEquals("mock", page["b3"]?.source)
        assertEquals(1_800_000_000_000L, page["b3"]?.savedAtMillis)
        // A fresh store reads the same from disk.
        assertEquals(page, store().translations(key(), book))
        assertTrue(bookDirectory.listFiles().orEmpty().none { it.name.endsWith(".part") })
    }

    @Test
    fun anotherServiceLanguageOrProtocolIsAnotherTranslation() {
        val store = store()
        store.save(mapOf("b1" to "甲"), "a", key(), book)
        assertTrue(store.translations(key(provider = "provider-2"), book).isEmpty())
        assertTrue(store.translations(key(target = LanguageCode.ENGLISH), book).isEmpty())
        val otherProtocol = ComicPageTranslationKey(
            pageFingerprint = "page-a",
            targetLanguage = LanguageCode.CHINESE_SIMPLIFIED,
            providerVersion = "provider-1",
            protocolVersion = "manga-page-v0"
        )
        assertTrue(store.translations(otherProtocol, book).isEmpty())
        assertTrue(store.translations(key("page-b"), book).isEmpty())
        assertTrue(store.translations(key(), otherBook).isEmpty())
    }

    @Test
    fun invalidatingABlockForgetsItInEveryTranslationOfThePageOnly() {
        val store = store()
        store.save(mapOf("b1" to "甲", "b2" to "乙"), "a", key(), book)
        store.save(mapOf("b1" to "A", "b2" to "B"), "b", key(provider = "provider-2", target = LanguageCode.ENGLISH), book)
        store.save(mapOf("b1" to "页二"), "a", key("page-b"), book)
        assertTrue(store.invalidate(setOf("b1"), "page-a", book))
        assertEquals(mapOf("b2" to "乙"), store.translations(key(), book).texts())
        assertEquals(
            mapOf("b2" to "B"),
            store.translations(key(provider = "provider-2", target = LanguageCode.ENGLISH), book).texts()
        )
        assertEquals(mapOf("b1" to "页二"), store.translations(key("page-b"), book).texts())
        // A page left without blocks leaves no file.
        store.invalidate(setOf("b1"), "page-b", book)
        assertEquals(2, bookDirectory.listFiles().orEmpty().size)
    }

    @Test
    fun anUnreadableFileIsSetAsideAndThePageStartsOver() {
        val store = store()
        store.save(mapOf("b1" to "甲"), "a", key(), book)
        val file = bookDirectory.listFiles().orEmpty().firstOrNull()
        assertNotNull(file)
        file!!.writeText("{ not json")
        assertTrue(store.translations(key(), book).isEmpty())
        val copy = File(file.path + ".corrupt")
        assertTrue(copy.exists())
        assertEquals("{ not json", copy.readText())
        assertTrue(store.save(mapOf("b2" to "乙"), "a", key(), book))
        assertEquals(mapOf("b2" to "乙"), store.translations(key(), book).texts())
    }

    @Test
    fun aBookIsClearedAndItsSizeCounted() {
        val store = store()
        assertEquals(0L, store.byteCount(book))
        store.save(mapOf("b1" to "甲"), "a", key(), book)
        store.save(mapOf("b1" to "乙"), "a", key("page-b"), book)
        store.save(mapOf("b1" to "丙"), "a", key(), otherBook)
        assertTrue(store.byteCount(book) > 100)
        store.removeBook(book)
        assertEquals(0L, store.byteCount(book))
        assertTrue(store.translations(key(), book).isEmpty())
        assertEquals(mapOf("b1" to "丙"), store.translations(key(), otherBook).texts())
    }

    @Test
    fun movingABookCarriesItsPagesAndTheTargetWinsAClash() {
        val store = store()
        store.save(mapOf("b1" to "旧甲", "b2" to "旧乙"), "a", key(), book)
        store.save(mapOf("b9" to "页二"), "a", key("page-b"), book)
        // Nothing at the target yet: the whole folder moves.
        assertTrue(store.move(book, otherBook))
        assertEquals(mapOf("b1" to "旧甲", "b2" to "旧乙"), store.translations(key(), otherBook).texts())
        assertEquals(0L, store.byteCount(book))

        // Both have the page: the target's blocks win, the rest join them.
        store.save(mapOf("b1" to "新甲"), "a", key(), book)
        store.save(mapOf("b7" to "页三"), "a", key("page-c"), book)
        assertTrue(store.move(book, otherBook))
        assertEquals(mapOf("b1" to "旧甲", "b2" to "旧乙"), store.translations(key(), otherBook).texts())
        assertEquals(mapOf("b7" to "页三"), store.translations(key("page-c"), otherBook).texts())
        assertEquals(mapOf("b9" to "页二"), store.translations(key("page-b"), otherBook).texts())
        assertFalse(bookDirectory.exists())
        assertTrue("moving a book with nothing saved does nothing", store.move(book, otherBook))
    }

    @Test
    fun aBlockKeyFollowsItsPlaceAndCorrectedText() {
        val bounds = ComicUnitRect(0.123, 0.456, 0.2, 0.05)
        val key = ComicPageBlockKey.make(bounds, "おい、\n待てよ！")
        assertTrue(key, key.startsWith("12,46,20,5#"))
        assertEquals(key, ComicPageBlockKey.make(bounds.copy(x = 0.124), "おい、待てよ！"))
        assertNotEquals(key, ComicPageBlockKey.make(bounds, "おい、待ってよ！"))
        assertNotEquals(key, ComicPageBlockKey.make(bounds.copy(x = 0.143), "おい、待てよ！"))
    }

    @Test
    fun savingFromManyThreadsAtOnceKeepsEveryBlock() {
        val store = store()
        val page = key()
        val threads = (0 until 40).map { index ->
            Thread { store.save(mapOf("b$index" to "译$index"), "a", page, book) }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(40, store.translations(page, book).size)
    }
}

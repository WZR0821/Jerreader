package com.jerreader.android.backup

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jerreader.android.data.BookEntity
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.SOURCE_COMIC
import com.jerreader.android.data.WordEncounterEntity
import com.jerreader.android.learning.EncounterInput
import com.jerreader.android.learning.LearningMediaStore
import com.jerreader.android.learning.LearningRecordRepository
import com.jerreader.android.learning.WordReviewCodec
import com.jerreader.android.library.ImmutablePublicationStore
import com.jerreader.android.library.PublicationIntegrity
import com.jerreader.android.settings.AndroidAppSettingsStore
import com.jerreader.android.translation.AndroidTranslationSettingsStore
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.learning.MARK_KNOWN
import com.jerreader.shared.learning.ReviewGrade
import com.jerreader.shared.learning.WordEncounterRules
import com.jerreader.shared.learning.WordReviewState
import com.jerreader.shared.lexical.WordExplanation
import com.jerreader.shared.library.LibraryBackupPolicy
import com.jerreader.shared.library.LibraryBackupScope
import com.jerreader.shared.translation.TranslationResult
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 2.7.0 spec 2.6: where a word was met, the pictures of those places and the
 * review state of saved sentences travel in the backup, follow their books to
 * the ids the books have after a restore, and old archives restore as before.
 */
class LearningBackupRoundTripTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var policyStore: BackupPolicyStore
    private lateinit var originalPolicy: LibraryBackupPolicy
    private lateinit var root: File
    private lateinit var publicationStore: ImmutablePublicationStore
    private val databases = mutableListOf<JerreaderDatabase>()
    private val archives = mutableListOf<File>()
    private val crop = ByteArray(2048) { (it * 7).toByte() }

    @Before fun setUp() {
        policyStore = BackupPolicyStore(context)
        originalPolicy = policyStore.policy.value
        root = File(context.cacheDir, "learning-backup-test-${System.nanoTime()}").apply { mkdirs() }
        publicationStore = ImmutablePublicationStore(context, File(root, "publications"))
    }

    @After fun tearDown() {
        policyStore.update { originalPolicy }
        databases.forEach { it.close() }
        archives.forEach { it.delete() }
        root.walkBottomUp().forEach { it.setWritable(true) }
        root.deleteRecursively()
    }

    private class Side(val database: JerreaderDatabase, val media: LearningMediaStore, val repository: LearningRecordRepository,
                       val service: LibraryBackupService)

    private fun side(name: String): Side {
        val database = Room.inMemoryDatabaseBuilder(context, JerreaderDatabase::class.java).allowMainThreadQueries().build()
        databases.add(database)
        val media = LearningMediaStore(File(root, "media-$name"))
        val repository = LearningRecordRepository(database.learningDao(), media = media)
        val service = LibraryBackupService(
            context = context, database = database, publicationStore = publicationStore,
            appSettings = AndroidAppSettingsStore(context), translationSettings = AndroidTranslationSettingsStore(context),
            directoryStore = BackupDirectoryStore(context), policyStore = policyStore, learningMedia = media
        )
        return Side(database, media, repository, service)
    }

    private fun word(surface: String, sentence: String?) = WordExplanation(surface, surface, "よみ", LanguageCode.JAPANESE,
        "名词", listOf("意思"), sentenceContext = sentence, providerIdentifier = "mock-offline")

    @Test fun placesCropsAndSentenceReviewsSurviveABackupAndARestore() = runBlocking {
        val source = side("source")
        val key = LearningRecordRepository.wordKey(word("食べる", null))
        source.repository.recordLookup(word("食べる", "パンを食べる。"), "book-1", "小说", favorite = true,
            encounter = EncounterInput("book-1", "小说", "パンを食べる。", "吃面包", locatorJson = """{"href":"c1.xhtml"}""", surface = "食べる"))
        val cropName = source.media.write(crop)
        val comic = source.repository.recordEncounter(key, EncounterInput("comic-1", "漫画", "食べる？", "吃吗？",
            sourceKind = SOURCE_COMIC, isSoundEffect = true, surface = "食べる", pageIndex = 4,
            regionJson = """{"x":0.12,"y":0.3,"w":0.1,"h":0.25}""", cropFileName = cropName, locatorJson = """{"page":4}"""))
        source.repository.setMark(key, MARK_KNOWN)
        val favoriteCrop = source.media.write(crop.reversedArray())
        val result = TranslationResult("你好", LanguageCode.JAPANESE, LanguageCode.CHINESE_SIMPLIFIED, "mock")
        val favoriteKey = source.repository.saveTranslationFavorite("こんにちは", result, "comic-1", "漫画", """{"page":2}""",
            sourceKind = SOURCE_COMIC, pageIndex = 2, regionJson = """{"x":0.1,"y":0.1,"w":0.2,"h":0.2}""", cropFileName = favoriteCrop)
        val graded = source.repository.gradeFavorite(favoriteKey, ReviewGrade.KNOWN, 1_000)!!

        val archive = File(root, "learning.jerbackup.zip").also { archives.add(it) }
        archive.outputStream().use { source.service.writeArchiveTo(it, setOf(LibraryBackupScope.LEARNING), 5_000) }

        val target = side("target")
        val first = target.service.restore(Uri.fromFile(archive))
        assertEquals(2, first.encounters)
        assertEquals(1, first.translationFavorites)
        // A second restore of the same archive adds nothing and counts nothing twice.
        target.service.restore(Uri.fromFile(archive))

        val encounters = target.repository.encounters(key).associateBy { it.id }
        assertEquals(2, encounters.size)
        val restoredComic = encounters.getValue(comic.id)
        assertEquals(comic, restoredComic)
        assertEquals(1, restoredComic.seenCount)
        assertArrayEquals(crop, target.media.read(restoredComic.cropFileName))
        val book = encounters.values.single { it.sourceKind == "book" }
        assertEquals("パンを食べる。", book.sentence)
        assertEquals("吃面包", book.translation)
        assertEquals("食べる", book.surface)
        assertNull(book.cropFileName)

        val favorite = target.database.learningDao().translationFavorite(favoriteKey)!!
        assertEquals(SOURCE_COMIC, favorite.sourceKind)
        assertEquals(2, favorite.pageIndex)
        assertEquals("""{"x":0.1,"y":0.1,"w":0.2,"h":0.2}""", favorite.regionJson)
        assertEquals(graded, WordReviewCodec.decode(favorite.reviewJson))
        assertArrayEquals(crop.reversedArray(), target.media.read(favorite.cropFileName))
        assertEquals(MARK_KNOWN, WordReviewCodec.decode(target.database.learningDao().word(key)!!.reviewJson).mark)
    }

    @Test fun placesFollowTheirBookToTheIdItHasHereAndMergeWithWhatIsThere() = runBlocking {
        val target = side("target")
        val bytes = "the same comic".toByteArray()
        val fingerprint = digest(bytes)
        val local = publicationStore.resolvePublication("local.cbz").apply { parentFile!!.mkdirs(); writeBytes(bytes); setReadOnly() }
        val localBook = BookEntity(id = "local-id", title = "漫画", author = null, language = "ja", publicationFileName = "local.cbz",
            coverFileName = null, fingerprint = fingerprint, fileSize = local.length(), publicationLastModified = local.lastModified(),
            importedAtEpochMillis = 1, lastOpenedAtEpochMillis = null, locatorJson = null, preferencesJson = null, sourceFormat = "comic")
        target.database.bookDao().insertIgnoringExisting(listOf(localBook))
        val key = "ja|食べる"
        target.repository.recordLookup(word("食べる", "x"), "local-id", "漫画", favorite = true)
        target.repository.recordEncounter(key, EncounterInput("local-id", "漫画", "食べる？", null, pageIndex = 1, sourceKind = SOURCE_COMIC))
        target.repository.recordEncounter(key, EncounterInput("local-id", "漫画", "食べる？", null, pageIndex = 1, sourceKind = SOURCE_COMIC))
        val archivedKey = WordEncounterRules.key(key, "archived-id", 1, "食べる？")
        val cropName = "12345678-1234-1234-1234-123456789012.jpg"
        val learning = JSONObject()
            .put("words", JSONArray().put(JSONObject().put("lookupKey", key).put("surfaceForm", "食べる").put("language", "ja")
                .put("definitionsText", "吃").put("providerIdentifier", "p").put("sourceBookId", "archived-id").put("isFavorite", true)))
            .put("encounters", JSONArray()
                .put(encounterJson("e-merge", archivedKey, key, "archived-id", 1, "食べる？", 3, 10, 50, cropName))
                .put(encounterJson("e-new", WordEncounterRules.key(key, "archived-id", 2, "別の頁"), key, "archived-id", 2, "別の頁", 1, 20, 20, null)))
            .put("favorites", JSONArray().put(JSONObject().put("favoriteKey", "fav").put("sourceText", "原").put("translatedText", "译")
                .put("sourceLanguage", "ja").put("targetLanguage", "zh").put("providerIdentifier", "p").put("bookId", "archived-id")))
        val archive = writeEntries(listOf(
            "manifest.json" to manifest(),
            "library/books.json" to JSONObject().put("books", JSONArray().put(JSONObject().put("id", "archived-id").put("title", "漫画")
                .put("publicationFileName", "arch.cbz").put("fingerprint", fingerprint).put("sourceFingerprint", fingerprint)
                .put("fileSize", bytes.size.toLong()).put("publicationLastModified", 1_700_000_000_000).put("sourceFormat", "comic"))).toString().toByteArray(),
            "library/publications/arch.cbz" to bytes,
            "learning/records.json" to learning.toString().toByteArray(),
            "learning/media/$cropName" to crop
        ))

        target.service.restore(Uri.fromFile(archive))

        val all = target.repository.encounters(key)
        assertEquals(2, all.size)
        assertTrue(all.all { it.bookId == "local-id" })
        val merged = all.single { it.pageIndex == 1 }
        assertEquals(5, merged.seenCount)
        assertEquals(10L, merged.firstSeenAtEpochMillis)
        assertTrue(merged.lastSeenAtEpochMillis >= 50)
        assertEquals(WordEncounterRules.key(key, "local-id", 1, "食べる？"), merged.encounterKey)
        assertEquals(cropName, merged.cropFileName)
        assertArrayEquals(crop, target.media.read(cropName))
        assertEquals("local-id", target.database.learningDao().translationFavorite("fav")!!.bookId)
        assertEquals("local-id", target.database.learningDao().word(key)!!.sourceBookId)
    }

    @Test fun anArchiveFromBefore270RestoresAsItWas() = runBlocking {
        val target = side("target")
        val learning = JSONObject()
            .put("words", JSONArray().put(JSONObject().put("lookupKey", "ja|書く").put("surfaceForm", "書く").put("language", "ja")
                .put("definitionsText", "写").put("providerIdentifier", "p").put("isFavorite", true).put("reviewJson", """{"step":1,"dueAt":5,"paused":false,"answers":[]}""")))
            .put("favorites", JSONArray().put(JSONObject().put("favoriteKey", "old").put("sourceText", "原").put("translatedText", "译")
                .put("sourceLanguage", "ja").put("targetLanguage", "zh").put("providerIdentifier", "p").put("bookId", "b").put("practiceJson", "{}")))
        val archive = writeEntries(listOf("manifest.json" to manifest(), "learning/records.json" to learning.toString().toByteArray()))

        val result = target.service.restore(Uri.fromFile(archive))

        assertEquals(1, result.words)
        assertEquals(0, result.encounters)
        val favorite = target.database.learningDao().translationFavorite("old")!!
        assertEquals("book", favorite.sourceKind)
        assertNull(favorite.reviewJson)
        assertNull(favorite.cropFileName)
        assertEquals("{}", favorite.practiceJson)
        assertEquals(WordReviewState(step = 1, dueAt = 5), WordReviewCodec.decode(target.database.learningDao().word("ja|書く")!!.reviewJson))
        assertNotNull(target.database.learningDao().word("ja|書く"))
    }

    private fun encounterJson(id: String, key: String, lookupKey: String, book: String, page: Int, sentence: String,
                              seen: Int, first: Long, last: Long, crop: String?) = JSONObject()
        .put("id", id).put("encounterKey", key).put("lookupKey", lookupKey).put("bookId", book).put("bookTitle", "漫画")
        .put("sourceKind", "comic").put("isSoundEffect", false).put("sentence", sentence).put("pageIndex", page)
        .put("regionJson", """{"x":0,"y":0,"w":1,"h":1}""").put("cropFileName", crop)
        .put("firstSeenAtEpochMillis", first).put("lastSeenAtEpochMillis", last).put("seenCount", seen)

    private fun manifest(): ByteArray = JSONObject().put("format", "jerreader.backup").put("formatVersion", 1)
        .put("createdAt", 100).put("scopes", JSONArray(listOf("LIBRARY", "LEARNING"))).toString().toByteArray()

    private fun digest(bytes: ByteArray): String {
        val file = File.createTempFile("learning-digest-", ".bin", context.cacheDir)
        return try { file.writeBytes(bytes); PublicationIntegrity.capture(file).sha256 } finally { file.delete() }
    }

    private fun writeEntries(entries: List<Pair<String, ByteArray>>): File {
        val file = File.createTempFile("learning-backup-", ".jerbackup.zip", context.cacheDir)
        archives.add(file)
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            entries.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
        }
        return file
    }
}

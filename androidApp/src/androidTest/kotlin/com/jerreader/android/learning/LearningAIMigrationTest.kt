package com.jerreader.android.learning

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.data.FsrsStateEntity
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.LearningItemEntity
import com.jerreader.android.data.LearningTaskEntity
import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.translation.ReadingOrigin
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Room 9 to 12 (2.10.0 R3 地基): a database built from the exported 9.json, holding a word, a saved translation
 * and a word's encounter, is opened by the real database class with the migrations 9→10, 10→11 and 11→12.
 * Opening checks the schema against the entities (Room refuses a mismatch), then the old rows are read again
 * and the nine new tables are written and read: a read sentence counts a second sighting, an item and its unique
 * key, an FSRS state, a task and its dedupe key. Needs a device; run after the merge into the main tree.
 */
class LearningAIMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "migration-9-12-test.db"

    @Before fun setUp() { context.deleteDatabase(name) }
    @After fun tearDown() { context.deleteDatabase(name) }

    private fun createVersion9(version: Int = 9) {
        val schema = InstrumentationRegistry.getInstrumentation().context.assets
            .open("com.jerreader.android.data.JerreaderDatabase/$version.json").bufferedReader().use { JSONObject(it.readText()) }
            .getJSONObject("database")
        val db = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null)
        try {
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices")
                for (j in 0 until (indices?.length() ?: 0)) {
                    db.execSQL(indices!!.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.execSQL(
                "INSERT INTO word_lookup_records (lookupKey, surfaceForm, language, definitionsText, providerIdentifier, " +
                    "lookupCount, createdAtEpochMillis, lastLookedUpAtEpochMillis, isFavorite, isInHistory, sentenceContext, sourceBookId) " +
                    "VALUES ('ja|食べる', '食べる', 'ja', '吃', 'mock', 3, 10, 20, 1, 1, 'パンを食べる。', 'book-1')"
            )
            db.execSQL(
                "INSERT INTO translation_favorites (favoriteKey, sourceText, translatedText, sourceLanguage, targetLanguage, " +
                    "providerIdentifier, bookId, createdAtEpochMillis, updatedAtEpochMillis, practiceJson) " +
                    "VALUES ('fav-1', '原文', '译文', 'ja', 'zh-Hans', 'mock', 'book-1', 5, 6, '{\"p\":1}')"
            )
            db.version = version
        } finally {
            db.close()
        }
    }

    @Test fun version12SnapshotCanBeRestoredAfterMigration() = runBlocking {
        createVersion9(12)
        val file = context.getDatabasePath(name)
        val bytes = file.readBytes()
        val snapshot = java.io.File(context.cacheDir, "immutable-" + java.util.UUID.randomUUID())
        snapshot.writeBytes(bytes)
        check(snapshot.setReadOnly())
        try {
            val database = Room.databaseBuilder(context, JerreaderDatabase::class.java, name)
                .addMigrations(JerreaderDatabase.MIGRATION_12_13, JerreaderDatabase.MIGRATION_13_14).allowMainThreadQueries().build()
            try {
                assertEquals(3, database.learningDao().word("ja|食べる")!!.lookupCount)
                val dao = database.sessionDao()
                dao.remember(com.jerreader.android.data.LearningReceipt("event", 3))
                dao.remember(com.jerreader.android.data.LearningReceipt("event", 3))
                assertEquals(3, dao.receipt("event")!!.applied)
                assertEquals(14, database.openHelper.readableDatabase.version)
            } finally { database.close() }
            context.deleteDatabase(name)
            snapshot.copyTo(file)
            android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { old ->
                assertEquals(12, old.version)
                old.rawQuery("SELECT lookupCount FROM word_lookup_records", null).use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals(3, c.getInt(0))
                }
            }
            org.junit.Assert.assertArrayEquals(bytes, snapshot.readBytes())
        } finally { snapshot.delete() }
    }

    @Test fun version9RowsSurviveAndTheNineNewTablesWork() = runBlocking {
        createVersion9()
        val database = Room.databaseBuilder(context, JerreaderDatabase::class.java, name)
            .addMigrations(JerreaderDatabase.MIGRATION_9_10, JerreaderDatabase.MIGRATION_10_11, JerreaderDatabase.MIGRATION_11_12, JerreaderDatabase.MIGRATION_12_13, JerreaderDatabase.MIGRATION_13_14)
            .allowMainThreadQueries().build()
        try {
            // What was there before is still there.
            val word = database.learningDao().word("ja|食べる")!!
            assertEquals(3, word.lookupCount)
            assertEquals("パンを食べる。", word.sentenceContext)
            assertEquals("""{"p":1}""", database.learningDao().translationFavorite("fav-1")!!.practiceJson)

            val dao = database.learningAiDao()
            assertTrue(dao.allSentences().isEmpty())

            // 读过的句子: written through the recorder, the second sighting only counts.
            var clock = 1_000L
            val recorder = ReadSentenceRecorder(dao, clock = { clock })
            val input = ReadSentenceInput(
                origin = ReadingOrigin("book-1", "书", locatorJson = """{"href":"a.xhtml"}"""),
                sourceText = "彼は  走っている。", translatedText = "他在跑。",
                sourceLanguage = LanguageCode.JAPANESE, targetLanguage = LanguageCode.CHINESE_SIMPLIFIED,
                providerIdentifier = "mock"
            )
            recorder.write(input)
            clock = 2_000L
            recorder.write(input.copy(translatedText = "他正在跑。"))
            val sentence = dao.allSentences().single()
            assertEquals(2, sentence.seenCount)
            assertEquals(1_000L, sentence.firstReadAtEpochMillis)
            assertEquals(2_000L, sentence.lastReadAtEpochMillis)
            assertEquals("彼は 走っている。", sentence.sourceText)
            assertEquals("他正在跑。", sentence.translatedText)
            assertEquals("ja", sentence.sourceLanguage)
            assertEquals("zh-Hans", sentence.targetLanguage)

            // 整理结果: the unique item key refuses a second row.
            val item = LearningItemEntity(
                "i1", "word|ja|走る", "word", "ja", "走る", "走って", "はしる", "跑", "N5", "list",
                dictConfirmed = true, isHomograph = false, status = "suggested", lookupKey = null, grammarNoteIdsJson = null,
                sourceCount = 1, createdAtEpochMillis = 1, updatedAtEpochMillis = 1
            )
            assertEquals(listOf(true), dao.insertItemsIgnoringExisting(listOf(item)).map { it >= 0 })
            assertEquals(listOf(false), dao.insertItemsIgnoringExisting(listOf(item.copy(id = "i2"))).map { it >= 0 })

            // FSRS state and the task queue.
            dao.upsertFsrsState(FsrsStateEntity("word|ja|食べる", "word", "ja|食べる", "learning", 0, null, null, 3_000L, null, 0, 0, false, 1L))
            assertNotNull(dao.fsrsState("word|ja|食べる"))
            // 语法点 (2.10.0 R3, itemKind `grammar`, added only): a state under its own kind, next to the word's.
            dao.upsertFsrsState(FsrsStateEntity("grammar|grammar|ja|〜にもかかわらず", "grammar", "grammar|ja|〜にもかかわらず", "learning", 0, null, null, 4_000L, null, 0, 0, false, 1L))
            assertEquals("grammar", dao.fsrsState("grammar|grammar|ja|〜にもかかわらず")!!.itemKind)
            assertEquals("word", dao.fsrsState("word|ja|食べる")!!.itemKind)
            val task = LearningTaskEntity("t1", "organize", "organize|2026-12-10", "{}", true, "queued", 0, null, 1L, 1L, null, null)
            assertTrue(dao.insertTaskIgnoringExisting(task) >= 0L)
            assertEquals(-1L, dao.insertTaskIgnoringExisting(task.copy(id = "t2")))
            assertEquals(listOf("t1"), dao.allTasks().map { it.id })
        } finally {
            database.close()
        }
    }
}

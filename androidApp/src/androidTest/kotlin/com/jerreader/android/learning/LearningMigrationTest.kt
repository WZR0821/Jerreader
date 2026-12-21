package com.jerreader.android.learning

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.data.WordEncounterEntity
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Room 9 to 10 (2.7.0): a database built from the exported 9.json, holding a word and a saved
 * translation, is opened by the real database class with only [JerreaderDatabase.MIGRATION_9_10]
 * (2.9.0: and [JerreaderDatabase.MIGRATION_10_11] after it; that step adds the usage tables alone,
 * `AIUsageMigrationTest`; 2.10.0: and [JerreaderDatabase.MIGRATION_11_12], the database being at 12 now, `LearningAIMigrationTest`).
 * Opening checks the schema against the entities (Room refuses a mismatch), then the old rows are
 * read through the DAO and the new table is written and read.
 */
class LearningMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "migration-9-10-test.db"

    @Before fun setUp() { context.deleteDatabase(name) }
    @After fun tearDown() { context.deleteDatabase(name) }

    private fun createVersion9() {
        val schema = InstrumentationRegistry.getInstrumentation().context.assets
            .open("com.jerreader.android.data.JerreaderDatabase/9.json").bufferedReader().use { JSONObject(it.readText()) }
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
            db.version = 9
        } finally {
            db.close()
        }
    }

    @Test fun version9RowsSurviveAndTheNewTableWorks() = runBlocking {
        createVersion9()
        val database = Room.databaseBuilder(context, JerreaderDatabase::class.java, name)
            .addMigrations(JerreaderDatabase.MIGRATION_9_10, JerreaderDatabase.MIGRATION_10_11, JerreaderDatabase.MIGRATION_11_12, JerreaderDatabase.MIGRATION_12_13, JerreaderDatabase.MIGRATION_13_14)
            .allowMainThreadQueries().build()
        try {
            val dao = database.learningDao()
            val word = dao.word("ja|食べる")!!
            assertEquals("パンを食べる。", word.sentenceContext)
            assertEquals(3, word.lookupCount)
            val favorite = dao.translationFavorite("fav-1")!!
            assertEquals("""{"p":1}""", favorite.practiceJson)
            // The new columns take their defaults.
            assertEquals("book", favorite.sourceKind)
            assertNull(favorite.reviewJson)
            assertNull(favorite.pageIndex)
            assertNull(favorite.regionJson)
            assertNull(favorite.cropFileName)
            assertTrue(dao.allEncounters().isEmpty())

            val encounter = WordEncounterEntity("e1", "key-1", "ja|食べる", "book-1", "书", "book", false, "パンを食べる。", "吃",
                null, null, null, null, 1, 2, 1, surface = "食べる")
            dao.upsertEncounter(encounter)
            assertEquals(encounter, dao.encounterByKey("key-1"))
            assertEquals(listOf(encounter), dao.encounters("ja|食べる"))
            assertEquals(listOf("ja|食べる"), dao.wordsBelongingToBook("book-1").map { it.lookupKey })
            // The unique key refuses a second row for the same place.
            val ignored = dao.insertEncountersIgnoringExisting(listOf(encounter.copy(id = "e2")))
            assertEquals(listOf(-1L), ignored)
            dao.updateFavoriteReview("fav-1", "{}")
            assertEquals("{}", dao.translationFavorite("fav-1")!!.reviewJson)
        } finally {
            database.close()
        }
    }
}

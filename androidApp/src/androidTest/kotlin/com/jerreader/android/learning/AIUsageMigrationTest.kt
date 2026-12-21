package com.jerreader.android.learning

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.jerreader.android.data.JerreaderDatabase
import com.jerreader.android.usage.AIUsageRecord
import com.jerreader.android.usage.AIUsageRepository
import com.jerreader.android.usage.AIUsageTarget
import com.jerreader.shared.translation.AIFeature
import com.jerreader.shared.translation.AIUsage
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Room 10 to 11 (2.9.0 AI 用量): a database built from the exported 10.json, holding a word, is
 * opened by the real database class with only [JerreaderDatabase.MIGRATION_10_11]. Opening checks
 * the schema against the entities (Room refuses a mismatch), then the old row is read again and
 * the two new tables are written and read through [AIUsageRepository]: a record adds to its day's
 * total and leaves one line, lines older than 30 days go and the totals stay.
 */
class AIUsageMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "migration-10-11-test.db"

    @Before fun setUp() { context.deleteDatabase(name) }
    @After fun tearDown() { context.deleteDatabase(name) }

    private fun createOldDatabase(version: Int = 10) {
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
                    "lookupCount, createdAtEpochMillis, lastLookedUpAtEpochMillis, isFavorite, isInHistory) " +
                    "VALUES ('ja|食べる', '食べる', 'ja', '吃', 'mock', 3, 10, 20, 1, 1)"
            )
            if (version == 13) {
                db.execSQL(
                    "INSERT INTO ai_usage_daily (day,providerId,providerName,model,feature,requests,failures," +
                        "estimatedRequests,inputTokens,cachedInputTokens,outputTokens,reasoningTokens) " +
                        "VALUES ('2026-12-08','p','Provider','m','translate',1,0,0,100,5,20,2)"
                )
            }
            db.version = version
        } finally {
            db.close()
        }
    }

    @Test fun version13KeepsLegacyTotalsAndAddsOnlyNewAccounting() = runBlocking {
        createOldDatabase(13)
        val database = Room.databaseBuilder(context, JerreaderDatabase::class.java, name)
            .addMigrations(JerreaderDatabase.MIGRATION_13_14).allowMainThreadQueries().build()
        try {
            val dao = database.aiUsageDao()
            assertEquals(14, database.openHelper.readableDatabase.version)
            assertTrue(dao.accountedDays("").single().counts == null)
            val repository = AIUsageRepository(database, zone = { ZoneId.of("UTC") })
            val time = java.time.Instant.parse("2026-12-08T12:00:00Z").toEpochMilli()
            repository.write(
                AIUsageRecord(time, AIUsageTarget("p", "Provider", "m"), AIFeature.TRANSLATE,
                    AIUsage(10, 3, providerTotalTokens = 100), estimated = false, success = false, cancelled = true)
            )
            val updated = dao.accountedDays("").single()
            assertEquals(110L, updated.row.inputTokens)
            assertEquals(23L, updated.row.outputTokens)
            assertEquals(87L, updated.counts?.unknownTokens)
            assertEquals(220L, repository.tokensOn(java.time.LocalDate.parse("2026-12-08")))
            assertEquals(1L, updated.counts?.cancelled)
            assertEquals(1, repository.pruneOldEvents(time + 31L * 86400000))
            assertEquals(1, dao.accountedDays("").size)
            database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM ai_usage_event_extra").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            repository.clear()
            assertTrue(dao.accountedDays("").isEmpty())
            assertTrue(dao.dayExtra("2026-12-08", "p", "m", "translate") == null)
            assertEquals(3, database.learningDao().word("ja|食べる")!!.lookupCount)
        } finally {
            database.close()
        }
    }

    @Test fun version10RowsSurviveAndTheUsageTablesWork() = runBlocking {
        createOldDatabase()
        val database = Room.databaseBuilder(context, JerreaderDatabase::class.java, name)
            .addMigrations(JerreaderDatabase.MIGRATION_10_11, JerreaderDatabase.MIGRATION_11_12, JerreaderDatabase.MIGRATION_12_13, JerreaderDatabase.MIGRATION_13_14).allowMainThreadQueries().build()
        try {
            assertEquals(3, database.learningDao().word("ja|食べる")!!.lookupCount)
            val utc = ZoneId.of("UTC")
            val repository = AIUsageRepository(database, zone = { utc })
            assertTrue(repository.daily("").isEmpty())
            assertTrue(repository.events().isEmpty())

            val target = AIUsageTarget("deepSeek", "DeepSeek", "deepseek-flash")
            // 2026-12-08 12:00 UTC, twice: one total of two requests, one of them failed and estimated.
            val noon = 1_796_731_200_000L
            repository.write(AIUsageRecord(noon, target, AIFeature.TRANSLATE, AIUsage(100, 20, 64, 5), estimated = false, success = true))
            repository.write(AIUsageRecord(noon + 1_000, target, AIFeature.TRANSLATE, AIUsage(40, 0), estimated = true, success = false))
            repository.write(AIUsageRecord(noon + 2_000, target, AIFeature.EXPLAIN, AIUsage(10, 10), estimated = false, success = true))

            val rows = repository.daily("").sortedBy { it.feature }
            assertEquals(listOf("explain", "translate"), rows.map { it.feature })
            val translate = rows.last()
            assertEquals("2026-12-08", translate.day)
            assertEquals(2L, translate.requests)
            assertEquals(1L, translate.failures)
            assertEquals(1L, translate.estimatedRequests)
            assertEquals(140L, translate.inputTokens)
            assertEquals(64L, translate.cachedInputTokens)
            assertEquals(20L, translate.outputTokens)
            assertEquals(5L, translate.reasoningTokens)
            assertEquals("DeepSeek", translate.providerName)
            assertEquals(3, repository.events().size)
            // A day before is not part of a range that starts at 2026-12-08.
            assertEquals(2, repository.daily("2026-12-08").size)
            assertTrue(repository.daily("2026-12-09").isEmpty())

            // 30 days later the lines are gone and the totals stay.
            val removed = repository.pruneOldEvents(nowMillis = noon + 31L * 24 * 60 * 60 * 1000)
            assertEquals(3, removed)
            assertTrue(repository.events().isEmpty())
            assertEquals(2, repository.daily("").size)

            repository.clear()
            assertTrue(repository.daily("").isEmpty())
        } finally {
            database.close()
        }
    }
}

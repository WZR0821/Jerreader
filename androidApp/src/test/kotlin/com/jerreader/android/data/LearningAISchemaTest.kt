package com.jerreader.android.data

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Room 12 (2.10.0 R3 地基), checked on the JVM against the schema Room exported at build time
 * (`schemas/.../12.json`): the migration's statements are exactly the ones Room expects for the nine new tables
 * and their indexes (Room refuses to open a database whose schema differs from its entities), and nothing that
 * 11.json had has changed ("只加表"). The migration itself runs on a device (`LearningAIMigrationTest`).
 */
class LearningAISchemaTest {
    private val newTables = listOf(
        "read_sentences", "learning_items", "learning_item_sources", "grammar_level_cache",
        "quiz_sets", "quiz_questions", "quiz_answers", "fsrs_states", "learning_tasks"
    )

    private fun schema(version: Int): JSONObject {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val file = File(dir, "schemas/com.jerreader.android.data.JerreaderDatabase/$version.json")
            val nested = File(dir, "androidApp/schemas/com.jerreader.android.data.JerreaderDatabase/$version.json")
            for (candidate in listOf(file, nested)) {
                if (candidate.isFile) return JSONObject(candidate.readText()).getJSONObject("database")
            }
            dir = dir.parentFile
        }
        error("$version.json was not found")
    }

    private fun statements(schema: JSONObject, only: (String) -> Boolean): List<String> {
        val out = mutableListOf<String>()
        val entities = schema.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val table = entity.getString("tableName")
            if (!only(table)) continue
            out += entity.getString("createSql").replace("\${TABLE_NAME}", table)
            val indices = entity.optJSONArray("indices")
            for (j in 0 until (indices?.length() ?: 0)) {
                out += indices!!.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table)
            }
        }
        return out
    }

    @Test fun theMigrationWritesTheStatementsRoomExpects() {
        val expected = statements(schema(12)) { it in newTables }
        assertEquals(newTables.size, expected.count { it.startsWith("CREATE TABLE") })
        assertEquals(expected.sorted(), JerreaderDatabase.MIGRATION_11_12_STATEMENTS.sorted())
    }

    @Test fun version13OnlyAddsReceiptsAndLinks() {
        fun tables(version: Int): Map<String, String> {
            val entities = schema(version).getJSONArray("entities")
            return (0 until entities.length()).associate {
                val table = entities.getJSONObject(it)
                table.getString("tableName") to table.toString()
            }
        }
        val old = tables(12)
        val current = tables(13)
        assertEquals(setOf("learning_links", "learning_receipts"), current.keys - old.keys)
        assertEquals(old, current.filterKeys { it in old })
    }

    @Test fun onlyTablesWereAdded() {
        val before = schema(11)
        val after = schema(12)
        assertEquals(12, after.getInt("version"))
        val old = statements(before) { true }
        val kept = statements(after) { it !in newTables }
        assertEquals(old.sorted(), kept.sorted())
        val oldTables = before.getJSONArray("entities").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("tableName") } }
        val newOnes = after.getJSONArray("entities").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("tableName") } } - oldTables.toSet()
        assertEquals(newTables.sorted(), newOnes.sorted())
        assertTrue(oldTables.isNotEmpty())
    }
}

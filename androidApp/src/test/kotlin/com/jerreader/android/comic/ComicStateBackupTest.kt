package com.jerreader.android.comic

import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 2.2.2: the comics' 改字, 误标 and directions in a backup — the record
 * format shared with iOS, its checks, and the merge on restore. The archive
 * round trip through Room is `backup.ComicStateBackupRestoreTest`.
 */
class ComicStateBackupTest {
    private lateinit var root: File
    private val balloon = ComicUnitRect(0.2, 0.3, 0.15, 0.2)
    private val caption = ComicUnitRect(0.6, 0.1, 0.3, 0.08)

    @Before
    fun setUp() {
        root = Files.createTempDirectory("comic-state-backup").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun recordsRoundTripWithTheFieldNamesIosWrites() {
        val state = ComicBookState(
            directionOverride = ComicReadingDirection.LEFT_TO_RIGHT,
            notText = mapOf(3 to listOf(caption)),
            corrections = mapOf(2 to listOf(ComicCorrection(balloon, "猫", recognized = "ねこ", updatedAtMillis = 1_700_000_000_123))),
            updatedAtMillis = 1_700_000_000_456
        )
        val text = ComicStateBackup.encode(
            listOf(ComicStateBackupRecord("book-a", "fp-a", sourceFingerprint = "src-a", title = "漫画", state = state)),
            exportedAtMillis = 42
        )
        val json = JSONObject(text)
        assertEquals(1, json.getInt("formatVersion"))
        val book = json.getJSONArray("books").getJSONObject(0)
        assertEquals(setOf("bookId", "fingerprint", "sourceFingerprint", "title", "state"), book.keys().asSequence().toSet())
        val correction = book.getJSONObject("state").getJSONObject("corrections").getJSONArray("2").getJSONObject(0)
        assertEquals(setOf("bounds", "text", "recognized", "updatedAtMillis"), correction.keys().asSequence().toSet())

        val decoded = ComicStateBackup.decode(text)
        assertTrue(decoded.skipped.isEmpty())
        assertEquals(state, decoded.records.single().state)
        assertEquals("src-a", decoded.records.single().sourceFingerprint)
    }

    @Test
    fun aRecordAsIosWritesItDecodes() {
        // JSONEncoder with sorted keys; iOS leaves sourceFingerprint out.
        val ios = """
            {"books":[{"bookId":"0f1e2d3c-0000-4000-8000-000000000001","fingerprint":"comic-fp",
              "state":{"corrections":{"2":[{"bounds":{"height":0.2,"width":0.15,"x":0.2,"y":0.3},
                "recognized":"ねこ","text":"猫","updatedAtMillis":1700000000123}]},
                "directionOverride":"comic-ltr","notText":{"3":[{"height":0.08,"width":0.3,"x":0.6,"y":0.1}]},
                "updatedAtMillis":1700000000456},
              "title":"漫画"}],"exportedAtMillis":42,"formatVersion":1}
        """.trimIndent()
        val record = ComicStateBackup.decode(ios).records.single()
        assertNull(record.sourceFingerprint)
        assertEquals("猫", record.state.correction(2, balloon))
        assertTrue(record.state.isNotText(3, caption))
        assertEquals(ComicReadingDirection.LEFT_TO_RIGHT, record.state.directionOverride)
        assertEquals(1_700_000_000_123, record.state.corrections[2]?.single()?.updatedAtMillis)
    }

    @Test
    fun decodeLeavesOutWhatCannotBeUsed() {
        val good = ComicBookState(notText = mapOf(0 to listOf(balloon))).toJson()
        val payload = JSONObject().put("formatVersion", 1).put("books", JSONArray()
            .put(JSONObject().put("bookId", "A-B").put("fingerprint", "fp").put("title", "好").put("state", good))
            .put(JSONObject().put("bookId", "c").put("fingerprint", "fp2").put("title", "坏位置")
                .put("state", JSONObject().put("notText", JSONObject().put("0", JSONArray().put(
                    JSONObject().put("x", 0.1).put("y", 0.1).put("width", -1.0).put("height", 0.2)
                )))))
            .put(JSONObject().put("bookId", "d").put("title", "缺指纹").put("state", good))
            .put(JSONObject().put("bookId", "e").put("fingerprint", "fp3").put("title", "坏页码")
                .put("state", JSONObject().put("corrections", JSONObject().put("第一页", JSONArray()))))
            .put("not an object")
        )
        val decoded = ComicStateBackup.decode(payload.toString())
        assertEquals(listOf("a-b"), decoded.records.map { it.bookId })
        assertEquals(4, decoded.skipped.size)

        val newer = ComicStateBackup.decode("""{"formatVersion":2,"books":[]}""")
        assertTrue(newer.records.isEmpty())
        assertEquals(listOf("漫画记录来自更新版本的 Jerreader"), newer.skipped)
        assertEquals(listOf("漫画记录无法读取"), ComicStateBackup.decode("[").skipped)
    }

    @Test
    fun mergeKeepsThisDevicesCorrectionUnlessTheBackupsIsProvablyNewer() {
        val local = ComicBookState(corrections = mapOf(0 to listOf(ComicCorrection(balloon, "猫", "ねこ", 200))))
        fun backup(text: String, time: Long?) =
            ComicBookState(corrections = mapOf(0 to listOf(ComicCorrection(balloon, text, "ねこ", time))))

        val (olderState, older) = local.mergingBackup(backup("ネコ", 100))
        assertEquals(1, older.keptLocal)
        assertEquals("猫", olderState.correction(0, balloon))
        assertFalse(older.changed)

        val (newerState, newer) = local.mergingBackup(backup("ネコ", 300))
        assertEquals(1, newer.tookBackup)
        assertEquals("ネコ", newerState.correction(0, balloon))

        val (undatedState, undated) = local.mergingBackup(backup("ネコ", null))
        assertEquals(1, undated.keptLocal)
        assertEquals("猫", undatedState.correction(0, balloon))

        val extra = backup("猫", 100).copy(
            notText = mapOf(2 to listOf(caption)),
            directionOverride = ComicReadingDirection.LEFT_TO_RIGHT
        )
        val (addedState, added) = local.mergingBackup(extra)
        assertEquals(2, added.added)
        assertTrue(addedState.isNotText(2, caption))
        assertEquals(ComicReadingDirection.LEFT_TO_RIGHT, addedState.directionOverride)
        assertFalse("Merging twice adds nothing", addedState.mergingBackup(extra).second.changed)
    }

    @Test
    fun restoreFindsBooksByContentNotByTitleAndRepeatsWithoutDuplicates() {
        val store = ComicBookStateStore(root)
        val first = ComicBookState(corrections = mapOf(0 to listOf(ComicCorrection(balloon, "甲", "x", 100))))
        val second = ComicBookState(corrections = mapOf(0 to listOf(ComicCorrection(balloon, "乙", "x", 100))))
        val decoded = ComicStateBackup.decode(
            ComicStateBackup.encode(
                listOf(
                    ComicStateBackupRecord("old-a", "fp-a", null, "同名", first),
                    ComicStateBackupRecord("old-b", "fp-b", null, "同名", second),
                    ComicStateBackupRecord("old-c", "fp-c", null, "不在书架", second),
                    ComicStateBackupRecord("old-d", "fp-wrong", null, "身份不符", second)
                ),
                exportedAtMillis = 1
            )
        )
        // The same content lives here under other IDs.
        val local = mapOf("fp-a" to "local-a", "fp-b" to "local-b", "fp-wrong" to "local-d")
        val archiveBooks = mapOf("old-a" to "fp-a", "old-b" to "fp-b", "old-d" to "fp-d")

        val report = ComicStateBackup.restore(decoded, archiveBooks, store) { local[it.fingerprint] }
        assertTrue(report.present)
        assertEquals(2, report.restoredBooks)
        assertEquals(2, report.skipped.size)
        assertNotNull(report.summary)
        val reopened = ComicBookStateStore(root)
        assertEquals("甲", reopened.state("local-a").correction(0, balloon))
        assertEquals("乙", reopened.state("local-b").correction(0, balloon))
        assertFalse(reopened.state("old-a").hasLearnedChanges)
        assertFalse(reopened.state("local-d").hasLearnedChanges)

        // The reader corrects one again here, later than the backup.
        assertTrue(
            ComicStateEditor("local-a", store, now = { 10_000 }).correct(0, balloon, recognized = "甲", text = "甲!").isSaved
        )
        val again = ComicStateBackup.restore(decoded, archiveBooks, store) { local[it.fingerprint] }
        assertEquals(0, again.restoredBooks)
        assertEquals(2, again.unchangedBooks)
        assertEquals(1, again.keptLocal)
        assertTrue(again.summary!!.contains("保留了本机的"))
        assertEquals(1, ComicBookStateStore(root).state("local-a").corrections[0]?.size)
        assertEquals("甲!", ComicBookStateStore(root).state("local-a").correction(0, balloon))
    }

    @Test
    fun aRestoreIntoAnUnreadableFileKeepsItsBytesAside() {
        val store = ComicBookStateStore(root)
        val file = File(root, "comic-state/local-a.json").apply { parentFile!!.mkdirs(); writeText("{oops") }
        val decoded = ComicStateBackup.decode(
            ComicStateBackup.encode(
                listOf(ComicStateBackupRecord("old-a", "fp-a", null, "漫画", ComicBookState(notText = mapOf(1 to listOf(caption))))),
                exportedAtMillis = 1
            )
        )
        val report = ComicStateBackup.restore(decoded, emptyMap(), store) { "local-a" }
        assertEquals(1, report.restoredBooks)
        assertEquals("{oops", File(file.path + ".corrupt").readText())
        assertTrue(ComicBookStateStore(root).state("local-a").isNotText(1, caption))
    }
}

package com.jerreader.shared.parity

import com.jerreader.shared.library.LibraryImportChoice
import com.jerreader.shared.library.LibraryImportRequest
import com.jerreader.shared.library.LibraryShelfKind
import com.jerreader.shared.library.LibraryShelfPolicy
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.json.JSONArray
import org.json.JSONObject

/**
 * 2.5.0 §3: the shelf's 书籍 / 漫画 sections, the import sheet's formats and
 * the file-name check, from shared/parity/library_shelf.json. iOS runs the
 * same file in `LibraryShelfParityTests` (JerreaderTests/LibraryTests.swift).
 */
class LibraryShelfParityTest {
    private val root = fixture("library_shelf.json")

    @Test
    fun sectionsFollowTheSourceFormat() {
        root.getJSONArray("shelfKinds").objects().forEach { case ->
            val sourceFormat = case.getString("sourceFormat")
            assertEquals(kind(case.getString("kind")), LibraryShelfKind.of(sourceFormat), "sourceFormat '$sourceFormat'")
        }
        root.getJSONArray("storage").objects().forEach { case ->
            val raw = if (case.isNull("raw")) null else case.getString("raw")
            assertEquals(kind(case.getString("kind")), LibraryShelfKind.fromStorage(raw), "stored '$raw'")
        }
    }

    @Test
    fun sectionCopyMatches() {
        val copy = root.getJSONObject("copy")
        for (shelf in LibraryShelfKind.entries) {
            val expected = copy.getJSONObject(shelf.storageValue)
            val actual = mapOf(
                "title" to shelf.title,
                "allItemsTitle" to shelf.allItemsTitle,
                "allFolderTitle" to shelf.allFolderTitle,
                "noMatchTitle" to shelf.noMatchTitle,
                "importTitle" to shelf.importTitle,
                "batchTitle" to shelf.batchTitle,
                "batchSelectionTitle" to shelf.batchSelectionTitle,
                "emptyTitle" to shelf.emptyTitle,
                "emptyMessage" to shelf.emptyMessage
            )
            assertEquals(expected.keys().asSequence().toSet(), actual.keys, "${shelf.storageValue}: the copy keys")
            actual.forEach { (key, value) ->
                assertEquals(expected.getString(key), value, "${shelf.storageValue}.$key")
            }
        }
    }

    @Test
    fun importChoicesAndTheFileNameCheckMatch() {
        val choices = root.getJSONObject("importChoices")
        for (shelf in LibraryShelfKind.entries) {
            val expected = choices.getJSONArray(shelf.storageValue).strings()
            assertEquals(expected, LibraryShelfPolicy.importChoices(shelf).map { it.id }, "${shelf.storageValue}: choices")
        }
        root.getJSONArray("importsAsComic").objects().forEach { case ->
            val shelf = kind(case.getString("shelf"))
            assertEquals(case.getBoolean("asComic"), LibraryShelfPolicy.importsAsComic(shelf), "${shelf.storageValue}: asComic")
            assertEquals(
                case.getBoolean("asComic"),
                LibraryImportRequest(shelf, LibraryImportChoice.ALL).asComic,
                "${shelf.storageValue}: request asComic"
            )
        }
        val checks = root.getJSONArray("fileChecks").objects()
        assertTrue(checks.size >= 20, "library_shelf.json should carry at least 20 file checks")
        checks.forEach { case ->
            val shelf = kind(case.getString("shelf"))
            val choice = checkNotNull(LibraryImportChoice.fromId(case.getString("choice"))) { case.getString("choice") }
            val fileName = case.getString("fileName")
            val name = "${shelf.storageValue}/${choice.id}/$fileName"
            val accepted = case.getBoolean("accepted")
            assertEquals(accepted, LibraryShelfPolicy.accepts(choice, shelf, fileName), "$name: accepted")
            if (!accepted) {
                assertEquals(case.getString("message"), LibraryShelfPolicy.wrongFileMessage(choice, shelf), "$name: message")
            }
        }
    }

    @Test
    fun formatFilterMatches() {
        root.getJSONArray("formatKeys").objects().forEach { case ->
            val key = LibraryShelfPolicy.formatKey(case.getString("sourceFormat"), case.getString("fileName"))
            assertEquals(case.getString("key"), key, "${case.getString("sourceFormat")} ${case.getString("fileName")}: key")
            assertEquals(case.getString("label"), LibraryShelfPolicy.formatLabel(key), "$key: label")
        }
        root.getJSONArray("formatOptions").objects().forEach { case ->
            val keys = case.getJSONArray("keys").strings()
            assertEquals(case.getJSONArray("options").strings(), LibraryShelfPolicy.formatOptions(keys), "options of $keys")
        }
    }

    @Test
    fun searchHintsLandingAndNoticesMatch() {
        root.getJSONArray("searchHints").objects().forEach { case ->
            val shelf = kind(case.getString("shelf"))
            assertEquals(
                case.optStringOrNull("hint"),
                LibraryShelfPolicy.searchHint(shelf, case.getInt("currentCount"), case.getInt("otherCount")),
                "hint on ${shelf.storageValue} ${case.getInt("currentCount")}/${case.getInt("otherCount")}"
            )
        }
        root.getJSONArray("importLanding").objects().forEach { case ->
            val shelf = kind(case.getString("shelf"))
            val fileName = case.getString("fileName")
            val imported = case.getString("importedSourceFormat")
            assertEquals(kind(case.getString("landsOn")), LibraryShelfKind.of(imported), "$fileName: lands on")
            assertEquals(
                case.optStringOrNull("notice"),
                LibraryShelfPolicy.importNotice(shelf, case.getBoolean("chosenAsComic"), fileName, imported),
                "$fileName from ${shelf.storageValue}: notice"
            )
        }
        root.getJSONArray("moveNotices").objects().forEach { case ->
            assertEquals(
                case.optStringOrNull("notice"),
                LibraryShelfPolicy.moveNotice(case.getString("from"), case.getString("to")),
                "${case.getString("from")} → ${case.getString("to")}"
            )
        }
    }

    private fun kind(value: String): LibraryShelfKind =
        checkNotNull(LibraryShelfKind.entries.firstOrNull { it.storageValue == value }) { "unknown shelf $value" }

    private fun JSONObject.optStringOrNull(name: String): String? = if (isNull(name)) null else getString(name)

    private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

    private fun JSONArray.strings(): List<String> = List(length()) { getString(it) }

    private fun fixture(name: String): JSONObject {
        // Gradle runs host tests from the module directory; walk up so the test
        // also finds the file when run from the repository root.
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            for (candidate in listOf(File(dir, "parity/$name"), File(dir, "shared/parity/$name"))) {
                if (candidate.isFile) return JSONObject(candidate.readText())
            }
            dir = dir.parentFile
        }
        error("parity fixture $name not found above ${File("").absolutePath}")
    }
}

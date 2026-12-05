package com.jerreader.android.comic

import org.json.JSONArray
import org.json.JSONObject

/** One book's learned state in a backup (2.2.2); iOS writes the same fields under the same entry name. */
data class ComicStateBackupRecord(
    /** The book's ID when it was exported, lowercased. */
    val bookId: String,
    /** The book's content fingerprint (`BookEntity.fingerprint`). */
    val fingerprint: String,
    val sourceFingerprint: String?,
    val title: String?,
    val state: ComicBookState
)

/** What restoring the comic records of a backup did (2.2.2), as iOS `ComicStateRestoreReport`. */
data class ComicStateRestoreReport(
    /** Whether the backup carried comic records at all. */
    val present: Boolean = false,
    val restoredBooks: Int = 0,
    val unchangedBooks: Int = 0,
    val keptLocal: Int = 0,
    val tookBackup: Int = 0,
    val keptBoth: Int = 0,
    /** Why records were left out, one line each. */
    val skipped: List<String> = emptyList()
) {
    /** A sentence for the restore message; null when there is nothing to say. */
    val summary: String?
        get() {
            val parts = listOfNotNull(
                restoredBooks.takeIf { it > 0 }?.let { "恢复了 $it 本漫画的原文修订与误标记录" },
                keptLocal.takeIf { it > 0 }?.let { "$it 处与本机不同，保留了本机的" },
                tookBackup.takeIf { it > 0 }?.let { "$it 处用了备份里较新的" },
                keptBoth.takeIf { it > 0 }?.let { "$it 处无法判断是否同一块，两边都保留" },
                skipped.size.takeIf { it > 0 }?.let { "跳过 $it 条无法使用的漫画记录" }
            )
            return if (parts.isEmpty()) null else parts.joinToString("，") + "。"
        }
}

/**
 * The optional `comic/state.json` entry of a backup (2.2.2): versioned on its
 * own, so a backup without it, or with one this build cannot read, still
 * restores everything else. The same layout as iOS `ComicStateBackup`.
 */
object ComicStateBackup {
    const val ENTRY = "comic/state.json"
    const val FORMAT_VERSION = 1
    const val MAX_BYTES = 32 * 1024 * 1024

    fun encode(records: List<ComicStateBackupRecord>, exportedAtMillis: Long): String = JSONObject()
        .put("formatVersion", FORMAT_VERSION)
        .put("exportedAtMillis", exportedAtMillis)
        .put("books", JSONArray(records.map { record ->
            JSONObject()
                .put("bookId", record.bookId)
                .put("fingerprint", record.fingerprint)
                .apply {
                    record.sourceFingerprint?.let { put("sourceFingerprint", it) }
                    record.title?.let { put("title", it) }
                }
                .put("state", record.state.toJson())
        }))
        .toString()

    data class Decoded(
        val records: List<ComicStateBackupRecord> = emptyList(),
        val skipped: List<String> = emptyList()
    )

    /** Never throws: what cannot be used becomes a line in `skipped`. */
    fun decode(text: String): Decoded {
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?: return Decoded(skipped = listOf("漫画记录无法读取"))
        val version = root.opt("formatVersion") as? Int
            ?: return Decoded(skipped = listOf("漫画记录版本无效"))
        if (version < 1) return Decoded(skipped = listOf("漫画记录版本无效"))
        if (version > FORMAT_VERSION) return Decoded(skipped = listOf("漫画记录来自更新版本的 Jerreader"))
        val books = root.optJSONArray("books") ?: return Decoded(skipped = listOf("漫画记录无法读取"))
        val records = mutableListOf<ComicStateBackupRecord>()
        val skipped = mutableListOf<String>()
        for (index in 0 until books.length()) {
            val item = books.opt(index) as? JSONObject
            val label = item?.optString("title")?.takeIf { it.isNotEmpty() }?.let { "《$it》" } ?: "第 ${index + 1} 条"
            val bookId = item?.optString("bookId").orEmpty()
            val fingerprint = item?.optString("fingerprint").orEmpty()
            val state = item?.optJSONObject("state")?.let { runCatching { ComicBookState.fromJson(it) }.getOrNull() }
            if (item == null || bookId.isEmpty() || fingerprint.isEmpty() || state == null) {
                skipped.add("$label：记录无法读取")
                continue
            }
            val problem = state.validationProblem
            if (problem != null) {
                skipped.add("$label：$problem")
                continue
            }
            records.add(
                ComicStateBackupRecord(
                    bookId = bookId.lowercase(),
                    fingerprint = fingerprint,
                    sourceFingerprint = item.optString("sourceFingerprint").takeIf { it.isNotEmpty() },
                    title = item.optString("title").takeIf { it.isNotEmpty() },
                    state = state
                )
            )
        }
        return Decoded(records, skipped)
    }

    /**
     * Merges each record into the local book it belongs to.
     * [archiveFingerprints] is book ID → fingerprint from the backup's own
     * book list (a record that disagrees with it is left out);
     * [localBookId] finds the local book with the record's content, by
     * fingerprint and never by title.
     */
    fun restore(
        decoded: Decoded,
        archiveFingerprints: Map<String, String>,
        store: ComicBookStateStore,
        localBookId: (ComicStateBackupRecord) -> String?
    ): ComicStateRestoreReport {
        var report = ComicStateRestoreReport(present = true, skipped = decoded.skipped)
        for (record in decoded.records) {
            val label = record.title?.let { "《$it》" } ?: record.bookId
            val listed = archiveFingerprints[record.bookId]
            if (listed != null && listed != record.fingerprint) {
                report = report.copy(skipped = report.skipped + "$label：书籍身份不一致")
                continue
            }
            val bookId = localBookId(record)
            if (bookId == null) {
                report = report.copy(skipped = report.skipped + "$label：本机书架没有这本书")
                continue
            }
            val (result, merged) = store.mergeRestored(bookId, record.state)
            if (!result.isSaved) {
                report = report.copy(skipped = report.skipped + "$label：保存失败")
                continue
            }
            report = report.copy(
                restoredBooks = report.restoredBooks + if (merged.changed) 1 else 0,
                unchangedBooks = report.unchangedBooks + if (merged.changed) 0 else 1,
                keptLocal = report.keptLocal + merged.keptLocal,
                tookBackup = report.tookBackup + merged.tookBackup,
                keptBoth = report.keptBoth + merged.keptBoth
            )
        }
        return report
    }
}

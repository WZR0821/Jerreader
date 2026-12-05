package com.jerreader.android.comic

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Which way a comic's pages turn (2.2.0), as iOS `ComicReadingDirection`.
 * 2.6.0: a third way, 竖向条漫, where the pages hang one under another and
 * scroll; kept per book like the other two (`comic-webtoon`). An older build
 * reads that value as no choice at all.
 */
enum class ComicReadingDirection(val storageValue: String, val title: String, val shortTitle: String) {
    RIGHT_TO_LEFT("comic-rtl", "从右往左（日漫）", "从右往左"),
    LEFT_TO_RIGHT("comic-ltr", "从左往右", "从左往右"),
    WEBTOON("comic-webtoon", "竖向条漫", "竖向条漫");

    /** Pages scroll top to bottom instead of turning (2.6.0). */
    val isWebtoon: Boolean
        get() = this == WEBTOON

    /**
     * Whether the blocks of a page are read right to left: a right-to-left
     * comic, or a vertical comic in Japanese (or of unknown language), whose
     * balloons still run right to left across a row.
     */
    fun readsRightToLeft(language: String?): Boolean = when (this) {
        RIGHT_TO_LEFT -> true
        LEFT_TO_RIGHT -> false
        WEBTOON -> fallback(language) == RIGHT_TO_LEFT
    }

    companion object {
        fun fromStorage(value: String?): ComicReadingDirection? = entries.firstOrNull { it.storageValue == value }

        /** Right to left for Japanese and for comics of unknown language. */
        fun fallback(language: String?): ComicReadingDirection {
            val tag = language?.lowercase().orEmpty()
            return if (tag.isEmpty() || tag.startsWith("ja")) RIGHT_TO_LEFT else LEFT_TO_RIGHT
        }

        /**
         * What the file says first (`<Manga>` of a CBZ, the page progression
         * of a MOBI/AZW3): true is right to left, false left to right; only
         * when it says nothing does the language decide, as on iOS.
         */
        fun resolved(rightToLeft: Boolean?, language: String?): ComicReadingDirection = when (rightToLeft) {
            true -> RIGHT_TO_LEFT
            false -> LEFT_TO_RIGHT
            null -> fallback(language)
        }
    }
}

/** A rectangle in unit coordinates of a page (0…1, origin top-left). */
data class ComicUnitRect(val x: Double, val y: Double, val width: Double, val height: Double) {
    fun contains(pointX: Double, pointY: Double): Boolean =
        pointX >= x && pointX <= x + width && pointY >= y && pointY <= y + height

    /** The same block found twice: intersection-over-union >= 0.5 avoids swallowing nested boxes. */
    fun matches(other: ComicUnitRect): Boolean = overlapRatio(other) >= ComicBookState.STRONG_OVERLAP

    /** Intersection over union with another box; 0 when they do not overlap. */
    fun overlapRatio(other: ComicUnitRect): Double {
        val left = maxOf(x, other.x)
        val top = maxOf(y, other.y)
        val right = minOf(x + width, other.x + other.width)
        val bottom = minOf(y + height, other.y + other.height)
        if (right <= left || bottom <= top) return 0.0
        val inter = (right - left) * (bottom - top)
        val union = width * height + other.width * other.height - inter
        if (union <= 0) return 0.0
        return inter / union
    }

    /** A box a page can hold: finite, not empty, on the page give or take a sliver. */
    val isPlausibleOnPage: Boolean
        get() = listOf(x, y, width, height).all { it.isFinite() } && width > 0 && height > 0 &&
            x >= -0.05 && y >= -0.05 && x + width <= 1.05 && y + height <= 1.05

    fun toJson(): JSONObject = JSONObject().put("x", x).put("y", y).put("width", width).put("height", height)

    companion object {
        fun fromJson(json: JSONObject) = ComicUnitRect(
            json.getDouble("x"), json.getDouble("y"), json.getDouble("width"), json.getDouble("height")
        )
    }
}

/**
 * A corrected reading (2.2.0). [recognized] is what was read off the page
 * before the first correction and [updatedAtMillis] when the reader made it
 * (both 2.2.2, null in older files): the first finds the correction again
 * after the block finder draws the box a little differently, the second
 * lets a restore keep the newer of two.
 */
data class ComicCorrection(
    val bounds: ComicUnitRect,
    val text: String,
    val recognized: String? = null,
    val updatedAtMillis: Long? = null
) {
    fun toJson(): JSONObject = JSONObject().put("bounds", bounds.toJson()).put("text", text).apply {
        recognized?.let { put("recognized", it) }
        updatedAtMillis?.let { put("updatedAtMillis", it) }
    }

    companion object {
        fun fromJson(json: JSONObject) = ComicCorrection(
            bounds = ComicUnitRect.fromJson(json.getJSONObject("bounds")),
            text = json.getString("text"),
            recognized = if (json.isNull("recognized")) null else json.optString("recognized").ifEmpty { null },
            updatedAtMillis = if (json.has("updatedAtMillis") && !json.isNull("updatedAtMillis")) {
                json.getLong("updatedAtMillis")
            } else null
        )
    }
}

/** How a block read off a page finds the reader's correction (2.2.2). */
sealed interface ComicCorrectionMatch {
    data object None : ComicCorrectionMatch
    data class Unique(val index: Int) : ComicCorrectionMatch
    /** Several kept corrections could be this block; none applies and none is dropped. */
    data object Ambiguous : ComicCorrectionMatch
}

/** What merging one book's backed-up state did (2.2.2). */
data class ComicStateMergeReport(
    val added: Int = 0,
    val keptLocal: Int = 0,
    val tookBackup: Int = 0,
    val keptBoth: Int = 0,
    val changed: Boolean = false
)

/**
 * What the reader taught Jerreader about one comic: the direction the file
 * declared and the one they chose, the boxes that are not text, and corrected
 * readings. In the app's own files, never in the book; iOS keeps the same
 * fields (the declared direction there lives on the book's record).
 */
data class ComicBookState(
    val detectedDirection: ComicReadingDirection? = null,
    val directionOverride: ComicReadingDirection? = null,
    val notText: Map<Int, List<ComicUnitRect>> = emptyMap(),
    val corrections: Map<Int, List<ComicCorrection>> = emptyMap(),
    /** When this state was last saved, in milliseconds since 1970 (2.2.2). */
    val updatedAtMillis: Long? = null
) {
    val hasLearnedChanges: Boolean
        get() = notText.values.any { it.isNotEmpty() } || corrections.values.any { it.isNotEmpty() }

    /** Nothing learned and no direction chosen: nothing worth backing up. */
    val isEmpty: Boolean
        get() = !hasLearnedChanges && directionOverride == null

    fun isNotText(page: Int, bounds: ComicUnitRect): Boolean =
        notText[page].orEmpty().any { it.matches(bounds) }

    /**
     * The reader's correction of a block, if exactly one kept correction is
     * it: the same box (IoU >= 0.5), or else the same reading on an
     * overlapping box. Several such candidates apply none and keep all.
     */
    fun correction(page: Int, bounds: ComicUnitRect, recognized: String? = null): String? =
        when (val match = correctionMatch(page, bounds, recognized)) {
            is ComicCorrectionMatch.Unique -> corrections[page].orEmpty()[match.index].text
            else -> null
        }

    fun correctionMatch(page: Int, bounds: ComicUnitRect, recognized: String?): ComicCorrectionMatch {
        val items = corrections[page].orEmpty()
        val strong = items.indices.lastOrNull { items[it].bounds.overlapRatio(bounds) >= STRONG_OVERLAP }
        if (strong != null) return ComicCorrectionMatch.Unique(strong)
        val print = fingerprint(recognized) ?: return ComicCorrectionMatch.None
        val weak = items.indices.filter {
            items[it].bounds.overlapRatio(bounds) >= WEAK_OVERLAP && fingerprint(items[it].recognized) == print
        }
        return when (weak.size) {
            0 -> ComicCorrectionMatch.None
            1 -> ComicCorrectionMatch.Unique(weak[0])
            else -> ComicCorrectionMatch.Ambiguous
        }
    }

    fun direction(language: String?): ComicReadingDirection =
        directionOverride ?: detectedDirection ?: ComicReadingDirection.fallback(language)

    /** The state with [edit] applied. Twice is the same as once, so a retried save never doubles a record. */
    fun applying(edit: ComicStateEdit): ComicBookState = when (edit) {
        is ComicStateEdit.MarkNotText -> {
            val rects = notText[edit.page].orEmpty()
            if (rects.any { it.overlapRatio(edit.bounds) >= STRONG_OVERLAP }) {
                copy(notText = notText + (edit.page to rects))
            } else {
                copy(notText = notText + (edit.page to rects + edit.bounds))
            }
        }
        is ComicStateEdit.UnmarkNotText -> {
            val rects = notText[edit.page].orEmpty().filterNot { it == edit.bounds }
            copy(notText = if (rects.isEmpty()) notText - edit.page else notText + (edit.page to rects))
        }
        is ComicStateEdit.SetCorrection -> {
            val items = corrections[edit.page].orEmpty()
            var replaced = items.indices.filter { items[it].bounds.overlapRatio(edit.correction.bounds) >= STRONG_OVERLAP }
            if (replaced.isEmpty()) {
                val match = correctionMatch(edit.page, edit.correction.bounds, edit.correction.recognized)
                if (match is ComicCorrectionMatch.Unique) replaced = listOf(match.index)
            }
            // The first reading off the page stays the fingerprint, however often the block is corrected again.
            val firstReading = replaced.mapNotNull { items[it].recognized }.lastOrNull() ?: edit.correction.recognized
            val kept = items.filterIndexed { index, _ -> index !in replaced } +
                edit.correction.copy(recognized = firstReading)
            copy(corrections = corrections + (edit.page to kept))
        }
        is ComicStateEdit.RevertCorrection -> {
            val items = corrections[edit.page].orEmpty()
            val kept = items.filterNot { it in edit.added } + edit.removed.filterNot { it in items }
            copy(corrections = if (kept.isEmpty()) corrections - edit.page else corrections + (edit.page to kept))
        }
        is ComicStateEdit.SetDirectionOverride -> copy(directionOverride = edit.direction)
        is ComicStateEdit.SetDetectedDirection -> copy(detectedDirection = edit.direction)
        ComicStateEdit.ResetLearned -> copy(notText = emptyMap(), corrections = emptyMap())
        is ComicStateEdit.Replace -> edit.state
    }

    /** The learned content alone, for telling whether an edit changed anything. */
    val withoutTimestamp: ComicBookState
        get() = copy(updatedAtMillis = null)

    /**
     * The state with its pages renumbered, for a book whose pages moved (a
     * re-import). A page [newPage] cannot place keeps its number, so nothing
     * is lost; records landing on one page are merged.
     */
    fun remappingPages(newPage: (Int) -> Int?): ComicBookState {
        var next = copy(notText = emptyMap(), corrections = emptyMap())
        notText.keys.sorted().forEach { page ->
            val target = newPage(page) ?: page
            notText[page].orEmpty().forEach { rect -> next = next.applying(ComicStateEdit.MarkNotText(target, rect)) }
        }
        val moved = mutableMapOf<Int, List<ComicCorrection>>()
        corrections.keys.sorted().forEach { page ->
            val target = newPage(page) ?: page
            moved[target] = moved[target].orEmpty() + corrections[page].orEmpty()
        }
        return next.copy(corrections = moved)
    }

    /** Why a state from outside (a backup) cannot be used; null when it can. */
    val validationProblem: String?
        get() {
            var count = 0
            for ((page, rects) in notText) {
                if (page !in 0..100_000) return "页码无效"
                if (!rects.all { it.isPlausibleOnPage }) return "位置无效"
                count += rects.size
            }
            for ((page, items) in corrections) {
                if (page !in 0..100_000) return "页码无效"
                for (item in items) {
                    if (!item.bounds.isPlausibleOnPage) return "位置无效"
                    if (item.text.isBlank() || item.text.length > 4_000) return "原文修订内容无效"
                }
                count += items.size
            }
            return if (count <= 20_000) null else "记录过多"
        }

    /**
     * Merges a state from a backup into this one, this device's (2.2.2), by
     * the same rules as iOS: marks and corrections only one side has are all
     * kept; for a block both corrected differently, the newer wins when both
     * say when they were made, otherwise this device's stays and the clash is
     * counted; a correction that could be any of several kept ones is added
     * beside them, never in their place.
     */
    fun mergingBackup(incoming: ComicBookState): Pair<ComicBookState, ComicStateMergeReport> {
        var merged = this
        var added = 0
        var keptLocal = 0
        var tookBackup = 0
        var keptBoth = 0
        incoming.notText.keys.sorted().forEach { page ->
            incoming.notText[page].orEmpty().forEach { rect ->
                if (merged.notText[page].orEmpty().none { it.matches(rect) }) {
                    merged = merged.applying(ComicStateEdit.MarkNotText(page, rect))
                    added++
                }
            }
        }
        incoming.corrections.keys.sorted().forEach { page ->
            incoming.corrections[page].orEmpty().forEach { item ->
                val items = merged.corrections[page].orEmpty()
                when (val match = merged.correctionMatch(page, item.bounds, item.recognized)) {
                    ComicCorrectionMatch.None -> {
                        merged = merged.copy(corrections = merged.corrections + (page to items + item))
                        added++
                    }
                    ComicCorrectionMatch.Ambiguous -> {
                        merged = merged.copy(corrections = merged.corrections + (page to items + item))
                        keptBoth++
                    }
                    is ComicCorrectionMatch.Unique -> {
                        val local = items[match.index]
                        if (local.text != item.text) {
                            val theirs = item.updatedAtMillis
                            val mine = local.updatedAtMillis
                            if (theirs != null && mine != null && theirs > mine) {
                                val replaced = items.toMutableList().also { it[match.index] = item }
                                merged = merged.copy(corrections = merged.corrections + (page to replaced))
                                tookBackup++
                            } else {
                                keptLocal++
                            }
                        }
                    }
                }
            }
        }
        val theirDirection = incoming.directionOverride
        if (theirDirection != null && theirDirection != merged.directionOverride) {
            val backupTime = incoming.updatedAtMillis
            val localTime = updatedAtMillis
            when {
                merged.directionOverride == null -> {
                    merged = merged.copy(directionOverride = theirDirection)
                    added++
                }
                backupTime != null && localTime != null && backupTime > localTime -> {
                    merged = merged.copy(directionOverride = theirDirection)
                    tookBackup++
                }
                else -> keptLocal++
            }
        }
        if (merged.detectedDirection == null && incoming.detectedDirection != null) {
            merged = merged.copy(detectedDirection = incoming.detectedDirection)
        }
        val report = ComicStateMergeReport(
            added = added,
            keptLocal = keptLocal,
            tookBackup = tookBackup,
            keptBoth = keptBoth,
            changed = merged.withoutTimestamp != withoutTimestamp
        )
        return merged to report
    }

    fun toJson(): JSONObject {
        val json = JSONObject()
        detectedDirection?.let { json.put("detectedDirection", it.storageValue) }
        directionOverride?.let { json.put("directionOverride", it.storageValue) }
        json.put("notText", JSONObject().apply {
            notText.forEach { (page, rects) -> put(page.toString(), JSONArray(rects.map { it.toJson() })) }
        })
        json.put("corrections", JSONObject().apply {
            corrections.forEach { (page, items) -> put(page.toString(), JSONArray(items.map { it.toJson() })) }
        })
        updatedAtMillis?.let { json.put("updatedAtMillis", it) }
        return json
    }

    companion object {
        /** The same block found twice. */
        const val STRONG_OVERLAP = 0.5
        /** Enough overlap for a box drawn by a newer block finder, when the reading under it is the same. */
        const val WEAK_OVERLAP = 0.1

        /** A reading folded for comparison: compatibility forms, case, spaces and punctuation set aside. */
        fun fingerprint(text: String?): String? {
            if (text == null) return null
            val folded = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            val kept = buildString {
                var index = 0
                while (index < folded.length) {
                    val codePoint = folded.codePointAt(index)
                    if (!Character.isWhitespace(codePoint) && !isPunctuation(codePoint)) appendCodePoint(codePoint)
                    index += Character.charCount(codePoint)
                }
            }
            return kept.ifEmpty { null }
        }

        private fun isPunctuation(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
            Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(),
            Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(),
            Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt() -> true
            else -> false
        }

        /**
         * Throws on a file that is not a state: the store keeps such a file
         * aside instead of reading it as empty. Fields this build does not
         * know are ignored, and a direction it does not know reads as none.
         */
        fun fromJson(json: JSONObject): ComicBookState {
            val notText = mutableMapOf<Int, List<ComicUnitRect>>()
            json.optJSONObject("notText")?.let { pages ->
                pages.keys().forEach { key ->
                    val array = pages.getJSONArray(key)
                    notText[key.toInt()] = List(array.length()) { ComicUnitRect.fromJson(array.getJSONObject(it)) }
                }
            }
            val corrections = mutableMapOf<Int, List<ComicCorrection>>()
            json.optJSONObject("corrections")?.let { pages ->
                pages.keys().forEach { key ->
                    val array = pages.getJSONArray(key)
                    corrections[key.toInt()] = List(array.length()) { ComicCorrection.fromJson(array.getJSONObject(it)) }
                }
            }
            return ComicBookState(
                detectedDirection = ComicReadingDirection.fromStorage(json.optString("detectedDirection", "")),
                directionOverride = ComicReadingDirection.fromStorage(json.optString("directionOverride", "")),
                notText = notText,
                corrections = corrections,
                updatedAtMillis = if (json.has("updatedAtMillis") && !json.isNull("updatedAtMillis")) {
                    json.getLong("updatedAtMillis")
                } else null
            )
        }
    }
}

/**
 * One change to what the reader taught Jerreader about a comic (2.2.2), the
 * same as iOS `ComicStateEdit`. Each applies to the latest saved state, and
 * twice is the same as once.
 */
sealed interface ComicStateEdit {
    data class MarkNotText(val page: Int, val bounds: ComicUnitRect) : ComicStateEdit
    /** Takes a 这不是字 back: the very box marked. */
    data class UnmarkNotText(val page: Int, val bounds: ComicUnitRect) : ComicStateEdit
    data class SetCorrection(val page: Int, val correction: ComicCorrection) : ComicStateEdit
    /**
     * 撤销 of a 原文修订 (2.6.0): takes out the corrections of [page] it put
     * in ([added], the very records) and puts back those it replaced ([removed]).
     */
    data class RevertCorrection(
        val page: Int,
        val added: List<ComicCorrection>,
        val removed: List<ComicCorrection>
    ) : ComicStateEdit
    data class SetDirectionOverride(val direction: ComicReadingDirection?) : ComicStateEdit
    /** The direction the file declares; recorded by the app, not the reader. */
    data class SetDetectedDirection(val direction: ComicReadingDirection?) : ComicStateEdit
    data object ResetLearned : ComicStateEdit
    data class Replace(val state: ComicBookState) : ComicStateEdit
}

/** Where a comic's state file stands (2.2.2). */
sealed interface ComicStateHealth {
    data object Healthy : ComicStateHealth
    /**
     * The file could not be read. Its bytes were kept beside it
     * ([recoveryCopy]; null when even that failed) and, until the reader's
     * next saved change, the file itself is left as it is.
     */
    data class Degraded(val recoveryCopy: File?) : ComicStateHealth
}

/** The step of a save that failed; the state on disk and in memory is the one from before. */
enum class ComicStateWriteStage { DIRECTORY, ENCODING, TEMPORARY_FILE, REPLACE }

/** What saving an edit came to (2.2.2), as iOS `ComicStateCommitResult`. */
sealed interface ComicStateCommitResult {
    /** On disk; this is the state now published. */
    data class Saved(val state: ComicBookState) : ComicStateCommitResult
    /** Nothing changed on disk or in memory; the edit waits for a retry. */
    data class RetryableFailure(val stage: ComicStateWriteStage) : ComicStateCommitResult
    /** The file on disk cannot be read and could not be set aside, so it is not overwritten; nothing was saved. */
    data object Corrupt : ComicStateCommitResult

    val isSaved: Boolean get() = this is Saved
}

/** The file operations a comic's state goes through, so tests can make each step fail. */
interface ComicStateFiles {
    fun exists(file: File): Boolean
    fun read(file: File): ByteArray
    fun ensureDirectory(directory: File)
    /** Writes the next state beside the real file and flushes it to storage. */
    fun writeTemporary(file: File, bytes: ByteArray)
    /** Puts [temporary] in place of [target] in one step (rename). */
    fun replace(temporary: File, target: File)
    /** Keeps an unreadable file's bytes for recovery. */
    fun writeRecoveryCopy(file: File, bytes: ByteArray)
    fun delete(file: File)
    fun list(directory: File): List<File>
}

object DiskComicStateFiles : ComicStateFiles {
    override fun exists(file: File): Boolean = file.isFile

    override fun read(file: File): ByteArray = file.readBytes()

    override fun ensureDirectory(directory: File) {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("无法创建 ${directory.name}")
        }
    }

    override fun writeTemporary(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { output ->
            output.write(bytes)
            output.flush()
            output.fd.sync()
        }
    }

    override fun replace(temporary: File, target: File) {
        // rename(2): the old file stays whole until the new one takes its name.
        if (!temporary.renameTo(target)) throw IOException("无法替换 ${target.name}")
    }

    override fun writeRecoveryCopy(file: File, bytes: ByteArray) {
        if (file.exists()) throw IOException("${file.name} 已存在")
        FileOutputStream(file).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
    }

    override fun delete(file: File) {
        file.delete()
    }

    override fun list(directory: File): List<File> = directory.listFiles()?.toList().orEmpty()
}

/**
 * Each comic's learned state, one JSON file per book (2.2.0).
 *
 * 2.2.2: a change is saved before it is believed, as on iOS. Edits of a book
 * apply in order to its latest saved state; the result is written to a
 * temporary file and renamed over the real one, and only then becomes what
 * [state] returns. A failed save leaves the file and the last good state as
 * they were and keeps the edit for [retryPending]. An unreadable file is
 * copied aside (`<book>.json.corrupt`) and left in place, never read as an
 * empty state and overwritten, until the reader's next saved change.
 */
class ComicBookStateStore(
    root: File,
    private val files: ComicStateFiles = DiskComicStateFiles,
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    constructor(context: Context, root: File = context.filesDir) : this(root)

    private val directory = File(root, "comic-state")
    private val cache = mutableMapOf<String, ComicBookState>()
    private val health = mutableMapOf<String, ComicStateHealth>()
    private val pending = mutableMapOf<String, List<ComicStateEdit>>()

    // MARK: Reading

    /** The last state saved (or read) for the book; empty for a book with none. */
    @Synchronized
    fun state(bookId: String): ComicBookState = cache.getOrPut(key(bookId)) { load(bookId) }

    @Synchronized
    fun health(bookId: String): ComicStateHealth {
        state(bookId)
        return currentHealth(bookId)
    }

    /** Edits whose save failed, oldest first; the next commit or retry applies them first. */
    @Synchronized
    fun pendingEdits(bookId: String): List<ComicStateEdit> = pending[key(bookId)].orEmpty()

    /** The saved state with the pending edits applied: what the book will hold once they are saved. */
    @Synchronized
    fun projectedState(bookId: String): ComicBookState =
        pendingEdits(bookId).fold(state(bookId)) { state, edit -> state.applying(edit) }

    /** The state to put in a backup: null for a book with nothing chosen or learned, or whose file cannot be read. */
    @Synchronized
    fun backupState(bookId: String): ComicBookState? {
        val state = state(bookId)
        return if (currentHealth(bookId) == ComicStateHealth.Healthy && !state.isEmpty) state else null
    }

    /** The copies of the book's unreadable files kept for recovery. */
    @Synchronized
    fun recoveryCopies(bookId: String): List<File> {
        val prefix = fileName(bookId) + ".corrupt"
        return files.list(directory).filter { it.name.startsWith(prefix) }.sortedBy { it.name }
    }

    // MARK: Saving

    fun commit(bookId: String, edit: ComicStateEdit, userInitiated: Boolean = true): ComicStateCommitResult =
        commit(bookId, listOf(edit), userInitiated)

    /**
     * Saves [edits] (after any pending ones) on the book's latest state.
     * [userInitiated] is false for what the app records by itself (a
     * detected direction): those never replace an unreadable file and are
     * not kept for a retry.
     */
    @Synchronized
    fun commit(bookId: String, edits: List<ComicStateEdit>, userInitiated: Boolean = true): ComicStateCommitResult {
        val id = key(bookId)
        var current = state(bookId)
        if (currentHealth(bookId) is ComicStateHealth.Degraded) {
            when (val gate = prepareDegradedWrite(bookId, overwriting = userInitiated)) {
                is DegradedWrite.Recovered -> current = gate.state
                DegradedWrite.Overwritable -> Unit
                DegradedWrite.Blocked -> {
                    if (userInitiated) keepPending(id, edits)
                    return ComicStateCommitResult.Corrupt
                }
            }
        }
        val queued = pending[id].orEmpty()
        val next = (queued + edits).fold(current) { state, edit -> state.applying(edit) }
        if (next.withoutTimestamp == current.withoutTimestamp) {
            pending.remove(id)
            return ComicStateCommitResult.Saved(current)
        }
        val stamped = next.copy(updatedAtMillis = now())
        val failure = write(bookId, stamped)
        if (failure != null) {
            if (userInitiated) keepPending(id, edits)
            return ComicStateCommitResult.RetryableFailure(failure)
        }
        cache[id] = stamped
        health[id] = ComicStateHealth.Healthy
        pending.remove(id)
        return ComicStateCommitResult.Saved(stamped)
    }

    /** Saves the edits whose save failed. Repeating it changes nothing more. */
    fun retryPending(bookId: String): ComicStateCommitResult = commit(bookId, emptyList())

    @Synchronized
    fun discardPending(bookId: String) {
        pending.remove(key(bookId))
    }

    /**
     * Compatibility with 2.2.0 callers (import, the bookshelf's format
     * change); an app-made change, so it neither replaces an unreadable file
     * nor waits for a retry.
     */
    @Synchronized
    fun update(bookId: String, change: (ComicBookState) -> ComicBookState): ComicStateCommitResult =
        commit(bookId, ComicStateEdit.Replace(change(projectedState(bookId))), userInitiated = false)

    /** Renumbers the book's pages (a re-import whose pages moved); a page [newPage] returns null for keeps its number. */
    @Synchronized
    fun remapPages(bookId: String, newPage: (Int) -> Int?): ComicStateCommitResult =
        commit(bookId, ComicStateEdit.Replace(projectedState(bookId).remappingPages(newPage)))

    /**
     * Carries one book's state over to another book ID (a re-import under a
     * new ID), then clears the old one. What the target already has wins on
     * a clash.
     */
    @Synchronized
    fun moveState(fromBookId: String, toBookId: String): ComicStateCommitResult {
        if (key(fromBookId) == key(toBookId)) return ComicStateCommitResult.Saved(state(toBookId))
        val source = projectedState(fromBookId)
        if (source.isEmpty && source.detectedDirection == null) {
            remove(fromBookId)
            return ComicStateCommitResult.Saved(state(toBookId))
        }
        val merged = projectedState(toBookId).mergingBackup(source).first
        val result = commit(toBookId, ComicStateEdit.Replace(merged))
        if (result.isSaved) remove(fromBookId)
        return result
    }

    /** Merges a state from a backup into the book's (2.2.2). */
    @Synchronized
    fun mergeRestored(bookId: String, incoming: ComicBookState): Pair<ComicStateCommitResult, ComicStateMergeReport> {
        val (merged, report) = projectedState(bookId).mergingBackup(incoming)
        if (!report.changed) return ComicStateCommitResult.Saved(state(bookId)) to report
        return commit(bookId, ComicStateEdit.Replace(merged)) to report
    }

    // MARK: Clearing

    /** Forgets the book: its file, recovery copies, half-written file, cache and waiting edits. For a deleted book. */
    @Synchronized
    fun remove(bookId: String) {
        val id = key(bookId)
        cache.remove(id)
        health.remove(id)
        pending.remove(id)
        val prefix = fileName(bookId)
        files.list(directory).filter { it.name.startsWith(prefix) }.forEach(files::delete)
    }

    /** Deletes the copies kept of unreadable files, after the reader reset the book's records. */
    @Synchronized
    fun discardRecoveryCopies(bookId: String) {
        recoveryCopies(bookId).forEach(files::delete)
        if (currentHealth(bookId) is ComicStateHealth.Degraded) {
            health[key(bookId)] = ComicStateHealth.Degraded(null)
        }
    }

    // MARK: Files

    private sealed interface DegradedWrite {
        data class Recovered(val state: ComicBookState) : DegradedWrite
        data object Overwritable : DegradedWrite
        data object Blocked : DegradedWrite
    }

    private fun load(bookId: String): ComicBookState {
        val id = key(bookId)
        val file = file(bookId)
        if (!files.exists(file)) {
            health[id] = ComicStateHealth.Healthy
            return ComicBookState()
        }
        val bytes = try {
            files.read(file)
        } catch (error: Exception) {
            health[id] = ComicStateHealth.Degraded(null)
            return ComicBookState()
        }
        val decoded = decode(bytes)
        if (decoded != null) {
            health[id] = ComicStateHealth.Healthy
            return decoded
        }
        health[id] = ComicStateHealth.Degraded(preserve(bytes, file))
        return ComicBookState()
    }

    /**
     * Before writing over a file that could not be read: read it again (it
     * may have been passing trouble), else make sure its bytes are kept,
     * else refuse.
     */
    private fun prepareDegradedWrite(bookId: String, overwriting: Boolean): DegradedWrite {
        val id = key(bookId)
        val file = file(bookId)
        if (!files.exists(file)) {
            health[id] = ComicStateHealth.Healthy
            cache[id] = ComicBookState()
            return DegradedWrite.Recovered(ComicBookState())
        }
        val bytes = try {
            files.read(file)
        } catch (error: Exception) {
            return DegradedWrite.Blocked
        }
        decode(bytes)?.let { decoded ->
            health[id] = ComicStateHealth.Healthy
            cache[id] = decoded
            return DegradedWrite.Recovered(decoded)
        }
        val kept = (currentHealth(bookId) as? ComicStateHealth.Degraded)?.recoveryCopy
        val copy = if (kept != null && files.exists(kept)) {
            kept
        } else {
            preserve(bytes, file).also { health[id] = ComicStateHealth.Degraded(it) }
        }
        return if (overwriting && copy != null) DegradedWrite.Overwritable else DegradedWrite.Blocked
    }

    /** Keeps the bytes of an unreadable file beside it: `<book>.json.corrupt`, or `.corrupt-2`… after an earlier, different copy. */
    private fun preserve(bytes: ByteArray, file: File): File? {
        for (index in 1..20) {
            val candidate = File(file.parentFile, file.name + if (index == 1) ".corrupt" else ".corrupt-$index")
            if (files.exists(candidate)) {
                val same = runCatching { files.read(candidate).contentEquals(bytes) }.getOrDefault(false)
                if (same) return candidate
                continue
            }
            return try {
                files.writeRecoveryCopy(candidate, bytes)
                candidate
            } catch (error: Exception) {
                null
            }
        }
        return null
    }

    /** Writes [state] beside the book's file and renames it into place; null on success, else the step that failed. */
    private fun write(bookId: String, state: ComicBookState): ComicStateWriteStage? {
        try {
            files.ensureDirectory(directory)
        } catch (error: Exception) {
            return ComicStateWriteStage.DIRECTORY
        }
        val target = file(bookId)
        val temporary = File(directory, "${target.name}.part")
        val bytes = try {
            state.toJson().toString().toByteArray(Charsets.UTF_8)
        } catch (error: Exception) {
            return ComicStateWriteStage.ENCODING
        }
        try {
            files.writeTemporary(temporary, bytes)
        } catch (error: Exception) {
            runCatching { files.delete(temporary) }
            return ComicStateWriteStage.TEMPORARY_FILE
        }
        try {
            files.replace(temporary, target)
        } catch (error: Exception) {
            runCatching { files.delete(temporary) }
            return ComicStateWriteStage.REPLACE
        }
        return null
    }

    private fun decode(bytes: ByteArray): ComicBookState? =
        runCatching { ComicBookState.fromJson(JSONObject(String(bytes, Charsets.UTF_8))) }.getOrNull()

    private fun keepPending(id: String, edits: List<ComicStateEdit>) {
        val queue = pending[id].orEmpty().toMutableList()
        edits.forEach { if (it !in queue) queue.add(it) }
        if (queue.isEmpty()) pending.remove(id) else pending[id] = queue
    }

    private fun currentHealth(bookId: String): ComicStateHealth = health[key(bookId)] ?: ComicStateHealth.Healthy

    private fun key(bookId: String) = bookId.lowercase()

    private fun fileName(bookId: String) = "${bookId.lowercase()}.json"

    private fun file(bookId: String) = File(directory, fileName(bookId))
}

/** App-wide comic switches, the same keys and defaults as iOS `ComicReaderDefaults`. */
class ComicReaderDefaults(context: Context) {
    private val preferences = context.getSharedPreferences("jerreader.comic", Context.MODE_PRIVATE)

    var prescansBalloons: Boolean
        get() = preferences.getBoolean(PRESCAN_KEY, true)
        set(value) = preferences.edit().putBoolean(PRESCAN_KEY, value).apply()

    var showsBalloonMarkers: Boolean
        get() = preferences.getBoolean(MARKERS_KEY, false)
        set(value) = preferences.edit().putBoolean(MARKERS_KEY, value).apply()

    companion object {
        const val PRESCAN_KEY = "reader.comic.prescanBalloons"
        const val MARKERS_KEY = "reader.comic.showBalloonMarkers"
    }
}

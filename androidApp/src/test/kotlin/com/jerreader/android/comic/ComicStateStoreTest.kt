package com.jerreader.android.comic

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 2.2.2: a comic's 改字 (原文修订 since 2.6.0), 这不是字 and direction count
 * only once they are on disk, survive failed saves and unreadable files, and
 * are cleared with the book. The same cases as iOS `ComicStateStoreTests`;
 * 2.6.0 adds 撤销 of the last 原文修订.
 */
class ComicStateStoreTest {
    private lateinit var root: File
    private val bookId = "8F0B1C6E-2D7A-4C1B-9E3F-00000000A001"
    private val balloon = ComicUnitRect(0.2, 0.3, 0.15, 0.2)
    private val caption = ComicUnitRect(0.6, 0.1, 0.3, 0.08)

    @Before
    fun setUp() {
        root = Files.createTempDirectory("comic-state-store").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    // MARK: Saving before believing

    @Test
    fun failedTemporaryWriteLeavesDiskAndMemoryAsBeforeAndRetrySavesOnce() {
        val files = FaultyFiles()
        val store = ComicBookStateStore(root, files)
        val editor = ComicStateEditor(bookId, store)
        assertTrue(editor.markNotText(1, caption).isSaved)
        val before = stateFile().readBytes()

        files.failTemporaryWrites = 1
        val failed = editor.correct(2, balloon, recognized = "こんにちわ", text = "こんにちは")
        assertEquals(ComicStateCommitResult.RetryableFailure(ComicStateWriteStage.TEMPORARY_FILE), failed.result)
        assertEquals(ComicStateNotice.CORRECTION_FAILED, failed.notice)
        assertEquals(ComicStateNotice.Action.RETRY, failed.notice?.action)
        assertTrue("Nothing may act on the page before the save", failed.applied.isEmpty())
        assertNull(store.state(bookId).correction(2, balloon))
        assertArrayEquals(before, stateFile().readBytes())
        assertEquals(store.state(bookId), reopened())
        assertFalse(File(stateFile().path + ".part").exists())
        assertEquals(1, store.pendingEdits(bookId).size)
        assertEquals(1, editor.pending.size)

        val retried = editor.retry()
        assertTrue(retried.isSaved)
        assertEquals(listOf(ComicStateEditor.Action.Correct(2, balloon, "こんにちは")), retried.applied)
        assertEquals(ComicStateNotice.CORRECTION_SAVED, retried.notice)
        val again = editor.retry()
        assertTrue(again.isSaved)
        assertTrue(again.applied.isEmpty())
        assertNull(again.notice)

        val saved = store.state(bookId)
        assertEquals(1, saved.corrections[2]?.size)
        assertEquals("こんにちは", saved.correction(2, balloon))
        assertTrue(saved.isNotText(1, caption))
        assertEquals(saved, reopened())
        assertTrue(store.pendingEdits(bookId).isEmpty())
    }

    @Test
    fun failedReplaceKeepsTheOriginalFileAndRetryIsIdempotent() {
        val files = FaultyFiles()
        val store = ComicBookStateStore(root, files)
        val editor = ComicStateEditor(bookId, store)
        assertTrue(editor.correct(0, caption, recognized = "a", text = "b").isSaved)
        val before = stateFile().readBytes()

        files.failReplacements = 1
        val failed = editor.markNotText(3, balloon)
        assertEquals(ComicStateCommitResult.RetryableFailure(ComicStateWriteStage.REPLACE), failed.result)
        assertEquals(ComicStateNotice.NOT_TEXT_FAILED, failed.notice)
        assertFalse(store.state(bookId).isNotText(3, balloon))
        assertNull("A mark that is not saved cannot be taken back", editor.undoableMark)
        assertArrayEquals(before, stateFile().readBytes())
        assertFalse(File(stateFile().path + ".part").exists())
        assertEquals(store.state(bookId), reopened())

        val retried = editor.retry()
        assertEquals(ComicStateNotice.notTextSaved(undoable = true), retried.notice)
        assertEquals(listOf(ComicStateEditor.Action.MarkNotText(3, balloon)), retried.applied)
        assertTrue(editor.retry().applied.isEmpty())
        assertTrue(editor.retry().applied.isEmpty())
        assertEquals(1, store.state(bookId).notText[3]?.size)
        assertEquals(store.state(bookId), reopened())
    }

    @Test
    fun correctingTheSameBlockTwiceKeepsOnlyTheLatestAfterReopening() {
        val editor = ComicStateEditor(bookId, ComicBookStateStore(root))
        // 2.6.0: a 原文修订 saved on its own offers 撤销.
        assertEquals(
            ComicStateNotice.correctionSaved(undoable = true),
            editor.correct(0, balloon, recognized = "ねこ", text = "猫").notice
        )
        val jittered = ComicUnitRect(0.205, 0.305, 0.148, 0.198)
        assertTrue(editor.correct(0, jittered, recognized = "猫", text = "ネコ").isSaved)

        // A fresh store reads only the disk: as if the app had just restarted.
        val state = reopened()
        assertEquals(1, state.corrections[0]?.size)
        assertEquals("ネコ", state.correction(0, balloon))
        assertEquals("The first reading stays the fingerprint", "ねこ", state.corrections[0]?.first()?.recognized)
        assertNotNull(state.corrections[0]?.first()?.updatedAtMillis)
    }

    @Test
    fun twoEditsMadeWhileOneSaveFailsAreBothSavedInOrder() {
        val files = FaultyFiles()
        val store = ComicBookStateStore(root, files)
        val editor = ComicStateEditor(bookId, store)

        files.failTemporaryWrites = 1
        assertFalse(editor.correct(0, balloon, recognized = "x", text = "甲").isSaved)
        val second = editor.markNotText(0, caption)
        assertTrue("The next save carries the waiting edit with it", second.isSaved)
        assertEquals(
            listOf(ComicStateEditor.Action.Correct(0, balloon, "甲"), ComicStateEditor.Action.MarkNotText(0, caption)),
            second.applied
        )
        assertTrue(editor.pending.isEmpty())
        val state = reopened()
        assertEquals("甲", state.correction(0, balloon))
        assertTrue(state.isNotText(0, caption))
        assertEquals(store.state(bookId), state)
    }

    @Test
    fun undoTakesBackOnlyTheLastMarkOnce() {
        val files = FaultyFiles()
        val store = ComicBookStateStore(root, files)
        val editor = ComicStateEditor(bookId, store)
        assertTrue(editor.markNotText(6, caption).isSaved)
        val marked = editor.markNotText(4, balloon)
        assertEquals(ComicStateNotice.notTextSaved(undoable = true), marked.notice)
        assertEquals("撤销", marked.notice?.action?.title)

        files.failReplacements = 1
        val failedUndo = editor.undoLastNotText()!!
        assertEquals(ComicStateNotice.UNDO_FAILED, failedUndo.notice)
        assertTrue(store.state(bookId).isNotText(4, balloon))
        val undone = editor.retry()
        assertEquals(ComicStateNotice.UNDO_SAVED, undone.notice)
        assertNull("Only one step back", editor.undoLastNotText())

        val state = reopened()
        assertFalse(state.isNotText(4, balloon))
        assertTrue("The earlier mark stays", state.isNotText(6, caption))

        // Marking a box already marked (found again a little off) offers nothing to undo.
        val repeated = editor.markNotText(6, ComicUnitRect(0.602, 0.101, 0.298, 0.079))
        assertTrue(repeated.isSaved)
        assertNull(repeated.notice?.action)
        assertEquals(1, store.state(bookId).notText[6]?.size)
    }

    // MARK: 撤销 of a 原文修订 (2.6.0)

    @Test
    fun undoTakesTheLastRevisionBackToTheEarlierOneOnce() {
        val store = ComicBookStateStore(root)
        val editor = ComicStateEditor(bookId, store)
        val first = editor.correct(0, balloon, recognized = "ねこ", text = "猫")
        assertEquals(ComicStateNotice.correctionSaved(undoable = true), first.notice)
        assertEquals("撤销", first.notice?.action?.title)
        assertEquals("已记住原文修订", first.notice?.message)
        val jittered = ComicUnitRect(0.205, 0.305, 0.148, 0.198)
        assertEquals(
            ComicStateNotice.correctionSaved(undoable = true),
            editor.correct(0, jittered, recognized = "ねこ", text = "ネコ").notice
        )

        val undone = editor.undoLast()!!
        assertEquals(ComicStateNotice.CORRECTION_UNDO_SAVED, undone.notice)
        assertEquals(
            listOf(ComicStateEditor.Action.UndoCorrection(0, jittered, restoredText = "猫", restoresRevision = true)),
            undone.applied
        )
        val state = reopened()
        assertEquals("The earlier 原文修订 is back", "猫", state.correction(0, balloon))
        assertEquals(1, state.corrections[0]?.size)
        assertNull("Only one step back", editor.undoLast())
        assertNull(editor.undoableCorrection)
    }

    @Test
    fun undoOfTheFirstRevisionGoesBackToWhatWasReadOffThePage() {
        val store = ComicBookStateStore(root)
        val editor = ComicStateEditor(bookId, store)
        assertTrue(editor.correct(5, caption, recognized = "こんにちわ", text = "こんにちは").isSaved)
        assertTrue(editor.correct(5, balloon, recognized = "いぬ", text = "犬").isSaved)

        val undone = editor.undoLast()!!
        assertEquals(
            listOf(ComicStateEditor.Action.UndoCorrection(5, balloon, restoredText = "いぬ", restoresRevision = false)),
            undone.applied
        )
        val state = reopened()
        assertNull(state.correction(5, balloon))
        assertEquals("The page's other 原文修订 stays", "こんにちは", state.correction(5, caption))

        // A 手输 where nothing was read has nothing to go back to but no text.
        assertTrue(editor.correct(7, balloon, recognized = null, text = "ドン").isSaved)
        assertEquals(
            listOf(ComicStateEditor.Action.UndoCorrection(7, balloon, restoredText = null, restoresRevision = false)),
            editor.undoLast()!!.applied
        )
        assertNull(reopened().corrections[7])
    }

    @Test
    fun failedUndoOfARevisionKeepsItUntilRetried() {
        val files = FaultyFiles()
        val store = ComicBookStateStore(root, files)
        val editor = ComicStateEditor(bookId, store)
        assertTrue(editor.correct(1, balloon, recognized = "a", text = "b").isSaved)

        files.failReplacements = 1
        val failed = editor.undoLast()!!
        assertEquals(ComicStateNotice.UNDO_FAILED, failed.notice)
        assertTrue(failed.applied.isEmpty())
        assertEquals("b", store.state(bookId).correction(1, balloon))
        assertNull("撤销 is not offered twice", editor.undoLast())

        val retried = editor.retry()
        assertEquals(ComicStateNotice.CORRECTION_UNDO_SAVED, retried.notice)
        assertEquals(1, retried.applied.size)
        assertNull(reopened().correction(1, balloon))
        assertTrue(editor.retry().applied.isEmpty())
    }

    @Test
    fun onlyARevisionSavedOnItsOwnAndStillTheLastEditOffersUndo() {
        val files = FaultyFiles()
        val store = ComicBookStateStore(root, files)
        val editor = ComicStateEditor(bookId, store)

        // Saved with a 这不是字 that was waiting: 撤销 could not say what it takes back.
        files.failTemporaryWrites = 1
        assertFalse(editor.markNotText(3, caption).isSaved)
        val together = editor.correct(0, balloon, recognized = "x", text = "甲")
        assertEquals(
            listOf(ComicStateEditor.Action.MarkNotText(3, caption), ComicStateEditor.Action.Correct(0, balloon, "甲")),
            together.applied
        )
        assertEquals(ComicStateNotice.CORRECTION_SAVED, together.notice)
        assertNull(together.notice?.action)
        assertNull(editor.undoLast())

        // A 这不是字 after a 原文修订: 撤销 takes back the mark, not the revision.
        assertEquals(ComicStateNotice.correctionSaved(undoable = true), editor.correct(2, balloon, recognized = "y", text = "乙").notice)
        assertEquals(ComicStateNotice.notTextSaved(undoable = true), editor.markNotText(2, caption).notice)
        assertEquals(listOf(ComicStateEditor.Action.UndoNotText(2, caption)), editor.undoLast()!!.applied)
        assertEquals("乙", reopened().correction(2, balloon))
        assertNull(editor.undoLast())

        // Reset leaves nothing to take back.
        assertTrue(editor.correct(4, balloon, recognized = "z", text = "丙").isSaved)
        assertNotNull(editor.undoableCorrection)
        assertTrue(editor.resetLearned().isSaved)
        assertNull(editor.undoableCorrection)
        assertNull(editor.undoLast())
    }

    @Test
    fun revertingARevisionTwiceChangesNothingMore() {
        val earlier = ComicCorrection(balloon, "ねこ!", recognized = "ねこ", updatedAtMillis = 1)
        val made = ComicCorrection(balloon, "猫", recognized = "ねこ", updatedAtMillis = 2)
        val other = ComicCorrection(caption, "犬", recognized = "いぬ", updatedAtMillis = 3)
        val state = ComicBookState(corrections = mapOf(0 to listOf(other, made)))
        val revert = ComicStateEdit.RevertCorrection(0, added = listOf(made), removed = listOf(earlier))

        val once = state.applying(revert)
        assertEquals(listOf(other, earlier), once.corrections[0])
        assertEquals(once, once.applying(revert))

        val onlyMade = ComicBookState(corrections = mapOf(0 to listOf(made)))
        val emptied = onlyMade.applying(ComicStateEdit.RevertCorrection(0, added = listOf(made), removed = emptyList()))
        assertNull("A page left with none drops out", emptied.corrections[0])
    }

    // MARK: Unreadable files

    @Test
    fun corruptFileIsKeptAsideAndOnlyTheReadersOwnChangeReplacesIt() {
        val file = stateFile().apply { parentFile!!.mkdirs() }
        val corrupt = "{\"notText\": {\"0\": [{\"x\": ".toByteArray()
        file.writeBytes(corrupt)

        val store = ComicBookStateStore(root)
        assertFalse(store.state(bookId).hasLearnedChanges)
        val health = store.health(bookId) as ComicStateHealth.Degraded
        val copy = health.recoveryCopy!!
        assertEquals(file.name + ".corrupt", copy.name)
        assertArrayEquals(corrupt, copy.readBytes())
        assertArrayEquals("The file itself is left in place", corrupt, file.readBytes())
        assertNull(store.backupState(bookId))

        // What the app records by itself (the direction a file declares, as
        // the reader does at load, or the bookshelf's format change) never
        // replaces it: 2.2.0 read it as empty and wrote over it.
        assertEquals(
            ComicStateCommitResult.Corrupt,
            store.commit(bookId, ComicStateEdit.SetDetectedDirection(ComicReadingDirection.LEFT_TO_RIGHT), userInitiated = false)
        )
        assertEquals(ComicStateCommitResult.Corrupt, store.update(bookId) { it.copy(detectedDirection = ComicReadingDirection.RIGHT_TO_LEFT) })
        assertArrayEquals(corrupt, file.readBytes())

        val editor = ComicStateEditor(bookId, store)
        assertEquals(ComicStateNotice.DEGRADED_ON_OPEN, editor.openingNotice)
        assertTrue(editor.markNotText(0, balloon).isSaved)
        assertEquals(ComicStateHealth.Healthy, store.health(bookId))
        assertNull(editor.openingNotice)
        assertTrue(reopened().isNotText(0, balloon))
        assertArrayEquals("The copy outlives the new save", corrupt, copy.readBytes())
        assertEquals(listOf(copy.name), store.recoveryCopies(bookId).map { it.name })
    }

    @Test
    fun unreadableFileThatCannotBeCopiedIsNeverOverwritten() {
        val file = stateFile().apply { parentFile!!.mkdirs() }
        val corrupt = "not json".toByteArray()
        file.writeBytes(corrupt)
        val files = FaultyFiles().apply { failRecoveryCopies = 2 }
        val store = ComicBookStateStore(root, files)
        val editor = ComicStateEditor(bookId, store)

        val refused = editor.markNotText(0, balloon)
        assertEquals(ComicStateCommitResult.Corrupt, refused.result)
        assertEquals(ComicStateNotice.UNREADABLE, refused.notice)
        assertArrayEquals(corrupt, file.readBytes())
        assertEquals("The edit waits instead of vanishing", 1, store.pendingEdits(bookId).size)

        val saved = editor.retry()
        assertTrue(saved.isSaved)
        assertEquals(listOf(ComicStateEditor.Action.MarkNotText(0, balloon)), saved.applied)
        assertArrayEquals(corrupt, File(file.path + ".corrupt").readBytes())
        assertTrue(reopened().isNotText(0, balloon))
    }

    @Test
    fun olderAndIosStateFilesStillOpen() {
        val file = stateFile().apply { parentFile!!.mkdirs() }
        file.writeText(
            """{"detectedDirection":"comic-rtl","directionOverride":"comic-ttb",
              "notText":{"0":[{"x":0.1,"y":0.1,"width":0.2,"height":0.2}]},
              "corrections":{"1":[{"bounds":{"x":0.2,"y":0.3,"width":0.15,"height":0.2},"text":"猫"}]}}"""
        )
        val store = ComicBookStateStore(root)
        val state = store.state(bookId)
        assertEquals(ComicStateHealth.Healthy, store.health(bookId))
        assertNull("A direction this build does not know reads as none", state.directionOverride)
        assertEquals(ComicReadingDirection.RIGHT_TO_LEFT, state.detectedDirection)
        assertTrue(state.isNotText(0, ComicUnitRect(0.1, 0.1, 0.2, 0.2)))
        assertEquals("猫", state.correction(1, balloon))
        assertNull(state.corrections[1]?.first()?.recognized)
        assertNull(state.updatedAtMillis)
    }

    // MARK: Clearing

    @Test
    fun removingABookDeletesItsStateCopiesAndHalfWrittenFile() {
        val other = "8F0B1C6E-2D7A-4C1B-9E3F-00000000B002"
        val store = ComicBookStateStore(root)
        assertTrue(ComicStateEditor(bookId, store).markNotText(0, balloon).isSaved)
        assertTrue(ComicStateEditor(other, store).markNotText(0, balloon).isSaved)
        File(stateFile().path + ".corrupt").writeText("old")
        File(stateFile().path + ".part").writeText("half")

        store.remove(bookId)

        assertEquals(listOf(stateFile(other).name), File(root, "comic-state").list()!!.toList())
        assertFalse(store.state(bookId).hasLearnedChanges)
        assertTrue(store.state(other).hasLearnedChanges)
    }

    @Test
    fun resetClearsTheRecordsAndTheCopiesOfUnreadableFiles() {
        stateFile().apply { parentFile!!.mkdirs() }.writeText("garbage")
        val store = ComicBookStateStore(root)
        val editor = ComicStateEditor(bookId, store)
        assertTrue(editor.correct(1, balloon, recognized = "a", text = "b").isSaved)
        assertTrue(editor.setDirectionOverride(ComicReadingDirection.LEFT_TO_RIGHT).isSaved)
        assertEquals(1, store.recoveryCopies(bookId).size)

        val reset = editor.resetLearned()
        assertEquals(ComicStateNotice.RESET_SAVED, reset.notice)
        assertTrue(store.recoveryCopies(bookId).isEmpty())
        val state = reopened()
        assertFalse(state.hasLearnedChanges)
        assertEquals("Reset clears 改字 and 误标, not the direction", ComicReadingDirection.LEFT_TO_RIGHT, state.directionOverride)
    }

    // MARK: Geometry that moved

    @Test
    fun correctionFollowsTheSameReadingOnARedrawnBoxAndAmbiguityKeepsAll() {
        val kept = ComicCorrection(balloon, "猫", recognized = "ねこ")
        val state = ComicBookState(corrections = mapOf(0 to listOf(kept)))
        // A newer block finder draws a tighter box: IoU 0.2, not the same box.
        val tighter = ComicUnitRect(0.28, 0.37, 0.06, 0.1)
        assertNull(state.correction(0, tighter))
        assertEquals("猫", state.correction(0, tighter, recognized = "ね こ"))
        assertNull(state.correction(0, tighter, recognized = "いぬ"))
        assertNull(state.correction(1, tighter, recognized = "ねこ"))

        val neighbour = ComicCorrection(ComicUnitRect(0.27, 0.36, 0.15, 0.2), "ネコ", recognized = "ねこ")
        val ambiguous = ComicBookState(corrections = mapOf(0 to listOf(kept, neighbour)))
        assertEquals(ComicCorrectionMatch.Ambiguous, ambiguous.correctionMatch(0, tighter, "ねこ"))
        assertNull(ambiguous.correction(0, tighter, recognized = "ねこ"))
        val (merged, report) = ambiguous.mergingBackup(
            ComicBookState(corrections = mapOf(0 to listOf(ComicCorrection(tighter, "ねこ!", recognized = "ねこ"))))
        )
        assertEquals(1, report.keptBoth)
        assertEquals("Nothing ambiguous is dropped", 3, merged.corrections[0]?.size)
    }

    @Test
    fun remappingPagesKeepsPagesTheMapCannotPlace() {
        val store = ComicBookStateStore(root)
        val editor = ComicStateEditor(bookId, store)
        assertTrue(editor.markNotText(1, caption).isSaved)
        assertTrue(editor.correct(2, balloon, recognized = "a", text = "甲").isSaved)
        assertTrue(editor.correct(9, balloon, recognized = "b", text = "乙").isSaved)

        assertTrue(store.remapPages(bookId) { page -> if (page == 9) null else page + 2 }.isSaved)
        val state = reopened()
        assertTrue(state.isNotText(3, caption))
        assertFalse(state.isNotText(1, caption))
        assertEquals("甲", state.correction(4, balloon))
        assertEquals("乙", state.correction(9, balloon))
    }

    @Test
    fun movingStateToANewBookIdClearsTheOldOne() {
        val newId = "8F0B1C6E-2D7A-4C1B-9E3F-00000000C003"
        val store = ComicBookStateStore(root)
        assertTrue(ComicStateEditor(bookId, store).correct(0, balloon, recognized = "a", text = "甲").isSaved)
        assertTrue(store.commit(newId, ComicStateEdit.SetDetectedDirection(ComicReadingDirection.LEFT_TO_RIGHT), userInitiated = false).isSaved)

        assertTrue(store.moveState(bookId, newId).isSaved)
        val moved = ComicBookStateStore(root)
        assertEquals("甲", moved.state(newId).correction(0, balloon))
        assertEquals(ComicReadingDirection.LEFT_TO_RIGHT, moved.state(newId).detectedDirection)
        assertFalse(moved.state(bookId).hasLearnedChanges)
        assertFalse(stateFile().exists())
    }

    // MARK: Helpers

    private fun stateFile(id: String = bookId) = File(root, "comic-state/${id.lowercase()}.json")

    /** The state as a newly opened app would read it from disk. */
    private fun reopened(id: String = bookId) = ComicBookStateStore(root).state(id)

    /** The disk, with each step of a save able to fail on demand. */
    private class FaultyFiles : ComicStateFiles by DiskComicStateFiles {
        var failTemporaryWrites = 0
        var failReplacements = 0
        var failRecoveryCopies = 0

        override fun writeTemporary(file: File, bytes: ByteArray) {
            if (failTemporaryWrites > 0) {
                failTemporaryWrites--
                // A write that dies halfway leaves a partial file behind.
                file.writeBytes(bytes.copyOf(minOf(3, bytes.size)))
                throw IOException("injected")
            }
            DiskComicStateFiles.writeTemporary(file, bytes)
        }

        override fun replace(temporary: File, target: File) {
            if (failReplacements > 0) {
                failReplacements--
                throw IOException("injected")
            }
            DiskComicStateFiles.replace(temporary, target)
        }

        override fun writeRecoveryCopy(file: File, bytes: ByteArray) {
            if (failRecoveryCopies > 0) {
                failRecoveryCopies--
                throw IOException("injected")
            }
            DiskComicStateFiles.writeRecoveryCopy(file, bytes)
        }
    }
}

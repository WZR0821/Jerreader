package com.jerreader.android.comic

/**
 * A notice about the reader's comic edits (2.2.2), worded as on iOS
 * (`ComicStateNotice` in ComicBookStateStore.swift).
 */
data class ComicStateNotice(val message: String, val action: Action?) {
    enum class Action(val title: String) {
        UNDO("撤销"),
        RETRY("重试")
    }

    companion object {
        fun notTextSaved(undoable: Boolean) = ComicStateNotice("已记住：这里不是字", if (undoable) Action.UNDO else null)

        val CORRECTION_SAVED = ComicStateNotice("已记住改字", null)
        val UNDO_SAVED = ComicStateNotice("已撤销上一次误标", null)
        val RESET_SAVED = ComicStateNotice("已重置本书的改字与误标记录", null)
        val NOT_TEXT_FAILED = ComicStateNotice("“这不是字”没有保存成功", Action.RETRY)
        val CORRECTION_FAILED = ComicStateNotice("改字没有保存成功", Action.RETRY)
        val UNDO_FAILED = ComicStateNotice("撤销没有保存成功", Action.RETRY)
        val RESET_FAILED = ComicStateNotice("重置没有保存成功", Action.RETRY)
        val DIRECTION_FAILED = ComicStateNotice("阅读方向没有保存成功", Action.RETRY)
        val UNREADABLE = ComicStateNotice("本书的漫画记录读不出来，这次没有保存", null)
        val DEGRADED_ON_OPEN = ComicStateNotice("本书的漫画记录损坏，已另存一份；之后的改动会重新记录", null)
    }
}

/** A notice on screen; [serial] tells two equal notices apart. */
data class ComicStateNoticeState(val serial: Long, val notice: ComicStateNotice)

/**
 * The reader's edits of one comic and what to tell them (2.2.2), as iOS
 * `ComicStateEditor`: every edit is saved before the page acts on it, a
 * failed one waits for 重试, and the last 这不是字 can be taken back once.
 * Plain Kotlin, so its behaviour is tested without a device.
 */
class ComicStateEditor(
    val bookId: String,
    private val store: ComicBookStateStore,
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    sealed interface Action {
        data class MarkNotText(val page: Int, val bounds: ComicUnitRect) : Action
        data class Correct(val page: Int, val bounds: ComicUnitRect, val text: String) : Action
        data class UndoNotText(val page: Int, val bounds: ComicUnitRect) : Action
        data object Reset : Action
        data class Direction(val direction: ComicReadingDirection?) : Action
    }

    data class Outcome(
        val result: ComicStateCommitResult,
        /** Edits now on disk whose effect on the page is still to apply, oldest first. */
        val applied: List<Action>,
        val notice: ComicStateNotice?
    ) {
        val isSaved: Boolean get() = result.isSaved
    }

    data class UndoableMark(val page: Int, val bounds: ComicUnitRect)

    /** Edits whose save failed, in the order made. */
    var pending: List<Action> = emptyList()
        private set

    /** The 这不是字 that 撤销 takes back; one only. */
    var undoableMark: UndoableMark? = null
        private set

    /** The notice for the last edit or retry. */
    var notice: ComicStateNotice? = null
        private set

    val state: ComicBookState get() = store.state(bookId)

    /** What to say as the book opens when its file could not be read. */
    val openingNotice: ComicStateNotice?
        get() = if (store.health(bookId) is ComicStateHealth.Degraded) ComicStateNotice.DEGRADED_ON_OPEN else null

    fun markNotText(page: Int, bounds: ComicUnitRect): Outcome =
        run(Action.MarkNotText(page, bounds), ComicStateEdit.MarkNotText(page, bounds))

    /** [recognized]: what was read off the page, kept as the correction's fingerprint. */
    fun correct(page: Int, bounds: ComicUnitRect, recognized: String?, text: String): Outcome = run(
        Action.Correct(page, bounds, text),
        ComicStateEdit.SetCorrection(page, ComicCorrection(bounds, text, recognized, now()))
    )

    /** Takes back the last 这不是字; null when there is none to take back. */
    fun undoLastNotText(): Outcome? {
        val mark = undoableMark ?: return null
        undoableMark = null
        return run(Action.UndoNotText(mark.page, mark.bounds), ComicStateEdit.UnmarkNotText(mark.page, mark.bounds))
    }

    fun resetLearned(): Outcome {
        undoableMark = null
        return run(Action.Reset, ComicStateEdit.ResetLearned)
    }

    fun setDirectionOverride(direction: ComicReadingDirection?): Outcome =
        run(Action.Direction(direction), ComicStateEdit.SetDirectionOverride(direction))

    /** Saves the edits whose save failed; again and again changes nothing more. */
    fun retry(): Outcome = finish(store.retryPending(bookId), attempted = null)

    fun dismissNotice() {
        notice = null
    }

    private fun run(action: Action, edit: ComicStateEdit): Outcome = finish(store.commit(bookId, edit), action)

    private fun finish(result: ComicStateCommitResult, attempted: Action?): Outcome {
        if (result is ComicStateCommitResult.Saved) {
            val applied = pending + listOfNotNull(attempted)
            pending = emptyList()
            for (action in applied) {
                when (action) {
                    is Action.MarkNotText -> {
                        val marked = result.state.notText[action.page].orEmpty().contains(action.bounds)
                        undoableMark = if (marked) UndoableMark(action.page, action.bounds) else null
                    }
                    is Action.UndoNotText, Action.Reset -> {
                        undoableMark = null
                    }
                    is Action.Correct, is Action.Direction -> Unit
                }
            }
            if (Action.Reset in applied) store.discardRecoveryCopies(bookId)
            notice = applied.lastOrNull()?.let { savedNotice(it) }
            return Outcome(result, applied, notice)
        }
        if (attempted != null && attempted !in pending) pending = pending + attempted
        notice = if (result is ComicStateCommitResult.Corrupt) {
            ComicStateNotice.UNREADABLE
        } else {
            (attempted ?: pending.lastOrNull())?.let { failedNotice(it) }
        }
        return Outcome(result, emptyList(), notice)
    }

    private fun savedNotice(action: Action): ComicStateNotice? = when (action) {
        is Action.MarkNotText -> ComicStateNotice.notTextSaved(undoable = undoableMark != null)
        is Action.Correct -> ComicStateNotice.CORRECTION_SAVED
        is Action.UndoNotText -> ComicStateNotice.UNDO_SAVED
        Action.Reset -> ComicStateNotice.RESET_SAVED
        is Action.Direction -> null
    }

    private fun failedNotice(action: Action): ComicStateNotice = when (action) {
        is Action.MarkNotText -> ComicStateNotice.NOT_TEXT_FAILED
        is Action.Correct -> ComicStateNotice.CORRECTION_FAILED
        is Action.UndoNotText -> ComicStateNotice.UNDO_FAILED
        Action.Reset -> ComicStateNotice.RESET_FAILED
        is Action.Direction -> ComicStateNotice.DIRECTION_FAILED
    }
}

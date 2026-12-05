package com.jerreader.android.comic

import kotlin.math.max
import kotlin.math.min

/**
 * A long-press selection on a comic page (2.2.3 §7.2): a run of the pieces
 * (words of horizontal English, otherwise lines or columns) of one located
 * block, [start]..[end] in reading order, with a handle at each end. The
 * pieces never split a glyph: there is no letter-by-letter selection.
 *
 * Plain Kotlin, so its rules are tested without a device.
 */
data class ComicTextSelection(
    val page: Int,
    val target: MangaSelectionTarget,
    /** The long-pressed unit point; the reader finds the block again from it. */
    val anchorX: Double,
    val anchorY: Double,
    val start: Int,
    val end: Int
) {
    enum class Handle { START, END }

    /** Where a handle sits, in unit coordinates of the page, and which way its knob hangs. */
    data class HandleAnchor(val x: Double, val y: Double, val knobBelow: Boolean)

    val from: Int get() = min(start, end)
    val to: Int get() = max(start, end)

    /** The selected pieces in reading order: what is highlighted and read. */
    val rects: List<ComicUnitRect> get() = target.segments.subList(from, to + 1)

    val bounds: ComicUnitRect get() = target.bounds(from, to)

    /** The furigana over the selected pieces (2.5.0): the outline takes them in. */
    val furigana: List<ComicUnitRect>
        get() = target.furigana.filter { it.segment in from..to }.map { it.rect }

    /**
     * A long-pressing finger moved on to [index]: the selection runs from the
     * piece first pressed to there, either way in reading order.
     */
    fun extendedFromPress(index: Int): ComicTextSelection {
        val clamped = index.coerceIn(0, target.segments.lastIndex)
        val pressed = target.index
        return copy(start = min(pressed, clamped), end = max(pressed, clamped))
    }

    /** [handle] dragged on to piece [index]; the two ends never cross. */
    fun moving(handle: Handle, index: Int): ComicTextSelection {
        val clamped = index.coerceIn(0, target.segments.lastIndex)
        return when (handle) {
            Handle.START -> copy(start = min(clamped, to), end = to)
            Handle.END -> copy(start = from, end = max(clamped, from))
        }
    }

    /** One piece more (+1) or less (-1) at [handle]'s end, for TalkBack's actions. */
    fun stepped(handle: Handle, delta: Int): ComicTextSelection = when (handle) {
        Handle.START -> moving(Handle.START, from - delta)
        Handle.END -> moving(Handle.END, to + delta)
    }

    /**
     * Where the two handles sit. Horizontal text: below the start of the
     * first piece and the end of the last. Vertical text (columns read from
     * the right): above the top right of the first column and below the
     * bottom left of the last.
     */
    fun handleAnchors(): Pair<HandleAnchor, HandleAnchor> {
        val first = target.segments[from]
        val last = target.segments[to]
        return if (target.block.isVertical) {
            HandleAnchor(first.x + first.width, first.y, knobBelow = false) to
                HandleAnchor(last.x, last.y + last.height, knobBelow = true)
        } else {
            HandleAnchor(first.x, first.y + first.height, knobBelow = true) to
                HandleAnchor(last.x + last.width, last.y + last.height, knobBelow = true)
        }
    }
}

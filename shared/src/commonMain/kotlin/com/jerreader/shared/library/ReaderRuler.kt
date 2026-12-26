package com.jerreader.shared.library

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The chapter ruler over the reading progress, 3.0.0 SPEC 9.6 and A.5. Pure functions only. The
 * Swift twin is `ReaderRuler` (ReaderRuler.swift); both read shared/parity/reader_ruler.json
 * (rules in that file's `rule`).
 *
 * A "progression" is 0..1 through the book. A "cell" is one of the 61 marks (0..60); a cell
 * position may be fractional (progression * 60). Widths and x are dp (pt on iOS) from the ruler's
 * left edge, times milliseconds.
 */
object ReaderRuler {
    /** The last cell's index; there are `LAST_CELL + 1` cells. */
    const val LAST_CELL = 60

    /** Cells this far from the finger are not raised. */
    const val RAISE_REACH = 7.0

    /** How much taller a cell gets for every cell nearer the finger. */
    const val RAISE_STEP = 0.24
    const val MINIMUM_MARK_SPACING = 2

    /** The present progress slider's thumb and the slop beside it. */
    const val THUMB_SIZE = 22.0
    const val GRAB_SLOP = 14.0
    const val TIP_MINIMUM = 0.12
    const val TIP_MAXIMUM = 0.88
    const val RIFFLE_STEP = 1.1
    const val RIFFLE_INTERVAL = 95.0
    const val SHEET_DURATION = 360.0
    const val MAXIMUM_SHEETS = 3
    const val PAGE_TURNS_TO_FORGET_ORIGIN = 3

    private fun clamped(progression: Double): Double =
        if (progression.isFinite()) min(max(progression, 0.0), 1.0) else 0.0

    fun tick(progression: Double): Int = floor(clamped(progression) * LAST_CELL + 0.5).toInt()

    /** The height factor of [cell]; [finger] is the finger's cell position, null when nobody is dragging. */
    fun scale(cell: Int, finger: Double?): Double {
        if (finger == null) return 1.0
        return 1 + max(0.0, RAISE_REACH - abs(cell - finger)) * RAISE_STEP
    }

    fun percent(progression: Double): Int = floor(clamped(progression) * 100 + 0.5).toInt()

    /** The centre of the little sign over the finger, as a share of the ruler's drawn width from its left. */
    fun tipCentre(progression: Double, mirrored: Boolean = false): Double {
        val centre = min(max(clamped(progression), TIP_MINIMUM), TIP_MAXIMUM)
        return if (mirrored) 1 - centre else centre
    }

    /** [start] is where the entry starts in the book; null while not resolved. */
    data class OutlineEntry(val depth: Int, val start: Double?)

    /**
     * The cells that are drawn long: the chapter starts of the shallowest depth with at least two
     * entries (none: every entry), at least two cells apart, ascending.
     */
    fun marks(outline: List<OutlineEntry>): List<Int> {
        val usable = outline.mapNotNull { entry ->
            val start = entry.start
            if (start != null && start.isFinite() && start >= 0 && start <= 1) entry.depth to start else null
        }
        val level = usable.map { it.first }.distinct().sorted()
            .map { depth -> usable.filter { it.first == depth } }
            .firstOrNull { it.size >= 2 } ?: usable
        val result = mutableListOf<Int>()
        for (cell in level.map { tick(it.second) }.distinct().sorted()) {
            val last = result.lastOrNull()
            if (last != null && cell - last < MINIMUM_MARK_SPACING) continue
            result.add(cell)
        }
        return result
    }

    /** The index of the last start (in reading order) at or before [progression]; null before the first. */
    fun chapterIndex(starts: List<Double>, progression: Double): Int? =
        starts.indexOfLast { it <= progression + 1e-6 }.takeIf { it >= 0 }

    /** Whether going [from] one place [to] another passes a chapter start: one haptic per update. */
    fun crossesChapter(starts: List<Double>, from: Double, to: Double): Boolean {
        val low = min(from, to)
        val high = max(from, to)
        return starts.any { it > low + 1e-9 && it <= high + 1e-9 }
    }

    /**
     * The finger's offset from the current place when the touch can pick it up; null when it is too
     * far, and the touch is ignored until it lifts.
     */
    fun grab(width: Double, value: Double, mirrored: Boolean, startX: Double): Double? {
        val usable = max(width - THUMB_SIZE, 1.0)
        val position = if (mirrored) 1 - clamped(value) else clamped(value)
        val offset = startX - (THUMB_SIZE / 2 + usable * position)
        return offset.takeIf { abs(it) <= THUMB_SIZE / 2 + GRAB_SLOP }
    }

    /** The progression under a finger at [x] that picked up with [grab]. */
    fun dragValue(width: Double, grab: Double, mirrored: Boolean, x: Double): Double {
        val usable = max(width - THUMB_SIZE, 1.0)
        val position = clamped((x - grab - THUMB_SIZE / 2) / usable)
        return if (mirrored) 1 - position else position
    }

    /**
     * Blank sheets turning while dragging. [lastCell] is the finger's cell position at the last
     * sheet (or the touch down), [turning] when each sheet still turning started. A drag starts
     * with `Riffle(lastCell = the finger's cell)`.
     */
    data class Riffle(
        val lastCell: Double,
        val lastSheetMs: Double? = null,
        val turning: List<Double> = emptyList()
    )

    /** [sheetTurnsBack] is null for no new sheet, else whether it turns backwards. */
    data class RiffleStep(val state: Riffle, val sheetTurnsBack: Boolean?)

    fun riffle(state: Riffle, ms: Double, cell: Double, reduceMotion: Boolean = false): RiffleStep {
        val turning = state.turning.filter { ms - it < SHEET_DURATION }
        val waited = state.lastSheetMs?.let { ms - it >= RIFFLE_INTERVAL } ?: true
        if (reduceMotion || abs(cell - state.lastCell) <= RIFFLE_STEP || !waited || turning.size >= MAXIMUM_SHEETS) {
            return RiffleStep(state.copy(turning = turning), null)
        }
        return RiffleStep(Riffle(cell, ms, turning + ms), cell < state.lastCell)
    }

    /**
     * 回到原处: the place left by the first drag. `Origin()` holds nothing, which is also what
     * returning there and closing the book leave behind.
     */
    data class Origin(val place: Double? = null, val pageTurns: Int = 0)

    /** A drag was let go: it started at [from] and lands at [to]. */
    fun dragged(state: Origin, from: Double, to: Double): Origin {
        val place = state.place ?: from
        return if (isACellApart(to, place)) Origin(place) else Origin()
    }

    /** The reader turned a page some other way; the third one forgets. */
    fun pageTurned(state: Origin): Origin {
        if (state.place == null) return state
        val turns = state.pageTurns + 1
        return if (turns >= PAGE_TURNS_TO_FORGET_ORIGIN) Origin() else state.copy(pageTurns = turns)
    }

    /** The N of 回到原处 N%, or null when the pill is not shown. */
    fun originPercent(state: Origin, here: Double, dragging: Boolean = false): Int? {
        val place = state.place
        if (dragging || place == null || !isACellApart(here, place)) return null
        return percent(place)
    }

    private fun isACellApart(a: Double, b: Double): Boolean = abs(a - b) * LAST_CELL >= 1 - 1e-9
}


/** The page edge uses the desk ribbon's 120 Hz damped spring. */
object PageBookmark {
    data class Frame(val length: Double, val tip: Double)

    fun frame(marked: Boolean, change: Int, ms: Int, from: Double = 10.0): Frame {
        fun ease(elapsed: Int, duration: Int): Double {
            val x = (elapsed.toDouble() / duration).coerceIn(0.0, 1.0)
            return x * x * (3 - 2 * x)
        }
        if (change == 0) return Frame(if (marked) 10.0 else 0.0, 0.0)
        if (change < 0) return Frame(from * (1 - ease(ms, 240)), 0.0)
        if (ms >= 520) return Frame(44 - 34 * ease(ms - 1720, 240), 0.0)
        var tip = 0.0
        var velocity = 103.0
        repeat((ms * 120 / 1000).coerceAtLeast(0)) {
            velocity -= (tip * 260 + velocity * 16) / 120
            tip += velocity / 120
        }
        return Frame(44 * ease(ms, 420), tip * (1 - ease(ms - 420, 100)))
    }
}

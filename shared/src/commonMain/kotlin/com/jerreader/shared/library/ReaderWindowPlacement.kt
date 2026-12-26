package com.jerreader.shared.library

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Where the reader's floating window (word card or translation) goes, 2.10.0
 * SPEC 2.3 "位置和大小". One pure function: everything is measured in one call,
 * with no write-back after layout. The Swift twin is `ReaderWindowPlacement`
 * (ReaderWindowPlacement.swift); both read
 * shared/parity/reader_window_placement.json, whose description holds the rules.
 *
 * Units are dp (pt on iOS) in screen coordinates, y down. The rules follow
 * iOS `ReaderTranslationOverlayPlacement` except where SPEC 2.3 says otherwise.
 */
object ReaderWindowPlacement {
    data class Rect(val x: Double, val y: Double, val width: Double, val height: Double) {
        val minX: Double get() = x
        val minY: Double get() = y
        val maxX: Double get() = x + width
        val maxY: Double get() = y + height
        val midX: Double get() = x + width / 2
        val midY: Double get() = y + height / 2

        val isUsable: Boolean
            get() = x.isFinite() && y.isFinite() && width.isFinite() && height.isFinite() && width > 0 && height > 0

        fun intersection(other: Rect): Rect? {
            val left = max(minX, other.minX)
            val top = max(minY, other.minY)
            val right = min(maxX, other.maxX)
            val bottom = min(maxY, other.maxY)
            if (right <= left || bottom <= top) return null
            return Rect(left, top, right - left, bottom - top)
        }
    }

    data class Point(val x: Double, val y: Double)

    data class Size(val width: Double, val height: Double)

    /** The window's two bottom corners, the ones the reader can drag to resize it (3.0.0 SPEC 9.8). */
    enum class Corner(val raw: String) {
        BOTTOM_LEFT("bottomLeft"),
        BOTTOM_RIGHT("bottomRight");

        companion object {
            fun fromRaw(raw: String): Corner? = entries.firstOrNull { it.raw == raw }
        }
    }

    enum class Kind(val raw: String) {
        WORD("word"),
        TRANSLATION("translation");

        companion object {
            fun fromRaw(raw: String): Kind? = entries.firstOrNull { it.raw == raw }
        }
    }

    enum class Edge(val raw: String) {
        ABOVE("above"),
        BELOW("below"),
        LEFT("left"),
        RIGHT("right"),

        /** No usable anchor: the window sits at the top of the safe area. */
        OVERLAY("overlay");

        companion object {
            fun fromRaw(raw: String): Edge? = entries.firstOrNull { it.raw == raw }
        }
    }

    /** Which rectangle the window was placed against. */
    enum class Anchor(val raw: String) {
        SELECTION("selection"),
        FOCUS("focus"),
        NONE("none");

        companion object {
            fun fromRaw(raw: String): Anchor? = entries.firstOrNull { it.raw == raw }
        }
    }

    /**
     * [safe] is where a window may sit, bars already taken off; [focus] the
     * tapped line (the tapped column in vertical writing); [selection] the
     * outer frame of the whole selection; [contentHeight] header plus body;
     * [lockedSide] the edge settled when the content first showed ([lockedAnchor]
     * the rectangle it was measured from); [userOrigin] where the reader
     * dragged the window to; [prefersBelow] null means the side with more room
     * (a tie goes above), as iOS does today; [paragraph] widens the gap to 26.
     * [footerHeight] (2.10.0 R2, R1-窗口-4) is the part of [headerHeight] that is a fixed row under the
     * body (the word window's 发音 / 加入生词本 / 详细, 44): the height cap is raised by it, so that
     * moving the row out of the scrolling body leaves the body as tall as it was. Zero for a window with
     * no such row, and for the translation window, whose own 划线/拷贝 row counts within its cap.
     * Only [shared/parity/reader_window_placement.json]'s `footerCases` use it so far; the Swift twin has
     * not taken it up yet.
     * [userSize] (3.0.0 SPEC 9.8) is the size the reader dragged the window to; null (and a
     * non-finite size) sizes it automatically. With it the window is that size, held between
     * 200 x 108 and the safe area, its top left at [userOrigin] (null: where the automatic window
     * starts), and it is not moved off the selection.
     */
    data class Input(
        val screenWidth: Double,
        val screenHeight: Double,
        val safe: Rect,
        val focus: Rect,
        val selection: Rect,
        val vertical: Boolean = false,
        val kind: Kind = Kind.TRANSLATION,
        val contentHeight: Double,
        val headerHeight: Double,
        val lineHeight: Double,
        val contentWidth: Double = 240.0,
        val lockedSide: Edge? = null,
        val lockedAnchor: Anchor? = null,
        val userOrigin: Point? = null,
        val prefersBelow: Boolean? = null,
        val paragraph: Boolean = false,
        val footerHeight: Double = 0.0,
        val userSize: Size? = null
    )

    /**
     * [bodyVisibleHeight] is the window less its header, a whole number of
     * lines whenever the body scrolls; [needsScroll] says the content is taller
     * than the window (scroll inside, fade the foot).
     */
    data class Output(
        val frame: Rect,
        val edge: Edge,
        val anchor: Anchor,
        val bodyVisibleHeight: Double,
        val needsScroll: Boolean
    )

    const val MINIMUM_HEIGHT = 108.0

    /** The narrowest a window the reader resizes may get (SPEC 9.8). */
    const val USER_MINIMUM_WIDTH = 200.0
    const val TRANSLATION_MAXIMUM_WIDTH = 320.0
    const val TRANSLATION_SCREEN_MARGIN = 32.0
    const val WORD_MINIMUM_WIDTH = 200.0
    const val WORD_MAXIMUM_WIDTH = 280.0
    const val SIDE_WIDTH = 220.0
    const val MINIMUM_SIDE_WIDTH = 144.0
    const val HORIZONTAL_MARGIN = 16.0
    const val VERTICAL_HORIZONTAL_MARGIN = 12.0
    const val VERTICAL_GAP = 12.0
    const val WORD_GAP = 18.0
    const val PARAGRAPH_GAP = 26.0
    private const val EPSILON = 1e-9

    fun maximumHeight(kind: Kind, screenHeight: Double): Double = when (kind) {
        Kind.TRANSLATION -> min(max(screenHeight * 0.38, 260.0), 300.0)
        Kind.WORD -> screenHeight / 3
    }

    private class Fit(val height: Double, val body: Double, val scrolls: Boolean)

    fun place(input: Input): Output {
        val screenWidth = max(input.screenWidth, 1.0)
        val screenHeight = max(input.screenHeight, 1.0)
        val screen = Rect(0.0, 0.0, screenWidth, screenHeight)
        val safe = if (input.safe.isUsable) input.safe else screen
        val safeHeight = max(safe.height, 1.0)
        val minHeight = min(MINIMUM_HEIGHT, safeHeight)
        val cap = min(max(maximumHeight(input.kind, screenHeight) + max(input.footerHeight, 0.0), minHeight), safeHeight)
        val bounds = movementBounds(safe, screenWidth, input.vertical)
        val left = bounds.minX
        val right = bounds.maxX
        val header = max(input.headerHeight, 0.0)
        val line = max(input.lineHeight, 1.0)
        val content = max(input.contentHeight, 0.0)
        val gap = if (input.vertical) VERTICAL_GAP else if (input.paragraph) PARAGRAPH_GAP else WORD_GAP

        // The height the window takes when `budget` points are free: the
        // content, or the budget (at most the cap) cut to whole body lines.
        fun fit(budget: Double): Fit {
            val limit = max(min(budget, cap), minHeight)
            if (content <= limit + EPSILON) {
                val height = max(content, minHeight)
                return Fit(height, max(height - header, 0.0), false)
            }
            val fitting = floor((limit - header) / line + EPSILON)
            val required = ceil((minHeight - header) / line - EPSILON)
            val lines = max(max(fitting, required), 1.0)
            val height = min(header + lines * line, safeHeight)
            return Fit(height, max(height - header, 0.0), true)
        }
        val whole = fit(cap)

        fun widthFor(kind: Kind): Double {
            val wanted = when (kind) {
                Kind.TRANSLATION -> min(max(screenWidth - TRANSLATION_SCREEN_MARGIN, 1.0), TRANSLATION_MAXIMUM_WIDTH)
                Kind.WORD -> min(max(input.contentWidth, WORD_MINIMUM_WIDTH), WORD_MAXIMUM_WIDTH)
            }
            return min(wanted, max(right - left, 1.0))
        }

        fun clampX(x: Double, width: Double): Double = min(max(x, left), max(left, right - width))
        fun clampY(y: Double, height: Double): Double = min(max(y, safe.minY), max(safe.minY, safe.maxY - height))

        fun usable(rect: Rect): Rect? = if (rect.isUsable) rect.intersection(screen) else null
        val selectionRect = usable(input.selection)
        val focusRect = usable(input.focus)
        val selectionAnchor = selectionRect ?: focusRect
        val focusAnchor = focusRect ?: selectionRect

        fun roomAbove(a: Rect): Double = max(a.minY - gap - safe.minY, 0.0)
        fun roomBelow(a: Rect): Double = max(safe.maxY - gap - a.maxY, 0.0)

        // Above or below `anchor`, growing away from it; the near edge stays
        // put while the content streams in, and a safe edge shifts it whole.
        fun stacked(anchor: Rect, name: Anchor, below: Boolean, centerX: Double, width: Double): Output {
            val room = if (below) roomBelow(anchor) else roomAbove(anchor)
            val sized = fit(max(room, minHeight))
            val top = if (below) anchor.maxY + gap else anchor.minY - gap - sized.height
            return Output(
                frame = Rect(clampX(centerX - width / 2, width), clampY(top, sized.height), width, sized.height),
                edge = if (below) Edge.BELOW else Edge.ABOVE,
                anchor = name,
                bodyVisibleHeight = sized.body,
                needsScroll = sized.scrolls
            )
        }

        // Rule 3: the whole selection first, then the tapped line, then the
        // roomier side of the tapped line, shrunk to it.
        fun chooseStacked(centerX: Double, width: Double, useSelectionFirst: Boolean): Output {
            val candidates = buildList {
                if (useSelectionFirst && selectionRect != null) add(Anchor.SELECTION to selectionRect)
                if (focusAnchor != null) add(Anchor.FOCUS to focusAnchor)
            }
            for ((name, anchor) in candidates) {
                val above = roomAbove(anchor)
                val below = roomBelow(anchor)
                val aboveFits = above >= whole.height
                val belowFits = below >= whole.height
                if (!aboveFits && !belowFits) continue
                val placeBelow = if (aboveFits && belowFits) input.prefersBelow ?: (below > above) else belowFits
                return stacked(anchor, name, placeBelow, centerX, width)
            }
            val anchor = focusAnchor ?: screen
            val above = roomAbove(anchor)
            val below = roomBelow(anchor)
            val placeBelow = if (above == below) input.prefersBelow ?: false else below > above
            return stacked(anchor, Anchor.FOCUS, placeBelow, centerX, width)
        }

        fun side(anchor: Rect, onLeft: Boolean, width: Double): Output {
            val sized = whole
            val x = if (onLeft) anchor.minX - gap - width else anchor.maxX + gap
            return Output(
                frame = Rect(clampX(x, width), clampY(anchor.midY - sized.height / 2, sized.height), width, sized.height),
                edge = if (onLeft) Edge.LEFT else Edge.RIGHT,
                anchor = Anchor.FOCUS,
                bodyVisibleHeight = sized.body,
                needsScroll = sized.scrolls
            )
        }

        fun overlay(): Output {
            val width = widthFor(input.kind)
            return Output(
                frame = Rect(clampX(screenWidth / 2 - width / 2, width), clampY(safe.minY, whole.height), width, whole.height),
                edge = Edge.OVERLAY,
                anchor = Anchor.NONE,
                bodyVisibleHeight = whole.body,
                needsScroll = whole.scrolls
            )
        }

        fun placeHorizontal(): Output {
            val width = widthFor(input.kind)
            val centerSource = if (input.kind == Kind.WORD) focusAnchor else selectionAnchor
            val centerX = (centerSource ?: screen).midX
            val locked = input.lockedSide
            if (locked == Edge.ABOVE || locked == Edge.BELOW) {
                val below = locked == Edge.BELOW
                val name: Anchor
                val anchor: Rect
                if (input.lockedAnchor == Anchor.FOCUS && focusAnchor != null) {
                    name = Anchor.FOCUS
                    anchor = focusAnchor
                } else if (input.lockedAnchor == Anchor.SELECTION && selectionAnchor != null) {
                    name = Anchor.SELECTION
                    anchor = selectionAnchor
                } else if (selectionAnchor != null &&
                    (if (below) roomBelow(selectionAnchor) else roomAbove(selectionAnchor)) >= minHeight
                ) {
                    name = Anchor.SELECTION
                    anchor = selectionAnchor
                } else {
                    name = Anchor.FOCUS
                    anchor = focusAnchor ?: screen
                }
                return stacked(anchor, name, below, centerX, width)
            }
            if (locked == Edge.OVERLAY) return overlay()
            return chooseStacked(centerX, width, useSelectionFirst = true)
        }

        fun placeVertical(): Output {
            val anchor = focusAnchor ?: screen
            val roomLeft = max(anchor.minX - gap - left, 0.0)
            val roomRight = max(right - gap - anchor.maxX, 0.0)
            val stackedWidth = widthFor(input.kind)

            when (input.lockedSide) {
                Edge.LEFT, Edge.RIGHT -> {
                    val onLeft = input.lockedSide == Edge.LEFT
                    val room = if (onLeft) roomLeft else roomRight
                    if (room >= MINIMUM_SIDE_WIDTH) return side(anchor, onLeft, min(SIDE_WIDTH, floor(room)))
                }
                Edge.ABOVE, Edge.BELOW ->
                    return stacked(anchor, Anchor.FOCUS, input.lockedSide == Edge.BELOW, anchor.midX, stackedWidth)
                Edge.OVERLAY -> return overlay()
                null -> Unit
            }

            val leftFits = roomLeft >= SIDE_WIDTH
            val rightFits = roomRight >= SIDE_WIDTH
            if (leftFits || rightFits) {
                val onLeft = if (leftFits && rightFits) roomLeft >= roomRight else leftFits
                return side(anchor, onLeft, SIDE_WIDTH)
            }
            if (max(roomLeft, roomRight) >= MINIMUM_SIDE_WIDTH) {
                val onLeft = roomLeft >= roomRight
                return side(anchor, onLeft, floor(if (onLeft) roomLeft else roomRight))
            }
            // Neither side holds even 144: above or below the column, never on it.
            return chooseStacked(anchor.midX, stackedWidth, useSelectionFirst = false)
        }

        val initial = when {
            selectionAnchor == null -> overlay()
            input.vertical -> placeVertical()
            else -> placeHorizontal()
        }

        // Preserve a stable edge until it obscures the expanded selection.
        fun avoiding(a: Rect, name: Anchor): Output? {
            val above = roomAbove(a)
            val below = roomBelow(a)
            val l = a.minX - gap - left
            val r = right - gap - a.maxX
            fun lateral(): Output? {
                if (max(l, r) < MINIMUM_SIDE_WIDTH) return null
                val onLeft = when (input.lockedSide) {
                    Edge.LEFT -> l >= MINIMUM_SIDE_WIDTH
                    Edge.RIGHT -> r < MINIMUM_SIDE_WIDTH
                    else -> l >= r
                }
                return side(a, onLeft, min(SIDE_WIDTH, floor(if (onLeft) l else r))).copy(anchor = name)
            }
            if (input.vertical) lateral()?.let { return it }
            val down = when (input.lockedSide) {
                Edge.BELOW -> below >= minHeight
                Edge.ABOVE -> above < minHeight
                else -> below > above
            }
            if (max(above, below) >= minHeight) {
                val center = if (input.kind == Kind.WORD) focusAnchor?.midX ?: a.midX else a.midX
                val candidate = stacked(a, name, down, center, widthFor(input.kind))
                if (candidate.frame.intersection(a) == null) return candidate
            }
            return lateral()
        }
        val placed = if (selectionAnchor != null && initial.frame.intersection(selectionAnchor) != null) {
            avoiding(selectionAnchor, Anchor.SELECTION)
                ?: focusAnchor?.takeIf { initial.frame.intersection(it) != null }?.let { avoiding(it, Anchor.FOCUS) }
                ?: initial
        } else initial

        // A size of the reader's own: exactly that, within the safe area. The
        // edge and anchor stay the automatic ones.
        val size = input.userSize
        if (size != null && size.width.isFinite() && size.height.isFinite()) {
            val origin = input.userOrigin ?: Point(placed.frame.x, placed.frame.y)
            val frame = userFrame(size, origin, bounds)
            return placed.copy(
                frame = frame,
                bodyVisibleHeight = max(frame.height - header, 0.0),
                needsScroll = content > frame.height + EPSILON
            )
        }

        val origin = input.userOrigin ?: return placed
        val moved = placed.frame.copy(
            x = clampX(origin.x, placed.frame.width),
            y = clampY(origin.y, placed.frame.height)
        )
        return placed.copy(frame = settledFrame(moved, safe, left, right, input.selection, input.focus))
    }

    /** Same bounds for moving and resizing. Larger safe insets already include the screen margin. */
    fun movementBounds(safe: Rect, screenWidth: Double, vertical: Boolean): Rect {
        val margin = if (vertical) VERTICAL_HORIZONTAL_MARGIN else HORIZONTAL_MARGIN
        val left = max(safe.minX, margin)
        val right = min(safe.maxX, screenWidth - margin)
        return if (right > left) Rect(left, safe.minY, right - left, safe.height) else safe
    }

    /**
     * The rectangle of a window whose size the reader chose (SPEC 9.8): not below 200 x 108, not
     * past [safe] (which wins when it is smaller than that), moved only as far as needed to be
     * inside [safe].
     */
    fun userFrame(size: Size, origin: Point, safe: Rect): Rect {
        val width = min(max(size.width, USER_MINIMUM_WIDTH), max(safe.width, 1.0))
        val height = min(max(size.height, MINIMUM_HEIGHT), max(safe.height, 1.0))
        return Rect(
            x = min(max(origin.x, safe.minX), max(safe.minX, safe.maxX - width)),
            y = min(max(origin.y, safe.minY), max(safe.minY, safe.maxY - height)),
            width = width,
            height = height
        )
    }

    /**
     * Where a corner drag puts the window: [start] is its frame when the drag began and [dx] / [dy]
     * the finger's whole movement since then (not the last step). The opposite top corner stays put;
     * only a window that has to grow to the minimum (a narrow side window at the screen's edge) is
     * pushed back inside [safe]. The result goes back in as `userOrigin` and `userSize`.
     */
    fun resized(start: Rect, corner: Corner, dx: Double, dy: Double, safe: Rect): Rect {
        if (!start.isUsable || !safe.isUsable) return start
        val moveX = if (dx.isFinite()) dx else 0.0
        val moveY = if (dy.isFinite()) dy else 0.0
        val dragsRight = corner == Corner.BOTTOM_RIGHT
        val minimumWidth = min(USER_MINIMUM_WIDTH, safe.width)
        val widest = if (dragsRight) safe.maxX - start.minX else start.maxX - safe.minX
        val width = min(
            max(start.width + if (dragsRight) moveX else -moveX, minimumWidth),
            max(widest, minimumWidth)
        )
        val minimum = min(MINIMUM_HEIGHT, safe.height)
        val height = min(max(start.height + moveY, minimum), max(safe.maxY - start.minY, minimum))
        return userFrame(
            Size(width, height),
            Point(if (dragsRight) start.minX else start.maxX - width, start.minY),
            safe
        )
    }

    // Dragging keeps the measured size. On release, one axis is enough to
    // clear a rectangle. Clamp the gap too, so an exact fit remains usable.
    fun settledFrame(moved: Rect, safe: Rect, left: Double, right: Double, selection: Rect, focus: Rect): Rect {
        fun clear(anchor: Rect): Rect? {
            if (!anchor.isUsable) return null
            if (moved.intersection(anchor) == null) return moved
            return listOf(
                moved.copy(y = max(safe.minY, anchor.minY - moved.height - 2)),
                moved.copy(y = min(safe.maxY - moved.height, anchor.maxY + 2)),
                moved.copy(x = max(left, anchor.minX - moved.width - 2)),
                moved.copy(x = min(right - moved.width, anchor.maxX + 2))
            ).filter { it.intersection(anchor) == null }
                .minByOrNull { kotlin.math.abs(it.x - moved.x) + kotlin.math.abs(it.y - moved.y) }
        }
        return clear(selection) ?: clear(focus) ?: moved
    }
}

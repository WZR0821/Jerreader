package com.jerreader.android.reader

import android.graphics.RectF
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import com.jerreader.shared.library.ReaderWindowPlacement
import com.jerreader.shared.ui.TranslationCardScrollProbe
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 窗口位置 (2.10.0): what [ReaderWindowPlacement] is given, in pixels of the
 * floating layer (the pure function reads dp, so [density] converts). The
 * rules live in the pure function and its parity cases; this only gathers the
 * inputs and carries the old callers' exceptions (the window above the
 * keyboard, 顶部悬浮, an open AI answer) by swapping the limit and clamping.
 */
class ReaderWindowLayoutRequest(
    val density: Float,
    val layerWidthPx: Float,
    val layerHeightPx: Float,
    /** The area a window may use: the layer less the bars, the keyboard and the edge gap. */
    val safe: RectF,
    /** The tapped line or column (the whole selection when only that is known). */
    val focus: RectF,
    /** The selection's outer frame. */
    val selection: RectF,
    val vertical: Boolean,
    val kind: ReaderWindowPlacement.Kind,
    /** The header and the action row: what does not scroll. */
    val fixedHeightDp: Double,
    /** The part of [fixedHeightDp] that is a fixed row the cap grows by (the word window's actions, 44); 0 for none. */
    val footerDp: Double = 0.0,
    val lineHeightDp: Double,
    val contentWidthDp: Double = 240.0,
    val paragraph: Boolean = false,
    /** The reader's own place for the window (top left, px), after a drag. */
    val dragging: Boolean = false,
    val userOriginPx: androidx.compose.ui.geometry.Offset? = null,
    /** An open AI answer or 原文 lets a window grow to this many dp (half the safe area). */
    val raisedLimitDp: Double? = null,
    /** 追问 has the keyboard: the window sits on the bottom of [safe], which ends above it. */
    val aboveKeyboard: Boolean = false,
    /** 顶部悬浮: the window sits on the top of [safe]. */
    val atTop: Boolean = false,
    /** Only the adjustment popup has reserved space within the reader. */
    val panelOpen: Boolean = false,
    /** The size the reader dragged the window to (dp, 3.0.0 SPEC 9.8); its place is [userOriginPx]. */
    val userSize: ReaderWindowPlacement.Size? = null
)

/** What one window remembers between passes: the side it was first put on, and the height it was last measured at. */
class ReaderWindowLayoutState {
    var lockedSide: ReaderWindowPlacement.Edge? = null
    var lockedAnchor: ReaderWindowPlacement.Anchor? = null
    private var lockKey: Any? = null
    private val lastSafe = RectF()

    /** The area of the latest pass (px): what a corner drag stays within. */
    val safeArea: RectF get() = lastSafe

    /** A bound for the next measurement (px); content taller than it scrolls, and it follows the placed height. */
    var heightHintPx by mutableIntStateOf(Int.MAX_VALUE)

    /** Where the window was last placed (px, layer coordinates) and what it may be dragged within. */
    var placedX = 0f
    var placedY = 0f
    var minX = 0f
    var maxX = 0f
    var minY = 0f
    var maxY = 0f
    var placedWidthPx = 0
    var placedHeightPx = 0
    var placedEdge: ReaderWindowPlacement.Edge = ReaderWindowPlacement.Edge.OVERLAY

    fun reset() {
        lockedSide = null
        lockedAnchor = null
        lockKey = null
        heightHintPx = Int.MAX_VALUE
    }

    internal fun relockIfAnchorMoved(key: Any, safe: RectF, openingPanel: Boolean) {
        if (lockKey == key && lastSafe == safe) return
        // Reserving an empty strip for the popup must not move a fitting
        // card to the other side of the selection. Keep measuring against
        // the smaller safe area so later content still cannot cover it.
        val keepSide = openingPanel && lockKey == key && lastSafe.contains(safe) &&
            placedWidthPx > 0 && placedHeightPx > 0 &&
            safe.contains(placedX, placedY, placedX + placedWidthPx, placedY + placedHeightPx)
        lastSafe.set(safe)
        if (!keepSide) {
            lockKey = key
            heightHintPx = Int.MAX_VALUE
            lockedSide = null
            lockedAnchor = null
        }
    }
}

internal fun RectF.toRect(density: Float) = ReaderWindowPlacement.Rect(
    x = (left / density).toDouble(), y = (top / density).toDouble(),
    width = (width() / density).toDouble(), height = (height() / density).toDouble()
)

/**
 * Places the window it is on: measured once at a bound, its height worked out
 * from what the body would need (the body's scroll state says how much more
 * than it shows it holds, [TranslationCardScrollProbe]), placed by
 * [ReaderWindowPlacement]. When the placed height differs from the measured
 * one (a bound was too generous, or room is short) the bound follows it and
 * the next pass is exact; the pass in between shows the window, anchored on
 * the edge facing the text, at the height it was measured at.
 */
fun Modifier.readerWindowPlacement(
    state: ReaderWindowLayoutState,
    request: () -> ReaderWindowLayoutRequest,
    probe: TranslationCardScrollProbe?,
    onPlaced: (x: Int, y: Int, width: Int, height: Int) -> Unit = { _, _, _, _ -> }
): Modifier = layout { measurable, constraints ->
    val req = request()
    val d = req.density
    val screenH = (req.layerHeightPx / d).toDouble()
    val safeRect = req.safe.toRect(d)
    val focus = req.focus.toRect(d)
    val selection = req.selection.toRect(d)
    state.relockIfAnchorMoved(
        listOf(req.selection.toShortString(), req.focus.toShortString(), req.vertical, req.kind, req.raisedLimitDp),
        req.safe, req.panelOpen && !req.aboveKeyboard && req.userOriginPx == null
    )
    val fixed = req.fixedHeightDp
    fun input(contentDp: Double) = ReaderWindowPlacement.Input(
        screenWidth = (req.layerWidthPx / d).toDouble(),
        screenHeight = screenH,
        safe = safeRect,
        focus = focus,
        selection = selection,
        vertical = req.vertical,
        kind = req.kind,
        contentHeight = contentDp,
        headerHeight = fixed,
        lineHeight = req.lineHeightDp,
        contentWidth = req.contentWidthDp,
        lockedSide = state.lockedSide,
        lockedAnchor = state.lockedAnchor,
        // Determine usable height at the selection before applying the user's drag,
        // as in ReaderWindowLayout.swift. Moving away must not grow a cramped card.
        userOrigin = null,
        paragraph = req.paragraph,
        footerHeight = req.footerDp
    )
    // A size of the reader's own, as iOS: the placement's frame as it is. No raised limit,
    // 顶部悬浮, margin clamp or settling, keyboard or not, and no side is locked from this pass.
    val own = req.userSize
    if (own != null) {
        val origin = req.userOriginPx?.let {
            ReaderWindowPlacement.Point((it.x / d).toDouble(), (it.y / d).toDouble())
        }
        val out = ReaderWindowPlacement.place(input(108.0).copy(userOrigin = origin, userSize = own))
        val width = (out.frame.width * d).roundToInt().coerceIn(0, constraints.maxWidth)
        val height = (out.frame.height * d).roundToInt().coerceIn(0, constraints.maxHeight)
        val placeable = measurable.measure(Constraints.fixed(width, height))
        val x = (out.frame.x * d).roundToInt()
        val y = (out.frame.y * d).roundToInt()
        state.placedX = x.toFloat()
        state.placedY = y.toFloat()
        state.placedWidthPx = width
        state.placedHeightPx = height
        state.placedEdge = out.edge
        state.minX = req.safe.left
        state.maxX = max(state.minX, req.safe.right - width)
        state.minY = req.safe.top
        state.maxY = max(state.minY, req.safe.bottom - height)
        onPlaced(x, y, width, height)
        return@layout layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(x, y) }
    }
    // The width first (a vertical page's side window narrows to its room),
    // with the least height: the width does not depend on the text.
    val widthPx = (ReaderWindowPlacement.place(input(108.0)).frame.width * d).roundToInt()
        .coerceIn(0, constraints.maxWidth)
    val capDp = max(
        ReaderWindowPlacement.maximumHeight(req.kind, screenH) + req.footerDp,
        req.raisedLimitDp ?: 0.0
    )
    val boundPx = min(min((capDp * d).roundToInt(), req.safe.height().roundToInt().coerceAtLeast(1)), state.heightHintPx)
    val placeable = measurable.measure(
        Constraints(minWidth = widthPx, maxWidth = widthPx, minHeight = 0, maxHeight = boundPx.coerceAtLeast(0))
    )
    val contentDp = (placeable.height + (probe?.hiddenPx ?: 0)) / d.toDouble()
    var out = ReaderWindowPlacement.place(input(contentDp))
    if (state.lockedSide == null && out.edge != ReaderWindowPlacement.Edge.OVERLAY) {
        state.lockedSide = out.edge
        state.lockedAnchor = out.anchor
    }
    var frame = out.frame
    // An open AI answer lifts the limit on the side already chosen.
    req.raisedLimitDp?.let { raised ->
        if (out.needsScroll && raised > frame.height) {
            val room = when (out.edge) {
                ReaderWindowPlacement.Edge.ABOVE -> frame.maxY - safeRect.minY
                ReaderWindowPlacement.Edge.BELOW -> safeRect.maxY - frame.minY
                else -> safeRect.height
            }
            val limit = min(raised, room).coerceAtLeast(frame.height)
            val line = max(1.0, req.lineHeightDp)
            val grown = if (contentDp <= limit) contentDp else
                max(frame.height, fixed + kotlin.math.floor((limit - fixed) / line) * line)
            val y = when (out.edge) {
                ReaderWindowPlacement.Edge.ABOVE -> frame.maxY - grown
                ReaderWindowPlacement.Edge.LEFT, ReaderWindowPlacement.Edge.RIGHT -> frame.y - (grown - frame.height) / 2
                else -> frame.y
            }
            frame = ReaderWindowPlacement.Rect(
                frame.x, y.coerceIn(safeRect.minY, max(safeRect.minY, safeRect.maxY - grown)), frame.width, grown
            )
        }
    }
    if (req.atTop && !req.vertical) {
        // 顶部悬浮 is a preference, not permission to cover the sentence being translated
        // (iOS ReaderWindowLayout.swift, the same rule): the top of the safe area when that is
        // clear of the selection, else wherever the placement put the window.
        val gap = if (req.paragraph) ReaderWindowPlacement.PARAGRAPH_GAP else ReaderWindowPlacement.WORD_GAP
        val anchor = if (selection.isUsable) selection else focus
        val atTop = frame.copy(y = safeRect.minY)
        val covers = anchor.isUsable && atTop.intersection(
            ReaderWindowPlacement.Rect(
                anchor.x - gap, anchor.y - gap, anchor.width + 2 * gap, anchor.height + 2 * gap
            )
        ) != null
        if (!covers) frame = atTop
    }
    req.userOriginPx?.takeUnless { req.aboveKeyboard }?.let { origin ->
        val margin = if (req.vertical) 12.0 else 16.0
        val left = max(margin, safeRect.minX)
        val right = max(left, min(safeRect.maxX, req.layerWidthPx / d.toDouble() - margin))
        val moved = frame.copy(
            x = (origin.x / d).toDouble().coerceIn(left, max(left, right - frame.width)),
            y = (origin.y / d).toDouble().coerceIn(safeRect.minY, max(safeRect.minY, safeRect.maxY - frame.height))
        )
        frame = if (req.dragging) moved else ReaderWindowPlacement.settledFrame(
            moved, safeRect, left, right, selection, focus
        )
    }
    val placedHeightPx = (frame.height * d).roundToInt()
    if (kotlin.math.abs(placedHeightPx - placeable.height) > 1 && placedHeightPx != state.heightHintPx) {
        state.heightHintPx = placedHeightPx
    }
    // While the bound catches up, keep the edge that faces the text where it will be.
    val shownHeight = placeable.height
    val x = (frame.x * d).roundToInt()
    var y = (frame.y * d).roundToInt()
    if (shownHeight != placedHeightPx && out.edge == ReaderWindowPlacement.Edge.ABOVE) {
        y += placedHeightPx - shownHeight
    }
    state.placedX = x.toFloat()
    state.placedY = y.toFloat()
    state.placedWidthPx = placeable.width
    state.placedHeightPx = shownHeight
    state.placedEdge = out.edge
    val margin = (if (req.vertical) 12f else 16f) * d
    state.minX = max(margin, req.safe.left)
    state.maxX = max(state.minX, min(req.safe.right, req.layerWidthPx - margin) - placeable.width)
    state.minY = req.safe.top
    state.maxY = max(req.safe.top, req.safe.bottom - shownHeight)
    onPlaced(x, y, placeable.width, shownHeight)
    layout(constraints.maxWidth, constraints.maxHeight) {
        placeable.place(x, y)
    }
}

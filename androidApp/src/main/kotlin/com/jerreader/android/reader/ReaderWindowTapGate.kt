package com.jerreader.android.reader

import com.jerreader.shared.translation.ReaderEdgeMode
import com.jerreader.shared.library.ReaderTapArbitration

/**
 * What the book's taps do while a window may be open (2.10.0 SPEC 2.4). Every
 * tap Readium reports goes through here first: [ReaderTapArbitration] decides
 * it (the rules are shared/parity/reader_tap_arbitration.json, the same as
 * iOS). The edge preference restricts the candidate zone first. In blank-only
 * mode a hit test has to confirm the tap before we permit a page turn.
 *
 * What Readium's tap does not tell: whether the finger moved, how long it was
 * down and where it went down (Readium already filters those before it calls
 * a tap a tap), so those are passed as an ordinary tap; and where the window
 * is (the window is a view above the page that takes its own touches, so a tap
 * that reaches the page is always outside it).
 *
 * The three times the function's protection windows need are stamped by the
 * reader: a page that has just turned or scrolled ([noteScrollOrPageEnded]), a
 * long press ([noteLongPress]) and a window that has just closed
 * ([noteWindowClosed]).
 */
class ReaderWindowTapGate(
    /** Whether a window (translation or word) is on screen. */
    private val isWindowOpen: () -> Boolean,
    private val outsideTap: () -> ReaderTapArbitration.OutsideTapSetting,
    /** Whether the reader's bars are on screen; it changes no action. */
    private val barsVisible: () -> Boolean = { false },
    /** The page is scrolling rather than paginated. */
    private val isScrollMode: () -> Boolean,
    /** Readium's page turns are off while the book scrolls ([ReaderActivity.scrollModeBlocksPageTurns]). */
    private val scrollPageTurnsDisabled: () -> Boolean,
    private val isRightToLeft: () -> Boolean,
    private val isVertical: () -> Boolean,
    private val closeWindow: () -> Unit,
    private val pageBackward: () -> Unit,
    private val pageForward: () -> Unit,
    /** Whose edges: the book's (84 dp or 22%) or the PDF's, which the function gives the same. */
    private val surface: ReaderTapArbitration.Surface = ReaderTapArbitration.Surface.BOOK,
    private val clock: () -> Long = { android.os.SystemClock.uptimeMillis() },
    private val mode: (() -> ReaderEdgeMode)? = null
) {
    /** Test evidence: how many taps came here and what the last was decided as. */
    internal var handledForTesting = 0
        private set
    internal var lastActionForTesting: ReaderTapArbitration.Action? = null
        private set
    internal var lastInputForTesting: String = ""
        private set

    private var scrollEndedAt: Long? = null
    private var longPressAt: Long? = null
    private var windowClosedAt: Long? = null

    fun noteScrollOrPageEnded() {
        scrollEndedAt = clock()
    }

    fun noteLongPress() {
        longPressAt = clock()
    }

    fun noteWindowClosed() {
        windowClosedAt = clock()
    }

    private fun since(stamp: Long?, now: Long): Double? = stamp?.let { (now - it).toDouble() }

    /**
     * The input the function reads for a tap at [xDp] in a view [viewWidthDp]
     * wide. [tapTranslate] is 轻点翻译 and [edgeTapNoPageTurn] its 禁用点按翻页.
     * [hit] is what the finger is on: the page cannot say before the word
     * lookup runs, so the caller passes the kind it is about to try (a word, or
     * text to translate); that decides nothing but which of lookup and
     * translate the answer names.
     */
    internal fun inputFor(
        xDp: Double,
        viewWidthDp: Double,
        tapTranslate: Boolean,
        edgeTapNoPageTurn: Boolean,
        hit: ReaderTapArbitration.Hit,
        now: Long = clock()
    ) = ReaderTapArbitration.Input(
        windowOpen = isWindowOpen(),
        inWindow = false,
        outsideTapSetting = outsideTap(),
        hasSelection = false,
        barsVisible = barsVisible(),
        readingMode = if (isScrollMode()) ReaderTapArbitration.ReadingMode.SCROLL else ReaderTapArbitration.ReadingMode.PAGED,
        vertical = isVertical(),
        pageDirection = if (isRightToLeft()) ReaderTapArbitration.PageDirection.RIGHT_TO_LEFT
        else ReaderTapArbitration.PageDirection.LEFT_TO_RIGHT,
        surface = surface,
        x = xDp,
        startX = xDp,
        viewWidth = viewWidthDp,
        hit = hit,
        msSinceScrollEnd = since(scrollEndedAt, now),
        msSinceLongPress = since(longPressAt, now),
        msSinceWindowClosed = since(windowClosedAt, now),
        moved = false,
        holdMs = 0.0,
        fingers = 1,
        tapTranslate = tapTranslate,
        edgeTapNoPageTurn = edgeTapNoPageTurn,
        scrollPageTurnDisabled = scrollPageTurnsDisabled()
    )

    /**
     * Decides the tap and carries out what is not the caller's own business:
     * closing the window, turning the page. The caller goes on only for
     * [ReaderTapArbitration.Action.TRANSLATE], [ReaderTapArbitration.Action.LOOKUP_WORD]
     * and [ReaderTapArbitration.Action.TOGGLE_BARS]; [ReaderTapArbitration.Action.FOLLOW_LINK]
     * is left to whoever owns the link, and [ReaderTapArbitration.Action.NONE] is a tap that does nothing.
     */
    fun handle(
        xDp: Double,
        viewWidthDp: Double,
        tapTranslate: Boolean,
        edgeTapNoPageTurn: Boolean,
        confirmedBlank: Boolean = false,
        openAnnotation: (() -> Boolean)? = null
    ): ReaderTapArbitration.Action {
        val hit = if (tapTranslate) ReaderTapArbitration.Hit.TEXT else ReaderTapArbitration.Hit.WORD
        val policy = mode?.invoke()
        val base = inputFor(xDp, viewWidthDp, tapTranslate, edgeTapNoPageTurn, hit)
        val input = when {
            policy == null -> base
            !policy.contains(xDp, viewWidthDp) || (policy == ReaderEdgeMode.BLANK && !confirmedBlank) ->
                base.copy(readingMode = ReaderTapArbitration.ReadingMode.SCROLL, scrollPageTurnDisabled = true)
            else -> base.copy(edgeTapNoPageTurn = false)
        }
        // An annotation owns the tap before page turns or text lookup, but never
        // displaces a protected gesture or a close-only outside tap.
        val candidate = ReaderTapArbitration.decide(input)
        val action = if (candidate != ReaderTapArbitration.Action.NONE &&
            candidate != ReaderTapArbitration.Action.CLOSE_WINDOW && openAnnotation?.invoke() == true
        ) ReaderTapArbitration.Action.NONE else candidate
        handledForTesting += 1
        lastActionForTesting = action
        lastInputForTesting = "windowOpen=${input.windowOpen} x=${input.x} sinceScroll=${input.msSinceScrollEnd} " +
            "sinceClose=${input.msSinceWindowClosed} sinceLong=${input.msSinceLongPress}"
        when (action) {
            ReaderTapArbitration.Action.CLOSE_WINDOW -> closeWindow()
            ReaderTapArbitration.Action.PAGE_BACKWARD -> pageBackward()
            ReaderTapArbitration.Action.PAGE_FORWARD -> pageForward()
            else -> Unit
        }
        return action
    }

    suspend fun turnIfBlank(point: android.graphics.PointF, view: android.view.View, probe: suspend (Float, Float) -> Boolean): Boolean {
        val d = view.resources.displayMetrics.density.coerceAtLeast(1f)
        val x = point.x / d
        val width = (view.width / d).toDouble()
        if (mode?.invoke() != ReaderEdgeMode.BLANK || !ReaderEdgeMode.BLANK.contains(x.toDouble(), width) ||
            isScrollMode() || isWindowOpen()) return false
        if (!probe(x, point.y / d)) return false
        if (!view.isAttachedToWindow || isWindowOpen() || isScrollMode() || mode.invoke() != ReaderEdgeMode.BLANK) return true
        handle(x.toDouble(), width, tapTranslate = false, edgeTapNoPageTurn = false, confirmedBlank = true)
        return true
    }

    @OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)
    suspend fun turnOnEpubBlank(point: android.graphics.PointF, nav: org.readium.r2.navigator.epub.EpubNavigatorFragment?): Boolean {
        val reader = nav ?: return false
        return turnIfBlank(point, reader.publicationView) { x, y ->
            // A failed bridge, an image and a link are all unknown, never blank.
            reader.evaluateJavascript("""
                (() => {
                  const x = $x, y = $y, el = document.elementFromPoint(x,y);
                  if (!el || el.closest('a,button,img,svg,video,canvas,ruby,input')) return false;
                  const caret = document.caretRangeFromPoint(x,y);
                  if (!caret) return false;
                  const n = caret.startContainer;
                  if (n.nodeType !== 3) return !el.textContent.trim();
                  const r = document.createRange();
                  r.setStart(n,Math.max(0,caret.startOffset-1));
                  r.setEnd(n,Math.min(n.length,caret.startOffset+1));
                  return !Array.from(r.getClientRects()).some(b =>
                    x >= b.left-6 && x <= b.right+6 && y >= b.top-6 && y <= b.bottom+6);
                })()
            """.trimIndent()) == "true"
        }
    }
}

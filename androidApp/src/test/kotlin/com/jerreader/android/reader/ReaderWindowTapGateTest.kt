package com.jerreader.android.reader

import com.jerreader.shared.library.ReaderTapArbitration.Action
import com.jerreader.shared.library.ReaderTapArbitration.OutsideTapSetting
import org.junit.Assert.assertEquals
import org.junit.Test
import com.jerreader.shared.translation.ReaderEdgeMode

/**
 * 2.10.0 SPEC 2.4 on the book: what the gate hands [com.jerreader.shared.library.ReaderTapArbitration]
 * and what it does with the answer. The rules themselves are the shared fixture's; this
 * pins that the reader feeds it the right things (the page's direction, the three times of the
 * protection windows, the window being open) and carries the answer out exactly once.
 */
class ReaderWindowTapGateTest {
    private var now = 10_000L
    private var windowOpen = false
    private var setting = OutsideTapSetting.CLOSE_ONLY
    private var scrollMode = false
    private var scrollTurnsDisabled = true
    private var rtl = false
    private var vertical = false
    private val log = mutableListOf<String>()

    private fun gate(policy: ReaderEdgeMode? = null) = ReaderWindowTapGate(
        isWindowOpen = { windowOpen },
        outsideTap = { setting },
        isScrollMode = { scrollMode },
        scrollPageTurnsDisabled = { scrollTurnsDisabled },
        isRightToLeft = { rtl },
        isVertical = { vertical },
        closeWindow = { log += "close" },
        pageBackward = { log += "back" },
        pageForward = { log += "forward" },
        clock = { now },
        mode = policy?.let { value -> { value } }
    )

    private val width = 400.0

    @Test
    fun turningAtTheEdgeRequiresTheRightModeAndAnActualBlank() {
        for (translate in listOf(true, false)) {
            log.clear()
            val blank = gate(ReaderEdgeMode.BLANK)
            gate(ReaderEdgeMode.OFF).handle(370.0, width, translate, false, confirmedBlank = true)
            blank.handle(370.0, width, translate, false)
            blank.handle(390.0, width, translate, false, confirmedBlank = true)
            blank.handle(330.0, width, translate, false, confirmedBlank = true)
            assertEquals(emptyList<String>(), log)
            blank.handle(370.0, width, translate, false, confirmedBlank = true)
            gate(ReaderEdgeMode.FULL).handle(330.0, width, translate, false)
            assertEquals(listOf("forward", "forward"), log)
        }
    }

    @Test
    fun verticalPageDragSettlesOrCommitsAtMostOnePage() {
        fun move(dx: Int, velocity: Int = 0, rtl: Boolean = true) =
            VerticalPageContainer.pageDelta(dx.toFloat(), velocity.toFloat(), 1080, 3f, rtl)
        assertEquals(0, move(311))
        assertEquals(0, move(52, 2300))
        assertEquals(0, move(70, -2300))
        assertEquals(1, move(70, 2300))
        assertEquals(1, move(2000))
        assertEquals(-1, move(-560))
        assertEquals(1, move(-560, rtl = false))
    }

    private fun ReaderWindowTapGate.tap(x: Double, tapTranslate: Boolean = true, edgeNoTurn: Boolean = false) =
        handle(x, width, tapTranslate, edgeNoTurn)

    @Test
    fun annotationGetsOnlyActionableTapsBeforeTurnsTranslationOrLookup() {
        val gate = gate(ReaderEdgeMode.FULL)
        var hits = 0
        fun tap(x: Double = 200.0, translate: Boolean = true) =
            gate.handle(x, width, translate, false, openAnnotation = { hits++; true })
        windowOpen = true
        assertEquals(Action.CLOSE_WINDOW, tap())
        assertEquals(0, hits)
        setting = OutsideTapSetting.LOOKUP_NEW
        assertEquals(Action.NONE, tap(1.0))
        gate.noteLongPress()
        assertEquals(Action.NONE, tap())
        now += 2_000
        gate.noteScrollOrPageEnded()
        assertEquals(Action.NONE, tap())
        now += 2_000
        gate.noteWindowClosed()
        assertEquals(Action.NONE, tap())
        assertEquals(0, hits)
        now += 2_000
        for (open in listOf(false, true)) {
            windowOpen = open
            for (x in listOf(30.0, 200.0, 370.0)) {
                for (translate in listOf(false, true)) assertEquals(Action.NONE, tap(x, translate))
            }
        }
        assertEquals(12, hits)
        assertEquals(listOf("close"), log)
        assertEquals(Action.TRANSLATE, gate.handle(200.0, width, true, false, openAnnotation = { false }))
        assertEquals(Action.LOOKUP_WORD, gate.handle(200.0, width, false, false, openAnnotation = { false }))
    }

    @Test
    fun aTapAwayFromAnOpenWindowOnlyClosesIt() {
        windowOpen = true
        val gate = gate()
        assertEquals(Action.CLOSE_WINDOW, gate.tap(200.0))
        assertEquals(listOf("close"), log)
    }

    @Test
    fun aTapAwayFromAnOpenWindowAtTheEdgeOnlyClosesItToo() {
        windowOpen = true
        val gate = gate()
        assertEquals(Action.CLOSE_WINDOW, gate.tap(30.0))
        assertEquals(Action.CLOSE_WINDOW, gate.tap(370.0))
        assertEquals(listOf("close", "close"), log)
    }

    @Test
    fun withLookUpNewTheTapGoesOnToTranslateOrLookUp() {
        windowOpen = true
        setting = OutsideTapSetting.LOOKUP_NEW
        val gate = gate()
        assertEquals(Action.TRANSLATE, gate.tap(200.0, tapTranslate = true))
        assertEquals(Action.LOOKUP_WORD, gate.tap(200.0, tapTranslate = false))
        assertEquals(emptyList<String>(), log)
    }

    @Test
    fun withNoWindowAMiddleTapIsLeftToTheCaller() {
        val gate = gate()
        assertEquals(Action.TRANSLATE, gate.tap(200.0))
        assertEquals(Action.LOOKUP_WORD, gate.tap(200.0, tapTranslate = false))
        assertEquals(emptyList<String>(), log)
    }

    @Test
    fun theEdgesAreTheLargerOf84DpAndTwentyTwoPercent() {
        val gate = gate()
        // 400 wide: 22% is 88, more than 84.
        assertEquals(Action.PAGE_BACKWARD, gate.tap(88.0, edgeNoTurn = false))
        assertEquals(Action.TRANSLATE, gate.tap(89.0, edgeNoTurn = false))
        assertEquals(Action.PAGE_FORWARD, gate.tap(312.0, edgeNoTurn = false))
        assertEquals(Action.TRANSLATE, gate.tap(311.0, edgeNoTurn = false))
        assertEquals(listOf("back", "forward"), log)
    }

    @Test
    fun theEdgeIsAtLeast84DpOnANarrowView() {
        val gate = gate()
        // 300 wide: 22% is 66, so 84 counts.
        assertEquals(Action.PAGE_BACKWARD, gate.handle(84.0, 300.0, tapTranslate = true, edgeTapNoPageTurn = false))
        assertEquals(Action.TRANSLATE, gate.handle(85.0, 300.0, tapTranslate = true, edgeTapNoPageTurn = false))
    }

    @Test
    fun quickTranslationWithTheEdgeSettingOnTranslatesTheEdgesInstead() {
        val gate = gate()
        assertEquals(Action.TRANSLATE, gate.tap(50.0, tapTranslate = true, edgeNoTurn = true))
        assertEquals(Action.TRANSLATE, gate.tap(350.0, tapTranslate = true, edgeNoTurn = true))
        assertEquals(emptyList<String>(), log)
    }

    @Test
    fun withQuickTranslationOffTheEdgesStillTurnThePage() {
        val gate = gate()
        assertEquals(Action.PAGE_BACKWARD, gate.tap(50.0, tapTranslate = false, edgeNoTurn = false))
        assertEquals(Action.PAGE_FORWARD, gate.tap(350.0, tapTranslate = false, edgeNoTurn = false))
    }

    @Test
    fun aVerticalBookTurnsTheOtherWayRoundTheLeftEdgeIsTheNextPage() {
        rtl = true
        vertical = true
        val gate = gate()
        assertEquals(Action.PAGE_FORWARD, gate.tap(50.0))
        assertEquals(Action.PAGE_BACKWARD, gate.tap(350.0))
        assertEquals(listOf("forward", "back"), log)
    }

    @Test
    fun aScrollingHorizontalBookTurnsNoPageFromItsEdges() {
        scrollMode = true
        scrollTurnsDisabled = true
        val gate = gate()
        assertEquals(Action.TRANSLATE, gate.tap(50.0, edgeNoTurn = false))
        assertEquals(emptyList<String>(), log)
    }

    @Test
    fun aScrollingVerticalBookStillTurnsFromItsEdges() {
        scrollMode = true
        scrollTurnsDisabled = false
        rtl = true
        val gate = gate()
        assertEquals(Action.PAGE_FORWARD, gate.tap(50.0, edgeNoTurn = false))
    }

    @Test
    fun aTapJustAfterAPageTurnOrAScrollDoesNothingForAThirdOfASecond() {
        val gate = gate()
        gate.noteScrollOrPageEnded()
        now += 299
        assertEquals(Action.NONE, gate.tap(200.0))
        now += 1
        assertEquals(Action.TRANSLATE, gate.tap(200.0))
    }

    @Test
    fun aTapJustAfterALongPressDoesNothingForOneAndAHalfSeconds() {
        val gate = gate()
        gate.noteLongPress()
        now += 1_499
        assertEquals(Action.NONE, gate.tap(200.0))
        now += 1
        assertEquals(Action.TRANSLATE, gate.tap(200.0))
    }

    @Test
    fun aTapJustAfterAWindowClosedDoesNothingForAQuarterOfASecond() {
        val gate = gate()
        gate.noteWindowClosed()
        now += 249
        assertEquals(Action.NONE, gate.tap(200.0))
        now += 1
        assertEquals(Action.TRANSLATE, gate.tap(200.0))
    }

    @Test
    fun theProtectionWindowComesBeforeClosingTheWindow() {
        windowOpen = true
        val gate = gate()
        gate.noteLongPress()
        now += 1_000
        assertEquals(Action.NONE, gate.tap(200.0))
        assertEquals(emptyList<String>(), log)
    }

    @Test
    fun aTapOnTheSystemBackGestureEdgeIsNotATap() {
        val gate = gate()
        assertEquals(Action.NONE, gate.tap(20.0))
        assertEquals(Action.NONE, gate.tap(380.0))
        assertEquals(Action.PAGE_BACKWARD, gate.tap(21.0))
    }
}

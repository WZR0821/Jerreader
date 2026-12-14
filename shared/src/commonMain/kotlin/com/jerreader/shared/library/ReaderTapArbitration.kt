package com.jerreader.shared.library

import kotlin.math.max

/**
 * What one tap on the reader does, 2.10.0 SPEC 2.4 "轻点判定". One pure function
 * from the state and the touch to exactly one action. The Swift twin is
 * `ReaderTapArbitration` (ReaderTapArbitration.swift); both read
 * shared/parity/reader_tap_arbitration.json (the rules are in that file's
 * description). Times are milliseconds since the event, null when it never
 * happened.
 */
object ReaderTapArbitration {
    enum class OutsideTapSetting(val raw: String) {
        /** A tap away from the open window only closes it (default). */
        CLOSE_ONLY("closeOnly"),

        /** A tap away from the open window looks up what it hit. */
        LOOKUP_NEW("lookupNew");

        companion object {
            fun fromRaw(raw: String): OutsideTapSetting? = entries.firstOrNull { it.raw == raw }
        }
    }

    enum class ReadingMode(val raw: String) {
        PAGED("paged"),
        SCROLL("scroll");

        companion object {
            fun fromRaw(raw: String): ReadingMode? = entries.firstOrNull { it.raw == raw }
        }
    }

    enum class PageDirection(val raw: String) {
        LEFT_TO_RIGHT("ltr"),
        RIGHT_TO_LEFT("rtl");

        companion object {
            fun fromRaw(raw: String): PageDirection? = entries.firstOrNull { it.raw == raw }
        }
    }

    enum class Surface(val raw: String) {
        BOOK("book"),
        COMIC("comic"),
        PDF("pdf");

        companion object {
            fun fromRaw(raw: String): Surface? = entries.firstOrNull { it.raw == raw }
        }
    }

    enum class Hit(val raw: String) {
        WORD("word"),
        TEXT("text"),
        BLANK("blank"),
        LINK("link"),
        IMAGE("image");

        companion object {
            fun fromRaw(raw: String): Hit? = entries.firstOrNull { it.raw == raw }
        }
    }

    enum class Action(val raw: String) {
        CLOSE_WINDOW("closeWindow"),
        LOOKUP_WORD("lookupWord"),
        TRANSLATE("translate"),
        TOGGLE_BARS("toggleBars"),
        PAGE_FORWARD("pageForward"),
        PAGE_BACKWARD("pageBackward"),
        FOLLOW_LINK("followLink"),
        NONE("none");

        companion object {
            fun fromRaw(raw: String): Action? = entries.firstOrNull { it.raw == raw }
        }
    }

    /**
     * [hasSelection] and [barsVisible] do not change the action (iOS clears the
     * selection and carries on with the normal decision, so the caller clears
     * it; a tap on blank toggles the bars shown or not). [vertical] is
     * informational: [pageDirection] is what turns pages. [x] is where the
     * finger lifted and [startX] where it went down, in view units. [moved] is
     * the finger passing the system touch slop. [edgeTapNoPageTurn] is
     * "轻点翻译时轻点边缘不翻页" (only matters while [tapTranslate] is on);
     * [scrollPageTurnDisabled] says the edges turn no pages in scroll mode.
     */
    data class Input(
        val windowOpen: Boolean = false,
        val inWindow: Boolean = false,
        val outsideTapSetting: OutsideTapSetting = OutsideTapSetting.CLOSE_ONLY,
        val hasSelection: Boolean = false,
        val barsVisible: Boolean = false,
        val readingMode: ReadingMode = ReadingMode.PAGED,
        val vertical: Boolean = false,
        val pageDirection: PageDirection = PageDirection.LEFT_TO_RIGHT,
        val surface: Surface = Surface.BOOK,
        val x: Double = 0.0,
        val startX: Double = 0.0,
        val viewWidth: Double = 0.0,
        val hit: Hit = Hit.BLANK,
        val msSinceScrollEnd: Double? = null,
        val msSinceLongPress: Double? = null,
        val msSinceWindowClosed: Double? = null,
        val moved: Boolean = false,
        val holdMs: Double = 0.0,
        val fingers: Int = 1,
        val tapTranslate: Boolean = false,
        val edgeTapNoPageTurn: Boolean = false,
        val scrollPageTurnDisabled: Boolean = true
    )

    const val MAXIMUM_HOLD_MS = 350.0
    const val SYSTEM_EDGE = 20.0
    const val SCROLL_PROTECTION_MS = 300.0
    const val WINDOW_CLOSE_PROTECTION_MS = 250.0

    /** iOS `EPUBSelectionGestureGate.defaultSuppressionDuration`, 1.5 s. */
    const val LONG_PRESS_PROTECTION_MS = 1500.0

    fun edgeWidth(surface: Surface, viewWidth: Double): Double = when (surface) {
        Surface.BOOK, Surface.PDF -> max(84.0, viewWidth * 0.22)
        Surface.COMIC -> max(44.0, viewWidth * 0.12)
    }

    fun decide(input: Input): Action {
        // 1. Not a tap at all.
        if (input.moved || input.holdMs > MAXIMUM_HOLD_MS || input.fingers != 1) return Action.NONE
        if (input.startX <= SYSTEM_EDGE || input.startX >= input.viewWidth - SYSTEM_EDGE) return Action.NONE

        // 2. Protection windows after another gesture.
        input.msSinceScrollEnd?.let { if (it < SCROLL_PROTECTION_MS) return Action.NONE }
        input.msSinceWindowClosed?.let { if (it < WINDOW_CLOSE_PROTECTION_MS) return Action.NONE }
        input.msSinceLongPress?.let { if (it < LONG_PRESS_PROTECTION_MS) return Action.NONE }

        // 3. A window is open.
        if (input.windowOpen) {
            if (input.inWindow) return Action.NONE
            if (input.outsideTapSetting == OutsideTapSetting.CLOSE_ONLY) return Action.CLOSE_WINDOW
        }

        // 4/5. The ordinary decision.
        if (input.hit == Hit.LINK) return Action.FOLLOW_LINK

        val edgesTurnPages = input.readingMode == ReadingMode.PAGED || !input.scrollPageTurnDisabled
        val edgeSuppressed = input.tapTranslate && input.edgeTapNoPageTurn
        if (edgesTurnPages && !edgeSuppressed) {
            val edge = edgeWidth(input.surface, input.viewWidth)
            val ltr = input.pageDirection == PageDirection.LEFT_TO_RIGHT
            if (input.x <= edge) return if (ltr) Action.PAGE_BACKWARD else Action.PAGE_FORWARD
            if (input.x >= input.viewWidth - edge) return if (ltr) Action.PAGE_FORWARD else Action.PAGE_BACKWARD
        }

        if (input.tapTranslate) {
            return if (input.hit == Hit.WORD || input.hit == Hit.TEXT) Action.TRANSLATE else Action.TOGGLE_BARS
        }
        return if (input.hit == Hit.WORD) Action.LOOKUP_WORD else Action.TOGGLE_BARS
    }
}

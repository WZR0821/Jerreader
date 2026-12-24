package com.jerreader.shared.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The translate card's header, the same on iOS. 2.2.3: 更多 on the left and
 * 关闭 on the right, each a 28dp circle in a 44dp target, a 36×5 grabber
 * centred across the card, everything between the buttons the drag zone.
 * 2.5.0 put a one-line caption between the buttons (the direction, who
 * translated, a word's lookup count), 2.6.0 gave a comic's card 原文 before
 * 关闭 and 2.6.1 a book's card too.
 *
 * 2.8.0: the header holds only what is pressed. A card wide enough
 * ([headerHoldsSourceToggle]) has 原文 on the left, the grabber in the middle
 * and 更多 and 关闭 on the right; a narrower one (the side card beside a
 * vertical column, 144 to 220) has 更多 on the left, the grabber in the
 * middle and 关闭 on the right, with 原文 first in 更多. What the caption
 * said is at the top of 更多 instead. The grabber is centred both ways in
 * the 44dp header, and drawn under the buttons, so the one thing that can go
 * wrong is a card so narrow that a button covers it: the narrowest card there
 * is must still leave it clear with room to spare.
 */
object TranslationCardHeaderMetrics {
    /** The header's height, as the old header's. */
    val height: Dp = 44.dp

    /**
     * Between each button's target and the card's edge on the right, and on
     * the left of the narrow header's 更多.
     */
    val horizontalPadding: Dp = 2.dp

    /** One button's touch target. */
    val buttonHitSize: Dp = 44.dp

    /** The tinted circle drawn in that target. */
    val buttonCircle: Dp = 28.dp

    /**
     * 2.10.0: 关闭's circle is 30, in the same 44 target (iOS
     * `ReaderCardIconButtonStyle(circle: 30)`); 更多 and 原文 keep 28.
     */
    val closeCircle: Dp = 30.dp

    /** The ellipsis or the cross in the circle. */
    val buttonGlyph: Dp = 15.dp

    val grabberWidth: Dp = 36.dp
    val grabberHeight: Dp = 5.dp

    /** 2.10.0, as iOS: only the grabber and 12 around it drag the window. */
    val dragZoneWidth: Dp = grabberWidth + 24.dp
    val dragZoneHeight: Dp = grabberHeight + 24.dp

    /**
     * The semantics-only node TalkBack finds the caption at (2.8.0), over the
     * grabber: it draws nothing and takes no touch (iOS: 36 × 20).
     */
    val captionNodeHeight: Dp = 20.dp

    /** 原文 before 关闭 on a comic's card (2.6.0): a capsule this high in a 44 target. */
    val sourceToggleHeight: Dp = 28.dp

    /** Each side of the capsule, around 原文 and its ⌄. */
    val sourceTogglePadding: Dp = 9.dp

    /**
     * 2.9.0: the 原文 capsule's left edge is this far from the card's edge,
     * as the 关闭 circle's right edge is on the right (2 + (44 − 28) / 2). The
     * target still starts at the card's edge; the first [sourceToggleLeadingSpace]
     * of it is room around the capsule. Before 2.9.0 the capsule's edge was at
     * [horizontalPadding]. iOS `ReaderCardHeaderMetrics.sourceToggleVisualInset`.
     */
    val sourceToggleVisualInset: Dp = 10.dp

    /** The part of [sourceToggleVisualInset] that is target without being capsule or the header's own 2. */
    val sourceToggleLeadingSpace: Dp = sourceToggleVisualInset - horizontalPadding

    /**
     * The widest that target gets: 原文 (12sp semibold, at most
     * [TEXT_SCALE_CAP] larger), 2, the 9 chevron and 9 either side.
     */
    val sourceToggleMaxWidth: Dp = 60.dp

    /** The narrowest comic card: 320 at most, a 320dp-wide phone less 12 either side, rounded down. */
    val narrowestComicCard: Dp = 280.dp

    /** The header's text never grows past this (iOS xLarge), so it keeps clear of the grabber. */
    const val TEXT_SCALE_CAP: Float = 1.15f

    /**
     * The header band (2.6.0): the accent over the paper at these opacities
     * (multiplied with the accent's own alpha, never replacing it).
     */
    const val BAND_ALPHA_LIGHT: Float = 0.06f
    const val BAND_ALPHA_DARK: Float = 0.10f

    /** While the reading is being revised (修订 in the 原文 section). */
    const val BAND_ALPHA_EDITING_LIGHT: Float = 0.10f
    const val BAND_ALPHA_EDITING_DARK: Float = 0.14f

    /** After a failure: vermilion instead of the accent. */
    const val ERROR_BAND_ALPHA_LIGHT: Float = 0.08f
    const val ERROR_BAND_ALPHA_DARK: Float = 0.12f

    /** The grabber is the text colour at this opacity on light paper… */
    const val GRABBER_LIGHT_ALPHA: Float = 0.22f

    /** …and at this one on dark paper, where that would all but vanish. */
    const val GRABBER_DARK_ALPHA: Float = 0.40f

    /** The button circles' wash: the text colour at 6%, 12% while pressed. */
    const val BUTTON_WASH_ALPHA: Float = 0.06f
    const val BUTTON_PRESSED_WASH_ALPHA: Float = 0.12f

    /** The narrowest card: the side card beside a vertical column (iOS 144pt). */
    val narrowestCard: Dp = 144.dp

    /** The span between the narrow header's two buttons' targets, all of it drag zone. */
    fun dragSpan(cardWidth: Dp): Dp = cardWidth - horizontalPadding * 2 - buttonHitSize * 2

    /**
     * Whether the centred grabber clears both buttons' targets with [gap] to
     * spare on each side in the narrow header: 更多 on the left and 关闭 on
     * the right, one 44 target each, so it is the same on both sides.
     */
    fun grabberClearsButtons(cardWidth: Dp, gap: Dp = 0.dp): Boolean =
        dragSpan(cardWidth) >= grabberWidth + gap * 2

    /**
     * Whether the centred grabber clears the wide header's pieces with [gap]
     * to spare: 原文 ([toggleWidth] wide, at most [sourceToggleMaxWidth]) on
     * the left (its left edge at [sourceToggleVisualInset]), and 更多 and 关闭,
     * two 44 targets, on the right.
     */
    fun grabberClearsSourceToggle(cardWidth: Dp, gap: Dp = 0.dp, toggleWidth: Dp = sourceToggleMaxWidth): Boolean {
        val grabberLeft = cardWidth / 2 - grabberWidth / 2
        val grabberRight = cardWidth / 2 + grabberWidth / 2
        val toggleRight = sourceToggleVisualInset + toggleWidth
        val buttonsLeft = cardWidth - horizontalPadding - buttonHitSize * 2
        return toggleRight + gap <= grabberLeft && grabberRight + gap <= buttonsLeft
    }

    /**
     * The narrowest card whose header holds 原文 (2.6.1, when a book's card
     * got it too), and the grabber clears the widest capsule and the two
     * buttons with room to spare. Narrower — the side card beside a vertical
     * column, 144 to 220 — 原文 is first in 更多 instead, 更多 takes its place
     * on the left, and 修订 types in a dialog. iOS
     * `ReaderCardHeaderMetrics.sourceToggleLeastCardWidth` is the same.
     *
     * 2.9.0 re-checked 256 for the capsule moving 8 right: it now ends at
     * 10 + 60 = 70, and at 256 the grabber (110 to 146) is 40 clear of it; the
     * buttons begin at 256 − 2 − 88 = 166, 20 clear of the grabber. That
     * right-hand gap decides the width (the left needs only 176 + 2 × gap, the
     * right 216 + 2 × gap) and did not change, so 256 stays, as on iOS.
     */
    val sourceToggleLeastCardWidth: Dp = 256.dp

    /** Whether 原文 sits in the header at this width rather than in 更多. */
    fun headerHoldsSourceToggle(cardWidth: Dp): Boolean = cardWidth >= sourceToggleLeastCardWidth
}

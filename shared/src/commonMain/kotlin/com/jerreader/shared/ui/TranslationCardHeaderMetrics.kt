package com.jerreader.shared.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The translate card's header (2.2.3), the same on iOS: 更多 on the left and
 * 关闭 on the right, each a 28dp circle in a 44dp target, and a 36×5 grabber
 * centred across the card. Everything between the two buttons is the drag
 * zone. Since 2.5.0 a one-line caption (the direction, who translated, a
 * word's lookup count, a comic's reading) sits between the buttons, so the
 * grabber moved from the header's middle to [grabberTop] from its top edge.
 *
 * The grabber is centred on the card rather than placed in a row, so it keeps
 * to the card's middle at every width. It is drawn under the buttons, so the
 * one thing that can go wrong is a card so narrow that a button covers it:
 * the narrowest card there is, the side card beside a vertical column, must
 * still leave the grabber clear with room to spare.
 */
object TranslationCardHeaderMetrics {
    /** The header's height, as the old header's. */
    val height: Dp = 44.dp

    /** Between each button's target and the card's edge. */
    val horizontalPadding: Dp = 2.dp

    /** One button's touch target. */
    val buttonHitSize: Dp = 44.dp

    /** The tinted circle drawn in that target. */
    val buttonCircle: Dp = 28.dp

    /** The ellipsis or the cross in the circle. */
    val buttonGlyph: Dp = 15.dp

    val grabberWidth: Dp = 36.dp
    val grabberHeight: Dp = 5.dp

    /** Between the header's top edge and the grabber (2.5.0; iOS `.padding(.top, 6)`). */
    val grabberTop: Dp = 6.dp

    /** Between the caption and each button's target (2.5.0). */
    val captionInset: Dp = 4.dp

    /** The caption's one line at the default text size: labelSmall, iOS caption2. */
    val captionLineHeight: Dp = 13.dp

    /** The grabber is the text colour at this opacity on light paper… */
    const val GRABBER_LIGHT_ALPHA: Float = 0.20f

    /** …and at this one on dark paper, where 20% would all but vanish. */
    const val GRABBER_DARK_ALPHA: Float = 0.40f

    /** The button circles' wash: the text colour at 6%, 12% while pressed. */
    const val BUTTON_WASH_ALPHA: Float = 0.06f
    const val BUTTON_PRESSED_WASH_ALPHA: Float = 0.12f

    /** The narrowest card: the side card beside a vertical column (iOS 144pt). */
    val narrowestCard: Dp = 144.dp

    /** The span between the two buttons' targets, all of it drag zone. */
    fun dragSpan(cardWidth: Dp): Dp = cardWidth - horizontalPadding * 2 - buttonHitSize * 2

    /**
     * Whether the centred grabber clears both buttons' targets with [gap] to
     * spare on each side. The buttons sit symmetrically, so this is the same
     * on both sides.
     */
    fun grabberClearsButtons(cardWidth: Dp, gap: Dp = 0.dp): Boolean =
        dragSpan(cardWidth) >= grabberWidth + gap * 2

    /** The room the caption has between the buttons; it cuts its text to fit, never wraps. */
    fun captionSpan(cardWidth: Dp): Dp = dragSpan(cardWidth) - captionInset * 2

    /** Where the grabber ends: above the caption's line, centred in the header, with [gap] to spare. */
    fun grabberClearsCaption(gap: Dp = 0.dp): Boolean =
        grabberTop + grabberHeight + gap <= (height - captionLineHeight) / 2
}

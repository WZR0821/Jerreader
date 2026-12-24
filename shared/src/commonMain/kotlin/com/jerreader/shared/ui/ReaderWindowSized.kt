package com.jerreader.shared.ui

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/**
 * A window whose size the reader chose (3.0.0 SPEC 9.8): the card fills it and its body scrolls
 * inside. While a corner is dragged ([resizing]) [width] and [height] move in whole steps of 8, and
 * the body's text is set at [width] rather than reflowed for every point.
 */
data class ReaderWindowSized(val width: Dp, val height: Dp, val resizing: Boolean)

/** Null: the window sizes itself. */
val LocalReaderWindowSized = compositionLocalOf<ReaderWindowSized?> { null }

/** A scrolling body's content at the stepped width while a corner is dragged. */
internal fun Modifier.steppedWindowText(sized: ReaderWindowSized?): Modifier =
    if (sized?.resizing == true) wrapContentWidth(Alignment.Start).width(sized.width) else this

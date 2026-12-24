package com.jerreader.android.ui

import android.accessibilityservice.AccessibilityServiceInfo

/** A generic service (for example a password manager) does not need a fixed dock. */
internal fun canCollapseDock(exploring: Boolean, keyboard: Boolean, services: List<Pair<Int, Int>>): Boolean =
    !exploring && !keyboard && services.none { (feedback, flags) ->
        feedback and AccessibilityServiceInfo.FEEDBACK_SPOKEN != 0 ||
            flags and (AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS or
                AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE) != 0
    }

/** Once an entry page is invalidated, returning to the same size cannot resurrect it. */
internal class DeskReturnImage<T>(image: T, private val width: Int, private val height: Int, private val night: Int) {
    var value: T? = image
        private set

    fun validate(w: Int, h: Int, mode: Int): Boolean {
        if (w != width || h != height || mode != night) discard()
        return value != null
    }

    fun discard() { value = null }
}

/** The canvas clips any excess in landscape. Never stretch glyphs to fit the screen. */
internal fun deskLeafHeight(sourceWidth: Int, sourceHeight: Int, frameWidth: Float): Float =
    frameWidth * sourceHeight / sourceWidth

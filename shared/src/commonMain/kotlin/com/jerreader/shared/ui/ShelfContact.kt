package com.jerreader.shared.ui

import kotlin.math.abs
import kotlin.math.floor

class ShelfContact(val start: Float, val longPress: Long, private val ends: List<Float> = emptyList()) {
    private fun index(x: Float): Int {
        if (ends.isEmpty()) return floor(x / 36).toInt()
        if (x < 0f) return -1
        val i = ends.binarySearch(x)
        return if (i < 0) -(i + 1) else i + 1
    }
    enum class Phase { Touching, Scrolling, Lifting, Choosing, Menu }
    var phase = Phase.Touching
        private set
    var slot = index(start)
        private set
    fun update(ms: Long, x: Float) {
        if (phase == Phase.Scrolling || phase == Phase.Menu) return
        val moved = abs(x - start) > 6
        if (phase == Phase.Touching && ms < 200) {
            if (moved) phase = Phase.Scrolling
            return
        }
        if (phase != Phase.Choosing && ms >= longPress) {
            phase = Phase.Menu
            return
        }
        if (moved) phase = Phase.Choosing
        else if (phase == Phase.Touching) phase = Phase.Lifting
        slot = index(x)
    }

    fun end(inside: Boolean, desk: Int): String = when {
        phase == Phase.Scrolling -> "scroll"
        !inside -> "cancel"
        phase == Phase.Menu -> "menu:$slot"
        slot == desk -> "open:$slot"
        else -> "draw:$slot"
    }
}

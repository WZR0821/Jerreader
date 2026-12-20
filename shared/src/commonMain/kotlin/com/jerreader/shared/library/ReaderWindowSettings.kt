package com.jerreader.shared.library

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The settings and small rules of the reader's floating window (2.10.0 SPEC
 * 2.3, 2.4). The iOS twin is `ReaderWindowSettings` (ReaderWindowInteraction.swift);
 * both ends store the two settings under the same keys with the same meaning,
 * defaults and ranges. The placement is [ReaderWindowPlacement], the tap
 * decision [ReaderTapArbitration].
 */
object ReaderWindowSettings {
    /**
     * 窗口不透明度: how much of the window's paper colour lies over the glass
     * or blur, 0..1. The text is always opaque. Not stored until the slider is
     * moved: the default is that of the material the window is drawn on.
     */
    const val OPACITY_KEY = "reader.window.opacity"

    /** 窗口打开时点别处: `closeOnly` (the default) or `lookupNew`, see [ReaderTapArbitration.OutsideTapSetting]. */
    const val OUTSIDE_TAP_KEY = "reader.window.outsideTap"

    /** With blur under the window: the 25% iOS 26 has worn since 2.9.0. */
    const val BLUR_DEFAULT_OPACITY = 0.25

    /** With nothing to see through (the book reader's page is a WebView, nothing is blurred). */
    const val SOLID_DEFAULT_OPACITY = 0.92

    val blurRange: ClosedFloatingPointRange<Double> = 0.0..1.0
    val solidRange: ClosedFloatingPointRange<Double> = 0.0..1.0

    /** The slider moves in 1% steps. */
    const val OPACITY_STEP = 0.01

    fun range(hasBlur: Boolean): ClosedFloatingPointRange<Double> = if (hasBlur) blurRange else solidRange

    fun defaultOpacity(hasBlur: Boolean): Double = if (hasBlur) BLUR_DEFAULT_OPACITY else SOLID_DEFAULT_OPACITY

    /**
     * The opacity the window paints its paper at. [stored] is the number in
     * the settings (null: never moved, or not a number); [hasBlur] says
     * whether blur is drawn under the window. A stored value outside the
     * range of the material in use is brought into it.
     */
    fun resolvedOpacity(stored: Double?, hasBlur: Boolean): Double {
        val range = range(hasBlur)
        if (stored == null || stored.isNaN() || stored.isInfinite()) return defaultOpacity(hasBlur)
        return min(max(stored, range.start), range.endInclusive)
    }

    /** The slider's number of steps between its ends (what Compose's `steps` counts). */
    fun sliderSteps(hasBlur: Boolean): Int {
        val range = range(hasBlur)
        return ((range.endInclusive - range.start) / OPACITY_STEP).roundToInt() - 1
    }

    /** The setting's choices, in the order the settings list them. */
    val outsideTapChoices: List<ReaderTapArbitration.OutsideTapSetting> = listOf(
        ReaderTapArbitration.OutsideTapSetting.CLOSE_ONLY,
        ReaderTapArbitration.OutsideTapSetting.LOOKUP_NEW
    )

    fun outsideTapTitle(setting: ReaderTapArbitration.OutsideTapSetting): String = when (setting) {
        ReaderTapArbitration.OutsideTapSetting.CLOSE_ONLY -> "只关闭"
        ReaderTapArbitration.OutsideTapSetting.LOOKUP_NEW -> "直接查新的"
    }

    /** The line under the choice, as iOS's. */
    const val OUTSIDE_TAP_DETAIL = "只关闭：这一下不翻页、不出新窗口。"

    /** The stored text read back; anything unknown is the default, 只关闭. */
    fun resolvedOutsideTap(raw: String?): ReaderTapArbitration.OutsideTapSetting =
        raw?.let(ReaderTapArbitration.OutsideTapSetting::fromRaw) ?: ReaderTapArbitration.OutsideTapSetting.CLOSE_ONLY
}

/**
 * Throwing the window away by its header (2.10.0 SPEC 2.4): the finger lets go
 * fast enough, or the window has been dragged off its place by 40% of its own
 * size. The same numbers as iOS `ReaderWindowDismissal`; dp and dp per second.
 */
object ReaderWindowDismissal {
    /** dp per second of the release. */
    const val MINIMUM_VELOCITY = 900.0

    /** The fraction of the window's width or height it has been dragged away. */
    const val DISTANCE_FRACTION = 0.4

    /**
     * [dragX] and [dragY] are how far the finger moved in this one drag,
     * [velocityX] and [velocityY] its speed at release.
     */
    fun shouldDismiss(
        dragX: Double,
        dragY: Double,
        velocityX: Double,
        velocityY: Double,
        windowWidth: Double,
        windowHeight: Double
    ): Boolean {
        val speed = sqrt(velocityX * velocityX + velocityY * velocityY)
        if (speed >= MINIMUM_VELOCITY) return true
        if (abs(dragX) > windowWidth * DISTANCE_FRACTION) return true
        if (abs(dragY) > windowHeight * DISTANCE_FRACTION) return true
        return false
    }
}

/** Per reader kind. A legacy value initializes only the material in use. */
data class ReaderPaper(val level: Int = 2, val blurred: Int = 25, val plain: Int = 92) {
    fun active(hasSource: Boolean) = hasSource && level > 0
    fun percent(hasSource: Boolean) = if (active(hasSource)) blurred else plain
    fun changed(hasSource: Boolean, value: Int): ReaderPaper {
        val safe = value.coerceIn(0, 100)
        return if (active(hasSource)) copy(blurred = safe) else copy(plain = safe)
    }

    companion object {
        fun initial(hasSource: Boolean, legacyLevel: Int, opacity: Double?): ReaderPaper {
            val paper = ReaderPaper(legacyLevel.coerceIn(0, 3))
            return if (opacity == null || !opacity.isFinite()) paper
            else paper.changed(hasSource, (opacity.coerceIn(0.0, 1.0) * 100).roundToInt())
        }
    }
}

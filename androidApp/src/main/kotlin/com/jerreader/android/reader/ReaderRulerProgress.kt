package com.jerreader.android.reader

import org.readium.r2.shared.publication.Locator

/**
 * One compressed XHTML entry can span many screens but have just one
 * Readium position. In that case the in-resource fraction is also the
 * book fraction. The index itself always points to the beginning.
 */
internal object ReaderRulerProgress {
    fun withinResource(origin: Locator.Locations, fraction: Double): Locator.Locations {
        val value = fraction.coerceIn(0.0, 1.0)
        return origin.copy(fragments = emptyList(), progression = value, totalProgression = value)
    }

    fun reported(location: Locator.Locations, singlePosition: Boolean): Double? =
        if (singlePosition) location.progression ?: location.totalProgression else location.totalProgression
}

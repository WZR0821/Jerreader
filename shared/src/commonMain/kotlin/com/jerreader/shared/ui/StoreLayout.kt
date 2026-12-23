package com.jerreader.shared.ui

/** A.3 uses the available window, in dp. */
class StoreLayout(height: Int, safeTop: Int, bottom: Int, pageWidth: Double, isPad: Boolean) {
    val remaining = height - safeTop - 241 - bottom
    private val reserved = if (isPad) 180 else if (remaining >= 400) 160 else 128
    val shelf = ((remaining - reserved) / 2).coerceIn(if (isPad) 130..210 else 100..176)
    val desk = minOf((remaining - shelf * 2).toDouble(), pageWidth * 1.42 - 24)
    val compact = desk < 150
    val scrolls = desk < 120
}

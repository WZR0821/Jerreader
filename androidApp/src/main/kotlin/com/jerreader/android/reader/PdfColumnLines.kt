package com.jerreader.android.reader

import kotlin.math.abs

/**
 * One line ML Kit found in a crop of a single column (2.7.0 SPEC 3.2): its
 * text and its box in the crop's pixels. Free of ML Kit and `android.graphics`
 * types so the ordering below runs on the JVM.
 */
internal data class ColumnLineBox(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Double get() = (left + right) / 2.0
    val centerY: Double get() = (top + bottom) / 2.0
}

/**
 * What ML Kit read of one crop, as one text in reading order: the same
 * ordering the comic reader gives a block (`MangaPageTextReader`, which
 * keeps its own copy private), lines joined by a line break the text policy
 * then takes out.
 *
 * ML Kit reads rows. With [verticalHint] (the crop is a column as printed)
 * and most lines taller than wide, the lines are gathered into columns,
 * right to left, each top to bottom. Otherwise (a column re-laid as one
 * horizontal line) they are gathered into rows, top to bottom, each left to
 * right.
 */
internal fun orderedColumnText(lines: List<ColumnLineBox>, verticalHint: Boolean): String {
    if (lines.isEmpty()) return ""
    val verticalLines = lines.count { it.height > it.width * 1.2 }
    if (verticalHint && verticalLines * 2 >= lines.size) {
        val widths = lines.map { it.width }.sorted()
        val columnTolerance = maxOf(widths[widths.size / 2] * 0.65, 12.0)
        val columns = mutableListOf<MutableList<ColumnLineBox>>()
        for (line in lines.sortedByDescending { it.centerX }) {
            val match = columns.firstOrNull { column ->
                abs(line.centerX - column.map { it.centerX }.average()) <= columnTolerance
            }
            if (match != null) match += line else columns += mutableListOf(line)
        }
        return columns
            .sortedByDescending { column -> column.map { it.centerX }.average() }
            .flatMap { column -> column.sortedBy { it.top } }
            .joinToString("\n") { it.text }
    }
    val heights = lines.map { it.height }.sorted()
    val rowTolerance = maxOf(heights[heights.size / 2] * 0.5, 8.0)
    val rows = mutableListOf<MutableList<ColumnLineBox>>()
    for (line in lines.sortedBy { it.centerY }) {
        val match = rows.firstOrNull { row ->
            abs(line.centerY - row.map { it.centerY }.average()) <= rowTolerance
        }
        if (match != null) match += line else rows += mutableListOf(line)
    }
    return rows
        .sortedBy { row -> row.map { it.centerY }.average() }
        .flatMap { row -> row.sortedBy { it.left } }
        .joinToString("\n") { it.text }
}

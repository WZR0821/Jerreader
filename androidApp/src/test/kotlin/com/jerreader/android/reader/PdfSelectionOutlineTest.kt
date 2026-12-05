package com.jerreader.android.reader

import com.jerreader.shared.library.ReaderOutlinePathCommand
import com.jerreader.shared.library.ReaderSelectionRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A PDF sentence is drawn line by line as one outline (2.5.0), the shape the
 * EPUB reader paints (`ReaderSelectionOutline`, shared/parity/selection_outline.json),
 * worked out in dp and drawn in px. The expected bounds are the outline's
 * own: across the lines it is padded by clamp(0.06T, 0.5, 2) dp on the 1/64
 * grid (1.3125 for 22 dp lines, 1.203125 for 20 dp columns), along them not.
 */
class PdfSelectionOutlineTest {

    private fun line(x: Double, y: Double, width: Double, height: Double, density: Double) =
        ReaderSelectionRect(x * density, y * density, width * density, height * density)

    private fun points(commands: List<ReaderOutlinePathCommand>): List<Pair<Double, Double>> =
        commands.flatMap { command ->
            when (command) {
                is ReaderOutlinePathCommand.MoveTo -> listOf(command.x to command.y)
                is ReaderOutlinePathCommand.LineTo -> listOf(command.x to command.y)
                is ReaderOutlinePathCommand.CubicTo -> listOf(
                    command.x1 to command.y1, command.x2 to command.y2, command.x to command.y
                )
                ReaderOutlinePathCommand.Close -> emptyList()
            }
        }

    private fun assertBounds(
        commands: List<ReaderOutlinePathCommand>,
        left: Double,
        top: Double,
        right: Double,
        bottom: Double
    ) {
        val all = points(commands)
        assertEquals(left, all.minOf { it.first }, 1e-6)
        assertEquals(top, all.minOf { it.second }, 1e-6)
        assertEquals(right, all.maxOf { it.first }, 1e-6)
        assertEquals(bottom, all.maxOf { it.second }, 1e-6)
    }

    private fun rings(commands: List<ReaderOutlinePathCommand>) =
        commands.count { it == ReaderOutlinePathCommand.Close }

    @Test
    fun aSentenceOverTwoLinesIsOneSteppedOutline() {
        val commands = pdfSelectionOutlineCommands(
            listOf(line(32.0, 120.0, 250.0, 22.0, 2.0), line(32.0, 146.0, 180.0, 22.0, 2.0)),
            density = 2.0
        )
        assertEquals(1, rings(commands))
        assertTrue(commands.first() is ReaderOutlinePathCommand.MoveTo)
        assertEquals(ReaderOutlinePathCommand.Close, commands.last())
        // Six rounded corners: the outline steps in at the short last line.
        assertEquals(6, commands.count { it is ReaderOutlinePathCommand.CubicTo })
        assertBounds(commands, 64.0, 237.375, 564.0, 338.625)
    }

    @Test
    fun linesFarApartStayTwoOutlines() {
        val commands = pdfSelectionOutlineCommands(
            listOf(line(32.0, 120.0, 250.0, 22.0, 1.0), line(32.0, 300.0, 180.0, 22.0, 1.0)),
            density = 1.0
        )
        assertEquals(2, rings(commands))
        assertBounds(commands, 32.0, 118.6875, 282.0, 323.3125)
    }

    @Test
    fun tallLinesAreColumnsOfVerticalText() {
        // Padded across the columns (x), not along them (y).
        val commands = pdfSelectionOutlineCommands(
            listOf(line(126.0, 0.0, 20.0, 300.0, 2.0), line(100.0, 0.0, 20.0, 150.0, 2.0)),
            density = 2.0
        )
        assertEquals(1, rings(commands))
        assertBounds(commands, 197.59375, 0.0, 294.40625, 600.0)
    }

    @Test
    fun theOutlineIsWorkedOutInDpAndDrawnInPx() {
        val lines = listOf(
            doubleArrayOf(32.0, 120.0, 250.0, 22.0),
            doubleArrayOf(32.0, 146.0, 180.0, 22.0)
        )
        val inDp = pdfSelectionOutlineCommands(lines.map { line(it[0], it[1], it[2], it[3], 1.0) }, 1.0)
        val inPx = pdfSelectionOutlineCommands(lines.map { line(it[0], it[1], it[2], it[3], 3.0) }, 3.0)
        val dpPoints = points(inDp)
        val pxPoints = points(inPx)
        assertEquals(dpPoints.size, pxPoints.size)
        dpPoints.zip(pxPoints).forEach { (dp, px) ->
            assertEquals(dp.first * 3.0, px.first, 1e-6)
            assertEquals(dp.second * 3.0, px.second, 1e-6)
        }
    }

    @Test
    fun nothingDrawableGivesNoOutline() {
        assertTrue(pdfSelectionOutlineCommands(emptyList(), 2.0).isEmpty())
        assertTrue(pdfSelectionOutlineCommands(listOf(ReaderSelectionRect(10.0, 10.0, 0.0, 20.0)), 2.0).isEmpty())
        assertTrue(
            pdfSelectionOutlineCommands(listOf(ReaderSelectionRect(Double.NaN, 10.0, 20.0, 20.0)), 2.0).isEmpty()
        )
    }
}

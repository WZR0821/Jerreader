package com.jerreader.android.comic

import androidx.compose.ui.graphics.Path
import com.jerreader.shared.library.ReaderOutlinePathCommand
import com.jerreader.shared.library.ReaderOutlineVertex
import com.jerreader.shared.library.ReaderRubyAnnotationRects
import com.jerreader.shared.library.ReaderSelectionOutline
import com.jerreader.shared.library.ReaderSelectionOutlineMode
import com.jerreader.shared.library.ReaderSelectionOutlineOptions
import com.jerreader.shared.library.ReaderSelectionRect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A comic selection as one filled shape traced round its outer edge (2.5.0,
 * as iOS `ComicSelectionShape` in `ComicReaderHost.swift`): the columns
 * (lines) of a balloon joined into one block, steps where they are of
 * different lengths, each reading (furigana) taken in with the column
 * nearest it, by the shared [ReaderSelectionOutline] in comic mode with no
 * glyph size given (the padding follows the lines' own thickness). Sound
 * effects and other slanted lettering get one rounded box round their glyphs
 * instead: padded by clamp(short side × 0.08, 2, 6) and rounded by
 * clamp(short side × 0.12, 3, 10), never past half the padded box.
 *
 * The outline is worked out where it is drawn, in view pixels of the page
 * picture: unit coordinates stretch differently across and down a page, which
 * would bend its rounded corners.
 */
internal object ComicSelectionOutline {
    /** Where the page picture lies in the view: its top left and its drawn size. */
    data class Frame(val originX: Double, val originY: Double, val width: Double, val height: Double) {
        fun rect(unit: ComicUnitRect) = ReaderSelectionRect(
            originX + unit.x * width,
            originY + unit.y * height,
            unit.width * width,
            unit.height * height
        )
    }

    /** A boxed selection's padding: this share of its short side, within [BOX_MIN_PADDING]…[BOX_MAX_PADDING]. */
    const val BOX_PADDING_SHARE = 0.08
    const val BOX_MIN_PADDING = 2.0
    const val BOX_MAX_PADDING = 6.0

    /** A boxed selection's corner: this share of its short side, within [BOX_MIN_RADIUS]…[BOX_MAX_RADIUS]. */
    const val BOX_RADIUS_SHARE = 0.12
    const val BOX_MIN_RADIUS = 3.0
    const val BOX_MAX_RADIUS = 10.0

    /**
     * The drawing steps of a selection: [lines] and their [furigana] (unit
     * coordinates), each reading with the line nearest it across the lines.
     * [boxed] draws one rounded box round [boxBounds] (slanted lettering).
     * [glyphSize] is kept for the callers; the outline pads by the lines' own
     * thickness, as iOS.
     */
    @Suppress("UNUSED_PARAMETER")
    fun commands(
        frame: Frame,
        lines: List<ComicUnitRect>,
        furigana: List<ComicUnitRect>,
        vertical: Boolean,
        glyphSize: Double = 0.0,
        boxed: Boolean = false,
        boxBounds: ComicUnitRect? = null
    ): List<ReaderOutlinePathCommand> {
        if (boxed && boxBounds != null) return boxCommands(frame.rect(boxBounds))
        val base = lines.map(frame::rect).filter(::isUsable)
        if (base.isEmpty()) return emptyList()
        val annotations = furigana.map(frame::rect).filter(::isUsable).map { reading ->
            ReaderRubyAnnotationRects(
                baseIndices = listOf(nearestLine(base, reading, vertical)),
                rects = listOf(reading),
                baseFullySelected = true
            )
        }
        val outline = ReaderSelectionOutline.outline(
            base = base,
            annotations = annotations,
            vertical = vertical,
            options = ReaderSelectionOutlineOptions(mode = ReaderSelectionOutlineMode.COMIC)
        )
        return ReaderSelectionOutline.pathCommands(outline.rings)
    }

    /**
     * The line (column) a reading goes with: the one whose middle across the
     * lines is nearest the reading's; the first of equals.
     */
    fun nearestLine(base: List<ReaderSelectionRect>, reading: ReaderSelectionRect, vertical: Boolean): Int {
        var best = 0
        var bestDistance = Double.POSITIVE_INFINITY
        base.forEachIndexed { index, line ->
            val distance = if (vertical) {
                abs((line.x + line.width / 2.0) - (reading.x + reading.width / 2.0))
            } else {
                abs((line.y + line.height / 2.0) - (reading.y + reading.height / 2.0))
            }
            if (distance < bestDistance) {
                bestDistance = distance
                best = index
            }
        }
        return best
    }

    /** The rounded box round slanted lettering, as iOS: its padded rectangle and corner radius. */
    data class Box(val rect: ReaderSelectionRect, val radius: Double)

    fun box(rect: ReaderSelectionRect): Box? {
        if (!isUsable(rect)) return null
        val side = min(rect.width, rect.height)
        val padding = min(max(side * BOX_PADDING_SHARE, BOX_MIN_PADDING), BOX_MAX_PADDING)
        val padded = ReaderSelectionRect(
            rect.x - padding,
            rect.y - padding,
            rect.width + padding * 2.0,
            rect.height + padding * 2.0
        )
        val radius = min(
            min(max(side * BOX_RADIUS_SHARE, BOX_MIN_RADIUS), BOX_MAX_RADIUS),
            min(padded.width, padded.height) / 2.0
        )
        return Box(padded, radius)
    }

    private fun boxCommands(rect: ReaderSelectionRect): List<ReaderOutlinePathCommand> {
        val box = box(rect) ?: return emptyList()
        val r = box.rect
        val left = r.x
        val top = r.y
        val right = r.x + r.width
        val bottom = r.y + r.height
        // Clockwise on screen from the top left corner, as the outline's rings.
        val ring = listOf(
            ReaderOutlineVertex(left, top, box.radius),
            ReaderOutlineVertex(right, top, box.radius),
            ReaderOutlineVertex(right, bottom, box.radius),
            ReaderOutlineVertex(left, bottom, box.radius)
        )
        return ReaderSelectionOutline.pathCommands(listOf(ring))
    }

    private fun isUsable(rect: ReaderSelectionRect): Boolean =
        rect.x.isFinite() && rect.y.isFinite() && rect.width.isFinite() && rect.height.isFinite() &&
            rect.width > 0.0 && rect.height > 0.0

    /** [commands] as a Compose path. */
    fun path(commands: List<ReaderOutlinePathCommand>): Path {
        val path = Path()
        commands.forEach { command ->
            when (command) {
                is ReaderOutlinePathCommand.MoveTo -> path.moveTo(command.x.toFloat(), command.y.toFloat())
                is ReaderOutlinePathCommand.LineTo -> path.lineTo(command.x.toFloat(), command.y.toFloat())
                is ReaderOutlinePathCommand.CubicTo -> path.cubicTo(
                    command.x1.toFloat(), command.y1.toFloat(),
                    command.x2.toFloat(), command.y2.toFloat(),
                    command.x.toFloat(), command.y.toFloat()
                )
                ReaderOutlinePathCommand.Close -> path.close()
            }
        }
        return path
    }

    /** Slanted lettering, which columns would only cut up: a sound effect, or a block read without its lines. */
    fun isBoxed(block: MangaReadBlock): Boolean = block.isSoundEffect || block.lines.isEmpty()

    /**
     * What a card keeps clear of for [block] shown by [rects] (unit
     * coordinates): the lines and every reading beside them, as the outline
     * takes the readings in. A boxed block is its glyph box.
     */
    fun avoidBounds(block: MangaReadBlock?, rects: List<ComicUnitRect>): ComicUnitRect? {
        val parts = ArrayList<ComicUnitRect>()
        if (block != null && isBoxed(block)) {
            parts += block.textBounds
        } else {
            parts += rects
            if (block != null) parts += block.furigana
        }
        val usable = parts.filter { it.width > 0.0 && it.height > 0.0 && it.x.isFinite() && it.y.isFinite() }
        if (usable.isEmpty()) return null
        val minX = usable.minOf { it.x }
        val minY = usable.minOf { it.y }
        val maxX = usable.maxOf { it.x + it.width }
        val maxY = usable.maxOf { it.y + it.height }
        return ComicUnitRect(minX, minY, maxX - minX, maxY - minY)
    }
}

/**
 * The selection colours on a comic page (2.5.0, the same values as iOS
 * `ComicOverlayView.applyColors`), over the light reading theme's palette
 * (or the reader's own selection colour): alphas replace the palette's own.
 */
internal object ComicSelectionStyle {
    /** Where a tap landed, before its text is read: pale fill, dashed stroke. */
    const val PREVIEW_FILL_ALPHA = 0.12f
    const val PREVIEW_STROKE_ALPHA = 0.8f
    val PREVIEW_DASH = floatArrayOf(4f, 3f)

    /** A box being dragged (框选). */
    const val BOX_FILL_ALPHA = 0.18f
    val BOX_DASH = floatArrayOf(6f, 4f)

    /** 预扫's markers round the balloons it found. */
    const val MARKER_STROKE_ALPHA = 0.55f
    val MARKER_DASH = floatArrayOf(5f, 4f)
}

package com.jerreader.shared.library

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

enum class ReaderSelectionOutlineMode {
    TEXT,

    /** Always one block: blocks left apart are joined by a neck T wide. */
    COMIC
}

/**
 * Options of [ReaderSelectionOutline.outline]; every one may be left out.
 *
 * [pageExtent] is the page width: boxes on different pages never share a line
 * or a block. Paginated books turn pages sideways in horizontal and vertical
 * writing alike, so the page always comes from x:
 * `floor((centre x - pageOrigin) / pageExtent)`. [padding] is across the line
 * in text mode (default clamp(0.06T, 0.5, 2)) and on every side in comic mode
 * (default 0.15 x [fontSize]); [maxRadius] caps the corner radius (default 3
 * in text, 0.25 x [fontSize] in comic); [fontSize] is the comic glyph size
 * (default T, the median line thickness).
 */
data class ReaderSelectionOutlineOptions(
    val mode: ReaderSelectionOutlineMode = ReaderSelectionOutlineMode.TEXT,
    val pageExtent: Double? = null,
    val pageOrigin: Double = 0.0,
    val padding: Double? = null,
    val maxRadius: Double? = null,
    val fontSize: Double? = null
)

/** A corner of an outline; [r] is its radius (0 = square). */
data class ReaderOutlineVertex(val x: Double, val y: Double, val r: Double)

/**
 * [rings]: one per block, clockwise on screen (y down), starting at its
 * topmost, then leftmost corner, in order of where the block starts across
 * the lines, then along them. [bounds]: all rings together, null when nothing
 * is selected.
 */
data class ReaderSelectionOutlineResult(
    val rings: List<List<ReaderOutlineVertex>>,
    val bounds: ReaderSelectionRect?
)

/** One drawing step of [ReaderSelectionOutline.pathCommands]; Android turns them into a Compose Path. */
sealed interface ReaderOutlinePathCommand {
    data class MoveTo(val x: Double, val y: Double) : ReaderOutlinePathCommand
    data class LineTo(val x: Double, val y: Double) : ReaderOutlinePathCommand
    data class CubicTo(
        val x1: Double,
        val y1: Double,
        val x2: Double,
        val y2: Double,
        val x: Double,
        val y: Double
    ) : ReaderOutlinePathCommand
    data object Close : ReaderOutlinePathCommand
}

/**
 * The outline of a selection: one closed, rounded outline per block instead
 * of one rectangle per line ([ReaderSelectionRectMerger]).
 *
 * The fill hugs the base text, sticks out over every reading (ruby), and
 * bridges the leading between neighbouring lines only where they overlap
 * along the line, so a short first or last line gives a stepped outline.
 * Comic selections (one box per column or line of a balloon, with the inked
 * readings as annotations) are always joined into a single block.
 *
 * The Kotlin twin of `jerreaderSelectionOutline` in the reader's page script
 * (`ReaderSelectionTileScript`) and of iOS's `ReaderSelectionOutline.swift`;
 * all three run `shared/parity/selection_outline.json`
 * (`SelectionOutlineParityTest` here, host-test suite `selection-outline` on
 * iOS). The arithmetic is written in the same order on purpose so the three
 * give the same coordinates: keep them in step.
 */
object ReaderSelectionOutline {

    /** Control-point distance of a quarter circle drawn as one cubic curve, as a fraction of the radius. */
    const val KAPPA = 0.5523

    /**
     * More usable base boxes than this in text (a whole chapter selected in a
     * scrolled book) would make the union slow: each line is then a rounded
     * rectangle of its own ([lineRings]; the page script's `MAX_TRACED_BOXES`, 2.5.0).
     */
    const val MAXIMUM_TRACED_BOXES = 300

    private const val SAME_LINE = 0.55
    private const val MIN_EDGE = 0.5
    private const val TIE = 0.01

    fun outline(
        base: List<ReaderSelectionRect>,
        annotations: List<ReaderRubyAnnotationRects>,
        vertical: Boolean,
        options: ReaderSelectionOutlineOptions = ReaderSelectionOutlineOptions()
    ): ReaderSelectionOutlineResult {
        val comic = options.mode == ReaderSelectionOutlineMode.COMIC
        val boxes = base.map { Box(it.x, it.y, it.right, it.bottom) }
        val extentOption = options.pageExtent
        val pageExtent = if (extentOption != null && extentOption.isFinite() && extentOption > 0.0) extentOption else 0.0
        val pageOrigin = if (options.pageOrigin.isFinite()) options.pageOrigin else 0.0

        // 1. Base boxes in line coordinates.
        val items = mutableListOf<Item>()
        val itemAt = HashMap<Int, Item>()
        boxes.forEachIndexed { index, r ->
            if (!usable(r)) return@forEachIndexed
            val item = Item(
                index = index,
                u0 = q(runStart(r, vertical)), u1 = q(runEnd(r, vertical)),
                v0 = q(crossStart(r, vertical)), v1 = q(crossEnd(r, vertical))
            )
            if (pageExtent > 0.0) {
                val x0 = if (vertical) item.v0 else item.u0
                val x1 = if (vertical) item.v1 else item.u1
                item.page = floor(((x0 + x1) / 2.0 - pageOrigin) / pageExtent)
            }
            items.add(item)
            itemAt[index] = item
        }
        if (items.isEmpty()) return ReaderSelectionOutlineResult(emptyList(), null)
        if (!comic && items.size > MAXIMUM_TRACED_BOXES) return lineRings(items, vertical, options)

        // 2. Lines: boxes on one page sharing most of their cross extent.
        val lines = mutableListOf<Line>()
        val ordered = items.sortedWith(Comparator { a, b ->
            when {
                a.page != b.page -> cmp(a.page, b.page)
                a.v0 != b.v0 -> cmp(a.v0, b.v0)
                else -> a.index.compareTo(b.index)
            }
        })
        for (item in ordered) {
            val line = lines.firstOrNull { candidate ->
                candidate.page == item.page && candidate.items.any { sharesLine(it, item) }
            }
            if (line != null) line.items.add(item) else lines.add(Line(lines.size, item.page, item))
        }
        for (line in lines) {
            line.v0 = weightedMedian(line.items) { it.v0 }
            line.v1 = weightedMedian(line.items) { it.v1 }
            if (line.v1 - line.v0 < MIN_EDGE) {
                line.v0 = line.items.minOf { it.v0 }
                line.v1 = line.items.maxOf { it.v1 }
            }
        }
        val t = median(lines.map { it.v1 - it.v0 })
        lines.sortWith(Comparator { a, b ->
            when {
                a.page != b.page -> cmp(a.page, b.page)
                a.v0 != b.v0 -> cmp(a.v0, b.v0)
                a.v1 != b.v1 -> cmp(a.v1, b.v1)
                else -> a.seq.compareTo(b.seq)
            }
        })

        // Runs: pieces of a line closer than the run gap are one run.
        val runGap = if (comic) t else max(1.5, 0.15 * t)
        // Readings on one side of a run closer than this are one bump. A
        // comic's furigana or emphasis dots down a column read as one strip,
        // not a row of scallops; a book keeps one bump per word.
        val bridgeGap = if (comic) t else 0.25 * t
        // A reading longer than its text spaces the text out (2.10.0): a gap
        // of up to T next to a piece with a reading still belongs to the run.
        val withReading = HashSet<Int>()
        for (pair in pairAnnotations(boxes, annotations, vertical)) {
            if (pair.index >= 0 && itemAt.containsKey(pair.index)) withReading.add(pair.index)
        }
        lines.forEachIndexed { k, line ->
            line.k = k
            val pieces = line.items.sortedWith(Comparator { a, b ->
                if (a.u0 != b.u0) cmp(a.u0, b.u0) else a.index.compareTo(b.index)
            })
            for (item in pieces) {
                val last = line.runs.lastOrNull()
                val reading = item.index in withReading
                if (last != null && (item.u0 <= last.e + runGap ||
                        (item.u0 - last.e <= t && (last.reading || reading)))
                ) {
                    if (item.u1 > last.e) {
                        last.e = item.u1
                        last.reading = reading
                    } else if (item.u1 == last.e && reading) {
                        last.reading = true
                    }
                    item.run = last
                } else {
                    val run = Run(item.u0, item.u1, line.runs.size)
                    run.reading = reading
                    line.runs.add(run)
                    item.run = run
                }
                item.line = line
            }
        }

        // 3. Neighbouring lines join when the gap between their bands is at
        // most 1.25T, or, with three lines or more, when their pitch is at
        // most 1.2 times the usual pitch P and the gap at most 2.5T. With
        // three lines or more a pitch over 1.35P is a paragraph break.
        fun centre(line: Line): Double = (line.v0 + line.v1) / 2.0
        val pitches = mutableListOf<Double>()
        for (k in 1 until lines.size) {
            if (lines[k].page == lines[k - 1].page) pitches.add(centre(lines[k]) - centre(lines[k - 1]))
        }
        val pitchP = if (lines.size >= 3 && pitches.isNotEmpty()) median(pitches) else 0.0
        // The gap leaves out the readings standing in it (2.10.0): a line's
        // readings on the side facing its neighbour are not leading.
        val readingsBefore = DoubleArray(lines.size)
        val readingsAfter = DoubleArray(lines.size)
        for (pair in pairAnnotations(boxes, annotations, vertical)) {
            val line = (if (pair.index >= 0) itemAt[pair.index] else null)?.line ?: continue
            val v0 = q(crossStart(pair.rect, vertical))
            val v1 = q(crossEnd(pair.rect, vertical))
            if ((v0 + v1) / 2.0 < (line.v0 + line.v1) / 2.0) {
                readingsBefore[line.k] = max(readingsBefore[line.k], line.v0 - v0)
            } else {
                readingsAfter[line.k] = max(readingsAfter[line.k], v1 - line.v1)
            }
        }
        val joined = BooleanArray(lines.size) { k ->
            if (k == 0 || lines[k].page != lines[k - 1].page) {
                false
            } else {
                val previous = lines[k - 1]
                val line = lines[k]
                val gap = max(0.0, line.v0 - previous.v1 - readingsAfter[k - 1] - readingsBefore[k])
                val pitch = centre(line) - centre(previous)
                when {
                    pitchP > 0.0 && pitch > 1.35 * pitchP -> false
                    gap <= 1.25 * t -> true
                    else -> pitchP > 0.0 && pitch <= 1.2 * pitchP && gap <= 2.5 * t
                }
            }
        }
        // Runs of joined lines overlapping by T or more line up: their starts
        // (ends) within 0.3T of each other move out to the outer one. Any
        // overlap at all is bridged below (2.10.0; until 2.9.0 it took T).
        for (k in 1 until lines.size) {
            if (!joined[k]) continue
            for (a in lines[k - 1].runs) {
                for (b in lines[k].runs) {
                    if (min(a.e, b.e) - max(a.s, b.s) < t) continue
                    if (abs(a.s - b.s) <= 0.3 * t) {
                        val s = min(a.s, b.s)
                        a.s = s
                        b.s = s
                    }
                    if (abs(a.e - b.e) <= 0.3 * t) {
                        val e = max(a.e, b.e)
                        a.e = e
                        b.e = e
                    }
                }
            }
        }

        // 4. Pieces, unpadded. `shift` -1 / 1 marks a piece standing out
        // before / after its band: padding moves it out instead of growing it
        // into the band.
        val rects = mutableListOf<Piece>()
        fun add(u0: Double, u1: Double, v0: Double, v1: Double, shift: Int) {
            val piece = Piece(q(u0), q(u1), q(v0), q(v1), shift)
            if (piece.u1 > piece.u0 && piece.v1 > piece.v0) rects.add(piece)
        }
        for (line in lines) {
            for (run in line.runs) add(run.s, run.e, line.v0, line.v1, 0)
        }
        // A glyph standing out of its band by more than 0.2T (a larger
        // character) keeps its own bump; less is flattened into the band.
        for (line in lines) {
            for (item in line.items) {
                if (line.v0 - item.v0 > 0.2 * t) add(item.u0, item.u1, item.v0, line.v0, -1)
                if (item.v1 - line.v1 > 0.2 * t) add(item.u0, item.u1, line.v1, item.v1, 1)
            }
        }

        // Readings: a bump from the reading's outer edge to the band, along the
        // line no further than 0.5T past the run. Bumps on one side of a run
        // less than 0.25T apart (comic: T) are bridged, and outer edges within 0.15T of
        // the outermost one line up with it.
        val bumps = mutableListOf<Bump>()
        val strays = mutableListOf<Box>()
        pairAnnotations(boxes, annotations, vertical).forEachIndexed { seq, pair ->
            val r = pair.rect
            val item = if (pair.index >= 0) itemAt[pair.index] else null
            val line = item?.line
            val run = item?.run
            if (item == null || line == null || run == null) {
                strays.add(r)
                return@forEachIndexed
            }
            val u0 = max(q(runStart(r, vertical)), run.s - 0.5 * t)
            val u1 = min(q(runEnd(r, vertical)), run.e + 0.5 * t)
            if (u1 - u0 <= MIN_EDGE) return@forEachIndexed
            val v0 = q(crossStart(r, vertical))
            val v1 = q(crossEnd(r, vertical))
            val side = if ((v0 + v1) / 2.0 < (line.v0 + line.v1) / 2.0) -1 else 1
            val outer = if (side < 0) v0 else v1
            if (if (side < 0) outer >= line.v0 else outer <= line.v1) return@forEachIndexed
            bumps.add(Bump(line, run, side, u0, u1, outer, seq))
        }
        bumps.sortWith(Comparator { a, b ->
            when {
                a.line.k != b.line.k -> a.line.k.compareTo(b.line.k)
                a.run.k != b.run.k -> a.run.k.compareTo(b.run.k)
                a.side != b.side -> a.side.compareTo(b.side)
                a.u0 != b.u0 -> cmp(a.u0, b.u0)
                else -> a.seq.compareTo(b.seq)
            }
        })
        val groups = mutableListOf<MutableList<Bump>>()
        var groupReach = 0.0
        for (bump in bumps) {
            val first = groups.lastOrNull()?.first()
            if (first != null && first.line === bump.line && first.run === bump.run &&
                first.side == bump.side && bump.u0 <= groupReach + bridgeGap
            ) {
                groups.last().add(bump)
                groupReach = max(groupReach, bump.u1)
            } else {
                groups.add(mutableListOf(bump))
                groupReach = bump.u1
            }
        }
        for (group in groups) {
            val side = group[0].side
            val line = group[0].line
            fun outward(a: Double, b: Double): Double = if (side < 0) min(a, b) else max(a, b)
            fun inward(a: Double, b: Double): Double = if (side < 0) max(a, b) else min(a, b)
            fun piece(u0: Double, u1: Double, outer: Double) {
                if (side < 0) add(u0, u1, outer, line.v0, -1) else add(u0, u1, line.v1, outer, 1)
            }
            var most = group[0].outer
            for (b in group) most = outward(most, b.outer)
            for (b in group) {
                if (abs(b.outer - most) <= 0.15 * t) b.outer = most
            }
            var reach = group[0].u1
            var reachOuter = group[0].outer
            group.forEachIndexed { k, b ->
                if (k > 0 && b.u0 > reach) piece(reach, b.u0, inward(reachOuter, b.outer))
                piece(b.u0, b.u1, b.outer)
                if (b.u1 > reach) {
                    reach = b.u1
                    reachOuter = b.outer
                } else if (b.u1 == reach) {
                    reachOuter = outward(reachOuter, b.outer)
                }
            }
        }

        // Leading between joined lines, wherever their runs overlap.
        for (k in 1 until lines.size) {
            if (!joined[k] || lines[k].v0 <= lines[k - 1].v1) continue
            for (a in lines[k - 1].runs) {
                for (b in lines[k].runs) {
                    val s = max(a.s, b.s)
                    val e = min(a.e, b.e)
                    if (e - s > 0.0) add(s, e, lines[k - 1].v1, lines[k].v0, 0)
                }
            }
        }
        // A reading too far from its text is a block of its own.
        for (r in strays) {
            add(runStart(r, vertical), runEnd(r, vertical), crossStart(r, vertical), crossEnd(r, vertical), 0)
        }

        // 5. Blocks: pieces sharing an edge or overlapping (touching corners
        // do not join). The root of a block is its first piece.
        val parent = mutableListOf<Int>()
        fun find(i: Int): Int {
            var k = i
            while (parent[k] != k) {
                parent[k] = parent[parent[k]]
                k = parent[k]
            }
            return k
        }
        fun join(i: Int, j: Int) {
            val a = find(i)
            val b = find(j)
            if (a < b) parent[b] = a else if (b < a) parent[a] = b
        }
        fun overlapU(a: Piece, b: Piece): Double = min(a.u1, b.u1) - max(a.u0, b.u0)
        fun overlapV(a: Piece, b: Piece): Double = min(a.v1, b.v1) - max(a.v0, b.v0)
        fun link(i: Int) {
            parent.add(i)
            for (j in 0 until i) {
                val ou = overlapU(rects[j], rects[i])
                val ov = overlapV(rects[j], rects[i])
                if ((ou > 0.0 && ov >= 0.0) || (ou >= 0.0 && ov > 0.0)) join(j, i)
            }
        }
        for (i in rects.indices) link(i)
        if (comic) {
            // A comic selection is one block: join the two nearest blocks with
            // a neck T wide until one is left.
            var guard = rects.size
            while (guard > 0) {
                guard -= 1
                var bestI = -1
                var bestJ = -1
                var bestD = 0.0
                var bestS = 0.0
                for (i in rects.indices) {
                    for (j in i + 1 until rects.size) {
                        if (find(i) == find(j)) continue
                        val gu = max(0.0, -overlapU(rects[i], rects[j]))
                        val gv = max(0.0, -overlapV(rects[i], rects[j]))
                        val d = max(gu, gv)
                        if (bestI < 0 || d < bestD || (d == bestD && gu + gv < bestS)) {
                            bestI = i
                            bestJ = j
                            bestD = d
                            bestS = gu + gv
                        }
                    }
                }
                if (bestI < 0) break
                val a = rects[bestI]
                val b = rects[bestJ]
                val ou = overlapU(a, b)
                val ov = overlapV(a, b)
                val half = t / 2.0
                val cu = (min(a.u1, b.u1) + max(a.u0, b.u0)) / 2.0
                val cv = (min(a.v1, b.v1) + max(a.v0, b.v0)) / 2.0
                val count = rects.size
                if (ou >= 0.0 && ov >= 0.0) {
                    add(cu - half, cu + half, cv - half, cv + half, 0)
                } else if (ou >= 0.0) {
                    add(cu - half, cu + half, min(a.v1, b.v1), max(a.v0, b.v0), 0)
                } else if (ov >= 0.0) {
                    add(min(a.u1, b.u1), max(a.u0, b.u0), cv - half, cv + half, 0)
                } else {
                    add(
                        min(a.u1, b.u1) - half, max(a.u0, b.u0) + half,
                        min(a.v1, b.v1) - half, max(a.v0, b.v0) + half, 0
                    )
                }
                if (rects.size == count) break
                link(count)
            }
        }

        // 6. Padding, then one outline per block.
        val fontOption = options.fontSize
        val fontSize = if (fontOption != null && fontOption.isFinite() && fontOption > 0.0) fontOption else t
        val paddingOption = options.padding
        val pad = if (paddingOption != null && paddingOption.isFinite() && paddingOption >= 0.0) {
            paddingOption
        } else if (comic) {
            0.15 * fontSize
        } else {
            min(2.0, max(0.5, 0.06 * t))
        }
        val padU = if (comic) pad else 0.0
        val radiusOption = options.maxRadius
        val cap = if (radiusOption != null && radiusOption.isFinite() && radiusOption >= 0.0) {
            radiusOption
        } else if (comic) {
            0.25 * fontSize
        } else {
            3.0
        }
        val blocks = mutableListOf<Block>()
        val blockAt = HashMap<Int, Block>()
        rects.forEachIndexed { i, r ->
            val u0 = q(r.u0 - padU)
            val u1 = q(r.u1 + padU)
            val v0 = q(if (r.shift > 0) r.v0 + pad else r.v0 - pad)
            val v1 = q(if (r.shift < 0) r.v1 - pad else r.v1 + pad)
            val x0 = if (vertical) v0 else u0
            val x1 = if (vertical) v1 else u1
            val y0 = if (vertical) u0 else v0
            val y1 = if (vertical) u1 else v1
            if (x1 - x0 < MIN_EDGE || y1 - y0 < MIN_EDGE) return@forEachIndexed
            val root = find(i)
            val block = blockAt.getOrPut(root) { Block(root).also { blocks.add(it) } }
            block.x0.add(x0)
            block.x1.add(x1)
            block.y0.add(y0)
            block.y1.add(y1)
        }
        val outlines = mutableListOf<Outlined>()
        for (block in blocks) {
            snapAxis(block.x0, block.x1)
            snapAxis(block.y0, block.y1)
            val ring = trace(block, cap) ?: continue
            var left = ring[0].x
            var top = ring[0].y
            var right = ring[0].x
            var bottom = ring[0].y
            for (p in ring) {
                left = min(left, p.x)
                top = min(top, p.y)
                right = max(right, p.x)
                bottom = max(bottom, p.y)
            }
            outlines.add(Outlined(ring, left, top, right, bottom, block.root))
        }
        if (outlines.isEmpty()) return ReaderSelectionOutlineResult(emptyList(), null)
        outlines.sortWith(Comparator { a, b ->
            val av = if (vertical) a.left else a.top
            val bv = if (vertical) b.left else b.top
            val au = if (vertical) a.top else a.left
            val bu = if (vertical) b.top else b.left
            when {
                av != bv -> cmp(av, bv)
                au != bu -> cmp(au, bu)
                else -> a.root.compareTo(b.root)
            }
        })
        var left = outlines[0].left
        var top = outlines[0].top
        var right = outlines[0].right
        var bottom = outlines[0].bottom
        for (o in outlines) {
            left = min(left, o.left)
            top = min(top, o.top)
            right = max(right, o.right)
            bottom = max(bottom, o.bottom)
        }
        return ReaderSelectionOutlineResult(
            rings = outlines.map { it.ring },
            bounds = ReaderSelectionRect(x = left, y = top, width = right - left, height = bottom - top)
        )
    }

    /**
     * One rounded rectangle per line, readings left out, nothing joined
     * (2.5.0): boxes in order of page, then across the lines, each joining the
     * line before when it shares it. Padding and corner cap as in text.
     */
    private fun lineRings(
        items: List<Item>,
        vertical: Boolean,
        options: ReaderSelectionOutlineOptions
    ): ReaderSelectionOutlineResult {
        class Row(val seq: Int, val page: Double, var u0: Double, var u1: Double, var v0: Double, var v1: Double)
        val rows = mutableListOf<Row>()
        val ordered = items.sortedWith(Comparator { a, b ->
            when {
                a.page != b.page -> cmp(a.page, b.page)
                a.v0 != b.v0 -> cmp(a.v0, b.v0)
                else -> a.index.compareTo(b.index)
            }
        })
        for (item in ordered) {
            val row = rows.lastOrNull()
            if (row != null && row.page == item.page && sharesBand(row.v0, row.v1, item.v0, item.v1)) {
                row.u0 = min(row.u0, item.u0)
                row.u1 = max(row.u1, item.u1)
                row.v0 = min(row.v0, item.v0)
                row.v1 = max(row.v1, item.v1)
            } else {
                rows.add(Row(rows.size, item.page, item.u0, item.u1, item.v0, item.v1))
            }
        }
        val thickness = median(rows.map { it.v1 - it.v0 })
        val paddingOption = options.padding
        val pad = if (paddingOption != null && paddingOption.isFinite() && paddingOption >= 0.0) {
            paddingOption
        } else {
            min(2.0, max(0.5, 0.06 * thickness))
        }
        val radiusOption = options.maxRadius
        val cap = if (radiusOption != null && radiusOption.isFinite() && radiusOption >= 0.0) radiusOption else 3.0
        val boxes = mutableListOf<Outlined>()
        for (row in rows) {
            val v0 = q(row.v0 - pad)
            val v1 = q(row.v1 + pad)
            val x0 = if (vertical) v0 else row.u0
            val x1 = if (vertical) v1 else row.u1
            val y0 = if (vertical) row.u0 else v0
            val y1 = if (vertical) row.u1 else v1
            if (x1 - x0 < MIN_EDGE || y1 - y0 < MIN_EDGE) continue
            val r = min(cap, min(x1 - x0, y1 - y0) / 2.0)
            val ring = listOf(
                ReaderOutlineVertex(x0, y0, r), ReaderOutlineVertex(x1, y0, r),
                ReaderOutlineVertex(x1, y1, r), ReaderOutlineVertex(x0, y1, r)
            )
            boxes.add(Outlined(ring, x0, y0, x1, y1, row.seq))
        }
        if (boxes.isEmpty()) return ReaderSelectionOutlineResult(emptyList(), null)
        boxes.sortWith(Comparator { a, b ->
            val av = if (vertical) a.left else a.top
            val bv = if (vertical) b.left else b.top
            val au = if (vertical) a.top else a.left
            val bu = if (vertical) b.top else b.left
            when {
                av != bv -> cmp(av, bv)
                au != bu -> cmp(au, bu)
                else -> a.root.compareTo(b.root)
            }
        })
        var left = boxes[0].left
        var top = boxes[0].top
        var right = boxes[0].right
        var bottom = boxes[0].bottom
        for (o in boxes) {
            left = min(left, o.left)
            top = min(top, o.top)
            right = max(right, o.right)
            bottom = max(bottom, o.bottom)
        }
        return ReaderSelectionOutlineResult(
            rings = boxes.map { it.ring },
            bounds = ReaderSelectionRect(x = left, y = top, width = right - left, height = bottom - top)
        )
    }

    /**
     * The rings as drawing steps moved by ([dx], [dy]): straight edges, and
     * each rounded corner as one cubic curve whose control points sit [KAPPA]
     * of the radius in from its ends, as the page script's
     * `jerreaderOutlinePathData` and iOS's `cgPath` draw them. One closed
     * subpath per ring.
     */
    fun pathCommands(
        rings: List<List<ReaderOutlineVertex>>,
        dx: Double = 0.0,
        dy: Double = 0.0
    ): List<ReaderOutlinePathCommand> {
        val commands = mutableListOf<ReaderOutlinePathCommand>()
        fun sign(n: Double): Double = if (n > 0.0) 1.0 else if (n < 0.0) -1.0 else 0.0
        for (ring in rings) {
            val count = ring.size
            if (count < 3) continue
            for (k in 0 until count) {
                val corner = ring[k]
                val before = ring[(k + count - 1) % count]
                val after = ring[(k + 1) % count]
                val inX = sign(corner.x - before.x)
                val inY = sign(corner.y - before.y)
                val outX = sign(after.x - corner.x)
                val outY = sign(after.y - corner.y)
                val radius = if (corner.r.isFinite() && corner.r > 0.0) corner.r else 0.0
                val startX = corner.x - inX * radius
                val startY = corner.y - inY * radius
                commands.add(
                    if (k == 0) {
                        ReaderOutlinePathCommand.MoveTo(startX + dx, startY + dy)
                    } else {
                        ReaderOutlinePathCommand.LineTo(startX + dx, startY + dy)
                    }
                )
                if (radius > 0.0) {
                    val pull = radius * KAPPA
                    val endX = corner.x + outX * radius
                    val endY = corner.y + outY * radius
                    commands.add(
                        ReaderOutlinePathCommand.CubicTo(
                            startX + inX * pull + dx, startY + inY * pull + dy,
                            endX - outX * pull + dx, endY - outY * pull + dy,
                            endX + dx, endY + dy
                        )
                    )
                }
            }
            commands.add(ReaderOutlinePathCommand.Close)
        }
        return commands
    }

    // Annotation pairing (as the page script's jerreaderSelectionPairAnnotations
    // and ReaderSelectionRectMerger): each usable annotation box joins the
    // selected base box it overlaps most along the line, then the nearest
    // across it, if it overlaps it along the line and sits no further from it,
    // across the line, than that box is thick. A partly selected annotation is
    // first clipped to the selected base boxes.
    private class Paired(val rect: Box, val index: Int)

    private fun pairAnnotations(
        base: List<Box>,
        annotations: List<ReaderRubyAnnotationRects>,
        vertical: Boolean
    ): List<Paired> {
        val lines: List<Box?> = base.map { if (usable(it)) it else null }
        val pairs = mutableListOf<Paired>()
        for (annotation in annotations) {
            val candidates = annotation.baseIndices.filter { it >= 0 && it < lines.size && lines[it] != null }
            for (rect in annotation.rects) {
                val raw = Box(rect.x, rect.y, rect.right, rect.bottom)
                if (!usable(raw)) continue
                val r = raw.copy()
                if (!annotation.baseFullySelected && candidates.isNotEmpty()) {
                    // Only the kana over the selected kanji belong to the selection.
                    val start = max(runStart(r, vertical), candidates.minOf { runStart(lines[it]!!, vertical) })
                    val end = min(runEnd(r, vertical), candidates.maxOf { runEnd(lines[it]!!, vertical) })
                    if (end - start <= MIN_EDGE) continue
                    if (vertical) {
                        r.top = start
                        r.bottom = end
                    } else {
                        r.left = start
                        r.right = end
                    }
                }
                var best = -1
                var bestOverlap = Double.NEGATIVE_INFINITY
                var bestGap = Double.POSITIVE_INFINITY
                for (candidate in candidates) {
                    val line = lines[candidate]!!
                    val overlap = min(runEnd(line, vertical), runEnd(r, vertical)) -
                        max(runStart(line, vertical), runStart(r, vertical))
                    val gap = max(
                        0.0,
                        max(
                            crossStart(line, vertical) - crossEnd(r, vertical),
                            crossStart(r, vertical) - crossEnd(line, vertical)
                        )
                    )
                    if (overlap > bestOverlap + TIE || (abs(overlap - bestOverlap) <= TIE && gap < bestGap)) {
                        best = candidate
                        bestOverlap = overlap
                        bestGap = gap
                    }
                }
                val thickness = if (best >= 0) {
                    crossEnd(lines[best]!!, vertical) - crossStart(lines[best]!!, vertical)
                } else {
                    0.0
                }
                pairs.add(Paired(r, if (best >= 0 && bestOverlap > 0.0 && bestGap <= thickness) best else -1))
            }
        }
        return pairs
    }

    // Helpers.

    /** A box as left/top/right/bottom, the way the page script reads a DOMRect. */
    private data class Box(var left: Double, var top: Double, var right: Double, var bottom: Double)

    /** Rounds half up to the 1/64 grid (`round` would round half to even). */
    private fun q(n: Double): Double = floor(n * 64.0 + 0.5) / 64.0

    /** Orders two doubles with plain comparisons (no -0.0 / 0.0 distinction). */
    private fun cmp(a: Double, b: Double): Int = if (a < b) -1 else if (a > b) 1 else 0

    private fun usable(r: Box): Boolean =
        r.left.isFinite() && r.top.isFinite() && r.right.isFinite() && r.bottom.isFinite() &&
            r.right - r.left > MIN_EDGE && r.bottom - r.top > MIN_EDGE

    private fun crossStart(r: Box, vertical: Boolean): Double = if (vertical) r.left else r.top
    private fun crossEnd(r: Box, vertical: Boolean): Double = if (vertical) r.right else r.bottom
    private fun runStart(r: Box, vertical: Boolean): Double = if (vertical) r.top else r.left
    private fun runEnd(r: Box, vertical: Boolean): Double = if (vertical) r.bottom else r.right

    private fun median(values: List<Double>): Double {
        val sorted = values.sortedWith(Comparator { a, b -> cmp(a, b) })
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2.0
    }

    private fun sharesLine(a: Item, b: Item): Boolean = sharesBand(a.v0, a.v1, b.v0, b.v1)

    /** Whether bands a0..a1 and b0..b1 overlap by most of the thinner one. */
    private fun sharesBand(a0: Double, a1: Double, b0: Double, b1: Double): Boolean {
        val overlap = min(a1, b1) - max(a0, b0)
        if (overlap <= 0.0) return false
        return overlap / min(a1 - a0, b1 - b0) >= SAME_LINE
    }

    /** The value of [key] at half the line's length, boxes taken in order of that value. */
    private fun weightedMedian(members: List<Item>, key: (Item) -> Double): Double {
        var total = 0.0
        for (m in members) total += m.u1 - m.u0
        val sorted = members.sortedWith(Comparator { a, b ->
            val ka = key(a)
            val kb = key(b)
            if (ka != kb) cmp(ka, kb) else a.index.compareTo(b.index)
        })
        var sum = 0.0
        for (m in sorted) {
            sum += m.u1 - m.u0
            if (sum * 2.0 >= total) return key(m)
        }
        return key(sorted[sorted.size - 1])
    }

    private fun unique(values: List<Double>): List<Double> {
        val out = mutableListOf<Double>()
        for (v in values.sortedWith(Comparator { a, b -> cmp(a, b) })) {
            if (out.isEmpty() || v != out[out.size - 1]) out.add(v)
        }
        return out
    }

    private fun indexIn(list: List<Double>, value: Double): Int {
        var lo = 0
        var hi = list.size - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (list[mid] < value) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /**
     * Coordinates closer than [MIN_EDGE] (chained) collapse outwards: starts
     * to the lowest of them, ends to the highest, so no edge is shorter.
     */
    private fun snapAxis(starts: MutableList<Double>, ends: MutableList<Double>) {
        val values = unique(starts + ends)
        val low = mutableListOf<Double>()
        val high = mutableListOf<Double>()
        var first = 0
        var k = 1
        while (k <= values.size) {
            if (k < values.size && values[k] - values[k - 1] < MIN_EDGE) {
                k += 1
                continue
            }
            repeat(k - first) {
                low.add(values[first])
                high.add(values[k - 1])
            }
            first = k
            k += 1
        }
        for (i in starts.indices) starts[i] = low[indexIn(values, starts[i])]
        for (i in ends.indices) ends[i] = high[indexIn(values, ends[i])]
    }

    /**
     * The outer boundary of a union of boxes: a grid on their coordinates,
     * holes filled (cells the outside cannot reach edge to edge), traced
     * clockwise from the top-left cell with collinear points dropped.
     */
    private fun trace(block: Block, cap: Double): List<ReaderOutlineVertex>? {
        val xs = unique(block.x0 + block.x1)
        val ys = unique(block.y0 + block.y1)
        val w = xs.size + 1
        val h = ys.size + 1
        val filled = BooleanArray(w * h)
        for (k in block.x0.indices) {
            val i0 = indexIn(xs, block.x0[k])
            val i1 = indexIn(xs, block.x1[k])
            val j0 = indexIn(ys, block.y0[k])
            val j1 = indexIn(ys, block.y1[k])
            for (j in j0 until j1) {
                for (i in i0 until i1) filled[(j + 1) * w + i + 1] = true
            }
        }
        val outside = BooleanArray(w * h)
        val stack = mutableListOf(0)
        outside[0] = true
        fun visit(i: Int, j: Int) {
            if (i < 0 || j < 0 || i >= w || j >= h) return
            val n = j * w + i
            if (filled[n] || outside[n]) return
            outside[n] = true
            stack.add(n)
        }
        while (stack.isNotEmpty()) {
            val cell = stack.removeAt(stack.size - 1)
            val ci = cell % w
            val cj = (cell - ci) / w
            visit(ci + 1, cj)
            visit(ci - 1, cj)
            visit(ci, cj + 1)
            visit(ci, cj - 1)
        }
        fun solid(i: Int, j: Int): Boolean = i >= 0 && j >= 0 && i < w && j < h && !outside[j * w + i]
        val vw = w + 1
        val next = IntArray(vw * (h + 1)) { -1 }
        var start = -1
        for (j in 1 until h - 1) {
            for (i in 1 until w - 1) {
                if (!solid(i, j)) continue
                if (start < 0) start = j * vw + i
                if (!solid(i, j - 1)) next[j * vw + i] = j * vw + i + 1
                if (!solid(i + 1, j)) next[j * vw + i + 1] = (j + 1) * vw + i + 1
                if (!solid(i, j + 1)) next[(j + 1) * vw + i + 1] = (j + 1) * vw + i
                if (!solid(i - 1, j)) next[(j + 1) * vw + i] = j * vw + i
            }
        }
        if (start < 0) return null
        val path = mutableListOf<Int>()
        var vertex = start
        var guard = next.size
        while (guard > 0) {
            guard -= 1
            path.add(vertex)
            vertex = next[vertex]
            if (vertex < 0) return null
            if (vertex == start) break
        }
        if (vertex != start) return null
        val xsOut = mutableListOf<Double>()
        val ysOut = mutableListOf<Double>()
        val n = path.size
        for (k in 0 until n) {
            val before = path[(k + n - 1) % n]
            val here = path[k]
            val after = path[(k + 1) % n]
            if (here - before == after - here) continue
            val i = here % vw
            val j = (here - i) / vw
            xsOut.add(xs[i - 1])
            ysOut.add(ys[j - 1])
        }
        val m = xsOut.size
        if (m < 4) return null
        fun length(a: Int, b: Int): Double = abs(xsOut[b] - xsOut[a]) + abs(ysOut[b] - ysOut[a])
        return List(m) { k ->
            val before = length((k + m - 1) % m, k)
            val after = length(k, (k + 1) % m)
            ReaderOutlineVertex(xsOut[k], ysOut[k], min(cap, min(before, after) / 2.0))
        }
    }

    // Working types.

    private class Item(
        val index: Int,
        val u0: Double,
        val u1: Double,
        val v0: Double,
        val v1: Double
    ) {
        var page = 0.0
        var line: Line? = null
        var run: Run? = null
    }

    private class Run(var s: Double, var e: Double, val k: Int) {
        /** Whether the piece ending the run so far carries a reading. */
        var reading = false
    }

    private class Line(val seq: Int, val page: Double, item: Item) {
        val items = mutableListOf(item)
        val runs = mutableListOf<Run>()
        var v0 = 0.0
        var v1 = 0.0
        var k = 0
    }

    private class Bump(
        val line: Line,
        val run: Run,
        val side: Int,
        val u0: Double,
        val u1: Double,
        var outer: Double,
        val seq: Int
    )

    private class Piece(val u0: Double, val u1: Double, val v0: Double, val v1: Double, val shift: Int)

    private class Block(val root: Int) {
        val x0 = mutableListOf<Double>()
        val x1 = mutableListOf<Double>()
        val y0 = mutableListOf<Double>()
        val y1 = mutableListOf<Double>()
    }

    private class Outlined(
        val ring: List<ReaderOutlineVertex>,
        val left: Double,
        val top: Double,
        val right: Double,
        val bottom: Double,
        val root: Int
    )
}

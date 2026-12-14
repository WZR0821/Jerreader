import CoreGraphics
import Foundation

/// The outline of a selection: one closed, rounded outline per block instead
/// of one rectangle per line.
///
/// The fill hugs the base text, sticks out over every reading (ruby), and
/// bridges the leading between neighbouring lines only where they overlap
/// along the line, so a short first or last line gives a stepped outline.
/// Comic selections (one box per column or line of a balloon, with the inked
/// readings as annotations) are always joined into a single block.
///
/// This is the Swift twin of `jerreaderSelectionOutline` in
/// `ReaderSelectionTileScript.source` (the page script both platforms run)
/// and of Kotlin's `ReaderSelectionOutline`; all three run the cases in
/// `shared/parity/selection_outline.json` (host-test suite
/// `selection-outline`). Keep them in step: the arithmetic is written in
/// the same order on purpose, so the three give the same coordinates.
///
/// Pure geometry on Foundation and CoreGraphics only: it builds for macOS
/// host tests as well as iOS.
enum ReaderSelectionOutline {

    /// The boxes of one ruby annotation. `baseIndices` point into the base
    /// boxes: the selected text the reading sits over (for comics, the column
    /// the inked reading is next to). `fullySelected` is false when only part
    /// of the annotated text is selected; the reading is then clipped, along
    /// the line, to the selected base boxes.
    struct Annotation {
        var baseIndices: [Int]
        var rects: [CGRect]
        var fullySelected: Bool = true

        init(baseIndices: [Int], rects: [CGRect], fullySelected: Bool = true) {
            self.baseIndices = baseIndices
            self.rects = rects
            self.fullySelected = fullySelected
        }
    }

    enum Mode {
        case text
        /// Always one block: blocks left apart are joined by a neck T wide.
        case comic
    }

    struct Options {
        var mode: Mode = .text
        /// Page width. Boxes on different pages never share a line or a
        /// block. Paginated books turn pages sideways in horizontal and
        /// vertical writing alike, so the page always comes from x:
        /// `floor((centre x - pageOrigin) / pageExtent)`.
        var pageExtent: Double?
        var pageOrigin: Double = 0
        /// Across the line in text mode (default clamp(0.06T, 0.5, 2)); on
        /// every side in comic mode (default 0.15 x font size).
        var padding: Double?
        /// Corner radius cap (default 3 in text, 0.25 x font size in comic).
        var maxRadius: Double?
        /// Comic glyph size (default T, the median line thickness).
        var fontSize: Double?

        init(mode: Mode = .text, pageExtent: Double? = nil, pageOrigin: Double = 0,
             padding: Double? = nil, maxRadius: Double? = nil, fontSize: Double? = nil) {
            self.mode = mode
            self.pageExtent = pageExtent
            self.pageOrigin = pageOrigin
            self.padding = padding
            self.maxRadius = maxRadius
            self.fontSize = fontSize
        }
    }

    /// A corner of an outline; `r` is its radius (0 = square).
    struct Vertex: Equatable {
        var x: Double
        var y: Double
        var r: Double
    }

    struct Result {
        /// One ring per block, clockwise on screen (y down), starting at its
        /// topmost, then leftmost corner. Rings are in order of where their
        /// block starts across the lines, then along them.
        var rings: [[Vertex]]
        /// All rings together; nil when nothing is selected.
        var bounds: CGRect?
    }

    /// Control-point distance of a quarter circle drawn as one cubic curve,
    /// as a fraction of the radius (the page script uses the same value).
    static let kappa = 0.5523

    /// More usable base boxes than this in text (a whole chapter selected in
    /// a scrolled book) would make the union slow: each line is then a
    /// rounded rectangle of its own (`lineRings`; the page script's
    /// `MAX_TRACED_BOXES`, 2.5.0).
    static let maximumTracedBoxes = 300

    // MARK: - Outline

    static func outline(
        base: [CGRect],
        annotations: [Annotation],
        vertical: Bool,
        options: Options = Options()
    ) -> Result {
        let comic = options.mode == .comic
        let boxes = base.map(Box.init)
        let pageExtent = finite(options.pageExtent) && options.pageExtent! > 0 ? options.pageExtent! : 0
        let pageOrigin = options.pageOrigin.isFinite ? options.pageOrigin : 0

        // 1. Base boxes in line coordinates.
        var items: [Item] = []
        var itemAt: [Int: Item] = [:]
        for (index, r) in boxes.enumerated() where usable(r) {
            let item = Item(
                index: index,
                u0: q(runStart(r, vertical)), u1: q(runEnd(r, vertical)),
                v0: q(crossStart(r, vertical)), v1: q(crossEnd(r, vertical))
            )
            if pageExtent > 0 {
                let x0 = vertical ? item.v0 : item.u0
                let x1 = vertical ? item.v1 : item.u1
                item.page = (((x0 + x1) / 2 - pageOrigin) / pageExtent).rounded(.down)
            }
            items.append(item)
            itemAt[index] = item
        }
        if items.isEmpty { return Result(rings: [], bounds: nil) }
        if !comic && items.count > maximumTracedBoxes {
            return lineRings(items, vertical: vertical, options: options)
        }

        // 2. Lines: boxes on one page sharing most of their cross extent.
        var lines: [Line] = []
        let ordered = items.sorted { a, b in
            if a.page != b.page { return a.page < b.page }
            if a.v0 != b.v0 { return a.v0 < b.v0 }
            return a.index < b.index
        }
        for item in ordered {
            if let line = lines.first(where: { candidate in
                candidate.page == item.page && candidate.items.contains { sharesLine($0, item) }
            }) {
                line.items.append(item)
            } else {
                lines.append(Line(seq: lines.count, page: item.page, item: item))
            }
        }
        for line in lines {
            line.v0 = weightedMedian(line.items) { $0.v0 }
            line.v1 = weightedMedian(line.items) { $0.v1 }
            if line.v1 - line.v0 < minEdge {
                line.v0 = line.items.map(\.v0).min()!
                line.v1 = line.items.map(\.v1).max()!
            }
        }
        let t = median(lines.map { $0.v1 - $0.v0 })
        lines.sort { a, b in
            if a.page != b.page { return a.page < b.page }
            if a.v0 != b.v0 { return a.v0 < b.v0 }
            if a.v1 != b.v1 { return a.v1 < b.v1 }
            return a.seq < b.seq
        }

        // Runs: pieces of a line closer than the run gap are one run.
        let runGap = comic ? t : max(1.5, 0.15 * t)
        // Readings on one side of a run closer than this are one bump. A
        // comic's furigana or emphasis dots down a column read as one strip,
        // not a row of scallops; a book keeps one bump per word.
        let bridgeGap = comic ? t : 0.25 * t
        // A reading longer than its text spaces the text out (2.10.0): a gap
        // of up to T next to a piece with a reading still belongs to the run.
        var withReading = Set<Int>()
        for pair in pairAnnotations(boxes, annotations, vertical: vertical)
        where pair.index >= 0 && itemAt[pair.index] != nil {
            withReading.insert(pair.index)
        }
        for (k, line) in lines.enumerated() {
            line.k = k
            let pieces = line.items.sorted { a, b in
                if a.u0 != b.u0 { return a.u0 < b.u0 }
                return a.index < b.index
            }
            for item in pieces {
                let reading = withReading.contains(item.index)
                if let last = line.runs.last,
                   item.u0 <= last.e + runGap
                    || (item.u0 - last.e <= t && (last.reading || reading)) {
                    if item.u1 > last.e {
                        last.e = item.u1
                        last.reading = reading
                    } else if item.u1 == last.e && reading {
                        last.reading = true
                    }
                    item.run = last
                } else {
                    let run = Run(s: item.u0, e: item.u1, k: line.runs.count)
                    run.reading = reading
                    line.runs.append(run)
                    item.run = run
                }
                item.line = line
            }
        }

        // 3. Neighbouring lines join when the gap between their bands is at
        // most 1.25T, or, with three lines or more, when their pitch is at
        // most 1.2 times the usual pitch P and the gap at most 2.5T. With
        // three lines or more a pitch over 1.35P is a paragraph break.
        func centre(_ line: Line) -> Double { (line.v0 + line.v1) / 2 }
        var pitches: [Double] = []
        for k in lines.indices.dropFirst() where lines[k].page == lines[k - 1].page {
            pitches.append(centre(lines[k]) - centre(lines[k - 1]))
        }
        let pitchP = lines.count >= 3 && !pitches.isEmpty ? median(pitches) : 0
        // The gap leaves out the readings standing in it (2.10.0): a line's
        // readings on the side facing its neighbour are not leading.
        var readingsBefore = [Double](repeating: 0, count: lines.count)
        var readingsAfter = [Double](repeating: 0, count: lines.count)
        for pair in pairAnnotations(boxes, annotations, vertical: vertical) {
            guard pair.index >= 0, let line = itemAt[pair.index]?.line else { continue }
            let v0 = q(crossStart(pair.rect, vertical))
            let v1 = q(crossEnd(pair.rect, vertical))
            if (v0 + v1) / 2 < (line.v0 + line.v1) / 2 {
                readingsBefore[line.k] = max(readingsBefore[line.k], line.v0 - v0)
            } else {
                readingsAfter[line.k] = max(readingsAfter[line.k], v1 - line.v1)
            }
        }
        let joined: [Bool] = lines.indices.map { k in
            if k == 0 || lines[k].page != lines[k - 1].page { return false }
            let previous = lines[k - 1]
            let line = lines[k]
            let gap = max(0, line.v0 - previous.v1 - readingsAfter[k - 1] - readingsBefore[k])
            let pitch = centre(line) - centre(previous)
            if pitchP > 0 && pitch > 1.35 * pitchP { return false }
            if gap <= 1.25 * t { return true }
            return pitchP > 0 && pitch <= 1.2 * pitchP && gap <= 2.5 * t
        }
        // Runs of joined lines overlapping by T or more line up: their starts
        // (ends) within 0.3T of each other move out to the outer one. Any
        // overlap at all is bridged below (2.10.0; until 2.9.0 it took T).
        for k in lines.indices.dropFirst() where joined[k] {
            for a in lines[k - 1].runs {
                for b in lines[k].runs {
                    if min(a.e, b.e) - max(a.s, b.s) < t { continue }
                    if abs(a.s - b.s) <= 0.3 * t {
                        let s = min(a.s, b.s)
                        a.s = s
                        b.s = s
                    }
                    if abs(a.e - b.e) <= 0.3 * t {
                        let e = max(a.e, b.e)
                        a.e = e
                        b.e = e
                    }
                }
            }
        }

        // 4. Pieces, unpadded. `shift` -1 / 1 marks a piece standing out
        // before / after its band: padding moves it out instead of growing
        // it into the band.
        var rects: [Piece] = []
        func add(_ u0: Double, _ u1: Double, _ v0: Double, _ v1: Double, _ shift: Int) {
            let piece = Piece(u0: q(u0), u1: q(u1), v0: q(v0), v1: q(v1), shift: shift)
            if piece.u1 > piece.u0 && piece.v1 > piece.v0 { rects.append(piece) }
        }
        for line in lines {
            for run in line.runs { add(run.s, run.e, line.v0, line.v1, 0) }
        }
        // A glyph standing out of its band by more than 0.2T (a larger
        // character) keeps its own bump; less is flattened into the band.
        for line in lines {
            for item in line.items {
                if line.v0 - item.v0 > 0.2 * t { add(item.u0, item.u1, item.v0, line.v0, -1) }
                if item.v1 - line.v1 > 0.2 * t { add(item.u0, item.u1, line.v1, item.v1, 1) }
            }
        }

        // Readings: a bump from the reading's outer edge to the band, along
        // the line no further than 0.5T past the run. Bumps on one side of a
        // run less than 0.25T apart (comic: T) are bridged, and outer edges within
        // 0.15T of the outermost one line up with it.
        var bumps: [Bump] = []
        var strays: [Box] = []
        for (seq, pair) in pairAnnotations(boxes, annotations, vertical: vertical).enumerated() {
            let r = pair.rect
            guard pair.index >= 0, let item = itemAt[pair.index], let line = item.line,
                  let run = item.run else {
                strays.append(r)
                continue
            }
            let u0 = max(q(runStart(r, vertical)), run.s - 0.5 * t)
            let u1 = min(q(runEnd(r, vertical)), run.e + 0.5 * t)
            if u1 - u0 <= minEdge { continue }
            let v0 = q(crossStart(r, vertical))
            let v1 = q(crossEnd(r, vertical))
            let side = (v0 + v1) / 2 < (line.v0 + line.v1) / 2 ? -1 : 1
            let outer = side < 0 ? v0 : v1
            if side < 0 ? outer >= line.v0 : outer <= line.v1 { continue }
            bumps.append(Bump(line: line, run: run, side: side, u0: u0, u1: u1, outer: outer, seq: seq))
        }
        bumps.sort { a, b in
            if a.line.k != b.line.k { return a.line.k < b.line.k }
            if a.run.k != b.run.k { return a.run.k < b.run.k }
            if a.side != b.side { return a.side < b.side }
            if a.u0 != b.u0 { return a.u0 < b.u0 }
            return a.seq < b.seq
        }
        var groups: [[Bump]] = []
        var groupReach = 0.0
        for bump in bumps {
            if let first = groups.last?.first, first.line === bump.line, first.run === bump.run,
               first.side == bump.side, bump.u0 <= groupReach + bridgeGap {
                groups[groups.count - 1].append(bump)
                groupReach = max(groupReach, bump.u1)
            } else {
                groups.append([bump])
                groupReach = bump.u1
            }
        }
        for group in groups {
            let side = group[0].side
            let line = group[0].line
            func outward(_ a: Double, _ b: Double) -> Double { side < 0 ? min(a, b) : max(a, b) }
            func inward(_ a: Double, _ b: Double) -> Double { side < 0 ? max(a, b) : min(a, b) }
            func piece(_ u0: Double, _ u1: Double, _ outer: Double) {
                if side < 0 {
                    add(u0, u1, outer, line.v0, -1)
                } else {
                    add(u0, u1, line.v1, outer, 1)
                }
            }
            var most = group[0].outer
            for b in group { most = outward(most, b.outer) }
            for b in group where abs(b.outer - most) <= 0.15 * t { b.outer = most }
            var reach = group[0].u1
            var reachOuter = group[0].outer
            for (k, b) in group.enumerated() {
                if k > 0 && b.u0 > reach { piece(reach, b.u0, inward(reachOuter, b.outer)) }
                piece(b.u0, b.u1, b.outer)
                if b.u1 > reach {
                    reach = b.u1
                    reachOuter = b.outer
                } else if b.u1 == reach {
                    reachOuter = outward(reachOuter, b.outer)
                }
            }
        }

        // Leading between joined lines, wherever their runs overlap.
        for k in lines.indices.dropFirst() where joined[k] && lines[k].v0 > lines[k - 1].v1 {
            for a in lines[k - 1].runs {
                for b in lines[k].runs {
                    let s = max(a.s, b.s)
                    let e = min(a.e, b.e)
                    if e - s > 0 { add(s, e, lines[k - 1].v1, lines[k].v0, 0) }
                }
            }
        }
        // A reading too far from its text is a block of its own.
        for r in strays {
            add(runStart(r, vertical), runEnd(r, vertical), crossStart(r, vertical), crossEnd(r, vertical), 0)
        }

        // 5. Blocks: pieces sharing an edge or overlapping (touching corners
        // do not join). The root of a block is its first piece.
        var parent: [Int] = []
        func find(_ i: Int) -> Int {
            var k = i
            while parent[k] != k {
                parent[k] = parent[parent[k]]
                k = parent[k]
            }
            return k
        }
        func join(_ i: Int, _ j: Int) {
            let a = find(i)
            let b = find(j)
            if a < b {
                parent[b] = a
            } else if b < a {
                parent[a] = b
            }
        }
        func overlapU(_ a: Piece, _ b: Piece) -> Double { min(a.u1, b.u1) - max(a.u0, b.u0) }
        func overlapV(_ a: Piece, _ b: Piece) -> Double { min(a.v1, b.v1) - max(a.v0, b.v0) }
        func link(_ i: Int) {
            parent.append(i)
            for j in 0..<i {
                let ou = overlapU(rects[j], rects[i])
                let ov = overlapV(rects[j], rects[i])
                if (ou > 0 && ov >= 0) || (ou >= 0 && ov > 0) { join(j, i) }
            }
        }
        for i in rects.indices { link(i) }
        if comic {
            // A comic selection is one block: join the two nearest blocks
            // with a neck T wide until one is left.
            var guardCount = rects.count
            while guardCount > 0 {
                guardCount -= 1
                var best: (i: Int, j: Int, d: Double, s: Double)?
                for i in rects.indices {
                    for j in (i + 1)..<rects.count where find(i) != find(j) {
                        let gu = max(0, -overlapU(rects[i], rects[j]))
                        let gv = max(0, -overlapV(rects[i], rects[j]))
                        let d = max(gu, gv)
                        if best == nil || d < best!.d || (d == best!.d && gu + gv < best!.s) {
                            best = (i, j, d, gu + gv)
                        }
                    }
                }
                guard let pick = best else { break }
                let a = rects[pick.i]
                let b = rects[pick.j]
                let ou = overlapU(a, b)
                let ov = overlapV(a, b)
                let half = t / 2
                let cu = (min(a.u1, b.u1) + max(a.u0, b.u0)) / 2
                let cv = (min(a.v1, b.v1) + max(a.v0, b.v0)) / 2
                let count = rects.count
                if ou >= 0 && ov >= 0 {
                    add(cu - half, cu + half, cv - half, cv + half, 0)
                } else if ou >= 0 {
                    add(cu - half, cu + half, min(a.v1, b.v1), max(a.v0, b.v0), 0)
                } else if ov >= 0 {
                    add(min(a.u1, b.u1), max(a.u0, b.u0), cv - half, cv + half, 0)
                } else {
                    add(min(a.u1, b.u1) - half, max(a.u0, b.u0) + half,
                        min(a.v1, b.v1) - half, max(a.v0, b.v0) + half, 0)
                }
                if rects.count == count { break }
                link(count)
            }
        }

        // 6. Padding, then one outline per block.
        let fontSize = finite(options.fontSize) && options.fontSize! > 0 ? options.fontSize! : t
        let pad: Double
        if finite(options.padding) && options.padding! >= 0 {
            pad = options.padding!
        } else {
            pad = comic ? 0.15 * fontSize : min(2, max(0.5, 0.06 * t))
        }
        let padU = comic ? pad : 0
        let cap: Double
        if finite(options.maxRadius) && options.maxRadius! >= 0 {
            cap = options.maxRadius!
        } else {
            cap = comic ? 0.25 * fontSize : 3
        }
        var blocks: [Block] = []
        var blockAt: [Int: Int] = [:]
        for (i, r) in rects.enumerated() {
            let u0 = q(r.u0 - padU)
            let u1 = q(r.u1 + padU)
            let v0 = q(r.shift > 0 ? r.v0 + pad : r.v0 - pad)
            let v1 = q(r.shift < 0 ? r.v1 - pad : r.v1 + pad)
            let x0 = vertical ? v0 : u0
            let x1 = vertical ? v1 : u1
            let y0 = vertical ? u0 : v0
            let y1 = vertical ? u1 : v1
            if x1 - x0 < minEdge || y1 - y0 < minEdge { continue }
            let root = find(i)
            let slot: Int
            if let existing = blockAt[root] {
                slot = existing
            } else {
                slot = blocks.count
                blockAt[root] = slot
                blocks.append(Block(root: root))
            }
            blocks[slot].x0.append(x0)
            blocks[slot].x1.append(x1)
            blocks[slot].y0.append(y0)
            blocks[slot].y1.append(y1)
        }
        var outlines: [(ring: [Vertex], left: Double, top: Double, right: Double, bottom: Double, root: Int)] = []
        for var block in blocks {
            snapAxis(&block.x0, &block.x1)
            snapAxis(&block.y0, &block.y1)
            guard let ring = trace(block, cap: cap) else { continue }
            var left = ring[0].x
            var top = ring[0].y
            var right = ring[0].x
            var bottom = ring[0].y
            for p in ring {
                left = min(left, p.x)
                top = min(top, p.y)
                right = max(right, p.x)
                bottom = max(bottom, p.y)
            }
            outlines.append((ring, left, top, right, bottom, block.root))
        }
        if outlines.isEmpty { return Result(rings: [], bounds: nil) }
        outlines.sort { a, b in
            let av = vertical ? a.left : a.top
            let bv = vertical ? b.left : b.top
            if av != bv { return av < bv }
            let au = vertical ? a.top : a.left
            let bu = vertical ? b.top : b.left
            if au != bu { return au < bu }
            return a.root < b.root
        }
        var left = outlines[0].left
        var top = outlines[0].top
        var right = outlines[0].right
        var bottom = outlines[0].bottom
        for o in outlines {
            left = min(left, o.left)
            top = min(top, o.top)
            right = max(right, o.right)
            bottom = max(bottom, o.bottom)
        }
        return Result(
            rings: outlines.map(\.ring),
            bounds: CGRect(x: left, y: top, width: right - left, height: bottom - top)
        )
    }

    /// One rounded rectangle per line, readings left out, nothing joined
    /// (2.5.0): boxes in order of page, then across the lines, each joining
    /// the line before when it shares it. Padding and corner cap as in text.
    private static func lineRings(_ items: [Item], vertical: Bool, options: Options) -> Result {
        struct Row {
            let seq: Int
            let page: Double
            var u0: Double
            var u1: Double
            var v0: Double
            var v1: Double
        }
        var rows: [Row] = []
        let ordered = items.sorted { a, b in
            if a.page != b.page { return a.page < b.page }
            if a.v0 != b.v0 { return a.v0 < b.v0 }
            return a.index < b.index
        }
        for item in ordered {
            if var row = rows.last, row.page == item.page, sharesBand(row.v0, row.v1, item.v0, item.v1) {
                row.u0 = min(row.u0, item.u0)
                row.u1 = max(row.u1, item.u1)
                row.v0 = min(row.v0, item.v0)
                row.v1 = max(row.v1, item.v1)
                rows[rows.count - 1] = row
            } else {
                rows.append(Row(seq: rows.count, page: item.page, u0: item.u0, u1: item.u1, v0: item.v0, v1: item.v1))
            }
        }
        let thickness = median(rows.map { $0.v1 - $0.v0 })
        let pad: Double
        if finite(options.padding) && options.padding! >= 0 {
            pad = options.padding!
        } else {
            pad = min(2, max(0.5, 0.06 * thickness))
        }
        let cap = finite(options.maxRadius) && options.maxRadius! >= 0 ? options.maxRadius! : 3
        var boxes: [(ring: [Vertex], left: Double, top: Double, right: Double, bottom: Double, seq: Int)] = []
        for row in rows {
            let v0 = q(row.v0 - pad)
            let v1 = q(row.v1 + pad)
            let x0 = vertical ? v0 : row.u0
            let x1 = vertical ? v1 : row.u1
            let y0 = vertical ? row.u0 : v0
            let y1 = vertical ? row.u1 : v1
            if x1 - x0 < minEdge || y1 - y0 < minEdge { continue }
            let r = min(cap, min(x1 - x0, y1 - y0) / 2)
            let ring = [
                Vertex(x: x0, y: y0, r: r), Vertex(x: x1, y: y0, r: r),
                Vertex(x: x1, y: y1, r: r), Vertex(x: x0, y: y1, r: r),
            ]
            boxes.append((ring, x0, y0, x1, y1, row.seq))
        }
        if boxes.isEmpty { return Result(rings: [], bounds: nil) }
        boxes.sort { a, b in
            let av = vertical ? a.left : a.top
            let bv = vertical ? b.left : b.top
            if av != bv { return av < bv }
            let au = vertical ? a.top : a.left
            let bu = vertical ? b.top : b.left
            if au != bu { return au < bu }
            return a.seq < b.seq
        }
        var left = boxes[0].left
        var top = boxes[0].top
        var right = boxes[0].right
        var bottom = boxes[0].bottom
        for o in boxes {
            left = min(left, o.left)
            top = min(top, o.top)
            right = max(right, o.right)
            bottom = max(bottom, o.bottom)
        }
        return Result(
            rings: boxes.map(\.ring),
            bounds: CGRect(x: left, y: top, width: right - left, height: bottom - top)
        )
    }

    // MARK: - Drawing

    /// The rings as one path moved by (`dx`, `dy`): straight edges, and each
    /// rounded corner as one cubic curve whose control points sit `kappa` of
    /// the radius in from its ends, as the page script's
    /// `jerreaderOutlinePathData` draws them. One closed subpath per ring.
    static func cgPath(_ rings: [[Vertex]], dx: CGFloat = 0, dy: CGFloat = 0) -> CGPath {
        let path = CGMutablePath()
        let ox = Double(dx)
        let oy = Double(dy)
        func point(_ x: Double, _ y: Double) -> CGPoint { CGPoint(x: x + ox, y: y + oy) }
        func sign(_ n: Double) -> Double { n > 0 ? 1 : n < 0 ? -1 : 0 }
        for ring in rings where ring.count >= 3 {
            let count = ring.count
            for k in 0..<count {
                let corner = ring[k]
                let before = ring[(k + count - 1) % count]
                let after = ring[(k + 1) % count]
                let inX = sign(corner.x - before.x)
                let inY = sign(corner.y - before.y)
                let outX = sign(after.x - corner.x)
                let outY = sign(after.y - corner.y)
                let radius = corner.r.isFinite && corner.r > 0 ? corner.r : 0
                let startX = corner.x - inX * radius
                let startY = corner.y - inY * radius
                if k == 0 {
                    path.move(to: point(startX, startY))
                } else {
                    path.addLine(to: point(startX, startY))
                }
                if radius > 0 {
                    let pull = radius * kappa
                    let endX = corner.x + outX * radius
                    let endY = corner.y + outY * radius
                    path.addCurve(
                        to: point(endX, endY),
                        control1: point(startX + inX * pull, startY + inY * pull),
                        control2: point(endX - outX * pull, endY - outY * pull)
                    )
                }
            }
            path.closeSubpath()
        }
        return path
    }

    // MARK: - Annotation pairing (as jerreaderSelectionPairAnnotations)

    private struct Pair {
        var rect: Box
        /// The base box the reading joins, or -1 when it stays on its own.
        var index: Int
    }

    /// Pairs every usable annotation box with the selected base box it sits
    /// over: the one it overlaps most along the line, then the nearest
    /// across it. It pairs only when it overlaps that box along the line and
    /// sits no further from it, across the line, than that box is thick.
    /// When only part of the annotated text is selected, the box is first
    /// clipped to the selected base boxes (and dropped if nothing is left).
    private static func pairAnnotations(_ base: [Box], _ annotations: [Annotation], vertical: Bool) -> [Pair] {
        let minExtent = 0.5
        let tie = 0.01
        let lines: [Box?] = base.map { usable($0) ? $0 : nil }
        var pairs: [Pair] = []
        for annotation in annotations {
            let candidates = annotation.baseIndices.filter { $0 >= 0 && $0 < lines.count && lines[$0] != nil }
            for raw in annotation.rects.map(Box.init) where usable(raw) {
                var r = raw
                if !annotation.fullySelected && !candidates.isEmpty {
                    // Only the kana over the selected kanji belong to the selection.
                    let start = max(runStart(r, vertical), candidates.map { runStart(lines[$0]!, vertical) }.min()!)
                    let end = min(runEnd(r, vertical), candidates.map { runEnd(lines[$0]!, vertical) }.max()!)
                    if end - start <= minExtent { continue }
                    if vertical {
                        r.top = start
                        r.bottom = end
                    } else {
                        r.left = start
                        r.right = end
                    }
                }
                var best = -1
                var bestOverlap = -Double.infinity
                var bestGap = Double.infinity
                for candidate in candidates {
                    let line = lines[candidate]!
                    let overlap = min(runEnd(line, vertical), runEnd(r, vertical)) -
                        max(runStart(line, vertical), runStart(r, vertical))
                    let gap = max(0, max(crossStart(line, vertical) - crossEnd(r, vertical),
                                         crossStart(r, vertical) - crossEnd(line, vertical)))
                    if overlap > bestOverlap + tie || (abs(overlap - bestOverlap) <= tie && gap < bestGap) {
                        best = candidate
                        bestOverlap = overlap
                        bestGap = gap
                    }
                }
                let thickness = best >= 0
                    ? crossEnd(lines[best]!, vertical) - crossStart(lines[best]!, vertical) : 0
                pairs.append(Pair(rect: r, index: best >= 0 && bestOverlap > 0 && bestGap <= thickness ? best : -1))
            }
        }
        return pairs
    }

    // MARK: - Helpers

    /// A box as left/top/right/bottom, read from a CGRect the way the page
    /// script reads a DOMRect.
    private struct Box {
        var left: Double
        var top: Double
        var right: Double
        var bottom: Double

        init(_ rect: CGRect) {
            left = Double(rect.minX)
            top = Double(rect.minY)
            right = Double(rect.maxX)
            bottom = Double(rect.maxY)
        }
    }

    private static let sameLine = 0.55
    private static let minEdge = 0.5

    /// Rounds half up to the 1/64 grid (`rounded()` would round half away
    /// from zero, which the page script and Kotlin do not).
    private static func q(_ n: Double) -> Double { (n * 64 + 0.5).rounded(.down) / 64 }

    private static func finite(_ n: Double?) -> Bool { n?.isFinite == true }

    private static func usable(_ r: Box) -> Bool {
        r.left.isFinite && r.top.isFinite && r.right.isFinite && r.bottom.isFinite &&
            r.right - r.left > minEdge && r.bottom - r.top > minEdge
    }

    private static func crossStart(_ r: Box, _ vertical: Bool) -> Double { vertical ? r.left : r.top }
    private static func crossEnd(_ r: Box, _ vertical: Bool) -> Double { vertical ? r.right : r.bottom }
    private static func runStart(_ r: Box, _ vertical: Bool) -> Double { vertical ? r.top : r.left }
    private static func runEnd(_ r: Box, _ vertical: Bool) -> Double { vertical ? r.bottom : r.right }

    private static func median(_ values: [Double]) -> Double {
        let sorted = values.sorted()
        let middle = sorted.count / 2
        return sorted.count % 2 == 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2
    }

    private static func sharesLine(_ a: Item, _ b: Item) -> Bool {
        sharesBand(a.v0, a.v1, b.v0, b.v1)
    }

    /// Whether bands a0...a1 and b0...b1 overlap by most of the thinner one.
    private static func sharesBand(_ a0: Double, _ a1: Double, _ b0: Double, _ b1: Double) -> Bool {
        let overlap = min(a1, b1) - max(a0, b0)
        if overlap <= 0 { return false }
        return overlap / min(a1 - a0, b1 - b0) >= sameLine
    }

    /// The value of `key` at half the line's length, boxes taken in order of
    /// that value.
    private static func weightedMedian(_ members: [Item], _ key: (Item) -> Double) -> Double {
        var total = 0.0
        for m in members { total += m.u1 - m.u0 }
        let sorted = members.sorted { a, b in
            if key(a) != key(b) { return key(a) < key(b) }
            return a.index < b.index
        }
        var sum = 0.0
        for m in sorted {
            sum += m.u1 - m.u0
            if sum * 2 >= total { return key(m) }
        }
        return key(sorted[sorted.count - 1])
    }

    private static func unique(_ values: [Double]) -> [Double] {
        var out: [Double] = []
        for v in values.sorted() where out.isEmpty || v != out[out.count - 1] { out.append(v) }
        return out
    }

    private static func indexIn(_ list: [Double], _ value: Double) -> Int {
        var lo = 0
        var hi = list.count - 1
        while lo < hi {
            let mid = (lo + hi) / 2
            if list[mid] < value {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        return lo
    }

    /// Coordinates closer than `minEdge` (chained) collapse outwards: starts
    /// to the lowest of them, ends to the highest, so no edge is shorter.
    private static func snapAxis(_ starts: inout [Double], _ ends: inout [Double]) {
        let values = unique(starts + ends)
        var low: [Double] = []
        var high: [Double] = []
        var first = 0
        var k = 1
        while k <= values.count {
            if k < values.count && values[k] - values[k - 1] < minEdge {
                k += 1
                continue
            }
            for _ in first..<k {
                low.append(values[first])
                high.append(values[k - 1])
            }
            first = k
            k += 1
        }
        for i in starts.indices { starts[i] = low[indexIn(values, starts[i])] }
        for i in ends.indices { ends[i] = high[indexIn(values, ends[i])] }
    }

    /// The outer boundary of a union of boxes: a grid on their coordinates,
    /// holes filled (cells the outside cannot reach edge to edge), traced
    /// clockwise from the top-left cell with collinear points dropped.
    private static func trace(_ block: Block, cap: Double) -> [Vertex]? {
        let xs = unique(block.x0 + block.x1)
        let ys = unique(block.y0 + block.y1)
        let w = xs.count + 1
        let h = ys.count + 1
        var filled = [Bool](repeating: false, count: w * h)
        for k in block.x0.indices {
            let i0 = indexIn(xs, block.x0[k])
            let i1 = indexIn(xs, block.x1[k])
            let j0 = indexIn(ys, block.y0[k])
            let j1 = indexIn(ys, block.y1[k])
            for j in j0..<j1 {
                for i in i0..<i1 { filled[(j + 1) * w + i + 1] = true }
            }
        }
        var outside = [Bool](repeating: false, count: w * h)
        var stack = [0]
        outside[0] = true
        while let cell = stack.popLast() {
            let ci = cell % w
            let cj = (cell - ci) / w
            for (i, j) in [(ci + 1, cj), (ci - 1, cj), (ci, cj + 1), (ci, cj - 1)] {
                if i < 0 || j < 0 || i >= w || j >= h { continue }
                let n = j * w + i
                if filled[n] || outside[n] { continue }
                outside[n] = true
                stack.append(n)
            }
        }
        func solid(_ i: Int, _ j: Int) -> Bool { i >= 0 && j >= 0 && i < w && j < h && !outside[j * w + i] }
        let vw = w + 1
        var next = [Int](repeating: -1, count: vw * (h + 1))
        var start = -1
        for j in 1..<(h - 1) {
            for i in 1..<(w - 1) where solid(i, j) {
                if start < 0 { start = j * vw + i }
                if !solid(i, j - 1) { next[j * vw + i] = j * vw + i + 1 }
                if !solid(i + 1, j) { next[j * vw + i + 1] = (j + 1) * vw + i + 1 }
                if !solid(i, j + 1) { next[(j + 1) * vw + i + 1] = (j + 1) * vw + i }
                if !solid(i - 1, j) { next[(j + 1) * vw + i] = j * vw + i }
            }
        }
        if start < 0 { return nil }
        var path: [Int] = []
        var vertex = start
        var guardCount = next.count
        while guardCount > 0 {
            guardCount -= 1
            path.append(vertex)
            vertex = next[vertex]
            if vertex < 0 { return nil }
            if vertex == start { break }
        }
        if vertex != start { return nil }
        var points: [(x: Double, y: Double)] = []
        let n = path.count
        for k in 0..<n {
            let before = path[(k + n - 1) % n]
            let here = path[k]
            let after = path[(k + 1) % n]
            if here - before == after - here { continue }
            let i = here % vw
            let j = (here - i) / vw
            points.append((xs[i - 1], ys[j - 1]))
        }
        let m = points.count
        if m < 4 { return nil }
        func length(_ a: (x: Double, y: Double), _ b: (x: Double, y: Double)) -> Double {
            abs(b.x - a.x) + abs(b.y - a.y)
        }
        return points.indices.map { k in
            let p = points[k]
            let before = length(points[(k + m - 1) % m], p)
            let after = length(p, points[(k + 1) % m])
            return Vertex(x: p.x, y: p.y, r: min(cap, min(before, after) / 2))
        }
    }

    // MARK: - Working types

    private final class Item {
        let index: Int
        let u0: Double
        let u1: Double
        let v0: Double
        let v1: Double
        var page = 0.0
        weak var line: Line?
        var run: Run?

        init(index: Int, u0: Double, u1: Double, v0: Double, v1: Double) {
            self.index = index
            self.u0 = u0
            self.u1 = u1
            self.v0 = v0
            self.v1 = v1
        }
    }

    private final class Run {
        var s: Double
        var e: Double
        let k: Int
        /// Whether the piece ending the run so far carries a reading.
        var reading = false

        init(s: Double, e: Double, k: Int) {
            self.s = s
            self.e = e
            self.k = k
        }
    }

    private final class Line {
        let seq: Int
        let page: Double
        var items: [Item]
        var runs: [Run] = []
        var v0 = 0.0
        var v1 = 0.0
        var k = 0

        init(seq: Int, page: Double, item: Item) {
            self.seq = seq
            self.page = page
            self.items = [item]
        }
    }

    private final class Bump {
        let line: Line
        let run: Run
        let side: Int
        let u0: Double
        let u1: Double
        var outer: Double
        let seq: Int

        init(line: Line, run: Run, side: Int, u0: Double, u1: Double, outer: Double, seq: Int) {
            self.line = line
            self.run = run
            self.side = side
            self.u0 = u0
            self.u1 = u1
            self.outer = outer
            self.seq = seq
        }
    }

    private struct Piece {
        var u0: Double
        var u1: Double
        var v0: Double
        var v1: Double
        var shift: Int
    }

    private struct Block {
        let root: Int
        var x0: [Double] = []
        var x1: [Double] = []
        var y0: [Double] = []
        var y1: [Double] = []
    }
}

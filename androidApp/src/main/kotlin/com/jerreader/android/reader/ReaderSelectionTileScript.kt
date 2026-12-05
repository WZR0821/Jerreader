package com.jerreader.android.reader

/**
 * Ruby-aware selection tiles for the page itself: the quick-tap sentence
 * overlay and the native-selection bridge both paint what these scripts
 * return.
 *
 * [SOURCE] (`jerreaderSelectionTiles`) is the pure geometry, the page-side
 * twin of `ReaderSelectionRectMerger`: one tile per line run, and each ruby
 * annotation joins the tile of the kanji it sits over, so kanji and furigana
 * are one region with no gap and no second outline between them. It is the
 * same source as iOS's `ReaderSelectionTileScript.swift`, character for
 * character. iOS runs it in JavaScriptCore against
 * `shared/parity/selection_tiles.json`, and `ReaderSelectionTileScriptTest`
 * keeps the two copies identical, so change both together.
 *
 * [SOURCE] also carries `jerreaderSelectionOutline` (2.5.0): the selection
 * as one closed, rounded outline per block, sticking out over each reading
 * and bridging the leading only where neighbouring lines overlap, and
 * `jerreaderOutlinePathData`, its SVG path data. Its cases are
 * `shared/parity/selection_outline.json`, which the Kotlin twin
 * `ReaderSelectionOutline` runs in `SelectionOutlineParityTest`.
 *
 * [PAINT_SOURCE] (2.5.0) draws those outlines into the page, one SVG per
 * block; both page overlays (quick tap and native selection) paint with it.
 * It is iOS's `ReaderSelectionTileScript.paintSource`, character for
 * character, and `ReaderSelectionTileScriptTest` keeps the two identical.
 *
 * [DOM_SOURCE] measures a selection in the page: base-text boxes, the paired
 * annotation of each selected ruby base, and whether that base is selected
 * in full. `jerreaderSelectionShapes` returns both the tiles (card anchoring)
 * and the outline (what is painted) from one measurement.
 *
 * No `$` anywhere: all three are spliced into Kotlin string templates.
 */
internal object ReaderSelectionTileScript {
    val SOURCE: String = """
        // jerreaderSelectionPairAnnotations(base, annotations, vertical)
        //   Pairs every usable annotation box with the selected base box it sits
        //   over: the one it overlaps most along the line, then the nearest across
        //   it. It pairs only when it overlaps that box along the line and sits no
        //   further from it, across the line, than that box is thick. When only part
        //   of the annotated text is selected, the box is first clipped, along the
        //   line, to the selected base boxes (and dropped if nothing is left).
        //   Returns [{ rect, index }] in annotation order: `rect` is the (clipped)
        //   box, `index` the base box it joins, or -1 when it stays on its own.
        function jerreaderSelectionPairAnnotations(base, annotations, vertical) {
          const MIN_EXTENT = 0.5;
          const TIE = 0.01;
          const crossStart = (r) => vertical ? r.left : r.top;
          const crossEnd = (r) => vertical ? r.right : r.bottom;
          const runStart = (r) => vertical ? r.top : r.left;
          const runEnd = (r) => vertical ? r.bottom : r.right;
          const box = (r) => ({ left: r.left, top: r.top, right: r.right, bottom: r.bottom });
          const usable = (r) => !!r &&
            [r.left, r.top, r.right, r.bottom].every(Number.isFinite) &&
            r.right - r.left > MIN_EXTENT && r.bottom - r.top > MIN_EXTENT;
          const lines = Array.from(base || []).map((r) => usable(r) ? box(r) : null);
          const pairs = [];
          Array.from(annotations || []).forEach((annotation) => {
            const candidates = Array.from(annotation?.base || [])
              .filter((index) => Number.isInteger(index) && index >= 0 &&
                index < lines.length && lines[index]);
            Array.from(annotation?.rects || []).forEach((raw) => {
              if (!usable(raw)) return;
              const r = box(raw);
              if (annotation.fullySelected === false && candidates.length) {
                // Only the kana over the selected kanji belong to the selection.
                const start = Math.max(runStart(r), Math.min(...candidates.map((c) => runStart(lines[c]))));
                const end = Math.min(runEnd(r), Math.max(...candidates.map((c) => runEnd(lines[c]))));
                if (end - start <= MIN_EXTENT) return;
                if (vertical) {
                  r.top = start;
                  r.bottom = end;
                } else {
                  r.left = start;
                  r.right = end;
                }
              }
              let best = -1;
              let bestOverlap = -Infinity;
              let bestGap = Infinity;
              candidates.forEach((candidate) => {
                const line = lines[candidate];
                const overlap = Math.min(runEnd(line), runEnd(r)) -
                  Math.max(runStart(line), runStart(r));
                const gap = Math.max(0, crossStart(line) - crossEnd(r),
                  crossStart(r) - crossEnd(line));
                if (overlap > bestOverlap + TIE ||
                    (Math.abs(overlap - bestOverlap) <= TIE && gap < bestGap)) {
                  best = candidate;
                  bestOverlap = overlap;
                  bestGap = gap;
                }
              });
              const thickness = best >= 0 ? crossEnd(lines[best]) - crossStart(lines[best]) : 0;
              pairs.push({
                rect: r,
                index: best >= 0 && bestOverlap > 0 && bestGap <= thickness ? best : -1
              });
            });
          });
          return pairs;
        }

        // jerreaderSelectionTiles(base, annotations, vertical)
        //   base:        selected base-text rects, in document order.
        //   annotations: [{ base: [indices into base], rects: [annotation rects],
        //                   fullySelected: false when only part of the text the
        //                   annotation belongs to is selected }].
        //   vertical:    true for vertical writing (lines run top to bottom).
        function jerreaderSelectionTiles(base, annotations, vertical) {
          const MIN_EXTENT = 0.5;
          const SAME_LINE = 0.55;
          const RUN_GAP = 1.5;
          // cross = across the line (y in horizontal text, x in vertical text);
          // run = along the line.
          const crossStart = (r) => vertical ? r.left : r.top;
          const crossEnd = (r) => vertical ? r.right : r.bottom;
          const runStart = (r) => vertical ? r.top : r.left;
          const runEnd = (r) => vertical ? r.bottom : r.right;
          const box = (r) => ({ left: r.left, top: r.top, right: r.right, bottom: r.bottom });
          const usable = (r) => !!r &&
            [r.left, r.top, r.right, r.bottom].every(Number.isFinite) &&
            r.right - r.left > MIN_EXTENT && r.bottom - r.top > MIN_EXTENT;
          const union = (a, b) => ({
            left: Math.min(a.left, b.left), top: Math.min(a.top, b.top),
            right: Math.max(a.right, b.right), bottom: Math.max(a.bottom, b.bottom)
          });
          const tile = (left, top, right, bottom) => ({
            left, top, right, bottom, width: right - left, height: bottom - top, x: left, y: top
          });

          // `line` decides which line an item belongs to; `paint` is what gets
          // drawn. A joined annotation only ever grows `paint`.
          const items = Array.from(base || []).map(
            (r) => usable(r) ? { line: box(r), paint: box(r) } : null
          );
          const extra = [];
          jerreaderSelectionPairAnnotations(base, annotations, vertical).forEach((pair) => {
            if (pair.index >= 0) {
              items[pair.index].paint = union(items[pair.index].paint, pair.rect);
            } else {
              extra.push({ line: pair.rect, paint: box(pair.rect) });
            }
          });

          const live = items.filter(Boolean).concat(extra);
          if (live.length <= 1) {
            return live.map((item) => tile(item.paint.left, item.paint.top,
              item.paint.right, item.paint.bottom));
          }

          const sharesLine = (a, b) => {
            const overlap = Math.min(crossEnd(a), crossEnd(b)) - Math.max(crossStart(a), crossStart(b));
            if (overlap <= 0) return false;
            const shorter = Math.min(crossEnd(a) - crossStart(a), crossEnd(b) - crossStart(b));
            return shorter > 0 && overlap / shorter >= SAME_LINE;
          };
          const buckets = [];
          live.slice()
            .sort((a, b) => crossStart(a.line) - crossStart(b.line))
            .forEach((item) => {
              const bucket = buckets.find(
                (candidate) => candidate.some((other) => sharesLine(other.line, item.line))
              );
              if (bucket) bucket.push(item);
              else buckets.push([item]);
            });

          const lines = buckets.map((bucket) => {
            const runs = [];
            bucket
              .map((item) => [runStart(item.paint), runEnd(item.paint)])
              .sort((a, b) => a[0] - b[0])
              .forEach(([start, end]) => {
                const last = runs[runs.length - 1];
                if (last && start <= last[1] + RUN_GAP) last[1] = Math.max(last[1], end);
                else runs.push([start, end]);
              });
            return {
              start: Math.min(...bucket.map((item) => crossStart(item.paint))),
              end: Math.max(...bucket.map((item) => crossEnd(item.paint))),
              runs
            };
          }).sort((a, b) => a.start - b.start);

          // Neighbouring lines whose paint overlaps (tight leading, or ruby
          // reaching into the line above) meet at the midpoint instead.
          for (let index = 1; index < lines.length; index += 1) {
            const previous = lines[index - 1];
            const current = lines[index];
            if (current.start >= previous.end) continue;
            const boundary = (current.start + previous.end) / 2;
            if (boundary <= previous.start || boundary >= current.end) continue;
            previous.end = boundary;
            current.start = boundary;
          }

          const tiles = [];
          lines.forEach((line) => {
            line.runs.forEach(([start, end]) => {
              tiles.push(vertical
                ? tile(line.start, start, line.end, end)
                : tile(start, line.start, end, line.end));
            });
          });
          return tiles;
        }

        // jerreaderSelectionOutline(base, annotations, vertical, options)
        //   One closed outline per block of a selection instead of one tile per
        //   line: the fill hugs the base text, sticks out over each reading (ruby),
        //   bridges the leading between neighbouring lines only where they overlap
        //   along the line (a short first or last line gives a stepped outline),
        //   and every corner is rounded.
        //   base, annotations, vertical: as for jerreaderSelectionTiles.
        //   options (all optional):
        //     mode:       'text' (default) or 'comic'. A comic selection (one box per
        //                 column or line of a balloon, inked readings as annotations
        //                 fully selected) is always joined into a single block.
        //     pageExtent: page width. Boxes on different pages never share a line or
        //                 a block. Paginated books turn pages sideways in horizontal
        //                 and vertical writing alike, so the page always comes from
        //                 x: floor((centre x - pageOrigin) / pageExtent).
        //     pageOrigin: x where page 0 starts (default 0).
        //     padding:    across the line in text (default clamp(0.06T, 0.5, 2));
        //                 on every side in comic (default 0.15 x fontSize).
        //     maxRadius:  corner radius cap (default 3 in text, 0.25 x fontSize in comic).
        //     fontSize:   comic glyph size (default T).
        //   T is the median thickness of the base lines; u runs along the lines and
        //   v across them (y and x in vertical writing).
        //   Returns { rings: [[{ x, y, r }]], bounds: { left, top, right, bottom } }
        //   (bounds null when nothing is selected). Each ring is the outer outline
        //   of one block, clockwise on screen (y down), from its topmost, then
        //   leftmost corner; `r` is that corner's radius (0 = square). Rings are in
        //   order of where their block starts across the lines, then along them.
        //   Coordinates sit on a 1/64 px grid. The rules and their cases live in
        //   shared/parity/selection_outline.json, shared with the Swift and Kotlin
        //   twins (ReaderSelectionOutline).
        //   More than MAX_TRACED_BOXES usable base boxes in text (a whole chapter
        //   selected in a scrolled book) would make the union below slow: each line
        //   is then a rounded rectangle of its own, readings left out, nothing
        //   joined (2.5.0).
        function jerreaderSelectionOutline(base, annotations, vertical, options) {
          const opts = options || {};
          const comic = opts.mode === 'comic';
          const SAME_LINE = 0.55;
          const MIN_EDGE = 0.5;
          const MAX_TRACED_BOXES = 300;
          const finite = (n) => typeof n === 'number' && Number.isFinite(n);
          // Math.round, Swift's rounded() and Kotlin's round() break ties
          // differently; this rounds half up everywhere.
          const q = (n) => Math.floor(n * 64 + 0.5) / 64;
          const crossStart = (r) => vertical ? r.left : r.top;
          const crossEnd = (r) => vertical ? r.right : r.bottom;
          const runStart = (r) => vertical ? r.top : r.left;
          const runEnd = (r) => vertical ? r.bottom : r.right;
          const usable = (r) => !!r &&
            [r.left, r.top, r.right, r.bottom].every(Number.isFinite) &&
            r.right - r.left > MIN_EDGE && r.bottom - r.top > MIN_EDGE;
          const median = (values) => {
            const sorted = values.slice().sort((a, b) => a - b);
            const middle = Math.floor(sorted.length / 2);
            return sorted.length % 2 === 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2;
          };
          const pageExtent = finite(opts.pageExtent) && opts.pageExtent > 0 ? opts.pageExtent : 0;
          const pageOrigin = finite(opts.pageOrigin) ? opts.pageOrigin : 0;

          // 1. Base boxes in line coordinates.
          const items = [];
          const itemAt = new Map();
          Array.from(base || []).forEach((r, index) => {
            if (!usable(r)) return;
            const item = {
              index, u0: q(runStart(r)), u1: q(runEnd(r)), v0: q(crossStart(r)), v1: q(crossEnd(r)),
              page: 0, line: null, run: null
            };
            if (pageExtent > 0) {
              const x0 = vertical ? item.v0 : item.u0;
              const x1 = vertical ? item.v1 : item.u1;
              item.page = Math.floor(((x0 + x1) / 2 - pageOrigin) / pageExtent);
            }
            items.push(item);
            itemAt.set(index, item);
          });
          if (items.length === 0) return { rings: [], bounds: null };

          // 2. Lines: boxes on one page sharing most of their cross extent. A
          // line's band is the cross extent most of its length shares; a box
          // standing out of it by up to 0.2T is flattened into it, one standing
          // out further keeps its own bump (step 4).
          const sharesLine = (a, b) => {
            const overlap = Math.min(a.v1, b.v1) - Math.max(a.v0, b.v0);
            if (overlap <= 0) return false;
            return overlap / Math.min(a.v1 - a.v0, b.v1 - b.v0) >= SAME_LINE;
          };
          if (!comic && items.length > MAX_TRACED_BOXES) {
            // One rounded rectangle per line: boxes in order of page, then across
            // the lines, each joining the line before when it shares it.
            const rows = [];
            items.slice()
              .sort((a, b) => a.page - b.page || a.v0 - b.v0 || a.index - b.index)
              .forEach((item) => {
                const row = rows.length ? rows[rows.length - 1] : null;
                if (row && row.page === item.page && sharesLine(row, item)) {
                  row.u0 = Math.min(row.u0, item.u0);
                  row.u1 = Math.max(row.u1, item.u1);
                  row.v0 = Math.min(row.v0, item.v0);
                  row.v1 = Math.max(row.v1, item.v1);
                } else {
                  rows.push({ seq: rows.length, page: item.page, u0: item.u0, u1: item.u1, v0: item.v0, v1: item.v1 });
                }
              });
            const thickness = median(rows.map((row) => row.v1 - row.v0));
            const rowPad = finite(opts.padding) && opts.padding >= 0
              ? opts.padding : Math.min(2, Math.max(0.5, 0.06 * thickness));
            const rowCap = finite(opts.maxRadius) && opts.maxRadius >= 0 ? opts.maxRadius : 3;
            const boxes = [];
            rows.forEach((row) => {
              const v0 = q(row.v0 - rowPad);
              const v1 = q(row.v1 + rowPad);
              const x0 = vertical ? v0 : row.u0;
              const x1 = vertical ? v1 : row.u1;
              const y0 = vertical ? row.u0 : v0;
              const y1 = vertical ? row.u1 : v1;
              if (x1 - x0 < MIN_EDGE || y1 - y0 < MIN_EDGE) return;
              const r = Math.min(rowCap, Math.min(x1 - x0, y1 - y0) / 2);
              boxes.push({
                ring: [{ x: x0, y: y0, r }, { x: x1, y: y0, r }, { x: x1, y: y1, r }, { x: x0, y: y1, r }],
                left: x0, top: y0, right: x1, bottom: y1, seq: row.seq
              });
            });
            if (boxes.length === 0) return { rings: [], bounds: null };
            boxes.sort((a, b) => (vertical ? a.left - b.left : a.top - b.top) ||
              (vertical ? a.top - b.top : a.left - b.left) || a.seq - b.seq);
            const rowBounds = { left: boxes[0].left, top: boxes[0].top, right: boxes[0].right, bottom: boxes[0].bottom };
            boxes.forEach((o) => {
              rowBounds.left = Math.min(rowBounds.left, o.left);
              rowBounds.top = Math.min(rowBounds.top, o.top);
              rowBounds.right = Math.max(rowBounds.right, o.right);
              rowBounds.bottom = Math.max(rowBounds.bottom, o.bottom);
            });
            return { rings: boxes.map((o) => o.ring), bounds: rowBounds };
          }
          const lines = [];
          items.slice()
            .sort((a, b) => a.page - b.page || a.v0 - b.v0 || a.index - b.index)
            .forEach((item) => {
              const line = lines.find((candidate) => candidate.page === item.page &&
                candidate.items.some((other) => sharesLine(other, item)));
              if (line) line.items.push(item);
              else lines.push({ seq: lines.length, page: item.page, items: [item], runs: [], v0: 0, v1: 0, k: 0 });
            });
          const weightedMedian = (members, key) => {
            let total = 0;
            members.forEach((m) => { total += m.u1 - m.u0; });
            const sorted = members.slice().sort((a, b) => key(a) - key(b) || a.index - b.index);
            let sum = 0;
            for (let k = 0; k < sorted.length; k += 1) {
              sum += sorted[k].u1 - sorted[k].u0;
              if (sum * 2 >= total) return key(sorted[k]);
            }
            return key(sorted[sorted.length - 1]);
          };
          lines.forEach((line) => {
            line.v0 = weightedMedian(line.items, (m) => m.v0);
            line.v1 = weightedMedian(line.items, (m) => m.v1);
            if (line.v1 - line.v0 < MIN_EDGE) {
              line.v0 = Math.min(...line.items.map((m) => m.v0));
              line.v1 = Math.max(...line.items.map((m) => m.v1));
            }
          });
          const T = median(lines.map((line) => line.v1 - line.v0));
          lines.sort((a, b) => a.page - b.page || a.v0 - b.v0 || a.v1 - b.v1 || a.seq - b.seq);

          // Runs: pieces of a line closer than the run gap are one run.
          const runGap = comic ? T : Math.max(1.5, 0.15 * T);
          // Readings on one side of a run closer than this are one bump. A
          // comic's furigana or emphasis dots down a column read as one strip,
          // not a row of scallops; a book keeps one bump per word.
          const bridgeGap = comic ? T : 0.25 * T;
          lines.forEach((line, k) => {
            line.k = k;
            line.items.slice().sort((a, b) => a.u0 - b.u0 || a.index - b.index).forEach((item) => {
              const last = line.runs.length ? line.runs[line.runs.length - 1] : null;
              if (last && item.u0 <= last.e + runGap) {
                last.e = Math.max(last.e, item.u1);
                item.run = last;
              } else {
                item.run = { s: item.u0, e: item.u1, k: line.runs.length };
                line.runs.push(item.run);
              }
              item.line = line;
            });
          });

          // 3. Neighbouring lines join when the gap between their bands is at most
          // 1.25T, or, with three lines or more, when their pitch is at most 1.2
          // times the usual pitch P and the gap at most 2.5T (generous leading).
          // With three lines or more a pitch over 1.35P is a paragraph break.
          const centre = (line) => (line.v0 + line.v1) / 2;
          const pitches = [];
          for (let k = 1; k < lines.length; k += 1) {
            if (lines[k].page === lines[k - 1].page) pitches.push(centre(lines[k]) - centre(lines[k - 1]));
          }
          const P = lines.length >= 3 && pitches.length > 0 ? median(pitches) : 0;
          const joined = lines.map((line, k) => {
            if (k === 0 || line.page !== lines[k - 1].page) return false;
            const previous = lines[k - 1];
            const gap = line.v0 - previous.v1;
            const pitch = centre(line) - centre(previous);
            if (P > 0 && pitch > 1.35 * P) return false;
            if (gap <= 1.25 * T) return true;
            return P > 0 && pitch <= 1.2 * P && gap <= 2.5 * T;
          });
          const runPairs = (k, visit) => {
            lines[k - 1].runs.forEach((a) => lines[k].runs.forEach((b) => visit(a, b)));
          };
          // Runs of joined lines that overlap by at least T are bridged; their
          // starts (ends) within 0.3T of each other move out to the outer one.
          for (let k = 1; k < lines.length; k += 1) {
            if (!joined[k]) continue;
            runPairs(k, (a, b) => {
              if (Math.min(a.e, b.e) - Math.max(a.s, b.s) < T) return;
              if (Math.abs(a.s - b.s) <= 0.3 * T) {
                const s = Math.min(a.s, b.s);
                a.s = s;
                b.s = s;
              }
              if (Math.abs(a.e - b.e) <= 0.3 * T) {
                const e = Math.max(a.e, b.e);
                a.e = e;
                b.e = e;
              }
            });
          }

          // 4. Pieces, unpadded. `shift` -1 / 1 marks a piece standing out before /
          // after its band: padding moves it out instead of growing it into the band.
          const rects = [];
          const add = (u0, u1, v0, v1, shift) => {
            const r = { u0: q(u0), u1: q(u1), v0: q(v0), v1: q(v1), shift };
            if (r.u1 > r.u0 && r.v1 > r.v0) rects.push(r);
          };
          lines.forEach((line) => line.runs.forEach((run) => add(run.s, run.e, line.v0, line.v1, 0)));
          lines.forEach((line) => line.items.forEach((item) => {
            if (line.v0 - item.v0 > 0.2 * T) add(item.u0, item.u1, item.v0, line.v0, -1);
            if (item.v1 - line.v1 > 0.2 * T) add(item.u0, item.u1, line.v1, item.v1, 1);
          }));

          // Readings: a bump from the reading's outer edge to the band, along the
          // line no further than 0.5T past the run. Bumps on one side of a run less
          // than 0.25T apart (comic: T) are bridged, and outer edges within 0.15T of the
          // outermost one line up with it.
          const bumps = [];
          const strays = [];
          jerreaderSelectionPairAnnotations(base, annotations, vertical).forEach((pair, seq) => {
            const r = pair.rect;
            const item = pair.index >= 0 ? itemAt.get(pair.index) : null;
            if (!item) {
              strays.push(r);
              return;
            }
            const line = item.line;
            const u0 = Math.max(q(runStart(r)), item.run.s - 0.5 * T);
            const u1 = Math.min(q(runEnd(r)), item.run.e + 0.5 * T);
            if (u1 - u0 <= MIN_EDGE) return;
            const v0 = q(crossStart(r));
            const v1 = q(crossEnd(r));
            const side = (v0 + v1) / 2 < (line.v0 + line.v1) / 2 ? -1 : 1;
            const outer = side < 0 ? v0 : v1;
            if (side < 0 ? outer >= line.v0 : outer <= line.v1) return;
            bumps.push({ line, run: item.run, side, u0, u1, outer, seq });
          });
          bumps.sort((a, b) => a.line.k - b.line.k || a.run.k - b.run.k || a.side - b.side ||
            a.u0 - b.u0 || a.seq - b.seq);
          const groups = [];
          bumps.forEach((bump) => {
            const group = groups.length ? groups[groups.length - 1] : null;
            if (group && group.line === bump.line && group.run === bump.run && group.side === bump.side &&
                bump.u0 <= group.reach + bridgeGap) {
              group.bumps.push(bump);
              group.reach = Math.max(group.reach, bump.u1);
            } else {
              groups.push({ line: bump.line, run: bump.run, side: bump.side, reach: bump.u1, bumps: [bump] });
            }
          });
          groups.forEach((group) => {
            const side = group.side;
            const line = group.line;
            const outward = (a, b) => side < 0 ? Math.min(a, b) : Math.max(a, b);
            const inward = (a, b) => side < 0 ? Math.max(a, b) : Math.min(a, b);
            const piece = (u0, u1, outer) => {
              if (side < 0) add(u0, u1, outer, line.v0, -1);
              else add(u0, u1, line.v1, outer, 1);
            };
            let most = group.bumps[0].outer;
            group.bumps.forEach((b) => { most = outward(most, b.outer); });
            group.bumps.forEach((b) => {
              if (Math.abs(b.outer - most) <= 0.15 * T) b.outer = most;
            });
            let reach = group.bumps[0].u1;
            let reachOuter = group.bumps[0].outer;
            group.bumps.forEach((b, k) => {
              if (k > 0 && b.u0 > reach) piece(reach, b.u0, inward(reachOuter, b.outer));
              piece(b.u0, b.u1, b.outer);
              if (b.u1 > reach) {
                reach = b.u1;
                reachOuter = b.outer;
              } else if (b.u1 === reach) {
                reachOuter = outward(reachOuter, b.outer);
              }
            });
          });

          // Leading between joined lines, where their runs overlap by T or more.
          for (let k = 1; k < lines.length; k += 1) {
            if (!joined[k] || lines[k].v0 <= lines[k - 1].v1) continue;
            runPairs(k, (a, b) => {
              const s = Math.max(a.s, b.s);
              const e = Math.min(a.e, b.e);
              if (e - s >= T) add(s, e, lines[k - 1].v1, lines[k].v0, 0);
            });
          }
          // A reading too far from its text is a block of its own.
          strays.forEach((r) => add(runStart(r), runEnd(r), crossStart(r), crossEnd(r), 0));

          // 5. Blocks: pieces sharing an edge or overlapping (touching corners do
          // not join). The root of a block is its first piece.
          const parent = [];
          const find = (i) => {
            let k = i;
            while (parent[k] !== k) {
              parent[k] = parent[parent[k]];
              k = parent[k];
            }
            return k;
          };
          const join = (i, j) => {
            const a = find(i);
            const b = find(j);
            if (a < b) parent[b] = a;
            else if (b < a) parent[a] = b;
          };
          const overlapU = (a, b) => Math.min(a.u1, b.u1) - Math.max(a.u0, b.u0);
          const overlapV = (a, b) => Math.min(a.v1, b.v1) - Math.max(a.v0, b.v0);
          const link = (i) => {
            parent[i] = i;
            for (let j = 0; j < i; j += 1) {
              const ou = overlapU(rects[j], rects[i]);
              const ov = overlapV(rects[j], rects[i]);
              if ((ou > 0 && ov >= 0) || (ou >= 0 && ov > 0)) join(j, i);
            }
          };
          for (let i = 0; i < rects.length; i += 1) link(i);
          if (comic) {
            // A comic selection is one block: join the two nearest blocks with a
            // neck T wide until one is left.
            for (let guard = rects.length; guard > 0; guard -= 1) {
              let best = null;
              for (let i = 0; i < rects.length; i += 1) {
                for (let j = i + 1; j < rects.length; j += 1) {
                  if (find(i) === find(j)) continue;
                  const gu = Math.max(0, -overlapU(rects[i], rects[j]));
                  const gv = Math.max(0, -overlapV(rects[i], rects[j]));
                  const d = Math.max(gu, gv);
                  if (!best || d < best.d || (d === best.d && gu + gv < best.s)) best = { i, j, d, s: gu + gv };
                }
              }
              if (!best) break;
              const a = rects[best.i];
              const b = rects[best.j];
              const ou = overlapU(a, b);
              const ov = overlapV(a, b);
              const half = T / 2;
              const cu = (Math.min(a.u1, b.u1) + Math.max(a.u0, b.u0)) / 2;
              const cv = (Math.min(a.v1, b.v1) + Math.max(a.v0, b.v0)) / 2;
              const count = rects.length;
              if (ou >= 0 && ov >= 0) {
                add(cu - half, cu + half, cv - half, cv + half, 0);
              } else if (ou >= 0) {
                add(cu - half, cu + half, Math.min(a.v1, b.v1), Math.max(a.v0, b.v0), 0);
              } else if (ov >= 0) {
                add(Math.min(a.u1, b.u1), Math.max(a.u0, b.u0), cv - half, cv + half, 0);
              } else {
                add(Math.min(a.u1, b.u1) - half, Math.max(a.u0, b.u0) + half,
                  Math.min(a.v1, b.v1) - half, Math.max(a.v0, b.v0) + half, 0);
              }
              if (rects.length === count) break;
              link(count);
            }
          }

          // 6. Padding, then one outline per block.
          const fontSize = finite(opts.fontSize) && opts.fontSize > 0 ? opts.fontSize : T;
          const pad = finite(opts.padding) && opts.padding >= 0 ? opts.padding
            : comic ? 0.15 * fontSize : Math.min(2, Math.max(0.5, 0.06 * T));
          const padU = comic ? pad : 0;
          const cap = finite(opts.maxRadius) && opts.maxRadius >= 0 ? opts.maxRadius
            : comic ? 0.25 * fontSize : 3;
          const blocks = [];
          const blockAt = new Map();
          rects.forEach((r, i) => {
            const u0 = q(r.u0 - padU);
            const u1 = q(r.u1 + padU);
            const v0 = q(r.shift > 0 ? r.v0 + pad : r.v0 - pad);
            const v1 = q(r.shift < 0 ? r.v1 - pad : r.v1 + pad);
            const x0 = vertical ? v0 : u0;
            const x1 = vertical ? v1 : u1;
            const y0 = vertical ? u0 : v0;
            const y1 = vertical ? u1 : v1;
            if (x1 - x0 < MIN_EDGE || y1 - y0 < MIN_EDGE) return;
            const root = find(i);
            let block = blockAt.get(root);
            if (!block) {
              block = { root, x0: [], x1: [], y0: [], y1: [] };
              blockAt.set(root, block);
              blocks.push(block);
            }
            block.x0.push(x0);
            block.x1.push(x1);
            block.y0.push(y0);
            block.y1.push(y1);
          });
          const unique = (values) => {
            const sorted = values.slice().sort((a, b) => a - b);
            const out = [];
            sorted.forEach((v) => {
              if (out.length === 0 || v !== out[out.length - 1]) out.push(v);
            });
            return out;
          };
          const indexIn = (list, value) => {
            let lo = 0;
            let hi = list.length - 1;
            while (lo < hi) {
              const mid = Math.floor((lo + hi) / 2);
              if (list[mid] < value) lo = mid + 1;
              else hi = mid;
            }
            return lo;
          };
          // Coordinates closer than MIN_EDGE (chained) collapse outwards: starts to
          // the lowest of them, ends to the highest, so no edge is shorter than that.
          const snapAxis = (starts, ends) => {
            const values = unique(starts.concat(ends));
            const low = [];
            const high = [];
            let first = 0;
            for (let k = 1; k <= values.length; k += 1) {
              if (k < values.length && values[k] - values[k - 1] < MIN_EDGE) continue;
              for (let m = first; m < k; m += 1) {
                low.push(values[first]);
                high.push(values[k - 1]);
              }
              first = k;
            }
            starts.forEach((v, k) => { starts[k] = low[indexIn(values, v)]; });
            ends.forEach((v, k) => { ends[k] = high[indexIn(values, v)]; });
          };
          // The outer boundary of a union of boxes: a grid on their coordinates,
          // holes filled (cells the outside cannot reach edge to edge), traced
          // clockwise from the top-left cell with collinear points dropped.
          const trace = (block) => {
            const xs = unique(block.x0.concat(block.x1));
            const ys = unique(block.y0.concat(block.y1));
            const w = xs.length + 1;
            const h = ys.length + 1;
            const filled = new Array(w * h).fill(false);
            block.x0.forEach((_, k) => {
              const i0 = indexIn(xs, block.x0[k]);
              const i1 = indexIn(xs, block.x1[k]);
              const j0 = indexIn(ys, block.y0[k]);
              const j1 = indexIn(ys, block.y1[k]);
              for (let j = j0; j < j1; j += 1) {
                for (let i = i0; i < i1; i += 1) filled[(j + 1) * w + i + 1] = true;
              }
            });
            const outside = new Array(w * h).fill(false);
            const stack = [0];
            outside[0] = true;
            while (stack.length > 0) {
              const cell = stack.pop();
              const ci = cell % w;
              const cj = (cell - ci) / w;
              const visit = (i, j) => {
                if (i < 0 || j < 0 || i >= w || j >= h) return;
                const n = j * w + i;
                if (filled[n] || outside[n]) return;
                outside[n] = true;
                stack.push(n);
              };
              visit(ci + 1, cj);
              visit(ci - 1, cj);
              visit(ci, cj + 1);
              visit(ci, cj - 1);
            }
            const solid = (i, j) => i >= 0 && j >= 0 && i < w && j < h && !outside[j * w + i];
            const vw = w + 1;
            const next = new Array(vw * (h + 1)).fill(-1);
            let start = -1;
            for (let j = 1; j < h - 1; j += 1) {
              for (let i = 1; i < w - 1; i += 1) {
                if (!solid(i, j)) continue;
                if (start < 0) start = j * vw + i;
                if (!solid(i, j - 1)) next[j * vw + i] = j * vw + i + 1;
                if (!solid(i + 1, j)) next[j * vw + i + 1] = (j + 1) * vw + i + 1;
                if (!solid(i, j + 1)) next[(j + 1) * vw + i + 1] = (j + 1) * vw + i;
                if (!solid(i - 1, j)) next[(j + 1) * vw + i] = j * vw + i;
              }
            }
            if (start < 0) return null;
            const path = [];
            let vertex = start;
            for (let guard = next.length; guard > 0; guard -= 1) {
              path.push(vertex);
              vertex = next[vertex];
              if (vertex < 0) return null;
              if (vertex === start) break;
            }
            if (vertex !== start) return null;
            const points = [];
            const n = path.length;
            for (let k = 0; k < n; k += 1) {
              const before = path[(k + n - 1) % n];
              const here = path[k];
              const after = path[(k + 1) % n];
              if (here - before === after - here) continue;
              const i = here % vw;
              const j = (here - i) / vw;
              points.push({ x: xs[i - 1], y: ys[j - 1] });
            }
            const m = points.length;
            if (m < 4) return null;
            const length = (a, b) => Math.abs(b.x - a.x) + Math.abs(b.y - a.y);
            return points.map((p, k) => {
              const before = length(points[(k + m - 1) % m], p);
              const after = length(p, points[(k + 1) % m]);
              return { x: p.x, y: p.y, r: Math.min(cap, Math.min(before, after) / 2) };
            });
          };
          const outlines = [];
          blocks.forEach((block) => {
            snapAxis(block.x0, block.x1);
            snapAxis(block.y0, block.y1);
            const ring = trace(block);
            if (!ring) return;
            let left = ring[0].x;
            let top = ring[0].y;
            let right = ring[0].x;
            let bottom = ring[0].y;
            ring.forEach((p) => {
              left = Math.min(left, p.x);
              top = Math.min(top, p.y);
              right = Math.max(right, p.x);
              bottom = Math.max(bottom, p.y);
            });
            outlines.push({ ring, left, top, right, bottom, root: block.root });
          });
          if (outlines.length === 0) return { rings: [], bounds: null };
          outlines.sort((a, b) => (vertical ? a.left - b.left : a.top - b.top) ||
            (vertical ? a.top - b.top : a.left - b.left) || a.root - b.root);
          const bounds = {
            left: outlines[0].left, top: outlines[0].top, right: outlines[0].right, bottom: outlines[0].bottom
          };
          outlines.forEach((o) => {
            bounds.left = Math.min(bounds.left, o.left);
            bounds.top = Math.min(bounds.top, o.top);
            bounds.right = Math.max(bounds.right, o.right);
            bounds.bottom = Math.max(bounds.bottom, o.bottom);
          });
          return { rings: outlines.map((o) => o.ring), bounds };
        }

        // jerreaderOutlinePathData(rings, dx, dy)
        //   SVG path data for jerreaderSelectionOutline rings moved by (dx, dy):
        //   straight edges, and each rounded corner as one cubic curve whose
        //   control points sit 0.5523 of the radius in from its ends (no arcs).
        //   One closed subpath per ring; numbers keep two decimals.
        function jerreaderOutlinePathData(rings, dx, dy) {
          const KAPPA = 0.5523;
          const offsetX = Number.isFinite(dx) ? dx : 0;
          const offsetY = Number.isFinite(dy) ? dy : 0;
          const format = (n) => {
            const text = (Math.round(n * 100) / 100).toFixed(2);
            return text === '-0.00' ? '0.00' : text;
          };
          const point = (x, y) => format(x + offsetX) + ' ' + format(y + offsetY);
          const sign = (n) => n > 0 ? 1 : n < 0 ? -1 : 0;
          const parts = [];
          Array.from(rings || []).forEach((ring) => {
            const count = ring ? ring.length : 0;
            if (count < 3) return;
            let path = '';
            for (let k = 0; k < count; k += 1) {
              const corner = ring[k];
              const before = ring[(k + count - 1) % count];
              const after = ring[(k + 1) % count];
              const inX = sign(corner.x - before.x);
              const inY = sign(corner.y - before.y);
              const outX = sign(after.x - corner.x);
              const outY = sign(after.y - corner.y);
              const radius = Number.isFinite(corner.r) && corner.r > 0 ? corner.r : 0;
              const startX = corner.x - inX * radius;
              const startY = corner.y - inY * radius;
              path += (k === 0 ? 'M ' : ' L ') + point(startX, startY);
              if (radius > 0) {
                const pull = radius * KAPPA;
                const endX = corner.x + outX * radius;
                const endY = corner.y + outY * radius;
                path += ' C ' + point(startX + inX * pull, startY + inY * pull) + ' ' +
                  point(endX - outX * pull, endY - outY * pull) + ' ' + point(endX, endY);
              }
            }
            parts.push(path + ' Z');
          });
          return parts.join(' ');
        }
    """.trimIndent()

    val PAINT_SOURCE: String = """
        // jerreaderPaintSelectionOutline(overlay, rings, paint)
        //   Draws the rings of jerreaderSelectionOutline, in client coordinates,
        //   into `overlay`: a zero-sized element absolutely positioned at left 0,
        //   top 0 of the page. Each ring is placed against the overlay's measured
        //   client position, which holds whatever the writing mode, direction or
        //   column pagination does (window.scrollX and scrollY do not in
        //   vertical-rl). One SVG per ring, exactly as large as the ring, holding
        //   one path: the fill, and the stroke along the outer edge only. No text
        //   goes into it.
        //   paint: { fill, stroke, strokeWidth }: CSS colours (no stroke when
        //   `stroke` is empty) and the stroke width in px (default 0.75).
        //   Every declaration is inline and !important: ReadiumCSS sizes an svg
        //   like an image (before.css) and blends it with multiply in sepia
        //   (after.css), and an inline !important is the one declaration its
        //   theme rules cannot beat. The SVG namespace keeps XHTML pages working.
        //   Returns how many rings were drawn.
        function jerreaderPaintSelectionOutline(overlay, rings, paint) {
          if (!overlay) return 0;
          const NS = 'http://www.w3.org/2000/svg';
          const options = paint || {};
          const width = Number.isFinite(options.strokeWidth) && options.strokeWidth >= 0
            ? options.strokeWidth : 0.75;
          const css = (declarations) => declarations
            .map((pair) => pair[0] + ':' + pair[1] + ' !important;').join('');
          const origin = overlay.getBoundingClientRect();
          let drawn = 0;
          Array.from(rings || []).forEach((ring) => {
            if (!ring || ring.length < 4) return;
            let left = Infinity;
            let top = Infinity;
            let right = -Infinity;
            let bottom = -Infinity;
            ring.forEach((p) => {
              left = Math.min(left, p.x);
              top = Math.min(top, p.y);
              right = Math.max(right, p.x);
              bottom = Math.max(bottom, p.y);
            });
            if (!(right - left > 0 && bottom - top > 0)) return;
            const svg = document.createElementNS(NS, 'svg');
            svg.setAttribute('aria-hidden', 'true');
            svg.setAttribute('focusable', 'false');
            svg.style.cssText = css([
              ['position', 'absolute'], ['display', 'block'], ['overflow', 'visible'],
              ['left', (left - origin.left) + 'px'], ['top', (top - origin.top) + 'px'],
              ['width', (right - left) + 'px'], ['height', (bottom - top) + 'px'],
              ['min-width', '0'], ['min-height', '0'], ['max-width', 'none'], ['max-height', 'none'],
              ['margin', '0'], ['padding', '0'], ['border', '0 none'], ['background', 'none'],
              ['mix-blend-mode', 'normal'], ['filter', 'none'], ['transform', 'none'],
              ['pointer-events', 'none']
            ]);
            const path = document.createElementNS(NS, 'path');
            path.setAttribute('d', jerreaderOutlinePathData([ring], -left, -top));
            path.style.cssText = css([
              ['fill', options.fill || 'none'],
              ['stroke', options.stroke && width > 0 ? options.stroke : 'none'],
              ['stroke-width', width + 'px'],
              ['stroke-linejoin', 'round']
            ]);
            svg.appendChild(path);
            overlay.appendChild(svg);
            drawn += 1;
          });
          return drawn;
        }
    """.trimIndent()

    val DOM_SOURCE: String = """
        // jerreaderSelectionGeometry(pieces, vertical, extraAnnotations)
        //   pieces:           one Range per selected base-text node, each inside a
        //                     single text node (the reading itself is never selected).
        //   vertical:         true for vertical writing.
        //   extraAnnotations: rt elements the native range touched directly; each one
        //                     joins the pieces of its own ruby base.
        // Returns the highlight tiles as {x, y, w, h} in client coordinates: every
        // selected kanji's paired reading joins the kanji's tile, so kanji and kana
        // are painted as one region (jerreaderSelectionTiles).
        function jerreaderSelectionGeometry(pieces, vertical, extraAnnotations) {
          const measured = jerreaderSelectionMeasure(pieces, extraAnnotations);
          return jerreaderSelectionTileBoxes(measured, vertical);
        }

        // jerreaderSelectionShapes(pieces, vertical, extraAnnotations, options)
        //   The same selection measured once and returned both ways: `tiles` as
        //   jerreaderSelectionGeometry returns them (the card is placed clear of
        //   them), and `outline`, what is painted: jerreaderSelectionOutline of the
        //   same boxes, one rounded block per paragraph piece with each reading
        //   sticking out over its kanji. `options` go to jerreaderSelectionOutline;
        //   a paginated page passes pageExtent and pageOrigin so the two halves of
        //   a sentence cut by a page break stay apart.
        function jerreaderSelectionShapes(pieces, vertical, extraAnnotations, options) {
          const measured = jerreaderSelectionMeasure(pieces, extraAnnotations);
          return {
            tiles: jerreaderSelectionTileBoxes(measured, vertical),
            outline: jerreaderSelectionOutline(measured.base, measured.annotations, vertical, options)
          };
        }

        // jerreaderSelectionPages(anchor)
        //   Outline options for a paginated book. The boxes measured here are not
        //   cut to the viewport, so a sentence that runs over a page break has
        //   boxes on both pages, and the two parts must never be joined. Pages lie
        //   side by side, window.innerWidth wide, the first starting at `anchor`
        //   (the overlay at left 0 of the page), in horizontal and vertical
        //   writing alike. A scrolled book (ReadiumCSS readium-scroll-on) has no
        //   pages: {}.
        function jerreaderSelectionPages(anchor) {
          const root = document.documentElement;
          const style = (root && root.getAttribute('style')) || '';
          const width = window.innerWidth;
          if (!anchor || /readium-scroll-on/.test(style) || !(width > 0)) return {};
          return { pageExtent: width, pageOrigin: anchor.getBoundingClientRect().left };
        }

        function jerreaderSelectionTileBoxes(measured, vertical) {
          return jerreaderSelectionTiles(measured.base, measured.annotations, vertical).map(
            (tile) => ({ x: tile.left, y: tile.top, w: tile.width, h: tile.height })
          );
        }

        // jerreaderSelectionMeasure(pieces, extraAnnotations)
        //   The base-text boxes of the pieces and the annotations that go with
        //   them, in client coordinates, as jerreaderSelectionTiles and
        //   jerreaderSelectionOutline take them: { base, annotations }.
        function jerreaderSelectionMeasure(pieces, extraAnnotations) {
          const pairedAnnotation = (node) => {
            const parent = node?.nodeType === Node.TEXT_NODE ? node.parentElement : node;
            const ruby = parent?.closest?.('ruby');
            if (!ruby) return null;
            let top = node;
            while (top && top.parentNode && top.parentNode !== ruby) top = top.parentNode;
            let sibling = top?.nextSibling;
            while (sibling) {
              if (sibling.nodeType === Node.ELEMENT_NODE) {
                if (sibling.matches('rt')) return sibling;
                if (sibling.matches('rp')) {
                  sibling = sibling.nextSibling;
                  continue;
                }
                break;
              }
              if (sibling.nodeType === Node.TEXT_NODE && sibling.data?.trim()) break;
              sibling = sibling.nextSibling;
            }
            return ruby.querySelector('rt');
          };
          // The base text an annotation belongs to: the ruby children between the
          // previous annotation and this one (mono ruby), or the whole ruby.
          const rubyBaseNodes = (annotation) => {
            const ruby = annotation?.closest?.('ruby');
            if (!ruby) return [];
            const children = Array.from(ruby.childNodes);
            const directChild = children.find((child) =>
              child === annotation || child.contains?.(annotation)
            );
            const annotationIndex = children.indexOf(directChild);
            let segmentStart = 0;
            for (let index = annotationIndex - 1; index >= 0; index -= 1) {
              const element = children[index].nodeType === Node.ELEMENT_NODE ? children[index] : null;
              if (element?.matches?.('rt,rp') || element?.querySelector?.('rt,rp')) {
                segmentStart = index + 1;
                break;
              }
            }
            const roots = annotationIndex > 0 ? children.slice(segmentStart, annotationIndex) : children;
            const nodes = [];
            roots.forEach((rootNode) => {
              if (rootNode.nodeType === Node.TEXT_NODE) {
                if (rootNode.data?.trim()) nodes.push(rootNode);
                return;
              }
              const walker = document.createTreeWalker(rootNode, NodeFilter.SHOW_TEXT, {
                acceptNode(node) {
                  return node.parentElement?.closest?.('rt,rp')
                    ? NodeFilter.FILTER_REJECT
                    : NodeFilter.FILTER_ACCEPT;
                }
              });
              while (walker.nextNode()) {
                if (walker.currentNode.data?.trim()) nodes.push(walker.currentNode);
              }
            });
            return nodes;
          };
          const visible = (rect) => rect.width > 0.5 && rect.height > 0.5;

          const base = [];
          const groups = new Map();
          const indicesByNode = new Map();
          Array.from(pieces || []).forEach((piece) => {
            const indices = [];
            Array.from(piece.getClientRects()).forEach((rect) => {
              if (!visible(rect)) return;
              indices.push(base.length);
              base.push(rect);
            });
            const node = piece.startContainer;
            const text = node?.nodeType === Node.TEXT_NODE ? (node.data || '') : '';
            if (!text.trim()) return;
            indicesByNode.set(node, (indicesByNode.get(node) || []).concat(indices));
            const annotation = pairedAnnotation(node);
            if (!annotation) return;
            let group = groups.get(annotation);
            if (!group) {
              group = { base: [], nodes: new Set(), partial: false };
              groups.set(annotation, group);
            }
            group.base.push(...indices);
            group.nodes.add(node);
            const leading = text.length - text.trimStart().length;
            const trailing = text.length - text.trimEnd().length;
            if (piece.startOffset > leading || piece.endOffset < text.length - trailing) {
              group.partial = true;
            }
          });

          const annotations = [];
          groups.forEach((group, annotation) => {
            const pairedBase = rubyBaseNodes(annotation).filter(
              (node) => pairedAnnotation(node) === annotation
            );
            annotations.push({
              base: group.base,
              rects: Array.from(annotation.getClientRects()).filter(visible),
              fullySelected: !group.partial && pairedBase.every((node) => group.nodes.has(node))
            });
          });
          Array.from(extraAnnotations || []).forEach((annotation) => {
            if (!annotation?.matches?.('rt') || groups.has(annotation)) return;
            const indices = [];
            rubyBaseNodes(annotation).forEach((node) => {
              indices.push(...(indicesByNode.get(node) || []));
            });
            annotations.push({
              base: indices,
              rects: Array.from(annotation.getClientRects()).filter(visible),
              fullySelected: true
            });
          });

          return { base: base, annotations: annotations };
        }

        // Vertical writing lays lines out top to bottom. `configured` is what the
        // reader itself set: some WebView builds report a book's own
        // `-epub-writing-mode` as horizontal through getComputedStyle.
        function jerreaderSelectionIsVertical(node, configured) {
          if (configured) return true;
          const element = node?.nodeType === Node.ELEMENT_NODE ? node : node?.parentElement;
          if (!element) return false;
          const style = getComputedStyle(element);
          const mode = (style.writingMode || style.webkitWritingMode ||
            style.getPropertyValue('-epub-writing-mode') || '').toString();
          return /^(vertical|sideways|tb)/i.test(mode);
        }
    """.trimIndent()

    /** All three scripts, ready to splice into a page script. */
    val ALL: String = SOURCE + "\n" + PAINT_SOURCE + "\n" + DOM_SOURCE
}

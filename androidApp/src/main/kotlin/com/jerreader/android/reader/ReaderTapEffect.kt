package com.jerreader.android.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 点句铺色 (3.0.0 SPEC 9.4), from the boxes the sentence marker is already painted with: in the
 * page for an EPUB ([SCRIPT], iOS `ReaderTapEffect.script` character for character), drawn here
 * for a PDF and a comic page. What stays afterwards is the marker itself.
 */
internal object ReaderTapEffect {
    const val STEP_MILLIS = 17
    /** A long passage hurries: its furthest character starts no later than this. */
    const val MAXIMUM_DELAY_MILLIS = 480
    const val CHARACTER_MILLIS = 440
    const val RIPPLE_MILLIS = 520
    const val DIM_MILLIS = 340
    const val DIM_ALPHA = 0.7f
    private const val MAXIMUM_CELLS = 400

    /** Stops the page's effect and lifts its wash; the marker stays. */
    const val STOP_SCRIPT = "globalThis.__jerreaderTapEffectStop?.();"

    class Cell(val rect: Rect, val delayMillis: Int)

    /**
     * [lines] (in reading order) cut into cells about a character long, each with how long after
     * the tap it starts: 17 ms for every character between it and [tap], less in a long passage.
     */
    fun cells(lines: List<Rect>, tap: Offset, vertical: Boolean, characters: Int): List<Cell> {
        fun run(r: Rect) = if (vertical) r.top else r.left
        fun length(r: Rect) = if (vertical) r.height else r.width
        fun crossStart(r: Rect) = if (vertical) r.left else r.top
        fun crossEnd(r: Rect) = if (vertical) r.right else r.bottom
        val boxes = lines.filter { it.width > 0f && it.height > 0f }
        if (boxes.isEmpty()) return emptyList()
        val total = boxes.sumOf { length(it).toDouble() }.toFloat()
        val count = max(1, characters)
        val advance = total / count
        val step = total / min(count, MAXIMUM_CELLS)
        val tapRun = if (vertical) tap.y else tap.x
        val tapCross = if (vertical) tap.x else tap.y
        var start = 0f
        var nearest = Float.MAX_VALUE
        var before = 0f
        boxes.forEach { line ->
            val across = maxOf(crossStart(line) - tapCross, tapCross - crossEnd(line), 0f)
            val along = maxOf(run(line) - tapRun, tapRun - run(line) - length(line), 0f)
            val distance = across * across + along * along
            if (distance < nearest) {
                nearest = distance
                start = before + (tapRun - run(line)).coerceIn(0f, length(line))
            }
            before += length(line)
        }
        val furthest = max(start, total - start) / advance
        val stepDelay = min(STEP_MILLIS.toFloat(), MAXIMUM_DELAY_MILLIS / max(1f, furthest))
        val cells = ArrayList<Cell>()
        before = 0f
        boxes.forEachIndexed { index, line ->
            val pad = (crossEnd(line) - crossStart(line)) * 0.5f
            var low = crossStart(line) - pad
            var high = crossEnd(line) + pad
            listOfNotNull(boxes.getOrNull(index - 1), boxes.getOrNull(index + 1)).forEach { other ->
                if (crossStart(other) >= crossEnd(line) - 1f) high = min(high, (crossEnd(line) + crossStart(other)) / 2f)
                if (crossEnd(other) <= crossStart(line) + 1f) low = max(low, (crossEnd(other) + crossStart(line)) / 2f)
            }
            val pieces = max(1, (length(line) / step).roundToInt())
            val size = length(line) / pieces
            for (k in 0 until pieces) {
                val from = run(line) + k * size - if (k == 0) pad else 0f
                val to = run(line) + (k + 1) * size + if (k == pieces - 1) pad else 0f
                val delay = (abs(before + (k + 0.5f) * size - start) / advance).roundToInt().times(stepDelay).roundToInt()
                cells += Cell(if (vertical) Rect(low, from, high, to) else Rect(from, low, to, high), delay)
            }
            before += length(line)
        }
        return cells
    }

    /** How long until the last cell, the ripple and the wash are all done. */
    fun durationMillis(cells: List<Cell>): Int =
        maxOf((cells.maxOfOrNull { it.delayMillis } ?: 0) + CHARACTER_MILLIS, RIPPLE_MILLIS)

    fun easeOut(fraction: Float): Float {
        val rest = 1f - fraction.coerceIn(0f, 1f)
        return 1f - rest * rest
    }

    // jerreaderTapEffect, for the page. No `$`: it is spliced into Kotlin string templates.
    val SCRIPT: String = """
        // jerreaderTapEffect(overlay, rings, tiles, options) (3.0.0 SPEC 9.4)
        //   Colours the sentence just painted into `overlay` outwards from the tapped
        //   character, ripples the tap and washes the rest of the page with its paper.
        //   rings and tiles are the ones just painted, in client coordinates; options:
        //   x, y (the tap), characters, vertical, fill, stroke, reduced. All of it sits
        //   in a layer of its own under `overlay`, whose marks are only hidden while
        //   the colour spreads: what stays is them.
        function jerreaderTapEffect(overlay, rings, tiles, options) {
          globalThis.__jerreaderTapEffectStop?.();
          const vertical = !!options.vertical;
          const lines = Array.from(tiles || []).map((tile) => {
            const left = tile.left ?? tile.x;
            const top = tile.top ?? tile.y;
            const wide = tile.width ?? tile.w;
            const high = tile.height ?? tile.h;
            return vertical
              ? { run: top, length: high, cross: left, thick: wide }
              : { run: left, length: wide, cross: top, thick: high };
          }).filter((line) => line.length > 0 && line.thick > 0);
          const outline = jerreaderOutlinePathData(rings, 0, 0);
          if (!overlay?.isConnected || !lines.length || !outline) return false;

          const NS = 'http://www.w3.org/2000/svg';
          const css = (declarations) => declarations
            .map((pair) => pair[0] + ':' + pair[1] + ' !important;').join('');
          const layer = document.createElement('div');
          layer.id = 'jerreader-tap-effect';
          layer.setAttribute('aria-hidden', 'true');
          layer.style.cssText = 'position:absolute;left:0;top:0;width:0;height:0;pointer-events:none;' +
            'z-index:' + (overlay.style.zIndex || '2147483645') + ';';
          overlay.parentNode.insertBefore(layer, overlay);
          const origin = layer.getBoundingClientRect();
          const width = globalThis.innerWidth;
          const height = globalThis.innerHeight;
          const boxed = (left, top, wide, high) => [
            ['position', 'absolute'], ['display', 'block'], ['margin', '0'], ['padding', '0'],
            ['min-width', '0'], ['min-height', '0'], ['max-width', 'none'], ['max-height', 'none'],
            ['border', '0 none'], ['background', 'none'], ['mix-blend-mode', 'normal'],
            ['filter', 'none'], ['pointer-events', 'none'],
            ['left', (left - origin.left) + 'px'], ['top', (top - origin.top) + 'px'],
            ['width', wide + 'px'], ['height', high + 'px']
          ];
          const viewport = () => {
            const svg = document.createElementNS(NS, 'svg');
            svg.setAttribute('aria-hidden', 'true');
            svg.setAttribute('focusable', 'false');
            svg.setAttribute('viewBox', '0 0 ' + width + ' ' + height);
            return svg;
          };
          const paperOf = (element) => {
            const colour = element && getComputedStyle(element).backgroundColor;
            return colour && colour !== 'transparent' && colour !== 'rgba(0, 0, 0, 0)' ? colour : null;
          };

          const marks = Array.from(overlay.children);
          const dim = viewport();
          dim.style.cssText = css(boxed(0, 0, width, height).concat([['overflow', 'hidden']]));
          const hole = document.createElementNS(NS, 'path');
          hole.setAttribute('d', 'M 0 0 H ' + width + ' V ' + height + ' H 0 Z ' + outline);
          hole.setAttribute('fill-rule', 'evenodd');
          hole.style.cssText = css([
            ['fill', paperOf(document.documentElement) || paperOf(document.body) || '#ffffff'],
            ['fill-opacity', '0.7'], ['stroke', 'none']
          ]);
          dim.appendChild(hole);
          layer.appendChild(dim);

          let spread = null;
          let ripple = null;
          let timer = 0;
          const settle = () => {
            clearTimeout(timer);
            spread?.remove();
            ripple?.remove();
            marks.forEach((mark) => mark.style.removeProperty('visibility'));
          };

          if (!options.reduced && typeof overlay.animate === 'function') {
            dim.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 340, easing: 'ease-out', fill: 'both' });

            // Cells a character long along the painted lines, clipped to the painted
            // outline, each starting 17 ms after its neighbour nearer the finger.
            const total = lines.reduce((sum, line) => sum + line.length, 0);
            const characters = Math.max(1, options.characters | 0);
            const advance = total / characters;
            const step = total / Math.min(characters, 400);
            const tapRun = vertical ? options.y : options.x;
            const tapCross = vertical ? options.x : options.y;
            let start = 0;
            let nearest = Infinity;
            let before = 0;
            lines.forEach((line) => {
              const across = Math.max(line.cross - tapCross, tapCross - line.cross - line.thick, 0);
              const along = Math.max(line.run - tapRun, tapRun - line.run - line.length, 0);
              const distance = across * across + along * along;
              if (distance < nearest) {
                nearest = distance;
                start = before + Math.min(Math.max(tapRun - line.run, 0), line.length);
              }
              before += line.length;
            });

            // Opaque pieces under one opacity, their shared edges on whole pixels: no
            // seams where two of them meet.
            const tint = /^rgba\(\s*([\d.]+)[\s,]+([\d.]+)[\s,]+([\d.]+)[\s,/]+([\d.]+)/.exec(options.fill);
            const ink = tint ? 'rgb(' + tint[1] + ',' + tint[2] + ',' + tint[3] + ')' : options.fill;
            const pixels = globalThis.devicePixelRatio || 1;
            const snap = (value) => Math.round(value * pixels) / pixels;
            spread = viewport();
            const clip = "path('" + outline + "')";
            spread.style.cssText = css(boxed(0, 0, width, height).concat([
              ['overflow', 'hidden'], ['-webkit-clip-path', clip], ['clip-path', clip],
              ['opacity', tint ? tint[4] : '1']
            ]));
            layer.appendChild(spread);
            // A long passage hurries: its furthest character starts within 480 ms.
            const stepDelay = Math.min(17, 480 / Math.max(1, Math.max(start, total - start) / advance));
            let longest = 0;
            before = 0;
            lines.forEach((line, index) => {
              const pad = line.thick * 0.5;
              let low = line.cross - pad;
              let high = line.cross + line.thick + pad;
              [lines[index - 1], lines[index + 1]].forEach((other) => {
                if (!other) return;
                if (other.cross >= line.cross + line.thick - 1) {
                  high = Math.min(high, (line.cross + line.thick + other.cross) / 2);
                }
                if (other.cross + other.thick <= line.cross + 1) {
                  low = Math.max(low, (other.cross + other.thick + line.cross) / 2);
                }
              });
              const count = Math.max(1, Math.round(line.length / step));
              const size = line.length / count;
              for (let k = 0; k < count; k += 1) {
                const from = snap(line.run + k * size) - (k === 0 ? pad : 0);
                const to = snap(line.run + (k + 1) * size) + (k === count - 1 ? pad : 0);
                const delay = Math.round(Math.abs(before + (k + 0.5) * size - start) / advance) * stepDelay;
                longest = Math.max(longest, delay);
                const cell = document.createElementNS(NS, 'rect');
                cell.setAttribute('x', vertical ? low : from);
                cell.setAttribute('y', vertical ? from : low);
                cell.setAttribute('width', vertical ? high - low : to - from);
                cell.setAttribute('height', vertical ? to - from : high - low);
                cell.setAttribute('shape-rendering', 'crispEdges');
                cell.style.cssText = css([['fill', ink], ['stroke', 'none']]);
                spread.appendChild(cell);
                cell.animate([{ opacity: 0 }, { opacity: 1 }],
                  { duration: 440, delay: delay, easing: 'ease-out', fill: 'both' });
              }
              before += line.length;
            });
            marks.forEach((mark) => mark.style.setProperty('visibility', 'hidden', 'important'));

            ripple = document.createElement('div');
            ripple.setAttribute('aria-hidden', 'true');
            ripple.style.cssText = css(boxed(options.x - 28, options.y - 28, 56, 56).concat([
              ['box-sizing', 'border-box'], ['border-radius', '50%'],
              ['border', '1.5px solid ' + options.stroke], ['background-color', options.fill]
            ]));
            layer.appendChild(ripple);
            ripple.animate([
              { opacity: 0.6, transform: 'scale(0.15)' },
              { opacity: 0, transform: 'scale(1)' }
            ], { duration: 520, easing: 'ease-out', fill: 'both' });
            timer = setTimeout(settle, Math.max(longest + 440, 520) + 20);
          }

          // A turned or scrolled page, another text size or a dragged finger takes
          // the wash and the animation away at once; the mark itself stays.
          let touch = null;
          const down = (event) => {
            const point = event.touches[0];
            touch = point ? { x: point.clientX, y: point.clientY } : null;
          };
          const drag = (event) => {
            const point = event.touches[0];
            if (touch && point && Math.hypot(point.clientX - touch.x, point.clientY - touch.y) > 10) stop();
          };
          const moved = () => {
            const now = layer.getBoundingClientRect();
            if (!overlay.isConnected || Math.abs(now.left - origin.left) > 1 ||
                Math.abs(now.top - origin.top) > 1 ||
                globalThis.innerWidth !== width || globalThis.innerHeight !== height) stop();
          };
          // Also gone with its mark, whichever script takes that away.
          const observer = new MutationObserver((records) => {
            if (!overlay.isConnected || records.some((record) => record.type === 'attributes')) stop();
          });
          function stop() {
            settle();
            layer.remove();
            observer.disconnect();
            document.removeEventListener('scroll', moved, true);
            globalThis.removeEventListener('resize', moved);
            document.removeEventListener('touchstart', down, true);
            document.removeEventListener('touchmove', drag, true);
            if (globalThis.__jerreaderTapEffectStop === stop) delete globalThis.__jerreaderTapEffectStop;
          }
          document.addEventListener('scroll', moved, true);
          globalThis.addEventListener('resize', moved);
          document.addEventListener('touchstart', down, { capture: true, passive: true });
          document.addEventListener('touchmove', drag, { capture: true, passive: true });
          observer.observe(document.documentElement, { attributes: true, attributeFilter: ['style', 'class'] });
          observer.observe(overlay.parentNode, { childList: true });
          globalThis.__jerreaderTapEffectStop = stop;
          return true;
        }
    """.trimIndent()
}

/** The marker's [fill] as far as it has spread [elapsed] ms after the tap, within its [outline]. */
internal fun DrawScope.drawTapSpread(outline: Path, cells: List<ReaderTapEffect.Cell>, elapsed: Float, fill: Color) {
    val canvas = drawContext.canvas
    clipPath(outline) {
        // Opaque pieces under one alpha: no seams where two of them meet.
        canvas.saveLayer(outline.getBounds(), Paint().apply { alpha = fill.alpha })
        cells.forEach { cell ->
            val shown = ReaderTapEffect.easeOut((elapsed - cell.delayMillis) / ReaderTapEffect.CHARACTER_MILLIS)
            if (shown > 0f) {
                drawRect(
                    fill.copy(alpha = shown), cell.rect.topLeft,
                    Size(cell.rect.width + 0.5f, cell.rect.height + 0.5f)
                )
            }
        }
        canvas.restore()
    }
}

/** The faint ring round the tapped point, [radius] at its widest. */
internal fun DrawScope.drawTapRipple(tap: Offset, elapsed: Float, fill: Color, stroke: Color, radius: Float) {
    if (elapsed >= ReaderTapEffect.RIPPLE_MILLIS) return
    val grown = ReaderTapEffect.easeOut(elapsed / ReaderTapEffect.RIPPLE_MILLIS)
    val size = radius * (0.15f + 0.85f * grown)
    val fade = 0.6f * (1f - grown)
    drawCircle(fill.copy(alpha = fill.alpha * fade), size, tap)
    drawCircle(stroke.copy(alpha = stroke.alpha * fade), size, tap, style = Stroke(width = max(1f, radius / 19f)))
}

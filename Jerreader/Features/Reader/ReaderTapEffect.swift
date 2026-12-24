import QuartzCore
import UIKit

/// What a tap's mark needs to spread in the page: how long it is, and 减弱动态.
struct ReaderTapEffectRequest: Equatable, Sendable {
    let characters: Int
    let reduced: Bool
}

/// 点句铺色 (3.0.0 SPEC 9.4), from the boxes the sentence marker is already
/// painted with: in the page for an EPUB (`script`, Android
/// `ReaderTapEffect.SCRIPT` character for character), over the marker's shape
/// layer for a PDF and a comic page. What stays afterwards is the marker itself.
enum ReaderTapEffect {
    struct Cell: Equatable {
        let rect: CGRect
        /// Seconds after the tap.
        let delay: TimeInterval
    }

    private static let characterStep: TimeInterval = 0.017
    /// A long passage hurries: its furthest character starts no later than this.
    private static let maximumDelay: TimeInterval = 0.48
    private static let characterDuration: TimeInterval = 0.44
    private static let rippleDuration: TimeInterval = 0.52
    private static let maximumCells = 400

    /// `lines` (in reading order) cut into cells about a character long, each
    /// starting 17 ms later for every character between it and `tap`, less in a
    /// long passage.
    static func cells(lines: [CGRect], tap: CGPoint, vertical: Bool, characters: Int) -> [Cell] {
        func run(_ r: CGRect) -> CGFloat { vertical ? r.minY : r.minX }
        func length(_ r: CGRect) -> CGFloat { vertical ? r.height : r.width }
        func crossStart(_ r: CGRect) -> CGFloat { vertical ? r.minX : r.minY }
        func crossEnd(_ r: CGRect) -> CGFloat { vertical ? r.maxX : r.maxY }
        let boxes = lines.filter { $0.width > 0 && $0.height > 0 }
        guard !boxes.isEmpty else { return [] }
        let total = boxes.reduce(0) { $0 + length($1) }
        let count = max(1, characters)
        let advance = total / CGFloat(count)
        let step = total / CGFloat(min(count, maximumCells))
        let tapRun = vertical ? tap.y : tap.x
        let tapCross = vertical ? tap.x : tap.y
        var start: CGFloat = 0
        var nearest = CGFloat.infinity
        var before: CGFloat = 0
        for line in boxes {
            let across = max(crossStart(line) - tapCross, tapCross - crossEnd(line), 0)
            let along = max(run(line) - tapRun, tapRun - run(line) - length(line), 0)
            let distance = across * across + along * along
            if distance < nearest {
                nearest = distance
                start = before + min(max(tapRun - run(line), 0), length(line))
            }
            before += length(line)
        }
        let furthest = TimeInterval(max(start, total - start) / advance)
        let stepDelay = min(characterStep, maximumDelay / max(1, furthest))
        var cells: [Cell] = []
        before = 0
        for (index, line) in boxes.enumerated() {
            let pad = (crossEnd(line) - crossStart(line)) * 0.5
            var low = crossStart(line) - pad
            var high = crossEnd(line) + pad
            for other in [index - 1, index + 1] where boxes.indices.contains(other) {
                let next = boxes[other]
                if crossStart(next) >= crossEnd(line) - 1 { high = min(high, (crossEnd(line) + crossStart(next)) / 2) }
                if crossEnd(next) <= crossStart(line) + 1 { low = max(low, (crossEnd(next) + crossStart(line)) / 2) }
            }
            let pieces = max(1, Int((length(line) / step).rounded()))
            let size = length(line) / CGFloat(pieces)
            for k in 0..<pieces {
                let from = run(line) + CGFloat(k) * size - (k == 0 ? pad : 0)
                let to = run(line) + CGFloat(k + 1) * size + (k == pieces - 1 ? pad : 0)
                let characterDistance = (abs(before + (CGFloat(k) + 0.5) * size - start) / advance).rounded()
                cells.append(Cell(
                    rect: vertical
                        ? CGRect(x: low, y: from, width: high - low, height: to - from)
                        : CGRect(x: from, y: low, width: to - from, height: high - low),
                    delay: TimeInterval(characterDistance) * stepDelay
                ))
            }
            before += length(line)
        }
        return cells
    }

    /// The fill of `marker` spreading over `lines` from `tap` (the marker's own
    /// coordinates) inside the marker's outline, with a faint ripple. The marker
    /// is hidden until the colour has arrived. Nil with 减弱动态, or nothing drawn.
    @MainActor
    static func spread(
        over marker: CAShapeLayer,
        lines: [CGRect],
        tap: CGPoint,
        vertical: Bool,
        characters: Int,
        rippleRadius: CGFloat
    ) -> CALayer? {
        guard !UIAccessibility.isReduceMotionEnabled,
              let host = marker.superlayer,
              let outline = marker.path
        else { return nil }
        let cells = Self.cells(lines: lines, tap: tap, vertical: vertical, characters: characters)
        guard let last = cells.map(\.delay).max() else { return nil }

        let container = CALayer()
        // The marker may have no size of its own; the mask needs the whole page.
        container.frame = CGRect(origin: marker.frame.origin, size: host.bounds.size)
        let colour = CALayer()
        colour.frame = container.bounds
        // Opaque pieces under one opacity: no seams where two of them meet.
        let alpha = marker.fillColor?.alpha ?? 1
        let ink = marker.fillColor?.copy(alpha: 1)
        colour.opacity = Float(alpha)
        let mask = CAShapeLayer()
        mask.frame = container.bounds
        mask.path = outline
        colour.mask = mask
        container.addSublayer(colour)

        let ripple = CAShapeLayer()
        ripple.path = UIBezierPath(ovalIn: CGRect(
            x: -rippleRadius, y: -rippleRadius, width: rippleRadius * 2, height: rippleRadius * 2
        )).cgPath
        ripple.position = tap
        ripple.fillColor = marker.fillColor
        ripple.strokeColor = marker.strokeColor
        ripple.lineWidth = rippleRadius / 19
        ripple.opacity = 0
        container.addSublayer(ripple)

        CATransaction.begin()
        CATransaction.setDisableActions(true)
        host.insertSublayer(container, above: marker)
        marker.isHidden = true
        let now = container.convertTime(CACurrentMediaTime(), from: nil)
        for cell in cells {
            let piece = CALayer()
            piece.frame = CGRect(
                x: cell.rect.minX, y: cell.rect.minY,
                width: cell.rect.width + 0.5, height: cell.rect.height + 0.5
            )
            piece.backgroundColor = ink
            let fade = CABasicAnimation(keyPath: "opacity")
            fade.fromValue = 0
            fade.toValue = 1
            fade.beginTime = now + cell.delay
            fade.duration = characterDuration
            fade.fillMode = .backwards
            fade.timingFunction = CAMediaTimingFunction(name: .easeOut)
            colour.addSublayer(piece)
            piece.add(fade, forKey: "spread")
        }
        let grow = CABasicAnimation(keyPath: "transform.scale")
        grow.fromValue = 0.15
        grow.toValue = 1
        let gone = CABasicAnimation(keyPath: "opacity")
        gone.fromValue = 0.6
        gone.toValue = 0
        let wave = CAAnimationGroup()
        wave.animations = [grow, gone]
        wave.duration = rippleDuration
        wave.timingFunction = CAMediaTimingFunction(name: .easeOut)
        ripple.add(wave, forKey: "ripple")
        CATransaction.commit()

        let total = max(last + characterDuration, rippleDuration)
        Task { @MainActor in
            try? await Task.sleep(for: .seconds(total))
            // Already stopped, maybe with a newer spread on the marker.
            guard container.superlayer != nil else { return }
            Self.stop(container, over: marker)
        }
        return container
    }

    /// Takes the spreading colour away at once; the marker shows as it is.
    @MainActor
    static func stop(_ effect: CALayer?, over marker: CAShapeLayer) {
        guard let effect else { return }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        effect.removeFromSuperlayer()
        marker.isHidden = false
        CATransaction.commit()
    }

    /// `jerreaderTapEffect`, for an EPUB page.
    static let script = #"""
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
    """#
}

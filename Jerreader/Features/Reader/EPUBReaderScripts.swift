import CoreGraphics
import Foundation

// JavaScript that EPUBReaderViewController injects into Readium's web views:
// writing-mode and pagination CSS policy, selection and quick-sentence hit
// testing, sentence and speech highlights, and cross-page context capture.
// Every script only reads the document or adds temporary overlay styling;
// none edits the publication's text nodes or files. Kept apart from the
// controller so the controller file holds lifecycle and gesture code only.
extension EPUBReaderViewController {
    /// Readium's scroll-to-text path only moves the Y axis in scroll mode.
    /// Vertical writing uses that mode but advances along X. Locate the quote
    /// without replacing the selection, wrapping text, or modifying the book.
    static let passageOffsetScript = #"""
    const clean = s => s.replace(/[\s\u00ad\u200b]/gu, '');
    const needle = clean(quote);
    if (!needle || !document.body || innerWidth < 2) return null;
    const vertical = getComputedStyle(document.body).writingMode.startsWith('vertical');
    if (vertical !== expectedVertical) return null;
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
    const parts = [], chunks = [];
    let n, length = 0;
    while ((n = walker.nextNode())) {
      if (n.parentElement.closest('rt,rp,script,style,noscript,[hidden]')) continue;
      const chunk = clean(n.data);
      if (!chunk) continue;
      parts.push({node:n, start:length});
      chunks.push(chunk);
      length += chunk.length;
    }
    const text = chunks.join('');
    const before = clean(prefix).slice(-48), after = clean(suffix).slice(0, 48);
    let chosen = -1, score = -Infinity;
    for (let at = text.indexOf(needle); at !== -1; at = text.indexOf(needle, at + 1)) {
      let left = 0, right = 0;
      while (left < before.length && text[at-left-1] === before[before.length-left-1]) left++;
      while (right < after.length && text[at+needle.length+right] === after[right]) right++;
      const quality = left + right - Math.abs(at / length - fraction);
      if (quality > score) { chosen = at; score = quality; }
    }
    if (chosen < 0) return null;
    let part = parts.length - 1;
    while (part > 0 && parts[part].start > chosen) part--;
    const {node, start} = parts[part];
    let offset = 0, pos = start;
    for (; offset < node.length; offset++) {
      if (!clean(node.data[offset])) continue;
      if (pos++ === chosen) break;
    }
    if (offset >= node.length) return null;
    const range = document.createRange();
    range.setStart(node, offset);
    range.setEnd(node, offset + (node.data.codePointAt(offset) > 65535 ? 2 : 1));
    const box = range.getBoundingClientRect();
    if (!box.width || !box.height) return null;
    const x = scrollX + box.left + box.width / 2;
    return rtl ? innerWidth - x : x;
    """#

    /// Readium's vertical CSS defaults to continuous columns. WebKit supports
    /// fragmenting those columns across horizontal pages through column-axis;
    /// opt into that CSS only for vertical page mode. Readium still owns the
    /// document, locators, typography, selection and previous/next navigation.
    /// No text nodes or imported publication files are changed by this policy.
    static func verticalPaginationPolicyScript(
        enabled: Bool, authoritative: Bool = false, verticalInset: Int = 14
    ) -> String {
        let value = enabled ? "page" : "scroll"
        return #"""
        (() => {
          let mode = '\#(value)';
          try {
            if (\#(authoritative ? "true" : "false")) {
              localStorage.setItem('jerreaderReaderVerticalPagination', mode);
            } else {
              const stored = localStorage.getItem('jerreaderReaderVerticalPagination');
              if (stored === 'page' || stored === 'scroll') mode = stored;
            }
          } catch (_) {}
          const apply = () => {
            const root = document.documentElement;
            if (!root) return;
            root.setAttribute('data-jerreader-vertical-pagination', String(mode === 'page'));
            if (mode === 'page') {
              root.style.setProperty('--jerreader-page-inset', '\#(verticalInset)px');
            } else {
              root.style.removeProperty('--jerreader-page-inset');
            }
            // A fixed illustration inside a reflowable Japanese book can
            // overflow into another WebKit column when its wrapper is auto-sized.
            // Match only a full-page SVG image, never an illustration in prose.
            const body = document.body;
            if (body && document.readyState !== 'loading' &&
                !root.hasAttribute('data-jerreader-illustration') &&
                body.childElementCount === 1) {
              const frame = body.firstElementChild;
              const svg = frame.localName === 'svg' ? frame :
                (frame.localName === 'div' && frame.childElementCount === 1
                  ? frame.firstElementChild : null);
              if (svg?.localName === 'svg' && svg.hasAttribute('viewBox') &&
                  svg.childElementCount === 1 && svg.firstElementChild.localName === 'image' &&
                  !body.textContent.trim()) {
                root.setAttribute('data-jerreader-illustration', 'true');
              }
            }
            const id = 'jerreader-reader-vertical-pagination';
            if (document.getElementById(id)) return;
            const style = document.createElement('style');
            style.id = id;
            style.textContent = `
              @supports (-webkit-column-axis: horizontal) {
                html:root[data-jerreader-vertical-pagination="true"] {
                  -webkit-column-axis: auto !important;
                  columns: auto auto !important;
                  padding: 0 !important;
                  overflow-x: auto !important;
                  overflow-y: hidden !important;
                  width: 100vw !important;
                  min-width: 100vw !important;
                  max-width: 100vw !important;
                }
                html:root[data-jerreader-vertical-pagination="true"] body {
                  -webkit-column-axis: horizontal !important;
                  --jerreader-side: min(25vw, calc(var(--RS__pageGutter) * var(--USER__pageMargins, 1)));
                  -webkit-column-gap: calc(2 * var(--jerreader-side)) !important;
                  column-fill: auto !important;
                  width: 100vw !important;
                  max-width: 100vw !important;
                  height: 100vh !important;
                  /* ReadiumCSS maps pageMargins to the vertical axis for
                     continuous Japanese text. In paginated mode a column
                     and its gap must add up to exactly one viewport. */
                  box-sizing: border-box !important;
                  padding-left: var(--jerreader-side) !important;
                  padding-right: var(--jerreader-side) !important;
                }
                html:root[data-jerreader-vertical-pagination="true"]:not([data-jerreader-illustration="true"]) body {
                  padding-top: var(--jerreader-page-inset) !important;
                  padding-bottom: var(--jerreader-page-inset) !important;
                }
              }
              html:root[data-jerreader-illustration="true"][data-jerreader-vertical-pagination="true"] body {
                -webkit-column-axis: auto !important;
                columns: auto !important;
                display: grid !important;
                grid-template: minmax(0, 1fr) / minmax(0, 1fr) !important;
                box-sizing: border-box !important;
              }
              html:root[data-jerreader-illustration="true"][data-jerreader-vertical-pagination="true"] body > div,
              html:root[data-jerreader-illustration="true"][data-jerreader-vertical-pagination="true"] body svg {
                display: block !important;
                width: 100% !important;
                height: 100% !important;
                min-width: 0 !important;
                min-height: 0 !important;
                max-width: 100% !important;
                max-height: 100% !important;
                margin: 0 !important;
                padding: 0 !important;
                break-inside: avoid !important;
              }
            `;
            (document.head || root).appendChild(style);
            // Readium normally repositions highlights when body changes size.
            // A paginated vertical body can keep the same width and height
            // while the highlighted range moves several pages. Coalesce CSS
            // preference writes and let Readium lay out its live ranges.
            let pending = false;
            const refreshMarks = () => {
              if (pending || root.dataset.jerreaderVerticalPagination !== 'true') return;
              const group = window.readium?.getDecorations?.('\#(annotationDecorationGroup)');
              if (!group?.items?.length) return;
              pending = true;
              requestAnimationFrame(() => {
                pending = false;
                group.requestLayout?.();
              });
            };
            new MutationObserver(refreshMarks).observe(root, {
              attributes: true, attributeFilter: ['style']
            });
            document.fonts?.addEventListener('loadingdone', refreshMarks);
          };
          apply();
          if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', apply, { once: true });
          }
          return mode;
        })()
        """#
    }

    /// Use Readium's *individual* hit regions, in the same client coordinates
    /// and with the same one CSS pixel tolerance as its decoration click.
    /// A multi-line range's bounding box includes unrelated text.
    static func annotationHitScript(at point: CGPoint, matching id: UUID? = nil) -> String {
        """
        (() => {
          const group = window.readium?.getDecorations?.('\(annotationDecorationGroup)');
          if (!group?.items?.length) return false;
          const x = \(point.x), y = \(point.y);
          const id = \(id.map { "'\($0.uuidString)'" } ?? "null");
          return group.items.some(item => (!id || item.decoration?.id === id) && item.clickableElements?.some(element => {
            const r = element.getBoundingClientRect();
            return x >= r.left - 1 && x <= r.right + 1 &&
                   y >= r.top - 1 && y <= r.bottom + 1;
          }));
        })()
        """
    }

    static func quickSentenceHitScript(
        at point: CGPoint,
        prefersNativeRubySelection: Bool = false,
        selectedText: String? = nil,
        checkingAnnotation: Bool = false
    ) -> String {
        let x = String(
            format: "%.3f",
            locale: Locale(identifier: "en_US_POSIX"),
            point.x
        )
        let y = String(
            format: "%.3f",
            locale: Locale(identifier: "en_US_POSIX"),
            point.y
        )
        let prefersNativeSelection = prefersNativeRubySelection ? "true" : "false"
        let selectedTextJSON: String
        if let selectedText {
            selectedTextJSON = javaScriptString(selectedText)
        } else {
            selectedTextJSON = "null"
        }
        return """
        (() => {
          \(checkingAnnotation ? "if (\(annotationHitScript(at: point))) return { annotation: true };" : "")
          \(quickSentenceDOMHelpers)
          const hit = jerreaderReaderTextHit(
            \(x),
            \(y),
            \(prefersNativeSelection),
            \(selectedTextJSON)
          );
          if (!hit) return null;
          return {
            paragraph: hit.paragraph,
            offset: hit.offset,
            rect: jerreaderReaderRectJSON(hit.probeRect),
            rubyBase: hit.rubyBase,
            rubyAnnotation: hit.rubyAnnotation,
            rubyText: hit.rubyText,
            rubyBaseStart: hit.rubyBaseStart,
            rubyBaseEnd: hit.rubyBaseEnd
          };
        })()
        """
    }

    /// Reads the browser's current native selection through the same base-text
    /// node model used by quick sentence hit-testing and highlighting. The raw
    /// WebKit selection can still contain visible ruby annotations, but the
    /// normalized text, context and geometry never use rt/rp nodes.
    ///
    /// This one lets the page decide the writing mode; the reader uses
    /// `selectionSnapshotScript(vertical:)` with the mode it resolved.
    static var nativeSelectionSnapshotScript: String {
        selectionSnapshotScript(vertical: nil)
    }

    /// `nativeSelectionSnapshotScript` with the reader's own writing mode
    /// (see `quickSentenceHighlightScript`). Besides the tiles (`rects`), it
    /// returns `rings`: the outline the selection view paints
    /// (`jerreaderSelectionOutline`, client coordinates, `{x, y, r}` corners),
    /// so the readings keep sticking out over their kanji in UIKit too.
    static func selectionSnapshotScript(vertical: Bool?) -> String {
        #"""
    (() => {
      \#(quickSentenceDOMHelpers)
      const selection = globalThis.getSelection?.();
      const snapshot = jerreaderReaderBaseSelectionSnapshot(
        selection,
        \#(javaScriptOptionalBool(vertical))
      );
      if (!snapshot) return null;
      return {
        rawText: snapshot.rawText,
        normalizedText: snapshot.normalizedText,
        before: snapshot.before,
        after: snapshot.after,
        rects: snapshot.rects.map(jerreaderReaderRectJSON),
        rect: jerreaderReaderUnionRectJSON(snapshot.rects),
        rectCount: snapshot.rects.length,
        rings: snapshot.rings,
        ringCount: snapshot.rings.length,
        vertical: snapshot.vertical,
        recoveredFromRuby: snapshot.recoveredFromRuby,
        anchorRole: jerreaderReaderNodeRole(selection.anchorNode),
        focusRole: jerreaderReaderNodeRole(selection.focusNode),
        anchorOffset: selection.anchorOffset,
        focusOffset: selection.focusOffset,
        layout: {
          scrollX: window.scrollX,
          scrollY: window.scrollY,
          innerWidth: window.innerWidth,
          innerHeight: window.innerHeight
        }
      };
    })()
    """#
    }

    static func crossPageDocumentContextScript(sourceText: String) -> String {
        let sourceJSON = javaScriptString(sourceText)
        return """
        (() => {
          \(quickSentenceDOMHelpers)
          const source = (\(sourceJSON) || '')
            .replace(/\\s+/gu, ' ')
            .trim()
            .normalize('NFC');
          if (!source) return null;

          const normalize = (value) => (value || '')
            .replace(/\\s+/gu, ' ')
            .trim()
            .normalize('NFC');
          const root = document.body || document.documentElement;
          const nodes = jerreaderReaderTextNodes(root);
          let rawDocumentText = '';
          let previousBlock = null;
          nodes.forEach((node) => {
            const block = jerreaderReaderBlock(node.parentElement) || root;
            if (rawDocumentText && previousBlock && block !== previousBlock) {
              rawDocumentText += ' ';
            }
            rawDocumentText += node.data;
            previousBlock = block;
          });
          const documentText = normalize(rawDocumentText);
          if (!documentText) return null;

          const matches = [];
          let cursor = 0;
          while (cursor <= documentText.length - source.length) {
            const index = documentText.indexOf(source, cursor);
            if (index < 0) break;
            matches.push(index);
            cursor = index + Math.max(source.length, 1);
          }
          if (!matches.length) return null;
          const middle = documentText.length / 2;
          matches.sort(
            (left, right) => Math.abs(left - middle) - Math.abs(right - middle)
          );

          const selectedIndex = matches[0];
          const maximum = Math.max(1200, Math.min(source.length + 240, 2000));
          const remaining = Math.max(maximum - source.length, 0);
          let start = Math.max(0, selectedIndex - Math.floor(remaining / 2));
          let end = Math.min(
            documentText.length,
            selectedIndex + source.length + (remaining - Math.floor(remaining / 2))
          );
          if (end - start < maximum) {
            start = Math.max(0, start - (maximum - (end - start)));
            end = Math.min(documentText.length, start + maximum);
          }
          return documentText.slice(start, end);
        })()
        """
    }

    /// Recovers the base glyph under a Readium selection frame when WebKit has
    /// already collapsed its native Range. The helper deliberately returns
    /// only a ruby base segment; ordinary non-ruby selections continue to use
    /// Readium's own selection text and geometry. `vertical` as for
    /// `selectionSnapshotScript(vertical:)`; it returns `rings` as well.
    static func selectionPointSnapshotScript(
        at point: CGPoint,
        selectedText: String?,
        vertical: Bool? = nil
    ) -> String {
        let x = String(
            format: "%.3f",
            locale: Locale(identifier: "en_US_POSIX"),
            point.x
        )
        let y = String(
            format: "%.3f",
            locale: Locale(identifier: "en_US_POSIX"),
            point.y
        )
        let selectedTextJSON: String
        if let selectedText {
            selectedTextJSON = javaScriptString(selectedText)
        } else {
            selectedTextJSON = "null"
        }
        return """
        (() => {
          \(quickSentenceDOMHelpers)
          const hit = jerreaderReaderTextHit(\(x), \(y), true, \(selectedTextJSON));
          if (!hit || hit.rubyBaseStart == null || hit.rubyBaseEnd == null) {
            return null;
          }
          const start = jerreaderReaderBoundary(hit.nodes, hit.rubyBaseStart);
          const end = jerreaderReaderBoundary(hit.nodes, hit.rubyBaseEnd);
          if (!start || !end) return null;

          const range = document.createRange();
          range.setStart(start.node, start.offset);
          range.setEnd(end.node, end.offset);
          const subRanges = jerreaderReaderBaseSubRanges(range, hit.block);
          const shapes = jerreaderReaderSelectionShapes(
            subRanges,
            \(javaScriptOptionalBool(vertical))
          );
          const rects = shapes.tiles;
          if (!rects.length) return null;

          const normalizedText = subRanges
            .map((subRange) => subRange.toString())
            .join('')
            .normalize('NFC');
          if (!normalizedText.trim()) return null;
          return {
            rawText: \(selectedTextJSON) || '',
            normalizedText,
            before: hit.paragraph.slice(0, hit.rubyBaseStart).normalize('NFC'),
            after: hit.paragraph.slice(hit.rubyBaseEnd).normalize('NFC'),
            rects: rects.map(jerreaderReaderRectJSON),
            rect: jerreaderReaderUnionRectJSON(rects),
            rectCount: rects.length,
            rings: shapes.outline.rings,
            ringCount: shapes.outline.rings.length,
            vertical: shapes.vertical,
            recoveredFromRuby: true,
            anchorRole: 'pointFallback',
            focusRole: 'rubyBase'
          };
        })()
        """
    }

    private static func javaScriptString(_ value: String) -> String {
        guard let data = try? JSONSerialization.data(
            withJSONObject: value,
            options: [.fragmentsAllowed]
        ),
        let json = String(data: data, encoding: .utf8)
        else {
            return "null"
        }
        return json
    }

    /// The fill and outline of one highlight tile, as inline CSS that the
    /// page's own styles cannot override.
    ///
    /// ReadiumCSS declares `background-color: transparent !important` for every
    /// element under the sepia and night themes and under any explicit page
    /// colour, and `border-color: currentColor !important` at night. An inline
    /// `!important` is the only declaration that outranks those, so both
    /// properties carry it. `background-image: none` keeps a publisher rule
    /// from painting a pattern over the tint.
    static func markerPaintCSS(fill: String, stroke: String?) -> String {
        var css = "background-color:\(fill) !important;"
            + "background-image:none !important;"
        if let stroke {
            css += "border:0.75px solid \(stroke) !important;"
        } else {
            css += "border:0 none transparent !important;"
        }
        return css
    }

    /// The paint of the selection outline (2.5.0), as the object literal
    /// `jerreaderPaintSelectionOutline` takes: the same fill and stroke as
    /// the markers, and the same 0.75 px stroke. The painter makes every
    /// declaration inline `!important` itself.
    static func outlinePaintJS(fill: String, stroke: String) -> String {
        "{ fill: \(javaScriptString(fill)), stroke: \(javaScriptString(stroke)), strokeWidth: 0.75 }"
    }

    /// `true`, `false` or `null` (let the page decide) for a script argument.
    private static func javaScriptOptionalBool(_ value: Bool?) -> String {
        value.map { $0 ? "true" : "false" } ?? "null"
    }

    /// `vertical` is the writing mode the reader itself resolved. A vertical
    /// layout the reader configured always wins over what WebKit reports (it
    /// can report a book's `-epub-writing-mode` as horizontal); `false` or
    /// nil leaves the page to say.
    static func quickSentenceHighlightScript(
        at point: CGPoint,
        utf16Range: Range<Int>,
        requestToken: String,
        palette: ReaderSelectionVisualPalette = .light,
        vertical: Bool? = nil,
        effect: ReaderTapEffectRequest? = nil
    ) -> String {
        let x = String(
            format: "%.3f",
            locale: Locale(identifier: "en_US_POSIX"),
            point.x
        )
        let y = String(
            format: "%.3f",
            locale: Locale(identifier: "en_US_POSIX"),
            point.y
        )
        // 3.0.0 SPEC 9.4: a tapped sentence spreads from the finger; a word does not.
        let effectCall = effect.map {
            """
            jerreaderTapEffect(overlay, shapes.outline.rings, rects, {
              x: \(x), y: \(y), characters: \($0.characters), vertical: shapes.vertical,
              fill: \(javaScriptString(palette.fillCSS)), stroke: \(javaScriptString(palette.strokeCSS)),
              reduced: \($0.reduced)
            });
            """
        } ?? ""
        return """
        (() => {
          \(quickSentenceDOMHelpers)
          \(effect == nil ? "" : ReaderTapEffect.script)
          const hit = jerreaderReaderTextHit(\(x), \(y));
          if (!hit) return null;
          const start = jerreaderReaderBoundary(hit.nodes, \(utf16Range.lowerBound));
          const end = jerreaderReaderBoundary(hit.nodes, \(utf16Range.upperBound));
          if (!start || !end) return null;

          const range = document.createRange();
          range.setStart(start.node, start.offset);
          range.setEnd(end.node, end.offset);
          const baseRanges = jerreaderReaderBaseSubRanges(range);
          const shapes = jerreaderReaderSelectionShapes(
            baseRanges,
            \(javaScriptOptionalBool(vertical))
          );
          const rects = shapes.tiles;
          if (!rects.length) return null;

          globalThis.CSS?.highlights?.delete('jerreader-reader-quick-sentence');
          document.getElementById('jerreader-reader-quick-sentence-highlight')?.remove();
          document.getElementById(
            'jerreader-reader-quick-sentence-speech-highlight'
          )?.remove();
          document.getElementById('jerreader-reader-quick-sentence-style')?.remove();
          globalThis.__jerreaderReaderQuickSentenceSelection = {
            requestToken: '\(requestToken)',
            nodes: hit.nodes,
            lowerBound: \(utf16Range.lowerBound),
            upperBound: \(utf16Range.upperBound),
            vertical: shapes.vertical
          };

          // CSS custom highlights are deliberately not used here: WebKit
          // skips painting them on text inside <ruby>, which is exactly the
          // text this reader must highlight. The overlay uses absolute
          // document coordinates because a fixed child can be displaced by
          // EPUB column paging. Keep the established ruby-aware geometry and
          // change painting only: since 2.5.0 the sentence is one rounded
          // outline per block (jerreaderSelectionOutline) with a light fill
          // and a restrained stroke round its outer edge only, instead of a
          // marker per line.
          const overlay = document.createElement('div');
          overlay.id = 'jerreader-reader-quick-sentence-highlight';
          overlay.dataset.jerreaderReaderRequest = '\(requestToken)';
          overlay.setAttribute('aria-hidden', 'true');
          overlay.style.cssText =
            'position:absolute;left:0;top:0;width:0;height:0;' +
            'pointer-events:none;z-index:2147483646;';
          (document.body || document.documentElement).appendChild(overlay);

          // Position the markers against the overlay's *measured* origin
          // rather than `window.scrollX/scrollY`. Those two only describe the
          // containing block in an ordinary horizontal-tb, ltr document; in
          // `vertical-rl` — every Japanese book read in its original layout —
          // they do not, so every marker landed off-screen and tapping a
          // sentence produced no visible highlight at all while the
          // translation itself was correct. Measuring is writing-mode,
          // direction and pagination agnostic.
          //
          // The paint is `!important` on purpose. ReadiumCSS forces
          // `background-color: transparent !important` on every element in
          // the sepia and night themes and whenever a page colour is set
          // (cool grey, any custom background), sizes every svg like an
          // image and blends it with multiply in sepia. A plain inline
          // declaration loses to those rules; only an inline `!important`
          // outranks an `!important` stylesheet rule, so the painter
          // (ReaderSelectionTileScript.paintSource) writes every one so.
          const origin = overlay.getBoundingClientRect();
          // The tiles stay with the overlay, relative to it, for the UI-test
          // diagnostics, which count one per selected line.
          overlay.dataset.jerreaderReaderTiles = JSON.stringify(
            rects.slice(0, 160).map((rect) => [
              rect.left - origin.left, rect.top - origin.top, rect.width, rect.height
            ])
          );
          const paint = \(outlinePaintJS(fill: palette.fillCSS, stroke: palette.strokeCSS));
          if (!jerreaderPaintSelectionOutline(overlay, shapes.outline.rings, paint)) {
            // Never leave a sentence unmarked: outline the tiles instead.
            jerreaderPaintSelectionOutline(
              overlay,
              jerreaderSelectionOutline(rects, [], shapes.vertical, {}).rings,
              paint
            );
          }
          \(effectCall)

          // The translation card must avoid the whole visible translation
          // target, not only the line nearest to the tap. This is especially
          // important in paragraph mode, where a nearest-line anchor would
          // cover the remaining selected lines.
          const left = Math.min(...rects.map((rect) => rect.left));
          const top = Math.min(...rects.map((rect) => rect.top));
          const right = Math.max(...rects.map((rect) => rect.right));
          const bottom = Math.max(...rects.map((rect) => rect.bottom));
          return jerreaderReaderRectJSON({
            left,
            top,
            width: right - left,
            height: bottom - top
          });
        })()
        """
    }

    static func quickSentenceSpeechHighlightScript(
        _ highlight: ReaderSpeechHighlight?,
        matching requestToken: String,
        sequence: Int,
        palette: ReaderSelectionVisualPalette = .light
    ) -> String {
        let lowerBound = highlight.map {
            String(
                format: "%.8f",
                locale: Locale(identifier: "en_US_POSIX"),
                $0.lowerBound
            )
        } ?? "null"
        let upperBound = highlight.map {
            String(
                format: "%.8f",
                locale: Locale(identifier: "en_US_POSIX"),
                $0.upperBound
            )
        } ?? "null"
        let requestTokenJSON = javaScriptString(requestToken)

        return """
        (() => {
          \(quickSentenceDOMHelpers)
          const incomingSequence = \(sequence);
          const previousSequence = Number(
            globalThis.__jerreaderReaderQuickSentenceSpeechSequence ?? -1
          );
          if (incomingSequence < previousSequence) return false;
          globalThis.__jerreaderReaderQuickSentenceSpeechSequence = incomingSequence;

          const state = globalThis.__jerreaderReaderQuickSentenceSelection;
          const selectionOverlay = document.getElementById(
            'jerreader-reader-quick-sentence-highlight'
          );
          const spokenOverlayID =
            'jerreader-reader-quick-sentence-speech-highlight';
          const requestToken = \(requestTokenJSON);
          if (
            !state ||
            state.requestToken !== requestToken ||
            selectionOverlay?.dataset.jerreaderReaderRequest !== requestToken
          ) {
            return false;
          }

          document.getElementById(spokenOverlayID)?.remove();
          const normalizedLower = \(lowerBound);
          const normalizedUpper = \(upperBound);
          if (normalizedLower === null || normalizedUpper === null) {
            return true;
          }

          const selectionLength = Math.max(
            0,
            state.upperBound - state.lowerBound
          );
          if (!selectionLength) return false;
          const spokenStart = Math.min(
            state.upperBound,
            Math.max(
              state.lowerBound,
              state.lowerBound +
                Math.floor(selectionLength * normalizedLower)
            )
          );
          let spokenEnd = Math.min(
            state.upperBound,
            Math.max(
              spokenStart,
              state.lowerBound +
                Math.ceil(selectionLength * normalizedUpper)
            )
          );
          if (spokenEnd <= spokenStart) {
            spokenEnd = Math.min(state.upperBound, spokenStart + 1);
          }
          if (spokenEnd <= spokenStart) return false;

          const start = jerreaderReaderBoundary(state.nodes, spokenStart);
          const end = jerreaderReaderBoundary(state.nodes, spokenEnd);
          if (!start || !end) return false;
          const range = document.createRange();
          range.setStart(start.node, start.offset);
          range.setEnd(end.node, end.offset);
          // The spoken span stays a strip per line: a slice of the sentence's
          // tiles, laid out along the same axis as the sentence.
          const rects = jerreaderReaderSelectionRects(
            jerreaderReaderBaseSubRanges(range),
            state.vertical === true
          );
          if (!rects.length) return false;

          const overlay = document.createElement('div');
          overlay.id = spokenOverlayID;
          overlay.dataset.jerreaderReaderRequest = requestToken;
          overlay.setAttribute('aria-hidden', 'true');
          overlay.style.cssText =
            'position:absolute;left:0;top:0;width:0;height:0;' +
            'pointer-events:none;z-index:2147483647;opacity:0.52;';
          (document.body || document.documentElement).appendChild(overlay);

          // Same measured origin as the sentence overlay; see the comment
          // there for why `window.scrollX/scrollY` cannot be used.
          const origin = overlay.getBoundingClientRect();
          rects.slice(0, 80).forEach((rect) => {
            const marker = document.createElement('span');
            marker.style.cssText =
              'position:absolute;pointer-events:none;border-radius:3px;' +
              '\(markerPaintCSS(fill: palette.spokenFillCSS, stroke: nil))' +
              `left:${rect.left - origin.left}px;` +
              `top:${rect.top - origin.top}px;` +
              `width:${rect.width}px;height:${rect.height}px;`;
            overlay.appendChild(marker);
          });
          return true;
        })()
        """
    }

    static func clearQuickSentenceHighlightScript(
        matching requestToken: String?
    ) -> String {
        let predicate = requestToken.map {
            """
            overlay?.dataset.jerreaderReaderRequest === '\($0)' ||
              state?.requestToken === '\($0)'
            """
        } ?? "true"
        return """
        (() => {
          const style = document.getElementById('jerreader-reader-quick-sentence-style');
          const overlay = document.getElementById('jerreader-reader-quick-sentence-highlight');
          const spokenOverlay = document.getElementById(
            'jerreader-reader-quick-sentence-speech-highlight'
          );
          const state = globalThis.__jerreaderReaderQuickSentenceSelection;
          if (\(predicate)) {
            globalThis.__jerreaderTapEffectStop?.();
            globalThis.CSS?.highlights?.delete('jerreader-reader-quick-sentence');
            overlay?.remove();
            spokenOverlay?.remove();
            style?.remove();
            delete globalThis.__jerreaderReaderQuickSentenceSelection;
          }
          return true;
        })()
        """
    }

    /// Removes ruby annotation text from the selectable DOM text flow
    /// entirely. Each `rt`'s reading is moved into a `data-jerreader-rt` attribute
    /// and rendered through a `::before` pseudo-element, which WebKit lays out
    /// identically but can never include in a Range: annotation text stops
    /// existing as text nodes, so a long press over furigana snaps to the
    /// nearest real text — the kanji base — and the native highlight, drag
    /// handles and copied text all operate on base text by construction.
    ///
    /// Scope: this script only ever runs inside the EPUB reader, and the
    /// annotation detachment additionally requires Japanese content — the
    /// book's metadata language, the document's `lang`/`xml:lang`, or kana
    /// inside the annotations themselves. Other publications keep the plain
    /// CSS policy and an untouched DOM.
    ///
    /// The policy itself has no touch or selectionchange listeners: native
    /// ranges and handles stay owned by Readium/WebKit. The one exception it
    /// installs is the long-press word guard (`longPressWordGuardScript`),
    /// which only watches and puts right the word a long press selects.
    /// Supplies the horizontal writing mode that Readium alone cannot deliver.
    ///
    /// Readium switches between the `cjk-vertical` and `cjk-horizontal` Readium
    /// CSS variants, but only the vertical variant ever declares `writing-mode`
    /// — the horizontal variant contains no such rule at all. Selecting it
    /// therefore only *stops enforcing* vertical text; it never enforces
    /// horizontal text. A publication that pins its own writing mode (the
    /// common EBPAJ pattern `.vrtl { -webkit-writing-mode: vertical-rl }` on
    /// `<html class="vrtl">`) consequently stays vertical no matter which
    /// preference is submitted or how often the resource is reloaded. This
    /// policy provides the missing declaration.
    ///
    /// In `publication` mode nothing is declared, so the book's own layout and
    /// Readium's vertical variant stay in charge.
    /// - Parameter authoritative: `true` when the host is applying the mode it
    ///   currently wants (and should record it for documents that load later);
    ///   `false` for the document-start injection, whose baked value goes stale
    ///   as soon as the user switches and must defer to the recorded one.
    static func writingModePolicyScript(
        forcesHorizontal: Bool,
        authoritative: Bool = false
    ) -> String {
        let mode = forcesHorizontal ? "horizontal" : "publication"
        let isAuthoritative = authoritative ? "true" : "false"
        return #"""
        (() => {
          let mode = '\#(mode)';
          const authoritative = \#(isAuthoritative);
          try {
            if (authoritative) {
              globalThis.localStorage?.setItem('jerreaderReaderWritingMode', mode);
            } else {
              const stored = globalThis.localStorage?.getItem(
                'jerreaderReaderWritingMode'
              );
              if (stored === 'horizontal' || stored === 'publication') {
                mode = stored;
              }
            }
          } catch (_) {}
          if (globalThis.__jerreaderReaderWritingModePolicy === mode) return mode;

          const styleID = 'jerreader-reader-writing-mode-policy';
          let style = document.getElementById(styleID);
          if (!style) {
            style = document.createElement('style');
            style.id = styleID;
          }

          // `-epub-` and `-ms-` aliases are emitted next to the standard
          // property because Japanese publications still ship them, and a
          // publisher rule that only sets an alias must lose to this one.
          const horizontal =
            '-ms-writing-mode:lr-tb !important;' +
            '-epub-writing-mode:horizontal-tb !important;' +
            '-webkit-writing-mode:horizontal-tb !important;' +
            'writing-mode:horizontal-tb !important;';
          style.textContent = mode === 'horizontal'
            ? ':root,body{' + horizontal +
              '-webkit-text-orientation:mixed !important;' +
              'text-orientation:mixed !important;}' +
              '*{-webkit-writing-mode:horizontal-tb !important;' +
              'writing-mode:horizontal-tb !important;}'
            : '';

          const attachStyle = () => {
            if (style.isConnected) return true;
            const root = document.head || document.documentElement;
            if (!root) return false;
            root.appendChild(style);
            return true;
          };

          // A declaration in the style attribute outranks every author
          // stylesheet rule, including a publisher's own `!important`. Applying
          // it to the elements that actually carry the publication's writing
          // mode is what makes the switch deterministic instead of a
          // specificity race against arbitrary publisher CSS.
          const pin = (element) => {
            if (!element?.style) return;
            if (!element.hasAttribute('data-jerreader-writing-mode')) {
              element.dataset.jerreaderOriginalWritingMode =
                element.style.getPropertyValue('writing-mode');
              element.dataset.jerreaderOriginalWritingModePriority =
                element.style.getPropertyPriority('writing-mode');
              element.dataset.jerreaderOriginalWebkitWritingMode =
                element.style.getPropertyValue('-webkit-writing-mode');
              element.dataset.jerreaderOriginalWebkitWritingModePriority =
                element.style.getPropertyPriority('-webkit-writing-mode');
            }
            element.style.setProperty(
              'writing-mode', 'horizontal-tb', 'important'
            );
            element.style.setProperty(
              '-webkit-writing-mode', 'horizontal-tb', 'important'
            );
            element.dataset.jerreaderWritingMode = 'horizontal';
          };

          const unpin = (element) => {
            if (!element?.style) return;
            if (!element.hasAttribute('data-jerreader-writing-mode')) return;
            const writingMode = element.dataset.jerreaderOriginalWritingMode || '';
            const writingPriority =
              element.dataset.jerreaderOriginalWritingModePriority || '';
            const webkitWritingMode =
              element.dataset.jerreaderOriginalWebkitWritingMode || '';
            const webkitPriority =
              element.dataset.jerreaderOriginalWebkitWritingModePriority || '';
            if (writingMode) {
              element.style.setProperty(
                'writing-mode', writingMode, writingPriority
              );
            } else {
              element.style.removeProperty('writing-mode');
            }
            if (webkitWritingMode) {
              element.style.setProperty(
                '-webkit-writing-mode', webkitWritingMode, webkitPriority
              );
            } else {
              element.style.removeProperty('-webkit-writing-mode');
            }
            delete element.dataset.jerreaderWritingMode;
            delete element.dataset.jerreaderOriginalWritingMode;
            delete element.dataset.jerreaderOriginalWritingModePriority;
            delete element.dataset.jerreaderOriginalWebkitWritingMode;
            delete element.dataset.jerreaderOriginalWebkitWritingModePriority;
          };

          // The `*` rule above already outranks every ordinary publisher
          // declaration. Only a publisher's own `!important` can still win,
          // and only on the elements its selector matches — which may be any
          // element, not just one carrying a class or inline style. Detecting
          // whether such a rule exists at all is far cheaper than resolving
          // the computed style of every element, so the expensive sweep runs
          // only for the rare books that need it.
          const verticalValue = /vertical|tb-/i;
          const hasImportantVerticalRule = () => {
            const scan = (rules) => {
              for (const rule of rules) {
                const declaration = rule.style;
                if (declaration) {
                  const isImportant =
                    declaration.getPropertyPriority('writing-mode') ===
                      'important' ||
                    declaration.getPropertyPriority('-webkit-writing-mode') ===
                      'important';
                  if (isImportant && verticalValue.test(
                    declaration.getPropertyValue('writing-mode') +
                      declaration.getPropertyValue('-webkit-writing-mode')
                  )) {
                    return true;
                  }
                }
                // @media and @supports wrap their own rule lists.
                if (rule.cssRules && scan(rule.cssRules)) return true;
              }
              return false;
            };

            for (const sheet of Array.from(document.styleSheets)) {
              if (sheet.ownerNode === style) continue;
              try {
                if (sheet.cssRules && scan(sheet.cssRules)) return true;
              } catch (_) {
                // An unreadable stylesheet cannot be cleared, so assume the
                // worst and let the sweep decide from the computed styles.
                return true;
              }
            }
            return document.querySelector('[style*="writing-mode"]') !== null;
          };

          // The marker attribute is what makes the reverse switch exact.
          const sweep = () => {
            if (mode !== 'horizontal') {
              document
                .querySelectorAll('[data-jerreader-writing-mode]')
                .forEach(unpin);
              return;
            }
            if (!hasImportantVerticalRule()) return;
            const candidates = document.querySelectorAll('*');
            const limit = Math.min(candidates.length, 20000);
            for (let index = 0; index < limit; index += 1) {
              const element = candidates[index];
              const writingMode =
                getComputedStyle(element).writingMode || '';
              if (verticalValue.test(writingMode)) {
                pin(element);
              }
            }
          };

          const apply = () => {
            attachStyle();
            if (mode === 'horizontal') {
              pin(document.documentElement);
              pin(document.body);
            } else {
              unpin(document.documentElement);
              unpin(document.body);
            }
            sweep();
          };

          apply();
          // At document-start there is no <body> yet. Re-running once the
          // document is parsed covers the body and any wrapper element.
          if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', apply, { once: true });
          }
          globalThis.__jerreaderReaderWritingModePolicy = mode;
          return mode;
        })()
        """#
    }

    /// Installs the long-press word guard (see the comment at its top). iOS
    /// only: Android's WebView takes the word that starts at the caret, not
    /// the one that ends there, and a selection changed from script there
    /// loses WebView's handles and its 翻译/查词 menu, so Android keeps
    /// WebView's own pick. The selection policy script installs the guard in
    /// every content document.
    static let longPressWordGuardScript = #"""
    // jerreaderInstallLongPressWordGuard()
    //   Installs, once per document, the check that a long press selects the
    //   word under the finger, and returns it: { correct(x, y) }.
    //
    // WebKit chooses the word for a long press from the caret nearest the
    // finger, and on a word boundary it takes the word that ends there.
    // Japanese runs its words together, so a press on the first half of a
    // word's first character selected the word before it. The guard looks at
    // the first selection a long press makes. When that selection touches the
    // character under the finger without holding it, the word holding the
    // character is selected instead, by WebKit's own word rules
    // (Selection.modify). When it holds the character but stops at a ruby
    // inside a word those rules keep whole (each kanji of the word with its
    // own reading, and the press on the second half of one of them), it grows
    // to that word. A press in a ruby's blank room, between its kanji or
    // beside them under a longer reading, counts as the ruby's nearest kanji
    // (as on Android). While the finger stays down, and as it lifts, WebKit
    // can make the same pick again; each such pick is put right too. Every
    // other selection, including one made or adjusted with the handles, is
    // left alone.
    function jerreaderInstallLongPressWordGuard() {
      if (globalThis.__jerreaderLongPressWordGuard) {
        return globalThis.__jerreaderLongPressWordGuard;
      }
      // CSS px a held finger may drift; ms a touch lasts before it is a long
      // press; ms after lifting, and after touching down, within which the
      // selection of that press may arrive; ms a corrected press may stay down,
      // and how many of WebKit's later picks are put right; CSS px around a
      // selection edge where a touch may be a handle grab.
      const DRIFT = 10;
      const HOLD = 350;
      const AFTER_LIFT = 800;
      const AFTER_DOWN = 3000;
      const STAY_DOWN = 10000;
      const REPICKS = 20;
      const HANDLE_REACH = 24;

      const root = () => document.body || document.documentElement;
      const isBaseText = (node) => !!node && node.nodeType === Node.TEXT_NODE &&
        !!node.data && !node.parentElement?.closest('rt,rp');
      const isVertical = (node) => {
        const element = node?.nodeType === Node.ELEMENT_NODE ? node : node?.parentElement;
        if (!element) return false;
        const style = getComputedStyle(element);
        const mode = (style.writingMode || style.webkitWritingMode || '').toString();
        return /^(vertical|sideways|tb)/i.test(mode);
      };
      const baseTextWalker = (scope) => document.createTreeWalker(scope, NodeFilter.SHOW_TEXT, {
        acceptNode: (node) => isBaseText(node) ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_REJECT
      });

      // A glyph is one character of base text; a surrogate pair stays whole.
      const glyph = (node, offset) => {
        let start = Math.max(0, Math.min(offset, node.data.length - 1));
        const unit = node.data.charCodeAt(start);
        if (unit >= 0xDC00 && unit <= 0xDFFF && start > 0) start -= 1;
        const lead = node.data.charCodeAt(start);
        const end = lead >= 0xD800 && lead <= 0xDBFF && start + 1 < node.data.length
          ? start + 2
          : start + 1;
        return { node, start, end, text: node.data.slice(start, end) };
      };
      const glyphAfter = (node, offset) => {
        if (offset < node.data.length) return glyph(node, offset);
        const walker = baseTextWalker(root());
        walker.currentNode = node;
        const next = walker.nextNode();
        return next ? glyph(next, 0) : null;
      };
      const glyphBefore = (node, offset) => {
        if (offset > 0) return glyph(node, offset - 1);
        const walker = baseTextWalker(root());
        walker.currentNode = node;
        const previous = walker.previousNode();
        return previous ? glyph(previous, previous.data.length - 1) : null;
      };
      // Along the line the point is on the glyph. Across it the band is one
      // glyph wider on each side, so a press on the furigana over (or, in
      // vertical text, beside) a kanji counts as that kanji.
      const under = (candidate, x, y, vertical) => {
        const range = document.createRange();
        range.setStart(candidate.node, candidate.start);
        range.setEnd(candidate.node, candidate.end);
        return Array.from(range.getClientRects()).some((rect) => {
          if (!(rect.width > 0.5 && rect.height > 0.5)) return false;
          return vertical
            ? y >= rect.top - 0.5 && y <= rect.bottom + 0.5 &&
              x >= rect.left - rect.width && x <= rect.right + rect.width
            : x >= rect.left - 0.5 && x <= rect.right + 0.5 &&
              y >= rect.top - rect.height && y <= rect.bottom + rect.height;
        });
      };
      const caretAt = (x, y) => {
        if (document.caretRangeFromPoint) return document.caretRangeFromPoint(x, y);
        const position = document.caretPositionFromPoint?.(x, y);
        if (!position) return null;
        const range = document.createRange();
        range.setStart(position.offsetNode, position.offset);
        return range;
      };
      // Inside a ruby but on none of its kanji (between two of them, or in
      // the room a reading longer than its kanji leaves beside them, the part
      // of that reading over the room included), a press counts as the ruby's
      // nearest kanji on that line, within one glyph along it; the earlier one
      // on a tie. Android moves such a press onto that kanji
      // (ReaderLongPressAim). Readings take no pointer events here, so a
      // press on one hits what lies beneath it. In that room WebKit hits the
      // ruby's block, not the ruby, with the caret in or at the reading;
      // Chromium can put the caret at the edge of the text beside the ruby.
      const rubyGlyphNear = (x, y, caret) => {
        const hit = document.elementFromPoint(x, y);
        if (!hit) return null;
        const rubies = [];
        const consider = (item) => {
          const ruby = item?.nodeType === Node.ELEMENT_NODE ? item.closest('ruby') : null;
          if (ruby && !rubies.includes(ruby)) rubies.push(ruby);
        };
        consider(hit);
        const node = caret?.startContainer;
        if (node?.nodeType === Node.TEXT_NODE) {
          consider(node.parentElement);
          if (caret.startOffset === 0) consider(node.previousSibling);
          if (caret.startOffset >= node.data.length) consider(node.nextSibling);
        } else if (node) {
          consider(node);
          consider(node.childNodes[caret.startOffset - 1]);
          consider(node.childNodes[caret.startOffset]);
        }
        // WebKit in iOS 26 hits the paragraph there, with the caret at the
        // document itself, so neither names the ruby: take a ruby of the hit
        // block whose box holds the point (across the line, one line wider
        // on each side, so the reading over the room counts too).
        if (!rubies.length && hit.querySelectorAll) {
          for (const ruby of Array.from(hit.querySelectorAll('ruby')).slice(0, 400)) {
            const vertical = isVertical(ruby);
            const holds = Array.from(ruby.getClientRects()).some((rect) =>
              rect.width > 0.5 && rect.height > 0.5 && (vertical
                ? y >= rect.top - 0.5 && y <= rect.bottom + 0.5 &&
                  x >= rect.left - rect.width && x <= rect.right + rect.width
                : x >= rect.left - 0.5 && x <= rect.right + 0.5 &&
                  y >= rect.top - rect.height && y <= rect.bottom + rect.height));
            if (holds) consider(ruby);
          }
        }
        rubies.sort((a, b) => a.compareDocumentPosition(b) & Node.DOCUMENT_POSITION_FOLLOWING ? -1 : 1);
        let nearest = null;
        for (const ruby of rubies) {
          const vertical = isVertical(ruby);
          const along = vertical ? y : x;
          const walker = baseTextWalker(ruby);
          while (walker.nextNode()) {
            const text = walker.currentNode;
            for (let offset = 0; offset < text.data.length;) {
              const candidate = glyph(text, offset);
              offset = candidate.end;
              if (/^\s+$/.test(candidate.text)) continue;
              const range = document.createRange();
              range.setStart(text, candidate.start);
              range.setEnd(text, candidate.end);
              for (const rect of Array.from(range.getClientRects())) {
                if (!(rect.width > 0.5 && rect.height > 0.5)) continue;
                const onLine = vertical
                  ? x >= rect.left - rect.width && x <= rect.right + rect.width
                  : y >= rect.top - rect.height && y <= rect.bottom + rect.height;
                if (!onLine) continue;
                const from = vertical ? rect.top : rect.left;
                const size = vertical ? rect.height : rect.width;
                const distance = Math.max(from - along, along - from - size, 0);
                if (distance > size) continue;
                if (!nearest || distance < nearest.distance - 0.5) nearest = { candidate, distance };
              }
            }
          }
        }
        return nearest ? nearest.candidate : null;
      };
      const glyphAt = (x, y) => {
        const caret = caretAt(x, y);
        const node = caret?.startContainer;
        if (isBaseText(node)) {
          const vertical = isVertical(node);
          const found = [glyphAfter(node, caret.startOffset), glyphBefore(node, caret.startOffset)]
            .find((candidate) => candidate && under(candidate, x, y, vertical));
          if (found) return found;
        }
        return rubyGlyphNear(x, y, caret);
      };
      const isWordGlyph = (candidate) => Array.from(candidate.text)
        .every((character) => /[\p{L}\p{N}\p{M}]/u.test(character));

      const baseTextIn = (range) => {
        const common = range.commonAncestorContainer;
        const scope = common.nodeType === Node.TEXT_NODE ? common.parentNode : common;
        if (!scope) return '';
        let text = '';
        const walker = baseTextWalker(scope);
        while (walker.nextNode()) {
          const node = walker.currentNode;
          let intersects = false;
          try { intersects = range.intersectsNode(node); } catch (_) {}
          if (!intersects) continue;
          const start = node === range.startContainer ? range.startOffset : 0;
          const end = node === range.endContainer ? range.endOffset : node.data.length;
          if (end > start) text += node.data.slice(start, end);
        }
        return text;
      };
      // Where a selection lies against a glyph: 'holds' it, 'touches' it (ends
      // right before it or starts right after it, with no base text between),
      // lies 'apart' from it, or is 'other' (cuts through it).
      const relation = (range, candidate) => {
        let atStart;
        let atEnd;
        try {
          atStart = range.comparePoint(candidate.node, candidate.start);
          atEnd = range.comparePoint(candidate.node, candidate.end);
        } catch (_) {
          return 'other';
        }
        if (atStart === 0 && atEnd === 0) return 'holds';
        const gap = document.createRange();
        if (atEnd === 1 && atStart >= 0) {
          gap.setStart(range.endContainer, range.endOffset);
          gap.setEnd(candidate.node, candidate.start);
        } else if (atStart === -1 && atEnd <= 0) {
          gap.setStart(candidate.node, candidate.end);
          gap.setEnd(range.startContainer, range.startOffset);
        } else {
          return 'other';
        }
        return baseTextIn(gap) ? 'apart' : 'touches';
      };
      // Whether two ranges select the same text: no base text lies between
      // their starts, nor between their ends.
      const textBetween = (aNode, aOffset, bNode, bOffset) => {
        try {
          const gap = document.createRange();
          gap.setStart(aNode, aOffset);
          gap.collapse(true);
          if (gap.comparePoint(bNode, bOffset) < 0) {
            gap.setStart(bNode, bOffset);
          } else {
            gap.setEnd(bNode, bOffset);
          }
          return baseTextIn(gap);
        } catch (_) {
          return '?';
        }
      };
      const sameText = (a, b) =>
        !textBetween(a.startContainer, a.startOffset, b.startContainer, b.startOffset) &&
        !textBetween(a.endContainer, a.endOffset, b.endContainer, b.endOffset);
      const selectWordHolding = (selection, candidate) => {
        const original = selection.getRangeAt(0).cloneRange();
        try {
          selection.collapse(candidate.node, candidate.end);
          selection.modify('move', 'backward', 'word');
          selection.modify('extend', 'forward', 'word');
          if (selection.rangeCount && !selection.isCollapsed &&
              relation(selection.getRangeAt(0), candidate) === 'holds') {
            return true;
          }
        } catch (_) {}
        selection.removeAllRanges();
        selection.addRange(original);
        return false;
      };
      // The base-text glyphs right before and right after a boundary point.
      const glyphsAround = (node, offset) => {
        if (node?.nodeType === Node.TEXT_NODE) {
          return isBaseText(node)
            ? [glyphBefore(node, offset), glyphAfter(node, offset)]
            : [null, null];
        }
        if (!node?.childNodes) return [null, null];
        const walker = baseTextWalker(root());
        const deepestLast = (item) => {
          let last = item;
          while (last.lastChild) last = last.lastChild;
          return last;
        };
        const previous = node.childNodes[offset - 1];
        const next = node.childNodes[offset];
        let before = previous ? deepestLast(previous) : node;
        if (!(previous && isBaseText(before))) {
          walker.currentNode = before;
          before = walker.previousNode();
        }
        let after = next || deepestLast(node);
        if (!(next && isBaseText(after))) {
          walker.currentNode = after;
          after = walker.nextNode();
        }
        return [
          before ? glyph(before, before.data.length - 1) : null,
          after ? glyph(after, 0) : null
        ];
      };
      // WebKit's own pick can stop at a ruby inside a word that its word rules
      // keep whole: where each kanji of a word has its own reading, a press on
      // the second half of one picked that kanji alone, while a press on its
      // first half was put right to the whole word. A pick that holds the
      // pressed character may be such a pick when a word character lies right
      // beyond one of its ends, with a ruby on either side of that end.
      const inRuby = (candidate) => !!candidate.node.parentElement?.closest('ruby');
      const mayStopInsideRubyWord = (range) => {
        try {
          return [
            glyphsAround(range.endContainer, range.endOffset),
            glyphsAround(range.startContainer, range.startOffset).reverse()
          ].some(([inside, beyond]) => !!inside && !!beyond &&
            isWordGlyph(inside) && isWordGlyph(beyond) && (inRuby(inside) || inRuby(beyond)));
        } catch (_) {
          return false;
        }
      };
      // Grows the selection to the word holding the candidate when that word
      // holds the whole selection and more; otherwise leaves it as it was.
      const growToWordHolding = (selection, candidate) => {
        const pick = selection.getRangeAt(0).cloneRange();
        if (!selectWordHolding(selection, candidate)) return false;
        const word = selection.getRangeAt(0);
        let grows = false;
        try {
          const startHeld = word.compareBoundaryPoints(Range.START_TO_START, pick) <= 0 ||
            !textBetween(pick.startContainer, pick.startOffset, word.startContainer, word.startOffset);
          const endHeld = word.compareBoundaryPoints(Range.END_TO_END, pick) >= 0 ||
            !textBetween(pick.endContainer, pick.endOffset, word.endContainer, word.endOffset);
          grows = startHeld && endHeld && !sameText(word, pick);
        } catch (_) {}
        if (grows) return true;
        selection.removeAllRanges();
        selection.addRange(pick);
        return false;
      };
      // 'moved' when the word under (x, y) replaced the selection, 'kept' when
      // the selection stays, 'none' when there is no selection.
      const correct = (x, y) => {
        const selection = globalThis.getSelection?.();
        if (!selection || !selection.rangeCount || selection.isCollapsed ||
            typeof selection.modify !== 'function') {
          return 'none';
        }
        const pressed = glyphAt(x, y);
        if (!pressed || !isWordGlyph(pressed)) return 'kept';
        const range = selection.getRangeAt(0);
        const where = relation(range, pressed);
        if (where === 'touches') return selectWordHolding(selection, pressed) ? 'moved' : 'kept';
        if (where === 'holds' && mayStopInsideRubyWord(range)) {
          return growToWordHolding(selection, pressed) ? 'moved' : 'kept';
        }
        return 'kept';
      };

      const nearSelectionEdge = (x, y) => {
        const selection = globalThis.getSelection?.();
        if (!selection || !selection.rangeCount || selection.isCollapsed) return false;
        const rects = Array.from(selection.getRangeAt(0).getClientRects())
          .filter((rect) => rect.width > 0.5 && rect.height > 0.5);
        if (!rects.length) return false;
        const vertical = isVertical(selection.anchorNode);
        const near = (rect, atStart) => vertical
          ? x >= rect.left - HANDLE_REACH && x <= rect.right + HANDLE_REACH &&
            Math.abs(y - (atStart ? rect.top : rect.bottom)) <= HANDLE_REACH
          : y >= rect.top - HANDLE_REACH && y <= rect.bottom + HANDLE_REACH &&
            Math.abs(x - (atStart ? rect.left : rect.right)) <= HANDLE_REACH;
        return near(rects[0], true) || near(rects[rects.length - 1], false);
      };
      // The engine may cancel the pointer once its long press takes over, with
      // the finger still down, so a cancel is not a lift.
      let press = null;
      const listen = { capture: true, passive: true };
      const isFinger = (event) => event.pointerType === 'touch' && event.isPrimary;
      document.addEventListener('pointerdown', (event) => {
        if (!isFinger(event)) return;
        press = {
          x: event.clientX,
          y: event.clientY,
          down: performance.now(),
          lifted: null,
          done: false,
          fixed: null,
          repicks: 0,
          onHandle: nearSelectionEdge(event.clientX, event.clientY)
        };
      }, listen);
      document.addEventListener('pointermove', (event) => {
        if (!press || !isFinger(event) || press.lifted !== null) return;
        if (Math.hypot(event.clientX - press.x, event.clientY - press.y) > DRIFT) press = null;
      }, listen);
      document.addEventListener('pointerup', (event) => {
        if (press && isFinger(event) && press.lifted === null) press.lifted = performance.now();
      }, listen);
      // The first selection after a press is WebKit's pick for it. When that
      // pick was put right, a later pick of the same word, while the finger is
      // down or as it lifts, is put right the same way.
      document.addEventListener('selectionchange', () => {
        const current = press;
        if (!current || current.done) return;
        const selection = globalThis.getSelection?.();
        if (!selection || !selection.rangeCount || selection.isCollapsed) return;
        const time = performance.now();
        const open = current.lifted === null
          ? time - current.down <= (current.fixed ? STAY_DOWN : AFTER_DOWN)
          : time - current.lifted <= AFTER_LIFT;
        if (!open) {
          current.done = true;
          return;
        }
        const range = selection.getRangeAt(0);
        if (current.fixed) {
          if (current.repicks >= REPICKS || !sameText(range, current.fixed.wrong)) return;
          current.repicks += 1;
          const right = current.fixed.right;
          selection.setBaseAndExtent(
            right.startContainer, right.startOffset, right.endContainer, right.endOffset
          );
          return;
        }
        current.done = true;
        const held = (current.lifted === null ? time : current.lifted) - current.down;
        if (current.onHandle || held < HOLD) return;
        const wrong = range.cloneRange();
        if (correct(current.x, current.y) !== 'moved') return;
        current.done = false;
        current.repicks = 0;
        current.fixed = { wrong, right: selection.getRangeAt(0).cloneRange() };
      });
      const guard = { correct };
      globalThis.__jerreaderLongPressWordGuard = guard;
      return guard;
    }
    """#

    static func selectionPolicyScript(detachRubyAnnotations: Bool) -> String {
        let bookFlag = detachRubyAnnotations ? "true" : "false"
        return #"""
        (() => {
          const styleID = 'jerreader-reader-selection-policy-v3';
          let style = document.getElementById(styleID);
          if (!style) {
            style = document.createElement('style');
            style.id = styleID;
          }
          style.textContent =
            'rt, rp {' +
            '-webkit-user-select:none !important;' +
            'user-select:none !important;' +
            'pointer-events:none !important;' +
            '}' +
            'rt[data-jerreader-rt]::before {' +
            'content: attr(data-jerreader-rt);' +
            '}';

          const attachStyle = () => {
            if (style.isConnected) return true;
            const root = document.head || document.documentElement;
            if (!root) return false;
            root.appendChild(style);
            return true;
          };

          const bookPrefersDetachment = \#(bookFlag);
          const kanaPattern = /[ぁ-ゟ゠-ヿ]/;
          const documentPrefersDetachment = () => {
            const lang = (
              document.documentElement?.getAttribute('lang') ||
              document.documentElement?.getAttribute('xml:lang') ||
              ''
            ).toLowerCase();
            if (lang.startsWith('ja') || lang.startsWith('jpn')) return true;
            return Array.from(document.querySelectorAll('rt')).some(
              (annotation) =>
                kanaPattern.test(annotation.textContent || '') ||
                kanaPattern.test(annotation.dataset.jerreaderRt || '')
            );
          };

          // Moves an annotation's text into its data attribute. Appending to
          // any previously captured value keeps a reading intact even if its
          // text nodes arrive in separate mutation batches.
          const detachAnnotationText = (annotation) => {
            const key = annotation.localName === 'rp' ? 'jerreaderRp' : 'jerreaderRt';
            if (!annotation.firstChild) {
              if (annotation.dataset[key] == null) annotation.dataset[key] = '';
              return;
            }
            const incoming = (annotation.textContent || '')
              .replace(/\s+/gu, ' ')
              .trim();
            const existing = annotation.dataset[key] || '';
            annotation.dataset[key] = existing + incoming;
            while (annotation.firstChild) {
              annotation.removeChild(annotation.firstChild);
            }
          };

          const sweep = (root) => {
            if (!root || root.nodeType !== Node.ELEMENT_NODE) return;
            if (root.matches?.('rt,rp')) detachAnnotationText(root);
            root.querySelectorAll?.('rt,rp').forEach(detachAnnotationText);
          };

          // The sweep waits for the parsed document: processing a half-parsed
          // rt could capture only the first chunk of its reading, and the
          // Japanese-content check needs the annotations present. Until then
          // the rt still holds real text, which renders identically, and the
          // style above already keeps it unselectable.
          const ready = () => {
            attachStyle();
            if (!(bookPrefersDetachment || documentPrefersDetachment())) {
              return;
            }
            sweep(document.documentElement);
            if (!globalThis.__jerreaderReaderAnnotationObserver) {
              const observer = new MutationObserver((mutations) => {
                for (const mutation of mutations) {
                  const target = mutation.target;
                  const host = target.nodeType === Node.ELEMENT_NODE
                    ? target
                    : target.parentElement;
                  const annotation = host?.closest?.('rt,rp');
                  if (annotation) {
                    detachAnnotationText(annotation);
                    continue;
                  }
                  mutation.addedNodes.forEach((node) => sweep(node));
                }
              });
              observer.observe(document, { childList: true, subtree: true });
              globalThis.__jerreaderReaderAnnotationObserver = observer;
            }
          };

          attachStyle();
          if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', ready, { once: true });
          } else {
            ready();
          }
          globalThis.__jerreaderReaderSelectionBridgeVersion = 3;

          // A long press selects the word under the finger, not the word
          // before it (longPressWordGuardScript).
          \#(longPressWordGuardScript)
          jerreaderInstallLongPressWordGuard();
          return true;
        })()
        """#
    }

    // The tile merge and the outline come first so every script that
    // measures a selection (quick sentence, speech, native selection
    // snapshot) works from the same ruby-aware geometry; the painter draws
    // the outline into the page.
    private static let quickSentenceDOMHelpers = ReaderSelectionTileScript.source + "\n"
        + ReaderSelectionTileScript.paintSource + #"""
    const JERREADER_READER_EXCLUDED_SELECTOR = [
      'rt', 'rp', 'script', 'style', 'noscript', 'svg',
      '[aria-hidden="true"]',
      '.reader-highlight-layer', '.reader-ui',
      '#jerreader-reader-quick-sentence-highlight',
      '#jerreader-reader-quick-sentence-style',
      '#jerreader-reader-selection-policy-v3'
    ].join(',');

    function jerreaderReaderRectJSON(rect) {
      return { x: rect.left, y: rect.top, width: rect.width, height: rect.height };
    }

    function jerreaderReaderUnionRectJSON(rects) {
      if (!rects?.length) return null;
      const left = Math.min(...rects.map((rect) => rect.left));
      const top = Math.min(...rects.map((rect) => rect.top));
      const right = Math.max(...rects.map((rect) => rect.right));
      const bottom = Math.max(...rects.map((rect) => rect.bottom));
      if (![left, top, right, bottom].every(Number.isFinite) ||
          right <= left || bottom <= top) return null;
      return { x: left, y: top, width: right - left, height: bottom - top };
    }

    function jerreaderReaderIsBaseTextNode(node) {
      if (!node || node.nodeType !== Node.TEXT_NODE || !node.data) return false;
      const parent = node.parentElement;
      if (!parent || parent.closest(JERREADER_READER_EXCLUDED_SELECTOR)) return false;
      const style = getComputedStyle(parent);
      return style.display !== 'none' &&
        style.visibility !== 'hidden' &&
        style.opacity !== '0';
    }

    function jerreaderReaderNodeRole(node) {
      if (!node) return 'missing';
      const element = node.nodeType === Node.ELEMENT_NODE
        ? node
        : node.parentElement;
      if (element?.closest?.('rt,rp')) return 'rubyAnnotation';
      if (node.nodeType === Node.TEXT_NODE && jerreaderReaderIsBaseTextNode(node)) {
        return element?.closest?.('ruby') ? 'rubyBase' : 'baseText';
      }
      if (element?.closest?.(JERREADER_READER_EXCLUDED_SELECTOR)) return 'excluded';
      return 'container';
    }

    function jerreaderReaderTextNodes(block) {
      const nodes = [];
      const walker = document.createTreeWalker(block, NodeFilter.SHOW_TEXT, {
        acceptNode(node) {
          return jerreaderReaderIsBaseTextNode(node)
            ? NodeFilter.FILTER_ACCEPT
            : NodeFilter.FILTER_REJECT;
        }
      });
      while (walker.nextNode()) nodes.push(walker.currentNode);
      return nodes;
    }

    function jerreaderReaderBaseSubRanges(range, root = document.body || document.documentElement) {
      if (!range || !root) return [];
      const subRanges = [];
      const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, {
        acceptNode(node) {
          if (!jerreaderReaderIsBaseTextNode(node)) return NodeFilter.FILTER_REJECT;
          try {
            return range.intersectsNode(node)
              ? NodeFilter.FILTER_ACCEPT
              : NodeFilter.FILTER_REJECT;
          } catch (_) {
            return NodeFilter.FILTER_REJECT;
          }
        }
      });

      while (walker.nextNode()) {
        const node = walker.currentNode;
        const subRange = document.createRange();
        subRange.selectNodeContents(node);

        if (range.startContainer === node) {
          subRange.setStart(node, Math.min(range.startOffset, node.data.length));
        }
        if (range.endContainer === node) {
          subRange.setEnd(node, Math.min(range.endOffset, node.data.length));
        }

        // `intersectsNode` above already applies DOM tree order, including
        // element-boundary selections such as selectNodeContents(ruby).
        // Comparing differently rooted boundary-point pairs here reverses the
        // operands in WebKit and can reject every node in a multi-ruby range.
        if (subRange.collapsed) {
          continue;
        }
        subRanges.push(subRange);
      }
      return subRanges;
    }

    function jerreaderReaderRubyRecoveryRanges(selection, range, existingRanges) {
      const annotations = new Set();
      const addAnnotationForNode = (node) => {
        const annotation = jerreaderReaderAnnotationForNode(node);
        if (annotation) annotations.add(annotation);
      };
      addAnnotationForNode(selection?.anchorNode);
      addAnnotationForNode(selection?.focusNode);

      // Some WebKit ruby ranges expose the <ruby> container as both endpoints
      // even though only its <rt> text is selected. Limit this wider scan to
      // the no-base case so an ordinary multi-word selection is never grown.
      if (!annotations.size && !existingRanges.length) {
        document.querySelectorAll('rt,rp').forEach((annotation) => {
          try {
            if (range.intersectsNode(annotation)) annotations.add(annotation);
          } catch (_) {}
        });
      }

      const recovered = [];
      const recoveredNodes = new Set();
      annotations.forEach((annotation) => {
        jerreaderReaderRubyBaseNodes(annotation).forEach((node) => {
          if (!node?.data?.length || recoveredNodes.has(node)) return;
          const alreadyCovered = existingRanges.some((candidate) => {
            try { return candidate.intersectsNode(node); } catch (_) { return false; }
          });
          if (alreadyCovered) return;
          recoveredNodes.add(node);
          const baseRange = document.createRange();
          baseRange.selectNodeContents(node);
          recovered.push(baseRange);
        });
      });
      return recovered;
    }

    function jerreaderReaderOrderedBaseRanges(ranges) {
      return ranges.slice().sort((left, right) => {
        try {
          return left.compareBoundaryPoints(Range.START_TO_START, right);
        } catch (_) {
          return 0;
        }
      });
    }

    function jerreaderReaderBaseSelectionSnapshot(selection, configuredVertical) {
      if (!selection || selection.rangeCount === 0 || selection.isCollapsed) return null;
      const range = selection.getRangeAt(0).cloneRange();
      const nativeBaseRanges = jerreaderReaderBaseSubRanges(range);
      const recoveredRanges = jerreaderReaderRubyRecoveryRanges(
        selection,
        range,
        nativeBaseRanges
      );
      const subRanges = jerreaderReaderOrderedBaseRanges([
        ...nativeBaseRanges,
        ...recoveredRanges
      ]);
      if (!subRanges.length) return null;

      const normalizedText = subRanges
        .map((subRange) => subRange.toString())
        .join('')
        .normalize('NFC');
      if (!normalizedText.trim()) return null;

      const shapes = jerreaderReaderSelectionShapes(subRanges, configuredVertical);
      const rects = shapes.tiles;

      let before = null;
      let after = null;
      const startElement = range.startContainer.nodeType === Node.ELEMENT_NODE
        ? range.startContainer
        : range.startContainer.parentElement;
      const endElement = range.endContainer.nodeType === Node.ELEMENT_NODE
        ? range.endContainer
        : range.endContainer.parentElement;
      const block = jerreaderReaderBlock(startElement);
      if (block && (endElement === block || block.contains(endElement))) {
        const blockNodes = jerreaderReaderTextNodes(block);
        const segmentByNode = new Map();
        subRanges.forEach((subRange) => {
          if (subRange.startContainer === subRange.endContainer &&
              subRange.startContainer.nodeType === Node.TEXT_NODE) {
            segmentByNode.set(subRange.startContainer, {
              start: subRange.startOffset,
              end: subRange.endOffset
            });
          }
        });
        let paragraph = '';
        let selectionStart = null;
        let selectionEnd = null;
        blockNodes.forEach((node) => {
          const segment = segmentByNode.get(node);
          if (segment) {
            if (selectionStart === null) selectionStart = paragraph.length + segment.start;
            selectionEnd = paragraph.length + segment.end;
          }
          paragraph += node.data;
        });
        if (selectionStart !== null && selectionEnd !== null) {
          before = paragraph.slice(0, selectionStart).normalize('NFC');
          after = paragraph.slice(selectionEnd).normalize('NFC');
        }
      }

      return {
        // `Selection.toString()` intentionally hides text styled with
        // user-select:none. Reading the cloned Range instead keeps the
        // diagnostic value useful when WebKit left an annotation endpoint,
        // without mutating the browser-owned selection or its handles.
        rawText: range.toString(),
        normalizedText,
        before,
        after,
        rects,
        rings: shapes.outline.rings,
        vertical: shapes.vertical,
        recoveredFromRuby: recoveredRanges.length > 0
      };
    }

    function jerreaderReaderBlock(element) {
      if (!element) return null;
      const explicit = element.closest(
        'p,li,blockquote,dd,dt,figcaption,td,th,h1,h2,h3,h4,h5,h6,pre'
      );
      if (explicit) return explicit;

      let candidate = element;
      while (candidate && candidate !== document.body && candidate !== document.documentElement) {
        const display = getComputedStyle(candidate).display;
        if (['block', 'list-item', 'table-cell', 'flex', 'grid'].includes(display) &&
            candidate.textContent && candidate.textContent.trim()) {
          return candidate;
        }
        candidate = candidate.parentElement;
      }
      return null;
    }

    function jerreaderReaderCaretRange(x, y) {
      if (document.caretRangeFromPoint) return document.caretRangeFromPoint(x, y);
      if (!document.caretPositionFromPoint) return null;
      const position = document.caretPositionFromPoint(x, y);
      if (!position) return null;
      const range = document.createRange();
      range.setStart(position.offsetNode, position.offset);
      range.collapse(true);
      return range;
    }

    // A caret is an insertion position. The last glyph on a wrapped line
    // and the first glyph on the next line share one such position.
    function jerreaderReaderNearestGlyph(node, offset, x, y) {
      const range = document.createRange();
      let nearest = null;
      let best = Infinity;
      for (let start of [offset, offset - 1]) {
        if (start < 0 || start >= node.length) continue;
        const unit = node.data.charCodeAt(start);
        if (start > 0 && unit >= 0xDC00 && unit <= 0xDFFF &&
            node.data.codePointAt(start - 1) > 0xFFFF) start--;
        range.setStart(node, start);
        range.setEnd(node, start + (node.data.codePointAt(start) > 0xFFFF ? 2 : 1));
        for (const rect of range.getClientRects()) {
          if (rect.width <= 0.5 || rect.height <= 0.5) continue;
          const dx = Math.max(rect.left - x, 0, x - rect.right);
          const dy = Math.max(rect.top - y, 0, y - rect.bottom);
          const distance = dx * dx + dy * dy;
          if (distance < best) {
            best = distance;
            nearest = { rect, start };
          }
        }
      }
      return best <= 784 ? nearest : null;
    }

    function jerreaderReaderAnnotationForNode(node) {
      const element = node?.nodeType === Node.ELEMENT_NODE
        ? node
        : node?.parentElement;
      return element?.closest?.('rt,rp') || null;
    }

    function jerreaderReaderNormalizedRubyText(text) {
      return (text || '').replace(/\s+/gu, '');
    }

    function jerreaderReaderRubyAnnotationAtPoint(x, y, selectedText) {
      const selected = jerreaderReaderNormalizedRubyText(selectedText);
      let best = null;
      let bestDistance = Number.POSITIVE_INFINITY;
      document.querySelectorAll('rt,rp').forEach((candidate) => {
        const annotation = jerreaderReaderNormalizedRubyText(candidate.textContent);
        if (selected &&
            !annotation.includes(selected) &&
            !selected.includes(annotation)) {
          return;
        }
        Array.from(candidate.getClientRects()).forEach((rect) => {
          if (!rect.width || !rect.height ||
              rect.right < 0 || rect.bottom < 0 ||
              rect.left > window.innerWidth || rect.top > window.innerHeight) {
            return;
          }
          const dx = Math.max(rect.left - x, 0, x - rect.right);
          const dy = Math.max(rect.top - y, 0, y - rect.bottom);
          const distance = dx * dx + dy * dy;
          const allowedDistance = selected ? 1600 : 16;
          if (distance <= allowedDistance && distance < bestDistance) {
            bestDistance = distance;
            best = candidate;
          }
        });
      });
      return best;
    }

    function jerreaderReaderRubyBaseNodes(annotation) {
      const ruby = annotation?.closest?.('ruby');
      if (!ruby) return [];
      const directChild = Array.from(ruby.childNodes).find(
        (child) => child === annotation || child.contains?.(annotation)
      );
      const children = Array.from(ruby.childNodes);
      const annotationIndex = children.indexOf(directChild);
      let segmentStart = 0;
      for (let index = annotationIndex - 1; index >= 0; index -= 1) {
        const child = children[index];
        const element = child.nodeType === Node.ELEMENT_NODE ? child : null;
        if (element?.matches?.('rt,rp') || element?.querySelector?.('rt,rp')) {
          segmentStart = index + 1;
          break;
        }
      }
      const roots = annotationIndex > 0
        ? children.slice(segmentStart, annotationIndex)
        : children;
      const nodes = [];
      roots.forEach((root) => {
        if (root.nodeType === Node.TEXT_NODE) {
          if (root.data?.trim()) nodes.push(root);
          return;
        }
        const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, {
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
      return nodes.length ? nodes : jerreaderReaderTextNodes(ruby);
    }

    function jerreaderReaderRubyBase(
      caretNode,
      x,
      y,
      preferNativeSelection,
      selectedText
    ) {
      let annotation = null;
      if (preferNativeSelection) {
        const selection = globalThis.getSelection?.();
        const selectedNodes = [selection?.anchorNode, selection?.focusNode];
        for (const selectedNode of selectedNodes) {
          annotation = jerreaderReaderAnnotationForNode(selectedNode);
          if (annotation) break;
        }
      }

      annotation = annotation || jerreaderReaderRubyAnnotationAtPoint(
        x,
        y,
        selectedText
      );

      const caretElement = caretNode.nodeType === Node.ELEMENT_NODE
        ? caretNode
        : caretNode.parentElement;
      annotation = annotation || caretElement?.closest('rt,rp');
      if (!annotation && typeof document.elementsFromPoint === 'function') {
        for (const element of document.elementsFromPoint(x, y)) {
          annotation = element?.closest?.('rt,rp');
          if (annotation) break;
        }
      }
      let ruby = annotation?.closest('ruby') || caretElement?.closest?.('ruby');
      if (!ruby) return null;

      // With annotation hit-testing disabled, caretRangeFromPoint correctly
      // lands on the visible base glyph. Re-associate that base node with the
      // nearest annotation so the same mapping works whether Readium reported
      // the reading or the kanji.
      annotation = annotation || ruby.querySelector('rt,rp');
      if (!annotation) return null;

      const baseNodes = jerreaderReaderRubyBaseNodes(annotation);
      if (!baseNodes.length) return null;
      const allBaseNodes = jerreaderReaderTextNodes(ruby);
      if (!allBaseNodes.length) return null;
      let bestNode = null;
      let bestDistance = Number.POSITIVE_INFINITY;
      baseNodes.forEach((node) => {
        const range = document.createRange();
        range.selectNodeContents(node);
        Array.from(range.getClientRects()).forEach((rect) => {
          const dx = Math.max(rect.left - x, 0, x - rect.right);
          const dy = Math.max(rect.top - y, 0, y - rect.bottom);
          const distance = dx * dx + dy * dy;
          if (distance < bestDistance) {
            bestDistance = distance;
            bestNode = node;
          }
        });
      });

      const node = bestNode || baseNodes[0];
      return {
        node,
        offset: Math.floor(node.data.length / 2),
        ruby,
        baseNodes,
        allBaseNodes,
        annotationText: annotation.textContent || '',
        rubyText: ruby.textContent || ''
      };
    }

    function jerreaderReaderTextHit(
      x,
      y,
      preferNativeRubySelection = false,
      selectedText = null
    ) {
      if (!Number.isFinite(x) || !Number.isFinite(y) ||
          x < 0 || y < 0 || x > window.innerWidth || y > window.innerHeight) {
        return null;
      }
      const caret = jerreaderReaderCaretRange(x, y);
      if (!caret) return null;
      const rubyResolution = jerreaderReaderRubyBase(
        caret.startContainer,
        x,
        y,
        preferNativeRubySelection,
        selectedText
      );
      const caretNode = rubyResolution?.node || caret.startContainer;
      const caretOffset = rubyResolution?.offset ?? caret.startOffset;
      const element = caretNode.nodeType === Node.ELEMENT_NODE
        ? caretNode
        : caretNode.parentElement;
      // Text outside every block (a span, or bare text, right in body) still
      // reads as its own element, as on Android. The 50000-character cap
      // below keeps a whole-body fallback bounded.
      const block = jerreaderReaderBlock(element) ||
        (element && element !== document.documentElement ? element : null);
      if (!block) return null;

      const nodes = jerreaderReaderTextNodes(block);
      if (!nodes.length) return null;
      let paragraph = '';
      let offset = 0;
      let foundCaret = false;
      let rubyBaseStart = -1;
      let rubyBaseEnd = -1;
      nodes.forEach((node) => {
        if (rubyResolution?.allBaseNodes.includes(node)) {
          if (rubyBaseStart < 0) rubyBaseStart = paragraph.length;
          rubyBaseEnd = paragraph.length + node.data.length;
        }
        if (!foundCaret && node === caretNode) {
          offset = paragraph.length + Math.min(caretOffset, node.data.length);
          foundCaret = true;
        }
        paragraph += node.data;
      });
      if (!foundCaret || !paragraph.trim() || paragraph.length > 50000) return null;

      if (caretNode.nodeType !== Node.TEXT_NODE || !caretNode.data) return null;
      const glyph = jerreaderReaderNearestGlyph(caretNode, caretOffset, x, y);
      if (!glyph) return null;
      const probeRect = glyph.rect;
      if (!rubyResolution) offset += glyph.start - caretOffset;

      const rubyBase = rubyBaseStart >= 0 && rubyBaseEnd > rubyBaseStart
        ? paragraph.slice(rubyBaseStart, rubyBaseEnd)
        : null;
      return {
        block,
        nodes,
        paragraph,
        offset,
        probeRect,
        rubyBase,
        rubyAnnotation: rubyResolution?.annotationText || null,
        rubyText: rubyResolution?.rubyText || null,
        rubyBaseStart: rubyBase ? rubyBaseStart : null,
        rubyBaseEnd: rubyBase ? rubyBaseEnd : null
      };
    }

    function jerreaderReaderBoundary(nodes, requestedOffset) {
      const offset = Math.max(0, requestedOffset);
      let consumed = 0;
      for (const node of nodes) {
        const next = consumed + node.data.length;
        if (offset <= next) {
          return { node, offset: Math.min(offset - consumed, node.data.length) };
        }
        consumed = next;
      }
      const last = nodes[nodes.length - 1];
      return last ? { node: last, offset: last.data.length } : null;
    }

    function jerreaderReaderViewportRectFilter(rect) {
      return rect.width > 0.5 && rect.height > 0.5 &&
        rect.right > 0 && rect.bottom > 0 &&
        rect.left < window.innerWidth && rect.top < window.innerHeight;
    }

    // Finds the rt annotation paired with a base text node inside interleaved
    // mono ruby (base, rt, base, rt, ...): the first rt sibling that follows
    // the node's top-level child within the ruby element.
    function jerreaderReaderPairedAnnotation(node) {
      const parent = node?.nodeType === Node.TEXT_NODE ? node.parentElement : node;
      const ruby = parent?.closest?.('ruby');
      if (!ruby) return null;
      let top = node;
      while (top && top.parentNode && top.parentNode !== ruby) {
        top = top.parentNode;
      }
      let sibling = top?.nextSibling;
      while (sibling) {
        if (sibling.nodeType === Node.ELEMENT_NODE) {
          if (sibling.matches('rt')) return sibling;
          if (!sibling.matches('rp')) break;
        } else if (sibling.nodeType === Node.TEXT_NODE && sibling.data?.trim()) {
          break;
        }
        sibling = sibling.nextSibling;
      }
      return ruby.querySelector('rt');
    }

    // Vertical writing lays lines out top to bottom; the tile merge needs to
    // know which axis runs along the line. `writing-mode` is inherited, so the
    // first selected text node's element answers for the selection.
    function jerreaderReaderIsVerticalText(node) {
      const element = node?.nodeType === Node.ELEMENT_NODE ? node : node?.parentElement;
      if (!element) return false;
      const style = getComputedStyle(element);
      const mode = style.writingMode || style.webkitWritingMode || '';
      return /^(vertical|sideways|tb)/i.test(mode);
    }

    // The axis a selection's lines run along. A vertical layout the reader
    // configured (`configured` true) always wins: some WebKit builds report
    // a book's `-epub-writing-mode` as horizontal-tb. Otherwise the page
    // says, as on Android (jerreaderSelectionIsVertical).
    function jerreaderReaderSelectionVertical(subRanges, configured) {
      if (configured === true) return true;
      return jerreaderReaderIsVerticalText(subRanges[0]?.startContainer);
    }

    // Selection geometry, one tile per line run. The base-text boxes are
    // measured together with the paired ruby annotation of every selected
    // ruby base: the reading is not selectable text, but the visible
    // highlight must cover the whole ruby unit so a selected kanji never
    // looks "skipped" under its furigana. Each annotation box joins the tile
    // of the kanji it sits over (ReaderSelectionTileScript, rules and cases in
    // shared/parity/selection_tiles.json), so kanji and kana read as one
    // region, with no gap and no second outline between them. When only part
    // of the annotated base is selected, the reading is clipped to the
    // selected kanji.
    function jerreaderReaderSelectionRects(subRanges, configuredVertical) {
      const measured = jerreaderReaderSelectionMeasure(subRanges);
      return jerreaderSelectionTiles(
        measured.base,
        measured.annotations,
        jerreaderReaderSelectionVertical(subRanges, configuredVertical)
      );
    }

    // Both shapes of a selection from one measurement (2.5.0): `tiles` as
    // jerreaderReaderSelectionRects returns them (the card is placed clear of
    // them, the spoken span is cut from them, the UI-test diagnostics count
    // them) and `outline`, what is painted: jerreaderSelectionOutline of the
    // same boxes, one rounded block with each reading sticking out over its
    // kanji and the stroke round its outer edge only (rules and cases in
    // shared/parity/selection_outline.json). Only boxes on screen are
    // measured, so a sentence cut by a page break is outlined on this page
    // alone and needs no page options.
    function jerreaderReaderSelectionShapes(subRanges, configuredVertical) {
      const measured = jerreaderReaderSelectionMeasure(subRanges);
      const vertical = jerreaderReaderSelectionVertical(subRanges, configuredVertical);
      return {
        vertical,
        tiles: jerreaderSelectionTiles(measured.base, measured.annotations, vertical),
        outline: jerreaderSelectionOutline(measured.base, measured.annotations, vertical, {})
      };
    }

    // The base-text boxes of the selection on screen and the readings that
    // go with them, as jerreaderSelectionTiles and jerreaderSelectionOutline
    // take them: { base, annotations }.
    function jerreaderReaderSelectionMeasure(subRanges) {
      const base = [];
      const groups = new Map();
      subRanges.forEach((subRange) => {
        const indices = [];
        Array.from(subRange.getClientRects()).forEach((rect) => {
          if (!jerreaderReaderViewportRectFilter(rect)) return;
          indices.push(base.length);
          base.push(rect);
        });
        const node = subRange.startContainer;
        const text = node?.nodeType === Node.TEXT_NODE ? (node.data || '') : '';
        if (!text.trim()) return;
        const annotation = jerreaderReaderPairedAnnotation(node);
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
        if (subRange.startOffset > leading ||
            subRange.endOffset < text.length - trailing) {
          group.partial = true;
        }
      });
      const annotations = [];
      groups.forEach((group, annotation) => {
        const pairedBase = jerreaderReaderRubyBaseNodes(annotation).filter(
          (node) => jerreaderReaderPairedAnnotation(node) === annotation
        );
        annotations.push({
          base: group.base,
          rects: Array.from(annotation.getClientRects())
            .filter(jerreaderReaderViewportRectFilter),
          fullySelected: !group.partial &&
            pairedBase.every((node) => group.nodes.has(node))
        });
      });
      return { base, annotations };
    }
    """#
}

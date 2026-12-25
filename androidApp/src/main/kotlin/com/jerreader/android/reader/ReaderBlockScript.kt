package com.jerreader.android.reader

/**
 * The paragraph a tap or a selection belongs to, found as iOS finds it
 * (`jerreaderReaderBlock` in EPUBReaderScripts.swift): the closest p, li and
 * the like, else the nearest ancestor laid out as a block that has text.
 *
 * 2.1.0: a quick tap used to fall back to the element under the finger, so in
 * a book that sets its paragraphs as div a tap on a kanji under a reading (its
 * ruby or rb) or on emphasised text took only that element's text, often one
 * word, and opened a word lookup instead of translating the sentence.
 */
internal object ReaderBlockScript {
    /** Defines `readerBlockOf(element)`; null when no block lies below the body. */
    val FUNCTION = """
        const readerBlockOf = (element) => {
          if (!element) return null;
          const explicit = element.closest('p,li,blockquote,dd,dt,figcaption,td,th,h1,h2,h3,h4,h5,h6,pre');
          if (explicit) return explicit;
          for (let candidate = element;
               candidate && candidate !== document.body && candidate !== document.documentElement;
               candidate = candidate.parentElement) {
            const display = getComputedStyle(candidate).display;
            if (['block', 'list-item', 'table-cell', 'flex', 'grid'].includes(display) &&
                candidate.textContent && candidate.textContent.trim()) return candidate;
          }
          return null;
        };
    """.trimIndent()

    // Readium exposes TXT single line breaks as BR. Keep the contiguous
    // text run containing the caret, including inline markup and ruby bases.
    // Use this same list to compute the offset and to paint the result.
    val RUN = """
        const readerTextRun = (root, anchor) => {
          const nodes = [];
          let found = false;
          const boundary = () => {
            if (found) return true;
            nodes.length = 0;
            return false;
          };
          const visit = parent => {
            for (let node = parent.firstChild; node; node = node.nextSibling) {
              if (node.nodeType === Node.TEXT_NODE) {
                nodes.push(node);
                if (node === anchor) found = true;
              } else if (node.nodeType === Node.ELEMENT_NODE) {
                if (node.matches('rt,rp,script,style,noscript')) continue;
                if (node.matches('br,hr') || readerBlockOf(node) === node) {
                  if (boundary()) return true;
                } else if (visit(node)) return true;
              }
            }
            return false;
          };
          visit(root);
          return found ? nodes : [];
        };
    """.trimIndent()
}

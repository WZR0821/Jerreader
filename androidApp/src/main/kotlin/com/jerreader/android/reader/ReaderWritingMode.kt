package com.jerreader.android.reader

import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.ReadingProgression
import org.readium.r2.shared.util.Try
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.resource.Resource
import org.readium.r2.shared.util.resource.TransformingResource

/**
 * The forced writing mode of an EPUB (2.10.0, SPEC 2.1).
 *
 * Until 2.9.0 a vertical Japanese book set to 横排 was first laid out
 * vertically and only turned horizontal once a stylesheet was pushed into the
 * page after the locator moved; a page that was not loaded yet, or a chapter
 * Readium had preloaded next to it, never got the stylesheet. Now the same
 * stylesheet is written into the `<head>` of every HTML resource while
 * Readium serves it, so the first layout of every page, preloaded ones
 * included, is already in the chosen direction. The EPUB file is never
 * touched: only the bytes handed to the WebView carry the style.
 *
 * [mode] is read each time a resource is served. A change of 排版方向 rebuilds
 * the navigator, whose new pages fetch their resources again.
 */
class ReaderWritingModeInjection {
    /** "horizontal", "vertical", or null for 原书 (no direction override). */
    @Volatile
    var mode: String? = null

    /** For `PublicationOpener.open(onCreatePublication = …)`: wraps every HTML resource. */
    fun transform(url: Url, resource: Resource): Resource {
        if (!isHtml(url.toString())) return resource
        return TransformingResource(resource) { bytes ->
            val normalized = HtmlRootStyleNormalizer.normalize(bytes)
            Try.success(ReaderWritingModeCss.inject(JapaneseSerif.fit(SingleImageCover.fit(VerticalTitlePage.fit(normalized))), mode))
        }
    }

    companion object {
        fun isHtml(url: String): Boolean {
            val path = url.substringBefore('#').substringBefore('?').lowercase()
            return path.endsWith(".xhtml") || path.endsWith(".html") || path.endsWith(".htm")
        }
    }
}

// Android WebView may use the sans fallback for CJK under generic serif.
// Keep Readium in charge of font selection. Override only its explicit
// generic serif choice, never a publisher font, and never the book file.
// Readium may quote "serif" as a literal family in the inline custom
// property. A quoted generic name falls back to WebView's default sans.
internal object JapaneseSerif {
    // Readium also writes the user preference directly to the root element.
    // At page load and when preferences change, use the CSSOM value: a
    // serialized style selector is not reliable with a quoted generic.
    // Only the live document changes. A publisher font or another user
    // choice must remain exactly as supplied.
    val normalizePreference = """
        const fontKey = '--USER__fontFamily';
        const family = root.style.getPropertyValue(fontKey).trim().toLowerCase();
        if ((family === '"serif"' || family === "'serif'") &&
            (document.getElementById('jerreader-mincho') || /[ぁ-ヿ]/.test(body.textContent.slice(0, 32768)))) {
          root.style.setProperty(fontKey, 'JerreaderMincho, serif', root.style.getPropertyPriority(fontKey));
        }
    """.trimIndent()

    private val style = """
        <style id="jerreader-mincho">
        @font-face {font-family:JerreaderMincho;src:local("Noto Serif CJK JP"),local("NotoSerifCJKjp-Regular");
        unicode-range:U+3000-30FF,U+31F0-31FF,U+3400-9FFF,U+F900-FAFF,U+FF00-FFEF}
        :root[style*='--USER__fontFamily: "serif"'],:root[style*='--USER__fontFamily:"serif"'],
        :root[style*="--USER__fontFamily: 'serif'"],:root[style*="--USER__fontFamily:'serif'"],
        :root[style*="--USER__fontFamily: serif"],:root[style*="--USER__fontFamily:serif"] {
          --USER__fontFamily:JerreaderMincho,serif !important
        }
        </style>
    """.trimIndent().toByteArray(Charsets.US_ASCII)

    fun fit(html: ByteArray): ByteArray {
        // A converted TXT has undetermined language. Kana in the text
        // distinguishes it from an untagged Chinese publication.
        val prefix = String(html, 0, minOf(32768, html.size), Charsets.UTF_8)
        if ("jerreader-mincho" in prefix || prefix.none { it in 'ぁ'..'ヿ' }) return html
        return HtmlRootStyleNormalizer.insertStyle(html, style)
    }
}

/**
 * A converted title leaf may put a vertical table inside a horizontal
 * wrapper. Its percentage height can consume the page even though the
 * wrapper starts below Readium's top inset. Reserve space at both ends
 * in the served stylesheet, without changing the text or the book.
 */
internal object VerticalTitlePage {
    private val leaf = Regex(
        """<body\b[^>]*>\s*<div\b[^>]*\bkindle_outer\b[^>]*>\s*<div\b[^>]*\bkindle_inner\b[^>]*>\s*""" +
            """<table\b[^>]*\bmiddle\b[^>]*>\s*<tr\b[^>]*>\s*<td\b[^>]*>\s*(?:<br\b[^>]*/?>\s*)?""" +
            """<div\b[^>]*\btitle\b[^>]*>[^<]+</div>\s*<div\b[^>]*\bcreator\b[^>]*>[^<]+</div>\s*""" +
            """</td>\s*</tr>\s*</table>\s*</div>\s*</div>\s*</body>"""
    )
    private val rule = """
        <style id="jerreader-title-fit" type="text/css">
        html:root body > div.kindle_outer > div.kindle_inner {
            max-height: 78vh !important;
        }
        </style>
    """.trimIndent().toByteArray(Charsets.US_ASCII)

    fun fit(source: ByteArray): ByteArray {
        if (source.size > 16 * 1024) return source
        val html = String(source, Charsets.ISO_8859_1)
        if ("kindle_inner" !in html || "jerreader-title-fit" in html || !leaf.containsMatchIn(html)) return source
        return HtmlRootStyleNormalizer.insertStyle(source, rule)
    }
}

/**
 * Fit only a publisher-marked single-image cover, before Readium adds its own
 * viewport, styles and nodes. The container never calls this for fixed-layout
 * publications. A vertical page can otherwise size a 100% SVG from the page
 * height, clipping the left of the image. No publication bytes are written.
 */
internal object SingleImageCover {
    private val calibre = Regex("""<meta\s+name=["']calibre:cover["']\s+content=["']true["']\s*/?>""", RegexOption.IGNORE_CASE)
    private val coverType = Regex("""\sepub:type=["']cover["']""", RegexOption.IGNORE_CASE)
    private val imageOnly = Regex(
        """<body\b([^<>]*)>\s*<div\b[^<>]*>\s*<svg\b([^<>]*)>\s*<image\s+[^<>]*/>\s*</svg>\s*</div>\s*</body>""",
        RegexOption.IGNORE_CASE
    )
    private val viewBox = Regex("""\sviewBox=["']\s*0\s+0\s+([0-9.]+)\s+([0-9.]+)\s*["']""")

    fun fit(source: ByteArray): ByteArray {
        if (source.size > 16 * 1024) return source
        val html = String(source, Charsets.ISO_8859_1)
        if (!html.contains("viewBox") || html.contains("jerreader-cover-fit") ||
            html.contains("<!--") || html.contains("<script", ignoreCase = true)) return source
        val body = imageOnly.find(html) ?: return source
        if (!coverType.containsMatchIn(body.groupValues[1]) && !calibre.containsMatchIn(html)) return source
        val box = viewBox.find(body.groupValues[2]) ?: return source
        val width = box.groupValues[1].toDoubleOrNull() ?: return source
        val height = box.groupValues[2].toDoubleOrNull() ?: return source
        val ratio = width / height
        if (ratio !in 0.1..10.0) return source
        val rule = """
            <style id="jerreader-cover-fit" type="text/css">
            html:root body > div > svg {
                margin: auto !important;
                width: min(90vw, ${ratio * 90}vh) !important;
                height: min(90vh, ${90 / ratio}vw) !important;
                max-width: none !important; max-height: none !important; display: block !important;
            }
            </style>
        """.trimIndent()
        return HtmlRootStyleNormalizer.insertStyle(source, rule.toByteArray(Charsets.US_ASCII))
    }
}

object ReaderWritingModeCss {
    const val STYLE_ID = "jerreader-writing-mode"

    /** The stylesheet for a forced direction; empty for 原书. */
    fun css(mode: String?): String = when (mode) {
        "horizontal" ->
            "html:root,body,* { writing-mode: horizontal-tb !important;" +
                " -webkit-writing-mode: horizontal-tb !important;" +
                " -epub-writing-mode: horizontal-tb !important;" +
                " text-orientation: mixed !important; }"
        "vertical" ->
            "html:root,body { writing-mode: vertical-rl !important;" +
                " -webkit-writing-mode: vertical-rl !important;" +
                " -epub-writing-mode: vertical-rl !important; }"
        else -> ""
    }

    /** Whether a computed `writing-mode` is the one [mode] asks for; 原书 accepts anything. */
    fun matches(mode: String?, computed: String): Boolean {
        val value = computed.trim().trim('"').lowercase()
        return when (mode) {
            "horizontal" -> value == "horizontal-tb"
            "vertical" -> value == "vertical-rl" || value == "vertical-lr"
            else -> true
        }
    }

    fun isVertical(computed: String): Boolean {
        val value = computed.trim().trim('"').lowercase()
        return value == "vertical-rl" || value == "vertical-lr" || value.startsWith("sideways")
    }

    /**
     * Puts `<style id="jerreader-writing-mode">` right after the opening
     * `<head …>` tag (after `<html …>` when there is no head, in front of
     * everything when there is neither). Works on the raw bytes: the tags
     * and the stylesheet are ASCII, so any ASCII-compatible encoding (UTF-8,
     * Shift_JIS, EUC-JP) keeps its text intact. A document in another
     * encoding, which has no ASCII `<head`, is returned unchanged.
     */
    fun inject(html: ByteArray, mode: String?): ByteArray {
        val css = css(mode)
        if (css.isEmpty()) return html
        val style = "<style id=\"$STYLE_ID\">$css</style>".toByteArray(Charsets.US_ASCII)
        if (html.size >= 2 && ((html[0] == (-1).toByte() && html[1] == (-2).toByte()) ||
                (html[0] == (-2).toByte() && html[1] == (-1).toByte()))) {
            val charset = if (html[0] == (-1).toByte()) Charsets.UTF_16LE else Charsets.UTF_16BE
            val decoded = String(html, 2, html.size - 2, charset).toByteArray()
            val result = HtmlRootStyleNormalizer.insertStyle(decoded, style)
            if (result === decoded) return html
            return html.copyOf(2) + result.decodeToString().toByteArray(charset)
        }
        return HtmlRootStyleNormalizer.insertStyle(html, style)
    }

    internal fun insertionOffset(html: ByteArray): Int? = HtmlRootStyleNormalizer.styleOffset(html)

    /**
     * Applies the stylesheet to a page that is already loaded and returns the
     * body's computed writing mode, or "loading" while there is no body yet.
     * Used when a page finishes loading and to converge after a change.
     */
    fun enforceScript(mode: String?): String {
        val encoded = org.json.JSONObject.quote(css(mode))
        return """
            (() => {
              const id = '$STYLE_ID';
              const css = $encoded;
              const root = document.documentElement;
              if (!root) return 'loading';
              let style = document.getElementById(id);
              if (!css) {
                if (style) style.remove();
              } else if (!style || style.textContent !== css) {
                if (style) style.remove();
                style = document.createElement('style');
                style.id = id;
                style.textContent = css;
                (document.head || root).appendChild(style);
              }
              const body = document.body;
              if (!body) return 'loading';
              ${JapaneseSerif.normalizePreference}
              return getComputedStyle(body).writingMode || '';
            })()
        """.trimIndent()
    }
}

/** How an EPUB lays itself out (`ReaderPublicationLayout` on iOS). */
enum class ReaderPublicationLayout {
    HORIZONTAL_LTR, HORIZONTAL_RTL, VERTICAL_LTR, VERTICAL_RTL;

    val verticalText: Boolean get() = this == VERTICAL_LTR || this == VERTICAL_RTL
    val rightToLeft: Boolean get() = this == HORIZONTAL_RTL || this == VERTICAL_RTL
}

/**
 * Decides once, when the book opens, whether it is vertical by itself: the
 * same rules as iOS's `JapanesePublicationLayoutDetector` (a `writing-mode`
 * in the book's stylesheets or pages, else Japanese with right-to-left page
 * progression in the OPF). Until 2.9.0 Android probed the DOM after the
 * page loaded, so the card placement treated 原书 as horizontal until then.
 */
object ReaderPublicationLayoutDetector {
    private const val MAXIMUM_SCANNED_RESOURCES = 24
    private const val MAXIMUM_BYTES_PER_RESOURCE = 256L * 1024L
    private val stripOwnStyle = Regex(
        "<style id=\"${ReaderWritingModeCss.STYLE_ID}\">.*?</style>",
        RegexOption.DOT_MATCHES_ALL
    )

    suspend fun detect(publication: Publication): ReaderPublicationLayout {
        val links = publication.manifest.resources.filter {
            it.mediaType?.isHtml == true || it.href.toString().lowercase().substringBefore('?').endsWith(".css")
        } + publication.readingOrder.filter { it.mediaType?.isHtml != false }
        val samples = mutableListOf<String>()
        for (link in links.take(MAXIMUM_SCANNED_RESOURCES)) {
            val resource = publication.get(link) ?: continue
            val bytes = try {
                resource.read(0L until MAXIMUM_BYTES_PER_RESOURCE).getOrNull()
            } finally {
                resource.close()
            }
            if (bytes == null || bytes.isEmpty()) continue
            samples += String(bytes, Charsets.UTF_8)
        }
        return detect(
            markupSamples = samples,
            languages = publication.metadata.languages,
            metadataRightToLeft = publication.metadata.readingProgression == ReadingProgression.RTL
        )
    }

    fun detect(
        markupSamples: List<String>,
        languages: List<String>,
        metadataRightToLeft: Boolean
    ): ReaderPublicationLayout {
        val combined = markupSamples.joinToString("\n") { it.replace(stripOwnStyle, "") }
        if (containsWritingMode("vertical-rl|tb-rl", combined)) return ReaderPublicationLayout.VERTICAL_RTL
        if (containsWritingMode("vertical-lr|tb-lr", combined)) return ReaderPublicationLayout.VERTICAL_LTR
        val japanese = languages.any {
            val language = it.lowercase()
            language.startsWith("ja") || language.startsWith("jpn")
        }
        if (japanese && metadataRightToLeft) return ReaderPublicationLayout.VERTICAL_RTL
        return if (metadataRightToLeft) ReaderPublicationLayout.HORIZONTAL_RTL else ReaderPublicationLayout.HORIZONTAL_LTR
    }

    private fun containsWritingMode(values: String, markup: String): Boolean =
        Regex("(?i)(?:-epub-|-webkit-)?writing-mode\\s*:\\s*(?:$values)\\b").containsMatchIn(markup)
}

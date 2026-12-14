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
            Try.success(ReaderWritingModeCss.inject(HtmlRootStyleNormalizer.normalize(bytes), mode))
        }
    }

    companion object {
        fun isHtml(url: String): Boolean {
            val path = url.substringBefore('#').substringBefore('?').lowercase()
            return path.endsWith(".xhtml") || path.endsWith(".html") || path.endsWith(".htm")
        }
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
        val at = insertionOffset(html) ?: return html
        val out = ByteArray(html.size + style.size)
        System.arraycopy(html, 0, out, 0, at)
        System.arraycopy(style, 0, out, at, style.size)
        System.arraycopy(html, at, out, at + style.size, html.size - at)
        return out
    }

    /** Byte offset just past `<head…>`, else past `<html…>`; null when neither is there. */
    internal fun insertionOffset(html: ByteArray): Int? =
        afterOpeningTag(html, "head") ?: afterOpeningTag(html, "html")

    private fun afterOpeningTag(bytes: ByteArray, name: String): Int? {
        var index = 0
        val limit = bytes.size
        while (index < limit) {
            if (bytes[index] == '<'.code.toByte() && tagNameAt(bytes, index + 1, name)) {
                val next = index + 1 + name.length
                val boundary = if (next < limit) bytes[next].toInt().toChar() else '>'
                if (boundary == '>' || boundary == '/' || boundary.isWhitespace()) {
                    var end = next
                    while (end < limit && bytes[end] != '>'.code.toByte()) end++
                    return if (end < limit) end + 1 else null
                }
            }
            index++
        }
        return null
    }

    private fun tagNameAt(bytes: ByteArray, start: Int, name: String): Boolean {
        if (start + name.length > bytes.size) return false
        for (offset in name.indices) {
            val c = bytes[start + offset].toInt().toChar().lowercaseChar()
            if (c != name[offset]) return false
        }
        return true
    }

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

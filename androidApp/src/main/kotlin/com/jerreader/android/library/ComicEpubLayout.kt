package com.jerreader.android.library

import com.jerreader.android.comic.ComicPageProgress
import org.json.JSONArray
import org.json.JSONObject

/**
 * The rules for turning an EPUB's spine documents into comic pages (2.2.2),
 * the same as iOS `ComicEPUBInspector`. Pure Kotlin, so the JVM tests run
 * them; `ComicEpubInspector` feeds them what Readium reads.
 *
 * Telling whether a book suits the comic reader and listing what its pages
 * show are kept apart: every spine document is recorded with each picture
 * it references in document order (every occurrence, a picture shown twice
 * included), whether it has text a reader would see, and layouts a page per
 * picture cannot keep. [Analysis] then answers both questions.
 */
object ComicEpubLayout {
    /** Why a spine document cannot become comic pages as it is, in the order messages name them. */
    enum class Issue(val explanation: String) {
        UNREADABLE_DOCUMENT("页面文件无法读取"),
        VISIBLE_TEXT("有文字正文"),
        SVG_LAYOUT("用 SVG 裁切或拼接画面"),
        POSITIONED_LAYOUT("用 CSS 定位、浮动、表格或背景图拼版"),
        UNSUPPORTED_MEDIA("含视频、画布或嵌入内容"),
        MISSING_IMAGE("引用的图片在文件里找不到"),
        UNSUPPORTED_IMAGE_TYPE("图片格式无法转成漫画页")
    }

    enum class Purpose {
        /** A normal import asking whether the EPUB is one whole picture a page; stops at the first document that is not. */
        AUTOMATIC_DETECTION,

        /** The reader chose 漫画; stops at the first document with an issue. */
        EXPLICIT_COMIC
    }

    data class MarkupAnalysis(
        /** `src` / `href` of every `<img>` and SVG `<image>`, in document order. */
        val imageSources: List<String>,
        val visibleTextLength: Int,
        val issues: Set<Issue>
    )

    data class ImageReference(
        val source: String,
        /** The resolved resource, as a string; null when it cannot be resolved. */
        val key: String?,
        /** The page file's extension; null for a picture a comic cannot hold. */
        val fileExtension: String?,
        /** Whether the EPUB holds the resource. */
        val exists: Boolean
    )

    data class Document(
        /** The document's place in the reading order, from 0. */
        val spineIndex: Int,
        val name: String,
        val images: List<ImageReference>,
        val visibleTextLength: Int,
        /** In [Issue] order. */
        val issues: List<Issue>
    ) {
        val isSingleWholeImage: Boolean get() = issues.isEmpty() && images.size == 1
    }

    data class Page(
        val spineIndex: Int,
        /** The picture's place among its document's pictures, from 0. */
        val order: Int,
        val key: String,
        val fileExtension: String
    )

    data class Analysis(val documents: List<Document>, val isComplete: Boolean) {
        /** Every spine document shows exactly one whole picture and nothing else: a normal import reads it as a comic. */
        val isAutomaticComic: Boolean
            get() = isComplete && documents.isNotEmpty() && documents.all { it.isSingleWholeImage }

        /**
         * One page per picture occurrence, in reading order. Throws
         * [LibraryImportException.ComicLayoutUnsupported] for the first
         * document with an issue and [LibraryImportException.NotImageComic]
         * when nothing is left.
         */
        fun comicPages(): List<Page> {
            documents.firstOrNull { it.issues.isNotEmpty() }?.let { failing ->
                throw LibraryImportException.ComicLayoutUnsupported(
                    documentNumber = failing.spineIndex + 1,
                    documentName = failing.name,
                    issue = failing.issues.first()
                )
            }
            val pages = documents.flatMap { document ->
                document.images.mapIndexed { order, image ->
                    val key = image.key ?: throw LibraryImportException.InvalidComic
                    val extension = image.fileExtension ?: throw LibraryImportException.InvalidComic
                    Page(document.spineIndex, order, key, extension)
                }
            }
            if (pages.isEmpty()) throw LibraryImportException.NotImageComic
            return pages
        }
    }

    fun document(spineIndex: Int, name: String, images: List<ImageReference>, markup: MarkupAnalysis): Document {
        val issues = markup.issues.toMutableSet()
        if (images.any { !it.exists }) issues += Issue.MISSING_IMAGE
        if (images.any { it.exists && it.fileExtension == null }) issues += Issue.UNSUPPORTED_IMAGE_TYPE
        return Document(
            spineIndex = spineIndex,
            name = name,
            images = images,
            visibleTextLength = markup.visibleTextLength,
            issues = Issue.entries.filter { it in issues }
        )
    }

    fun stopsAfter(document: Document, purpose: Purpose): Boolean = when (purpose) {
        Purpose.AUTOMATIC_DETECTION -> !document.isSingleWholeImage
        Purpose.EXPLICIT_COMIC -> document.issues.isNotEmpty()
    }

    /**
     * The extension a picture gets in the comic archive, from its manifest
     * media type or else its file name; null for one the archive cannot hold
     * as a page (SVG, HEIC and the like).
     */
    fun imageExtension(mediaType: String?, path: String): String? {
        val type = mediaType.orEmpty().lowercase().substringBefore(';').trim()
        when (type) {
            "image/jpeg", "image/jpg", "image/pjpeg" -> return "jpg"
            "image/png" -> return "png"
            "image/gif" -> return "gif"
            "image/webp" -> return "webp"
            "image/bmp", "image/x-bmp", "image/x-ms-bmp" -> return "bmp"
            "image/tiff" -> return "tiff"
            "image/avif" -> return "avif"
            else -> if (type.startsWith("image/")) return null
        }
        val name = path.substringBefore('?').substringBefore('#').substringAfterLast('/')
        if (!name.contains('.')) return null
        return when (val extension = name.substringAfterLast('.').lowercase()) {
            "jpg", "jpeg" -> "jpg"
            "png", "gif", "webp", "bmp", "avif" -> extension
            "tif", "tiff" -> "tiff"
            else -> null
        }
    }

    /** What a spine document shows, from its markup alone. */
    fun analyzeMarkup(markup: String): MarkupAnalysis {
        val styleSheets = captures("""<style\b[^>]*>([\s\S]*?)</style\s*>""", markup)
        val bodyStart = markup.indexOf("<body", ignoreCase = true)
        var body = if (bodyStart >= 0) markup.substring(bodyStart) else markup
        body = removing("""<!--[\s\S]*?-->""", body)
        body = removing("""<script\b[\s\S]*?</script\s*>""", body)
        body = removing("""<style\b[\s\S]*?</style\s*>""", body)
        val inlineStyles = captures("""\bstyle\s*=\s*"([^"]*)"""", body) +
            captures("""\bstyle\s*=\s*'([^']*)'""", body)
        val css = (styleSheets + inlineStyles).joinToString("\n")
        val sources = captures(
            """<(?:img|image)\b[^>]*?\b(?:src|xlink:href|href)\s*=\s*["']([^"']+)["']""",
            body
        )

        var text = removing("""<(title|desc)\b[^>]*>[\s\S]*?</\1\s*>""", body)
        text = removing("""<[^>]*>""", text)
        text = removing("""&[a-zA-Z#0-9]+;""", text)
        val visibleTextLength = text.count { !it.isWhitespace() && it !in INVISIBLE_CHARACTERS }

        val issues = mutableSetOf<Issue>()
        if (visibleTextLength > 0) issues += Issue.VISIBLE_TEXT
        if (contains("""<(?:video|audio|canvas|iframe|object|embed)\b""", body)) {
            issues += Issue.UNSUPPORTED_MEDIA
        }
        if (CROP_PATTERNS.any { contains(it, css) } ||
            (sources.size > 1 && (contains("""<table\b""", body) || ARRANGEMENT_PATTERNS.any { contains(it, css) }))
        ) {
            issues += Issue.POSITIONED_LAYOUT
        }
        for (svg in groups("""<svg\b([^>]*)>([\s\S]*?)</svg\s*>""", body)) {
            if (svg.size == 2 && svgAltersImage(svg[0], svg[1])) {
                issues += Issue.SVG_LAYOUT
                break
            }
        }
        return MarkupAnalysis(sources, visibleTextLength, issues)
    }

    /** The message iOS `ComicEPUBUnsupportedLayoutError` shows, word for word. */
    fun unsupportedLayoutMessage(documentNumber: Int, documentName: String, issue: Issue): String =
        "这本 EPUB 的${unsupportedLayoutReason(documentNumber, documentName, issue)}，转成漫画会丢失或改变内容。" +
            "可以选“用原版打开”，按原来的排版阅读。"

    fun unsupportedLayoutReason(documentNumber: Int, documentName: String, issue: Issue): String =
        "第 $documentNumber 个页面（$documentName）${issue.explanation}"

    private val INVISIBLE_CHARACTERS = setOf('\u200B', '\u200C', '\u200D', '\u2060', '\uFEFF')

    /** The start of a CSS property name, vendor prefix allowed. */
    private const val PROPERTY = """(?:^|[\s;{"'])(?:-webkit-|-moz-|-ms-|-epub-)?"""

    /** CSS that shows part of a picture, moves it off its place or paints one the page does not list as an image. */
    private val CROP_PATTERNS = listOf(
        PROPERTY + """transform\s*:\s*(?!none\b)[^;}\s]""",
        PROPERTY + """clip(?:-path)?\s*:\s*(?!auto\b|none\b)[^;}\s]""",
        PROPERTY + """object-position\s*:""",
        PROPERTY + """object-fit\s*:\s*(?:cover|none)\b""",
        PROPERTY + """background(?:-image)?\s*:[^;}]*url\s*\(""",
        """(?:^|[\s;{"'])(?:margin(?:-(?:left|right|top|bottom))?|left|right|top|bottom)\s*:[^;}]*?-\s*\d"""
    )

    /** CSS that lays several pictures out beside or over each other. */
    private val ARRANGEMENT_PATTERNS = listOf(
        PROPERTY + """position\s*:\s*(?:absolute|fixed)\b""",
        PROPERTY + """float\s*:\s*(?:left|right)\b""",
        PROPERTY + """display\s*:\s*(?:inline-)?(?:flex|grid)\b"""
    )

    /** Whether an SVG shows anything but one whole picture filling its viewBox. */
    private fun svgAltersImage(attributes: String, inner: String): Boolean {
        val images = captures("""<image\b([^>]*)>""", inner)
        if (images.size != 1) return true
        val imageAttributes = images.first()
        if (contains(
                """<(?:clipPath|mask|use|path|rect|circle|ellipse|polygon|polyline|line|text|pattern|foreignObject)\b""",
                inner
            )
        ) {
            return true
        }
        if (contains("""(?:^|\s)transform\s*=""", "$attributes $inner")) return true
        if (contains("""(?:^|\s)preserveAspectRatio\s*=\s*["'][^"']*\bslice\b""", "$attributes $imageAttributes")) {
            return true
        }
        for (name in listOf("x", "y")) {
            val raw = attribute(name, imageAttributes) ?: continue
            val value = svgNumber(if (raw.endsWith("%")) raw.dropLast(1) else raw)
            if (value == null || value != 0.0) return true
        }
        val rawViewBox = attribute("viewBox", attributes) ?: return false
        val viewBox = rawViewBox.split(Regex("""[\s,]+""")).filter(String::isNotEmpty).mapNotNull(String::toDoubleOrNull)
        if (viewBox.size != 4) return true
        if (viewBox[0] != 0.0 || viewBox[1] != 0.0) return true
        for ((name, expected) in listOf("width" to viewBox[2], "height" to viewBox[3])) {
            val raw = attribute(name, imageAttributes) ?: continue
            if (raw.endsWith("%")) {
                if (svgNumber(raw.dropLast(1)) != 100.0) return true
                continue
            }
            val value = svgNumber(raw) ?: return true
            if (kotlin.math.abs(value - expected) > 0.5) return true
        }
        return false
    }

    private fun attribute(name: String, attributes: String): String? =
        captures("""(?:^|\s)$name\s*=\s*["']([^"']*)["']""", attributes).firstOrNull()?.trim()

    private fun svgNumber(raw: String): Double? {
        var value = raw.trim().lowercase()
        if (value.endsWith("px")) value = value.dropLast(2)
        return value.toDoubleOrNull()
    }

    private val expressions = mutableMapOf<String, Regex>()

    @Synchronized
    private fun expression(pattern: String): Regex =
        expressions.getOrPut(pattern) { Regex(pattern, RegexOption.IGNORE_CASE) }

    private fun groups(pattern: String, text: String): List<List<String>> =
        expression(pattern).findAll(text).map { it.groupValues.drop(1) }.toList()

    private fun captures(pattern: String, text: String): List<String> =
        groups(pattern, text).mapNotNull { it.firstOrNull() }

    private fun contains(pattern: String, text: String): Boolean = expression(pattern).containsMatchIn(text)

    private fun removing(pattern: String, text: String): String = expression(pattern).replace(text, "")
}

/**
 * Moves what was kept per page of a comic onto the pages of its rebuilt copy
 * (2.2.2), as iOS `ComicPageRemap`: the k-th old page showing a picture
 * becomes the k-th new page showing the same picture (SHA-256).
 */
object ComicPageRemap {
    /** For every old page, its new page, or null when the new copy does not show that picture that many times. */
    fun mapping(old: List<String>, new: List<String>): List<Int?> {
        val positions = mutableMapOf<String, MutableList<Int>>()
        new.forEachIndexed { index, fingerprint -> positions.getOrPut(fingerprint) { mutableListOf() } += index }
        val seen = mutableMapOf<String, Int>()
        return old.map { fingerprint ->
            val occurrence = seen[fingerprint] ?: 0
            seen[fingerprint] = occurrence + 1
            positions[fingerprint]?.getOrNull(occurrence)
        }
    }

    /**
     * The page a comic reader locator points at, as `ComicReaderSession`
     * reads it: `page`, then `locations.position`, then a `page=` fragment,
     * then the progression.
     */
    fun pageIndex(locatorJson: String?, pageCount: Int): Int? {
        if (locatorJson.isNullOrBlank() || pageCount <= 0) return null
        val json = runCatching { JSONObject(locatorJson) }.getOrNull() ?: return null
        if (json.has("page")) {
            val page = json.optInt("page", -1)
            if (page >= 0) return page.coerceIn(0, pageCount - 1)
        }
        val locations = json.optJSONObject("locations")
        if (locations != null) {
            val position = locations.optInt("position", -1)
            if (position >= 1) return (position - 1).coerceIn(0, pageCount - 1)
            val fragments = locations.optJSONArray("fragments")
            if (fragments != null) {
                for (index in 0 until fragments.length()) {
                    val fragment = fragments.optString(index)
                    if (fragment.startsWith("page=", ignoreCase = true)) {
                        val number = fragment.substringAfter('=').toIntOrNull()
                        if (number != null && number >= 1) return (number - 1).coerceIn(0, pageCount - 1)
                    }
                }
            }
            val progression = locations.optDouble("totalProgression", Double.NaN)
            if (!progression.isNaN()) {
                return ((pageCount - 1) * progression.coerceIn(0.0, 1.0)).toInt().coerceIn(0, pageCount - 1)
            }
        }
        val progression = json.optDouble("totalProgression", Double.NaN)
        if (!progression.isNaN()) {
            return ((pageCount - 1) * progression.coerceIn(0.0, 1.0)).toInt().coerceIn(0, pageCount - 1)
        }
        return null
    }

    /** The progress the comic reader stores for a page it shows ([ComicPageProgress]). */
    fun progress(page: Int, pageCount: Int): Double =
        ComicPageProgress.displayProgress(page, pageCount, pageShown = true)

    /**
     * The locator moved to [page] of a copy of [pageCount] pages, every other
     * field kept as it was.
     */
    fun movedLocatorJson(locatorJson: String, page: Int, pageCount: Int): String {
        val json = runCatching { JSONObject(locatorJson) }.getOrElse { JSONObject() }
        val progression = progress(page, pageCount)
        if (!json.has("href")) json.put("href", "comic")
        if (!json.has("type")) json.put("type", "application/vnd.comicbook+zip")
        json.put("title", "第 ${page + 1} / $pageCount 页")
        json.put("page", page)
        json.put("totalProgression", progression)
        val locations = json.optJSONObject("locations") ?: JSONObject().also { json.put("locations", it) }
        locations.put("fragments", JSONArray().put("page=${page + 1}"))
        locations.put("position", page + 1)
        locations.put("progression", progression)
        locations.put("totalProgression", progression)
        return json.toString()
    }

    /**
     * Per-page records renumbered. A page [mapping] cannot place keeps its
     * number, as iOS `ComicBookStateStore.remapPages` does; records landing
     * on one page are kept together.
     */
    fun <T> remapPages(pages: Map<Int, List<T>>, mapping: List<Int?>): Map<Int, List<T>> {
        val result = linkedMapOf<Int, MutableList<T>>()
        for ((page, items) in pages.toSortedMap()) {
            val target = mapping.getOrNull(page) ?: page
            result.getOrPut(target) { mutableListOf() } += items
        }
        return result
    }

    /** How many of the records find their page, and how many do not. */
    fun <T> count(pages: Map<Int, List<T>>, mapping: List<Int?>): Pair<Int, Int> {
        var mapped = 0
        var unmapped = 0
        for ((page, items) in pages) {
            if (mapping.getOrNull(page) != null) mapped += items.size else unmapped += items.size
        }
        return mapped to unmapped
    }
}

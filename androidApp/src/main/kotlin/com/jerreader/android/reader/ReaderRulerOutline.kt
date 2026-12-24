package com.jerreader.android.reader

import android.net.Uri
import com.jerreader.shared.library.ReaderRuler
import com.jerreader.shared.ui.ReaderChapter
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication

/**
 * Where the contents entries start, for 章节刻度尺's long ticks (3.0.0 SPEC 9.6),
 * as iOS `resolveOutlineProgressions()`. An entry that cannot be placed gets no
 * long tick. Reads documents, so call off the main thread once the book is open.
 */
internal object ReaderRulerOutline {
    private const val MAXIMUM_RESOURCES = 240
    /** The titles EpubOutline makes up for a book without a contents list. */
    private val generated = Regex("第 \\d+ 节")

    fun isReal(chapter: ReaderChapter): Boolean = chapter.navigable && !generated.matches(chapter.title)

    suspend fun marks(
        publication: Publication,
        chapters: List<ReaderChapter>,
        links: Map<String, Link>,
        readingOrder: List<Link>,
        positions: List<Locator>,
        isPdf: Boolean
    ): List<Int> {
        val entries = chapters.filter(::isReal).mapNotNull { chapter ->
            links[chapter.id]?.let { chapter.depth to it.url().toString() }
        }
        if (isPdf) {
            return ReaderRuler.marks(entries.map { (depth, url) ->
                val page = url.substringAfter('#', "").split('&')
                    .firstOrNull { it.startsWith("page=") }?.removePrefix("page=")?.toIntOrNull()
                val target = page?.let { positions.getOrNull(minOf(it, positions.size) - 1) }
                ReaderRuler.OutlineEntry(depth, target?.locations?.totalProgression)
            })
        }

        val starts = HashMap<String, Double>()
        for (position in positions) {
            val start = position.locations.totalProgression ?: continue
            starts.getOrPut(position.href.toString()) { start }
        }
        val spine = readingOrder.map { it.url().toString() }
        // Only documents that hold more than one entry need reading.
        val shared = entries.groupingBy { it.second.substringBefore('#') }.eachCount()
        val documents = HashMap<String, String?>()
        return ReaderRuler.marks(entries.map { (depth, url) ->
            val file = url.substringBefore('#')
            var start = starts[file]
            val anchor = Uri.decode(url.substringAfter('#', ""))
            val index = spine.indexOf(file)
            if (start != null && index >= 0 && anchor.isNotEmpty() && (shared[file] ?: 0) > 1) {
                if (file !in documents && documents.size < MAXIMUM_RESOURCES) {
                    documents[file] = read(publication, readingOrder[index])
                }
                val fraction = documents[file]?.let { fraction(anchor, it) }
                if (fraction != null) {
                    val end = maxOf(spine.drop(index + 1).firstNotNullOfOrNull { starts[it] } ?: 1.0, start)
                    start += fraction * (end - start)
                }
            }
            ReaderRuler.OutlineEntry(depth, start)
        })
    }

    /** The document's bytes, one char each, so offsets are byte offsets. */
    private suspend fun read(publication: Publication, link: Link): String? {
        val resource = publication.get(link) ?: return null
        val bytes = try {
            resource.read().getOrNull()
        } finally {
            resource.close()
        }
        return bytes?.let { String(it, Charsets.ISO_8859_1) }
    }

    /** iOS `ReaderOutlinePosition.fraction(ofAnchor:in:)`: how far into the body, in bytes of markup. */
    private fun fraction(anchor: String, markup: String): Double? {
        val name = String(anchor.toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)
        val offset = listOf("id=\"$name\"", "id='$name'", "name=\"$name\"", "name='$name'")
            .map { markup.indexOf(it) }
            .filter { it >= 0 }
            .minOrNull() ?: return null
        val body = markup.indexOf("<body")
        val bodyStart = if (body in 0..offset) body else 0
        val length = markup.length - bodyStart
        if (length <= 0) return null
        return ((offset - bodyStart).toDouble() / length).coerceIn(0.0, 0.999)
    }
}

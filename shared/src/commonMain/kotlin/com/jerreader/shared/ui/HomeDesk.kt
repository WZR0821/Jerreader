package com.jerreader.shared.ui

class HomeDesk(books: List<Volume>, selected: String? = null, loading: Boolean = false) {
    data class Volume(val id: String, val opened: Long, val progress: Double, val imported: Long) {
        val finished get() = progress * 100 >= 99.5
        val button get() = if (finished) "打开" else if (opened > 0) "接着读" else "开始读"
    }
    data class Line(val id: String, val key: String, val time: Long, val origin: String, val demo: Boolean)

    private val opened = books.filter { it.opened > 0 }.sortedWith(compareByDescending<Volume> { it.opened }.thenBy { it.id })
    val current = books.firstOrNull { it.id == selected } ?: opened.firstOrNull()
        ?: books.maxWithOrNull(compareBy<Volume> { it.imported }.thenByDescending { it.id })
    val recent = opened.asSequence().filterNot { it.finished }.take(8).map { it.id }.toList()
    val button = current?.button ?: if (loading) "" else "导入书籍"

    val successor: String? get() = neighbor(1)?.takeIf { it != current?.id }

    fun neighbor(step: Int): String? {
        if (recent.isEmpty()) return null
        val index = recent.indexOfFirst { it == current?.id }
        if (index < 0) return if (step > 0) recent.first() else recent.last()
        return recent[(index + step % recent.size + recent.size) % recent.size]
    }

    fun sentence(lines: List<Line>, history: Boolean): String? {
        if (!history || current == null || current.opened <= 0) return null
        return lines.asSequence().filter { it.id == current.id && it.origin != "page" && !it.demo }
            .maxWithOrNull(compareBy<Line> { it.time }.thenByDescending { it.key })?.key
    }
}

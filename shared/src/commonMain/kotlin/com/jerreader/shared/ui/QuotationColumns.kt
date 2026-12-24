package com.jerreader.shared.ui

import com.jerreader.shared.manga.MangaUnicode

/** Same character cells, paired marks and three-cell kinsoku limit as on iOS. */
internal data class QuotationColumns(val size: Double, val lines: List<String>) {
    companion object {
        private const val NO_START = "、。，．・：；？！」』）】》〉…‥ー々ゝゞぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶ"
        private const val NO_END = "「『（【《〈"

        fun fit(text: String, width: Double, height: Double, pad: Boolean): QuotationColumns {
            val letters = MangaUnicode.characters(text.replace("\r\n", "\n").replace('\n', ' '))
            val joined = BooleanArray(letters.size + 1)
            for (i in 1 until letters.size) {
                joined[i] = !joined[i - 1] && letters[i] == letters[i - 1] && (letters[i] == "…" || letters[i] == "—")
            }
            fun split(start: Int, cells: Int): Int {
                val limit = minOf(letters.size, start + cells)
                if (limit == letters.size) return limit
                for (end in limit downTo maxOf(start + 1, limit - 3)) {
                    if (!joined[end] && letters[end - 1] !in NO_END && letters[end] !in NO_START) return end
                }
                if (joined[limit]) return if (limit - start > 1) limit - 1 else limit + 1
                return limit
            }
            val base = if (pad) 22 else 16
            var fallback: QuotationColumns? = null
            for (factor in listOf(1.25, 1.12, 1.0, .88, .8)) {
                val size = factor * base
                val cells = (height / size).toInt()
                val capacity = (width / (size * 1.75)).toInt()
                if (cells < 1 || capacity < 1) continue
                var start = 0
                val lines = mutableListOf<String>()
                while (start < letters.size && lines.size < capacity) {
                    val end = split(start, cells)
                    if (factor == .8 && lines.size + 1 == capacity && (end < letters.size || end - start > cells)) {
                        var cut = minOf(end, start + cells - 1)
                        while (cut > start && (joined[cut] || letters[cut - 1] in NO_END)) cut--
                        lines += letters.subList(start, cut).joinToString("") + "…"
                        return fallback ?: QuotationColumns(size, lines)
                    }
                    if (end - start > cells) break
                    lines += letters.subList(start, end).joinToString("")
                    start = end
                }
                if (start != letters.size) continue
                val fit = QuotationColumns(size, lines)
                if (lines.size <= 1 || MangaUnicode.characters(lines.last()).size >= 3) return fit
                if (fallback == null) fallback = fit
            }
            return fallback ?: QuotationColumns(base * .8, if (letters.isEmpty()) emptyList() else listOf("…"))
        }
    }
}

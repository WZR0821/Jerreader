package com.jerreader.shared.learning

data class SentencePractice(val answer: String, val prompt: String) {
    companion object {
        fun make(source: String, answer: String): SentencePractice? {
            val term = answer.trim()
            if (term.isEmpty() || !source.contains(term)) return null
            return SentencePractice(term, source.replace(term, "［____］"))
        }
    }
}

object ReaderPracticeRules {
    fun missingWord(text: String): String {
        val words = text.split(Regex("""[^\p{L}\p{N}]+|[がをはにでとへも]""")).filter { it.isNotEmpty() }
        val word = words.getOrNull(words.size / 2) ?: return text.firstOrNull(Char::isLetterOrDigit)?.toString().orEmpty()
        return word.take(12).trimEnd { it.isHighSurrogate() }
    }

    fun acceptedIndices(valid: Set<String>, answers: List<String>): List<Int> {
        val seen = mutableSetOf<String>()
        return answers.indices.filter { answers[it] in valid && seen.add(answers[it]) }
    }
    const val ORDER_PROMPT = "只给第一行的原句插入 2 到 7 个半角竖线 |，分成 3 到 8 个不同的意义片段。所有字符、标点和空格必须原样保留，标点跟随词语。下一行译文仅供参考。直接输出加竖线的原句，不要引号、代码块或说明。例如 今日、|雨が|やんだ。"

    fun canOrder(text: String): Boolean = text.trim().length in 6..500 &&
        '|' !in text && text.count { it.isLetterOrDigit() } >= 3

    fun order(text: String, response: String): List<String>? {
        if (!canOrder(text) || response.length > text.length + 7) return null
        return response.split('|').takeIf { validOrder(text, it) }
    }

    fun validOrder(text: String, pieces: List<String>): Boolean {
        val tokens = pieces.map { it.trim().lowercase() }
        return pieces.size in 3..8 && pieces.joinToString("") == text && tokens.distinct().size == pieces.size &&
            tokens.all { part -> part.any { it.isLetterOrDigit() } }
    }
    fun commits(progress: Double, cancelled: Boolean) = !cancelled && progress >= 0.5
    fun joinedWidth(left: Int, right: Int, overlap: Int) = left + right - minOf(overlap, minOf(left, right) - 1)
}

object LearningSessionRules {
    fun allowsAutomatic(consent: Boolean, history: Boolean, paused: Boolean, quiet: Boolean, autoQuiz: Boolean, quiz: Boolean) =
        consent && history && !paused && !quiet && (!quiz || autoQuiz)

    fun reconnect(old: String, target: String, live: Boolean, fingerprintMatch: Boolean): Boolean =
        old.isNotBlank() && target.isNotBlank() && old != target && !live && fingerprintMatch

    fun faceReading(surface: String, lemma: String?, reading: String?): String? =
        reading?.trim()?.takeIf { it.isNotEmpty() && (lemma.isNullOrBlank() || lemma.trim() == surface) }

    fun sentenceTranslation(raw: String?, meanings: List<String>): String? =
        raw?.trim()?.takeIf { value ->
            value.isNotEmpty() && meanings.none {
                val gloss = it.trim()
                gloss == value || gloss.substringBefore('（').substringBefore('(').trim() == value
            }
        }

    fun firstRatings(days: List<String>): List<Int> {
        val used = mutableSetOf<String>()
        return days.indices.filter { used.add(days[it]) }
    }

    // null means explicitly unrestricted. An unselected book uses "" and fails closed.
    fun admits(book: String?, origin: String?, batch: Boolean) =
        !batch && (book == null || (book.isNotEmpty() && book == origin))

    // Inclusive intervals. Old archives without a verified split cover the entire span.
    fun periods(raw: List<List<Long>>?, first: Long, last: Long, sources: Int): List<List<Long>> {
        if (first <= 0 || last < first) return emptyList()
        return raw?.takeIf { it.size <= sources && it.firstOrNull()?.firstOrNull() == first &&
            it.lastOrNull()?.lastOrNull() == last && it.all { p -> p.size == 2 && p[0] <= p[1] } &&
            unionPeriods(it) == it } ?: listOf(listOf(first, last))
    }

    fun unionPeriods(rows: List<List<Long>>): List<List<Long>> {
        val result = mutableListOf<List<Long>>()
        for (row in rows.sortedBy { it[0] }) {
            val prior = result.lastOrNull()
            if (prior != null && row[0] <= prior[1]) {
                result[result.lastIndex] = listOf(prior[0], maxOf(prior[1], row[1]))
            } else result.add(row)
        }
        return result
    }

    // A superset proves the other parts were independent. With unresolved
    // overlap we can still apply increases for sources that are already known.
    fun mergeSources(local: Map<String, Int>, archive: Map<String, Int>, independent: Boolean): Map<String, Int> {
        val includeNew = independent || archive.keys.containsAll(local.keys)
        val result = local.toMutableMap()
        for ((key, count) in archive) if (includeNew || key in local) result[key] = maxOf(local[key] ?: 0, count)
        return result
    }

    fun restored(local: Int, incoming: Int, already: Int, independent: Boolean, sameHistory: Boolean = false): Int {
        if (sameHistory) return maxOf(local, incoming)
        if ((!independent && already == 0) || incoming <= already || already < 0) return local
        val sum = local.toLong() + incoming - already
        return if (sum > Int.MAX_VALUE) local else sum.toInt()
    }

    fun total(reviewed: Int, due: Int, fresh: Int, relearning: Int) =
        reviewed + due + fresh - minOf(reviewed, due, relearning)
}

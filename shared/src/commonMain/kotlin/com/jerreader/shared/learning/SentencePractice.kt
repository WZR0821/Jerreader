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
    fun validOrder(text: String, pieces: List<String>): Boolean {
        val tokens = pieces.map { it.trim().lowercase() }
        return pieces.size in 3..8 && pieces.joinToString("") == text && tokens.distinct().size == pieces.size &&
            tokens.all { part -> part.any { it.isLetterOrDigit() } }
    }
    fun commits(progress: Double, cancelled: Boolean) = !cancelled && progress >= 0.5
    fun joinedWidth(left: Int, right: Int, overlap: Int) = left + right - minOf(overlap, minOf(left, right) - 1)
}

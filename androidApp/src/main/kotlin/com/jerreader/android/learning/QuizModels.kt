package com.jerreader.android.learning

import org.json.JSONArray
import org.json.JSONObject

/** A stored question's payload (`quiz_questions.payloadJson`, shapes of shared `QuizValidator`) as the screen needs it. */
sealed class QuizQuestionView {
    abstract val type: String
    abstract val prompt: String

    /** word_meaning, kanji_reading, cloze, grammar_choice and context_sense: pick one of [options]; [answer] is its index. */
    data class Choice(
        override val type: String,
        override val prompt: String,
        val sentence: String?,
        val options: List<String>,
        val answer: Int,
        val reading: String?,
        val focus: String? = null,
        val explanation: String? = null
    ) : QuizQuestionView() {
        /** context_sense options are whole sentences; the others are short. */
        val optionsAreSentences: Boolean get() = type == "context_sense"
        val correctText: String get() = options.getOrElse(answer) { "" }
    }

    /** sentence_order: [parts] as shown; [order] lists, in sentence order, the index of each part. */
    data class Order(override val type: String, override val prompt: String, val parts: List<String>, val order: List<Int>) : QuizQuestionView() {
        val correctText: String get() = order.mapNotNull { parts.getOrNull(it) }.joinToString("")
        fun isCorrect(chosen: List<Int>) = chosen == order
    }

    companion object {
        fun parse(type: String, payloadJson: String): QuizQuestionView? {
            val json = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return null
            val prompt = json.optString("prompt")
            if (prompt.isEmpty()) return null
            return if (type == "sentence_order") {
                val parts = strings(json.optJSONArray("parts")) ?: return null
                val order = ints(json.optJSONArray("order")) ?: return null
                if (parts.size < 2 || order.size != parts.size || order.any { it !in parts.indices }) return null
                Order(type, prompt, parts, order)
            } else {
                val options = strings(json.optJSONArray("options")) ?: return null
                val answer = json.optInt("answer", -1)
                if (options.size < 2 || answer !in options.indices) return null
                Choice(type, prompt, json.optString("sentence").takeIf { it.isNotEmpty() }, options, answer, json.optString("reading").takeIf { it.isNotEmpty() },
                    json.optString("focus").takeIf { it.isNotBlank() }, json.optString("y").takeIf { it.isNotBlank() })
            }
        }

        private fun strings(array: JSONArray?): List<String>? = array?.let { a -> (0 until a.length()).map { a.optString(it) } }
        private fun ints(array: JSONArray?): List<Int>? = array?.let { a -> (0 until a.length()).map { a.optInt(it, -1) } }
    }
}

/** What one finished set comes to: right and wrong, and the two or three items answered wrong most. */
data class QuizSetResult(val total: Int, val correct: Int, val hinted: Int, val weakItemKeys: List<String>)

object QuizResultRules {
    fun summarize(answers: List<com.jerreader.android.data.QuizAnswerEntity>, itemKeyOf: (String) -> String?, total: Int): QuizSetResult {
        val wrongByItem = LinkedHashMap<String, Int>()
        for (answer in answers) if (!answer.correct) itemKeyOf(answer.questionId)?.let { wrongByItem.merge(it, 1, Int::plus) }
        val weak = wrongByItem.entries.sortedByDescending { it.value }.take(3).map { it.key }
        return QuizSetResult(total, answers.count { it.correct }, answers.count { it.usedHint }, weak)
    }

    /** 答对＝认识，答错＝不认识，看了提示＝模糊（答错仍是不认识）. */
    fun grade(correct: Boolean, usedHint: Boolean): String = when {
        !correct -> "unknown"
        usedHint -> "fuzzy"
        else -> "known"
    }
}

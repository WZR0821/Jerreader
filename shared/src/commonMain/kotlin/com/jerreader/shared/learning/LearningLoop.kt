package com.jerreader.shared.learning

import com.jerreader.shared.ai.JsonValue

/** See shared/parity/learning_loop.json. A practice answer by itself never changes the schedule. */
object LearningLoop {
    const val LOCAL = "本机练习，不花钱"
    const val AI = "AI 出题，会用你的密钥"

    fun target(correct: Boolean, hint: Boolean, selected: Boolean, kind: String): String {
        if (!selected || correct && !hint) return ""
        return if (kind == "w") "word" else "sentence"
    }

    fun undoable(milliseconds: Long) = milliseconds in 0L until 5000L

    fun matches(book: String, books: Set<String>, kind: String, want: String, filter: String,
                due: Boolean, learning: Boolean) =
        (book.isEmpty() || book in books) && (want.isEmpty() || kind == want) &&
            (filter == "all" || filter == "due" && due || filter == "learning" && learning)

    fun detail(kind: String) = when (kind) {
        "w" -> "word"
        "g" -> "grammar"
        else -> "question"
    }

    fun mapAction(saved: Boolean) = if (saved) "词语详情" else "加入生词本"

    fun next(wrong: Int, due: Int, book: Boolean) = when {
        wrong > 0 -> "retry"
        due > 0 -> "review"
        book -> "read"
        else -> ""
    }

    fun relookup(known: Boolean, rescheduled: Boolean) =
        if (known && rescheduled) "之前标了已掌握，已排回今天" else ""

    fun retry(payload: JsonValue.Obj, shuffle: List<Int>? = null): JsonValue.Obj? {
        val key = if (payload["parts"] == null) "options" else "parts"
        val items = payload.array(key)?.takeIf { it.size > 1 } ?: return null
        val original = items.indices.toList()
        var permutation = shuffle ?: original.shuffled()
        if (permutation.sorted() != original) return null
        if (permutation == original) permutation = permutation.reversed()
        val fields = payload.fields.toMutableMap()
        fields[key] = JsonValue.Arr(permutation.map { items[it] })
        fun newIndex(value: JsonValue?): Int {
            val n = (value as? JsonValue.Num)?.raw?.toIntOrNull() ?: return -1
            return permutation.indexOf(n)
        }
        if (key == "parts") {
            val indices = payload.array("order")?.map(::newIndex) ?: return null
            if (indices.sorted() != original) return null
            fields["order"] = JsonValue.Arr(indices.map { JsonValue.int(it.toLong()) })
        } else {
            val answer = newIndex(payload["answer"])
            if (answer < 0) return null
            fields["answer"] = JsonValue.int(answer.toLong())
        }
        return JsonValue.Obj(fields)
    }
}

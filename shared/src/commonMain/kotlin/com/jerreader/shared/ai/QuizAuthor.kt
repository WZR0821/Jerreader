package com.jerreader.shared.ai

import kotlin.random.Random

object QuizAuthor {
    val legacy = setOf(QuizTypes.KANJI_READING, QuizTypes.SENTENCE_ORDER, QuizTypes.CONTEXT_SENSE)
    val codes = mapOf(QuizTypes.WORD_MEANING to "w", QuizTypes.GRAMMAR_CHOICE to "g", QuizTypes.CLOZE to "c")

    fun plan(seeds: List<QuizSeed>, count: Int, requested: String?): List<QuizMaterial> {
        val limit = count + (count * 3 + 9) / 10
        if (requested in legacy) return QuizPlanner.plan(seeds, limit, requested)
        val seen = mutableSetOf<String>()
        val result = mutableListOf<QuizMaterial>()
        for (seed in seeds) {
            if (result.size >= limit) break
            val (key, source) = seed.sentences.firstOrNull() ?: continue
            if (!QuizTextGate.admits(source, seed.meaning, seed.language) || !seen.add(source)) continue
            result += QuizMaterial(result.size, requested ?: "auto", seed.itemKey, key, source,
                fragment = if (seed.kind == "sentence") "" else seed.fragment, reading = seed.reading, meaning = seed.meaning)
        }
        return result
    }

    fun system(rows: List<QuizMaterial>): String = buildString {
        append(QuizAuthorPrompt.SYSTEM)
        codes[rows.firstOrNull()?.type]?.let { append("\n这组只出 " + it + "。") }
        if (rows.any { it.fragment.isNotEmpty() }) append("\n给了考点的只考它。")
    }

    fun user(rows: List<QuizMaterial>): String = rows.mapIndexed { i, m ->
        listOfNotNull(i.toString(), m.sentence, m.meaning, m.fragment.ifEmpty { null }).joinToString("\t")
    }.joinToString("\n")
}

class AuthoredQuizValidator(private val rows: List<QuizMaterial>, private val random: Random) : StructuredValidator<QuizDraft> {
    override fun recover(text: String) = QuizTextGate.recover(text)

    override fun validate(root: JsonValue.Obj): ValidationResult<QuizDraft> {
        val list = root.array("x") ?: return ValidationResult.Invalid(RetryReason.BadStructure)
        val kept = mutableListOf<QuizDraft>()
        val dropped = mutableListOf<DroppedItem>()
        val used = mutableSetOf<Int>()
        list.forEachIndexed { index, entry ->
            val row = entry as? JsonValue.Obj
            val n = (row?.get("i") as? JsonValue.Num)?.toLongOrNull()
            val item = if (row != null && n != null && n in 0L until rows.size.toLong() &&
                used.add(n.toInt()) && row["skip"] == null) draft(rows[n.toInt()], row) else null
            if (item != null) kept += item else dropped += DroppedItem(index, DropReason.InvalidItem)
        }
        return ValidationResult.Valid(kept, dropped)
    }

    private fun draft(source: QuizMaterial, row: JsonValue.Obj): QuizDraft? {
        val code = row.string("t") ?: return null
        if (source.type != "auto" && QuizAuthor.codes[source.type] != code) return null
        val focus = row.string("f") ?: return null
        if (source.fragment.isNotEmpty() && focus != source.fragment) return null
        val answer = row.string("a") ?: return null
        val options = row.array("d")?.map { (it as? JsonValue.Str)?.value ?: return null } ?: return null
        val why = row.string("y")?.takeIf { it.isNotBlank() && it.length <= 500 } ?: return null
        if (!QuizTextGate.distinct(options + answer)) return null
        if (code != "m" && !QuizTextGate.contains(source.sentence, focus)) return null
        var shown = source.sentence
        val (type, prompt) = when (code) {
            "w" -> QuizTypes.WORD_MEANING to "「$focus」在这句里是什么意思？"
            "g" -> QuizTypes.GRAMMAR_CHOICE to "这句里的「$focus」表示什么？"
            "c" -> {
                if (answer != focus || !shown.contains(focus)) return null
                shown = shown.replaceFirst(focus, "＿＿")
                QuizTypes.CLOZE to "选出填入空格的词"
            }
            "m" -> {
                if (focus.isNotEmpty() || answer != source.meaning) return null
                QuizTypes.WORD_MEANING to "选出正确的译文"
            }
            else -> return null
        }
        val m = source.copy(type = type, fragment = if (code == "m") source.sentence else focus)
        val base = QuizValidator(listOf(m), random).choice(m, answer, options, prompt, shown, if (code == "c") focus else null) ?: return null
        val fields = (StrictJson.parse(base.payloadJson) as? JsonValue.Obj)?.fields?.toMutableMap() ?: return null
        fields["y"] = JsonValue.Str(why)
        fields["focus"] = JsonValue.Str(focus)
        fields["source"] = JsonValue.Str(source.sentence)
        fields["translation"] = JsonValue.Str(source.meaning)
        fields["kind"] = JsonValue.Str(code)
        return base.copy(payloadJson = JsonValue.Obj(fields).toJson())
    }
}

/** One-based numbers on the wire. Send no answer, explanation, or unmasked cloze source. */
class QuizAudit(private val drafts: List<QuizDraft>) : StructuredValidator<QuizDraft> {
    val user: String get() = drafts.mapIndexed { i, draft ->
        val p = StrictJson.parse(draft.payloadJson) as JsonValue.Obj
        val columns = listOf((i + 1).toString(), p.string("prompt").orEmpty(), p.string("sentence").orEmpty())
        (columns + p.array("options").orEmpty().mapIndexed { j, v ->
            (j + 1).toString() + ". " + (v as JsonValue.Str).value
        }).joinToString("\t")
    }.joinToString("\n")

    override fun validate(root: JsonValue.Obj): ValidationResult<QuizDraft> {
        val list = root.array("x") ?: return ValidationResult.Invalid(RetryReason.BadStructure)
        val seen = mutableSetOf<Int>()
        val valid = mutableSetOf<Int>()
        for (entry in list) {
            val row = entry as? JsonValue.Obj ?: continue
            val n = (row["i"] as? JsonValue.Num)?.toLongOrNull() ?: continue
            if (n !in 1L..drafts.size.toLong()) continue
            val i = n.toInt() - 1
            if (!seen.add(i)) { valid.remove(i); continue }
            val chosen = (row.array("ok")?.singleOrNull() as? JsonValue.Num)?.toLongOrNull() ?: continue
            val p = StrictJson.parse(drafts[i].payloadJson) as JsonValue.Obj
            val answer = (p["answer"] as? JsonValue.Num)?.toLongOrNull() ?: continue
            if (chosen == answer + 1) valid.add(i)
        }
        return ValidationResult.Valid(drafts.filterIndexed { i, _ -> i in valid }, emptyList())
    }
}

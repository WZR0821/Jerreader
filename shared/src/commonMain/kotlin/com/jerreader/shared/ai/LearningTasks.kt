package com.jerreader.shared.ai

import com.jerreader.shared.learning.Sha256
import kotlin.random.Random

/**
 * 学习任务的提示词、结构检查和本机核对 (2.10.0 R3 第二批): 整理 (organize), 备题 (quiz), 分级 (grading). Pure logic on top of
 * [StructuredCall]; the host sends. Rules for saving tokens (用户 12-10: 尽量省 API 用量): one short system sentence,
 * strict JSON with one-letter keys, only the fields that are needed, a tight max-token count, and nothing is sent
 * when there is nothing to ask. Every id the model sends back is an index into what was sent, so the model never
 * repeats a sentence and a quoted sentence cannot be wrong.
 */
object LearningProactivityRules {
    /** The status a newly organised item gets: 积极 adds at once, the others wait for the reader's tap. */
    fun newItemStatus(proactivity: LearningProactivity): String =
        if (proactivity == LearningProactivity.Active) "accepted" else "suggested"

    /**
     * 适中 and 积极 organise the sentences read before today the first time the learning page opens each day; 安静 only
     * when the reader taps 整理. Needs the reader's consent to send sentences, something waiting, and no run today yet.
     */
    fun shouldAutoOrganize(
        proactivity: LearningProactivity,
        consented: Boolean,
        lastAutoDay: String?,
        today: String,
        waitingSentences: Int
    ): Boolean = proactivity != LearningProactivity.Quiet && consented && waitingSentences > 0 && lastAutoDay != today

    /** Whether 备题 runs by itself (the same two levels, and only with enough accepted material, checked by the host). */
    fun shouldAutoPrepareQuiz(proactivity: LearningProactivity, consented: Boolean): Boolean =
        proactivity != LearningProactivity.Quiet && consented
}

// ---- 整理 ------------------------------------------------------------------------------------------------------

data class OrganizeItem(
    val sentence: Int,
    /** `word` or `grammar`. */
    val kind: String,
    val fragment: String,
    val canonical: String,
    val reading: String?,
    val meaning: String,
    val homograph: Boolean
)

object OrganizePrompt {
    const val SENTENCES_PER_REQUEST = 20
    const val MAX_OUTPUT_TOKENS = 1600
    const val MAX_SENTENCE_CHARS = 400

    /** Added to the format retry after a structure failure (R6-RM-1). Same text on both ends. */
    const val BAD_STRUCTURE_HINT = "字段 s 必须是整数句序号，不是原句文字"

    const val SYSTEM = "从每句挑值得学的词和语法点。只输出JSON：{\"x\":[{\"s\":句序号(整数，不要写原句),\"k\":\"w或g\",\"f\":原句里的原文片段,\"c\":词典形或语法规范写法,\"r\":读音(可省),\"m\":此句中的意思(短),\"h\":1(仅中日同形异义)}]}。f必须逐字出自该句。每句最多3项，没有就不写。"

    /** One sentence a line: `0<TAB>text`. */
    fun user(sentences: List<String>): String = sentences.withIndex().joinToString("\n") { (i, s) -> "$i\t${s.replace('\n', ' ')}" }
}

class OrganizeValidator(private val sentences: List<String>) : StructuredValidator<OrganizeItem> {
    override val badStructureHint: String get() = OrganizePrompt.BAD_STRUCTURE_HINT

    override fun validate(root: JsonValue.Obj): ValidationResult<OrganizeItem> {
        val list = root.array("x") ?: return ValidationResult.Invalid(RetryReason.BadStructure)
        class Raw(val s: Long?, val kind: String, val f: String, val c: String, val r: String?, val m: String, val h: Boolean)
        val raws = ArrayList<Raw>(list.size)
        for (entry in list) {
            val o = entry as? JsonValue.Obj ?: return ValidationResult.Invalid(RetryReason.BadStructure)
            val s = o["s"] as? JsonValue.Num ?: return ValidationResult.Invalid(RetryReason.BadStructure)
            if (!s.isInteger) return ValidationResult.Invalid(RetryReason.BadStructure)
            val kind = when (o.string("k")) { "w" -> "word"; "g" -> "grammar"; else -> return ValidationResult.Invalid(RetryReason.BadStructure) }
            val f = o.string("f")?.takeIf { it.isNotBlank() } ?: return ValidationResult.Invalid(RetryReason.BadStructure)
            val c = o.string("c")?.trim()?.takeIf { it.isNotEmpty() } ?: return ValidationResult.Invalid(RetryReason.BadStructure)
            val r = when (val v = o["r"]) { null, JsonValue.Null -> null; is JsonValue.Str -> v.value.trim().ifEmpty { null }; else -> return ValidationResult.Invalid(RetryReason.BadStructure) }
            val m = when (val v = o["m"]) { null, JsonValue.Null -> ""; is JsonValue.Str -> v.value.trim(); else -> return ValidationResult.Invalid(RetryReason.BadStructure) }
            val h = when (val v = o["h"]) { null, JsonValue.Null -> false; is JsonValue.Bool -> v.value; is JsonValue.Num -> v.raw != "0"; else -> return ValidationResult.Invalid(RetryReason.BadStructure) }
            raws.add(Raw(s.toLongSaturated(), kind, f, c, r, m, h))
        }
        val kept = ArrayList<OrganizeItem>()
        val dropped = ArrayList<DroppedItem>()
        val seen = HashSet<String>()
        raws.forEachIndexed { i, r ->
            val n = r.s
            when {
                n == null || n < 0 || n >= sentences.size -> dropped.add(DroppedItem(i, DropReason.SentenceOutOfRange))
                !sentences[n.toInt()].contains(r.f) -> dropped.add(DroppedItem(i, DropReason.SurfaceNotInSentence))
                r.c.length > MAX_CANONICAL || r.f.length > MAX_FRAGMENT -> dropped.add(DroppedItem(i, DropReason.InvalidItem))
                seen.add("${n}|${r.kind}|${r.c}") -> kept.add(OrganizeItem(n.toInt(), r.kind, r.f, r.c, r.r, r.m.take(80), r.h))
                else -> Unit // the same thing twice in a sentence: the first stays, not an error
            }
        }
        if (raws.isNotEmpty() && kept.isEmpty()) return ValidationResult.Invalid(RetryReason.NoValidItems)
        return ValidationResult.Valid(kept, dropped)
    }

    private companion object { const val MAX_CANONICAL = 40; const val MAX_FRAGMENT = 60 }
}

// ---- 分级 ------------------------------------------------------------------------------------------------------

data class GradingItem(val index: Int, val level: String)

object GradingPrompt {
    const val MAX_PER_REQUEST = 30
    const val MAX_OUTPUT_TOKENS = 400
    val LEVELS: List<String> = listOf("N5", "N4", "N3", "N2", "N1")
    const val SYSTEM = "给日语语法点估JLPT级别(N5到N1，参考值)。只输出JSON：{\"x\":[{\"i\":序号,\"l\":\"N3\"}]}"
    fun user(points: List<String>): String = points.withIndex().joinToString("\n") { (i, p) -> "$i\t$p" }
}

class GradingValidator(private val count: Int) : StructuredValidator<GradingItem> {
    override fun validate(root: JsonValue.Obj): ValidationResult<GradingItem> {
        val list = root.array("x") ?: return ValidationResult.Invalid(RetryReason.BadStructure)
        val raws = ArrayList<Pair<Long?, String>>(list.size)
        for (entry in list) {
            val o = entry as? JsonValue.Obj ?: return ValidationResult.Invalid(RetryReason.BadStructure)
            val i = o["i"] as? JsonValue.Num ?: return ValidationResult.Invalid(RetryReason.BadStructure)
            if (!i.isInteger) return ValidationResult.Invalid(RetryReason.BadStructure)
            val l = o.string("l") ?: return ValidationResult.Invalid(RetryReason.BadStructure)
            raws.add(i.toLongSaturated() to l.trim().uppercase())
        }
        val kept = ArrayList<GradingItem>()
        val dropped = ArrayList<DroppedItem>()
        val seen = HashSet<Int>()
        raws.forEachIndexed { k, (i, l) ->
            when {
                i == null || i < 0 || i >= count -> dropped.add(DroppedItem(k, DropReason.SentenceOutOfRange))
                l !in GradingPrompt.LEVELS -> dropped.add(DroppedItem(k, DropReason.InvalidItem))
                seen.add(i.toInt()) -> kept.add(GradingItem(i.toInt(), l))
                else -> Unit
            }
        }
        if (raws.isNotEmpty() && kept.isEmpty()) return ValidationResult.Invalid(RetryReason.NoValidItems)
        return ValidationResult.Valid(kept, dropped)
    }
}

// ---- 备题 ------------------------------------------------------------------------------------------------------

object QuizTypes {
    const val WORD_MEANING = "word_meaning"
    const val KANJI_READING = "kanji_reading"
    const val CLOZE = "cloze"
    const val GRAMMAR_CHOICE = "grammar_choice"
    const val SENTENCE_ORDER = "sentence_order"
    const val CONTEXT_SENSE = "context_sense"
}

/** Something the local side picked to ask about; the type is chosen here too, so the model only supplies what a local rule cannot. */
data class QuizMaterial(
    val index: Int,
    val type: String,
    val itemKey: String,
    val sentenceKey: String,
    val sentence: String,
    val secondSentenceKey: String? = null,
    val secondSentence: String? = null,
    /** The word or grammar piece as written in [sentence]. */
    val fragment: String,
    val reading: String? = null,
    /** What it means in [sentence]; the correct answer of a meaning question. */
    val meaning: String = "",
    val language: String? = null
)

/** One question ready to store: [payloadJson] is the stem, the options (shuffled) and the answer. */
data class QuizDraft(
    val material: QuizMaterial,
    val payloadJson: String,
    /** The stem text the question hash is made from. */
    val stem: String
) {
    /** SHA-256 of `type|itemKey|sentenceKey|stem` (notes/R3-schema.md 第 6 节). */
    val questionHash: String get() = Sha256.hex("${material.type}|${material.itemKey}|${material.sentenceKey}|$stem".encodeToByteArray())
}

object QuizPrompt {
    const val MAX_OUTPUT_TOKENS = 1800
    const val SYSTEM = "为每行出题，只输出JSON：{\"x\":[{\"i\":行号,...}]}。类型w/g/c/k：给3个看似合理但错误的干扰项\"d\":[..]，与正确答案同类、同长度；干扰项不得与正确答案相同或同义，也不得互相重复。整句须用与正确译文相同的语言写完整译句，改动具体含义，禁止复制原文、追加编号或只改语气标点。类型o：把原句切成3到6小段\"p\":[..]，连起来必须等于原句。类型s：给该词在两句中各自的意思\"m\":[甲,乙]，两者不同。"

    private fun letter(type: String) = when (type) {
        QuizTypes.WORD_MEANING -> "w"; QuizTypes.GRAMMAR_CHOICE -> "g"; QuizTypes.CLOZE -> "c"
        QuizTypes.KANJI_READING -> "k"; QuizTypes.SENTENCE_ORDER -> "o"; else -> "s"
    }

    /** `i<TAB>letter<TAB>fragment<TAB>sentence[<TAB>second sentence | <TAB>correct answer]` */
    fun user(materials: List<QuizMaterial>): String = materials.joinToString("\n") { m ->
        val tail = when (m.type) {
            QuizTypes.CONTEXT_SENSE -> "\t${m.secondSentence.orEmpty()}"
            QuizTypes.WORD_MEANING, QuizTypes.GRAMMAR_CHOICE -> "\t正确:${m.meaning}"
            QuizTypes.KANJI_READING -> "\t正确:${m.reading.orEmpty()}"
            else -> ""
        }
        "${m.index}\t${letter(m.type)}\t${m.fragment}\t${m.sentence.replace('\n', ' ')}$tail"
    }
}

class QuizValidator(private val materials: List<QuizMaterial>, private val random: Random = Random.Default) : StructuredValidator<QuizDraft> {
    override fun validate(root: JsonValue.Obj): ValidationResult<QuizDraft> {
        val list = root.array("x") ?: return ValidationResult.Invalid(RetryReason.BadStructure)
        val kept = ArrayList<QuizDraft>()
        val dropped = ArrayList<DroppedItem>()
        val used = HashSet<Int>()
        list.forEachIndexed { k, entry ->
            val o = entry as? JsonValue.Obj ?: return ValidationResult.Invalid(RetryReason.BadStructure)
            val i = o["i"] as? JsonValue.Num ?: return ValidationResult.Invalid(RetryReason.BadStructure)
            if (!i.isInteger) return ValidationResult.Invalid(RetryReason.BadStructure)
            val n = i.toLongSaturated()
            val material = if (n != null && n >= 0 && n < materials.size) materials[n.toInt()] else null
            if (material == null) { dropped.add(DroppedItem(k, DropReason.SentenceOutOfRange)); return@forEachIndexed }
            if (!used.add(material.index)) return@forEachIndexed
            val draft = draft(material, o)
            if (draft == null) { used.remove(material.index); dropped.add(DroppedItem(k, DropReason.InvalidItem)) } else kept.add(draft)
        }
        if (list.isNotEmpty() && kept.isEmpty()) return ValidationResult.Invalid(RetryReason.NoValidItems)
        return ValidationResult.Valid(kept, dropped)
    }

    private fun strings(o: JsonValue.Obj, key: String): List<String>? =
        o.array(key)?.map { (it as? JsonValue.Str)?.value?.trim() ?: return null }

    private fun draft(m: QuizMaterial, o: JsonValue.Obj): QuizDraft? = when (m.type) {
        QuizTypes.WORD_MEANING, QuizTypes.GRAMMAR_CHOICE ->
            choice(m, m.meaning, strings(o, "d"),
                if (m.fragment == m.sentence) "请选择正确的意思" else if (m.type == QuizTypes.WORD_MEANING) "「${m.fragment}」在这句里是什么意思？" else "这句里的「${m.fragment}」表示什么？", m.sentence, null)
        QuizTypes.KANJI_READING ->
            choice(m, m.reading.orEmpty(), strings(o, "d"), "「${m.fragment}」在这句里怎么读？", m.sentence, null)
        QuizTypes.CLOZE -> {
            val at = m.sentence.indexOf(m.fragment)
            if (at < 0) null else choice(m, m.fragment, strings(o, "d"), "选出填入空格的词", m.sentence.replaceRange(at, at + m.fragment.length, "＿＿"), m.fragment)
        }
        QuizTypes.SENTENCE_ORDER -> order(m, strings(o, "p"))
        QuizTypes.CONTEXT_SENSE -> context(m, strings(o, "m"))
        else -> null
    }

    internal fun choice(m: QuizMaterial, correct: String, distractors: List<String>?, prompt: String, shown: String, blank: String?): QuizDraft? {
        if (correct.isBlank() || distractors == null || distractors.size != 3) return null
        if (distractors.any { it.isBlank() || it.length > 80 } || distractors.toSet().size != 3 || correct in distractors) return null
        // Full translations only. Preserve the particles in cloze and reading questions.
        if (m.type == QuizTypes.WORD_MEANING && m.fragment == m.sentence) {
            val keys = (distractors + correct).map(QuizTextGate::key)
            val answer = keys.last()
            if (keys.toSet().size != 4 || answer.isEmpty()) return null
            val choices = keys.dropLast(1)
            val numbers = "0123456789０１２３４５６７８９一二三四五六七八九十"
            if (choices.map { it.trimEnd { c -> c in numbers } }.toSet().size == 1) return null
            if (answer.length >= 9 && choices.any { it.length * 3 < answer.length }) return null
            fun hasKana(value: String) = value.any { it.code in 0x3041..0x30ff }
            if (!hasKana(answer) && choices.all { hasKana(it) }) return null
        }
        val options = (distractors + correct).shuffled(random)
        val fields = linkedMapOf<String, JsonValue>(
            "type" to JsonValue.Str(m.type), "prompt" to JsonValue.Str(prompt), "sentence" to JsonValue.Str(shown),
            "options" to JsonValue.Arr(options.map { JsonValue.Str(it) }), "answer" to JsonValue.Num(options.indexOf(correct).toString())
        )
        if (m.type == QuizTypes.KANJI_READING && m.fragment == m.sentence) {
            fields["prompt"] = JsonValue.Str("「${m.fragment}」怎么读？")
            fields["source"] = fields.remove("sentence")!!
        }
        blank?.let { fields["blank"] = JsonValue.Str(it) }
        m.reading?.takeIf { m.type != QuizTypes.KANJI_READING && it.isNotBlank() }?.let { fields["reading"] = JsonValue.Str(it) }
        return QuizDraft(m, JsonValue.Obj(fields).toJson(), "$prompt\u001F$shown")
    }

    private fun order(m: QuizMaterial, parts: List<String>?): QuizDraft? {
        if (parts == null || parts.size !in 3..6 || parts.any { it.isBlank() }) return null
        fun squeeze(s: String) = s.filterNot { it.isWhitespace() }
        if (squeeze(parts.joinToString("")) != squeeze(m.sentence)) return null
        val shuffledIndex = parts.indices.toList().shuffled(random).let { if (it == parts.indices.toList()) it.reversed() else it }
        // `order[k]` is the index in `parts` (as shown) of the k-th piece of the sentence.
        val order = parts.indices.map { shuffledIndex.indexOf(it) }
        val fields = linkedMapOf<String, JsonValue>(
            "type" to JsonValue.Str(m.type), "prompt" to JsonValue.Str("把这些小段排回原句"),
            "parts" to JsonValue.Arr(shuffledIndex.map { JsonValue.Str(parts[it]) }),
            "order" to JsonValue.Arr(order.map { JsonValue.Num(it.toString()) })
        )
        return QuizDraft(m, JsonValue.Obj(fields).toJson(), "order\u001F${squeeze(m.sentence)}")
    }

    private fun context(m: QuizMaterial, meanings: List<String>?): QuizDraft? {
        val second = m.secondSentence ?: return null
        if (meanings == null || meanings.size != 2 || meanings.any { it.isBlank() } || meanings[0] == meanings[1]) return null
        val pick = random.nextInt(2)
        val sentences = listOf(m.sentence, second)
        val asked = meanings[pick]
        val swap = random.nextBoolean()
        val shown = if (swap) sentences.reversed() else sentences
        val answer = shown.indexOf(sentences[pick])
        val prompt = "「${m.fragment}」在哪一句里表示“$asked”？"
        val fields = linkedMapOf<String, JsonValue>(
            "type" to JsonValue.Str(m.type), "prompt" to JsonValue.Str(prompt),
            "options" to JsonValue.Arr(shown.map { JsonValue.Str(it) }), "answer" to JsonValue.Num(answer.toString())
        )
        return QuizDraft(m, JsonValue.Obj(fields).toJson(), "$prompt\u001F${sentences[0]}\u001F$second")
    }
}

/** The local choice of what to ask about and in which form (the model only fills in the rest). */
data class QuizSeed(
    val itemKey: String,
    val kind: String,
    val language: String,
    val fragment: String,
    val reading: String?,
    val meaning: String,
    /** (sentenceKey, text) of the sentences it was found in, first seen first. */
    val sentences: List<Pair<String, String>>
)

object QuizPlanner {
    private val rotation = listOf(
        QuizTypes.WORD_MEANING, QuizTypes.CLOZE, QuizTypes.CONTEXT_SENSE, QuizTypes.KANJI_READING, QuizTypes.SENTENCE_ORDER
    )

    private fun hasKanji(text: String) = text.any { it in '一'..'鿿' }

    private fun fits(type: String, seed: QuizSeed): Boolean {
        val first = seed.sentences.firstOrNull()?.second ?: return false
        if (!first.contains(seed.fragment)) return false
        return when (type) {
            QuizTypes.WORD_MEANING -> seed.kind in listOf("word", "sentence") && seed.meaning.isNotBlank()
            QuizTypes.GRAMMAR_CHOICE -> seed.kind == "grammar" && seed.meaning.isNotBlank()
            QuizTypes.CLOZE -> seed.fragment != first
            QuizTypes.CONTEXT_SENSE -> seed.kind == "word" && seed.sentences.size >= 2 && seed.sentences[1].second.contains(seed.fragment)
            QuizTypes.KANJI_READING -> seed.kind == "word" && seed.language == "ja" && !seed.reading.isNullOrBlank() && hasKanji(seed.fragment)
            QuizTypes.SENTENCE_ORDER -> first.filterNot { it.isWhitespace() }.length in 8..60
            else -> false
        }
    }

    /** [seeds] in the order to ask them; at most [count] materials, the question type rotating through what fits. */
    fun plan(seeds: List<QuizSeed>, count: Int, requested: String? = null): List<QuizMaterial> {
        val out = ArrayList<QuizMaterial>()
        for ((position, seed) in seeds.withIndex()) {
            if (out.size >= count) break
            val candidates = if (seed.kind == "sentence") listOf(QuizTypes.WORD_MEANING, QuizTypes.SENTENCE_ORDER)
            else if (seed.kind == "grammar") listOf(QuizTypes.GRAMMAR_CHOICE, QuizTypes.CLOZE, QuizTypes.SENTENCE_ORDER)
            else rotation.drop(position % rotation.size) + rotation.take(position % rotation.size)
            val type = candidates.firstOrNull { (requested == null || it == requested) && fits(it, seed) } ?: continue
            val (key, text) = seed.sentences.first()
            val second = if (type == QuizTypes.CONTEXT_SENSE) seed.sentences[1] else null
            out.add(QuizMaterial(out.size, type, seed.itemKey, key, text, second?.first, second?.second, seed.fragment, seed.reading, seed.meaning))
        }
        return out
    }
}

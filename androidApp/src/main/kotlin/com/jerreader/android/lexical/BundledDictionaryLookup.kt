package com.jerreader.android.lexical

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.lexical.WordExplanation
import org.json.JSONArray
import org.json.JSONException
import java.util.Locale

/*
 * The two dictionaries bundled in the APK (2.2.3), ported from 读屏's
 * `DictionaryStore.swift`: ECDICT's common English words with Chinese glosses
 * (English → Chinese) and JMdict's common Japanese words with Chinese and
 * English glosses (Japanese → Chinese, Japanese → English). Everything here is
 * plain Kotlin over the [BundledEnglishRows] / [BundledJapaneseRows] reads, so
 * the JVM unit tests run the same lookups the app runs against SQLite
 * ([BundledDictionaryStore]). iOS follows the same rules.
 */

// MARK: English (ECDICT 常用词)

/** One row of `entries` in `en-zh-ecdict.sqlite`. */
data class BundledEnglishRow(val id: Long, val word: String, val phonetic: String?, val senses: String, val tags: String? = null)

/** The reads [BundledEnglishDictionary.lookup] needs from `en-zh-ecdict.sqlite`. */
interface BundledEnglishRows {
    /** `SELECT entry, kind FROM forms WHERE form = ?`, in table order. */
    fun forms(form: String): List<Pair<Long, String>>

    /** `SELECT id FROM entries WHERE key = ? ORDER BY rank, id LIMIT ?`. */
    fun entryIds(key: String, limit: Int): List<Long>

    fun entry(id: Long): BundledEnglishRow?
}

object BundledEnglishDictionary {
    const val PROVIDER_IDENTIFIER = "ecdict-bundled-ed6d3707"
    const val USAGE_NOTE = "内置词典：ECDICT · MIT"
    const val SOURCE = "https://github.com/skywind3000/ECDICT"

    /** 离线资源 → 内置词典, word for word as on iOS. */
    const val TITLE = "英汉词典：ECDICT 常用词 58,249 条 · MIT"

    private val FORM_NAMES = mapOf(
        "past" to "过去式", "participle" to "过去分词", "ing" to "现在分词", "third" to "第三人称单数",
        "comparative" to "比较级", "superlative" to "最高级", "plural" to "复数"
    )

    // 读屏 `englishSense` without its bracketed domain labels ("[医]"), which
    // are not parts of speech.
    private val PART_OF_SPEECH = Regex("""^[a-z]{1,6}\.(?:\s*&\s*[a-z]{1,6}\.)?""")

    fun formName(kind: String): String = FORM_NAMES[kind] ?: "变形"

    /** "ran 是 run 的过去式". */
    fun inflectionNote(word: String, headword: String, kind: String): String = "$word 是 $headword 的${formName(kind)}"

    /** The entry's lines, one meaning each, as stored ("n. 跑, 赛跑…"). */
    fun senseLines(senses: String): List<String> = senses.lines().map(String::trim).filter(String::isNotEmpty)

    /** The lines' part-of-speech prefixes, each once, in order: "n. / vi. / vt.". */
    fun partOfSpeech(lines: List<String>): String? = lines
        .mapNotNull { line -> PART_OF_SPEECH.find(line)?.value?.trim() }
        .distinct()
        .joinToString(" / ")
        .ifEmpty { null }

    /** An entry whose every meaning is "go的过去式" adds nothing to its base word. */
    fun isOnlyAForm(senses: String): Boolean = senseLines(senses).let { lines ->
        lines.isNotEmpty() && lines.all { line -> ONLY_A_FORM.any { line.contains(it) } }
    }

    private val ONLY_A_FORM = listOf("的过去式", "的复数", "的现在分词", "的第三人称", "的过去分词")

    private class Found(val row: BundledEnglishRow, val note: String?)

    /**
     * 读屏 `lookupEnglish`, first result: the base word of an inflected form
     * (forms table), then the word's own entry unless it is only a form of
     * another, then regular inflections the table does not record
     * ([EnglishLemma]). Null when the common-word list has none of these.
     */
    fun lookup(rows: BundledEnglishRows, word: String, sentenceContext: String?): WordExplanation? {
        val clean = cleanWord(word).replace('’', '\'')
        if (clean.isEmpty() || clean.codePointCount(0, clean.length) > MAXIMUM_LENGTH || clean.none(Char::isLetter)) return null
        val key = clean.lowercase(Locale.ROOT)
        val found = mutableListOf<Found>()
        for ((id, kind) in rows.forms(key)) {
            val row = rows.entry(id) ?: continue
            found += Found(row, inflectionNote(clean, row.word, kind))
        }
        for (id in rows.entryIds(key, 3)) {
            val row = rows.entry(id) ?: continue
            if (!isOnlyAForm(row.senses) || found.isEmpty()) found += Found(row, null)
        }
        if (found.isEmpty()) {
            for ((base, kind) in EnglishLemma.candidates(key)) {
                for (id in rows.entryIds(base, 1)) {
                    val row = rows.entry(id) ?: continue
                    found += Found(row, inflectionNote(clean, row.word, kind))
                }
                if (found.isNotEmpty()) break
            }
        }
        val first = found.firstOrNull { senseLines(it.row.senses).isNotEmpty() } ?: return null
        val lines = senseLines(first.row.senses)
        return WordExplanation(
            surfaceForm = word,
            lemma = first.row.word,
            reading = first.row.phonetic?.takeIf(String::isNotBlank),
            language = LanguageCode.ENGLISH,
            partOfSpeech = partOfSpeech(lines),
            definitions = lines,
            inflectionNote = first.note,
            usageNote = USAGE_NOTE,
            sentenceContext = sentenceContext,
            providerIdentifier = PROVIDER_IDENTIFIER,
            examTags = com.jerreader.shared.lexical.ExamTags.split(first.row.tags)
        )
    }
}

/**
 * 读屏 `EnglishLemma`: regular plurals, tenses and comparisons the forms table
 * does not record. Each candidate is checked against the dictionary.
 */
object EnglishLemma {
    /** (base, kind) pairs; kind is a forms-table kind ("plural", "past", "ing"…). */
    fun candidates(word: String): List<Pair<String, String>> {
        val list = mutableListOf<Pair<String, String>>()
        fun add(base: String, kind: String) {
            if (base.length >= 2 && list.none { it.first == base }) list += base to kind
        }
        fun doubled(stem: String) = stem.length >= 2 && stem[stem.length - 1] == stem[stem.length - 2]
        val w = word.lowercase(Locale.ROOT)
        if (w.endsWith("'s")) add(w.dropLast(2), "plural")
        if (w.endsWith("ies")) add(w.dropLast(3) + "y", "plural")
        if (w.endsWith("es")) add(w.dropLast(2), "plural")
        if (w.endsWith("s") && !w.endsWith("ss")) add(w.dropLast(1), "plural")
        if (w.endsWith("ied")) add(w.dropLast(3) + "y", "past")
        if (w.endsWith("ed")) {
            val stem = w.dropLast(2)
            add(stem, "past"); add(stem + "e", "past")
            if (doubled(stem)) add(stem.dropLast(1), "past")
        }
        if (w.endsWith("ing")) {
            val stem = w.dropLast(3)
            add(stem, "ing"); add(stem + "e", "ing")
            if (doubled(stem)) add(stem.dropLast(1), "ing")
            if (stem.endsWith("y")) add(stem.dropLast(1) + "ie", "ing")
        }
        if (w.endsWith("ier")) add(w.dropLast(3) + "y", "comparative")
        if (w.endsWith("er")) { add(w.dropLast(2), "comparative"); add(w.dropLast(1), "comparative") }
        if (w.endsWith("iest")) add(w.dropLast(4) + "y", "superlative")
        if (w.endsWith("est")) { add(w.dropLast(3), "superlative"); add(w.dropLast(2), "superlative") }
        return list
    }
}

// MARK: Japanese (JMdict 常用词)

/** One row of `entries` in `ja-zh-jmdict.sqlite`; kanji and readings are tab separated. */
data class BundledJapaneseRow(
    val id: Long,
    val kanji: String,
    val readings: String,
    val senses: String,
    val common: Boolean,
    val uk: Boolean
)

/** The reads [BundledJapaneseDictionary.lookup] needs from `ja-zh-jmdict.sqlite`. */
interface BundledJapaneseRows {
    /** `SELECT entry FROM keys WHERE key = ? ORDER BY rank, rowid LIMIT ?`. */
    fun entryIds(key: String, limit: Int): List<Long>

    fun entry(id: Long): BundledJapaneseRow?
}

/** One JMdict sense: part-of-speech codes, the Chinese gloss (may be empty) and the English glosses. */
data class JapaneseSense(val codes: List<String>, val chinese: String, val english: List<String>)

object BundledJapaneseDictionary {
    const val PROVIDER_IDENTIFIER = "jmdict-bundled-ee4c992a"
    const val USAGE_NOTE = "内置词典：JMdict · CC BY-SA 4.0"
    const val LICENSE = "https://creativecommons.org/licenses/by-sa/4.0/"

    /** 离线资源 → 内置词典, word for word as on iOS. */
    const val TITLE = "日汉 / 日英词典：JMdict 常用词 22,671 条 · CC BY-SA 4.0"
    const val ATTRIBUTION = "日汉词典数据基于 JMdict（© Electronic Dictionary Research and Development Group）" +
        "，经 jmdict-simplified 转换（版本 3.6.2，2026-11-30）。中文释义由 Claude Sonnet 依据 JMdict 英文释义生成。" +
        "本词典数据按 CC BY-SA 4.0 提供。"

    /** `[{"p":["n"],"z":"股份","e":["share (in a company)","stock"]}]`; unreadable JSON is no senses. */
    fun senses(json: String): List<JapaneseSense> = try {
        val array = JSONArray(json)
        (0 until array.length()).mapNotNull { index ->
            val sense = array.optJSONObject(index) ?: return@mapNotNull null
            JapaneseSense(
                codes = strings(sense.optJSONArray("p")),
                chinese = sense.optString("z", "").trim(),
                english = strings(sense.optJSONArray("e"))
            )
        }
    } catch (_: JSONException) {
        emptyList()
    }

    private fun strings(array: JSONArray?): List<String> =
        if (array == null) emptyList()
        else (0 until array.length()).map { array.optString(it, "").trim() }.filter(String::isNotEmpty)

    /** "股份（share (in a company); stock）"; only the English when there is no Chinese. */
    fun definition(sense: JapaneseSense): String {
        val english = sense.english.joinToString("; ")
        return when {
            sense.chinese.isEmpty() -> english
            english.isEmpty() -> sense.chinese
            else -> "${sense.chinese}（$english）"
        }
    }

    private fun forms(text: String) = text.split('\t').map(String::trim).filter(String::isNotEmpty)

    /** The written form: the first kanji spelling, or the first reading for kana-only and usually-kana words. */
    fun headword(row: BundledJapaneseRow): String {
        val kanji = forms(row.kanji)
        val readings = forms(row.readings)
        return if (row.uk || kanji.isEmpty()) readings.firstOrNull() ?: kanji.firstOrNull().orEmpty()
        else kanji.first()
    }

    /** The first reading, left out when it is the headword itself (かな words). */
    fun reading(row: BundledJapaneseRow): String? =
        forms(row.readings).firstOrNull()?.takeIf { it != headword(row) }

    /**
     * The first entry, by `keys.rank`, of the first candidate the dictionary
     * has: the word, then [candidates] (the caller's, then the analyser's
     * lemma candidates), then [JapaneseDeinflection]'s. A deinflected
     * candidate only counts when the entry's part of speech fits the rule
     * that produced it; a caller's candidate the deinflection also makes is
     * held to that too, and keeps its reasons. Null when none is there.
     */
    fun lookup(
        rows: BundledJapaneseRows,
        word: String,
        sentenceContext: String?,
        candidates: List<String> = emptyList()
    ): WordExplanation? {
        val clean = cleanWord(word)
        if (clean.isEmpty() || clean.codePointCount(0, clean.length) > MAXIMUM_LENGTH) return null
        val deinflected = JapaneseDeinflection.candidates(clean)
        val ordered = mutableListOf(JapaneseDeinflection.Candidate(clean, JapaneseDeinflection.Kind.ANY, emptyList()))
        for (extra in candidates) {
            val term = cleanWord(extra)
            if (term.isEmpty()) continue
            val known = deinflected.filter { it.term == term }
            ordered += known.ifEmpty { listOf(JapaneseDeinflection.Candidate(term, JapaneseDeinflection.Kind.ANY, emptyList())) }
        }
        ordered += deinflected.drop(1)
        val seen = mutableSetOf<String>()
        for (candidate in ordered) {
            if (!seen.add(candidate.term + "|" + candidate.kind.name)) continue
            for (id in rows.entryIds(candidate.term, 6)) {
                val row = rows.entry(id) ?: continue
                val senses = senses(row.senses)
                if (!candidate.kind.accepts(senses.flatMap(JapaneseSense::codes))) continue
                val definitions = senses.map(::definition).filter(String::isNotEmpty)
                if (definitions.isEmpty()) continue
                return WordExplanation(
                    surfaceForm = word,
                    lemma = headword(row),
                    reading = reading(row),
                    language = LanguageCode.JAPANESE,
                    partOfSpeech = senses.firstOrNull()?.let { JapanesePartOfSpeech.label(it.codes) }?.ifEmpty { null },
                    definitions = definitions,
                    inflectionNote = inflectionNote(clean, candidate),
                    usageNote = USAGE_NOTE,
                    sentenceContext = sentenceContext,
                    providerIdentifier = PROVIDER_IDENTIFIER,
                    entryId = row.id
                )
            }
        }
        return null
    }

    /**
     * "食べました → 食べる（敬体、过去式）" when the entry was found through
     * another form than the word, with 读屏's deinflection steps when there
     * are any. A する noun reads as its verb (勉強しました → 勉強する).
     */
    fun inflectionNote(word: String, hit: JapaneseDeinflection.Candidate): String? {
        val base = if (hit.kind == JapaneseDeinflection.Kind.SURU) hit.term + "する" else hit.term
        if (hit.term == word || base == word) return null
        val reasons = hit.reasons.joinToString("、")
        return if (reasons.isEmpty()) "$word → $base" else "$word → $base（$reasons）"
    }
}

/** 读屏 `JapanesePartOfSpeech`: JMdict's codes in the words a Chinese learner knows. */
object JapanesePartOfSpeech {
    fun label(codes: List<String>): String {
        val names = mutableListOf<String>()
        for (code in codes) {
            val name = when (code) {
                "n", "n-pref", "n-suf", "n-t", "n-adv" -> "名词"
                "v1", "v1-s" -> "一段动词"
                "vk" -> "カ变动词"
                "vs", "vs-i", "vs-s", "vs-c" -> "する动词"
                "vz" -> "サ变动词"
                "vi" -> "自动词"
                "vt" -> "他动词"
                "adj-i", "adj-ix" -> "い形容词"
                "adj-na" -> "な形容词"
                "adj-no" -> "の形容词"
                "adj-pn" -> "连体词"
                "adj-t", "adj-f" -> "形容词"
                "adv", "adv-to" -> "副词"
                "prt" -> "助词"
                "conj" -> "接续词"
                "int" -> "感叹词"
                "exp" -> "惯用语"
                "pn" -> "代词"
                "pref" -> "前缀"
                "suf" -> "后缀"
                "ctr" -> "量词"
                "aux", "aux-v" -> "助动词"
                "aux-adj" -> "补助形容词"
                "num" -> "数词"
                "cop" -> "系动词"
                else -> when {
                    code.startsWith("v5") -> "五段动词"
                    code.startsWith("v2") || code.startsWith("v4") -> "古语动词"
                    else -> null
                }
            }
            if (name != null && name !in names) names += name
        }
        return names.take(3).joinToString(" · ")
    }
}

/**
 * 读屏 `JapaneseDeinflection`: takes a conjugated word back to the forms a
 * dictionary lists (食べられなかった → 食べる, 書きたい → 書く, 高すぎる → 高い,
 * 勉強しました → 勉強). The rules only propose candidates; each is kept only
 * when the dictionary has it with a fitting part of speech.
 */
object JapaneseDeinflection {
    enum class Kind {
        /** The word as written, or after removing a copula. */
        ANY,
        /** A verb in its dictionary form. */
        VERB,
        /** An い adjective. */
        ADJECTIVE,
        /** A noun that takes する. */
        SURU;

        fun accepts(codes: List<String>): Boolean = when (this) {
            ANY -> true
            VERB -> codes.any { it.startsWith("v") && it != "vs" } || "vs-i" in codes || "vs-s" in codes
            ADJECTIVE -> codes.any { it.startsWith("adj-i") }
            SURU -> codes.any { it.startsWith("vs") }
        }
    }

    /** [reasons] is what was undone, outermost last: 食べました → 食べる is [敬体, 过去式]. */
    data class Candidate(val term: String, val kind: Kind, val reasons: List<String>)

    private data class Rule(val from: String, val to: String, val kind: Kind, val reason: String)

    private val GODAN = listOf("い" to "う", "き" to "く", "ぎ" to "ぐ", "し" to "す", "ち" to "つ",
        "に" to "ぬ", "び" to "ぶ", "み" to "む", "り" to "る")
    private val GODAN_A = listOf("わ" to "う", "か" to "く", "が" to "ぐ", "さ" to "す", "た" to "つ",
        "な" to "ぬ", "ば" to "ぶ", "ま" to "む", "ら" to "る")
    private val GODAN_E = listOf("え" to "う", "け" to "く", "げ" to "ぐ", "せ" to "す", "て" to "つ",
        "ね" to "ぬ", "べ" to "ぶ", "め" to "む", "れ" to "る")
    private val GODAN_O = listOf("お" to "う", "こ" to "く", "ご" to "ぐ", "そ" to "す", "と" to "つ",
        "の" to "ぬ", "ぼ" to "ぶ", "も" to "む", "ろ" to "る")

    // In 读屏's order except 行った (below): the order decides which reading of a form is tried first.
    private val RULES: List<Rule> = buildList {
        fun rule(from: String, to: String, kind: Kind, reason: String) { add(Rule(from, to, kind, reason)) }
        val verb = Kind.VERB
        // Polite forms reduce to ます, which reduces to the dictionary form.
        for ((from, reason) in listOf("ました" to "过去式", "ません" to "否定形", "ませんでした" to "过去否定形",
            "ましょう" to "意志形", "まして" to "て形")) rule(from, "ます", verb, reason)
        rule("ます", "る", verb, "敬体")
        for ((stem, base) in GODAN) rule(stem + "ます", base, verb, "敬体")
        // Negative.
        rule("ない", "る", verb, "否定形")
        for ((stem, base) in GODAN_A) rule(stem + "ない", base, verb, "否定形")
        rule("こない", "くる", verb, "否定形"); rule("しない", "する", verb, "否定形")
        for ((from, reason) in listOf("なかった" to "过去否定形", "なくて" to "否定て形", "なければ" to "否定假定形",
            "なきゃ" to "否定假定形", "なくちゃ" to "否定假定形", "ないで" to "否定て形", "ず" to "否定形")) {
            rule(from, "ない", verb, reason)
        }
        // Past and て form.
        for ((ending, reason) in listOf("た" to "过去式", "て" to "て形")) {
            val voiced = if (ending == "た") "だ" else "で"
            // 行った/行って is 行く far more often than 行う: tried first, as on
            // iOS (Jerreader 2.2.3; 读屏's rules had it after った → う).
            rule("行っ$ending", "行く", verb, reason); rule("いっ$ending", "いく", verb, reason)
            rule(ending, "る", verb, reason)
            rule("い$ending", "く", verb, reason); rule("い$voiced", "ぐ", verb, reason)
            rule("し$ending", "す", verb, reason)
            for (base in listOf("う", "つ", "る")) rule("っ$ending", base, verb, reason)
            for (base in listOf("ぬ", "ぶ", "む")) rule("ん$voiced", base, verb, reason)
            rule("き$ending", "くる", verb, reason); rule("来$ending", "来る", verb, reason)
        }
        // Continuing and finished actions go back to the て form.
        for ((from, reason) in listOf("ている" to "进行体", "てる" to "进行体", "ていた" to "进行体", "てた" to "进行体",
            "ています" to "进行体", "ていない" to "进行体", "てしまう" to "完成体", "てしまった" to "完成体",
            "ちゃう" to "完成体", "ちゃった" to "完成体", "てください" to "请求", "てくれる" to "授受",
            "てもらう" to "授受", "てある" to "存续体", "ておく" to "准备体")) rule(from, "て", verb, reason)
        for ((from, reason) in listOf("でいる" to "进行体", "でる" to "进行体", "でいた" to "进行体", "でいます" to "进行体",
            "じゃう" to "完成体", "じゃった" to "完成体", "でください" to "请求")) rule(from, "で", verb, reason)
        // Wishes go through the ます stem.
        rule("たい", "ます", verb, "愿望形")
        for ((from, reason) in listOf("たかった" to "愿望形", "たくない" to "愿望形", "たくて" to "愿望形")) {
            rule(from, "たい", verb, reason)
        }
        // Passive, potential, causative.
        rule("られる", "る", verb, "被动/可能形")
        for ((stem, base) in GODAN_A) rule(stem + "れる", base, verb, "被动形")
        for ((stem, base) in GODAN_E) rule(stem + "る", base, verb, "可能形")
        rule("させる", "る", verb, "使役形")
        for ((stem, base) in GODAN_A) rule(stem + "せる", base, verb, "使役形")
        rule("られた", "られる", verb, "过去式"); rule("られない", "られる", verb, "否定形")
        // Conditional, volitional, imperative.
        for ((stem, base) in GODAN_E) rule(stem + "ば", base, verb, "假定形")
        rule("たら", "た", verb, "假定形"); rule("だら", "だ", verb, "假定形")
        rule("よう", "る", verb, "意志形")
        for ((stem, base) in GODAN_O) rule(stem + "う", base, verb, "意志形")
        rule("ろ", "る", verb, "命令形")
        for ((stem, base) in GODAN_E) rule(stem, base, verb, "命令形")
        // い adjectives.
        for ((from, reason) in listOf("かった" to "过去式", "くない" to "否定形", "くなかった" to "过去否定形",
            "くて" to "て形", "ければ" to "假定形", "く" to "连用形", "さ" to "名词化", "そう" to "样态",
            "すぎる" to "过度", "かったら" to "假定形")) rule(from, "い", Kind.ADJECTIVE, reason)
        // Nouns and な adjectives with a copula.
        for ((from, reason) in listOf("です" to "敬体", "でした" to "过去式", "だ" to "", "だった" to "过去式",
            "じゃない" to "否定形", "ではない" to "否定形", "な" to "连体形", "に" to "副词用法")) {
            rule(from, "", Kind.ANY, reason)
        }
        // Nouns that take する.
        for ((from, reason) in listOf("する" to "", "します" to "敬体", "しました" to "过去式", "した" to "过去式",
            "して" to "て形", "しない" to "否定形", "される" to "被动形", "させる" to "使役形", "できる" to "可能形",
            "しています" to "进行体", "している" to "进行体")) rule(from, "", Kind.SURU, reason)
    }

    private fun count(text: String) = text.codePointCount(0, text.length)

    /** The word itself first, then shallower guesses before deeper ones. */
    fun candidates(word: String, depth: Int = 4): List<Candidate> {
        val result = mutableListOf(Candidate(word, Kind.ANY, emptyList()))
        var frontier: List<Candidate> = result.toList()
        // As in 读屏, the word itself is remembered without a kind.
        val seen = mutableSetOf(word)
        repeat(depth) {
            val next = mutableListOf<Candidate>()
            for (candidate in frontier) {
                for (rule in RULES) {
                    if (!candidate.term.endsWith(rule.from)) continue
                    if (count(candidate.term) <= count(rule.from) - (if (rule.to.isEmpty()) 0 else 1)) continue
                    val term = candidate.term.dropLast(rule.from.length) + rule.to
                    if (term.isEmpty() || term == candidate.term) continue
                    // A rule that ends in the ます or て form keeps going; the
                    // kind it reaches is the one that must match.
                    val reasons = if (rule.reason.isEmpty()) candidate.reasons else listOf(rule.reason) + candidate.reasons
                    if (!seen.add(term + "|" + rule.kind.name)) continue
                    next += Candidate(term, rule.kind, reasons)
                }
            }
            result += next
            frontier = next
            if (frontier.isEmpty()) return result
        }
        return result
    }
}

/** Longer input is a phrase or a sentence, not a word (as LexicalLookupPolicy). */
private const val MAXIMUM_LENGTH = 80

/** The word without surrounding spaces or punctuation, as 读屏 trims a lookup. */
internal fun cleanWord(word: String): String = word.trim { it.isWhitespace() || isPunctuation(it) }

private fun isPunctuation(character: Char): Boolean = character.category in PUNCTUATION

private val PUNCTUATION = setOf(
    CharCategory.CONNECTOR_PUNCTUATION, CharCategory.DASH_PUNCTUATION, CharCategory.START_PUNCTUATION,
    CharCategory.END_PUNCTUATION, CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION,
    CharCategory.OTHER_PUNCTUATION
)

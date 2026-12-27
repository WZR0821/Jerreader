package com.jerreader.shared.ai

import com.jerreader.shared.manga.MangaUnicode
import com.jerreader.shared.translation.compatibilityComposed

/** See shared/parity/quiz_quality.json. Avoid guessing whether an otherwise valid line is useful. */
object QuizTextGate {
    private val mojibake = Regex("(?:Ã.|â€.?|[縺繧譁]){2}")
    private val words = Regex("[A-Za-z]+(?:['’][A-Za-z]+)*")
    private const val STOPS = "呀啦啊吗呢嘛吧哟哦噢呗诶哈嘿哎哇咯喽嘞哒唉呐呀么笑wW"
    private val punctuation = setOf(CharCategory.CONNECTOR_PUNCTUATION, CharCategory.DASH_PUNCTUATION,
        CharCategory.START_PUNCTUATION, CharCategory.END_PUNCTUATION, CharCategory.INITIAL_QUOTE_PUNCTUATION,
        CharCategory.FINAL_QUOTE_PUNCTUATION, CharCategory.OTHER_PUNCTUATION)

    fun clean(text: String): Boolean = text.none { it.isISOControl() || it in "丶亅丿亠" } &&
        MangaUnicode.codePoints(text).none {
            it == 0xfffd || it in 0x2e80..0x2fdf || it in 0xe000..0xf8ff ||
                it in 0xf0000..0xffffd || it in 0x100000..0x10fffd
        } && !mojibake.containsMatchIn(text)

    private fun isLetter(point: Int) = if (point <= 0xffff) point.toChar().isLetter() else point in 0x20000..0x323af

    private val whitespace = Regex("[\\s\\p{Z}]+")
    fun line(text: String): String = text.trim().replace(whitespace, " ")

    fun admits(raw: String, translated: String, language: String, hasFocus: Boolean = false): Boolean {
        val source = line(raw)
        val translation = line(translated)
        return admitsSource(source, language, hasFocus) && clean(translation) && source.trim() != translation.trim() &&
            MangaUnicode.codePoints(translation).any(::isLetter)
    }

    private fun admitsSource(source: String, language: String, hasFocus: Boolean): Boolean {
        if (source.length > 500 || !clean(source)) return false
        if (hasFocus) return MangaUnicode.codePoints(source).any(::isLetter)
        val text = compatibilityComposed(source)
        if (language.startsWith("en", true))
            return words.findAll(text).count { word -> word.value.any { it != 'w' && it != 'W' } } >= 3
        val count = MangaUnicode.codePoints(text).count { isLetter(it) && (it > 0xffff || it.toChar() !in "wW笑") }
        return count >= if (language.startsWith("ja") || language.startsWith("zh")) 4 else 1
    }

    fun key(text: String): String = compatibilityComposed(text)
        .filterNot { it.isWhitespace() || it.category in punctuation }
        .let { original -> original.trimEnd { it in STOPS }.ifEmpty { original } }

    fun distinct(options: List<String>): Boolean = options.size == 4 && options.all(::clean) &&
        options.map(::key).toSet().let { it.size == 4 && "" !in it }

    private val pairs = mapOf('（' to '）', '(' to ')', '「' to '」', '『' to '』', '“' to '”', '‘' to '’', '"' to '"', '\'' to '\'')
    private val explanation = Regex("""(?:（[^（）]*）|\([^()]*\))$""")

    private fun paired(text: String): String {
        val stack = mutableListOf<Pair<Char, Int>>()
        val discard = mutableSetOf<Int>()
        fun latin(i: Int) = text.getOrNull(i)?.let { it.code < 128 && it.isLetter() } == true
        text.forEachIndexed { i, char ->
            if ((char == '\'' || char == '’') && latin(i - 1) && latin(i + 1)) return@forEachIndexed
            when {
                stack.lastOrNull()?.first == char -> stack.removeAt(stack.lastIndex)
                char in pairs -> stack.add(pairs.getValue(char) to i)
                char in pairs.values -> discard.add(i)
            }
        }
        stack.forEach { discard.add(it.second) }
        return text.filterIndexed { i, _ -> i !in discard }.trim()
    }

    fun choices(answer: String, distractors: List<String>): List<String>? {
        val choices = mutableListOf(paired(answer))
        val seen = mutableSetOf(key(choices.first()))
        for (raw in distractors) {
            if (!clean(raw)) continue
            val text = paired(raw)
            val normalized = key(text)
            if (normalized.isNotEmpty() && seen.add(normalized)) choices.add(text)
            if (choices.size == 4) break
        }
        if (choices.size != 4) return null
        val stripped = choices.map { it.replace(explanation, "").trim() }
        val result = if (choices.indices.any { choices[it] == stripped[it] }) stripped else choices
        return result.takeIf(::distinct)
    }

    fun contains(source: String, focus: String): Boolean {
        val pieces = focus.split('…', '～').filter(String::isNotEmpty)
        var cursor = 0
        for (part in pieces) {
            val start = source.indexOf(part, cursor)
            if (start < 0) return false
            cursor = start + part.length
        }
        return pieces.isNotEmpty()
    }

    /** The wire envelope still has to be valid. Keep only independently parseable quiz rows. */
    fun recover(raw: String): JsonValue.Obj? {
        val body = raw.replace(Regex("\\]\\s*\\}\\s*(?:```)?\\s*$"), "")
        val array = Regex("\"x\"\\s*:\\s*\\[").find(body) ?: return null
        val starts = Regex("\\{\\s*\"(?:i|f|t|d|a|skip|ok|y)\"\\s*:").findAll(body, array.range.last + 1).map { it.range.first }.toList()
        val items = starts.mapIndexedNotNull { i, start ->
            val limit = starts.getOrNull(i + 1) ?: body.length
            val end = body.lastIndexOf('}', limit - 1)
            if (end <= start) return@mapIndexedNotNull null
            val row = StrictJson.parse(body.substring(start, end + 1)) as? JsonValue.Obj ?: return@mapIndexedNotNull null
            row.takeIf { (it["i"] as? JsonValue.Num)?.isInteger == true }
        }
        return if (items.isEmpty()) null else JsonValue.obj("x" to JsonValue.Arr(items))
    }

    fun blockedKey(source: String) =
        "quizBlocked:" + com.jerreader.shared.learning.Sha256.hex(line(source).encodeToByteArray())

    fun original(payload: JsonValue.Obj): String? {
        payload.string("source")?.let { return it }
        payload.string("sentence")?.let { shown ->
            return payload.string("blank")?.let { shown.replaceFirst("＿＿", it) } ?: shown
        }
        val parts = payload.array("parts")
        if (parts != null) {
            val order = payload.array("order") ?: return null
            return buildString {
                for (index in order) {
                    val n = (index as? JsonValue.Num)?.toLongOrNull() ?: return null
                    if (n !in 0L until parts.size.toLong()) return null
                    append((parts[n.toInt()] as? JsonValue.Str)?.value ?: return null)
                }
            }
        }
        if (payload.string("type") == "context_sense") {
            val answer = (payload["answer"] as? JsonValue.Num)?.raw?.toIntOrNull() ?: return null
            return (payload.array("options")?.getOrNull(answer) as? JsonValue.Str)?.value
        }
        return null
    }

    fun keepUnstarted(payload: JsonValue.Obj, hasFocus: Boolean = false): Boolean {
        val source = original(payload) ?: return false
        if (payload.string("y") != null) return true
        val language = if (source.all { !it.isLetter() || it.code < 128 }) "en" else "ja"
        if (!admitsSource(line(source), language, hasFocus)) return false
        if (payload.string("type") == "sentence_order") return true
        val choices = payload.array("options")?.map { (it as? JsonValue.Str)?.value ?: return false } ?: return false
        val answer = (payload["answer"] as? JsonValue.Num)?.raw?.toIntOrNull() ?: return false
        if (answer !in choices.indices) return false
        if (payload.string("type") == "context_sense") {
            return choices.size == 2 && choices.map(::key).distinct().size == 2 && choices.all(::clean)
        }
        return distinct(choices) && (payload.string("type") != "word_meaning" || admits(source, choices[answer], language, hasFocus))
    }
}

object QuizAuthorPrompt {
    const val SYSTEM = """你给中文读者出外语选择题。每行是：行号、原句、译文。每行最多出一道，只输出JSON：{"x":[...]}。
原句是乱码、识别错误、残缺，或只是应声、寒暄、玩笑短句，没有值得学的词或语法，就输出{"i":行号,"skip":"原因"}，不要硬出。
能出就先挑这句里最值得学的一处，再选最合适的题型，输出{"i":行号,"t":题型,"f":"考点","a":"正确答案","d":["错1","错2","错3"],"y":"一句话讲为什么"}：
w 问词义：f是原句里的词，a和d是中文意思。
g 问语法：f是原句里的语法形式，a和d是中文说明。
c 挖空：f是原句里的词，a等于f，d是同类的外语词，填进去意思或语法明显不对。
m 选译文：f留空，a用给出的译文，d每个只改一处事实（人物、时间、否定、动作、原因、先后），三处各不同。
f是原句里连着的一段，一字不差，不能带“…”或“～”；前后呼应的语法只写其中一段，在a里说明和什么呼应。先用w、g、c，整句没有突出考点时才用m。
错误选项要像学习者真会犯的错，但放进这句里必须不成立；近义词、换语气、换标点都不行，也不能和正确答案一样。四个选项长度、写法相近，只写意思本身，不超过15个字，不带原句里别的词的意思。
文字里需要引号时用「」，不用英文双引号。"""
    const val AUDIT = """每行是一道选择题：题目、原句、四个选项。你来做题，不计较语气和说法，列出每题说得通的选项编号，可以不止一个，也可以没有；题目本身读不懂就给空。只输出JSON：{"x":[{"i":题号,"ok":[编号]}]}"""
}

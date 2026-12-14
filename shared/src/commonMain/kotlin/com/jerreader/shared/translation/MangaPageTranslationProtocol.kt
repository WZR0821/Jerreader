package com.jerreader.shared.translation

import com.jerreader.shared.domain.LanguageCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// 2.5.0 整页翻译: a comic page's text goes to a model as numbered lines,
// `[n] 原文`, and comes back as `[n] 译文`, one per balloon or caption.
//
// Mirrors Jerreader/Core/Services/MangaPageTranslationProtocol.swift; both are
// checked against shared/parity/page_translation_protocol.json (Android:
// PageTranslationProtocolParityTest).
//
// The single-text `translate` is not used for this: it folds line breaks into
// spaces and stops at 2,000 characters. Unlike Screenreader's numbered lines
// (`NumberedLines.folded`), a tag the model leaves empty is never folded into
// the block before it: every balloon keeps its own place, and an empty or
// missing tag keeps its original text.

/** One piece of text on a comic page, in reading order. */
data class MangaPageTextBlock(
    /** Unique on the page, from 1; the tag the model answers under. */
    val number: Int,
    /**
     * The text after the reader's corrections. Line breaks inside it are
     * mechanical wraps (columns of vertical text) and are joined.
     */
    val text: String,
    /** Vertical writing. Not sent: only the layout uses it. */
    val isVertical: Boolean = false,
    /** A narration box or caption rather than a speech balloon. */
    val isCaption: Boolean = false
)

/**
 * Text before a request, sent so the model understands it and keeps the names
 * and forms of address it already used; never translated again.
 */
data class MangaPageContextLine(
    val text: String,
    /** Its translation, when there is one. */
    val translation: String? = null
)

/** A page to translate. */
data class MangaPageTranslationInput(
    val blocks: List<MangaPageTextBlock>,
    val sourceLanguage: LanguageCode,
    val targetLanguage: LanguageCode,
    val bookTitle: String? = null,
    /** The previous page's last blocks (the protocol keeps three), with their translations when the page was translated. */
    val previousPageTail: List<MangaPageContextLine> = emptyList()
)

/**
 * One request of a page translation, as sent to a model. Its lines are tagged
 * from `[1]` in every request, however far into the page it starts: models
 * tend to number from 1, and a follow-up that began at `[4]` could come back
 * renumbered and be paired wrongly.
 */
data class MangaPageTranslationRequest(
    val systemInstruction: String,
    val userContent: String,
    /** The blocks' own numbers in request order: tag `[i]` is `numbers[i - 1]`. */
    val numbers: List<Int>
) {
    /** The tags the answer should use, `1 .. numbers.size`. */
    val tags: List<Int> get() = numbers.indices.map { it + 1 }

    /** The block number of [tag], null for a tag that was not sent. */
    fun blockNumberOfTag(tag: Int): Int? = if (tag in 1..numbers.size) numbers[tag - 1] else null
}

/** A block's translation. */
data class MangaPageBlockTranslation(val number: Int, val text: String)

/** What one answer of the model gave for the numbers it was asked. */
data class MangaPageParseResult(
    /** Number → translation, for the numbers that came back with text. */
    val translations: Map<Int, String>,
    /**
     * The numbers that came back with their tag, empty ones included, in
     * request order. A tag still being written when the answer was cut is
     * not counted.
     */
    val tagged: List<Int>,
    /** The numbers that keep their original text, in request order; after a cut answer only those before the cut. */
    val missing: List<Int>,
    /** Whether enough tags came back (seven in ten) to trust the pairing; after a cut answer only the part before the cut counts. */
    val followsFormat: Boolean,
    /** After a cut answer: the numbers to ask for again, in request order. */
    val remaining: List<Int>,
    /** How many numbers were finished (with or without text) before any cut. */
    val completedCount: Int
)

/** How a page is sent: what the confirmation says before the first page. */
data class MangaPageTranslationPlan(
    val mode: Mode,
    /** Requests at the least; a retry or a cut answer's follow-up adds more. */
    val requestCount: Int,
    val blockCount: Int,
    /** Characters sent as source text (Unicode code points), context not counted. */
    val characterCount: Int
) {
    enum class Mode {
        /** The whole page in numbered requests (a model called directly, the ChatGPT plan). */
        WHOLE_PAGE,

        /** One request per block (the AI 代理, ML Kit). */
        PER_BLOCK
    }
}

/** A translated page. */
data class MangaPageTranslationResult(
    /** Number → translation for every block that got one. */
    val translations: Map<Int, String>,
    /** Blocks that keep their original text, in reading order. */
    val missing: List<Int>,
    /** Requests sent. */
    val requestCount: Int,
    val providerIdentifier: String,
    /** The cache identity of the service that answered. */
    val providerVersion: String,
    /**
     * Null when every request went through. Otherwise the failure that
     * stopped the page after some blocks were translated (a later batch cut,
     * out of format or refused, a plan or balance used up between blocks), or
     * the last failure of a block sent alone: [translations] keeps what was
     * done and [missing] the rest. With nothing translated the translation
     * throws instead.
     */
    val failure: Throwable? = null
)

/** What [MangaPageTranslationRunner] gives back before the service adds who answered. */
data class MangaPageTranslationOutcome(
    val translations: Map<Int, String>,
    val missing: List<Int>,
    val requestCount: Int,
    /** See [MangaPageTranslationResult.failure]. */
    val failure: Throwable? = null
) {
    fun result(providerIdentifier: String, providerVersion: String) = MangaPageTranslationResult(
        translations = translations,
        missing = missing,
        requestCount = requestCount,
        providerIdentifier = providerIdentifier,
        providerVersion = providerVersion,
        failure = failure
    )
}

/** One answer of the model to one request. */
data class MangaPageBatchAnswer(
    val text: String,
    /** The answer stopped before its end (a length limit, a dropped stream) after some text had arrived. */
    val cutShort: Boolean = false,
    /** What the request cost, when the provider said (2.9.0); the request itself is counted where it is sent. */
    val usage: AIUsage? = null
)

/** Failures of a page translation that are not the service's own. */
class MangaPageTranslationFailure(val kind: Kind) : Exception(kind.message) {
    enum class Kind(val message: String) {
        /** Fewer than seven in ten numbers came back, even after one more try; trying again may help. */
        FORMAT_MISMATCH("模型没有按编号返回这一页的译文，请重试。"),

        /** The answer was cut before its first block was finished, so asking again would be cut the same way. */
        CUT_SHORT("这一页的译文被截断了，请重试或换一个模型。")
    }

    override fun equals(other: Any?): Boolean = other is MangaPageTranslationFailure && other.kind == kind

    override fun hashCode(): Int = kind.hashCode()
}

/** A service that translates a comic page at once. */
interface PageTranslationService {
    /** What translating [input] takes, for the confirmation before the first page. */
    fun pageTranslationPlan(input: MangaPageTranslationInput): MangaPageTranslationPlan

    /**
     * Translates every block of [input]. [onPartial] gets blocks as their
     * translations come in, possibly on a background thread; they are
     * provisional until this returns (a retried request may give a block
     * again, a thrown failure drops them, and a result keeps only its
     * `translations`). A failure after some blocks were translated is the
     * result's `failure`, not thrown.
     */
    suspend fun translatePage(
        input: MangaPageTranslationInput,
        onPartial: ((List<MangaPageBlockTranslation>) -> Unit)?
    ): MangaPageTranslationResult

    /** Whether [error] should end 「本次阅读一直开着」; see [MangaPageTranslationPolicy]. */
    fun stopsContinuousTranslation(error: Throwable): Boolean =
        MangaPageTranslationPolicy.stopsContinuousTranslation(error)
}

// The protocol

object MangaPageTranslationProtocol {
    /** Part of the cache key of a translated page; raise it when the prompt or the parsing changes what a page's translation is. */
    const val VERSION = "manga-page-v1"

    /** A request carries at most this many source characters (code points); a longer block goes alone. */
    const val MAXIMUM_BATCH_CHARACTERS = 1_500
    const val MAXIMUM_BATCH_BLOCKS = 30

    /** Blocks before a request sent as context, with the translations they already have. */
    const val CONTEXT_BLOCK_COUNT = 3

    // Request

    /** The blocks worth sending: text joined to one line and not empty; a repeated number keeps its first block. */
    fun sendableBlocks(blocks: List<MangaPageTextBlock>): List<MangaPageTextBlock> {
        val seen = mutableSetOf<Int>()
        val result = mutableListOf<MangaPageTextBlock>()
        for (block in blocks) {
            if (block.number in seen) continue
            val text = requestText(block.text)
            if (text.isEmpty()) continue
            seen += block.number
            result += block.copy(text = text)
        }
        return result
    }

    /** [text] as one line: its lines trimmed and joined (without a space between CJK characters), runs of spaces folded to one. */
    fun requestText(text: String): String {
        var joined = ""
        for (line in lines(text)) {
            val piece = collapsedSpaces(trimmedSpaces(line))
            if (piece.isNotEmpty()) joined = joinedLine(joined, piece)
        }
        return joined
    }

    /** The sendable blocks split into requests of at most [maximumCharacters] characters and [maximumBlocks] blocks. */
    fun batches(
        blocks: List<MangaPageTextBlock>,
        maximumCharacters: Int = MAXIMUM_BATCH_CHARACTERS,
        maximumBlocks: Int = MAXIMUM_BATCH_BLOCKS
    ): List<List<MangaPageTextBlock>> {
        val result = mutableListOf<List<MangaPageTextBlock>>()
        var current = mutableListOf<MangaPageTextBlock>()
        var characters = 0
        for (block in blocks) {
            val count = codePointCount(block.text)
            if (current.isNotEmpty() && (current.size >= maximumBlocks || characters + count > maximumCharacters)) {
                result.add(current)
                current = mutableListOf()
                characters = 0
            }
            current += block
            characters += count
        }
        if (current.isNotEmpty()) result.add(current)
        return result
    }

    /**
     * The context of a request that starts at [number]: the three blocks
     * before it with the translations they already have, or the previous
     * page's last three lines for the page's first block.
     */
    fun context(
        number: Int,
        blocks: List<MangaPageTextBlock>,
        previousPageTail: List<MangaPageContextLine>,
        translations: Map<Int, String> = emptyMap()
    ): List<MangaPageContextLine> {
        val index = blocks.indexOfFirst { it.number == number }
        if (index < 0) return emptyList()
        if (index == 0) {
            return previousPageTail.takeLast(CONTEXT_BLOCK_COUNT).mapNotNull { line ->
                val text = requestText(line.text)
                if (text.isEmpty()) {
                    null
                } else {
                    MangaPageContextLine(text, line.translation?.let { requestText(it) }?.takeIf { it.isNotEmpty() })
                }
            }
        }
        return blocks.subList(maxOf(0, index - CONTEXT_BLOCK_COUNT), index).map { block ->
            MangaPageContextLine(block.text, translations[block.number])
        }
    }

    /** The request for [blocks] (sendable blocks of [input], in order). */
    fun request(
        input: MangaPageTranslationInput,
        blocks: List<MangaPageTextBlock>,
        context: List<MangaPageContextLine>
    ): MangaPageTranslationRequest {
        val source = AIReadingActionPolicy.languageName(input.sourceLanguage)
        val target = AIReadingActionPolicy.languageName(input.targetLanguage)
        val rules = mutableListOf(
            "你是漫画翻译。用户会按阅读顺序给出一页漫画里的文字，每行一条“[编号] 原文”。请把它们从${source}翻译成${target}。",
            "1. 先通读整页再翻译：这些文字来自同一页的对白气泡、旁白和说明框，前后连贯。同一人物的称呼、语气和口癖要前后一致。",
            "2. 每个编号单独翻译，译文写在同一个编号后面。一句话被拆在几个编号里时，也只翻译各自的那一部分，不要合并到一个编号，也不要留空。",
            "3. 气泡空间有限，译文长度尽量接近原文；对白要口语、自然，符合人物身份和场景。",
            "4. 拟声词和语气词译成${target}里常用的说法，没有合适说法时保留原文。",
            "5. 只输出“[编号] 译文”这样的行：每个编号一行，按编号顺序，不重复原文，不加解释、注释或其他内容。"
        )
        if (input.targetLanguage == LanguageCode.CHINESE_SIMPLIFIED) {
            rules += "6. 译文一律使用简体中文。"
        }
        if (context.isNotEmpty()) {
            rules += "<context> 里是这些文字之前的内容，已有译文的写在“→”后面。它只用来理解剧情、沿用已有的人名和称呼译法，不要翻译，也不要输出。"
        }
        rules += AIReadingActionPolicy.GUARD

        val header = mutableListOf<String>()
        input.bookTitle?.let { requestText(it) }?.takeIf { it.isNotEmpty() }?.let { header += "书名：$it" }
        if (context.isNotEmpty()) {
            val lines = context.map { line -> line.translation?.let { line.text + " → " + it } ?: line.text }
            header += "<context>\n" + lines.joinToString("\n") + "\n</context>"
        }
        val captions = blocks.indices.filter { blocks[it].isCaption }.map { "[${it + 1}]" }
        if (captions.isNotEmpty()) {
            header += "其中 " + captions.joinToString("、") + " 是旁白或说明框，其余是对白。"
        }
        val lines = blocks.indices.joinToString("\n") { "[${it + 1}] ${blocks[it].text}" }
        val user = if (header.isEmpty()) lines else header.joinToString("\n") + "\n\n" + lines
        return MangaPageTranslationRequest(
            systemInstruction = rules.joinToString("\n"),
            userContent = user,
            numbers = blocks.map { it.number }
        )
    }

    /** The page's text as one context, for a service that takes one block at a time. */
    fun pageContext(blocks: List<MangaPageTextBlock>): String = blocks.joinToString("\n") { it.text }

    fun plan(input: MangaPageTranslationInput, mode: MangaPageTranslationPlan.Mode): MangaPageTranslationPlan {
        val blocks = sendableBlocks(input.blocks)
        val characters = blocks.sumOf { codePointCount(it.text) }
        val requests = if (mode == MangaPageTranslationPlan.Mode.WHOLE_PAGE) batches(blocks).size else blocks.size
        return MangaPageTranslationPlan(mode, requests, blocks.size, characters)
    }

    /** The sendable blocks of a page that can be translated; throws when there is nothing to send or nothing to translate it into. */
    fun validatedBlocks(input: MangaPageTranslationInput): List<MangaPageTextBlock> {
        if (input.sourceLanguage == input.targetLanguage) throw TranslationFailure.UnsupportedLanguage
        val blocks = sendableBlocks(input.blocks)
        if (blocks.isEmpty()) throw TranslationFailure.EmptyInput
        return blocks
    }

    // Answer

    /** Reads a whole answer to a request for [numbers]. */
    fun parse(text: String, numbers: List<Int>, cutShort: Boolean): MangaPageParseResult {
        val parser = MangaPageStreamParser(numbers)
        parser.feed(text)
        parser.finish(cutShort)
        return parser.result(cutShort)
    }

    // Text helpers (the same on iOS)

    fun isSpace(character: Char): Boolean =
        character == ' ' || character == '\t' || character == '　' || character == ' '

    fun trimmedSpaces(text: String): String {
        var start = 0
        var end = text.length
        while (start < end && isSpace(text[start])) start++
        while (end > start && isSpace(text[end - 1])) end--
        return text.substring(start, end)
    }

    /** Runs of spaces as one ASCII space. */
    fun collapsedSpaces(text: String): String = buildString {
        var inSpace = false
        for (character in text) {
            if (isSpace(character)) {
                if (!inSpace) append(' ')
                inSpace = true
            } else {
                append(character)
                inSpace = false
            }
        }
    }

    /** CJK characters, kana and full-width forms, which join without a space; dashes and ellipses join that way too (`……` then `3万`). */
    fun isCJK(code: Int): Boolean = code in 0x2010..0x2015 || code == 0x2025 || code == 0x2026 ||
        code in 0x2E80..0x2FFF || code in 0x3000..0x30FF || code in 0x3100..0x312F || code in 0x31F0..0x31FF ||
        code in 0x3400..0x4DBF || code in 0x4E00..0x9FFF || code in 0xF900..0xFAFF || code in 0xFE30..0xFE4F ||
        code in 0xFF00..0xFFEF

    /** [next] after [text]: directly after or before a CJK character, else after a space. */
    fun joinedLine(text: String, next: String): String {
        if (text.isEmpty()) return next
        if (next.isEmpty()) return text
        return if (isCJK(text.last().code) || isCJK(next.first().code)) text + next else "$text $next"
    }

    /** The lines of [text], split at LF, CR or CRLF. */
    fun lines(text: String): List<String> {
        val result = mutableListOf<String>()
        val line = StringBuilder()
        var afterCarriageReturn = false
        for (character in text) {
            when (character) {
                '\n' -> {
                    if (afterCarriageReturn) {
                        afterCarriageReturn = false
                        continue
                    }
                    result += line.toString()
                    line.clear()
                }
                '\r' -> {
                    afterCarriageReturn = true
                    result += line.toString()
                    line.clear()
                }
                else -> {
                    afterCarriageReturn = false
                    line.append(character)
                }
            }
        }
        result += line.toString()
        return result
    }

    /** Unicode code points, as Swift counts `unicodeScalars`. */
    fun codePointCount(text: String): Int {
        var count = 0
        var index = 0
        while (index < text.length) {
            val character = text[index]
            index += if (character.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) 2 else 1
            count++
        }
        return count
    }
}

// Reading an answer while it arrives

/**
 * Reads a model's numbered answer piece by piece and hands on each block once
 * it is finished: when the next tag or a blank line begins, or the answer
 * ends.
 *
 * A tag starts a line (after spaces) and is either a bracketed number, `[1]`
 * `［1］` `【1】` `〔1〕` `(1)` `（1）`, or a number followed by `.` `．` `、`
 * `:` `：` `)` `）` and not by a digit (`1.5` and `1:30` are text). Digits may
 * be full-width; at most four. The first tag decides which of the two kinds
 * the answer uses; the other kind is then ordinary text. After a bracketed tag
 * a `:` or `：` is dropped. Lines after a tag, up to a blank line, continue its
 * text; other lines (an introduction, a closing remark after a blank line,
 * code fences) are left out. A repeated number keeps its first text; a number
 * that was not asked for is left out with its lines. A request for one block
 * whose answer has no tag at all takes the whole answer as that block's text.
 */
class MangaPageStreamParser(val numbers: List<Int>) {
    private enum class TagKind { BRACKETED, PLAIN }

    private class Tag(val kind: TagKind, val number: Int, val rest: String, val consumedAll: Boolean)

    private val asked = numbers.toSet()
    private val line = StringBuilder()
    private var afterCarriageReturn = false
    private var kind: TagKind? = null

    /** The number whose text is being read; null between blocks and while skipping the lines of a tag that is not used. */
    private var current: Int? = null
    private var currentText = ""
    private val tags = mutableListOf<Int>()
    private val completed = mutableSetOf<Int>()
    private val translations = LinkedHashMap<Int, String>()

    /** Every non-blank line, for a one-block answer without tags. */
    private val plainLines = mutableListOf<String>()

    /** The whole text fed so far, for [update]. */
    private val fed = StringBuilder()
    private var finished = false

    /**
     * Reads the answer so far, given whole each time (as a streamed answer's
     * partial text is); only what was added since the last call is read.
     * Text that does not continue what was read is left for the final parse.
     */
    fun update(fullText: String): List<MangaPageBlockTranslation> {
        if (finished || !fullText.startsWith(fed)) return emptyList()
        return feed(fullText.substring(fed.length))
    }

    /** Reads the next piece of the answer; returns the blocks it finished. */
    fun feed(piece: String): List<MangaPageBlockTranslation> {
        if (finished) return emptyList()
        fed.append(piece)
        val finishedBlocks = mutableListOf<MangaPageBlockTranslation>()
        for (character in piece) {
            when (character) {
                '\n' -> {
                    if (afterCarriageReturn) {
                        afterCarriageReturn = false
                        continue
                    }
                    finishedBlocks += takeLine()
                }
                '\r' -> {
                    afterCarriageReturn = true
                    finishedBlocks += takeLine()
                }
                else -> {
                    afterCarriageReturn = false
                    line.append(character)
                }
            }
        }
        // A line still being written that already starts with a tag finishes
        // the block before it. `2.` alone could still become `2.5`, so a
        // plain tag needs something after it first.
        if (current != null) {
            val tag = tag(MangaPageTranslationProtocol.trimmedSpaces(line.toString()))
            if (tag != null && (tag.kind == TagKind.BRACKETED || !tag.consumedAll)) {
                finishedBlocks += finishCurrent()
            }
        }
        return finishedBlocks
    }

    /** Ends the answer. A cut answer drops the block it was writing. */
    fun finish(cutShort: Boolean): List<MangaPageBlockTranslation> {
        if (finished) return emptyList()
        val finishedBlocks = mutableListOf<MangaPageBlockTranslation>()
        if (line.isNotEmpty()) finishedBlocks += takeLine()
        if (cutShort) {
            current?.let { unfinished ->
                tags.remove(unfinished)
                current = null
                currentText = ""
            }
        } else {
            finishedBlocks += finishCurrent()
            val only = numbers.singleOrNull()
            if (only != null && kind == null) {
                val text = plainLines.fold("") { joined, next -> MangaPageTranslationProtocol.joinedLine(joined, next) }
                completed += only
                tags += only
                if (text.isNotEmpty()) {
                    translations[only] = text
                    finishedBlocks += MangaPageBlockTranslation(only, text)
                }
            }
        }
        finished = true
        return finishedBlocks
    }

    fun result(cutShort: Boolean): MangaPageParseResult {
        val tagSet = tags.toSet()
        val taggedInOrder = numbers.filter { it in tagSet }
        var remaining = emptyList<Int>()
        var answered = numbers
        if (cutShort) {
            val lastIndex = numbers.indexOfLast { it in completed }
            answered = numbers.subList(0, lastIndex + 1)
            remaining = numbers.drop(lastIndex + 1).filter { translations[it] == null }
        }
        val answeredTags = answered.count { it in tagSet }
        val follows = if (answered.isEmpty()) !cutShort else answeredTags * 10 >= answered.size * 7
        return MangaPageParseResult(
            translations = LinkedHashMap(translations),
            tagged = taggedInOrder,
            missing = answered.filter { translations[it] == null },
            followsFormat = follows,
            remaining = remaining,
            completedCount = completed.size
        )
    }

    // Lines

    private fun takeLine(): List<MangaPageBlockTranslation> {
        val text = MangaPageTranslationProtocol.trimmedSpaces(line.toString())
        line.clear()
        if (text.isEmpty() || text.startsWith("```")) return finishCurrent()
        plainLines += text
        val tag = tag(text)
        if (tag != null) {
            val finishedBlocks = finishCurrent()
            if (kind == null) kind = tag.kind
            if (tag.number in asked && tag.number !in tags) {
                tags += tag.number
                current = tag.number
                currentText = tag.rest
            }
            return finishedBlocks
        }
        if (current != null) {
            currentText = MangaPageTranslationProtocol.joinedLine(currentText, text)
        }
        return emptyList()
    }

    private fun finishCurrent(): List<MangaPageBlockTranslation> {
        val number = current ?: return emptyList()
        current = null
        completed += number
        val text = MangaPageTranslationProtocol.trimmedSpaces(currentText)
        currentText = ""
        if (text.isEmpty()) return emptyList()
        translations[number] = text
        return listOf(MangaPageBlockTranslation(number, text))
    }

    // Tags

    /** The tag at the start of a trimmed line, of the answer's kind once it has one. */
    private fun tag(text: String): Tag? {
        if (text.isEmpty()) return null
        val first = text[0]
        if (first in OPENINGS && kind != TagKind.PLAIN) {
            var index = 1
            var value = 0
            while (index < text.length && index <= 4) {
                val digit = digit(text[index]) ?: break
                value = value * 10 + digit
                index++
            }
            if (index == 1 || index >= text.length || text[index] !in CLOSINGS) return null
            index++
            val consumedAll = index == text.length
            var rest = text.substring(index)
            if (rest.startsWith(":") || rest.startsWith("：")) rest = rest.substring(1)
            return Tag(TagKind.BRACKETED, value, MangaPageTranslationProtocol.trimmedSpaces(rest), consumedAll)
        }
        if (kind == TagKind.BRACKETED || digit(first) == null) return null
        var index = 0
        var value = 0
        while (index < text.length) {
            val digit = digit(text[index]) ?: break
            if (index >= 4) return null
            value = value * 10 + digit
            index++
        }
        if (index >= text.length || text[index] !in PLAIN_DELIMITERS) return null
        index++
        if (index < text.length && digit(text[index]) != null) return null
        val consumedAll = index == text.length
        return Tag(TagKind.PLAIN, value, MangaPageTranslationProtocol.trimmedSpaces(text.substring(index)), consumedAll)
    }

    private companion object {
        val OPENINGS = setOf('[', '［', '【', '〔', '(', '（')
        val CLOSINGS = setOf(']', '］', '】', '〕', ')', '）')
        val PLAIN_DELIMITERS = setOf('.', '．', '、', ':', '：', ')', '）')

        fun digit(character: Char): Int? = when (character) {
            in '0'..'9' -> character - '0'
            in '０'..'９' -> character - '０'
            else -> null
        }
    }
}

// Sending a page

/**
 * Translates a page in numbered requests: batches of the page in reading
 * order, one more try when an answer does not follow the numbering, and
 * follow-up requests for the blocks after a cut. `send` makes one request and
 * calls `onText` with the answer so far while it arrives; an answer that stops
 * early after some text comes back with `cutShort`.
 */
object MangaPageTranslationRunner {
    /** Follow-up requests one batch may need after cut answers. */
    const val MAXIMUM_FOLLOW_UPS = 3

    /** Further tries of a request whose answer did not follow the numbering. */
    const val FORMAT_RETRIES = 1

    /**
     * A failure after some blocks were translated (a later batch, or a
     * follow-up, cut, out of format or refused) ends the page there: what was
     * translated comes back with the failure as `failure`, so blocks already
     * paid for are kept. With nothing translated it is thrown; a cancellation
     * always is.
     */
    suspend fun run(
        input: MangaPageTranslationInput,
        onPartial: ((List<MangaPageBlockTranslation>) -> Unit)?,
        send: suspend (request: MangaPageTranslationRequest, onText: (String) -> Unit) -> MangaPageBatchAnswer
    ): MangaPageTranslationOutcome {
        val blocks = MangaPageTranslationProtocol.validatedBlocks(input)
        val translations = LinkedHashMap<Int, String>()
        var requestCount = 0
        try {
            for (batch in MangaPageTranslationProtocol.batches(blocks)) {
                var pending = batch
                var retriesLeft = FORMAT_RETRIES
                var followUpsLeft = MAXIMUM_FOLLOW_UPS
                while (pending.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    val request = MangaPageTranslationProtocol.request(
                        input,
                        pending,
                        MangaPageTranslationProtocol.context(
                            pending.first().number, blocks, input.previousPageTail, translations
                        )
                    )
                    val stream = MangaPageStreamBox(request)
                    requestCount += 1
                    val answer = send(request) { text ->
                        val finishedBlocks = stream.update(text)
                        if (finishedBlocks.isNotEmpty()) onPartial?.invoke(finishedBlocks)
                    }
                    currentCoroutineContext().ensureActive()
                    val parsed = MangaPageTranslationProtocol.parse(answer.text, request.tags, answer.cutShort)
                    if (answer.cutShort && parsed.completedCount == 0) {
                        throw MangaPageTranslationFailure(MangaPageTranslationFailure.Kind.CUT_SHORT)
                    }
                    if (!parsed.followsFormat) {
                        if (retriesLeft > 0) {
                            retriesLeft -= 1
                            continue
                        }
                        throw MangaPageTranslationFailure(MangaPageTranslationFailure.Kind.FORMAT_MISMATCH)
                    }
                    // Blocks the stream did not hand on, or handed on differently.
                    val shown = stream.shown()
                    val late = request.tags.mapNotNull { tag ->
                        val text = parsed.translations[tag] ?: return@mapNotNull null
                        val number = request.blockNumberOfTag(tag) ?: return@mapNotNull null
                        if (shown[number] == text) null else MangaPageBlockTranslation(number, text)
                    }
                    if (late.isNotEmpty()) onPartial?.invoke(late)
                    for ((tag, text) in parsed.translations) {
                        val number = request.blockNumberOfTag(tag) ?: continue
                        if (number !in translations) translations[number] = text
                    }
                    if (!answer.cutShort || parsed.remaining.isEmpty() || followUpsLeft <= 0) break
                    followUpsLeft -= 1
                    val remaining = parsed.remaining.mapNotNull(request::blockNumberOfTag).toSet()
                    pending = pending.filter { it.number in remaining }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (translations.isEmpty()) throw error
            return MangaPageTranslationOutcome(translations, missingNumbers(input.blocks, translations), requestCount, error)
        }
        return MangaPageTranslationOutcome(translations, missingNumbers(input.blocks, translations), requestCount)
    }

    /** Every block of the page without a translation, in reading order. */
    fun missingNumbers(blocks: List<MangaPageTextBlock>, translations: Map<Int, String>): List<Int> {
        val seen = mutableSetOf<Int>()
        return blocks.mapNotNull { block ->
            if (translations[block.number] == null && seen.add(block.number)) block.number else null
        }
    }
}

/**
 * The stream parser of one request, fed by the callback that reads its
 * streamed answer; hands blocks on under their own numbers. One request's
 * callbacks come one after another, and the runner reads [shown] only after
 * the request has returned.
 */
class MangaPageStreamBox(private val request: MangaPageTranslationRequest) {
    private val parser = MangaPageStreamParser(request.tags)
    private val handedOn = LinkedHashMap<Int, String>()

    /** Reads the whole answer so far; returns the blocks it finished. */
    fun update(fullText: String): List<MangaPageBlockTranslation> {
        val finishedBlocks = parser.update(fullText).mapNotNull { block ->
            request.blockNumberOfTag(block.number)?.let { MangaPageBlockTranslation(it, block.text) }
        }
        finishedBlocks.forEach { handedOn[it.number] = it.text }
        return finishedBlocks
    }

    /** What was handed on so far. */
    fun shown(): Map<Int, String> = LinkedHashMap(handedOn)
}

/**
 * Translates a page one block at a time, for a service without numbered
 * requests (the AI 代理, ML Kit). [translate] gets a block and the whole
 * page's text as context. A failure that stops continuous translation
 * ([isStop]) ends the page at that block: nothing more is sent, and the blocks
 * done so far come back with it as `failure` (with none done it is thrown).
 * Any other failure leaves its block in the original text and the page goes
 * on, with the last such failure as `failure`, unless every block failed,
 * which throws it. A cancellation is always thrown.
 */
object MangaPagePerBlockTranslator {
    suspend fun run(
        input: MangaPageTranslationInput,
        onPartial: ((List<MangaPageBlockTranslation>) -> Unit)?,
        isStop: (Throwable) -> Boolean = MangaPageTranslationPolicy::stopsContinuousTranslation,
        translate: suspend (block: MangaPageTextBlock, pageContext: String) -> String
    ): MangaPageTranslationOutcome {
        val blocks = MangaPageTranslationProtocol.validatedBlocks(input)
        val context = MangaPageTranslationProtocol.pageContext(blocks)
        val translations = LinkedHashMap<Int, String>()
        var lastError: Throwable? = null
        var requestCount = 0
        for (block in blocks) {
            currentCoroutineContext().ensureActive()
            requestCount += 1
            try {
                val text = translate(block, context).trim()
                if (text.isEmpty()) continue
                translations[block.number] = text
                onPartial?.invoke(listOf(MangaPageBlockTranslation(block.number, text)))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                lastError = error
                if (isStop(error)) break
            }
        }
        if (translations.isEmpty()) lastError?.let { throw it }
        return MangaPageTranslationOutcome(
            translations,
            MangaPageTranslationRunner.missingNumbers(input.blocks, translations),
            requestCount,
            lastError
        )
    }
}

// Refusals of a model provider

/** How a model provider's refusal reads (2.5.0); iOS `AIProviderFailureKind`, the same words. */
enum class ProviderFailureKind(
    /** iOS `AIProviderFailureKind.rawValue`. */
    val id: String,
    /** [MangaPageTranslationPolicy.failureCategory] of a refusal of this kind. */
    val category: String
) {
    /** 401, 403, or a code like `authentication_error`: the key or sign-in does not work. */
    AUTHENTICATION("authentication", "auth"),

    /**
     * 402, 429, or a code like `insufficient_quota`, `rate_limit_exceeded`,
     * `billing_hard_limit_reached`, `RESOURCE_EXHAUSTED`: the balance, quota or
     * rate is used up, and asking again soon does not help.
     */
    LIMIT("limit", "quota"),

    /** 400, 404, 405, 415, 422, or a code like `model_not_found`: the address, model or request format. */
    CONFIGURATION("configuration", "config"),

    /** Anything else, a server error above all: it may pass. */
    UNAVAILABLE("unavailable", "unavailable")
}

/**
 * Reads a refusal from its HTTP status and the error code it names (in the
 * body of a refused request, or in an error event of a stream that began with
 * 2xx); iOS `AIProviderFailureKind.classify`, checked against the
 * `providerFailures` of shared/parity/page_translation_protocol.json.
 */
object ProviderFailureRules {
    /** Words of an error code (lowercased) that mean a used-up balance, quota or rate. */
    val LIMIT_WORDS = listOf(
        "quota", "rate_limit", "ratelimit", "rate-limit", "billing", "balance",
        "resource_exhausted", "too_many_requests", "usage_limit"
    )

    private val AUTHENTICATION_CODES = setOf(
        "authentication_error", "invalid_api_key", "permission_error", "UNAUTHENTICATED", "PERMISSION_DENIED"
    )
    private val CONFIGURATION_CODES = setOf(
        "invalid_request_error", "not_found_error", "model_not_found", "INVALID_ARGUMENT", "NOT_FOUND"
    )

    /** [errorCode] decides first when it names a limit; then the status; without a status the code alone. */
    fun kind(statusCode: Int?, errorCode: String?): ProviderFailureKind {
        val code = errorCode?.trim().orEmpty()
        val lowered = code.lowercase()
        if (LIMIT_WORDS.any { it in lowered }) return ProviderFailureKind.LIMIT
        if (statusCode != null) {
            return when (statusCode) {
                402, 429 -> ProviderFailureKind.LIMIT
                401, 403 -> ProviderFailureKind.AUTHENTICATION
                400, 404, 405, 415, 422 -> ProviderFailureKind.CONFIGURATION
                else -> ProviderFailureKind.UNAVAILABLE
            }
        }
        return when (code) {
            in AUTHENTICATION_CODES -> ProviderFailureKind.AUTHENTICATION
            in CONFIGURATION_CODES -> ProviderFailureKind.CONFIGURATION
            else -> ProviderFailureKind.UNAVAILABLE
        }
    }
}

/**
 * What a model provider's refusal said (2.5.0): its [kind], HTTP status and
 * error code. The app keeps it as the cause of the
 * [TranslationFailure.ProviderRejected] it throws, so the reader still sees
 * the provider's own words while [MangaPageTranslationPolicy] can tell a key
 * that does not work or a used-up balance from a passing failure.
 */
class ProviderFailureDetails(
    val kind: ProviderFailureKind,
    /** The HTTP status, null for an error event in a stream or a refusal without one. */
    val statusCode: Int? = null,
    /** The error code the provider named, if any. */
    val errorCode: String? = null
) : Exception("provider refusal: " + kind.id) {
    companion object {
        /** The details of a refusal with [statusCode] and [errorCode], read by [ProviderFailureRules]. */
        fun of(statusCode: Int?, errorCode: String?): ProviderFailureDetails =
            ProviderFailureDetails(ProviderFailureRules.kind(statusCode, errorCode), statusCode, errorCode)
    }
}

object MangaPageTranslationPolicy {
    /**
     * Whether [error] should end 「本次阅读一直开着」: settings that do not
     * work, a language pair or on-device model that cannot be used, and a
     * refusal whose [ProviderFailureDetails] say the key, the settings or a
     * used-up balance, quota or rate (2.5.0; 401/403, 400/404/405/415/422,
     * 402/429 or a quota, rate or billing code). A passing failure, a cut
     * answer or one that ignored the numbering only fails its page. The app
     * adds the ChatGPT plan's stops (out of quota, signed out, refused) in
     * `ConfiguredTranslationService`.
     */
    fun stopsContinuousTranslation(error: Throwable): Boolean = when (error) {
        is TranslationFailure.ConfigurationMissing,
        is TranslationFailure.InvalidConfiguration,
        is TranslationFailure.AIModelNotReady,
        is TranslationFailure.UnsupportedLanguage,
        is TranslationFailure.LocalModelsMissing -> true
        is TranslationFailure.ProviderRejected -> providerFailureKind(error).let {
            it != null && it != ProviderFailureKind.UNAVAILABLE
        }
        else -> false
    }

    /**
     * What kind of failure [error] is, as a fixed word for telling two
     * failures apart ("the same failure on two pages in a row"): "network",
     * "timeout", "format" (out of format or cut), "auth", "quota", "config",
     * "language", "unavailable" or "other". Never the error's text, which may
     * carry a time, a status or a request id. iOS has the same words for the
     * same failures.
     */
    fun failureCategory(error: Throwable): String {
        providerFailureKind(error)?.let { return it.category }
        return when (error) {
            is MangaPageTranslationFailure -> "format"
            is TranslationFailure.ConfigurationMissing,
            is TranslationFailure.InvalidConfiguration,
            is TranslationFailure.AIModelNotReady -> "config"
            is TranslationFailure.UnsupportedLanguage,
            is TranslationFailure.LocalModelsMissing -> "language"
            is TranslationFailure.ServiceUnavailable -> "unavailable"
            is TranslationFailure -> "other"
            else -> {
                val name = error::class.simpleName.orEmpty()
                when {
                    "Timeout" in name || "TimedOut" in name -> "timeout"
                    name.endsWith("IOException") || name.endsWith("SocketException") ||
                        name == "UnknownHostException" || name == "ConnectException" ||
                        name.startsWith("SSL") -> "network"
                    else -> "other"
                }
            }
        }
    }

    /**
     * The kind of a provider's refusal, when the service kept its
     * [ProviderFailureDetails] (the cause of [error], or of a copy of it).
     */
    fun providerFailureKind(error: Throwable): ProviderFailureKind? {
        var current: Throwable? = error
        repeat(4) {
            val here = current ?: return null
            if (here is ProviderFailureDetails) return here.kind
            current = here.cause?.takeIf { it !== here }
        }
        return null
    }
}

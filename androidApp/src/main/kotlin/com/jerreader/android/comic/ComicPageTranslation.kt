package com.jerreader.android.comic

import com.jerreader.shared.domain.LanguageCode
import com.jerreader.shared.manga.MangaEraseSpan
import com.jerreader.shared.manga.MangaGrayImage
import com.jerreader.shared.manga.MangaPixelRect
import com.jerreader.shared.manga.MangaTextLanguage
import com.jerreader.shared.manga.MangaTextPolicy
import com.jerreader.shared.translation.MangaPageContextLine
import com.jerreader.shared.translation.MangaPageTranslationProtocol
import com.jerreader.shared.translation.MangaPageTranslationPlan
import java.security.MessageDigest

// 2.5.0 整页翻译: what a comic page's reading gives the whole-page translation,
// and the rules that pick and number its blocks. Plain Kotlin, so the rules are
// tested without a device (ComicPageTranslationPolicyTest). The drawing is in
// ComicPageTranslationRenderer, the flow in ComicPageTranslationController.

/**
 * What erasing one block's text needs, taken from the page analysis when the
 * block was read (the analysis is dropped once three newer pages are read).
 * Everything is on the analysis grid; the renderer resamples it to the page
 * picture, whatever its size.
 */
class ComicEraseSnapshot(
    /** The balloon and a few pixels round it, analysis pixels, half-open. */
    val span: MangaEraseSpan,
    /** 1 on the block's strokes, furigana included, over [span]. */
    val ink: ByteArray,
    /** 1 inside the balloon or caption box (the outline is not), over [span]. */
    val interior: ByteArray,
    /** One em of the source lettering, analysis pixels. */
    val em: Double,
    /** The glyphs' own box, furigana left out, analysis pixels (both ends included). */
    val textBounds: MangaPixelRect,
    val isVertical: Boolean
)

/** One balloon or caption box of a page as 整页翻译 read it. */
class ComicPageScanBlock(
    /** The balloon in unit coordinates of the page: what 改字 and 这不是字 are kept under. */
    val bounds: ComicUnitRect,
    /** The same on the analysis grid, for the reading order. */
    val pixelBounds: MangaPixelRect,
    /** What was read, before the reader's corrections; null when nothing believable was. */
    val block: MangaReadBlock?,
    /** A page number or a running head, never translated. */
    val isFurniture: Boolean = false,
    /** A black caption box, read on the inverted page. */
    val isInverted: Boolean = false,
    /** Null for a block the page cannot be erased under. */
    val erase: ComicEraseSnapshot? = null
)

/** A page read for 整页翻译, its blocks in the order they were found. */
class ComicPageScan(
    val page: Int,
    /** The page picture's fingerprint ([ComicPageTranslationPolicy.fingerprint]); its translations are kept under it. */
    val fingerprint: String,
    val analysisWidth: Int,
    val analysisHeight: Int,
    val blocks: List<ComicPageScanBlock>
)

/** One block to translate, in reading order. */
data class ComicPageTranslationItem(
    /** From 1, in reading order: the number it is sent under. */
    val number: Int,
    /** [ComicPageBlockKey]: its place and its text after corrections. */
    val key: String,
    val bounds: ComicUnitRect,
    /** After the reader's 改字. */
    val text: String,
    val isVertical: Boolean,
    /** A narration box rather than a speech balloon (sent as a hint). */
    val isCaption: Boolean,
    /** Its place in [ComicPageScan.blocks]. */
    val scanIndex: Int,
    /** The language its text was judged in (after 改字, the corrected text's). */
    val language: LanguageCode = LanguageCode.JAPANESE
)

/** The language a comic block is translated from (iOS `MangaTextLanguage.translationLanguage`). */
internal val MangaTextLanguage.translationLanguage: LanguageCode
    get() = when (this) {
        MangaTextLanguage.JAPANESE -> LanguageCode.JAPANESE
        MangaTextLanguage.CHINESE -> LanguageCode.CHINESE_SIMPLIFIED
        MangaTextLanguage.ENGLISH -> LanguageCode.ENGLISH
    }

object ComicPageTranslationPolicy {
    /** The thumbnail a page's fingerprint is taken of, [FINGERPRINT_SIDE] cells a side. */
    private const val FINGERPRINT_SIDE = 32

    /**
     * The fingerprint of a page picture (the analysis image): a 32 x 32
     * thumbnail of mean greys, each cut to 32 levels, hashed. The same
     * picture always gives the same fingerprint, so a translation is found
     * again by what the page shows, not by its number (a book made again
     * may number its pages differently).
     */
    fun fingerprint(image: MangaGrayImage): String {
        val side = FINGERPRINT_SIDE
        val width = image.width
        val height = image.height
        val sums = LongArray(side * side)
        val counts = IntArray(side * side)
        if (width > 0 && height > 0) {
            val pixels = image.pixels
            for (y in 0 until height) {
                val row = (y.toLong() * side / height).toInt() * side
                val offset = y * width
                for (x in 0 until width) {
                    val cell = row + (x.toLong() * side / width).toInt()
                    sums[cell] += (pixels[offset + x].toInt() and 0xFF).toLong()
                    counts[cell] += 1
                }
            }
        }
        val levels = ByteArray(side * side + 1)
        for (cell in 0 until side * side) {
            val mean = if (counts[cell] > 0) (sums[cell] / counts[cell]).toInt() else 255
            levels[cell] = (mean shr 3).toByte()
        }
        // Portrait or landscape, so a page and its spread never share one.
        levels[side * side] = if (width >= height) 1 else 0
        val digest = MessageDigest.getInstance("SHA-256").digest(levels)
        return digest.take(16).joinToString("") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }

    /**
     * Whether a box read for 整页翻译 takes part (2.5.0, as iOS): something
     * believable was read in it ([isPlausible], the shared
     * `MangaTextPolicy.isPlausiblePageText`: geometry takes faces and clothes
     * for balloons too, only reading tells them apart), in full (a block read
     * only in part is left to a tap), and it is no page number or sound
     * effect. A block the reader corrected ([corrected]) takes part with its
     * correction, whatever was read. Boxes the reader said are not text are
     * left out before this, and never read.
     */
    fun isCandidate(
        block: MangaReadBlock?,
        isFurniture: Boolean,
        corrected: String?,
        isPlausible: ((String, LanguageCode?) -> Boolean)? = null
    ): Boolean {
        if (block == null || isFurniture || block.isSoundEffect) return false
        if (!corrected.isNullOrBlank()) return true
        if (block.text.isBlank() || block.isPartial) return false
        // 2.9.0: by default the block's own judgement (its language; in a
        // short balloon one letter and marks are believed too).
        return if (isPlausible == null) block.isPlausiblePageText else isPlausible(block.text, block.language.translationLanguage)
    }

    /** What a card or the page says of a block already in the target language when that is Chinese (2.9.0, the same four words on iOS). */
    const val ALREADY_CHINESE = "已是中文"

    /**
     * Whether a block is already Chinese for a translation into [target]
     * (2.9.0): the language it was judged in ([MangaReadBlock.resolvedLanguage],
     * whether the book says so or its own script did) and the target are both
     * simplified Chinese. Its card shows the reading as it is, marked
     * [ALREADY_CHINESE], and no request is made.
     */
    fun isAlreadyChinese(language: LanguageCode, target: LanguageCode): Boolean =
        language == LanguageCode.CHINESE_SIMPLIFIED && target == LanguageCode.CHINESE_SIMPLIFIED

    /** [isAlreadyChinese] for the language a block was judged in. */
    fun isAlreadyChinese(language: MangaTextLanguage, target: LanguageCode): Boolean =
        isAlreadyChinese(language.translationLanguage, target)

    /**
     * Whether a block's text is already in the language the page is
     * translated into: it is neither sent nor erased nor drawn over, and the
     * picture keeps it as it is (2.9.0; 已是中文 when that is Chinese).
     */
    fun isAlreadyInTarget(language: LanguageCode, target: LanguageCode): Boolean = language == target

    /**
     * Whether 整页翻译 takes the erasing masks of a block: it is a
     * [isCandidate] and its text is not already in [target] (2.9.0). Without
     * the masks the block is never wiped or re-set.
     */
    fun wantsErase(
        block: MangaReadBlock?,
        isFurniture: Boolean,
        corrected: String?,
        language: LanguageCode,
        target: LanguageCode?
    ): Boolean = isCandidate(block, isFurniture, corrected) && (target == null || !isAlreadyInTarget(language, target))

    /**
     * The blocks of [scan] to translate, in reading order and numbered from
     * 1, their text corrected ([isCandidate] says which), each with the
     * language its text is in ([languageOf]; by default what the reading
     * was judged in). Blocks the reader said are not text are left out.
     */
    fun items(
        scan: ComicPageScan,
        rightToLeft: Boolean,
        isNotText: (ComicUnitRect) -> Boolean,
        correction: (bounds: ComicUnitRect, recognized: String) -> String?,
        languageOf: (block: MangaReadBlock, text: String) -> LanguageCode = { block, _ -> block.language.translationLanguage },
        isPlausible: ((String, LanguageCode?) -> Boolean)? = null
    ): List<ComicPageTranslationItem> {
        val kept = ArrayList<Triple<Int, ComicPageScanBlock, String?>>()
        scan.blocks.forEachIndexed { index, candidate ->
            val block = candidate.block ?: return@forEachIndexed
            if (isNotText(candidate.bounds)) return@forEachIndexed
            val corrected = correction(candidate.bounds, block.text)?.trim()?.takeIf(String::isNotEmpty)
            if (!isCandidate(block, candidate.isFurniture, corrected, isPlausible)) return@forEachIndexed
            kept += Triple(index, candidate, corrected)
        }
        if (kept.isEmpty()) return emptyList()
        val order = MangaTextPolicy.readingOrder(kept.map { it.second.pixelBounds }, rightToLeft)
        return order.mapIndexed { rank, position ->
            val (index, candidate, corrected) = kept[position]
            val read = checkNotNull(candidate.block)
            val text = corrected ?: read.text
            ComicPageTranslationItem(
                number = rank + 1,
                key = ComicPageBlockKey.make(candidate.bounds, text),
                bounds = candidate.bounds,
                text = text,
                isVertical = read.isVertical,
                isCaption = candidate.isInverted,
                scanIndex = index,
                language = languageOf(read, text)
            )
        }
    }

    /**
     * The language a page is translated from (2.5.0, as iOS): the one fixed
     * in the settings ([fixed]); otherwise the one most of the page's blocks
     * are in, blocks already in [target] not counted (they are skipped, see
     * [pending]); ties go to the one that comes first in reading order. Null
     * when every block is already in [target].
     */
    fun sourceLanguage(
        fixed: LanguageCode?,
        items: List<ComicPageTranslationItem>,
        target: LanguageCode
    ): LanguageCode? {
        if (fixed != null) return fixed
        val counts = LinkedHashMap<LanguageCode, Int>()
        items.forEach { item -> if (item.language != target) counts[item.language] = (counts[item.language] ?: 0) + 1 }
        var best: LanguageCode? = null
        var bestCount = 0
        // LinkedHashMap: reading order of first appearance, so the first of equals wins.
        counts.forEach { (language, count) ->
            if (count > bestCount) {
                best = language
                bestCount = count
            }
        }
        return best
    }

    /**
     * The block keys [before] had and [after] no longer has: a corrected
     * block's old key, a block marked as not text. Only these translations
     * are forgotten; every other block keeps its own.
     */
    fun staleKeys(before: List<ComicPageTranslationItem>, after: List<ComicPageTranslationItem>): Set<String> =
        before.map { it.key }.toSet() - after.map { it.key }.toSet()

    /**
     * The blocks with no translation yet: all that is sent. With [target],
     * a block already in that language is left as it is, never sent.
     */
    fun pending(
        items: List<ComicPageTranslationItem>,
        translated: Set<String>,
        target: LanguageCode? = null
    ): List<ComicPageTranslationItem> =
        items.filter { it.key !in translated && (target == null || it.language != target) }

    /**
     * The card's block among [items]: the same box (overlapping by half its
     * union, as the comic state matches boxes) reading the same text.
     */
    fun item(items: List<ComicPageTranslationItem>, bounds: ComicUnitRect, text: String): ComicPageTranslationItem? {
        val wanted = MangaPageTranslationProtocol.requestText(text)
        return items.firstOrNull { sameBlock(it.bounds, bounds) && MangaPageTranslationProtocol.requestText(it.text) == wanted }
    }

    /** Whether two unit rectangles are the same box: an overlap of at least half their union. */
    fun sameBlock(a: ComicUnitRect, b: ComicUnitRect): Boolean {
        val left = maxOf(a.x, b.x)
        val top = maxOf(a.y, b.y)
        val right = minOf(a.x + a.width, b.x + b.width)
        val bottom = minOf(a.y + a.height, b.y + b.height)
        if (right <= left || bottom <= top) return false
        val shared = (right - left) * (bottom - top)
        val union = a.width * a.height + b.width * b.height - shared
        return union > 0.0 && shared / union >= 0.5
    }

    /** The last three blocks of a page, with their translations, as the next page's context. */
    fun tail(items: List<ComicPageTranslationItem>, translations: Map<String, String>): List<MangaPageContextLine> =
        items.takeLast(CONTEXT_LINES).map { MangaPageContextLine(it.text, translations[it.key]) }

    private const val CONTEXT_LINES = 3

    /**
     * The confirmation's text (2.5.0, the same words on iOS). [providerName]
     * is the AI service's name, null for on-device translation; [plan] is
     * left out while the page has not been read yet.
     */
    fun confirmationMessage(providerName: String?, plan: MangaPageTranslationPlan?): String {
        if (providerName == null) return "用本机翻译这一页识别出的文字，不消耗 token。"
        val base = "会把这一页识别出的文字发给 $providerName，会消耗 AI 的 token；只发文字，不发图片。"
        val line = plan?.takeIf { it.blockCount > 0 }?.let(::planLine) ?: return base
        return "$base$line。"
    }

    /** 约 M 字，1 次请求 for a page sent at once; 共 N 段，会发 N 次请求 for one request a block. */
    fun planLine(plan: MangaPageTranslationPlan): String = when (plan.mode) {
        MangaPageTranslationPlan.Mode.WHOLE_PAGE -> "约 ${plan.characterCount} 字，${plan.requestCount} 次请求"
        MangaPageTranslationPlan.Mode.PER_BLOCK -> "共 ${plan.blockCount} 段，会发 ${plan.requestCount} 次请求"
    }

    // Words (the same on iOS)

    const val FAILURE_MESSAGE = "这一页没翻成，可以再试一次"
    const val SESSION_TITLE = "本次阅读一直开着"
    const val CONTINUOUS_CLOSED = "已关闭整页翻译“一直开着”"
    /** Under the confirmation while the page is still being read (AI services only: the device has no plan to show). */
    const val READING_HINT = "正在识字，识完后显示要发送的字数和请求次数。"
    /** Under the confirmation when the page could not be read. */
    const val UNREADABLE_HINT = "这一页暂时没认出字；确认后会再读一次。"

    fun stoppedMessage(reason: String): String = "已停止整页翻译：$reason"

    /** What the progress pill says: 识字 i/n while the page is read, then 翻译中…. */
    fun progressLabel(progress: ComicPageTranslationProgress): String = when (progress) {
        is ComicPageTranslationProgress.Reading ->
            if (progress.total > 0) "识字 ${progress.done}/${progress.total}" else "识字…"
        is ComicPageTranslationProgress.Translating -> "翻译中…"
    }

}

/** What 整页翻译 is doing on a page, for the pill above it. */
sealed interface ComicPageTranslationProgress {
    val page: Int

    /** Reading the page: [done] of [total] balloons (0 until they are counted). */
    data class Reading(override val page: Int, val done: Int, val total: Int) : ComicPageTranslationProgress

    /** The text is with the translation service. */
    data class Translating(override val page: Int) : ComicPageTranslationProgress
}

/**
 * When 「本次阅读一直开着」 gives up (2.5.0, the same rule on iOS). A failure
 * the shared `MangaPageTranslationPolicy.stopsContinuousTranslation` calls
 * lasting (settings that do not work, a refused key, an exhausted quota)
 * stops it at once; otherwise two pages in a row failing in the same way
 * (`MangaPageTranslationPolicy.failureCategory`) stop it too. A retry of the
 * same page is not a second page. A page that translates clears the record.
 */
class ComicPageTranslationStopTracker {
    private var last: Pair<Int, String>? = null

    /** [page] failed in [category]; true when 「一直开着」 must stop. */
    fun failed(page: Int, category: String, lasting: Boolean): Boolean {
        val previous = last
        last = page to category
        if (lasting) return true
        return previous != null && previous.second == category && previous.first != page
    }

    /** A page was translated. */
    fun succeeded() {
        last = null
    }

    /** 整页翻译 was turned on again. */
    fun reset() {
        last = null
    }
}
